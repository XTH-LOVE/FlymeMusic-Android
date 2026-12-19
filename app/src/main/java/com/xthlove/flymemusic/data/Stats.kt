package com.xthlove.flymemusic.data

import java.util.Calendar

/**
 * 统计聚合。
 *
 * 聆听时长口径（0.3.0 起）：PlayEvent.durationMs = 这次播放实际听的
 * 毫秒数，由 PlayerController 按真实播放时间记账（暂停/缓冲不计，
 * 3 秒切歌只记约 3 秒，不再记整首曲长）；播放中周期性回写、切歌/
 * 暂停时定稿（见 Store.updateEventListenedMs）。单曲循环每播完一遍
 * 记一条新事件；手动重播同一首也记新事件。
 *
 * 旧数据兼容：0.3.0 之前落盘的事件 durationMs 是整首曲长（估算值），
 * 无法事后还原真实聆听，聚合时按原值计入——历史总量因此偏高，
 * 升级后新增部分为真实值，口径在升级点切换、不回溯修正。事件的
 * 播放次数口径不变（每次开始播放记一条，含快速切歌）。
 *
 * 榜单口径（第二轮）：按真实聆听时长权重排序（听得久的排前面），
 * 次数只作并列时的次序与展示；3 秒切走的歌刷再多次也不会霸榜。
 */
object Stats {

    /** Store 播放事件保留上限；达到即说明更早记录已被截断，页面须明示。 */
    const val EVENT_CAP = 5000

    fun eventsTruncated(events: List<PlayEvent>): Boolean =
        events.size >= EVENT_CAP

    /** 一条事件计入聆听总量的毫秒数（真实聆听；旧事件为曲长估算）。 */
    fun listenedMs(event: PlayEvent): Long = event.durationMs.coerceAtLeast(0)

    /** 一批事件的聆听总毫秒。 */
    fun totalListenedMs(events: List<PlayEvent>): Long =
        events.sumOf { listenedMs(it) }

