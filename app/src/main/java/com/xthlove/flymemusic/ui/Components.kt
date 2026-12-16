package com.xthlove.flymemusic.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.formatDuration


// ---------------- 细线图标系统（自绘矢量，统一语言） ----------------
// 参考细线图标的克制感自绘：24 单位网格、线宽约 1.8dp（随图标
// 尺寸开方缩放，大图标不笨重、小图标不发虚）、圆角端点与转角。
// 播放/暂停/切歌用圆角填充形（细线描边会显空），其余皆描边。

enum class FineGlyph {
    Play, Pause, Next, Prev, Repeat, RepeatOne, Shuffle, Sequence, Queue,
    Heart, HeartFill, More, MoreVert, ChevronDown, ChevronUp, ChevronLeft,
    Search, Eq, Comment, Sparkle, Translate, Abc, Close, Check, Download,
    Clock, Library, Chart, Person, Explore, Plus, Refresh, Mic, Sliders,
    Moon, Gauge, Album, Lyrics,
}

/** Material 图标名 → 细线版映射；未映射的返回 null（回退原图标）。 */
fun fineGlyphOf(icon: ImageVector): FineGlyph? = when (icon.name) {
    "Filled.PlayArrow", "Outlined.PlayArrow" -> FineGlyph.Play
    "Filled.Pause", "Outlined.Pause" -> FineGlyph.Pause
    "Filled.SkipNext", "Outlined.SkipNext" -> FineGlyph.Next
    "Filled.SkipPrevious", "Outlined.SkipPrevious" -> FineGlyph.Prev
    "Filled.Favorite", "Outlined.Favorite" -> FineGlyph.HeartFill
    "Outlined.FavoriteBorder" -> FineGlyph.Heart
    "Outlined.MoreHoriz", "Filled.MoreHoriz" -> FineGlyph.More
    "Outlined.MoreVert", "Filled.MoreVert" -> FineGlyph.MoreVert
    "Outlined.KeyboardArrowDown", "Outlined.ExpandMore" -> FineGlyph.ChevronDown
    "Outlined.ExpandLess", "Outlined.KeyboardArrowUp" -> FineGlyph.ChevronUp
    "Outlined.ArrowBack", "Outlined.KeyboardArrowLeft" -> FineGlyph.ChevronLeft
    "Outlined.Search", "Filled.Search" -> FineGlyph.Search
    "Outlined.GraphicEq", "Outlined.Equalizer" -> FineGlyph.Eq
    "Outlined.Comment", "Outlined.ModeComment" -> FineGlyph.Comment
    "Outlined.AutoAwesome" -> FineGlyph.Sparkle
    "Outlined.Translate" -> FineGlyph.Translate
    "Outlined.Abc" -> FineGlyph.Abc
    "Outlined.Close", "Filled.Close" -> FineGlyph.Close
    "Filled.Check", "Outlined.Check", "Outlined.CheckCircle" -> FineGlyph.Check
    "Outlined.Download", "Filled.Download" -> FineGlyph.Download
    "Outlined.Schedule", "Outlined.History", "Outlined.Timer" -> FineGlyph.Clock
    "Outlined.LibraryMusic", "Filled.LibraryMusic" -> FineGlyph.Library
    "Outlined.BarChart", "Filled.BarChart" -> FineGlyph.Chart
    "Outlined.Person", "Filled.Person" -> FineGlyph.Person
    "Outlined.Explore", "Filled.Explore" -> FineGlyph.Explore
    "Outlined.Add", "Filled.Add" -> FineGlyph.Plus
    "Outlined.Refresh" -> FineGlyph.Refresh
    "Outlined.Mic", "Filled.Mic" -> FineGlyph.Mic
    "Outlined.Tune" -> FineGlyph.Sliders
    "Outlined.Bedtime" -> FineGlyph.Moon
    "Outlined.Speed" -> FineGlyph.Gauge
    "Outlined.Album" -> FineGlyph.Album
    "Outlined.Lyrics" -> FineGlyph.Lyrics
    "Outlined.QueueMusic", "Filled.QueueMusic" -> FineGlyph.Queue
    "Outlined.Repeat", "Filled.Repeat" -> FineGlyph.Repeat
    "Outlined.RepeatOne", "Filled.RepeatOne" -> FineGlyph.RepeatOne
    "Outlined.Shuffle", "Filled.Shuffle" -> FineGlyph.Shuffle
    "Outlined.TrendingFlat" -> FineGlyph.Sequence
    else -> null
}

