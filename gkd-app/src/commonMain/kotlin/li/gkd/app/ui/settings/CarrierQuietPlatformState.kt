package li.gkd.app.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.dustan.skipread.quiet.QuietCustomReject
import com.dustan.skipread.quiet.QuietGroup
import com.dustan.skipread.quiet.quietRestoreRetryVisible
import kotlinx.coroutines.flow.StateFlow

/** Real state of one known carrier component, as last read back. */
enum class CarrierQuietTargetState {
    /** Not installed, or uninstalled. Installed-only rendering means
     *  this is no longer produced for the page. */
    NotInstalled,
    Silenced,
    Partial,
    NotSilenced,
    Unknown,
    /** Runs under a system identity; skipped, never silenced. */
    SystemSkipped,
}

/** Only installed components are shown; a device with none of them
 *  shows 本机未发现已知组件 instead of uninstalled rows. */
fun carrierQuietVisibleTargets(
    targets: List<CarrierQuietTargetUi>,
): List<CarrierQuietTargetUi> = targets.filter { it.installed }

/** Display names of installed components not yet verified on a
 *  real device, joined with [separator] (、 in Chinese, ", " in
 *  English); null when none is installed, so the confirm dialog
 *  adds no sentence. */
fun carrierQuietUnverifiedNamesText(
    targets: List<CarrierQuietTargetUi>,
    separator: String,
): String? = targets
    .filter { it.installed && it.unverified }
    .map { it.note }
    .takeIf { it.isNotEmpty() }
    ?.joinToString(separator)

data class CarrierQuietTargetUi(
    val packageName: String,
    /** Config note, e.g. 移动/电信组件. */
    val note: String,
    val installed: Boolean,
    /** Not verified on a real device yet; labelled on the row. */
    val unverified: Boolean = false,
    /** Carrier or vendor-data section on the page. */
    val group: QuietGroup = QuietGroup.CARRIER,
    val state: CarrierQuietTargetState = CarrierQuietTargetState.Unknown,
    /** This known component's own switch as displayed: on while
     *  the master switch governs it and it has not been
     *  individually switched off; off while its own restore is
     *  unfinished. */
    val enabled: Boolean = true,
    val restoreIncomplete: Boolean = false,
    /** True = confirmed key role; false = confirmed not; null =
     *  could not be read (fail closed for silencing). */
    val keyRole: Boolean? = false,
    /** The package could not be read at all (not proven
     *  absent): its state is Unknown, never carried over from
     *  an older read-back and never shown as uninstalled. */
    val unreadable: Boolean = false,
    /** Real-state detail lines from the last check, empty before it. */
    val detail: String = "",
    /** Which item keeps it from silenced （联网/权限/进程）,
     *  from the last read-back; empty when silenced/unchecked. */
    val stuckReason: String = "",
)

/**
 * One user-added （自选） component row. Unlike preset rows, an
 * uninstalled custom component keeps its row （未安装） with its
 * switch and delete entry, so the user can still turn it off or
 * remove it.
 */
data class CarrierQuietCustomUi(
    val packageName: String,
    val label: String,
    val installed: Boolean,
    /** Installed as a system app (normal UID; key system
     *  components are refused at add time). */
    val systemApp: Boolean = false,
    /** Its own switch as displayed: off while a restore is
     *  unfinished. */
    val enabled: Boolean = false,
    val restoreIncomplete: Boolean = false,
    val firstConfirmSeen: Boolean = false,
    /** True = confirmed key role after being added; false =
     *  confirmed not; null = could not be read (fail closed
     *  for silencing/re-run, but never shown as confirmed). */
    val keyRole: Boolean? = false,
    /** Runs under a sharedUserId identity: never silenced
     *  (restricting it would restrict every sibling sharing
     *  the UID), excluded from the wanted count, and named
     *  in the failed list with that reason. */
    val sharedIdentity: Boolean = false,
    /** The package could not be read at all (not proven
     *  absent): state Unknown, never carried over and never
     *  shown as uninstalled. */
    val unreadable: Boolean = false,
    val state: CarrierQuietTargetState = CarrierQuietTargetState.Unknown,
    val detail: String = "",
    val stuckReason: String = "",
)

/** A package that passed the add checks, for the confirm dialog. */
data class CarrierQuietCustomCandidate(
    val packageName: String,
    val label: String,
    val uid: Int,
    val systemApp: Boolean,
)

