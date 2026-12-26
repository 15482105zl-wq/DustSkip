package li.gkd.app.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun oldBackupWithoutQuietSectionIsSkipped() {
        // Old backups have no quiet.json: BackupManager leaves the
        // section result null, which is neither partial nor failed.
        val result = BackupImportResult(skippedConfigs = 0)
        assertNull(result.quietResult)
        assertFalse(result.hasPartialFailure)
    }
}
