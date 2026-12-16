package com.xthlove.flymemusic.ui

import android.graphics.Bitmap
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import coil.Coil
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 封面多色调色盘：从封面提取主色 / 辅色 / 点缀色三组色相，
 * 生成整页配色（背景多色融合、彩胶双色、深色主色文字与播放钮、
 * 点缀色小面积点缀）。封面是绿就是绿、带粉就透粉，每首不同；
 * 灰 / 白 / 近黑封面回退中性灰绿 + 冷蓝 + 暖橙的低饱和组合。
 */
data class CoverPalette(
    val hue: Float, val sat: Float,
    val bgTop: Color, val bgMid: Color, val bgBottom: Color,
    /** 主色光晕（背景左上径向融合，流动光斑之一） */
    val bgGlowPrimary: Color,
    /** 辅色光晕（背景右上径向融合） */
    val bgGlow: Color,
    /** 点缀色光晕（背景左下径向融合，面积小、透明度低） */
    val bgGlowAccent: Color,
    /** 歌名 / 当前歌词行等深色版主色（深色模式为提亮版，保证可读） */
    val deep: Color,
    val deepSoft: Color,
    /** 大圆播放钮底色：始终深色版主色，白图标可读 */
    val button: Color,
    val vinyl: Color, val vinylDark: Color,
    /** 彩胶第二色（辅色），与主色做环形 / 扫掠渐变交融 */
    val vinylSecond: Color,
    /** 点缀色：进度条已播段、标签等小面积使用 */
    val accent: Color,
    val accentSoft: Color,
)

/** 三组色相 + 饱和度（提取结果 / 中性回退）。 */
data class CoverHues(
    val primaryHue: Float, val primarySat: Float,
    val secondaryHue: Float, val secondarySat: Float,
    val accentHue: Float, val accentSat: Float,
    val neutral: Boolean = false,
)

private val NEUTRAL_HUES = CoverHues(
    primaryHue = 165f, primarySat = 0.13f,
    secondaryHue = 205f, secondarySat = 0.11f,
    accentHue = 32f, accentSat = 0.20f,
    neutral = true,
)

/**
 * 取色柔和化（算法层，不只靠 alpha）：饱和度非线性压缩——
 * 低饱和基本保留、高饱和强力压回，封顶 [cap]；再抬明度下限
 * 由调用方给出。封面再艳，落到界面上也只是淡淡的色气，
 * 不会出现正红 / 正绿 / 正蓝那种廉价高饱和块面。
 */
private fun softenSat(raw: Float, cap: Float): Float {
    val s = raw.coerceIn(0f, 1f)
    // s^0.72 拉开低段、压平高段，再乘 0.62 整体降档
    val compressed = Math.pow(s.toDouble(), 0.72).toFloat() * 0.62f
    return compressed.coerceIn(0.05f, cap)
}

private fun hueDist(a: Float, b: Float): Float {
    val d = abs(a - b) % 360f
    return if (d > 180f) 360f - d else d
}

/**
 * 从封面位图采样提取 3 组主色：64×64 采样，色相 36 桶，
 * 权重 = 饱和度² × 明度因子（过暗 / 过亮像素降权），相邻桶平滑。
 * 主色 = 权重最高桶；辅色 = 与主色色相距 ≥60° 的最高桶
 * （权重不足主色 10% 时按主色 +38° 类推色派生）；
 * 点缀色 = 与主 / 辅都拉开距离的最高桶
 * （不足 6% 时按主色 +150° 互补方向派生，只小面积用）。
 * 彩色像素太少（灰 / 白 / 近黑封面）回退中性组合。
 */
