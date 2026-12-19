package com.xthlove.flymemusic.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.Coil
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.posterMadeCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * 歌词海报工坊：选歌（当前播放/最近/收藏）→ 选歌词句（最多 4 句）
 * → 选模板（封面取色驱动）→ 预览 → 保存相册/系统分享。
 * 歌词来自真实歌词数据，无歌词时以歌名作主文案并明说，不编造歌词。
 * 渲染为本地 Canvas 位图（1080px 宽），保存走 MediaStore、
 * 分享走 FileProvider，与 ShareCards 同一通道。
 */

private enum class PosterTemplate(val label: String, val hint: String) {
    DEEP("取色深底", "封面主色渐变底 + 大封面"),
    PAPER("纸感浅色", "暖白纸面 + 墨色字"),
    FULL_COVER("封面全幅", "封面铺满 + 底部歌词"),
    TYPE_CARD("极简字卡", "无封面，只留歌词排版"),
    // 借编辑排版大字留白语言（不抄版式）：空气底与 App 定稿一致
    EDITORIAL("大字留白", "空气底 #F3F4F6，歌词放大左对齐，小封面退后"),
    DOT("黑白点阵", "纯黑底 + Canvas 点阵纹理，红只出现一处"),
    RECEIPT("歌词小票", "纸面等宽字 + 虚线 + 条码，收据形态"),
}

private enum class PosterRatio(val label: String, val height: Int) {
    PORTRAIT("3:4", 1440),
    SQUARE("1:1", 1080),
    STORY("9:16", 1920),
}

private const val MAX_POSTER_LINES = 4

