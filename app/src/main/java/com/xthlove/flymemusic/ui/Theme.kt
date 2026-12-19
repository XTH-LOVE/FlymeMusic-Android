package com.xthlove.flymemusic.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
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
    /** 强调色（字段名沿用 emerald 保兼容）：默认翡翠，其余主题各表一色。 */
    val emerald: Color, val warn: Color, val dark: Boolean,
    /** 所属主题风格 id（见 ThemeStyles.kt），brush 派生与取色门禁靠它区分。 */
    val styleId: String = com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID,
    val accent2: Color = emerald, val accent3: Color = warn,
    /** 选中态/主按钮填充与前景（默认墨色/反墨色）。 */
    val selected: Color = ink,
    val onSelected: Color = if (dark) Color(0xFF111114) else Color.White,
    /** 强调色填充上的前景。 */
    val onAccent: Color = if (dark) Color(0xFF111114) else Color.White,
    /** true = 平面语言：无渐变面、无高光描边（阴影由 ThemeShape 置 0）。 */
    val flat: Boolean = false,
    /** 空气底三团色晕（平面主题给同底色即不显形）。 */
    val mesh: List<Color> = if (dark) listOf(
        Color(0xFF1B2733), Color(0xFF2A2520), Color(0xFF16261F),
    ) else listOf(
        Color(0xFFE4ECF4), Color(0xFFF1EEEA), Color(0xFFE3F0EA),
    ),
    val meshAlpha: Float = 0.55f,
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


/**
 * 全站层级 token（UI 减负批次统一）：卡片只用这一套圆角/阴影/描边/内边距，
 * 页面不再各写各的数值。层级靠留白与字阶拉开，不靠堆阴影。
 * - card：内容卡 26 大圆角（定稿），hero 28，inner 卡内小块 18，chip 胶囊 999
 * - 阴影双层：环境影 14dp/5% + 接触影 3dp/4%，玻璃控件同档
 * - 内边距：卡 18、横条 14、区块间距 28、卡间距 12
 */
object FlymeTokens {
    /**
     * 当前主题形状（FlymeTheme 组合时写入）。用 snapshot state 承载，
     * 全站 500+ 处 FlymeTokens.xxx 读取在切换主题时自动重组，
     * 非组合上下文（默认参数等）读到当前值。单 Activity 无并发写。
     */
    var currentShape: ThemeShape by mutableStateOf(THEME_STYLES.first().shape)
        internal set
    val radiusCard: Dp get() = currentShape.radiusCard
    val radiusHero: Dp get() = currentShape.radiusHero
    val radiusInner: Dp get() = currentShape.radiusInner
    val radiusCover: Dp get() = currentShape.radiusCover
    /** 大封面（歌单卡/每日横滑）圆角，与小封面同语言放大一档 */
    val radiusCoverLarge: Dp get() = currentShape.radiusCoverLarge
    /** 卡内 44–48dp 图标砖（与 card 同心） */
    val radiusTile: Dp get() = currentShape.radiusTile
    val radiusChip: Dp get() = currentShape.radiusChip
    val cardPadding: Dp get() = currentShape.cardPadding
    val stripPaddingH: Dp get() = currentShape.stripPaddingH
    val stripPaddingV: Dp get() = currentShape.stripPaddingV
    val sectionGap: Dp get() = currentShape.sectionGap
    val cardGap: Dp get() = currentShape.cardGap
    val shadowAmbient: Dp get() = currentShape.shadowAmbient
    val shadowContact: Dp get() = currentShape.shadowContact
    val borderHairline: Dp get() = currentShape.borderHairline
    val borderGlass: Dp get() = currentShape.borderGlass
}

/**
 * 字体三档阶梯（标题/正文/说明拉开，不再一片差不多大）：
 * 大标题 34、区块 21、卡题 17、正文 15、说明 13、微字 12（下限）。
 * 行高统一 ≈1.35 倍防堆叠；中文不加字距。
 */
