package li.gkd.app.ui.settings

import com.dustan.skipread.quiet.QuietGroup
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
)

data class CarrierQuietUiSnapshot(
    /** Android 13+ only; below that this feature alone is disabled. */
    val supported: Boolean = true,
    /** The master switch as the user left it. */
    val enabled: Boolean = false,
    val targets: List<CarrierQuietTargetUi> = emptyList(),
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
    val anyInstalled: Boolean get() = targets.any { it.installed }

    /** At least one installed component can actually be silenced
     *  (system-identity components are always skipped). */
    val anyExecutableInstalled: Boolean
        get() = targets.any {
            it.installed &&
                it.state != CarrierQuietTargetState.SystemSkipped
        }

    /** Every executable installed component is silenced.
     *  System-identity components are skipped and never counted,
     *  so silenced + skipped still reads as all silenced, while
     *  skipped-only never does. A newly added component that is
     *  not silenced yet makes this false again after an update. */
    val allSilenced: Boolean
        get() = anyExecutableInstalled &&
            targets.filter {
                it.installed &&
                    it.state != CarrierQuietTargetState.SystemSkipped
            }.all { it.state == CarrierQuietTargetState.Silenced }

    /** Switch on but an executable component is not silenced yet:
     *  offer 重新执行 directly. Skipped-only devices get no button. */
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
        )
}

enum class CarrierQuietActionError {
    None,
    Unsupported,
    ShizukuNotReady,
    NoComponent,
    CommandFailed,
}

data class CarrierQuietActionResult(
    val success: Boolean,
    val error: CarrierQuietActionError = CarrierQuietActionError.None,
)

/** Live snapshot; the home row and the feature page share it. */
expect fun carrierQuietStateFlow(): StateFlow<CarrierQuietUiSnapshot>

/** Re-reads installed components; does not run system commands. */
expect fun carrierQuietRefreshInstalled()

/** Turns the master switch on and silences installed components. */
expect suspend fun carrierQuietTurnOn(): CarrierQuietActionResult

/**
 * Silences again while the switch is already on (重新执行), without
 * toggling off first and without overwriting the original
 * permission record.
 */
expect suspend fun carrierQuietRerun(): CarrierQuietActionResult

/** Turns the master switch off and restores. */
expect suspend fun carrierQuietTurnOff(): CarrierQuietActionResult

/** Reads the real state back without changing anything. */
expect suspend fun carrierQuietCheck(): CarrierQuietActionResult

expect fun carrierQuietMarkFirstConfirmSeen()
