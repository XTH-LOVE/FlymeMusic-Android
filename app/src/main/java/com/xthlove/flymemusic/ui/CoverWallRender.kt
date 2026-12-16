package com.xthlove.flymemusic.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import coil.Coil
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** 22 封面拼图墙排版：等格网格 / 大小错落马赛克。 */
enum class CoverWallLayout { GRID, MOSAIC }

data class CoverWallSpec(
    val width: Int,
    val height: Int,
    val cols: Int,
    val layout: CoverWallLayout,
    val gapPx: Int,
    val darkBg: Boolean,
    val title: String, // 空 = 不画标题条
)

data class CoverWallResult(
    val bitmap: Bitmap,
    /** 封面加载失败、用占位图代替的张数（如实告诉用户）。 */
    val placeholderCount: Int,
    /** 实际拼进去的张数（马赛克格子满了会少于选中数）。 */
    val placedCount: Int,
)

private val placeholderHues = listOf(
    intArrayOf(0xFFB9C9DC.toInt(), 0xFF8FA6BE.toInt()),
    intArrayOf(0xFFBFDCCB.toInt(), 0xFF93BBA4.toInt()),
    intArrayOf(0xFFF0DCC0.toInt(), 0xFFD9BE97.toInt()),
    intArrayOf(0xFFD5CDE8.toInt(), 0xFFAEA1CC.toInt()),
    intArrayOf(0xFFF0CFD6.toInt(), 0xFFD3A3B0.toInt()),
    intArrayOf(0xFFBFE0DB.toInt(), 0xFF94BDB7.toInt()),
)

/**
 * 渲染拼图墙壁纸。封面逐张真实加载（收藏自带 coverUrl 优先，
 * 没有的经 GdApi.picUrl 补，Coil 解码到瓦片尺寸）；加载失败的
 * 用与列表一致的取色渐变 + 首字占位并计数，绝不拿别的图冒充。
 * 最多拼 60 张（调用方已截断并提示），避免大图内存爆掉。
 */
suspend fun renderCoverWall(
    context: Context,
    vm: AppViewModel,
    tracks: List<Track>,
    spec: CoverWallSpec,
): CoverWallResult = withContext(Dispatchers.IO) {
    val titleH = if (spec.title.isBlank()) 0 else (spec.height * 0.09f).toInt()
    val availH = spec.height - titleH
    val tilePx = max(240, spec.width / spec.cols * 2)

    // 分批并行加载封面（每批 8 张），失败记 null 走占位
    val bitmaps = arrayOfNulls<Bitmap>(tracks.size)
    tracks.indices.chunked(8).forEach { batch ->
        coroutineScope {
            batch.map { i ->
                async {
                    bitmaps[i] = loadCover(context, vm, tracks[i], tilePx)
                }
            }.awaitAll()
        }
    }
    val placeholderCount = bitmaps.count { it == null }

    val out = Bitmap.createBitmap(spec.width, spec.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val bg = if (spec.darkBg) 0xFF111114.toInt() else 0xFFF3F4F6.toInt()
    canvas.drawColor(bg)

    val placed = when (spec.layout) {
        CoverWallLayout.GRID -> drawGrid(canvas, tracks, bitmaps, spec, availH)
        CoverWallLayout.MOSAIC -> drawMosaic(canvas, tracks, bitmaps, spec, availH)
    }

    if (titleH > 0) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = if (spec.darkBg) 0xFFF2F2F4.toInt() else 0xFF111114.toInt()
        paint.textAlign = Paint.Align.CENTER
        paint.isFakeBoldText = true
        paint.textSize = titleH * 0.34f
        canvas.drawText(
            spec.title, spec.width / 2f,
            spec.height - titleH * 0.52f, paint,
        )
        paint.isFakeBoldText = false
        paint.textSize = titleH * 0.22f
        paint.alpha = 170
        canvas.drawText(
            "Flyme Music · $placed 张封面", spec.width / 2f,
            spec.height - titleH * 0.18f, paint,
        )
    }
    CoverWallResult(out, placeholderCount, placed)
}

private suspend fun loadCover(
    context: Context, vm: AppViewModel, track: Track, sizePx: Int,
): Bitmap? {
    // 不调 vm.coverOf：它维护主线程封面缓存，页面已在主线程把缓存
    // 封面填进 track.coverUrl；这里只走 coverUrl / GdApi.picUrl 补图
    val url = track.coverUrl
        .ifBlank { try { vm.gd.picUrl(track, 600) ?: "" } catch (_: Exception) { "" } }
    if (url.isBlank()) return null
    return try {
        val req = ImageRequest.Builder(context).data(url)
            .allowHardware(false).size(sizePx).build()
        val result = Coil.imageLoader(context).execute(req)
        (result as? SuccessResult)?.drawable?.let {
            (it as? android.graphics.drawable.BitmapDrawable)?.bitmap
        }
    } catch (_: Exception) {
        null
    }
}

