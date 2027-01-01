package li.gkd.app.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.dustan.skipread.quiet.QuietCustomReject
import com.dustan.skipread.quiet.QuietGroup
import com.dustan.skipread.quiet.quietRestoreRetryVisible
import com.dustan.skipread.quiet.quietRerunVisible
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
            it.installed &&
                it.state != CarrierQuietTargetState.SystemSkipped
        }

    /** At least one component the user wants silenced is
     *  installed and can actually be silenced: an executable
     *  preset component, or a switched-on installed user-added
     *  one. A phone with only user-added components counts. */
    val anyExecutableInstalled: Boolean
        get() = anyPresetExecutableInstalled || custom.any {
            (it.enabled || it.restoreIncomplete) && it.installed &&
                it.state != CarrierQuietTargetState.SystemSkipped
        }

    /** The master switch governs every component: preset and
     *  user-added alike. A user-added component switched on
     *  while the master switch reads off is the pre-1.7.43
     *  legacy state; it still counts the preset components as
     *  wanted, so the circle can never claim 已静默 while a
     *  known component (vivo on the boss device) is not
     *  silenced. Individually switched-off user-added
     *  components are not wanted and never count as failure. */
    val presetWanted: Boolean
        get() = enabled || custom.any {
            it.enabled && !it.restoreIncomplete && it.installed
        }

    /** Everything wanted is read back as silenced. Unknown
     *  (not checked yet) blocks 已静默: only a real read-back
     *  claims it. System-identity preset components are
     *  skipped and never counted. */
    val allSilenced: Boolean
        get() = anyExecutableInstalled &&
            (!presetWanted || targets.filter {
                it.installed &&
                    it.state != CarrierQuietTargetState.SystemSkipped
            }.all { it.state == CarrierQuietTargetState.Silenced }) &&
            custom.filter {
                it.enabled && !it.restoreIncomplete && it.installed
            }.all { it.state == CarrierQuietTargetState.Silenced }

    /** The one 已静默 judgement both the home row and the
     *  quiet-page circle display, so the two can never
     *  disagree. */
    val displaySilenced: Boolean
        get() = allSilenced && !restoreIncomplete && presetWanted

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
     *  wanted, plus switched-on installed user-added), and
     *  how many read back silenced. */
    val wantedCount: Int
        get() = (if (presetWanted) {
            targets.count {
                it.installed &&
                    it.state != CarrierQuietTargetState.SystemSkipped
            }
        } else {
            0
        }) + custom.count {
            it.enabled && !it.restoreIncomplete && it.installed
        }

    val wantedSilencedCount: Int
        get() = (if (presetWanted) {
            targets.count {
                it.installed &&
                    it.state == CarrierQuietTargetState.Silenced
            }
        } else {
            0
        }) + custom.count {
            it.enabled && !it.restoreIncomplete && it.installed &&
                it.state == CarrierQuietTargetState.Silenced
        }

    /** Wanted components not read back as silenced, with the
     *  item each is stuck on, for the list under the circle.
     *  Key-role user-added rows name that reason first. */
    val failedItems: List<CarrierQuietFailedItem>
        get() = buildList {
            if (presetWanted) {
                targets.filter {
                    it.installed &&
                        it.state !=
                        CarrierQuietTargetState.SystemSkipped &&
                        it.state != CarrierQuietTargetState.Silenced
                }.forEach {
                    add(
                        CarrierQuietFailedItem(
                            name = it.note,
                            stuckReason = it.stuckReason,
                            state = it.state,
                        ),
                    )
                }
            }
            custom.filter {
                it.enabled && !it.restoreIncomplete && it.installed &&
                    it.state != CarrierQuietTargetState.Silenced
            }.forEach {
                add(
                    CarrierQuietFailedItem(
                        name = it.label,
                        stuckReason = when {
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
        }

    /** Circle 部分成功 wording: something wanted is read back
     *  partial or not silenced. Unknown alone is not partial;
     *  it just blocks 已静默 until a check reads it back. */
    val showPartial: Boolean
        get() = failedItems.any {
            it.state == CarrierQuietTargetState.Partial ||
                it.state == CarrierQuietTargetState.NotSilenced
        }

    /** 全部恢复 button up top: partial success or an unfinished
     *  restore must always be closable without scrolling to
     *  the bottom to hunt for 重新执行. */
    val showRestoreAll: Boolean
        get() = supported &&
            (showPartial || restoreIncomplete ||
                custom.any { it.restoreIncomplete }) &&
            (presetWanted || restoreIncomplete ||
                custom.any { it.restoreIncomplete })

    val customSilencedCount: Int
        get() = custom.count {
            it.installed &&
                it.state == CarrierQuietTargetState.Silenced
        }

    /** Banner only for a switched-on component it actually
     *  blocks: a switched-off row's unreadable key role
     *  changes nothing and must not raise the banner. */
    val keyRoleUnreadable: Boolean
        get() = custom.any {
            it.installed && it.enabled &&
                !it.restoreIncomplete && it.keyRole == null
        }

    /** A user-added component is on or mid-restore: the
     *  networking master switch must stay on for it too. */
    val anyCustomActive: Boolean
        get() = custom.any { it.enabled || it.restoreIncomplete }

    /**
     * A user-added component is switched on, installed, and read
     * back as not (fully) silenced: the page circle shows
     * 部分静默 for this. [allSilenced] already counts user-added
     * components, so this only picks the wording; Unknown (not
     * checked yet) is not partial, it just blocks 已静默 via
     * [allSilenced].
     */
    val customAttention: Boolean
        get() = custom.any {
            it.enabled && it.installed &&
                it.state != CarrierQuietTargetState.Silenced &&
                it.state != CarrierQuietTargetState.Unknown
        }

    val showChainOff: Boolean
        get() = supported && !enabled && !restoreIncomplete &&
            !anyCustomActive &&
            chainEnabled == true

    /** Something the user wants silenced is not silenced yet:
     *  offer 重新执行 directly. Preset components count while
     *  the master switch is on; a switched-on installed
     *  user-added component counts on its own, even with the
     *  master switch off or no preset component installed.
     *  System-skipped, uninstalled and key-role rows never
     *  count: the re-run would skip them, so offering the
     *  button for them alone would do nothing. */
    val showRerun: Boolean
        get() = quietRerunVisible(
            supported = supported,
            enabled = enabled,
            installedCount = targets.count { it.installed },
            silencedCount = targets.count {
                it.installed &&
                    it.state == CarrierQuietTargetState.Silenced
            },
            systemSkippedCount = targets.count {
                it.installed &&
                    it.state == CarrierQuietTargetState.SystemSkipped
            },
            customPendingCount = custom.count {
                it.enabled && !it.restoreIncomplete && it.installed &&
                    it.keyRole == false &&
                    it.state != CarrierQuietTargetState.Silenced &&
                    it.state !=
                    CarrierQuietTargetState.SystemSkipped &&
                    it.state !=
                    CarrierQuietTargetState.NotInstalled
            },
        )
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
 * Adds the confirmed package with its switch off. Re-validates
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
