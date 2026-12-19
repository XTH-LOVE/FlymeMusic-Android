package com.xthlove.flymemusic.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xthlove.flymemusic.data.formatCount
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 动效批次 C（播放页）组件集：11 切歌方向 / 19 封面倾斜 /
 * 22 播放形变 / 24 拖进度气泡 / 26 爱心飘起 / 28 EQ 山丘 /
 * 29 睡眠月亮。13 歌词景深在 PlayerPage 歌词行内实现。
 *
 * 强度口径（与 FlymeMotion 约定一致）：
 * - 2 拉满：全幅度，装饰循环（星点闪烁）可跑；
 * - 1 克制：幅度乘 [FlymeMotion.amplitude]（0.45），装饰循环停，
 *   一次性过渡保留；
 * - 0 关闭：一切 snap 到终态，内容与功能一字不少。
 * 所有时长/弹簧走 FlymeMotion token，不散写字面量。
 */

// ---------------- 11 切歌方向感知 ----------------

/** 切歌滑入状态：progress 0→1，direction +1 下一首（从右入）/ -1 上一首（从左入）。 */
class TrackSlideState(
    val progress: State<Float>,
    val direction: Int,
)

/**
 * 由队列下标变化推断切歌方向：下标变大 = 下一首，变小 = 上一首；
 * 队尾绕回队首（自动连播/循环）按下一首，队首绕到队尾按上一首；
 * 同下标换歌（换队列/随机恰好同位）按下一首。首次组合不播动画
 * （进播放页有封面飞入，不叠滑入）。progress 在绘制层读取，
 * 动画期间不触发重组；旧封面已随状态切换，滑入的是新封面/标题，
 * 不重建 VinylDisc，旋转角与飞入 bounds 不受影响。
 */
@Composable
fun rememberTrackSlide(
    trackKey: String?,
    currentIndex: Int,
    queueSize: Int,
    intensity: Int,
): TrackSlideState {
    val progress = remember { Animatable(1f) }
    // 同步推断方向：key 变化的这一帧就要知道从哪边入，
    // 等 LaunchedEffect 再算会先错画一帧。holder 更新对同一
    // key 幂等，重组不会重复推断。
    val holder = remember {
        object {
            var prevKey: String? = null
            var prevIndex: Int = -1
            var direction: Int = 1
            var animatedKey: String? = null
            var seenFirst: Boolean = false
        }
    }
    if (trackKey != holder.prevKey) {
        holder.direction = when {
            !holder.seenFirst -> 1
            holder.prevIndex < 0 || currentIndex < 0 -> 1
            queueSize > 1 && holder.prevIndex == queueSize - 1 && currentIndex == 0 -> 1
            queueSize > 1 && holder.prevIndex == 0 && currentIndex == queueSize - 1 -> -1
            currentIndex > holder.prevIndex -> 1
            currentIndex < holder.prevIndex -> -1
            else -> 1
        }
        holder.prevKey = trackKey
        holder.prevIndex = currentIndex
        if (!holder.seenFirst) {
            holder.seenFirst = true
            holder.animatedKey = trackKey
        }
    } else if (currentIndex >= 0) {
        // 同歌下标修正（队列重排）时同步，避免下次推断用旧下标
        holder.prevIndex = currentIndex
    }
    LaunchedEffect(trackKey, intensity) {
        if (trackKey == holder.animatedKey) {
            when {
                intensity <= 0 && progress.value != 1f -> progress.snapTo(1f)
                // 强度切换会重启本 effect 并取消进行中的滑入，续跑到落位
                intensity > 0 && progress.value < 1f ->
                    progress.animateTo(1f, FlymeMotion.springSettle(true))
            }
            return@LaunchedEffect
        }
        holder.animatedKey = trackKey
        if (intensity <= 0 || trackKey == null) {
            progress.snapTo(1f)
        } else {
            progress.snapTo(0f)
            progress.animateTo(1f, FlymeMotion.springSettle(true))
        }
    }
    return TrackSlideState(progress.asState(), holder.direction)
}

