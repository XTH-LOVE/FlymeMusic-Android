package com.xthlove.flymemusic.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.vinylEnabled
import com.xthlove.flymemusic.data.vinylIntensity
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/**
 * 41. 老歌黑胶复古音效状态（同进程单例）：设置层写、音频线程读。
 * 与 [ExperienceAudioState] 同一套路，@Volatile 改动对下一块 PCM
 * 即时生效，不需要重建音频链。
 */
object VinylEffectState {
    @Volatile var enabled: Boolean = false
    /** 强度 0..1：滚降深度 + 噪声密度/音量一起缩放。 */
    @Volatile var intensity: Float = 0.3f

    /** 冷启动/进设置页时从持久化设置同步一次。 */
    fun syncFrom(store: Store) {
        enabled = store.vinylEnabled
        intensity = store.vinylIntensity
    }
}

/** 设置层入口：写持久化 + 同步音频状态，UI 只调这里。 */
object VinylEffect {
    fun setEnabled(store: Store, on: Boolean) {
        store.vinylEnabled = on
        VinylEffectState.enabled = on
    }

    fun setIntensity(store: Store, value: Float) {
        store.vinylIntensity = value
        VinylEffectState.intensity = store.vinylIntensity
    }
}

/** RBJ 双二阶低通（单声道状态），黑胶高频滚降用。 */
private class VinylLowPass {
    private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0
    private var a1 = 0.0; private var a2 = 0.0
    private var x1 = 0.0; private var x2 = 0.0
    private var y1 = 0.0; private var y2 = 0.0

