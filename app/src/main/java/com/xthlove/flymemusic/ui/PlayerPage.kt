package com.xthlove.flymemusic.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import com.xthlove.flymemusic.data.ContentApi
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.formatCount
import com.xthlove.flymemusic.data.guestMode
import com.xthlove.flymemusic.player.EQ_PRESETS
import com.xthlove.flymemusic.player.PlayMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 彩胶唱片：半透明主色胶片+同心纹路+中心封面，播放匀速旋转；
 * 扫掠渐变随旋转流动，另叠一层不随盘转的缓慢 orbiting 光泽；
 * 呼吸缩放极克制（±0.8%）。减少动态效果时停转、停呼吸。
 * 右上唱臂搭/抬动画。
 */
@Composable
fun VinylDisc(
    coverUrl: String,
    trackName: String,
    palette: CoverPalette,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    dark: Boolean = false,
    phase: State<Float>? = null,
    motionEnabled: Boolean = true,
    animatorScale: Float = 1f,
    beat: State<BeatVisuals>? = null,
    /** 封面飞入转场期间中心封面的透明度（AppRoot 驱动，绘制层读取）：
     *  克隆封面飞行中真封面隐藏、落点重合时交叉淡化，杜绝双显闪烁。 */
    coverAlpha: State<Float>? = null,
    /** 中心封面在根坐标系的实测 bounds（飞入克隆层的落点，不再估算）；
     *  唱片离场（关闭播放页/旋转重组）回报 null 清旧 bounds，
     *  克隆层不再拿过期落点错位飞行。 */
    onCoverBounds: ((androidx.compose.ui.geometry.Rect?) -> Unit)? = null,
    /** 与 AppRoot 克隆层共享的旋转角：克隆落点时转到与真封面
     *  同一角度交叉淡化，不再正着飞进来、落点跳成斜的。 */
    sharedRotation: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>? = null,
    /** 动效强度 2/1/0：呼吸是装饰循环只在拉满档跑，节拍律动
     *  是真实频谱数据，克制档保留但幅度乘 amplitude。 */
    motionIntensity: Int = 2,
) {
    val ownRotation = remember { Animatable(0f) }
    val rotation = sharedRotation ?: ownRotation
    DisposableEffect(Unit) { onDispose { onCoverBounds?.invoke(null) } }
    // 小样 Konva 式唱片点按加速：转速倍率点按冲高、缓降回 1，
    // 帧驱动积分转角（暂停/减少动态停转，点按也不加速）
    val speedBoost = remember { Animatable(1f) }
    val discScope = rememberCoroutineScope()
    LaunchedEffect(isPlaying, motionEnabled, animatorScale) {
        if (isPlaying && motionEnabled) {
            val baseDegPerMs = 360f /
                (14000f / animatorScale.coerceIn(0.25f, 2f))
            var lastMs = withFrameMillis { it }
            while (true) {
                val nowMs = withFrameMillis { it }
                val dt = (nowMs - lastMs).coerceIn(0L, 64L)
                lastMs = nowMs
                if (dt > 0L) {
                    rotation.snapTo(
                        (rotation.value +
                            baseDegPerMs * speedBoost.value * dt) % 360f,
                    )
                }
            }
        } else {
            speedBoost.snapTo(1f)
        }
    }
    val armAngle by animateFloatAsState(
        if (isPlaying) 0f else -22f,
        FlymeMotion.tweenSlow(motionEnabled), label = "tonearm",
    )
    // 22 封面呼吸形变：播放时盘面胀到 1、暂停收至 0.985 弹簧落位，
    // 与呼吸正弦/节拍胀缩在同一 graphicsLayer 里相乘，不打架
    val playSettle by animateFloatAsState(
        if (isPlaying) 1.02f else 0.95f,
        FlymeMotion.springGentle(motionEnabled), label = "discPlaySettle",
    )
    Box(modifier, contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // 平板/横屏封顶，避免唱片无限放大挤压信息区
            val discSize = (min(maxWidth.value, maxHeight.value) * 0.86f)
                .coerceAtMost(520f)
            // 玻璃托盘（真机反馈「之前那块玻璃没了」——大改时玻璃相框被删）：
            // 唱片落在一块半透明玻璃上，取色底透上来，顶边高光、柔影定形；
            // 托盘比盘面大一圈，圆角与全站大圆角同语言。深浅各一档透明度，
            // 只作衬底不承载文字，无对比度风险。
            val trayShape = RoundedCornerShape((discSize * 0.15f).dp)
            val flyme = LocalFlyme.current
            Box(
                Modifier.size((discSize * 1.10f).dp)
                    .shadow(
                        if (flyme.flat) 0.dp else 18.dp, trayShape,
                        ambientColor = Color(0x14111114), spotColor = Color(0x14111114),
                    )
                    .clip(trayShape)
                    .background(
                        // 深色托盘可见性：旧档白 10%→4% 叠深底几乎
                        // 融进背景、托盘形同不存在；现深色 18%→9%
                        // 并带一丝取色，OLED 纯黑上也立得住。
                        // 平面主题纯色 inset 托盘，不套玻璃渐变。
                        if (flyme.flat) SolidColor(flyme.inset)
                        else Brush.verticalGradient(
                            if (dark) listOf(
                                androidx.compose.ui.graphics.lerp(
                                    Color.White.copy(alpha = 0.18f),
                                    palette.bgGlowPrimary.copy(alpha = 0.18f), 0.35f,
                                ),
                                Color.White.copy(alpha = 0.09f),
                            ) else listOf(
                                Color.White.copy(alpha = 0.52f),
                                Color.White.copy(alpha = 0.30f),
                            )
                        )
                    )
                    .then(
                        if (flyme.flat) Modifier else Modifier.background(
                            // 顶部反光带：上 40% 渐隐白光，玻璃受光面
                            Brush.verticalGradient(
                                0f to Color.White.copy(alpha = if (dark) 0.14f else 0.32f),
                                0.4f to Color.White.copy(alpha = 0f),
                                1f to Color.White.copy(alpha = 0f),
                            )
                        )
                    )
                    .border(
                        1.dp,
                        if (flyme.flat) SolidColor(flyme.hairline)
                        else Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = if (dark) 0.48f else 0.85f),
                                Color.White.copy(alpha = if (dark) 0.16f else 0.30f),
                            )
                        ),
                        trayShape,
                    )
            )
            // 鼓点光晕（唱片背后）：真实频谱驱动，绘制层读取不重组
            if (motionEnabled && beat != null) {
                BeatGlow(
                    palette = palette, beat = beat, dark = dark,
                    modifier = Modifier.size((discSize * 1.22f).dp),
                )
            }
            // 唱片本体（旋转层：胶片纹路+中心封面；呼吸缩放走 layer 不重组）
            Box(
                Modifier.size(discSize.dp)
                    .graphicsLayer {
                        rotationZ = rotation.value % 360f
                        // 飞入转场期间停呼吸/鼓点缩放：克隆按实测
                        // bounds 飞，盘面再胀缩落点尺寸就对不上
                        val inFly = coverAlpha != null && coverAlpha.value < 1f
                        if (motionEnabled && !inFly) {
                            // 呼吸（慢正弦，拉满档 ±1.1%，装饰循环
                            // 克制档停）+ 鼓点胀缩（真实频谱，上限约
                            // +2.2%×amplitude）+ 播放/暂停形变落位
                            var scale = playSettle
                            if (phase != null && motionIntensity >= 2 && isPlaying) {
                                scale += sin((phase.value / 8f * 2 * PI).toFloat()) * 0.011f
                            }
                            val beatAmp = FlymeMotion.amplitude(motionIntensity)
                            beat?.value?.let { v ->
                                scale += (v.pulse * 0.016f + v.bass * 0.006f) * beatAmp
                            }
                            scaleX = scale; scaleY = scale
                        }
                    }
                    // 点按唱片加速（小样手法）：只认短点按，
                    // 横滑切歌词走 Pager 不受影响；连点叠加封顶
                    .pointerInput(isPlaying, motionEnabled, motionIntensity) {
                        if (!isPlaying || !motionEnabled) return@pointerInput
                        detectTapGestures {
                            discScope.launch {
                                val peak = (speedBoost.value + 1.6f *
                                    FlymeMotion.amplitude(motionIntensity)
                                        .coerceAtLeast(0.45f))
                                    .coerceAtMost(4.2f)
                                speedBoost.snapTo(peak)
                                speedBoost.animateTo(
                                    1f,
                                    tween(
                                        1600,
                                        easing = FlymeMotion.easeDecelerate,
                                    ),
                                )
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val r = size.minDimension / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    // 胶片底：主色→辅色→近白→深主色 环形扫掠渐变，
                    // 双色交融的半透明彩胶（随旋转层一起转），再叠径向光泽
                    drawCircle(
                        brush = Brush.sweepGradient(
                            colors = listOf(
                                palette.vinyl, palette.vinylSecond,
                                // 白色扫掠段旧档 0.62 像奶白塑料，现减半只留光泽
                                Color.White.copy(alpha = if (dark) 0.14f else 0.30f),
                                palette.vinylDark, palette.vinyl,
                            ),
                            center = center,
                        ),
                        radius = r, center = center,
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (dark) 0.07f else 0.16f),
                                palette.vinyl.copy(alpha = 0f),
                                palette.vinylDark.copy(alpha = 0.14f),
                            ),
                            center = center, radius = r,
                        ),
                        radius = r, center = center,
                    )
                    // 点缀色细环：外缘一圈 + 封面外一圈，小面积点缀
                    drawCircle(
                        color = palette.accent.copy(alpha = 0.30f),
                        radius = r * 0.965f, center = center,
                        style = Stroke(width = r * 0.018f),
                    )
                    drawCircle(
                        color = palette.accent.copy(alpha = 0.20f),
                        radius = r * 0.545f, center = center,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    // 同心纹路
                    var rr = r * 0.52f
                    while (rr < r * 0.985f) {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.20f),
                            radius = rr, center = center,
                            style = Stroke(width = 0.5.dp.toPx()),
                        )
                        drawCircle(
                            color = palette.vinylDark.copy(alpha = 0.13f),
                            radius = rr + 2.5f, center = center,
                            style = Stroke(width = 0.4.dp.toPx()),
                        )
                        rr += r * 0.045f
                    }
                    // 高光弧（随旋转扫过）
                    drawArc(
                        color = Color.White.copy(alpha = 0.20f),
                        startAngle = -50f, sweepAngle = 55f, useCenter = false,
                        topLeft = Offset(center.x - r * 0.86f, center.y - r * 0.86f),
                        size = androidx.compose.ui.geometry.Size(r * 1.72f, r * 1.72f),
                        style = Stroke(width = r * 0.16f, cap = StrokeCap.Round),
                    )
                    drawArc(
                        color = Color.White.copy(alpha = 0.12f),
                        startAngle = 130f, sweepAngle = 40f, useCenter = false,
                        topLeft = Offset(center.x - r * 0.86f, center.y - r * 0.86f),
                        size = androidx.compose.ui.geometry.Size(r * 1.72f, r * 1.72f),
                        style = Stroke(width = r * 0.16f, cap = StrokeCap.Round),
                    )
                }
                // 中心封面（按显示尺寸分桶请求，不解码原图）。
                // 外层 Box 承接飞入转场：实测 bounds 回报 AppRoot 作克隆落点，
                // coverAlpha 在绘制层读（克隆飞行中隐藏、落点交叉淡化）。
                val discCoverRequest = rememberSizedImageRequest(coverUrl, 720)
                Box(
                    Modifier.size((discSize * 0.52f).dp)
                        .onGloballyPositioned { coords ->
                            onCoverBounds?.invoke(
                                androidx.compose.ui.geometry.Rect(
                                    offset = coords.positionInRoot(),
                                    size = androidx.compose.ui.geometry.Size(
                                        coords.size.width.toFloat(),
                                        coords.size.height.toFloat(),
                                    ),
                                )
                            )
                        }
                        .graphicsLayer { alpha = coverAlpha?.value ?: 1f }
                        .clip(CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (discCoverRequest != null) {
                        AsyncImage(
                            discCoverRequest, null,
                            Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        Box(
                            Modifier.fillMaxSize().background(palette.vinylDark),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                trackName.take(1).ifBlank { "♪" },
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = (discSize * 0.2f).sp,
                                lineHeight = (discSize * 0.26f).sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                // 中心孔
                Box(
                    Modifier.size(14.dp).clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.9f))
                        .border(1.dp, palette.vinylDark.copy(alpha = 0.5f), CircleShape)
                )
            }
            // 动态光泽层（不随盘转）：一团辅色柔光绕盘心缓慢公转，
            // 与旋转的扫掠渐变叠出流动感；phase 在绘制层读取不重组
            if (motionEnabled && phase != null) {
                Canvas(Modifier.size(discSize.dp)) {
                    val r = size.minDimension / 2f
                    val t = phase.value
                    val angle = (t / 18f * 2 * PI).toFloat()
                    val glowCenter = Offset(
                        size.width / 2f + cos(angle) * r * 0.45f,
                        size.height / 2f + sin(angle) * r * 0.45f,
                    )
                    val glowColor = palette.vinylSecond.shiftHue(sin(angle * 0.5f) * 4f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                glowColor.copy(alpha = if (dark) 0.10f else 0.13f),
                                glowColor.copy(alpha = 0f),
                            ),
                            center = glowCenter, radius = r * 0.85f,
                        ),
                        radius = r * 0.85f, center = glowCenter,
                    )
                }
            }
            // 唱臂：右上转轴+细杆+唱头，绕转轴旋转搭/抬
            Canvas(Modifier.fillMaxSize()) {
                val pivot = Offset(size.width * 0.905f, size.height * 0.10f)
                val armLen = size.minDimension * 0.62f
                val rad = Math.toRadians((armAngle + 8f).toDouble())
                // 播放时唱头落在唱片右下边缘，暂停时抬起外移
                val head = Offset(
                    pivot.x - (sin(rad) * armLen).toFloat() - size.width * 0.035f,
                    pivot.y + (cos(rad) * armLen).toFloat(),
                )
                val bend = Offset(head.x + size.width * 0.045f, head.y - armLen * 0.16f)
                // 杆身（两段折线，金属灰）；尺寸全走 dp，高密屏不缩水
                drawLine(Color(0xFFB9BEC4), pivot, bend, strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(Color(0xFFB9BEC4), bend, head, strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(Color.White.copy(alpha = 0.65f), pivot, bend, strokeWidth = 0.7.dp.toPx(), cap = StrokeCap.Round)
                // 配重（转轴上方圆柱）
                drawRoundRect(
                    color = Color(0xFFF2F2F0),
                    topLeft = Offset(pivot.x - 10.dp.toPx(), pivot.y - size.height * 0.085f),
                    size = androidx.compose.ui.geometry.Size(20.dp.toPx(), size.height * 0.055f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                )
                // 转轴座
                drawCircle(Color(0xFFF6F6F4), radius = 11.5.dp.toPx(), center = pivot)
                drawCircle(Color(0xFFE3E5E2), radius = 11.5.dp.toPx(), center = pivot, style = Stroke(0.75.dp.toPx()))
                drawCircle(Color.White, radius = 5.dp.toPx(), center = pivot)
                // 唱头
                drawRoundRect(
                    color = Color(0xFFF6F6F4),
                    topLeft = Offset(head.x - 6.5.dp.toPx(), head.y - 10.dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(13.dp.toPx(), 20.dp.toPx()),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(5.dp.toPx(), 5.dp.toPx()),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PlayerPage(
    vm: AppViewModel,
    onClose: () -> Unit,
    /** 封面飞入转场：中心封面透明度 + 实测 bounds 回报（AppRoot 驱动）。 */
    discCoverAlpha: State<Float>? = null,
    onDiscCoverBounds: ((androidx.compose.ui.geometry.Rect?) -> Unit)? = null,
    discRotation: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>? = null,
) {
    val c = LocalFlyme.current
    val state by vm.player.state.collectAsState()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val track = state.current
    var showEq by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showComments by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var showPoster by remember { mutableStateOf(false) }
    var showWallpaper by remember { mutableStateOf(false) }
    var actionTrack by remember { mutableStateOf<com.xthlove.flymemusic.data.Track?>(null) }
    val coverUrl = state.coverUrl.ifBlank { track?.coverUrl ?: "" }
    // 共享 AppRoot 的当前曲调色盘（单一来源）：进入瞬间即封面色，
    // 不再各自从中性色起步异步取色、颜色变两次
    val palette = LocalCoverPalette.current
    val haptics = rememberFlymeHaptics()
    // settingsVer 变化时重读开关（设置页改完回来立即生效）
    val hapticOn = remember(settingsVer) { vm.store.hapticFeedback }
    // 动效强度三档（2 拉满/1 克制/0 关闭）：「动态效果」关或
    // 系统动画缩放为 0 时强度归 0，旋转/呼吸/装饰循环整体停
    val animatorScale = rememberSystemAnimatorScale()
    val motionIntensity = rememberFlymeMotionIntensity()
    val motionEnabled = motionIntensity > 0
    // 11 切歌方向：队列下标推断，封面/标题从对应侧滑入
    val trackSlide = rememberTrackSlide(
        trackKey = track?.key,
        currentIndex = state.currentIndex,
        queueSize = state.queue.size,
        intensity = motionIntensity,
    )
    // 环境光流动是装饰循环：只在拉满档跑，克制/关闭档静止
    val phase = rememberMotionPhase(
        isPlaying = state.isPlaying,
        motionEnabled = motionIntensity >= 2,
        speedScale = animatorScale,
    )
    // 封面节拍律动：开关 + 动态效果 + 系统动画缩放三重门控
    val beatEnabled = remember(settingsVer, motionEnabled) {
        motionEnabled && vm.store.beatPulse
    }
    // 22 主播放钮切换脉冲（与按压缩放叠乘）
    val playPulse = rememberPlayTogglePulse(state.isPlaying, motionIntensity)
    val beat = rememberBeatVisuals(isPlaying = state.isPlaying, enabled = beatEnabled)

    // 双页横滑：页 0 = 唱片（左，初始页），页 1 = 歌词（右）。
    val pagerState = rememberPagerState(initialPage = 0) { 2 }
    val scope = rememberCoroutineScope()
    fun goPage(page: Int) { scope.launch { pagerState.animateScrollToPage(page) } }

    @Composable
    fun TopBar(current: Int) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).flymeClickable("收起播放页", haptic = hapticOn) { onClose() },
                contentAlignment = Alignment.Center,
            ) {
                FineIcon(FineGlyph.ChevronDown, palette.deep, Modifier.size(28.dp))
            }
            Spacer(Modifier.weight(1f))
            PageDots(current = current, palette = palette, hapticOn = hapticOn) { goPage(it) }
            Spacer(Modifier.weight(1f))
            SceneTogetherPlayerButton(vm, onBeforeNavigate = onClose)
        }
    }

    @Composable
    fun TitleBlock() {
        if (track == null) return
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                track.name,
                // 标题区小步：歌名放大一档收紧字距，歌手/标签退后，层级靠字号差
                style = FlymeType.headline.copy(
                    fontSize = (FlymeType.headline.fontSize.value * 1.10f).sp,
                    lineHeight = (FlymeType.headline.fontSize.value * 1.20f).sp,
                    letterSpacing = (-0.5).sp,
                ),
                fontWeight = FontWeight.Bold, color = palette.deep,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val fav = vm.store.isFavorite(track)
            // 26 点赞爱心：真实收藏状态驱动弹跳+小爱心飘起
            if (!vm.store.guestMode) HeartBurstButton(
                active = fav,
                desc = if (fav) "取消收藏《${track.name}》" else "收藏《${track.name}》",
                intensity = motionIntensity,
                inactiveTint = palette.deepSoft,
            ) {
                vm.store.toggleFavorite(track)
                if (hapticOn) haptics.success()
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val artistId = track.artistIds.firstOrNull()
                ?.takeIf { it.isNotBlank() && it != "0" }
            Text(
                track.artistText, style = FlymeType.cardTitle,
                color = palette.deepSoft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).then(
                    // 没有歌手 id 就只是文字，不装可点
                    if (artistId != null) Modifier.flymeClickable(
                        "查看歌手 ${track.artistText}", haptic = hapticOn,
                    ) {
                        onClose(); vm.navigate(Screen.ArtistDetail(artistId, track.artistText))
                    } else Modifier,
                ),
            )
            Spacer(Modifier.width(10.dp))
            // 音质真显示：优先解码实测（codec/码率/采样率），
            // 未就绪时明确标「请求」档，不拿请求 999 冒充 SQ 无损
            // （音源回落 320k 时旧版仍显示 SQ，是假标）。
            MiniTag(
                state.actualQualityLabel.ifBlank {
                    "请求" + when (vm.store.qualityBr) {
                        999 -> "无损"; 320 -> "320k"; 192 -> "192k"; else -> "128k"
                    }
                }, palette, hapticOn, label = "切换音质",
            ) { cycleQuality(vm) }
            Spacer(Modifier.width(6.dp))
            MiniTag(track.sourceLabel, palette, hapticOn) {}
            if (track.album.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                MiniTag(track.album, palette, hapticOn) {}
            }
        }
    }

    @Composable
    fun LyricPreview() {
        // 派生切片：位置节拍只在歌词行变化时才触发本组件重组
        val line by remember(state.lyrics) {
            derivedStateOf {
                val idx = state.lyrics.indexOfLast {
                    it.timeMs <= state.positionMs
                }
                state.lyrics.getOrNull(idx)?.text
                    ?: if (state.lyrics.isEmpty()) "暂无歌词" else "···"
            }
        }
        // 换行轻推淡入，不硬切
        AnimatedContent(
            targetState = line,
            transitionSpec = {
                (fadeIn(FlymeMotion.tweenSlow(motionEnabled)) +
                    slideInVertically(FlymeMotion.tweenSlow(motionEnabled)) { it / 3 })
                    .togetherWith(fadeOut(FlymeMotion.tweenFast(motionEnabled)))
            },
            label = "lyricPreview",
            modifier = Modifier.fillMaxWidth()
                .flymeClickable("打开歌词页", haptic = hapticOn) { goPage(1) },
        ) { text ->
            Text(
                text,
                style = FlymeType.body, color = palette.deepSoft,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    fun ActionsRow() {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerIconAction(Icons.Outlined.GraphicEq, "均衡器", palette, hapticOn = hapticOn) {
                showEq = true
            }
            PlayerIconAction(Icons.Outlined.AutoAwesome, "AI 助手", palette, hapticOn = hapticOn) {
                onClose(); vm.navigate(Screen.Ai)
            }
            PlayerIconAction(Icons.Outlined.Comment, "评论", palette, hapticOn = hapticOn) {
                showComments = true
            }
            PlayerIconAction(
                Icons.Outlined.Repeat, "A-B 循环", palette,
                active = state.abA >= 0, hapticOn = hapticOn,
                label = when {
                    state.abA < 0 -> "A-B 循环，点按标记起点"
                    state.abB < 0 -> "A-B 循环，点按标记终点"
                    else -> "A-B 循环中，点按取消"
                },
            ) { vm.player.markAb() }
            PlayerIconAction(Icons.Outlined.MoreHoriz, "更多", palette, hapticOn = hapticOn) {
                showMore = true
            }
        }
    }

    @Composable
    fun ProgressBlock() {
        if (track == null) return
        var dragging by remember { mutableStateOf<Float?>(null) }
        val duration = state.durationMs.coerceAtLeast(1)
        val progress = dragging ?: (state.positionMs.toFloat() / duration)
        Box(Modifier.fillMaxWidth()) {
            ProgressBar(
                progress = progress.coerceIn(0f, 1f),
                palette = palette,
                phase = phase,
                // 已播渐变流动是装饰循环：克制档停、拉满档跑
                motionEnabled = motionIntensity >= 2 && state.isPlaying,
                onScrub = { dragging = it },
                onScrubFinished = {
                    // 松手 seek 口径不变，气泡纯展示不参与定位
                    dragging?.let { vm.player.seekTo((it * duration).toLong()) }
                    dragging = null
                },
            )
            // 24 拖进度歌词气泡：目标时间 + 该时刻真实歌词行
            // （与歌词页同一偏移口径），浮在进度条上方不占布局
            AnimatedVisibility(
                visible = dragging != null,
                enter = fadeIn(FlymeMotion.tweenFast(motionEnabled)) +
                    slideInVertically(FlymeMotion.tweenFast(motionEnabled)) { it / 2 },
                exit = fadeOut(FlymeMotion.tweenMicro(motionEnabled)),
                modifier = Modifier.align(Alignment.TopStart)
                    .offset(y = (-62).dp).zIndex(1f),
            ) {
                val frac = (dragging ?: progress).coerceIn(0f, 1f)
                val targetMs = (frac * duration).toLong()
                val lyricOffset = remember(settingsVer) { vm.store.lyricOffsetMs }
                val bubbleLine = remember(state.lyrics, targetMs, lyricOffset) {
                    val idx = state.lyrics.indexOfLast {
                        it.timeMs + lyricOffset <= targetMs
                    }
                    when {
                        state.lyrics.isEmpty() -> null
                        idx < 0 -> "前奏"
                        else -> state.lyrics[idx].text.ifBlank { "···" }
                    }
                }
                ScrubLyricBubble(
                    fraction = frac,
                    timeLabel = fmtClock(targetMs),
                    lyricLine = bubbleLine,
                    palette = palette,
                )
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Text(
                fmtClock((dragging?.times(duration))?.toLong() ?: state.positionMs),
                style = FlymeType.caption, color = palette.deepSoft,
                modifier = Modifier.weight(1f),
            )
            Text(
                fmtClock(state.durationMs),
                style = FlymeType.caption, color = palette.deepSoft,
                textAlign = TextAlign.End, modifier = Modifier.weight(1f),
            )
        }
        if (state.sleepAfterCurrent) {
            Text(
                "播完当前歌曲后停止",
                style = FlymeType.caption, color = palette.deep,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else if (state.sleepRemainMin > 0) {
            Text(
                "睡眠定时 ${state.sleepRemainMin} 分钟后暂停",
                style = FlymeType.caption, color = palette.deep,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (state.loading && state.resolveStage.isNotBlank()) {
            Text(
                state.resolveStage,
                style = FlymeType.caption, color = palette.deep,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (state.error != null) {
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    friendlyErrorMessage(state.error), style = FlymeType.caption, color = c.warn,
                    modifier = Modifier.weight(1f),
                )
                val clipboard = LocalClipboardManager.current
                Text(
                    "复制诊断", style = FlymeType.caption, color = palette.deep,
                    modifier = Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                        .background(
                            if (c.dark) Color.White.copy(alpha = 0.14f)
                            else Color.White.copy(alpha = 0.55f)
                        )
                        .flymeClickable("复制诊断信息", haptic = hapticOn) {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(
                                com.xthlove.flymemusic.data.GdApi.lastDiagnostic
                                    .ifBlank { state.error!! }))
                            vm.toast("诊断信息已复制")
                        }
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }
        }
    }

    @Composable
    fun ControlsRow() {
        if (track == null) return
        // 大小节奏：主播放 72 玻璃圆钮 > 切歌 52 > 模式/队列 42，
        // 全部细线自绘图标 + 浅色透明玻璃面，选中态取色晕染不实块
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val mode = state.playMode
            val modeActive = mode != PlayMode.SEQUENCE
            Box(contentAlignment = Alignment.BottomCenter) {
                FineGlassButton(
                    glyph = when (mode) {
                        PlayMode.SEQUENCE -> FineGlyph.Sequence
                        PlayMode.REPEAT_ALL -> FineGlyph.Repeat
                        PlayMode.REPEAT_ONE -> FineGlyph.RepeatOne
                        PlayMode.SHUFFLE -> FineGlyph.Shuffle
                    },
                    desc = "播放模式：${mode.label}，点按切换",
                    visualSize = 42, touchSize = 48, iconSize = 21,
                    active = modeActive,
                    tint = palette.deepSoft.copy(alpha = 0.8f),
                    activeTint = palette.deep,
                    wash = palette.button,
                    haptic = hapticOn,
                ) { vm.toast(vm.player.cyclePlayMode().label) }
                // 非顺序模式小圆点指示（克制，不抢图标）
                Box(
                    Modifier.padding(bottom = 1.dp).size(4.dp).clip(CircleShape)
                        .background(if (modeActive) palette.deep else Color.Transparent)
                )
            }
            FineGlassButton(
                glyph = FineGlyph.Prev, desc = "上一首",
                visualSize = 52, touchSize = 56, iconSize = 25,
                tint = palette.deep, haptic = false, pressScale = 0.95f,
            ) {
                if (hapticOn) haptics.select()
                vm.player.previous()
            }
            // 主播放钮：72dp 透明玻璃 + 取色柔和晕染，细线圆角播放形
            Box(
                Modifier.size(72.dp)
                    .graphicsLayer {
                        scaleX = playPulse.value
                        scaleY = playPulse.value
                    }
                    .flymeClickable(
                        if (state.loading) state.resolveStage.ifBlank { "正在加载" }
                        else if (state.isPlaying) "暂停《${track.name}》"
                        else "播放《${track.name}》",
                        haptic = hapticOn, pressScale = 0.96f,
                    ) { vm.player.togglePlay() }
                    // 去塑料：近纯色取色面 + 发丝边 + 轻接触影，不再强渐变反光
                    .shadow(
                        6.dp, CircleShape,
                        ambientColor = palette.button.copy(alpha = 0.18f),
                        spotColor = palette.button.copy(alpha = 0.18f),
                    )
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            if (c.dark) listOf(
                                palette.button.copy(alpha = 0.42f),
                                palette.button.copy(alpha = 0.36f),
                            ) else listOf(
                                Color.White.copy(alpha = 0.62f),
                                palette.button.copy(alpha = 0.26f),
                            )
                        )
                    )
                    .border(
                        0.5.dp,
                        Color.White.copy(alpha = if (c.dark) 0.16f else 0.50f),
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                // 22 播放/暂停/加载三态形变，不硬切图标
                PlayPauseMorphIcon(
                    isPlaying = state.isPlaying, loading = state.loading,
                    tint = palette.deep, iconSizeDp = 34,
                    intensity = motionIntensity,
                )
            }
            FineGlassButton(
                glyph = FineGlyph.Next, desc = "下一首",
                visualSize = 52, touchSize = 56, iconSize = 25,
                tint = palette.deep, haptic = false, pressScale = 0.95f,
            ) {
                if (hapticOn) haptics.select()
                vm.player.next()
            }
            FineGlassButton(
                glyph = FineGlyph.Queue,
                desc = "播放队列，共 ${state.queue.size} 首",
                visualSize = 42, touchSize = 48, iconSize = 21,
                tint = palette.deepSoft, haptic = hapticOn,
            ) { showQueue = true }
        }
    }

    @Composable
    fun DiscContent(landscape: Boolean) {
        if (landscape) {
            // 横屏：左唱片、右信息与控制（右栏可滚动，矮屏不挤压）
            Column(
                Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 28.dp)
                    .padding(top = 6.dp, bottom = 12.dp),
            ) {
                TopBar(current = 0)
                if (track == null) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("还没有播放的歌曲", style = FlymeType.bodyLarge, color = palette.deepSoft)
                    }
                } else {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        VinylDisc(
                            coverUrl = coverUrl, trackName = track.name, palette = palette,
                            isPlaying = state.isPlaying, dark = c.dark,
                            phase = if (motionIntensity >= 2) phase else null,
                            motionEnabled = motionEnabled,
                            animatorScale = animatorScale, beat = beat,
                            coverAlpha = discCoverAlpha,
                            onCoverBounds = onDiscCoverBounds,
                            sharedRotation = discRotation,
                            motionIntensity = motionIntensity,
                            // 11 切歌方向滑入 + 19 按压倾斜（不吃手势）
                            modifier = Modifier.weight(1.05f).fillMaxHeight()
                                .trackSlideIn(trackSlide, motionIntensity, 120f)
                                .coverTilt(motionIntensity),
                        )
                        Spacer(Modifier.width(28.dp))
                        Column(
                            Modifier.weight(1f).fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            // 11 标题随切歌方向滑入（幅度小于封面）
                            Box(
                                Modifier.trackSlideIn(
                                    trackSlide, motionIntensity, 72f,
                                ),
                            ) { Column { TitleBlock() } }
                            Spacer(Modifier.height(12.dp))
                            LyricPreview()
                            Spacer(Modifier.height(16.dp))
                            ActionsRow()
                            Spacer(Modifier.height(12.dp))
                            ProgressBlock()
                            Spacer(Modifier.height(10.dp))
                            ControlsRow()
                        }
                    }
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 24.dp)
                    .padding(top = 10.dp, bottom = 18.dp),
            ) {
                TopBar(current = 0)
                if (track == null) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("还没有播放的歌曲", style = FlymeType.bodyLarge, color = palette.deepSoft)
                    }
                } else {
                    Spacer(Modifier.height(14.dp))
                    VinylDisc(
                        coverUrl = coverUrl, trackName = track.name, palette = palette,
                        isPlaying = state.isPlaying, dark = c.dark,
                        phase = if (motionIntensity >= 2) phase else null,
                            motionEnabled = motionEnabled,
                        animatorScale = animatorScale, beat = beat,
                        coverAlpha = discCoverAlpha,
                        onCoverBounds = onDiscCoverBounds,
                        sharedRotation = discRotation,
                        motionIntensity = motionIntensity,
                        // 11 切歌方向滑入 + 19 按压倾斜（不吃手势）
                        modifier = Modifier.fillMaxWidth().weight(1f)
                            .trackSlideIn(trackSlide, motionIntensity, 120f)
                            .coverTilt(motionIntensity),
                    )
                    Spacer(Modifier.height(26.dp))
                    // 11 标题随切歌方向滑入（幅度小于封面）
                    Box(
                        Modifier.trackSlideIn(trackSlide, motionIntensity, 36f),
                    ) { Column { TitleBlock() } }
                    Spacer(Modifier.height(14.dp))
                    LyricPreview()
                    Spacer(Modifier.height(18.dp))
                    ActionsRow()
                    Spacer(Modifier.height(14.dp))
                    ProgressBlock()
                    Spacer(Modifier.height(14.dp))
                    ControlsRow()
                }
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().clip(androidx.compose.ui.graphics.RectangleShape)) {
        val landscape = maxWidth > maxHeight
        CoverGradientBackground(palette, phase = if (motionIntensity >= 2) phase else null)
        if (track == null) {
            DiscContent(landscape)
        } else {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                if (page == 0) {
                    DiscContent(landscape)
                } else {
                    LyricsView(
                        vm, palette, onClose = onClose,
                        // 歌词页不可见（在唱片页）时不做 30fps 位置轮询：
                        // HorizontalPager beyondViewport 会预组合歌词页，
                        // 旧版在唱片页也一直 33ms 轮询白耗电。
                        visible = pagerState.currentPage == 1,
                        landscape = landscape,
                        hapticOn = hapticOn,
                        onSelectPage = { goPage(it) },
                        beat = if (beatEnabled) beat else null,
                        phase = if (motionIntensity >= 2) phase else null,
                    ) { goPage(0) }
                }
            }
        }
    }

    if (showMore && track != null) {
        // 更多菜单重做（真机反馈 UI 割裂）：统一为「曲目头 + 分组行」，
        // 玩法入口与歌曲操作同材质同字阶，不再顶部胶囊与列表行两套语言
        ModalBottomSheet(
            onDismissRequest = { showMore = false },
            containerColor = c.surface,
        ) {
            // 可滚动 + 高度上限为屏高 85%：小屏/横屏/大字体下
            // 菜单不再溢出屏幕、底部动作够得着
            val sheetMaxH = (androidx.compose.ui.platform.LocalConfiguration
                .current.screenHeightDp * 0.85f).dp
            Column(
                Modifier.fillMaxWidth().heightIn(max = sheetMaxH)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp).padding(bottom = 32.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CoverImage(coverUrl, track.name, 48, FlymeTokens.radiusCover.value.toInt())
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            track.name, style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            track.artistText, style = FlymeType.caption,
                            color = c.ink2, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    "播放", style = FlymeType.micro, color = c.ink3,
                    modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 2.dp),
                )
                EntryRow(
                    when (state.playMode) {
                        PlayMode.SEQUENCE -> Icons.Outlined.TrendingFlat
                        PlayMode.REPEAT_ALL -> Icons.Outlined.Repeat
                        PlayMode.REPEAT_ONE -> Icons.Outlined.RepeatOne
                        PlayMode.SHUFFLE -> Icons.Outlined.Shuffle
                    },
                    "播放模式",
                    "${state.playMode.label}，点按切换",
                ) { vm.toast(vm.player.cyclePlayMode().label) }
                EntryRow(Icons.Outlined.Speed, "倍速", "${state.speed}x") {
                    cycleSpeed(vm)
                }
                EntryRow(
                    Icons.Outlined.Bedtime, "定时关闭",
                    when {
                        state.sleepAfterCurrent -> "播完当前歌曲后停止"
                        state.sleepRemainMin > 0 -> "${state.sleepRemainMin} 分钟后暂停"
                        else -> "未开启"
                    },
                ) { showMore = false; showSleep = true }
                Text(
                    "歌曲", style = FlymeType.micro, color = c.ink3,
                    modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 2.dp),
                )
                // 高频动作直接内联，少一层：收藏/专辑/歌手/下载
                // 不再先点「歌曲操作」进第二层弹层
                if (!vm.store.guestMode) {
                    val favNow = vm.store.isFavorite(track)
                    EntryRow(
                        if (favNow) Icons.Outlined.Favorite
                        else Icons.Outlined.FavoriteBorder,
                        if (favNow) "取消收藏" else "收藏",
                        track.artistText,
                    ) {
                        vm.store.toggleFavorite(track)
                        showMore = false
                    }
                }
                if (track.source == "netease" &&
                    track.albumId.isNotBlank() && track.albumId != "0"
                ) {
                    EntryRow(Icons.Outlined.Album, "查看专辑", track.album) {
                        showMore = false; onClose()
                        vm.navigate(Screen.AlbumDetail(track.albumId))
                    }
                }
                val moreArtistId = track.artistIds.firstOrNull()
                if (track.source == "netease" &&
                    !moreArtistId.isNullOrBlank() && moreArtistId != "0"
                ) {
                    EntryRow(Icons.Outlined.Person, "查看歌手", track.artistText) {
                        showMore = false; onClose()
                        vm.navigate(Screen.ArtistDetail(moreArtistId, track.artistText))
                    }
                }
                if (track.source != "local") {
                    val sheetContext = LocalContext.current
                    EntryRow(Icons.Outlined.Download, "下载到本地", "离线播放") {
                        com.xthlove.flymemusic.data.DownloadManager
                            .ensureInit(sheetContext, vm.gd)
                        vm.toast(enqueueDownloads(vm, sheetContext, listOf(track)))
                        showMore = false
                    }
                }
                EntryRow(
                    Icons.Outlined.MoreHoriz, "加入歌单 / 更多操作",
                    "加入歌单 / 队列 / 评论 / MV / 分享",
                ) {
                    showMore = false; actionTrack = track
                }
                EntryRow(
                    Icons.Outlined.Image, "生成歌词海报",
                    "选一句歌词做成图片，保存或分享",
                ) { showMore = false; showPoster = true }
                Text(
                    "玩法", style = FlymeType.micro, color = c.ink3,
                    modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 2.dp),
                )
                EntryRow(Icons.Outlined.MonitorHeart, "歌词心电图", "歌词情绪曲线") {
                    showMore = false; onClose(); vm.navigate(CreativeLyricEcg)
                }
                EntryRow(Icons.Outlined.MenuBook, "歌词手账", "把歌词做成手账页") {
                    showMore = false; onClose(); vm.navigate(CreativeLyricJournal)
                }
                EntryRow(Icons.Outlined.Wallpaper, "歌词壁纸", "当前歌词生成壁纸") {
                    showMore = false; showWallpaper = true
                }
                EntryRow(Icons.Outlined.Groups, "一起听", "和朋友同步听这首") {
                    showMore = false; onClose(); vm.navigate(SceneTogether())
                }
            }
        }
    }
    if (showPoster && track != null) {
        LyricPosterSheet(vm, track, coverUrl, palette) { showPoster = false }
    }
    if (showWallpaper) LyricWallpaperSheet(vm) { showWallpaper = false }
    if (showSleep) SleepSheet(vm) { showSleep = false }
    if (showEq) EqSheet(vm) { showEq = false }
    if (showQueue) QueueSheet(vm) { showQueue = false }
    if (showComments) CommentsSheet(vm) { showComments = false }
    actionTrack?.let { t -> TrackActionsSheet(vm, t) { actionTrack = null } }
}

