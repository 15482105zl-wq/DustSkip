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
 * identity) or any other sharedUserId identity: those are key
 * system components, or packages whose silencing would also
 * restrict every sibling sharing the UID. An ordinary system
 * app with a normal UID of its own may be added;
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

    /** Default home / dialer / SMS app, default input method,
     *  or a persistent process: silencing it would break the
     *  phone's basic use, so it is never let in. */
    KeyRole,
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
 *
 * Any sharedUserId at all is refused, system or not: packages
 * sharing one UID share its permissions and its networking
 * identity, so silencing the named package would also restrict
 * every sibling under that UID — siblings the user never picked,
 * which may themselves be key components. Enumerating the
 * siblings and checking each would still leave that collateral
 * restriction, and a sibling installed later would never have
 * been checked, so the shared identity itself is the refusal.
 * (Known preset components are a different, fixed, vetted list:
 * a system/phone shared identity among them is skipped as a
 * system identity, while a preset component's own sharedUserId
 * with a normal UID — the Unicom component is the known case —
 * still silences, with the shared-UID impact stated in the
 * engine log. Blocking that would make a known component
 * unsilenceable; user-added packages get no such exception
 * because nobody vetted their siblings.)
 */
fun quietCustomIdentityReject(
    uid: Int?,
    sharedUserId: String?,
    ownUid: Int?,
): QuietCustomReject? = when {
    uid == null -> QuietCustomReject.SystemIdentity
    ownUid != null && uid == ownUid -> QuietCustomReject.OwnPackage
    sharedUserId != null -> QuietCustomReject.SystemIdentity
    isSystemIdentity(uid, sharedUserId) ->
        QuietCustomReject.SystemIdentity
    else -> null
}

/**
 * Key-role facts about an installed package, gathered on the
 * platform side: the default home (launcher), dialer and SMS
 * role holders, the default input method, and a persistent
 * process. Any one of them makes the package a key component
 * that must never be silenced, whatever its UID: force-stopping
 * the launcher or the keyboard leaves the phone unusable.
 * Checked at add time, again before every silence (a package can
 * become the default after it was added), and on backup import.
 */
data class QuietKeyRoles(
    val defaultHome: Boolean = false,
    val defaultDialer: Boolean = false,
    val defaultSms: Boolean = false,
    val defaultInputMethod: Boolean = false,
    val persistent: Boolean = false,
) {
    val isKeyRole: Boolean
        get() = defaultHome || defaultDialer || defaultSms ||
            defaultInputMethod || persistent
}

/** KeyRole when any key-role fact holds, null when none does. */
fun quietCustomKeyRoleReject(roles: QuietKeyRoles): QuietCustomReject? =
    if (roles.isKeyRole) QuietCustomReject.KeyRole else null

/**
 * What a package-info read actually proved about a user-added
 * component. [NotInstalled] is only the package manager saying
 * the package is absent; any other read failure is [Unreadable]
 * and proves nothing — the component may well be installed.
 */
enum class QuietPackagePresence {
    Installed,
    NotInstalled,
    Unreadable,
}

/**
 * Whether turning a user-added component on may record the
 * switch-on intent without running commands: only when it is
 * proven not installed (it silences when installed again). An
 * unreadable read must fail instead — recording intent there
 * would claim the switch is on while nothing was silenced and
 * nothing will re-run until a reinstall that may never come.
 * Installed-but-not-readable-enough-to-silence fails the same
 * way; the user retries.
 */
fun quietCustomSilenceRecordsIntent(
    presence: QuietPackagePresence,
): Boolean = presence == QuietPackagePresence.NotInstalled

/**
 * Whether [packageName] counts as holding a default role
 * (home / dialer / SMS) from the platform readings, or null
 * when that cannot be confirmed (callers fail closed).
 *
 * A holder that is itself one of the candidates decides
 * outright. A holder that is empty, or that is not among the
 * candidates at all — the system chooser ("android") or a
 * vendor's own selector activity, shown when no default is
 * set — confirms nothing, so the candidate list decides: a
 * package that could be picked as the default is refused,
 * while a package that is not even a candidate is not refused
 * just because the default is unset. Refusing every user-added
 * component whenever no default is set would lock the feature
 * on phones that never chose a launcher/dialer; letting a
 * candidate through could force-stop the very app the user is
 * about to pick (or already uses via the chooser).
 *
 * An empty candidate list confirms nothing either: when
 * [candidatesRequired] (always for home; for dialer/SMS only
 * on devices with telephony, so tablets are not all refused)
 * the answer is unconfirmed. The one exception is the holder
 * reading back as the package itself, which is a key role
 * whatever the candidate query returned.
 */
