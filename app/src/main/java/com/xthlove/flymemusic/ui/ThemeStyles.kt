package com.xthlove.flymemusic.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.Store
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max

/**
 * 多主题系统：Apple 启发空气大圆角为默认定稿；复刻的
 * dsh-Go 六配色 + 五主题包 + 自定义色相/跟随壁纸保留可选
 * （MIT，署名见 ThemePresetsDsh.kt 与关于页开源许可）。
 * 其他自有五主题已删除，旧选择迁移到默认空气大圆角（air），
 * 不闪退、不留悬空 id。
 *
 * 明暗与配色分离：每套都自带浅深两套 token，明暗只决定
 * 用哪一套；全局封面取色只在默认空气大圆角浅色时全站晕染。
 */

/** 形状 token：一套主题的圆角/间距/阴影，全站经 FlymeTokens 读取。 */
data class ThemeShape(
    val radiusCard: Dp, val radiusHero: Dp, val radiusInner: Dp,
    val radiusCover: Dp, val radiusCoverLarge: Dp, val radiusTile: Dp,
    val radiusChip: Dp, val cardPadding: Dp,
    val stripPaddingH: Dp, val stripPaddingV: Dp,
    val sectionGap: Dp, val cardGap: Dp,
    val shadowAmbient: Dp, val shadowContact: Dp,
    val borderHairline: Dp = 0.5.dp, val borderGlass: Dp = 0.75.dp,
)

/** 字阶 token：一套主题的字体阶梯，全站经 FlymeType 读取。 */
data class ThemeTypeScale(
    val display: TextStyle, val headline: TextStyle, val section: TextStyle,
    val sheetTitle: TextStyle, val stat: TextStyle, val cardTitle: TextStyle,
    val bodyLarge: TextStyle, val body: TextStyle, val label: TextStyle,
    val caption: TextStyle, val micro: TextStyle,
    /** 18 档：卡题与区块题之间的次级标题（原散落的 17/18 硬编码收敛到此）。 */
    val title: TextStyle,
    /** 22 档：大数字/强调标题（原散落的 21/22 硬编码收敛到此）。 */
    val titleLarge: TextStyle,
    /** 14 档正文（原散落的 13.5/14 硬编码）：常规字重、正文字体，
     *  不借 label 的 Medium/等宽标注语言，描述文字不变重不变形。 */
    val bodySmall: TextStyle,
)

data class ThemeStyleDef(
    val id: String,
    val name: String,
    val desc: String,
    /** true = 恒深色，忽略明暗模式与日升日落。 */
    val forcedDark: Boolean,
    val light: FlymeColors,
    val dark: FlymeColors,
    val shape: ThemeShape,
    val type: ThemeTypeScale,
)

internal fun typeScale(
    // 全面校准：整体收一档（真机反馈字体偏大），正文保持 15 可读
    display: Int = 32, section: Int = 20, cardTitle: Int = 16,
    titleWeight: FontWeight = FontWeight.SemiBold,
    titleFamily: FontFamily = FontFamily.Default,
    labelFamily: FontFamily = FontFamily.Default,
    bodySize: Int = 15,
) = ThemeTypeScale(
    // 字阶收紧（真机反馈「字体不好看」）：大标题更重、字距微收，
    // 行高贴合字号不再松散；正文行高 1.45 保中文可读；
    // 数字走等宽数字特性（tnum），统计/时长跳动不晃。
    display = TextStyle(fontSize = display.sp, lineHeight = (display + 4).sp,
        fontWeight = FontWeight.Bold, fontFamily = titleFamily,
        letterSpacing = (-0.4).sp),
    headline = TextStyle(fontSize = 28.sp, lineHeight = 33.sp,
        fontWeight = FontWeight.Bold, fontFamily = titleFamily,
        letterSpacing = (-0.3).sp),
    section = TextStyle(fontSize = section.sp, lineHeight = (section + 5).sp,
        fontWeight = titleWeight, fontFamily = titleFamily,
        letterSpacing = (-0.2).sp),
    sheetTitle = TextStyle(fontSize = 20.sp, lineHeight = 25.sp,
        fontWeight = titleWeight, fontFamily = titleFamily,
        letterSpacing = (-0.2).sp),
    stat = TextStyle(fontSize = 24.sp, lineHeight = 29.sp,
        fontWeight = FontWeight.SemiBold, fontFamily = titleFamily,
        letterSpacing = (-0.2).sp, fontFeatureSettings = "tnum"),
    cardTitle = TextStyle(fontSize = cardTitle.sp, lineHeight = (cardTitle + 5).sp,
        fontWeight = titleWeight, fontFamily = titleFamily,
        letterSpacing = (-0.1).sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp,
        fontWeight = FontWeight.Normal),
    body = TextStyle(fontSize = bodySize.sp, lineHeight = (bodySize + 7).sp,
        fontWeight = FontWeight.Normal),
    label = TextStyle(fontSize = 14.sp, lineHeight = 19.sp,
        fontWeight = FontWeight.Medium, fontFamily = labelFamily),
    caption = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontFamily = labelFamily),
    micro = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontFamily = labelFamily,
        fontFeatureSettings = "tnum"),
    title = TextStyle(fontSize = 18.sp, lineHeight = 23.sp,
        fontWeight = titleWeight, fontFamily = titleFamily,
        letterSpacing = (-0.1).sp),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 27.sp,
        fontWeight = titleWeight, fontFamily = titleFamily,
        letterSpacing = (-0.2).sp, fontFeatureSettings = "tnum"),
    bodySmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp,
        fontWeight = FontWeight.Normal),
)