/** 定时关闭面板：分钟档 + 播完当前歌曲后停止。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val state by vm.player.state.collectAsState()
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(Modifier.padding(horizontal = 8.dp).padding(bottom = 32.dp)) {
            Text(
                "定时关闭", style = FlymeType.sheetTitle,
                fontWeight = FontWeight.Bold, color = c.ink,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            EntryRow(
                Icons.Outlined.Bedtime, "播完当前歌曲后停止",
                if (state.sleepAfterCurrent) "已开启，手动切歌会自动解除" else "当前这首播完就停，不再连播",
            ) {
                vm.player.setSleepTimer(0)
                vm.player.setSleepAfterCurrent(true)
                vm.toast("将在当前歌曲播完后停止")
                onDismiss()
            }
            for (min in listOf(15, 30, 45, 60)) {
                EntryRow(
                    Icons.Outlined.Timer, "$min 分钟后暂停",
                    if (!state.sleepAfterCurrent && state.sleepRemainMin in 1..min &&
                        state.sleepRemainMin > min - 15
                    ) "计时中，还剩 ${state.sleepRemainMin} 分钟" else "",
                ) {
                    vm.player.setSleepAfterCurrent(false)
                    vm.player.setSleepTimer(min)
                    vm.toast("$min 分钟后暂停播放")
                    onDismiss()
                }
            }
            if (state.sleepAfterCurrent || state.sleepRemainMin > 0) {
                EntryRow(Icons.Outlined.Close, "关闭定时", "") {
                    vm.player.setSleepAfterCurrent(false)
                    vm.player.setSleepTimer(0)
                    vm.toast("定时关闭已关")
                    onDismiss()
                }
            }
        }
    }
}

/** 双页指示点：左点唱片页、右点歌词页，可点按切换。 */
@Composable
private fun PageDots(
    current: Int, palette: CoverPalette, hapticOn: Boolean = true,
    onSelect: (Int) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0..1) {
            Box(
                Modifier.size(28.dp).flymeClickable(
                    if (i == 0) "唱片页" else "歌词页",
                    role = Role.Tab, selected = i == current, haptic = hapticOn,
                ) { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(if (i == current) 8.dp else 6.dp)
                        .clip(CircleShape)
                        .background(
                            if (i == current) palette.deep
                            else palette.deepSoft.copy(alpha = 0.35f)
                        )
                )
            }
        }
    }
}

