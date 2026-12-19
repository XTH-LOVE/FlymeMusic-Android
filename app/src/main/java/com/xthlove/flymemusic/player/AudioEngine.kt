package com.xthlove.flymemusic.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.floatOutputEnabled
import com.xthlove.flymemusic.data.stereoWidth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * 0.4.0 方案 E 音质引擎：Float PCM 输出 + 声场宽度 + 耳机分设备 EQ 的
 * 音频侧实现。设置键见 data/AudioEngineStore.kt，设置页入口见
 * ui/AudioEngineSettings.kt，开关调度与设备监听在 PlayerController，
 * 处理器挂载在 PlaybackService 的音频链：
 * [FloatGate] -> 响度测量 -> 频谱 -> 人声 -> [声场宽度] -> 黑胶。
 *
 * Float 输出的口径（如实）：
 * - Android/Media3 的浮点 PCM 是 32 位浮点（ENCODING_PCM_FLOAT），
 *   尾数 24 位有效精度，业内常称「24bit float」；本实现不把它
 *   冒充 24 位整数输出，设置页文案写明浮点口径。
 * - 源文件是 16 位（绝大多数 MP3/AAC/320k）时，转浮点不会凭空
 *   增加细节，好处在处理链：人声/声场等多次运算都在浮点域
 *   完成、最后才落到输出格式，量化损失更少。24/32 位源会被
 *   DefaultAudioSink 先压到 16 位再进本链（sink 自带浮点开时
 *   自定义链会被整条旁路，见 PlaybackService 说明），高位深
 *   精度保留不了，文案不冒充。
 * - 设备不支持浮点 AudioTrack 时能力检测不过，门控自动回落
 *   16bit，设置页显示的「实际输出」以处理器 configure 实测为准，
 *   不拿开关状态冒充实际格式。
 */

/** 处理器 configure 实测的实际格式（设置页「实际输出」数据源）。 */
data class ActualOutputFormat(
    /** 进入处理链的编码（解码器/sink 转换后的 PCM 编码）。 */
    val inputEncoding: Int,
    /** 处理链输出、送 AudioTrack 的编码。 */
    val outputEncoding: Int,
    val sampleRate: Int,
    val channelCount: Int,
    /** configure 当刻用户是否想要 Float（与实际可能不一致=已回落）。 */
    val floatDesired: Boolean,
    /** configure 当刻能力检测是否通过。 */
    val floatCapable: Boolean,
    val atMs: Long,
)

/** 当前识别到的耳机设备（null = 扬声器/无标识，走默认 EQ 档案）。 */
data class EqDeviceIdentity(
    /** 档案键：地址/名称的哈希或类型键，不含蓝牙 MAC 原文。 */
    val key: String,
    /** 显示名：蓝牙耳机名等，认不出时为类型名。 */
    val label: String,
    /** 类型名：蓝牙耳机/有线耳机/USB 耳机/助听器。 */
    val kind: String,
)

/** 设置页展示用的耳机 EQ 状态（当前设备 + 是否已有专属档案）。 */
data class EqDeviceStatus(
    val identity: EqDeviceIdentity?,
    val hasProfile: Boolean,
    val memoryEnabled: Boolean,
)

/**
 * 音质引擎状态（同进程单例）：设置层写、音频线程读。
 * 与 [ExperienceAudioState] 同一套路，@Volatile 改动对下一块 PCM /
 * 下一次链配置生效，不需要重建播放器。
 */
object AudioEngineState {
    /** 用户是否开启 Float 输出（持久化见 Store.floatOutputEnabled）。 */
    @Volatile var floatDesired: Boolean = false

    /**
     * 设备是否支持浮点 AudioTrack（[probeFloatCapability] 实测）。
     * 探测完成前为 false：宁可先回落 16bit，也不盲开浮点让
     * AudioTrack 创建失败导致无声。
     */
    @Volatile var floatCapable: Boolean = false

    /**
     * 已实测可建浮点轨的「采样率x声道数」组合（44.1/48k × 单/立体声
     * 逐个探测）。门控按当前流格式查表：没探过/探不过的组合
     * （如 96k、多声道）回落 16 位，不拿 48k 立体声的结论冒充
     * 所有格式都支持——FLAC 常见 44.1k，旧版只探 48k 立体声，
     * 44.1k 浮点轨建不出的机型会整链失败再熔断。
     */
    @Volatile var floatCapableFormats: Set<String> = emptySet()

    /** 当前流格式是否已实测支持浮点输出。 */
    fun floatCapableFor(sampleRate: Int, channelCount: Int): Boolean =
        "$sampleRate" + "x" + channelCount in floatCapableFormats

    /** 当前流格式是否真走浮点（想要 + 该格式实测支持 + 未熔断）。 */
    fun floatActiveFor(sampleRate: Int, channelCount: Int): Boolean =
        floatDesired && floatCapable && !floatBroken &&
            floatCapableFor(sampleRate, channelCount)

    /** 能力检测结论的人话说明（设置页展示）。 */
    @Volatile var floatCapabilityReason: String = "尚未检测设备浮点输出能力"

    /** 是否已实测过浮点能力（避免每次 connect 都建轨探测）。 */
    @Volatile var floatProbed: Boolean = false

