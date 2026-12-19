package com.xthlove.flymemusic.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** 环境音效种类（本地合成，不用任何外部音频素材）。 */
enum class AmbientMode(val id: String, val label: String) {
    OFF("off", "关闭"),
    WHITE("white", "白噪音"),
    PINK("pink", "粉红噪音"),
    BROWN("brown", "棕噪音"),
    RAIN("rain", "雨声"),
    CAFE("cafe", "咖啡馆"),
    OCEAN("ocean", "海浪"),
    ;

    companion object {
        fun fromId(id: String): AmbientMode = entries.firstOrNull { it.id == id } ?: OFF
    }
}

/**
 * 环境音效合成器：独立 AudioTrack 实时合成噪声整形，与音乐在
 * 系统混音层叠加（不抢音频焦点、不压低音乐）。独立轨道的好处是
 * 音乐暂停时雨声/海浪还能单独听；代价是多一条音频流的功耗，
 * 关闭即停线程释放轨道。
 *
 * 合成方法（如实说明是「像」不是录音）：
 * - 雨声：白噪声低通成雨幕底噪 + 高频嘶声 + 随机触发的水滴
 *   （正弦滑音衰减，随机声像），水滴密度模拟雨势起伏。
 * - 海浪：粉红/棕噪声低通，增益被 ~11 秒 + ~7 秒双周期慢
 *   LFO 调制成涌浪，浪峰处叠高频泡沫嘶声。
 * - 咖啡馆：棕噪声带通成低沉人声嗡鸣，4 个「声部」以随机
 *   音节门控（3~5Hz 随机包络）模拟远处交谈，偶发杯碟轻响
 *   （高频正弦衰减）。没有真人声，近听是氛围嗡鸣。
 */
object AmbientMixer {
    private const val SAMPLE_RATE = 44100
    private const val CHUNK_FRAMES = 1024

    @Volatile var mode: AmbientMode = AmbientMode.OFF
        private set
    @Volatile private var volume: Float = 0.35f
    @Volatile private var running = false
    private var thread: Thread? = null
    private var track: AudioTrack? = null

    val isPlaying: Boolean get() = running && mode != AmbientMode.OFF

    @Synchronized
    fun setMode(newMode: AmbientMode, vol: Float) {
        volume = vol.coerceIn(0f, 1f)
        mode = newMode
        if (newMode == AmbientMode.OFF) {
            stopLocked()
        } else if (!running) {
            startLocked()
        }
        // 已在跑时只换 mode，合成线程下一块自动切换音色（带短淡变防爆音）
    }

    fun setVolume(vol: Float) {
        volume = vol.coerceIn(0f, 1f)
    }

    @Synchronized
    fun stop() {
        mode = AmbientMode.OFF
        stopLocked()
    }

    private fun startLocked() {
        val minBuffer = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val t = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuffer, CHUNK_FRAMES * 4 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            null
        } ?: return
        track = t
        running = true
        try {
            t.play()
        } catch (e: Exception) {
            running = false
            try { t.release() } catch (_: Exception) { }
            track = null
            return
        }
        thread = Thread({ synthLoop(t) }, "flyme-ambient").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopLocked() {
        running = false
        val t = track
        track = null
        thread = null
        if (t != null) {
            try { t.pause(); t.flush() } catch (_: Exception) { }
            try { t.stop() } catch (_: Exception) { }
            try { t.release() } catch (_: Exception) { }
        }
    }

    /** 一阶低通状态。 */
    private class OnePole(var coeff: Double) {
        var state = 0.0
        fun process(x: Double): Double {
            state += coeff * (x - state)
            return state
        }
    }

    private fun lpCoeff(freqHz: Double): Double =
        1.0 - exp(-2.0 * PI * freqHz / SAMPLE_RATE)

    /** 水滴/杯响等一次性事件音。 */
    private class Blip(
        var phase: Double,
        val freqStart: Double,
        val freqEnd: Double,
        var remaining: Int,
        val total: Int,
        val pan: Double, // -1..1
        val gain: Double,
    )

