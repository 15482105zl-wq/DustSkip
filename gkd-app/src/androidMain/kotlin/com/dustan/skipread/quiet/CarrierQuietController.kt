package com.dustan.skipread.quiet

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.telecom.TelecomManager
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
import li.gkd.app.data.appinfo.AppChangeMonitor
import li.gkd.app.calldnd.CallDndShizukuClient
import li.gkd.app.resources.*
import li.gkd.app.ui.settings.CallDndShizukuStatus
import li.gkd.app.ui.settings.CarrierQuietActionError
import li.gkd.app.ui.settings.CarrierQuietActionResult
import li.gkd.app.ui.settings.CarrierQuietCustomCandidate
import li.gkd.app.ui.settings.CarrierQuietCustomLookup
import li.gkd.app.ui.settings.CarrierQuietCustomUi
import li.gkd.app.ui.settings.CarrierQuietTargetState
import li.gkd.app.ui.settings.CarrierQuietTargetUi
import li.gkd.app.ui.settings.CarrierQuietUiSnapshot
import li.gkd.app.util.ToastUtils
import rikka.shizuku.Shizuku

/**
 * Carrier-quiet controller: the fourth, independent feature.
 *
 * Rules that must not be weakened:
 * - Only the config-listed carrier packages and the user-added
 *   （自选） packages are ever touched. The command service
 *   re-checks in the privileged process: preset packages against
 *   its allow-list, user-added ones against the list registered
 *   with it for the session, the strict package-name pattern, and
 *   the never-package rule (DustSkip itself and Shizuku).
 * - User-added components are independent of the preset master
 *   switch: own list, own per-component switch, own original
 *   permission/networking records. Adding refuses key system
 *   components (system identity), DustSkip itself and Shizuku.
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

    /** User-added component list (QuietCustomStore JSON). Its own
     *  key, apart from the preset switch state. */
    private const val KEY_CUSTOM_ENTRIES = "custom_entries"

    /** Known components individually switched off while the
     *  master switch stays on for the rest, and known
     *  components whose own restore is unfinished. */
    private const val KEY_PRESET_OPT_OUT = "preset_opt_out"
    private const val KEY_PRESET_RESTORE_INCOMPLETE =
        "preset_restore_incomplete"

    /** Re-run polling after reboot: Shizuku is usually not up yet when
     *  the app process starts, so wait for it instead of giving up. */
    private const val CUSTOM_RECORDS_PREFS =
        "carrier_quiet_custom_permission_records"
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

    /** Packages whose firstInstallTime changed since the marker
     *  was recorded (uninstall + reinstall noticed on refresh):
     *  the refresh that notices re-runs the silence for the ones
     *  still wanted on, instead of relying on the page poll
     *  seeing an uninstalled row first. Guarded by [mutex]. */
    private val installChangedPackages = mutableSetOf<String>()

    /** Packages an install/update callback just reported: their
     *  previous read-back state belongs to the old install, so
     *  the next refresh must not carry it over — the row goes
     *  back to Unknown until the re-silence reads it back.
     *  Guarded by [mutex] for the refresh side; the callback
     *  side only adds (concurrent set). */
    private val installUnknownPackages =
        java.util.Collections.newSetFromMap(
            java.util.concurrent.ConcurrentHashMap<String, Boolean>(),
        )

    /** One install arrives through several running-process
     *  callbacks at once; only the first re-silences. */
    private val installDedup = QuietInstallDedup()
    private val installListenerRegistered = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshGate = QuietRefreshGate(mutex, scope)

    val snapshot: StateFlow<CarrierQuietUiSnapshot>
        field = MutableStateFlow(
            CarrierQuietUiSnapshot(hasCheckResult = false),
        )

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

    private fun presetOptOut(): Set<String> =
        prefs.getStringSet(KEY_PRESET_OPT_OUT, emptySet())
            ?.toSet() ?: emptySet()

    private fun setPresetOptOut(value: Set<String>) {
        prefs.edit().putStringSet(KEY_PRESET_OPT_OUT, value).commit()
    }

    private fun presetRestoreIncomplete(): Set<String> =
        prefs.getStringSet(KEY_PRESET_RESTORE_INCOMPLETE, emptySet())
            ?.toSet() ?: emptySet()

    private fun setPresetRestoreIncomplete(value: Set<String>) {
        prefs.edit()
            .putStringSet(KEY_PRESET_RESTORE_INCOMPLETE, value)
            .commit()
    }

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

    // ---- User-added （自选） components ----

    private fun customEntries(): List<QuietCustomEntry> =
        QuietCustomStore.decode(prefs.getString(KEY_CUSTOM_ENTRIES, null))

    private fun saveCustomEntries(
        entries: List<QuietCustomEntry>,
    ): Boolean = prefs.edit()
        .putString(KEY_CUSTOM_ENTRIES, QuietCustomStore.encode(entries))
        .commit()

    private fun updateCustomEntry(
        packageName: String,
        transform: (QuietCustomEntry) -> QuietCustomEntry,
    ) {
        saveCustomEntries(
            customEntries().map {
                if (it.packageName == packageName) transform(it) else it
            },
        )
    }

    private fun presetRecords(): SharedPrefsRecords =
        SharedPrefsRecords(app)

    /** Custom records live in their own storage, never mixed
     *  with the preset components' records. */
    private fun customRecords(): SharedPrefsRecords =
        SharedPrefsRecords(app, CUSTOM_RECORDS_PREFS)

    /** Any automatic re-silence wanted: preset switch on, or a
     *  user-added component switched on. */
    private fun autoWanted(): Boolean =
        shouldAutoSilence() ||
            customEntries().any { it.shouldAutoSilence }

    /** Automatic re-silence wanted for something actually
     *  installed, judged from the last refresh. */
    private fun autoWantedInstalled(): Boolean {
        val snap = snapshot.value
        return (shouldAutoSilence() &&
            snap.wantedTargets.isNotEmpty()) ||
            snap.custom.any {
                it.installed && it.enabled && !it.restoreIncomplete
            }
    }

    fun markFirstConfirmSeen() {
        prefs.edit().putBoolean(KEY_FIRST_CONFIRM, true).commit()
        // Keep the last check result on screen: a plain refresh
        // would wipe the read-back to Unknown, and with the
        // once-per-process auto check nothing would refill it
        // until a manual check or an app restart.
        refreshInstalled(keepReport = true)
    }

    /** Backup section state: the preset switch plus the
     *  user-added list with each component's own switch.
     *  Original-permission/networking records stay on this phone
     *  and are never backed up. */
    fun backupState(): QuietBackup.State = QuietBackup.State(
        enabled = displayEnabled(),
        custom = customEntries(),
    )

    /**
     * Restores the backup section: the preset switch and the
     * user-added list. Permission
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
        // User-added entries the backup removes or switches off
        // while they are still restricted on this phone: restored
        // for real below, and kept (restore-unfinished) when the
        // restore cannot complete, never silently dropped.
        var customToRestore: List<QuietCustomEntry> = emptyList()
        var customImportedPackages: Set<String> = emptySet()
        runCatching {
            mutex.withLock {
                // Imported entries are re-validated on this
                // phone: one that is installed here as a system
                // identity or a key role (default launcher /
                // dialer / SMS / keyboard, persistent) is
                // downgraded to off instead of auto-silencing,
                // and the import reports partial. Uninstalled
                // entries keep their switch as intent; the
                // silence-time check re-validates on install.
                val importedCustom = state.custom?.map { entry ->
                    if (!entry.enabled) return@map entry
                    val info = rawPackageInfo(entry.packageName)
                        ?: return@map entry
                    val rejected =
                        quietCustomIdentityReject(
                            uid = info.applicationInfo?.uid,
                            sharedUserId = info.sharedUserId,
                            ownUid = app.applicationInfo.uid,
                        ) != null ||
                            keyRoles(
                                entry.packageName,
                                info.applicationInfo,
                            )?.isKeyRole != false
                    if (rejected) {
                        completed = false
                        entry.copy(enabled = false)
                    } else {
                        entry
                    }
                }
                // Orphan snapshot sweep: original records of
                // packages not actively silenced (or mid-restore)
                // on this phone are dropped, so an imported-on
                // component records this install's real state on
                // its first silence instead of reusing a stale
                // snapshot. Live records are kept untouched.
                val currentEntries = customEntries()
                val customToClear = quietCustomBackupRecordsToClear(
                    currentEntries,
                    customRecords().recordedPackages(),
                )
                val knownCustomPackages =
                    (currentEntries.map { it.packageName } +
                        importedCustom.orEmpty()
                            .map { it.packageName }).toSet()
                for (pkg in customToClear) {
                    customRecords().clear(pkg)
                    customRecords().clearNetworking(pkg)
                    customRecords().clearEnabled(pkg)
                    if (pkg !in knownCustomPackages) {
                        prefs.edit()
                            .remove(installMarkerKey(pkg))
                            .commit()
                    }
                }
                val presetRecorded =
                    presetRecords().recordedPackages()
                val presetToClear =
                    (presetRecorded -
                        QuietValidator.TARGET_PACKAGES) +
                        if (state.enabled && !enabled() &&
                            !restoreIncomplete()
                        ) {
                            // Backup switches the preset on while
                            // nothing is silenced here: any record
                            // is an orphan snapshot, not live.
                            presetRecorded intersect
                                QuietValidator.TARGET_PACKAGES
                        } else {
                            emptySet()
                        }
                for (pkg in presetToClear) {
                    presetRecords().clear(pkg)
                    presetRecords().clearNetworking(pkg)
                    presetRecords().clearEnabled(pkg)
                }
                if (importedCustom != null) {
                    val plan = quietCustomBackupPlan(
                        customEntries(), importedCustom,
                    )
                    customImportedPackages =
                        importedCustom.map { it.packageName }.toSet()
                    customToRestore = plan.toRestore.filter { entry ->
                        // Only a permission-recorded component
                        // owes restore commands; an unreadable
                        // one still owes them (kept, marked
                        // restore-unfinished, import partial)
                        // instead of being dropped on a guess.
                        // Only networking/enabled records owe
                        // nothing: clear them directly here,
                        // readable or not, instead of keeping
                        // the entry for a restore that would
                        // send no command.
                        val needsRestore =
                            quietCustomDeleteNeedsRestore(
                                presence = packagePresence(
                                    entry.packageName,
                                ),
                                hasPermissionRecord =
                                    customRecords()
                                        .hasPermissionRecord(
                                            entry.packageName,
                                        ),
                            )
                        if (!needsRestore) {
                            customRecords()
                                .clear(entry.packageName)
                            customRecords()
                                .clearNetworking(entry.packageName)
                            customRecords()
                                .clearEnabled(entry.packageName)
                        }
                        needsRestore
                    }
                    // Write the imported list now, but keep every
                    // entry that still owes a restore present and
                    // marked restore-unfinished until it is done.
                    val owingEntries = customToRestore.map {
                        it.copy(enabled = true, restoreIncomplete = true)
                    }
                    val owingPackages =
                        owingEntries.map { it.packageName }.toSet()
                    // Entries still owing a restore are kept
                    // first: the stored list is capped, and an
                    // owing entry dropped by the cap could never
                    // be restored. Imported entries beyond the
                    // cap make the import partial instead.
                    val mergedAll = owingEntries +
                        plan.finalEntries.filter {
                            it.packageName !in owingPackages
                        }
                    val merged = mergedAll.take(QuietCustom.MAX_ENTRIES)
                    if (merged.size != mergedAll.size) {
                        completed = false
                    }
                    if (!saveCustomEntries(merged)) {
                        completed = false
                    }
                }
                if (!state.enabled) {
                    // A backup that says off is not off until
                    // the restrictions on this phone are truly
                    // lifted. When a silence is in place (or a
                    // restore is unfinished, or permission
                    // records exist), mark the restore
                    // unfinished and run the real restore
                    // below; never write the switch off first
                    // and report 关 while the components are
                    // still restricted. Networking/enabled
                    // records alone prove no command ran and
                    // demand no restore.
                    needsRestore = quietBackupOffNeedsRestore(
                        wasEnabled = enabled(),
                        restoreIncomplete = restoreIncomplete(),
                        hasPermissionRecords =
                            presetRecords()
                                .hasAnyPermissionRecord(
                                    QuietValidator.TARGET_PACKAGES,
                                ),
                    )
                    if (needsRestore) {
                        setRestoreIncomplete(true)
                        setAttention(true)
                        refreshInstalledLocked(keepReport = true)
                    } else {
                        // Nothing owes commands: leftover
                        // networking/enabled records are
                        // cleared directly, no Shizuku needed.
                        for (pkg in quietLeftoverRecordsToClear(
                            QuietValidator.TARGET_PACKAGES,
                            QuietValidator.TARGET_PACKAGES
                                .filter {
                                    presetRecords()
                                        .hasPermissionRecord(it)
                                }.toSet(),
                            presetRecords().recordedPackages(),
                        )) {
                            presetRecords().clear(pkg)
                            presetRecords().clearNetworking(pkg)
                            presetRecords().clearEnabled(pkg)
                        }
                        setEnabled(false)
                        setPresetOptOut(emptySet())
                        setPresetRestoreIncomplete(emptySet())
                        refreshInstalledLocked(keepReport = true)
                    }
                    return@withLock
                }
                setEnabled(true)
                setPresetOptOut(emptySet())
                setPresetRestoreIncomplete(emptySet())
                // A restored on-switch supersedes an unfinished
                // restore on this phone.
                setRestoreIncomplete(false)
                // The user had this on where the backup was made;
                // do not make them pass the first-time
                // confirmation again.
                prefs.edit().putBoolean(KEY_FIRST_CONFIRM, true).commit()
                refreshInstalledLocked(keepReport = true)
                if (!supported() ||
                    (!snapshot.value.anyExecutableInstalled &&
                        snapshot.value.custom.none {
                            it.installed && it.enabled
                        }) ||
                    CallDndShizukuClient.status() !=
                    CallDndShizukuStatus.Ready
                ) {
                    // Switch is on but cannot be made real yet:
                    // say so instead of showing 已静默. The binder
                    // and permission listeners re-run as soon as
                    // Shizuku is ready.
                    if (snapshot.value.anyExecutableInstalled) {
                        setAttention(true)
                    }
                    refreshInstalledLocked(keepReport = true)
                }
            }
        }.onFailure { completed = false }
        // Outside the mutex: runOperation takes it itself.
        for (entry in customToRestore) {
            val restored = runCatching {
                runOperation(
                    Operation.CustomRestore,
                    customPackage = entry.packageName,
                )
            }.getOrNull()?.success == true
            if (!restored) {
                // Entry stays, marked restore-unfinished, so the
                // user can retry from its row; the import is
                // partial, not a plain success.
                completed = false
            } else if (entry.packageName !in customImportedPackages) {
                // Restored and absent from the backup: now the
                // entry may really go.
                mutex.withLock {
                    saveCustomEntries(
                        customEntries().filter {
                            it.packageName != entry.packageName
                        },
                    )
                    customRecords().clear(entry.packageName)
                    customRecords().clearNetworking(entry.packageName)
                    customRecords().clearEnabled(entry.packageName)
                    refreshInstalledLocked(keepReport = true)
                }
            }
        }
        if (state.enabled ||
            customEntries().any { it.shouldAutoSilence }
        ) {
            requestAutoRerun()
        }
        if (!state.enabled && needsRestore) {
            // If Shizuku is not ready the restore stays marked
            // unfinished with the 再次关闭恢复 entry, instead of
            // pretending the switch is already off.
            val presetDone =
                runCatching { turnOff() }.getOrNull()?.success == true
            completed = completed && presetDone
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
            registerInstallListener()
            scope.launch {
                runCatching {
                    mutex.withLock { refreshInstalledLocked() }
                    if (!supported() || !autoWantedInstalled()) {
                        return@runCatching
                    }
                    rerunWhenReady()
                }
            }
        }
    }

    /**
     * Install/update callbacks while our process is running
     * (AppChangeMonitor: dynamic PACKAGE_ADDED/PACKAGE_REPLACED
     * receiver plus LauncherApps added/changed). A manifest
     * receiver cannot do this job: since Android 8 the implicit
     * PACKAGE_ADDED/PACKAGE_REPLACED broadcasts are not
     * delivered to manifest receivers, so a dead process is not
     * woken by an install — the startup refresh in [initialize]
     * (firstInstallTime marker plus autoWantedInstalled re-run)
     * is the fallback for installs that happened while we were
     * dead. Callbacks land on the main thread, so the work is
     * handed to the IO scope; one install arriving through
     * several paths at once is collapsed by [installDedup].
     */
    private fun registerInstallListener() {
        if (!installListenerRegistered.compareAndSet(false, true)) {
            return
        }
        runCatching {
            AppChangeMonitor.register { packageName, source ->
                if (!quietInstallSourceTriggers(source)) {
                    return@register
                }
                scope.launch { onPackageInstalled(packageName) }
            }
        }.onFailure {
            installListenerRegistered.set(false)
        }
    }

    /**
     * A package was installed or updated while our process is
     * running: a component whose switch is still on silences
     * itself again right away instead of waiting for a page
     * refresh to notice. Runs on a background thread (see
     * [registerInstallListener]). The re-run refreshes first,
     * which drops any record from before the reinstall
     * (firstInstallTime marker) before the fresh silence
     * records this install.
     */
    fun onPackageInstalled(packageName: String) {
        runCatching {
            if (packageName == app.packageName) return
            // Every install on the phone reaches here; anything
            // not wanted on costs one prefs read and nothing else.
            if (!quietAutoSilenceOnInstall(
                    packageName, shouldAutoSilence(), customEntries(),
                )
            ) {
                return
            }
            if (!installDedup.shouldHandle(
                    packageName, System.currentTimeMillis(),
                )
            ) {
                return
            }
            // The old read-back belongs to the old install: drop
            // it now, not after the queued refresh, so a dead
            // Shizuku cannot leave a stale 已静默 on screen. The
            // pending set stops the refresh itself from carrying
            // the old state over (an update keeps firstInstallTime,
            // so the marker alone would not notice).
            installUnknownPackages += packageName
            markPackageUnknown(packageName)
            refreshInstalled(keepReport = true)
            requestAutoRerun()
        }
    }

    /** Drops one package's read-back state to Unknown in the
     *  live snapshot (install/update just invalidated it). */
    private fun markPackageUnknown(packageName: String) {
        val current = snapshot.value
        snapshot.value = current.copy(
            targets = current.targets.map {
                if (it.packageName == packageName &&
                    it.state != CarrierQuietTargetState.SystemSkipped
                ) {
                    it.copy(
                        state = CarrierQuietTargetState.Unknown,
                        detail = "",
                    )
                } else {
                    it
                }
            },
            custom = current.custom.map {
                if (it.packageName == packageName &&
                    it.state != CarrierQuietTargetState.SystemSkipped
                ) {
                    it.copy(
                        state = CarrierQuietTargetState.Unknown,
                        detail = "",
                    )
                } else {
                    it
                }
            },
        )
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
                    autoWanted()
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
        // Everything the user wants on is off (or mid-restore):
        // never re-silence automatically.
        if (!supported() || !autoWanted()) return
        // A trigger during a run (e.g. an install landing
        // mid-pass) marks the gate pending instead of being
        // dropped; the finishing run runs once more below.
        if (!autoRerunGate.tryAcquireOrMarkPending()) return
        scope.launch {
            try {
                runCatching {
                    if (!supported() || !autoWanted()) {
                        return@runCatching
                    }
                    // Installed refresh and the Shizuku status
                    // check happen inside runOperation, under the
                    // same mutex as every other operation. Stay
                    // quiet when Shizuku is not ready or no
                    // component is installed; only a real command
                    // failure prompts.
                    val result = runOperation(
                        Operation.AutoSilence, fromRerun = true,
                    )
                    if (!result.success &&
                        result.error ==
                        CarrierQuietActionError.CommandFailed
                    ) {
                        promptRerunFailed()
                    }
                }
            } finally {
                if (autoRerunGate.releaseAndTakePending()) {
                    requestAutoRerun()
                }
            }
        }
    }

    private suspend fun rerunWhenReady() {
        repeat(RERUN_MAX_POLLS) { attempt ->
            // The user turned everything off meanwhile (or a
            // restore is unfinished): stop, never re-silence.
            if (!autoWanted()) return
            val status = mutex.withLock {
                CallDndShizukuClient.status()
            }
            when (status) {
                CallDndShizukuStatus.Ready -> {
                    // Same merged path as the binder listener; if a
                    // binder-triggered run is already going, this
                    // polling trigger marks the gate pending and
                    // runs once more after it, not dropped.
                    requestAutoRerun()
                    return
                }
                CallDndShizukuStatus.NotInstalled,
                CallDndShizukuStatus.TooOld,
                CallDndShizukuStatus.Unsupported -> {
                    mutex.withLock {
                        if (shouldAutoSilence()) setAttention(true)
                        refreshInstalledLocked(keepReport = true)
                    }
                    promptRerunFailed()
                    return
                }
                else -> Unit
            }
            if (attempt < RERUN_MAX_POLLS - 1) delay(RERUN_POLL_MILLIS)
        }
        if (!autoWanted()) return
        mutex.withLock {
            if (shouldAutoSilence()) setAttention(true)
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

    private enum class Operation {
        Silence, Restore, Check, ChainOff,
        CustomSilence, CustomRestore, CustomDelete, AutoSilence,
        Rerun, PresetSilence, PresetRestore,
    }

    suspend fun turnOn(): CarrierQuietActionResult =
        runOperation(Operation.Silence)

    /**
     * Manual 重新执行: silence again directly, no off/on toggle,
     * and never write the master switch — a re-run for a
     * user-added component alone must not turn the preset switch
     * on. Preset components join only while the master switch
     * already displays on; switched-on user-added components
     * always join. The engine records original permissions with
     * putIfAbsent, so this never overwrites the record taken
     * before the first silence.
     */
    suspend fun rerun(): CarrierQuietActionResult =
        runOperation(Operation.Rerun)

    suspend fun turnOff(): CarrierQuietActionResult =
        runOperation(Operation.Restore)

    /** One known component's own switch. */
    suspend fun setPresetEnabled(
        packageName: String,
        enabled: Boolean,
    ): CarrierQuietActionResult = runOperation(
        if (enabled) Operation.PresetSilence
        else Operation.PresetRestore,
        customPackage = packageName,
    )

    suspend fun check(): CarrierQuietActionResult =
        runOperation(Operation.Check)

    /**
     * Explicit 关闭联网限制总开关， only after a completed
     * restore. Turning the silence off never calls this.
     */
    suspend fun chainOff(): CarrierQuietActionResult =
        runOperation(Operation.ChainOff)

    // ---- User-added （自选） public operations ----

    /**
     * Add-dialog lookup: validates the typed package name and,
     * when it may be added, returns the installed app's real name,
     * UID and system-app flag for the confirm dialog. Read-only.
     */
    suspend fun lookupCustom(
        packageName: String,
    ): CarrierQuietCustomLookup = mutex.withLock {
        lookupCustomLocked(packageName.trim())
    }

    /**
     * Adds the confirmed package: switch on and silenced with
     * the rest while the master switch is on, switch off while
     * it is off. Re-validates everything under the mutex,
     * so a package uninstalled or turned into a system identity
     * between lookup and confirm is refused here. Returns the
     * reject reason, or null once added.
     */
    suspend fun addCustom(packageName: String): QuietCustomReject? =
        mutex.withLock {
            val pkg = packageName.trim()
            val lookup = lookupCustomLocked(pkg)
            val candidate = when (lookup) {
                is CarrierQuietCustomLookup.Rejected ->
                    return@withLock lookup.reason
                is CarrierQuietCustomLookup.Found -> lookup.candidate
            }
            // Master switch on governs every component: a
            // newly added one joins silenced (the caller runs
            // the retry-failed pass right after adding).
            val masterOn = displayEnabled()
            val entries = customEntries() + QuietCustomEntry(
                packageName = candidate.packageName,
                label = candidate.label,
                enabled = masterOn,
                firstConfirmSeen = masterOn,
            )
            if (!saveCustomEntries(entries)) {
                return@withLock QuietCustomReject.Unreadable
            }
            refreshInstalledLocked(keepReport = true)
            null
        }

    /**
     * Key-role readings shared by every package judged in one
     * pass: the default input method package, plus (holder,
     * candidates) for the home / dialer / SMS roles. The role
     * pairs are null below Android 13, where this feature never
     * silences; the backup-import downgrade still sees
     * IME/persistent, and the role holders are never touched.
     * Gathered once per pass so marking every user-added row in
     * the snapshot does not re-query the candidates per row.
     */
    private class KeyRoleReadings(
        val imePackage: String,
        val home: Pair<String?, List<String>>?,
        val dialer: Pair<String?, List<String>>?,
        val sms: Pair<String?, List<String>>?,
        val hasTelephony: Boolean,
    )

    /**
     * Reads the key-role holders and candidates, or null when
     * they cannot be confirmed — callers fail closed (refuse to
     * add, refuse to silence) rather than guess that a package
     * is safe to force-stop.
     *
     * Fail-open traps closed here: the default dialer comes from
     * TelecomManager (the ACTION_DIAL resolution can land on the
     * system chooser instead of the real dialer); a holder that
     * reads back empty or is not among the role candidates at
     * all (the system chooser "android" or a vendor selector,
     * shown when no default is set) confirms nothing, so the
     * candidate list decides — a candidate is refused, a
     * non-candidate is not refused just because no default is
     * set. That candidate fallback covers SMS too. An empty
     * candidate list is unconfirmed: always for home, and for
     * dialer/SMS only on devices with telephony (a tablet with
     * no phone function must not refuse everything). An
     * unreadable or empty default-input-method setting is
     * unconfirmed, never "not the keyboard".
     */
    private fun keyRoleReadings(): KeyRoleReadings? {
        val imePackage = runCatching {
            quietDefaultInputMethodPackage(
                Settings.Secure.getString(
                    app.contentResolver,
                    Settings.Secure.DEFAULT_INPUT_METHOD,
                ),
            )
        }.getOrNull() ?: return null
        if (Build.VERSION.SDK_INT <
            Build.VERSION_CODES.TIRAMISU
        ) {
            return KeyRoleReadings(
                imePackage, null, null, null, false,
            )
        }
        // RoleManager.getRoleHolders is gone from the API 37
        // stubs; resolve the default holders via intents and
        // TelecomManager instead.
        return runCatching {
            fun candidates(intents: List<Intent>): List<String> =
                intents.flatMap { intent ->
                    @Suppress("DEPRECATION")
                    app.packageManager.queryIntentActivities(
                        intent,
                        PackageManager.MATCH_DEFAULT_ONLY,
                    ).mapNotNull { it.activityInfo?.packageName }
                }
            val homeIntent = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
            // Dialer candidates declare ACTION_DIAL with or
            // without the tel: scheme; query both shapes.
            val dialIntents = listOf(
                Intent(Intent.ACTION_DIAL),
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:")),
            )
            // SMS candidates handle sms:/smsto: send-to intents.
            val smsIntents = listOf(
                Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
                Intent(Intent.ACTION_SENDTO, Uri.parse("sms:")),
            )
            val hasTelephony = app.packageManager.hasSystemFeature(
                PackageManager.FEATURE_TELEPHONY,
            )
            @Suppress("DEPRECATION")
            val homeHolder = app.packageManager.resolveActivity(
                homeIntent,
                PackageManager.MATCH_DEFAULT_ONLY,
            )?.activityInfo?.packageName
            val dialerHolder = app.getSystemService(
                TelecomManager::class.java,
            )?.defaultDialerPackage
            val smsHolder = android.provider.Telephony.Sms
                .getDefaultSmsPackage(app)
            KeyRoleReadings(
                imePackage = imePackage,
                home = homeHolder to
                    candidates(listOf(homeIntent)),
                dialer = dialerHolder to candidates(dialIntents),
                sms = smsHolder to candidates(smsIntents),
                hasTelephony = hasTelephony,
            )
        }.getOrNull()
    }

    /** Key-role facts for one installed package from readings
     *  gathered by [keyRoleReadings]; null when a holder cannot
     *  be confirmed for this package. */
    private fun keyRoles(
        packageName: String,
        appInfo: ApplicationInfo?,
        readings: KeyRoleReadings,
    ): QuietKeyRoles? {
        val persistent = appInfo != null &&
            (appInfo.flags and ApplicationInfo.FLAG_PERSISTENT) != 0
        val home = readings.home ?: return QuietKeyRoles(
            defaultInputMethod =
                readings.imePackage == packageName,
            persistent = persistent,
        )
        val dialer = readings.dialer ?: return null
        val sms = readings.sms ?: return null
        // A confirmed key role on any channel stands even
        // when another channel is unreadable; only an
        // all-unconfirmed-with-unreadable answer is null.
        return quietKeyRolesFromDecisions(
            defaultHome = quietKeyRoleHolderDecision(
                packageName, home.first, home.second, true,
            ),
            defaultDialer = quietKeyRoleHolderDecision(
                packageName, dialer.first, dialer.second,
                readings.hasTelephony,
            ),
            defaultSms = quietKeyRoleHolderDecision(
                packageName, sms.first, sms.second,
                readings.hasTelephony,
            ),
            defaultInputMethod =
                readings.imePackage == packageName,
            persistent = persistent,
        )
    }

    private fun keyRoles(
        packageName: String,
        appInfo: ApplicationInfo?,
    ): QuietKeyRoles? =
        keyRoleReadings()?.let { keyRoles(packageName, appInfo, it) }

    /** True when the package holds a key role, or when that
     *  cannot be read (fail closed before silencing). */
    private fun isKeyRole(packageName: String): Boolean =
        keyRoleState(packageName) != false

    /** Tri-state key-role reading: null = unreadable. */
    private fun keyRoleState(
        packageName: String,
        info: PackageInfo? = rawPackageInfo(packageName),
        readings: KeyRoleReadings? = keyRoleReadings(),
    ): Boolean? {
        if (info == null || readings == null) return null
        if (isSystemIdentity(
                info.applicationInfo?.uid, info.sharedUserId,
            )
        ) {
            return false
        }
        return keyRoles(packageName, info.applicationInfo, readings)
            ?.isKeyRole
    }

    /** lookupCustom without the mutex, for callers holding it. */
    private fun lookupCustomLocked(
        pkg: String,
    ): CarrierQuietCustomLookup {
        quietCustomBasicReject(pkg, customEntries())?.let {
            return CarrierQuietCustomLookup.Rejected(it)
        }
        val info = try {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageInfo(pkg, 0)
        } catch (absent: PackageManager.NameNotFoundException) {
            return CarrierQuietCustomLookup.Rejected(
                QuietCustomReject.NotInstalled,
            )
        } catch (error: Exception) {
            return CarrierQuietCustomLookup.Rejected(
                QuietCustomReject.Unreadable,
            )
        }
        val appInfo = info.applicationInfo
        quietCustomIdentityReject(
            uid = appInfo?.uid,
            sharedUserId = info.sharedUserId,
            ownUid = app.applicationInfo.uid,
        )?.let {
            return CarrierQuietCustomLookup.Rejected(it)
        }
        // Key roles are refused whatever the UID: force-stopping
        // the default launcher / dialer / SMS app / keyboard, or
        // a persistent process, breaks basic phone use.
        val roles = keyRoles(pkg, appInfo)
            ?: return CarrierQuietCustomLookup.Rejected(
                QuietCustomReject.Unreadable,
            )
        quietCustomKeyRoleReject(roles)?.let {
            return CarrierQuietCustomLookup.Rejected(it)
        }
        return CarrierQuietCustomLookup.Found(
            CarrierQuietCustomCandidate(
                packageName = pkg,
                label = appInfo?.loadLabel(app.packageManager)
                    ?.toString()?.takeIf { it.isNotBlank() } ?: pkg,
                uid = appInfo?.uid ?: -1,
                systemApp = appInfo != null &&
                    (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
            ),
        )
    }

    /** One user-added component's own switch. */
    suspend fun setCustomEnabled(
        packageName: String,
        enabled: Boolean,
    ): CarrierQuietActionResult = runOperation(
        if (enabled) Operation.CustomSilence
        else Operation.CustomRestore,
        customPackage = packageName,
    )

    /**
     * Deletes a user-added component, restoring it first when it
     * is still silenced; the entry goes only once the restore is
     * confirmed by read-back.
     */
    suspend fun deleteCustom(
        packageName: String,
    ): CarrierQuietActionResult = runOperation(
        Operation.CustomDelete,
        customPackage = packageName,
    )

    private suspend fun runOperation(
        operation: Operation,
        fromRerun: Boolean = false,
        customPackage: String? = null,
    ): CarrierQuietActionResult = mutex.withLock {
        runCatching {
            if (!supported()) {
                refreshInstalledLocked()
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.Unsupported,
                )
            }
            // Automatic re-silence race: the trigger was queued
            // while something was on, but the user has since
            // turned it off (or a restore is unfinished). Re-check
            // inside the mutex, after any turn-off ahead of us has
            // finished, and drop the stale trigger instead of
            // re-silencing a just-restored phone.
            if (fromRerun && !autoWanted()) {
                refreshInstalledLocked(keepReport = true)
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.Cancelled,
                )
            }
            // ChainOff is only for a completed restore: never
            // while silenced (preset or user-added) or while a
            // restore is unfinished.
            if (operation == Operation.ChainOff &&
                (displayEnabled() || restoreIncomplete() ||
                    presetRestoreIncomplete().isNotEmpty() ||
                    customEntries().any {
                        it.enabled || it.restoreIncomplete
                    })
            ) {
                refreshInstalledLocked(keepReport = true)
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.CommandFailed,
                )
            }
            if (operation == Operation.Check) {
                // 检查中 from here until the completed snapshot
                // replaces this one; with a last result the page
                // keeps showing it whole meanwhile (no flash).
                snapshot.value = snapshot.value.copy(checking = true)
            }
            // Installed refresh and the Shizuku status check run
            // under the same mutex as the operation itself, so a
            // page poll can never interleave with commands.
            refreshInstalledLocked(keepReport = true)
            // One presence read per package for the whole
            // operation: the installed lists and every later
            // judgement (single-component presence, excluded
            // wanted components, components owing a restore)
            // all read this same snapshot. Re-reading presence
            // for exclusion could succeed where the list read
            // failed, and the dropped package then neither
            // reached the engine nor counted as excluded —
            // overall success over a component never silenced.
            val presetSelection = installedApps()
            val presetInstalled = presetSelection.apps
            val presetPresence = presetSelection.presence
            val entries = customEntries()
            val customSelection = customInstalledApps(entries)
            val customInstalled = customSelection.apps
            val customPresence = customSelection.presence
            val customEntry = customPackage?.let { pkg ->
                entries.firstOrNull { it.packageName == pkg }
            }
            val customApp = customPackage?.let { pkg ->
                customInstalled.firstOrNull { it.packageName == pkg }
            }

            // User-added operations that need no commands at all:
            // only a permission-recorded component ever gets
            // restore commands (a switched-on or mid-restore
            // component with no permission record was never
            // restricted by us, and restoring it would reopen
            // networking the user restricted themselves), and
            // proven-absent rows keep their switch and delete
            // entry. Only networking/enabled records are
            // cleared directly below, readable or not, with no
            // Shizuku demanded. An unreadable permission-
            // recorded component is the opposite: it still
            // owes a restore, so restore/delete fail and keep
            // the entry and record instead of dropping them on
            // a read failure that proves nothing.
            if (operation == Operation.CustomSilence ||
                operation == Operation.CustomRestore ||
                operation == Operation.CustomDelete
            ) {
                if (customEntry == null || customPackage == null) {
                    refreshInstalledLocked(keepReport = true)
                    return@withLock CarrierQuietActionResult(
                        false, CarrierQuietActionError.NoComponent,
                    )
                }
                val hasPermissionRecord = customRecords()
                    .hasPermissionRecord(customPackage)
                // Same read that built the installed list.
                val presence = customPresence[customPackage]
                    ?: QuietPackagePresence.Unreadable
                val needsRestore = quietCustomDeleteNeedsRestore(
                    presence = presence,
                    hasPermissionRecord = hasPermissionRecord,
                )
                when {
                    (operation == Operation.CustomRestore ||
                        operation == Operation.CustomDelete) &&
                        needsRestore && customApp == null -> {
                        // Recorded but not readable: keep the
                        // entry (restore-unfinished) and the
                        // record, report the failure, and let
                        // the user retry when it reads again.
                        updateCustomEntry(customPackage) {
                            it.copy(restoreIncomplete = true)
                        }
                        refreshInstalledLocked(
                            keepReport = false,
                            clearReadback = true,
                        )
                        return@withLock CarrierQuietActionResult(
                            false,
                            CarrierQuietActionError.RestoreIncomplete,
                        )
                    }
                    operation == Operation.CustomSilence &&
                        customApp != null &&
                        (customApp.systemIdentity ||
                            customApp.sharedUserId != null ||
                            isKeyRole(customPackage)) -> {
                        // Became a key role after being added
                        // (default launcher / dialer / SMS /
                        // keyboard, or persistent), a system
                        // identity, or a shared identity:
                        // refuse to silence it, switch stays
                        // as it was.
                        refreshInstalledLocked(keepReport = true)
                        return@withLock CarrierQuietActionResult(
                            false,
                            CarrierQuietActionError.CommandFailed,
                        )
                    }
                    operation == Operation.CustomSilence &&
                        customApp == null -> {
                        // No readable installed app. Only a proven
                        // absence may record the intent (it
                        // silences when installed again; the
                        // refresh detects the reinstall and
                        // re-runs). Any other read failure proves
                        // nothing: fail without recording intent,
                        // so the switch never claims on while
                        // nothing was silenced. Nothing claims
                        // 已静默 either way.
                        if (!quietCustomSilenceRecordsIntent(
                                presence,
                            )
                        ) {
                            refreshInstalledLocked(keepReport = true)
                            return@withLock CarrierQuietActionResult(
                                false,
                                CarrierQuietActionError.CommandFailed,
                            )
                        }
                        updateCustomEntry(customPackage) {
                            it.copy(
                                enabled = true,
                                restoreIncomplete = false,
                                firstConfirmSeen = true,
                            )
                        }
                        refreshInstalledLocked(keepReport = true)
                        return@withLock CarrierQuietActionResult(true)
                    }
                    operation == Operation.CustomRestore &&
                        !needsRestore -> {
                        // No permission record (never restricted
                        // by us) or proven absent: switch off
                        // directly, no restore commands, no
                        // Shizuku. Leftover networking/enabled
                        // records are cleared here whether the
                        // package read back or not.
                        updateCustomEntry(customPackage) {
                            it.copy(
                                enabled = false,
                                restoreIncomplete = false,
                            )
                        }
                        customRecords().clear(customPackage)
                        customRecords()
                            .clearNetworking(customPackage)
                        customRecords().clearEnabled(customPackage)
                        refreshInstalledLocked(keepReport = true)
                        return@withLock CarrierQuietActionResult(true)
                    }
                    operation == Operation.CustomDelete &&
                        !needsRestore -> {
                        saveCustomEntries(
                            entries.filter {
                                it.packageName != customPackage
                            },
                        )
                        customRecords().clear(customPackage)
                        customRecords().clearNetworking(customPackage)
                        customRecords().clearEnabled(customPackage)
                        prefs.edit()
                            .remove(installMarkerKey(customPackage))
                            .commit()
                        refreshInstalledLocked(keepReport = true)
                        return@withLock CarrierQuietActionResult(true)
                    }
                }
            }

            // One known component's own switch with nothing to
            // run: uninstalled, or already individually off with
            // no record (never restricted by us).
            if (operation == Operation.PresetSilence ||
                operation == Operation.PresetRestore
            ) {
                val presetApp = presetInstalled.firstOrNull {
                    it.packageName == customPackage
                }
                if (customPackage == null ||
                    customPackage !in QuietValidator.TARGET_PACKAGES
                ) {
                    refreshInstalledLocked(keepReport = true)
                    return@withLock CarrierQuietActionResult(
                        false, CarrierQuietActionError.NoComponent,
                    )
                }
                if (presetApp == null) {
                    // Tri-state, from the same read that built
                    // the installed list: proven absent is the
                    // only absence that may finish a restore
                    // (or report no component). An unreadable
                    // permission-recorded component still owes
                    // its restore: keep the record and the
                    // restore-unfinished mark, report failure.
                    // Only networking/enabled records owe
                    // nothing and are cleared directly below.
                    val presence = presetPresence[customPackage]
                        ?: QuietPackagePresence.Unreadable
                    if (operation == Operation.PresetRestore &&
                        presence !=
                        QuietPackagePresence.NotInstalled &&
                        presetRecords()
                            .hasPermissionRecord(customPackage)
                    ) {
                        setPresetOptOut(
                            presetOptOut() + customPackage,
                        )
                        setPresetRestoreIncomplete(
                            presetRestoreIncomplete() + customPackage,
                        )
                        setAttention(true)
                        refreshInstalledLocked(
                            keepReport = false,
                            clearReadback = true,
                        )
                        return@withLock CarrierQuietActionResult(
                            false,
                            CarrierQuietActionError.RestoreIncomplete,
                        )
                    }
                    if (operation == Operation.PresetRestore) {
                        presetRecords().clear(customPackage)
                        presetRecords()
                            .clearNetworking(customPackage)
                        presetRecords()
                            .clearEnabled(customPackage)
                        setPresetOptOut(
                            presetOptOut() + customPackage,
                        )
                        setPresetRestoreIncomplete(
                            presetRestoreIncomplete() - customPackage,
                        )
                        refreshInstalledLocked(keepReport = true)
                        return@withLock CarrierQuietActionResult(true)
                    }
                    refreshInstalledLocked(keepReport = true)
                    return@withLock CarrierQuietActionResult(
                        false,
                        if (presence ==
                            QuietPackagePresence.NotInstalled
                        ) {
                            CarrierQuietActionError.NoComponent
                        } else {
                            CarrierQuietActionError.CommandFailed
                        },
                    )
                }
                if (operation == Operation.PresetRestore &&
                    !presetRecords()
                        .hasPermissionRecord(customPackage)
                ) {
                    // No permission record: this component was
                    // never restricted by us (key-role/system
                    // skip, already restored, or only
                    // networking/enabled records from a
                    // silence that never reached its
                    // commands), so turning its switch off
                    // must not run restore commands that would
                    // reopen networking the user restricted
                    // themselves; leftover records are cleared
                    // directly. It is also the exit for a
                    // restore-incomplete intent recorded while
                    // Shizuku was down.
                    presetRecords().clear(customPackage)
                    presetRecords().clearNetworking(customPackage)
                    presetRecords().clearEnabled(customPackage)
                    setPresetOptOut(
                        presetOptOut() + customPackage,
                    )
                    setPresetRestoreIncomplete(
                        presetRestoreIncomplete() - customPackage,
                    )
                    refreshInstalledLocked(keepReport = true)
                    return@withLock CarrierQuietActionResult(true)
                }
            }

            // A component silenced here that has since become a
            // system identity (or, user-added, a shared identity)
            // still gets its restorative commands on
            // restore/delete (a permission record proves we
            // restricted it); without one it stays skipped as
            // before and its leftover records are cleared
            // directly. Silence and check never carry the flag.
            fun restoreOnly(app: SelectedApp): SelectedApp =
                if ((app.systemIdentity ||
                        (app.custom && app.sharedUserId != null)) &&
                    (if (app.custom) {
                        customRecords()
                            .hasPermissionRecord(app.packageName)
                    } else {
                        presetRecords()
                            .hasPermissionRecord(app.packageName)
                    })
                ) {
                    app.copy(restoreOnlySystemIdentity = true)
                } else {
                    app
                }
            // User-added components that became a key role are
            // never silenced; they stay wanted and show as the
            // failure reason instead of being force-stopped.
            val keyRoleCustomPackages = customInstalled
                .filter { it.keyRole != false }
                .map { it.packageName }.toSet()
            val keyRolePresetPackages = presetInstalled
                .filter { it.keyRole != false }
                .map { it.packageName }.toSet()
            // Key-role rows join a manual silence so the engine
            // names the skip in the log; a re-run excludes them
            // (the button is not offered for them alone).
            val silensableCustom = customInstalled.filter {
                !it.systemIdentity && it.sharedUserId == null &&
                    it.packageName !in keyRoleCustomPackages
            }
            // Retry-failed (circle tap while 部分成功）: only
            // wanted components not read back as silenced.
            val snapshotBefore = snapshot.value
            // Chain3 off/unreadable makes every wanted row
            // pending again, even ones reading silenced: the
            // re-run is what turns chain3 back on.
            val chainPending = snapshotBefore.chainEnabled != true
            val failedPresetPackages = snapshotBefore.wantedTargets
                .filter {
                    chainPending ||
                        it.state != CarrierQuietTargetState.Silenced
                }.map { it.packageName }.toSet()
            val failedCustomPackages = snapshotBefore.wantedCustom
                .filter {
                    chainPending ||
                        it.state != CarrierQuietTargetState.Silenced
                }.map { it.packageName }.toSet()
            val installed: List<SelectedApp> = when (operation) {
                // Master switch on silences everything: preset
                // plus every user-added component. A shared-
                // identity user-added component joins so the
                // engine names the skip and the operation
                // honestly fails instead of claiming success
                // over a component it cannot silence.
                Operation.Silence ->
                    presetInstalled + customInstalled.filter {
                        !it.systemIdentity
                    }
                // 全部恢复 sends restore commands only to
                // components holding a permission record:
                // only that proves we restricted it. A wanted
                // or mid-restore component without one was
                // never restricted by us (key-role/system
                // skip, silence never reached its commands,
                // already restored), and restoring it would
                // reopen networking and undo a force-stop the
                // user set themselves; it never enters the
                // engine, its leftover networking/enabled
                // records are cleared directly below, and its
                // switch simply turns off with the rest once
                // the recorded ones confirm.
                Operation.Restore ->
                    presetInstalled.filter { app ->
                        presetRecords()
                            .hasPermissionRecord(app.packageName)
                    }.map(::restoreOnly) +
                        customInstalled.filter { app ->
                            customRecords()
                                .hasPermissionRecord(app.packageName)
                        }.map(::restoreOnly)
                Operation.Check, Operation.ChainOff ->
                    presetInstalled + customInstalled
                Operation.CustomSilence ->
                    listOfNotNull(customApp)
                Operation.CustomRestore,
                Operation.CustomDelete ->
                    listOfNotNull(customApp?.let(::restoreOnly))
                Operation.PresetSilence ->
                    presetInstalled.filter {
                        it.packageName == customPackage
                    }
                Operation.PresetRestore ->
                    presetInstalled.filter {
                        it.packageName == customPackage
                    }.map(::restoreOnly)
                Operation.AutoSilence ->
                    (if (shouldAutoSilence()) {
                        presetInstalled.filter {
                            !it.systemIdentity &&
                                it.packageName !in presetOptOut() &&
                                it.packageName !in
                                presetRestoreIncomplete() &&
                                it.keyRole == false
                        }
                    } else {
                        emptyList()
                    }) +
                        customInstalled.filter { app ->
                            entries.firstOrNull {
                                it.packageName == app.packageName
                            }?.shouldAutoSilence == true &&
                                // Became a key role, a system
                                // identity or a shared identity
                                // since adding: never re-silence
                                // it automatically.
                                !app.systemIdentity &&
                                app.sharedUserId == null &&
                                app.keyRole == false
                        }
                Operation.Rerun ->
                    // Circle tap while 部分成功 retries only the
                    // failed ones. Unknown (never read back,
                    // e.g. just added under a master switch
                    // already on) counts as failed here so it
                    // gets its first silence. Nothing failed
                    // means nothing runs.
                    presetInstalled.filter {
                        it.packageName in failedPresetPackages &&
                            it.keyRole == false
                    } + silensableCustom.filter { app ->
                        app.packageName in failedCustomPackages &&
                            entries.firstOrNull {
                                it.packageName == app.packageName
                            }?.shouldAutoSilence == true
                    }
            }
            // Wanted components the selection above never
            // sends to the engine: a user-added component that
            // became a system identity (filtered out of a
            // master silence), one that cannot be read at all
            // (absent from the installed list, absence not
            // proven), a preset component that cannot be read,
            // and — on the automatic/re-run paths, which
            // filter them out instead of letting the engine
            // name the skip — shared-identity and key-role
            // user-added components and key-role preset ones.
            // Judging success on the executable remainder
            // alone reported success over these while they sat
            // unsilenced, so a non-empty set fails the
            // operation and raises attention below. Proven-
            // absent components are not in the set: their
            // switch-on intent silences on reinstall. A preset
            // system-identity component is not in the set
            // either: it is a known component this feature
            // deliberately skips on such a device, counted
            // separately in the summary, unlike a user-added
            // component the user explicitly picked.
            val presetInstalledPackages = presetInstalled
                .map { it.packageName }.toSet()
            val customInstalledPackages = customInstalled
                .map { it.packageName }.toSet()
            // Dropped by the installed-list read and not
            // proven absent in that same read: excluded.
            // Judging this on a fresh presence read let a
            // package the list dropped slip past both the
            // engine and the excluded set when the second
            // read happened to succeed.
            val unreadablePresetPackages =
                quietExcludedNotInstalledPackages(
                    loadTargets().map { it.packageName },
                    presetInstalledPackages,
                    presetPresence,
                )
            val unreadableCustomPackages =
                quietExcludedNotInstalledPackages(
                    entries.map { it.packageName },
                    customInstalledPackages,
                    customPresence,
                )
            val presetSystemPackages = presetInstalled
                .filter { it.systemIdentity }
                .map { it.packageName }.toSet()
            val systemCustomPackages = customInstalled
                .filter { it.systemIdentity }
                .map { it.packageName }.toSet()
            val sharedCustomPackages = customInstalled
                .filter {
                    !it.systemIdentity && it.sharedUserId != null
                }
                .map { it.packageName }.toSet()
            val excludedCustomPackages = systemCustomPackages +
                sharedCustomPackages + keyRoleCustomPackages +
                unreadableCustomPackages
            val wantedExcludedPackages: Set<String> =
                when (operation) {
                    // Master on wants every preset component
                    // and every user-added one; shared/key-role
                    // user-added rows do reach the engine here
                    // and fail there, so only the ones that
                    // never reach it count here.
                    Operation.Silence ->
                        unreadablePresetPackages +
                            entries.map { it.packageName }
                                .filter { pkg ->
                                    pkg in systemCustomPackages ||
                                        pkg in
                                        unreadableCustomPackages
                                }
                    Operation.AutoSilence -> {
                        val presetWantedExcluded =
                            if (shouldAutoSilence()) {
                                loadTargets()
                                    .map { it.packageName }
                                    .filter { pkg ->
                                        pkg !in presetOptOut() &&
                                            pkg !in
                                            presetRestoreIncomplete() &&
                                            (pkg in
                                                unreadablePresetPackages ||
                                                pkg in
                                                keyRolePresetPackages)
                                    }.toSet()
                            } else {
                                emptySet()
                            }
                        presetWantedExcluded + entries
                            .filter { it.shouldAutoSilence }
                            .map { it.packageName }
                            .filter { pkg ->
                                pkg in excludedCustomPackages
                            }
                    }
                    Operation.Rerun ->
                        failedPresetPackages.filter { pkg ->
                            pkg in unreadablePresetPackages ||
                                pkg in keyRolePresetPackages
                        }.toSet() + entries
                            .filter { it.shouldAutoSilence }
                            .map { it.packageName }
                            .filter { pkg ->
                                pkg in excludedCustomPackages
                            }
                    else -> emptySet()
                }
            // Summary notes, appended to whatever summary the
            // page is showing (a fresh report summary, or the
            // kept one on an early return): excluded wanted
            // components block full success and are named;
            // preset system-identity components do not block
            // it (the circle counts them the same way) and
            // are named as skipped, never as silenced. A
            // master silence's report summary already counts
            // the preset system skip, so only the automatic /
            // re-run paths, whose selection filters them out
            // before the engine, append it here.
            fun appendSummaryNote(note: String?) {
                if (note.isNullOrEmpty()) return
                val current = snapshot.value
                if (note in current.summary) return
                snapshot.value = current.copy(
                    summary = current.summary + note,
                )
            }
            fun appendExcludedSummaryNotes() {
                appendSummaryNote(
                    quietExcludedSummaryNote(
                        wantedExcludedPackages.size,
                    ),
                )
                if ((operation == Operation.AutoSilence ||
                        operation == Operation.Rerun) &&
                    shouldAutoSilence()
                ) {
                    appendSummaryNote(
                        quietPresetSystemSkippedSummaryNote(
                            presetSystemPackages.size,
                        ),
                    )
                }
            }
            // Permission-recorded components a 全部恢复 could
            // not read: not in the selection above, and not
            // proven absent in the same presence read either.
            // They still owe their restore, so the operation
            // cannot succeed over them, their records and
            // restore-unfinished marks stay, and the user
            // retries when they read again. Proven-absent
            // recorded components owe nothing (their records
            // were dropped with the uninstall reading), and
            // neither do components holding only networking/
            // enabled records, readable or not.
            val owingUnreadablePreset: Set<String> =
                if (operation == Operation.Restore) {
                    quietOwingRestorePackages(
                        loadTargets().map { it.packageName },
                        installed.map { it.packageName }.toSet(),
                        loadTargets().map { it.packageName }
                            .filter {
                                presetRecords()
                                    .hasPermissionRecord(it)
                            }.toSet(),
                        presetPresence,
                    )
                } else {
                    emptySet()
                }
            val owingUnreadableCustom: Set<String> =
                if (operation == Operation.Restore) {
                    quietOwingRestorePackages(
                        entries.map { it.packageName },
                        installed.map { it.packageName }.toSet(),
                        entries.map { it.packageName }
                            .filter {
                                customRecords()
                                    .hasPermissionRecord(it)
                            }.toSet(),
                        customPresence,
                    )
                } else {
                    emptySet()
                }
            val owingUnreadable =
                owingUnreadablePreset + owingUnreadableCustom
            if (operation == Operation.Restore) {
                // Leftover networking/enabled records with no
                // permission record: the silence never reached
                // its commands, so clear them directly here —
                // no engine run, no Shizuku, no package read
                // demanded — instead of letting them block
                // 全部恢复 or a later delete, or be reused as
                // stale originals by the next silence. This
                // runs even when other components still owe a
                // real restore: these owe nothing either way.
                for (pkg in quietLeftoverRecordsToClear(
                    loadTargets().map { it.packageName },
                    loadTargets().map { it.packageName }
                        .filter {
                            presetRecords()
                                .hasPermissionRecord(it)
                        }.toSet(),
                    presetRecords().recordedPackages(),
                )) {
                    presetRecords().clear(pkg)
                    presetRecords().clearNetworking(pkg)
                    presetRecords().clearEnabled(pkg)
                }
                for (pkg in quietLeftoverRecordsToClear(
                    entries.map { it.packageName },
                    entries.map { it.packageName }
                        .filter {
                            customRecords()
                                .hasPermissionRecord(it)
                        }.toSet(),
                    customRecords().recordedPackages(),
                )) {
                    customRecords().clear(pkg)
                    customRecords().clearNetworking(pkg)
                    customRecords().clearEnabled(pkg)
                }
            }
            if (operation == Operation.Restore &&
                installed.isEmpty() && owingUnreadable.isEmpty()
            ) {
                // Nothing permission-recorded is left to
                // restore (every component was uninstalled,
                // already restored, or never restricted by
                // us; leftover networking/enabled records were
                // cleared directly above): the switch can
                // always be turned off, with or without
                // Shizuku. Records of absent components were
                // already dropped by the refresh above.
                setEnabled(false)
                setRestoreIncomplete(false)
                setPresetOptOut(emptySet())
                setPresetRestoreIncomplete(emptySet())
                setAttention(false)
                saveCustomEntries(entries.map {
                    it.copy(enabled = false, restoreIncomplete = false)
                })
                refreshInstalledLocked(keepReport = true)
                // A preset system-identity component skipped
                // here does not block this success, and the
                // summary names the skip.
                appendSummaryNote(
                    quietPresetSystemSkippedSummaryNote(
                        presetSystemPackages.size,
                    ),
                )
                return@withLock CarrierQuietActionResult(true)
            }
            // Retry-failed with nothing failed: no commands,
            // no Shizuku demand, already all silenced. A
            // wanted-but-excluded component (system/shared
            // identity, unreadable, key role) is not nothing:
            // it stays unsilenced, so the re-run fails and
            // attention is raised instead of claiming success
            // over the empty selection.
            if (operation == Operation.Rerun && installed.isEmpty()) {
                if (wantedExcludedPackages.isNotEmpty()) {
                    setAttention(true)
                }
                refreshInstalledLocked(keepReport = true)
                appendExcludedSummaryNotes()
                val nothingOwed =
                    failedCustomPackages.isEmpty() &&
                        failedPresetPackages.isEmpty() &&
                        wantedExcludedPackages.isEmpty()
                return@withLock CarrierQuietActionResult(
                    nothingOwed,
                    if (nothingOwed) {
                        CarrierQuietActionError.None
                    } else {
                        // Failed rows exist but none may be
                        // silenced (key role): say so via
                        // failure, rows name the reason.
                        CarrierQuietActionError.CommandFailed
                    },
                )
            }
            // Check and ChainOff still run with no component left:
            // the chain3 master-switch state must stay readable
            // (and closable) after every component is deleted.
            if (installed.isEmpty() &&
                operation == Operation.Silence
            ) {
                if (wantedExcludedPackages.isNotEmpty()) {
                    setAttention(true)
                }
                refreshInstalledLocked(keepReport = true)
                appendExcludedSummaryNotes()
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.NoComponent,
                )
            }
            if (installed.isEmpty() &&
                operation == Operation.AutoSilence
            ) {
                // Everything wanted on is uninstalled right now;
                // nothing to do and nothing to claim. Unless a
                // wanted component was excluded (unreadable,
                // system/shared identity, key role): that one
                // is installed and unsilenced, so this fails
                // with attention instead of reporting success.
                if (wantedExcludedPackages.isNotEmpty()) {
                    setAttention(true)
                    refreshInstalledLocked(keepReport = true)
                    appendExcludedSummaryNotes()
                    return@withLock CarrierQuietActionResult(
                        false,
                        CarrierQuietActionError.CommandFailed,
                    )
                }
                refreshInstalledLocked(keepReport = true)
                appendExcludedSummaryNotes()
                return@withLock CarrierQuietActionResult(true)
            }
            // 全部恢复 intent marking, shared by the
            // Shizuku-not-ready path, the pre-command intent
            // write and the exception path: recorded readable
            // components plus recorded unreadable ones all stay
            // restore-unfinished until a read-back confirms
            // them; a recorded user-added component is marked
            // even if its switch was already off.
            fun markRestoreIncompleteIntent() {
                setRestoreIncomplete(true)
                setPresetRestoreIncomplete(
                    presetRestoreIncomplete() +
                        installed.filter { !it.custom }
                            .map { it.packageName } +
                        owingUnreadablePreset,
                )
                saveCustomEntries(customEntries().map {
                    if (it.enabled || it.restoreIncomplete ||
                        it.packageName in owingUnreadableCustom ||
                        installed.any { app ->
                            app.custom &&
                                app.packageName == it.packageName
                        }
                    ) {
                        it.copy(restoreIncomplete = true)
                    } else {
                        it
                    }
                })
            }
            if (CallDndShizukuClient.status() != CallDndShizukuStatus.Ready) {
                // Shizuku not ready: a closing intent is still
                // persisted right now. The restore is marked
                // unfinished (switch displays off, records kept,
                // nothing re-silences automatically when Shizuku
                // comes back), and the page offers 再次关闭恢复 /
                // 全部恢复 to finish it. Dropping the intent here
                // used to leave the switch on and let the next
                // Shizuku start re-silence against the user's
                // just-expressed wish.
                when (operation) {
                    Operation.Restore -> {
                        markRestoreIncompleteIntent()
                        setAttention(true)
                    }
                    Operation.CustomRestore,
                    Operation.CustomDelete -> customPackage?.let { pkg ->
                        updateCustomEntry(pkg) {
                            it.copy(restoreIncomplete = true)
                        }
                    }
                    Operation.PresetRestore -> customPackage?.let { pkg ->
                        setPresetOptOut(presetOptOut() + pkg)
                        setPresetRestoreIncomplete(
                            presetRestoreIncomplete() + pkg,
                        )
                        setAttention(true)
                    }
                    Operation.Silence, Operation.PresetSilence -> {
                        if (operation == Operation.Silence) {
                            setAttention(true)
                        }
                    }
                    Operation.Rerun -> {
                        if (shouldAutoSilence() &&
                            presetInstalled.isNotEmpty()
                        ) {
                            setAttention(true)
                        }
                    }
                    else -> Unit
                }
                // No read-back happened: stale 已静默 (and its
                // summary/log) must not survive any operation
                // that could not read the real state, check,
                // closing attempt or silence alike.
                refreshInstalledLocked(
                    keepReport = false,
                    clearReadback = true,
                )
                // 检查到此结束（没读到真实状态）：落到确定
                // 状态，不让页面永久显示检查中。红字名单按
                // 未知状态如实列，开关关着/无组件时为空。
                snapshot.value = snapshot.value.copy(
                    checking = false,
                    hasCheckResult = true,
                )
                return@withLock CarrierQuietActionResult(
                    false, CarrierQuietActionError.ShizukuNotReady,
                )
            }

            // Capture a custom restore's expected end state before
            // the engine runs: a confirmed restore clears the
            // records, so afterwards they can no longer be read.
            val isCustomOperation =
                operation == Operation.CustomSilence ||
                    operation == Operation.CustomRestore ||
                    operation == Operation.CustomDelete
            val customRecorded = if (isCustomOperation) {
                customPackage?.let { customRecords().get(it) }
            } else {
                null
            }
            val customExpectedNetworking = if (isCustomOperation) {
                customPackage?.let {
                    customRecords().getNetworking(it)
                } ?: NetworkingState.ALLOW
            } else {
                NetworkingState.ALLOW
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
                    setPresetOptOut(emptySet())
                    setPresetRestoreIncomplete(emptySet())
                    // Master on resets individual offs: every
                    // user-added component joins.
                    saveCustomEntries(customEntries().map {
                        it.copy(
                            enabled = true,
                            restoreIncomplete = false,
                            firstConfirmSeen = true,
                        )
                    })
                }
                Operation.Restore -> markRestoreIncompleteIntent()
                Operation.CustomSilence -> customPackage?.let { pkg ->
                    updateCustomEntry(pkg) {
                        it.copy(
                            enabled = true,
                            restoreIncomplete = false,
                            firstConfirmSeen = true,
                        )
                    }
                }
                Operation.CustomRestore, Operation.CustomDelete ->
                    customPackage?.let { pkg ->
                        updateCustomEntry(pkg) {
                            it.copy(restoreIncomplete = true)
                        }
                    }
                Operation.PresetSilence -> customPackage?.let { pkg ->
                    setPresetOptOut(presetOptOut() - pkg)
                    setPresetRestoreIncomplete(
                        presetRestoreIncomplete() - pkg,
                    )
                }
                Operation.PresetRestore -> customPackage?.let { pkg ->
                    setPresetOptOut(presetOptOut() + pkg)
                    setPresetRestoreIncomplete(
                        presetRestoreIncomplete() + pkg,
                    )
                }
                // Rerun writes no switch at all: the master
                // switch stays exactly as it was (on, off, or
                // mid-restore), and custom switches are already
                // on for everything it runs.
                Operation.Check, Operation.ChainOff,
                Operation.AutoSilence, Operation.Rerun -> Unit
            }
            refreshInstalledLocked(keepReport = true)

            val customPackages = entries.map { it.packageName }.toSet()
            val logLines = mutableListOf<String>()
            val report = try {
                CallDndShizukuClient.withCommandService(
                    log = { logLines += it },
                ) { session ->
                    // Register the user-added list with the
                    // privileged process for this session: it
                    // only ever touches preset packages plus
                    // these, each still pattern- and
                    // never-package-checked there.
                    val registered = session.execute(
                        "quiet-custom-register", 0,
                        customPackages.joinToString(","),
                    )
                    val involvesCustom = installed.any { it.custom }
                    if (involvesCustom && registered.exitCode != 0) {
                        throw IllegalStateException(
                            "custom package registration rejected",
                        )
                    }
                    val executor = CommandExecutor { command ->
                        val mapped = QuietValidator.operationFor(
                            command, customPackages,
                        )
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
                        executor,
                        CompositeRecords(
                            presetRecords(), customRecords(),
                            customPackages,
                        ),
                        stoppedReader = { pkg ->
                            rawPackageInfo(pkg)?.applicationInfo
                                ?.let { info ->
                                    (info.flags and
                                        ApplicationInfo.FLAG_STOPPED) != 0
                                }
                        },
                        enabledReader = { pkg ->
                            rawPackageInfo(pkg)?.applicationInfo
                                ?.enabled
                        },
                        // Tight re-read immediately before each
                        // package's silence commands: key role,
                        // enabled state, identity and requested
                        // permissions as they are now, not as
                        // they were at selection time.
                        preSilenceReread = { app ->
                            rereadSelectedApp(app)
                        },
                    )
                    when (operation) {
                        Operation.Silence, Operation.CustomSilence,
                        Operation.AutoSilence, Operation.Rerun,
                        Operation.PresetSilence ->
                            engine.silence(installed)
                        Operation.Restore, Operation.CustomRestore,
                        Operation.CustomDelete,
                        Operation.PresetRestore ->
                            engine.restore(installed)
                        Operation.Check -> engine.check(installed)
                        Operation.ChainOff -> engine.chainOff(installed)
                    }
                }
            } catch (error: Exception) {
                if (operation == Operation.Silence ||
                    operation == Operation.Restore ||
                    (operation == Operation.AutoSilence &&
                        shouldAutoSilence()) ||
                    (operation == Operation.Rerun &&
                        shouldAutoSilence() &&
                        presetInstalled.isNotEmpty())
                ) {
                    setAttention(true)
                }
                if (operation == Operation.Restore) {
                    markRestoreIncompleteIntent()
                }
                if ((operation == Operation.CustomRestore ||
                        operation == Operation.CustomDelete) &&
                    customPackage != null
                ) {
                    updateCustomEntry(customPackage) {
                        it.copy(restoreIncomplete = true)
                    }
                }
                if (operation == Operation.PresetRestore &&
                    customPackage != null
                ) {
                    setPresetOptOut(presetOptOut() + customPackage)
                    setPresetRestoreIncomplete(
                        presetRestoreIncomplete() + customPackage,
                    )
                    setAttention(true)
                }
                // The operation threw: whatever the real state
                // is now, it was not read back. Clear the old
                // read-back to Unknown instead of leaving a
                // stale 已静默 on screen.
                refreshInstalledLocked(
                    keepReport = false,
                    clearReadback = true,
                )
                return@withLock CarrierQuietActionResult(
                    false,
                    if (operation == Operation.Restore ||
                        operation == Operation.CustomRestore ||
                        operation == Operation.CustomDelete ||
                        operation == Operation.PresetRestore
                    ) {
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
            // Restore completion is the engine's read-back verdict
            // （恢复确认 step): networking, recorded permissions,
            // enabled state and the force-stop flag all read back
            // restored. Anything unreadable stays unfinished.
            fun restoreConfirmedOk(packageName: String): Boolean =
                report.steps.any {
                    it.packageName == packageName &&
                        it.action == "恢复确认" && it.success
                }
            val customRestoreOk =
                customPackage?.let { restoreConfirmedOk(it) } == true
            val restoreOperation = operation == Operation.Restore ||
                operation == Operation.CustomRestore ||
                operation == Operation.CustomDelete ||
                operation == Operation.PresetRestore
            val wantedKeyRoleBlocked =
                (operation == Operation.Silence &&
                    (keyRoleCustomPackages.isNotEmpty() ||
                        keyRolePresetPackages.isNotEmpty())) ||
                    (operation == Operation.Rerun &&
                        (failedCustomPackages.any {
                            it in keyRoleCustomPackages
                        } || failedPresetPackages.any {
                            it in keyRolePresetPackages
                        }))
            // A wanted component excluded from the engine
            // (unreadable, or a user-added component that
            // became a system/shared identity) is not silenced
            // no matter how clean the executable remainder
            // reads back: never success over it.
            val success = wantedExcludedPackages.isEmpty() &&
                !wantedKeyRoleBlocked &&
                (restoreOperation ||
                report.failedSteps == 0) &&
                when (operation) {
                    Operation.Silence, Operation.CustomSilence,
                    Operation.AutoSilence, Operation.Rerun,
                    Operation.PresetSilence ->
                        report.chainEnabled == true &&
                            executableStates.isNotEmpty() &&
                            executableStates.all {
                                quietStatus(
                                    it, report.chainEnabled,
                                ) == QuietStatus.SILENCED
                            }
                    Operation.Restore ->
                        // A recorded component that could not
                        // even be read still owes its restore:
                        // never success over it.
                        owingUnreadable.isEmpty() &&
                            executableStates.all {
                                restoreConfirmedOk(it.packageName)
                            }
                    Operation.CustomRestore, Operation.CustomDelete,
                    Operation.PresetRestore ->
                        customRestoreOk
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
            when (operation) {
                Operation.Restore -> {
                    if (success) {
                        setEnabled(false)
                        setRestoreIncomplete(false)
                        setPresetOptOut(emptySet())
                        setPresetRestoreIncomplete(emptySet())
                        saveCustomEntries(customEntries().map {
                            it.copy(
                                enabled = false,
                                restoreIncomplete = false,
                            )
                        })
                    } else {
                        setRestoreIncomplete(true)
                        setAttention(true)
                        setPresetRestoreIncomplete(
                            installed.filter { !it.custom }
                                .map { it.packageName }
                                .filter { !restoreConfirmedOk(it) }
                                .toSet() + owingUnreadablePreset,
                        )
                        // Per-component: confirmed restored ones
                        // switch off; the rest stay unfinished,
                        // recorded unreadable ones included.
                        saveCustomEntries(customEntries().map {
                            when {
                                restoreConfirmedOk(it.packageName) ->
                                    it.copy(
                                        enabled = false,
                                        restoreIncomplete = false,
                                    )
                                it.enabled || it.restoreIncomplete ||
                                    it.packageName in
                                    owingUnreadableCustom ->
                                    it.copy(restoreIncomplete = true)
                                else -> it
                            }
                        })
                    }
                }
                Operation.CustomRestore -> customPackage?.let { pkg ->
                    updateCustomEntry(pkg) {
                        if (success) {
                            it.copy(
                                enabled = false,
                                restoreIncomplete = false,
                            )
                        } else {
                            it.copy(restoreIncomplete = true)
                        }
                    }
                }
                Operation.CustomDelete -> customPackage?.let { pkg ->
                    if (success) {
                        // Restore confirmed: now the entry and
                        // its records may really go.
                        saveCustomEntries(
                            customEntries().filter {
                                it.packageName != pkg
                            },
                        )
                        customRecords().clear(pkg)
                        customRecords().clearNetworking(pkg)
                        customRecords().clearEnabled(pkg)
                        prefs.edit()
                            .remove(installMarkerKey(pkg))
                            .commit()
                    } else {
                        updateCustomEntry(pkg) {
                            it.copy(restoreIncomplete = true)
                        }
                    }
                }
                Operation.PresetRestore -> customPackage?.let { pkg ->
                    if (success) {
                        setPresetRestoreIncomplete(
                            presetRestoreIncomplete() - pkg,
                        )
                    } else {
                        setPresetOptOut(presetOptOut() + pkg)
                        setPresetRestoreIncomplete(
                            presetRestoreIncomplete() + pkg,
                        )
                        setAttention(true)
                    }
                }
                else -> Unit
            }
            applyReport(report, operation)
            if (wantedExcludedPackages.isNotEmpty()) {
                // applyReport judged attention on the report
                // alone, where the excluded components never
                // appear; raise it here, in the persisted flag
                // and the snapshot the page is already showing,
                // and name the count in the summary so the
                // prompt is not a bare flag. Excluded wanted
                // components already kept success false above:
                // never a full success over them.
                setAttention(true)
                snapshot.value = snapshot.value.copy(
                    attention = true,
                )
            }
            appendExcludedSummaryNotes()
            if (operation == Operation.Restore) {
                // Preset system-identity components that held
                // no permission record never entered the
                // engine and do not block this restore; name
                // the skip in the summary. (One that did hold
                // a record was selected and restored for real,
                // so it is not counted here.)
                val selectedPackages = installed
                    .map { it.packageName }.toSet()
                appendSummaryNote(
                    quietPresetSystemSkippedSummaryNote(
                        presetSystemPackages.count {
                            it !in selectedPackages
                        },
                    ),
                )
            }
            if (restoreOperation && !success &&
                report.steps.any {
                    it.action == "打开联网限制总开关" && it.success
                }
            ) {
                // The restore pre-opened the global chain3
                // switch and still did not finish: it is not
                // rolled back, and the summary states the
                // standing effect (the log step names it too),
                // instead of leaving it silent. This also
                // covers a restore the engine confirmed but
                // that failed here over an unreadable owing
                // component the engine never saw.
                appendSummaryNote(
                    quietChainOpenedNotRolledBackNote(
                        report.chainEnabled,
                    ),
                )
            }
            if (fromRerun && !success && shouldAutoSilence()) {
                setAttention(true)
            }
            CarrierQuietActionResult(
                success,
                when {
                    success -> CarrierQuietActionError.None
                    operation == Operation.Restore ||
                        operation == Operation.CustomRestore ||
                        operation == Operation.CustomDelete ||
                        operation == Operation.PresetRestore ->
                        CarrierQuietActionError.RestoreIncomplete
                    else -> CarrierQuietActionError.CommandFailed
                },
            )
        }.getOrElse {
            // Same rule as the inner exception path: no
            // read-back happened, so no stale 已静默 survives.
            runCatching {
                refreshInstalledLocked(
                    keepReport = false,
                    clearReadback = true,
                )
                // The operation failed: that is a completed
                // result, so the red list may show instead of
                // a stuck 检查中.
                snapshot.value = snapshot.value.copy(
                    checking = false,
                    hasCheckResult = true,
                )
            }
            CarrierQuietActionResult(
                false, CarrierQuietActionError.CommandFailed,
            )
        }
    }


    private fun stateDetail(state: PackageState): String =
        buildString {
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
        }

    /** Which item keeps a component from silenced, for the
     *  list under the circle: 联网 / 权限 / 进程. A health
     *  component that reads partial a minute after silencing
     *  is usually its process running again (networking still
     *  denied, permissions still off) — named here instead
     *  of a bare 部分成功. */
    private fun stuckReason(
        state: PackageState,
        chainEnabled: Boolean?,
    ): String {
        if (quietStatus(state, chainEnabled) ==
            QuietStatus.SILENCED
        ) {
            return ""
        }
        val parts = mutableListOf<String>()
        if (chainEnabled != true &&
            state.networking == NetworkingState.DENY
        ) {
            parts += if (chainEnabled == false) {
                "联网限制总开关未打开"
            } else {
                "联网限制总开关读不到"
            }
        }
        when (state.networking) {
            NetworkingState.ALLOW -> parts += "联网未限制"
            NetworkingState.UNKNOWN -> parts += "联网状态读不到"
            NetworkingState.DENY -> Unit
        }
        val granted = state.permissions.filter {
            it.requested && it.granted == true
        }
        if (granted.isNotEmpty()) {
            parts += "权限未收回（" + granted.joinToString("、") {
                QuietPermissions.displayName(it.permission)
            } + "）"
        } else if (state.permissions.any {
                it.requested && it.granted == null
            }
        ) {
            parts += "权限读不到"
        }
        val pids = state.runningPids
        when {
            pids == null -> parts += "进程状态读不到"
            pids.isNotEmpty() -> parts += "进程运行中"
        }
        return parts.joinToString("，")
    }

    private fun targetStateOf(
        state: PackageState,
        chainEnabled: Boolean?,
    ): CarrierQuietTargetState = when {
        state.systemSkipped ->
            CarrierQuietTargetState.SystemSkipped
        else -> when (quietStatus(state, chainEnabled)) {
            QuietStatus.SILENCED -> CarrierQuietTargetState.Silenced
            QuietStatus.PARTIAL -> CarrierQuietTargetState.Partial
            QuietStatus.NOT_SILENCED ->
                CarrierQuietTargetState.NotSilenced
            QuietStatus.UNKNOWN -> CarrierQuietTargetState.Unknown
        }
    }

    private fun applyReport(report: OperationReport, operation: Operation) {
        val previous = snapshot.value
        val statesByPackage = report.states.associateBy { it.packageName }
        val customPackages =
            customEntries().map { it.packageName }.toSet()
        val freshTargets = targetUis()
        val freshCustom = customUis()
        // Packages this report read back are fresh again; a
        // package installed/updated but not covered keeps no
        // old state (it belongs to the old install). Only the
        // snapshot taken here is consumed: an install callback
        // landing during this report adds its package after the
        // snapshot and stays pending for the next refresh.
        val consumedUnknown = installUnknownPackages.toSet()
            .intersect(statesByPackage.keys)
        installChangedPackages.removeAll(statesByPackage.keys)
        quietRemoveConsumedPackages(
            installUnknownPackages, consumedUnknown,
        )
        val stalePackages = installChangedPackages.toSet() +
            installUnknownPackages.toSet()
        // Rows this report did not cover: a whole-scope
        // operation （全部静默/全部恢复/检查/关总开关） was
        // supposed to read every installed row, so an
        // uncovered one (unreadable at selection, newly
        // installed mid-operation) drops to Unknown instead
        // of carrying a stale 已静默 the operation never
        // verified. A narrow operation (one component, a
        // re-run of the failed ones, an automatic re-silence)
        // leaves the rows it never touched at their last real
        // state. Unreadable and shared/system rows never
        // carry an old state either way.
        val wholeScope = operation == Operation.Silence ||
            operation == Operation.Restore ||
            operation == Operation.Check ||
            operation == Operation.ChainOff
        val targets = freshTargets.map { ui ->
            val state = statesByPackage[ui.packageName]
            val old = previous.targets.firstOrNull {
                it.packageName == ui.packageName
            }
            when {
                state == null ->
                    if (!wholeScope && old != null &&
                        old.installed == ui.installed &&
                        !ui.unreadable &&
                        ui.packageName !in stalePackages &&
                        ui.state !=
                        CarrierQuietTargetState.SystemSkipped
                    ) {
                        ui.copy(
                            state = old.state,
                            detail = old.detail,
                            stuckReason = old.stuckReason,
                        )
                    } else {
                        ui
                    }
                state.systemSkipped -> ui.copy(
                    state = CarrierQuietTargetState.SystemSkipped,
                    detail = "${state.networkingDetail}，" +
                        "不做任何处理",
                )
                else -> ui.copy(
                    state = targetStateOf(state, report.chainEnabled),
                    detail = stateDetail(state),
                    stuckReason = stuckReason(state, report.chainEnabled),
                )
            }
        }
        val custom = freshCustom.map { ui ->
            val state = statesByPackage[ui.packageName]
            val old = previous.custom.firstOrNull {
                it.packageName == ui.packageName
            }
            when {
                !ui.installed -> ui.copy(
                    state = CarrierQuietTargetState.NotInstalled,
                    detail = "",
                )
                ui.sharedIdentity -> ui.copy(
                    // Excluded, explained, never silenced and
                    // never carrying an old read-back.
                    state = CarrierQuietTargetState.Unknown,
                    detail = ui.detail.ifEmpty {
                        "共享身份，已跳过，不做任何处理"
                    },
                    stuckReason = ui.stuckReason.ifEmpty {
                        "与其它应用共享身份，不能静默，" +
                            "不计入静默数量"
                    },
                )
                state == null ->
                    if (!wholeScope && old != null &&
                        old.installed && !ui.unreadable &&
                        ui.packageName !in stalePackages &&
                        ui.state !=
                        CarrierQuietTargetState.SystemSkipped
                    ) {
                        ui.copy(
                            state = old.state,
                            detail = old.detail,
                            stuckReason = old.stuckReason,
                        )
                    } else {
                        ui
                    }
                state.systemSkipped -> ui.copy(
                    state = CarrierQuietTargetState.SystemSkipped,
                    detail = "${state.networkingDetail}，" +
                        "不做任何处理",
                )
                else -> ui.copy(
                    state = targetStateOf(state, report.chainEnabled),
                    detail = stateDetail(state),
                    stuckReason = stuckReason(state, report.chainEnabled),
                )
            }
        }
        // The summary line belongs to the preset section: count
        // preset states only, and keep the previous summary for
        // a user-added-only operation.
        val presetStates = report.states.filter {
            it.packageName !in customPackages
        }
        // Summary counts everything the operation ran on
        // (preset + user-added): the boss screenshot read
        // 已静默 0 个 under a 12/12 circle because only the
        // preset side was counted here.
        // A check reads every installed component, including
        // individually-off ones; the summary counts only the
        // wanted ones so it cannot contradict the circle.
        val wantedPackages = targets.filter {
            it.enabled && !it.restoreIncomplete
        }.map { it.packageName }.toSet() + custom.filter {
            it.enabled && !it.restoreIncomplete
        }.map { it.packageName }.toSet()
        val summaryStates = if (operation == Operation.Check) {
            report.states.filter {
                it.packageName in wantedPackages ||
                    it.systemSkipped
            }
        } else {
            report.states
        }
        val counts = quietCounts(summaryStates, report.chainEnabled)
        val silenced = counts.silenced
        // A re-run with the master switch off ran user-added
        // components only, so it keeps the preset summary too.
        val customOnly = operation == Operation.CustomSilence ||
            operation == Operation.CustomRestore ||
            operation == Operation.CustomDelete ||
            operation == Operation.PresetSilence ||
            operation == Operation.PresetRestore
        val summary = if (customOnly) {
            previous.summary
        } else {
            buildString {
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
        }
        val executableCount =
            summaryStates.size - counts.systemSkipped
        val attention = when (operation) {
            Operation.Silence ->
                report.failedSteps > 0 ||
                    report.chainEnabled != true ||
                    silenced != executableCount
            Operation.AutoSilence ->
                if (shouldAutoSilence()) {
                    presetStates.isNotEmpty() &&
                        (report.chainEnabled != true ||
                            silenced != executableCount)
                } else {
                    prefs.getBoolean(KEY_ATTENTION, false)
                }
            // Attention is the preset flag. A re-run that
            // included preset components (master switch on)
            // judges it like Silence, on preset states only; a
            // custom-only re-run never moves it either way — a
            // custom failure shows on its row and through
            // customAttention, and the result already failed.
            Operation.Rerun ->
                if (report.states.isNotEmpty()) {
                    report.failedSteps > 0 ||
                        report.chainEnabled != true ||
                        silenced != executableCount
                } else {
                    prefs.getBoolean(KEY_ATTENTION, false)
                }
            // A completed restore clears attention even when a
            // system-skipped component is present: skipped was
            // never restricted and is not a failure.
            Operation.Restore -> restoreIncomplete() ||
                presetRestoreIncomplete().isNotEmpty()
            Operation.Check ->
                restoreIncomplete() ||
                    presetRestoreIncomplete().isNotEmpty() ||
                    targets.any {
                        it.enabled && !it.restoreIncomplete &&
                            it.state !=
                            CarrierQuietTargetState.SystemSkipped &&
                            it.state !=
                            CarrierQuietTargetState.Silenced
                    } || custom.any {
                        it.enabled && !it.restoreIncomplete &&
                            it.installed &&
                            it.state !=
                            CarrierQuietTargetState.Silenced
                    }
            Operation.ChainOff -> restoreIncomplete() ||
                presetRestoreIncomplete().isNotEmpty()
            // A user-added operation never moves the preset
            // attention flag.
            Operation.CustomSilence, Operation.CustomRestore,
            Operation.CustomDelete ->
                prefs.getBoolean(KEY_ATTENTION, false)
            Operation.PresetSilence ->
                report.failedSteps > 0 ||
                    report.chainEnabled != true ||
                    silenced != executableCount
            Operation.PresetRestore ->
                presetRestoreIncomplete().isNotEmpty()
        }
        setAttention(attention)
        snapshot.value = CarrierQuietUiSnapshot(
            supported = supported(),
            enabled = displayEnabled(),
            restoreIncomplete = restoreIncomplete(),
            targets = targets,
            custom = custom,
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
            checking = false,
            hasCheckResult = true,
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
    private fun refreshInstalledLocked(
        keepReport: Boolean = false,
        clearReadback: Boolean = false,
    ) {
        runCatching {
            // 1.7.43 master-switch migration: user-added
            // components switched on under the old independent
            // model mean the master switch is on and governs
            // everything (boss device: custom 12 on, master
            // off, circle claimed 已静默 while vivo was not).
            if (!enabled() && !restoreIncomplete() &&
                customEntries().any { it.shouldAutoSilence }
            ) {
                setEnabled(true)
            }
            val previous = snapshot.value
            val fresh = targetUis()
            val freshCustom = customUis()
            // Packages installed/updated since the last read-back
            // (callback-reported, or firstInstallTime marker
            // changed — the startup fallback) keep no old state:
            // the previous Silenced belongs to the old install.
            // They read Unknown until the re-silence (or a check)
            // reads the new install back.
            val unknownSnapshot = installUnknownPackages.toSet()
            val stalePackages = installChangedPackages.toSet() +
                unknownSnapshot
            // Consume only the snapshot just taken, never
            // clear(): an install callback landing after the
            // snapshot (concurrent set, callback thread) must
            // stay pending so the next refresh drops that
            // package's old read-back instead of carrying it.
            quietRemoveConsumedPackages(
                installUnknownPackages, unknownSnapshot,
            )
            val merged = if (keepReport && !clearReadback) {
                val oldByPackage =
                    previous.targets.associateBy { it.packageName }
                fresh.map { ui ->
                    val old = oldByPackage[ui.packageName]
                    // A row that just became unreadable drops
                    // to Unknown: the old read-back no longer
                    // describes a package we cannot read.
                    if (old != null && ui.installed == old.installed &&
                        !ui.unreadable &&
                        ui.packageName !in stalePackages &&
                        ui.state !=
                        CarrierQuietTargetState.SystemSkipped
                    ) {
                        ui.copy(
                            state = old.state,
                            detail = old.detail,
                            stuckReason = old.stuckReason,
                        )
                    } else {
                        ui
                    }
                }
            } else {
                fresh
            }
            val mergedCustom = if (keepReport && !clearReadback) {
                val oldByPackage =
                    previous.custom.associateBy { it.packageName }
                freshCustom.map { ui ->
                    val old = oldByPackage[ui.packageName]
                    if (old != null && ui.installed && old.installed &&
                        !ui.unreadable && !ui.sharedIdentity &&
                        ui.packageName !in stalePackages &&
                        ui.state !=
                        CarrierQuietTargetState.SystemSkipped
                    ) {
                        ui.copy(
                            state = old.state,
                            detail = old.detail,
                            stuckReason = old.stuckReason,
                        )
                    } else {
                        ui
                    }
                }
            } else {
                freshCustom
            }
            snapshot.value = CarrierQuietUiSnapshot(
                supported = supported(),
                enabled = displayEnabled(),
                restoreIncomplete = restoreIncomplete(),
                targets = merged,
                custom = mergedCustom,
                chainEnabled = if (keepReport && !clearReadback) {
                    previous.chainEnabled
                } else {
                    null
                },
                chainDetail = if (keepReport && !clearReadback) {
                    previous.chainDetail
                } else {
                    ""
                },
                summary = if (keepReport) previous.summary else "",
                log = if (keepReport) previous.log else "",
                attention = prefs.getBoolean(KEY_ATTENTION, false),
                firstConfirmSeen =
                    prefs.getBoolean(KEY_FIRST_CONFIRM, false),
                checking = previous.checking && keepReport &&
                    !clearReadback,
                hasCheckResult = previous.hasCheckResult &&
                    !clearReadback,
            )
            // A switched-on user-added component that was
            // uninstalled and is installed again silences itself
            // through the merged auto re-run path.
            val reinstalled = mergedCustom.any { ui ->
                ui.installed && ui.enabled && !ui.restoreIncomplete &&
                    previous.custom.any {
                        it.packageName == ui.packageName &&
                            !it.installed
                    }
            }
            // firstInstallTime fallback: a reinstall noticed by
            // the marker change re-silences even when no refresh
            // ever saw the component uninstalled (app dead during
            // the reinstall, broadcast missed).
            val changedWanted = installChangedPackages.any { pkg ->
                quietAutoSilenceOnInstall(
                    pkg, shouldAutoSilence(), customEntries(),
                )
            }
            installChangedPackages.clear()
            if (reinstalled || changedWanted) requestAutoRerun()
        }
    }

    /**
     * User-added rows: every entry renders, installed or not.
     * Installed rows read the real label/system flag; proven-
     * absent rows keep the stored label and 未安装 state; an
     * unreadable row keeps the stored label and reads Unknown
     * (never 未安装 on a guess). A changed label is written
     * back so the uninstalled row stays current.
     */
    private fun customUis(): List<CarrierQuietCustomUi> {
        val entries = customEntries()
        // Key-role readings gathered once for all rows, and only
        // when an installed row actually needs the mark.
        val readings by lazy { keyRoleReadings() }
        var labelsChanged = false
        val updated = entries.map { entry ->
            val read = packageInfo(
                entry.packageName,
                withPermissions = false,
                records = customRecords(),
            )
            val info = read.info
            if (info == null) {
                val unreadable = read.presence ==
                    QuietPackagePresence.Unreadable
                entry to CarrierQuietCustomUi(
                    packageName = entry.packageName,
                    label = entry.label,
                    installed = unreadable,
                    enabled = entry.displayEnabled,
                    restoreIncomplete = entry.restoreIncomplete,
                    firstConfirmSeen = entry.firstConfirmSeen,
                    keyRole = if (unreadable) null else false,
                    unreadable = unreadable,
                    state = if (unreadable) {
                        CarrierQuietTargetState.Unknown
                    } else {
                        CarrierQuietTargetState.NotInstalled
                    },
                    detail = if (unreadable) {
                        "状态读不到"
                    } else {
                        ""
                    },
                    stuckReason = if (unreadable) {
                        "状态读不到，不能确认已静默"
                    } else {
                        ""
                    },
                )
            } else {
                val appInfo = info.applicationInfo
                val label = appInfo?.loadLabel(app.packageManager)
                    ?.toString()?.takeIf { it.isNotBlank() }
                    ?: entry.label
                if (label != entry.label) labelsChanged = true
                val systemIdentity = isSystemIdentity(
                    appInfo?.uid, info.sharedUserId,
                )
                val sharedIdentity = info.sharedUserId != null &&
                    !systemIdentity
                entry.copy(label = label) to CarrierQuietCustomUi(
                    packageName = entry.packageName,
                    label = label,
                    installed = true,
                    systemApp = appInfo != null &&
                        (appInfo.flags and
                            ApplicationInfo.FLAG_SYSTEM) != 0,
                    enabled = entry.displayEnabled,
                    restoreIncomplete = entry.restoreIncomplete,
                    firstConfirmSeen = entry.firstConfirmSeen,
                    // Became a key role since adding (or that
                    // cannot be read, fail closed like the
                    // silence path): marked so the row explains
                    // the skip and no re-run is offered for it.
                    // System/shared-identity rows already read
                    // as skipped and need no second mark.
                    keyRole = if (systemIdentity ||
                        sharedIdentity
                    ) {
                        false
                    } else {
                        readings?.let {
                            keyRoles(
                                entry.packageName, appInfo, it,
                            )?.isKeyRole
                        }
                    },
                    sharedIdentity = sharedIdentity,
                    state = if (systemIdentity) {
                        CarrierQuietTargetState.SystemSkipped
                    } else {
                        CarrierQuietTargetState.Unknown
                    },
                    detail = if (sharedIdentity) {
                        "共享身份，已跳过，不做任何处理"
                    } else {
                        ""
                    },
                    stuckReason = if (sharedIdentity) {
                        "与其它应用共享身份，不能静默，" +
                            "不计入静默数量"
                    } else {
                        ""
                    },
                )
            }
        }
        if (labelsChanged) {
            saveCustomEntries(updated.map { it.first })
        }
        return updated.map { it.second }
    }

    private fun customInstalledApps(
        entries: List<QuietCustomEntry>,
    ): InstalledSelection {
        val readings = keyRoleReadings()
        val presence = mutableMapOf<String, QuietPackagePresence>()
        val apps = entries.mapNotNull { entry ->
            val read = packageInfo(
                entry.packageName,
                withPermissions = true,
                records = customRecords(),
            )
            presence[entry.packageName] = read.presence
            val info = read.info ?: return@mapNotNull null
            SelectedApp(
                packageName = entry.packageName,
                label = entry.label,
                requestedPermissions =
                    info.requestedPermissions?.toSet()
                        ?: emptySet(),
                uid = info.applicationInfo?.uid,
                sharedUserId = info.sharedUserId,
                custom = true,
                applicationEnabled =
                    info.applicationInfo?.enabled,
                keyRole = keyRoleState(
                    entry.packageName, info, readings,
                ),
            )
        }
        return InstalledSelection(apps, presence)
    }

    /** Package info with no side effects (no record clearing),
     *  for existence checks. */
    private fun rawPackageInfo(packageName: String): PackageInfo? =
        try {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageInfo(packageName, 0)
        } catch (error: Exception) {
            null
        }

    /**
     * Tri-state existence read with no side effects: proven
     * installed, proven absent (NameNotFound only), or unreadable
     * (any other failure, which proves nothing either way).
     * Callers that would act on absence — recording a switch-on
     * intent, finishing a restore, deleting an entry — must
     * tell them apart through here or [packageInfo]'s presence.
     */
    private fun packagePresence(
        packageName: String,
    ): QuietPackagePresence = try {
        @Suppress("DEPRECATION")
        app.packageManager.getPackageInfo(packageName, 0)
        QuietPackagePresence.Installed
    } catch (absent: PackageManager.NameNotFoundException) {
        QuietPackagePresence.NotInstalled
    } catch (error: Exception) {
        QuietPackagePresence.Unreadable
    }

    /** Only installed components are listed; proven-absent ones
     *  never render as rows, while an unreadable one renders as
     *  an Unknown row (absence was not proven). System-identity
     *  rows are marked up front, key-role rows too (preset
     *  components included), and each row carries its own
     *  switch state. */
    private fun targetUis(): List<CarrierQuietTargetUi> {
        val readings = keyRoleReadings()
        val optOut = presetOptOut()
        val incomplete = presetRestoreIncomplete()
        return loadTargets().mapNotNull { target ->
            // Polling path: only whether the component is
            // installed (uid/sharedUserId ride along); requested
            // permissions are read only when an operation runs.
            val read = packageInfo(
                target.packageName, withPermissions = false,
            )
            val info = read.info
            if (info == null) {
                if (read.presence !=
                    QuietPackagePresence.Unreadable
                ) {
                    return@mapNotNull null
                }
                return@mapNotNull CarrierQuietTargetUi(
                    packageName = target.packageName,
                    note = target.note,
                    installed = true,
                    unverified = target.unverified,
                    group = target.group,
                    state = CarrierQuietTargetState.Unknown,
                    enabled = displayEnabled() &&
                        target.packageName !in optOut &&
                        target.packageName !in incomplete,
                    restoreIncomplete =
                        target.packageName in incomplete,
                    keyRole = null,
                    unreadable = true,
                    detail = "状态读不到",
                    stuckReason = "状态读不到，不能确认已静默",
                )
            }
            val systemIdentity = isSystemIdentity(
                info.applicationInfo?.uid, info.sharedUserId,
            )
            CarrierQuietTargetUi(
                packageName = target.packageName,
                note = target.note,
                installed = true,
                unverified = target.unverified,
                group = target.group,
                state = if (systemIdentity) {
                    CarrierQuietTargetState.SystemSkipped
                } else {
                    CarrierQuietTargetState.Unknown
                },
                enabled = displayEnabled() &&
                    target.packageName !in optOut &&
                    target.packageName !in incomplete,
                restoreIncomplete =
                    target.packageName in incomplete,
                keyRole = if (systemIdentity) {
                    false
                } else {
                    keyRoleState(
                        target.packageName, info, readings,
                    )
                },
            )
        }
    }

    private fun installedApps(): InstalledSelection {
        val readings = keyRoleReadings()
        val presence = mutableMapOf<String, QuietPackagePresence>()
        val apps = loadTargets().mapNotNull { target ->
            val read = packageInfo(
                target.packageName, withPermissions = true,
            )
            presence[target.packageName] = read.presence
            val info = read.info ?: return@mapNotNull null
            SelectedApp(
                packageName = target.packageName,
                label = target.note,
                requestedPermissions =
                    info.requestedPermissions?.toSet()
                        ?: emptySet(),
                uid = info.applicationInfo?.uid,
                sharedUserId = info.sharedUserId,
                applicationEnabled =
                    info.applicationInfo?.enabled,
                unverified = target.unverified,
                group = target.group,
                keyRole = keyRoleState(
                    target.packageName, info, readings,
                ),
            )
        }
        return InstalledSelection(apps, presence)
    }

    /**
     * One installed-list read and the presence that same read
     * proved for every candidate package, dropped ones
     * included. An operation judges exclusion and owing
     * restores from [presence], never from a second read that
     * could disagree with the list it built.
     */
    private data class InstalledSelection(
        val apps: List<SelectedApp>,
        val presence: Map<String, QuietPackagePresence>,
    )

    /** One package read: the info when readable, plus what
     *  the read proved about presence. Proven absent and
     *  unreadable are never collapsed: acting on absence
     *  (dropping a record, deleting an entry, finishing a
     *  restore) is only allowed on [QuietPackagePresence
     *  .NotInstalled]. */
    private data class PackageRead(
        val info: PackageInfo?,
        val presence: QuietPackagePresence,
    )

    private fun packageInfo(
        packageName: String,
        withPermissions: Boolean,
        records: SharedPrefsRecords = presetRecords(),
    ): PackageRead {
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
                records.clear(packageName)
                records.clearNetworking(packageName)
                records.clearEnabled(packageName)
                if (packageName in QuietValidator.TARGET_PACKAGES) {
                    setPresetOptOut(presetOptOut() - packageName)
                    setPresetRestoreIncomplete(
                        presetRestoreIncomplete() - packageName,
                    )
                }
                prefs.edit()
                    .remove(installMarkerKey(packageName))
                    .commit()
            }
            return PackageRead(
                null, QuietPackagePresence.NotInstalled,
            )
        } catch (error: Exception) {
            // Transient read failure: keep the record, and say
            // unreadable — never absent.
            return PackageRead(
                null, QuietPackagePresence.Unreadable,
            )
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
                // was taken: drop it instead of mis-granting,
                // and let the refresh re-silence it if its
                // switch is still on.
                records.clear(packageName)
                records.clearNetworking(packageName)
                records.clearEnabled(packageName)
                if (packageName in QuietValidator.TARGET_PACKAGES) {
                    setPresetOptOut(presetOptOut() - packageName)
                    setPresetRestoreIncomplete(
                        presetRestoreIncomplete() - packageName,
                    )
                }
                installChangedPackages += packageName
            }
            if (recorded != info.firstInstallTime) {
                prefs.edit()
                    .putLong(markerKey, info.firstInstallTime)
                    .commit()
            }
        }
        return PackageRead(info, QuietPackagePresence.Installed)
    }

    /**
     * Fresh identity for one package immediately before its
     * silence commands (the engine's pre-silence re-read):
     * key role, enabled state, UID/shared identity and
     * requested permissions as they are now. Null when the
     * package cannot be read now — the engine then skips it
     * instead of silencing on the selection-time reading.
     */
    private fun rereadSelectedApp(app: SelectedApp): SelectedApp? {
        val info = packageInfo(
            app.packageName,
            withPermissions = true,
            records = if (app.custom) {
                customRecords()
            } else {
                presetRecords()
            },
        ).info ?: return null
        return app.copy(
            requestedPermissions =
                info.requestedPermissions?.toSet() ?: emptySet(),
            uid = info.applicationInfo?.uid,
            sharedUserId = info.sharedUserId,
            applicationEnabled = info.applicationInfo?.enabled,
            keyRole = keyRoleState(
                app.packageName, info, keyRoleReadings(),
            ),
        )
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

/** Permission records in this feature's own storage. Preset and
 *  user-added components use separate storage files. */
class SharedPrefsRecords(
    context: Context,
    prefsName: String = "carrier_quiet_permission_records",
) : PermissionRecords {
    private val prefs = context.getSharedPreferences(
        prefsName, Context.MODE_PRIVATE,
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

    private fun networkingKey(packageName: String): String =
        "net:$packageName"

    override fun getNetworking(
        packageName: String,
    ): NetworkingState? = when (
        prefs.getString(networkingKey(packageName), null)
    ) {
        "allow" -> NetworkingState.ALLOW
        "deny" -> NetworkingState.DENY
        else -> null
    }

    override fun putNetworkingIfAbsent(
        packageName: String,
        state: NetworkingState,
    ): NetworkingState {
        getNetworking(packageName)?.let { return it }
        val saved = prefs.edit()
            .putString(
                networkingKey(packageName),
                if (state == NetworkingState.DENY) "deny" else "allow",
            )
            .commit()
        if (!saved) {
            prefs.edit().remove(networkingKey(packageName)).commit()
        }
        return state
    }

    override fun clearNetworking(packageName: String) {
        prefs.edit().remove(networkingKey(packageName)).commit()
    }

    private fun enabledKey(packageName: String): String =
        "enabled:$packageName"

    override fun getEnabled(packageName: String): Boolean? =
        when (prefs.getString(enabledKey(packageName), null)) {
            "1" -> true
            "0" -> false
            else -> null
        }

    override fun putEnabledIfAbsent(
        packageName: String,
        enabled: Boolean,
    ): Boolean {
        getEnabled(packageName)?.let { return it }
        val saved = prefs.edit()
            .putString(enabledKey(packageName), if (enabled) "1" else "0")
            .commit()
        if (!saved) {
            prefs.edit().remove(enabledKey(packageName)).commit()
        }
        return enabled
    }

    override fun clearEnabled(packageName: String) {
        prefs.edit().remove(enabledKey(packageName)).commit()
    }

    /** Any original record at all, networking/enabled
     *  included. Only for finding leftover records to clear:
     *  never proof that silence commands ran. */
    fun hasRecord(packageName: String): Boolean =
        prefs.contains(packageName) ||
            prefs.contains(networkingKey(packageName)) ||
            prefs.contains(enabledKey(packageName))

    /**
     * An original permission record (an empty one counts: it
     * is stored as an empty value under the bare package key).
     * This is the record written last, after networking and
     * enabled and before any silence command, so it alone
     * proves our commands ran and a restore is owed. Only
     * networking/enabled records mean the silence never
     * reached its commands: no restore, no engine, no
     * Shizuku, no readable package demanded — the leftover
     * records are cleared directly.
     */
    fun hasPermissionRecord(packageName: String): Boolean =
        prefs.contains(packageName)

    fun hasAnyPermissionRecord(
        packageNames: Set<String>,
    ): Boolean = packageNames.any { hasPermissionRecord(it) }

    /** Every package with a permission or networking record,
     *  for the backup-import orphan sweep. */
    fun recordedPackages(): Set<String> =
        prefs.all.keys.map {
            it.removePrefix("net:").removePrefix("enabled:")
        }.toSet()
}

/**
 * Routes records by package: user-added packages to their own
 * storage, everything else to the preset storage, so one engine
 * run covering both never mixes their records.
 */
private class CompositeRecords(
    private val preset: PermissionRecords,
    private val custom: PermissionRecords,
    private val customPackages: Set<String>,
) : PermissionRecords {
    private fun recordsFor(packageName: String): PermissionRecords =
        if (packageName in customPackages) custom else preset

    override fun get(packageName: String): Set<String>? =
        recordsFor(packageName).get(packageName)

    override fun putIfAbsent(
        packageName: String,
        granted: Set<String>,
    ): Set<String> = recordsFor(packageName)
        .putIfAbsent(packageName, granted)

    override fun clear(packageName: String) =
        recordsFor(packageName).clear(packageName)

    override fun getNetworking(
        packageName: String,
    ): NetworkingState? =
        recordsFor(packageName).getNetworking(packageName)

    override fun putNetworkingIfAbsent(
        packageName: String,
        state: NetworkingState,
    ): NetworkingState = recordsFor(packageName)
        .putNetworkingIfAbsent(packageName, state)

    override fun clearNetworking(packageName: String) =
        recordsFor(packageName).clearNetworking(packageName)

    override fun getEnabled(packageName: String): Boolean? =
        recordsFor(packageName).getEnabled(packageName)

    override fun putEnabledIfAbsent(
        packageName: String,
        enabled: Boolean,
    ): Boolean =
        recordsFor(packageName).putEnabledIfAbsent(packageName, enabled)

    override fun clearEnabled(packageName: String) =
        recordsFor(packageName).clearEnabled(packageName)
}
