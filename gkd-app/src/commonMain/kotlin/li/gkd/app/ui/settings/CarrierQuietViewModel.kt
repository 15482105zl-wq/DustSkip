package li.gkd.app.ui.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.dustan.skipread.quiet.QuietCustomReject
import kotlinx.coroutines.launch
import li.gkd.app.platform.readClipboardText
import li.gkd.app.ui.state.BaseViewModel

/** One-shot messages the page turns into toasts. */
enum class CarrierQuietMessage {
    TurnedOn,
    TurnedOff,
    Checked,
    Partial,
    RestoreIncomplete,
    Failed,
    NoComponent,
    Unsupported,
    ChainTurnedOff,
    CustomAdded,
    CustomDeleted,
    CustomTurnedOn,
    CustomTurnedOff,
    CustomTurnedOnUninstalled,
    CustomDeleteRestoreIncomplete,
}

class CarrierQuietViewModel : BaseViewModel() {
    val shizukuStatus: StateFlow<CallDndShizukuStatus>
        field = MutableStateFlow(callDndShizukuStatus())

    val snapshot: StateFlow<CarrierQuietUiSnapshot> =
        carrierQuietStateFlow()

    val busy: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /** Non-null while the not-ready dialog for this status is showing. */
    val notReadyDialog: StateFlow<CallDndShizukuStatus?>
        field = MutableStateFlow(null)

    val showFirstConfirm: StateFlow<Boolean>
        field = MutableStateFlow(false)

    // ---- User-added （自选） dialog state ----

    /** Add dialog open; [customInput] is its package-name draft. */
    val showCustomAdd: StateFlow<Boolean>
        field = MutableStateFlow(false)

    val customInput: StateFlow<String>
        field = MutableStateFlow("")

    /** Why the typed package cannot be added; shown in the
     *  dialog, cleared as soon as the input changes. */
    val customAddError: StateFlow<QuietCustomReject?>
        field = MutableStateFlow(null)

    /** Candidate that passed lookup, awaiting confirm. */
    val customCandidate: StateFlow<CarrierQuietCustomCandidate?>
        field = MutableStateFlow(null)

    /** Package awaiting its first-turn-on confirmation. */
    val customFirstConfirm: StateFlow<CarrierQuietCustomUi?>
        field = MutableStateFlow(null)

    /** Package awaiting delete confirmation. */
    val customDeleteConfirm: StateFlow<CarrierQuietCustomUi?>
        field = MutableStateFlow(null)

    init {
        carrierQuietRefreshInstalled()
    }

    fun refreshStatus() {
        shizukuStatus.value = callDndShizukuStatus()
        carrierQuietRefreshInstalled()
        liveCheck()
    }

    private var liveCheckRunning = false

    /**
     * Automatic read-back, once per process: the first check
     * after the app starts (or the phone reboots) reads the
     * real component state; after that the last result stays
     * on screen as-is — no periodic re-check, no checking line
     * flashing on page entry or poll. The manual 检查状态
     * button and every operation still read back for real, and
     * Shizuku dying still clears a stale 已静默 below.
     */
    private fun liveCheck() {
        if (busy.value || liveCheckRunning) return
        if (shizukuStatus.value != CallDndShizukuStatus.Ready) {
            // Cannot read the real state: a stale 已静默 from
            // before Shizuku died must not stay on screen. One
            // check attempt clears the read-back to 未检查.
            val stale = snapshot.value
            if (stale.supported &&
                (!stale.hasCheckResult ||
                    ((stale.displaySilenced ||
                        stale.chainEnabled == true) &&
                        (stale.anyInstalled ||
                            stale.custom.any { it.installed })))
            ) {
                liveCheckRunning = true
                scope.launch {
                    try {
                        carrierQuietCheck()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                    } finally {
                        liveCheckRunning = false
                        shizukuStatus.value =
                            callDndShizukuStatus()
                    }
                }
            }
            return
        }
        val current = snapshot.value
        if (!current.supported) return
        // Already checked in this process: keep showing the
        // last result, do not re-check on entry/poll.
        if (current.hasCheckResult) return
        if (!current.anyInstalled &&
            current.custom.none { it.installed } &&
            current.hasCheckResult
        ) {
            return
        }
        liveCheckRunning = true
        scope.launch {
            try {
                carrierQuietCheck()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Read-back failure keeps the last snapshot; the
                // next poll tries again.
            } finally {
                liveCheckRunning = false
                shizukuStatus.value = callDndShizukuStatus()
            }
        }
    }

