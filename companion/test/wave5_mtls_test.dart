import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:sovereign_tv_companion/src/mtls_client.dart';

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

Map<String, dynamic> _handleWave5Route(
  String route,
  String rawBody,
  List<Map<String, dynamic>> captured,
) {
  if (route == 'POST /v1/dashboard/overlay') {
    final req = jsonDecode(rawBody) as Map<String, dynamic>;
    captured.add(req);
    return {'visible': req['visible'] == true};
  }
  final req = jsonDecode(rawBody) as Map<String, dynamic>;
  captured.add(req);
  return {
    'updated': true,
    'locked_packages': req['locked_packages'] ?? [],
    'chore_gated_packages': req['chore_gated_packages'] ?? [],
    'app_groups': req['app_groups'] ?? [],
    'chore_gate_profiles': req['chore_gate_profiles'] ?? [],
  };
}

const _sampleChoreLocks = AppLocksConfig(
  lockedPackages: {'com.android.settings'},
  choreGatedPackages: {'com.google.android.youtube.tv'},
  appGroups: [
    AppLockGroup(
      id: 'games',
      name: 'Games',
      packages: ['com.mojang.minecraftpe'],
      requirePin: false,
      choreGate: ChoreGateOptions(requireChoresComplete: true, assignee: 'Leo'),
    ),
  ],
  choreGateProfiles: [
    ChoreGateProfile(
      profileId: 'kid-leo',
      assignee: 'Leo',
      requireChoresComplete: true,
    ),
  ],
);

Future<void> _verifyWave5Mtls(_CertBundle tvCert, _CertBundle wrongCert) async {
  final ctx = SecurityContext()
    ..useCertificateChain(tvCert.certPath)
    ..usePrivateKey(tvCert.keyPath);
  final captured = <Map<String, dynamic>>[];
  final server = await HttpServer.bindSecure(InternetAddress.loopbackIPv4, 0, ctx);
  server.listen((req) async {
    final route = '${req.method} ${req.uri.path}';
    final payload = _handleWave5Route(route, await utf8.decodeStream(req), captured);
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
    expect((await good.setDashboardOverlay(visible: true)).visible, isTrue);

    final saved = await good.saveAppLocks(_sampleChoreLocks);
    expect(saved.choreGatedPackages, contains('com.google.android.youtube.tv'));
    expect(saved.appGroups.single.choreGate.requireChoresComplete, isTrue);
    expect(saved.appGroups.single.choreGate.assignee, 'Leo');
    expect(saved.choreGateProfiles.single.profileId, 'kid-leo');

    await expectLater(
      bad.setDashboardOverlay(visible: true),
      throwsA(isA<MtlsPinMismatchException>()),
    );
    expect(captured.length, 2);
  } finally {
    good.close(force: true);
    bad.close(force: true);
    await server.close(force: true);
  }
}

void main() {
  late Directory tempDir;
  late _CertBundle tvCert;
  late _CertBundle wrongCert;

  setUpAll(() {
    tempDir = Directory.systemTemp.createTempSync('sovereigntv_w5_mtls_');
    tvCert = _makeCert(tempDir, 'tv');
    wrongCert = _makeCert(tempDir, 'wrong');
  });

  tearDownAll(() {
    if (tempDir.existsSync()) tempDir.deleteSync(recursive: true);
  });

  test('PinnedMtlsClient overlay toggle & chore-gate locks enforce pin',
      () => _verifyWave5Mtls(tvCert, wrongCert));
}
