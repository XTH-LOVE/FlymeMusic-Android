package com.xthlove.flymemusic

import androidx.media3.common.C
import com.xthlove.flymemusic.data.EqDeviceProfile
import com.xthlove.flymemusic.data.parseEqDeviceProfiles
import com.xthlove.flymemusic.data.serializeEqDeviceProfiles
import com.xthlove.flymemusic.player.eqDeviceKeyHash
import com.xthlove.flymemusic.player.floatToPcm16
import com.xthlove.flymemusic.player.isLinearPcm
import com.xthlove.flymemusic.player.readPcmSampleAsFloat
import com.xthlove.flymemusic.player.AudioEngineState
import com.xthlove.flymemusic.player.FloatGateProcessor
import com.xthlove.flymemusic.player.audioProcessorChainFor
import com.xthlove.flymemusic.player.shouldBreakFloatChain
import com.xthlove.flymemusic.player.stereoWidthFrame
import com.xthlove.flymemusic.player.AUDIO_CEILING
import com.xthlove.flymemusic.player.SOFT_KNEE
import com.xthlove.flymemusic.player.SafetyLimiterProcessor
import com.xthlove.flymemusic.player.StereoWidthProcessor
import com.xthlove.flymemusic.player.copyInputToScratch
import com.xthlove.flymemusic.player.softKneeClip
import com.xthlove.flymemusic.player.softKneeClipPair
import androidx.media3.common.PlaybackException
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 0.4.0 方案 E 音质引擎纯函数测试：声场宽度数学、PCM 样本
 * 解码（含 24 位）、浮点转 16 位、耳机 EQ 档案序列化。
 * 处理器链与设备识别需真机验证，不在此覆盖。
 */
class AudioEngineTest {

    @Test
    fun stereoWidthIdentityAtOne() {
        val (l, r) = stereoWidthFrame(0.6f, -0.2f, 1f)
        assertEquals(0.6f, l, 1e-6f)
        assertEquals(-0.2f, r, 1e-6f)
    }

    @Test
    fun stereoWidthZeroIsMono() {
        val (l, r) = stereoWidthFrame(0.8f, 0.2f, 0f)
        assertEquals(0.5f, l, 1e-6f)
        assertEquals(l, r, 1e-6f)
    }

    @Test
    fun stereoWidthTwoDoublesSide() {
        // 纯侧信号 L=1,R=-1：mid=0, side=1，加宽到 2 倍
        val (l, r) = stereoWidthFrame(1f, -1f, 2f)
        assertEquals(2f, l, 1e-6f)
        assertEquals(-2f, r, 1e-6f)
        // 中央信号不受宽度影响
        val (cl, cr) = stereoWidthFrame(0.5f, 0.5f, 2f)
        assertEquals(0.5f, cl, 1e-6f)
        assertEquals(0.5f, cr, 1e-6f)
    }

    @Test
    fun floatToPcm16ClampsAndRounds() {
        assertEquals(0, floatToPcm16(0f).toInt())
        assertEquals(32767, floatToPcm16(1f).toInt())
        assertEquals(-32768, floatToPcm16(-1f).toInt())
        assertEquals(32767, floatToPcm16(2.5f).toInt())
        assertEquals(-32768, floatToPcm16(-2.5f).toInt())
        assertEquals(16384, floatToPcm16(0.5f).toInt())
    }

    @Test
    fun readPcm24LittleEndian() {
        // 0x400000 = 4194304 / 8388608 = 0.5
        val buf = ByteBuffer.wrap(byteArrayOf(0x00, 0x00, 0x40))
        assertEquals(
            0.5f,
            readPcmSampleAsFloat(buf, C.ENCODING_PCM_24BIT),
            1e-6f,
        )
        // 0x800000 符号扩展为 -8388608 -> -1.0
        val neg = ByteBuffer.wrap(byteArrayOf(0x00, 0x00, -0x80))
        assertEquals(
            -1f,
            readPcmSampleAsFloat(neg, C.ENCODING_PCM_24BIT),
            1e-6f,
        )
    }

    @Test
    fun readPcm16AndFloat() {
        val buf16 = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(16384)
        buf16.flip()
        assertEquals(
            0.5f,
            readPcmSampleAsFloat(buf16, C.ENCODING_PCM_16BIT),
            1e-6f,
        )
        val bufF = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(-0.25f)
        bufF.flip()
        assertEquals(
            -0.25f,
            readPcmSampleAsFloat(bufF, C.ENCODING_PCM_FLOAT),
            1e-6f,
        )
    }

    @Test
    fun linearPcmGate() {
        assertTrue(isLinearPcm(C.ENCODING_PCM_16BIT))
        assertTrue(isLinearPcm(C.ENCODING_PCM_24BIT))
        assertTrue(isLinearPcm(C.ENCODING_PCM_FLOAT))
        assertFalse(isLinearPcm(C.ENCODING_AC3))
    }

