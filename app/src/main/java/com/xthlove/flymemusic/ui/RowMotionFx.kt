package com.xthlove.flymemusic.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xthlove.flymemusic.data.Batch4AStore
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 动效批次 B · 歌曲行四件套（09 长按预览 / 10 收藏飞入 /
 * 20 左滑操作 / 25 歌单封面拼图；21 搜索展开在 LibraryPage）。
 *
 * 强度口径与全站一致：rememberFlymeMotionIntensity()
 * 2 拉满 / 1 克制（幅度乘 FlymeMotion.amplitude）/ 0 关闭
 * （snap 落位、功能一字不少）。时长/弹簧只走 FlymeMotion token，
 * 颜色只走 LocalFlyme + LocalGlobalTint 主题取色。
 * 核心播放优先：本文件不碰 identityKey / 队列解析，试听与
 * 下一首/下载都复用调用方与播放器既有入口，点哪播哪不变。
 */

// ------------------------------------------------------------------
// 10 · 收藏飞入曲库
// ------------------------------------------------------------------

/** 一次收藏飞入请求：起点为收藏钮在 root 坐标系的中心（px）。 */
data class FavoriteFlyRequest(
    val id: Long,
    val coverUrl: String,
    val name: String,
    val fromRoot: Offset,
)

/**
 * 收藏飞入总线：TrackRow（任意页面）点收藏时写入，AppRoot 的
 * [FavoriteFlyHost] 统一播放弧线动画。走单例而非 CompositionLocal，
 * 是因为宿主只能在 AppRoot 插入一处、且须盖在底栏之上绘制；
 * 触发点遍布各页，单例最省接线。取消收藏不写入（不飞）。
 */
object FavoriteFlyBus {
    var request by mutableStateOf<FavoriteFlyRequest?>(null)
        private set
    private var seq = 0L

    fun launch(coverUrl: String, name: String, fromRoot: Offset) {
        seq += 1
        request = FavoriteFlyRequest(seq, coverUrl, name, fromRoot)
    }

    fun clear(id: Long) {
        if (request?.id == id) request = null
    }
}

/**
 * 收藏飞入宿主（AppRoot 插入一处，盖在内容与底栏之上）：
 * 小封面（带爱心角标）沿二次贝塞尔弧线飞向底部曲库 Tab
 * （第 2 个 Tab，落点按 dock 几何推算：左右 16dp、栏高 60dp、
 * 栏内边距 6dp、项间距 4dp，与 BottomBar 同口径），落点处
 * 曲库图标克隆轻弹 + 一圈取色光环扩散。强度 0 不飞不弹
 * （收藏本身已生效，功能不少）；克制档弧高与弹幅乘 amplitude。
 */
