package li.gkd.app.calldnd

import java.io.File
import li.gkd.app.storage.appStorage
import li.gkd.app.storage.writeTextAtomically
import li.gkd.app.ui.settings.CallDndAutoOff
import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndSimSelection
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
    /**
     * IMS registration read back before this restriction disabled
     * it: true = was registered, false = already not registered
     * (no VoLTE, no coverage, IMS already off), null = unreadable
     * or a snapshot recorded before this field existed. Restore
     * judgement follows it: a card that never registered must not
     * be held in pending-restore for failing to register.
     */
    val originalImsRegistered: Boolean? = null,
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
    /**
     * A beta build changed the allowed network types, so restore must
     * write the snapshot original back. New turn-ons never set this.
     */
    val maskRestoreRequired: Boolean = false,
    val simSelection: CallDndSimSelection = CallDndSimSelection.Both,
    /** Slots selected for the current restriction; restore uses these. */
    val activeSlots: List<Int> = emptyList(),
    val autoOff: CallDndAutoOff = CallDndAutoOff.OneHour,
    val autoOffAtMillis: Long? = null,
    val enabledAtMillis: Long? = null,
    val firstConfirmSeen: Boolean = false,
    val slots: List<CallDndSlotSnapshot> = emptyList(),
    val failures: List<String> = emptyList(),
    val log: String = "",
    /** Explicit next-turn-on slots; null derives from simSelection. */
    val selectedSlots: List<Int>? = null,
    /** IMS read-back: true off, false still registered, null unknown. */
    val imsVerifiedOff: Boolean? = null,
)

object CallDndStateStore {
    private const val FILE_NAME = "call_dnd_state.json"
    private const val VERSION = 2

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
            .put("maskRestoreRequired", state.maskRestoreRequired)
            .put("simSelection", state.simSelection.name)
            .put("activeSlots", JSONArray(state.activeSlots))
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
                                .put("imsDisabled", slot.imsDisabled)
                                .put(
                                    "originalImsRegistered",
                                    slot.originalImsRegistered ?: JSONObject.NULL,
                                ),
                        )
                    }
                },
            )
            .put("failures", JSONArray(state.failures))
            .put("log", state.log)
            .put(
                "selectedSlots",
                state.selectedSlots?.let { JSONArray(it) }
                    ?: JSONObject.NULL,
            )
            .put("imsVerifiedOff", state.imsVerifiedOff ?: JSONObject.NULL)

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
                    originalImsRegistered =
                        if (item.isNull("originalImsRegistered")) {
                            null
                        } else {
                            item.optBoolean("originalImsRegistered")
                        },
                )
            }
        fun intList(name: String): List<Int> {
            val array = json.optJSONArray(name) ?: return emptyList()
            return (0 until array.length())
                .map { array.optInt(it, -1) }
                .filter { it in 0..15 }
                .distinct()
                .sorted()
        }

        val failuresJson = json.optJSONArray("failures") ?: JSONArray()
        return CallDndPersistedState(
            state =
                enumOr(
                    "state",
                    CallDndFeatureState.entries.toTypedArray(),
                    CallDndFeatureState.PendingRestore,
                ),
            // Beta files recorded the tier instead: an active B tier (or
            // a slot already marked maskChanged) means restore must
            // write the original network types back from the snapshot.
            maskRestoreRequired =
                json.optBoolean("maskRestoreRequired") ||
                    json.optString("activeMode") == "B" ||
                    slots.any { it.maskChanged },
            simSelection =
                enumOr(
                    "simSelection",
                    CallDndSimSelection.entries.toTypedArray(),
                    CallDndSimSelection.Both,
                ),
            // Beta2 files have no activeSlots; their snapshots are the record.
            activeSlots = intList("activeSlots").ifEmpty { slots.map { it.slot } },
            // The beta-only five-minute choice migrates to one hour.
            autoOff =
                if (json.optString("autoOff") == "FiveMinutes") {
                    CallDndAutoOff.OneHour
                } else {
                    enumOr(
                        "autoOff",
                        CallDndAutoOff.entries.toTypedArray(),
                        CallDndAutoOff.OneHour,
                    )
                },
            autoOffAtMillis = longOrNull("autoOffAtMillis"),
            enabledAtMillis = longOrNull("enabledAtMillis"),
            firstConfirmSeen = json.optBoolean("firstConfirmSeen"),
            slots = slots,
            failures =
                (0 until failuresJson.length()).map { failuresJson.optString(it) }
                    .filter { it.isNotEmpty() },
            log = json.optString("log"),
            selectedSlots =
                if (json.isNull("selectedSlots")) {
                    null
                } else {
                    intList("selectedSlots")
                },
            imsVerifiedOff =
                if (json.isNull("imsVerifiedOff")) {
                    null
                } else {
                    json.optBoolean("imsVerifiedOff")
                },
        )
    }
}
