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
 * Probe phase: the command list below is fixed and read-only. Nothing here
 * changes phone state, and callers cannot inject commands. Dumps are always
 * filtered to a whitelist of fields so the report never carries phone
 * numbers or other identifiers.
 */
class CallDndCommandService @Keep constructor() : ICallDndCommandService.Stub() {
    override fun runProbe(): String {
        val results = JSONArray()
        for (command in PROBE_COMMANDS) {
            results.put(runOne(command))
        }
        return results.toString()
    }

    override fun destroy() {
        exitProcess(0)
    }

    private fun runOne(command: String): JSONObject {
        val item = JSONObject().put("command", command)
        return try {
            val process = ProcessBuilder("sh", "-c", command).start()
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
        } catch (error: Exception) {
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
