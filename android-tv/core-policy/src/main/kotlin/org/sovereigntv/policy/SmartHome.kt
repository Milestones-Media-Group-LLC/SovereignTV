package org.sovereigntv.policy

import java.io.File
import java.net.URI
import java.nio.charset.StandardCharsets
import java.time.Instant

/** Local-only Home Assistant LAN bridge configuration (disabled by default). */
public data class HomeAssistantConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val thermostatEntity: String = "",
    val cameraEntities: List<String> = emptyList(),
)

/** Snapshot of a Home Assistant climate/thermostat entity. */
public data class ThermostatState(
    val entityId: String,
    val currentTemp: Double,
    val targetTemp: Double,
    val hvacMode: String,
)

/** Result of routing a voice command through [VoiceCommandRouter]. */
public data class VoiceCommandResult(
    val accepted: Boolean,
    val action: String,
    val reason: String? = null,
)

/** Result of saving [HomeAssistantConfig] in [SmartHomeConfigStore]. */
public sealed interface SmartHomeSaveResult {
    public data class Saved(
        val config: HomeAssistantConfig,
        val tokenConfigured: Boolean,
    ) : SmartHomeSaveResult

    public data class Rejected(
        val reason: String,
    ) : SmartHomeSaveResult
}

/** Validates that Home Assistant URLs strictly target private LAN / RFC-1918 / `.local` hosts. */
public object LanUrlValidator {
    public fun isPrivateLanUrl(rawUrl: String): Boolean {
        val uri = try {
            URI(rawUrl.trim())
        } catch (_: IllegalArgumentException) {
            return false
        }
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return false
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "::1" || host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home.arpa")) {
            return true
        }
        if (host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80:")) return true
        return isRfc1918OrLoopbackIpv4(host)
    }

    private fun isRfc1918OrLoopbackIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val (a, b) = octets[0] to octets[1]
        return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
    }
}

/**
 * File-backed store for [HomeAssistantConfig]. Stores the long-lived access token in a separate
 * file and NEVER serializes raw tokens into [exportSafeJson].
 */