/** Add-dialog lookup outcome: a candidate to confirm, or the
 *  reason it cannot be added, shown in the dialog. */
sealed interface CarrierQuietCustomLookup {
    data class Found(
        val candidate: CarrierQuietCustomCandidate,
    ) : CarrierQuietCustomLookup

    data class Rejected(
        val reason: QuietCustomReject,
    ) : CarrierQuietCustomLookup
}

data class CarrierQuietFailedItem(
    val name: String,
    val stuckReason: String,
    val state: CarrierQuietTargetState,
)

data class CarrierQuietUiSnapshot(
    /** Android 13+ only; below that this feature alone is disabled. */
    val supported: Boolean = true,
    /** The master switch as it displays: off while a restore is
     *  unfinished, even though the persisted switch is only
     *  written off once the restore is confirmed complete. */
    val enabled: Boolean = false,
    /** The user asked to turn off but the restore is not confirmed
     *  complete yet: records are kept, attention is set, and the
     *  page offers 再次关闭恢复. Nothing re-silences meanwhile. */
    val restoreIncomplete: Boolean = false,
    val targets: List<CarrierQuietTargetUi> = emptyList(),
    /** User-added components, in add order; uninstalled ones
     *  keep their row. */
    val custom: List<CarrierQuietCustomUi> = emptyList(),
    /** chain3 master switch as last read; null = not read / unreadable. */
    val chainEnabled: Boolean? = null,
    val chainDetail: String = "",
    /** One-line summary of the last operation or check. */
    val summary: String = "",
    /** Full step-by-step log of the last operation. */
    val log: String = "",
    /**
     * The switch is on (or a restore is unfinished) but the real state
     * does not match: reboot re-run could not finish, partial success,
     * or restore failed. The UI must not claim 已静默 while this is set.
     */
    val attention: Boolean = false,
    val firstConfirmSeen: Boolean = false,
    /** A check is running right now. With a last result the
     *  page keeps showing it whole (red list included), no
     *  checking line flashing over it; only the first check
     *  of the process shows 检查中. */
    val checking: Boolean = false,
    /** At least one operation/check has completed in this
     *  process, so the states are a real last result. The
     *  controller's initial snapshot is the only
     *  result-less one; until the first check completes
     *  the page shows 检查中 and no red list. */
    val hasCheckResult: Boolean = true,
) {
    /** Any component installed at all, preset or user-added:
     *  a phone with only user-added components must not read
     *  as 没有组件. Preset-only questions (the known-components
     *  card, the master switch) use [anyPresetInstalled]. */
    val anyInstalled: Boolean
        get() = anyPresetInstalled || custom.any { it.installed }

    /** At least one known preset component installed. */
    val anyPresetInstalled: Boolean
        get() = targets.any { it.installed }

    /** At least one installed preset component can actually be
     *  silenced (system-identity components are always skipped). */
    val anyPresetExecutableInstalled: Boolean
        get() = targets.any {
            it.installed && !it.unreadable &&
                it.state != CarrierQuietTargetState.SystemSkipped
        }

    /** At least one component the user wants silenced is
     *  installed and can actually be silenced: an executable
     *  preset component, or a switched-on installed user-added
     *  one. A phone with only user-added components counts. */
    val anyExecutableInstalled: Boolean
        get() = anyPresetExecutableInstalled || custom.any {
            (it.enabled || it.restoreIncomplete) && it.installed &&
                !it.unreadable && !it.sharedIdentity &&
                it.state != CarrierQuietTargetState.SystemSkipped
        }

    /** The master switch governs every component by default:
     *  preset and user-added alike. A user-added component
     *  switched on while the master switch reads off is the
     *  pre-1.7.43 legacy state; it still counts the preset
     *  components as wanted. A known component individually
     *  switched off (its own switch) is the one explicit
     *  exception and is not wanted. */
    val presetWanted: Boolean
        get() = enabled || custom.any {
            it.enabled && !it.restoreIncomplete && it.installed
        }

    /** Wanted preset rows: installed, executable, own switch on. */
    val wantedTargets: List<CarrierQuietTargetUi>
        get() = if (!presetWanted) {
            emptyList()
        } else {
            targets.filter {
                it.installed && it.enabled &&
                    !it.restoreIncomplete &&
                    it.state != CarrierQuietTargetState.SystemSkipped
            }
        }

    /** Wanted user-added rows, on the same terms as preset
     *  rows: a component that became a system identity (or a
     *  shared identity) is excluded from the wanted count —
     *  it can never be silenced — and is named with its
     *  reason in [failedItems] instead. Excluded from the
     *  count is not excluded from the verdict, though: see
     *  [excludedWantedCustom]. */
    val wantedCustom: List<CarrierQuietCustomUi>
        get() = custom.filter {
            it.enabled && !it.restoreIncomplete && it.installed &&
                !it.sharedIdentity &&
                it.state != CarrierQuietTargetState.SystemSkipped
        }

    /** Switched-on installed user-added components excluded
     *  from [wantedCustom] because they became a system or
     *  shared identity. The user asked for them silenced and
     *  they are not, so while any exists the circle must not
     *  read 已静默 — [allSilenced] itself carries this, so
     *  no page has to remember to check [showPartial] first
     *  (the two used to be true at once, and the page checks
     *  已静默 before 部分成功）. */
    val excludedWantedCustom: List<CarrierQuietCustomUi>
        get() = custom.filter {
            it.enabled && !it.restoreIncomplete && it.installed &&
                (it.sharedIdentity ||
                    it.state ==
                    CarrierQuietTargetState.SystemSkipped)
        }

    /** Everything wanted is read back as silenced, nothing
     *  wanted was excluded as a system/shared identity, AND
     *  the chain3 networking master switch read back on:
     *  with chain3 off (or unreadable) a per-package deny
     *  flag does not restrict anything, so it is never
     *  已静默. Unknown (not checked yet) blocks 已静默 too. */
    val allSilenced: Boolean
        get() = chainEnabled == true &&
            excludedWantedCustom.isEmpty() &&
            (wantedTargets.isNotEmpty() ||
                wantedCustom.isNotEmpty()) &&
            wantedTargets.all {
                it.state == CarrierQuietTargetState.Silenced
            } &&
            wantedCustom.all {
                it.state == CarrierQuietTargetState.Silenced
            }

    /** The one 已静默 judgement both the home row and the
     *  quiet-page circle display, so the two can never
     *  disagree. */
    val displaySilenced: Boolean
        get() = allSilenced && !restoreIncomplete &&
            targets.none { it.restoreIncomplete } &&
            custom.none { it.restoreIncomplete }

    /** Restore unfinished: offer 再次关闭恢复 directly, since the
     *  switch already displays off and cannot be toggled off. */
    val showRestoreRetry: Boolean
        get() = quietRestoreRetryVisible(
            supported = supported,
            restoreIncomplete = restoreIncomplete,
            installedCount = targets.count { it.installed },
            systemSkippedCount = targets.count {
                it.installed &&
                    it.state == CarrierQuietTargetState.SystemSkipped
            },
        )

    /** User-added components added / really silenced, for the
     *  自选组件 section count line. */
    val customAddedCount: Int get() = custom.size

    /** Circle count: every wanted component (preset while
     *  wanted and individually on, plus switched-on installed
     *  user-added), and how many read back silenced with
     *  chain3 actually on. Chain3 off/unreadable counts zero
     *  silenced, never a fake full count. */
    val wantedCount: Int
        get() = wantedTargets.size + wantedCustom.size

    val wantedSilencedCount: Int
        get() = if (chainEnabled != true) {
            0
        } else {
            wantedTargets.count {
                it.state == CarrierQuietTargetState.Silenced
            } + wantedCustom.count {
                it.state == CarrierQuietTargetState.Silenced
            }
        }

    /** Components that are not as the user asked, with the
     *  item each is stuck on, for the list under the circle:
     *  wanted components not read back as silenced, components
     *  whose restore is unfinished (preset and user-added —
     *  they are not wanted-silenced, so without this they were
     *  in no list and no count at all), and user-added
     *  components excluded from the wanted count because they
     *  became a system or shared identity, named with that
     *  reason instead of a blank one. Chain3 off/unreadable
     *  is named once for everything; key-role rows name that
     *  reason first, unreadable rows name the read failure. */
    val failedItems: List<CarrierQuietFailedItem>
        get() = if (!hasCheckResult) {
            // No red list before the first check of this
            // process completes: 检查中 shows instead, on the
            // page and the home row alike. Once a result
            // exists it stays displayed whole while any
            // re-check runs, so nothing flashes away and back.
            // Red is only for a completed check that really
            // found something unsilenced or a failed command.
            emptyList()
        } else buildList {
            if (chainEnabled != true &&
                (wantedTargets.isNotEmpty() ||
                    wantedCustom.isNotEmpty())
            ) {
                add(
                    CarrierQuietFailedItem(
                        name = "联网限制总开关",
                        stuckReason = if (chainEnabled == false) {
                            "未打开，限制不生效"
                        } else {
                            "状态读不到，不能确认已静默"
                        },
                        state = if (chainEnabled == false) {
                            CarrierQuietTargetState.Partial
                        } else {
                            CarrierQuietTargetState.Unknown
                        },
                    ),
                )
            }
            wantedTargets.filter {
                it.state != CarrierQuietTargetState.Silenced
            }.forEach {
                add(
                    CarrierQuietFailedItem(
                        name = it.note,
                        stuckReason = when {
                            it.unreadable ->
                                "状态读不到，不能确认已静默"
                            it.keyRole == true ->
                                "关键角色，不能静默"
                            it.keyRole == null ->
                                "关键角色读不到，不能静默"
                            else -> it.stuckReason
                        },
                        state = it.state,
                    ),
                )
            }
            wantedCustom.filter {
                it.state != CarrierQuietTargetState.Silenced
            }.forEach {
                add(
                    CarrierQuietFailedItem(
                        name = it.label,
                        stuckReason = when {
                            it.unreadable ->
                                "状态读不到，不能确认已静默"
                            it.keyRole == true ->
                                "关键角色，不能静默"
                            it.keyRole == null ->
                                "关键角色读不到，不能静默"
                            else -> it.stuckReason
                        },
                        state = it.state,
                    ),
                )
            }
            // Restore unfinished: counted here (Partial, so
            // the circle reads 部分成功 and the list shows)
            // even though the component is not wanted-silenced
            // and stays out of the wanted count, so a re-run
            // can never re-silence it by mistake.
            targets.filter {
                it.installed && it.restoreIncomplete
            }.forEach {
                add(
                    CarrierQuietFailedItem(
                        name = it.note,
                        stuckReason =
                            "未完全恢复，请再次关闭恢复",
                        state = CarrierQuietTargetState.Partial,
                    ),
                )
            }
            custom.filter {
                it.installed && it.restoreIncomplete
            }.forEach {
                add(
                    CarrierQuietFailedItem(
                        name = it.label,
                        stuckReason =
                            "未完全恢复，请再次关闭恢复",
                        state = CarrierQuietTargetState.Partial,
                    ),
                )
            }
            // Excluded from the wanted count, explained here:
            // switched on, but a system/shared identity can
            // never be silenced. A restore-unfinished row is
            // already listed above with the actionable reason.
            excludedWantedCustom.forEach {
                add(
                    CarrierQuietFailedItem(
                        name = it.label,
                        stuckReason = if (it.sharedIdentity) {
                            "与其它应用共享身份，不能静默，" +
                                "不计入静默数量"
                        } else {
                            "已变成系统身份，不能静默，" +
                                "不计入静默数量"
                        },
                        state =
                            CarrierQuietTargetState.SystemSkipped,
                    ),
                )
            }
        }

    /** Circle 部分成功 wording: something wanted is read back
     *  partial or not silenced, a restore is unfinished, or a
     *  switched-on user-added component is excluded as a
     *  system/shared identity (the failed list under the
     *  circle is shown on this, so the exclusion is explained
     *  where the count is). Unknown alone is not partial; it
     *  just blocks 已静默 until a check reads it back. */
    val showPartial: Boolean
        get() = failedItems.any {
            it.state == CarrierQuietTargetState.Partial ||
                it.state == CarrierQuietTargetState.NotSilenced ||
                it.state == CarrierQuietTargetState.SystemSkipped
        }

    /** 全部恢复 button up top: present whenever anything is
     *  on or a restore is unfinished — fully silenced,
     *  partial, unknown or chain3-off alike — so turning
     *  everything back is always one tap away. */
    val showRestoreAll: Boolean
        get() = supported &&
            (enabled || restoreIncomplete ||
                targets.any { it.restoreIncomplete } ||
                custom.any {
                    it.enabled || it.restoreIncomplete
                })

    /** Switched-on installed user-added components read back
     *  silenced with chain3 on; a switched-off row that still
     *  reads restricted never inflates the count. */
    val customSilencedCount: Int
        get() = if (chainEnabled != true) {
            0
        } else {
            wantedCustom.count {
                it.state == CarrierQuietTargetState.Silenced
            }
        }

    /** Banner only for a switched-on component it actually
     *  blocks: a switched-off row's unreadable key role
     *  changes nothing and must not raise the banner. */
    val keyRoleUnreadable: Boolean
        get() = wantedTargets.any { it.keyRole == null } ||
            wantedCustom.any { it.keyRole == null }

    /** A user-added component is on or mid-restore: the
     *  networking master switch must stay on for it too. */
    val anyCustomActive: Boolean
        get() = custom.any { it.enabled || it.restoreIncomplete }

    /**
     * A user-added component needs attention: switched on,
     * installed, and read back as not (fully) silenced, excluded
     * as a system/shared identity, or mid-restore (its switch
     * displays off then, so the enabled flag alone misses it).
     * Unknown (not checked yet) alone is not attention; it just
     * blocks 已静默 via [allSilenced]. System/shared rows block
     * [allSilenced] too (see [excludedWantedCustom]), and this
     * plus the failed list are where they stay visible.
     */
    val customAttention: Boolean
        get() = custom.any {
            it.installed && (it.restoreIncomplete ||
                (it.enabled && (it.sharedIdentity ||
                    (it.state !=
                        CarrierQuietTargetState.Silenced &&
                        it.state !=
                        CarrierQuietTargetState.Unknown))))
        }

    val showChainOff: Boolean
        get() = supported && !enabled && !restoreIncomplete &&
            !anyCustomActive &&
            targets.none { it.restoreIncomplete } &&
            chainEnabled == true

    /** Something the user wants silenced is not silenced yet:
     *  offer 重新执行 directly. Chain3 off/unreadable counts
     *  as pending even when every row reads silenced, because
     *  the re-run is what turns chain3 back on. System-skipped
     *  and key-role rows never count: the re-run would skip
     *  them, so offering the button for them alone would do
     *  nothing. */
    val showRerun: Boolean
        get() = supported && !restoreIncomplete &&
            (wantedTargets.any {
                it.keyRole == false &&
                    (chainEnabled != true ||
                        it.state !=
                        CarrierQuietTargetState.Silenced)
            } || wantedCustom.any {
                it.keyRole == false &&
                    it.state !=
                    CarrierQuietTargetState.SystemSkipped &&
                    (chainEnabled != true ||
                        it.state !=
                        CarrierQuietTargetState.Silenced)
            })
}

