package org.sovereigntv.policy

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TvPolicyEngineTest {
    private val t0 = Instant.parse("2026-12-30T18:00:00Z")

    private fun createEngine() = TvPolicyEngine(
        config = PolicyConfig(
            guestAppPolicies = mapOf(
                "com.netflix.ninja" to GuestAppPolicy.LockedProfile(
                    profileId = "guest-profile",
                    profileLabel = "Guest",
                ),
                "com.google.android.youtube.tv" to GuestAppPolicy.CastOnly(
                    protocols = setOf(CastProtocol.DIAL, CastProtocol.GOOGLE_CAST),
                ),
                "org.sovereigntv.livetv" to GuestAppPolicy.StatelessLocal,
                "com.android.settings" to GuestAppPolicy.Blocked,
            ),
            householdProfiles = mapOf(
                "kid" to HouseholdProfile(
                    id = "kid",
                    displayName = "Sam",
                    tier = ProfileTier.CHILD,
                    dailyMinutesLimit = 60,
                    allowedPackages = setOf("com.pbs.kids", "org.sovereigntv.livetv"),
                ),
            ),
        ),
    )

    @Test
    fun guestModeLocksProfileAndBlocksSwitching() {
        val engine = createEngine()
        engine.dispatch(TvEvent.GuestSessionStarted(t0, "g-1"))

        val decision = engine.evaluateAppLaunch("com.netflix.ninja")
        assertIs<LaunchDecision.AllowLockedProfile>(decision)
        assertEquals("guest-profile", decision.profileId)

        engine.dispatch(TvEvent.ProfileSwitchAttempted(t0, "com.netflix.ninja", "parent-profile"))
        assertIs<TvEvent.ProfileSwitchBlocked>(engine.ledger.last())
    }

    @Test
    fun guestModeEnforcesCastOnly() {
        val engine = createEngine()
        engine.dispatch(TvEvent.GuestSessionStarted(t0, "g-2"))
        engine.dispatch(TvEvent.AppLaunchRequested(t0, "com.google.android.youtube.tv"))

        val event = engine.ledger.last()
        assertIs<TvEvent.CastOnlyPrompted>(event)
        assertTrue(event.requirePairingPin)
    }

    @Test
    fun childTierEnforcesAllowlistAndBudget() {
        val engine = createEngine()
        engine.dispatch(TvEvent.HouseholdSessionStarted(t0, "kid"))
        assertIs<LaunchDecision.AllowDirect>(engine.evaluateAppLaunch("com.pbs.kids"))
        assertIs<LaunchDecision.Deny>(engine.evaluateAppLaunch("com.netflix.ninja"))

        engine.dispatch(TvEvent.ScreenTimeTicked(t0, 60))
        val over = engine.evaluateAppLaunch("com.pbs.kids")
        assertIs<LaunchDecision.Deny>(over)
        assertEquals("daily_budget_reached", over.reason)
    }

    @Test
    fun exponentialPinLockoutMatchesPolicy() {
        assertEquals(0, PinLockoutPolicy.lockoutMinutesForFailures(2))
        assertEquals(1, PinLockoutPolicy.lockoutMinutesForFailures(3))
        assertEquals(2, PinLockoutPolicy.lockoutMinutesForFailures(4))
        assertEquals(4, PinLockoutPolicy.lockoutMinutesForFailures(5))
        assertEquals(5, PinLockoutPolicy.lockoutMinutesForFailures(9))
    }
}
