package com.xthlove.flymemusic.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 统一状态组件：空状态 / 失败重试 / 骨架屏。
 * 文案口径：标题说清「发生了什么」，提示说清「下一步能做什么」；
 * 失败一律给真实重试动作，不放假按钮。入场为轻淡入上浮（Apple 式克制动效）。
 */

/**
 * 把原始异常信息翻成人话：统一走 GlobalUx 的单一边界
 * （防误伤歌名含 403/500、内部术语不上屏），这里只保留旧签名兼容各页。
 */
fun friendlyErrorMessage(raw: String?): String =
    humanizeUserMessage(raw, fallback = "网络开小差了，稍后再试。")

@Composable
private fun StateEnter(content: @Composable () -> Unit) {
    val intensity = rememberFlymeMotionIntensity()
    val motion = intensity > 0
    val amp = FlymeMotion.amplitude(intensity)
    // 减少动效时首帧即显，不闪一帧空白再 snap 出现
    var visible by remember(motion) { mutableStateOf(!motion) }
    // 键含 motion：设置里切换动态效果时 visible 重置后能重新置显
    LaunchedEffect(motion) { visible = true }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(FlymeMotion.tweenStandard(motion)) +
            // 上浮幅度随强度：拉满 1/6 高、克制减半、关闭 snap
            slideInVertically(FlymeMotion.tweenStandard(motion)) {
                (it / 6f * amp).toInt()
            },
    ) { content() }
}

/**
 * 空状态卡：图标圆 + 标题 + 提示 + 可选真实动作。
 * compact=true 时减小内边距（底部表单/小卡内使用）。
 */
@Composable
fun EmptyState(
    title: String,
    hint: String,
    icon: ImageVector = Icons.Outlined.MusicNote,
    action: String? = null,
    compact: Boolean = false,
    onAction: (() -> Unit)? = null,
) {
    val c = LocalFlyme.current
    // 用户主题包空状态（批次 2）：manifest.emptyState 的样式
    // 母题/图片/文案。图片资产缺失（备份只带 manifest）时
    // 回落母题/线条画，不留白框；文案作装饰副行展示，
    // 不覆盖调用方的标题/提示语义。
    val packEmpty = UserThemeRegistry.emptyState(c.styleId)
    val emptyContext = LocalContext.current
    var packBitmap by remember(c.styleId, packEmpty?.image) {
        mutableStateOf<android.graphics.Bitmap?>(null)
    }
    LaunchedEffect(c.styleId, packEmpty?.image) {
        val imagePath = packEmpty?.image
        packBitmap = if (imagePath == null) {
            null
        } else {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                ThemePackIo.assetFile(emptyContext, c.styleId, imagePath)
                    ?.let { file ->
                        runCatching {
                            decodeSampledBitmap(file.readBytes(), 512)
                        }.getOrNull()
                    }
            }
        }
    }
    StateEnter {
        FlymeCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = if (compact) 20.dp else 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when {
                    packBitmap != null -> Image(
                        bitmap = packBitmap!!.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.height(if (compact) 72.dp else 96.dp)
                            .clip(RoundedCornerShape(FlymeTokens.radiusInner)),
                    )
                    packEmpty != null && packEmpty.style == "none" -> Unit
                    packEmpty != null && packEmpty.style in
                        setOf("dots", "rings", "wave") ->
                        EmptyPackMotif(packEmpty.style, compact)
                    else -> {
                        // 线条画入场（动效 18）：唱片 + 音符逐笔描绘，
                        // 各空态同款线条；调用方图标退为右下小徽标保留
                        // 语义区分（收藏/队列/人物…），描绘末段浮现。
                        EmptyLineArt(icon = icon, compact = compact)
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    title, style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.a11yLabel("$title。$hint").a11yHeading(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    hint, style = FlymeType.caption, color = c.ink2,
                    textAlign = TextAlign.Center,
                )
                val packCaption = listOfNotNull(
                    packEmpty?.title, packEmpty?.hint,
                ).joinToString(" · ")
                if (packCaption.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        packCaption, style = FlymeType.micro,
                        color = c.emerald, textAlign = TextAlign.Center,
                    )
                }
                if (action != null && onAction != null) {
                    Spacer(Modifier.height(18.dp))
                    InkPillButton(action, onAction)
                }
            }
        }
    }
}

