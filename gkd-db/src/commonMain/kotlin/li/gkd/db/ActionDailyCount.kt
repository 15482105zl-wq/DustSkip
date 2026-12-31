package li.gkd.db

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * 每日跳过次数汇总（本地日期 yyyy-MM-dd 一行）。
 * action_log 只保留最近 500 条作记录列表，今日计数与近 7 天图
 * 不能再数它——一天跳超过 500 次就封顶假计数。汇总独立于
 * 日志保留与订阅删除，只增不减（旧日期定期修剪）。
 */
@Serializable
@Entity(tableName = "action_daily_count")
data class ActionDailyCount(
    @PrimaryKey @ColumnInfo(name = "day") val day: String,
    @ColumnInfo(name = "count") val count: Long,
)

@Dao
interface ActionDailyCountDao {
    @Query("SELECT * FROM action_daily_count WHERE day >= :startDay ORDER BY day")
    fun observeSince(startDay: String): Flow<List<ActionDailyCount>>

    @Query("SELECT COUNT(*) FROM action_daily_count")
    suspend fun rowCount(): Int

    /** 按动作时刻的本地日期加一（日期换算交给 SQLite localtime）。 */
    // 不用 UPSERT：安卓 8/8.1 的 SQLite 不支持 ON CONFLICT DO UPDATE。
    @Query(
        """
        INSERT OR IGNORE INTO action_daily_count(day, count)
        VALUES (date(:ctime / 1000, 'unixepoch', 'localtime'), 0)
        """,
    )
    suspend fun insertDayIfAbsent(ctime: Long)

    @Query(
        """
        UPDATE action_daily_count SET count = count + 1
        WHERE day = date(:ctime / 1000, 'unixepoch', 'localtime')
        """,
    )
    suspend fun incrementForCtime(ctime: Long)

    /**
     * 首次启用汇总时从现存 action_log 回填（最多那 500 条，
     * 更早的已被日志保留删掉、无从恢复）。只在汇总表为空时
     * 由调用方在写事务里执行一次，之后靠增量维护。
     */
    @Query(
        """
        INSERT OR IGNORE INTO action_daily_count(day, count)
        SELECT date(ctime / 1000, 'unixepoch', 'localtime'), COUNT(*)
        FROM action_log
        GROUP BY 1
        """,
    )
    suspend fun backfillFromActionLog()

    /** 只留最近约 400 天，汇总表不无限长。 */
    @Query(
        "DELETE FROM action_daily_count WHERE day < date('now', 'localtime', '-400 days')",
    )
    suspend fun pruneOld()
}
