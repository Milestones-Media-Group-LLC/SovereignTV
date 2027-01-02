package org.sovereigntv.launcher

import android.content.ActivityNotFoundException
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import org.sovereigntv.policy.LaunchDecision
import org.sovereigntv.policy.PairingState
import org.sovereigntv.policy.SessionState
import org.sovereigntv.policy.TvEvent
import java.time.Instant

/**
 * Onboarding QR targets rendered side-by-side on the TV pairing screen:
 * 1. [COMPANION_DOWNLOAD_URL] — GitHub Releases page to install the Flutter companion APK.
 * 2. [PAIRING_URI_SCHEME] — Single-use LAN mTLS pairing payload scanned inside the companion app.
 */
object OnboardingQrTargets {
    const val COMPANION_DOWNLOAD_URL =
        "https://github.com/Milestones-Media-Group-LLC/SovereignTV/releases/latest"
    const val PAIRING_URI_SCHEME = "sovereigntv://pair"
}

/**
 * State-driven Jetpack Compose for TV Home Launcher with live Leanback App Grid
 * and Two-QR Companion Onboarding.
 */
class MainActivity : ComponentActivity() {
    private val app by lazy { application as SovereignTvApp }
    private val engine by lazy { app.engine }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                val sessionState by engine.state.collectAsState()
                val pairingState by app.pairingManager.state.collectAsState()
                val approvedPhones by app.pairingManager.approvedPhones.collectAsState()
                val dashboardSnapshot by app.dashboardStore.snapshot.collectAsState()
                val installedApps = remember { app.appCatalog.loadInstalledApps() }
                val visibleApps = remember(installedApps, sessionState) {
                    AppCatalog.filterForSession(installedApps, sessionState, engine.config)
                }
                var launchNotice by remember { mutableStateOf<String?>(null) }
                var showDashboard by remember { mutableStateOf(false) }

                LaunchedEffect(Unit) {
                    if (app.pairingManager.state.value is PairingState.Idle) {
                        app.startPairingOffer()
                    }
                }

                if (showDashboard) {
                    FamilyDashboardOverlay(
                        snapshot = dashboardSnapshot,
                        onToggleChore = { chore ->
                            app.dashboardStore.toggleChore(chore.id)?.let { updated ->
                                engine.dispatch(TvEvent.ChoreToggled(Instant.now(), updated.id, updated.completed))
                            }
                        },
                        onClose = { showDashboard = false },
                    )
                    return@MaterialTheme
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF0C0E12))
                        .padding(horizontal = 36.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    LauncherHeader(sessionState = sessionState, pairedCount = approvedPhones.size)
                    ProfileControlRow(
                        engine = engine,
                        onClearNotice = { launchNotice = null },
                        onOpenDashboard = { showDashboard = true },
                    )
                    LeanbackAppGridRow(
                        apps = visibleApps,
                        launchNotice = launchNotice,
                        onAppSelected = { item -> launchNotice = handleAppTap(item) },
                    )
                    TwoQrOnboardingCard(
                        pairingState = pairingState,
                        onRefreshQr = { app.startPairingOffer() },
                        onAllow = { app.approvePendingPairing() },
                        onDeny = { app.denyPendingPairing() },
                    )
                }
            }
        }
    }

    private fun handleAppTap(item: LauncherAppItem): String? {
        val now = Instant.now()
        engine.dispatch(TvEvent.AppLaunchRequested(now, item.packageName))
        return when (val decision = engine.evaluateAppLaunch(item.packageName, app.dashboardStore.snapshot.value)) {
            is LaunchDecision.AllowDirect,
            is LaunchDecision.AllowLockedProfile,
            -> {
                val intent = app.appCatalog.launchIntentFor(item.packageName)
                if (intent == null) {
                    "No launchable activity for ${item.displayName}"
                } else {
                    try {
                        startActivity(intent)
                        null
                    } catch (e: ActivityNotFoundException) {
                        Log.w(TAG, "Unable to launch ${item.packageName}", e)
                        "Unable to open ${item.displayName}"
                    }
                }
            }
            is LaunchDecision.RequireCastOnly ->
                "${item.displayName} is Cast Only in Guest Mode — cast from your phone."
            is LaunchDecision.RequireAdminPin ->
                "${item.displayName} requires Admin PIN (${decision.lockSource})."
            is LaunchDecision.RequireChoresComplete ->
                "Finish chores for ${decision.assignee} first (${decision.remainingChores.size} remaining)."
            is LaunchDecision.Deny ->
                "${item.displayName} blocked (${decision.reason})."
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Hook for hidden D-pad admin sequence (e.g. U-U-D-D-L-R-L-R from kite-aos).
        return super.dispatchKeyEvent(event)
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}

@Composable
private fun LauncherHeader(sessionState: SessionState, pairedCount: Int) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text = "SovereignTV", style = MaterialTheme.typography.displaySmall, color = Color.White)
        Text(
            text = when (val s = sessionState) {
                SessionState.Locked -> "Who's watching? · $pairedCount paired phone(s)"
                is SessionState.HouseholdActive -> "Profile: ${s.profile.displayName} (${s.minutesUsedToday}m)"
                is SessionState.GuestActive -> "Guest Mode — History Protected"
                is SessionState.CurfewEnforced -> "Curfew Active (${s.reason})"
                is SessionState.Maintenance -> "Maintenance Mode"
            },
            style = MaterialTheme.typography.titleMedium,
            color = Color(0xFFB8C0CC),
        )
    }
}

