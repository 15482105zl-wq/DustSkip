package com.dustan.skipread.quiet

/**
 * Carrier-quiet core models, ported from DQuiet. This feature is a
 * self-contained block: its own package, its own storage, and errors
 * here must never affect skip-ads, notification reading or call DND.
 */

/** Which section a known component belongs to on the page. */
enum class QuietGroup {
    /** Carrier preinstalled components （运营商组件）. */
    CARRIER,

    /** Vendor data components （厂商数据组件）, e.g. Xiaomi
     *  analytics; never presented as carrier components. */
    VENDOR,
}

/** One known component from the target config file. */
data class QuietTarget(
    val packageName: String,
    /** Display name from the config, e.g. vivo 移动/电信组件. */
    val note: String,
    /** True when this component has not been verified on a real
     *  device yet; the page labels it 未实机验证. */
    val unverified: Boolean = false,
    val group: QuietGroup = QuietGroup.CARRIER,
)

/** An installed target, ready for the engine. */
data class SelectedApp(
    val packageName: String,
    val label: String,
    val requestedPermissions: Set<String>,
    /** applicationInfo.uid as read from the package manager;
     *  null when unreadable. */
    val uid: Int? = null,
    /** PackageInfo.sharedUserId; null when the package has none. */
    val sharedUserId: String? = null,
    val unverified: Boolean = false,
    val group: QuietGroup = QuietGroup.CARRIER,
    /** True for a user-added （自选） component: its original
     *  networking state is recorded too, so restore puts back
     *  exactly what was there instead of always reopening. */
    val custom: Boolean = false,
    /** Restore-only exception: this package was silenced here
     *  (an original record exists) and has since become a system
     *  identity. Silencing it stays forbidden, but the restorative
     *  commands (networking back, recorded permissions back,
     *  un-stop) may still run, so restore/delete always has an
     *  exit instead of being skipped forever. Only ever set for
     *  a restore operation, never for silence or check. */
    val restoreOnlySystemIdentity: Boolean = false,
    /** Effective enabled state (ApplicationInfo.enabled) as
     *  read before silencing; null when unreadable. Recorded
     *  so restore never pm-enables a component that was
     *  disabled before it was silenced. */
    val applicationEnabled: Boolean? = true,
    /** Key-role reading for this package: true = confirmed
     *  key role, false = confirmed not, null = unreadable.
     *  Silencing fails closed unless this is false; restore
     *  and check always run. Applies to preset and
     *  user-added components alike. */
    val keyRole: Boolean? = false,
) {
    /** System-identity packages are skipped entirely: no command is
     *  ever sent for them. See isSystemIdentity. */
    val systemIdentity: Boolean
        get() = isSystemIdentity(uid, sharedUserId)

    /** Skipped even on restore: system identity without the
     *  restore-only exception above. */
    val restoreSkipped: Boolean
        get() = systemIdentity && !restoreOnlySystemIdentity
}