@Composable
private fun MiniTag(
    text: String, palette: CoverPalette, hapticOn: Boolean = true,
    label: String? = null, onClick: () -> Unit,
) {
    // 有 label = 真按钮（音质切换，胶囊底）；无 label = 纯信息文字，不装按钮
    Text(
        text, style = FlymeType.micro,
        color = if (label != null) palette.deep else palette.deepSoft,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .then(
                if (label != null) Modifier
                    .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                    .background(palette.accentSoft.copy(alpha = 0.45f))
                    .flymeClickable(label, haptic = hapticOn) { onClick() }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                else Modifier.semantics { contentDescription = text }
            )
            .widthIn(max = 110.dp),
    )
}

/**
 * 播放页功能钮：只留图标圆钮（玻璃/半透明圆底，active 墨色填充），
 * 48dp 触摸区；desc 不再显示为文字，但保留为读屏 contentDescription
 * （经 flymeClickable 的 label，label 优先于 desc）。
 */
@Composable
private fun PlayerIconAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    desc: String,
    palette: CoverPalette,
    active: Boolean = false,
    hapticOn: Boolean = true,
    label: String? = null,
    onClick: () -> Unit,
) {
    // 按钮主次：功能行 38dp 次级（触摸仍 48），控制行模式/队列 42、
    // 切歌 52、主播放 72，一眼分层
    val glyph = fineGlyphOf(icon)
    if (glyph != null) {
        FineGlassButton(
            glyph = glyph, desc = label ?: desc,
            visualSize = 38, touchSize = 48, iconSize = 19,
            active = active,
            tint = palette.deepSoft,
            activeTint = palette.deep,
            wash = palette.button,
            haptic = hapticOn,
            onClick = onClick,
        )
    } else {
        val c = LocalFlyme.current
        Box(
            Modifier.size(48.dp)
                .flymeClickable(label ?: desc, selected = active, haptic = hapticOn, pressScale = 0.92f) { onClick() },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(38.dp).clip(CircleShape)
                    .background(
                        if (active) palette.button.copy(alpha = 0.24f)
                        else Color.White.copy(alpha = if (c.dark) 0.10f else 0.45f)
                    )
                    .border(
                        0.75.dp,
                        Color.White.copy(alpha = if (c.dark) 0.18f else 0.60f),
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = if (active) palette.deep else palette.deepSoft, modifier = Modifier.size(19.dp))
            }
        }
    }
}

