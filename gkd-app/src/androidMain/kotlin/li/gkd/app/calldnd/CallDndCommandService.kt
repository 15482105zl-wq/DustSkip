package li.gkd.app.calldnd

import androidx.annotation.Keep
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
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
        if (slot !in 0..3) return null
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
            // Carrier quiet: only the known carrier packages, only
            // user 0, and chain3 can be turned on but never off here.
            "quiet-chain3-on" ->
                listOf("cmd", "connectivity", "set-chain3-enabled", "true")
            "quiet-chain3-get" ->
                listOf("cmd", "connectivity", "get-chain3-enabled")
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

    /** Carrier-quiet package argument: only the known packages. */
    private fun quietPackage(argument: String?): String? =
        argument?.takeIf { it in QUIET_TARGET_PACKAGES }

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
            val exitCode =
                if (process.waitFor(COMMAND_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    process.exitValue()
                } else {
                    process.destroyForcibly()
                    EXIT_PROCESS_KILLED
                }
            item
                .put("exitCode", exitCode)
                .put("stdout", stdout.get())
                .put("stderr", stderr.get())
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

    companion object {
        private const val COMMAND_TIMEOUT_MS = 10_000L
        private const val EXIT_PROCESS_KILLED = -3
        private const val EXIT_FAILURE = -1

        private val QUIET_TARGET_PACKAGES = setOf(
            "com.vivo.devicereg",
            "com.mobiletools.systemhelper",
            "com.oppo.ctautoregist",
            "com.coloros.regservice",
            "com.meizu.regservice",
            "com.xiaomi.security.onetrack",
            "com.miui.analytics",
        )

        private val BINARY_MASK = Regex("[01]{16,32}")
        private val PACKAGE_NAME = Regex("[A-Za-z0-9._]+")

        private val STREAM_READERS: ExecutorService =
            Executors.newCachedThreadPool { runnable ->
                Thread(runnable).apply { isDaemon = true }
            }

        /**
         * Fixed read-only probe commands. Every entry only queries state:
         * help text, getters, package listing and whitelist-filtered dumps.
         * Slot-specific queries run for slot 0 and 1; an empty slot simply
         * errors and is recorded as-is.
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
                (0..1).flatMap { slot ->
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
