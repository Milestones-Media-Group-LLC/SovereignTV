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

class _MockTvState {
  final List<String> paths = [];
  Map<String, dynamic>? savedDashboard;
  Map<String, dynamic>? savedLocks;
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

Map<String, dynamic> _dispatchRoute(
  String route,
  String rawBody,
  _MockTvState state,
) {
  if (route == 'GET /v1/dashboard') {
    return {
      'events': [
        {
          'id': 'e1', 'title': 'Soccer', 'member': 'Maya',
          'color_hex': '#22C55E', 'start_epoch_ms': 1000, 'end_epoch_ms': 2000,
        }
      ],
      'chores': [
        {'id': 'c1', 'title': 'Dishes', 'assignee': 'Leo', 'completed': false}
      ],
      'updated_at_epoch_ms': 3000,
    };
  }
  if (route == 'POST /v1/dashboard') {
    state.savedDashboard = jsonDecode(rawBody) as Map<String, dynamic>;
    return {
      'events': state.savedDashboard!['events'] ?? [],
      'chores': state.savedDashboard!['chores'] ?? [],
      'updated_at_epoch_ms': 4000,
    };
  }
  if (route == 'POST /v1/dashboard/chore/toggle') {
    final decoded = jsonDecode(rawBody) as Map<String, dynamic>;
    return {
      'chore_id': decoded['chore_id'],
      'completed': decoded['completed'] == true,
      'updated': true,
    };
  }
  if (route == 'GET /v1/locks') {
    return {
      'locked_packages': ['com.android.settings'],
      'app_groups': [
        {
          'id': 'g1', 'name': 'Streaming',
          'packages': ['com.netflix.ninja'], 'require_pin': true,
        }
      ],
    };
  }
  state.savedLocks = jsonDecode(rawBody) as Map<String, dynamic>;
  return {
    'updated': true,
    'locked_packages': state.savedLocks!['locked_packages'],
    'app_groups': state.savedLocks!['app_groups'],
  };
}

Future<void> _verifyMtlsEndpoints(_CertBundle tvCert, _CertBundle wrongCert) async {
  final ctx = SecurityContext()
    ..useCertificateChain(tvCert.certPath)
    ..usePrivateKey(tvCert.keyPath);
  final state = _MockTvState();
  final server = await HttpServer.bindSecure(InternetAddress.loopbackIPv4, 0, ctx);
  server.listen((req) async {
    final route = '${req.method} ${req.uri.path}';
    state.paths.add(route);
    final payload = _dispatchRoute(route, await utf8.decodeStream(req), state);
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
    final snap = await good.fetchDashboard();
    expect(snap.events.single.title, 'Soccer');
    expect(snap.chores.single.title, 'Dishes');
    await good.saveDashboard(
      events: snap.events,
      chores: snap.chores,
      icsText: 'BEGIN:VCALENDAR\nEND:VCALENDAR',
    );
    expect(state.savedDashboard?['ics_text'], contains('BEGIN:VCALENDAR'));

    final toggled = await good.toggleChore('c1', completed: true);
    expect(toggled.completed, isTrue);

    final locks = await good.fetchAppLocks();
    expect(locks.lockedPackages, contains('com.android.settings'));
    expect((await good.saveAppLocks(locks)).appGroups.single.requirePin, isTrue);

    await expectLater(bad.fetchDashboard(), throwsA(isA<MtlsPinMismatchException>()));
    await expectLater(bad.fetchAppLocks(), throwsA(isA<MtlsPinMismatchException>()));
    expect(state.paths.length, 5);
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
    tempDir = Directory.systemTemp.createTempSync('sovereigntv_w4_mtls_');
    tvCert = _makeCert(tempDir, 'tv');
    wrongCert = _makeCert(tempDir, 'wrong');
  });

  tearDownAll(() {
    if (tempDir.existsSync()) tempDir.deleteSync(recursive: true);
  });

  test('PinnedMtlsClient dashboard & locks endpoints enforce pin',
      () => _verifyMtlsEndpoints(tvCert, wrongCert));
}
