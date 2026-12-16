package com.xthlove.flymemusic.ui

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
    val frame by SpectrumBus.frame.collectAsState()
    LaunchedEffect(frame.seq, state.isPlaying, track?.key) {
        if (!state.isPlaying || track == null || frame.seq == 0L) return@LaunchedEffect
        val bucket = vm.player.currentPositionMs() / 2000L
        val prev = measured[bucket] ?: 0f
        if (frame.energy > prev) measured = measured + (bucket to frame.energy)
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
                                "还没有播放的歌曲", fontSize = 16.sp, lineHeight = 21.sp,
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
                                "《${track.name}》歌词不足", fontSize = 16.sp, lineHeight = 21.sp,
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
                else -> EcgContent(vm, result, measured)
            }
        }
    }
}

@Composable
private fun EcgContent(
    vm: AppViewModel,
    result: LyricEcgResult,
    measured: Map<Long, Float>,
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
        fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold,
        color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(4.dp))
    Text(
        "整体情绪「$mood」· 平均极性 ${"%+.2f".format(result.avgValence)}"
            + " · 情绪词覆盖 ${(result.lexiconCoverage * 100).toInt()}% 的歌词行",
        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
    )
    Spacer(Modifier.height(14.dp))

    FlymeCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            EcgChart(
                result = result,
                positionMs = state.positionMs,
                measured = measured,
                dark = c.dark,
                onSeek = { vm.player.seekTo(it) },
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                LegendDot(Color(0xFF7C5CFC), "情绪极性（上积极·下消极）")
                Spacer(Modifier.width(14.dp))
                LegendDot(Color(0xFF1DB584), "歌词能量")
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                LegendDot(Color(0xFFF59E0B), "实测音频能量（播过才有）")
                Spacer(Modifier.width(14.dp))
                Text(
                    "点按曲线跳转", fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                )
            }
            if (currentPoint != null) {
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.inset)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Column {
                        Text(
                            "正在唱：${currentPoint.text}",
                            fontSize = 14.sp, lineHeight = 19.sp, color = c.ink,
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
                            fontSize = 12.sp, lineHeight = 16.sp, color = c.ink2,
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
        Text(label, fontSize = 12.sp, lineHeight = 16.sp, color = c.ink2)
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
                title, fontSize = 15.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
            Text(
                hint, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Text("›", fontSize = 22.sp, lineHeight = 28.sp, color = c.ink3)
    }
}

@Composable
private fun EcgChart(
    result: LyricEcgResult,
    positionMs: Long,
    measured: Map<Long, Float>,
    dark: Boolean,
    onSeek: (Long) -> Unit,
) {
    val dur = max(result.durationMs, 1L)
    val valenceColor = Color(0xFF7C5CFC)
    val energyColor = Color(0xFF1DB584)
    val measuredColor = Color(0xFFF59E0B)
    val gridColor = if (dark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.07f)
    val playheadColor = if (dark) Color.White.copy(alpha = 0.85f) else Color(0xFF111114)

    Canvas(
        Modifier.fillMaxWidth().height(220.dp)
            .semantics { contentDescription = "歌词情绪与能量曲线，点按跳转到对应时间" }
            .pointerInput(dur) {
                detectTapGestures { offset ->
                    onSeek((offset.x / size.width * dur).toLong().coerceIn(0, dur))
                }
            }
            .pointerInput(dur) {
                detectDragGestures { change, _ ->
                    change.consume()
                    onSeek((change.position.x / size.width * dur).toLong().coerceIn(0, dur))
                }
            },
    ) {
        val w = size.width; val h = size.height
        fun xOf(ms: Long) = (ms.toFloat() / dur) * w
        // 极性区：上半部（y: 0..h*0.52，+1 在顶、-1 在底）
        fun yValence(v: Float) = (1f - (v + 1f) / 2f) * h * 0.52f
        // 能量区：下半部（y: h*0.58..h，1 在顶）
        fun yEnergy(e: Float) = h - e.coerceIn(0f, 1f) * h * 0.42f

        // 段落底色带
        result.segments.forEachIndexed { i, seg ->
            if (i % 2 == 0) {
                drawRect(
                    color = gridColor.copy(alpha = 0.5f),
                    topLeft = Offset(xOf(seg.startMs), 0f),
                    size = androidx.compose.ui.geometry.Size(
                        xOf(seg.endMs) - xOf(seg.startMs), h,
                    ),
                )
            }
        }
        // 网格：极性零线 + 能量基线
        drawLine(gridColor, Offset(0f, yValence(0f)), Offset(w, yValence(0f)), 1f)
        drawLine(gridColor, Offset(0f, h - 1f), Offset(w, h - 1f), 1f)

        val points = result.points
        // 能量面积 + 线
        val area = Path().apply {
            moveTo(xOf(points.first().timeMs), h)
            points.forEach { lineTo(xOf(it.timeMs), yEnergy(it.energy)) }
            lineTo(xOf(points.last().timeMs), h)
            close()
        }
        drawPath(area, energyColor.copy(alpha = 0.16f))
        val energyPath = Path().apply {
            points.forEachIndexed { i, p ->
                val x = xOf(p.timeMs); val y = yEnergy(p.energy)
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
        }
        drawPath(energyPath, energyColor, style = Stroke(width = 2.5f))

        // 极性线：实线段与插值虚线段分开画
        for (i in 0 until points.size - 1) {
            val a = points[i]; val b = points[i + 1]
            val dashed = a.interpolated || b.interpolated
            drawLine(
                color = valenceColor,
                start = Offset(xOf(a.timeMs), yValence(a.valence)),
                end = Offset(xOf(b.timeMs), yValence(b.valence)),
                strokeWidth = 2.5f,
                pathEffect = if (dashed) {
                    PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                } else null,
            )
        }
        // 峰谷点
        val peak = points[result.peakIndex]
        drawCircle(energyColor, 5f, Offset(xOf(peak.timeMs), yEnergy(peak.energy)))
        val valley = points[result.valleyIndex]
        drawCircle(valenceColor, 5f, Offset(xOf(valley.timeMs), yValence(valley.valence)))

        // 实测音频能量点（能量区坐标）
        measured.forEach { (bucket, energy) ->
            val ms = bucket * 2000L + 1000L
            if (ms in 0..dur) {
                drawCircle(
                    measuredColor.copy(alpha = 0.9f), 3.5f,
                    Offset(xOf(ms), yEnergy(energy)),
                )
            }
        }
        // 播放头
        val px = xOf(positionMs.coerceIn(0, dur))
        drawLine(playheadColor, Offset(px, 0f), Offset(px, h), 2f)
    }
}

/**
 * 播放页/歌词页入口 chip（待协调者接入 PlayerPage 的 ActionsRow
 * 或歌词页 BottomBar）：点按进心电图页。
 */
@Composable
fun LyricEcgEntryChip(vm: AppViewModel, onBeforeNavigate: () -> Unit = {}) {
    val c = LocalFlyme.current
    Box(
        Modifier.clip(RoundedCornerShape(999.dp))
            .background(c.inset)
            .border(0.5.dp, c.hairline, RoundedCornerShape(999.dp))
            .flymeClickable("歌词心电图") {
                onBeforeNavigate()
                vm.navigate(CreativeLyricEcg)
            }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text("心电图", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink)
    }
}
