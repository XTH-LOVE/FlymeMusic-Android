package com.xthlove.flymemusic.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.Coil
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.player.SilenceSkipEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 25 AI 续写歌词：基于当前歌曲的**真实歌词**（播放器已加载的
 * 时间轴歌词，过滤制作名单）让已配置的 AI 模型续写一段，
 * 生成海报保存/分享。
 *
 * 无模型/模型未配置时明说并给去配置的入口，绝不拿本地模板
 * 冒充 AI 续写；无歌词时明说无法续写（可手动重拉一次歌词）。
 * 海报与页面都标注「AI 续写 · 非原歌词」。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LyricContinuePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playerState by vm.player.state.collectAsState()
    val connState by vm.ai.connState.collectAsState()
    val track = playerState.current

    LaunchedEffect(Unit) { vm.ai.refreshConnState() }

    // 本页重拉的歌词（播放器歌词为空时手动补拉，结果只在本页用）
    var fetchedLyrics by remember(track?.key) { mutableStateOf<List<LyricLine>>(emptyList()) }
    var fetching by remember(track?.key) { mutableStateOf(false) }
    val rawLyrics = playerState.lyrics.ifEmpty { fetchedLyrics }
    val vocal = remember(rawLyrics) { SilenceSkipEngine.vocalLines(rawLyrics) }

    val styles = listOf("延续原风格", "更甜一点", "伤感一点", "励志一点", "古风韵味")
    var styleIdx by remember { mutableIntStateOf(0) }
    var linesIdx by remember { mutableIntStateOf(1) } // 8/12/16 行
    val lineCounts = listOf(8, 12, 16)

    var busy by remember(track?.key) { mutableStateOf(false) }
    var result by remember(track?.key) { mutableStateOf("") }
    var modelName by remember(track?.key) { mutableStateOf("") }
    var error by remember(track?.key) { mutableStateOf<String?>(null) }
    var poster by remember(track?.key) { mutableStateOf<Bitmap?>(null) }
    var posterForText by remember(track?.key) { mutableStateOf("") }
    var posterBusy by remember(track?.key) { mutableStateOf(false) }

    fun generate() {
        val t = track ?: return
        if (busy || vocal.isEmpty()) return
        busy = true
        error = null
        poster = null
        val excerpt = vocal.takeLast(28).joinToString("\n") { it.text }
        val wantLines = lineCounts[linesIdx]
        scope.launch {
            val shot = vm.ai.oneShotText(
                system = "你是歌词续写助手。用户给你一首歌的真实歌词节选，" +
                    "你要顺着它的意象、韵脚和情绪续写一段全新的歌词。" +
                    "只输出续写的歌词本身，每行一句，不要标题、不要解释、" +
                    "不要复述原词、不要 Markdown。续写内容是你的原创，冒充原作者是不允许的。",
                user = "歌曲：《${t.name}》— ${t.artistText}\n" +
                    "真实歌词节选（最后 ${vocal.takeLast(28).size} 句）：\n$excerpt\n\n" +
                    "请续写 $wantLines 行，风格：${styles[styleIdx]}。" +
                    "承接最后一句的意象往下写，押韵自然，像副歌之后的新一段。",
                maxTokens = 900,
                timeoutMs = 45_000,
            )
            busy = false
            if (shot.text.isNullOrBlank()) {
                error = shot.error.ifBlank { "模型没有返回内容" }
            } else {
                result = shot.text.trim()
                modelName = shot.modelName
            }
        }
    }

    fun makePoster() {
        val t = track ?: return
        if (posterBusy || result.isBlank()) return
        posterBusy = true
        val coverUrl = playerState.coverUrl.ifBlank { vm.coverOf(t) }
        val tail = vocal.takeLast(2).map { it.text }
        val textSnapshot = result
        scope.launch {
            try {
                poster = renderLyricContinuePoster(
                    context, t, coverUrl, tail, textSnapshot, modelName,
                )
                posterForText = textSnapshot
            } catch (e: Exception) {
                vm.toast("海报生成失败：${e.message ?: "未知错误"}")
            } finally {
                posterBusy = false
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "AI 续写歌词")
            Text(
                "顺着正在播的歌的真实歌词，续写一段新的。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))

            if (track == null) {
                EmptyState(
                    "还没有歌曲在播",
                    "先播放一首有歌词的歌，再回来续写。这里只基于真实歌词续写，" +
                        "没有歌词就不会硬编。",
                    icon = Icons.Outlined.MusicNote,
                )
            } else {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CoverImage(
                            playerState.coverUrl.ifBlank { vm.coverOf(track) },
                            track.name, 56, 12,
                        )
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                track.name, fontSize = 17.sp, lineHeight = 22.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                maxLines = 1,
                            )
                            Text(
                                track.artistText, fontSize = 13.sp, lineHeight = 17.sp,
                                color = c.ink2, maxLines = 1,
                            )
                            Text(
                                "模型状态：$connState",
                                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))

                if (vocal.isEmpty()) {
                    EmptyState(
                        "这首歌还没有歌词",
                        "歌词可能还在加载，或这首歌本身没有歌词数据。" +
                            "没有真实歌词就无法续写，可以手动再拉一次。",
                        icon = Icons.Outlined.MusicNote,
                        action = if (fetching) "拉取中…" else "重新拉取歌词",
                    ) {
                        if (!fetching) {
                            fetching = true
                            scope.launch {
                                fetchedLyrics = try {
                                    vm.gd.lyric(track)
                                } catch (_: Exception) {
                                    emptyList()
                                }
                                fetching = false
                                if (fetchedLyrics.isEmpty()) {
                                    vm.toast("还是没拉到歌词，换一首有歌词的歌试试")
                                }
                            }
                        }
                    }
                } else {
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                "原词尾段（续写依据）",
                                fontSize = 15.sp, lineHeight = 19.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Spacer(Modifier.height(8.dp))
                            vocal.takeLast(4).forEach { line ->
                                Text(
                                    line.text, fontSize = 14.sp, lineHeight = 20.sp,
                                    color = c.ink2,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "共 ${vocal.size} 句歌词，续写时把最后 " +
                                    "${minOf(28, vocal.size)} 句发给模型作上下文。",
                                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))

                    Text(
                        "续写风格", fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        styles.forEachIndexed { i, label ->
                            val active = i == styleIdx
                            Box(
                                Modifier.clip(RoundedCornerShape(999.dp))
                                    .background(if (active) c.ink else c.inset)
                                    .flymeClickable(label, selected = active) {
                                        styleIdx = i
                                    }
                                    .padding(horizontal = 16.dp, vertical = 9.dp),
                            ) {
                                Text(
                                    label, fontSize = 14.sp, lineHeight = 18.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (active) c.onInk else c.ink2,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "续写行数", fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(10.dp))
                    SegmentedControl(
                        lineCounts.map { "$it 行" }, linesIdx,
                    ) { linesIdx = it }
                    Spacer(Modifier.height(18.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        InkPillButton(
                            if (busy) "续写中…" else if (result.isBlank()) "开始续写"
                            else "换一段续写",
                        ) { generate() }
                    }
                    if (busy) {
                        Spacer(Modifier.height(14.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                        ) { CircularProgressIndicator(color = c.ink) }
                    }

                    error?.let { err ->
                        Spacer(Modifier.height(14.dp))
                        FlymeCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                Text(
                                    "续写没成功：$err",
                                    fontSize = 14.sp, lineHeight = 19.sp, color = c.warn,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "AI 续写需要已配置的模型。去 AI 助手的模型管理里" +
                                        "填好接口与模型（或确认云端 AI 已开通）再回来，" +
                                        "这里不会拿本地模板冒充续写。",
                                    fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
                                )
                                Spacer(Modifier.height(12.dp))
                                InkPillButton("去 AI 助手配置") {
                                    vm.navigate(Screen.Ai)
                                }
                            }
                        }
                    }

                    if (result.isNotBlank()) {
                        Spacer(Modifier.height(18.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Outlined.AutoAwesome, null, tint = c.emerald,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.size(6.dp))
                            Text(
                                "AI 续写段落（非原歌词）" +
                                    if (modelName.isNotBlank()) " · $modelName" else "",
                                fontSize = 15.sp, lineHeight = 19.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = result,
                            onValueChange = { result = it },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 6,
                            label = { Text("续写内容（可改，改完再做海报）") },
                        )
                        Spacer(Modifier.height(14.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            InkPillButton(
                                if (posterBusy) "海报生成中…" else "生成海报",
                            ) { makePoster() }
                        }
                    }

                    poster?.let { bmp ->
                        Spacer(Modifier.height(16.dp))
                        Box(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(c.inset),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                bmp.asImageBitmap(), "AI 续写海报预览",
                                modifier = Modifier.fillMaxWidth(0.78f)
                                    .aspectRatio(bmp.width.toFloat() / bmp.height),
                                contentScale = ContentScale.Fit,
                            )
                        }
                        if (posterForText != result) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "续写内容已改，这是上一版海报，重新生成后才能保存/分享新版。",
                                fontSize = 12.sp, lineHeight = 16.sp, color = c.warn,
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        val fresh = posterForText == result
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                Modifier.weight(1f).height(52.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(c.inset)
                                    .flymeClickable("保存海报到相册", enabled = fresh) {
                                        scope.launch {
                                            val ok = saveBitmapToGallery(
                                                context, bmp,
                                                "flyme-lyric-continue-" +
                                                    "${System.currentTimeMillis()}.png",
                                            )
                                            vm.toast(
                                                if (ok) "海报已保存到相册（Pictures/FlymeMusic）"
                                                else "保存失败，可改用分享",
                                            )
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "保存到相册", fontSize = 15.sp, lineHeight = 20.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                            }
                            Box(
                                Modifier.weight(1f).height(52.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(c.ink)
                                    .flymeClickable("分享海报", enabled = fresh) {
                                        scope.launch {
                                            val ok = shareBitmap(
                                                context, bmp,
                                                "flyme-lyric-continue-" +
                                                    "${System.currentTimeMillis()}.png",
                                                "分享 AI 续写海报",
                                            )
                                            if (!ok) vm.toast("分享失败，请重试")
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "分享", fontSize = 15.sp, lineHeight = 20.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.onInk,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 续写海报 1080×1440：封面 + 歌名/歌手 + 原词尾句（小字标注）+
 * AI 续写段落 + 页脚声明。封面加载失败用深色底 + 首字，不冒充。
 */
private suspend fun renderLyricContinuePoster(
    context: Context,
    track: Track,
    coverUrl: String,
    originalTail: List<String>,
    continuation: String,
    modelName: String,
): Bitmap = withContext(Dispatchers.IO) {
    val w = 1080
    val h = 1440
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(0xFF111114.toInt())
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // 封面（圆角裁切，居中裁满）
    val coverRect = RectF(90f, 80f, w - 90f, 560f)
    val cover = if (coverUrl.isBlank()) null else try {
        val req = ImageRequest.Builder(context).data(coverUrl)
            .allowHardware(false).size(900).build()
        val r = Coil.imageLoader(context).execute(req)
        (r as? SuccessResult)?.drawable?.let {
            (it as? android.graphics.drawable.BitmapDrawable)?.bitmap
        }
    } catch (_: Exception) {
        null
    }
    canvas.save()
    val clip = Path().apply {
        addRoundRect(coverRect, 36f, 36f, Path.Direction.CW)
    }
    canvas.clipPath(clip)
    if (cover != null && cover.width > 0 && cover.height > 0) {
        val scale = maxOf(
            coverRect.width() / cover.width, coverRect.height() / cover.height,
        )
        val srcW = (coverRect.width() / scale).toInt().coerceIn(1, cover.width)
        val srcH = (coverRect.height() / scale).toInt().coerceIn(1, cover.height)
        canvas.drawBitmap(
            cover,
            Rect(
                (cover.width - srcW) / 2, (cover.height - srcH) / 2,
                (cover.width + srcW) / 2, (cover.height + srcH) / 2,
            ),
            coverRect,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )
    } else {
        paint.color = 0xFF2C2C33.toInt()
        canvas.drawRect(coverRect, paint)
        paint.color = 0xE6FFFFFF.toInt()
        paint.textAlign = Paint.Align.CENTER
        paint.isFakeBoldText = true
        paint.textSize = 180f
        canvas.drawText(
            track.name.take(1).ifBlank { "♪" },
            coverRect.centerX(), coverRect.centerY() + 64f, paint,
        )
        paint.isFakeBoldText = false
    }
    canvas.restore()

    var y = 640f
    paint.textAlign = Paint.Align.CENTER
    paint.color = 0xFFF2F2F4.toInt()
    paint.isFakeBoldText = true
    paint.textSize = 52f
    y = drawWrapped(canvas, paint, "《${track.name}》", w / 2f, y, w - 180f, 64f)
    paint.isFakeBoldText = false
    paint.textSize = 34f
    paint.alpha = 190
    y = drawWrapped(canvas, paint, track.artistText, w / 2f, y + 6f, w - 180f, 44f)
    paint.alpha = 255

    if (originalTail.isNotEmpty()) {
        y += 30f
        paint.textSize = 30f
        paint.color = 0xFFA7A7AE.toInt()
        y = drawWrapped(
            canvas, paint, "原词尾句：" + originalTail.joinToString(" / "),
            w / 2f, y, w - 200f, 40f,
        )
    }

    y += 44f
    paint.color = 0xFF2FBF8F.toInt()
    paint.isFakeBoldText = true
    paint.textSize = 34f
    canvas.drawText("— AI 续写 —", w / 2f, y, paint)
    paint.isFakeBoldText = false
    y += 26f

    // 续写正文：按可用高度自动缩字号，保证整段放得下
    val footerY = h - 70f
    val availH = footerY - y - 30f
    var fontSize = 46f
    var lines = wrapLines(paint.apply { textSize = fontSize }, continuation, w - 200f)
    while (lines.size * fontSize * 1.45f > availH && fontSize > 26f) {
        fontSize -= 2f
        lines = wrapLines(paint.apply { textSize = fontSize }, continuation, w - 200f)
    }
    paint.color = 0xFFF2F2F4.toInt()
    val lineH = fontSize * 1.45f
    var ly = y + fontSize
    for (line in lines) {
        if (ly > footerY - 20f) break
        canvas.drawText(line, w / 2f, ly, paint)
        ly += lineH
    }

    paint.textSize = 28f
    paint.color = 0xFF93939C.toInt()
    canvas.drawText(
        "AI 续写 · 非原歌词" +
            (if (modelName.isNotBlank()) " · $modelName" else "") +
            " · Flyme Music",
        w / 2f, footerY, paint,
    )
    bmp
}

/** 按最大宽度折行（保留原有换行），返回行列表。 */
private fun wrapLines(paint: Paint, text: String, maxWidth: Float): List<String> {
    val out = mutableListOf<String>()
    for (raw in text.lines()) {
        var rest = raw.trim()
        if (rest.isEmpty()) continue
        while (rest.isNotEmpty()) {
            val count = paint.breakText(rest, true, maxWidth, null)
            if (count <= 0) break
            out.add(rest.substring(0, count))
            rest = rest.substring(count).trimStart()
        }
    }
    return out
}

/** 居中绘制折行文本，返回最后一行基线 + 行高（下一段起始参考）。 */
private fun drawWrapped(
    canvas: Canvas, paint: Paint, text: String,
    cx: Float, topY: Float, maxWidth: Float, lineH: Float,
): Float {
    var y = topY
    for (line in wrapLines(paint, text, maxWidth)) {
        y += lineH
        canvas.drawText(line, cx, y, paint)
    }
    return y
}
