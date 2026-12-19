package com.xthlove.flymemusic.voice

import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

/**
 * sherpa-onnx 1.12.34 官方 AAR 直接调用桥（Apache-2.0，
 * app/libs/sherpa-onnx.aar，abiFilters 只打 arm64-v8a）。
 *
 * 此前用 Class.forName 反射按类名字符串加载配置类，release
 * R8 看不见这些引用，把 OnlineTransducerModelConfig 等类
 * 裁剪/改名，真机报「离线识别失败：…OnlineTransducerModelConfig」
 * （ClassNotFound 的 message 正是全限定类名），模型下得再全
 * 也进不去。现改为编译期直接引用官方 Kotlin API，R8 能追踪
 * 全部引用；proguard-rules.pro 另 keep com.k2fsa.sherpa.onnx.**
 * 防 JNI 按字段名/方法名回调被混淆。类名、构造与字段已按
 * 1.12.34 classes.jar javap 逐项核实：
 * - OnlineTransducerModelConfig(encoder, decoder, joiner)
 * - OnlineModelConfig(transducer, tokens, numThreads, debug, provider)
 * - EndpointRule(mustContainNonSilence, minTrailingSilence, minUtteranceLength)
 * - OnlineRecognizer(AssetManager?, OnlineRecognizerConfig).createStream(hotwords)
 * - OfflineSenseVoiceModelConfig(model, language, useInverseTextNormalization)
 * - Vad(AssetManager?, VadModelConfig)，字段 sileroVadModelConfig
 * 文件路径模式 AssetManager 传 null。模型按需下载，下完即用。
 */
object SherpaBridge {

    /** 引擎探活结果：可用，或不可用的人话原因。 */
    sealed interface Availability {
        data object Available : Availability
        data class Unavailable(val reason: String) : Availability
    }

    @Volatile
    private var cached: Availability? = null

    fun availability(): Availability {
        cached?.let { return it }
        val result = try {
            // 与 OfflineRecognizer/OnlineRecognizer/Vad 静态初始化
            // 加载的是同一 native 库；提前探活，缺库时给人话原因
            // 而不是等创建识别器时抛 UnsatisfiedLinkError。
            System.loadLibrary("sherpa-onnx-jni")
            Availability.Available
        } catch (e: UnsatisfiedLinkError) {
            Availability.Unavailable("离线识别引擎加载失败，识别先走系统语音")
        } catch (e: Throwable) {
            Availability.Unavailable(
                "离线识别引擎加载失败：${e.message ?: e.javaClass.simpleName}",
            )
        }
        // 只缓存成功；失败可能是库提取未完成等瞬时问题，
        // 下次探活重试，不把整个进程判死。
        if (result is Availability.Available) cached = result
        return result
    }

    fun isAvailable(): Boolean = availability() is Availability.Available

    private fun checkAvailable() {
        val availability = availability()
        if (availability is Availability.Unavailable) {
            throw IllegalStateException(availability.reason)
        }
    }

    private fun featureConfig() = FeatureConfig(
        sampleRate = 16000,
        featureDim = 80,
    )

    // ---------- SenseVoice 整句识别 ----------

    /** SenseVoice 识别器句柄；close 释放 native 资源。 */
    class SenseVoiceRecognizer internal constructor(
        private val recognizer: OfflineRecognizer,
    ) : AutoCloseable {
        /** 识别一段 16kHz 单声道 Float PCM（-1..1），返回文本。 */
        fun transcribe(samples: FloatArray, sampleRate: Int = 16000): String {
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(samples, sampleRate)
                recognizer.decode(stream)
                return recognizer.getResult(stream).text.trim()
            } finally {
                stream.release()
            }
        }

        override fun close() {
            recognizer.release()
        }
    }

    fun createSenseVoice(modelFile: File, tokensFile: File): SenseVoiceRecognizer {
        checkAvailable()
        val config = OfflineRecognizerConfig(
            featConfig = featureConfig(),
            modelConfig = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = modelFile.absolutePath,
                    language = "auto",
                    useInverseTextNormalization = true,
                ),
                tokens = tokensFile.absolutePath,
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
            decodingMethod = "greedy_search",
        )
        return SenseVoiceRecognizer(OfflineRecognizer(null, config))
    }

    // ---------- 流式 Zipformer ----------

    /** 流式识别句柄：喂 PCM、随时取 partial、端点后 reset。 */
    class StreamingRecognizer internal constructor(
        private val recognizer: OnlineRecognizer,
        private val stream: OnlineStream,
    ) : AutoCloseable {
        fun accept(samples: FloatArray, sampleRate: Int = 16000) {
            stream.acceptWaveform(samples, sampleRate)
            while (recognizer.isReady(stream)) {
                recognizer.decode(stream)
            }
        }

        /** 当前 partial 文本（边说边出字）。 */
        fun partialText(): String =
            recognizer.getResult(stream).text.trim()

        fun isEndpoint(): Boolean = recognizer.isEndpoint(stream)

        fun reset() {
            recognizer.reset(stream)
        }

        override fun close() {
            stream.release()
            recognizer.release()
        }
    }

    fun createStreaming(
        encoder: File,
        decoder: File,
        joiner: File,
        tokens: File,
    ): StreamingRecognizer {
        checkAvailable()
        val config = OnlineRecognizerConfig(
            featConfig = featureConfig(),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = encoder.absolutePath,
                    decoder = decoder.absolutePath,
                    joiner = joiner.absolutePath,
                ),
                tokens = tokens.absolutePath,
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
            endpointConfig = EndpointConfig(
                rule1 = EndpointRule(false, 2.4f, 0f),
                rule2 = EndpointRule(true, 1.2f, 0f),
                rule3 = EndpointRule(false, 0f, 20f),
            ),
            enableEndpoint = true,
            decodingMethod = "greedy_search",
        )
        val recognizer = OnlineRecognizer(null, config)
        return StreamingRecognizer(recognizer, recognizer.createStream(""))
    }

    // ---------- Silero VAD ----------

    /** Silero VAD 句柄：喂 PCM、取切好的语音段。 */
    class SileroVad internal constructor(
        private val vad: Vad,
    ) : AutoCloseable {
        fun accept(samples: FloatArray) {
            vad.acceptWaveform(samples)
        }

        fun isSpeechDetected(): Boolean = vad.isSpeechDetected()

        /** 取走已切好的语音段（无则 null）；每段 16kHz Float PCM。 */
        fun pollSegment(): FloatArray? {
            if (vad.empty()) return null
            val samples = vad.front().samples
            vad.pop()
            return samples.takeIf { it.isNotEmpty() }
        }

        /** 录音结束时把残段冲出来。 */
        fun flush() {
            vad.flush()
        }

        fun reset() {
            vad.reset()
            vad.clear()
        }

        override fun close() {
            vad.release()
        }
    }

    fun createVad(modelFile: File): SileroVad {
        checkAvailable()
        val config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = modelFile.absolutePath,
                threshold = 0.5f,
                minSilenceDuration = 0.6f,
                minSpeechDuration = 0.25f,
                windowSize = 512,
                maxSpeechDuration = 20f,
            ),
            sampleRate = 16000,
            numThreads = 1,
            provider = "cpu",
            debug = false,
        )
        return SileroVad(Vad(null, config))
    }
}
