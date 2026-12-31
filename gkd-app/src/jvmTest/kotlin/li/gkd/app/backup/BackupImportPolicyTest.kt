package li.gkd.app.backup

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Import judgement: an empty or foreign archive is not a backup,
 * missing sections are named instead of counted as restored, and
 * subscription items/files that do not pair up are dropped.
 */
class BackupImportPolicyTest {

    private fun contents(
        hasDatabase: Boolean = true,
        storeFilesPresent: Int = 6,
        hasSubscriptionDir: Boolean = true,
        subscriptionFileCount: Int = 1,
        hasSpeak: Boolean = true,
        hasCallDnd: Boolean = true,
        hasQuiet: Boolean = true,
        hasIsland: Boolean = true,
    ) =
        BackupContents(
            hasDatabase = hasDatabase,
            storeFilesPresent = storeFilesPresent,
            storeFilesExpected = 6,
            hasSubscriptionDir = hasSubscriptionDir,
            subscriptionFileCount = subscriptionFileCount,
            hasSpeak = hasSpeak,
            hasCallDnd = hasCallDnd,
            hasQuiet = hasQuiet,
            hasIsland = hasIsland,
        )

    @Test
    fun emptyArchiveIsNotRecognizable() {
        val empty =
            contents(
                hasDatabase = false,
                storeFilesPresent = 0,
                hasSubscriptionDir = false,
                subscriptionFileCount = 0,
                hasSpeak = false,
                hasCallDnd = false,
                hasQuiet = false,
                hasIsland = false,
            )
        assertFalse(empty.isRecognizable)
        assertFalse(empty.isComplete)
    }

    @Test
    fun completeBackupIsComplete() {
        val complete = contents()
        assertTrue(complete.isRecognizable)
        assertTrue(complete.isComplete)
        assertEquals(emptyList(), complete.missingCore)
        assertEquals(emptyList(), complete.missingExtras)
    }

    @Test
    fun oldBackupMissingExtrasIsPartialNotComplete() {
        val old =
            contents(
                hasSpeak = false,
                hasCallDnd = false,
                hasQuiet = false,
                hasIsland = false,
            )
        assertTrue(old.isRecognizable)
        assertFalse(old.isComplete)
        assertEquals(emptyList(), old.missingCore)
        assertEquals(
            listOf(
                BackupSection.Speak,
                BackupSection.CallDnd,
                BackupSection.Quiet,
                BackupSection.Island,
            ),
            old.missingExtras,
        )
    }

    @Test
    fun missingCorePartsAreNamed() {
        val partial =
            contents(
                hasDatabase = false,
                storeFilesPresent = 3,
                hasSubscriptionDir = false,
                subscriptionFileCount = 0,
            )
        assertFalse(partial.isComplete)
        assertEquals(
            listOf(
                BackupSection.Subscriptions,
                BackupSection.Settings,
                BackupSection.SubscriptionFiles,
            ),
            partial.missingCore,
        )
    }

    @Test
    fun emptyButPresentSectionsAreComplete() {
        // A user with no subscriptions exports an empty db.json
        // and an empty subscription directory; that is a complete
        // statement, not a missing section.
        val empty = contents(subscriptionFileCount = 0)
        assertTrue(empty.isComplete)
    }

    @Test
    fun reconciliationDropsUnpairedItemsAndFiles() {
        val result =
            reconcileBackupSubscriptions(
                databaseIds = listOf(1L, 2L, 3L),
                fileIds = listOf(2L, 3L, 4L),
            )
        assertEquals(setOf(2L, 3L), result.keptIds)
        assertEquals(setOf(1L), result.droppedItemIds)
        assertEquals(setOf(4L), result.orphanFileIds)
    }

    @Test
    fun reconciliationOfEmptyBackupKeepsNothing() {
        val result = reconcileBackupSubscriptions(emptyList(), emptyList())
        assertEquals(emptySet(), result.keptIds)
        assertEquals(emptySet(), result.droppedItemIds)
        assertEquals(emptySet(), result.orphanFileIds)
    }
}
