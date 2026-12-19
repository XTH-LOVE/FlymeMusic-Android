package com.xthlove.flymemusic.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.xthlove.flymemusic.MainActivity
import com.xthlove.flymemusic.R
import com.xthlove.flymemusic.data.ExternalPrivacy
import com.xthlove.flymemusic.data.NeteaseApi
import com.xthlove.flymemusic.data.Store
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 小组件点按打开 App 时要落到的页签。
 *
 * 落页请求只走 Intent extra（[EXTRA_TAB]）：MainActivity 在
 * onCreate/onNewIntent 收到后写入 [pendingTab]，AppRoot 持续
 * 收集并消费。旧版在构建 PendingIntent 时就把 tab 写进
 * SharedPreferences——小组件一刷新就预埋落页请求，下次从任何
 * 入口冷启动都会莫名跳到曲库页；且 App 已在前台时点小组件
 * （SINGLE_TOP 不重走启动消费）请求会一直滞留到下次冷启动。
 */
object WidgetLaunch {
    const val EXTRA_TAB = "com.xthlove.flymemusic.extra.WIDGET_TAB"

    private val _pendingTab = MutableStateFlow(-1)
    val pendingTab: StateFlow<Int> = _pendingTab

    /** MainActivity 收到小组件 Intent 时调用（tab 不合法则忽略）。 */
    fun requestTab(tab: Int) {
        if (tab in 0..3) _pendingTab.value = tab
    }

    /** AppRoot 消费后清除，避免重组重复落页。 */
    fun clearPendingTab() {
        _pendingTab.value = -1
    }

    /** 清掉旧版预埋在 SharedPreferences 里的滞留落页请求（一次性迁移）。 */
    fun clearStaleRequest(ctx: Context) {
        try {
            ctx.getSharedPreferences("flyme_widget_launch", Context.MODE_PRIVATE)
                .edit().clear().apply()
        } catch (e: Exception) { /* 清不掉也不影响新链路 */ }
    }
}

