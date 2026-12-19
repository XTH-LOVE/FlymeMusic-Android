package com.xthlove.flymemusic.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.data.Store
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/** 离线识别引擎种类（界面标注用，如实说清在用哪个）。 */
enum class AsrEngineKind(val label: String) {
    STREAMING("离线流式识别"),
    SENSE_VOICE("离线 SenseVoice"),
}

sealed interface OfflineAsrEvent {
    /** 流式 partial（边说边出字）；SenseVoice 模式不发假 partial。 */
    data class Partial(val text: String) : OfflineAsrEvent

    /** 一句说完的最终文本。 */
    data class Final(val text: String) : OfflineAsrEvent

    /** 麦克风电平 0..1（动画用，真实 RMS）。 */
    data class Level(val level: Float) : OfflineAsrEvent

    data class Error(val message: String) : OfflineAsrEvent

    /** 会话结束（停止/出错后必发一次）。 */
    data object Ended : OfflineAsrEvent
}

/** 离线识别就绪判定：就绪（带引擎种类）或不就绪（人话原因+缺哪个包）。 */
sealed interface OfflineAsrReadiness {
    data class Ready(val kind: AsrEngineKind) : OfflineAsrReadiness
    data class NotReady(
        val reason: String,
        /** 缺的模型包（引导下载用）；引擎本身缺失时为 null。 */
        val missingPack: VoiceModelPack?,
        val engineMissing: Boolean,
    ) : OfflineAsrReadiness
}

/**
 * 能量端点检测（纯逻辑）：Silero VAD 模型没下时给 SenseVoice
 * 兜底断句。口径如实：这是音量阈值法，不是 Silero，
 * 界面/日志不冒充；噪声底自适应，静音持续够久判说完。
 */
class EnergyEndpoint(
    private val silenceMs: Long = 900,
    private val minSpeechMs: Long = 250,
    private val frameMs: Long = 32,
) {
    private var noiseFloor = 0.004f
    private var speechMs = 0L
    private var silenceRunMs = 0L
    var inSpeech: Boolean = false
        private set

    /**
     * 喂一帧 RMS（0..1）。返回 true 表示一句说完（端点到达），
     * 调用方应取走累积音频识别并 [reset]。
     */
    fun onFrame(rms: Float): Boolean {
        val threshold = maxOf(0.018f, noiseFloor * 3.5f)
        val loud = rms > threshold
        if (!inSpeech) {
            // 非语音期更新噪声底（慢速 EMA，防把说话声学成底噪）
            noiseFloor = noiseFloor * 0.97f + rms * 0.03f
            if (loud) {
                inSpeech = true
                speechMs = frameMs
                silenceRunMs = 0
            }
            return false
        }
        speechMs += frameMs
        if (loud) {
            silenceRunMs = 0
        } else {
            silenceRunMs += frameMs
        }
        return speechMs >= minSpeechMs && silenceRunMs >= silenceMs
    }

    fun reset() {
        inSpeech = false
        speechMs = 0
        silenceRunMs = 0
    }
}

/**
 * 离线语音识别会话：AudioRecord 16kHz 单声道采集 →
 * 流式 Zipformer（partial 逐字）或 SenseVoice+Silero VAD
 * （整句 final；VAD 模型缺失时能量端点兜底）。
 *
 * 前置条件由调用方保证：录音首次确认门禁 + RECORD_AUDIO
 * 权限已授予（本类再验一次，缺失发 Error 不假装在听）。
 * 模型/引擎不就绪时 [readiness] 如实报告，[start] 直接失败。
 * 同一时刻只允许一个会话（麦克风独占），并发启动后到者报错。
 */
class OfflineAsrSession(context: Context) {

