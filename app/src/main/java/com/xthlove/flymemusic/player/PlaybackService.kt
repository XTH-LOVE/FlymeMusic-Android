package com.xthlove.flymemusic.player

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.xthlove.flymemusic.MainActivity
import com.xthlove.flymemusic.R
import com.xthlove.flymemusic.data.DownloadManager
import com.xthlove.flymemusic.data.ExternalPrivacy
import com.xthlove.flymemusic.data.LocalPlayback
import com.xthlove.flymemusic.data.GdApi
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.headsetDoubleAction
import com.xthlove.flymemusic.data.headsetTapEnabled
import com.xthlove.flymemusic.data.headsetTapWindowMs
import com.xthlove.flymemusic.data.headsetTripleAction
import com.xthlove.flymemusic.data.headphoneSpeakerContinue
import com.xthlove.flymemusic.data.headphoneSpeakerVolumeGuard
import com.xthlove.flymemusic.data.vocalMode
import com.xthlove.flymemusic.data.vocalStrength
import com.xthlove.flymemusic.data.autoMixEnabled
import com.xthlove.flymemusic.data.dataSaver
import com.xthlove.flymemusic.widget.LyricNotificationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibraryService.MediaLibrarySession? = null
    // Android Auto 浏览树/语音搜索/点播（见 CarMediaLibrary）
    private var carLibrary: CarMediaLibrary? = null
    private var carCallback: CarMediaLibrary.Callback? = null
    private var exoPlayer: ExoPlayer? = null
    private var queueAwarePlayer: QueueAwarePlayer? = null
    /** 耳机恢复解析直链用（主线程回填 future，IO 在 GdApi 内部）。 */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val loudnessProcessor = LoudnessMeasureProcessor()
    // 人声处理 + 节拍检测抽头（AutoMix 用），见 ExperienceAudio.kt
    private val experienceProcessor = ExperienceAudioProcessor()
    private val spectrumProcessor = SpectrumAnalyzerProcessor()
    // 0.4.0 方案 E 音质引擎：Float 格式门控（链首定版整链格式）+
    // 声场宽度（人声处理之后、黑胶之前），见 AudioEngine.kt
    private val floatGateProcessor = FloatGateProcessor()
    private val stereoWidthProcessor = StereoWidthProcessor()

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
        // 本地查询已改纯函数：服务被媒体键冷拉起时在此显式初始化
        // 下载/播放缓存索引，恢复解析的本地优先才查得到
        try { DownloadManager.ensureInit(this) } catch (_: Exception) { }
        // 开关初值读持久化设置；之后 PlayerController 改设置时同步 companion
        try {
            val store = Store(this)
            pauseOnNoisy = store.pauseOnNoisy
            continueOnSpeaker = store.headphoneSpeakerContinue
            speakerVolumeGuard = store.headphoneSpeakerVolumeGuard
            loudnessMeasureEnabled = store.loudnessNorm
            VinylEffectState.syncFrom(store)
            // 音质引擎初值：Float 开关/声场宽度读持久化，并实测
            // 设备浮点能力（服务被媒体键冷拉起时 UI 不存在，
            // 门控回落判定不能等 PlayerController 同步）
            AudioEngineState.syncFromStore(store)
            AudioEngineState.probeFloatCapability(this)
            ExperienceAudioState.vocalMode = VocalMode.fromId(store.vocalMode)
            ExperienceAudioState.vocalStrength = store.vocalStrength
            spectrumEnabled = store.beatPulse && store.ambientMotion
            // 耳机多击：进程被杀后服务被媒体键拉起时 UI 宿主不存在，
            // 开关/判定窗/动作必须在服务层从持久化恢复（旧版只在
            // PartyHost 同步，后台冷启多击永远不生效）。
            HeadsetTapBus.enabled = store.headsetTapEnabled
            HeadsetTapBus.windowMs = store.headsetTapWindowMs.toLong()
            HeadsetTapBus.doubleAction = store.headsetDoubleAction
            HeadsetTapBus.tripleAction = store.headsetTripleAction
            // 节拍抽头只为 AutoMix 对齐服务：关时音频链零抽头
            ExperienceAudioState.beatWanted = store.autoMixEnabled
            // 对外模式初值（PlayerController 连上后以其状态为准再同步）
            syncExternalModeFromStore(store)
            favoriteState = store.lastQueue
                .getOrNull(store.lastIndex.coerceAtLeast(0))
                ?.let { store.isFavorite(it) } ?: false
        } catch (_: Exception) { /* 读不到就用默认值 */ }
        registerHeadsetFallback()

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
                // Float 输出（方案 E）由链首 FloatGateProcessor +
                // FloatAwareAudioProcessorChain 决定，sink 自带浮点
                // 必须关：sink 浮点开时 Media3 对高位深源走
                // ToFloat 单处理器管线、整条自定义链被旁路
                // （声场/EQ 测量全失效且实际格式显示失真）；
                // 关掉后自定义链恒在，门控按开关+能力+熔断定版
                // 浮点/16 位。代价如实：24/32 位源先被 sink 的
                // ToInt16 压到 16 位再进浮点链，高位深精度保留
                // 不了——设置页文案已按此口径写，不冒充。
                // enableFloatOutput 入参是渲染工厂默认值，不用它。
                .setEnableFloatOutput(false)
                // 倍速走 AudioTrack 播放参数：浮点链摘掉了 Sonic
                // （只认 16 位、见 FloatAwareAudioProcessorChain），
                // 不开这个浮点模式下倍速会失效；普通模式同样走
                // AudioTrack 参数，与 Sonic 听感等价、位置更准。
                .setEnableAudioTrackPlaybackParams(true)
                .setAudioProcessorChain(
                    FloatAwareAudioProcessorChain(
                        arrayOf(
                            floatGateProcessor,
                            loudnessProcessor, spectrumProcessor,
                            experienceProcessor, stereoWidthProcessor,
                            VinylAudioProcessor(),
                            // 新流淡入防爆音（点歌/格式切换首块爬升）
                            StreamFadeInProcessor(),
                            // 安全限幅恒在链末：增益叠加不削波炸声
                            SafetyLimiterProcessor(),
                        ),
                    ),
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
        val awarePlayer = QueueAwarePlayer(player)
        queueAwarePlayer = awarePlayer
        // 媒体通知提供者先于会话注册：会话一建系统就可能来要通知
        // （锁屏媒体卡），注册晚了首版通知走默认通道、歌词装饰
        // 与锁屏可见性都赶不上。
        setMediaNotificationProvider(LyricNotificationProvider(this))
        // MediaLibrarySession：通知/锁屏/耳机/蓝牙能力全保留，
        // 额外给 Android Auto 浏览树与语音搜索（回调委托见下）
        val library = CarMediaLibrary(this)
        carLibrary = library
        carCallback = library.Callback()
        session = MediaLibraryService.MediaLibrarySession.Builder(
            this, awarePlayer, sessionCallback,
        )
            .setSessionActivity(pending)
            // 回调已由构造器传入（Builder.setCallback 包私有不可用）
            // 通知收藏/模式按钮（自定义布局）：状态变化经
            // refreshCustomLayout 重发，图标/文案与真实状态一致
            .setCustomLayout(customLayoutButtons())
            // 车载/蓝牙端需要周期性位置更新才能显示进度
            .setPeriodicPositionUpdateEnabled(true)
            .build()
        // PlayerController 改模式/收藏时经此刷新对外状态：
        // 通知按钮重发 + 给已连控制器派发模式变更事件
        externalStateRefresher = {
            try {
                session?.setCustomLayout(customLayoutButtons())
            } catch (_: Exception) { /* 会话已释放 */ }
            queueAwarePlayer?.notifyModeChanged()
        }
    }


    /**
     * MediaSession 回调：
     * - onConnect 放行收藏/模式两个自定义命令（不放行通知按钮点了没反应）；
     * - onCustomCommand 执行收藏/切模式：优先 PlayerController 完整逻辑，
     *   进程刚被拉起、控制器不在时直接操作 Store（共享状态，不丢数据）；
     * - onPlaybackResumption 耳机恢复：进程被杀后耳机/蓝牙按播放，
     *   系统拉起服务并问这里要恢复曲目——按落盘队列现解析直链
     *   （本地下载/缓存优先），seek 回上次位置。旧版未实现，
     *   杀进程后耳机键只能打开 App、不能直接续播；
     * - onMediaButtonEvent 耳机多击判定（见 HeadsetTapBus）。
     */
    private val sessionCallback =
        object : MediaLibraryService.MediaLibrarySession.Callback {
        override fun onConnect(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommands =
                MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                    .buildUpon()
                    .add(SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_CYCLE_MODE, Bundle.EMPTY))
                    .build()
            return MediaSession.ConnectionResult.accept(
                sessionCommands,
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
            )
        }

        override fun onCustomCommand(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                ACTION_TOGGLE_FAVORITE -> toggleFavoriteExternal()
                ACTION_CYCLE_MODE -> cycleModeExternal()
                else -> return Futures.immediateFuture(
                    SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED),
                )
            }
            externalStateRefresher?.invoke()
            return Futures.immediateFuture(
                SessionResult(SessionResult.RESULT_SUCCESS),
            )
        }

        override fun onPlaybackResumption(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<
                MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch {
                try {
                    val store = Store(this@PlaybackService)
                    // 访客/上锁时不把上次队列交付外部恢复播放
                    if (ExternalPrivacy.libraryHidden(store)) {
                        future.setException(
                            IllegalStateException("隐私模式下不恢复上次队列"),
                        )
                        return@launch
                    }
                    val queue = store.lastQueue
                    if (queue.isEmpty()) {
                        future.setException(
                            IllegalStateException("没有可恢复的播放队列"),
                        )
                        return@launch
                    }
                    val index = store.lastIndex
                        .coerceIn(0, queue.lastIndex)
                    val track = queue[index]
                    // 恢复后对外状态先对齐（模式/队列大小/倍速/收藏）
                    queueSize = queue.size
                    syncExternalModeFromStore(store)
                    favoriteState = store.isFavorite(track)
                    exoPlayer?.setPlaybackSpeed(store.playbackSpeed)
                    val item = resolveResumptionItem(store, track, index)
                    if (item == null) {
                        future.setException(
                            IllegalStateException("恢复播放拿不到直链"),
                        )
                        return@launch
                    }
                    val dur = track.durationMs
                    var pos = store.lastPositionMs.coerceAtLeast(0)
                    if (dur > 0 && pos >= dur - 1000) pos = 0
                    future.set(
                        MediaSession.MediaItemsWithStartPosition(
                            listOf(item), 0, pos,
                        ),
                    )
                    externalStateRefresher?.invoke()
                } catch (e: Exception) {
                    future.setException(e)
                }
            }
            return future
        }

        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent,
        ): Boolean {
            val event = IntentCompat.getParcelableExtra(
                intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java,
            ) ?: return false
            return HeadsetTapBus.onMediaKey(
                event.keyCode, event.action, event.repeatCount,
            )
        }

        // ---- Android Auto 媒体库：委托 CarMediaLibrary ----
        // （浏览树/搜索/点播逻辑都在那边，这里只做最小接线，
        //  不与上面的通知收藏/模式/耳机恢复逻辑互相覆盖）

        override fun onGetLibraryRoot(
            session: MediaLibraryService.MediaLibrarySession,
            controllerInfo: MediaSession.ControllerInfo,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            carCallback!!.onGetLibraryRoot(session, controllerInfo, params)

        override fun onGetChildren(
            session: MediaLibraryService.MediaLibrarySession,
            controllerInfo: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> =
            carCallback!!.onGetChildren(
                session, controllerInfo, parentId, page, pageSize, params,
            )

        override fun onGetItem(
            session: MediaLibraryService.MediaLibrarySession,
            controllerInfo: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            carCallback!!.onGetItem(session, controllerInfo, mediaId)

        override fun onSubscribe(
            session: MediaLibraryService.MediaLibrarySession,
            controllerInfo: MediaSession.ControllerInfo,
            parentId: String,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> =
            carCallback!!.onSubscribe(session, controllerInfo, parentId, params)

        override fun onSearch(
            session: MediaLibraryService.MediaLibrarySession,
            controllerInfo: MediaSession.ControllerInfo,
            query: String,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> =
            carCallback!!.onSearch(session, controllerInfo, query, params)

        override fun onGetSearchResult(
            session: MediaLibraryService.MediaLibrarySession,
            controllerInfo: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> =
            carCallback!!.onGetSearchResult(
                session, controllerInfo, query, page, pageSize, params,
            )

        override fun onAddMediaItems(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            carCallback!!.onAddMediaItems(session, controllerInfo, mediaItems)

        override fun onSetMediaItems(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            carCallback!!.onSetMediaItems(
                session, controllerInfo, mediaItems, startIndex, startPositionMs,
            )
    }

    /** 通知自定义按钮：收藏（红心态随真实收藏）+ 播放模式（文案带当前模式）。 */
    private fun customLayoutButtons(): List<CommandButton> = listOf(
        CommandButton.Builder()
            .setSessionCommand(
                SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY),
            )
            .setIconResId(
                if (favoriteState) R.drawable.ic_notif_favorite
                else R.drawable.ic_notif_favorite_border,
            )
            .setDisplayName(if (favoriteState) "取消收藏" else "收藏")
            .build(),
        CommandButton.Builder()
            .setSessionCommand(SessionCommand(ACTION_CYCLE_MODE, Bundle.EMPTY))
            .setIconResId(
                if (externalShuffle) R.drawable.ic_notif_shuffle
                else R.drawable.ic_notif_repeat,
            )
            .setDisplayName("播放模式：$playModeLabel")
            .build(),
    )

    private fun toggleFavoriteExternal() {
        // 访客/应用锁上锁时通知与外部控制器不许改机主收藏
        if (ExternalPrivacy.favoriteHidden(Store(this))) return
        val handler = onExternalToggleFavorite
        if (handler != null) {
            handler.invoke()
            return
        }
        // 控制器不在（冷启恢复态）：按落盘队列当前曲直接切收藏
        try {
            val store = Store(this)
            val track = currentTrackFromStore(store) ?: return
            favoriteState = store.toggleFavorite(track)
        } catch (_: Exception) { /* 收藏失败不打断播放 */ }
    }

    private fun cycleModeExternal() {
        val handler = onExternalCycleMode
        if (handler != null) {
            handler.invoke()
            return
        }
        try {
            val store = Store(this)
            val next = PlayMode.fromName(store.playMode).next()
            store.playMode = next.name
            syncExternalModeFromStore(store)
        } catch (_: Exception) { }
    }

    private fun currentTrackFromStore(store: Store): Track? {
        val mediaId = exoPlayer?.currentMediaItem?.mediaId
        val queue = store.lastQueue
        if (mediaId != null) {
            val idx = QueueMapping.indexForMediaId(queue, mediaId)
            if (idx in queue.indices) return queue[idx]
        }
        return queue.getOrNull(
            store.lastIndex.coerceIn(0, maxOf(0, queue.lastIndex)),
        )
    }

    /**
     * 恢复曲目解析：本地档位够用走本地下载/播放缓存，请求档
     * 高于本地档绕过本地在线升档（与 PlayerController 同口径，
     * 含省流压档），在线失败回落本地；直链现解析不落盘。
     * 只解析不触发整曲缓存，真正播放处另调 onPlaybackStarted。
     */
    private suspend fun resolveResumptionItem(
        store: Store, track: Track, index: Int,
    ): MediaItem? {
        val effective = if (store.dataSaver) {
            minOf(store.qualityBr, 128)
        } else store.qualityBr
        val local = try {
            DownloadManager.localPlaybackFor(this, track)
        } catch (_: Exception) { null }
        val localUsable = local?.takeIf {
            val br = it.br
            track.source == "local" || br == null || effective <= br
        } ?: track.localUri.takeIf {
            it.isNotBlank() && track.source == "local"
        }?.let { LocalPlayback(it, null) }
        val url = localUsable?.uri ?: withTimeoutOrNull(12_000) {
            try {
                GdApi(store).streamUrl(track.copy(localUri = ""), effective)
            } catch (_: Exception) { null }
        } ?: local?.uri ?: return null
        return MediaItem.Builder()
            .setMediaId(QueueMapping.mediaIdFor(index, track))
            .setUri(url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.name)
                    .setDisplayTitle(track.name)
                    .setArtist(track.artistText)
                    .setAlbumArtist(track.artistText)
                    .setAlbumTitle(track.album)
                    .apply {
                        if (track.durationMs > 0) {
                            setDurationMs(track.durationMs)
                        }
                        if (track.coverUrl.isNotBlank()) {
                            setArtworkUri(Uri.parse(track.coverUrl))
                        }
                    }
                    .build(),
            )
            .build()
    }

    /**
     * 耳机多击兜底处理器（UI 宿主/PlayerController 不在时）：
     * 单击播放/暂停（无曲目时走恢复解析），双击/三击按落盘队列
     * 在服务层切歌——杀进程后耳机键全功能可用，不必先打开 App。
     * PlayerController 连上后注册自己的兜底覆盖这里（完整队列逻辑）。
     */
    private fun registerHeadsetFallback() {
        HeadsetTapBus.registerFallbackHandlers(
            toggle = {
                val p = exoPlayer
                when {
                    p == null -> Unit
                    p.currentMediaItem == null -> resumeFromStore()
                    p.playWhenReady -> p.pause()
                    else -> p.play()
                }
            },
            next = {
                if (onExternalNext != null) onExternalNext?.invoke()
                else advanceFromStore(1)
            },
            previous = {
                if (onExternalPrevious != null) onExternalPrevious?.invoke()
                else advanceFromStore(-1)
            },
            favorite = { toggleFavoriteExternal(); externalStateRefresher?.invoke() },
            voice = { /* 后台无 UI，语音入口不假装可用 */ },
        )
    }

    /** 无控制器时按落盘队列恢复播放（耳机单击/恢复共用）。 */
    private fun resumeFromStore() {
        serviceScope.launch {
            try {
                val store = Store(this@PlaybackService)
                val queue = store.lastQueue
                if (queue.isEmpty()) return@launch
                val index = store.lastIndex.coerceIn(0, queue.lastIndex)
                val item = resolveResumptionItem(store, queue[index], index)
                    ?: return@launch
                queueSize = queue.size
                syncExternalModeFromStore(store)
                val p = exoPlayer ?: return@launch
                p.setPlaybackSpeed(store.playbackSpeed)
                val dur = queue[index].durationMs
                var pos = store.lastPositionMs.coerceAtLeast(0)
                if (dur > 0 && pos >= dur - 1000) pos = 0
                p.setMediaItem(item, pos)
                p.prepare(); p.play()
                // 真正开播才触发整曲缓存（解析阶段不触发）
                DownloadManager.onPlaybackStarted(
                    this@PlaybackService, queue[index],
                    if (store.dataSaver) minOf(store.qualityBr, 128)
                    else store.qualityBr,
                    item.localConfiguration?.uri?.toString(),
                )
            } catch (_: Exception) { /* 恢复失败静默，等用户打开 App */ }
        }
    }

    /** 无控制器时按落盘队列+播放模式切歌（随机/循环口径与 PlayerController 一致）。 */
    private fun advanceFromStore(delta: Int) {
        serviceScope.launch {
            try {
                val store = Store(this@PlaybackService)
                val queue = store.lastQueue
                if (queue.isEmpty()) return@launch
                val curMediaId = exoPlayer?.currentMediaItem?.mediaId
                var cur = if (curMediaId != null) {
                    QueueMapping.indexForMediaId(queue, curMediaId)
                } else -1
                if (cur !in queue.indices) {
                    cur = store.lastIndex.coerceIn(0, queue.lastIndex)
                }
                val mode = PlayMode.fromName(store.playMode)
                val target = when {
                    queue.size == 1 -> 0
                    delta > 0 && mode == PlayMode.SHUFFLE ->
                        QueueMapping.shuffleNextIndex(queue.size, cur)
                    delta > 0 -> (cur + 1) % queue.size
                    else -> (cur - 1 + queue.size) % queue.size
                }
                val item = resolveResumptionItem(store, queue[target], target)
                    ?: return@launch
                queueSize = queue.size
                store.saveLastQueue(queue, target, 0)
                val p = exoPlayer ?: return@launch
                p.setMediaItem(item, 0)
                p.prepare(); p.play()
                DownloadManager.onPlaybackStarted(
                    this@PlaybackService, queue[target],
                    if (store.dataSaver) minOf(store.qualityBr, 128)
                    else store.qualityBr,
                    item.localConfiguration?.uri?.toString(),
                )
                favoriteState = store.isFavorite(queue[target])
                externalStateRefresher?.invoke()
            } catch (_: Exception) { }
        }
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo,
    ): MediaLibraryService.MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        externalStateRefresher = null
        serviceScope.cancel()
        try { unregisterReceiver(noisyReceiver) } catch (_: Exception) { }
        session?.run { player.release(); release() }
        session = null
        carLibrary?.release()
        carLibrary = null
        carCallback = null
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

        // ---- 对外真实状态（MediaSession 随机/循环/倍速/收藏/模式） ----
        // 队列决策在 PlayerController，ExoPlayer 侧随机/循环恒关；
        // 但对外（车载/蓝牙/通知/系统媒体面板）必须报真实模式，
        // 否则外部看到的永远是「不随机、不循环」。QueueAwarePlayer
        // 读这里回答 getShuffleModeEnabled/getRepeatMode，外部改模式
        // 经回调进 PlayerController 同一决策层，不与队列逻辑打架。
        @Volatile var externalShuffle: Boolean = false
        @Volatile var externalRepeatMode: Int = Player.REPEAT_MODE_ALL
        @Volatile var externalSpeed: Float = 1f
        @Volatile var playModeLabel: String = PlayMode.REPEAT_ALL.label
        @Volatile var favoriteState: Boolean = false

        /** 外部改随机/循环/倍速的回调（PlayerController 注册）。 */
        @Volatile var onExternalSetShuffle: ((Boolean) -> Unit)? = null
        @Volatile var onExternalSetRepeat: ((Int) -> Unit)? = null
        @Volatile var onExternalSetSpeed: ((Float) -> Unit)? = null
        @Volatile var onExternalToggleFavorite: (() -> Unit)? = null
        @Volatile var onExternalCycleMode: (() -> Unit)? = null

        /** 服务注册：刷新通知按钮 + 派发模式变更事件给控制器。 */
        @Volatile var externalStateRefresher: (() -> Unit)? = null

        /** App 是否在前台（PlayerController 以 Activity 计数维护）：ticker/频谱门控。 */
        @Volatile var uiForeground: Boolean = true

        const val ACTION_TOGGLE_FAVORITE =
            "com.xthlove.flymemusic.action.TOGGLE_FAVORITE"
        const val ACTION_CYCLE_MODE =
            "com.xthlove.flymemusic.action.CYCLE_PLAY_MODE"

        /** 按落盘播放模式对齐对外状态（服务冷启/恢复时）。 */
        fun syncExternalModeFromStore(store: Store) {
            val mode = PlayMode.fromName(store.playMode)
            externalShuffle = mode == PlayMode.SHUFFLE
            externalRepeatMode = when (mode) {
                PlayMode.REPEAT_ALL -> Player.REPEAT_MODE_ALL
                PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
                PlayMode.SEQUENCE, PlayMode.SHUFFLE -> Player.REPEAT_MODE_OFF
            }
            playModeLabel = mode.label
            externalSpeed = store.playbackSpeed
        }

        /** PlayerController 状态变化后调用：对外状态与通知按钮同步。 */
        fun notifyExternalStateChanged() {
            externalStateRefresher?.invoke()
        }

        // ---- 响度测量结果（音频线程写、主线程读） ----
        @Volatile var measuredForMediaId: String = ""
        /** 有效样本（高于 -50dBFS 门限）RMS，dBFS；无数据为 NaN。 */
        @Volatile var measuredRmsDb: Double = Double.NaN
        @Volatile var measuredPeakDb: Double = Double.NaN
        @Volatile var measuredActiveSamples: Long = 0
        @Volatile var measuredSampleRate: Int = 0
        @Volatile var measuredChannels: Int = 2
        /**
         * 稳健响度估计（分块 RMS 去头尾后的能量均值，dBFS）：
         * 不被前奏/间奏/尾奏的安静段或单次爆点带偏，无数据 NaN。
         */
        @Volatile var measuredRobustRmsDb: Double = Double.NaN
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

    // 自维护监听表：模式状态在 companion 里、ExoPlayer 本体不变，
    // 模式变化时要手动给已连控制器派发事件，否则车载/系统面板
    // 的随机/循环图标永远停在连接那一刻。
    private val listeners = mutableSetOf<Player.Listener>()

    override fun addListener(listener: Player.Listener) {
        synchronized(listeners) { listeners.add(listener) }
        super.addListener(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        synchronized(listeners) { listeners.remove(listener) }
        super.removeListener(listener)
    }

    /** 对外模式/倍速变化后派发（服务 externalStateRefresher 调用）。 */
    fun notifyModeChanged() {
        val snapshot = synchronized(listeners) { listeners.toList() }
        for (l in snapshot) {
            try {
                l.onShuffleModeEnabledChanged(PlaybackService.externalShuffle)
                l.onRepeatModeChanged(PlaybackService.externalRepeatMode)
                l.onPlaybackParametersChanged(
                    PlaybackParameters(PlaybackService.externalSpeed),
                )
            } catch (_: Exception) { /* 单个控制器异常不影响其他 */ }
        }
    }

    override fun getAvailableCommands(): Player.Commands {
        val base = super.getAvailableCommands()
        val builder = Player.Commands.Builder().addAll(base)
            // 随机/循环/倍速对外始终可改：改动进 PlayerController
            // 决策层（见 setShuffleModeEnabled 等），不写 ExoPlayer。
            .add(Player.COMMAND_SET_SHUFFLE_MODE)
            .add(Player.COMMAND_SET_REPEAT_MODE)
            .add(Player.COMMAND_SET_SPEED_AND_PITCH)
        if (PlaybackService.queueSize > 1) {
            builder
                .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_NEXT)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
        }
        return builder.build()
    }

    override fun isCommandAvailable(command: Int): Boolean =
        super.isCommandAvailable(command) ||
            command == Player.COMMAND_SET_SHUFFLE_MODE ||
            command == Player.COMMAND_SET_REPEAT_MODE ||
            command == Player.COMMAND_SET_SPEED_AND_PITCH ||
            (PlaybackService.queueSize > 1 && command in intArrayOf(
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS,
            ))

    // 对外报真实模式（决策层状态），不报 ExoPlayer 的恒关值
    override fun getShuffleModeEnabled(): Boolean =
        PlaybackService.externalShuffle

    override fun getRepeatMode(): Int = PlaybackService.externalRepeatMode

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        // 外部（车载/蓝牙/系统面板）改随机：进 PlayerController
        // 同一 PlayMode 决策，预加载窗口随之修剪/重挂，不打架。
        // 控制器不在时落盘模式，恢复/UI 打开后以落盘为准。
        val handler = PlaybackService.onExternalSetShuffle
        if (handler != null) handler.invoke(shuffleModeEnabled)
        else PlaybackService.externalShuffle = shuffleModeEnabled
    }

    override fun setRepeatMode(repeatMode: Int) {
        val handler = PlaybackService.onExternalSetRepeat
        if (handler != null) handler.invoke(repeatMode)
        else PlaybackService.externalRepeatMode = repeatMode
    }

    override fun getPlaybackParameters(): PlaybackParameters =
        PlaybackParameters(PlaybackService.externalSpeed)

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        // 先真应用到 ExoPlayer（听感即时），再同步决策层落盘/状态；
        // PlayerController.setSpeed 回写同值时由其等值守卫防回环。
        super.setPlaybackParameters(playbackParameters)
        PlaybackService.externalSpeed = playbackParameters.speed
        PlaybackService.onExternalSetSpeed?.invoke(playbackParameters.speed)
    }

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
 * 响度测量处理器：PCM 原样拷贝交出，只旁路统计。
 * 算法（ReplayGain 思路的尽力实现，流媒体无响度标签只能实测）：
 * 对高于 -50dBFS 门限的有效样本算 RMS（门限排除前奏静音拉低均值），
 * 同时记峰值；另按约 0.5 秒分块统计块 RMS，去掉最响/最安静各
 * 10% 后能量平均得稳健估计——只看全程 RMS 会被长前奏、间奏、
 * 尾奏安静段拉低、把增益算过头（副歌破音），分块去头尾后
 * 接近「主体段落响度」。PlayerController 分阶段（6s 临时/
 * 20s/45s 精修）用稳健估计算增益，峰值封顶防削波。
 * 仅 16bit/float PCM 测量，其余格式旁路；只读 duplicate
 * 测量，输出恒为自有 scratch 拷贝（透传会跳过下游限幅）。
 * 响度均衡关闭时 isActive=false，DefaultAudioSink 整链跳过本处理器。
 */
private class LoudnessMeasureProcessor : AudioProcessor {
    private var inputFormat: AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var scratch: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    // 累计器（音频线程写；resetMeasurement 从主线程调用，竞态只丢个别样本）
    @Volatile private var sumSquares = 0.0
    @Volatile private var activeSamples = 0L
    @Volatile private var peak = 0.0

    // 分块统计：块内有效样本平方和/计数，满约 0.5 秒有效样本成一块
    private var blockSumSquares = 0.0
    private var blockActive = 0L
    private val blockRmsDb = ArrayList<Double>(256)
    private var blocksSincePublish = 0

    fun resetMeasurement(mediaId: String) {
        sumSquares = 0.0; activeSamples = 0; peak = 0.0
        blockSumSquares = 0.0; blockActive = 0
        synchronized(blockRmsDb) { blockRmsDb.clear() }
        blocksSincePublish = 0
        PlaybackService.measuredForMediaId = mediaId
        PlaybackService.measuredRmsDb = Double.NaN
        PlaybackService.measuredPeakDb = Double.NaN
        PlaybackService.measuredRobustRmsDb = Double.NaN
        PlaybackService.measuredActiveSamples = 0
    }

    /** 块满时记块 RMS 并周期性发布稳健估计（去头尾 10% 能量均值）。 */
    private fun onBlockSample(square: Double) {
        blockSumSquares += square
        blockActive++
        val rate = PlaybackService.measuredSampleRate
        val channels = PlaybackService.measuredChannels
        if (rate <= 0) return
        // blockActive 是抽样后计数（每 4 取 1）：0.5 秒有效样本的抽样量
        val blockTarget = rate.toLong() * channels / 8
        if (blockActive < blockTarget.coerceAtLeast(1024)) return
        val rmsDb = 10 * log10(blockSumSquares / blockActive)
        blockSumSquares = 0.0; blockActive = 0
        synchronized(blockRmsDb) {
            blockRmsDb.add(rmsDb)
            if (blockRmsDb.size > 720) blockRmsDb.removeAt(0) // 约 6 分钟窗
        }
        if (++blocksSincePublish < 4) return // 约 2 秒发布一次，省排序
        blocksSincePublish = 0
        val sorted = synchronized(blockRmsDb) { blockRmsDb.sorted() }
        if (sorted.size < 8) return // 数据太少，稳健估计不成立
        val trim = (sorted.size * 0.10).toInt()
        val kept = sorted.subList(trim, sorted.size - trim)
        if (kept.isEmpty()) return
        var energy = 0.0
        for (db in kept) energy += Math.pow(10.0, db / 10.0)
        PlaybackService.measuredRobustRmsDb =
            10 * log10(energy / kept.size)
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
        // 恒拷自有 scratch：零拷贝透传（输出=输入同对象）会让
        // Media3 跳过下游限幅器等处理器，满幅峰值直达输出爆音
        scratch = copyInputToScratch(inputBuffer, scratch)
        outputBuffer = scratch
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
                        if (a > gate) { sum += s * s; count++; onBlockSample(s * s) }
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
                        if (a > gate) { sum += s * s; count++; onBlockSample(s * s) }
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
