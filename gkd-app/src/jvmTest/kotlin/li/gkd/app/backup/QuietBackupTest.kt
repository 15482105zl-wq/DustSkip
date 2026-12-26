package li.gkd.app.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Carrier-quiet backup section (quiet.json): switch state and
 * original-permission records. Guards the restore principle that
 * a record already on the device is never overwritten by an
 * imported one, while a new device takes the imported record.
 */
class QuietBackupTest {

    private val vivo = "com.vivo.devicereg"
    private val unicom = "com.mobiletools.systemhelper"
    private val fineLocation = "android.permission.ACCESS_FINE_LOCATION"
    private val sendSms = "android.permission.SEND_SMS"

    @Test
    fun roundTripKeepsSwitchAndRecords() {
        val state = QuietBackup.State(
            enabled = true,
            records = mapOf(
                vivo to setOf(fineLocation, sendSms),
                unicom to emptySet(),
            ),
        )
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
    fun existingRecordIsNeverOverwritten() {
        val existing = mapOf(vivo to setOf(fineLocation))
        val incoming = mapOf(
            vivo to setOf(sendSms),
            unicom to setOf(sendSms),
        )
        val merged = QuietBackup.mergeRecords(existing, incoming)
        // The device's own record wins; the imported one only
        // fills packages that had no record yet.
        assertEquals(setOf(fineLocation), merged[vivo])
        assertEquals(setOf(sendSms), merged[unicom])
    }

    @Test
    fun newDeviceTakesImportedRecords() {
        val incoming = mapOf(vivo to setOf(fineLocation, sendSms))
        assertEquals(
            incoming,
            QuietBackup.mergeRecords(emptyMap(), incoming),
        )
    }

    @Test
    fun unknownPackagesAndPermissionsAreDropped() {
        val text = """
            {"version":1,"enabled":true,"records":{
              "com.example.unknown":["$sendSms"],
              "$vivo":["$sendSms","android.permission.CAMERA",42]
            }}
        """.trimIndent()
        val decoded = QuietBackup.decode(text)
        assertTrue(decoded!!.corrected)
        assertTrue(decoded.state.enabled)
        assertEquals(
            mapOf(vivo to setOf(sendSms)),
            decoded.state.records,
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
