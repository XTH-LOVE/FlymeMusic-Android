package com.xthlove.flymemusic.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/**
 * 动效批次 D（页面级）组件集：14 一起听入场 / 15 下拉刷新唱片 /
 * 16 统计生长 / 27 年度翻页（页指示与翻页变换在 AiRadioUi 内接线）/
 * 30 AI 打字机。06 圆形进度环已删，本文件不恢复任何进度环，
 * 唱片是实体盘面（沟槽+标贴），不是进度指示。
 *
 * 强度口径（与 FlymeMotion 约定一致）：
 * - 2 拉满：全幅度，装饰循环（刷新转盘、光标闪烁）可跑；
 * - 1 克制：幅度乘 [FlymeMotion.amplitude]（0.45），错峰延迟与
 *   打字机时长减半、转盘半速，装饰循环停（光标静止）；
 * - 0 关闭：一切 snap 到终态，内容与功能一字不少。
 * 所有时长/弹簧走 FlymeMotion token，不散写字面量（错峰步长、
 * 打字机每字时长由 token 派生）。
 */

/** 入场错峰步长：fast 档五分之一（44ms），最多错 8 位封顶。 */
private const val ENTRANCE_STAGGER_MS = FlymeMotion.DURATION_FAST / 3

// ---------------- 14 一起听入场：错峰弹入 ----------------

/**
 * 一次性入场进度 0→1（springSettle 微过冲，头像/卡片弹入感）。
 * [index] 决定错峰延迟（克制档延迟减半）；[registry] 为页面层
 * 已播登记表：LazyColumn 卸载重组（滚走再滚回）不重播，
 * 新成员/新房间 key 不在表内才播。登记在起播时写入，中途
 * 卸载再回来直接终态，不卡在半透明。
 */
@Composable
fun rememberEntranceProgress(
    key: Any,
    index: Int = 0,
    intensity: Int,
    registry: MutableSet<Any>? = null,
): State<Float> {
    val alreadyPlayed = registry?.contains(key) == true
    val anim = remember(key) {
        Animatable(if (alreadyPlayed || intensity <= 0) 1f else 0f)
    }
    LaunchedEffect(key, intensity) {
        if (intensity <= 0 || registry?.contains(key) == true) {
            registry?.add(key)
            if (anim.value != 1f) anim.snapTo(1f)
            return@LaunchedEffect
        }
        registry?.add(key)
        if (anim.value >= 1f) return@LaunchedEffect
        val staggerMs = (minOf(index, 8) * ENTRANCE_STAGGER_MS *
            (if (intensity == 1) 0.5f else 1f)).toInt()
        if (staggerMs > 0) delay(staggerMs.toLong())
        anim.animateTo(1f, FlymeMotion.springSettle(true))
    }
    return anim.asState()
}

/**
 * 入场变换：淡入 + 上浮落位 + 缩放弹入，幅度乘 amplitude；
 * progress 弹簧过冲时缩放同步过冲（弹），透明度钳在 1。
 * 绘制层读取 progress，动画期间不触发重组。
 */
fun Modifier.entranceFx(
    progress: State<Float>,
    intensity: Int,
    riseDp: Float = 34f,
    startScale: Float = 0.78f,
): Modifier {
    if (intensity <= 0) return this
    val amp = FlymeMotion.amplitude(intensity)
    return this.graphicsLayer {
        val p = progress.value
        alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p.coerceIn(0f, 1f)) * riseDp * amp * density
        val s = 1f - (1f - startScale) * amp * (1f - p)
        scaleX = s
        scaleY = s
    }
}

/**
 * 加入成功庆祝微动效：胶囊弹入 + 主题色粒子散开，一次性播完
 * 回调 [onFinished] 由调用方撤下。不拦截触摸（无 pointerInput），
 * 读屏不重复播报（加入结果已有 toast）。
 * 克制档粒子减半、散开幅度乘 amplitude；关闭档静态胶囊停留
 * 一个 standard 档后撤下，反馈不丢、只是没有过程。
 */
