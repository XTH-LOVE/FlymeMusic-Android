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

/** 量化色块聚合后的候选色：色相 / 原始饱和 / 明度 / 人口占比。 */
private data class SwatchCandidate(
    val hue: Float, val sat: Float, val value: Float, val share: Float,
) {
    /**
     * 主色评分（借 androidx Palette 的 Target 思路：人口 + 饱和 + 明度
     * 加权）：人口开方防大面积底色碾压一切，饱和因子防小面积高饱和
     * logo / 文字抢主色（旧算法权重=饱和² 正是这个毛病），
     * 明度偏离中间降权（近黑近白不适合做主色）。
     */
    fun primaryScore(): Float {
        val pop = Math.sqrt(share.toDouble()).toFloat()
        val satFactor = 0.30f + 0.70f * sat.coerceIn(0f, 1f)
        val lightFactor = (1f - abs(value - 0.55f) * 0.9f).coerceIn(0.3f, 1f)
        return pop * satFactor * lightFactor
    }
}

/**
 * 从封面位图提取 3 组主色（androidx.palette 中位切分量化，
 * 即 kmpalette 移植的原版算法）：
 * - 量化上限 24 色、缩到 112×112 面积再切分，色块带真实人口数，
 *   比逐像素色相桶更贴封面实际构成（大面积底色不会被小块艳色抢走）；
 * - clearFilters() 关掉默认过滤器——它会按肤色规则误杀橙红封面，
 *   改由下面按饱和 / 明度自己筛；
 * - 同色相（±15°）色块先聚合（人口加权圆均值），避免一色被切成
 *   多块后每块人口都显得小；
 * - 主色按人口×饱和×明度评分选（vibrant 与 dominant 的折中），
 *   辅色取色相距 ≥55° 的最高分（不足主色 12% 按 +38° 类推派生），
 *   点缀取与主 / 辅都拉开的最高分（不足 7% 按 +150° 派生）。
 * 彩色人口占比太低（灰 / 白 / 近黑封面）回退中性组合。
 */
fun extractCoverHues(bitmap: Bitmap): CoverHues {
    val palette = try {
        androidx.palette.graphics.Palette.from(bitmap)
            .maximumColorCount(24)
            .resizeBitmapArea(112 * 112)
            .clearFilters()
            .generate()
    } catch (_: Exception) {
        return NEUTRAL_HUES
    }
    val swatches = palette.swatches
    val totalPop = swatches.sumOf { it.population }.toFloat()
    if (totalPop <= 0f) return NEUTRAL_HUES

    // 色块转 HSV 并筛掉无彩 / 极端明度；彩色人口占比决定是否中性回退
    val hsv = FloatArray(3)
    var colorfulPop = 0f
    val raw = ArrayList<SwatchCandidate>(swatches.size)
    for (sw in swatches) {
        android.graphics.Color.colorToHSV(sw.rgb, hsv)
        val share = sw.population / totalPop
        if (hsv[1] < 0.10f || hsv[2] < 0.06f || hsv[2] > 0.99f) continue
        colorfulPop += sw.population
        raw += SwatchCandidate(hsv[0], hsv[1], hsv[2], share)
    }
    if (raw.isEmpty() || colorfulPop / totalPop < 0.05f) return NEUTRAL_HUES

    // 同色相聚合：按人口降序贪心并入 ±15° 内的已有组
    val groups = ArrayList<SwatchCandidate>()
    for (c in raw.sortedByDescending { it.share }) {
        val idx = groups.indexOfFirst { hueDist(it.hue, c.hue) <= 15f }
        if (idx < 0) {
            groups += c
        } else {
            val g = groups[idx]
            val w = g.share + c.share
            // 色相圆均值（处理 0°/360° 跨界）
            val rad = Math.PI / 180.0
            val x = g.share * cos((g.hue * rad).toFloat()) + c.share * cos((c.hue * rad).toFloat())
            val y = g.share * sin((g.hue * rad).toFloat()) + c.share * sin((c.hue * rad).toFloat())
            var hue = (Math.atan2(y.toDouble(), x.toDouble()) / rad).toFloat()
            if (hue < 0f) hue += 360f
            groups[idx] = SwatchCandidate(
                hue = hue,
                sat = (g.sat * g.share + c.sat * c.share) / w,
                value = (g.value * g.share + c.value * c.share) / w,
                share = w,
            )
        }
    }

    fun satOf(c: SwatchCandidate) = softenSat(c.sat, cap = 0.50f)
    val primary = groups.maxByOrNull { it.primaryScore() } ?: return NEUTRAL_HUES
    val pHue = primary.hue; val pSat = satOf(primary)
    val pScore = primary.primaryScore()

    val secondary = groups
        .filter { hueDist(it.hue, pHue) >= 55f }
        .maxByOrNull { it.primaryScore() }
    val sHue: Float; val sSat: Float
    if (secondary != null && secondary.primaryScore() >= pScore * 0.12f) {
        sHue = secondary.hue; sSat = satOf(secondary)
    } else {
        sHue = (pHue + 38f) % 360f; sSat = pSat * 0.72f
    }

    val accent = groups
        .filter { hueDist(it.hue, pHue) >= 50f && hueDist(it.hue, sHue) >= 40f }
        .maxByOrNull { it.primaryScore() }
    val aHue: Float; val aSat: Float
    if (accent != null && accent.primaryScore() >= pScore * 0.07f) {
        aHue = accent.hue; aSat = satOf(accent)
    } else {
        // 派生点缀（封面里没有真实第三色）：互补色相最容易显脏显廉价，
        // 饱和压到主色的 3/4 并封顶，只作小面积冷暖对照、不抢戏
        aHue = (pHue + 150f) % 360f; aSat = min(pSat * 0.75f, 0.34f)
    }
    return CoverHues(pHue, pSat, sHue, sSat, aHue, aSat)
}

