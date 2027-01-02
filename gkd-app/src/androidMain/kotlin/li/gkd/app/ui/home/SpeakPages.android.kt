package li.gkd.app.ui.home

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.Settings
import android.provider.Telephony
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import li.gkd.app.resources.*
import com.dustan.skipread.speak.Logic
import com.dustan.skipread.speak.NotificationSwitch
import com.dustan.skipread.speak.Prefs
import com.dustan.skipread.speak.SpeakEngine
import com.dustan.skipread.speak.SpeakState
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.dialogFillColor
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.navigation.SpeakAppsRoute
import li.gkd.app.ui.navigation.SpeakTutorialRoute
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.ui.style.titleItemPadding
import org.jetbrains.compose.resources.stringResource

@Composable
private fun SpeakScaffold(title: String, content: @Composable (androidx.compose.foundation.layout.PaddingValues) -> Unit) {
    val mainVm = MainViewModel.requireCurrent()
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    GkScaffold(
        modifier = Modifier.gkTopAppBarScroll(scrollBehavior),
        topBar = {
            GkTopAppBar(
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = dialogFillColor.copy(alpha = 0.94f),
                ),
                navigationIcon = {
                    GkIconButton(imageVector = GkIcons.ArrowBack, onClick = mainVm.navigator::pop)
                },
                title = { Text(title) },
            )
        },
        content = content,
    )
}

// ---- 念哪些应用 ----

private data class SpeakAppEntry(val label: String, val packageName: String, val icon: Drawable?)

