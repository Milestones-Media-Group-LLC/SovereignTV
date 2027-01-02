package org.sovereigntv.policy

import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ChoreGateTest {
    private val t0 = Instant.parse("2027-01-01T18:00:00Z")

    private fun tempDashboardStore(): FamilyDashboardStore {
        val dir = Files.createTempDirectory("sovereigntv-chore-gate").toFile()
        dir.deleteOnExit()
        return FamilyDashboardStore(File(dir, "dashboard.json"), clock = { t0 })
    }

    @Test
    fun kidProfileChoreGateBlocksUntilLastChoreCompletes() {
        val store = tempDashboardStore()
        store.save(
            chores = listOf(
                FamilyChore("c1", "Math Homework", "Sam", completed = false),
                FamilyChore("c2", "Feed Dog", "Sam", completed = false),
                FamilyChore("c3", "Take Out Trash", "Alex", completed = false),
            ),
        )
        val engine = TvPolicyEngine(
            config = PolicyConfig(
                householdProfiles = mapOf(
                    "kid" to HouseholdProfile(
                        id = "kid",
                        displayName = "Sam",
                        tier = ProfileTier.CHILD,
                        allowedPackages = setOf("com.pbs.kids"),
                    ),
                ),
                choreGateProfiles = listOf(
                    ChoreGateProfileRule(profileId = "kid", assignee = "Sam", requireChoresComplete = true),
                ),
            ),
        )

        engine.dispatch(TvEvent.HouseholdSessionStarted(t0, "kid"))
        val blocked = engine.evaluateAppLaunch("com.pbs.kids", store.snapshot.value)
        assertIs<LaunchDecision.RequireChoresComplete>(blocked)
        assertEquals("Sam", blocked.assignee)
        assertEquals(2, blocked.remainingChores.size)

        // Completing 1 of 2 chores still blocks.
        store.toggleChore("c1", completed = true)
        val stillBlocked = engine.evaluateAppLaunch("com.pbs.kids", store.snapshot.value)
        assertIs<LaunchDecision.RequireChoresComplete>(stillBlocked)
        assertEquals(1, stillBlocked.remainingChores.size)

        // Completing final chore for Sam unlocks immediately (Alex's chore doesn't block Sam).
        store.toggleChore("c2", completed = true)
        assertIs<LaunchDecision.AllowDirect>(engine.evaluateAppLaunch("com.pbs.kids", store.snapshot.value))
    }

    @Test
    fun appGroupChoreGateSupportsPinOverrideAndRelocksOnSessionLock() {
        val store = tempDashboardStore()
        store.save(
            chores = listOf(
                FamilyChore("c1", "Practice Piano", "Sam", completed = false),
            ),
        )
        val engine = TvPolicyEngine(
            config = PolicyConfig(
                householdProfiles = mapOf(
                    "parent" to HouseholdProfile("parent", "Parent", ProfileTier.ADULT),
                ),
                appGroups = listOf(
                    AppGroup(
                        id = "games",
                        name = "Games",
                        packages = setOf("com.mojang.minecraftpe"),
                        requirePin = false,
                        requireChoresComplete = true,
                        choreAssignee = "Sam",
                    ),
                ),
            ),
        )

        engine.dispatch(TvEvent.HouseholdSessionStarted(t0, "parent"))
        val gated = engine.evaluateAppLaunch("com.mojang.minecraftpe", store.snapshot.value)
        assertIs<LaunchDecision.RequireChoresComplete>(gated)
        assertEquals("Sam", gated.assignee)

        // Admin PIN override unlocks for the current session.
        engine.unlockPackageForSession("com.mojang.minecraftpe", t0.plusSeconds(5))
        assertIs<LaunchDecision.AllowDirect>(engine.evaluateAppLaunch("com.mojang.minecraftpe", store.snapshot.value))

        // SessionLock clears override -> gated again on next session.
        engine.dispatch(TvEvent.SessionLocked(t0.plusSeconds(10)))
        engine.dispatch(TvEvent.HouseholdSessionStarted(t0.plusSeconds(15), "parent"))
        assertIs<LaunchDecision.RequireChoresComplete>(
            engine.evaluateAppLaunch("com.mojang.minecraftpe", store.snapshot.value),
        )
    }
}
