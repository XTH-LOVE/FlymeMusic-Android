package com.xthlove.flymemusic.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import coil.Coil
import coil.ImageLoader
import coil.compose.LocalImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.xthlove.flymemusic.data.SolarPhase
import com.xthlove.flymemusic.data.SolarState
import java.io.File

/** 设计 token，与网页版 liquid-air 一致；深色为同语言反转版。 */
data class FlymeColors(
    val air: Color, val surface: Color, val inset: Color,
    val ink: Color, val ink2: Color, val ink3: Color,
    val hairline: Color, val glass: Color, val glassBorder: Color,
    val emerald: Color, val warn: Color, val dark: Boolean,
)

// 对比度（WCAG，逐页核查后 token 层修正）：小字 ink3/emerald/warn 均 ≥4.5:1。
// 亮色 ink3 #9C9CA3 仅 2.5:1 → #6E6E76（空气底 4.6:1）；emerald #1A9E6F 3.4:1 → #0C7A52（5.4:1）；
// warn #D9480F 4.3:1 → #B93A08（5.7:1）。ink2 原 5.4:1 合格保留。
val LightColors = FlymeColors(
    air = Color(0xFFF3F4F6), surface = Color(0xEBFFFFFF), inset = Color(0xFFECECF0),
    ink = Color(0xFF111114), ink2 = Color(0xFF63636A), ink3 = Color(0xFF6E6E76),
    hairline = Color(0x1A111114), glass = Color(0xF2FFFFFF), glassBorder = Color(0x66FFFFFF),
    emerald = Color(0xFF0C7A52), warn = Color(0xFFB93A08), dark = false,
)
// 深色 ink3 #6E6E76 在空气底仅 3.8:1 → #93939C（6.2:1，卡面 5.6:1）；
// ink2 7.9:1、emerald 8.1:1、warn 7.4:1 合格保留。发丝边略加强，深色下卡界更清。
val DarkColors = FlymeColors(
    air = Color(0xFF101013), surface = Color(0xE61C1C20), inset = Color(0xFF2C2C33),
    ink = Color(0xFFF2F2F4), ink2 = Color(0xFFA7A7AE), ink3 = Color(0xFF93939C),
    hairline = Color(0x2BFFFFFF), glass = Color(0xF22A2A30), glassBorder = Color(0x40FFFFFF),
    emerald = Color(0xFF2FBF8F), warn = Color(0xFFFF7A45), dark = true,
)

val LocalFlyme = staticCompositionLocalOf { LightColors }

/**
 * 全局封面取色（设置「按专辑封面定全局颜色」）：AppRoot 按当前封面
 * 用 Palette.kt 同一套克制调色盘生成，strength 0→1 平滑淡入/淡出
 * （切歌由调色盘自身 900ms morph，开关/深浅色/无歌曲靠 strength 过渡）。
 * 仅浅色模式提供非空值；深色/关闭/无歌曲时为 null，全站回落默认空气底与墨色选中态。
 * 用 compositionLocalOf（非 static）：strength 动画期间只重组读它的控件层。
 */
data class GlobalTint(val palette: CoverPalette, val strength: Float)

val LocalGlobalTint = compositionLocalOf<GlobalTint?> { null }

/**
 * 日升日落状态（设置主题选「日升日落」时 AppRoot 每分钟刷新注入）：
 * 清晨暖、午间亮、黄昏橙、夜晚深。与全局封面取色共存——
 * 封面取色管背景晕染与选中态，太阳色温只做一层淡淡色温罩，
 * 两者叠加不打架（取色开启时色温罩自动减弱）。
 */
val LocalSolarState = compositionLocalOf<SolarState?> { null }

/** 各时段色温罩颜色（低 alpha 使用，不抢内容）。 */
fun SolarPhase.washColor(): Color = when (this) {
    SolarPhase.DAWN -> Color(0xFFFFC98A)
    SolarPhase.DAY -> Color(0xFFFFF3D6)
    SolarPhase.DUSK -> Color(0xFFFF9E64)
    SolarPhase.NIGHT -> Color(0xFF2A3550)
}