@Composable
actual fun SpeakAppsPage() {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<SpeakAppEntry>?>(null) }
    var selected by remember { mutableStateOf(Prefs.selectedApps(context)) }
    // Sort order frozen at entry: ticking must not jump under the finger.
    val sortSelected = remember { Prefs.selectedApps(context) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { loadSpeakApps(context) }
        // 幽灵勾选清理后回读，开关状态与存储一致。
        selected = Prefs.selectedApps(context)
        SpeakState.onSelectedAppsChanged(context)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                selected = Prefs.selectedApps(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    SpeakScaffold(stringResource(Res.string.speak_apps_title)) { contentPadding ->
        Column(
            Modifier.fillMaxSize().then(Modifier.glassBackdrop()).padding(contentPadding)
                .padding(horizontal = itemHorizontalPadding),
        ) {
            Text(
                stringResource(Res.string.speak_apps_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(Res.string.speak_apps_search)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
            )
            Spacer(Modifier.height(8.dp))
            val list = apps
            if (list == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text(
                            stringResource(Res.string.speak_apps_loading),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                val filtered = list.filter {
                    query.isBlank() || it.label.contains(query, ignoreCase = true) ||
                        it.packageName.contains(query, ignoreCase = true)
                }.sortedWith(
                    compareByDescending<SpeakAppEntry> { it.packageName in sortSelected }
                        .thenBy { it.label.lowercase() },
                )
                val duplicateLabels = list.groupingBy { it.label }
                    .eachCount().filterValues { it > 1 }.keys
                if (filtered.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(
                                if (query.isBlank()) Res.string.speak_apps_empty
                                else Res.string.speak_apps_not_found,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(filtered, key = { it.packageName }) { app ->
                        Row(
                            modifier = Modifier.fillMaxWidth().height(64.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (app.icon != null) {
                                AndroidView(
                                    factory = { ctx -> ImageView(ctx) },
                                    update = { it.setImageDrawable(app.icon) },
                                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)),
                                )
                            } else {
                                Spacer(Modifier.size(36.dp))
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(app.label)
                                // 同名应用副标题显示包名，勾对那个。
                                if (app.label in duplicateLabels) {
                                    Text(
                                        app.packageName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme
                                            .onSurfaceVariant,
                                    )
                                }
                            }
                            GkSwitch(
                                checked = app.packageName in selected,
                                onCheckedChange = { checked ->
                                    Prefs.setAppSelected(context, app.packageName, checked)
                                    selected = Prefs.selectedApps(context)
                                    SpeakState.onSelectedAppsChanged(context)
                                },
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    item { GkPageBottomSpace() }
                }
            }
        }
    }
}

private var cachedSpeakApps: List<SpeakAppEntry>? = null
private var cachedSpeakAppsAt = 0L

private fun loadSpeakApps(context: Context): List<SpeakAppEntry> {
    val now = System.currentTimeMillis()
    // Short cache only: a newly installed app must be searchable
    // on the next entry, not hidden for a minute.
    cachedSpeakApps?.let { if (now - cachedSpeakAppsAt < 5_000L) return it }
    val pm = context.packageManager
    // Ghost ticks for uninstalled apps are removed from storage.
    runCatching {
        Prefs.pruneGhostSelectedApps(context) { pkg ->
            runCatching { pm.getApplicationInfo(pkg, 0) }.isSuccess
        }
    }
    val ticked = Prefs.selectedApps(context)
    // The default SMS app is always listed, even as a system app
    // without a launcher entry: it is the one whose notifications
    // must be ticked for messages to be read.
    val defaultSms = runCatching {
        Telephony.Sms.getDefaultSmsPackage(context)
    }.getOrNull()
    // 发过通知的系统组件也列出（只记过包名，没存内容），
    // 无桌面入口的组件也能手动勾选；不自动勾选。
    val seenPackages = Prefs.seenNotificationPackages(context).toSet()
    val result = pm.getInstalledApplications(0)
        .filter { info ->
            info.packageName != context.packageName &&
                ((info.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                    pm.getLaunchIntentForPackage(info.packageName) != null ||
                    info.packageName in ticked ||
                    info.packageName == defaultSms ||
                    info.packageName in seenPackages)
        }
        .map { info ->
            SpeakAppEntry(
                label = pm.getApplicationLabel(info).toString(),
                packageName = info.packageName,
                icon = try {
                    pm.getApplicationIcon(info)
                } catch (e: Exception) {
                    null
                },
            )
        }
        .distinctBy { it.packageName }
    cachedSpeakApps = result
    cachedSpeakAppsAt = now
    return result
}

// ---- 朗读设置 ----

@Composable
actual fun SpeakSettingsPage() {
    val context = LocalContext.current
    val mainVm = MainViewModel.requireCurrent()
    var readMode by remember { mutableStateOf(Prefs.readMode(context)) }
    var maxLength by remember { mutableStateOf(Prefs.maxLength(context)) }
    var ignoreWords by remember { mutableStateOf(Prefs.ignoreWords(context)) }
    var screenOnSpeak by remember { mutableStateOf(Prefs.screenOnSpeak(context)) }
    var silentNoSpeak by remember { mutableStateOf(Prefs.silentNoSpeak(context)) }
    var dndNoSpeak by remember { mutableStateOf(Prefs.dndNoSpeak(context)) }
    var silentChannelNoSpeak by remember {
        mutableStateOf(Prefs.silentChannelNoSpeak(context))
    }
    var quietEnabled by remember { mutableStateOf(Prefs.quietEnabled(context)) }
    var quietStart by remember { mutableStateOf(Prefs.quietStart(context)) }
    var quietEnd by remember { mutableStateOf(Prefs.quietEnd(context)) }
    var dedupe by remember { mutableStateOf(Prefs.dedupe(context)) }
    var skipGroup by remember { mutableStateOf(Prefs.skipGroupSummary(context)) }
    var duckMusic by remember { mutableStateOf(Prefs.duckMusic(context)) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var historyCount by remember {
        Prefs.pruneOldRecords(context)
        mutableStateOf(Prefs.history(context).size)
    }
    // 回到本页时回读存储快照，别拿旧快照把别处改的设置写反。
    val settingsLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(settingsLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                readMode = Prefs.readMode(context)
                maxLength = Prefs.maxLength(context)
                if (dialog == null) ignoreWords = Prefs.ignoreWords(context)
                screenOnSpeak = Prefs.screenOnSpeak(context)
                silentNoSpeak = Prefs.silentNoSpeak(context)
                dndNoSpeak = Prefs.dndNoSpeak(context)
                silentChannelNoSpeak = Prefs.silentChannelNoSpeak(context)
                quietEnabled = Prefs.quietEnabled(context)
                quietStart = Prefs.quietStart(context)
                quietEnd = Prefs.quietEnd(context)
                dedupe = Prefs.dedupe(context)
                skipGroup = Prefs.skipGroupSummary(context)
                duckMusic = Prefs.duckMusic(context)
                historyCount = Prefs.history(context).size
            }
        }
        settingsLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            settingsLifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    SpeakScaffold(stringResource(Res.string.speak_settings_title)) { contentPadding ->
        Column(
            Modifier.fillMaxSize().then(Modifier.glassBackdrop()).padding(contentPadding)
                .verticalScroll(rememberScrollState()),
        ) {
            SpeakSectionTitle(stringResource(Res.string.speak_section_what), showTop = false)
            SpeakSettingsCard {
                SpeakNavRow(
                    title = stringResource(Res.string.speak_read_amount),
                    subtitle = stringResource(Res.string.speak_read_amount_summary),
                    value = stringResource(
                        if (readMode == 1) Res.string.speak_read_sender_only
                        else Res.string.speak_read_full_short,
                    ),
                    onClick = { dialog = "readMode" },
                )
                SpeakNavRow(
                    title = stringResource(Res.string.speak_max_length),
                    subtitle = stringResource(Res.string.speak_max_length_summary),
                    value = if (maxLength == 0) {
                        stringResource(Res.string.speak_no_limit)
                    } else {
                        stringResource(Res.string.speak_max_length_value, maxLength.toString())
                    },
                    onClick = { dialog = "maxLength" },
                )
                SpeakNavRow(
                    title = stringResource(Res.string.speak_ignore_words),
                    subtitle = stringResource(Res.string.speak_ignore_words_summary),
                    value = stringResource(
                        if (ignoreWords.isBlank()) Res.string.speak_not_set
                        else Res.string.speak_is_set,
                    ),
                    onClick = { dialog = "ignoreWords" },
                )
            }
            SpeakSectionTitle(stringResource(Res.string.speak_section_when))
            SpeakSettingsCard {
                SpeakSwitchRow(
                    title = stringResource(Res.string.speak_screen_on),
                    subtitle = stringResource(Res.string.speak_screen_on_summary),
                    checked = screenOnSpeak,
                    onCheckedChange = {
                        screenOnSpeak = it
                        Prefs.setScreenOnSpeak(context, it)
                    },
                )
                SpeakSwitchRow(
                    title = stringResource(Res.string.speak_silent_no),
                    subtitle = stringResource(Res.string.speak_silent_no_summary),
                    checked = silentNoSpeak,
                    onCheckedChange = {
                        silentNoSpeak = it
                        Prefs.setSilentNoSpeak(context, it)
                    },
                )
                SpeakSwitchRow(
                    title = stringResource(Res.string.speak_dnd_no),
                    subtitle = stringResource(Res.string.speak_dnd_no_summary),
                    checked = dndNoSpeak,
                    onCheckedChange = {
                        dndNoSpeak = it
                        Prefs.setDndNoSpeak(context, it)
                    },
                )
                SpeakSwitchRow(
                    title = stringResource(
                        Res.string.speak_silent_channel_no,
                    ),
                    subtitle = stringResource(
                        Res.string.speak_silent_channel_no_summary,
                    ),
                    checked = silentChannelNoSpeak,
                    onCheckedChange = {
                        silentChannelNoSpeak = it
                        Prefs.setSilentChannelNoSpeak(context, it)
                    },
                )
                SpeakSwitchRow(
                    title = stringResource(Res.string.speak_quiet),
                    subtitle = stringResource(Res.string.speak_quiet_summary),
                    checked = quietEnabled,
                    onCheckedChange = {
                        quietEnabled = it
                        Prefs.setQuietEnabled(context, it)
                    },
                )
                if (quietEnabled) {
                    SpeakNavRow(
                        title = stringResource(Res.string.speak_quiet_window),
                        subtitle = if (Logic.quietWindowValid(quietStart, quietEnd)) {
                            stringResource(
                                Res.string.speak_quiet_to,
                                formatSpeakMinute(quietStart),
                                formatSpeakMinute(quietEnd),
                            )
                        } else {
                            stringResource(Res.string.speak_quiet_window_invalid)
                        },
                        value = "",
                        onClick = { dialog = "quietTime" },
                    )
                }
            }
            SpeakSectionTitle(stringResource(Res.string.speak_section_less))
            SpeakSettingsCard {
                SpeakSwitchRow(
                    title = stringResource(Res.string.speak_dedupe),
                    subtitle = stringResource(Res.string.speak_dedupe_summary),
                    checked = dedupe,
                    onCheckedChange = {
                        dedupe = it
                        Prefs.setDedupe(context, it)
                    },
                )
                SpeakSwitchRow(
                    title = stringResource(Res.string.speak_skip_group),
                    subtitle = stringResource(Res.string.speak_skip_group_summary),
                    checked = skipGroup,
                    onCheckedChange = {
                        skipGroup = it
                        Prefs.setSkipGroupSummary(context, it)
                    },
                )
            }
            SpeakSectionTitle(stringResource(Res.string.speak_section_sound))
            SpeakSettingsCard {
                SpeakNavRow(
                    title = stringResource(Res.string.speak_tts_settings),
                    subtitle = stringResource(Res.string.speak_tts_settings_summary),
                    value = "",
                    onClick = { openTtsSettings(context) },
                )
                SpeakSwitchRow(
                    title = stringResource(Res.string.speak_duck),
                    subtitle = stringResource(Res.string.speak_duck_summary),
                    checked = duckMusic,
                    onCheckedChange = {
                        duckMusic = it
                        Prefs.setDuckMusic(context, it)
                        SpeakEngine.refreshSettings(context)
                    },
                )
            }
            SpeakSectionTitle(stringResource(Res.string.speak_section_other))
            SpeakSettingsCard {
                SpeakNavRow(
                    title = stringResource(Res.string.speak_history),
                    subtitle = stringResource(Res.string.speak_history_summary),
                    value = stringResource(
                        Res.string.speak_history_count,
                        historyCount.toString(),
                    ),
                    onClick = { dialog = "history" },
                )
                SpeakNavRow(
                    title = stringResource(Res.string.speak_tutorial),
                    subtitle = stringResource(Res.string.speak_tutorial_summary),
                    value = "",
                    onClick = { mainVm.navigator.navigate(SpeakTutorialRoute) },
                )
            }
            GkPageBottomSpace()
        }
    }

    when (dialog) {
        "readMode" -> SpeakChoiceDialog(
            title = stringResource(Res.string.speak_read_amount),
            options = listOf(
                stringResource(Res.string.speak_read_full),
                stringResource(Res.string.speak_read_sender_only),
            ),
            selectedIndex = readMode,
            onDismiss = { dialog = null },
            onPick = {
                readMode = it
                Prefs.setReadMode(context, it)
                dialog = null
            },
        )
        "maxLength" -> {
            val options = listOf(30, 60, 100, 200, 0)
            SpeakChoiceDialog(
                title = stringResource(Res.string.speak_max_length),
                options = options.map {
                    if (it == 0) stringResource(Res.string.speak_no_limit)
                    else stringResource(Res.string.speak_max_length_value, it.toString())
                },
                selectedIndex = options.indexOf(maxLength).coerceAtLeast(0),
                onDismiss = { dialog = null },
                onPick = {
                    maxLength = options[it]
                    Prefs.setMaxLength(context, maxLength)
                    dialog = null
                },
            )
        }
        "ignoreWords" -> SpeakIgnoreWordsDialog(
            initial = ignoreWords,
            onDismiss = { dialog = null },
            onSave = {
                ignoreWords = it
                Prefs.setIgnoreWords(context, it)
                dialog = null
            },
        )
        "history" -> SpeakHistoryDialog(
            onDismiss = {
                dialog = null
                historyCount = Prefs.history(context).size
            },
        )
        "quietTime" -> SpeakQuietTimeDialog(
            startMinute = quietStart,
            endMinute = quietEnd,
            onDismiss = { dialog = null },
            onSave = { start, end ->
                quietStart = start
                quietEnd = end
                Prefs.setQuietStart(context, start)
                Prefs.setQuietEnd(context, end)
                dialog = null
            },
        )
    }
}

@Composable
private fun SpeakSectionTitle(text: String, showTop: Boolean = true) {
    Text(
        text = text,
        modifier = Modifier.titleItemPadding(showTop = showTop),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun SpeakSettingsCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = itemHorizontalPadding),
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
    ) {
        Column { content() }
    }
}

@Composable
private fun SpeakNavRow(title: String, subtitle: String, value: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(itemVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (value.isNotEmpty()) {
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
        }
        Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 20.sp)
    }
}

@Composable
private fun SpeakSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(itemVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(itemHorizontalPadding))
        GkSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun formatSpeakMinute(minuteOfDay: Int): String =
    String.format(Locale.CHINA, "%02d:%02d", minuteOfDay / 60, minuteOfDay % 60)

private fun openTtsSettings(context: Context) {
    val candidates = listOf(
        Intent("com.android.settings.TTS_SETTINGS"),
        Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
        Intent(Settings.ACTION_SETTINGS),
    )
    for (intent in candidates) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        } catch (e: Exception) {
            // Try the next candidate.
        }
    }
}

/** 朗读历史：最近 24 小时简单列表，可单删或清空，只存本机。 */
@Composable
private fun SpeakHistoryDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var entries by remember {
        Prefs.pruneOldRecords(context)
        mutableStateOf(Prefs.history(context))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.speak_history), fontFamily = FontFamily.Serif) },
        text = {
            if (entries.isEmpty()) {
                Text(
                    stringResource(Res.string.speak_history_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    itemsIndexed(entries, key = { index, entry -> "${entry.id}-${entry.atMillis}-$index" }) { _, entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    listOf(entry.appLabel, entry.title)
                                        .filter { it.isNotBlank() }
                                        .joinToString(" · "),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                if (entry.body.isNotBlank()) {
                                    Text(
                                        entry.body,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    formatSpeakHistoryTime(entry.atMillis) +
                                        " · " + entry.result,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (entry.packageName.isNotBlank() &&
                                    entry.result.contains("勾选的不是这个应用") &&
                                    entry.packageName !in
                                    Prefs.selectedApps(context)
                                ) {
                                    TextButton(
                                        onClick = {
                                            Prefs.setAppSelected(
                                                context, entry.packageName, true,
                                            )
                                            SpeakState.onSelectedAppsChanged(context)
                                            entries = Prefs.history(context)
                                        },
                                    ) {
                                        Text(
                                            stringResource(
                                                Res.string.speak_history_tick_it,
                                            ),
                                        )
                                    }
                                    Text(
                                        stringResource(
                                            Res.string.speak_history_tick_note,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme
                                            .onSurfaceVariant,
                                    )
                                }
                            }
                            TextButton(
                                onClick = {
                                    Prefs.deleteHistoryEntry(context, entry)
                                    entries = Prefs.history(context)
                                },
                            ) {
                                Text(stringResource(Res.string.speak_history_delete))
                            }
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (entries.isNotEmpty()) {
                TextButton(
                    onClick = {
                        Prefs.clearHistory(context)
                        entries = emptyList()
                    },
                ) {
                    Text(stringResource(Res.string.speak_history_clear))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(Res.string.action_close))
            }
        },
    )
}

private fun formatSpeakHistoryTime(atMillis: Long): String =
    java.text.SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        .format(java.util.Date(atMillis))

@Composable
private fun SpeakChoiceDialog(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontFamily = FontFamily.Serif) },
        text = {
            Column {
                options.forEachIndexed { index, option ->
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clickable { onPick(index) }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(option, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        if (index == selectedIndex) {
                            Text(
                                stringResource(Res.string.speak_selected),
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = 13.sp,
                            )
                        }
                    }
                    if (index < options.lastIndex) HorizontalDivider()
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(Res.string.action_cancel))
            }
        },
    )
}

@Composable
private fun SpeakIgnoreWordsDialog(
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(Res.string.speak_ignore_words), fontFamily = FontFamily.Serif)
        },
        text = {
            Column {
                Text(
                    stringResource(Res.string.speak_ignore_words_hint),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = {
                        Text(stringResource(Res.string.speak_ignore_words_placeholder))
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text.trim()) }) {
                Text(stringResource(Res.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(Res.string.action_cancel))
            }
        },
    )
}

