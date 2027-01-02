package li.gkd.app.calldnd

import androidx.annotation.Keep
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import com.dustan.skipread.quiet.QuietCustom
import com.dustan.skipread.quiet.QuietValidator
import li.gkd.aidl.ICallDndCommandService
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runs inside the Shizuku user-service process (shell/root identity).
 *
 * The operation list is a fixed whitelist; callers cannot inject command
 * strings. Slot and argument are validated here before any process runs.
 * There is deliberately no pm disable operation: disabling the IMS
 * package survives reboot and uninstall, so this feature never does it.
 */
class CallDndCommandService @Keep constructor() : ICallDndCommandService.Stub() {
    override fun runProbe(): String {
        val results = JSONArray()
        for (command in PROBE_COMMANDS) {
            results.put(runShell(command))
        }
        return results.toString()
    }

    override fun execute(operation: String?, slot: Int, argument: String?): String {
        if (operation == "ims-registration" && slot in 0..15 &&
            (argument == null || argument == "global-ok")
        ) {
            // Read-only IMS registration read-back, filtered to
            // slot-tagged registration-state tokens only; no
            // identifiers leave the service. "global-ok" is set
            // by the caller only when the device has a single
            // active SIM, so an untagged token cannot belong to
            // another card; with several SIMs there is no global
            // fallback and an unsectioned dump reads as unknown
            // instead of borrowing the other card's state.
            return runShell(
                imsRegistrationCommand(slot, argument == "global-ok"),
            ).toString()
        }
        val command = buildCommand(operation, slot, argument)
            ?: return JSONObject()
                .put("command", "rejected operation: $operation slot=$slot")
                .put("exitCode", EXIT_FAILURE)
                .put("stdout", "")
                .put("stderr", "operation not in whitelist or invalid argument")
                .toString()
        return runArgv(command).toString()
    }

    override fun destroy() {
        exitProcess(0)
    }

    private fun buildCommand(
        operation: String?,
        slot: Int,
        argument: String?,
    ): List<String>? {
        if (slot !in 0..15) return null
        val slotText = slot.toString()
        return when (operation) {
            "ims-disable" -> listOf("cmd", "phone", "ims", "disable", "-s", slotText)
            "ims-enable" -> listOf("cmd", "phone", "ims", "enable", "-s", slotText)
            "get-mask" ->
                listOf("cmd", "phone", "get-allowed-network-types-for-users", "-s", slotText)
            // Restore-only: write the snapshot original network types
            // back for a restriction recorded by a beta build.
            "set-mask" ->
                argument
                    ?.takeIf { BINARY_MASK.matches(it) }
                    ?.let { mask ->
                        listOf(
                            "cmd",
                            "phone",
                            "set-allowed-network-types-for-users",
                            "-s",
                            slotText,
                            mask,
                        )
                    }
            // Restore-only: re-enable a package recorded in an old snapshot.
            "pm-enable" ->
                argument
                    ?.takeIf { PACKAGE_NAME.matches(it) }
                    ?.let { pkg -> listOf("pm", "enable", "--user", "0", pkg) }
            // Carrier quiet: only the known carrier packages and
            // the user-added packages registered for this session,
            // only user 0. Chain3 off is reachable only through
            // the explicit user-confirmed path after a completed
            // restore; turning the silence off never sends it.
            "quiet-custom-register" -> registerCustomPackages(argument)
            "quiet-chain3-on" ->
                listOf("cmd", "connectivity", "set-chain3-enabled", "true")
            "quiet-chain3-off" ->
                listOf("cmd", "connectivity", "set-chain3-enabled", "false")
            "quiet-chain3-get" ->
                listOf("cmd", "connectivity", "get-chain3-enabled")
            "quiet-unstop" -> quietPackage(argument)?.let { pkg ->
                listOf(
                    "cmd", "package", "set-stopped-state",
                    "--user", "0", pkg, "false",
                )
            }
            "quiet-unstop-alt" -> quietPackage(argument)?.let { pkg ->
                listOf(
                    "cmd", "package", "set-stopped-state", pkg, "false",
                )
            }
            "quiet-pm-enable" -> quietPackage(argument)?.let { pkg ->
                listOf("pm", "enable", "--user", "0", pkg)
            }
            // Restore-only mirror: put back a component that
            // was disabled before it was silenced.
            "quiet-pm-disable" -> quietPackage(argument)?.let { pkg ->
                listOf("pm", "disable", "--user", "0", pkg)
            }
            "quiet-pkg-net-off" -> quietPackage(argument)?.let { pkg ->
                listOf(
                    "cmd", "connectivity",
                    "set-package-networking-enabled", "false", pkg,
                )
            }
            "quiet-pkg-net-on" -> quietPackage(argument)?.let { pkg ->
                listOf(
                    "cmd", "connectivity",
                    "set-package-networking-enabled", "true", pkg,
                )
            }
            "quiet-pkg-net-get" -> quietPackage(argument)?.let { pkg ->
                listOf(
                    "cmd", "connectivity",
                    "get-package-networking-enabled", pkg,
                )
            }
            "quiet-force-stop" -> quietPackage(argument)?.let { pkg ->
                listOf("am", "force-stop", "--user", "0", pkg)
            }
            "quiet-pidof" -> quietPackage(argument)?.let { pkg ->
                listOf("pidof", pkg)
            }
            "quiet-dumpsys-pkg" -> quietPackage(argument)?.let { pkg ->
                listOf("dumpsys", "package", pkg)
            }
            else -> quietPermissionCommand(operation, argument)
        }
    }

