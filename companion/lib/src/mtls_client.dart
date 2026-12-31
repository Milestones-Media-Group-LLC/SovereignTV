import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';

import 'paired_tv_store.dart';
import 'pairing_qr.dart';

final RegExp _sha256HexPattern = RegExp(r'^[0-9a-f]{64}$');

/// Computes the lowercase hex SHA-256 fingerprint of an X.509 certificate's DER bytes.
String computeCertSha256Hex(List<int> derBytes) {
  return sha256.convert(derBytes).toString().toLowerCase();
}

/// Constant-time comparison for equal-length ASCII/hex strings.
bool constantTimeEquals(String a, String b) {
  if (a.length != b.length) {
    return false;
  }
  var diff = 0;
  for (var i = 0; i < a.length; i++) {
    diff |= a.codeUnitAt(i) ^ b.codeUnitAt(i);
  }
  return diff == 0;
}

/// Verifies a server [X509Certificate] against a pinned SHA-256 hex digest.
///
/// Strictly rejects any mismatch (zero TOFU).
bool verifyPinnedCertificate(
  X509Certificate cert,
  String expectedFingerprintSha256,
) {
  final normalizedExpected = expectedFingerprintSha256.trim().toLowerCase();
  if (!_sha256HexPattern.hasMatch(normalizedExpected)) {
    return false;
  }
  final der = cert.der;
  if (der.isEmpty) {
    return false;
  }
  final actual = computeCertSha256Hex(der);
  return constantTimeEquals(actual, normalizedExpected);
}

/// Base exception for pinned mTLS companion transport errors.
class MtlsClientException implements Exception {
  const MtlsClientException(this.message, {this.statusCode, this.cause});

  final String message;
  final int? statusCode;
  final Object? cause;

  @override
  String toString() => statusCode == null
      ? 'MtlsClientException: $message'
      : 'MtlsClientException($statusCode): $message';
}

/// Thrown when the TV's TLS certificate SHA-256 fingerprint does not match the pin.
class MtlsPinMismatchException extends MtlsClientException {
  const MtlsPinMismatchException({
    required this.expectedFingerprint,
    this.observedFingerprint,
  }) : super('Server TLS certificate fingerprint does not match pinned QR value.');

  final String expectedFingerprint;
  final String? observedFingerprint;
}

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

/// Strictly pinned mTLS HTTP client for talking to SovereignTV on the LAN.
///
/// Uses `SecurityContext(withTrustedRoots: false)` so every server certificate
/// (including CA-signed certificates) is validated exclusively against the
/// pinned SHA-256 fingerprint from the TV's QR code — zero TOFU.
class PinnedMtlsClient {
  PinnedMtlsClient({
    required this.host,
    required this.tlsPort,
    required String pinnedFingerprintSha256,
    List<int>? clientCertificateChainBytes,
    List<int>? clientPrivateKeyBytes,
    this.connectionTimeout = const Duration(seconds: 10),
    this.requestTimeout = const Duration(seconds: 30),
  }) : pinnedFingerprintSha256 = pinnedFingerprintSha256.trim().toLowerCase() {
    if (host.trim().isEmpty) {
      throw ArgumentError.value(host, 'host', 'Host must not be empty.');
    }
    if (tlsPort < 1 || tlsPort > 65535) {
      throw ArgumentError.value(tlsPort, 'tlsPort', 'Invalid TLS port.');
    }
    if (!_sha256HexPattern.hasMatch(this.pinnedFingerprintSha256)) {
      throw ArgumentError.value(
        pinnedFingerprintSha256,
        'pinnedFingerprintSha256',
        'Must be a 64-character SHA-256 hex digest.',
      );
    }

    final context = SecurityContext(withTrustedRoots: false);
    if (clientCertificateChainBytes != null && clientPrivateKeyBytes != null) {
      context.useCertificateChainBytes(clientCertificateChainBytes);
      context.usePrivateKeyBytes(clientPrivateKeyBytes);
    }

    _httpClient = HttpClient(context: context)
      ..connectionTimeout = connectionTimeout
      ..badCertificateCallback = _handleCertificate;
  }

  factory PinnedMtlsClient.fromQrPayload(
    QrPairingPayload payload, {
    List<int>? clientCertificateChainBytes,
    List<int>? clientPrivateKeyBytes,
    Duration connectionTimeout = const Duration(seconds: 10),
    Duration requestTimeout = const Duration(seconds: 30),
  }) {
    return PinnedMtlsClient(
      host: payload.host,
      tlsPort: payload.tlsPort,
      pinnedFingerprintSha256: payload.tvCertFingerprintSha256,
      clientCertificateChainBytes: clientCertificateChainBytes,
      clientPrivateKeyBytes: clientPrivateKeyBytes,
      connectionTimeout: connectionTimeout,
      requestTimeout: requestTimeout,
    );
  }