private fun cycleQuality(vm: AppViewModel) {
    val options = listOf(128, 192, 320, 999)
    val cur = vm.store.qualityBr
    val next = options.firstOrNull { it > cur } ?: options.first()
    // 不在此假报「已重解析」：解析还没跑完、可能回落本地或失败。
    // PlayerController 在解析完成后经 notice 发如实结果 toast
    // （在线重解析/本地文件/回落本地/保持暂停/失败）。
    vm.player.setQuality(next)
}
private fun cycleSpeed(vm: AppViewModel) {
    val options = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
    val cur = vm.player.state.value.speed
    val next = options.firstOrNull { it > cur + 0.01f } ?: options.first()
    vm.player.setSpeed(next)
}

@Composable
fun PlayerChip(
    text: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    Box(
        modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(if (active) c.selectedBrush(tint) else SolidColor(c.surface))
            .flymeClickable(text, role = Role.Tab, selected = active, enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, style = FlymeType.caption, maxLines = 1, softWrap = false,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            color = if (active) c.onInk else c.ink2,
        )
    }
}

/**
 * 逐字卡拉 OK 文本：每个字按其时间窗在「未唱色→已唱色」间
 * 平滑过渡，长词内部按字符再细分，扫光感细腻不跳格。
 */
private fun karaokeText(
    line: LyricLine, posMs: Long, lineEndMs: Long,
    played: Color, unplayed: Color,
): AnnotatedString = buildAnnotatedString {
    for (word in line.words) {
        val dur = when {
            word.durMs > 0 -> word.durMs
            lineEndMs > word.startMs -> lineEndMs - word.startMs
            else -> 400L
        }
        val chars = word.text.toList()
        if (chars.isEmpty()) continue
        val perChar = dur.toFloat() / chars.size
        for ((i, ch) in chars.withIndex()) {
            val charStart = word.startMs + perChar * i
            // 羽化扫光：提前 0.35 字开始晕染 + smoothstep 缓入缓出，
            // 字与字之间不再硬切，是一道柔光扫过去
            val raw = ((posMs - charStart) / perChar + 0.35f).coerceIn(0f, 1f)
            val t = raw * raw * (3f - 2f * raw)
            withStyle(SpanStyle(color = lerp(unplayed, played, t))) {
                append(ch.toString())
            }
        }
    }
}