@Composable
fun FineIcon(glyph: FineGlyph, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val u = size.minDimension / 24f
        fun pt(x: Float, y: Float) = Offset(x * u, y * u)
        // 线宽约 1.8dp，随尺寸开方缩放
        val boxDp = size.minDimension / density
        val w = (1.8f * kotlin.math.sqrt(boxDp / 24f)).dp.toPx()
        val soft = tint.copy(alpha = tint.alpha * 0.5f)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: Color = tint, width: Float = w) =
            drawLine(color, pt(x1, y1), pt(x2, y2), strokeWidth = width, cap = StrokeCap.Round)
        fun poly(points: List<Pair<Float, Float>>, color: Color = tint, width: Float = w) {
            val path = Path().apply {
                moveTo(points[0].first * u, points[0].second * u)
                for (i in 1 until points.size) lineTo(points[i].first * u, points[i].second * u)
            }
            drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        fun filledRound(path: Path) {
            drawPath(path, tint)
            drawPath(path, tint, style = Stroke(w * 0.85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        fun triangle(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) =
            filledRound(Path().apply {
                moveTo(x1 * u, y1 * u); lineTo(x2 * u, y2 * u); lineTo(x3 * u, y3 * u); close()
            })
        fun circle(cx: Float, cy: Float, r: Float, color: Color = tint, width: Float = w) =
            drawCircle(color, r * u, pt(cx, cy), style = Stroke(width))
        fun dot(cx: Float, cy: Float, r: Float = 1.35f, color: Color = tint) =
            drawCircle(color, r * u, pt(cx, cy))
        fun arcArrow(cx: Float, cy: Float, r: Float, startDeg: Float, sweepDeg: Float) {
            drawArc(
                tint, startAngle = startDeg, sweepAngle = sweepDeg, useCenter = false,
                topLeft = pt(cx - r, cy - r), size = Size(r * 2 * u, r * 2 * u),
                style = Stroke(w, cap = StrokeCap.Round),
            )
            val end = Math.toRadians((startDeg + sweepDeg).toDouble())
            val tipX = cx + r * kotlin.math.cos(end).toFloat()
            val tipY = cy + r * kotlin.math.sin(end).toFloat()
            // 箭头两翼：自尖端沿切线反方向 ±38°
            val tangent = end + Math.PI / 2
            for (sign in listOf(1.0, -1.0)) {
                val a = tangent + Math.PI + sign * Math.toRadians(38.0)
                line(
                    tipX, tipY,
                    tipX + 3.1f * kotlin.math.cos(a).toFloat(),
                    tipY + 3.1f * kotlin.math.sin(a).toFloat(),
                )
            }
        }
        when (glyph) {
            FineGlyph.Play -> triangle(8.4f, 6.1f, 18.4f, 12f, 8.4f, 17.9f)
            FineGlyph.Pause -> {
                drawRoundRect(tint, pt(7.1f, 5.9f), Size(3.1f * u, 12.2f * u), CornerRadius(1.55f * u))
                drawRoundRect(tint, pt(13.8f, 5.9f), Size(3.1f * u, 12.2f * u), CornerRadius(1.55f * u))
            }
            FineGlyph.Next -> {
                triangle(5.4f, 6.4f, 13.9f, 12f, 5.4f, 17.6f)
                drawRoundRect(tint, pt(16.1f, 6.4f), Size(2.6f * u, 11.2f * u), CornerRadius(1.3f * u))
            }
            FineGlyph.Prev -> {
                triangle(18.6f, 6.4f, 10.1f, 12f, 18.6f, 17.6f)
                drawRoundRect(tint, pt(5.3f, 6.4f), Size(2.6f * u, 11.2f * u), CornerRadius(1.3f * u))
            }
            FineGlyph.Repeat -> { arcArrow(12f, 12f, 6.4f, 195f, 145f); arcArrow(12f, 12f, 6.4f, 15f, 145f) }
            FineGlyph.RepeatOne -> {
                arcArrow(12f, 12f, 6.4f, 195f, 145f); arcArrow(12f, 12f, 6.4f, 15f, 145f)
                poly(listOf(10.6f to 9.8f, 12.2f to 8.9f, 12.2f to 15.1f))
            }
            FineGlyph.Shuffle -> {
                val p1 = Path().apply {
                    moveTo(4.5f * u, 7f * u)
                    cubicTo(10f * u, 7f * u, 14f * u, 17f * u, 19f * u, 17f * u)
                }
                val p2 = Path().apply {
                    moveTo(4.5f * u, 17f * u)
                    cubicTo(10f * u, 17f * u, 14f * u, 7f * u, 19f * u, 7f * u)
                }
                drawPath(p1, soft, style = Stroke(w, cap = StrokeCap.Round))
                drawPath(p2, tint, style = Stroke(w, cap = StrokeCap.Round))
                poly(listOf(16.4f to 4.4f, 19.2f to 7f, 16.4f to 9.6f))
                poly(listOf(16.4f to 14.4f, 19.2f to 17f, 16.4f to 19.6f), color = soft)
            }
            FineGlyph.Sequence -> {
                line(4.5f, 7.5f, 13f, 7.5f, soft); line(4.5f, 16.5f, 13f, 16.5f, soft)
                line(4.5f, 12f, 18.5f, 12f)
                poly(listOf(14.8f to 8.6f, 18.6f to 12f, 14.8f to 15.4f))
            }
            FineGlyph.Queue -> {
                // 参考图样式：左上小三角 + 右侧三条横线（线更粗、更实）
                triangle(3.6f, 4.6f, 9.2f, 7.6f, 3.6f, 10.6f)
                line(11.4f, 7.6f, 20.6f, 7.6f, width = w * 1.25f)
                line(3.6f, 13.4f, 20.6f, 13.4f, width = w * 1.25f)
                line(3.6f, 19.2f, 20.6f, 19.2f, width = w * 1.25f)
            }
            FineGlyph.Heart, FineGlyph.HeartFill -> {
                val heart = Path().apply {
                    moveTo(12f * u, 19.8f * u)
                    cubicTo(7.2f * u, 16.4f * u, 4.2f * u, 13.3f * u, 4.2f * u, 9.8f * u)
                    cubicTo(4.2f * u, 7.1f * u, 6.2f * u, 5.2f * u, 8.6f * u, 5.2f * u)
                    cubicTo(10.1f * u, 5.2f * u, 11.4f * u, 6f * u, 12f * u, 7.1f * u)
                    cubicTo(12.6f * u, 6f * u, 13.9f * u, 5.2f * u, 15.4f * u, 5.2f * u)
                    cubicTo(17.8f * u, 5.2f * u, 19.8f * u, 7.1f * u, 19.8f * u, 9.8f * u)
                    cubicTo(19.8f * u, 13.3f * u, 16.8f * u, 16.4f * u, 12f * u, 19.8f * u)
                    close()
                }
                if (glyph == FineGlyph.HeartFill) filledRound(heart)
                else drawPath(heart, tint, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            FineGlyph.More -> { dot(5.8f, 12f); dot(12f, 12f); dot(18.2f, 12f) }
            FineGlyph.MoreVert -> { dot(12f, 5.8f); dot(12f, 12f); dot(12f, 18.2f) }
            FineGlyph.ChevronDown -> poly(listOf(6f to 9.2f, 12f to 15.2f, 18f to 9.2f))
            FineGlyph.ChevronUp -> poly(listOf(6f to 14.8f, 12f to 8.8f, 18f to 14.8f))
            FineGlyph.ChevronLeft -> poly(listOf(14.8f to 5.5f, 8.8f to 12f, 14.8f to 18.5f))
            FineGlyph.Search -> { circle(10.6f, 10.6f, 6.1f); line(15.2f, 15.2f, 20f, 20f) }
            FineGlyph.Eq -> {
                line(6.5f, 9.5f, 6.5f, 14.5f); line(12f, 5.8f, 12f, 18.2f); line(17.5f, 8.2f, 17.5f, 15.8f)
                dot(6.5f, 17.6f, 1.15f, soft); dot(17.5f, 5.4f, 1.15f, soft)
            }
            FineGlyph.Comment -> {
                drawRoundRect(
                    tint, pt(4.5f, 5.2f), Size(15f * u, 11f * u), CornerRadius(3.6f * u),
                    style = Stroke(w),
                )
                poly(listOf(8.6f to 16f, 8.2f to 19.8f, 12.4f to 16.2f))
            }
            FineGlyph.Sparkle -> {
                val star = Path().apply {
                    moveTo(11f * u, 4.5f * u)
                    cubicTo(11.9f * u, 8.6f * u, 14f * u, 10.7f * u, 18f * u, 11.6f * u)
                    cubicTo(14f * u, 12.5f * u, 11.9f * u, 14.6f * u, 11f * u, 18.6f * u)
                    cubicTo(10.1f * u, 14.6f * u, 8f * u, 12.5f * u, 4f * u, 11.6f * u)
                    cubicTo(8f * u, 10.7f * u, 10.1f * u, 8.6f * u, 11f * u, 4.5f * u)
                    close()
                }
                drawPath(star, tint, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
                dot(18.6f, 5.6f, 1.2f, soft)
            }
            FineGlyph.Translate -> {
                circle(12f, 12f, 8f)
                drawOval(tint.copy(alpha = tint.alpha * 0.65f), pt(8.2f, 4f), Size(7.6f * u, 16f * u), style = Stroke(w * 0.85f))
                line(4.4f, 12f, 19.6f, 12f, soft, w * 0.85f)
            }
            FineGlyph.Abc -> {
                poly(listOf(6.8f to 18.2f, 12f to 5.8f, 17.2f to 18.2f))
                line(9.1f, 13.8f, 14.9f, 13.8f)
            }
            FineGlyph.Close -> { line(6.5f, 6.5f, 17.5f, 17.5f); line(17.5f, 6.5f, 6.5f, 17.5f) }
            FineGlyph.Check -> poly(listOf(5f to 12.6f, 10f to 17.6f, 19f to 7.2f))
            FineGlyph.Download -> {
                line(12f, 4.5f, 12f, 14.8f)
                poly(listOf(8f to 11.2f, 12f to 15.2f, 16f to 11.2f))
                poly(listOf(5f to 16.8f, 5f to 19.5f, 19f to 19.5f, 19f to 16.8f), color = soft)
            }
            FineGlyph.Clock -> {
                circle(12f, 12f, 8.2f)
                poly(listOf(12f to 7.6f, 12f to 12f, 15.4f to 14f))
            }
            FineGlyph.Library -> {
                line(5f, 6f, 5f, 18f, soft)
                circle(9.6f, 17.4f, 2.9f)
                line(12.5f, 17.4f, 12.5f, 6f)
                val flag = Path().apply {
                    moveTo(12.5f * u, 6f * u)
                    quadraticBezierTo(16.5f * u, 6.6f * u, 17.8f * u, 9.6f * u)
                }
                drawPath(flag, tint, style = Stroke(w, cap = StrokeCap.Round))
            }
            FineGlyph.Chart -> {
                line(4.5f, 19.5f, 19.5f, 19.5f, soft)
                line(7.5f, 16.5f, 7.5f, 11f, tint, w * 1.25f)
                line(12f, 16.5f, 12f, 6.5f, tint, w * 1.25f)
                line(16.5f, 16.5f, 16.5f, 13.5f, soft, w * 1.25f)
            }
            FineGlyph.Person -> {
                circle(12f, 8.6f, 3.7f)
                drawArc(
                    tint, startAngle = 180f, sweepAngle = 180f, useCenter = false,
                    topLeft = pt(4.8f, 12.4f), size = Size(14.4f * u, 13f * u),
                    style = Stroke(w, cap = StrokeCap.Round),
                )
            }
            FineGlyph.Explore -> {
                circle(12f, 12f, 8.4f)
                val needle = Path().apply {
                    moveTo(15.6f * u, 8.4f * u); lineTo(13.3f * u, 13.3f * u)
                    lineTo(8.4f * u, 15.6f * u); lineTo(10.7f * u, 10.7f * u); close()
                }
                drawPath(needle, tint, style = Stroke(w * 0.9f, join = StrokeJoin.Round))
                dot(12f, 12f, 0.95f)
            }
            FineGlyph.Plus -> { line(12f, 5.5f, 12f, 18.5f); line(5.5f, 12f, 18.5f, 12f) }
            FineGlyph.Refresh -> arcArrow(12f, 12f, 7f, 60f, 280f)
            FineGlyph.Mic -> {
                drawRoundRect(
                    tint, pt(9.4f, 3.8f), Size(5.2f * u, 10.6f * u), CornerRadius(2.6f * u),
                    style = Stroke(w),
                )
                drawArc(
                    tint, startAngle = 0f, sweepAngle = 180f, useCenter = false,
                    topLeft = pt(6.2f, 8.4f), size = Size(11.6f * u, 11.6f * u),
                    style = Stroke(w, cap = StrokeCap.Round),
                )
                line(12f, 20f, 12f, 21.6f)
            }
            FineGlyph.Sliders -> {
                line(4.5f, 8f, 19.5f, 8f, soft); line(4.5f, 16f, 19.5f, 16f, soft)
                circle(15.5f, 8f, 2.5f); circle(8.5f, 16f, 2.5f)
            }
            FineGlyph.Moon -> {
                val moon = Path().apply {
                    moveTo(19.5f * u, 15.5f * u)
                    cubicTo(16.8f * u, 17.8f * u, 12.6f * u, 17.4f * u, 9.8f * u, 14.6f * u)
                    cubicTo(7f * u, 11.8f * u, 6.6f * u, 7.6f * u, 8.9f * u, 4.9f * u)
                    cubicTo(6.2f * u, 6.4f * u, 4.6f * u, 9.3f * u, 4.6f * u, 12.4f * u)
                    cubicTo(4.6f * u, 16.9f * u, 8.2f * u, 20.2f * u, 12.6f * u, 20.2f * u)
                    cubicTo(15.4f * u, 20.2f * u, 18f * u, 18.4f * u, 19.5f * u, 15.5f * u)
                    close()
                }
                drawPath(moon, tint, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            FineGlyph.Gauge -> {
                drawArc(
                    tint, startAngle = 150f, sweepAngle = 240f, useCenter = false,
                    topLeft = pt(4.2f, 4.2f), size = Size(15.6f * u, 15.6f * u),
                    style = Stroke(w, cap = StrokeCap.Round),
                )
                line(12f, 12f, 15.8f, 8.2f)
                dot(12f, 12f, 1.2f)
            }
            FineGlyph.Album -> { circle(12f, 12f, 8.2f); circle(12f, 12f, 3f, soft, w * 0.85f); dot(12f, 12f, 0.9f) }
            FineGlyph.Lyrics -> {
                line(5f, 7f, 15f, 7f); line(5f, 11.5f, 19f, 11.5f, soft); line(5f, 16f, 12.5f, 16f)
                dot(17.6f, 16.8f, 1.5f)
            }
        }
    }
}

/** 共享按钮的图标渲染：能映射的走细线版，否则回退 Material 图标。 */
@Composable
fun FineOrMaterialIcon(icon: ImageVector, tint: Color, sizeDp: Int) {
    val glyph = fineGlyphOf(icon)
    if (glyph != null) {
        FineIcon(glyph, tint, Modifier.size(sizeDp.dp).clearAndSetSemantics { })
    } else {
        Icon(icon, null, tint = tint, modifier = Modifier.size(sizeDp.dp))
    }
}

/**
 * 细线玻璃圆钮（播放控制 / 功能行专用）：浅色透明玻璃面 + 高光描边 +
 * 柔影，选中态是克制的取色晕染而非实色块；按压缩放细腻。
 * visualSize 决定大小节奏（主播放 72 / 切歌 52 / 模式队列 42），
 * touchSize 保证触摸目标。
 */
@Composable
fun FineGlassButton(
    glyph: FineGlyph,
    desc: String,
    visualSize: Int = 44,
    touchSize: Int = 48,
    iconSize: Int = 22,
    active: Boolean = false,
    tint: Color,
    activeTint: Color = tint,
    wash: Color? = null,
    haptic: Boolean = true,
    pressScale: Float = 0.92f,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier.size(touchSize.dp).flymeClickable(
            desc, selected = if (active) true else null,
            haptic = haptic, pressScale = pressScale, onClick = onClick,
        ),
        contentAlignment = Alignment.Center,
    ) {
        val face = when {
            active && wash != null -> Brush.verticalGradient(
                listOf(wash.copy(alpha = 0.30f), wash.copy(alpha = 0.18f))
            )
            c.dark -> Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.13f), Color.White.copy(alpha = 0.07f))
            )
            else -> Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.58f), Color.White.copy(alpha = 0.34f))
            )
        }
        Box(
            Modifier.size(visualSize.dp)
                .shadow(10.dp, CircleShape, ambientColor = Color(0x12111114), spotColor = Color(0x12111114))
                .shadow(2.dp, CircleShape, ambientColor = Color(0x0D111114), spotColor = Color(0x0D111114))
                .clip(CircleShape)
                .background(face)
                .border(
                    0.75.dp,
                    if (active && wash != null) wash.copy(alpha = 0.35f)
                    else Color.White.copy(alpha = if (c.dark) 0.20f else 0.65f),
                    CircleShape,
                )
                .clearAndSetSemantics { },
            contentAlignment = Alignment.Center,
        ) {
            FineIcon(
                glyph, if (active) activeTint else tint,
                Modifier.size(iconSize.dp),
            )
        }
    }
}