    @Test
    fun eqProfilesRoundTrip() {
        val profiles = mapOf(
            "default" to EqDeviceProfile(
                "默认（扬声器/无标识）", false, "flat", listOf(0, 0, 0, 0, 0),
            ),
            "dev:abc" to EqDeviceProfile(
                "测试耳机", true, "bass", listOf(700, 500, 100, 0, 0),
            ),
        )
        val parsed = parseEqDeviceProfiles(serializeEqDeviceProfiles(profiles))
        assertEquals(profiles, parsed)
    }

    @Test
    fun eqProfilesToleratesGarbage() {
        assertTrue(parseEqDeviceProfiles("").isEmpty())
        assertTrue(parseEqDeviceProfiles("not json").isEmpty())
        // 坏条目跳过、好条目保留
        val parsed = parseEqDeviceProfiles(
            """{"bad":123,"ok":{"label":"耳机","enabled":true,""" +
                """"preset":"pop","bands":[1,2]}}""",
        )
        assertEquals(1, parsed.size)
        assertEquals("耳机", parsed["ok"]?.label)
    }

    /** 占位处理器：只验组链结果，不跑音频。 */
    private class FakeProcessor : AudioProcessor {
        override fun configure(
            inputAudioFormat: AudioProcessor.AudioFormat,
        ) = inputAudioFormat
        override fun isActive() = true
        override fun queueInput(inputBuffer: ByteBuffer) {}
        override fun queueEndOfStream() {}
        override fun getOutput(): ByteBuffer = AudioProcessor.EMPTY_BUFFER
        override fun isEnded() = true
        override fun flush() {}
        override fun reset() {}
    }

    @Test
    fun floatChainExcludesInt16OnlyProcessors() {
        // 根因回归：SilenceSkipping/Sonic 的 configure 只认 16 位，
        // 浮点链里出现它们整链抛错、所有歌播不了
        val custom = arrayOf<AudioProcessor>(FakeProcessor(), FakeProcessor())
        val silence = FakeProcessor()
        val sonic = FakeProcessor()
        val floatChain = audioProcessorChainFor(true, custom, silence, sonic)
        assertEquals(2, floatChain.size)
        assertTrue(silence !in floatChain && sonic !in floatChain)
        val normalChain = audioProcessorChainFor(false, custom, silence, sonic)
        assertEquals(4, normalChain.size)
        assertTrue(normalChain[2] === silence && normalChain[3] === sonic)
    }

