package com.xthlove.flymemusic.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import coil.Coil
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.PlaylistIO
import com.xthlove.flymemusic.data.Stats
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.UserPlaylist
import com.xthlove.flymemusic.data.TogetherDeepLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * 分享卡片：歌词海报 + 听歌报告长图，Canvas 直接绘制 Bitmap
 * （1080px 宽，取当前封面调色盘渐变），预览后保存到相册
 * （MediaStore，Android 10+ 免权限）或经 FileProvider 系统分享。
 * 所有数字来自真实播放记录（Stats/computeListeningProfile 同口径），
 * 无数据时不生成假报告。
 */

// ---------------- 通用绘制工具 ----------------

private fun hsvColor(hue: Float, sat: Float, value: Float, alpha: Int = 255): Int {
    val c = android.graphics.Color.HSVToColor(
        floatArrayOf(((hue % 360f) + 360f) % 360f, sat.coerceIn(0f, 1f), value.coerceIn(0f, 1f))
    )
    return android.graphics.Color.argb(
        alpha,
        android.graphics.Color.red(c),
        android.graphics.Color.green(c),
        android.graphics.Color.blue(c),
    )
}

private fun hueOf(color: Color): Float {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(color.toArgb(), hsv)
    return hsv[0]
}

/** 海报/报告共用深色取色底：主色渐变 + 辅/点缀光晕，海报可比界面更浓一点。 */
private fun drawPaletteBackdrop(canvas: Canvas, w: Int, h: Int, palette: CoverPalette) {
    val sat = (palette.sat + 0.24f).coerceIn(0.30f, 0.60f)
    val accentHue = hueOf(palette.accent)
    val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f, 0f, w * 0.35f, h.toFloat(),
            intArrayOf(
                hsvColor(palette.hue, sat, 0.34f),
                hsvColor(palette.hue, sat * 0.92f, 0.19f),
                hsvColor(accentHue, sat * 0.80f, 0.10f),
            ),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
    // 两团柔光（左上主色 / 右下点缀），低透明度不抢文字
    fun glow(cx: Float, cy: Float, r: Float, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy, r,
                intArrayOf(color, android.graphics.Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, r, p)
    }
    glow(w * 0.08f, h * 0.04f, w * 0.85f, hsvColor(palette.hue, sat, 0.62f, 64))
    glow(w * 0.96f, h * 0.92f, w * 0.80f, hsvColor(accentHue, sat, 0.55f, 52))
}

private fun textPaint(
    sizePx: Float, color: Int, bold: Boolean = false,
    align: Paint.Align = Paint.Align.LEFT, mono: Boolean = false,
): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = sizePx
    this.color = color
    textAlign = align
    typeface = when {
        mono && bold -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        mono -> Typeface.MONOSPACE
        bold -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        else -> Typeface.DEFAULT
    }
}

// ---------------- 分享图模板 ----------------

/**
 * 分享图模板（歌词海报 / 听歌报告 / 足迹卡共用一套）：
 * 只借编辑排版的大字留白语言，不抄任何现成版式；空气底与墨色
 * 与 App 定稿一致。模板只换底/墨/强调与排版密度，数据口径不变。
 */
enum class ShareTemplate(val label: String, val hint: String) {
    PALETTE("取色深底", "封面取色渐变底，白字"),
    EDITORIAL("大字留白", "空气底 #F3F4F6，墨色大字，留白拉开层级"),
    DOT("黑白点阵", "纯黑底 + Canvas 点阵纹理，红只出现一处"),
    RECEIPT("小票", "纸面等宽字 + 虚线 + 条码，收据形态"),
}

/** 模板墨色组：主字/次字/弱字/强调/卡面/卡描边/条轨道。 */
internal data class ShareInk(
    val main: Int, val sub: Int, val faint: Int, val accent: Int,
    val card: Int, val cardStroke: Int, val track: Int,
)

internal fun shareInk(template: ShareTemplate, palette: CoverPalette?): ShareInk =
    when (template) {
        ShareTemplate.PALETTE -> ShareInk(
            main = android.graphics.Color.WHITE,
            sub = android.graphics.Color.argb(185, 255, 255, 255),
            faint = android.graphics.Color.argb(130, 255, 255, 255),
            accent = hsvColor(
                palette?.let { hueOf(it.accent) } ?: 32f, 0.55f, 0.80f,
            ),
            card = android.graphics.Color.argb(28, 255, 255, 255),
            cardStroke = android.graphics.Color.argb(46, 255, 255, 255),
            track = android.graphics.Color.argb(40, 255, 255, 255),
        )
        ShareTemplate.EDITORIAL -> ShareInk(
            main = 0xFF111114.toInt(), sub = 0xFF63636A.toInt(),
            faint = 0xFF6E6E76.toInt(), accent = 0xFF0C7A52.toInt(),
            card = 0xFFFFFFFF.toInt(),
            cardStroke = android.graphics.Color.argb(26, 17, 17, 20),
            track = 0xFFECECF0.toInt(),
        )
        ShareTemplate.DOT -> ShareInk(
            main = android.graphics.Color.WHITE,
            sub = android.graphics.Color.argb(190, 255, 255, 255),
            faint = android.graphics.Color.argb(140, 255, 255, 255),
            accent = 0xFFFF3B30.toInt(),
            card = android.graphics.Color.argb(22, 255, 255, 255),
            cardStroke = android.graphics.Color.argb(64, 255, 255, 255),
            track = android.graphics.Color.argb(48, 255, 255, 255),
        )
        ShareTemplate.RECEIPT -> ShareInk(
            main = 0xFF1C1B18.toInt(), sub = 0xFF6E6A5E.toInt(),
            faint = 0xFF8A8578.toInt(), accent = 0xFF1C1B18.toInt(),
            card = 0xFFFFFDF8.toInt(),
            cardStroke = android.graphics.Color.argb(36, 28, 27, 24),
            track = 0xFFECE5D8.toInt(),
        )
    }

/**
 * 点阵纹理（Canvas 自实现，无素材）：规则网格圆点，透明度与半径
 * 随到右上/左下两个聚点的距离衰减，中部留空给文字——点阵是
 * 底纹秩序，不是满屏噪点。黑白点阵主题分享图专用。
 */
internal fun drawDotTexture(
    canvas: Canvas, w: Int, h: Int, colorArgb: Int,
    spacing: Float = 36f, maxRadius: Float = 3.4f,
) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val baseA = android.graphics.Color.alpha(colorArgb)
    val r = android.graphics.Color.red(colorArgb)
    val g = android.graphics.Color.green(colorArgb)
    val b = android.graphics.Color.blue(colorArgb)
    val diag = kotlin.math.hypot(w.toFloat(), h.toFloat()).coerceAtLeast(1f)
    var row = 0
    var y = spacing / 2f
    while (y < h) {
        // 奇偶行错半格，点阵更像印刷网点而非棋盘
        var x = spacing / 2f + if (row % 2 == 1) spacing / 2f else 0f
        while (x < w) {
            val dTop = kotlin.math.hypot(w - x, y) / diag
            val dBottom = kotlin.math.hypot(x, h - y) / diag
            val fall = (1f - minOf(dTop, dBottom) * 1.55f).coerceIn(0f, 1f)
            if (fall > 0.04f) {
                paint.color = android.graphics.Color.argb(
                    (baseA * fall * fall).toInt().coerceIn(0, 255), r, g, b,
                )
                canvas.drawCircle(x, y, maxRadius * (0.45f + 0.55f * fall), paint)
            }
            x += spacing
        }
        y += spacing
        row++
    }
}

/** 小票虚线分隔（Canvas 自绘）。 */
internal fun drawReceiptDash(
    canvas: Canvas, left: Float, right: Float, y: Float, color: Int,
) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; strokeWidth = 2.5f
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(10f, 8f), 0f)
    }
    canvas.drawLine(left, y, right, y, paint)
}

/** 小票条码：由文本哈希决定粗细，同数据同条码，纯装饰可复现。 */
internal fun drawReceiptBarcode(
    canvas: Canvas, left: Float, right: Float, top: Float,
    height: Float, seedText: String, color: Int,
) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    var seed = seedText.hashCode()
    var x = left
    while (x < right - 6f) {
        seed = seed * 1103515245 + 12345
        val bw = 2.5f + ((seed ushr 16) and 3) * 2.4f
        if (((seed ushr 20) and 1) == 0) {
            canvas.drawRect(x, top, minOf(x + bw, right), top + height, paint)
        }
        x += bw + 3.6f
    }
}