    /** Suspending refresh for click decisions: the snapshot read
     *  right after is fresh, never the one a queued refresh had
     *  not replaced yet. */
    private suspend fun refreshStatusAwait() {
        shizukuStatus.value = callDndShizukuStatus()
        carrierQuietRefreshInstalledAwait()
    }

    /**
     * Runs a click decision after a suspending refresh. busy is
     * set before launching so a second tap cannot queue another
     * decision behind the refresh; it stays set while the action
     * the decision started runs (runAction clears it), and is
     * cleared here when the decision started no action.
     */
    private fun decideAfterRefresh(
        onMessage: (CarrierQuietMessage) -> Unit,
        decide: ((CarrierQuietMessage) -> Unit) -> Boolean,
    ) {
        if (busy.value) return
        busy.value = true
        scope.launch {
            var actionStarted = false
            try {
                refreshStatusAwait()
                actionStarted = decide(onMessage)
            } finally {
                if (!actionStarted) busy.value = false
            }
        }
    }

    fun dismissNotReadyDialog() {
        notReadyDialog.value = null
    }

    fun requestAuthorization(onDenied: () -> Unit) {
        scope.launch {
            val status = callDndRequestShizukuAuthorization()
            shizukuStatus.value = status
            if (status == CallDndShizukuStatus.NotAuthorized) onDenied()
        }
    }

    /** Master switch: on silences, off restores. */
    fun onToggleClick(onMessage: (CarrierQuietMessage) -> Unit) {
        decideAfterRefresh(onMessage) { message ->
            val current = snapshot.value
            when {
                !current.supported ->
                    message(CarrierQuietMessage.Unsupported)
                // Restore unfinished displays off, so tapping the
                // switch means turn back on (silence again, which
                // supersedes the unfinished restore). Turning off
                // again stays on the 再次关闭恢复 button. Routing
                // this tap to turnOff bricked the switch: restore
                // could not finish and on could not be reached
                // (boss device, 1.7.36).
                current.restoreIncomplete ->
                    if (!current.anyInstalled) {
                        // Nothing left to restore: tapping
                        // finishes the turn-off and writes the
                        // switch off instead of dead-ending.
                        return@decideAfterRefresh turnOff(message)
                    } else if (shizukuStatus.value ==
                        CallDndShizukuStatus.Ready
                    ) {
                        return@decideAfterRefresh turnOn(message)
                    } else if (shizukuStatus.value ==
                        CallDndShizukuStatus.Unsupported
                    ) {
                        message(CarrierQuietMessage.Unsupported)
                    } else {
                        notReadyDialog.value = shizukuStatus.value
                    }
                // 部分成功： circle tap retries only the
                // failed ones; 全部恢复 is its own button up
                // top. All silenced: circle tap turns off.
                current.enabled && current.wantedCount == 0 ->
                    // Everything individually switched off:
                    // the circle turns the master switch off.
                    return@decideAfterRefresh turnOff(message)
                current.enabled && !current.displaySilenced ->
                    return@decideAfterRefresh rerunAction(message)
                current.enabled ->
                    return@decideAfterRefresh turnOff(message)
                !current.anyInstalled ->
                    message(CarrierQuietMessage.NoComponent)
                shizukuStatus.value ==
                    CallDndShizukuStatus.Ready ->
                    if (current.firstConfirmSeen) {
                        return@decideAfterRefresh turnOn(message)
                    } else {
                        showFirstConfirm.value = true
                    }
                shizukuStatus.value ==
                    CallDndShizukuStatus.Unsupported ->
                    message(CarrierQuietMessage.Unsupported)
                else -> notReadyDialog.value = shizukuStatus.value
            }
            false
        }
    }

