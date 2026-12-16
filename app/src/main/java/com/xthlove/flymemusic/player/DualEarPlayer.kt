package com.xthlove.flymemusic.player

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.xthlove.flymemusic.data.GdApi
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 双人耳机分声道（创意组 A-17）：左右耳各听一首。
 *
 * 实现方式（真实处理，不是声道平衡滑杆糊弄）：
 * - 两个独立 ExoPlayer，各挂一个 [ChannelIsolateProcessor]：
 *   先把源信号多声道混成单声道（(L+R)/2，保住两边内容），
 *   再只写目标声道、另一声道写静音，输出恒为立体声。
 * - 音量独立：各自 ExoPlayer.volume（0..1），互不影响。
 * - 直链走现有 GdApi.streamUrl 解析链，本地歌直接用 localUri。
 *
 * 限制（如实）：
 * - 这两个播放器不在 PlaybackService 里，没有通知栏/锁屏控制，
 *   离开页面即停（页面 DisposableEffect 释放）；主播放器需先暂停，
 *   否则三首歌叠在一起——页面进入时自动暂停主播放。
 * - 两首歌各自缓冲、各自计时，不做同步对齐（本来就是各听各的）。
 * - 单声道混音会丢立体声声场，这是分耳听的必然代价。
 * - 蓝牙耳机若被系统设为单声道音频，两边会重新混在一起，
 *   需在系统无障碍里关掉「单声道音频」。
 */
enum class EarSide { LEFT, RIGHT }

data class DualEarSideState(
    val track: Track? = null,
    val loading: Boolean = false,
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val volume: Float = 0.8f,
    val error: String? = null,
)

data class DualEarState(
    val left: DualEarSideState = DualEarSideState(),
    val right: DualEarSideState = DualEarSideState(),
)