/** Apple 启发空气大圆角（默认定稿）：空气底、墨色、翡翠点缀、26 大圆角。 */
val AIR_THEME_STYLE = ThemeStyleDef(
    id = "air",
    name = "空气大圆角",
    desc = "默认 · Apple 启发，空气底、墨色与大圆角",
    forcedDark = false,
    light = LightColors.copy(styleId = "air"),
    dark = DarkColors.copy(styleId = "air"),
    shape = airShape(),
    type = typeScale(),
)

/**
 * 全部静态主题：空气大圆角默认 + dsh 六配色 + 五主题包
 * （其他自有五主题已删除，旧选择由 Store 迁移到 air）。
 * 自定义色相/跟随壁纸是动态配色（seed 现推），不在此列，
 * 由 [themeStyleById] 按参数现生成。
 */
val THEME_STYLES: List<ThemeStyleDef> = listOf(AIR_THEME_STYLE) + DSH_THEME_STYLES

/**
 * 按 id 解析主题定义。动态配色需要外部参数：
 * [customHue] 为自定义色相（Store.themeCustomHue），
 * [wallpaperSeed] 为壁纸动态色 seed（Android 12+，取不到
 * 为 null 时跟随壁纸回落默认空气大圆角主题，不拿固定色冒充）。
 * 未知 id 一律回落默认空气大圆角主题（自愈口径与 Store 一致）。
 */
fun themeStyleById(
    id: String,
    customHue: Float = 267f,
    wallpaperSeed: Color? = null,
): ThemeStyleDef = when (id) {
    "dsh-custom" -> dynamicAccentThemeStyle(
        themeId = id, name = "自定义色相",
        desc = "色相滑杆推导全套配色，明暗独立",
        accent = DshAccent.deriveFromHue(customHue.toDouble()),
    )
    "dsh-wallpaper" -> wallpaperSeed?.let { seed ->
        dynamicAccentThemeStyle(
            themeId = id, name = "跟随壁纸",
            desc = "壁纸动态色推导全套配色，明暗独立",
            accent = DshAccent.derive(
                seed, id = DshAccent.WALLPAPER_ID, label = "跟随壁纸",
            ),
        )
    } ?: THEME_STYLES.first()
    // 用户主题包（批次 2）：注册表里有才解析，包不存在/
    // 已删除回落默认空气大圆角（选择保留，重新导入同 id 自动恢复）
    else -> UserThemeRegistry.style(id)
        ?: THEME_STYLES.firstOrNull { it.id == id }
        ?: THEME_STYLES.first()
}

val LocalThemeStyle = staticCompositionLocalOf { THEME_STYLES.first() }

// ---------------- 动效 token ----------------

/**
 * 全站动效单一来源（与 FlymeTokens / FlymeType 并列）：时长、曲线、
 * 弹簧只此一套，页面与组件不再散写 tween(220)/spring(...) 字面量。
 *
 * 档位语义：
 * - micro 160：小元素退场/淡出（快进快出，不拖泥带水）
 * - fast 220：指示点、胶囊、撕票等小位移
 * - standard 280：展开箭头、状态卡入场、AI 尾字浮现等常规过渡
 * - slow 360：卡片展开/收起、大面积形变
 * - reveal 900：小票打印、统计数字滚动等一次性揭示（只跑一次）
 * - shimmer 1400：骨架扫光周期（线性匀速，不加速不减速）
 * - cursor 530 / breathe：流式光标与智能光点呼吸（常驻循环，
 *   必须经 rememberFlymeMotionEnabled + rememberFlymeResumed 门控）
 *
 * 曲线：standard 为 Material FastOutSlowIn（进出都顺）；
 * decelerate 为 expo 式强减速（与启动封面同一条），数字滚动与
 * 揭示类用它——起步快、落点稳；linear 只给扫光/呼吸/光标。
 *
 * 弹簧：press 按压回弹（与 flymeClickable 现行参数一致）；
 * settle 卡片扇形/堆叠吸附（中弹跳、低刚度，落位有重量感）；
 * gentle 大面积形变（低弹跳，避免塑料感）。
 *
 * 每个工厂都吃 enabled：减少动效时返回 snap() 立即落位，
 * 功能与内容一字不少，只是没有过程——调用方把
 * rememberFlymeMotionEnabled() 的结果传进来即可，不必写分支。
 */
object FlymeMotion {
    const val DURATION_MICRO = 160
    const val DURATION_FAST = 220
    const val DURATION_STANDARD = 280
    const val DURATION_SLOW = 360
    const val DURATION_REVEAL = 900
    const val DURATION_SHIMMER = 1400
    const val DURATION_CURSOR = 530
    const val DURATION_BREATHE_ACTIVE = 900
    const val DURATION_BREATHE_IDLE = 2600

    /** 克制档幅度系数：位移/倾斜/缩放增量乘它，拉满档为 1。 */
    const val AMPLITUDE_REDUCED = 0.45f
    fun amplitude(intensity: Int): Float = when {
        intensity >= 2 -> 1f
        intensity == 1 -> AMPLITUDE_REDUCED
        else -> 0f
    }