/**
 * 用户主题包空状态母题（批次 2）：dots 点阵 / rings 同心环 /
 * wave 波纹线，颜色走当前主题强调与辅色，静态绘制不抢内容。
 */
@Composable
private fun EmptyPackMotif(style: String, compact: Boolean) {
    val c = LocalFlyme.current
    Canvas(
        Modifier.size(
            width = if (compact) 96.dp else 120.dp,
            height = if (compact) 56.dp else 72.dp,
        ),
    ) {
        when (style) {
            "dots" -> {
                val cols = 7
                val rows = 4
                for (row in 0 until rows) {
                    for (col in 0 until cols) {
                        val x = size.width * (col + 0.5f) / cols
                        val y = size.height * (row + 0.5f) / rows
                        val centerDist = kotlin.math.abs(col - 3) +
                            kotlin.math.abs(row - 1.5f)
                        drawCircle(
                            color = if ((col + row) % 3 == 0) {
                                c.emerald
                            } else {
                                c.accent2.copy(alpha = 0.55f)
                            },
                            radius = (5.5f - centerDist * 0.7f)
                                .coerceAtLeast(1.8f).dp.toPx() / 2,
                            center = Offset(x, y),
                        )
                    }
                }
            }
            "rings" -> {
                val center = Offset(size.width / 2, size.height / 2)
                listOf(0.95f, 0.68f, 0.42f).forEachIndexed { i, f ->
                    drawCircle(
                        color = if (i == 1) c.accent2 else c.emerald,
                        radius = size.height / 2 * f,
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                        alpha = 0.85f - i * 0.22f,
                    )
                }
                drawCircle(c.emerald, radius = 3.dp.toPx(), center = center)
            }
            else -> { // wave
                for (line in 0..2) {
                    val path = Path()
                    val baseY = size.height * (0.3f + line * 0.2f)
                    val amp = size.height * 0.09f
                    var x = 0f
                    path.moveTo(0f, baseY)
                    while (x <= size.width) {
                        val y = baseY + kotlin.math.sin(
                            (x / size.width) * Math.PI * 3 + line,
                        ).toFloat() * amp
                        path.lineTo(x, y)
                        x += 4f
                    }
                    drawPath(
                        path,
                        color = if (line == 1) c.accent2 else c.emerald,
                        style = Stroke(
                            width = 2.dp.toPx(), cap = StrokeCap.Round,
                        ),
                        alpha = 0.9f - line * 0.25f,
                    )
                }
            }
        }
    }
}

/**
 * 空状态线条画（动效 18）：一张唱片 + 一枚音符，五笔顺序描绘——
 * 外圈盘面 → 盘纹 → 盘标 → 音符符干/符尾 → 符头，笔锋略重叠
 * 交接（上一笔未收、下一笔已起），像手绘一气呵成；中心轴点
 * 最后点上。颜色走 LocalCoverPalette 取色（盘面 deep、音符与
 * 盘标 accent），无封面时为中性调色盘，与全站取色口径一致。
 * 强度：2 用 tweenReveal 900ms 强减速描绘；1 一次性过渡保留
 * 但更短（tweenSlow）；0 首帧即完整线条（静态，不闪空白）。
 * 无循环动画，描完即静止。
 */
