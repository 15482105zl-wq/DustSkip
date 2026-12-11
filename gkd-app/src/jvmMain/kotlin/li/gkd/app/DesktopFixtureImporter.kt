package li.gkd.app

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import li.gkd.db.A11yEventLog
import li.gkd.db.ActionLog
import li.gkd.db.ActivityLog
import li.gkd.db.Db
import li.gkd.db.Snapshot

/** Explicit development import; fixture ids must be stable so reopening is idempotent. */
@Serializable
data class DesktopFixtures(
    val actionLogs: List<ActionLog> = emptyList(),
    val activityLogs: List<ActivityLog> = emptyList(),
    val eventLogs: List<A11yEventLog> = emptyList(),
    val snapshots: List<Snapshot> = emptyList(),
)

private val fixtureJson = Json { ignoreUnknownKeys = true }

suspend fun importDesktopFixtures(source: File, snapshotDirectory: File, marker: File) {
    if (marker.exists()) return
    val fixtures = fixtureJson.decodeFromString<DesktopFixtures>(source.readText())
    Db.withTransaction {
        if (fixtures.actionLogs.isNotEmpty())
            Db.actionLogDao.insert(*fixtures.actionLogs.toTypedArray())
        if (fixtures.activityLogs.isNotEmpty())
            Db.activityLogDao.insert(*fixtures.activityLogs.toTypedArray())
        if (fixtures.eventLogs.isNotEmpty()) Db.a11yEventLogDao.insert(fixtures.eventLogs)
        if (fixtures.snapshots.isNotEmpty())
            Db.snapshotDao.insert(*fixtures.snapshots.toTypedArray())
    }
    marker.writeText(source.canonicalPath)
}
