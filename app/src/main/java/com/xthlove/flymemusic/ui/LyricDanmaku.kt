package com.xthlove.flymemusic.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.danmakuAlpha
import com.xthlove.flymemusic.data.danmakuDensity
import com.xthlove.flymemusic.data.danmakuEnabled
import com.xthlove.flymemusic.data.danmakuSpeed
import com.xthlove.flymemusic.data.danmakuTextScale
import com.xthlove.flymemusic.data.migrateDanmakuReadableDefaults
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 歌词弹幕：真实歌词行横飘过歌词页上部带（调用方给位置/高度，
 * 避开约 36% 视口处的当前行核心区与底部控制），不造任何假弹幕。
 * 内容层级随密度：默认清爽档（密度 25%）只飘当前句、2 条轨道、
 * 同屏最多 3 条；中密度加下一句（淡、小、延迟飘入），高密度
 * 再加上一句（更淡、更小）与第 3 条轨道，同屏硬上限 5 条。
 * 轨高 52dp、胶囊内边距与字号都放大一档，字与字、行与行之间
 * 留足呼吸，不再挤成一片看不清。
 *
 * 流畅度设计（旧版每 500ms 位置节拍重组整个覆盖层 + 每条弹幕
 * 一个 Text 布局）：
 * - 播放状态与设置都经 derivedStateOf 收窄：位置节拍只在行号/
 *   曲目/播放态真的变化时才重组覆盖层，无关设置变更零重组；
 * - 全部弹幕画在单个 Canvas 上，文本在飘入时测量一次并缓存
 *   TextLayoutResult，帧循环只推进 x 坐标并递增一个只在绘制
 *   阶段被读的 tick——每帧零重组、零布局；文字不加描边
 *   （旧版 2.2dp Stroke 描边版 layout 实测按深色描边、
 *   描边，SemiBold 字形被描边糊成一团），可读性靠胶囊底色；
 * - 帧循环只在「开启 + 播放中 + 有弹幕」时跑，暂停即冻结在
 *   原地（恢复不跳位），无弹幕/关闭时不占 vsync；
 * - 同屏硬上限 5 条（密度映射 2..5），同轨按队尾排队入场、
 *   全弹幕同速，永不重叠追尾；切歌/seek 大跳/关闭立即清空。
 *
 * 触摸：Canvas 不注册任何 pointerInput，整层触摸穿透到歌词
 * 列表（滑动/seek/按钮不受影响）；读屏语义清空，不重复朗读。
 * 速度/透明度改动由帧循环与绘制直接读最新配置，即时生效且
 * 不重启动画、不跳位；密度/字号对下一条飘入的弹幕生效，
 * 密度调低时立即裁掉超出上限的旧弹幕。
 */

private data class DanmakuConfig(
    val enabled: Boolean,
    val speed: Float,
    val alpha: Float,
    val density: Float,
    val textScale: Float,
)

private data class DanmakuLineInfo(
    val trackKey: String?,
    val idx: Int,
    val isPlaying: Boolean,
    val current: String,
    val next: String,
    val prev: String,
)

private enum class DanmakuKind(
    val baseSp: Float,
    val weight: FontWeight,
    val alphaFactor: Float,
) {
    CURRENT(17.5f, FontWeight.Medium, 1f),
    NEXT(15f, FontWeight.Normal, 0.72f),
    PREV(14f, FontWeight.Normal, 0.5f),
}

private class DanmakuItem(
    val id: Long,
    val kind: DanmakuKind,
    val text: String,
    // 轨道号入场时定死：同轨判定按轨道号，不按 y 反推——字号/
    // 密度中途改动会改变轨高，按 y 反推会认错轨、新弹幕直接
    // 压到旧弹幕身上
    val lane: Int,
    val layout: TextLayoutResult,
    val capsuleW: Float,
    val capsuleH: Float,
    val padX: Float,
    val padY: Float,
    val y: Float,
    var x: Float,
)

/** 密度 0..1 → 同屏上限 2..5（硬上限，默认 25% 时最多 3 条）。 */
private fun danmakuMaxItems(density: Float): Int =
    (2 + (density.coerceIn(0f, 1f) * 3).roundToInt()).coerceIn(2, 5)

/** 密度 → 期望轨道数（最多 3 轨，实际还受覆盖带高度/字号钳制）。 */
private fun danmakuLanes(density: Float): Int =
    if (density < 0.45f) 2 else 3