    /**
     * 浮点链运行时失败熔断：configure/AudioTrack 建轨在真机上
     * 失败过一次就置位，本次会话内强制回落 16 位普通模式，
     * 保证开关开着也能播歌；用户重新拨动开关时清除再试。
     */
    @Volatile var floatBroken: Boolean = false

    /** 声场宽度 0..2，1 = 原声。 */
    @Volatile var stereoWidth: Float = 1f

    /** 当前是否真走浮点链（想要 + 设备支持 + 未熔断）。 */
    fun floatActive(): Boolean = floatDesired && floatCapable && !floatBroken

    private val _actualOutput = MutableStateFlow<ActualOutputFormat?>(null)

    /** 最近一次音频链配置的实际格式；从未播放过为 null。 */
    val actualOutput: StateFlow<ActualOutputFormat?> = _actualOutput

    private val _eqDeviceStatus = MutableStateFlow(
        EqDeviceStatus(identity = null, hasProfile = false, memoryEnabled = false),
    )

    /** 当前耳机识别与档案状态（PlayerController 设备监听维护）。 */
    val eqDeviceStatus: StateFlow<EqDeviceStatus> = _eqDeviceStatus

    internal fun publishActualOutput(format: ActualOutputFormat) {
        _actualOutput.value = format
    }

    internal fun publishEqDeviceStatus(status: EqDeviceStatus) {
        _eqDeviceStatus.value = status
    }

    /** 冷启动/进设置页时从持久化同步开关与声场（不含能力探测）。 */
    fun syncFromStore(store: Store) {
        floatDesired = store.floatOutputEnabled
        stereoWidth = store.stereoWidth
    }

    /**
     * 浮点输出能力实测：44.1/48kHz × 单/立体声逐个真建浮点
     * AudioTrack（不播放、建完即释放）验证系统接受该格式。
     * 只看 getMinBufferSize 不够——个别机型报得出缓冲却建不出轨。
     * 结果缓存进 [floatCapable]；设备切换后由调用方重新探测。
     * 注意：探测通过只保证 AudioTrack 接受浮点 PCM，系统混音器
     * 之后是否再降采样/转码（如蓝牙编码）应用层看不到，
     * 设置页文案已如实说明这一层。
     */
    fun probeFloatCapability(context: Context): Boolean {
        floatProbed = true
        val capable = mutableSetOf<String>()
        // 44.1/48k × 单/立体声逐个真建轨探测：采样率或声道不同，
        // 系统混音器接受与否可以不同，结论不能互相冒充。
        for (rate in intArrayOf(44_100, 48_000)) {
            for (channels in intArrayOf(1, 2)) {
                if (probeFloatTrack(rate, channels)) {
                    capable += "$rate" + "x" + channels
                }
            }
        }
        floatCapableFormats = capable
        floatCapable = capable.isNotEmpty()
        floatCapabilityReason = if (floatCapable) {
            "设备支持浮点 PCM 输出（" +
                capable.sorted().joinToString("、") {
                    it.replace("x1", " 单声道").replace("x2", " 立体声")
                } + "）"
        } else {
            "这台设备建不出浮点音频轨，已自动用 16 位"
        }
        return floatCapable
    }

    /** 真建一个浮点 AudioTrack（不播放、建完即释放）验该格式。 */
    private fun probeFloatTrack(sampleRate: Int, channels: Int): Boolean {
        val mask = if (channels == 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }
        val minBuffer = try {
            AudioTrack.getMinBufferSize(
                sampleRate, mask, AudioFormat.ENCODING_PCM_FLOAT,
            )
        } catch (_: Exception) {
            AudioTrack.ERROR
        }
        if (minBuffer <= 0) return false
        var track: AudioTrack? = null
        return try {
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(mask)
                        .build(),
                )
                .setBufferSizeInBytes(minBuffer)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.state == AudioTrack.STATE_INITIALIZED
        } catch (_: Exception) {
            false
        } finally {
            try { track?.release() } catch (_: Exception) { }
        }
    }

}

/** PCM 编码的人话标签（设置页实际格式展示）。 */
fun pcmEncodingLabel(encoding: Int): String = when (encoding) {
    C.ENCODING_PCM_8BIT -> "8 位 PCM"
    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> "16 位 PCM"
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> "24 位 PCM"
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> "32 位 PCM"
    C.ENCODING_PCM_FLOAT -> "Float PCM（32 位浮点，24 位有效精度）"
    else -> "非 PCM 直通（编码 $encoding）"
}

/** 是否线性 PCM（门控可转换的编码集合）。 */
internal fun isLinearPcm(encoding: Int): Boolean = encoding in intArrayOf(
    C.ENCODING_PCM_8BIT,
    C.ENCODING_PCM_16BIT,
    C.ENCODING_PCM_16BIT_BIG_ENDIAN,
    C.ENCODING_PCM_24BIT,
    C.ENCODING_PCM_24BIT_BIG_ENDIAN,
    C.ENCODING_PCM_32BIT,
    C.ENCODING_PCM_32BIT_BIG_ENDIAN,
    C.ENCODING_PCM_FLOAT,
)

/** 每样本字节数（非线性 PCM 返回 0）。 */
internal fun pcmBytesPerSample(encoding: Int): Int = when (encoding) {
    C.ENCODING_PCM_8BIT -> 1
    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN,
    C.ENCODING_PCM_FLOAT -> 4
    else -> 0
}

