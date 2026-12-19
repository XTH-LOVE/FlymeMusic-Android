package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.ListenProgress
import com.xthlove.flymemusic.data.PodcastApi
import com.xthlove.flymemusic.data.naturalCompare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播客/有声书纯逻辑：时长/时间戳解析、简介章节识别、自然序、断点。 */
class PodcastLogicTest {

    @Test
    fun durationFormats() {
        assertEquals(3_600_000L, PodcastApi.parseDurationMs("3600"))
        assertEquals(754_000L, PodcastApi.parseDurationMs("12:34"))
        assertEquals(3_754_000L, PodcastApi.parseDurationMs("1:02:34"))
        assertEquals(0L, PodcastApi.parseDurationMs(""))
        assertEquals(0L, PodcastApi.parseDurationMs("abc"))
    }

    @Test
    fun timestampFormats() {
        assertEquals(754_000L, PodcastApi.parseTimestampMs("12:34"))
        assertEquals(3_754_000L, PodcastApi.parseTimestampMs("01:02:34"))
        assertEquals(-1L, PodcastApi.parseTimestampMs("12:99"))
        assertEquals(-1L, PodcastApi.parseTimestampMs("中午"))
    }

    @Test
    fun chaptersFromDescriptionNeedsThreeLines() {
        val desc = """
            本期聊聊音乐。
            00:00 开场
            03:20 第一部分
            12:45 第二部分
            30:00 结尾
        """.trimIndent()
        val chapters = PodcastApi.chaptersFromDescription(desc)
        assertEquals(4, chapters.size)
        assertEquals("开场", chapters[0].title)
        assertEquals(200_000L, chapters[1].startMs)
        // 只有两行时间戳不认作章节表
        assertTrue(
            PodcastApi.chaptersFromDescription("00:00 开场\n03:20 正文")
                .isEmpty(),
        )
        // 没有时间戳就没有章节，不编造
        assertTrue(PodcastApi.chaptersFromDescription("纯文字简介").isEmpty())
    }

    @Test
    fun naturalOrderForAudiobookFiles() {
        val sorted = listOf("第10集", "第2集", "第1集", "第20集")
            .sortedWith { a, b -> naturalCompare(a, b) }
        assertEquals(listOf("第1集", "第2集", "第10集", "第20集"), sorted)
    }

    @Test
    fun resumePointRules() {
        // 听完从头
        assertEquals(
            0L,
            ListenProgress(3_600_000, 3_600_000, true, 0).resumeMs,
        )
        // 刚开头从头
        assertEquals(0L, ListenProgress(2_000, 3_600_000, false, 0).resumeMs)
        // 太靠尾从头
        assertEquals(
            0L,
            ListenProgress(3_595_000, 3_600_000, false, 0).resumeMs,
        )
        // 正常断点续播
        assertEquals(
            1_800_000L,
            ListenProgress(1_800_000, 3_600_000, false, 0).resumeMs,
        )
    }
}
