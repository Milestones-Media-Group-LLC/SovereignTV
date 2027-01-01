import 'dart:convert';

/// Known event types from `TvEvent` in `proto/sovereigntv/v1/sovereigntv.proto`.
enum AuditEventType {
  sessionLocked,
  householdSessionStarted,
  guestSessionStarted,
  guestSessionEnded,
  appLaunchAllowed,
  castOnlyPrompted,
  appLaunchDenied,
  profileSwitchBlocked,
  networkEgressBlocked,
  curfewTriggered,
  ledgerErased,
  unknown,
}

AuditEventType parseAuditEventType(String raw) => switch (raw) {
      'session_locked' => AuditEventType.sessionLocked,
      'household_session_started' => AuditEventType.householdSessionStarted,
      'guest_session_started' => AuditEventType.guestSessionStarted,
      'guest_session_ended' => AuditEventType.guestSessionEnded,
      'app_launch_allowed' => AuditEventType.appLaunchAllowed,
      'cast_only_prompted' => AuditEventType.castOnlyPrompted,
      'app_launch_denied' => AuditEventType.appLaunchDenied,
      'profile_switch_blocked' => AuditEventType.profileSwitchBlocked,
      'network_egress_blocked' => AuditEventType.networkEgressBlocked,
      'curfew_triggered' => AuditEventType.curfewTriggered,
      'ledger_erased' => AuditEventType.ledgerErased,
      _ => AuditEventType.unknown,
    };

/// Single entry from the TV's local append-only audit ledger (`GET /v1/audit`).
class AuditEvent {
  const AuditEvent({
    required this.timestamp,
    required this.type,
    required this.rawType,
    required this.details,
  });

  factory AuditEvent.fromJson(Map<String, dynamic> json) {
    final tsMs = json['timestamp_epoch_ms'];
    final rawType = (json['type'] as String?) ?? 'unknown';
    final rawDetails = json['details'];
    final details = rawDetails is Map<String, dynamic>
        ? Map<String, dynamic>.unmodifiable(rawDetails)
        : const <String, dynamic>{};

    return AuditEvent(
      timestamp: DateTime.fromMillisecondsSinceEpoch(
        tsMs is int ? tsMs : 0,
        isUtc: true,
      ),
      type: parseAuditEventType(rawType),
      rawType: rawType,
      details: details,
    );
  }

  final DateTime timestamp;
  final AuditEventType type;
  final String rawType;
  final Map<String, dynamic> details;

  String get displayTitle => switch (type) {
        AuditEventType.sessionLocked => 'SessionLocked',
        AuditEventType.householdSessionStarted => 'HouseholdSessionStarted',
        AuditEventType.guestSessionStarted => 'GuestSessionStarted',
        AuditEventType.guestSessionEnded => 'GuestSessionEnded',
        AuditEventType.appLaunchAllowed => 'AppLaunchAllowed',
        AuditEventType.castOnlyPrompted => 'CastOnlyPrompted',
        AuditEventType.appLaunchDenied => 'AppLaunchDenied',
        AuditEventType.profileSwitchBlocked => 'ProfileSwitchBlocked',
        AuditEventType.networkEgressBlocked => 'NetworkEgressBlocked',
        AuditEventType.curfewTriggered => 'CurfewTriggered',
        AuditEventType.ledgerErased => 'LedgerErased',
        AuditEventType.unknown => rawType,
      };

  String get summary {
    final pkg = details['package_name'] as String?;
    final host = details['host'] as String?;
    final reason = details['reason'] as String?;
    final lockedProfile = details['locked_profile_id'] as String?;
    final attemptedProfile = details['attempted_profile_id'] as String?;
    final profileId = details['profile_id'] as String?;
    final sessionId = details['session_id'] as String?;

    return switch (type) {
      AuditEventType.appLaunchAllowed => lockedProfile != null
          ? '${pkg ?? 'app'} (profile: $lockedProfile)'
          : (pkg ?? 'App launch allowed'),
      AuditEventType.castOnlyPrompted =>
        '${pkg ?? 'app'} — cast-only prompt shown',
      AuditEventType.appLaunchDenied =>
        '${pkg ?? 'app'}${reason != null ? ' ($reason)' : ''}',
      AuditEventType.profileSwitchBlocked =>
        '${pkg ?? 'app'}: blocked switch ${lockedProfile ?? '?'} -> ${attemptedProfile ?? '?'}',
      AuditEventType.networkEgressBlocked =>
        '${host ?? 'unknown host'} (${pkg ?? 'system'})${reason != null ? ' — $reason' : ''}',
      AuditEventType.sessionLocked => reason ?? 'TV session locked',
      AuditEventType.householdSessionStarted =>
        'Profile: ${profileId ?? 'unknown'}',
      AuditEventType.guestSessionStarted =>
        'Guest session ${sessionId ?? ''}'.trim(),
      AuditEventType.guestSessionEnded =>
        'Guest session ${sessionId ?? ''} ended${reason != null ? ' ($reason)' : ''}'
            .trim(),
      AuditEventType.curfewTriggered => reason ?? 'Curfew enforced',
      AuditEventType.ledgerErased => 'Audit ledger erased (tombstone)',
      AuditEventType.unknown =>
        details.isEmpty ? rawType : jsonEncode(details),
    };
  }

  Map<String, dynamic> toJson() => {
        'timestamp_epoch_ms': timestamp.millisecondsSinceEpoch,
        'type': rawType,
        'details': details,
      };
}

/// Snapshot returned by `GET /v1/audit`.
class AuditLedgerResponse {
  const AuditLedgerResponse({required this.events});

  factory AuditLedgerResponse.fromJson(Map<String, dynamic> json) {
    final rawEvents = json['events'];
    if (rawEvents is! List) {
      return const AuditLedgerResponse(events: <AuditEvent>[]);
    }
    final parsed = <AuditEvent>[];
    for (final item in rawEvents) {
      if (item is Map<String, dynamic>) {
        parsed.add(AuditEvent.fromJson(item));
      }
    }
    return AuditLedgerResponse(events: List<AuditEvent>.unmodifiable(parsed));
  }

  final List<AuditEvent> events;

  Map<String, dynamic> toJson() => {
        'events': events.map((e) => e.toJson()).toList(growable: false),
      };

  String toPrettyJson() => const JsonEncoder.withIndent('  ').convert(toJson());
}

/// Result returned by `POST /v1/audit/erase`.
class AuditEraseResponse {
  const AuditEraseResponse({
    required this.erased,
    this.tombstoneTimestamp,
  });

  factory AuditEraseResponse.fromJson(Map<String, dynamic> json) {
    final tsMs = json['tombstone_timestamp_epoch_ms'];
    return AuditEraseResponse(
      erased: json['erased'] == true,
      tombstoneTimestamp: tsMs is int
          ? DateTime.fromMillisecondsSinceEpoch(tsMs, isUtc: true)
          : null,
    );
  }

  final bool erased;
  final DateTime? tombstoneTimestamp;
}
