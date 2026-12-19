package com.xthlove.flymemusic.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** 人声处理模式（声道差分 mid/side，见 [ExperienceAudioProcessor]）。 */
enum class VocalMode(val id: String, val label: String) {
    OFF("off", "关闭"),
    VOCAL_BOOST("vocal", "人声增强"),
    KARAOKE("karaoke", "伴奏削弱"),
    ;

    companion object {
        fun fromId(id: String): VocalMode = entries.firstOrNull { it.id == id } ?: OFF
    }
}

/**
 * 体验组音频状态（同进程单例）：设置层写、音频线程读。
 * 全部 @Volatile，改动即时对下一块 PCM 生效，不需要重建音频链。
 */
object ExperienceAudioState {
    @Volatile var vocalMode: VocalMode = VocalMode.OFF
    @Volatile var vocalStrength: Float = 0.4f

    /**
     * 节拍抽头是否有人需要（AutoMix 开启时）。关时处理器不喂
     * 分析器、不拷贝 PCM——旧版无论开关每块 PCM 都拷贝+逐样本
     * 喂节拍，白耗电。PlayerController/服务按 autoMixEnabled 同步。
     */
    @Volatile var beatWanted: Boolean = false

    /** 节拍分析器：处理器旁路喂 PCM，AutoMix 读 BPM/相位。 */
    val beat = BeatAnalyzer()
}

/**
 * 节拍检测：PCM 能量 onset 包络 + 自相关估 BPM。
 *
 * 算法：单声道混音后按 1024 样本一跳算 RMS，能量正差分
 * （flux = max(0, rms - prevRms)）构成 onset 包络，保留最近
 * 约 45 秒；对包络做自相关，lag 对应 55..180 BPM，取归一化
 * 相关最高者为 BPM（置信度太低则返回 null，不硬凑）。
 * 相位：记录强 onset 时刻（样本时钟），按估算拍长外推下一拍。
 *
 * 限制（如实）：这是能量法，不是频谱/深度学习节拍跟踪；
 * 抒情慢歌、弱鼓点、变速段落估算会漂移或失败，AutoMix 失败时
 * 退化为不对齐的等功率交叉混音。样本时钟与播放位置之间有
 * 音频缓冲延迟（约 100~300ms，设备相关），相位对齐是近似的。
 */
class BeatAnalyzer {
    private var sampleRate = 44100
    private var hopEnergySum = 0.0
    private var hopCount = 0
    private var prevRms = 0f
    private var sampleClock = 0L // 已喂入的帧数（单声道计数）

    // onset 包络环形缓冲（每跳一个值）
    private val envelope = FloatArray(ENVELOPE_HOPS)
    private var envHead = 0 // 下一个写入位置
    private var envSize = 0

    // 强 onset 时刻（毫秒，样本时钟），只留最近若干个估相位
    private val onsetTimesMs = ArrayDeque<Long>()
    private var lastOnsetMs = -10_000L
    private var fluxMean = 0f

    @Volatile private var cachedBpm: Double? = null
    @Volatile private var cachedAtMs = 0L

    @Synchronized
    fun reset() {
        hopEnergySum = 0.0; hopCount = 0; prevRms = 0f
        sampleClock = 0; envHead = 0; envSize = 0
        onsetTimesMs.clear(); lastOnsetMs = -10_000L; fluxMean = 0f
        cachedBpm = null; cachedAtMs = 0L
    }

    @Synchronized
    fun setSampleRate(rate: Int) {
        if (rate > 0 && rate != sampleRate) {
            sampleRate = rate
            reset()
        }
    }

    /** 喂一帧单声道样本（音频线程调用，轻量）。 */
    @Synchronized
    fun feedMono(sample: Float) {
        hopEnergySum += (sample * sample).toDouble()
        hopCount++
        sampleClock++
        if (hopCount >= HOP_SAMPLES) {
            val rms = sqrt(hopEnergySum / hopCount).toFloat()
            hopEnergySum = 0.0; hopCount = 0
            val flux = max(0f, rms - prevRms)
            prevRms = rms * 0.92f + prevRms * 0.08f
            envelope[envHead] = flux
            envHead = (envHead + 1) % ENVELOPE_HOPS
            if (envSize < ENVELOPE_HOPS) envSize++
            fluxMean = fluxMean * 0.995f + flux * 0.005f
            // 强 onset：flux 显著高于近期均值且距上一 onset > 180ms（防双触发）
            val nowMs = sampleClock * 1000L / sampleRate
            if (flux > max(0.02f, fluxMean * 2.2f) && nowMs - lastOnsetMs > 180) {
                lastOnsetMs = nowMs
                onsetTimesMs.addLast(nowMs)
                while (onsetTimesMs.size > 32) onsetTimesMs.removeFirst()
            }
        }
    }

