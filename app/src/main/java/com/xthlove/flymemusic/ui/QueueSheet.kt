package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.PlaylistAdd
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.formatDuration

/**
 * 播放队列（可操作版，0.3.0）：
 * 点按切歌、上移/下移排序、移除单首（含当前曲，播放中自动接播
 * 顺位下一首）、清空队列（保留当前曲）、整队存为自建歌单。
 * 打开时自动定位到当前曲。队列变更全部走 PlayerController，
 * 预加载窗口/持久化/随机历史由其统一修正，本层只发指令。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val state by vm.player.state.collectAsState()
    var showSaveDialog by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = state.currentIndex.coerceAtLeast(0),
    )

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "播放队列", style = FlymeType.sheetTitle,
                        fontWeight = FontWeight.Bold, color = c.ink,
                    )
                    Text(
                        when {
                            state.queue.isEmpty() -> "队列是空的"
                            state.currentIndex in state.queue.indices ->
                                "共 ${state.queue.size} 首 · 正在播放第 ${state.currentIndex + 1} 首"
                            else -> "共 ${state.queue.size} 首"
                        },
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                if (state.queue.isNotEmpty()) {
                    QueueHeaderAction(
                        Icons.Outlined.PlaylistAdd, "存为歌单",
                    ) { showSaveDialog = true }
                    Spacer(Modifier.width(8.dp))
                    QueueHeaderAction(
                        Icons.Outlined.DeleteSweep,
                        if (confirmClear) "确认清空" else "清空",
                        warn = confirmClear,
                    ) {
                        if (confirmClear) {
                            vm.player.clearQueue()
                            confirmClear = false
                            vm.toast("队列已清空，保留当前歌曲")
                        } else {
                            confirmClear = true
                        }
                    }
                }
            }

            if (state.queue.isEmpty()) {
                Text(
                    "还没有歌曲在队列里，去发现页点一首歌开始播放。",
                    style = FlymeType.body, color = c.ink2,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                )
            } else {
                QueueStackSlider(
                    queue = state.queue,
                    currentIndex = state.currentIndex,
                    coverOf = { vm.coverOf(it) },
                    onJump = { idx ->
                        state.queue.getOrNull(idx)?.let { vm.player.playAt(idx, it) }
                    },
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                LazyColumn(
                    state = listState,
                    modifier = Modifier.heightIn(max = 520.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    itemsIndexed(
                        state.queue,
                        // 同一首歌可重复入队，key 带下标防重复 key 崩溃
                        key = { i, t -> "queue:$i:${t.key}" },
                        contentType = { _, _ -> "queueTrack" },
                    ) { i, t ->
                        QueueRow(
                            vm = vm,
                            track = t,
                            index = i,
                            isCurrent = i == state.currentIndex,
                            isPlaying = state.isPlaying,
                            canMoveUp = i > 0,
                            canMoveDown = i < state.queue.lastIndex,
                        )
                    }
                }
                Text(
                    "上移 / 下移调整顺序；移除当前歌曲会自动接播下一首；清空会保留当前歌曲。",
                    style = FlymeType.micro, color = c.ink3,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                )
            }
        }
    }

    if (showSaveDialog) {
        TextInputDialog(
            "存为歌单", "歌单名称", "播放队列",
            onDismiss = { showSaveDialog = false },
        ) { name ->
            val trimmed = name.trim()
            if (trimmed.isNotBlank() && state.queue.isNotEmpty()) {
                val playlist = vm.store.createPlaylistWithTracks(
                    trimmed, state.queue,
                )
                vm.toast("已存为歌单「${playlist.name}」，共 ${state.queue.size} 首")
            }
            showSaveDialog = false
        }
    }
}

/** 队列头小胶囊动作（存为歌单 / 清空），大圆角 inset 面。 */
@Composable
private fun QueueHeaderAction(
    icon: ImageVector,
    label: String,
    warn: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.minTouchTarget()
            .flymeClickable(label, onClick = onClick)
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(if (warn) c.warn.copy(alpha = 0.14f) else c.inset)
            .border(
                FlymeTokens.borderHairline,
                if (warn) c.warn.copy(alpha = 0.35f) else c.hairline,
                RoundedCornerShape(FlymeTokens.radiusChip),
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        FineOrMaterialIcon(icon, if (warn) c.warn else c.ink, 17)
        Spacer(Modifier.width(6.dp))
        Text(
            label, style = FlymeType.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = if (warn) c.warn else c.ink,
        )
    }
}

@Composable
private fun QueueRow(
    vm: AppViewModel,
    track: Track,
    index: Int,
    isCurrent: Boolean,
    isPlaying: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(FlymeTokens.radiusInner))
            .background(
                if (isCurrent) c.accentColor(tint).copy(alpha = 0.10f)
                else c.surface,
            )
            .flymeClickable(
                "播放队列第 ${index + 1} 首《${track.name}》，${track.artistText}" +
                    if (isCurrent) "，正在播放" else "",
                pressScale = 0.985f,
                mergeDescendants = false,
            ) { vm.player.playAt(index, track) }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(vm.coverOf(track), track.name, 46, 12)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.name, style = FlymeType.body,
                fontWeight = FontWeight.SemiBold,
                color = if (isCurrent) c.accentColor(tint) else c.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(1.dp))
            Text(
                buildString {
                    append(track.artistText)
                    if (track.durationMs > 0) {
                        append(" · ")
                        append(formatDuration(track.durationMs))
                    }
                    if (isCurrent) append(if (isPlaying) " · 正在播放" else " · 已暂停")
                },
                style = FlymeType.micro, color = c.ink2,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        QueueRowButton(
            Icons.Outlined.KeyboardArrowUp,
            "上移《${track.name}》",
            enabled = canMoveUp,
        ) { vm.player.moveInQueue(index, index - 1) }
        QueueRowButton(
            Icons.Outlined.KeyboardArrowDown,
            "下移《${track.name}》",
            enabled = canMoveDown,
        ) { vm.player.moveInQueue(index, index + 1) }
        QueueRowButton(
            Icons.Outlined.Close,
            "从队列移除《${track.name}》",
            enabled = true,
        ) {
            val wasCurrent = isCurrent
            vm.player.removeFromQueue(index)
            if (wasCurrent) {
                vm.toast("已从队列移除《${track.name}》")
            } else {
                vm.toastWithAction("已从队列移除《${track.name}》", "撤销") {
                    vm.player.addToQueue(track)
                }
            }
        }
    }
}

/** 行内小圆钮：视觉 34dp、触摸 44dp；不可用时降透明度且不可点。 */
@Composable
private fun QueueRowButton(
    icon: ImageVector,
    desc: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier.size(48.dp)
            .flymeClickable(desc, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(34.dp)
                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                .background(c.inset.copy(alpha = if (enabled) 1f else 0.45f)),
            contentAlignment = Alignment.Center,
        ) {
            FineOrMaterialIcon(
                icon,
                c.ink2.copy(alpha = if (enabled) 1f else 0.35f),
                19,
            )
        }
    }
}