/**
 * 切歌滑入修饰：新内容从方向侧滑入并淡入、微缩放落位。
 * 只走 graphicsLayer，不参与布局，封面 bounds/点击区域不变。
 */
@Composable
fun Modifier.trackSlideIn(
    slide: TrackSlideState,
    intensity: Int,
    distanceDp: Float,
    fadeFrom: Float = 0.08f,
): Modifier {
    val density = LocalDensity.current
    val distancePx = with(density) {
        (distanceDp * FlymeMotion.amplitude(intensity)).dp.toPx()
    }
    val direction = slide.direction
    return this.graphicsLayer {
        val p = slide.progress.value.coerceIn(0f, 1f)
        translationX = direction * distancePx * (1f - p)
        alpha = fadeFrom + (1f - fadeFrom) * p
        val s = 0.92f + 0.08f * p
        scaleX = s
        scaleY = s
    }
}

// ---------------- 19 封面 3D 倾斜 ----------------

/**
 * 按压/拖动封面跟手倾斜、松手弹簧回正。
 * 关键约束：只在 Initial pass 观察指针、永不 consume，
 * 横滑切歌词页的 pager 手势与任何点击都不受影响；
 * pager 接管后指针 cancel，倾斜随即回正。拖动期 1:1 跟手
 * （snapTo 不跑动画追赶），回正用 FlymeMotion 弹簧。
 * 强度 0 不注册手势；1 倾角乘 amplitude。
 */
@Composable
fun Modifier.coverTilt(intensity: Int): Modifier {
    if (intensity <= 0) return this
    val rotX = remember { Animatable(0f) }
    val rotY = remember { Animatable(0f) }
    val pressScale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val maxDeg = 13f * FlymeMotion.amplitude(intensity)
    var settleJob by remember { mutableStateOf<Job?>(null) }
    var followJob by remember { mutableStateOf<Job?>(null) }
    return this
        .graphicsLayer {
            rotationX = rotX.value
            rotationY = rotY.value
            scaleX = pressScale.value
            scaleY = pressScale.value
            cameraDistance = 22f * density.density
        }
        .pointerInput(intensity) {
            awaitPointerEventScope {
                while (true) {
                    val downEvent = awaitPointerEvent(PointerEventPass.Initial)
                    val down = downEvent.changes.firstOrNull { it.changedToDown() }
                        ?: continue
                    settleJob?.cancel()
                    fun follow(pos: Offset) {
                        val nx = ((pos.x / size.width.coerceAtLeast(1)) - 0.5f) * 2f
                        val ny = ((pos.y / size.height.coerceAtLeast(1)) - 0.5f) * 2f
                        followJob?.cancel()
                        followJob = scope.launch {
                            rotY.snapTo(nx.coerceIn(-1f, 1f) * maxDeg)
                            rotX.snapTo(-ny.coerceIn(-1f, 1f) * maxDeg)
                            pressScale.snapTo(0.965f)
                        }
                    }
                    follow(down.position)
                    var released = false
                    while (!released) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id }
                        when {
                            change == null || !change.pressed ->
                                released = true
                            else -> follow(change.position)
                        }
                    }
                    settleJob = scope.launch {
                        launch { rotX.animateTo(0f, FlymeMotion.springPress(true)) }
                        launch { rotY.animateTo(0f, FlymeMotion.springPress(true)) }
                        launch { pressScale.animateTo(1f, FlymeMotion.springPress(true)) }
                    }
                }
            }
        }
}

// ---------------- 22 播放/暂停形变 ----------------

/**
 * 播放钮图标形变：播放/暂停/加载三态交叉缩放淡入淡出，
 * 不是硬切。强度 0 snap；1 缩放幅度减半。
 */