@Composable
private fun ProfileControlRow(
    engine: org.sovereigntv.policy.TvPolicyEngine,
    onClearNotice: () -> Unit,
    onOpenDashboard: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Button(onClick = {
            onClearNotice()
            engine.dispatch(TvEvent.HouseholdSessionStarted(Instant.now(), "parent"))
        }) { Text("Parent") }
        Button(onClick = {
            onClearNotice()
            engine.dispatch(TvEvent.HouseholdSessionStarted(Instant.now(), "kid"))
        }) { Text("Kids") }
        Button(onClick = {
            onClearNotice()
            engine.dispatch(TvEvent.GuestSessionStarted(Instant.now(), "guest-${System.currentTimeMillis()}"))
        }) { Text("Guest Mode") }
        Button(onClick = onOpenDashboard) { Text("Family Board") }
        Button(onClick = {
            onClearNotice()
            engine.dispatch(TvEvent.SessionLocked(Instant.now()))
        }) { Text("Lock") }
    }
}

@Composable
private fun LeanbackAppGridRow(
    apps: List<LauncherAppItem>,
    launchNotice: String?,
    onAppSelected: (LauncherAppItem) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF141820), RoundedCornerShape(14.dp))
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = if (apps.isEmpty()) "Apps (Select a profile or Guest Mode)" else "Apps (${apps.size})",
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
        )
        if (apps.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(apps, key = { it.packageName }) { item ->
                    Button(onClick = { onAppSelected(item) }) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(text = item.displayName)
                            item.badgeLabel?.let { badge ->
                                Text(text = badge, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
        launchNotice?.let { notice ->
            Text(text = notice, style = MaterialTheme.typography.bodySmall, color = Color(0xFFFDE293))
        }
    }
}

@Composable
private fun TwoQrOnboardingCard(
    pairingState: PairingState,
    onRefreshQr: () -> Unit,
    onAllow: () -> Unit,
    onDeny: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF161A22), RoundedCornerShape(16.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Companion App Pairing (LAN Pinned mTLS)",
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Step 1 · Get Companion App", style = MaterialTheme.typography.titleSmall, color = Color(0xFF8AB4F8))
                QrCodeGraphic(content = OnboardingQrTargets.COMPANION_DOWNLOAD_URL, size = 132.dp)
                Text("Scan with phone camera for APK", style = MaterialTheme.typography.bodySmall, color = Color(0xFFB8C0CC))
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Step 2 · Pair This TV", style = MaterialTheme.typography.titleSmall, color = Color(0xFF81C995))
                when (pairingState) {
                    is PairingState.AwaitingScan -> {
                        QrCodeGraphic(content = pairingState.offer.toUri(), size = 132.dp)
                        Text(
                            text = "Expires in 2m · ${pairingState.offer.host}:${pairingState.offer.tlsPort}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFB8C0CC),
                        )
                        Button(onClick = onRefreshQr) { Text("New Pairing QR") }
                    }
                    is PairingState.AwaitingApproval -> {
                        Text(
                            text = "Allow \"${pairingState.request.phoneDisplayName}\" to pair?",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color(0xFFFDE293),
                        )
                        Text(
                            text = "Cert SHA-256: ${pairingState.request.phoneCertFingerprintSha256.take(16)}…",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFB8C0CC),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = onAllow) { Text("Allow") }
                            Button(onClick = onDeny) { Text("Deny") }
                        }
                    }
                    is PairingState.Approved -> {
                        Text("Paired with ${pairingState.phone.displayName}", color = Color(0xFF81C995))
                        Button(onClick = onRefreshQr) { Text("Pair Another Phone") }
                    }
                    is PairingState.Denied -> {
                        Text("Pairing denied (${pairingState.reason})", color = Color(0xFFF28B82))
                        Button(onClick = onRefreshQr) { Text("Generate New QR") }
                    }
                    is PairingState.Expired -> {
                        Text("Pairing QR expired", color = Color(0xFFFDE293))
                        Button(onClick = onRefreshQr) { Text("Refresh QR") }
                    }
                    PairingState.Idle -> Button(onClick = onRefreshQr) { Text("Show Pairing QR") }
                }
            }
        }
    }
}

@Composable
private fun QrCodeGraphic(content: String, size: Dp) {
    val matrix: BitMatrix? = remember(content) {
        runCatching {
            val hints = mapOf(EncodeHintType.MARGIN to 1)
            QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
        }.getOrNull()
    }

    Box(
        modifier = Modifier
            .size(size)
            .background(Color.White, RoundedCornerShape(8.dp))
            .padding(6.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (matrix != null) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cellWidth = this.size.width / matrix.width
                val cellHeight = this.size.height / matrix.height
                for (y in 0 until matrix.height) {
                    for (x in 0 until matrix.width) {
                        if (matrix[x, y]) {
                            drawRect(
                                color = Color.Black,
                                topLeft = Offset(x * cellWidth, y * cellHeight),
                                size = Size(cellWidth + 0.5f, cellHeight + 0.5f),
                            )
                        }
                    }
                }
            }
        } else {
            Text(text = "QR Error", color = Color.Black)
        }
    }
}
