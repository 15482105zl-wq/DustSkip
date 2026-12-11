package li.gkd.app.ui.home

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import li.gkd.app.state.Loadable
import li.gkd.db.Db

object HomeDataSources {
    /** 今日已通过次数：action_log 按当天零点计数，ctime 是 epoch 毫秒。 */
    fun observeTodayCount(): Flow<Loadable<Int>> =
        flow { while (true) { emit(startOfTodayMillis()); delay(60_000) } }
            .distinctUntilChanged()
            .flatMapLatest { start ->
                Db.actionLogDao.countSince(start)
                    .map<Int, Loadable<Int>> { Loadable.Ready(it) }
            }
            .catch { emit(Loadable.Failure(it)) }
}

/** 当天零点（本地时区），epoch 毫秒。 */
private fun startOfTodayMillis(): Long {
    val zone = ZoneId.systemDefault()
    return LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
}
