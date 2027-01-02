import 'dart:io';

import 'package:crypto/crypto.dart';

final RegExp sha256HexPattern = RegExp(r'^[0-9a-f]{64}$');

/// Computes the lowercase hex SHA-256 fingerprint of an X.509 certificate's DER bytes.
String computeCertSha256Hex(List<int> derBytes) {
  return sha256.convert(derBytes).toString().toLowerCase();
}

/// Constant-time comparison for equal-length ASCII/hex strings.
bool constantTimeEquals(String a, String b) {
  if (a.length != b.length) return false;
  var diff = 0;
  for (var i = 0; i < a.length; i++) {
    diff |= a.codeUnitAt(i) ^ b.codeUnitAt(i);
  }
  return diff == 0;
}

/// Verifies a server [X509Certificate] against a pinned SHA-256 hex digest (zero TOFU).
bool verifyPinnedCertificate(
  X509Certificate cert,
  String expectedFingerprintSha256,
) {
  final normalizedExpected = expectedFingerprintSha256.trim().toLowerCase();
  if (!sha256HexPattern.hasMatch(normalizedExpected)) return false;
  final der = cert.der;
  if (der.isEmpty) return false;
  return constantTimeEquals(computeCertSha256Hex(der), normalizedExpected);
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
  }) : super(
          'Server TLS certificate fingerprint does not match pinned QR value.',
        );

  final String expectedFingerprint;
  final String? observedFingerprint;
}

/// Optional client mTLS identity and timeout configuration for [PinnedMtlsClient].
class MtlsClientOptions {
  const MtlsClientOptions({
    this.clientCertificateChainBytes,
    this.clientPrivateKeyBytes,
    this.connectionTimeout = const Duration(seconds: 10),
    this.requestTimeout = const Duration(seconds: 30),
  });

  final List<int>? clientCertificateChainBytes;
  final List<int>? clientPrivateKeyBytes;
  final Duration connectionTimeout;
  final Duration requestTimeout;
}
