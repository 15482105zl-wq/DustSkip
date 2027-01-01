package li.gkd.app.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import li.gkd.app.calldnd.CallDndShizukuClient
import li.gkd.app.priv.PrivilegeServiceStatus
import li.gkd.app.priv.gkdPrivilegeUiConfig
import li.gkd.app.priv.privilegeServiceStatusFlow
import li.gkd.app.resources.*
import li.gkd.app.ui.page.GkPrivilegeTopBar
import li.gkd.app.ui.page.PrivilegeServiceInfoDialog
import li.gkd.app.ui.platform.SystemActionFeedback
import li.gkd.app.ui.settings.CallDndShizukuStatus
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.stringResource
import priv.kit.ui.PrivilegeScaffold
import priv.kit.ui.PrivilegeUiViewModel

private const val SHIZUKU_DOWNLOAD_URL = "https://github.com/RikkaApps/Shizuku/releases"
private const val SHIZUKU_BACKUP_URL = "https://pan.quark.cn/s/e14531e7f49b"
private const val SHIZUKU_PROVIDER_ID = "shizuku"

@Composable
actual fun PrivilegeServicePage() {
    val mainVm = MainViewModel.requireCurrent()
    val application = LocalContext.current.applicationContext as Application
    val privilegeVm = viewModel {
        GkdPrivilegeUiViewModel(application) {
            mainVm.navigator.pop()
        }
    }
    val vm = viewModel { PrivilegeServiceViewModel() }
    val showInfo by vm.showInfo.collectAsStateWithLifecycle()
    if (showInfo) {
        PrivilegeServiceInfoDialog(
            onDismissRequest = { vm.setShowInfo(false) },
        )
    }
    PrivilegeScaffold(
        modifier = Modifier.fillMaxSize(),
        viewModel = privilegeVm,
        onShowToast = { message -> ToastUtils.show(message) },
        topBar = {
            Column {
                GkPrivilegeTopBar(mainVm.navigator::pop) {
                    vm.setShowInfo(true)
                }
                PrivilegeStatusAndShizukuCard(
                    onAuthorizeOrStart = {
                        privilegeVm.authorizeOrStartExternal(SHIZUKU_PROVIDER_ID)
                    },
                )
            }
        },
    )
}

/**
 * Unified connection status line plus the Shizuku authorization card.
 * The card drives the existing priv-kit external-start provider; the
 * call do-not-disturb command service is a separate path and is not
 * started from here.
 */
@Composable
private fun PrivilegeStatusAndShizukuCard(onAuthorizeOrStart: () -> Unit) {
    val privilegeStatus by privilegeServiceStatusFlow.collectAsStateWithLifecycle()
    var shizukuStatus by remember { mutableStateOf(CallDndShizukuClient.status()) }
    LaunchedEffect(Unit) {
        while (true) {
            shizukuStatus = CallDndShizukuClient.status()
            delay(2_000)
        }
    }
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .padding(horizontal = itemHorizontalPadding)
                .padding(bottom = 8.dp),
    ) {
        Text(
            text =
                stringResource(
                    when (privilegeStatus) {
                        PrivilegeServiceStatus.Connected ->
                            Res.string.privilege_status_connected
                        PrivilegeServiceStatus.DisconnectedDesired ->
                            Res.string.privilege_status_connecting
                        PrivilegeServiceStatus.Disconnected ->
                            Res.string.privilege_status_not_connected
                    },
                ),
            style = MaterialTheme.typography.bodyLarge,
            color =
                if (privilegeStatus == PrivilegeServiceStatus.Connected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
        )
        Spacer(modifier = Modifier.height(8.dp))
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(Res.string.privilege_shizuku_card_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(Res.string.privilege_shizuku_card_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text =
                            stringResource(
                                when (shizukuStatus) {
                                    CallDndShizukuStatus.NotInstalled,
                                    CallDndShizukuStatus.TooOld ->
                                        Res.string.call_dnd_shizuku_not_installed
                                    CallDndShizukuStatus.NotRunning ->
                                        Res.string.call_dnd_shizuku_not_running
                                    CallDndShizukuStatus.NotAuthorized ->
                                        Res.string.call_dnd_shizuku_not_authorized
                                    else -> Res.string.call_dnd_shizuku_ready
                                },
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    )
                    Button(
                        onClick = {
                            when (shizukuStatus) {
                                CallDndShizukuStatus.NotInstalled,
                                CallDndShizukuStatus.TooOld ->
                                    SystemActionFeedback.openExternal(SHIZUKU_DOWNLOAD_URL)
                                CallDndShizukuStatus.NotRunning ->
                                    if (!CallDndShizukuClient.openShizuku()) {
                                        ToastUtils.show(
                                            Res.string.call_dnd_shizuku_open_failed.getSync(),
                                        )
                                    }
                                else -> onAuthorizeOrStart()
                            }
                        },
                    ) {
                        Text(
                            stringResource(
                                when (shizukuStatus) {
                                    CallDndShizukuStatus.NotInstalled,
                                    CallDndShizukuStatus.TooOld ->
                                        Res.string.call_dnd_download_shizuku
                                    CallDndShizukuStatus.NotRunning ->
                                        Res.string.call_dnd_open_shizuku
                                    CallDndShizukuStatus.NotAuthorized ->
                                        Res.string.privilege_shizuku_authorize
                                    else -> Res.string.privilege_shizuku_start
                                },
                            ),
                        )
                    }
                }
                if (shizukuStatus == CallDndShizukuStatus.NotInstalled ||
                    shizukuStatus == CallDndShizukuStatus.TooOld
                ) {
                    TextButton(
                        onClick = {
                            SystemActionFeedback.openExternal(
                                SHIZUKU_BACKUP_URL,
                            )
                        },
                    ) {
                        Text(
                            stringResource(
                                Res.string.shizuku_download_backup,
                            ),
                        )
                    }
                }
            }
        }
    }
}

private class GkdPrivilegeUiViewModel(
    application: Application,
    private val backAction: () -> Unit,
) :
    PrivilegeUiViewModel(
        application,
        gkdPrivilegeUiConfig,
    ) {
    override fun onBackClick(): Boolean {
        backAction()
        return true
    }
}
