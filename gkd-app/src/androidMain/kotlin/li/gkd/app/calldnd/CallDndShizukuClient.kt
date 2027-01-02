package li.gkd.app.calldnd

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import li.gkd.aidl.ICallDndCommandService
import li.gkd.app.META
import li.gkd.app.app
import li.gkd.app.ui.settings.CallDndShizukuStatus
import li.gkd.app.ui.settings.callDndCommandSucceeded
import li.gkd.app.ui.settings.callDndLogCommandLine
import org.json.JSONArray
import rikka.shizuku.Shizuku

/** One executed command and its result, as recorded in the feature log. */
data class CallDndCommandResult(
    val command: String,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
) {
    /** Exit 0 alone is not proof: an exception printed with exit
     *  0 still counts as failure. */
    val success: Boolean
        get() = callDndCommandSucceeded(exitCode, stdout, stderr)
}

/**
 * Main-process side of the call do-not-disturb Shizuku integration:
 * status detection, authorization and user-service binding. Phone state
 * changes only through the whitelisted operations of the command
 * service; the controller owns when they run.
 */
object CallDndShizukuClient {
    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    // Distinct from the privilege-service start flow (42) so the two
    // authorization listeners never cross-trigger.
    private const val PERMISSION_REQUEST_CODE = 43

    private const val USER_SERVICE_MIN_VERSION = 10
    private const val BIND_TIMEOUT_MILLIS = 10_000L
    private const val PROBE_TIMEOUT_MILLIS = 120_000L
    private const val USER_SERVICE_TAG = "call-dnd"
    private const val USER_SERVICE_PROCESS_SUFFIX = "call-dnd"
    // Bumped when the command whitelist grows so a stale user-service
    // process from an older build is not reused. 9: the
    // quiet-unstop-alt / quiet-pm-enable restore fallbacks joined.
    // 10: quiet-pm-disable (restore original disabled state).
    // 11: slot-tagged ims-registration read-back, no global
    // fallback on multi-SIM devices.
    // 12: ims-registration reports dumpsys' own exit code.
    private const val USER_SERVICE_VERSION = 13
    private const val EXECUTE_TIMEOUT_MILLIS = 20_000L

    fun status(): CallDndShizukuStatus = runCatching { detectStatus() }
        .getOrDefault(CallDndShizukuStatus.NotRunning)

    private fun detectStatus(): CallDndShizukuStatus {
        if (!isShizukuInstalled()) return CallDndShizukuStatus.NotInstalled
        if (!Shizuku.pingBinder()) return CallDndShizukuStatus.NotRunning
        if (Shizuku.isPreV11() || Shizuku.getVersion() < USER_SERVICE_MIN_VERSION) {
            return CallDndShizukuStatus.TooOld
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            return CallDndShizukuStatus.NotAuthorized
        }
        return CallDndShizukuStatus.Ready
    }

    private fun isShizukuInstalled(): Boolean =
        runCatching {
            app.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        }.getOrDefault(false)

    fun openShizuku(): Boolean {
        val intent =
            app.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
                ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { app.startActivity(intent) }.isSuccess
    }