fun extractCoverHues(bitmap: Bitmap): CoverHues {
    val size = 64
    val small = Bitmap.createScaledBitmap(bitmap, size, size, true)
    val buckets = FloatArray(36)
    val satSum = FloatArray(36)
    val hsv = FloatArray(3)
    var totalW = 0f
    for (y in 0 until size) for (x in 0 until size) {
        android.graphics.Color.colorToHSV(small.getPixel(x, y), hsv)
        val s = hsv[1]; val v = hsv[2]
        if (s < 0.10f || v < 0.08f || v > 0.98f) continue
        val b = ((hsv[0] / 10f).toInt()).coerceIn(0, 35)
        val vFactor = (1f - abs(v - 0.55f) * 0.8f).coerceIn(0.25f, 1f)
        val w = s * s * vFactor
        buckets[b] += w; satSum[b] += s * w; totalW += w
    }
    if (small !== bitmap) small.recycle()
    // 相邻桶平滑，避免色相被桶边界劈开
    val smooth = FloatArray(36) { i ->
        buckets[i] + 0.5f * (buckets[(i + 35) % 36] + buckets[(i + 1) % 36])
    }
    var primary = -1; var primaryW = 0f
    for (i in 0 until 36) if (smooth[i] > primaryW) { primaryW = smooth[i]; primary = i }
    if (primary < 0 || totalW < 8f || primaryW < 6f) return NEUTRAL_HUES

    fun bucketHue(i: Int): Float {
        // 用相邻桶权重微调桶中心，色相更贴真实主色
        val prev = buckets[(i + 35) % 36]; val next = buckets[(i + 1) % 36]
        val denom = prev + buckets[i] + next
        val shift = if (denom > 0f) (next - prev) / denom * 5f else 0f
        return (i * 10f + 5f + shift + 360f) % 360f
    }
    fun bucketSat(i: Int): Float =
        // 提取层即柔和化：原始饱和先压缩封顶，后续派生不再放大
        if (buckets[i] > 0f) softenSat(satSum[i] / buckets[i], cap = 0.46f) else 0.22f

    val pHue = bucketHue(primary); val pSat = bucketSat(primary)

    var secondary = -1; var secondaryW = 0f
    for (i in 0 until 36) {
        if (hueDist(bucketHue(i), pHue) < 60f) continue
        if (smooth[i] > secondaryW) { secondaryW = smooth[i]; secondary = i }
    }
    val sHue: Float; val sSat: Float
    if (secondary >= 0 && secondaryW >= primaryW * 0.10f) {
        sHue = bucketHue(secondary); sSat = bucketSat(secondary)
    } else {
        sHue = (pHue + 38f) % 360f; sSat = pSat * 0.80f
    }

    var accent = -1; var accentW = 0f
    for (i in 0 until 36) {
        val h = bucketHue(i)
        if (hueDist(h, pHue) < 50f || hueDist(h, sHue) < 40f) continue
        if (smooth[i] > accentW) { accentW = smooth[i]; accent = i }
    }
    val aHue: Float; val aSat: Float
    if (accent >= 0 && accentW >= primaryW * 0.06f) {
        aHue = bucketHue(accent); aSat = bucketSat(accent)
    } else {
        aHue = (pHue + 150f) % 360f; aSat = min(pSat + 0.05f, 0.42f)
    }
    return CoverHues(pHue, pSat, sHue, sSat, aHue, aSat)
}

