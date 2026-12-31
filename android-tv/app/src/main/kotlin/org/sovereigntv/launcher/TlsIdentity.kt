package org.sovereigntv.launcher

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.math.BigInteger
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Calendar
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/**
 * Manages the TV's AndroidKeyStore-backed EC (P-256) TLS identity and SHA-256 certificate
 * fingerprinting for pinned mutual TLS with zero TOFU and zero outbound/cloud connections.
 */
class TlsIdentity(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) {
    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    /** Ensures an EC P-256 keypair and self-signed X.509 certificate exist in AndroidKeyStore. */
    fun ensureCertificate(): X509Certificate {
        val existing = keyStore.getCertificate(keyAlias) as? X509Certificate
        if (existing != null) {
            return existing
        }

        val now = Date()
        val expiry = Calendar.getInstance().apply {
            time = now
            add(Calendar.YEAR, CERT_VALIDITY_YEARS)
        }.time

        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec(EC_CURVE))
            .setDigests(
                KeyProperties.DIGEST_SHA256,
                KeyProperties.DIGEST_SHA384,
                KeyProperties.DIGEST_SHA512,
                KeyProperties.DIGEST_NONE,
            )
            .setCertificateSubject(X500Principal("CN=SovereignTV"))
            .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
            .setCertificateNotBefore(now)
            .setCertificateNotAfter(expiry)
            .build()

        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        generator.initialize(spec)
        generator.generateKeyPair()

        return requireNotNull(keyStore.getCertificate(keyAlias) as? X509Certificate) {
            "Failed to load generated X.509 certificate from AndroidKeyStore."
        }
    }

    /** Lowercase 64-character SHA-256 hex fingerprint of this TV's X.509 certificate DER bytes. */
    fun certificateFingerprintSha256(): String = sha256Fingerprint(ensureCertificate())

    /**
     * Builds a server-only [SSLContext] backed by the TV's Keystore EC keypair and a strict
     * client-certificate [X509TrustManager] that accepts only:
     * 1. Already-approved phone certificate SHA-256 fingerprints, OR
     * 2. A valid client certificate presented while a live pairing session is active
     *    (subsequently verified per-endpoint before any state/policy access).
     */
    fun createServerSslContext(
        isApprovedClient: (fingerprintSha256: String) -> Boolean,
        isPairingActive: () -> Boolean,
    ): SSLContext {
        ensureCertificate()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, null)

        val trustManager = PinnedClientTrustManager(
            isApprovedClient = isApprovedClient,
            isPairingActive = isPairingActive,
        )

        val sslContext = runCatching { SSLContext.getInstance("TLSv1.3") }
            .getOrElse { error ->
                Log.w(TAG, "TLSv1.3 unavailable, falling back to TLS", error)
                SSLContext.getInstance("TLS")
            }
        sslContext.init(kmf.keyManagers, arrayOf(trustManager), null)
        return sslContext
    }

    private class PinnedClientTrustManager(
        private val isApprovedClient: (String) -> Boolean,
        private val isPairingActive: () -> Boolean,
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (chain.isNullOrEmpty()) {
                throw CertificateException("Client certificate chain is empty.")
            }
            val leaf = chain[0]
            leaf.checkValidity()
            val fp = sha256Fingerprint(leaf)
            if (!isApprovedClient(fp) && !isPairingActive()) {
                throw CertificateException("Client certificate $fp is not pinned and pairing is inactive.")
            }
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("SovereignTV server TLS context does not permit outbound connections.")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        private const val TAG = "TlsIdentity"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_KEY_ALIAS = "sovereigntv_tls_identity"
        private const val EC_CURVE = "secp256r1"
        private const val CERT_VALIDITY_YEARS = 10

        /** Computes the lowercase 64-char SHA-256 hex digest of [certificate]'s DER encoding. */
        fun sha256Fingerprint(certificate: X509Certificate): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
        }

        /** Resolves the TV's first non-loopback site-local IPv4 LAN address, or `127.0.0.1`. */
        fun resolveLocalLanIpv4(): String {
            val interfaces = try {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            } catch (e: SocketException) {
                Log.w(TAG, "Unable to enumerate network interfaces", e)
                return "127.0.0.1"
            }

            for (iface in interfaces) {
                val usable = try {
                    iface.isUp && !iface.isLoopback
                } catch (e: SocketException) {
                    Log.w(TAG, "Skipping interface ${iface.name}", e)
                    false
                }
                if (!usable) continue

                val candidate = iface.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                if (candidate != null) {
                    return candidate.hostAddress ?: "127.0.0.1"
                }
            }
            return "127.0.0.1"
        }
    }
}
