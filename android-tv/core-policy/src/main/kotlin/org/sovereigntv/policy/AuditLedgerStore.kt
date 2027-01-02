package org.sovereigntv.policy

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.Instant

/**
 * Single persisted audit entry read back from [AuditLedgerStore].
 */
public data class AuditRecord(
    val timestampEpochMs: Long,
    val type: String,
    val rawJson: String,
)

/**
 * Local-only, append-only JSONL audit ledger store backed by a plain file in the TV app's
 * private storage (zero Room/KSP bloat, zero cloud sync).
 *
 * Wire format per line matches `GET /v1/audit`:
 * `{"timestamp_epoch_ms":<ms>,"type":"<snake_case>","details":{...}}`
 */
public class AuditLedgerStore(
    private val ledgerFile: File,
) {
    private val lock = Any()

    /** Serializes [event] and appends a single JSON line to [ledgerFile]. */
    public fun append(event: TvEvent): AuditRecord {
        synchronized(lock) {
            if (event is TvEvent.LedgerErased) {
                eraseWithTombstoneLocked(event.timestamp)
                val line = serializeEvent(event)
                return AuditRecord(event.timestamp.toEpochMilli(), eventTypeName(event), line)
            }
            ensureParentDir()
            val line = serializeEvent(event)
            ledgerFile.appendText("$line\n", StandardCharsets.UTF_8)
            return AuditRecord(event.timestamp.toEpochMilli(), eventTypeName(event), line)
        }
    }

    /** Returns up to [limit] most recent audit records in chronological order. */
    public fun recent(limit: Int = DEFAULT_LIMIT): List<AuditRecord> {
        val clamped = limit.coerceIn(1, MAX_LIMIT)
        synchronized(lock) {
            if (!ledgerFile.exists()) return emptyList()
            val lines = ledgerFile.readLines(StandardCharsets.UTF_8)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            return lines.takeLast(clamped).map { line ->
                AuditRecord(
                    timestampEpochMs = extractLongField(line, "timestamp_epoch_ms") ?: 0L,
                    type = extractStringField(line, "type") ?: "unknown",
                    rawJson = line,
                )
            }
        }
    }

    /** Exports up to [limit] recent records as `{"events":[...]}` JSON. */
    public fun exportJson(limit: Int = DEFAULT_LIMIT): String {
        val records = recent(limit)
        return buildString {
            append("{\"events\":[")
            records.forEachIndexed { idx, rec ->
                if (idx > 0) append(',')
                append(rec.rawJson)
            }
            append("]}")
        }
    }

    /**
     * Erases all prior entries in [ledgerFile] and writes a single `ledger_erased` tombstone.
     * Returns the tombstone timestamp in epoch milliseconds.
     */
    public fun eraseWithTombstone(timestamp: Instant = Instant.now()): Long {
        synchronized(lock) {
            return eraseWithTombstoneLocked(timestamp)
        }
    }

    /** Subscribes to [engine]'s live event stream and persists every emitted [TvEvent]. */
    public fun attachTo(engine: TvPolicyEngine, scope: CoroutineScope): Job =
        scope.launch {
            engine.events.collect { event ->
                append(event)
            }
        }

    private fun eraseWithTombstoneLocked(timestamp: Instant): Long {
        ensureParentDir()
        val tombstone = serializeEvent(TvEvent.LedgerErased(timestamp))
        ledgerFile.writeText("$tombstone\n", StandardCharsets.UTF_8)
        return timestamp.toEpochMilli()
    }

    private fun ensureParentDir() {
        val parent = ledgerFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
    }

    public companion object {
        public const val DEFAULT_LIMIT: Int = 100
        public const val MAX_LIMIT: Int = 500

        /** Returns the canonical snake_case event type string for [event]. */
        public fun eventTypeName(event: TvEvent): String = when (event) {
            is TvEvent.SessionLocked -> "session_locked"
            is TvEvent.HouseholdSessionStarted -> "household_session_started"
            is TvEvent.GuestSessionStarted -> "guest_session_started"
            is TvEvent.GuestSessionEnded -> "guest_session_ended"
            is TvEvent.CurfewTriggered -> "curfew_triggered"
            is TvEvent.CurfewEnded -> "curfew_ended"
            is TvEvent.MaintenanceEntered -> "maintenance_entered"
            is TvEvent.AppLaunchRequested -> "app_launch_requested"
            is TvEvent.AppLaunchAllowed -> "app_launch_allowed"
            is TvEvent.CastOnlyPrompted -> "cast_only_prompted"
            is TvEvent.AppLaunchDenied -> "app_launch_denied"
            is TvEvent.ProfileSwitchAttempted -> "profile_switch_attempted"
            is TvEvent.ProfileSwitchBlocked -> "profile_switch_blocked"
            is TvEvent.ScreenTimeTicked -> "screen_time_ticked"
            is TvEvent.NetworkEgressBlocked -> "network_egress_blocked"
            is TvEvent.LedgerErased -> "ledger_erased"
            is TvEvent.AppPinUnlockGranted -> "app_pin_unlock_granted"
            is TvEvent.AppPinUnlockDenied -> "app_pin_unlock_denied"
            is TvEvent.ChoreToggled -> "chore_toggled"
            is TvEvent.ChoresGateBlocked -> "chores_gate_blocked"
            is TvEvent.GuestSmartHomeBlocked -> "guest_smart_home_blocked"
        }

        /** Serializes [event] into a single-line JSON object matching the `/v1/audit` schema. */
        public fun serializeEvent(event: TvEvent): String {
            val type = eventTypeName(event)
            val details = serializeDetails(event)
            return "{\"timestamp_epoch_ms\":${event.timestamp.toEpochMilli()},\"type\":${jsonString(type)},\"details\":$details}"
        }

        private fun serializeDetails(event: TvEvent): String = when (event) {
            is TvEvent.SessionLocked -> jsonObject("reason" to jsonString(event.reason))
            is TvEvent.HouseholdSessionStarted -> jsonObject("profile_id" to jsonString(event.profileId))
            is TvEvent.GuestSessionStarted -> buildList {
                add("session_id" to jsonString(event.sessionId))
                event.expiresAt?.let { add("expires_at_epoch_ms" to it.toEpochMilli().toString()) }
            }.let(::jsonObject)
            is TvEvent.GuestSessionEnded -> jsonObject(
                "session_id" to jsonString(event.sessionId),
                "reason" to jsonString(event.reason),
            )
            is TvEvent.CurfewTriggered -> jsonObject("reason" to jsonString(event.reason))
            is TvEvent.CurfewEnded -> "{}"
            is TvEvent.MaintenanceEntered -> "{}"
            is TvEvent.AppLaunchRequested -> jsonObject("package_name" to jsonString(event.packageName))
            is TvEvent.AppLaunchAllowed -> buildList {
                add("package_name" to jsonString(event.packageName))
                event.lockedProfileId?.let { add("locked_profile_id" to jsonString(it)) }
            }.let(::jsonObject)
            is TvEvent.CastOnlyPrompted -> jsonObject(
                "package_name" to jsonString(event.packageName),
                "protocols" to event.protocols.joinToString(",", "[", "]") { jsonString(it.name) },
                "require_pairing_pin" to event.requirePairingPin.toString(),
            )
            is TvEvent.AppLaunchDenied -> jsonObject(
                "package_name" to jsonString(event.packageName),
                "reason" to jsonString(event.reason),
            )
            is TvEvent.ProfileSwitchAttempted -> jsonObject(
                "package_name" to jsonString(event.packageName),
                "target_profile_id" to jsonString(event.targetProfileId),
            )
            is TvEvent.ProfileSwitchBlocked -> jsonObject(
                "package_name" to jsonString(event.packageName),
                "locked_profile_id" to jsonString(event.lockedProfileId),
                "attempted_profile_id" to jsonString(event.attemptedProfileId),
            )
            is TvEvent.ScreenTimeTicked -> jsonObject("minutes" to event.minutes.toString())
            is TvEvent.NetworkEgressBlocked -> jsonObject(
                "package_name" to jsonString(event.packageName),
                "host" to jsonString(event.host),
                "reason" to jsonString(event.reason),
            )
            is TvEvent.LedgerErased -> "{}"
            is TvEvent.AppPinUnlockGranted -> jsonObject(
                "package_name" to jsonString(event.packageName),
                "lock_source" to jsonString(event.lockSource),
            )
            is TvEvent.AppPinUnlockDenied -> jsonObject(
                "package_name" to jsonString(event.packageName),
                "lock_source" to jsonString(event.lockSource),
                "reason" to jsonString(event.reason),
            )
            is TvEvent.ChoreToggled -> jsonObject(
                "chore_id" to jsonString(event.choreId),
                "completed" to event.completed.toString(),
            )
            is TvEvent.ChoresGateBlocked -> jsonObject(
                "package_name" to jsonString(event.packageName),
                "assignee" to jsonString(event.assignee),
                "remaining_count" to event.remainingCount.toString(),
            )
            is TvEvent.GuestSmartHomeBlocked -> jsonObject(
                "action" to jsonString(event.action),
                "entity_id" to jsonString(event.entityId),
            )
        }

        private fun jsonObject(vararg entries: Pair<String, String>): String =
            jsonObject(entries.toList())

        private fun jsonObject(entries: List<Pair<String, String>>): String =
            entries.joinToString(",", "{", "}") { (k, v) -> "${jsonString(k)}:$v" }

        private fun jsonString(value: String): String = buildString(value.length + 2) {
            append('"')
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
                }
            }
            append('"')
        }

        private fun extractLongField(json: String, field: String): Long? {
            val regex = Regex("\"$field\"\\s*:\\s*(-?\\d+)")
            return regex.find(json)?.groupValues?.getOrNull(1)?.toLongOrNull()
        }

        private fun extractStringField(json: String, field: String): String? {
            val regex = Regex("\"$field\"\\s*:\\s*\"([^\"]+)\"")
            return regex.find(json)?.groupValues?.getOrNull(1)
        }
    }
}
