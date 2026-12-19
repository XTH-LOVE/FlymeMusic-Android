package com.xthlove.flymemusic.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.DownloadItem
import com.xthlove.flymemusic.data.DownloadManager
import com.xthlove.flymemusic.data.DownloadStatus
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.TrackIdentity
import com.xthlove.flymemusic.data.DownloadStorageInfo
import com.xthlove.flymemusic.data.downloadQualityLabel
import com.xthlove.flymemusic.data.formatBytes
import com.xthlove.flymemusic.data.OFFLINE_SYNC_FAVORITES_ID
import com.xthlove.flymemusic.data.OfflineSync
import com.xthlove.flymemusic.data.guestMode
import com.xthlove.flymemusic.data.offlineSyncPlaylistIds
import com.xthlove.flymemusic.data.offlineSyncWifiOnly
import com.xthlove.flymemusic.data.privatePlaylistIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

/**
 * 歌单页「下载全部」胶囊按钮（与播放全部并排）。
 * 点按先弹空间预估确认（待下载首数/预估占用含公共目录副本/
 * 时长未知按 4 分钟估的标注/当前 WiFi 状态），确认才入队——
 * 整歌单下载不闷头吃流量和空间。
 */
@Composable
fun DownloadAllButton(vm: AppViewModel, tracks: List<Track>) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    var showEstimate by remember { mutableStateOf(false) }
    Row(
        Modifier.minTouchTarget()
            .flymeClickable("下载全部 ${tracks.size} 首") {
                DownloadManager.ensureInit(context, vm.gd)
                showEstimate = true
            }
            .clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.surface)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Download, null, tint = c.ink, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            androidx.compose.ui.res.stringResource(
                com.xthlove.flymemusic.R.string.downloads_all,
            ),
            style = FlymeType.body,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
    }
    if (showEstimate) {
        val settings = DownloadManager.settings.value
        val estimate = remember(tracks, settings.br) {
            OfflineSync.estimate(
                tracks, settings.br, DownloadManager.items.value,
            )
        }
        val onWifi = DownloadManager.isWifiNow(context)
        AlertDialog(
            onDismissRequest = { showEstimate = false },
            title = { Text("下载整个歌单") },
            text = {
                Text(
                    buildString {
                        append("共 ${tracks.size} 首，")
                        append("还需下载 ${estimate.toDownload} 首")
                        if (estimate.alreadyDone > 0) {
                            append("，已下载 ${estimate.alreadyDone} 首")
                        }
                        if (estimate.alreadyQueued > 0) {
                            append("，队列中 ${estimate.alreadyQueued} 首")
                        }
                        if (estimate.localSkipped > 0) {
                            append("，本地歌跳过 ${estimate.localSkipped} 首")
                        }
                        append("。\n\n")
                        append(
                            "预估占用约 ${formatBytes(estimate.bytesPrivate)}" +
                                "（${downloadQualityLabel(settings.br)}，" +
                                "按歌曲时长×码率估，实际以音源文件为准）",
                        )
                        append(
                            "；含公共音乐目录副本，设备实际占用约 " +
                                "${formatBytes(estimate.bytesWithPublicCopy)}。",
                        )
                        if (estimate.unknownDuration > 0) {
                            append(
                                "\n其中 ${estimate.unknownDuration} 首时长未知，" +
                                    "按每首 4 分钟估算。",
                            )
                        }
                        append(
                            when {
                                settings.wifiOnly && !onWifi ->
                                    "\n\n当前不是 WiFi：入队后等回 WiFi 自动开始，不走移动流量。"
                                settings.wifiOnly ->
                                    "\n\n仅 WiFi 下载已开启，切移动网络自动暂停。"
                                !onWifi ->
                                    "\n\n当前不是 WiFi 且未开启仅 WiFi，将使用移动流量下载。"
                                else -> ""
                            },
                        )
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showEstimate = false
                    vm.toast(enqueueDownloads(vm, context, tracks))
                }) { Text("开始下载", color = c.ink) }
            },
            dismissButton = {
                TextButton(onClick = { showEstimate = false }) {
                    Text("取消")
                }
            },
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

    val activeAll = items.filter {
        it.status == DownloadStatus.DOWNLOADING ||
            it.status == DownloadStatus.QUEUED ||
            it.status == DownloadStatus.WAITING_WIFI ||
            it.status == DownloadStatus.PAUSED ||
            it.status == DownloadStatus.FAILED
    }
    val doneAll = items.filter { it.status == DownloadStatus.DONE }
        .sortedByDescending { it.completedAt }
    // 离线筛选 + 页内搜索（0.3.0 D 批）
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("all") } // all/done/cache/queue
    val cachedKeys by DownloadManager.cachedKeys.collectAsState()
    val cachedTracks = remember(cachedKeys) {
        DownloadManager.streamCacheTracks()
    }
    val favorites by vm.store.favorites.collectAsState()
    // 整歌单离线同步状态（访客隐藏收藏/歌单同步区，隐私歌单默认不露名）
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    val guestMode = remember(settingsVer) { vm.store.guestMode }
    val privateIds = remember(settingsVer) { vm.store.privatePlaylistIds }
    val privacyRevealed by PrivacyReveal.revealed.collectAsState()
    val syncIds = remember(settingsVer) { vm.store.offlineSyncPlaylistIds }
    val syncWifiOnly = remember(settingsVer) { vm.store.offlineSyncWifiOnly }
    val failedItems = remember(items) { OfflineSync.failedItems(items) }
    val syncEstimate = remember(syncIds, favorites, userPlaylists, items, settings.br) {
        OfflineSync.estimate(
            OfflineSync.syncTracks(vm.store), settings.br, items,
        )
    }
    LaunchedEffect(favorites, settings.autoDownloadFavorites) {
        if (settings.autoDownloadFavorites) {
            DownloadManager.autoDownloadFavorites(context, favorites, vm.gd)
        }
    }
    fun matches(track: Track): Boolean {
        val q = query.trim().lowercase()
        return q.isBlank() || track.name.lowercase().contains(q) ||
            track.artistText.lowercase().contains(q) ||
            track.album.lowercase().contains(q)
    }
    val active = activeAll.filter { matches(it.track) }
    val done = doneAll.filter { matches(it.track) }
    val cached = cachedTracks.filter { matches(it) }
    // 存储数字随列表变化重算（下载完成/删除即刷新）：
    // 首帧先给全零占位（ensureInit 在 LaunchedEffect 里，首帧还没跑，
    // 同步调用会 appContext!! NPE），遍历目录在 IO 线程异步算
    var storage by remember { mutableStateOf(DownloadStorageInfo(0, 0, 0, 0, 0, 0)) }
    LaunchedEffect(items) {
        storage = withContext(Dispatchers.IO) { DownloadManager.storageInfo() }
    }
    val scope = rememberCoroutineScope()

    var showClearDone by remember { mutableStateOf(false) }
    var showFolderEdit by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(
                vm,
                androidx.compose.ui.res.stringResource(
                    com.xthlove.flymemusic.R.string.downloads_title,
                ),
            )
        }

        item {
            Row(
                Modifier.fillMaxWidth().height(48.dp).glass(999)
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.Search, null, tint = c.ink3,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            "搜索已下载、缓存与队列",
                            style = FlymeType.body,
                            color = c.ink3,
                        )
                    }
                    BasicTextField(
                        value = query, onValueChange = { query = it },
                        singleLine = true,
                        textStyle = FlymeType.body.copy(color = c.ink),
                        cursorBrush = SolidColor(c.ink),
                        modifier = Modifier.fillMaxWidth().semantics {
                            contentDescription = "搜索已下载、缓存与队列"
                        },
                    )
                }
                if (query.isNotEmpty()) {
                    Box(
                        Modifier.size(48.dp)
                            .flymeClickable("清空搜索") { query = "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Outlined.Close, null, tint = c.ink3,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    "all" to "全部",
                    "done" to "已下载 ${doneAll.size}",
                    "cache" to "播放缓存 ${cachedTracks.size}",
                    "queue" to "队列 ${activeAll.size}",
                ).forEach { (key, label) ->
                    val isActive = filter == key
                    Box(
                        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(if (isActive) c.ink else c.surface)
                            .flymeClickable(
                                label, selected = isActive,
                            ) { filter = key }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(
                            label, style = FlymeType.bodySmall,
                            fontWeight = if (isActive) {
                                FontWeight.SemiBold
                            } else {
                                FontWeight.Normal
                            },
                            color = if (isActive) c.onInk else c.ink2,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // 存储占用
        item {
            FlymeCard(Modifier.fillMaxWidth(), radius = 28) {
                Column(Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "已下载 ${storage.doneCount} 首",
                                style = FlymeType.sheetTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                "占用 ${formatBytes(storage.totalBytes)}" +
                                    "（已下载 ${formatBytes(storage.doneBytes)}" +
                                    " · 播放缓存 ${formatBytes(storage.cacheBytes)}" +
                                    if (storage.partBytes > 0)
                                        " · 未完成 ${formatBytes(storage.partBytes)}" else "" +
                                    if (storage.publicBytes > 0)
                                        " · 含公共目录副本 ${formatBytes(storage.publicBytes)}" else "" +
                                    "）· 设备剩余 ${formatBytes(storage.freeBytes)}",
                                style = FlymeType.caption, color = c.ink2,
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
                            scope.launch {
                                val (count, freed) = withContext(Dispatchers.IO) {
                                    DownloadManager.cleanupOrphans()
                                }
                                vm.toast(
                                    if (count > 0)
                                        "已清理 $count 个残留文件，释放 ${formatBytes(freed)}"
                                    else "没有残留文件"
                                )
                            }
                        }
                        if (doneAll.isNotEmpty()) {
                            SmallPillButton("删除全部已下载", warn = true) {
                                showClearDone = true
                            }
                        }
                    }
                    Text(
                        "下载的歌保存在手机公共音乐目录 ${DownloadManager.publicPathText()}/，" +
                            "文件管理器里能看到（含封面与歌词）；" +
                            "已下载的歌播放时优先走本地文件，断网也能听。",
                        style = FlymeType.micro, color = c.ink3,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        }

        // 下载设置
        item { SectionTitle(androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.downloads_settings)) }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.downloads_quality), style = FlymeType.cardTitle,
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
                        style = FlymeType.micro, color = c.ink3,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(FlymeTokens.radiusCover))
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
                                androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.downloads_wifi_only), style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.downloads_wifi_only_hint),
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                        Switch(
                            checked = settings.wifiOnly,
                            modifier = Modifier.a11ySwitch("仅 WiFi 下载", settings.wifiOnly),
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
                    Spacer(Modifier.height(8.dp))
                    DownloadSwitchRow(
                        icon = Icons.Outlined.FavoriteBorder,
                        title = "自动下载收藏",
                        hint = "收藏的在线歌自动进下载队列，断网也能听",
                        checked = settings.autoDownloadFavorites,
                    ) { on ->
                        DownloadManager.setAutoDownloadFavorites(on)
                        if (on) {
                            val result = DownloadManager
                                .autoDownloadFavorites(
                                    context, favorites, vm.gd)
                            vm.toast(
                                if (result != null && result.added > 0) {
                                    "已把 ${result.added} 首收藏加入下载队列"
                                } else {
                                    "自动下载收藏已开启"
                                }
                            )
                        }
                    }
                    DownloadSwitchRow(
                        icon = Icons.Outlined.Cached,
                        title = "播放缓存",
                        hint = "播过的歌后台落盘（以歌曲为键，不存限时直链），" +
                            "下次播放零流量、断网可播；首播会多一份后台流量",
                        checked = settings.streamCacheEnabled,
                    ) { DownloadManager.setStreamCacheEnabled(it) }
                    if (settings.streamCacheEnabled) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "缓存上限", style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.height(8.dp))
                        val capOptions = listOf(256, 512, 1024, 2048)
                        SegmentedControl(
                            options = listOf("256MB", "512MB", "1GB", "2GB"),
                            selected = capOptions
                                .indexOf(settings.streamCacheMaxMb)
                                .coerceAtLeast(1),
                        ) { idx ->
                            DownloadManager.setStreamCacheMaxMb(capOptions[idx])
                        }
                        Text(
                            "当前缓存 ${storage.cacheCount} 首 · " +
                                "${formatBytes(storage.cacheBytes)}，" +
                                "超出上限按最近使用自动淘汰；" +
                                "缓存码率封顶 320kbps，无损请用正式下载。",
                            style = FlymeType.micro, color = c.ink3,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                        if (storage.cacheCount > 0) {
                            Spacer(Modifier.height(10.dp))
                            SmallPillButton("清空播放缓存", warn = true) {
                                scope.launch {
                                    val freed = withContext(Dispatchers.IO) {
                                        DownloadManager.clearStreamCache()
                                    }
                                    vm.toast(
                                        "已清空播放缓存，释放 " +
                                            formatBytes(freed)
                                    )
                                }
                            }
                        }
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

        // 整歌单离线同步：勾选歌单持续补齐（新增自动入队），
        // 仅 WiFi 同步开关 + 空间预估 + 立即同步
        if (!guestMode && (filter == "all" || filter == "queue")) {
            item { SectionTitle("整歌单离线同步") }
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "勾选的歌单会持续补齐到本地：歌单新增歌曲后，" +
                                "进本页或回到 WiFi 时自动加入下载队列。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                        Spacer(Modifier.height(12.dp))
                        DownloadSwitchRow(
                            icon = Icons.Outlined.Wifi,
                            title = "仅 WiFi 同步",
                            hint = "非 WiFi 不入队、回 WiFi 自动补齐；" +
                                "开启时同时打开全局「仅 WiFi 下载」",
                            checked = syncWifiOnly,
                        ) { on ->
                            vm.store.offlineSyncWifiOnly = on
                            if (on) {
                                // 下载器无逐条网络策略：联动全局仅 WiFi，
                                // 否则入队后切移动网仍走流量（文案已明说）
                                DownloadManager.setWifiOnly(true)
                                vm.toast("仅 WiFi 同步已开启（全局仅 WiFi 下载同步开启）")
                            } else {
                                vm.toast("仅 WiFi 同步已关闭，同步可能使用移动流量")
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        // 收藏 + 自建歌单勾选（隐私歌单未验证时不露名）
                        val syncOptions = buildList {
                            add(
                                Triple(
                                    OFFLINE_SYNC_FAVORITES_ID,
                                    "我的收藏",
                                    favorites.size,
                                ),
                            )
                            userPlaylists
                                .filter {
                                    privacyRevealed || it.id !in privateIds
                                }
                                .forEach { playlist ->
                                    add(
                                        Triple(
                                            playlist.id,
                                            playlist.name.ifBlank { "未命名歌单" },
                                            playlist.tracks.size,
                                        ),
                                    )
                                }
                        }
                        syncOptions.forEach { (id, name, count) ->
                            val checked = id in syncIds
                            Row(
                                Modifier.fillMaxWidth()
                                    .flymeClickable(
                                        "$name 离线同步",
                                        selected = checked,
                                    ) {
                                        val next = syncIds.toMutableSet()
                                        if (checked) next.remove(id)
                                        else next.add(id)
                                        vm.store.offlineSyncPlaylistIds = next
                                        if (!checked) {
                                            val result = OfflineSync.syncNow(
                                                context, vm.store, vm.gd,
                                            )
                                            vm.toast(
                                                when {
                                                    result.deferredForWifi ->
                                                        "已勾选「$name」，回 WiFi 后自动同步"
                                                    (result.enqueued?.added ?: 0) > 0 ->
                                                        "「$name」已加入同步，" +
                                                            "新增 ${result.enqueued?.added} 首入队"
                                                    else -> "「$name」已勾选同步"
                                                },
                                            )
                                        }
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        name, style = FlymeType.cardTitle,
                                        fontWeight = FontWeight.SemiBold,
                                        color = c.ink,
                                    )
                                    Text(
                                        "$count 首",
                                        style = FlymeType.caption,
                                        color = c.ink2,
                                    )
                                }
                                Box(
                                    Modifier.clip(
                                        RoundedCornerShape(
                                            FlymeTokens.radiusChip,
                                        ),
                                    ).background(
                                        if (checked) c.ink else c.inset,
                                    ).padding(
                                        horizontal = 14.dp, vertical = 8.dp,
                                    ),
                                ) {
                                    Text(
                                        if (checked) "同步中" else "未同步",
                                        style = FlymeType.caption,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (checked) c.onInk else c.ink2,
                                    )
                                }
                            }
                        }
                        if (syncIds.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "同步预估：还需下载 ${syncEstimate.toDownload} 首" +
                                    " · 约 ${formatBytes(syncEstimate.bytesPrivate)}" +
                                    "（含公共目录副本约 " +
                                    "${formatBytes(syncEstimate.bytesWithPublicCopy)}）" +
                                    if (syncEstimate.unknownDuration > 0) {
                                        " · ${syncEstimate.unknownDuration} 首时长未知按 4 分钟估"
                                    } else {
                                        ""
                                    } +
                                    " · 设备剩余 ${formatBytes(storage.freeBytes)}",
                                style = FlymeType.caption,
                                color = c.ink2,
                            )
                            Spacer(Modifier.height(12.dp))
                            SmallPillButton("立即同步") {
                                val result = OfflineSync.syncNow(
                                    context, vm.store, vm.gd,
                                )
                                vm.toast(
                                    when {
                                        result.deferredForWifi ->
                                            "当前不是 WiFi，已推迟到回 WiFi 自动同步"
                                        (result.enqueued?.added ?: 0) > 0 ->
                                            "已把 ${result.enqueued?.added} 首加入下载队列"
                                        else -> "已全部同步到本地"
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 失败重试清单：失败项单独成区，一键全部重试
        if (failedItems.isNotEmpty() &&
            (filter == "all" || filter == "queue")
        ) {
            item {
                SectionTitle("下载失败 ${failedItems.size}", "全部重试") {
                    val n = OfflineSync.retryAllFailed(context, vm.gd)
                    vm.toast("已重新排队 $n 首失败下载")
                }
            }
            items(failedItems, key = { "f-${it.key}" }) { item ->
                DownloadQueueRow(vm, item)
            }
        }

        // 队列
        if ((filter == "all" || filter == "queue") && active.isNotEmpty()) {
            item { SectionTitle("下载队列 ${active.size}") }
            items(active, key = { "q-${it.key}" }) { item ->
                DownloadQueueRow(vm, item)
            }
        }

        // 已下载
        if (filter == "all" || filter == "done") {
        item { SectionTitle("已下载 ${done.size}") }
        if (done.isEmpty()) {
            item {
                EmptyCard(
                    if (query.isBlank()) "还没有下载的歌" else "没搜到",
                    if (query.isBlank()) {
                        "在歌曲的「···」里点「下载到本地」，或在歌单页点「下载全部」。"
                    } else {
                        "已下载里没有匹配「$query」的歌曲。"
                    },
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
        }

        // 播放缓存（流媒体落盘，离线可播；可单删/清空）
        if (filter == "all" || filter == "cache") {
            item { SectionTitle("播放缓存 ${cached.size}") }
            if (cached.isEmpty()) {
                item {
                    EmptyCard(
                        if (query.isBlank()) "还没有播放缓存" else "没搜到",
                        if (query.isBlank()) {
                            "开启播放缓存后，播过的在线歌会自动落盘，" +
                                "下次断网也能听。"
                        } else {
                            "播放缓存里没有匹配「$query」的歌曲。"
                        },
                    )
                }
            } else {
                item {
                    PlayAllButton(cached.size) {
                        vm.player.playQueue(cached, 0)
                    }
                    Spacer(Modifier.height(14.dp))
                }
                itemsIndexed(
                    cached, key = { _, t -> "cache-${t.key}" },
                ) { index, track ->
                    CachedRow(
                        vm = vm, track = track,
                        isCurrent = playerState.current?.key == track.key,
                        onPlay = {
                            vm.player.playClicked(cached, track, index)
                        },
                    )
                }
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
                        style = FlymeType.caption, color = c.ink,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "锁屏媒体通知的第二行会显示当前歌词（系统排版因机型而异）。" +
                            "HyperOS 超级岛/焦点通知已按小米规范写入参数，但正式上岛" +
                            "需小米开发者上架预审与白名单，未获权限前系统会忽略，" +
                            "只显示标准媒体通知——这不是已支持超级岛。",
                        style = FlymeType.caption, color = c.ink2,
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
                    "确定删除 ${doneAll.size} 首已下载歌曲" +
                        "（${formatBytes(storage.doneBytes)}）吗？队列里未完成的不会受影响。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearDone = false
                    scope.launch {
                        val n = withContext(Dispatchers.IO) {
                            DownloadManager.clearDownloaded()
                        }
                        vm.toast("已删除 $n 首下载")
                    }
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
        Modifier.minTouchTarget()
            .flymeClickable(text, onClick = onClick)
            .clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.inset)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Text(
            text, style = FlymeType.body,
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
                        item.track.name, style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        statusText(item), style = FlymeType.caption,
                        color = if (item.status == DownloadStatus.FAILED) c.warn else c.ink2,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                when (item.status) {
                    DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED,
                    DownloadStatus.WAITING_WIFI -> IconButton(
                        onClick = { DownloadManager.pause(item.key) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            Icons.Filled.Pause, "暂停", tint = c.ink,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    DownloadStatus.PAUSED -> IconButton(
                        onClick = { DownloadManager.resume(context, item.key, vm.gd) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            Icons.Filled.PlayArrow, "继续下载", tint = c.ink,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    DownloadStatus.FAILED -> IconButton(
                        onClick = { DownloadManager.resume(context, item.key, vm.gd) },
                        modifier = Modifier.size(48.dp),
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
                    modifier = Modifier.size(48.dp),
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
                        .clip(RoundedCornerShape(FlymeTokens.radiusChip)),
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
            Modifier.fillMaxWidth()
                .flymeClickable(
                    "播放《${item.track.name}》", mergeDescendants = false,
                ) { onPlay() }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val coverFile = remember(item.key, item.coverFileName) {
                DownloadManager.coverFile(item)
            }
            CoverImage(
                coverFile?.let { "file://${it.path}" } ?: item.track.coverUrl,
                item.track.name, 52, 12,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    item.track.name, style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isCurrent) c.emerald else c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    item.track.artistText,
                    style = FlymeType.caption, color = c.ink2,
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
                        style = FlymeType.micro,
                        fontWeight = FontWeight.SemiBold, color = c.ink2,
                    )
                }
                Text(
                    formatBytes(item.sizeBytes),
                    style = FlymeType.micro, color = c.ink3,
                )
            }
            IconButton(
                onClick = { showDelete = true },
                modifier = Modifier.size(48.dp),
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


/** 下载设置开关行（自动下载收藏/播放缓存共用）。 */
@Composable
private fun DownloadSwitchRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    hint: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp)
                .clip(RoundedCornerShape(FlymeTokens.radiusCover))
                .background(c.inset),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = c.ink, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title, style = FlymeType.cardTitle,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
            Text(hint, style = FlymeType.caption, color = c.ink2)
        }
        Switch(
            checked = checked,
            modifier = Modifier.a11ySwitch(title, checked).semantics { contentDescription = "$title 开关" },
            onCheckedChange = onChange,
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

/** 播放缓存行：点按离线播放，右侧删单首缓存。 */
@Composable
private fun CachedRow(
    vm: AppViewModel,
    track: Track,
    isCurrent: Boolean,
    onPlay: () -> Unit,
) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .flymeClickable(
                    "播放《${track.name}》", mergeDescendants = false,
                ) { onPlay() }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverImage(track.coverUrl, track.name, 52, 12)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    track.name, style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isCurrent) c.emerald else c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${track.artistText} · ${track.sourceLabel} · 已缓存",
                    style = FlymeType.caption, color = c.ink2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                Icons.Outlined.CheckCircle, "已缓存", tint = c.emerald,
                modifier = Modifier.size(16.dp),
            )
            IconButton(
                onClick = {
                    DownloadManager.removeStreamCache(TrackIdentity.identityKey(track))
                    vm.toast("已删除「${track.name}」的播放缓存")
                },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    Icons.Outlined.DeleteOutline, "删除缓存", tint = c.ink3,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
