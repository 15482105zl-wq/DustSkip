package li.gkd.app.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import li.gkd.app.notifreader.NotifReaderAppChoice
import li.gkd.app.notifreader.NotifReaderPlatform
import li.gkd.app.notifreader.NotifReaderSettings
import li.gkd.app.notifreader.SUGGESTED_APP_PACKAGES
import li.gkd.app.notifreader.copyFromNotifReader
import li.gkd.app.notifreader.loadNotifReaderApps
import li.gkd.app.notifreader.toNotifReaderSettings
import li.gkd.app.resources.*
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkSettingItem
import li.gkd.app.ui.component.GkTextSwitch
import li.gkd.app.ui.component.GkTopAppBar
import org.jetbrains.compose.resources.stringResource

/**
 * 通知朗读设置页（commonMain）。
 * 状态读写：快照从 SettingsStore 映射出来，回调写回 SettingsStore 的 16 个 notifReader* 字段。
 * 入口在设置页（SettingsPage），导航钩子见 NotifReaderRoute。
 */
@Composable
fun NotifReaderPage() {
    val mainVm = MainViewModel.requireCurrent()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val settings = store.toNotifReaderSettings()
    GkScaffold(
        topBar = {
            GkTopAppBar(
                navigationIcon = {
                    GkIconButton(
                        imageVector = GkIcons.ArrowBack,
                        onClick = mainVm.navigator::pop,
                    )
                },
                title = { Text(stringResource(Res.string.notif_reader_title)) },
            )
        },
    ) { contentPadding ->
        NotifReaderPageContent(
            settings = settings,
            onSettingsChange = { next ->
                SettingsRepository.updateSettings { it.copyFromNotifReader(next) }
            },
            modifier = Modifier.padding(contentPadding),
        )
    }
}

