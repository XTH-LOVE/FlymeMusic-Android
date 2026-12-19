package com.xthlove.flymemusic.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.LyricEcgResult
import com.xthlove.flymemusic.data.LyricEmotion
import com.xthlove.flymemusic.data.formatDuration
import com.xthlove.flymemusic.player.SpectrumBus
import kotlin.math.max

/**
 * 16 歌词心电图：当前歌曲的情绪/能量曲线。
 * - 紫线 = 情绪极性（歌词情绪词典真实计分，虚线段为插值行）
 * - 绿线 = 歌词侧能量（唤醒度+演唱密度合成）
 * - 橙点 = 播放中 SpectrumBus 实测音频能量（本页打开期间采样，
 *   按 2 秒桶取峰值；没播到的位置没有点，不补画、不编造）
 * 点按/拖动曲线跳到对应时间；下方段落与峰谷行也可点按跳转。
 */
@Composable
fun LyricEcgPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val state by vm.player.state.collectAsState()
    val track = state.current
    val result = remember(track?.key, state.lyrics, state.durationMs) {
        if (track == null) null
        else LyricEmotion.analyze(state.lyrics, state.durationMs)
    }

    // 实测音频能量采样：只记本页打开后真正播过的位置
    var measured by remember(track?.key) { mutableStateOf<Map<Long, Float>>(emptyMap()) }
    // 本页打开期间登记为频谱消费者，离开即释放（后台不 FFT）
    DisposableEffect(Unit) {
        SpectrumBus.acquire()
        onDispose { SpectrumBus.release() }
    }
    val frame by SpectrumBus.frame.collectAsState()
    LaunchedEffect(frame.seq, state.isPlaying, track?.key) {
        if (!state.isPlaying || track == null || frame.seq == 0L) return@LaunchedEffect
        val bucket = vm.player.currentPositionMs() / 2000L
        val prev = measured[bucket] ?: 0f
        // 降重绘：能量增幅不足 0.02 不更新状态，频谱帧不逐帧拖整页重组
        if (frame.energy > prev + 0.02f) {
            measured = measured + (bucket to frame.energy)
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌词心电图")
            when {
                track == null -> {
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp)) {
                            Text(
                                "还没有播放的歌曲", style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Spacer(Modifier.height(6.dp))
                            CreativeNote("先播放一首带歌词的歌，再回来看看它的情绪曲线。")
                        }
                    }
                }
                result == null -> {
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp)) {
                            Text(
                                "《${track.name}》歌词不足", style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Spacer(Modifier.height(6.dp))
                            CreativeNote(
                                if (state.lyrics.isEmpty()) {
                                    "这首歌暂时没拿到歌词（纯音乐或音源无词），算不出曲线，不拿假数据凑。"
                                } else {
                                    "歌词行太少（${state.lyrics.size} 行），不足以画曲线。"
                                },
                            )
                        }
                    }
                }
                else -> EcgContent(
                    vm, result, measured,
                    // beat 量化到 0.05 档：光晕动画不被逐帧小抖动拖着重绘
                    liveBeat = if (state.isPlaying) {
                        (frame.beat * 20f).toInt() / 20f
                    } else 0f,
                )
            }
        }
    }
}

