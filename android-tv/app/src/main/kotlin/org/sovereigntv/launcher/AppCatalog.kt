package org.sovereigntv.launcher

import android.content.Context
import android.content.Intent
import org.sovereigntv.policy.GuestAppPolicy
import org.sovereigntv.policy.PolicyConfig
import org.sovereigntv.policy.SessionState

/** Installed Android TV Leanback app discovered via [android.content.pm.PackageManager]. */
data class InstalledTvApp(
    val packageName: String,
    val displayName: String,
)

/** Session-filtered launcher grid entry with optional guest policy badge. */
data class LauncherAppItem(
    val packageName: String,
    val displayName: String,
    val guestMode: String,
    val badgeLabel: String? = null,
)

/**
 * Queries installed `LEANBACK_LAUNCHER` apps and filters them strictly by [SessionState]
 * and [PolicyConfig] so blocked apps stay hidden in Guest Mode and child tiers stay allowlisted.
 */
class AppCatalog(
    private val context: Context,
) {
    /** Queries installed TV Leanback apps (excluding SovereignTV itself), sorted by label. */
    fun loadInstalledApps(): List<InstalledTvApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val selfPkg = context.packageName

        return pm.queryIntentActivities(intent, 0)
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == selfPkg) return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
                InstalledTvApp(packageName = pkg, displayName = label)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.displayName.lowercase() }
    }

    /** Resolves a Leanback (or fallback standard) launch intent for [packageName]. */
    fun launchIntentFor(packageName: String): Intent? {
        val pm = context.packageManager
        return pm.getLeanbackLaunchIntentForPackage(packageName)
            ?: pm.getLaunchIntentForPackage(packageName)
    }

    companion object {
        /** Canonical snake_case mode slug matching `/v1/apps` and `/v1/policy`. */
        fun guestModeSlug(policy: GuestAppPolicy): String = when (policy) {
            is GuestAppPolicy.LockedProfile -> "locked_profile"
            is GuestAppPolicy.CastOnly -> "cast_only"
            GuestAppPolicy.StatelessLocal -> "stateless_local"
            GuestAppPolicy.Blocked -> "blocked"
        }

        /** Filters [installed] strictly according to [sessionState] and [config]. */
        fun filterForSession(
            installed: List<InstalledTvApp>,
            sessionState: SessionState,
            config: PolicyConfig,
        ): List<LauncherAppItem> = when (sessionState) {
            SessionState.Locked,
            is SessionState.CurfewEnforced,
            is SessionState.Maintenance,
            -> emptyList()

            is SessionState.HouseholdActive -> {
                val allowed = sessionState.profile.allowedPackages
                installed
                    .filter { app -> allowed == null || app.packageName in allowed }
                    .map { app ->
                        LauncherAppItem(
                            packageName = app.packageName,
                            displayName = app.displayName,
                            guestMode = guestModeSlug(config.policyForGuest(app.packageName)),
                        )
                    }
            }

            is SessionState.GuestActive -> installed.mapNotNull { app ->
                when (val policy = config.policyForGuest(app.packageName)) {
                    GuestAppPolicy.Blocked -> null
                    is GuestAppPolicy.LockedProfile -> LauncherAppItem(
                        packageName = app.packageName,
                        displayName = app.displayName,
                        guestMode = "locked_profile",
                        badgeLabel = "Locked: ${policy.profileLabel}",
                    )
                    is GuestAppPolicy.CastOnly -> LauncherAppItem(
                        packageName = app.packageName,
                        displayName = app.displayName,
                        guestMode = "cast_only",
                        badgeLabel = "Cast Only",
                    )
                    GuestAppPolicy.StatelessLocal -> LauncherAppItem(
                        packageName = app.packageName,
                        displayName = app.displayName,
                        guestMode = "stateless_local",
                        badgeLabel = "Local",
                    )
                }
            }
        }
    }
}
