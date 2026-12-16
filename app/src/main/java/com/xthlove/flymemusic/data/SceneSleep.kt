package com.xthlove.flymemusic.data

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.xthlove.flymemusic.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * 12. 睡眠电台：定时渐弱 + 本地合成环境音（独立小模块，
 * 与体验组环境音互不依赖，类名带 Scene 前缀防冲突）。
 *
 * 环境音全部本地实时合成（滤波噪声），不下载、不占存储：
 * 雨声=高通感噪声+随机雨滴颗粒；海浪=低通噪声+慢呼吸包络；
 * 林风=带通感噪声+阵风包络；白噪=平坦噪声。
 *
 * 音乐渐弱：PlayerController 没有公开的音量接口，本模块按
 * STREAM_MUSIC 系统媒体音量做渐弱并在结束/取消时恢复原音量。
 * 代价（如实写在页面上）：渐弱期间系统媒体音量会被改动，
 * 其他 App 的媒体声也会跟着变小；恢复后回到开始前的值。
 * 若协调者后续给 PlayerController 加 setVolumeFactor，
 * 把 [SceneSleepSession] 里的 AudioManager 换掉即可，接口不变。
 */
enum class SceneAmbient(val id: String, val label: String, val hint: String) {
    NONE("none", "无环境音", "只定时渐弱音乐"),
    RAIN("rain", "雨声", "本地合成的窗外雨"),
    OCEAN("ocean", "海浪", "本地合成的慢呼吸海浪"),
    WIND("wind", "林风", "本地合成的阵阵林风"),
    WHITE("white", "白噪", "本地合成的平坦白噪音");

    companion object {
        fun fromId(id: String) = entries.firstOrNull { it.id == id } ?: NONE
    }
}

/** 环境音合成器：一条后台协程往 AudioTrack 流式写 PCM16 单声道。 */
class SceneAmbientSynth {
    private var job: Job? = null
    private var track: AudioTrack? = null

    @Volatile var volume: Float = 0.5f // 0..1，会话渐弱时同步调低

    fun start(kind: SceneAmbient, scope: CoroutineScope) {
        stop()
        if (kind == SceneAmbient.NONE) return
        val sampleRate = 22_050
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val at = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build())
                .setBufferSizeInBytes(maxOf(minBuf, sampleRate)) // 约 0.5 秒
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            return // 设备不支持时静默无环境音，定时渐弱仍工作
        }
        track = at
        at.play()
        job = scope.launch(Dispatchers.Default) {
            val rnd = Random(System.nanoTime())
            var lp1 = 0.0; var lp2 = 0.0; var hpPrevIn = 0.0; var hpPrevOut = 0.0
            var phase = 0.0
            var dropEnv = 0.0; var dropFreq = 0.0; var dropPhase = 0.0
            val chunk = ShortArray(1024)
            while (isActive) {
                for (i in chunk.indices) {
                    val white = rnd.nextDouble() * 2 - 1
                    // 两级一阶低通（系数越小越闷）
                    lp1 += 0.08 * (white - lp1)
                    lp2 += 0.02 * (white - lp2)
                    // 一阶高通（去低频轰鸣，雨声用）
                    val hp = 0.92 * (hpPrevOut + white - hpPrevIn)
                    hpPrevIn = white; hpPrevOut = hp
                    phase += 1.0 / sampleRate
                    val sample = when (kind) {
                        SceneAmbient.RAIN -> {
                            // 随机雨滴颗粒：短促衰减的正弦啁啾
                            if (dropEnv <= 0.001 && rnd.nextDouble() < 0.0006) {
                                dropEnv = 0.5 + rnd.nextDouble() * 0.5
                                dropFreq = 1400 + rnd.nextDouble() * 1800
                                dropPhase = 0.0
                            }
                            dropPhase += 2 * PI * dropFreq / sampleRate
                            dropEnv *= 0.9992
                            hp * 0.55 + lp1 * 0.35 + sin(dropPhase) * dropEnv * 0.10
                        }
                        SceneAmbient.OCEAN -> {
                            // 约 11 秒一个呼吸周期，两层错相避免机械感
                            val env = 0.45 + 0.55 *
                                (0.5 + 0.5 * sin(2 * PI * phase / 11.0)) *
                                (0.7 + 0.3 * sin(2 * PI * phase / 4.7 + 1.3))
                            lp2 * 2.6 * env + lp1 * 0.5 * env
                        }
                        SceneAmbient.WIND -> {
                            val gust = 0.35 + 0.65 *
                                (0.5 + 0.5 * sin(2 * PI * phase / 7.3)) *
                                (0.6 + 0.4 * sin(2 * PI * phase / 2.9 + 0.7))
                            (lp1 * 1.6 - lp2 * 1.2) * gust
                        }
                        SceneAmbient.WHITE -> white * 0.32
                        SceneAmbient.NONE -> 0.0
                    }
                    val v = (sample * volume.coerceIn(0f, 1f) * 0.8)
                        .coerceIn(-1.0, 1.0)
                    chunk[i] = (v * Short.MAX_VALUE).toInt().toShort()
                }
                // write 阻塞式喂数据，天然限速；被 stop 时返回错误码退出
                val written = try { at.write(chunk, 0, chunk.size) } catch (e: Exception) { -1 }
                if (written < 0) break
            }
        }
    }

    fun stop() {
        job?.cancel(); job = null
        try { track?.pause(); track?.flush(); track?.release() } catch (e: Exception) { }
        track = null
    }
}

