package com.xthlove.flymemusic.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 动效小样（dong-xiao-xiao-yang）手法原生翻译批次：
 * Anime.js 式列表交错入场 / 波形描边 / 数字滚动，
 * Konva 式拖拽跟手松手弹簧回位 + 点按粒子绽放。
 * 不引入任何 JS 库，全部 Compose 实现；强度口径与 FlymeMotion
 * 一致（2 拉满 / 1 克制幅度减半 / 0 直接终态），系统减少
 * 动态经 rememberFlymeMotionIntensity 归 0 后自动静态。
 * 已有等价实现不重复：液态导航、播放/暂停形变、收藏爱心
 * 粒子与飞入、统计页数字滚动、扇形/卡堆拖拽都在原处。
 */

/**
 * Anime.js stagger：列表行按 index 错峰滑入+淡入（幅度比
 * 一起听入场克制，不抢内容）。[registry] 页面层登记已播
 * key，滚动卸载重组不重播；换一批新歌 key 不在表内才播。
 */
@Composable
fun StaggerEntrance(
    key: Any,
    index: Int,
    intensity: Int,
    registry: MutableSet<Any>? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val progress = rememberEntranceProgress(key, index, intensity, registry)
    Box(modifier.entranceFx(progress, intensity, riseDp = 18f, startScale = 0.97f)) {
        content()
    }
}

/**
 * Anime.js SVG 描边：一条正弦波形线按进度从左到右描出来，
 * [key] 变化（换场景/换歌）重描一次。纯装饰，不吃触摸、
 * 不进读屏；强度 0 直接整条静态呈现。
 */
@Composable
fun WaveformDrawIn(
    key: Any,
    color: Color,
    intensity: Int,
    modifier: Modifier = Modifier,
) {
    val progress = remember(key) {
        Animatable(if (intensity <= 0) 1f else 0f)
    }
    LaunchedEffect(key, intensity) {
        if (intensity <= 0) {
            progress.snapTo(1f)
        } else {
            progress.snapTo(0f)
            progress.animateTo(1f, FlymeMotion.tweenReveal(true))
        }
    }
    Canvas(modifier.clearAndSetSemantics { }) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val amp = h * 0.36f * FlymeMotion.amplitude(intensity).coerceAtLeast(0.45f)
        val path = Path()
        val steps = 72
        for (i in 0..steps) {
            val x = w * i / steps
            val t = i.toFloat() / steps
            // 双频叠加 + 两端收口，像一段真实声波而不是规整正弦
            val envelope = sin(t * PI.toFloat()).coerceAtLeast(0f)
            val y = h / 2f + amp * envelope *
                (0.72f * sin(t * PI.toFloat() * 6f) +
                    0.28f * sin(t * PI.toFloat() * 14f + 1.3f))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val stroke = Stroke(width = 2f * density, cap = StrokeCap.Round)
        // 底轨：极淡整条，描边进度有参照
        drawPath(path, color.copy(alpha = 0.14f), style = stroke)
        val p = progress.value.coerceIn(0f, 1f)
        if (p >= 1f) {
            drawPath(path, color, style = stroke)
        } else if (p > 0f) {
            val measure = PathMeasure()
            measure.setPath(path, false)
            val segment = Path()
            measure.getSegment(0f, measure.length * p, segment, true)
            drawPath(segment, color, style = stroke)
            // 描边笔尖小圆点，落点更活
            val tip = measure.getPosition(measure.length * p)
            drawCircle(color, radius = 2.6f * density, center = tip)
        }
    }
}

/**
 * Anime.js 数字滚动：入场/真值变化时从当前显示值滚到真值
 * （强减速落点）。真值先算好，动画只决定显示到哪一步，
 * 读屏与逻辑一律用真值。强度 0 直接真值。
 */