    private fun hopMs(): Double = HOP_SAMPLES * 1000.0 / sampleRate

    /**
     * 估算 BPM（55..180），数据不足（<8 秒）或置信度低返回 null。
     * 结果缓存 2 秒，避免主线程频繁自相关。
     */
    fun estimateBpm(): Double? {
        val now = System.currentTimeMillis()
        if (now - cachedAtMs < 2000) return cachedBpm
        val result = synchronized(this) { estimateBpmLocked() }
        cachedBpm = result
        cachedAtMs = now
        return result
    }

    private fun estimateBpmLocked(): Double? {
        val hopsPerSec = sampleRate.toDouble() / HOP_SAMPLES
        if (envSize < hopsPerSec * 8) return null
        // 展开环形缓冲为时间序，并减均值
        val n = envSize
        val env = FloatArray(n)
        var mean = 0f
        for (i in 0 until n) {
            val v = envelope[(envHead - n + i + ENVELOPE_HOPS * 2) % ENVELOPE_HOPS]
            env[i] = v; mean += v
        }
        mean /= n
        var energy = 0.0
        for (i in 0 until n) {
            env[i] -= mean
            energy += env[i].toDouble() * env[i]
        }
        if (energy <= 1e-9) return null
        val minLag = (60.0 / MAX_BPM * hopsPerSec).toInt().coerceAtLeast(2)
        val maxLag = (60.0 / MIN_BPM * hopsPerSec).toInt().coerceAtMost(n / 2)
        if (maxLag <= minLag) return null
        var bestLag = -1
        var bestCorr = 0.0
        for (lag in minLag..maxLag) {
            var corr = 0.0
            for (i in 0 until n - lag) corr += env[i].toDouble() * env[i + lag]
            corr /= (n - lag)
            // 轻微偏好中速区，抑制倍速/半速误判（120 BPM 附近权重最高）
            val bpm = 60.0 * hopsPerSec / lag
            val weight = 1.0 - 0.18 * abs(kotlin.math.ln(bpm / 112.0))
            val scored = corr * weight
            if (scored > bestCorr) {
                bestCorr = scored; bestLag = lag
            }
        }
        if (bestLag < 0) return null
        val confidence = bestCorr / (energy / n)
        if (confidence < 0.12) return null
        return 60.0 * hopsPerSec / bestLag
    }

    /**
     * 距下一估算节拍的毫秒数（0..拍长），无 BPM/无 onset 返回 null。
     * 以最近强 onset 为锚点按拍长外推；样本时钟换算到墙钟近似，
     * 调用方只把它当「等这么久再起混音」的近似对齐。
     */
    fun msUntilNextBeat(): Long? {
        val bpm = estimateBpm() ?: return null
        val beatMs = 60_000.0 / bpm
        val snapshot = synchronized(this) {
            val last = onsetTimesMs.lastOrNull()
            if (last == null) null else last to (sampleClock * 1000L / sampleRate)
        } ?: return null
        val anchor = snapshot.first
        val clockMs = snapshot.second
        val elapsed = (clockMs - anchor).toDouble()
        if (elapsed < 0) return null
        val phase = elapsed % beatMs
        return (beatMs - phase).toLong().coerceIn(0, beatMs.toLong())
    }

    private companion object {
        const val HOP_SAMPLES = 1024
        const val ENVELOPE_HOPS = 2048 // 44.1k 时约 47 秒
        const val MIN_BPM = 55.0
        const val MAX_BPM = 180.0
    }
}

/** RBJ 双二阶滤波器（低通/高通），单声道状态。 */
private class Biquad {
    private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0
    private var a1 = 0.0; private var a2 = 0.0
    private var x1 = 0.0; private var x2 = 0.0
    private var y1 = 0.0; private var y2 = 0.0

    fun setLowPass(sampleRate: Int, freqHz: Double, q: Double = 0.707) {
        val w = 2 * PI * freqHz / sampleRate
        val alpha = sin(w) / (2 * q)
        val cosW = cos(w)
        val a0 = 1 + alpha
        b0 = ((1 - cosW) / 2) / a0; b1 = (1 - cosW) / a0; b2 = b0
        a1 = (-2 * cosW) / a0; a2 = (1 - alpha) / a0
    }

