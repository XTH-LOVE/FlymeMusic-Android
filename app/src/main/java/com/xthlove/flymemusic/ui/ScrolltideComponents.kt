package com.xthlove.flymemusic.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.xthlove.flymemusic.data.PlaylistSummary
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Scrolltide 灵感组件的 Compose 原生实现（只借交互形态，不用其素材/文案）。
 * 克制原则：动画只在交互时发生、无常驻循环动画（耗电可控）；
 * 时长/曲线/弹簧全走 FlymeMotion token，减少动效时 snap 落位、
 * 功能不变；
 * 颜色全部走 LocalFlyme 主题 token + 封面取色，六套主题自动跟随；
 * 数据全部由调用方传真实数据，本层不造假。
 */

// ---------------------------------------------------------------- Fan Deck
/**
 * 扇形歌单：5 张封面以中心为轴展开成扇，中心卡最大最正。
 * 点侧卡滑到中心（弹簧），点中心卡打开；横滑拖动整扇跟手、松手吸附。
 */
@Composable
fun FanDeckPlaylists(
    playlists: List<PlaylistSummary>,
    onOpen: (PlaylistSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFlyme.current
    val motion = rememberFlymeMotionEnabled()
    val items = remember(playlists) { playlists.take(7) }
    if (items.isEmpty()) return
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val stepPx = with(density) { FlymeMotion.FAN_STEP_DP.dp.toPx() }
    // 连续卡位（Float）：拖动期 1:1 跟手直接写显示位，不跑动画追赶；
    // 松手才用可中断弹簧吸附，且继承手指速度（60fps 量尺）。
    val pos = remember(items) { Animatable((items.size / 2).toFloat()) }
    var dragging by remember(items) { mutableStateOf(false) }
    var rawPos by remember(items) { mutableFloatStateOf(pos.value) }
    val displayPos = if (dragging) {
        // 越界橡皮筋：可拉伸尺度 0.6 个卡位，拉得越远越费劲
        FlymeMotion.rubberClamp(rawPos, 0f, items.lastIndex.toFloat(), 0.6f)
    } else pos.value
    val selected = displayPos.roundToInt().coerceIn(0, items.lastIndex)

    fun settleTo(target: Int, velocityCardsPerSec: Float = 0f) {
        scope.launch {
            pos.snapTo(displayPos)
            pos.animateTo(
                target.toFloat().coerceIn(0f, items.lastIndex.toFloat()),
                FlymeMotion.springFanSettle(motion),
                initialVelocity = velocityCardsPerSec,
            )
        }
    }

    Column(modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth().height(196.dp)
                .draggable(
                    state = rememberDraggableState { delta ->
                        // 手指左滑（delta<0）卡位前进；原始位不钳制，显示位走橡皮筋
                        rawPos -= delta / stepPx
                    },
                    orientation = Orientation.Horizontal,
                    onDragStarted = {
                        scope.launch { pos.stop() } // 中断吸附动画，抓住当前位
                        rawPos = pos.value
                        dragging = true
                    },
                    onDragStopped = { velocityPx ->
                        dragging = false
                        // 速度投影定落点：轻 flick 也能翻卡，慢拖过半才换
                        val velocityCards = -velocityPx / stepPx
                        val projected = displayPos + velocityCards * FlymeMotion.GESTURE_PROJECTION_SEC
                        settleTo(projected.roundToInt(), velocityCards)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            items.forEachIndexed { i, p ->
                val rel = i - displayPos
                if (abs(rel) > 3.2f) return@forEachIndexed
                val depth = abs(rel).coerceAtMost(3f)
                // 尺寸用 graphicsLayer 缩放（132→104），拖动期不重解码封面
                val scale = 1f - depth * (28f / 132f)
                Box(
                    Modifier.offset(x = (rel * FlymeMotion.FAN_STEP_DP).dp, y = (depth * 10f).dp)
                        .zIndex(10f - depth)
                        .graphicsLayer {
                            rotationZ = rel * 11f
                            scaleX = scale
                            scaleY = scale
                            alpha = 1f - depth * 0.14f
                        }
                        .shadow(
                            if (abs(rel) < 0.5f) 14.dp else 6.dp,
                            RoundedCornerShape(FlymeTokens.radiusCoverLarge),
                            ambientColor = Color(0x1A111114), spotColor = Color(0x1A111114),
                        )
                        .clip(RoundedCornerShape(FlymeTokens.radiusCoverLarge))
                        .flymeClickable(
                            if (i == selected) "打开歌单《${p.name}》" else "把《${p.name}》转到中间",
                        ) {
                            // 已居中才打开；还在滑/未居中先吸附，避免误开
                            if (i == selected && abs(displayPos - i) < 0.35f) onOpen(p)
                            else settleTo(i)
                        },
                ) {
                    CoverImage(p.coverUrl, p.name, 132, FlymeTokens.radiusCoverLarge.value.toInt())
                }
            }
        }
        val cur = items[selected]
        Column(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                cur.name, style = FlymeType.cardTitle, fontWeight = FontWeight.SemiBold,
                color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 32.dp),
            )
            Text(
                listOf(
                    if (cur.trackCount > 0) "${cur.trackCount} 首" else "",
                    if (cur.playCount > 0) "播放 ${formatPlayCount(cur.playCount)}" else "",
                ).filter { it.isNotBlank() }.joinToString(" · "),
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                items.forEachIndexed { i, _ ->
                    val w by animateDpAsState(
                        if (i == selected) 16.dp else 5.dp, FlymeMotion.tweenFast(motion), label = "fanDot$i",
                    )
                    Box(
                        Modifier.height(5.dp).width(w).clip(CircleShape)
                            .background(if (i == selected) c.ink else c.ink3.copy(alpha = 0.4f)),
                    )
                }
            }
        }
    }
}