    val easeStandard: Easing = FastOutSlowInEasing
    val easeDecelerate: Easing = CubicBezierEasing(0.16f, 0.84f, 0.24f, 1f)
    val easeLinear: Easing = LinearEasing

    fun <T> springPress(enabled: Boolean = true): FiniteAnimationSpec<T> =
        if (enabled) spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium)
        else snap()

    fun <T> springSettle(enabled: Boolean = true): FiniteAnimationSpec<T> =
        if (enabled) spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow)
        else snap()

    fun <T> springGentle(enabled: Boolean = true): FiniteAnimationSpec<T> =
        if (enabled) spring(Spring.DampingRatioLowBouncy, Spring.StiffnessLow)
        else snap()

    // ---- 手势手感（60fps.design 量尺校准，只学行为不抄素材）----
    // 顶级 App 手势的共同点：1:1 跟手（拖动期不跑动画追赶）、
    // 越界橡皮筋阻力、松手按速度投影决定落点、弹簧可中断且
    // 继承手指速度。参数只此一套，手势组件不再散写阈值/弹簧。
    /** 扇形歌单相邻卡间距（dp），拖动距离按它换算成卡位。 */
    const val FAN_STEP_DP = 62f
    /** 队列卡堆相邻卡间距（dp）。 */
    const val STACK_STEP_DP = 86f
    /** 松手投影时间（秒）：落点 = 当前位 + 速度 × 此值，轻 flick 也能翻页。 */
    const val GESTURE_PROJECTION_SEC = 0.16f
    /** 撕票根触发距离（dp）：拖过此值松手即撕下分享。 */
    const val TEAR_THRESHOLD_DP = 56f
    /** 撕票根速度触发（dp/s）：快 flick 不必拖满距离。 */
    const val TEAR_FLING_DP_PER_SEC = 700f
    /** 橡皮筋系数（iOS 同款 0.55）：越界越拉越费劲，松手弹回。 */
    const val RUBBER_BAND_COEFFICIENT = 0.55f

    /**
     * 橡皮筋阻力：offset 为越界量、dimension 为可拉伸尺度，
     * 返回打折后的显示位移。offset=dimension 时只显示约 35%，
     * 永远拉不到 dimension 本身——边界有「墙感」但不硬停。
     */
    fun rubberBand(offset: Float, dimension: Float): Float {
        if (dimension <= 0f) return 0f
        val c = RUBBER_BAND_COEFFICIENT
        return (offset * dimension * c) / (dimension + c * kotlin.math.abs(offset))
    }

    /** 把原始位置钳进 [min,max]，越界部分走橡皮筋（dimension 与位置同单位）。 */
    fun rubberClamp(raw: Float, min: Float, max: Float, dimension: Float): Float = when {
        raw < min -> min + rubberBand(raw - min, dimension)
        raw > max -> max + rubberBand(raw - max, dimension)
        else -> raw
    }

    /** 扇形吸附：阻尼 0.82 微过冲、刚度 320，落位有重量不弹跳塑料。 */
    fun <T> springFanSettle(enabled: Boolean = true): FiniteAnimationSpec<T> =
        if (enabled) spring(dampingRatio = 0.82f, stiffness = 320f) else snap()

    /** 卡堆飞出/回弹：阻尼 0.88 几乎不过冲、刚度 450，切歌干脆。 */
    fun <T> springStackSettle(enabled: Boolean = true): FiniteAnimationSpec<T> =
        if (enabled) spring(dampingRatio = 0.88f, stiffness = 450f) else snap()

    /** 迷你栏 morph 长高：阻尼 0.88、刚度 300，大面积形变不晃。 */
    fun <T> springMorph(enabled: Boolean = true): FiniteAnimationSpec<T> =
        if (enabled) spring(dampingRatio = 0.88f, stiffness = 300f) else snap()

    /** 展开卡开合：阻尼 0.9、刚度 380，高度与箭头同一条弹簧。 */
    fun <T> springExpand(enabled: Boolean = true): FiniteAnimationSpec<T> =
        if (enabled) spring(dampingRatio = 0.9f, stiffness = 380f) else snap()

    /** 撕票根：阻尼 0.8、刚度 520，撕下快、回弹带一点纸感过冲。 */
    fun <T> springTear(enabled: Boolean = true): FiniteAnimationSpec<T> =
        if (enabled) spring(dampingRatio = 0.8f, stiffness = 520f) else snap()

    fun <T> tweenMicro(enabled: Boolean = true, delayMillis: Int = 0): FiniteAnimationSpec<T> =
        if (enabled) tween(DURATION_MICRO, delayMillis, easeStandard) else snap()

    fun <T> tweenFast(enabled: Boolean = true, delayMillis: Int = 0): FiniteAnimationSpec<T> =
        if (enabled) tween(DURATION_FAST, delayMillis, easeStandard) else snap()

    fun <T> tweenStandard(enabled: Boolean = true, delayMillis: Int = 0): FiniteAnimationSpec<T> =
        if (enabled) tween(DURATION_STANDARD, delayMillis, easeStandard) else snap()

    fun <T> tweenSlow(enabled: Boolean = true, delayMillis: Int = 0): FiniteAnimationSpec<T> =
        if (enabled) tween(DURATION_SLOW, delayMillis, easeStandard) else snap()

    /** 一次性揭示（数字滚动/打印）：强减速落点，不用 standard 曲线。 */
    fun <T> tweenReveal(enabled: Boolean = true, delayMillis: Int = 0): FiniteAnimationSpec<T> =
        if (enabled) tween(DURATION_REVEAL, delayMillis, easeDecelerate) else snap()

    /** 骨架扫光：匀速单向循环。停不停由调用方门控，不在这里假装。 */
    fun shimmerSpec(): InfiniteRepeatableSpec<Float> = infiniteRepeatable(
        tween(DURATION_SHIMMER, easing = easeLinear), RepeatMode.Restart,
    )

    /** 流式光标闪烁：往返匀速。 */
    fun cursorSpec(): InfiniteRepeatableSpec<Float> = infiniteRepeatable(
        tween(DURATION_CURSOR, easing = easeLinear), RepeatMode.Reverse,
    )

    /** 智能光点呼吸：思考时快、闲置时极缓。 */
    fun breatheSpec(active: Boolean): InfiniteRepeatableSpec<Float> = infiniteRepeatable(
        tween(
            if (active) DURATION_BREATHE_ACTIVE else DURATION_BREATHE_IDLE,
            easing = easeLinear,
        ),
        RepeatMode.Reverse,
    )
}

