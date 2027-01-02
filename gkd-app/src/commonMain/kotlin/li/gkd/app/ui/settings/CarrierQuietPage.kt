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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.dustan.skipread.quiet.QuietCustomReject
import com.dustan.skipread.quiet.QuietGroup
import kotlinx.coroutines.delay
import li.gkd.app.resources.*
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkOutlinedTextField
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.dialogFillColor
import li.gkd.app.ui.component.glassFillColor
import li.gkd.app.ui.component.glassSurface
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
import li.gkd.app.ui.style.titleItemPadding
import li.gkd.app.util.ToastUtils
import li.gkd.app.util.copyText
import org.jetbrains.compose.resources.stringResource

private const val CARRIER_QUIET_SHIZUKU_DOWNLOAD_URL =
    "https://github.com/RikkaApps/Shizuku/releases"
private const val CARRIER_QUIET_SHIZUKU_BACKUP_URL = "https://pan.quark.cn/s/e14531e7f49b"

/**
 * 运营商静默功能页：总开关、每个已安装已知组件的真实状态、检查状态、说明。
 * 已知组件装了才显示；自选组件单独添加、单独开关、未安装保留行。状态只认回读结果，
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
    val showCustomAdd by vm.showCustomAdd.collectAsStateWithLifecycle()
    val customInput by vm.customInput.collectAsStateWithLifecycle()
    val customAddError by vm.customAddError.collectAsStateWithLifecycle()
    val customCandidate by vm.customCandidate.collectAsStateWithLifecycle()
    val customFirstConfirm by
        vm.customFirstConfirm.collectAsStateWithLifecycle()
    val customDeleteConfirm by
        vm.customDeleteConfirm.collectAsStateWithLifecycle()
    var logExpanded by rememberSaveable { mutableStateOf(false) }
    // One expandable bar per app: name row always shows, tapping
    // it expands that app's detail only. Saveable so expanded
    // rows survive leaving and coming back to the page.
    var expandedCustom by rememberSaveable {
        mutableStateOf<List<String>>(emptyList())
    }
    var expandedTargets by rememberSaveable {
        mutableStateOf<List<String>>(emptyList())
    }
    var showGuide by remember { mutableStateOf(false) }
    var showChainOffConfirm by remember { mutableStateOf(false) }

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
                    Res.string.circle_no_component
                CarrierQuietMessage.Unsupported ->
                    Res.string.carrier_quiet_unsupported
                CarrierQuietMessage.ChainTurnedOff ->
                    Res.string.carrier_quiet_chain_turned_off
                CarrierQuietMessage.CustomAdded ->
                    Res.string.carrier_quiet_custom_added
                CarrierQuietMessage.CustomDeleted ->
                    Res.string.carrier_quiet_custom_deleted
                CarrierQuietMessage.CustomTurnedOn ->
                    Res.string.carrier_quiet_custom_turned_on
                CarrierQuietMessage.CustomTurnedOff ->
                    Res.string.carrier_quiet_custom_turned_off
                CarrierQuietMessage.CustomTurnedOnUninstalled ->
                    Res.string.carrier_quiet_custom_turned_on_uninstalled
                CarrierQuietMessage.CustomDeleteRestoreIncomplete ->
                    Res.string
                        .carrier_quiet_custom_delete_restore_incomplete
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
                title = { GkUnifiedTitle(stringResource(Res.string.carrier_quiet_title)) },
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
            val isOn = snapshot.enabled
            // Turning off always has an exit: the circle stays
            // tappable while on or restore-unfinished even when
            // every component was uninstalled meanwhile.
            val buttonEnabled = !busy && snapshot.supported &&
                (snapshot.anyInstalled || isOn ||
                    snapshot.restoreIncomplete)
            // 大圆圈与朗读页同大小同样式：只显示状态，开关在大卡行里。
            GkStatusCircle(
                text = stringResource(
                    when {
                        !snapshot.supported ->
                            Res.string.circle_unsupported
                        snapshot.restoreIncomplete ->
                            Res.string.circle_not_restored
                        !snapshot.anyInstalled && !isOn ->
                            // Short circle wording; the long
                            // 本机未发现已知组件 stays in the card
                            // below, where it is not truncated.
                            Res.string.circle_no_component
                        snapshot.displaySilenced ->
                            Res.string.carrier_quiet_status_silenced
                        snapshot.showPartial ->
                            Res.string.circle_partial
                        isOn -> Res.string.circle_on
                        else -> Res.string.circle_off
                    },
                ),
                active = snapshot.displaySilenced,
                circleSize = circleSize,
                compact = compact,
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
                        !snapshot.supported ->
                            Res.string.carrier_quiet_unsupported_subtitle
                        snapshot.restoreIncomplete ->
                            Res.string.carrier_quiet_restore_incomplete_subtitle
                        !snapshot.anyInstalled && !isOn ->
                            Res.string.carrier_quiet_no_component_subtitle
                        snapshot.displaySilenced ->
                            Res.string.carrier_quiet_status_on_subtitle
                        isOn && snapshot.wantedCount == 0 &&
                            snapshot.hasCheckResult ->
                            Res.string
                                .carrier_quiet_no_wanted_subtitle
                        snapshot.showPartial ->
                            when (carrierQuietAttentionSubtitle(
                                snapshot.showRerun,
                            )) {
                                CarrierQuietAttentionSubtitle.Rerun ->
                                    Res.string
                                        .carrier_quiet_attention_subtitle
                                CarrierQuietAttentionSubtitle.NoRerun ->
                                    Res.string
                                        .carrier_quiet_attention_no_rerun_subtitle
                            }
                        isOn -> Res.string
                            .carrier_quiet_status_on_unknown_subtitle
                        else -> Res.string.carrier_quiet_status_off_subtitle
                    },
                ),
            )
            if (busy) {
                GkCircleHint(text = stringResource(Res.string.carrier_quiet_working))
            }
            if (snapshot.wantedCount > 0) {
                GkCircleHint(
                    text = stringResource(
                        Res.string.carrier_quiet_circle_count,
                        snapshot.wantedSilencedCount.toString(),
                        snapshot.wantedCount.toString(),
                    ),
                )
            }
            // 检查没完成时不列红字：沿用上次结果，灰字
            // 正在检查；没有上次结果显示检查中。
            if (snapshot.supported &&
                (snapshot.checking || !snapshot.hasCheckResult)
            ) {
                Text(
                    text = stringResource(
                        if (snapshot.hasCheckResult) {
                            Res.string.carrier_quiet_checking
                        } else {
                            Res.string.carrier_quiet_checking_first
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            // 部分成功：正下方直接列出哪几个没静默、卡在哪
            // 一项（联网/权限/进程），点圆圈只重试这几个。
            // failedItems 在检查中/无结果时为空，检查完确实
            // 没静默或命令失败才列红字。
            if (snapshot.failedItems.isNotEmpty()) {
                snapshot.failedItems.forEach { failed ->
                    Text(
                        text = failed.name + "：" +
                            failed.stuckReason.ifEmpty {
                                stringResource(
                                    Res.string
                                        .carrier_quiet_failed_unknown,
                                )
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            // 全部恢复放上面：只要开关开着或恢复没完成就一直在，
            // 已静默/部分成功/未检查都随时关得掉。
            if (snapshot.showRestoreAll) {
                Button(
                    onClick = { vm.restoreAll(::showMessage) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    Text(
                        text = stringResource(
                            Res.string.carrier_quiet_restore_all,
                        ),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            // Shizuku 状态胶囊：与来电免打扰共用文案和按钮。
            Row(
                modifier =
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp))
                        .background(homeCardColors.containerColor)
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                            RoundedCornerShape(999.dp),
                        )
                        .padding(horizontal = 18.dp, vertical = 15.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(Res.string.call_dnd_shizuku_status_title),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = carrierQuietShizukuStatusText(status),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f, fill = false),
                )
                when (status) {
                    CallDndShizukuStatus.NotInstalled,
                    CallDndShizukuStatus.TooOld -> Column {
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
                        TextButton(
                            onClick = {
                                SystemActionFeedback.openExternal(CARRIER_QUIET_SHIZUKU_BACKUP_URL)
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
            // 已知组件真实状态：装没装、静默没有，都如实显示。
            CarrierQuietSectionTitle(
                stringResource(Res.string.carrier_quiet_components_title),
            )
            GkUnifiedCard {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    if (!snapshot.anyPresetInstalled) {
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
                            modifier = Modifier.fillMaxWidth()
                                .clickable {
                                    expandedTargets =
                                        if (target.packageName in
                                            expandedTargets
                                        ) {
                                            expandedTargets -
                                                target.packageName
                                        } else {
                                            expandedTargets +
                                                target.packageName
                                        }
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = target.note + if (
                                        target.packageName in
                                        expandedTargets
                                    ) {
                                        " ▾"
                                    } else {
                                        " ▸"
                                    },
                                    style =
                                        MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (target.packageName in
                                    expandedTargets
                                ) {
                                    Text(
                                        text = target.packageName,
                                        style = MaterialTheme.typography
                                            .bodyMedium,
                                        color = MaterialTheme.colorScheme
                                            .onSurfaceVariant,
                                    )
                                }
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
                                val targetHint = when {
                                    target.restoreIncomplete ->
                                        Res.string
                                            .carrier_quiet_custom_restore_incomplete_hint
                                    target.keyRole == true &&
                                        target.state !=
                                        CarrierQuietTargetState.Silenced ->
                                        Res.string
                                            .carrier_quiet_custom_key_role_hint
                                    target.keyRole == null &&
                                        target.state !=
                                        CarrierQuietTargetState.Silenced ->
                                        Res.string
                                            .carrier_quiet_custom_key_role_unreadable_hint
                                    snapshot.enabled &&
                                        !target.enabled ->
                                        Res.string
                                            .carrier_quiet_target_off_hint
                                    else -> null
                                }
                                if (targetHint != null) {
                                    Text(
                                        text = stringResource(targetHint),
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
                            // 已知组件单开关：单独关只恢复它，
                            // 单独开只静默它；总开关管全部。
                            GkSwitch(
                                checked = target.enabled,
                                onCheckedChange = {
                                    vm.onPresetToggle(
                                        target, ::showMessage,
                                    )
                                },
                                enabled = !busy &&
                                    snapshot.supported &&
                                    target.state !=
                                    CarrierQuietTargetState
                                        .SystemSkipped,
                            )
                        }
                        if (target.packageName in expandedTargets &&
                            target.detail.isNotEmpty()
                        ) {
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

            // 检查状态与使用说明上移：自选组件多时不用滚到
            // 列表最底才找得到。
            GkBottomPillButton(
                text = stringResource(Res.string.carrier_quiet_check),
                enabled = !busy && snapshot.supported &&
                    (snapshot.anyInstalled ||
                        snapshot.custom.any { it.installed }),
                onClick = { vm.check(::showMessage) },
            )
            GkBottomPillButton(
                text = stringResource(Res.string.carrier_quiet_guide),
                onClick = { showGuide = true },
            )

            // 自选组件：添加按钮放上面；一个应用一个展开栏，
            // 名字行常显，点开才看该应用详细。
            Row(
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        Res.string.carrier_quiet_custom_title,
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(
                        Res.string.carrier_quiet_custom_count,
                        snapshot.customAddedCount.toString(),
                        snapshot.customSilencedCount.toString(),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(
                onClick = vm::openCustomAdd,
                enabled = !busy && snapshot.supported,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Text(
                    text = stringResource(
                        Res.string.carrier_quiet_custom_add_button,
                    ),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            if (snapshot.keyRoleUnreadable) {
                Text(
                    text = stringResource(
                        Res.string
                            .carrier_quiet_custom_key_role_unreadable,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            GkUnifiedCard {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    if (snapshot.custom.isEmpty()) {
                        Text(
                            text = stringResource(
                                Res.string.carrier_quiet_custom_empty,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color =
                                MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    snapshot.custom.forEachIndexed { index, item ->
                        if (index > 0) {
                            Spacer(modifier = Modifier.height(14.dp))
                            GkUnifiedDivider()
                            Spacer(modifier = Modifier.height(14.dp))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clickable {
                                    expandedCustom =
                                        if (item.packageName in
                                            expandedCustom
                                        ) {
                                            expandedCustom -
                                                item.packageName
                                        } else {
                                            expandedCustom +
                                                item.packageName
                                        }
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(12.dp),
                        ) {
                            CarrierQuietAppIcon(
                                packageName = item.packageName,
                                label = item.label,
                                modifier = Modifier.size(42.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.label + if (
                                        item.packageName in
                                        expandedCustom
                                    ) {
                                        " ▾"
                                    } else {
                                        " ▸"
                                    },
                                    style = MaterialTheme.typography
                                        .bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                // 系统应用标签横排放在名称下面，
                                // 不挤名称、不竖排。
                                if (item.systemApp) {
                                    Text(
                                        text = stringResource(
                                            Res.string
                                                .carrier_quiet_custom_system_app,
                                        ),
                                        style = MaterialTheme
                                            .typography.bodySmall,
                                        color = MaterialTheme
                                            .colorScheme.error,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                if (item.packageName in
                                    expandedCustom
                                ) {
                                    Text(
                                        text = item.packageName,
                                        style = MaterialTheme.typography
                                            .bodyMedium,
                                        color = MaterialTheme.colorScheme
                                            .onSurfaceVariant,
                                    )
                                }
                                val hint = carrierQuietCustomHint(item)
                                Text(
                                    text = stringResource(
                                        when (hint) {
                                            CarrierQuietCustomHint
                                                .Uninstalled -> Res.string
                                                .carrier_quiet_custom_uninstalled
                                            CarrierQuietCustomHint
                                                .RestoreIncomplete ->
                                                Res.string
                                                .carrier_quiet_custom_restore_incomplete_hint
                                            CarrierQuietCustomHint
                                                .SystemSkipped ->
                                                Res.string
                                                .carrier_quiet_custom_system_skipped_hint
                                            CarrierQuietCustomHint
                                                .SilencedKeyRole ->
                                                Res.string
                                                .carrier_quiet_custom_silenced_key_role_hint
                                            CarrierQuietCustomHint
                                                .Silenced -> Res.string
                                                .carrier_quiet_custom_silenced_hint
                                            CarrierQuietCustomHint
                                                .KeyRoleSkipped ->
                                                Res.string
                                                .carrier_quiet_custom_key_role_hint
                                            CarrierQuietCustomHint
                                                .Partial -> Res.string
                                                .carrier_quiet_custom_partial_hint
                                            CarrierQuietCustomHint
                                                .Unknown -> Res.string
                                                .carrier_quiet_custom_unknown_hint
                                            CarrierQuietCustomHint
                                                .NotSilenced -> Res.string
                                                .carrier_quiet_custom_not_silenced_hint
                                            CarrierQuietCustomHint
                                                .KeyRoleUnreadable -> Res.string
                                                .carrier_quiet_custom_key_role_unreadable_hint
                                        },
                                    ),
                                    style =
                                        MaterialTheme.typography.bodyMedium,
                                    color = when (hint) {
                                        CarrierQuietCustomHint.Silenced,
                                        CarrierQuietCustomHint
                                            .SilencedKeyRole ->
                                            MaterialTheme.colorScheme
                                                .primary
                                        CarrierQuietCustomHint
                                            .RestoreIncomplete,
                                        CarrierQuietCustomHint.Partial,
                                        CarrierQuietCustomHint
                                            .KeyRoleUnreadable,
                                        CarrierQuietCustomHint
                                            .KeyRoleSkipped ->
                                            MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme
                                            .onSurfaceVariant
                                    },
                                )
                                if (item.stuckReason.isNotEmpty() &&
                                    item.enabled &&
                                    item.state !=
                                    CarrierQuietTargetState.Silenced
                                ) {
                                    Text(
                                        text = item.stuckReason,
                                        style = MaterialTheme
                                            .typography.bodyMedium,
                                        color = MaterialTheme
                                            .colorScheme.error,
                                    )
                                }
                            }
                            GkSwitch(
                                checked = item.enabled,
                                onCheckedChange = {
                                    vm.onCustomToggle(item, ::showMessage)
                                },
                                enabled = !busy && snapshot.supported,
                            )
                        }
                        if (item.packageName in expandedCustom) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = {
                                    vm.requestDeleteCustom(item)
                                },
                                enabled = !busy,
                            ) {
                                Text(
                                    text = stringResource(
                                        Res.string
                                            .carrier_quiet_custom_delete,
                                    ),
                                    color =
                                        MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        if (item.detail.isNotEmpty()) {
                            Text(
                                text = item.detail,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        }
                    }
                }
            }
            Text(
                text = stringResource(
                    Res.string.carrier_quiet_custom_note,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = 4.dp),
            )

            // 关闭静默后总开关仍开着：给一个明确的关闭路径，
            // 确认框里保留不影响其他程序的原口径说明。
            if (snapshot.showChainOff) {
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = { showChainOffConfirm = true },
                    enabled = !busy,
                    modifier =
                        Modifier.fillMaxWidth()
                            .height(52.dp),
                ) {
                    Text(
                        text = stringResource(
                            Res.string.carrier_quiet_chain_off,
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
            GkUnifiedCard {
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
                Column(
                    modifier = Modifier.heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(
                            Res.string.carrier_quiet_confirm_body,
                        ) + if (unverifiedNames == null) {
                            ""
                        } else {
                            stringResource(
                                Res.string
                                    .carrier_quiet_confirm_unverified,
                                unverifiedNames,
                            )
                        },
                    )
                    // 开启前列清单：会处理哪些组件先看清。
                    val listed = snapshot.targets.filter {
                        it.installed &&
                            it.state !=
                            CarrierQuietTargetState.SystemSkipped &&
                            it.keyRole == false
                    }
                    if (listed.isNotEmpty()) {
                        Text(
                            text = stringResource(
                                Res.string
                                    .carrier_quiet_confirm_list_title,
                            ),
                            fontWeight = FontWeight.SemiBold,
                        )
                        listed.forEach { target ->
                            Text(
                                text = "· " + target.note + "\n  " +
                                    target.packageName,
                                style = MaterialTheme.typography
                                    .bodyMedium,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                    }
                    val listedCustom = snapshot.custom.filter {
                        it.installed &&
                            it.state !=
                            CarrierQuietTargetState.SystemSkipped &&
                            it.keyRole == false
                    }
                    listedCustom.forEach { item ->
                        Text(
                            text = "· " + item.label + "\n  " +
                                item.packageName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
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

    if (showChainOffConfirm) {
        AlertDialog(
            containerColor = dialogFillColor,
            onDismissRequest = { showChainOffConfirm = false },
            title = {
                Text(stringResource(Res.string.carrier_quiet_chain_off_title))
            },
            text = {
                Text(stringResource(Res.string.carrier_quiet_chain_off_body))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showChainOffConfirm = false
                        vm.chainOff(::showMessage)
                    },
                ) {
                    Text(
                        stringResource(
                            Res.string.carrier_quiet_chain_off_confirm,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showChainOffConfirm = false }) {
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

    if (showCustomAdd) {
        AlertDialog(
            containerColor = dialogFillColor,
            onDismissRequest = vm::dismissCustomAdd,
            title = {
                Text(
                    stringResource(
                        Res.string.carrier_quiet_custom_add_title,
                    ),
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(
                            Res.string.carrier_quiet_custom_add_label,
                        ),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    GkOutlinedTextField(
                        value = customInput,
                        onValueChange = vm::onCustomInputChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = {
                            Text(
                                stringResource(
                                    Res.string
                                        .carrier_quiet_custom_add_placeholder,
                                ),
                            )
                        },
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TextButton(onClick = vm::pasteCustomInput) {
                            Text(
                                stringResource(
                                    Res.string.carrier_quiet_custom_paste,
                                ),
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Text(
                            text = stringResource(
                                Res.string
                                    .carrier_quiet_custom_paste_hint,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color =
                                MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = stringResource(
                            Res.string.carrier_quiet_custom_add_body,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    customAddError?.let { error ->
                        Text(
                            text = stringResource(
                                when (error) {
                                    QuietCustomReject.InvalidFormat ->
                                        Res.string
                                            .carrier_quiet_custom_error_format
                                    QuietCustomReject.NotInstalled ->
                                        Res.string
                                            .carrier_quiet_custom_error_not_installed
                                    QuietCustomReject.OwnPackage ->
                                        Res.string
                                            .carrier_quiet_custom_error_own
                                    QuietCustomReject.ShizukuPackage ->
                                        Res.string
                                            .carrier_quiet_custom_error_shizuku
                                    QuietCustomReject.PresetDuplicate ->
                                        Res.string
                                            .carrier_quiet_custom_error_preset
                                    QuietCustomReject.AlreadyAdded ->
                                        Res.string
                                            .carrier_quiet_custom_error_added
                                    QuietCustomReject.SystemIdentity ->
                                        Res.string
                                            .carrier_quiet_custom_error_system
                                    QuietCustomReject.KeyRole ->
                                        Res.string
                                            .carrier_quiet_custom_error_key_role
                                    QuietCustomReject.LimitReached ->
                                        Res.string
                                            .carrier_quiet_custom_error_limit
                                    QuietCustomReject.Unreadable ->
                                        Res.string
                                            .carrier_quiet_custom_error_unreadable
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = vm::lookupCustom,
                    enabled = !busy && customInput.isNotBlank(),
                ) {
                    Text(
                        stringResource(
                            Res.string.carrier_quiet_custom_check,
                        ),
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissCustomAdd) {
                    Text(
                        stringResource(
                            Res.string.carrier_quiet_custom_cancel,
                        ),
                    )
                }
            },
        )
    }

    customCandidate?.let { candidate ->
        AlertDialog(
            containerColor = dialogFillColor,
            onDismissRequest = vm::dismissCustomCandidate,
            title = {
                Text(
                    stringResource(
                        Res.string.carrier_quiet_custom_confirm_title,
                    ),
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CarrierQuietAppIcon(
                            packageName = candidate.packageName,
                            label = candidate.label,
                            modifier = Modifier.size(48.dp),
                        )
                        Column {
                            Text(
                                text = candidate.label,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            if (candidate.systemApp) {
                                Text(
                                    text = stringResource(
                                        Res.string
                                            .carrier_quiet_custom_system_app,
                                    ),
                                    style =
                                        MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(
                            Res.string.carrier_quiet_custom_package_label,
                            candidate.packageName,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(
                            Res.string.carrier_quiet_custom_uid_label,
                            candidate.uid.toString(),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(
                            Res.string.carrier_quiet_custom_confirm_body,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { vm.confirmAddCustom(::showMessage) },
                    enabled = !busy,
                ) {
                    Text(
                        stringResource(
                            Res.string.carrier_quiet_custom_confirm_add,
                        ),
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissCustomCandidate) {
                    Text(
                        stringResource(
                            Res.string.carrier_quiet_custom_cancel,
                        ),
                    )
                }
            },
        )
    }

    customFirstConfirm?.let { item ->
        AlertDialog(
            containerColor = dialogFillColor,
            onDismissRequest = vm::dismissCustomFirstConfirm,
            title = {
                Text(
                    stringResource(
                        Res.string.carrier_quiet_custom_first_title,
                    ),
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(
                            Res.string.carrier_quiet_custom_first_body,
                            item.label,
                        ),
                    )
                    Text(
                        text = stringResource(
                            Res.string
                                .carrier_quiet_confirm_list_title,
                        ),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "· " + item.label + "\n  " +
                            item.packageName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.confirmCustomFirstTurnOn(::showMessage)
                    },
                ) {
                    Text(
                        stringResource(
                            Res.string.carrier_quiet_custom_first_on,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissCustomFirstConfirm) {
                    Text(
                        stringResource(
                            Res.string.carrier_quiet_custom_cancel,
                        ),
                    )
                }
            },
        )
    }

    customDeleteConfirm?.let { item ->
        AlertDialog(
            containerColor = dialogFillColor,
            onDismissRequest = vm::dismissDeleteCustom,
            title = {
                Text(
                    stringResource(
                        Res.string.carrier_quiet_custom_delete_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        Res.string.carrier_quiet_custom_delete_body,
                        item.label,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { vm.confirmDeleteCustom(::showMessage) },
                ) {
                    Text(
                        stringResource(
                            Res.string
                                .carrier_quiet_custom_delete_confirm,
                        ),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissDeleteCustom) {
                    Text(
                        stringResource(
                            Res.string.carrier_quiet_custom_cancel,
                        ),
                    )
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
                    CallDndShizukuStatus.TooOld -> Column {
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
                        TextButton(
                            onClick = {
                                SystemActionFeedback.openExternal(CARRIER_QUIET_SHIZUKU_BACKUP_URL)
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