/** 读一个 PCM 样本并归一到 -1..1 浮点（纯函数，可单测）。 */
internal fun readPcmSampleAsFloat(buffer: ByteBuffer, encoding: Int): Float =
    when (encoding) {
        // 8 位 PCM 为无符号，中心 128
        C.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 0xFF) - 128) / 128f
        C.ENCODING_PCM_16BIT -> {
            buffer.order(ByteOrder.LITTLE_ENDIAN); buffer.short / 32768f
        }
        C.ENCODING_PCM_16BIT_BIG_ENDIAN -> {
            buffer.order(ByteOrder.BIG_ENDIAN); buffer.short / 32768f
        }
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
            val b0 = buffer.get().toInt() and 0xFF
            val b1 = buffer.get().toInt() and 0xFF
            val b2 = buffer.get().toInt() and 0xFF
            val raw = if (encoding == C.ENCODING_PCM_24BIT) {
                b0 or (b1 shl 8) or (b2 shl 16)
            } else {
                (b0 shl 16) or (b1 shl 8) or b2
            }
            // 符号扩展 24 -> 32 位
            ((raw shl 8) shr 8) / 8388608f
        }
        C.ENCODING_PCM_32BIT -> {
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            buffer.int.toFloat() / 2147483648f
        }
        C.ENCODING_PCM_32BIT_BIG_ENDIAN -> {
            buffer.order(ByteOrder.BIG_ENDIAN)
            buffer.int.toFloat() / 2147483648f
        }
        C.ENCODING_PCM_FLOAT -> {
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            // NaN/Inf/超满幅浮点样本直接净化，防解码异常炸声
            val v = buffer.float
            if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
        }
        else -> 0f
    }

/** 浮点样本写成 16 位 PCM（四舍五入+钳位；不加抖动，16 位源往返无损）。 */
internal fun floatToPcm16(sample: Float): Short =
    (sample.coerceIn(-1f, 1f) * 32768f).roundToInt()
        .coerceIn(-32768, 32767).toShort()

/**
 * 把输入整块拷进处理器自有 scratch 并返回（消费输入）。
 *
 * 全链禁用零拷贝透传（outputBuffer = inputBuffer）：Media3 的
 * AudioProcessingPipeline 以「输出缓冲与输入同一对象」判断本级
 * 未产出新数据，会跳过/错位下游处理器——链上只要有一级透传，
 * 排在它后面的限幅器等就可能整块不跑，FLAC 满幅峰值直达
 * AudioTrack 爆音。每级恒交自有缓冲，下游恒被调用；代价是
 * 每块多一次内存拷贝（PCM 块通常几 KB，可忽略）。
 */
internal fun copyInputToScratch(
    inputBuffer: ByteBuffer,
    scratch: ByteBuffer,
): ByteBuffer {
    val needed = inputBuffer.remaining()
    val out = if (scratch.capacity() < needed) {
        ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
    } else {
        scratch
    }
    out.clear()
    out.put(inputBuffer)
    out.flip()
    return out
}

/** 软膝膝点：以下原样通过。 */
internal const val SOFT_KNEE = 0.80f

/** 软膝/限幅天花板：-1dB，给后级 EQ/响度留余量。 */
internal const val AUDIO_CEILING = 0.89f

/**
 * 连续软膝削波（全链共用，替代三处各自的 softClip）。
 *
 * 旧三处都是「阈值内原样、阈值外 tanh 公式」，且公式在阈值
 * 处不连续：0.85 处跳到约 0.90、0.88 处跳到约 0.93，样本
 * 跨过阈值就是一步台阶，满幅 FLAC 峰值区反复跨越 = 杂音。
 * 本式膝点以下原样，以上 knee+(ceiling-knee)*tanh((|x|-knee)/
 * (ceiling-knee))：在膝点函数值与导数都连续（导数恒 1 接上），
 * 渐近天花板 [AUDIO_CEILING]，永不硬削波。NaN/Inf 净化为 0。
 */
internal fun softKneeClip(x: Float): Float {
    if (!x.isFinite()) return 0f
    val a = abs(x)
    if (a <= SOFT_KNEE) return x
    val compressed = SOFT_KNEE + (AUDIO_CEILING - SOFT_KNEE) *
        tanh((a - SOFT_KNEE) / (AUDIO_CEILING - SOFT_KNEE))
    return if (x < 0) -compressed else compressed
}

internal fun softKneeClip(x: Double): Double =
    softKneeClip(x.toFloat()).toDouble()

/**
 * 双声道联动软膝：按两声道峰值算同一增益缩放，声像不漂移
 * （逐声道独立削波会把中央人声推偏）。峰值在膝点内原样返回。
 */
internal fun softKneeClipPair(l: Float, r: Float): Pair<Float, Float> {
    val peak = maxOf(
        if (l.isFinite()) abs(l) else 0f,
        if (r.isFinite()) abs(r) else 0f,
    )
    if (peak <= SOFT_KNEE) {
        return (if (l.isFinite()) l else 0f) to
            (if (r.isFinite()) r else 0f)
    }
    val gain = softKneeClip(peak) / peak
    return (if (l.isFinite()) l * gain else 0f) to
        (if (r.isFinite()) r * gain else 0f)
}

