package com.xthlove.flymemusic.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xthlove.flymemusic.data.DownloadManager
import com.xthlove.flymemusic.data.guestMode
import com.xthlove.flymemusic.data.isPrivatePlaylist
import com.xthlove.flymemusic.data.togglePrivatePlaylist
import com.xthlove.flymemusic.data.DownloadStatus
import com.xthlove.flymemusic.data.PlaylistSummary
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.downloadQualityLabel
import com.xthlove.flymemusic.data.formatBytes
import com.xthlove.flymemusic.data.formatCount
import kotlinx.coroutines.launch
import kotlin.random.Random

@Composable
fun SubPageHeader(
    vm: AppViewModel, title: String,
    onBack: (() -> Unit)? = null,
    action: @Composable (() -> Unit)? = null,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassCircleButton(Icons.Outlined.ArrowBack, "返回") { onBack?.invoke() ?: vm.back() }
        Spacer(Modifier.width(12.dp))
        Text(title, style = FlymeType.section, color = c.ink,
            modifier = Modifier.weight(1f).a11yHeading(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        action?.invoke()
    }
}

@Composable
fun PlayAllButton(count: Int, onClick: () -> Unit) {
    val c = LocalFlyme.current
    Row(
        Modifier.minTouchTarget()
            .clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.selected)
            .flymeClickable("播放全部 $count 首", onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.PlayArrow, null,
            tint = c.onInk,
            modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text("播放全部 $count 首", style = FlymeType.body, fontWeight = FontWeight.SemiBold,
            color = c.onInk)
    }
}

/** 次级操作胶囊：inset 近纯色面、无阴影无描边，与主钮（selected 实色）拉开层级。 */
@Composable
private fun SecondaryActionChip(text: String, onClick: () -> Unit) {
    val c = LocalFlyme.current
    Box(
        Modifier.minTouchTarget()
            .flymeClickable(text, onClick = onClick)
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(c.inset)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, style = FlymeType.body,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
    }
}

/** 小列表嵌入卡（≤30 首）；长列表请用 LazyColumn 内的 trackRows 虚拟化，勿整表塞进 item。 */
@Composable
fun TrackListCard(vm: AppViewModel, tracks: List<Track>) {
    var actionTrack by remember { mutableStateOf<Track?>(null) }
    val favorites by vm.store.favorites.collectAsState()
    val favoriteKeys = remember(favorites) { favorites.map { it.key }.toSet() }
    FlymeCard(Modifier.fillMaxWidth()) {
        tracks.forEachIndexed { i, t ->
            key("${t.key}:$i") {
                TrackRow(
                    track = t, coverUrl = vm.coverOf(t),
                    isFavorite = t.key in favoriteKeys,
                    onClick = { vm.player.playClicked(tracks, t, i) },
                    onToggleFavorite = { vm.store.toggleFavorite(t) },
                    onMore = { actionTrack = t },
                )
            }
        }
    }
    actionTrack?.let { t -> TrackActionsSheet(vm, t) { actionTrack = null } }
}

/** 页面级歌曲操作弹层状态：配合 trackRows 使用。 */
@Composable
fun rememberTrackActionSheet(vm: AppViewModel): (Track) -> Unit {
    val actionTrack = remember { mutableStateOf<Track?>(null) }
    actionTrack.value?.let { t -> TrackActionsSheet(vm, t) { actionTrack.value = null } }
    return remember { { t: Track -> actionTrack.value = t } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackActionsSheet(vm: AppViewModel, track: Track, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    LaunchedEffect(Unit) { DownloadManager.ensureInit(context, vm.gd) }
    val downloadItems by DownloadManager.items.collectAsState()
    val downloadSettings by DownloadManager.settings.collectAsState()
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    var showCreate by remember { mutableStateOf(false) }
    // MV 入口只在查到真实 mvid 后才出现
    var mvId by remember(track.key) { mutableLongStateOf(0L) }
    LaunchedEffect(track.key) {
        if (track.source == "netease") {
            mvId = try {
                com.xthlove.flymemusic.data.ContentApi.songMvId(track.id)
            } catch (e: Exception) { 0L }
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        // 可滚动 + 屏高 85% 上限：歌单多/小屏/大字体时不溢出
        val sheetMaxH = (androidx.compose.ui.platform.LocalConfiguration
            .current.screenHeightDp * 0.85f).dp
        Column(
            Modifier.fillMaxWidth().heightIn(max = sheetMaxH)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp).padding(bottom = 24.dp),
        ) {
            Text(track.name, style = FlymeType.sheetTitle, color = c.ink,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            EntryRow(
                if (vm.store.isFavorite(track)) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                if (vm.store.isFavorite(track)) "取消收藏" else "收藏",
                track.artistText,
            ) { vm.store.toggleFavorite(track); onDismiss() }
            // 队列操作：下一首播放 / 加入队列末尾（无队列时直接播放）
            EntryRow(
                Icons.Outlined.SkipNext, "下一首播放",
                "插到当前歌曲之后",
            ) {
                vm.player.playNext(track)
                vm.toast("将在下一首播放《${track.name}》")
                onDismiss()
            }
            EntryRow(
                Icons.Outlined.PlaylistAdd, "加入队列",
                "排到播放队列末尾",
            ) {
                vm.player.addToQueue(track)
                vm.toast("已加入队列《${track.name}》")
                onDismiss()
            }
            ShareSongMenuRow(track)
            // 下载离线入口：状态真实反映队列/已下载，点按去下载页管理
            val dlItem = downloadItems.firstOrNull { it.key == track.key }
            when {
                track.source == "local" -> EntryRow(
                    Icons.Outlined.CheckCircle, "已是本地文件", "无需下载，断网可播",
                ) { onDismiss() }
                dlItem?.status == DownloadStatus.DONE -> EntryRow(
                    Icons.Outlined.CheckCircle, "已下载到本地",
                    "${dlItem.format} · ${formatBytes(dlItem.sizeBytes)} · 点按管理",
                ) { onDismiss(); vm.navigate(Screen.Downloads) }
                dlItem != null && dlItem.isActive -> EntryRow(
                    Icons.Outlined.Download, "正在下载队列中",
                    if (dlItem.status == DownloadStatus.WAITING_WIFI) "等待 WiFi · 点按查看"
                    else "点按查看进度",
                ) { onDismiss(); vm.navigate(Screen.Downloads) }
                else -> EntryRow(
                    Icons.Outlined.Download, "下载到本地",
                    "离线播放 · ${downloadQualityLabel(downloadSettings.br)}" +
                        if (downloadSettings.wifiOnly) " · 仅 WiFi" else "",
                ) {
                    vm.toast(enqueueDownloads(vm, context, listOf(track)))
                    onDismiss()
                }
            }
            val hasDetailEntries = track.source == "netease"
            if (hasDetailEntries) EntryDivider()
            if (track.albumId.isNotBlank() && track.albumId != "0" && track.source == "netease") {
                EntryRow(Icons.Outlined.Album, "查看专辑", track.album) {
                    onDismiss(); vm.navigate(Screen.AlbumDetail(track.albumId))
                }
            }
            val aid = track.artistIds.firstOrNull()
            if (!aid.isNullOrBlank() && aid != "0" && track.source == "netease") {
                EntryRow(Icons.Outlined.Person, "查看歌手", track.artistText) {
                    onDismiss(); vm.navigate(Screen.ArtistDetail(aid, track.artistText))
                }
            }
            if (track.source == "netease") {
                EntryRow(Icons.Outlined.Comment, "歌曲评论", "网易云热门与最新评论") {
                    onDismiss(); vm.navigate(ContentComments(track))
                }
            }
            if (mvId > 0) {
                EntryRow(Icons.Outlined.OndemandVideo, "观看 MV", track.name) {
                    onDismiss(); vm.navigate(ContentMv(mvId.toString(), track.name))
                }
            }
            EntryDivider()
            Text(
                "加入歌单", style = FlymeType.caption,
                fontWeight = FontWeight.SemiBold, color = c.ink2,
                modifier = Modifier.padding(
                    start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp,
                ),
            )
            userPlaylists.forEach { p ->
                EntryRow(Icons.Outlined.QueueMusic, p.name, "${p.tracks.size} 首") {
                    vm.store.addToPlaylist(p.id, track)
                    vm.toast("已加入「${p.name}」"); onDismiss()
                }
            }
            EntryRow(Icons.Outlined.Add, "新建歌单并加入", "") { showCreate = true }
        }
    }
    if (showCreate) {
        TextInputDialog("新建歌单", "歌单名称", "", onDismiss = { showCreate = false }) { name ->
            if (name.isNotBlank()) {
                val p = vm.store.createPlaylist(name.trim())
                vm.store.addToPlaylist(p.id, track)
                vm.toast("已加入「${p.name}」")
            }
            showCreate = false; onDismiss()
        }
    }
}

@Composable
fun PlaylistDetailPage(vm: AppViewModel, summary: PlaylistSummary) {
    val c = LocalFlyme.current
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var detail by remember { mutableStateOf<PlaylistSummary?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    fun load() {
        loading = true; error = null
        scope.launch {
            try {
                if (summary.source == "qq") {
                    val d = ExtraSources.qqPlaylistDetail(summary.id)
                    detail = d.first; tracks = d.second
                } else {
                    val d = vm.netease.playlistDetail(summary.id)
                    detail = d.summary; tracks = d.tracks
                }
            } catch (e: Exception) { error = e.message ?: "歌单加载失败" }
            loading = false
        }
    }
    LaunchedEffect(summary.id) { load() }
    val onMore = rememberTrackActionSheet(vm)
    val favorites by vm.store.favorites.collectAsState()
    val favoriteKeys = remember(favorites) { favorites.map { it.key }.toSet() }
    val shown = detail ?: summary
    val savedState by vm.store.savedPlaylists.collectAsState()
    val isSaved = savedState.any { it.source == summary.source && it.id == summary.id }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌单") {
                GlassCircleButton(
                    if (isSaved) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                    "收藏歌单",
                ) {
                    val now = vm.store.toggleSavedPlaylist(shown)
                    vm.toast(if (now) "已收藏歌单" else "已取消收藏")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                CoverImage(shown.coverUrl, shown.name, 120, FlymeTokens.radiusCoverLarge.value.toInt())
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(shown.name, style = FlymeType.section, color = c.ink)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "${shown.trackCount} 首 · 播放 ${formatCount(shown.playCount)}",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    if (shown.description.isNotBlank()) {
                        Text(shown.description, style = FlymeType.caption, color = c.ink3,
                            maxLines = 3, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (tracks.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PlayAllButton(tracks.size) { vm.player.playQueue(tracks, 0) }
                    DownloadAllButton(vm, tracks)
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SecondaryActionChip("存为本地歌单") {
                        val p = com.xthlove.flymemusic.data.PlaylistIO
                            .addPlaylistToStore(vm.store, shown.name, tracks)
                        vm.toast("已存为本地歌单「${p.name}」，${p.tracks.size} 首")
                    }
                    SecondaryActionChip("导入导出") {
                        vm.navigate(ContentImportExport)
                    }
                }
                Spacer(Modifier.height(12.dp))
                FlymeCard(Modifier.fillMaxWidth()) {
                    SharePlaylistMenuRow(shown.name, tracks)
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        when {
            loading -> item { TrackSkeletonRows(rows = 6, label = "正在加载歌单…") }
            error != null -> item { ErrorState("歌单没加载出来", error) { load() } }
            tracks.isEmpty() -> item {
                EmptyState("歌单是空的", "这个歌单里暂时没有歌曲。",
                    icon = Icons.Outlined.QueueMusic)
            }
            else -> trackRows(
                tracks = tracks, coverOf = { vm.coverOf(it) },
                isFavorite = { it.key in favoriteKeys }, keyPrefix = "playlist",
                onPlay = { i, track -> vm.player.playClicked(tracks, track, i) },
                onToggleFavorite = { vm.store.toggleFavorite(it) },
                onMore = onMore,
            )
        }
    }
}

@Composable
fun UserPlaylistDetailPage(vm: AppViewModel, id: String) {
    val c = LocalFlyme.current
    // 访客/隐私守卫：访客下自建歌单整体不可见；隐私歌单未验证
    // 不露内容（深链/返回栈残留也进不来）
    val privacyRevealed by PrivacyReveal.revealed.collectAsState()
    if (vm.store.guestMode) {
        GuestHiddenPage(vm, "自建歌单")
        return
    }
    if (vm.store.isPrivatePlaylist(id) && !privacyRevealed) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                "这是隐私歌单",
                style = FlymeType.section, color = c.ink,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "在「应用锁与隐私」验证后临时显示。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier.minTouchTarget()
                    .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                    .background(c.selected)
                    .flymeClickable("去验证") {
                        vm.navigate(PrivacyLockScreen)
                    }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Text(
                    "去验证", style = FlymeType.body,
                    fontWeight = FontWeight.SemiBold, color = c.onInk,
                )
            }
        }
        return
    }
    val playlists by vm.store.userPlaylists.collectAsState()
    val playlist = playlists.firstOrNull { it.id == id }
    var showRename by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    val exportContext = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingExport by remember { mutableStateOf("") }
    fun writeExport(uri: android.net.Uri?) {
        if (uri == null) return
        try {
            exportContext.contentResolver.openOutputStream(uri)?.use {
                it.write(pendingExport.toByteArray(Charsets.UTF_8))
            }
            vm.toast("歌单已导出")
        } catch (e: Exception) {
            vm.toast("导出失败：${e.message ?: "无法写入文件"}")
        }
    }
    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { writeExport(it) }
    val exportM3uLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/x-mpegurl"),
    ) { writeExport(it) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, playlist?.name ?: "歌单") {
                GlassCircleButton(Icons.Outlined.Edit, "重命名") { showRename = true }
                Spacer(Modifier.width(10.dp))
                GlassCircleButton(Icons.Outlined.DeleteOutline, "删除") { showDelete = true }
            }
        }
        if (playlist == null) {
            item { EmptyCard("歌单不存在", "它可能已被删除。") }
        } else {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlaylistMosaicCover(
                        playlist.id, playlist.name, 84,
                        FlymeTokens.radiusCoverLarge.value.toInt(),
                        tracks = playlist.tracks,
                        coverOf = { vm.coverOf(it) },
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            playlist.name, style = FlymeType.section, color = c.ink,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${playlist.tracks.size} 首 · 自建歌单",
                            style = FlymeType.caption, color = c.ink2,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (playlist.tracks.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PlayAllButton(playlist.tracks.size) {
                            vm.player.playQueue(playlist.tracks, 0)
                        }
                        DownloadAllButton(vm, playlist.tracks)
                    }
                    Spacer(Modifier.height(12.dp))
                    // 次级操作同排分组：导出两种格式 + 隐私标记，不再各占一行
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SecondaryActionChip("导出 JSON") {
                            vm.launchAfterSystemConfirm(
                                scope, SystemGates.STORAGE_FILES,
                            ) {
                                pendingExport = com.xthlove.flymemusic.data
                                    .PlaylistIO.playlistToJson(
                                        playlist.name, playlist.tracks)
                                exportJsonLauncher.launch(
                                    "${playlist.name}.json")
                            }
                        }
                        SecondaryActionChip("导出 M3U") {
                            vm.launchAfterSystemConfirm(
                                scope, SystemGates.STORAGE_FILES,
                            ) {
                                pendingExport = com.xthlove.flymemusic.data
                                    .PlaylistIO.playlistToM3u(
                                        playlist.name, playlist.tracks)
                                exportM3uLauncher.launch(
                                    "${playlist.name}.m3u")
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val isPrivate = vm.store.isPrivatePlaylist(playlist.id)
                        SecondaryActionChip(
                            if (isPrivate) "隐私歌单 · 点按取消" else "设为隐私歌单",
                        ) {
                            val nowPrivate = vm.store
                                .togglePrivatePlaylist(playlist.id)
                            vm.toast(
                                if (nowPrivate) {
                                    "已设为隐私歌单，曲库与「我的」默认隐藏"
                                } else {
                                    "已取消隐私标记"
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    FlymeCard(Modifier.fillMaxWidth()) {
                        // 快照一份曲目：自建歌单 tracks 是可变列表，
                        // 分享预览按打开时的内容算
                        SharePlaylistMenuRow(
                            playlist.name, playlist.tracks.toList())
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
            if (playlist.tracks.isEmpty()) {
                item { EmptyCard("歌单是空的", "在歌曲的「···」里把歌加进来。") }
            } else {
                itemsIndexed(playlist.tracks, key = { i, t -> "user-playlist:${t.key}:$i" },
                    contentType = { _, _ -> "track" }) { i, t ->
                    FlymeCard(Modifier.animateItem().fillMaxWidth().padding(bottom = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                TrackRow(
                                    track = t, coverUrl = vm.coverOf(t),
                                    isFavorite = vm.store.isFavorite(t),
                                    onClick = { vm.player.playClicked(playlist.tracks, t, i) },
                                    onToggleFavorite = { vm.store.toggleFavorite(t) },
                                )
                            }
                            Box(
                                Modifier.size(48.dp).flymeClickable("从歌单移除《${t.name}》") {
                                    vm.store.removeFromPlaylist(id, t.key)
                                    vm.toastWithAction(
                                        "已从歌单移除《${t.name}》", "撤销",
                                    ) { vm.store.addToPlaylist(id, t) }
                                },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Outlined.Close, null, tint = c.ink3,
                                    modifier = Modifier.size(22.dp))
                            }
                            Spacer(Modifier.width(8.dp))
                        }
                    }
                }
            }
        }
    }
    if (showRename && playlist != null) {
        TextInputDialog("重命名歌单", "歌单名称", playlist.name,
            onDismiss = { showRename = false }) { name ->
            if (name.isNotBlank()) vm.store.renamePlaylist(id, name.trim())
            showRename = false
        }
    }
    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text("删除歌单", style = FlymeType.sheetTitle) },
            text = {
                    Text(
                        "确定删除「${playlist?.name}」吗？里面的歌曲记录会一并移除。",
                        style = FlymeType.body, color = c.ink2,
                    )
                },
            confirmButton = {
                TextButton(onClick = {
                    val snapshot = playlist
                    vm.store.deletePlaylist(id); showDelete = false; vm.back()
                    if (snapshot != null) {
                        vm.toastWithAction(
                            "已删除歌单「${snapshot.name}」", "撤销",
                        ) {
                            vm.store.createPlaylistWithTracks(
                                snapshot.name, snapshot.tracks.toList(),
                            )
                        }
                    }
                }) { Text("删除", style = FlymeType.label, color = c.warn) }
            },
            dismissButton = {
                    TextButton(onClick = { showDelete = false }) {
                        Text("取消", style = FlymeType.label)
                    }
                },
        )
    }
}

@Composable
fun AlbumDetailPage(vm: AppViewModel, id: String) {
    val c = LocalFlyme.current
    var detail by remember { mutableStateOf<com.xthlove.flymemusic.data.NeteaseApi.AlbumDetail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun load() {
        error = null
        scope.launch {
            try { detail = vm.netease.albumDetail(id) }
            catch (e: Exception) { error = e.message ?: "专辑加载失败" }
        }
    }
    LaunchedEffect(id) { load() }
    val onMore = rememberTrackActionSheet(vm)
    val favorites by vm.store.favorites.collectAsState()
    val favoriteKeys = remember(favorites) { favorites.map { it.key }.toSet() }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item { SubPageHeader(vm, "专辑") }
        val d = detail
        when {
            error != null -> item { ErrorState("专辑没加载出来", error) { load() } }
            d == null -> item { TrackSkeletonRows(rows = 5, label = "正在加载专辑…") }
            else -> {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CoverImage(d.coverUrl, d.name, 120, FlymeTokens.radiusCoverLarge.value.toInt())
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(d.name, style = FlymeType.section, color = c.ink)
                            Text(d.artist, style = FlymeType.body, color = c.ink2,
                                modifier = Modifier.padding(top = 4.dp))
                            Text("${d.tracks.size} 首", style = FlymeType.caption, color = c.ink3)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PlayAllButton(d.tracks.size) { vm.player.playQueue(d.tracks, 0) }
                        DownloadAllButton(vm, d.tracks)
                    }
                    Spacer(Modifier.height(12.dp))
                }
                trackRows(
                    tracks = d.tracks, coverOf = { vm.coverOf(it) },
                    isFavorite = { it.key in favoriteKeys }, keyPrefix = "album",
                    onPlay = { i, track -> vm.player.playClicked(d.tracks, track, i) },
                    onToggleFavorite = { vm.store.toggleFavorite(it) },
                    onMore = onMore,
                )
            }
        }
    }
}

@Composable
fun ArtistDetailPage(vm: AppViewModel, id: String, name: String) {
    val c = LocalFlyme.current
    var detail by remember { mutableStateOf<com.xthlove.flymemusic.data.NeteaseApi.ArtistDetail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun load() {
        error = null
        scope.launch {
            try { detail = vm.netease.artistDetail(id) }
            catch (e: Exception) { error = e.message ?: "歌手加载失败" }
        }
    }
    LaunchedEffect(id) { load() }
    val onMore = rememberTrackActionSheet(vm)
    val favorites by vm.store.favorites.collectAsState()
    val favoriteKeys = remember(favorites) { favorites.map { it.key }.toSet() }
    val gridColumns = flymeGridColumns()
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item { SubPageHeader(vm, name.ifBlank { "歌手" }) }
        val d = detail
        when {
            error != null -> item { ErrorState("歌手没加载出来", error) { load() } }
            d == null -> item { TrackSkeletonRows(rows = 5, label = "正在加载歌手…") }
            else -> {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CoverImage(d.coverUrl, d.name, 96, 999)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(d.name, style = FlymeType.section, color = c.ink)
                            if (d.brief.isNotBlank()) {
                                Text(d.brief, style = FlymeType.caption, color = c.ink2,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (d.hotSongs.isNotEmpty()) {
                            PlayAllButton(d.hotSongs.size) { vm.player.playQueue(d.hotSongs, 0) }
                        }
                        val content = rememberContentStore()
                        val follows by content.follows.collectAsState()
                        val following = follows.any { it.id == id }
                        Box(
                            Modifier.minTouchTarget()
                                .flymeClickable(
                                    if (following) "取消关注 ${d.name}"
                                    else "关注 ${d.name}",
                                    selected = following,
                                ) {
                                    if (following) {
                                        content.unfollow(id)
                                        vm.toast("已取消关注 ${d.name}")
                                    } else {
                                        scope.launch {
                                            // 先拉官方专辑/歌曲数作更新检查基线
                                            val stats = try {
                                                com.xthlove.flymemusic.data.ContentApi
                                                    .artistStats(id)
                                            } catch (e: Exception) { null }
                                            val latest = try {
                                                com.xthlove.flymemusic.data.ContentApi
                                                    .latestAlbum(id)
                                            } catch (e: Exception) { null }
                                            content.follow(
                                                com.xthlove.flymemusic.data.FollowedArtist(
                                                    id = id,
                                                    name = d.name,
                                                    coverUrl = d.coverUrl,
                                                    albumSize = stats?.albumSize ?: d.albums.size,
                                                    musicSize = stats?.musicSize ?: 0,
                                                    latestAlbumId = latest?.id ?: "",
                                                    latestAlbumName = latest?.name ?: "",
                                                    lastCheckedAt = System.currentTimeMillis(),
                                                )
                                            )
                                            vm.toast("已关注 ${d.name}，新作品会在「关注歌手」里提醒")
                                        }
                                    }
                                }
                                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(if (following) c.inset else c.selected)
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                        ) {
                            Text(
                                if (following) "已关注" else "关注",
                                style = FlymeType.body,
                                fontWeight = FontWeight.SemiBold,
                                color = if (following) c.ink else c.onInk,
                            )
                        }
                    }
                }
                item { SectionTitle("热门歌曲") }
                trackRows(
                    tracks = d.hotSongs, coverOf = { vm.coverOf(it) },
                    isFavorite = { it.key in favoriteKeys }, keyPrefix = "artist",
                    onPlay = { i, track -> vm.player.playClicked(d.hotSongs, track, i) },
                    onToggleFavorite = { vm.store.toggleFavorite(it) },
                    onMore = onMore,
                )
                if (d.albums.isNotEmpty()) {
                    item { SectionTitle("专辑") }
                    items(d.albums.chunked(gridColumns),
                        key = { row -> "albums:" + row.joinToString(",") { it.id } },
                        contentType = { "album-row" }) { row ->
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            row.forEach { a ->
                                Box(Modifier.weight(1f)) {
                                    PlaylistCard(a, fill = true) {
                                        vm.navigate(Screen.AlbumDetail(a.id))
                                    }
                                }
                            }
                            repeat(gridColumns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

private val SQUARE_CATS = listOf("全部", "华语", "欧美", "日语", "韩语", "流行", "摇滚", "民谣", "电子", "说唱", "轻音乐", "爵士", "乡村", "R&B/Soul", "古典", "古风", "治愈", "夜晚", "学习", "运动")

private const val SQUARE_PAGE_SIZE = 30

/**
 * 歌单广场：走 /api/playlist/list 分页接口（旧 /api/top/playlist
 * 已下线 404；order=new 返回空，恒 hot，随机性靠随机 offset）。
 * 每日首次刷新口径：同日同分类用当日缓存（进页面/切回分类不重复
 * 拉），当天没缓存的分类才拉并落盘；下拉刷新/换一批手动拉新并
 * 覆盖缓存；跨天缓存作废。底部「加载更多」按 offset 递增追加
 * 去重并更新缓存。拉新失败保留旧列表并小字标注，无数据才错误卡
 * （带重试）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistSquarePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    var cat by remember { mutableIntStateOf(0) }
    var playlists by remember { mutableStateOf<List<PlaylistSummary>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var endReached by remember { mutableStateOf(false) }
    var stale by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var nextOffset by remember { mutableIntStateOf(0) }
    // 本页数据所属的本地日期；回前台跨天才拉新，同日用缓存
    var loadedDate by remember { mutableStateOf("") }
    // 代次号：切分类/拉新后旧请求回来直接丢弃，避免串数据
    var generation by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val gridColumns = flymeGridColumns()

    /**
     * 拉一批：随机 offset 起点（order 恒 hot）。keepOld=true 时保留
     * 旧列表不闪烁。useCache=true（进页面/切分类/跨天回前台）时先查
     * 当日同分类缓存，命中直接展示不发请求；手动刷新传 false 绕过
     * 缓存拉新，成功后覆盖当日缓存。
     */
    fun loadFresh(keepOld: Boolean, useCache: Boolean = false) {
        val gen = ++generation
        val catName = SQUARE_CATS[cat]
        loadedDate = vm.store.todayKey()
        if (useCache) {
            val cache = vm.store.loadDailySquare(catName)
            if (cache != null) {
                playlists = cache.playlists
                nextOffset = cache.nextOffset
                endReached = cache.endReached
                error = null
                stale = false
                loading = false
                refreshing = false
                return
            }
        }
        // 「全部」池子大，起点可深一些；小分类起点浅，避免越界空页
        val maxPage = if (cat == 0) 10 else 5
        var startOffset = Random.nextInt(0, maxPage + 1) * SQUARE_PAGE_SIZE
        if (!keepOld) {
            playlists = emptyList()
            loading = true
        }
        error = null
        endReached = false
        scope.launch {
            try {
                var fetched = vm.netease.topPlaylists(
                    catName, SQUARE_PAGE_SIZE, startOffset,
                )
                if (fetched.isEmpty() && startOffset > 0) {
                    // 随机起点越过该分类尾部：回退到第一页再拉
                    startOffset = 0
                    fetched = vm.netease.topPlaylists(
                        catName, SQUARE_PAGE_SIZE, 0,
                    )
                }
                if (gen != generation) return@launch
                playlists = fetched.distinctBy { it.id }
                nextOffset = startOffset + fetched.size
                endReached = fetched.size < SQUARE_PAGE_SIZE
                stale = false
                vm.store.saveDailySquare(catName, playlists, nextOffset, endReached)
            } catch (e: Exception) {
                if (gen != generation) return@launch
                if (playlists.isEmpty()) error = e.message ?: "加载失败"
                else stale = true
            }
            if (gen == generation) {
                loading = false
                refreshing = false
            }
        }
    }

    fun loadMore() {
        if (loadingMore || loading || refreshing || endReached) return
        val gen = generation
        val catName = SQUARE_CATS[cat]
        loadingMore = true
        scope.launch {
            try {
                val fetched = vm.netease.topPlaylists(
                    catName, SQUARE_PAGE_SIZE, nextOffset,
                )
                if (gen != generation) return@launch
                val known = playlists.map { it.id }.toSet()
                val fresh = fetched.filter { it.id !in known }
                playlists = playlists + fresh
                nextOffset += fetched.size
                if (fetched.size < SQUARE_PAGE_SIZE || fresh.isEmpty()) endReached = true
                stale = false
                // 加载更多后的列表+游标更新当日缓存，同日重进不丢
                vm.store.saveDailySquare(catName, playlists, nextOffset, endReached)
            } catch (e: Exception) {
                if (gen == generation) vm.toastWithAction(
                    "加载更多失败，稍后再试", "重试",
                ) { loadMore() }
            }
            if (gen == generation) loadingMore = false
        }
    }

    // 进入页面与切分类先查当日同分类缓存，命中不拉；同日回前台不拉，
    // 只有跨天回前台才拉新（旧的 90 秒回前台拉新已去掉）。
    // 下拉刷新/换一批/错误卡重试走默认 useCache=false，手动绕过缓存。
    LaunchedEffect(cat) { loadFresh(keepOld = false, useCache = true) }
    RefreshOnResume(
        shouldRefresh = {
            loadedDate.isNotEmpty() && loadedDate != vm.store.todayKey()
        },
    ) { loadFresh(keepOld = true, useCache = true) }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            refreshing = true
            loadFresh(keepOld = true)
        },
        modifier = Modifier.fillMaxSize(),
    ) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌单广场") {
                GlassCircleButton(Icons.Outlined.Refresh, "换一批歌单") {
                    if (!refreshing) {
                        refreshing = true
                        loadFresh(keepOld = true)
                    }
                }
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SQUARE_CATS.forEachIndexed { i, label ->
                    val active = i == cat
                    Box(
                        Modifier.minTouchTarget()
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(if (active) c.selected else c.inset)
                            .flymeClickable(
                                label, role = androidx.compose.ui.semantics.Role.Tab,
                                selected = active,
                            ) { if (i != cat) cat = i }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, style = FlymeType.body,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) c.onInk else c.ink2)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            FlymeCard(Modifier.fillMaxWidth(), onClick = { vm.navigate(Screen.Migration) }) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(FlymeTokens.radiusTile)).background(c.inset),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.SwapHoriz, null, tint = c.ink) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("跨平台迁移", style = FlymeType.cardTitle, color = c.ink)
                        Text("把网易云歌单迁到其他音源", style = FlymeType.caption, color = c.ink2)
                    }
                    FlymeChevron()
                }
            }
            Spacer(Modifier.height(12.dp))
            if (stale && playlists.isNotEmpty()) {
                Row(
                    Modifier.padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.CloudOff, null, tint = c.ink3,
                        modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("网络不佳，显示上次的歌单", style = FlymeType.micro, color = c.ink3)
                }
            }
        }
        when {
            (loading || refreshing) && playlists.isEmpty() ->
                item { PlaylistGridSkeleton(label = "正在加载歌单…") }
            error != null && playlists.isEmpty() ->
                item { ErrorState("歌单没加载出来", error) { loadFresh(keepOld = false) } }
            playlists.isEmpty() -> item {
                EmptyState("这个分类还没有歌单", "换个分类逛逛，或下拉刷新试试。",
                    icon = Icons.Outlined.QueueMusic)
            }
            else -> {
                items(
                    playlists.chunked(gridColumns),
                    key = { row -> "square:" + row.joinToString(",") { it.id } },
                    contentType = { "playlist-row" },
                ) { row ->
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        row.forEach { p ->
                            Box(Modifier.weight(1f)) {
                                PlaylistCard(p, fill = true) { vm.navigate(Screen.PlaylistDetail(p)) }
                            }
                        }
                        repeat(gridColumns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                item {
                    Box(
                        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        when {
                            loadingMore -> Row(verticalAlignment = Alignment.CenterVertically) {
                                FlymeLoadingIndicator(
                                    Modifier.size(16.dp), color = c.ink2, strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("正在加载更多…", style = FlymeType.caption, color = c.ink2)
                            }
                            endReached -> Text(
                                "已经到底啦，下拉刷新换一批",
                                style = FlymeType.caption, color = c.ink3,
                            )
                            else -> SecondaryActionChip("加载更多") { loadMore() }
                        }
                    }
                }
            }
        }
    }
    }
}
@Composable
fun ChartsPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    var segment by remember { mutableIntStateOf(0) }
    var neteaseCharts by remember { mutableStateOf<List<PlaylistSummary>>(emptyList()) }
    var qqCharts by remember { mutableStateOf<List<PlaylistSummary>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    fun load() {
        loading = true; error = null
        scope.launch {
            try { neteaseCharts = vm.netease.toplists() }
            catch (e: Exception) { error = e.message }
            loading = false
        }
        scope.launch {
            try { qqCharts = ExtraSources.qqToplists() }
            catch (e: Exception) { /* QQ 榜单失败时段内提示 */ }
        }
    }
    LaunchedEffect(Unit) { load() }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "排行榜")
            SegmentedControl(listOf("网易云", "QQ 音乐"), segment) { segment = it }
            Spacer(Modifier.height(12.dp))
        }
        val list = if (segment == 0) neteaseCharts else qqCharts
        when {
            list.isEmpty() && error != null && segment == 0 ->
                item { ErrorState("榜单没加载出来", error) { load() } }
            list.isEmpty() && loading ->
                item { TrackSkeletonRows(rows = 5, label = "正在加载榜单…") }
            list.isEmpty() -> item {
                ErrorState("榜单没加载出来", "这个音源暂时没有返回榜单。") { load() }
            }
            else -> items(
                list, key = { "chart:${it.source}:${it.id}" },
                contentType = { "chart" },
            ) { p ->
                FlymeCard(Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    onClick = { vm.navigate(Screen.PlaylistDetail(p)) }) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CoverImage(p.coverUrl, p.name, 56, FlymeTokens.radiusCover.value.toInt())
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = FlymeType.cardTitle, color = c.ink)
                            Text(
                                if (p.description.isNotBlank()) p.description
                                else "播放 ${formatCount(p.playCount)}",
                                style = FlymeType.caption, color = c.ink2,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        FlymeChevron()
                    }
                }
            }
        }
    }
}

