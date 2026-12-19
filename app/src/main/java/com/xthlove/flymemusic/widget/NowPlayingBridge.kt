package com.xthlove.flymemusic.widget

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.xthlove.flymemusic.MainActivity
import com.xthlove.flymemusic.data.ExternalPrivacy
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.player.CarMediaIds
import com.xthlove.flymemusic.player.CarMediaLibrary
import com.xthlove.flymemusic.player.PlaybackService
import com.xthlove.flymemusic.player.PlayerController
import com.xthlove.flymemusic.player.PlayerUiState
import java.io.File
import java.lang.ref.WeakReference
import java.security.MessageDigest

/** 桌面小组件 / 锁屏歌词 / 焦点通知共用的「正在播放」快照。 */
data class NowPlayingSnapshot(
    val trackKey: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String,
    val isPlaying: Boolean,
    val lyricLine: String,
    val lyricPrev: String = "",
    val lyricNext: String = "",
    /** 当前曲是否已收藏（小组件收藏钮状态）。 */
    val isFavorite: Boolean = false,
)

/**
 * 播放状态与系统表面（AppWidget / 媒体通知）的桥。
 *
 * - PlayerController 的 ticker 每 500ms 调 [publish]，这里按
 *   曲目+播放态+歌词行+封面去重，变化才刷小组件与通知；
 * - 小组件按钮优先走已注册的 PlayerController（完整队列逻辑），
 *   进程不在时回退 MediaController 连 MediaSessionService；
 * - 快照落 SharedPreferences，进程被杀后小组件仍能显示最后一首。
 */
object NowPlayingBridge {
    private const val PREFS = "flyme_now_playing"

    @Volatile
    var snapshot: NowPlayingSnapshot? = null
        private set

    private var controllerRef: WeakReference<PlayerController>? = null
    private var lastPublishKey = ""
    private var lastThemeSig = ""

    /** LyricNotificationProvider 注册的通知刷新回调（歌词行变化时调用）。 */
    @Volatile
    var notificationRefresher: (() -> Unit)? = null

    fun register(controller: PlayerController) {
        controllerRef = WeakReference(controller)
    }