@Composable
private fun SpeakQuietTimeDialog(
    startMinute: Int,
    endMinute: Int,
    onDismiss: () -> Unit,
    onSave: (Int, Int) -> Unit,
) {
    var start by remember { mutableStateOf(startMinute) }
    var end by remember { mutableStateOf(endMinute) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.speak_quiet), fontFamily = FontFamily.Serif) },
        text = {
            Column {
                if (!Logic.quietWindowValid(start, end)) {
                    Text(
                        stringResource(Res.string.speak_quiet_window_invalid),
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(12.dp))
                }
                Text(
                    stringResource(Res.string.speak_quiet_start),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
                SpeakTimeStepper(minuteOfDay = start, onChange = { start = it })
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(Res.string.speak_quiet_end),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
                SpeakTimeStepper(minuteOfDay = end, onChange = { end = it })
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(start, end) }) {
                Text(stringResource(Res.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(Res.string.action_cancel))
            }
        },
    )
}

@Composable
private fun SpeakTimeStepper(minuteOfDay: Int, onChange: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(onClick = { onChange((minuteOfDay - 30 + 1440) % 1440) }) {
            Text(stringResource(Res.string.speak_time_earlier))
        }
        Text(formatSpeakMinute(minuteOfDay), fontSize = 20.sp)
        TextButton(onClick = { onChange((minuteOfDay + 30) % 1440) }) {
            Text(stringResource(Res.string.speak_time_later))
        }
    }
}

