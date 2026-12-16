package com.xthlove.flymemusic.player

import android.content.ComponentName
import android.content.Context
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.xthlove.flymemusic.data.DownloadManager
import com.xthlove.flymemusic.data.GdApi
import com.xthlove.flymemusic.data.NeteaseApi
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.ambientMode
import com.xthlove.flymemusic.data.dataSaver
import com.xthlove.flymemusic.data.trafficMonthBytes
import com.xthlove.flymemusic.data.trafficMonthKey
import com.xthlove.flymemusic.data.ambientVolume
import com.xthlove.flymemusic.data.autoMixBeatAlign
import com.xthlove.flymemusic.data.autoMixEnabled
import com.xthlove.flymemusic.data.autoMixSec
import com.xthlove.flymemusic.data.floatingLyricEnabled
import com.xthlove.flymemusic.data.vocalMode
import com.xthlove.flymemusic.data.vocalStrength
import com.xthlove.flymemusic.widget.FloatingLyricService
import com.xthlove.flymemusic.widget.NowPlayingBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.pow

/** 旧循环枚举，仅作 [PlayerUiState.repeat] 派生兼容保留，不再是状态源。 */
enum class RepeatMode { OFF, ALL, ONE }

/**
 * 统一播放模式（唯一状态源，持久化在 Store.playMode）：
 * 顺序 / 列表循环 / 单曲循环 / 随机，四者互斥。
 * 旧版随机与循环是两个独立开关且直接写 ExoPlayer：shuffleModeEnabled
 * 会在预加载窗口内随机连播、repeatMode=ALL 循环的是窗口子集、
 * repeat ONE 时下一首已挂队列导致单曲循环失效——现全部收回本层决策，
 * ExoPlayer 侧 shuffleModeEnabled 恒 false、repeatMode 恒 OFF。
 */
enum class PlayMode(val label: String) {
    SEQUENCE("顺序播放"),
    REPEAT_ALL("列表循环"),
    REPEAT_ONE("单曲循环"),
    SHUFFLE("随机播放"),
    ;

    fun next(): PlayMode = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromName(name: String): PlayMode =
            entries.firstOrNull { it.name == name } ?: REPEAT_ALL
    }
}

/**
 * 队列下标 ↔ 曲目身份映射（修「点一首歌播放另一首 / 点的位置跟放的不一致」）。
 *
 * 根因有三，全部出在「裸下标 + 裸 key」上：
 * 1. 同一首歌可重复出现在队列里（歌单重复收录、搜索同曲多版本 id 相同、
 *    QQ 无 songid 时 id="0" 多首共用 key），mediaId 只写 track.key 时
 *    syncFromPlayer 用 indexOfFirst{key} 对回队列，播第二份会把
 *    currentIndex 跳回第一份，之后 next/previous/预加载窗口全从错位
 *    下标出发，听感就是点的位置与放的不一致、下一首串歌。
 * 2. playQueue 直接持有调用方的 List 引用：自建歌单 tracks 是
 *    MutableList、收藏/最近是 Store 的可变列表实例，外部增删会让
 *    已下发队列在 currentIndex 脚下移位。
 * 3. 入口只传下标：展示列表在点击前被筛选/去重/分页刷新替换时，
 *    下标指向的已是另一首，playQueue 还把越界下标 coerce 到队尾
 *    静默播错歌。
 *
 * 修法：点播一律传被点的 Track 本体（playClicked），在此按
 * 对象身份 → 提示下标的 key → 首个同 key 的顺序定位；队列入队即
 * 快照拷贝；下发 ExoPlayer 的 mediaId 带队列下标
 * （"source:id#下标"），窗口子集对回完整队列时精确到那一份，
 * 重复曲目不再串位。旧格式 mediaId（无 #下标，旧版本服务残留）
 * 仍按 key 首个匹配兜底。
 */
object QueueMapping {

    /** 入队快照：拷贝一份，外部列表后续增删/重排不影响已下发队列。 */
    fun snapshot(tracks: List<Track>): List<Track> = tracks.toList()

    /**
     * 在展示列表里定位被点的那首：先认对象身份（同一实例，重复曲目
     * 也能分清是哪一份），再认提示下标处的同 key（列表已刷新成新
     * 实例但顺序未变时保住位置），最后首个同 key。找不到返回 -1，
     * 调用方应单播被点曲目，绝不拿下标硬凑另一首。
     */
    fun resolveClickedIndex(
        tracks: List<Track>,
        clicked: Track,
        hintIndex: Int = -1,
    ): Int {
        if (hintIndex in tracks.indices && tracks[hintIndex] === clicked) {
            return hintIndex
        }
        val byIdentity = tracks.indexOfFirst { it === clicked }
        if (byIdentity >= 0) return byIdentity
        if (hintIndex in tracks.indices && tracks[hintIndex].key == clicked.key) {
            return hintIndex
        }
        return tracks.indexOfFirst { it.key == clicked.key }
    }

    /** 下发 ExoPlayer 的 mediaId：曲目 key + 队列下标，重复曲目各一份。 */
    fun mediaIdFor(queueIndex: Int, track: Track): String =
        "${track.key}#$queueIndex"

    /** mediaId 里的曲目 key（剥掉 #下标；旧格式原样返回）。 */
    fun trackKeyOfMediaId(mediaId: String): String {
        val sep = mediaId.lastIndexOf('#')
        if (sep <= 0) return mediaId
        val suffix = mediaId.substring(sep + 1)
        return if (suffix.isNotEmpty() && suffix.all { it.isDigit() }) {
            mediaId.substring(0, sep)
        } else {
            mediaId
        }
    }

    /**
     * ExoPlayer 窗口子集的当前 item 对回完整队列下标：先按 mediaId
     * 里的下标精确对（且该处 key 须一致，防队列已换），对不上再按
     * key 首个匹配（旧格式/队列重建兜底）。找不到返回 -1。
     */
    fun indexForMediaId(queue: List<Track>, mediaId: String): Int {
        val sep = mediaId.lastIndexOf('#')
        if (sep > 0) {
            val idx = mediaId.substring(sep + 1).toIntOrNull()
            if (idx != null && idx in queue.indices &&
                queue[idx].key == mediaId.substring(0, sep)
            ) {
                return idx
            }
        }
        val key = trackKeyOfMediaId(mediaId)
        return queue.indexOfFirst { it.key == key }
    }

    /** 两份列表是否为同一队列内容（同序同 key）：同队列切歌保留随机历史。 */
    fun isSameQueue(a: List<Track>, b: List<Track>): Boolean =
        a.size == b.size && a.indices.all { a[it].key == b[it].key }

    /**
     * 随机模式的下一首下标：不等于当前曲；只有 1 首时重播当前。
     * random 可注入以便确定性测试。注意：随机只决定「下一首」，
     * 用户点哪首永远播哪首（playClicked 不走这里）。
     */
    fun shuffleNextIndex(
        queueSize: Int,
        currentIndex: Int,
        random: kotlin.random.Random = kotlin.random.Random.Default,
    ): Int = when {
        queueSize <= 0 -> -1
        queueSize == 1 -> 0
        else -> {
            var idx = random.nextInt(queueSize)
            while (idx == currentIndex) idx = random.nextInt(queueSize)
            idx
        }
    }
}

/**
 * 均衡器预设：五段增益 dB，对应系统五段中心频率约
 * 60Hz / 230Hz / 910Hz / 3.6kHz / 14kHz（实际以设备为准）。
 */
data class EqPreset(val id: String, val label: String, val bandsDb: List<Float>)

val EQ_PRESETS = listOf(
    EqPreset("flat", "平直", listOf(0f, 0f, 0f, 0f, 0f)),
    EqPreset("pop", "流行", listOf(-1f, 2f, 4f, 3f, 1f)),
    EqPreset("rock", "摇滚", listOf(5f, 3f, -1f, 2f, 5f)),
    EqPreset("classical", "古典", listOf(4f, 2f, -2f, 2f, 4f)),
    EqPreset("jazz", "爵士", listOf(4f, 3f, -2f, 1f, 2f)),
    EqPreset("vocal", "人声", listOf(-3f, -1f, 4f, 4f, 1f)),
    EqPreset("bass", "低音增强", listOf(7f, 5f, 1f, 0f, 0f)),
)

data class PlayerUiState(
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val current: Track? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val playMode: PlayMode = PlayMode.REPEAT_ALL,
    val loading: Boolean = false,
    val error: String? = null,
    val lyrics: List<LyricLine> = emptyList(),
    val coverUrl: String = "",
    val abA: Long = -1,
    val abB: Long = -1,
    val speed: Float = 1f,
    val sleepRemainMin: Int = 0,
    /** 定时关闭「播完当前歌曲后停止」已武装。 */
    val sleepAfterCurrent: Boolean = false,
) {
    /** 派生兼容（AiEngine 等只读处）：随机是否开启。 */
    val shuffle: Boolean get() = playMode == PlayMode.SHUFFLE

    /** 派生兼容：旧循环语义（顺序/随机 = OFF）。 */
    val repeat: RepeatMode
        get() = when (playMode) {
            PlayMode.REPEAT_ALL -> RepeatMode.ALL
            PlayMode.REPEAT_ONE -> RepeatMode.ONE
            PlayMode.SEQUENCE, PlayMode.SHUFFLE -> RepeatMode.OFF
        }
}

/**
 * 播放控制中枢：连接 MediaSessionService，管理队列/随机/循环/A-B/倍速/
 * 睡眠定时/均衡器，并把播放记录写回 Store（最近+统计）。
 *
 * 切歌同步与提速（0.1.5）：
 * - 点切歌同一时刻：立即 pause 停上一首声音 + 状态切到新曲（画面），
 *   加载中 loading=true（播放钮转圈），绝不画面下一首、声音上一首。
 * - generation token：每次切歌自增并取消旧解析任务，快速连点只执行
 *   最后一次；旧请求即使回来也因代次不符被丢弃。
 * - 当前曲播放时后台预解析下一首（及上一首、再下一首）直链进缓存
 *   （150 秒有效期，GD 直链本身只短缓存 3 分钟），切歌命中缓存秒切；
 *   无缝播放开时还把下一首作为 MediaItem 挂进 ExoPlayer 队列预加载，
 *   seekToNext 即切。预解析让路：延迟启动、逐个串行、切歌时取消，
 *   前台解析与预解析同一首时共享同一个 in-flight 请求不重复发。
 *   GD 并发闸门（2）与 Cloudflare 拦截冷却在 GdApi 内部，本层不绕过
 *   冷却、不突破闸门，只靠取消预解析 + 共享请求给切歌让出优先级。
 */
