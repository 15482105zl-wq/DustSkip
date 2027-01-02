package com.dustan.skipread.speak

import android.app.Application
import android.content.Context
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Persistence round-trips for the speak records that must
 * survive process death: suppression attempts, spoken-child
 * records (synchronous commit) and the known-selected-apps
 * observation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class PrefsTest {

    private val context: Context
        get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearPrefs() {
        Prefs.prefs(context).edit().clear().commit()
    }

    @Test
    fun suppressedAttemptsSurviveSaveLoadAndDelete() {
        val now = 1_800_000_000_000L
        val record = Logic.SuppressedAttemptRecord(
            processedId = "key1|100|7",
            notificationKey = "key1",
            reason = "勿扰模式",
            atMs = now,
            historyId = "h1",
            failureCount = 1,
            nextRetryAtMs = now + 120_000L,
        )
        assertTrue(Prefs.saveSuppressedAttempts(context, listOf(record)))
        // A fresh read (what a restarted process sees) returns
        // the record intact, backoff and history id included.
        assertEquals(listOf(record), Prefs.suppressedAttempts(context))
        // Synchronous delete on true speak: saving the empty
        // table leaves nothing to resurrect after restart.
        assertTrue(Prefs.saveSuppressedAttempts(context, emptyList()))
        assertEquals(
            emptyList<Logic.SuppressedAttemptRecord>(),
            Prefs.suppressedAttempts(context),
        )
        // Over-cap saves keep only the newest records.
        val many = (1..250).map { i ->
            record.copy(
                processedId = "key$i|100|1",
                notificationKey = "key$i",
                atMs = now + i,
            )
        }
        assertTrue(Prefs.saveSuppressedAttempts(context, many))
        val loaded = Prefs.suppressedAttempts(context)
        assertEquals(Logic.SUPPRESSED_ATTEMPT_CAP, loaded.size)
        assertEquals("key250", loaded.last().notificationKey)
    }

    @Test
    fun spokenChildRecordCommitsAndReadsBack() {
        val now = 1_800_000_000_000L
        val record = Logic.SpokenChildRecord(
            processedId = "child|100|7",
            childTimeMs = now - 60_000L,
            spokenAtMs = now,
        )
        // Commit reports success and the record is readable
        // immediately, with no async flush to wait for.
        assertTrue(
            Prefs.recordSpokenChild(context, "pkg|group", record, now),
        )
        assertEquals(
            listOf("pkg|group" to record),
            Prefs.spokenChildRecords(context, now),
        )
        // Expired records are pruned on read and the prune is
        // written back, so the next read stays empty.
        val later = now + Logic.SPOKEN_CHILD_RECORD_MAX_AGE_MS + 1L
        assertEquals(
            emptyList<Pair<String, Logic.SpokenChildRecord>>(),
            Prefs.spokenChildRecords(context, later),
        )
        assertEquals(
            "",
            Prefs.prefs(context)
                .getString("spoken_child_records", "") ?: "",
        )
    }

    @Test
    fun spokenChildConcurrentRecordsDoNotOverwrite() {
        val now = 1_800_000_000_000L
        val threads = 20
        val pool = Executors.newFixedThreadPool(threads)
        val done = CountDownLatch(threads)
        repeat(threads) { i ->
            pool.execute {
                Prefs.recordSpokenChild(
                    context, "pkg|group$i",
                    Logic.SpokenChildRecord(
                        "child$i|100|1", now - 1_000L, now,
                    ),
                    now,
                )
                // Interleaved reads prune under the same lock
                // and must not overwrite concurrent records.
                Prefs.spokenChildRecords(context, now)
                done.countDown()
            }
        }
        assertTrue(done.await(30, TimeUnit.SECONDS))
        pool.shutdown()
        assertEquals(
            threads,
            Prefs.spokenChildRecords(context, now).size,
        )
    }

    @Test
    fun knownSelectedAppsCommitsAndOverwrites() {
        assertEquals(null, Prefs.knownSelectedApps(context))
        assertTrue(
            Prefs.setKnownSelectedApps(
                context, setOf("com.example.a"),
            ),
        )
        assertEquals(
            setOf("com.example.a"),
            Prefs.knownSelectedApps(context),
        )
        // Writing the same value again still commits (a retry
        // after a failed write must really write), and a new
        // value replaces the old observation.
        assertTrue(
            Prefs.setKnownSelectedApps(
                context, setOf("com.example.a"),
            ),
        )
        assertTrue(
            Prefs.setKnownSelectedApps(
                context, setOf("com.example.a", "com.example.b"),
            ),
        )
        assertEquals(
            setOf("com.example.a", "com.example.b"),
            Prefs.knownSelectedApps(context),
        )
    }

    @Test
    fun smsIdentityCommitsIsolatedAndMigratesLegacy() {
        val now = System.currentTimeMillis()
        val isolated = context.getSharedPreferences(
            "dustskip_sms_identity", Context.MODE_PRIVATE,
        )
        isolated.edit().clear().commit()
        // Legacy record in the settings file still counts.
        Prefs.prefs(context).edit()
            .putString(
                "sms_identity_records",
                "111:${Logic.SMS_IDENTITY_SPOKEN}:$now",
            )
            .commit()
        assertTrue(
            Prefs.smsIdentityHas(
                context, 111, Logic.SMS_IDENTITY_SPOKEN, now,
            ),
        )
        // Marking commits synchronously into the isolated
        // file, migrates the legacy record with it, and
        // clears the legacy copy.
        assertTrue(
            Prefs.markSmsIdentity(
                context, 222, Logic.SMS_IDENTITY_ISLAND, now,
            ),
        )
        assertTrue(
            isolated.getString("sms_identity_records", "")
                .orEmpty().contains("222:"),
        )
        assertTrue(
            Prefs.smsIdentityHas(
                context, 111, Logic.SMS_IDENTITY_SPOKEN, now,
            ),
        )
        assertTrue(
            Prefs.smsIdentityHas(
                context, 222, Logic.SMS_IDENTITY_ISLAND, now,
            ),
        )
        assertEquals(
            null,
            Prefs.prefs(context)
                .getString("sms_identity_records", null),
        )
        isolated.edit().clear().commit()
    }
}
