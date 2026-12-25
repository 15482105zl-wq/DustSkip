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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import li.gkd.app.ui.component.dialogFillColor
import li.gkd.app.ui.component.glassFillColor
import li.gkd.app.ui.component.glassSurface
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.home.glassBackdrop
import li.gkd.app.ui.home.homeCardBorder
import li.gkd.app.ui.home.homeCardColors
import li.gkd.app.ui.platform.SystemActionFeedback
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemPadding
import li.gkd.app.ui.style.titleItemPadding
import li.gkd.app.util.ToastUtils
import li.gkd.app.util.copyText
import org.jetbrains.compose.resources.stringResource

private const val SHIZUKU_DOWNLOAD_URL = "https://pan.quark.cn/s/e14531e7f49b"

// 紧急还原红：深浅主题同色实底白字（主题 error 深色下是浅粉底，配白字看不清）。
private val EmergencyRed = Color(0xFFC62828)

/**
 * 来电免打扰功能页：状态大卡、拦截哪张卡、自动关闭、
 * 这个功能能做什么、使用前请注意、紧急还原与日志。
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
                CallDndMessage.RestoreSuccess ->
                    Res.string.call_dnd_restore_success.getSync()
                is CallDndMessage.RestoreSuccessSlots ->
                    Res.string.calldnd_restore_success_slots.getSync(
                        callDndSlotLabel(message.slots),
                    )
                is CallDndMessage.RestorePartial ->
                    Res.string.calldnd_restore_partial.getSync(
                        callDndSlotLabel(message.restoredSlots),
                        callDndSlotLabel(message.failedSlots),
                    )
                CallDndMessage.RestoreFailed ->
                    Res.string.call_dnd_restore_failed.getSync()
                CallDndMessage.RestoreNoSim ->
                    Res.string.calldnd_restore_no_sim.getSync()
                CallDndMessage.NoSim -> Res.string.call_dnd_error_no_sim.getSync()
                CallDndMessage.CommandFailed ->
                    Res.string.call_dnd_error_command.getSync()
                CallDndMessage.PendingRestore ->
                    Res.string.call_dnd_error_pending.getSync()
                CallDndMessage.ExactAlarmNotTurnedOn ->
                    Res.string.calldnd_exact_alarm_not_turned_on.getSync()
            }
        ToastUtils.show(text)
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
                        scrolledContainerColor = dialogFillColor.copy(alpha = 0.94f),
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
            // 状态大卡：标题、副标题、大圆按钮、Shizuku 状态胶囊都在一张卡里。
            val isOn = snapshot.state == CallDndFeatureState.On
            val isPending = snapshot.state == CallDndFeatureState.PendingRestore
            val buttonEnabled =
                !busy && snapshot.state != CallDndFeatureState.Unsupported
            Card(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(horizontal = itemHorizontalPadding)
                        .padding(top = 16.dp),
                shape = RoundedCornerShape(24.dp),
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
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
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    if (isOn) {
                        Text(
                            text = stringResource(Res.string.call_dnd_status_on_caller_line),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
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
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    if (isPending) {
                        // 待还原：不显示大圆按钮，只给一个实心大按钮紧急还原。
                        Button(
                            onClick = { vm.restore(::showMessage) },
                            enabled = buttonEnabled,
                            modifier = Modifier.fillMaxWidth().height(56.dp),
                            colors =
                                androidx.compose.material3.ButtonDefaults.buttonColors(
                                    containerColor = EmergencyRed,
                                    contentColor = Color.White,
                                ),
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
                        // 大圆按钮只放开关图标，文字放在圆圈下面一行，不折行。
                        val buttonDescription =
                            stringResource(
                                if (isOn) Res.string.call_dnd_turn_off_desc
                                else Res.string.call_dnd_turn_on_desc,
                            )
                        val green = MaterialTheme.colorScheme.primary
                        Box(
                            modifier =
                                Modifier.size(120.dp)
                                    .alpha(if (buttonEnabled) 1f else 0.5f)
                                    .clip(CircleShape)
                                    .background(
                                        if (isOn) green else green.copy(alpha = 0.15f),
                                    )
                                    .border(width = 2.dp, color = green, shape = CircleShape)
                                    .clickable(enabled = buttonEnabled) {
                                        vm.onToggleClick(::showMessage)
                                    }
                                    .semantics { contentDescription = buttonDescription },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (busy) {
                                CircularProgressIndicator(
                                    color =
                                        if (isOn) MaterialTheme.colorScheme.onPrimary
                                        else green,
                                    modifier = Modifier.size(40.dp),
                                )
                            } else {
                                GkIcon(
                                    imageVector =
                                        if (isOn) GkIcons.ToggleOn else GkIcons.ToggleOff,
                                    tint =
                                        if (isOn) MaterialTheme.colorScheme.onPrimary
                                        else green,
                                    contentDescription = null,
                                    modifier = Modifier.size(44.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = buttonDescription,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                        if (busy) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(Res.string.call_dnd_working),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                        if (isOn) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = autoOffLine(snapshot, nowMillis),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                    // Shizuku 状态胶囊：沿用现有的四种状态文案和按钮。
                    Row(
                        modifier =
                            Modifier.clip(RoundedCornerShape(24.dp))
                                .background(
                                    glassFillColor,
                                )
                                .border(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant,
                                    RoundedCornerShape(24.dp),
                                )
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // 状态文字用 weight(fill=false)：按钮先按固有宽度量，
                        // 文字只占剩余宽度并自动换行，不会把按钮挤成竖排撑高胶囊。
                        Text(
                            text = shizukuStatusText(status),
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        when (status) {
                            CallDndShizukuStatus.NotInstalled,
                            CallDndShizukuStatus.TooOld ->
                                TextButton(
                                    onClick = {
                                        SystemActionFeedback.openExternal(SHIZUKU_DOWNLOAD_URL)
                                    },
                                ) {
                                    Text(
                                        text =
                                            stringResource(
                                                Res.string.call_dnd_download_shizuku
                                            ),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            CallDndShizukuStatus.NotRunning ->
                                TextButton(onClick = ::openShizukuOrToast) {
                                    Text(
                                        text =
                                            stringResource(
                                                Res.string.call_dnd_open_shizuku
                                            ),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            CallDndShizukuStatus.NotAuthorized -> {
                                TextButton(onClick = ::requestAuthorization) {
                                    Text(
                                        text =
                                            stringResource(Res.string.call_dnd_authorize),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                // 被拒后手动出口：打开 Shizuku 在里面允许，
                                // 不在去授权上循环。
                                TextButton(onClick = ::openShizukuOrToast) {
                                    Text(
                                        text =
                                            stringResource(
                                                Res.string.call_dnd_open_shizuku
                                            ),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            // 已就绪只在状态文字里说一次，不再重复一个。
                            CallDndShizukuStatus.Ready -> Unit
                            CallDndShizukuStatus.Unsupported -> Unit
                        }
                    }
                    if (status == CallDndShizukuStatus.NotInstalled) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(Res.string.call_dnd_shizuku_download_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    if (status == CallDndShizukuStatus.NotAuthorized) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(Res.string.calldnd_shizuku_manual_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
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
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(horizontal = itemHorizontalPadding),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    for (option in CallDndSimSelection.entries) {
                        OptionButton(
                            modifier = Modifier.weight(1f),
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
            }

            // 自动关闭
            SectionTitle(stringResource(Res.string.call_dnd_auto_off_title))
            Text(
                text = stringResource(Res.string.call_dnd_auto_off_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.itemPadding(),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = itemHorizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for (option in CallDndAutoOff.entries) {
                    OptionButton(
                        modifier = Modifier.weight(1f),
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
            }
            Text(
                text = stringResource(Res.string.calldnd_auto_off_recalc_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.itemPadding(),
            )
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

            // 这个功能能做什么卡片：每条前面一个绿色对勾。
            Spacer(modifier = Modifier.height(16.dp))
            Card(
                modifier =
                    Modifier.fillMaxWidth().padding(horizontal = itemHorizontalPadding),
                shape = RoundedCornerShape(24.dp),
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.call_dnd_benefits_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    listOf(
                        Res.string.call_dnd_benefits_1,
                        Res.string.call_dnd_benefits_2,
                        Res.string.call_dnd_benefits_3,
                    ).forEach { line ->
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GkIcon(
                                imageVector = GkIcons.Check,
                                tint = MaterialTheme.colorScheme.primary,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp).padding(top = 2.dp),
                            )
                            Text(
                                text = stringResource(line),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // 使用前请注意卡片。
            Spacer(modifier = Modifier.height(12.dp))
            Card(
                modifier =
                    Modifier.fillMaxWidth().padding(horizontal = itemHorizontalPadding),
                shape = RoundedCornerShape(24.dp),
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.call_dnd_risk_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(Res.string.call_dnd_risk_text),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 紧急还原：整行醒目按钮，关闭和开启都显示，待还原不显示。
            if (!isPending) {
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(horizontal = itemHorizontalPadding)
                            .height(60.dp)
                            .alpha(if (busy) 0.5f else 1f)
                            .glassSurface(
                                shape = RoundedCornerShape(18.dp),
                                fill = EmergencyRed,
                                borderBrush =
                                    androidx.compose.ui.graphics.SolidColor(EmergencyRed),
                            )
                            .clickable(enabled = !busy) { vm.restore(::showMessage) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    GkIcon(
                        imageVector = GkIcons.Autorenew,
                        tint = Color.White,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = stringResource(Res.string.call_dnd_emergency_restore_link),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }
            }

            // 日志：默认折叠，左边标题，右边复制日志和展开，展开后限高内部滚动。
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

            GkPageBottomSpace()
        }
    }

    if (showFirstConfirm) {
        AlertDialog(
            containerColor = dialogFillColor,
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
            containerColor = dialogFillColor,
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
            containerColor = dialogFillColor,
            onDismissRequest = vm::dismissNotReadyDialog,
            title = { Text(stringResource(Res.string.call_dnd_title)) },
            text = {
                Column {
                    Text(notReadyText(dialogStatus))
                    if (dialogStatus == CallDndShizukuStatus.NotAuthorized) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(Res.string.calldnd_shizuku_manual_hint),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = {
                                vm.dismissNotReadyDialog()
                                openShizukuOrToast()
                            },
                        ) {
                            Text(stringResource(Res.string.call_dnd_open_shizuku))
                        }
                    }
                }
            },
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
                            Text(
                                        text =
                                            stringResource(
                                                Res.string.call_dnd_download_shizuku
                                            ),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                        }
                    CallDndShizukuStatus.NotRunning ->
                        TextButton(
                            onClick = {
                                vm.dismissNotReadyDialog()
                                openShizukuOrToast()
                            },
                        ) {
                            Text(
                                        text =
                                            stringResource(
                                                Res.string.call_dnd_open_shizuku
                                            ),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                        }
                    CallDndShizukuStatus.NotAuthorized ->
                        TextButton(
                            onClick = {
                                vm.dismissNotReadyDialog()
                                requestAuthorization()
                            },
                        ) {
                            Text(
                                        text =
                                            stringResource(Res.string.call_dnd_authorize),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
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

/** 选项按钮：选中的绿色描边加深绿底。 */
@Composable
private fun OptionButton(
    modifier: Modifier,
    title: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            modifier.height(48.dp)
                .alpha(if (enabled) 1f else 0.5f)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                )
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color =
                        if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outline,
                    shape = RoundedCornerShape(14.dp),
                )
                .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color =
                if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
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

/** 卡 1 / 卡 2 / 两张卡 label for toast messages. */
private fun callDndSlotLabel(slots: List<Int>): String =
    when (slots.distinct().sorted()) {
        listOf(0) -> Res.string.call_dnd_sim_1.getSync()
        listOf(1) -> Res.string.call_dnd_sim_2.getSync()
        listOf(0, 1) -> Res.string.call_dnd_sim_both.getSync()
        else ->
            slots.distinct().sorted().joinToString("、") { slot ->
                Res.string.call_dnd_sim_number.getSync((slot + 1).toString())
            }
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
