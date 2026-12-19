package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.challengeBadges
import com.xthlove.flymemusic.data.dailyPickIndex
import com.xthlove.flymemusic.data.longestStreakOf
import com.xthlove.flymemusic.data.streakOf
import com.xthlove.flymemusic.data.todayListenedMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** 第五批纯逻辑：打卡连续天数 / 每日题种子 / 徽章推导 / 今日聆听。 */
class Batch5LogicTest {

    @Test
    fun streakCountsFromTodayOrYesterday() {
        val today = 20_000L
        assertEquals(3, streakOf(setOf(today, today - 1, today - 2), today))
        // 今天还没打卡：从昨天往回数，连续不断
        assertEquals(2, streakOf(setOf(today - 1, today - 2), today))
        // 断了一天：归零
        assertEquals(0, streakOf(setOf(today - 2, today - 3), today))
        assertEquals(0, streakOf(emptySet(), today))
        // 中间断档只数最近一段
        assertEquals(1, streakOf(setOf(today, today - 2, today - 3), today))
    }

    @Test
    fun longestStreakFindsBestRun() {
        assertEquals(4, longestStreakOf(setOf(1, 2, 3, 4, 6, 7, 10)))
        assertEquals(1, longestStreakOf(setOf(5)))
        assertEquals(0, longestStreakOf(emptySet()))
    }

    @Test
    fun dailyPickIsStableWithinDayAndInRange() {
        val day = LocalDate.of(2026, 12, 18).toEpochDay()
        val first = dailyPickIndex(day, 20)
        assertEquals(first, dailyPickIndex(day, 20))
        assertTrue(first in 0 until 20)
        assertEquals(-1, dailyPickIndex(day, 0))
        // 不同日期大概率换题（20 首池，连续 30 天不应全同）
        val picks = (0 until 30).map { dailyPickIndex(day + it, 20) }.toSet()
        assertTrue(picks.size > 5)
    }

    @Test
    fun badgesDeriveFromRealNumbersOnly() {
        val none = challengeBadges(
            checkinStreak = 0, checkinTotal = 0, listeningStreak = 0,
            totalListenedMs = 0, totalPlays = 0,
            guessCorrect = 0, guessTotal = 0, posterMade = 0,
        )
        assertTrue(none.none { it.unlocked })

        val some = challengeBadges(
            checkinStreak = 7, checkinTotal = 9, listeningStreak = 3,
            totalListenedMs = 11 * 3_600_000L, totalPlays = 120,
            guessCorrect = 12, guessTotal = 20, posterMade = 1,
        )
        val byId = some.associateBy { it.id }
        assertTrue(byId.getValue("checkin-7").unlocked)
        assertFalse(byId.getValue("checkin-30").unlocked)
        assertTrue(byId.getValue("hours-10").unlocked)
        assertFalse(byId.getValue("hours-100").unlocked)
        assertTrue(byId.getValue("plays-100").unlocked)
        assertTrue(byId.getValue("guess-10").unlocked)
        assertTrue(byId.getValue("poster-1").unlocked)
        assertFalse(byId.getValue("poster-10").unlocked)
    }

    @Test
    fun todayListenedOnlyCountsTodayEvents() {
        val zone = ZoneId.systemDefault()
        val todayNoon = LocalDate.now(zone).atTime(12, 0)
            .atZone(zone).toInstant().toEpochMilli()
        val yesterdayNoon = todayNoon - 24 * 3_600_000L
        fun event(at: Long, listened: Long) = PlayEvent(
            trackKey = "netease:1", name = "歌", artist = "歌手",
            source = "netease", at = at, durationMs = listened,
        )
        val events = listOf(
            event(todayNoon, 300_000L),
            event(todayNoon + 60_000L, 240_000L),
            event(yesterdayNoon, 999_000L),
        )
        assertEquals(540_000L, todayListenedMs(events, todayNoon))
    }
}