/** 按模板铺底：取色渐变 / 空气底 / 纯黑+点阵 / 纸面。 */
internal fun drawShareBackdrop(
    canvas: Canvas, w: Int, h: Int,
    palette: CoverPalette?, template: ShareTemplate,
) {
    when (template) {
        ShareTemplate.PALETTE -> if (palette != null) {
            drawPaletteBackdrop(canvas, w, h, palette)
        } else {
            // 无封面取色（足迹卡）：墨绿深底，同语言不编造封面色
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, w * 0.35f, h.toFloat(),
                    intArrayOf(
                        hsvColor(165f, 0.38f, 0.30f),
                        hsvColor(165f, 0.35f, 0.17f),
                        hsvColor(205f, 0.30f, 0.10f),
                    ),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
        }
        ShareTemplate.EDITORIAL -> canvas.drawColor(0xFFF3F4F6.toInt())
        ShareTemplate.DOT -> {
            canvas.drawColor(android.graphics.Color.BLACK)
            drawDotTexture(
                canvas, w, h,
                android.graphics.Color.argb(150, 255, 255, 255),
            )
        }
        ShareTemplate.RECEIPT -> canvas.drawColor(0xFFF7F3EC.toInt())
    }
}

/** 居中多行文本（自动换行），返回绘制高度。 */
private fun drawCenteredText(
    canvas: Canvas, text: String, centerX: Float, top: Float,
    widthPx: Int, paint: TextPaint, lineSpacing: Float = 1.22f,
    maxLines: Int = 4,
): Float {
    if (text.isBlank()) return 0f
    val layout = StaticLayout.Builder
        .obtain(text, 0, text.length, paint, widthPx)
        .setAlignment(Layout.Alignment.ALIGN_CENTER)
        .setLineSpacing(0f, lineSpacing)
        .setMaxLines(maxLines)
        .setEllipsize(android.text.TextUtils.TruncateAt.END)
        .build()
    canvas.save()
    canvas.translate(centerX - widthPx / 2f, top)
    layout.draw(canvas)
    canvas.restore()
    return layout.height.toFloat()
}

/** 单行文本（超宽省略），baseline 绘制。 */
private fun drawEllipsized(
    canvas: Canvas, text: String, x: Float, baseline: Float,
    maxWidth: Float, paint: TextPaint,
) {
    val shown = android.text.TextUtils.ellipsize(
        text, paint, maxWidth, android.text.TextUtils.TruncateAt.END,
    ).toString()
    canvas.drawText(shown, x, baseline, paint)
}

private fun roundRectPath(rect: RectF, radius: Float): Path =
    Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }

