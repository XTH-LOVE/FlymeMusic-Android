package com.xthlove.flymemusic.data

import java.util.Calendar

/** 统计聚合，口径：每次播放按曲目时长估算聆听时长（与网页版一致）。 */
object Stats {
    private fun startOfDay(ts: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = ts
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    /** 最近 n 天（含今天）每天的聆听毫秒，旧→新。 */
    fun dailyMs(events: List<PlayEvent>, days: Int): List<Long> {
        val today = startOfDay(System.currentTimeMillis())
        val dayMs = 86_400_000L
        return (days - 1 downTo 0).map { offset ->
            val start = today - offset * dayMs
            events.filter { it.at in start until start + dayMs }.sumOf { it.durationMs }
        }
    }

    fun weekMs(events: List<PlayEvent>): Long = dailyMs(events, 7).sum()
    fun prevWeekMs(events: List<PlayEvent>): Long {
        val today = startOfDay(System.currentTimeMillis())
        val dayMs = 86_400_000L
        val start = today - 13 * dayMs
        val end = today - 6 * dayMs
        return events.filter { it.at in start until end }.sumOf { it.durationMs }
    }

    fun yearEvents(events: List<PlayEvent>): List<PlayEvent> {
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val cal = Calendar.getInstance().apply {
            set(year, 0, 1, 0, 0, 0); set(Calendar.MILLISECOND, 0)
        }
        return events.filter { it.at >= cal.timeInMillis }
    }

    fun activeDays(events: List<PlayEvent>): Int =
        events.map { startOfDay(it.at) }.distinct().size

    fun topArtists(events: List<PlayEvent>, limit: Int = 5): List<Pair<String, Int>> =
        events.groupingBy { it.artist }.eachCount()
            .entries.sortedByDescending { it.value }.take(limit)
            .map { it.key to it.value }

    fun topSongs(events: List<PlayEvent>, limit: Int = 10): List<Pair<PlayEvent, Int>> =
        events.groupBy { it.trackKey }
            .map { (_, list) -> list.first() to list.size }
            .sortedByDescending { it.second }.take(limit)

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