/**
 * Float 格式门控处理器（音频链首位）：按开关+能力决定整链格式。
 *
 * - 想要 Float 且设备支持：输出 Float PCM。输入已是浮点
 *   （sink 已转换）时原样拷贝；输入是整数 PCM 时逐样本转换，
 *   24/32 位源精度保留进浮点域，不先压到 16 位。
 * - 关或不支持：输出 16 位 PCM。输入已是 16 位时原样拷贝；输入是浮点/高位深
 *   时降到 16 位（回落路径真实生效，不是只改显示）。
 * - 非线性 PCM（透传编码）原样拷贝，不假装能转。
 *
 * 始终 isActive：格式在 configure 时定版，开关切换在下一次
 * 链配置（切歌/重新播放）生效，设置页文案已说明。configure
 * 同时把实际输入/输出格式发布给设置页展示。
 */
class FloatGateProcessor : AudioProcessor {
    private var inputFormat: AudioProcessor.AudioFormat =
        AudioProcessor.AudioFormat.NOT_SET
    private var outputEncoding: Int = C.ENCODING_PCM_16BIT
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var scratch: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    override fun configure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        val desired = AudioEngineState.floatDesired
        val capable = AudioEngineState.floatCapable
        outputEncoding = when {
            !isLinearPcm(inputAudioFormat.encoding) -> inputAudioFormat.encoding
            // 按当前流采样率/声道查实测表：没探过/探不过的组合
            // （96k、多声道、44.1k 建不出轨的机型）回落 16 位
            AudioEngineState.floatActiveFor(
                inputAudioFormat.sampleRate,
                inputAudioFormat.channelCount,
            ) -> C.ENCODING_PCM_FLOAT
            else -> C.ENCODING_PCM_16BIT
        }
        AudioEngineState.publishActualOutput(
            ActualOutputFormat(
                inputEncoding = inputAudioFormat.encoding,
                outputEncoding = outputEncoding,
                sampleRate = inputAudioFormat.sampleRate,
                channelCount = inputAudioFormat.channelCount,
                floatDesired = desired,
                floatCapable = capable,
                atMs = System.currentTimeMillis(),
            ),
        )
        return AudioProcessor.AudioFormat(
            inputAudioFormat.sampleRate,
            inputAudioFormat.channelCount,
            outputEncoding,
        )
    }

    override fun isActive(): Boolean = true

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val inEncoding = inputFormat.encoding
        if (inEncoding == outputEncoding) {
            // 同格式也恒拷自有 scratch：零拷贝透传会让 Media3
            // 跳过下游限幅器（见 copyInputToScratch）
            scratch = copyInputToScratch(inputBuffer, scratch)
            outputBuffer = scratch
            return
        }
        val inBytes = pcmBytesPerSample(inEncoding)
        val outBytes = pcmBytesPerSample(outputEncoding)
        if (inBytes == 0 || outBytes == 0) {
            scratch = copyInputToScratch(inputBuffer, scratch)
            outputBuffer = scratch
            return
        }
        val sampleCount = inputBuffer.remaining() / inBytes
        val needed = sampleCount * outBytes
        if (scratch.capacity() < needed) {
            scratch = ByteBuffer.allocateDirect(needed)
                .order(ByteOrder.nativeOrder())
        }
        scratch.clear()
        scratch.order(ByteOrder.LITTLE_ENDIAN)
        repeat(sampleCount) {
            val sample = readPcmSampleAsFloat(inputBuffer, inEncoding)
            if (outputEncoding == C.ENCODING_PCM_FLOAT) {
                scratch.putFloat(sample)
            } else {
                scratch.putShort(floatToPcm16(sample))
            }
        }
        // 尾部不足一个样本的字节丢弃：解码器输出本应帧对齐，
        // 格式已变时原样拷贝尾字节只会拼出噪声样本。
        scratch.flip()
        outputBuffer = scratch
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
    }

    override fun reset() {
        flush()
        inputFormat = AudioProcessor.AudioFormat.NOT_SET
    }
}

/** 单帧声场宽度（mid/side）：width 0=单声道，1=原样，2=差异翻倍。 */
internal fun stereoWidthFrame(l: Float, r: Float, width: Float): Pair<Float, Float> {
    val mid = (l + r) * 0.5f
    val side = (l - r) * 0.5f * width
    return (mid + side) to (mid - side)
}

/**
 * 声场宽度处理器：mid/side 缩放左右差异。
 *
 * - 宽度 = 1（原声）时不逐样本运算，但仍拷自有 scratch 交出
 *   （零拷贝透传会让 Media3 跳过下游限幅器，全链禁用）。
 * - 拖动滑杆即时生效：宽度系数按约 10ms 时间常数平滑跟随，
 *   防逐块跳变出拉链噪声；回到 1 且平滑收敛后恢复原声拷贝。
 * - 加宽增益预算：1/sqrt(w) 补偿 + 联动软膝天花板 0.89；
 *   中央人声在极端加宽时会发虚，这是 mid/side 的固有取舍，
 *   设置页文案已说明。单声道/非 16 位与浮点 PCM 原样拷贝；
 *   多于 2 声道只处理前两声道，其余透传。
 */
class StereoWidthProcessor : AudioProcessor {
    private var inputFormat: AudioProcessor.AudioFormat =
        AudioProcessor.AudioFormat.NOT_SET
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var scratch: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    /** 当前实际宽度（平滑跟随目标值，音频线程独占）。 */
    private var currentWidth = 1f

