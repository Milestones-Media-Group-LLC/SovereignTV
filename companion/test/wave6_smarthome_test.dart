import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:projected_m3/projected_m3.dart';
import 'package:sovereign_tv_companion/src/mtls_client.dart';
import 'package:sovereign_tv_companion/src/paired_tv_store.dart';
import 'package:sovereign_tv_companion/src/smart_home_card.dart';

class _CertBundle {
  _CertBundle(this.certPath, this.keyPath, this.fingerprint);
  final String certPath;
  final String keyPath;
  final String fingerprint;
}

_CertBundle _makeCert(Directory dir, String name) {
  final certPath = '${dir.path}/$name.cert.pem';
  final keyPath = '${dir.path}/$name.key.pem';
  final res = Process.runSync('openssl', [
    'req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1',
    '-keyout', keyPath, '-out', certPath, '-days', '1', '-nodes',
    '-subj', '/CN=127.0.0.1',
  ]);
  if (res.exitCode != 0) throw StateError('openssl failed: ${res.stderr}');
  final body = File(certPath)
      .readAsStringSync()
      .split('\n')
      .where((l) => !l.startsWith('-----') && l.trim().isNotEmpty)
      .join();
  return _CertBundle(certPath, keyPath, computeCertSha256Hex(base64Decode(body)));
}

Map<String, dynamic> _dispatchSmartHome(
  String route,
  String rawBody,
  List<Map<String, dynamic>> captured,
) {
  if (route == 'GET /v1/smarthome/config') {
    return {
      'enabled': true,
      'base_url': 'http://homeassistant.local:8123',
      'token_configured': true,
      'thermostat_entity': 'climate.living_room',
      'camera_entities': ['camera.front_door'],
    };
  }
  final req = jsonDecode(rawBody) as Map<String, dynamic>;
  captured.add(req);
  if (route == 'POST /v1/smarthome/config') {
    return {
      'updated': true,
      'enabled': req['enabled'] == true,
      'base_url': req['base_url'] ?? '',
      'token_configured': (req['access_token'] as String?)?.isNotEmpty == true,
      'thermostat_entity': req['thermostat_entity'] ?? '',
      'camera_entities': req['camera_entities'] ?? [],
    };
  }
  final cmd = req['command'] as String? ?? '';
  final isTightening = cmd == 'lock_tv' || cmd == 'start_guest_mode';
  return {
    'accepted': isTightening,
    'action': cmd,
    if (!isTightening) 'reason': 'loosening_denied',
  };
}

const _sampleHaConfig = SmartHomeConfig(
  enabled: true,
  baseUrl: 'http://192.168.1.50:8123',
  thermostatEntity: 'climate.main',
  cameraEntities: ['camera.porch'],
);

Future<void> _verifySmartHomeMtls(
  _CertBundle tvCert,
  _CertBundle wrongCert,
) async {
  HttpOverrides.global = null;
  final ctx = SecurityContext()
    ..useCertificateChain(tvCert.certPath)
    ..usePrivateKey(tvCert.keyPath);
  final captured = <Map<String, dynamic>>[];
  final server = await HttpServer.bindSecure(InternetAddress.loopbackIPv4, 0, ctx);
  server.listen((req) async {
    final route = '${req.method} ${req.uri.path}';
    final payload = _dispatchSmartHome(route, await utf8.decodeStream(req), captured);
    req.response
      ..statusCode = HttpStatus.ok
      ..headers.contentType = ContentType.json
      ..write(jsonEncode(payload));
    await req.response.close();
  });

  final good = PinnedMtlsClient(
    host: InternetAddress.loopbackIPv4.address,
    tlsPort: server.port,
    pinnedFingerprintSha256: tvCert.fingerprint,
  );
  final bad = PinnedMtlsClient(
    host: InternetAddress.loopbackIPv4.address,
    tlsPort: server.port,
    pinnedFingerprintSha256: wrongCert.fingerprint,
  );
  try {
    final fetched = await good.fetchSmartHomeConfig();
    expect(fetched.enabled, isTrue);
    expect(fetched.tokenConfigured, isTrue);
    expect(fetched.cameraEntities, ['camera.front_door']);

    final saved = await good.saveSmartHomeConfig(
      _sampleHaConfig,
      accessToken: 'llat-ephemeral-test',
    );
    expect(saved.tokenConfigured, isTrue);
    expect(captured.first['access_token'], 'llat-ephemeral-test');

    expect((await good.sendVoiceCommand('lock_tv')).accepted, isTrue);
    expect((await good.sendVoiceCommand('unlock_app')).accepted, isFalse);

    await expectLater(
      bad.fetchSmartHomeConfig(),
      throwsA(isA<MtlsPinMismatchException>()),
    );
  } finally {
    good.close(force: true);
    bad.close(force: true);
    await server.close(force: true);
  }
}

Future<void> _verifySmartHomeCard(WidgetTester tester, PairedTv tv) async {
  SmartHomeConfig? savedConfig;
  String? savedToken;
  final commands = <String>[];

  await tester.pumpWidget(MaterialApp(
    home: Scaffold(
      body: SingleChildScrollView(
        child: SmartHomeCard(
          activeTv: tv,
          config: const SmartHomeConfig(tokenConfigured: true),
          isBusy: false,
          statusMessage: null,
          errorMessage: null,
          onRefresh: () {},
          onSaveConfig: (cfg, tok) async {
            savedConfig = cfg;
            savedToken = tok;
            return true;
          },
          onVoiceCommand: commands.add,
        ),
      ),
    ),
  ));

  final fields = find.byType(TextField);
  expect(tester.widget<TextField>(fields.at(1)).obscureText, isTrue);
  expect(find.textContaining('Token configured on TV'), findsOneWidget);

  await tester.tap(find.byType(M3Switch));
  await tester.enterText(fields.at(0), 'http://homeassistant.local:8123');
  await tester.enterText(fields.at(1), 'ha-test-token');
  await tester.enterText(fields.at(2), 'climate.living_room');
  await tester.enterText(fields.at(3), 'camera.door, camera.yard');
  await tester.tap(find.text('Save'));
  await tester.pumpAndSettle();

  expect(savedConfig?.enabled, isTrue);
  expect(savedConfig?.cameraEntities, ['camera.door', 'camera.yard']);
  expect(savedToken, 'ha-test-token');
  expect(tester.widget<TextField>(fields.at(1)).controller?.text, isEmpty);

  await tester.tap(find.text('Lock TV'));
  await tester.tap(find.text('Guest Mode'));
  await tester.pump();
  expect(commands, ['lock_tv', 'start_guest_mode']);
}

void main() {
  late Directory tempDir;
  late _CertBundle tvCert;
  late _CertBundle wrongCert;
  late PairedTv tv;

  setUpAll(() {
    tempDir = Directory.systemTemp.createTempSync('sovereigntv_w6_');
    tvCert = _makeCert(tempDir, 'tv');
    wrongCert = _makeCert(tempDir, 'wrong');
    tv = PairedTv(
      deviceId: 'tv-1',
      deviceName: 'Living Room TV',
      host: '192.168.1.42',
      tlsPort: 8766,
      tvCertFingerprintSha256: tvCert.fingerprint,
    );
  });

  tearDownAll(() {
    if (tempDir.existsSync()) tempDir.deleteSync(recursive: true);
  });

  test('PinnedMtlsClient smarthome & voice endpoints enforce pin',
      () => _verifySmartHomeMtls(tvCert, wrongCert));
  testWidgets('SmartHomeCard saves masked token, clears input, triggers voice',
      (t) => _verifySmartHomeCard(t, tv));
}
