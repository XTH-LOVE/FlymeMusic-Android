package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.SceneTogetherCode
import com.xthlove.flymemusic.data.SceneTogetherLink
import com.xthlove.flymemusic.data.SceneTogetherRoom
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.ui.sceneGuessScore
import com.xthlove.flymemusic.ui.sceneMemoryMonths
import com.xthlove.flymemusic.ui.sceneRunKeywords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** 场景组（10–15）纯逻辑测试：一起听编解码/推算、猜歌计分、回忆聚合、跑步关键词。 */
class SceneLogicTest {

    private fun track(id: String, durMs: Long = 180_000, source: String = "netease") =
        Track(id = id, name = "歌$id", artists = listOf("歌手$id"), album = "专辑",
            source = source, durationMs = durMs, coverUrl = "https://example.com/$id.jpg")

    // ---------- 一起听 ----------
    @Test
    fun togetherLinkRoundTrip() {
        val room = SceneTogetherRoom(
            tracks = listOf(track("1"), track("2"), track("3")),
            startIndex = 1, anchorAtMs = 1_700_000_000_000,
            positionMs = 42_000, playing = true, hostName = "房主",
        )
        val link = SceneTogetherLink.encode(room)
        assertTrue(link.startsWith("flymemusic://together?d="))
        val back = SceneTogetherLink.decode("来一起听：$link 好听")
        assertNotNull(back)
        assertEquals(3, back!!.tracks.size)
        assertEquals(1, back.startIndex)
        assertEquals(42_000L, back.positionMs)
        assertEquals("歌2", back.tracks[1].name)
        assertTrue(back.playing)
    }

    @Test
    fun togetherCodeRoundTrip() {
        val room = SceneTogetherRoom(
            tracks = listOf(track("123456"), track("789", source = "qq")),
            startIndex = 1, anchorAtMs = 1_700_000_000_000,
            positionMs = 30_000, playing = false, hostName = "小明",
            roomId = "ABC234", roomName = "夜听", syncSeq = 7,
        )
        val code = SceneTogetherCode.encode(room)
        val back = SceneTogetherCode.decode(code.lowercase().replace("-", " "))
        assertNotNull(back)
        assertEquals("ABC234", back!!.roomId)
        assertEquals(7, back.syncSeq)
        assertEquals("小明", back.hostName)
        assertEquals(2, back.tracks.size)
        assertEquals("123456", back.tracks[0].id)
        assertEquals("qq", back.tracks[1].source)
        assertEquals(false, back.playing)
        // 改一位应被校验和拦下（或解析失败）
        val tampered = code.dropLast(1) + if (code.last() == '0') '1' else '0'
        assertNull(SceneTogetherCode.decode(tampered))
    }

    @Test
    fun togetherDecodeRejectsGarbage() {
        assertNull(SceneTogetherLink.decode(""))
        assertNull(SceneTogetherLink.decode("flymemusic://together?d=abc"))
        assertNull(SceneTogetherLink.decode("不是链接"))
    }

    @Test
    fun togetherExpectedAdvancesAcrossTracks() {
        val room = SceneTogetherRoom(
            tracks = listOf(track("1", 60_000), track("2", 60_000), track("3", 60_000)),
            startIndex = 0, anchorAtMs = 1_000_000, positionMs = 50_000, playing = true,
        )
        // 锚点后 25 秒：第 1 首剩 10 秒 → 第 2 首 15 秒处
        assertEquals(1 to 15_000L, SceneTogetherLink.expectedAt(room, 1_025_000))
        // 锚点后 200 秒：队列已播完，停在末曲结尾
        assertEquals(2 to 60_000L, SceneTogetherLink.expectedAt(room, 1_200_000))
        // 暂停快照恒定
        val paused = room.copy(playing = false)
        assertEquals(0 to 50_000L, SceneTogetherLink.expectedAt(paused, 9_999_999))
    }

    @Test
    fun togetherExpectedStopsAtUnknownDuration() {
        val room = SceneTogetherRoom(
            tracks = listOf(track("1", 0), track("2", 60_000)),
            startIndex = 0, anchorAtMs = 1_000_000, positionMs = 5_000, playing = true,
        )
        val (index, pos) = SceneTogetherLink.expectedAt(room, 1_060_000)
        assertEquals(0, index)
        assertEquals(65_000L, pos)
    }

    // ---------- 猜歌计分 ----------
    @Test
    fun guessScoreRewardsShortSnippetSpeedAndStreak() {
        val slow = sceneGuessScore(snippetSec = 8, answerMs = 20_000, streakBefore = 0, replays = 0)
        val fast = sceneGuessScore(snippetSec = 3, answerMs = 2_000, streakBefore = 3, replays = 0)
        assertTrue(fast > slow)
        // 重听扣分但不低于下限
        assertTrue(sceneGuessScore(8, 20_000, 0, 2) < slow)
        assertTrue(sceneGuessScore(8, 60_000, 0, 99) >= 10)
    }

    // ---------- 回忆相册 ----------
    @Test
    fun memoryMonthsAggregatesByMonth() {
        fun at(year: Int, month: Int, day: Int): Long =
            Calendar.getInstance().apply {
                set(year, month - 1, day, 12, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        val events = listOf(
            PlayEvent("netease:1", "歌1", "歌手A", "netease", at(2026, 11, 3), 180_000),
            PlayEvent("netease:1", "歌1", "歌手A", "netease", at(2026, 11, 5), 180_000),
            PlayEvent("netease:2", "歌2", "歌手B", "netease", at(2026, 11, 5), 200_000),
            PlayEvent("netease:3", "歌3", "歌手A", "netease", at(2026, 12, 1), 100_000),
        )
        val months = sceneMemoryMonths(events, knownTracks = listOf(track("1")))
        assertEquals(2, months.size)
        // 新月份在前
        assertEquals(12, months[0].month)
        val nov = months[1]
        assertEquals(3, nov.playCount)
        assertEquals(2, nov.activeDays)
        assertEquals("歌手A", nov.topArtist)
        // 歌1 听了 2 次排第一，且还原为已知 Track（带封面）
        assertEquals("歌1", nov.tracks[0].first.name)
        assertEquals(2, nov.tracks[0].second)
        assertTrue(nov.tracks[0].first.coverUrl.isNotBlank())
        // 未知曲目用事件信息拼最小 Track，id 取自 trackKey
        assertEquals("2", nov.tracks[1].first.id)
    }

    // ---------- 跑步关键词 ----------
    @Test
    fun runKeywordsVaryByBpmBand() {
        assertTrue(sceneRunKeywords(130).isNotEmpty())
        assertTrue(sceneRunKeywords(170) != sceneRunKeywords(130))
        assertTrue(sceneRunKeywords(200).isNotEmpty())
    }
}
