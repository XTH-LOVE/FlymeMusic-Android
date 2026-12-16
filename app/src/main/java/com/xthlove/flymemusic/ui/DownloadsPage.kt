package com.xthlove.flymemusic.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.DownloadItem
import com.xthlove.flymemusic.data.DownloadManager
import com.xthlove.flymemusic.data.DownloadStatus
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.downloadQualityLabel
import com.xthlove.flymemusic.data.formatBytes

/**
 * 统一入队 + 人话反馈：单曲（歌曲行菜单）与歌单批量共用。
 * 返回给 toast 的文案，数字全部来自真实入队结果。
 */
fun enqueueDownloads(vm: AppViewModel, context: Context, tracks: List<Track>): String {
    val result = DownloadManager.enqueue(context, tracks, vm.gd)
    val settings = DownloadManager.settings.value
    return when {
        result.added > 0 -> {
            val base = "已加入下载队列 ${result.added} 首" +
                "（${downloadQualityLabel(settings.br)}）"
            if (settings.wifiOnly && !DownloadManager.isWifiNow(context)) {
                "$base，当前不是 WiFi，联网后自动开始"
            } else base
        }
        result.alreadyDone > 0 && result.alreadyQueued == 0 ->
            "已全部下载到本地，可离线播放"
        result.alreadyQueued > 0 -> "已在下载队列中"
        result.skippedLocal > 0 -> "本地歌曲无需下载"
        else -> "没有可下载的歌曲"
    }
}

/** 歌单页「下载全部」胶囊按钮（与播放全部并排）。 */
@Composable
fun DownloadAllButton(vm: AppViewModel, tracks: List<Track>) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    Row(
        Modifier.clip(RoundedCornerShape(999.dp)).background(c.surface)
            .clickable {
                vm.toast(enqueueDownloads(vm, context, tracks))
            }
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Download, null, tint = c.ink, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            "下载全部", fontSize = 15.sp, lineHeight = 19.sp,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
    }
}

/**
 * 下载与离线页：队列与进度、已下载管理、下载音质、仅 WiFi、
 * 存储占用与清理。风格与四页一致（空气底/近白 26 圆角/墨色）。
 */
