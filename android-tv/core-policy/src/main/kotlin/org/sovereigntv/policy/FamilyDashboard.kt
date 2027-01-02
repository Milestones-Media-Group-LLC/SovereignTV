package org.sovereigntv.policy

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.Instant

/** Skylight-style household calendar entry rendered on the TV Family Dashboard. */
public data class CalendarEvent(
    val id: String,
    val title: String,
    val member: String,
    val colorHex: String = "#3B82F6",
    val startEpochMs: Long,
    val endEpochMs: Long,
)

/** Interactive household chore rendered with a D-Pad checkbox on the TV Family Dashboard. */
public data class FamilyChore(
    val id: String,
    val title: String,
    val assignee: String,
    val completed: Boolean = false,
)

/** Snapshot of the local-only Family Dashboard state. */
public data class FamilyDashboardSnapshot(
    val events: List<CalendarEvent> = emptyList(),
    val chores: List<FamilyChore> = emptyList(),
    val updatedAtEpochMs: Long = 0L,
) {
    /** Returns incomplete chores assigned to [assignee] (or all incomplete chores when `"Family"`). */
    public fun incompleteChoresFor(assignee: String): List<FamilyChore> {
        val target = assignee.trim()
        return chores.filter { chore ->
            !chore.completed && (
                target.equals("Family", ignoreCase = true) ||
                    chore.assignee.equals(target, ignoreCase = true) ||
                    chore.assignee.equals("Family", ignoreCase = true)
                )
        }
    }
}

/**
 * File-backed JSON store for the local-only Skylight-style Family Dashboard.
 * Never contacts any cloud calendar or OAuth service.
 */