    fun setHighPass(sampleRate: Int, freqHz: Double, q: Double = 0.707) {
        val w = 2 * PI * freqHz / sampleRate
        val alpha = sin(w) / (2 * q)
        val cosW = cos(w)
        val a0 = 1 + alpha
        b0 = ((1 + cosW) / 2) / a0; b1 = (-(1 + cosW)) / a0; b2 = b0
        a1 = (-2 * cosW) / a0; a2 = (1 - alpha) / a0
    }

    fun process(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }

    fun resetState() { x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0 }
}

/**
 * 体验组 PCM 处理器：人声增强 / 伴奏削弱（mid/side 声道差分）
 * + 节拍检测旁路抽头。挂在 PlaybackService 的音频链里，
 * 与响度测量处理器串联。
 *
 * 原理与限制（如实）：
 * - 人声通常混在正中央（左右声道相同），mid=(L+R)/2 以人声为主、
 *   side=(L-R)/2 以立体声伴奏为主。
 * - 人声增强：把 mid 的人声频段（高通 300Hz + 低通 3.4kHz）
 *   按强度叠加回左右声道，side 略收，人声更靠前；中央的
 *   鼓/贝斯/主奏乐器也会被一起抬，无法只抬人声。
 * - 伴奏削弱跟唱：衰减 mid 的中高频、保留 side 与 mid 低频
 *   （低通 160Hz 保住贝斯/底鼓），中央人声被压下去方便跟唱；
 *   带混响/合唱的人声、偏离中央的人声削不干净，单声道歌曲
 *   无 side 可留、直接透传（削了就没声）。这不是 AI 分轨，
 *   效果上限就是经典 OOPS 声道差分。
 * - 始终 isActive（开关即时生效、无需重建音频链）；关闭时
 *   不逐样本处理、只拷自有 scratch 交出（零拷贝透传会让
 *   Media3 跳过下游限幅器，全链禁用）；节拍有人需要
 *   （AutoMix）时只读 duplicate 抽头。人声开时才真正处理。
 *   非 16bit/float PCM 或单声道人声处理时原样拷贝。
 */
class ExperienceAudioProcessor : AudioProcessor {
    private var inputFormat: AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    // 复用 scratch：旧版 getOutput 后 outputBuffer 置空、每块
    // PCM 都 allocateDirect 新缓冲，分配抖动会造成欠载杂音
    private var scratch: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    // 人声频段提取：mid -> HP300 -> LP3400
    private val vocalHp = Biquad()
    private val vocalLp = Biquad()
    // 伴奏削弱保低频：mid -> LP160
    private val bassLp = Biquad()
    private var filtersReadyForRate = 0