@Composable
fun FavoriteFlyHost() {
    val intensity = rememberFlymeMotionIntensity()
    val req = FavoriteFlyBus.request ?: return
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    val density = LocalDensity.current
    val amp = FlymeMotion.amplitude(intensity)
    val dockBottom = flymeDockBottomPadding()
    val dockMaxWidth = flymeDockMaxWidth()
    val navBottomPx = WindowInsets.navigationBars.getBottom(density)

    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    var rootPos by remember { mutableStateOf(Offset.Zero) }
    val progress = remember(req.id) { Animatable(0f) }
    val pulse = remember(req.id) { Animatable(0f) }
    LaunchedEffect(req.id, intensity) {
        if (intensity <= 0) {
            // 关闭档直接吞掉请求，不留残影等下次强度变化时补飞
            FavoriteFlyBus.clear(req.id)
            return@LaunchedEffect
        }
        progress.snapTo(0f)
        pulse.snapTo(0f)
        progress.animateTo(
            1f,
            tween(
                FlymeMotion.DURATION_REVEAL,
                easing = FlymeMotion.easeDecelerate,
            ),
        )
        pulse.animateTo(
            1f,
            tween(FlymeMotion.DURATION_STANDARD, easing = FlymeMotion.easeDecelerate),
        )
        FavoriteFlyBus.clear(req.id)
    }

    if (intensity <= 0) return
    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned {
                rootSize = it.size
                rootPos = it.positionInRoot()
            }
            .clearAndSetSemantics { },
    ) {
        if (rootSize == IntSize.Zero) return@Box
        val wPx = rootSize.width.toFloat()
        val hPx = rootSize.height.toFloat()
        // 曲库 Tab 中心（dock 居中限宽，曲库为 4 项中第 2 项）
        val target = with(density) {
            val dockW = minOf(wPx, dockMaxWidth.toPx())
            val dockLeft = (wPx - dockW) / 2f
            val barLeft = dockLeft + 16.dp.toPx()
            val barW = dockW - 32.dp.toPx()
            val itemW = (barW - 12.dp.toPx() - 12.dp.toPx()) / 4f
            val cx = barLeft + 6.dp.toPx() + itemW * 1.5f + 4.dp.toPx()
            val cy = hPx - navBottomPx - dockBottom.toPx() - 30.dp.toPx()
            Offset(cx, cy)
        }
        val from = req.fromRoot - rootPos
        val p = progress.value
        // 弧线控制点：中点上方抬高，克制档弧更平
        val liftPx = with(density) { (130f * amp).dp.toPx() }
        val control = Offset(
            (from.x + target.x) / 2f,
            minOf(from.y, target.y) - liftPx,
        )
        val pos = Offset(
            (1 - p) * (1 - p) * from.x + 2 * (1 - p) * p * control.x + p * p * target.x,
            (1 - p) * (1 - p) * from.y + 2 * (1 - p) * p * control.y + p * p * target.y,
        )
        val sizeDp = 58f + (26f - 58f) * p
        val alpha = when {
            p < 0.85f -> 1f
            else -> (1f - (p - 0.85f) / 0.15f).coerceIn(0f, 1f)
        }
        if (p < 1f) {
            Box(
                Modifier.offset {
                    IntOffset(
                        (pos.x - with(density) { (sizeDp / 2).dp.toPx() }).roundToInt(),
                        (pos.y - with(density) { (sizeDp / 2).dp.toPx() }).roundToInt(),
                    )
                }.graphicsLayer { this.alpha = alpha },
            ) {
                Box(
                    Modifier.size(sizeDp.dp)
                        .shadow(8.dp, RoundedCornerShape(10.dp))
                        .clip(RoundedCornerShape(10.dp)),
                ) {
                    CoverImage(req.coverUrl, req.name, sizeDp.roundToInt(), 10)
                }
                // 爱心角标：飞的是「收藏」这件事，不只是封面
                Box(
                    Modifier.align(Alignment.BottomEnd)
                        .offset(x = 4.dp, y = 4.dp)
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(c.accentColor(tint)),
                    contentAlignment = Alignment.Center,
                ) {
                    FineIcon(FineGlyph.HeartFill, c.onAccent, Modifier.size(10.dp))
                }
            }
        }
        // 落点轻弹：曲库图标克隆放大回落 + 光环扩散（真图标在
        // BottomBar 内不可达，克隆同位同形，视觉上即图标在弹）
        val pulseP = pulse.value
        if (pulseP > 0f) {
            val bounce = sin(pulseP * PI).toFloat()
            val ringSize = 34f + 52f * pulseP * amp
            Box(
                Modifier.offset {
                    IntOffset(
                        (target.x - with(density) { (ringSize / 2).dp.toPx() }).roundToInt(),
                        (target.y - with(density) { (ringSize / 2).dp.toPx() }).roundToInt(),
                    )
                }.size(ringSize.dp)
                    .border(
                        1.5.dp,
                        c.accentColor(tint).copy(alpha = (1f - pulseP) * 0.55f),
                        CircleShape,
                    ),
            )
            Box(
                Modifier.offset {
                    IntOffset(
                        (target.x - with(density) { 11.dp.toPx() }).roundToInt(),
                        (target.y - with(density) { 16.dp.toPx() }).roundToInt(),
                    )
                }.graphicsLayer {
                    val s = 1f + 0.38f * amp * bounce
                    scaleX = s; scaleY = s
                    this.alpha = bounce
                },
            ) {
                FineIcon(
                    FineGlyph.Library, c.accentColor(tint),
                    Modifier.size(22.dp),
                )
            }
        }
    }
}

// ------------------------------------------------------------------
// 09 · 长按预览试听
// ------------------------------------------------------------------

/**
 * 长按预览卡：封面 + 歌名/歌手 + 试听按钮。与现有长按菜单
 * 融合而非抢占——原菜单（下一首/队列/下载/加入歌单…）收进
 * 卡内「···」一 tap 直达，收藏也在卡内；长按先看清是哪首、
 * 先试听，再决定要不要进菜单。点卡外 / 点试听后关闭；
 * 松手不关（否则试听钮点不到，与 iOS 上下文预览同口径）。
 * 试听走调用方 onPlay（列表上下文队列，点哪播哪口径不变）；
 * 当前曲则按钮变暂停/继续，走播放器 toggle。
 * 强度 0 snap 显形，1 浮起幅度乘 amplitude。
 */
