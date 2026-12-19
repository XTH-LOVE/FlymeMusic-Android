package com.xthlove.flymemusic.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.xthlove.flymemusic.data.Store

/**
 * 桌面小组件配色：跟随深浅色 + 每组件可配置。
 *
 * 旧版三组件恒深色（歌单组件甚至白底深字、与深色桌面完全脱节）。
 * 现在默认 AUTO：深色模式用封面主色压暗底 + 白字，浅色模式用
 * 同色相的浅 tint 底 + 墨字——封面取色身份保留，深浅都跟得上。
 * 深浅判定：App 内显式选了深/浅就跟 App，选「跟随系统」才看
 * 系统 uiMode（用户在 App 里强制深色时，桌面组件不该还是浅的）。
 * 配置页可逐组件改成固定浅色/深色/封面深色（旧版观感）。
 */
object WidgetTheme {

    enum class Mode(val id: String, val label: String) {
        AUTO("auto", "自动跟随深浅色"),
        LIGHT("light", "固定浅色"),
        DARK("dark", "固定深色"),
        COVER("cover", "封面深色（经典）"),
        ;

        companion object {
            fun fromId(id: String?): Mode =
                entries.firstOrNull { it.id == id } ?: AUTO
        }
    }

    data class Palette(
        val dark: Boolean,
        val bg: Int,
        val title: Int,
        val sub: Int,
        val faint: Int,
        /** 播放钮圆底 / 钮内图标色。 */
        val btnBg: Int,
        val btnIcon: Int,
        /** 上一首/下一首/未收藏心形色。 */
        val icon: Int,
        val heartOn: Int,
    )

    private const val PREFS = "flyme_widget_config"

    fun modeFor(context: Context, widgetId: Int): Mode {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Mode.fromId(prefs.getString("mode_$widgetId", null))
    }

    fun setMode(context: Context, widgetId: Int, mode: Mode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("mode_$widgetId", mode.id).apply()
    }

    /** 附加行开关：音乐组件=歌词行，歌词组件=上一句/下一句。 */
    fun showExtraFor(context: Context, widgetId: Int): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getBoolean("extra_$widgetId", true)
    }

    fun setShowExtra(context: Context, widgetId: Int, show: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("extra_$widgetId", show).apply()
    }

    fun clearConfig(context: Context, widgetIds: IntArray) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        for (id in widgetIds) {
            editor.remove("mode_$id").remove("extra_$id")
        }
        editor.apply()
    }

    /** 当前是否深色（App 显式设置优先于系统）。 */
    fun isDark(context: Context): Boolean {
        val appMode = try {
            Store.get(context).darkMode
        } catch (e: Exception) {
            "system"
        }
        return when (appMode) {
            "dark" -> true
            "light" -> false
            else -> (context.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
    }

    // publish 每 500ms 问一次签名，缓存 2 秒避免反复读设置
    @Volatile private var cachedSig = ""
    @Volatile private var cachedSigAt = 0L

    /** 深浅色签名：变化时桥会全量刷组件配色。 */
    fun signature(context: Context): String {
        val now = System.currentTimeMillis()
        if (now - cachedSigAt < 2_000 && cachedSig.isNotEmpty()) return cachedSig
        val sig = if (isDark(context)) "dark" else "light"
        cachedSig = sig
        cachedSigAt = now
        return sig
    }

    /**
     * 解析某组件的配色。[coverDarkColor] 是封面主色压暗后的颜色
     * （音乐/歌词组件传，歌单组件传 null 走中性底）。
     */
    fun resolve(
        context: Context,
        widgetId: Int,
        coverDarkColor: Int?,
    ): Palette {
        val mode = modeFor(context, widgetId)
        val dark = when (mode) {
            Mode.LIGHT -> false
            Mode.DARK, Mode.COVER -> true
            Mode.AUTO -> isDark(context)
        }
        val useCover = coverDarkColor != null && mode != Mode.LIGHT &&
            mode != Mode.DARK
        val bg = when {
            useCover && dark -> coverDarkColor!!
            useCover && !dark -> lightTintOf(coverDarkColor!!)
            dark -> Color.rgb(0x1C, 0x1C, 0x20)
            else -> Color.rgb(0xF3, 0xF4, 0xF6)
        }
        return if (dark) {
            Palette(
                dark = true,
                bg = bg,
                title = Color.WHITE,
                sub = Color.argb(0xCC, 0xFF, 0xFF, 0xFF),
                faint = Color.argb(0x99, 0xFF, 0xFF, 0xFF),
                btnBg = Color.WHITE,
                btnIcon = Color.rgb(0x11, 0x11, 0x14),
                icon = Color.WHITE,
                heartOn = Color.rgb(0xFF, 0x5C, 0x7A),
            )
        } else {
            Palette(
                dark = false,
                bg = bg,
                title = Color.rgb(0x11, 0x11, 0x14),
                sub = Color.rgb(0x4A, 0x4A, 0x52),
                faint = Color.rgb(0x7A, 0x7A, 0x84),
                btnBg = Color.rgb(0x11, 0x11, 0x14),
                btnIcon = Color.WHITE,
                icon = Color.rgb(0x11, 0x11, 0x14),
                heartOn = Color.rgb(0xE5, 0x48, 0x6D),
            )
        }
    }

    /** 深色封面色 → 同色相浅 tint（浅色模式背景）。 */
    private fun lightTintOf(darkColor: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(darkColor, hsv)
        return Color.HSVToColor(
            floatArrayOf(
                hsv[0],
                (hsv[1] * 0.45f).coerceIn(0.05f, 0.28f),
                0.95f,
            ),
        )
    }

    /** 组件当前占位尺寸（dp）：单布局按此隐藏次要元素适配小桌面。 */
    fun sizeDp(
        manager: AppWidgetManager,
        widgetId: Int,
    ): Pair<Int, Int> {
        return try {
            val options = manager.getAppWidgetOptions(widgetId)
            val w = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 280)
            val h = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
            w to h
        } catch (e: Exception) {
            280 to 110
        }
    }
}