    override fun configure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        ExperienceAudioState.beat.setSampleRate(inputAudioFormat.sampleRate)
        if (filtersReadyForRate != inputAudioFormat.sampleRate) {
            filtersReadyForRate = inputAudioFormat.sampleRate
            vocalHp.setHighPass(inputAudioFormat.sampleRate, 300.0)
            vocalLp.setLowPass(inputAudioFormat.sampleRate, 3400.0)
            bassLp.setLowPass(inputAudioFormat.sampleRate, 160.0)
        }
        // 每次 configure（点歌新流/格式切换）都清滤波残响，
        // 上一首的 biquad 状态不带进新歌开头炸响
        vocalHp.resetState(); vocalLp.resetState(); bassLp.resetState()
        return inputAudioFormat
    }

    override fun isActive(): Boolean = true

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val mode = ExperienceAudioState.vocalMode
        val channels = inputFormat.channelCount
        val encoding = inputFormat.encoding
        val processable = channels >= 2 &&
            (encoding == C.ENCODING_PCM_16BIT || encoding == C.ENCODING_PCM_FLOAT)

        if (!processable || mode == VocalMode.OFF) {
            // 节拍抽头只在 AutoMix 需要时做；恒拷自有 scratch
            // 交出（零拷贝透传会让 Media3 跳过下游限幅器）
            if (ExperienceAudioState.beatWanted) {
                tapBeat(inputBuffer.duplicate())
            }
            scratch = copyInputToScratch(inputBuffer, scratch)
            outputBuffer = scratch
            return
        }
        if (scratch.capacity() < inputBuffer.remaining()) {
            scratch = ByteBuffer.allocateDirect(inputBuffer.remaining())
                .order(ByteOrder.nativeOrder())
        }
        outputBuffer = scratch
        outputBuffer.clear()
        if (encoding == C.ENCODING_PCM_16BIT) {
            process16(inputBuffer, channels, mode)
        } else {
            processFloat(inputBuffer, channels, mode)
        }
        outputBuffer.flip()
    }

    /** 节拍抽头：解码单声道混音喂分析器（抽样喂入降开销）。 */
    private fun tapBeat(buffer: ByteBuffer) {
        val channels = inputFormat.channelCount.coerceAtLeast(1)
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        when (inputFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                while (buffer.remaining() >= 2 * channels) {
                    var sum = 0f
                    for (ch in 0 until channels) sum += buffer.short / 32768f
                    ExperienceAudioState.beat.feedMono(sum / channels)
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                while (buffer.remaining() >= 4 * channels) {
                    var sum = 0f
                    for (ch in 0 until channels) sum += buffer.float
                    ExperienceAudioState.beat.feedMono(sum / channels)
                }
            }
            else -> { /* 其他编码不抽头，AutoMix 退化为不对齐混音 */ }
        }
    }

    /** 单帧 mid/side 处理，返回处理后的左右声道。 */
    private fun processFrame(l: Float, r: Float, mode: VocalMode, strength: Float): Pair<Float, Float> {
        val mid = (l + r) * 0.5
        val side = (l - r) * 0.5
        val outL: Double
        val outR: Double
        when (mode) {
            VocalMode.VOCAL_BOOST -> {
                val vocalBand = vocalLp.process(vocalHp.process(mid))
                val sideGain = 1.0 - 0.25 * strength
                // 增益预算：叠加系数封顶 0.30（旧 0.45 满强度
                // 最坏约 +3.2dB），再过联动软膝天花板 0.89
                val boost = vocalBand * strength * 0.30
                outL = mid + side * sideGain + boost
                outR = mid - side * sideGain + boost
            }
            VocalMode.KARAOKE -> {
                val bass = bassLp.process(mid)
                val midRest = mid - bass
                val midGain = 1.0 - strength * 0.92
                val sideGain = 1.0 + 0.08 * strength // 增益预算封顶
                val center = bass + midRest * midGain
                outL = center + side * sideGain
                outR = center - side * sideGain
            }
            VocalMode.OFF -> {
                outL = l.toDouble(); outR = r.toDouble()
            }
        }
        // 双声道联动连续软膝（共用，天花板 0.89）：旧逐声道
        // softClip 在 0.85 阈值处跳变约 +0.05，是杂音来源
        return softKneeClipPair(outL.toFloat(), outR.toFloat())
    }

    private fun process16(input: ByteBuffer, channels: Int, mode: VocalMode) {
        input.order(ByteOrder.LITTLE_ENDIAN)
        outputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        val strength = ExperienceAudioState.vocalStrength
        while (input.remaining() >= 2 * channels) {
            val l = input.short / 32768f
            val r = input.short / 32768f
            // 多于 2 声道的其余声道原样透传
            val extra = ShortArray(channels - 2) { input.short }
            if (ExperienceAudioState.beatWanted) {
                ExperienceAudioState.beat.feedMono((l + r) * 0.5f)
            }
            val (ol, orr) = processFrame(l, r, mode, strength)
            outputBuffer.putShort((ol.coerceIn(-1f, 1f) * 32767).toInt().toShort())
            outputBuffer.putShort((orr.coerceIn(-1f, 1f) * 32767).toInt().toShort())
            for (s in extra) outputBuffer.putShort(s)
        }
        // 尾部不足一帧的字节原样拷过去，不丢数据
        while (input.hasRemaining()) outputBuffer.put(input.get())
    }

    private fun processFloat(input: ByteBuffer, channels: Int, mode: VocalMode) {
        input.order(ByteOrder.LITTLE_ENDIAN)
        outputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        val strength = ExperienceAudioState.vocalStrength
        while (input.remaining() >= 4 * channels) {
            val l = input.float
            val r = input.float
            val extra = FloatArray(channels - 2) { input.float }
            if (ExperienceAudioState.beatWanted) {
                ExperienceAudioState.beat.feedMono((l + r) * 0.5f)
            }
            val (ol, orr) = processFrame(l, r, mode, strength)
            outputBuffer.putFloat(ol)
            outputBuffer.putFloat(orr)
            for (f in extra) outputBuffer.putFloat(f)
        }
        while (input.hasRemaining()) outputBuffer.put(input.get())
    }

    override fun queueEndOfStream() { inputEnded = true }

    override fun getOutput(): ByteBuffer {
        val out = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return out
    }

    override fun isEnded(): Boolean = inputEnded && outputBuffer === AudioProcessor.EMPTY_BUFFER

    override fun flush() {
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        inputEnded = false
        vocalHp.resetState(); vocalLp.resetState(); bassLp.resetState()
    }

    override fun reset() {
        flush()
        inputFormat = AudioProcessor.AudioFormat.NOT_SET
        filtersReadyForRate = 0
    }
}