@Composable
fun PlayPauseMorphIcon(
    isPlaying: Boolean,
    loading: Boolean,
    tint: Color,
    iconSizeDp: Int,
    intensity: Int,
) {
    val enabled = intensity > 0
    val amp = FlymeMotion.amplitude(intensity)
    val fromScale = 1f - 0.45f * amp
    AnimatedContent(
        targetState = when {
            loading -> 2
            isPlaying -> 1
            else -> 0
        },
        transitionSpec = {
            (fadeIn(FlymeMotion.tweenFast(enabled)) +
                scaleIn(FlymeMotion.springPress(enabled), initialScale = fromScale))
                .togetherWith(
                    fadeOut(FlymeMotion.tweenMicro(enabled)) +
                        scaleOut(FlymeMotion.tweenMicro(enabled), targetScale = fromScale)
                )
        },
        label = "playPauseMorph",
        contentAlignment = Alignment.Center,
    ) { state ->
        when (state) {
            2 -> CircularProgressIndicator(
                Modifier.size((iconSizeDp * 0.82f).dp),
                color = tint, strokeWidth = 2.5.dp,
            )
            1 -> FineIcon(FineGlyph.Pause, tint, Modifier.size(iconSizeDp.dp))
            else -> FineIcon(FineGlyph.Play, tint, Modifier.size(iconSizeDp.dp))
        }
    }
}

/**
 * 播放状态切换时按钮整体一记呼吸脉冲（缩一下再弹回），
 * 与按压缩放（flymeClickable）叠乘不打架。首次组合不脉冲。
 * 返回绘制层读取的缩放 State。
 */
@Composable
fun rememberPlayTogglePulse(isPlaying: Boolean, intensity: Int): State<Float> {
    val scale = remember { Animatable(1f) }
    var prevPlaying by remember { mutableStateOf(isPlaying) }
    LaunchedEffect(isPlaying, intensity) {
        val changed = isPlaying != prevPlaying
        prevPlaying = isPlaying
        if (!changed) {
            // 强度切换重启 effect 时把未落位的脉冲收尾，不冻结
            if (scale.value != 1f) scale.snapTo(1f)
            return@LaunchedEffect
        }
        if (intensity <= 0) {
            scale.snapTo(1f)
            return@LaunchedEffect
        }
        val dip = 1f - 0.07f * FlymeMotion.amplitude(intensity)
        scale.snapTo(dip)
        scale.animateTo(1f, FlymeMotion.springPress(true))
    }
    return scale.asState()
}

// ---------------- 24 拖进度歌词气泡 ----------------

/**
 * 拖进度时浮在进度条上方的气泡：目标时间 + 该时刻歌词行
 * （调用方按真实歌词数据算好传入）。气泡居中对齐 thumb、
 * 两端钳制不溢出，小三角始终指向 thumb 位置。
 * 纯展示不吃触摸（无 pointerInput），seek 口径完全不变。
 */
@Composable
fun ScrubLyricBubble(
    fraction: Float,
    timeLabel: String,
    lyricLine: String?,
    palette: CoverPalette,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth().height(58.dp)) {
        val bubbleW = 196.dp
        val frac = fraction.coerceIn(0f, 1f)
        val thumbX = maxWidth * frac
        val bubbleX = (thumbX - bubbleW / 2)
            .coerceIn(0.dp, (maxWidth - bubbleW).coerceAtLeast(0.dp))
        val triX = (thumbX - bubbleX - 6.dp)
            .coerceIn(10.dp, bubbleW - 22.dp)
        Box(
            Modifier.offset(x = bubbleX, y = 0.dp).width(bubbleW)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.button)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    timeLabel, style = FlymeType.body,
                    fontWeight = FontWeight.Bold, color = Color.White,
                    maxLines = 1,
                )
                if (!lyricLine.isNullOrBlank()) {
                    Text(
                        lyricLine, style = FlymeType.caption,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        // 小三角：旋转 45° 的方块，指向 thumb
        Box(
            Modifier.offset(x = bubbleX + triX, y = 44.dp)
                .size(12.dp)
                .graphicsLayer { rotationZ = 45f }
                .background(palette.button),
        )
    }
}

// ---------------- 26 爱心弹跳 + 小爱心飘起 ----------------

private data class HeartParticle(
    val angleDeg: Float, val distDp: Float,
    val sizeDp: Float, val delayFrac: Float,
)