public class FamilyDashboardStore(
    private val storeFile: File,
    private val clock: () -> Instant = Instant::now,
) {
    private val lock = Any()
    private val _snapshot = MutableStateFlow(loadFromDisk())
    public val snapshot: StateFlow<FamilyDashboardSnapshot> = _snapshot.asStateFlow()

    /**
     * Replaces events/chores (preserving existing lists when null) and optionally parses & merges
     * RFC-5545 [icsText] `VEVENT` entries by event ID.
     */
    public fun save(
        events: List<CalendarEvent>? = null,
        chores: List<FamilyChore>? = null,
        icsText: String? = null,
    ): FamilyDashboardSnapshot = synchronized(lock) {
        val current = _snapshot.value
        val baseEvents = events ?: current.events
        val mergedEvents = if (!icsText.isNullOrBlank()) {
            val parsed = IcsCalendarParser.parse(icsText)
            val byId = LinkedHashMap<String, CalendarEvent>()
            baseEvents.forEach { byId[it.id] = it }
            parsed.forEach { byId[it.id] = it }
            byId.values.sortedBy { it.startEpochMs }
        } else {
            baseEvents.sortedBy { it.startEpochMs }
        }
        val next = FamilyDashboardSnapshot(
            events = mergedEvents,
            chores = chores ?: current.chores,
            updatedAtEpochMs = clock().toEpochMilli(),
        )
        persistLocked(next)
        _snapshot.value = next
        next
    }

    /** Toggles or sets completion state for [choreId]; returns updated chore or `null`. */
    public fun toggleChore(choreId: String, completed: Boolean? = null): FamilyChore? = synchronized(lock) {
        val current = _snapshot.value
        val idx = current.chores.indexOfFirst { it.id == choreId }
        if (idx < 0) return null
        val target = current.chores[idx]
        val updated = target.copy(completed = completed ?: !target.completed)
        val nextChores = current.chores.toMutableList().apply { this[idx] = updated }
        val next = current.copy(chores = nextChores, updatedAtEpochMs = clock().toEpochMilli())
        persistLocked(next)
        _snapshot.value = next
        updated
    }

    /** Serializes the current snapshot to `/v1/dashboard` wire JSON. */
    public fun exportJson(includeUpdatedFlag: Boolean = false): String =
        serializeSnapshot(_snapshot.value, includeUpdatedFlag)

    private fun persistLocked(data: FamilyDashboardSnapshot) {
        val parent = storeFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        storeFile.writeText(serializeSnapshot(data, includeUpdatedFlag = false), StandardCharsets.UTF_8)
    }

    private fun loadFromDisk(): FamilyDashboardSnapshot {
        if (!storeFile.exists()) return FamilyDashboardSnapshot()
        val raw = storeFile.readText(StandardCharsets.UTF_8).trim()
        if (raw.isEmpty()) return FamilyDashboardSnapshot()
        return parseSnapshotJson(raw)
    }

    public companion object {
        internal fun serializeSnapshot(data: FamilyDashboardSnapshot, includeUpdatedFlag: Boolean): String {
            val eventsJson = data.events.joinToString(",", "[", "]") { ev ->
                val memberEsc = jsonString(ev.member)
                "{\"id\":${jsonString(ev.id)},\"title\":${jsonString(ev.title)}," +
                    "\"member\":$memberEsc,\"member_name\":$memberEsc," +
                    "\"color_hex\":${jsonString(ev.colorHex)}," +
                    "\"start_epoch_ms\":${ev.startEpochMs},\"end_epoch_ms\":${ev.endEpochMs}}"
            }
            val choresJson = data.chores.joinToString(",", "[", "]") { ch ->
                "{\"id\":${jsonString(ch.id)},\"title\":${jsonString(ch.title)}," +
                    "\"assignee\":${jsonString(ch.assignee)},\"completed\":${ch.completed}}"
            }
            val prefix = if (includeUpdatedFlag) "\"updated\":true," else ""
            return "{${prefix}\"events\":$eventsJson,\"chores\":$choresJson,\"updated_at_epoch_ms\":${data.updatedAtEpochMs}}"
        }

        private fun parseSnapshotJson(raw: String): FamilyDashboardSnapshot {
            val eventsBlock = extractArrayBlock(raw, "events")
            val choresBlock = extractArrayBlock(raw, "chores")
            val updatedAt = extractLong(raw, "updated_at_epoch_ms") ?: 0L
            val events = splitJsonObjects(eventsBlock).mapNotNull { obj ->
                val id = extractString(obj, "id") ?: return@mapNotNull null
                val title = extractString(obj, "title") ?: return@mapNotNull null
                val member = extractString(obj, "member") ?: extractString(obj, "member_name") ?: "Family"
                val color = extractString(obj, "color_hex") ?: "#3B82F6"
                val start = extractLong(obj, "start_epoch_ms") ?: 0L
                val end = extractLong(obj, "end_epoch_ms") ?: start
                CalendarEvent(id, title, member, color, start, end)
            }
            val chores = splitJsonObjects(choresBlock).mapNotNull { obj ->
                val id = extractString(obj, "id") ?: return@mapNotNull null
                val title = extractString(obj, "title") ?: return@mapNotNull null
                val assignee = extractString(obj, "assignee") ?: "Family"
                val completed = extractBoolean(obj, "completed") ?: false
                FamilyChore(id, title, assignee, completed)
            }
            return FamilyDashboardSnapshot(events, chores, updatedAt)
        }

        private fun extractArrayBlock(raw: String, key: String): String {
            val keyIdx = raw.indexOf("\"$key\"")
            if (keyIdx < 0) return ""
            val start = raw.indexOf('[', keyIdx)
            if (start < 0) return ""
            var depth = 0
            for (i in start until raw.length) {
                if (raw[i] == '[') depth++
                if (raw[i] == ']') {
                    depth--
                    if (depth == 0) return raw.substring(start + 1, i)
                }
            }
            return ""
        }

        private fun splitJsonObjects(arrayInner: String): List<String> {
            val out = mutableListOf<String>()
            var depth = 0
            var start = -1
            for (i in arrayInner.indices) {
                if (arrayInner[i] == '{') {
                    if (depth == 0) start = i
                    depth++
                } else if (arrayInner[i] == '}') {
                    depth--
                    if (depth == 0 && start >= 0) {
                        out.add(arrayInner.substring(start, i + 1))
                        start = -1
                    }
                }
            }
            return out
        }

        private fun extractString(obj: String, key: String): String? =
            Regex("\"$key\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(obj)?.groupValues?.getOrNull(1)
                ?.replace("\\\"", "\"")?.replace("\\\\", "\\")

        private fun extractLong(obj: String, key: String): Long? =
            Regex("\"$key\"\\s*:\\s*(-?\\d+)").find(obj)?.groupValues?.getOrNull(1)?.toLongOrNull()

        private fun extractBoolean(obj: String, key: String): Boolean? =
            Regex("\"$key\"\\s*:\\s*(true|false)").find(obj)?.groupValues?.getOrNull(1)?.toBooleanStrictOrNull()

        private fun jsonString(value: String): String = buildString(value.length + 2) {
            append('"')
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
            append('"')
        }
    }
}