@Composable
fun LyricDanmakuOverlay(
    vm: AppViewModel,
    palette: CoverPalette,
    modifier: Modifier = Modifier,
    /** 歌词页真正可见（当前页+前台）才运行：Pager 预组合的
     *  不可见歌词页不跑帧循环、不飘入新弹幕，冻结在原地。 */
    active: Boolean = true,
) {
    // 设置收窄：settingsVersion 每次变更都重算，但配置相等时
    // derivedStateOf 不通知下游，无关设置改动不重组覆盖层
    val settingsState = vm.store.settingsVersion.collectAsState()
    val config by remember {
        derivedStateOf {
            settingsState.value // 订阅版本号，值本身不用
            DanmakuConfig(
                enabled = vm.store.danmakuEnabled,
                speed = vm.store.danmakuSpeed,
                alpha = vm.store.danmakuAlpha,
                density = vm.store.danmakuDensity,
                textScale = vm.store.danmakuTextScale,
            )
        }
    }
    // 播放状态收窄：500ms 位置节拍只在行号/曲目/播放态变化时
    // 才让覆盖层重组；行号用二分查找（歌词按时间有序）
    val playerState = vm.player.state.collectAsState()
    val lineInfo by remember {
        derivedStateOf {
            val s = playerState.value
            val offsetMs = vm.store.lyricOffsetMs
            val lyrics = s.lyrics
            var lo = 0
            var hi = lyrics.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (lyrics[mid].timeMs + offsetMs <= s.positionMs) lo = mid + 1
                else hi = mid
            }
            val idx = lo - 1
            DanmakuLineInfo(
                trackKey = s.current?.key,
                idx = idx,
                isPlaying = s.isPlaying,
                current = lyrics.getOrNull(idx)?.text?.trim().orEmpty(),
                next = lyrics.getOrNull(idx + 1)?.text?.trim().orEmpty(),
                prev = lyrics.getOrNull(idx - 1)?.text?.trim().orEmpty(),
            )
        }
    }

    // 旧默认太密：首次进歌词页一次性换成清爽默认（见 PartyStore）
    LaunchedEffect(Unit) { vm.store.migrateDanmakuReadableDefaults() }
    val items = remember { mutableStateListOf<DanmakuItem>() }
    val hasItems by remember { derivedStateOf { items.isNotEmpty() } }
    // 帧 tick：只在 Canvas 绘制阶段被读，递增只触发重绘不重组
    val frameTick = remember { mutableLongStateOf(0L) }
    var overlaySize by remember { mutableStateOf(IntSize.Zero) }
    val sizeReady = overlaySize.width > 0 && overlaySize.height > 0

    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val configState = rememberUpdatedState(config)
    val lineInfoState = rememberUpdatedState(lineInfo)
    val sizeState = rememberUpdatedState(overlaySize)
    val densityState = rememberUpdatedState(density)
    val activeState = rememberUpdatedState(active)
    // 上次飘入的行/曲，用于识别切歌与 seek 大跳（清残留）
    val lastSpawn = remember { object { var track: String? = null; var idx = Int.MIN_VALUE } }

    fun spawn(kind: DanmakuKind, text: String, id: Long): Boolean {
        // 同文去重：下一句预览飘入后轮到它成当前句、或副歌同句
        // 重复时，屏上只留一条，不出现两条一模一样的弹幕
        if (text.isBlank() || items.any { it.id == id || it.text == text }) return false
        val cfg = configState.value
        val size = sizeState.value
        if (size.width <= 0 || size.height <= 0) return false
        val d = densityState.value
        val widthPx = size.width.toFloat()
        // 同屏上限：当前句满了挤掉最旧的一条（多半早已过时，
        // 不能为了保旧当前句把刚飘入的下一句预览挤掉）；
        // 非当前句满了只挤非当前句，挤不动就放弃飘入
        val maxItems = danmakuMaxItems(cfg.density)
        if (items.size >= maxItems) {
            val evict = if (kind == DanmakuKind.CURRENT) items.firstOrNull()
                else items.firstOrNull { it.kind != DanmakuKind.CURRENT }
            if (evict == null) return false
            items.remove(evict)
        }
        val padX = with(d) { 15.dp.toPx() }
        val padY = with(d) { 7.dp.toPx() }
        val fontSp = kind.baseSp * cfg.textScale
        val style = TextStyle(
            fontSize = fontSp.sp,
            lineHeight = (fontSp * 1.45f).sp,
            fontWeight = kind.weight,
            letterSpacing = if (kind == DanmakuKind.CURRENT) 0.3.sp else 0.1.sp,
        )
        // 胶囊最宽 82% 屏宽，长句省略号截断（不撑满、不换行跳动）
        val maxTextW = (widthPx * 0.82f - padX * 2).toInt().coerceAtLeast(1)
        val constraints = Constraints(maxWidth = maxTextW)
        val layout = measurer.measure(
            text, style, overflow = TextOverflow.Ellipsis,
            softWrap = false, maxLines = 1, constraints = constraints,
        )
        val capsuleW = layout.size.width + padX * 2
        val capsuleH = layout.size.height + padY * 2
        // 轨道：高度装得下几条用几条（字号大时自动减轨，不侵入歌词核心区）。
        // 轨高取「52dp×弹幕字号」与「真实胶囊高+10dp」较大者：
        // 系统大字体（fontScale 最高 1.75）会把 sp 撑大，旧轨高
        // 只算弹幕字号、胶囊比轨高，上下轨直接重叠。
        val laneH = max(
            with(d) { 52.dp.toPx() } * cfg.textScale,
            capsuleH + with(d) { 10.dp.toPx() },
        )
        val fitLanes = floor(size.height / laneH).toInt().coerceIn(1, 3)
        val lanes = minOf(danmakuLanes(cfg.density), fitLanes)
        // 选轨：按同轨队尾排队入场（全弹幕同速，入场不重叠、途中
        // 不追尾；速度倍率中途改动也是全员同速，不会追尾），
        // 取入场最早的轨道。同轨判定按入场时定死的轨道号，
        // 不按 y 反推（轨高随字号变，反推会认错轨导致叠压）。
        // 同轨前后两条至少隔 72dp，不贴尾巴挤在一起
        val gapPx = with(d) { 72.dp.toPx() }
        val entryX = widthPx + with(d) { 10.dp.toPx() }
        fun laneStartX(lane: Int): Float {
            val tailRight = items.filter { it.lane == lane }
                .maxOfOrNull { it.x + it.capsuleW }
            return max(entryX, (tailRight ?: 0f) + gapPx)
        }
        var bestLane = 0
        var bestStartX = Float.MAX_VALUE
        for (lane in 0 until lanes) {
            val startX = laneStartX(lane)
            if (startX < bestStartX) {
                bestStartX = startX
                bestLane = lane
            }
        }
        // 非当前句排队太久（入场时早已过时）就放弃，不刷过期弹幕
        if (kind != DanmakuKind.CURRENT && bestStartX > widthPx * 1.25f) return false
        // 当前句排队超过一条胶囊的距离（短句连发、片头字幕行）：
        // 挤掉该轨最旧的一条再入场，不在屏外排长队飘过期句
        if (kind == DanmakuKind.CURRENT && bestStartX > entryX + capsuleW + gapPx) {
            items.firstOrNull { it.lane == bestLane }?.let { items.remove(it) }
            bestStartX = laneStartX(bestLane)
        }
        val y = (bestLane * laneH + (laneH - capsuleH) / 2f)
            .coerceIn(0f, max(0f, size.height - capsuleH))
        val previewX = minOf(widthPx * 0.60f, widthPx - capsuleW - with(d) { 12.dp.toPx() })
            .coerceAtLeast(with(d) { 8.dp.toPx() })
        val x = if (kind == DanmakuKind.CURRENT && !lineInfoState.value.isPlaying &&
            items.none {
                it.lane == bestLane &&
                    it.x < previewX + capsuleW + gapPx && previewX < it.x + it.capsuleW + gapPx
            }
        ) {
            // 暂停时开启/seek 到这一句：停在可见区作预览，播放后
            // 继续飘；该轨预览位已被占就老实排队，不叠压
            previewX
        } else {
            bestStartX
        }
        items.add(
            DanmakuItem(id, kind, text, bestLane, layout, capsuleW, capsuleH, padX, padY, y, x),
        )
        return true
    }

    // 关闭即清空（切歌/seek 清理在飘入 effect 里按行号差判定）
    LaunchedEffect(config.enabled) {
        if (!config.enabled) {
            items.clear()
            lastSpawn.idx = Int.MIN_VALUE
            lastSpawn.track = null
        }
    }
    // 字号/覆盖带尺寸变化（大字体切换、旋转）：旧弹幕的轨网格
    // 已失效，清空重飘，防新旧轨高混排重叠
    LaunchedEffect(config.textScale, overlaySize) {
        if (items.isNotEmpty()) items.clear()
    }
    // 密度调低立即裁剪到新上限（先裁非当前句）
    LaunchedEffect(config.density, config.enabled) {
        if (!config.enabled) return@LaunchedEffect
        val maxItems = danmakuMaxItems(config.density)
        while (items.size > maxItems) {
            val evict = items.firstOrNull { it.kind != DanmakuKind.CURRENT }
                ?: items.firstOrNull() ?: break
            items.remove(evict)
        }
    }
    // 行变化 → 飘入当前句；下一句/上一句按密度延迟飘入（真实歌词）
    LaunchedEffect(lineInfo.trackKey, lineInfo.idx, config.enabled, sizeReady, active) {
        if (!config.enabled || !sizeReady || !active) return@LaunchedEffect
        val info = lineInfoState.value
        val jumped = info.trackKey != lastSpawn.track ||
            (lastSpawn.idx != Int.MIN_VALUE &&
                kotlin.math.abs(info.idx - lastSpawn.idx) > 1)
        if (jumped) items.clear()
        lastSpawn.track = info.trackKey
        lastSpawn.idx = info.idx
        if (info.idx < 0) return@LaunchedEffect
        val baseId = ((info.trackKey?.hashCode() ?: 0).toLong() shl 32) or
            ((info.idx.toLong() * 4) and 0xFFFFFFFFL)
        spawn(DanmakuKind.CURRENT, info.current, baseId)
        val densityNow = configState.value.density
        if (densityNow >= 0.35f && info.next.isNotBlank()) {
            launch {
                // 下一句晚飘入与当前句错开（2600ms → 1200ms）
                delay((2600 - densityNow * 1400).toLong().coerceIn(1200, 2600))
                val now = lineInfoState.value
                if (activeState.value && now.trackKey == info.trackKey && now.idx == info.idx && now.isPlaying) {
                    spawn(DanmakuKind.NEXT, info.next, baseId + 1)
                }
            }
        }
        if (densityNow >= 0.75f && info.prev.isNotBlank()) {
            launch {
                delay(3200)
                val now = lineInfoState.value
                if (activeState.value && now.trackKey == info.trackKey && now.idx == info.idx && now.isPlaying) {
                    spawn(DanmakuKind.PREV, info.prev, baseId + 2)
                }
            }
        }
    }
    // 帧循环：只推进 x 并触发重绘；暂停/无弹幕/关闭时不跑。
    // 速度每帧读最新配置，滑杆改动即时生效且不跳位；dt 钳制
    // 50ms，卡顿/切后台回来不会瞬移。
    LaunchedEffect(config.enabled, lineInfo.isPlaying, hasItems, active) {
        // 不可见（唱片页/退后台）停帧循环：不占 vsync、不偷跑位置
        if (!config.enabled || !lineInfo.isPlaying || !hasItems || !active) {
            return@LaunchedEffect
        }
        var lastFrame = withFrameMillis { it }
        while (true) {
            val frame = withFrameMillis { it }
            val dt = ((frame - lastFrame) / 1000f).coerceIn(0f, 0.05f)
            lastFrame = frame
            // 基准 54dp/s × 速度倍率（默认 0.8 ≈ 43dp/s，慢飘可读）
            val speedPxPerSec = with(densityState.value) { 54.dp.toPx() } *
                configState.value.speed.coerceIn(0.5f, 2f)
            val removeMargin = with(densityState.value) { 12.dp.toPx() }
            val iterator = items.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                item.x -= speedPxPerSec * dt
                if (item.x + item.capsuleW < -removeMargin) iterator.remove()
            }
            frameTick.longValue++
            if (items.isEmpty()) break
        }
    }

    if (!config.enabled) return
    val darkBg = palette.bgBottom.red + palette.bgBottom.green +
        palette.bgBottom.blue < 1.5f
    Canvas(
        modifier
            .clearAndSetSemantics { }
            .onSizeChanged { if (it != overlaySize) overlaySize = it },
    ) {
        frameTick.longValue // 只订阅绘制阶段：tick 变化只重绘
        if (items.isEmpty()) return@Canvas
        val cfg = configState.value
        val playingFactor = if (lineInfoState.value.isPlaying) 1f else 0.6f
        // 边缘淡入淡出拉长到 110dp 并平方缓动：胶囊从右缘进来时
        // 先是几乎透明的一小截、飘入大半才显形，不再在屏幕边缘
        // 挂一条被截断的实心胶囊；离场同理
        val fadePx = 110.dp.toPx()
        val shadowDy = 2.dp.toPx()
        val borderW = 0.8.dp.toPx()
        // 深色可读：旧版深底白胶囊 30% + 提亮版深色字，胶囊呈
        // 中灰、亮字压上去对比不足。现深底改深色胶囊+白字，
        // 浅底白胶囊+深色字，两边都拉满对比。
        val glassFill = if (darkBg) Color(0xFF141418) else Color.White
        val glassAlpha = if (darkBg) 0.72f else 0.80f
        val borderColor = if (darkBg) Color.White else palette.deep
        val borderAlpha = if (darkBg) 0.38f else 0.22f
        for (item in items) {
            if (item.x >= size.width || item.x + item.capsuleW <= 0f) continue
            val enter = ((size.width - item.x) / fadePx).coerceIn(0f, 1f)
            val exit = ((item.x + item.capsuleW) / fadePx).coerceIn(0f, 1f)
            val edge = minOf(enter, exit)
            val a = cfg.alpha * item.kind.alphaFactor * playingFactor * edge * edge
            if (a <= 0.01f) continue // 屏外排队/已离场：跳过绘制
            val radius = CornerRadius(item.capsuleH / 2f, item.capsuleH / 2f)
            val capsuleSize = Size(item.capsuleW, item.capsuleH)
            // 柔和投影（偏移半透明胶囊，不用模糊，省 GPU）
            drawRoundRect(
                color = Color.Black,
                topLeft = Offset(item.x, item.y + shadowDy),
                size = capsuleSize,
                cornerRadius = radius,
                alpha = a * if (darkBg) 0.22f else 0.10f,
            )
            // 半透明玻璃胶囊 + 细描边
            drawRoundRect(
                color = glassFill,
                topLeft = Offset(item.x, item.y),
                size = capsuleSize,
                cornerRadius = radius,
                alpha = a * glassAlpha,
            )
            drawRoundRect(
                color = borderColor,
                topLeft = Offset(item.x, item.y),
                size = capsuleSize,
                cornerRadius = radius,
                alpha = a * borderAlpha,
                style = Stroke(width = borderW),
            )
            // 不画描边：旧版描边 layout 实测按深色描边、
            // 2.2dp 描边，把字糊成一团（真机截图「词：宋健彰」）
            drawText(
                item.layout,
                color = when {
                    darkBg && item.kind == DanmakuKind.CURRENT -> Color.White
                    darkBg -> Color.White.copy(alpha = 0.78f)
                    item.kind == DanmakuKind.CURRENT -> palette.deep
                    else -> palette.deepSoft
                },
                topLeft = Offset(item.x + item.padX, item.y + item.padY),
                alpha = a,
            )
        }
    }
}

