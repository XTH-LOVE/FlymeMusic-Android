package com.xthlove.flymemusic.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.Coil
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.xthlove.flymemusic.data.Batch4AStore
import com.xthlove.flymemusic.data.PlaylistCoverMeta
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.random.Random

/**
 * 39. 歌单封面生成：为自建歌单生成专属封面并应用持久化。
 *
 * 如实说明：当前没有 AI 生图接口，封面是**本地 Canvas 绘制**
 * （歌单内真实歌曲封面拼贴 / 封面取色渐变 / 唱片 / 文字排版）。
 * 可选的 AI 只帮忙写一句副标题文案（会把歌单名和部分歌名发给
 * 当前 AI 服务），不生成图片；不用 AI 时副标题走本地规则。
 *
 * 应用后 PNG 存 filesDir/playlist-covers/<歌单id>.png +
 * 元数据存 Batch4AStore；本页歌单列表立即显示新封面。
 * 其它列表（我的/发现/歌单详情）接入时用 [UserPlaylistCoverImage]
 * 替换 CoverImage 即可，见报告待接入。
 */

private val COVER_STYLES = listOf(
    "collage" to "封面拼贴",
    "gradient" to "取色渐变",
    "vinyl" to "唱片",
    "type" to "文字排版",
)

/**
 * 自建歌单封面图：有生成封面时显示它（按 coverVersion 失效缓存），
 * 否则回落普通 [CoverImage]。供协调者在各列表接入。
 */
@Composable
fun UserPlaylistCoverImage(
    playlistId: String,
    name: String,
    size: Int,
    radius: Int = 12,
    fallbackUrl: String = "",
) {
    val context = LocalContext.current
    val store = remember { Batch4AStore.get(context) }
    val version by store.coverVersion.collectAsState()
    val meta by store.coverMeta.collectAsState()
    val has = meta.containsKey(playlistId) && store.coverFile(playlistId).exists()
    if (!has) {
        CoverImage(fallbackUrl, name, size, radius)
        return
    }
    val request = remember(playlistId, version, size) {
        ImageRequest.Builder(context)
            .data(store.coverFile(playlistId))
            .size(360)
            .memoryCacheKey("playlist-cover:$playlistId@$version")
            .diskCacheKey("playlist-cover:$playlistId@$version")
            .crossfade(150)
            .build()
    }
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape(radius.dp)),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            request, null, Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    }
}

