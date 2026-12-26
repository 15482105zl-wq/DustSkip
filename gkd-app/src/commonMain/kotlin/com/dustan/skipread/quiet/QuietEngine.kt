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
}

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
        )
        val pending = mutableListOf<PendingRestore>()

        for (app in apps) {
            val pkg = app.packageName
            if (app.systemIdentity) {
                // Skipped on restore too: never send commands for a
                // system-identity package, and say so honestly. Its
                // original record (if any) is kept untouched.
                steps += StepResult(
                    pkg, app.label, "系统身份检查", true,
                    "系统身份，已跳过，不做任何处理",
                )
                continue
            }
            var allOk = true

            val network = safeExec(
                listOf(
                    "cmd", "connectivity",
                    "set-package-networking-enabled", "true", pkg,
                )
            )
            if (!network.succeeded) allOk = false
            steps += StepResult(
                pkg, app.label, "放开联网", network.succeeded,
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
                for (permission in QuietPermissions.TARGET) {
                    if (permission !in recorded) continue
                    val name = QuietPermissions.displayName(permission)
                    if (permission !in app.requestedPermissions) {
                        steps += StepResult(
                            pkg, app.label, "恢复$name", true,
                            "现在已不申请这个权限，已跳过",
                        )
                        continue
                    }
                    val result = safeExec(
                        listOf(
                            "pm", "grant", "--user", "0", pkg, permission
                        )
                    )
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
            pending += PendingRestore(app, recorded, allOk)
        }

        val (chainEnabled, chainDetail, states) = readStates(apps)
        val statesByPackage = states.associateBy { it.packageName }
        for ((app, recorded, commandsOk) in pending) {
            val pkg = app.packageName
            val state = statesByPackage[pkg]
            val networkingOk =
                state?.networking == NetworkingState.ALLOW
            val permissionsOk = recorded.orEmpty().all { permission ->
                permission !in app.requestedPermissions ||
                    state?.permissions
                        ?.firstOrNull { it.permission == permission }
                        ?.granted == true
            }
            if (commandsOk && networkingOk && permissionsOk) {
                if (recorded != null) records.clear(pkg)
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

            if (app.systemIdentity) {
                // No read-back commands either: a skipped package is
                // reported as skipped, never as silenced.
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
            )
        }
        return Triple(chainEnabled, chainDetail, states)
    }
}