fun quietKeyRoleHolderDecision(
    packageName: String,
    holder: String?,
    candidates: Collection<String>,
    candidatesRequired: Boolean,
): Boolean? = when {
    holder == packageName -> true
    candidates.isEmpty() ->
        if (candidatesRequired) null else false
    !holder.isNullOrBlank() && holder in candidates -> false
    else -> packageName in candidates
}

/**
 * Merges the per-channel key-role decisions. A channel that
 * confirmed a key role decides outright: another channel
 * being unreadable must not mask a confirmed key role down
 * to "unreadable" overall. Only when nothing is confirmed
 * and some channel is unreadable is the whole answer
 * unconfirmed (null, fail closed).
 */
fun quietKeyRolesFromDecisions(
    defaultHome: Boolean?,
    defaultDialer: Boolean?,
    defaultSms: Boolean?,
    defaultInputMethod: Boolean,
    persistent: Boolean,
): QuietKeyRoles? {
    val roles = QuietKeyRoles(
        defaultHome = defaultHome == true,
        defaultDialer = defaultDialer == true,
        defaultSms = defaultSms == true,
        defaultInputMethod = defaultInputMethod,
        persistent = persistent,
    )
    if (roles.isKeyRole) return roles
    return if (defaultHome == null || defaultDialer == null ||
        defaultSms == null
    ) {
        null
    } else {
        roles
    }
}

/**
 * Package of the default input method from the
 * Settings.Secure.DEFAULT_INPUT_METHOD value
 * ("package/class"), or null when the value is missing, blank
 * or not in that shape. Null means unconfirmed: callers fail
 * closed (refuse) rather than guess the package being checked
 * is not the keyboard — force-stopping the live keyboard
 * leaves the phone with no way to type.
 */
fun quietDefaultInputMethodPackage(setting: String?): String? {
    val value = setting?.trim().orEmpty()
    val slash = value.indexOf('/')
    if (slash <= 0 || slash == value.lastIndex) return null
    val pkg = value.substring(0, slash)
    return pkg.takeIf { QuietValidator.isValidPackage(it) }
}

/**
 * De-duplication for install callbacks: one install/update
 * reaches the running process through several paths at once
 * (PACKAGE_ADDED, PACKAGE_REPLACED, LauncherApps added/changed),
 * and only the first may trigger the re-silence. A later,
 * separate install of the same package (outside the window)
 * triggers again. The clock is passed in so this stays a pure
 * decision; a clock that moved backwards never suppresses.
 */
class QuietInstallDedup(
    private val windowMillis: Long = DEFAULT_WINDOW_MILLIS,
) {
    private val lastHandledAt = mutableMapOf<String, Long>()
    private val lock = Any()

    fun shouldHandle(
        packageName: String,
        nowMillis: Long,
    ): Boolean = synchronized(lock) {
        val last = lastHandledAt[packageName]
        if (last != null && nowMillis >= last &&
            nowMillis - last < windowMillis
        ) {
            return@synchronized false
        }
        lastHandledAt[packageName] = nowMillis
        // Keep the map to wanted components only in practice;
        // prune stale entries so it cannot grow without bound
        // on a phone installing many packages.
        lastHandledAt.entries.removeAll { (_, at) ->
            nowMillis >= at && nowMillis - at >= windowMillis &&
                at != nowMillis
        }
        true
    }

    companion object {
        const val DEFAULT_WINDOW_MILLIS = 15_000L
    }
}

/**
 * Whether an AppChangeMonitor source string means a package
 * was installed or updated (as opposed to removed): the
 * PACKAGE_ADDED / PACKAGE_REPLACED broadcasts and the
 * LauncherApps added/changed callbacks. One install arrives
 * through several of these at once; [QuietInstallDedup]
 * collapses them.
 */
fun quietInstallSourceTriggers(source: String): Boolean =
    "PACKAGE_ADDED" in source || "PACKAGE_REPLACED" in source ||
        "onPackageAdded" in source || "onPackageChanged" in source

/**
 * Whether a just-installed (or replaced) package should be
 * re-silenced automatically: the preset master switch is on and
 * it is a known component, or it is a user-added component whose
 * own switch wants it on. Everything else is left alone.
 */