@Composable
fun PlaylistCoverGenPage(vm: AppViewModel, initialPlaylistId: String = "") {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { Batch4AStore.get(context) }
    val playlists by vm.store.userPlaylists.collectAsState()
    val coverMeta by store.coverMeta.collectAsState()

    var selectedId by remember(initialPlaylistId) {
        mutableStateOf(initialPlaylistId)
    }
    val playlist = playlists.firstOrNull { it.id == selectedId }
        ?: playlists.firstOrNull()
    var styleIdx by remember { mutableIntStateOf(0) }
    var seed by remember { mutableIntStateOf(1) }
    var subtitle by remember { mutableStateOf("") }
    var subtitleSource by remember { mutableStateOf("") }
    var newPlaylistName by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    // 切换歌单时：恢复已应用的样式/种子/副标题，否则本地规则给一句
    LaunchedEffect(playlist?.id) {
        val p = playlist ?: return@LaunchedEffect
        selectedId = p.id
        val meta = coverMeta[p.id]
        if (meta != null) {
            styleIdx = COVER_STYLES.indexOfFirst { it.first == meta.styleId }
                .coerceAtLeast(0)
            seed = meta.seed
            subtitle = meta.subtitle
            subtitleSource = "已应用封面的副标题"
        } else {
            subtitle = localCoverSubtitle(p.name, p.tracks)
            subtitleSource = "本地规则生成，可改"
        }
    }

    // 加载歌单内歌曲封面位图（拼贴/取色用），先补封面链接
    var coverBitmaps by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
    var coversLoaded by remember { mutableStateOf(false) }
    val tracksKey = playlist?.tracks?.joinToString(",") { it.key } ?: ""
    LaunchedEffect(playlist?.id, tracksKey) {
        coversLoaded = false
        coverBitmaps = emptyList()
        val p = playlist
        if (p == null || p.tracks.isEmpty()) {
            coversLoaded = true
            return@LaunchedEffect
        }
        val filled = try {
            vm.gd.fillCovers(p.tracks.take(8))
        } catch (_: Exception) {
            p.tracks.take(8)
        }
        val urls = filled.map { it.coverUrl }.filter { it.isNotBlank() }
            .distinct().take(4)
        coverBitmaps = urls.mapNotNull { loadCoverBitmapForGen(context, it) }
        coversLoaded = true
    }

    val hues = remember(coverBitmaps, playlist?.name) {
        val first = coverBitmaps.firstOrNull()
        if (first != null) {
            extractCoverHues(first)
        } else {
            val hue = ((playlist?.name?.hashCode() ?: 0) and 0x7fffffff) % 360
            CoverHues(
                primaryHue = hue.toFloat(), primarySat = 0.35f,
                secondaryHue = (hue + 40) % 360f, secondarySat = 0.30f,
                accentHue = (hue + 150) % 360f, accentSat = 0.40f,
            )
        }
    }

    var preview by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(
        playlist?.id, playlist?.name, tracksKey,
        styleIdx, seed, subtitle, coverBitmaps, coversLoaded,
    ) {
        val p = playlist ?: run {
            preview = null
            return@LaunchedEffect
        }
        if (!coversLoaded) return@LaunchedEffect
        preview = withContext(Dispatchers.Default) {
            renderPlaylistCover(
                name = p.name,
                subtitle = subtitle.trim(),
                trackCount = p.tracks.size,
                covers = coverBitmaps,
                hues = hues,
                styleId = COVER_STYLES[styleIdx].first,
                seed = seed,
            )
        }
    }

    fun aiSubtitle() {
        val p = playlist ?: return
        if (busy) return
        busy = true
        error = null
        scope.launch {
            val songList = p.tracks.take(10)
                .joinToString("；") { "《${it.name}》${it.artistText}" }
                .ifBlank { "（歌单还是空的）" }
            val shot = vm.ai.oneShotText(
                system = "为音乐歌单写一句封面副标题，12 字以内，不要书名号和引号，只输出这句话。",
                user = "歌单名：${p.name}\n歌曲：$songList",
                maxTokens = 80,
                timeoutMs = 20_000,
            )
            val text = shot.text?.trim()?.lines()?.firstOrNull()?.trim()
                ?.removeSurrounding("《", "》")?.take(24)
            if (!text.isNullOrBlank()) {
                subtitle = text
                subtitleSource = "AI 生成的副标题（图片仍是本地绘制）"
            } else {
                subtitle = localCoverSubtitle(p.name, p.tracks)
                subtitleSource = "AI 没接上（${shot.error.ifBlank { "无返回" }}），已用本地规则"
            }
            busy = false
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌单封面生成")
            Text(
                "本地绘制专属封面：拼贴歌单里的真实封面，或按封面取色排版。" +
                    "当前没有 AI 生图接口，AI 只可选帮忙写副标题。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            SceneCardTitle("选择自建歌单")
            Spacer(Modifier.height(10.dp))
            if (playlists.isEmpty()) {
                EmptyCard("还没有自建歌单", "先建一个歌单，再给它做封面。")
                Spacer(Modifier.height(12.dp))
            }
        }
        items(playlists, key = { it.id }, contentType = { "playlist" }) { p ->
            val selected = playlist?.id == p.id
            Box(
                Modifier.fillMaxWidth().padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(c.surface)
                    .border(
                        if (selected) 2.dp else 1.dp,
                        if (selected) c.ink else c.hairline,
                        RoundedCornerShape(20.dp),
                    )
                    .flymeClickable("为歌单「${p.name}」生成封面", selected = selected) {
                        selectedId = p.id
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    UserPlaylistCoverImage(
                        playlistId = p.id, name = p.name, size = 52, radius = 12,
                        fallbackUrl = p.tracks.firstOrNull()?.coverUrl ?: "",
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            p.name, fontSize = 16.sp, lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${p.tracks.size} 首" +
                                if (coverMeta.containsKey(p.id)) " · 已用生成封面" else "",
                            fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                        )
                    }
                    if (selected) {
                        Text("已选", fontSize = 13.sp, color = c.emerald)
                    }
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { if (it.length <= 30) newPlaylistName = it },
                    label = { Text("新建歌单") }, singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                SceneActionChip(Icons.Outlined.AutoAwesome, "创建") {
                    val name = newPlaylistName.trim()
                    if (name.isNotBlank()) {
                        val p = vm.store.createPlaylist(name)
                        selectedId = p.id
                        newPlaylistName = ""
                        vm.toast("已创建歌单「$name」")
                    }
                }
            }
            Spacer(Modifier.height(20.dp))

            if (playlist != null) {
                SceneCardTitle("样式")
                Spacer(Modifier.height(10.dp))
                SceneChips(COVER_STYLES.map { it.second }, styleIdx) { styleIdx = it }
                Spacer(Modifier.height(16.dp))

                Box(
                    Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = preview
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "歌单「${playlist.name}」封面预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(300.dp)
                                .clip(RoundedCornerShape(24.dp)),
                        )
                    } else {
                        Box(
                            Modifier.size(300.dp).clip(RoundedCornerShape(24.dp))
                                .background(c.inset),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                Modifier.size(28.dp), color = c.ink, strokeWidth = 2.5.dp,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                SceneNote(
                    if (coverBitmaps.isEmpty()) {
                        "歌单里暂时没有可用封面图，已用歌单名取色绘制；加几首带封面的歌后拼贴会更丰富。"
                    } else {
                        "用了歌单里 ${coverBitmaps.size} 张真实封面取色/拼贴，输出 1080×1080。"
                    },
                )
                Spacer(Modifier.height(14.dp))

                OutlinedTextField(
                    value = subtitle,
                    onValueChange = { if (it.length <= 24) subtitle = it },
                    label = { Text("封面副标题") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (subtitleSource.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    SceneNote(subtitleSource)
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SceneActionChip(Icons.Outlined.Refresh, "换一版") { seed += 1 }
                    SceneActionChip(Icons.Outlined.AutoAwesome, "AI 写副标题") {
                        aiSubtitle()
                    }
                    SceneActionChip(Icons.Outlined.Refresh, "本地副标题") {
                        subtitle = localCoverSubtitle(playlist.name, playlist.tracks)
                        subtitleSource = "本地规则生成，可改"
                    }
                }
                SceneNote("点「AI 写副标题」会把歌单名和前 10 首歌名发给当前 AI 服务；图片始终本地绘制。")
                error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, fontSize = 13.sp, lineHeight = 17.sp, color = c.warn)
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    InkPillButton("应用到歌单封面") {
                        val bmp = preview
                        if (bmp != null && !busy) {
                            busy = true
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    store.saveCover(
                                        PlaylistCoverMeta(
                                            playlistId = playlist.id,
                                            styleId = COVER_STYLES[styleIdx].first,
                                            seed = seed,
                                            subtitle = subtitle.trim(),
                                        ),
                                        bmp,
                                    )
                                }
                                busy = false
                                vm.toast(
                                    if (ok) "封面已应用到「${playlist.name}」"
                                    else "保存封面失败，请重试",
                                )
                            }
                        }
                    }
                    SceneActionChip(Icons.Outlined.Download, "保存到相册") {
                        val bmp = preview
                        if (bmp != null && !busy) {
                            busy = true
                            scope.launch {
                                val ok = saveBitmapToGallery(
                                    context, bmp,
                                    "flyme-playlist-cover-${System.currentTimeMillis()}.png",
                                )
                                busy = false
                                vm.toast(if (ok) "封面已保存到相册" else "保存失败，可稍后再试")
                            }
                        }
                    }
                }
                if (coverMeta.containsKey(playlist.id)) {
                    Spacer(Modifier.height(10.dp))
                    SceneActionChip(Icons.Outlined.DeleteOutline, "移除生成封面") {
                        store.removeCover(playlist.id)
                        vm.toast("已移除「${playlist.name}」的生成封面")
                    }
                }
            }
        }
    }
}

