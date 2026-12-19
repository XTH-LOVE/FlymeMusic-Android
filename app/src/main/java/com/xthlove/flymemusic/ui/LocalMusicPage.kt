package com.xthlove.flymemusic.ui

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.data.LocalFolder
import com.xthlove.flymemusic.data.LocalImportFiles
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.formatDuration
import com.xthlove.flymemusic.data.parseLrc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.Charset

/**
 * 本地音乐（0.3.0 D 批补完）：
 * - 导入文件复制到 App 私有目录（filesDir/local-music/，内容
 *   哈希命名去重），曲库存 file:// 路径：不依赖 SAF 临时/持久
 *   授权，重启、原文件删除后仍能播。文件夹整夹优先持久授权
 *   引用原文件（验证真的拿到），拿不到才逐首复制兜底；
 *   文件夹可重扫/移除。
 * - 按全部/歌手/专辑分组（可折叠、整组播放），本地搜索，
 *   排序（名称/歌手/专辑/时长），批量选择（播放/队列/收藏/
 *   加入歌单/移除导入）。
 * - 内嵌歌词：ID3 USLT/SYLT、FLAC Vorbis LYRICS、MP4 ©lyr
 *   真解析（见 [LocalEmbeddedLyrics]），行内「词」徽标 +
 *   查看浮层；播放页歌词链接入点见报告（player 不在 D 批）。
 */
