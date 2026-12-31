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
import org.json.JSONException
import org.json.JSONObject
import org.sovereigntv.policy.AuditLedgerStore
import org.sovereigntv.policy.PairRequest
import org.sovereigntv.policy.PairResponse
import org.sovereigntv.policy.PairSubmissionResult
import org.sovereigntv.policy.PairingSessionManager
import org.sovereigntv.policy.PairingState
import org.sovereigntv.policy.QrPairingOffer
import org.sovereigntv.policy.SessionState
import org.sovereigntv.policy.TvPolicyEngine
import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.security.cert.X509Certificate
import java.time.Instant
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * Local LAN-only TLS listener (default port 8766) handling pinned mTLS requests from the
 * SovereignTV Companion app:
 * - `POST /v1/pair`: validates single-use expiring token + suspends for physical-presence Allow/Deny.
 * - `GET /v1/state`: returns current [SessionState] (requires approved mTLS peer certificate).
 * - `POST` / `PUT /v1/policy`: updates per-app guest policy (requires approved mTLS peer certificate).
 */
class PairingServer(
    private val tlsIdentity: TlsIdentity,
    private val pairingManager: PairingSessionManager,
    private val engine: TvPolicyEngine,
    private val auditStore: AuditLedgerStore,
    private val port: Int = QrPairingOffer.DEFAULT_TLS_PORT,
    private val approvalTimeoutMs: Long = DEFAULT_APPROVAL_TIMEOUT_MS,
    private val onApprovalRequired: suspend (PairRequest) -> PairResponse,
    private val onPolicyUpdate: (packageName: String, mode: String, payload: JSONObject) -> Boolean = { _, _, _ -> true },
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
                    if (!socket.isClosed) {
                        Log.w(TAG, "Accept failed on PairingServer", e)
                    }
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
                val request = readHttpRequest(BufferedInputStream(tlsSocket.inputStream))
                if (request == null) {
                    writeJsonResponse(tlsSocket.outputStream, 400, JSONObject().put("error", "malformed_request"))
                    return
                }

                val response = routeRequest(request, peerFp)
                writeJsonResponse(tlsSocket.outputStream, response.statusCode, response.body)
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
            else -> HttpResponse(404, JSONObject().put("error", "not_found"))
        }
    }

    private suspend fun handlePair(rawBody: String, peerFp: String?): HttpResponse {
        val json = try {
            JSONObject(rawBody)
        } catch (e: JSONException) {
            Log.w(TAG, "Malformed /v1/pair JSON payload", e)
            return HttpResponse(400, pairResponseJson(false, "invalid_json"))
        }

        val token = json.optString("pairing_token", "")
        val phoneId = json.optString("phone_device_id", "")
        val phoneName = json.optString("phone_display_name", "")
        val claimedFp = json.optString("phone_cert_fingerprint_sha256", "")

        // If the client presented a TLS certificate, ensure it matches the claimed fingerprint.
        if (peerFp != null) {
            val normalizedClaimed = PairingSessionManager.normalizeSha256Hex(claimedFp)
            if (normalizedClaimed != peerFp) {
                return HttpResponse(403, pairResponseJson(false, "peer_certificate_mismatch"))
            }
        }

        val pairRequest = PairRequest(
            pairingToken = token,
            phoneDeviceId = phoneId,
            phoneDisplayName = phoneName,
            phoneCertFingerprintSha256 = claimedFp,
        )

        return when (val submission = pairingManager.submitPairRequest(pairRequest)) {
            is PairSubmissionResult.Rejected -> {
                HttpResponse(403, pairResponseJson(false, submission.reason))
            }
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
        if (peerFp == null || !pairingManager.isPhoneApproved(peerFp)) {
            return HttpResponse(401, JSONObject().put("error", "untrusted_client"))
        }

        val json = when (val state = engine.state.value) {
            SessionState.Locked -> JSONObject().put("state", "locked")
            is SessionState.HouseholdActive -> JSONObject()
                .put("state", "household_active")
                .put("profile_id", state.profile.id)
                .put("profile_name", state.profile.displayName)
                .put("minutes_used_today", state.minutesUsedToday)
            is SessionState.GuestActive -> JSONObject()
                .put("state", "guest_active")
                .put("session_id", state.sessionId)
                .put("started_at_epoch_ms", state.startedAt.toEpochMilli())
            is SessionState.CurfewEnforced -> JSONObject()
                .put("state", "curfew_enforced")
                .put("reason", state.reason)
            is SessionState.Maintenance -> JSONObject()
                .put("state", "maintenance")
                .put("entered_at_epoch_ms", state.enteredAt.toEpochMilli())
        }
        return HttpResponse(200, json)
    }

    private fun handleUpdatePolicy(rawBody: String, peerFp: String?): HttpResponse {
        if (peerFp == null || !pairingManager.isPhoneApproved(peerFp)) {
            return HttpResponse(401, JSONObject().put("error", "untrusted_client"))
        }

        val json = try {
            JSONObject(rawBody)
        } catch (e: JSONException) {
            Log.w(TAG, "Malformed /v1/policy JSON payload", e)
            return HttpResponse(400, JSONObject().put("error", "invalid_json"))
        }

        val packageName = json.optString("package_name", "").trim()
        val mode = json.optString("mode", "").trim()
        if (packageName.isEmpty() || mode !in ALLOWED_POLICY_MODES) {
            return HttpResponse(400, JSONObject().put("error", "invalid_policy_request"))
        }

        val updated = onPolicyUpdate(packageName, mode, json)
        return if (updated) {
            HttpResponse(
                200,
                JSONObject()
                    .put("updated", true)
                    .put("package_name", packageName)
                    .put("mode", mode),
            )
        } else {
            HttpResponse(400, JSONObject().put("updated", false).put("error", "policy_rejected"))
        }
    }

    private fun handleGetAudit(query: String, peerFp: String?): HttpResponse {
        if (peerFp == null || !pairingManager.isPhoneApproved(peerFp)) {
            return HttpResponse(401, JSONObject().put("error", "untrusted_client"))
        }
        val limit = query.split('&')
            .firstOrNull { it.startsWith("limit=") }
            ?.substringAfter("limit=")
            ?.toIntOrNull()
            ?: AuditLedgerStore.DEFAULT_LIMIT
        return HttpResponse(200, JSONObject(auditStore.exportJson(limit)))
    }

    private fun handleEraseAudit(peerFp: String?): HttpResponse {
        if (peerFp == null || !pairingManager.isPhoneApproved(peerFp)) {
            return HttpResponse(401, JSONObject().put("error", "untrusted_client"))
        }
        val now = Instant.now()
        engine.eraseLedger(now)
        val tombstoneMs = auditStore.eraseWithTombstone(now)
        return HttpResponse(
            200,
            JSONObject()
                .put("erased", true)
                .put("tombstone_timestamp_epoch_ms", tombstoneMs),
        )
    }

    private fun extractPeerFingerprint(socket: SSLSocket): String? = try {
        val cert = socket.session.peerCertificates.firstOrNull() as? X509Certificate
        cert?.let { TlsIdentity.sha256Fingerprint(it) }
    } catch (e: SSLPeerUnverifiedException) {
        Log.d(TAG, "Client connected without mTLS peer certificate (allowed only for /v1/pair): ${e.message}")
        null
    }

    private fun readHttpRequest(input: BufferedInputStream): HttpRequest? {
        val headerBytes = readUntilHeaderEnd(input) ?: return null
        val headerText = headerBytes.toString(StandardCharsets.UTF_8)
        val lines = headerText.split("\r\n")
        val requestLine = lines.firstOrNull()?.split(" ") ?: return null
        if (requestLine.size < 2) return null

        val method = requestLine[0].uppercase()
        val path = requestLine[1]
        var contentLength = 0
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).equals("Content-Length", ignoreCase = true)) {
                contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
            }
        }
        if (contentLength < 0 || contentLength > MAX_BODY_BYTES) return null

        val bodyBytes = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val read = input.read(bodyBytes, offset, contentLength - offset)
            if (read == -1) break
            offset += read
        }
        return HttpRequest(method, path, String(bodyBytes, 0, offset, StandardCharsets.UTF_8))
    }

    private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray? {
        val buffer = ByteArray(MAX_HEADER_BYTES)
        var length = 0
        while (length < MAX_HEADER_BYTES) {
            val next = input.read()
            if (next == -1) return null
            buffer[length++] = next.toByte()
            if (length >= 4 &&
                buffer[length - 4] == '\r'.code.toByte() &&
                buffer[length - 3] == '\n'.code.toByte() &&
                buffer[length - 2] == '\r'.code.toByte() &&
                buffer[length - 1] == '\n'.code.toByte()
            ) {
                return buffer.copyOf(length - 4)
            }
        }
        return null
    }

    private fun writeJsonResponse(output: OutputStream, statusCode: Int, json: JSONObject) {
        val payload = json.toString().toByteArray(StandardCharsets.UTF_8)
        val reason = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $statusCode $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${payload.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.UTF_8)

        output.write(headers)
        output.write(payload)
        output.flush()
    }

    private fun pairResponseJson(approved: Boolean, reason: String): JSONObject =
        JSONObject()
            .put("approved", approved)
            .put("reason", reason)

    private data class HttpRequest(
        val method: String,
        val path: String,
        val body: String,
    )

    private data class HttpResponse(
        val statusCode: Int,
        val body: JSONObject,
    )

    companion object {
        private const val TAG = "PairingServer"
        private const val CLIENT_READ_TIMEOUT_MS = 15_000
        private const val DEFAULT_APPROVAL_TIMEOUT_MS = 120_000L
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 64 * 1024
        private val ALLOWED_POLICY_MODES = setOf(
            "locked_profile",
            "cast_only",
            "stateless_local",
            "blocked",
        )
    }
}
