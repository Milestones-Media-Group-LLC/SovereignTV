import 'dart:convert';
import 'dart:io';

import 'audit_models.dart';
import 'dashboard_models.dart';
import 'mtls_models.dart';
import 'mtls_pinning.dart';
import 'paired_tv_store.dart';
import 'pairing_qr.dart';
import 'smart_home_models.dart';

export 'audit_models.dart';
export 'dashboard_models.dart';
export 'mtls_models.dart';
export 'mtls_pinning.dart';
export 'smart_home_models.dart';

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
    this.options = const MtlsClientOptions(),
  }) : pinnedFingerprintSha256 = pinnedFingerprintSha256.trim().toLowerCase() {
    if (host.trim().isEmpty) {
      throw ArgumentError.value(host, 'host', 'Host must not be empty.');
    }
    if (tlsPort < 1 || tlsPort > 65535) {
      throw ArgumentError.value(tlsPort, 'tlsPort', 'Invalid TLS port.');
    }
    if (!sha256HexPattern.hasMatch(this.pinnedFingerprintSha256)) {
      throw ArgumentError.value(
        pinnedFingerprintSha256,
        'pinnedFingerprintSha256',
        'Must be a 64-character SHA-256 hex digest.',
      );
    }

    final context = SecurityContext(withTrustedRoots: false);
    final certBytes = options.clientCertificateChainBytes;
    final keyBytes = options.clientPrivateKeyBytes;
    if (certBytes != null && keyBytes != null) {
      context.useCertificateChainBytes(certBytes);
      context.usePrivateKeyBytes(keyBytes);
    }

    _httpClient = HttpClient(context: context)
      ..connectionTimeout = options.connectionTimeout
      ..badCertificateCallback = _handleCertificate;
  }

  factory PinnedMtlsClient.fromQrPayload(
    QrPairingPayload payload, {
    MtlsClientOptions options = const MtlsClientOptions(),
  }) =>
      PinnedMtlsClient(
        host: payload.host,
        tlsPort: payload.tlsPort,
        pinnedFingerprintSha256: payload.tvCertFingerprintSha256,
        options: options,
      );

  factory PinnedMtlsClient.fromPairedTv(
    PairedTv tv, {
    MtlsClientOptions options = const MtlsClientOptions(),
  }) =>
      PinnedMtlsClient(
        host: tv.host,
        tlsPort: tv.tlsPort,
        pinnedFingerprintSha256: tv.tvCertFingerprintSha256,
        options: options,
      );

  final String host;
  final int tlsPort;
  final String pinnedFingerprintSha256;
  final MtlsClientOptions options;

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
    return PairResponsePayload.fromJson(
      await _sendJson('POST', '/v1/pair', body: body),
    );
  }

  Future<TvStateSnapshot> fetchState() async =>
      TvStateSnapshot.fromJson(await _sendJson('GET', '/v1/state'));

  Future<PolicyUpdateResponse> updateGuestPolicy(
    GuestAppPolicyUpdate policy,
  ) async =>
      PolicyUpdateResponse.fromJson(
        await _sendJson('POST', '/v1/policy', body: policy.toJson()),
      );

  Future<AuditLedgerResponse> fetchAuditLedger({int limit = 100}) async {
    if (limit < 1) throw ArgumentError.value(limit, 'limit', 'Must be >= 1.');
    return AuditLedgerResponse.fromJson(
      await _sendJson('GET', '/v1/audit', queryParameters: {'limit': '$limit'}),
    );
  }

  Future<AuditEraseResponse> eraseAuditLedger() async =>
      AuditEraseResponse.fromJson(
        await _sendJson('POST', '/v1/audit/erase', body: const {}),
      );

  Future<AdminPinResponse> setAdminPin({
    required String newPin,
    String? currentPin,
  }) async {
    if (!RegExp(r'^\d{4,8}$').hasMatch(newPin)) {
      throw ArgumentError('Admin PIN must be 4 to 8 digits.');
    }
    final payload = <String, dynamic>{
      'new_pin': newPin,
      if (currentPin != null && currentPin.isNotEmpty)
        'current_pin': currentPin,
    };
    return AdminPinResponse.fromJson(
      await _sendJson('POST', '/v1/admin/pin', body: payload),
    );
  }

  Future<InstalledAppsResponse> fetchInstalledApps() async =>
      InstalledAppsResponse.fromJson(await _sendJson('GET', '/v1/apps'));

  Future<FamilyDashboardSnapshot> fetchDashboard() async =>
      FamilyDashboardSnapshot.fromJson(await _sendJson('GET', '/v1/dashboard'));

  Future<FamilyDashboardSnapshot> saveDashboard({
    List<FamilyCalendarEvent>? events,
    List<FamilyChore>? chores,
    String? icsText,
  }) async {
    final payload = <String, dynamic>{
      if (events != null)
        'events': events.map((e) => e.toJson()).toList(growable: false),
      if (chores != null)
        'chores': chores.map((c) => c.toJson()).toList(growable: false),
      if (icsText != null && icsText.trim().isNotEmpty) 'ics_text': icsText,
    };
    return FamilyDashboardSnapshot.fromJson(
      await _sendJson('POST', '/v1/dashboard', body: payload),
    );
  }

  Future<ChoreToggleResult> toggleChore(
    String choreId, {
    bool? completed,
  }) async =>
      ChoreToggleResult.fromJson(
        await _sendJson(
          'POST',
          '/v1/dashboard/chore/toggle',
          body: {'chore_id': choreId, 'completed': ?completed},
        ),
      );

  Future<DashboardOverlayResult> setDashboardOverlay({
    required bool visible,
  }) async =>
      DashboardOverlayResult.fromJson(
        await _sendJson('POST', '/v1/dashboard/overlay', body: {'visible': visible}),
      );

  Future<AppLocksConfig> fetchAppLocks() async =>
      AppLocksConfig.fromJson(await _sendJson('GET', '/v1/locks'));

  Future<AppLocksConfig> saveAppLocks(AppLocksConfig config) async =>
      AppLocksConfig.fromJson(
        await _sendJson('POST', '/v1/locks', body: config.toJson()),
      );

  /// Fetches safe LAN Home Assistant bridge config (`GET /v1/smarthome/config`).
  Future<SmartHomeConfig> fetchSmartHomeConfig() async =>
      SmartHomeConfig.fromJson(await _sendJson('GET', '/v1/smarthome/config'));

  /// Saves LAN Home Assistant bridge config (`POST /v1/smarthome/config`).
  Future<SmartHomeConfig> saveSmartHomeConfig(
    SmartHomeConfig config, {
    String? accessToken,
  }) async =>
      SmartHomeConfig.fromJson(
        await _sendJson(
          'POST',
          '/v1/smarthome/config',
          body: config.toSaveJson(accessToken: accessToken),
        ),
      );

  /// Sends a voice command (`POST /v1/voice/command`).
  Future<VoiceCommandResult> sendVoiceCommand(
    String command, {
    String? arg,
  }) async =>
      VoiceCommandResult.fromJson(
        await _sendJson(
          'POST',
          '/v1/voice/command',
          body: {'command': command, 'arg': ?arg},
        ),
      );

  Future<Map<String, dynamic>> _decodeResponse(
    HttpClientResponse response,
  ) async {
    final text = await utf8.decodeStream(response);
    if (response.statusCode < 200 || response.statusCode >= 300) {
      throw MtlsClientException(
        'TV returned HTTP ${response.statusCode}: $text',
        statusCode: response.statusCode,
      );
    }
    if (text.trim().isEmpty) return const <String, dynamic>{};
    final decoded = jsonDecode(text);
    if (decoded is! Map<String, dynamic>) {
      throw const MtlsClientException('Expected JSON object response from TV.');
    }
    return decoded;
  }

  Future<Map<String, dynamic>> _sendJson(
    String method,
    String path, {
    Map<String, dynamic>? body,
    Map<String, String>? queryParameters,
  }) async {
    if (_closed) {
      throw const MtlsClientException('PinnedMtlsClient has been closed.');
    }
    _lastRejectedFingerprint = null;
    final uri = Uri(
      scheme: 'https',
      host: host,
      port: tlsPort,
      path: path,
      queryParameters: queryParameters,
    );

    try {
      final request = await _httpClient
          .openUrl(method, uri)
          .timeout(options.connectionTimeout);
      request.headers.set(HttpHeaders.acceptHeader, 'application/json');
      if (body != null) {
        final encoded = utf8.encode(jsonEncode(body));
        request.headers.contentType = ContentType.json;
        request.headers.contentLength = encoded.length;
        request.add(encoded);
      }
      final response = await request.close().timeout(options.requestTimeout);
      return await _decodeResponse(response);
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