/**
 * 睡眠会话（单例）：离开页面继续倒计时。
 * 流程：总时长内正常播放；进入最后 fadeMinutes 分钟开始线性渐弱
 * （音乐系统音量 + 环境音同步）；到时暂停播放、停环境音、恢复系统音量。
 * 提前取消同样恢复音量。重复 start 会先收尾旧会话。
 */
object SceneSleepSession {
    data class State(
        val running: Boolean = false,
        val totalMin: Int = 0,
        val remainSec: Long = 0,
        val fadeMin: Int = 5,
        val ambient: SceneAmbient = SceneAmbient.NONE,
        val ambientVolume: Float = 0.5f,
        /** 当前渐弱系数 1=原音量 0=静音，页面展示用。 */
        val fadeFactor: Float = 1f,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private val synth = SceneAmbientSynth()
    private var savedStreamVolume: Int = -1
    private var audioManager: AudioManager? = null

    fun start(
        context: Context,
        player: PlayerController,
        totalMin: Int,
        fadeMin: Int,
        ambient: SceneAmbient,
        ambientVolume: Float,
    ) {
        stopInternal(restoreVolume = true)
        val am = context.applicationContext
            .getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager = am
        savedStreamVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        synth.volume = ambientVolume
        synth.start(ambient, scope)
        val totalSec = totalMin.coerceAtLeast(1) * 60L
        val fadeSec = (fadeMin.coerceIn(0, totalMin) * 60L).coerceAtLeast(1)
        _state.value = State(
            running = true, totalMin = totalMin, remainSec = totalSec,
            fadeMin = fadeMin, ambient = ambient, ambientVolume = ambientVolume,
        )
        val deadline = System.currentTimeMillis() + totalSec * 1000
        job = scope.launch {
            while (true) {
                val remainMs = deadline - System.currentTimeMillis()
                if (remainMs <= 0) break
                val factor = if (remainMs >= fadeSec * 1000) 1f
                    else (remainMs.toFloat() / (fadeSec * 1000)).coerceIn(0f, 1f)
                if (factor < 1f) {
                    val target = (savedStreamVolume * factor).toInt()
                        .coerceIn(0, maxVol)
                    if (am.getStreamVolume(AudioManager.STREAM_MUSIC) != target) {
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                    }
                    synth.volume = ambientVolume * factor
                }
                _state.value = _state.value.copy(
                    remainSec = remainMs / 1000, fadeFactor = factor)
                delay(500)
            }
            // 到时：暂停音乐（不清空队列，醒来可续播）、停环境音、恢复音量
            player.pause()
            stopInternal(restoreVolume = true)
        }
    }

    /** 运行中调环境音音量（渐弱系数由会话叠加）。 */
    fun setAmbientVolume(v: Float) {
        synth.volume = v * _state.value.fadeFactor
        _state.value = _state.value.copy(ambientVolume = v)
    }

    fun cancel() = stopInternal(restoreVolume = true)

    private fun stopInternal(restoreVolume: Boolean) {
        job?.cancel(); job = null
        synth.stop()
        if (restoreVolume && savedStreamVolume >= 0) {
            try {
                audioManager?.setStreamVolume(
                    AudioManager.STREAM_MUSIC, savedStreamVolume, 0)
            } catch (e: Exception) { }
        }
        savedStreamVolume = -1
        _state.value = State()
    }
}