    fun confirmFirstTurnOn(onMessage: (CarrierQuietMessage) -> Unit) {
        showFirstConfirm.value = false
        carrierQuietMarkFirstConfirmSeen()
        turnOn(onMessage)
    }

    fun dismissFirstConfirm() {
        showFirstConfirm.value = false
    }

    /** Returns true when an action was started (busy stays set
     *  until runAction clears it). */
    private fun turnOn(
        onMessage: (CarrierQuietMessage) -> Unit,
    ): Boolean {
        runAction(
            action = { carrierQuietTurnOn() },
            success = CarrierQuietMessage.TurnedOn,
            onMessage = onMessage,
        )
        return true
    }

    private fun turnOff(
        onMessage: (CarrierQuietMessage) -> Unit,
    ): Boolean {
        // Always run, even with Shizuku not ready: the
        // controller persists the closing intent (restore
        // unfinished) so nothing re-silences when Shizuku
        // comes back, and 全部恢复 can finish it later.
        runAction(
            action = { carrierQuietTurnOff() },
            success = CarrierQuietMessage.TurnedOff,
            onMessage = onMessage,
            notReadyMessage =
                CarrierQuietMessage.RestoreIncomplete,
        )
        return true
    }

    /**
     * 重新执行: something switched on is not fully silenced yet.
     * Silences again directly; the original permission record is
     * kept. A switched-on installed user-added component is
     * enough on its own — no preset component installed, or the
     * master switch off, must not block its re-run.
     */
    fun rerun(onMessage: (CarrierQuietMessage) -> Unit) {
        decideAfterRefresh(onMessage) { message ->
            val current = snapshot.value
            when {
                !current.supported ->
                    message(CarrierQuietMessage.Unsupported)
                current.failedItems.isEmpty() -> Unit
                shizukuStatus.value ==
                    CallDndShizukuStatus.Ready ->
                    return@decideAfterRefresh rerunAction(message)
                shizukuStatus.value ==
                    CallDndShizukuStatus.Unsupported ->
                    message(CarrierQuietMessage.Unsupported)
                else -> notReadyDialog.value = shizukuStatus.value
            }
            false
        }
    }

    private fun rerunAction(
        onMessage: (CarrierQuietMessage) -> Unit,
    ): Boolean {
        if (shizukuStatus.value != CallDndShizukuStatus.Ready) {
            if (shizukuStatus.value ==
                CallDndShizukuStatus.Unsupported
            ) {
                onMessage(CarrierQuietMessage.Unsupported)
            } else {
                notReadyDialog.value = shizukuStatus.value
            }
            return false
        }
        runAction(
            action = { carrierQuietRerun() },
            success = CarrierQuietMessage.TurnedOn,
            onMessage = onMessage,
        )
        return true
    }

    /** 全部恢复 (button up top while 部分成功）: restore preset
     *  and every user-added component, master switch off. */
    fun restoreAll(onMessage: (CarrierQuietMessage) -> Unit) {
        decideAfterRefresh(onMessage) { message ->
            val current = snapshot.value
            when {
                !current.supported ->
                    message(CarrierQuietMessage.Unsupported)
                !current.enabled && !current.restoreIncomplete &&
                    current.targets.none { it.restoreIncomplete } &&
                    current.custom.none {
                        it.enabled || it.restoreIncomplete
                    } -> Unit
                else -> return@decideAfterRefresh turnOff(message)
            }
            false
        }
    }

    /**
     * 再次关闭恢复: the switch displays off but the last restore
     * was not confirmed complete. Runs the restore again with the
     * kept original-permission records.
     */
    fun retryRestore(onMessage: (CarrierQuietMessage) -> Unit) {
        decideAfterRefresh(onMessage) { message ->
            val current = snapshot.value
            when {
                !current.supported ->
                    message(CarrierQuietMessage.Unsupported)
                !current.restoreIncomplete &&
                    current.targets.none { it.restoreIncomplete } ->
                    Unit
                // Always run: with Shizuku not ready the
                // closing intent stays persisted and the
                // not-ready dialog explains what is missing.
                else -> return@decideAfterRefresh turnOff(message)
            }
            false
        }
    }

