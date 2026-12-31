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
import li.gkd.db.RuntimeRecordStore

object HomeDataSources {
    /**
     * 今日已通过次数：读每日汇总表（action_daily_count），
     * 不再数只保留 500 条的 action_log，一天超过 500 次不封顶。
     */
    fun observeTodayCount(): Flow<Loadable<Int>> =
        flow { while (true) { emit(LocalDate.now(ZoneId.systemDefault())); delay(60_000) } }
            .distinctUntilChanged()
            .flatMapLatest { today ->
                flow<Loadable<Int>> {
                    RuntimeRecordStore.ensureDailyCountsSeeded()
                    Db.actionDailyCountDao.observeSince(today.toString())
                        .map { rows ->
                            Loadable.Ready<Int>(
                                rows.firstOrNull { it.day == today.toString() }
                                    ?.count?.toInt() ?: 0,
                            )
                        }
                        .collect { emit(it) }
                }
            }
            .catch { emit(Loadable.Failure(it) as Loadable<Int>) }

    /** 近 7 天每天的跳过次数：每日汇总按本地日期对齐，最旧在前、今天在最后。 */
    fun observeLast7Days(): Flow<Loadable<List<Int>>> =
        flow { while (true) { emit(LocalDate.now(ZoneId.systemDefault())); delay(60_000) } }
            .distinctUntilChanged()
            .flatMapLatest { today ->
                val startDay = today.minusDays(6)
                flow<Loadable<List<Int>>> {
                    RuntimeRecordStore.ensureDailyCountsSeeded()
                    Db.actionDailyCountDao.observeSince(startDay.toString())
                        .map { rows ->
                            val byDay = rows.associate { it.day to it.count }
                            Loadable.Ready<List<Int>>(
                                (0..6).map { offset ->
                                    byDay[startDay.plusDays(offset.toLong()).toString()]
                                        ?.toInt() ?: 0
                                },
                            )
                        }
                        .collect { emit(it) }
                }
            }
            .catch { emit(Loadable.Failure(it) as Loadable<List<Int>>) }
}