private val HEART_PARTICLES = listOf(
    HeartParticle(-90f, 34f, 13f, 0f),
    HeartParticle(-128f, 30f, 10f, 0.08f),
    HeartParticle(-52f, 30f, 11f, 0.05f),
    HeartParticle(-158f, 24f, 8f, 0.14f),
    HeartParticle(-22f, 24f, 9f, 0.12f),
    HeartParticle(-90f, 44f, 8f, 0.18f),
)

/**
 * 爱心按钮：点亮时主爱心弹簧弹跳 + 一簇小爱心向上飘散；
 * 取消时只弹跳不飘。active 是真实状态（收藏/点赞），
 * 本组件不持有状态。强度 0 无粒子无弹跳直接落位；
 * 1 粒子减半、距离乘 amplitude。
 */
@Composable
fun HeartBurstButton(
    active: Boolean,
    desc: String,
    intensity: Int,
    activeTint: Color = Color(0xFFE0657A),
    inactiveTint: Color,
    iconSizeDp: Int = 27,
    touchSizeDp: Int = 44,
    onToggle: () -> Unit,
) {
    val bounce = remember { Animatable(1f) }
    val burst = remember { Animatable(0f) }
    var prevActive by remember { mutableStateOf(active) }
    LaunchedEffect(active, intensity) {
        val changed = active != prevActive
        prevActive = active
        if (!changed) {
            // 强度切换取消了进行中的弹跳/飘散时收尾，不留冻结粒子
            if (bounce.value != 1f) bounce.snapTo(1f)
            if (burst.value > 0f && burst.value < 1f) burst.snapTo(0f)
            return@LaunchedEffect
        }
        if (intensity <= 0) {
            bounce.snapTo(1f)
            burst.snapTo(0f)
            return@LaunchedEffect
        }
        launch {
            bounce.snapTo(1f - 0.28f * FlymeMotion.amplitude(intensity))
            bounce.animateTo(1f, FlymeMotion.springPress(true))
        }
        if (active) {
            burst.snapTo(0f)
            burst.animateTo(1f, FlymeMotion.tweenStandard(true))
        }
    }
    Box(
        Modifier.size(touchSizeDp.dp)
            .flymeClickable(desc, haptic = false) { onToggle() },
        contentAlignment = Alignment.Center,
    ) {
        // 小爱心粒子层（不吃触摸：无 pointerInput，纯绘制）
        val p = burst.value
        if (intensity > 0 && p > 0f && p < 1f) {
            val particles = if (intensity >= 2) HEART_PARTICLES
                else HEART_PARTICLES.take(3)
            val distScale = 0.55f + 0.45f * FlymeMotion.amplitude(intensity)
            for (particle in particles) {
                val local = ((p - particle.delayFrac) /
                    (1f - particle.delayFrac)).coerceIn(0f, 1f)
                if (local <= 0f || local >= 1f) continue
                val rad = particle.angleDeg * PI.toFloat() / 180f
                val dist = particle.distDp * distScale * local
                val pop = sin(PI.toFloat() * local)
                FineIcon(
                    FineGlyph.HeartFill, activeTint,
                    Modifier
                        .offset(
                            x = (cos(rad) * dist).dp,
                            y = (sin(rad) * dist).dp,
                        )
                        .size(particle.sizeDp.dp)
                        .graphicsLayer {
                            alpha = (1f - local) * 0.95f
                            scaleX = 0.5f + 0.5f * pop
                            scaleY = 0.5f + 0.5f * pop
                        },
                )
            }
        }
        FineIcon(
            if (active) FineGlyph.HeartFill else FineGlyph.Heart,
            if (active) activeTint else inactiveTint,
            Modifier.size(iconSizeDp.dp).graphicsLayer {
                scaleX = bounce.value
                scaleY = bounce.value
            },
        )
    }
}

/**
 * 评论点赞胶囊：基数是接口真实 likedCount。
 * 评论接口只读、没有点赞端点，本机点亮只在本次打开期间
 * 显示 +1，不冒充已同步到网易云（读屏标签明说）。
 */
