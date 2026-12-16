package com.xthlove.flymemusic.player

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.xthlove.flymemusic.MainActivity
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.headphoneSpeakerContinue
import com.xthlove.flymemusic.data.headphoneSpeakerVolumeGuard
import com.xthlove.flymemusic.data.vocalMode
import com.xthlove.flymemusic.data.vocalStrength
import com.xthlove.flymemusic.widget.LyricNotificationProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10

/**
 * 后台播放服务：ExoPlayer + MediaSession，通知栏/锁屏/耳机线控/
 * 蓝牙与车载（AVRCP/Android Auto 经 MediaSession）由系统接管。
 *
 * - 音频焦点：setAudioAttributes(..., handleAudioFocus=true)，来电/导航
 *   等瞬时打断时系统自动暂停或压低（duck），打断结束自动恢复播放；
 *   永久失去焦点则暂停。不需要应用层再写焦点监听。
 * - 耳机拔出：自注册 ACTION_AUDIO_BECOMING_NOISY 接收器（可开关，
 *   见 pauseOnNoisy），拔出有线耳机/断开蓝牙音频时自动暂停，
 *   避免外放。ExoPlayer 自带的同类处理关掉，避免双重触发。
 * - 切歌命令桥：队列本体在 PlayerController（无缝关/随机时播放器里
 *   只有当前一首），用 ForwardingPlayer 把 next/previous 命令始终
 *   对外宣告，车载/蓝牙按下一首时回调 PlayerController 真切歌；
 *   播放器队列里已有预加载的下一首时走原生 seek，不绕回调。
 * - 响度测量：LoudnessMeasureProcessor 旁路统计 PCM 的 RMS/峰值
 *   （仅响度均衡开启时 active，关闭时音频链完全旁路、零开销），
 *   结果经 companion 暴露给 PlayerController 算增益。
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var exoPlayer: ExoPlayer? = null
    private val loudnessProcessor = LoudnessMeasureProcessor()
    // 人声处理 + 节拍检测抽头（AutoMix 用），见 ExperienceAudio.kt
    private val experienceProcessor = ExperienceAudioProcessor()
    private val spectrumProcessor = SpectrumAnalyzerProcessor()

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            if (exoPlayer?.isPlaying != true) return
            if (continueOnSpeaker) {
                // 24 耳机摘下外放续播：不暂停。媒体（USAGE_MEDIA）路由由
                // 系统在耳机/蓝牙断开时自动切回扬声器，应用层无需也不应
                // 调 setCommunicationDevice（那是通话模式的路由）。
                // 音量保护：耳机大音量直接外放会炸场，先压到一半以内。
                if (speakerVolumeGuard) {
                    try {
                        val am = context.getSystemService(Context.AUDIO_SERVICE)
                            as AudioManager
                        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                        if (max > 0 && cur > max * 6 / 10) {
                            am.setStreamVolume(
                                AudioManager.STREAM_MUSIC, max / 2, 0,
                            )
                        }
                    } catch (_: Exception) { /* 压不下也不中断播放 */ }
                }
                return
            }
            if (pauseOnNoisy) exoPlayer?.pause()
        }
    }

    override fun onCreate() {
        super.onCreate()
        // 开关初值读持久化设置；之后 PlayerController 改设置时同步 companion
        try {
            val store = Store(this)
            pauseOnNoisy = store.pauseOnNoisy
            continueOnSpeaker = store.headphoneSpeakerContinue
            speakerVolumeGuard = store.headphoneSpeakerVolumeGuard
            loudnessMeasureEnabled = store.loudnessNorm
            VinylEffectState.syncFrom(store)
            ExperienceAudioState.vocalMode = VocalMode.fromId(store.vocalMode)
            ExperienceAudioState.vocalStrength = store.vocalStrength
            spectrumEnabled = store.beatPulse && store.ambientMotion
        } catch (_: Exception) { /* 读不到就用默认值 */ }

        // 音频直链带浏览器 UA + Referer：B站 CDN 校验 Referer，网易 CDN 忽略多余头
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            )
            .setDefaultRequestProperties(mapOf("Referer" to "https://www.bilibili.com/"))
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioOutputPlaybackParams)
                .setAudioProcessors(
                    arrayOf(loudnessProcessor, spectrumProcessor, experienceProcessor, VinylAudioProcessor())
                )
                .build()
        }

        val player = ExoPlayer.Builder(this)
            .setRenderersFactory(renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(), true, // handleAudioFocus：打断暂停/duck 后自动恢复
            )
            .setHandleAudioBecomingNoisy(false) // 自注册接收器（可开关）
            .build()
        exoPlayer = player
        audioSessionId = player.audioSessionId

        // 切歌时重置响度测量，测量结果只归当前曲
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                loudnessProcessor.resetMeasurement(mediaItem?.mediaId ?: "")
                // 节拍分析只归当前曲，切歌清包络防上一首污染 BPM
                ExperienceAudioState.beat.reset()
            }
        })

        ContextCompat.registerReceiver(
            this, noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        val intent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, QueueAwarePlayer(player))
            .setSessionActivity(pending)
            // 耳机多击（第三批A）：开关开启时 HEADSETHOOK/PLAY_PAUSE
            // 先交 HeadsetTapBus 按判定窗结算（双击下一首/三击上一首），
            // 返回 true 表示已消费；开关关/明确的 NEXT/PREVIOUS/PLAY
            // 指令返回 false，走 Media3 默认处理，零延迟零影响。
            .setCallback(object : MediaSession.Callback {
                override fun onMediaButtonEvent(
                    session: MediaSession,
                    controllerInfo: MediaSession.ControllerInfo,
                    intent: Intent,
                ): Boolean {
                    val event = IntentCompat.getParcelableExtra(
                        intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java,
                    ) ?: return false
                    return HeadsetTapBus.onMediaKey(event.keyCode, event.action)
                }
            })
            // 车载/蓝牙端需要周期性位置更新才能显示进度
            .setPeriodicPositionUpdateEnabled(true)
            .build()
        // 锁屏歌词行 + HyperOS 焦点通知 extras（委托默认媒体通知）
        setMediaNotificationProvider(LyricNotificationProvider(this))
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        try { unregisterReceiver(noisyReceiver) } catch (_: Exception) { }
        session?.run { player.release(); release() }
        session = null
        exoPlayer = null
        audioSessionId = 0
        super.onDestroy()
    }

    companion object {
        /** 均衡器/响度增强挂载用（同进程）。 */
        @Volatile var audioSessionId: Int = 0

        /** 耳机拔出自动暂停开关（PlayerController 改设置时同步）。 */
        @Volatile var pauseOnNoisy: Boolean = true

        /**
         * 24 耳机摘下外放续播（创意页改设置时同步，服务启动时读
         * 持久化初值）。开启时优先级高于 pauseOnNoisy：不暂停，
         * 系统自动把媒体路由切回扬声器继续播。
         */
        @Volatile var continueOnSpeaker: Boolean = false

        /** 24 外放续播音量保护：续播瞬间媒体音量过高先压到一半。 */
        @Volatile var speakerVolumeGuard: Boolean = true

        /** 响度测量开关：关时处理器 inactive，音频链旁路。 */
        @Volatile var loudnessMeasureEnabled: Boolean = false

        /**
         * 频谱/节拍分析开关（封面律动）：关时处理器 inactive 零开销。
         * 设置页切换时同步；播放中途切换可能要到下一次 flush
         * （seek/切歌）才进出音频链，UI 侧另有即时门控。
         */
        @Volatile var spectrumEnabled: Boolean = true

        /** 队列首数（PlayerController 同步）：>1 时对外宣告切歌命令。 */
        @Volatile var queueSize: Int = 0

        /** 外部（车载/蓝牙/通知栏）切歌回调，由 PlayerController 注册。 */
        @Volatile var onExternalNext: (() -> Unit)? = null
        @Volatile var onExternalPrevious: (() -> Unit)? = null

        // ---- 响度测量结果（音频线程写、主线程读） ----
        @Volatile var measuredForMediaId: String = ""
        /** 有效样本（高于 -50dBFS 门限）RMS，dBFS；无数据为 NaN。 */
        @Volatile var measuredRmsDb: Double = Double.NaN
        @Volatile var measuredPeakDb: Double = Double.NaN
        @Volatile var measuredActiveSamples: Long = 0
        @Volatile var measuredSampleRate: Int = 0
        @Volatile var measuredChannels: Int = 2
    }
}