/**
 * 减少动效总门控（与播放页现行口径一致）：设置「动态效果」
 * （Store.ambientMotion）关，或系统动画缩放为 0，任一成立即停。
 * 设置页改完经 settingsVersion 立即生效，不必重进页面。
 * 新动效一律读它并传给 FlymeMotion 工厂 / 决定循环动画跑不跑。
 */
@Composable
fun rememberFlymeMotionEnabled(): Boolean = rememberFlymeMotionIntensity() > 0

/**
 * 动效强度三档：2 拉满 / 1 克制 / 0 关闭。设置「动效强度」默认拉满，
 * 可关小可关掉；「动态效果」关或系统动画缩放为 0（减少动态）时
 * 一律归 0。克制档约定：位移/缩放幅度乘 [FlymeMotion.AMPLITUDE_REDUCED]，
 * 常驻装饰循环（呼吸/扫光/粒子类）停，一次性过渡保留但更短。
 * 新动效读它决定幅度，enabled 传 intensity>0 给 FlymeMotion 工厂。
 */
@Composable
fun rememberFlymeMotionIntensity(): Int {
    val context = LocalContext.current
    val store = remember(context) { Store.get(context.applicationContext) }
    val settingsVer by store.settingsVersion.collectAsState()
    val animatorScale = rememberSystemAnimatorScale()
    return remember(settingsVer, animatorScale) {
        // 安全模式（崩溃自愈本次启动）：动效归 0，只覆盖生效值，
        // 不改用户存的强度设置，下次正常启动自动恢复
        // 安全模式（主题崩溃自愈）/「动态效果」关只降到克制档，
        // 不再把 09–30 一次性动效全关到看不见（用户反馈与之前
        // 没区别）；系统动画缩放 0（减少动态）仍尊重归 0
        if (animatorScale <= 0f) 0
        else if (ThemeGuard.safeMode || !store.ambientMotion)
            minOf(store.motionIntensity, 1)
        else store.motionIntensity
    }
}

/**
 * App 是否在前台（Activity RESUMED）。常驻循环动画（扫光/呼吸/
 * 光标）与帧驱动效果退后台即停、回前台再续，省电且不空转；
 * 列表内组件滚出屏幕由 LazyColumn 卸载组合自然停止。
 * 非 Activity 上下文（如预览）恒为 true，不误杀动画。
 */
@Composable
fun rememberFlymeResumed(): Boolean {
    val context = LocalContext.current
    var resumed by remember { mutableStateOf(true) }
    DisposableEffect(context) {
        val activity = context as? androidx.activity.ComponentActivity
        if (activity == null) {
            onDispose { }
        } else {
            resumed = activity.lifecycle.currentState
                .isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_RESUME -> resumed = true
                    androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> resumed = false
                    else -> Unit
                }
            }
            activity.lifecycle.addObserver(observer)
            onDispose { activity.lifecycle.removeObserver(observer) }
        }
    }
    return resumed
}

/**
 * 主题波纹揭示（动效 23）的一次性状态：点击点（页面坐标）、
 * 新主题底色填充、波前描边色、覆盖全页所需半径。
 * fadeOnly=true 为克制档：整页旧底色 veil 淡出（淡入新主题）。
 */
private data class ThemeRipple(
    /** 代次：veil 半径/透明度 snap 完成前不绘制，防上一轮
     *  残留半径在新波纹首帧闪一整圈。 */
    val generation: Int,
    val center: Offset,
    val fill: Color,
    val ring: Color,
    val maxRadius: Float,
    val fadeOnly: Boolean,
)

