package li.gkd.db

import androidx.room3.withWriteTransaction
import li.gkd.db.Db.database

/** Each write includes its retention step in the same database transaction. */
object RuntimeRecordStore {
    suspend fun writeVisits(records: List<AppLastVisit>, trim: Boolean) {
        database.withWriteTransaction {
            database.appLastVisitDao().insert(*records.toTypedArray())
            if (trim) database.appLastVisitDao().deleteKeepLatest()
        }
    }

    suspend fun writeActivities(records: List<ActivityLog>, trim: Boolean) {
        database.withWriteTransaction {
            database.activityLogDao().insert(*records.toTypedArray())
            if (trim) database.activityLogDao().deleteKeepLatest()
        }
    }

    suspend fun writeAction(record: ActionLog, trim: Boolean) {
        database.withWriteTransaction {
            // 回填必须在插入本条之前，否则回填已含本条再加一记两次。
            val daily0 = database.actionDailyCountDao()
            if (daily0.rowCount() == 0) {
                daily0.backfillFromActionLog()
                daily0.markSeeded()
            }
            database.actionLogDao().insert(record)
            val stats = database.ruleTriggerStatsDao()
            stats.insertIfAbsent(
                RuleTriggerStats(
                    record.subsId,
                    record.groupType,
                    record.groupKey,
                    record.appId,
                    0,
                    record.ctime,
                ),
            )
            stats.increment(
                record.subsId,
                record.groupType,
                record.groupKey,
                record.appId,
                record.ctime,
            )
            // 每日汇总与日志同事务：首次先从现存日志回填，
            // 之后增量加一；日志修剪到 500 条不影响计数。
            val daily = database.actionDailyCountDao()
            daily.insertDayIfAbsent(record.ctime)
            daily.incrementForCtime(record.ctime)
            if (trim) {
                database.actionLogDao().deleteKeepLatest()
                daily.pruneOld()
            }
        }
    }

    /** 首页读计数前确保汇总已回填（升级后还没新动作时也不报 0）。 */
    suspend fun ensureDailyCountsSeeded() {
        database.withWriteTransaction {
            val daily = database.actionDailyCountDao()
            if (daily.rowCount() == 0) {
                daily.backfillFromActionLog()
                daily.markSeeded()
            }
        }
    }

    /**
     * 清记录口径：日志与每日汇总一起清，seeded 标记保留，
     * 清完不会被回填复活；累计动作数（设置里）不在这里动。
     */
    suspend fun clearActionRecords() {
        database.withWriteTransaction {
            database.actionLogDao().deleteAll()
            val daily = database.actionDailyCountDao()
            daily.clearCountsKeepSeeded()
            daily.markSeeded()
        }
    }
}
