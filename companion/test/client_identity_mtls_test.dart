import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:sovereign_tv_companion/src/client_identity.dart';
import 'package:sovereign_tv_companion/src/mtls_client.dart';
import 'package:sovereign_tv_companion/src/pairing_qr.dart';

class _ServerCert {
  _ServerCert(this.certPath, this.keyPath, this.fingerprint);
  final String certPath;
  final String keyPath;
  final String fingerprint;
}

_ServerCert _generateServerCert(Directory dir, String name) {
  final certPath = '${dir.path}/$name.cert.pem';
  final keyPath = '${dir.path}/$name.key.pem';
  final res = Process.runSync('openssl', [
    'req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1',
    '-keyout', keyPath, '-out', certPath, '-days', '1', '-nodes',
    '-subj', '/CN=127.0.0.1',
  ]);
  if (res.exitCode != 0) throw StateError('openssl failed: ${res.stderr}');
  final pem = File(certPath).readAsStringSync();
  return _ServerCert(
    certPath,
    keyPath,
    computeCertSha256Hex(ClientIdentity.decodePemToDer(pem)),
  );
}

SecurityContext _buildServerContext(_ServerCert cert, ClientIdentity client) =>
    SecurityContext()
      ..useCertificateChain(cert.certPath)
      ..usePrivateKey(cert.keyPath)
      ..setTrustedCertificatesBytes(client.certPemBytes);

Future<void> _verifyPersistence(Directory tempDir) async {
  final storeA = ClientIdentityStore(directory: tempDir);
  final first = await storeA.loadOrCreate();

  expect(sha256HexPattern.hasMatch(first.fingerprintSha256), isTrue);
  expect(first.certPem, contains('BEGIN CERTIFICATE'));
  expect(first.keyPem, contains('PRIVATE KEY'));

  final storeB = ClientIdentityStore(directory: tempDir);
  final reloaded = await storeB.loadOrCreate();

  expect(reloaded.certPem, first.certPem);
  expect(reloaded.keyPem, first.keyPem);
  expect(reloaded.fingerprintSha256, first.fingerprintSha256);
}

Future<void> _verifyRawSecureSocketMtls(
  Directory tempDir,
  _ServerCert serverCert,
) async {
  final identity = await ClientIdentityStore(directory: tempDir).loadOrCreate();
  final server = await SecureServerSocket.bind(
    InternetAddress.loopbackIPv4,
    0,
    _buildServerContext(serverCert, identity),
    requestClientCertificate: true,
    requireClientCertificate: true,
  );
  String? observedPeerFp;
  server.listen((socket) {
    final cert = socket.peerCertificate;
    if (cert != null) observedPeerFp = computeCertSha256Hex(cert.der);
    socket.destroy();
  });

  final clientCtx = SecurityContext(withTrustedRoots: false)
    ..useCertificateChainBytes(identity.certPemBytes)
    ..usePrivateKeyBytes(identity.keyPemBytes);
  final conn = await SecureSocket.connect(
    InternetAddress.loopbackIPv4,
    server.port,
    context: clientCtx,
    onBadCertificate: (cert) =>
        verifyPinnedCertificate(cert, serverCert.fingerprint),
  );
  try {
    await conn.drain<void>();
    expect(observedPeerFp, identity.fingerprintSha256);
  } finally {
    conn.destroy();
    await server.close();
  }
}

class _MtlsServerHarness {
  _MtlsServerHarness(this.server, this.peerPins, this.getReceivedPhoneFp);
  final HttpServer server;
  final List<String> peerPins;
  final String? Function() getReceivedPhoneFp;
}