    /** 每帧平滑系数（configure 按采样率算，约 10ms 收敛）。 */
    private var smoothAlpha = 0.01f

    override fun configure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        val rate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        smoothAlpha = (1.0 - exp(-1.0 / (rate * 0.01))).toFloat()
        // 新链配置直接对齐目标宽度，避免切歌后从旧宽度慢慢爬
        currentWidth = AudioEngineState.stereoWidth
        return inputAudioFormat
    }

    override fun isActive(): Boolean = true

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val target = AudioEngineState.stereoWidth.coerceIn(0f, 2f)
        val channels = inputFormat.channelCount
        val encoding = inputFormat.encoding
        val processable = channels >= 2 &&
            (encoding == C.ENCODING_PCM_16BIT ||
                encoding == C.ENCODING_PCM_FLOAT)
        if (!processable || (target == 1f && abs(currentWidth - 1f) < 0.0005f)) {
            if (target == 1f) currentWidth = 1f
            // 原声也恒拷自有 scratch（零拷贝透传会跳过下游限幅）
            scratch = copyInputToScratch(inputBuffer, scratch)
            outputBuffer = scratch
            return
        }
        if (scratch.capacity() < inputBuffer.remaining()) {
            scratch = ByteBuffer.allocateDirect(inputBuffer.remaining())
                .order(ByteOrder.nativeOrder())
        }
        scratch.clear()
        if (encoding == C.ENCODING_PCM_16BIT) {
            process16(inputBuffer, channels, target)
        } else {
            processFloat(inputBuffer, channels, target)
        }
        scratch.flip()
        outputBuffer = scratch
    }

    /** 平滑推进一步宽度并返回本帧实际值。 */
    private fun nextWidth(target: Float): Float {
        currentWidth += (target - currentWidth) * smoothAlpha
        if (abs(target - currentWidth) < 0.0005f) currentWidth = target
        return currentWidth
    }

    /**
     * 一帧声场处理 + 增益预算：加宽 w>1 时最坏增益约 w 倍
     * （纯侧信号），先乘 1/sqrt(w) 补偿封顶，再过双声道联动
     * 软膝（天花板 0.89），不把满幅峰值顶爆交给限幅器硬扛。
     */
    private fun widthFrame(l: Float, r: Float, target: Float): Pair<Float, Float> {
        val width = nextWidth(target)
        val (ol, orr) = stereoWidthFrame(l, r, width)
        val comp = if (width > 1f) 1f / kotlin.math.sqrt(width) else 1f
        return softKneeClipPair(ol * comp, orr * comp)
    }

    private fun process16(input: ByteBuffer, channels: Int, target: Float) {
        input.order(ByteOrder.LITTLE_ENDIAN)
        scratch.order(ByteOrder.LITTLE_ENDIAN)
        while (input.remaining() >= 2 * channels) {
            val l = input.short / 32768f
            val r = input.short / 32768f
            val extra = ShortArray(channels - 2) { input.short }
            val (ol, orr) = widthFrame(l, r, target)
            scratch.putShort(floatToPcm16(ol))
            scratch.putShort(floatToPcm16(orr))
            for (s in extra) scratch.putShort(s)
        }
        while (input.hasRemaining()) scratch.put(input.get())
    }

    private fun processFloat(input: ByteBuffer, channels: Int, target: Float) {
        input.order(ByteOrder.LITTLE_ENDIAN)
        scratch.order(ByteOrder.LITTLE_ENDIAN)
        while (input.remaining() >= 4 * channels) {
            val l = input.float
            val r = input.float
            val extra = FloatArray(channels - 2) { input.float }
            val (ol, orr) = widthFrame(l, r, target)
            scratch.putFloat(ol)
            scratch.putFloat(orr)
            for (f in extra) scratch.putFloat(f)
        }
        while (input.hasRemaining()) scratch.put(input.get())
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
    }

    override fun reset() {
        flush()
        inputFormat = AudioProcessor.AudioFormat.NOT_SET
        currentWidth = 1f
    }
}


/**
 * 新流淡入防爆音处理器（限幅器之前）：点歌/切歌/seek 后音频链
 * flush 或重新 configure（采样率/声道/Float 格式切换）时，
 * 新流首块 PCM 从 0 平滑爬升约 120ms 再满幅。
 *
 * 治「点歌突然特别大杂音、退出重进好」：旧链状态（滤波器
 * 残响、格式切换瞬间的新旧样本拼接、解码器首帧满幅）在
 * 新流开头直接满幅输出就是一声炸响/持续刺耳；淡入把这段
 * 过渡压掉，正常歌曲开头 120ms 听感无损。爬升完成后
 * 原样拷贝交出（透传会跳过下游限幅，全链禁用）。flush 与 configure 都重新武装，
 * 覆盖点歌新流与格式重挂两条路径。
 */
class StreamFadeInProcessor : AudioProcessor {
    private var inputFormat: AudioProcessor.AudioFormat =
        AudioProcessor.AudioFormat.NOT_SET
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var scratch: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    /** 本次淡入总帧数与已爬升帧数（音频线程独占）。 */
    private var rampTotalFrames = 0
    private var rampDoneFrames = 0