@Composable
fun TrackPreviewDialog(
    track: Track,
    coverUrl: String,
    isFavorite: Boolean,
    isCurrent: Boolean,
    playingNow: Boolean,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onMore: (() -> Unit)?,
) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    val intensity = rememberFlymeMotionIntensity()
    val amp = FlymeMotion.amplitude(intensity)
    val density = LocalDensity.current
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val p by animateFloatAsState(
        if (shown) 1f else 0f,
        FlymeMotion.springSettle(intensity > 0),
        label = "trackPreview",
    )
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier.fillMaxSize()
                .background(Color.Black.copy(alpha = 0.32f * p))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onDismiss() },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.padding(horizontal = 36.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = p.coerceIn(0f, 1f)
                        val s = 1f - (1f - p) * 0.08f * amp
                        scaleX = s; scaleY = s
                        translationY = (1f - p) * 18f * density.density * amp
                    }
                    .shadow(18.dp, RoundedCornerShape(28.dp))
                    .clip(RoundedCornerShape(28.dp))
                    .background(c.surface)
                    .border(0.5.dp, c.hairline, RoundedCornerShape(28.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { /* 卡内点按不关闭 */ }
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CoverImage(coverUrl, track.name, 148, 20)
                Spacer(Modifier.height(14.dp))
                Text(
                    track.name, style = FlymeType.title,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Text(
                    if (track.album.isNotBlank()) {
                        "${track.artistText} · ${track.album}"
                    } else {
                        track.artistText
                    },
                    style = FlymeType.caption, color = c.ink2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(Modifier.height(18.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // 试听主按钮：真实播放该曲（调用方队列上下文）
                    val playLabel = when {
                        playingNow -> "暂停"
                        isCurrent -> "继续播放"
                        else -> "试听播放"
                    }
                    Box(
                        Modifier.height(48.dp)
                            .flymeClickable("$playLabel《${track.name}》") {
                                onPlay()
                            }
                            .shadow(5.dp, RoundedCornerShape(FlymeTokens.radiusChip))
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.selectedBrush(tint))
                            .padding(horizontal = 22.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (playingNow) Icons.Outlined.Pause
                                else Icons.Outlined.PlayArrow,
                                null, tint = c.onInk,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                playLabel, style = FlymeType.body,
                                fontWeight = FontWeight.SemiBold, color = c.onInk,
                            )
                        }
                    }
                    // 收藏飞入由调用方 onToggleFavorite 统一触发
                    // （含访客门禁与起飞点），卡内不重复 launch
                    InsetIconButton(
                        icon = if (isFavorite) Icons.Filled.Favorite
                        else Icons.Outlined.FavoriteBorder,
                        desc = if (isFavorite) "取消收藏《${track.name}》"
                        else "收藏《${track.name}》",
                        active = isFavorite,
                        visualSize = 44, iconSize = 20,
                        onClick = onToggleFavorite,
                    )
                    if (onMore != null) {
                        InsetIconButton(
                            icon = Icons.Outlined.MoreHoriz,
                            desc = "《${track.name}》的更多操作",
                            visualSize = 44, iconSize = 22,
                        ) {
                            onDismiss()
                            onMore()
                        }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------
// 20 · 歌曲行左滑操作
// ------------------------------------------------------------------

/** 同时只开一行：新行滑开时旧行自动收回。 */
private object SwipeRowBus {
    var openId by mutableStateOf<Any?>(null)
}

/**
 * 歌曲行左滑：跟手 1:1、越界橡皮筋（FlymeMotion.rubberClamp）、
 * 松手按速度投影（GESTURE_PROJECTION_SEC）决定吸附开/关，
 * 弹簧可中断继承手指速度。露出三个真实操作：收藏/取消收藏、
 * 下一首播放、下载（均复用既有入口）。横向手势只在横向
 * 超过触摸阈值后认领，与列表纵滑不冲突；行已滑开时点行身
 * 先收回不误播（consumeClickIfOpen）。强度 0 吸附 snap、
 * 手势与功能照常；克制档不缩减滑动距离（露出的操作区是
 * 功能几何，不是装饰幅度）。
 */
@Composable
fun SwipeTrackRow(
    enabled: Boolean,
    trackName: String,
    isFavorite: Boolean,
    onToggleFavorite: () -> Unit,
    onPlayNext: () -> Unit,
    onDownload: () -> Unit,
    content: @Composable (consumeClickIfOpen: () -> Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    val intensity = rememberFlymeMotionIntensity()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val actionWidthPx = with(density) { 186.dp.toPx() }
    val offset = remember { Animatable(0f) }
    val rowId = remember { Any() }
    var raw by remember { mutableFloatStateOf(0f) }

    fun settle(target: Float, velocity: Float = 0f) {
        raw = target
        scope.launch {
            offset.animateTo(
                target,
                FlymeMotion.springStackSettle(intensity > 0),
                initialVelocity = velocity,
            )
        }
    }
    fun close() {
        if (SwipeRowBus.openId === rowId) SwipeRowBus.openId = null
        settle(0f)
    }
    LaunchedEffect(SwipeRowBus.openId) {
        if (SwipeRowBus.openId !== rowId && offset.value < -1f) settle(0f)
    }
    DisposableEffect(rowId) {
        onDispose {
            if (SwipeRowBus.openId === rowId) SwipeRowBus.openId = null
        }
    }
    val actionsVisible by remember {
        derivedStateOf { offset.value < -1f }
    }
    if (!enabled) {
        content { false }
        return
    }

    Box(Modifier.fillMaxWidth()) {
        if (actionsVisible) {
            Row(
                Modifier.matchParentSize(),
                horizontalArrangement = Arrangement.End,
            ) {
                SwipeAction(
                    label = if (isFavorite) "取消收藏" else "收藏",
                    desc = if (isFavorite) "取消收藏《$trackName》"
                    else "收藏《$trackName》",
                    bg = c.accentColor(tint), fg = c.onAccent,
                    reveal = { (-offset.value / actionWidthPx).coerceIn(0f, 1f) },
                    onAction = { onToggleFavorite(); close() },
                ) {
                    Icon(
                        if (isFavorite) Icons.Filled.Favorite
                        else Icons.Outlined.FavoriteBorder,
                        null, tint = c.onAccent, modifier = Modifier.size(20.dp),
                    )
                }
                SwipeAction(
                    label = "下一首",
                    desc = "下一首播放《$trackName》",
                    bg = c.selected, fg = c.onInk,
                    reveal = { (-offset.value / actionWidthPx).coerceIn(0f, 1f) },
                    onAction = { onPlayNext(); close() },
                ) {
                    Icon(
                        Icons.Outlined.SkipNext, null, tint = c.onInk,
                        modifier = Modifier.size(20.dp),
                    )
                }
                SwipeAction(
                    label = "下载",
                    desc = "下载《$trackName》",
                    bg = c.inset, fg = c.ink,
                    reveal = { (-offset.value / actionWidthPx).coerceIn(0f, 1f) },
                    onAction = { onDownload(); close() },
                ) {
                    Icon(
                        Icons.Outlined.Download, null, tint = c.ink,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        Box(
            Modifier.offset { IntOffset(offset.value.roundToInt(), 0) }
                .background(c.surface)
                .pointerInput(rowId, intensity) {
                    val tracker = VelocityTracker()
                    detectHorizontalDragGestures(
                        onDragStart = {
                            tracker.resetTracking()
                            raw = offset.value
                            scope.launch { offset.stop() }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            tracker.addPosition(change.uptimeMillis, change.position)
                            raw += dragAmount
                            val display = FlymeMotion.rubberClamp(
                                raw, -actionWidthPx, 0f, actionWidthPx,
                            )
                            scope.launch { offset.snapTo(display) }
                        },
                        onDragEnd = {
                            val v = tracker.calculateVelocity().x
                            val projected = offset.value +
                                v * FlymeMotion.GESTURE_PROJECTION_SEC
                            if (projected < -actionWidthPx / 2f) {
                                SwipeRowBus.openId = rowId
                                settle(-actionWidthPx, v)
                            } else {
                                close()
                            }
                        },
                        onDragCancel = {
                            if (offset.value < -actionWidthPx / 2f) {
                                SwipeRowBus.openId = rowId
                                settle(-actionWidthPx)
                            } else {
                                close()
                            }
                        },
                    )
                },
        ) {
            content {
                if (offset.value < -8f) {
                    close()
                    true
                } else {
                    false
                }
            }
        }
    }
}

@Composable
private fun SwipeAction(
    label: String,
    desc: String,
    bg: Color,
    fg: Color,
    reveal: () -> Float,
    onAction: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Box(
        Modifier.width(62.dp).fillMaxHeight()
            .background(bg)
            .flymeClickable(desc, pressScale = 0.97f, onClick = onAction),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.graphicsLayer {
                val r = reveal()
                alpha = r
                val s = 0.8f + 0.2f * r
                scaleX = s; scaleY = s
            },
        ) {
            icon()
            Spacer(Modifier.height(3.dp))
            Text(
                label, style = FlymeType.micro, color = fg,
                fontWeight = FontWeight.Medium, maxLines = 1,
            )
        }
    }
}

// ------------------------------------------------------------------
// 25 · 歌单封面四拼图
// ------------------------------------------------------------------

/**
 * 自建歌单封面：有生成封面时原样显示它（不覆盖）；无生成
 * 封面时用歌单内真实歌曲封面四拼图（去重取前 4 张，不足
 * 4 张循环补齐格子；只有 1 张或 0 张回落单图/占位）。
 * 入场拼合：四格从中心外扩位错位 + 淡入，逐格错峰
 * （tweenStandard + 40ms 级差），强度 0 直接拼好，
 * 克制档位错乘 amplitude。
 */
@Composable
fun PlaylistMosaicCover(
    playlistId: String,
    name: String,
    size: Int,
    radius: Int = 12,
    tracks: List<Track>,
    coverOf: (Track) -> String = { it.coverUrl },
) {
    val c = LocalFlyme.current
    val intensity = rememberFlymeMotionIntensity()
    val amp = FlymeMotion.amplitude(intensity)
    val context = LocalContext.current
    val store = remember { Batch4AStore.get(context) }
    val meta by store.coverMeta.collectAsState()
    val hasGenerated = meta.containsKey(playlistId) &&
        store.coverFile(playlistId).exists()
    if (hasGenerated) {
        UserPlaylistCoverImage(playlistId, name, size, radius)
        return
    }
    val urls = remember(tracks) {
        tracks.map { coverOf(it) }.filter { it.isNotBlank() }
            .distinct().take(4)
    }
    if (urls.size < 2) {
        CoverImage(urls.firstOrNull() ?: "", name, size, radius)
        return
    }
    val cells = List(4) { urls[it % urls.size] }
    val cellNames = List(4) { i ->
        tracks.firstOrNull { coverOf(it) == cells[i] }?.name ?: name
    }
    val progresses = remember(playlistId, urls) {
        List(4) { Animatable(0f) }
    }
    LaunchedEffect(playlistId, urls, intensity) {
        if (intensity <= 0) {
            progresses.forEach { it.snapTo(1f) }
        } else {
            progresses.forEachIndexed { i, anim ->
                launch {
                    anim.snapTo(0f)
                    anim.animateTo(
                        1f,
                        tween(
                            FlymeMotion.DURATION_STANDARD,
                            delayMillis = i * 40,
                            easing = FlymeMotion.easeDecelerate,
                        ),
                    )
                }
            }
        }
    }
    val density = LocalDensity.current
    val gap = 1.5f
    val cell = (size - gap) / 2f
    Box(
        Modifier.size(size.dp)
            .clip(RoundedCornerShape(radius.dp))
            .background(c.inset)
            .clearAndSetSemantics { },
    ) {
        cells.forEachIndexed { i, url ->
            val col = i % 2
            val row = i / 2
            val p = progresses[i].value
            Box(
                Modifier.offset(
                    x = (col * (cell + gap)).dp,
                    y = (row * (cell + gap)).dp,
                ).graphicsLayer {
                    alpha = p.coerceIn(0f, 1f)
                    // 从中心向外拼合：未拼好时向中心收拢 + 微缩
                    val dx = if (col == 0) 1f else -1f
                    val dy = if (row == 0) 1f else -1f
                    translationX = dx * (1f - p) * cell * density.density * 0.35f * amp
                    translationY = dy * (1f - p) * cell * density.density * 0.35f * amp
                    val s = 1f - (1f - p) * 0.12f * amp
                    scaleX = s; scaleY = s
                },
            ) {
                CoverImage(url, cellNames[i], kotlin.math.ceil(cell).toInt(), 0)
            }
        }
    }
}
