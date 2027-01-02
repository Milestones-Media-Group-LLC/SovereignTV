package org.sovereigntv.policy

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant

/**
 * Pure, deterministic state-driven & event-driven policy engine for Sovereign TV.
 *
 * Security invariant (from tv-hero):
 *   "Loosening a rule always needs the Admin PIN/password; tightening never does."
 */
public class TvPolicyEngine(
    config: PolicyConfig,
    initialState: SessionState = SessionState.Locked,
) {
    @Volatile
    private var _config: PolicyConfig = config
    public val config: PolicyConfig
        get() = _config

    private val lock = Any()
    private val unlockedPackages = mutableSetOf<String>()

    private val _state = MutableStateFlow(initialState)
    public val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<TvEvent>(extraBufferCapacity = 64)
    public val events: SharedFlow<TvEvent> = _events.asSharedFlow()

    private val _ledger = mutableListOf<TvEvent>()
    public val ledger: List<TvEvent>
        get() = _ledger.toList()

    /** Updates a single app's Guest Mode policy in-place. */
    public fun updateGuestAppPolicy(packageName: String, policy: GuestAppPolicy) {
        synchronized(lock) {
            _config = _config.copy(guestAppPolicies = _config.guestAppPolicies + (packageName to policy))
        }
    }

    /** Replaces per-app, app-group, and chore-gate locks and clears stale session unlocks. */
    public fun updateAppLocks(
        lockedPackages: Set<String>,
        appGroups: List<AppGroup>,
        choreGatedPackages: Set<String> = _config.choreGatedPackages,
        choreGateProfiles: List<ChoreGateProfileRule> = _config.choreGateProfiles,
    ) {
        synchronized(lock) {
            _config = _config.copy(
                lockedPackages = lockedPackages,
                appGroups = appGroups,
                choreGatedPackages = choreGatedPackages,
                choreGateProfiles = choreGateProfiles,
            )
            unlockedPackages.clear()
        }
    }

    /** Grants a session-scoped Admin PIN unlock for [packageName] until lock/curfew/session change. */
    public fun unlockPackageForSession(packageName: String, timestamp: Instant = Instant.now()) {
        val source = synchronized(lock) {
            unlockedPackages.add(packageName)
            _config.pinLockSourceFor(packageName) ?: "chore_override"
        }
        dispatch(TvEvent.AppPinUnlockGranted(timestamp, packageName, source))
    }

    /** Evaluates whether [packageName] may be opened in the current [SessionState]. */
    public fun evaluateAppLaunch(
        packageName: String,
        dashboardSnapshot: FamilyDashboardSnapshot? = null,
    ): LaunchDecision =
        when (val current = _state.value) {
            SessionState.Locked -> LaunchDecision.Deny(packageName, "session_locked")
            is SessionState.CurfewEnforced -> LaunchDecision.Deny(packageName, "curfew_enforced")
            is SessionState.Maintenance -> LaunchDecision.Deny(packageName, "maintenance_mode")
            is SessionState.HouseholdActive -> checkPinLock(packageName)
                ?: checkChoresGate(packageName, current.profile, dashboardSnapshot)
                ?: evaluateHouseholdLaunch(packageName, current)
            is SessionState.GuestActive -> checkPinLock(packageName)
                ?: checkChoresGate(packageName, null, dashboardSnapshot)
                ?: evaluateGuestLaunch(packageName)
        }

    private fun checkPinLock(packageName: String): LaunchDecision.RequireAdminPin? {
        val source = _config.pinLockSourceFor(packageName) ?: return null
        val isUnlocked = synchronized(lock) { packageName in unlockedPackages }
        return if (isUnlocked) null else LaunchDecision.RequireAdminPin(packageName, source)
    }

    private fun checkChoresGate(
        packageName: String,
        activeProfile: HouseholdProfile?,
        dashboardSnapshot: FamilyDashboardSnapshot?,
    ): LaunchDecision.RequireChoresComplete? {
        if (dashboardSnapshot == null) return null
        val isUnlocked = synchronized(lock) { packageName in unlockedPackages }
        if (isUnlocked) return null
        val assignee = _config.choreGateAssigneeFor(packageName, activeProfile) ?: return null
        val remaining = dashboardSnapshot.incompleteChoresFor(assignee)
        return if (remaining.isNotEmpty()) {
            LaunchDecision.RequireChoresComplete(packageName, assignee, remaining)
        } else {
            null
        }
    }

    private fun evaluateHouseholdLaunch(
        packageName: String,
        active: SessionState.HouseholdActive,
    ): LaunchDecision {
        val limit = active.profile.dailyMinutesLimit
        if (limit != null && active.minutesUsedToday >= limit) {
            return LaunchDecision.Deny(packageName, "daily_budget_reached")
        }
        val allowed = active.profile.allowedPackages
        if (allowed != null && packageName !in allowed) {
            return LaunchDecision.Deny(packageName, "not_allowed_for_tier_${active.profile.tier.name.lowercase()}")
        }
        return LaunchDecision.AllowDirect(packageName)
    }

    private fun evaluateGuestLaunch(packageName: String): LaunchDecision =
        when (val policy = config.policyForGuest(packageName)) {
            GuestAppPolicy.StatelessLocal -> LaunchDecision.AllowDirect(packageName)
            is GuestAppPolicy.LockedProfile -> LaunchDecision.AllowLockedProfile(
                packageName = packageName,
                profileId = policy.profileId,
                profileLabel = policy.profileLabel,
                requirePinToSwitch = policy.requirePinToSwitch,
            )
            is GuestAppPolicy.CastOnly -> LaunchDecision.RequireCastOnly(
                packageName = packageName,
                protocols = policy.protocols,
                requirePairingPin = policy.requirePairingPin,
            )
            GuestAppPolicy.Blocked -> LaunchDecision.Deny(packageName, "blocked_in_guest_mode")
        }

    /** Processes [event], transitions [state] deterministically, and appends to [ledger]. */
    public fun dispatch(event: TvEvent) {
        record(event)

        when (event) {
            is TvEvent.SessionLocked -> {
                synchronized(lock) { unlockedPackages.clear() }
                _state.value = SessionState.Locked
            }
            is TvEvent.HouseholdSessionStarted -> {
                config.householdProfiles[event.profileId]?.let { profile ->
                    synchronized(lock) { unlockedPackages.clear() }
                    _state.value = SessionState.HouseholdActive(profile = profile)
                }
            }
            is TvEvent.GuestSessionStarted -> {
                synchronized(lock) { unlockedPackages.clear() }
                _state.value = SessionState.GuestActive(
                    sessionId = event.sessionId,
                    startedAt = event.timestamp,
                    expiresAt = event.expiresAt,
                )
            }
            is TvEvent.GuestSessionEnded -> {
                val current = _state.value
                if (current is SessionState.GuestActive && current.sessionId == event.sessionId) {
                    synchronized(lock) { unlockedPackages.clear() }
                    _state.value = SessionState.Locked
                }
            }
            is TvEvent.CurfewTriggered -> {
                synchronized(lock) { unlockedPackages.clear() }
                _state.value = SessionState.CurfewEnforced(
                    reason = event.reason,
                    triggeredAt = event.timestamp,
                )
            }
            is TvEvent.CurfewEnded -> {
                if (_state.value is SessionState.CurfewEnforced) {
                    _state.value = SessionState.Locked
                }
            }
            is TvEvent.MaintenanceEntered -> {
                _state.value = SessionState.Maintenance(enteredAt = event.timestamp)
            }
            is TvEvent.ScreenTimeTicked -> {
                val current = _state.value
                if (current is SessionState.HouseholdActive) {
                    _state.value = current.copy(
                        minutesUsedToday = current.minutesUsedToday + event.minutes,
                    )
                }
            }
            is TvEvent.AppLaunchRequested -> {
                when (val decision = evaluateAppLaunch(event.packageName)) {
                    is LaunchDecision.AllowDirect -> record(
                        TvEvent.AppLaunchAllowed(event.timestamp, event.packageName),
                    )
                    is LaunchDecision.AllowLockedProfile -> record(
                        TvEvent.AppLaunchAllowed(event.timestamp, event.packageName, decision.profileId),
                    )
                    is LaunchDecision.RequireCastOnly -> record(
                        TvEvent.CastOnlyPrompted(
                            event.timestamp,
                            event.packageName,
                            decision.protocols,
                            decision.requirePairingPin,
                        ),
                    )
                    is LaunchDecision.RequireAdminPin -> record(
                        TvEvent.AppPinUnlockDenied(
                            event.timestamp,
                            event.packageName,
                            decision.lockSource,
                            "admin_pin_required",
                        ),
                    )
                    is LaunchDecision.RequireChoresComplete -> record(
                        TvEvent.ChoresGateBlocked(
                            event.timestamp,
                            event.packageName,
                            decision.assignee,
                            decision.remainingChores.size,
                        ),
                    )
                    is LaunchDecision.Deny -> record(
                        TvEvent.AppLaunchDenied(event.timestamp, event.packageName, decision.reason),
                    )
                }
            }
            is TvEvent.ProfileSwitchAttempted -> {
                if (_state.value is SessionState.GuestActive) {
                    val policy = config.policyForGuest(event.packageName)
                    if (policy is GuestAppPolicy.LockedProfile && event.targetProfileId != policy.profileId) {
                        record(
                            TvEvent.ProfileSwitchBlocked(
                                timestamp = event.timestamp,
                                packageName = event.packageName,
                                lockedProfileId = policy.profileId,
                                attemptedProfileId = event.targetProfileId,
                            ),
                        )
                    }
                }
            }
            is TvEvent.LedgerErased -> {
                _ledger.clear()
                _ledger.add(event)
            }
            is TvEvent.AppLaunchAllowed,
            is TvEvent.CastOnlyPrompted,
            is TvEvent.AppLaunchDenied,
            is TvEvent.ProfileSwitchBlocked,
            is TvEvent.NetworkEgressBlocked,
            is TvEvent.AppPinUnlockGranted,
            is TvEvent.AppPinUnlockDenied,
            is TvEvent.ChoreToggled,
            is TvEvent.ChoresGateBlocked,
            is TvEvent.GuestSmartHomeBlocked,
            -> Unit
        }
    }

    public fun eraseLedger(timestamp: Instant) {
        dispatch(TvEvent.LedgerErased(timestamp))
    }

    private fun record(event: TvEvent) {
        _ledger.add(event)
        _events.tryEmit(event)
    }
}