/** 内容卡：近白 92%、26dp 圆角、柔阴影、发丝边。onClick 时带读屏角色与触觉。 */
@Composable
fun FlymeCard(
    modifier: Modifier = Modifier,
    radius: Int = 26,
    onClick: (() -> Unit)? = null,
    clickLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalFlyme.current
    // 点击修饰符排在阴影/背景之前，按压缩放才能带着整张卡一起缩
    var m = modifier
    if (onClick != null) {
        m = if (clickLabel != null) m.flymeClickable(clickLabel, pressScale = 0.985f, mergeDescendants = false, onClick = onClick)
        else m.clickable { onClick() }
    }
    m = m
        .shadow(14.dp, RoundedCornerShape(radius.dp), ambientColor = Color(0x0D111114), spotColor = Color(0x0D111114))
        .shadow(3.dp, RoundedCornerShape(radius.dp), ambientColor = Color(0x0A111114), spotColor = Color(0x0A111114))
        .clip(RoundedCornerShape(radius.dp))
        .background(c.surface)
        .border(0.5.dp, c.highlightBorderBrush(), RoundedCornerShape(radius.dp))
    Column(m, content = content)
}

/**
 * 玻璃控件面（只用于控件层）：顶部高光渐变面 + 高光渐变描边 + 双层柔影
 * （大范围环境影 + 近距离接触影），不再是纯色平涂。
 */