@Composable
fun DownloadsPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    LaunchedEffect(Unit) { DownloadManager.ensureInit(context, vm.gd) }
    val items by DownloadManager.items.collectAsState()
    val settings by DownloadManager.settings.collectAsState()
    val playerState by vm.player.state.collectAsState()

    val active = items.filter {
        it.status == DownloadStatus.DOWNLOADING ||
            it.status == DownloadStatus.QUEUED ||
            it.status == DownloadStatus.WAITING_WIFI ||
            it.status == DownloadStatus.PAUSED ||
            it.status == DownloadStatus.FAILED
    }
    val done = items.filter { it.status == DownloadStatus.DONE }
        .sortedByDescending { it.completedAt }
    // 存储数字随列表变化重算（下载完成/删除即刷新）
    val storage = remember(items) { DownloadManager.storageInfo() }

    var showClearDone by remember { mutableStateOf(false) }
    var showFolderEdit by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item { SubPageHeader(vm, "下载与离线") }

        // 存储占用
        item {
            FlymeCard(Modifier.fillMaxWidth(), radius = 28) {
                Column(Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "已下载 ${storage.doneCount} 首",
                                fontSize = 20.sp, lineHeight = 26.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                "占用 ${formatBytes(storage.totalBytes)}" +
                                    "（音频 ${formatBytes(storage.doneBytes)}" +
                                    if (storage.partBytes > 0)
                                        " · 未完成 ${formatBytes(storage.partBytes)}" else "" +
                                    "）· 设备剩余 ${formatBytes(storage.freeBytes)}",
                                fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
                            )
                        }
                        Icon(
                            Icons.Outlined.Storage, null, tint = c.ink3,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SmallPillButton("清理残留文件") {
                            val (count, freed) = DownloadManager.cleanupOrphans()
                            vm.toast(
                                if (count > 0)
                                    "已清理 $count 个残留文件，释放 ${formatBytes(freed)}"
                                else "没有残留文件"
                            )
                        }
                        if (done.isNotEmpty()) {
                            SmallPillButton("删除全部已下载", warn = true) {
                                showClearDone = true
                            }
                        }
                    }
                    Text(
                        "下载的歌保存在手机公共音乐目录 ${DownloadManager.publicPathText()}/，" +
                            "文件管理器里能看到（含封面与歌词）；" +
                            "已下载的歌播放时优先走本地文件，断网也能听。",
                        fontSize = 12.sp, lineHeight = 17.sp, color = c.ink3,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        }

        // 下载设置
        item { SectionTitle("下载设置") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "下载音质", fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(10.dp))
                    val options = listOf(128, 192, 320, 999)
                    SegmentedControl(
                        options = listOf("128k", "192k", "320k", "无损优先"),
                        selected = options.indexOf(settings.br).coerceAtLeast(0),
                    ) { idx -> DownloadManager.setQuality(options[idx]) }
                    Text(
                        "无损取决于音源实际返回，拿不到时自动逐档回落；" +
                            "已下载列表里标的是文件真实格式。已下载的歌再次点下载" +
                            "更高音质会保留旧文件重下，失败不丢歌。",
                        fontSize = 12.sp, lineHeight = 17.sp, color = c.ink3,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(12.dp))
                                .background(c.inset),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Wifi, null, tint = c.ink,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "仅 WiFi 下载", fontSize = 16.sp, lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                "切到移动网络自动暂停，回 WiFi 断点续传",
                                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                            )
                        }
                        Switch(
                            checked = settings.wifiOnly,
                            onCheckedChange = { DownloadManager.setWifiOnly(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor =
                                    if (c.dark) Color(0xFF111114) else Color.White,
                                checkedTrackColor = c.ink,
                                uncheckedThumbColor = c.ink3,
                                uncheckedTrackColor = c.inset,
                            ),
                        )
                    }
                }
            }
        }

        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.Folder, "保存路径",
                    "${DownloadManager.publicPathText()}/ · 点按改文件夹名",
                ) { showFolderEdit = true }
            }
        }

        // 队列
        if (active.isNotEmpty()) {
            item { SectionTitle("下载队列 ${active.size}") }
            items(active, key = { "q-${it.key}" }) { item ->
                DownloadQueueRow(vm, item)
            }
        }

        // 已下载
        item { SectionTitle("已下载 ${done.size}") }
        if (done.isEmpty()) {
            item {
                EmptyCard(
                    "还没有下载的歌",
                    "在歌曲的「···」里点「下载到本地」，或在歌单页点「下载全部」。",
                )
            }
        } else {
            item {
                PlayAllButton(done.size) {
                    vm.player.playQueue(done.map { DownloadManager.localTrack(it) }, 0)
                }
                Spacer(Modifier.height(14.dp))
            }
            itemsIndexed(done, key = { _, item -> "d-${item.key}" }) { index, item ->
                DownloadedRow(
                    vm = vm,
                    item = item,
                    isCurrent = playerState.current?.key == item.key,
                    onPlay = {
                        val queue = done.map { DownloadManager.localTrack(it) }
                        queue.getOrNull(index)?.let {
                            vm.player.playClicked(queue, it, index)
                        }
                    },
                )
            }
        }

        // 小组件与锁屏说明（真实能力与限制，不设假开关）
        item { SectionTitle("桌面小组件与锁屏") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "长按桌面空白处 → 小组件 → Flyme Music 播放，" +
                            "即可添加封面取色小组件（播放/暂停/切歌真实可用）。",
                        fontSize = 14.sp, lineHeight = 20.sp, color = c.ink,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "锁屏媒体通知的第二行会显示当前歌词（系统排版因机型而异）。" +
                            "HyperOS 超级岛/焦点通知已按小米规范写入参数，但正式上岛" +
                            "需小米开发者上架预审与白名单，未获权限前系统会忽略，" +
                            "只显示标准媒体通知——这不是已支持超级岛。",
                        fontSize = 13.sp, lineHeight = 19.sp, color = c.ink2,
                    )
                }
            }
        }
    }

    if (showFolderEdit) {
        TextInputDialog(
            "下载文件夹", "Music/ 下的文件夹名", settings.folder,
            onDismiss = { showFolderEdit = false },
        ) { v ->
            DownloadManager.setFolder(v)
            showFolderEdit = false
            vm.toast("新下载将保存到 ${DownloadManager.publicPathText()}/")
        }
    }

    if (showClearDone) {
        AlertDialog(
            onDismissRequest = { showClearDone = false },
            title = { Text("删除全部已下载") },
            text = {
                Text(
                    "确定删除 ${done.size} 首已下载歌曲" +
                        "（${formatBytes(storage.doneBytes)}）吗？队列里未完成的不会受影响。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val n = DownloadManager.clearDownloaded()
                    showClearDone = false
                    vm.toast("已删除 $n 首下载")
                }) { Text("删除", color = c.warn) }
            },
            dismissButton = {
                TextButton(onClick = { showClearDone = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SmallPillButton(text: String, warn: Boolean = false, onClick: () -> Unit) {
    val c = LocalFlyme.current
    Box(
        Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Text(
            text, fontSize = 14.sp, lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (warn) c.warn else c.ink,
        )
    }
}

@Composable
private fun DownloadQueueRow(vm: AppViewModel, item: DownloadItem) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CoverImage(
                    item.track.coverUrl, item.track.name, 52, 12,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        item.track.name, fontSize = 16.sp, lineHeight = 21.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        statusText(item), fontSize = 13.sp, lineHeight = 17.sp,
                        color = if (item.status == DownloadStatus.FAILED) c.warn else c.ink2,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                when (item.status) {
                    DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED,
                    DownloadStatus.WAITING_WIFI -> IconButton(
                        onClick = { DownloadManager.pause(item.key) },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Filled.Pause, "暂停", tint = c.ink,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    DownloadStatus.PAUSED -> IconButton(
                        onClick = { DownloadManager.resume(context, item.key, vm.gd) },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Filled.PlayArrow, "继续下载", tint = c.ink,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    DownloadStatus.FAILED -> IconButton(
                        onClick = { DownloadManager.resume(context, item.key, vm.gd) },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Refresh, "重试", tint = c.ink,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    DownloadStatus.DONE -> Unit
                }
                IconButton(
                    onClick = {
                        DownloadManager.remove(item.key)
                        vm.toast("已移除「${item.track.name}」")
                    },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        Icons.Outlined.Close, "移除", tint = c.ink3,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            if (item.status == DownloadStatus.DOWNLOADING ||
                item.status == DownloadStatus.PAUSED ||
                item.status == DownloadStatus.WAITING_WIFI
            ) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { item.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(4.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = c.ink,
                    trackColor = c.inset,
                )
            }
        }
    }
}

private fun statusText(item: DownloadItem): String = when (item.status) {
    DownloadStatus.DOWNLOADING ->
        if (item.totalBytes > 0)
            "下载中 ${(item.progress * 100).toInt()}% · " +
                "${formatBytes(item.downloadedBytes)} / ${formatBytes(item.totalBytes)}" +
                " · ${downloadQualityLabel(item.br)}"
        else "正在解析直链… · ${downloadQualityLabel(item.br)}"
    DownloadStatus.QUEUED -> "排队中 · ${downloadQualityLabel(item.br)}"
    DownloadStatus.WAITING_WIFI ->
        "等待 WiFi" +
            if (item.downloadedBytes > 0)
                " · 已下 ${formatBytes(item.downloadedBytes)}，回 WiFi 续传" else ""
    DownloadStatus.PAUSED ->
        "已暂停" +
            if (item.downloadedBytes > 0)
                " · 已下 ${formatBytes(item.downloadedBytes)}，继续时断点续传" else ""
    DownloadStatus.FAILED -> item.error.ifBlank { "下载失败，点重试" }
    DownloadStatus.DONE -> "已下载"
}

@Composable
private fun DownloadedRow(
    vm: AppViewModel,
    item: DownloadItem,
    isCurrent: Boolean,
    onPlay: () -> Unit,
) {
    val c = LocalFlyme.current
    var showDelete by remember { mutableStateOf(false) }
    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { onPlay() }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val coverFile = DownloadManager.coverFile(item)
            CoverImage(
                coverFile?.let { "file://${it.path}" } ?: item.track.coverUrl,
                item.track.name, 52, 12,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    item.track.name, fontSize = 17.sp, lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isCurrent) c.emerald else c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    item.track.artistText,
                    fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.CheckCircle, "已下载", tint = c.emerald,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        item.format.ifBlank { "音频" },
                        fontSize = 12.sp, lineHeight = 15.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink2,
                    )
                }
                Text(
                    formatBytes(item.sizeBytes),
                    fontSize = 12.sp, lineHeight = 15.sp, color = c.ink3,
                )
            }
            IconButton(
                onClick = { showDelete = true },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    Icons.Outlined.DeleteOutline, "删除下载", tint = c.ink3,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text("删除下载") },
            text = {
                Text(
                    "删除「${item.track.name}」的离线文件" +
                        "（${formatBytes(item.sizeBytes)}）吗？在线播放不受影响。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    DownloadManager.remove(item.key)
                    showDelete = false
                    vm.toast("已删除离线文件")
                }) { Text("删除", color = c.warn) }
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false }) { Text("取消") }
            },
        )
    }
}
