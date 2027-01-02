package org.sovereigntv.launcher

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.sovereigntv.policy.AdminPinStore
import org.sovereigntv.policy.AuditLedgerStore
import org.sovereigntv.policy.FamilyDashboardStore
import org.sovereigntv.policy.PairRequest
import org.sovereigntv.policy.PairResponse
import org.sovereigntv.policy.PairSubmissionResult
import org.sovereigntv.policy.PairingSessionManager
import org.sovereigntv.policy.PairingState
import org.sovereigntv.policy.PinUpdateResult
import org.sovereigntv.policy.QrPairingOffer
import org.sovereigntv.policy.SessionState
import org.sovereigntv.policy.SmartHomeConfigStore
import org.sovereigntv.policy.TvEvent
import org.sovereigntv.policy.TvPolicyEngine
import org.sovereigntv.policy.VoiceCommandResult
import java.io.BufferedInputStream
import java.io.IOException
import java.net.SocketException
import java.security.cert.X509Certificate
import java.time.Instant
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * Local LAN-only TLS listener (default port 8766) handling pinned mTLS requests from the
 * SovereignTV Companion app:
 * - `POST /v1/pair`: single-use expiring token + physical-presence Allow/Deny gate.
 * - `GET /v1/state`: returns current [SessionState] (approved mTLS cert required).
 * - `POST` / `PUT /v1/policy`: updates per-app guest policy (approved mTLS cert required).
 * - `GET /v1/audit` & `POST /v1/audit/erase`: local audit ledger access/erase (approved mTLS cert required).
 * - `POST /v1/admin/pin`: sets/rotates salted PBKDF2 Admin PIN (approved mTLS cert required).
 * - `GET /v1/apps`: lists installed Leanback apps + current guest mode (approved mTLS cert required).
 */