@Composable
fun Modifier.glass(radius: Int = 999): Modifier {
    val c = LocalFlyme.current
    val shape = RoundedCornerShape(radius.dp)
    return this
        .shadow(14.dp, shape, ambientColor = Color(0x0F111114), spotColor = Color(0x0F111114))
        .shadow(3.dp, shape, ambientColor = Color(0x0C111114), spotColor = Color(0x0C111114))
        .clip(shape)
        .background(c.glassBrush())
        .border(0.75.dp, c.highlightBorderBrush(), shape)
}

/**
 * 玻璃圆钮：视觉 44dp、触摸目标 48dp，desc 即读屏标签。
 * 高光渐变玻璃面 + 双层柔影 + 21dp 线条图标；active 时墨色渐变填充 + 白图标，
 * 读屏报选中态。纯图标无下方文字。
 */
@Composable
fun GlassCircleButton(
    icon: ImageVector,
    desc: String,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    Box(
        Modifier.size(48.dp).flymeClickable(desc, selected = if (active) true else null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(44.dp)
                .then(
                    if (active) Modifier
                        .shadow(12.dp, CircleShape, ambientColor = Color(0x2E111114), spotColor = Color(0x2E111114))
                        .shadow(3.dp, CircleShape, ambientColor = Color(0x1F111114), spotColor = Color(0x1F111114))
                        .clip(CircleShape)
                        .background(c.selectedBrush(tint))
                        .border(0.75.dp, c.highlightBorderBrush(), CircleShape)
                    else Modifier.glass(999),
                )
                .clearAndSetSemantics { },
            contentAlignment = Alignment.Center,
        ) {
            FineOrMaterialIcon(icon, if (active) c.onInk else c.ink, 21)
        }
    }
}

