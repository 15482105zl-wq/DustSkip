package com.dustan.skipread.quiet

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import li.gkd.app.app
import li.gkd.app.backup.QuietBackup
import li.gkd.app.calldnd.CallDndShizukuClient
import li.gkd.app.resources.*
import li.gkd.app.ui.settings.CallDndShizukuStatus
import li.gkd.app.ui.settings.CarrierQuietActionError
import li.gkd.app.ui.settings.CarrierQuietActionResult
import li.gkd.app.ui.settings.CarrierQuietTargetState
import li.gkd.app.ui.settings.CarrierQuietTargetUi
import li.gkd.app.ui.settings.CarrierQuietUiSnapshot
import li.gkd.app.util.ToastUtils
import rikka.shizuku.Shizuku

/**
 * Carrier-quiet controller: the fourth, independent feature.
 *
 * Rules that must not be weakened:
 * - Only the config-listed carrier packages are ever touched, and
 *   the command service re-checks that list in the privileged process.
 * - A listed package running under a system identity (system/phone
 *   shared UID or a system-range appId) is skipped entirely: no
 *   command is sent for it and it never counts as silenced.
 * - Status shown to the user comes from reading the real state back;
 *   when a re-run cannot finish, attention is set and nothing claims
 *   已静默.
 * - Android 13+ only; below that this feature alone is disabled and
 *   the other three features are untouched.
 * - Every entry point is guarded so a failure here cannot crash
 *   startup or affect the other features.
 */
object CarrierQuietController {
    private const val CONFIG_ASSET = "carrier_quiet_targets.json"
    private const val PREFS = "carrier_quiet"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_ATTENTION = "attention"

    /** User asked to turn off but the restore is not confirmed
     *  complete yet. See QuietSwitchState. */
    private const val KEY_RESTORE_INCOMPLETE = "restore_incomplete"
    private const val KEY_FIRST_CONFIRM = "first_confirm_seen"

    /** Re-run polling after reboot: Shizuku is usually not up yet when
     *  the app process starts, so wait for it instead of giving up. */
    private const val RERUN_POLL_MILLIS = 30_000L
    private const val RERUN_MAX_POLLS = 60

    private val mutex = Mutex()

    /** Merges binder-received and polling auto re-runs. */
    private val autoRerunGate = QuietRerunGate()
    private val binderListenerRegistered = AtomicBoolean(false)
    private val permissionListenerRegistered = AtomicBoolean(false)

    /** Parsed config targets; only a successful non-empty parse
     *  is cached, a failed read is retried on the next call. */
    private val targetsCache = QuietTargetsCache()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshGate = QuietRefreshGate(mutex, scope)

    val snapshot: StateFlow<CarrierQuietUiSnapshot>
        field = MutableStateFlow(CarrierQuietUiSnapshot())

    private val prefs
        get() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun supported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    private fun enabled(): Boolean = prefs.getBoolean(KEY_ENABLED, false)

