package com.xthlove.flymemusic.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 一帧真实音频频谱（ExoPlayer PCM 旁路分析，非模拟动画）：
 * - [energy] 全频段 RMS 归一化 0..1（-42dBFS..0dBFS 对数映射）
 * - [bass] 低频段（约 30–160Hz）能量 0..1，鼓点主要落在这里
 * - [mid] 中频段（约 160–2000Hz，人声/旋律）
 * - [high] 高频段（约 2000–9000Hz，镲/空气感）
 * - [beat] 鼓点强度 0..1：仅在检出 onset 的那一帧为正，
 *   UI 侧做衰减包络；[beatAtMs] 为检出时刻（elapsedRealtime 口径由
 *   System.currentTimeMillis 近似，UI 只用相对衰减，不做绝对对齐）
 * - [seq] 帧序号，UI 判断是否有新数据（暂停/缓冲时不再增长）
 */
data class SpectrumFrame(
    val energy: Float = 0f,
    val bass: Float = 0f,
    val mid: Float = 0f,
    val high: Float = 0f,
    val beat: Float = 0f,
    val beatAtMs: Long = 0L,
    val seq: Long = 0L,
)

/**
 * 频谱总线：音频线程写、UI 线程读（同进程）。
 * StateFlow 发布节流到约 30fps（处理器内按样本数计），
 * UI 只在播放页可见时收集，离开即停，无常驻开销。
 */
object SpectrumBus {
    private val _frame = MutableStateFlow(SpectrumFrame())
    val frame: StateFlow<SpectrumFrame> = _frame

    /**
     * 频谱消费者计数（封面律动/心电图页/派对闪光灯）：没人看时
     * 处理器不做 FFT、不拷贝 PCM，后台播放零频谱开销。旧版只要
     * 开关开着就全程 FFT，哪怕在后台锁屏。消费者在可见/启用时
     * acquire、离开/停用时 release（引用计数，多消费者共存）。
     */
    @Volatile var consumers: Int = 0
        private set
    /** 后台也需要的消费者（派对闪光灯）：锁屏也要鼓点。 */
    @Volatile var backgroundConsumers: Int = 0
        private set

    @Synchronized fun acquire(background: Boolean = false) {
        consumers++
        if (background) backgroundConsumers++
    }
    @Synchronized fun release(background: Boolean = false) {
        consumers = (consumers - 1).coerceAtLeast(0)
        if (background) {
            backgroundConsumers = (backgroundConsumers - 1).coerceAtLeast(0)
        }
    }

    /** 现在是否值得做 FFT：有人看且在前台，或后台消费者在用。 */
    fun wanted(): Boolean =
        backgroundConsumers > 0 ||
            (consumers > 0 && PlaybackService.uiForeground)

    internal fun publish(frame: SpectrumFrame) {
        _frame.value = frame
    }
}

/**
 * 频谱/节拍分析处理器：PCM 原样拷贝交出，只旁路采样（与响度测量
 * 同一模式，见 PlaybackService.LoudnessMeasureProcessor）。
 * 不用 Android Visualizer，因此不需要 RECORD_AUDIO 权限
 * （Manifest 里的录音权限是语音输入用的，与本功能无关）。
 *
 * 算法：
 * - 多声道混单声道，攒满 1024 点做一次 Hann 窗 + 基-2 FFT
 *   （44.1kHz 下约 23ms 一帧、频率分辨率约 43Hz）；
 * - 三频段能量取频段内幅值均方根，dB 对数映射到 0..1，
 *   避免线性幅值下小音量段完全不动、大音量段顶格；
 * - 鼓点 = 低频能量谱通量 onset：低频能量相对其自适应均值
 *   （慢速 EMA）突增且超过绝对门限、距上次鼓点 ≥220ms 时触发，
 *   强度按突增倍数归一。安静段落/纯人声不会乱跳。
 *
 * 门控两层：开关关（[PlaybackService.spectrumEnabled]=false）时
 * isActive=false 整链跳过；开关开但无人看（SpectrumBus.consumers=0，
 * 如后台锁屏/不在播放页）时 queueInput 不做 FFT、只拷贝交出，
 * 消费者回来下一块 PCM 立即恢复（不依赖 flush 重建链）。
 */
class SpectrumAnalyzerProcessor : AudioProcessor {
    private var inputFormat: AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var scratch: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    // ---- 分析状态（仅音频线程访问；reset 从主线程调用，竞态只丢一帧） ----
    private val window = FloatArray(FFT_SIZE)
    private val re = FloatArray(FFT_SIZE)
    private val im = FloatArray(FFT_SIZE)
    private var filled = 0
    private var seq = 0L
    private var bassAvg = 0f          // 低频能量自适应均值（线性功率口径）
    private var lastBeatMs = 0L
    private var lastPublishMs = 0L

    init {
        for (i in 0 until FFT_SIZE) {
            window[i] = (0.5 - 0.5 * cos(2 * PI * i / (FFT_SIZE - 1))).toFloat()
        }
    }