    fun set(sampleRate: Int, freqHz: Double, q: Double = 0.707) {
        val w = 2 * PI * freqHz.coerceIn(200.0, sampleRate * 0.45) / sampleRate
        val alpha = sin(w) / (2 * q)
        val cosW = cos(w)
        val a0 = 1 + alpha
        b0 = ((1 - cosW) / 2) / a0; b1 = (1 - cosW) / a0; b2 = b0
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
 * 41. 黑胶复古 PCM 处理器：与音乐在同一条音频链里混音
 * （不是独立 AudioTrack，所以暂停时没有 PCM 流入、噼啪声
 * 自然跟着停，不会在暂停时还滋滋响）。
 *
 * 实现（如实说明是合成做旧，不是真黑胶录音）：
 * - 频段做旧：左右声道各过一阶 RBJ 低通，截止频率随强度
 *   从约 12kHz 降到约 3.8kHz（高频滚降，老唱片的闷感）；
 *   再叠极轻的 tanh 饱和（强度缩放）模拟唱头/前级的
 *   偶次谐波染色，软削波防爆音。
 * - 噼啪噪声本地合成：泊松过程随机触发短脉冲
 *   （每帧小概率点火，脉冲是带随机极性、指数衰减的
 *   高通噪声爆点，左右声道独立触发模拟盘面划痕位置），
 *   触发密度与幅度随强度缩放；另有一层带通整形的
 *   持续盘面底噪（白噪声过 LP4k 减 LP400 的带通近似），
 *   音量很低，只在安静段落可闻。
 * - 没有做 wow/flutter（转速抖动）：那需要可变延迟线
 *   重采样，会引入延迟与音高漂移风险，本版不假装有。
 *
 * 接入（共享改动，见交付报告）：PlaybackService 的
 * setAudioProcessors 数组末尾加一个 VinylAudioProcessor()
 * 实例即可（建议排在 ExperienceAudioProcessor 之后，
 * 让做旧作用在最终听到的信号上）；服务 onCreate 时调
 * VinylEffectState.syncFrom(store) 读持久化初值。
 * 未接入前本处理器不参与播放，开关只落盘不发声——
 * 页面文案已如实标注，协调者接线后即生效。
 *
 * 始终 isActive（开关即时生效）；关闭时不处理、只拷自有
 * scratch 交出（零拷贝透传会让 Media3 跳过下游限幅器）。
 * 非 16bit/float PCM 原样拷贝；多于 2 声道只处理前两声道。
 */
class VinylAudioProcessor : AudioProcessor {
    private var inputFormat: AudioProcessor.AudioFormat =
        AudioProcessor.AudioFormat.NOT_SET
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    // 复用 scratch：旧版 getOutput 后 outputBuffer 置空、每块
    // PCM 都 allocateDirect 新缓冲，分配抖动会造成欠载杂音
    private var scratch: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    private val lpL = VinylLowPass()
    private val lpR = VinylLowPass()
    // 盘面底噪带通整形：一阶 LP 状态（左右各两级）
    private var noiseLpHiL = 0.0; private var noiseLpLoL = 0.0
    private var noiseLpHiR = 0.0; private var noiseLpLoR = 0.0
    // 噼啪脉冲衰减状态（左右独立）
    private var crackleL = 0.0; private var crackleR = 0.0
    private var crackleDecayL = 0.0; private var crackleDecayR = 0.0

    private val random = Random(System.nanoTime())
    private var configuredRate = 0
    private var configuredIntensity = -1f

    override fun configure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        if (configuredRate != inputAudioFormat.sampleRate) {
            configuredRate = inputAudioFormat.sampleRate
            configuredIntensity = -1f // 强制按新采样率重算滤波系数
        }
        resetStates() // 点歌新流清底噪/噼啪残留状态
        return inputAudioFormat
    }

    override fun isActive(): Boolean = true

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val channels = inputFormat.channelCount
        val encoding = inputFormat.encoding
        val processable = VinylEffectState.enabled && channels >= 1 &&
            (encoding == C.ENCODING_PCM_16BIT || encoding == C.ENCODING_PCM_FLOAT)

        if (!processable) {
            // 关时不处理，但恒拷自有 scratch（透传会跳过下游限幅）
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
        refreshFilterIfNeeded()
        if (encoding == C.ENCODING_PCM_16BIT) {
            process16(inputBuffer, channels)
        } else {
            processFloat(inputBuffer, channels)
        }
        outputBuffer.flip()
    }

    /** 强度变了才重算低通截止（音频线程内，避免每块重算三角函数）。 */
    private fun refreshFilterIfNeeded() {
        val intensity = VinylEffectState.intensity.coerceIn(0f, 1f)
        if (kotlin.math.abs(intensity - configuredIntensity) < 0.01f) return
        configuredIntensity = intensity
        // 截止 12kHz（轻）→ 3.8kHz（重）：对数插值，听感更均匀
        val cutoff = exp(
            kotlin.math.ln(12_000.0) +
                (kotlin.math.ln(3_800.0) - kotlin.math.ln(12_000.0)) * intensity,
        )
        val rate = configuredRate.takeIf { it > 0 } ?: 44_100
        lpL.set(rate, cutoff)
        // 右声道截止略低一点，模拟盘面左右磨损不完全一致
        lpR.set(rate, cutoff * 0.94)
    }

    /**
     * 一帧处理：音乐过低通做旧 + 饱和染色，再混入合成噪声。
     * [stereo] 为 false 时右声道不用（单声道只算左路）。
     */
    private fun processFrame(l: Float, r: Float, stereo: Boolean): Pair<Float, Float> {
        val intensity = VinylEffectState.intensity.coerceIn(0f, 1f).toDouble()
        val rate = (configuredRate.takeIf { it > 0 } ?: 44_100).toDouble()

        // 盘面底噪：白噪声带通整形（LP4k − LP400），一阶系数按采样率算
        val aHi = 1.0 - exp(-2 * PI * 4_000.0 / rate)
        val aLo = 1.0 - exp(-2 * PI * 400.0 / rate)
        val whiteL = random.nextDouble() * 2 - 1
        noiseLpHiL += aHi * (whiteL - noiseLpHiL)
        noiseLpLoL += aLo * (whiteL - noiseLpLoL)
        val surfaceL = (noiseLpHiL - noiseLpLoL) * 0.008 * intensity
        var surfaceR = 0.0
        if (stereo) {
            val whiteR = random.nextDouble() * 2 - 1
            noiseLpHiR += aHi * (whiteR - noiseLpHiR)
            noiseLpLoR += aLo * (whiteR - noiseLpLoR)
            surfaceR = (noiseLpHiR - noiseLpLoR) * 0.008 * intensity
        }

        // 噼啪脉冲：泊松点火。强度 0.5 时每声道约每秒 6~10 个可闻爆点，
        // 多数很小、偶尔一个大的（幅度分布取平方偏向小脉冲）。
        val fireP = intensity * 0.00022
        if (random.nextDouble() < fireP) {
            // 增益预算：噼啪幅度封顶约 0.20（旧 0.33 叠满幅音乐必爆）
            val amp = (0.02 + 0.18 * random.nextDouble().let { it * it }) * intensity
            crackleL = if (random.nextBoolean()) amp else -amp
            // 衰减时长 0.3~2.5ms：划痕越深拖得越长
            val durSamples = rate * (0.0003 + random.nextDouble() * 0.0022)
            crackleDecayL = exp(-1.0 / durSamples)
        }
        if (stereo && random.nextDouble() < fireP) {
            val amp = (0.02 + 0.18 * random.nextDouble().let { it * it }) * intensity
            crackleR = if (random.nextBoolean()) amp else -amp
            val durSamples = rate * (0.0003 + random.nextDouble() * 0.0022)
            crackleDecayR = exp(-1.0 / durSamples)
        }
        // 脉冲本体乘白噪声调制，避免纯指数衰减听起来像电子哔声
        val popL = crackleL * (0.55 + 0.45 * (random.nextDouble() * 2 - 1))
        crackleL *= crackleDecayL
        var popR = 0.0
        if (stereo) {
            popR = crackleR * (0.55 + 0.45 * (random.nextDouble() * 2 - 1))
            crackleR *= crackleDecayR
        }

        // 音乐做旧：低通滚降 + 轻饱和。饱和量随强度，干湿混合保住原动态
        val agedL = lpL.process(l.toDouble())
        val satL = tanh(agedL * (1.0 + 0.40 * intensity)) /
            tanh(1.0 + 0.40 * intensity)
        val outL = satL + surfaceL + popL
        if (!stereo) return softKneeClip(outL.toFloat()) to 0f
        val agedR = lpR.process(r.toDouble())
        val satR = tanh(agedR * (1.0 + 0.40 * intensity)) /
            tanh(1.0 + 0.40 * intensity)
        val outR = satR + surfaceR + popR
        // 双声道联动连续软膝（共用，天花板 0.89）：旧 softClip
        // 在 0.88 阈值处跳变约 +0.05，是杂音来源
        return softKneeClipPair(outL.toFloat(), outR.toFloat())
    }

    private fun process16(input: ByteBuffer, channels: Int) {
        input.order(ByteOrder.LITTLE_ENDIAN)
        outputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        while (input.remaining() >= 2 * channels) {
            val l = input.short / 32768f
            val r = if (channels >= 2) input.short / 32768f else 0f
            val extra = ShortArray((channels - 2).coerceAtLeast(0)) { input.short }
            val (ol, orr) = processFrame(l, r, channels >= 2)
            outputBuffer.putShort((ol.coerceIn(-1f, 1f) * 32767).toInt().toShort())
            if (channels >= 2) {
                outputBuffer.putShort((orr.coerceIn(-1f, 1f) * 32767).toInt().toShort())
            }
            for (s in extra) outputBuffer.putShort(s)
        }
        while (input.hasRemaining()) outputBuffer.put(input.get())
    }

    private fun processFloat(input: ByteBuffer, channels: Int) {
        input.order(ByteOrder.LITTLE_ENDIAN)
        outputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        while (input.remaining() >= 4 * channels) {
            val l = input.float
            val r = if (channels >= 2) input.float else 0f
            val extra = FloatArray((channels - 2).coerceAtLeast(0)) { input.float }
            val (ol, orr) = processFrame(l, r, channels >= 2)
            outputBuffer.putFloat(ol)
            if (channels >= 2) outputBuffer.putFloat(orr)
            for (f in extra) outputBuffer.putFloat(f)
        }
        while (input.hasRemaining()) outputBuffer.put(input.get())
    }

    private fun resetStates() {
        lpL.resetState(); lpR.resetState()
        noiseLpHiL = 0.0; noiseLpLoL = 0.0
        noiseLpHiR = 0.0; noiseLpLoR = 0.0
        crackleL = 0.0; crackleR = 0.0
    }

    override fun queueEndOfStream() { inputEnded = true }

    override fun getOutput(): ByteBuffer {
        val out = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return out
    }

    override fun isEnded(): Boolean =
        inputEnded && outputBuffer === AudioProcessor.EMPTY_BUFFER

    override fun flush() {
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        inputEnded = false
        resetStates()
    }

    override fun reset() {
        flush()
        inputFormat = AudioProcessor.AudioFormat.NOT_SET
        configuredRate = 0
        configuredIntensity = -1f
    }
}