@Composable
private fun EcgContent(
    vm: AppViewModel,
    result: LyricEcgResult,
    measured: Map<Long, Float>,
    liveBeat: Float,
) {
    val c = LocalFlyme.current
    val state by vm.player.state.collectAsState()
    val track = state.current ?: return
    val avgEnergy = result.points.map { it.energy }.average().toFloat()
    val mood = LyricEmotion.moodLabel(result.avgValence, avgEnergy)
    val currentIdx = result.points.indexOfLast { it.timeMs <= state.positionMs }
    val currentPoint = result.points.getOrNull(currentIdx)

    Text(
        "《${track.name}》· ${track.artistText}",
        style = FlymeType.cardTitle, fontWeight = FontWeight.SemiBold,
        color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(4.dp))
    Text(
        "整体情绪「$mood」· 平均极性 ${"%+.2f".format(result.avgValence)}"
            + " · 情绪词覆盖 ${(result.lexiconCoverage * 100).toInt()}% 的歌词行",
        style = FlymeType.caption, color = c.ink2,
    )
    Spacer(Modifier.height(14.dp))

    FlymeCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            EcgChart(
                result = result,
                positionMs = (state.positionMs / 250L) * 250L, // 250ms 桶降重绘
                measured = measured,
                dark = c.dark,
                liveBeat = liveBeat,
                onSeek = { vm.player.seekTo(it) },
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                LegendDot(ecgColors(c).first, "情绪极性（上积极·下消极）")
                Spacer(Modifier.width(14.dp))
                LegendDot(ecgColors(c).second, "歌词能量")
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                LegendDot(ecgColors(c).third, "实测音频能量（播过才有）")
                Spacer(Modifier.width(14.dp))
                Text(
                    "点按曲线跳转", style = FlymeType.micro, color = c.ink3,
                )
            }
            if (currentPoint != null) {
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                        .background(c.inset)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Column {
                        Text(
                            "正在唱：${currentPoint.text}",
                            style = FlymeType.caption, color = c.ink,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "极性 ${"%+.2f".format(currentPoint.valence)}"
                                + " · 能量 ${"%.2f".format(currentPoint.energy)}"
                                + " · 密度 ${"%.1f".format(currentPoint.charsPerSec)} 字/秒"
                                + if (currentPoint.hits.isNotEmpty()) {
                                    " · 情绪词：${currentPoint.hits.joinToString("、")}"
                                } else if (currentPoint.interpolated) {
                                    " · 本行无情绪词，极性由相邻行插值"
                                } else "",
                            style = FlymeType.micro, color = c.ink2,
                        )
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(16.dp))
    CreativeSectionTitle("峰与谷", "点按跳到那一句")
    Spacer(Modifier.height(8.dp))
    FlymeCard(Modifier.fillMaxWidth()) {
        val peak = result.points[result.peakIndex]
        val valley = result.points[result.valleyIndex]
        EcgJumpRow(
            "能量最高 · ${formatDuration(peak.timeMs)}",
            peak.text,
        ) { vm.player.seekTo(peak.timeMs) }
        Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hairline))
        EcgJumpRow(
            "情绪最低 · ${formatDuration(valley.timeMs)}",
            valley.text,
        ) { vm.player.seekTo(valley.timeMs) }
    }

    if (result.segments.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        CreativeSectionTitle("估算段落", "按能量升降切分，非官方结构")
        Spacer(Modifier.height(8.dp))
        FlymeCard(Modifier.fillMaxWidth()) {
            result.segments.forEachIndexed { i, seg ->
                if (i > 0) {
                    Box(
                        Modifier.fillMaxWidth().padding(start = 16.dp)
                            .height(0.5.dp).background(c.hairline),
                    )
                }
                EcgJumpRow(
                    "${seg.label} · ${formatDuration(seg.startMs)}–${formatDuration(seg.endMs)}",
                    "平均能量 ${"%.2f".format(seg.avgEnergy)} · 平均极性 ${"%+.2f".format(seg.avgValence)}",
                ) { vm.player.seekTo(seg.startMs) }
            }
        }
    }

    Spacer(Modifier.height(14.dp))
    CreativeNote(
        "算法口径：极性来自内置中英情绪词典逐行计分（否定词翻转），"
            + "无情绪词的行插值并画虚线；能量 = 情绪唤醒度 + 演唱密度"
            + "（逐字歌词用真实字/秒，无逐字轴用行间隔估算）+ 极性幅度。"
            + "橙点是播放时音频频谱旁路实测的能量，只覆盖本页打开后播过的位置。"
            + "这是歌词文本的量化解读，不代表创作者意图。",
    )
}

@Composable
private fun LegendDot(color: Color, label: String) {
    val c = LocalFlyme.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(label, style = FlymeType.micro, color = c.ink2)
    }
}

@Composable
private fun EcgJumpRow(title: String, hint: String, onClick: () -> Unit) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth()
            .flymeClickable("$title，$hint，点按跳转", onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, style = FlymeType.body,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
            Text(
                hint, style = FlymeType.caption, color = c.ink2,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Text("›", style = FlymeType.titleLarge, color = c.ink3)
    }
}