enum class CarrierQuietActionError {
    None,
    Unsupported,
    ShizukuNotReady,
    NoComponent,
    CommandFailed,

    /** Turn-off ran but the read-back did not confirm everything
     *  is restored; the user is told 未完全恢复，请再点一次关闭. */
    RestoreIncomplete,

    /** An automatic re-silence trigger that arrived after the
     *  user turned the switch off; dropped without running. */
    Cancelled,
}

data class CarrierQuietActionResult(
    val success: Boolean,
    val error: CarrierQuietActionError = CarrierQuietActionError.None,
)

/** Live snapshot; the home row and the feature page share it. */
expect fun carrierQuietStateFlow(): StateFlow<CarrierQuietUiSnapshot>

/** Re-reads installed components; does not run system commands. */
expect fun carrierQuietRefreshInstalled()

/**
 * Suspending re-read: returns only after the refresh has run, so
 * the snapshot read right after is fresh even while an operation
 * was holding the refresh back.
 */
expect suspend fun carrierQuietRefreshInstalledAwait()

/** Turns the master switch on and silences installed components. */
expect suspend fun carrierQuietTurnOn(): CarrierQuietActionResult

/**
 * Silences again (重新执行) whatever is switched on but not
 * silenced yet — preset components while the master switch is
 * on, plus switched-on user-added components either way —
 * without toggling anything off first, without touching the
 * master switch, and without overwriting the original
 * permission record.
 */