/**
 * 主题选择页：每套一张预览卡（底色/卡片/强调/示例歌行按该套
 * token 真渲染），点选即时全站生效并持久化。分区：明暗模式
 * （与配色独立）/ 配色预设 / 主题包（可安装卸载）/
 * 动态配色（自定义色相滑杆、跟随壁纸、跟随封面入口）。
 * 预览明暗跟随当前明暗模式。
 *
 * 换主题波纹（动效 23）：拉满档点选时，以点击处为圆心扩散
 * 一圈新主题底色（波前带新主题强调色细环），覆盖全页的瞬间
 * 真正切换主题、再淡出 veil 露出新主题内容——视觉上新主题
 * 从指尖漫开。克制档不扩散：立即切换，旧底色整页 veil 淡出
 * 成淡入。关闭档直接切、无 veil。扩散中连点另一套以新点击
 * 为准重播；扩散未完就离开本页，待切换主题在 dispose 时
 * 补上落盘，点选永不丢失。veil 只盖本页（dock/状态栏随
 * 主题切换瞬间同步），不注册触摸、不挡操作。
 */
@Composable
fun ThemeStylePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val currentId = androidx.compose.runtime.remember(settingsVer) {
        vm.store.themeStyle
    }
    // 明暗与配色分离：明暗模式独立选择（与设置页同一键）
    val darkMode = androidx.compose.runtime.remember(settingsVer) {
        vm.store.darkMode
    }
    val installedPacks = androidx.compose.runtime.remember(settingsVer) {
        vm.store.installedThemePacks
    }
    val coverTintOn = androidx.compose.runtime.remember(settingsVer) {
        vm.store.dynamicAccent
    }
    // 自定义色相：滑杆本地值，松手/点选时才落盘（防拖动期
    // 每帧 bumpSettings 全站重组）；预览卡按本地值实时推导
    var customHue by remember(settingsVer) {
        mutableStateOf(vm.store.themeCustomHue)
    }
    val pageContext = LocalContext.current
    val wallpaperSeed = remember(pageContext) {
        wallpaperSeedColor(pageContext)
    }
    val intensity = rememberFlymeMotionIntensity()
    val amp = FlymeMotion.amplitude(intensity)
    val systemDark = isSystemInDarkTheme()
    val scope = rememberCoroutineScope()

    // 页面在 root 中的位置/尺寸：把卡片回报的 root 点击点
    // 换算成页面坐标，并算覆盖四角所需半径
    var pageOrigin by remember { mutableStateOf(Offset.Zero) }
    var pageSize by remember { mutableStateOf(Offset.Zero) }
    var ripple by remember { mutableStateOf<ThemeRipple?>(null) }
    val rippleRadius = remember { Animatable(0f) }
    val veilAlpha = remember { Animatable(0f) }
    var rippleJob by remember { mutableStateOf<Job?>(null) }
    var rippleGeneration by remember { mutableStateOf(0) }
    var armedGeneration by remember { mutableStateOf(-1) }
    // 已点选但波纹未覆盖、尚未真正切换的主题 id
    var pendingStyleId by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            // 波纹未完就离开：补上切换，点选不丢。dispose 期写
            // 设置可能撞上组合拆除，runCatching 兜底不二次崩溃；
            // 已是该主题就不重复写（免无意义重组）
            val pending = pendingStyleId
            if (pending != null && pending != vm.store.themeStyle) {
                runCatching { vm.store.themeStyle = pending }
            }
        }
    }

    fun selectTheme(style: ThemeStyleDef, tapInRoot: Offset) {
        // 切换前校验目标主题 token 完整性：不合格拒绝切换、
        // 不落盘、保持当前主题（setter 只验 id，这里验全 token）
        if (validateThemeStyle(style) != null) {
            vm.toast("这套主题有点问题，已保持当前主题")
            return
        }
        if (style.id == currentId && pendingStyleId == null) return
        // 新主题实际明暗（与 FlymeTheme 同口径：强制深色恒深，
        // 其余跟随明暗模式；日升日落且当前为强制深色时以系统
        // 明暗近似，veil 淡出会盖住这点色差）
        val targetDark = style.forcedDark || when (vm.store.darkMode) {
            "dark" -> true
            "light" -> false
            else -> if (themeStyleById(currentId).forcedDark) {
                systemDark
            } else c.dark
        }
        val target = if (targetDark) style.dark else style.light
        // OLED 纯黑叠加时底色为纯黑，波纹填充同步
        val fill = if (targetDark && vm.store.oledBlack) {
            Color.Black
        } else target.air
        rippleJob?.cancel()
        val generation = ++rippleGeneration
        when {
            intensity <= 0 -> {
                pendingStyleId = null
                ripple = null
                vm.store.themeStyle = style.id
            }
            intensity == 1 -> {
                // 克制档淡入：先铺旧底色 veil 再切换，随后淡出。
                // pending 先记下：snapTo 若因上一轮动画未完而
                // 挂起、期间离开页面，dispose 补切换不丢点选
                pendingStyleId = style.id
                ripple = ThemeRipple(
                    generation = generation,
                    center = Offset.Zero, fill = c.air,
                    ring = Color.Transparent, maxRadius = 0f,
                    fadeOnly = true,
                )
                rippleJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    veilAlpha.snapTo(1f)
                    armedGeneration = generation
                    vm.store.themeStyle = style.id
                    pendingStyleId = null
                    veilAlpha.animateTo(
                        0f, FlymeMotion.tweenStandard(true),
                    )
                    ripple = null
                }
            }
            else -> {
                val center = tapInRoot - pageOrigin
                // 页面尺寸未测到时半径可能为 0：保底 1px，
                // 动画与波前进度除法都不踩零
                val maxRadius = max(
                    max(
                        hypot(center.x, center.y),
                        hypot(pageSize.x - center.x, center.y),
                    ),
                    max(
                        hypot(center.x, pageSize.y - center.y),
                        hypot(pageSize.x - center.x, pageSize.y - center.y),
                    ),
                ).coerceAtLeast(1f)
                pendingStyleId = style.id
                ripple = ThemeRipple(
                    generation = generation,
                    center = center, fill = fill,
                    ring = target.emerald, maxRadius = maxRadius,
                    fadeOnly = false,
                )
                rippleJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    rippleRadius.snapTo(0f)
                    veilAlpha.snapTo(1f)
                    armedGeneration = generation
                    // 扩散走 slow 档：覆盖全页约 360ms，
                    // 指尖反馈不拖沓；覆盖瞬间切换主题
                    rippleRadius.animateTo(
                        maxRadius, FlymeMotion.tweenSlow(true),
                    )
                    vm.store.themeStyle = style.id
                    pendingStyleId = null
                    veilAlpha.animateTo(
                        0f, FlymeMotion.tweenMicro(true),
                    )
                    ripple = null
                }
            }
        }
    }

    Box(
        Modifier.fillMaxSize().onGloballyPositioned { coords ->
            pageOrigin = coords.positionInRoot()
            pageSize = Offset(
                coords.size.width.toFloat(),
                coords.size.height.toFloat(),
            )
        },
    ) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, bottom = 190.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SubPageHeader(vm, "主题风格")
                Text(
                    "明暗与配色互相独立：明暗模式决定浅色还是深色，" +
                        "配色决定色相与材质，换一个不影响另一个。" +
                        "切换立即全站生效；全局封面取色只在默认空气大圆角浅色时" +
                        "全站晕染，其他配色下封面色只留在播放页与迷你进度环。",
                    style = FlymeType.caption, color = c.ink2,
                )
                Spacer(Modifier.height(12.dp))
                Text("明暗模式", style = FlymeType.cardTitle, color = c.ink)
                Spacer(Modifier.height(8.dp))
                SegmentedControl(
                    listOf("跟随系统", "日升日落", "浅色", "深色"),
                    listOf("system", "solar", "light", "dark")
                        .indexOf(darkMode).coerceAtLeast(0),
                ) { i ->
                    vm.store.darkMode =
                        listOf("system", "solar", "light", "dark")[i]
                }
                Spacer(Modifier.height(4.dp))
            }
            item { SectionTitle("默认主题") }
            item {
                ThemePreviewCard(
                    style = AIR_THEME_STYLE,
                    selected = AIR_THEME_STYLE.id == currentId,
                    previewDark = c.dark,
                    pressScale = 1f - 0.04f * amp,
                ) { tapInRoot ->
                    selectTheme(AIR_THEME_STYLE, tapInRoot)
                }
            }
            item { SectionTitle("配色预设") }
            item {
                Text(
                    "中性色阶随色相整体转调、明度不动，强调色只占" +
                        "选中与播放一小块（70% 中性面 / 25% 文字细线 / " +
                        "≤5% 强调）。每套都含浅深两版，跟随上面的明暗模式。",
                    style = FlymeType.caption, color = c.ink2,
                )
            }
            items(DshAccents.presets.size) { i ->
                // 用预生成的静态定义，避免每次重组现推配色
                val style = DSH_THEME_STYLES[i]
                ThemePreviewCard(
                    style = style,
                    selected = style.id == currentId,
                    previewDark = c.dark,
                    pressScale = 1f - 0.04f * amp,
                ) { tapInRoot ->
                    selectTheme(style, tapInRoot)
                }
            }
            item { SectionTitle("主题包") }
            item {
                Text(
                    "主题包带自己的材质、圆角与标题字体。安装后点选" +
                        "即可使用；卸载正在用的主题包会先切回默认空气大圆角。",
                    style = FlymeType.caption, color = c.ink2,
                )
            }
            items(DshThemePacks.builtIns.size) { i ->
                val pack = DshThemePacks.builtIns[i]
                val style = DSH_THEME_STYLES[DshAccents.presets.size + i]
                val installed = pack.themeId in installedPacks
                ThemePreviewCard(
                    style = style,
                    selected = style.id == currentId,
                    previewDark = c.dark,
                    pressScale = 1f - 0.04f * amp,
                    footer = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (installed) "已安装" else "未安装",
                                style = FlymeType.caption, color = c.ink3,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                if (installed) "卸载" else "安装并使用",
                                style = FlymeType.label, color = c.emerald,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                    .flymeClickable(
                                        if (installed) {
                                            "卸载主题包${pack.name}"
                                        } else {
                                            "安装并使用主题包${pack.name}"
                                        },
                                    ) {
                                        if (installed) {
                                            if (currentId == pack.themeId) {
                                                vm.store.themeStyle = com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID
                                            }
                                            vm.store.installedThemePacks =
                                                installedPacks - pack.themeId
                                            vm.toast("已卸载${pack.name}")
                                        } else {
                                            vm.store.installedThemePacks =
                                                installedPacks + pack.themeId
                                            selectTheme(
                                                style,
                                                pageOrigin + pageSize / 2f,
                                            )
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    },
                ) { tapInRoot ->
                    if (installed) {
                        selectTheme(style, tapInRoot)
                    } else {
                        vm.toast("先安装${pack.name}再使用")
                    }
                }
            }
            item { SectionTitle("我的主题包") }
            item {
                // 导入 zip（预览不落盘→安装）/ 已安装包点选、
                // 分享导出、删除；实现见 ui/ThemePackUi.kt
                UserThemePackSection(
                    vm = vm,
                    currentId = currentId,
                    previewDark = c.dark,
                    pressScale = 1f - 0.04f * amp,
                    onSelect = { style ->
                        selectTheme(style, pageOrigin + pageSize / 2f)
                    },
                )
            }
            item { SectionTitle("主题工作室") }
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth()
                            .flymeClickable("打开主题工作室") {
                                vm.navigate(Screen.ThemeStudio)
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "自己调一套",
                                style = FlymeType.cardTitle, color = c.ink,
                            )
                            Text(
                                "色相/彩度/明度、圆角与字阶档位，随机和谐" +
                                    "配色，实时预览，保存成我的主题包",
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                        FlymeChevron()
                    }
                }
            }
            item { SectionTitle("桌面图标") }
            item {
                // 原图主体不改形、只换 adaptive 背景底色，
                // activity-alias 切换（见 ThemePackUi.kt）
                LauncherIconSection(vm)
            }
            item { SectionTitle("动态配色") }
            item {
                val customStyle = dynamicAccentThemeStyle(
                    themeId = "dsh-custom", name = "自定义色相",
                    desc = "色相 ${customHue.toInt()}° 推导全套配色",
                    accent = DshAccent.deriveFromHue(customHue.toDouble()),
                )
                Column {
                    ThemePreviewCard(
                        style = customStyle,
                        selected = currentId == "dsh-custom",
                        previewDark = c.dark,
                        pressScale = 1f - 0.04f * amp,
                    ) { tapInRoot ->
                        vm.store.themeCustomHue = customHue
                        if (currentId == "dsh-custom") {
                            vm.toast("已应用自定义色相")
                        } else {
                            selectTheme(customStyle, tapInRoot)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "色相", style = FlymeType.label, color = c.ink2,
                        )
                        Slider(
                            value = customHue,
                            onValueChange = { customHue = it },
                            onValueChangeFinished = {
                                // 正在用自定义配色时松手即生效；
                                // 未选中时只记本地值，点卡片才落盘切换
                                if (currentId == "dsh-custom") {
                                    vm.store.themeCustomHue = customHue
                                }
                            },
                            valueRange = 0f..360f,
                            modifier = Modifier.weight(1f)
                                .a11ySlider("自定义色相", "${customHue.toInt()} 度"),
                        )
                        Text(
                            "${customHue.toInt()}°",
                            style = FlymeType.label, color = c.ink2,
                        )
                    }
                    Text(
                        "拖动色相实时预览；点上面的卡片应用。" +
                            "强调色会自动钳制对比度，白字与小字都达标。",
                        style = FlymeType.caption, color = c.ink3,
                    )
                }
            }
            item {
                if (wallpaperSeed == null) {
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                "跟随壁纸", style = FlymeType.cardTitle,
                                color = c.ink,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (wallpaperDynamicColorSupported()) {
                                    "这台设备暂时取不到壁纸动态色，" +
                                        "换一张壁纸后再来试；不会拿固定颜色冒充壁纸色。"
                                } else {
                                    "此设备不支持跟随壁纸：壁纸动态色需要 " +
                                        "Android 12 或更高版本。可以用上面的" +
                                        "自定义色相或配色预设代替。"
                                },
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                    }
                } else {
                    val wallpaperStyle = dynamicAccentThemeStyle(
                        themeId = "dsh-wallpaper", name = "跟随壁纸",
                        desc = "按当前壁纸动态色推导，换壁纸自动跟随",
                        accent = DshAccent.derive(
                            wallpaperSeed,
                            id = DshAccent.WALLPAPER_ID, label = "跟随壁纸",
                        ),
                    )
                    ThemePreviewCard(
                        style = wallpaperStyle,
                        selected = currentId == "dsh-wallpaper",
                        previewDark = c.dark,
                        pressScale = 1f - 0.04f * amp,
                    ) { tapInRoot ->
                        selectTheme(wallpaperStyle, tapInRoot)
                    }
                }
            }
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "跟随封面", style = FlymeType.cardTitle,
                                color = c.ink,
                            )
                            Text(
                                "按专辑封面定全局颜色：默认空气大圆角浅色时全站" +
                                    "随当前封面淡淡晕染。打开后切到默认空气大圆角；" +
                                    "深色或换其他配色时封面色只留在播放页" +
                                    "与迷你进度环，开关状态保留。",
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = coverTintOn,
                            onCheckedChange = { on ->
                                vm.store.dynamicAccent = on
                                if (on && currentId != com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID) {
                                    selectTheme(
                                        THEME_STYLES.first(),
                                        pageOrigin + pageSize / 2f,
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
        // 波纹 veil：纯绘制层，不注册 pointerInput，触摸穿透
        ripple?.takeIf { it.generation == armedGeneration }?.let { r ->
            Canvas(Modifier.fillMaxSize()) {
                if (r.fadeOnly) {
                    drawRect(r.fill.copy(alpha = veilAlpha.value))
                } else {
                    val radius = rippleRadius.value
                    drawCircle(
                        r.fill.copy(alpha = veilAlpha.value),
                        radius = radius, center = r.center,
                    )
                    // 波前细环：新主题强调色，随扩散进度消退
                    val wavefront = if (r.maxRadius > 0f) {
                        (1f - radius / r.maxRadius).coerceIn(0f, 1f)
                    } else 0f
                    if (wavefront > 0f && radius > 0f) {
                        drawCircle(
                            r.ring.copy(
                                alpha = 0.45f * wavefront * veilAlpha.value,
                            ),
                            radius = radius, center = r.center,
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ThemePreviewCard(
    style: ThemeStyleDef,
    selected: Boolean,
    previewDark: Boolean,
    pressScale: Float,
    /** 卡片底部附加行（主题包安装/卸载等），可空。 */
    footer: (@Composable () -> Unit)? = null,
    /** 点选回调带 root 坐标点击点（波纹圆心）；无指针点击
     *  （读屏/键盘激活）时回退卡片中心。 */
    onSelect: (Offset) -> Unit,
) {
    val outer = LocalFlyme.current
    val p = if (previewDark) style.dark else style.light
    val shape = RoundedCornerShape(style.shape.radiusCard)
    // 点击点捕获：Initial pass 只观察不消费，不与 flymeClickable
    // 的点击/按压/触觉抢事件；记录最近一次按下位置（root 坐标）
    var cardOrigin by remember { mutableStateOf(Offset.Zero) }
    var cardSize by remember { mutableStateOf(Offset.Zero) }
    var lastTapInRoot by remember { mutableStateOf<Offset?>(null) }
    Column(
        Modifier.fillMaxWidth()
            .onGloballyPositioned { coords ->
                cardOrigin = coords.positionInRoot()
                cardSize = Offset(
                    coords.size.width.toFloat(),
                    coords.size.height.toFloat(),
                )
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(
                            PointerEventPass.Initial,
                        )
                        val down = event.changes.firstOrNull {
                            it.pressed && !it.previousPressed
                        }
                        if (down != null) {
                            lastTapInRoot = cardOrigin + down.position
                        }
                    }
                }
            }
            .clip(RoundedCornerShape(FlymeTokens.radiusCard))
            .background(outer.surface)
            .border(
                if (selected) 2.dp else 0.5.dp,
                if (selected) outer.emerald else outer.hairline,
                RoundedCornerShape(FlymeTokens.radiusCard),
            )
            .flymeClickable(
                "${style.name}${if (selected) "，已选中" else ""}",
                role = Role.RadioButton, selected = selected,
                pressScale = pressScale,
                // 带 footer（安装/卸载按钮）时不合并子节点，
                // 内层按钮才能被读屏单独聚焦
                mergeDescendants = footer == null,
                onClick = {
                    onSelect(
                        lastTapInRoot
                            ?: (cardOrigin + cardSize / 2f),
                    )
                },
            )
            .padding(14.dp),
    ) {
        // 小预览：按该套 token 渲染的迷你界面（标题/卡片/示例歌行/播放钮）
        Column(
            Modifier.fillMaxWidth().clip(shape).background(p.air)
                .border(0.5.dp, p.hairline, shape).padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "发现", style = style.type.section, color = p.ink,
                    modifier = Modifier.weight(1f),
                )
                listOf(p.emerald, p.accent2, p.accent3).forEach { dot ->
                    Box(
                        Modifier.padding(start = 6.dp).size(8.dp)
                            .clip(CircleShape).background(dot),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(style.shape.radiusInner))
                    .background(p.surface)
                    .border(0.5.dp, p.hairline, RoundedCornerShape(style.shape.radiusInner))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(40.dp)
                        .clip(RoundedCornerShape(style.shape.radiusCover))
                        .background(p.inset),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.PlayArrow, null, tint = p.emerald,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "示例歌曲", style = style.type.cardTitle, color = p.ink,
                        maxLines = 1,
                    )
                    Text(
                        "示例歌手 · 正在播放", style = style.type.caption,
                        color = p.ink2, maxLines = 1,
                    )
                }
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(p.selected),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.PlayArrow, null, tint = p.onSelected,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row {
                listOf("推荐", "歌单", "电台").forEachIndexed { idx, label ->
                    val active = idx == 0
                    Box(
                        Modifier.padding(end = 6.dp)
                            .clip(RoundedCornerShape(style.shape.radiusChip))
                            .background(if (active) p.selected else p.inset)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            label, style = style.type.micro,
                            color = if (active) p.onSelected else p.ink2,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    style.name, style = FlymeType.bodyLarge,
                    fontWeight = FontWeight.SemiBold, color = outer.ink,
                )
                Text(
                    style.desc +
                        if (style.forcedDark) " · 强制深色" else "",
                    style = FlymeType.caption, color = outer.ink2,
                )
            }
            if (selected) {
                Box(
                    Modifier.size(28.dp).clip(CircleShape)
                        .background(outer.emerald),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Check, null, tint = outer.onAccent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        if (footer != null) {
            Spacer(Modifier.height(8.dp))
            footer()
        }
    }
}