/**
 * 心电图三色跟主题走：极性=主题辅色 accent2、能量=强调色 emerald、
 * 实测=警示色 warn。默认空气风 accent2 与 emerald 同色，此时极性
 * 回落靛紫与能量区分；其余主题（含平面四套）全用主题自有色，
 * 切主题曲线与图例同步变色，不再恒定紫/绿/橙。
 */
private fun ecgColors(c: FlymeColors): Triple<Color, Color, Color> {
    val valence = if (c.accent2 != c.emerald) c.accent2
        else if (c.dark) Color(0xFFA79BFF) else Color(0xFF6558C9)
    return Triple(valence, c.emerald, c.warn)
}

/**
 * 心电图画布（视觉重做）：旧版直角折线 + 高饱和紫/绿/橙平涂，
 * 像调试图表。现为细线平滑波形：
 * - Catmull-Rom 平滑曲线（逐段 cubic，插值段仍可画虚线）；
 * - 双线渐变描边 + 低 alpha 光晕底衬 + 向基线渐隐的面积填充；
 * - 已播段全亮、未播段压暗（扫光进度感），播放头带节拍光晕——
 *   光晕半径由 SpectrumBus 实测 beat 驱动，暂停即静止，不造假律动；
 * - 实测音频点改空心环，与歌词侧能量线一眼区分。
 * 数据口径不变：极性/能量来自歌词分析，橙环只画真正播过的位置。
 */
