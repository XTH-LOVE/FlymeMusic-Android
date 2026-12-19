package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.StreamCandidate
import com.xthlove.flymemusic.data.StreamGuard
import com.xthlove.flymemusic.data.StreamProbe
import com.xthlove.flymemusic.data.StreamVerdict
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 试听防线判定（数据来自 2026-12-18 实测：周杰伦《搁浅》
 * Joox 320k 整曲 9,607,864 字节/240s、网易 320k 整曲
 * 10,801,965 字节/270s、Meting QQ 200 空 body）。
 */
class StreamGuardTest {

    private fun probe(total: Long, type: String = "audio/mpeg", status: Int = 206) =
        StreamProbe(status, total, type, "https://cdn.example.com/a.mp3")

    @Test
    fun fullSongBySizeAndBitrate() {
        val c = StreamCandidate(
            "https://hk.stream.music.joox.com/M800Z4E4267CE4DA9E.mp3",
            "GD·320k", declaredKbps = 320, declaredBytes = 9_607_864,
        )
        assertEquals(
            StreamVerdict.FULL,
            StreamGuard.classify(240_000, c, probe(9_607_864)).verdict,
        )
    }

    @Test
    fun oneMinuteTrialAt320kIsPreview() {
        // 60s × 320kbps ≈ 2.4MB，摊到 240s 整曲上远小于时长
        val c = StreamCandidate(
            "https://cdn.example.com/a.mp3", "LX·tx·320k", declaredKbps = 320,
        )
        assertEquals(
            StreamVerdict.PREVIEW,
            StreamGuard.classify(240_000, c, probe(2_400_000)).verdict,
        )
    }

    @Test
    fun trialMarkerAndPreviewQuality() {
        val marker = StreamCandidate(
            "https://p.scdn.co/mp3-preview/abc", "Go", declaredKbps = 128,
        )
        assertEquals(
            StreamVerdict.PREVIEW,
            StreamGuard.classify(240_000, marker, probe(960_000)).verdict,
        )
        val quality = StreamCandidate(
            "https://cdn.example.com/a.m4a", "Go·preview",
            qualityLabel = "preview",
        )
        assertEquals(
            StreamVerdict.PREVIEW,
            StreamGuard.classify(240_000, quality, probe(960_000)).verdict,
        )
    }

    @Test
    fun metingQqEmptyBodyIsInvalid() {
        val c = StreamCandidate(
            "https://api.qijieya.cn/meting/?server=tencent&type=url&id=x&br=320",
            "Meting·320k", declaredKbps = 320,
        )
        assertEquals(
            StreamVerdict.INVALID,
            StreamGuard.classify(
                240_000, c, probe(0, "text/html; charset=UTF-8", 200),
            ).verdict,
        )
    }

    @Test
    fun fullFlacNotMisjudged() {
        // 整曲 FLAC 实际平均 ~700kbps，名义档 900 不应误判试听
        val bytes = 240L * 700 * 1000 / 8
        val c = StreamCandidate(
            "https://cdn.example.com/a.flac", "Meting·2000k", declaredKbps = 900,
        )
        assertEquals(
            StreamVerdict.FULL,
            StreamGuard.classify(240_000, c, probe(bytes, "audio/flac")).verdict,
        )
        // 60s 试听 FLAC 仍应判试听
        val trialBytes = 60L * 900 * 1000 / 8
        assertEquals(
            StreamVerdict.PREVIEW,
            StreamGuard.classify(240_000, c, probe(trialBytes, "audio/flac")).verdict,
        )
    }

    @Test
    fun probeFailureWithDeclaredSizeStillClassifies() {
        val c = StreamCandidate(
            "https://m701.music.126.net/a.mp3", "GD·320k",
            declaredKbps = 320, declaredBytes = 10_801_965,
        )
        assertEquals(
            StreamVerdict.FULL,
            StreamGuard.classify(270_000, c, null).verdict,
        )
        val unknown = StreamCandidate("https://cdn.example.com/a.mp3", "LX")
        assertEquals(
            StreamVerdict.UNKNOWN,
            StreamGuard.classify(240_000, unknown, null).verdict,
        )
    }

    @Test
    fun shortSongUnknownDurationIsSuspectNotPreview() {
        val c = StreamCandidate(
            "https://cdn.example.com/a.mp3", "GD·128k", declaredKbps = 128,
        )
        assertEquals(
            StreamVerdict.SUSPECT,
            StreamGuard.classify(0, c, probe(960_000)).verdict,
        )
    }

    @Test
    fun jayChouProbeBlockedFullNotKilled() {
        // QQ/LX CDN 拒 Range 探测（403）不等于播不了
        val c = StreamCandidate("https://cdn.example.com/jay.mp3", "LX·320k", declaredKbps = 320)
        val blocked = StreamProbe(403, -1, "text/html", c.url)
        assertEquals(
            StreamVerdict.PROBE_BLOCKED,
            StreamGuard.classify(269_000, c, blocked).verdict,
        )
    }

    @Test
    fun allPreviewLastResortPlaysBestPreview() {
        val c = StreamCandidate("https://cdn.example.com/preview.mp3", "QQ", declaredKbps = 128)
        val cls = StreamGuard.classify(269_000, c, probe(960_000))
        assertEquals(StreamVerdict.PREVIEW, cls.verdict)
        val picked = StreamGuard.pickBest(
            emptyList(), listOf(Triple(c, cls, probe(960_000))), 269_000, emptySet(),
        )
        assertEquals(c, picked?.first)
        assertEquals(true, picked?.second)
    }

    @Test
    fun vbrFullVersionNotPreview() {
        // 标 320k 实测平均约 200k 的完整版不误判试听
        val bytes = 269L * 200 * 1000 / 8
        val c = StreamCandidate("https://cdn.example.com/jay.mp3", "LX·320k", declaredKbps = 320)
        val v = StreamGuard.classify(269_000, c, probe(bytes)).verdict
        assertEquals(true, v == StreamVerdict.FULL || v == StreamVerdict.SUSPECT)
    }
}