/** 封面图居中裁剪填入圆角矩形；无图时画取色渐变 + 首字。 */
private fun drawCover(
    canvas: Canvas, bitmap: Bitmap?, rect: RectF,
    palette: CoverPalette, fallbackText: String,
) {
    val radius = 44f
    // 投影
    val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb(90, 0, 0, 0)
        maskFilter = android.graphics.BlurMaskFilter(36f, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    canvas.drawRoundRect(
        RectF(rect.left, rect.top + 18f, rect.right, rect.bottom + 18f),
        radius, radius, shadow,
    )
    canvas.save()
    canvas.clipPath(roundRectPath(rect, radius))
    if (bitmap != null && !bitmap.isRecycled) {
        val scale = max(rect.width() / bitmap.width, rect.height() / bitmap.height)
        val dw = bitmap.width * scale
        val dh = bitmap.height * scale
        val dst = RectF(
            rect.centerX() - dw / 2f, rect.centerY() - dh / 2f,
            rect.centerX() + dw / 2f, rect.centerY() + dh / 2f,
        )
        canvas.drawBitmap(bitmap, null, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    } else {
        val sat = (palette.sat + 0.20f).coerceIn(0.28f, 0.55f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                hsvColor(palette.hue, sat, 0.55f),
                hsvColor(hueOf(palette.accent), sat, 0.38f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(rect, p)
        val tp = textPaint(rect.height() * 0.34f, android.graphics.Color.WHITE, bold = true,
            align = Paint.Align.CENTER)
        val fm = tp.fontMetrics
        canvas.drawText(
            fallbackText.take(1).ifBlank { "♪" },
            rect.centerX(), rect.centerY() - (fm.ascent + fm.descent) / 2f, tp,
        )
    }
    canvas.restore()
    // 细描边
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = android.graphics.Color.argb(70, 255, 255, 255)
    }
    canvas.drawRoundRect(rect, radius, radius, stroke)
}

// ---------------- 歌词海报 ----------------

/**
 * 歌词海报 1080×1440：封面 + 选中歌词句（+翻译）+ 歌名/歌手。
 * [cover] 为已加载的封面位图（可空，走取色占位）。
 * [template] 只换底/墨/排版密度（大字留白左对齐放大歌词、
 * 黑白点阵纯黑点纹、小票纸面等宽+条码），文案口径不变。
 */
fun renderLyricPoster(
    track: Track, line: LyricLine?, cover: Bitmap?, palette: CoverPalette,
    template: ShareTemplate = ShareTemplate.PALETTE,
): Bitmap {
    val w = 1080
    val h = 1440
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawShareBackdrop(canvas, w, h, palette, template)
    val ink = shareInk(template, palette)
    val mono = template == ShareTemplate.RECEIPT || template == ShareTemplate.DOT
    val editorial = template == ShareTemplate.EDITORIAL
    val dateText = SimpleDateFormat("yyyy.MM.dd", Locale.CHINA).format(Date())
    val lyricText = line?.text?.ifBlank { null } ?: track.name
    val sub = listOf(track.artistText, track.album)
        .filter { it.isNotBlank() }.joinToString(" · ")

    // 顶部小字：品牌 + 日期（kicker 拉开，弱字退后）
    canvas.drawText(
        "Flyme Music", 72f, 104f,
        textPaint(34f, ink.sub, bold = true, mono = mono),
    )
    canvas.drawText(
        dateText, w - 72f, 104f,
        textPaint(32f, ink.faint, align = Paint.Align.RIGHT, mono = mono),
    )
    if (template == ShareTemplate.RECEIPT) {
        drawReceiptDash(canvas, 72f, w - 72f, 140f, ink.faint)
    }
    if (template == ShareTemplate.DOT) {
        // 红只出现一处：品牌下短线
        val red = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink.accent; strokeWidth = 6f; strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(72f, 132f, 144f, 132f, red)
    }

    if (editorial) {
        // 大字留白：小封面靠左，歌词作主角放大左对齐，底部落款左对齐
        val coverSize = 340f
        drawCover(
            canvas, cover,
            RectF(72f, 180f, 72f + coverSize, 180f + coverSize),
            palette, track.name,
        )
        drawEllipsized(
            canvas, track.name, 72f + coverSize + 44f, 180f + 84f,
            w - 72f - coverSize - 44f - 72f,
            textPaint(52f, ink.main, bold = true),
        )
        drawEllipsized(
            canvas, sub, 72f + coverSize + 44f, 180f + 146f,
            w - 72f - coverSize - 44f - 72f, textPaint(36f, ink.sub),
        )
        val lyricSize = when {
            lyricText.length > 42 -> 62f
            lyricText.length > 26 -> 74f
            else -> 88f
        }
        var y = 180f + coverSize + 110f
        y += drawLeftText(
            canvas, lyricText, 72f, y, w - 144,
            textPaint(lyricSize, ink.main, bold = true),
            lineSpacing = 1.30f, maxLines = 5,
        )
        if (!line?.translation.isNullOrBlank() && y < h - 300f) {
            y += 30f
            drawLeftText(
                canvas, line!!.translation, 72f, y, w - 144,
                textPaint(38f, ink.sub), lineSpacing = 1.30f, maxLines = 3,
            )
        }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink.accent; strokeWidth = 5f; strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(72f, h - 190f, 144f, h - 190f, linePaint)
        canvas.drawText(
            "正在听 · ${track.sourceLabel}", 72f, h - 110f,
            textPaint(32f, ink.faint),
        )
        return bmp
    }

    // 封面（小票/点阵收一档，给虚线/点纹与落款留气）
    val coverSize = when (template) {
        ShareTemplate.RECEIPT -> 440f
        ShareTemplate.DOT -> 540f
        else -> 620f
    }
    val coverTop = if (template == ShareTemplate.RECEIPT) 196f else 168f
    drawCover(
        canvas, cover,
        RectF(
            (w - coverSize) / 2f, coverTop,
            (w + coverSize) / 2f, coverTop + coverSize,
        ),
        palette, track.name,
    )

    // 歌词句（大字居中，最多 3 行；长句自动降字号）
    var y = coverTop + coverSize + 84f
    val lyricSize = when {
        lyricText.length > 42 -> 50f
        lyricText.length > 26 -> 58f
        else -> 66f
    }
    y += drawCenteredText(
        canvas, lyricText, w / 2f, y, w - 160,
        textPaint(lyricSize, ink.main, bold = true, mono = mono),
        lineSpacing = 1.28f, maxLines = 3,
    )
    if (!line?.translation.isNullOrBlank() && y < h - 400f) {
        y += 22f
        y += drawCenteredText(
            canvas, line!!.translation, w / 2f, y, w - 200,
            textPaint(38f, ink.sub, mono = mono),
            lineSpacing = 1.25f, maxLines = 2,
        )
    }

    // 底部信息区固定排版（歌词长短不影响落款位置）
    if (template == ShareTemplate.RECEIPT) {
        drawReceiptDash(canvas, 72f, w - 72f, h - 300f, ink.faint)
    } else if (template != ShareTemplate.DOT) {
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink.accent; strokeWidth = 5f; strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w / 2f - 36f, h - 252f, w / 2f + 36f, h - 252f, linePaint)
    }
    val nameTop = if (template == ShareTemplate.RECEIPT) h - 268f else h - 222f
    drawCenteredText(
        canvas, track.name, w / 2f, nameTop, w - 160,
        textPaint(46f, ink.main, bold = true, mono = mono), maxLines = 1,
    )
    drawCenteredText(
        canvas, sub, w / 2f, nameTop + 64f, w - 160,
        textPaint(36f, ink.sub, mono = mono), maxLines = 1,
    )
    if (template == ShareTemplate.RECEIPT) {
        drawReceiptBarcode(
            canvas, w / 2f - 220f, w / 2f + 220f, h - 128f, 56f,
            track.name + sub + dateText, ink.main,
        )
    } else {
        drawCenteredText(
            canvas, "正在听 · ${track.sourceLabel}", w / 2f, h - 96f, w - 160,
            textPaint(30f, ink.faint, mono = mono), maxLines = 1,
        )
    }
    return bmp
}

/** 左对齐多行文本（大字留白模板用），返回绘制高度。 */
private fun drawLeftText(
    canvas: Canvas, text: String, x: Float, top: Float,
    widthPx: Int, paint: TextPaint, lineSpacing: Float = 1.30f,
    maxLines: Int = 5,
): Float {
    if (text.isBlank()) return 0f
    val layout = StaticLayout.Builder
        .obtain(text, 0, text.length, paint, widthPx)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(0f, lineSpacing)
        .setMaxLines(maxLines)
        .setEllipsize(android.text.TextUtils.TruncateAt.END)
        .build()
    canvas.save()
    canvas.translate(x, top)
    layout.draw(canvas)
    canvas.restore()
    return layout.height.toFloat()
}

// ---------------- 听歌报告长图 ----------------

/**
 * 听歌报告长图 1080×(动态高)：年度累计、关键数字、最常回放、
 * 常听歌手、最近 7 天、时段分布。全部真实统计，无记录返回 null。
 */
fun renderListeningReport(
    events: List<PlayEvent>, favoritesCount: Int, palette: CoverPalette,
    template: ShareTemplate = ShareTemplate.PALETTE,
): Bitmap? {
    if (events.isEmpty()) return null
    val year = Calendar.getInstance().get(Calendar.YEAR)
    val yearEvents = Stats.yearEvents(events)
    val reportEvents = if (yearEvents.isNotEmpty()) yearEvents else events
    // 与年度人格长图共用 Stats.reportData 数据底座，口径一处维护
    val report = Stats.reportData(reportEvents, 5)
    val yearMs = report.totalMs
    val profile = computeListeningProfile(reportEvents)
    val topSongs = report.topSongs.map { it.event to it.count }
    val topArtists = report.topArtists.map { it.name to it.count }
    val daily = Stats.dailyMs(events, 7)

    val w = 1080
    val margin = 72f
    val contentW = w - margin * 2
    // 高度按板块累加（与下方绘制步进一致）
    var h = 0f
    h += 150f            // 顶栏
    h += 300f            // 年度累计大数字
    h += 210f            // 三个数字块
    if (topSongs.isNotEmpty()) h += 96f + topSongs.size * 104f + 40f
    if (topArtists.isNotEmpty()) h += 96f + topArtists.size * 88f + 40f
    h += 96f + 330f + 40f  // 最近 7 天柱状
    h += 96f + 4 * 76f + 40f // 时段分布
    h += 150f            // 落款
    val bmp = Bitmap.createBitmap(w, h.toInt(), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawShareBackdrop(canvas, w, h.toInt(), palette, template)

    // 模板墨色组：变量名沿用 white* 保下方绘制代码不动，
    // 大字留白=空气底墨字、点阵=纯黑白字红一处、小票=纸面墨字
    val ink = shareInk(template, palette)
    val white = ink.main
    val white70 = ink.sub
    val white45 = ink.faint
    val accent = ink.accent
    val mono = template == ShareTemplate.RECEIPT ||
        template == ShareTemplate.DOT
    val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink.card }
    val cardStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f
        color = ink.cardStroke
    }
    fun card(top: Float, height: Float) {
        val r = RectF(margin, top, w - margin, top + height)
        canvas.drawRoundRect(r, 36f, 36f, cardPaint)
        canvas.drawRoundRect(r, 36f, 36f, cardStroke)
    }
    fun sectionTitle(text: String, top: Float) {
        canvas.drawText(text, margin + 4f, top + 52f, textPaint(40f, white, bold = true, mono = mono))
    }

    var y = 0f
    // 顶栏
    val dateText = SimpleDateFormat("yyyy.MM.dd", Locale.CHINA).format(Date())
    canvas.drawText("Flyme Music", margin, y + 104f, textPaint(34f, white70, bold = true))
    canvas.drawText(
        dateText, w - margin, y + 104f,
        textPaint(32f, white45, align = Paint.Align.RIGHT),
    )
    y += 150f

    // 年度累计
    canvas.drawText(
        if (yearEvents.isNotEmpty()) "$year 年累计聆听" else "累计聆听",
        margin, y + 56f, textPaint(40f, white70),
    )
    val hoursPaint = textPaint(168f, white, bold = true, mono = mono)
    val hoursText = Stats.hoursText(yearMs)
    canvas.drawText(hoursText, margin - 6f, y + 232f, hoursPaint)
    val hoursW = hoursPaint.measureText(hoursText)
    canvas.drawText("小时", margin + hoursW + 22f, y + 232f, textPaint(52f, white, bold = true))
    canvas.drawText(
        "共播放 ${reportEvents.size} 次 · 收藏 $favoritesCount 首",
        margin, y + 292f, textPaint(36f, white70),
    )
    y += 300f

    // 三个数字块
    val tiles = listOf(
        "歌曲" to "${report.distinctSongs} 首",
        "歌手" to "${report.distinctArtists} 位",
        "活跃" to "${report.activeDays} 天",
    )
    val gap = 24f
    val tileW = (contentW - gap * 2) / 3f
    tiles.forEachIndexed { i, (label, value) ->
        val left = margin + i * (tileW + gap)
        val r = RectF(left, y + 24f, left + tileW, y + 24f + 162f)
        canvas.drawRoundRect(r, 32f, 32f, cardPaint)
        canvas.drawRoundRect(r, 32f, 32f, cardStroke)
        canvas.drawText(label, left + 32f, y + 24f + 62f, textPaint(34f, white70))
        canvas.drawText(value, left + 32f, y + 24f + 128f, textPaint(52f, white, bold = true))
    }
    y += 210f

    // 最常回放
    if (topSongs.isNotEmpty()) {
        sectionTitle("最常回放", y)
        y += 96f
        card(y, topSongs.size * 104f)
        topSongs.forEachIndexed { i, (e, count) ->
            val rowTop = y + i * 104f
            canvas.drawText(
                "${i + 1}", margin + 36f, rowTop + 68f,
                textPaint(42f, if (i == 0) accent else white45, bold = true),
            )
            drawEllipsized(
                canvas, e.name, margin + 104f, rowTop + 52f,
                contentW - 104f - 150f, textPaint(40f, white, bold = true),
            )
            drawEllipsized(
                canvas, e.artist, margin + 104f, rowTop + 92f,
                contentW - 104f - 150f, textPaint(32f, white70),
            )
            canvas.drawText(
                "$count 次", w - margin - 36f, rowTop + 68f,
                textPaint(36f, white70, align = Paint.Align.RIGHT),
            )
        }
        y += topSongs.size * 104f + 40f
    }

    // 常听歌手（横向条）
    if (topArtists.isNotEmpty()) {
        sectionTitle("常听歌手", y)
        y += 96f
        card(y, topArtists.size * 88f)
        val maxCount = topArtists.maxOf { it.second }.coerceAtLeast(1)
        topArtists.forEachIndexed { i, (artist, count) ->
            val rowTop = y + i * 88f
            drawEllipsized(
                canvas, artist, margin + 36f, rowTop + 58f,
                300f, textPaint(38f, white, bold = i == 0),
            )
            val barLeft = margin + 360f
            val barRight = w - margin - 150f
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ink.track
            }
            canvas.drawRoundRect(
                RectF(barLeft, rowTop + 34f, barRight, rowTop + 58f), 12f, 12f, barPaint,
            )
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                if (template == ShareTemplate.PALETTE) {
                    shader = LinearGradient(
                        barLeft, 0f, barRight, 0f,
                        hsvColor(palette.hue, 0.50f, 0.78f), accent,
                        Shader.TileMode.CLAMP,
                    )
                } else {
                    // 点阵红只留「今天」一处，歌手条走白/墨
                    color = if (template == ShareTemplate.DOT) white70 else accent
                }
            }
            val fillRight = barLeft + (barRight - barLeft) * (count.toFloat() / maxCount)
            canvas.drawRoundRect(
                RectF(barLeft, rowTop + 34f, max(fillRight, barLeft + 24f), rowTop + 58f),
                12f, 12f, fillPaint,
            )
            canvas.drawText(
                "$count 次", w - margin - 36f, rowTop + 58f,
                textPaint(34f, white70, align = Paint.Align.RIGHT),
            )
        }
        y += topArtists.size * 88f + 40f
    }

    // 最近 7 天
    sectionTitle("最近 7 天", y)
    y += 96f
    card(y, 330f)
    run {
        val maxMs = daily.maxOrNull()?.coerceAtLeast(1L) ?: 1L
        val chartLeft = margin + 48f
        val chartW = contentW - 96f
        val slotW = chartW / 7f
        val barW = slotW * 0.52f
        val baseY = y + 262f
        val maxBarH = 178f
        val cal = Calendar.getInstance()
        val dayLabels = (6 downTo 0).map { offset ->
            val c = cal.clone() as Calendar
            c.add(Calendar.DAY_OF_YEAR, -offset)
            if (offset == 0) "今天" else "${c.get(Calendar.MONTH) + 1}/${c.get(Calendar.DAY_OF_MONTH)}"
        }
        daily.forEachIndexed { i, ms ->
            val cx = chartLeft + slotW * i + slotW / 2f
            val barH = max(10f, maxBarH * (ms.toFloat() / maxMs))
            val isToday = i == daily.lastIndex
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isToday) accent
                else white45
            }
            canvas.drawRoundRect(
                RectF(cx - barW / 2f, baseY - barH, cx + barW / 2f, baseY),
                14f, 14f, p,
            )
            if (ms > 0) {
                canvas.drawText(
                    "${Stats.hoursText(ms)}h", cx, baseY - barH - 16f,
                    textPaint(28f, white70, align = Paint.Align.CENTER),
                )
            }
            canvas.drawText(
                dayLabels[i], cx, baseY + 44f,
                textPaint(30f, if (isToday) white else white45,
                    bold = isToday, align = Paint.Align.CENTER),
            )
        }
    }
    y += 330f + 40f

    // 时段分布
    sectionTitle("时段分布", y)
    y += 96f
    card(y, 4 * 76f)
    PERIOD_LABELS.forEachIndexed { i, label ->
        val rowTop = y + i * 76f
        val share = profile.periodShare(i)
        canvas.drawText(label, margin + 36f, rowTop + 52f, textPaint(38f, white))
        val barLeft = margin + 190f
        val barRight = w - margin - 170f
        val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink.track
        }
        canvas.drawRoundRect(
            RectF(barLeft, rowTop + 30f, barRight, rowTop + 52f), 11f, 11f, track,
        )
        if (share > 0f) {
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (i == profile.dominantPeriod) accent
                else white70
            }
            canvas.drawRoundRect(
                RectF(
                    barLeft, rowTop + 30f,
                    max(barLeft + 22f, barLeft + (barRight - barLeft) * share),
                    rowTop + 52f,
                ), 11f, 11f, fill,
            )
        }
        canvas.drawText(
            "${(share * 100).toInt()}%", w - margin - 36f, rowTop + 52f,
            textPaint(36f, white70, align = Paint.Align.RIGHT),
        )
    }
    y += 4 * 76f + 40f

    // 落款
    val streakText = when {
        profile.currentStreak > 1 -> "连续听歌 ${profile.currentStreak} 天 · "
        profile.longestStreak > 1 -> "最长连续 ${profile.longestStreak} 天 · "
        else -> ""
    }
    if (template == ShareTemplate.RECEIPT) {
        drawReceiptDash(canvas, margin, w - margin, y + 6f, white45)
        drawReceiptBarcode(
            canvas, w / 2f - 220f, w / 2f + 220f, y + 30f, 52f,
            "report$yearMs${reportEvents.size}", white,
        )
    } else {
        drawCenteredText(
            canvas, "${streakText}Flyme Music 听歌报告", w / 2f, y + 30f, w - 160,
            textPaint(34f, white45, mono = mono), maxLines = 1,
        )
    }
    return bmp
}

