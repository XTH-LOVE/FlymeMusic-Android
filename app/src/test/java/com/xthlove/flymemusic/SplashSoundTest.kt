package com.xthlove.flymemusic

import com.xthlove.flymemusic.ui.parseSplashWav
import com.xthlove.flymemusic.ui.renderSplashPcm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

/** 开屏音效渲染回归：尾部淡出归零 + 静音垫 + 峰值封顶。 */
class SplashSoundTest {

    @Test
    fun renderFadesTailToSilence() {
        // 1 秒满幅正弦，尾部本会硬截断
        val src = ShortArray(44100) {
            (sin(it * 2 * Math.PI * 440 / 44100) * 32767).toInt().toShort()
        }
        val out = renderSplashPcm(src, 44100, 48000, 1.2f)
        // 时长 = 1/1.2 秒 + 150ms 静音垫
        assertEquals(48000 / 1.2 + 7200, out.size.toDouble(), 2.0)
        // 末 150ms 全静音，静音前末帧归零
        assertTrue(out.takeLast(7200).all { it.toInt() == 0 })
        assertEquals(0, out[out.size - 7201].toInt())
        // 末 50ms（淡出区后段）峰值远低于主体
        val tailPeak = out.slice(out.size - 7200 - 2400 until out.size - 7200)
            .maxOf { abs(it.toInt()) }
        val bodyPeak = out.maxOf { abs(it.toInt()) }
        assertTrue(tailPeak < bodyPeak / 4)
        // 增益封顶：满幅源峰值约 0.62
        assertTrue(bodyPeak <= (0.65 * 32768).toInt())
    }

    @Test
    fun parseWavRoundTrip() {
        val frames = 100
        val bytes = ByteArray(44 + frames * 2)
        fun putStr(off: Int, v: String) {
            v.toByteArray(Charsets.US_ASCII).copyInto(bytes, off)
        }
        fun put32(off: Int, v: Int) {
            for (i in 0..3) bytes[off + i] = (v shr (8 * i)).toByte()
        }
        fun put16(off: Int, v: Int) {
            bytes[off] = v.toByte(); bytes[off + 1] = (v shr 8).toByte()
        }
        putStr(0, "RIFF"); put32(4, 36 + frames * 2); putStr(8, "WAVE")
        putStr(12, "fmt "); put32(16, 16); put16(20, 1); put16(22, 1)
        put32(24, 44100); put32(28, 88200); put16(32, 2); put16(34, 16)
        putStr(36, "data"); put32(40, frames * 2)
        for (i in 0 until frames) put16(44 + i * 2, i * 100)
        val parsed = parseSplashWav(bytes)
        assertNotNull(parsed)
        assertEquals(44100, parsed!!.second)
        assertEquals(frames, parsed.first.size)
        assertEquals(9900, parsed.first.last().toInt())
    }
}
