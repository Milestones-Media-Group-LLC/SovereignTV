package org.sovereigntv.launcher

import android.app.Application
import org.sovereigntv.policy.CastProtocol
import org.sovereigntv.policy.GuestAppPolicy
import org.sovereigntv.policy.HouseholdProfile
import org.sovereigntv.policy.PolicyConfig
import org.sovereigntv.policy.ProfileTier
import org.sovereigntv.policy.TvPolicyEngine

/**
 * Application root holding the single [TvPolicyEngine] instance shared by
 * [MainActivity] (launcher UI) and [GuardAccessibilityService] (OS enforcement).
 */
class SovereignTvApp : Application() {
    lateinit var engine: TvPolicyEngine
        private set

    override fun onCreate() {
        super.onCreate()
        engine = TvPolicyEngine(
            config = PolicyConfig(
                guestAppPolicies = mapOf(
                    "com.netflix.ninja" to GuestAppPolicy.LockedProfile(
                        profileId = "guest-profile",
                        profileLabel = "Guest",
                    ),
                    "com.disney.disneyplus" to GuestAppPolicy.LockedProfile(
                        profileId = "guest-profile",
                        profileLabel = "Guest",
                    ),
                    "com.google.android.youtube.tv" to GuestAppPolicy.CastOnly(
                        protocols = setOf(CastProtocol.GOOGLE_CAST, CastProtocol.DIAL),
                        requirePairingPin = true,
                    ),
                    "com.android.settings" to GuestAppPolicy.Blocked,
                ),
                householdProfiles = mapOf(
                    "parent" to HouseholdProfile(
                        id = "parent",
                        displayName = "Parent",
                        tier = ProfileTier.ADULT,
                    ),
                    "kid" to HouseholdProfile(
                        id = "kid",
                        displayName = "Kids",
                        tier = ProfileTier.CHILD,
                        dailyMinutesLimit = 60,
                        allowedPackages = setOf("com.pbs.kids"),
                    ),
                ),
            ),
        )
    }
}
