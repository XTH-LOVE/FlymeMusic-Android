package com.xthlove.flymemusic.player

import android.content.Context
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlin.math.cos
import kotlin.math.sin

/** AutoMix 编排阶段（PlayerController 维护，防 STATE_ENDED 抢跑等）。 */
enum class AutoMixPhase { IDLE, PRELOADING, CROSSFADING, HANDOFF }

/**
 * AutoMix 副播放器：第二个 ExoPlayer，专门预载下一首并在交叉
 * 混音期间出声，混音结束后主播放器（MediaSession 那个）接管
 * 同一首歌的同一位置，副播放器停掉。
 *
 * 为什么不直接双播放器轮换当主：MediaSession/通知/锁屏/车载
 * 绑在 PlaybackService 的主播放器上，队列状态机也在
 * PlayerController 按单播放器写的；轮换要动会话与全部切歌
 * 逻辑，风险大。副播放器只在混音窗口（数秒）出声、随后
 * 交接回主播放器，是改动面最小的真重叠交叉混音。
 *
 * 限制（如实）：
 * - 副播放器不抢音频焦点（主播放器持有），不进 MediaSession，
 *   混音期间通知/锁屏仍显示上一首，交接后才切换。
 * - 均衡器按存档频段镜像一份到副播放器；响度均衡增益（衰减
 *   因子 + LoudnessEnhancer 正增益）、duck/每曲音量/EQ preamp
 *   包络因子与倍速都由 PlayerController 对齐传入，混音窗口内
 *   下一首音量与交接后主播放器一致，不忽大忽小。人声处理
 *   （主链 PCM 处理器）不作用于副播放器，交接后才生效。
 * - 不做变速对拍（tempo matching）：下一首 BPM 要播了才测
 *   得到，强行变速会变调；只做起点节拍对齐 + 等功率交叉淡化。
 * - 预载多占一路网络缓冲，弱网下预载失败自动退化为普通切歌。
 */
class AutoMixEngine(private val context: Context) {
    private var player: ExoPlayer? = null
    private var equalizer: Equalizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null

    @Volatile var preloadedKey: String? = null
        private set
    @Volatile var preloadedIndex: Int = -1
        private set
    @Volatile var failed: Boolean = false
        private set

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        // 与 PlaybackService 相同的请求头（B站 CDN 校验 Referer）
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            )
            .setDefaultRequestProperties(mapOf("Referer" to "https://www.bilibili.com/"))
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        val p = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                false, // 不抢焦点：主播放器持有，副播放器只是叠加出声
            )
            .setHandleAudioBecomingNoisy(false)
            .build()
        p.volume = 0f
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                failed = true
            }
        })
        player = p
        return p
    }

    /**
     * 预载下一首（暂停在 0 秒缓冲）。eqBandsMb 为存档均衡频段
     * （毫分贝），eqEnabled 时镜像到副播放器会话。
     * 必须在主线程调用（ExoPlayer 线程约束）。
     */
    fun preload(
        trackKey: String,
        queueIndex: Int,
        url: String,
        eqEnabled: Boolean,
        eqBandsMb: List<Int>,
        loudnessBoostMb: Int = 0,
        speed: Float = 1f,
    ) {
        val p = ensurePlayer()
        failed = false
        preloadedKey = trackKey
        preloadedIndex = queueIndex
        try {
            p.volume = 0f
            p.setPlaybackSpeed(speed.coerceIn(0.25f, 3f))
            p.setMediaItem(MediaItem.fromUri(url))
            p.prepare()
            p.pause()
            p.seekTo(0)
        } catch (e: Exception) {
            failed = true
            return
        }
        // 镜像均衡器（失败静默：混音窗口原声也可接受）
        try {
            equalizer?.release()
            equalizer = null
            if (eqEnabled && p.audioSessionId != 0) {
                equalizer = Equalizer(0, p.audioSessionId).apply {
                    val range = bandLevelRange
                    for (i in 0 until minOf(numberOfBands.toInt(), eqBandsMb.size)) {
                        setBandLevel(
                            i.toShort(),
                            eqBandsMb[i].coerceIn(maxOf(range[0].toInt(), -600), minOf(range[1].toInt(), 600)).toShort(),
                        )
                    }
                    enabled = true
                }
            }
        } catch (e: Exception) {
            equalizer = null
        }
        // 镜像响度正增益（负增益由 PlayerController 的音量因子承担）
        try {
            loudnessEnhancer?.release()
            loudnessEnhancer = null
            if (loudnessBoostMb > 0 && p.audioSessionId != 0) {
                loudnessEnhancer = LoudnessEnhancer(p.audioSessionId).apply {
                    // 增益预算与主链一致：正增益封顶 +1dB=100mB
                    setTargetGain(loudnessBoostMb.coerceIn(0, 100))
                    enabled = true
                }
            }
        } catch (e: Exception) {
            loudnessEnhancer = null
        }
    }

    /** 预载是否已缓冲到可立即出声。 */
    fun isReady(): Boolean {
        val p = player ?: return false
        return !failed && p.playbackState == Player.STATE_READY
    }

    fun play() {
        try {
            player?.play()
        } catch (e: Exception) {
            failed = true
        }
    }

    fun setVolume(volume: Float) {
        try {
            player?.volume = volume.coerceIn(0f, 1f)
        } catch (e: Exception) { /* 已释放时忽略 */ }
    }

    fun positionMs(): Long =
        try {
            player?.currentPosition?.coerceAtLeast(0) ?: 0L
        } catch (e: Exception) {
            0L
        }

    /** 停掉副播放器并清空预载（取消混音/交接完成/关开关时）。 */
    fun stop() {
        preloadedKey = null
        preloadedIndex = -1
        failed = false
        try {
            player?.pause()
            player?.stop()
            player?.clearMediaItems()
            player?.volume = 0f
        } catch (e: Exception) { /* 忽略 */ }
        try {
            equalizer?.release()
        } catch (e: Exception) { /* 忽略 */ }
        equalizer = null
        try {
            loudnessEnhancer?.release()
        } catch (e: Exception) { /* 忽略 */ }
        loudnessEnhancer = null
    }

    companion object {
        /** 等功率交叉曲线：t=0..1 时 (上一首增益, 下一首增益)。 */
        fun equalPowerGains(t: Float): Pair<Float, Float> {
            val clamped = t.coerceIn(0f, 1f)
            val angle = clamped * (Math.PI / 2)
            return cos(angle).toFloat() to sin(angle).toFloat()
        }
    }
}