/**
 * 对外宣告 next/previous 命令的播放器包装：队列在 PlayerController，
 * 播放器里可能只有当前一首（无缝关/随机/淡入淡出），此时原生
 * hasNext=false，车载/蓝牙的下一首键会被系统禁用。这里始终宣告
 * 切歌命令并把请求回调给 PlayerController；队列里已有预加载的
 * 下一首时直接原生 seek（无缝衔接不打折）。
 */
private class QueueAwarePlayer(player: Player) : ForwardingPlayer(player) {
    override fun getAvailableCommands(): Player.Commands {
        val base = super.getAvailableCommands()
        if (PlaybackService.queueSize <= 1) return base
        return Player.Commands.Builder()
            .addAll(base)
            .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .add(Player.COMMAND_SEEK_TO_NEXT)
            .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            .add(Player.COMMAND_SEEK_TO_PREVIOUS)
            .build()
    }

    override fun isCommandAvailable(command: Int): Boolean =
        super.isCommandAvailable(command) ||
            (PlaybackService.queueSize > 1 && command in intArrayOf(
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS,
            ))

    override fun seekToNext() {
        if (hasNextMediaItem()) super.seekToNext()
        else PlaybackService.onExternalNext?.invoke()
    }

    override fun seekToNextMediaItem() {
        if (hasNextMediaItem()) super.seekToNextMediaItem()
        else PlaybackService.onExternalNext?.invoke()
    }

