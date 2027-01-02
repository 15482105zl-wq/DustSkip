package li.gkd.app.calldnd

import java.io.File
import li.gkd.app.storage.appStorage
import li.gkd.app.storage.writeTextAtomically
import li.gkd.app.ui.settings.CallDndAutoOff
import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndImsRestoreOutcome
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
    /**
     * Whether restore must touch this card at all. Turn-on
     * records every selected card before touching any, so
     * a card the enable loop never reached (an earlier
     * card failed) must not be restored — no ims-enable,
     * no set-mask on a card nothing changed. Null in
     * records written before this field: derived from the
     * per-card attempt marks instead.
     */
    val restoreRequired: Boolean? = null,
    /**
     * The network mask was locked but its original value
     * is unknown (recorded before originals were kept, or
     * already locked when re-verified): restore cannot
     * write an original back and must report unverified,
     * never 已还原.
     */
    val maskOriginalUnknown: Boolean = false,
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
    /**
     * Outcome of the last restore attempt (confirmed / still
     * not registered / read-back unreadable / command failed),
     * so a pending restore can say which one it is instead of
     * one generic failure. Files written before this field
     * decode as NotAttempted.
     */
    val restoreOutcome: CallDndImsRestoreOutcome =
        CallDndImsRestoreOutcome.NotAttempted,
    /**
     * Consecutive failed automatic restore attempts. Persisted
     * so process death cannot reset the retry budget and
     * restart the automatic-restore loop.
     */
    val autoRestoreAttempts: Int = 0,
    /** Earliest time the next automatic restore retry may run. */
    val nextAutoRestoreAtMillis: Long? = null,
    /**
     * A restart re-verification is still owed: the restart
     * cleared the verified claim but Shizuku was not ready to
     * read anything back, so the next refresh that finds
     * Shizuku ready must run it instead of leaving the
     * restriction unverified forever.
     */
    val restartReverifyPending: Boolean = false,
)

/** How the persisted state file presented at load time. */
enum class CallDndStateFileStatus {
    /** No file: genuinely nothing recorded, feature is Off. */
    Missing,

    /** File exists but could not be read (IO failure). */
    Unreadable,

    /** File was read but does not decode (corrupt/truncated). */
    Corrupt,

    /** File decoded normally. */
    Loaded,
}

/**
 * Fallback for a non-[CallDndStateFileStatus.Loaded] file:
 * only a genuinely missing file means Off. An unreadable or
 * corrupt file may hold a live restriction snapshot, so it
 * lands in PendingRestore instead of pretending nothing
 * happened — the old code collapsed IO failure into "missing"
 * and returned Off, after which the next save overwrote the
 * only record of a possible restriction.
 */
fun callDndStateLoadFallback(
    status: CallDndStateFileStatus,
): CallDndPersistedState = when (status) {
    CallDndStateFileStatus.Missing -> CallDndPersistedState()
    CallDndStateFileStatus.Unreadable,
    CallDndStateFileStatus.Corrupt,
    CallDndStateFileStatus.Loaded,
    -> CallDndPersistedState(
        state = CallDndFeatureState.PendingRestore,
        failures = listOf("state file unreadable"),
        log = "state file unreadable, kept as pending restore",
    )
}

/**
 * Whether [save] may write while an unreadable/corrupt file is
 * being preserved. Automatic PendingRestore updates (log
 * appends, failure marks) must never overwrite the preserved
 * file — it is the only record of what may still be restricted
 * on the phone. Only a resolved state (restore succeeded or
 * the user force-cleared, both landing in Off) may replace it;
 * a fresh turn-on cannot start from PendingRestore, so On
 * never needs to overwrite a preserved file either.
 */
fun callDndSaveAllowed(
    preserveUnreadableFile: Boolean,
    state: CallDndFeatureState,
): Boolean = !preserveUnreadableFile ||
    state == CallDndFeatureState.Off

object CallDndStateStore {
    private const val FILE_NAME = "call_dnd_state.json"
    private const val VERSION = 2

    private val file: File
        get() = appStorage().store.resolve(FILE_NAME)