object FlymeType {
    /** 当前主题字阶（FlymeTheme 写入，理由同 FlymeTokens.currentShape）。 */
    var currentScale: ThemeTypeScale by mutableStateOf(THEME_STYLES.first().type)
        internal set
    val display: TextStyle get() = currentScale.display
    val headline: TextStyle get() = currentScale.headline
    val section: TextStyle get() = currentScale.section
    val sheetTitle: TextStyle get() = currentScale.sheetTitle
    val stat: TextStyle get() = currentScale.stat
    val cardTitle: TextStyle get() = currentScale.cardTitle
    val bodyLarge: TextStyle get() = currentScale.bodyLarge
    val body: TextStyle get() = currentScale.body
    val label: TextStyle get() = currentScale.label
    val caption: TextStyle get() = currentScale.caption
    val micro: TextStyle get() = currentScale.micro
    val title: TextStyle get() = currentScale.title
    val titleLarge: TextStyle get() = currentScale.titleLarge
    val bodySmall: TextStyle get() = currentScale.bodySmall
}

val LocalFlyme = staticCompositionLocalOf { LightColors }

/**
 * 全局封面取色（设置「按专辑封面定全局颜色」）：AppRoot 按当前封面
 * 用 Palette.kt 同一套克制调色盘生成，strength 0→1 平滑淡入/淡出
 * （切歌由调色盘自身 900ms morph，开关/深浅色/无歌曲靠 strength 过渡）。
 * 仅浅色模式提供非空值；深色/关闭/无歌曲时为 null，全站回落主题底色与选中态。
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
    // 全局封面取色只染默认空气大圆角浅色（AppRoot 已门禁，这里再守一层）：
    // 其他主题选中态恒为主题 selected 色，不被封面覆盖。
    if (styleId != com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID || dark || tint == null || tint.strength < 0.01f) return inkBrush()
    val s = tint.strength
    val deep = tint.palette.deep
    return Brush.verticalGradient(
        listOf(
            lerp(Color(0xFF26262C), lerp(deep, Color.White, 0.08f), s * 0.85f),
            lerp(Color(0xFF1B1B20), lerp(deep, Color.Black, 0.10f), s * 0.90f),
        )
    )
}

/** 小面积点缀色（当前歌曲名/开关轨道/进度等）：默认翡翠绿，取色时混向柔和版主色。 */
fun FlymeColors.accentColor(tint: GlobalTint?): Color =
    if (styleId != com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID || dark || tint == null || tint.strength < 0.01f) emerald
    else lerp(emerald, tint.palette.button, tint.strength * 0.90f)

// ---------------- 控件面材质 token（去塑料感） ----------------
// 真机反馈按钮塑料味：强渐变 + 亮高光描边 + 重阴影是元凶。
// 现材质收敛为近纯色面（只留极弱的上下明度差）、发丝描边、
// 轻接触影，靠留白与字阶拉层级，不靠反光。

/** 选中/墨色填充上的前景色（图标/文字）。 */
val FlymeColors.onInk: Color
    get() = onSelected

/** 保 alpha 地向目标色混一档（派生渐变面用）。 */
private fun shade(c: Color, toward: Color, f: Float): Color =
    lerp(c.copy(alpha = 1f), toward, f).copy(alpha = c.alpha)

/** 选中填充渐变：平面主题纯色；其余由 selected 派生。 */
fun FlymeColors.inkBrush(): Brush = when {
    flat -> SolidColor(selected)
    else -> Brush.verticalGradient(
        listOf(shade(selected, Color.White, 0.05f), shade(selected, Color.Black, 0.05f)),
    )
}

/** 玻璃/控件面渐变：平面主题纯色面；其余由 glass 派生。 */
fun FlymeColors.glassBrush(): Brush = when {
    flat -> SolidColor(glass)
    else -> Brush.verticalGradient(
        listOf(shade(glass, Color.White, 0.02f), shade(glass, Color.Black, 0.02f)),
    )
}

/** inset 小圆钮面渐变（收藏/更多等次级图标钮）。 */
fun FlymeColors.insetBrush(): Brush = when {
    flat -> SolidColor(inset)
    else -> Brush.verticalGradient(
        listOf(shade(inset, Color.White, 0.02f), shade(inset, Color.Black, 0.02f)),
    )
}

