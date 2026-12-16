package com.xthlove.flymemusic.ui

import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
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
import androidx.core.content.FileProvider
import coil.Coil
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

/**
 * 37. 歌词壁纸导出/设置：当前歌词句 + 封面取色，生成壁纸尺寸图，
 * 可保存到相册、分享，或经 WallpaperManager 一键设为桌面/锁屏壁纸。
 *
 * 权限与裁剪限制（如实）：
 * - 直设壁纸需要普通权限 SET_WALLPAPER 在 AndroidManifest 声明
 *   （待接入的共享改动，见报告）；未声明时 setBitmap 抛
 *   SecurityException，本页捕获后提示，并提供「系统裁剪设置」
 *   兜底（ACTION_CROP_AND_SET_WALLPAPER，不需要该权限，
 *   但个别 ROM 没有处理该 Intent 的应用时会失败）。
 * - 锁屏单独设置走 FLAG_LOCK（API 24+，本工程 minSdk 26）；
 *   部分 ROM 不支持桌面/锁屏分开，可能同时改桌面或忽略锁屏。
 * - 图按所选尺寸整幅绘制并传 visibleCropHint=整图；系统仍可能
 *   因滚动壁纸/刘海/时钟组件居中裁剪，所以歌词避开顶部时钟区
 *   与四边，重要内容都在画面中下部安全区。
 * - 保存相册走 MediaStore，Android 10+ 免权限；9 及以下会失败，
 *   可改用分享（与歌词海报同一口径）。
 */

private val WALLPAPER_STYLES = listOf("封面全幅", "取色渐变", "极简深色")

@Composable
fun LyricWallpaperPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌词壁纸")
            Text(
                "把正在听的这句歌词做成壁纸，颜色跟着封面走。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            LyricWallpaperContent(vm)
        }
    }
}