fun SolarPhase.washAlpha(): Float = when (this) {
    SolarPhase.DAWN -> 0.16f
    SolarPhase.DAY -> 0.05f
    SolarPhase.DUSK -> 0.18f
    SolarPhase.NIGHT -> 0.14f
}

/**
 * 当前曲调色盘的单一来源：AppRoot 统一计算并缓存（切歌只 morph 一次），
 * 迷你播放器、全局取色与播放页共读同一状态。播放页若各自新建
 * rememberCoverPalette，会从中性色起步、异步取色后再 morph，
 * 进入瞬间颜色变两次；共享后进入/返回颜色连续、只随切歌变一次。
 * 默认值为中性调色盘（无 Provider 时的兜底，与 Palette 回退一致）。
 */
val LocalCoverPalette = compositionLocalOf {
    paletteFromHues(
        CoverHues(165f, 0.13f, 205f, 0.11f, 32f, 0.20f, neutral = true),
        dark = false,
    )
}

/**
 * 选中态填充（分段/标签栏/筛选胶囊/墨色按钮共用）：默认墨色渐变；
 * 全局取色开启时把墨色向封面深色版主色（palette.deep，已柔和化）
 * 混入大半，仍是深色实体键、白字可读，只是带上封面的色气。
 */
fun FlymeColors.selectedBrush(tint: GlobalTint?): Brush {
    if (dark || tint == null || tint.strength < 0.01f) return inkBrush()
    val s = tint.strength
    val deep = tint.palette.deep
    return Brush.verticalGradient(
        listOf(
            lerp(Color(0xFF3B3B42), lerp(deep, Color.White, 0.20f), s * 0.85f),
            lerp(Color(0xFF232329), deep, s * 0.90f),
            lerp(Color(0xFF141418), lerp(deep, Color.Black, 0.28f), s * 0.90f),
        )
    )
}

/** 小面积点缀色（当前歌曲名/开关轨道/进度等）：默认翡翠绿，取色时混向柔和版主色。 */
fun FlymeColors.accentColor(tint: GlobalTint?): Color =
    if (dark || tint == null || tint.strength < 0.01f) emerald
    else lerp(emerald, tint.palette.button, tint.strength * 0.90f)

// ---------------- 控件面渐变 token（按钮高级化） ----------------
// 纯色平涂是廉价感主因：墨色填充、玻璃面、inset 面统一走带顶部高光的
// 纵向渐变 + 高光渐变描边，亮/深色各一档。

/** 墨色填充上的前景色（图标/文字）。 */
val FlymeColors.onInk: Color
    get() = if (dark) Color(0xFF111114) else Color.White

/** 墨色填充渐变：顶部微亮、底部沉下去，像抛光过的实体键。 */
fun FlymeColors.inkBrush(): Brush = Brush.verticalGradient(
    if (dark) listOf(Color(0xFFFFFFFF), Color(0xFFF2F2F4), Color(0xFFD9D9E0))
    else listOf(Color(0xFF3B3B42), Color(0xFF232329), Color(0xFF141418)),
)

/** 玻璃控件面渐变：顶部受光、底部略透出空气底。 */
fun FlymeColors.glassBrush(): Brush = Brush.verticalGradient(
    // 近实色（用户反馈底部标签栏/迷你播放器太透明、列表文字透出）：
    // 浅色近白 95–97%、深色近实色深底，只留顶部高光渐变与柔影的玻璃感
    if (dark) listOf(Color(0xF73D3D46), Color(0xF52A2A30), Color(0xF2262628))
    else listOf(Color(0xF8FFFFFF), Color(0xF5FFFFFF), Color(0xF2F7F7F9)),
)

/** inset 小圆钮面渐变（收藏/更多等次级图标钮）。 */
fun FlymeColors.insetBrush(): Brush = Brush.verticalGradient(
    if (dark) listOf(Color(0xE634343C), Color(0xE62C2C33), Color(0xE626262D))
    else listOf(Color(0xCCF6F6F9), Color(0xBFEFEFF2), Color(0xB3E8E8ED)),
)

/** 顶部高光渐变描边：上沿亮、下沿收进发丝线。 */
fun FlymeColors.highlightBorderBrush(): Brush = Brush.verticalGradient(
    if (dark) listOf(
        Color.White.copy(alpha = 0.38f),
        Color.White.copy(alpha = 0.10f),
        Color.White.copy(alpha = 0.04f),
    ) else listOf(
        Color.White.copy(alpha = 0.95f),
        Color.White.copy(alpha = 0.35f),
        Color(0xFF111114).copy(alpha = 0.07f),
    ),
)