@Composable
fun LocalMusicPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val content = rememberContentStore()
    val localImports by content.localImports.collectAsState()
    val localFolders by content.localFolders.collectAsState()
    val lyricMarks by content.embeddedLyricMarks.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val favoriteKeys = remember(favorites) { favorites.map { it.key }.toSet() }

    var scanned by remember { mutableStateOf<List<Track>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var viewMode by remember { mutableStateOf("all") } // all/artist/album
    var sort by remember { mutableStateOf("name") }
    var collapsed by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var actionTrack by remember { mutableStateOf<Track?>(null) }
    var lyricTrack by remember { mutableStateOf<Track?>(null) }
    var hasPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(
                    context, Manifest.permission.READ_MEDIA_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
        )
    }

    fun scan() {
        scanning = true
        scope.launch {
            scanned = withContext(Dispatchers.IO) { scanMediaStore(context) }
            scanning = false
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        if (granted) scan() else vm.toastWithAction(
            "没有音频权限，可用导入方式添加", "去系统设置",
        ) { openAppSettings(context) }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                importing = "正在导入 ${uris.size} 个文件…"
                // 复制到 App 私有目录再入库：只存 SAF Uri 靠持久
                // 授权续命，不少来源不给授权，导入后重启就播不了
                var failed = 0
                var firstError = ""
                val imported = withContext(Dispatchers.IO) {
                    uris.mapNotNull { uri ->
                        try {
                            val name = displayName(context, uri)
                            val file = LocalImportFiles.copyToPrivate(
                                context, uri, "local-music", name,
                            )
                            readImported(
                                context, Uri.fromFile(file), name,
                            )
                        } catch (e: LocalImportFiles.ImportException) {
                            failed++
                            if (firstError.isBlank()) {
                                firstError = e.message ?: ""
                            }
                            null
                        }
                    }
                }
                val added = content.addLocalImports(imported)
                importing = null
                vm.toast(
                    when {
                        added > 0 && failed == 0 ->
                            "已导入 $added 首，已复制到 App 里，" +
                                "删原文件也能播"
                        added > 0 ->
                            "已导入 $added 首，$failed 个没导入：" +
                                firstError
                        failed > 0 -> "没导入成功：$firstError"
                        else -> "这些文件已经导入过了"
                    },
                )
            }
        }
    }
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) {
            scope.launch {
                importing = "正在扫描文件夹…"
                // 整夹优先引用原文件，但必须验证持久授权真的拿到；
                // 拿不到就逐首复制到私有目录，否则重启全播不了
                val persisted = withContext(Dispatchers.IO) {
                    LocalImportFiles.tryPersistRead(context, treeUri)
                }
                val name = withContext(Dispatchers.IO) {
                    folderDisplayName(context, treeUri)
                }
                content.addLocalFolder(
                    LocalFolder(treeUri.toString(), name)
                )
                val tracks = withContext(Dispatchers.IO) {
                    walkFolder(
                        context, treeUri,
                        copyToPrivate = !persisted,
                    )
                }
                val added = content.addLocalImports(tracks)
                importing = null
                vm.toast(
                    "文件夹「$name」扫到 ${tracks.size} 首，新增 $added 首" +
                        if (persisted) "" else "（已复制到 App 里）",
                )
            }
        }
    }

    LaunchedEffect(hasPermission) { if (hasPermission) scan() }

    fun requestScan() {
        if (hasPermission) {
            scan()
        } else if (Build.VERSION.SDK_INT >= 33) {
            scope.launch {
                if (vm.confirmSystemFirstUse(SystemGates.MEDIA_AUDIO)) {
                    permissionLauncher.launch(
                        Manifest.permission.READ_MEDIA_AUDIO)
                } else {
                    vm.toast(systemGateDeclinedText(SystemGates.MEDIA_AUDIO))
                }
            }
        }
    }
    fun requestImportFiles() {
        scope.launch {
            if (vm.confirmSystemFirstUse(SystemGates.STORAGE_FILES)) {
                importLauncher.launch(arrayOf("audio/*"))
            } else {
                vm.toast(systemGateDeclinedText(SystemGates.STORAGE_FILES))
            }
        }
    }
    fun requestImportFolder() {
        scope.launch {
            if (vm.confirmSystemFirstUse(SystemGates.STORAGE_FILES)) {
                folderLauncher.launch(null)
            } else {
                vm.toast(systemGateDeclinedText(SystemGates.STORAGE_FILES))
            }
        }
    }

    // 合并：SAF 导入 + MediaStore 扫描；同歌（名+歌手+时长秒）去重，
    // 导入的排前面（用户明确选的文件优先）
    val allTracks = remember(localImports, scanned) {
        val seen = mutableSetOf<String>()
        (localImports + scanned).filter { t ->
            val uriKey = t.localUri.ifBlank { t.key }
            val songKey = if (t.durationMs > 0) {
                "${t.name.lowercase()}|${t.artistText.lowercase()}|" +
                    "${t.durationMs / 1000}"
            } else {
                uriKey
            }
            seen.add(uriKey) && seen.add(songKey)
        }
    }
    val filtered = remember(allTracks, query, sort) {
        val q = query.trim().lowercase()
        val list = if (q.isBlank()) allTracks else allTracks.filter {
            it.name.lowercase().contains(q) ||
                it.artistText.lowercase().contains(q) ||
                it.album.lowercase().contains(q)
        }
        when (sort) {
            "artist" -> list.sortedWith(
                compareBy({ it.artistText.lowercase() },
                    { it.name.lowercase() }))
            "album" -> list.sortedWith(
                compareBy({ it.album.lowercase() },
                    { it.name.lowercase() }))
            "duration" -> list.sortedBy { it.durationMs }
            "longest" -> list.sortedByDescending { it.durationMs }
            else -> list.sortedBy { it.name.lowercase() }
        }
    }
    val groups: List<Pair<String, List<Track>>> = remember(filtered, viewMode) {
        when (viewMode) {
            "artist" -> filtered.groupBy {
                it.artists.firstOrNull()?.ifBlank { "未知歌手" } ?: "未知歌手"
            }.entries.sortedBy { it.key.lowercase() }
                .map { it.key to it.value }
            "album" -> filtered.groupBy {
                it.album.ifBlank { "未知专辑" }
            }.entries.sortedBy { it.key.lowercase() }
                .map { it.key to it.value }
            else -> listOf("" to filtered)
        }
    }
    val importedUris = remember(localImports) {
        localImports.map { it.localUri }.toSet()
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp, bottom = 190.dp,
        ),
    ) {
        item {
            SubPageHeader(vm, "本地音乐") {
                GlassCircleButton(Icons.Outlined.Refresh, "重新扫描") {
                    requestScan()
                }
            }
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.FolderOpen, "导入音频文件",
                    "选择 MP3/FLAC 等，会复制到 App 里，删原文件也能播",
                ) { requestImportFiles() }
                EntryRow(
                    Icons.Outlined.Folder, "导入文件夹",
                    "整夹导入并记住，之后可重扫新增歌曲",
                ) { requestImportFolder() }
                if (!hasPermission) {
                    EntryRow(
                        Icons.Outlined.LibraryMusic, "扫描设备音乐",
                        "需要音频读取权限",
                    ) { requestScan() }
                }
            }
            if (localFolders.isNotEmpty()) {
                SectionTitle("已导入文件夹")
                FlymeCard(Modifier.fillMaxWidth()) {
                    localFolders.forEach { folder ->
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(44.dp)
                                    .clip(RoundedCornerShape(
                                        FlymeTokens.radiusCover))
                                    .background(c.inset),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Outlined.Folder, null, tint = c.ink,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    folder.name, style = FlymeType.cardTitle,
                                    fontWeight = FontWeight.SemiBold,
                                    color = c.ink, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "点按重扫新增歌曲",
                                    style = FlymeType.caption,
                                    color = c.ink2,
                                )
                            }
                            Box(
                                Modifier.size(48.dp).flymeClickable(
                                    "重扫文件夹 ${folder.name}",
                                ) {
                                    scope.launch {
                                        importing = "正在重扫「${folder.name}」…"
                                        val tracks = withContext(
                                            Dispatchers.IO,
                                        ) {
                                            val treeUri = Uri.parse(folder.uri)
                                            walkFolder(
                                                context, treeUri,
                                                copyToPrivate =
                                                    !LocalImportFiles
                                                        .hasPersistedRead(
                                                            context, treeUri,
                                                        ),
                                            )
                                        }
                                        val added =
                                            content.addLocalImports(tracks)
                                        importing = null
                                        vm.toast(
                                            "扫到 ${tracks.size} 首，" +
                                                "新增 $added 首"
                                        )
                                    }
                                },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Outlined.Refresh, null, tint = c.ink2,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Box(
                                Modifier.size(48.dp).flymeClickable(
                                    "移除文件夹 ${folder.name}",
                                ) {
                                    val prefix = folder.uri
                                    val removed = localImports.filter {
                                        it.localUri.startsWith(prefix) ||
                                            folderOriginOf(it) == prefix
                                    }
                                    removed.forEach {
                                        content.removeLocalImport(it.localUri)
                                    }
                                    content.removeLocalFolder(folder.uri)
                                    releasePersistable(
                                        context, Uri.parse(folder.uri))
                                    vm.toast(
                                        "已移除文件夹「${folder.name}」" +
                                            if (removed.isNotEmpty()) {
                                                "及其中 ${removed.size} 首导入"
                                            } else {
                                                ""
                                            }
                                    )
                                },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Outlined.Close, null, tint = c.ink3,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            // 本地搜索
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
                            "搜索本地歌曲、歌手或专辑",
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
                            contentDescription = "搜索本地歌曲、歌手或专辑"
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
            SegmentedControl(
                listOf("全部", "按歌手", "按专辑"),
                listOf("all", "artist", "album").indexOf(viewMode),
            ) { i -> viewMode = listOf("all", "artist", "album")[i] }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    "name" to "名称", "artist" to "歌手", "album" to "专辑",
                    "duration" to "时长短→长", "longest" to "时长长→短",
                ).forEach { (key, label) ->
                    val active = sort == key
                    Box(
                        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(if (active) c.ink else c.surface)
                            .border(
                                0.5.dp, c.hairline,
                                RoundedCornerShape(FlymeTokens.radiusChip),
                            )
                            .flymeClickable(
                                "按${label}排序", role = Role.Tab,
                                selected = active,
                            ) { sort = key }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(
                            label, style = FlymeType.bodySmall,
                            fontWeight = if (active) FontWeight.SemiBold
                            else FontWeight.Normal,
                            color = if (active) c.onInk else c.ink2,
                        )
                    }
                }
                ManagePill(if (selecting) "退出批量" else "批量选择") {
                    selecting = !selecting
                    if (!selecting) selected = emptySet()
                }
            }
            if (importing != null) {
                Spacer(Modifier.height(12.dp))
                LoadingCard(importing!!)
            }
            if (selecting) {
                Spacer(Modifier.height(12.dp))
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "已选 ${selected.size} 首",
                            style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ManagePill("全选") {
                                selected = filtered.map { it.key }.toSet()
                            }
                            ManagePill("播放所选") {
                                val list = filtered.filter {
                                    it.key in selected
                                }
                                if (list.isNotEmpty()) {
                                    vm.player.playQueue(list, 0)
                                }
                            }
                            ManagePill("加入队列") {
                                val list = filtered.filter {
                                    it.key in selected
                                }
                                if (list.isNotEmpty()) {
                                    list.forEach { vm.player.addToQueue(it) }
                                    vm.toast("已加入队列 ${list.size} 首")
                                }
                            }
                            ManagePill("收藏所选") {
                                var n = 0
                                filtered.filter { it.key in selected }
                                    .forEach { t ->
                                        if (!vm.store.isFavorite(t)) {
                                            vm.store.toggleFavorite(t); n++
                                        }
                                    }
                                vm.toast("已收藏 $n 首")
                            }
                            ManagePill("移出导入", warn = true) {
                                val targets = filtered.filter {
                                    it.key in selected &&
                                        it.localUri in importedUris
                                }
                                targets.forEach {
                                    content.removeLocalImport(it.localUri)
                                }
                                selected = emptySet()
                                vm.toast(
                                    if (targets.isEmpty()) {
                                        "所选里没有可移除的导入歌曲" +
                                            "（扫描到的设备音乐请在文件管理器删除）"
                                    } else {
                                        "已移除 ${targets.size} 首导入"
                                    }
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        when {
            scanning && allTracks.isEmpty() -> item {
                TrackSkeletonRows(rows = 5, label = "正在扫描本地音乐…")
            }
            filtered.isEmpty() -> item {
                EmptyState(
                    if (query.isBlank()) "没有本地歌曲" else "没搜到",
                    if (query.isBlank()) {
                        "扫描设备音乐，或导入音频文件/文件夹。"
                    } else {
                        "本地没有匹配「$query」的歌曲。"
                    },
                    icon = Icons.Outlined.LibraryMusic,
                    action = if (query.isBlank()) "导入音频文件" else null,
                ) { requestImportFiles() }
            }
            else -> {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        PlayAllButton(filtered.size) {
                            vm.player.playQueue(filtered, 0)
                        }
                        Text(
                            "共 ${allTracks.size} 首" +
                                if (localImports.isNotEmpty()) {
                                    " · 导入 ${localImports.size} 首"
                                } else {
                                    ""
                                },
                            style = FlymeType.caption,
                            color = c.ink2,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                }
                groups.forEach { (groupName, groupTracks) ->
                    if (viewMode != "all") {
                        item(key = "group-$groupName") {
                            val isCollapsed = groupName in collapsed
                            Row(
                                Modifier.fillMaxWidth()
                                    .flymeClickable(
                                        "$groupName，${groupTracks.size} 首",
                                        selected = !isCollapsed,
                                    ) {
                                        collapsed = if (isCollapsed) {
                                            collapsed - groupName
                                        } else {
                                            collapsed + groupName
                                        }
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (viewMode == "artist") {
                                    CoverImage(
                                        groupTracks.firstOrNull()
                                            ?.coverUrl ?: "",
                                        groupName, 44, 999,
                                    )
                                    Spacer(Modifier.width(12.dp))
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        groupName, style = FlymeType.title,
                                        fontWeight = FontWeight.Bold,
                                        color = c.ink, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${groupTracks.size} 首",
                                        style = FlymeType.caption,
                                        color = c.ink2,
                                    )
                                }
                                Box(
                                    Modifier.size(48.dp).flymeClickable(
                                        "播放 $groupName 全部",
                                    ) {
                                        vm.player.playQueue(groupTracks, 0)
                                    },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Filled.PlayArrow, null,
                                        tint = c.ink,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                                Icon(
                                    if (isCollapsed) {
                                        Icons.Outlined.ExpandMore
                                    } else {
                                        Icons.Outlined.ExpandLess
                                    },
                                    null, tint = c.ink3,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                    if (viewMode == "all" || groupName !in collapsed) {
                        itemsIndexed(
                            groupTracks,
                            key = { i, t -> "local:$groupName:${t.key}:$i" },
                            contentType = { _, _ -> "track" },
                        ) { i, t ->
                            LocalTrackRow(
                                modifier = Modifier.animateItem(),
                                vm = vm, track = t,
                                isFavorite = t.key in favoriteKeys,
                                hasLyric = lyricMarks[t.key] == true,
                                selecting = selecting,
                                selected = t.key in selected,
                                onToggleSelect = {
                                    selected = if (t.key in selected) {
                                        selected - t.key
                                    } else {
                                        selected + t.key
                                    }
                                },
                                onPlay = {
                                    vm.player.playClicked(groupTracks, t, i)
                                },
                                onMore = { actionTrack = t },
                            )
                        }
                    }
                }
            }
        }
    }

    actionTrack?.let { t ->
        TrackQuickSheet(
            vm, t, onDismiss = { actionTrack = null },
        ) {
            EntryRow(
                Icons.Outlined.MenuBook, "内嵌歌词",
                if (lyricMarks[t.key] == true) {
                    "文件里有歌词，点按查看"
                } else {
                    "读取文件内嵌的 USLT/FLAC/MP4 歌词"
                },
            ) {
                actionTrack = null
                lyricTrack = t
            }
            if (t.localUri in importedUris) {
                EntryRow(
                    Icons.Outlined.DeleteOutline, "移除导入",
                    "只移除本应用的记录，不删文件",
                ) {
                    content.removeLocalImport(t.localUri)
                    actionTrack = null
                    vm.toast("已移除导入记录")
                }
            }
        }
    }
    lyricTrack?.let { t ->
        EmbeddedLyricSheet(vm, t) { lyricTrack = null }
    }
}

@Composable
private fun LocalTrackRow(
    modifier: Modifier = Modifier,
    vm: AppViewModel,
    track: Track,
    isFavorite: Boolean,
    hasLyric: Boolean,
    selecting: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onPlay: () -> Unit,
    onMore: () -> Unit,
) {
    val c = LocalFlyme.current
    FlymeCard(modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                Box(
                    Modifier.size(48.dp).flymeClickable(
                        if (selected) "取消选择《${track.name}》"
                        else "选择《${track.name}》",
                        selected = selected,
                    ) { onToggleSelect() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (selected) Icons.Outlined.CheckCircle
                        else Icons.Outlined.RadioButtonUnchecked,
                        null, tint = if (selected) c.ink else c.ink3,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Box(Modifier.weight(1f)) {
                TrackRow(
                    track = track, coverUrl = vm.coverOf(track),
                    isFavorite = isFavorite,
                    onClick = { if (selecting) onToggleSelect() else onPlay() },
                    onToggleFavorite = { vm.store.toggleFavorite(track) },
                    onMore = onMore,
                    longPressEnabled = !selecting,
                )
            }
            if (hasLyric) {
                Box(
                    Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                        .background(c.inset)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        "词", style = FlymeType.micro,
                        fontWeight = FontWeight.SemiBold, color = c.ink2,
                    )
                }
                Spacer(Modifier.width(6.dp))
            }
            if (track.durationMs > 0) {
                Text(
                    formatDuration(track.durationMs),
                    style = FlymeType.micro, color = c.ink3,
                )
                Spacer(Modifier.width(12.dp))
            }
        }
    }
}

@Composable
private fun EmbeddedLyricSheet(
    vm: AppViewModel,
    track: Track,
    onDismiss: () -> Unit,
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val content = rememberContentStore()
    var lines by remember(track.key) { mutableStateOf<List<LyricLine>?>(null) }
    LaunchedEffect(track.key) {
        val result = LocalEmbeddedLyrics.read(context, track)
        lines = result
        content.markEmbeddedLyric(track.key, result.isNotEmpty())
    }
    FullScreenSheet(onDismiss) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassCircleButton(Icons.Outlined.Close, "关闭") { onDismiss() }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        track.name, style = FlymeType.sheetTitle,
                        fontWeight = FontWeight.Bold, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "内嵌歌词 · ${track.artistText}",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                ManagePill("播放") {
                    vm.player.playQueue(listOf(track), 0)
                    onDismiss()
                }
            }
            val current = lines
            when {
                current == null -> Box(
                    Modifier.fillMaxSize().padding(16.dp),
                ) { LoadingCard("正在读取内嵌歌词…") }
                current.isEmpty() -> Box(
                    Modifier.fillMaxSize().padding(16.dp),
                ) {
                    EmptyState(
                        "文件里没有内嵌歌词",
                        "已检查 ID3 USLT/SYLT、FLAC Vorbis LYRICS 与 " +
                            "MP4 ©lyr。播放时仍会尝试在线匹配歌词。",
                        icon = Icons.Outlined.MenuBook,
                    )
                }
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 20.dp, end = 20.dp, top = 12.dp, bottom = 40.dp,
                    ),
                ) {
                    itemsIndexed(
                        current,
                        key = { i, line -> "lyric-$i-${line.timeMs}" },
                    ) { _, line ->
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(vertical = 5.dp),
                        ) {
                            if (line.timeMs > 0) {
                                Text(
                                    formatDuration(line.timeMs),
                                    style = FlymeType.micro,
                                    color = c.ink3,
                                    modifier = Modifier.width(52.dp),
                                )
                            }
                            Text(
                                line.text, style = FlymeType.bodyLarge,
                                color = c.ink, modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------- SAF / MediaStore 读取 ----------

private fun releasePersistable(context: Context, uri: Uri) {
    try {
        context.contentResolver.releasePersistableUriPermission(
            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
    } catch (e: Exception) { }
}

private fun displayName(context: Context, uri: Uri): String {
    try {
        context.contentResolver.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx)?.let { return it }
            }
        }
    } catch (e: Exception) { }
    return uri.lastPathSegment ?: "导入的歌曲"
}

private fun folderDisplayName(context: Context, treeUri: Uri): String {
    return try {
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        displayName(context, docUri).ifBlank { "导入文件夹" }
    } catch (e: Exception) {
        "导入文件夹"
    }
}

private val AUDIO_EXTS = setOf(
    "mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "ape", "wma",
)

/**
 * 递归扫 SAF 文件夹（深度/数量封顶，防超大目录卡死）。
 * [copyToPrivate] 为 true 时（持久授权没拿到）逐首复制到
 * 私有目录并在 extra 里记来源文件夹，移除文件夹时能认出来。
 */
private fun walkFolder(
    context: Context,
    treeUri: Uri,
    copyToPrivate: Boolean = false,
): List<Track> {
    val out = mutableListOf<Track>()
    val rootDocId = try {
        DocumentsContract.getTreeDocumentId(treeUri)
    } catch (e: Exception) {
        return emptyList()
    }
    // 栈：(docId, depth)
    val stack = ArrayDeque<Pair<String, Int>>()
    stack.addLast(rootDocId to 0)
    val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
    )
    while (stack.isNotEmpty() && out.size < 1000) {
        val (docId, depth) = stack.removeLast()
        val childrenUri = DocumentsContract
            .buildChildDocumentsUriUsingTree(treeUri, docId)
        try {
            context.contentResolver.query(
                childrenUri, projection, null, null, null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndexOrThrow(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndexOrThrow(
                    DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext() && out.size < 1000) {
                    val childId = cursor.getString(idIdx) ?: continue
                    val name = cursor.getString(nameIdx) ?: ""
                    val mime = cursor.getString(mimeIdx) ?: ""
                    when {
                        mime == DocumentsContract.Document.MIME_TYPE_DIR -> {
                            if (depth < 6) stack.addLast(childId to depth + 1)
                        }
                        mime.startsWith("audio/") ||
                            name.substringAfterLast('.', "")
                                .lowercase() in AUDIO_EXTS -> {
                            val docUri = DocumentsContract
                                .buildDocumentUriUsingTree(treeUri, childId)
                            if (copyToPrivate) {
                                runCatching {
                                    val file = LocalImportFiles
                                        .copyToPrivate(
                                            context, docUri,
                                            "local-music", name,
                                        )
                                    readImported(
                                        context, Uri.fromFile(file), name,
                                        originFolder = treeUri.toString(),
                                    )
                                }.getOrNull()?.let { out.add(it) }
                            } else {
                                readImported(context, docUri, name)
                                    ?.let { out.add(it) }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) { /* 单个目录读不到跳过 */ }
    }
    return out
}

private fun scanMediaStore(context: Context): List<Track> {
    val result = mutableListOf<Track>()
    val projection = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.ALBUM,
        MediaStore.Audio.Media.DURATION,
        MediaStore.Audio.Media.ALBUM_ID,
    )
    try {
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection,
            "${MediaStore.Audio.Media.IS_MUSIC} != 0",
            null,
            "${MediaStore.Audio.Media.TITLE} ASC",
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleIdx = cursor.getColumnIndexOrThrow(
                MediaStore.Audio.Media.TITLE)
            val artistIdx = cursor.getColumnIndexOrThrow(
                MediaStore.Audio.Media.ARTIST)
            val albumIdx = cursor.getColumnIndexOrThrow(
                MediaStore.Audio.Media.ALBUM)
            val durIdx = cursor.getColumnIndexOrThrow(
                MediaStore.Audio.Media.DURATION)
            val albumIdIdx = cursor.getColumnIndexOrThrow(
                MediaStore.Audio.Media.ALBUM_ID)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIdx)
                val uri = ContentUris.withAppendedId(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                val albumId = cursor.getLong(albumIdIdx)
                val cover = ContentUris.withAppendedId(
                    Uri.parse("content://media/external/audio/albumart"),
                    albumId,
                )
                result.add(
                    Track(
                        id = "local-$id",
                        name = cursor.getString(titleIdx) ?: "未知歌曲",
                        artists = listOf(
                            cursor.getString(artistIdx) ?: "未知歌手"),
                        album = cursor.getString(albumIdx) ?: "",
                        source = "local",
                        durationMs = cursor.getLong(durIdx),
                        coverUrl = cover.toString(),
                        localUri = uri.toString(),
                    )
                )
            }
        }
    } catch (e: Exception) { /* 无权限时返回空 */ }
    return result
}

private fun readImported(
    context: Context,
    uri: Uri,
    fallbackName: String = "",
    originFolder: String = "",
): Track? {
    val name = fallbackName.ifBlank { displayName(context, uri) }
    var title: String? = null
    var artist: String? = null
    var album: String? = null
    var duration = 0L
    var coverUrl = ""
    try {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            title = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_TITLE)
            artist = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_ARTIST)
            album = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_ALBUM)
            duration = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0
            // 内嵌封面落盘缓存（Coil 直接读 file://）
            val picture = retriever.embeddedPicture
            if (picture != null && picture.isNotEmpty()) {
                val dir = File(context.filesDir, "local-covers")
                    .apply { mkdirs() }
                val file = File(dir, "${uri.hashCode()}.jpg")
                if (!file.exists() || file.length() != picture.size.toLong()) {
                    file.writeBytes(picture)
                }
                coverUrl = Uri.fromFile(file).toString()
            }
        } finally {
            retriever.release()
        }
    } catch (e: Exception) { /* 元数据读不到用文件名兜底，仍可播放 */ }
    return Track(
        id = "import-${uri.hashCode()}",
        name = title?.ifBlank { null }
            ?: name.substringBeforeLast('.').ifBlank { "导入的歌曲" },
        artists = listOf(artist?.ifBlank { null } ?: "未知歌手"),
        album = album ?: "",
        source = "local",
        durationMs = duration,
        coverUrl = coverUrl,
        localUri = uri.toString(),
        extra = if (originFolder.isBlank()) {
            ""
        } else {
            org.json.JSONObject()
                .put("flymeFolder", originFolder).toString()
        },
    )
}

/** 复制入库的曲目来源文件夹 Uri（extra 标记），无标记返回空。 */
private fun folderOriginOf(track: Track): String =
    if (track.extra.isBlank()) {
        ""
    } else {
        runCatching {
            org.json.JSONObject(track.extra).optString("flymeFolder")
        }.getOrDefault("")
    }

// ---------- 内嵌歌词解析 ----------

/**
 * 本地文件内嵌歌词读取（播放页歌词链接入点）：
 * 支持 ID3v2 USLT（非同步）/ SYLT（同步）/ TXXX-LYRICS、
 * FLAC Vorbis Comment 的 LYRICS/UNSYNCEDLYRICS、
 * MP4/M4A ilst ©lyr。带时间戳的按 LRC 解析成逐行轴，
 * 纯文本逐行返回（timeMs=0 表示无时间轴）。
 * 读不到/无歌词返回空列表，绝不抛错。
 */
object LocalEmbeddedLyrics {

    suspend fun read(context: Context, track: Track): List<LyricLine> =
        withContext(Dispatchers.IO) {
            val text = readText(context, track.localUri)
                ?: return@withContext emptyList()
            parseEmbeddedText(text)
        }

    fun parseEmbeddedText(text: String): List<LyricLine> {
        val trimmed = text.trim().trim('\uFEFF')
        if (trimmed.isBlank()) return emptyList()
        if (Regex("""\[\d+:\d+(?:\.\d+)?]""").containsMatchIn(trimmed)) {
            val lines = parseLrc(trimmed)
            if (lines.isNotEmpty()) return lines
        }
        return trimmed.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .map { LyricLine(0, it) }
    }

    fun readText(context: Context, uriString: String): String? {
        if (uriString.isBlank()) return null
        val uri = try {
            Uri.parse(uriString)
        } catch (e: Exception) {
            return null
        }
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).channel.use { channel ->
                    readFromChannel(channel)
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun readFromChannel(channel: FileChannel): String? {
        val size = channel.size()
        if (size < 16) return null
        val head = readAt(channel, 0, 16)
        return when {
            head.size >= 3 && head[0] == 'I'.code.toByte() &&
                head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte() ->
                readId3(channel, size)
            head.size >= 4 && String(head, 0, 4, Charsets.US_ASCII) == "fLaC" ->
                readFlac(channel, size)
            head.size >= 8 &&
                String(head, 4, 4, Charsets.US_ASCII) == "ftyp" ->
                readMp4(channel, size)
            else -> null
        }
    }

    private fun readAt(
        channel: FileChannel, position: Long, length: Int,
    ): ByteArray {
        if (position < 0 || length <= 0) return ByteArray(0)
        val buffer = ByteBuffer.allocate(length)
        var read = 0
        while (read < length) {
            val n = channel.read(buffer, position + read)
            if (n <= 0) break
            read += n
        }
        return buffer.array().copyOf(read)
    }

    // ---- ID3v2 ----
    private fun readId3(channel: FileChannel, fileSize: Long): String? {
        val header = readAt(channel, 0, 10)
        if (header.size < 10) return null
        val major = header[3].toInt() and 0xFF
        val tagSize = synchsafe(header, 6)
        val total = minOf(10L + tagSize, fileSize, 24L * 1024 * 1024)
        val tag = readAt(channel, 10, (total - 10).toInt())
        var pos = 0
        var uslt: String? = null
        var sylt: String? = null
        while (pos + 10 <= tag.size) {
            val frameId = String(tag, pos, 4, Charsets.US_ASCII)
            if (frameId.all { it == '\u0000' }) break
            val frameSize = if (major >= 4) {
                synchsafe(tag, pos + 4)
            } else {
                u32be(tag, pos + 4).toInt()
            }
            if (frameSize <= 0 || pos + 10 + frameSize > tag.size + 10) break
            val bodyStart = pos + 10
            val bodyEnd = minOf(bodyStart + frameSize, tag.size)
            val body = tag.copyOfRange(bodyStart, bodyEnd)
            when (frameId) {
                "USLT" -> uslt = parseUslt(body) ?: uslt
                "SYLT" -> sylt = parseSylt(body) ?: sylt
                "TXXX" -> {
                    val parsed = parseTxxx(body)
                    if (parsed != null &&
                        parsed.first.uppercase() in setOf(
                            "LYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS",
                        )
                    ) {
                        uslt = parsed.second
                    }
                }
            }
            pos = bodyStart + frameSize
        }
        // 同步歌词优先（有时间轴）
        return sylt?.ifBlank { null } ?: uslt?.ifBlank { null }
    }

    private fun synchsafe(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return 0
        return ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)
    }

    private fun u32be(bytes: ByteArray, offset: Int): Long {
        if (offset + 4 > bytes.size) return 0
        return ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
    }

    private fun u32le(bytes: ByteArray, offset: Int): Long {
        if (offset + 4 > bytes.size) return 0
        return (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
    }

    /** 跳过编码字节后的空终止描述符，返回文本起始下标。 */
    private fun skipDescriptor(body: ByteArray, start: Int, encoding: Int): Int {
        var i = start
        if (encoding == 1 || encoding == 2) {
            while (i + 1 < body.size) {
                if (body[i] == 0.toByte() && body[i + 1] == 0.toByte()) {
                    return i + 2
                }
                i += 2
            }
            return body.size
        }
        while (i < body.size && body[i] != 0.toByte()) i++
        return minOf(i + 1, body.size)
    }

    private fun decodeId3Text(
        bytes: ByteArray, offset: Int, length: Int, encoding: Int,
    ): String {
        if (length <= 0 || offset >= bytes.size) return ""
        val slice = bytes.copyOfRange(
            offset, minOf(offset + length, bytes.size))
        val text = when (encoding) {
            1 -> String(slice, Charset.forName("UTF-16"))
            2 -> String(slice, Charset.forName("UTF-16BE"))
            3 -> String(slice, Charsets.UTF_8)
            else -> {
                // 编码 0 名义 ISO-8859-1，中文文件常实际是 GBK：
                // 两边都解，选 CJK 多且乱码少的一边
                val latin = String(slice, Charsets.ISO_8859_1)
                if (slice.none { it < 0 }) {
                    latin
                } else {
                    val gbk = try {
                        String(slice, Charset.forName("GBK"))
                    } catch (e: Exception) {
                        latin
                    }
                    fun score(s: String): Int =
                        s.count { it in '一'..'鿿' } * 2 -
                            s.count { it == '\uFFFD' } * 3
                    if (score(gbk) > score(latin)) gbk else latin
                }
            }
        }
        return text.trim('\u0000', '\uFEFF', ' ', '\n', '\r', '\t')
    }

    private fun parseUslt(body: ByteArray): String? {
        if (body.size < 5) return null
        val encoding = body[0].toInt() and 0xFF
        // 1 编码 + 3 语言 + 描述符 + 文本
        val start = skipDescriptor(body, 4, encoding)
        return decodeId3Text(body, start, body.size - start, encoding)
            .ifBlank { null }
    }

    private fun parseSylt(body: ByteArray): String? {
        if (body.size < 7) return null
        val encoding = body[0].toInt() and 0xFF
        // 1 编码 + 3 语言 + 1 时间格式 + 1 内容类型 + 描述符
        // 时间格式 2 = 毫秒；1 = MPEG 帧数（无法换算，放弃）
        if ((body[4].toInt() and 0xFF) != 2) return null
        var pos = skipDescriptor(body, 6, encoding)
        val sb = StringBuilder()
        while (pos < body.size) {
            val textEnd = skipDescriptor(body, pos, encoding)
            val terminator = if (encoding == 1 || encoding == 2) 2 else 1
            val text = decodeId3Text(
                body, pos, (textEnd - terminator - pos).coerceAtLeast(0),
                encoding,
            )
            if (textEnd + 4 > body.size) break
            val ms = u32be(body, textEnd)
            if (text.isNotBlank()) {
                sb.append("[%02d:%02d.%02d]".format(
                    ms / 60000, (ms % 60000) / 1000, (ms % 1000) / 10,
                )).append(text).append('\n')
            }
            pos = textEnd + 4
        }
        return sb.toString().ifBlank { null }
    }

    private fun parseTxxx(body: ByteArray): Pair<String, String>? {
        if (body.isEmpty()) return null
        val encoding = body[0].toInt() and 0xFF
        val valueStart = skipDescriptor(body, 1, encoding)
        val terminator = if (encoding == 1 || encoding == 2) 2 else 1
        val desc = decodeId3Text(
            body, 1, (valueStart - terminator - 1).coerceAtLeast(0), encoding)
        val value = decodeId3Text(
            body, valueStart, body.size - valueStart, encoding)
        if (desc.isBlank() || value.isBlank()) return null
        return desc to value
    }

    // ---- FLAC Vorbis Comment ----
    private fun readFlac(channel: FileChannel, fileSize: Long): String? {
        var pos = 4L
        while (pos + 4 <= fileSize) {
            val header = readAt(channel, pos, 4)
            if (header.size < 4) return null
            val last = (header[0].toInt() and 0x80) != 0
            val type = header[0].toInt() and 0x7F
            val length = ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or
                (header[3].toInt() and 0xFF)
            if (type == 4 && length in 1..(16 * 1024 * 1024)) {
                val block = readAt(channel, pos + 4, length)
                return parseVorbisComment(block)
            }
            pos += 4L + length
            if (last) break
        }
        return null
    }

    private fun parseVorbisComment(block: ByteArray): String? {
        var pos = 0
        val vendorLen = u32le(block, pos).toInt()
        pos += 4 + vendorLen
        if (pos + 4 > block.size) return null
        val count = u32le(block, pos).toInt()
        pos += 4
        var found: String? = null
        repeat(count.coerceIn(0, 512)) {
            if (pos + 4 > block.size) return found
            val len = u32le(block, pos).toInt()
            pos += 4
            if (len < 0 || pos + len > block.size) return found
            val entry = String(block, pos, len, Charsets.UTF_8)
            pos += len
            val eq = entry.indexOf('=')
            if (eq > 0) {
                val key = entry.substring(0, eq).uppercase()
                if (key in setOf(
                        "LYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS",
                        "SYNCEDLYRICS",
                    )
                ) {
                    val value = entry.substring(eq + 1).trim()
                    if (value.isNotBlank()) found = value
                }
            }
        }
        return found
    }

    // ---- MP4/M4A ilst ©lyr ----
    private fun readMp4(channel: FileChannel, fileSize: Long): String? {
        val moov = findBox(channel, 0, fileSize, "moov") ?: return null
        val udta = findBox(channel, moov.first, moov.second, "udta")
            ?: return null
        val meta = findBox(channel, udta.first, udta.second, "meta")
            ?: return null
        // meta 带 4 字节 version/flags，子盒从 +4 开始
        val ilst = findBox(channel, meta.first + 4, meta.second, "ilst")
            ?: return null
        // ©lyr 在 Latin-1 里是 0xA9 'l' 'y' 'r'
        val lyr = findBoxBytes(
            channel, ilst.first, ilst.second,
            byteArrayOf(0xA9.toByte(), 'l'.code.toByte(),
                'y'.code.toByte(), 'r'.code.toByte()),
        ) ?: return null
        val data = findBox(channel, lyr.first, lyr.second, "data")
            ?: return null
        // data: 4 字节类型标志 + 4 字节 locale + UTF-8 文本
        val textStart = data.first + 8
        val textLen = (data.second - textStart).toInt()
        if (textLen <= 0 || textLen > 4 * 1024 * 1024) return null
        val bytes = readAt(channel, textStart, textLen)
        return String(bytes, Charsets.UTF_8).trim().ifBlank { null }
    }

    /** 在 [start, end) 内找子盒，返回 (内容起始, 内容结束)。 */
    private fun findBox(
        channel: FileChannel, start: Long, end: Long, type: String,
    ): Pair<Long, Long>? = findBoxBytes(
        channel, start, end, type.toByteArray(Charsets.US_ASCII))

    private fun findBoxBytes(
        channel: FileChannel, start: Long, end: Long, type: ByteArray,
    ): Pair<Long, Long>? {
        var pos = start
        while (pos + 8 <= end) {
            val header = readAt(channel, pos, 16)
            if (header.size < 8) return null
            var boxSize = u32be(header, 0)
            var headerSize = 8L
            when (boxSize) {
                1L -> { // 64 位扩展大小
                    if (header.size < 16) return null
                    boxSize = (u32be(header, 8) shl 32) or u32be(header, 12)
                    headerSize = 16
                }
                0L -> boxSize = end - pos // 延伸到文件尾
            }
            if (boxSize < headerSize) return null
            val boxEnd = minOf(pos + boxSize, end)
            val typeBytes = header.copyOfRange(4, 8)
            if (typeBytes.contentEquals(type)) {
                return (pos + headerSize) to boxEnd
            }
            pos += boxSize
        }
        return null
    }
}