fun paletteFromHues(hues: CoverHues, dark: Boolean): CoverPalette {
    fun hsv(h: Float, s: Float, v: Float, a: Float = 1f): Color {
        val c = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s.coerceIn(0f, 1f), v)))
        return if (a < 1f) c.copy(alpha = a) else c
    }
    val p = hues.primaryHue; val s = hues.secondaryHue; val a = hues.accentHue
    // 二次封顶（morph 途中 / 中性回退也受约束）：界面饱和上限远低于封面本身
    val pSat = softenSat(hues.primarySat, cap = 0.38f)
    val sSat = softenSat(hues.secondarySat, cap = 0.36f)
    val aSat = softenSat(hues.accentSat, cap = 0.42f)
    return if (dark) CoverPalette(
        hue = p, sat = pSat,
        // 深色同步克制：底色压暗且降饱和，光晕只剩微光，文字提亮但不艳
        bgTop = hsv(p, pSat * 0.55f, 0.17f),
        bgMid = lerp(hsv(p, pSat * 0.42f, 0.105f), hsv(s, sSat * 0.42f, 0.105f), 0.5f),
        bgBottom = hsv(s, sSat * 0.28f, 0.055f),
        bgGlowPrimary = hsv(p, pSat * 0.85f, 0.30f, 0.20f),
        bgGlow = hsv(s, sSat * 0.85f, 0.32f, 0.22f),
        bgGlowAccent = hsv(a, aSat * 0.80f, 0.28f, 0.15f),
        deep = hsv(p, min(pSat + 0.04f, 0.40f), 0.87f),
        deepSoft = hsv(p, pSat * 0.55f, 0.72f),
        button = hsv(p, min(pSat + 0.04f, 0.42f), 0.36f),
        vinyl = hsv(p, pSat * 0.80f, 0.50f, 0.52f),
        vinylDark = hsv(p, pSat * 0.85f, 0.36f, 0.60f),
        vinylSecond = hsv(s, sSat * 0.80f, 0.54f, 0.46f),
        accent = hsv(a, min(aSat + 0.04f, 0.46f), 0.64f),
        accentSoft = hsv(a, aSat * 0.50f, 0.28f),
    ) else CoverPalette(
        hue = p, sat = pSat,
        // 浅色透明玻璃为主：整页近白 / 浅灰，取色只作淡淡晕染；
        // 明度下限抬到 0.96+，顶部不再是饱和色块
        bgTop = hsv(p, pSat * 0.52f, 0.965f),
        bgMid = lerp(hsv(p, pSat * 0.36f, 0.982f), hsv(s, sSat * 0.36f, 0.982f), 0.45f),
        bgBottom = lerp(hsv(s, sSat * 0.20f, 0.994f), Color.White, 0.45f),
        bgGlowPrimary = hsv(p, pSat * 0.90f, 0.90f, 0.20f),
        bgGlow = hsv(s, sSat * 0.90f, 0.89f, 0.22f),
        bgGlowAccent = hsv(a, aSat * 0.75f, 0.91f, 0.15f),
        // 文字色：降饱和但保明度差，近白底上依然读得清
        deep = hsv(p, min(pSat + 0.10f, 0.46f), 0.30f),
        deepSoft = hsv(p, pSat * 0.68f, 0.44f),
        // 播放钮柔和版取色（玻璃钮的色晕 / 选中态用，不再深色实块）
        button = hsv(p, min(pSat + 0.06f, 0.44f), 0.42f),
        // 彩胶降饱和提亮 + 更透：像浅色玻璃唱片
        vinyl = hsv(p, pSat * 0.72f, 0.84f, 0.52f),
        vinylDark = hsv(p, pSat * 0.80f, 0.64f, 0.62f),
        vinylSecond = hsv(s, sSat * 0.72f, 0.86f, 0.48f),
        accent = hsv(a, min(aSat + 0.05f, 0.46f), 0.62f),
        accentSoft = hsv(a, aSat * 0.55f, 0.94f),
    )
}

/**
 * 按封面生成调色盘：换歌重新取色，HSV 空间 900ms 平滑 morph。
 * 封面 URL 短暂为空（切歌瞬间封面未回填）先保留上一首颜色，
 * 持续为空才回退中性色，避免闪一下灰。
 */
