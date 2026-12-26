package li.gkd.app.backup

import com.dustan.skipread.quiet.QuietPermissions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Carrier-quiet section of the backup archive (quiet.json): the
 * switch state plus the original-permission records taken before
 * the first silence. System permissions themselves are never in a
 * backup; only this recorded state is.
 *
 * Restore principle: a record already on the target device always
 * wins (putIfAbsent). The record describes that device's own
 * pre-silence state, so an imported record must never overwrite
 * it. On a new device with no record, the imported record is
 * taken as-is, so turning the feature off later restores the
 * permissions that were originally granted.
 */
object QuietBackup {
    private const val VERSION = 1

    /** The only packages a quiet backup may ever name. Mirrors
     *  carrier_quiet_targets.json; anything else is dropped. */
    val KNOWN_PACKAGES: Set<String> = setOf(
        "com.vivo.devicereg",
        "com.mobiletools.systemhelper",
        "com.oppo.ctautoregist",
        "com.coloros.regservice",
        "com.meizu.regservice",
        "com.xiaomi.security.onetrack",
        "com.miui.analytics",
    )

    data class State(
        val enabled: Boolean,
        /** package -> permissions granted before the first silence. */
        val records: Map<String, Set<String>> = emptyMap(),
    )

    /** [corrected] is true when unknown packages, unknown
     *  permissions or wrongly typed values had to be dropped. */
    data class Decoded(val state: State, val corrected: Boolean)

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(state: State): String {
        val clean = sanitize(state)
        return buildJsonObject {
            put("version", VERSION)
            put("enabled", clean.enabled)
            putJsonObject("records") {
                for ((pkg, permissions) in clean.records.toSortedMap()) {
                    putJsonArray(pkg) {
                        permissions.sorted().forEach { add(JsonPrimitive(it)) }
                    }
                }
            }
        }.toString()
    }

    /** Null when the section is not a readable quiet backup at
     *  all (not an object, newer version, or no boolean switch);
     *  the caller reports that as a failed section. */
    fun decode(text: String): Decoded? {
        val root = runCatching {
            json.parseToJsonElement(text).jsonObject
        }.getOrNull() ?: return null
        val version = (root["version"] as? JsonPrimitive)?.intOrNull
        if (version != null && version > VERSION) return null
        val enabled = (root["enabled"] as? JsonPrimitive)?.booleanOrNull
            ?: return null
        var corrected = version == null
        val records = mutableMapOf<String, Set<String>>()
        val rawRecords = root["records"]
        if (rawRecords != null && rawRecords !is JsonObject) {
            corrected = true
        }
        if (rawRecords is JsonObject) {
            for ((pkg, value) in rawRecords) {
                if (pkg !in KNOWN_PACKAGES) {
                    corrected = true
                    continue
                }
                if (value !is JsonArray) {
                    corrected = true
                    continue
                }
                val permissions = mutableSetOf<String>()
                for (item in value) {
                    val permission =
                        (item as? JsonPrimitive)?.contentOrNull
                    if (permission != null &&
                        permission in QuietPermissions.TARGET
                    ) {
                        permissions.add(permission)
                    } else {
                        corrected = true
                    }
                }
                records[pkg] = permissions
            }
        }
        return Decoded(State(enabled, records), corrected)
    }

    /**
     * Merges imported records into the device's existing ones.
     * Existing records always win and are returned unchanged;
     * imported records only fill packages with no record yet.
     */
    fun mergeRecords(
        existing: Map<String, Set<String>>,
        incoming: Map<String, Set<String>>,
    ): Map<String, Set<String>> {
        val merged = sanitize(State(false, existing)).records
            .toMutableMap()
        for ((pkg, permissions) in sanitize(State(false, incoming)).records) {
            if (pkg !in merged) {
                merged[pkg] = permissions
            }
        }
        return merged
    }

    private fun sanitize(state: State): State = State(
        enabled = state.enabled,
        records = state.records
            .filterKeys { it in KNOWN_PACKAGES }
            .mapValues { (_, permissions) ->
                permissions intersect QuietPermissions.TARGET.toSet()
            },
    )
}