class PairingServer(
    private val tlsIdentity: TlsIdentity,
    private val pairingManager: PairingSessionManager,
    private val engine: TvPolicyEngine,
    private val auditStore: AuditLedgerStore,
    private val adminPinStore: AdminPinStore,
    private val dashboardStore: FamilyDashboardStore,
    private val smartHomeStore: SmartHomeConfigStore,
    private val installedAppsProvider: () -> List<InstalledTvApp>,
    private val onSetDashboardOverlay: (Boolean) -> Boolean = { it },
    private val onVoiceCommand: (String, String?) -> VoiceCommandResult = { cmd, _ -> VoiceCommandResult(false, cmd, "unconfigured") },
    private val port: Int = QrPairingOffer.DEFAULT_TLS_PORT,
    private val approvalTimeoutMs: Long = DEFAULT_APPROVAL_TIMEOUT_MS,
    private val onApprovalRequired: suspend (PairRequest) -> PairResponse,
    private val onPolicyUpdate: (packageName: String, mode: String, payload: JSONObject) -> Boolean = { _, _, _ -> true },
    private val onLocksUpdated: () -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var serverSocket: SSLServerSocket? = null
    private var acceptJob: Job? = null

    /** Starts listening for LAN TLS connections on [port]. Safe to call multiple times. */
    fun start() {
        if (acceptJob?.isActive == true) return

        val sslContext = tlsIdentity.createServerSslContext(
            isApprovedClient = { fp -> pairingManager.isPhoneApproved(fp) },
            isPairingActive = { pairingManager.state.value is PairingState.AwaitingScan },
        )

        val socket = (sslContext.serverSocketFactory.createServerSocket(port) as SSLServerSocket).apply {
            reuseAddress = true
            wantClientAuth = true
            enabledProtocols = supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        }
        serverSocket = socket

        acceptJob = scope.launch {
            Log.i(TAG, "LAN mTLS PairingServer listening on port $port")
            while (isActive && !socket.isClosed) {
                val client = try {
                    socket.accept() as SSLSocket
                } catch (e: SocketException) {
                    if (!socket.isClosed) Log.w(TAG, "Accept failed on PairingServer", e)
                    break
                } catch (e: IOException) {
                    Log.w(TAG, "I/O error accepting TLS client", e)
                    continue
                }
                launch { handleClient(client) }
            }
        }
    }

    /** Stops the LAN listener and closes the server socket. */
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        val socket = serverSocket
        serverSocket = null
        if (socket != null) {
            try {
                socket.close()
            } catch (e: IOException) {
                Log.w(TAG, "Error closing PairingServer socket", e)
            }
        }
        scope.cancel()
    }

    private suspend fun handleClient(socket: SSLSocket) {
        try {
            socket.use { tlsSocket ->
                tlsSocket.soTimeout = CLIENT_READ_TIMEOUT_MS
                tlsSocket.startHandshake()

                val peerFp = extractPeerFingerprint(tlsSocket)
                val request = HttpWireCodec.readRequest(BufferedInputStream(tlsSocket.inputStream))
                if (request == null) {
                    HttpWireCodec.writeJsonResponse(
                        tlsSocket.outputStream,
                        400,
                        JSONObject().put("error", "malformed_request"),
                    )
                    return
                }

                val response = routeRequest(request, peerFp)
                HttpWireCodec.writeJsonResponse(tlsSocket.outputStream, response.statusCode, response.body)
            }
        } catch (e: IOException) {
            Log.w(TAG, "TLS client connection failed: ${e.message}", e)
        } catch (e: JSONException) {
            Log.w(TAG, "Invalid JSON from TLS client: ${e.message}", e)
        }
    }

    private suspend fun routeRequest(request: HttpRequest, peerFp: String?): HttpResponse {
        val path = request.path.substringBefore('?')
        val query = request.path.substringAfter('?', "")
        return when {
            request.method == "POST" && path == "/v1/pair" -> handlePair(request.body, peerFp)
            request.method == "GET" && path == "/v1/state" -> handleGetState(peerFp)
            (request.method == "POST" || request.method == "PUT") && path == "/v1/policy" ->
                handleUpdatePolicy(request.body, peerFp)
            request.method == "GET" && path == "/v1/audit" -> handleGetAudit(query, peerFp)
            request.method == "POST" && path == "/v1/audit/erase" -> handleEraseAudit(peerFp)
            request.method == "POST" && path == "/v1/admin/pin" -> handleSetAdminPin(request.body, peerFp)
            request.method == "GET" && path == "/v1/apps" -> handleGetApps(peerFp)
            request.method == "GET" && path == "/v1/dashboard" -> handleGetDashboard(peerFp)
            request.method == "POST" && path == "/v1/dashboard" -> handlePostDashboard(request.body, peerFp)
            request.method == "POST" && path == "/v1/dashboard/chore/toggle" -> handleToggleChore(request.body, peerFp)
            request.method == "POST" && path == "/v1/dashboard/overlay" -> handleDashboardOverlay(request.body, peerFp)
            request.method == "GET" && path == "/v1/locks" -> handleGetLocks(peerFp)
            request.method == "POST" && path == "/v1/locks" -> handlePostLocks(request.body, peerFp)
            request.method == "GET" && path == "/v1/smarthome/config" -> handleGetSmartHome(peerFp)
            request.method == "POST" && path == "/v1/smarthome/config" -> handlePostSmartHome(request.body, peerFp)
            request.method == "POST" && path == "/v1/voice/command" -> handleVoiceCommand(request.body, peerFp)
            else -> HttpResponse(404, JSONObject().put("error", "not_found"))
        }
    }

    private suspend fun handlePair(rawBody: String, peerFp: String?): HttpResponse {
        val json = parseJsonOrNull(rawBody)
            ?: return HttpResponse(400, pairResponseJson(false, "invalid_json"))

        val claimedFp = json.optString("phone_cert_fingerprint_sha256", "")
        if (peerFp != null && PairingSessionManager.normalizeSha256Hex(claimedFp) != peerFp) {
            return HttpResponse(403, pairResponseJson(false, "peer_certificate_mismatch"))
        }

        val pairRequest = PairRequest(
            pairingToken = json.optString("pairing_token", ""),
            phoneDeviceId = json.optString("phone_device_id", ""),
            phoneDisplayName = json.optString("phone_display_name", ""),
            phoneCertFingerprintSha256 = claimedFp,
        )

        return when (val submission = pairingManager.submitPairRequest(pairRequest)) {
            is PairSubmissionResult.Rejected -> HttpResponse(403, pairResponseJson(false, submission.reason))
            is PairSubmissionResult.PendingApproval -> {
                val decision = withTimeoutOrNull(approvalTimeoutMs) {
                    onApprovalRequired(submission.request)
                } ?: pairingManager.denyPending("approval_timeout")
                val status = if (decision.approved) 200 else 403
                HttpResponse(status, pairResponseJson(decision.approved, decision.reason))
            }
        }
    }

    private fun handleGetState(peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        val json = when (val state = engine.state.value) {
            SessionState.Locked -> JSONObject().put("state", "locked")
            is SessionState.HouseholdActive -> JSONObject().put("state", "household_active")
                .put("profile_id", state.profile.id).put("profile_name", state.profile.displayName)
                .put("minutes_used_today", state.minutesUsedToday)
            is SessionState.GuestActive -> JSONObject().put("state", "guest_active")
                .put("session_id", state.sessionId).put("started_at_epoch_ms", state.startedAt.toEpochMilli())
            is SessionState.CurfewEnforced -> JSONObject().put("state", "curfew_enforced").put("reason", state.reason)
            is SessionState.Maintenance -> JSONObject().put("state", "maintenance")
                .put("entered_at_epoch_ms", state.enteredAt.toEpochMilli())
        }
        return HttpResponse(200, json)
    }

    private fun handleUpdatePolicy(rawBody: String, peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        val json = parseJsonOrNull(rawBody) ?: return HttpResponse(400, JSONObject().put("error", "invalid_json"))
        val packageName = json.optString("package_name", "").trim()
        val mode = json.optString("mode", "").trim()
        if (packageName.isEmpty() || mode !in ALLOWED_POLICY_MODES) {
            return HttpResponse(400, JSONObject().put("error", "invalid_policy_request"))
        }
        val updated = onPolicyUpdate(packageName, mode, json)
        return if (updated) {
            HttpResponse(200, JSONObject().put("updated", true).put("package_name", packageName).put("mode", mode))
        } else {
            HttpResponse(400, JSONObject().put("updated", false).put("error", "policy_rejected"))
        }
    }

    private fun handleGetAudit(query: String, peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        val limit = query.split('&')
            .firstOrNull { it.startsWith("limit=") }
            ?.substringAfter("limit=")
            ?.toIntOrNull()
            ?: AuditLedgerStore.DEFAULT_LIMIT
        return HttpResponse(200, JSONObject(auditStore.exportJson(limit)))
    }

    private fun handleEraseAudit(peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        val now = Instant.now()
        engine.eraseLedger(now)
        val tombstoneMs = auditStore.eraseWithTombstone(now)
        return HttpResponse(
            200,
            JSONObject().put("erased", true).put("tombstone_timestamp_epoch_ms", tombstoneMs),
        )
    }

    private fun handleSetAdminPin(rawBody: String, peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()

        val json = parseJsonOrNull(rawBody)
            ?: return HttpResponse(400, JSONObject().put("configured", adminPinStore.isConfigured()).put("error", "invalid_json"))
        val newPin = json.optString("new_pin", "")
        val currentPin = json.optString("current_pin", "").takeIf { it.isNotEmpty() }

        return when (val result = adminPinStore.setPin(newPin = newPin, currentPin = currentPin)) {
            is PinUpdateResult.Configured -> HttpResponse(
                200,
                JSONObject().put("configured", true).put("rotated", result.rotated),
            )
            is PinUpdateResult.Rejected -> HttpResponse(
                result.httpStatus,
                JSONObject().put("configured", adminPinStore.isConfigured()).put("error", result.reason),
            )
        }
    }

    private fun handleGetApps(peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()

        val appsArray = JSONArray()
        for (app in installedAppsProvider()) {
            val mode = AppCatalog.guestModeSlug(engine.config.policyForGuest(app.packageName))
            appsArray.put(
                JSONObject()
                    .put("package_name", app.packageName)
                    .put("display_name", app.displayName)
                    .put("mode", mode),
            )
        }
        return HttpResponse(200, JSONObject().put("apps", appsArray))
    }

    private fun handleGetDashboard(peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        return HttpResponse(200, JSONObject(dashboardStore.exportJson()))
    }

    private fun handlePostDashboard(rawBody: String, peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        val json = parseJsonOrNull(rawBody) ?: return HttpResponse(400, JSONObject().put("error", "invalid_json"))
        val events = json.optJSONArray("events")?.let(HttpWireCodec::parseCalendarEvents)
        val chores = json.optJSONArray("chores")?.let(HttpWireCodec::parseChores)
        val icsText = json.optString("ics_text", "").takeIf { it.isNotBlank() }
        dashboardStore.save(events = events, chores = chores, icsText = icsText)
        return HttpResponse(200, JSONObject(dashboardStore.exportJson(includeUpdatedFlag = true)))
    }

    private fun handleToggleChore(rawBody: String, peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        val json = parseJsonOrNull(rawBody) ?: return HttpResponse(400, JSONObject().put("error", "invalid_json"))
        val choreId = json.optString("chore_id", "").trim()
        if (choreId.isEmpty()) return HttpResponse(400, JSONObject().put("error", "missing_chore_id"))
        val explicit = if (json.has("completed")) json.optBoolean("completed") else null
        val updated = dashboardStore.toggleChore(choreId, explicit)
            ?: return HttpResponse(404, JSONObject().put("error", "chore_not_found"))
        engine.dispatch(TvEvent.ChoreToggled(Instant.now(), updated.id, updated.completed))
        return HttpResponse(
            200,
            JSONObject().put("chore_id", updated.id).put("completed", updated.completed).put("updated", true),
        )
    }

    private fun handleDashboardOverlay(rawBody: String, peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        val json = parseJsonOrNull(rawBody) ?: return HttpResponse(400, JSONObject().put("error", "invalid_json"))
        if (!json.has("visible")) return HttpResponse(400, JSONObject().put("error", "missing_visible"))
        val actual = onSetDashboardOverlay(json.optBoolean("visible", false))
        return HttpResponse(200, JSONObject().put("visible", actual))
    }

    private fun handleGetLocks(peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        return HttpResponse(200, HttpWireCodec.serializeLocks(engine.config, includeUpdated = false))
    }

    private fun handlePostLocks(rawBody: String, peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        val json = parseJsonOrNull(rawBody) ?: return HttpResponse(400, JSONObject().put("error", "invalid_json"))
        val lockedPkgs = HttpWireCodec.parseStringSet(json.optJSONArray("locked_packages"))
        val chorePkgs = HttpWireCodec.parseStringSet(json.optJSONArray("chore_gated_packages"))
        val groups = HttpWireCodec.parseAppGroups(json.optJSONArray("app_groups"))
        val choreProfiles = HttpWireCodec.parseChoreGateProfiles(json.optJSONArray("chore_gate_profiles"))
        engine.updateAppLocks(lockedPkgs, groups, chorePkgs, choreProfiles)
        onLocksUpdated()
        return HttpResponse(200, HttpWireCodec.serializeLocks(engine.config, includeUpdated = true))
    }

    private fun handleGetSmartHome(peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        return HttpResponse(200, JSONObject(smartHomeStore.exportSafeJson()))
    }

    private fun handlePostSmartHome(rawBody: String, peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        val json = parseJsonOrNull(rawBody) ?: return HttpResponse(400, JSONObject().put("error", "invalid_json"))
        return HttpWireCodec.handleSaveSmartHomeConfig(json, smartHomeStore)
    }

    private fun handleVoiceCommand(rawBody: String, peerFp: String?): HttpResponse {
        if (!isApprovedPeer(peerFp)) return untrustedClientResponse()
        val json = parseJsonOrNull(rawBody) ?: return HttpResponse(400, JSONObject().put("error", "invalid_json"))
        val cmd = json.optString("command", "").trim()
        if (cmd.isEmpty()) return HttpResponse(400, JSONObject().put("error", "missing_command"))
        val arg = if (json.isNull("arg")) null else json.optString("arg", "").takeIf(String::isNotBlank)
        return HttpResponse(200, HttpWireCodec.serializeVoiceResult(onVoiceCommand(cmd, arg)))
    }

    private fun isApprovedPeer(peerFp: String?): Boolean =
        peerFp != null && pairingManager.isPhoneApproved(peerFp)

    private fun untrustedClientResponse(): HttpResponse =
        HttpResponse(401, JSONObject().put("error", "untrusted_client"))

    private fun parseJsonOrNull(raw: String): JSONObject? = try {
        JSONObject(raw)
    } catch (e: JSONException) {
        Log.w(TAG, "Malformed JSON payload", e)
        null
    }

    private fun extractPeerFingerprint(socket: SSLSocket): String? = try {
        val cert = socket.session.peerCertificates.firstOrNull() as? X509Certificate
        cert?.let { TlsIdentity.sha256Fingerprint(it) }
    } catch (e: SSLPeerUnverifiedException) {
        Log.d(TAG, "Client connected without mTLS peer certificate (allowed only for /v1/pair): ${e.message}")
        null
    }

    private fun pairResponseJson(approved: Boolean, reason: String): JSONObject =
        JSONObject().put("approved", approved).put("reason", reason)

    companion object {
        private const val TAG = "PairingServer"
        private const val CLIENT_READ_TIMEOUT_MS = 15_000
        private const val DEFAULT_APPROVAL_TIMEOUT_MS = 120_000L
        private val ALLOWED_POLICY_MODES = setOf(
            "locked_profile",
            "cast_only",
            "stateless_local",
            "blocked",
        )
    }
}