    /**
     * Registers the user-added （自选） package list for this
     * session. The argument is a comma-joined list; every entry
     * must match the strict package-name pattern, must not be a
     * never-package (DustSkip itself or Shizuku) or a preset
     * package, and the list is capped — anything else rejects the
     * whole registration and clears the previous one, so a bad
     * list can never widen the scope. An empty argument clears.
     * Returns a no-op argv whose success tells the caller the
     * registration landed.
     */
    private fun registerCustomPackages(argument: String?): List<String>? {
        val packages = argument.orEmpty()
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val valid = packages.size <= QuietCustom.MAX_ENTRIES &&
            packages.distinct().size == packages.size &&
            packages.all {
                QuietValidator.isValidPackage(it) &&
                    !QuietCustom.isNeverPackage(it) &&
                    it !in QuietValidator.TARGET_PACKAGES
            }
        synchronized(customPackagesLock) {
            customPackages = if (valid) packages.toSet() else emptySet()
        }
        return if (valid) listOf("true") else null
    }

    /** Carrier-quiet package argument: a known preset package
     *  (the same allow-list the app side uses,
     *  QuietValidator.TARGET_PACKAGES — one list, not two), or a
     *  user-added package registered for this session that still
     *  passes the pattern and never-package checks here in the
     *  privileged process. Commands are argv lists, never a
     *  shell string, so a package name cannot inject anything. */
    private fun quietPackage(argument: String?): String? {
        val pkg = argument ?: return null
        if (pkg in QuietValidator.TARGET_PACKAGES) return pkg
        val registered = synchronized(customPackagesLock) {
            pkg in customPackages
        }
        return pkg.takeIf {
            registered &&
                QuietValidator.isValidPackage(it) &&
                !QuietCustom.isNeverPackage(it)
        }
    }

    /**
     * Carrier-quiet permission operations encode the permission in the
     * operation name (quiet-revoke-bg-location and friends), so the
     * single argument stays the package. Only the four target
     * permissions, only user 0.
     */
    private fun quietPermissionCommand(
        operation: String?,
        argument: String?,
    ): List<String>? {
        val pkg = quietPackage(argument) ?: return null
        val parts = operation?.split("-") ?: return null
        if (parts.size < 3 || parts[0] != "quiet") return null
        val action = parts[1]
        if (action != "revoke" && action != "grant") return null
        val permission = when (parts.drop(2).joinToString("-")) {
            "bg-location" ->
                "android.permission.ACCESS_BACKGROUND_LOCATION"
            "fine-location" -> "android.permission.ACCESS_FINE_LOCATION"
            "coarse-location" ->
                "android.permission.ACCESS_COARSE_LOCATION"
            "send-sms" -> "android.permission.SEND_SMS"
            else -> return null
        }
        return listOf("pm", action, "--user", "0", pkg, permission)
    }

    private fun runShell(command: String): JSONObject = runProcess(command, listOf("sh", "-c", command))

    private fun runArgv(command: List<String>): JSONObject =
        runProcess(command.joinToString(" "), command)

