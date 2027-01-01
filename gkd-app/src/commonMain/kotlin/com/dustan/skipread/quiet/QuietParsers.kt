package com.dustan.skipread.quiet

/** Output parsers ported from DQuiet: real state is read back from the
 *  system, never inferred from a command not erroring. */
object QuietParsers {

    /** `cmd connectivity get-chain3-enabled` prints `chain:enabled` or
     *  `chain:disabled`. Returns null when the output is unrecognisable. */
    fun parseChainEnabled(stdout: String): Boolean? {
        val text = stdout.trim().lowercase()
        return when {
            text.contains("chain:enabled") -> true
            text.contains("chain:disabled") -> false
            else -> null
        }
    }

    /** `cmd connectivity get-package-networking-enabled PKG` prints
     *  `PKG:allow` or `PKG:deny`. */
    fun parseNetworking(stdout: String, packageName: String): NetworkingState {
        for (line in stdout.lineSequence()) {
            val t = line.trim()
            if (t == "$packageName:allow") return NetworkingState.ALLOW
            if (t == "$packageName:deny") return NetworkingState.DENY
        }
        return NetworkingState.UNKNOWN
    }

    /** `pidof PKG` prints space-separated pids, or nothing (exit 1)
     *  when the process is not running. Any stderr means unknown. */
    fun parsePidof(result: CommandResult): List<Int>? {
        if (result.stderr.isNotBlank()) return null
        val tokens = result.stdout.trim().split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        val pids = tokens.mapNotNull { it.toIntOrNull() }
        return when {
            pids.isNotEmpty() && pids.size == tokens.size -> pids
            tokens.isEmpty() && (result.exitCode == 0 || result.exitCode == 1) ->
                emptyList()
            else -> null
        }
    }

    /**
     * Reads the force-stop (stopped) flag for user 0 out of
     * `dumpsys package PKG`: the `User 0:` line carries
     * `stopped=true|false`. Returns null when the user-0 line or
     * the flag cannot be found (state unknown, never guessed).
     */
    fun parseUser0Stopped(dumpsys: String): Boolean? {
        // 扫 User 0 整段（有些 ROM 把 stopped= 折到下一行），
        // 到下一个 User N: 段为止，别读到其他用户的状态。
        var inUser0 = false
        for (line in dumpsys.lines()) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("User 0:")) {
                inUser0 = true
            } else if (inUser0 &&
                Regex("^User \\d+:").containsMatchIn(trimmed)
            ) {
                break
            }
            if (!inUser0) continue
            // Some ROMs spell the flag mStopped= / Stopped= in the
            // user section; accept those spellings too instead of
            // reporting the state unreadable forever.
            val match = Regex("""\b[mM]?[Ss]topped=(true|false)\b""")
                .find(trimmed) ?: continue
            return match.groupValues[1] == "true"
        }
        return null
    }

    /** User-0 enabled setting from `dumpsys package PKG`
     *  (`enabled=0..4` on the User 0 line); null when absent. */
    fun parseUser0EnabledSetting(dumpsys: String): Int? {
        var inUser0 = false
        for (line in dumpsys.lines()) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("User 0:")) {
                inUser0 = true
            } else if (inUser0 &&
                Regex("^User \\d+:").containsMatchIn(trimmed)
            ) {
                break
            }
            if (!inUser0) continue
            val match = Regex("""\benabled=(\d+)\b""")
                .find(trimmed) ?: continue
            return match.groupValues[1].toIntOrNull()
        }
        return null
    }

    /** 旧安卓没有 set-stopped-state 子命令时的识别。 */
    fun isSetStoppedStateUnsupported(result: CommandResult): Boolean {
        val text = (result.stdout + "\n" + result.stderr).lowercase()
        return !result.succeeded && (
            "set-stopped-state" in text &&
                ("unknown" in text || "invalid" in text ||
                    "no such" in text || "not found" in text ||
                    "usage" in text)
            )
    }

    /**
     * Reads runtime-permission grant state for user 0 out of
     * `dumpsys package PKG`. Returns a map permission -> granted for the
     * permissions listed in the user-0 runtime section, or null when the
     * user-0 section cannot be found at all (state unknown). Other
     * users' sections are never read.
     */
    fun parseUser0RuntimePermissions(dumpsys: String): Map<String, Boolean>? {
        val lines = dumpsys.lines()
        val user0Start = lines.indexOfFirst {
            it.trimStart().startsWith("User 0:")
        }
        if (user0Start < 0) return null

        val result = mutableMapOf<String, Boolean>()
        var sawRuntime = false
        var inRuntime = false
        var runtimeIndent = -1
        for (i in user0Start + 1 until lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            // Next user section ends user 0.
            if (Regex("^User \\d+:").containsMatchIn(trimmed) &&
                !trimmed.startsWith("User 0:")
            ) break
            if (trimmed == "runtime permissions:") {
                sawRuntime = true
                inRuntime = true
                runtimeIndent = line.length - line.trimStart().length
                continue
            }
            if (inRuntime) {
                val indent = line.length - line.trimStart().length
                // A new section header at the same or shallower indent
                // ends the runtime-permissions list.
                if (trimmed.isNotEmpty() && indent <= runtimeIndent &&
                    trimmed.endsWith(":")
                ) {
                    inRuntime = false
                    continue
                }
                val match = Regex(
                    "^([\\w.]+):\\s*granted=(true|false)"
                ).find(trimmed)
                if (match != null) {
                    result[match.groupValues[1]] =
                        match.groupValues[2] == "true"
                }
            }
        }
        // No runtime section at all is unreadable, not an
        // empty grant list: fail closed.
        return if (sawRuntime) result else null
    }
}
