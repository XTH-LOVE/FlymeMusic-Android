package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.player.ChorusDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 34 副歌识别回归测试：整段重复取第一次出现、标点差异不影响匹配、
 * 无重复返回 null（不假装识别）、单句钩子重复兜底、制作名单行不参与。
 */
class ChorusDetectorTest {

    private fun lines(vararg texts: String, startMs: Long = 0L, stepMs: Long = 4_000L) =
        texts.mapIndexed { i, t -> LyricLine(startMs + i * stepMs, t) }

    @Test
    fun repeatedBlockIsChorusFirstOccurrence() {
        val lyrics = lines(
            "清晨的风吹过街道", "我把故事藏进口袋",           // 主歌
            "就让我们一起飞翔", "越过山丘和海洋", "心跳和你同频共振", // 副歌 1
            "黄昏的云染红天边", "回忆在耳边轻轻响",           // 主歌 2
            "就让我们一起飞翔", "越过山丘和海洋", "心跳和你同频共振", // 副歌 2
            "夜色慢慢落下来",
        )
        val seg = ChorusDetector.detect(lyrics, durationMs = 60_000L)
        assertNotNull(seg)
        seg!!
        assertEquals(8_000L, seg.startMs)          // 第一次出现（第 3 行）
        assertEquals(20_000L, seg.endMs)           // 段后第一行时间
        assertEquals(2, seg.occurrences)
        assertEquals(3, seg.lines.size)
    }

    @Test
    fun punctuationAndCaseDifferencesStillMatch() {
        val lyrics = lines(
            "走过长长的巷子", "听见远方的钟声",
            "We will shine tonight!", "像星星一样发光。",
            "穿过拥挤的人群", "寻找你的身影",
            "we will shine tonight", "像星星一样发光",
            "天亮之前别回头",
        )
        val seg = ChorusDetector.detect(lyrics, durationMs = 60_000L)
        assertNotNull(seg)
        assertEquals(8_000L, seg!!.startMs)
        assertEquals(2, seg.occurrences)
    }

    @Test
    fun noRepetitionReturnsNull() {
        val lyrics = lines(
            "第一句完全不同", "第二句也不一样", "第三句继续走",
            "第四句换个说法", "第五句还在叙事", "第六句收尾了",
            "第七句意犹未尽", "第八句真的结束",
        )
        assertNull(ChorusDetector.detect(lyrics, durationMs = 60_000L))
    }

    @Test
    fun singleHookLineRepeatedThriceIsFallback() {
        val lyrics = lines(
            "月亮爬上山坡", "风儿吹动树梢",
            "爱你爱你爱你", "星星眨着眼睛",
            "河水流向远方", "爱你爱你爱你",
            "梦里花开满园", "爱你爱你爱你",
            "醒来阳光满窗",
        )
        val seg = ChorusDetector.detect(lyrics, durationMs = 60_000L)
        assertNotNull(seg)
        seg!!
        assertEquals(8_000L, seg.startMs)
        assertEquals(3, seg.occurrences)
        assertTrue(seg.endMs > seg.startMs)
    }

    @Test
    fun creditLinesDoNotParticipate() {
        val lyrics = lines(
            "作词：某人", "作曲：某人",
            "清晨的风吹过街道", "我把故事藏进口袋",
            "就让我们一起飞翔", "越过山丘和海洋",
            "黄昏的云染红天边", "回忆在耳边轻轻响",
            "就让我们一起飞翔", "越过山丘和海洋",
            "夜色慢慢落下来",
        )
        val seg = ChorusDetector.detect(lyrics, durationMs = 60_000L)
        assertNotNull(seg)
        // 制作名单被过滤后，副歌首次出现在原下标 4（16 秒）
        assertEquals(16_000L, seg!!.startMs)
    }

    @Test
    fun tooFewLinesReturnsNull() {
        assertNull(ChorusDetector.detect(lines("只有一句", "还有一句")))
        assertNull(ChorusDetector.detect(emptyList()))
    }
}
