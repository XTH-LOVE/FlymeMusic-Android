package com.xthlove.flymemusic.ui

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

/**
 * 系统动画时长倍率（开发者选项/减少动态）。0 = 动画关闭，
 * 启动封面直接跳过进主页；0.5 等倍率等比缩短编排，不拖沓。
 */
@Composable
fun rememberAnimatorScale(): Float {
    val context = LocalContext.current
    return remember {
        try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
            )
        } catch (_: Exception) { 1f }
    }
}

/**
 * 启动入场：新图标的磨砂玻璃唱片在空气底上「落针」。
 *
 * 编排（总时长约 1.7s，点按任意处跳过，主页在下层同步组合不拖冷启动）：
 *  0.00s  mesh 光晕浮现并缓慢流动，翡翠光晕在唱片后呼吸
 *  0.00s  唱片缩放落入（带一点过冲）+ 声波环向外扩散消散
 *  0.00s  唱片由 -110° 减速旋转、最终音符正立落定（像唱机转速稳定）
 *  0.38s  Flyme Music 字样上浮淡入，字距收拢
 *  0.56s  音源副行淡入；0.62s 声波条逐根升起并律动
 *  1.70s  整体淡出进主页（退出动画在 AppRoot）
 *
 * 浅/深色同语言：亮色磨砂白盘+墨标，深色烟熏玻璃盘+白标；
 * OLED 纯黑底不画光晕。系统动画关闭时 AppRoot 不展示本封面。
 */
