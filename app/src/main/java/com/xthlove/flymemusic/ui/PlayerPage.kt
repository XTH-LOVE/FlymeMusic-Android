package com.xthlove.flymemusic.ui

import androidx.compose.animation.AnimatedContent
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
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
import coil.compose.AsyncImage
import com.xthlove.flymemusic.data.LyricLine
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
) {
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(isPlaying, motionEnabled, animatorScale) {
        if (isPlaying && motionEnabled) {
            val period = (14000f / animatorScale.coerceIn(0.25f, 2f)).toInt()
            rotation.animateTo(
                rotation.value + 360f,
                infiniteRepeatable(tween(period, easing = LinearEasing), RepeatMode.Restart),
            )
        } else {
            rotation.stop()
        }
    }
    val armAngle by animateFloatAsState(
        if (isPlaying) 0f else -22f,
        tween(if (motionEnabled) 600 else 0), label = "tonearm",
    )
    Box(modifier, contentAlignment = Alignment.Center) {
        // 玻璃卡（深色模式压暗，避免白雾盖住取色底）
        Box(
            Modifier.fillMaxSize()
                .clip(RoundedCornerShape(36.dp))
                .background(Color.White.copy(alpha = if (dark) 0.05f else 0.12f))
                .border(
                    1.dp,
                    Color.White.copy(alpha = if (dark) 0.12f else 0.38f),
                    RoundedCornerShape(36.dp),
                )
        )
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val discSize = min(maxWidth.value, maxHeight.value) * 0.82f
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
                        if (motionEnabled) {
                            // 呼吸（慢正弦 ±0.8%）+ 鼓点胀缩（真实频谱，
                            // 上限约 +2.2%）：克制律动，不蹦迪
                            var scale = 1f
                            if (phase != null) {
                                scale += sin((phase.value / 8f * 2 * PI).toFloat()) * 0.008f
                            }
                            beat?.value?.let { v ->
                                scale += v.pulse * 0.016f + v.bass * 0.006f
                            }
                            scaleX = scale; scaleY = scale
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
                                Color.White.copy(alpha = if (dark) 0.20f else 0.62f),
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
                        style = Stroke(width = 2.5f),
                    )
                    // 同心纹路
                    var rr = r * 0.52f
                    while (rr < r * 0.985f) {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.20f),
                            radius = rr, center = center,
                            style = Stroke(width = 1.2f),
                        )
                        drawCircle(
                            color = palette.vinylDark.copy(alpha = 0.13f),
                            radius = rr + 2.5f, center = center,
                            style = Stroke(width = 1f),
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
                // 中心封面
                if (coverUrl.isNotBlank()) {
                    AsyncImage(
                        coverUrl, trackName,
                        Modifier.size((discSize * 0.52f).dp).clip(CircleShape),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Box(
                        Modifier.size((discSize * 0.52f).dp).clip(CircleShape)
                            .background(palette.vinylDark),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            trackName.take(1).ifBlank { "♪" },
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = (discSize * 0.2f).sp, lineHeight = (discSize * 0.26f).sp,
                            fontWeight = FontWeight.SemiBold,
                        )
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
                // 杆身（两段折线，金属灰）
                drawLine(Color(0xFFB9BEC4), pivot, bend, strokeWidth = 5f, cap = StrokeCap.Round)
                drawLine(Color(0xFFB9BEC4), bend, head, strokeWidth = 5f, cap = StrokeCap.Round)
                drawLine(Color.White.copy(alpha = 0.65f), pivot, bend, strokeWidth = 1.6f, cap = StrokeCap.Round)
                // 配重（转轴上方圆柱）
                drawRoundRect(
                    color = Color(0xFFF2F2F0),
                    topLeft = Offset(pivot.x - 26f, pivot.y - size.height * 0.085f),
                    size = androidx.compose.ui.geometry.Size(52f, size.height * 0.055f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(10f, 10f),
                )
                // 转轴座
                drawCircle(Color(0xFFF6F6F4), radius = 30f, center = pivot)
                drawCircle(Color(0xFFE3E5E2), radius = 30f, center = pivot, style = Stroke(2f))
                drawCircle(Color.White, radius = 13f, center = pivot)
                // 唱头
                drawRoundRect(
                    color = Color(0xFFF6F6F4),
                    topLeft = Offset(head.x - 17f, head.y - 26f),
                    size = androidx.compose.ui.geometry.Size(34f, 52f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(14f, 14f),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PlayerPage(vm: AppViewModel, onClose: () -> Unit) {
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
    var lyricStage by remember { mutableStateOf(vm.store.lyricStageMode) }
    var actionTrack by remember { mutableStateOf<com.xthlove.flymemusic.data.Track?>(null) }
    val coverUrl = state.coverUrl.ifBlank { track?.coverUrl ?: "" }
    // 共享 AppRoot 的当前曲调色盘（单一来源）：进入瞬间即封面色，
    // 不再各自从中性色起步异步取色、颜色变两次
    val palette = LocalCoverPalette.current
    val haptics = rememberFlymeHaptics()
    // settingsVer 变化时重读开关（设置页改完回来立即生效）
    val hapticOn = remember(settingsVer) { vm.store.hapticFeedback }
    // 减少动态效果：设置开关关 或 系统动画缩放为 0 时整体停
    val animatorScale = rememberSystemAnimatorScale()
    val motionEnabled = remember(settingsVer, animatorScale) {
        vm.store.ambientMotion && animatorScale > 0f
    }
    val phase = rememberMotionPhase(
        isPlaying = state.isPlaying,
        motionEnabled = motionEnabled,
        speedScale = animatorScale,
    )
    // 封面节拍律动：开关 + 动态效果 + 系统动画缩放三重门控
    val beatEnabled = remember(settingsVer, motionEnabled) {
        motionEnabled && vm.store.beatPulse
    }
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
                track.name, fontSize = 28.sp, lineHeight = 34.sp,
                fontWeight = FontWeight.Bold, color = palette.deep,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val fav = vm.store.isFavorite(track)
            Box(
                Modifier.size(44.dp).flymeClickable(
                    if (fav) "取消收藏《${track.name}》" else "收藏《${track.name}》",
                    haptic = false,
                ) {
                    vm.store.toggleFavorite(track)
                    if (hapticOn) haptics.success()
                },
                contentAlignment = Alignment.Center,
            ) {
                FineIcon(
                    if (fav) FineGlyph.HeartFill else FineGlyph.Heart,
                    if (fav) Color(0xFFE0657A) else palette.deepSoft,
                    Modifier.size(27.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                track.artistText, fontSize = 17.sp, lineHeight = 22.sp,
                color = palette.deepSoft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).flymeClickable(
                    "查看歌手 ${track.artistText}", haptic = hapticOn,
                ) {
                    val aid = track.artistIds.firstOrNull()
                    if (!aid.isNullOrBlank() && aid != "0") {
                        onClose(); vm.navigate(Screen.ArtistDetail(aid, track.artistText))
                    }
                },
            )
            Spacer(Modifier.width(10.dp))
            MiniTag(
                when (vm.store.qualityBr) {
                    999 -> "SQ 无损"; 320 -> "HQ 320k"; 192 -> "192k"; else -> "128k"
                }, palette, hapticOn, label = "切换音质",
            ) { cycleQuality(vm) }
            Spacer(Modifier.width(6.dp))
            MiniTag(track.sourceLabel, palette, hapticOn) {}
            if (com.xthlove.flymemusic.data.ChannelHealth.lastHitLabel.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                MiniTag(
                    com.xthlove.flymemusic.data.ChannelHealth.lastHitLabel,
                    palette, hapticOn,
                ) {}
            }
            if (track.album.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                MiniTag(track.album, palette, hapticOn) {}
            }
        }
    }

    @Composable
    fun LyricPreview() {
        val idx = state.lyrics.indexOfLast { it.timeMs <= state.positionMs }
        val line = state.lyrics.getOrNull(idx)?.text
            ?: if (state.lyrics.isEmpty()) "暂无歌词" else "···"
        // 换行轻推淡入，不硬切
        AnimatedContent(
            targetState = line,
            transitionSpec = {
                (fadeIn(tween(380, easing = FastOutSlowInEasing)) +
                    slideInVertically(tween(380, easing = FastOutSlowInEasing)) { it / 3 })
                    .togetherWith(fadeOut(tween(220)))
            },
            label = "lyricPreview",
            modifier = Modifier.fillMaxWidth()
                .flymeClickable("打开歌词页", haptic = hapticOn) { goPage(1) },
        ) { text ->
            Text(
                text,
                fontSize = 15.sp, lineHeight = 20.sp, color = palette.deepSoft,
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
        ProgressBar(
            progress = progress.coerceIn(0f, 1f),
            palette = palette,
            phase = phase,
            motionEnabled = motionEnabled && state.isPlaying,
            onScrub = { dragging = it },
            onScrubFinished = {
                dragging?.let { vm.player.seekTo((it * duration).toLong()) }
                dragging = null
            },
        )
        Row(Modifier.fillMaxWidth()) {
            Text(
                fmtClock((dragging?.times(duration))?.toLong() ?: state.positionMs),
                fontSize = 13.sp, lineHeight = 17.sp, color = palette.deepSoft,
                modifier = Modifier.weight(1f),
            )
            Text(
                fmtClock(state.durationMs),
                fontSize = 13.sp, lineHeight = 17.sp, color = palette.deepSoft,
                textAlign = TextAlign.End, modifier = Modifier.weight(1f),
            )
        }
        if (state.sleepAfterCurrent) {
            Text(
                "播完当前歌曲后停止",
                fontSize = 13.sp, lineHeight = 17.sp, color = palette.deep,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else if (state.sleepRemainMin > 0) {
            Text(
                "睡眠定时 ${state.sleepRemainMin} 分钟后暂停",
                fontSize = 13.sp, lineHeight = 17.sp, color = palette.deep,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (state.error != null) {
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    state.error!!, fontSize = 13.sp, lineHeight = 18.sp, color = c.warn,
                    modifier = Modifier.weight(1f),
                )
                val clipboard = LocalClipboardManager.current
                Text(
                    "复制诊断", fontSize = 13.sp, lineHeight = 18.sp, color = palette.deep,
                    modifier = Modifier.clip(RoundedCornerShape(999.dp))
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
                tint = palette.deep, haptic = false, pressScale = 0.90f,
            ) {
                if (hapticOn) haptics.select()
                vm.player.previous()
            }
            // 主播放钮：72dp 透明玻璃 + 取色柔和晕染，细线圆角播放形
            Box(
                Modifier.size(72.dp)
                    .flymeClickable(
                        if (state.loading) "正在加载"
                        else if (state.isPlaying) "暂停《${track.name}》"
                        else "播放《${track.name}》",
                        haptic = hapticOn, pressScale = 0.94f,
                    ) { vm.player.togglePlay() }
                    .shadow(
                        16.dp, CircleShape,
                        ambientColor = palette.button.copy(alpha = 0.28f),
                        spotColor = palette.button.copy(alpha = 0.28f),
                    )
                    .shadow(3.dp, CircleShape, ambientColor = Color(0x14111114), spotColor = Color(0x14111114))
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            if (c.dark) listOf(
                                palette.button.copy(alpha = 0.42f),
                                palette.button.copy(alpha = 0.26f),
                            ) else listOf(
                                Color.White.copy(alpha = 0.72f),
                                palette.button.copy(alpha = 0.20f),
                            )
                        )
                    )
                    .border(
                        0.75.dp,
                        Color.White.copy(alpha = if (c.dark) 0.22f else 0.70f),
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (state.loading) {
                    CircularProgressIndicator(
                        Modifier.size(28.dp), color = palette.deep, strokeWidth = 2.5.dp,
                    )
                } else {
                    FineIcon(
                        if (state.isPlaying) FineGlyph.Pause else FineGlyph.Play,
                        palette.deep, Modifier.size(31.dp),
                    )
                }
            }
            FineGlassButton(
                glyph = FineGlyph.Next, desc = "下一首",
                visualSize = 52, touchSize = 56, iconSize = 25,
                tint = palette.deep, haptic = false, pressScale = 0.90f,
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
                        Text("还没有播放的歌曲", fontSize = 16.sp, lineHeight = 22.sp, color = palette.deepSoft)
                    }
                } else {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        VinylDisc(
                            coverUrl = coverUrl, trackName = track.name, palette = palette,
                            isPlaying = state.isPlaying, dark = c.dark,
                            phase = phase, motionEnabled = motionEnabled,
                            animatorScale = animatorScale, beat = beat,
                            modifier = Modifier.weight(1.05f).fillMaxHeight(),
                        )
                        Spacer(Modifier.width(28.dp))
                        Column(
                            Modifier.weight(1f).fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            TitleBlock()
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
                        Text("还没有播放的歌曲", fontSize = 16.sp, lineHeight = 22.sp, color = palette.deepSoft)
                    }
                } else {
                    Spacer(Modifier.height(14.dp))
                    VinylDisc(
                        coverUrl = coverUrl, trackName = track.name, palette = palette,
                        isPlaying = state.isPlaying, dark = c.dark,
                        phase = phase, motionEnabled = motionEnabled,
                        animatorScale = animatorScale, beat = beat,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                    Spacer(Modifier.height(26.dp))
                    TitleBlock()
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
        CoverGradientBackground(palette, phase = if (motionEnabled) phase else null)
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
                        landscape = landscape,
                        hapticOn = hapticOn,
                        onSelectPage = { goPage(it) },
                        stageMode = lyricStage,
                        onStageModeChange = {
                            lyricStage = it; vm.store.lyricStageMode = it
                        },
                        beat = if (beatEnabled) beat else null,
                        phase = if (motionEnabled) phase else null,
                    ) { goPage(0) }
                }
            }
        }
    }

    if (showMore && track != null) {
        ModalBottomSheet(
            onDismissRequest = { showMore = false },
            containerColor = c.surface,
        ) {
            Column(Modifier.padding(horizontal = 8.dp).padding(bottom = 32.dp)) {
                EntryRow(Icons.Outlined.MoreHoriz, "歌曲操作", "收藏 / 加入歌单 / 专辑 / 歌手") {
                    showMore = false; actionTrack = track
                }
                EntryRow(
                    Icons.Outlined.Fullscreen, "歌词舞台",
                    "提词器大字逐字 + 封面虚化背景",
                ) {
                    showMore = false
                    lyricStage = true; vm.store.lyricStageMode = true
                    goPage(1)
                }
                EntryRow(
                    Icons.Outlined.Image, "生成歌词海报",
                    "选一句歌词做成图片，保存或分享",
                ) { showMore = false; showPoster = true }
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
            }
        }
    }
    if (showPoster && track != null) {
        LyricPosterSheet(vm, track, coverUrl, palette) { showPoster = false }
    }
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
                "定时关闭", fontSize = 20.sp, lineHeight = 26.sp,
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
    Text(
        text, fontSize = 12.sp, lineHeight = 16.sp, color = palette.deep,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.clip(RoundedCornerShape(7.dp))
            .background(palette.accentSoft.copy(alpha = 0.45f))
            .then(
                if (label != null) Modifier.flymeClickable(label, haptic = hapticOn) { onClick() }
                else Modifier.semantics { contentDescription = text }
            )
            .padding(horizontal = 8.dp, vertical = 3.dp)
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
    // 功能行与控制行同语言：42dp 透明玻璃圆钮 + 细线图标，
    // active 为取色晕染 + 深色图标（不再墨色实块）
    val glyph = fineGlyphOf(icon)
    if (glyph != null) {
        FineGlassButton(
            glyph = glyph, desc = label ?: desc,
            visualSize = 42, touchSize = 48, iconSize = 21,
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
                Modifier.size(42.dp).clip(CircleShape)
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
                Icon(icon, null, tint = if (active) palette.deep else palette.deepSoft, modifier = Modifier.size(21.dp))
            }
        }
    }
}

private fun cycleQuality(vm: AppViewModel) {
    val options = listOf(128, 192, 320, 999)
    val cur = vm.store.qualityBr
    val next = options.firstOrNull { it > cur } ?: options.first()
    vm.player.setQuality(next)
    vm.toast("音质切换为 ${if (next == 999) "无损优先" else "${next}kbps"}，当前曲已重解析")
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
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        modifier.clip(RoundedCornerShape(999.dp))
            .background(if (active) c.ink else c.surface)
            .flymeClickable(text, role = Role.Tab, selected = active) { onClick() }
            .padding(horizontal = 6.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, softWrap = false,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            color = if (active) (if (c.dark) Color(0xFF111114) else Color.White) else c.ink2,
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
    landscape: Boolean = false,
    hapticOn: Boolean = true,
    onSelectPage: (Int) -> Unit = {},
    stageMode: Boolean = false,
    onStageModeChange: (Boolean) -> Unit = {},
    beat: State<BeatVisuals>? = null,
    phase: State<Float>? = null,
    onBackToDisc: () -> Unit,
) {
    val state by vm.player.state.collectAsState()
    val track = state.current
    val listState = rememberLazyListState()
    // 字号沿用已保存设置（底部字号按钮已按用户要求删除）
    val scale = vm.store.lyricScale
    var showTrans by remember { mutableStateOf(vm.store.lyricTrans) }
    var showRoma by remember { mutableStateOf(vm.store.lyricRomaji) }
    val offsetMs = vm.store.lyricOffsetMs
    val idx = state.lyrics.indexOfLast { it.timeMs + offsetMs <= state.positionMs }
    val hasTrans = remember(state.lyrics) { state.lyrics.any { it.translation.isNotBlank() } }
    val hasRoma = remember(state.lyrics) { state.lyrics.any { it.romaji.isNotBlank() } }
    val haptics = rememberFlymeHaptics()

    // 逐字高亮精细位置：播放中 50ms 轮询真实位置（state 节拍 500ms 太粗）；
    // 只在当前行 item 内读取 state，重组范围锁在那一行。
    val finePos = remember { mutableLongStateOf(state.positionMs) }
    LaunchedEffect(state.isPlaying, state.current?.key) {
        if (!state.isPlaying) {
            finePos.longValue = vm.player.currentPositionMs()
            return@LaunchedEffect
        }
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
                    track?.name ?: "", fontSize = 28.sp, lineHeight = 34.sp,
                    fontWeight = FontWeight.Bold, color = palette.deep,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    track?.artistText ?: "", fontSize = 16.sp, lineHeight = 21.sp,
                    color = palette.deepSoft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (track != null) {
                val fav = vm.store.isFavorite(track)
                Box(
                    Modifier.size(44.dp).flymeClickable(
                        if (fav) "取消收藏《${track.name}》" else "收藏《${track.name}》",
                        haptic = false,
                    ) {
                        vm.store.toggleFavorite(track)
                        if (hapticOn) haptics.success()
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    FineIcon(
                        if (fav) FineGlyph.HeartFill else FineGlyph.Heart,
                        if (fav) Color(0xFFE0657A) else palette.deepSoft,
                        Modifier.size(27.dp),
                    )
                }
            }
        }
    }

    @Composable
    fun LyricList(modifier: Modifier) {
        if (state.lyrics.isEmpty()) {
            Box(modifier, contentAlignment = Alignment.Center) {
                Text("暂无歌词", fontSize = 17.sp, lineHeight = 22.sp, color = palette.deepSoft)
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
                    // 距离衰减：当前行大而实，邻行逐级小而淡；
                    // 缩放/透明度走 graphicsLayer 动画，只作用可见行、不触发布局
                    val dist = kotlin.math.abs(i - idx)
                    val blurOn = vm.store.lyricBlur
                    val targetScale = when (dist) {
                        0 -> 1f; 1 -> 0.93f; 2 -> 0.89f; else -> 0.86f
                    }
                    val targetAlpha = when (dist) {
                        0 -> 1f; 1 -> 0.60f; 2 -> 0.44f; else -> 0.32f
                    }.let { if (blurOn) it else max(it, 0.55f) }
                    val rowScale by animateFloatAsState(
                        targetScale, tween(480, easing = FastOutSlowInEasing),
                        label = "lyricRowScale",
                    )
                    val rowAlpha by animateFloatAsState(
                        targetAlpha, tween(480, easing = FastOutSlowInEasing),
                        label = "lyricRowAlpha",
                    )
                    Column(
                        Modifier.fillMaxWidth()
                            .graphicsLayer {
                                scaleX = rowScale; scaleY = rowScale
                                alpha = rowAlpha
                                transformOrigin = TransformOrigin(0f, 0.5f)
                            }
                            .flymeClickable(
                                "跳到这一句：${line.text}", haptic = hapticOn,
                                pressScale = 0.99f,
                            ) {
                                holdUntilMs = 0L // seek 后立即恢复自动跟随
                                vm.player.seekTo(line.timeMs)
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
                                line.romaji, fontSize = 14.sp, lineHeight = 19.sp,
                                color = palette.deepSoft.copy(alpha = 0.75f),
                            )
                        }
                        if (showTrans && line.translation.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                line.translation, fontSize = 15.sp, lineHeight = 20.sp,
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
            PlayerIconAction(
                Icons.Outlined.Fullscreen, "歌词舞台", palette,
                hapticOn = hapticOn, label = "进入歌词舞台模式",
            ) { onStageModeChange(true) }
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier.size(64.dp)
                    .flymeClickable(
                        if (state.loading) "正在加载"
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
                if (state.loading) {
                    CircularProgressIndicator(
                        Modifier.size(26.dp), color = palette.deep, strokeWidth = 2.5.dp,
                    )
                } else {
                    FineIcon(
                        if (state.isPlaying) FineGlyph.Pause else FineGlyph.Play,
                        palette.deep, Modifier.size(28.dp),
                    )
                }
            }
        }
    }

    if (stageMode && track != null) {
        LyricStage(
            trackName = track.name,
            artistText = track.artistText,
            coverUrl = state.coverUrl.ifBlank { track.coverUrl },
            palette = palette,
            lyrics = state.lyrics,
            currentIndex = idx,
            finePosMs = finePos,
            offsetMs = offsetMs,
            isPlaying = state.isPlaying,
            loading = state.loading,
            showTrans = showTrans,
            hasTrans = hasTrans,
            phase = phase,
            beat = beat,
            hapticOn = hapticOn,
            onToggleTrans = {
                showTrans = !showTrans; vm.store.lyricTrans = showTrans
            },
            onTogglePlay = { vm.player.togglePlay() },
            onSeekToLine = { vm.player.seekTo(it) },
            onExit = { onStageModeChange(false) },
        )
        return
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
    // 歌词弹幕覆盖带（第三批A）：只占歌词区上部，整层不吃触摸，
    // 不遮挡底部播放控制；开关关时组合为空。
    LyricDanmakuOverlay(
        vm, palette,
        Modifier.align(Alignment.TopStart)
            .fillMaxWidth()
            .padding(top = 150.dp)
            .height(124.dp),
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
                    Text("均衡器", fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, color = c.ink)
                    Text("系统五段均衡，实时生效", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { enabled = it; vm.player.setEqEnabled(it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = c.ink,
                        checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                    ),
                    modifier = Modifier.semantics { contentDescription = "均衡器开关" },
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
                        preset = p.id; enabled = true
                        refreshBands()
                    }
                }
                if (preset == "custom") {
                    PlayerChip("自定义", active = true) {}
                }
            }
            Spacer(Modifier.height(10.dp))
            if (eq == null) {
                Text(
                    "当前设备不支持系统均衡器，或播放服务尚未启动。预设已保存，先播放一首歌再打开即可生效。",
                    fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2,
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
                            fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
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
                            valueRange = range[0].toFloat()..range[1].toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = c.ink, activeTrackColor = c.ink,
                                inactiveTrackColor = c.hairline,
                            ),
                            modifier = Modifier.weight(1f)
                                .semantics { contentDescription = "$freqLabel 频段增益" },
                        )
                        Text(
                            "${level.toInt() / 100}dB", fontSize = 13.sp, lineHeight = 17.sp,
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
                        "响度均衡", fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        "实测每首歌的响度后自动增益拉平，忽大忽小更少；" +
                            "测过的歌下次开播即生效，新歌约 6 秒后拉平",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                }
                Switch(
                    checked = loudness,
                    onCheckedChange = {
                        loudness = it; vm.player.setLoudnessNorm(it)
                    },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = c.ink,
                        checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                    ),
                    modifier = Modifier.semantics { contentDescription = "响度均衡开关" },
                )
            }
            Spacer(Modifier.height(20.dp))
            // 人声增强/伴奏削弱 + 环境音效（与设置页共用控件）
            VocalAmbientControls(vm)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val state by vm.player.state.collectAsState()
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text("播放队列 ${state.queue.size} 首", fontSize = 20.sp, lineHeight = 26.sp,
                fontWeight = FontWeight.Bold, color = c.ink,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            LazyColumn(Modifier.heightIn(max = 520.dp)) {
                itemsIndexed(state.queue) { i, t ->
                    TrackRow(
                        track = t, coverUrl = vm.coverOf(t),
                        isFavorite = vm.store.isFavorite(t),
                        isCurrent = i == state.currentIndex,
                        onClick = { vm.player.playAt(i) },
                        onToggleFavorite = { vm.store.toggleFavorite(t) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommentsSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val state by vm.player.state.collectAsState()
    var comments by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(state.current?.key) {
        val t = state.current ?: return@LaunchedEffect
        if (t.source != "netease") { error = "评论仅网易云歌曲可用"; return@LaunchedEffect }
        scope.launch {
            try { comments = vm.netease.hotComments(t.id) }
            catch (e: Exception) { error = e.message ?: "评论加载失败" }
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text("热门评论", fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, color = c.ink,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            when {
                error != null -> Text(error!!, fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp))
                comments.isEmpty() -> LoadingCard("正在加载评论…")
                else -> LazyColumn(Modifier.heightIn(max = 520.dp)) {
                    itemsIndexed(comments) { _, (user, content) ->
                        Column(Modifier.padding(horizontal = 24.dp, vertical = 10.dp)) {
                            Text(user, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                            Text(content, fontSize = 15.sp, color = c.ink2, lineHeight = 22.sp)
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
                .clip(RoundedCornerShape(999.dp))
                .background(
                    if (c.dark) palette.deepSoft.copy(alpha = 0.35f)
                    else palette.deep.copy(alpha = 0.16f)
                ),
        )
        Box(
            Modifier.width(trackW * progress.coerceIn(0f, 1f)).height(3.5.dp)
                .clip(RoundedCornerShape(999.dp))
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
