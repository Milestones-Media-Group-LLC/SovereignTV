package org.sovereigntv.policy

import java.time.Instant

/**
 * Typed, immutable domain events pushed onto the local-only event bus and append-only ledger.
 */
public sealed interface TvEvent {
    public val timestamp: Instant

    // --- Session transitions ---
    public data class SessionLocked(
        override val timestamp: Instant,
        val reason: String = "user",
    ) : TvEvent

    public data class HouseholdSessionStarted(
        override val timestamp: Instant,
        val profileId: String,
    ) : TvEvent

    public data class GuestSessionStarted(
        override val timestamp: Instant,
        val sessionId: String,
        val expiresAt: Instant? = null,
    ) : TvEvent

    public data class GuestSessionEnded(
        override val timestamp: Instant,
        val sessionId: String,
        val reason: String,
    ) : TvEvent

    public data class CurfewTriggered(
        override val timestamp: Instant,
        val reason: String,
    ) : TvEvent

    public data class CurfewEnded(override val timestamp: Instant) : TvEvent

    public data class MaintenanceEntered(override val timestamp: Instant) : TvEvent

    // --- Access & anti-contamination enforcement ---
    public data class AppLaunchRequested(
        override val timestamp: Instant,
        val packageName: String,
    ) : TvEvent

    public data class AppLaunchAllowed(
        override val timestamp: Instant,
        val packageName: String,
        val lockedProfileId: String? = null,
    ) : TvEvent

    public data class CastOnlyPrompted(
        override val timestamp: Instant,
        val packageName: String,
        val protocols: Set<CastProtocol>,
        val requirePairingPin: Boolean,
    ) : TvEvent

    public data class AppLaunchDenied(
        override val timestamp: Instant,
        val packageName: String,
        val reason: String,
    ) : TvEvent

    public data class ProfileSwitchAttempted(
        override val timestamp: Instant,
        val packageName: String,
        val targetProfileId: String,
    ) : TvEvent

    public data class ProfileSwitchBlocked(
        override val timestamp: Instant,
        val packageName: String,
        val lockedProfileId: String,
        val attemptedProfileId: String,
    ) : TvEvent

    public data class ScreenTimeTicked(
        override val timestamp: Instant,
        val minutes: Int,
    ) : TvEvent

    // --- Data sovereignty & privacy ---
    public data class NetworkEgressBlocked(
        override val timestamp: Instant,
        val packageName: String,
        val host: String,
        val reason: String,
    ) : TvEvent

    public data class LedgerErased(override val timestamp: Instant) : TvEvent

    // --- App/group PIN locks & Family Dashboard ---
    public data class AppPinUnlockGranted(
        override val timestamp: Instant,
        val packageName: String,
        val lockSource: String,
    ) : TvEvent

    public data class AppPinUnlockDenied(
        override val timestamp: Instant,
        val packageName: String,
        val lockSource: String,
        val reason: String,
    ) : TvEvent

    public data class ChoreToggled(
        override val timestamp: Instant,
        val choreId: String,
        val completed: Boolean,
    ) : TvEvent

    public data class ChoresGateBlocked(
        override val timestamp: Instant,
        val packageName: String,
        val assignee: String,
        val remainingCount: Int,
    ) : TvEvent

    public data class GuestSmartHomeBlocked(
        override val timestamp: Instant,
        val action: String,
        val entityId: String,
    ) : TvEvent
}