@Composable
fun FlymeTheme(
    mode: String,
    oledBlack: Boolean = false,
    solar: SolarState? = null,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        "dark" -> true
        "light" -> false
        // 日升日落：夜晚深色，其余浅色（色温由 AirBackground 色温罩承担）
        "solar" -> solar?.phase?.dark ?: isSystemInDarkTheme()
        else -> isSystemInDarkTheme()
    }
    val baseColors = when {
        // OLED：纯黑底省电；卡面与纯黑拉开一档 + 发丝边加强，避免卡片融进背景
        dark && oledBlack -> DarkColors.copy(
            air = Color(0xFF000000), surface = Color(0xF20E0E11),
            inset = Color(0xFF1E1E24), glass = Color(0xF21A1A1E),
            hairline = Color(0x38FFFFFF),
        )
        dark -> DarkColors
        else -> LightColors
    }
    // 日升日落色温：底/卡/玻璃向时段色微染（清晨暖、黄昏橙、夜晚沉蓝），
    // 幅度克制不改对比度口径；OLED 纯黑不染（省电优先）。
    val colors = if (mode == "solar" && solar != null &&
        !(dark && oledBlack)
    ) {
        val wash = solar.phase.washColor()
        val k = when (solar.phase) {
            SolarPhase.DAWN -> 0.10f
            SolarPhase.DAY -> 0.03f
            SolarPhase.DUSK -> 0.12f
            SolarPhase.NIGHT -> 0.10f
        }
        baseColors.copy(
            air = lerp(baseColors.air, wash, k),
            surface = lerp(baseColors.surface, wash, k * 0.5f),
            inset = lerp(baseColors.inset, wash, k * 0.7f),
            glass = lerp(baseColors.glass, wash, k * 0.5f),
        )
    } else baseColors
    // Material3 scheme 与 token 全对齐：对话框/菜单/开关等系统组件在深色/OLED 下不串色
    val scheme = if (dark) darkColorScheme(
        primary = colors.ink, onPrimary = Color(0xFF111114), background = colors.air,
        onBackground = colors.ink, surface = colors.surface, onSurface = colors.ink,
        surfaceVariant = colors.inset, onSurfaceVariant = colors.ink2,
        outline = colors.ink3, outlineVariant = colors.hairline,
        error = colors.warn, onError = Color(0xFF111114),
        secondary = colors.emerald, onSecondary = Color(0xFF111114),
    ) else lightColorScheme(
        primary = colors.ink, onPrimary = Color.White, background = colors.air,
        onBackground = colors.ink, surface = colors.surface, onSurface = colors.ink,
        surfaceVariant = colors.inset, onSurfaceVariant = colors.ink2,
        outline = colors.ink3, outlineVariant = colors.hairline,
        error = colors.warn, onError = Color.White,
        secondary = colors.emerald, onSecondary = Color.White,
    )
    // 大字号 Text 若不设 lineHeight 会被默认行高压住重叠；统一给足行高。
    // 系统字体缩放封顶 1.15，避免放大后固定布局里文字互相堆叠。
    val density = LocalDensity.current
    val capped = Density(density.density, density.fontScale.coerceIn(0.85f, 1.15f))
    val typography = Typography(
        displayLarge = TextStyle(fontSize = 57.sp, lineHeight = 64.sp),
        headlineLarge = TextStyle(fontSize = 33.sp, lineHeight = 40.sp),
        headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 34.sp),
        titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp),
        titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 22.sp),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
        bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
        bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
        labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 19.sp),
        labelSmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    )
    // 全局 Coil 配置（封面缓存策略）：内存 25% + 磁盘 128MB 封面专目录，
    // 列表小图与详情大图按尺寸分桶缓存（见 CoverImage），重复进页不重下。
    val context = LocalContext.current
    val imageLoader = remember(context) {
        ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder(context).maxSizePercent(0.25).build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(context.cacheDir, "covers"))
                    .maxSizeBytes(128L * 1024 * 1024)
                    .build()
            }
            .crossfade(150)
            .respectCacheHeaders(false) // 封面 CDN 常带短缓存头，图不变，按磁盘上限留
            .build()
            .also { Coil.setImageLoader(it) } // Palette 等非 Compose 取图共用同一缓存
    }
    val windowSize = rememberFlymeWindowSize()
    CompositionLocalProvider(
        LocalFlyme provides colors,
        LocalDensity provides capped,
        LocalImageLoader provides imageLoader,
        LocalFlymeWindowSize provides windowSize,
        LocalSolarState provides if (mode == "solar") solar else null,
    ) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}

