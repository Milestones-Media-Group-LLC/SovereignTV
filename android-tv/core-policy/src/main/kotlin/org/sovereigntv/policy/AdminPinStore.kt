package org.sovereigntv.policy

import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Result of configuring or rotating the local Admin PIN in [AdminPinStore]. */
public sealed interface PinUpdateResult {
    public data class Configured(
        val rotated: Boolean,
    ) : PinUpdateResult

    public data class Rejected(
        val reason: String,
        val httpStatus: Int,
    ) : PinUpdateResult
}

/**
 * File-backed salted PBKDF2-HMAC-SHA256 Admin PIN store.
 *
 * Security invariants:
 * - Never persists plaintext PINs; stores only `v1:<iterations>:<salt_hex>:<hash_hex>`.
 * - Uses PBKDF2WithHmacSHA256 with >= 100,000 iterations (default 120,000) and a fresh
 *   16-byte [SecureRandom] salt on every set/rotation.
 * - Constant-time hash verification via [MessageDigest.isEqual].
 * - Requires `currentPin` when rotating an already-configured PIN and rejects weak PINs.
 */
public class AdminPinStore(
    private val pinFile: File,
    private val iterations: Int = DEFAULT_ITERATIONS,
    private val random: SecureRandom = SecureRandom(),
) {
    private val lock = Any()

    init {
        require(iterations >= MIN_ITERATIONS) {
            "PBKDF2 iterations must be at least $MIN_ITERATIONS."
        }
    }

    /** Returns `true` when a valid salted PBKDF2 PIN record is present on disk. */
    public fun isConfigured(): Boolean = synchronized(lock) { readRecordLocked() != null }

    /**
     * Constant-time verification of [candidatePin] against the persisted PBKDF2 record.
     * Fails closed (`false`) when no PIN is configured or the candidate is malformed.
     */
    public fun verify(candidatePin: String): Boolean {
        if (!PIN_FORMAT_REGEX.matches(candidatePin)) return false
        val record = synchronized(lock) { readRecordLocked() } ?: return false
        val derived = deriveKey(candidatePin, record.salt, record.iterations)
        return MessageDigest.isEqual(derived, record.hash)
    }

    /**
     * Configures a new Admin PIN or rotates an existing one.
     *
     * When a PIN is already configured, [currentPin] must be supplied and match the existing PIN.
     */
    public fun setPin(newPin: String, currentPin: String? = null): PinUpdateResult {
        if (!PIN_FORMAT_REGEX.matches(newPin)) {
            return PinUpdateResult.Rejected(reason = "invalid_pin", httpStatus = 400)
        }
        if (isWeakPin(newPin)) {
            return PinUpdateResult.Rejected(reason = "weak_pin", httpStatus = 400)
        }

        synchronized(lock) {
            val existing = readRecordLocked()
            if (existing != null) {
                if (currentPin.isNullOrEmpty()) {
                    return PinUpdateResult.Rejected(reason = "current_pin_required", httpStatus = 403)
                }
                if (!PIN_FORMAT_REGEX.matches(currentPin)) {
                    return PinUpdateResult.Rejected(reason = "invalid_current_pin", httpStatus = 403)
                }
                val currentDerived = deriveKey(currentPin, existing.salt, existing.iterations)
                if (!MessageDigest.isEqual(currentDerived, existing.hash)) {
                    return PinUpdateResult.Rejected(reason = "invalid_current_pin", httpStatus = 403)
                }
            }

            val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
            val hash = deriveKey(newPin, salt, iterations)
            writeRecordLocked(StoredPinRecord(iterations = iterations, salt = salt, hash = hash))
            return PinUpdateResult.Configured(rotated = existing != null)
        }
    }

    private fun readRecordLocked(): StoredPinRecord? {
        if (!pinFile.exists()) return null
        val content = pinFile.readText(StandardCharsets.UTF_8).trim()
        if (content.isEmpty()) return null
        val parts = content.split(':')
        if (parts.size != 4 || parts[0] != FORMAT_VERSION) return null
        val iter = parts[1].toIntOrNull()?.takeIf { it >= MIN_ITERATIONS } ?: return null
        val salt = hexToBytes(parts[2])?.takeIf { it.size == SALT_BYTES } ?: return null
        val hash = hexToBytes(parts[3])?.takeIf { it.size == HASH_BYTES } ?: return null
        return StoredPinRecord(iterations = iter, salt = salt, hash = hash)
    }

    private fun writeRecordLocked(record: StoredPinRecord) {
        val parent = pinFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val serialized = "$FORMAT_VERSION:${record.iterations}:${bytesToHex(record.salt)}:${bytesToHex(record.hash)}\n"
        pinFile.writeText(serialized, StandardCharsets.UTF_8)
    }

    private data class StoredPinRecord(
        val iterations: Int,
        val salt: ByteArray,
        val hash: ByteArray,
    )

    public companion object {
        public const val MIN_ITERATIONS: Int = 100_000
        public const val DEFAULT_ITERATIONS: Int = 120_000
        public const val SALT_BYTES: Int = 16
        public const val HASH_BYTES: Int = 32

        private const val FORMAT_VERSION = "v1"
        private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
        private val PIN_FORMAT_REGEX = Regex("^\\d{4,8}$")

        private val COMMON_WEAK_PINS: Set<String> = setOf(
            "0000", "1111", "2222", "3333", "4444", "5555", "6666", "7777", "8888", "9999",
            "1234", "4321", "0123", "3210", "2468", "1212", "1004", "2000", "2580",
            "123456", "654321", "12345678", "87654321",
        )

        /** Rejects repeated-digit, strictly sequential, or common weak PINs. */
        public fun isWeakPin(pin: String): Boolean {
            if (pin in COMMON_WEAK_PINS) return true
            if (pin.all { it == pin.first() }) return true
            val digits = pin.map { it - '0' }
            val ascending = digits.zipWithNext().all { (a, b) -> b - a == 1 }
            val descending = digits.zipWithNext().all { (a, b) -> a - b == 1 }
            return ascending || descending
        }

        private fun deriveKey(pin: String, salt: ByteArray, iterations: Int): ByteArray {
            val chars = pin.toCharArray()
            val spec = PBEKeySpec(chars, salt, iterations, HASH_BYTES * 8)
            return try {
                SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
            } finally {
                chars.fill('\u0000')
                spec.clearPassword()
            }
        }

        private fun bytesToHex(bytes: ByteArray): String =
            bytes.joinToString(separator = "") { b -> "%02x".format(b) }

        private fun hexToBytes(hex: String): ByteArray? {
            if (hex.length % 2 != 0) return null
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                val byteVal = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
                out[i] = byteVal.toByte()
            }
            return out
        }
    }
}
