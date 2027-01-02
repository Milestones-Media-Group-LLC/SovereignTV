package org.sovereigntv.policy

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Atomic, file-backed JSON store for [PolicyConfig] (`guestAppPolicies`, `lockedPackages`,
 * `choreGatedPackages`, `appGroups`, `choreGateProfiles`) so Companion policy & lock changes
 * survive TV restarts and reboots.
 */
public class PolicyConfigStore(
    private val storeFile: File,
) {
    private val lock = Any()

    /** Loads persisted policy fields merged onto [defaults], or returns [defaults] if absent. */
    public fun loadOrDefault(defaults: PolicyConfig): PolicyConfig = synchronized(lock) {
        if (!storeFile.exists()) return defaults
        val raw = storeFile.readText(StandardCharsets.UTF_8).trim()
        if (raw.isEmpty()) return defaults
        parseInto(raw, defaults)
    }

    /** Atomically writes [config] to a `.tmp` sibling and renames it onto [storeFile]. */
    public fun save(config: PolicyConfig): Unit = synchronized(lock) {
        val parent = storeFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmpFile = File(parent ?: File("."), "${storeFile.name}.tmp")
        tmpFile.writeText(serialize(config), StandardCharsets.UTF_8)
        try {
            Files.move(
                tmpFile.toPath(),
                storeFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmpFile.toPath(), storeFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun serialize(cfg: PolicyConfig): String {
        val guestJson = cfg.guestAppPolicies.entries.sortedBy { it.key }.joinToString(",", "[", "]") { (pkg, p) ->
            serializeGuestEntry(pkg, p)
        }
        val lockedJson = cfg.lockedPackages.sorted().joinToString(",", "[", "]") { jsonStr(it) }
        val chorePkgsJson = cfg.choreGatedPackages.sorted().joinToString(",", "[", "]") { jsonStr(it) }
        val groupsJson = cfg.appGroups.joinToString(",", "[", "]") { g ->
            val pkgs = g.packages.sorted().joinToString(",", "[", "]") { jsonStr(it) }
            val assignee = g.choreAssignee?.let(::jsonStr) ?: "null"
            "{\"id\":${jsonStr(g.id)},\"name\":${jsonStr(g.name)},\"packages\":$pkgs," +
                "\"require_pin\":${g.requirePin},\"require_chores_complete\":${g.requireChoresComplete},\"chore_assignee\":$assignee}"
        }
        val profilesJson = cfg.choreGateProfiles.joinToString(",", "[", "]") { r ->
            "{\"profile_id\":${jsonStr(r.profileId)},\"assignee\":${jsonStr(r.assignee)},\"require_chores_complete\":${r.requireChoresComplete}}"
        }
        return "{\"guest_app_policies\":$guestJson,\"locked_packages\":$lockedJson," +
            "\"chore_gated_packages\":$chorePkgsJson,\"app_groups\":$groupsJson,\"chore_gate_profiles\":$profilesJson}"
    }

    private fun serializeGuestEntry(pkg: String, policy: GuestAppPolicy): String = when (policy) {
        is GuestAppPolicy.LockedProfile ->
            "{\"package_name\":${jsonStr(pkg)},\"mode\":\"locked_profile\",\"profile_id\":${jsonStr(policy.profileId)}," +
                "\"profile_label\":${jsonStr(policy.profileLabel)},\"require_pin_to_switch\":${policy.requirePinToSwitch}}"
        is GuestAppPolicy.CastOnly -> {
            val protos = policy.protocols.map { it.name }.sorted().joinToString(",", "[", "]") { jsonStr(it) }
            "{\"package_name\":${jsonStr(pkg)},\"mode\":\"cast_only\",\"protocols\":$protos,\"require_pairing_pin\":${policy.requirePairingPin}}"
        }
        GuestAppPolicy.StatelessLocal -> "{\"package_name\":${jsonStr(pkg)},\"mode\":\"stateless_local\"}"
        GuestAppPolicy.Blocked -> "{\"package_name\":${jsonStr(pkg)},\"mode\":\"blocked\"}"
    }

    private fun parseInto(raw: String, defaults: PolicyConfig): PolicyConfig {
        val guestPolicies = parseGuestPolicies(extractArrayBlock(raw, "guest_app_policies"))
        val locked = parseStringList(extractArrayBlock(raw, "locked_packages")).toSet()
        val chorePkgs = parseStringList(extractArrayBlock(raw, "chore_gated_packages")).toSet()
        val groups = parseAppGroups(extractArrayBlock(raw, "app_groups"))
        val profiles = parseChoreProfiles(extractArrayBlock(raw, "chore_gate_profiles"))
        return defaults.copy(
            guestAppPolicies = guestPolicies,
            lockedPackages = locked,
            choreGatedPackages = chorePkgs,
            appGroups = groups,
            choreGateProfiles = profiles,
        )
    }

    private fun parseGuestPolicies(inner: String): Map<String, GuestAppPolicy> {
        val map = LinkedHashMap<String, GuestAppPolicy>()
        for (obj in splitObjects(inner)) {
            val pkg = extractString(obj, "package_name") ?: continue
            val mode = extractString(obj, "mode") ?: continue
            val policy: GuestAppPolicy = when (mode) {
                "locked_profile" -> GuestAppPolicy.LockedProfile(
                    profileId = extractString(obj, "profile_id") ?: "guest-profile",
                    profileLabel = extractString(obj, "profile_label") ?: "Guest",
                    requirePinToSwitch = extractBool(obj, "require_pin_to_switch") ?: true,
                )
                "cast_only" -> {
                    val protos = parseStringList(extractArrayBlock(obj, "protocols"))
                        .mapNotNull { runCatching { CastProtocol.valueOf(it) }.getOrNull() }
                        .toSet()
                        .ifEmpty { setOf(CastProtocol.GOOGLE_CAST, CastProtocol.DIAL) }
                    GuestAppPolicy.CastOnly(protos, extractBool(obj, "require_pairing_pin") ?: true)
                }
                "stateless_local" -> GuestAppPolicy.StatelessLocal
                else -> GuestAppPolicy.Blocked
            }
            map[pkg] = policy
        }
        return map
    }

    private fun parseAppGroups(inner: String): List<AppGroup> =
        splitObjects(inner).mapNotNull { obj ->
            val id = extractString(obj, "id") ?: return@mapNotNull null
            val name = extractString(obj, "name") ?: id
            AppGroup(
                id = id,
                name = name,
                packages = parseStringList(extractArrayBlock(obj, "packages")).toSet(),
                requirePin = extractBool(obj, "require_pin") ?: true,
                requireChoresComplete = extractBool(obj, "require_chores_complete") ?: false,
                choreAssignee = extractString(obj, "chore_assignee"),
            )
        }

    private fun parseChoreProfiles(inner: String): List<ChoreGateProfileRule> =
        splitObjects(inner).mapNotNull { obj ->
            val pid = extractString(obj, "profile_id") ?: return@mapNotNull null
            val assignee = extractString(obj, "assignee") ?: pid
            ChoreGateProfileRule(pid, assignee, extractBool(obj, "require_chores_complete") ?: true)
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

    private fun splitObjects(inner: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        var start = -1
        for (i in inner.indices) {
            if (inner[i] == '{') {
                if (depth == 0) start = i
                depth++
            } else if (inner[i] == '}') {
                depth--
                if (depth == 0 && start >= 0) {
                    out.add(inner.substring(start, i + 1))
                    start = -1
                }
            }
        }
        return out
    }

    private fun parseStringList(inner: String): List<String> =
        Regex("\"((?:\\\\.|[^\"\\\\])*)\"").findAll(inner).map { unescape(it.groupValues[1]) }.toList()

    private fun extractString(obj: String, key: String): String? =
        Regex("\"$key\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(obj)?.groupValues?.getOrNull(1)?.let(::unescape)

    private fun extractBool(obj: String, key: String): Boolean? =
        Regex("\"$key\"\\s*:\\s*(true|false)").find(obj)?.groupValues?.getOrNull(1)?.toBooleanStrictOrNull()

    private fun unescape(raw: String): String =
        raw.replace("\\\"", "\"").replace("\\\\", "\\")

    private fun jsonStr(value: String): String =
        "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""
}
