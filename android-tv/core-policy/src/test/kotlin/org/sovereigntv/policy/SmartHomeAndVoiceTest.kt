package org.sovereigntv.policy

import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SmartHomeAndVoiceTest {
    private val t0 = Instant.parse("2027-01-01T19:00:00Z")

    private fun tempStore(): SmartHomeConfigStore {
        val dir = Files.createTempDirectory("sovereigntv-smarthome-test").toFile()
        dir.deleteOnExit()
        return SmartHomeConfigStore(File(dir, "smarthome.json"), File(dir, "smarthome.token"))
    }

    @Test
    fun lanUrlValidatorAllowsPrivateLanAndRejectsPublicCloudUrls() {
        assertTrue(LanUrlValidator.isPrivateLanUrl("http://192.168.1.50:8123"))
        assertTrue(LanUrlValidator.isPrivateLanUrl("http://10.0.0.12:8123"))
        assertTrue(LanUrlValidator.isPrivateLanUrl("http://172.16.4.9:8123"))
        assertTrue(LanUrlValidator.isPrivateLanUrl("http://homeassistant.local:8123"))
        assertFalse(LanUrlValidator.isPrivateLanUrl("https://example.com"))
        assertFalse(LanUrlValidator.isPrivateLanUrl("https://8.8.8.8:8123"))
        assertFalse(LanUrlValidator.isPrivateLanUrl("https://myhome.ui.nabu.casa"))
    }

    @Test
    fun smartHomeStoreRejectsNonLanAndNeverLeaksRawTokenInSafeJson() {
        val store = tempStore()
        val rejected = store.save(
            enabled = true,
            baseUrl = "https://cloud.example.com",
            accessToken = "secret-ha-token-999",
            thermostatEntity = "climate.living_room",
            cameraEntities = listOf("camera.front_door"),
        )
        assertIs<SmartHomeSaveResult.Rejected>(rejected)
        assertEquals("non_lan_url", rejected.reason)

        val saved = store.save(
            enabled = true,
            baseUrl = "http://192.168.1.50:8123",
            accessToken = "secret-ha-token-999",
            thermostatEntity = "climate.living_room",
            cameraEntities = listOf("camera.front_door"),
        )
        assertIs<SmartHomeSaveResult.Saved>(saved)
        assertTrue(saved.tokenConfigured)

        val safeJson = store.exportSafeJson(includeUpdated = true)
        assertTrue(safeJson.contains("\"token_configured\":true"))
        assertFalse(safeJson.contains("secret-ha-token-999"), "Raw HA token must never appear in safe JSON")
        assertEquals("secret-ha-token-999", store.readToken())
    }

    @Test
    fun voiceRouterAllowsTighteningAndStrictlyDeniesAllLoosening() {
        val engine = TvPolicyEngine(
            config = PolicyConfig(
                householdProfiles = mapOf("parent" to HouseholdProfile("parent", "Parent", ProfileTier.ADULT)),
            ),
        )
        val router = VoiceCommandRouter(engine, clock = { t0 })
        var overlayVisible = false

        assertTrue(router.route("show_dashboard", onOverlayVisible = { overlayVisible = it }).accepted)
        assertTrue(overlayVisible)
        assertTrue(router.route("hide_dashboard", onOverlayVisible = { overlayVisible = it }).accepted)
        assertFalse(overlayVisible)
        assertTrue(router.route("start_guest_mode").accepted)
        assertIs<SessionState.GuestActive>(engine.state.value)
        assertTrue(router.route("lock_tv").accepted)
        assertIs<SessionState.Locked>(engine.state.value)

        for (loosening in listOf("unlock_app", "disable_curfew", "bypass_chores", "switch_to_adult")) {
            val res = router.route(loosening)
            assertFalse(res.accepted, "Loosening command $loosening must be denied")
            assertEquals("loosening_not_allowed_via_voice", res.reason)
        }
    }

    @Test
    fun voiceRouterBlocksCameraAndThermostatInGuestModeAndAllowsInHouseholdMode() {
        val engine = TvPolicyEngine(
            config = PolicyConfig(
                householdProfiles = mapOf("parent" to HouseholdProfile("parent", "Parent", ProfileTier.ADULT)),
            ),
        )
        val router = VoiceCommandRouter(engine, clock = { t0 })

        engine.dispatch(TvEvent.GuestSessionStarted(t0, "guest-1"))
        val guestCam = router.route("show_camera", arg = "camera.front_door")
        assertFalse(guestCam.accepted)
        assertEquals("blocked_in_guest_mode", guestCam.reason)
        assertIs<TvEvent.GuestSmartHomeBlocked>(engine.ledger.last())

        val guestThermo = router.route("set_thermostat", arg = "71")
        assertFalse(guestThermo.accepted)
        assertEquals("blocked_in_guest_mode", guestThermo.reason)

        // Household session allows camera & thermostat.
        engine.dispatch(TvEvent.HouseholdSessionStarted(t0.plusSeconds(5), "parent"))
        var shownCam = ""
        var setTemp = 0.0
        assertTrue(router.route("show_camera", arg = "camera.front_door", onShowCamera = { shownCam = it }).accepted)
        assertEquals("camera.front_door", shownCam)
        assertTrue(router.route("set_thermostat", arg = "70.5", onSetThermostat = { setTemp = it }).accepted)
        assertEquals(70.5, setTemp)
    }
}
