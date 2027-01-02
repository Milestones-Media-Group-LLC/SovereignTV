package org.sovereigntv.launcher

import android.util.Log
import org.json.JSONException
import org.json.JSONObject
import org.sovereigntv.policy.LanUrlValidator
import org.sovereigntv.policy.SessionState
import org.sovereigntv.policy.SmartHomeConfigStore
import org.sovereigntv.policy.ThermostatState
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Local-only Home Assistant LAN REST adapter using stdlib [HttpURLConnection].
 *
 * Security invariants:
 * - Zero network calls when `!config.enabled`, when `sessionState is GuestActive`,
 *   when `baseUrl` fails [LanUrlValidator.isPrivateLanUrl], or when no token is configured.
 * - Zero third-party smart-home SDKs or cloud relays.
 */
class HomeAssistantClient(
    private val configStore: SmartHomeConfigStore,
    private val sessionStateProvider: () -> SessionState,
) {
    /** Fetches the configured thermostat entity state from Home Assistant on LAN. */
    fun fetchThermostatState(): ThermostatState? {
        val ctx = activeLanContext() ?: return null
        val entity = ctx.thermostatEntity.ifBlank { return null }
        val raw = getBytes("${ctx.baseUrl}/api/states/$entity", ctx.token) ?: return null
        return try {
            val json = JSONObject(raw.toString(StandardCharsets.UTF_8))
            val attrs = json.optJSONObject("attributes") ?: JSONObject()
            val current = attrs.optDouble("current_temperature", Double.NaN)
            val target = attrs.optDouble("temperature", Double.NaN)
            if (current.isNaN() && target.isNaN()) return null
            ThermostatState(
                entityId = entity,
                currentTemp = if (current.isNaN()) target else current,
                targetTemp = if (target.isNaN()) current else target,
                hvacMode = json.optString("state", "auto"),
            )
        } catch (e: JSONException) {
            Log.w(TAG, "Malformed thermostat JSON from Home Assistant", e)
            null
        }
    }

    /** Sends a local `climate/set_temperature` service call to Home Assistant. */
    fun setThermostatTarget(targetTemp: Double): Boolean {
        val ctx = activeLanContext() ?: return false
        val entity = ctx.thermostatEntity.ifBlank { return false }
        val body = JSONObject()
            .put("entity_id", entity)
            .put("temperature", targetTemp)
            .toString()
        return postJson("${ctx.baseUrl}/api/services/climate/set_temperature", ctx.token, body)
    }

    /** Fetches a JPEG snapshot from `/api/camera_proxy/<entityId>` on LAN. */
    fun fetchCameraSnapshot(entityId: String): ByteArray? {
        val ctx = activeLanContext() ?: return null
        val cleanEntity = entityId.trim()
        if (cleanEntity.isEmpty()) return null
        return getBytes("${ctx.baseUrl}/api/camera_proxy/$cleanEntity", ctx.token)
    }

    private fun activeLanContext(): LanContext? {
        if (sessionStateProvider() is SessionState.GuestActive) return null
        val cfg = configStore.config()
        if (!cfg.enabled || !LanUrlValidator.isPrivateLanUrl(cfg.baseUrl)) return null
        val token = configStore.readToken() ?: return null
        return LanContext(cfg.baseUrl, token, cfg.thermostatEntity)
    }

    private fun getBytes(urlStr: String, token: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (conn.responseCode in 200..299) conn.inputStream.readBytes() else null
        } catch (e: IOException) {
            Log.w(TAG, "Home Assistant GET failed for $urlStr: ${e.message}", e)
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun postJson(urlStr: String, token: String, payload: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
            conn.responseCode in 200..299
        } catch (e: IOException) {
            Log.w(TAG, "Home Assistant POST failed for $urlStr: ${e.message}", e)
            false
        } finally {
            conn?.disconnect()
        }
    }

    private data class LanContext(
        val baseUrl: String,
        val token: String,
        val thermostatEntity: String,
    )

    companion object {
        private const val TAG = "HomeAssistantClient"
        private const val TIMEOUT_MS = 5_000
    }
}
