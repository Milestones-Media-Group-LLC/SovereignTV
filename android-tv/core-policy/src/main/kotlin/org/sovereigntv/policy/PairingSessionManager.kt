package org.sovereigntv.policy

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant

/**
 * Single-use, short-lived QR pairing offer rendered on the TV screen.
 *
 * URI format matches `docs/PAIRING_PROTOCOL.md`:
 * `sovereigntv://pair?v=1&id=<device_id>&name=<url_encoded_name>&host=<lan_ip>&port=8766&fp=<sha256_hex>&tok=<single_use_token>&exp=<epoch_ms>`
 */
public data class QrPairingOffer(
    val protocolVersion: Int = PROTOCOL_VERSION,
    val deviceId: String,
    val deviceName: String,
    val host: String,
    val tlsPort: Int = DEFAULT_TLS_PORT,
    val tvCertFingerprintSha256: String,
    val pairingToken: String,
    val createdAt: Instant,
    val expiresAt: Instant,
) {
    /** Returns `true` when [now] is at or past [expiresAt]. */
    public fun isExpiredAt(now: Instant): Boolean = !expiresAt.isAfter(now)

    /** Encodes this offer into the compact `sovereigntv://pair?...` QR URI. */
    public fun toUri(): String {
        val params = listOf(
            "v" to protocolVersion.toString(),
            "id" to deviceId,
            "name" to deviceName,
            "host" to host,
            "port" to tlsPort.toString(),
            "fp" to tvCertFingerprintSha256.lowercase(),
            "tok" to pairingToken,
            "exp" to expiresAt.toEpochMilli().toString(),
        ).joinToString("&") { (key, value) -> "$key=${encodeQueryComponent(value)}" }
        return "$URI_PREFIX?$params"
    }

    public companion object {
        public const val PROTOCOL_VERSION: Int = 1
        public const val DEFAULT_TLS_PORT: Int = 8766
        public const val URI_PREFIX: String = "sovereigntv://pair"

        private fun encodeQueryComponent(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }
}

/** Incoming pairing request sent by the Companion app over pinned TLS. */
public data class PairRequest(
    val pairingToken: String,
    val phoneDeviceId: String,
    val phoneDisplayName: String,
    val phoneCertFingerprintSha256: String,
)

/** Response returned to the Companion app after physical-presence Allow/Deny or rejection. */
public data class PairResponse(
    val approved: Boolean,
    val reason: String,
)

/** Record of a phone whose client TLS certificate fingerprint has been approved on the TV. */
public data class PairedPhone(
    val deviceId: String,
    val displayName: String,
    val certFingerprintSha256: String,
    val pairedAt: Instant,
)

/** Deterministic state machine for physical-presence QR pairing on Android TV. */
public sealed interface PairingState {
    public data object Idle : PairingState

    public data class AwaitingScan(
        val offer: QrPairingOffer,
    ) : PairingState

    public data class AwaitingApproval(
        val offer: QrPairingOffer,
        val request: PairRequest,
        val requestedAt: Instant,
    ) : PairingState

    public data class Approved(
        val phone: PairedPhone,
    ) : PairingState

    public data class Denied(
        val phoneDeviceId: String,
        val reason: String,
    ) : PairingState

    public data class Expired(
        val offer: QrPairingOffer,
    ) : PairingState
}

/** Result of validating an incoming [PairRequest] before physical-presence approval. */
public sealed interface PairSubmissionResult {
    public data class PendingApproval(
        val request: PairRequest,
    ) : PairSubmissionResult

    public data class Rejected(
        val reason: String,
    ) : PairSubmissionResult
}

/**
 * Pure-Kotlin pairing session manager enforcing SovereignTV's pairing security invariants:
 * - Single-use pairing token that expires after [tokenTtl] (default: 2 minutes).
 * - No silent pairing: valid [PairRequest] transitions to [PairingState.AwaitingApproval]
 *   and requires an explicit physical-presence [approvePending] or [denyPending] call.
 * - Approved phone certificate SHA-256 fingerprints are stored in an allowlist and can be
 *   revoked immediately with [revokePhone].
 */
public class PairingSessionManager(
    public val deviceId: String,
    public val deviceName: String,
    tvCertFingerprintSha256: String,
    public val tlsPort: Int = QrPairingOffer.DEFAULT_TLS_PORT,
    public val tokenTtl: Duration = DEFAULT_TOKEN_TTL,
    private val clock: () -> Instant = Instant::now,
    private val tokenGenerator: () -> String = ::generateSecureToken,
) {
    public val tvCertFingerprintSha256: String = normalizeSha256Hex(tvCertFingerprintSha256)
        ?: throw IllegalArgumentException("tvCertFingerprintSha256 must be 64 hex characters.")

    private val lock = Any()
    private val consumedTokens = mutableSetOf<String>()

    private val _state = MutableStateFlow<PairingState>(PairingState.Idle)
    public val state: StateFlow<PairingState> = _state.asStateFlow()

    private val _approvedPhones = MutableStateFlow<Map<String, PairedPhone>>(emptyMap())
    public val approvedPhones: StateFlow<Map<String, PairedPhone>> = _approvedPhones.asStateFlow()

    init {
        require(deviceId.isNotBlank()) { "deviceId must not be blank." }
        require(deviceName.isNotBlank()) { "deviceName must not be blank." }
        require(tlsPort in 1..65535) { "tlsPort must be in 1..65535." }
        require(!tokenTtl.isZero && !tokenTtl.isNegative) { "tokenTtl must be positive." }
    }

    /**
     * Starts a fresh single-use pairing session bound to [host], invalidating any previous offer.
     */
    public fun startSession(host: String): QrPairingOffer {
        require(host.isNotBlank()) { "host must not be blank." }
        synchronized(lock) {
            val now = clock()
            val token = tokenGenerator()
            require(token.isNotBlank()) { "Generated pairing token must not be blank." }
            val offer = QrPairingOffer(
                deviceId = deviceId,
                deviceName = deviceName,
                host = host.trim(),
                tlsPort = tlsPort,
                tvCertFingerprintSha256 = tvCertFingerprintSha256,
                pairingToken = token,
                createdAt = now,
                expiresAt = now.plus(tokenTtl),
            )
            _state.value = PairingState.AwaitingScan(offer)
            return offer
        }
    }

    /**
     * Validates [request] against the active offer's single-use token and 2-minute expiry.
     *
     * On success, consumes the token immediately and transitions to [PairingState.AwaitingApproval]
     * so the TV UI can prompt a person in the room to press Allow or Deny.
     */
    public fun submitPairRequest(request: PairRequest): PairSubmissionResult {
        synchronized(lock) {
            val now = clock()
            val current = _state.value
            val offer = when (current) {
                is PairingState.AwaitingScan -> current.offer
                is PairingState.AwaitingApproval -> return PairSubmissionResult.Rejected("approval_already_pending")
                else -> return PairSubmissionResult.Rejected("no_active_pairing_session")
            }

            if (offer.isExpiredAt(now)) {
                consumedTokens.add(offer.pairingToken)
                _state.value = PairingState.Expired(offer)
                return PairSubmissionResult.Rejected("token_expired")
            }

            if (request.phoneDeviceId.isBlank() || request.phoneDisplayName.isBlank()) {
                return PairSubmissionResult.Rejected("invalid_phone_identity")
            }

            val normalizedPhoneFp = normalizeSha256Hex(request.phoneCertFingerprintSha256)
                ?: return PairSubmissionResult.Rejected("invalid_phone_fingerprint")

            if (request.pairingToken in consumedTokens || !constantTimeEquals(offer.pairingToken, request.pairingToken)) {
                return PairSubmissionResult.Rejected("invalid_token")
            }

            // Single-use enforcement: consume token before physical-presence decision.
            consumedTokens.add(offer.pairingToken)
            val normalizedRequest = request.copy(
                phoneDeviceId = request.phoneDeviceId.trim(),
                phoneDisplayName = request.phoneDisplayName.trim(),
                phoneCertFingerprintSha256 = normalizedPhoneFp,
            )
            _state.value = PairingState.AwaitingApproval(
                offer = offer,
                request = normalizedRequest,
                requestedAt = now,
            )
            return PairSubmissionResult.PendingApproval(normalizedRequest)
        }
    }

    /**
     * Approves the pending physical-presence pairing request and adds the phone's certificate
     * fingerprint to [approvedPhones].
     */
    public fun approvePending(): PairResponse {
        synchronized(lock) {
            val now = clock()
            val current = _state.value as? PairingState.AwaitingApproval
                ?: return PairResponse(approved = false, reason = "no_pending_request")

            if (current.offer.isExpiredAt(now)) {
                _state.value = PairingState.Expired(current.offer)
                return PairResponse(approved = false, reason = "token_expired")
            }

            val phone = PairedPhone(
                deviceId = current.request.phoneDeviceId,
                displayName = current.request.phoneDisplayName,
                certFingerprintSha256 = current.request.phoneCertFingerprintSha256,
                pairedAt = now,
            )
            _approvedPhones.value = _approvedPhones.value + (phone.certFingerprintSha256 to phone)
            _state.value = PairingState.Approved(phone)
            return PairResponse(approved = true, reason = "approved")
        }
    }

    /**
     * Denies the pending physical-presence pairing request without adding the phone to [approvedPhones].
     */
    public fun denyPending(reason: String = "denied_by_user"): PairResponse {
        synchronized(lock) {
            val current = _state.value as? PairingState.AwaitingApproval
                ?: return PairResponse(approved = false, reason = "no_pending_request")

            val effectiveReason = reason.ifBlank { "denied_by_user" }
            _state.value = PairingState.Denied(
                phoneDeviceId = current.request.phoneDeviceId,
                reason = effectiveReason,
            )
            return PairResponse(approved = false, reason = effectiveReason)
        }
    }

    /** Cancels and invalidates any active pairing offer or pending approval. */
    public fun cancelSession() {
        synchronized(lock) {
            when (val current = _state.value) {
                is PairingState.AwaitingScan -> consumedTokens.add(current.offer.pairingToken)
                is PairingState.AwaitingApproval -> consumedTokens.add(current.offer.pairingToken)
                else -> Unit
            }
            _state.value = PairingState.Idle
        }
    }

    /** Checks whether [certFingerprintSha256] belongs to an approved paired phone. */
    public fun isPhoneApproved(certFingerprintSha256: String): Boolean {
        val normalized = normalizeSha256Hex(certFingerprintSha256) ?: return false
        return normalized in _approvedPhones.value
    }

    /** Returns the [PairedPhone] for [certFingerprintSha256], or `null` if not approved. */
    public fun approvedPhone(certFingerprintSha256: String): PairedPhone? {
        val normalized = normalizeSha256Hex(certFingerprintSha256) ?: return null
        return _approvedPhones.value[normalized]
    }

    /**
     * Immediately revokes an approved phone by its SHA-256 certificate fingerprint.
     * Tightening never requires an Admin PIN.
     */
    public fun revokePhone(certFingerprintSha256: String): Boolean {
        val normalized = normalizeSha256Hex(certFingerprintSha256) ?: return false
        synchronized(lock) {
            val existing = _approvedPhones.value
            if (normalized !in existing) return false
            _approvedPhones.value = existing - normalized
            return true
        }
    }

    public companion object {
        public val DEFAULT_TOKEN_TTL: Duration = Duration.ofMinutes(2)

        private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")
        private val SECURE_RANDOM = SecureRandom()

        /** Normalizes and validates a 64-character SHA-256 hex fingerprint, or returns `null`. */
        public fun normalizeSha256Hex(raw: String): String? {
            val normalized = raw.trim().lowercase()
            return normalized.takeIf { SHA256_HEX_REGEX.matches(it) }
        }

        private fun generateSecureToken(): String {
            val bytes = ByteArray(16)
            SECURE_RANDOM.nextBytes(bytes)
            return bytes.joinToString(separator = "") { b -> "%02x".format(b) }
        }

        private fun constantTimeEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(
                a.toByteArray(StandardCharsets.UTF_8),
                b.toByteArray(StandardCharsets.UTF_8),
            )
    }
}
