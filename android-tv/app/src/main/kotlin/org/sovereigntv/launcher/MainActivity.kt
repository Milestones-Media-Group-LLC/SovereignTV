package org.sovereigntv.launcher

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.sovereigntv.policy.SessionState
import org.sovereigntv.policy.TvEvent
import java.time.Instant

/**
 * Onboarding QR targets rendered side-by-side on the TV pairing screen:
 * 1. [COMPANION_DOWNLOAD_URL] — GitHub Releases page to install the Flutter companion APK.
 * 2. [PAIRING_URI_SCHEME] — Single-use LAN mTLS pairing payload scanned inside the companion app.
 */
object OnboardingQrTargets {
    const val COMPANION_DOWNLOAD_URL = "https://github.com/Milestones-Media-Group-LLC/SovereignTV/releases/latest"
    const val PAIRING_URI_SCHEME = "sovereigntv://pair"
}

/**
 * State-driven Jetpack Compose for TV Home Launcher.
 *
 * Uses [dispatchKeyEvent] for hidden admin D-pad shortcuts (pattern from kite-aos),
 * ensuring combos fire even when child views own focus.
 */
class MainActivity : ComponentActivity() {
    private val engine by lazy { (application as SovereignTvApp).engine }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                val sessionState by engine.state.collectAsState()
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF0C0E12))
                        .padding(48.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(text = "SovereignTV", style = MaterialTheme.typography.displaySmall, color = Color.White)
                    Text(
                        text = when (val s = sessionState) {
                            SessionState.Locked -> "Who's watching?"
                            is SessionState.HouseholdActive -> "Profile: ${s.profile.displayName} (${s.minutesUsedToday}m)"
                            is SessionState.GuestActive -> "Guest Mode — History Protected"
                            is SessionState.CurfewEnforced -> "Curfew Active (${s.reason})"
                            is SessionState.Maintenance -> "Maintenance Mode"
                        },
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color(0xFFB8C0CC),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Button(onClick = { engine.dispatch(TvEvent.HouseholdSessionStarted(Instant.now(), "parent")) }) {
                            Text("Parent")
                        }
                        Button(onClick = { engine.dispatch(TvEvent.HouseholdSessionStarted(Instant.now(), "kid")) }) {
                            Text("Kids")
                        }
                        Button(onClick = { engine.dispatch(TvEvent.GuestSessionStarted(Instant.now(), "guest-${System.currentTimeMillis()}")) }) {
                            Text("Guest Mode")
                        }
                        Button(onClick = { engine.dispatch(TvEvent.SessionLocked(Instant.now())) }) {
                            Text("Lock")
                        }
                    }
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Hook for hidden D-pad admin sequence (e.g. U-U-D-D-L-R-L-R from kite-aos).
        return super.dispatchKeyEvent(event)
    }
}