    @Test
    fun floatGateFallsBackWhenBrokenOrIncapable() {
        val gate = FloatGateProcessor()
        val input = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
        try {
            AudioEngineState.floatDesired = true
            AudioEngineState.floatCapable = true
            AudioEngineState.floatCapableFormats = setOf("44100x2")
            AudioEngineState.floatBroken = false
            assertEquals(C.ENCODING_PCM_FLOAT, gate.configure(input).encoding)
            // 没探过的组合（48k）不冒充支持，回落 16 位
            assertEquals(
                C.ENCODING_PCM_16BIT,
                gate.configure(
                    AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT),
                ).encoding,
            )
            assertEquals(C.ENCODING_PCM_FLOAT, gate.configure(input).encoding)
            // 熔断后自动回落 16 位普通模式，开关开着也能播
            AudioEngineState.floatBroken = true
            assertEquals(C.ENCODING_PCM_16BIT, gate.configure(input).encoding)
            // 设备不支持同样回落
            AudioEngineState.floatBroken = false
            AudioEngineState.floatCapable = false
            assertEquals(C.ENCODING_PCM_16BIT, gate.configure(input).encoding)
            // 关开关恒 16 位
            AudioEngineState.floatDesired = false
            AudioEngineState.floatCapable = true
            assertEquals(C.ENCODING_PCM_16BIT, gate.configure(input).encoding)
        } finally {
            AudioEngineState.floatDesired = false
            AudioEngineState.floatCapable = false
            AudioEngineState.floatCapableFormats = emptySet()
            AudioEngineState.floatBroken = false
        }
    }

    @Test
    fun floatBreakerOnlyOnAudioTrackErrors() {
        assertTrue(shouldBreakFloatChain(
            true, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
        assertTrue(shouldBreakFloatChain(
            true, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED))
        // 音频轨错误族（unspecified/offload）与解码格式类也熔断
        assertTrue(shouldBreakFloatChain(true, 5000))
        assertTrue(shouldBreakFloatChain(true, 5003))
        assertTrue(shouldBreakFloatChain(
            true,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        // 歌曲/网络类错误不误杀浮点；普通模式不熔断
        assertFalse(shouldBreakFloatChain(
            true, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertFalse(shouldBreakFloatChain(
            false, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
    }

    @Test
    fun deviceKeyHashStableAndOpaque() {
        val a = eqDeviceKeyHash("2:AA:BB:CC:DD:EE:FF")
        val b = eqDeviceKeyHash("2:AA:BB:CC:DD:EE:FF")
        assertEquals(a, b)
        assertEquals(16, a.length)
        assertFalse(a.contains("AA"))
    }

    @Test
    fun softKneeContinuousAndCapped() {
        // 膝点处连续：旧 softClip 在 0.85 跳到约 0.90
        val below = softKneeClip(SOFT_KNEE - 0.001f)
        val above = softKneeClip(SOFT_KNEE + 0.001f)
        assertTrue(kotlin.math.abs(above - below) < 0.003f)
        assertEquals(0.5f, softKneeClip(0.5f), 1e-6f)
        // 天花板 0.89：满幅与超满幅都不越界、单调
        assertTrue(softKneeClip(1f) <= AUDIO_CEILING)
        assertTrue(softKneeClip(4f) <= AUDIO_CEILING)
        assertTrue(softKneeClip(1f) > softKneeClip(0.9f))
        assertEquals(0f, softKneeClip(Float.NaN), 0f)
    }

    @Test
    fun softKneePairLinkedGain() {
        val (l, r) = softKneeClipPair(1f, 0.5f)
        // 同一增益缩放：左右比例保持，声像不漂移
        assertEquals(2f, l / r, 1e-4f)
        assertTrue(l <= AUDIO_CEILING)
        val (ql, qr) = softKneeClipPair(0.5f, -0.25f)
        assertEquals(0.5f, ql, 0f)
        assertEquals(-0.25f, qr, 0f)
    }

    @Test
    fun copyInputToScratchOwnsBuffer() {
        val input = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4))
        val out = copyInputToScratch(input, AudioProcessor.EMPTY_BUFFER)
        assertTrue(out !== input)
        assertEquals(0, input.remaining())
        val bytes = ByteArray(out.remaining()).also { out.get(it) }
        assertTrue(bytes.contentEquals(byteArrayOf(1, 2, 3, 4)))
    }

    @Test
    fun processorsNeverReturnInputBuffer() {
        // 全链禁用零拷贝透传：输出恒自有缓冲，下游限幅不被跳过
        val format = AudioProcessor.AudioFormat(
            44100, 2, C.ENCODING_PCM_16BIT,
        )
        fun pcmInput(): ByteBuffer = ByteBuffer.allocateDirect(8)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putShort(16384).putShort(-16384)
            .putShort(8192).putShort(-8192)
            .flip() as ByteBuffer
        val gate = FloatGateProcessor()
        gate.configure(format)
        val gateIn = pcmInput(); gate.queueInput(gateIn)
        assertTrue(gate.getOutput() !== gateIn)

        AudioEngineState.stereoWidth = 1f
        val width = StereoWidthProcessor()
        width.configure(format)
        val widthIn = pcmInput(); width.queueInput(widthIn)
        assertTrue(width.getOutput() !== widthIn)
    }

    @Test
    fun limiterCeilingAndQuietPassthrough() {
        val format = AudioProcessor.AudioFormat(
            44100, 2, C.ENCODING_PCM_16BIT,
        )
        val limiter = SafetyLimiterProcessor()
        limiter.configure(format)
        // 满幅帧：输出峰值不超天花板 0.89
        val loud = ByteBuffer.allocateDirect(4 * 64)
            .order(ByteOrder.LITTLE_ENDIAN)
        repeat(64) { loud.putShort(32767); loud.putShort(-32768) }
        loud.flip()
        limiter.queueInput(loud)
        val out = limiter.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        assertTrue(out !== loud)
        var peak = 0
        while (out.remaining() >= 2) {
            peak = maxOf(peak, kotlin.math.abs(out.short.toInt()))
        }
        assertTrue(peak <= (AUDIO_CEILING * 32768).toInt() + 1)
        // 安静帧（0.5）原样通过，不被旧 0.70 膝点压缩
        limiter.flush()
        val quiet = ByteBuffer.allocateDirect(4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putShort(16384).putShort(-16384).flip() as ByteBuffer
        limiter.queueInput(quiet)
        val qOut = limiter.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(16384, qOut.short.toInt())
        assertEquals(-16384, qOut.short.toInt())
        // 0.85 峰值（旧软膝区、天花板内）逐位直通，不二次压缩：
        // 全关时整链与原文件一致的直通验证
        limiter.flush()
        val hot = ByteBuffer.allocateDirect(4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putShort(27852).putShort(-27852).flip() as ByteBuffer
        limiter.queueInput(hot)
        val hOut = limiter.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(27852, hOut.short.toInt())
        assertEquals(-27852, hOut.short.toInt())
    }
}
