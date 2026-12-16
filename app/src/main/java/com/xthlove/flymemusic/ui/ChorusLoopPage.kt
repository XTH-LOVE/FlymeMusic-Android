package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.formatDuration
import com.xthlove.flymemusic.player.ChorusDetector
import com.xthlove.flymemusic.player.ChorusLoopEngine
import com.xthlove.flymemusic.player.ChorusSegment

/**
 * 34 副歌循环：歌词整段重复检测识别副歌（ChorusDetector 真实计算），
 * 开关循环该段，起止可手动微调（滑杆 + ±1秒/±5秒步进），
 * 微调结果按歌曲落盘，下次播到这首自动套用。
 * 识别不到整段重复时如实说明，给手动框选（默认当前进度起 30 秒）。
 */
@Composable
fun ChorusLoopPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val store = rememberBatch3BEngines(vm)
    val playerState by vm.player.state.collectAsState()
    val loopState by ChorusLoopEngine.state.collectAsState()
    val current = playerState.current
    val durationMs = when {
        playerState.durationMs > 0 -> playerState.durationMs
        current != null && current.durationMs > 0 -> current.durationMs
        else -> 0L
    }

    // 歌词：播放器已加载优先，没有现拉（同歌词成诗页口径）
    var fetchedLines by remember(current?.key) { mutableStateOf<List<LyricLine>>(emptyList()) }
    var lyricLoading by remember(current?.key) {
        mutableStateOf(current != null && playerState.lyrics.isEmpty())
    }
    var lyricDone by remember(current?.key) { mutableStateOf(false) }
    LaunchedEffect(current?.key, playerState.lyrics.isEmpty()) {
        val track = current ?: return@LaunchedEffect
        if (playerState.lyrics.isNotEmpty()) { lyricDone = true; return@LaunchedEffect }
        if (fetchedLines.isNotEmpty()) { lyricDone = true; return@LaunchedEffect }
        lyricLoading = true
        fetchedLines = try {
            if (track.source == "netease") {
                val yrc = try {
                    vm.netease.lyricYrc(track.lyricId)
                } catch (_: Exception) { emptyList() }
                if (yrc.isNotEmpty()) yrc else vm.gd.lyric(track)
            } else vm.gd.lyric(track)
        } catch (_: Exception) { emptyList() }
        lyricLoading = false
        lyricDone = true
    }
    val lyrics = playerState.lyrics.ifEmpty { fetchedLines }
    val detected: ChorusSegment? = remember(lyrics, durationMs) {
        if (lyrics.isEmpty()) null else ChorusDetector.detect(lyrics, durationMs)
    }
    val chorusPrefs by store.chorusPrefs.collectAsState()
    val savedPref = remember(current?.key, chorusPrefs) {
        current?.let { store.chorusPref(it.key) }
    }

    // 当前编辑段：优先已保存微调，其次识别结果，再次手动默认段
    var startMs by remember(current?.key) { mutableLongStateOf(0L) }
    var endMs by remember(current?.key) { mutableLongStateOf(0L) }
    var segmentReady by remember(current?.key) { mutableStateOf(false) }
    LaunchedEffect(current?.key, detected, savedPref) {
        val track = current ?: return@LaunchedEffect
        if (segmentReady) return@LaunchedEffect
        when {
            savedPref != null -> {
                startMs = savedPref.startMs; endMs = savedPref.endMs
                segmentReady = true
            }
            detected != null -> {
                startMs = detected.startMs; endMs = detected.endMs
                segmentReady = true
            }
            lyricDone -> {
                // 识别不到：手动段默认从当前进度起 30 秒
                val pos = vm.player.currentPositionMs()
                startMs = pos
                endMs = if (durationMs > 0) minOf(pos + 30_000L, durationMs)
                    else pos + 30_000L
                segmentReady = true
            }
        }
    }
    // 引擎里正在循环的段与页面编辑段保持同步展示
    val loopingThis = loopState.enabled && loopState.trackKey == current?.key
    LaunchedEffect(loopingThis, loopState.startMs, loopState.endMs) {
        if (loopingThis) {
            startMs = loopState.startMs
            endMs = loopState.endMs
            segmentReady = true
        }
    }

    fun applySegment(newStart: Long, newEnd: Long) {
        val track = current ?: return
        val maxEnd = if (durationMs > 0) durationMs else newEnd
        val s = newStart.coerceIn(0L, maxEnd)
        val e = newEnd.coerceIn(s + 1_000L, maxOf(maxEnd, s + 1_000L))
        startMs = s
        endMs = e
        ChorusLoopEngine.updateSegment(track, s, e)
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "副歌循环")
            if (current == null) {
                EmptyState(
                    "先播放一首歌",
                    "播放任意歌曲后回来，这里会识别它的副歌段落并单曲循环那一段。",
                    icon = Icons.Outlined.Repeat,
                )
                return@item
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                CoverImage(playerState.coverUrl.ifBlank { current.coverUrl }, current.name, 56, 14)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        current.name, fontSize = 18.sp, lineHeight = 23.sp,
                        fontWeight = FontWeight.Bold, color = c.ink,
                    )
                    Text(
                        "${current.artistText} · ${formatDuration(durationMs)} · " +
                            "进度 ${formatDuration(playerState.positionMs)}",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))

            when {
                lyricLoading && lyrics.isEmpty() -> LoadingCard("正在拉歌词识别副歌…")
                else -> {
                    // 识别结果
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                when {
                                    savedPref != null -> "已保存的副歌段"
                                    detected != null -> "识别到的副歌段"
                                    else -> "没识别出副歌段"
                                },
                                fontSize = 16.sp, lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                when {
                                    savedPref != null ->
                                        "这是你上次微调保存的段落" +
                                            (detected?.let { "（本次识别：${it.reason}）" } ?: "")
                                    detected != null -> detected.reason
                                    lyrics.isEmpty() ->
                                        "这首歌没有歌词文本，识别不了。可以手动框选一段循环（下方起止）。"
                                    else ->
                                        "歌词里没有整段重复，识别不了副歌。可以手动框选一段循环（下方起止）。"
                                },
                                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                            )
                            if (detected != null && savedPref == null) {
                                Spacer(Modifier.height(10.dp))
                                detected.lines.take(8).forEach { line ->
                                    Text(
                                        line, fontSize = 15.sp, lineHeight = 22.sp,
                                        color = c.ink,
                                    )
                                }
                                if (detected.lines.size > 8) {
                                    Text(
                                        "……共 ${detected.lines.size} 句",
                                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink3,
                                    )
                                }
                            }
                        }
                        Batch3BSwitchRow(
                            title = "循环这一段",
                            hint = if (loopingThis) {
                                "循环中，已循环 ${loopState.loopCount} 次；切歌自动停" +
                                    "（新歌有保存段会按保存段续上）"
                            } else {
                                "开启后播到段尾自动跳回段首；微调结果按这首歌保存"
                            },
                            checked = loopingThis,
                        ) { on ->
                            if (on) {
                                ChorusLoopEngine.enable(current, startMs, endMs)
                                vm.toast("副歌循环已开：${formatDuration(startMs)} - ${formatDuration(endMs)}")
                            } else {
                                ChorusLoopEngine.disable()
                            }
                        }
                    }

                    // 起止微调
                    Spacer(Modifier.height(14.dp))
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                "段落起止微调", fontSize = 16.sp, lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "当前段 ${formatDuration(startMs)} - ${formatDuration(endMs)}" +
                                    "（${(endMs - startMs) / 1000} 秒）" +
                                    if (loopingThis) "，调整立即生效" else "",
                                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                            )
                            if (durationMs > 0) {
                                Spacer(Modifier.height(8.dp))
                                Batch3BSliderRow(
                                    label = "起点",
                                    valueText = formatDuration(startMs),
                                    value = startMs.toFloat(),
                                    valueRange = 0f..durationMs.toFloat(),
                                    onValueChange = { applySegment(it.toLong(), endMs) },
                                )
                                Batch3BSliderRow(
                                    label = "终点",
                                    valueText = formatDuration(endMs),
                                    value = endMs.toFloat(),
                                    valueRange = 0f..durationMs.toFloat(),
                                    onValueChange = { applySegment(startMs, it.toLong()) },
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ChorusStepButton("起点-5秒") { applySegment(startMs - 5_000, endMs) }
                                ChorusStepButton("起点-1秒") { applySegment(startMs - 1_000, endMs) }
                                ChorusStepButton("起点+1秒") { applySegment(startMs + 1_000, endMs) }
                                ChorusStepButton("起点+5秒") { applySegment(startMs + 5_000, endMs) }
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ChorusStepButton("终点-5秒") { applySegment(startMs, endMs - 5_000) }
                                ChorusStepButton("终点-1秒") { applySegment(startMs, endMs - 1_000) }
                                ChorusStepButton("终点+1秒") { applySegment(startMs, endMs + 1_000) }
                                ChorusStepButton("终点+5秒") { applySegment(startMs, endMs + 5_000) }
                            }
                            Spacer(Modifier.height(14.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                InkPillButton("试听这一段") {
                                    vm.player.seekTo(startMs)
                                    if (!playerState.isPlaying) vm.player.togglePlay()
                                }
                                if (detected != null && savedPref != null) {
                                    Box(
                                        Modifier.height(48.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(c.inset)
                                            .flymeClickable("恢复识别结果，清除保存的微调") {
                                                store.removeChorusPref(current.key)
                                                if (loopingThis) {
                                                    ChorusLoopEngine.enable(
                                                        current, detected.startMs, detected.endMs,
                                                    )
                                                }
                                                startMs = detected.startMs
                                                endMs = detected.endMs
                                                vm.toast("已恢复识别段")
                                            }
                                            .padding(horizontal = 18.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            "恢复识别段", fontSize = 14.sp, lineHeight = 18.sp,
                                            fontWeight = FontWeight.SemiBold, color = c.ink,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (playerState.abA >= 0 && playerState.abB > playerState.abA) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "注意：播放页的 A-B 循环也开着（${formatDuration(playerState.abA)} - " +
                                "${formatDuration(playerState.abB)}），两个循环会互相抢跳转，建议只开一个。",
                            fontSize = 13.sp, lineHeight = 17.sp, color = c.warn,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Batch3BNote(
                "识别原理：副歌的特征是整段歌词重复。把歌词去标点归一化后" +
                    "找重复出现的连续行块，块越长、次数越多越像副歌，取第一次" +
                    "出现的位置为循环段。纯歌词文本计算，不分析音频；" +
                    "识别不准时用上方微调，保存后下次播这首自动套用。",
            )
        }
    }
}

@Composable
private fun ChorusStepButton(text: String, onClick: () -> Unit) {
    val c = LocalFlyme.current
    Box(
        Modifier.height(40.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(c.inset)
            .flymeClickable(text, onClick = onClick)
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, fontSize = 13.sp, lineHeight = 17.sp,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
    }
}