@Composable
private fun NotifReaderPageContent(
    settings: NotifReaderSettings,
    onSettingsChange: (NotifReaderSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accessGranted by NotifReaderPlatform.listenerAccessGranted.collectAsStateWithLifecycle()
    var apps by remember { mutableStateOf<List<NotifReaderAppChoice>?>(null) }

    LaunchedEffect(Unit) {
        NotifReaderPlatform.refreshAccess()
        apps = loadNotifReaderApps()
    }

    fun update(transform: (NotifReaderSettings) -> NotifReaderSettings) {
        onSettingsChange(transform(settings))
    }

    LazyColumn(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            // 总开关
            GkTextSwitch(
                title = stringResource(Res.string.notif_reader_title),
                subtitle =
                    if (settings.enabled) {
                        stringResource(Res.string.notif_reader_enabled_desc)
                    } else {
                        stringResource(Res.string.notif_reader_disabled)
                    },
                checked = settings.enabled,
                onCheckedChange = { enabled ->
                    if (enabled && settings.appIds.isEmpty()) {
                        // 首次开启且白名单为空：自动勾选已装的建议应用（微信/QQ/短信/电话）。
                        val seeded =
                            apps.orEmpty()
                                .map { it.packageName }
                                .filter { it in SUGGESTED_APP_PACKAGES }
                                .toSet()
                        update { it.copy(enabled = true, appIds = seeded) }
                    } else {
                        update { it.copy(enabled = enabled) }
                    }
                },
            )
        }

        if (!accessGranted) {
            item {
                // 通知访问授权引导：没开就收不到任何通知，v1 必须有醒目标识。
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(stringResource(Res.string.notif_reader_no_access_title))
                        Text(stringResource(Res.string.notif_reader_no_access_desc))
                        Button(
                            onClick = { NotifReaderPlatform.openListenerSettings() },
                            modifier = Modifier.padding(top = 8.dp),
                        ) {
                            Text(stringResource(Res.string.notif_reader_open_settings))
                        }
                    }
                }
            }
        }

        item {
            Text(
                stringResource(Res.string.notif_reader_apps_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(stringResource(Res.string.notif_reader_apps_hint))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    update { it.copy(appIds = apps.orEmpty().map { a -> a.packageName }.toSet()) }
                }) { Text(stringResource(Res.string.notif_reader_select_all)) }
                OutlinedButton(onClick = {
                    update { it.copy(appIds = emptySet()) }
                }) { Text(stringResource(Res.string.notif_reader_deselect_all)) }
            }
        }
        val appList = apps
        if (appList == null) {
            item { Text(stringResource(Res.string.notif_reader_loading_apps)) }
        } else {
            items(appList, key = { it.packageName }) { app ->
                val checked = app.packageName in settings.appIds
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { on ->
                            update { s ->
                                s.copy(
                                    appIds =
                                        if (on) s.appIds + app.packageName
                                        else s.appIds - app.packageName,
                                )
                            }
                        },
                    )
                    Column {
                        Text(app.label)
                        Text(app.packageName)
                    }
                }
            }
        }

        item {
            Text(
                stringResource(Res.string.notif_reader_content_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = settings.readMode == NotifReaderSettings.READ_MODE_FULL,
                    onClick = {
                        update { it.copy(readMode = NotifReaderSettings.READ_MODE_FULL) }
                    },
                )
                Text(stringResource(Res.string.notif_reader_mode_full))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = settings.readMode == NotifReaderSettings.READ_MODE_APP_ONLY,
                    onClick = {
                        update { it.copy(readMode = NotifReaderSettings.READ_MODE_APP_ONLY) }
                    },
                )
                Text(stringResource(Res.string.notif_reader_mode_app_only))
            }
            OutlinedTextField(
                value = settings.template,
                onValueChange = { text -> update { it.copy(template = text) } },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(Res.string.notif_reader_template_label)) },
                placeholder = { Text(stringResource(Res.string.notif_reader_template_hint)) },
            )
        }

        item {
            Text(
                stringResource(
                    Res.string.notif_reader_speed,
                    formatTenths(settings.speed),
                ),
            )
            Slider(
                value = settings.speed,
                onValueChange = { value -> update { it.copy(speed = (value * 10).roundToInt() / 10f) } },
                valueRange = 0.5f..2.0f,
                steps = 14,
            )
            Text(
                stringResource(
                    Res.string.notif_reader_pitch,
                    formatTenths(settings.pitch),
                ),
            )
            Slider(
                value = settings.pitch,
                onValueChange = { value -> update { it.copy(pitch = (value * 10).roundToInt() / 10f) } },
                valueRange = 0.5f..2.0f,
                steps = 14,
            )
            GkTextSwitch(
                title = stringResource(Res.string.notif_reader_follow_media_volume),
                subtitle = stringResource(Res.string.notif_reader_follow_media_volume_desc),
                checked = settings.followMediaVolume,
                onCheckedChange = { checked -> update { it.copy(followMediaVolume = checked) } },
            )
        }

        item {
            Text(
                stringResource(Res.string.notif_reader_quiet_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            GkTextSwitch(
                title = stringResource(Res.string.notif_reader_night_quiet),
                subtitle = stringResource(Res.string.notif_reader_quiet_desc),
                checked = settings.quietHoursEnabled,
                onCheckedChange = { checked -> update { it.copy(quietHoursEnabled = checked) } },
            )
            Text(
                stringResource(
                    Res.string.notif_reader_quiet_start,
                    formatMin(settings.quietStartMin),
                ),
            )
            Slider(
                value = settings.quietStartMin.toFloat(),
                onValueChange = { value ->
                    update { it.copy(quietStartMin = (value / 30).roundToInt() * 30) }
                },
                valueRange = 0f..1439f,
                steps = 47,
            )
            Text(
                stringResource(
                    Res.string.notif_reader_quiet_end,
                    formatMin(settings.quietEndMin),
                ),
            )
            Slider(
                value = settings.quietEndMin.toFloat(),
                onValueChange = { value ->
                    update { it.copy(quietEndMin = (value / 30).roundToInt() * 30) }
                },
                valueRange = 0f..1439f,
                steps = 47,
            )
        }

        item {
            GkTextSwitch(
                title = stringResource(Res.string.notif_reader_shake),
                subtitle = stringResource(Res.string.notif_reader_shake_desc),
                checked = settings.shakeToMute,
                onCheckedChange = { checked -> update { it.copy(shakeToMute = checked) } },
            )
            GkSettingItem(
                title = stringResource(Res.string.notif_reader_max_length),
                subtitle =
                    if (settings.maxLength <= 0) {
                        stringResource(Res.string.notif_reader_max_length_unlimited)
                    } else {
                        stringResource(
                            Res.string.notif_reader_max_length_value,
                            settings.maxLength.toString(),
                        )
                    },
                imageVector = null,
            )
            Slider(
                value = settings.maxLength.toFloat(),
                onValueChange = { value ->
                    update { it.copy(maxLength = (value / 10).roundToInt() * 10) }
                },
                valueRange = 0f..500f,
                steps = 49,
            )
            GkTextSwitch(
                title = stringResource(Res.string.notif_reader_headset_only),
                subtitle = stringResource(Res.string.notif_reader_headset_only_desc),
                checked = settings.headsetOnly,
                onCheckedChange = { checked -> update { it.copy(headsetOnly = checked) } },
            )
            GkTextSwitch(
                title = stringResource(Res.string.notif_reader_skip_silent),
                subtitle = stringResource(Res.string.notif_reader_skip_silent_desc),
                checked = settings.skipInSilent,
                onCheckedChange = { checked -> update { it.copy(skipInSilent = checked) } },
            )
            GkTextSwitch(
                title = stringResource(Res.string.notif_reader_screen_off),
                subtitle = stringResource(Res.string.notif_reader_screen_off_desc),
                checked = settings.readWhenScreenOff,
                onCheckedChange = { checked -> update { it.copy(readWhenScreenOff = checked) } },
            )
            GkTextSwitch(
                title = stringResource(Res.string.notif_reader_screen_on),
                subtitle = stringResource(Res.string.notif_reader_screen_on_desc),
                checked = settings.readWhenScreenOn,
                onCheckedChange = { checked -> update { it.copy(readWhenScreenOn = checked) } },
            )
        }

        item {
            OutlinedButton(
                onClick = { NotifReaderPlatform.stopReading() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(Res.string.notif_reader_stop))
            }
            Text(stringResource(Res.string.notif_reader_privacy_note))
        }

        item { GkPageBottomSpace() }
    }
}

/** 0.1 步进的倍率显示，如 1.5；不用数值格式指令，手动拼。 */
private fun formatTenths(value: Float): String =
    ((value * 10).roundToInt() / 10f).toString()

/** 分钟数 -> HH:MM，如 1380 -> 23:00；手动补零，不用格式指令。 */
private fun formatMin(min: Int): String {
    val m = min.coerceIn(0, 1439)
    return "${(m / 60).toString().padStart(2, '0')}:${(m % 60).toString().padStart(2, '0')}"
}