/** 等格网格：行数按张数推，瓦片填满画面（矩形裁切，不留空行）。 */
private fun drawGrid(
    canvas: Canvas, tracks: List<Track>, bitmaps: Array<Bitmap?>,
    spec: CoverWallSpec, availH: Int,
): Int {
    if (tracks.isEmpty()) return 0
    val rows = ceil(tracks.size.toDouble() / spec.cols).toInt().coerceAtLeast(1)
    val tileW = spec.width.toFloat() / spec.cols
    val tileH = availH.toFloat() / rows
    tracks.forEachIndexed { i, track ->
        val col = i % spec.cols
        val row = i / spec.cols
        val rect = RectF(
            col * tileW + spec.gapPx / 2f, row * tileH + spec.gapPx / 2f,
            (col + 1) * tileW - spec.gapPx / 2f,
            (row + 1) * tileH - spec.gapPx / 2f,
        )
        drawTile(canvas, bitmaps[i], track, rect)
    }
    return tracks.size
}

/**
 * 马赛克：单位格占用图 + 跨格图案轮换（2×2 大图、1×2/2×1 长图、
 * 1×1 小图），逐张找第一个放得下的位置；放不下大跨格自动降为
 * 1×1，格子全满则停（placedCount 如实回报）。空余格子留底色。
 */
private fun drawMosaic(
    canvas: Canvas, tracks: List<Track>, bitmaps: Array<Bitmap?>,
    spec: CoverWallSpec, availH: Int,
): Int {
    if (tracks.isEmpty()) return 0
    val cols = spec.cols.coerceAtLeast(3)
    // 图案平均占格约 1.7，据此推行数，让画面大致填满
    val rows = ceil(tracks.size * 1.7 / cols).toInt().coerceAtLeast(2)
    val unitW = spec.width.toFloat() / cols
    val unitH = availH.toFloat() / rows
    val occupied = Array(rows) { BooleanArray(cols) }
    val pattern = listOf(
        2 to 2, 1 to 1, 1 to 1, 1 to 2, 1 to 1,
        2 to 1, 1 to 1, 1 to 1, 2 to 2, 1 to 1,
    )

    fun fits(r: Int, c: Int, rs: Int, cs: Int): Boolean {
        if (r + rs > rows || c + cs > cols) return false
        for (y in r until r + rs) for (x in c until c + cs) {
            if (occupied[y][x]) return false
        }
        return true
    }

    var placed = 0
    for ((i, track) in tracks.withIndex()) {
        var (cs, rs) = pattern[i % pattern.size]
        var spot: Pair<Int, Int>? = null
        // 先按图案跨格找，找不到降 1×1 再找
        for (attempt in 0..1) {
            if (attempt == 1) { cs = 1; rs = 1 }
            outer@ for (r in 0 until rows) {
                for (c in 0 until cols) {
                    if (fits(r, c, rs, cs)) { spot = r to c; break@outer }
                }
            }
            if (spot != null) break
        }
        val (r, c) = spot ?: break
        for (y in r until r + rs) for (x in c until c + cs) occupied[y][x] = true
        val rect = RectF(
            c * unitW + spec.gapPx / 2f, r * unitH + spec.gapPx / 2f,
            (c + cs) * unitW - spec.gapPx / 2f,
            (r + rs) * unitH - spec.gapPx / 2f,
        )
        drawTile(canvas, bitmaps[i], track, rect)
        placed++
    }
    return placed
}

/** 单瓦片：封面居中裁切填满；无封面画渐变 + 歌名首字占位。 */
private fun drawTile(canvas: Canvas, bitmap: Bitmap?, track: Track, rect: RectF) {
    if (rect.width() <= 0 || rect.height() <= 0) return
    if (bitmap != null && bitmap.width > 0 && bitmap.height > 0) {
        val scale = max(rect.width() / bitmap.width, rect.height() / bitmap.height)
        val srcW = (rect.width() / scale).toInt().coerceIn(1, bitmap.width)
        val srcH = (rect.height() / scale).toInt().coerceIn(1, bitmap.height)
        val srcX = (bitmap.width - srcW) / 2
        val srcY = (bitmap.height - srcH) / 2
        canvas.drawBitmap(
            bitmap,
            Rect(srcX, srcY, srcX + srcW, srcY + srcH),
            rect,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )
    } else {
        val colors = placeholderHues[
            (track.name.hashCode() and 0x7fffffff) % placeholderHues.size
        ]
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            colors[0], colors[1], Shader.TileMode.CLAMP,
        )
        canvas.drawRect(rect, paint)
        paint.shader = null
        paint.color = 0xE6FFFFFF.toInt()
        paint.textAlign = Paint.Align.CENTER
        paint.isFakeBoldText = true
        paint.textSize = min(rect.width(), rect.height()) * 0.42f
        val fm = paint.fontMetrics
        canvas.drawText(
            track.name.take(1).ifBlank { "♪" },
            rect.centerX(), rect.centerY() - (fm.ascent + fm.descent) / 2, paint,
        )
    }
}