// ---------------- 足迹分享卡图片 ----------------

/**
 * 足迹卡图片 1080×1350：与足迹链接同一份摘要（调用方已按
 * 昵称/最爱/时段开关过滤，这里不读原始记录），四模板可选。
 * 大数字=累计小时，人格名作标题，六个真实数字 3×2 排布。
 */
fun renderFootprintCard(
    periodLabel: String,
    personaName: String,
    evidence: String,
    hoursText: String,
    plays: Int,
    activeDays: Int,
    distinctSongs: Int,
    distinctArtists: Int,
    peakMonth: Int,
    favoriteLines: List<String>,
    template: ShareTemplate,
): Bitmap {
    val w = 1080
    val h = 1350
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawShareBackdrop(canvas, w, h, null, template)
    val ink = shareInk(template, null)
    val mono = template == ShareTemplate.RECEIPT ||
        template == ShareTemplate.DOT
    val margin = 72f
    val dateText = SimpleDateFormat("yyyy.MM.dd", Locale.CHINA).format(Date())

    canvas.drawText(
        "FLYME MUSIC · ${periodLabel}听歌足迹", margin, 110f,
        textPaint(32f, ink.sub, bold = true, mono = mono),
    )
    canvas.drawText(
        dateText, w - margin, 110f,
        textPaint(30f, ink.faint, align = Paint.Align.RIGHT, mono = mono),
    )
    if (template == ShareTemplate.DOT) {
        val red = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink.accent; strokeWidth = 6f; strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(margin, 140f, margin + 72f, 140f, red)
    }
    if (template == ShareTemplate.RECEIPT) {
        drawReceiptDash(canvas, margin, w - margin, 146f, ink.faint)
    }

    // 人格名大字 + 证据小字
    var y = 210f
    y += drawLeftText(
        canvas, personaName, margin, y, w - 144,
        textPaint(84f, ink.main, bold = true, mono = mono),
        lineSpacing = 1.18f, maxLines = 2,
    )
    if (evidence.isNotBlank()) {
        y += 18f
        y += drawLeftText(
            canvas, evidence, margin, y, w - 144,
            textPaint(36f, ink.sub, mono = mono),
            lineSpacing = 1.30f, maxLines = 2,
        )
    }

    // 累计小时大数字
    y += 64f
    canvas.drawText(
        "累计聆听", margin, y, textPaint(34f, ink.sub, mono = mono),
    )
    val hoursPaint = textPaint(150f, ink.main, bold = true, mono = mono)
    canvas.drawText(hoursText, margin - 6f, y + 158f, hoursPaint)
    canvas.drawText(
        "小时", margin + hoursPaint.measureText(hoursText) + 20f, y + 158f,
        textPaint(48f, ink.sub, bold = true, mono = mono),
    )
    y += 230f

    // 六个数字 3×2（卡面大圆角，模板决定卡色）
    val stats = listOf(
        "$plays" to "播放次数", "$activeDays" to "活跃天数",
        "$distinctSongs" to "听过的歌", "$distinctArtists" to "听过的歌手",
        "$peakMonth 月" to "最投入月份",
    )
    val gap = 24f
    val tileW = (w - margin * 2 - gap * 2) / 3f
    val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink.card }
    val cardStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f
        color = ink.cardStroke
    }
    stats.chunked(3).forEachIndexed { row, rowStats ->
        rowStats.forEachIndexed { col, (value, label) ->
            val left = margin + col * (tileW + gap)
            val top = y + row * 176f
            val rect = RectF(left, top, left + tileW, top + 152f)
            canvas.drawRoundRect(rect, 32f, 32f, cardPaint)
            canvas.drawRoundRect(rect, 32f, 32f, cardStroke)
            drawEllipsized(
                canvas, value, left + 30f, top + 76f, tileW - 52f,
                textPaint(52f, ink.main, bold = true, mono = mono),
            )
            canvas.drawText(
                label, left + 30f, top + 122f,
                textPaint(30f, ink.faint, mono = mono),
            )
        }
    }
    y += 176f * 2 + 36f

    favoriteLines.take(2).forEach { line ->
        drawEllipsized(
            canvas, line, margin, y, w - margin * 2,
            textPaint(36f, ink.main, mono = mono),
        )
        y += 56f
    }

    if (template == ShareTemplate.RECEIPT) {
        drawReceiptDash(canvas, margin, w - margin, h - 190f, ink.faint)
        drawReceiptBarcode(
            canvas, w / 2f - 220f, w / 2f + 220f, h - 150f, 56f,
            personaName + hoursText + plays, ink.main,
        )
    } else {
        canvas.drawText(
            "时长为真实聆听记录 · 由 Flyme Music 本地生成",
            margin, h - 84f, textPaint(30f, ink.faint, mono = mono),
        )
    }
    return bmp
}


