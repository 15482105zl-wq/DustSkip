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
    private const val KEY_FIRST_CONFIRM = "first_confirm_seen"

    /** Re-run polling after reboot: Shizuku is usually not up yet when
     *  the app process starts, so wait for it instead of giving up. */
    private const val RERUN_POLL_MILLIS = 30_000L
    private const val RERUN_MAX_POLLS = 60

    private val mutex = Mutex()

    /** Merges binder-received and polling auto re-runs. */
    private val autoRerunGate = QuietRerunGate()
    private val binderListenerRegistered = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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

    fun markFirstConfirmSeen() {
        prefs.edit().putBoolean(KEY_FIRST_CONFIRM, true).commit()
        refreshInstalled()
    }

    /** Backup section state: switch plus original-permission
     *  records. System permissions themselves are not backed up. */
    fun backupState(): QuietBackup.State = QuietBackup.State(
        enabled = enabled(),
        records = SharedPrefsRecords(app).allKnown(),
    )

    /**
     * Restores the backup section. Imported records only fill
     * packages with no record on this device; an existing record
     * is never overwritten (putIfAbsent), because it describes
     * this device's own pre-silence state. A restored switch that
     * is on re-runs the silence through the same merged auto
     * re-run path as a Shizuku start; a switch restored off
     * executes nothing. Returns true when an imported record had
     * to be held back because this device already had a different
     * one, so the import can report that honestly.
     */
    fun restoreBackupState(state: QuietBackup.State): Boolean {
        var heldBack = false
        val records = SharedPrefsRecords(app)
        for ((pkg, permissions) in state.records) {
            val existing = records.get(pkg)
            if (existing == null) {
                records.putIfAbsent(pkg, permissions)
            } else if (existing != permissions) {
                heldBack = true
            }
        }
        setEnabled(state.enabled)
        if (state.enabled) {
            // The user had this on where the backup was made; do
            // not make them pass the first-time confirmation again.
            prefs.edit().putBoolean(KEY_FIRST_CONFIRM, true).commit()
            refreshInstalled()
            if (!supported() ||
                !snapshot.value.anyExecutableInstalled ||
                CallDndShizukuClient.status() !=
                CallDndShizukuStatus.Ready
            ) {
                // Switch is on but cannot be made real yet: say so
                // instead of showing 已静默. The binder listener
                // re-runs as soon as Shizuku comes up.
                setAttention(true)
                refreshInstalled(keepReport = true)
            }
            requestAutoRerun()
        } else {
            refreshInstalled()
        }
        return heldBack
    }

    /**
     * Called beside CallDndController.initialize() at app start. When
     * the switch was left on, re-run the silence as soon as DustSkip is
     * running and Shizuku is ready; if that never happens, prompt and
     * show the real (not silenced) state.
     */
    fun initialize() {
        runCatching {
            refreshInstalled()
            registerBinderListener()
            if (!supported() || !enabled()) return
            if (!snapshot.value.anyExecutableInstalled) return
            scope.launch {
                runCatching { rerunWhenReady() }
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
     * Automatic re-silence after Shizuku comes up. Binder events and
     * the reboot polling funnel through here and the gate merges
     * duplicates, so the silence never runs twice at once. When
     * Shizuku is up but not authorized yet, stay quiet: the page
     * shows the real status and the 重新执行 button, and nothing
     * here claims 已静默.
     */
    private fun requestAutoRerun() {
        if (!autoRerunGate.tryAcquire()) return
        scope.launch {
            try {
                runCatching {
                    if (!supported() || !enabled()) return@runCatching
                    refreshInstalled(keepReport = true)
                    if (!snapshot.value.anyExecutableInstalled) {
                        return@runCatching
                    }
                    if (CallDndShizukuClient.status() !=
                        CallDndShizukuStatus.Ready
                    ) {
                        return@runCatching
                    }
                    val result = runOperation(
                        Operation.Silence, fromRerun = true,
                    )
                    if (!result.success) promptRerunFailed()
                }
            } finally {
                autoRerunGate.release()
            }
        }
    }

    private suspend fun rerunWhenReady() {
        repeat(RERUN_MAX_POLLS) { attempt ->
            when (CallDndShizukuClient.status()) {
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
                    setAttention(true)
                    refreshInstalled(keepReport = true)
                    promptRerunFailed()
                    return
                }
                else -> Unit
            }
            if (attempt < RERUN_MAX_POLLS - 1) delay(RERUN_POLL_MILLIS)
        }
        setAttention(true)
        refreshInstalled(keepReport = true)
        promptRerunFailed()
    }

    private fun promptRerunFailed() {
        runCatching {
            ToastUtils.show(
                Res.string.carrier_quiet_rerun_failed.getSync(),
            )
        }
    }

    private enum class Operation { Silence, Restore, Check }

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

    private suspend fun runOperation(
        operation: Operation,
        fromRerun: Boolean = false,
    ): CarrierQuietActionResult = mutex.withLock {
        runCatching {
            if (!supported()) {
                refreshInstalled()
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.Unsupported,
                )
            }
            val installed = installedApps()
            if (installed.isEmpty()) {
                refreshInstalled()
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.NoComponent,
                )
            }
            if (CallDndShizukuClient.status() != CallDndShizukuStatus.Ready) {
                if (operation == Operation.Silence) setAttention(true)
                refreshInstalled(keepReport = true)
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.ShizukuNotReady,
                )
            }

            // Persist the user's switch intent before running commands,
            // so a reboot mid-operation still knows what was asked.
            when (operation) {
                Operation.Silence -> setEnabled(true)
                Operation.Restore -> setEnabled(false)
                Operation.Check -> Unit
            }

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
                    }
                }
            } catch (error: Exception) {
                setAttention(true)
                refreshInstalled(keepReport = true)
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.CommandFailed,
                )
            }

            applyReport(report, operation)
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
                            it.networking == NetworkingState.ALLOW
                        }
                    Operation.Check -> true
                }
            if (fromRerun && !success) setAttention(true)
            CarrierQuietActionResult(
                success,
                if (success) CarrierQuietActionError.None
                else CarrierQuietActionError.CommandFailed,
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
                        append(state.processDetail)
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
            Operation.Restore ->
                report.failedSteps > 0 || counts.systemSkipped > 0
            Operation.Check ->
                enabled() && silenced != executableCount
        }
        setAttention(attention)
        snapshot.value = CarrierQuietUiSnapshot(
            supported = supported(),
            enabled = enabled(),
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

    /** Re-reads which configured components are installed. */
    fun refreshInstalled(keepReport: Boolean = false) {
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
                enabled = enabled(),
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
            val info = packageInfo(target.packageName)
                ?: return@mapNotNull null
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
            val info = packageInfo(target.packageName)
                ?: return@mapNotNull null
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

    private fun packageInfo(packageName: String): PackageInfo? =
        runCatching {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageInfo(
                packageName, PackageManager.GET_PERMISSIONS,
            )
        }.getOrNull()

    private fun loadTargets(): List<QuietTarget> =
        runCatching {
            val json = app.assets.open(CONFIG_ASSET)
                .bufferedReader().use { it.readText() }
            QuietConfig.parse(json)
        }.getOrDefault(emptyList())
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
        // process dies right after silencing.
        prefs.edit()
            .putString(packageName, clean.joinToString("\n"))
            .commit()
        return clean
    }

    override fun clear(packageName: String) {
        prefs.edit().remove(packageName).commit()
    }

    /** All stored records for known packages, for backup export. */
    fun allKnown(): Map<String, Set<String>> =
        prefs.all.keys
            .filter { it in QuietBackup.KNOWN_PACKAGES }
            .mapNotNull { pkg -> get(pkg)?.let { pkg to it } }
            .toMap()
}
