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
import com.dustan.skipread.quiet.QuietGroup
import kotlinx.coroutines.delay
import li.gkd.app.resources.*
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.dialogFillColor
import li.gkd.app.ui.component.glassFillColor
import li.gkd.app.ui.component.glassSurface
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.home.glassBackdrop
import li.gkd.app.ui.home.homeCardBorder
import li.gkd.app.ui.home.homeCardColors
import li.gkd.app.ui.platform.SystemActionFeedback
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.titleItemPadding
import li.gkd.app.util.ToastUtils
import li.gkd.app.util.copyText
import org.jetbrains.compose.resources.stringResource

private const val CARRIER_QUIET_SHIZUKU_DOWNLOAD_URL =
    "https://pan.quark.cn/s/e14531e7f49b"

/**
 * 运营商静默功能页：总开关、每个已安装已知组件的真实状态、检查状态、说明。
 * 只限制配置文件里的运营商组件，装了才显示，不能手动添加；状态只认回读结果，
 * 做不到时如实显示，不冒充已静默。
 */
@Composable
fun CarrierQuietPage() {
    val mainVm = MainViewModel.requireCurrent()
    val vm = viewModel { CarrierQuietViewModel() }
    val status by vm.shizukuStatus.collectAsStateWithLifecycle()
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val notReadyDialog by vm.notReadyDialog.collectAsStateWithLifecycle()
    val showFirstConfirm by vm.showFirstConfirm.collectAsStateWithLifecycle()
    var logExpanded by remember { mutableStateOf(false) }
    var showGuide by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.refreshStatus()
        while (true) {
            delay(15_000)
            vm.refreshStatus()
        }
    }

    fun showMessage(message: CarrierQuietMessage) {
        val text = stringResourceSync(
            when (message) {
                CarrierQuietMessage.TurnedOn ->
                    Res.string.carrier_quiet_turned_on
                CarrierQuietMessage.TurnedOff ->
                    Res.string.carrier_quiet_turned_off
                CarrierQuietMessage.Checked ->
                    Res.string.carrier_quiet_checked
                CarrierQuietMessage.Partial ->
                    Res.string.carrier_quiet_partial
                CarrierQuietMessage.RestoreIncomplete ->
                    Res.string.carrier_quiet_restore_incomplete
                CarrierQuietMessage.Failed ->
                    Res.string.carrier_quiet_failed
                CarrierQuietMessage.NoComponent ->
                    Res.string.carrier_quiet_no_component
                CarrierQuietMessage.Unsupported ->
                    Res.string.carrier_quiet_unsupported
            },
        )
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
                        scrolledContainerColor =
                            dialogFillColor.copy(alpha = 0.94f),
                    ),
                navigationIcon = {
                    GkIconButton(
                        imageVector = GkIcons.ArrowBack,
                        onClick = mainVm.navigator::pop,
                    )
                },
                title = {
                    Text(text = stringResource(Res.string.carrier_quiet_title))
                },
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
            val isOn = snapshot.enabled
            val buttonEnabled = !busy && snapshot.supported &&
                snapshot.anyInstalled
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
                        text = stringResource(
                            when {
                                !snapshot.supported ->
                                    Res.string.carrier_quiet_status_unsupported
                                !snapshot.anyInstalled ->
                                    Res.string.carrier_quiet_no_component
                                snapshot.restoreIncomplete ->
                                    Res.string
                                        .carrier_quiet_restore_incomplete_status
                                isOn && snapshot.allSilenced ->
                                    Res.string.carrier_quiet_status_silenced
                                isOn && snapshot.attention ->
                                    Res.string.carrier_quiet_status_attention
                                isOn ->
                                    Res.string.carrier_quiet_status_on
                                else ->
                                    Res.string.carrier_quiet_status_off
                            },
                        ),
                        style = MaterialTheme.typography.headlineMedium,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            when {
                                !snapshot.supported ->
                                    Res.string.carrier_quiet_unsupported_subtitle
                                !snapshot.anyInstalled ->
                                    Res.string.carrier_quiet_no_component_subtitle
                                snapshot.restoreIncomplete ->
                                    Res.string
                                        .carrier_quiet_restore_incomplete_subtitle
                                isOn && snapshot.attention ->
                                    Res.string.carrier_quiet_attention_subtitle
                                isOn ->
                                    Res.string.carrier_quiet_status_on_subtitle
                                else ->
                                    Res.string.carrier_quiet_status_off_subtitle
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    val buttonDescription = stringResource(
                        when {
                            snapshot.restoreIncomplete ->
                                Res.string.carrier_quiet_restore_retry
                            isOn ->
                                Res.string.carrier_quiet_turn_off_desc
                            else ->
                                Res.string.carrier_quiet_turn_on_desc
                        },
                    )
                    val green = MaterialTheme.colorScheme.primary
                    Box(
                        modifier =
                            Modifier.size(120.dp)
                                .alpha(if (buttonEnabled) 1f else 0.5f)
                                .clip(CircleShape)
                                .background(
                                    if (isOn) green
                                    else green.copy(alpha = 0.15f),
                                )
                                .border(
                                    width = 2.dp,
                                    color = green,
                                    shape = CircleShape,
                                )
                                .clickable(enabled = buttonEnabled) {
                                    vm.onToggleClick(::showMessage)
                                }
                                .semantics {
                                    contentDescription = buttonDescription
                                },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                color =
                                    if (isOn) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        green
                                    },
                                modifier = Modifier.size(40.dp),
                            )
                        } else {
                            GkIcon(
                                imageVector =
                                    if (isOn) GkIcons.ToggleOn
                                    else GkIcons.ToggleOff,
                                tint =
                                    if (isOn) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        green
                                    },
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
                            text = stringResource(
                                Res.string.carrier_quiet_working,
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                    // Shizuku 状态胶囊：与来电免打扰共用文案和按钮。
                    Row(
                        modifier =
                            Modifier.clip(RoundedCornerShape(24.dp))
                                .background(glassFillColor)
                                .border(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant,
                                    RoundedCornerShape(24.dp),
                                )
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = carrierQuietShizukuStatusText(status),
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        when (status) {
                            CallDndShizukuStatus.NotInstalled,
                            CallDndShizukuStatus.TooOld ->
                                TextButton(
                                    onClick = {
                                        SystemActionFeedback.openExternal(
                                            CARRIER_QUIET_SHIZUKU_DOWNLOAD_URL,
                                        )
                                    },
                                ) {
                                    Text(
                                        text = stringResource(
                                            Res.string.call_dnd_download_shizuku,
                                        ),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            CallDndShizukuStatus.NotRunning ->
                                TextButton(onClick = ::openShizukuOrToast) {
                                    Text(
                                        text = stringResource(
                                            Res.string.call_dnd_open_shizuku,
                                        ),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            CallDndShizukuStatus.NotAuthorized -> {
                                TextButton(onClick = ::requestAuthorization) {
                                    Text(
                                        text = stringResource(
                                            Res.string.call_dnd_authorize,
                                        ),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                TextButton(onClick = ::openShizukuOrToast) {
                                    Text(
                                        text = stringResource(
                                            Res.string.call_dnd_open_shizuku,
                                        ),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            CallDndShizukuStatus.Ready -> Unit
                            CallDndShizukuStatus.Unsupported -> Unit
                        }
                    }
                    if (status == CallDndShizukuStatus.NotInstalled) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(
                                Res.string.call_dnd_shizuku_download_hint,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    if (status == CallDndShizukuStatus.NotAuthorized) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(
                                Res.string.calldnd_shizuku_manual_hint,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            // 已知组件真实状态：装没装、静默没有，都如实显示。
            CarrierQuietSectionTitle(
                stringResource(Res.string.carrier_quiet_components_title),
            )
            Card(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(horizontal = itemHorizontalPadding),
                shape = RoundedCornerShape(24.dp),
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    if (!snapshot.anyInstalled) {
                        Text(
                            text = stringResource(
                                Res.string.carrier_quiet_no_component,
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(
                                Res.string.carrier_quiet_no_component_subtitle,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // Two sections: carrier components first, then
                    // vendor data components. An empty section shows
                    // no title; only installed components render.
                    val visibleTargets =
                        carrierQuietVisibleTargets(snapshot.targets)
                    var firstRow = true
                    for (group in QuietGroup.entries) {
                        val groupTargets =
                            visibleTargets.filter { it.group == group }
                        if (groupTargets.isEmpty()) continue
                        if (!firstRow) {
                            Spacer(modifier = Modifier.height(18.dp))
                        }
                        Text(
                            text = stringResource(
                                when (group) {
                                    QuietGroup.CARRIER -> Res.string
                                        .carrier_quiet_group_carrier
                                    QuietGroup.VENDOR -> Res.string
                                        .carrier_quiet_group_vendor
                                },
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        groupTargets.forEachIndexed { index, target ->
                        if (index > 0) {
                            Spacer(modifier = Modifier.height(14.dp))
                        }
                        firstRow = false
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = target.note,
                                    style =
                                        MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = target.packageName,
                                    style =
                                        MaterialTheme.typography.bodyMedium,
                                    color =
                                        MaterialTheme.colorScheme
                                            .onSurfaceVariant,
                                )
                                if (target.unverified) {
                                    Text(
                                        text = stringResource(
                                            Res.string
                                                .carrier_quiet_unverified,
                                        ),
                                        style = MaterialTheme.typography
                                            .bodyMedium,
                                        color = MaterialTheme.colorScheme
                                            .error,
                                    )
                                }
                            }
                            Text(
                                text = stringResource(
                                    when (target.state) {
                                        CarrierQuietTargetState.NotInstalled ->
                                            Res.string
                                                .carrier_quiet_target_not_installed
                                        CarrierQuietTargetState.Silenced ->
                                            Res.string
                                                .carrier_quiet_target_silenced
                                        CarrierQuietTargetState.Partial ->
                                            Res.string
                                                .carrier_quiet_target_partial
                                        CarrierQuietTargetState.NotSilenced ->
                                            Res.string
                                                .carrier_quiet_target_not_silenced
                                        CarrierQuietTargetState.Unknown ->
                                            Res.string
                                                .carrier_quiet_target_unknown
                                        CarrierQuietTargetState
                                            .SystemSkipped ->
                                            Res.string
                                                .carrier_quiet_target_system_skipped
                                    },
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = when (target.state) {
                                    CarrierQuietTargetState.Silenced ->
                                        MaterialTheme.colorScheme.primary
                                    CarrierQuietTargetState.Partial ->
                                        MaterialTheme.colorScheme.error
                                    else ->
                                        MaterialTheme.colorScheme
                                            .onSurfaceVariant
                                },
                            )
                        }
                        if (target.detail.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = target.detail,
                                style = MaterialTheme.typography.bodyMedium,
                                color =
                                    MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        }
                    }
                    if (snapshot.chainDetail.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = snapshot.chainDetail,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (snapshot.summary.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = snapshot.summary,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            // 关闭没完全恢复：开关已显示关，给一个再次关闭恢复入口，
            // 用保留的原始记录把恢复做完。
            if (snapshot.showRestoreRetry) {
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = { vm.retryRestore(::showMessage) },
                    enabled = !busy,
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(horizontal = itemHorizontalPadding)
                            .height(52.dp),
                ) {
                    Text(
                        text = stringResource(
                            Res.string.carrier_quiet_restore_retry,
                        ),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // 开关开着但没全部静默：直接重新执行，不用先关再开。
            if (snapshot.showRerun) {
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = { vm.rerun(::showMessage) },
                    enabled = !busy,
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(horizontal = itemHorizontalPadding)
                            .height(52.dp),
                ) {
                    Text(
                        text = stringResource(
                            Res.string.carrier_quiet_rerun,
                        ),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(horizontal = itemHorizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { vm.check(::showMessage) },
                    enabled = !busy && snapshot.supported &&
                        snapshot.anyInstalled,
                    modifier = Modifier.weight(1f).height(52.dp),
                ) {
                    Text(
                        text = stringResource(
                            Res.string.carrier_quiet_check,
                        ),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Button(
                    onClick = { showGuide = true },
                    modifier = Modifier.weight(1f).height(52.dp),
                ) {
                    Text(
                        text = stringResource(
                            Res.string.carrier_quiet_guide,
                        ),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // 说明卡：不是卸载、只处理主空间、重启复查、品牌拦截。
            CarrierQuietSectionTitle(
                stringResource(Res.string.carrier_quiet_notes_title),
            )
            Card(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(horizontal = itemHorizontalPadding),
                shape = RoundedCornerShape(24.dp),
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CarrierQuietNote(
                        stringResource(Res.string.carrier_quiet_note_1),
                    )
                    CarrierQuietNote(
                        stringResource(Res.string.carrier_quiet_note_2),
                    )
                    CarrierQuietNote(
                        stringResource(Res.string.carrier_quiet_note_3),
                    )
                    CarrierQuietNote(
                        stringResource(Res.string.carrier_quiet_note_4),
                    )
                    CarrierQuietNote(
                        stringResource(Res.string.carrier_quiet_note_5),
                    )
                    CarrierQuietNote(
                        stringResource(Res.string.carrier_quiet_note_6),
                    )
                }
            }

            // 日志：每一步做了什么、哪一步失败，都能看能复制。
            if (snapshot.log.isNotEmpty()) {
                CarrierQuietSectionTitle(
                    stringResource(Res.string.call_dnd_log_title),
                )
                Card(
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(horizontal = itemHorizontalPadding),
                    shape = RoundedCornerShape(24.dp),
                    colors = homeCardColors,
                    border = homeCardBorder,
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement =
                                Arrangement.spacedBy(10.dp),
                        ) {
                            TextButton(
                                onClick = { logExpanded = !logExpanded },
                            ) {
                                Text(
                                    text = stringResource(
                                        if (logExpanded) {
                                            Res.string.carrier_quiet_log_collapse
                                        } else {
                                            Res.string.carrier_quiet_log_expand
                                        },
                                    ),
                                )
                            }
                            TextButton(
                                onClick = { copyText(snapshot.log) },
                            ) {
                                Text(
                                    text = stringResource(
                                        Res.string.call_dnd_copy_log,
                                    ),
                                )
                            }
                        }
                        if (logExpanded) {
                            SelectionContainer {
                                Text(
                                    text = snapshot.log,
                                    style =
                                        MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                    modifier =
                                        Modifier.fillMaxWidth()
                                            .heightIn(max = 320.dp)
                                            .verticalScroll(
                                                rememberScrollState(),
                                            ),
                                )
                            }
                        }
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
            title = {
                Text(stringResource(Res.string.carrier_quiet_confirm_title))
            },
            text = {
                val unverifiedNames = carrierQuietUnverifiedNamesText(
                    snapshot.targets,
                    stringResource(
                        Res.string.carrier_quiet_name_separator,
                    ),
                )
                Text(
                    stringResource(
                        Res.string.carrier_quiet_confirm_body,
                    ) + if (unverifiedNames == null) {
                        ""
                    } else {
                        stringResource(
                            Res.string.carrier_quiet_confirm_unverified,
                            unverifiedNames,
                        )
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { vm.confirmFirstTurnOn(::showMessage) },
                ) {
                    Text(stringResource(Res.string.carrier_quiet_confirm_on))
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissFirstConfirm) {
                    Text(
                        stringResource(
                            Res.string.carrier_quiet_confirm_not_now,
                        ),
                    )
                }
            },
        )
    }

    if (showGuide) {
        AlertDialog(
            containerColor = dialogFillColor,
            onDismissRequest = { showGuide = false },
            title = {
                Text(stringResource(Res.string.carrier_quiet_guide_title))
            },
            text = {
                Text(
                    text = stringResource(Res.string.carrier_quiet_guide_body),
                    modifier =
                        Modifier.heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = { showGuide = false }) {
                    Text(stringResource(Res.string.call_dnd_got_it))
                }
            },
        )
    }

    notReadyDialog?.let { dialogStatus ->
        AlertDialog(
            containerColor = dialogFillColor,
            onDismissRequest = vm::dismissNotReadyDialog,
            title = {
                Text(stringResource(Res.string.carrier_quiet_title))
            },
            text = {
                Column {
                    Text(carrierQuietNotReadyText(dialogStatus))
                    if (dialogStatus ==
                        CallDndShizukuStatus.NotAuthorized
                    ) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(
                                Res.string.calldnd_shizuku_manual_hint,
                            ),
                            color =
                                MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = {
                                vm.dismissNotReadyDialog()
                                openShizukuOrToast()
                            },
                        ) {
                            Text(
                                stringResource(
                                    Res.string.call_dnd_open_shizuku,
                                ),
                            )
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
                                SystemActionFeedback.openExternal(
                                    CARRIER_QUIET_SHIZUKU_DOWNLOAD_URL,
                                )
                            },
                        ) {
                            Text(
                                text = stringResource(
                                    Res.string.call_dnd_download_shizuku,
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
                                text = stringResource(
                                    Res.string.call_dnd_open_shizuku,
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
                                text = stringResource(
                                    Res.string.call_dnd_authorize,
                                ),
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
private fun CarrierQuietSectionTitle(title: String) {
    Text(
        text = title,
        modifier = Modifier.titleItemPadding(),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun CarrierQuietNote(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        GkIcon(
            imageVector = GkIcons.Check,
            tint = MaterialTheme.colorScheme.primary,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun carrierQuietShizukuStatusText(
    status: CallDndShizukuStatus,
): String =
    stringResource(
        when (status) {
            CallDndShizukuStatus.NotInstalled ->
                Res.string.call_dnd_shizuku_not_installed
            CallDndShizukuStatus.NotRunning ->
                Res.string.call_dnd_shizuku_not_running
            CallDndShizukuStatus.NotAuthorized ->
                Res.string.call_dnd_shizuku_not_authorized
            CallDndShizukuStatus.TooOld ->
                Res.string.call_dnd_shizuku_too_old
            CallDndShizukuStatus.Ready ->
                Res.string.call_dnd_shizuku_ready
            CallDndShizukuStatus.Unsupported ->
                Res.string.platform_action_unsupported
        },
    )

@Composable
private fun carrierQuietNotReadyText(
    status: CallDndShizukuStatus,
): String =
    stringResource(
        when (status) {
            CallDndShizukuStatus.NotInstalled ->
                Res.string.call_dnd_not_ready_not_installed
            CallDndShizukuStatus.NotRunning ->
                Res.string.call_dnd_not_ready_not_running
            CallDndShizukuStatus.NotAuthorized ->
                Res.string.call_dnd_not_ready_not_authorized
            else -> Res.string.call_dnd_shizuku_too_old
        },
    )

private fun stringResourceSync(
    resource: org.jetbrains.compose.resources.StringResource,
): String = resource.getSync()