@Composable
fun CommentHeartLike(
    liked: Boolean,
    likedCount: Long,
    intensity: Int,
    onToggle: () -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.clip(RoundedCornerShape(999.dp))
            .background(if (liked) Color(0xFFE0657A).copy(alpha = 0.14f) else c.inset)
            .border(
                0.75.dp,
                if (liked) Color(0xFFE0657A).copy(alpha = 0.45f) else c.hairline,
                RoundedCornerShape(999.dp),
            )
            .padding(start = 2.dp, end = 12.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HeartBurstButton(
            active = liked,
            desc = if (liked) "取消喜欢这条评论（仅本机显示）"
                else "喜欢这条评论（仅本机显示）",
            intensity = intensity,
            inactiveTint = c.ink3,
            iconSizeDp = 18,
            touchSizeDp = 36,
        ) { onToggle() }
        Text(
            formatCount(likedCount + if (liked) 1 else 0),
            style = FlymeType.caption, fontWeight = FontWeight.SemiBold,
            color = if (liked) Color(0xFFE0657A) else c.ink2,
        )
    }
}

// ---------------- 28 均衡器频谱山丘 ----------------

/**
 * EQ 频段山丘曲线：真实频段值（毫贝尔）平滑形变，
 * Catmull-Rom 样条连成山丘、曲线下渐变填充、频段点标记。
 * 拖滑杆时曲线弹簧追赶（跟手但不生硬）；[onDragBand] 非空时
 * 山丘本身可拖：横向选频段、纵向定增益，松手回调落盘，
 * 与下方滑杆同一份状态、同一落盘口径。强度 0 snap。
 */
