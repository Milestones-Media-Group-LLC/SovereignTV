import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:sovereign_tv_companion/src/mtls_client.dart';
import 'package:sovereign_tv_companion/src/paired_tv_store.dart';
import 'package:sovereign_tv_companion/src/pairing_qr.dart';

class _EphemeralCert {
  _EphemeralCert({
    required this.certPemPath,
    required this.keyPemPath,
    required this.fingerprintSha256,
  });

  final String certPemPath;
  final String keyPemPath;
  final String fingerprintSha256;
}

_EphemeralCert _generateSelfSignedEcCert(Directory dir, String prefix) {
  final certPath = '${dir.path}/$prefix.cert.pem';
  final keyPath = '${dir.path}/$prefix.key.pem';
  final result = Process.runSync(
    'openssl',
    [
      'req',
      '-x509',
      '-newkey',
      'ec',
      '-pkeyopt',
      'ec_paramgen_curve:prime256v1',
      '-keyout',
      keyPath,
      '-out',
      certPath,
      '-days',
      '1',
      '-nodes',
      '-subj',
      '/CN=127.0.0.1',
    ],
  );
  if (result.exitCode != 0) {
    throw StateError('openssl failed: ${result.stderr}');
  }

  final pem = File(certPath).readAsStringSync();
  final base64Body = pem
      .split('\n')
      .where((line) => !line.startsWith('-----') && line.trim().isNotEmpty)
      .join();
  final derBytes = base64Decode(base64Body);
  return _EphemeralCert(
    certPemPath: certPath,
    keyPemPath: keyPath,
    fingerprintSha256: computeCertSha256Hex(derBytes),
  );
}