// ---- 使用教程 ----

@Composable
actual fun SpeakTutorialPage() {
    val context = LocalContext.current
    val host = LocalUiHost.current
    val mainVm = MainViewModel.requireCurrent()
    SpeakScaffold(stringResource(Res.string.speak_tutorial)) { contentPadding ->
        Column(
            Modifier.fillMaxSize().then(Modifier.glassBackdrop()).padding(contentPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = itemHorizontalPadding),
        ) {
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(Res.string.speak_tutorial_intro),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 16.sp,
                lineHeight = 24.sp,
            )
            Spacer(Modifier.height(20.dp))
            SpeakTutorialStep(
                number = "1",
                title = stringResource(Res.string.speak_tut1_title),
                body = stringResource(Res.string.speak_tut1_body),
                buttonText = stringResource(Res.string.speak_tut1_button),
                onButton = { openSpeakAppDetails(context) },
            )
            Text(
                stringResource(Res.string.speak_tutorial_wechat),
                fontSize = 16.sp,
                lineHeight = 25.sp,
            )
            Spacer(Modifier.height(16.dp))
            SpeakTutorialStep(
                number = "2",
                title = stringResource(Res.string.speak_tut2_title),
                body = stringResource(Res.string.speak_tut2_body),
                buttonText = stringResource(Res.string.speak_tut2_button),
                onButton = { host.openNotificationListenerSettings() },
            )
            SpeakTutorialStep(
                number = "3",
                title = stringResource(Res.string.speak_tut3_title),
                body = stringResource(Res.string.speak_tut3_body),
                buttonText = stringResource(Res.string.speak_tut3_button),
                onButton = { mainVm.navigator.navigate(SpeakAppsRoute) },
            )
            SpeakTutorialStep(
                number = "4",
                title = stringResource(Res.string.speak_tut4_title),
                body = stringResource(Res.string.speak_tut4_body),
                buttonText = stringResource(Res.string.speak_tut4_button),
                onButton = { mainVm.navigator.openHome(BottomNavItem.Speak.key) },
            )
            SpeakTutorialStep(
                number = "5",
                title = stringResource(Res.string.speak_tut5_title),
                body = stringResource(Res.string.speak_tut5_body),
                buttonText = null,
                onButton = null,
            )
            SpeakTutorialStep(
                number = "6",
                title = stringResource(Res.string.speak_tut6_title),
                body = stringResource(Res.string.speak_tut6_body),
                buttonText = null,
                onButton = null,
            )
            SpeakTutorialStep(
                number = "7",
                title = stringResource(Res.string.speak_tut7_title),
                body = stringResource(Res.string.speak_tut7_body),
                buttonText = null,
                onButton = null,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(Res.string.speak_tutorial_done),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 16.sp,
                lineHeight = 24.sp,
            )
            GkPageBottomSpace()
        }
    }
}

