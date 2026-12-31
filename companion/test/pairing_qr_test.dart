import 'package:flutter_test/flutter_test.dart';
import 'package:sovereign_tv_companion/src/pairing_qr.dart';

void main() {
  final validFp = List.filled(64, 'a').join();
  final now = DateTime.utc(2026, 12, 30, 18, 0);

  test('round-trips valid QR pairing URI', () {
    final original = QrPairingPayload(
      protocolVersion: 1,
      deviceId: 'living-room-tv',
      deviceName: 'Living Room TV',
      host: '192.168.1.42',
      tlsPort: 8766,
      tvCertFingerprintSha256: validFp,
      pairingToken: 'tok-abc123',
      expiresAt: now.add(const Duration(minutes: 2)),
    );

    final parsed = QrPairingPayload.parse(original.toUri().toString(), now: now);
    expect(parsed.deviceId, 'living-room-tv');
    expect(parsed.host, '192.168.1.42');
    expect(parsed.tlsPort, 8766);
    expect(parsed.tvCertFingerprintSha256, validFp);
    expect(parsed.pairingToken, 'tok-abc123');
  });

  test('rejects invalid scheme, bad fingerprint, and expired token', () {
    expect(
      () => QrPairingPayload.parse('https://example.com/pair'),
      throwsFormatException,
    );

    final badFp =
        'sovereigntv://pair?v=1&id=tv&host=10.0.0.2&port=8766&fp=short&tok=t&exp=${now.add(const Duration(minutes: 2)).millisecondsSinceEpoch}';
    expect(() => QrPairingPayload.parse(badFp, now: now), throwsFormatException);

    final expired =
        'sovereigntv://pair?v=1&id=tv&host=10.0.0.2&port=8766&fp=$validFp&tok=t&exp=${now.subtract(const Duration(seconds: 1)).millisecondsSinceEpoch}';
    expect(
      () => QrPairingPayload.parse(expired, now: now),
      throwsFormatException,
    );
  });
}