/**
 * 歌词页：同款封面取色渐变，大字逐行、当前行深色、自动滚动居中。
 * 有逐字轴（YRC/增强 LRC）时当前行卡拉 OK 扫光，50ms 精细位置驱动；
 * 无逐字轴逐行高亮兜底。翻译/罗马音开关只在有数据时出现。
 */
@Composable
fun LyricsView(
    vm: AppViewModel,
    palette: CoverPalette,
    onClose: () -> Unit,
    visible: Boolean = true,
    landscape: Boolean = false,
    hapticOn: Boolean = true,
    onSelectPage: (Int) -> Unit = {},
    beat: State<BeatVisuals>? = null,
    phase: State<Float>? = null,
    onBackToDisc: () -> Unit,
) {
    val state by vm.player.state.collectAsState()
    val track = state.current
    val listState = rememberLazyListState()
    // 字号沿用已保存设置（底部字号按钮已按用户要求删除）；
    // 订阅设置版本，值变化时即时生效（暂停状态下也一样）
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val scale = remember(settingsVer) { vm.store.lyricScale }
    val motionIntensity = rememberFlymeMotionIntensity()
    // 13 歌词景深复用既有 lyricBlur 开关（设置页「歌词渐隐」）
    val lyricBlurOn = remember(settingsVer) { vm.store.lyricBlur }
    var showTrans by remember { mutableStateOf(vm.store.lyricTrans) }
    var showRoma by remember { mutableStateOf(vm.store.lyricRomaji) }
    val offsetMs = remember(settingsVer) { vm.store.lyricOffsetMs }
    // 当前行派生切片：位置节拍未跨行时不触发整页重组
    val idx by remember(state.lyrics, offsetMs) {
        derivedStateOf {
            state.lyrics.indexOfLast { it.timeMs + offsetMs <= state.positionMs }
        }
    }
    val hasTrans = remember(state.lyrics) { state.lyrics.any { it.translation.isNotBlank() } }
    val hasRoma = remember(state.lyrics) { state.lyrics.any { it.romaji.isNotBlank() } }
    val haptics = rememberFlymeHaptics()

    // 逐字高亮精细位置：播放中约 30fps 轮询真实位置（state 节拍
    // 500ms 太粗）；只在当前行 item 内读取，重组锁在那一行。
    // 门控：歌词页不可见（唱片页预组合）/App 退后台/暂停时
    // 一律不轮询——旧版不可见也 33ms 空转。回到可见立即对齐一次。
    val finePos = remember { mutableLongStateOf(state.positionMs) }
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
                resumed = event == androidx.lifecycle.Lifecycle.Event.ON_RESUME ||
                    (resumed && event != androidx.lifecycle.Lifecycle.Event.ON_PAUSE)
            }
            activity.lifecycle.addObserver(observer)
            onDispose { activity.lifecycle.removeObserver(observer) }
        }
    }
    val polling = visible && resumed && state.isPlaying
    LaunchedEffect(polling, state.current?.key) {
        finePos.longValue = vm.player.currentPositionMs()
        if (!polling) return@LaunchedEffect
        while (true) {
            finePos.longValue = vm.player.currentPositionMs()
            delay(33)
        }
    }
    LaunchedEffect(state.positionMs, state.isPlaying) {
        if (!state.isPlaying) finePos.longValue = state.positionMs
    }
    // 手动滑动不抢滚动：用户拖动期间 + 松手后 2.8 秒暂停自动跟随，
    // 之后再平滑滚回当前行；点按某行 seek 则立即恢复跟随
    var holdUntilMs by remember { mutableLongStateOf(0L) }
    val userDragging by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(userDragging) {
        if (userDragging) {
            holdUntilMs = System.currentTimeMillis() + 3500
        } else if (holdUntilMs > 0L) {
            holdUntilMs = System.currentTimeMillis() + 2800
        }
    }
    LaunchedEffect(idx, holdUntilMs, state.current?.key) {
        if (idx < 0 || state.lyrics.isEmpty()) return@LaunchedEffect
        while (true) {
            val wait = holdUntilMs - System.currentTimeMillis()
            if (wait > 0) { delay(wait.coerceAtMost(4000)); continue }
            if (userDragging) { delay(300); continue }
            break
        }
        // 当前行滚到视口约 36% 处（略高于正中，留出下文预读空间）
        val viewport = listState.layoutInfo.viewportSize.height
        val offset = if (idx <= 1 || viewport <= 0) 0 else -(viewport * 0.36f).toInt()
        val layout = listState.layoutInfo
        val visibleItem = layout.visibleItemsInfo.firstOrNull { it.index == idx }
        when {
            kotlin.math.abs(idx - listState.firstVisibleItemIndex) > 10 -> {
                // seek / 切歌大跳：直接定位，避免长距离滚过几十行
                listState.scrollToItem(idx, offset)
            }
            visibleItem != null -> {
                // 自定义缓动滚动（旧版 animateScrollToItem 无 spec 参数）：
                // 按目标行当前位置算位移，680ms FastOutSlowIn 平滑到位
                val desiredTop = if (idx <= 1) layout.beforeContentPadding
                    else (viewport * 0.36f).toInt()
                val delta = (visibleItem.offset - desiredTop).toFloat()
                if (kotlin.math.abs(delta) > 1f) {
                    listState.animateScrollBy(delta, tween(680, easing = FastOutSlowInEasing))
                }
            }
            else -> listState.animateScrollToItem(idx, offset)
        }
    }

    @Composable
    fun Header() {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    track?.name ?: "",
                    style = FlymeType.headline.copy(
                        fontSize = (FlymeType.headline.fontSize.value * 1.10f).sp,
                        lineHeight = (FlymeType.headline.fontSize.value * 1.20f).sp,
                        letterSpacing = (-0.5).sp,
                    ),
                    fontWeight = FontWeight.Bold, color = palette.deep,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    track?.artistText ?: "", style = FlymeType.bodyLarge,
                    color = palette.deepSoft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (track != null) {
                val fav = vm.store.isFavorite(track)
                // 26 点赞爱心：真实收藏状态驱动弹跳+小爱心飘起
                if (!vm.store.guestMode) HeartBurstButton(
                    active = fav,
                    desc = if (fav) "取消收藏《${track.name}》" else "收藏《${track.name}》",
                    intensity = motionIntensity,
                    inactiveTint = palette.deepSoft,
                ) {
                    vm.store.toggleFavorite(track)
                    if (hapticOn) haptics.success()
                }
            }
        }
    }

    @Composable
    fun LyricList(modifier: Modifier) {
        if (state.lyrics.isEmpty()) {
            Box(modifier, contentAlignment = Alignment.Center) {
                Text("暂无歌词", style = FlymeType.cardTitle, color = palette.deepSoft)
            }
        } else {
            LazyColumn(
                state = listState, modifier = modifier,
                // 上下留白让首/末行也能滚到跟随位置
                contentPadding = PaddingValues(top = 56.dp, bottom = 200.dp),
            ) {
                itemsIndexed(
                    state.lyrics,
                    key = { i, line -> "$i:${line.timeMs}" },
                    contentType = { _, _ -> "lyric" },
                ) { i, line ->
                    val active = i == idx
                    // 13 歌词景深：远句缩放+透明+模糊逐级退后，
                    // 当前句实而清晰突出；缩放/透明走 graphicsLayer、
                    // 模糊走 RenderEffect（API<31 自动无模糊、只剩
                    // 缩放透明），只作用可见行、不触发布局。
                    // lyricBlur 关 = 无模糊且透明度有下限（旧口径）；
                    // 强度 1 景深对比减半，0 静态 snap 到同一终态。
                    val dist = kotlin.math.abs(i - idx)
                    val (depthScale, depthAlpha, depthBlur) = lyricDepth(dist)
                    val depthFactor = if (motionIntensity == 1) 0.55f else 1f
                    val targetScale = 1f - (1f - depthScale) * depthFactor
                    val targetAlpha = (1f - (1f - depthAlpha) * depthFactor)
                        .let { if (lyricBlurOn) it else max(it, 0.55f) }
                    val targetBlur = if (lyricBlurOn) depthBlur * depthFactor else 0f
                    val depthSpec = FlymeMotion.tweenSlow<Float>(motionIntensity > 0)
                    val rowScale by animateFloatAsState(
                        targetScale, depthSpec, label = "lyricRowScale",
                    )
                    val rowAlpha by animateFloatAsState(
                        targetAlpha, depthSpec, label = "lyricRowAlpha",
                    )
                    val rowBlur by animateFloatAsState(
                        targetBlur, depthSpec, label = "lyricRowBlur",
                    )
                    Column(
                        Modifier.fillMaxWidth()
                            .graphicsLayer {
                                scaleX = rowScale; scaleY = rowScale
                                alpha = rowAlpha
                                // 远句轻微右退，景深纵深感
                                translationX = (min(dist, 3) * 5f * depthFactor).dp.toPx()
                                transformOrigin = TransformOrigin(0f, 0.5f)
                            }
                            .then(
                                if (rowBlur > 0.05f) {
Modifier.blur(rowBlur.dp)
                                } else {
                                    Modifier
                                },
                            )
                            .flymeClickable(
                                "跳到这一句：${line.text}", haptic = hapticOn,
                                pressScale = 0.99f,
                            ) {
                                holdUntilMs = 0L // seek 后立即恢复自动跟随
                                // 与高亮判定同一口径带上歌词偏移，
                                // 否则偏移非零时点哪句跳不到哪句
                                vm.player.seekTo(
                                    (line.timeMs + offsetMs).coerceAtLeast(0),
                                )
                            }
                            .semantics {
                                if (active) stateDescription = "正在唱这一句"
                            }
                            .padding(vertical = 11.dp),
                    ) {
                        if (active && line.words.isNotEmpty()) {
                            // 逐字扫光：读精细位置（仅本行重组）
                            val pos = finePos.longValue - offsetMs
                            val lineEnd = state.lyrics.getOrNull(i + 1)?.timeMs
                                ?: (line.words.last().startMs + max(line.words.last().durMs, 400L))
                            Text(
                                karaokeText(
                                    line, pos, lineEnd,
                                    played = palette.deep,
                                    unplayed = palette.deepSoft.copy(alpha = 0.40f),
                                ),
                                fontSize = (23 * scale).sp,
                                lineHeight = (33 * scale).sp,
                                fontWeight = FontWeight.Bold,
                            )
                        } else {
                            // 字号固定、靠缩放区分当前行，避免换行时布局跳变
                            Text(
                                line.text.ifBlank { "···" },
                                fontSize = (23 * scale).sp,
                                lineHeight = (33 * scale).sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                                color = if (active) palette.deep else palette.deepSoft,
                            )
                        }
                        if (showRoma && line.romaji.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                line.romaji, style = FlymeType.label,
                                color = palette.deepSoft.copy(alpha = 0.75f),
                            )
                        }
                        if (showTrans && line.translation.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                line.translation, style = FlymeType.body,
                                color = palette.deepSoft.copy(alpha = 0.8f),
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun BottomBar() {
        // 底部只留必要控制：翻译/罗马音（有数据才出现）+ 播放。
        // 字号增减与唱片按钮已删，回唱片页靠右滑/顶部指示点。
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (hasTrans) {
                PlayerIconAction(
                    Icons.Outlined.Translate, "翻译", palette,
                    active = showTrans, hapticOn = hapticOn,
                    label = if (showTrans) "隐藏歌词翻译" else "显示歌词翻译",
                ) {
                    showTrans = !showTrans; vm.store.lyricTrans = showTrans
                }
            }
            if (hasRoma) {
                Spacer(Modifier.width(10.dp))
                PlayerIconAction(
                    Icons.Outlined.Abc, "罗马音", palette,
                    active = showRoma, hapticOn = hapticOn,
                    label = if (showRoma) "隐藏罗马音" else "显示罗马音",
                ) {
                    showRoma = !showRoma; vm.store.lyricRomaji = showRoma
                }
            }
            Spacer(Modifier.weight(1f))
            // 歌词弹幕快速开关（第三批A，速度/透明度在设置页调）
            DanmakuToggleButton(vm, palette, hapticOn = hapticOn)
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier.size(64.dp)
                    .flymeClickable(
                        if (state.loading) state.resolveStage.ifBlank { "正在加载" }
                        else if (state.isPlaying) "暂停" else "播放",
                        haptic = hapticOn, pressScale = 0.94f,
                    ) { vm.player.togglePlay() }
                    .shadow(
                        14.dp, CircleShape,
                        ambientColor = palette.button.copy(alpha = 0.26f),
                        spotColor = palette.button.copy(alpha = 0.26f),
                    )
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            // 深色底（bgBottom 暗）改取色晕染面，浅色底白玻璃面
                            if (palette.bgBottom.red + palette.bgBottom.green + palette.bgBottom.blue < 1.5f)
                                listOf(
                                    palette.button.copy(alpha = 0.42f),
                                    palette.button.copy(alpha = 0.26f),
                                )
                            else listOf(
                                Color.White.copy(alpha = 0.66f),
                                palette.button.copy(alpha = 0.20f),
                            )
                        )
                    )
                    .border(0.75.dp, Color.White.copy(alpha = 0.45f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                // 22 播放/暂停/加载三态形变
                PlayPauseMorphIcon(
                    isPlaying = state.isPlaying, loading = state.loading,
                    tint = palette.deep, iconSizeDp = 28,
                    intensity = motionIntensity,
                )
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 28.dp)
            .padding(top = 10.dp, bottom = 18.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).flymeClickable("收起播放页", haptic = hapticOn) { onClose() },
                contentAlignment = Alignment.Center,
            ) {
                FineIcon(FineGlyph.ChevronDown, palette.deep, Modifier.size(28.dp))
            }
            Spacer(Modifier.weight(1f))
            PageDots(current = 1, palette = palette, hapticOn = hapticOn) { onSelectPage(it) }
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(44.dp))
        }
        if (landscape) {
            // 横屏：左栏歌名/歌手，右栏歌词滚动，底部功能行
            Spacer(Modifier.height(8.dp))
            Row(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.width(230.dp).fillMaxHeight()) {
                    Header()
                }
                Spacer(Modifier.width(24.dp))
                LyricList(Modifier.weight(1f).fillMaxHeight())
            }
            Spacer(Modifier.height(10.dp))
            BottomBar()
        } else {
            Spacer(Modifier.height(18.dp))
            Header()
            Spacer(Modifier.height(20.dp))
            LyricList(Modifier.weight(1f).fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            BottomBar()
        }
    }
    // 歌词弹幕覆盖带：只占歌词区上部（当前行在视口约 36% 处，
    // 覆盖带底边在其上方），整层不吃触摸，不遮挡底部播放控制；
    // 横屏时只压右栏歌词区上方，不盖左栏歌名。开关关时不绘制。
    // 竖屏顶距必须带状态栏 inset 再加顶栏 44 + 间距 18 + 歌名/
    // 歌手约 64 + 间距 20：旧值固定 146dp 没算状态栏，第一轨
    // 胶囊正压在歌手名上（真机截图）。带高 124dp = 两轨，
    // 高密度第三轨在竖屏自动收起，保持清爽不侵入当前行。
    // 大字体下歌名/歌手行高随 fontScale 长高，覆盖带顶距与带高
    // 同步缩放（封顶 1.5 倍防侵入当前行核心区），第一轨不再
    // 压在歌手名上；不可见（唱片页/退后台）停运行
    val danmakuFontScale = LocalDensity.current.fontScale
        .coerceIn(1f, 1.5f)
    LyricDanmakuOverlay(
        vm, palette,
        if (landscape) {
            Modifier.align(Alignment.TopStart)
                .fillMaxWidth()
                .padding(
                    start = 282.dp, end = 28.dp,
                    top = (56f * danmakuFontScale).dp,
                )
                .height((112f * danmakuFontScale).dp)
        } else {
            Modifier.align(Alignment.TopStart)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(top = (160f * danmakuFontScale).dp)
                .height((124f * danmakuFontScale).dp)
        },
        active = visible && resumed,
    )
    }
}

