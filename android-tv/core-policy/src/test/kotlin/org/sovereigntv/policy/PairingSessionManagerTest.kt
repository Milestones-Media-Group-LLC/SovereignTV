package org.sovereigntv.policy

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PairingSessionManagerTest {
    private val tvFp = "a".repeat(64)
    private val phoneFp = "b".repeat(64)
    private val secondPhoneFp = "c".repeat(64)
    private val t0 = Instant.parse("2026-12-31T12:00:00Z")

    private fun createManager(
        clock: () -> Instant,
        tokens: MutableList<String> = mutableListOf("tok-single-use-1", "tok-single-use-2"),
    ): PairingSessionManager = PairingSessionManager(
        deviceId = "tv-living-room",
        deviceName = "Living Room TV",
        tvCertFingerprintSha256 = tvFp.uppercase(),
        clock = clock,
        tokenGenerator = { tokens.removeFirst() },
    )

    @Test
    fun startSessionProducesProtocolCompliantTwoMinuteUri() {
        val manager = createManager(clock = { t0 })
        val offer = manager.startSession("192.168.1.42")

        assertEquals(QrPairingOffer.PROTOCOL_VERSION, offer.protocolVersion)
        assertEquals(QrPairingOffer.DEFAULT_TLS_PORT, offer.tlsPort)
        assertEquals(tvFp, offer.tvCertFingerprintSha256)
        assertEquals(t0.plus(Duration.ofMinutes(2)), offer.expiresAt)
        assertIs<PairingState.AwaitingScan>(manager.state.value)

        val uri = offer.toUri()
        assertTrue(uri.startsWith("sovereigntv://pair?"))
        assertTrue(uri.contains("v=1"))
        assertTrue(uri.contains("id=tv-living-room"))
        assertTrue(uri.contains("name=Living%20Room%20TV"))
        assertTrue(uri.contains("host=192.168.1.42"))
        assertTrue(uri.contains("port=8766"))
        assertTrue(uri.contains("fp=$tvFp"))
        assertTrue(uri.contains("tok=tok-single-use-1"))
        assertTrue(uri.contains("exp=${t0.plus(Duration.ofMinutes(2)).toEpochMilli()}"))
    }

    @Test
    fun physicalPresenceAllowApprovesPhoneAndStoresFingerprint() {
        var now = t0
        val manager = createManager(clock = { now })
        val offer = manager.startSession("192.168.1.42")

        now = t0.plusSeconds(30)
        val submission = manager.submitPairRequest(
            PairRequest(
                pairingToken = offer.pairingToken,
                phoneDeviceId = "phone-1",
                phoneDisplayName = "Alex's Pixel",
                phoneCertFingerprintSha256 = phoneFp.uppercase(),
            ),
        )
        assertIs<PairSubmissionResult.PendingApproval>(submission)
        assertIs<PairingState.AwaitingApproval>(manager.state.value)
        // No silent pairing: phone is NOT approved before Allow is pressed.
        assertFalse(manager.isPhoneApproved(phoneFp))

        now = t0.plusSeconds(45)
        val response = manager.approvePending()
        assertTrue(response.approved)
        assertEquals("approved", response.reason)
        assertIs<PairingState.Approved>(manager.state.value)
        assertTrue(manager.isPhoneApproved(phoneFp))
        assertEquals("phone-1", manager.approvedPhone(phoneFp)?.deviceId)
    }

    @Test
    fun physicalPresenceDenyRejectsPhoneWithoutStoringFingerprint() {
        var now = t0
        val manager = createManager(clock = { now })
        val offer = manager.startSession("192.168.1.42")

        now = t0.plusSeconds(20)
        assertIs<PairSubmissionResult.PendingApproval>(
            manager.submitPairRequest(
                PairRequest(
                    pairingToken = offer.pairingToken,
                    phoneDeviceId = "phone-intruder",
                    phoneDisplayName = "Unknown Phone",
                    phoneCertFingerprintSha256 = phoneFp,
                ),
            ),
        )

        val response = manager.denyPending()
        assertFalse(response.approved)
        assertEquals("denied_by_user", response.reason)
        assertIs<PairingState.Denied>(manager.state.value)
        assertFalse(manager.isPhoneApproved(phoneFp))
        assertNull(manager.approvedPhone(phoneFp))
    }

    @Test
    fun singleUseTokenCannotBeReusedAfterSubmissionOrDenial() {
        var now = t0
        val manager = createManager(
            clock = { now },
            tokens = mutableListOf("reused-token", "reused-token"),
        )
        val offer = manager.startSession("192.168.1.42")

        val req = PairRequest(
            pairingToken = offer.pairingToken,
            phoneDeviceId = "phone-1",
            phoneDisplayName = "Phone 1",
            phoneCertFingerprintSha256 = phoneFp,
        )
        assertIs<PairSubmissionResult.PendingApproval>(manager.submitPairRequest(req))

        // Concurrent/duplicate submission while awaiting approval is rejected.
        val dup = manager.submitPairRequest(req)
        assertIs<PairSubmissionResult.Rejected>(dup)
        assertEquals("approval_already_pending", dup.reason)

        manager.denyPending()

        // Even after denial, replaying the consumed token is rejected.
        val afterDeny = manager.submitPairRequest(req)
        assertIs<PairSubmissionResult.Rejected>(afterDeny)
        assertEquals("no_active_pairing_session", afterDeny.reason)

        // Even if a new session somehow produced the same token, consumedTokens rejects it.
        manager.startSession("192.168.1.42")
        val replay = manager.submitPairRequest(req)
        assertIs<PairSubmissionResult.Rejected>(replay)
        assertEquals("invalid_token", replay.reason)
    }

    @Test
    fun expiredTokenIsRejectedAtAndAfterTwoMinutes() {
        var now = t0
        val manager = createManager(clock = { now })
        val offer = manager.startSession("192.168.1.42")

        // Exactly at expiry (t0 + 2m) must be expired.
        now = t0.plus(Duration.ofMinutes(2))
        val rejected = manager.submitPairRequest(
            PairRequest(
                pairingToken = offer.pairingToken,
                phoneDeviceId = "phone-1",
                phoneDisplayName = "Phone 1",
                phoneCertFingerprintSha256 = phoneFp,
            ),
        )
        assertIs<PairSubmissionResult.Rejected>(rejected)
        assertEquals("token_expired", rejected.reason)
        assertIs<PairingState.Expired>(manager.state.value)
    }

    @Test
    fun approvalFailsIfOfferExpiresWhileAwaitingUser() {
        var now = t0
        val manager = createManager(clock = { now })
        val offer = manager.startSession("192.168.1.42")

        now = t0.plusSeconds(110)
        assertIs<PairSubmissionResult.PendingApproval>(
            manager.submitPairRequest(
                PairRequest(
                    pairingToken = offer.pairingToken,
                    phoneDeviceId = "phone-1",
                    phoneDisplayName = "Phone 1",
                    phoneCertFingerprintSha256 = phoneFp,
                ),
            ),
        )

        now = t0.plusSeconds(121)
        val response = manager.approvePending()
        assertFalse(response.approved)
        assertEquals("token_expired", response.reason)
        assertIs<PairingState.Expired>(manager.state.value)
        assertFalse(manager.isPhoneApproved(phoneFp))
    }

    @Test
    fun invalidTokenAndMalformedFingerprintAreRejected() {
        val manager = createManager(clock = { t0 })
        val offer = manager.startSession("192.168.1.42")

        val badFp = manager.submitPairRequest(
            PairRequest(
                pairingToken = offer.pairingToken,
                phoneDeviceId = "phone-1",
                phoneDisplayName = "Phone 1",
                phoneCertFingerprintSha256 = "not-a-sha256",
            ),
        )
        assertIs<PairSubmissionResult.Rejected>(badFp)
        assertEquals("invalid_phone_fingerprint", badFp.reason)

        val badTok = manager.submitPairRequest(
            PairRequest(
                pairingToken = "wrong-token",
                phoneDeviceId = "phone-1",
                phoneDisplayName = "Phone 1",
                phoneCertFingerprintSha256 = phoneFp,
            ),
        )
        assertIs<PairSubmissionResult.Rejected>(badTok)
        assertEquals("invalid_token", badTok.reason)
    }

    @Test
    fun cancelAndRevokeEnforceImmediateInvalidation() {
        val manager = createManager(clock = { t0 })
        val offer1 = manager.startSession("192.168.1.42")
        manager.cancelSession()
        assertIs<PairingState.Idle>(manager.state.value)

        val afterCancel = manager.submitPairRequest(
            PairRequest(
                pairingToken = offer1.pairingToken,
                phoneDeviceId = "phone-1",
                phoneDisplayName = "Phone 1",
                phoneCertFingerprintSha256 = phoneFp,
            ),
        )
        assertIs<PairSubmissionResult.Rejected>(afterCancel)

        val offer2 = manager.startSession("192.168.1.42")
        assertIs<PairSubmissionResult.PendingApproval>(
            manager.submitPairRequest(
                PairRequest(
                    pairingToken = offer2.pairingToken,
                    phoneDeviceId = "phone-2",
                    phoneDisplayName = "Phone 2",
                    phoneCertFingerprintSha256 = secondPhoneFp,
                ),
            ),
        )
        assertTrue(manager.approvePending().approved)
        assertTrue(manager.isPhoneApproved(secondPhoneFp))

        assertTrue(manager.revokePhone(secondPhoneFp))
        assertFalse(manager.isPhoneApproved(secondPhoneFp))
        assertFalse(manager.revokePhone(secondPhoneFp))
    }
}