expect suspend fun carrierQuietRerun(): CarrierQuietActionResult

/** Turns the master switch off and restores. */
expect suspend fun carrierQuietTurnOff(): CarrierQuietActionResult

/** Reads the real state back without changing anything. */
expect suspend fun carrierQuietCheck(): CarrierQuietActionResult

/**
 * Explicit 关闭联网限制总开关 after a completed restore. Turning
 * the silence off itself never does this.
 */
expect suspend fun carrierQuietChainOff(): CarrierQuietActionResult

/**
 * One known component's own switch: off restores only it (the
 * master switch stays on for the rest), on silences only it
 * again. While the master switch is off, turning one on is
 * routed by the page to the master switch instead.
 */
expect suspend fun carrierQuietSetPresetEnabled(
    packageName: String,
    enabled: Boolean,
): CarrierQuietActionResult

expect fun carrierQuietMarkFirstConfirmSeen()

/**
 * Checks a package name for adding: format, own/Shizuku, preset
 * or already-added duplicate, limit, installed, and system
 * identity. Read-only; adding happens in [carrierQuietAddCustom]
 * after the user confirms the candidate.
 */
expect suspend fun carrierQuietLookupCustom(
    packageName: String,
): CarrierQuietCustomLookup

/**
 * Adds the confirmed package: switch on and silenced with the
 * rest while the master switch is on, switch off while it is
 * off. Re-validates
 * under the operation mutex; returns the reject reason when it
 * can no longer be added, null on success.
 */
