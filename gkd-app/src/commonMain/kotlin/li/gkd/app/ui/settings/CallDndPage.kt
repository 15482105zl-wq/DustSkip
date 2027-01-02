package li.gkd.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import li.gkd.app.platform.PlatformResult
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
import li.gkd.app.ui.home.GkBottomPillButton
import li.gkd.app.ui.home.GkCircleHint
import li.gkd.app.ui.home.GkStatusCircle
import li.gkd.app.ui.home.GkUnifiedCard
import li.gkd.app.ui.home.GkUnifiedDivider
import li.gkd.app.ui.home.GkUnifiedTitle
import li.gkd.app.ui.home.unifiedCircleSize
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

private const val SHIZUKU_DOWNLOAD_URL = "https://github.com/RikkaApps/Shizuku/releases"
private const val SHIZUKU_BACKUP_URL = "https://pan.quark.cn/s/e14531e7f49b"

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
    var showForceClearConfirm by remember { mutableStateOf(false) }
    var showDialTestConfirm by remember { mutableStateOf(false) }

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
                CallDndMessage.RestoreUnverified ->
                    Res.string.calldnd_restore_unverified.getSync()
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
                CallDndMessage.SelectedSimUnavailable ->
                    Res.string.calldnd_selected_sim_unavailable.getSync()
                CallDndMessage.ForceCleared ->
                    Res.string.calldnd_force_cleared.getSync()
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
                title = { GkUnifiedTitle(stringResource(Res.string.call_dnd_title)) },
            )
        },
    ) { contentPadding ->
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .then(Modifier.glassBackdrop())
                .padding(contentPadding)
                .padding(horizontal = 16.dp),
        ) {
        val circleSize = unifiedCircleSize(maxWidth, maxHeight)
        val compact = maxHeight < 680.dp
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 大圆圈与朗读页同大小同样式：只显示状态，开关在大卡行、紧急恢复在底部按钮。
            val isOn = snapshot.state == CallDndFeatureState.On
            val isPending = snapshot.state == CallDndFeatureState.PendingRestore
            val buttonEnabled =
                !busy && snapshot.state != CallDndFeatureState.Unsupported
            GkStatusCircle(
                text = stringResource(
                    when {
                        isOn -> Res.string.circle_on
                        isPending -> Res.string.circle_pending_restore
                        else -> Res.string.circle_off
                    },
                ),
                active = isOn,
                circleSize = circleSize,
                compact = compact,
                // Pending restore: the circle itself is a restore
                // exit, never disabled into a dead end.
                enabled = buttonEnabled,
                onClick = { vm.onToggleClick(::showMessage) },
                content = if (busy) {
                    {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp),
                        )
                    }
                } else {
                    null
                },
            )
            GkCircleHint(
                text = stringResource(
                    when {
                        // The blocking/data claim only when
                        // verified; unverified says so plainly.
                        isOn && snapshot.imsVerifiedOff == true ->
                            Res.string.call_dnd_status_on_subtitle
                        isOn -> Res.string
                            .call_dnd_status_on_unverified_subtitle
                        isPending -> Res.string.call_dnd_status_pending_subtitle
                        else -> Res.string.call_dnd_status_off_subtitle
                    },
                ),
            )
            if (isOn) {
                // Unverified is stated plainly with a test-call
                // prompt; a verified block needs no extra line
                // under the one-line introduction above.
                if (snapshot.imsVerifiedOff != true) {
                    GkCircleHint(
                        text = stringResource(
                            Res.string.calldnd_ims_unverified,
                        ),
                    )
                }
                GkCircleHint(text = autoOffLine(snapshot, nowMillis))
            }
            if ((isOn || isPending) && snapshot.activeSlots.isNotEmpty()) {
                // Name the restricted card(s) even when only one
                // SIM is present and the selector below would
                // otherwise be hidden: "both" must never silently
                // mean one card.
                GkCircleHint(
                    text = stringResource(
                        if (isPending) {
                            Res.string.calldnd_pending_slots
                        } else {
                            Res.string.calldnd_active_slots
                        },
                        callDndSlotLabel(snapshot.activeSlots),
                    ),
                )
            }
            if (isPending) {
                GkCircleHint(
                    text = stringResource(
                        when (snapshot.restoreOutcome) {
                            CallDndImsRestoreOutcome.NotRegistered ->
                                Res.string.calldnd_restore_not_registered
                            CallDndImsRestoreOutcome.Unreadable ->
                                Res.string.calldnd_restore_unreadable
                            CallDndImsRestoreOutcome.Unverified ->
                                Res.string.calldnd_restore_unverified
                            CallDndImsRestoreOutcome
                                .MaskOriginalUnknown ->
                                Res.string
                                    .calldnd_restore_mask_unknown
                            CallDndImsRestoreOutcome.CommandFailed ->
                                Res.string.calldnd_restore_command_failed
                            CallDndImsRestoreOutcome.Confirmed ->
                                Res.string.calldnd_restore_confirmed
                            CallDndImsRestoreOutcome.NotAttempted ->
                                Res.string.calldnd_restore_in_progress
                        },
                    ),
                )
            }
            if (!isOn && !isPending &&
                snapshot.restoreOutcome ==
                CallDndImsRestoreOutcome.MaskOriginalUnknown
            ) {
                // Dedicated explanation, not the generic
                // pending text: the original cannot be
                // written back automatically, manual path
                // and force-clear are below. Turning on
                // again is refused until this is cleared.
                GkCircleHint(
                    text = stringResource(
                        Res.string.calldnd_restore_mask_unknown,
                    ),
                )
            }
            if (!isOn && !isPending &&
                snapshot.restoreOutcome ==
                CallDndImsRestoreOutcome.Unverified
            ) {
                // Accepted but unverified restore: keep the
                // test-call prompt on the page (emergency
                // restore below stays available) instead of
                // claiming calls are back to normal.
                GkCircleHint(
                    text = stringResource(
                        Res.string.calldnd_restore_unverified,
                    ),
                )
                // Dial-test exit: it rang, confirm and clear
                // the banner instead of leaving it red
                // forever with no way out.
                GkBottomPillButton(
                    text = stringResource(
                        Res.string.calldnd_dial_test_confirmed,
                    ),
                    enabled = !busy,
                    // Second confirmation: one stray tap must
                    // not clear the unconfirmed banner and
                    // claim calls are back to normal.
                    onClick = { showDialTestConfirm = true },
                )
            }
            if (busy) {
                GkCircleHint(text = stringResource(Res.string.call_dnd_working))
            }
            // Shizuku 状态胶囊：上下布局，标题与状态一行、
            // 按钮在下面一行。横排时英文长文案与按钮互相
            // 挤压截断，大字体下更明显。
            Column(
                modifier =
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
                        .background(homeCardColors.containerColor)
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                            RoundedCornerShape(28.dp),
                        )
                        .padding(horizontal = 18.dp, vertical = 15.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(Res.string.call_dnd_shizuku_status_title),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = shizukuStatusText(status),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
                when (status) {
                    CallDndShizukuStatus.NotInstalled,
                    CallDndShizukuStatus.TooOld -> Column {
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
                        TextButton(
                            onClick = {
                                SystemActionFeedback.openExternal(SHIZUKU_BACKUP_URL)
                            },
                        ) {
                            Text(
                                text = stringResource(
                                    Res.string.shizuku_download_backup,
                                ),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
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
            if (!snapshot.notificationsGranted) {
                // Real fix entry, not just a warning: without
                // notification permission the ongoing and
                // pending-restore reminders cannot be posted.
                Spacer(modifier = Modifier.height(8.dp))
                GkUnifiedCard {
                    Column(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(
                                Res.string
                                    .calldnd_notification_permission_title,
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Text(
                            text = stringResource(
                                Res.string
                                    .calldnd_notification_permission_body,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color =
                                MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = {
                                val result =
                                    callDndOpenNotificationSettings()
                                if (result !is PlatformResult.Success ||
                                    !result.value
                                ) {
                                    ToastUtils.show(
                                        Res.string
                                            .platform_action_unsupported
                                            .getSync(),
                                    )
                                }
                            },
                        ) {
                            Text(
                                text = stringResource(
                                    Res.string
                                        .calldnd_notification_permission_button,
                                ),
                            )
                        }
                    }
                }
            }
            // 拦截哪张卡：卡槽按实际在用的卡动态显示（多 eSIM
            // 含 0/1 之外的槽位）；只有一张卡且选的正是它时不
            // 显示，选的卡被拔掉时必须显示出来让用户改选，绝不
            // 拿剩下的卡顶替。开启/待还原期间锁定。
            val simLocked = isOn || isPending
            val effectiveSelected = when {
                simLocked -> snapshot.activeSlots
                snapshot.selectedSlots != null ->
                    snapshot.selectedSlots.orEmpty()
                snapshot.simSelection == CallDndSimSelection.Both ->
                    snapshot.availableSlots
                else -> snapshot.simSelection.slots
            }
            val simSlotsShown = (
                snapshot.availableSlots + snapshot.activeSlots +
                    effectiveSelected
                ).distinct().sorted()
            val selectionMismatch = !simLocked &&
                snapshot.availableSlots.isNotEmpty() &&
                callDndTurnOnSlots(
                    snapshot.simSelection,
                    snapshot.selectedSlots,
                    snapshot.availableSlots,
                ).isEmpty()
            if (simSlotsShown.size > 1 || selectionMismatch || simLocked) {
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
                val allSelected = !simLocked &&
                    snapshot.selectedSlots == null &&
                    snapshot.simSelection == CallDndSimSelection.Both
                for (chunk in (listOf<Int?>(null) + simSlotsShown)
                    .chunked(4)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        for (slot in chunk) {
                            if (slot == null) {
                                OptionButton(
                                    modifier = Modifier.weight(1f),
                                    title = stringResource(
                                        Res.string.calldnd_sim_all,
                                    ),
                                    selected = allSelected,
                                    enabled = !busy && !simLocked,
                                    onClick = {
                                        vm.setSimSelection(
                                            CallDndSimSelection.Both,
                                        )
                                    },
                                )
                            } else {
                                OptionButton(
                                    modifier = Modifier.weight(1f),
                                    title = stringResource(
                                        Res.string.call_dnd_sim_number,
                                        (slot + 1).toString(),
                                    ),
                                    selected = slot in effectiveSelected,
                                    enabled = !busy && !simLocked,
                                    onClick = {
                                        val next = if (
                                            slot in effectiveSelected
                                        ) {
                                            effectiveSelected - slot
                                        } else {
                                            effectiveSelected + slot
                                        }
                                        if (next.isNotEmpty()) {
                                            vm.setSimSlots(next)
                                        }
                                    },
                                )
                            }
                        }
                        repeat(4 - chunk.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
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
                modifier = Modifier.fillMaxWidth(),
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
                        // Pending restore is already owed; the
                        // tier must not look like it can cancel it.
                        enabled = !busy && !isPending,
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
                TextButton(
                    onClick = { callDndOpenExactAlarmSettings() },
                    modifier = Modifier.itemPadding(),
                ) {
                    Text(
                        text = stringResource(
                            Res.string.call_dnd_exact_alarm_settings,
                        ),
                    )
                }
            }

            // 这个功能能做什么卡片：每条前面一个绿色对勾。
            Spacer(modifier = Modifier.height(16.dp))
            GkUnifiedCard {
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
            GkUnifiedCard {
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

            // 紧急恢复：底部胶囊大按钮（红），任何状态都显示，
            // 待还原时更不能藏——没通知权限、自动关闭选从不时，
            // 这是应用内唯一的还原出口。
            GkBottomPillButton(
                text = stringResource(Res.string.call_dnd_emergency_restore_link),
                enabled = !busy,
                containerColor = EmergencyRed,
                contentColor = Color.White,
                onClick = { vm.restore(::showMessage) },
            )
            // 待还原强制清除出口：状态损坏、卡拔出、还原一直
            // 失败时清记录脱困，不用清应用数据。
            // Only where force-clear can actually run
            // (pending, or Off with the mask-unknown record
            // left behind): On with that outcome used to show
            // this button and silently do nothing.
            if (callDndForceClearAllowed(
                    snapshot.state, snapshot.restoreOutcome,
                )
            ) {
                GkBottomPillButton(
                    text = stringResource(Res.string.calldnd_force_clear),
                    enabled = !busy,
                    onClick = { showForceClearConfirm = true },
                )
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
    }

    if (showFirstConfirm) {
        AlertDialog(
            containerColor = dialogFillColor,
            onDismissRequest = vm::dismissFirstConfirm,
            title = { Text(stringResource(Res.string.call_dnd_confirm_title)) },
            text = {
                Column {
                    Text(stringResource(Res.string.call_dnd_confirm_body))
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        stringResource(
                            Res.string.calldnd_ims_only_cs_warning,
                        ),
                    )
                }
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

    if (showForceClearConfirm) {
        AlertDialog(
            containerColor = dialogFillColor,
            onDismissRequest = { showForceClearConfirm = false },
            title = {
                Text(stringResource(Res.string.calldnd_force_clear_title))
            },
            text = {
                Text(stringResource(Res.string.calldnd_force_clear_body))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showForceClearConfirm = false
                        vm.forceClearPendingRestore(::showMessage)
                    },
                ) {
                    Text(
                        stringResource(
                            Res.string.calldnd_force_clear_confirm,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showForceClearConfirm = false },
                ) {
                    Text(stringResource(Res.string.call_dnd_got_it))
                }
            },
        )
    }

    if (showDialTestConfirm) {
        AlertDialog(
            containerColor = dialogFillColor,
            onDismissRequest = { showDialTestConfirm = false },
            title = {
                Text(
                    stringResource(
                        Res.string.calldnd_dial_test_confirm_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        Res.string.calldnd_dial_test_confirm_body,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDialTestConfirm = false
                        vm.confirmRestoreByDialTest(::showMessage)
                    },
                ) {
                    Text(
                        stringResource(
                            Res.string.calldnd_dial_test_confirmed,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDialTestConfirm = false },
                ) {
                    Text(stringResource(Res.string.call_dnd_got_it))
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
                    CallDndShizukuStatus.TooOld -> Column {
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
                        TextButton(
                            onClick = {
                                SystemActionFeedback.openExternal(SHIZUKU_BACKUP_URL)
                            },
                        ) {
                            Text(
                                text = stringResource(
                                    Res.string.shizuku_download_backup,
                                ),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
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
