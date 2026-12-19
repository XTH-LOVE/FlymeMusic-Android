package com.xthlove.flymemusic

import com.xthlove.flymemusic.voice.BZip2Tar
import com.xthlove.flymemusic.voice.EnergyEndpoint
import com.xthlove.flymemusic.voice.SentenceSplitter
import com.xthlove.flymemusic.voice.VoiceGuidePolicy
import com.xthlove.flymemusic.voice.VoiceModelPack
import com.xthlove.flymemusic.voice.VoiceModelStore
import com.xthlove.flymemusic.voice.VoiceTextMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

/**
 * 离线语音纯逻辑测试：逐句切分、歌名匹配、引导决策、
 * 能量端点、断点续传解析、SHA 格式、模型包定义、
 * bzip2+tar 解包（真实 tar.bz2 夹具）。
 * 引擎/录音/下载网络层需真机与 AAR，不在此列。
 */
class VoiceLogicTest {

    // ---------- SentenceSplitter ----------

    @Test
    fun splitBySentencePunctuation() {
        assertEquals(
            listOf("你好。", "今天想听什么？", "来一首晴天吧！"),
            SentenceSplitter.split("你好。今天想听什么？来一首晴天吧！"),
        )
    }

    @Test
    fun splitKeepsDecimalAndEllipsis() {
        assertEquals(
            listOf("音量调到3.5倍。", "然后呢……", "就这样"),
            SentenceSplitter.split("音量调到3.5倍。然后呢……就这样"),
        )
    }