    override fun configure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        armRamp()
        return inputAudioFormat
    }

    private fun armRamp() {
        val rate = inputFormat.sampleRate.coerceAtLeast(8000)
        rampTotalFrames = rate * RAMP_MS / 1000
        rampDoneFrames = 0
    }

    override fun isActive(): Boolean =
        inputFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputFormat.encoding == C.ENCODING_PCM_FLOAT

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        if (rampDoneFrames >= rampTotalFrames) {
            // 爬升完成也恒拷自有 scratch（透传会跳过下游限幅）
            scratch = copyInputToScratch(inputBuffer, scratch)
            outputBuffer = scratch
            return
        }
        val channels = inputFormat.channelCount.coerceAtLeast(1)
        val encoding = inputFormat.encoding
        if (scratch.capacity() < inputBuffer.remaining()) {
            scratch = ByteBuffer.allocateDirect(inputBuffer.remaining())
                .order(ByteOrder.nativeOrder())
        }
        scratch.clear()
        scratch.order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        if (encoding == C.ENCODING_PCM_16BIT) {
            while (inputBuffer.remaining() >= 2 * channels) {
                val g = nextGain()
                repeat(channels) {
                    scratch.putShort(
                        floatToPcm16(inputBuffer.short / 32768f * g),
                    )
                }
            }
        } else {
            while (inputBuffer.remaining() >= 4 * channels) {
                val g = nextGain()
                repeat(channels) {
                    val v = inputBuffer.float
                    scratch.putFloat(if (v.isFinite()) v * g else 0f)
                }
            }
        }
        while (inputBuffer.hasRemaining()) scratch.put(inputBuffer.get())
        scratch.flip()
        outputBuffer = scratch
    }

    /** smoothstep 爬升：起步与收尾都平缓，无拉链噪声。 */
    private fun nextGain(): Float {
        if (rampDoneFrames >= rampTotalFrames) return 1f
        rampDoneFrames++
        val t = rampDoneFrames.toFloat() / rampTotalFrames
        return t * t * (3f - 2f * t)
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
        armRamp() // 点歌/seek 新流重新淡入
    }

    override fun reset() {
        flush()
        inputFormat = AudioProcessor.AudioFormat.NOT_SET
    }

    private companion object {
        const val RAMP_MS = 120
    }
}

/**
 * 安全限幅器（音频链末位，默认恒开）：防 EQ/响度/人声/声场/
 * 黑胶增益叠加把信号顶过满幅削波出杂音。
 *
 * 旧版问题：膝点 0.70 太低，FLAC 满幅母带峰值常年在 0.7~1.0，
 * 几乎每块都被逐样本 tanh 压缩，等于常开失真器；且峰值
 * ≤0.70 时零拷贝透传，Media3 以同对象判未产出、可能跳过
 * 下游。现改为包络限幅：
 * - 阈值/天花板 0.89（-1dB，给后级 EQ/响度留余量）：峰值
 *   包络在阈值内增益恒 1，原声不动；
 * - 超阈时按包络算增益衰减（快攻约 1ms、释放约 120ms），
 *   双声道（及多声道）联动同一增益，声像不漂移；包络跟随
 *   而非逐样本削波，峰值区不产生台阶/谐波杂音；
 * - 攻击瞬间增益直接对齐目标（见 frameGain），输出永不超
 *   0.89；不再叠软膝二次压缩——天花板内逐位直通，全关时
 *   整链（门控/人声/声场/黑胶关时恒拷贝、淡入后拷贝）与
 *   原文件逐位一致，可作直通验证路径；
 * - 恒写自有 scratch 交出，绝不透传输入缓冲；
 * - NaN/Inf 样本净化为 0（滤波器状态异常时不炸耳）。
 *
 * 系统 EQ/LoudnessEnhancer 在 PCM 链之后（audiofx 会话级），
 * 限幅器管不到那一段——那边的增益预算在 PlayerController
 * 封顶（EQ ±6dB 且 preamp 全额补偿、响度正增益 ≤+1dB，
 * 与本天花板 -1dB 余量对齐）。
 */
class SafetyLimiterProcessor : AudioProcessor {
    private var inputFormat: AudioProcessor.AudioFormat =
        AudioProcessor.AudioFormat.NOT_SET
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var scratch: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    /** 峰值包络（音频线程独占，flush/configure 清零）。 */
    private var envelope = 0f

    /** 当前限幅增益 0..1（平滑跟随目标，防增益跳变拉链噪声）。 */
    private var gain = 1f
    private var attackAlpha = 0.02f
    private var releaseAlpha = 0.0002f

    /** 一帧样本复用数组（音频线程零分配，configure 按声道数定容）。 */
    private var frame = FloatArray(2)

