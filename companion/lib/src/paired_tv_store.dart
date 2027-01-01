import 'dart:convert';

import 'pairing_qr.dart';

final RegExp _sha256HexPattern = RegExp(r'^[0-9a-f]{64}$');

/// Immutable record of a paired SovereignTV device with its pinned TLS cert.
class PairedTv {
  PairedTv({
    required this.deviceId,
    required this.deviceName,
    required this.host,
    required this.tlsPort,
    required String tvCertFingerprintSha256,
    DateTime? pairedAt,
  })  : tvCertFingerprintSha256 = tvCertFingerprintSha256.trim().toLowerCase(),
        pairedAt = (pairedAt ?? DateTime.now().toUtc()).toUtc() {
    if (deviceId.trim().isEmpty) {
      throw ArgumentError.value(deviceId, 'deviceId', 'Must not be empty.');
    }
    if (host.trim().isEmpty) {
      throw ArgumentError.value(host, 'host', 'Must not be empty.');
    }
    if (tlsPort < 1 || tlsPort > 65535) {
      throw ArgumentError.value(
        tlsPort,
        'tlsPort',
        'Port must be between 1 and 65535.',
      );
    }
    if (!_sha256HexPattern.hasMatch(this.tvCertFingerprintSha256)) {
      throw ArgumentError.value(
        tvCertFingerprintSha256,
        'tvCertFingerprintSha256',
        'Must be a 64-character lowercase SHA-256 hex digest.',
      );
    }
  }

  factory PairedTv.fromPairingPayload(
    QrPairingPayload payload, {
    DateTime? pairedAt,
  }) {
    return PairedTv(
      deviceId: payload.deviceId,
      deviceName: payload.deviceName,
      host: payload.host,
      tlsPort: payload.tlsPort,
      tvCertFingerprintSha256: payload.tvCertFingerprintSha256,
      pairedAt: pairedAt,
    );
  }

  factory PairedTv.fromJson(Map<String, dynamic> json) {
    final deviceId = json['deviceId'];
    final deviceName = json['deviceName'];
    final host = json['host'];
    final tlsPort = json['tlsPort'];
    final fingerprint = json['tvCertFingerprintSha256'];
    final pairedAtMs = json['pairedAtEpochMs'];

    if (deviceId is! String ||
        deviceName is! String ||
        host is! String ||
        tlsPort is! int ||
        fingerprint is! String) {
      throw const FormatException('Invalid PairedTv JSON object.');
    }

    return PairedTv(
      deviceId: deviceId,
      deviceName: deviceName,
      host: host,
      tlsPort: tlsPort,
      tvCertFingerprintSha256: fingerprint,
      pairedAt: pairedAtMs is int
          ? DateTime.fromMillisecondsSinceEpoch(pairedAtMs, isUtc: true)
          : null,
    );
  }

  final String deviceId;
  final String deviceName;
  final String host;
  final int tlsPort;
  final String tvCertFingerprintSha256;
  final DateTime pairedAt;

  Map<String, dynamic> toJson() => {
        'deviceId': deviceId,
        'deviceName': deviceName,
        'host': host,
        'tlsPort': tlsPort,
        'tvCertFingerprintSha256': tvCertFingerprintSha256,
        'pairedAtEpochMs': pairedAt.millisecondsSinceEpoch,
      };
}

/// Local in-memory and JSON-serializable store for paired SovereignTV devices.
class PairedTvStore {
  PairedTvStore({
    Iterable<PairedTv> initialTvs = const [],
    String? activeDeviceId,
  }) {
    for (final tv in initialTvs) {
      _tvs[tv.deviceId] = tv;
    }
    if (activeDeviceId != null && _tvs.containsKey(activeDeviceId)) {
      _activeDeviceId = activeDeviceId;
    } else if (_tvs.isNotEmpty) {
      _activeDeviceId = _tvs.keys.first;
    }
  }

  factory PairedTvStore.fromJson(Map<String, dynamic> json) {
    final rawTvs = json['tvs'];
    if (rawTvs is! List) {
      throw const FormatException('Missing or invalid "tvs" list.');
    }
    final parsedTvs = <PairedTv>[];
    for (final entry in rawTvs) {
      if (entry is! Map<String, dynamic>) {
        throw const FormatException('Each paired TV entry must be a JSON map.');
      }
      parsedTvs.add(PairedTv.fromJson(entry));
    }
    final activeId = json['activeDeviceId'];
    return PairedTvStore(
      initialTvs: parsedTvs,
      activeDeviceId: activeId is String ? activeId : null,
    );
  }

  factory PairedTvStore.fromJsonString(String raw) {
    final decoded = jsonDecode(raw);
    if (decoded is! Map<String, dynamic>) {
      throw const FormatException('PairedTvStore JSON root must be an object.');
    }
    return PairedTvStore.fromJson(decoded);
  }

  final Map<String, PairedTv> _tvs = <String, PairedTv>{};
  String? _activeDeviceId;

  List<PairedTv> get tvs => List<PairedTv>.unmodifiable(_tvs.values);

  bool get isEmpty => _tvs.isEmpty;

  bool get isNotEmpty => _tvs.isNotEmpty;

  String? get activeDeviceId => _activeDeviceId;

  PairedTv? get activeTv =>
      _activeDeviceId == null ? null : _tvs[_activeDeviceId];

  PairedTv? findById(String deviceId) => _tvs[deviceId];

  void upsert(PairedTv tv, {bool setActive = true}) {
    _tvs[tv.deviceId] = tv;
    if (setActive || _activeDeviceId == null) {
      _activeDeviceId = tv.deviceId;
    }
  }

  bool setActive(String deviceId) {
    if (!_tvs.containsKey(deviceId)) {
      return false;
    }
    _activeDeviceId = deviceId;
    return true;
  }

  bool remove(String deviceId) {
    final removed = _tvs.remove(deviceId) != null;
    if (removed && _activeDeviceId == deviceId) {
      _activeDeviceId = _tvs.isEmpty ? null : _tvs.keys.first;
    }
    return removed;
  }

  void clear() {
    _tvs.clear();
    _activeDeviceId = null;
  }

  Map<String, dynamic> toJson() => {
        'version': 1,
        'activeDeviceId': _activeDeviceId,
        'tvs': _tvs.values.map((tv) => tv.toJson()).toList(growable: false),
      };

  String toJsonString() => jsonEncode(toJson());
}
