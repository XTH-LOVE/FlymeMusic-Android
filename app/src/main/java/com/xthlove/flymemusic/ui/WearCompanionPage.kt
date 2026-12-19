package com.xthlove.flymemusic.ui

import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.QueueMusic
import androidx.compose.material.icons.outlined.VolumeDown
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.WearCompanion
import com.xthlove.flymemusic.data.WearPaths
import com.xthlove.flymemusic.data.formatDuration
import kotlinx.coroutines.delay

/**
 * Wear 伴侣控制页（手机端）：大按钮播放控制 + 队列 + 媒体音量，
 * 排版按「手表上将来长这样 / 手机上大字好按」做，全部接真实播放器。
 *
 * 连接状态如实：还没有 Wear OS 手表端 App，数据层未接入
 * （见 data/WearCompanion.kt 骨架与接入步骤），本页不假装已连接手表。
 * 现在手表能用的是系统媒体控件：手机播放时 Wear OS 会经
 * MediaSession 自动显示当前歌曲，可播放/暂停/切歌/调音量，
 * 不需要手表端 App；歌词与队列同步要等手表端 App。
 */
@Composable
fun WearCompanionPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val state by vm.player.state.collectAsState()
    val track = state.current
    val dataLayer = WearCompanion.dataLayer

    // 媒体音量（系统 STREAM_MUSIC 真值，外部按键改了也跟随刷新）
    val audioManager = remember {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    var volumeFrac by remember { mutableFloatStateOf(readVolume(audioManager)) }
    LaunchedEffect(Unit) {
        while (true) {
            volumeFrac = readVolume(audioManager)
            delay(1000)
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "Wear 伴侣")
            Text(
                "大按钮控制播放、看队列、调音量；手表连接状态如实显示在下方。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
        }

        // ---- 连接状态（如实，不假装已连接） ----
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(46.dp).clip(CircleShape)
                                .background(c.inset),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Watch, null, tint = c.ink2,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (dataLayer.isAvailable) {
                                    "手表数据通道已连接"
                                } else {
                                    "未连接手表（无手表端 App）"
                                },
                                style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                if (dataLayer.isAvailable) {
                                    "歌词与队列会同步到手表"
                                } else {
                                    "本页控制的是手机播放器本身"
                                },
                                style = FlymeType.micro, color = c.ink2,
                            )
                        }
                        Box(
                            Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(
                                    if (dataLayer.isAvailable) {
                                        c.emerald.copy(alpha = 0.16f)
                                    } else {
                                        c.inset
                                    }
                                )
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                if (dataLayer.isAvailable) "已连接" else "未接入",
                                style = FlymeType.micro,
                                fontWeight = FontWeight.SemiBold,
                                color = if (dataLayer.isAvailable) {
                                    c.emerald
                                } else {
                                    c.ink2
                                },
                            )
                        }
                    }
                    if (!dataLayer.isAvailable) {
                        Spacer(Modifier.height(12.dp))
                        Row {
                            Icon(
                                Icons.Outlined.Info, null, tint = c.ink3,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                dataLayer.unavailableReason,
                                style = FlymeType.micro, color = c.ink2,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "现在就能用的：手机开始播放后，Wear OS 手表的系统" +
                                "媒体控件会自动出现当前歌曲，可播放/暂停、切歌、" +
                                "调音量（走系统 MediaSession，不需要手表端 App）。" +
                                "歌词行、播放队列这类自定义内容，要等手表端 App " +
                                "做好并与手机端同签名发布后，经 Wearable Data " +
                                "Layer 同步（协议已在代码里定好：" +
                                "${WearPaths.NOW_PLAYING} / ${WearPaths.QUEUE} / " +
                                "${WearPaths.COMMAND}）。",
                            style = FlymeType.micro, color = c.ink3,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // ---- 大按钮控制 ----
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (track == null) {
                        Text(
                            "暂无播放", style = FlymeType.sheetTitle,
                            fontWeight = FontWeight.Bold, color = c.ink,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "先在发现或曲库播一首歌，这里就能大按钮控制。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                    } else {
                        val track = track!!
                        CoverImage(
                            state.coverUrl.ifBlank { track.coverUrl },
                            track.name, 132, 26,
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(
                            track.name, style = FlymeType.titleLarge,
                            fontWeight = FontWeight.Bold, color = c.ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            track.artistText, style = FlymeType.bodySmall,
                            color = c.ink2,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        val currentLine = remember(state) {
                            val idx = state.lyrics
                                .indexOfLast { it.timeMs <= state.positionMs }
                            state.lyrics.getOrNull(idx)?.text ?: ""
                        }
                        if (currentLine.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                currentLine, style = FlymeType.bodySmall,
                                color = c.emerald,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        // 进度（可拖动 seek）
                        val progress = if (state.durationMs > 0) {
                            (state.positionMs.toFloat() / state.durationMs)
                                .coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        var seekFrac by remember(track.key) {
                            mutableFloatStateOf(-1f)
                        }
                        Slider(
                            value = if (seekFrac >= 0f) seekFrac else progress,
                            onValueChange = { seekFrac = it },
                            onValueChangeFinished = {
                                if (state.durationMs > 0 && seekFrac >= 0f) {
                                    vm.player.seekTo(
                                        (seekFrac * state.durationMs).toLong()
                                    )
                                }
                                seekFrac = -1f
                            },
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = c.ink, activeTrackColor = c.ink,
                                inactiveTrackColor = c.hairline,
                            ),
                            modifier = Modifier.fillMaxWidth()
                                .a11ySlider(
                                    "播放进度",
                                    "${formatDuration(state.positionMs)} / " +
                                        formatDuration(state.durationMs),
                                ),
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                formatDuration(state.positionMs),
                                style = FlymeType.micro, color = c.ink3,
                            )
                            Text(
                                formatDuration(state.durationMs),
                                style = FlymeType.micro, color = c.ink3,
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            WearBigButton(
                                Icons.Filled.SkipPrevious, "上一首", 64,
                            ) { vm.player.previous() }
                            WearBigButton(
                                if (state.isPlaying) {
                                    Icons.Filled.Pause
                                } else {
                                    Icons.Filled.PlayArrow
                                },
                                if (state.isPlaying) "暂停" else "播放",
                                88,
                                filled = true,
                            ) { vm.player.togglePlay() }
                            WearBigButton(
                                Icons.Filled.SkipNext, "下一首", 64,
                            ) { vm.player.next() }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // ---- 音量 ----
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    SceneCardTitle("媒体音量")
                    Spacer(Modifier.height(6.dp))
                    SceneNote("系统媒体音量真值，与音量键、手表系统媒体控件同一档。")
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(52.dp)
                                .flymeClickable("减小音量") {
                                    adjustVolume(audioManager, -1)
                                    volumeFrac = readVolume(audioManager)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.VolumeDown, null, tint = c.ink,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                        Slider(
                            value = volumeFrac,
                            onValueChange = { frac ->
                                volumeFrac = frac
                                setVolume(audioManager, frac)
                            },
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = c.ink, activeTrackColor = c.ink,
                                inactiveTrackColor = c.hairline,
                            ),
                            modifier = Modifier.weight(1f)
                                .a11ySlider(
                                    "媒体音量",
                                    "${(volumeFrac * 100).toInt()}%",
                                ),
                        )
                        Box(
                            Modifier.size(52.dp)
                                .flymeClickable("增大音量") {
                                    adjustVolume(audioManager, +1)
                                    volumeFrac = readVolume(audioManager)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.VolumeUp, null, tint = c.ink,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                    Text(
                        "当前 ${(volumeFrac * 100).toInt()}%",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // ---- 队列 ----
        item {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.QueueMusic, null, tint = c.ink,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "播放队列", style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${state.queue.size} 首",
                    style = FlymeType.caption, color = c.ink2,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        if (state.queue.isEmpty()) {
            item {
                EmptyState(
                    "队列是空的",
                    "播放任意歌单后，队列会出现在这里，点任意一首即可切换。",
                    compact = true,
                )
            }
        } else {
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        state.queue.forEachIndexed { index, t ->
                            val isCurrent = index == state.currentIndex
                            Row(
                                Modifier.fillMaxWidth()
                                    .flymeClickable(
                                        "播放《${t.name}》",
                                        selected = if (isCurrent) true else null,
                                    ) { vm.player.playAt(index, t) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${index + 1}",
                                    style = FlymeType.caption,
                                    color = if (isCurrent) c.emerald else c.ink3,
                                    modifier = Modifier.width(30.dp),
                                )
                                CoverImage(vm.coverOf(t), t.name, 44, 12)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        t.name, style = FlymeType.body,
                                        fontWeight = if (isCurrent) {
                                            FontWeight.SemiBold
                                        } else {
                                            FontWeight.Medium
                                        },
                                        color = if (isCurrent) c.emerald else c.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        t.artistText,
                                        style = FlymeType.micro,
                                        color = c.ink2,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (isCurrent) {
                                    Text(
                                        if (state.isPlaying) "播放中" else "已暂停",
                                        style = FlymeType.micro,
                                        fontWeight = FontWeight.SemiBold,
                                        color = c.emerald,
                                    )
                                }
                            }
                            if (index < state.queue.lastIndex) {
                                Box(
                                    Modifier.fillMaxWidth()
                                        .padding(start = 102.dp, end = 16.dp)
                                        .height(0.5.dp)
                                        .background(c.hairline),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                SceneNote(
                    "队列与播放页共用同一份真实队列；将来手表端 App 就绪后，" +
                        "这份队列会经 Data Layer 同步到手表，在手表上点选切歌。",
                )
            }
        }
    }
}

@Composable
private fun WearBigButton(
    icon: ImageVector,
    desc: String,
    sizeDp: Int,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier.size(sizeDp.dp)
            .clip(CircleShape)
            .background(if (filled) c.ink else c.inset)
            .then(
                if (filled) {
                    Modifier
                } else {
                    Modifier.border(0.5.dp, c.hairline, CircleShape)
                }
            )
            .flymeClickable(desc, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, null,
            tint = if (filled) c.onInk else c.ink,
            modifier = Modifier.size((sizeDp * 0.44f).dp),
        )
    }
}

private fun readVolume(am: AudioManager): Float {
    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    if (max <= 0) return 0f
    return am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
}

private fun setVolume(am: AudioManager, frac: Float) {
    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    val target = (frac.coerceIn(0f, 1f) * max).toInt().coerceIn(0, max)
    try {
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
    } catch (e: Exception) { /* 勿扰/策略限制时静默，读回真值展示 */ }
}

private fun adjustVolume(am: AudioManager, delta: Int) {
    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
    try {
        am.setStreamVolume(
            AudioManager.STREAM_MUSIC,
            (cur + delta).coerceIn(0, max), 0,
        )
    } catch (e: Exception) { /* 同上 */ }
}
