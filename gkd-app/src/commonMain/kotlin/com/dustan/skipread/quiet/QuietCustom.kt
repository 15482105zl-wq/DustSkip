package com.dustan.skipread.quiet

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * User-added （自选） quiet components. They live apart from the
 * known preset components in every way: their own stored list,
 * their own per-component switch, and their own
 * original-permission / original-networking records, so the preset
 * master switch never touches them and they never touch it.
 *
 * Adding is deliberately strict. The package must be installed,
 * must not be DustSkip itself (or share its UID — silencing
 * ourselves would cut off the very path that restores), must not
 * be Shizuku (the restore path runs through it), must not already
 * be a preset component or already added, and must not run under
 * a system identity (system-range UID or a shared android.uid.*
 * identity): those are the key system components that are never
 * let in. An ordinary system app with a normal UID may be added;
 * the confirm dialog labels it 系统应用 so the user sees what it is.
 */
object QuietCustom {
    /** At most this many user-added components. */
    const val MAX_ENTRIES = 20

    /** Shizuku itself: every restore runs through it, so it can
     *  never be silenced. */
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    /** DustSkip's own release package; the debug build appends a
     *  suffix, so the whole family is refused. */
    const val OWN_PACKAGE = "com.dustan.skipread"

    fun isOwnPackage(packageName: String): Boolean =
        packageName == OWN_PACKAGE ||
            packageName.startsWith("$OWN_PACKAGE.")

    /** Packages no quiet command may ever target, whoever asks. */
    fun isNeverPackage(packageName: String): Boolean =
        isOwnPackage(packageName) || packageName == SHIZUKU_PACKAGE
}

/** One user-added component as stored. [label] is the name seen at
 *  add time (refreshed while installed) so an uninstalled row
 *  still shows what it was. */
data class QuietCustomEntry(
    val packageName: String,
    val label: String,
    /** The component's own switch. Added entries start off. */
    val enabled: Boolean = false,
    /** The user asked to turn it off (or delete it) but the
     *  restore is not confirmed complete yet: the switch displays
     *  off, records are kept, and nothing re-silences it. */
    val restoreIncomplete: Boolean = false,
    /** The first-turn-on confirmation has been shown and accepted
     *  for this component. */
    val firstConfirmSeen: Boolean = false,
) {
    /** What its switch shows: off while a restore is unfinished. */
    val displayEnabled: Boolean get() = enabled && !restoreIncomplete

    /** Automatic re-silence (reboot, Shizuku start, reinstall)
     *  only runs while the user actually wants it on. */
    val shouldAutoSilence: Boolean get() = displayEnabled
}

/** Why a package cannot be added. Shown in the add dialog. */
enum class QuietCustomReject {
    InvalidFormat,
    NotInstalled,
    OwnPackage,
    ShizukuPackage,
    PresetDuplicate,
    AlreadyAdded,
    SystemIdentity,
    LimitReached,
    /** Package info could not be read, or the entry could not
     *  be saved; nothing was added. */
    Unreadable,
}

/**
 * Add-time validation that does not need the package manager:
 * format, own/Shizuku, preset duplicate, already added, limit.
 * Null means these pass; installation and system identity are
 * checked by [quietCustomIdentityReject] once the package info is
 * read. Order matters for the message: a preset package that is
 * also at the limit still says it is already a known component.
 */
fun quietCustomBasicReject(
    packageName: String,
    existing: List<QuietCustomEntry>,
): QuietCustomReject? = when {
    !QuietValidator.isValidPackage(packageName) ->
        QuietCustomReject.InvalidFormat
    QuietCustom.isOwnPackage(packageName) ->
        QuietCustomReject.OwnPackage
    packageName == QuietCustom.SHIZUKU_PACKAGE ->
        QuietCustomReject.ShizukuPackage
    packageName in QuietValidator.TARGET_PACKAGES ->
        QuietCustomReject.PresetDuplicate
    existing.any { it.packageName == packageName } ->
        QuietCustomReject.AlreadyAdded
    existing.size >= QuietCustom.MAX_ENTRIES ->
        QuietCustomReject.LimitReached
    else -> null
}

/**
 * Add-time validation from the installed package's identity: a
 * system identity (system-range UID or shared android.uid.*) is a
 * key system component and is refused, and so is a package
 * sharing DustSkip's own UID. An unreadable UID is refused too:
 * without it the system-identity check cannot be made, and
 * guessing here could silence a key component.
 */
fun quietCustomIdentityReject(
    uid: Int?,
    sharedUserId: String?,
    ownUid: Int?,
): QuietCustomReject? = when {
    uid == null -> QuietCustomReject.SystemIdentity
    ownUid != null && uid == ownUid -> QuietCustomReject.OwnPackage
    isSystemIdentity(uid, sharedUserId) ->
        QuietCustomReject.SystemIdentity
    else -> null
}

