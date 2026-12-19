package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.CarVoiceCommand
import com.xthlove.flymemusic.data.CarVoiceParser
import com.xthlove.flymemusic.data.DownloadItem
import com.xthlove.flymemusic.data.DownloadStatus
import com.xthlove.flymemusic.data.HeatmapStats
import com.xthlove.flymemusic.data.OfflineSync
import com.xthlove.flymemusic.data.PinHasher
import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** 车载语音/热力图/离线预估/PIN 纯逻辑测试。 */
class CarPrivacyLogicTest {

    @Test
    fun voiceControlCommands() {
        assertEquals(CarVoiceCommand.Next, CarVoiceParser.parse("下一首"))
        assertEquals(CarVoiceCommand.Next, CarVoiceParser.parse("播放下一首"))
        assertEquals(CarVoiceCommand.Previous, CarVoiceParser.parse("上一首"))
        assertEquals(CarVoiceCommand.Pause, CarVoiceParser.parse("暂停"))
        assertEquals(CarVoiceCommand.Resume, CarVoiceParser.parse("继续播放"))
        assertEquals(CarVoiceCommand.Favorite, CarVoiceParser.parse("收藏这首"))
        assertEquals(
            CarVoiceCommand.Unfavorite,
            CarVoiceParser.parse("取消收藏"),
        )
        assertEquals(CarVoiceCommand.VolumeUp, CarVoiceParser.parse("大声点"))
        assertEquals(CarVoiceCommand.VolumeDown, CarVoiceParser.parse("小声点"))
    }

    @Test
    fun voicePlaySong() {
        assertEquals(
            CarVoiceCommand.PlaySong("江南"),
            CarVoiceParser.parse("播放江南"),
        )
        assertEquals(
            CarVoiceCommand.PlaySong("周杰伦 晴天"),
            CarVoiceParser.parse("我想听周杰伦的晴天"),
        )
        assertEquals(
            CarVoiceCommand.PlaySong("晴天"),
            CarVoiceParser.parse("放一首《晴天》"),
        )
        assertTrue(
            CarVoiceParser.parse("今天天气怎么样")
                is CarVoiceCommand.Unknown,
        )
    }

    private fun eventAt(
        year: Int, month: Int, day: Int, hour: Int, listenedMs: Long,
    ): PlayEvent {
        val cal = Calendar.getInstance().apply {
            clear(); set(year, month - 1, day, hour, 0, 0)
        }
        return PlayEvent(
            "netease:1", "歌", "歌手", "netease",
            cal.timeInMillis, listenedMs,
        )
    }

    @Test
    fun weekdayHourGrid() {
        // 2026-12-14 周一（行 0），2026-12-13 周日（行 6）
        val now = Calendar.getInstance().apply {
            clear(); set(2026, 11, 18, 12, 0, 0)
        }.timeInMillis
        val events = listOf(
            eventAt(2026, 12, 14, 20, 600_000),
            eventAt(2026, 12, 14, 20, 300_000),
            eventAt(2026, 12, 13, 9, 60_000),
            eventAt(2026, 1, 1, 20, 999_000), // 窗口外不计
        )
        val grid = HeatmapStats.weekdayHour(events, 12, now)
        assertEquals(900_000L, grid[0][20].listenedMs)
        assertEquals(2, grid[0][20].plays)
        assertEquals(60_000L, grid[6][9].listenedMs)
        val insights = HeatmapStats.insights(events, 12, now)
        assertEquals(0, insights.peakWeekday)
        assertEquals(20, insights.peakHour)
        assertEquals(3, insights.windowPlays)
    }

    @Test
    fun monthCalendarCells() {
        val now = Calendar.getInstance().apply {
            clear(); set(2026, 11, 18, 12, 0, 0)
        }.timeInMillis
        val events = listOf(
            eventAt(2026, 12, 1, 10, 120_000),
            eventAt(2026, 12, 18, 10, 60_000),
            eventAt(2026, 11, 30, 10, 60_000),
        )
        val cells = HeatmapStats.monthCalendar(events, 2026, 12, now)
        assertEquals(120_000L, cells.first { it.day == 1 }.listenedMs)
        assertTrue(cells.first { it.day == 18 }.isToday)
        assertTrue(cells.first { it.day == 31 }.isFuture)
        assertEquals(31, cells.count { it.day > 0 })
    }

    private fun track(id: String, durationMs: Long) = Track(
        id = id, name = "歌$id", artists = listOf("歌手"),
        album = "", source = "netease", durationMs = durationMs,
    )

    @Test
    fun offlineEstimate() {
        val done = track("1", 240_000)
        val queued = track("2", 240_000)
        val fresh = track("3", 240_000)
        val unknown = track("4", 0)
        val items = listOf(
            DownloadItem(done, DownloadStatus.DONE, 320),
            DownloadItem(queued, DownloadStatus.QUEUED, 320),
        )
        val estimate = OfflineSync.estimate(
            listOf(done, queued, fresh, unknown), 320, items,
        )
        assertEquals(2, estimate.toDownload)
        assertEquals(1, estimate.alreadyDone)
        assertEquals(1, estimate.alreadyQueued)
        assertEquals(1, estimate.unknownDuration)
        assertEquals(240L * 320 * 1000 / 8 * 2, estimate.bytesPrivate)
        assertEquals(estimate.bytesPrivate * 2, estimate.bytesWithPublicCopy)
    }

    @Test
    fun pinHashVerify() {
        val stored = PinHasher.hash("2580")
        assertTrue(PinHasher.verify("2580", stored))
        assertFalse(PinHasher.verify("2581", stored))
        assertFalse(PinHasher.verify("2580", "garbage"))
        assertFalse(stored.contains("2580"))
        assertTrue(PinHasher.isValidPin("123456"))
        assertFalse(PinHasher.isValidPin("123"))
        assertFalse(PinHasher.isValidPin("12a4"))
    }
}
