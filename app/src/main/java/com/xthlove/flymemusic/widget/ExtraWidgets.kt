package com.xthlove.flymemusic.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import com.xthlove.flymemusic.MainActivity
import com.xthlove.flymemusic.R
import com.xthlove.flymemusic.data.Store

/** 小组件点按打开 App 时要落到的页签（AppRoot 启动时消费一次）。 */
object WidgetLaunch {
    private const val PREFS = "flyme_widget_launch"
    fun requestTab(ctx: Context, tab: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt("tab", tab).apply()
    }
    fun consumeTab(ctx: Context): Int {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val tab = p.getInt("tab", -1)
        if (tab >= 0) p.edit().remove("tab").apply()
        return tab
    }
}

private fun openAppIntent(ctx: Context, requestCode: Int, tab: Int = -1): PendingIntent {
    if (tab >= 0) WidgetLaunch.requestTab(ctx, tab)
    return PendingIntent.getActivity(
        ctx, requestCode,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

/**
 * 大尺寸歌词小组件：上一句/当前句大字/下一句 + 歌名歌手 + 播放控制。
 * 数据走 NowPlayingBridge 快照，歌词行变化时桥会调 refreshAll。
 */
class LyricWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        update(ctx, manager, ids)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        when (intent.action) {
            MusicWidgetProvider.ACTION_TOGGLE -> NowPlayingBridge.toggle(ctx)
            MusicWidgetProvider.ACTION_NEXT -> NowPlayingBridge.next(ctx)
            MusicWidgetProvider.ACTION_PREVIOUS -> NowPlayingBridge.previous(ctx)
            else -> return
        }
        android.os.Handler(android.os.Looper.getMainLooper())
            .postDelayed({ refreshAll(ctx) }, 700)
    }

    companion object {
        fun refreshAll(ctx: Context) {
            try {
                val manager = AppWidgetManager.getInstance(ctx)
                val ids = manager.getAppWidgetIds(
                    ComponentName(ctx, LyricWidgetProvider::class.java)
                )
                if (ids.isNotEmpty()) update(ctx, manager, ids)
            } catch (e: Exception) { /* 没有小组件时静默 */ }
        }

        private fun update(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
            val snap = NowPlayingBridge.loadSnapshot(ctx)
            for (id in ids) {
                val views = RemoteViews(ctx.packageName, R.layout.widget_lyric)
                views.setInt(R.id.lyric_bg, "setColorFilter", Color.rgb(0x1C, 0x1C, 0x20))
                views.setTextViewText(R.id.lyric_prev, snap?.lyricPrev.orEmpty())
                views.setTextViewText(
                    R.id.lyric_current,
                    snap?.lyricLine?.ifBlank { snap.title } ?: "Flyme Music",
                )
                views.setTextViewText(R.id.lyric_next, snap?.lyricNext.orEmpty())
                views.setTextViewText(
                    R.id.lyric_song,
                    if (snap == null) "点按打开，选一首歌"
                    else "${snap.title} - ${snap.artist}",
                )
                val playing = snap?.isPlaying == true
                views.setImageViewBitmap(
                    R.id.lyric_btn_play,
                    if (playing) MusicWidgetProvider.pauseIcon()
                    else MusicWidgetProvider.playIcon(),
                )
                views.setContentDescription(
                    R.id.lyric_btn_play, if (playing) "暂停" else "播放",
                )
                views.setImageViewBitmap(R.id.lyric_btn_prev, MusicWidgetProvider.prevIcon())
                views.setImageViewBitmap(R.id.lyric_btn_next, MusicWidgetProvider.nextIcon())
                views.setOnClickPendingIntent(R.id.lyric_root, openAppIntent(ctx, 200))
                views.setOnClickPendingIntent(
                    R.id.lyric_btn_play, broadcast(ctx, MusicWidgetProvider.ACTION_TOGGLE, 201),
                )
                views.setOnClickPendingIntent(
                    R.id.lyric_btn_next, broadcast(ctx, MusicWidgetProvider.ACTION_NEXT, 202),
                )
                views.setOnClickPendingIntent(
                    R.id.lyric_btn_prev, broadcast(ctx, MusicWidgetProvider.ACTION_PREVIOUS, 203),
                )
                try {
                    manager.updateAppWidget(id, views)
                } catch (e: Exception) { /* 小组件已移除 */ }
            }
        }

        private fun broadcast(ctx: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(
                ctx, code,
                Intent(ctx, LyricWidgetProvider::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}

/**
 * 歌单直达小组件：收藏数/自建歌单名/最近播放，点按打开 App 并落到曲库页。
 * 数据直读 Store 本地文件（进程不在也能显示）。
 */
class PlaylistWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        val store = Store(ctx)
        val favCount = store.favorites.value.size
        val playlists = store.userPlaylists.value
        val recent = store.recents.value.firstOrNull()
        for (id in ids) {
            val views = RemoteViews(ctx.packageName, R.layout.widget_playlist)
            views.setTextViewText(R.id.playlist_fav, "♥ 我喜欢的音乐 · $favCount 首")
            views.setTextViewText(
                R.id.playlist_mine,
                if (playlists.isEmpty()) "还没有自建歌单，点按去创建"
                else playlists.take(3).joinToString("\n") {
                    "♪ ${it.name} · ${it.tracks.size} 首"
                },
            )
            views.setTextViewText(
                R.id.playlist_recent,
                recent?.let { "最近播放：${it.name} - ${it.artistText}" } ?: "",
            )
            // 点按直达曲库页（tab=1）
            views.setOnClickPendingIntent(R.id.playlist_root, openAppIntent(ctx, 300, tab = 1))
            try {
                manager.updateAppWidget(id, views)
            } catch (e: Exception) { /* 小组件已移除 */ }
        }
    }

    companion object {
        fun refreshAll(ctx: Context) {
            try {
                val manager = AppWidgetManager.getInstance(ctx)
                val ids = manager.getAppWidgetIds(
                    ComponentName(ctx, PlaylistWidgetProvider::class.java)
                )
                if (ids.isNotEmpty()) {
                    PlaylistWidgetProvider().onUpdate(ctx, manager, ids)
                }
            } catch (e: Exception) { /* 没有小组件时静默 */ }
        }
    }
}