data class CommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
) {
    val combined: String
        get() = listOf(stdout.trim(), stderr.trim())
            .filter { it.isNotEmpty() }
            .joinToString("\n")

    /**
     * Exit code alone is not proof: some shell commands print an
     * exception yet still return 0, so treat those as failures too.
     * Only real failure signals count, not the whole output: a
     * marker word in stderr, or a stdout line that starts with an
     * explicit exception class name. The same words inside normal
     * stdout (a package name, a help text) stay a success.
     */
    val succeeded: Boolean
        get() {
            if (exitCode != 0) return false
            // Benign zero-count lines ("0 errors", "failed: 0")
            // carry a marker word but report success; judging
            // them as failure made the success test too narrow
            // for commands that print a summary to stderr.
            val stderrText = stderr.lineSequence()
                .filterNot { BENIGN_STDERR_LINE.containsMatchIn(it) }
                .joinToString("\n")
            val stderrFailure = STDERR_FAILURE_MARKERS.any {
                stderrText.contains(it, ignoreCase = true)
            }
            if (stderrFailure) return false
            return stdout.lineSequence().none {
                val line = it.trimStart()
                EXCEPTION_CLASS_LINE.containsMatchIn(line) ||
                    STDOUT_FAILURE_PREFIXES.any { p ->
                        line.startsWith(p, ignoreCase = true)
                    }
            }
        }

    private companion object {
        val STDERR_FAILURE_MARKERS = listOf(
            "__DUSTSKIP_STREAM_TIMEOUT__",
            "Exception",
            "error:",
            "not allowed",
            "permission denial",
            "failure calling service",
            "unknown command",
            "error",
            "failed",
        )

        val STDOUT_FAILURE_PREFIXES = listOf(
            "Failure calling service",
            "Unknown command",
        )

        /** Zero-count summary lines, not failure reports.
         *  The whole line must be the zero count: a line like
         *  "0 errors, 1 failed" carries a real failure after
         *  the benign head and must not be dropped whole. */
        val BENIGN_STDERR_LINE = Regex(
            "^\\s*(0|no)\\s+(errors?|failures?|failed)(\\s+(found|reported))?\\s*\\.?\\s*$" +
                "|^\\s*(errors?|failures?|failed)\\s*[:=]\\s*0\\s*\\.?\\s*$",
            RegexOption.IGNORE_CASE,
        )

        /** A line starting with an explicit exception class name,
         *  e.g. `java.lang.SecurityException: ...` or
         *  `SecurityException: ...`. */
        val EXCEPTION_CLASS_LINE = Regex(
            "^([A-Za-z_$][A-Za-z0-9_$]*\\.)*" +
                "([A-Za-z_$][A-Za-z0-9_$]*(Exception|Error)" +
                "|Exception|Error)\\b",
        )
    }

    fun describe(): String {
        val out = combined
        return when {
            succeeded && out.isNotEmpty() -> out
            succeeded -> "完成"
            out.isNotEmpty() -> "失败（退出码 $exitCode）：$out"
            else -> "失败（退出码 $exitCode），系统没有给出原因"
        }
    }
}

fun interface CommandExecutor {
    fun exec(command: List<String>): CommandResult
}

data class StepResult(
    val packageName: String?,
    val label: String?,
    val action: String,
    val success: Boolean,
    val detail: String,
)

data class PermissionState(
    val permission: String,
    val requested: Boolean,
    /** null = could not be read */
    val granted: Boolean?,
)

enum class NetworkingState { ALLOW, DENY, UNKNOWN }

data class PackageState(
    val packageName: String,
    val label: String,
    val networking: NetworkingState,
    val networkingDetail: String,
    val permissions: List<PermissionState>,
    /** null = could not be read */
    val runningPids: List<Int>?,
    val processDetail: String,
    /** Force-stop (stopped) state for user 0 as read back from
     *  dumpsys package; null = could not be read. Restore is only
     *  complete when this is false again. */
    val stopped: Boolean? = null,
    /** User-0 enabled setting from dumpsys (0 default,
     *  1 enabled, 2/3/4 disabled); null when unreadable. */
    val enabledSetting: Int? = null,
    /** True when the package runs under a system identity and was
     *  skipped without any command being sent for it. */
    val systemSkipped: Boolean = false,
)

data class OperationReport(
    val title: String,
    val chainEnabled: Boolean?,
    val chainDetail: String,
    val steps: List<StepResult>,
    val states: List<PackageState>,
) {
    val failedSteps: Int get() = steps.count { !it.success }
}

object QuietPermissions {
    // Order matters: this is the order revokes are issued in.
    val TARGET: List<String> = listOf(
        "android.permission.ACCESS_BACKGROUND_LOCATION",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.SEND_SMS",
    )

    fun displayName(permission: String): String = when (permission) {
        "android.permission.ACCESS_BACKGROUND_LOCATION" -> "后台定位"
        "android.permission.ACCESS_FINE_LOCATION" -> "精确位置"
        "android.permission.ACCESS_COARSE_LOCATION" -> "大致位置"
        "android.permission.SEND_SMS" -> "发送短信"
        else -> permission.substringAfterLast('.')
    }

    /** Short key used to encode the permission into a command-service
     *  operation name, so no second argument is needed. */
    fun operationKey(permission: String): String? = when (permission) {
        "android.permission.ACCESS_BACKGROUND_LOCATION" -> "bg-location"
        "android.permission.ACCESS_FINE_LOCATION" -> "fine-location"
        "android.permission.ACCESS_COARSE_LOCATION" -> "coarse-location"
        "android.permission.SEND_SMS" -> "send-sms"
        else -> null
    }

    fun fromOperationKey(key: String): String? =
        TARGET.firstOrNull { operationKey(it) == key }
}