/** 顶部高光渐变描边：平面主题退回发丝线纯色。 */
fun FlymeColors.highlightBorderBrush(): Brush = when {
    flat -> SolidColor(hairline)
    dark -> Brush.verticalGradient(listOf(
        // 玻璃高光边缘：顶边受光最亮、底边沉下去，半透明面靠它立形
        Color.White.copy(alpha = 0.28f),
        Color.White.copy(alpha = 0.08f),
    ))
    else -> Brush.verticalGradient(listOf(
        Color.White.copy(alpha = 0.40f), hairline,
    ))
}

/**
 * 色觉友好配色替换（无障碍）：只换强调/警示/辅色，不动底色与墨色，
 * 且状态不只靠颜色区分（全站已有图标+文字标签）。
 * - redgreen（红绿色盲/色弱）：强调改蓝、警示改琥珀棕、辅色紫/橙，
 *   红绿不再承担「好/坏」区分；
 * - blueyellow（蓝黄色盲）：强调改品红、警示改深红、辅色深青，
 *   靠色相+明度双重拉开。
 * 数值按小字 ≥4.5:1 对比度取（亮/深各一档）。
 */
fun FlymeColors.withColorVision(mode: String): FlymeColors = when (mode) {
    "redgreen" -> if (dark) copy(
        emerald = Color(0xFF6CB2FF), warn = Color(0xFFFFB340),
        accent2 = Color(0xFFC39BFF), accent3 = Color(0xFFFF9E64),
    ) else copy(
        emerald = Color(0xFF005FCC), warn = Color(0xFF8A5200),
        accent2 = Color(0xFF6D28B8), accent3 = Color(0xFFB45309),
    )
    "blueyellow" -> if (dark) copy(
        emerald = Color(0xFFFF7AB8), warn = Color(0xFFFF8A7A),
        accent2 = Color(0xFF4FD8C4), accent3 = Color(0xFFFFC46B),
    ) else copy(
        emerald = Color(0xFFA8005A), warn = Color(0xFF9E1B1B),
        accent2 = Color(0xFF00695C), accent3 = Color(0xFF8A5200),
    )
    else -> this
}

