import 'dart:convert';
import 'dart:io';
import 'dart:math';

import 'package:basic_utils/basic_utils.dart';
import 'package:path_provider/path_provider.dart';

import 'mtls_pinning.dart';

/// Per-device self-signed EC P-256 client TLS identity for mTLS with SovereignTV.
class ClientIdentity {
  const ClientIdentity({
    required this.certPem,
    required this.keyPem,
    required this.fingerprintSha256,
  });

  factory ClientIdentity.fromPem({
    required String certPem,
    required String keyPem,
  }) {
    final trimmedCert = certPem.trim();
    final trimmedKey = keyPem.trim();
    if (trimmedCert.isEmpty || trimmedKey.isEmpty) {
      throw const FormatException('Client certificate or private key PEM is empty.');
    }
    final derBytes = decodePemToDer(trimmedCert);
    if (derBytes.isEmpty) {
      throw const FormatException('Client certificate PEM contains no DER bytes.');
    }
    return ClientIdentity(
      certPem: '$trimmedCert\n',
      keyPem: '$trimmedKey\n',
      fingerprintSha256: computeCertSha256Hex(derBytes),
    );
  }

  /// Generates a fresh EC P-256 keypair and self-signed X.509 client certificate.
  factory ClientIdentity.generate({
    String commonName = 'SovereignTV Companion',
    int validityDays = 3650,
  }) {
    final pair = CryptoUtils.generateEcKeyPair(curve: 'prime256v1');
    final privateKey = pair.privateKey as ECPrivateKey;
    final publicKey = pair.publicKey as ECPublicKey;

    final csrPem = X509Utils.generateEccCsrPem(
      {'CN': commonName, 'O': 'SovereignTV'},
      privateKey,
      publicKey,
    );
    final certPem = X509Utils.generateSelfSignedCertificate(
      privateKey,
      csrPem,
      validityDays,
      extKeyUsage: [ExtendedKeyUsage.CLIENT_AUTH],
      serialNumber: _randomSerialDecimal(),
    );
    final keyPem = CryptoUtils.encodeEcPrivateKeyToPem(privateKey);
    return ClientIdentity.fromPem(certPem: certPem, keyPem: keyPem);
  }

  final String certPem;
  final String keyPem;
  final String fingerprintSha256;

  List<int> get certPemBytes => utf8.encode(certPem);
  List<int> get keyPemBytes => utf8.encode(keyPem);

  MtlsClientOptions toClientOptions({
    Duration connectionTimeout = const Duration(seconds: 10),
    Duration requestTimeout = const Duration(seconds: 30),
  }) =>
      MtlsClientOptions(
        clientCertificateChainBytes: certPemBytes,
        clientPrivateKeyBytes: keyPemBytes,
        connectionTimeout: connectionTimeout,
        requestTimeout: requestTimeout,
      );

  static List<int> decodePemToDer(String pem) {
    final body = pem
        .split('\n')
        .map((line) => line.trim())
        .where((line) => line.isNotEmpty && !line.startsWith('-----'))
        .join();
    return base64Decode(body);
  }

  static String _randomSerialDecimal() {
    final rng = Random.secure();
    var value = BigInt.zero;
    for (var i = 0; i < 15; i++) {
      value = (value << 8) | BigInt.from(rng.nextInt(256));
    }
    return (value + BigInt.one).toString();
  }
}

/// Persists the companion device's EC P-256 client TLS identity across restarts.
class ClientIdentityStore {
  ClientIdentityStore({Directory? directory}) : _directoryOverride = directory;

  static const _dirName = 'sovereigntv_mtls';
  static const _certFileName = 'client_cert.pem';
  static const _keyFileName = 'client_key.pem';

  final Directory? _directoryOverride;
  ClientIdentity? _cached;

  Future<Directory> _resolveDir() async {
    final base = _directoryOverride ?? await getApplicationSupportDirectory();
    final target = Directory('${base.path}${Platform.pathSeparator}$_dirName');
    if (!await target.exists()) {
      await target.create(recursive: true);
    }
    return target;
  }

  /// Loads the persisted client identity from disk, or generates & saves one on first run.
  Future<ClientIdentity> loadOrCreate() async {
    if (_cached != null) return _cached!;

    final dir = await _resolveDir();
    final certFile = File('${dir.path}${Platform.pathSeparator}$_certFileName');
    final keyFile = File('${dir.path}${Platform.pathSeparator}$_keyFileName');

    if (await certFile.exists() && await keyFile.exists()) {
      final certPem = await certFile.readAsString();
      final keyPem = await keyFile.readAsString();
      if (certPem.trim().isNotEmpty && keyPem.trim().isNotEmpty) {
        _cached = ClientIdentity.fromPem(certPem: certPem, keyPem: keyPem);
        return _cached!;
      }
    }

    final created = ClientIdentity.generate();
    await keyFile.writeAsString(created.keyPem, flush: true);
    await certFile.writeAsString(created.certPem, flush: true);
    _cached = created;
    return created;
  }
}
