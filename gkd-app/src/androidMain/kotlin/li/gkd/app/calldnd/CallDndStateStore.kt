package li.gkd.app.calldnd

import java.io.File
import li.gkd.app.storage.appStorage
import li.gkd.app.storage.writeTextAtomically
import li.gkd.app.ui.settings.CallDndAutoOff
import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndMode
import org.json.JSONArray
import org.json.JSONObject

/** Per-slot snapshot taken before any phone state is changed. */
data class CallDndSlotSnapshot(
    val slot: Int,
    val subscriptionId: Int?,
    val originalMaskRaw: String,
    val originalMaskBinary: String?,
    val imsPackage: String?,
    /** Packages disabled by an older build; this build never adds any. */
    val disabledPackages: List<String> = emptyList(),
    val maskChanged: Boolean = false,
    val imsDisabled: Boolean = false,
)

/**
 * Persisted feature state. The file is written atomically before any
 * system change, so a killed process or an app update still finds the
 * snapshot and lands in pending-restore instead of pretending nothing
 * happened. It lives outside the settings backup on purpose: restoring
 * an old backup must never overwrite a pending snapshot.
 */
data class CallDndPersistedState(
    val state: CallDndFeatureState = CallDndFeatureState.Off,
    val mode: CallDndMode = CallDndMode.A,
    val activeMode: CallDndMode? = null,
    val autoOff: CallDndAutoOff = CallDndAutoOff.FiveMinutes,
    val autoOffAtMillis: Long? = null,
    val enabledAtMillis: Long? = null,
    val firstConfirmSeen: Boolean = false,
    val slots: List<CallDndSlotSnapshot> = emptyList(),
    val failures: List<String> = emptyList(),
    val log: String = "",
)

object CallDndStateStore {
    private const val FILE_NAME = "call_dnd_state.json"
    private const val VERSION = 1

    private val file: File
        get() = appStorage().store.resolve(FILE_NAME)

    @Synchronized
    fun load(): CallDndPersistedState {
        val text = runCatching { file.takeIf { it.exists() }?.readText() }.getOrNull()
            ?: return CallDndPersistedState()
        return runCatching { decode(JSONObject(text)) }
            .getOrElse {
                // Corrupt state must not silently drop a possible restriction.
                CallDndPersistedState(
                    state = CallDndFeatureState.PendingRestore,
                    failures = listOf("state file unreadable"),
                    log = "state file unreadable, kept as pending restore",
                )
            }
    }

    @Synchronized
    fun save(state: CallDndPersistedState) {
        file.writeTextAtomically(encode(state).toString())
    }

    private fun encode(state: CallDndPersistedState): JSONObject =
        JSONObject()
            .put("version", VERSION)
            .put("state", state.state.name)
            .put("mode", state.mode.name)
            .put("activeMode", state.activeMode?.name ?: JSONObject.NULL)
            .put("autoOff", state.autoOff.name)
            .put("autoOffAtMillis", state.autoOffAtMillis ?: JSONObject.NULL)
            .put("enabledAtMillis", state.enabledAtMillis ?: JSONObject.NULL)
            .put("firstConfirmSeen", state.firstConfirmSeen)
            .put(
                "slots",
                JSONArray().apply {
                    state.slots.forEach { slot ->
                        put(
                            JSONObject()
                                .put("slot", slot.slot)
                                .put("subscriptionId", slot.subscriptionId ?: JSONObject.NULL)
                                .put("originalMaskRaw", slot.originalMaskRaw)
                                .put(
                                    "originalMaskBinary",
                                    slot.originalMaskBinary ?: JSONObject.NULL,
                                )
                                .put("imsPackage", slot.imsPackage ?: JSONObject.NULL)
                                .put(
                                    "disabledPackages",
                                    JSONArray(slot.disabledPackages),
                                )
                                .put("maskChanged", slot.maskChanged)
                                .put("imsDisabled", slot.imsDisabled),
                        )
                    }
                },
            )
            .put("failures", JSONArray(state.failures))
            .put("log", state.log)

    private fun decode(json: JSONObject): CallDndPersistedState {
        fun <T : Enum<T>> enumOr(name: String, values: Array<T>, fallback: T): T =
            values.firstOrNull { it.name == json.optString(name) } ?: fallback

        fun longOrNull(name: String): Long? =
            if (json.isNull(name)) null else json.optLong(name).takeIf { it > 0 }

        val slotsJson = json.optJSONArray("slots") ?: JSONArray()
        val slots =
            (0 until slotsJson.length()).map { index ->
                val item = slotsJson.getJSONObject(index)
                val disabled = item.optJSONArray("disabledPackages") ?: JSONArray()
                CallDndSlotSnapshot(
                    slot = item.optInt("slot"),
                    subscriptionId =
                        if (item.isNull("subscriptionId")) null
                        else item.optInt("subscriptionId"),
                    originalMaskRaw = item.optString("originalMaskRaw"),
                    originalMaskBinary =
                        item.optString("originalMaskBinary").takeIf { it.isNotEmpty() },
                    imsPackage = item.optString("imsPackage").takeIf { it.isNotEmpty() },
                    disabledPackages =
                        (0 until disabled.length()).map { disabled.optString(it) }
                            .filter { it.isNotEmpty() },
                    maskChanged = item.optBoolean("maskChanged"),
                    imsDisabled = item.optBoolean("imsDisabled"),
                )
            }
        val failuresJson = json.optJSONArray("failures") ?: JSONArray()
        return CallDndPersistedState(
            state =
                enumOr(
                    "state",
                    CallDndFeatureState.entries.toTypedArray(),
                    CallDndFeatureState.PendingRestore,
                ),
            mode = enumOr("mode", CallDndMode.entries.toTypedArray(), CallDndMode.A),
            activeMode =
                CallDndMode.entries.firstOrNull { it.name == json.optString("activeMode") },
            autoOff =
                enumOr(
                    "autoOff",
                    CallDndAutoOff.entries.toTypedArray(),
                    CallDndAutoOff.FiveMinutes,
                ),
            autoOffAtMillis = longOrNull("autoOffAtMillis"),
            enabledAtMillis = longOrNull("enabledAtMillis"),
            firstConfirmSeen = json.optBoolean("firstConfirmSeen"),
            slots = slots,
            failures =
                (0 until failuresJson.length()).map { failuresJson.optString(it) }
                    .filter { it.isNotEmpty() },
            log = json.optString("log"),
        )
    }
}