/**
 * Whether deleting (or backup-removing) this entry must run the
 * real restore first: it is switched on, a restore is unfinished,
 * or an original record exists (a silence happened on this
 * phone). An uninstalled component needs no restore — its
 * restrictions and permissions went with the uninstall — so it
 * can always be deleted directly.
 */
fun quietCustomDeleteNeedsRestore(
    entry: QuietCustomEntry,
    installed: Boolean,
    hasRecord: Boolean,
): Boolean = installed &&
    (entry.enabled || entry.restoreIncomplete || hasRecord)

/**
 * Whether a restore is confirmed complete from the read-back:
 * networking is back to what it was before the silence
 * ([expectedNetworking], ALLOW when no networking record exists),
 * every recorded permission that is still requested is granted
 * again, and the force-stop state is cleared. Anything unreadable
 * is not complete; the record is kept so the restore can retry.
 */
fun quietRestoreConfirmed(
    state: PackageState?,
    recorded: Set<String>?,
    requestedPermissions: Set<String>,
    expectedNetworking: NetworkingState = NetworkingState.ALLOW,
): Boolean {
    if (state == null || state.systemSkipped) return false
    if (state.networking != expectedNetworking) return false
    if (state.stopped != false) return false
    return recorded.orEmpty().all { permission ->
        permission !in requestedPermissions ||
            state.permissions
                .firstOrNull { it.permission == permission }
                ?.granted == true
    }
}

/** Stored form of the custom list (one preference value). */
object QuietCustomStore {
    @Serializable
    private data class EntryJson(
        val `package`: String = "",
        val label: String = "",
        val enabled: Boolean = false,
        val restoreIncomplete: Boolean = false,
        val firstConfirmSeen: Boolean = false,
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(entries: List<QuietCustomEntry>): String =
        json.encodeToString(
            entries.map {
                EntryJson(
                    `package` = it.packageName,
                    label = it.label,
                    enabled = it.enabled,
                    restoreIncomplete = it.restoreIncomplete,
                    firstConfirmSeen = it.firstConfirmSeen,
                )
            },
        )

    /**
     * Reads the stored list back, dropping anything that could
     * not have been added through the dialog (bad format, own or
     * Shizuku package, preset duplicate, duplicate, over the
     * limit) instead of trusting the stored text. Unreadable
     * text yields an empty list, never a guessed package.
     */
    fun decode(text: String?): List<QuietCustomEntry> {
        if (text.isNullOrBlank()) return emptyList()
        val raw = runCatching {
            json.decodeFromString<List<EntryJson>>(text)
        }.getOrNull() ?: return emptyList()
        return sanitize(
            raw.map {
                QuietCustomEntry(
                    packageName = it.`package`,
                    label = it.label,
                    enabled = it.enabled,
                    restoreIncomplete = it.restoreIncomplete,
                    firstConfirmSeen = it.firstConfirmSeen,
                )
            },
        )
    }

    /** The same drops as [decode], for entries arriving from a
     *  backup. Labels are trimmed and capped; an empty label
     *  falls back to the package name. */
    fun sanitize(
        entries: List<QuietCustomEntry>,
    ): List<QuietCustomEntry> {
        val result = mutableListOf<QuietCustomEntry>()
        val seen = mutableSetOf<String>()
        for (entry in entries) {
            val pkg = entry.packageName.trim()
            if (!QuietValidator.isValidPackage(pkg)) continue
            if (QuietCustom.isNeverPackage(pkg)) continue
            if (pkg in QuietValidator.TARGET_PACKAGES) continue
            if (!seen.add(pkg)) continue
            result += entry.copy(
                packageName = pkg,
                label = entry.label.trim().take(80)
                    .ifEmpty { pkg },
            )
            if (result.size >= QuietCustom.MAX_ENTRIES) break
        }
        return result
    }
}

/**
 * What a backup restore must do with the custom list. [toRestore]
 * are entries switched on (or mid-restore) on this phone that the
 * backup removes or switches off: their restrictions must be
 * lifted for real before the list may say they are gone or off.
 * [finalEntries] is the list once every restore succeeded.
 */
data class QuietCustomBackupPlan(
    val toRestore: List<QuietCustomEntry>,
    val finalEntries: List<QuietCustomEntry>,
)

fun quietCustomBackupPlan(
    current: List<QuietCustomEntry>,
    imported: List<QuietCustomEntry>,
): QuietCustomBackupPlan {
    val importedByPackage = imported.associateBy { it.packageName }
    val toRestore = current.filter { entry ->
        val next = importedByPackage[entry.packageName]
        (entry.enabled || entry.restoreIncomplete) &&
            (next == null || !next.enabled)
    }
    return QuietCustomBackupPlan(
        toRestore = toRestore,
        finalEntries = imported.map { entry ->
            // A component the backup has on was confirmed where
            // the backup was made; do not ask again here.
            if (entry.enabled) {
                entry.copy(
                    firstConfirmSeen = true,
                    restoreIncomplete = false,
                )
            } else {
                entry.copy(restoreIncomplete = false)
            }
        },
    )
}