/**
 * 次级小圆钮（收藏/更多/复制/关闭等）：inset 渐变面 + 发丝高光边，
 * 视觉 [visualSize]、触摸 [touchSize]；active 时墨色渐变填充 + 白图标。
 * 纯图标，desc 即读屏标签。
 */
@Composable
fun InsetIconButton(
    icon: ImageVector,
    desc: String,
    visualSize: Int = 36,
    touchSize: Int = 48,
    iconSize: Int = 18,
    active: Boolean = false,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    val globalTint = LocalGlobalTint.current
    Box(
        Modifier.size(touchSize.dp)
            .flymeClickable(desc, selected = if (active) true else null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(visualSize.dp)
                .shadow(
                    if (active) 8.dp else 2.dp, CircleShape,
                    ambientColor = Color(0x14111114), spotColor = Color(0x14111114),
                )
                .clip(CircleShape)
                .background(if (active) c.selectedBrush(globalTint) else c.insetBrush())
                .border(0.5.dp, c.highlightBorderBrush(), CircleShape)
                .clearAndSetSemantics { },
            contentAlignment = Alignment.Center,
        ) {
            FineOrMaterialIcon(icon, tint ?: if (active) c.onInk else c.ink2, iconSize)
        }
    }
}

/** 墨色主圆钮（播放/发送等）：墨色渐变 + 高光描边 + 双层阴影，纯图标。 */
@Composable
fun InkCircleButton(
    icon: ImageVector,
    desc: String,
    size: Int = 44,
    iconSize: Int = 24,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    Box(
        Modifier.size(size.dp).flymeClickable(desc, onClick = onClick)
            .shadow(14.dp, CircleShape, ambientColor = Color(0x33111114), spotColor = Color(0x33111114))
            .shadow(3.dp, CircleShape, ambientColor = Color(0x1F111114), spotColor = Color(0x1F111114))
            .clip(CircleShape)
            .background(c.selectedBrush(tint))
            .border(0.75.dp, c.highlightBorderBrush(), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        FineOrMaterialIcon(icon, c.onInk, iconSize)
    }
}

@Composable
fun SectionTitle(title: String, action: String? = null, onAction: (() -> Unit)? = null) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold, color = c.ink,
            modifier = Modifier.weight(1f))
        if (action != null && onAction != null) {
            // 入口文字保留，但收进 inset 小胶囊，不再是裸文字点按
            Box(
                Modifier.minTouchTarget()
                    .flymeClickable("$title：$action", onClick = onAction),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.clip(RoundedCornerShape(999.dp))
                        .background(c.insetBrush())
                        .border(0.5.dp, c.highlightBorderBrush(), RoundedCornerShape(999.dp))
                        .padding(horizontal = 13.dp, vertical = 7.dp),
                ) {
                    Text(action, fontSize = 13.sp, lineHeight = 17.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink2)
                }
            }
        }
    }
}

