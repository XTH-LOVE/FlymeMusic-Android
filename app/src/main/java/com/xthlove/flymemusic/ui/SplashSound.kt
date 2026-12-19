package com.xthlove.flymemusic.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.xthlove.flymemusic.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 开屏音效渲染（纯函数，可单测）：把 wav 样本按 [speed] 变速
 * 重采样到输出采样率，并做干净收尾。
 *
 * 为什么不用 MediaPlayer playbackParams 变速（旧版）：系统
 * 时间拉伸（Sonic 类算法）处理单声道 44.1kHz 的 boing/尾音
 * 会出颗粒杂音，最后一秒最明显；且 wav 本身尾部未归零
 * （末样本约 -0.006、末 100ms RMS 约 -35dBFS），播放器到点
 * 硬停/被 stop() 截断就是一声咔哒，与音乐 unduck 叠加更炸。
 *
 * 本渲染：Catmull-Rom 三次插值重采样（变速即变调，0.86~1.2
 * 倍音高变化保留卡通感）、整体增益封顶、首 8ms 淡入、尾
 * 300ms smoothstep 淡出到严格 0、再垫 150ms 静音——尾音
 * 在静音里结束，释放播放器/焦点时无声、无截断。
 */
internal fun renderSplashPcm(
    samples: ShortArray,
    srcRate: Int,
    dstRate: Int,
    speed: Float,
): ShortArray {
    if (samples.isEmpty() || srcRate <= 0 || dstRate <= 0) {
        return ShortArray(0)
    }
    val rate = speed.coerceIn(0.5f, 2.4f)
    val outFrames = (samples.size.toDouble() / rate * dstRate / srcRate)
        .roundToInt().coerceAtLeast(1)
    val silenceFrames = dstRate * 150 / 1000
    val out = ShortArray(outFrames + silenceFrames)
    val fadeInFrames = (dstRate * 8 / 1000).coerceAtLeast(1)
    val fadeOutFrames = (dstRate * 300 / 1000).coerceAtLeast(1)
    fun sampleAt(pos: Double): Double {
        // Catmull-Rom 三次插值，边界钳位
        val i = pos.toInt()
        val t = pos - i
        fun s(idx: Int): Double =
            samples[idx.coerceIn(0, samples.size - 1)] / 32768.0
        val p0 = s(i - 1); val p1 = s(i); val p2 = s(i + 1); val p3 = s(i + 2)
        return 0.5 * ((2 * p1) + (-p0 + p2) * t +
            (2 * p0 - 5 * p1 + 4 * p2 - p3) * t * t +
            (-p0 + 3 * p1 - 3 * p2 + p3) * t * t * t)
    }
    for (frame in 0 until outFrames) {
        val srcPos = frame.toDouble() * rate * srcRate / dstRate
        var v = sampleAt(srcPos) * SPLASH_GAIN
        if (frame < fadeInFrames) {
            val t = frame.toFloat() / fadeInFrames
            v *= t * t * (3f - 2f * t)
        }
        val tail = outFrames - frame
        if (tail < fadeOutFrames) {
            val t = tail.toFloat() / fadeOutFrames
            v *= t * t * (3f - 2f * t)
        }
        out[frame] = (v.coerceIn(-1.0, 1.0) * 32767).roundToInt()
            .coerceIn(-32768, 32767).toShort()
    }
    // 末帧严格归零，其后为静音垫（数组默认 0）
    out[outFrames - 1] = 0
    return out
}

/** 开屏音效整体增益封顶：wav 峰值 0.89 × 0.62 ≈ 0.55，不叠炸。 */
private const val SPLASH_GAIN = 0.62

