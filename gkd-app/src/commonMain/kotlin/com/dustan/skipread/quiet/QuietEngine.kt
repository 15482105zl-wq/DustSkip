package com.dustan.skipread.quiet

/**
 * Remembers, per package, which target permissions were granted before
 * the first silence, so restore can grant back exactly those — no more.
 * A repeat silence must never overwrite the original record.
 */
interface PermissionRecords {
    /** Granted permissions recorded for the package, or null when there
     *  is no record. An empty set is a real record: nothing was granted. */
    fun get(packageName: String): Set<String>?

    /** Stores the record only when none exists yet. Returns the record
     *  that is in effect afterwards. */
    fun putIfAbsent(packageName: String, granted: Set<String>): Set<String>

    fun clear(packageName: String)

    /** Original networking state recorded before the first
     *  silence, preset and user-added alike, or null when
     *  there is no record. Restore puts back exactly this:
     *  a component already restricted before silencing stays
     *  restricted instead of being reopened by us. */
    fun getNetworking(packageName: String): NetworkingState? = null

    /** Stores the original networking state only when none exists
     *  yet, so a repeat silence never overwrites it with the
     *  already-restricted state. Returns the record in effect. */
    fun putNetworkingIfAbsent(
        packageName: String,
        state: NetworkingState,
    ): NetworkingState = state

    fun clearNetworking(packageName: String) {}

    /** Original effective enabled state recorded before the
     *  first silence, or null when there is no record (older
     *  silences). Restore must not pm-enable a component
     *  that was disabled before silencing, and puts a
     *  recorded-disabled component back to disabled. */
    fun getEnabled(packageName: String): Boolean? = null

    fun putEnabledIfAbsent(
        packageName: String,
        enabled: Boolean,
    ): Boolean = enabled

    fun clearEnabled(packageName: String) {}
}

// Restore grants foreground location before background: Android
// refuses a background-location grant while no foreground location
// permission is granted yet, so reusing the revoke order (background
// first) made that step fail on every restore.
private val RESTORE_GRANT_ORDER = listOf(
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.ACCESS_BACKGROUND_LOCATION",
    "android.permission.SEND_SMS",
)

/**
 * The three operations, ported from DQuiet. Every command goes through
 * the executor (the Shizuku command service). One item being blocked by
 * the system never stops the rest, and every operation ends by reading
 * the real state back.
 */
