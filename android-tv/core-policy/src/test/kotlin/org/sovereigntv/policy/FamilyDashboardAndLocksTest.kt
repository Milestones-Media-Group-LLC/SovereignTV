package org.sovereigntv.policy

import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FamilyDashboardAndLocksTest {
    private val t0 = Instant.parse("2027-01-01T15:00:00Z")

    private fun tempDashboardFile(): File {
        val dir = Files.createTempDirectory("sovereigntv-dash-test").toFile()
        dir.deleteOnExit()
        return File(dir, "family_dashboard.json")
    }

    @Test
    fun appAndGroupPinLocksEnforceAcrossSessionsAndRelockOnSessionLock() {
        val engine = TvPolicyEngine(
            config = PolicyConfig(
                householdProfiles = mapOf(
                    "parent" to HouseholdProfile("parent", "Parent", ProfileTier.ADULT),
                ),
                lockedPackages = setOf("com.android.settings"),
                appGroups = listOf(
                    AppGroup(
                        id = "streaming",
                        name = "Streaming",
                        packages = setOf("com.netflix.ninja", "com.disney.disneyplus"),
                        requirePin = true,
                    ),
                ),
            ),
        )

        engine.dispatch(TvEvent.HouseholdSessionStarted(t0, "parent"))

        val directLock = engine.evaluateAppLaunch("com.android.settings")
        assertIs<LaunchDecision.RequireAdminPin>(directLock)
        assertEquals("app", directLock.lockSource)

        val groupLock = engine.evaluateAppLaunch("com.netflix.ninja")
        assertIs<LaunchDecision.RequireAdminPin>(groupLock)
        assertEquals("group:Streaming", groupLock.lockSource)

        // Unlock for current session -> now allowed.
        engine.unlockPackageForSession("com.netflix.ninja", t0.plusSeconds(5))
        assertIs<TvEvent.AppPinUnlockGranted>(engine.ledger.last())
        assertIs<LaunchDecision.AllowDirect>(engine.evaluateAppLaunch("com.netflix.ninja"))

        // Locking session clears session-scoped unlock -> requires PIN again.
        engine.dispatch(TvEvent.SessionLocked(t0.plusSeconds(10)))
        engine.dispatch(TvEvent.HouseholdSessionStarted(t0.plusSeconds(15), "parent"))
        assertIs<LaunchDecision.RequireAdminPin>(engine.evaluateAppLaunch("com.netflix.ninja"))

        // Live lock update takes effect immediately.
        engine.updateAppLocks(lockedPackages = emptySet(), appGroups = emptyList())
        assertIs<LaunchDecision.AllowDirect>(engine.evaluateAppLaunch("com.android.settings"))
    }

    @Test
    fun icsCalendarParserHandlesUtcAllDayAndFoldedLines() {
        val ics = """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VEVENT
            UID:soccer-1
            SUMMARY:Soccer Practice\, Field
             A
            DTSTART:20270102T140000Z
            DTEND:20270102T153000Z
            END:VEVENT
            BEGIN:VEVENT
            UID:holiday-1
            SUMMARY:Family Movie Night
            DTSTART;VALUE=DATE:20270103
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()

        val parsed = IcsCalendarParser.parse(ics, defaultMember = "Sam", defaultColorHex = "#10B981")
        assertEquals(2, parsed.size)
        assertEquals("soccer-1", parsed[0].id)
        assertEquals("Soccer Practice, FieldA", parsed[0].title)
        assertEquals("Sam", parsed[0].member)
        assertEquals(Instant.parse("2027-01-02T14:00:00Z").toEpochMilli(), parsed[0].startEpochMs)
        assertEquals(Instant.parse("2027-01-02T15:30:00Z").toEpochMilli(), parsed[0].endEpochMs)
        assertEquals("holiday-1", parsed[1].id)
        assertEquals(Instant.parse("2027-01-03T00:00:00Z").toEpochMilli(), parsed[1].startEpochMs)
    }

    @Test
    fun familyDashboardStorePersistsMergesIcsAndTogglesChores() {
        val file = tempDashboardFile()
        val store = FamilyDashboardStore(file, clock = { t0 })

        val saved = store.save(
            events = listOf(
                CalendarEvent("ev-1", "Piano Lesson", "Alex", "#8B5CF6", t0.toEpochMilli(), t0.plusSeconds(3600).toEpochMilli()),
            ),
            chores = listOf(
                FamilyChore("ch-1", "Feed Dog", "Sam", completed = false),
            ),
            icsText = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nUID:ev-ics\nSUMMARY:Dentist\nDTSTART:20270102T100000Z\nEND:VEVENT\nEND:VCALENDAR",
        )
        assertEquals(2, saved.events.size)
        assertEquals(1, saved.chores.size)

        val toggled = store.toggleChore("ch-1")
        assertTrue(toggled?.completed == true)
        assertNull(store.toggleChore("missing-chore"))

        // Verify persistence across fresh store instance.
        val reopened = FamilyDashboardStore(file, clock = { t0 })
        assertEquals(2, reopened.snapshot.value.events.size)
        assertTrue(reopened.snapshot.value.chores.single().completed)

        val toggledOff = reopened.toggleChore("ch-1", completed = false)
        assertFalse(toggledOff?.completed == true)
        assertTrue(reopened.exportJson(includeUpdatedFlag = true).contains("\"updated\":true"))
    }
}