@Composable
fun EqHill(
    levelsMb: List<Float>,
    rangeMb: Float,
    lineColor: Color,
    gridColor: Color,
    intensity: Int,
    modifier: Modifier = Modifier,
    contentDescription: String = "均衡器频段曲线",
    onDragBand: ((band: Int, levelMb: Float) -> Unit)? = null,
    onDragFinished: ((band: Int) -> Unit)? = null,
) {
    val c = LocalFlyme.current
    var activeBand by remember { mutableIntStateOf(-1) }
    // pointerInput 不随 lambda 变化重启，回调必须读最新值，
    // 否则拖动中会拿旧 bandLevels 覆盖刚改的频段
    val currentOnDragBand by rememberUpdatedState(onDragBand)
    val currentOnDragFinished by rememberUpdatedState(onDragFinished)
    // 每频段一个动画值：预设切换/拖动时整条山丘平滑形变
    val animated = key(levelsMb.size) {
        levelsMb.map { level ->
            animateFloatAsState(
                targetValue = level.coerceIn(-rangeMb, rangeMb),
                animationSpec = FlymeMotion.springStackSettle(intensity > 0),
                label = "eqHillBand",
            ).value
        }
    }
    val dragModifier = if (onDragBand == null || levelsMb.isEmpty()) {
        Modifier
    } else {
        Modifier.pointerInput(levelsMb.size, rangeMb) {
            val padX = 20.dp.toPx()
            val padY = 16.dp.toPx()
            fun bandLevelAt(pos: Offset): Pair<Int, Float> {
                val fx = ((pos.x - padX) /
                    (size.width - padX * 2).coerceAtLeast(1f)).coerceIn(0f, 1f)
                val fy = ((pos.y - padY) /
                    (size.height - padY * 2).coerceAtLeast(1f)).coerceIn(0f, 1f)
                val band = (fx * (levelsMb.size - 1)).roundToInt()
                    .coerceIn(0, levelsMb.size - 1)
                val level = (rangeMb - fy * rangeMb * 2f)
                    .coerceIn(-rangeMb, rangeMb)
                return band to level
            }
            awaitPointerEventScope {
                while (true) {
                    val downEvent = awaitPointerEvent()
                    val down = downEvent.changes.firstOrNull { it.changedToDown() }
                        ?: continue
                    down.consume()
                    var (band, level) = bandLevelAt(down.position)
                    activeBand = band
                    currentOnDragBand?.invoke(band, level)
                    var released = false
                    while (!released) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        when {
                            change == null || !change.pressed -> {
                                change?.consume()
                                released = true
                            }
                            else -> {
                                change.consume()
                                val next = bandLevelAt(change.position)
                                band = next.first
                                level = next.second
                                activeBand = band
                                currentOnDragBand?.invoke(band, level)
                            }
                        }
                    }
                    currentOnDragFinished?.invoke(band)
                    activeBand = -1
                }
            }
        }
    }
    Box(
        modifier
            .semantics { this.contentDescription = contentDescription }
            .clip(RoundedCornerShape(FlymeTokens.radiusCard))
            .background(c.inset.copy(alpha = if (c.dark) 0.55f else 0.7f))
            .then(dragModifier),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (animated.isEmpty()) return@Canvas
            val padX = 20.dp.toPx()
            val padY = 16.dp.toPx()
            val w = size.width - padX * 2
            val h = size.height - padY * 2
            fun pointAt(i: Int, level: Float): Offset {
                val x = if (animated.size == 1) padX + w / 2
                    else padX + w * i / (animated.size - 1)
                val y = padY + h * (rangeMb - level) / (rangeMb * 2f)
                return Offset(x, y)
            }
            // 网格：0dB 中线 + ±半程虚线感细线
            for (frac in listOf(0.25f, 0.5f, 0.75f)) {
                val y = padY + h * frac
                drawLine(
                    gridColor.copy(alpha = if (frac == 0.5f) 0.55f else 0.28f),
                    Offset(padX, y), Offset(padX + w, y),
                    strokeWidth = 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
            val points = animated.mapIndexed { i, level -> pointAt(i, level) }
            // Catmull-Rom → 三次贝塞尔，山丘平滑不过冲太远
            val curve = Path().apply {
                moveTo(points.first().x, points.first().y)
                for (i in 0 until points.size - 1) {
                    val p0 = points[(i - 1).coerceAtLeast(0)]
                    val p1 = points[i]
                    val p2 = points[i + 1]
                    val p3 = points[(i + 2).coerceAtMost(points.lastIndex)]
                    cubicTo(
                        p1.x + (p2.x - p0.x) / 6f, p1.y + (p2.y - p0.y) / 6f,
                        p2.x - (p3.x - p1.x) / 6f, p2.y - (p3.y - p1.y) / 6f,
                        p2.x, p2.y,
                    )
                }
            }
            val fill = Path().apply {
                addPath(curve)
                lineTo(points.last().x, padY + h)
                lineTo(points.first().x, padY + h)
                close()
            }
            drawPath(
                fill,
                brush = Brush.verticalGradient(
                    listOf(
                        lineColor.copy(alpha = 0.30f),
                        lineColor.copy(alpha = 0.03f),
                    ),
                    startY = padY, endY = padY + h,
                ),
            )
            drawPath(
                curve, lineColor,
                style = Stroke(
                    width = 2.5.dp.toPx(),
                    cap = StrokeCap.Round, join = StrokeJoin.Round,
                ),
            )
            points.forEachIndexed { i, point ->
                val active = i == activeBand
                if (active) {
                    drawLine(
                        lineColor.copy(alpha = 0.35f),
                        Offset(point.x, padY), Offset(point.x, padY + h),
                        strokeWidth = 1.dp.toPx(),
                    )
                    drawCircle(
                        lineColor.copy(alpha = 0.22f),
                        radius = 11.dp.toPx(), center = point,
                    )
                }
                drawCircle(
                    Color.White, radius = if (active) 5.5.dp.toPx() else 4.dp.toPx(),
                    center = point,
                )
                drawCircle(
                    lineColor, radius = if (active) 5.5.dp.toPx() else 4.dp.toPx(),
                    center = point,
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }
    }
}

// ---------------- 29 睡眠月亮 ----------------

// 星点固定布局（比例坐标 + 基础亮度 + 闪烁相位），不随机生成、
// 不每帧重排；亮度随定时进度渐显。
private val SLEEP_STARS = listOf(
    Triple(0.08f, 0.18f, 0.9f), Triple(0.18f, 0.42f, 0.6f),
    Triple(0.27f, 0.12f, 0.75f), Triple(0.36f, 0.30f, 0.5f),
    Triple(0.45f, 0.10f, 0.85f), Triple(0.54f, 0.36f, 0.55f),
    Triple(0.62f, 0.16f, 0.95f), Triple(0.71f, 0.44f, 0.5f),
    Triple(0.79f, 0.14f, 0.8f), Triple(0.88f, 0.32f, 0.65f),
    Triple(0.93f, 0.10f, 0.9f), Triple(0.13f, 0.62f, 0.45f),
    Triple(0.48f, 0.52f, 0.4f), Triple(0.84f, 0.58f, 0.45f),
)

/**
 * 睡眠月亮场景：月亮沿弧线随定时进度升起，星点随进度渐显，
 * 渐弱阶段月光同步变暗（fadeFactor 真实数据）。
 * [progress] = 已流逝/总时长（未开始时调用方给低位预览值）。
 * 强度 2 星点缓慢闪烁（退后台停）；1 停闪烁、月亮仍随
 * 真实进度走；0 静态落位。纯展示不吃触摸。
 */
@Composable
fun SleepMoonScene(
    progress: Float,
    fadeFactor: Float,
    intensity: Int,
    modifier: Modifier = Modifier,
    showPercent: Boolean = true,
) {
    val c = LocalFlyme.current
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = if (intensity > 0) {
            tween(FlymeMotion.DURATION_SLOW, easing = LinearEasing)
        } else {
            FlymeMotion.tweenSlow(false)
        },
        label = "sleepMoonProgress",
    )
    val resumed = rememberFlymeResumed()
    // 闪烁相位在绘制层读取，只重绘不重组整个场景
    val twinkleState: State<Float>? = if (intensity >= 2 && resumed) {
        val transition = rememberInfiniteTransition(label = "sleepStars")
        transition.animateFloat(
            initialValue = 0f, targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                tween(3600, easing = LinearEasing), RepeatMode.Restart,
            ),
            label = "sleepStarPhase",
        )
    } else {
        null
    }
    val moonGlow = c.emerald
    Box(
        modifier
            .semantics {
                contentDescription =
                    "睡眠月亮，定时进度 ${(progress.coerceIn(0f, 1f) * 100).roundToInt()}%"
            }
            .clip(RoundedCornerShape(FlymeTokens.radiusCard))
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF131A2C), Color(0xFF26304D), Color(0xFF33415E)),
                ),
            ),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val twinkle = twinkleState?.value ?: 0f
            val p = animatedProgress
            val fade = fadeFactor.coerceIn(0.25f, 1f)
            // 星点：进度越深星越亮；拉满档缓慢闪烁
            SLEEP_STARS.forEachIndexed { i, (fx, fy, base) ->
                val tw = if (intensity >= 2) {
                    0.72f + 0.28f * sin(twinkle + i * 1.7f)
                } else {
                    1f
                }
                val alpha = (0.18f + 0.82f * p) * base * tw * fade
                val r = (1.1f + base * 1.1f).dp.toPx()
                drawCircle(
                    Color.White.copy(alpha = alpha.coerceIn(0f, 1f)),
                    radius = r,
                    center = Offset(size.width * fx, size.height * fy),
                )
            }
            // 月亮弧线：左下升起 → 右上高悬（二次贝塞尔取点）
            val start = Offset(size.width * 0.16f, size.height * 0.78f)
            val control = Offset(size.width * 0.42f, size.height * 0.06f)
            val end = Offset(size.width * 0.80f, size.height * 0.30f)
            val q0 = Offset(
                start.x + (control.x - start.x) * p,
                start.y + (control.y - start.y) * p,
            )
            val q1 = Offset(
                control.x + (end.x - control.x) * p,
                control.y + (end.y - control.y) * p,
            )
            val moon = Offset(
                q0.x + (q1.x - q0.x) * p,
                q0.y + (q1.y - q0.y) * p,
            )
            val moonR = 21.dp.toPx()
            // 月晕（取主题强调色，渐弱时同步收暗）
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(
                        moonGlow.copy(alpha = 0.34f * fade),
                        moonGlow.copy(alpha = 0f),
                    ),
                    center = moon, radius = moonR * 2.6f,
                ),
                radius = moonR * 2.6f, center = moon,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(
                        Color(0xFFFFF6D8).copy(alpha = 0.55f * fade),
                        Color(0xFFFFF6D8).copy(alpha = 0f),
                    ),
                    center = moon, radius = moonR * 1.7f,
                ),
                radius = moonR * 1.7f, center = moon,
            )
            // 弯月：外弧 + 内弧拼路径，不靠背景色遮罩
            val crescent = Path().apply {
                arcTo(
                    rect = androidx.compose.ui.geometry.Rect(
                        moon.x - moonR, moon.y - moonR,
                        moon.x + moonR, moon.y + moonR,
                    ),
                    startAngleDegrees = -72f, sweepAngleDegrees = 252f,
                    forceMoveTo = true,
                )
                arcTo(
                    rect = androidx.compose.ui.geometry.Rect(
                        moon.x - moonR * 0.28f, moon.y - moonR * 0.92f,
                        moon.x + moonR * 1.06f, moon.y + moonR * 0.92f,
                    ),
                    startAngleDegrees = 180f, sweepAngleDegrees = -252f,
                    forceMoveTo = false,
                )
                close()
            }
            drawPath(
                crescent,
                Color(0xFFFFEFC2).copy(alpha = 0.55f + 0.45f * fade),
            )
            // 远山剪影两层，月亮从山后升起
            fun hill(baseY: Float, amp: Float, color: Color) {
                val path = Path().apply {
                    moveTo(0f, size.height)
                    var x = 0f
                    while (x <= size.width) {
                        val y = baseY + sin(x / size.width * PI.toFloat() * 2.2f) * amp
                        lineTo(x, y)
                        x += size.width / 24f
                    }
                    lineTo(size.width, size.height)
                    close()
                }
                drawPath(path, color)
            }
            hill(size.height * 0.84f, 7.dp.toPx(), Color(0xFF1B2438))
            hill(size.height * 0.92f, 5.dp.toPx(), Color(0xFF11182A))
            // 地平进度细线：已流逝部分点亮，与月亮位置同源
            val lineY = size.height - 7.dp.toPx()
            drawLine(
                Color.White.copy(alpha = 0.16f),
                Offset(16.dp.toPx(), lineY),
                Offset(size.width - 16.dp.toPx(), lineY),
                strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
            )
            if (p > 0f) {
                drawLine(
                    moonGlow.copy(alpha = 0.9f * fade),
                    Offset(16.dp.toPx(), lineY),
                    Offset(
                        16.dp.toPx() + (size.width - 32.dp.toPx()) * p, lineY,
                    ),
                    strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
                )
            }
        }
        // 场景内小字：进度百分比（真实数据；未开始不显示假进度）
        if (showPercent) Text(
            "${(progress.coerceIn(0f, 1f) * 100).roundToInt()}%",
            style = FlymeType.caption, fontWeight = FontWeight.SemiBold,
            color = Color.White.copy(alpha = 0.75f),
            modifier = Modifier.align(Alignment.TopEnd)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}

// 供 PlayerPage 歌词景深复用的距离档位（13）：
// dist → (缩放, 透明度, 模糊 dp)，lyricBlur 关时调用方抬高透明度下限。
internal fun lyricDepth(dist: Int): Triple<Float, Float, Float> = when {
    dist <= 0 -> Triple(1f, 1f, 0f)
    dist == 1 -> Triple(0.90f, 0.42f, 2f)
    dist == 2 -> Triple(0.84f, 0.28f, 3.5f)
    else -> Triple(0.79f, 0.18f, 5.5f)
}