class PlayerController(
    private val context: Context,
    private val store: Store,
    private val gd: GdApi,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controller: MediaController? = null

    /**
     * 冷启动恢复上次队列：迷你播放栏立即以暂停态显示（不伪造播放中）。
     * connect 后 syncFromPlayer 再与服务真实状态对齐：服务在播则跟随
     * 服务，服务无 item 则保留此暂停态，点播放走重解析并 seek 回位置。
     */
    private val restoredQueue: List<Track> = store.lastQueue
    private val restoredIndex: Int =
        if (restoredQueue.isEmpty()) -1
        else store.lastIndex.coerceIn(0, restoredQueue.lastIndex)
    private val restoredTrack: Track? = restoredQueue.getOrNull(restoredIndex)
    /** 恢复位置钳回曲内：上次播到结尾落盘的位置续播时从头来。 */
    private val restoredPositionMs: Long = run {
        val pos = store.lastPositionMs.coerceAtLeast(0)
        val dur = restoredTrack?.durationMs ?: 0
        if (dur > 0 && pos >= dur - 1000) 0 else pos
    }

    private val _state = MutableStateFlow(
        PlayerUiState(
            queue = restoredQueue,
            currentIndex = restoredIndex,
            current = restoredTrack,
            isPlaying = false,
            positionMs = if (restoredTrack != null) restoredPositionMs else 0,
            durationMs = restoredTrack?.durationMs ?: 0,
            playMode = PlayMode.fromName(store.playMode),
            coverUrl = restoredTrack?.coverUrl ?: "",
            speed = store.playbackSpeed,
        )
    )
    val state: StateFlow<PlayerUiState> = _state

    private var queue: List<Track> = restoredQueue

    /** 随机播放历史栈（队列下标）：随机模式 previous 回到上一首听过的。 */
    private val shuffleHistory = ArrayDeque<Int>()

    /** previous 弹栈回退时置位：这次切歌不把当前曲再压栈（防来回横跳）。 */
    private var suppressHistoryPush = false

    /** 上次位置落盘时刻（节拍保存节流用）。 */
    private var lastPositionSavedAt = 0L

    /**
     * 恢复态待 seek 位置：服务无 item 时点播放重解析，播起后 seek 到此。
     * -1 = 无待恢复位置（正常播放/已恢复）。
     */
    private var pendingRestorePositionMs: Long =
        if (restoredTrack != null && restoredPositionMs > 0) restoredPositionMs else -1L

    /**
     * stopAndClear 后置位：connect 迟到连上/迟到监听事件不许把
     * 服务里的旧 item 同步回来复活迷你栏；下次 playQueue 清除。
     */
    private var stoppedAndCleared = false
    private var resolveJob: Job? = null
    private var prefetchJob: Job? = null
    private var sleepJob: Job? = null
    private var lastRecordedKey: String? = null
    private var retriedKey: String? = null
    private var equalizer: Equalizer? = null
    private var eqSessionId = 0
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var enhancerSessionId = 0
    private var connectJob: Job? = null
    private val netease = NeteaseApi()

    // ---- 淡入淡出（音量包络）/ 响度均衡增益 ----
    /** 淡入淡出包络因子 0..1，与响度衰减因子相乘后下发 setVolume。 */
    private var fadeFactor = 1f
    /** 响度均衡衰减因子（增益为负时 <1；正增益走 LoudnessEnhancer）。 */
    private var baseVolume = 1f
    /**
     * AI 陪听串场压低因子（ducking）0..1：串场 TTS 说话时由
     * AiRadioHost 下发 <1 压低音乐、说完恢复 1。与淡入淡出/响度
     * 三者相乘，互不覆盖；不参与队列/切歌决策。
     */
    private var duckFactor = 1f
    /**
     * 每首歌音量记忆因子（第三批 B 35）0.05..1：TrackVolumeEngine
     * 按当前歌曲下发，切歌自动换值；与淡入淡出/响度/串场压低相乘。
     */
    private var trackVolumeFactor = 1f
    private var fadeOutJob: Job? = null
    private var fadeInJob: Job? = null
    private var gainJob: Job? = null
    /** 手动切歌时置位：新曲从静音淡入（旧曲立即停声保画面/声音同步）。 */
    private var pendingFadeIn = false
    /** 已为哪首歌应用过响度增益（存档或实测），避免重复平滑。 */
    private var gainAppliedKey: String? = null

    // ---- AutoMix 无缝串烧（副播放器预载+重叠交叉混音，见 AutoMix.kt） ----
    private val autoMix = AutoMixEngine(context)
    private var autoMixJob: Job? = null
    private var autoMixPhase = AutoMixPhase.IDLE
    private var autoMixTargetKey: String? = null
    private var autoMixTargetIndex: Int = -1
    /** 交接中：beginSwitch/startFadeIn 据此不取消副播放器、不抢音量包络。 */
    private var autoMixHandoff = false

    /** 切歌代次：每次切歌/重解析自增，旧代次的异步结果一律丢弃。 */
    private var generation = 0

    /**
     * 正在切换到的目标 mediaId（key#队列下标，解析中或 seek 过渡中）。
     * 非空且播放器当前 item 还不是它时，ticker/listener 不许把旧曲的
     * 进度/歌名写回状态——画面已切到新曲，声音已停，只等新曲就绪。
     */
    private var pendingKey: String? = null

    // 直链缓存：key = track.key|码率，150 秒有效（签名直链过期快）。
    private data class CachedUrl(val url: String, val expiresAt: Long)
    private val urlCache = LinkedHashMap<String, CachedUrl>()
    // 进行中的解析请求（前台与预解析共享，避免同首重复请求占 GD 闸门）。
    private val inFlight = HashMap<String, Deferred<String>>()

    /** 省流模式下播放音质压到 128k（不改用户存的默认音质，关掉即恢复）。 */
    private fun effectiveQuality(): Int =
        if (store.dataSaver) minOf(store.qualityBr, 128) else store.qualityBr

    private fun cacheKey(track: Track) = "${track.key}|${effectiveQuality()}"

    private fun cachedUrl(track: Track): String? = synchronized(urlCache) {
        val hit = urlCache[cacheKey(track)]
        if (hit != null && hit.expiresAt > System.currentTimeMillis()) hit.url else null
    }

    private fun putCache(track: Track, url: String) {
        synchronized(urlCache) {
            urlCache[cacheKey(track)] =
                CachedUrl(url, System.currentTimeMillis() + URL_CACHE_TTL_MS)
            while (urlCache.size > 24) urlCache.remove(urlCache.keys.first())
        }
    }

    private fun invalidateCache(track: Track) {
        synchronized(urlCache) { urlCache.remove(cacheKey(track)) }
    }

    /**
     * 取直链：缓存命中直接返回；同首已有解析在飞则共享等待；
     * 否则发起新请求（IO 线程），成功写缓存。失败抛异常带原因。
     * 请求本身走 GdApi 的并发闸门与拦截冷却，不绕过。
     */
    private suspend fun resolveUrl(track: Track): String {
        // 离线优先：已下载的歌直接播本地文件，不发网络请求
        DownloadManager.localUriFor(context, track)?.let { return it }
        cachedUrl(track)?.let { return it }
        val key = cacheKey(track)
        synchronized(inFlight) { inFlight[key] }?.let { return it.await() }
        // LAZY 启动 + 先登记后启动：本地曲/缓存秒回时 finally 也不会
        // 抢在登记前执行，避免 inFlight 留下过期僵尸条目
        val deferred = scope.async(Dispatchers.IO, kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val url = gd.streamUrl(track, effectiveQuality())
                putCache(track, url)
                url
            } finally {
                synchronized(inFlight) { inFlight.remove(key) }
            }
        }
        synchronized(inFlight) { inFlight[key] = deferred }
        deferred.start()
        return deferred.await()
    }

    fun connect() {
        // 桌面小组件按钮经此桥走完整队列逻辑
        NowPlayingBridge.register(this)
        // 车载/蓝牙/通知栏切歌回调（队列在本层，服务经此桥真切歌）
        PlaybackService.onExternalNext = { next() }
        PlaybackService.onExternalPrevious = { previous() }
        PlaybackService.queueSize = queue.size
        PlaybackService.pauseOnNoisy = store.pauseOnNoisy
        PlaybackService.loudnessMeasureEnabled = store.loudnessNorm
        // 体验组状态恢复：人声处理/环境音/悬浮歌词按存档生效
        ExperienceAudioState.vocalMode = VocalMode.fromId(store.vocalMode)
        ExperienceAudioState.vocalStrength = store.vocalStrength
        AmbientMixer.setMode(AmbientMode.fromId(store.ambientMode), store.ambientVolume)
        if (store.floatingLyricEnabled && !FloatingLyricService.isRunning) {
            // 无悬浮窗权限时 start 返回 false，设置页引导授权，不清开关
            FloatingLyricService.start(context)
        }
        if (controller != null || connectJob?.isActive == true) return
        connectJob = scope.launch { awaitController() }
    }

    /** 实时播放位置（歌词逐字高亮用，state 的 500ms 节拍太粗）。 */
    fun currentPositionMs(): Long {
        val c = controller
        // 服务无 item（冷启动恢复暂停态）时以 state 的恢复位置为准，
        // 不能被空播放器的 0 覆盖。
        return if (c?.currentMediaItem != null) c.currentPosition.coerceAtLeast(0)
        else _state.value.positionMs
    }

    /** ExoPlayer 侧随机/循环恒关：模式决策全部在本层（见 PlayMode）。 */
    private fun enforceExoModeOff(c: Player) {
        try {
            if (c.shuffleModeEnabled) c.shuffleModeEnabled = false
            if (c.repeatMode != Player.REPEAT_MODE_OFF) {
                c.repeatMode = Player.REPEAT_MODE_OFF
            }
        } catch (e: Exception) { /* 服务未就绪时下次 connect 再纠正 */ }
    }

    /** 摘掉已预加载挂在当前曲之后的 item（保证播完触发 STATE_ENDED）。 */
    private fun trimQueuedNext(c: MediaController) {
        try {
            while (c.mediaItemCount > c.currentMediaItemIndex + 1) {
                c.removeMediaItem(c.mediaItemCount - 1)
            }
        } catch (e: Exception) { /* 摘不掉时 advanceAfterEnd 仍会兜底决策 */ }
    }

    /** 队列快照落盘（playQueue/切歌时）：迷你栏冷启动恢复的数据源。 */
    private fun persistQueue(positionMs: Long) {
        val s = _state.value
        if (queue.isEmpty() || s.current == null) return
        store.saveLastQueue(queue, s.currentIndex, positionMs)
        lastPositionSavedAt = System.currentTimeMillis()
    }

    /** 位置落盘（暂停强制 / 播放节拍节流 5 秒）。 */
    private fun persistPosition(positionMs: Long, force: Boolean = false) {
        val s = _state.value
        if (queue.isEmpty() || s.current == null) return
        val now = System.currentTimeMillis()
        if (!force && now - lastPositionSavedAt < POSITION_SAVE_INTERVAL_MS) return
        store.saveLastPosition(positionMs)
        lastPositionSavedAt = now
    }

    /** 等 MediaController 连上再返回，避免首次点播时 controller 还是 null 被误报「拿不到链接」。 */
    private suspend fun awaitController(): MediaController? {
        controller?.let { return it }
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        val c = kotlinx.coroutines.suspendCancellableCoroutine<MediaController?> { cont ->
            future.addListener({
                val built = try { future.get() } catch (e: Exception) { null }
                if (cont.isActive) cont.resume(built) { }
            }, MoreExecutors.directExecutor())
        }
        if (c != null && controller == null) {
            controller = c
            c.addListener(playerListener)
            c.setPlaybackSpeed(store.playbackSpeed)
            // 播放模式全部由本层决策：ExoPlayer 侧恒关随机/循环，
            // 否则它会在预加载窗口内自行随机/循环，与手动逻辑冲突。
            // （旧版本可能已把开关写进服务，这里连上即纠正。）
            enforceExoModeOff(c)
            if (stoppedAndCleared) {
                try { c.stop(); c.clearMediaItems() } catch (e: Exception) { }
            } else {
                syncFromPlayer()
            }
            startTicker()
        }
        return controller
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // 切换中画面已是新曲，声音必须保持停，直到新曲真正出声
            _state.value = _state.value.copy(isPlaying = isPlaying && pendingKey == null)
            // 暂停即落盘位置（通知栏/耳机暂停也走这里）；切换中的
            // 程序化 pause 不落盘，避免把新曲位置写成旧曲的。
            if (!isPlaying && pendingKey == null) {
                controller?.let { persistPosition(it.currentPosition.coerceAtLeast(0), force = true) }
            }
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val mediaId = mediaItem?.mediaId
            if (pendingKey != null && mediaId != pendingKey) return // 旧曲的迟到事件
            if (mediaId != null && mediaId == pendingKey) pendingKey = null
            syncFromPlayer()
            val c = controller
            if (c != null && c.playbackState == Player.STATE_READY) {
                _state.value = _state.value.copy(loading = false)
            }
            val cur = _state.value.current
            if (cur != null && QueueMapping.trackKeyOfMediaId(mediaId ?: "") == cur.key &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            ) {
                onTrackStarted(cur, generation)
                schedulePrefetch(generation, _state.value.currentIndex)
            }
        }
        override fun onPlaybackStateChanged(playbackState: Int) {
            val mediaId = controller?.currentMediaItem?.mediaId
            if (pendingKey != null && mediaId != pendingKey) return // 切换中不许旧曲改状态
            syncFromPlayer()
            if (playbackState == Player.STATE_ENDED) {
                advanceAfterEnd()
                return
            }
            _state.value = _state.value.copy(
                loading = playbackState == Player.STATE_BUFFERING || pendingKey != null,
            )
        }
        override fun onPlayerError(error: PlaybackException) {
            val mediaId = controller?.currentMediaItem?.mediaId
            if (pendingKey != null && mediaId != pendingKey) return
            val cur = _state.value.current ?: return
            // 直链是限时签名的：先现取新直链自动重试一次，再报具体错误
            if (retriedKey != cur.key) {
                retriedKey = cur.key
                invalidateCache(cur)
                val gen = ++generation
                prefetchJob?.cancel()
                pendingKey = QueueMapping.mediaIdFor(_state.value.currentIndex, cur)
                val pos = _state.value.positionMs
                _state.value = _state.value.copy(loading = true, error = null, isPlaying = false)
                resolveJob?.cancel()
                resolveJob = scope.launch {
                    val fresh = try { resolveUrl(cur) } catch (e: Exception) { null }
                    val c = controller
                    if (gen != generation) return@launch
                    if (fresh != null && c != null) {
                        startPlayback(c, cur, fresh, gen, pos)
                    } else {
                        pendingKey = null
                        _state.value = _state.value.copy(
                            loading = false,
                            error = "播放失败（${error.errorCodeName}），重取链接也失败，可切下一首",
                        )
                    }
                }
            } else {
                pendingKey = null
                _state.value = _state.value.copy(
                    loading = false, isPlaying = false,
                    error = "播放失败（${error.errorCodeName}），可切下一首或换音源",
                )
            }
        }
    }

    private fun syncFromPlayer() {
        if (stoppedAndCleared) return
        val c = controller ?: return
        // 按 mediaId 对回完整队列：下发给 ExoPlayer 的是窗口子集，
        // 用下标对会错位（封面/歌名/错误提示串到别的歌，装机截图实锤）。
        val mediaId = c.currentMediaItem?.mediaId
        if (pendingKey != null && mediaId != pendingKey) {
            // 切换中：画面已是新曲，不许旧曲写回状态
            return
        }
        if (mediaId == null) {
            // 服务无 item（冷启动/进程重建后服务未播）：保留恢复的
            // 暂停态，迷你栏不消失；只纠正 isPlaying，不伪造播放中。
            if (_state.value.isPlaying) {
                _state.value = _state.value.copy(isPlaying = false)
            }
            return
        }
        // 服务有真实 item：位置以服务为准，待恢复位置作废
        pendingRestorePositionMs = -1L
        val idx = QueueMapping.indexForMediaId(queue, mediaId)
        if (idx < 0) {
            // 服务在播但 mediaId 不在队列（进程重建后队列对不上等）：
            // 用 mediaMetadata 构造占位 Track 显示，保证迷你栏不消失；
            // 队列收敛为这一首，后续切歌/持久化都以它为准。
            val item = c.currentMediaItem ?: return
            val placeholder = placeholderTrack(item, c.duration)
            queue = listOf(placeholder)
            PlaybackService.queueSize = queue.size
            shuffleHistory.clear()
            trimQueuedNext(c) // 队列已收敛为一首，旧预加载下一首摘掉
            _state.value = _state.value.copy(
                queue = queue,
                currentIndex = 0,
                current = placeholder,
                isPlaying = c.isPlaying && pendingKey == null,
                positionMs = c.currentPosition.coerceAtLeast(0),
                durationMs = when {
                    c.duration > 0 -> c.duration
                    else -> placeholder.durationMs
                },
                lyrics = emptyList(),
                coverUrl = placeholder.coverUrl,
                error = null,
            )
            persistQueue(c.currentPosition.coerceAtLeast(0))
            return
        }
        val cur = queue[idx]
        val changed = cur.key != _state.value.current?.key
        _state.value = _state.value.copy(
            queue = queue,
            currentIndex = idx,
            current = cur,
            // 切歌即清上一首的歌词/封面/错误，状态只跟随当前曲
            lyrics = if (changed) emptyList() else _state.value.lyrics,
            coverUrl = if (changed) cur.coverUrl else _state.value.coverUrl,
            error = if (changed) null else _state.value.error,
            positionMs = c.currentPosition.coerceAtLeast(0),
            isPlaying = c.isPlaying && pendingKey == null,
            durationMs = when {
                changed && cur.durationMs > 0 -> cur.durationMs
                c.duration > 0 -> c.duration
                else -> cur.durationMs
            },
        )
        if (changed) persistQueue(c.currentPosition.coerceAtLeast(0))
    }

    /** 服务 item 不在队列时由 mediaMetadata 构造的占位曲（仅展示/续播）。 */
    private fun placeholderTrack(item: MediaItem, playerDurationMs: Long): Track {
        val md = item.mediaMetadata
        val mediaId = QueueMapping.trackKeyOfMediaId(item.mediaId)
        val sep = mediaId.indexOf(':')
        val source = if (sep > 0) mediaId.substring(0, sep) else "netease"
        val id = if (sep > 0) mediaId.substring(sep + 1) else mediaId
        return Track(
            id = id,
            name = md.title?.toString()?.takeIf { it.isNotBlank() }
                ?: md.displayTitle?.toString()?.takeIf { it.isNotBlank() }
                ?: "未知歌曲",
            artists = listOfNotNull(
                md.artist?.toString()?.takeIf { it.isNotBlank() }
                    ?: md.albumArtist?.toString()?.takeIf { it.isNotBlank() }
            ),
            album = md.albumTitle?.toString() ?: "",
            source = source,
            durationMs = md.durationMs?.takeIf { it > 0 }
                ?: playerDurationMs.coerceAtLeast(0),
            coverUrl = md.artworkUri?.toString() ?: "",
        )
    }

    private fun startTicker() {
        scope.launch {
            while (isActive) {
                val c = controller
                // 服务无 item（恢复暂停态）时不读空播放器位置，
                // 否则恢复位置会被 0 覆盖、迷你栏进度归零。
                if (c != null && !stoppedAndCleared && c.currentMediaItem != null &&
                    !(pendingKey != null &&
                        c.currentMediaItem?.mediaId != pendingKey)
                ) {
                    val pos = c.currentPosition.coerceAtLeast(0)
                    val s = _state.value
                    if (s.abA >= 0 && s.abB > s.abA && pos >= s.abB) c.seekTo(s.abA)
                    // 23 静音段/长前奏跳过（默认关；判定与误跳防护见 SilenceSkip.kt）
                    SilenceSkipEngine.onTick(store, s, pos) { target -> c.seekTo(target) }
                    maybeStartFadeOut(c, pos)
                    maybeApplyMeasuredGain()
                    maybeAutoMix(c, pos)
                    _state.value = s.copy(
                        positionMs = pos,
                        durationMs = if (c.duration > 0) c.duration else s.durationMs,
                    )
                    // 位置节拍落盘（节流 5 秒）：进程被杀后也能恢复进度
                    if (c.isPlaying && pendingKey == null &&
                        QueueMapping.trackKeyOfMediaId(
                            c.currentMediaItem?.mediaId ?: "") == s.current?.key
                    ) {
                        persistPosition(pos)
                    }
                }
                // 小组件/锁屏歌词快照（桥内按曲目+歌词行去重）
                NowPlayingBridge.publish(context, _state.value)
                delay(500)
            }
        }
    }

    private fun onTrackStarted(track: Track, gen: Int) {
        store.addRecent(track)
        if (lastRecordedKey != track.key) {
            lastRecordedKey = track.key
            store.addEvent(
                PlayEvent(track.key, track.name, track.artistText, track.source,
                    System.currentTimeMillis(),
                    if (track.durationMs > 0) track.durationMs else 210_000)
            )
            // 本月播放流量估算：码率×时长（本地/已下载不计，无损按 900kbps 估）
            if (track.source != "local" &&
                com.xthlove.flymemusic.data.DownloadManager
                    .localFile(track) == null
            ) {
                val cal = java.util.Calendar.getInstance()
                val monthKey = "%04d-%02d".format(
                    cal.get(java.util.Calendar.YEAR),
                    cal.get(java.util.Calendar.MONTH) + 1,
                )
                if (store.trafficMonthKey != monthKey) {
                    store.trafficMonthKey = monthKey
                    store.trafficMonthBytes = 0
                }
                val kbps = if (effectiveQuality() >= 999) 900 else effectiveQuality()
                val sec = (if (track.durationMs > 0) track.durationMs else 210_000) / 1000
                store.trafficMonthBytes += kbps * 1000L / 8 * sec
            }
        }
        scope.launch {
            val cover = try { gd.picUrl(track) } catch (e: Exception) { null }
            if (gen == generation && _state.value.current?.key == track.key && cover != null) {
                _state.value = _state.value.copy(coverUrl = cover)
            }
        }
        scope.launch {
            // 网易云先走官方 lyric/v1：YRC 逐字轴 + 翻译 + 罗马音一次拿全；
            // 拿不到再回落 GD/本地 Go 歌词链（增强 LRC 也能出逐字轴）。
            // 离线优先：已下载歌曲用落盘歌词，断网也有歌词
            val lines = DownloadManager.localLyrics(context, track) ?: try {
                if (track.source == "netease") {
                    val yrc = try { netease.lyricYrc(track.lyricId) }
                        catch (e: Exception) { emptyList() }
                    if (yrc.isNotEmpty()) yrc else gd.lyric(track)
                } else gd.lyric(track)
            } catch (e: Exception) { emptyList() }
            if (gen == generation && _state.value.current?.key == track.key) {
                _state.value = _state.value.copy(lyrics = lines)
            }
        }
        applyLoudnessForTrack(track, smoothMs = 350)
        if (pendingFadeIn || fadeFactor < 0.99f) startFadeIn()
    }

    private fun mediaItem(track: Track, url: String, queueIndex: Int): MediaItem =
        MediaItem.Builder()
            // mediaId 带队列下标：同一首歌在队列里出现多次时，
            // 窗口子集对回完整队列能精确到被点的那一份（见 QueueMapping）
            .setMediaId(QueueMapping.mediaIdFor(queueIndex, track))
            .setUri(url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.name)
                    .setDisplayTitle(track.name)
                    .setArtist(track.artistText)
                    .setAlbumArtist(track.artistText)
                    .setAlbumTitle(track.album)
                    .apply {
                        if (track.durationMs > 0) setDurationMs(track.durationMs)
                        if (queueIndex in queue.indices && queue.size > 1) {
                            setTrackNumber(queueIndex + 1)
                            setTotalTrackCount(queue.size)
                        }
                    }
                    .apply {
                        // 只用这首歌自己的封面；当前曲封面已回填时可用回填值。
                        // 旧版对窗口里每首歌都填当前曲封面，通知栏封面会串歌。
                        val cover = track.coverUrl.ifBlank {
                            if (_state.value.current?.key == track.key) _state.value.coverUrl
                            else ""
                        }
                        if (cover.isNotBlank()) {
                            setArtworkUri(Uri.parse(largeArtworkUrl(cover)))
                        }
                    }
                    .build()
            )
            .build()

    /**
     * 切歌第一步（同步执行）：停上一首声音 + 画面切到新曲 + loading。
     * 返回新代次。调用方随后要么 seekToNext/Previous（已预加载），
     * 要么解析直链后 startPlayback。
     */
    private fun beginSwitch(target: Track, index: Int, positionMs: Long = 0): Int {
        // AutoMix 交接本身调用时保留副播放器；其他任何切歌都取消混音
        val isAutoMixHandoff = autoMixHandoff &&
            target.key == autoMixTargetKey && index == autoMixTargetIndex
        if (!isAutoMixHandoff) cancelAutoMix()
        val gen = ++generation
        resolveJob?.cancel()
        prefetchJob?.cancel() // 预解析让路给前台切歌（同首 in-flight 仍共享）
        fadeOutJob?.cancel(); fadeInJob?.cancel()
        if (isAutoMixHandoff) {
            // fadeFactor 保持≈0（副播放器在出声），交接完成手动爬升
        } else if (pendingFadeIn && store.crossfadeEnabled) {
            // 手动切歌淡入：新曲从静音起，onTrackStarted 时包络爬升
            fadeFactor = 0f
        } else if (!store.crossfadeEnabled) {
            fadeFactor = 1f
        }
        // 自动连播淡出后 fadeFactor≈0 保留，新曲淡入接续
        applyVolume()
        pendingKey = QueueMapping.mediaIdFor(index, target)
        retriedKey = null
        controller?.pause() // 立即停上一首声音，不等解析
        _state.value = _state.value.copy(
            queue = queue, current = target, currentIndex = index,
            isPlaying = false, loading = true, error = null,
            lyrics = emptyList(), positionMs = positionMs,
            durationMs = target.durationMs,
            coverUrl = target.coverUrl, abA = -1, abB = -1,
        )
        // 切歌即落盘队列快照：解析中途进程被杀也能恢复到这首
        persistQueue(positionMs)
        return gen
    }

    /** 直链到手后真正开播（代次过期则丢弃，快速连点只播最后一次）。 */
    private fun startPlayback(
        c: MediaController, track: Track, url: String, gen: Int, startPos: Long = 0,
    ) {
        if (gen != generation) return
        pendingKey = null
        enforceExoModeOff(c)
        // loading 先置位再 prepare：READY 回调即使同步触发也能正确清掉
        _state.value = _state.value.copy(loading = true, isPlaying = false, error = null)
        c.setMediaItem(
            mediaItem(track, url, _state.value.currentIndex), startPos)
        c.prepare(); c.play()
        onTrackStarted(track, gen)
        schedulePrefetch(gen, _state.value.currentIndex)
    }

    /**
     * 播放一个列表，从 startIndex 开始。
     * userInitiated=false 仅供自动连播等内部调用：不解除
     * 「播完当前歌曲后停止」，也不触发手动切歌淡入。
     */
    fun playQueue(
        tracks: List<Track>,
        startIndex: Int,
        userInitiated: Boolean = true,
        startPositionMs: Long = 0,
    ) {
        if (tracks.isEmpty()) return
        stoppedAndCleared = false
        connect()
        if (userInitiated && _state.value.sleepAfterCurrent) setSleepAfterCurrent(false)
        val index = startIndex.coerceIn(0, tracks.lastIndex)
        // 入队即快照：绝不持有调用方的列表引用（自建歌单 tracks 是
        // MutableList、收藏/最近是 Store 可变列表，外部增删会让队列
        // 在 currentIndex 脚下移位，点的位置与放的就对不上）。
        // 与现队列同序同 key 视为同队列（入口每次传的都是新列表实例，
        // 只认 === 会把随机历史误清），复用现队列保住下标稳定。
        val sameQueue = tracks === queue ||
            (queue.isNotEmpty() && QueueMapping.isSameQueue(tracks, queue))
        val snapshot = if (sameQueue) queue else QueueMapping.snapshot(tracks)
        // 随机历史：同队列内切到别首时把离开的这首压栈，
        // previous 据此回到上一首听过的；换新队列则历史作废。
        if (sameQueue) {
            val from = _state.value.currentIndex
            if (_state.value.playMode == PlayMode.SHUFFLE &&
                !suppressHistoryPush && from in queue.indices && from != index &&
                shuffleHistory.lastOrNull() != from
            ) {
                shuffleHistory.addLast(from)
                while (shuffleHistory.size > 200) shuffleHistory.removeFirst()
            }
        } else {
            shuffleHistory.clear()
        }
        suppressHistoryPush = false
        queue = snapshot
        PlaybackService.queueSize = queue.size
        val start = queue[index]
        val gen = beginSwitch(start, index, startPositionMs)
        // 缓存命中 + 播放器已连上：同一调用栈内停旧播新，秒切
        val hit = cachedUrl(start)
        val c0 = controller
        if (hit != null && c0 != null) {
            startPlayback(c0, start, hit, gen, startPositionMs)
            return
        }
        resolveJob = scope.launch {
            val c = awaitController()
            if (gen != generation) return@launch
            if (c == null) {
                pendingKey = null
                _state.value = _state.value.copy(loading = false, error = "播放服务启动失败，请重试")
                return@launch
            }
            // 直链限时签名，播放时现取（缓存有效期内复用），不用旧链接
            val url = hit ?: try {
                resolveUrl(start)
            } catch (e: Exception) {
                if (gen == generation) {
                    pendingKey = null
                    _state.value = _state.value.copy(
                        loading = false, error = e.message ?: "拿不到播放链接")
                }
                return@launch
            }
            startPlayback(c, start, url, gen, startPositionMs)
        }
    }

    /**
     * 点播入口（所有列表点击走这里）：传被点的 Track 本体而非裸下标，
     * 按身份/key 在展示列表里定位（见 QueueMapping.resolveClickedIndex），
     * 展示列表被筛选/去重/分页刷新换过也播被点的那首；列表里找不到
     * （点击前已被刷新掉）就单播这一首，绝不 coerce 下标播另一首。
     * 随机模式同样如此：随机只决定自动下一首，点哪首播哪首。
     */
    fun playClicked(
        tracks: List<Track>,
        clicked: Track,
        hintIndex: Int = -1,
        userInitiated: Boolean = true,
    ) {
        val index = QueueMapping.resolveClickedIndex(tracks, clicked, hintIndex)
        if (index < 0) {
            playQueue(listOf(clicked), 0, userInitiated)
        } else {
            playQueue(tracks, index, userInitiated)
        }
    }

    /**
     * 后台预解析：下一首 → 上一首 → 再下一首，逐个串行、延迟启动，
     * 给当前曲的封面/歌词请求让路；切歌时整任务取消。
     * 无缝播放开时把已解析的下一首/上一首挂进 ExoPlayer 队列预加载
     * （addMediaItem 不打断当前播放），通知栏切歌与自动连播都走原生队列。
     * 随机播放时下一首不可预测，不预解析，省 GD 配额。
     */
    private fun schedulePrefetch(gen: Int, centerIndex: Int) {
        prefetchJob?.cancel()
        if (queue.size <= 1 || centerIndex !in queue.indices) return
        val mode = _state.value.playMode
        if (mode == PlayMode.SHUFFLE || mode == PlayMode.REPEAT_ONE) {
            // 随机下一首不可预测、单曲循环播完要回到本曲：
            // 都不预解析/不挂下一首，并摘掉此前已挂的，
            // 保证播完触发 STATE_ENDED 由 advanceAfterEnd 决策。
            controller?.let { c ->
                if (QueueMapping.indexForMediaId(
                        queue, c.currentMediaItem?.mediaId ?: "") == centerIndex) {
                    trimQueuedNext(c)
                }
            }
            return
        }
        // SEQUENCE 队尾不绕回；只有 REPEAT_ALL 队尾挂队首
        val repeatAll = mode == PlayMode.REPEAT_ALL
        val nextIdx = when {
            centerIndex + 1 < queue.size -> centerIndex + 1
            repeatAll -> 0
            else -> -1
        }
        val prevIdx = when {
            centerIndex - 1 >= 0 -> centerIndex - 1
            repeatAll -> queue.lastIndex
            else -> -1
        }
        val next2Idx = when {
            centerIndex + 2 < queue.size -> centerIndex + 2
            repeatAll && queue.size > 2 -> (centerIndex + 2) % queue.size
            else -> -1
        }
        val targets = listOf(nextIdx, prevIdx, next2Idx)
            .filter { it >= 0 && it != centerIndex }
            .distinct()
        if (targets.isEmpty()) return
        prefetchJob = scope.launch {
            // 缓存里已有的先挂进播放器队列（切歌后保持下一首已预加载）
            attachWindow(gen, centerIndex, nextIdx, prevIdx)
            var firstMiss = true
            for (idx in targets) {
                if (gen != generation || !isActive) return@launch
                val track = queue[idx]
                if (cachedUrl(track) == null) {
                    // 首个未命中多等一会，让当前曲封面/歌词先走
                    delay(if (firstMiss) 800 else 300)
                    firstMiss = false
                    if (gen != generation || !isActive) return@launch
                    try { resolveUrl(track) } catch (e: Exception) { /* 预解析失败静默，切歌时前台再试 */ }
                }
                if (gen != generation || !isActive) return@launch
                attachWindow(gen, centerIndex, nextIdx, prevIdx)
            }
        }
    }

    /**
     * 把已解析的上一首/下一首挂进 ExoPlayer 队列（滑动窗口 ±1），
     * 并修剪离当前太远的 item。只在无缝+自动连播开时挂队列；
     * 关时只缓存直链，手动切歌仍秒切，但不预加载、不自动连播，
     * 与设置语义一致。挂载失败（会话不允许等）静默降级为纯缓存。
     */
    private fun attachWindow(gen: Int, centerIndex: Int, nextIdx: Int, prevIdx: Int) {
        if (gen != generation) return
        val c = controller ?: return
        val center = queue.getOrNull(centerIndex) ?: return
        if (QueueMapping.indexForMediaId(
                queue, c.currentMediaItem?.mediaId ?: "") != centerIndex) return
        // 不挂下一首的情形（已挂的要摘掉，保证播完触发 STATE_ENDED
        // 由本层决策）：单曲循环/随机/播完当前停止；
        // 互斥优先级：淡入淡出开时无缝不生效；无缝/自动连播关时
        // 不预加载、不自动连播，与设置语义一致。
        val mode = _state.value.playMode
        if (mode == PlayMode.REPEAT_ONE || mode == PlayMode.SHUFFLE ||
            _state.value.sleepAfterCurrent ||
            !store.gapless || store.crossfadeEnabled || store.autoMixEnabled ||
            !store.autoplayNext
        ) {
            trimQueuedNext(c)
            return
        }
        try {
            // 已挂的下一首与当前模式应挂的不一致（模式切换/顺序队尾
            // 不绕回等）：先摘掉错的，再挂对的，避免自动播到错曲。
            val expectedNextId = if (nextIdx >= 0) {
                QueueMapping.mediaIdFor(nextIdx, queue[nextIdx])
            } else null
            while (c.mediaItemCount > c.currentMediaItemIndex + 1 &&
                c.getMediaItemAt(c.currentMediaItemIndex + 1).mediaId != expectedNextId
            ) {
                c.removeMediaItem(c.currentMediaItemIndex + 1)
            }
            // 修剪窗口外 item（当前前后各留 2 首）
            while (c.currentMediaItemIndex > 2) c.removeMediaItem(0)
            while (c.mediaItemCount - c.currentMediaItemIndex > 3) {
                c.removeMediaItem(c.mediaItemCount - 1)
            }
            val curIdx = c.currentMediaItemIndex
            if (nextIdx >= 0) {
                val next = queue[nextIdx]
                val url = cachedUrl(next)
                // 按 mediaId（含下标）判重：同 key 的另一份在窗口里
                // 不算这一份已挂，否则自动连播会跳过/串到那一份
                val alreadyQueued = (curIdx + 1 until c.mediaItemCount).any {
                    c.getMediaItemAt(it).mediaId ==
                        QueueMapping.mediaIdFor(nextIdx, next)
                }
                if (url != null && !alreadyQueued) {
                    c.addMediaItem(mediaItem(next, url, nextIdx))
                }
            }
            if (prevIdx >= 0) {
                val prev = queue[prevIdx]
                val url = cachedUrl(prev)
                val alreadyQueued = (0 until c.currentMediaItemIndex).any {
                    c.getMediaItemAt(it).mediaId ==
                        QueueMapping.mediaIdFor(prevIdx, prev)
                }
                if (url != null && !alreadyQueued) {
                    c.addMediaItem(0, mediaItem(prev, url, prevIdx))
                }
            }
        } catch (e: Exception) { /* 降级：直链缓存仍在，手动切歌走 playQueue 秒切 */ }
    }

    /**
     * 播完一首的决策（ExoPlayer 随机/循环恒关，全部在这里）：
     * 睡眠停止 > 单曲循环 > 自动连播开关 > 模式（随机/顺序/列表循环）。
     */
    private fun advanceAfterEnd() {
        val s = _state.value
        if (pendingKey != null || s.current == null) return
        // AutoMix 混音/交接中主播放器播完是预期内的，交接逻辑接管下一首
        if (autoMixPhase == AutoMixPhase.CROSSFADING ||
            autoMixPhase == AutoMixPhase.HANDOFF) return
        if (s.sleepAfterCurrent) {
            // 播完当前歌曲后停止：优先于单曲循环与自动连播
            _state.value = s.copy(
                isPlaying = false, loading = false, sleepAfterCurrent = false)
            fadeFactor = 1f; applyVolume()
            persistPosition(s.durationMs, force = true)
            schedulePrefetch(generation, s.currentIndex)
            return
        }
        if (s.playMode == PlayMode.REPEAT_ONE) {
            // 单曲真循环：seek 0 重播。不走 onTrackStarted，
            // 最近/统计不重复刷（lastRecordedKey 本就同曲去重）。
            val c = controller
            if (c != null && QueueMapping.indexForMediaId(
                    queue, c.currentMediaItem?.mediaId ?: "") == s.currentIndex) {
                c.seekTo(0); c.play()
                _state.value = s.copy(isPlaying = true, loading = false, positionMs = 0)
            } else if (queue.isNotEmpty() && s.currentIndex in queue.indices) {
                playQueue(queue, s.currentIndex, userInitiated = false)
            }
            return
        }
        if (!store.autoplayNext) {
            _state.value = s.copy(isPlaying = false, loading = false)
            persistPosition(s.positionMs, force = true)
            return
        }
        val next = when (s.playMode) {
            // 真随机：不等于当前曲；队列只有 1 首时重播当前
            PlayMode.SHUFFLE ->
                QueueMapping.shuffleNextIndex(queue.size, s.currentIndex)
            PlayMode.REPEAT_ALL -> when {
                s.currentIndex + 1 < queue.size -> s.currentIndex + 1
                queue.isNotEmpty() -> 0
                else -> -1
            }
            // 顺序：播完队尾停止（手动 next 队尾绕回保留，见 next()）
            PlayMode.SEQUENCE ->
                if (s.currentIndex + 1 < queue.size) s.currentIndex + 1 else -1
            PlayMode.REPEAT_ONE -> -1 // 上面已处理
        }
        if (next >= 0) playQueue(queue, next, userInitiated = false)
        else {
            _state.value = s.copy(isPlaying = false, loading = false)
            persistPosition(s.durationMs, force = true)
        }
    }

    fun togglePlay() {
        if (pendingKey != null) return // 切歌加载中，播放钮是转圈态
        val s = _state.value
        val c = controller
        // 上次解析失败/冷启动恢复暂停态时点播放 = 重新解析当前曲，
        // 而不是对空播放器 play()；恢复态 seek 回上次位置续播。
        if (c == null || s.error != null || c.currentMediaItem == null) {
            val cur = s.current
            if (cur != null && queue.isNotEmpty()) {
                val resumeMs = when {
                    pendingRestorePositionMs > 0 -> pendingRestorePositionMs
                    c?.currentMediaItem == null && s.positionMs > 0 -> s.positionMs
                    else -> 0L
                }
                pendingRestorePositionMs = -1L
                playQueue(
                    queue, s.currentIndex.coerceIn(0, queue.lastIndex),
                    userInitiated = false, startPositionMs = resumeMs,
                )
                return
            }
            if (c == null) return
        }
        if (c.playWhenReady) {
            cancelAutoMix() // 暂停即取消串烧预载/混音，恢复后重新武装
            c.pause()
            persistPosition(c.currentPosition.coerceAtLeast(0), force = true)
            // 暂停即取消淡出包络，恢复时音量正常
            if (fadeOutJob?.isActive == true) {
                fadeOutJob?.cancel(); fadeFactor = 1f; applyVolume()
            }
        } else c.play()
    }

    fun next() {
        if (queue.isEmpty()) return
        if (_state.value.sleepAfterCurrent) setSleepAfterCurrent(false)
        if (store.crossfadeEnabled && _state.value.isPlaying) pendingFadeIn = true
        val s = _state.value
        if (s.playMode == PlayMode.SHUFFLE) {
            // 真随机：不等于当前曲；只有 1 首时重播当前。
            // 随机下一首不可预加载，直接切（立即停声+画面同步，
            // 缓存可能命中）；离开的这首由 playQueue 压入历史栈。
            val idx = QueueMapping.shuffleNextIndex(queue.size, s.currentIndex)
            playQueue(queue, idx)
            return
        }
        val expected = if (s.currentIndex in queue.indices)
            (s.currentIndex + 1) % queue.size else 0
        val c = controller
        val nextItemId = if (c != null && c.currentMediaItemIndex + 1 < c.mediaItemCount)
            c.getMediaItemAt(c.currentMediaItemIndex + 1).mediaId else null
        if (c != null && pendingKey == null && c.hasNextMediaItem() &&
            nextItemId == QueueMapping.mediaIdFor(expected, queue[expected])
        ) {
            // 下一首已预加载进队列：画面先切、seek 即切声，同刻完成
            beginSwitch(queue[expected], expected)
            c.seekToNext()
            c.play()
        } else {
            playQueue(queue, expected)
        }
    }

    fun previous() {
        if (queue.isEmpty()) return
        val c = controller
        if (pendingKey == null && c != null && c.currentPosition > 3000) {
            cancelAutoMix()
            c.seekTo(0); return
        }
        if (_state.value.sleepAfterCurrent) setSleepAfterCurrent(false)
        if (store.crossfadeEnabled && _state.value.isPlaying) pendingFadeIn = true
        val s = _state.value
        if (s.playMode == PlayMode.SHUFFLE) {
            // 随机模式上一首 = 历史栈里上一首听过的；栈空则随机一首
            // （不等于当前），只有 1 首时重播当前。
            var target = -1
            while (shuffleHistory.isNotEmpty()) {
                val cand = shuffleHistory.removeLast()
                if (cand in queue.indices && cand != s.currentIndex) {
                    target = cand; break
                }
            }
            if (target < 0) {
                target = QueueMapping.shuffleNextIndex(queue.size, s.currentIndex)
            }
            suppressHistoryPush = true
            playQueue(queue, target)
            return
        }
        val expected = if (s.currentIndex in queue.indices)
            (s.currentIndex - 1 + queue.size) % queue.size else 0
        val prevItemId = if (c != null && c.currentMediaItemIndex > 0)
            c.getMediaItemAt(c.currentMediaItemIndex - 1).mediaId else null
        if (c != null && pendingKey == null && c.hasPreviousMediaItem() &&
            prevItemId == QueueMapping.mediaIdFor(expected, queue[expected])
        ) {
            beginSwitch(queue[expected], expected)
            c.seekToPrevious()
            c.play()
        } else {
            playQueue(queue, expected)
        }
    }

    fun seekTo(ms: Long) {
        if (pendingKey != null) return // 切换中不 seek 旧曲
        cancelAutoMix() // 位置跳变后串烧时机作废，ticker 会重新武装
        if (fadeOutJob?.isActive == true) {
            fadeOutJob?.cancel(); fadeFactor = 1f; applyVolume()
        }
        val c = controller
        if (c?.currentMediaItem != null) {
            c.seekTo(ms)
        } else {
            // 恢复暂停态（服务无 item）：先记位置，点播放重解析后 seek 到此
            val target = ms.coerceAtLeast(0)
            pendingRestorePositionMs = target
            _state.value = _state.value.copy(positionMs = target)
            persistPosition(target, force = true)
        }
    }

    fun playAt(index: Int) {
        if (index !in queue.indices) return
        if (store.crossfadeEnabled && _state.value.isPlaying) pendingFadeIn = true
        playQueue(queue, index)
    }

    /** 追加到队列末尾（AI 助手「加入队列」/AI DJ 续播用）：不打断当前播放，用户队列优先。 */
    fun enqueue(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val fresh = tracks.filter { t -> queue.none { it.key == t.key } }
        if (fresh.isEmpty()) return
        if (queue.isEmpty()) { playQueue(fresh, 0); return }
        queue = queue + fresh
        PlaybackService.queueSize = queue.size
        _state.value = _state.value.copy(queue = queue)
        persistQueue(_state.value.positionMs)
        schedulePrefetch(generation, _state.value.currentIndex)
    }

    fun pause() {
        if (_state.value.isPlaying) togglePlay()
    }

    /**
     * 依次切换播放模式：顺序 → 列表循环 → 单曲循环 → 随机 → 顺序。
     * 立即更新 state 并持久化，不依赖 controller 是否已连接
     * （旧版未连接时直接 return、点了没反应）。返回新模式供 UI toast。
     */
    fun cyclePlayMode(): PlayMode {
        val next = _state.value.playMode.next()
        setPlayMode(next)
        return next
    }

    fun setPlayMode(mode: PlayMode) {
        if (mode == _state.value.playMode) {
            store.playMode = mode.name
            return
        }
        cancelAutoMix() // 下一首的判定规则变了，已预载的串烧作废
        _state.value = _state.value.copy(playMode = mode)
        store.playMode = mode.name
        // ExoPlayer 侧恒关随机/循环，模式只在本层决策
        controller?.let { enforceExoModeOff(it) }
        // 立即修剪/重挂预加载窗口：切到单曲/随机摘掉已挂的下一首，
        // 切回顺序/列表循环按新规则重挂（队尾绕回与否随模式）。
        schedulePrefetch(generation, _state.value.currentIndex)
    }

    /** 兼容入口：随机开 = SHUFFLE，随机关 = 回到列表循环。 */
    fun toggleShuffle() {
        setPlayMode(
            if (_state.value.playMode == PlayMode.SHUFFLE) PlayMode.REPEAT_ALL
            else PlayMode.SHUFFLE
        )
    }

    /** 兼容入口：在顺序/列表循环/单曲循环间切换（随机时先回列表循环）。 */
    fun cycleRepeat() {
        setPlayMode(
            when (_state.value.playMode) {
                PlayMode.SEQUENCE -> PlayMode.REPEAT_ALL
                PlayMode.REPEAT_ALL -> PlayMode.REPEAT_ONE
                PlayMode.REPEAT_ONE -> PlayMode.SEQUENCE
                PlayMode.SHUFFLE -> PlayMode.REPEAT_ALL
            }
        )
    }

    /**
     * 停止播放并清空（迷你播放栏关闭钮调用）：
     * 停 ExoPlayer 并清其队列、state.current=null/queue 空、
     * 清持久化上次队列（下次冷启动不再恢复）、取消解析/预解析。
     * MediaSession 停止后系统回收媒体通知；小组件快照同步为空。
     * 播放模式设置保留。
     */
    fun stopAndClear() {
        stoppedAndCleared = true
        generation++ // 在飞的解析结果全部作废
        resolveJob?.cancel(); resolveJob = null
        prefetchJob?.cancel(); prefetchJob = null
        fadeOutJob?.cancel(); fadeInJob?.cancel()
        cancelAutoMix()
        pendingKey = null
        pendingFadeIn = false
        pendingRestorePositionMs = -1L
        retriedKey = null
        lastRecordedKey = null
        shuffleHistory.clear()
        suppressHistoryPush = false
        queue = emptyList()
        PlaybackService.queueSize = 0
        fadeFactor = 1f
        duckFactor = 1f // 串场压低兜底恢复，防停播后音量被压住
        _state.value = _state.value.copy(
            queue = emptyList(), currentIndex = -1, current = null,
            isPlaying = false, loading = false, error = null,
            positionMs = 0, durationMs = 0,
            lyrics = emptyList(), coverUrl = "", abA = -1, abB = -1,
            sleepAfterCurrent = false,
        )
        store.clearLastQueue()
        controller?.let { c ->
            try {
                c.stop()
                c.clearMediaItems()
            } catch (e: Exception) { /* 服务已停时忽略，状态已清 */ }
        }
        NowPlayingBridge.publish(context, _state.value)
    }

    /** A-B 循环：第一次记 A，第二次记 B，第三次取消。 */
    fun markAb() {
        val s = _state.value
        _state.value = when {
            s.abA < 0 -> s.copy(abA = s.positionMs, abB = -1)
            s.abB < 0 && s.positionMs > s.abA -> s.copy(abB = s.positionMs)
            else -> s.copy(abA = -1, abB = -1)
        }
    }

    fun setSpeed(speed: Float) {
        store.playbackSpeed = speed
        controller?.setPlaybackSpeed(speed)
        _state.value = _state.value.copy(speed = speed)
    }

    /** 音质切换：当前曲按新码率重解析并续播（停声+loading，位置保留）。 */
    fun setQuality(br: Int) {
        cancelAutoMix() // 直链码率变了，副播放器预载的旧直链作废
        store.qualityBr = br
        val s = _state.value
        val cur = s.current ?: return
        val pos = s.positionMs
        val gen = ++generation
        resolveJob?.cancel()
        prefetchJob?.cancel()
        pendingKey = QueueMapping.mediaIdFor(s.currentIndex, cur)
        controller?.pause()
        _state.value = s.copy(loading = true, error = null, isPlaying = false)
        resolveJob = scope.launch {
            val url = try { resolveUrl(cur) } catch (e: Exception) { null }
            val c = controller
            if (gen != generation) return@launch
            if (url != null && c != null) {
                startPlayback(c, cur, url, gen, pos)
            } else {
                pendingKey = null
                _state.value = _state.value.copy(
                    loading = false, error = "音质切换失败，点播放重试")
            }
        }
    }

    /**
     * 定时关闭「播完当前歌曲后停止」：武装时把播放器队列里已预加载的
     * 下一首摘掉（否则无缝自动过渡、等不到 STATE_ENDED），
     * 解除时重新预解析/挂载窗口。手动切歌自动解除（见 next/previous）。
     */
    fun setSleepAfterCurrent(on: Boolean) {
        if (on) cancelAutoMix()
        _state.value = _state.value.copy(sleepAfterCurrent = on)
        val c = controller ?: return
        if (on) {
            trimQueuedNext(c)
        } else {
            schedulePrefetch(generation, _state.value.currentIndex)
        }
    }

    fun setSleepTimer(minutes: Int) {
        store.sleepTimerMin = minutes
        sleepJob?.cancel()
        _state.value = _state.value.copy(sleepRemainMin = minutes)
        if (minutes <= 0) return
        sleepJob = scope.launch {
            var remain = minutes
            while (remain > 0) {
                delay(60_000); remain--
                _state.value = _state.value.copy(sleepRemainMin = remain)
            }
            controller?.pause()
            store.sleepTimerMin = 0
        }
    }

    // ---------- 淡入淡出 / 无缝互斥 / 耳机拔出 ----------
    /**
     * 无缝与淡入淡出互斥：无缝是原样无间隔衔接（现场专辑），
     * 淡入淡出是切歌音量包络过渡，两者不能同时生效。
     * 开一个自动关另一个；若从别的入口把两个都打开，
     * attachWindow 里以淡入淡出优先、无缝不挂队列。
     */
    fun setGapless(on: Boolean) {
        if (on && store.autoMixEnabled) {
            store.autoMixEnabled = false
            cancelAutoMix()
        }
        store.gapless = on
        if (on && store.crossfadeEnabled) {
            store.crossfadeEnabled = false
            fadeOutJob?.cancel(); fadeInJob?.cancel()
            pendingFadeIn = false; fadeFactor = 1f
        }
        applyVolume()
        schedulePrefetch(generation, _state.value.currentIndex)
    }

    fun setCrossfade(on: Boolean) {
        if (on && store.autoMixEnabled) {
            store.autoMixEnabled = false
            cancelAutoMix()
        }
        store.crossfadeEnabled = on
        if (on && store.gapless) store.gapless = false
        if (!on) {
            fadeOutJob?.cancel(); fadeInJob?.cancel()
            pendingFadeIn = false; fadeFactor = 1f; applyVolume()
        }
        schedulePrefetch(generation, _state.value.currentIndex)
    }

    fun setCrossfadeSec(sec: Int) { store.crossfadeSec = sec }

    fun setPauseOnNoisy(on: Boolean) {
        store.pauseOnNoisy = on
        PlaybackService.pauseOnNoisy = on
    }

    private fun applyVolume() {
        controller?.setVolume(
            (baseVolume * fadeFactor * duckFactor * trackVolumeFactor).coerceIn(0f, 1f),
        )
    }

    /**
     * 每首歌音量记忆（第三批 B 35）：factor<1 把这首歌压低到记忆
     * 音量，传 1f 恢复原始。只进音量包络相乘，不动系统媒体音量、
     * 不暂停、不动队列；下发方是 player/TrackVolume.kt 的引擎。
     */
    fun setTrackVolumeFactor(factor: Float) {
        trackVolumeFactor = factor.coerceIn(0.05f, 1f)
        applyVolume()
    }

    /**
     * AI 陪听串场 ducking：factor<1 压低音乐音量让 TTS 串场听得清，
     * 传 1f 恢复。只改音量包络，不暂停、不动队列；切歌/淡入淡出
     * 期间同样生效（applyVolume 三因子相乘）。调用方负责说完恢复，
     * 另有 stopAndClear 兜底清零（见下）。
     */
    fun setDuckFactor(factor: Float) {
        duckFactor = factor.coerceIn(0f, 1f)
        applyVolume()
    }

    /** 自动连播前淡出：剩余时长进入淡出窗时由 ticker 触发。 */
    private fun maybeStartFadeOut(c: MediaController, pos: Long) {
        if (!store.crossfadeEnabled || fadeOutJob?.isActive == true) return
        val s = _state.value
        if (!c.isPlaying || pendingKey != null || s.sleepAfterCurrent) return
        if (s.playMode == PlayMode.REPEAT_ONE || !store.autoplayNext) return
        val hasNext = s.playMode == PlayMode.SHUFFLE && queue.size > 1 ||
            s.currentIndex + 1 < queue.size ||
            s.playMode == PlayMode.REPEAT_ALL && queue.size > 1
        if (!hasNext) return
        val duration = c.duration
        if (duration <= 0) return
        val fadeMs = store.crossfadeSec * 1000L
        val remaining = duration - pos
        if (remaining <= 0 || remaining > fadeMs) return
        fadeOutJob = scope.launch {
            while (isActive) {
                val cc = controller ?: break
                if (!cc.playWhenReady) { // 用户暂停：取消包络恢复音量
                    fadeFactor = 1f; applyVolume(); break
                }
                val remain = cc.duration - cc.currentPosition
                fadeFactor = (remain.toFloat() / fadeMs).coerceIn(0f, 1f)
                applyVolume()
                if (remain <= 0) break
                delay(50)
            }
        }
    }

    /** 新曲淡入：包络从当前值爬升到 1，时长同淡出设置。 */
    private fun startFadeIn() {
        pendingFadeIn = false
        // AutoMix 交接中音量由交接逻辑手动爬升，不抢包络
        if (autoMixHandoff) return
        if (!store.crossfadeEnabled) { fadeFactor = 1f; applyVolume(); return }
        fadeInJob?.cancel()
        val fadeMs = store.crossfadeSec * 1000L
        fadeInJob = scope.launch {
            // 等真正出声再爬升（加载慢时包络不白走），最多等 4 秒
            var waited = 0L
            while (isActive && controller?.isPlaying != true && waited < 4000) {
                delay(50); waited += 50
            }
            val from = fadeFactor
            var elapsed = 0L
            while (isActive && elapsed < fadeMs) {
                delay(50); elapsed += 50
                val t = (elapsed.toFloat() / fadeMs).coerceIn(0f, 1f)
                // 等功率感知的平滑曲线，避免开头突兀
                fadeFactor = from + (1f - from) * (t * t * (3 - 2 * t))
                applyVolume()
            }
            fadeFactor = 1f; applyVolume()
        }
    }


    // ---------- AutoMix 无缝串烧 / 人声处理 / 环境音效 ----------
    /**
     * AutoMix 与无缝、淡入淡出三者互斥：无缝是原样衔接、淡入淡出是
     * 先后包络、AutoMix 是副播放器预载后两首重叠交叉混音，
     * 同时开会互相抢下一首的接管权。开 AutoMix 自动关另两个。
     */
    fun setAutoMix(on: Boolean) {
        store.autoMixEnabled = on
        if (on) {
            if (store.gapless) store.gapless = false
            if (store.crossfadeEnabled) {
                store.crossfadeEnabled = false
                fadeOutJob?.cancel(); fadeInJob?.cancel()
                pendingFadeIn = false; fadeFactor = 1f; applyVolume()
            }
        } else {
            cancelAutoMix()
        }
        schedulePrefetch(generation, _state.value.currentIndex)
    }

    fun setAutoMixSec(sec: Int) { store.autoMixSec = sec }

    /** 人声增强/伴奏削弱（声道差分，原理与限制见 ExperienceAudio.kt）。 */
    fun setVocalMode(mode: VocalMode) {
        store.vocalMode = mode.id
        ExperienceAudioState.vocalMode = mode
    }

    fun setVocalStrength(strength: Float) {
        store.vocalStrength = strength
        ExperienceAudioState.vocalStrength = store.vocalStrength
    }

    /** 环境音效（本地合成噪声整形，见 AmbientMixer.kt）。 */
    fun setAmbientMode(mode: AmbientMode) {
        store.ambientMode = mode.id
        AmbientMixer.setMode(mode, store.ambientVolume)
    }

    fun setAmbientVolume(volume: Float, persist: Boolean = true) {
        if (persist) store.ambientVolume = volume
        AmbientMixer.setVolume(volume)
    }

    /**
     * 取消 AutoMix 预载/混音：停副播放器、恢复主音量。
     * 手动切歌/暂停/seek/换模式/停止时调用；交接本身不走这里
     * （beginSwitch 按目标曲判定放行）。
     */
    private fun cancelAutoMix() {
        if (autoMixPhase == AutoMixPhase.IDLE && autoMixJob?.isActive != true) return
        autoMixJob?.cancel()
        autoMixJob = null
        autoMix.stop()
        autoMixHandoff = false
        autoMixPhase = AutoMixPhase.IDLE
        autoMixTargetKey = null
        autoMixTargetIndex = -1
        if (fadeFactor < 0.99f && !store.crossfadeEnabled) {
            fadeFactor = 1f
            applyVolume()
        }
    }

    /** AutoMix 的下一首下标（与 advanceAfterEnd 同规则；单曲循环不串烧）。 */
    private fun autoMixNextIndex(): Int {
        val s = _state.value
        return when (s.playMode) {
            PlayMode.REPEAT_ONE -> -1
            PlayMode.SHUFFLE -> QueueMapping.shuffleNextIndex(queue.size, s.currentIndex)
            PlayMode.REPEAT_ALL -> when {
                s.currentIndex + 1 < queue.size -> s.currentIndex + 1
                queue.isNotEmpty() -> 0
                else -> -1
            }
            PlayMode.SEQUENCE ->
                if (s.currentIndex + 1 < queue.size) s.currentIndex + 1 else -1
        }
    }

    /**
     * ticker 武装 AutoMix：剩余时长进入「混音时长 + 25 秒预载窗」
     * 时启动编排（解析直链 + 副播放器预载 + 等时机交叉混音）。
     * 随机模式在此刻就定下下一首（预载对象即交接对象，不会串歌）。
     */
    private fun maybeAutoMix(c: MediaController, pos: Long) {
        if (!store.autoMixEnabled || autoMixJob?.isActive == true) return
        val s = _state.value
        if (!c.isPlaying || pendingKey != null || s.sleepAfterCurrent ||
            !store.autoplayNext || s.playMode == PlayMode.REPEAT_ONE ||
            queue.size <= 1
        ) return
        val duration = c.duration
        if (duration <= 0) return
        val remaining = duration - pos
        val armWindowMs = store.autoMixSec * 1000L + 25_000L
        if (remaining > armWindowMs || remaining < 2500) return
        val cur = s.current ?: return
        autoMixJob = scope.launch { runAutoMix(cur.key) }
    }

    private fun autoMixStillValid(fromKey: String): Boolean {
        val s = _state.value
        return store.autoMixEnabled &&
            s.current?.key == fromKey &&
            pendingKey == null &&
            !s.sleepAfterCurrent &&
            store.autoplayNext &&
            controller?.playWhenReady == true
    }

    /**
     * AutoMix 编排：预载下一首 → 等剩余时长进入混音窗（节拍对齐
     * 时等到下一估算节拍）→ 等功率交叉淡化（主降副升）→ 交接：
     * 主播放器在副播放器当前的位置接管同一首，副播放器淡出停掉。
     * 任一步失败/被取消都退化为普通切歌（advanceAfterEnd 兜底），
     * finally 统一停副播放器、恢复音量，绝不留双声或静音。
     */
    private suspend fun runAutoMix(fromKey: String) {
        autoMixPhase = AutoMixPhase.PRELOADING
        try {
            val nextIdx = autoMixNextIndex()
            if (nextIdx < 0 || nextIdx !in queue.indices) return
            val next = queue[nextIdx]
            autoMixTargetKey = next.key
            autoMixTargetIndex = nextIdx
            val url = try {
                resolveUrl(next)
            } catch (e: Exception) {
                return // 直链拿不到：退化普通切歌，届时前台再解析
            }
            if (!autoMixStillValid(fromKey)) return
            autoMix.preload(next.key, nextIdx, url, store.eqEnabled, store.eqBands)

            val fadeMs = store.autoMixSec * 1000L
            // 等预载就绪且剩余时长进入混音窗
            while (true) {
                if (!autoMixStillValid(fromKey) || autoMix.failed) return
                val c = controller ?: return
                val remaining = c.duration - c.currentPosition
                if (remaining <= 300) return // 太晚了，普通切歌兜底
                if (autoMix.isReady() && remaining <= fadeMs + 900) {
                    // 节拍对齐：等到下一估算节拍再起混音（测不出则不等）
                    val beatWait = if (store.autoMixBeatAlign) {
                        ExperienceAudioState.beat.msUntilNextBeat() ?: 0L
                    } else 0L
                    if (beatWait in 120..900 && remaining > fadeMs + beatWait - 100) {
                        delay(beatWait)
                        if (!autoMixStillValid(fromKey)) return
                    }
                    break
                }
                delay(100)
            }

            // 交叉混音：上一首等功率淡出、下一首淡入，两首同时出声
            autoMixPhase = AutoMixPhase.CROSSFADING
            val c0 = controller ?: return
            val remainingAtStart = (c0.duration - c0.currentPosition).coerceAtLeast(0)
            val actualFadeMs = minOf(fadeMs, (remainingAtStart - 200).coerceAtLeast(1200))
            autoMix.setVolume(0f)
            autoMix.play()
            val startAt = System.currentTimeMillis()
            while (true) {
                if (!autoMixStillValid(fromKey)) return
                val cc = controller ?: return
                val elapsed = System.currentTimeMillis() - startAt
                val remaining = cc.duration - cc.currentPosition
                val t = (elapsed.toFloat() / actualFadeMs).coerceIn(0f, 1f)
                val (gainOut, gainIn) = AutoMixEngine.equalPowerGains(t)
                fadeFactor = gainOut
                applyVolume()
                autoMix.setVolume(gainIn)
                if (t >= 1f || remaining <= 200) break
                delay(50)
            }

            // 交接：画面切到下一首，主播放器在副播放器位置接管
            autoMixPhase = AutoMixPhase.HANDOFF
            autoMixHandoff = true
            val secPos = autoMix.positionMs()
            val gen = beginSwitch(next, nextIdx, secPos)
            val cc = controller ?: return
            startPlayback(cc, next, url, gen, secPos)
            // 等主播放器真正出声（副播放器继续顶着，不留静音）
            var waited = 0L
            while (waited < 6000) {
                if (gen != generation) return // 用户已切走，finally 收尾
                if (cc.playbackState == Player.STATE_READY && cc.isPlaying) break
                delay(50)
                waited += 50
            }
            if (gen != generation) return
            // 位置对齐后 250ms 换手淡化，防双声回声
            val secPos2 = autoMix.positionMs()
            if (kotlin.math.abs(cc.currentPosition - secPos2) > 150) {
                try { cc.seekTo(secPos2) } catch (e: Exception) { /* 忽略 */ }
            }
            var swapElapsed = 0L
            while (swapElapsed < 250) {
                delay(50)
                swapElapsed += 50
                val t = (swapElapsed / 250f).coerceIn(0f, 1f)
                fadeFactor = t
                applyVolume()
                autoMix.setVolume(1f - t)
            }
            fadeFactor = 1f
            applyVolume()
        } finally {
            autoMix.stop()
            autoMixHandoff = false
            autoMixPhase = AutoMixPhase.IDLE
            autoMixTargetKey = null
            autoMixTargetIndex = -1
            if (fadeFactor < 0.99f && !store.crossfadeEnabled) {
                fadeFactor = 1f
                applyVolume()
            }
        }
    }

    /**
     * 锁屏/通知大封面：MediaMetadata.artworkUri 是系统媒体通知与
     * 锁屏取图的正规通道，DefaultMediaNotificationProvider 会
     * 异步加载它作大图。列表用的 300~500px 封面在锁屏会糊，
     * 这里只为 artworkUri 换大尺寸变体（网易 param、QQ T002 尺寸段），
     * UI 封面仍用原图不浪费流量；认不出的 URL 原样返回。
     */
    private fun largeArtworkUrl(url: String): String = when {
        url.contains("param=") ->
            url.replace(Regex("param=\\d+y\\d+"), "param=1000y1000")
        url.contains("T002R300x300") -> url.replace("T002R300x300", "T002R800x800")
        url.contains("T002R500x500") -> url.replace("T002R500x500", "T002R800x800")
        else -> url
    }

    // ---------- 响度均衡（实测 RMS 增益，ReplayGain 思路） ----------
    /**
     * 算法：流媒体没有 ReplayGain 标签，只能实测。服务层处理器统计
     * 当前曲有效样本（>-50dBFS 门限）的 RMS 与峰值；测满约 6 秒后
     * 增益 = 目标 RMS(-14dBFS) − 实测 RMS，钳制 [-12, +8]dB，
     * 且增益后峰值不超过 -1dBFS 防削波。增益按曲存档，
     * 下次播同一首开播即应用；负增益走播放器音量衰减，
     * 正增益走系统 LoudnessEnhancer。测量在下一首起生效
     * （处理器随音频链配置激活），存档增益立即生效。
     */
    fun setLoudnessNorm(on: Boolean) {
        store.loudnessNorm = on
        PlaybackService.loudnessMeasureEnabled = on
        if (!on) {
            gainJob?.cancel()
            baseVolume = 1f; applyVolume()
            try { loudnessEnhancer?.enabled = false } catch (e: Exception) { }
            gainAppliedKey = null
        } else {
            _state.value.current?.let { applyLoudnessForTrack(it, smoothMs = 600) }
        }
    }

    private fun loudnessGains(): MutableMap<String, Double> =
        store.loudnessGains.split(";").mapNotNull { entry ->
            val i = entry.lastIndexOf('=')
            if (i <= 0) null
            else entry.substring(0, i) to (entry.substring(i + 1).toDoubleOrNull() ?: return@mapNotNull null)
        }.toMap().toMutableMap()

    private fun saveLoudnessGain(key: String, gainDb: Double) {
        val map = loudnessGains()
        map[key] = gainDb
        // 只留最近 500 首，防存档无限膨胀
        val trimmed = map.entries.toList().takeLast(500)
        store.loudnessGains = trimmed.joinToString(";") { "${it.key}=${"%.2f".format(it.value)}" }
    }

    private fun enhancer(): LoudnessEnhancer? {
        val sid = PlaybackService.audioSessionId
        if (sid == 0) return null
        if (loudnessEnhancer == null || enhancerSessionId != sid) {
            try { loudnessEnhancer?.release() } catch (e: Exception) { }
            loudnessEnhancer = try {
                LoudnessEnhancer(sid).apply { enabled = false }
            } catch (e: Exception) { null }
            enhancerSessionId = sid
        }
        return loudnessEnhancer
    }

    /** 把增益 dB 平滑应用：负增益衰减音量，正增益走 LoudnessEnhancer。 */
    private fun applyGainDb(gainDb: Double, smoothMs: Long) {
        gainJob?.cancel()
        val targetBase = if (gainDb < 0) 10.0.pow(gainDb / 20).toFloat() else 1f
        val targetBoostMb = if (gainDb > 0) (gainDb * 100).toInt().coerceAtMost(800) else 0
        val fromBase = baseVolume
        val enh = enhancer()
        val fromBoost = try { enh?.targetGain?.toInt() ?: 0 } catch (e: Exception) { 0 }
        if (smoothMs <= 0) {
            baseVolume = targetBase; applyVolume()
            try {
                enh?.setTargetGain(targetBoostMb)
                enh?.enabled = targetBoostMb > 0
            } catch (e: Exception) { }
            return
        }
        gainJob = scope.launch {
            var elapsed = 0L
            while (isActive && elapsed < smoothMs) {
                delay(50); elapsed += 50
                val t = (elapsed.toFloat() / smoothMs).coerceIn(0f, 1f)
                baseVolume = fromBase + (targetBase - fromBase) * t
                applyVolume()
                try {
                    val boost = (fromBoost + (targetBoostMb - fromBoost) * t).toInt()
                    enh?.setTargetGain(boost)
                    enh?.enabled = boost > 0
                } catch (e: Exception) { }
            }
            baseVolume = targetBase; applyVolume()
        }
    }

    private fun applyLoudnessForTrack(track: Track, smoothMs: Long) {
        if (!store.loudnessNorm) return
        val gain = loudnessGains()[track.key]
        if (gain != null) {
            gainAppliedKey = track.key
            applyGainDb(gain, smoothMs)
        } else if (gainAppliedKey != track.key) {
            // 未测过的歌先回到单位增益，等实测满 6 秒再拉平
            gainAppliedKey = null
            applyGainDb(0.0, smoothMs)
        }
    }

    /** ticker 检查：当前曲实测数据够了就算增益、存档、平滑应用。 */
    private fun maybeApplyMeasuredGain() {
        if (!store.loudnessNorm) return
        val cur = _state.value.current ?: return
        if (gainAppliedKey == cur.key) return
        if (QueueMapping.trackKeyOfMediaId(
                PlaybackService.measuredForMediaId) != cur.key) return
        val rate = PlaybackService.measuredSampleRate
        val channels = PlaybackService.measuredChannels
        if (rate <= 0) return
        // 有效样本约满 6 秒才算（排除前奏静音，门限已在测量端做）
        if (PlaybackService.measuredActiveSamples < rate.toLong() * channels * 6) return
        val rmsDb = PlaybackService.measuredRmsDb
        if (rmsDb.isNaN()) return
        val peakDb = PlaybackService.measuredPeakDb
        var gain = (-14.0 - rmsDb).coerceIn(-12.0, 8.0)
        if (!peakDb.isNaN()) gain = minOf(gain, -1.0 - peakDb).coerceAtLeast(-12.0)
        saveLoudnessGain(cur.key, gain)
        gainAppliedKey = cur.key
        applyGainDb(gain, smoothMs = 1500)
    }

    // ---------- 均衡器（系统 Equalizer 真实五段 + 预设） ----------
    fun equalizer(): Equalizer? {
        val sid = PlaybackService.audioSessionId
        if (sid == 0) return null
        if (equalizer == null || eqSessionId != sid) {
            try { equalizer?.release() } catch (e: Exception) { }
            equalizer = try {
                Equalizer(0, sid).apply {
                    enabled = store.eqEnabled
                    val saved = store.eqBands
                    for (i in 0 until minOf(numberOfBands.toInt(), saved.size)) {
                        setBandLevel(i.toShort(), saved[i].toShort())
                    }
                }
            } catch (e: Exception) { null }
            eqSessionId = sid
        }
        return equalizer
    }
    fun setEqEnabled(on: Boolean) {
        store.eqEnabled = on
        equalizer()?.enabled = on
    }
    fun setEqBand(band: Int, levelMb: Int) {
        val eq = equalizer() ?: return
        eq.setBandLevel(band.toShort(), levelMb.toShort())
        store.eqBands = (0 until eq.numberOfBands).map { eq.getBandLevel(it.toShort()).toInt() }
        if (store.eqPreset != "custom") store.eqPreset = "custom"
    }

    /** 应用预设：真实频段值（dB，见 EQ_PRESETS），自动开启均衡器。 */
    fun applyEqPreset(preset: EqPreset) {
        val eq = equalizer()
        store.eqPreset = preset.id
        store.eqEnabled = true
        if (eq == null) {
            // 服务未启动时先存档，均衡器创建时按 eqBands 恢复
            store.eqBands = preset.bandsDb.map { (it * 100).toInt() }
            return
        }
        eq.enabled = true
        val range = eq.bandLevelRange
        val bands = eq.numberOfBands.toInt()
        for (i in 0 until bands) {
            // 设备频段数不是 5 时按位置比例映射到预设曲线
            val src = if (bands == 1) 0
                else (i.toFloat() / (bands - 1) * (preset.bandsDb.size - 1)).toInt()
                    .coerceIn(0, preset.bandsDb.size - 1)
            val mb = (preset.bandsDb[src] * 100).toInt()
                .coerceIn(range[0].toInt(), range[1].toInt())
            eq.setBandLevel(i.toShort(), mb.toShort())
        }
        store.eqBands = (0 until bands).map { eq.getBandLevel(it.toShort()).toInt() }
    }

    private companion object {
        /** 直链缓存有效期：GD 直链只短缓存 3 分钟，取 150 秒留余量。 */
        const val URL_CACHE_TTL_MS = 150_000L

        /** 播放位置落盘节流间隔（暂停/切歌时强制落盘，不受此限）。 */
        const val POSITION_SAVE_INTERVAL_MS = 5_000L
    }
}