@Composable
fun LyricPosterStudioPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playerState by vm.player.state.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()

    // 候选歌曲：当前播放优先，其后最近播放+收藏去重
    val candidates = remember(playerState.current, recents, favorites) {
        val list = mutableListOf<Track>()
        playerState.current?.let { list.add(it) }
        (recents + favorites).forEach { t ->
            if (list.none { it.key == t.key }) list.add(t)
        }
        list.take(30)
    }
    var selectedKey by remember { mutableStateOf<String?>(null) }
    val track = candidates.firstOrNull { it.key == selectedKey }
        ?: candidates.firstOrNull()
    val isCurrent = track != null && track.key == playerState.current?.key

    // 歌词：当前曲用播放器已加载的；其他歌曲现取真实歌词
    var fetchedLyrics by remember { mutableStateOf<List<LyricLine>>(emptyList()) }
    var lyricsLoading by remember { mutableStateOf(false) }
    var lyricsError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(track?.key, isCurrent) {
        fetchedLyrics = emptyList()
        lyricsError = null
        val t = track ?: return@LaunchedEffect
        if (isCurrent) return@LaunchedEffect
        lyricsLoading = true
        fetchedLyrics = try {
            vm.gd.lyric(t)
        } catch (e: Exception) {
            lyricsError = "这首歌的歌词暂时取不到，可换一首或先播放它"
            emptyList()
        }
        lyricsLoading = false
    }
    val lyrics = if (isCurrent) playerState.lyrics else fetchedLyrics
    val usableLines = remember(lyrics) {
        lyrics.filter { it.text.isNotBlank() }
    }

    // 选句：默认当前行（或第一句），最多 4 句，按时间排序展示
    var pickedTimes by remember(track?.key) { mutableStateOf<Set<Long>>(emptySet()) }
    LaunchedEffect(track?.key, usableLines.size) {
        if (pickedTimes.isEmpty() && usableLines.isNotEmpty()) {
            val currentIdx = if (isCurrent) {
                usableLines.indexOfLast { it.timeMs <= playerState.positionMs }
                    .coerceAtLeast(0)
            } else {
                // 非当前曲默认选中间偏前一句（通常是主歌/副歌，不选制作名单行）
                (usableLines.size / 3).coerceIn(0, usableLines.lastIndex)
            }
            pickedTimes = setOf(usableLines[currentIdx].timeMs)
        }
    }
    val pickedLines = usableLines.filter { it.timeMs in pickedTimes }

    var templateIdx by remember { mutableIntStateOf(0) }
    var ratioIdx by remember { mutableIntStateOf(0) }
    var showTranslation by remember { mutableStateOf(true) }
    val template = PosterTemplate.entries[templateIdx]
    val ratio = PosterRatio.entries[ratioIdx]

    val coverUrl = track?.let {
        if (isCurrent) playerState.coverUrl.ifBlank { it.coverUrl }
        else vm.coverOf(it).ifBlank { it.coverUrl }
    } ?: ""
    val palette = rememberCoverPalette(coverUrl, c.dark)
    var cover by remember(track?.key, coverUrl) { mutableStateOf<Bitmap?>(null) }
    var coverLoaded by remember(track?.key, coverUrl) { mutableStateOf(false) }
    LaunchedEffect(track?.key, coverUrl) {
        coverLoaded = false
        cover = loadPosterCover(context, coverUrl)
        coverLoaded = true
    }

    var poster by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(
        track?.key, pickedLines, template, ratio, showTranslation,
        cover, coverLoaded, palette,
    ) {
        val t = track
        poster = if (t == null || !coverLoaded) {
            null
        } else {
            withContext(Dispatchers.Default) {
                renderStudioPoster(
                    track = t,
                    lines = pickedLines,
                    cover = cover,
                    palette = palette,
                    template = template,
                    height = ratio.height,
                    showTranslation = showTranslation,
                )
            }
        }
    }
    var busy by remember { mutableStateOf(false) }

    fun fileName(): String =
        "flyme-poster-${System.currentTimeMillis()}.png"

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌词海报工坊")
            Text(
                "挑一句歌词，配上封面取色，做成一张可以保存、分享的海报。" +
                    "歌词与封面都来自真实歌曲数据。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
        }

        if (track == null) {
            item {
                EmptyState(
                    "还没有可以做海报的歌",
                    "先播放或收藏一首歌，再回来挑歌词做海报。",
                )
            }
            return@LazyColumn
        }
        // 上面已判空返回；影子变量供 item 闭包内非空使用
        val track = track!!

        // ---- 预览 ----
        item {
            Box(
                Modifier.fillMaxWidth().heightIn(max = 520.dp),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = poster
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "歌词海报预览：《${track.name}》${template.label}模板",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.heightIn(max = 520.dp)
                            .clip(RoundedCornerShape(FlymeTokens.radiusInner)),
                    )
                } else {
                    FlymeLoadingIndicator(
                        Modifier.size(28.dp), color = c.ink, strokeWidth = 2.5.dp,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    Modifier.weight(1f).height(52.dp)
                        .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                        .background(c.insetBrush())
                        .flymeClickable("保存海报到相册", enabled = !busy && poster != null) {
                            val bmp = poster ?: return@flymeClickable
                            busy = true
                            scope.launch {
                                val ok = saveBitmapToGallery(context, bmp, fileName())
                                busy = false
                                if (ok) {
                                    vm.store.posterMadeCount += 1
                                    vm.toast("海报已保存到相册（Pictures/FlymeMusic）")
                                } else {
                                    vm.toast("保存失败，可改用分享发送")
                                }
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Outlined.Download, null, tint = c.ink, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.size(7.dp))
                    Text(
                        "保存到相册", style = FlymeType.body,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                }
                Row(
                    Modifier.weight(1f).height(52.dp)
                        .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                        .background(c.inkBrush())
                        .flymeClickable("分享海报图片", enabled = !busy && poster != null) {
                            val bmp = poster ?: return@flymeClickable
                            busy = true
                            scope.launch {
                                val ok = shareBitmap(
                                    context, bmp, fileName(), "分享歌词海报",
                                )
                                busy = false
                                if (ok) vm.store.posterMadeCount += 1
                                else vm.toast("分享失败，请重试")
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Outlined.Share, null, tint = c.onInk, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.size(7.dp))
                    Text(
                        "分享", style = FlymeType.body,
                        fontWeight = FontWeight.SemiBold, color = c.onInk,
                    )
                }
            }
        }

        // ---- 选歌 ----
        item { SectionTitle("选一首歌") }
        item {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                candidates.forEach { t ->
                    val active = t.key == track.key
                    Column(
                        Modifier.width(84.dp)
                            .flymeClickable(
                                "用《${t.name}》做海报",
                                selected = if (active) true else null,
                            ) { selectedKey = t.key },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.clip(RoundedCornerShape(16.dp))
                                .then(
                                    if (active) {
                                        Modifier.border(
                                            2.5.dp, c.ink, RoundedCornerShape(16.dp),
                                        )
                                    } else {
                                        Modifier
                                    }
                                ),
                        ) {
                            CoverImage(vm.coverOf(t).ifBlank { t.coverUrl }, t.name, 76, 14)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            t.name, style = FlymeType.micro,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (active) c.ink else c.ink2,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (t.key == playerState.current?.key) {
                            Text(
                                "正在播放", style = FlymeType.micro,
                                color = c.emerald,
                            )
                        }
                    }
                }
            }
        }

        // ---- 模板与比例 ----
        item { SectionTitle("模板") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    SceneChips(
                        PosterTemplate.entries.map { it.label },
                        templateIdx,
                    ) { templateIdx = it }
                    Spacer(Modifier.height(8.dp))
                    SceneNote(template.hint + "。颜色由这首歌的封面取色生成，换歌自动换色。")
                    Spacer(Modifier.height(14.dp))
                    SceneCardTitle("比例")
                    Spacer(Modifier.height(10.dp))
                    SegmentedControl(
                        PosterRatio.entries.map { it.label },
                        ratioIdx,
                    ) { ratioIdx = it }
                    val hasTranslation = pickedLines.any { it.translation.isNotBlank() }
                    if (hasTranslation) {
                        Spacer(Modifier.height(14.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "显示翻译", style = FlymeType.body,
                                    fontWeight = FontWeight.Medium, color = c.ink,
                                )
                                Text(
                                    "选中句带翻译时，在原文下方小字显示",
                                    style = FlymeType.micro, color = c.ink2,
                                )
                            }
                            FlymeSwitch(
                                checked = showTranslation,
                                onCheckedChange = { showTranslation = it },
                                desc = "海报显示翻译",
                            )
                        }
                    }
                }
            }
        }

        // ---- 选句 ----
        item {
            SectionTitle(
                "选歌词句（已选 ${pickedLines.size} / $MAX_POSTER_LINES）",
            )
        }
        when {
            lyricsLoading -> item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FlymeLoadingIndicator(color = c.ink, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("正在取这首歌的歌词…", style = FlymeType.caption, color = c.ink2)
                }
            }
            usableLines.isEmpty() -> item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            lyricsError ?: "这首歌暂时没有歌词数据，海报会以歌名作主文案。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                    }
                }
            }
            else -> item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        usableLines.forEach { line ->
                            val picked = line.timeMs in pickedTimes
                            Row(
                                Modifier.fillMaxWidth()
                                    .flymeClickable(
                                        (if (picked) "取消选择歌词：" else "选择歌词：") +
                                            line.text,
                                        selected = if (picked) true else null,
                                    ) {
                                        pickedTimes = when {
                                            picked -> pickedTimes - line.timeMs
                                            pickedTimes.size >= MAX_POSTER_LINES -> {
                                                vm.toast("最多选 $MAX_POSTER_LINES 句，先取消一句")
                                                pickedTimes
                                            }
                                            else -> pickedTimes + line.timeMs
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        line.text, style = FlymeType.body,
                                        fontWeight = if (picked) {
                                            FontWeight.SemiBold
                                        } else {
                                            FontWeight.Normal
                                        },
                                        color = if (picked) c.ink else c.ink2,
                                    )
                                    if (line.translation.isNotBlank()) {
                                        Text(
                                            line.translation,
                                            style = FlymeType.micro,
                                            color = c.ink3,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (picked) {
                                    Spacer(Modifier.width(10.dp))
                                    Icon(
                                        Icons.Outlined.Check, null,
                                        tint = c.emerald, modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                SceneNote(
                    "点选最多 $MAX_POSTER_LINES 句，海报按歌词时间顺序排版；" +
                        "一句都不选时以歌名作主文案。",
                )
            }
        }
    }
}

private suspend fun loadPosterCover(
    context: android.content.Context,
    url: String,
): Bitmap? {
    if (url.isBlank()) return null
    return try {
        val req = ImageRequest.Builder(context).data(url)
            .allowHardware(false).size(900).build()
        val result = Coil.imageLoader(context).execute(req)
        (result as? SuccessResult)?.drawable?.let {
            (it as? android.graphics.drawable.BitmapDrawable)?.bitmap
        }
    } catch (e: Exception) {
        null
    }
}

// ---------------- 海报渲染（本地 Canvas，1080px 宽） ----------------

private fun posterHsv(hue: Float, sat: Float, value: Float, alpha: Int = 255): Int {
    val col = android.graphics.Color.HSVToColor(
        floatArrayOf(
            ((hue % 360f) + 360f) % 360f,
            sat.coerceIn(0f, 1f), value.coerceIn(0f, 1f),
        )
    )
    return android.graphics.Color.argb(
        alpha,
        android.graphics.Color.red(col),
        android.graphics.Color.green(col),
        android.graphics.Color.blue(col),
    )
}

private fun posterHueOf(color: Color): Float {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(color.toArgb(), hsv)
    return hsv[0]
}

private fun posterPaint(
    sizePx: Float,
    color: Int,
    bold: Boolean = false,
    align: Paint.Align = Paint.Align.LEFT,
    mono: Boolean = false,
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

/** 居中/左对齐多行文本，返回绘制高度。 */
private fun drawPosterText(
    canvas: Canvas,
    text: String,
    x: Float,
    top: Float,
    widthPx: Int,
    paint: TextPaint,
    center: Boolean = true,
    lineSpacing: Float = 1.28f,
    maxLines: Int = 6,
): Float {
    if (text.isBlank()) return 0f
    val layout = StaticLayout.Builder
        .obtain(text, 0, text.length, paint, widthPx)
        .setAlignment(
            if (center) Layout.Alignment.ALIGN_CENTER
            else Layout.Alignment.ALIGN_NORMAL
        )
        .setLineSpacing(0f, lineSpacing)
        .setMaxLines(maxLines)
        .setEllipsize(android.text.TextUtils.TruncateAt.END)
        .build()
    canvas.save()
    canvas.translate(if (center) x - widthPx / 2f else x, top)
    layout.draw(canvas)
    canvas.restore()
    return layout.height.toFloat()
}

private fun drawPosterCover(
    canvas: Canvas,
    bitmap: Bitmap?,
    rect: RectF,
    palette: CoverPalette,
    fallbackText: String,
    radius: Float,
) {
    canvas.save()
    val path = android.graphics.Path().apply {
        addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW)
    }
    canvas.clipPath(path)
    if (bitmap != null && !bitmap.isRecycled) {
        val scale = max(rect.width() / bitmap.width, rect.height() / bitmap.height)
        val dw = bitmap.width * scale
        val dh = bitmap.height * scale
        val dst = RectF(
            rect.centerX() - dw / 2f, rect.centerY() - dh / 2f,
            rect.centerX() + dw / 2f, rect.centerY() + dh / 2f,
        )
        canvas.drawBitmap(
            bitmap, null, dst,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )
    } else {
        val sat = (palette.sat + 0.20f).coerceIn(0.28f, 0.55f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                posterHsv(palette.hue, sat, 0.55f),
                posterHsv(posterHueOf(palette.accent), sat, 0.38f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(rect, p)
        val tp = posterPaint(
            rect.height() * 0.34f, android.graphics.Color.WHITE,
            bold = true, align = Paint.Align.CENTER,
        )
        val fm = tp.fontMetrics
        canvas.drawText(
            fallbackText.take(1).ifBlank { "♪" },
            rect.centerX(), rect.centerY() - (fm.ascent + fm.descent) / 2f, tp,
        )
    }
    canvas.restore()
}

private fun renderStudioPoster(
    track: Track,
    lines: List<LyricLine>,
    cover: Bitmap?,
    palette: CoverPalette,
    template: PosterTemplate,
    height: Int,
    showTranslation: Boolean,
): Bitmap {
    val w = 1080
    val h = height
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val lyricText = lines.joinToString("\n") { it.text }.ifBlank { track.name }
    val translationText = if (showTranslation) {
        lines.map { it.translation }.filter { it.isNotBlank() }
            .joinToString("\n")
    } else {
        ""
    }
    val dateText = SimpleDateFormat("yyyy.MM.dd", Locale.CHINA).format(Date())
    val sub = listOf(track.artistText, track.album)
        .filter { it.isNotBlank() }.joinToString(" · ")
    val accent = posterHsv(posterHueOf(palette.accent), 0.55f, 0.80f)

    when (template) {
        PosterTemplate.DEEP -> {
            val sat = (palette.sat + 0.24f).coerceIn(0.30f, 0.60f)
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, w * 0.35f, h.toFloat(),
                    intArrayOf(
                        posterHsv(palette.hue, sat, 0.34f),
                        posterHsv(palette.hue, sat * 0.92f, 0.19f),
                        posterHsv(posterHueOf(palette.accent), sat * 0.80f, 0.10f),
                    ),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
            val white = android.graphics.Color.WHITE
            canvas.drawText(
                "Flyme Music", 72f, 104f,
                posterPaint(34f, android.graphics.Color.argb(200, 255, 255, 255), bold = true),
            )
            canvas.drawText(
                dateText, w - 72f, 104f,
                posterPaint(
                    32f, android.graphics.Color.argb(150, 255, 255, 255),
                    align = Paint.Align.RIGHT,
                ),
            )
            val coverSize = (h * 0.40f).coerceIn(420f, 640f)
            drawPosterCover(
                canvas, cover,
                RectF((w - coverSize) / 2f, 150f, (w + coverSize) / 2f, 150f + coverSize),
                palette, track.name, 44f,
            )
            var y = 150f + coverSize + 64f
            val lyricSize = when {
                lyricText.length > 80 -> 46f
                lyricText.length > 42 -> 54f
                else -> 64f
            }
            y += drawPosterText(
                canvas, lyricText, w / 2f, y, w - 160,
                posterPaint(lyricSize, white, bold = true), maxLines = 6,
            )
            if (translationText.isNotBlank() && y < h - 320f) {
                y += 20f
                drawPosterText(
                    canvas, translationText, w / 2f, y, w - 200,
                    posterPaint(36f, android.graphics.Color.argb(185, 255, 255, 255)),
                    maxLines = 4,
                )
            }
            drawPosterFooter(canvas, w, h, track, sub, accent, white, 185, 130)
        }

        PosterTemplate.PAPER -> {
            canvas.drawColor(0xFFF7F3EC.toInt())
            val ink = 0xFF1C1B18.toInt()
            // 顶部取色细线 + 品牌
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = posterHsv(palette.hue, 0.45f, 0.55f)
            }
            canvas.drawRect(72f, 84f, 72f + 64f, 84f + 6f, linePaint)
            canvas.drawText(
                "Flyme Music · $dateText", 72f, 150f,
                posterPaint(32f, 0xFF8A8578.toInt()),
            )
            val coverSize = (h * 0.30f).coerceIn(340f, 520f)
            drawPosterCover(
                canvas, cover,
                RectF(72f, 200f, 72f + coverSize, 200f + coverSize),
                palette, track.name, 28f,
            )
            // 歌名/歌手在封面右侧
            val textX = 72f + coverSize + 44f
            val textW = (w - textX - 72f).toInt().coerceAtLeast(200)
            var ty = 200f + 30f
            ty += drawPosterText(
                canvas, track.name, textX, ty, textW,
                posterPaint(52f, ink, bold = true), center = false, maxLines = 3,
            )
            ty += 14f
            drawPosterText(
                canvas, sub, textX, ty, textW,
                posterPaint(34f, 0xFF6E6A5E.toInt()), center = false, maxLines = 2,
            )
            var y = 200f + coverSize + 90f
            val lyricSize = when {
                lyricText.length > 80 -> 50f
                lyricText.length > 42 -> 58f
                else -> 70f
            }
            y += drawPosterText(
                canvas, lyricText, 72f, y, w - 144,
                posterPaint(lyricSize, ink, bold = true),
                center = false, lineSpacing = 1.36f, maxLines = 7,
            )
            if (translationText.isNotBlank() && y < h - 220f) {
                y += 24f
                drawPosterText(
                    canvas, translationText, 72f, y, w - 144,
                    posterPaint(36f, 0xFF8A8578.toInt()),
                    center = false, maxLines = 4,
                )
            }
            canvas.drawText(
                "正在听 · ${track.sourceLabel}", 72f, h - 84f,
                posterPaint(30f, 0xFFA39D8D.toInt()),
            )
        }

        PosterTemplate.FULL_COVER -> {
            drawPosterCover(
                canvas, cover, RectF(0f, 0f, w.toFloat(), h.toFloat()),
                palette, track.name, 0f,
            )
            // 底部压暗渐变，保证歌词可读
            val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, h * 0.42f, 0f, h.toFloat(),
                    intArrayOf(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.argb(210, 0, 0, 0),
                    ),
                    null, Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, h * 0.42f, w.toFloat(), h.toFloat(), shade)
            val white = android.graphics.Color.WHITE
            canvas.drawText(
                "Flyme Music", 72f, 104f,
                posterPaint(
                    34f, android.graphics.Color.argb(220, 255, 255, 255),
                    bold = true,
                ).apply { setShadowLayer(8f, 0f, 2f, 0x99000000.toInt()) },
            )
            // 歌词靠底部排版：先估高度再定位
            val lyricSize = when {
                lyricText.length > 80 -> 48f
                lyricText.length > 42 -> 56f
                else -> 66f
            }
            val lineCount = lyricText.lines().size.coerceIn(1, 4)
            val lyricBlockH = lyricSize * 1.32f * lineCount +
                if (translationText.isNotBlank()) 110f else 0f
            var y = h - 300f - lyricBlockH
            y += drawPosterText(
                canvas, lyricText, w / 2f, y, w - 160,
                posterPaint(lyricSize, white, bold = true)
                    .apply { setShadowLayer(10f, 0f, 2f, 0xAA000000.toInt()) },
                maxLines = 6,
            )
            if (translationText.isNotBlank()) {
                y += 18f
                drawPosterText(
                    canvas, translationText, w / 2f, y, w - 200,
                    posterPaint(36f, android.graphics.Color.argb(200, 255, 255, 255)),
                    maxLines = 3,
                )
            }
            drawPosterFooter(canvas, w, h, track, sub, accent, white, 200, 150)
        }

        PosterTemplate.TYPE_CARD -> {
            val sat = (palette.sat + 0.10f).coerceIn(0.18f, 0.42f)
            canvas.drawColor(posterHsv(palette.hue, sat, 0.96f))
            val ink = posterHsv(palette.hue, 0.35f, 0.16f)
            val faint = posterHsv(palette.hue, 0.25f, 0.45f)
            canvas.drawText(
                "♪", 72f, 170f,
                posterPaint(72f, accent, bold = true),
            )
            val lyricSize = when {
                lyricText.length > 80 -> 58f
                lyricText.length > 42 -> 72f
                else -> 88f
            }
            var y = h * 0.30f
            y += drawPosterText(
                canvas, lyricText, 72f, y, w - 144,
                posterPaint(lyricSize, ink, bold = true),
                center = false, lineSpacing = 1.34f, maxLines = 8,
            )
            if (translationText.isNotBlank() && y < h - 340f) {
                y += 28f
                drawPosterText(
                    canvas, translationText, 72f, y, w - 144,
                    posterPaint(38f, faint), center = false, maxLines = 4,
                )
            }
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accent; strokeWidth = 5f; strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(72f, h - 260f, 72f + 72f, h - 260f, linePaint)
            drawPosterText(
                canvas, "《${track.name}》", 72f, h - 226f, w - 144,
                posterPaint(46f, ink, bold = true), center = false, maxLines = 1,
            )
            drawPosterText(
                canvas, "$sub · Flyme Music · $dateText", 72f, h - 156f, w - 144,
                posterPaint(33f, faint), center = false, maxLines = 1,
            )
        }

        PosterTemplate.EDITORIAL -> {
            // 空气底 + 墨色大字：kicker 小字、歌词主角、小封面与落款退后
            canvas.drawColor(0xFFF3F4F6.toInt())
            val ink = 0xFF111114.toInt()
            val ink2 = 0xFF63636A.toInt()
            val ink3 = 0xFF6E6E76.toInt()
            canvas.drawText(
                "FLYME MUSIC", 72f, 110f,
                posterPaint(32f, ink3, bold = true),
            )
            canvas.drawText(
                dateText, w - 72f, 110f,
                posterPaint(32f, ink3, align = Paint.Align.RIGHT),
            )
            val coverSize = (h * 0.22f).coerceIn(260f, 360f)
            drawPosterCover(
                canvas, cover,
                RectF(72f, 170f, 72f + coverSize, 170f + coverSize),
                palette, track.name, 36f,
            )
            val textX = 72f + coverSize + 44f
            val textW = (w - textX - 72f).toInt().coerceAtLeast(200)
            var ty = 170f + 36f
            ty += drawPosterText(
                canvas, track.name, textX, ty, textW,
                posterPaint(54f, ink, bold = true),
                center = false, maxLines = 2,
            )
            ty += 16f
            drawPosterText(
                canvas, sub, textX, ty, textW,
                posterPaint(36f, ink2), center = false, maxLines = 2,
            )
            val lyricSize = when {
                lyricText.length > 80 -> 58f
                lyricText.length > 42 -> 72f
                else -> 90f
            }
            var y = 170f + coverSize + 110f
            y += drawPosterText(
                canvas, lyricText, 72f, y, w - 144,
                posterPaint(lyricSize, ink, bold = true),
                center = false, lineSpacing = 1.30f, maxLines = 7,
            )
            if (translationText.isNotBlank() && y < h - 300f) {
                y += 32f
                drawPosterText(
                    canvas, translationText, 72f, y, w - 144,
                    posterPaint(38f, ink2), center = false, maxLines = 4,
                )
            }
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF0C7A52.toInt(); strokeWidth = 5f
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(72f, h - 190f, 144f, h - 190f, linePaint)
            canvas.drawText(
                "正在听 · ${track.sourceLabel}", 72f, h - 110f,
                posterPaint(32f, ink3),
            )
        }

        PosterTemplate.DOT -> {
            // 纯黑 + 点阵纹理（ShareCards 同一 Canvas 实现），红只一处
            canvas.drawColor(android.graphics.Color.BLACK)
            drawDotTexture(
                canvas, w, h,
                android.graphics.Color.argb(150, 255, 255, 255),
            )
            val white = android.graphics.Color.WHITE
            canvas.drawText(
                "FLYME MUSIC", 72f, 110f,
                posterPaint(32f, white, bold = true, mono = true),
            )
            canvas.drawText(
                dateText, w - 72f, 110f,
                posterPaint(
                    32f, android.graphics.Color.argb(150, 255, 255, 255),
                    align = Paint.Align.RIGHT, mono = true,
                ),
            )
            val red = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFFF3B30.toInt(); strokeWidth = 6f
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(72f, 140f, 144f, 140f, red)
            val coverSize = (h * 0.34f).coerceIn(380f, 560f)
            drawPosterCover(
                canvas, cover,
                RectF(
                    (w - coverSize) / 2f, 190f,
                    (w + coverSize) / 2f, 190f + coverSize,
                ),
                palette, track.name, 24f,
            )
            val lyricSize = when {
                lyricText.length > 80 -> 46f
                lyricText.length > 42 -> 54f
                else -> 64f
            }
            var y = 190f + coverSize + 72f
            y += drawPosterText(
                canvas, lyricText, w / 2f, y, w - 160,
                posterPaint(lyricSize, white, bold = true, mono = true),
                maxLines = 6,
            )
            if (translationText.isNotBlank() && y < h - 340f) {
                y += 22f
                drawPosterText(
                    canvas, translationText, w / 2f, y, w - 200,
                    posterPaint(
                        36f, android.graphics.Color.argb(185, 255, 255, 255),
                        mono = true,
                    ),
                    maxLines = 4,
                )
            }
            drawPosterText(
                canvas, track.name, w / 2f, h - 220f, w - 160,
                posterPaint(46f, white, bold = true, mono = true),
                maxLines = 1,
            )
            drawPosterText(
                canvas, sub, w / 2f, h - 156f, w - 160,
                posterPaint(
                    36f, android.graphics.Color.argb(185, 255, 255, 255),
                    mono = true,
                ),
                maxLines = 1,
            )
            drawPosterText(
                canvas, "正在听 · ${track.sourceLabel}", w / 2f, h - 96f,
                w - 160,
                posterPaint(
                    30f, android.graphics.Color.argb(130, 255, 255, 255),
                    mono = true,
                ),
                maxLines = 1,
            )
        }

        PosterTemplate.RECEIPT -> {
            // 小票：纸面、等宽、虚线分段、条码落款
            canvas.drawColor(0xFFF7F3EC.toInt())
            val ink = 0xFF1C1B18.toInt()
            val ink2 = 0xFF6E6A5E.toInt()
            val faint = 0xFF8A8578.toInt()
            canvas.drawText(
                "FLYME MUSIC", w / 2f, 116f,
                posterPaint(
                    40f, ink, bold = true,
                    align = Paint.Align.CENTER, mono = true,
                ),
            )
            canvas.drawText(
                "歌词小票 · $dateText", w / 2f, 170f,
                posterPaint(
                    32f, ink2, align = Paint.Align.CENTER, mono = true,
                ),
            )
            drawReceiptDash(canvas, 72f, w - 72f, 206f, faint)
            val coverSize = (h * 0.26f).coerceIn(320f, 460f)
            drawPosterCover(
                canvas, cover,
                RectF(
                    (w - coverSize) / 2f, 246f,
                    (w + coverSize) / 2f, 246f + coverSize,
                ),
                palette, track.name, 20f,
            )
            val lyricSize = when {
                lyricText.length > 80 -> 48f
                lyricText.length > 42 -> 56f
                else -> 66f
            }
            var y = 246f + coverSize + 64f
            y += drawPosterText(
                canvas, lyricText, w / 2f, y, w - 180,
                posterPaint(lyricSize, ink, bold = true, mono = true),
                lineSpacing = 1.32f, maxLines = 6,
            )
            if (translationText.isNotBlank() && y < h - 430f) {
                y += 22f
                drawPosterText(
                    canvas, translationText, w / 2f, y, w - 200,
                    posterPaint(36f, ink2, mono = true), maxLines = 4,
                )
            }
            drawReceiptDash(canvas, 72f, w - 72f, h - 330f, faint)
            drawPosterText(
                canvas, "《${track.name}》", w / 2f, h - 292f, w - 160,
                posterPaint(44f, ink, bold = true, mono = true),
                maxLines = 1,
            )
            drawPosterText(
                canvas, sub, w / 2f, h - 228f, w - 160,
                posterPaint(34f, ink2, mono = true), maxLines = 1,
            )
            drawReceiptBarcode(
                canvas, w / 2f - 220f, w / 2f + 220f, h - 168f, 60f,
                track.name + sub + dateText, ink,
            )
            canvas.drawText(
                "正在听 · ${track.sourceLabel}", w / 2f, h - 64f,
                posterPaint(
                    30f, faint, align = Paint.Align.CENTER, mono = true,
                ),
            )
        }
    }
    return bmp
}

private fun drawPosterFooter(
    canvas: Canvas,
    w: Int,
    h: Int,
    track: Track,
    sub: String,
    accent: Int,
    mainColor: Int,
    subAlpha: Int,
    faintAlpha: Int,
) {
    val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent; strokeWidth = 5f; strokeCap = Paint.Cap.ROUND
    }
    canvas.drawLine(w / 2f - 36f, h - 252f, w / 2f + 36f, h - 252f, linePaint)
    drawPosterText(
        canvas, track.name, w / 2f, h - 222f, w - 160,
        posterPaint(46f, mainColor, bold = true), maxLines = 1,
    )
    drawPosterText(
        canvas, sub, w / 2f, h - 158f, w - 160,
        posterPaint(
            36f,
            android.graphics.Color.argb(
                subAlpha,
                android.graphics.Color.red(mainColor),
                android.graphics.Color.green(mainColor),
                android.graphics.Color.blue(mainColor),
            ),
        ),
        maxLines = 1,
    )
    drawPosterText(
        canvas, "正在听 · ${track.sourceLabel}", w / 2f, h - 96f, w - 160,
        posterPaint(
            30f,
            android.graphics.Color.argb(
                faintAlpha,
                android.graphics.Color.red(mainColor),
                android.graphics.Color.green(mainColor),
                android.graphics.Color.blue(mainColor),
            ),
        ),
        maxLines = 1,
    )
}