// ---------------- 统一分享卡图片（歌曲/歌单/一起听/主题包） ----------------

/**
 * 统一分享卡 1080×1350：歌曲/歌单/一起听/主题包共用，
 * 与歌词海报/足迹卡同一套 [ShareTemplate] 模板（取色深底/
 * 大字留白/黑白点阵/小票），只换文案不换语言。
 * [lines] 为卡面明细行（曲目清单/口令/作者版本等，真实数据，
 * 最多画 8 行）；[footer] 为底部口径行（链接域名/有效期说明）。
 * 足迹卡仍用 [renderFootprintCard]（大数字版式），模板同源。
 */
fun renderUnifiedShareCard(
    eyebrow: String,
    title: String,
    subtitle: String,
    lines: List<String>,
    footer: String,
    template: ShareTemplate,
): Bitmap {
    val w = 1080
    val h = 1350
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawShareBackdrop(canvas, w, h, null, template)
    val ink = shareInk(template, null)
    val mono = template == ShareTemplate.RECEIPT ||
        template == ShareTemplate.DOT
    val margin = 72f
    val dateText = SimpleDateFormat("yyyy.MM.dd", Locale.CHINA).format(Date())

    canvas.drawText(
        eyebrow.take(40), margin, 110f,
        textPaint(32f, ink.sub, bold = true, mono = mono),
    )
    canvas.drawText(
        dateText, w - margin, 110f,
        textPaint(30f, ink.faint, align = Paint.Align.RIGHT, mono = mono),
    )
    if (template == ShareTemplate.DOT) {
        val red = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink.accent; strokeWidth = 6f; strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(margin, 140f, margin + 72f, 140f, red)
    }
    if (template == ShareTemplate.RECEIPT) {
        drawReceiptDash(canvas, margin, w - margin, 146f, ink.faint)
    }

    var y = 230f
    y += drawLeftText(
        canvas, title, margin, y, w - 144,
        textPaint(76f, ink.main, bold = true, mono = mono),
        lineSpacing = 1.18f, maxLines = 3,
    )
    if (subtitle.isNotBlank()) {
        y += 20f
        y += drawLeftText(
            canvas, subtitle, margin, y, w - 144,
            textPaint(38f, ink.sub, mono = mono),
            lineSpacing = 1.30f, maxLines = 2,
        )
    }

    // 明细行卡面（大圆角，模板决定卡色）
    val shown = lines.filter { it.isNotBlank() }.take(8)
    if (shown.isNotEmpty()) {
        y += 52f
        val cardH = 44f + shown.size * 58f
        val rect = RectF(margin, y, w - margin, y + cardH)
        canvas.drawRoundRect(
            rect, 32f, 32f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink.card },
        )
        canvas.drawRoundRect(
            rect, 32f, 32f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 1.5f
                color = ink.cardStroke
            },
        )
        var lineY = y + 62f
        shown.forEach { line ->
            drawEllipsized(
                canvas, line, margin + 34f, lineY, w - margin * 2 - 68f,
                textPaint(34f, ink.main, mono = mono),
            )
            lineY += 58f
        }
        y += cardH
    }

    if (template == ShareTemplate.RECEIPT) {
        drawReceiptDash(canvas, margin, w - margin, h - 190f, ink.faint)
        drawReceiptBarcode(
            canvas, w / 2f - 220f, w / 2f + 220f, h - 150f, 56f,
            eyebrow + title, ink.main,
        )
    } else {
        drawEllipsized(
            canvas, footer, margin, h - 84f, w - margin * 2,
            textPaint(30f, ink.faint, mono = mono),
        )
    }
    return bmp
}

// ---------------- 保存 / 分享 ----------------

/**
 * 保存到相册（Pictures/FlymeMusic）。Android 10+ 经 MediaStore
 * 免权限；Android 9 及以下无存储权限声明时返回 false，
 * 调用方提示改用分享（不申请宽泛存储权限）。
 */
suspend fun saveBitmapToGallery(context: Context, bitmap: Bitmap, name: String): Boolean =
    withContext(Dispatchers.IO) {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext false
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/FlymeMusic",
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values,
            ) ?: return@withContext false
            val ok = context.contentResolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            } ?: false
            if (ok) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
            } else {
                context.contentResolver.delete(uri, null, null)
            }
            ok
        } catch (_: Exception) {
            false
        }
    }

/** 写缓存文件并拉起系统分享（FileProvider 授权读）。 */
suspend fun shareBitmap(context: Context, bitmap: Bitmap, name: String, title: String): Boolean {
    val uri: Uri = withContext(Dispatchers.IO) {
        try {
            val dir = File(context.cacheDir, "share").apply { mkdirs() }
            val file = File(dir, name)
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", file,
            )
        } catch (_: Exception) {
            null
        }
    } ?: return false
    return try {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, title))
        true
    } catch (_: Exception) {
        false
    }
}

private suspend fun loadCoverBitmap(context: Context, url: String): Bitmap? {
    if (url.isBlank()) return null
    return try {
        val req = ImageRequest.Builder(context).data(url)
            .allowHardware(false).size(800).build()
        val result = Coil.imageLoader(context).execute(req)
        (result as? SuccessResult)?.drawable?.let {
            (it as? android.graphics.drawable.BitmapDrawable)?.bitmap
        }
    } catch (_: Exception) {
        null
    }
}

// ---------------- 预览面板 ----------------

@Composable
private fun ShareActionsRow(
    busy: Boolean,
    onSave: () -> Unit,
    onShare: () -> Unit,
) {
    val c = LocalFlyme.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.weight(1f).height(52.dp)
                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                .background(c.insetBrush())
                .flymeClickable("保存到相册", enabled = !busy) { onSave() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Outlined.Download, null, tint = c.ink, modifier = Modifier.size(19.dp))
            Spacer(Modifier.size(7.dp))
            Text("保存到相册", style = FlymeType.body,
                fontWeight = FontWeight.SemiBold, color = c.ink)
        }
        Row(
            Modifier.weight(1f).height(52.dp)
                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                .background(c.inkBrush())
                .flymeClickable("分享图片", enabled = !busy) { onShare() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Outlined.Share, null, tint = c.onInk, modifier = Modifier.size(19.dp))
            Spacer(Modifier.size(7.dp))
            Text("分享", style = FlymeType.body,
                fontWeight = FontWeight.SemiBold, color = c.onInk)
        }
    }
}