/**
 * 歌词页底部快速开关（与翻译/罗马音同排）。
 * PlayerPage 的 PlayerIconAction 是 private，这里自带同款玻璃圆钮
 * 样式（42dp 视觉 / 48dp 触摸），避免改共享组件可见性。
 * 密度/速度/透明度/字号在设置页「玩法与互动」调。
 */
@Composable
fun DanmakuToggleButton(
    vm: AppViewModel,
    palette: CoverPalette,
    hapticOn: Boolean = true,
) {
    val settingsState = vm.store.settingsVersion.collectAsState()
    val on by remember {
        derivedStateOf {
            settingsState.value
            vm.store.danmakuEnabled
        }
    }
    val c = LocalFlyme.current
    Box(
        Modifier
            .size(48.dp)
            .flymeClickable(
                if (on) "关闭歌词弹幕" else "开启歌词弹幕",
                selected = on, haptic = hapticOn, pressScale = 0.92f,
            ) {
                vm.store.danmakuEnabled = !on
                vm.toast(if (!on) "歌词弹幕已开启" else "歌词弹幕已关闭")
            },
    ) {
        Box(
            Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                .background(
                    if (on) palette.button.copy(alpha = 0.24f)
                    else Color.White.copy(alpha = if (c.dark) 0.10f else 0.45f),
                ),
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            androidx.compose.material3.Icon(
                Icons.Outlined.Subtitles,
                contentDescription = null,
                tint = if (on) palette.deep else palette.deepSoft,
                modifier = Modifier.size(21.dp),
            )
        }
    }
}