/** 解析 wav（PCM16 单/双声道）为单声道样本 + 采样率，失败 null。 */
internal fun parseSplashWav(bytes: ByteArray): Pair<ShortArray, Int>? {
    if (bytes.size < 44) return null
    fun u32(off: Int): Long =
        (bytes[off].toLong() and 0xFF) or
            ((bytes[off + 1].toLong() and 0xFF) shl 8) or
            ((bytes[off + 2].toLong() and 0xFF) shl 16) or
            ((bytes[off + 3].toLong() and 0xFF) shl 24)
    fun u16(off: Int): Int =
        (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8)
    if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
        String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE"
    ) {
        return null
    }
    var channels = 1
    var sampleRate = 44_100
    var bits = 16
    var dataOff = -1
    var dataLen = 0
    var off = 12
    while (off + 8 <= bytes.size) {
        val id = String(bytes, off, 4, Charsets.US_ASCII)
        val len = u32(off + 4).toInt()
        if (len < 0 || off + 8 + len > bytes.size + 1) break
        when (id) {
            "fmt " -> {
                if (len >= 16) {
                    channels = u16(off + 10).coerceIn(1, 2)
                    sampleRate = u32(off + 12).toInt()
                    bits = u16(off + 22)
                }
            }
            "data" -> {
                dataOff = off + 8
                dataLen = minOf(len, bytes.size - dataOff)
            }
        }
        off += 8 + len + (len % 2)
    }
    if (dataOff < 0 || bits != 16 || sampleRate <= 0) return null
    val frames = dataLen / (2 * channels)
    if (frames <= 0) return null
    val samples = ShortArray(frames)
    for (i in 0 until frames) {
        var sum = 0
        for (ch in 0 until channels) {
            val p = dataOff + (i * channels + ch) * 2
            sum += ((bytes[p].toInt() and 0xFF) or
                (bytes[p + 1].toInt() shl 8)).toShort().toInt()
        }
        samples[i] = (sum / channels).toShort()
    }
    return samples to sampleRate
}

/**
 * 开屏音效播放器（res/raw/flyme_splash.wav，3.6s，三次 boing 与
 * SplashCover 落点对齐）。
 *
 * 通道口径：USAGE_NOTIFICATION_RINGTONE + CONTENT_TYPE_SONIFICATION，
 * 走铃声流——跟随铃声音量，静音/振动模式不响（另在 [play] 里显式
 * 查 ringerMode 非 NORMAL 直接不播，双保险），勿扰下由系统按铃声
 * 策略处理。不走媒体流，不进音乐处理链。
 *
 * 播放口径（修尾噪）：不用 MediaPlayer 变速，本地把 wav 按
 * [renderSplashPcm] 重采样+淡出+静音垫后用 AudioTrack 播；
 * 等播放头走完含静音垫的全部帧才 stop/release 并释放焦点——
 * 焦点释放（音乐 unduck）发生在静音之后，不与尾音叠加爆音。
 * 跳过时 40ms 音量斜坡淡出再释放，不硬截断出咔哒声。
 *
 * 焦点口径：AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK（最轻一档，只压低
 * 别人不暂停）；被拒/延迟授予则不播。
 */
