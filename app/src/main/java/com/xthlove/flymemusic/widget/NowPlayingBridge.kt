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

    /** LyricNotificationProvider 注册的通知刷新回调（歌词行变化时调用）。 */
    @Volatile
    var notificationRefresher: (() -> Unit)? = null

    fun register(controller: PlayerController) {
        controllerRef = WeakReference(controller)
    }

    fun publish(context: Context, state: PlayerUiState) {
        val track = state.current ?: return
        val lyricIdx = state.lyrics.indexOfLast { it.timeMs <= state.positionMs }
        val lyric = state.lyrics.getOrNull(lyricIdx)?.text?.trim().orEmpty()
        val lyricPrev = state.lyrics.getOrNull(lyricIdx - 1)?.text?.trim().orEmpty()
        val lyricNext = state.lyrics.getOrNull(lyricIdx + 1)?.text?.trim().orEmpty()
        val cover = state.coverUrl.ifBlank { track.coverUrl }
        val key = "${track.key}|${state.isPlaying}|$lyric|$cover"
        if (key == lastPublishKey) return
        val prev = snapshot
        lastPublishKey = key
        val snap = NowPlayingSnapshot(
            trackKey = track.key,
            title = track.name,
            artist = track.artistText,
            album = track.album,
            coverUrl = cover,
            isPlaying = state.isPlaying,
            lyricLine = lyric,
            lyricPrev = lyricPrev,
            lyricNext = lyricNext,
        )
        snapshot = snap
        saveSnapshot(context, snap)
        // 同曲同封面只变歌词行/播放态：局部更新，避免每行歌词
        // 都全量重发带封面位图的 RemoteViews
        if (prev != null && prev.trackKey == snap.trackKey &&
            prev.coverUrl == snap.coverUrl
        ) {
            MusicWidgetProvider.refreshPartial(context, snap)
            LyricWidgetProvider.refreshAll(context)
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
        snapshot?.let { return it }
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
        )
        snapshot = snap
        return snap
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

    // ---------- 小组件 / 焦点通知按钮 ----------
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
     * App 进程不在（只剩播放服务）时的回退：连 MediaSession 操作。
     * 会话里没有曲目（服务刚被拉起）时打开 App，不做假按钮。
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
                    openApp(appContext)
                } else {
                    val wasPlaying = controller.playWhenReady
                    var nowPlaying = wasPlaying
                    when (action) {
                        Action.TOGGLE -> if (wasPlaying) {
                            controller.pause(); nowPlaying = false
                        } else {
                            controller.play(); nowPlaying = true
                        }
                        Action.NEXT -> if (controller.hasNextMediaItem()) {
                            controller.seekToNext(); controller.play()
                            nowPlaying = true
                        } else openApp(appContext)
                        Action.PREVIOUS -> if (controller.hasPreviousMediaItem()) {
                            controller.seekToPrevious(); controller.play()
                            nowPlaying = true
                        } else controller.seekTo(0)
                    }
                    // 目标播放态回写快照，避免图标与声音不一致
                    snapshot = snapshot?.copy(isPlaying = nowPlaying)
                    MusicWidgetProvider.refreshAll(appContext)
                }
            } catch (e: Exception) {
                openApp(appContext)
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