    override fun configure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        val rate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        // 快攻 1ms 抓峰、释放 120ms 平滑回升（按帧计）
        attackAlpha = (1.0 - exp(-1.0 / (rate * 0.001))).toFloat()
        releaseAlpha = (1.0 - exp(-1.0 / (rate * 0.120))).toFloat()
        envelope = 0f
        gain = 1f
        frame = FloatArray(inputAudioFormat.channelCount.coerceAtLeast(1))
        return inputAudioFormat
    }

    override fun isActive(): Boolean =
        inputFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputFormat.encoding == C.ENCODING_PCM_FLOAT

    /**
     * 一帧联动增益：包络快攻慢放跟随帧峰值，目标增益 =
     * min(1, 天花板/包络)；增益下降用快攻系数、回升用释放
     * 系数平滑。返回本帧实际增益。
     */
    private fun frameGain(framePeak: Float): Float {
        val peak = if (framePeak.isFinite()) framePeak else 0f
        envelope = if (peak > envelope) {
            envelope + (peak - envelope) * attackAlpha.coerceAtLeast(0.5f)
        } else {
            envelope + (peak - envelope) * releaseAlpha
        }
        // 包络至少跟上本帧峰值的一半以上，攻击不漏峰
        if (peak > envelope) envelope = peak
        val target = if (envelope > AUDIO_CEILING) {
            AUDIO_CEILING / envelope
        } else {
            1f
        }
        gain = if (target < gain) {
            gain + (target - gain) * attackAlpha.coerceAtLeast(0.5f)
        } else {
            gain + (target - gain) * releaseAlpha
        }
        if (target < gain && peak * gain > AUDIO_CEILING) {
            // 攻击瞬间直接对齐目标，宁可增益一步到位也不漏峰爆音；
            // 释放仍平滑，听感上是限幅器正常抓峰
            gain = target
        }
        return gain
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val encoding = inputFormat.encoding
        val channels = inputFormat.channelCount.coerceAtLeast(1)
        if (frame.size < channels) frame = FloatArray(channels)
        if (scratch.capacity() < inputBuffer.remaining()) {
            scratch = ByteBuffer.allocateDirect(inputBuffer.remaining())
                .order(ByteOrder.nativeOrder())
        }
        scratch.clear()
        scratch.order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        if (encoding == C.ENCODING_PCM_16BIT) {
            while (inputBuffer.remaining() >= 2 * channels) {
                for (i in 0 until channels) {
                    frame[i] = inputBuffer.short / 32768f
                }
                var peak = 0f
                for (i in 0 until channels) peak = maxOf(peak, abs(frame[i]))
                val g = frameGain(peak)
                // 只乘包络增益、不再叠软膝：旧版增益已把峰值压到
                // 天花板后又过 0.80 膝点二次压缩，满幅段等于常开
                // 失真器（用户实证「后面还是有噪音」）。包络增益
                // 保证 peak*g<=天花板，天花板内 g=1 逐位直通。
                for (i in 0 until channels) {
                    scratch.putShort(floatToPcm16(frame[i] * g))
                }
            }
        } else {
            while (inputBuffer.remaining() >= 4 * channels) {
                for (i in 0 until channels) {
                    val v = inputBuffer.float
                    frame[i] = if (v.isFinite()) v else 0f
                }
                var peak = 0f
                for (i in 0 until channels) peak = maxOf(peak, abs(frame[i]))
                val g = frameGain(peak)
                // 同 16 位分支：只乘包络增益，天花板内逐位直通
                for (i in 0 until channels) {
                    scratch.putFloat(frame[i] * g)
                }
            }
        }
        while (inputBuffer.hasRemaining()) scratch.put(inputBuffer.get())
        scratch.flip()
        outputBuffer = scratch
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
        envelope = 0f
        gain = 1f
    }

    override fun reset() {
        flush()
        inputFormat = AudioProcessor.AudioFormat.NOT_SET
    }
}

/** 设备标识哈希（档案键用，不存蓝牙 MAC/地址原文）。 */
internal fun eqDeviceKeyHash(raw: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(raw.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }.take(16)
}

/**
 * 识别当前耳机设备（分设备 EQ 档案键）。
 *
 * 识别口径（如实）：应用层拿不到 MediaTrack 的真实路由设备
 * （DefaultAudioSink 不对外暴露 AudioTrack），这里按系统输出
 * 设备列表的优先级推断媒体路由：蓝牙/BLE > USB > 有线 > 助听器，
 * 与系统默认媒体路由一致；多设备同时连接且用户手动改过路由时
 * 可能认错，设置页会显示当前识别结果供核对。
 *
 * 标识强度：蓝牙/USB 有地址时按地址哈希区分（同型号两副耳机
 * 能分开）；只有名字时按名字哈希；有线耳机系统不给标识，
 * 只能按类型记一份（换一副有线耳机共用档案，文案已说明）。
 * 扬声器/听筒/认不出返回 null，调用方用默认档案。
 */
fun identifyEqDevice(context: Context): EqDeviceIdentity? {
    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        ?: return null
    val devices = try {
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    } catch (_: Exception) {
        return null
    }
    fun priority(type: Int): Int = when (type) {
        AudioDeviceInfo.TYPE_BLE_HEADSET -> 0
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> 1
        AudioDeviceInfo.TYPE_USB_HEADSET -> 2
        AudioDeviceInfo.TYPE_USB_DEVICE -> 3
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> 4
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> 5
        AudioDeviceInfo.TYPE_HEARING_AID -> 6
        else -> Int.MAX_VALUE
    }
    fun kindOf(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "蓝牙耳机"
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB 耳机"
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "有线耳机"
        AudioDeviceInfo.TYPE_HEARING_AID -> "助听器"
        else -> "耳机"
    }
    val device = devices
        .filter { priority(it.type) != Int.MAX_VALUE }
        .minByOrNull { priority(it.type) }
        ?: return null
    val kind = kindOf(device.type)
    val product = device.productName?.toString()?.trim().orEmpty()
    val label = product.ifBlank { kind }
    val address = if (Build.VERSION.SDK_INT >= 28) {
        try { device.address?.trim().orEmpty() } catch (_: Exception) { "" }
    } else {
        ""
    }
    val key = when {
        address.isNotBlank() ->
            "dev:" + eqDeviceKeyHash("${device.type}:$address")
        device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ->
            "wired:${device.type}"
        product.isNotBlank() ->
            "name:" + eqDeviceKeyHash("${device.type}:$product")
        else -> "type:${device.type}"
    }
    return EqDeviceIdentity(key = key, label = label, kind = kind)
}