    suspend fun requestAuthorization(): CallDndShizukuStatus {
        val current = status()
        if (current != CallDndShizukuStatus.NotAuthorized) return current
        if (runCatching { Shizuku.shouldShowRequestPermissionRationale() }
                .getOrDefault(false)
        ) {
            return current
        }
        return suspendCancellableCoroutine { continuation ->
            val completed = atomic(false)
            lateinit var listener: Shizuku.OnRequestPermissionResultListener
            fun finish(result: CallDndShizukuStatus) {
                if (!completed.compareAndSet(expect = false, update = true)) return
                runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
                if (continuation.isActive) continuation.resume(result)
            }
            listener =
                Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
                    if (requestCode == PERMISSION_REQUEST_CODE) finish(status())
                }
            continuation.invokeOnCancellation {
                if (completed.compareAndSet(expect = false, update = true)) {
                    runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
                }
            }
            runCatching { Shizuku.addRequestPermissionResultListener(listener) }
            try {
                if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    finish(status())
                } else {
                    Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
                }
            } catch (throwable: Throwable) {
                finish(status())
            }
        }
    }

    /**
     * Binds the command service once and runs [block] against it.
     * Every executed command is appended to [log] with exit code and
     * output, redacted, so the feature log shows exactly what ran.
     */
    /**
     * One binding at a time across features: call DND and carrier
     * quiet share this service and tag, and unbinding with destroy
     * would kill the other feature's in-flight commands.
     */
    private val commandServiceMutex = Mutex()

    suspend fun <T> withCommandService(
        log: (String) -> Unit,
        block: (CommandSession) -> T,
    ): T = commandServiceMutex.withLock {
        withContext(Dispatchers.IO) {
        val binding = CompletableDeferred<ICallDndCommandService>()
        val connection = serviceConnection(binding)
        val args = userServiceArgs()
        try {
            Shizuku.bindUserService(args, connection)
            val service =
                withTimeoutOrNull(BIND_TIMEOUT_MILLIS.milliseconds) { binding.await() }
                    ?: throw IllegalStateException("Timed out binding Shizuku user service")
            block(CommandSession(service, log))
        } finally {
            runCatching { Shizuku.unbindUserService(args, connection, false) }
            runCatching { Shizuku.unbindUserService(args, connection, true) }
        }
        }
    }

    class CommandSession(
        private val service: ICallDndCommandService,
        private val log: (String) -> Unit,
    ) {
        fun execute(
            operation: String,
            slot: Int = 0,
            argument: String? = null,
        ): CallDndCommandResult {
            val json =
                try {
                    // A hung user service must not hold the feature
                    // mutex forever: time out and report failure,
                    // so restore stays retryable instead of frozen.
                    val future = EXECUTE_THREADS.submit<String> {
                        service.execute(operation, slot, argument)
                    }
                    try {
                        future.get(
                            EXECUTE_TIMEOUT_MILLIS,
                            TimeUnit.MILLISECONDS,
                        )
                    } catch (timeout: Throwable) {
                        future.cancel(true)
                        throw timeout
                    }
                } catch (throwable: Throwable) {
                    val isTimeout = throwable is
                        java.util.concurrent.TimeoutException
                    val failed =
                        CallDndCommandResult(
                            command = "$operation slot=$slot" +
                                (argument?.let { " argument=$it" } ?: ""),
                            exitCode = if (isTimeout) -2 else -1,
                            stdout = "",
                            stderr = if (isTimeout) {
                                "execute timeout after " +
                                    EXECUTE_TIMEOUT_MILLIS +
                                    "ms operation=$operation " +
                                    "slot=$slot argument=$argument"
                            } else {
                                throwable.message
                                    ?: throwable.javaClass.simpleName
                            },
                        )
                    log(format(failed))
                    return failed
                }
            val item = org.json.JSONObject(json)
            val result =
                CallDndCommandResult(
                    command = item.optString("command"),
                    exitCode = item.optInt("exitCode", -1),
                    stdout = item.optString("stdout"),
                    stderr = item.optString("stderr"),
                )
            log(format(result))
            return result
        }

        private fun format(result: CallDndCommandResult): String = buildString {
            appendLine("$ ${callDndLogCommandLine(result.command)}")
            appendLine("exitCode: ${result.exitCode}")
            result.stdout.trimEnd().takeIf { it.isNotEmpty() }?.let { appendLine(it) }
            result.stderr.trimEnd().takeIf { it.isNotEmpty() }?.let {
                appendLine("stderr: $it")
            }
        }.trimEnd().redactPhoneNumbers()
    }

    /**
     * Slots with an active subscription, plus subscription ids when the
     * system exposes them without a phone permission.
     *
     * The subscription list alone must not decide: without phone
     * permission it can expose only one of two SIMs, and returning
     * it as-is made "both SIMs" silently lock only that one card.
     * Ready SIM slots from TelephonyManager are merged in (with no
     * subscription id), and the scan covers every supported slot,
     * not just the currently active modem count, so a second card
     * in a slot beyond the active modems is still seen.
     */
    fun activeSlots(): List<Pair<Int, Int?>> {
        val bySlot = sortedMapOf<Int, Int?>()
        val subscriptions =
            runCatching {
                    app.getSystemService(SubscriptionManager::class.java)
                        .activeSubscriptionInfoList
                }
                .getOrNull()
        subscriptions.orEmpty()
            .filter { it.simSlotIndex in 0..15 }
            .forEach { bySlot[it.simSlotIndex] = it.subscriptionId }
        val telephony = app.getSystemService(TelephonyManager::class.java)
        if (telephony != null) {
            val slotCount = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    maxOf(
                        telephony.supportedModemCount,
                        telephony.activeModemCount,
                    )
                } else {
                    @Suppress("DEPRECATION") telephony.phoneCount
                }
            }.getOrNull()?.coerceIn(1, 16) ?: 2
            for (slot in 0 until slotCount) {
                if (slot in bySlot) continue
                val ready = runCatching {
                    telephony.getSimState(slot)
                }.getOrNull() == TelephonyManager.SIM_STATE_READY
                if (ready) bySlot[slot] = null
            }
        }
        return bySlot.entries.map { it.key to it.value }
    }

    /** Runs the read-only probe and returns the copyable report text. */
    suspend fun runProbe(): String = withContext(Dispatchers.IO) {
        val header = buildReportHeader()
        val serviceJson = bindAndRunProbe()
        buildString {
            append(header)
            appendLine()
            appendLine("== probe commands (read-only) ==")
            append(formatCommandResults(serviceJson))
            appendLine()
            appendLine(
                "Read-only probe: no phone state was changed. " +
                    "Output is whitelist-filtered and redacted, no phone numbers included.",
            )
        }.redactPhoneNumbers()
    }

    private fun serviceConnection(
        binding: CompletableDeferred<ICallDndCommandService>,
    ): ServiceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val service = ICallDndCommandService.Stub.asInterface(binder)
                if (service == null) {
                    binding.completeExceptionally(
                        IllegalStateException("Shizuku user service returned an invalid Binder"),
                    )
                } else {
                    binding.complete(service)
                }
            }

            override fun onServiceDisconnected(name: ComponentName) {
                binding.completeExceptionally(
                    IllegalStateException("Shizuku user service disconnected while binding"),
                )
            }
        }

    private suspend fun bindAndRunProbe(): String {
        val binding = CompletableDeferred<ICallDndCommandService>()
        val connection = serviceConnection(binding)
        val args = userServiceArgs()
        try {
            Shizuku.bindUserService(args, connection)
            val service =
                withTimeoutOrNull(BIND_TIMEOUT_MILLIS.milliseconds) { binding.await() }
                    ?: throw IllegalStateException("Timed out binding Shizuku user service")
            return withTimeoutOrNull(PROBE_TIMEOUT_MILLIS.milliseconds) {
                service.runProbe()
            } ?: throw IllegalStateException("Probe timed out")
        } finally {
            runCatching { Shizuku.unbindUserService(args, connection, false) }
            runCatching { Shizuku.unbindUserService(args, connection, true) }
        }
    }

    private fun userServiceArgs(): Shizuku.UserServiceArgs =
        Shizuku.UserServiceArgs(
                ComponentName(app.packageName, CallDndCommandService::class.java.name),
            )
            .daemon(false)
            .tag(USER_SERVICE_TAG)
            .processNameSuffix(USER_SERVICE_PROCESS_SUFFIX)
            .version(USER_SERVICE_VERSION)
            .debuggable(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)

    private fun buildReportHeader(): String = buildString {
        appendLine("DustSkip call do-not-disturb probe report")
        appendLine(
            "time: " +
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()),
        )
        appendLine("app: ${META.appName} ${META.versionName} (${META.versionCode})")
        appendLine(
            "android: ${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT}), " +
                "model: ${Build.MANUFACTURER} ${Build.MODEL}",
        )
        appendLine()
        appendLine("== shizuku ==")
        appendLine("package installed: ${isShizukuInstalled()}")
        appendLine("package version: ${shizukuPackageVersion() ?: "unknown"}")
        appendLine("status: ${status()}")
        appendLine("pingBinder: ${runCatching { Shizuku.pingBinder() }.getOrNull()}")
        appendLine("isPreV11: ${runCatching { Shizuku.isPreV11() }.getOrNull()}")
        appendLine("getVersion: ${runCatching { Shizuku.getVersion() }.getOrNull()}")
        appendLine("getUid: ${runCatching { Shizuku.getUid() }.getOrNull()}")
        appendLine(
            "checkSelfPermission granted: " +
                runCatching {
                        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                    }
                    .getOrNull(),
        )
        appendLine(
            "shouldShowRequestPermissionRationale: " +
                runCatching { Shizuku.shouldShowRequestPermissionRationale() }.getOrNull(),
        )
        appendLine()
        appendLine("== sim slots (main process, no phone permission requested) ==")
        append(simSlotReport())
    }

    private fun shizukuPackageVersion(): String? =
        runCatching {
                app.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0).versionName
            }
            .getOrNull()

    private fun simSlotReport(): String = buildString {
        val telephony = app.getSystemService(TelephonyManager::class.java)
        val modemCount =
            runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        telephony.activeModemCount
                    } else {
                        @Suppress("DEPRECATION") telephony.phoneCount
                    }
                }
                .getOrNull()
        appendLine("activeModemCount: $modemCount")
        for (slot in 0 until (modemCount ?: 2).coerceIn(1, 16)) {
            val state = runCatching { telephony.getSimState(slot) }.getOrNull()
            appendLine("slot $slot simState: ${state?.let { simStateName(it) } ?: "unknown"}")
        }
        val subscriptions =
            runCatching {
                app.getSystemService(SubscriptionManager::class.java)
                    .activeSubscriptionInfoList
            }
        subscriptions
            .onSuccess { list ->
                if (list.isNullOrEmpty()) {
                    appendLine("active subscriptions: none visible")
                } else {
                    // Slot and internal id only; never number or ICCID.
                    list.forEach { info ->
                        appendLine(
                            "active subscription: slot=${info.simSlotIndex} " +
                                "subscriptionId=${info.subscriptionId}",
                        )
                    }
                }
            }
            .onFailure { error ->
                appendLine(
                    "active subscriptions: unreadable (${error.javaClass.simpleName})",
                )
            }
    }

    private fun simStateName(state: Int): String = when (state) {
        TelephonyManager.SIM_STATE_UNKNOWN -> "UNKNOWN"
        TelephonyManager.SIM_STATE_ABSENT -> "ABSENT"
        TelephonyManager.SIM_STATE_PIN_REQUIRED -> "PIN_REQUIRED"
        TelephonyManager.SIM_STATE_PUK_REQUIRED -> "PUK_REQUIRED"
        TelephonyManager.SIM_STATE_NETWORK_LOCKED -> "NETWORK_LOCKED"
        TelephonyManager.SIM_STATE_READY -> "READY"
        TelephonyManager.SIM_STATE_NOT_READY -> "NOT_READY"
        TelephonyManager.SIM_STATE_PERM_DISABLED -> "PERM_DISABLED"
        TelephonyManager.SIM_STATE_CARD_IO_ERROR -> "CARD_IO_ERROR"
        TelephonyManager.SIM_STATE_CARD_RESTRICTED -> "CARD_RESTRICTED"
        else -> "STATE_$state"
    }

    private fun formatCommandResults(json: String): String = buildString {
        val array = JSONArray(json)
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            appendLine("$ ${callDndLogCommandLine(item.optString("command"))}")
            appendLine("exitCode: ${item.optInt("exitCode", -1)}")
            val stdout = item.optString("stdout").trimEnd()
            if (stdout.isNotEmpty()) appendLine(stdout)
            val stderr = item.optString("stderr").trimEnd()
            if (stderr.isNotEmpty()) appendLine("stderr: $stderr")
            appendLine()
        }
    }

    /** Same redaction the command log uses, for sampled summaries. */
    fun redactLogText(text: String): String = text.redactPhoneNumbers()

    private fun String.redactPhoneNumbers(): String =
        PHONE_NUMBER.replace(this, "[redacted]")

    private val EXECUTE_THREADS =
        Executors.newCachedThreadPool { runnable ->
            Thread(runnable).apply { isDaemon = true }
        }

    private val PHONE_NUMBER = Regex("""(?<!\d)(\+?86[- ]?)?1[3-9]\d{9}(?!\d)""")
}