@Composable
private fun EmptyLineArt(icon: ImageVector, compact: Boolean) {
    val c = LocalFlyme.current
    val palette = LocalCoverPalette.current
    val intensity = rememberFlymeMotionIntensity()
    val progress = remember {
        Animatable(if (intensity <= 0) 1f else 0f)
    }
    LaunchedEffect(intensity) {
        when {
            intensity <= 0 -> progress.snapTo(1f)
            intensity == 1 -> {
                progress.snapTo(0f)
                progress.animateTo(1f, FlymeMotion.tweenSlow(true))
            }
            else -> {
                progress.snapTo(0f)
                progress.animateTo(1f, FlymeMotion.tweenReveal(true))
            }
        }
    }
    val boxSize = if (compact) 76.dp else 88.dp
    // 外层不裁剪：右下徽标要探出圆外；圆形底单独一层
    Box(Modifier.size(boxSize)) {
        Box(
            Modifier.fillMaxSize().clip(CircleShape)
                .background(palette.accentSoft.copy(alpha = 0.35f))
                .border(
                    0.75.dp, palette.accent.copy(alpha = 0.25f), CircleShape,
                ),
        )
        Canvas(Modifier.align(Alignment.Center).size(boxSize - 12.dp)) {
            val p = progress.value
            val u = size.minDimension / 76f
            fun pt(x: Float, y: Float) = Offset(x * u, y * u)
            // 逐笔描绘：把总进度映射到本笔的 [from,to] 区间，
            // PathMeasure 取已描段；描满后直接画整条路径
            fun strokePartial(
                path: Path, from: Float, to: Float,
                color: Color, widthDp: Float,
            ) {
                val local = ((p - from) / (to - from)).coerceIn(0f, 1f)
                if (local <= 0f) return
                val style = Stroke(
                    width = widthDp.dp.toPx(),
                    cap = StrokeCap.Round, join = StrokeJoin.Round,
                )
                if (local >= 1f) {
                    drawPath(path, color, style = style)
                } else {
                    val measure = PathMeasure()
                    measure.setPath(path, false)
                    val segment = Path()
                    measure.getSegment(
                        0f, measure.length * local, segment, true,
                    )
                    drawPath(segment, color, style = style)
                }
            }
            val discCenter = pt(34f, 42f)
            // 1) 外圈盘面：自顶部顺时针一整圈
            strokePartial(
                Path().apply {
                    addArc(
                        androidx.compose.ui.geometry.Rect(
                            center = discCenter, radius = 25f * u,
                        ),
                        startAngleDegrees = -90f, sweepAngleDegrees = 360f,
                    )
                },
                0f, 0.38f, palette.deep.copy(alpha = 0.75f), 2.2f,
            )
            // 2) 盘纹：内圈细线，淡一档
            strokePartial(
                Path().apply {
                    addArc(
                        androidx.compose.ui.geometry.Rect(
                            center = discCenter, radius = 18.5f * u,
                        ),
                        startAngleDegrees = -90f, sweepAngleDegrees = 360f,
                    )
                },
                0.30f, 0.58f, palette.deep.copy(alpha = 0.35f), 1.4f,
            )
            // 3) 盘标：取色点缀色小圈
            strokePartial(
                Path().apply {
                    addArc(
                        androidx.compose.ui.geometry.Rect(
                            center = discCenter, radius = 8f * u,
                        ),
                        startAngleDegrees = -90f, sweepAngleDegrees = 360f,
                    )
                },
                0.52f, 0.72f, palette.accent.copy(alpha = 0.85f), 1.8f,
            )
            // 4) 音符符干 + 符尾：自符头处起笔上行，尾部弯出
            strokePartial(
                Path().apply {
                    moveTo(58f * u, 46f * u)
                    lineTo(58f * u, 14f * u)
                    cubicTo(
                        58f * u, 20f * u,
                        66f * u, 21f * u,
                        67f * u, 28f * u,
                    )
                },
                0.62f, 0.86f, palette.accent, 2.4f,
            )
            // 5) 符头：椭圆描边 + 淡填充随描绘渐显
            val headLocal = ((p - 0.80f) / 0.17f).coerceIn(0f, 1f)
            if (headLocal > 0f) {
                drawOval(
                    palette.accentSoft.copy(alpha = 0.55f * headLocal),
                    topLeft = pt(45f, 42f), size = Size(14f * u, 10f * u),
                )
            }
            strokePartial(
                Path().apply {
                    addOval(
                        androidx.compose.ui.geometry.Rect(
                            offset = pt(45f, 42f),
                            size = Size(14f * u, 10f * u),
                        ),
                    )
                },
                0.80f, 0.97f, palette.accent, 2.4f,
            )
            // 中心轴点：最后一笔点上
            val dotLocal = ((p - 0.90f) / 0.10f).coerceIn(0f, 1f)
            if (dotLocal > 0f) {
                drawCircle(
                    palette.deep.copy(alpha = 0.8f * dotLocal),
                    radius = 2.2f * u * dotLocal, center = discCenter,
                )
            }
        }
        // 调用方图标徽标：描绘末段（0.75→1）缩放浮现；
        // 强度 0 时 progress=1，首帧即在位
        val badge = ((progress.value - 0.75f) / 0.25f).coerceIn(0f, 1f)
        Box(
            Modifier.align(Alignment.BottomEnd)
                .graphicsLayer {
                    alpha = badge
                    val s = 0.6f + 0.4f * badge
                    scaleX = s; scaleY = s
                }
                .size(26.dp).clip(CircleShape)
                .background(c.surface)
                .border(0.75.dp, c.hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = palette.deep, modifier = Modifier.size(14.dp))
        }
    }
}

