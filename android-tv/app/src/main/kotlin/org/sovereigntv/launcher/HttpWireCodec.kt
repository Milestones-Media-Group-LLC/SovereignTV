package org.sovereigntv.launcher

import org.json.JSONArray
import org.json.JSONObject
import org.sovereigntv.policy.AppGroup
import org.sovereigntv.policy.CalendarEvent
import org.sovereigntv.policy.ChoreGateProfileRule
import org.sovereigntv.policy.FamilyChore
import org.sovereigntv.policy.PolicyConfig
import org.sovereigntv.policy.SmartHomeConfigStore
import org.sovereigntv.policy.SmartHomeSaveResult
import org.sovereigntv.policy.VoiceCommandResult
import java.io.BufferedInputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

internal data class HttpRequest(
    val method: String,
    val path: String,
    val body: String,
)

internal data class HttpResponse(
    val statusCode: Int,
    val body: JSONObject,
)

/** Minimal bounded HTTP/1.1 JSON wire codec for LAN [PairingServer] connections. */
internal object HttpWireCodec {
    private const val MAX_HEADER_BYTES = 16 * 1024
    private const val MAX_BODY_BYTES = 64 * 1024

    fun readRequest(input: BufferedInputStream): HttpRequest? {
        val headerBytes = readUntilHeaderEnd(input) ?: return null
        val headerText = headerBytes.toString(StandardCharsets.UTF_8)
        val lines = headerText.split("\r\n")
        val requestLine = lines.firstOrNull()?.split(" ") ?: return null
        if (requestLine.size < 2) return null

        val method = requestLine[0].uppercase()
        val path = requestLine[1]
        var contentLength = 0
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).equals("Content-Length", ignoreCase = true)) {
                contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
            }
        }
        if (contentLength < 0 || contentLength > MAX_BODY_BYTES) return null

        val bodyBytes = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val read = input.read(bodyBytes, offset, contentLength - offset)
            if (read == -1) break
            offset += read
        }
        return HttpRequest(method, path, String(bodyBytes, 0, offset, StandardCharsets.UTF_8))
    }

    fun writeJsonResponse(output: OutputStream, statusCode: Int, json: JSONObject) {
        val payload = json.toString().toByteArray(StandardCharsets.UTF_8)
        val reason = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $statusCode $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${payload.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.UTF_8)

        output.write(headers)
        output.write(payload)
        output.flush()
    }

    private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray? {
        val buffer = ByteArray(MAX_HEADER_BYTES)
        var length = 0
        while (length < MAX_HEADER_BYTES) {
            val next = input.read()
            if (next == -1) return null
            buffer[length++] = next.toByte()
            if (length >= 4 &&
                buffer[length - 4] == '\r'.code.toByte() &&
                buffer[length - 3] == '\n'.code.toByte() &&
                buffer[length - 2] == '\r'.code.toByte() &&
                buffer[length - 1] == '\n'.code.toByte()
            ) {
                return buffer.copyOf(length - 4)
            }
        }
        return null
    }

    fun serializeLocks(cfg: PolicyConfig, includeUpdated: Boolean): JSONObject {
        val groupsJson = JSONArray()
        for (g in cfg.appGroups) {
            groupsJson.put(
                JSONObject()
                    .put("id", g.id)
                    .put("name", g.name)
                    .put("packages", JSONArray(g.packages.sorted()))
                    .put("require_pin", g.requirePin)
                    .put("require_chores_complete", g.requireChoresComplete)
                    .put("chore_assignee", g.choreAssignee ?: JSONObject.NULL),
            )
        }
        val profilesJson = JSONArray()
        for (p in cfg.choreGateProfiles) {
            profilesJson.put(
                JSONObject()
                    .put("profile_id", p.profileId)
                    .put("assignee", p.assignee)
                    .put("require_chores_complete", p.requireChoresComplete),
            )
        }
        return JSONObject().apply {
            if (includeUpdated) put("updated", true)
            put("locked_packages", JSONArray(cfg.lockedPackages.sorted()))
            put("chore_gated_packages", JSONArray(cfg.choreGatedPackages.sorted()))
            put("app_groups", groupsJson)
            put("chore_gate_profiles", profilesJson)
        }
    }

    fun parseCalendarEvents(arr: JSONArray): List<CalendarEvent> =
        (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = obj.optString("id", "").ifBlank { "ev-$i" }
            val title = obj.optString("title", "").ifBlank { return@mapNotNull null }
            val member = obj.optString("member", "").ifBlank { obj.optString("member_name", "Family") }
            val color = obj.optString("color_hex", "#3B82F6")
            val start = obj.optLong("start_epoch_ms", 0L)
            CalendarEvent(id, title, member, color, start, obj.optLong("end_epoch_ms", start))
        }

    fun parseChores(arr: JSONArray): List<FamilyChore> =
        (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = obj.optString("id", "").ifBlank { "ch-$i" }
            val title = obj.optString("title", "").ifBlank { return@mapNotNull null }
            FamilyChore(id, title, obj.optString("assignee", "Family"), obj.optBoolean("completed", false))
        }

    fun parseStringSet(arr: JSONArray?): Set<String> =
        if (arr == null) emptySet() else (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }.toSet()

    fun parseAppGroups(arr: JSONArray?): List<AppGroup> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = obj.optString("id", "").ifBlank { return@mapNotNull null }
            val name = obj.optString("name", id)
            val assignee = if (obj.isNull("chore_assignee")) null else obj.optString("chore_assignee", "").takeIf(String::isNotBlank)
            AppGroup(
                id = id,
                name = name,
                packages = parseStringSet(obj.optJSONArray("packages")),
                requirePin = obj.optBoolean("require_pin", true),
                requireChoresComplete = obj.optBoolean("require_chores_complete", false),
                choreAssignee = assignee,
            )
        }

    fun parseChoreGateProfiles(arr: JSONArray?): List<ChoreGateProfileRule> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val profileId = obj.optString("profile_id", "").trim()
            if (profileId.isEmpty()) return@mapNotNull null
            val assignee = obj.optString("assignee", "").trim().ifEmpty { profileId }
            ChoreGateProfileRule(profileId, assignee, obj.optBoolean("require_chores_complete", true))
        }

    fun handleSaveSmartHomeConfig(json: JSONObject, store: SmartHomeConfigStore): HttpResponse {
        val enabled = json.optBoolean("enabled", false)
        val baseUrl = json.optString("base_url", "")
        val token = if (json.isNull("access_token")) null else json.optString("access_token", "").takeIf(String::isNotBlank)
        val thermostat = json.optString("thermostat_entity", "")
        val cameras = parseStringSet(json.optJSONArray("camera_entities")).toList()
        return when (val res = store.save(enabled, baseUrl, token, thermostat, cameras)) {
            is SmartHomeSaveResult.Saved -> HttpResponse(200, JSONObject(store.exportSafeJson(includeUpdated = true)))
            is SmartHomeSaveResult.Rejected -> HttpResponse(400, JSONObject().put("error", res.reason))
        }
    }

    fun serializeVoiceResult(result: VoiceCommandResult): JSONObject = JSONObject().apply {
        put("accepted", result.accepted)
        put("action", result.action)
        result.reason?.let { put("reason", it) }
    }
}