    private val appContext = context.applicationContext
    private val models = VoiceModelStore.get(appContext)
    private val store = Store(appContext)
    private val running = AtomicBoolean(false)
    @Volatile
    private var stopRequested = false
    @Volatile
    private var finalizeOnStop = true
    private var recordThread: Thread? = null
    private val decodeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "flyme-voice-decode").apply { isDaemon = true }
    }

    fun readiness(): OfflineAsrReadiness {
        val availability = SherpaBridge.availability()
        if (availability is SherpaBridge.Availability.Unavailable) {
            return OfflineAsrReadiness.NotReady(
                reason = availability.reason,
                missingPack = null,
                engineMissing = true,
            )
        }
        val mode = store.voiceAsrMode
        val streamingReady = models.isReady(VoiceModelPack.ZIPFORMER_STREAM)
        val senseReady = models.isReady(VoiceModelPack.SENSE_VOICE)
        return when (mode) {
            // 选的模式包没下、另一包已下：直接用已下载的，
            // 不让用户下了模型还被模式挡住走系统识别。
            "streaming" -> if (streamingReady) {
                OfflineAsrReadiness.Ready(AsrEngineKind.STREAMING)
            } else if (senseReady) {
                OfflineAsrReadiness.Ready(AsrEngineKind.SENSE_VOICE)
            } else {
                OfflineAsrReadiness.NotReady(
                    "流式模型还没下载，下载后就能边说边出字",
                    VoiceModelPack.ZIPFORMER_STREAM,
                    engineMissing = false,
                )
            }
            "sensevoice" -> if (senseReady) {
                OfflineAsrReadiness.Ready(AsrEngineKind.SENSE_VOICE)
            } else if (streamingReady) {
                OfflineAsrReadiness.Ready(AsrEngineKind.STREAMING)
            } else {
                OfflineAsrReadiness.NotReady(
                    "SenseVoice 模型还没下载",
                    VoiceModelPack.SENSE_VOICE,
                    engineMissing = false,
                )
            }
            else -> when {
                streamingReady ->
                    OfflineAsrReadiness.Ready(AsrEngineKind.STREAMING)
                senseReady ->
                    OfflineAsrReadiness.Ready(AsrEngineKind.SENSE_VOICE)
                else -> OfflineAsrReadiness.NotReady(
                    "离线语音模型还没下载，下载后不用联网也能识别",
                    VoiceModelPack.ZIPFORMER_STREAM,
                    engineMissing = false,
                )
            }
        }
    }

    val isRunning: Boolean get() = running.get()

    /**
     * 开始聆听。事件在录音/解码线程回调，调用方自行切主线程。
     * 返回 false 表示没启动（不就绪/无权限/已有会话），
     * 原因同时经 [OfflineAsrEvent.Error] 发出。
     */
    fun start(onEvent: (OfflineAsrEvent) -> Unit): Boolean {
        val readiness = readiness()
        if (readiness is OfflineAsrReadiness.NotReady) {
            onEvent(OfflineAsrEvent.Error(readiness.reason))
            onEvent(OfflineAsrEvent.Ended)
            return false
        }
        val kind = (readiness as OfflineAsrReadiness.Ready).kind
        if (ContextCompat.checkSelfPermission(
                appContext, Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            onEvent(OfflineAsrEvent.Error("没有麦克风权限，无法离线识别"))
            onEvent(OfflineAsrEvent.Ended)
            return false
        }
        if (!running.compareAndSet(false, true)) {
            onEvent(OfflineAsrEvent.Error("语音识别正忙，稍等一下再试"))
            onEvent(OfflineAsrEvent.Ended)
            return false
        }
        stopRequested = false
        finalizeOnStop = true
        recordThread = Thread({
            try {
                when (kind) {
                    AsrEngineKind.STREAMING -> runStreaming(onEvent)
                    AsrEngineKind.SENSE_VOICE -> runSenseVoice(onEvent)
                }
            } catch (e: SecurityException) {
                onEvent(OfflineAsrEvent.Error("没有麦克风权限，无法离线识别"))
            } catch (e: Exception) {
                onEvent(
                    OfflineAsrEvent.Error(
                        "离线识别失败：${e.message ?: "引擎异常"}",
                    ),
                )
            } finally {
                running.set(false)
                onEvent(OfflineAsrEvent.Ended)
            }
        }, "flyme-voice-record").apply {
            isDaemon = true
            start()
        }
        return true
    }

    /** 停止聆听；finalize=true 时把已说的话作为 Final 发出。 */
    fun stop(finalize: Boolean = true) {
        finalizeOnStop = finalize
        stopRequested = true
    }

    // ---------- 采集 ----------

    private fun openRecorder(): AudioRecord {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer, SAMPLE_RATE), // 1 秒缓冲，解码卡顿不丢音
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IllegalStateException("麦克风打开失败，可能被其他应用占用")
        }
        return recorder
    }

    /** 读一帧 512 采样（32ms）；返回 null 表示已请求停止。 */
    private fun readFrame(
        recorder: AudioRecord,
        buffer: ShortArray,
    ): FloatArray? {
        var filled = 0
        while (filled < buffer.size) {
            if (stopRequested) return null
            val n = recorder.read(buffer, filled, buffer.size - filled)
            if (n < 0) throw IllegalStateException("麦克风读取失败")
            filled += n
        }
        return FloatArray(buffer.size) { buffer[it] / 32768f }
    }

    private fun rmsOf(samples: FloatArray): Float {
        var sum = 0.0
        for (s in samples) sum += s * s
        return sqrt(sum / samples.size).toFloat()
    }

    private fun emitLevel(
        onEvent: (OfflineAsrEvent) -> Unit,
        samples: FloatArray,
        lastAt: LongArray,
    ) {
        val now = System.currentTimeMillis()
        if (now - lastAt[0] < 90) return
        lastAt[0] = now
        // RMS 0.25 左右即大声说话，映射到 0..1 供动画
        onEvent(OfflineAsrEvent.Level((rmsOf(samples) * 4f).coerceIn(0f, 1f)))
    }

    // ---------- 流式 Zipformer ----------

    private fun runStreaming(onEvent: (OfflineAsrEvent) -> Unit) {
        val pack = VoiceModelPack.ZIPFORMER_STREAM
        val encoder = models.pickFile(pack, Regex("encoder.*\\.onnx"))
        val decoder = models.pickFile(pack, Regex("decoder.*\\.onnx"))
        val joiner = models.pickFile(pack, Regex("joiner.*\\.onnx"))
        val tokens = models.pickFile(pack, Regex("tokens\\.txt"))
        if (encoder == null || decoder == null || joiner == null ||
            tokens == null
        ) {
            throw IllegalStateException("流式模型文件不全，去模型管理页重新下载")
        }
        SherpaBridge.createStreaming(encoder, decoder, joiner, tokens).use { rec ->
            val recorder = openRecorder()
            try {
                recorder.startRecording()
                val buffer = ShortArray(FRAME_SAMPLES)
                val levelAt = longArrayOf(0L)
                var lastPartial = ""
                while (!stopRequested) {
                    val frame = readFrame(recorder, buffer) ?: break
                    emitLevel(onEvent, frame, levelAt)
                    rec.accept(frame, SAMPLE_RATE)
                    val partial = rec.partialText()
                    if (partial != lastPartial) {
                        lastPartial = partial
                        if (partial.isNotBlank()) {
                            onEvent(OfflineAsrEvent.Partial(partial))
                        }
                    }
                    if (rec.isEndpoint()) {
                        val text = rec.partialText()
                        rec.reset()
                        lastPartial = ""
                        if (text.isNotBlank()) {
                            onEvent(OfflineAsrEvent.Final(text))
                        }
                    }
                }
                if (finalizeOnStop) {
                    // 尾音补 0.3 秒静音让解码器吐完最后一字
                    rec.accept(FloatArray(SAMPLE_RATE * 3 / 10), SAMPLE_RATE)
                    val text = rec.partialText()
                    if (text.isNotBlank()) {
                        onEvent(OfflineAsrEvent.Final(text))
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
            }
        }
    }

    // ---------- SenseVoice + VAD ----------

    private fun runSenseVoice(onEvent: (OfflineAsrEvent) -> Unit) {
        val pack = VoiceModelPack.SENSE_VOICE
        val model = models.pickFile(pack, Regex("model(\\.int8)?\\.onnx"))
        val tokens = models.pickFile(pack, Regex("tokens\\.txt"))
        if (model == null || tokens == null) {
            throw IllegalStateException("SenseVoice 模型文件不全，去模型管理页重新下载")
        }
        val vadFile = models.pickFile(
            VoiceModelPack.SILERO_VAD, Regex("silero_vad\\.onnx"),
        )
        SherpaBridge.createSenseVoice(model, tokens).use { rec ->
            val vad = vadFile?.let {
                runCatching { SherpaBridge.createVad(it) }.getOrNull()
            }
            try {
                val recorder = openRecorder()
                try {
                    recorder.startRecording()
                    val buffer = ShortArray(FRAME_SAMPLES)
                    val levelAt = longArrayOf(0L)
                    val endpoint = EnergyEndpoint()
                    val segment = mutableListOf<Float>()
                    var segmentSamples = 0

                    fun submitSegment(samples: FloatArray) {
                        if (samples.size < SAMPLE_RATE / 4) return // <0.25s 噪声
                        decodeExecutor.execute {
                            val text = runCatching {
                                rec.transcribe(samples, SAMPLE_RATE)
                            }.getOrElse { e ->
                                onEvent(
                                    OfflineAsrEvent.Error(
                                        "离线识别失败：${e.message ?: "引擎异常"}",
                                    ),
                                )
                                ""
                            }
                            if (text.isNotBlank()) {
                                onEvent(OfflineAsrEvent.Final(text))
                            }
                        }
                    }

                    while (!stopRequested) {
                        val frame = readFrame(recorder, buffer) ?: break
                        emitLevel(onEvent, frame, levelAt)
                        if (vad != null) {
                            vad.accept(frame)
                            while (true) {
                                val seg = vad.pollSegment() ?: break
                                submitSegment(seg)
                            }
                        } else {
                            // 能量端点兜底（Silero 未下载时，如实降级）
                            if (endpoint.inSpeech || rmsOf(frame) > 0.018f) {
                                for (s in frame) segment.add(s)
                                segmentSamples += frame.size
                            }
                            val ended = endpoint.onFrame(rmsOf(frame))
                            if (ended || segmentSamples >= SAMPLE_RATE * 20) {
                                submitSegment(segment.toFloatArray())
                                segment.clear()
                                segmentSamples = 0
                                endpoint.reset()
                            }
                        }
                    }
                    if (finalizeOnStop) {
                        if (vad != null) {
                            vad.flush()
                            while (true) {
                                val seg = vad.pollSegment() ?: break
                                submitSegment(seg)
                            }
                        } else if (segment.isNotEmpty()) {
                            submitSegment(segment.toFloatArray())
                            segment.clear()
                        }
                        // 等最后一句解码完再结束会话（上限 15 秒）
                        val latch = java.util.concurrent.CountDownLatch(1)
                        decodeExecutor.execute { latch.countDown() }
                        latch.await(15, java.util.concurrent.TimeUnit.SECONDS)
                    }
                } finally {
                    runCatching { recorder.stop() }
                    recorder.release()
                }
            } finally {
                vad?.close()
            }
        }
    }

    private fun MutableList<Float>.toFloatArray(): FloatArray =
        FloatArray(size) { this[it] }

    companion object {
        const val SAMPLE_RATE = 16000
        /** 512 采样 = 32ms，与 Silero VAD 窗口一致。 */
        const val FRAME_SAMPLES = 512
    }
}
