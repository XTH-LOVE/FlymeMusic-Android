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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.xthlove.flymemusic.data.Stats
import com.xthlove.flymemusic.data.Track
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
    align: Paint.Align = Paint.Align.LEFT,
): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = sizePx
    this.color = color
    textAlign = align
    typeface = if (bold) Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    else Typeface.DEFAULT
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
 */
fun renderLyricPoster(
    track: Track, line: LyricLine?, cover: Bitmap?, palette: CoverPalette,
): Bitmap {
    val w = 1080
    val h = 1440
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawPaletteBackdrop(canvas, w, h, palette)

    val white = android.graphics.Color.WHITE
    // 顶部小字：品牌 + 日期
    val dateText = SimpleDateFormat("yyyy.MM.dd", Locale.CHINA).format(Date())
    canvas.drawText(
        "Flyme Music", 72f, 104f,
        textPaint(34f, android.graphics.Color.argb(200, 255, 255, 255), bold = true),
    )
    canvas.drawText(
        dateText, w - 72f, 104f,
        textPaint(32f, android.graphics.Color.argb(150, 255, 255, 255),
            align = Paint.Align.RIGHT),
    )

    // 封面
    val coverSize = 620f
    drawCover(
        canvas, cover,
        RectF((w - coverSize) / 2f, 168f, (w + coverSize) / 2f, 168f + coverSize),
        palette, track.name,
    )

    // 歌词句（大字居中，最多 3 行）
    var y = 168f + coverSize + 84f
    val lyricText = line?.text?.ifBlank { null } ?: track.name
    // 长句自动降字号，避免与底部落款重叠
    val lyricSize = when {
        lyricText.length > 42 -> 50f
        lyricText.length > 26 -> 58f
        else -> 66f
    }
    y += drawCenteredText(
        canvas, lyricText, w / 2f, y, w - 160,
        textPaint(lyricSize, white, bold = true), lineSpacing = 1.28f, maxLines = 3,
    )
    if (!line?.translation.isNullOrBlank() && y < h - 360f) {
        y += 22f
        y += drawCenteredText(
            canvas, line!!.translation, w / 2f, y, w - 200,
            textPaint(38f, android.graphics.Color.argb(190, 255, 255, 255)),
            lineSpacing = 1.25f, maxLines = 2,
        )
    }

    // 底部信息区固定排版（歌词长短不影响落款位置）
    val accent = hsvColor(hueOf(palette.accent), 0.55f, 0.78f)
    val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent; strokeWidth = 5f; strokeCap = Paint.Cap.ROUND
    }
    canvas.drawLine(w / 2f - 36f, h - 252f, w / 2f + 36f, h - 252f, linePaint)
    drawCenteredText(
        canvas, track.name, w / 2f, h - 222f, w - 160,
        textPaint(46f, white, bold = true), maxLines = 1,
    )
    val sub = listOf(track.artistText, track.album)
        .filter { it.isNotBlank() }.joinToString(" · ")
    drawCenteredText(
        canvas, sub, w / 2f, h - 158f, w - 160,
        textPaint(36f, android.graphics.Color.argb(185, 255, 255, 255)), maxLines = 1,
    )
    drawCenteredText(
        canvas, "正在听 · ${track.sourceLabel}", w / 2f, h - 96f, w - 160,
        textPaint(30f, android.graphics.Color.argb(130, 255, 255, 255)), maxLines = 1,
    )
    return bmp
}

// ---------------- 听歌报告长图 ----------------

/**
 * 听歌报告长图 1080×(动态高)：年度累计、关键数字、最常回放、
 * 常听歌手、最近 7 天、时段分布。全部真实统计，无记录返回 null。
 */