@Composable
fun JoinCelebration(
    triggerKey: String?,
    intensity: Int,
    accent: Color,
    modifier: Modifier = Modifier,
    onFinished: () -> Unit,
) {
    val c = LocalFlyme.current
    val progress = remember { Animatable(0f) }
    val currentOnFinished by rememberUpdatedState(onFinished)
    LaunchedEffect(triggerKey) {
        if (triggerKey == null) return@LaunchedEffect
        if (intensity <= 0) {
            progress.snapTo(1f)
            delay(FlymeMotion.DURATION_STANDARD.toLong())
        } else {
            progress.snapTo(0f)
            progress.animateTo(1f, FlymeMotion.tweenReveal(true))
        }
        currentOnFinished()
    }
    if (triggerKey == null) return
    val amp = FlymeMotion.amplitude(intensity)
    Box(
        modifier.size(width = 220.dp, height = 104.dp)
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        if (intensity > 0) {
            val particleColors = listOf(accent, c.emerald, c.accent2)
            Canvas(Modifier.fillMaxSize()) {
                val p = progress.value
                val center = Offset(size.width / 2, size.height / 2)
                val count = if (intensity == 1) 6 else 12
                for (i in 0 until count) {
                    // 确定性散布（不随机，同一庆祝每帧同构图）
                    val angle = (i * (360f / count) + (i % 3) * 9f) *
                        (PI / 180f).toFloat()
                    val distFactor = 0.72f + (i % 4) * 0.13f
                    val dist = (16f + 46f * p) * distFactor * amp *
                        density
                    val pos = Offset(
                        center.x + cos(angle) * dist * 1.35f,
                        center.y + sin(angle) * dist * 0.72f,
                    )
                    drawCircle(
                        color = particleColors[i % particleColors.size]
                            .copy(alpha = (1f - p) * 0.9f),
                        radius = (3.2f * (1f - p) + 1.1f) * density,
                        center = pos,
                    )
                }
            }
        }
        Row(
            Modifier.graphicsLayer {
                if (intensity <= 0) {
                    alpha = 1f
                } else {
                    val p = progress.value
                    alpha = when {
                        p < 0.18f -> p / 0.18f
                        p > 0.82f -> (1f - p) / 0.18f
                        else -> 1f
                    }.coerceIn(0f, 1f)
                    val s = 1f - 0.22f * amp * (1f - p) +
                        0.05f * amp * sin(p * PI.toFloat())
                    scaleX = s
                    scaleY = s
                    translationY = (1f - p) * 10f * amp * density
                }
            }
                .shadow(6.dp, RoundedCornerShape(FlymeTokens.radiusChip))
                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                .background(c.surface)
                .border(
                    FlymeTokens.borderHairline,
                    c.hairline,
                    RoundedCornerShape(FlymeTokens.radiusChip),
                )
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(22.dp).clip(CircleShape).background(accent),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Check, null, tint = Color.White,
                    modifier = Modifier.size(14.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "已加入一起听", style = FlymeType.label,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
        }
    }
}

// ---------------- 15 下拉刷新唱片 ----------------

/**
 * 下拉刷新唱片指示器：跟手浮现并随拉动转角，松手触发真实刷新后
 * 持续转动，刷新完成转回正位随指示器收起。只作指示，不自带
 * 刷新逻辑——触发与完成都由 PullToRefreshBox 的真实回调决定。
 * [fraction] 为 PullToRefreshState.distanceFraction（1=触发阈值）。
 * 克制档转盘半速、跟手转角乘 amplitude；关闭档唱片静态浮现
 * （跟手位移是直接操纵反馈，保留；转动停）。
 */
@Composable
fun VinylPullRefreshIndicator(
    fraction: Float,
    refreshing: Boolean,
    intensity: Int,
    modifier: Modifier = Modifier,
) {
    val c = LocalFlyme.current
    val resumed = rememberFlymeResumed()
    val amp = FlymeMotion.amplitude(intensity)
    // 刷新期累积转角：与跟手转角叠加，结束时转到整圈正位再归零，
    // 收起过程不跳角。退后台冻结，回前台续转。
    val spin = remember { Animatable(0f) }
    LaunchedEffect(refreshing, intensity, resumed) {
        when {
            refreshing && intensity > 0 && resumed -> {
                val revMs = if (intensity == 1) {
                    FlymeMotion.DURATION_SHIMMER * 2
                } else {
                    FlymeMotion.DURATION_SHIMMER
                }
                while (true) {
                    spin.animateTo(
                        spin.value + 360f,
                        tween(revMs, easing = FlymeMotion.easeLinear),
                    )
                    spin.snapTo(spin.value % 360f)
                }
            }
            !refreshing && spin.value % 360f != 0f -> {
                if (intensity <= 0) {
                    spin.snapTo(0f)
                } else {
                    spin.animateTo(
                        ceil(spin.value / 360f) * 360f,
                        FlymeMotion.tweenStandard(true),
                    )
                    spin.snapTo(0f)
                }
            }
        }
    }
    // 刷新中 fraction 可能回落，指示器保持完全浮现直到刷新结束
    val effective = if (refreshing) {
        maxOf(fraction, 1f)
    } else {
        fraction.coerceIn(0f, 1.15f)
    }
    if (effective <= 0.01f && !refreshing) return
    val discColor = if (c.dark) c.inset else c.ink
    val grooveColor = if (c.dark) {
        c.ink.copy(alpha = 0.28f)
    } else {
        c.surface.copy(alpha = 0.22f)
    }
    Box(
        modifier.size(70.dp)
            .graphicsLayer {
                alpha = effective.coerceIn(0f, 1f)
                translationY = (-58f + effective * 74f) * density
                val s = 0.72f + 0.28f * effective.coerceIn(0f, 1f)
                scaleX = s
                scaleY = s
            }
            .shadow(6.dp, CircleShape)
            .clip(CircleShape)
            .background(c.surface)
            .border(FlymeTokens.borderHairline, c.hairline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            Modifier.size(56.dp).graphicsLayer {
                rotationZ = effective * 180f * amp + spin.value
            },
        ) {
            val center = Offset(size.width / 2, size.height / 2)
            val radius = size.minDimension / 2
            drawCircle(color = discColor, radius = radius, center = center)
            // 沟槽：实体盘面纹理，不是进度环
            listOf(0.84f, 0.70f, 0.56f).forEach { f ->
                drawCircle(
                    color = grooveColor,
                    radius = radius * f,
                    center = center,
                    style = Stroke(width = 1f * density),
                )
            }
            // 标贴（主题强调色）+ 标贴上的定位点，转动可读
            drawCircle(
                color = c.emerald, radius = radius * 0.34f, center = center,
            )
            drawCircle(
                color = c.surface.copy(alpha = 0.9f),
                radius = radius * 0.07f,
                center = Offset(center.x + radius * 0.20f, center.y),
            )
            drawCircle(
                color = c.surface, radius = radius * 0.09f, center = center,
            )
        }
    }
}

// ---------------- 16 统计生长 ----------------

/**
 * 图表入场生长进度 0→1（tweenReveal 强减速落点）。
 * [key] 变化（切周/月/年）重播；[registry] 登记后滚走滚回
 * 不重播。关闭档/退后台直接终值 1，终值与真值严格相等
 * 由调用方的因子函数保证（progress=1 时因子恒为 1）。
 */
@Composable
fun rememberGrowProgress(
    key: Any,
    intensity: Int,
    resumed: Boolean,
    registry: MutableSet<Any>? = null,
): State<Float> {
    val alreadyPlayed = registry?.contains(key) == true
    val anim = remember(key) {
        Animatable(
            if (alreadyPlayed || intensity <= 0 || !resumed) 1f else 0f,
        )
    }
    LaunchedEffect(key, intensity, resumed) {
        if (intensity <= 0 || !resumed ||
            registry?.contains(key) == true
        ) {
            registry?.add(key)
            if (anim.value != 1f) anim.snapTo(1f)
            return@LaunchedEffect
        }
        registry?.add(key)
        if (anim.value < 1f) {
            anim.animateTo(1f, FlymeMotion.tweenReveal(true))
        }
    }
    return anim.asState()
}

/**
 * 第 [index] 个元素在整体 [progress] 下的局部生长进度：
 * 全体错峰跨度占总时长 35%，progress=1 时严格为 1。
 */
fun growLocal(progress: Float, index: Int, count: Int): Float {
    if (progress >= 1f) return 1f
    if (progress <= 0f) return 0f
    val span = 0.35f
    val step = if (count > 1) span / (count - 1) else 0f
    return ((progress - index * step) / (1f - span)).coerceIn(0f, 1f)
}

/**
 * 高度生长因子：拉满档从 0 长到真值，克制档从 (1-amplitude)
 * 处起长（幅度减半），关闭档恒 1。progress=1 时严格为 1，
 * 柱高/折线点位与真实数据终值相等，不留动画残差。
 */
fun growFactor(
    progress: Float,
    index: Int,
    count: Int,
    intensity: Int,
): Float {
    val amp = FlymeMotion.amplitude(intensity)
    if (amp <= 0f || progress >= 1f) return 1f
    return 1f - amp + amp * growLocal(progress, index, count)
}

/** 热力格生长：缩放 + 淡入错峰，终态 scale/alpha 严格为 1。 */
fun Modifier.growCellFx(
    progress: State<Float>,
    index: Int,
    count: Int,
    intensity: Int,
): Modifier {
    if (intensity <= 0) return this
    val amp = FlymeMotion.amplitude(intensity)
    return this.graphicsLayer {
        val local = growLocal(progress.value, index, count)
        alpha = 0.15f + 0.85f * local
        val s = 1f - 0.45f * amp * (1f - local)
        scaleX = s
        scaleY = s
    }
}

// ---------------- 30 AI 打字机 ----------------

/** 打字机最大积压字数：流式块再大也不把真内容扣住超过这么多字。 */
private const val TYPEWRITER_MAX_BACKLOG = 90

/**
 * 流式打字机前锋：返回当前尚未「打」出的尾部字数。
 * 真实流式内容一块块到达，这里把每块在 standard 档内逐字
 * 揭示（克制档时长减半），与已有逐词浮现融合为一层——
 * 调用方只对尾部字叠 alpha（未打出=透明、刚打出=渐实），
 * 正文始终完整在 AnnotatedString 里：不切片、不挡选中复制、
 * 布局不跳，复制按钮拿的仍是全文。
 * 非流式/关闭档/退后台：积压清零直接全显；文本变短
 * （清洗改写/换消息）前锋 snap，不倒打。
 * 返回值量化步进（积压大时 2/4 字一档），避免逐字重排整条回复。
 */
@Composable
fun rememberTypewriterHidden(
    textLength: Int,
    streaming: Boolean,
    intensity: Int,
    resumed: Boolean,
): State<Int> {
    val frontier = remember { Animatable(textLength.toFloat()) }
    val updatedLength = rememberUpdatedState(textLength)
    LaunchedEffect(textLength, streaming, intensity, resumed) {
        if (!streaming || intensity <= 0 || !resumed) {
            if (frontier.value != textLength.toFloat()) {
                frontier.snapTo(textLength.toFloat())
            }
            return@LaunchedEffect
        }
        if (textLength < frontier.value) {
            frontier.snapTo(textLength.toFloat())
            return@LaunchedEffect
        }
        val backlog = textLength - frontier.value
        if (backlog <= 0f) return@LaunchedEffect
        if (backlog > TYPEWRITER_MAX_BACKLOG) {
            frontier.snapTo(
                (textLength - TYPEWRITER_MAX_BACKLOG).toFloat(),
            )
        }
        val chunk = textLength - frontier.value
        // 每字时长由 standard 档派生：拉满约 16ms/字、
        // 克制减半；整块揭示封顶 standard（克制封顶其一半），
        // 不让打字机拖住真实流式节奏。
        val perCharMs = FlymeMotion.DURATION_STANDARD / 9 *
            (if (intensity == 1) 0.5f else 1f)
        val maxMs = if (intensity == 1) {
            FlymeMotion.DURATION_STANDARD
        } else {
            FlymeMotion.DURATION_REVEAL
        }
        val durationMs = (chunk * perCharMs).toInt()
            .coerceIn(FlymeMotion.DURATION_MICRO / 2, maxMs)
        frontier.animateTo(
            textLength.toFloat(),
            tween(durationMs, easing = FlymeMotion.easeLinear),
        )
    }
    return remember {
        derivedStateOf {
            val raw = (updatedLength.value - frontier.value)
                .toInt().coerceAtLeast(0)
            val step = when {
                raw > 24 -> 4
                raw > 8 -> 2
                else -> 1
            }
            if (step == 1) raw else ceil(raw.toFloat() / step).toInt() * step
        }
    }
}