/** 失败状态卡：人话原因 + 重试（onRetry 必须真实重新加载）。 */
@Composable
fun ErrorState(
    title: String,
    message: String?,
    retryLabel: String = "重试",
    onRetry: () -> Unit,
) {
    val c = LocalFlyme.current
    val friendly = friendlyErrorMessage(message)
    StateEnter {
        FlymeCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(56.dp).clip(CircleShape)
                        .background(c.warn.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.CloudOff, null, tint = c.warn,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    title, style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.a11yLiveRegion("$title。$friendly"),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    friendly, style = FlymeType.caption, color = c.ink2,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(18.dp))
                InkPillButton(retryLabel, onRetry)
            }
        }
    }
}

/**
 * 统一行内 loading（按钮内/小面积等待）：全站只用这一档——
 * 墨色弧 + 同色 15% 轨道，尺寸由调用方 Modifier 决定。
 * 整页/列表加载用下方骨架屏，不要用转圈占满页面。
 * 减少动效时弧段静止不转。
 */
@Composable
fun FlymeLoadingIndicator(
    modifier: Modifier = Modifier,
    color: Color = LocalFlyme.current.ink,
    strokeWidth: Dp = 2.dp,
) {
    if (rememberFlymeMotionEnabled()) {
        CircularProgressIndicator(
            modifier = modifier,
            color = color,
            strokeWidth = strokeWidth,
            trackColor = color.copy(alpha = 0.15f),
        )
    } else {
        // 减少动效：静止弧段表示等待，不转圈（读屏播报由调用方 label 承担）
        CircularProgressIndicator(
            progress = { 0.75f },
            modifier = modifier,
            color = color,
            strokeWidth = strokeWidth,
            trackColor = color.copy(alpha = 0.15f),
        )
    }
}

// ---------------- 骨架屏 ----------------

/**
 * 骨架扫光相位（-1→2）：一整块骨架共用一条无限动画、所有
 * SkeletonBox 同相扫过（旧版每盒各跑一条，几十条同屏空转）；
 * null = 不扫（减少动效/退后台），盒子静止显示。
 * 传 State 而非值：相位只在 draw 阶段读取，不触发重组。
 */
private val LocalSkeletonSweep = staticCompositionLocalOf<State<Float>?> { null }

/**
 * 骨架扫光提供者：三类骨架容器统一经此注入相位。
 * 门控：减少动效或 App 退后台即停循环（省电）；滚出屏幕的
 * 骨架随 LazyColumn 卸载组合，动画自然消亡。
 */
