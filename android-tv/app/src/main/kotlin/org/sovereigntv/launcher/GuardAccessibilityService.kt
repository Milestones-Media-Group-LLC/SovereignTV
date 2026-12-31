package org.sovereigntv.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import org.sovereigntv.policy.LaunchDecision
import org.sovereigntv.policy.TvEvent
import java.time.Instant

/**
 * Event-driven foreground gatekeeper running as an AccessibilityService.
 *
 * Follows the `tv-hero` & `family-home-tv` pattern:
 * - Reacts to `TYPE_WINDOW_STATE_CHANGED` only (minimal overhead on 1–2 GB TV boxes).
 * - Renders `CastOnly` pairing cards, `Blocked` notices, and `LockedProfile` badges
 *   immediately via [OverlayController] (`TYPE_ACCESSIBILITY_OVERLAY`) instead of delayed
 *   background `startActivity()` calls.
 */
class GuardAccessibilityService : AccessibilityService() {

    private val engine by lazy { (application as SovereignTvApp).engine }
    private lateinit var overlayController: OverlayController

    override fun onServiceConnected() {
        super.onServiceConnected()
        val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayController = OverlayController(this, windowManager)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val packageName = event.packageName?.toString() ?: return

        if (packageName == this.packageName) {
            overlayController.dismiss()
            return
        }

        val now = Instant.now()
        when (val decision = engine.evaluateAppLaunch(packageName)) {
            is LaunchDecision.AllowDirect -> {
                overlayController.dismiss()
                engine.dispatch(TvEvent.AppLaunchAllowed(now, packageName))
            }
            is LaunchDecision.AllowLockedProfile -> {
                engine.dispatch(TvEvent.AppLaunchAllowed(now, packageName, decision.profileId))
                overlayController.showLockedProfileBanner(decision.profileLabel)
            }
            is LaunchDecision.RequireCastOnly -> {
                engine.dispatch(
                    TvEvent.CastOnlyPrompted(
                        timestamp = now,
                        packageName = packageName,
                        protocols = decision.protocols,
                        requirePairingPin = decision.requirePairingPin,
                    ),
                )
                overlayController.showCastOnlyOverlay(
                    packageName = packageName,
                    protocols = decision.protocols,
                    requirePairingPin = decision.requirePairingPin,
                    onBackHome = ::returnToLauncher,
                )
            }
            is LaunchDecision.Deny -> {
                engine.dispatch(TvEvent.AppLaunchDenied(now, packageName, decision.reason))
                overlayController.showBlockedOverlay(
                    packageName = packageName,
                    reason = decision.reason,
                    onBackHome = ::returnToLauncher,
                )
            }
        }
    }

    override fun onInterrupt() {
        if (::overlayController.isInitialized) overlayController.dismiss()
    }

    override fun onDestroy() {
        if (::overlayController.isInitialized) overlayController.dismiss()
        super.onDestroy()
    }

    private fun returnToLauncher() {
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
            `package` = this@GuardAccessibilityService.packageName
        }
        startActivity(home)
    }
}