@Composable
fun FlymeTheme(
    mode: String,
    oledBlack: Boolean = false,
    solar: SolarState? = null,
    styleId: String = com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID,
    colorVision: String = "off",
    fontScaleFactor: Float = 1.0f,
    content: @Composable () -> Unit,
) {
    // 动态配色参数（自定义色相/壁纸 seed/主题包安装状态）从
    // Store 现读：AppRoot 只传 styleId，色相滑杆落盘后经
    // settingsVersion 触发重组，这里读到的就是新值
    val themeContext = LocalContext.current
    val themeStore = remember(themeContext) {
        com.xthlove.flymemusic.data.Store.get(themeContext.applicationContext)
    }
    val customHue = themeStore.themeCustomHue
    // 用户主题包注册表与 Store 同步（hash 未变直接返回）：
    // themeStyleById 是无 Context 纯函数，靠注册表解析 user- id
    UserThemeRegistry.sync(themeStore.userThemePacksJson)
    val wallpaperSeed = remember(themeContext, styleId) {
        if (styleId == "dsh-wallpaper") {
            wallpaperSeedColor(themeContext)
        } else {
            null
        }
    }
    // 未安装的主题包不可渲染（卸载/同步旁路漏进来的选择回落
    // 默认空气大圆角，不改用户存的选择，重新安装后自动恢复）
    val packInstalled = when {
        styleId.startsWith("pack-") ->
            styleId in themeStore.installedThemePacks
        // 用户主题包：包不在注册表（已删/备份只带了选择）
        // 不可渲染，回落默认空气大圆角但不改选择
        styleId.startsWith("user-") ->
            UserThemeRegistry.style(styleId) != null
        else -> true
    }
    // 渲染前最后一道校验：未知 id、token/对比度不合格、壁纸
    // seed 取不到（Android 12 以下如实回落，不冒充）一律回
    // 默认空气大圆角主题，坏主题永远不进渲染管线（切换入口已先
    // 验过，这里防持久化/同步等旁路漏进来的坏值）
    val requested = themeStyleById(styleId, customHue, wallpaperSeed)
    val style = if (packInstalled &&
        requested.id == styleId &&
        validateThemeStyle(requested) == null
    ) {
        requested
    } else {
        THEME_STYLES.first()
    }
    // 明暗与配色分离：配色（styleId）与明暗模式（mode）独立
    // 选择，每套主题自带浅深变体，明暗只决定用哪一套
    // （日升日落夜晚深色）。forcedDark 仅作兼容字段保留，
    // 现无主题使用。
    val dark = if (style.forcedDark) true else when (mode) {
        "dark" -> true
        "light" -> false
        "solar" -> solar?.phase?.dark ?: isSystemInDarkTheme()
        else -> isSystemInDarkTheme()
    }
    val styleColors = if (dark) style.dark else style.light
    val baseColors = when {
        // OLED：纯黑底省电；卡面与纯黑拉开一档 + 发丝边加强，避免卡片融进背景。
        // 在自身深色变体上压黑底。
        dark && oledBlack -> styleColors.copy(
            air = Color(0xFF000000),
            mesh = listOf(Color(0xFF000000), Color(0xFF000000), Color(0xFF000000)),
        )
        else -> styleColors
    }
    // 形状/字阶 token 切到当前主题（snapshot state，全站读取处自动重组）。
    // 值没变不重复写：组合期写 snapshot 会让读取处失效重组，
    // 等值守卫把每次重组都写一遍收敛成只在真切换时写一次。
    if (FlymeTokens.currentShape != style.shape) {
        FlymeTokens.currentShape = style.shape
    }
    if (FlymeType.currentScale != style.type) {
        FlymeType.currentScale = style.type
    }
    // 日升日落色温：底/卡/玻璃向时段色微染（清晨暖、黄昏橙、夜晚沉蓝），
    // 幅度克制不改对比度口径；OLED 纯黑不染（省电优先）。
    val colors = if (mode == "solar" && !style.forcedDark && solar != null &&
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
    // 色觉模式在日升日落染色之后统一替换强调色，任何主题/时段都生效
    val colorsCv = colors.withColorVision(colorVision)
    // Material3 scheme 与 token 全对齐：对话框/菜单/开关等系统组件在深色/OLED 下不串色
    val scheme = if (dark) darkColorScheme(
        primary = colorsCv.selected, onPrimary = colorsCv.onSelected,
        background = colorsCv.air,
        onBackground = colorsCv.ink, surface = colorsCv.surface, onSurface = colorsCv.ink,
        surfaceVariant = colorsCv.inset, onSurfaceVariant = colorsCv.ink2,
        outline = colorsCv.ink3, outlineVariant = colorsCv.hairline,
        error = colorsCv.warn, onError = Color(0xFF111114),
        secondary = colorsCv.emerald, onSecondary = colorsCv.onAccent,
    ) else lightColorScheme(
        primary = colorsCv.selected, onPrimary = colorsCv.onSelected,
        background = colorsCv.air,
        onBackground = colorsCv.ink, surface = colorsCv.surface, onSurface = colorsCv.ink,
        surfaceVariant = colorsCv.inset, onSurfaceVariant = colorsCv.ink2,
        outline = colorsCv.ink3, outlineVariant = colorsCv.hairline,
        error = colorsCv.warn, onError = Color.White,
        secondary = colorsCv.emerald, onSecondary = colorsCv.onAccent,
    )
    // Material3 组件圆角与 FlymeTokens 对齐：输入框/菜单/小组件走
    // extraSmall=inner(18)，卡片 medium=card(26)，对话框/底单
    // extraLarge=hero(28)。此前未传 Shapes，OutlinedTextField 等
    // 系统组件是 M3 默认 4dp 小圆角，与全站大圆角脱节。
    val shapes = Shapes(
        extraSmall = RoundedCornerShape(style.shape.radiusInner),
        small = RoundedCornerShape(style.shape.radiusInner),
        medium = RoundedCornerShape(style.shape.radiusCard),
        large = RoundedCornerShape(style.shape.radiusCard),
        extraLarge = RoundedCornerShape(style.shape.radiusHero),
    )
    // 大字号 Text 若不设 lineHeight 会被默认行高压住重叠；统一给足行高。
    // 系统字体缩放放宽到 1.3（无障碍大字需求），下限 0.85；
    // App 内大字体档（fontScaleFactor，最高 1.45）叠加其上，
    // 总倍率封顶 1.75 防布局崩坏——超大档下个别长标题会省略号截断，
    // 这是如实取舍，页内已说明。
    val density = LocalDensity.current
    val capped = Density(
        density.density,
        (density.fontScale.coerceIn(0.85f, 1.3f) * fontScaleFactor)
            .coerceIn(0.85f, 1.75f),
    )
    val typography = Typography(
        displayLarge = TextStyle(fontSize = 57.sp, lineHeight = 64.sp),
        headlineLarge = style.type.display,
        headlineMedium = style.type.headline,
        titleLarge = style.type.section,
        titleMedium = style.type.cardTitle,
        bodyLarge = style.type.bodyLarge,
        bodyMedium = style.type.body,
        bodySmall = style.type.caption,
        labelLarge = style.type.label,
        labelSmall = style.type.micro,
    )
    // 状态栏/导航栏图标颜色跟随当前深浅色（手动深色/OLED/日升日落夜晚
    // 都走这里）：深底用浅图标、浅底用深图标，不再深底叠深图标看不见。
    // 窗口底色同步空气底，切换主题不闪白/闪黑。
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? android.app.Activity)?.window
            ?: return@SideEffect
        val controller = WindowCompat.getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
        window.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(
                android.graphics.Color.argb(
                    255,
                    (colorsCv.air.red * 255).toInt(),
                    (colorsCv.air.green * 255).toInt(),
                    (colorsCv.air.blue * 255).toInt(),
                ),
            ),
        )
    }
    // 全局 Coil 配置（封面缓存策略）：内存 20% + 磁盘 96MB 封面专目录，
    // 列表小图与详情大图按尺寸分桶缓存（见 CoverImage），重复进页不重下。
    val context = LocalContext.current
    val imageLoader = remember(context) {
        ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder(context).maxSizePercent(0.20).build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(context.cacheDir, "covers"))
                    .maxSizeBytes(96L * 1024 * 1024)
                    .build()
            }
            .crossfade(150)
            .respectCacheHeaders(false) // 封面 CDN 常带短缓存头，图不变，按磁盘上限留
            .build()
            .also { Coil.setImageLoader(it) } // Palette 等非 Compose 取图共用同一缓存
    }
    val windowSize = rememberFlymeWindowSize()
    CompositionLocalProvider(
        LocalFlyme provides colorsCv,
        LocalDensity provides capped,
        LocalImageLoader provides imageLoader,
        LocalFlymeWindowSize provides windowSize,
        LocalThemeStyle provides style,
        LocalSolarState provides if (mode == "solar" && !style.forcedDark) solar else null,
    ) {
        MaterialTheme(
            colorScheme = scheme, typography = typography,
            shapes = shapes, content = content,
        )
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
    // 全局封面取色只染默认空气大圆角浅色；其他主题底色恒定，封面色只作点缀
    val tint = LocalGlobalTint.current
        ?.takeIf { c.styleId == com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID && !c.dark && it.strength > 0.01f }
    val solarState = LocalSolarState.current
    // OLED 纯黑：不画 mesh 色晕（省电且黑得纯粹）；其余模式保留空气感
    val oled = c.dark && c.air == Color(0xFF000000)
    val base = if (tint != null) lerp(c.air, tint.palette.bgMid, tint.strength * 0.85f) else c.air
    Box(modifier.fillMaxSize().background(base)) {
        if (!oled) Canvas(Modifier.fillMaxSize()) {
            // mesh 契约恰好 3 色（validateThemeStyle 已验），
            // 这里再防御一层：旁路 copy 出短列表也不越界崩溃
            val defaults = List(3) { i ->
                c.mesh.getOrElse(i) { c.air }
            }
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
            ) else listOf(c.meshAlpha, c.meshAlpha, c.meshAlpha)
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
