package li.gkd.app.backup

import com.dustan.skipread.quiet.QuietCustomEntry
import com.dustan.skipread.quiet.QuietCustomStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Carrier-quiet section of the backup archive (quiet.json): the
 * preset switch plus the user-added （自选） component list with
 * each component's own switch. Original-permission and
 * original-networking records are never backed up or imported: a
 * record describes one phone's own pre-silence state, so importing
 * another phone's record could make restore grant permissions
 * this phone never had. Old backups that still carry a "records"
 * object import normally; it is ignored. On the first silence
 * after a restore, the engine reads this phone's real granted
 * permissions and networking state and records those.
 *
 * The format stays version 1 with an optional "custom" array, so
 * an older build importing a newer backup still restores the
 * preset switch and reports the section partial (unknown key)
 * instead of failing it whole. A backup without "custom" (made
 * before user-added components existed) decodes with
 * [State.custom] null: the current list on this phone is kept,
 * not wiped by a backup that never knew about it.
 */
object QuietBackup {
    private const val VERSION = 1

    data class State(
        val enabled: Boolean,
        /** User-added components with their switches; null when
         *  the backup predates them (keep this phone's list). */
        val custom: List<QuietCustomEntry>? = null,
    )

    /** [corrected] is true when the section had no version and
     *  had to be read as the current format, carried unknown
     *  keys that were skipped, or carried custom entries that
     *  had to be dropped; either way the restore is partial,
     *  not a plain success. Legacy "records" does not count. */
    data class Decoded(val state: State, val corrected: Boolean)

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(state: State): String = buildJsonObject {
        put("version", VERSION)
        put("enabled", state.enabled)
        // Only written when known: a state without a custom list
        // encodes exactly like a pre-custom backup, so importing
        // it keeps this phone's list instead of wiping it.
        if (state.custom != null) put(
            "custom",
            buildJsonArray {
                for (entry in state.custom) {
                    add(
                        buildJsonObject {
                            put("package", entry.packageName)
                            put("label", entry.label)
                            put("enabled", entry.enabled)
                            put(
                                "firstConfirmSeen",
                                entry.firstConfirmSeen,
                            )
                        },
                    )
                }
            },
        )
    }.toString()

    /** Null when the section is not a readable quiet backup at
     *  all (not an object, newer version, or no boolean switch);
     *  the caller reports that as a failed section. Any legacy
     *  "records" content is ignored, whatever its shape. Custom
     *  entries are sanitized exactly like stored ones: bad
     *  format, own/Shizuku package, preset duplicate, duplicate
     *  and over-limit entries are dropped and mark the section
     *  corrected. */
    fun decode(text: String): Decoded? {
        val root = runCatching {
            json.parseToJsonElement(text).jsonObject
        }.getOrNull() ?: return null
        val version = (root["version"] as? JsonPrimitive)?.intOrNull
        if (version != null && (version > VERSION || version < 1)) return null
        val enabled = (root["enabled"] as? JsonPrimitive)?.booleanOrNull
            ?: return null
        val hasUnknownKeys =
            root.keys.any {
                it !in setOf("version", "enabled", "records", "custom")
            }
        var customCorrected = false
        val custom: List<QuietCustomEntry>? = when (
            val raw = root["custom"]
        ) {
            null -> null
            is JsonArray -> {
                val parsed = raw.mapNotNull { element ->
                    val obj = element as? JsonObject ?: run {
                        customCorrected = true
                        return@mapNotNull null
                    }
                    val pkg = (obj["package"] as? JsonPrimitive)
                        ?.contentOrNull ?: run {
                        customCorrected = true
                        return@mapNotNull null
                    }
                    QuietCustomEntry(
                        packageName = pkg,
                        label = (obj["label"] as? JsonPrimitive)
                            ?.contentOrNull.orEmpty(),
                        enabled = (obj["enabled"] as? JsonPrimitive)
                            ?.booleanOrNull ?: false,
                        firstConfirmSeen =
                            (obj["firstConfirmSeen"] as? JsonPrimitive)
                                ?.booleanOrNull ?: false,
                    )
                }
                val sanitized = QuietCustomStore.sanitize(parsed)
                if (sanitized.size != parsed.size) {
                    customCorrected = true
                }
                sanitized
            }
            else -> {
                customCorrected = true
                null
            }
        }
        return Decoded(
            State(enabled, custom),
            corrected = version == null || hasUnknownKeys ||
                customCorrected,
        )
    }
}
