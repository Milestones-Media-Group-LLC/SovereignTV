package org.sovereigntv.policy

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class PolicyConfigStoreTest {
    private fun tempConfigFile(): File {
        val dir = Files.createTempDirectory("sovereigntv-policy-store").toFile()
        dir.deleteOnExit()
        return File(dir, "policy_config.json")
    }

    @Test
    fun missingFileFallsBackToProvidedDefaults() {
        val defaults = PolicyConfig(
            guestAppPolicies = mapOf("com.android.settings" to GuestAppPolicy.Blocked),
            householdProfiles = mapOf("parent" to HouseholdProfile("parent", "Parent", ProfileTier.ADULT)),
        )
        val store = PolicyConfigStore(tempConfigFile())
        assertEquals(defaults, store.loadOrDefault(defaults))
    }

    @Test
    fun saveAndReloadRoundTripsAllPolicyVariantsAndLocksAtomically() {
        val file = tempConfigFile()
        val defaults = PolicyConfig(
            householdProfiles = mapOf("kid" to HouseholdProfile("kid", "Sam", ProfileTier.CHILD)),
        )
        val updated = defaults.copy(
            guestAppPolicies = mapOf(
                "com.netflix.ninja" to GuestAppPolicy.LockedProfile("guest-1", "Guest", requirePinToSwitch = true),
                "com.google.android.youtube.tv" to GuestAppPolicy.CastOnly(
                    protocols = setOf(CastProtocol.GOOGLE_CAST, CastProtocol.DIAL),
                    requirePairingPin = true,
                ),
                "org.sovereigntv.hdmi" to GuestAppPolicy.StatelessLocal,
                "com.android.settings" to GuestAppPolicy.Blocked,
            ),
            lockedPackages = setOf("com.android.settings", "com.netflix.ninja"),
            choreGatedPackages = setOf("com.mojang.minecraftpe"),
            appGroups = listOf(
                AppGroup(
                    id = "games",
                    name = "Games",
                    packages = setOf("com.mojang.minecraftpe", "com.roblox.client"),
                    requirePin = true,
                    requireChoresComplete = true,
                    choreAssignee = "Sam",
                ),
            ),
            choreGateProfiles = listOf(
                ChoreGateProfileRule(profileId = "kid", assignee = "Sam", requireChoresComplete = true),
            ),
        )

        PolicyConfigStore(file).save(updated)
        assertFalse(File(file.parentFile, "${file.name}.tmp").exists(), "Atomic rename must leave no .tmp file")

        val reloaded = PolicyConfigStore(file).loadOrDefault(defaults)
        assertEquals(updated.householdProfiles, reloaded.householdProfiles)
        assertEquals(updated.lockedPackages, reloaded.lockedPackages)
        assertEquals(updated.choreGatedPackages, reloaded.choreGatedPackages)
        assertEquals(updated.appGroups, reloaded.appGroups)
        assertEquals(updated.choreGateProfiles, reloaded.choreGateProfiles)

        val netflix = reloaded.guestAppPolicies["com.netflix.ninja"]
        assertIs<GuestAppPolicy.LockedProfile>(netflix)
        assertEquals("guest-1", netflix.profileId)
        val yt = reloaded.guestAppPolicies["com.google.android.youtube.tv"]
        assertIs<GuestAppPolicy.CastOnly>(yt)
        assertEquals(setOf(CastProtocol.GOOGLE_CAST, CastProtocol.DIAL), yt.protocols)
        assertIs<GuestAppPolicy.StatelessLocal>(reloaded.guestAppPolicies["org.sovereigntv.hdmi"])
        assertIs<GuestAppPolicy.Blocked>(reloaded.guestAppPolicies["com.android.settings"])
    }
}