Future<_MtlsServerHarness> _startMtlsTestServer(
  _ServerCert serverCert,
  ClientIdentity identity,
) async {
  final server = await HttpServer.bindSecure(
    InternetAddress.loopbackIPv4,
    0,
    _buildServerContext(serverCert, identity),
    requestClientCertificate: true,
  );
  final peerPins = <String>[];
  String? receivedPhoneFp;
  server.listen((req) async {
    if (req.certificate != null) {
      peerPins.add(computeCertSha256Hex(req.certificate!.der));
    }
    final raw = await utf8.decodeStream(req);
    req.response
      ..statusCode = HttpStatus.ok
      ..headers.contentType = ContentType.json;
    if (req.uri.path == '/v1/pair') {
      receivedPhoneFp =
          (jsonDecode(raw) as Map<String, dynamic>)['phone_cert_fingerprint_sha256']
              as String?;
      req.response.write(jsonEncode({'approved': true, 'reason': 'Allowed'}));
    } else {
      req.response.write(jsonEncode({'state': 'household_active'}));
    }
    await req.response.close();
  });
  return _MtlsServerHarness(server, peerPins, () => receivedPhoneFp);
}

Future<void> _verifyHttpMtlsPairAndState(
  Directory tempDir,
  _ServerCert serverCert,
  _ServerCert wrongCert,
) async {
  final identity = await ClientIdentityStore(directory: tempDir).loadOrCreate();
  final harness = await _startMtlsTestServer(serverCert, identity);
  final now = DateTime.utc(2027, 1, 2, 12, 0);
  final qr = QrPairingPayload(
    protocolVersion: 1,
    deviceId: 'living-room-tv',
    deviceName: 'Living Room TV',
    host: InternetAddress.loopbackIPv4.address,
    tlsPort: harness.server.port,
    tvCertFingerprintSha256: serverCert.fingerprint,
    pairingToken: 'tok-mtls-1',
    expiresAt: now.add(const Duration(minutes: 2)),
  );
  final good = PinnedMtlsClient.fromQrPayload(qr, options: identity.toClientOptions());
  final bad = PinnedMtlsClient(
    host: InternetAddress.loopbackIPv4.address,
    tlsPort: harness.server.port,
    pinnedFingerprintSha256: wrongCert.fingerprint,
    options: identity.toClientOptions(),
  );
  try {
    final pairRes = await good.pair(
      qrPayload: qr,
      phoneDeviceId: 'phone-1',
      phoneDisplayName: 'Pixel',
      phoneCertFingerprintSha256: identity.fingerprintSha256,
      now: now,
    );
    expect(pairRes.approved, isTrue);
    expect(harness.getReceivedPhoneFp(), identity.fingerprintSha256);
    expect((await good.fetchState()).sessionState, 'household_active');
    expect(harness.peerPins, isNotEmpty);
    expect(harness.peerPins.every((fp) => fp == identity.fingerprintSha256), isTrue);

    final beforeMismatch = harness.peerPins.length;
    await expectLater(bad.fetchState(), throwsA(isA<MtlsPinMismatchException>()));
    expect(harness.peerPins.length, beforeMismatch);
  } finally {
    good.close(force: true);
    bad.close(force: true);
    await harness.server.close(force: true);
  }
}

void main() {
  late Directory tempDir;
  late _ServerCert serverCert;
  late _ServerCert wrongCert;

  setUpAll(() {
    tempDir = Directory.systemTemp.createTempSync('sovereigntv_slice2_mtls_');
    serverCert = _generateServerCert(tempDir, 'tv_server');
    wrongCert = _generateServerCert(tempDir, 'wrong_server');
  });

  tearDownAll(() {
    if (tempDir.existsSync()) tempDir.deleteSync(recursive: true);
  });

  test('ClientIdentityStore generates EC P-256 cert and persists across reloads',
      () => _verifyPersistence(tempDir));
  test('SecureServerSocket(requestClientCertificate: true) sees real client cert',
      () => _verifyRawSecureSocketMtls(tempDir, serverCert));
  test('PinnedMtlsClient pair() + fetchState() present client cert & enforce pin',
      () => _verifyHttpMtlsPairAndState(tempDir, serverCert, wrongCert));
}
