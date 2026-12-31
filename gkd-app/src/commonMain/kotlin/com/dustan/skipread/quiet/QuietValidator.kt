package com.dustan.skipread.quiet

/**
 * Allow-list for carrier-quiet commands, ported from DQuiet. The
 * privileged command service can only ever run the exact commands this
 * feature needs, only for user 0, only for the known carrier
 * packages. The chain3 master switch is turned on by silencing and
 * is only ever turned off through the explicit user-confirmed
 * 关闭联网限制总开关 path after a completed restore, never as part
 * of turning the silence off.
 */
object QuietValidator {

    /** The only packages this feature may ever touch. The config file
     *  lists the same seven; the service re-checks against this list so a
     *  tampered config cannot widen the scope. Packages that run under
     *  a system or phone shared UID are deliberately not listed:
     *  Xiaomi/Huawei/Honor/Motorola carrier components (phone UID),
     *  the ColorOS log service and Xiaomi MiSight (system UID), and
     *  the Nubia component whose identity could not be verified. */
    val TARGET_PACKAGES: Set<String> = setOf(
        "com.vivo.devicereg",
        "com.mobiletools.systemhelper",
        "com.oppo.ctautoregist",
        "com.coloros.regservice",
        "com.meizu.regservice",
        "com.xiaomi.security.onetrack",
        "com.miui.analytics",
    )

    private val PACKAGE_REGEX =
        Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    fun isValidPackage(packageName: String): Boolean =
        PACKAGE_REGEX.matches(packageName)

    fun isAllowed(command: List<String>): Boolean {
        if (command.isEmpty()) return false
        return when {
            command == listOf(
                "cmd", "connectivity", "set-chain3-enabled", "true"
            ) -> true

            command == listOf(
                "cmd", "connectivity", "get-chain3-enabled"
            ) -> true

            // Explicit user-confirmed master-switch off, offered
            // only after the silence restore is complete.
            command == listOf(
                "cmd", "connectivity", "set-chain3-enabled", "false"
            ) -> true

            // Undo the force-stop stopped state on restore, only
            // for the known packages, only user 0.
            command.size == 7 &&
                command[0] == "cmd" && command[1] == "package" &&
                command[2] == "set-stopped-state" &&
                command[3] == "--user" && command[4] == "0" &&
                command[5] in TARGET_PACKAGES &&
                command[6] == "false" -> true

            command.size == 5 &&
                command[0] == "cmd" && command[1] == "connectivity" &&
                command.size == 5 && command[2] == "set-package-networking-enabled" &&
                (command[3] == "true" || command[3] == "false") &&
                command[4] in TARGET_PACKAGES -> true

            command.size == 4 &&
                command[0] == "cmd" && command[1] == "connectivity" &&
                command.size == 4 && command[2] == "get-package-networking-enabled" &&
                command[3] in TARGET_PACKAGES -> true

            command.size == 6 &&
                command[0] == "pm" &&
                (command[1] == "revoke" || command[1] == "grant") &&
                command[2] == "--user" && command[3] == "0" &&
                command[4] in TARGET_PACKAGES &&
                command[5] in QuietPermissions.TARGET -> true

            command.size == 5 &&
                command[0] == "am" && command[1] == "force-stop" &&
                command[2] == "--user" && command[3] == "0" &&
                command[4] in TARGET_PACKAGES -> true

            command.size == 2 && command[0] == "pidof" &&
                command[1] in TARGET_PACKAGES -> true

            command.size == 3 && command[0] == "dumpsys" &&
                command[1] == "package" &&
                command[2] in TARGET_PACKAGES -> true

            else -> false
        }
    }

    /**
     * Maps an allowed command to the command-service operation name and
     * its single argument (the package, or null). Returns null for
     * anything outside the allow-list, so the caller can refuse before
     * the privileged process is even asked.
     */
    fun operationFor(command: List<String>): Pair<String, String?>? {
        if (!isAllowed(command)) return null
        return when {
            command == listOf(
                "cmd", "connectivity", "set-chain3-enabled", "true"
            ) -> "quiet-chain3-on" to null

            command == listOf(
                "cmd", "connectivity", "get-chain3-enabled"
            ) -> "quiet-chain3-get" to null

            command == listOf(
                "cmd", "connectivity", "set-chain3-enabled", "false"
            ) -> "quiet-chain3-off" to null

            command.size == 7 && command[2] == "set-stopped-state" ->
                "quiet-unstop" to command[5]

            command.size == 5 && command[2] == "set-package-networking-enabled" ->
                (if (command[3] == "false") "quiet-pkg-net-off"
                else "quiet-pkg-net-on") to command[4]

            command.size == 4 && command[2] == "get-package-networking-enabled" ->
                "quiet-pkg-net-get" to command[3]

            command[0] == "pm" -> {
                val key = QuietPermissions.operationKey(command[5])
                    ?: return null
                "quiet-${command[1]}-$key" to command[4]
            }

            command[0] == "am" -> "quiet-force-stop" to command[4]
            command[0] == "pidof" -> "quiet-pidof" to command[1]
            command[0] == "dumpsys" -> "quiet-dumpsys-pkg" to command[2]
            else -> null
        }
    }
}