private fun openAppIntent(ctx: Context, requestCode: Int, tab: Int = -1): PendingIntent {
    // tab 只进 Intent extra，点按那一刻才送达；构建/刷新小组件
    // 绝不预写落页请求。extra 恒写（含 -1），防 UPDATE_CURRENT
    // 沿用旧 PendingIntent 的残留 extra。
    return PendingIntent.getActivity(
        ctx, requestCode,
        Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(WidgetLaunch.EXTRA_TAB, tab),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}


/**
 * 大尺寸歌词小组件：上一句/当前句大字/下一句 + 歌名歌手 + 播放控制/收藏。
 * 配色跟随深浅色（封面取色与音乐组件共用缓存），歌词行变化走
 * [refreshPartial] 局部更新，不再每行全量重建 RemoteViews。
 * 单布局适配小桌面：矮了隐藏上一句/下一句，保住当前句与控制钮。
 */
class LyricWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        update(ctx, manager, ids)
    }

    override fun onAppWidgetOptionsChanged(
        ctx: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle?,
    ) {
        update(ctx, manager, intArrayOf(appWidgetId))
    }

    override fun onDeleted(ctx: Context, appWidgetIds: IntArray) {
        WidgetTheme.clearConfig(ctx, appWidgetIds)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        when (intent.action) {
            MusicWidgetProvider.ACTION_TOGGLE -> NowPlayingBridge.toggle(ctx)
            MusicWidgetProvider.ACTION_NEXT -> NowPlayingBridge.next(ctx)
            MusicWidgetProvider.ACTION_PREVIOUS -> NowPlayingBridge.previous(ctx)
            MusicWidgetProvider.ACTION_FAVORITE -> {
                NowPlayingBridge.toggleFavorite(ctx)
                return
            }
            else -> return
        }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            // 播放态变了两个小组件都要刷，只刷自己会让另一个图标说谎
            refreshAll(ctx)
            MusicWidgetProvider.refreshAll(ctx)
        }, 700)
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

        /** 歌词行变化的局部更新：只发变化的文本与按钮，不全量重建。 */
        fun refreshPartial(ctx: Context, snap: NowPlayingSnapshot) {
            try {
                val manager = AppWidgetManager.getInstance(ctx)
                val ids = manager.getAppWidgetIds(
                    ComponentName(ctx, LyricWidgetProvider::class.java)
                )
                for (id in ids) {
                    val palette = WidgetTheme.resolve(
                        ctx, id,
                        MusicWidgetProvider.cachedCoverBg(snap.coverUrl),
                    )
                    val views = RemoteViews(ctx.packageName, R.layout.widget_lyric)
                    views.setInt(R.id.lyric_bg, "setColorFilter", palette.bg)
                    views.setTextViewText(R.id.lyric_prev, snap.lyricPrev)
                    views.setTextViewText(
                        R.id.lyric_current,
                        snap.lyricLine.ifBlank { snap.title },
                    )
                    views.setTextViewText(R.id.lyric_next, snap.lyricNext)
                    views.setTextViewText(
                        R.id.lyric_song, "${snap.title} - ${snap.artist}",
                    )
                    views.setImageViewBitmap(
                        R.id.lyric_btn_play,
                        if (snap.isPlaying) {
                            WidgetIcons.pause(palette.btnIcon)
                        } else {
                            WidgetIcons.play(palette.btnIcon)
                        },
                    )
                    views.setContentDescription(
                        R.id.lyric_btn_play, if (snap.isPlaying) "暂停" else "播放",
                    )
                    views.setImageViewBitmap(
                        R.id.lyric_btn_fav,
                        WidgetIcons.heart(
                            if (snap.isFavorite) palette.heartOn else palette.icon,
                            snap.isFavorite,
                        ),
                    )
                    manager.partiallyUpdateAppWidget(id, views)
                }
            } catch (e: Exception) { /* 没有小组件时静默 */ }
        }

        private fun update(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
            val snap = NowPlayingBridge.loadSnapshot(ctx)
            for (id in ids) {
                val palette = WidgetTheme.resolve(
                    ctx, id,
                    snap?.let { MusicWidgetProvider.cachedCoverBg(it.coverUrl) },
                )
                val views = RemoteViews(ctx.packageName, R.layout.widget_lyric)
                views.setInt(R.id.lyric_bg, "setColorFilter", palette.bg)
                views.setInt(R.id.lyric_btn_bg, "setColorFilter", palette.btnBg)
                views.setTextColor(R.id.lyric_prev, palette.faint)
                views.setTextColor(R.id.lyric_current, palette.title)
                views.setTextColor(R.id.lyric_next, palette.faint)
                views.setTextColor(R.id.lyric_song, palette.sub)
                // 单布局适配小桌面：矮了或配置关了就隐藏上下句
                val (_, heightDp) = WidgetTheme.sizeDp(manager, id)
                val showExtra = heightDp >= 170 &&
                    WidgetTheme.showExtraFor(ctx, id)
                val extraVisibility = if (showExtra) {
                    android.view.View.VISIBLE
                } else {
                    android.view.View.GONE
                }
                views.setViewVisibility(R.id.lyric_prev, extraVisibility)
                views.setViewVisibility(R.id.lyric_next, extraVisibility)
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
                    if (playing) WidgetIcons.pause(palette.btnIcon)
                    else WidgetIcons.play(palette.btnIcon),
                )
                views.setContentDescription(
                    R.id.lyric_btn_play, if (playing) "暂停" else "播放",
                )
                views.setImageViewBitmap(
                    R.id.lyric_btn_prev, WidgetIcons.prev(palette.icon),
                )
                views.setImageViewBitmap(
                    R.id.lyric_btn_next, WidgetIcons.next(palette.icon),
                )
                val isFavorite = snap?.isFavorite == true
                views.setImageViewBitmap(
                    R.id.lyric_btn_fav,
                    WidgetIcons.heart(
                        if (isFavorite) palette.heartOn else palette.icon,
                        isFavorite,
                    ),
                )
                views.setContentDescription(
                    R.id.lyric_btn_fav, if (isFavorite) "取消收藏" else "收藏",
                )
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
                views.setOnClickPendingIntent(
                    R.id.lyric_btn_fav, broadcast(ctx, MusicWidgetProvider.ACTION_FAVORITE, 204),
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
 * 歌单小组件：收藏 / 自建歌单 / 保存的在线歌单 / 最近播放逐行可点播
 * （点行直接播整个队列，不打开 App），配色跟随深浅色。
 * 数据直读 Store 本地文件（进程不在也能显示）。
 */
class PlaylistWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        val rows = buildRows(ctx)
        for (id in ids) {
            val palette = WidgetTheme.resolve(ctx, id, null)
            val views = RemoteViews(ctx.packageName, R.layout.widget_playlist)
            views.setInt(R.id.playlist_bg, "setColorFilter", palette.bg)
            views.setTextColor(R.id.playlist_title, palette.title)
            val (_, heightDp) = WidgetTheme.sizeDp(manager, id)
            val rowIds = intArrayOf(
                R.id.playlist_row0, R.id.playlist_row1,
                R.id.playlist_row2, R.id.playlist_row3,
            )
            for ((i, rowId) in rowIds.withIndex()) {
                val row = rows.getOrNull(i)
                // 单布局适配小桌面：矮了隐藏靠后的行
                val visible = row != null &&
                    (i < 2 || (i == 2 && heightDp >= 150) ||
                        (i == 3 && heightDp >= 185))
                views.setViewVisibility(
                    rowId,
                    if (visible) android.view.View.VISIBLE
                    else android.view.View.GONE,
                )
                if (row == null) continue
                views.setTextViewText(rowId, row.text)
                views.setTextColor(
                    rowId, if (i == 0) palette.title else palette.sub,
                )
                views.setOnClickPendingIntent(
                    rowId, rowIntent(ctx, id, i, row),
                )
            }
            // 点标题/空白直达曲库页（tab=1）
            views.setOnClickPendingIntent(
                R.id.playlist_root, openAppIntent(ctx, 300, tab = 1),
            )
            views.setOnClickPendingIntent(
                R.id.playlist_title, openAppIntent(ctx, 301, tab = 1),
            )
            try {
                manager.updateAppWidget(id, views)
            } catch (e: Exception) { /* 小组件已移除 */ }
        }
    }

    override fun onAppWidgetOptionsChanged(
        ctx: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle?,
    ) {
        onUpdate(ctx, manager, intArrayOf(appWidgetId))
    }

    override fun onDeleted(ctx: Context, appWidgetIds: IntArray) {
        WidgetTheme.clearConfig(ctx, appWidgetIds)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action != ACTION_PLAY_ROW) return
        val kind = intent.getStringExtra(EXTRA_KIND).orEmpty()
        val rowId = intent.getStringExtra(EXTRA_ID).orEmpty()
        val index = intent.getIntExtra(EXTRA_INDEX, 0)
        val store = Store.get(ctx)
        // 访客/上锁时旧 PendingIntent 点播不绕过：打开 App 走门禁
        if (ExternalPrivacy.libraryHidden(store)) {
            openLibrary(ctx)
            return
        }
        when (kind) {
            KIND_FAVORITES -> playOrOpenLibrary(ctx, store.favorites.value, 0)
            KIND_USER -> {
                val tracks = ExternalPrivacy.visibleUserPlaylists(store)
                    .firstOrNull { it.id == rowId }?.tracks?.toList().orEmpty()
                playOrOpenLibrary(ctx, tracks, 0)
            }
            KIND_RECENT -> playOrOpenLibrary(
                ctx,
                ExternalPrivacy.filterPrivateTracks(store, store.recents.value),
                index,
            )
            KIND_SAVED -> {
                // 在线歌单要点播时现拉曲目（拉不到就打开曲库，不假装在播）
                Thread {
                    val tracks = try {
                        kotlinx.coroutines.runBlocking {
                            NeteaseApi().playlistDetail(rowId).tracks
                        }
                    } catch (e: Exception) {
                        emptyList()
                    }
                    if (tracks.isNotEmpty()) {
                        NowPlayingBridge.playTracks(ctx, tracks, 0)
                    } else {
                        openLibrary(ctx)
                    }
                }.start()
            }
        }
    }

    private fun playOrOpenLibrary(
        ctx: Context,
        tracks: List<com.xthlove.flymemusic.data.Track>,
        index: Int,
    ) {
        if (tracks.isEmpty()) {
            openLibrary(ctx)
        } else {
            NowPlayingBridge.playTracks(ctx, tracks, index)
        }
    }

    private fun openLibrary(ctx: Context) {
        try {
            ctx.startActivity(
                Intent(ctx, MainActivity::class.java)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    )
                    .putExtra(WidgetLaunch.EXTRA_TAB, 1),
            )
        } catch (e: Exception) { /* 后台启动被拒时静默 */ }
    }

    private data class Row(
        val text: String,
        val kind: String,
        val id: String = "",
        val index: Int = 0,
    )

    private fun buildRows(ctx: Context): List<Row> {
        val store = Store.get(ctx)
        // 访客/上锁：歌单小组件不露收藏数、歌单名与最近播放
        if (ExternalPrivacy.libraryHidden(store)) {
            return listOf(
                Row(
                    if (ExternalPrivacy.lockBlocks(store)) {
                        "已锁定，点按解锁"
                    } else {
                        "访客模式，点按打开"
                    },
                    KIND_FAVORITES,
                ),
            )
        }
        val rows = mutableListOf<Row>()
        rows.add(
            Row(
                "♥ 我喜欢的音乐 · ${store.favorites.value.size} 首",
                KIND_FAVORITES,
            ),
        )
        for (p in ExternalPrivacy.visibleUserPlaylists(store).take(2)) {
            rows.add(Row("♪ ${p.name} · ${p.tracks.size} 首", KIND_USER, p.id))
        }
        if (rows.size < 4) {
            for (p in store.savedPlaylists.value) {
                if (rows.size >= 3) break
                if (p.source != "netease") continue
                rows.add(
                    Row(
                        "♪ ${p.name}" +
                            if (p.trackCount > 0) " · ${p.trackCount} 首" else "",
                        KIND_SAVED, p.id,
                    ),
                )
            }
        }
        // 最近播放占一行（点播整个最近队列，从这首开始；隐私歌单曲目不露）
        val visibleRecents = ExternalPrivacy
            .filterPrivateTracks(store, store.recents.value)
        visibleRecents.firstOrNull()?.let { recent ->
            if (rows.size < 4) {
                rows.add(
                    Row(
                        "最近播放：${recent.name} - ${recent.artistText}",
                        KIND_RECENT, index = 0,
                    ),
                )
            }
        }
        // 还没填满就用最近的歌逐行补（每行点播定位到那首）
        var recentIdx = 1
        while (rows.size < 4 && recentIdx < visibleRecents.size) {
            val t = visibleRecents[recentIdx]
            rows.add(
                Row("▶ ${t.name} - ${t.artistText}", KIND_RECENT, index = recentIdx),
            )
            recentIdx++
        }
        if (rows.size == 1) {
            rows.add(Row("还没有歌单，点按去曲库创建", KIND_FAVORITES))
        }
        return rows.take(4)
    }

    private fun rowIntent(
        ctx: Context,
        widgetId: Int,
        rowIndex: Int,
        row: Row,
    ): PendingIntent {
        val intent = Intent(ctx, PlaylistWidgetProvider::class.java)
            .setAction(ACTION_PLAY_ROW)
            // extras 不参与 PendingIntent 身份识别，用 data 区分每一行，
            // 否则四行会串成同一个（点哪行都播第一行）
            .setData(android.net.Uri.parse("flyme://playlist-row/$widgetId/$rowIndex"))
            .putExtra(EXTRA_KIND, row.kind)
            .putExtra(EXTRA_ID, row.id)
            .putExtra(EXTRA_INDEX, row.index)
        return PendingIntent.getBroadcast(
            ctx, 310 + rowIndex, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val ACTION_PLAY_ROW = "com.xthlove.flymemusic.widget.PLAY_ROW"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_ID = "id"
        private const val EXTRA_INDEX = "index"
        private const val KIND_FAVORITES = "favorites"
        private const val KIND_USER = "user"
        private const val KIND_SAVED = "saved"
        private const val KIND_RECENT = "recent"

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
