package li.gkd.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import li.gkd.app.resources.*
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.home.glassBackdrop
import li.gkd.app.ui.platform.SystemActionFeedback
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemPadding
import li.gkd.app.ui.style.titleItemPadding
import li.gkd.app.util.ToastUtils
import li.gkd.app.util.copyText
import org.jetbrains.compose.resources.stringResource

private const val SHIZUKU_DOWNLOAD_URL = "https://github.com/RikkaApps/Shizuku/releases"
private val CallDndGreen = Color(0xFF22C55E)

/**
 * 来电免打扰功能页：状态大块与绿色圆形开关、紧急还原、
 * 使用前请注意、Shizuku 状态行、拦截哪张卡、自动关闭与日志。
 * 开关状态只认状态机，命令没成功前不显示已开启。
 */
@Composable
fun CallDndPage() {
    val mainVm = MainViewModel.requireCurrent()
    val vm = viewModel { CallDndViewModel() }
    val status by vm.shizukuStatus.collectAsStateWithLifecycle()
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val notReadyDialog by vm.notReadyDialog.collectAsStateWithLifecycle()
    val showFirstConfirm by vm.showFirstConfirm.collectAsStateWithLifecycle()
    val showExactAlarmGuide by vm.showExactAlarmGuide.collectAsStateWithLifecycle()
    var logExpanded by remember { mutableStateOf(false) }

    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        vm.refreshStatus()
        while (true) {
            delay(15_000)
            nowMillis = System.currentTimeMillis()
            vm.refreshStatus()
        }
    }

    fun showMessage(message: CallDndMessage) {
        val text =
            when (message) {
                CallDndMessage.RestoreSuccess -> Res.string.call_dnd_restore_success
                CallDndMessage.RestoreFailed -> Res.string.call_dnd_restore_failed
                CallDndMessage.NoSim -> Res.string.call_dnd_error_no_sim
                CallDndMessage.CommandFailed -> Res.string.call_dnd_error_command
                CallDndMessage.PendingRestore -> Res.string.call_dnd_error_pending
            }
        ToastUtils.show(text.getSync())
    }

    fun openShizukuOrToast() {
        if (!callDndOpenShizuku()) {
            ToastUtils.show(Res.string.call_dnd_shizuku_open_failed.getSync())
        }
    }

    fun requestAuthorization() {
        vm.requestAuthorization {
            ToastUtils.show(Res.string.call_dnd_shizuku_denied.getSync())
        }
    }

    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    GkScaffold(
        modifier = Modifier.gkTopAppBarScroll(scrollBehavior),
        topBar = {
            GkTopAppBar(
                scrollBehavior = scrollBehavior,
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                navigationIcon = {
                    GkIconButton(
                        imageVector = GkIcons.ArrowBack,
                        onClick = mainVm.navigator::pop,
                    )
                },
                title = { Text(text = stringResource(Res.string.call_dnd_title)) },
            )
        },
    ) { contentPadding ->
        Column(
            modifier =
                Modifier.fillMaxSize()
                    .then(Modifier.glassBackdrop())
                    .padding(contentPadding)
                    .verticalScroll(rememberScrollState()),
        ) {
            // 顶部状态大块
            val isOn = snapshot.state == CallDndFeatureState.On
            val isPending = snapshot.state == CallDndFeatureState.PendingRestore
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text =
                        stringResource(
                            when {
                                isOn -> Res.string.call_dnd_status_on
                                isPending -> Res.string.call_dnd_status_pending
                                else -> Res.string.call_dnd_status_off
                            },
                        ),
                    style = MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = itemHorizontalPadding),
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (isOn) {
                    Text(
                        text = stringResource(Res.string.call_dnd_status_on_caller_line),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = itemHorizontalPadding),
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }
                Text(
                    text =
                        stringResource(
                            when {
                                isOn -> Res.string.call_dnd_status_on_subtitle
                                isPending -> Res.string.call_dnd_status_pending_subtitle
                                else -> Res.string.call_dnd_status_off_subtitle
                            },
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = itemHorizontalPadding),
                )
                Spacer(modifier = Modifier.height(24.dp))
                val buttonEnabled =
                    !busy && snapshot.state != CallDndFeatureState.Unsupported
                if (isPending) {
                    // 待还原：不显示大圆形开关，只给一个实心大按钮紧急还原。
                    Button(
                        onClick = { vm.restore(::showMessage) },
                        enabled = buttonEnabled,
                        modifier =
                            Modifier.fillMaxWidth()
                                .padding(horizontal = itemHorizontalPadding)
                                .height(56.dp),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    if (busy) Res.string.call_dnd_restoring
                                    else Res.string.call_dnd_emergency_restore,
                                ),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                } else {
                    // 关闭/开启：一次只给一个主操作，大圆形按钮。
                    val buttonDescription =
                        stringResource(
                            if (isOn) Res.string.call_dnd_turn_off_desc
                            else Res.string.call_dnd_turn_on_desc,
                        )
                    Box(
                        modifier =
                            Modifier.size(128.dp)
                                .alpha(if (buttonEnabled) 1f else 0.5f)
                                .clip(CircleShape)
                                .background(
                                    if (isOn) CallDndGreen
                                    else CallDndGreen.copy(alpha = 0.15f),
                                )
                                .border(
                                    width = 2.dp,
                                    color = CallDndGreen,
                                    shape = CircleShape,
                                )
                                .clickable(enabled = buttonEnabled) {
                                    vm.onToggleClick(::showMessage)
                                }
                                .semantics { contentDescription = buttonDescription },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                color = if (isOn) Color.White else CallDndGreen,
                                modifier = Modifier.size(40.dp),
                            )
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 14.dp),
                            ) {
                                GkIcon(
                                    imageVector =
                                        if (isOn) GkIcons.ToggleOn else GkIcons.ToggleOff,
                                    tint = if (isOn) Color.White else CallDndGreen,
                                    contentDescription = null,
                                    modifier = Modifier.size(36.dp),
                                )
                                Text(
                                    text = buttonDescription,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isOn) Color.White else CallDndGreen,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                    if (busy) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(Res.string.call_dnd_working),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                    if (isOn) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = autoOffLine(snapshot, nowMillis),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = itemHorizontalPadding),
                        )
                    }
                }
            }

            // 这个功能能做什么：放在开关之后、使用前请注意之前。
            SectionTitle(stringResource(Res.string.call_dnd_benefits_title))
            Column(
                modifier = Modifier.fillMaxWidth().itemPadding(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(
                    Res.string.call_dnd_benefits_1,
                    Res.string.call_dnd_benefits_2,
                    Res.string.call_dnd_benefits_3,
                ).forEach { line ->
                    Text(
                        text = "· " + stringResource(line),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 使用前请注意：紧跟开关，放在选卡之前。
            SectionTitle(stringResource(Res.string.call_dnd_risk_title))
            Text(
                text = stringResource(Res.string.call_dnd_risk_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.itemPadding(),
            )

            // Shizuku 状态行
            SectionTitle(stringResource(Res.string.call_dnd_shizuku_status_title))
            Row(
                modifier = Modifier.fillMaxWidth().itemPadding(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = shizukuStatusText(status),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                )
                when (status) {
                    CallDndShizukuStatus.NotInstalled,
                    CallDndShizukuStatus.TooOld ->
                        Button(
                            onClick = { SystemActionFeedback.openExternal(SHIZUKU_DOWNLOAD_URL) },
                        ) {
                            Text(stringResource(Res.string.call_dnd_download_shizuku))
                        }
                    CallDndShizukuStatus.NotRunning ->
                        Button(onClick = ::openShizukuOrToast) {
                            Text(stringResource(Res.string.call_dnd_open_shizuku))
                        }
                    CallDndShizukuStatus.NotAuthorized ->
                        Button(onClick = ::requestAuthorization) {
                            Text(stringResource(Res.string.call_dnd_authorize))
                        }
                    CallDndShizukuStatus.Ready ->
                        Text(
                            text = stringResource(Res.string.call_dnd_ready),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    CallDndShizukuStatus.Unsupported -> Unit
                }
            }
            if (status == CallDndShizukuStatus.NotInstalled) {
                Text(
                    text = stringResource(Res.string.call_dnd_shizuku_download_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.itemPadding(),
                )
            }

            // 拦截哪张卡：只有一张卡（或取不到卡槽信息）时不显示；
            // 开启/待还原期间锁定，显示开启时记录的卡槽。
            val simSlotsShown =
                (snapshot.availableSlots + snapshot.activeSlots).distinct()
            if (simSlotsShown.size > 1) {
                val simLocked = isOn || isPending
                val displayedSelection =
                    if (simLocked) {
                        when (snapshot.activeSlots) {
                            listOf(0) -> CallDndSimSelection.Sim1
                            listOf(1) -> CallDndSimSelection.Sim2
                            listOf(0, 1) -> CallDndSimSelection.Both
                            else -> snapshot.simSelection
                        }
                    } else {
                        snapshot.simSelection
                    }
                Row(
                    modifier = Modifier.fillMaxWidth().titleItemPadding(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(Res.string.call_dnd_sim_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (simLocked) {
                        Text(
                            text = stringResource(Res.string.call_dnd_sim_locked),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                for (option in CallDndSimSelection.entries) {
                    OptionRow(
                        title =
                            stringResource(
                                when (option) {
                                    CallDndSimSelection.Sim1 -> Res.string.call_dnd_sim_1
                                    CallDndSimSelection.Sim2 -> Res.string.call_dnd_sim_2
                                    CallDndSimSelection.Both -> Res.string.call_dnd_sim_both
                                },
                            ),
                        selected = displayedSelection == option,
                        enabled = !busy && !simLocked,
                        onClick = { vm.setSimSelection(option) },
                    )
                }
            }

            // 自动关闭
            SectionTitle(stringResource(Res.string.call_dnd_auto_off_title))
            Text(
                text = stringResource(Res.string.call_dnd_auto_off_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.itemPadding(),
            )
            for (option in CallDndAutoOff.entries) {
                OptionRow(
                    title =
                        stringResource(
                            when (option) {
                                CallDndAutoOff.Never -> Res.string.call_dnd_auto_off_never
                                CallDndAutoOff.OneHour -> Res.string.call_dnd_auto_off_1h
                                CallDndAutoOff.FourHours -> Res.string.call_dnd_auto_off_4h
                                CallDndAutoOff.EightHours -> Res.string.call_dnd_auto_off_8h
                            },
                        ),
                    selected = snapshot.autoOff == option,
                    enabled = !busy,
                    onClick = { vm.setAutoOff(option) },
                )
            }
            if (
                snapshot.autoOff != CallDndAutoOff.Never && !snapshot.exactAlarmGranted
            ) {
                Text(
                    text = stringResource(Res.string.call_dnd_exact_alarm_fallback),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.itemPadding(),
                )
            }

            // 日志：默认折叠，展开后限高并在内部滚动。
            Row(
                modifier = Modifier.fillMaxWidth().titleItemPadding(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(Res.string.call_dnd_log_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { logExpanded = !logExpanded }) {
                    Text(
                        stringResource(
                            if (logExpanded) Res.string.action_collapse
                            else Res.string.action_expand,
                        ),
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    GkIcon(
                        imageVector =
                            if (logExpanded) GkIcons.ExpandLess else GkIcons.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (snapshot.log.isNotEmpty()) {
                    TextButton(onClick = { copyText(snapshot.log) }) {
                        GkIcon(
                            imageVector = GkIcons.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(stringResource(Res.string.call_dnd_copy_log))
                    }
                }
            }
            if (logExpanded) {
                if (snapshot.log.isEmpty()) {
                    Text(
                        text = stringResource(Res.string.call_dnd_log_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.itemPadding(),
                    )
                } else {
                    SelectionContainer {
                        Text(
                            text = snapshot.log,
                            style =
                                MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                            modifier =
                                Modifier.fillMaxWidth()
                                    .heightIn(max = 320.dp)
                                    .verticalScroll(rememberScrollState())
                                    .itemPadding(),
                        )
                    }
                }
            }

            if (!isPending) {
                Spacer(modifier = Modifier.height(20.dp))
                Text(
                    text = stringResource(Res.string.call_dnd_emergency_restore_link),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier =
                        Modifier.fillMaxWidth()
                            .alpha(if (busy) 0.5f else 1f)
                            .clickable(enabled = !busy) { vm.restore(::showMessage) }
                            .padding(horizontal = itemHorizontalPadding, vertical = 8.dp),
                )
            }

            GkPageBottomSpace()
        }
    }

    if (showFirstConfirm) {
        AlertDialog(
            onDismissRequest = vm::dismissFirstConfirm,
            title = { Text(stringResource(Res.string.call_dnd_confirm_title)) },
            text = {
                Text(stringResource(Res.string.call_dnd_confirm_body))
            },
            confirmButton = {
                TextButton(onClick = { vm.confirmFirstTurnOn(::showMessage) }) {
                    Text(stringResource(Res.string.call_dnd_confirm_on))
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissFirstConfirm) {
                    Text(stringResource(Res.string.call_dnd_confirm_not_now))
                }
            },
        )
    }

    if (showExactAlarmGuide) {
        AlertDialog(
            onDismissRequest = { vm.dismissExactAlarmGuide(openSettings = false) },
            title = { Text(stringResource(Res.string.call_dnd_exact_alarm_title)) },
            text = { Text(stringResource(Res.string.call_dnd_exact_alarm_body)) },
            confirmButton = {
                TextButton(onClick = { vm.dismissExactAlarmGuide(openSettings = true) }) {
                    Text(stringResource(Res.string.call_dnd_exact_alarm_settings))
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.dismissExactAlarmGuide(openSettings = false) }) {
                    Text(stringResource(Res.string.call_dnd_exact_alarm_not_now))
                }
            },
        )
    }

    notReadyDialog?.let { dialogStatus ->
        AlertDialog(
            onDismissRequest = vm::dismissNotReadyDialog,
            title = { Text(stringResource(Res.string.call_dnd_title)) },
            text = { Text(notReadyText(dialogStatus)) },
            confirmButton = {
                when (dialogStatus) {
                    CallDndShizukuStatus.NotInstalled,
                    CallDndShizukuStatus.TooOld ->
                        TextButton(
                            onClick = {
                                vm.dismissNotReadyDialog()
                                SystemActionFeedback.openExternal(SHIZUKU_DOWNLOAD_URL)
                            },
                        ) {
                            Text(stringResource(Res.string.call_dnd_download_shizuku))
                        }
                    CallDndShizukuStatus.NotRunning ->
                        TextButton(
                            onClick = {
                                vm.dismissNotReadyDialog()
                                openShizukuOrToast()
                            },
                        ) {
                            Text(stringResource(Res.string.call_dnd_open_shizuku))
                        }
                    CallDndShizukuStatus.NotAuthorized ->
                        TextButton(
                            onClick = {
                                vm.dismissNotReadyDialog()
                                requestAuthorization()
                            },
                        ) {
                            Text(stringResource(Res.string.call_dnd_authorize))
                        }
                    else -> Unit
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissNotReadyDialog) {
                    Text(stringResource(Res.string.call_dnd_got_it))
                }
            },
        )
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        modifier = Modifier.titleItemPadding(),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun OptionRow(
    title: String,
    subtitle: String? = null,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .alpha(if (enabled) 1f else 0.5f)
                .clickable(enabled = enabled, onClick = onClick)
                .itemPadding(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(modifier = Modifier.size(8.dp))
        Column {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun autoOffLine(snapshot: CallDndUiSnapshot, nowMillis: Long): String {
    val deadline = snapshot.autoOffAtMillis
        ?: return stringResource(Res.string.call_dnd_auto_off_never_on)
    val timeText = formatClock(deadline, nowMillis)
    val remainingMillis = deadline - nowMillis
    if (remainingMillis < 60_000) {
        return stringResource(Res.string.call_dnd_auto_off_at_lt_min, timeText)
    }
    val totalMinutes = (remainingMillis / 60_000).toInt()
    val remainingText =
        if (totalMinutes < 60) {
            stringResource(Res.string.call_dnd_remaining_minutes, totalMinutes.toString())
        } else {
            stringResource(
                Res.string.call_dnd_remaining_hours_minutes,
                (totalMinutes / 60).toString(),
                (totalMinutes % 60).toString(),
            )
        }
    return stringResource(Res.string.call_dnd_auto_off_at, timeText, remainingText)
}

private fun formatClock(millis: Long, nowMillis: Long): String {
    val dayFormat = SimpleDateFormat("yyyyMMdd", Locale.US)
    val sameDay = dayFormat.format(Date(nowMillis)) == dayFormat.format(Date(millis))
    val pattern = if (sameDay) "HH:mm" else "MM-dd HH:mm"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))
}

@Composable
private fun shizukuStatusText(status: CallDndShizukuStatus): String =
    stringResource(
        when (status) {
            CallDndShizukuStatus.NotInstalled -> Res.string.call_dnd_shizuku_not_installed
            CallDndShizukuStatus.NotRunning -> Res.string.call_dnd_shizuku_not_running
            CallDndShizukuStatus.NotAuthorized -> Res.string.call_dnd_shizuku_not_authorized
            CallDndShizukuStatus.TooOld -> Res.string.call_dnd_shizuku_too_old
            CallDndShizukuStatus.Ready -> Res.string.call_dnd_shizuku_ready
            CallDndShizukuStatus.Unsupported -> Res.string.platform_action_unsupported
        },
    )

@Composable
private fun notReadyText(status: CallDndShizukuStatus): String =
    stringResource(
        when (status) {
            CallDndShizukuStatus.NotInstalled -> Res.string.call_dnd_not_ready_not_installed
            CallDndShizukuStatus.NotRunning -> Res.string.call_dnd_not_ready_not_running
            CallDndShizukuStatus.NotAuthorized -> Res.string.call_dnd_not_ready_not_authorized
            else -> Res.string.call_dnd_shizuku_too_old
        },
    )
