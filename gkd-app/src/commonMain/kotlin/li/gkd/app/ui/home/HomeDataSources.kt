package li.gkd.app.ui.home

import java.time.Instant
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

    /** 近 7 天每天的跳过次数：action_log 的 ctime 按本地日期分桶，最旧在前、今天在最后。 */
    fun observeLast7Days(): Flow<Loadable<List<Int>>> =
        flow { while (true) { emit(LocalDate.now(ZoneId.systemDefault())); delay(60_000) } }
            .distinctUntilChanged()
            .flatMapLatest { today ->
                val zone = ZoneId.systemDefault()
                val startDay = today.minusDays(6)
                val start = startDay.atStartOfDay(zone).toInstant().toEpochMilli()
                Db.actionLogDao.queryCtimesSince(start)
                    .map<List<Long>, Loadable<List<Int>>> { ctimes ->
                        val counts = MutableList(7) { 0 }
                        for (ctime in ctimes) {
                            val day =
                                Instant.ofEpochMilli(ctime).atZone(zone).toLocalDate()
                            val index = (day.toEpochDay() - startDay.toEpochDay()).toInt()
                            if (index in 0..6) counts[index]++
                        }
                        Loadable.Ready(counts)
                    }
            }
            .catch { emit(Loadable.Failure(it)) }
}

/** 当天零点（本地时区），epoch 毫秒。 */
private fun startOfTodayMillis(): Long {
    val zone = ZoneId.systemDefault()
    return LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
}