@Composable
fun rememberCoverPalette(coverUrl: String, dark: Boolean): CoverPalette {
    val ctx = LocalContext.current
    var hues by remember { mutableStateOf(NEUTRAL_HUES) }
    LaunchedEffect(coverUrl) {
        if (coverUrl.isBlank()) {
            delay(400)
            hues = NEUTRAL_HUES
            return@LaunchedEffect
        }
        try {
            val loader = Coil.imageLoader(ctx) // 与封面共用全局缓存，不再每次新建
            val req = ImageRequest.Builder(ctx).data(coverUrl)
                .allowHardware(false).size(160).build()
            val result = loader.execute(req)
            val bmp = (result as? SuccessResult)?.drawable?.let {
                (it as? android.graphics.drawable.BitmapDrawable)?.bitmap
            }
            hues = if (bmp != null) {
                withContext(Dispatchers.Default) { extractCoverHues(bmp) }
            } else NEUTRAL_HUES
        } catch (_: Exception) {
            hues = NEUTRAL_HUES
        }
    }
    // 切歌颜色 morph：在 HSV 空间插值（色相走最短弧），
    // 避免 RGB 直线插值穿过灰区发脏；900ms 缓入缓出。
    val pHue = remember { Animatable(NEUTRAL_HUES.primaryHue) }
    val pSat = remember { Animatable(NEUTRAL_HUES.primarySat) }
    val sHue = remember { Animatable(NEUTRAL_HUES.secondaryHue) }
    val sSat = remember { Animatable(NEUTRAL_HUES.secondarySat) }
    val aHue = remember { Animatable(NEUTRAL_HUES.accentHue) }
    val aSat = remember { Animatable(NEUTRAL_HUES.accentSat) }
    LaunchedEffect(hues) {
        val spec = tween<Float>(900, easing = FastOutSlowInEasing)
        fun shortestTarget(from: Float, to: Float): Float {
            var d = (to - from) % 360f
            if (d > 180f) d -= 360f
            if (d < -180f) d += 360f
            return from + d
        }
        launch { pHue.animateTo(shortestTarget(pHue.value, hues.primaryHue), spec) }
        launch { pSat.animateTo(hues.primarySat, spec) }
        launch { sHue.animateTo(shortestTarget(sHue.value, hues.secondaryHue), spec) }
        launch { sSat.animateTo(hues.secondarySat, spec) }
        launch { aHue.animateTo(shortestTarget(aHue.value, hues.accentHue), spec) }
        launch { aSat.animateTo(hues.accentSat, spec) }
    }
    val animated = CoverHues(
        primaryHue = ((pHue.value % 360f) + 360f) % 360f, primarySat = pSat.value,
        secondaryHue = ((sHue.value % 360f) + 360f) % 360f, secondarySat = sSat.value,
        accentHue = ((aHue.value % 360f) + 360f) % 360f, accentSat = aSat.value,
        neutral = hues.neutral,
    )
    return paletteFromHues(animated, dark)
}

/**
 * 系统动画缩放（开发者选项 Animator duration scale）。
 * Compose 动画默认不读它，这里手动尊重：0 = 系统已关动画，
 * 播放页动态效果整体停；其它值按比例缩放流动速度。
 */
@Composable
fun rememberSystemAnimatorScale(): Float {
    val ctx = LocalContext.current
    return remember {
        try {
            Settings.Global.getFloat(
                ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
            )
        } catch (e: Exception) { 1f }
    }
}

/**
 * 动态取色运动时钟：phase 单位为「运动秒」，播放时推进、
 * 暂停时速度 1.4 秒缓停到 0（光晕停在当前位置不跳变），
 * 减少动态效果时完全冻结。发布节流到约 30fps 省电，
 * 读 phase 的 Canvas/graphicsLayer 只失效绘制层不重组。
 */
@Composable
fun rememberMotionPhase(
    isPlaying: Boolean,
    motionEnabled: Boolean,
    speedScale: Float = 1f,
): State<Float> {
    val phase = remember { mutableFloatStateOf(0f) }
    val speed = remember { Animatable(0f) }
    LaunchedEffect(isPlaying, motionEnabled) {
        speed.animateTo(
            if (isPlaying && motionEnabled) 1f else 0f,
            tween(1400, easing = FastOutSlowInEasing),
        )
    }
    LaunchedEffect(isPlaying, motionEnabled, speedScale) {
        if (!motionEnabled) return@LaunchedEffect
        var lastFrame = withFrameMillis { it }
        var lastPublish = lastFrame
        var pending = 0f
        while (true) {
            val frame = withFrameMillis { it }
            val dt = (frame - lastFrame) / 1000f
            lastFrame = frame
            if (speed.value > 0.002f) {
                pending += dt * speed.value * speedScale.coerceIn(0.25f, 2f)
                if (frame - lastPublish >= 33) { // 约 30fps 发布
                    var next = phase.floatValue + pending
                    if (next > 3600f) next %= 3600f // 防长时间播放浮点精度衰减
                    phase.floatValue = next
                    pending = 0f
                    lastPublish = frame
                }
            } else if (!isPlaying) {
                break // 已缓停，退出帧循环省电；再播放时 effect 重启
            }
        }
    }
    return phase
}