@Composable
fun HistoryPage(vm: AppViewModel) {
    val recents by vm.store.recents.collectAsState()
    val onMore = rememberTrackActionSheet(vm)
    val favorites by vm.store.favorites.collectAsState()
    val favoriteKeys = remember(favorites) { favorites.map { it.key }.toSet() }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "播放历史") {
                if (recents.isNotEmpty()) {
                    GlassCircleButton(Icons.Outlined.DeleteOutline, "清空") {
                        val snapshot = recents
                        vm.store.clearRecents()
                        vm.toastWithAction("播放历史已清空", "撤销") {
                            snapshot.asReversed().forEach { vm.store.addRecent(it) }
                        }
                    }
                }
            }
        }
        if (recents.isEmpty()) {
            item {
                EmptyState("还没有播放历史", "听过的歌会出现在这里。",
                    icon = Icons.Outlined.Schedule, action = "去发现",
                ) { vm.setTab(0) }
            }
        } else {
            item {
                PlayAllButton(recents.size) { vm.player.playQueue(recents, 0) }
                Spacer(Modifier.height(12.dp))
            }
            trackRows(
                tracks = recents, coverOf = { vm.coverOf(it) },
                isFavorite = { it.key in favoriteKeys }, keyPrefix = "history",
                onPlay = { i, track -> vm.player.playClicked(recents, track, i) },
                onToggleFavorite = { vm.store.toggleFavorite(it) },
                onMore = onMore,
            )
        }
    }
}

@Composable
fun FavoritesPage(vm: AppViewModel) {
    val favorites by vm.store.favorites.collectAsState()
    val onMore = rememberTrackActionSheet(vm)
    val favoriteKeys = remember(favorites) { favorites.map { it.key }.toSet() }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item { SubPageHeader(vm, "我的收藏") }
        if (favorites.isEmpty()) {
            item {
                EmptyState("还没有收藏", "点歌曲右边的爱心，喜欢的歌会出现在这里。",
                    icon = Icons.Outlined.FavoriteBorder, action = "去发现",
                ) { vm.setTab(0) }
            }
        } else {
            item {
                PlayAllButton(favorites.size) { vm.player.playQueue(favorites, 0) }
                Spacer(Modifier.height(12.dp))
            }
            trackRows(
                tracks = favorites, coverOf = { vm.coverOf(it) },
                isFavorite = { it.key in favoriteKeys }, keyPrefix = "favorites",
                onPlay = { i, track -> vm.player.playClicked(favorites, track, i) },
                onToggleFavorite = { vm.store.toggleFavorite(it) },
                onMore = onMore,
            )
        }
    }
}