@Composable
private fun EcgChart(
    result: LyricEcgResult,
    positionMs: Long,
    measured: Map<Long, Float>,
    dark: Boolean,
    liveBeat: Float,
    onSeek: (Long) -> Unit,
) {
    val dur = max(result.durationMs, 1L)
    // 三色跟主题（见 ecgColors）；渐变尾色由主题色向底色混一档派生，
    // 平面主题不用渐变/光晕/面积填充，纯色细线
    val c = LocalFlyme.current
    val (valenceA, energyA, measuredColor) = ecgColors(c)
    val valenceB = lerp(valenceA, c.air, 0.35f)
    val energyB = lerp(energyA, c.air, 0.35f)
    val gridColor = c.ink.copy(alpha = if (dark) 0.14f else 0.10f)
    val playheadColor = c.ink.copy(alpha = 0.55f)
    val textMeasurer = rememberTextMeasurer()
    // 节拍光晕平滑跟随实测 beat，避免逐帧跳变
    val beatPulse by animateFloatAsState(
        targetValue = liveBeat.coerceIn(0f, 1f),
        animationSpec = tween(180),
        label = "ecgBeatPulse",
    )

    Canvas(
        Modifier.fillMaxWidth().height(236.dp)
            .semantics { contentDescription = "歌词情绪与能量曲线，点按跳转到对应时间" }
            .pointerInput(dur) {
                detectTapGestures { offset ->
                    // 左侧 34dp 是刻度标签区，映射与绘制同一口径
                    val left = 34.dp.toPx(); val right = 6.dp.toPx()
                    val frac = ((offset.x - left) / (size.width - left - right))
                        .coerceIn(0f, 1f)
                    onSeek((frac * dur).toLong().coerceIn(0, dur))
                }
            }
            .pointerInput(dur) {
                detectDragGestures { change, _ ->
                    change.consume()
                    val left = 34.dp.toPx(); val right = 6.dp.toPx()
                    val frac = ((change.position.x - left) /
                        (size.width - left - right)).coerceIn(0f, 1f)
                    onSeek((frac * dur).toLong().coerceIn(0, dur))
                }
            },
    ) {
        val w = size.width; val h = size.height
        val inset = 34.dp.toPx() // 左刻度标签区
        val rightInset = 6.dp.toPx()
        val plotW = w - inset - rightInset
        val plotBottom = h - 20.dp.toPx() // 底时间刻度区
        fun xOf(ms: Long) = inset + (ms.toFloat() / dur) * plotW
        // 极性区：上半部（+1 在顶、-1 在底）；能量区：下半部（1 在顶）
        val valenceTop = 10.dp.toPx()
        val valenceBottom = plotBottom * 0.54f
        fun yValence(v: Float) =
            valenceTop + (1f - (v.coerceIn(-1f, 1f) + 1f) / 2f) * (valenceBottom - valenceTop)
        val energyBottom = plotBottom - 4.dp.toPx()
        val energyTop = plotBottom * 0.62f
        fun yEnergy(e: Float) =
            energyBottom - e.coerceIn(0f, 1f) * (energyBottom - energyTop)

        val points = result.points
        if (points.isEmpty()) return@Canvas

        // 段落底色带：极淡交替，不再是灰色块面
        result.segments.forEachIndexed { i, seg ->
            if (i % 2 == 0) {
                drawRect(
                    color = gridColor.copy(alpha = gridColor.alpha * 0.55f),
                    topLeft = Offset(xOf(seg.startMs), 0f),
                    size = androidx.compose.ui.geometry.Size(
                        xOf(seg.endMs) - xOf(seg.startMs), plotBottom,
                    ),
                )
            }
        }
        // 网格：极性 +0.5/0/-0.5（零线实线稍重、其余虚线）、能量 0.5
        val dash = PathEffect.dashPathEffect(floatArrayOf(4f, 6f))
        listOf(0.5f, -0.5f).forEach { v ->
            drawLine(
                gridColor, Offset(inset, yValence(v)), Offset(w - rightInset, yValence(v)),
                strokeWidth = 1f, pathEffect = dash,
            )
        }
        drawLine(
            gridColor.copy(alpha = gridColor.alpha * 1.8f),
            Offset(inset, yValence(0f)), Offset(w - rightInset, yValence(0f)), 1f,
        )
        drawLine(
            gridColor, Offset(inset, yEnergy(0.5f)), Offset(w - rightInset, yEnergy(0.5f)),
            strokeWidth = 1f, pathEffect = dash,
        )
        drawLine(
            gridColor, Offset(inset, energyBottom), Offset(w - rightInset, energyBottom), 1f,
        )
        // 刻度标签：极性 +1/0/-1、能量 1/0.5/0、时间 0/中点/全长。
        // 没有刻度的曲线只是装饰，有刻度才读得出数值。
        val labelStyle = TextStyle(
            fontSize = FlymeType.micro.fontSize,
            lineHeight = FlymeType.micro.lineHeight,
            color = c.ink3,
        )
        fun scaleLabel(text: String, x: Float, y: Float, alignEnd: Boolean = false) {
            val layout = textMeasurer.measure(text, labelStyle)
            drawText(
                layout,
                topLeft = Offset(
                    if (alignEnd) x - layout.size.width else x,
                    y - layout.size.height / 2f,
                ),
            )
        }
        val labelRight = inset - 6.dp.toPx()
        scaleLabel("+1", labelRight, yValence(1f), alignEnd = true)
        scaleLabel("0", labelRight, yValence(0f), alignEnd = true)
        scaleLabel("-1", labelRight, yValence(-1f), alignEnd = true)
        scaleLabel("1", labelRight, yEnergy(1f), alignEnd = true)
        scaleLabel("0.5", labelRight, yEnergy(0.5f), alignEnd = true)
        scaleLabel("0", labelRight, yEnergy(0f), alignEnd = true)
        val timeY = plotBottom + 10.dp.toPx()
        scaleLabel(formatDuration(0L), inset, timeY)
        val midLayout = textMeasurer.measure(formatDuration(dur / 2), labelStyle)
        drawText(
            midLayout,
            topLeft = Offset(
                xOf(dur / 2) - midLayout.size.width / 2f,
                timeY - midLayout.size.height / 2f,
            ),
        )
        scaleLabel(formatDuration(dur), w - rightInset, timeY, alignEnd = true)

        // Catmull-Rom 逐段平滑路径（控制点取相邻点，端点钳制）
        fun smoothSegment(
            pts: List<Offset>, i: Int,
        ): Path {
            val p0 = pts[max(i - 1, 0)]
            val p1 = pts[i]
            val p2 = pts[i + 1]
            val p3 = pts[minOf(i + 2, pts.size - 1)]
            return Path().apply {
                moveTo(p1.x, p1.y)
                cubicTo(
                    p1.x + (p2.x - p0.x) / 6f, p1.y + (p2.y - p0.y) / 6f,
                    p2.x - (p3.x - p1.x) / 6f, p2.y - (p3.y - p1.y) / 6f,
                    p2.x, p2.y,
                )
            }
        }
        fun smoothPath(pts: List<Offset>): Path {
            // 单轮廓连续 cubic（面积填充用；addPath 多轮廓填充会出伪影）
            val path = Path()
            if (pts.isEmpty()) return path
            path.moveTo(pts.first().x, pts.first().y)
            for (i in 0 until pts.size - 1) {
                val p0 = pts[max(i - 1, 0)]
                val p1 = pts[i]
                val p2 = pts[i + 1]
                val p3 = pts[minOf(i + 2, pts.size - 1)]
                path.cubicTo(
                    p1.x + (p2.x - p0.x) / 6f, p1.y + (p2.y - p0.y) / 6f,
                    p2.x - (p3.x - p1.x) / 6f, p2.y - (p3.y - p1.y) / 6f,
                    p2.x, p2.y,
                )
            }
            return path
        }

        // 降重绘：绘制点降采样到 ≤180（歌词几百行时逐段 cubic
        // 是重绘大头）；峰谷标记与当前点仍用原始 points 精确位置
        val drawPoints = if (points.size <= 180) points else {
            val stride = points.size / 180f
            (0 until 180).map { points[(it * stride).toInt()] } + points.last()
        }
        val valencePts = drawPoints.map { Offset(xOf(it.timeMs), yValence(it.valence)) }
        val energyPts = drawPoints.map { Offset(xOf(it.timeMs), yEnergy(it.energy)) }
        val valenceBrush: Brush = if (c.flat) SolidColor(valenceA)
            else Brush.horizontalGradient(
                listOf(valenceA, valenceB), startX = inset, endX = w - rightInset,
            )
        val energyBrush: Brush = if (c.flat) SolidColor(energyA)
            else Brush.horizontalGradient(
                listOf(energyA, energyB), startX = inset, endX = w - rightInset,
            )
        // 路径只建一次：已播/未播两遍 clip 复用同一批 Path，
        // 不再每遍重建全部逐段 cubic 与面积路径
        val valenceSegs = (0 until drawPoints.size - 1).map {
            smoothSegment(valencePts, it)
        }
        val energySegs = (0 until drawPoints.size - 1).map {
            smoothSegment(energyPts, it)
        }
        val energyArea = smoothPath(energyPts).apply {
            lineTo(energyPts.last().x, energyBottom)
            lineTo(energyPts.first().x, energyBottom)
            close()
        }
        val zeroY = yValence(0f)
        val valenceArea = smoothPath(valencePts).apply {
            lineTo(valencePts.last().x, zeroY)
            lineTo(valencePts.first().x, zeroY)
            close()
        }
        val lineStroke = Stroke(
            width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round,
        )
        val glowStroke = Stroke(
            width = 5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round,
        )

        // 一层曲线绘制（alphaScale 区分已播/未播）；面积填充向基线渐隐。
        // 平面主题跳过面积与光晕，只留纯色细线。
        fun drawCurves(alphaScale: Float) {
            if (!c.flat) drawPath(
                energyArea,
                brush = Brush.verticalGradient(
                    listOf(
                        energyA.copy(alpha = 0.20f * alphaScale),
                        energyA.copy(alpha = 0f),
                    ),
                    startY = energyTop, endY = energyBottom,
                ),
            )
            // 极性面积（向零线渐隐）
            if (!c.flat) drawPath(
                valenceArea,
                brush = Brush.verticalGradient(
                    listOf(
                        valenceA.copy(alpha = 0.13f * alphaScale),
                        valenceA.copy(alpha = 0.02f * alphaScale),
                        valenceA.copy(alpha = 0.13f * alphaScale),
                    ),
                    startY = valenceTop, endY = valenceBottom,
                ),
            )
            // 光晕底衬（平面主题跳过）+ 细线本体（逐段画，插值段虚线）
            for (i in valenceSegs.indices) {
                val dashed = drawPoints[i].interpolated ||
                    drawPoints[i + 1].interpolated
                if (!c.flat) {
                    drawPath(
                        valenceSegs[i], brush = valenceBrush,
                        alpha = 0.14f * alphaScale, style = glowStroke,
                    )
                    drawPath(
                        energySegs[i], brush = energyBrush,
                        alpha = 0.14f * alphaScale, style = glowStroke,
                    )
                }
                drawPath(
                    valenceSegs[i], brush = valenceBrush,
                    alpha = (if (dashed) 0.55f else 1f) * alphaScale,
                    style = if (dashed) Stroke(
                        width = 1.5.dp.toPx(), cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f)),
                    ) else lineStroke,
                )
                drawPath(
                    energySegs[i], brush = energyBrush,
                    alpha = alphaScale, style = lineStroke,
                )
            }
        }

        val px = xOf(positionMs.coerceIn(0, dur))
        // 未播段压暗先画、已播段全亮后画，播放头处自然分界（扫光感）
        clipRect(left = px, top = 0f, right = w, bottom = h) { drawCurves(0.32f) }
        clipRect(left = 0f, top = 0f, right = px, bottom = h) { drawCurves(1f) }

        // 峰谷环标记（空心环 + 实心芯，不抢曲线）
        fun ringMarker(center: Offset, color: Color) {
            drawCircle(color.copy(alpha = 0.16f), 8.dp.toPx(), center)
            drawCircle(
                color, 4.5.dp.toPx(), center,
                style = Stroke(width = 1.6.dp.toPx()),
            )
            drawCircle(color, 1.8.dp.toPx(), center)
        }
        val peak = points[result.peakIndex]
        ringMarker(Offset(xOf(peak.timeMs), yEnergy(peak.energy)), energyA)
        val valley = points[result.valleyIndex]
        ringMarker(Offset(xOf(valley.timeMs), yValence(valley.valence)), valenceA)

        // 实测音频能量：空心琥珀环（播过才有，不补画）
        measured.forEach { (bucket, energy) ->
            val ms = bucket * 2000L + 1000L
            if (ms in 0..dur) {
                val center = Offset(xOf(ms), yEnergy(energy))
                drawCircle(
                    measuredColor.copy(alpha = 0.9f), 3.2.dp.toPx(), center,
                    style = Stroke(width = 1.4.dp.toPx()),
                )
                drawCircle(measuredColor.copy(alpha = 0.9f), 1.1.dp.toPx(), center)
            }
        }

        // 播放头：纵向渐隐细线 + 当前点节拍光晕（实测 beat 驱动）
        drawLine(
            brush = if (c.flat) SolidColor(playheadColor)
            else Brush.verticalGradient(
                listOf(
                    playheadColor.copy(alpha = 0f),
                    playheadColor,
                    playheadColor,
                    playheadColor.copy(alpha = 0f),
                ),
            ),
            start = Offset(px, 0f), end = Offset(px, plotBottom),
            strokeWidth = 1.4.dp.toPx(), cap = StrokeCap.Round,
        )
        val currentIdx = points.indexOfLast { it.timeMs <= positionMs }
        val current = points.getOrNull(currentIdx)
        if (current != null) {
            listOf(
                Offset(px, yValence(current.valence)) to valenceA,
                Offset(px, yEnergy(current.energy)) to energyA,
            ).forEach { (center, color) ->
                // 光晕随真实节拍胀缩（克制：半径 7→12dp、alpha 同步）；
                // 平面主题不画光晕
                if (!c.flat) drawCircle(
                    color.copy(alpha = 0.10f + beatPulse * 0.14f),
                    (7f + beatPulse * 5f).dp.toPx(), center,
                )
                drawCircle(c.surface, 3.6.dp.toPx(), center)
                drawCircle(color, 2.6.dp.toPx(), center)
            }
        }
    }
}

/**
 * 播放页「更多」面板入口 chip：点按进心电图页。
 */
@Composable
fun LyricEcgEntryChip(vm: AppViewModel, onBeforeNavigate: () -> Unit = {}) {
    val c = LocalFlyme.current
    Box(
        Modifier.minTouchTarget().clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(c.inset)
            .border(0.5.dp, c.hairline, RoundedCornerShape(FlymeTokens.radiusChip))
            .flymeClickable("歌词心电图") {
                onBeforeNavigate()
                vm.navigate(CreativeLyricEcg)
            }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text("心电图", style = FlymeType.caption, color = c.ink)
    }
}
