package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.Stats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** 统计口径纯逻辑测试：时长权重榜单/快速切歌/按年/月聚合。 */
class StatsLogicTest {

    private fun event(
        key: String, artist: String, at: Long, listenedMs: Long,
    ) = PlayEvent(
        trackKey = key, name = "歌$key", artist = artist,
        source = "netease", at = at, durationMs = listenedMs,
    )

    private fun at(year: Int, month: Int, day: Int): Long =
        Calendar.getInstance().apply {
            clear(); set(year, month - 1, day, 12, 0, 0)
        }.timeInMillis

    @Test
    fun topSongsWeightedByListenedMsNotCount() {
        val base = at(2026, 6, 1)
        // A 切了 10 次每次 3 秒；B 完整听 2 次每次 4 分钟 → B 应排前面
        val events = (0 until 10).map {
            event("a", "歌手甲", base + it * 10_000L, 3_000)
        } + (0 until 2).map {
            event("b", "歌手乙", base + 200_000L + it * 300_000L, 240_000)
        }
        val top = Stats.topSongsWeighted(events, 2)
        assertEquals("b", top[0].event.trackKey)
        assertEquals(2, top[0].count)
        assertEquals(480_000L, top[0].listenedMs)
        assertEquals("a", top[1].event.trackKey)
    }

    @Test
    fun quickSkipRatioRealListened() {
        val base = at(2026, 6, 1)
        // 20 次转换：10 次听 10 秒就切，10 次听满 4 分钟
        val events = mutableListOf<PlayEvent>()
        var t = base
        repeat(10) {
            events += event("q$it", "甲", t, 10_000); t += 12_000
            events += event("f$it", "乙", t, 240_000); t += 245_000
        }
        events += event("last", "乙", t, 240_000)
        val ratio = Stats.quickSkipRatio(events)
        assertNotNull(ratio)
        assertTrue(ratio!! in 0.4f..0.6f)
    }

    @Test
    fun quickSkipRatioInsufficientSamples() {
        val base = at(2026, 6, 1)
        val events = (0 until 5).map {
            event("k$it", "甲", base + it * 12_000L, 10_000)
        }
        assertNull(Stats.quickSkipRatio(events))
    }

    @Test
    fun yearEventsBoundedBothSides() {
        val events = listOf(
            event("prev", "甲", at(2025, 12, 31), 60_000),
            event("cur", "甲", at(2026, 1, 1), 60_000),
            event("next", "甲", at(2027, 1, 1), 60_000),
        )
        val year = Stats.yearEvents(events, 2026)
        assertEquals(listOf("cur"), year.map { it.trackKey })
    }

    @Test
    fun monthlyBucketsFillEmptyMonths() {
        val now = at(2026, 6, 15)
        val events = listOf(
            event("a", "甲", at(2026, 6, 2), 120_000),
            event("b", "甲", at(2026, 4, 2), 60_000),
        )
        val buckets = Stats.monthlyBuckets(events, 3, now)
        assertEquals(3, buckets.size)
        assertEquals(4, buckets[0].month)
        assertEquals(60_000L, buckets[0].listenedMs)
        assertEquals(0L, buckets[1].listenedMs) // 5 月空月补零
        assertEquals(120_000L, buckets[2].listenedMs)
    }

    @Test
    fun rangeEventsWeekMonthYear() {
        val now = at(2026, 6, 15)
        val events = listOf(
            event("today", "甲", at(2026, 6, 15), 60_000),
            event("monthAgo", "甲", at(2026, 5, 20), 60_000),
            event("lastYear", "甲", at(2025, 6, 15), 60_000),
        )
        assertEquals(
            listOf("today"),
            Stats.rangeEvents(events, Stats.Range.WEEK, now).map { it.trackKey },
        )
        assertEquals(
            listOf("today"),
            Stats.rangeEvents(events, Stats.Range.MONTH, now).map { it.trackKey },
        )
        assertEquals(
            setOf("today", "monthAgo"),
            Stats.rangeEvents(events, Stats.Range.YEAR, now)
                .map { it.trackKey }.toSet(),
        )
    }
}