/** 本地规则副标题：曲数 + 代表歌手，不编造。 */
private fun localCoverSubtitle(name: String, tracks: List<Track>): String {
    if (tracks.isEmpty()) return "新的歌单，新的开始"
    val topArtist = tracks.groupBy { it.artistText }
        .maxByOrNull { it.value.size }?.key
    return if (!topArtist.isNullOrBlank() && topArtist != "未知歌手") {
        "${tracks.size} 首 · $topArtist 等"
    } else {
        "${tracks.size} 首私藏"
    }.take(24)
}

private suspend fun loadCoverBitmapForGen(
    context: android.content.Context, url: String,
): Bitmap? {
    if (url.isBlank()) return null
    return try {
        val req = ImageRequest.Builder(context).data(url)
            .allowHardware(false).size(540).build()
        val result = Coil.imageLoader(context).execute(req)
        (result as? SuccessResult)?.drawable?.let {
            (it as? android.graphics.drawable.BitmapDrawable)?.bitmap
        }
    } catch (_: Exception) {
        null
    }
}

// ---------------- 封面绘制（本地 Canvas） ----------------

private fun covHsv(hue: Float, sat: Float, value: Float, alpha: Int = 255): Int {
    val col = android.graphics.Color.HSVToColor(
        floatArrayOf(
            ((hue % 360f) + 360f) % 360f,
            sat.coerceIn(0f, 1f), value.coerceIn(0f, 1f),
        ),
    )
    return android.graphics.Color.argb(
        alpha,
        android.graphics.Color.red(col),
        android.graphics.Color.green(col),
        android.graphics.Color.blue(col),
    )
}