public class SmartHomeConfigStore(
    private val configFile: File,
    private val tokenFile: File,
) {
    private val lock = Any()
    private var cachedConfig: HomeAssistantConfig = loadConfigLocked()

    public fun config(): HomeAssistantConfig = synchronized(lock) { cachedConfig }

    public fun isTokenConfigured(): Boolean = synchronized(lock) {
        tokenFile.exists() && tokenFile.readText(StandardCharsets.UTF_8).trim().isNotEmpty()
    }

    public fun readToken(): String? = synchronized(lock) {
        if (!tokenFile.exists()) return null
        tokenFile.readText(StandardCharsets.UTF_8).trim().takeIf { it.isNotEmpty() }
    }

    public fun save(
        enabled: Boolean,
        baseUrl: String,
        accessToken: String?,
        thermostatEntity: String,
        cameraEntities: List<String>,
    ): SmartHomeSaveResult = synchronized(lock) {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        if (enabled && !LanUrlValidator.isPrivateLanUrl(cleanUrl)) {
            return SmartHomeSaveResult.Rejected("non_lan_url")
        }
        val cleanCameras = cameraEntities.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val next = HomeAssistantConfig(
            enabled = enabled,
            baseUrl = cleanUrl,
            thermostatEntity = thermostatEntity.trim(),
            cameraEntities = cleanCameras,
        )
        configFile.parentFile?.mkdirs()
        configFile.writeText(serializeConfig(next, tokenConfigured = false, includeUpdated = false), StandardCharsets.UTF_8)
        if (!accessToken.isNullOrBlank()) {
            tokenFile.parentFile?.mkdirs()
            tokenFile.writeText(accessToken.trim(), StandardCharsets.UTF_8)
        }
        cachedConfig = next
        SmartHomeSaveResult.Saved(next, isTokenConfigured())
    }

    /** Public safe JSON for `GET`/`POST /v1/smarthome/config` — NEVER includes raw access_token. */
    public fun exportSafeJson(includeUpdated: Boolean = false): String = synchronized(lock) {
        serializeConfig(cachedConfig, tokenConfigured = isTokenConfigured(), includeUpdated = includeUpdated)
    }

    private fun loadConfigLocked(): HomeAssistantConfig {
        if (!configFile.exists()) return HomeAssistantConfig()
        val raw = configFile.readText(StandardCharsets.UTF_8).trim()
        if (raw.isEmpty()) return HomeAssistantConfig()
        val enabled = Regex("\"enabled\"\\s*:\\s*(true|false)").find(raw)?.groupValues?.get(1)?.toBooleanStrictOrNull() ?: false
        val baseUrl = extractJsonString(raw, "base_url") ?: ""
        val thermostat = extractJsonString(raw, "thermostat_entity") ?: ""
        val camMatch = Regex("\"camera_entities\"\\s*:\\s*\\[(.*?)]").find(raw)?.groupValues?.get(1) ?: ""
        val cameras = Regex("\"((?:\\\\.|[^\"\\\\])*)\"").findAll(camMatch).map { it.groupValues[1] }.toList()
        return HomeAssistantConfig(enabled, baseUrl, thermostat, cameras)
    }

    private fun serializeConfig(cfg: HomeAssistantConfig, tokenConfigured: Boolean, includeUpdated: Boolean): String {
        val cams = cfg.cameraEntities.joinToString(",", "[", "]") { jsonStr(it) }
        val prefix = if (includeUpdated) "\"updated\":true," else ""
        return "{${prefix}\"enabled\":${cfg.enabled},\"base_url\":${jsonStr(cfg.baseUrl)}," +
            "\"token_configured\":$tokenConfigured,\"thermostat_entity\":${jsonStr(cfg.thermostatEntity)}," +
            "\"camera_entities\":$cams}"
    }

    private fun extractJsonString(raw: String, key: String): String? =
        Regex("\"$key\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(raw)?.groupValues?.getOrNull(1)
            ?.replace("\\\"", "\"")?.replace("\\\\", "\\")

    private fun jsonStr(value: String): String =
        "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""
}

/**
 * Voice command policy router enforcing SovereignTV's core invariant:
 * - Tightening (`lock_tv`, `start_guest_mode`, `show_dashboard`, `hide_dashboard`) is allowed.
 * - Loosening (`unlock_app`, `disable_curfew`, `bypass_chores`, `switch_to_adult`) is ALWAYS denied.
 * - Smart-home cameras & thermostat are strictly blocked in [SessionState.GuestActive].
 */
public class VoiceCommandRouter(
    private val engine: TvPolicyEngine,
    private val clock: () -> Instant = Instant::now,
) {
    public fun route(
        command: String,
        arg: String? = null,
        onOverlayVisible: (Boolean) -> Unit = {},
        onShowCamera: (String) -> Unit = {},
        onSetThermostat: (Double) -> Unit = {},
    ): VoiceCommandResult {
        val cmd = command.trim().lowercase()
        val now = clock()
        if (cmd in DENIED_LOOSENING_COMMANDS) {
            return VoiceCommandResult(accepted = false, action = cmd, reason = "loosening_not_allowed_via_voice")
        }
        return when (cmd) {
            "lock_tv" -> {
                engine.dispatch(TvEvent.SessionLocked(now, "voice"))
                VoiceCommandResult(true, cmd)
            }
            "start_guest_mode" -> {
                engine.dispatch(TvEvent.GuestSessionStarted(now, "guest-voice-${now.toEpochMilli()}"))
                VoiceCommandResult(true, cmd)
            }
            "show_dashboard" -> {
                onOverlayVisible(true)
                VoiceCommandResult(true, cmd)
            }
            "hide_dashboard" -> {
                onOverlayVisible(false)
                VoiceCommandResult(true, cmd)
            }
            "show_camera" -> routeGuestRestricted(cmd, arg.orEmpty(), now) { onShowCamera(arg.orEmpty()) }
            "set_thermostat" -> {
                val temp = arg?.toDoubleOrNull()
                    ?: return VoiceCommandResult(false, cmd, "invalid_temperature")
                routeGuestRestricted(cmd, arg, now) { onSetThermostat(temp) }
            }
            else -> VoiceCommandResult(false, cmd, "unknown_command")
        }
    }

    private fun routeGuestRestricted(
        cmd: String,
        entityArg: String,
        now: Instant,
        onAllowed: () -> Unit,
    ): VoiceCommandResult {
        if (engine.state.value is SessionState.GuestActive) {
            engine.dispatch(TvEvent.GuestSmartHomeBlocked(now, cmd, entityArg))
            return VoiceCommandResult(false, cmd, "blocked_in_guest_mode")
        }
        onAllowed()
        return VoiceCommandResult(true, cmd)
    }

    public companion object {
        private val DENIED_LOOSENING_COMMANDS: Set<String> = setOf(
            "unlock_app",
            "disable_curfew",
            "bypass_chores",
            "switch_to_adult",
        )
    }
}
