package org.sovereigntv.policy

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Lean, zero-dependency RFC-5545 iCalendar (`VEVENT`) parser for local `.ics` schedule imports.
 * Extracts `UID`, `SUMMARY`, `DTSTART`, and `DTEND` with zero cloud or OAuth SDKs.
 */
public object IcsCalendarParser {
    private val UTC_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
    private val LOCAL_DT_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
    private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")
    private const val DEFAULT_DURATION_MS: Long = 3_600_000L

    /** Parses `VEVENT` blocks from [icsText] into [CalendarEvent] items. */
    public fun parse(
        icsText: String,
        defaultMember: String = "Family",
        defaultColorHex: String = "#3B82F6",
    ): List<CalendarEvent> {
        val unfolded = unfoldLines(icsText)
        val events = mutableListOf<CalendarEvent>()
        var inEvent = false
        var uid = ""
        var summary = ""
        var startMs: Long? = null
        var endMs: Long? = null

        for (rawLine in unfolded) {
            val line = rawLine.trim()
            if (line.equals("BEGIN:VEVENT", ignoreCase = true)) {
                inEvent = true
                uid = ""
                summary = ""
                startMs = null
                endMs = null
                continue
            }
            if (line.equals("END:VEVENT", ignoreCase = true) && inEvent) {
                inEvent = false
                val start = startMs ?: continue
                val title = summary.ifBlank { "Untitled Event" }
                val id = uid.ifBlank { "ics-$start-${title.hashCode()}" }
                events.add(
                    CalendarEvent(
                        id = id,
                        title = title,
                        member = defaultMember,
                        colorHex = defaultColorHex,
                        startEpochMs = start,
                        endEpochMs = endMs ?: (start + DEFAULT_DURATION_MS),
                    ),
                )
                continue
            }
            if (!inEvent) continue
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) continue
            val key = line.substring(0, colonIdx).substringBefore(';').uppercase()
            val value = line.substring(colonIdx + 1).trim()
            when (key) {
                "UID" -> uid = value
                "SUMMARY" -> summary = unescapeIcsText(value)
                "DTSTART" -> startMs = parseIcsTimestamp(value)
                "DTEND" -> endMs = parseIcsTimestamp(value)
            }
        }
        return events
    }

    private fun unfoldLines(raw: String): List<String> {
        val normalized = raw.replace("\r\n", "\n").replace("\r", "\n")
        val out = mutableListOf<String>()
        for (line in normalized.split('\n')) {
            if ((line.startsWith(' ') || line.startsWith('\t')) && out.isNotEmpty()) {
                out[out.lastIndex] = out.last() + line.substring(1)
            } else {
                out.add(line)
            }
        }
        return out
    }

    private fun parseIcsTimestamp(raw: String): Long? {
        val value = raw.trim()
        return try {
            when {
                value.endsWith("Z") && value.length == 16 ->
                    LocalDateTime.parse(value, UTC_FORMATTER).toInstant(ZoneOffset.UTC).toEpochMilli()
                value.length == 15 && value[8] == 'T' ->
                    LocalDateTime.parse(value, LOCAL_DT_FORMATTER).toInstant(ZoneOffset.UTC).toEpochMilli()
                value.length == 8 ->
                    LocalDate.parse(value, DATE_FORMATTER).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
                else -> null
            }
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun unescapeIcsText(raw: String): String = raw
        .replace("\\n", " ")
        .replace("\\N", " ")
        .replace("\\,", ",")
        .replace("\\;", ";")
        .replace("\\\\", "\\")
}
