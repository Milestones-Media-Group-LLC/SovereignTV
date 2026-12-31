/// Parsed QR pairing payload scanned from SovereignTV's on-screen QR code.
///
/// Format:
/// `sovereigntv://pair?v=1&id=...&name=...&host=...&port=8766&fp=...&tok=...&exp=...`
class QrPairingPayload {
  const QrPairingPayload({
    required this.protocolVersion,
    required this.deviceId,
    required this.deviceName,
    required this.host,
    required this.tlsPort,
    required this.tvCertFingerprintSha256,
    required this.pairingToken,
    required this.expiresAt,
  });

  final int protocolVersion;
  final String deviceId;
  final String deviceName;
  final String host;
  final int tlsPort;
  final String tvCertFingerprintSha256;
  final String pairingToken;
  final DateTime expiresAt;

  bool isExpiredAt(DateTime now) => !expiresAt.isAfter(now);

  Uri toUri() => Uri(
        scheme: 'sovereigntv',
        host: 'pair',
        queryParameters: {
          'v': protocolVersion.toString(),
          'id': deviceId,
          'name': deviceName,
          'host': host,
          'port': tlsPort.toString(),
          'fp': tvCertFingerprintSha256,
          'tok': pairingToken,
          'exp': expiresAt.millisecondsSinceEpoch.toString(),
        },
      );

  static QrPairingPayload parse(String raw, {DateTime? now}) {
    final uri = Uri.tryParse(raw.trim());
    if (uri == null || uri.scheme != 'sovereigntv' || uri.host != 'pair') {
      throw const FormatException('Invalid SovereignTV pairing QR code.');
    }

    final q = uri.queryParameters;
    final version = int.tryParse(q['v'] ?? '');
    final port = int.tryParse(q['port'] ?? '');
    final expMs = int.tryParse(q['exp'] ?? '');
    final deviceId = q['id'] ?? '';
    final deviceName = q['name'] ?? 'SovereignTV';
    final host = q['host'] ?? '';
    final fp = (q['fp'] ?? '').toLowerCase();
    final token = q['tok'] ?? '';

    if (version == null || version < 1) {
      throw const FormatException('Unsupported pairing protocol version.');
    }
    if (deviceId.isEmpty || host.isEmpty || token.isEmpty) {
      throw const FormatException('Missing required pairing parameters.');
    }
    if (port == null || port < 1 || port > 65535) {
      throw const FormatException('Invalid TLS port in pairing QR code.');
    }
    if (!RegExp(r'^[0-9a-f]{64}$').hasMatch(fp)) {
      throw const FormatException(
        'Invalid SHA-256 certificate fingerprint in pairing QR code.',
      );
    }
    if (expMs == null) {
      throw const FormatException('Missing expiration timestamp.');
    }

    final payload = QrPairingPayload(
      protocolVersion: version,
      deviceId: deviceId,
      deviceName: deviceName,
      host: host,
      tlsPort: port,
      tvCertFingerprintSha256: fp,
      pairingToken: token,
      expiresAt: DateTime.fromMillisecondsSinceEpoch(expMs, isUtc: true),
    );

    if (now != null && payload.isExpiredAt(now)) {
      throw const FormatException('Pairing QR code has expired.');
    }

    return payload;
  }
}