@Composable
private fun SkeletonSweepProvider(content: @Composable () -> Unit) {
    val active = rememberFlymeMotionEnabled() && rememberFlymeResumed()
    if (!active) {
        CompositionLocalProvider(LocalSkeletonSweep provides null) { content() }
        return
    }
    val transition = rememberInfiniteTransition(label = "skeleton")
    val sweep = transition.animateFloat(
        initialValue = -1f, targetValue = 2f,
        animationSpec = FlymeMotion.shimmerSpec(),
        label = "skeletonSweep",
    )
    CompositionLocalProvider(LocalSkeletonSweep provides sweep) { content() }
}

/** 骨架盒：一道高光从左向右扫过（比整块 alpha 脉冲更高级、更像真加载）。 */
@Composable
private fun SkeletonBox(modifier: Modifier, radius: Int = 8) {
    val c = LocalFlyme.current
    val sweepState = LocalSkeletonSweep.current
    Box(
        modifier.clip(RoundedCornerShape(radius.dp))
            .background(c.inset.copy(alpha = 0.75f))
            .drawWithContent {
                drawContent()
                val sweep = sweepState?.value ?: return@drawWithContent
                val w = size.width
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = if (c.dark) 0.10f else 0.45f),
                            Color.Transparent,
                        ),
                        startX = w * sweep - w * 0.5f,
                        endX = w * sweep + w * 0.5f,
                    ),
                )
            },
    )
}

/**
 * 歌曲列表骨架：与 TrackRow 同几何（封面 48/10dp + 两行文字），
 * 加载完成时布局不跳。label 供读屏播报。
 */
@Composable
fun TrackSkeletonRows(rows: Int = 5, label: String = "正在加载…") {
    SkeletonSweepProvider {
        FlymeCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(vertical = 6.dp).a11yLiveRegion(label),
            ) {
                repeat(rows) { i ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SkeletonBox(Modifier.size(48.dp), radius = FlymeTokens.radiusCover.value.toInt())
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            SkeletonBox(
                                Modifier.fillMaxWidth(if (i % 2 == 0) 0.55f else 0.42f)
                                    .height(16.dp),
                            )
                            Spacer(Modifier.height(8.dp))
                            SkeletonBox(Modifier.fillMaxWidth(0.36f).height(12.dp))
                        }
                        Spacer(Modifier.width(16.dp))
                        SkeletonBox(Modifier.width(34.dp).height(12.dp))
                    }
                }
            }
        }
    }
}

/** 歌单网格骨架（封面方块 + 标题行），列数随窗口分级。 */
@Composable
fun PlaylistGridSkeleton(rows: Int = 3, label: String = "正在加载歌单…") {
    val columns = flymeGridColumns()
    SkeletonSweepProvider {
        Column(
            Modifier.fillMaxWidth().a11yLiveRegion(label),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            repeat(rows) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    repeat(columns) {
                        Column(Modifier.weight(1f)) {
                            // 与 PlaylistCard 同几何：封面随列宽正方形，不写死高度
                            SkeletonBox(
                                Modifier.fillMaxWidth().aspectRatio(1f),
                                radius = FlymeTokens.radiusCoverLarge.value.toInt(),
                            )
                            Spacer(Modifier.height(10.dp))
                            SkeletonBox(Modifier.fillMaxWidth(0.8f).height(14.dp))
                            Spacer(Modifier.height(6.dp))
                            SkeletonBox(Modifier.fillMaxWidth(0.5f).height(11.dp))
                        }
                    }
                }
            }
        }
    }
}

/** 通用卡片骨架（标题 + 若干行），统计/我的等非列表加载用。 */
@Composable
fun CardSkeleton(lines: Int = 3, label: String = "正在加载…") {
    SkeletonSweepProvider {
        FlymeCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp).a11yLiveRegion(label)) {
                SkeletonBox(Modifier.fillMaxWidth(0.4f).height(18.dp))
                Spacer(Modifier.height(16.dp))
                repeat(lines) { i ->
                    SkeletonBox(
                        Modifier.fillMaxWidth(if (i == lines - 1) 0.62f else 0.92f)
                            .height(13.dp),
                    )
                    if (i < lines - 1) Spacer(Modifier.height(10.dp))
                }
            }
        }
    }
}