    private fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, value).commit()
    }

    private fun setAttention(value: Boolean) {
        prefs.edit().putBoolean(KEY_ATTENTION, value).commit()
    }

    private fun restoreIncomplete(): Boolean =
        prefs.getBoolean(KEY_RESTORE_INCOMPLETE, false)

    private fun setRestoreIncomplete(value: Boolean) {
        prefs.edit().putBoolean(KEY_RESTORE_INCOMPLETE, value).commit()
    }

    /** First-install time marker per component, so a record left
     *  over from before an uninstall+reinstall is dropped instead
     *  of granting the new install permissions it never had. */
    private fun installMarkerKey(packageName: String): String =
        "install_time_$packageName"

    private fun switchState(): QuietSwitchState = QuietSwitchState(
        enabled = enabled(),
        restoreIncomplete = restoreIncomplete(),
    )

    /** Switch as displayed; off while a restore is unfinished. */
    private fun displayEnabled(): Boolean =
        switchState().displayEnabled

    /** Automatic re-silence gate: never while the user wants off. */
    private fun shouldAutoSilence(): Boolean =
        switchState().shouldAutoSilence

    fun markFirstConfirmSeen() {
        prefs.edit().putBoolean(KEY_FIRST_CONFIRM, true).commit()
        refreshInstalled()
    }

    /** Backup section state: the switch only. Original-permission
     *  records stay on this phone and are never backed up. */
    fun backupState(): QuietBackup.State =
        QuietBackup.State(enabled = displayEnabled())

    /**
     * Restores the backup section: the switch only. Permission
     * records are never imported (legacy backups carrying them are
     * decoded with the records already dropped), so the first
     * silence on this phone always reads and records this phone's
     * real granted permissions. A restored switch that is on
     * re-runs the silence through the same merged auto re-run path
     * as a Shizuku start; a switch restored off runs the real
     * restore first when this phone is still restricted, and only
     * reports off once the read-back confirms it.
     *
     * The state writes run inside the operation mutex, strictly
     * serialized with a turn-off restore already in flight: the
     * switch is written first, then the snapshot is refreshed.
     * This fire-and-forget form returns before the writes land;
     * backup import uses [restoreBackupStateAndAwait] instead so
     * it only reports success after the restore is persisted.
     */
    fun restoreBackupState(state: QuietBackup.State) {
        scope.launch { restoreBackupStateAndAwait(state) }
    }

    /**
     * Same restore, suspending until the switch write (and, for a
     * restored-off switch that still has restrictions to lift,
     * the real restore) has finished. Returns false when the
     * restore could not complete, so the caller reports a partial
     * restore instead of success.
     */
    suspend fun restoreBackupStateAndAwait(state: QuietBackup.State): Boolean {
            var needsRestore = false
            var completed = true
            runCatching {
                mutex.withLock {
                    if (!state.enabled) {
                        // A backup that says off is not off until
                        // the restrictions on this phone are truly
                        // lifted. When a silence is in place (or a
                        // restore is unfinished, or records exist),
                        // mark the restore unfinished and run the
                        // real restore below; never write the
                        // switch off first and report 关 while the
                        // components are still restricted.
                        needsRestore = quietBackupOffNeedsRestore(
                            wasEnabled = enabled(),
                            restoreIncomplete = restoreIncomplete(),
                            hasPermissionRecords =
                                SharedPrefsRecords(app)
                                    .hasAnyRecord(
                                        QuietValidator
                                            .TARGET_PACKAGES,
                                    ),
                        )
                        if (needsRestore) {
                            setRestoreIncomplete(true)
                            setAttention(true)
                            refreshInstalledLocked(
                                keepReport = true,
                            )
                        } else {
                            setEnabled(false)
                            refreshInstalledLocked()
                        }
                        return@withLock
                    }
                    setEnabled(state.enabled)
                    if (state.enabled) {
                        // A restored on-switch supersedes an
                        // unfinished restore on this phone.
                        setRestoreIncomplete(false)
                        // The user had this on where the backup
                        // was made; do not make them pass the
                        // first-time confirmation again.
                        prefs.edit()
                            .putBoolean(KEY_FIRST_CONFIRM, true)
                            .commit()
                        refreshInstalledLocked()
                        if (!supported() ||
                            !snapshot.value.anyExecutableInstalled ||
                            CallDndShizukuClient.status() !=
                            CallDndShizukuStatus.Ready
                        ) {
                            // Switch is on but cannot be made real
                            // yet: say so instead of showing 已静默.
                            // The binder and permission listeners
                            // re-run as soon as Shizuku is ready.
                            setAttention(true)
                            refreshInstalledLocked(keepReport = true)
                        }
                    }
                }
            }.onFailure { completed = false }
            if (state.enabled) {
                requestAutoRerun()
            } else if (needsRestore) {
                // Outside the mutex: runOperation takes it itself.
                // If Shizuku is not ready the restore stays marked
                // unfinished with the 再次关闭恢复 entry, instead
                // of pretending the switch is already off.
                completed =
                    runCatching { turnOff() }.getOrNull()?.success == true
            }
            return completed
    }

    /**
     * Called beside CallDndController.initialize() at app start. When
     * the switch was left on, re-run the silence as soon as DustSkip is
     * running and Shizuku is ready; if that never happens, prompt and
     * show the real (not silenced) state.
     */
    fun initialize() {
        runCatching {
            registerBinderListener()
            registerPermissionListener()
            scope.launch {
                runCatching {
                    mutex.withLock { refreshInstalledLocked() }
                    if (!supported() || !shouldAutoSilence()) {
                        return@runCatching
                    }
                    if (!snapshot.value.anyExecutableInstalled) {
                        return@runCatching
                    }
                    rerunWhenReady()
                }
            }
        }
    }

    /**
     * Shizuku starting is the moment a left-on switch can be made
     * real again, whenever that happens — not only inside the
     * 30-minute polling window after reboot. Registered once per
     * process; the callback itself checks the switch, so turning
     * the switch on later is covered too. A failure to register
     * must never affect startup or the other features.
     */
    private fun registerBinderListener() {
        if (!binderListenerRegistered.compareAndSet(false, true)) return
        runCatching {
            Shizuku.addBinderReceivedListener {
                requestAutoRerun()
            }
        }.onFailure {
            binderListenerRegistered.set(false)
        }
    }

    /**
     * Shizuku authorization granted is the other moment a left-on
     * switch can be made real: the binder may have been up for a
     * while with permission missing. Registered once per process;
     * only a grant while the switch is on triggers the merged auto
     * re-run, and a failure to register must never affect startup
     * or the other features.
     */
    private fun registerPermissionListener() {
        if (!permissionListenerRegistered.compareAndSet(false, true)) {
            return
        }
        runCatching {
            Shizuku.addRequestPermissionResultListener { _, grantResult ->
                if (grantResult ==
                    PackageManager.PERMISSION_GRANTED &&
                    shouldAutoSilence()
                ) {
                    requestAutoRerun()
                }
            }
        }.onFailure {
            permissionListenerRegistered.set(false)
        }
    }

    /**
     * Automatic re-silence after Shizuku comes up. Binder events and
     * the reboot polling funnel through here and the gate merges
     * duplicates, so the silence never runs twice at once. When
     * Shizuku is up but not authorized yet, stay quiet: the page
     * shows the real status and the 重新执行 button, and nothing
     * here claims 已静默.
     */
    private fun requestAutoRerun() {
        // The user asked to turn off (restore unfinished) or the
        // switch is off: never re-silence automatically.
        if (!supported() || !shouldAutoSilence()) return
        if (!autoRerunGate.tryAcquire()) return
        scope.launch {
            try {
                runCatching {
                    if (!supported() || !shouldAutoSilence()) {
                        return@runCatching
                    }
                    // Installed refresh and the Shizuku status
                    // check happen inside runOperation, under the
                    // same mutex as every other operation. Stay
                    // quiet when Shizuku is not ready or no
                    // component is installed; only a real command
                    // failure prompts.
                    val result = runOperation(
                        Operation.Silence, fromRerun = true,
                    )
                    if (!result.success &&
                        result.error ==
                        CarrierQuietActionError.CommandFailed
                    ) {
                        promptRerunFailed()
                    }
                }
            } finally {
                autoRerunGate.release()
            }
        }
    }

    private suspend fun rerunWhenReady() {
        repeat(RERUN_MAX_POLLS) { attempt ->
            // The user turned the switch off meanwhile (or a
            // restore is unfinished): stop, never re-silence.
            if (!shouldAutoSilence()) return
            val status = mutex.withLock {
                CallDndShizukuClient.status()
            }
            when (status) {
                CallDndShizukuStatus.Ready -> {
                    // Same merged path as the binder listener; if a
                    // binder-triggered run is already going, this
                    // polling trigger is dropped, not queued.
                    requestAutoRerun()
                    return
                }
                CallDndShizukuStatus.NotInstalled,
                CallDndShizukuStatus.TooOld,
                CallDndShizukuStatus.Unsupported -> {
                    mutex.withLock {
                        setAttention(true)
                        refreshInstalledLocked(keepReport = true)
                    }
                    promptRerunFailed()
                    return
                }
                else -> Unit
            }
            if (attempt < RERUN_MAX_POLLS - 1) delay(RERUN_POLL_MILLIS)
        }
        if (!shouldAutoSilence()) return
        mutex.withLock {
            setAttention(true)
            refreshInstalledLocked(keepReport = true)
        }
        promptRerunFailed()
    }

    private fun promptRerunFailed() {
        runCatching {
            ToastUtils.show(
                Res.string.carrier_quiet_rerun_failed.getSync(),
            )
        }
    }

    private enum class Operation { Silence, Restore, Check, ChainOff }

    suspend fun turnOn(): CarrierQuietActionResult =
        runOperation(Operation.Silence)

    /**
     * Manual 重新执行 while the switch is already on: silence again
     * directly, no off/on toggle. The engine records original
     * permissions with putIfAbsent, so this never overwrites the
     * record taken before the first silence.
     */
    suspend fun rerun(): CarrierQuietActionResult =
        runOperation(Operation.Silence)

    suspend fun turnOff(): CarrierQuietActionResult =
        runOperation(Operation.Restore)

    suspend fun check(): CarrierQuietActionResult =
        runOperation(Operation.Check)

    /**
     * Explicit 关闭联网限制总开关， only after a completed
     * restore. Turning the silence off never calls this.
     */
    suspend fun chainOff(): CarrierQuietActionResult =
        runOperation(Operation.ChainOff)

    private suspend fun runOperation(
        operation: Operation,
        fromRerun: Boolean = false,
    ): CarrierQuietActionResult = mutex.withLock {
        runCatching {
            if (!supported()) {
                refreshInstalledLocked()
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.Unsupported,
                )
            }
            // Automatic re-silence race: the trigger was queued
            // while the switch was on, but the user has since
            // turned it off (or a restore is unfinished). Re-check
            // inside the mutex, after any turn-off ahead of us has
            // finished, and drop the stale trigger instead of
            // re-silencing a just-restored phone.
            if (fromRerun &&
                !quietAutoRerunStillWanted(switchState())
            ) {
                refreshInstalledLocked(keepReport = true)
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.Cancelled,
                )
            }
            // ChainOff is only for a completed restore: never
            // while silenced or while a restore is unfinished.
            if (operation == Operation.ChainOff &&
                (displayEnabled() || restoreIncomplete())
            ) {
                refreshInstalledLocked(keepReport = true)
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.CommandFailed,
                )
            }
            // Installed refresh and the Shizuku status check run
            // under the same mutex as the operation itself, so a
            // page poll can never interleave with commands.
            refreshInstalledLocked(keepReport = true)
            val installed = installedApps()
            val anyExecutable =
                installed.any { !it.systemIdentity }
            if (operation == Operation.Restore && !anyExecutable) {
                // Every component was uninstalled (or only
                // system-skipped ones remain, which were never
                // restricted): nothing is left to restore, so the
                // switch can always be turned off, with or
                // without Shizuku. Records of absent components
                // were already dropped by the refresh above.
                setEnabled(false)
                setRestoreIncomplete(false)
                setAttention(false)
                refreshInstalledLocked()
                return@withLock CarrierQuietActionResult(true)
            }
            // Check and ChainOff still run with no component left:
            // the chain3 master-switch state must stay readable
            // (and closable) after every component is deleted.
            if (installed.isEmpty() &&
                operation == Operation.Silence
            ) {
                refreshInstalledLocked()
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.NoComponent,
                )
            }
            if (CallDndShizukuClient.status() != CallDndShizukuStatus.Ready) {
                // Shizuku not ready: behavior unchanged. In
                // particular a first turn-off does not mark the
                // restore unfinished and the switch stays on; an
                // already unfinished restore simply stays so.
                if (operation == Operation.Silence) setAttention(true)
                refreshInstalledLocked(keepReport = true)
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.ShizukuNotReady,
                )
            }

            // Persist the user's switch intent before running
            // commands, so a reboot mid-operation still knows what
            // was asked. Turning on writes the switch on. Turning
            // off does NOT write the switch off yet: it marks the
            // restore unfinished (switch displays off, nothing
            // re-silences automatically, records are kept) and the
            // switch is only written off once the read-back below
            // confirms everything is restored.
            when (operation) {
                Operation.Silence -> {
                    setEnabled(true)
                    setRestoreIncomplete(false)
                }
                Operation.Restore -> setRestoreIncomplete(true)
                Operation.Check, Operation.ChainOff -> Unit
            }
            refreshInstalledLocked(keepReport = true)

            val logLines = mutableListOf<String>()
            val report = try {
                CallDndShizukuClient.withCommandService(
                    log = { logLines += it },
                ) { session ->
                    val executor = CommandExecutor { command ->
                        val mapped = QuietValidator.operationFor(command)
                        if (mapped == null) {
                            CommandResult(
                                -1, "",
                                "命令不在允许范围内，已拒绝执行",
                            )
                        } else {
                            val result = session.execute(
                                mapped.first, 0, mapped.second,
                            )
                            CommandResult(
                                result.exitCode, result.stdout, result.stderr,
                            )
                        }
                    }
                    val engine = QuietEngine(
                        executor, SharedPrefsRecords(app),
                    )
                    when (operation) {
                        Operation.Silence -> engine.silence(installed)
                        Operation.Restore -> engine.restore(installed)
                        Operation.Check -> engine.check(installed)
                        Operation.ChainOff -> engine.chainOff(installed)
                    }
                }
            } catch (error: Exception) {
                if (operation == Operation.Silence ||
                    operation == Operation.Restore
                ) {
                    setAttention(true)
                }
                if (operation == Operation.Restore) {
                    setRestoreIncomplete(true)
                }
                refreshInstalledLocked(keepReport = true)
                return@withLock CarrierQuietActionResult(
                    false,
                    if (operation == Operation.Restore) {
                        CarrierQuietActionError.RestoreIncomplete
                    } else {
                        CarrierQuietActionError.CommandFailed
                    },
                )
            }

            // System-identity components are skipped and never
            // counted: success is judged on executable components
            // only, including ones added by an app update.
            val executableStates =
                report.states.filter { !it.systemSkipped }
            val success = report.failedSteps == 0 &&
                when (operation) {
                    Operation.Silence ->
                        report.chainEnabled == true &&
                            executableStates.isNotEmpty() &&
                            executableStates.all {
                                quietStatus(it) == QuietStatus.SILENCED
                            }
                    Operation.Restore ->
                        executableStates.all {
                            it.networking == NetworkingState.ALLOW &&
                                it.stopped == false
                        }
                    Operation.Check -> true
                    Operation.ChainOff ->
                        report.chainEnabled == false
                }
            // Only a restore confirmed complete by the read-back
            // writes the switch off. Anything less keeps the
            // switch displaying off with the restore unfinished:
            // records stay, attention is set, the user is told
            // 未完全恢复，请再点一次关闭, and no automatic path
            // re-silences meanwhile.
            if (operation == Operation.Restore) {
                if (success) {
                    setEnabled(false)
                    setRestoreIncomplete(false)
                } else {
                    setRestoreIncomplete(true)
                    setAttention(true)
                }
            }
            applyReport(report, operation)
            if (fromRerun && !success) setAttention(true)
            CarrierQuietActionResult(
                success,
                when {
                    success -> CarrierQuietActionError.None
                    operation == Operation.Restore ->
                        CarrierQuietActionError.RestoreIncomplete
                    else -> CarrierQuietActionError.CommandFailed
                },
            )
        }.getOrElse {
            CarrierQuietActionResult(
                false, CarrierQuietActionError.CommandFailed,
            )
        }
    }

    private fun applyReport(report: OperationReport, operation: Operation) {
        val statesByPackage = report.states.associateBy { it.packageName }
        val targets = targetUis().map { ui ->
            val state = statesByPackage[ui.packageName]
            if (!ui.installed || state == null) {
                ui
            } else if (state.systemSkipped) {
                ui.copy(
                    state = CarrierQuietTargetState.SystemSkipped,
                    detail = "系统身份，已跳过，不做任何处理",
                )
            } else {
                ui.copy(
                    state = when (quietStatus(state)) {
                        QuietStatus.SILENCED ->
                            CarrierQuietTargetState.Silenced
                        QuietStatus.PARTIAL ->
                            CarrierQuietTargetState.Partial
                        QuietStatus.NOT_SILENCED ->
                            CarrierQuietTargetState.NotSilenced
                        QuietStatus.UNKNOWN ->
                            CarrierQuietTargetState.Unknown
                    },
                    detail = buildString {
                        appendLine(state.networkingDetail)
                        for (permission in state.permissions) {
                            val name =
                                QuietPermissions.displayName(permission.permission)
                            val value = when {
                                !permission.requested -> "未申请"
                                permission.granted == null -> "读不到"
                                permission.granted -> "已授予"
                                else -> "未授予"
                            }
                            appendLine("$name：$value")
                        }
                        appendLine(state.processDetail)
                        append(
                            when (state.stopped) {
                                true -> "强制停止：是"
                                false -> "强制停止：否"
                                null -> "强制停止：读不到"
                            },
                        )
                    },
                )
            }
        }
        val counts = quietCounts(report.states)
        val silenced = counts.silenced
        val summary = buildString {
            append(
                "${report.title}：已静默 ${counts.silenced} 个，" +
                    "部分成功 ${counts.partial} 个，" +
                    "未静默 ${counts.notSilenced} 个",
            )
            if (counts.systemSkipped > 0) {
                append(
                    "，系统身份已跳过 ${counts.systemSkipped} 个",
                )
            }
            append("。")
            if (report.failedSteps > 0) {
                append("有 ${report.failedSteps} 步没成功，点详情看原因。")
            }
        }
        val executableCount =
            report.states.size - counts.systemSkipped
        val attention = when (operation) {
            Operation.Silence ->
                report.failedSteps > 0 ||
                    report.chainEnabled != true ||
                    silenced != executableCount
            // A completed restore clears attention even when a
            // system-skipped component is present: skipped was
            // never restricted and is not a failure.
            Operation.Restore -> restoreIncomplete()
            Operation.Check ->
                restoreIncomplete() ||
                    (displayEnabled() &&
                        silenced != executableCount)
            Operation.ChainOff -> restoreIncomplete()
        }
        setAttention(attention)
        snapshot.value = CarrierQuietUiSnapshot(
            supported = supported(),
            enabled = displayEnabled(),
            restoreIncomplete = restoreIncomplete(),
            targets = targets,
            chainEnabled = report.chainEnabled,
            chainDetail = report.chainDetail,
            summary = summary,
            log = buildString {
                appendLine(report.chainDetail)
                for (step in report.steps) {
                    val mark = if (step.success) "✓" else "✗"
                    val who = step.label?.let { "$it " } ?: ""
                    appendLine("$mark $who${step.action}：${step.detail}")
                }
            }.trimEnd(),
            attention = attention,
            firstConfirmSeen =
                prefs.getBoolean(KEY_FIRST_CONFIRM, false),
        )
    }

    /**
     * Re-reads which configured components are installed, under
     * the operation mutex: synchronously when it is free, queued
     * behind a running operation otherwise, so a poll never
     * interleaves with commands. For non-suspending callers that
     * do not read the snapshot right after (first-confirm seen,
     * backup restore, page poll); suspending callers that judge
     * from the snapshot use [refreshInstalledAwait] instead.
     */
    fun refreshInstalled(keepReport: Boolean = false) {
        refreshGate.refreshQueued {
            refreshInstalledLocked(keepReport)
        }
    }

    /**
     * Suspending refresh: waits for the operation mutex, so when
     * this returns the snapshot is the fresh one. Callers already
     * holding the mutex must use refreshInstalledLocked directly;
     * the mutex is not reentrant and waiting here would deadlock.
     */
    suspend fun refreshInstalledAwait(keepReport: Boolean = false) {
        refreshGate.refreshAwait {
            refreshInstalledLocked(keepReport)
        }
    }

    /** Caller must hold [mutex]. */
    private fun refreshInstalledLocked(keepReport: Boolean = false) {
        runCatching {
            val previous = snapshot.value
            val fresh = targetUis()
            val merged = if (keepReport) {
                val oldByPackage =
                    previous.targets.associateBy { it.packageName }
                fresh.map { ui ->
                    val old = oldByPackage[ui.packageName]
                    if (old != null && ui.installed == old.installed &&
                        ui.state !=
                        CarrierQuietTargetState.SystemSkipped
                    ) {
                        ui.copy(state = old.state, detail = old.detail)
                    } else {
                        ui
                    }
                }
            } else {
                fresh
            }
            snapshot.value = CarrierQuietUiSnapshot(
                supported = supported(),
                enabled = displayEnabled(),
                restoreIncomplete = restoreIncomplete(),
                targets = merged,
                chainEnabled =
                    if (keepReport) previous.chainEnabled else null,
                chainDetail =
                    if (keepReport) previous.chainDetail else "",
                summary = if (keepReport) previous.summary else "",
                log = if (keepReport) previous.log else "",
                attention = prefs.getBoolean(KEY_ATTENTION, false),
                firstConfirmSeen =
                    prefs.getBoolean(KEY_FIRST_CONFIRM, false),
            )
        }
    }

    /** Only installed components are listed; uninstalled ones never
     *  render as rows. System-identity rows are marked up front. */
    private fun targetUis(): List<CarrierQuietTargetUi> =
        loadTargets().mapNotNull { target ->
            // Polling path: only whether the component is
            // installed (uid/sharedUserId ride along); requested
            // permissions are read only when an operation runs.
            val info = packageInfo(
                target.packageName, withPermissions = false,
            ) ?: return@mapNotNull null
            CarrierQuietTargetUi(
                packageName = target.packageName,
                note = target.note,
                installed = true,
                unverified = target.unverified,
                group = target.group,
                state = if (isSystemIdentity(
                        info.applicationInfo?.uid,
                        info.sharedUserId,
                    )
                ) {
                    CarrierQuietTargetState.SystemSkipped
                } else {
                    CarrierQuietTargetState.Unknown
                },
            )
        }

    private fun installedApps(): List<SelectedApp> =
        loadTargets().mapNotNull { target ->
            val info = packageInfo(
                target.packageName, withPermissions = true,
            ) ?: return@mapNotNull null
            SelectedApp(
                packageName = target.packageName,
                label = target.note,
                requestedPermissions =
                    info.requestedPermissions?.toSet() ?: emptySet(),
                uid = info.applicationInfo?.uid,
                sharedUserId = info.sharedUserId,
                unverified = target.unverified,
                group = target.group,
            )
        }

    private fun packageInfo(
        packageName: String,
        withPermissions: Boolean,
    ): PackageInfo? {
        val info = try {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageInfo(
                packageName,
                if (withPermissions) {
                    PackageManager.GET_PERMISSIONS
                } else {
                    0
                },
            )
        } catch (absent: PackageManager.NameNotFoundException) {
            // Truly uninstalled: its permissions were reset with
            // it, so a leftover original-permission record must
            // not grant anything to a later reinstall.
            runCatching {
                SharedPrefsRecords(app).clear(packageName)
                prefs.edit()
                    .remove(installMarkerKey(packageName))
                    .commit()
            }
            return null
        } catch (error: Exception) {
            // Transient read failure: keep the record, just treat
            // the component as not readable this time.
            return null
        }
        runCatching {
            val markerKey = installMarkerKey(packageName)
            val recorded = if (prefs.contains(markerKey)) {
                prefs.getLong(markerKey, 0L)
            } else {
                null
            }
            if (!quietRecordBelongsToInstall(
                    recorded, info.firstInstallTime,
                )
            ) {
                // Uninstalled and reinstalled since the record
                // was taken: drop it instead of mis-granting.
                SharedPrefsRecords(app).clear(packageName)
            }
            if (recorded != info.firstInstallTime) {
                prefs.edit()
                    .putLong(markerKey, info.firstInstallTime)
                    .commit()
            }
        }
        return info
    }

    /** Config targets; a failed read or parse is not cached and
     *  is retried on the next call. */
    private fun loadTargets(): List<QuietTarget> =
        targetsCache.load {
            runCatching {
                app.assets.open(CONFIG_ASSET)
                    .bufferedReader().use { it.readText() }
            }.getOrNull()
        }
}