void main() {
  late Directory tempDir;
  late _EphemeralCert serverCert;
  late _EphemeralCert rogueCert;

  setUpAll(() {
    tempDir = Directory.systemTemp.createTempSync('sovereigntv_mtls_test_');
    serverCert = _generateSelfSignedEcCert(tempDir, 'tv_server');
    rogueCert = _generateSelfSignedEcCert(tempDir, 'rogue_server');
  });

  tearDownAll(() {
    if (tempDir.existsSync()) {
      tempDir.deleteSync(recursive: true);
    }
  });

  group('PinnedMtlsClient', () {
    test('accepts matching SHA-256 pinned cert for pair, state, and policy',
        () async {
      final serverContext = SecurityContext()
        ..useCertificateChain(serverCert.certPemPath)
        ..usePrivateKey(serverCert.keyPemPath);

      final receivedPaths = <String>[];
      Map<String, dynamic>? receivedPairBody;
      Map<String, dynamic>? receivedPolicyBody;
      Map<String, dynamic>? receivedPinBody;

      final server = await HttpServer.bindSecure(
        InternetAddress.loopbackIPv4,
        0,
        serverContext,
      );
      server.listen((request) async {
        receivedPaths.add('${request.method} ${request.uri.path}');
        final rawBody = await utf8.decodeStream(request);
        if (request.uri.path == '/v1/pair') {
          receivedPairBody = jsonDecode(rawBody) as Map<String, dynamic>;
          request.response
            ..statusCode = HttpStatus.ok
            ..headers.contentType = ContentType.json
            ..write(jsonEncode({'approved': true, 'reason': 'Allowed on TV'}));
        } else if (request.uri.path == '/v1/state') {
          request.response
            ..statusCode = HttpStatus.ok
            ..headers.contentType = ContentType.json
            ..write(jsonEncode({'state': 'guest_active', 'session_id': 's-1'}));
        } else if (request.uri.path == '/v1/policy') {
          receivedPolicyBody = jsonDecode(rawBody) as Map<String, dynamic>;
          request.response
            ..statusCode = HttpStatus.ok
            ..headers.contentType = ContentType.json
            ..write(jsonEncode({'updated': true}));
        } else if (request.uri.path == '/v1/audit') {
          request.response
            ..statusCode = HttpStatus.ok
            ..headers.contentType = ContentType.json
            ..write(
              jsonEncode({
                'events': [
                  {
                    'timestamp_epoch_ms': 1767182400000,
                    'type': 'profile_switch_blocked',
                    'details': {
                      'package_name': 'com.netflix.ninja',
                      'locked_profile_id': 'guest',
                      'attempted_profile_id': 'adult',
                    },
                  },
                  {
                    'timestamp_epoch_ms': 1767182405000,
                    'type': 'network_egress_blocked',
                    'details': {
                      'package_name': 'com.vendor.telemetry',
                      'host': 'metrics.vendor.invalid',
                      'reason': 'dns_blocklist',
                    },
                  },
                ],
              }),
            );
        } else if (request.uri.path == '/v1/audit/erase') {
          request.response
            ..statusCode = HttpStatus.ok
            ..headers.contentType = ContentType.json
            ..write(
              jsonEncode({
                'erased': true,
                'tombstone_timestamp_epoch_ms': 1767182500000,
              }),
            );
        } else if (request.uri.path == '/v1/admin/pin') {
          receivedPinBody = jsonDecode(rawBody) as Map<String, dynamic>;
          request.response
            ..statusCode = HttpStatus.ok
            ..headers.contentType = ContentType.json
            ..write(
              jsonEncode({
                'configured': true,
                'rotated': receivedPinBody?.containsKey('current_pin') == true,
              }),
            );
        } else if (request.uri.path == '/v1/apps') {
          request.response
            ..statusCode = HttpStatus.ok
            ..headers.contentType = ContentType.json
            ..write(
              jsonEncode({
                'apps': [
                  {
                    'package_name': 'com.netflix.ninja',
                    'display_name': 'Netflix',
                    'mode': 'locked_profile',
                  },
                  {
                    'package_name': 'com.google.android.youtube.tv',
                    'display_name': 'YouTube',
                    'guest_mode': 'cast_only',
                  },
                ],
              }),
            );
        } else {
          request.response.statusCode = HttpStatus.notFound;
        }
        await request.response.close();
      });

      final now = DateTime.utc(2026, 12, 31, 12, 0);
      final qr = QrPairingPayload(
        protocolVersion: 1,
        deviceId: 'living-room-tv',
        deviceName: 'Living Room TV',
        host: InternetAddress.loopbackIPv4.address,
        tlsPort: server.port,
        tvCertFingerprintSha256: serverCert.fingerprintSha256,
        pairingToken: 'single-use-tok-99',
        expiresAt: now.add(const Duration(minutes: 2)),
      );

      final client = PinnedMtlsClient.fromQrPayload(qr);
      try {
        final pairResponse = await client.pair(
          qrPayload: qr,
          phoneDeviceId: 'phone-1',
          phoneDisplayName: 'Pixel Phone',
          phoneCertFingerprintSha256: List.filled(64, 'b').join(),
          now: now,
        );
        expect(pairResponse.approved, isTrue);
        expect(pairResponse.reason, 'Allowed on TV');
        expect(receivedPairBody?['pairing_token'], 'single-use-tok-99');
        expect(receivedPairBody?['phone_device_id'], 'phone-1');

        final state = await client.fetchState();
        expect(state.sessionState, 'guest_active');
        expect(state.sessionId, 's-1');

        final policyResult = await client.updateGuestPolicy(
          const GuestAppPolicyUpdate(
            packageName: 'com.netflix.ninja',
            displayName: 'Netflix',
            mode: 'locked_profile',
            profileLabel: 'Guest',
          ),
        );
        expect(policyResult.updated, isTrue);
        expect(receivedPolicyBody?['package_name'], 'com.netflix.ninja');
        expect(receivedPolicyBody?['mode'], 'locked_profile');

        final audit = await client.fetchAuditLedger(limit: 50);
        expect(audit.events.length, 2);
        expect(audit.events[0].type, AuditEventType.profileSwitchBlocked);
        expect(audit.events[0].details['package_name'], 'com.netflix.ninja');
        expect(audit.events[1].type, AuditEventType.networkEgressBlocked);
        expect(audit.events[1].details['host'], 'metrics.vendor.invalid');

        final eraseResult = await client.eraseAuditLedger();
        expect(eraseResult.erased, isTrue);
        expect(
          eraseResult.tombstoneTimestamp?.millisecondsSinceEpoch,
          1767182500000,
        );

        final pinRes = await client.setAdminPin(
          newPin: '739152',
          currentPin: '482910',
        );
        expect(pinRes.configured, isTrue);
        expect(pinRes.rotated, isTrue);
        expect(receivedPinBody?['new_pin'], '739152');
        expect(receivedPinBody?['current_pin'], '482910');

        final appsRes = await client.fetchInstalledApps();
        expect(appsRes.apps.length, 2);
        expect(appsRes.apps[0].packageName, 'com.netflix.ninja');
        expect(appsRes.apps[0].mode, 'locked_profile');
        expect(appsRes.apps[1].mode, 'cast_only');

        expect(
          receivedPaths,
          [
            'POST /v1/pair',
            'GET /v1/state',
            'POST /v1/policy',
            'GET /v1/audit',
            'POST /v1/audit/erase',
            'POST /v1/admin/pin',
            'GET /v1/apps',
          ],
        );
      } finally {
        client.close(force: true);
        await server.close(force: true);
      }
    });

    test('strictly rejects mismatched SHA-256 cert fingerprint (zero TOFU)',
        () async {
      final serverContext = SecurityContext()
        ..useCertificateChain(serverCert.certPemPath)
        ..usePrivateKey(serverCert.keyPemPath);

      var serverRequestCount = 0;
      final server = await HttpServer.bindSecure(
        InternetAddress.loopbackIPv4,
        0,
        serverContext,
      );
      server.listen((request) async {
        serverRequestCount++;
        request.response.statusCode = HttpStatus.ok;
        await request.response.close();
      });

      final client = PinnedMtlsClient(
        host: InternetAddress.loopbackIPv4.address,
        tlsPort: server.port,
        pinnedFingerprintSha256: rogueCert.fingerprintSha256,
      );

      try {
        await expectLater(
          client.fetchState(),
          throwsA(isA<MtlsPinMismatchException>()),
        );
        expect(serverRequestCount, 0);
      } finally {
        client.close(force: true);
        await server.close(force: true);
      }
    });

    test('rejects expired QR pairing payload before opening socket', () async {
      final now = DateTime.utc(2026, 12, 31, 12, 5);
      final expiredQr = QrPairingPayload(
        protocolVersion: 1,
        deviceId: 'tv-1',
        deviceName: 'Bedroom TV',
        host: '127.0.0.1',
        tlsPort: 8766,
        tvCertFingerprintSha256: serverCert.fingerprintSha256,
        pairingToken: 'expired-tok',
        expiresAt: now.subtract(const Duration(seconds: 1)),
      );

      final client = PinnedMtlsClient.fromQrPayload(expiredQr);
      try {
        await expectLater(
          client.pair(
            qrPayload: expiredQr,
            phoneDeviceId: 'phone-1',
            phoneDisplayName: 'Phone',
            phoneCertFingerprintSha256: List.filled(64, 'c').join(),
            now: now,
          ),
          throwsA(isA<MtlsClientException>()),
        );
      } finally {
        client.close(force: true);
      }
    });

    test('rejects malformed pinned fingerprint in constructor', () {
      expect(
        () => PinnedMtlsClient(
          host: '127.0.0.1',
          tlsPort: 8766,
          pinnedFingerprintSha256: 'not-a-valid-sha256',
        ),
        throwsArgumentError,
      );
    });
  });

  group('PairedTvStore', () {
    test('round-trips paired TVs through JSON and tracks active device', () {
      final store = PairedTvStore();
      final tv1 = PairedTv(
        deviceId: 'tv-living',
        deviceName: 'Living Room TV',
        host: '192.168.1.42',
        tlsPort: 8766,
        tvCertFingerprintSha256: serverCert.fingerprintSha256,
        pairedAt: DateTime.utc(2026, 12, 31, 12, 0),
      );
      final tv2 = PairedTv(
        deviceId: 'tv-den',
        deviceName: 'Den TV',
        host: '192.168.1.43',
        tlsPort: 8766,
        tvCertFingerprintSha256: rogueCert.fingerprintSha256,
        pairedAt: DateTime.utc(2026, 12, 31, 12, 1),
      );

      store.upsert(tv1);
      store.upsert(tv2);
      expect(store.tvs.length, 2);
      expect(store.activeTv?.deviceId, 'tv-den');

      final serialized = store.toJsonString();
      final restored = PairedTvStore.fromJsonString(serialized);
      expect(restored.tvs.length, 2);
      expect(restored.activeTv?.deviceId, 'tv-den');
      expect(
        restored.findById('tv-living')?.tvCertFingerprintSha256,
        serverCert.fingerprintSha256,
      );

      expect(restored.remove('tv-den'), isTrue);
      expect(restored.activeTv?.deviceId, 'tv-living');
    });
  });
}