@Composable
private fun SpeakTutorialStep(
    number: String,
    title: String,
    body: String,
    buttonText: String?,
    onButton: (() -> Unit)?,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
    ) {
        Column(Modifier.fillMaxWidth().padding(itemVerticalPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(30.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        number,
                        color = MaterialTheme.colorScheme.onPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    title,
                    fontSize = 19.sp,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(body, fontSize = 16.sp, lineHeight = 25.sp)
            if (buttonText != null && onButton != null) {
                Spacer(Modifier.height(16.dp))
                Button(onClick = onButton, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                    Text(buttonText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
    Spacer(Modifier.height(16.dp))
}

private fun openSpeakAppDetails(context: Context) {
    try {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + context.packageName),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (e: Exception) {
        context.startActivity(
            Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** 保活引导里的朗读通知栏开关：原朗读设置那行搬到这里，逻辑不变。 */
@Composable
actual fun SpeakNotificationSwitchRow() {
    val context = LocalContext.current
    var notificationSwitch by remember {
        // 真状态：存的是开但权限没了，开关就显示关并修正存储；
        // 权限在但通知没贴上，刷新一次贴回去。
        val saved = Prefs.notificationSwitch(context)
        val truth = when {
            !saved -> false
            !NotificationSwitch.hasPermission(context) -> {
                Prefs.setNotificationSwitch(context, false)
                false
            }
            else -> {
                if (!NotificationSwitch.isActuallyShowing(context)) {
                    NotificationSwitch.refresh(context)
                }
                true
            }
        }
        mutableStateOf(truth)
    }
    val switchLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(switchLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationSwitch = Prefs.notificationSwitch(context) &&
                    NotificationSwitch.hasPermission(context)
            }
        }
        switchLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { switchLifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationSwitch = granted
        Prefs.setNotificationSwitch(context, granted)
        if (granted) {
            NotificationSwitch.refresh(context)
        } else {
            Toast.makeText(
                context,
                Res.string.speak_notification_switch_no_permission.getSync(),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
    SpeakSwitchRow(
        title = stringResource(Res.string.speak_notification_switch),
        subtitle = stringResource(Res.string.speak_notification_switch_summary),
        checked = notificationSwitch,
        onCheckedChange = { wantOn ->
            if (!wantOn) {
                notificationSwitch = false
                Prefs.setNotificationSwitch(context, false)
                NotificationSwitch.refresh(context)
            } else if (NotificationSwitch.hasPermission(context)) {
                notificationSwitch = true
                Prefs.setNotificationSwitch(context, true)
                NotificationSwitch.refresh(context)
            } else {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
    )
}