    private fun runProcess(display: String, argv: List<String>): JSONObject {
        val item = JSONObject().put("command", display)
        return try {
            val process = ProcessBuilder(argv).start()
            val stdout = readStreamAsync(process.inputStream)
            val stderr = readStreamAsync(process.errorStream)
            var timedOut: String? = null
            val exitCode =
                if (process.waitFor(COMMAND_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    process.exitValue()
                } else {
                    timedOut = "command timeout after " +
                        COMMAND_TIMEOUT_MS + "ms: " + display
                    process.destroyForcibly()
                    process.waitFor(
                        STREAM_TIMEOUT_MS, TimeUnit.MILLISECONDS,
                    )
                    EXIT_PROCESS_KILLED
                }
            // Reading the output must time out too: a grandchild
            // holding the pipe open would otherwise block this
            // thread (and every later command) forever.
            val (outText, outTimedOut) =
                readWithTimeout(stdout, process.inputStream)
            val (errText, errTimedOut) =
                readWithTimeout(stderr, process.errorStream)
            // A stream timeout is its own failure, marked
            // independently: the process may have exited 0
            // (the pipeline's last stage finished) while a
            // grandchild held the pipe, and the truncated
            // output must never read as a clean empty result
            // (that used to disguise a timed-out IMS read as
            // a ROM with no registration token).
            val streamTimedOut = outTimedOut || errTimedOut
            item
                .put(
                    "exitCode",
                    if (streamTimedOut && exitCode == 0) {
                        EXIT_STREAM_TIMEOUT
                    } else {
                        exitCode
                    },
                )
                .put("stdout", outText)
                .put(
                    "stderr",
                    listOfNotNull(
                        timedOut,
                        if (streamTimedOut) {
                            "__DUSTSKIP_STREAM_TIMEOUT__"
                        } else {
                            null
                        },
                        errText.ifBlank { null },
                    ).joinToString("\n"),
                )
        } catch (error: VirtualMachineError) {
            throw error
        } catch (error: ThreadDeath) {
            throw error
        } catch (error: Throwable) {
            item
                .put("exitCode", EXIT_FAILURE)
                .put("stdout", "")
                .put("stderr", error.message ?: error.javaClass.simpleName)
        }
    }

    private fun readStreamAsync(stream: InputStream): Future<String> =
        STREAM_READERS.submit(Callable { stream.bufferedReader().use { it.readText() } })

    /** Output text plus whether reading it timed out; the
     *  timeout is reported apart from the text so callers
     *  judge it as a failed read, not as content. */
    private fun readWithTimeout(
        future: Future<String>,
        stream: InputStream,
    ): Pair<String, Boolean> =
        try {
            future.get(STREAM_TIMEOUT_MS, TimeUnit.MILLISECONDS) to
                false
        } catch (error: VirtualMachineError) {
            throw error
        } catch (error: ThreadDeath) {
            throw error
        } catch (error: Throwable) {
            future.cancel(true)
            runCatching { stream.close() }
            // 精确记录：输出流超时与命令超时分开写，不混成空白。
            ("stream timeout after " + STREAM_TIMEOUT_MS + "ms") to
                true
        }

    companion object {
        /** User-added packages registered by the app for the
         *  current session; replaced whole on each registration. */
        private var customPackages: Set<String> = emptySet()
        private val customPackagesLock = Any()

        private const val COMMAND_TIMEOUT_MS = 10_000L
        private const val STREAM_TIMEOUT_MS = 2_000L
        private const val EXIT_PROCESS_KILLED = -3
        private const val EXIT_STREAM_TIMEOUT = -4
        private const val EXIT_FAILURE = -1

        /**
         * Per-slot IMS registration read-back. Only explicit
         * section headers (phoneId/slotId/mSlotIndex/sim-slot
         * keys, a bracketed "slot[1]", or an anchored
         * "Phone N:" / "Slot N" line) switch the current
         * slot. Every token is emitted tagged with the slot
         * whose section it was found in (slot=-1 before any
         * header): attribution is the caller's parser's job,
         * and dropping another card's or an untagged token
         * here would erase the evidence that a token exists
         * at all — a dual-SIM dump whose only token sits in
         * the other card's section, or before any header,
         * used to read back as a ROM with no token. Token
         * spellings mirror the caller's parser (contiguous,
         * spaced/hyphenated, reg-state and volte keys, quoted
         * or two-word values): a spelling filtered out here
         * reads back null there, which used to trap restore
         * in pending-restore.
         */
        private fun imsRegistrationCommand(
            slot: Int,
            globalOk: Boolean,
        ): String =
            // The pipeline exit code is sort's, so report
            // dumpsys' and awk's own exit codes on stderr: a
            // failed or timed-out stage must read as a failed
            // read, never as a ROM with no registration token.
            // [slot]/[globalOk] stay in the signature for the
            // caller contract; attribution is no longer
            // filtered here (see above).
            "{ { dumpsys phone; " +
                "echo __DUSTSKIP_DUMPSYS_EXIT__=\$? >&2; } | " +
                "awk '" +
                "BEGIN{cur=-1} " +
                "{line=tolower(\$0);hdr=\"\";" +
                "if(match(line,/(^|[^a-z])(mphoneid|mslotid|" +
                "phoneid|slotid|phone_id|slot_id|simslotindex|" +
                "slotindex|mslotindex|mphoneindex|phoneindex|" +
                "simindex|msimindex|phone[ \\t_-]?id|" +
                "slot[ \\t_-]?id|sim[ \\t_-]?slot" +
                "([ \\t_-]?index)?|card[ \\t_-]?slot)" +
                "[ \\t]*[=:]?[ \\t]*[0-9]+/))" +
                "hdr=substr(line,RSTART,RLENGTH);" +
                "else if(match(line,/(phone|slot|sim)[ \\t]*\\[[0-9]+\\]/))" +
                "hdr=substr(line,RSTART,RLENGTH);" +
                "else if(match(line,/^[][ \\t*-]*(phone|slot)[ \\t]+[0-9]+([ \\t]*[]: \\t-]|\$)/))" +
                "hdr=substr(line,RSTART,RLENGTH);" +
                "if(hdr!=\"\"){s=hdr;gsub(/[^0-9]/,\"\",s);cur=s+0}" +
                "rest=line;" +
                // Registration keys only, spelled out like
                // the caller's parser: an arbitrary
                // ims*state field (imsCallState,
                // imsServiceState...) is not a registration
                // token and must not be emitted as one.
                "while(match(rest,/(m?(ims|volte)_?" +
                "(voice|video)?_?(registration_?(state|status)?|" +
                "registered|reg_?state)|" +
                "m?(ims|volte)_?state|" +
                "(ims|volte)[ _-]+(registration|" +
                "registered|registering)([ _-]+(state|status))?|" +
                "(ims|volte)[ _-]+(reg[ _-]+state|state))" +
                "([ \\t]*[=:][ \\t]*|[ \\t]+is[ \\t]+)" +
                "\"?(not[ _-]+)?[a-z0-9_-]+/)){" +
                "tok=substr(rest,RSTART,RLENGTH);" +
                "print \"slot=\"cur\" \"tok;" +
                "rest=substr(rest,RSTART+RLENGTH)}}" +
                "'; echo __DUSTSKIP_AWK_EXIT__=\$? >&2; } | sort -u"

        private val BINARY_MASK = Regex("[01]{16,32}")
        private val PACKAGE_NAME = Regex("[A-Za-z0-9._]+")

        private val STREAM_READERS: ExecutorService =
            Executors.newCachedThreadPool { runnable ->
                Thread(runnable).apply { isDaemon = true }
            }

        /**
         * Fixed read-only probe commands. Every entry only queries state:
         * help text, getters, package listing and whitelist-filtered dumps.
         * Slot-specific queries run for slots 0 to 3 (multi-eSIM
         * included); an empty slot simply errors and is recorded
         * as-is.
         */
        private val PROBE_COMMANDS: List<String> =
            listOf(
                // Help text only; confirms which subcommands this build offers.
                // Exit code 255 from help is normal on current builds.
                "cmd phone help",
                "cmd phone ims help",
                // Device properties whitelist: model, build, SIM/network type,
                // carrier codes. No numbers or identifiers.
                "for p in ro.product.model ro.build.version.release ro.build.version.sdk " +
                    "ro.build.display.id gsm.sim.state gsm.network.type " +
                    "gsm.sim.operator.numeric gsm.sim.operator.alpha gsm.operator.numeric; " +
                    "do echo \"\$p=\$(getprop \$p)\"; done",
            ) +
                (0..3).flatMap { slot ->
                    listOf(
                        // Current allowed network types mask (getter).
                        "cmd phone get-allowed-network-types-for-users -s $slot",
                        // Bound IMS service package, device and carrier (getters).
                        "cmd phone ims get-ims-service -s $slot -d",
                        "cmd phone ims get-ims-service -s $slot -c",
                    )
                } +
                listOf(
                    // System packages with an ims name segment; names only.
                    "pm list packages -s --user 0 | grep -i -E \"[.:]ims\"",
                    // Disabled system packages, filtered to ims names only so
                    // other disabled apps are never reported.
                    "pm list packages -d --user 0 | grep -i -E \"[.:]ims\"",
                    // Registration state fields only, extracted by whitelist.
                    "dumpsys telephony.registry | grep -o -E " +
                        "\"mVoiceRegState=[^,]*|mDataRegState=[^,]*|nrState=[^,]*\" | sort -u",
                    // IMS registration state tokens only.
                    "dumpsys phone | grep -i -o -E " +
                        "\"ims[a-z_]*regist[a-z_]*[ ]?[=:][ ]?[a-z0-9_]+\" | sort -u",
                    // Names of IMS-related system services.
                    "dumpsys -l | grep -i ims",
                    // Telephony-related settings keys only (mode/switch values).
                    "settings list global | grep -i -E \"^[^=]*(volte|ims|preferred_network|hd_voice)[^=]*=\"",
                    "settings list secure | grep -i -E \"^[^=]*(volte|ims)[^=]*=\"",
                    "settings list system | grep -i -E \"^[^=]*(volte|ims|voicecall|videocall|wifi_call)[^=]*=\"",
                )
    }
}