    /**
     * One known component's own switch. Off restores only it;
     * on silences only it again while the master switch is on.
     * An unfinished own restore retries the restore first.
     * While the master switch is off, turning one on goes
     * through the master switch (it governs everything).
     */
    fun onPresetToggle(
        item: CarrierQuietTargetUi,
        onMessage: (CarrierQuietMessage) -> Unit,
    ) {
        if (busy.value) return
        val current = snapshot.value
        if (!current.supported) {
            onMessage(CarrierQuietMessage.Unsupported)
            return
        }
        when {
            item.restoreIncomplete ->
                setPresetEnabled(item, false, onMessage)
            item.enabled ->
                setPresetEnabled(item, false, onMessage)
            !current.enabled -> onToggleClick(onMessage)
            else -> setPresetEnabled(item, true, onMessage)
        }
    }

    private fun setPresetEnabled(
        item: CarrierQuietTargetUi,
        enabled: Boolean,
        onMessage: (CarrierQuietMessage) -> Unit,
    ) {
        // Opening needs Shizuku ready; closing always runs so
        // the intent persists even when it is not.
        if (enabled &&
            callDndShizukuStatus() != CallDndShizukuStatus.Ready
        ) {
            shizukuStatus.value = callDndShizukuStatus()
            notReadyDialog.value = shizukuStatus.value
            return
        }
        runAction(
            action = {
                carrierQuietSetPresetEnabled(
                    item.packageName, enabled,
                )
            },
            success = if (enabled) {
                CarrierQuietMessage.CustomTurnedOn
            } else {
                CarrierQuietMessage.CustomTurnedOff
            },
            onMessage = onMessage,
            notReadyMessage =
                CarrierQuietMessage.RestoreIncomplete,
        )
    }

    fun check(onMessage: (CarrierQuietMessage) -> Unit) {
        decideAfterRefresh(onMessage) { message ->
            val current = snapshot.value
            when {
                !current.supported ->
                    message(CarrierQuietMessage.Unsupported)
                !current.anyInstalled &&
                    current.custom.none { it.installed } ->
                    message(CarrierQuietMessage.NoComponent)
                shizukuStatus.value ==
                    CallDndShizukuStatus.Ready -> {
                    runAction(
                        action = { carrierQuietCheck() },
                        success = CarrierQuietMessage.Checked,
                        onMessage = message,
                    )
                    return@decideAfterRefresh true
                }
                shizukuStatus.value ==
                    CallDndShizukuStatus.Unsupported ->
                    message(CarrierQuietMessage.Unsupported)
                else -> notReadyDialog.value = shizukuStatus.value
            }
            false
        }
    }

    /**
     * 关闭联网限制总开关： only offered after a completed
     * restore while the master switch is still on. The page
     * confirms first, with the other-programs explanation.
     */
    fun chainOff(onMessage: (CarrierQuietMessage) -> Unit) {
        decideAfterRefresh(onMessage) { message ->
            val current = snapshot.value
            when {
                !current.supported ->
                    message(CarrierQuietMessage.Unsupported)
                !current.showChainOff -> Unit
                shizukuStatus.value ==
                    CallDndShizukuStatus.Ready -> {
                    runAction(
                        action = { carrierQuietChainOff() },
                        success = CarrierQuietMessage.ChainTurnedOff,
                        onMessage = message,
                    )
                    return@decideAfterRefresh true
                }
                shizukuStatus.value ==
                    CallDndShizukuStatus.Unsupported ->
                    message(CarrierQuietMessage.Unsupported)
                else -> notReadyDialog.value = shizukuStatus.value
            }
            false
        }
    }