/**
 * 均衡器面板：系统五段真实频段 + 预设（流行/摇滚/古典/爵士/人声/
 * 低音增强，真实 dB 值）+ 响度均衡开关。手动拖滑杆后预设变「自定义」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val eq = remember { vm.player.equalizer() }
    var enabled by remember { mutableStateOf(vm.store.eqEnabled) }
    var preset by remember { mutableStateOf(vm.store.eqPreset) }
    var loudness by remember { mutableStateOf(vm.store.loudnessNorm) }
    var bandLevels by remember {
        mutableStateOf(
            if (eq != null) (0 until eq.numberOfBands).map {
                eq.getBandLevel(it.toShort()).toFloat()
            } else vm.store.eqBands.map { it.toFloat() }
        )
    }
    fun refreshBands() {
        val e = vm.player.equalizer()
        bandLevels = if (e != null) (0 until e.numberOfBands).map {
            e.getBandLevel(it.toShort()).toFloat()
        } else vm.store.eqBands.map { it.toFloat() }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(
            Modifier.padding(horizontal = 24.dp).padding(bottom = 36.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("均衡器", style = FlymeType.sheetTitle, fontWeight = FontWeight.Bold, color = c.ink)
                    Text("系统五段均衡，实时生效", style = FlymeType.caption, color = c.ink2)
                }
                FlymeSwitch(
                    checked = enabled,
                    onCheckedChange = { enabled = it; vm.player.setEqEnabled(it) },
                    desc = "均衡器开关",
                )
            }
            Spacer(Modifier.height(14.dp))
            // 预设 chips（点选即应用真实频段值并自动开启均衡器）
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (p in EQ_PRESETS) {
                    PlayerChip(p.label, active = preset == p.id) {
                        vm.player.applyEqPreset(p)
                        preset = p.id; enabled = p.id != "flat"
                        refreshBands()
                    }
                }
                if (preset == "custom") {
                    PlayerChip("自定义", active = true, enabled = false) {}
                }
            }
            Spacer(Modifier.height(12.dp))
            // 28 均衡器频谱山丘：真实频段值平滑形变；山丘可直接拖
            // （横选频段/纵定增益），与下方滑杆同一状态同一落盘口径
            val motionIntensity = rememberFlymeMotionIntensity()
            val hillRange = (eq?.bandLevelRange?.getOrNull(1)?.toFloat()
                ?.takeIf { it > 0f } ?: 600f).coerceAtMost(600f)
            EqHill(
                levelsMb = bandLevels,
                rangeMb = hillRange,
                lineColor = c.emerald,
                gridColor = c.ink3,
                intensity = motionIntensity,
                modifier = Modifier.fillMaxWidth().height(104.dp),
                contentDescription = "均衡器频段曲线，可拖动调整各频段增益",
                onDragBand = if (eq == null) null else { band, level ->
                    bandLevels = bandLevels.toMutableList()
                        .also { if (band in it.indices) it[band] = level }
                },
                onDragFinished = if (eq == null) null else { band ->
                    bandLevels.getOrNull(band)?.let { level ->
                        vm.player.setEqBand(band, level.toInt())
                        preset = "custom"
                    }
                },
            )
            Spacer(Modifier.height(10.dp))
            if (eq == null) {
                Text(
                    "当前设备不支持系统均衡器，或播放服务尚未启动。预设已保存，先播放一首歌再打开即可生效。",
                    style = FlymeType.label, color = c.ink2,
                )
            } else {
                val range = eq.bandLevelRange
                for (band in 0 until eq.numberOfBands) {
                    val level = bandLevels.getOrElse(band) { 0f }
                    val freq = eq.getCenterFreq(band.toShort()) / 1000
                    val freqLabel = if (freq >= 1000) "${freq / 1000}kHz" else "${freq}Hz"
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            freqLabel,
                            style = FlymeType.caption, color = c.ink2,
                            modifier = Modifier.width(56.dp),
                        )
                        Slider(
                            value = level,
                            onValueChange = { v ->
                                bandLevels = bandLevels.toMutableList()
                                    .also { it[band] = v }
                            },
                            onValueChangeFinished = {
                                vm.player.setEqBand(band, level.toInt())
                                preset = "custom"
                            },
                            valueRange = maxOf(range[0].toFloat(), -600f)..
                                minOf(range[1].toFloat(), 600f),
                            colors = SliderDefaults.colors(
                                thumbColor = c.ink, activeTrackColor = c.ink,
                                inactiveTrackColor = c.hairline,
                            ),
                            modifier = Modifier.weight(1f)
                                .a11ySlider("$freqLabel 频段增益", "${level.toInt() / 100} 分贝"),
                        )
                        Text(
                            "${level.toInt() / 100}dB", style = FlymeType.caption,
                            color = c.ink2,
                            modifier = Modifier.width(48.dp), textAlign = TextAlign.End,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            // 响度均衡：实测 RMS 拉平（算法说明见 PlayerController）
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "响度均衡", style = FlymeType.bodyLarge,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        "实测每首歌的响度后自动增益拉平，忽大忽小更少；" +
                            "测过的歌下次开播即生效，新歌约 6 秒后拉平",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                FlymeSwitch(
                    checked = loudness,
                    onCheckedChange = {
                        loudness = it; vm.player.setLoudnessNorm(it)
                    },
                    desc = "响度均衡开关",
                )
            }
            Spacer(Modifier.height(20.dp))
            // 人声增强/伴奏削弱 + 环境音效（与设置页共用控件）
            VocalAmbientControls(vm)
        }
    }
}

/**
 * 播放页评论弹窗：近全屏展开（不再只露一点点），热门 + 最新
 * 完整显示，复用评论页的边框卡片（楼层/点赞数/头像/时间齐全），
 * 热门可展开全部、最新分页加载更多。数据走 ContentApi（与评论
 * 页同一接口），不再用只有昵称+正文的旧 hotComments。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommentsSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val motionIntensity = rememberFlymeMotionIntensity()
    // 评论本机喜欢状态上提保存：列表滚动回收不丢，关弹窗即清
    val likedComments = remember {
        androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    }
    val state by vm.player.state.collectAsState()
    val track = state.current
    var hot by remember { mutableStateOf<List<ContentApi.SongComment>>(emptyList()) }
    var latest by remember { mutableStateOf<List<ContentApi.SongComment>>(emptyList()) }
    var total by remember { mutableLongStateOf(0L) }
    var loading by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var hotExpanded by remember { mutableStateOf(false) }
    var noMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun load() {
        val t = track ?: return
        if (t.source != "netease") {
            loading = false
            error = "评论仅网易云歌曲可用，这首歌的来源暂时没有评论区"
            return
        }
        loading = true; error = null; noMore = false; hotExpanded = false
        scope.launch {
            try {
                val page = ContentApi.comments(t.id, offset = 0, limit = 20)
                hot = page.hot; latest = page.latest; total = page.total
                noMore = page.latest.size < 20 ||
                    (page.total > 0 && page.latest.size >= page.total)
            } catch (e: Exception) {
                error = e.message ?: "评论加载失败"
            }
            loading = false
        }
    }
    LaunchedEffect(track?.key) { load() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.air,
    ) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.92f)
                .padding(horizontal = 16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "歌曲评论", style = FlymeType.sheetTitle,
                        fontWeight = FontWeight.Bold, color = c.ink,
                    )
                    Text(
                        buildString {
                            append(track?.name ?: "")
                            if (track != null && track.artistText.isNotBlank()) {
                                append(" · ${track.artistText}")
                            }
                            if (total > 0) append(" · 共 ${formatCount(total)} 条")
                        },
                        style = FlymeType.caption, color = c.ink2,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        Icons.Outlined.Close, "关闭评论",
                        tint = c.ink2, modifier = Modifier.size(22.dp),
                    )
                }
            }
            when {
                loading -> LoadingCard("正在加载评论…")
                error != null -> EmptyCard(
                    "评论没加载出来", friendlyErrorMessage(error), "重试",
                ) { load() }
                hot.isEmpty() && latest.isEmpty() -> EmptyCard(
                    "还没有评论", "这首歌在网易云暂时没有评论。",
                )
                else -> LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
                ) {
                    if (hot.isNotEmpty()) {
                        item {
                            Text(
                                "热门评论 · ${hot.size} 条",
                                style = FlymeType.section,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                modifier = Modifier.padding(vertical = 10.dp),
                            )
                        }
                        val shownHot = if (hotExpanded) hot else hot.take(5)
                        itemsIndexed(shownHot) { index, comment ->
                            CommentCard(comment, floorLabel = "热门 #${index + 1}")
                            // 26 评论点赞爱心（真实点赞数为基数）
                            Row(
                                Modifier.fillMaxWidth()
                                    .padding(bottom = 10.dp),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                val likeKey = "hot:${comment.nickname}:" +
                                    "${comment.timeMs}:${comment.content.hashCode()}"
                                CommentHeartLike(
                                    liked = likedComments[likeKey] == true,
                                    likedCount = comment.likedCount,
                                    intensity = motionIntensity,
                                ) {
                                    likedComments[likeKey] =
                                        likedComments[likeKey] != true
                                }
                            }
                        }
                        if (hot.size > 5) {
                            item {
                                CommentMoreButton(
                                    if (hotExpanded) "收起热门评论"
                                    else "展开全部热门评论（共 ${hot.size} 条）",
                                ) { hotExpanded = !hotExpanded }
                            }
                        }
                    }
                    if (latest.isNotEmpty()) {
                        item {
                            Text(
                                "最新评论",
                                style = FlymeType.section,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                modifier = Modifier.padding(vertical = 10.dp),
                            )
                        }
                        itemsIndexed(latest) { index, comment ->
                            CommentCard(comment, floorLabel = "#${index + 1}")
                            // 26 评论点赞爱心（真实点赞数为基数）
                            Row(
                                Modifier.fillMaxWidth()
                                    .padding(bottom = 10.dp),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                val likeKey = "latest:${comment.nickname}:" +
                                    "${comment.timeMs}:${comment.content.hashCode()}"
                                CommentHeartLike(
                                    liked = likedComments[likeKey] == true,
                                    likedCount = comment.likedCount,
                                    intensity = motionIntensity,
                                ) {
                                    likedComments[likeKey] =
                                        likedComments[likeKey] != true
                                }
                            }
                        }
                        item {
                            if (noMore) {
                                Text(
                                    "已显示全部评论",
                                    style = FlymeType.caption, color = c.ink3,
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(vertical = 14.dp),
                                    textAlign = TextAlign.Center,
                                )
                            } else {
                                CommentMoreButton(
                                    if (loadingMore) "加载中…" else "加载更多评论",
                                    enabled = !loadingMore,
                                ) {
                                    val t = track
                                    if (!loadingMore && t != null) {
                                        loadingMore = true
                                        scope.launch {
                                            try {
                                                val page = ContentApi.comments(
                                                    t.id,
                                                    offset = latest.size,
                                                    limit = 20,
                                                )
                                                latest = latest + page.latest
                                                if (page.latest.size < 20) {
                                                    noMore = true
                                                }
                                                if (page.latest.isEmpty()) {
                                                    vm.toast("没有更多评论了")
                                                }
                                            } catch (e: Exception) {
                                                vm.toast(
                                                    "加载失败：" +
                                                        (e.message ?: "网络异常"),
                                                )
                                            }
                                            loadingMore = false
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (track != null && track.source == "netease") {
                        item {
                            CommentMoreButton("在评论页打开") {
                                onDismiss()
                                vm.navigate(ContentComments(track))
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun fmtClock(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0)) / 1000
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}

/**
 * 自绘进度条：轨道 4dp、14dp 圆 thumb，点按/拖动均可定位。
 * 已播段是取色渐变（主色→点缀→主色），播放且动态效果开时
 * 渐变缓慢流动（镜像平铺平移），暂停/减少动态时静止。
 * 带读屏进度语义与 setProgress 动作。
 */