class SplashSoundPlayer(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private val lock = Any()
    private var track: AudioTrack? = null
    private var focusRequest: AudioFocusRequest? = null

    /** 代次：stop/release 后旧播放线程的回调一律作废。 */
    @Volatile private var generation = 0

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        // 焦点被别人拿走（来电/闹钟等）：淡出停，不与之叠声
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        ) {
            stop()
        }
    }

    /** 自然播完回调（静音垫走完后触发；跳过/出错不触发）。 */
    var onComplete: (() -> Unit)? = null

    /** @return 是否真的开始播放（静音/焦点未授予/资源坏时 false）。 */
    fun play(speed: Float): Boolean {
        release()
        val am = audioManager ?: return false
        if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
        val request = AudioFocusRequest.Builder(
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
        )
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(focusListener)
            .setWillPauseWhenDucked(false)
            .build()
        // 只在立即授予时播；DELAYED/FAILED 都不播，免得焦点晚到
        // 时开屏已结束却突然出声
        if (am.requestAudioFocus(request) !=
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        ) {
            return false
        }
        val pcm = try {
            val bytes = appContext.resources
                .openRawResource(R.raw.flyme_splash).use { it.readBytes() }
            val (samples, srcRate) = parseSplashWav(bytes)
                ?: run {
                    am.abandonAudioFocusRequest(request)
                    return false
                }
            val dstRate = am.getProperty(
                AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE,
            )?.toIntOrNull()?.takeIf { it in 8_000..192_000 } ?: 48_000
            renderSplashPcm(samples, srcRate, dstRate, speed) to dstRate
        } catch (_: Exception) {
            am.abandonAudioFocusRequest(request)
            return false
        }
        val (data, dstRate) = pcm
        if (data.isEmpty()) {
            am.abandonAudioFocusRequest(request)
            return false
        }
        val minBuffer = AudioTrack.getMinBufferSize(
            dstRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val audioTrack = try {
            AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(dstRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(
                    maxOf(minBuffer, data.size * 2).coerceAtLeast(4096),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            am.abandonAudioFocusRequest(request)
            return false
        }
        if (audioTrack.state != AudioTrack.STATE_INITIALIZED) {
            try { audioTrack.release() } catch (_: Exception) { }
            am.abandonAudioFocusRequest(request)
            return false
        }
        val gen = synchronized(lock) {
            track = audioTrack
            focusRequest = request
            ++generation
        }
        Thread({
            var completed = false
            try {
                audioTrack.play()
                var written = 0
                while (written < data.size && generation == gen) {
                    val n = audioTrack.write(
                        data, written, data.size - written,
                    )
                    if (n <= 0) break
                    written += n
                }
                // 等播放头走完含 150ms 静音垫的全部帧再释放：
                // 尾音在静音里结束，焦点释放/音乐 unduck 不叠尾音
                val deadline = System.currentTimeMillis() +
                    data.size * 1000L / dstRate + 1_500L
                while (generation == gen &&
                    System.currentTimeMillis() < deadline
                ) {
                    val head = try {
                        audioTrack.playbackHeadPosition
                    } catch (_: Exception) {
                        break
                    }
                    if (head >= data.size) {
                        completed = true
                        break
                    }
                    Thread.sleep(20)
                }
            } catch (_: Exception) {
                // 播放异常静默收尾，开屏动画照常
            } finally {
                if (generation == gen) {
                    releaseTrack(audioTrack, request)
                    if (completed) onComplete?.invoke()
                }
            }
        }, "flyme-splash-sound").apply { isDaemon = true }.start()
        return true
    }

    /** 跳过开屏：40ms 淡出后释放，不硬截断。 */
    fun stop() = fadeOutAndRelease()

    /** 释放播放器与焦点（播完/跳过/销毁共用，幂等，淡出收尾）。 */
    fun release() = fadeOutAndRelease()

    private fun fadeOutAndRelease() {
        val (audioTrack, request) = synchronized(lock) {
            generation++
            val t = track
            val r = focusRequest
            track = null
            focusRequest = null
            t to r
        }
        if (audioTrack == null) {
            request?.let { audioManager?.abandonAudioFocusRequest(it) }
            return
        }
        Thread({
            try {
                // 音量斜坡淡出：当前样本无论多大都不硬截断
                for (step in 8 downTo 0) {
                    audioTrack.setVolume(step / 8f)
                    Thread.sleep(5)
                }
                audioTrack.pause()
                audioTrack.flush()
            } catch (_: Exception) {
            } finally {
                try { audioTrack.stop() } catch (_: Exception) { }
                try { audioTrack.release() } catch (_: Exception) { }
                request?.let { audioManager?.abandonAudioFocusRequest(it) }
            }
        }, "flyme-splash-fade").apply { isDaemon = true }.start()
    }

    /** 自然播完后的释放（已在静音里，直接停不淡出）。 */
    private fun releaseTrack(
        audioTrack: AudioTrack,
        request: AudioFocusRequest,
    ) {
        synchronized(lock) {
            if (track === audioTrack) track = null
            if (focusRequest === request) focusRequest = null
        }
        try { audioTrack.stop() } catch (_: Exception) { }
        try { audioTrack.release() } catch (_: Exception) { }
        audioManager?.abandonAudioFocusRequest(request)
    }

    companion object {
        /** 尾部峰值自检（测试/日志用）：渲染后末 100ms 应近静音。 */
        internal fun tailPeak(pcm: ShortArray, rate: Int): Float {
            val tail = pcm.takeLast((rate / 10).coerceAtLeast(1))
            return (tail.maxOfOrNull { abs(it.toInt()) } ?: 0) / 32768f
        }
    }
}
