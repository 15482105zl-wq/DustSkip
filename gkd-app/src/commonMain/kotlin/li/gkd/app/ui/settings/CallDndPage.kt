package li.gkd.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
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

/**
 * 来电免打扰（实验）功能页。探针版：圆形按钮只运行只读探针，
 * 不改变任何电话状态；自动关闭和紧急还原第二步再加。
 */
@Composable
fun CallDndPage() {
    val mainVm = MainViewModel.requireCurrent()
    val vm = viewModel { CallDndViewModel() }
    val status by vm.shizukuStatus.collectAsStateWithLifecycle()
    val probeRunning by vm.probeRunning.collectAsStateWithLifecycle()
    val probeReport by vm.probeReport.collectAsStateWithLifecycle()
    val probeError by vm.probeError.collectAsStateWithLifecycle()
    val notReadyDialog by vm.notReadyDialog.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { vm.refreshStatus() }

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
            // 顶部状态大块：探针版永远是关着状态，按钮只跑探针。
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(Res.string.call_dnd_status_off),
                    style = MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(Res.string.call_dnd_probe_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = itemHorizontalPadding),
                )
                Spacer(modifier = Modifier.height(24.dp))
                val buttonEnabled =
                    !probeRunning && status != CallDndShizukuStatus.Unsupported
                val buttonDescription = stringResource(Res.string.call_dnd_probe_button)
                Box(
                    modifier =
                        Modifier.size(112.dp)
                            .alpha(if (buttonEnabled) 1f else 0.5f)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                            .clickable(enabled = buttonEnabled) { vm.onProbeButtonClick() }
                            .semantics { contentDescription = buttonDescription },
                    contentAlignment = Alignment.Center,
                ) {
                    if (probeRunning) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(40.dp),
                        )
                    } else {
                        GkIcon(
                            imageVector = GkIcons.PlayArrow,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text =
                        stringResource(
                            if (probeRunning) Res.string.call_dnd_probe_running
                            else Res.string.call_dnd_probe_button,
                        ),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }

            // Shizuku 状态行
            Text(
                text = stringResource(Res.string.call_dnd_shizuku_status_title),
                modifier = Modifier.titleItemPadding(),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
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

            // 探针结果
            Row(
                modifier = Modifier.fillMaxWidth().titleItemPadding(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(Res.string.call_dnd_probe_result_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (probeReport != null) {
                    TextButton(onClick = { copyText(probeReport.orEmpty()) }) {
                        GkIcon(
                            imageVector = GkIcons.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(stringResource(Res.string.call_dnd_copy_result))
                    }
                }
            }
            when {
                probeError != null ->
                    Text(
                        text =
                            stringResource(Res.string.call_dnd_probe_failed) +
                                "\n" +
                                probeError.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.itemPadding(),
                    )
                probeReport != null ->
                    SelectionContainer {
                        Text(
                            text = probeReport.orEmpty(),
                            style =
                                MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                            modifier = Modifier.itemPadding(),
                        )
                    }
                else ->
                    Text(
                        text = stringResource(Res.string.call_dnd_probe_result_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.itemPadding(),
                    )
            }

            // 底部风险说明
            Text(
                text = stringResource(Res.string.call_dnd_risk_title),
                modifier = Modifier.titleItemPadding(),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(Res.string.call_dnd_risk_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.itemPadding(),
            )
            GkPageBottomSpace()
        }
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
