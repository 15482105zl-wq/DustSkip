package com.dustan.skipread.quiet

/**
 * Allow-list for carrier-quiet commands, ported from DQuiet. The
 * privileged command service can only ever run the exact commands this
 * feature needs, only for user 0, only for the known carrier
 * packages and the user-added （自选） packages registered with it.
 * A user-added package is accepted only when it is in the caller's
 * registered set, matches the strict package-name pattern (so no
 * argument can smuggle shell syntax — commands are argv lists and
 * are never joined into a shell string), and is not a never-package
 * (DustSkip itself or Shizuku). The chain3 master switch is turned on by silencing and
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

    /** Whether a command may target [packageName]: a known preset
     *  package, or a user-added package in [customPackages] that
     *  passes the format and never-package checks. */
    fun isAllowedPackage(
        packageName: String,
        customPackages: Set<String> = emptySet(),
    ): Boolean =
        packageName in TARGET_PACKAGES ||
            (packageName in customPackages &&
                isValidPackage(packageName) &&
                !QuietCustom.isNeverPackage(packageName))

    fun isAllowed(
        command: List<String>,
        customPackages: Set<String> = emptySet(),
    ): Boolean {
        if (command.isEmpty()) return false
        fun pkg(name: String): Boolean =
            isAllowedPackage(name, customPackages)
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
                pkg(command[5]) &&
                command[6] == "false" -> true

            // Same un-stop without --user: some ROMs reject the
            // --user form of set-stopped-state.
            command.size == 5 &&
                command[0] == "cmd" && command[1] == "package" &&
                command[2] == "set-stopped-state" &&
                pkg(command[3]) &&
                command[4] == "false" -> true

            // pm enable fallback for the un-stop, user 0 only.
            // Only sent when the recorded original state was
            // enabled (engine side); pm disable is its mirror,
            // restoring a component that was disabled before
            // silencing.
            command.size == 5 &&
                command[0] == "pm" &&
                (command[1] == "enable" || command[1] == "disable") &&
                command[2] == "--user" && command[3] == "0" &&
                pkg(command[4]) -> true

            command.size == 5 &&
                command[0] == "cmd" && command[1] == "connectivity" &&
                command.size == 5 && command[2] == "set-package-networking-enabled" &&
                (command[3] == "true" || command[3] == "false") &&
                pkg(command[4]) -> true

            command.size == 4 &&
                command[0] == "cmd" && command[1] == "connectivity" &&
                command.size == 4 && command[2] == "get-package-networking-enabled" &&
                pkg(command[3]) -> true

            command.size == 6 &&
                command[0] == "pm" &&
                (command[1] == "revoke" || command[1] == "grant") &&
                command[2] == "--user" && command[3] == "0" &&
                pkg(command[4]) &&
                command[5] in QuietPermissions.TARGET -> true

            command.size == 5 &&
                command[0] == "am" && command[1] == "force-stop" &&
                command[2] == "--user" && command[3] == "0" &&
                pkg(command[4]) -> true

            command.size == 2 && command[0] == "pidof" &&
                pkg(command[1]) -> true

            command.size == 3 && command[0] == "dumpsys" &&
                command[1] == "package" &&
                pkg(command[2]) -> true

            else -> false
        }
    }

    /**
     * Maps an allowed command to the command-service operation name and
     * its single argument (the package, or null). Returns null for
     * anything outside the allow-list, so the caller can refuse before
     * the privileged process is even asked.
     */
    fun operationFor(
        command: List<String>,
        customPackages: Set<String> = emptySet(),
    ): Pair<String, String?>? {
        if (!isAllowed(command, customPackages)) return null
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

            command.size == 5 && command[2] == "set-stopped-state" ->
                "quiet-unstop-alt" to command[3]

            command.size == 5 && command[0] == "pm" &&
                command[1] == "enable" ->
                "quiet-pm-enable" to command[4]

            command.size == 5 && command[0] == "pm" &&
                command[1] == "disable" ->
                "quiet-pm-disable" to command[4]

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