/**
 * 歌词海报面板：默认当前句，可左右切换选句，实时预览重绘。
 * 无歌词时以歌名作海报主文案（不编造歌词）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricPosterSheet(
    vm: AppViewModel,
    track: Track,
    coverUrl: String,
    palette: CoverPalette,
    onDismiss: () -> Unit,
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = vm.player.state.value
    val lyrics = state.lyrics
    var lineIndex by remember(track.key) {
        mutableIntStateOf(
            lyrics.indexOfLast { it.timeMs <= state.positionMs }.coerceAtLeast(0)
        )
    }
    var cover by remember(track.key) { mutableStateOf<Bitmap?>(null) }
    var coverLoaded by remember(track.key) { mutableStateOf(false) }
    LaunchedEffect(track.key, coverUrl) {
        cover = loadCoverBitmap(context, coverUrl)
        coverLoaded = true
    }
    val line = lyrics.getOrNull(lineIndex)
    var templateIdx by remember { mutableIntStateOf(0) }
    val template = ShareTemplate.entries[templateIdx]
    val poster = remember(track.key, lineIndex, cover, coverLoaded, palette, template) {
        if (!coverLoaded) null
        else renderLyricPoster(track, line, cover, palette, template)
    }
    var busy by remember { mutableStateOf(false) }
    val fileName = remember(track.key) {
        "flyme-poster-${System.currentTimeMillis()}.png"
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(
            Modifier.padding(horizontal = 24.dp).padding(bottom = 36.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "歌词海报", style = FlymeType.sheetTitle,
                fontWeight = FontWeight.Bold, color = c.ink,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            SceneChips(
                ShareTemplate.entries.map { it.label }, templateIdx,
            ) { templateIdx = it }
            Spacer(Modifier.height(6.dp))
            Text(
                template.hint, style = FlymeType.micro, color = c.ink3,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier.fillMaxWidth().heightIn(max = 460.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (poster != null) {
                    Image(
                        bitmap = poster.asImageBitmap(),
                        contentDescription = "歌词海报预览：《${track.name}》${template.label}模板",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.heightIn(max = 460.dp)
                            .clip(RoundedCornerShape(FlymeTokens.radiusInner)),
                    )
                } else {
                    FlymeLoadingIndicator(
                        Modifier.size(28.dp), color = c.ink, strokeWidth = 2.5.dp,
                    )
                }
            }
            if (lyrics.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(48.dp).clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.insetBrush())
                            .flymeClickable(
                                "上一句歌词", enabled = lineIndex > 0,
                            ) { lineIndex = (lineIndex - 1).coerceAtLeast(0) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Outlined.ChevronLeft, null, tint = c.ink,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Text(
                        line?.text?.ifBlank { "···" } ?: "",
                        style = FlymeType.caption, color = c.ink2,
                        maxLines = 2,
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    )
                    Box(
                        Modifier.size(48.dp).clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.insetBrush())
                            .flymeClickable(
                                "下一句歌词", enabled = lineIndex < lyrics.lastIndex,
                            ) { lineIndex = (lineIndex + 1).coerceAtMost(lyrics.lastIndex) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Outlined.ChevronRight, null, tint = c.ink,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            ShareActionsRow(
                busy = busy || poster == null,
                onSave = {
                    val bmp = poster ?: return@ShareActionsRow
                    busy = true
                    scope.launch {
                        val ok = saveBitmapToGallery(context, bmp, fileName)
                        busy = false
                        vm.toast(
                            if (ok) "海报已保存到相册（Pictures/FlymeMusic）"
                            else "保存失败，可改用分享发送"
                        )
                    }
                },
                onShare = {
                    val bmp = poster ?: return@ShareActionsRow
                    busy = true
                    scope.launch {
                        val ok = shareBitmap(context, bmp, fileName, "分享歌词海报")
                        busy = false
                        if (!ok) vm.toast("分享失败，请重试")
                    }
                },
            )
        }
    }
}

/** 听歌报告长图面板：预览整图，保存/分享。无播放记录不生成。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListeningReportSheet(
    vm: AppViewModel,
    palette: CoverPalette,
    onDismiss: () -> Unit,
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val events = vm.store.events.value
    val favoritesCount = vm.store.favorites.value.size
    var templateIdx by remember { mutableIntStateOf(0) }
    val template = ShareTemplate.entries[templateIdx]
    var report by remember(events.size, favoritesCount, palette, template) {
        mutableStateOf<Bitmap?>(null)
    }
    var rendering by remember { mutableStateOf(true) }
    LaunchedEffect(events.size, favoritesCount, palette, template) {
        rendering = true
        report = withContext(Dispatchers.Default) {
            renderListeningReport(events, favoritesCount, palette, template)
        }
        rendering = false
    }
    var busy by remember { mutableStateOf(false) }
    val fileName = remember { "flyme-report-${System.currentTimeMillis()}.png" }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(
            Modifier.padding(horizontal = 24.dp).padding(bottom = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "听歌报告长图", style = FlymeType.sheetTitle,
                fontWeight = FontWeight.Bold, color = c.ink,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            SceneChips(
                ShareTemplate.entries.map { it.label }, templateIdx,
            ) { templateIdx = it }
            Spacer(Modifier.height(6.dp))
            Text(
                template.hint, style = FlymeType.micro, color = c.ink3,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier.fillMaxWidth().heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.TopCenter,
            ) {
                when {
                    rendering -> FlymeLoadingIndicator(
                        Modifier.size(28.dp).padding(top = 40.dp),
                        color = c.ink, strokeWidth = 2.5.dp,
                    )
                    report != null -> Image(
                        bitmap = report!!.asImageBitmap(),
                        contentDescription = "听歌报告长图预览",
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(FlymeTokens.radiusInner)),
                    )
                    else -> Text(
                        "还没有播放记录，听几首歌再来生成报告。",
                        style = FlymeType.body, color = c.ink2,
                        modifier = Modifier.padding(vertical = 32.dp),
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            ShareActionsRow(
                busy = busy || report == null,
                onSave = {
                    val bmp = report ?: return@ShareActionsRow
                    busy = true
                    scope.launch {
                        val ok = saveBitmapToGallery(context, bmp, fileName)
                        busy = false
                        vm.toast(
                            if (ok) "报告已保存到相册（Pictures/FlymeMusic）"
                            else "保存失败，可改用分享发送"
                        )
                    }
                },
                onShare = {
                    val bmp = report ?: return@ShareActionsRow
                    busy = true
                    scope.launch {
                        val ok = shareBitmap(context, bmp, fileName, "分享听歌报告")
                        busy = false
                        if (!ok) vm.toast("分享失败，请重试")
                    }
                },
            )
        }
    }
}

// ---------------- 分享歌曲 / 歌单（系统分享文案 + 深链） ----------------

/**
 * 分享歌曲/歌单（0.3.0 C 批）：
 * - 歌曲：官网链接 https://flyme-music-android.pages.dev/song?src=..&id=..
 *   落地页拉起 App 直接播放（flymemusic://song?...），未装提示下载；
 *   文案另附平台歌曲页（网易/QQ）方便对方在原平台听。
 * - 歌单：曲目 JSON→GZIP→Base64Url 内嵌链接（与一起听长链接同套路），
 *   对方点开先预览、确认后才导入为自建歌单（重复点同一链接不重复建）；
 *   编码过长（大歌单）时回落纯文案清单，不生成注定被截断的链接。
 *   本地歌曲不进分享链接（对方没文件），分享前预览如实报
 *   可分享/被排除的数量；全是本地歌时明说原因，不冒充「歌单较大」。
 *   曲目 extra（音源解析要透传的平台私有字段）保留进链接，
 *   只清本机 localUri，避免对方导入后解析不到直链。
 */
object SongShare {
    private const val MAX_PLAYLIST_PAYLOAD = 6000