/** 单声道混音后只输出到一侧声道的 AudioProcessor。 */
class ChannelIsolateProcessor(private val side: EarSide) : AudioProcessor {
    private var inputFormat: AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    override fun configure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        // 输出恒立体声：单声道源也要撑成立体声才能分耳
        return AudioProcessor.AudioFormat(
            inputAudioFormat.sampleRate, 2, inputAudioFormat.encoding,
        )
    }

    override fun isActive(): Boolean =
        inputFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputFormat.encoding == C.ENCODING_PCM_FLOAT

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val channels = inputFormat.channelCount.coerceAtLeast(1)
        val bytesPerSample = if (inputFormat.encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val frames = inputBuffer.remaining() / (bytesPerSample * channels)
        val outBytes = frames * bytesPerSample * 2
        if (outputBuffer.capacity() < outBytes) {
            outputBuffer = ByteBuffer.allocateDirect(outBytes).order(ByteOrder.nativeOrder())
        }
        outputBuffer.clear()
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        outputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        if (inputFormat.encoding == C.ENCODING_PCM_FLOAT) {
            repeat(frames) {
                var sum = 0f
                repeat(channels) { sum += inputBuffer.float }
                val mono = (sum / channels).coerceIn(-1f, 1f)
                if (side == EarSide.LEFT) {
                    outputBuffer.putFloat(mono); outputBuffer.putFloat(0f)
                } else {
                    outputBuffer.putFloat(0f); outputBuffer.putFloat(mono)
                }
            }
        } else {
            repeat(frames) {
                var sum = 0
                repeat(channels) { sum += inputBuffer.short }
                val mono = (sum / channels).coerceIn(-32768, 32767).toShort()
                if (side == EarSide.LEFT) {
                    outputBuffer.putShort(mono); outputBuffer.putShort(0)
                } else {
                    outputBuffer.putShort(0); outputBuffer.putShort(mono)
                }
            }
        }
        // 尾部不足一帧的字节丢弃（< 1 帧，不可闻）
        while (inputBuffer.hasRemaining()) inputBuffer.get()
        outputBuffer.flip()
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

class DualEarPlayer(
    private val context: Context,
    private val gd: GdApi,
    private val qualityBr: () -> Int,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(DualEarState())
    val state: StateFlow<DualEarState> = _state

    private var leftPlayer: ExoPlayer? = null
    private var rightPlayer: ExoPlayer? = null
    private var ticker: Job? = null
    private val loadJobs = mutableMapOf<EarSide, Job>()

    private fun sideState(side: EarSide) =
        if (side == EarSide.LEFT) _state.value.left else _state.value.right

    private fun update(side: EarSide, transform: (DualEarSideState) -> DualEarSideState) {
        _state.value = if (side == EarSide.LEFT) {
            _state.value.copy(left = transform(_state.value.left))
        } else {
            _state.value.copy(right = transform(_state.value.right))
        }
    }

    private fun buildPlayer(side: EarSide): ExoPlayer {
        val processor = ChannelIsolateProcessor(side)
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioOutputPlaybackParams)
                .setAudioProcessors(arrayOf(processor))
                .build()
        }
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            )
            .setDefaultRequestProperties(mapOf("Referer" to "https://www.bilibili.com/"))
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        return ExoPlayer.Builder(context)
            .setRenderersFactory(renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(), false, // 不抢焦点：两个播放器抢焦点会互相暂停
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { player ->
                player.volume = sideState(side).volume
                player.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        update(side) { it.copy(playing = isPlaying, loading = false) }
                    }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            update(side) {
                                it.copy(
                                    loading = false,
                                    durationMs = player.duration.coerceAtLeast(0),
                                )
                            }
                        }
                        if (playbackState == Player.STATE_ENDED) {
                            update(side) { it.copy(playing = false) }
                        }
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        update(side) {
                            it.copy(
                                loading = false, playing = false,
                                error = "播放失败：${error.errorCodeName}",
                            )
                        }
                    }
                })
            }
    }

    private fun playerOf(side: EarSide): ExoPlayer {
        val existing = if (side == EarSide.LEFT) leftPlayer else rightPlayer
        if (existing != null) return existing
        val built = buildPlayer(side)
        if (side == EarSide.LEFT) leftPlayer = built else rightPlayer = built
        startTicker()
        return built
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (true) {
                delay(500)
                leftPlayer?.let { p ->
                    update(EarSide.LEFT) {
                        it.copy(
                            positionMs = p.currentPosition.coerceAtLeast(0),
                            durationMs = p.duration.coerceAtLeast(0),
                        )
                    }
                }
                rightPlayer?.let { p ->
                    update(EarSide.RIGHT) {
                        it.copy(
                            positionMs = p.currentPosition.coerceAtLeast(0),
                            durationMs = p.duration.coerceAtLeast(0),
                        )
                    }
                }
            }
        }
    }

    /** 选歌并立即在该侧播放（解析直链期间 loading）。 */
    fun play(side: EarSide, track: Track) {
        loadJobs[side]?.cancel()
        update(side) {
            it.copy(track = track, loading = true, error = null, positionMs = 0)
        }
        loadJobs[side] = scope.launch {
            val url = try {
                withContext(Dispatchers.IO) { gd.streamUrl(track, qualityBr()) }
            } catch (e: Exception) {
                update(side) {
                    it.copy(loading = false, error = e.message ?: "拿不到播放链接")
                }
                return@launch
            }
            val player = playerOf(side)
            player.setMediaItem(MediaItem.fromUri(url))
            player.prepare()
            player.play()
        }
    }

    fun toggle(side: EarSide) {
        val player = (if (side == EarSide.LEFT) leftPlayer else rightPlayer) ?: return
        if (player.isPlaying) player.pause() else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    fun toggleBoth() {
        val anyPlaying = _state.value.left.playing || _state.value.right.playing
        listOf(EarSide.LEFT, EarSide.RIGHT).forEach { side ->
            val player = if (side == EarSide.LEFT) leftPlayer else rightPlayer
            if (player != null && sideState(side).track != null) {
                if (anyPlaying) player.pause() else player.play()
            }
        }
    }

    fun seek(side: EarSide, ms: Long) {
        (if (side == EarSide.LEFT) leftPlayer else rightPlayer)?.seekTo(ms.coerceAtLeast(0))
    }

    fun setVolume(side: EarSide, volume: Float) {
        val v = volume.coerceIn(0f, 1f)
        update(side) { it.copy(volume = v) }
        (if (side == EarSide.LEFT) leftPlayer else rightPlayer)?.volume = v
    }

    /** 左右互换正在播的两首（保持各自进度与音量跟人走：音量留在原侧）。 */
    fun swap() {
        val l = _state.value.left.track
        val r = _state.value.right.track
        if (l == null || r == null) return
        val lPos = leftPlayer?.currentPosition ?: 0
        val rPos = rightPlayer?.currentPosition ?: 0
        play(EarSide.LEFT, r); play(EarSide.RIGHT, l)
        scope.launch {
            delay(600)
            seek(EarSide.LEFT, rPos); seek(EarSide.RIGHT, lPos)
        }
    }

    fun release() {
        loadJobs.values.forEach { it.cancel() }
        ticker?.cancel()
        leftPlayer?.release(); leftPlayer = null
        rightPlayer?.release(); rightPlayer = null
        _state.value = DualEarState(
            left = DualEarSideState(volume = _state.value.left.volume),
            right = DualEarSideState(volume = _state.value.right.volume),
        )
    }
}
