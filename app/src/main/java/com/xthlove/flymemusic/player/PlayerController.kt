package com.xthlove.flymemusic.player

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Immutable
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.xthlove.flymemusic.data.DownloadManager
import com.xthlove.flymemusic.data.LocalPlayback
import com.xthlove.flymemusic.data.GdApi
import com.xthlove.flymemusic.data.NeteaseApi
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.TrackIdentity
import com.xthlove.flymemusic.data.ambientMode
import com.xthlove.flymemusic.data.dataSaver
import com.xthlove.flymemusic.data.trafficMonthBytes
import com.xthlove.flymemusic.data.trafficMonthKey
import com.xthlove.flymemusic.data.ambientVolume
import com.xthlove.flymemusic.data.autoMixBeatAlign
import com.xthlove.flymemusic.data.autoMixEnabled
import com.xthlove.flymemusic.data.autoMixSec
import com.xthlove.flymemusic.data.EQ_PROFILE_DEFAULT_KEY
import com.xthlove.flymemusic.data.EqDeviceProfile
import com.xthlove.flymemusic.data.deviceEqMemoryEnabled
import com.xthlove.flymemusic.data.deviceEqProfiles
import com.xthlove.flymemusic.data.floatOutputEnabled
import com.xthlove.flymemusic.data.putDeviceEqProfile
import com.xthlove.flymemusic.data.saveDeviceEqProfiles
import com.xthlove.flymemusic.data.stereoWidth
import com.xthlove.flymemusic.data.vocalMode
import com.xthlove.flymemusic.data.vocalStrength
import com.xthlove.flymemusic.widget.OverlayWindows
import com.xthlove.flymemusic.widget.NowPlayingBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
     * 也能分清是哪一份），再认提示下标处的同一首（列表已刷新成新
     * 实例但顺序未变时保住位置），最后首个同一首。判定一律走
     * [TrackIdentity.sameSong] 而非裸 key：id="0" 多首共用 key 时，
     * 裸 key 会把点中的歌认成共用 key 的另一首（真机仍点上播下
     * 的剩余根因之一）。找不到返回 -1，调用方应单播被点曲目，
     * 绝不拿下标/key 硬凑另一首。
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
        if (hintIndex in tracks.indices &&
            TrackIdentity.sameSong(tracks[hintIndex], clicked)
        ) {
            return hintIndex
        }
        return tracks.indexOfFirst { TrackIdentity.sameSong(it, clicked) }
    }

    /**
     * 下发 ExoPlayer 的 mediaId："source:id#下标@身份指纹"。
     * 下标区分重复收录的每一份；指纹（歌名+歌手+urlId）验明正身：
     * 队列增删/重排后旧 item 的下标过期、且新下标处恰好是共用
     * key 的另一首时，只认下标+key 会把当前曲认错位，指纹对不上
     * 就改按指纹在队列里找真身。旧格式（无 @指纹/无 #下标）仍兼容。
     */
    fun mediaIdFor(queueIndex: Int, track: Track): String =
        "${track.key}#$queueIndex@${TrackIdentity.fingerprint(track)}"

    /** mediaId 里的曲目 key（剥掉 #下标@指纹；旧格式原样返回）。 */
    fun trackKeyOfMediaId(mediaId: String): String {
        val sep = mediaId.lastIndexOf('#')
        if (sep <= 0) return mediaId
        val suffix = mediaId.substring(sep + 1)
        val indexPart = suffix.substringBefore('@')
        return if (indexPart.isNotEmpty() && indexPart.all { it.isDigit() }) {
            mediaId.substring(0, sep)
        } else {
            mediaId
        }
    }

    /** mediaId 尾部的身份指纹（无指纹的旧格式返回空串）。 */
    private fun fingerprintOfMediaId(mediaId: String): String {
        val sep = mediaId.lastIndexOf('#')
        if (sep <= 0) return ""
        val suffix = mediaId.substring(sep + 1)
        val at = suffix.indexOf('@')
        if (at <= 0) return ""
        val fingerprint = suffix.substring(at + 1)
        return if (fingerprint.isNotEmpty() &&
            fingerprint.all { it in '0'..'9' || it in 'a'..'f' }
        ) fingerprint else ""
    }

    /** mediaId 是否就是队列里这首歌下发的那一份（key+指纹都对上）。 */
    fun mediaIdMatches(track: Track, mediaId: String): Boolean {
        if (trackKeyOfMediaId(mediaId) != track.key) return false
        val fingerprint = fingerprintOfMediaId(mediaId)
        return fingerprint.isEmpty() ||
            fingerprint == TrackIdentity.fingerprint(track)
    }

    /**
     * ExoPlayer 窗口子集的当前 item 对回完整队列下标：先按 mediaId
     * 里的下标精确对（且该处须 key+指纹一致，防队列已换/下标过期
     * 后落在共用 key 的另一首上），对不上再按 key+指纹找真身，
     * 旧格式（无指纹）按 key 首个匹配兜底。找不到返回 -1。
     */
    fun indexForMediaId(queue: List<Track>, mediaId: String): Int {
        val sep = mediaId.lastIndexOf('#')
        if (sep > 0) {
            val idx = mediaId.substring(sep + 1)
                .substringBefore('@').toIntOrNull()
            if (idx != null && idx in queue.indices &&
                mediaIdMatches(queue[idx], mediaId)
            ) {
                return idx
            }
        }
        val fingerprint = fingerprintOfMediaId(mediaId)
        if (fingerprint.isNotEmpty()) {
            val byFingerprint = queue.indexOfFirst {
                mediaIdMatches(it, mediaId)
            }
            if (byFingerprint >= 0) return byFingerprint
            // 指纹在队列里找不到 = 这首已不在队列，绝不退回裸 key
            // 认共用 key 的另一首（调用方走占位曲/单播兜底）
            return -1
        }
        val key = trackKeyOfMediaId(mediaId)
        return queue.indexOfFirst { it.key == key }
    }

    /**
     * 两份列表是否为同一队列内容：同序、每首同一首歌（sameSong，
     * 不是裸 key——两份不同的 QQ 结果全是 qq:0 时裸 key 会误判
     * 同队列，playQueue 复用旧队列对象，点新列表第 N 首播的却是
     * 旧列表第 N 首，正是「点上面播下面」），且本地路径/urlId
     * 一致（复用旧队列不丢本地文件身份）。同队列切歌保留随机历史。
     */
    fun isSameQueue(a: List<Track>, b: List<Track>): Boolean =
        a.size == b.size && a.indices.all {
            TrackIdentity.sameSong(a[it], b[it]) &&
                a[it].localUri == b[it].localUri &&
                a[it].urlId == b[it].urlId
        }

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