/**
 * 浮点感知的音频处理器链（修「点了音质引擎后所有歌播放不了」）。
 *
 * 根因：DefaultAudioSink.setAudioProcessors 用的默认链把自定义
 * 处理器排在 Media3 自带的 SilenceSkipping + Sonic 之前，而这两个
 * 处理器的 configure 只接受 16 位 PCM、见到浮点直接抛
 * UnhandledAudioFormatException——且 AudioProcessingPipeline 对
 * 每个处理器都调 configure（isActive=false 也调）。FloatGate 一
 * 输出浮点，整链配置必失败，每首歌都报播放错误。
 *
 * 修法：自备 AudioProcessorChain，getAudioProcessors 按当前模式
 * 组链（sink 每次 configure 都重新取）：
 * - 浮点模式：只挂自定义处理器（门控/响度/频谱/人声/声场/黑胶，
 *   全部支持浮点），摘掉 SilenceSkipping/Sonic；倍速改由
 *   AudioTrack 播放参数承担（PlaybackService 开
 *   setEnableAudioTrackPlaybackParams），静音跳过本应用走
 *   SilenceSkipEngine 的 seek 逻辑、不依赖该处理器。
 * - 普通模式：自定义 + SilenceSkipping + Sonic，与旧版完全一致。
 * 浮点链运行时失败时 [AudioEngineState.floatBroken] 熔断，
 * 下一次 configure 自动回到普通模式，开关不影响播歌。
 */
class FloatAwareAudioProcessorChain(
    private val customProcessors: Array<AudioProcessor>,
) : AudioProcessorChain {

    private val silenceSkipping = SilenceSkippingAudioProcessor()
    private val sonic = SonicAudioProcessor()

    /**
     * 本次 configure 定版的模式快照：FloatGate 的输出格式在
     * configure 时定版，链的倍速/静音跳过/时长修正必须与它
     * 同一口径。旧版 apply* 实时读 floatActive，播放中拨
     * 开关后门控还是旧格式、链却按新模式走（Sonic 收到浮点
     * 输入/倍速双算/静音跳过误判），状态不一致。
     */
    @Volatile private var configuredFloatActive: Boolean = false

    override fun getAudioProcessors(): Array<AudioProcessor> {
        configuredFloatActive = AudioEngineState.floatActive()
        return audioProcessorChainFor(
            floatActive = configuredFloatActive,
            custom = customProcessors,
            silenceSkipping = silenceSkipping,
            sonic = sonic,
        )
    }

    override fun applyPlaybackParameters(
        playbackParameters: PlaybackParameters,
    ): PlaybackParameters {
        if (configuredFloatActive) {
            // Sonic 不在浮点链里：倍速由 AudioTrack 播放参数承担，
            // 这里把 Sonic 复位，防切回普通模式时残留旧倍速叠加
            sonic.setSpeed(1f)
            sonic.setPitch(1f)
            return playbackParameters
        }
        sonic.setSpeed(playbackParameters.speed)
        sonic.setPitch(playbackParameters.pitch)
        return playbackParameters
    }

    override fun applySkipSilenceEnabled(enabled: Boolean): Boolean {
        // 浮点链没有 SilenceSkipping：如实回报未启用，
        // sink 据此不做静音跳过的位置修正
        val effective = enabled && !configuredFloatActive
        silenceSkipping.setEnabled(effective)
        return effective
    }

    override fun getMediaDuration(playoutDurationUs: Long): Long =
        if (configuredFloatActive) playoutDurationUs
        else sonic.getMediaDuration(playoutDurationUs)

    override fun getSkippedOutputFrameCount(): Long =
        silenceSkipping.skippedFrames
}

/**
 * 按模式组链（纯函数，可单测）：浮点模式绝不能包含只认 16 位的
 * SilenceSkipping/Sonic，否则整链 configure 抛错、全歌不可播。
 */
internal fun audioProcessorChainFor(
    floatActive: Boolean,
    custom: Array<AudioProcessor>,
    silenceSkipping: AudioProcessor,
    sonic: AudioProcessor,
): Array<AudioProcessor> =
    if (floatActive) custom.copyOf()
    else custom + arrayOf(silenceSkipping, sonic)

/** 浮点链是否应熔断回落：浮点模式下音频轨/处理器类错误才熔断。 */
internal fun shouldBreakFloatChain(
    floatActive: Boolean,
    errorCode: Int,
): Boolean = floatActive && (
    // 音频轨错误族（5000 段：unspecified/init/write/offload）
    // 全熔断：旧版只认 init/write 两个码，浮点链在真机上以
    // unspecified/offload 码失败时不熔断，重试还是同一条
    // 浮点链、所有歌播不了。解码格式超能力/不支持同理
    // （浮点格式被 sink/解码器拒绝时常见）。
    errorCode in 5000..5999 ||
        errorCode ==
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
        errorCode ==
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
    )