    /**
     * True after loading an existing-but-unreadable/corrupt
     * file: [save] then refuses to overwrite it until the
     * pending restore is resolved to Off (see
     * [callDndSaveAllowed]).
     */
    @Volatile
    private var preserveUnreadableFile: Boolean = false

    @Synchronized
    fun load(): CallDndPersistedState {
        val exists = try {
            file.exists()
        } catch (e: Exception) {
            // Even the existence check failing is an IO
            // failure, not proof the file is missing.
            preserveUnreadableFile = true
            return callDndStateLoadFallback(
                CallDndStateFileStatus.Unreadable,
            )
        }
        if (!exists) {
            preserveUnreadableFile = false
            return callDndStateLoadFallback(
                CallDndStateFileStatus.Missing,
            )
        }
        val text = try {
            file.readText()
        } catch (e: Exception) {
            preserveUnreadableFile = true
            return callDndStateLoadFallback(
                CallDndStateFileStatus.Unreadable,
            )
        }
        return try {
            val decoded = decode(JSONObject(text))
            preserveUnreadableFile = false
            decoded
        } catch (e: Exception) {
            // Corrupt state must not silently drop a possible
            // restriction, and must not be overwritten by the
            // sparse pending-restore record derived from it.
            preserveUnreadableFile = true
            callDndStateLoadFallback(CallDndStateFileStatus.Corrupt)
        }
    }

    @Synchronized
    fun save(state: CallDndPersistedState) {
        if (!callDndSaveAllowed(preserveUnreadableFile, state.state)) {
            return
        }
        file.writeTextAtomically(encode(state).toString())
        // A resolved Off record has replaced the preserved
        // file; normal saving resumes from here.
        preserveUnreadableFile = false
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
                                )
                                .put(
                                    "restoreRequired",
                                    slot.restoreRequired ?: JSONObject.NULL,
                                )
                                .put(
                                    "maskOriginalUnknown",
                                    slot.maskOriginalUnknown,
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
            .put("restoreOutcome", state.restoreOutcome.name)
            .put("autoRestoreAttempts", state.autoRestoreAttempts)
            .put(
                "nextAutoRestoreAtMillis",
                state.nextAutoRestoreAtMillis ?: JSONObject.NULL,
            )
            .put("restartReverifyPending", state.restartReverifyPending)

    /**
     * Nullable string field: JSONObject.NULL must decode as
     * null, never as the literal text "null" optString
     * produces for it — a mask original that was unknown
     * would otherwise come back after a restart as a fake
     * original named "null". Files already written with
     * that literal (an older build re-saved the corrupted
     * value as a real string) decode as null too: a valid
     * mask binary is digits and a package name is never
     * the word null.
     */
    private fun stringOrNull(item: JSONObject, name: String): String? =
        if (item.isNull(name)) {
            null
        } else {
            item.optString(name).takeIf {
                it.isNotEmpty() && it != "null"
            }
        }

    private fun stringOrEmpty(item: JSONObject, name: String): String =
        stringOrNull(item, name) ?: ""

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
                    originalMaskRaw = stringOrEmpty(item, "originalMaskRaw"),
                    originalMaskBinary =
                        stringOrNull(item, "originalMaskBinary"),
                    imsPackage = stringOrNull(item, "imsPackage"),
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
                    restoreRequired =
                        if (item.isNull("restoreRequired")) {
                            null
                        } else {
                            item.optBoolean("restoreRequired")
                        },
                    maskOriginalUnknown =
                        item.optBoolean("maskOriginalUnknown"),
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
            restoreOutcome =
                enumOr(
                    "restoreOutcome",
                    CallDndImsRestoreOutcome.entries.toTypedArray(),
                    CallDndImsRestoreOutcome.NotAttempted,
                ),
            autoRestoreAttempts =
                json.optInt("autoRestoreAttempts").coerceAtLeast(0),
            nextAutoRestoreAtMillis =
                longOrNull("nextAutoRestoreAtMillis"),
            restartReverifyPending =
                json.optBoolean("restartReverifyPending"),
        )
    }
}
