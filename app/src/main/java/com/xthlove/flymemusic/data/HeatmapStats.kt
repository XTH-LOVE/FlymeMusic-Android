package com.xthlove.flymemusic.data

import java.util.Calendar

/**
 * 数据洞察热力图聚合（纯函数，口径与 [Stats] 一致）。
 *
 * 口径（页面同步明示，不造假）：
 * - 聆听时长 = PlayEvent.durationMs（真实聆听；0.3.0 前旧事件为
 *   整首曲长估算，沿用 Stats.listenedMs 同一口径）；
 * - 事件按「开始播放时刻 at」的本地时区落格：跨小时/跨天的长播放
 *   整段记在开始那一格，不拆分（本机没有逐分钟心跳落盘，拆了是编）；
 * - 时段×星期：最近 [weeks] 周（含本周）事件，行=周一..周日，
 *   列=0..23 时；月历：指定自然月逐日，未来日期标 future 不涂色；
 * - 洞察卡只报可算出的事实（峰值格/最活跃星期/连续天数/夜听占比），
 *   样本太少时返回 null 字段，UI 显示「数据还不够」而不是编结论。
 */
object HeatmapStats {

    /** 一格：聆听毫秒 + 播放次数。 */
    data class Cell(val listenedMs: Long = 0, val plays: Int = 0)

    /**
     * 时段×星期热力：[7][24]，行 0=周一 … 6=周日，列=小时。
     * 只统计最近 [weeks] 周窗口内的事件（默认 12 周，避免远古
     * 数据把近期习惯冲淡；窗口外事件不计，页面标注窗口）。
     */
    fun weekdayHour(
        events: List<PlayEvent>,
        weeks: Int = 12,
        nowMs: Long = System.currentTimeMillis(),
    ): Array<Array<Cell>> {
        val grid = Array(7) { Array(24) { Cell() } }
        if (weeks <= 0) return grid
        val from = nowMs - weeks.toLong() * 7 * 24 * 3600_000L
        val cal = Calendar.getInstance()
        for (e in events) {
            if (e.at < from || e.at > nowMs) continue
            cal.timeInMillis = e.at
            // Calendar.DAY_OF_WEEK: 1=周日..7=周六 → 转周一为 0
            val row = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7
            val col = cal.get(Calendar.HOUR_OF_DAY)
            val old = grid[row][col]
            grid[row][col] = Cell(
                old.listenedMs + Stats.listenedMs(e), old.plays + 1,
            )
        }
        return grid
    }

    /** 月历一天。day=0 为月初对齐占位（周一为首列）。 */
    data class DayCell(
        val day: Int,
        val listenedMs: Long = 0,
        val plays: Int = 0,
        val isToday: Boolean = false,
        val isFuture: Boolean = false,
    )

    /**
     * 指定自然月的月历格（周一首列，含月初占位，尾部不补齐——
     * UI 按 7 列流式排布）。[month] 1–12。
     */
    fun monthCalendar(
        events: List<PlayEvent>,
        year: Int,
        month: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): List<DayCell> {
        val cal = Calendar.getInstance().apply {
            clear(); set(year, month - 1, 1, 0, 0, 0)
        }
        val monthStart = cal.timeInMillis
        val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        cal.add(Calendar.MONTH, 1)
        val monthEnd = cal.timeInMillis
        // 1 号是周几（周一=0），前面垫占位格
        val firstCal = Calendar.getInstance().apply { timeInMillis = monthStart }
        val leading = (firstCal.get(Calendar.DAY_OF_WEEK) + 5) % 7

        val byDay = HashMap<Int, Cell>()
        val eventCal = Calendar.getInstance()
        for (e in events) {
            if (e.at < monthStart || e.at >= monthEnd) continue
            eventCal.timeInMillis = e.at
            val d = eventCal.get(Calendar.DAY_OF_MONTH)
            val old = byDay[d] ?: Cell()
            byDay[d] = Cell(old.listenedMs + Stats.listenedMs(e), old.plays + 1)
        }
        val todayCal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val isCurrentMonth = todayCal.get(Calendar.YEAR) == year &&
            todayCal.get(Calendar.MONTH) + 1 == month
        val today = todayCal.get(Calendar.DAY_OF_MONTH)

        val out = ArrayList<DayCell>(leading + daysInMonth)
        repeat(leading) { out += DayCell(day = 0) }
        for (d in 1..daysInMonth) {
            val cell = byDay[d] ?: Cell()
            out += DayCell(
                day = d,
                listenedMs = cell.listenedMs,
                plays = cell.plays,
                isToday = isCurrentMonth && d == today,
                isFuture = isCurrentMonth && d > today ||
                    monthStart > nowMs,
            )
        }
        return out
    }