    override fun seekToPrevious() {
        // 与应用内上一首一致：播了 3 秒以上先回本曲开头
        if (currentPosition > 3000) seekTo(0)
        else if (hasPreviousMediaItem()) super.seekToPrevious()
        else PlaybackService.onExternalPrevious?.invoke()
    }

    override fun seekToPreviousMediaItem() {
        if (hasPreviousMediaItem()) super.seekToPreviousMediaItem()
        else PlaybackService.onExternalPrevious?.invoke()
    }
}

/**
 * 响度测量处理器：PCM 原样透传，只旁路统计。
 * 算法（ReplayGain 思路的尽力实现，流媒体无响度标签只能实测）：
 * 对高于 -50dBFS 门限的有效样本算 RMS（门限排除前奏静音拉低均值），
 * 同时记峰值；PlayerController 用 RMS 与目标响度之差算增益，
 * 并用峰值封顶防削波。仅 16bit/float PCM 测量，其余格式旁路。
 * 响度均衡关闭时 isActive=false，DefaultAudioSink 整链跳过本处理器。
 */
private class LoudnessMeasureProcessor : AudioProcessor {
    private var inputFormat: AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    // 累计器（音频线程写；resetMeasurement 从主线程调用，竞态只丢个别样本）
    @Volatile private var sumSquares = 0.0
    @Volatile private var activeSamples = 0L
    @Volatile private var peak = 0.0

    fun resetMeasurement(mediaId: String) {
        sumSquares = 0.0; activeSamples = 0; peak = 0.0
        PlaybackService.measuredForMediaId = mediaId
        PlaybackService.measuredRmsDb = Double.NaN
        PlaybackService.measuredPeakDb = Double.NaN
        PlaybackService.measuredActiveSamples = 0
    }

    override fun configure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        PlaybackService.measuredSampleRate = inputAudioFormat.sampleRate
        PlaybackService.measuredChannels = inputAudioFormat.channelCount.coerceAtLeast(1)
        return inputAudioFormat
    }

    override fun isActive(): Boolean =
        PlaybackService.loudnessMeasureEnabled &&
            (inputFormat.encoding == C.ENCODING_PCM_16BIT ||
                inputFormat.encoding == C.ENCODING_PCM_FLOAT)

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        measure(inputBuffer.duplicate())
        // 原样透传：拷到输出缓冲并消费输入
        if (outputBuffer.capacity() < inputBuffer.remaining()) {
            outputBuffer = ByteBuffer.allocateDirect(inputBuffer.remaining())
                .order(ByteOrder.nativeOrder())
        }
        outputBuffer.clear()
        outputBuffer.put(inputBuffer)
        outputBuffer.flip()
    }

    private fun measure(buffer: ByteBuffer) {
        val gate = 0.00316 // -50dBFS
        var sum = sumSquares; var count = activeSamples; var pk = peak
        // 抽样统计：每 4 个样本取 1 个，RMS 估计足够准且省电
        when (inputFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                buffer.order(ByteOrder.LITTLE_ENDIAN)
                var i = 0
                while (buffer.remaining() >= 2) {
                    val s = buffer.short / 32768.0
                    if (i++ % 4 == 0) {
                        val a = abs(s)
                        if (a > pk) pk = a
                        if (a > gate) { sum += s * s; count++ }
                    }
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                buffer.order(ByteOrder.LITTLE_ENDIAN)
                var i = 0
                while (buffer.remaining() >= 4) {
                    val s = buffer.float.toDouble()
                    if (i++ % 4 == 0) {
                        val a = abs(s)
                        if (a > pk) pk = a
                        if (a > gate) { sum += s * s; count++ }
                    }
                }
            }
            else -> return
        }
        sumSquares = sum; activeSamples = count; peak = pk
        if (count > 0) {
            PlaybackService.measuredRmsDb = 10 * log10(sum / count)
            PlaybackService.measuredPeakDb = if (pk > 0) 20 * log10(pk) else Double.NaN
            // count 是抽样后样本数，×4 还原约数供时长判断
            PlaybackService.measuredActiveSamples = count * 4
        }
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
    }

    override fun reset() {
        flush()
        inputFormat = AudioProcessor.AudioFormat.NOT_SET
    }
}