/**
 * 小组件按钮图标（Canvas 位图，颜色参数化）。
 * RemoteViews 里矢量图在各桌面启动器兼容性不一，位图最稳；
 * 深浅两套颜色各缓存一份，不重复绘制。
 */
object WidgetIcons {
    private val cache = HashMap<String, Bitmap>()

    private fun icon(key: String, draw: (Canvas, Paint) -> Unit): Bitmap =
        synchronized(cache) {
            cache.getOrPut(key) {
                val size = 144
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                draw(Canvas(bmp), paint)
                bmp
            }
        }

    fun play(color: Int): Bitmap = icon("play-$color") { canvas, paint ->
        paint.color = color
        val path = Path().apply {
            moveTo(52f, 36f); lineTo(52f, 108f); lineTo(112f, 72f); close()
        }
        canvas.drawPath(path, paint)
    }

    fun pause(color: Int): Bitmap = icon("pause-$color") { canvas, paint ->
        paint.color = color
        canvas.drawRoundRect(RectF(44f, 36f, 64f, 108f), 6f, 6f, paint)
        canvas.drawRoundRect(RectF(80f, 36f, 100f, 108f), 6f, 6f, paint)
    }

    fun next(color: Int): Bitmap = icon("next-$color") { canvas, paint ->
        paint.color = color
        val path = Path().apply {
            moveTo(36f, 40f); lineTo(36f, 104f); lineTo(92f, 72f); close()
        }
        canvas.drawPath(path, paint)
        canvas.drawRoundRect(RectF(98f, 40f, 112f, 104f), 5f, 5f, paint)
    }

    fun prev(color: Int): Bitmap = icon("prev-$color") { canvas, paint ->
        paint.color = color
        val path = Path().apply {
            moveTo(108f, 40f); lineTo(108f, 104f); lineTo(52f, 72f); close()
        }
        canvas.drawPath(path, paint)
        canvas.drawRoundRect(RectF(32f, 40f, 46f, 104f), 5f, 5f, paint)
    }

    fun heart(color: Int, filled: Boolean): Bitmap =
        icon("heart-$color-$filled") { canvas, paint ->
            paint.color = color
            if (!filled) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 9f
                paint.strokeJoin = Paint.Join.ROUND
            }
            val path = Path().apply {
                // 144 画布内的心形（两瓣 + 下尖）
                moveTo(72f, 122f)
                cubicTo(30f, 92f, 20f, 68f, 20f, 50f)
                cubicTo(20f, 32f, 34f, 20f, 50f, 20f)
                cubicTo(62f, 20f, 70f, 27f, 72f, 34f)
                cubicTo(74f, 27f, 82f, 20f, 94f, 20f)
                cubicTo(110f, 20f, 124f, 32f, 124f, 50f)
                cubicTo(124f, 68f, 114f, 92f, 72f, 122f)
                close()
            }
            canvas.drawPath(path, paint)
        }
}
