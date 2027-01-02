package li.gkd.app.ui

import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import li.gkd.app.resources.*
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString

class StringResourceTest {
    private lateinit var originalLocale: Locale

    @BeforeTest
    fun useChinese() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
    }

    @AfterTest
    fun restoreLocale() {
        Locale.setDefault(originalLocale)
    }

    @Test
    fun changingLocaleUpdatesBlockingSuspendingAndPluralReads() = runBlocking {
        val input = "50% %2\$s <button> & '\${name}'"
        for (locale in listOf(Locale.ENGLISH, Locale.FRENCH)) {
            Locale.setDefault(locale)
            assertEquals("Settings", getString(Res.string.settings_title))
            assertEquals("Settings", Res.string.settings_title.getSync())
            assertEquals(
                "A rule named “$input” already exists",
                getString(Res.string.rule_name_duplicate, input),
            )
            assertEquals("1 minute ago", getPluralString(Res.plurals.time_minutes_ago, 1, "1"))
            assertEquals("2 minutes ago", getPluralString(Res.plurals.time_minutes_ago, 2, "2"))
        }
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
        assertEquals("设置", getString(Res.string.settings_title))
        assertEquals("2分钟前", getPluralString(Res.plurals.time_minutes_ago, 2, "2"))
    }

    @Test
    fun blockingAndSuspendingReadsPreserveLiteralUserInput() = runBlocking {
        val input = "50% %2\$s <button> & '\${name}'"
        val expected = "已存在同名「$input」规则"
        assertEquals(expected, getString(Res.string.rule_name_duplicate, input))
        assertEquals(expected, Res.string.rule_name_duplicate.getSync(input))
    }

    // 开源应用弹窗长介绍逐字定稿：改文案先改这里对齐，
    // 中英文意思一致，源码按钮文案一并钉死。
    @Test
    fun openSourceAppLongDescriptionsVerbatim() = runBlocking {
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
        assertEquals(
            "本地 AI 输入法：九键、14 键、26 键，离线语音、手写、整句联想，" +
                "模型按需下载。安卓 9.0+。开源免费",
            getString(Res.string.open_source_app_dustora_desc),
        )
        assertEquals(
            "谷歌框架助手：检测谷歌三件套缺哪个、装得对不对，引导安装并自检；" +
                "华为鸿蒙有 GBox / GSpace。安卓 12 及以上。开源免费",
            getString(Res.string.open_source_app_dustgo_desc),
        )
        assertEquals(
            "通知朗读：来通知就念，只念勾选的应用，忙时不用看手机；记录只存本机。" +
                "安卓8.0+，需通知读取权限；与 DustSkip 朗读二选一。开源免费",
            getString(Res.string.open_source_app_dustspeak_desc),
        )
        assertEquals("查看源码", getString(Res.string.open_source_apps_source))
        Locale.setDefault(Locale.ENGLISH)
        assertEquals(
            "Local AI input method: 9-key, 14-key and 26-key layouts, " +
                "offline voice input, handwriting and whole-sentence " +
                "suggestions, models downloaded on demand. Android 9.0+. " +
                "Open source and free",
            getString(Res.string.open_source_app_dustora_desc),
        )
        assertEquals(
            "Google framework helper: checks which of the three Google " +
                "components is missing or installed incorrectly, guides " +
                "installation and self-checks; GBox / GSpace for Huawei " +
                "HarmonyOS. Android 12 and above. Open source and free",
            getString(Res.string.open_source_app_dustgo_desc),
        )
        assertEquals(
            "Notification reader: reads notifications aloud, only from " +
                "apps you pick, so you do not need to look at your phone " +
                "when busy; records stay on this device only. Android " +
                "8.0+, needs notification access; choose either this or " +
                "the DustSkip reader. Open source and free",
            getString(Res.string.open_source_app_dustspeak_desc),
        )
        assertEquals("View source", getString(Res.string.open_source_apps_source))
    }

    @Test
    fun migrationPreservesTrailingWhitespaceAndNewlines() = runBlocking {
        assertEquals("最近触发: ", getString(Res.string.action_log_recent_prefix))
        assertEquals("请输入应用规则\n", getString(Res.string.app_rule_input_hint))
    }
}