/** 44dp 分段胶囊：玻璃轨道 + 选中 lens（墨色渐变，全局取色时带封面色气）；读屏报选中态。 */
@Composable
fun SegmentedControl(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    Row(
        Modifier.fillMaxWidth().height(44.dp).glass(999).padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { i, label ->
            val active = i == selected
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .flymeClickable(label, role = Role.Tab, selected = active) { onSelect(i) }
                    .then(
                        if (active) Modifier
                            .shadow(6.dp, RoundedCornerShape(999.dp),
                                ambientColor = Color(0x2E111114), spotColor = Color(0x2E111114))
                            .clip(RoundedCornerShape(999.dp))
                            .background(c.selectedBrush(tint))
                            .border(0.75.dp, c.highlightBorderBrush(), RoundedCornerShape(999.dp))
                        else Modifier.clip(RoundedCornerShape(999.dp)),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, fontSize = 15.sp, lineHeight = 19.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) c.onInk else c.ink2)
            }
        }
    }
}

/** 38dp 筛选 chips：选中渐变填充（全局取色时带封面色气）+轻阴影，未选近白玻璃+高光发丝边。 */
@Composable
fun FilterChips(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEachIndexed { i, label ->
            val active = i == selected
            Box(
                Modifier.height(38.dp)
                    .flymeClickable(label, role = Role.Tab, selected = active) { onSelect(i) }
                    .shadow(
                        if (active) 8.dp else 3.dp, RoundedCornerShape(999.dp),
                        ambientColor = Color(0x1A111114), spotColor = Color(0x1A111114),
                    )
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (active) c.selectedBrush(tint) else c.glassBrush())
                    .border(0.5.dp, c.highlightBorderBrush(), RoundedCornerShape(999.dp))
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, fontSize = 14.sp, lineHeight = 18.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) c.onInk else c.ink2)
            }
        }
    }
}