    private fun synthLoop(t: AudioTrack) {
        val random = Random(System.nanoTime())
        val buffer = ShortArray(CHUNK_FRAMES * 2)

        // 各音色滤波状态（左右声道略不同，制造空间感）
        val rainLpL = OnePole(lpCoeff(1600.0)); val rainLpR = OnePole(lpCoeff(1400.0))
        val rainHissL = OnePole(lpCoeff(6000.0)); val rainHissR = OnePole(lpCoeff(5500.0))
        val oceanLpL = OnePole(lpCoeff(520.0)); val oceanLpR = OnePole(lpCoeff(460.0))
        val foamLpL = OnePole(lpCoeff(3200.0)); val foamLpR = OnePole(lpCoeff(2800.0))
        val cafeLpL = OnePole(lpCoeff(750.0)); val cafeLpR = OnePole(lpCoeff(680.0))
        val cafeHpL = OnePole(lpCoeff(180.0)); val cafeHpR = OnePole(lpCoeff(170.0))

        // 粉红噪声（Paul Kellet 近似）与棕噪声状态
        var pinkB0 = 0.0; var pinkB1 = 0.0; var pinkB2 = 0.0
        var brownL = 0.0; var brownR = 0.0

        // 咖啡馆「声部」音节门控包络
        val voiceEnv = DoubleArray(4)
        val voiceTarget = DoubleArray(4)
        val voiceTimer = IntArray(4)

        val blips = mutableListOf<Blip>()
        var sampleIndex = 0L
        var currentMode = mode
        var modeGain = 0.0 // 音色切换淡变
        var smoothVolume = 0.0

        while (running && track === t) {
            val targetMode = mode
            if (targetMode != currentMode) {
                // 先淡出旧音色再切，避免咔哒声
                if (modeGain > 0.02) {
                    modeGain *= 0.82
                } else {
                    currentMode = targetMode
                    blips.clear()
                }
            } else {
                modeGain += (1.0 - modeGain) * 0.06
            }
            smoothVolume += (volume.toDouble() - smoothVolume) * 0.05

            for (frame in 0 until CHUNK_FRAMES) {
                val whiteL = random.nextDouble() * 2 - 1
                val whiteR = random.nextDouble() * 2 - 1
                var outL = 0.0
                var outR = 0.0
                val timeSec = sampleIndex.toDouble() / SAMPLE_RATE

                when (currentMode) {
                    AmbientMode.WHITE -> {
                        // 白噪音：全频段等功率，轻低通去毛刺防刺耳
                        outL = rainHissL.process(whiteL) * 0.55
                        outR = rainHissR.process(whiteR) * 0.55
                    }
                    AmbientMode.PINK -> {
                        // 粉红噪音：每倍频程等功率（Paul Kellet 近似），
                        // 比白噪音柔和，专注/助眠常用
                        pinkB0 = 0.99765 * pinkB0 + whiteL * 0.0990460
                        pinkB1 = 0.96300 * pinkB1 + whiteL * 0.2965164
                        pinkB2 = 0.57000 * pinkB2 + whiteL * 1.0526913
                        val pinkL = (pinkB0 + pinkB1 + pinkB2 + whiteL * 0.1848) * 0.22
                        brownL = (brownL + 0.02 * whiteR) / 1.02
                        outL = pinkL
                        outR = pinkL * 0.85 + brownL * 0.35
                    }
                    AmbientMode.BROWN -> {
                        // 棕噪音：低频占主导的深沉轰鸣（瀑布/机舱感）
                        brownL = (brownL + 0.02 * whiteL) / 1.02
                        brownR = (brownR + 0.02 * whiteR) / 1.02
                        outL = brownL * 2.6
                        outR = brownR * 2.6
                    }
                    AmbientMode.RAIN -> {
                        // 雨势慢起伏（约 23 秒周期）
                        val intensity = 0.75 + 0.25 * sin(2 * PI * timeSec / 23.0)
                        val bodyL = rainLpL.process(whiteL)
                        val bodyR = rainLpR.process(whiteR)
                        val hissL = whiteL - rainHissL.process(whiteL)
                        val hissR = whiteR - rainHissR.process(whiteR)
                        outL = (bodyL * 0.85 + hissL * 0.16) * intensity
                        outR = (bodyR * 0.85 + hissR * 0.16) * intensity
                        // 随机水滴：每帧小概率触发
                        if (random.nextDouble() < 0.00045 * intensity && blips.size < 6) {
                            val f = 1400.0 + random.nextDouble() * 1600.0
                            blips.add(
                                Blip(
                                    phase = 0.0, freqStart = f, freqEnd = f * 0.55,
                                    remaining = (SAMPLE_RATE * 0.07).toInt(),
                                    total = (SAMPLE_RATE * 0.07).toInt(),
                                    pan = random.nextDouble() * 2 - 1,
                                    gain = 0.05 + random.nextDouble() * 0.06,
                                )
                            )
                        }
                    }
                    AmbientMode.OCEAN -> {
                        // 粉红噪声
                        pinkB0 = 0.99765 * pinkB0 + whiteL * 0.0990460
                        pinkB1 = 0.96300 * pinkB1 + whiteL * 0.2965164
                        pinkB2 = 0.57000 * pinkB2 + whiteL * 1.0526913
                        val pink = (pinkB0 + pinkB1 + pinkB2 + whiteL * 0.1848) * 0.28
                        brownL = (brownL + 0.02 * whiteL) / 1.02
                        brownR = (brownR + 0.02 * whiteR) / 1.02
                        // 双周期涌浪：主浪 ~11s、副浪 ~7.3s
                        val swell = 0.5 + 0.5 * sin(2 * PI * timeSec / 11.0 - PI / 2)
                        val swell2 = 0.5 + 0.5 * sin(2 * PI * timeSec / 7.3 + 1.7)
                        val waveGain = 0.18 + 0.82 * swell * (0.65 + 0.35 * swell2)
                        val bodyL = oceanLpL.process(pink * 0.7 + brownL * 2.2)
                        val bodyR = oceanLpR.process(pink * 0.7 + brownR * 2.2)
                        val foam = swell * swell
                        val foamL = (whiteL - foamLpL.process(whiteL)) * 0.10 * foam
                        val foamR = (whiteR - foamLpR.process(whiteR)) * 0.10 * foam
                        outL = bodyL * waveGain * 1.6 + foamL
                        outR = bodyR * waveGain * 1.6 + foamR
                    }
                    AmbientMode.CAFE -> {
                        brownL = (brownL + 0.02 * whiteL) / 1.02
                        brownR = (brownR + 0.02 * whiteR) / 1.02
                        // 带通嗡鸣：LP750 - LP180
                        val murmurL = cafeLpL.process(brownL * 3.0 + whiteL * 0.25) -
                            cafeHpL.process(brownL * 3.0)
                        val murmurR = cafeLpR.process(brownR * 3.0 + whiteR * 0.25) -
                            cafeHpR.process(brownR * 3.0)
                        // 声部门控：随机音节包络叠加成交谈起伏
                        var voices = 0.0
                        for (v in 0 until 4) {
                            if (--voiceTimer[v] <= 0) {
                                voiceTimer[v] = (SAMPLE_RATE *
                                    (0.08 + random.nextDouble() * 0.35)).toInt()
                                voiceTarget[v] =
                                    if (random.nextDouble() < 0.62)
                                        0.25 + random.nextDouble() * 0.75
                                    else 0.0
                            }
                            voiceEnv[v] += (voiceTarget[v] - voiceEnv[v]) * 0.004
                            voices += voiceEnv[v]
                        }
                        val talkGain = 0.35 + voices * 0.22
                        outL = murmurL * talkGain + brownL * 0.35
                        outR = murmurR * talkGain + brownR * 0.35
                        // 偶发杯碟轻响
                        if (random.nextDouble() < 0.000012 && blips.size < 3) {
                            val f = 3600.0 + random.nextDouble() * 2400.0
                            blips.add(
                                Blip(
                                    phase = 0.0, freqStart = f, freqEnd = f * 0.98,
                                    remaining = (SAMPLE_RATE * 0.28).toInt(),
                                    total = (SAMPLE_RATE * 0.28).toInt(),
                                    pan = random.nextDouble() * 2 - 1,
                                    gain = 0.018 + random.nextDouble() * 0.02,
                                )
                            )
                        }
                    }
                    AmbientMode.OFF -> { /* 淡出中，静音 */ }
                }

                // 一次性事件音（水滴/杯响）
                if (blips.isNotEmpty()) {
                    val iter = blips.iterator()
                    while (iter.hasNext()) {
                        val b = iter.next()
                        val progress = 1.0 - b.remaining.toDouble() / b.total
                        val freq = b.freqStart + (b.freqEnd - b.freqStart) * progress
                        b.phase += 2 * PI * freq / SAMPLE_RATE
                        val env = exp(-progress * 5.0) * (1.0 - progress)
                        val s = sin(b.phase) * env * b.gain
                        outL += s * (0.5 - b.pan * 0.5)
                        outR += s * (0.5 + b.pan * 0.5)
                        if (--b.remaining <= 0) iter.remove()
                    }
                }

                val gain = modeGain * smoothVolume * 0.9
                buffer[frame * 2] =
                    (outL * gain).coerceIn(-1.0, 1.0).let { (it * 32767).toInt().toShort() }
                buffer[frame * 2 + 1] =
                    (outR * gain).coerceIn(-1.0, 1.0).let { (it * 32767).toInt().toShort() }
                sampleIndex++
            }

            try {
                val written = t.write(buffer, 0, buffer.size)
                if (written < 0) break
            } catch (e: Exception) {
                break
            }
        }
    }
}
