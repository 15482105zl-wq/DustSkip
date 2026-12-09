package li.gkd.app.ui.home

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import li.gkd.app.state.Loadable
import li.gkd.db.ActionLog
import li.gkd.db.Db

data class LatestActionSnapshot(val record: ActionLog?)

object HomeDataSources {
    fun observeLatest(): Flow<Loadable<LatestActionSnapshot>> =
        Db.actionLogDao
            .queryLatest()
            .map<ActionLog?, Loadable<LatestActionSnapshot>> {
                Loadable.Ready(LatestActionSnapshot(it))
            }
            .catch { emit(Loadable.Failure(it)) }

    /** 今日已通过次数：action_log 按当天零点计数，ctime 是 epoch 毫秒。 */
    fun observeTodayCount(): Flow<Loadable<Int>> =
        Db.actionLogDao
            .countSince(startOfTodayMillis())
            .map<Int, Loadable<Int>> { Loadable.Ready(it) }
            .catch { emit(Loadable.Failure(it)) }
}

/** 当天零点（本地时区），epoch 毫秒。 */
private fun startOfTodayMillis(): Long {
    val zone = ZoneId.systemDefault()
    return LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
}
