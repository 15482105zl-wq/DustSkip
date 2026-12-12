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
        val result = runArgv(command)
        if (operation == "service-state") {
            // Keep the feature log readable; the script itself is fixed
            // above and never caller-supplied.
            result.put(
                "command",
                "service-state slot=$slot (fixed dumpsys + awk whitelist)",
            )
        }
        return result.toString()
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
            "get-ims-service-device" ->
                listOf("cmd", "phone", "ims", "get-ims-service", "-s", slotText, "-d")
            "get-ims-service-carrier" ->
                listOf("cmd", "phone", "ims", "get-ims-service", "-s", slotText, "-c")
            // Restore-only: re-enable a package recorded in an old snapshot.
            "pm-enable" ->
                argument
                    ?.takeIf { PACKAGE_NAME.matches(it) }
                    ?.let { pkg -> listOf("pm", "enable", "--user", "0", pkg) }
            // Slot-scoped service-state sample: fixed dumpsys + awk
            // whitelist extraction, see serviceStateScript. Read-only.
            "service-state" ->
                if (argument.isNullOrEmpty()) {
                    listOf("sh", "-c", serviceStateScript(slotText))
                } else {
                    null
                }
            // Whitelist-filtered registration tokens, for post-enable checks.
            "ims-registration" ->
                listOf(
                    "sh",
                    "-c",
                    "dumpsys phone | grep -i -o -E " +
                        "\"ims[a-z_]*regist[a-z_]*[ ]?[=:][ ]?[a-z0-9_]+\" | sort -u",
                )
            else -> null
        }
    }

    /**
     * Fixed read-only sampling script for one validated slot.
     *
     * Only whitelisted fields leave the awk filters: voice/data service
     * state and activation state plus registration tuples from the
     * slot's telephony.registry section, and IMS registration booleans
     * from the slot's ServiceStateTracker section of dumpsys phone.
     * Whole dump sections are never printed, so incoming numbers, cell
     * identity, IMSI and ICCID cannot ride along. A missing section is
     * reported as missing; the caller records absent fields as 未取到.
     */
    private fun serviceStateScript(slotText: String): String =
        "dumpsys telephony.registry | awk -v SLOT=$slotText '" +
            "BEGIN { inSection=0; seen=0; serviceSeen=0; voiceActSeen=0; dataActSeen=0 } " +
            "{ " +
            "if (\$0 ~ /^[ \\t]*Phone Id=[0-9]+[ \\t]*\$/) { " +
            "id=\$0; sub(/.*Phone Id=/,\"\",id); sub(/[^0-9].*/,\"\",id); " +
            "inSection=(id==SLOT); if (inSection) seen=1; next } " +
            "if (!inSection) next; " +
            "if (!serviceSeen && \$0 ~ /mServiceState=/) { " +
            "serviceSeen=1; rest=\$0; sub(/.*mServiceState=/,\"\",rest); " +
            "sub(/^[ \\t]+/,\"\",rest); split(rest,a,/[ \\t]+/); " +
            "if (a[1] ~ /^-?[0-9]+\$/) print \"voiceServiceState=\" a[1]; " +
            "if (a[2] ~ /^-?[0-9]+\$/) print \"dataServiceState=\" a[2]; " +
            "tmp=rest; " +
            "while (match(tmp,/(mDomain|domain)=[A-Z_]+ " +
            "(mTransportType|transportType)=[A-Z_]+ " +
            "(mRegistrationState|registrationState)=[A-Z_]+" +
            "( (mNetworkRegistrationState|networkRegistrationState)=[A-Z_]+)?/)) { " +
            "print \"registration=\" substr(tmp,RSTART,RLENGTH); " +
            "tmp=substr(tmp,RSTART+RLENGTH) } } " +
            "if (!voiceActSeen && \$0 ~ /mVoiceActivationState=/) { " +
            "voiceActSeen=1; v=\$0; sub(/.*mVoiceActivationState=/,\"\",v); " +
            "sub(/[^A-Za-z0-9_-].*/,\"\",v); " +
            "if (v != \"\") print \"voiceActivationState=\" v } " +
            "if (!dataActSeen && \$0 ~ /mDataActivationState=/) { " +
            "dataActSeen=1; v=\$0; sub(/.*mDataActivationState=/,\"\",v); " +
            "sub(/[^A-Za-z0-9_-].*/,\"\",v); " +
            "if (v != \"\") print \"dataActivationState=\" v } " +
            "} " +
            "END { if (!seen) print \"registrySection=missing\" }" +
            "'; " +
            "dumpsys phone | awk -v SLOT=$slotText '" +
            "BEGIN { current=-1; inSst=0; seen=0; regSeen=0; onOffSeen=0 } " +
            "{ " +
            "if (\$0 ~ /Phone: subId=/) { current=-1; inSst=0; next } " +
            "if (\$0 ~ /mPhoneId=[0-9]+/) { " +
            "id=\$0; sub(/.*mPhoneId=/,\"\",id); sub(/[^0-9].*/,\"\",id); " +
            "current=id; inSst=0; if (current==SLOT) seen=1; next } " +
            "if (current != SLOT) next; " +
            "if (\$0 ~ /^[ \\t]*ServiceStateTracker:/) { inSst=1; next } " +
            "if (!inSst) next; " +
            "if (!regSeen && \$0 ~ /mImsRegistered=(true|false)/) { " +
            "regSeen=1; v=\$0; sub(/.*mImsRegistered=/,\"\",v); " +
            "sub(/[^a-z].*/,\"\",v); print \"imsRegistered=\" v } " +
            "if (!onOffSeen && \$0 ~ /mImsRegistrationOnOff=(true|false)/) { " +
            "onOffSeen=1; v=\$0; sub(/.*mImsRegistrationOnOff=/,\"\",v); " +
            "sub(/[^a-z].*/,\"\",v); print \"imsRegistrationOnOff=\" v } " +
            "} " +
            "END { if (!seen) print \"imsSection=missing\" }" +
            "'"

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
