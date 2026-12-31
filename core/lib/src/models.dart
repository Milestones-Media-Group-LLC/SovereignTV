/// Household profile privilege tiers.
enum ProfileTier {
  adult,
  teen,
  child,
}

/// Supported local casting protocols when an app is configured as [CastOnly].
enum CastProtocol {
  googleCast,
  dial,
  airPlay,
  fCast,
}

/// Per-app access policy enforced during Guest Mode to prevent history contamination.
sealed class GuestAppPolicy {
  const GuestAppPolicy();
}

/// Allows guests to open the household's logged-in app, pinned to one designated profile.
final class LockedProfile extends GuestAppPolicy {
  const LockedProfile({
    required this.profileId,
    required this.profileLabel,
    this.requirePinToSwitch = true,
  });

  final String profileId;
  final String profileLabel;
  final bool requirePinToSwitch;

  @override
  String toString() =>
      'LockedProfile(profileId: $profileId, profileLabel: $profileLabel, requirePinToSwitch: $requirePinToSwitch)';
}

/// Disallows browsing the TV app directly; guests must cast from their own phone/account.
final class CastOnly extends GuestAppPolicy {
  const CastOnly({
    required this.protocols,
    this.requirePairingPin = true,
  });

  final Set<CastProtocol> protocols;
  final bool requirePairingPin;

  @override
  String toString() =>
      'CastOnly(protocols: $protocols, requirePairingPin: $requirePairingPin)';
}

/// Local-only app or input that carries no household account history (e.g., HDMI, Live TV).
final class StatelessLocal extends GuestAppPolicy {
  const StatelessLocal();

  @override
  String toString() => 'StatelessLocal()';
}

/// Hidden from the Guest launcher and denied at the launch gatekeeper.
final class Blocked extends GuestAppPolicy {
  const Blocked();

  @override
  String toString() => 'Blocked()';
}

/// Definition of a household profile.
final class HouseholdProfile {
  const HouseholdProfile({
    required this.id,
    required this.displayName,
    required this.tier,
    this.dailyMinutesLimit,
    this.allowedPackages,
  });

  final String id;
  final String displayName;
  final ProfileTier tier;
  final int? dailyMinutesLimit;

  /// Null means all installed apps are allowed for this profile.
  final Set<String>? allowedPackages;
}

/// Immutable top-level OS session state (single source of truth).
sealed class SessionState {
  const SessionState();
}

/// Idle screen with profile picker and zero user-app access.
final class Locked extends SessionState {
  const Locked();
}

/// Active household session governed by the profile's family tier and limits.
final class HouseholdActive extends SessionState {
  const HouseholdActive({
    required this.profile,
    this.minutesUsedToday = 0,
  });

  final HouseholdProfile profile;
  final int minutesUsedToday;

  HouseholdActive copyWith({int? minutesUsedToday}) => HouseholdActive(
        profile: profile,
        minutesUsedToday: minutesUsedToday ?? this.minutesUsedToday,
      );
}

/// Active guest session enforcing per-app [GuestAppPolicy] rules.
final class GuestActive extends SessionState {
  const GuestActive({
    required this.sessionId,
    required this.startedAt,
    this.expiresAt,
  });

  final String sessionId;
  final DateTime startedAt;
  final DateTime? expiresAt;
}

/// Hard bedtime/quiet-hours enforcement state.
final class CurfewEnforced extends SessionState {
  const CurfewEnforced({
    required this.reason,
    required this.triggeredAt,
  });

  final String reason;
  final DateTime triggeredAt;
}

/// Admin-only maintenance state for system updates, policy edits, and audit export.
final class Maintenance extends SessionState {
  const Maintenance({required this.enteredAt});

  final DateTime enteredAt;
}

/// Policy configuration owned locally on the device (data sovereignty).
final class PolicyConfig {
  const PolicyConfig({
    this.guestAppPolicies = const {},
    this.defaultGuestPolicy = const Blocked(),
    this.householdProfiles = const {},
    this.telemetryAllowed = false,
  });

  final Map<String, GuestAppPolicy> guestAppPolicies;
  final GuestAppPolicy defaultGuestPolicy;
  final Map<String, HouseholdProfile> householdProfiles;
  final bool telemetryAllowed;

  GuestAppPolicy policyForGuest(String packageName) =>
      guestAppPolicies[packageName] ?? defaultGuestPolicy;
}

/// Result of evaluating an app launch request against the current [SessionState].
sealed class LaunchDecision {
  const LaunchDecision();
}

final class AllowDirect extends LaunchDecision {
  const AllowDirect({required this.packageName});

  final String packageName;
}

final class AllowLockedProfile extends LaunchDecision {
  const AllowLockedProfile({
    required this.packageName,
    required this.profileId,
    required this.profileLabel,
    required this.requirePinToSwitch,
  });

  final String packageName;
  final String profileId;
  final String profileLabel;
  final bool requirePinToSwitch;
}

final class RequireCastOnly extends LaunchDecision {
  const RequireCastOnly({
    required this.packageName,
    required this.protocols,
    required this.requirePairingPin,
  });

  final String packageName;
  final Set<CastProtocol> protocols;
  final bool requirePairingPin;
}

final class DenyLaunch extends LaunchDecision {
  const DenyLaunch({
    required this.packageName,
    required this.reason,
  });

  final String packageName;
  final String reason;
}