    /** 洞察卡事实集；算不出的为 null/空，UI 如实显示缺数据。 */
    data class Insights(
        /** 最近窗口总聆听毫秒与播放次数。 */
        val windowMs: Long,
        val windowPlays: Int,
        /** 峰值格：星期（0=周一）+ 小时 + 该格毫秒；无数据 null。 */
        val peakWeekday: Int?,
        val peakHour: Int?,
        val peakMs: Long,
        /** 最活跃星期（0=周一）与其次均时长；无数据 null。 */
        val busiestWeekday: Int?,
        /** 夜听（23–5 点开始）时长占比 0..1；无数据 null。 */
        val nightShare: Float?,
        /** 含今天/昨天的连续听歌天数（今天还没听不打断昨天起的连）。 */
        val currentStreakDays: Int,
        /** 历史最长连续听歌天数。 */
        val longestStreakDays: Int,
        /** 窗口内活跃天数。 */
        val activeDaysInWindow: Int,
    )

    fun insights(
        events: List<PlayEvent>,
        weeks: Int = 12,
        nowMs: Long = System.currentTimeMillis(),
    ): Insights {
        val from = nowMs - weeks.coerceAtLeast(1).toLong() * 7 * 24 * 3600_000L
        val window = events.filter { it.at in from..nowMs }
        val grid = weekdayHour(events, weeks, nowMs)

        var peakRow: Int? = null
        var peakCol: Int? = null
        var peakMs = 0L
        val weekdayMs = LongArray(7)
        for (r in 0..6) {
            for (col in 0..23) {
                val ms = grid[r][col].listenedMs
                weekdayMs[r] += ms
                if (ms > peakMs) {
                    peakMs = ms; peakRow = r; peakCol = col
                }
            }
        }
        val busiest = if (weekdayMs.max() > 0) {
            weekdayMs.indices.maxByOrNull { weekdayMs[it] }
        } else {
            null
        }

        val windowMs = window.sumOf { Stats.listenedMs(it) }
        val nightShare = if (windowMs > 0) {
            val cal = Calendar.getInstance()
            val nightMs = window.filter { e ->
                cal.timeInMillis = e.at
                val h = cal.get(Calendar.HOUR_OF_DAY)
                h >= 23 || h < 5
            }.sumOf { Stats.listenedMs(it) }
            (nightMs.toFloat() / windowMs).coerceIn(0f, 1f)
        } else {
            null
        }

        // 连续天数：按本地日历日集合算（全量历史，不限窗口）
        val daySet = HashSet<Long>()
        val cal = Calendar.getInstance()
        for (e in events) {
            cal.timeInMillis = e.at
            cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
            daySet += cal.timeInMillis
        }
        fun dayStart(offsetDays: Int): Long {
            val c = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_YEAR, offsetDays)
            }
            return c.timeInMillis
        }
        var streak = 0
        // 今天还没听时从昨天起数，不把连听误报成 0
        var offset = if (dayStart(0) in daySet) 0 else -1
        while (true) {
            // 逐日往前走日历（夏令时安全），不用固定 86400 秒减
            if (dayStart(offset) in daySet) {
                streak++; offset--
            } else {
                break
            }
        }
        var longest = 0
        if (daySet.isNotEmpty()) {
            val sorted = daySet.sorted()
            var run = 1
            longest = 1
            val c = Calendar.getInstance()
            for (i in 1 until sorted.size) {
                c.timeInMillis = sorted[i - 1]
                c.add(Calendar.DAY_OF_YEAR, 1)
                run = if (c.timeInMillis == sorted[i]) run + 1 else 1
                if (run > longest) longest = run
            }
        }
        val windowDays = HashSet<Long>()
        for (e in window) {
            cal.timeInMillis = e.at
            cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
            windowDays += cal.timeInMillis
        }

        return Insights(
            windowMs = windowMs,
            windowPlays = window.size,
            peakWeekday = peakRow,
            peakHour = peakCol,
            peakMs = peakMs,
            busiestWeekday = busiest,
            nightShare = nightShare,
            currentStreakDays = streak,
            longestStreakDays = longest,
            activeDaysInWindow = windowDays.size,
        )
    }
}
