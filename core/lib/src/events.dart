import 'models.dart';

/// Typed, immutable domain events for the local-only event bus and audit ledger.
sealed class TvEvent {
  const TvEvent({required this.timestamp});

  final DateTime timestamp;

  Map<String, Object?> toJson();
}

// --- Session events ---

final class SessionLocked extends TvEvent {
  const SessionLocked({required super.timestamp, this.reason = 'user'});

  final String reason;

  @override
  Map<String, Object?> toJson() => {
        'type': 'SessionLocked',
        'timestamp': timestamp.toIso8601String(),
        'reason': reason,
      };
}

final class HouseholdSessionStarted extends TvEvent {
  const HouseholdSessionStarted({
    required super.timestamp,
    required this.profileId,
  });

  final String profileId;

  @override
  Map<String, Object?> toJson() => {
        'type': 'HouseholdSessionStarted',
        'timestamp': timestamp.toIso8601String(),
        'profileId': profileId,
      };
}

final class GuestSessionStarted extends TvEvent {
  const GuestSessionStarted({
    required super.timestamp,
    required this.sessionId,
    this.expiresAt,
  });

  final String sessionId;
  final DateTime? expiresAt;

  @override
  Map<String, Object?> toJson() => {
        'type': 'GuestSessionStarted',
        'timestamp': timestamp.toIso8601String(),
        'sessionId': sessionId,
        'expiresAt': expiresAt?.toIso8601String(),
      };
}

final class GuestSessionEnded extends TvEvent {
  const GuestSessionEnded({
    required super.timestamp,
    required this.sessionId,
    required this.reason,
  });

  final String sessionId;
  final String reason;

  @override
  Map<String, Object?> toJson() => {
        'type': 'GuestSessionEnded',
        'timestamp': timestamp.toIso8601String(),
        'sessionId': sessionId,
        'reason': reason,
      };
}

final class CurfewTriggered extends TvEvent {
  const CurfewTriggered({
    required super.timestamp,
    required this.reason,
  });

  final String reason;

  @override
  Map<String, Object?> toJson() => {
        'type': 'CurfewTriggered',
        'timestamp': timestamp.toIso8601String(),
        'reason': reason,
      };
}

final class CurfewEnded extends TvEvent {
  const CurfewEnded({required super.timestamp});

  @override
  Map<String, Object?> toJson() => {
        'type': 'CurfewEnded',
        'timestamp': timestamp.toIso8601String(),
      };
}

final class MaintenanceEntered extends TvEvent {
  const MaintenanceEntered({required super.timestamp});

  @override
  Map<String, Object?> toJson() => {
        'type': 'MaintenanceEntered',
        'timestamp': timestamp.toIso8601String(),
      };
}

// --- Access & guest-isolation events ---

final class AppLaunchRequested extends TvEvent {
  const AppLaunchRequested({
    required super.timestamp,
    required this.packageName,
  });

  final String packageName;

  @override
  Map<String, Object?> toJson() => {
        'type': 'AppLaunchRequested',
        'timestamp': timestamp.toIso8601String(),
        'packageName': packageName,
      };
}

final class AppLaunchAllowed extends TvEvent {
  const AppLaunchAllowed({
    required super.timestamp,
    required this.packageName,
    this.lockedProfileId,
  });

  final String packageName;
  final String? lockedProfileId;

  @override
  Map<String, Object?> toJson() => {
        'type': 'AppLaunchAllowed',
        'timestamp': timestamp.toIso8601String(),
        'packageName': packageName,
        'lockedProfileId': lockedProfileId,
      };
}

final class CastOnlyPrompted extends TvEvent {
  const CastOnlyPrompted({
    required super.timestamp,
    required this.packageName,
    required this.protocols,
    required this.requirePairingPin,
  });

  final String packageName;
  final Set<CastProtocol> protocols;
  final bool requirePairingPin;

  @override
  Map<String, Object?> toJson() => {
        'type': 'CastOnlyPrompted',
        'timestamp': timestamp.toIso8601String(),
        'packageName': packageName,
        'protocols': protocols.map((p) => p.name).toList()..sort(),
        'requirePairingPin': requirePairingPin,
      };
}

final class AppLaunchDenied extends TvEvent {
  const AppLaunchDenied({
    required super.timestamp,
    required this.packageName,
    required this.reason,
  });

  final String packageName;
  final String reason;

  @override
  Map<String, Object?> toJson() => {
        'type': 'AppLaunchDenied',
        'timestamp': timestamp.toIso8601String(),
        'packageName': packageName,
        'reason': reason,
      };
}

final class ProfileSwitchAttempted extends TvEvent {
  const ProfileSwitchAttempted({
    required super.timestamp,
    required this.packageName,
    required this.targetProfileId,
  });

  final String packageName;
  final String targetProfileId;

  @override
  Map<String, Object?> toJson() => {
        'type': 'ProfileSwitchAttempted',
        'timestamp': timestamp.toIso8601String(),
        'packageName': packageName,
        'targetProfileId': targetProfileId,
      };
}

final class ProfileSwitchBlocked extends TvEvent {
  const ProfileSwitchBlocked({
    required super.timestamp,
    required this.packageName,
    required this.lockedProfileId,
    required this.attemptedProfileId,
  });

  final String packageName;
  final String lockedProfileId;
  final String attemptedProfileId;

  @override
  Map<String, Object?> toJson() => {
        'type': 'ProfileSwitchBlocked',
        'timestamp': timestamp.toIso8601String(),
        'packageName': packageName,
        'lockedProfileId': lockedProfileId,
        'attemptedProfileId': attemptedProfileId,
      };
}

final class ScreenTimeTicked extends TvEvent {
  const ScreenTimeTicked({
    required super.timestamp,
    required this.minutes,
  });

  final int minutes;

  @override
  Map<String, Object?> toJson() => {
        'type': 'ScreenTimeTicked',
        'timestamp': timestamp.toIso8601String(),
        'minutes': minutes,
      };
}

// --- Data sovereignty & privacy events ---

final class NetworkEgressBlocked extends TvEvent {
  const NetworkEgressBlocked({
    required super.timestamp,
    required this.packageName,
    required this.host,
    required this.reason,
  });

  final String packageName;
  final String host;
  final String reason;

  @override
  Map<String, Object?> toJson() => {
        'type': 'NetworkEgressBlocked',
        'timestamp': timestamp.toIso8601String(),
        'packageName': packageName,
        'host': host,
        'reason': reason,
      };
}

final class LedgerErased extends TvEvent {
  const LedgerErased({required super.timestamp});

  @override
  Map<String, Object?> toJson() => {
        'type': 'LedgerErased',
        'timestamp': timestamp.toIso8601String(),
      };
}