@Composable
private fun ProgressBar(
    progress: Float,
    palette: CoverPalette,
    phase: State<Float>? = null,
    motionEnabled: Boolean = false,
    onScrub: (Float) -> Unit,
    onScrubFinished: () -> Unit,
) {
    val c = LocalFlyme.current
    val density = LocalDensity.current
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(28.dp)
            .semantics {
                contentDescription = "播放进度"
                progressBarRangeInfo = ProgressBarRangeInfo(
                    progress.coerceIn(0f, 1f), 0f..1f,
                )
                setProgress { target ->
                    onScrub(target.coerceIn(0f, 1f))
                    onScrubFinished()
                    true
                }
            }
            .pointerInputScrub(onScrub, onScrubFinished),
        contentAlignment = Alignment.CenterStart,
    ) {
        val trackW = maxWidth
        val widthPx = with(density) { trackW.toPx() }.coerceAtLeast(1f)
        // 渐变流动：读运动时钟（仅本组件按约 30fps 重组）
        val t = if (motionEnabled) phase?.value ?: 0f else 0f
        val shift = ((t * 0.045f) % 1f) * widthPx * 2f
        val activeBrush = Brush.horizontalGradient(
            colors = listOf(palette.deep, palette.accent, palette.deep),
            startX = shift - widthPx,
            endX = shift + widthPx,
            tileMode = TileMode.Mirror,
        )
        Box(
            Modifier.fillMaxWidth().height(3.5.dp)
                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                .background(
                    if (c.dark) palette.deepSoft.copy(alpha = 0.35f)
                    else palette.deep.copy(alpha = 0.16f)
                ),
        )
        Box(
            Modifier.width(trackW * progress.coerceIn(0f, 1f)).height(3.5.dp)
                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                .background(activeBrush),
        )
        Box(
            Modifier.offset(x = (trackW - 13.dp) * progress.coerceIn(0f, 1f))
                .size(13.dp).clip(CircleShape).background(palette.accent)
                .border(2.dp, Color.White.copy(alpha = 0.85f), CircleShape),
        )
    }
}

@Composable
private fun Modifier.pointerInputScrub(
    onScrub: (Float) -> Unit,
    onScrubFinished: () -> Unit,
): Modifier {
    var widthPx by remember { mutableFloatStateOf(1f) }
    return this
        .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
        .pointerInput(onScrub, onScrubFinished) {
            detectTapGestures { offset ->
                onScrub((offset.x / widthPx).coerceIn(0f, 1f))
                onScrubFinished()
            }
        }
        .pointerInput(onScrub, onScrubFinished) {
            detectDragGestures(
                onDragEnd = { onScrubFinished() },
                onDragCancel = { onScrubFinished() },
            ) { change, _ ->
                change.consume()
                onScrub((change.position.x / widthPx).coerceIn(0f, 1f))
            }
        }
}