/**
 * 空气底 + 三团极淡 mesh 色晕。四页与各子页共用这一层背景（AppRoot 统一铺），
 * 全局封面取色开启（浅色）时：底色向封面 bgMid 微染、三团色晕换成
 * 主/辅/点缀光晕色（同克制调色盘、alpha 再压低），顶部加一层 bgTop 淡晕；
 * strength 动画保证切歌/开关/无歌曲回落都平滑，不跳色。
 */
@Composable
fun AirBackground(modifier: Modifier = Modifier) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current?.takeIf { !c.dark && it.strength > 0.01f }
    val solarState = LocalSolarState.current
    // OLED 纯黑：不画 mesh 色晕（省电且黑得纯粹）；其余模式保留空气感
    val oled = c.dark && c.air == Color(0xFF000000)
    val base = if (tint != null) lerp(c.air, tint.palette.bgMid, tint.strength * 0.85f) else c.air
    Box(modifier.fillMaxSize().background(base)) {
        if (!oled) Canvas(Modifier.fillMaxSize()) {
            val defaults = if (c.dark) listOf(
                Color(0xFF1B2733), Color(0xFF2A2520), Color(0xFF16261F),
            ) else listOf(
                Color(0xFFE4ECF4), Color(0xFFF1EEEA), Color(0xFFE3F0EA),
            )
            // 取色色晕本身已带低 alpha，这里取其色相、alpha 由下方统一克制档位控制
            val blobs = if (tint != null) listOf(
                lerp(defaults[0], tint.palette.bgGlowPrimary.copy(alpha = 1f), tint.strength),
                lerp(defaults[1], tint.palette.bgGlow.copy(alpha = 1f), tint.strength),
                lerp(defaults[2], tint.palette.bgGlowAccent.copy(alpha = 1f), tint.strength),
            ) else defaults
            val alphas = if (tint != null) listOf(
                0.55f + (0.36f - 0.55f) * tint.strength,
                0.55f + (0.34f - 0.55f) * tint.strength,
                0.55f + (0.26f - 0.55f) * tint.strength,
            ) else listOf(0.55f, 0.55f, 0.55f)
            val spots = listOf(
                Offset(size.width * 0.15f, size.height * 0.05f) to size.width * 0.75f,
                Offset(size.width * 0.95f, size.height * 0.38f) to size.width * 0.7f,
                Offset(size.width * 0.1f, size.height * 0.92f) to size.width * 0.8f,
            )
            spots.forEachIndexed { i, (center, radius) ->
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(blobs[i].copy(alpha = alphas[i]), blobs[i].copy(alpha = 0f)),
                        center = center, radius = radius,
                    ),
                    radius = radius, center = center,
                )
            }
            // 顶部淡晕：封面主色在页眉后淡淡透出，向下消散进空气底
            if (tint != null) drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        tint.palette.bgTop.copy(alpha = 0.55f * tint.strength),
                        tint.palette.bgTop.copy(alpha = 0f),
                    ),
                    startY = 0f, endY = size.height * 0.5f,
                )
            )
            // 日升日落色温罩：与封面取色叠加共存，取色开启时减弱一半
            val solar = solarState
            if (solar != null) {
                val alpha = solar.phase.washAlpha() *
                    (if (tint != null) 0.5f else 1f)
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            solar.phase.washColor().copy(alpha = alpha),
                            solar.phase.washColor().copy(alpha = alpha * 0.35f),
                            solar.phase.washColor().copy(alpha = 0f),
                        ),
                        startY = 0f, endY = size.height,
                    )
                )
            }
        }
    }
}