@Immutable
data class PlayerUiState(
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val current: Track? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val playMode: PlayMode = PlayMode.REPEAT_ALL,
    val loading: Boolean = false,
    /** 解析阶段人话（自定义音源/内置/跨源/校验完整版…），loading 时展示。 */
    val resolveStage: String = "",
    val error: String? = null,
    /**
     * 一次性提示（自动跳过坏歌等）：AppRoot 观察到后 toast 并调
     * clearNotice 清除。与 error 不同，不代表当前曲不可播，
     * 不影响 togglePlay 的重解析判定。
     */
    val notice: String? = null,
    val lyrics: List<LyricLine> = emptyList(),
    val coverUrl: String = "",
    val abA: Long = -1,
    val abB: Long = -1,
    val speed: Float = 1f,
    val sleepRemainMin: Int = 0,
    /** 定时关闭「播完当前歌曲后停止」已武装。 */
    val sleepAfterCurrent: Boolean = false,
    /**
     * 实际解码格式标签（ExoPlayer Tracks 实测：codec/码率/采样率），
     * 如「FLAC · 882kbps」「MP3 · 320kbps」。未就绪为空——UI 只能
     * 显示「请求档」口径，不许拿请求/缓存档冒充实际音质（旧版
     * 请求 999 就显示 SQ 无损，实际可能回落 320k 还标 SQ）。
     */
    val actualQualityLabel: String = "",
    /** 实际码率 kbps（解码器 Format 实测，未知为 0，不猜）。 */
    val actualBitrateKbps: Int = 0,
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

    // ---- 状态切片（高频 position 更新不拖整页重组） ----
    // state 每 500ms 位置节拍发新对象；只关心曲目/播放态/模式的
    // 订阅方用下面切片，distinctUntilChanged 后位置变化不触发。
    // WhileSubscribed：没人订阅时不常驻收集。
    val currentTrackFlow: StateFlow<Track?> = _state
        .map { it.current }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), restoredTrack)
    val isPlayingFlow: StateFlow<Boolean> = _state
        .map { it.isPlaying }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), false)
    val playModeFlow: StateFlow<PlayMode> = _state
        .map { it.playMode }.distinctUntilChanged()
        .stateIn(
            scope, SharingStarted.WhileSubscribed(5_000),
            PlayMode.fromName(store.playMode),
        )
    val queueFlow: StateFlow<List<Track>> = _state
        .map { it.queue }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), restoredQueue)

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
    private var retriedKey: String? = null

    /** 已因「实际时长远小于歌曲时长」重解析过的曲目（试听防线，每首只救一次防循环）。 */
    private val previewRetriedKeys = mutableSetOf<String>()

    // ---- 真实聆听记账（0.3.0）----
    /**
     * 当前聆听会话：onTrackStarted 开账（事件先落 0ms），ticker 在
     * 真正出声时按墙钟累加，周期性/切歌/暂停时回写事件 durationMs。
     * 3 秒切歌只记约 3 秒；暂停、缓冲、加载都不计。会话在 beginSwitch
     * （手动/自动切歌）定稿关闭，音质切换/直链重试不关账续记同一条。
     */
    private var listenTrack: Track? = null
    private var listenIndex: Int = -1
    private var listenEventAt: Long = 0L
    private var listenAccumulatedMs: Long = 0L
    private var listenTrafficAccountedMs: Long = 0L
    private var listenLastTickAt: Long = 0L
    private var listenLastFlushAt: Long = 0L

    // ---- 播放失败自动跳过守卫 ----
    /** 连续失败次数：真正出声（isPlaying）后清零，防坏歌死循环连跳。 */
    private var consecutiveFailures = 0
    /** 本轮连跳已失败的曲目 key：跳过目标不再选它们（含同 key 副本）。 */
    private val failedKeysThisStreak = mutableSetOf<String>()
    private var equalizer: Equalizer? = null
    private var eqSessionId = 0

    // ---- 耳机分设备 EQ 记忆（方案 E，见 AudioEngine.kt）----
    /** 当前识别到的耳机（null = 扬声器/无标识，用默认档案）。 */
    private var currentEqDevice: EqDeviceIdentity? = null

    /** 是否已做过首次设备评估（首次只加载档案、不保存旧 EQ）。 */
    private var eqDeviceEvaluated = false
    private var eqDeviceCallbackRegistered = false
    private var eqDeviceEvalJob: Job? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var enhancerSessionId = 0
    private var connectJob: Job? = null
    /** 单飞连接任务：connect()/点播并发等连接时共享同一次 buildAsync。 */
    private var connectDeferred: Deferred<MediaController?>? = null
    private var tickerJob: Job? = null
    /** 已确认播坏的本地文件（key）：后续解析直接绕开本地回落在线源。 */
    private val badLocalKeys = mutableSetOf<String>()
    /** 最近一次真正下发播放的 url（判本地坏文件回落用）。 */
    private var lastPlayedKey: String? = null
    private var lastPlayedUrl: String? = null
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
    /**
     * EQ 防破音预衰减因子（preamp）：EQ 正增益频段会把已满幅的
     * 信号顶过 0dBFS 削波，标准做法是整体先衰减最大正增益量。
     * eqEnabled 时按存档频段最大正值算（频段封顶 ±6dB、preamp
     * 全额补偿最大正增益），关 EQ 为 1。
     * 与响度/淡入淡出/duck/每曲音量相乘（见 applyVolume）。
     */
    private var eqPreampFactor = 1f
    private var eqMaxBoostDb = 0.0
    private var trackVolumeFactor = 1f
    private var fadeOutJob: Job? = null
    private var fadeInJob: Job? = null
    private var gainJob: Job? = null
    /** 手动切歌时置位：新曲从静音淡入（旧曲立即停声保画面/声音同步）。 */
    private var pendingFadeIn = false
    /** 已为哪首歌应用过响度增益（存档或实测），避免重复平滑。 */
    private var gainAppliedKey: String? = null
    /**
     * 实测增益精修阶段（0 未测 / 1 临时 / 2 精修 / 3 定稿）：
     * 旧版测满前 6 秒就锁定存档，前奏安静的歌增益算过头。
     * 现 6s 临时（限幅）、20s 精修、45s 定稿存档。
     */
    private var gainStage = 0
    private var gainStageKey: String? = null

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

    /** 在飞歌词任务：切歌立即取消，旧歌词不占 GD 闸门/配额。 */
    private var lyricJob: kotlinx.coroutines.Job? = null

    /**
     * 手动点播目标的代次（-1 = 当前曲不是手动目标）：用户点哪首/
     * 按下一首/队列点选的那首解析或播放失败时，绝不自动跳到下一首
     * （旧版失败即 skipFailedTrack 播下面一首，用户要点好几次才
     * 播到点中的那首）；同歌换源兜底（GdApi 全通道+跨源）+同歌
     * 重试一次后仍失败就停在这首报错，点播放可重试。只有自动
     * 连播（播完接下一首/坏歌连跳链/AutoMix/无缝自动过渡）才
     * 允许失败自动跳过（限 5 首，见 skipFailedTrack）。
     */
    private var manualTargetGen = -1

    /**
     * 正在切换到的目标 mediaId（key#队列下标，解析中或 seek 过渡中）。
     * 非空且播放器当前 item 还不是它时，ticker/listener 不许把旧曲的
     * 进度/歌名写回状态——画面已切到新曲，声音已停，只等新曲就绪。
     */
    private var pendingKey: String? = null

    /**
     * 音质切换进行中的续播意图（切换前真实 playWhenReady）：
     * 切换中再切一次音质时沿用它，不因程序化 pause 误判为
     * 用户暂停（或反之把暂停误判为要播）。切歌/切换完成清掉。
     */
    private var pendingQualityAutoPlay: Boolean? = null

    // 直链缓存：key = track.key|码率，150 秒有效（签名直链过期快）。
    private data class CachedUrl(val url: String, val expiresAt: Long)
    private val urlCache = LinkedHashMap<String, CachedUrl>()
    // 进行中的解析请求（前台与预解析共享，避免同首重复请求占 GD 闸门）。
    private val inFlight = HashMap<String, Deferred<String>>()
    /** inFlight 每键的等待者数（前台+预解析共享时，最后一个离开才真取消）。 */
    private val inFlightWaiters = HashMap<String, Int>()

    /** 省流模式下播放音质压到 128k（不改用户存的默认音质，关掉即恢复）。 */
    private fun effectiveQuality(): Int =
        if (store.dataSaver) minOf(store.qualityBr, 128) else store.qualityBr

    /**
     * 曲目身份键（直链缓存/in-flight/坏本地/失败记录共用）：正常
     * 曲目就是 track.key；id 缺失或为 "0" 的曲目（QQ 接口偶发
     * 无 songid，多首共用 qq:0）再拼 urlId+歌名+歌手区分，否则
     * 点第二首会命中第一首的缓存直链、播的不是点的那首。
     */
    private fun identityKey(track: Track): String =
        TrackIdentity.identityKey(track)

    private fun cacheKey(track: Track) =
        "${identityKey(track)}|${effectiveQuality()}"

    private fun cachedUrl(track: Track): String? = synchronized(urlCache) {
        val hit = urlCache[cacheKey(track)]
        if (hit != null && hit.expiresAt > System.currentTimeMillis()) hit.url else null
    }

    private fun putCache(track: Track, url: String) {
        synchronized(urlCache) {
            // 先删后插刷新 LRU 顺序：直接覆盖旧键不挪位置，
            // 刚更新的条目可能被下面的淘汰当最旧的删掉
            urlCache.remove(cacheKey(track))
            urlCache[cacheKey(track)] =
                CachedUrl(url, System.currentTimeMillis() + URL_CACHE_TTL_MS)
            while (urlCache.size > 24) urlCache.remove(urlCache.keys.first())
        }
    }

    private fun invalidateCache(track: Track) {
        synchronized(urlCache) { urlCache.remove(cacheKey(track)) }
    }

    /**
     * 本地文件是否可直接用（纯查询）：本地档位不低于请求档才用
     * 本地；请求档高于本地已下载档（如本地 128k、请求无损）返回
     * null 改走在线解析真升档，旧版不分档位一律本地优先，切到
     * 无损也永远播本地低档文件。纯本地歌（source=local）无在线
     * 身份，永远用本地。本地文件已确认播坏（badLocalKeys）不用。
     * 返回值含档位，[resolveUrl] 在线失败时据此回落本地。
     */
    private fun usableLocal(
        track: Track,
        prequeried: LocalPlayback? =
            DownloadManager.localPlaybackFor(context, track),
    ): LocalPlayback? {
        if (identityKey(track) in badLocalKeys) return null
        if (track.source == "local" && track.localUri.isNotBlank()) {
            // 私有副本/下载文件已删或为空：不把坏路径交给播放器
            // 干等报错，返回 null 让解析链给出明确失败/在线回落
            if (track.localUri.startsWith("file://")) {
                val file = runCatching {
                    java.io.File(java.net.URI(track.localUri))
                }.getOrNull()
                if (file == null || !file.isFile || file.length() == 0L) {
                    return null
                }
            }
            return LocalPlayback(track.localUri, null)
        }
        // 播客/有声书：localUri 就是音频直链（RSS enclosure）或
        // SAF content Uri，直通播放，绝不走音源解析（解析会清掉
        // localUri 后拿歌名去匹配，播客必然匹配不到）。
        if ((track.source == "podcast" || track.source == "audiobook") &&
            track.localUri.isNotBlank()
        ) {
            return LocalPlayback(track.localUri, null)
        }
        val local = prequeried ?: return null
        val localBr = local.br ?: return local
        return if (effectiveQuality() <= localBr) local else null
    }

    /**
     * 本地命中写进直链缓存（同步、无网络）：预解析的已下载下一首
     * 靠它进 attachWindow 无缝窗口，旧版本地命中不写缓存，
     * attachWindow 只认 cachedUrl，已下载下一首永远挂不进队列。
     * 返回是否命中可用本地（档位不低于请求档）。
     */
    private fun cacheLocalIfUsable(
        track: Track,
        prequeried: LocalPlayback? =
            DownloadManager.localPlaybackFor(context, track),
    ): Boolean {
        val local = usableLocal(track, prequeried) ?: return false
        putCache(track, local.uri)
        return true
    }

    /**
     * 取直链：本地档位够用直接播本地（并写缓存供无缝窗口）；
     * 请求档高于本地档绕过本地在线解析升档，在线失败（断网/
     * 音源挂）回落本地低档文件不断播；直链缓存命中直接返回；
     * 同首已有解析在飞则共享等待；否则发起新请求（IO 线程），
     * 成功写缓存。无本地可回落时失败抛异常带原因（调用方自动
     * 跳过/报错语义不变）。请求走 GdApi 并发闸门与拦截冷却、
     * 整体解析截止，不绕过。预解析调用本函数只解析直链，
     * 整曲缓存不在此触发（见 DownloadManager.onPlaybackStarted）。
     */
    private suspend fun resolveUrl(
        track: Track,
        bypassLocal: Boolean = false,
        excludeUrls: Set<String> = emptySet(),
        reportProgress: Boolean = false,
    ): String {
        val skipLocal = bypassLocal || identityKey(track) in badLocalKeys
        // 离线优先但分档位：够用才本地，不够用在线升档（见 usableLocal）
        val localFallback = if (skipLocal) null
            else DownloadManager.localPlaybackFor(context, track)
        if (!skipLocal && cacheLocalIfUsable(track, localFallback)) {
            val localUri = usableLocal(track, localFallback)!!.uri
            if (localUri !in excludeUrls) return localUri
            invalidateCache(track)
        }
        cachedUrl(track)?.let { hit ->
            // 重试不许拿回同一条已确认播坏/试听的缓存链
            if (hit !in excludeUrls) return hit
            invalidateCache(track)
        }
        val key = cacheKey(track)
        val deferred: Deferred<String>
        synchronized(inFlight) {
            val existing = inFlight[key]
            if (existing != null && !existing.isCancelled) {
                deferred = existing
            } else {
                // LAZY 启动 + 先登记后启动：finally 也不会抢在登记前
                // 执行，避免 inFlight 留下过期僵尸条目。finally 只删
                // 自己那条，旧请求迟到收尾不误删新登记的同键请求。
                lateinit var self: Deferred<String>
                self = scope.async(Dispatchers.IO, kotlinx.coroutines.CoroutineStart.LAZY) {
                    try {
                        // 走到在线解析说明本地不用（档位不够/已播坏/
                        // 无本地）：一律清 localUri，否则 GdApi 见
                        // localUri 直接返回本地文件，升档被短路
                        // （下载页队列的 Track 带 localUri 最易中招）
                        val url = gd.streamUrl(
                            track.copy(localUri = ""), effectiveQuality(),
                            onProgress = if (reportProgress) {
                                { stage: String ->
                                    val curState = _state.value
                                    if (curState.loading &&
                                        curState.current?.let {
                                            TrackIdentity.sameSong(it, track)
                                        } == true &&
                                        curState.resolveStage != stage
                                    ) {
                                        _state.value = curState.copy(
                                            resolveStage = stage,
                                        )
                                    }
                                }
                            } else null,
                            excludeUrls = excludeUrls,
                        )
                        putCache(track, url)
                        url
                    } finally {
                        synchronized(inFlight) {
                            if (inFlight[key] === self) inFlight.remove(key)
                        }
                    }
                }
                inFlight[key] = self
                deferred = self
            }
            inFlightWaiters[key] = (inFlightWaiters[key] ?: 0) + 1
        }
        deferred.start()
        var waiterCounted = true
        try {
            val resolved = deferred.await()
            if (resolved in excludeUrls) {
                // 共享的预解析结果正是要排除的坏链：失效后重解析，
                // 绝不把同一条坏链再下发给播放器
                invalidateCache(track)
                return resolveUrl(
                    track, bypassLocal = true,
                    excludeUrls = excludeUrls,
                    reportProgress = reportProgress,
                )
            }
            return resolved
        } catch (e: CancellationException) {
            waiterCounted = false
            // 切歌取消前台等待：若没有其他等待者（预解析等）共享，
            // 真取消底层解析请求，立刻释放 GD 闸门/配额；旧版只取消
            // await，scope.async 的请求还在后台跑完。
            val lastWaiter = synchronized(inFlight) {
                val left = (inFlightWaiters[key] ?: 1) - 1
                if (left <= 0) inFlightWaiters.remove(key)
                else inFlightWaiters[key] = left
                left <= 0
            }
            if (lastWaiter) {
                synchronized(inFlight) {
                    if (inFlight[key] === deferred) inFlight.remove(key)
                }
                deferred.cancel()
            }
            throw e
        } catch (e: Exception) {
            // 在线升档失败（断网/音源挂/解析截止超时）但有本地
            // 低档文件：回落本地不断播，并写缓存让预解析的下一首
            // 照样进无缝窗口；缓存 TTL 内不反复重试在线升档，
            // 用户显式切音质会 invalidateCache 强制重解析。
            // 无本地可回落才抛给调用方（自动跳过/报错语义不变）。
            val fallback = localFallback?.takeIf { it.uri !in excludeUrls }
                ?: throw e
            putCache(track, fallback.uri)
            return fallback.uri
        } finally {
            // 正常/失败完成路径的等待者计数回收（取消路径已在 catch
            // 扣减并置 waiterCounted=false，避免重复扣减误杀共享请求）
            if (waiterCounted) {
                synchronized(inFlight) {
                    val left = (inFlightWaiters[key] ?: 1) - 1
                    if (left <= 0) inFlightWaiters.remove(key)
                    else inFlightWaiters[key] = left
                }
            }
        }
    }

    /**
     * 切歌时真取消除目标曲外所有在途解析（含预解析共享的底层请求）：
     * 旧歌解析不再占 GD 并发闸门，新歌不用排队等旧请求跑完。
     */
    private fun cancelStaleResolves(exceptTrack: Track) {
        val exceptKey = cacheKey(exceptTrack)
        val stale = synchronized(inFlight) {
            val list = inFlight.entries
                .filter { it.key != exceptKey }.map { it.value }
            inFlight.keys.removeAll { it != exceptKey }
            inFlightWaiters.keys.removeAll { it != exceptKey }
            list
        }
        stale.forEach { it.cancel() }
    }

    fun connect() {
        // 本地查询已改纯函数（不隐式初始化）：在此显式初始化
        // 下载/播放缓存索引，resolveUrl 的本地优先才查得到
        DownloadManager.ensureInit(context, gd)
        // 桌面小组件按钮经此桥走完整队列逻辑
        NowPlayingBridge.register(this)
        registerForegroundTracking()
        // 车载/蓝牙/通知栏切歌回调（队列在本层，服务经此桥真切歌）
        PlaybackService.onExternalNext = { next() }
        PlaybackService.onExternalPrevious = { previous() }
        // 外部改随机/循环/倍速进同一 PlayMode 决策层：
        // 随机开=SHUFFLE、关=回列表循环（与 toggleShuffle 口径一致）；
        // 循环 ALL/ONE 直接映射，OFF=顺序（随机中收到 OFF 不打断随机，
        // 车载端常把 shuffle 与 repeat 分开报，OFF 可能只是「非循环」）。
        PlaybackService.onExternalSetShuffle = { on ->
            setPlayMode(
                if (on) PlayMode.SHUFFLE
                else if (_state.value.playMode == PlayMode.SHUFFLE) {
                    PlayMode.REPEAT_ALL
                } else _state.value.playMode,
            )
        }
        PlaybackService.onExternalSetRepeat = { repeat ->
            setPlayMode(
                when (repeat) {
                    Player.REPEAT_MODE_ALL -> PlayMode.REPEAT_ALL
                    Player.REPEAT_MODE_ONE -> PlayMode.REPEAT_ONE
                    else -> if (_state.value.playMode == PlayMode.SHUFFLE) {
                        PlayMode.SHUFFLE
                    } else PlayMode.SEQUENCE
                },
            )
        }
        PlaybackService.onExternalSetSpeed = { speed ->
            // 等值守卫防回环：setSpeed 回写播放器又触发本回调
            if (kotlin.math.abs(speed - _state.value.speed) > 0.001f) {
                setSpeed(speed)
            }
        }
        PlaybackService.onExternalToggleFavorite = {
            _state.value.current?.let { track ->
                PlaybackService.favoriteState = store.toggleFavorite(track)
                syncExternalState()
            }
        }
        PlaybackService.onExternalCycleMode = { cyclePlayMode() }
        // 耳机多击兜底：UI 宿主（PartyHost）不在时也有效，
        // Activity 销毁/后台不注销（旧版 onDispose 注销后后台多击失效）
        HeadsetTapBus.registerFallbackHandlers(
            toggle = { togglePlay() },
            next = { next() },
            previous = { previous() },
            favorite = {
                _state.value.current?.let { track ->
                    PlaybackService.favoriteState =
                        store.toggleFavorite(track)
                    syncExternalState()
                }
            },
            voice = { /* 无 UI 时不假装语音可用 */ },
        )
        PlaybackService.queueSize = queue.size
        syncExternalState(notify = false)
        PlaybackService.pauseOnNoisy = store.pauseOnNoisy
        PlaybackService.loudnessMeasureEnabled = store.loudnessNorm
        // 体验组状态恢复：人声处理/环境音/悬浮歌词按存档生效
        ExperienceAudioState.vocalMode = VocalMode.fromId(store.vocalMode)
        ExperienceAudioState.vocalStrength = store.vocalStrength
        ExperienceAudioState.beatWanted = store.autoMixEnabled
        // 音质引擎状态恢复：Float 开关/声场宽度按存档生效；
        // 浮点能力未测过才探测（服务冷启已测则不重复建轨）；
        // 耳机设备监听注册一次并立即评估当前设备档案
        AudioEngineState.syncFromStore(store)
        if (!AudioEngineState.floatProbed) {
            AudioEngineState.probeFloatCapability(context)
        }
        registerEqDeviceCallback()
        evaluateEqDevice()
        AmbientMixer.setMode(AmbientMode.fromId(store.ambientMode), store.ambientVolume)
        // 悬浮窗恢复（桌面歌词 + 宠物合并管理、共存）：
        // 无悬浮窗权限时 sync 返回 false，设置页引导授权，不清开关
        OverlayWindows.sync(context)
        val existing = controller
        if (existing != null && !existing.isConnected) {
            // 服务进程被杀/会话断开后旧 controller 是死对象：清掉重连，
            // 旧版 controller 非空就永远 early-return，点播全打在死连接上
            controller = null
            try { existing.removeListener(playerListener) } catch (e: Exception) { }
            try { existing.release() } catch (e: Exception) { }
        }
        if (controller != null) return
        if (connectJob?.isActive == true && connectDeferred?.isActive == true) return
        connectJob = scope.launch { awaitController() }
    }

    /**
     * 对外状态同步：把真实模式/倍速/收藏写进 PlaybackService 桥，
     * 通知按钮与车载/系统面板读到的永远是真状态。notify=true 时
     * 服务重发通知按钮并给控制器派发模式变更事件。
     */
    private fun syncExternalState(notify: Boolean = true) {
        val mode = _state.value.playMode
        PlaybackService.externalShuffle = mode == PlayMode.SHUFFLE
        PlaybackService.externalRepeatMode = when (mode) {
            PlayMode.REPEAT_ALL -> Player.REPEAT_MODE_ALL
            PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
            PlayMode.SEQUENCE, PlayMode.SHUFFLE -> Player.REPEAT_MODE_OFF
        }
        PlaybackService.playModeLabel = mode.label
        PlaybackService.externalSpeed = _state.value.speed
        _state.value.current?.let {
            PlaybackService.favoriteState = store.isFavorite(it)
        }
        if (notify) PlaybackService.notifyExternalStateChanged()
    }

    private var foregroundTrackingRegistered = false
    private var startedActivities = 0

    /**
     * 前台计数（ticker 降频/频谱门控用）：以 Activity started 数
     * 判断 App 是否在前台，不依赖某个页面是否在组合里。
     */
    private fun registerForegroundTracking() {
        if (foregroundTrackingRegistered) return
        val app = context.applicationContext as? Application ?: return
        foregroundTrackingRegistered = true
        app.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    startedActivities++
                    PlaybackService.uiForeground = true
                }
                override fun onActivityStopped(activity: Activity) {
                    startedActivities =
                        (startedActivities - 1).coerceAtLeast(0)
                    PlaybackService.uiForeground = startedActivities > 0
                }
                override fun onActivityCreated(
                    activity: Activity, savedInstanceState: Bundle?,
                ) { }
                override fun onActivityResumed(activity: Activity) { }
                override fun onActivityPaused(activity: Activity) { }
                override fun onActivitySaveInstanceState(
                    activity: Activity, outState: Bundle,
                ) { }
                override fun onActivityDestroyed(activity: Activity) { }
            },
        )
    }

    /**
     * EQ/响度重启恢复：旧版 equalizer() 只在打开 EQ 面板时才创建，
     * 重启后开关开着但 EQ 没挂载、听感与设置不一致。现在连接成功、
     * 每次真正出声、切歌时都确保按开关挂载（会话 id 变了自动重建），
     * 并重算 preamp 防破音、恢复当前曲响度增益。
     */
    private fun restoreEqAndLoudness() {
        refreshEqPreamp()
        if (store.eqEnabled) {
            // equalizer() 内部按存档频段+开关创建/启用
            equalizer()
        } else {
            try { equalizer?.enabled = false } catch (_: Exception) { }
        }
        applyVolume()
        if (store.loudnessNorm) {
            _state.value.current?.let { applyLoudnessForTrack(it, smoothMs = 0) }
        }
    }

    /** 按存档频段重算 EQ preamp（最大正增益封顶 8dB 预衰减）。 */
    private fun refreshEqPreamp() {
        eqMaxBoostDb = if (store.eqEnabled) {
            (store.eqBands.maxOrNull() ?: 0).coerceIn(0, 600) / 100.0
        } else 0.0
        val preampDb = -eqMaxBoostDb // 全额补偿，不留净正增益
        eqPreampFactor = 10.0.pow(preampDb / 20.0).toFloat()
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

    /**
     * 播放器当前 item 对回队列下标。队列增删/重排后已下发 item 的
     * mediaId 下标会过期（改不了），此时只要 state.currentIndex 处
     * 仍是同一首歌就以 state 为准，避免 indexForMediaId 按旧下标/
     * 首个同 key 把当前曲认错位（重复曲目尤其）。
     */
    private fun currentQueueIndex(c: MediaController): Int {
        val mediaId = c.currentMediaItem?.mediaId ?: return -1
        val idx = _state.value.currentIndex
        if (idx in queue.indices &&
            QueueMapping.mediaIdMatches(queue[idx], mediaId)
        ) return idx
        return QueueMapping.indexForMediaId(queue, mediaId)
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

    /**
     * 等 MediaController 连上再返回，避免首次点播时 controller 还是
     * null 被误报「拿不到链接」。单飞（并发调用共享同一次连接）、
     * 单次连接超时、失败退避重试：服务进程被杀/启动卡死时不再
     * 无限等 buildAsync 的 future，超时明确返回 null 由调用方报错，
     * 下次点播/connect 还能重新连。
     */
    private suspend fun awaitController(): MediaController? {
        controller?.takeIf { it.isConnected }?.let { return it }
        val deferred = synchronized(this) {
            connectDeferred?.takeIf { it.isActive } ?: scope.async {
                try {
                    connectWithRetry()
                } finally {
                    synchronized(this@PlayerController) {
                        if (connectDeferred?.isActive != true) connectDeferred = null
                    }
                }
            }.also { connectDeferred = it }
        }
        // 调用方被取消（切歌）只停止等待，不取消共享的连接任务
        return deferred.await()
    }

    private suspend fun connectWithRetry(): MediaController? {
        repeat(CONNECT_ATTEMPTS) { attempt ->
            controller?.takeIf { it.isConnected }?.let { return it }
            if (attempt > 0) delay(600L * attempt)
            val token = SessionToken(
                context, ComponentName(context, PlaybackService::class.java),
            )
            // onDisconnected 属 MediaController.Listener，只能经 Builder.setListener 注册；
            // Player 事件仍在连上后 addListener（同一对象双接口，见 playerListener）
            val future = MediaController.Builder(context, token)
                .setListener(playerListener).buildAsync()
            val built = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
                kotlinx.coroutines.suspendCancellableCoroutine<MediaController?> { cont ->
                    future.addListener({
                        val c = try { future.get() } catch (e: Exception) { null }
                        if (cont.isActive) {
                            cont.resume(c) { _, _, _ -> }
                        } else {
                            // 已超时/取消后迟到连上：释放，不留死监听
                            try { c?.release() } catch (e: Exception) { }
                        }
                    }, MoreExecutors.directExecutor())
                    cont.invokeOnCancellation {
                        try { future.cancel(true) } catch (e: Exception) { }
                    }
                }
            }
            if (built == null) {
                try { future.cancel(true) } catch (e: Exception) { }
                return@repeat // 本次超时/失败，退避后重试
            }
            if (controller == null || controller?.isConnected != true) {
                controller = built
                built.addListener(playerListener)
                built.setPlaybackSpeed(store.playbackSpeed)
                // 播放模式全部由本层决策：ExoPlayer 侧恒关随机/循环，
                // 否则它会在预加载窗口内自行随机/循环，与手动逻辑冲突。
                // （旧版本可能已把开关写进服务，这里连上即纠正。）
                enforceExoModeOff(built)
                if (stoppedAndCleared) {
                    try { built.stop(); built.clearMediaItems() } catch (e: Exception) { }
                } else {
                    syncFromPlayer()
                }
                // 服务（重）连上即恢复 EQ/响度挂载，不等用户开 EQ 面板
                restoreEqAndLoudness()
                syncExternalState()
                startTicker()
            } else {
                // 并发下已有可用连接，这份多余的释放掉
                try { built.release() } catch (e: Exception) { }
            }
            return controller
        }
        return controller?.takeIf { it.isConnected }
    }

    // media3 1.5.1 的 MediaController.Listener 不继承 Player.Listener，
    // 须双接口：onDisconnected 走前者，其余播放事件走后者
    private val playerListener = object : MediaController.Listener, Player.Listener {
        override fun onDisconnected(disconnected: MediaController) {
            // 服务进程被杀/会话断开：清掉死 controller 并自动重连，
            // 否则之后所有点播/暂停都打在已断开的连接上无反应。
            if (controller === disconnected) controller = null
            try { disconnected.removeListener(this) } catch (e: Exception) { }
            try { disconnected.release() } catch (e: Exception) { }
            _state.value = _state.value.copy(isPlaying = false, loading = false)
            if (!stoppedAndCleared) {
                // 单飞连接保证不重复 buildAsync；旧 connectJob 即将
                // 收尾也不能挡住这次重连
                connectJob = scope.launch { awaitController() }
            }
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // 切换中画面已是新曲，声音必须保持停，直到新曲真正出声
            _state.value = _state.value.copy(isPlaying = isPlaying && pendingKey == null)
            if (isPlaying && pendingKey == null) {
                // 真正出声先评估耳机设备（后台期间换耳机、回调
                // 漏报时在这里兜底切换 EQ 档案），再确保 EQ 挂载
                evaluateEqDevice()
                // 真正出声确保 EQ 已挂载（服务重启换会话 id 时重建）
                if (store.eqEnabled &&
                    (equalizer == null ||
                        eqSessionId != PlaybackService.audioSessionId)
                ) restoreEqAndLoudness()
                // 真正出声：坏歌连跳守卫清零（瞬时失败连跳才受限次约束）
                consecutiveFailures = 0
                failedKeysThisStreak.clear()
                listenLastTickAt = System.currentTimeMillis()
                // 真正出声才触发整曲播放缓存（暂停切音质后点播放
                // 也走这里）；DownloadManager 内部去重，重复出声
                // 事件不会重复整曲下载
                _state.value.current?.let { maybeTriggerStreamCache(it) }
            }
            // 暂停即落盘位置（通知栏/耳机暂停也走这里）；切换中的
            // 程序化 pause 不落盘，避免把新曲位置写成旧曲的。
            if (!isPlaying && pendingKey == null) {
                controller?.let { persistPosition(it.currentPosition.coerceAtLeast(0), force = true) }
                // 聆听时长定稿回写 + 紧急落盘（暂停后进程可能被杀）
                flushListening(final = false)
                store.flushAsync()
            }
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val mediaId = mediaItem?.mediaId
            // 无缝自动过渡到下一首：新曲是自动连播而非手动目标，
            // 它失败时恢复自动跳过，不受手动点播保护。但用户刚点播
            // 另一首（pendingKey 已指向点中曲）时，旧队列自动过渡的
            // 迟到事件绝不能清掉手动保护——否则点中曲解析失败会被
            // 当自动连播跳到下面一首（点上播下的剩余路径）。
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
                (pendingKey == null || mediaId == pendingKey)
            ) {
                manualTargetGen = -1
            }
            if (pendingKey != null && mediaId != pendingKey) return // 旧曲的迟到事件
            if (mediaId != null && mediaId == pendingKey) pendingKey = null
            syncFromPlayer()
            val c = controller
            if (c != null && c.playbackState == Player.STATE_READY) {
                _state.value = _state.value.copy(loading = false)
            }
            val cur = _state.value.current
            if (cur != null && QueueMapping.mediaIdMatches(cur, mediaId ?: "") &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            ) {
                // 无缝自动过渡时 isPlaying 可能不翻转、没有
                // onIsPlayingChanged，整曲缓存靠这里按真实
                // playWhenReady 触发（暂停中 seek 过渡不触发）
                onTrackStarted(cur, generation, trulyPlaying = c?.playWhenReady == true)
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
        /**
         * 实际解码格式（音质真显示）：读选中音频轨的 Format
         * codec/码率/采样率写进 state。请求档只是请求——音源回落
         * 320k 时旧版仍标「SQ 无损」，现在以解码实测为准；
         * 码率未知（Format.NO_VALUE）只报 codec/采样率，不编数字。
         */
        override fun onTracksChanged(tracks: Tracks) {
            val mediaId = controller?.currentMediaItem?.mediaId
            if (pendingKey != null && mediaId != pendingKey) return
            val format = tracks.groups
                .filter { it.type == C.TRACK_TYPE_AUDIO }
                .firstNotNullOfOrNull { group ->
                    (0 until group.length)
                        .firstOrNull { group.isTrackSelected(it) }
                        ?.let { group.getTrackFormat(it) }
                } ?: return
            val codec = when {
                format.sampleMimeType?.contains("flac") == true ||
                    format.codecs?.contains("flac") == true -> "FLAC"
                format.sampleMimeType?.contains("mpeg") == true ||
                    format.codecs?.startsWith("mp4a") == false &&
                    format.sampleMimeType?.contains("mp3") == true -> "MP3"
                format.codecs?.startsWith("mp4a") == true ||
                    format.sampleMimeType?.contains("mp4a") == true ||
                    format.sampleMimeType?.contains("aac") == true -> "AAC"
                format.sampleMimeType?.contains("opus") == true ||
                    format.codecs?.contains("opus") == true -> "Opus"
                format.sampleMimeType?.contains("vorbis") == true -> "Vorbis"
                format.sampleMimeType?.contains("wav") == true ||
                    format.sampleMimeType?.contains("raw") == true -> "WAV"
                format.sampleMimeType?.contains("alac") == true -> "ALAC"
                else -> format.sampleMimeType
                    ?.substringAfter('/')?.uppercase() ?: "音频"
            }
            val bitrateBps = listOf(
                format.averageBitrate, format.bitrate, format.peakBitrate,
            ).firstOrNull { it > 0 } ?: 0
            val kbps = if (bitrateBps > 0) bitrateBps / 1000 else 0
            val label = buildString {
                append(codec)
                if (kbps > 0) append(" · ${kbps}kbps")
                if (format.sampleRate > 0) {
                    append(" · %.1fkHz".format(format.sampleRate / 1000.0))
                }
            }
            val cur = _state.value
            if (cur.actualQualityLabel != label ||
                cur.actualBitrateKbps != kbps
            ) {
                _state.value = cur.copy(
                    actualQualityLabel = label,
                    actualBitrateKbps = kbps,
                )
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            val mediaId = controller?.currentMediaItem?.mediaId
            if (pendingKey != null && mediaId != pendingKey) return
            val cur = _state.value.current ?: return
            // 直链是限时签名的：先现取新直链自动重试一次，再报具体错误。
            // 本地坏文件（下载截断/文件损坏/content 失效）：标记后绕开
            // 本地回落在线源，旧版重试又拿到同一本地路径必再失败。
            // 手动点播目标失败不跳下一首（见 manualTargetGen）
            val manualTarget = manualTargetGen == generation
            // 浮点链在真机上建轨/写入失败：熔断回落 16 位普通
            // 模式再重试同一首，开关开着也保证能播；熔断只认
            // 音频轨类错误，歌曲本身坏不误杀浮点（见 AudioEngine）
            if (shouldBreakFloatChain(
                    AudioEngineState.floatActive(), error.errorCode,
                )
            ) {
                AudioEngineState.floatBroken = true
                AudioEngineState.floatCapabilityReason =
                    "浮点输出在这台设备上播放失败，已自动回落 16 位"
                retriedKey = null // 回落后的重试不算第二次失败
            }
            if (retriedKey != identityKey(cur)) {
                retriedKey = identityKey(cur)
                val wasLocal = lastPlayedKey == identityKey(cur) &&
                    (lastPlayedUrl?.startsWith("file:") == true ||
                        lastPlayedUrl?.startsWith("content:") == true)
                if (wasLocal) badLocalKeys += identityKey(cur)
                invalidateCache(cur)
                val gen = ++generation
                if (manualTarget) manualTargetGen = gen // 重解析仍是手动目标
                prefetchJob?.cancel()
                pendingKey = QueueMapping.mediaIdFor(_state.value.currentIndex, cur)
                val pos = _state.value.positionMs
                _state.value = _state.value.copy(loading = true, error = null, isPlaying = false)
                resolveJob?.cancel()
                resolveJob = scope.launch {
                    val fresh = try {
                        resolveUrl(
                            cur, bypassLocal = wasLocal,
                            excludeUrls = setOfNotNull(lastPlayedUrl),
                            reportProgress = true,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) { null }
                    val c = controller
                    if (gen != generation) return@launch
                    if (fresh != null && c != null) {
                        startPlayback(c, cur, fresh, gen, pos)
                    } else if (manualTarget || !skipFailedTrack(cur)) {
                        // 手动目标：停在这首报错，不擅自跳下一首
                        pendingKey = null
                        _state.value = _state.value.copy(
                            loading = false, isPlaying = false,
                            error = if (wasLocal) {
                                "本地文件已损坏，在线源也暂时拿不到链接" +
                                    "（${error.errorCodeName}），可删除下载后重试或切下一首"
                            } else {
                                "播放失败（${error.errorCodeName}），重取链接也失败，可切下一首"
                            },
                        )
                    }
                }
            } else if (manualTarget || !skipFailedTrack(cur)) {
                // 手动目标二次失败同样停住报错，不跳错歌
                pendingKey = null
                _state.value = _state.value.copy(
                    loading = false, isPlaying = false,
                    error = "播放失败（${error.errorCodeName}），已停在这首，" +
                        "点播放重试或切下一首",
                    notice = "《${cur.name}》播放失败，已停在这首，点播放可重试",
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
        // sameSong 判定：共用 qq:0 的两首 key 相同，只比 key 会
        // 误判没切歌，歌词/封面/错误/时长全串到上一首
        val changed = _state.value.current?.let {
            !TrackIdentity.sameSong(it, cur)
        } ?: true
        _state.value = _state.value.copy(
            queue = queue,
            currentIndex = idx,
            current = cur,
            // 切歌即清上一首的歌词/封面/错误，状态只跟随当前曲
            lyrics = if (changed) emptyList() else _state.value.lyrics,
            actualQualityLabel = if (changed) "" else _state.value.actualQualityLabel,
            actualBitrateKbps = if (changed) 0 else _state.value.actualBitrateKbps,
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

    /**
     * 试听防线（播放侧最后一道）：解析层已校验候选时长，但
     * 旧版本缓存的试听链、探测被 CDN 拦而暂存采用的链仍可能
     * 播出 1 分钟片段。播放器实际时长远小于歌曲时长时，
     * 失效直链缓存并同歌重解析一次（解析层会换源找整曲），
     * 保留当前进度续播；每首只救一次，重解析仍是片段则
     * 不再循环、照常播完。本地文件是片段时标记坏本地绕开。
     */
    private fun maybeRecoverPreview(c: MediaController, s: PlayerUiState) {
        val cur = s.current ?: return
        if (pendingKey != null) return
        if (cur.durationMs <= 90_000) return
        val actual = c.duration
        if (actual <= 0 || actual >= cur.durationMs * 62 / 100) return
        val key = identityKey(cur)
        if (key in previewRetriedKeys) return
        if (lastPlayedKey != key) return
        previewRetriedKeys += key
        val wasLocal = lastPlayedUrl?.startsWith("file:") == true ||
            lastPlayedUrl?.startsWith("content:") == true
        if (wasLocal) badLocalKeys += key
        invalidateCache(cur)
        val manualTarget = manualTargetGen == generation
        val gen = ++generation
        if (manualTarget) manualTargetGen = gen
        prefetchJob?.cancel()
        pendingKey = QueueMapping.mediaIdFor(s.currentIndex, cur)
        val pos = c.currentPosition.coerceIn(0, cur.durationMs)
        val oldUrl = lastPlayedUrl
        c.pause()
        _state.value = _state.value.copy(
            loading = true, error = null, isPlaying = false,
            notice = "《${cur.name}》像是试听片段，正在换完整版…",
        )
        resolveJob?.cancel()
        resolveJob = scope.launch {
            val fresh = try {
                resolveUrl(
                    cur, bypassLocal = wasLocal,
                    excludeUrls = setOfNotNull(oldUrl),
                    reportProgress = true,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { null }
            val controllerNow = controller
            if (gen != generation) return@launch
            if (fresh != null && fresh != oldUrl && controllerNow != null) {
                startPlayback(controllerNow, cur, fresh, gen, pos)
            } else {
                // 换不到完整版：恢复原片段续播，不把歌弄丢
                pendingKey = null
                _state.value = _state.value.copy(
                    loading = false,
                    notice = "《${cur.name}》暂时只有试听片段",
                )
                controllerNow?.play()
            }
        }
    }

    /**
     * 播放节拍（降频版）：旧版 500ms 无限循环，暂停/无曲/后台
     * 也照跑、每拍发新 state 拖全 UI 重组。现在分档：
     * - 播放+前台 500ms（进度/歌词行/A-B/淡出/AutoMix 武装）；
     * - 播放+后台 1000ms（锁屏歌词/聆听记账/位置落盘够用，
     *   淡出与混音有各自 50ms 包络循环，不靠 ticker 精度）；
     * - 暂停有曲 3000ms（只等状态变化，位置未变不发新 state）；
     * - 无曲 5000ms（近乎停转，只保桥快照一致）。
     * 位置与时长都未变时不 copy 新 state，订阅方零重组。
     */
    private fun startTicker() {
        if (tickerJob?.isActive == true) return // 重连不叠加多个 ticker
        tickerJob = scope.launch {
            var idleTicks = 0
            while (isActive) {
                val c = controller
                val playing = c?.isPlaying == true && pendingKey == null
                // 服务无 item（恢复暂停态）时不读空播放器位置，
                // 否则恢复位置会被 0 覆盖、迷你栏进度归零。
                if (c != null && !stoppedAndCleared && c.currentMediaItem != null &&
                    !(pendingKey != null &&
                        c.currentMediaItem?.mediaId != pendingKey)
                ) {
                    val pos = c.currentPosition.coerceAtLeast(0)
                    val s = _state.value
                    if (playing) {
                        maybeRecoverPreview(c, s)
                        if (s.abA >= 0 && s.abB > s.abA && pos >= s.abB) {
                            c.seekTo(s.abA)
                        }
                        // 23 静音段/长前奏跳过（默认关；判定见 SilenceSkip.kt）
                        SilenceSkipEngine.onTick(store, s, pos) { target ->
                            c.seekTo(target)
                        }
                        maybeStartFadeOut(c, pos)
                        maybeApplyMeasuredGain()
                        maybeAutoMix(c, pos)
                    }
                    val newDuration =
                        if (c.duration > 0) c.duration else s.durationMs
                    // 位置/时长未变不发新状态；后台播放位置变化
                    // 小于 900ms 也不发（UI 不可见，省重组与桥扫描，
                    // 锁屏歌词行由桥按行去重、1 秒粒度足够）
                    val posDelta = kotlin.math.abs(pos - s.positionMs)
                    val shouldPublish = when {
                        newDuration != s.durationMs -> true
                        posDelta == 0L -> false
                        playing && !PlaybackService.uiForeground ->
                            posDelta >= 900
                        else -> true
                    }
                    if (shouldPublish) {
                        _state.value = s.copy(
                            positionMs = pos,
                            durationMs = newDuration,
                        )
                    }
                    // 位置节拍落盘（节流 5 秒）：进程被杀后也能恢复进度
                    if (playing && s.current?.let { cur ->
                            QueueMapping.mediaIdMatches(
                                cur, c.currentMediaItem?.mediaId ?: "",
                            )
                        } == true
                    ) {
                        persistPosition(pos)
                    }
                    // 真实聆听累加：只在真正出声时按墙钟记（见记账字段注释）
                    accumulateListening(playing)
                }
                // 小组件/锁屏歌词快照（桥内按曲目+歌词行去重）：
                // 播放时每拍发（歌词行推进），暂停/无曲降到约 15 秒
                // 一次兜底（收藏态变化等），不空转扫歌词。
                if (playing || idleTicks % 5 == 0) {
                    NowPlayingBridge.publish(context, _state.value)
                }
                idleTicks++
                delay(
                    when {
                        playing && PlaybackService.uiForeground -> 500L
                        playing -> 1_000L
                        _state.value.current != null -> 3_000L
                        else -> 5_000L
                    },
                )
            }
        }
    }

    /**
     * 开聆听账：事件先以 0ms 落盘（播放次数口径=开始播放记一条），
     * 真实聆听毫秒由 ticker 累加、[flushListening] 回写。
     * 同曲续记（音质切换/直链重试/暂停恢复不经 beginSwitch）不重复
     * 开账；换曲时先定稿上一首。单曲循环每遍由 advanceAfterEnd
     * 主动关账再开新账（每遍一条事件）。
     */
    private fun startListeningSession(track: Track) {
        // 同 key 同队列位置才是续记；同歌的另一份副本连播是新事件
        if (listenTrack?.let { TrackIdentity.sameSong(it, track) } == true &&
            listenEventAt > 0 &&
            listenIndex == _state.value.currentIndex
        ) return
        flushListening(final = true)
        listenTrack = track
        listenIndex = _state.value.currentIndex
        listenEventAt = System.currentTimeMillis()
        listenAccumulatedMs = 0
        listenTrafficAccountedMs = 0
        listenLastTickAt = System.currentTimeMillis()
        listenLastFlushAt = listenLastTickAt
        store.addEvent(
            PlayEvent(
                track.key, track.name, track.artistText, track.source,
                listenEventAt, 0,
            ),
        )
    }

    /** ticker 每拍调用：真正出声时按墙钟累加，5 秒回写一次事件。 */
    private fun accumulateListening(audible: Boolean) {
        val track = listenTrack ?: return
        val now = System.currentTimeMillis()
        if (audible && _state.value.current?.let {
                TrackIdentity.sameSong(it, track)
            } == true) {
            val delta = now - listenLastTickAt
            // 节拍 500~1000ms：间隔异常大（进程冻结/系统挂起）只记一拍，
            // 不把挂起时间算成聆听
            if (delta in 1..1600) listenAccumulatedMs += delta
            if (now - listenLastFlushAt >= LISTEN_FLUSH_INTERVAL_MS) {
                flushListening(final = false)
            }
        }
        listenLastTickAt = now
    }

    /**
     * 回写真实聆听时长与流量增量。final=true 关账（切歌/停止/失败
     * 跳过时），之后同曲再播记新事件；final=false 只回写不关账
     * （暂停/周期回写，恢复播放续记同一条）。
     * 流量按本次新增聆听秒数估算（码率×秒，本地/已下载不计，
     * 无损按 900kbps 估），切歌快不再按整首计流量。
     */
    private fun flushListening(final: Boolean) {
        val track = listenTrack ?: return
        if (listenEventAt > 0) {
            store.updateEventListenedMs(
                listenEventAt, track.key, listenAccumulatedMs,
            )
            val deltaMs = listenAccumulatedMs - listenTrafficAccountedMs
            // 播客流量不按歌曲码率估（单集码率未知，估了是假数）
            if (deltaMs >= 1000 && track.source != "local" &&
                track.source != "podcast" && track.source != "audiobook" &&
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
                store.trafficMonthBytes += kbps * 1000L / 8 * (deltaMs / 1000)
                listenTrafficAccountedMs += (deltaMs / 1000) * 1000
            }
        }
        listenLastFlushAt = System.currentTimeMillis()
        if (final) {
            listenTrack = null
            listenIndex = -1
            listenEventAt = 0
            listenAccumulatedMs = 0
            listenTrafficAccountedMs = 0
        }
    }

    /**
     * 整曲播放缓存触发（只在真正开播时调）：把实际下发的 Uri
     * （本地/在线）与当前播放档交给 DownloadManager——在线才
     * 整曲缓存、本地只记 LRU，码率在那边取播放档与下载档
     * 较小者。预解析上一首/下一首绝不调这里。
     */
    private fun maybeTriggerStreamCache(track: Track) {
        val playedUri = controller?.currentMediaItem
            ?.takeIf {
                QueueMapping.mediaIdMatches(track, it.mediaId)
            }?.localConfiguration?.uri?.toString()
            ?: lastPlayedUrl?.takeIf { lastPlayedKey == identityKey(track) }
        DownloadManager.onPlaybackStarted(
            context, track, effectiveQuality(), playedUri)
    }

    private fun onTrackStarted(
        track: Track, gen: Int, trulyPlaying: Boolean = true,
    ) {
        // 播客/有声书不进歌曲最近/统计、不触发整曲缓存（单集几十 MB，
        // 缓存下载纯浪费流量）、不查歌词封面（无此数据，查了也白查）。
        val isSpoken = track.source == "podcast" || track.source == "audiobook"
        if (!isSpoken) store.addRecent(track)
        startListeningSession(track)
        if (trulyPlaying && !isSpoken) maybeTriggerStreamCache(track)
        if (isSpoken) {
            applyLoudnessForTrack(track, smoothMs = 350)
            if (pendingFadeIn || fadeFactor < 0.99f) startFadeIn()
            return
        }

        scope.launch {
            val cover = try { gd.picUrl(track) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { null }
            if (gen == generation && _state.value.current?.let {
                    TrackIdentity.sameSong(it, track)
                } == true && cover != null) {
                _state.value = _state.value.copy(coverUrl = cover)
            }
        }
        // 歌词异步加载不卡播放；切歌取消上一首在飞请求，
        // 旧请求不再占 GD 并发闸门拖慢新歌歌词
        lyricJob?.cancel()
        lyricJob = scope.launch {
            // 离线优先：已下载歌曲用落盘歌词，断网也有歌词；
            // 其余走 GdApi.lyric 统一链（缓存→网易官方 YRC→LX→
            // Go/Meting/GD，每通道硬超时+18s 总截止，失败空歌词）
            val lines = DownloadManager.localLyrics(context, track) ?: try {
                gd.lyric(track)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { emptyList() }
            if (gen == generation && _state.value.current?.let {
                    TrackIdentity.sameSong(it, track)
                } == true) {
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
                            if (_state.value.current?.let {
                                    TrackIdentity.sameSong(it, track)
                                } == true) _state.value.coverUrl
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
    private fun beginSwitch(
        target: Track,
        index: Int,
        positionMs: Long = 0,
        manualTarget: Boolean = false,
    ): Int {
        // AutoMix 交接本身调用时保留副播放器；其他任何切歌都取消混音
        val isAutoMixHandoff = autoMixHandoff &&
            identityKey(target) == autoMixTargetKey && index == autoMixTargetIndex
        if (!isAutoMixHandoff) cancelAutoMix()
        // 切歌即定稿上一首真实聆听（手动重播同曲也记新事件）
        flushListening(final = true)
        val gen = ++generation
        // 手动目标保护随代次走；自动连播/AutoMix 交接不保护
        manualTargetGen = if (manualTarget) gen else -1
        resolveJob?.cancel()
        prefetchJob?.cancel() // 预解析让路给前台切歌（同首 in-flight 仍共享）
        // 真取消旧曲/预解析的底层解析请求（不只取消等待），
        // 立刻释放 GD 闸门给新曲；目标曲同键的共享请求保留
        cancelStaleResolves(target)
        fadeOutJob?.cancel(); fadeInJob?.cancel()
        // 新流重置增益状态：上一首的响度正增益/衰减/每曲音量
        // 不带进新歌开头（点歌突然大杂音的一条来源），
        // onTrackStarted 再按新歌存档平滑应用
        gainJob?.cancel()
        baseVolume = 1f
        trackVolumeFactor = 1f
        gainAppliedKey = null
        try {
            loudnessEnhancer?.setTargetGain(0)
            loudnessEnhancer?.enabled = false
        } catch (e: Exception) { }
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
        pendingQualityAutoPlay = null // 切歌作废音质切换的续播意图
        retriedKey = null
        controller?.pause() // 立即停上一首声音，不等解析
        _state.value = _state.value.copy(
            queue = queue, current = target, currentIndex = index,
            isPlaying = false, loading = true, error = null,
            resolveStage = "正在解析播放链接…",
            lyrics = emptyList(), positionMs = positionMs,
            actualQualityLabel = "", actualBitrateKbps = 0,
            durationMs = target.durationMs,
            coverUrl = target.coverUrl, abA = -1, abB = -1,
        )
        // 切歌即落盘队列快照：解析中途进程被杀也能恢复到这首
        persistQueue(positionMs)
        return gen
    }

    /**
     * 直链到手后下发播放器（代次过期则丢弃，快速连点只播最后
     * 一次）。[autoPlay]=false 仅音质切换的暂停态用：重解析后
     * 保持暂停、不自动开播、也不触发整曲缓存，用户点播放才出声。
     */
    private fun startPlayback(
        c: MediaController, track: Track, url: String, gen: Int,
        startPos: Long = 0, autoPlay: Boolean = true,
    ) {
        if (gen != generation) return
        pendingKey = null
        lastPlayedKey = identityKey(track)
        lastPlayedUrl = url
        enforceExoModeOff(c)
        // loading 先置位再 prepare：READY 回调即使同步触发也能正确清掉
        _state.value = _state.value.copy(
            loading = true, isPlaying = false, error = null,
            resolveStage = "正在缓冲…",
            positionMs = startPos,
        )
        c.setMediaItem(
            mediaItem(track, url, _state.value.currentIndex), startPos)
        c.prepare()
        if (autoPlay) c.play() else c.pause()
        // 整曲缓存不在下发时触发（可能随即播放失败）：等真正
        // 出声的 onIsPlayingChanged，或无缝过渡的 onTrackStarted
        onTrackStarted(track, gen, trulyPlaying = false)
        schedulePrefetch(gen, _state.value.currentIndex)
    }

    /**
     * 播放一个列表，从 startIndex 开始。
     * userInitiated=false 仅供自动连播等内部调用：不解除
     * 「播完当前歌曲后停止」，也不触发手动切歌淡入。
     * autoSkipOnFailure 默认 false：手动点播/按下一首/播放全部的
     * 目标曲解析失败时停在这首报错（同歌重试一次后），绝不
     * 擅自跳到下一首——旧版失败即自动跳过，正是「点一首播
     * 下面一首、要点好几次」的根因。只有自动连播链（播完接
     * 下一首、坏歌连跳、移除当前曲接播）显式传 true。
     */
    fun playQueue(
        tracks: List<Track>,
        startIndex: Int,
        userInitiated: Boolean = true,
        startPositionMs: Long = 0,
        autoSkipOnFailure: Boolean = false,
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
        val gen = beginSwitch(start, index, startPositionMs,
            manualTarget = !autoSkipOnFailure)
        // 本地命中（档位够用）先写直链缓存、与缓存命中同路：
        // 播放器已连上时同一调用栈内停旧播新，秒切不绕协程
        cacheLocalIfUsable(start)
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
            // 直链限时签名，播放时现取（缓存有效期内复用），不用旧链接。
            // resolveUrl 内部已是同歌全通道+跨源换源兜底；手动目标
            // 全失败后再同歌重试一次（瞬时限流/冷却抽风常见），仍
            // 失败停在这首报错，绝不跳下一首；自动连播链才跳过。
            var url = hit
            var retriedSameTrack = false
            while (url == null) {
                try {
                    url = resolveUrl(start, reportProgress = true)
                } catch (e: CancellationException) {
                    throw e // 已切到下一首：不写错误状态、不吞取消
                } catch (e: Exception) {
                    if (gen != generation) return@launch
                    if (!autoSkipOnFailure && !retriedSameTrack) {
                        retriedSameTrack = true
                        delay(1200)
                        if (gen != generation) return@launch
                        continue
                    }
                    if (autoSkipOnFailure && skipFailedTrack(start)) {
                        return@launch
                    }
                    pendingKey = null
                    _state.value = _state.value.copy(
                        loading = false, isPlaying = false,
                        error = (e.message ?: "拿不到播放链接") +
                            "，已停在这首，点播放可重试",
                        notice = "《${start.name}》暂时播不了，" +
                            "已停在这首，点播放可重试",
                    )
                    return@launch
                }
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
        startPositionMs: Long = 0,
    ) {
        val index = QueueMapping.resolveClickedIndex(tracks, clicked, hintIndex)
        if (index < 0) {
            playQueue(listOf(clicked), 0, userInitiated,
                startPositionMs = startPositionMs)
        } else {
            playQueue(tracks, index, userInitiated,
                startPositionMs = startPositionMs)
        }
    }

    /**
     * 后台预解析：下一首 → 上一首 → 再下一首，逐个串行、延迟启动，
     * 给当前曲的封面/歌词请求让路；切歌时整任务取消。只解析直链
     * （本地命中写本地 URI 缓存），绝不触发整曲缓存下载——未播的
     * 上一首/下一首不耗整曲流量，整曲缓存等真正开播再触发。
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
                if (currentQueueIndex(c) == centerIndex) {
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
        // 已下载/已缓存的目标同步写直链缓存（纯查询、无网络、
        // 无整曲下载）：已下载下一首立刻能进无缝窗口，不等下面
        // 的延迟解析。档位不够的本地不写，仍走在线解析升档，
        // 在线失败时 resolveUrl 回落本地并写缓存补挂。
        targets.forEach { cacheLocalIfUsable(queue[it]) }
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
                    try { resolveUrl(track) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { /* 预解析失败静默，切歌时前台再试 */ }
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
        if (currentQueueIndex(c) != centerIndex) return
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
            // 按 mediaId（含下标）定位已挂的那一份：同 key 的另一份
            // 在窗口里不算这一份已挂，否则自动连播会跳过/串到那一份。
            // 已挂但 Uri 与当前档位缓存不一致（切音质后旧直链/旧
            // 本地低档还挂着）原位替换，下一首也真按新档播。
            fun attachOne(queueIdx: Int, range: IntRange, insertAt: Int) {
                val track = queue[queueIdx]
                val url = cachedUrl(track) ?: return
                val queuedAt = range.firstOrNull {
                    c.getMediaItemAt(it).mediaId ==
                        QueueMapping.mediaIdFor(queueIdx, track)
                }
                if (queuedAt == null) {
                    c.addMediaItem(insertAt, mediaItem(track, url, queueIdx))
                } else if (c.getMediaItemAt(queuedAt)
                        .localConfiguration?.uri != Uri.parse(url)
                ) {
                    c.removeMediaItem(queuedAt)
                    c.addMediaItem(queuedAt, mediaItem(track, url, queueIdx))
                }
            }
            val curIdx = c.currentMediaItemIndex
            if (nextIdx >= 0) {
                attachOne(
                    nextIdx, curIdx + 1 until c.mediaItemCount,
                    c.mediaItemCount,
                )
            }
            // 两首队列时 prev 与 next 是同一首：只挂 next 一份，
            // 两边各挂一份会让窗口里同一首出现两份、自动过渡与
            // 手动上一首互相串位
            if (prevIdx >= 0 && prevIdx != nextIdx) {
                attachOne(prevIdx, 0 until c.currentMediaItemIndex, 0)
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
            flushListening(final = true)
            store.flushAsync()
            _state.value = s.copy(
                isPlaying = false, loading = false, sleepAfterCurrent = false)
            fadeFactor = 1f; applyVolume()
            persistPosition(s.durationMs, force = true)
            schedulePrefetch(generation, s.currentIndex)
            return
        }
        if (s.playMode == PlayMode.REPEAT_ONE) {
            // 单曲真循环：seek 0 重播。每遍定稿上一遍聆听并开新事件
            // （真实聆听口径下每遍都是一次完整播放）；最近不重复刷。
            val c = controller
            if (c != null && currentQueueIndex(c) == s.currentIndex) {
                flushListening(final = true)
                s.current?.let { startListeningSession(it) }
                c.seekTo(0); c.play()
                _state.value = s.copy(isPlaying = true, loading = false, positionMs = 0)
            } else if (queue.isNotEmpty() && s.currentIndex in queue.indices) {
                playQueue(queue, s.currentIndex, userInitiated = false,
                    autoSkipOnFailure = true)
            }
            return
        }
        if (!store.autoplayNext) {
            flushListening(final = true)
            store.flushAsync()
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
        if (next >= 0) {
            playQueue(queue, next, userInitiated = false,
                autoSkipOnFailure = true)
        } else {
            flushListening(final = true)
            store.flushAsync()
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
            // 下一首已预加载进队列：画面先切、seek 即切声，同刻完成；
            // 手动按下一首的目标失败不许再往下跳一首
            beginSwitch(queue[expected], expected, manualTarget = true)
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
            beginSwitch(queue[expected], expected, manualTarget = true)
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
            // 立即更新位置：暂停时 ticker 降频到 3 秒，
            // 不更新进度条会先跳回旧位置再跳过去
            _state.value = _state.value.copy(positionMs = ms.coerceAtLeast(0))
        } else {
            // 恢复暂停态（服务无 item）：先记位置，点播放重解析后 seek 到此
            val target = ms.coerceAtLeast(0)
            pendingRestorePositionMs = target
            _state.value = _state.value.copy(positionMs = target)
            persistPosition(target, force = true)
        }
    }

    /**
     * 队列内点选：传被点的 Track 本体按身份定位（队列在点击前被
     * 增删/重排时下标会漂移，只传下标会播到下面一首）；被点曲
     * 已不在队列则不播，绝不拿下标硬凑另一首。
     */
    fun playAt(index: Int, track: Track? = null) {
        val resolved = if (track != null) {
            QueueMapping.resolveClickedIndex(queue, track, index)
        } else index
        if (resolved !in queue.indices) return
        if (store.crossfadeEnabled && _state.value.isPlaying) pendingFadeIn = true
        playQueue(queue, resolved)
    }

    /** 追加到队列末尾（AI 助手「加入队列」/AI DJ 续播用）：不打断当前播放，用户队列优先。 */
    fun enqueue(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val fresh = tracks.filter { t ->
            queue.none { TrackIdentity.sameSong(it, t) }
        }
        if (fresh.isEmpty()) return
        if (queue.isEmpty()) { playQueue(fresh, 0); return }
        queue = queue + fresh
        PlaybackService.queueSize = queue.size
        _state.value = _state.value.copy(queue = queue)
        persistQueue(_state.value.positionMs)
        schedulePrefetch(generation, _state.value.currentIndex)
    }

    // ---------- 队列操作（下一首/加入/移除/排序/清空） ----------
    /**
     * 队列变更后统一收尾：同步服务队列长度、聆听账下标、落盘快照、
     * 按新顺序重挂预加载窗口（attachWindow 会摘掉挂错的下一首）。
     * 增删/重排一律取消 AutoMix（预载目标下标已变），纯追加除外。
     */
    private fun afterQueueMutation(cancelMix: Boolean = true) {
        if (cancelMix) cancelAutoMix()
        PlaybackService.queueSize = queue.size
        if (listenTrack != null) listenIndex = _state.value.currentIndex
        persistQueue(_state.value.positionMs)
        schedulePrefetch(generation, _state.value.currentIndex)
    }

    /** 随机历史下标随队列增删/重排 remap（返回 null = 该条作废）。 */
    private fun remapShuffleHistory(transform: (Int) -> Int?) {
        if (shuffleHistory.isEmpty()) return
        val remapped = shuffleHistory.mapNotNull(transform)
        shuffleHistory.clear()
        shuffleHistory.addAll(remapped)
    }

    /**
     * 下一首播放：插到当前曲之后（允许与队列已有曲目重复）。
     * 无队列/无当前曲时直接播放这一首。
     */
    fun playNext(track: Track): Boolean {
        val s = _state.value
        if (queue.isEmpty() || s.current == null || s.currentIndex !in queue.indices) {
            playQueue(listOf(track), 0)
            return true
        }
        val insertAt = s.currentIndex + 1
        queue = queue.toMutableList().apply { add(insertAt, track) }
        remapShuffleHistory { if (it >= insertAt) it + 1 else it }
        _state.value = s.copy(queue = queue)
        afterQueueMutation()
        return true
    }

    /**
     * 加入队列末尾（用户菜单入口，允许重复曲目；与 AI/FM 用的
     * [enqueue] 去重语义分开）。无队列时直接播放。
     */
    fun addToQueue(track: Track): Boolean {
        if (queue.isEmpty() || _state.value.current == null) {
            playQueue(listOf(track), 0)
            return true
        }
        queue = queue + track
        _state.value = _state.value.copy(queue = queue)
        afterQueueMutation(cancelMix = false)
        return true
    }

    /**
     * 移除队列中一首。移除当前曲：播放中自动接播顺位下一首，
     * 暂停中切到顺位下一首保持暂停（清播放器 item，点播放重解析）；
     * 队列只剩当前曲时等同停止清空。
     */
    fun removeFromQueue(index: Int): Boolean {
        if (index !in queue.indices) return false
        if (queue.size == 1) {
            stopAndClear()
            return true
        }
        val s = _state.value
        val newQueue = queue.toMutableList().apply { removeAt(index) }
        if (index != s.currentIndex) {
            val newCurrent = if (index < s.currentIndex) {
                s.currentIndex - 1
            } else s.currentIndex
            queue = newQueue
            remapShuffleHistory {
                when {
                    it == index -> null
                    it > index -> it - 1
                    else -> it
                }
            }
            _state.value = s.copy(
                queue = queue, currentIndex = newCurrent,
                current = queue.getOrNull(newCurrent),
            )
            afterQueueMutation()
            return true
        }
        // 移除当前曲
        val wasActive = s.isPlaying || pendingKey != null ||
            controller?.playWhenReady == true
        val newCurrent = minOf(index, newQueue.lastIndex)
        remapShuffleHistory {
            when {
                it == index -> null
                it > index -> it - 1
                else -> it
            }
        }
        if (wasActive) {
            // 接播顺位下一首（userInitiated=false：不解除播完停止；
            // 接播目标失败可继续跳过，不卡在被移除曲的下一首）
            playQueue(newQueue, newCurrent, userInitiated = false,
                autoSkipOnFailure = true)
        } else {
            flushListening(final = true)
            cancelAutoMix()
            queue = newQueue
            val nextTrack = queue[newCurrent]
            pendingRestorePositionMs = -1L
            _state.value = s.copy(
                queue = queue, currentIndex = newCurrent, current = nextTrack,
                isPlaying = false, loading = false, error = null,
                positionMs = 0, durationMs = nextTrack.durationMs,
                lyrics = emptyList(), coverUrl = nextTrack.coverUrl,
                abA = -1, abB = -1,
            )
            // 摘掉播放器里旧曲 item：点播放走重解析新当前曲，
            // 不会画面新歌、声音旧歌
            controller?.let { c ->
                try { c.stop(); c.clearMediaItems() } catch (e: Exception) { }
            }
            PlaybackService.queueSize = queue.size
            persistQueue(0)
            schedulePrefetch(generation, newCurrent)
        }
        return true
    }

    /** 队列内移动一首（上移/下移排序）；当前曲下标跟随修正，播放不断。 */
    fun moveInQueue(from: Int, to: Int): Boolean {
        if (from !in queue.indices || to !in queue.indices || from == to) {
            return false
        }
        val s = _state.value
        fun remapIndex(i: Int): Int = when {
            i == from -> to
            from < i && to >= i -> i - 1
            from > i && to <= i -> i + 1
            else -> i
        }
        queue = queue.toMutableList().apply { add(to, removeAt(from)) }
        remapShuffleHistory { remapIndex(it) }
        val newCurrent = if (s.currentIndex in queue.indices) {
            remapIndex(s.currentIndex)
        } else s.currentIndex
        _state.value = s.copy(
            queue = queue, currentIndex = newCurrent,
            current = queue.getOrNull(newCurrent) ?: s.current,
        )
        afterQueueMutation()
        return true
    }

    /** 清空队列但保留当前曲继续播放；无当前曲时等同停止清空。 */
    fun clearQueue() {
        val cur = _state.value.current
        if (cur == null || queue.isEmpty()) {
            stopAndClear()
            return
        }
        if (queue.size == 1) return
        cancelAutoMix()
        queue = listOf(cur)
        shuffleHistory.clear()
        _state.value = _state.value.copy(queue = queue, currentIndex = 0)
        controller?.let { trimQueuedNext(it) }
        afterQueueMutation(cancelMix = false)
    }

    /** 一次性提示已展示（AppRoot toast 后调用）。 */
    fun clearNotice() {
        if (_state.value.notice != null) {
            _state.value = _state.value.copy(notice = null)
        }
    }

    /**
     * 播放失败自动跳过坏歌：按播放模式选下一首未失败的候选接播，
     * 并发 notice 提示。限次防死循环：连续失败超过
     * [MAX_CONSECUTIVE_FAILURES] 首、或队列里没有未失败候选
     * （顺序模式已到队尾）时返回 false，由调用方报错停住。
     * 真正出声后守卫清零（见 onIsPlayingChanged）。
     */
    private fun skipFailedTrack(failed: Track): Boolean {
        consecutiveFailures++
        failedKeysThisStreak += identityKey(failed)
        flushListening(final = true)
        if (consecutiveFailures > MAX_CONSECUTIVE_FAILURES) return false
        val s = _state.value
        val candidates = queue.indices.filter {
            it != s.currentIndex &&
                identityKey(queue[it]) !in failedKeysThisStreak
        }
        if (candidates.isEmpty()) return false
        val next = when (s.playMode) {
            PlayMode.SHUFFLE -> candidates.random()
            // 顺序播放不绕回队首重播已听过的
            PlayMode.SEQUENCE ->
                candidates.firstOrNull { it > s.currentIndex } ?: return false
            // 列表循环/单曲循环（坏歌不单曲重试）：顺位下一首，队尾绕回
            else -> candidates.firstOrNull { it > s.currentIndex }
                ?: candidates.first()
        }
        // 播完当前停止的武装对象是坏歌本身，跳过后解除
        if (s.sleepAfterCurrent) setSleepAfterCurrent(false)
        // 连跳链继续允许跳过（限次守卫在上方），手动目标不走这里
        playQueue(queue, next, userInitiated = false,
            autoSkipOnFailure = true)
        _state.value = _state.value.copy(
            notice = "《${failed.name}》播放失败，已自动跳过",
        )
        return true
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
            syncExternalState()
            return
        }
        cancelAutoMix() // 下一首的判定规则变了，已预载的串烧作废
        _state.value = _state.value.copy(playMode = mode)
        store.playMode = mode.name
        syncExternalState()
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
        pendingQualityAutoPlay = null
        pendingFadeIn = false
        pendingRestorePositionMs = -1L
        retriedKey = null
        flushListening(final = true)
        consecutiveFailures = 0
        failedKeysThisStreak.clear()
        manualTargetGen = -1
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
        store.flushAsync()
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
        // 倍速对外同步（车载/系统面板读 PlaybackParameters）
        PlaybackService.externalSpeed = speed
        PlaybackService.notifyExternalStateChanged()
    }

    /**
     * 临时变速（一起听漂移微调用）：只改播放器实际速度，
     * 不写用户倍速设置、不动 UI 倍速显示；调用方负责恢复
     * 到 store.playbackSpeed。核心播放链路不受影响。
     */
    fun setSpeedTransient(speed: Float) {
        controller?.setPlaybackSpeed(speed.coerceIn(0.5f, 2f))
    }

    private fun qualityLabel(br: Int): String =
        if (br >= 999) "无损优先" else "${br}kbps"

    /**
     * 音质切换：当前曲按新码率重解析（停声+loading，位置保留）。
     * 续播意图与位置都捕获播放器真实值（playWhenReady/
     * currentPosition），不用 ticker 的旧 positionMs（播放中差
     * 一拍、暂停时 ticker 降频差更多）；暂停时切音质重解析后
     * 保持暂停、不自动开播。请求档高于本地已下载档时 resolveUrl
     * 绕过本地在线升档，在线失败回落本地。结果 toast（notice）
     * 在解析完成后按实际结果发：在线重解析/本地文件/回落本地/
     * 省流压档/保持暂停都如实说，不在点击瞬间假报已切换。
     */
    fun setQuality(br: Int) {
        DownloadManager.ensureInit(context, gd)
        cancelAutoMix() // 直链码率变了，副播放器预载的旧直链作废
        store.qualityBr = br
        val s = _state.value
        val cur = s.current
        if (cur == null) {
            _state.value = s.copy(
                notice = "音质已设为${qualityLabel(br)}，下一首生效")
            return
        }
        val mediaId = QueueMapping.mediaIdFor(s.currentIndex, cur)
        val c0 = controller
        val isCurrentItem = c0?.currentMediaItem?.mediaId == mediaId
        // 真实续播意图：播放器当前 item 就是这首时读 playWhenReady；
        // 正在切向这首（pendingKey）说明切歌意图是播放；音质切换
        // 进行中再切沿用首次捕获的意图；恢复暂停态/无 item 为暂停。
        val wasPlayWhenReady = pendingQualityAutoPlay ?: when {
            isCurrentItem -> c0!!.playWhenReady
            pendingKey == mediaId -> true
            else -> false
        }
        // 真实位置：当前 item 是这首时读播放器位置；否则
        // s.positionMs 是 beginSwitch 定的目标起始位置/恢复位置，
        // 不是旧曲的 ticker 值，可用。
        val pos = if (isCurrentItem) {
            c0!!.currentPosition.coerceAtLeast(0)
        } else {
            s.positionMs.coerceAtLeast(0)
        }
        val wasManualTarget = manualTargetGen == generation
        val gen = ++generation
        if (wasManualTarget) manualTargetGen = gen
        resolveJob?.cancel()
        prefetchJob?.cancel()
        pendingKey = mediaId
        pendingQualityAutoPlay = wasPlayWhenReady
        // 显式切音质强制重解析：清掉新档缓存（可能是此前在线
        // 失败回落本地时写的本地 URI），不拿旧结果冒充新档
        invalidateCache(cur)
        controller?.pause()
        _state.value = s.copy(
            loading = true, error = null, isPlaying = false,
            positionMs = pos,
            actualQualityLabel = "", actualBitrateKbps = 0,
        )
        resolveJob = scope.launch {
            val url = try { resolveUrl(cur, reportProgress = true) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { null }
            val c = controller
            if (gen != generation) return@launch
            pendingQualityAutoPlay = null
            if (url != null && c != null) {
                startPlayback(c, cur, url, gen, pos, autoPlay = wasPlayWhenReady)
                val effective = effectiveQuality()
                val pauseNote = if (wasPlayWhenReady) "" else "，保持暂停"
                val notice = when {
                    url.startsWith("file:") || url.startsWith("content:") -> {
                        val localBr = DownloadManager
                            .localPlaybackFor(context, cur)?.br
                        when {
                            cur.source == "local" ->
                                "音质已设为${qualityLabel(br)}，" +
                                    "当前曲是本地文件$pauseNote"
                            localBr != null && effective > localBr ->
                                "在线${qualityLabel(effective)}解析失败，" +
                                    "已继续播放本地${qualityLabel(localBr)}文件$pauseNote"
                            localBr != null ->
                                "音质已设为${qualityLabel(br)}，当前曲播放" +
                                    "本地${qualityLabel(localBr)}文件$pauseNote"
                            else ->
                                "音质已设为${qualityLabel(br)}，" +
                                    "当前曲播放本地文件$pauseNote"
                        }
                    }
                    store.dataSaver && br > effective ->
                        "音质已设为${qualityLabel(br)}，省流模式下当前按" +
                            "${qualityLabel(effective)}重解析$pauseNote"
                    else ->
                        "已按${qualityLabel(effective)}重解析当前曲，" +
                            "实际音质看解码标签$pauseNote"
                }
                _state.value = _state.value.copy(notice = notice)
            } else {
                pendingKey = null
                _state.value = _state.value.copy(
                    loading = false, isPlaying = false, positionMs = pos,
                    error = "音质切换失败，点播放重试",
                    notice = "音质切换失败，点播放重试",
                )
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
            (baseVolume * fadeFactor * duckFactor * trackVolumeFactor *
                eqPreampFactor).coerceIn(0f, 1f),
        )
    }

    /** 当前音量包络总因子（AutoMix 副播放器对齐用，含 duck/preamp）。 */
    private fun envelopeFactor(): Float =
        (duckFactor * trackVolumeFactor * eqPreampFactor).coerceIn(0f, 1f)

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
        ExperienceAudioState.beatWanted = on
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
        autoMixJob = scope.launch { runAutoMix(identityKey(cur)) }
    }

    private fun autoMixStillValid(fromKey: String): Boolean {
        val s = _state.value
        return store.autoMixEnabled &&
            s.current?.let { identityKey(it) } == fromKey &&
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
            autoMixTargetKey = identityKey(next)
            autoMixTargetIndex = nextIdx
            val url = try {
                resolveUrl(next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return // 直链拿不到：退化普通切歌，届时前台再解析
            }
            if (!autoMixStillValid(fromKey)) return
            // 下一首响度增益（存档）：负增益进音量因子、正增益镜像
            // LoudnessEnhancer；duck/每曲音量/EQ preamp 包络在
            // 混音每拍实时乘入，交接前后音量一致不跳变。
            val nextGainDb = if (store.loudnessNorm) {
                val gains = loudnessGains()
                gains[loudnessKey(next)] ?: gains[next.key] ?: 0.0
            } else 0.0
            val nextLoudnessFactor =
                if (nextGainDb < 0) 10.0.pow(nextGainDb / 20).toFloat() else 1f
            val nextBoostMb = if (nextGainDb > 0) {
                // 与主链同一增益预算：正增益封顶 +1dB
                (minOf(nextGainDb, 1.0) * 100).toInt()
            } else 0
            autoMix.preload(
                identityKey(next), nextIdx, url, store.eqEnabled, store.eqBands,
                loudnessBoostMb = nextBoostMb,
                speed = store.playbackSpeed,
            )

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
                autoMix.setVolume(
                    gainIn * envelopeFactor() * nextLoudnessFactor,
                )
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
                autoMix.setVolume(
                    (1f - t) * envelopeFactor() * nextLoudnessFactor,
                )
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
     * 目标 RMS(-14dBFS) − 实测 RMS，钳制 [-12, +1]dB，
     * 正增益封顶 +1dB（与限幅天花板余量对齐）。增益按曲存档，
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
            gainStage = 0; gainStageKey = null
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

    /**
     * 响度增益存档键：曲目 + 码率档。同一首歌 128k（压缩更狠、
     * 通常更响）与无损的响度不同，共用一个增益会一边过头一边不足；
     * 分档存，读不到分档时回落旧版无档键（平滑迁移）。
     */
    private fun loudnessKey(track: Track): String =
        "${identityKey(track)}|${effectiveQuality()}"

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
    private fun applyGainDb(gainDbRaw: Double, smoothMs: Long) {
        val gainDb = gainDbRaw.coerceIn(-12.0, 1.0)
        gainJob?.cancel()
        val targetBase = if (gainDb < 0) 10.0.pow(gainDb / 20).toFloat() else 1f
        // 增益预算：限幅器天花板 0.89 只留 -1dB 后级余量，
        // EQ 已由 preamp 全额补偿（净增益≤0），响度正增益
        // 封顶 +1dB 与余量对齐；旧存档 +8dB 在这里一并钳住。
        val boostCapDb = 1.0
        val targetBoostMb = if (gainDb > 0) {
            (minOf(gainDb, boostCapDb) * 100).toInt()
        } else 0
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
        val gains = loudnessGains()
        val gain = gains[loudnessKey(track)] ?: gains[track.key]
        if (gain != null) {
            gainAppliedKey = identityKey(track)
            applyGainDb(gain, smoothMs)
        } else if (gainAppliedKey != identityKey(track)) {
            // 未测过的歌先回到单位增益，等实测满 6 秒再拉平
            gainAppliedKey = null
            applyGainDb(0.0, smoothMs)
        }
    }

    /**
     * ticker 检查：分阶段实测增益（不只前 6 秒锁定）。
     * - 6 秒：临时增益（限幅 ±4dB，不存档）——前奏安静时
     *   估计偏低，先小步拉平，不一把推过头；
     * - 20 秒：精修（稳健分块估计为主，存档）；
     * - 45 秒：定稿（主体段落已覆盖，存档覆盖精修值）。
     * 目标响度分码率：低码率压缩更狠、听感更响，目标略低；
     * 无损/320k 以 -14dBFS 为准。实际码率未知时用请求档判断。
     */
    private fun maybeApplyMeasuredGain() {
        if (!store.loudnessNorm) return
        val cur = _state.value.current ?: return
        if (gainStageKey != identityKey(cur)) {
            gainStageKey = identityKey(cur)
            gainStage = if (gainAppliedKey == identityKey(cur)) 3 else 0
        }
        if (gainStage >= 3) return
        if (!QueueMapping.mediaIdMatches(
                cur, PlaybackService.measuredForMediaId)) return
        val rate = PlaybackService.measuredSampleRate
        val channels = PlaybackService.measuredChannels
        if (rate <= 0) return
        val measuredSec = PlaybackService.measuredActiveSamples /
            (rate.toLong() * channels).coerceAtLeast(1)
        val stage = when {
            measuredSec >= 45 -> 3
            measuredSec >= 20 -> 2
            measuredSec >= 6 -> 1
            else -> 0
        }
        if (stage <= gainStage) return
        // 稳健估计优先（分块去头尾），数据不足时回落全程 RMS
        val rmsDb = PlaybackService.measuredRobustRmsDb
            .takeIf { !it.isNaN() } ?: PlaybackService.measuredRmsDb
        if (rmsDb.isNaN()) return
        val peakDb = PlaybackService.measuredPeakDb
        val actualKbps = _state.value.actualBitrateKbps
        val targetDb = when {
            actualKbps in 1..160 -> -15.0
            actualKbps in 161..256 -> -14.5
            effectiveQuality() <= 128 -> -15.0
            effectiveQuality() <= 192 -> -14.5
            else -> -14.0
        }
        var gain = (targetDb - rmsDb).coerceIn(-12.0, 1.0)
        if (!peakDb.isNaN()) {
            // 峰值封顶：增益后峰值不超 -1dBFS；EQ 正增益占用的
            // 余量一并扣除（preamp 已补偿 EQ 本体，这里防叠加）
            gain = minOf(gain, -1.0 - peakDb).coerceAtLeast(-12.0)
        }
        gainStage = stage
        if (stage == 1) {
            // 临时增益限幅，不存档、不标记已应用（后续阶段可覆盖）
            applyGainDb(gain.coerceIn(-4.0, 4.0), smoothMs = 1500)
        } else {
            saveLoudnessGain(loudnessKey(cur), gain)
            gainAppliedKey = identityKey(cur)
            applyGainDb(gain, smoothMs = 1500)
        }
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
                        setBandLevel(i.toShort(), saved[i].coerceIn(-600, 600).toShort())
                    }
                }
            } catch (e: Exception) { null }
            eqSessionId = sid
        }
        return equalizer
    }
    fun setEqEnabled(on: Boolean) {
        store.eqEnabled = on
        // 系统均衡器在个别机型上 enabled 赋值会抛 RuntimeException，
        // EQ 是增益效果、绝不能拖垮播放与设置页，失败静默降级
        try { equalizer()?.enabled = on } catch (e: Exception) { }
        refreshEqPreamp()
        applyVolume()
        saveCurrentEqToDeviceProfile()
    }
    fun setEqBand(band: Int, levelMb: Int) {
        val eq = equalizer() ?: return
        try {
            eq.setBandLevel(
                band.toShort(), levelMb.coerceIn(-600, 600).toShort(),
            )
        } catch (e: Exception) { return }
        store.eqBands = (0 until eq.numberOfBands).map { eq.getBandLevel(it.toShort()).toInt() }
        if (store.eqPreset != "custom") store.eqPreset = "custom"
        refreshEqPreamp()
        applyVolume()
        saveCurrentEqToDeviceProfile()
    }

    /**
     * 应用预设：真实频段值（dB，见 EQ_PRESETS），自动开启均衡器；
     * flat（平直）例外：选平直即关 EQ，回到干净原声，不挂一个
     * 全零频段的均衡器在链上。
     */
    fun applyEqPreset(preset: EqPreset) {
        val eq = equalizer()
        store.eqPreset = preset.id
        store.eqEnabled = preset.id != "flat"
        if (eq == null) {
            // 服务未启动时先存档，均衡器创建时按 eqBands 恢复
            store.eqBands = preset.bandsDb.map { (it * 100).toInt() }
            refreshEqPreamp()
            applyVolume()
            saveCurrentEqToDeviceProfile()
            return
        }
        // 系统均衡器调用在个别机型会抛：预设先存档，硬件应用
        // 失败静默降级，绝不拖垮播放/设置页
        try {
        eq.enabled = preset.id != "flat" // flat 关 EQ
        val range = eq.bandLevelRange
        val bands = eq.numberOfBands.toInt()
        for (i in 0 until bands) {
            // 设备频段数不是 5 时按位置比例映射到预设曲线
            val src = if (bands == 1) 0
                else (i.toFloat() / (bands - 1) * (preset.bandsDb.size - 1)).toInt()
                    .coerceIn(0, preset.bandsDb.size - 1)
            val mb = (preset.bandsDb[src] * 100).toInt()
                .coerceIn(
                    maxOf(range[0].toInt(), -600),
                    minOf(range[1].toInt(), 600),
                )
            eq.setBandLevel(i.toShort(), mb.toShort())
        }
        store.eqBands = (0 until bands).map { eq.getBandLevel(it.toShort()).toInt() }
        } catch (e: Exception) {
            store.eqBands = preset.bandsDb.map { (it * 100).toInt() }
        }
        refreshEqPreamp()
        applyVolume()
        saveCurrentEqToDeviceProfile()
    }

    // ---------- 音质引擎（方案 E：Float 输出 / 声场 / 分设备 EQ） ----------

    /**
     * Float PCM 输出开关：落盘 + 同步门控状态；开启时重新实测
     * 设备浮点能力（换过输出设备结论可能不同）。格式在下一次
     * 音频链配置（切歌/重新播放）定版，当前这首不中断；
     * 设备不支持时门控自动回落 16 位，设置页显示实际格式。
     */
    fun setFloatOutput(on: Boolean) {
        store.floatOutputEnabled = on
        AudioEngineState.floatDesired = on
        // 用户重新拨动开关 = 明确再试：清熔断，开启时重测能力
        // （换过输出设备结论可能不同）；仍失败会再次熔断回落，
        // 不会陷入所有歌播不了
        AudioEngineState.floatBroken = false
        if (on) AudioEngineState.probeFloatCapability(context)
        // 播放中拨开关立即一致生效：音频链格式在 configure 时
        // 定版，只改状态要等切歌才生效、期间门控与链模式还
        // 可能不一致。用同一条已下发直链在当前位置重挂当前曲
        // 触发重新 configure，续播意图保持不变；解析中
        // （pendingKey）不打断，下发时自然按新模式配置。
        val s = _state.value
        val cur = s.current ?: return
        val c = controller ?: return
        if (pendingKey != null) return
        val url = lastPlayedUrl?.takeIf {
            lastPlayedKey == identityKey(cur)
        } ?: return
        if (c.currentMediaItem?.mediaId !=
            QueueMapping.mediaIdFor(s.currentIndex, cur)
        ) return
        val pos = c.currentPosition.coerceAtLeast(0)
        val wasPlayWhenReady = c.playWhenReady
        val gen = ++generation
        if (manualTargetGen >= 0) manualTargetGen = gen
        resolveJob?.cancel()
        prefetchJob?.cancel()
        startPlayback(c, cur, url, gen, pos, autoPlay = wasPlayWhenReady)
        _state.value = _state.value.copy(
            notice = if (on && AudioEngineState.floatActive()) {
                "Float 输出已开启，当前曲已按新模式继续播放"
            } else if (on) {
                "Float 输出已开启，这台设备不支持，已自动用 16 位"
            } else {
                "Float 输出已关闭，当前曲已按 16 位继续播放"
            },
        )
    }

    /**
     * 声场宽度 0..2（1 = 原声）：拖动时 persist=false
     * 只改音频状态即时听感，松手 persist=true 落盘。
     */
    fun setStereoWidth(width: Float, persist: Boolean = true) {
        val v = width.coerceIn(0f, 2f)
        AudioEngineState.stereoWidth = v
        if (persist) store.stereoWidth = v
    }

    /**
     * 耳机分设备 EQ 记忆开关：开启时把当前 EQ 记为当前耳机档案
     * （默认档案不存在时一并以当前 EQ 建默认，之后各走各的）；
     * 关闭时当前 EQ 保持不变、转为全局一份，已记档案保留，
     * 重新开启继续用。
     */
    fun setDeviceEqMemory(on: Boolean) {
        store.deviceEqMemoryEnabled = on
        if (on) {
            currentEqDevice = identifyEqDevice(context)
            eqDeviceEvaluated = true
            val profiles = store.deviceEqProfiles()
            val key = currentEqDevice?.key ?: EQ_PROFILE_DEFAULT_KEY
            store.putDeviceEqProfile(key, currentEqSnapshot(eqDeviceLabel()))
            if (EQ_PROFILE_DEFAULT_KEY !in profiles) {
                store.putDeviceEqProfile(
                    EQ_PROFILE_DEFAULT_KEY,
                    currentEqSnapshot("默认（扬声器/无标识）"),
                )
            }
        }
        publishEqDeviceStatus()
    }

    /** 清除全部耳机 EQ 档案（当前均衡保持不变，之后调 EQ 会重新记）。 */
    fun clearDeviceEqProfiles() {
        store.saveDeviceEqProfiles(emptyMap())
        publishEqDeviceStatus()
    }

    private fun eqDeviceLabel(): String =
        currentEqDevice?.label ?: "默认（扬声器/无标识）"

    private fun currentEqSnapshot(label: String): EqDeviceProfile =
        EqDeviceProfile(
            label = label,
            enabled = store.eqEnabled,
            preset = store.eqPreset,
            bandsMb = store.eqBands,
        )

    /**
     * 用户改 EQ 后同步进当前耳机档案（记忆开时）：三条改 EQ 路径
     * （开关/滑杆/预设）都经这里，换设备时不用再补保存，
     * 清除档案也不会被切换动作悄悄重建。
     */
    private fun saveCurrentEqToDeviceProfile() {
        if (!store.deviceEqMemoryEnabled) return
        if (!eqDeviceEvaluated) evaluateEqDevice()
        val key = currentEqDevice?.key ?: EQ_PROFILE_DEFAULT_KEY
        store.putDeviceEqProfile(key, currentEqSnapshot(eqDeviceLabel()))
        publishEqDeviceStatus()
    }

    private fun publishEqDeviceStatus() {
        val key = currentEqDevice?.key ?: EQ_PROFILE_DEFAULT_KEY
        AudioEngineState.publishEqDeviceStatus(
            EqDeviceStatus(
                identity = currentEqDevice,
                hasProfile = key in store.deviceEqProfiles(),
                memoryEnabled = store.deviceEqMemoryEnabled,
            ),
        )
    }

    /**
     * 评估当前耳机并按需切换 EQ 档案：设备没变只刷新状态；
     * 变了且记忆开时加载新设备档案（没有专属档案用默认档案，
     * 默认也没有就保持当前 EQ，等用户调整后自动记为该设备档案）。
     * 首次评估同理加载，不把上次会话的 EQ 误记到当前耳机头上。
     * 加载走 [applyEqProfile]，含防破音 preamp 重算与音量包络，
     * 与手动改 EQ 同口径，不绕过既有逻辑。
     */
    private fun evaluateEqDevice() {
        val identity = identifyEqDevice(context)
        if (eqDeviceEvaluated && identity?.key == currentEqDevice?.key) {
            publishEqDeviceStatus()
            return
        }
        currentEqDevice = identity
        eqDeviceEvaluated = true
        if (store.deviceEqMemoryEnabled) {
            val profiles = store.deviceEqProfiles()
            val profile = profiles[identity?.key ?: EQ_PROFILE_DEFAULT_KEY]
                ?: profiles[EQ_PROFILE_DEFAULT_KEY]
            if (profile != null) applyEqProfile(profile)
        }
        publishEqDeviceStatus()
    }

    /** 把一份档案应用到存档 + 系统均衡器 + preamp（不回写档案）。 */
    private fun applyEqProfile(profile: EqDeviceProfile) {
        // flat 档案恒关 EQ；频段封顶 ±600mB（增益预算，防导入
        // 档案带超大增益绕过 preamp 补偿）
        val enabled = profile.enabled && profile.preset != "flat"
        store.eqEnabled = enabled
        store.eqPreset = profile.preset
        if (profile.bandsMb.isNotEmpty()) {
            store.eqBands = profile.bandsMb.map { it.coerceIn(-600, 600) }
        }
        val eq = equalizer()
        if (eq != null) try {
            val range = eq.bandLevelRange
            val bands = eq.numberOfBands.toInt()
            for (i in 0 until minOf(bands, profile.bandsMb.size)) {
                eq.setBandLevel(
                    i.toShort(),
                    profile.bandsMb[i].coerceIn(
                        maxOf(range[0].toInt(), -600),
                        minOf(range[1].toInt(), 600),
                    ).toShort(),
                )
            }
            eq.enabled = enabled
        } catch (e: Exception) { /* 档案已存档，硬件应用失败静默降级 */ }
        // 服务未启动时 equalizer() 为 null：存档已更新，
        // 均衡器创建时按 eqBands/eqEnabled 恢复，不丢档案
        refreshEqPreamp()
        applyVolume()
    }

    /**
     * 耳机连接/断开监听（注册一次）：事件后延迟 400ms 再评估，
     * 等系统输出设备列表稳定（蓝牙 A2DP 就绪有先后），
     * 连发事件合并为一次评估。回调在主线程，评估只读设备列表
     * 与存档，不阻塞音频。
     */
    private fun registerEqDeviceCallback() {
        if (eqDeviceCallbackRegistered) return
        val am = context.getSystemService(Context.AUDIO_SERVICE)
            as? AudioManager ?: return
        eqDeviceCallbackRegistered = true
        try {
            am.registerAudioDeviceCallback(
                object : AudioDeviceCallback() {
                    override fun onAudioDevicesAdded(
                        addedDevices: Array<out AudioDeviceInfo>,
                    ) = scheduleEqDeviceEval()

                    override fun onAudioDevicesRemoved(
                        removedDevices: Array<out AudioDeviceInfo>,
                    ) = scheduleEqDeviceEval()
                },
                Handler(Looper.getMainLooper()),
            )
        } catch (_: Exception) {
            // 注册失败不致命：出声时 evaluateEqDevice 仍会兜底评估
            eqDeviceCallbackRegistered = false
        }
    }

    private fun scheduleEqDeviceEval() {
        eqDeviceEvalJob?.cancel()
        eqDeviceEvalJob = scope.launch {
            delay(400)
            evaluateEqDevice()
        }
    }

    private companion object {
        /** 直链缓存有效期：GD 直链只短缓存 3 分钟，取 150 秒留余量。 */
        const val URL_CACHE_TTL_MS = 150_000L

        /** 播放位置落盘节流间隔（暂停/切歌时强制落盘，不受此限）。 */
        const val POSITION_SAVE_INTERVAL_MS = 5_000L

        /** 真实聆听回写间隔（播放中周期性回写事件时长）。 */
        const val LISTEN_FLUSH_INTERVAL_MS = 5_000L

        /** 播放失败自动跳过上限：连续失败达此数停跳并报错，防死循环。 */
        const val MAX_CONSECUTIVE_FAILURES = 5

        /** MediaController 单次连接超时与重试次数（总等待有界）。 */
        const val CONNECT_TIMEOUT_MS = 8_000L
        const val CONNECT_ATTEMPTS = 3
    }
}
