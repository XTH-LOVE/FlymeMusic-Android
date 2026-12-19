package com.xthlove.flymemusic.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.widget.RemoteViews
import com.xthlove.flymemusic.MainActivity
import com.xthlove.flymemusic.R
import com.xthlove.flymemusic.data.Http
import com.xthlove.flymemusic.ui.extractCoverHues
import java.net.HttpURLConnection
import java.net.URL

/**
 * 桌面小组件：封面 / 歌名 / 歌手 / 当前歌词行 / 上一首 / 播放暂停 /
 * 下一首 / 收藏。配色跟随深浅色（见 [WidgetTheme]，可逐组件配置），
 * 背景取封面主色（复用播放页的 extractCoverHues 取色）：深色压暗、
 * 浅色同色相浅 tint。按钮经 [NowPlayingBridge] 真切歌/真收藏，
 * 不打开 App；点封面/歌名打开 App。单布局适配小桌面：窄了隐藏
 * 上一首/收藏/歌词行，保住封面、歌名、播放、下一首。
 */
class MusicWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle?,
    ) {
        // 桌面改尺寸后按新占位重排（隐藏/恢复次要元素）
        updateWidgets(context, appWidgetManager, intArrayOf(appWidgetId))
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        WidgetTheme.clearConfig(context, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_TOGGLE -> NowPlayingBridge.toggle(context)
            ACTION_NEXT -> NowPlayingBridge.next(context)
            ACTION_PREVIOUS -> NowPlayingBridge.previous(context)
            ACTION_FAVORITE -> {
                NowPlayingBridge.toggleFavorite(context)
                return
            }
            else -> return
        }
        // 状态变化后 publish 会再刷一次；这里先延时刷一帧兜底，
        // 歌词小组件的播放图标同步刷，不留不一致
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            refreshAll(context)
            LyricWidgetProvider.refreshAll(context)
        }, 700)
    }

    companion object {
        const val ACTION_TOGGLE = "com.xthlove.flymemusic.widget.TOGGLE"
        const val ACTION_NEXT = "com.xthlove.flymemusic.widget.NEXT"
        const val ACTION_PREVIOUS = "com.xthlove.flymemusic.widget.PREVIOUS"
        const val ACTION_FAVORITE = "com.xthlove.flymemusic.widget.FAVORITE"

        // 封面位图与取色背景缓存：同封面不重复解码/取色
        @Volatile private var cachedCoverUrl = ""
        @Volatile private var cachedCover: Bitmap? = null
        @Volatile private var cachedBgColor: Int? = null

        fun refreshAll(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(
                    ComponentName(context, MusicWidgetProvider::class.java)
                )
                if (ids.isNotEmpty()) updateWidgets(context, manager, ids)
            } catch (e: Exception) { /* 没有小组件时静默 */ }
        }

        /** 歌词行/播放态变化的局部更新：只发变化的两个控件。 */
        fun refreshPartial(context: Context, snap: NowPlayingSnapshot) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(
                    ComponentName(context, MusicWidgetProvider::class.java)
                )
                for (id in ids) {
                    val palette = WidgetTheme.resolve(
                        context, id, cachedBgColor,
                    )
                    val views = RemoteViews(
                        context.packageName, R.layout.widget_music,
                    )
                    views.setTextViewText(
                        R.id.widget_lyric,
                        snap.lyricLine.ifBlank { snap.album },
                    )
                    views.setImageViewBitmap(
                        R.id.widget_play,
                        if (snap.isPlaying) {
                            WidgetIcons.pause(palette.btnIcon)
                        } else {
                            WidgetIcons.play(palette.btnIcon)
                        },
                    )
                    views.setContentDescription(
                        R.id.widget_play, if (snap.isPlaying) "暂停" else "播放",
                    )
                    views.setImageViewBitmap(
                        R.id.widget_fav,
                        WidgetIcons.heart(
                            if (snap.isFavorite) palette.heartOn else palette.icon,
                            snap.isFavorite,
                        ),
                    )
                    views.setContentDescription(
                        R.id.widget_fav,
                        if (snap.isFavorite) "取消收藏" else "收藏",
                    )
                    manager.partiallyUpdateAppWidget(id, views)
                }
            } catch (e: Exception) { /* 没有小组件时静默 */ }
        }

        private fun updateWidgets(
            context: Context,
            manager: AppWidgetManager,
            ids: IntArray,
        ) {
            val snap = NowPlayingBridge.loadSnapshot(context)
            val coverUrl = snap?.coverUrl.orEmpty()
            val cacheHit = coverUrl.isNotBlank() && coverUrl == cachedCoverUrl
            for (id in ids) {
                val views = buildViews(
                    context, manager, id, snap,
                    cover = if (cacheHit) cachedCover else null,
                    bgColor = if (cacheHit) cachedBgColor else null,
                )
                manager.updateAppWidget(id, views)
            }
            // 封面未缓存时异步下载/读缓存，带取色背景再刷一帧
            if (!cacheHit && coverUrl.startsWith("http")) {
                Thread {
                    val bitmap = loadCoverBitmap(context, coverUrl)
                    if (bitmap != null) {
                        val bg = dominantColor(bitmap)
                        val rounded = roundedBitmap(bitmap, 36f)
                        cachedCoverUrl = coverUrl
                        cachedCover = rounded
                        cachedBgColor = bg
                        // 期间已切歌则不拿旧封面覆盖新曲
                        if (NowPlayingBridge.snapshot?.coverUrl != coverUrl) {
                            return@Thread
                        }
                        for (id in ids) {
                            val views = buildViews(
                                context, manager, id, snap, rounded, bg,
                            )
                            try {
                                manager.updateAppWidget(id, views)
                            } catch (e: Exception) { /* 小组件已移除 */ }
                        }
                        // 歌词组件共用同一封面取色，封面到手后同步它
                        LyricWidgetProvider.refreshAll(context)
                    }
                }.start()
            }
        }

        private fun buildViews(
            context: Context,
            manager: AppWidgetManager,
            widgetId: Int,
            snap: NowPlayingSnapshot?,
            cover: Bitmap?,
            bgColor: Int?,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_music)
            val palette = WidgetTheme.resolve(context, widgetId, bgColor)
            views.setInt(R.id.widget_bg, "setColorFilter", palette.bg)
            views.setInt(R.id.widget_btn_bg, "setColorFilter", palette.btnBg)
            views.setTextColor(R.id.widget_title, palette.title)
            views.setTextColor(R.id.widget_artist, palette.sub)
            views.setTextColor(R.id.widget_lyric, palette.faint)
            // 单布局适配小桌面：窄/矮时隐藏次要元素
            val (widthDp, heightDp) = WidgetTheme.sizeDp(manager, widgetId)
            val compact = widthDp < 240
            views.setViewVisibility(
                R.id.widget_prev,
                if (compact) android.view.View.GONE else android.view.View.VISIBLE,
            )
            views.setViewVisibility(
                R.id.widget_fav,
                if (widthDp < 200) android.view.View.GONE
                else android.view.View.VISIBLE,
            )
            views.setViewVisibility(
                R.id.widget_lyric,
                if (heightDp < 76 || !WidgetTheme.showExtraFor(context, widgetId)) {
                    android.view.View.GONE
                } else {
                    android.view.View.VISIBLE
                },
            )
            if (cover != null) {
                views.setImageViewBitmap(R.id.widget_cover, cover)
            } else {
                views.setImageViewBitmap(
                    R.id.widget_cover,
                    placeholderCover(snap?.title?.take(1).orEmpty()),
                )
            }
            views.setTextViewText(
                R.id.widget_title, snap?.title?.ifBlank { "Flyme Music" } ?: "Flyme Music",
            )
            views.setTextViewText(
                R.id.widget_artist,
                snap?.artist?.ifBlank { "点按打开，选一首歌" } ?: "点按打开，选一首歌",
            )
            val lyric = snap?.lyricLine.orEmpty()
            views.setTextViewText(
                R.id.widget_lyric,
                lyric.ifBlank { snap?.album.orEmpty() },
            )
            val playing = snap?.isPlaying == true
            views.setImageViewBitmap(
                R.id.widget_play,
                if (playing) WidgetIcons.pause(palette.btnIcon)
                else WidgetIcons.play(palette.btnIcon),
            )
            views.setContentDescription(
                R.id.widget_play, if (playing) "暂停" else "播放",
            )
            views.setImageViewBitmap(
                R.id.widget_prev, WidgetIcons.prev(palette.icon),
            )
            views.setImageViewBitmap(
                R.id.widget_next, WidgetIcons.next(palette.icon),
            )
            val isFavorite = snap?.isFavorite == true
            views.setImageViewBitmap(
                R.id.widget_fav,
                WidgetIcons.heart(
                    if (isFavorite) palette.heartOn else palette.icon,
                    isFavorite,
                ),
            )
            views.setContentDescription(
                R.id.widget_fav, if (isFavorite) "取消收藏" else "收藏",
            )

            val openApp = PendingIntent.getActivity(
                context, 100,
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    // 无落页请求也恒写 -1，防残留 extra 误跳页签
                    .putExtra(WidgetLaunch.EXTRA_TAB, -1),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, openApp)
            views.setOnClickPendingIntent(R.id.widget_cover, openApp)
            views.setOnClickPendingIntent(
                R.id.widget_play, broadcastIntent(context, ACTION_TOGGLE, 101),
            )
            views.setOnClickPendingIntent(
                R.id.widget_next, broadcastIntent(context, ACTION_NEXT, 102),
            )
            views.setOnClickPendingIntent(
                R.id.widget_prev, broadcastIntent(context, ACTION_PREVIOUS, 103),
            )
            views.setOnClickPendingIntent(
                R.id.widget_fav, broadcastIntent(context, ACTION_FAVORITE, 104),
            )
            return views
        }

        private fun broadcastIntent(
            context: Context,
            action: String,
            requestCode: Int,
        ): PendingIntent = PendingIntent.getBroadcast(
            context, requestCode,
            Intent(context, MusicWidgetProvider::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        /** 封面先读缓存文件，没有再下载并落缓存（小组件与通知共用）。 */
        private fun loadCoverBitmap(context: Context, coverUrl: String): Bitmap? {
            val cache = NowPlayingBridge.coverCacheFile(context, coverUrl)
            try {
                if (cache.exists() && cache.length() > 0) {
                    decodeSampled(cache.path, 360)?.let { return it }
                }
                val conn = URL(coverUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 8_000
                conn.readTimeout = 10_000
                conn.setRequestProperty("User-Agent", Http.UA)
                try {
                    if (conn.responseCode !in 200..299) return null
                    if (conn.contentLengthLong > 8L * 1024 * 1024) {
                        return null
                    }
                    conn.inputStream.use { input ->
                        val bytes = com.xthlove.flymemusic.data.BoundedIo
                            .readBytesCapped(input, 8 * 1024 * 1024)
                        cache.outputStream().use { it.write(bytes) }
                    }
                } finally {
                    conn.disconnect()
                }
                return decodeSampled(cache.path, 360)
            } catch (e: Exception) {
                return null
            }
        }

        private fun decodeSampled(path: String, targetPx: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            // 异常大图（解压炸弹）不解码，避免小组件进程 OOM
            if (bounds.outWidth > 8192 || bounds.outHeight > 8192) {
                return null
            }
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= targetPx &&
                bounds.outHeight / (sample * 2) >= targetPx
            ) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            return BitmapFactory.decodeFile(path, opts)
        }

        /** 封面主色压暗做背景，保证白字可读（与播放页取色同一套色相）。 */
        private fun dominantColor(bitmap: Bitmap): Int {
            return try {
                val hues = extractCoverHues(bitmap)
                Color.HSVToColor(
                    floatArrayOf(
                        hues.primaryHue,
                        (hues.primarySat * 0.55f).coerceIn(0.12f, 0.5f),
                        0.30f,
                    )
                )
            } catch (e: Exception) {
                Color.rgb(0x1C, 0x1C, 0x20)
            }
        }

        private fun roundedBitmap(src: Bitmap, radius: Float): Bitmap {
            val size = minOf(src.width, src.height)
            val cropped = Bitmap.createBitmap(
                src, (src.width - size) / 2, (src.height - size) / 2, size, size,
            )
            val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val path = Path().apply {
                addRoundRect(
                    RectF(0f, 0f, size.toFloat(), size.toFloat()),
                    radius, radius, Path.Direction.CW,
                )
            }
            canvas.clipPath(path)
            canvas.drawBitmap(cropped, 0f, 0f, null)
            return out
        }

        /**
         * 无封面占位：与启动图标同一枚标记（浅色空气玻璃底 + 磨砂唱片 +
         * 墨色盘标白音符 + 翡翠声波弧），按图标 108 坐标等比现画位图。
         */
        private fun placeholderCover(@Suppress("UNUSED_PARAMETER") letter: String): Bitmap {
            val size = 240
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val k = size / 108f
            fun x(v: Float) = v * k
            // 空气玻璃底（圆角，与封面圆角一致）
            paint.shader = android.graphics.LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                intArrayOf(
                    Color.rgb(0xFA, 0xFB, 0xFC), Color.rgb(0xF3, 0xF4, 0xF6),
                    Color.rgb(0xE7, 0xEC, 0xF1),
                ),
                floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP,
            )
            canvas.drawRoundRect(
                RectF(0f, 0f, size.toFloat(), size.toFloat()), 36f, 36f, paint,
            )
            paint.shader = null
            // 薄荷光晕（右上，极淡）
            paint.color = Color.argb(0x33, 0x2F, 0xBF, 0x8F)
            canvas.drawCircle(x(96f), x(10f), x(34f), paint)
            // 柔影 + 磨砂盘面
            paint.color = Color.argb(0x24, 0x11, 0x11, 0x14)
            canvas.drawCircle(x(54f), x(56.4f), x(30f), paint)
            paint.shader = android.graphics.LinearGradient(
                0f, x(24.5f), 0f, x(83.5f),
                Color.WHITE, Color.rgb(0xD9, 0xE5, 0xE6),
                android.graphics.Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(x(54f), x(54f), x(29.5f), paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.color = Color.argb(0x2E, 0x11, 0x11, 0x14)
            paint.strokeWidth = x(0.8f)
            canvas.drawCircle(x(54f), x(54f), x(29.5f), paint)
            // 盘纹
            paint.color = Color.argb(0x26, 0x11, 0x11, 0x14)
            paint.strokeWidth = x(0.55f)
            canvas.drawCircle(x(54f), x(54f), x(23.6f), paint)
            // 翡翠声波弧
            paint.color = Color.rgb(0x0E, 0x9A, 0x66)
            paint.strokeWidth = x(2.3f)
            paint.strokeCap = Paint.Cap.ROUND
            canvas.drawArc(
                RectF(x(54f - 22.1f), x(54f - 22.1f), x(54f + 22.1f), x(54f + 22.1f)),
                -52f, 80f, false, paint,
            )
            paint.style = Paint.Style.FILL
            // 墨色盘标
            paint.shader = android.graphics.LinearGradient(
                0f, x(41.4f), 0f, x(66.6f),
                Color.rgb(0x38, 0x38, 0x42), Color.rgb(0x0F, 0x0F, 0x13),
                android.graphics.Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(x(54f), x(54f), x(12.6f), paint)
            paint.shader = null
            // 白音符：符头（微倾）+ 符干 + 符尾
            paint.color = Color.WHITE
            canvas.save()
            canvas.rotate(-18f, x(50f), x(59.8f))
            canvas.drawOval(
                RectF(x(45.3f), x(56.2f), x(54.7f), x(63.4f)), paint,
            )
            canvas.restore()
            canvas.drawRect(RectF(x(54.2f), x(43.4f), x(56.8f), x(60.7f)), paint)
            val flag = Path().apply {
                moveTo(x(56.8f), x(43.4f))
                cubicTo(x(59.5f), x(44.2f), x(61.4f), x(45.2f), x(62.1f), x(45.6f))
                cubicTo(x(61.9f), x(47.8f), x(61.8f), x(49.6f), x(61.7f), x(50.8f))
                cubicTo(x(60.2f), x(49.6f), x(58.4f), x(48.7f), x(56.8f), x(48.2f))
                close()
            }
            canvas.drawPath(flag, paint)
            return bmp
        }

        /** 已缓存的封面取色（歌词组件共用，避免重复下载/取色）。 */
        internal fun cachedCoverBg(coverUrl: String): Int? =
            if (coverUrl.isNotBlank() && coverUrl == cachedCoverUrl) {
                cachedBgColor
            } else {
                null
            }

        // 按钮图标统一走 WidgetIcons（颜色参数化，深浅两套）
        internal fun playIcon(color: Int): Bitmap = WidgetIcons.play(color)
        internal fun pauseIcon(color: Int): Bitmap = WidgetIcons.pause(color)
        internal fun nextIcon(color: Int): Bitmap = WidgetIcons.next(color)
        internal fun prevIcon(color: Int): Bitmap = WidgetIcons.prev(color)
    }
}
