package org.sovereigntv.policy

import java.time.Instant

/** Decision returned by [ProfileSwitchGuard] when inspecting a `LockedProfile` app screen. */
public sealed interface ProfileSwitchDecision {
    public data object Allowed : ProfileSwitchDecision

    public data class RequireAdminPin(
        val packageName: String,
        val lockedProfileId: String,
        val lockedProfileLabel: String,
        val attemptedProfileId: String,
    ) : ProfileSwitchDecision
}

/**
 * Pure-Kotlin profile-switch detector for Guest Mode `LockedProfile` apps (e.g. Netflix, Disney+).
 *
 * When a guest opens a profile picker or attempts to switch away from the pinned profile,
 * dispatches [TvEvent.ProfileSwitchAttempted] so [TvPolicyEngine] emits
 * [TvEvent.ProfileSwitchBlocked] and returns [ProfileSwitchDecision.RequireAdminPin].
 */
public class ProfileSwitchGuard(
    private val engine: TvPolicyEngine,
    private val clock: () -> Instant = Instant::now,
) {
    /**
     * Evaluates an explicit profile selection [attemptedProfileId] inside [packageName].
     */
    public fun evaluateProfileSelection(
        packageName: String,
        attemptedProfileId: String,
    ): ProfileSwitchDecision {
        if (engine.state.value !is SessionState.GuestActive) {
            return ProfileSwitchDecision.Allowed
        }
        val policy = engine.config.policyForGuest(packageName) as? GuestAppPolicy.LockedProfile
            ?: return ProfileSwitchDecision.Allowed

        if (attemptedProfileId == policy.profileId || !policy.requirePinToSwitch) {
            return ProfileSwitchDecision.Allowed
        }

        engine.dispatch(
            TvEvent.ProfileSwitchAttempted(
                timestamp = clock(),
                packageName = packageName,
                targetProfileId = attemptedProfileId,
            ),
        )
        return ProfileSwitchDecision.RequireAdminPin(
            packageName = packageName,
            lockedProfileId = policy.profileId,
            lockedProfileLabel = policy.profileLabel,
            attemptedProfileId = attemptedProfileId,
        )
    }

    /**
     * Inspects visible accessibility text cues (e.g. `"Who's watching?"`, `"Switch Profile"`)
     * for [packageName] and triggers [evaluateProfileSelection] if a profile-switch UI is detected.
     */
    public fun evaluateWindowCues(
        packageName: String,
        visibleTextCues: Collection<String>,
    ): ProfileSwitchDecision {
        if (engine.state.value !is SessionState.GuestActive) {
            return ProfileSwitchDecision.Allowed
        }
        val policy = engine.config.policyForGuest(packageName) as? GuestAppPolicy.LockedProfile
            ?: return ProfileSwitchDecision.Allowed
        if (!policy.requirePinToSwitch) {
            return ProfileSwitchDecision.Allowed
        }

        val normalizedCues = visibleTextCues.map { it.trim().lowercase() }
        val triggered = normalizedCues.any { cue ->
            PROFILE_PICKER_CUES.any { marker -> cue.contains(marker) }
        }
        if (!triggered) {
            return ProfileSwitchDecision.Allowed
        }

        return evaluateProfileSelection(
            packageName = packageName,
            attemptedProfileId = "profile_picker",
        )
    }

    public companion object {
        private val PROFILE_PICKER_CUES: Set<String> = setOf(
            "who's watching",
            "whos watching",
            "switch profile",
            "manage profiles",
            "edit profiles",
            "add profile",
            "choose profile",
            "select profile",
        )
    }
}