fun renderListeningReport(
    events: List<PlayEvent>, favoritesCount: Int, palette: CoverPalette,
): Bitmap? {
    if (events.isEmpty()) return null
    val year = Calendar.getInstance().get(Calendar.YEAR)
    val yearEvents = Stats.yearEvents(events)
    val reportEvents = if (yearEvents.isNotEmpty()) yearEvents else events
    val yearMs = reportEvents.sumOf { it.durationMs }
    val profile = computeListeningProfile(reportEvents)
    val topSongs = Stats.topSongs(reportEvents, 5)
    val topArtists = Stats.topArtists(reportEvents, 5)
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
    drawPaletteBackdrop(canvas, w, h.toInt(), palette)

    val white = android.graphics.Color.WHITE
    val white70 = android.graphics.Color.argb(185, 255, 255, 255)
    val white45 = android.graphics.Color.argb(125, 255, 255, 255)
    val accent = hsvColor(hueOf(palette.accent), 0.55f, 0.80f)
    val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb(28, 255, 255, 255)
    }
    val cardStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f
        color = android.graphics.Color.argb(46, 255, 255, 255)
    }
    fun card(top: Float, height: Float) {
        val r = RectF(margin, top, w - margin, top + height)
        canvas.drawRoundRect(r, 36f, 36f, cardPaint)
        canvas.drawRoundRect(r, 36f, 36f, cardStroke)
    }
    fun sectionTitle(text: String, top: Float) {
        canvas.drawText(text, margin + 4f, top + 52f, textPaint(40f, white, bold = true))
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
    val hoursPaint = textPaint(168f, white, bold = true)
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
        "歌曲" to "${reportEvents.map { it.trackKey }.distinct().size} 首",
        "歌手" to "${reportEvents.map { it.artist }.distinct().size} 位",
        "活跃" to "${Stats.activeDays(reportEvents)} 天",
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
                color = android.graphics.Color.argb(40, 255, 255, 255)
            }
            canvas.drawRoundRect(
                RectF(barLeft, rowTop + 34f, barRight, rowTop + 58f), 12f, 12f, barPaint,
            )
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    barLeft, 0f, barRight, 0f,
                    hsvColor(palette.hue, 0.50f, 0.78f), accent,
                    Shader.TileMode.CLAMP,
                )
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
                else android.graphics.Color.argb(120, 255, 255, 255)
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
            color = android.graphics.Color.argb(40, 255, 255, 255)
        }
        canvas.drawRoundRect(
            RectF(barLeft, rowTop + 30f, barRight, rowTop + 52f), 11f, 11f, track,
        )
        if (share > 0f) {
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (i == profile.dominantPeriod) accent
                else android.graphics.Color.argb(170, 255, 255, 255)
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
    drawCenteredText(
        canvas, "${streakText}Flyme Music 听歌报告", w / 2f, y + 30f, w - 160,
        textPaint(34f, white45), maxLines = 1,
    )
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
                .clip(RoundedCornerShape(999.dp))
                .background(c.insetBrush())
                .flymeClickable("保存到相册", enabled = !busy) { onSave() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Outlined.Download, null, tint = c.ink, modifier = Modifier.size(19.dp))
            Spacer(Modifier.size(7.dp))
            Text("保存到相册", fontSize = 15.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold, color = c.ink)
        }
        Row(
            Modifier.weight(1f).height(52.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(c.inkBrush())
                .flymeClickable("分享图片", enabled = !busy) { onShare() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Outlined.Share, null, tint = c.onInk, modifier = Modifier.size(19.dp))
            Spacer(Modifier.size(7.dp))
            Text("分享", fontSize = 15.sp, lineHeight = 20.sp,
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
    val poster = remember(track.key, lineIndex, cover, coverLoaded, palette) {
        if (!coverLoaded) null
        else renderLyricPoster(track, line, cover, palette)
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
                "歌词海报", fontSize = 20.sp, lineHeight = 26.sp,
                fontWeight = FontWeight.Bold, color = c.ink,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier.fillMaxWidth().heightIn(max = 460.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (poster != null) {
                    Image(
                        bitmap = poster.asImageBitmap(),
                        contentDescription = "歌词海报预览：《${track.name}》",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.heightIn(max = 460.dp)
                            .clip(RoundedCornerShape(20.dp)),
                    )
                } else {
                    CircularProgressIndicator(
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
                        Modifier.size(44.dp).clip(RoundedCornerShape(999.dp))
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
                        fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                        maxLines = 2,
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    )
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(999.dp))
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
    var report by remember(events.size, favoritesCount, palette) {
        mutableStateOf<Bitmap?>(null)
    }
    var rendering by remember { mutableStateOf(true) }
    LaunchedEffect(events.size, favoritesCount, palette) {
        rendering = true
        report = withContext(Dispatchers.Default) {
            renderListeningReport(events, favoritesCount, palette)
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
                "听歌报告长图", fontSize = 20.sp, lineHeight = 26.sp,
                fontWeight = FontWeight.Bold, color = c.ink,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier.fillMaxWidth().heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.TopCenter,
            ) {
                when {
                    rendering -> CircularProgressIndicator(
                        Modifier.size(28.dp).padding(top = 40.dp),
                        color = c.ink, strokeWidth = 2.5.dp,
                    )
                    report != null -> Image(
                        bitmap = report!!.asImageBitmap(),
                        contentDescription = "听歌报告长图预览",
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp)),
                    )
                    else -> Text(
                        "还没有播放记录，听几首歌再来生成报告。",
                        fontSize = 15.sp, lineHeight = 21.sp, color = c.ink2,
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
