package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.VolumeDown
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.player.TrackVolumeEngine
import kotlin.math.roundToInt

/**
 * 35 每首歌音量记忆：太响的歌调低一次并记住，下次播到自动
 * 按记忆音量播放（TrackVolumeEngine 切歌时下发因子）。
 * 只能衰减（10%–100%）：播放器音量上限就是 100%，想更响
 * 请调系统媒体音量或开响度均衡，页面明说。
 * 已记忆列表可逐首清除，也可一键清空。
 */
@Composable
fun TrackVolumePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val store = rememberBatch3BEngines(vm)
    val playerState by vm.player.state.collectAsState()
    val entries by store.trackVolumes.collectAsState()
    val currentFactor by TrackVolumeEngine.currentFactor.collectAsState()
    val current = playerState.current
    var confirmClear by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "每首歌音量记忆")
            Text(
                "有些歌录得特别响、有些又偏小。把太响的歌在这里调低一次，" +
                    "以后每次播到它都会自动按这个音量播放。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))

            if (current == null) {
                EmptyState(
                    "先播放一首歌",
                    "播放任意歌曲后回来调它的专属音量；下面是已经记住的歌曲。",
                    icon = Icons.Outlined.VolumeUp,
                )
            } else {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CoverImage(
                                playerState.coverUrl.ifBlank { current.coverUrl },
                                current.name, 52, 12,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    current.name, fontSize = 17.sp, lineHeight = 22.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    current.artistText, fontSize = 13.sp, lineHeight = 17.sp,
                                    color = c.ink2, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                "${(currentFactor * 100).roundToInt()}%",
                                fontSize = 20.sp, lineHeight = 26.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (currentFactor < 0.995f) c.emerald else c.ink,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Outlined.VolumeDown, null,
                                tint = c.ink2, modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Box(Modifier.weight(1f)) {
                                Batch3BSliderRow(
                                    label = "音量",
                                    valueText = "${(currentFactor * 100).roundToInt()}%",
                                    value = currentFactor,
                                    valueRange = 0.1f..1f,
                                    onValueChange = { f ->
                                        TrackVolumeEngine.setForCurrent(
                                            current, f, persist = false,
                                        )
                                    },
                                    onValueChangeFinished = {
                                        TrackVolumeEngine.persistCurrent(current)
                                        vm.toast(
                                            if (currentFactor >= 0.995f) {
                                                "已恢复原始音量，这首歌的记忆已清除"
                                            } else {
                                                "已记住：《${current.name}》以后按 " +
                                                    "${(currentFactor * 100).roundToInt()}% 播放"
                                            },
                                        )
                                    },
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                Icons.Outlined.VolumeUp, null,
                                tint = c.ink2, modifier = Modifier.size(20.dp),
                            )
                        }
                        Text(
                            if (currentFactor < 0.995f) {
                                "这首歌已记住 ${(currentFactor * 100).roundToInt()}%，" +
                                    "拖回 100% 即清除记忆。"
                            } else {
                                "当前是原始音量（100%）。往左拖调低，松手自动记住。"
                            },
                            fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                        )
                        if (currentFactor < 0.995f) {
                            Spacer(Modifier.height(12.dp))
                            Box(
                                Modifier.height(44.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(c.inset)
                                    .flymeClickable("清除这首歌的音量记忆，恢复原始音量") {
                                        TrackVolumeEngine.setForCurrent(current, 1f)
                                        vm.toast("已恢复原始音量")
                                    }
                                    .padding(horizontal = 20.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "恢复原始音量", fontSize = 14.sp, lineHeight = 18.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (entries.isNotEmpty()) {
            item { SectionTitle("已记住的歌曲", "清空全部") { confirmClear = true } }
            items(entries, key = { it.key }, contentType = { "track-volume" }) { entry ->
                FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                entry.name, fontSize = 16.sp, lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${entry.artist} · ${batch3BDateTimeText(entry.updatedAt)} 调的" +
                                    if (entry.key == current?.key) " · 正在播放" else "",
                                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            "${(entry.factor * 100).roundToInt()}%",
                            fontSize = 17.sp, lineHeight = 22.sp,
                            fontWeight = FontWeight.Bold, color = c.emerald,
                        )
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier.size(40.dp)
                                .flymeClickable("清除《${entry.name}》的音量记忆") {
                                    TrackVolumeEngine.clearFor(entry.key)
                                    vm.toast("已清除《${entry.name}》的音量记忆")
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.DeleteOutline, null,
                                tint = c.ink3, modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        } else if (current != null) {
            item {
                Spacer(Modifier.height(16.dp))
                Batch3BNote("还没有记住任何歌曲。把上面这首调低一次，它就会出现在这里。")
            }
        }

        item {
            Spacer(Modifier.height(14.dp))
            Batch3BNote(
                "说明：音量记忆只能调低（10%–100%），因为播放器音量上限就是 100%，" +
                    "没法把一首歌增益到超过原始音量；整体想更响请调系统媒体音量，" +
                    "歌与歌之间响度不齐可以开设置里的响度均衡。" +
                    "记忆因子与淡入淡出、响度均衡、AI 串场压低相乘生效，互不覆盖；" +
                    "数据保存在本机，可随时清除。",
            )
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空全部音量记忆？") },
            text = { Text("${entries.size} 首歌的记忆音量会全部清除，恢复原始音量播放。") },
            confirmButton = {
                TextButton(onClick = {
                    TrackVolumeEngine.clearAll()
                    confirmClear = false
                    vm.toast("音量记忆已清空")
                }) { Text("清空", color = c.warn) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}