class QuietEngine(
    private val executor: CommandExecutor,
    private val records: PermissionRecords,
    /** Actual stopped-flag read-back from the package manager
     *  (ApplicationInfo.FLAG_STOPPED), used only when dumpsys
     *  carries no stopped flag. Null = unreadable. */
    private val stoppedReader: (String) -> Boolean? = { null },
    /** Actual enabled read-back from the package manager,
     *  used only when dumpsys carries no enabled setting. */
    private val enabledReader: (String) -> Boolean? = { null },
    /**
     * Fresh identity read for one package, taken immediately
     * before its silence commands are sent: key-role state,
     * enabled state, UID/shared identity and requested
     * permissions as they are right now, not as they were when
     * the operation started (a package can become the default
     * launcher/keyboard, be disabled, or be updated in between).
     * Returns the refreshed app, or null when the fresh state
     * cannot be read — the package is then skipped, never
     * silenced on the stale reading.
     */
    private val preSilenceReread: (SelectedApp) -> SelectedApp? =
        { it },
) {

    private fun safeExec(command: List<String>): CommandResult =
        try {
            executor.exec(command)
        } catch (e: Exception) {
            CommandResult(-1, "", e.message ?: e.javaClass.simpleName)
        }

    fun silence(apps: List<SelectedApp>): OperationReport {
        val steps = mutableListOf<StepResult>()

        val chain = safeExec(
            listOf("cmd", "connectivity", "set-chain3-enabled", "true")
        )
        steps += StepResult(
            packageName = null, label = null,
            action = "打开联网限制总开关",
            success = chain.succeeded,
            detail = chain.describe(),
        )

        for (app in apps) {
            silenceOne(app, steps)
        }

        val (chainEnabled, chainDetail, states) = readStates(apps)
        return OperationReport(
            title = "静默结果",
            chainEnabled = chainEnabled,
            chainDetail = chainDetail,
            steps = steps,
            states = states,
        )
    }

    /** Returns false when the package was skipped entirely. */
    private fun silenceOne(
        selected: SelectedApp,
        steps: MutableList<StepResult>,
    ): Boolean {
        val pkg = selected.packageName

        // Tight re-read before any command for this package:
        // the selection reading may be seconds old, and a
        // package that has since become a key role (or been
        // disabled, or updated into a shared/system identity)
        // must be judged on what it is now. Unreadable fails
        // closed the same way.
        val app = try {
            preSilenceReread(selected)
        } catch (e: Exception) {
            null
        }?.takeIf { it.packageName == pkg } ?: run {
            steps += StepResult(
                pkg, selected.label, "发命令前复查", false,
                "关键角色或启用状态读不到，为安全已跳过静默，不做任何处理",
            )
            return false
        }

        if (app.systemIdentity) {
            steps += StepResult(
                pkg, app.label, "系统身份检查", true,
                "系统身份，已跳过，不做任何处理",
            )
            return false
        }
        // A user-added package under any sharedUserId identity
        // (it may have become one after being added; adding one
        // is refused) is never silenced: its permissions and
        // networking identity belong to the shared UID, so
        // restricting it would restrict every sibling package
        // the user never picked. Restore still runs when a
        // record proves we silenced it before.
        if (app.custom && app.sharedUserId != null) {
            steps += StepResult(
                pkg, app.label, "共享身份检查", false,
                "与其它应用共享身份，已跳过静默，不做任何处理",
            )
            return false
        }
        // A preset component is the one deliberate exception:
        // the fixed seven-package list was vetted as known
        // carrier/vendor components, and at least one of them
        // (the Unicom component) runs under its own
        // sharedUserId with a normal UID — blocking every
        // non-empty sharedUserId here would make that known
        // component unsilenceable. A system/phone shared
        // identity (android.uid.* or a system-range UID) is
        // already skipped above as a system identity. What
        // remains is stated plainly in the log instead of
        // silently assumed away: the restriction acts on the
        // shared UID, so a sibling package under the same
        // identity is restricted with it.
        if (!app.custom && app.sharedUserId != null) {
            steps += StepResult(
                pkg, app.label, "共享身份检查", true,
                "预置组件自有共享身份（${app.sharedUserId}），" +
                    "按已知组件静默；限制作用于共享身份，" +
                    "同身份的其它包会一并受限",
            )
        }
        // Key roles (default home/dialer/SMS/input method,
        // persistent) are never silenced, preset or user-added:
        // force-stopping one breaks basic phone use. Unreadable
        // fails closed the same way. Restore still runs.
        if (app.keyRole != false) {
            steps += StepResult(
                pkg, app.label, "关键角色检查", false,
                if (app.keyRole == true) {
                    "是关键角色，已跳过静默，不做任何处理"
                } else {
                    "关键角色读不到，为安全已跳过静默，不做任何处理"
                },
            )
            return false
        }

        // Record every original state before touching anything,
        // and read them all before writing any record: a failed
        // read must not leave a half-written record set behind
        // that a later silence would mistake for the original.
        // Without a trustworthy record, restore could not know
        // what to put back, so skip this package rather than
        // guess. A package silenced by an older build (a
        // permission record exists but no networking record)
        // keeps the legacy restore: networking reopens, because
        // reading the already-restricted state now and calling
        // it the original would keep it restricted forever.
        val existingPermissions = records.get(pkg)
        val existingEnabled = records.getEnabled(pkg)
        val existingNetworking = records.getNetworking(pkg)
        val freshSilence = existingPermissions == null
        val grantedToRecord = if (freshSilence) {
            readGrantedPermissions(app) ?: run {
                steps += StepResult(
                    pkg, app.label, "记录原始权限", false,
                    "读不到主用户的权限状态，为避免恢复时出错，已跳过这个组件，其余继续。",
                )
                return false
            }
        } else {
            null
        }
        val enabledToRecord = if (existingEnabled == null) {
            app.applicationEnabled ?: run {
                steps += StepResult(
                    pkg, app.label, "记录原始启用状态", false,
                    "读不到原来的启用状态，为避免恢复时误启用，已跳过这个组件，其余继续。",
                )
                return false
            }
        } else {
            null
        }
        val networkingToRecord =
            if (freshSilence && existingNetworking == null) {
                readNetworking(pkg) ?: run {
                    steps += StepResult(
                        pkg, app.label, "记录原始联网状态", false,
                        "读不到原来的联网状态，为避免恢复时出错，已跳过这个组件，其余继续。",
                    )
                    return false
                }
            } else {
                null
            }
        // All reads succeeded; now persist and verify each
        // record actually landed before anything is revoked.
        // Networking and enabled records land first and the
        // permission record last: it is the fresh-silence
        // marker, so a write failure before it leaves the next
        // attempt still fresh and able to record the rest,
        // instead of mistaking a half-written set for legacy.
        if (networkingToRecord != null) {
            val recordedNet =
                records.putNetworkingIfAbsent(pkg, networkingToRecord)
            if (records.getNetworking(pkg) != recordedNet) {
                steps += StepResult(
                    pkg, app.label, "记录原始联网状态", false,
                    "原始联网状态没能保存，为避免恢复时出错，已跳过这个组件，其余继续。",
                )
                return false
            }
            steps += StepResult(
                pkg, app.label, "记录原始联网状态", true,
                if (recordedNet == NetworkingState.DENY) {
                    "静默前联网已被限制，恢复时保持限制"
                } else {
                    "静默前联网未限制"
                },
            )
        }

        if (enabledToRecord != null) {
            val recordedEnabled =
                records.putEnabledIfAbsent(pkg, enabledToRecord)
            if (records.getEnabled(pkg) != recordedEnabled) {
                steps += StepResult(
                    pkg, app.label, "记录原始启用状态", false,
                    "原始启用状态没能保存，为避免恢复时误启用，已跳过这个组件，其余继续。",
                )
                return false
            }
            steps += StepResult(
                pkg, app.label, "记录原始启用状态", true,
                if (recordedEnabled) {
                    "静默前是启用状态"
                } else {
                    "静默前已被停用，恢复时保持停用"
                },
            )
        }
        if (grantedToRecord != null) {
            val recorded = records.putIfAbsent(pkg, grantedToRecord)
            if (records.get(pkg) != recorded) {
                steps += StepResult(
                    pkg, app.label, "记录原始权限", false,
                    "原始权限记录没能保存，为避免恢复时出错，已跳过这个组件，其余继续。",
                )
                return false
            }
            steps += StepResult(
                pkg, app.label, "记录原始权限", true,
                if (recorded.isEmpty()) "静默前没有已授予的目标权限"
                else "静默前已授予：" + recorded.joinToString("、") {
                    QuietPermissions.displayName(it)
                },
            )
        } else {
            steps += StepResult(
                pkg, app.label, "记录原始权限", true,
                "已有原始记录，重复静默不覆盖",
            )
        }
        val network = safeExec(
            listOf(
                "cmd", "connectivity",
                "set-package-networking-enabled", "false", pkg,
            )
        )
        steps += StepResult(
            pkg, app.label, "限制联网", network.succeeded,
            network.describe(),
        )

        for (permission in QuietPermissions.TARGET) {
            val name = QuietPermissions.displayName(permission)
            if (permission !in app.requestedPermissions) {
                steps += StepResult(
                    pkg, app.label, "撤销$name", true, "未申请，已跳过",
                )
                continue
            }
            val result = safeExec(
                listOf("pm", "revoke", "--user", "0", pkg, permission)
            )
            steps += StepResult(
                pkg, app.label, "撤销$name", result.succeeded,
                result.describe(),
            )
        }

        val stop = safeExec(
            listOf("am", "force-stop", "--user", "0", pkg)
        )
        steps += StepResult(
            pkg, app.label, "强制停止", stop.succeeded, stop.describe(),
        )
        return true
    }

    fun restore(apps: List<SelectedApp>): OperationReport {
        val steps = mutableListOf<StepResult>()
        // Per-package restore outcome, judged only after the real
        // state is read back below: the original record is dropped
        // solely when the read-back confirms networking is open
        // again and every recorded permission is granted again.
        data class PendingRestore(
            val app: SelectedApp,
            val recorded: Set<String>?,
            val commandsOk: Boolean,
            val unstop: List<CommandResult>,
            /** Null when networking was left untouched (no
             *  networking or permission record to restore). */
            val expectedNetworking: NetworkingState?,
            val originalEnabled: Boolean?,
            val disableResult: CommandResult?,
            /** Only a permission record proves our force-stop
             *  ran, so only then must it read back cleared. */
            val needsUnstop: Boolean,
        )
        val pending = mutableListOf<PendingRestore>()

        // A DENY original only restricts anything while the
        // chain3 master switch is on. Restore used to leave
        // the switch alone, so with chain3 off the read-back
        // could never confirm a DENY restore and every retry
        // failed the same way — a dead loop with no exit but
        // silencing something again. Open it here, before the
        // per-package commands, whenever a component that was
        // really silenced here (permission record present)
        // must go back to restricted. It is a global switch:
        // opening it also makes every other restricted app's
        // networking restriction take effect, and the log
        // says so instead of hiding the side effect. An
        // ALLOW-only restore does not touch it.
        val needsChainForDeny = apps.any { app ->
            !app.restoreSkipped &&
                records.get(app.packageName) != null &&
                records.getNetworking(app.packageName) ==
                NetworkingState.DENY
        }
        // Whether this restore actually opened the global
        // switch: if the restore then still does not finish,
        // the switch is not rolled back (closing it could
        // break restrictions other apps rely on, and the
        // retry needs it open), so the log must state that
        // standing effect instead of leaving it silent.
        var chainOpenedForRestore = false
        if (needsChainForDeny) {
            val chain = safeExec(
                listOf(
                    "cmd", "connectivity",
                    "set-chain3-enabled", "true",
                ),
            )
            chainOpenedForRestore = chain.succeeded
            steps += StepResult(
                packageName = null, label = null,
                action = "打开联网限制总开关",
                success = chain.succeeded,
                detail = if (chain.succeeded) {
                    "为恢复原来的联网限制，已打开联网限制" +
                        "总开关；这是全局开关，打开后其他被" +
                        "限制应用的联网限制也会生效"
                } else {
                    "为恢复原来的联网限制打开联网限制总开关" +
                        "失败（${chain.describe()}）；这是全局" +
                        "开关，打开后其他被限制应用的联网" +
                        "限制也会生效"
                },
            )
        }

        for (app in apps) {
            val pkg = app.packageName
            if (app.restoreSkipped) {
                // Skipped on restore too: never send commands for a
                // system-identity package, and say so honestly. Its
                // original record (if any) is kept untouched. The
                // one exception is a package silenced here before
                // it became a system identity (restoreOnlySystem-
                // Identity): only the restorative commands below
                // run for it, so restore/delete has an exit.
                steps += StepResult(
                    pkg, app.label, "系统身份检查", true,
                    "系统身份，已跳过，不做任何处理",
                )
                continue
            }
            if (app.systemIdentity) {
                steps += StepResult(
                    pkg, app.label, "系统身份检查", true,
                    "已变成系统身份，只做恢复，不再静默",
                )
            }
            // Only a record proves we restricted this package.
            // With no record at all it was never silenced here
            // (key-role/system skip, or the silence never ran),
            // so restore sends no command for it: reopening its
            // networking or undoing its force-stop would undo
            // restrictions the user set themselves.
            val recorded = records.get(pkg)
            val recordedNetworking = records.getNetworking(pkg)
            val originalEnabled = records.getEnabled(pkg)
            if (recorded == null && recordedNetworking == null &&
                originalEnabled == null
            ) {
                steps += StepResult(
                    pkg, app.label, "恢复检查", true,
                    "没有原始记录，未做任何处理",
                )
                continue
            }
            var allOk = true

            // Undo the force-stop first, with every spelling this
            // ROM might accept, before networking and grants: a
            // still-stopped package can refuse the grants, and
            // some ROMs reject the --user form. pm enable is the
            // last fallback. Judged by the read-back below.
            // pm enable only when the recorded original state
            // was enabled: a component disabled before
            // silencing (or silenced by an older build with
            // no record) must not be enabled by restore. It
            // is put back to disabled after grants below.
            // The un-stop itself only runs with a permission
            // record: that record is written last before the
            // silence commands, so without it our force-stop
            // never ran and undoing a stopped state would undo
            // the user's own.
            val needsUnstop = recorded != null
            val unstopCommands = mutableListOf<List<String>>()
            if (needsUnstop) {
                unstopCommands += listOf(
                    "cmd", "package", "set-stopped-state",
                    "--user", "0", pkg, "false",
                )
                unstopCommands += listOf(
                    "cmd", "package", "set-stopped-state", pkg, "false",
                )
                if (originalEnabled == true) {
                    unstopCommands +=
                        listOf("pm", "enable", "--user", "0", pkg)
                }
            }
            val unstop = unstopCommands.map { safeExec(it) }

            // Every component goes back to the networking
            // state recorded before its first silence (which
            // may already have been restricted, preset and
            // user-added alike). A permission record with no
            // networking record is a legacy silence from before
            // networking was recorded, and reopens.
            //
            // No permission record at all (only an enabled
            // and/or networking record) proves the silence
            // never reached its commands: those two records
            // are written first and the permission record
            // last, before any command runs. Restoring then
            // must send no command at all — changing the
            // networking or disabling the package would undo
            // a state the user set themselves. The leftover
            // records are simply cleared once the read-back
            // below confirms there is nothing of ours to undo.
            // An empty permission record is different: it is
            // a real record (nothing was granted), the silence
            // commands did run, and restore proceeds normally.
            val expectedNetworking: NetworkingState? = when {
                recorded == null -> null
                recordedNetworking != null -> recordedNetworking
                else -> NetworkingState.ALLOW
            }
            if (expectedNetworking == null) {
                steps += StepResult(
                    pkg, app.label, "恢复联网", true,
                    if (recorded == null) {
                        "没有原始权限记录，静默命令未执行，" +
                            "未改动联网状态，只清除原始记录"
                    } else {
                        "没有原始联网记录，未改动联网状态"
                    },
                )
            } else {
                val network = safeExec(
                    listOf(
                        "cmd", "connectivity",
                        "set-package-networking-enabled",
                        if (expectedNetworking ==
                            NetworkingState.DENY
                        ) {
                            "false"
                        } else {
                            "true"
                        },
                        pkg,
                    )
                )
                if (!network.succeeded) allOk = false
                steps += StepResult(
                    pkg, app.label,
                    if (expectedNetworking == NetworkingState.DENY) {
                        "恢复原来的联网限制"
                    } else {
                        "放开联网"
                    },
                    network.succeeded,
                    network.describe(),
                )
            }

            if (recorded == null) {
                steps += StepResult(
                    pkg, app.label, "恢复权限", true,
                    "没有原始权限记录，不授予任何权限",
                )
            } else if (recorded.isEmpty()) {
                steps += StepResult(
                    pkg, app.label, "恢复权限", true,
                    "静默前没有已授予的目标权限，无需恢复",
                )
            } else {
                for (permission in RESTORE_GRANT_ORDER) {
                    if (permission !in recorded) continue
                    val name = QuietPermissions.displayName(permission)
                    if (permission !in app.requestedPermissions) {
                        steps += StepResult(
                            pkg, app.label, "恢复$name", true,
                            "现在已不申请这个权限，已跳过",
                        )
                        continue
                    }
                    var result = safeExec(
                        listOf(
                            "pm", "grant", "--user", "0", pkg, permission
                        )
                    )
                    if (!result.succeeded) {
                        // One retry: the first attempt can land
                        // while the un-stop above is still
                        // settling on some ROMs.
                        result = safeExec(
                            listOf(
                                "pm", "grant", "--user", "0", pkg,
                                permission,
                            )
                        )
                    }
                    if (!result.succeeded) allOk = false
                    steps += StepResult(
                        pkg, app.label, "恢复$name", result.succeeded,
                        result.describe(),
                    )
                }
            }

            // The record is not dropped here: a command reporting
            // success is not proof the state came back. The
            // read-back below decides, so a partial restore keeps
            // the record and can be retried with it.
            // Originally disabled: put it back to disabled
            // last, after networking and grants (a disabled
            // package can refuse grants), in case anything
            // enabled it meanwhile. Only with a permission
            // record, though: without one the silence commands
            // never ran, so disabling here would disable a
            // package the user may have enabled themselves —
            // the enabled record is cleared, nothing is sent.
            val disableResult = if (recorded != null &&
                originalEnabled == false
            ) {
                safeExec(listOf("pm", "disable", "--user", "0", pkg))
            } else {
                null
            }
            if (disableResult != null) {
                steps += StepResult(
                    pkg, app.label, "恢复原来的停用状态",
                    disableResult.succeeded, disableResult.describe(),
                )
            } else if (recorded == null &&
                originalEnabled != null
            ) {
                steps += StepResult(
                    pkg, app.label, "恢复原来的启用状态", true,
                    "没有原始权限记录，静默命令未执行，" +
                        "未改动启用状态，只清除原始记录",
                )
            }
            pending += PendingRestore(
                app, recorded, allOk, unstop, expectedNetworking,
                originalEnabled, disableResult, needsUnstop,
            )
        }

        var (chainEnabled, chainDetail, states) = readStates(apps)
        // Force-stop must actually clear, read back: anything
        // still stopped (or unreadable with no running process
        // as proof) gets the un-stop commands once more, then
        // the real state is read again before judging.
        val stillStopped = pending.filter { pendingRestore ->
            val state = states.firstOrNull {
                it.packageName == pendingRestore.app.packageName
            }
            pendingRestore.needsUnstop &&
                !quietStoppedCleared(state)
        }
        if (stillStopped.isNotEmpty()) {
            for (pendingRestore in stillStopped) {
                val pkg = pendingRestore.app.packageName
                safeExec(
                    listOf(
                        "cmd", "package", "set-stopped-state",
                        "--user", "0", pkg, "false",
                    ),
                )
                safeExec(
                    listOf(
                        "cmd", "package", "set-stopped-state",
                        pkg, "false",
                    ),
                )
                if (pendingRestore.originalEnabled == true) {
                    safeExec(listOf("pm", "enable", "--user", "0", pkg))
                }
            }
            val reread = readStates(apps)
            chainEnabled = reread.first
            chainDetail = reread.second
            states = reread.third
        }
        val statesByPackage = states.associateBy { it.packageName }
        var anyRestoreUnconfirmed = false
        for (pendingRestore in pending) {
            val (app, recorded, _, unstop, expectedNet) = pendingRestore
            val originalEnabled = pendingRestore.originalEnabled
            val pkg = app.packageName
            val state = statesByPackage[pkg]
            // Only an actual read-back clears the force-stop:
            // stopped=false, or a running process when the flag
            // itself is unreadable. A command claiming success
            // is not proof. Without a permission record our
            // force-stop never ran, so there is nothing to clear.
            val stoppedOk = !pendingRestore.needsUnstop ||
                quietStoppedCleared(state)
            steps += StepResult(
                pkg, app.label, "解除强制停止", stoppedOk,
                when {
                    !pendingRestore.needsUnstop ->
                        "没有原始权限记录，未改动强制停止状态"
                    stoppedOk && state?.stopped == false ->
                        "已回读确认不在强制停止状态"
                    stoppedOk ->
                        "强制停止标记读不到，但进程已在运行，" +
                            "按已解除处理"
                    state?.stopped == true ->
                        "回读仍是强制停止状态" +
                            "（${unstop.last().describe()}），" +
                            "未完全恢复，可再次点关闭重试"
                    else ->
                        "读不到强制停止状态" +
                            "（${unstop.last().describe()}），" +
                            "不能确认已解除，未完全恢复"
                },
            )
            // Enabled state likewise only counts read back: an
            // unreadable setting is not confirmation either way.
            // Without a permission record nothing of ours ran,
            // so the current enabled state — whatever the user
            // set it to — never blocks clearing the records.
            val enabledOk = when {
                recorded == null -> true
                originalEnabled == null -> true
                originalEnabled ->
                    state?.enabledSetting in 0..1
                else -> state?.enabledSetting in 2..4
            }
            // Networking, permissions and stopped state through
            // the shared confirmation: a DENY original also
            // needs chain3 read back on, or the deny flag
            // restricts nothing and the record must stay.
            val confirmed = enabledOk && stoppedOk &&
                quietRestoreConfirmed(
                    state, recorded, app.requestedPermissions,
                    expectedNet, chainEnabled,
                    requireStoppedCleared =
                        pendingRestore.needsUnstop,
                )
            if (confirmed) {
                if (recorded != null) records.clear(pkg)
                records.clearNetworking(pkg)
                records.clearEnabled(pkg)
                steps += StepResult(
                    pkg, app.label, "恢复确认", true,
                    if (recorded == null) {
                        "没有原始权限记录，静默命令未执行，" +
                            "未改动联网、权限、启用状态和" +
                            "强制停止，原始记录已清除"
                    } else {
                        // Name every item the read-back actually
                        // judged, enabled state included; an
                        // item with no record was not judged
                        // and is not claimed.
                        val judged = buildList {
                            if (expectedNet != null) add("联网")
                            add("权限")
                            if (originalEnabled != null) {
                                add("启用状态")
                            }
                            if (pendingRestore.needsUnstop) {
                                add("强制停止")
                            }
                        }
                        judged.joinToString("、") +
                            "已回读恢复"
                    },
                )
            } else {
                anyRestoreUnconfirmed = true
                steps += StepResult(
                    pkg, app.label, "恢复确认", false,
                    if (expectedNet == NetworkingState.DENY &&
                        chainEnabled != true &&
                        state?.networking == NetworkingState.DENY
                    ) {
                        "原来的联网限制还没生效（联网限制总开关" +
                            "未打开或读不到），原始记录保留，" +
                            "可再次点关闭重试"
                    } else {
                        "未完全恢复，原始记录保留，可再次点关闭重试"
                    },
                )
            }
        }
        if (chainOpenedForRestore && anyRestoreUnconfirmed) {
            // The pre-opened global switch stays open: no
            // rollback, and the log states the standing
            // effect on other restricted apps.
            steps += StepResult(
                packageName = null, label = null,
                action = "联网限制总开关未回滚",
                success = false,
                detail = quietChainOpenedNotRolledBackNote(
                    chainEnabled,
                ) + "原始记录保留，可再次点关闭重试。",
            )
        }
        return OperationReport(
            title = "恢复结果",
            chainEnabled = chainEnabled,
            chainDetail = chainDetail,
            steps = steps,
            states = states,
        )
    }

    /**
     * Explicit user-confirmed 关闭联网限制总开关， offered only
     * after a completed restore. Turning the silence off never
     * calls this: the master switch stays on so other programs'
     * networking restrictions keep working. Success is judged by
     * reading the switch back, not by the command alone.
     */
    fun chainOff(apps: List<SelectedApp>): OperationReport {
        val steps = mutableListOf<StepResult>()
        val chain = safeExec(
            listOf("cmd", "connectivity", "set-chain3-enabled", "false")
        )
        val (chainEnabled, chainDetail, states) = readStates(apps)
        steps += StepResult(
            packageName = null, label = null,
            action = "关闭联网限制总开关",
            success = chainEnabled == false,
            detail = if (chainEnabled == false) {
                "已关闭并回读确认"
            } else {
                "没能确认已关闭（${chain.describe()}）"
            },
        )
        return OperationReport(
            title = "关闭总开关结果",
            chainEnabled = chainEnabled,
            chainDetail = chainDetail,
            steps = steps,
            states = states,
        )
    }

    fun check(apps: List<SelectedApp>): OperationReport {
        val (chainEnabled, chainDetail, states) = readStates(apps)
        return OperationReport(
            title = "检查状态结果",
            chainEnabled = chainEnabled,
            chainDetail = chainDetail,
            steps = emptyList(),
            states = states,
        )
    }

    /**
     * Granted target permissions for user 0, or null when
     * unreadable. Fail closed: a requested target permission
     * missing from the dumpsys runtime list is unreadable,
     * never "not granted" — recording it as not granted would
     * lose it on restore, and reading it back as off would
     * fake a silenced permission.
     */
    private fun readGrantedPermissions(
        app: SelectedApp,
    ): Set<String>? {
        val result = safeExec(
            listOf("dumpsys", "package", app.packageName),
        )
        if (result.exitCode != 0) return null
        val requested = QuietPermissions.TARGET
            .filter { it in app.requestedPermissions }
        if (requested.isEmpty()) return emptySet()
        val map = QuietParsers.parseUser0RuntimePermissions(
            result.stdout,
        ) ?: return null
        if (requested.any { it !in map }) return null
        return requested.filter { map[it] == true }.toSet()
    }

    /** Current networking state, or null when unreadable. */
    private fun readNetworking(
        packageName: String,
    ): NetworkingState? {
        val result = safeExec(
            listOf(
                "cmd", "connectivity",
                "get-package-networking-enabled", packageName,
            )
        )
        if (result.exitCode != 0) return null
        return QuietParsers.parseNetworking(result.stdout, packageName)
            .takeIf { it != NetworkingState.UNKNOWN }
    }

    private fun readStates(
        apps: List<SelectedApp>,
    ): Triple<Boolean?, String, List<PackageState>> {
        val chainResult = safeExec(
            listOf("cmd", "connectivity", "get-chain3-enabled")
        )
        val chainEnabled =
            if (chainResult.exitCode == 0) {
                QuietParsers.parseChainEnabled(chainResult.stdout)
            } else {
                null
            }
        val chainDetail = when (chainEnabled) {
            true -> "联网限制总开关：已打开"
            false -> "联网限制总开关：未打开（限制不会生效，打开运营商静默会打开它）"
            null -> "联网限制总开关：读不到（${chainResult.describe()}）"
        }

        val states = apps.map { app ->
            val pkg = app.packageName

            // A user-added shared-identity package is skipped
            // the same way, unless this is its restore (record
            // proven, restore-only flag set by the caller), which
            // must read back for real to be confirmed.
            val sharedSkipped = app.custom &&
                app.sharedUserId != null &&
                !app.restoreOnlySystemIdentity
            if (app.restoreSkipped || sharedSkipped) {
                // No read-back commands either: a skipped package is
                // reported as skipped, never as silenced. A restore-
                // only system-identity package is read back for
                // real, so its restore can be confirmed.
                val reason = if (sharedSkipped &&
                    !app.restoreSkipped
                ) {
                    "共享身份，已跳过"
                } else {
                    "系统身份，已跳过"
                }
                return@map PackageState(
                    packageName = pkg,
                    label = app.label,
                    networking = NetworkingState.UNKNOWN,
                    networkingDetail = reason,
                    permissions = QuietPermissions.TARGET.map {
                        PermissionState(
                            permission = it,
                            requested = it in app.requestedPermissions,
                            granted = null,
                        )
                    },
                    runningPids = null,
                    processDetail = reason,
                    systemSkipped = true,
                )
            }

            val netResult = safeExec(
                listOf(
                    "cmd", "connectivity",
                    "get-package-networking-enabled", pkg,
                )
            )
            val networking =
                if (netResult.exitCode == 0) {
                    QuietParsers.parseNetworking(netResult.stdout, pkg)
                } else {
                    NetworkingState.UNKNOWN
                }
            val networkingDetail = when (networking) {
                NetworkingState.DENY -> "联网：已限制"
                NetworkingState.ALLOW -> "联网：未限制"
                NetworkingState.UNKNOWN ->
                    "联网：读不到（${netResult.describe()}）"
            }

            val dumpResult = safeExec(listOf("dumpsys", "package", pkg))
            val grantedMap =
                if (dumpResult.exitCode == 0) {
                    QuietParsers.parseUser0RuntimePermissions(dumpResult.stdout)
                } else {
                    null
                }
            val permissions = QuietPermissions.TARGET.map { permission ->
                PermissionState(
                    permission = permission,
                    requested = permission in app.requestedPermissions,
                    granted = when {
                        permission !in app.requestedPermissions -> null
                        grantedMap == null -> null
                        permission !in grantedMap -> null
                        else -> grantedMap[permission] == true
                    },
                )
            }

            val stopped = (
                if (dumpResult.exitCode == 0) {
                    QuietParsers.parseUser0Stopped(dumpResult.stdout)
                } else {
                    null
                }
                ) ?: runCatching { stoppedReader(pkg) }.getOrNull()
            val enabledSetting = (
                if (dumpResult.exitCode == 0) {
                    QuietParsers.parseUser0EnabledSetting(
                        dumpResult.stdout,
                    )
                } else {
                    null
                }
                ) ?: runCatching { enabledReader(pkg) }
                .getOrNull()?.let { if (it) 1 else 2 }

            val pidResult = safeExec(listOf("pidof", pkg))
            val pids = QuietParsers.parsePidof(pidResult)
            val processDetail = when {
                pids == null -> "进程：读不到（${pidResult.describe()}）"
                pids.isEmpty() -> "进程：未运行"
                else -> "进程：运行中（PID ${pids.joinToString(", ")}）"
            }

            PackageState(
                packageName = pkg,
                label = app.label,
                networking = networking,
                networkingDetail = networkingDetail,
                permissions = permissions,
                runningPids = pids,
                processDetail = processDetail,
                stopped = stopped,
                enabledSetting = enabledSetting,
            )
        }
        return Triple(chainEnabled, chainDetail, states)
    }
}