private fun formatPlayCount(n: Long): String = when {
    n >= 100_000_000 -> "%.1f亿".format(n / 100_000_000.0)
    n >= 10_000 -> "%.1f万".format(n / 10_000.0)
    else -> "$n"
}

// ------------------------------------------------------- Daily Expanded Card
/**
 * 每日推荐展开卡：收起时是封面叠+一句摘要，点开在原地展开今日曲目
 * （真实推荐数据），展开动画只跑一次；播放全部/进详情都在卡内完成。
 */
@Composable
fun DailyExpandedCard(
    tracks: List<Track>,
    coverOf: (Track) -> String,
    dayOfMonth: Int,
    onPlayTrack: (Track, Int) -> Unit,
    onPlayAll: () -> Unit,
    onOpenAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFlyme.current
    val motion = rememberFlymeMotionEnabled()
    var expanded by remember { mutableStateOf(false) }
    val chevron by animateFloatAsState(
        if (expanded) 180f else 0f, FlymeMotion.springExpand(motion), label = "dailyChevron",
    )
    FlymeCard(modifier.fillMaxWidth(), radius = FlymeTokens.radiusHero.value.toInt()) {
        Column(Modifier.padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth()
                    .flymeClickable(if (expanded) "收起每日推荐" else "展开每日推荐", mergeDescendants = false) {
                        expanded = !expanded
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    tracks.take(3).forEachIndexed { i, t ->
                        Box(
                            Modifier.offset(x = (i * 14).dp)
                                .graphicsLayer { rotationZ = (i - 1) * 6f }
                                .clip(RoundedCornerShape(FlymeTokens.radiusCover)),
                        ) {
                            CoverImage(coverOf(t), t.name, 46, FlymeTokens.radiusCover.value.toInt())
                        }
                    }
                    Spacer(Modifier.width(74.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "每日推荐 · $dayOfMonth 日", style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        if (tracks.isEmpty()) "正在为你挑歌…"
                        else "今日 ${tracks.size} 首 · ${tracks.first().artistText} 等",
                        style = FlymeType.caption, color = c.ink2,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    Icons.Outlined.KeyboardArrowDown, null, tint = c.ink2,
                    modifier = Modifier.graphicsLayer { rotationZ = chevron },
                )
            }
            AnimatedVisibility(
                visible = expanded && tracks.isNotEmpty(),
                enter = expandVertically(FlymeMotion.springExpand(motion)) + fadeIn(FlymeMotion.tweenFast(motion)),
                exit = shrinkVertically(FlymeMotion.springExpand(motion)) + fadeOut(FlymeMotion.tweenMicro(motion)),
            ) {
                Column(Modifier.padding(top = 12.dp)) {
                    tracks.take(5).forEachIndexed { i, t ->
                        // 逐行错峰浮现（每行晚 35ms），展开有层次不整块砸下来
                        var rowShown by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) { rowShown = true }
                        val rowIn by animateFloatAsState(
                            if (rowShown) 1f else 0f,
                            FlymeMotion.tweenFast(motion, delayMillis = i * 35),
                            label = "dailyRow$i",
                        )
                        Row(
                            Modifier.fillMaxWidth()
                                .graphicsLayer {
                                    alpha = rowIn
                                    translationY = (1f - rowIn) * 10f
                                }
                                .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                                .flymeClickable("播放《${t.name}》") { onPlayTrack(t, i) }
                                .padding(vertical = 7.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${i + 1}", style = FlymeType.caption,
                                fontWeight = FontWeight.Bold, color = c.ink3,
                                modifier = Modifier.width(22.dp), textAlign = TextAlign.Center,
                            )
                            Box(Modifier.clip(RoundedCornerShape(FlymeTokens.radiusCover))) {
                                CoverImage(coverOf(t), t.name, 40, FlymeTokens.radiusCover.value.toInt())
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    t.name, style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    t.artistText, style = FlymeType.caption, color = c.ink2,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(Icons.Outlined.PlayArrow, null, tint = c.ink2, modifier = Modifier.size(20.dp))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            Modifier.weight(1f).clip(CircleShape).background(c.ink)
                                .flymeClickable("播放全部每日推荐") { onPlayAll() }
                                .padding(vertical = 11.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "播放全部", style = FlymeType.body,
                                fontWeight = FontWeight.SemiBold, color = c.onInk,
                            )
                        }
                        Box(
                            Modifier.weight(1f).clip(CircleShape).background(c.inset)
                                .flymeClickable("查看全部每日推荐") { onOpenAll() }
                                .padding(vertical = 11.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "查看全部", style = FlymeType.body,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------ Receipt Printer
/** 小票一行：左标签右值，虚线引导。 */
data class ReceiptLine(val label: String, val value: String)

/**
 * 听歌小票：足迹数据以收据形态「打印」出来——入场时自上而下逐行揭示
 * （只跑一次，约 900ms），锯齿下沿+条码由数据哈希生成（同一数据同条码）。
 * 纸面跟主题 surface，墨色跟 ink，深色主题下是深色小票不刺眼。
 */
@Composable
fun ReceiptPrinterCard(
    title: String,
    subtitle: String,
    lines: List<ReceiptLine>,
    footer: String,
    modifier: Modifier = Modifier,
) {
    val c = LocalFlyme.current
    val motion = rememberFlymeMotionEnabled()
    var printed by remember(lines) { mutableStateOf(false) }
    // 减少动效时不等、不揭示动画，小票整张直接出现
    LaunchedEffect(lines, motion) { if (motion) delay(60); printed = true }
    val reveal by animateFloatAsState(
        if (printed) 1f else 0f, FlymeMotion.tweenReveal(motion), label = "receiptReveal",
    )
    Column(modifier.fillMaxWidth()) {
        // 出纸口
        Box(
            Modifier.fillMaxWidth().height(10.dp)
                .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                .background(c.inset),
        )
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp)
                .shadow(8.dp, RoundedCornerShape(4.dp),
                    ambientColor = Color(0x14111114), spotColor = Color(0x14111114))
                .background(c.surface)
                .graphicsLayer {
                    // 打印揭示：裁切高度随 reveal 增长，内容本身不缩放
                    clip = true
                    shape = RoundedCornerShape(4.dp)
                },
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .graphicsLayer { alpha = 0.25f + 0.75f * reveal }
                    .padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                Text(
                    title, style = FlymeType.cardTitle, fontWeight = FontWeight.Bold,
                    color = c.ink, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    subtitle, style = FlymeType.caption, color = c.ink2,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                ReceiptDash(c.hairline)
                Spacer(Modifier.height(10.dp))
                val visibleCount = (lines.size * reveal).roundToInt().coerceIn(0, lines.size)
                lines.take(visibleCount).forEach { line ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(line.label, style = FlymeType.bodySmall, color = c.ink2)
                        Canvas(
                            Modifier.weight(1f).padding(horizontal = 8.dp).height(1.dp),
                        ) {
                            drawLine(
                                c.ink3.copy(alpha = 0.45f),
                                Offset(0f, size.height / 2), Offset(size.width, size.height / 2),
                                strokeWidth = 1f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, 5f)),
                            )
                        }
                        Text(
                            line.value, style = FlymeType.bodySmall,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
                if (reveal > 0.92f) {
                    Spacer(Modifier.height(12.dp))
                    ReceiptDash(c.hairline)
                    Spacer(Modifier.height(12.dp))
                    // 条码：由数据哈希决定粗细，纯装饰但稳定可复现
                    val seed = remember(lines, title) {
                        (title + lines.joinToString { it.label + it.value }).hashCode()
                    }
                    Canvas(Modifier.fillMaxWidth().height(34.dp).padding(horizontal = 24.dp)) {
                        var x = 0f
                        var s = seed
                        while (x < size.width - 4f) {
                            s = s * 1103515245 + 12345
                            val w = 1.5f + ((s ushr 16) and 3) * 1.4f
                            if (((s ushr 20) and 1) == 0) {
                                drawRect(c.ink, Offset(x, 0f), Size(w, size.height))
                            }
                            x += w + 2.2f
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        footer, style = FlymeType.micro, color = c.ink3,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        // 锯齿下沿
        Canvas(Modifier.fillMaxWidth().padding(horizontal = 6.dp).height(7.dp)) {
            val tooth = 12.dp.toPx()
            var x = 0f
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(0f, 0f)
                while (x < size.width) {
                    lineTo(x + tooth / 2, size.height)
                    lineTo(x + tooth, 0f)
                    x += tooth
                }
                close()
            }
            drawPath(path, c.surface)
        }
    }
}

@Composable
private fun ReceiptDash(color: Color) {
    Canvas(Modifier.fillMaxWidth().height(1.dp)) {
        drawLine(
            color, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1.4f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f)),
        )
    }
}

// ---------------------------------------------------------------- Tear Ticket
/**
 * 一起听邀请票根：左主体（房间+口令）右票根（分享），中间齿孔虚线。
 * 点票根先「撕」一下（票根位移+微转+回弹）再触发分享，记忆点但不挡操作；
 * 复制口令是独立小钮。颜色走主题+取色 accent。
 */
@Composable
fun TearTicketInvite(
    roomName: String,
    code: String,
    accent: Color,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFlyme.current
    val motion = rememberFlymeMotionEnabled()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // 票根位移（px）：拖动期走橡皮筋阻力（越拉越费劲），
    // 过阈值/快 flick 松手撕下分享，未过阈值弹簧弹回并继承速度。
    val tearX = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    var rawDrag by remember { mutableFloatStateOf(0f) }
    var tearing by remember { mutableStateOf(false) }
    val stubPx = with(density) { 86.dp.toPx() }
    val displayX = if (dragging) {
        // 只许向右撕；向左推几乎不动（阻力尺度减半）
        if (rawDrag >= 0f) FlymeMotion.rubberBand(rawDrag, stubPx)
        else FlymeMotion.rubberBand(rawDrag, stubPx * 0.4f)
    } else tearX.value

    fun tearOff(velocityPx: Float = 0f) {
        if (tearing) return
        tearing = true
        scope.launch {
            tearX.snapTo(displayX)
            tearX.animateTo(stubPx * 0.85f, FlymeMotion.springTear(motion), initialVelocity = velocityPx)
            onShare()
            tearX.animateTo(0f, FlymeMotion.springTear(motion))
            tearing = false
        }
    }

    Row(
        modifier.fillMaxWidth().height(96.dp)
            .shadow(8.dp, RoundedCornerShape(FlymeTokens.radiusCard),
                ambientColor = Color(0x14111114), spotColor = Color(0x14111114))
            .clip(RoundedCornerShape(FlymeTokens.radiusCard))
            .background(c.surface)
            .border(FlymeTokens.borderHairline, c.hairline, RoundedCornerShape(FlymeTokens.radiusCard)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(start = 18.dp, end = 8.dp)) {
            Text(
                "一起听邀请", style = FlymeType.micro,
                fontWeight = FontWeight.Bold, color = accent,
            )
            Text(
                roomName.ifBlank { "一起听房间" }, style = FlymeType.cardTitle,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    code, style = FlymeType.sheetTitle, fontWeight = FontWeight.Bold,
                    color = c.ink, fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(c.inset)
                        .flymeClickable("复制口令 $code") { onCopy() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.ContentCopy, null, tint = c.ink2, modifier = Modifier.size(16.dp))
                }
            }
        }
        // 齿孔
        Canvas(Modifier.width(1.dp).height(72.dp)) {
            drawLine(
                c.ink3.copy(alpha = 0.55f), Offset(0f, 0f), Offset(0f, size.height),
                strokeWidth = 1.6f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 5f)),
            )
        }
        Column(
            Modifier.width(86.dp).fillMaxSize()
                .graphicsLayer {
                    translationX = displayX
                    rotationZ = (displayX / stubPx) * 4f
                    alpha = 1f - (displayX / stubPx).coerceIn(0f, 1f) * 0.3f
                }
                .background(accent.copy(alpha = if (c.dark) 0.22f else 0.12f))
                .draggable(
                    state = rememberDraggableState { delta -> rawDrag += delta },
                    orientation = Orientation.Horizontal,
                    enabled = !tearing,
                    onDragStarted = {
                        scope.launch { tearX.stop() }
                        rawDrag = tearX.value
                        dragging = true
                    },
                    onDragStopped = { velocityPx ->
                        dragging = false
                        val thresholdPx = with(density) { FlymeMotion.TEAR_THRESHOLD_DP.dp.toPx() }
                        val flingPx = with(density) { FlymeMotion.TEAR_FLING_DP_PER_SEC.dp.toPx() }
                        if (rawDrag > thresholdPx || velocityPx > flingPx) {
                            tearOff(velocityPx)
                        } else {
                            scope.launch {
                                tearX.snapTo(displayX)
                                tearX.animateTo(0f, FlymeMotion.springTear(motion), initialVelocity = velocityPx)
                            }
                        }
                    },
                )
                .flymeClickable("撕下票根，分享邀请链接") { tearOff() },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Outlined.Share, null, tint = accent, modifier = Modifier.size(22.dp))
            Spacer(Modifier.height(5.dp))
            Text(
                "分享邀请", style = FlymeType.caption,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
        }
    }
}

// -------------------------------------------------------------- Queue Stack
/**
 * 队列卡片堆：当前曲居中大卡，前后曲在两侧露边叠放。
 * 横滑/点侧卡切换到那首（真切歌），下方列表仍是完整队列管理。
 * 只渲染当前±2 共 5 张，耗电与图片加载都可控。
 */
@Composable
fun QueueStackSlider(
    queue: List<Track>,
    currentIndex: Int,
    coverOf: (Track) -> String,
    onJump: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFlyme.current
    val motion = rememberFlymeMotionEnabled()
    if (queue.isEmpty() || currentIndex !in queue.indices) return
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val stepPx = with(density) { FlymeMotion.STACK_STEP_DP.dp.toPx() }
    // 连续卡位：拖动 1:1 跟手，松手速度投影决定飞出切歌还是弹回；
    // 飞出动画与切歌同时发生（先提交 onJump，卡位连续不断裂）。
    val pos = remember { Animatable(currentIndex.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    var rawPos by remember { mutableFloatStateOf(currentIndex.toFloat()) }
    // 本组件已提交的目标：外部 currentIndex 变到它时别重复跑动画抢速度
    var committed by remember { mutableIntStateOf(currentIndex) }
    val displayPos = if (dragging) {
        FlymeMotion.rubberClamp(rawPos, 0f, queue.lastIndex.toFloat(), 0.5f)
    } else pos.value

    fun flyTo(target: Int, velocityCardsPerSec: Float = 0f, commit: Boolean = true) {
        val t = target.coerceIn(0, queue.lastIndex)
        if (commit && t != currentIndex) {
            committed = t
            onJump(t)
        }
        scope.launch {
            pos.snapTo(displayPos)
            pos.animateTo(t.toFloat(), FlymeMotion.springStackSettle(motion),
                initialVelocity = velocityCardsPerSec)
        }
    }

    // 自动切歌/列表点歌等外部变化：弹簧跟到新当前曲（拖动中不抢手）
    LaunchedEffect(currentIndex) {
        if (!dragging && currentIndex != committed && abs(pos.value - currentIndex) > 0.01f) {
            committed = currentIndex
            pos.animateTo(currentIndex.toFloat(), FlymeMotion.springStackSettle(motion))
        } else if (currentIndex == committed) {
            // 已由飞出动画负责落位
        }
    }

    Box(
        modifier.fillMaxWidth().height(150.dp)
            .draggable(
                state = rememberDraggableState { delta -> rawPos -= delta / stepPx },
                orientation = Orientation.Horizontal,
                onDragStarted = {
                    scope.launch { pos.stop() }
                    rawPos = pos.value
                    dragging = true
                },
                onDragStopped = { velocityPx ->
                    dragging = false
                    val velocityCards = -velocityPx / stepPx
                    val projected = displayPos + velocityCards * FlymeMotion.GESTURE_PROJECTION_SEC
                    // 一次最多切一首：投影定方向，阈值即半个卡位
                    val target = when {
                        projected > currentIndex + 0.5f -> currentIndex + 1
                        projected < currentIndex - 0.5f -> currentIndex - 1
                        else -> currentIndex
                    }
                    flyTo(target, velocityCards)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        val center = displayPos.roundToInt()
        for (idx in (center - 2)..(center + 2)) {
            if (idx !in queue.indices) continue
            val t = queue[idx]
            val rel = idx - displayPos
            val depth = abs(rel).coerceAtMost(2f)
            val scale = 1f - depth * (26f / 104f)
            Column(
                Modifier.offset(x = (rel * FlymeMotion.STACK_STEP_DP).dp)
                    .zIndex(10f - depth)
                    .graphicsLayer {
                        rotationZ = rel * 4f
                        scaleX = scale
                        scaleY = scale
                        alpha = 1f - depth * 0.22f
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.shadow(
                        if (abs(rel) < 0.5f) 12.dp else 5.dp,
                        RoundedCornerShape(FlymeTokens.radiusCoverLarge),
                        ambientColor = Color(0x1A111114), spotColor = Color(0x1A111114),
                    ).clip(RoundedCornerShape(FlymeTokens.radiusCoverLarge))
                        .then(
                            if (idx == currentIndex) Modifier.border(
                                2.dp, c.emerald,
                                RoundedCornerShape(FlymeTokens.radiusCoverLarge),
                            ) else Modifier,
                        )
                        .flymeClickable(
                            if (idx == currentIndex) "正在播放《${t.name}》"
                            else "切到《${t.name}》",
                        ) { if (idx != currentIndex) flyTo(idx) },
                ) {
                    CoverImage(
                        coverOf(t), t.name, 104,
                        FlymeTokens.radiusCoverLarge.value.toInt(),
                    )
                }
                if (idx == center) {
                    Spacer(Modifier.height(7.dp))
                    Text(
                        t.name, style = FlymeType.bodySmall,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(180.dp), textAlign = TextAlign.Center,
                    )
                    Text(
                        t.artistText, style = FlymeType.micro, color = c.ink2,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(180.dp), textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}
