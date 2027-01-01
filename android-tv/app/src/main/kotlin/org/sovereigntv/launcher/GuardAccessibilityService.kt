package org.sovereigntv.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import org.sovereigntv.policy.LaunchDecision
import org.sovereigntv.policy.ProfileSwitchDecision
import org.sovereigntv.policy.ProfileSwitchGuard
import org.sovereigntv.policy.TvEvent
import java.time.Instant

/**
 * Event-driven foreground gatekeeper running as an AccessibilityService.
 *
 * - Reacts to `TYPE_WINDOW_STATE_CHANGED` and `TYPE_WINDOW_CONTENT_CHANGED` for locked-profile
 *   profile-picker detection via [ProfileSwitchGuard].
 * - Renders `CastOnly`, `Blocked`, `LockedProfile` banner, and D-Pad Admin PIN pad overlays
 *   immediately via [OverlayController] (`TYPE_ACCESSIBILITY_OVERLAY`).
 */
class GuardAccessibilityService : AccessibilityService() {

    private val app by lazy { application as SovereignTvApp }
    private val engine by lazy { app.engine }
    private val profileSwitchGuard by lazy { ProfileSwitchGuard(engine) }
    private lateinit var overlayController: OverlayController

    override fun onServiceConnected() {
        super.onServiceConnected()
        val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayController = OverlayController(this, windowManager)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }
        val packageName = event.packageName?.toString() ?: return

        if (packageName == this.packageName) {
            overlayController.dismiss()
            return
        }

        val cues = buildList {
            event.text?.forEach { charSeq -> add(charSeq.toString()) }
            event.contentDescription?.let { add(it.toString()) }
        }
        if (cues.isNotEmpty()) {
            when (val switchDecision = profileSwitchGuard.evaluateWindowCues(packageName, cues)) {
                is ProfileSwitchDecision.RequireAdminPin -> {
                    if (!app.adminPinStore.isConfigured()) {
                        overlayController.showBlockedOverlay(
                            packageName = packageName,
                            reason = "profile_switch_blocked_admin_pin_unset",
                            onBackHome = ::returnToLauncher,
                        )
                    } else {
                        overlayController.showAdminPinPadOverlay(
                            title = "Profile Switch Blocked",
                            subtitle = "Locked to \"${switchDecision.lockedProfileLabel}\" in Guest Mode. Enter Admin PIN to switch profiles.",
                            pinVerifier = { candidate -> app.adminPinStore.verify(candidate) },
                            onUnlocked = { overlayController.dismiss() },
                            onCancel = ::returnToLauncher,
                        )
                    }
                    return
                }
                ProfileSwitchDecision.Allowed -> Unit
            }
        }

        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return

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
            is LaunchDecision.RequireAdminPin -> {
                if (!app.adminPinStore.isConfigured()) {
                    engine.dispatch(TvEvent.AppPinUnlockDenied(now, packageName, decision.lockSource, "admin_pin_unset"))
                    overlayController.showBlockedOverlay(
                        packageName = packageName,
                        reason = "app_pin_lock_admin_pin_unset",
                        onBackHome = ::returnToLauncher,
                    )
                } else {
                    overlayController.showAdminPinPadOverlay(
                        title = "App Locked (${decision.lockSource})",
                        subtitle = "Enter Admin PIN to unlock $packageName for this session.",
                        pinVerifier = { candidate -> app.adminPinStore.verify(candidate) },
                        onUnlocked = {
                            engine.unlockPackageForSession(packageName, Instant.now())
                            overlayController.dismiss()
                        },
                        onCancel = {
                            engine.dispatch(TvEvent.AppPinUnlockDenied(Instant.now(), packageName, decision.lockSource, "cancelled"))
                            returnToLauncher()
                        },
                    )
                }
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