private val coverHues = listOf(
    listOf(Color(0xFFB9C9DC), Color(0xFF8FA6BE)),
    listOf(Color(0xFFBFDCCB), Color(0xFF93BBA4)),
    listOf(Color(0xFFF0DCC0), Color(0xFFD9BE97)),
    listOf(Color(0xFFD5CDE8), Color(0xFFAEA1CC)),
    listOf(Color(0xFFF0CFD6), Color(0xFFD3A3B0)),
    listOf(Color(0xFFBFE0DB), Color(0xFF94BDB7)),
)

/**
 * 封面图：按显示尺寸分桶请求/缓存（列表 160px、详情 360px、大图 720px），
 * 避免列表行解码原图；内存/磁盘缓存由 FlymeTheme 的全局 ImageLoader 管理。
 * 装饰性图片（行内已有歌名文字），读屏跳过。
 */
@Composable
fun CoverImage(url: String, name: String, size: Int, radius: Int = 12) {
    val colors = coverHues[(name.hashCode() and 0x7fffffff) % coverHues.size]
    val context = LocalContext.current
    val bucket = when {
        size <= 64 -> 160
        size <= 140 -> 360
        else -> 720
    }
    val request = remember(url, bucket) {
        if (url.isBlank()) null else ImageRequest.Builder(context)
            .data(url)
            .size(bucket)
            .memoryCacheKey("$url@$bucket")
            .diskCacheKey(url)
            .crossfade(150)
            .build()
    }
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape(radius.dp))
            .background(Brush.linearGradient(colors))
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        if (request != null) {
            AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text(name.take(1).ifBlank { "♪" }, color = Color.White.copy(alpha = 0.92f),
                fontSize = (size * 0.42f).sp, lineHeight = (size * 0.55f).sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun TrackRow(
    track: Track,
    coverUrl: String,
    isFavorite: Boolean,
    isCurrent: Boolean = false,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onMore: (() -> Unit)? = null,
) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    val haptics = rememberFlymeHaptics()
    Row(
        Modifier.fillMaxWidth()
            .flymeClickable(
                "播放《${track.name}》，${track.artistText}" +
                    if (isCurrent) "，正在播放" else "",
                pressScale = 0.985f,
                mergeDescendants = false,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(coverUrl, track.name, 48, 10)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(track.name, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold,
                color = if (isCurrent) c.accentColor(tint) else c.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(1.dp))
            Text(
                if (track.album.isNotBlank()) "${track.artistText} · ${track.album}" else track.artistText,
                fontSize = 12.sp, lineHeight = 17.sp, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        // 收藏/更多：36dp inset 圆钮视觉、48dp 触摸；收藏选中墨色填充
        InsetIconButton(
            icon = if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            desc = if (isFavorite) "取消收藏《${track.name}》" else "收藏《${track.name}》",
            active = isFavorite,
            iconSize = 18,
        ) { haptics.success(); onToggleFavorite() }
        if (onMore != null) {
            InsetIconButton(
                icon = Icons.Outlined.MoreHoriz,
                desc = "《${track.name}》的更多操作",
                iconSize = 20,
                onClick = onMore,
            )
        }
    }
}

/**
 * 长歌曲列表的 Lazy 化行集（虚拟化）：每首一个 Lazy item + 稳定 key + contentType，
 * 大歌单/收藏/历史只组合可见行。视觉为分组卡：首行上圆角、末行下圆角、行间发丝线。
 * 用法：在 LazyColumn 内直接 trackRows(...)，不要再 item { Card { tracks.forEach } }。
 */
fun LazyListScope.trackRows(
    tracks: List<Track>,
    coverOf: (Track) -> String,
    isFavorite: (Track) -> Boolean,
    currentKey: String? = null,
    keyPrefix: String = "track",
    onPlay: (Int) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onMore: ((Track) -> Unit)? = null,
) {
    itemsIndexed(
        tracks,
        // 同一首歌可重复出现在歌单里，key 带下标防重复 key 崩溃
        key = { index, track -> "$keyPrefix:$index:${track.key}" },
        contentType = { _, _ -> "track" },
    ) { index, track ->
        val c = LocalFlyme.current
        val shape = RoundedCornerShape(
            topStart = if (index == 0) 26.dp else 0.dp,
            topEnd = if (index == 0) 26.dp else 0.dp,
            bottomStart = if (index == tracks.lastIndex) 26.dp else 0.dp,
            bottomEnd = if (index == tracks.lastIndex) 26.dp else 0.dp,
        )
        Column(
            Modifier.fillMaxWidth().clip(shape).background(c.surface),
        ) {
            TrackRow(
                track = track,
                coverUrl = coverOf(track),
                isFavorite = isFavorite(track),
                isCurrent = track.key == currentKey,
                onClick = { onPlay(index) },
                onToggleFavorite = { onToggleFavorite(track) },
                onMore = onMore?.let { { it(track) } },
            )
            if (index < tracks.lastIndex) {
                Box(
                    Modifier.fillMaxWidth().padding(start = 80.dp, end = 16.dp)
                        .height(0.5.dp).background(c.hairline),
                )
            }
        }
    }
}

/** 兼容旧调用：统一走 EmptyState（图标+入场动效+读屏标签）。 */
@Composable
fun EmptyCard(title: String, hint: String, action: String? = null, onAction: (() -> Unit)? = null) {
    EmptyState(title = title, hint = hint, action = action, onAction = onAction)
}

/** 48dp 墨色主胶囊：渐变填充 + 高光描边 + 双层阴影，按压缩放。 */
@Composable
fun InkPillButton(text: String, onClick: () -> Unit) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    Box(
        Modifier.height(48.dp)
            .flymeClickable(text, onClick = onClick)
            .shadow(14.dp, RoundedCornerShape(999.dp),
                ambientColor = Color(0x2E111114), spotColor = Color(0x2E111114))
            .shadow(3.dp, RoundedCornerShape(999.dp),
                ambientColor = Color(0x1F111114), spotColor = Color(0x1F111114))
            .clip(RoundedCornerShape(999.dp))
            .background(c.selectedBrush(tint))
            .border(0.75.dp, c.highlightBorderBrush(), RoundedCornerShape(999.dp))
            .padding(horizontal = 30.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold,
            color = c.onInk)
    }
}

/** 兼容旧调用：统一走骨架屏（与歌曲行同几何，加载完不跳布局）。 */
@Composable
fun LoadingCard(text: String = "加载中…") {
    TrackSkeletonRows(rows = 4, label = text)
}