  factory PinnedMtlsClient.fromPairedTv(
    PairedTv tv, {
    List<int>? clientCertificateChainBytes,
    List<int>? clientPrivateKeyBytes,
    Duration connectionTimeout = const Duration(seconds: 10),
    Duration requestTimeout = const Duration(seconds: 30),
  }) {
    return PinnedMtlsClient(
      host: tv.host,
      tlsPort: tv.tlsPort,
      pinnedFingerprintSha256: tv.tvCertFingerprintSha256,
      clientCertificateChainBytes: clientCertificateChainBytes,
      clientPrivateKeyBytes: clientPrivateKeyBytes,
      connectionTimeout: connectionTimeout,
      requestTimeout: requestTimeout,
    );
  }

  final String host;
  final int tlsPort;
  final String pinnedFingerprintSha256;
  final Duration connectionTimeout;
  final Duration requestTimeout;

  late final HttpClient _httpClient;
  String? _lastRejectedFingerprint;
  bool _closed = false;

  bool _handleCertificate(X509Certificate cert, String peerHost, int peerPort) {
    final matchesPin = verifyPinnedCertificate(cert, pinnedFingerprintSha256);
    if (!matchesPin) {
      _lastRejectedFingerprint =
          cert.der.isEmpty ? null : computeCertSha256Hex(cert.der);
      return false;
    }
    _lastRejectedFingerprint = null;
    return true;
  }

  /// Sends a `PairRequest` to `POST /v1/pair` over pinned mTLS.
  ///
  /// Rejects expired QR payloads before opening a socket.
  Future<PairResponsePayload> pair({
    required QrPairingPayload qrPayload,
    required String phoneDeviceId,
    required String phoneDisplayName,
    required String phoneCertFingerprintSha256,
    DateTime? now,
  }) async {
    final checkTime = (now ?? DateTime.now().toUtc()).toUtc();
    if (qrPayload.isExpiredAt(checkTime)) {
      throw const MtlsClientException('Pairing QR code has expired.');
    }
    if (!constantTimeEquals(
      qrPayload.tvCertFingerprintSha256.trim().toLowerCase(),
      pinnedFingerprintSha256,
    )) {
      throw MtlsPinMismatchException(
        expectedFingerprint: pinnedFingerprintSha256,
        observedFingerprint: qrPayload.tvCertFingerprintSha256,
      );
    }

    final body = PairRequestPayload(
      pairingToken: qrPayload.pairingToken,
      phoneDeviceId: phoneDeviceId,
      phoneDisplayName: phoneDisplayName,
      phoneCertFingerprintSha256: phoneCertFingerprintSha256.trim().toLowerCase(),
    ).toJson();

    final json = await _sendJson('POST', '/v1/pair', body: body);
    return PairResponsePayload.fromJson(json);
  }

  /// Fetches the current TV session & policy state from `GET /v1/state`.
  Future<TvStateSnapshot> fetchState() async {
    final json = await _sendJson('GET', '/v1/state');
    return TvStateSnapshot.fromJson(json);
  }

  /// Pushes a Guest Mode per-app policy update to `POST /v1/policy`.
  Future<PolicyUpdateResponse> updateGuestPolicy(
    GuestAppPolicyUpdate policy,
  ) async {
    final json = await _sendJson('POST', '/v1/policy', body: policy.toJson());
    return PolicyUpdateResponse.fromJson(json);
  }

  Future<Map<String, dynamic>> _sendJson(
    String method,
    String path, {
    Map<String, dynamic>? body,
  }) async {
    if (_closed) {
      throw const MtlsClientException('PinnedMtlsClient has been closed.');
    }
    _lastRejectedFingerprint = null;
    final uri = Uri(scheme: 'https', host: host, port: tlsPort, path: path);

    try {
      final request = await _httpClient
          .openUrl(method, uri)
          .timeout(connectionTimeout);
      request.headers.set(HttpHeaders.acceptHeader, 'application/json');
      if (body != null) {
        final encoded = utf8.encode(jsonEncode(body));
        request.headers.contentType = ContentType.json;
        request.headers.contentLength = encoded.length;
        request.add(encoded);
      }

      final response = await request.close().timeout(requestTimeout);
      final responseText = await utf8.decodeStream(response);

      if (response.statusCode < 200 || response.statusCode >= 300) {
        throw MtlsClientException(
          'TV returned HTTP ${response.statusCode}: $responseText',
          statusCode: response.statusCode,
        );
      }
      if (responseText.trim().isEmpty) {
        return const <String, dynamic>{};
      }
      final decoded = jsonDecode(responseText);
      if (decoded is! Map<String, dynamic>) {
        throw const MtlsClientException('Expected JSON object response from TV.');
      }
      return decoded;
    } on HandshakeException {
      if (_lastRejectedFingerprint != null) {
        throw MtlsPinMismatchException(
          expectedFingerprint: pinnedFingerprintSha256,
          observedFingerprint: _lastRejectedFingerprint,
        );
      }
      throw const MtlsClientException(
        'TLS handshake failed with TV (certificate pin or mTLS rejected).',
      );
    } on MtlsClientException {
      rethrow;
    } on Object catch (error) {
      throw MtlsClientException(
        'Failed to communicate with TV at $host:$tlsPort: $error',
        cause: error,
      );
    }
  }

  void close({bool force = false}) {
    _closed = true;
    _httpClient.close(force: force);
  }
}