    @Test
    fun splitLongSentenceSoftly() {
        val long = "这是一句很长很长的话，" + "中间还有很多很多内容，".repeat(30) + "最后结束。"
        val parts = SentenceSplitter.split(long)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= SentenceSplitter.MAX_UTTERANCE_CHARS })
        // 内容不丢：拼回去（去空白）与原文一致
        assertEquals(
            long.replace(" ", ""),
            parts.joinToString("").replace(" ", ""),
        )
    }

    @Test
    fun splitEmptyAndNewlines() {
        assertEquals(emptyList<String>(), SentenceSplitter.split("  "))
        assertEquals(
            listOf("第一行", "第二行。"),
            SentenceSplitter.split("第一行\n第二行。"),
        )
    }

    // ---------- VoiceTextMatch ----------

    @Test
    fun similarityExactAndPunctuation() {
        assertEquals(1f, VoiceTextMatch.similarity("晴天", "《晴天》"), 0.001f)
        assertEquals(1f, VoiceTextMatch.similarity("播放江南", "江南"), 0.001f)
    }

    @Test
    fun similarityNearMiss() {
        // 同音/近音错字仍给高分，完全无关给低分
        assertTrue(VoiceTextMatch.similarity("情天", "晴天") >= 0.5f)
        assertTrue(VoiceTextMatch.similarity("稻香", "夜曲") < 0.5f)
        assertEquals(0f, VoiceTextMatch.similarity("", "晴天"), 0.001f)
    }

    @Test
    fun similarityContainmentNotFull() {
        val s = VoiceTextMatch.similarity("江南", "江南大合唱现场版")
        assertTrue(s in 0.7f..0.98f)
    }

    // ---------- VoiceGuidePolicy ----------

    @Test
    fun guideAutoShowsOnceOnly() {
        assertTrue(
            VoiceGuidePolicy.shouldAutoShow(
                modelReady = false, neverRemind = false,
                autoShownBefore = false,
            ),
        )
        assertFalse(
            VoiceGuidePolicy.shouldAutoShow(
                modelReady = false, neverRemind = false,
                autoShownBefore = true,
            ),
        )
        assertFalse(
            VoiceGuidePolicy.shouldAutoShow(
                modelReady = true, neverRemind = false,
                autoShownBefore = false,
            ),
        )
        assertFalse(
            VoiceGuidePolicy.shouldAutoShow(
                modelReady = false, neverRemind = true,
                autoShownBefore = false,
            ),
        )
    }

    @Test
    fun guideAtVoiceEntryUntilNeverRemind() {
        assertTrue(
            VoiceGuidePolicy.shouldShowAtVoiceEntry(
                modelReady = false, neverRemind = false,
            ),
        )
        assertFalse(
            VoiceGuidePolicy.shouldShowAtVoiceEntry(
                modelReady = false, neverRemind = true,
            ),
        )
        assertFalse(
            VoiceGuidePolicy.shouldShowAtVoiceEntry(
                modelReady = true, neverRemind = false,
            ),
        )
    }

    // ---------- EnergyEndpoint ----------

    @Test
    fun energyEndpointDetectsUtteranceEnd() {
        val endpoint = EnergyEndpoint(silenceMs = 320, minSpeechMs = 128)
        // 安静期不触发
        repeat(20) { assertFalse(endpoint.onFrame(0.002f)) }
        // 说话期不触发
        repeat(20) { assertFalse(endpoint.onFrame(0.2f)) }
        assertTrue(endpoint.inSpeech)
        // 静音够久触发端点
        var ended = false
        repeat(20) { if (endpoint.onFrame(0.002f)) ended = true }
        assertTrue(ended)
    }

    @Test
    fun energyEndpointIgnoresShortNoise() {
        val endpoint = EnergyEndpoint(silenceMs = 320, minSpeechMs = 640)
        repeat(3) { endpoint.onFrame(0.3f) } // 短促噪声
        var ended = false
        repeat(30) { if (endpoint.onFrame(0.002f)) ended = true }
        assertFalse(ended)
    }

    // ---------- 下载/校验纯逻辑 ----------

    @Test
    fun parseContentRangeTotal() {
        assertEquals(
            12345L,
            VoiceModelStore.parseContentRangeTotal("bytes 100-12344/12345"),
        )
        assertEquals(null, VoiceModelStore.parseContentRangeTotal("bytes 0-99/*"))
        assertEquals(null, VoiceModelStore.parseContentRangeTotal(null))
        assertEquals(null, VoiceModelStore.parseContentRangeTotal(""))
    }

    @Test
    fun sha256FormatValidation() {
        assertTrue(VoiceModelStore.isValidSha256("a".repeat(64)))
        assertTrue(VoiceModelStore.isValidSha256("0123456789ABCDEF".repeat(4)))
        assertFalse(VoiceModelStore.isValidSha256("a".repeat(63)))
        assertFalse(VoiceModelStore.isValidSha256("g".repeat(64)))
        assertFalse(VoiceModelStore.isValidSha256(""))
    }

    @Test
    fun modelPackDefinitionsHonest() {
        // 官方 https 地址、约数大小、关键文件模式齐全
        for (pack in VoiceModelPack.entries) {
            assertTrue(pack.defaultUrl.startsWith("https://github.com/k2-fsa/"))
            assertTrue(pack.approxBytes > 0)
            assertTrue(pack.requiredPatterns.isNotEmpty())
        }
        assertTrue(
            VoiceModelPack.SENSE_VOICE.requiredPatterns
                .any { it.matches("model.int8.onnx") },
        )
        assertTrue(
            VoiceModelPack.ZIPFORMER_STREAM.requiredPatterns
                .any { it.matches("encoder-epoch-99-avg-1.int8.onnx") },
        )
        assertEquals(
            "silero_vad.onnx",
            VoiceModelPack.SILERO_VAD.singleFileName,
        )
    }

    // ---------- BZip2Tar ----------

    @Test
    fun extractTarBz2Fixture() {
        // 真实 tar.bz2：model.int8.onnx + tokens.txt + 应跳过的 wav
        val fixture = Base64.getDecoder().decode(
            "QlpoOTFBWSZTWZI2ZkQAAKjf+9qQQAf/0KMpkEDmf9/gAAQDgEIAAEIIAAaACAgwANrYK9Sm1A00ZGjRkGNCBiMmjTCaYChB6iA00bSGmjBGRk9IZMJpppgSUTQ0KbU2oDIYJkAA9E9I8UxlL6dlPGv2FqZMw3PEByc+KDWpxyYEnRBQoFEAMBIGybcIp//qTHVEA2DvIeaZDAUnIKhQoASBSAB7dzMAOYOAgQRlWU+mQr2/giUaaSgDIIWYZCKhlMiKLthGgeQ55ALLKutNVhWGsPypQhnVLpI3VBsnTgg21hWE00ah+l6J6fVtusniC1fNCkYGBRE9qwDbYworSB8oJJqWf+AW6+6KzmvvY+7uzNGAPSByX+LuSKcKEhJGzMiA",
        )
        val dir = Files.createTempDirectory("voice-tar-test").toFile()
        try {
            val archive = File(dir, "model.tar.bz2")
            archive.writeBytes(fixture)
            val dest = File(dir, "out")
            val written = BZip2Tar.extractTarBz2(archive, dest) { base ->
                base.endsWith(".onnx") || base.endsWith(".txt")
            }
            assertEquals(setOf("model.int8.onnx", "tokens.txt"), written)
            assertTrue(
                File(dest, "model.int8.onnx").readText()
                    .startsWith("FAKE-ONNX-"),
            )
            assertEquals(5010L, File(dest, "model.int8.onnx").length())
            assertTrue(File(dest, "tokens.txt").readText().contains("你"))
            assertFalse(File(dest, "skip.wav").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