/** 色相微漂移：保持饱和/明度/透明度，只转色相（度）。 */
fun Color.shiftHue(degrees: Float): Color {
    if (degrees == 0f) return this
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(
        android.graphics.Color.argb(
            (alpha * 255).toInt(), (red * 255).toInt(),
            (green * 255).toInt(), (blue * 255).toInt(),
        ), hsv,
    )
    hsv[0] = ((hsv[0] + degrees) % 360f + 360f) % 360f
    return Color(android.graphics.Color.HSVToColor((alpha * 255).toInt(), hsv))
}

/**
 * 背景多色融合 + 动态流动：纵向 主色→主辅融合→近白 渐变打底，
 * 三团径向光斑（主色左上 / 辅色右上 / 点缀左下）随运动时钟
 * 缓慢位移、呼吸（半径与透明度正弦起伏）、色相 ±6° 微漂移。
 * 播放时流动、暂停缓停；phase 为 null 时静态构图（旧调用兼容）。
 * 光斑透明度克制、位移幅度小，高级不刺眼。
 */
@Composable
fun CoverGradientBackground(palette: CoverPalette, phase: State<Float>? = null) {
    Canvas(Modifier.fillMaxSize()) {
        val t = phase?.value ?: 0f
        drawRect(
            brush = Brush.verticalGradient(
                0f to palette.bgTop, 0.45f to palette.bgMid, 1f to palette.bgBottom,
            )
        )
        // 每团光斑：大半径、低 alpha 的淡淡晕染；位移幅度收小、周期拉长，
        // 流动感保留但更轻更透，不抢内容
        val blobs = listOf(
            GlowBlob(palette.bgGlowPrimary, 0.08f, 0.00f, 0.95f, 34f, 0f, 0.06f, 0.035f),
            GlowBlob(palette.bgGlow, 0.92f, 0.05f, 1.02f, 42f, 2.1f, 0.055f, 0.04f),
            GlowBlob(palette.bgGlowAccent, 0.00f, 0.82f, 0.78f, 50f, 4.2f, 0.05f, 0.035f),
        )
        for (blob in blobs) {
            val angle = (t / blob.periodSec * 2 * PI + blob.phaseOffset).toFloat()
            val center = Offset(
                size.width * (blob.baseX + cos(angle) * blob.ampX),
                size.height * (blob.baseY + sin(angle) * blob.ampY),
            )
            // 呼吸：半径 ±4%、透明度 ±8%，与位移错相位
            val breath = sin(angle * 0.5f + blob.phaseOffset)
            val radius = size.width * blob.radiusFrac * (1f + breath * 0.04f)
            val drifted = blob.color.shiftHue(sin(angle * 0.33f) * 3f)
            val alpha = (drifted.alpha * (1f + breath * 0.08f)).coerceIn(0f, 1f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        drifted.copy(alpha = alpha),
                        drifted.copy(alpha = 0f),
                    ),
                    center = center, radius = radius,
                ),
                radius = radius, center = center,
            )
        }
        // 玻璃高光罩：浅色底顶部一层近白透光，压住色晕、提通透感；
        // 深色底只留极弱的顶部微光
        val light = palette.bgTop.red + palette.bgTop.green + palette.bgTop.blue > 1.5f
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = if (light) 0.34f else 0.05f),
                    Color.White.copy(alpha = if (light) 0.10f else 0.015f),
                    Color.White.copy(alpha = 0f),
                ),
                startY = 0f, endY = size.height * 0.55f,
            )
        )
    }
}

/** 背景光斑参数：基准位置（宽高比例）+ 轨迹周期/相位/幅度。 */
private data class GlowBlob(
    val color: Color, val baseX: Float, val baseY: Float,
    val radiusFrac: Float, val periodSec: Float,
    val phaseOffset: Float, val ampX: Float, val ampY: Float,
)