    fun publish(context: Context, state: PlayerUiState) {
        val track = state.current
        if (track == null) {
            // 停止清空后小组件/通知必须同步为空，旧版直接 return，
            // 桌面上一直挂着最后一首「正在播放」
            if (lastPublishKey.isNotEmpty() || snapshot != null) {
                lastPublishKey = ""
                snapshot = null
                clearSnapshot(context)
                MusicWidgetProvider.refreshAll(context)
                LyricWidgetProvider.refreshAll(context)
                PlaylistWidgetProvider.refreshAll(context)
                try {
                    notificationRefresher?.invoke()
                } catch (e: Exception) { /* 通知服务不在时静默 */ }
            }
            return
        }
        // 歌词行判定带用户歌词偏移，与播放页同一口径
        val offsetMs = try {
            Store.get(context).lyricOffsetMs
        } catch (e: Exception) { 0L }
        // 二分找当前行（旧版每拍线性扫全歌词，长歌词白耗）
        val lyricIdx = run {
            var lo = 0
            var hi = state.lyrics.lastIndex
            var ans = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (state.lyrics[mid].timeMs + offsetMs <= state.positionMs) {
                    ans = mid; lo = mid + 1
                } else hi = mid - 1
            }
            ans
        }
        val lyric = state.lyrics.getOrNull(lyricIdx)?.text?.trim().orEmpty()
        val lyricPrev = state.lyrics.getOrNull(lyricIdx - 1)?.text?.trim().orEmpty()
        val lyricNext = state.lyrics.getOrNull(lyricIdx + 1)?.text?.trim().orEmpty()
        val store = try { Store.get(context) } catch (e: Exception) { null }
        // 应用锁上锁：小组件/锁屏歌词只显示占位，不露歌名歌词封面；
        // 访客模式可显示正在播放，但收藏态不露
        val redact = store != null && ExternalPrivacy.nowPlayingHidden(store)
        val cover = if (redact) "" else state.coverUrl.ifBlank { track.coverUrl }
        val isFavorite = try {
            store != null && !ExternalPrivacy.favoriteHidden(store) &&
                store.isFavorite(track)
        } catch (e: Exception) { false }
        // 系统深浅色/App 深色设置变化也要刷小组件配色，
        // 否则歌词行不变时桌面一直挂旧配色
        val themeSig = WidgetTheme.signature(context)
        val themeChanged = themeSig != lastThemeSig
        val shownLyric = if (redact) "" else lyric
        val key = "${track.key}|${state.isPlaying}|$shownLyric|$cover|$isFavorite|$themeSig|$redact"
        if (key == lastPublishKey) return
        val prev = snapshot
        lastPublishKey = key
        lastThemeSig = themeSig
        val snap = NowPlayingSnapshot(
            trackKey = track.key,
            title = if (redact) "Flyme Music" else track.name,
            artist = if (redact) "已锁定" else track.artistText,
            album = if (redact) "" else track.album,
            coverUrl = cover,
            isPlaying = state.isPlaying,
            lyricLine = shownLyric,
            lyricPrev = if (redact) "" else lyricPrev,
            lyricNext = if (redact) "" else lyricNext,
            isFavorite = isFavorite,
        )
        snapshot = snap
        // 快照落盘节流：只在切歌/封面/播放态变化时写盘，
        // 逐行歌词变化不写（旧版每行歌词写一次 SharedPreferences）
        if (prev == null || prev.trackKey != snap.trackKey ||
            prev.coverUrl != snap.coverUrl ||
            prev.isPlaying != snap.isPlaying
        ) {
            saveSnapshot(context, snap)
        }
        // 通知收藏按钮状态与真实收藏对齐（UI 里点收藏后，
        // 下一拍发布即刷新通知红心，不等切歌）
        try {
            val fav = isFavorite
            if (fav != PlaybackService.favoriteState) {
                PlaybackService.favoriteState = fav
                PlaybackService.notifyExternalStateChanged()
            }
        } catch (_: Exception) { }
        // 切歌后最近播放已变，歌单小组件同步刷新（其 refreshAll
        // 旧版从未被任何人调用，只能等系统周期更新）
        if (prev == null || prev.trackKey != snap.trackKey ||
            prev.isFavorite != snap.isFavorite || themeChanged
        ) {
            PlaylistWidgetProvider.refreshAll(context)
        }
        // 同曲同封面只变歌词行/播放态：局部更新，避免每行歌词
        // 都全量重发带封面位图的 RemoteViews
        if (prev != null && prev.trackKey == snap.trackKey &&
            prev.coverUrl == snap.coverUrl && !themeChanged
        ) {
            // 同曲只变歌词行/播放态/收藏态：两个组件都局部更新，
            // 不再每行歌词全量重发带封面/图标的 RemoteViews
            MusicWidgetProvider.refreshPartial(context, snap)
            LyricWidgetProvider.refreshPartial(context, snap)
        } else {
            MusicWidgetProvider.refreshAll(context)
            LyricWidgetProvider.refreshAll(context)
        }
        // 歌词行或曲目变化才刷媒体通知（锁屏歌词行）；播放态变化
        // MediaSession 自己会触发通知更新，不重复刷
        if (prev == null || prev.trackKey != snap.trackKey ||
            prev.lyricLine != snap.lyricLine
        ) {
            try {
                notificationRefresher?.invoke()
            } catch (e: Exception) { /* 通知服务不在时静默 */ }
        }
    }

    fun loadSnapshot(context: Context): NowPlayingSnapshot? {
        // 上锁时落盘快照也不外露（进程重启后小组件先按已锁显示）
        try {
            if (ExternalPrivacy.nowPlayingHidden(Store.get(context))) {
                return snapshot?.copy(
                    title = "Flyme Music", artist = "已锁定", album = "",
                    coverUrl = "", lyricLine = "", lyricPrev = "",
                    lyricNext = "", isFavorite = false,
                ) ?: NowPlayingSnapshot(
                    trackKey = "", title = "Flyme Music",
                    artist = "已锁定", album = "", coverUrl = "",
                    isPlaying = false, lyricLine = "",
                )
            }
        } catch (e: Exception) { /* 读不到设置时按原快照 */ }
        // 访客模式：正在播放可显示，收藏态不露（含落盘旧快照）
        val hideFavorite = try {
            ExternalPrivacy.favoriteHidden(Store.get(context))
        } catch (e: Exception) {
            false
        }
        snapshot?.let {
            return if (hideFavorite && it.isFavorite) {
                it.copy(isFavorite = false)
            } else {
                it
            }
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val title = prefs.getString("title", "") ?: ""
        if (title.isBlank()) return null
        val snap = NowPlayingSnapshot(
            trackKey = prefs.getString("trackKey", "") ?: "",
            title = title,
            artist = prefs.getString("artist", "") ?: "",
            album = prefs.getString("album", "") ?: "",
            coverUrl = prefs.getString("coverUrl", "") ?: "",
            // 进程重启后真实播放态未知，先按暂停显示，点按走会话校正
            isPlaying = false,
            lyricLine = prefs.getString("lyricLine", "") ?: "",
            lyricPrev = prefs.getString("lyricPrev", "") ?: "",
            lyricNext = prefs.getString("lyricNext", "") ?: "",
            isFavorite = prefs.getBoolean("isFavorite", false),
        )
        snapshot = snap
        return if (hideFavorite && snap.isFavorite) {
            snap.copy(isFavorite = false)
        } else {
            snap
        }
    }

    private fun clearSnapshot(context: Context) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().clear().apply()
        } catch (e: Exception) { /* 快照只是小组件兜底 */ }
    }

    private fun saveSnapshot(context: Context, snap: NowPlayingSnapshot) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("trackKey", snap.trackKey)
                .putString("title", snap.title)
                .putString("artist", snap.artist)
                .putString("album", snap.album)
                .putString("coverUrl", snap.coverUrl)
                .putString("lyricLine", snap.lyricLine)
                .putString("lyricPrev", snap.lyricPrev)
                .putString("lyricNext", snap.lyricNext)
                .putBoolean("isFavorite", snap.isFavorite)
                .apply()
        } catch (e: Exception) { /* 快照只是小组件兜底 */ }
    }

    /** 小组件封面缓存文件（封面 URL 哈希命名，widget 与通知共用）。 */
    fun coverCacheFile(context: Context, coverUrl: String): File {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(coverUrl.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24)
        return File(context.cacheDir, "widget-cover-$hash.jpg")
    }

    fun isXiaomiFamily(): Boolean {
        val maker = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        return maker.contains("xiaomi") || maker.contains("redmi") ||
            maker.contains("poco")
    }

    // ---------- 车机 / 小组件点播委托 ----------

    /** PlayerController 是否在进程内（车机点播走委托还是服务兜底）。 */
    fun hasController(): Boolean = controllerRef?.get() != null

    /**
     * 委托 PlayerController 播一个队列（车机点播用）。
     * 延后一拍执行：onSetMediaItems 回空列表时 Media3 会先清一次
     * 播放器，必须让清除发生在 playQueue 之前。控制器不在返回 false，
     * 调用方走服务侧兜底队列。
     */
    fun playQueue(
        context: Context,
        tracks: List<Track>,
        index: Int,
        startPositionMs: Long = 0,
    ): Boolean {
        val player = controllerRef?.get() ?: return false
        if (tracks.isEmpty()) return false
        CarMediaLibrary.postDelayed {
            player.playQueue(tracks, index, startPositionMs = startPositionMs)
        }
        return true
    }

    /**
     * 小组件行点播：控制器在就委托；不在就连 MediaSession 下发
     * 浏览条目，由服务的 onSetMediaItems 兜底解析播放——
     * 全程不打开 App。
     */
    fun playTracks(context: Context, tracks: List<Track>, index: Int) {
        if (tracks.isEmpty()) return
        val player = controllerRef?.get()
        if (player != null) {
            Handler(Looper.getMainLooper()).post {
                player.playQueue(tracks, index)
            }
            return
        }
        val appContext = context.applicationContext
        val node = CarMediaLibrary.registerAdhocQueue(tracks)
        val item = androidx.media3.common.MediaItem.Builder()
            .setMediaId(
                CarMediaIds.encodeTrack(
                    node, index, tracks[index.coerceIn(0, tracks.lastIndex)].key,
                ),
            )
            .build()
        val token = SessionToken(
            appContext, ComponentName(appContext, PlaybackService::class.java),
        )
        val future = MediaController.Builder(appContext, token).buildAsync()
        future.addListener({
            val controller = try { future.get() } catch (e: Exception) { null }
                ?: return@addListener
            try {
                controller.setMediaItem(item)
                controller.prepare()
                controller.play()
            } catch (e: Exception) { /* 服务拉不起来时静默 */ } finally {
                Handler(Looper.getMainLooper()).postDelayed(
                    { try { controller.release() } catch (e: Exception) { } },
                    600,
                )
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    /**
     * 服务侧兜底播放（无 PlayerController）时同步小组件快照：
     * 没有歌词数据就留空，不编造；收藏态按 Store 真值。
     */
    fun publishExternal(context: Context, track: Track, isPlaying: Boolean) {
        val prev = snapshot
        val sameTrack = prev?.trackKey == track.key
        val store = try { Store.get(context) } catch (e: Exception) { null }
        val redact = store != null && ExternalPrivacy.nowPlayingHidden(store)
        val snap = NowPlayingSnapshot(
            trackKey = track.key,
            title = if (redact) "Flyme Music" else track.name,
            artist = if (redact) "已锁定" else track.artistText,
            album = if (redact) "" else track.album,
            coverUrl = if (redact) "" else track.coverUrl,
            isPlaying = isPlaying,
            lyricLine = if (!redact && sameTrack) prev.lyricLine else "",
            lyricPrev = if (!redact && sameTrack) prev.lyricPrev else "",
            lyricNext = if (!redact && sameTrack) prev.lyricNext else "",
            isFavorite = try {
                store != null && !ExternalPrivacy.favoriteHidden(store) &&
                    store.isFavorite(track)
            } catch (e: Exception) { false },
        )
        snapshot = snap
        saveSnapshot(context, snap)
        MusicWidgetProvider.refreshAll(context)
        LyricWidgetProvider.refreshAll(context)
        PlaylistWidgetProvider.refreshAll(context)
    }

    /** 小组件收藏钮：收藏/取消收藏当前曲，不打开 App。 */
    fun toggleFavorite(context: Context) {
        val store = Store.get(context)
        // 访客/上锁时小组件收藏钮不执行、不露收藏态
        if (ExternalPrivacy.favoriteHidden(store)) return
        val track = controllerRef?.get()?.state?.value?.current
            ?: snapshot?.let { snap ->
                (store.favorites.value + store.recents.value + store.lastQueue)
                    .firstOrNull { it.key == snap.trackKey }
                    ?: run {
                        val sep = snap.trackKey.indexOf(':')
                        if (sep <= 0) null else Track(
                            id = snap.trackKey.substring(sep + 1),
                            name = snap.title,
                            artists = listOf(snap.artist),
                            album = snap.album,
                            source = snap.trackKey.substring(0, sep),
                            coverUrl = snap.coverUrl,
                        )
                    }
            } ?: return
        val nowFavorite = store.toggleFavorite(track)
        // 通知收藏按钮同步（不等下一拍 publish）
        PlaybackService.favoriteState = nowFavorite
        PlaybackService.notifyExternalStateChanged()
        snapshot = snapshot?.copy(isFavorite = nowFavorite)
        snapshot?.let { saveSnapshot(context, it) }
        // 收藏数变了歌单组件也要刷；播放/歌词组件只刷收藏钮
        MusicWidgetProvider.refreshAll(context)
        LyricWidgetProvider.refreshAll(context)
        PlaylistWidgetProvider.refreshAll(context)
    }

    // ---------- 小组件 / 焦点通知按钮 ----------
    /**
     * 自动化「睡眠定时暂停」用：正在播才暂停。
     * 返回 true=控制器在且当时在播、已暂停；false=控制器在且
     * 当时没在播、未做任何事；null=界面不在，已向媒体会话
     * 下发暂停但无法确认当时是否在播（调用方如实记录）。
     */
    fun pauseIfPlaying(context: Context): Boolean? {
        val player = controllerRef?.get()
        if (player != null) {
            val wasPlaying = player.state.value.isPlaying
            if (wasPlaying) {
                Handler(Looper.getMainLooper()).post { player.togglePlay() }
            }
            return wasPlaying
        }
        val appContext = context.applicationContext
        val token = SessionToken(
            appContext, ComponentName(appContext, PlaybackService::class.java),
        )
        val future = MediaController.Builder(appContext, token).buildAsync()
        future.addListener({
            val controller = try {
                future.get()
            } catch (e: Exception) {
                null
            } ?: return@addListener
            try {
                if (controller.playWhenReady) controller.pause()
                snapshot = snapshot?.copy(isPlaying = false)
                MusicWidgetProvider.refreshAll(appContext)
                LyricWidgetProvider.refreshAll(appContext)
            } catch (e: Exception) {
                // 暂停下发失败不打开 App 打扰用户（睡眠场景）
            } finally {
                Handler(Looper.getMainLooper()).postDelayed(
                    { try { controller.release() } catch (e: Exception) { } },
                    600,
                )
            }
        }, ContextCompat.getMainExecutor(appContext))
        return null
    }

    fun toggle(context: Context) = dispatch(context, Action.TOGGLE)
    fun next(context: Context) = dispatch(context, Action.NEXT)
    fun previous(context: Context) = dispatch(context, Action.PREVIOUS)

    private enum class Action { TOGGLE, NEXT, PREVIOUS }

    private fun dispatch(context: Context, action: Action) {
        val player = controllerRef?.get()
        if (player != null) {
            // PlayerController 的方法按主线程设计
            Handler(Looper.getMainLooper()).post {
                when (action) {
                    Action.TOGGLE -> player.togglePlay()
                    Action.NEXT -> player.next()
                    Action.PREVIOUS -> player.previous()
                }
            }
            return
        }
        dispatchViaSession(context, action)
    }

    /**
     * App 界面不在（只剩播放服务）时的回退：连 MediaSession 操作。
     * 下一首/上一首直接 seekToNext/Previous——队列在控制器/服务
     * 兜底里，QueueAwarePlayer 始终宣告切歌命令并回调真切歌，
     * 绝不因为播放器里只有当前一首就打开 App（旧版正是如此，
     * 小组件下一首等于打开 App）。无曲目时播放键走播放恢复
     * （onPlaybackResumption 按上次队列续播），连上次队列都没有
     * 才打开 App 让用户选歌。
     */
    private fun dispatchViaSession(context: Context, action: Action) {
        val appContext = context.applicationContext
        val token = SessionToken(
            appContext, ComponentName(appContext, PlaybackService::class.java),
        )
        val future = MediaController.Builder(appContext, token).buildAsync()
        future.addListener({
            val controller = try {
                future.get()
            } catch (e: Exception) {
                null
            } ?: return@addListener
            try {
                if (controller.currentMediaItem == null) {
                    val hasLastQueue = try {
                        Store.get(appContext).lastQueue.isNotEmpty()
                    } catch (e: Exception) { false }
                    if (action == Action.TOGGLE && hasLastQueue) {
                        controller.play() // 触发服务侧播放恢复
                    } else if (action != Action.TOGGLE && hasLastQueue) {
                        controller.play()
                    } else {
                        openApp(appContext)
                    }
                } else {
                    val wasPlaying = controller.playWhenReady
                    var nowPlaying = wasPlaying
                    when (action) {
                        Action.TOGGLE -> if (wasPlaying) {
                            controller.pause(); nowPlaying = false
                        } else {
                            controller.play(); nowPlaying = true
                        }
                        Action.NEXT -> {
                            controller.seekToNext(); controller.play()
                            nowPlaying = true
                        }
                        Action.PREVIOUS -> {
                            // 与应用内一致：播了 3 秒以上先回本曲开头
                            if (controller.currentPosition > 3000) {
                                controller.seekTo(0)
                            } else {
                                controller.seekToPrevious()
                            }
                            controller.play()
                            nowPlaying = true
                        }
                    }
                    // 目标播放态回写快照，避免图标与声音不一致
                    snapshot = snapshot?.copy(isPlaying = nowPlaying)
                    MusicWidgetProvider.refreshAll(appContext)
                    LyricWidgetProvider.refreshAll(appContext)
                }
            } catch (e: Exception) {
                // 切歌失败也不打开 App 打扰用户；图标由下一次 publish 校正
            } finally {
                Handler(Looper.getMainLooper()).postDelayed(
                    { try { controller.release() } catch (e: Exception) { } },
                    600,
                )
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    private fun openApp(context: Context) {
        try {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    )
            )
        } catch (e: Exception) { /* 后台启动被拒时静默 */ }
    }
}
