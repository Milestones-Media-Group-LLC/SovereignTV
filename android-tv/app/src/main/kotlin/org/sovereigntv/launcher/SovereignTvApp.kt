package org.sovereigntv.launcher

import android.app.Application
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.sovereigntv.policy.AdminPinStore
import org.sovereigntv.policy.AuditLedgerStore
import org.sovereigntv.policy.CastProtocol
import org.sovereigntv.policy.FamilyDashboardStore
import org.sovereigntv.policy.GuestAppPolicy
import org.sovereigntv.policy.HouseholdProfile
import org.sovereigntv.policy.PairResponse
import org.sovereigntv.policy.PairingSessionManager
import org.sovereigntv.policy.PolicyConfig
import org.sovereigntv.policy.ProfileTier
import org.sovereigntv.policy.QrPairingOffer
import org.sovereigntv.policy.TvPolicyEngine
import java.io.File
import java.util.UUID

/**
 * Application root holding the single [TvPolicyEngine], [AuditLedgerStore], [AdminPinStore],
 * [AppCatalog], [PairingSessionManager], and LAN [PairingServer].
 */
class SovereignTvApp : Application() {
    lateinit var engine: TvPolicyEngine
        private set

    lateinit var auditStore: AuditLedgerStore
        private set

    lateinit var adminPinStore: AdminPinStore
        private set

    lateinit var dashboardStore: FamilyDashboardStore
        private set

    lateinit var appCatalog: AppCatalog
        private set

    lateinit var tlsIdentity: TlsIdentity
        private set

    lateinit var pairingManager: PairingSessionManager
        private set

    lateinit var pairingServer: PairingServer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val approvalLock = Any()
    private var pendingApproval: CompletableDeferred<PairResponse>? = null
    private val _dashboardOverlayVisible = MutableStateFlow(false)
    val dashboardOverlayVisible: StateFlow<Boolean> = _dashboardOverlayVisible.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        engine = TvPolicyEngine(
            config = PolicyConfig(
                guestAppPolicies = mapOf(
                    "com.netflix.ninja" to GuestAppPolicy.LockedProfile(
                        profileId = "guest-profile",
                        profileLabel = "Guest",
                    ),
                    "com.disney.disneyplus" to GuestAppPolicy.LockedProfile(
                        profileId = "guest-profile",
                        profileLabel = "Guest",
                    ),
                    "com.google.android.youtube.tv" to GuestAppPolicy.CastOnly(
                        protocols = setOf(CastProtocol.GOOGLE_CAST, CastProtocol.DIAL),
                        requirePairingPin = true,
                    ),
                    "com.android.settings" to GuestAppPolicy.Blocked,
                ),
                householdProfiles = mapOf(
                    "parent" to HouseholdProfile(
                        id = "parent",
                        displayName = "Parent",
                        tier = ProfileTier.ADULT,
                    ),
                    "kid" to HouseholdProfile(
                        id = "kid",
                        displayName = "Kids",
                        tier = ProfileTier.CHILD,
                        dailyMinutesLimit = 60,
                        allowedPackages = setOf("com.pbs.kids"),
                    ),
                ),
            ),
        )

        auditStore = AuditLedgerStore(File(filesDir, "audit_ledger.jsonl"))
        auditStore.attachTo(engine, appScope)
        adminPinStore = AdminPinStore(File(filesDir, "admin_pin.pbkdf2"))
        dashboardStore = FamilyDashboardStore(File(filesDir, "family_dashboard.json"))
        appCatalog = AppCatalog(this)

        tlsIdentity = TlsIdentity()
        val tvFingerprint = tlsIdentity.certificateFingerprintSha256()
        val deviceName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "SovereignTV"
        pairingManager = PairingSessionManager(
            deviceId = "tv-${UUID.randomUUID().toString().take(8)}",
            deviceName = deviceName,
            tvCertFingerprintSha256 = tvFingerprint,
        )

        pairingServer = PairingServer(
            tlsIdentity = tlsIdentity,
            pairingManager = pairingManager,
            engine = engine,
            auditStore = auditStore,
            adminPinStore = adminPinStore,
            dashboardStore = dashboardStore,
            installedAppsProvider = { appCatalog.loadInstalledApps() },
            onSetDashboardOverlay = ::setDashboardOverlayVisible,
            onApprovalRequired = { _ ->
                val deferred = CompletableDeferred<PairResponse>()
                synchronized(approvalLock) {
                    pendingApproval?.cancel()
                    pendingApproval = deferred
                }
                deferred.await()
            },
        )
        try {
            pairingServer.start()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start LAN PairingServer", e)
        }
    }

    /** Toggles the floating over-any-app Skylight Family Dashboard overlay (Music Mode). */
    fun setDashboardOverlayVisible(visible: Boolean): Boolean {
        _dashboardOverlayVisible.value = visible
        return visible
    }

    /** Generates a fresh single-use 2-minute pairing QR offer for this TV's current LAN IP. */
    fun startPairingOffer(): QrPairingOffer {
        val host = TlsIdentity.resolveLocalLanIpv4()
        return pairingManager.startSession(host)
    }

    /** Physical-presence Allow pressed on the TV remote. */
    fun approvePendingPairing(): PairResponse {
        val response = pairingManager.approvePending()
        synchronized(approvalLock) {
            pendingApproval?.complete(response)
            pendingApproval = null
        }
        return response
    }

    /** Physical-presence Deny pressed on the TV remote. */
    fun denyPendingPairing(reason: String = "denied_by_user"): PairResponse {
        val response = pairingManager.denyPending(reason)
        synchronized(approvalLock) {
            pendingApproval?.complete(response)
            pendingApproval = null
        }
        return response
    }

    override fun onTerminate() {
        pairingServer.stop()
        appScope.cancel()
        super.onTerminate()
    }

    companion object {
        private const val TAG = "SovereignTvApp"
    }
}