    override fun configure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        filled = 0
        bassAvg = 0f
        return inputAudioFormat
    }

    override fun isActive(): Boolean =
        PlaybackService.spectrumEnabled &&
            (inputFormat.encoding == C.ENCODING_PCM_16BIT ||
                inputFormat.encoding == C.ENCODING_PCM_FLOAT)

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        // 无人看频谱（后台/不在播放页）：不 FFT
        if (SpectrumBus.wanted()) {
            analyze(inputBuffer.duplicate())
        } else {
            filled = 0 // 丢弃半帧，回来时不拼旧样本
        }
        // 恒拷自有 scratch：零拷贝透传会让 Media3 跳过下游限幅器
        scratch = copyInputToScratch(inputBuffer, scratch)
        outputBuffer = scratch
    }

    private fun analyze(buffer: ByteBuffer) {
        val channels = inputFormat.channelCount.coerceAtLeast(1)
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        when (inputFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                while (buffer.remaining() >= 2 * channels) {
                    var sum = 0f
                    for (ch in 0 until channels) sum += buffer.short / 32768f
                    pushSample(sum / channels)
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                while (buffer.remaining() >= 4 * channels) {
                    var sum = 0f
                    for (ch in 0 until channels) sum += buffer.float
                    pushSample((sum / channels).coerceIn(-1f, 1f))
                }
            }
            else -> return
        }
    }

    private fun pushSample(sample: Float) {
        re[filled] = sample
        im[filled] = 0f
        filled++
        if (filled >= FFT_SIZE) {
            filled = 0
            computeFrame()
        }
    }

    private fun computeFrame() {
        // Hann 窗（re 里暂存时域样本，乘窗后原地 FFT）
        for (i in 0 until FFT_SIZE) re[i] *= window[i]
        fft(re, im)

        val sampleRate = inputFormat.sampleRate.coerceAtLeast(8000)
        val binHz = sampleRate.toFloat() / FFT_SIZE
        fun bandPower(fromHz: Float, toHz: Float): Float {
            val from = max(1, (fromHz / binHz).toInt())
            val to = min(FFT_SIZE / 2 - 1, (toHz / binHz).toInt())
            if (to < from) return 0f
            var sum = 0.0
            for (k in from..to) {
                sum += (re[k] * re[k] + im[k] * im[k]).toDouble()
            }
            // 归一：单频满幅正弦的功率谱峰约 (N/4)^2（Hann 相干增益 0.5），
            // 除以 (N/4)^2 * 频段宽度近似得到 0..1 量级功率
            val norm = (FFT_SIZE / 4.0) * (FFT_SIZE / 4.0) * (to - from + 1)
            return (sum / norm).toFloat()
        }

        val bassP = bandPower(30f, 160f)
        val midP = bandPower(160f, 2000f)
        val highP = bandPower(2000f, 9000f)
        val totalP = bandPower(30f, 9000f)

        // 鼓点 onset：低频功率相对自适应均值突增。
        // 均值慢速跟随（约 1.5 秒时间常数），突增倍数越大鼓点越强。
        val now = System.currentTimeMillis()
        var beat = 0f
        if (bassAvg > 1e-7f && bassP > bassAvg * 1.9f && bassP > 0.004f &&
            now - lastBeatMs >= 220L
        ) {
            beat = ((bassP / bassAvg - 1.9f) / 2.6f).coerceIn(0.25f, 1f)
            lastBeatMs = now
        }
        bassAvg += (bassP - bassAvg) * 0.02f
        if (bassAvg < 1e-7f) bassAvg = bassP.coerceAtLeast(1e-7f)

        // 发布节流约 30fps；鼓点帧立即发布不被节流吞掉
        if (beat <= 0f && now - lastPublishMs < 33L) return
        lastPublishMs = now
        seq++
        SpectrumBus.publish(
            SpectrumFrame(
                energy = dbNorm(totalP),
                bass = dbNorm(bassP),
                mid = dbNorm(midP),
                high = dbNorm(highP),
                beat = beat,
                beatAtMs = if (beat > 0f) now else lastBeatMs,
                seq = seq,
            )
        )
    }

    /** 功率 → 0..1：-42dB..0dB 对数映射，弱信号也看得见动静。 */
    private fun dbNorm(power: Float): Float {
        if (power <= 1e-9f) return 0f
        val db = 10.0 * log10(power.toDouble())
        return ((db + 42.0) / 42.0).toFloat().coerceIn(0f, 1f)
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
        filled = 0
        bassAvg = 0f
    }

    override fun reset() {
        flush()
        inputFormat = AudioProcessor.AudioFormat.NOT_SET
    }

    companion object {
        private const val FFT_SIZE = 1024

        /** 迭代基-2 FFT（原地，长度须为 2 的幂）。 */
        internal fun fft(re: FloatArray, im: FloatArray) {
            val n = re.size
            // 位反转置换
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    var t = re[i]; re[i] = re[j]; re[j] = t
                    t = im[i]; im[i] = im[j]; im[j] = t
                }
            }
            var len = 2
            while (len <= n) {
                val ang = -2 * PI / len
                val wRe = cos(ang).toFloat()
                val wIm = sin(ang).toFloat()
                var i = 0
                while (i < n) {
                    var curRe = 1f
                    var curIm = 0f
                    val half = len / 2
                    for (k in 0 until half) {
                        val uRe = re[i + k]; val uIm = im[i + k]
                        val vRe = re[i + k + half] * curRe - im[i + k + half] * curIm
                        val vIm = re[i + k + half] * curIm + im[i + k + half] * curRe
                        re[i + k] = uRe + vRe; im[i + k] = uIm + vIm
                        re[i + k + half] = uRe - vRe; im[i + k + half] = uIm - vIm
                        val nextRe = curRe * wRe - curIm * wIm
                        curIm = curRe * wIm + curIm * wRe
                        curRe = nextRe
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }
}
