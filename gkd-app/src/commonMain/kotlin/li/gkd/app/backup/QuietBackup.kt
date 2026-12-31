package li.gkd.app.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Carrier-quiet section of the backup archive (quiet.json): the
 * switch state only. Original-permission records are never backed
 * up or imported: a record describes one phone's own pre-silence
 * state, so importing another phone's record could make restore
 * grant permissions this phone never had. Old backups that still
 * carry a "records" object import normally; it is ignored. On the
 * first silence after a restore, the engine reads this phone's
 * real granted permissions and records those.
 */
object QuietBackup {
    private const val VERSION = 1

    data class State(val enabled: Boolean)

    /** [corrected] is true when the section had no version and
     *  had to be read as the current format, or carried unknown
     *  keys that were skipped; either way the restore is partial,
     *  not a plain success. Legacy "records" does not count. */
    data class Decoded(val state: State, val corrected: Boolean)

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(state: State): String = buildJsonObject {
        put("version", VERSION)
        put("enabled", state.enabled)
    }.toString()

    /** Null when the section is not a readable quiet backup at
     *  all (not an object, newer version, or no boolean switch);
     *  the caller reports that as a failed section. Any legacy
     *  "records" content is ignored, whatever its shape. */
    fun decode(text: String): Decoded? {
        val root = runCatching {
            json.parseToJsonElement(text).jsonObject
        }.getOrNull() ?: return null
        val version = (root["version"] as? JsonPrimitive)?.intOrNull
        if (version != null && (version > VERSION || version < 1)) return null
        val enabled = (root["enabled"] as? JsonPrimitive)?.booleanOrNull
            ?: return null
        val hasUnknownKeys =
            root.keys.any { it !in setOf("version", "enabled", "records") }
        return Decoded(
            State(enabled),
            corrected = version == null || hasUnknownKeys,
        )
    }
}
