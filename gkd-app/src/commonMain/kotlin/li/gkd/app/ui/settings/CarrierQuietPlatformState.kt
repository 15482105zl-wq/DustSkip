package li.gkd.app.ui.settings

import com.dustan.skipread.quiet.quietRerunVisible
import kotlinx.coroutines.flow.StateFlow

/** Real state of one known carrier component, as last read back. */
enum class CarrierQuietTargetState {
    /** Not installed, or uninstalled. */
    NotInstalled,
    Silenced,
    Partial,
    NotSilenced,
    Unknown,
}

data class CarrierQuietTargetUi(
    val packageName: String,
    /** Config note, e.g. 移动/电信组件. */
    val note: String,
    val installed: Boolean,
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

    val allSilenced: Boolean
        get() = anyInstalled &&
            targets.filter { it.installed }
                .all { it.state == CarrierQuietTargetState.Silenced }

    /** Switch on but not fully silenced: offer 重新执行 directly. */
    val showRerun: Boolean
        get() = quietRerunVisible(
            supported = supported,
            enabled = enabled,
            installedCount = targets.count { it.installed },
            silencedCount = targets.count {
                it.installed &&
                    it.state == CarrierQuietTargetState.Silenced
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