/**
 * 取色结果缓存（封面 URL → 三组色相）：播放页 / 一起听 / 海报工坊
 * 多处对同一封面取色只算一次，切回旧歌直接命中不闪中性色。
 * 上限 128 首，LRU 淘汰；线程安全靠 synchronized。
 */
private val coverHuesCache = object : LinkedHashMap<String, CoverHues>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CoverHues>) = size > 128
}

private fun cachedCoverHues(url: String): CoverHues? =
    synchronized(coverHuesCache) { coverHuesCache[url] }

private fun putCoverHues(url: String, hues: CoverHues) {
    synchronized(coverHuesCache) { coverHuesCache[url] = hues }
}

/** WCAG 相对亮度（sRGB 线性化）。 */
private fun Color.relativeLuminance(): Float {
    fun lin(v: Float): Float =
        if (v <= 0.03928f) v / 12.92f
        else Math.pow(((v + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
    return 0.2126f * lin(red) + 0.7152f * lin(green) + 0.0722f * lin(blue)
}

private fun paletteContrastRatio(a: Color, b: Color): Float {
    val la = a.relativeLuminance(); val lb = b.relativeLuminance()
    val hi = maxOf(la, lb); val lo = minOf(la, lb)
    return (hi + 0.05f) / (lo + 0.05f)
}

/**
 * 派生色对比度钳制：色相感知补偿只是估算，黄/绿派生色在近白底、
 * 蓝/紫派生色在深底仍可能跌破可读线。这里按真实 WCAG 对比度
 * 逐档调 HSV 明度（保色相/饱和/透明度）直到达标：
 * 浅底只压暗、深底只提亮，达标即停，不把颜色调过头。
 */
private fun Color.ensureContrastOn(bg: Color, minRatio: Float, darken: Boolean): Color {
    if (paletteContrastRatio(this, bg) >= minRatio) return this
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(
        android.graphics.Color.argb(
            (alpha * 255).toInt(), (red * 255).toInt(),
            (green * 255).toInt(), (blue * 255).toInt(),
        ), hsv,
    )
    var v = hsv[2]
    repeat(48) {
        v = if (darken) (v - 0.02f).coerceAtLeast(0.04f)
            else (v + 0.02f).coerceAtMost(1f)
        val candidate = Color(
            android.graphics.Color.HSVToColor(
                (alpha * 255).toInt(), floatArrayOf(hsv[0], hsv[1], v),
            ),
        )
        if (paletteContrastRatio(candidate, bg) >= minRatio) return candidate
        if (v <= 0.04f || v >= 1f) return candidate
    }
    return this
}

fun paletteFromHues(hues: CoverHues, dark: Boolean): CoverPalette {
    fun hsv(h: Float, s: Float, v: Float, a: Float = 1f): Color {
        val c = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s.coerceIn(0f, 1f), v)))
        return if (a < 1f) c.copy(alpha = a) else c
    }
    val p = hues.primaryHue; val s = hues.secondaryHue; val a = hues.accentHue
    // 饱和只压缩一次：extractCoverHues 已 softenSat 过，这里再压一遍会把
    // 所有封面挤进 0.19–0.38 的窄带——艳的变灰、淡的也灰，换歌像没换色
    // （真机「取色怪/劣质」主因）。此处只封顶，保留封面间真实饱和差；
    // 大面积底色靠下方各档的乘数克制，不靠把源头压扁。
    val pSat = hues.primarySat.coerceIn(0.05f, 0.50f)
    val sSat = hues.secondarySat.coerceIn(0.04f, 0.46f)
    val aSat = hues.accentSat.coerceIn(0.04f, 0.40f)
    // 色相感知明度补偿：同 HSV 明度下黄/绿感知最亮、蓝/紫最暗。
    // 不补偿时黄封面文字是泥橄榄、蓝封面文字黑得发闷——「怪」的另一半。
    // 返回值加到明度上：亮色相压暗保对比，暗色相提亮保色气。
    fun valueComp(hue: Float): Float {
        val h = ((hue % 360f) + 360f) % 360f
        return when {
            h < 20f -> 0f              // 红：基准
            h < 45f -> -0.04f          // 橙
            h < 75f -> -0.11f          // 黄：感知最亮，压最狠
            h < 165f -> -0.06f         // 绿
            h < 200f -> -0.03f         // 青
            h < 265f -> 0.06f          // 蓝：感知最暗，提亮
            h < 320f -> 0.03f          // 紫
            else -> 0.01f              // 品红
        }
    }
    val base = if (dark) CoverPalette(
        hue = p, sat = pSat,
        // 深色同步克制：底色压暗且降饱和，光晕只剩微光，文字提亮但不艳
        bgTop = hsv(p, pSat * 0.50f, 0.17f),
        bgMid = lerp(hsv(p, pSat * 0.38f, 0.105f), hsv(s, sSat * 0.38f, 0.105f), 0.5f),
        bgBottom = hsv(s, sSat * 0.26f, 0.055f),
        bgGlowPrimary = hsv(p, pSat * 0.80f, 0.30f, 0.16f),
        bgGlow = hsv(s, sSat * 0.80f, 0.32f, 0.17f),
        bgGlowAccent = hsv(a, aSat * 0.72f, 0.28f, 0.11f),
        deep = hsv(p, min(pSat + 0.02f, 0.42f), (0.88f + valueComp(p) * 0.4f).coerceIn(0.80f, 0.93f)),
        deepSoft = hsv(p, pSat * 0.52f, 0.74f),
        button = hsv(p, min(pSat + 0.02f, 0.44f), (0.38f + valueComp(p) * 0.5f).coerceIn(0.30f, 0.44f)),
        // 彩胶更透：玻璃唱片感，底色光晕能透上来，不再是实色塑料盘
        vinyl = hsv(p, pSat * 0.72f, 0.50f, 0.42f),
        vinylDark = hsv(p, pSat * 0.78f, 0.36f, 0.50f),
        vinylSecond = hsv(s, sSat * 0.72f, 0.54f, 0.38f),
        accent = hsv(a, min(aSat + 0.02f, 0.44f), (0.66f + valueComp(a)).coerceIn(0.55f, 0.74f)),
        accentSoft = hsv(a, aSat * 0.48f, 0.28f),
    ) else CoverPalette(
        hue = p, sat = pSat,
        // 浅色透明玻璃为主：整页近白 / 浅灰，取色只作淡淡晕染；
        // 明度下限抬到 0.96+，顶部不再是饱和色块
        bgTop = hsv(p, pSat * 0.44f, 0.97f),
        bgMid = lerp(hsv(p, pSat * 0.30f, 0.984f), hsv(s, sSat * 0.30f, 0.984f), 0.45f),
        bgBottom = lerp(hsv(s, sSat * 0.18f, 0.994f), Color.White, 0.45f),
        // 光晕减淡减艳：旧档 alpha 0.20–0.22 + 高饱和 = 糖果色斑块，
        // 现在只剩色气，靠大半径渐变消散（见 CoverGradientBackground）
        bgGlowPrimary = hsv(p, pSat * 0.78f, 0.91f, 0.13f),
        bgGlow = hsv(s, sSat * 0.78f, 0.90f, 0.14f),
        bgGlowAccent = hsv(a, aSat * 0.68f, 0.92f, 0.09f),
        // 文字色：饱和保留色相身份、明度按色相补偿，近白底对比度 ≥ 约 7:1
        deep = hsv(p, min(pSat + 0.10f, 0.54f), (0.32f + valueComp(p)).coerceIn(0.20f, 0.40f)),
        deepSoft = hsv(p, pSat * 0.66f, (0.46f + valueComp(p)).coerceIn(0.34f, 0.54f)),
        // 播放钮柔和版取色（玻璃钮的色晕 / 选中态用，不再深色实块）
        button = hsv(p, min(pSat + 0.06f, 0.50f), (0.44f + valueComp(p)).coerceIn(0.32f, 0.52f)),
        // 彩胶降饱和提亮 + 更透：像浅色玻璃唱片
        vinyl = hsv(p, pSat * 0.62f, 0.86f, 0.40f),
        vinylDark = hsv(p, pSat * 0.70f, 0.66f, 0.52f),
        vinylSecond = hsv(s, sSat * 0.62f, 0.88f, 0.36f),
        accent = hsv(a, min(aSat + 0.04f, 0.46f), (0.60f + valueComp(a)).coerceIn(0.48f, 0.68f)),
        accentSoft = hsv(a, aSat * 0.50f, 0.94f),
    )
    // 对比度钳制（对 bgMid 实测）：文字档 deep/deepSoft ≥4.5:1，
    // 点缀/按钮图形档 accent/button ≥3:1。派生点缀色（互补色相）
    // 最容易在黄绿段跌破，钳制后进度环/细环/标签都看得清。
    return base.copy(
        deep = base.deep.ensureContrastOn(base.bgMid, 4.5f, darken = !dark),
        deepSoft = base.deepSoft.ensureContrastOn(base.bgMid, 4.5f, darken = !dark),
        accent = base.accent.ensureContrastOn(base.bgMid, 3.0f, darken = !dark),
        button = base.button.ensureContrastOn(base.bgMid, 3.0f, darken = !dark),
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
    // 命中缓存直接以该歌颜色起步（切回旧歌不先闪中性色再 morph）
    var hues by remember { mutableStateOf(cachedCoverHues(coverUrl) ?: NEUTRAL_HUES) }
    LaunchedEffect(coverUrl) {
        if (coverUrl.isBlank()) {
            delay(400)
            hues = NEUTRAL_HUES
            return@LaunchedEffect
        }
        cachedCoverHues(coverUrl)?.let { hues = it; return@LaunchedEffect }
        try {
            val loader = Coil.imageLoader(ctx) // 与封面共用全局缓存，不再每次新建
            val req = ImageRequest.Builder(ctx).data(coverUrl)
                .allowHardware(false).size(224).build()
            val result = loader.execute(req)
            val bmp = (result as? SuccessResult)?.drawable?.let {
                (it as? android.graphics.drawable.BitmapDrawable)?.bitmap
            }
            hues = if (bmp != null) {
                withContext(Dispatchers.Default) { extractCoverHues(bmp) }
                    .also { putCoverHues(coverUrl, it) }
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
    // 深/浅色切换也不硬切：两套调色盘 600ms 交叉淡化
    val darkBlend = remember { Animatable(if (dark) 1f else 0f) }
    LaunchedEffect(dark) {
        darkBlend.animateTo(
            if (dark) 1f else 0f,
            tween(600, easing = FastOutSlowInEasing),
        )
    }
    val animated = CoverHues(
        primaryHue = ((pHue.value % 360f) + 360f) % 360f, primarySat = pSat.value,
        secondaryHue = ((sHue.value % 360f) + 360f) % 360f, secondarySat = sSat.value,
        accentHue = ((aHue.value % 360f) + 360f) % 360f, accentSat = aSat.value,
        neutral = hues.neutral,
    )
    val light = paletteFromHues(animated, false)
    if (darkBlend.value <= 0.001f) return light
    val darkPalette = paletteFromHues(animated, true)
    if (darkBlend.value >= 0.999f) return darkPalette
    return lerpPalette(light, darkPalette, darkBlend.value)
}

/** 两套调色盘逐色插值（深浅切换交叉淡化用）。 */
private fun lerpPalette(a: CoverPalette, b: CoverPalette, t: Float): CoverPalette =
    CoverPalette(
        hue = a.hue + (b.hue - a.hue) * t, sat = a.sat + (b.sat - a.sat) * t,
        bgTop = lerp(a.bgTop, b.bgTop, t), bgMid = lerp(a.bgMid, b.bgMid, t),
        bgBottom = lerp(a.bgBottom, b.bgBottom, t),
        bgGlowPrimary = lerp(a.bgGlowPrimary, b.bgGlowPrimary, t),
        bgGlow = lerp(a.bgGlow, b.bgGlow, t),
        bgGlowAccent = lerp(a.bgGlowAccent, b.bgGlowAccent, t),
        deep = lerp(a.deep, b.deep, t), deepSoft = lerp(a.deepSoft, b.deepSoft, t),
        button = lerp(a.button, b.button, t),
        vinyl = lerp(a.vinyl, b.vinyl, t), vinylDark = lerp(a.vinylDark, b.vinylDark, t),
        vinylSecond = lerp(a.vinylSecond, b.vinylSecond, t),
        accent = lerp(a.accent, b.accent, t),
        accentSoft = lerp(a.accentSoft, b.accentSoft, t),
    )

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
    // OLED 纯黑：播放页整页纯黑底，不画取色渐变与光斑（省电且黑得纯粹）；
    // 唱片/文字/控件仍按深色调色盘呈现，状态栏图标由 FlymeTheme 切浅色。
    val flyme = LocalFlyme.current
    if (flyme.dark && flyme.air == Color(0xFF000000)) {
        Canvas(Modifier.fillMaxSize()) { drawRect(Color.Black) }
        return
    }
    Canvas(Modifier.fillMaxSize()) {
        val t = phase?.value ?: 0f
        drawRect(
            brush = Brush.verticalGradient(
                0f to palette.bgTop, 0.45f to palette.bgMid, 1f to palette.bgBottom,
            )
        )
        // 每团光斑：大半径、低 alpha 的淡淡晕染；位移幅度收小、周期拉长，
        // 流动感保留但更轻更透，不抢内容
        // 半径再放大一档：同 alpha 下边缘消散更缓，没有可辨认的色斑轮廓
        val blobs = listOf(
            GlowBlob(palette.bgGlowPrimary, 0.08f, 0.00f, 1.18f, 34f, 0f, 0.06f, 0.035f),
            GlowBlob(palette.bgGlow, 0.92f, 0.05f, 1.26f, 42f, 2.1f, 0.055f, 0.04f),
            GlowBlob(palette.bgGlowAccent, 0.00f, 0.82f, 0.98f, 50f, 4.2f, 0.05f, 0.035f),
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
                    // 旧档 0.34 白罩把取色冲成奶白发灰，现减半只留透光感
                    Color.White.copy(alpha = if (light) 0.18f else 0.05f),
                    Color.White.copy(alpha = if (light) 0.05f else 0.015f),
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