    private fun startOfDay(ts: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = ts
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    /** 最近 n 天（含今天）每天的聆听毫秒，旧→新。按本地日历日分桶（夏令时安全）。 */
    fun dailyMs(events: List<PlayEvent>, days: Int): List<Long> {
        if (days <= 0) return emptyList()
        val byDay = HashMap<Long, Long>()
        events.forEach { e ->
            val d = startOfDay(e.at)
            byDay[d] = (byDay[d] ?: 0L) + listenedMs(e)
        }
        val cal = Calendar.getInstance().apply {
            timeInMillis = startOfDay(System.currentTimeMillis())
            add(Calendar.DAY_OF_YEAR, -(days - 1))
        }
        return (0 until days).map {
            val v = byDay[cal.timeInMillis] ?: 0L
            cal.add(Calendar.DAY_OF_YEAR, 1)
            v
        }
    }

    fun weekMs(events: List<PlayEvent>): Long = dailyMs(events, 7).sum()

    fun prevWeekMs(events: List<PlayEvent>): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = startOfDay(System.currentTimeMillis())
            add(Calendar.DAY_OF_YEAR, -13)
        }
        val start = cal.timeInMillis
        cal.add(Calendar.DAY_OF_YEAR, 7)
        val end = cal.timeInMillis
        return events.filter { it.at in start until end }.sumOf { listenedMs(it) }
    }

    // ---------- 时间范围（周 / 月 / 年） ----------

    enum class Range(val label: String) { WEEK("本周"), MONTH("本月"), YEAR("今年") }

    /** [range] 对应的 [start, end) 本地时间窗；周为最近 7 天（含今天）。 */
    fun rangeWindow(range: Range, nowMs: Long = System.currentTimeMillis()): Pair<Long, Long> {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        return when (range) {
            Range.WEEK -> {
                cal.timeInMillis = startOfDay(nowMs)
                cal.add(Calendar.DAY_OF_YEAR, -6)
                val start = cal.timeInMillis
                cal.add(Calendar.DAY_OF_YEAR, 7)
                start to cal.timeInMillis
            }
            Range.MONTH -> {
                cal.set(Calendar.DAY_OF_MONTH, 1)
                cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
                val start = cal.timeInMillis
                cal.add(Calendar.MONTH, 1)
                start to cal.timeInMillis
            }
            Range.YEAR -> {
                val year = cal.get(Calendar.YEAR)
                yearWindow(year)
            }
        }
    }

    fun rangeEvents(
        events: List<PlayEvent>, range: Range,
        nowMs: Long = System.currentTimeMillis(),
    ): List<PlayEvent> {
        val (start, end) = rangeWindow(range, nowMs)
        return events.filter { it.at in start until end }
    }

    /** 某自然年的 [1月1日, 次年1月1日) 窗口（本地时区）。 */
    fun yearWindow(year: Int): Pair<Long, Long> {
        val cal = Calendar.getInstance().apply {
            clear(); set(year, 0, 1, 0, 0, 0)
        }
        val start = cal.timeInMillis
        cal.add(Calendar.YEAR, 1)
        return start to cal.timeInMillis
    }

    /** 真·按自然年过滤（上下界都卡，未来时间的事件不算进今年）。 */
    fun yearEvents(
        events: List<PlayEvent>,
        year: Int = Calendar.getInstance().get(Calendar.YEAR),
    ): List<PlayEvent> {
        val (start, end) = yearWindow(year)
        return events.filter { it.at in start until end }
    }

    /** 一个自然月的聚合（月视图柱状/列表用）。 */
    data class MonthBucket(
        val year: Int, val month: Int, // month 1-12
        val listenedMs: Long, val plays: Int,
    ) {
        val label: String get() = "${month}月"
    }

    /** 最近 [months] 个自然月（含本月）逐月聚合，旧→新，空月补零。 */
    fun monthlyBuckets(
        events: List<PlayEvent>, months: Int = 12,
        nowMs: Long = System.currentTimeMillis(),
    ): List<MonthBucket> {
        if (months <= 0) return emptyList()
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.MONTH, -(months - 1))
        }
        val starts = (0 until months).map {
            val s = cal.timeInMillis
            cal.add(Calendar.MONTH, 1)
            s to cal.timeInMillis
        }
        return starts.map { (start, end) ->
            val inMonth = events.filter { it.at in start until end }
            val c = Calendar.getInstance().apply { timeInMillis = start }
            MonthBucket(
                year = c.get(Calendar.YEAR),
                month = c.get(Calendar.MONTH) + 1,
                listenedMs = inMonth.sumOf { listenedMs(it) },
                plays = inMonth.size,
            )
        }
    }

    fun activeDays(events: List<PlayEvent>): Int =
        events.map { startOfDay(it.at) }.distinct().size

    // ---------- 时长权重榜单 ----------

    data class RankedArtist(val name: String, val count: Int, val listenedMs: Long)
    data class RankedSong(val event: PlayEvent, val count: Int, val listenedMs: Long)

    /** 歌手榜：真实聆听时长降序，次数次序。 */
    fun topArtistsWeighted(events: List<PlayEvent>, limit: Int = 5): List<RankedArtist> =
        events.groupBy { it.artist }
            .map { (name, list) ->
                RankedArtist(name, list.size, list.sumOf { listenedMs(it) })
            }
            .sortedWith(
                compareByDescending<RankedArtist> { it.listenedMs }
                    .thenByDescending { it.count },
            )
            .take(limit)

    /** 歌曲榜：真实聆听时长降序，次数次序。 */
    fun topSongsWeighted(events: List<PlayEvent>, limit: Int = 10): List<RankedSong> =
        events.groupBy { it.trackKey }
            .map { (_, list) ->
                RankedSong(list.first(), list.size, list.sumOf { listenedMs(it) })
            }
            .sortedWith(
                compareByDescending<RankedSong> { it.listenedMs }
                    .thenByDescending { it.count },
            )
            .take(limit)

    /** 兼容旧调用方：排序已改为时长权重，返回值仍是 (名, 次数)。 */
    fun topArtists(events: List<PlayEvent>, limit: Int = 5): List<Pair<String, Int>> =
        topArtistsWeighted(events, limit).map { it.name to it.count }

    fun topSongs(events: List<PlayEvent>, limit: Int = 10): List<Pair<PlayEvent, Int>> =
        topSongsWeighted(events, limit).map { it.event to it.count }

    // ---------- 快速切歌 ----------

    /**
     * 快速切歌占比（估算，无跳过标记只能推断；样本不足返回 null，
     * 绝不拿假数字喂 AI/页面）。
     *
     * 旧公式「上一首 durationMs>90 秒且相邻间隔<60 秒」在 durationMs
     * 改为真实聆听时长后恒不成立（真听了 90 秒，下一首至少 90 秒后
     * 才开始），占比被压成 0 还当事实喂模型。新口径按相邻转换判定：
     * - 分母：同一次聆听里发生的转换（下一首在 20 分钟内开始，
     *   且上一首有真实聆听记录）；
     * - 快速切歌：上一首真实聆听 ≤30 秒就切到下一首（下一首紧随
     *   其后开始）；或旧估算事件（durationMs 是整首曲长 >90 秒，
     *   下一首却在 60 秒内、且不到曲长一半时就开始）。
     */
    fun quickSkipRatio(events: List<PlayEvent>): Float? {
        if (events.size < 11) return null
        val sorted = events.sortedBy { it.at }
        var eligible = 0
        var quick = 0
        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]
            val gap = sorted[i].at - prev.at
            if (gap <= 0 || gap > 20 * 60_000L) continue
            val listened = listenedMs(prev)
            if (listened <= 0) continue
            eligible++
            val cutEarly = listened <= 30_000L && gap <= listened + 20_000L
            val legacyEstimate = listened > 90_000L &&
                gap < 60_000L && gap * 2 < listened
            if (cutEarly || legacyEstimate) quick++
        }
        return if (eligible >= 10) quick.toFloat() / eligible else null
    }

    /** 四时段播放次数占比：清晨 5-11 / 午后 11-18 / 夜晚 18-23 / 深夜 23-5。 */
    fun periodShares(events: List<PlayEvent>): List<Float> {
        if (events.isEmpty()) return List(4) { 0f }
        val counts = IntArray(4)
        val cal = Calendar.getInstance()
        events.forEach { e ->
            cal.timeInMillis = e.at
            counts[when (cal.get(Calendar.HOUR_OF_DAY)) {
                in 5..10 -> 0
                in 11..17 -> 1
                in 18..22 -> 2
                else -> 3
            }]++
        }
        return counts.map { it.toFloat() / events.size }
    }

    /**
     * 两套长图（统计报告 / 年度人格）共用的数据底座：一处算、
     * 两处画，口径不再各写一份漂移。渲染样式各自保留。
     */
    data class ReportData(
        val plays: Int,
        val totalMs: Long,
        val activeDays: Int,
        val distinctSongs: Int,
        val distinctArtists: Int,
        val topArtists: List<RankedArtist>,
        val topSongs: List<RankedSong>,
        val periodShares: List<Float>,
    )

    fun reportData(events: List<PlayEvent>, topLimit: Int = 5): ReportData =
        ReportData(
            plays = events.size,
            totalMs = totalListenedMs(events),
            activeDays = activeDays(events),
            distinctSongs = events.map { it.trackKey }.distinct().size,
            distinctArtists = events.map { it.artist }.distinct().size,
            topArtists = topArtistsWeighted(events, topLimit),
            topSongs = topSongsWeighted(events, topLimit),
            periodShares = periodShares(events),
        )

    fun hoursText(ms: Long): String = "%.1f".format(ms / 3_600_000.0)

    /** 时光机：随机抽一段旧时光（最早的播放日/最常听的歌）。 */
    fun timeMachine(events: List<PlayEvent>): String? {
        if (events.isEmpty()) return null
        val first = events.minBy { it.at }
        val top = topSongs(events, 1).firstOrNull()
        val cal = Calendar.getInstance().apply { timeInMillis = first.at }
        val date = "${cal.get(Calendar.YEAR)}年${cal.get(Calendar.MONTH) + 1}月${cal.get(Calendar.DAY_OF_MONTH)}日"
        return if (top != null && top.second > 1)
            "从 $date 开始，你已经听了 ${events.size} 次歌。最常回放的是《${top.first.name}》，一共 ${top.second} 次。"
        else
            "从 $date 开始，你已经听了 ${events.size} 次歌。第一首是《${first.name}》。"
    }
}
