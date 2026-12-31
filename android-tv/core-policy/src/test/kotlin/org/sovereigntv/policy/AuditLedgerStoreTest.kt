package org.sovereigntv.policy

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AuditLedgerStoreTest {
    private val t0 = Instant.parse("2026-12-31T18:00:00Z")

    private fun tempLedgerFile(): File {
        val dir = Files.createTempDirectory("sovereigntv-audit-test").toFile()
        dir.deleteOnExit()
        return File(dir, "audit_ledger.jsonl")
    }

    @Test
    fun appendRecentAndExportJsonPersistAcrossStoreInstances() {
        val file = tempLedgerFile()
        val store = AuditLedgerStore(file)

        store.append(TvEvent.AppLaunchAllowed(t0, "com.netflix.ninja", "guest-profile"))
        store.append(
            TvEvent.CastOnlyPrompted(
                timestamp = t0.plusSeconds(5),
                packageName = "com.google.android.youtube.tv",
                protocols = setOf(CastProtocol.GOOGLE_CAST),
                requirePairingPin = true,
            ),
        )
        store.append(
            TvEvent.ProfileSwitchBlocked(
                timestamp = t0.plusSeconds(10),
                packageName = "com.netflix.ninja",
                lockedProfileId = "guest-profile",
                attemptedProfileId = "parent-profile",
            ),
        )
        store.append(
            TvEvent.NetworkEgressBlocked(
                timestamp = t0.plusSeconds(15),
                packageName = "lan.dns.sinkhole",
                host = "telemetry.example.com",
                reason = "telemetry_blocklist",
            ),
        )

        // Re-open on the same file to verify durable JSONL persistence.
        val reopened = AuditLedgerStore(file)
        val all = reopened.recent(limit = 10)
        assertEquals(4, all.size)
        assertEquals("app_launch_allowed", all[0].type)
        assertEquals("cast_only_prompted", all[1].type)
        assertEquals("profile_switch_blocked", all[2].type)
        assertEquals("network_egress_blocked", all[3].type)

        val limited = reopened.recent(limit = 2)
        assertEquals(2, limited.size)
        assertEquals("profile_switch_blocked", limited[0].type)
        assertEquals("network_egress_blocked", limited[1].type)

        val exported = reopened.exportJson(limit = 10)
        assertTrue(exported.startsWith("{\"events\":["))
        assertTrue(exported.endsWith("]}"))
        assertTrue(exported.contains("\"locked_profile_id\":\"guest-profile\""))
        assertTrue(exported.contains("\"host\":\"telemetry.example.com\""))
    }

    @Test
    fun eraseWithTombstoneWipesHistoryAndLeavesSingleTombstone() {
        val file = tempLedgerFile()
        val store = AuditLedgerStore(file)
        store.append(TvEvent.SessionLocked(t0, "user"))
        store.append(TvEvent.AppLaunchDenied(t0.plusSeconds(1), "com.android.settings", "blocked_in_guest_mode"))

        val eraseTime = t0.plusSeconds(60)
        val tombstoneMs = store.eraseWithTombstone(eraseTime)
        assertEquals(eraseTime.toEpochMilli(), tombstoneMs)

        val records = store.recent()
        assertEquals(1, records.size)
        assertEquals("ledger_erased", records.single().type)
        assertEquals(eraseTime.toEpochMilli(), records.single().timestampEpochMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun attachToEnginePersistsLiveDispatchedEvents() = runTest(UnconfinedTestDispatcher()) {
        val file = tempLedgerFile()
        val store = AuditLedgerStore(file)
        val engine = TvPolicyEngine(config = PolicyConfig())
        val job = store.attachTo(engine, backgroundScope)

        engine.dispatch(TvEvent.GuestSessionStarted(t0, "guest-1"))
        engine.dispatch(TvEvent.NetworkEgressBlocked(t0.plusSeconds(2), "lan.dns.sinkhole", "ads.example.com", "telemetry_blocklist"))
        job.cancel()

        val records = store.recent()
        assertEquals(2, records.size)
        assertEquals("guest_session_started", records[0].type)
        assertEquals("network_egress_blocked", records[1].type)
    }

    @Test
    fun profileSwitchGuardBlocksPickerAndEmitsAuditEventInGuestMode() {
        val engine = TvPolicyEngine(
            config = PolicyConfig(
                guestAppPolicies = mapOf(
                    "com.netflix.ninja" to GuestAppPolicy.LockedProfile(
                        profileId = "guest-profile",
                        profileLabel = "Guest",
                        requirePinToSwitch = true,
                    ),
                ),
            ),
        )
        val guard = ProfileSwitchGuard(engine = engine, clock = { t0 })
        engine.dispatch(TvEvent.GuestSessionStarted(t0, "guest-42"))

        // Allowed when staying on the locked profile.
        assertIs<ProfileSwitchDecision.Allowed>(
            guard.evaluateProfileSelection("com.netflix.ninja", "guest-profile"),
        )

        // Blocked when profile picker appears on screen.
        val decision = guard.evaluateWindowCues("com.netflix.ninja", listOf("Who's watching?", "Parent"))
        assertIs<ProfileSwitchDecision.RequireAdminPin>(decision)
        assertEquals("guest-profile", decision.lockedProfileId)
        assertEquals("profile_picker", decision.attemptedProfileId)
        assertIs<TvEvent.ProfileSwitchBlocked>(engine.ledger.last())
    }
}