private fun covTextPaint(
    sizePx: Float, color: Int, bold: Boolean = false,
    align: Paint.Align = Paint.Align.LEFT,
): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = sizePx
    this.color = color
    textAlign = align
    typeface = if (bold) Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    else Typeface.DEFAULT
}

private fun covCenteredText(
    canvas: Canvas, text: String, centerX: Float, top: Float,
    widthPx: Int, paint: TextPaint, lineSpacing: Float = 1.22f, maxLines: Int = 3,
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

private fun covDrawCrop(canvas: Canvas, bitmap: Bitmap, rect: RectF) {
    val scale = max(rect.width() / bitmap.width, rect.height() / bitmap.height)
    val dw = bitmap.width * scale
    val dh = bitmap.height * scale
    val dst = RectF(
        rect.centerX() - dw / 2f, rect.centerY() - dh / 2f,
        rect.centerX() + dw / 2f, rect.centerY() + dh / 2f,
    )
    canvas.save()
    canvas.clipRect(rect)
    canvas.drawBitmap(
        bitmap, null, dst,
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
    )
    canvas.restore()
}

/**
 * 歌单封面绘制 1080×1080。seed 决定拼贴顺序/渐变方向/点缀位置，
 * 「换一版」即 seed+1。covers 为歌单内真实封面位图（可空）。
 */
fun renderPlaylistCover(
    name: String,
    subtitle: String,
    trackCount: Int,
    covers: List<Bitmap>,
    hues: CoverHues,
    styleId: String,
    seed: Int,
): Bitmap {
    val s = 1080
    val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val rnd = Random(seed * 7919 + name.hashCode())
    val white = android.graphics.Color.WHITE
    val sat = (hues.primarySat + 0.22f).coerceIn(0.32f, 0.62f)
    val hueShift = (rnd.nextInt(41) - 20).toFloat()
    val pHue = hues.primaryHue + hueShift
    val aHue = hues.accentHue + hueShift

    fun gradientBg(dark: Boolean = true) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, s * (0.25f + rnd.nextFloat() * 0.5f), s.toFloat(),
                intArrayOf(
                    covHsv(pHue, sat, if (dark) 0.38f else 0.62f),
                    covHsv(hues.secondaryHue + hueShift, sat * 0.9f, if (dark) 0.22f else 0.48f),
                    covHsv(aHue, sat * 0.8f, if (dark) 0.13f else 0.36f),
                ),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, s.toFloat(), s.toFloat(), p)
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                s * 0.12f, s * 0.08f, s * 0.75f,
                intArrayOf(
                    covHsv(pHue, sat, 0.66f, 70),
                    android.graphics.Color.TRANSPARENT,
                ),
                null, Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(s * 0.12f, s * 0.08f, s * 0.75f, glow)
    }

    fun bottomText(top: Float) {
        var y = top
        val nameSize = when {
            name.length > 14 -> 58f
            name.length > 8 -> 72f
            else -> 88f
        }
        y += covCenteredText(
            canvas, name, s / 2f, y, s - 150,
            covTextPaint(nameSize, white, bold = true), maxLines = 2,
        )
        if (subtitle.isNotBlank()) {
            y += 18f
            y += covCenteredText(
                canvas, subtitle, s / 2f, y, s - 190,
                covTextPaint(40f, android.graphics.Color.argb(205, 255, 255, 255)),
                maxLines = 1,
            )
        }
        covCenteredText(
            canvas, "$trackCount 首 · Flyme Music", s / 2f, s - 92f, s - 190,
            covTextPaint(32f, android.graphics.Color.argb(150, 255, 255, 255)),
            maxLines = 1,
        )
    }

    when (styleId) {
        "collage" -> {
            gradientBg()
            val tiles = if (covers.isEmpty()) emptyList()
            else covers.shuffled(rnd)
            val gap = 14f
            val area = RectF(56f, 56f, s - 56f, s - 330f)
            if (tiles.isEmpty()) {
                // 无封面：取色大字占位，不假装有图
                val tp = covTextPaint(340f, android.graphics.Color.argb(90, 255, 255, 255), bold = true, align = Paint.Align.CENTER)
                val fm = tp.fontMetrics
                canvas.drawText(
                    name.take(1).ifBlank { "♪" },
                    s / 2f, area.centerY() - (fm.ascent + fm.descent) / 2f, tp,
                )
            } else if (tiles.size == 1) {
                val r = RectF(area.left, area.top, area.right, area.bottom)
                canvas.save()
                canvas.clipPath(Path().apply {
                    addRoundRect(r, 40f, 40f, Path.Direction.CW)
                })
                covDrawCrop(canvas, tiles[0], r)
                canvas.restore()
            } else {
                val cols = 2
                val rows = 2
                val tw = (area.width() - gap) / cols
                val th = (area.height() - gap) / rows
                for (i in 0 until 4) {
                    val col = i % cols
                    val row = i / cols
                    val r = RectF(
                        area.left + col * (tw + gap),
                        area.top + row * (th + gap),
                        area.left + col * (tw + gap) + tw,
                        area.top + row * (th + gap) + th,
                    )
                    canvas.save()
                    canvas.clipPath(Path().apply {
                        addRoundRect(r, 28f, 28f, Path.Direction.CW)
                    })
                    covDrawCrop(canvas, tiles[i % tiles.size], r)
                    canvas.restore()
                }
            }
            bottomText(s - 292f)
        }

        "vinyl" -> {
            canvas.drawColor(android.graphics.Color.rgb(12, 12, 14))
            val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    s / 2f, s * 0.40f, s * 0.62f,
                    intArrayOf(
                        covHsv(pHue, sat, 0.55f, 95),
                        android.graphics.Color.TRANSPARENT,
                    ),
                    null, Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(s / 2f, s * 0.40f, s * 0.62f, glow)
            val cx = s / 2f
            val cy = s * 0.40f
            val outer = 330f
            // 唱片盘面 + 同心纹 + 双色环
            val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.rgb(24, 24, 28)
            }
            canvas.drawCircle(cx, cy, outer, disc)
            val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3f
            }
            for (i in 0 until 7) {
                ring.color = android.graphics.Color.argb(
                    46 - i * 4, 255, 255, 255,
                )
                canvas.drawCircle(cx, cy, outer - 26f - i * 30f, ring)
            }
            val accentRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 10f
                color = covHsv(aHue, 0.55f, 0.78f)
            }
            canvas.drawArc(
                RectF(cx - outer + 8f, cy - outer + 8f, cx + outer - 8f, cy + outer - 8f),
                rnd.nextInt(360).toFloat(), 110f, false, accentRing,
            )
            // 中心封面圆
            val inner = 168f
            canvas.save()
            canvas.clipPath(Path().apply {
                addCircle(cx, cy, inner, Path.Direction.CW)
            })
            val center = covers.firstOrNull()
            if (center != null) {
                covDrawCrop(
                    canvas, center,
                    RectF(cx - inner, cy - inner, cx + inner, cy + inner),
                )
            } else {
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        cx - inner, cy - inner, cx + inner, cy + inner,
                        covHsv(pHue, sat, 0.58f), covHsv(aHue, sat, 0.40f),
                        Shader.TileMode.CLAMP,
                    )
                }
                canvas.drawRect(cx - inner, cy - inner, cx + inner, cy + inner, p)
            }
            canvas.restore()
            canvas.drawCircle(
                cx, cy, 22f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.rgb(12, 12, 14)
                },
            )
            bottomText(s - 300f)
        }

        "type" -> {
            gradientBg()
            // 点缀色块（seed 决定位置）
            val blockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = covHsv(aHue, 0.55f, 0.72f, 200)
            }
            val bx = 84f + rnd.nextInt(3) * 60f
            canvas.drawRoundRect(RectF(bx, 120f, bx + 120f, 138f), 9f, 9f, blockPaint)
            // 大标题左排
            val titlePaint = covTextPaint(
                when {
                    name.length > 12 -> 92f
                    name.length > 7 -> 118f
                    else -> 148f
                },
                white, bold = true,
            )
            val layout = StaticLayout.Builder
                .obtain(name, 0, name.length, titlePaint, s - 168)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.12f)
                .setMaxLines(3)
                .setEllipsize(android.text.TextUtils.TruncateAt.END)
                .build()
            canvas.save()
            canvas.translate(84f, 190f)
            layout.draw(canvas)
            canvas.restore()
            var y = 190f + layout.height + 36f
            if (subtitle.isNotBlank()) {
                val subLayout = StaticLayout.Builder
                    .obtain(
                        subtitle, 0, subtitle.length,
                        covTextPaint(
                            44f,
                            android.graphics.Color.argb(215, 255, 255, 255),
                        ),
                        s - 168,
                    )
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setMaxLines(2)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .build()
                canvas.save()
                canvas.translate(84f, y)
                subLayout.draw(canvas)
                canvas.restore()
                y += subLayout.height + 30f
            }
            // 底部封面小条（有真实封面才画）
            if (covers.isNotEmpty()) {
                val thumb = 150f
                var x = 84f
                for (cover in covers.shuffled(rnd).take(4)) {
                    val r = RectF(x, s - 300f, x + thumb, s - 300f + thumb)
                    canvas.save()
                    canvas.clipPath(Path().apply {
                        addRoundRect(r, 24f, 24f, Path.Direction.CW)
                    })
                    covDrawCrop(canvas, cover, r)
                    canvas.restore()
                    x += thumb + 18f
                }
            }
            canvas.drawText(
                "$trackCount 首 · Flyme Music", 84f, s - 84f,
                covTextPaint(34f, android.graphics.Color.argb(170, 255, 255, 255)),
            )
        }

        else -> { // gradient
            gradientBg()
            val center = covers.firstOrNull()
            if (center != null) {
                val size = 520f
                val r = RectF(
                    (s - size) / 2f, 120f, (s + size) / 2f, 120f + size,
                )
                canvas.save()
                canvas.clipPath(Path().apply {
                    addRoundRect(r, 44f, 44f, Path.Direction.CW)
                })
                covDrawCrop(canvas, center, r)
                canvas.restore()
                val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 2.5f
                    color = android.graphics.Color.argb(80, 255, 255, 255)
                }
                canvas.drawRoundRect(r, 44f, 44f, stroke)
            } else {
                val tp = covTextPaint(
                    300f, android.graphics.Color.argb(95, 255, 255, 255),
                    bold = true, align = Paint.Align.CENTER,
                )
                val fm = tp.fontMetrics
                canvas.drawText(
                    name.take(1).ifBlank { "♪" },
                    s / 2f, 380f - (fm.ascent + fm.descent) / 2f, tp,
                )
            }
            bottomText(710f)
        }
    }
    return bmp
}

/** 从文件读已应用封面位图（协调者/其它页面需要 Bitmap 时用）。 */
fun loadAppliedPlaylistCover(store: Batch4AStore, playlistId: String): Bitmap? {
    val file = store.coverFile(playlistId)
    if (!file.exists()) return null
    return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
}
