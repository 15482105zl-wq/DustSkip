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
     *  silence of a user-added component, or null when there is
     *  no record. Preset components do not record it: their
     *  restore always reopens networking. */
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
        app: SelectedApp,
        steps: MutableList<StepResult>,
    ): Boolean {
        val pkg = app.packageName

        if (app.systemIdentity) {
            steps += StepResult(
                pkg, app.label, "系统身份检查", true,
                "系统身份，已跳过，不做任何处理",
            )
            return false
        }

        // Record the original grant state before touching anything.
        // Without a trustworthy record, restore could not know what to
        // grant back, so skip this package rather than guess.
        if (records.get(pkg) == null) {
            val granted = readGrantedPermissions(pkg)
            if (granted == null) {
                steps += StepResult(
                    pkg, app.label, "记录原始权限", false,
                    "读不到主用户的权限状态，为避免恢复时出错，已跳过这个组件，其余继续。",
                )
                return false
            }
            val recorded = records.putIfAbsent(pkg, granted)
            // The record must actually be persisted before anything
            // is revoked: without it restore could not know what
            // to grant back and would falsely report success.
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

        if (records.getEnabled(pkg) == null) {
            val originalEnabled = app.applicationEnabled
            if (originalEnabled == null) {
                steps += StepResult(
                    pkg, app.label, "记录原始启用状态", false,
                    "读不到原来的启用状态，为避免恢复时误启用，已跳过这个组件，其余继续。",
                )
                return false
            }
            val recordedEnabled =
                records.putEnabledIfAbsent(pkg, originalEnabled)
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

        if (app.custom && records.getNetworking(pkg) == null) {
            // User-added components also record the original
            // networking state: if it was already restricted
            // before, restore must put that restriction back
            // instead of reopening it. Unreadable means skip,
            // same as an unreadable permission record.
            val original = readNetworking(pkg)
            if (original == null) {
                steps += StepResult(
                    pkg, app.label, "记录原始联网状态", false,
                    "读不到原来的联网状态，为避免恢复时出错，已跳过这个组件，其余继续。",
                )
                return false
            }
            val recordedNet =
                records.putNetworkingIfAbsent(pkg, original)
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
            val expectedNetworking: NetworkingState,
            val originalEnabled: Boolean?,
            val disableResult: CommandResult?,
        )
        val pending = mutableListOf<PendingRestore>()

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
            val originalEnabled = records.getEnabled(pkg)
            val unstopCommands = mutableListOf(
                listOf(
                    "cmd", "package", "set-stopped-state",
                    "--user", "0", pkg, "false",
                ),
                listOf(
                    "cmd", "package", "set-stopped-state", pkg, "false",
                ),
            )
            if (originalEnabled == true) {
                unstopCommands +=
                    listOf("pm", "enable", "--user", "0", pkg)
            }
            val unstop = unstopCommands.map { safeExec(it) }

            // A user-added component goes back to the networking
            // state recorded before its first silence (which may
            // already have been restricted); preset components
            // and unrecorded ones reopen.
            val expectedNetworking =
                if (app.custom) {
                    records.getNetworking(pkg)
                        ?: NetworkingState.ALLOW
                } else {
                    NetworkingState.ALLOW
                }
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

            val recorded = records.get(pkg)
            if (recorded == null) {
                steps += StepResult(
                    pkg, app.label, "恢复权限", true,
                    "没有原始记录，只放开联网，不授予任何权限",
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
            // the record and can be retried with it. The chain3
            // master switch is deliberately left alone.
            // Originally disabled: put it back to disabled
            // last, after networking and grants (a disabled
            // package can refuse grants), in case anything
            // enabled it meanwhile.
            val disableResult = if (originalEnabled == false) {
                safeExec(listOf("pm", "disable", "--user", "0", pkg))
            } else {
                null
            }
            if (disableResult != null) {
                steps += StepResult(
                    pkg, app.label, "恢复原来的停用状态",
                    disableResult.succeeded, disableResult.describe(),
                )
            }
            pending += PendingRestore(
                app, recorded, allOk, unstop, expectedNetworking,
                originalEnabled, disableResult,
            )
        }

        val (chainEnabled, chainDetail, states) = readStates(apps)
        val statesByPackage = states.associateBy { it.packageName }
        for (pendingRestore in pending) {
            val (app, recorded, _, unstop, expectedNet) = pendingRestore
            val originalEnabled = pendingRestore.originalEnabled
            val disableResult = pendingRestore.disableResult
            val pkg = app.packageName
            val state = statesByPackage[pkg]
            val networkingOk = state?.networking == expectedNet
            val permissionsOk = recorded.orEmpty().all { permission ->
                permission !in app.requestedPermissions ||
                    state?.permissions
                        ?.firstOrNull { it.permission == permission }
                        ?.granted == true
            }
            // Permissions truly back and the force-stop state truly
            // cleared. The stopped flag alone being unparseable on
            // this ROM is not a life sentence: with networking and
            // permissions read back restored and the un-stop
            // command itself successful (or the process running),
            // the restore completes instead of bricking the switch.
            val stoppedOk = quietStoppedCleared(
                state,
                unstopCommandSucceeded = unstop.any { it.succeeded } &&
                    networkingOk && permissionsOk,
            )
            steps += StepResult(
                pkg, app.label, "解除强制停止", stoppedOk,
                when {
                    stoppedOk && state?.stopped == null &&
                        state?.runningPids?.isNotEmpty() != true ->
                        "读不到强制停止标记，但解除命令成功、" +
                            "联网和权限已回读恢复，按已解除处理"
                    stoppedOk && unstop.any { it.succeeded } ->
                        unstop.first { it.succeeded }.describe()
                    stoppedOk ->
                        "命令没成功（${unstop.last().describe()}），" +
                            "但回读确认已不在强制停止状态"
                    state?.stopped == true ->
                        "回读仍是强制停止状态（${unstop.last().describe()}），" +
                            "联网和权限已恢复时不再卡住关闭，" +
                            "组件由系统需要时拉起"
                    else ->
                        "读不到强制停止状态（${unstop.last().describe()}）"
                },
            )
            // Read-back decides, not command exit codes: a grant
            // command can report failure while the permission is
            // in fact back, and vice versa. When networking and
            // every recorded permission read back restored, the
            // restore is complete even if this ROM will not clear
            // the stopped flag for a component with no launcher
            // entry to open by hand — keeping it restore-
            // unfinished forever bricked the switch (boss device,
            // 1.7.36: networking open, still 未恢复， retry loop).
            // The stopped step above still reports honestly.
            val enabledOk = when (originalEnabled) {
                null -> true
                true -> state?.enabledSetting == null ||
                    state.enabledSetting in 0..1
                false -> state?.enabledSetting in 2..4 ||
                    (state?.enabledSetting == null &&
                        disableResult?.succeeded == true)
            }
            if (networkingOk && permissionsOk && enabledOk) {
                if (recorded != null) records.clear(pkg)
                if (app.custom) records.clearNetworking(pkg)
                records.clearEnabled(pkg)
                steps += StepResult(
                    pkg, app.label, "恢复确认", true,
                    if (stoppedOk) {
                        "联网和权限已回读恢复"
                    } else {
                        "联网和权限已回读恢复；强制停止标记" +
                            "系统不让清，不再卡住关闭"
                    },
                )
            } else {
                steps += StepResult(
                    pkg, app.label, "恢复确认", false,
                    "未完全恢复，原始记录保留，可再次点关闭重试",
                )
            }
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

    /** Granted target permissions for user 0, or null when unreadable. */
    private fun readGrantedPermissions(packageName: String): Set<String>? {
        val result = safeExec(listOf("dumpsys", "package", packageName))
        if (result.exitCode != 0) return null
        val map = QuietParsers.parseUser0RuntimePermissions(result.stdout)
            ?: return null
        return QuietPermissions.TARGET
            .filter { map[it] == true }
            .toSet()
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

            if (app.restoreSkipped) {
                // No read-back commands either: a skipped package is
                // reported as skipped, never as silenced. A restore-
                // only system-identity package is read back for
                // real, so its restore can be confirmed.
                return@map PackageState(
                    packageName = pkg,
                    label = app.label,
                    networking = NetworkingState.UNKNOWN,
                    networkingDetail = "系统身份，已跳过",
                    permissions = QuietPermissions.TARGET.map {
                        PermissionState(
                            permission = it,
                            requested = it in app.requestedPermissions,
                            granted = null,
                        )
                    },
                    runningPids = null,
                    processDetail = "系统身份，已跳过",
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
                        else -> grantedMap[permission] == true
                    },
                )
            }

            val stopped =
                if (dumpResult.exitCode == 0) {
                    QuietParsers.parseUser0Stopped(dumpResult.stdout)
                } else {
                    null
                }
            val enabledSetting =
                if (dumpResult.exitCode == 0) {
                    QuietParsers.parseUser0EnabledSetting(
                        dumpResult.stdout,
                    )
                } else {
                    null
                }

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