    // ---- User-added （自选） actions ----

    fun openCustomAdd() {
        customInput.value = ""
        customAddError.value = null
        showCustomAdd.value = true
    }

    fun dismissCustomAdd() {
        showCustomAdd.value = false
        customAddError.value = null
    }

    fun onCustomInputChange(value: String) {
        customInput.value = value
        customAddError.value = null
    }

    /** Paste only fills the input; it never adds by itself. */
    fun pasteCustomInput() {
        val text = readClipboardText()?.trim().orEmpty()
        if (text.isNotEmpty()) {
            customInput.value = text
            customAddError.value = null
        }
    }

    /** 核对： validate the typed package and show the confirm
     *  dialog, or the reason in the add dialog. */
    fun lookupCustom() {
        if (busy.value) return
        val input = customInput.value.trim()
        busy.value = true
        scope.launch {
            try {
                when (val result = carrierQuietLookupCustom(input)) {
                    is CarrierQuietCustomLookup.Found -> {
                        showCustomAdd.value = false
                        customAddError.value = null
                        customCandidate.value = result.candidate
                    }
                    is CarrierQuietCustomLookup.Rejected ->
                        customAddError.value = result.reason
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                customAddError.value = QuietCustomReject.Unreadable
            } finally {
                busy.value = false
            }
        }
    }

    fun dismissCustomCandidate() {
        customCandidate.value = null
    }

    /** Confirm-add: the entry lands with its switch off. */
    fun confirmAddCustom(onMessage: (CarrierQuietMessage) -> Unit) {
        val candidate = customCandidate.value ?: return
        if (busy.value) return
        busy.value = true
        scope.launch {
            try {
                val reject = carrierQuietAddCustom(candidate.packageName)
                if (reject == null) {
                    customCandidate.value = null
                    // Master switch on: the new component joins
                    // silenced right away (retry-failed pass;
                    // it is the unknown one).
                    if (snapshot.value.enabled &&
                        callDndShizukuStatus() ==
                        CallDndShizukuStatus.Ready
                    ) {
                        val result = carrierQuietRerun()
                        onMessage(
                            if (result.success) {
                                CarrierQuietMessage.CustomTurnedOn
                            } else {
                                CarrierQuietMessage.Partial
                            },
                        )
                    } else if (snapshot.value.enabled) {
                        // Joined the master switch but Shizuku
                        // is not ready: not silenced yet, the
                        // row and 重新执行 say so.
                        onMessage(CarrierQuietMessage.Partial)
                    } else {
                        onMessage(CarrierQuietMessage.CustomAdded)
                    }
                } else {
                    customCandidate.value = null
                    customAddError.value = reject
                    showCustomAdd.value = true
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onMessage(CarrierQuietMessage.Failed)
            } finally {
                busy.value = false
                refreshStatus()
            }
        }
    }

    /**
     * One user-added component's switch. First turn-on asks for
     * confirmation first; turning off (or retrying an unfinished
     * restore) restores directly. Uninstalled rows toggle intent
     * without Shizuku.
     */
    fun onCustomToggle(
        item: CarrierQuietCustomUi,
        onMessage: (CarrierQuietMessage) -> Unit,
    ) {
        if (busy.value) return
        val current = snapshot.value
        if (!current.supported) {
            onMessage(CarrierQuietMessage.Unsupported)
            return
        }
        when {
            // Restore-unfinished displays off; tapping the
            // switch retries the restore first (the row hint
            // says so). Tap again after it completes to turn
            // it back on.
            item.restoreIncomplete ->
                setCustomEnabled(item, false, onMessage)
            item.enabled ->
                setCustomEnabled(item, false, onMessage)
            // Master switch governs everything: turning one
            // on while it is off turns the master switch on
            // (confirm dialog lists every component).
            !current.enabled ->
                onToggleClick(onMessage)
            !item.firstConfirmSeen ->
                customFirstConfirm.value = item
            else -> setCustomEnabled(item, true, onMessage)
        }
    }

    fun dismissCustomFirstConfirm() {
        customFirstConfirm.value = null
    }

    fun confirmCustomFirstTurnOn(
        onMessage: (CarrierQuietMessage) -> Unit,
    ) {
        val item = customFirstConfirm.value ?: return
        customFirstConfirm.value = null
        setCustomEnabled(item, true, onMessage)
    }

    private fun setCustomEnabled(
        item: CarrierQuietCustomUi,
        enabled: Boolean,
        onMessage: (CarrierQuietMessage) -> Unit,
    ) {
        // Opening an installed component needs Shizuku ready;
        // closing always runs so the intent persists even
        // when it is not. Uninstalled intent toggles need
        // neither.
        if (enabled && item.installed &&
            callDndShizukuStatus() != CallDndShizukuStatus.Ready
        ) {
            shizukuStatus.value = callDndShizukuStatus()
            notReadyDialog.value = shizukuStatus.value
            return
        }
        runAction(
            action = {
                carrierQuietSetCustomEnabled(item.packageName, enabled)
            },
            notReadyMessage =
                CarrierQuietMessage.RestoreIncomplete,
            success = when {
                !enabled -> CarrierQuietMessage.CustomTurnedOff
                !item.installed ->
                    CarrierQuietMessage.CustomTurnedOnUninstalled
                else -> CarrierQuietMessage.CustomTurnedOn
            },
            onMessage = onMessage,
        )
    }

    fun requestDeleteCustom(item: CarrierQuietCustomUi) {
        customDeleteConfirm.value = item
    }

    fun dismissDeleteCustom() {
        customDeleteConfirm.value = null
    }

    /** Delete restores first when still silenced; the controller
     *  keeps the entry when the restore cannot complete. */
    fun confirmDeleteCustom(
        onMessage: (CarrierQuietMessage) -> Unit,
    ) {
        val item = customDeleteConfirm.value ?: return
        customDeleteConfirm.value = null
        // Always run: with Shizuku not ready the controller
        // persists the restore-unfinished intent and keeps
        // the row, instead of dropping the delete wish.
        runAction(
            action = { carrierQuietDeleteCustom(item.packageName) },
            success = CarrierQuietMessage.CustomDeleted,
            notReadyMessage =
                CarrierQuietMessage.RestoreIncomplete,
            onMessage = { message ->
                onMessage(
                    if (message ==
                        CarrierQuietMessage.RestoreIncomplete
                    ) {
                        CarrierQuietMessage
                            .CustomDeleteRestoreIncomplete
                    } else {
                        message
                    },
                )
            },
        )
    }

    private fun runAction(
        action: suspend () -> CarrierQuietActionResult,
        success: CarrierQuietMessage,
        onMessage: (CarrierQuietMessage) -> Unit,
        notReadyMessage: CarrierQuietMessage =
            CarrierQuietMessage.Failed,
    ) {
        busy.value = true
        scope.launch {
            try {
                val result = action()
                onMessage(
                    when {
                        // 命令成功但还有没静默住的，不弹假成功。
                        result.success &&
                            snapshot.value.failedItems.isNotEmpty() ->
                            CarrierQuietMessage.Partial
                        result.success -> success
                        result.error ==
                            CarrierQuietActionError.NoComponent ->
                            CarrierQuietMessage.NoComponent
                        result.error ==
                            CarrierQuietActionError.Unsupported ->
                            CarrierQuietMessage.Unsupported
                        result.error ==
                            CarrierQuietActionError.ShizukuNotReady -> {
                            notReadyDialog.value = callDndShizukuStatus()
                            notReadyMessage
                        }
                        result.error ==
                            CarrierQuietActionError.RestoreIncomplete ->
                            CarrierQuietMessage.RestoreIncomplete
                        snapshot.value.attention ->
                            CarrierQuietMessage.Partial
                        else -> CarrierQuietMessage.Failed
                    },
                )
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onMessage(CarrierQuietMessage.Failed)
            } finally {
                busy.value = false
                refreshStatus()
            }
        }
    }
}