/** 播放页「更多」里可直接弹的版本（待接入，见报告）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricWallpaperSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 36.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                "歌词壁纸", fontSize = 20.sp, lineHeight = 26.sp,
                fontWeight = FontWeight.Bold, color = c.ink,
            )
            Spacer(Modifier.height(14.dp))
            LyricWallpaperContent(vm)
        }
    }
}

@Composable
private fun LyricWallpaperContent(vm: AppViewModel) {
    val state by vm.player.state.collectAsState()
    val track = state.current

    if (track == null) {
        EmptyCard("还没有在播的歌", "先播放一首歌，再回来把它的歌词做成壁纸。")
        return
    }
    LyricWallpaperInner(vm, track)
}

@Composable
private fun LyricWallpaperInner(vm: AppViewModel, track: Track) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by vm.player.state.collectAsState()
    val palette = LocalCoverPalette.current

    val lyrics = state.lyrics
    val currentIdx = lyrics.indexOfLast { it.timeMs <= state.positionMs }
        .coerceAtLeast(0)
    var followCurrent by remember(track.key) { mutableStateOf(true) }
    var lineIndex by remember(track.key) { mutableIntStateOf(currentIdx) }
    LaunchedEffect(currentIdx, followCurrent) {
        if (followCurrent) lineIndex = currentIdx
    }
    val line: LyricLine? = lyrics.getOrNull(lineIndex)

    var styleIdx by remember { mutableIntStateOf(1) }
    // 尺寸：0 本机推荐（WallpaperManager 期望的最小宽高，常为屏宽 2 倍以支持滚动）
    val recommended = remember {
        val wm = WallpaperManager.getInstance(context)
        val w = wm.desiredMinimumWidth
        val h = wm.desiredMinimumHeight
        if (w > 0 && h > 0) w to h
        else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }
    val sizes = listOf(
        recommended,
        1080 to 2400,
        1440 to 3200,
    )
    var sizeIdx by remember { mutableIntStateOf(0) }
    val (outW, outH) = sizes[sizeIdx]

    val coverUrl = state.coverUrl.ifBlank { track.coverUrl }
    var cover by remember(track.key, coverUrl) { mutableStateOf<Bitmap?>(null) }
    var coverLoaded by remember(track.key, coverUrl) { mutableStateOf(false) }
    LaunchedEffect(track.key, coverUrl) {
        cover = loadWallpaperCover(context, coverUrl)
        coverLoaded = true
    }

    var preview by remember { mutableStateOf<Bitmap?>(null) }
    // 调色盘切歌时逐帧 morph，全尺寸重绘不能跟着每帧跑：色相分桶后才重绘
    val paletteKey = (palette.hue / 15f).toInt()
    LaunchedEffect(
        track.key, lineIndex, line?.text, styleIdx, outW, outH, cover, coverLoaded,
        paletteKey,
    ) {
        if (!coverLoaded) return@LaunchedEffect
        preview = withContext(Dispatchers.Default) {
            renderLyricWallpaper(track, line, cover, palette, styleIdx, outW, outH)
        }
    }

    var busy by remember { mutableStateOf(false) }
    val fileName = remember(track.key) {
        "flyme-wallpaper-${System.currentTimeMillis()}.png"
    }

    fun setWallpaper(flag: Int, label: String) {
        val bmp = preview ?: return
        scope.launch {
            // 系统功能首次确认：确认后才设壁纸
            if (!vm.confirmSystemFirstUse(SystemGates.WALLPAPER)) {
                vm.toast(systemGateDeclinedText(SystemGates.WALLPAPER))
                return@launch
            }
            busy = true
            val result = withContext(Dispatchers.IO) {
                try {
                    WallpaperManager.getInstance(context)
                        .setBitmap(bmp, Rect(0, 0, bmp.width, bmp.height), true, flag)
                    null
                } catch (e: SecurityException) {
                    "permission"
                } catch (e: Exception) {
                    e.message ?: "设置失败"
                }
            }
            busy = false
            vm.toast(
                when (result) {
                    null -> "已设为${label}壁纸"
                    "permission" -> "直设需要 SET_WALLPAPER 权限声明（待接入），先用下方「系统裁剪设置」"
                    else -> "设置${label}壁纸失败：$result"
                },
            )
        }
    }

    Column {
        // 预览（按壁纸比例限高）
        Box(
            Modifier.fillMaxWidth().heightIn(max = 520.dp),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = preview
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "歌词壁纸预览：《${track.name}》",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.heightIn(max = 520.dp)
                        .clip(RoundedCornerShape(20.dp)),
                )
            } else {
                CircularProgressIndicator(
                    Modifier.size(28.dp), color = c.ink, strokeWidth = 2.5.dp,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        SceneNote("输出尺寸 ${outW}×${outH}；顶部留给时钟组件，歌词在中下部安全区。")
        Spacer(Modifier.height(14.dp))

        SceneCardTitle("样式")
        Spacer(Modifier.height(10.dp))
        SegmentedControl(WALLPAPER_STYLES, styleIdx) { styleIdx = it }
        Spacer(Modifier.height(16.dp))

        SceneCardTitle("尺寸")
        Spacer(Modifier.height(10.dp))
        SegmentedControl(
            listOf(
                "本机推荐 ${recommended.first}×${recommended.second}",
                "1080×2400",
                "1440×3200",
            ),
            sizeIdx,
        ) { sizeIdx = it }
        Spacer(Modifier.height(16.dp))

        SceneCardTitle("歌词句")
        Spacer(Modifier.height(10.dp))
        if (lyrics.isEmpty()) {
            SceneNote("这首歌暂时没有歌词，壁纸上会用歌名作主文案，不编造歌词。")
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SceneActionChip(Icons.Outlined.ChevronLeft, "上一句") {
                    followCurrent = false
                    lineIndex = (lineIndex - 1).coerceAtLeast(0)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    line?.text?.ifBlank { "···" } ?: "",
                    fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                SceneActionChip(Icons.Outlined.ChevronRight, "下一句") {
                    followCurrent = false
                    lineIndex = (lineIndex + 1).coerceAtMost(lyrics.lastIndex)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SceneActionChip(
                    Icons.Outlined.Wallpaper,
                    if (followCurrent) "跟随当前句：开" else "跟随当前句：关",
                ) {
                    followCurrent = !followCurrent
                    if (followCurrent) lineIndex = currentIdx
                }
                SceneNote("第 ${lineIndex + 1} / ${lyrics.size} 句")
            }
        }
        Spacer(Modifier.height(18.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            InkPillButton("设为桌面壁纸") {
                if (!busy) setWallpaper(WallpaperManager.FLAG_SYSTEM, "桌面")
            }
            SceneActionChip(Icons.Outlined.Lock, "设为锁屏") {
                if (!busy) setWallpaper(WallpaperManager.FLAG_LOCK, "锁屏")
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SceneActionChip(Icons.Outlined.Crop, "系统裁剪设置") {
                val bmp = preview
                if (bmp != null && !busy) {
                    busy = true
                    scope.launch {
                        val ok = launchSystemWallpaperCrop(context, bmp, fileName)
                        busy = false
                        if (!ok) vm.toast("这台设备没有系统壁纸裁剪界面，可先保存到相册再手动设置")
                    }
                }
            }
            SceneActionChip(Icons.Outlined.Download, "保存到相册") {
                val bmp = preview
                if (bmp != null && !busy) {
                    busy = true
                    scope.launch {
                        val ok = saveBitmapToGallery(context, bmp, fileName)
                        busy = false
                        vm.toast(
                            if (ok) "壁纸已保存到相册（Pictures/FlymeMusic）"
                            else "保存失败（Android 9 及以下不支持免权限保存），可改用分享",
                        )
                    }
                }
            }
            SceneActionChip(Icons.Outlined.Share, "分享") {
                val bmp = preview
                if (bmp != null && !busy) {
                    busy = true
                    scope.launch {
                        val ok = shareBitmap(context, bmp, fileName, "分享歌词壁纸")
                        busy = false
                        if (!ok) vm.toast("分享失败，请重试")
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        SceneNote(
            "直设壁纸需要 SET_WALLPAPER 普通权限在清单里声明（待接入共享改动）；" +
                "未声明时会提示并可改用「系统裁剪设置」（不需要该权限，个别 ROM 可能没有这个界面）。" +
                "锁屏单独设置部分 ROM 不支持，可能同时改桌面或被忽略。" +
                "系统仍可能居中裁剪或滚动壁纸，歌词已避开顶部与边缘。",
        )
    }
}

/** 系统裁剪设置壁纸：写缓存 PNG 经 FileProvider 交给系统界面，不需要 SET_WALLPAPER。 */
private suspend fun launchSystemWallpaperCrop(
    context: Context, bitmap: Bitmap, name: String,
): Boolean {
    val uri = withContext(Dispatchers.IO) {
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
        val intent = Intent(WallpaperManager.ACTION_CROP_AND_SET_WALLPAPER).apply {
            setDataAndType(uri, "image/png")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: Exception) {
        false
    }
}

private suspend fun loadWallpaperCover(context: Context, url: String): Bitmap? {
    if (url.isBlank()) return null
    return try {
        val req = ImageRequest.Builder(context).data(url)
            .allowHardware(false).size(1080).build()
        val result = Coil.imageLoader(context).execute(req)
        (result as? SuccessResult)?.drawable?.let {
            (it as? android.graphics.drawable.BitmapDrawable)?.bitmap
        }
    } catch (_: Exception) {
        null
    }
}

// ---------------- 壁纸绘制 ----------------

private fun wpHsv(hue: Float, sat: Float, value: Float, alpha: Int = 255): Int {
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

private fun wpHueOf(color: androidx.compose.ui.graphics.Color): Float {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(
        android.graphics.Color.argb(
            255,
            (color.red * 255).toInt(), (color.green * 255).toInt(),
            (color.blue * 255).toInt(),
        ),
        hsv,
    )
    return hsv[0]
}

private fun wpTextPaint(
    sizePx: Float, color: Int, bold: Boolean = false,
    align: Paint.Align = Paint.Align.LEFT,
): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = sizePx
    this.color = color
    textAlign = align
    typeface = if (bold) Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    else Typeface.DEFAULT
}

private fun wpCenteredText(
    canvas: Canvas, text: String, centerX: Float, top: Float,
    widthPx: Int, paint: TextPaint, lineSpacing: Float = 1.25f, maxLines: Int = 4,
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

private fun wpDrawCoverCrop(canvas: Canvas, bitmap: Bitmap, rect: RectF) {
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
}

/**
 * 歌词壁纸绘制（任意壁纸尺寸，内部按宽缩放字号）：
 * style 0 封面全幅 + 底部压暗 + 歌词；1 取色渐变 + 封面卡 + 大字歌词；
 * 2 极简深色 + 点缀线 + 大字歌词。无歌词时主文案用歌名。
 */
fun renderLyricWallpaper(
    track: Track,
    line: LyricLine?,
    cover: Bitmap?,
    palette: CoverPalette,
    styleIdx: Int,
    outW: Int,
    outH: Int,
): Bitmap {
    val w = outW.coerceIn(360, 2160)
    val h = outH.coerceIn(640, 3840)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val u = w / 1080f // 以 1080 宽为基准的缩放单位
    val white = android.graphics.Color.WHITE
    val sat = (palette.sat + 0.24f).coerceIn(0.30f, 0.60f)
    val accentHue = wpHueOf(palette.accent)
    val lyricText = line?.text?.ifBlank { null } ?: track.name
    val translation = line?.translation?.ifBlank { null }

    when (styleIdx) {
        0 -> {
            // 封面全幅（无封面回落取色渐变），整体压暗保证白字可读
            if (cover != null && !cover.isRecycled) {
                wpDrawCoverCrop(canvas, cover, RectF(0f, 0f, w.toFloat(), h.toFloat()))
            } else {
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        0f, 0f, w * 0.3f, h.toFloat(),
                        wpHsv(palette.hue, sat, 0.42f),
                        wpHsv(accentHue, sat, 0.16f),
                        Shader.TileMode.CLAMP,
                    )
                }
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            }
            val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, h * 0.35f, 0f, h.toFloat(),
                    android.graphics.Color.argb(40, 0, 0, 0),
                    android.graphics.Color.argb(215, 0, 0, 0),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), shade)
        }
        2 -> {
            canvas.drawColor(android.graphics.Color.rgb(10, 10, 12))
            val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    w * 0.5f, h * 0.62f, w * 0.85f,
                    intArrayOf(
                        wpHsv(palette.hue, sat, 0.45f, 70),
                        android.graphics.Color.TRANSPARENT,
                    ),
                    null, Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(w * 0.5f, h * 0.62f, w * 0.85f, glow)
        }
        else -> {
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, w * 0.35f, h.toFloat(),
                    intArrayOf(
                        wpHsv(palette.hue, sat, 0.34f),
                        wpHsv(palette.hue, sat * 0.92f, 0.19f),
                        wpHsv(accentHue, sat * 0.80f, 0.10f),
                    ),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
            val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    w * 0.1f, h * 0.3f, w * 0.8f,
                    intArrayOf(
                        wpHsv(palette.hue, sat, 0.62f, 64),
                        android.graphics.Color.TRANSPARENT,
                    ),
                    null, Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(w * 0.1f, h * 0.3f, w * 0.8f, glow)
        }
    }

    // 封面卡：渐变样式放在时钟区下方；极简样式小图居中偏上；全幅样式不需要
    var lyricTop = h * 0.58f
    if (styleIdx == 1) {
        val size = 560f * u
        val rect = RectF(
            (w - size) / 2f, h * 0.20f, (w + size) / 2f, h * 0.20f + size,
        )
        val radius = 48f * u
        canvas.save()
        canvas.clipPath(Path().apply {
            addRoundRect(rect, radius, radius, Path.Direction.CW)
        })
        if (cover != null && !cover.isRecycled) {
            wpDrawCoverCrop(canvas, cover, rect)
        } else {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    wpHsv(palette.hue, sat, 0.55f),
                    wpHsv(accentHue, sat, 0.38f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(rect, p)
        }
        canvas.restore()
        lyricTop = rect.bottom + 90f * u
    } else if (styleIdx == 2 && cover != null && !cover.isRecycled) {
        val size = 300f * u
        val rect = RectF(
            (w - size) / 2f, h * 0.24f, (w + size) / 2f, h * 0.24f + size,
        )
        val radius = 36f * u
        canvas.save()
        canvas.clipPath(Path().apply {
            addRoundRect(rect, radius, radius, Path.Direction.CW)
        })
        wpDrawCoverCrop(canvas, cover, rect)
        canvas.restore()
        lyricTop = rect.bottom + 100f * u
    }

    // 歌词主文案（长句降字号，最多 4 行）
    val lyricSize = (when {
        lyricText.length > 42 -> 54f
        lyricText.length > 26 -> 64f
        else -> 76f
    }) * u
    var y = lyricTop
    y += wpCenteredText(
        canvas, lyricText, w / 2f, y, (w - 170f * u).toInt(),
        wpTextPaint(lyricSize, white, bold = true),
        lineSpacing = 1.3f, maxLines = 4,
    )
    if (translation != null && y < h - 420f * u) {
        y += 26f * u
        y += wpCenteredText(
            canvas, translation, w / 2f, y, (w - 210f * u).toInt(),
            wpTextPaint(40f * u, android.graphics.Color.argb(195, 255, 255, 255)),
            lineSpacing = 1.25f, maxLines = 2,
        )
    }

    // 底部落款固定位置（避开手势条区域）
    val accent = wpHsv(accentHue, 0.55f, 0.80f)
    val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        strokeWidth = 5f * u
        strokeCap = Paint.Cap.ROUND
    }
    canvas.drawLine(
        w / 2f - 36f * u, h - 300f * u, w / 2f + 36f * u, h - 300f * u, linePaint,
    )
    wpCenteredText(
        canvas, track.name, w / 2f, h - 268f * u, (w - 170f * u).toInt(),
        wpTextPaint(48f * u, white, bold = true), maxLines = 1,
    )
    val sub = listOf(track.artistText, track.album)
        .filter { it.isNotBlank() }.joinToString(" · ")
    wpCenteredText(
        canvas, sub, w / 2f, h - 196f * u, (w - 170f * u).toInt(),
        wpTextPaint(37f * u, android.graphics.Color.argb(190, 255, 255, 255)),
        maxLines = 1,
    )
    wpCenteredText(
        canvas, "Flyme Music", w / 2f, h - 128f * u, (w - 170f * u).toInt(),
        wpTextPaint(31f * u, android.graphics.Color.argb(140, 255, 255, 255)),
        maxLines = 1,
    )
    return bmp
}