fun quietAutoSilenceOnInstall(
    packageName: String,
    presetOn: Boolean,
    customEntries: List<QuietCustomEntry>,
): Boolean =
    (presetOn && packageName in QuietValidator.TARGET_PACKAGES) ||
        customEntries.any {
            it.packageName == packageName && it.shouldAutoSilence
        }

/**
 * Original records a backup import must clear before anything
 * re-silences: every recorded package that is not actively
 * silenced (or mid-restore) on this phone right now. Such a
 * record is an orphan snapshot — from a deleted entry, an
 * earlier cycle, or a package the backup switches on here for
 * the first time — and reusing it would make restore grant
 * permissions this install never had. Records of components
 * currently on or owing a restore are live and kept.
 */
fun quietCustomBackupRecordsToClear(
    current: List<QuietCustomEntry>,
    recordedPackages: Set<String>,
): Set<String> {
    val live = current
        .filter { it.enabled || it.restoreIncomplete }
        .map { it.packageName }
        .toSet()
    return recordedPackages - live
}

/**
 * Whether deleting (or backup-removing) this entry must run the
 * real restore first. Only an original *permission* record
 * proves a silence happened on this phone: it is written last,
 * after the networking and enabled records and before any
 * silence command, so a component holding only a networking
 * and/or enabled record never reached its commands and was
 * never restricted by us. Such a component gets no restore
 * commands, needs no Shizuku and no readable package to
 * finish: the caller clears the leftover records directly and
 * switches it off or deletes it. Running restore commands for
 * it would reopen networking and undo a force-stop the user
 * set themselves.
 *
 * Presence is tri-state: a proven-absent component needs no
 * restore (its restrictions went with the uninstall), while an
 * unreadable one with a permission record still owes the
 * restore — the caller must fail and keep the entry and record
 * rather than delete them on a guess.
 */
fun quietCustomDeleteNeedsRestore(
    presence: QuietPackagePresence,
    hasPermissionRecord: Boolean,
): Boolean = hasPermissionRecord &&
    presence != QuietPackagePresence.NotInstalled

/**
 * Wanted packages that never reached the engine because the
 * installed-list read dropped them, judged from that same
 * read's [presenceByPackage] — never from a second presence
 * read. A second read can succeed where the list read failed,
 * and judging exclusion on it reported overall success over a
 * package that was neither silenced nor counted excluded.
 * Only a proven absence is not excluded: its switch-on intent
 * silences on reinstall. Anything else missing from the list
 * (unreadable, no presence recorded, or even reading installed
 * yet absent from the list, which one consistent read should
 * never produce) is excluded and blocks overall success.
 */
fun quietExcludedNotInstalledPackages(
    wantedPackages: Collection<String>,
    installedPackages: Set<String>,
    presenceByPackage: Map<String, QuietPackagePresence>,
): Set<String> = wantedPackages.filter { pkg ->
    pkg !in installedPackages &&
        presenceByPackage[pkg] !=
        QuietPackagePresence.NotInstalled
}.toSet()

/**
 * Packages still owing a restore that the restore selection
 * could not include: holding a permission record (only that
 * proves our commands ran), not selected, and not proven
 * absent in the same presence read that built the selection.
 * A package with only networking/enabled records owes
 * nothing and never blocks a restore, readable or not; its
 * leftover records are cleared directly instead.
 */
fun quietOwingRestorePackages(
    candidatePackages: Collection<String>,
    selectedPackages: Set<String>,
    permissionRecordPackages: Set<String>,
    presenceByPackage: Map<String, QuietPackagePresence>,
): Set<String> = candidatePackages.filter { pkg ->
    pkg !in selectedPackages &&
        pkg in permissionRecordPackages &&
        presenceByPackage[pkg] !=
        QuietPackagePresence.NotInstalled
}.toSet()

/**
 * Leftover records to clear directly when turning off or
 * deleting: packages holding a networking and/or enabled
 * record but no permission record. Their silence never
 * reached its commands, so nothing of ours needs undoing and
 * no engine run, Shizuku or package read may be demanded to
 * clear them. A silence must never clear these: there they
 * are the recorded originals the next attempt reuses.
 */