    private fun enc(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun songQuery(track: Track): String = buildString {
        append("src=").append(enc(track.source))
        append("&id=").append(enc(track.id))
        append("&name=").append(enc(track.name))
        if (track.artistText.isNotBlank() && track.artistText != "未知歌手") {
            append("&artist=").append(enc(track.artistText))
        }
        if (track.album.isNotBlank()) append("&album=").append(enc(track.album))
        if (track.durationMs > 0) append("&dur=").append(track.durationMs)
        if (track.coverUrl.startsWith("http")) {
            append("&cover=").append(enc(track.coverUrl))
        }
        if (track.urlId.isNotBlank() && track.urlId != track.id) {
            append("&urlId=").append(enc(track.urlId))
        }
        if (track.lyricId.isNotBlank() && track.lyricId != track.id) {
            append("&lyricId=").append(enc(track.lyricId))
        }
        if (track.picId.isNotBlank()) append("&picId=").append(enc(track.picId))
    }

    fun songWebLink(track: Track): String =
        "${TogetherDeepLink.SITE}/song?${songQuery(track)}"

    fun songAppLink(track: Track): String = "flymemusic://song?${songQuery(track)}"

    /** 平台歌曲页（对方没装 Flyme Music 时的兜底），无则空。 */
    fun platformLink(track: Track): String = when (track.source) {
        "netease" -> "https://music.163.com/song?id=${track.id}"
        "qq" -> "https://y.qq.com/n/ryqq/songDetail/${track.urlId.ifBlank { track.id }}"
        else -> ""
    }

    fun songShareText(track: Track): String {
        if (track.source == "local") {
            return "我在 Flyme Music 听《${track.name}》- ${track.artistText}" +
                "（本地歌曲，无分享链接）"
        }
        val platform = platformLink(track)
        return buildString {
            append("我在 Flyme Music 听《${track.name}》- ${track.artistText}\n")
            append("点链接直接播放：${songWebLink(track)}")
            if (platform.isNotBlank()) append("\n也可以在${track.sourceLabel}听：$platform")
        }
    }

    /** 系统分享一首歌（纯文本，任意应用可收）。 */
    fun shareSong(context: Context, track: Track) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "《${track.name}》- ${track.artistText}")
            putExtra(Intent.EXTRA_TEXT, songShareText(track))
        }
        runCatching {
            context.startActivity(Intent.createChooser(send, "分享歌曲"))
        }
    }

    /**
     * 分享前预览的真实计数：可分享 = 有音源信息、对方能播的曲目；
     * 被排除分本地歌曲（对方没文件）与其他（缺 id 等音源信息）。
     * link 为 null 时用 tooLarge / shareable 是否为空区分原因，
     * 文案不许把「全是本地歌」说成「歌单较大」。
     */
    data class PlaylistSharePreview(
        val total: Int,
        val shareable: List<Track>,
        val excludedLocal: Int,
        val excludedOther: Int,
        val link: String?,
    ) {
        val excluded: Int get() = excludedLocal + excludedOther
        /** 有可分享曲目但链接编码超长，只能回落曲目清单。 */
        val tooLarge: Boolean get() = shareable.isNotEmpty() && link == null
        /** 朋友导入后实际首数（导入时按 key 去重）。 */
        val importCount: Int get() = shareable.distinctBy { it.key }.size
    }

    private fun isShareable(track: Track): Boolean =
        // 下载过的在线歌带本机 localUri，清掉路径后仍可按音源分享，
        // 不算本地歌排除；只有 source=local 的才是真本地文件
        track.source != "local" && track.id.isNotBlank()

    /** 歌单分享预览：计数与链接一次算清，UI 与分享文案共用同一口径。 */
    fun playlistSharePreview(
        name: String, tracks: List<Track>,
    ): PlaylistSharePreview {
        // extra 保留（音源解析透传），只清本机文件路径
        val shareable = tracks.filter { isShareable(it) }
            .map { it.copy(localUri = "") }
        val excludedLocal = tracks.count { it.source == "local" }
        val link = if (shareable.isEmpty()) null else {
            val json = PlaylistIO.playlistToJson(name, shareable)
            val bytes = java.io.ByteArrayOutputStream().also { bos ->
                java.util.zip.GZIPOutputStream(bos).use {
                    it.write(json.toByteArray(Charsets.UTF_8))
                }
            }.toByteArray()
            val payload = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(bytes)
            if (payload.length > MAX_PLAYLIST_PAYLOAD) null
            else "${TogetherDeepLink.SITE}/playlist?d=$payload"
        }
        return PlaylistSharePreview(
            total = tracks.size,
            shareable = shareable,
            excludedLocal = excludedLocal,
            excludedOther = tracks.size - shareable.size - excludedLocal,
            link = link,
        )
    }

    /** 歌单分享链接；无可分享曲目/编码过长返回 null（原因看预览）。 */
    fun playlistWebLink(name: String, tracks: List<Track>): String? =
        playlistSharePreview(name, tracks).link

    private fun trackListText(tracks: List<Track>): String = buildString {
        tracks.take(20).forEach { t ->
            append("\n· ${t.name} - ${t.artistText}")
        }
        if (tracks.size > 20) append("\n…等 ${tracks.size} 首")
        append("\n下载 Flyme Music：${TogetherDeepLink.SITE}/")
    }

    fun playlistShareText(name: String, tracks: List<Track>): String {
        val preview = playlistSharePreview(name, tracks)
        return when {
            preview.total == 0 ->
                "分享歌单「$name」：这个歌单还是空的，没有歌曲可以分享。"
            preview.shareable.isEmpty() -> buildString {
                // 全是本地歌/无音源信息：说人话，不冒充「歌单较大」
                append("分享歌单「$name」共 ${preview.total} 首，")
                if (preview.excludedLocal == preview.total) {
                    append("都是本地歌曲，朋友的手机上没有这些文件，" +
                        "没法通过链接分享。")
                } else {
                    append("没有能通过链接分享的歌曲" +
                        "（${preview.excludedLocal} 首本地歌曲、" +
                        "${preview.excludedOther} 首缺音源信息）。")
                }
                append("附曲目清单：")
                append(trackListText(tracks))
            }
            preview.link != null -> buildString {
                append("分享歌单「$name」共 ${preview.total} 首")
                if (preview.excluded > 0) {
                    append("，其中 ${preview.shareable.size} 首可通过链接分享")
                    if (preview.excludedLocal > 0) {
                        append("，${preview.excludedLocal} 首本地歌曲已排除" +
                            "（朋友的手机上没有这些文件）")
                    }
                    if (preview.excludedOther > 0) {
                        append("，${preview.excludedOther} 首缺音源信息已排除")
                    }
                }
                append("\n点链接导入 Flyme Music：${preview.link}")
            }
            else -> buildString {
                // 真·太大：可分享曲目在，但链接编码超长会被截断
                append("分享歌单「$name」共 ${preview.total} 首")
                if (preview.excluded > 0) {
                    append("，可分享 ${preview.shareable.size} 首")
                }
                append("，歌单太长、分享链接会超长被截断，附曲目清单：")
                append(trackListText(preview.shareable))
            }
        }
    }

    /**
     * 系统分享歌单（链接优先，大歌单/全本地回落文案清单）。
     * 返回分享面板是否成功拉起，失败由调用方如实提示。
     */
    fun sharePlaylist(context: Context, name: String, tracks: List<Track>): Boolean {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "歌单「$name」")
            putExtra(Intent.EXTRA_TEXT, playlistShareText(name, tracks))
        }
        return runCatching {
            context.startActivity(Intent.createChooser(send, "分享歌单"))
            true
        }.getOrDefault(false)
    }

    /** 解析歌曲深链（flymemusic://song?... / 官网 /song?...），失败 null。 */
    fun parseSongLink(uriText: String): Track? {
        val uri = runCatching { Uri.parse(uriText.trim()) }.getOrNull() ?: return null
        val isApp = uri.scheme == "flymemusic" && uri.host == "song"
        val isWeb = uri.scheme == "https" &&
            uri.host == "flyme-music-android.pages.dev" &&
            uri.path?.startsWith("/song") == true
        if (!isApp && !isWeb) return null
        val source = uri.getQueryParameter("src")?.takeIf { it.isNotBlank() } ?: return null
        val id = uri.getQueryParameter("id")?.takeIf { it.isNotBlank() } ?: return null
        if (source == "local") return null
        val name = uri.getQueryParameter("name")?.takeIf { it.isNotBlank() } ?: "歌曲 $id"
        val artist = uri.getQueryParameter("artist") ?: ""
        return Track(
            id = id.take(128),
            name = name.take(120),
            artists = artist.split(" / ").map { it.trim() }
                .filter { it.isNotBlank() }.take(8),
            album = (uri.getQueryParameter("album") ?: "").take(120),
            source = source.take(32),
            picId = (uri.getQueryParameter("picId") ?: "").take(128),
            urlId = (uri.getQueryParameter("urlId") ?: id).take(128),
            lyricId = (uri.getQueryParameter("lyricId") ?: id).take(128),
            durationMs = uri.getQueryParameter("dur")?.toLongOrNull()
                ?.coerceIn(0, 86_400_000L) ?: 0,
            coverUrl = (uri.getQueryParameter("cover") ?: "")
                .takeIf { it.startsWith("http") }?.take(1024) ?: "",
        )
    }

    /** 分享链接里解析出的歌单（接收方先预览、确认后才导入）。 */
    data class SharedPlaylist(val name: String, val tracks: List<Track>) {
        /** 导入后实际首数（导入时按 key 去重）。 */
        val importCount: Int get() = tracks.distinctBy { it.key }.size
    }

    /** 解析歌单深链；失败 null。曲目逐项清洗，extra 保留供音源解析。 */
    fun parsePlaylistLink(uriText: String): SharedPlaylist? {
        val text = uriText.trim()
        val lower = text.lowercase()
        val isApp = lower.startsWith("flymemusic://playlist")
        val isWeb = lower.startsWith("${TogetherDeepLink.SITE}/playlist")
        if (!isApp && !isWeb) return null
        val payload = Regex("""[?&]d=([A-Za-z0-9_-]+)""").find(text)
            ?.groupValues?.get(1) ?: return null
        if (payload.length > MAX_PLAYLIST_PAYLOAD * 2) return null
        return try {
            val bytes = java.util.Base64.getUrlDecoder().decode(payload)
            // 深链可伪造：解压输出设上限防 GZIP 炸弹
            val json = java.util.zip.GZIPInputStream(
                java.io.ByteArrayInputStream(bytes),
            ).use {
                com.xthlove.flymemusic.data.BoundedIo
                    .readTextCapped(it, 4 * 1024 * 1024)
            }
            PlaylistIO.parsePlaylistJson(json)?.let { (name, tracks) ->
                SharedPlaylist(
                    name = name.take(80).ifBlank { "分享的歌单" },
                    tracks = tracks
                        .filter { it.source != "local" && it.id.isNotBlank() }
                        .take(500)
                        .map { t ->
                            t.copy(
                                id = t.id.take(128),
                                name = t.name.take(120),
                                artists = t.artists.take(8)
                                    .map { it.take(64) },
                                album = t.album.take(120),
                                source = t.source.take(32),
                                picId = t.picId.take(128),
                                urlId = t.urlId.take(128),
                                lyricId = t.lyricId.take(128),
                                coverUrl = t.coverUrl
                                    .takeIf { it.startsWith("http") }
                                    ?.take(1024) ?: "",
                                // extra 原样保留给音源解析透传；
                                // 超长整段丢弃，不截断成坏 JSON
                                extra = t.extra
                                    .takeIf { it.length <= 8192 } ?: "",
                                localUri = "",
                                durationMs = t.durationMs
                                    .coerceIn(0, 86_400_000L),
                            )
                        },
                )
            }?.takeIf { it.tracks.isNotEmpty() }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 分享歌单内容指纹（歌单名 + 去重后曲目 key 顺序的 SHA-256）。
     * 同一歌单重新分享时 exportedAt 不同、链接不同，指纹不变；
     * 接收方重复点链接靠它认出「已经导入过」，不重复建歌单。
     */
    fun playlistImportFingerprint(shared: SharedPlaylist): String {
        val material = shared.name + "\u0001" + shared.tracks
            .distinctBy { it.key }.joinToString("\u0001") { it.key }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun fingerprintKey(fingerprint: String) =
        "playlistShareImported:$fingerprint"

    /**
     * 这个分享歌单是否已经导入过：先查指纹登记（改过名也认得出，
     * 登记的歌单已被删除则视为没导入过、可重新导入），
     * 再兜底同名 + 同曲目顺序的已有歌单（指纹登记上线前导入的）。
     */
    fun findAlreadyImported(
        store: Store, shared: SharedPlaylist,
    ): UserPlaylist? {
        val playlists = store.userPlaylists.value
        val registeredId = store.getString(
            fingerprintKey(playlistImportFingerprint(shared)), "")
        if (registeredId.isNotBlank()) {
            playlists.firstOrNull { it.id == registeredId }
                ?.let { return it }
        }
        val wantedKeys = shared.tracks.distinctBy { it.key }.map { it.key }
        return playlists.firstOrNull {
            it.name == shared.name &&
                it.tracks.map { t -> t.key } == wantedKeys
        }
    }

    /** 导入成功后登记指纹 → 歌单 id，之后重复点链接直接认出。 */
    fun rememberImported(
        store: Store, shared: SharedPlaylist, playlistId: String,
    ) {
        store.putString(
            fingerprintKey(playlistImportFingerprint(shared)), playlistId)
    }
}

/**
 * 歌曲菜单「分享歌曲」行（与 EntryRow 同样式，菜单/详情页一行接入）：
 * 点开统一分享面板（链接/复制/分享图，见 UnifiedShare.kt）。
 */
@Composable
fun ShareSongMenuRow(track: Track) {
    val context = LocalContext.current
    var showShare by remember { mutableStateOf(false) }
    EntryRow(
        Icons.Outlined.Share, "分享歌曲",
        "《${track.name}》链接发给朋友，点开直接播放",
    ) { showShare = true }
    if (showShare) {
        UnifiedShareSheet(
            content = songShareContent(track),
            onToast = {
                android.widget.Toast.makeText(
                    context, it, android.widget.Toast.LENGTH_SHORT,
                ).show()
            },
            onDismiss = { showShare = false },
        )
    }
}

/**
 * 歌单「分享歌单」行（歌单详情页接入）：点开统一分享面板，
 * 面板 note 如实报可分享/被排除（本地歌）数量，链接/复制/
 * 分享图同一入口；全是本地歌时明说没法用链接分享。
 */
@Composable
fun SharePlaylistMenuRow(name: String, tracks: List<Track>) {
    val context = LocalContext.current
    var showShare by remember { mutableStateOf(false) }
    // 行内提示只做便宜计数（不编码链接），口径与面板一致
    val shareableCount = tracks.count {
        it.source != "local" && it.id.isNotBlank()
    }
    val excludedLocal = tracks.count { it.source == "local" }
    val excludedCount = tracks.size - shareableCount
    EntryRow(
        Icons.Outlined.Share, "分享歌单",
        when {
            tracks.isEmpty() -> "「$name」还是空的，没有歌曲可以分享"
            shareableCount == 0 && excludedLocal == tracks.size ->
                "「$name」${tracks.size} 首都是本地歌曲，无法用链接分享"
            shareableCount == 0 ->
                "「$name」没有能通过链接分享的歌曲"
            excludedCount > 0 ->
                "「$name」可分享 $shareableCount 首，" +
                    "$excludedCount 首会被排除（本地歌曲/缺音源信息）"
            else -> "「$name」${tracks.size} 首，链接发给朋友导入"
        },
    ) { showShare = true }

    if (showShare) {
        // 面板打开时才编码链接；曲目变化（key 序列变）自动重算
        val tracksSig = remember(name, tracks) {
            tracks.joinToString("\u0001") { it.key }
        }
        val content = remember(name, tracksSig) {
            playlistShareContent(name, tracks)
        }
        UnifiedShareSheet(
            content = content,
            onToast = {
                android.widget.Toast.makeText(
                    context, it, android.widget.Toast.LENGTH_SHORT,
                ).show()
            },
            onDismiss = { showShare = false },
        )
    }
}

/**
 * 接收方点分享歌单链接后的导入预览：先看清歌单名/首数/曲目，
 * 确认才导入；已经导入过的（指纹或同名同曲目）不重复建，
 * 直接给「查看已导入的歌单」。导入动作里再查一次去重，
 * 连点导入按钮也不会建出两个。
 */
@Composable
fun PlaylistShareImportDialog(
    vm: AppViewModel,
    shared: SongShare.SharedPlaylist,
    onDismiss: () -> Unit,
) {
    val c = LocalFlyme.current
    val playlists by vm.store.userPlaylists.collectAsState()
    // playlists 变化（刚导入完）时重算，预览与真实状态一致
    val existing = remember(shared, playlists) {
        SongShare.findAlreadyImported(vm.store, shared)
    }
    var importing by remember(shared) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = {
            Text(
                "朋友分享的歌单", style = FlymeType.title,
                fontWeight = FontWeight.Bold, color = c.ink,
            )
        },
        text = {
            Column {
                Text(
                    "「${shared.name}」共 ${shared.tracks.size} 首" +
                        if (shared.importCount < shared.tracks.size) {
                            "，导入后去重为 ${shared.importCount} 首"
                        } else "",
                    style = FlymeType.bodySmall, color = c.ink2,
                )
                Spacer(Modifier.height(10.dp))
                shared.tracks.take(6).forEach { t ->
                    Text(
                        "· ${t.name} - ${t.artistText}",
                        style = FlymeType.caption,
                        color = c.ink, maxLines = 1,
                    )
                }
                if (shared.tracks.size > 6) {
                    Text(
                        "…等 ${shared.tracks.size} 首",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                if (existing != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "这个歌单你已经导入过了（「${existing.name}」），" +
                            "不会重复创建。",
                        style = FlymeType.caption,
                        color = c.emerald,
                    )
                }
            }
        },
        confirmButton = {
            if (existing != null) {
                TextButton(onClick = {
                    onDismiss()
                    vm.navigate(Screen.UserPlaylistDetail(existing.id))
                }) {
                    Text("查看已导入的歌单", color = c.ink)
                }
            } else {
                TextButton(
                    enabled = !importing,
                    onClick = {
                        if (importing) return@TextButton
                        importing = true
                        // 导入前再查一次：预览打开期间可能已导入过
                        val already =
                            SongShare.findAlreadyImported(vm.store, shared)
                        if (already != null) {
                            vm.toast("已经导入过「${already.name}」了")
                            onDismiss()
                            vm.navigate(
                                Screen.UserPlaylistDetail(already.id))
                            return@TextButton
                        }
                        val created = PlaylistIO.addPlaylistToStore(
                            vm.store, shared.name, shared.tracks)
                        SongShare.rememberImported(
                            vm.store, shared, created.id)
                        vm.toast(
                            "已导入歌单「${created.name}」" +
                                "${created.tracks.size} 首")
                        onDismiss()
                        vm.navigate(Screen.UserPlaylistDetail(created.id))
                    },
                ) {
                    Text("导入歌单", color = c.ink)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("先不导入", color = c.ink2)
            }
        },
    )
}
