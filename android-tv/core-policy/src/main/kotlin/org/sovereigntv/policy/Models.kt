package org.sovereigntv.policy

import java.time.Instant

/** Household profile privilege tiers. */
public enum class ProfileTier {
    ADULT,
    TEEN,
    CHILD,
}

/** Supported local casting protocols when an app is configured as [GuestAppPolicy.CastOnly]. */
public enum class CastProtocol {
    GOOGLE_CAST,
    DIAL,
    AIR_PLAY,
    F_CAST,
}

/**
 * Per-app access policy enforced during Guest Mode to prevent history contamination.
 */
public sealed interface GuestAppPolicy {
    /** Launches the household's logged-in app pinned to one designated guest/shared profile. */
    public data class LockedProfile(
        val profileId: String,
        val profileLabel: String,
        val requirePinToSwitch: Boolean = true,
    ) : GuestAppPolicy

    /** Blocks direct TV browsing; guests cast from their own phone/account instead. */
    public data class CastOnly(
        val protocols: Set<CastProtocol>,
        val requirePairingPin: Boolean = true,
    ) : GuestAppPolicy

    /** Local-only app or input carrying no household account history (e.g., HDMI, Live TV). */
    public data object StatelessLocal : GuestAppPolicy

    /** Hidden from Guest Mode launcher and denied at the Accessibility gatekeeper. */
    public data object Blocked : GuestAppPolicy
}

public data class HouseholdProfile(
    val id: String,
    val displayName: String,
    val tier: ProfileTier,
    val dailyMinutesLimit: Int? = null,
    val allowedPackages: Set<String>? = null,
    val requireChoresComplete: Boolean = false,
    val choreAssignee: String? = null,
)

/**
 * Single source of truth for the entire TV launcher, guard overlay, and cast receiver.
 */
public sealed interface SessionState {
    public data object Locked : SessionState

    public data class HouseholdActive(
        val profile: HouseholdProfile,
        val minutesUsedToday: Int = 0,
    ) : SessionState

    public data class GuestActive(
        val sessionId: String,
        val startedAt: Instant,
        val expiresAt: Instant? = null,
    ) : SessionState

    public data class CurfewEnforced(
        val reason: String,
        val triggeredAt: Instant,
    ) : SessionState

    public data class Maintenance(
        val enteredAt: Instant,
    ) : SessionState
}

/** Named group of apps sharing a single Admin PIN and/or chore-gate lock toggle. */
public data class AppGroup(
    val id: String,
    val name: String,
    val packages: Set<String>,
    val requirePin: Boolean = true,
    val requireChoresComplete: Boolean = false,
    val choreAssignee: String? = null,
)

/** Per-profile chore-gate rule blocking app launches until the assigned child's chores are done. */
public data class ChoreGateProfileRule(
    val profileId: String,
    val assignee: String,
    val requireChoresComplete: Boolean = true,
)

/**
 * Local-only policy configuration owned exclusively by the household.
 */
public data class PolicyConfig(
    val guestAppPolicies: Map<String, GuestAppPolicy> = emptyMap(),
    val defaultGuestPolicy: GuestAppPolicy = GuestAppPolicy.Blocked,
    val householdProfiles: Map<String, HouseholdProfile> = emptyMap(),
    val telemetryAllowed: Boolean = false,
    val lockedPackages: Set<String> = emptySet(),
    val appGroups: List<AppGroup> = emptyList(),
    val choreGatedPackages: Set<String> = emptySet(),
    val choreGateProfiles: List<ChoreGateProfileRule> = emptyList(),
) {
    public fun policyForGuest(packageName: String): GuestAppPolicy =
        guestAppPolicies[packageName] ?: defaultGuestPolicy

    /** Returns `"app"` or `"group:<name>"` when [packageName] requires an Admin PIN, else `null`. */
    public fun pinLockSourceFor(packageName: String): String? {
        if (packageName in lockedPackages) return "app"
        val group = appGroups.firstOrNull { it.requirePin && packageName in it.packages }
        return group?.let { "group:${it.name}" }
    }

    /** Returns the chore assignee name if [packageName] or [activeProfile] is chore-gated, else `null`. */
    public fun choreGateAssigneeFor(packageName: String, activeProfile: HouseholdProfile?): String? {
        if (activeProfile != null) {
            val rule = choreGateProfiles.firstOrNull { it.profileId == activeProfile.id && it.requireChoresComplete }
            if (rule != null) return rule.assignee.ifBlank { activeProfile.displayName }
            if (activeProfile.requireChoresComplete) {
                return activeProfile.choreAssignee?.takeIf(String::isNotBlank) ?: activeProfile.displayName
            }
        }
        val fallbackAssignee = activeProfile?.choreAssignee?.takeIf(String::isNotBlank)
            ?: activeProfile?.displayName ?: "Family"
        if (packageName in choreGatedPackages) return fallbackAssignee
        val group = appGroups.firstOrNull { it.requireChoresComplete && packageName in it.packages }
        return group?.let { it.choreAssignee?.takeIf(String::isNotBlank) ?: fallbackAssignee }
    }
}

/** Result returned by the launch gatekeeper for any app window change or launch request. */
public sealed interface LaunchDecision {
    public data class AllowDirect(val packageName: String) : LaunchDecision

    public data class AllowLockedProfile(
        val packageName: String,
        val profileId: String,
        val profileLabel: String,
        val requirePinToSwitch: Boolean,
    ) : LaunchDecision

    public data class RequireCastOnly(
        val packageName: String,
        val protocols: Set<CastProtocol>,
        val requirePairingPin: Boolean,
    ) : LaunchDecision

    public data class RequireAdminPin(
        val packageName: String,
        val lockSource: String,
    ) : LaunchDecision

    public data class RequireChoresComplete(
        val packageName: String,
        val assignee: String,
        val remainingChores: List<FamilyChore>,
    ) : LaunchDecision

    public data class Deny(
        val packageName: String,
        val reason: String,
    ) : LaunchDecision
}

/**
 * Exponential PIN lockout helper (inspired by family-home-tv: 1m → 2m → 4m → 5m).
 */
public object PinLockoutPolicy {
    public fun lockoutMinutesForFailures(consecutiveFailures: Int): Int = when {
        consecutiveFailures < 3 -> 0
        consecutiveFailures == 3 -> 1
        consecutiveFailures == 4 -> 2
        consecutiveFailures == 5 -> 4
        else -> 5
    }
}