fun quietLeftoverRecordsToClear(
    candidatePackages: Collection<String>,
    permissionRecordPackages: Set<String>,
    anyRecordPackages: Set<String>,
): Set<String> = candidatePackages.filter { pkg ->
    pkg in anyRecordPackages &&
        pkg !in permissionRecordPackages
}.toSet()

/**
 * Summary note for wanted components excluded from the
 * engine (unreadable, or a user-added component that became a
 * system/shared identity or a key role): while any exists the
 * operation is not a full success, matching the circle, and
 * the summary says so instead of only counting the rest.
 * Null when nothing was excluded.
 */
fun quietExcludedSummaryNote(excludedCount: Int): String? =
    if (excludedCount <= 0) {
        null
    } else {
        "有 $excludedCount 个已开启的组件未能静默" +
            "（读不到或身份不允许），请看下面列表。"
    }

/**
 * Summary note for preset components skipped as a system
 * identity. Unlike a user-added exclusion, a preset system
 * identity is a known component this feature deliberately
 * skips on such a device: it does not block overall success
 * and is not counted as silenced, exactly as the circle
 * counts it, and the summary names the skip so success never
 * reads as every component silenced. Null when none.
 */
fun quietPresetSystemSkippedSummaryNote(
    skippedCount: Int,
): String? = if (skippedCount <= 0) {
    null
} else {
    "预置组件中有 $skippedCount 个是系统身份，" +
        "已跳过，未做任何处理，不计入静默数量。"
}

/**
 * What a restore that opened the chain3 master switch (to put
 * back a DENY original) but still did not finish must say in
 * its log and summary: the switch is not rolled back, so its
 * global effect stands and is stated instead of left silent.
 * [chainEnabled] is the read-back: only true proves it is
 * open; anything else is worded as unconfirmed.
 */
fun quietChainOpenedNotRolledBackNote(
    chainEnabled: Boolean?,
): String = if (chainEnabled == true) {
    "恢复未完全成功，联网限制总开关已打开且未回滚，" +
        "其他被限制应用的联网限制也会生效。"
} else {
    "恢复未完全成功，打开联网限制总开关的命令已执行" +
        "但回读未确认打开且未回滚，若总开关实际已打开，" +
        "其他被限制应用的联网限制也会生效。"
}

/**
 * Whether the force-stop state counts as cleared on restore.
 * Only an actual read-back counts: the stopped flag reading
 * false, or a running process while the flag itself is
 * unreadable. A still-stopped read-back (true) is never
 * talked away, and an un-stop command merely claiming
 * success proves nothing — the restore stays unfinished and
 * retryable instead of reporting a解除 that never happened.
 */
fun quietStoppedCleared(
    state: PackageState?,
    unstopCommandSucceeded: Boolean = false,
): Boolean = when {
    state == null -> false
    state.stopped == true -> false
    state.stopped == false -> true
    else -> state.runningPids?.isNotEmpty() == true
}

/**
 * Whether a restore is confirmed complete from the read-back:
 * networking is back to what it was before the silence
 * ([expectedNetworking], ALLOW when no networking record exists;
 * null when networking was never touched by the restore and
 * needs no confirmation), every recorded permission that is
 * still requested is granted again, and the force-stop state is
 * read back cleared. Anything unreadable is not complete; the
 * record is kept so the restore can retry.
 *
 * A DENY original needs one thing more: the chain3 master
 * switch read back on ([chainEnabled] == true). The per-package
 * deny flag alone restricts nothing while chain3 is off or
 * unreadable, so confirming (and clearing the record) then
 * would call the component restored to its restricted original
 * while its networking is in fact open.
 */
fun quietRestoreConfirmed(
    state: PackageState?,
    recorded: Set<String>?,
    requestedPermissions: Set<String>,
    expectedNetworking: NetworkingState? = NetworkingState.ALLOW,
    chainEnabled: Boolean?,
    unstopCommandSucceeded: Boolean = false,
    /** False when our force-stop never ran (no permission
     *  record), so a stopped state the user set themselves
     *  does not block confirmation. */
    requireStoppedCleared: Boolean = true,
): Boolean {
    if (state == null || state.systemSkipped) return false
    if (expectedNetworking != null &&
        state.networking != expectedNetworking
    ) {
        return false
    }
    if (expectedNetworking == NetworkingState.DENY &&
        chainEnabled != true
    ) {
        return false
    }
    if (requireStoppedCleared &&
        !quietStoppedCleared(state, unstopCommandSucceeded)
    ) {
        return false
    }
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