@Composable
fun rememberCountUpValue(target: Float, intensity: Int): Float {
    val anim = remember { Animatable(if (intensity <= 0) target else 0f) }
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(target, intensity) {
        if (intensity <= 0) {
            anim.snapTo(target)
            started = true
        } else if (!started) {
            started = true
            anim.snapTo(0f)
            anim.animateTo(target, FlymeMotion.tweenReveal(true))
        } else if (anim.value != target) {
            anim.animateTo(target, FlymeMotion.tweenSlow(true))
        }
    }
    return if (intensity <= 0) target else anim.value
}

/**
 * Konva 式拖拽：内容横向 1:1 跟手（越界橡皮筋、微抬起），
 * 松手弹簧回位；点按在落点绽放一圈小粒子。只认横拖——
 * 海报预览住在可滚动的底部弹层里，竖拖必须留给弹层
 * 滚动与下拉关闭，不能被海报整块吃掉。适合分享海报
 * 预览这类「看」的对象——不改变内容本身、不拦截内部
 * 按钮（内部无可点元素时用）。强度 0：不拖不绽放，
 * 静态呈现。克制档拖距与粒子减半。
 */
@Composable
fun DragSpringBackBox(
    intensity: Int,
    particleColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    val offsetY = remember { Animatable(0f) }
    val burst = remember { Animatable(1f) }
    var burstCenter by remember { mutableStateOf(Offset.Zero) }
    var burstTick by remember { mutableIntStateOf(0) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    val amp = FlymeMotion.amplitude(intensity)

    LaunchedEffect(burstTick) {
        if (burstTick == 0 || intensity <= 0) return@LaunchedEffect
        burst.snapTo(0f)
        burst.animateTo(1f, tween(FlymeMotion.DURATION_SLOW, easing = FlymeMotion.easeDecelerate))
    }

    Box(
        modifier
            .graphicsLayer {
                translationX = offsetX.value
                translationY = offsetY.value
                // 拖动时按横移微倾，像捏着一张卡片
                rotationZ = (offsetX.value / density) * 0.04f * amp
            }
            .then(
                if (intensity <= 0) Modifier
                else Modifier
                    .pointerInput(intensity) {
                        detectTapGestures { pos ->
                            burstCenter = pos
                            burstTick++
                        }
                    }
                    .pointerInput(intensity) {
                        val maxDrag = 84f * density * amp.coerceAtLeast(0.45f)
                        fun settle() {
                            settleJob = scope.launch {
                                launch {
                                    offsetX.animateTo(
                                        0f, FlymeMotion.springSettle(true),
                                    )
                                }
                                launch {
                                    offsetY.animateTo(
                                        0f, FlymeMotion.springSettle(true),
                                    )
                                }
                            }
                        }
                        detectHorizontalDragGestures(
                            onDragStart = { settleJob?.cancel() },
                            onDragEnd = { settle() },
                            onDragCancel = { settle() },
                        ) { change, dragAmount ->
                            change.consume()
                            scope.launch {
                                val nextX = FlymeMotion.rubberClamp(
                                    offsetX.value + dragAmount,
                                    -maxDrag, maxDrag, maxDrag * 1.6f,
                                )
                                offsetX.snapTo(nextX)
                                // 横拖时微微抬起，像捏着卡片离面
                                offsetY.snapTo(-kotlin.math.abs(nextX) * 0.12f)
                            }
                        }
                    }
            )
    ) {
        content()
        if (intensity > 0 && burst.value < 1f) {
            Canvas(
                Modifier.matchParentSize().clearAndSetSemantics { },
            ) {
                val p = burst.value
                val count = if (intensity == 1) 7 else 14
                for (i in 0 until count) {
                    val angle = (i * (360f / count) + (i % 3) * 11f) *
                        (PI / 180f).toFloat()
                    val dist = (10f + 44f * p) *
                        (0.7f + (i % 4) * 0.14f) * amp * density
                    val pos = Offset(
                        burstCenter.x + cos(angle) * dist,
                        burstCenter.y + sin(angle) * dist - 14f * p * density,
                    )
                    drawCircle(
                        color = particleColor.copy(alpha = (1f - p) * 0.85f),
                        radius = (3f * (1f - p) + 1f) * density,
                        center = pos,
                    )
                }
            }
        }
    }
}
