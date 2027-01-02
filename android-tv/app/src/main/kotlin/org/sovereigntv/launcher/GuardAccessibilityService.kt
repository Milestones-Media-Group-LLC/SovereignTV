package org.sovereigntv.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.sovereigntv.policy.FamilyChore
import org.sovereigntv.policy.LaunchDecision
import org.sovereigntv.policy.ProfileSwitchDecision
import org.sovereigntv.policy.ProfileSwitchGuard
import org.sovereigntv.policy.SessionState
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
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var overlayController: OverlayController
    private var musicOverlayShown = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayController = OverlayController(this, windowManager)
        serviceScope.launch {
            combine(app.dashboardOverlayVisible, app.dashboardStore.snapshot) { visible, snap ->
                visible to snap
            }.collect { (visible, snap) ->
                if (visible) {
                    musicOverlayShown = true
                    val isGuest = engine.state.value is SessionState.GuestActive
                    val thermo = if (isGuest) null else withContext(Dispatchers.IO) { app.homeAssistantClient.fetchThermostatState() }
                    overlayController.showDashboardOverlay(
                        snapshot = snap,
                        onToggleChore = ::toggleChoreAndEmit,
                        onClose = { app.setDashboardOverlayVisible(false) },
                        thermostatState = thermo,
                        onAdjustThermostat = if (isGuest) null else { target ->
                            serviceScope.launch(Dispatchers.IO) { app.homeAssistantClient.setThermostatTarget(target) }
                        },
                    )
                } else if (musicOverlayShown) {
                    musicOverlayShown = false
                    overlayController.dismiss()
                }
            }
        }
        serviceScope.launch {
            app.cameraPipRequests.collect { entityId ->
                if (engine.state.value is SessionState.GuestActive) return@collect
                val jpeg = withContext(Dispatchers.IO) { app.homeAssistantClient.fetchCameraSnapshot(entityId) }
                if (engine.state.value !is SessionState.GuestActive) {
                    overlayController.showCameraPipOverlay(entityId, jpeg)
                }
            }
        }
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
        when (val decision = engine.evaluateAppLaunch(packageName, app.dashboardStore.snapshot.value)) {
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
            is LaunchDecision.RequireChoresComplete -> {
                engine.dispatch(
                    TvEvent.ChoresGateBlocked(now, packageName, decision.assignee, decision.remainingChores.size),
                )
                showChoresGate(packageName, decision.assignee)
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
        serviceScope.cancel()
        if (::overlayController.isInitialized) overlayController.dismiss()
        super.onDestroy()
    }

    private fun toggleChoreAndEmit(chore: FamilyChore) {
        app.dashboardStore.toggleChore(chore.id)?.let { updated ->
            engine.dispatch(TvEvent.ChoreToggled(Instant.now(), updated.id, updated.completed))
        }
    }

    private fun showChoresGate(packageName: String, assignee: String) {
        val remaining = app.dashboardStore.snapshot.value.incompleteChoresFor(assignee)
        if (remaining.isEmpty()) {
            overlayController.dismiss()
            return
        }
        overlayController.showFinishChoresOverlay(
            packageName = packageName,
            assignee = assignee,
            remainingChores = remaining,
            onToggleChore = { chore ->
                toggleChoreAndEmit(chore)
                showChoresGate(packageName, assignee)
            },
            onAdminOverride = {
                if (!app.adminPinStore.isConfigured()) {
                    engine.dispatch(TvEvent.AppPinUnlockDenied(Instant.now(), packageName, "chore_override", "admin_pin_unset"))
                    overlayController.showBlockedOverlay(packageName, "chore_override_admin_pin_unset", ::returnToLauncher)
                } else {
                    overlayController.showAdminPinPadOverlay(
                        title = "Admin Override ($assignee)",
                        subtitle = "Enter Admin PIN to unlock $packageName before chores are done.",
                        pinVerifier = { candidate -> app.adminPinStore.verify(candidate) },
                        onUnlocked = {
                            engine.unlockPackageForSession(packageName, Instant.now())
                            overlayController.dismiss()
                        },
                        onCancel = ::returnToLauncher,
                    )
                }
            },
            onBackHome = ::returnToLauncher,
        )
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
