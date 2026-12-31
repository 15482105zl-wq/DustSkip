package li.gkd.app.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import com.dustan.skipread.quiet.QuietCustomEntry
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Carrier-quiet backup section (quiet.json): the switch only.
 * Original-permission records are never exported or imported, so
 * a restore can never bring another phone's record onto this
 * one; the first silence records this phone's real permissions.
 */
class QuietBackupTest {

    private val vivo = "com.vivo.devicereg"
    private val sendSms = "android.permission.SEND_SMS"

    @Test
    fun roundTripKeepsSwitchOn() {
        val state = QuietBackup.State(enabled = true)
        val decoded = QuietBackup.decode(QuietBackup.encode(state))
        assertEquals(state, decoded?.state)
        assertFalse(decoded!!.corrected)
    }

    @Test
    fun roundTripKeepsSwitchOff() {
        val state = QuietBackup.State(enabled = false)
        val decoded = QuietBackup.decode(QuietBackup.encode(state))
        assertEquals(state, decoded?.state)
        assertFalse(decoded!!.corrected)
    }

    @Test
    fun exportCarriesNoRecords() {
        val encoded = QuietBackup.encode(
            QuietBackup.State(enabled = true),
        )
        assertFalse(encoded.contains("records"))
        assertFalse(encoded.contains(vivo))
        assertFalse(encoded.contains(sendSms))
    }

    @Test
    fun legacyBackupRecordsAreIgnored() {
        // A 1.7.4 backup still carries records; it imports fine,
        // the switch is restored and the records are dropped, so
        // nothing from the other phone lands on this one.
        val text = """
            {"version":1,"enabled":true,"records":{
              "$vivo":["$sendSms"]
            }}
        """.trimIndent()
        val decoded = QuietBackup.decode(text)
        assertTrue(decoded!!.state.enabled)
        assertEquals(QuietBackup.State(enabled = true), decoded.state)
        assertFalse(decoded.corrected)
        // Even a malformed legacy records value is ignored.
        val malformed = QuietBackup.decode(
            """{"version":1,"enabled":false,"records":"junk"}""",
        )
        assertEquals(
            QuietBackup.State(enabled = false),
            malformed?.state,
        )
    }

    @Test
    fun unreadableSectionDecodesToNull() {
        assertNull(QuietBackup.decode("not json"))
        assertNull(QuietBackup.decode("""{"version":99,"enabled":true}"""))
        assertNull(QuietBackup.decode("""{"version":1}"""))
        assertNull(QuietBackup.decode("""{"version":1,"enabled":"yes"}"""))
    }

    @Test
    fun oldBackupWithoutQuietSectionIsReportedMissing() {
        // Old backups have no quiet.json: the section keeps its
        // current setting and is named as not restored, so the
        // import is partial instead of a plain success.
        val result =
            BackupImportResult(
                skippedConfigs = 0,
                missingExtras = listOf(BackupSection.Quiet),
            )
        assertNull(result.quietResult)
        assertTrue(result.hasPartialFailure)
    }

    @Test
    fun unknownKeysDecodeAsCorrected() {
        val decoded =
            QuietBackup.decode(
                """{"version":1,"enabled":true,"surprise":1}""",
            )
        assertEquals(QuietBackup.State(enabled = true), decoded?.state)
        assertTrue(decoded?.corrected == true)
        // Legacy records alone do not count as unknown.
        val legacy =
            QuietBackup.decode(
                """{"version":1,"enabled":true,"records":{"a":1}}""",
            )
        assertFalse(legacy?.corrected == true)
    }

    @Test
    fun customListAndSwitchesRoundTrip() {
        val state = QuietBackup.State(
            enabled = false,
            custom = listOf(
                QuietCustomEntry(
                    "com.example.data", "示例数据组件",
                    enabled = true, firstConfirmSeen = true,
                ),
                QuietCustomEntry("com.example.other", "另一个组件"),
            ),
        )
        val decoded = QuietBackup.decode(QuietBackup.encode(state))
        assertEquals(state, decoded?.state)
        assertFalse(decoded!!.corrected)
        // Records still never travel, even with a custom list.
        assertFalse(QuietBackup.encode(state).contains("records"))
    }

    @Test
    fun oldBackupWithoutCustomKeepsCurrentList() {
        // A backup made before user-added components existed has
        // no "custom" key: it decodes with custom null, which the
        // restore reads as keep this phone's list, not wipe it.
        val decoded = QuietBackup.decode(
            """{"version":1,"enabled":true}""",
        )
        assertEquals(true, decoded?.state?.enabled)
        assertNull(decoded?.state?.custom)
        assertFalse(decoded!!.corrected)
        // An explicit empty list is a real empty list.
        val empty = QuietBackup.decode(
            """{"version":1,"enabled":false,"custom":[]}""",
        )
        assertEquals(emptyList<QuietCustomEntry>(), empty?.state?.custom)
    }

    @Test
    fun invalidCustomEntriesAreDroppedAsCorrected() {
        val text = """
            {"version":1,"enabled":true,"custom":[
              {"package":"com.example.data","label":"示例","enabled":true},
              {"package":"com.vivo.devicereg","label":"preset"},
              {"package":"com.dustan.skipread","label":"own"},
              {"package":"moe.shizuku.privileged.api","label":"shizuku"},
              {"package":"bad name","label":"bad"},
              {"package":"com.example.data","label":"duplicate"},
              {"label":"no package"},
              "junk"
            ]}
        """.trimIndent()
        val decoded = QuietBackup.decode(text)
        assertEquals(
            listOf("com.example.data"),
            decoded?.state?.custom?.map { it.packageName },
        )
        assertEquals(true, decoded?.state?.custom?.first()?.enabled)
        assertTrue(decoded?.corrected == true)
    }
}