expect suspend fun carrierQuietAddCustom(
    packageName: String,
): QuietCustomReject?

/**
 * Turns one user-added component's own switch on (silence it) or
 * off (restore it). Turning on an uninstalled component only
 * records the intent; it silences when installed again.
 */
expect suspend fun carrierQuietSetCustomEnabled(
    packageName: String,
    enabled: Boolean,
): CarrierQuietActionResult

/**
 * Deletes a user-added component. When it is still silenced the
 * real restore runs first and the entry is deleted only once
 * the restore is confirmed; a failed restore keeps the entry.
 */
expect suspend fun carrierQuietDeleteCustom(
    packageName: String,
): CarrierQuietActionResult

/** The component's real app icon, or its initial letter when the
 *  icon cannot be read (including uninstalled rows). */
@Composable
expect fun CarrierQuietAppIcon(
    packageName: String,
    label: String,
    modifier: Modifier = Modifier,
)

enum class CarrierQuietCustomHint {
    Uninstalled, RestoreIncomplete, SystemSkipped,
    SilencedKeyRole, Silenced, KeyRoleSkipped,
    Partial, Unknown, NotSilenced, KeyRoleUnreadable,
}

fun carrierQuietCustomHint(
    item: CarrierQuietCustomUi,
): CarrierQuietCustomHint = when {
    !item.installed -> CarrierQuietCustomHint.Uninstalled
    item.state == CarrierQuietTargetState.SystemSkipped ->
        CarrierQuietCustomHint.SystemSkipped
    item.state == CarrierQuietTargetState.Silenced &&
        item.keyRole == true ->
        CarrierQuietCustomHint.SilencedKeyRole
    // An unfinished restore with another reason it cannot
    // open (key role confirmed or unreadable) shows that
    // reason first, not a bare 未完全恢复.
    item.keyRole == true &&
        item.state != CarrierQuietTargetState.Silenced ->
        CarrierQuietCustomHint.KeyRoleSkipped
    item.keyRole == null &&
        item.state != CarrierQuietTargetState.Silenced ->
        CarrierQuietCustomHint.KeyRoleUnreadable
    item.restoreIncomplete ->
        CarrierQuietCustomHint.RestoreIncomplete
    item.state == CarrierQuietTargetState.Silenced ->
        CarrierQuietCustomHint.Silenced
    item.state == CarrierQuietTargetState.Partial ->
        CarrierQuietCustomHint.Partial
    item.state == CarrierQuietTargetState.Unknown ->
        CarrierQuietCustomHint.Unknown
    else -> CarrierQuietCustomHint.NotSilenced
}

/** Attention subtitle wording: only point at 重新执行 when
 *  that button is actually on the page. When attention comes
 *  solely from an unreadable or confirmed key-role custom
 *  component (preset all silenced), showRerun is false and
 *  the subtitle must not name a button that is not there. */
enum class CarrierQuietAttentionSubtitle { Rerun, NoRerun }

fun carrierQuietAttentionSubtitle(
    showRerun: Boolean,
): CarrierQuietAttentionSubtitle =
    if (showRerun) {
        CarrierQuietAttentionSubtitle.Rerun
    } else {
        CarrierQuietAttentionSubtitle.NoRerun
    }
