/// Request payload sent to `POST /v1/pair` matching `PairRequest` in sovereigntv.proto.
class PairRequestPayload {
  const PairRequestPayload({
    required this.pairingToken,
    required this.phoneDeviceId,
    required this.phoneDisplayName,
    required this.phoneCertFingerprintSha256,
  });

  final String pairingToken;
  final String phoneDeviceId;
  final String phoneDisplayName;
  final String phoneCertFingerprintSha256;

  Map<String, dynamic> toJson() => {
        'pairing_token': pairingToken,
        'phone_device_id': phoneDeviceId,
        'phone_display_name': phoneDisplayName,
        'phone_cert_fingerprint_sha256': phoneCertFingerprintSha256,
      };
}

/// Response from `POST /v1/pair` matching `PairResponse` in sovereigntv.proto.
class PairResponsePayload {
  const PairResponsePayload({
    required this.approved,
    required this.reason,
  });

  factory PairResponsePayload.fromJson(Map<String, dynamic> json) {
    return PairResponsePayload(
      approved: json['approved'] == true,
      reason: (json['reason'] as String?) ?? '',
    );
  }

  final bool approved;
  final String reason;
}

/// Snapshot returned by `GET /v1/state`.
class TvStateSnapshot {
  const TvStateSnapshot({
    required this.sessionState,
    required this.raw,
    this.profileId,
    this.sessionId,
    this.reason,
  });

  factory TvStateSnapshot.fromJson(Map<String, dynamic> json) {
    return TvStateSnapshot(
      sessionState: (json['state'] as String?) ??
          (json['session_state'] as String?) ??
          'unknown',
      profileId: json['profile_id'] as String?,
      sessionId: json['session_id'] as String?,
      reason: json['reason'] as String?,
      raw: Map<String, dynamic>.unmodifiable(json),
    );
  }

  final String sessionState;
  final String? profileId;
  final String? sessionId;
  final String? reason;
  final Map<String, dynamic> raw;
}

/// Per-app guest policy item sent to `POST /v1/policy`.
class GuestAppPolicyUpdate {
  const GuestAppPolicyUpdate({
    required this.packageName,
    required this.mode,
    this.displayName,
    this.profileLabel,
  });

  final String packageName;
  final String mode;
  final String? displayName;
  final String? profileLabel;

  Map<String, dynamic> toJson() => {
        'package_name': packageName,
        'mode': mode,
        if (displayName != null) 'display_name': displayName,
        if (profileLabel != null) 'profile_label': profileLabel,
      };
}

/// Result returned by `POST /v1/policy`.
class PolicyUpdateResponse {
  const PolicyUpdateResponse({
    required this.updated,
    required this.reason,
  });

  factory PolicyUpdateResponse.fromJson(Map<String, dynamic> json) {
    final updated = json.containsKey('updated')
        ? json['updated'] == true
        : json['applied'] != false;
    return PolicyUpdateResponse(
      updated: updated,
      reason: (json['reason'] as String?) ?? '',
    );
  }

  final bool updated;
  final String reason;
}

/// Response returned by `POST /v1/admin/pin`.
class AdminPinResponse {
  const AdminPinResponse({
    required this.configured,
    required this.rotated,
    this.error,
  });

  factory AdminPinResponse.fromJson(Map<String, dynamic> json) {
    return AdminPinResponse(
      configured: json['configured'] == true,
      rotated: json['rotated'] == true,
      error: json['error'] as String?,
    );
  }

  final bool configured;
  final bool rotated;
  final String? error;
}

/// Installed TV app entry returned by `GET /v1/apps`.
class TvInstalledApp {
  const TvInstalledApp({
    required this.packageName,
    required this.displayName,
    required this.mode,
  });

  factory TvInstalledApp.fromJson(Map<String, dynamic> json) {
    final pkg = (json['package_name'] as String?) ?? '';
    final name = (json['display_name'] as String?) ?? pkg;
    final mode = (json['mode'] as String?) ??
        (json['guest_mode'] as String?) ??
        'blocked';
    return TvInstalledApp(
      packageName: pkg,
      displayName: name,
      mode: mode,
    );
  }

  final String packageName;
  final String displayName;
  final String mode;

  Map<String, dynamic> toJson() => {
        'package_name': packageName,
        'display_name': displayName,
        'mode': mode,
      };
}

/// Snapshot returned by `GET /v1/apps`.
class InstalledAppsResponse {
  const InstalledAppsResponse({required this.apps});

  factory InstalledAppsResponse.fromJson(Map<String, dynamic> json) {
    final raw = json['apps'];
    if (raw is! List) {
      return const InstalledAppsResponse(apps: <TvInstalledApp>[]);
    }
    final parsed = <TvInstalledApp>[];
    for (final item in raw) {
      if (item is Map<String, dynamic>) {
        parsed.add(TvInstalledApp.fromJson(item));
      }
    }
    return InstalledAppsResponse(
      apps: List<TvInstalledApp>.unmodifiable(parsed),
    );
  }

  final List<TvInstalledApp> apps;
}