@Composable
fun SplashCover(onDone: () -> Unit) {
    val c = LocalFlyme.current
    val animatorScale = rememberAnimatorScale()
    // 倍率封顶 1：系统调慢动画也不把启动拖长
    val f = animatorScale.coerceIn(0.1f, 1f)
    fun ms(v: Int) = (v * f).toInt().coerceAtLeast(1)

    var entered by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    fun finish() {
        if (!finished) { finished = true; onDone() }
    }
    LaunchedEffect(Unit) {
        entered = true
        delay(ms(1700).toLong())
        finish()
    }

    // 唱片落入：缩放带过冲
    val discScale = remember { Animatable(0.72f) }
    LaunchedEffect(Unit) {
        discScale.animateTo(
            1f,
            keyframes {
                durationMillis = ms(820)
                0.72f at 0
                1.035f at ms(600)
                1f at ms(820)
            },
        )
    }
    // 唱片旋转落定：-110° 减速到正立
    val discRotation by animateFloatAsState(
        targetValue = if (entered) 0f else -110f,
        animationSpec = tween(ms(1450), easing = CubicBezierEasing(0.12f, 0.8f, 0.18f, 1f)),
        label = "splashDiscRotation",
    )
    val discAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(ms(420)),
        label = "splashDiscAlpha",
    )
    // 光晕/背景浮现
    val glowAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(ms(750), easing = FastOutSlowInEasing),
        label = "splashGlowAlpha",
    )
    // 声波环扩散（两道错峰，一次性）
    val ring1 = remember { Animatable(0f) }
    val ring2 = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        ring1.animateTo(1f, tween(ms(1150), easing = FastOutSlowInEasing))
    }
    LaunchedEffect(Unit) {
        delay(ms(300).toLong())
        ring2.animateTo(1f, tween(ms(1150), easing = FastOutSlowInEasing))
    }
    // 字样上浮 + 字距收拢
    val wordAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(ms(650), delayMillis = ms(380)),
        label = "splashWordAlpha",
    )
    val wordRise by animateFloatAsState(
        targetValue = if (entered) 0f else 24f,
        animationSpec = tween(ms(800), delayMillis = ms(380), easing = FastOutSlowInEasing),
        label = "splashWordRise",
    )
    val wordSpacing by animateFloatAsState(
        targetValue = if (entered) 0.5f else 7f,
        animationSpec = tween(ms(900), delayMillis = ms(380), easing = FastOutSlowInEasing),
        label = "splashWordSpacing",
    )
    val subAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(ms(600), delayMillis = ms(560)),
        label = "splashSubAlpha",
    )
    val waveIn by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(ms(700), delayMillis = ms(620), easing = FastOutSlowInEasing),
        label = "splashWaveIn",
    )
    // 持续律动相位：光晕呼吸/流动 + 声波条
    val loop = rememberInfiniteTransition(label = "splashLoop")
    val phase by loop.animateFloat(
        initialValue = 0f, targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(ms(1600), easing = LinearEasing)),
        label = "splashPhase",
    )

    val oled = c.dark && c.air == Color(0xFF000000)
    Box(
        Modifier.fillMaxSize()
            .background(c.air)
            .semantics { contentDescription = "Flyme Music 启动中，点按跳过" }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { finish() },
        contentAlignment = Alignment.Center,
    ) {
        // 空气底 mesh 光晕：浮现 + 缓慢流动
        if (!oled) Canvas(Modifier.fillMaxSize()) {
            val blobs = if (c.dark) listOf(
                Color(0xFF1B2733), Color(0xFF2A2520), Color(0xFF16261F),
            ) else listOf(
                Color(0xFFD8E8DC), Color(0xFFF1EEEA), Color(0xFFDCE7F2),
            )
            val drift = sin(phase * 0.5f) * size.width * 0.02f
            val spots = listOf(
                Offset(size.width * 0.88f + drift, size.height * 0.10f) to size.width * 0.78f,
                Offset(size.width * 0.08f - drift, size.height * 0.42f) to size.width * 0.66f,
                Offset(size.width * 0.14f + drift, size.height * 0.94f) to size.width * 0.8f,
            )
            spots.forEachIndexed { i, (center, radius) ->
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            blobs[i].copy(alpha = 0.75f * glowAlpha),
                            blobs[i].copy(alpha = 0f),
                        ),
                        center = center, radius = radius,
                    ),
                    radius = radius, center = center,
                )
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // 唱片舞台：光晕 + 声波环 + 玻璃唱片（与图标同几何，108 坐标系）
            Box(Modifier.size(248.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val discR = size.minDimension * 0.435f
                    // 翡翠光晕呼吸
                    if (!oled) {
                        val haloR = discR * (1.55f + 0.06f * sin(phase))
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    Color(0xFF2FBF8F).copy(
                                        alpha = (if (c.dark) 0.20f else 0.16f) * glowAlpha,
                                    ),
                                    Color(0xFF2FBF8F).copy(alpha = 0f),
                                ),
                                center = center, radius = haloR,
                            ),
                            radius = haloR, center = center,
                        )
                    }
                    // 声波环扩散消散
                    listOf(ring1.value, ring2.value).forEach { p ->
                        if (p > 0f && p < 1f) {
                            drawCircle(
                                Color(0xFF2FBF8F).copy(alpha = 0.30f * (1f - p)),
                                radius = discR * (1.04f + 0.42f * p),
                                center = center,
                                style = Stroke(width = 1.6f),
                            )
                        }
                    }
                }
                Canvas(
                    Modifier.size(216.dp).graphicsLayer {
                        scaleX = discScale.value; scaleY = discScale.value
                        alpha = discAlpha
                    },
                ) {
                    val u = size.minDimension / 108f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    fun pt(x: Float, y: Float) =
                        Offset(center.x + (x - 54f) * u, center.y + (y - 54f) * u)
                    // 柔影（不随盘旋转）
                    drawCircle(
                        Color(0xFF111114).copy(alpha = if (c.dark) 0.45f else 0.13f),
                        radius = 29.8f * u, center = pt(54f, 56.6f),
                    )
                    rotate(discRotation, center) {
                        // 磨砂玻璃盘面（深色为烟熏玻璃）
                        drawCircle(
                            brush = Brush.verticalGradient(
                                if (c.dark) listOf(Color(0xFF3D3D46), Color(0xFF232329))
                                else listOf(Color.White, Color(0xFFD9E5E6)),
                                startY = pt(54f, 24.5f).y, endY = pt(54f, 83.5f).y,
                            ),
                            radius = 29.5f * u, center = center,
                        )
                        // 盘沿 + 盘纹
                        drawCircle(
                            if (c.dark) Color.White.copy(alpha = 0.18f)
                            else Color(0xFF111114).copy(alpha = 0.16f),
                            radius = 29.5f * u, center = center,
                            style = Stroke(width = 0.8f * u),
                        )
                        drawCircle(
                            if (c.dark) Color.White.copy(alpha = 0.10f)
                            else Color(0xFF111114).copy(alpha = 0.13f),
                            radius = 23.6f * u, center = center,
                            style = Stroke(width = 0.55f * u),
                        )
                        // 翡翠声波弧（随盘旋转落定）
                        drawArc(
                            Color(0xFF0E9A66),
                            startAngle = -52f, sweepAngle = 80f, useCenter = false,
                            topLeft = pt(54f - 22.1f, 54f - 22.1f),
                            size = Size(44.2f * u, 44.2f * u),
                            style = Stroke(width = 2.3f * u, cap = StrokeCap.Round),
                        )
                        // 盘标（亮墨/深白）+ 音符
                        drawCircle(
                            brush = Brush.verticalGradient(
                                if (c.dark) listOf(Color.White, Color(0xFFD9D9E0))
                                else listOf(Color(0xFF383842), Color(0xFF0F0F13)),
                                startY = pt(54f, 41.4f).y, endY = pt(54f, 66.6f).y,
                            ),
                            radius = 12.6f * u, center = center,
                        )
                        val noteColor = if (c.dark) Color(0xFF111114) else Color.White
                        rotate(-18f, pt(50f, 59.8f)) {
                            drawOval(
                                noteColor,
                                topLeft = pt(45.3f, 56.2f),
                                size = Size(9.4f * u, 7.2f * u),
                            )
                        }
                        drawRect(
                            noteColor,
                            topLeft = pt(54.2f, 43.4f),
                            size = Size(2.6f * u, 17.3f * u),
                        )
                        val flag = Path().apply {
                            moveTo(pt(56.8f, 43.4f).x, pt(56.8f, 43.4f).y)
                            cubicTo(
                                pt(59.5f, 44.2f).x, pt(59.5f, 44.2f).y,
                                pt(61.4f, 45.2f).x, pt(61.4f, 45.2f).y,
                                pt(62.1f, 45.6f).x, pt(62.1f, 45.6f).y,
                            )
                            cubicTo(
                                pt(61.9f, 47.8f).x, pt(61.9f, 47.8f).y,
                                pt(61.8f, 49.6f).x, pt(61.8f, 49.6f).y,
                                pt(61.7f, 50.8f).x, pt(61.7f, 50.8f).y,
                            )
                            cubicTo(
                                pt(60.2f, 49.6f).x, pt(60.2f, 49.6f).y,
                                pt(58.4f, 48.7f).x, pt(58.4f, 48.7f).y,
                                pt(56.8f, 48.2f).x, pt(56.8f, 48.2f).y,
                            )
                            close()
                        }
                        drawPath(flag, noteColor)
                    }
                    // 受光弧固定在左上（光源不动，盘在转）
                    drawArc(
                        Color.White.copy(alpha = if (c.dark) 0.35f else 0.85f),
                        startAngle = 155f, sweepAngle = 145f, useCenter = false,
                        topLeft = pt(54f - 28.8f, 54f - 28.8f),
                        size = Size(57.6f * u, 57.6f * u),
                        style = Stroke(width = 1.5f * u, cap = StrokeCap.Round),
                    )
                }
            }

            Spacer(Modifier.height(30.dp))
            Text(
                "Flyme Music",
                style = TextStyle(
                    fontSize = 34.sp, lineHeight = 42.sp,
                    fontWeight = FontWeight.Bold, color = c.ink,
                    letterSpacing = wordSpacing.sp,
                ),
                modifier = Modifier.graphicsLayer {
                    alpha = wordAlpha; translationY = wordRise
                },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "网易云 · QQ · Joox · 本地",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                modifier = Modifier.graphicsLayer { alpha = subAlpha },
            )
            Spacer(Modifier.height(30.dp))
            // 声波律动条：中央翡翠、向两侧收进墨色
            Row(
                Modifier.height(30.dp).graphicsLayer { alpha = waveIn },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(11) { i ->
                    val dist = kotlin.math.abs(i - 5) / 5f
                    val envelope = (waveIn * 1.4f - dist * 0.4f).coerceIn(0f, 1f)
                    val h = (7f + 21f * (0.5f + 0.5f * sin(phase * 1.6f + i * 0.62f)) *
                        (1f - dist * 0.45f)) * envelope
                    Box(
                        Modifier.width(4.dp).height(h.coerceAtLeast(4f).dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                Color(0xFF0E9A66).copy(alpha = 0.95f - dist * 0.55f),
                            ),
                    )
                }
            }
        }
    }
}