/** Permission records in this feature's own storage. */
class SharedPrefsRecords(context: Context) : PermissionRecords {
    private val prefs = context.getSharedPreferences(
        "carrier_quiet_permission_records", Context.MODE_PRIVATE,
    )

    override fun get(packageName: String): Set<String>? {
        if (!prefs.contains(packageName)) return null
        val raw = prefs.getString(packageName, "") ?: ""
        if (raw.isEmpty()) return emptySet()
        return raw.split("\n").filter { it.isNotEmpty() }.toSet()
    }

    override fun putIfAbsent(
        packageName: String,
        granted: Set<String>,
    ): Set<String> {
        get(packageName)?.let { return it }
        val clean = granted intersect QuietPermissions.TARGET.toSet()
        // commit(), not apply(): the record must survive even if the
        // process dies right after silencing. A failed commit is
        // not hidden: the engine re-reads the record and skips
        // the package instead of silencing without one.
        val saved = prefs.edit()
            .putString(packageName, clean.joinToString("\n"))
            .commit()
        if (!saved) {
            prefs.edit().remove(packageName).commit()
        }
        return clean
    }

    override fun clear(packageName: String) {
        prefs.edit().remove(packageName).commit()
    }

    fun hasAnyRecord(packageNames: Set<String>): Boolean =
        packageNames.any { prefs.contains(it) }

}
