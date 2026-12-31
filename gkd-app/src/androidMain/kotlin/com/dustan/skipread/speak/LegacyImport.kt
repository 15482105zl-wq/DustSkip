package com.dustan.skipread.speak

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * One-time import of the old Voice Notify checked apps.
 *
 * Old storage: Room database `apps.db`, table `apps`
 * (`package`, `is_enabled`). Read it with plain SQLite, read-only,
 * no Room dependency. Records/history are not migrated.
 *
 * Isolation: every failure is swallowed here. If the old database
 * exists but cannot be read, [importFailed] is set so the reading
 * page can prompt the user to re-check apps; startup and the other
 * features are never affected.
 */
object LegacyImport {
    private const val PREFS = "dustskip_speak_legacy"
    private const val KEY_DONE = "import_done"
    private const val KEY_FAILED = "import_failed"
    private val lock = Any()

    @Volatile
    private var doneInProcess = false

    /** User dismissed the failure banner; do not show it again. */
    fun dismissFailure(context: Context) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_FAILED, false).apply()
        }
    }

    fun importFailed(context: Context): Boolean =
        try {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_FAILED, false)
        } catch (e: Exception) {
            false
        }

    fun importIfNeeded(context: Context) {
        if (doneInProcess) return
        synchronized(lock) { importIfNeededLocked(context) }
    }

    private fun importIfNeededLocked(context: Context) {
        try {
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_DONE, false)) {
                doneInProcess = true
                return
            }
            val dbFile: File = app.getDatabasePath("apps.db")
            if (!dbFile.exists()) {
                // Fresh install: nothing to import, not a failure.
                prefs.edit().putBoolean(KEY_DONE, true).apply()
                doneInProcess = true
                return
            }
            val packages = readCheckedPackages(dbFile)
            if (packages == null) {
                prefs.edit()
                    .putBoolean(KEY_DONE, true)
                    .putBoolean(KEY_FAILED, true)
                    .apply()
                return
            }
            if (packages.isNotEmpty()) {
                // Merge, never overwrite: apps ticked just now
                // (while the old database was being read) stay.
                Prefs.mergeSelectedApps(app, packages)
            }
            prefs.edit()
                .putBoolean(KEY_DONE, true)
                .putBoolean(KEY_FAILED, false)
                .apply()
            doneInProcess = true
        } catch (e: Exception) {
            // Migration must never affect startup or reading.
            try {
                context.applicationContext
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_DONE, true)
                    .putBoolean(KEY_FAILED, true)
                    .apply()
            } catch (_: Exception) {
                // Nothing else to do.
            }
        }
    }

    /** Checked package names, or null when the old database is unreadable. */
    private fun readCheckedPackages(dbFile: File): Set<String>? {
        var db: SQLiteDatabase? = null
        return try {
            db = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
            )
            val result = mutableSetOf<String>()
            db.rawQuery(
                "SELECT package FROM apps WHERE is_enabled != 0",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val pkg = cursor.getString(0)
                    if (!pkg.isNullOrBlank()) result += pkg
                }
            }
            result
        } catch (e: Exception) {
            null
        } finally {
            try {
                db?.close()
            } catch (_: Exception) {
                // Ignore.
            }
        }
    }
}
