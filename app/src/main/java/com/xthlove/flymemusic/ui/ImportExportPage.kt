package com.xthlove.flymemusic.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.PlaylistIO
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 歌单导入导出与备份恢复页：
 * - 粘贴网易云/QQ/酷狗/酷我歌单分享链接（或整段分享文案），
 *   或选平台输纯歌单 ID，导入为本地歌单
 * - 从文件导入 JSON / M3U / CSV 歌单（SAF），逐首匹配并出
 *   匹配报告（成功数 + 未匹配清单，可导出 txt）
 * - 本地歌单/收藏导出 JSON / M3U / CSV（SAF 保存）
 * - 整机备份导出/恢复 JSON（收藏/歌单/历史/设置/关注）
 */
@Composable
fun ImportExportPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val content = rememberContentStore()
    val scope = rememberCoroutineScope()
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    val favorites by vm.store.favorites.collectAsState()

    var linkText by remember { mutableStateOf("") }
    var linkSource by remember { mutableStateOf("netease") }
    var busy by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<PlaylistIO.MatchReport?>(null) }
    // 待保存的文件内容（SAF 回调时写入）
    var pendingContent by remember { mutableStateOf("") }
    var pendingLabel by remember { mutableStateOf("") }

    fun writeTo(uri: android.net.Uri?) {
        if (uri == null) return
        try {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(pendingContent.toByteArray(Charsets.UTF_8))
            }
            vm.toast("$pendingLabel 已保存")
        } catch (e: Exception) {
            vm.toast("保存失败：${e.message ?: "无法写入文件"}")
        }
    }
    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { writeTo(it) }
    val exportM3uLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/x-mpegurl"),
    ) { writeTo(it) }
    val exportCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { writeTo(it) }
    val exportTxtLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { writeTo(it) }

    fun exportPlaylist(name: String, tracks: List<Track>, format: String) {
        if (tracks.isEmpty()) {
            vm.toast("这个歌单是空的，没有可导出的歌曲")
            return
        }
        val safeName = name.replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "歌单" }
        pendingLabel = "歌单「$name」"
        vm.launchAfterSystemConfirm(scope, SystemGates.STORAGE_FILES) {
            when (format) {
                "m3u" -> {
                    pendingContent = PlaylistIO.playlistToM3u(name, tracks)
                    exportM3uLauncher.launch("$safeName.m3u")
                }
                "csv" -> {
                    pendingContent = PlaylistIO.playlistToCsv(tracks)
                    exportCsvLauncher.launch("$safeName.csv")
                }
                else -> {
                    pendingContent = PlaylistIO.playlistToJson(name, tracks)
                    exportJsonLauncher.launch("$safeName.json")
                }
            }
        }
    }

    // 从文件导入歌单（JSON / M3U 自动识别）
    val importPlaylistLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                busy = "正在读取文件…"
                try {
                    val text = context.contentResolver.openInputStream(uri)
                        ?.use {
                            com.xthlove.flymemusic.data.BoundedIo
                                .readTextCapped(it, 16 * 1024 * 1024)
                        }
                        ?: throw IllegalStateException("读不到文件内容")
                    val trimmed = text.trimStart()
                    if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                        val parsed = PlaylistIO.parsePlaylistJson(text)
                            ?: throw IllegalStateException("JSON 里没有可识别的曲目")
                        val p = PlaylistIO.addPlaylistToStore(vm.store, parsed.first, parsed.second)
                        report = PlaylistIO.MatchReport(
                            p.name, parsed.second.size, p.tracks.size, emptyList(),
                            "JSON 内嵌曲目信息直接恢复，无需搜索匹配。",
                        )
                        vm.toast("已导入歌单「${p.name}」，${p.tracks.size} 首")
                    } else if (looksLikeCsv(text)) {
                        val entries = PlaylistIO.parseCsv(text)
                        if (entries.isEmpty()) throw IllegalStateException("CSV 里没有可识别的曲目行")
                        val tracks = mutableListOf<Track>()
                        val unmatched = mutableListOf<String>()
                        for ((index, entry) in entries.withIndex()) {
                            when {
                                entry.source.isNotBlank() && entry.id.isNotBlank() ->
                                    tracks.add(
                                        Track(
                                            id = entry.id, name = entry.name,
                                            artists = listOf(entry.artist)
                                                .filter { it.isNotBlank() },
                                            album = entry.album, source = entry.source,
                                            urlId = entry.id, lyricId = entry.id,
                                            durationMs = if (entry.durationSec > 0)
                                                entry.durationSec * 1000 else 0,
                                        )
                                    )
                                entry.url.startsWith("http") -> tracks.add(
                                    Track(
                                        id = entry.url.hashCode().toString(),
                                        name = entry.name,
                                        artists = listOf(entry.artist)
                                            .filter { it.isNotBlank() },
                                        album = entry.album, source = "local",
                                        durationMs = if (entry.durationSec > 0)
                                            entry.durationSec * 1000 else 0,
                                        localUri = entry.url,
                                    )
                                )
                                else -> {
                                    if (index >= 100) {
                                        unmatched.add("《${entry.name}》${entry.artist}：超过单次匹配上限 100 首，未匹配")
                                        continue
                                    }
                                    busy = "正在匹配歌曲 ${index + 1}/${entries.size}…"
                                    val hit = searchMatch(vm, entry.name, entry.artist)
                                    if (hit != null) tracks.add(hit)
                                    else unmatched.add("《${entry.name}》${entry.artist}：没搜到足够相似的版本")
                                }
                            }
                        }
                        if (tracks.isEmpty()) {
                            report = PlaylistIO.MatchReport(
                                "CSV 导入", entries.size, 0, unmatched,
                            )
                            throw IllegalStateException("没有匹配到可播放的歌曲，详见下方匹配报告")
                        }
                        val p = PlaylistIO.addPlaylistToStore(vm.store, "CSV 导入的歌单", tracks)
                        report = PlaylistIO.MatchReport(
                            p.name, entries.size, p.tracks.size, unmatched,
                        )
                        vm.toast(
                            "已导入歌单「${p.name}」，${p.tracks.size} 首" +
                                if (unmatched.isNotEmpty()) "，${unmatched.size} 首未匹配见报告" else ""
                        )
                    } else {
                        val (name, entries) = PlaylistIO.parseM3u(text)
                        if (entries.isEmpty()) throw IllegalStateException("M3U 里没有条目")
                        val tracks = mutableListOf<Track>()
                        val unmatched = mutableListOf<String>()
                        for ((index, entry) in entries.withIndex()) {
                            when {
                                entry.embedded != null -> tracks.add(entry.embedded)
                                entry.url.startsWith("http") -> tracks.add(
                                    Track(
                                        id = entry.url.hashCode().toString(),
                                        name = entry.name,
                                        artists = listOf(entry.artist)
                                            .filter { it.isNotBlank() },
                                        album = "", source = "local",
                                        durationMs = if (entry.durationSec > 0)
                                            entry.durationSec * 1000 else 0,
                                        localUri = entry.url,
                                    )
                                )
                                else -> {
                                    if (index >= 100) {
                                        unmatched.add("《${entry.name}》${entry.artist}：超过单次匹配上限 100 首，未匹配")
                                        continue
                                    }
                                    busy = "正在匹配歌曲 ${index + 1}/${entries.size}…"
                                    val hit = searchMatch(vm, entry.name, entry.artist)
                                    if (hit != null) tracks.add(hit)
                                    else unmatched.add("《${entry.name}》${entry.artist}：没搜到足够相似的版本")
                                }
                            }
                        }
                        if (tracks.isEmpty()) {
                            report = PlaylistIO.MatchReport(
                                name, entries.size, 0, unmatched,
                            )
                            throw IllegalStateException("没有匹配到可播放的歌曲，详见下方匹配报告")
                        }
                        val p = PlaylistIO.addPlaylistToStore(vm.store, name, tracks)
                        report = PlaylistIO.MatchReport(
                            p.name, entries.size, p.tracks.size, unmatched,
                        )
                        vm.toast(
                            "已导入歌单「${p.name}」，${p.tracks.size} 首" +
                                if (unmatched.isNotEmpty()) "，${unmatched.size} 首未匹配见报告" else ""
                        )
                    }
                } catch (e: Exception) {
                    vm.toast("导入失败：${e.message ?: "文件格式不对"}")
                }
                busy = null
            }
        }
    }

    // 备份恢复
    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    // 读文件 + 校验恢复都在 IO 线程，不卡主线程
                    val result = withContext(Dispatchers.IO) {
                        val text = context.contentResolver.openInputStream(uri)
                            ?.use {
                                com.xthlove.flymemusic.data.BoundedIo
                                    .readTextCapped(
                                        it,
                                        com.xthlove.flymemusic.data
                                            .BoundedIo.MAX_BACKUP_CHARS,
                                    )
                            }
                            ?: throw IllegalStateException("读不到文件内容")
                        PlaylistIO.restoreBackup(vm.store, content, text)
                    }
                    vm.toast(result)
                } catch (e: Exception) {
                    vm.toast("恢复失败：${e.message ?: "文件格式不对"}")
                }
            }
        }
    }

    fun importFromLink() {
        val text = linkText.trim()
        if (text.isBlank() || busy != null) return
        scope.launch {
            busy = "正在解析链接…"
            try {
                // 纯数字按所选平台当歌单 ID；否则按链接解析（自动认平台）
                val link = PlaylistIO.linkFromId(linkSource, text)
                    ?: PlaylistIO.parseLink(text)
                    ?: throw IllegalStateException(
                        "没认出这是歌单链接，请粘贴网易云/QQ/酷狗/酷我的歌单分享链接，" +
                            "或选好平台后只输入歌单 ID")
                busy = "正在拉取歌单曲目…"
                val (name, tracks) = PlaylistIO.fetchLinkedPlaylist(link)
                if (tracks.isEmpty()) throw IllegalStateException("这个歌单里没有歌曲或已设为私密")
                val p = PlaylistIO.addPlaylistToStore(vm.store, name, tracks)
                report = PlaylistIO.MatchReport(
                    p.name, tracks.size, p.tracks.size, emptyList(),
                    "来源：${PlaylistIO.LINK_SOURCES.firstOrNull { it.first == link.source }?.second ?: link.source}" +
                        "歌单 ${link.id}，曲目带原平台信息直接导入。",
                )
                linkText = ""
                vm.toast("已导入歌单「${p.name}」，${p.tracks.size} 首")
            } catch (e: Exception) {
                vm.toast("导入失败：${e.message ?: "网络异常"}")
            }
            busy = null
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌单导入导出")
            if (busy != null) {
                LoadingCard(busy!!)
                Spacer(Modifier.height(12.dp))
            }
        }

        item { SectionTitle("链接导入") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "粘贴网易云 / QQ / 酷狗 / 酷我歌单分享链接（整段分享文案也可以）；" +
                            "只输歌单 ID 时先选平台。咪咕/汽水等无公开歌单接口，可用 CSV/M3U 中转。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(12.dp))
                    SceneChips(
                        PlaylistIO.LINK_SOURCES.map { it.second },
                        PlaylistIO.LINK_SOURCES.indexOfFirst { it.first == linkSource }
                            .coerceAtLeast(0),
                    ) { linkSource = PlaylistIO.LINK_SOURCES[it].first }
                    Spacer(Modifier.height(12.dp))
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(FlymeTokens.radiusInner))
                            .background(c.inset).padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        if (linkText.isEmpty()) {
                            Text(
                                "歌单链接，或纯歌单 ID",
                                style = FlymeType.caption, color = c.ink3,
                            )
                        }
                        BasicTextField(
                            value = linkText,
                            onValueChange = { linkText = it },
                            textStyle = FlymeType.caption.copy(color = c.ink),
                            cursorBrush = SolidColor(c.ink),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    InkPillButton(if (busy != null) "导入中…" else "导入歌单") { importFromLink() }
                }
            }
        }

        report?.let { r ->
            item { SectionTitle("匹配报告") }
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "「${r.title}」共 ${r.total} 首，成功 ${r.matched} 首，" +
                                "未匹配 ${r.unmatched.size} 首",
                            style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                            modifier = Modifier.a11yLiveRegion(
                                "匹配报告：共 ${r.total} 首，成功 ${r.matched} 首，" +
                                    "未匹配 ${r.unmatched.size} 首",
                            ),
                        )
                        if (r.note.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(r.note, style = FlymeType.caption, color = c.ink2)
                        }
                        if (r.unmatched.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "未匹配清单", style = FlymeType.bodySmall,
                                fontWeight = FontWeight.SemiBold, color = c.warn,
                            )
                            Spacer(Modifier.height(6.dp))
                            r.unmatched.take(50).forEach { line ->
                                Text(
                                    "· $line", style = FlymeType.caption, color = c.ink2,
                                )
                            }
                            if (r.unmatched.size > 50) {
                                Text(
                                    "…其余 ${r.unmatched.size - 50} 首见导出报告",
                                    style = FlymeType.caption, color = c.ink3,
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        InkPillButton("导出匹配报告") {
                            vm.launchAfterSystemConfirm(scope, SystemGates.STORAGE_FILES) {
                                pendingLabel = "匹配报告"
                                pendingContent = r.toText()
                                exportTxtLauncher.launch("flyme-match-report.txt")
                            }
                        }
                    }
                }
            }
        }

        item { SectionTitle("文件导入") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.FolderOpen, "导入歌单文件",
                    "JSON / M3U，M3U 只有歌名时会自动搜索匹配",
                ) {
                    vm.launchAfterSystemConfirm(scope, SystemGates.STORAGE_FILES) {
                        importPlaylistLauncher.launch(arrayOf("*/*"))
                    }
                }
            }
        }

        item { SectionTitle("导出歌单") }
        if (userPlaylists.isEmpty() && favorites.isEmpty()) {
            item { EmptyCard("还没有可导出的歌单", "先新建歌单或收藏几首歌。") }
        } else {
            if (favorites.isNotEmpty()) {
                item {
                    ExportRow(
                        name = "我的收藏", count = favorites.size,
                        onJson = { exportPlaylist("我的收藏", favorites, "json") },
                        onM3u = { exportPlaylist("我的收藏", favorites, "m3u") },
                        onCsv = { exportPlaylist("我的收藏", favorites, "csv") },
                    )
                }
            }
            items(userPlaylists) { p ->
                ExportRow(
                    name = p.name, count = p.tracks.size,
                    onJson = { exportPlaylist(p.name, p.tracks, "json") },
                    onM3u = { exportPlaylist(p.name, p.tracks, "m3u") },
                    onCsv = { exportPlaylist(p.name, p.tracks, "csv") },
                )
            }
        }

        item { SectionTitle("备份与恢复") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.Upload, "导出备份",
                    "收藏、歌单、历史、设置与关注歌手（不含服务器令牌）",
                ) {
                    vm.launchAfterSystemConfirm(scope, SystemGates.STORAGE_FILES) {
                        pendingLabel = "备份"
                        pendingContent = PlaylistIO.buildBackup(vm.store, content)
                        exportJsonLauncher.launch("flyme-music-backup.json")
                    }
                }
                EntryRow(
                    Icons.Outlined.Download, "恢复备份",
                    "从备份 JSON 恢复，会覆盖当前数据",
                ) {
                    vm.launchAfterSystemConfirm(scope, SystemGates.STORAGE_FILES) {
                        importBackupLauncher.launch(
                            arrayOf("application/json", "text/plain", "*/*"))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "M3U 导出内嵌了曲目音源信息，用本 App 导入可无损恢复；" +
                    "CSV 带歌名/歌手/专辑/平台 id，表格软件可直接打开编辑后再导入。",
                style = FlymeType.micro, color = c.ink3,
            )
        }
    }
}

@Composable
private fun ExportRow(
    name: String, count: Int,
    onJson: () -> Unit, onM3u: () -> Unit, onCsv: () -> Unit,
) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(FlymeTokens.radiusCover)).background(c.inset),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.QueueMusic, null, tint = c.ink, modifier = Modifier.size(22.dp)) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("$count 首", style = FlymeType.caption, color = c.ink2)
            }
            Box(
                Modifier.minTouchTarget()
                    .flymeClickable("导出 $name 为 JSON") { onJson() }
                    .clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.inset)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text("JSON", style = FlymeType.caption,
                    fontWeight = FontWeight.SemiBold, color = c.ink)
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.minTouchTarget()
                    .flymeClickable("导出 $name 为 M3U") { onM3u() }
                    .clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.inset)
                    .border(0.5.dp, c.hairline, RoundedCornerShape(FlymeTokens.radiusChip))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text("M3U", style = FlymeType.caption,
                    fontWeight = FontWeight.SemiBold, color = c.ink)
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.minTouchTarget()
                    .flymeClickable("导出 $name 为 CSV") { onCsv() }
                    .clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.inset)
                    .border(0.5.dp, c.hairline, RoundedCornerShape(FlymeTokens.radiusChip))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text("CSV", style = FlymeType.caption,
                    fontWeight = FontWeight.SemiBold, color = c.ink)
            }
        }
    }
}

/** 是否像 CSV：首行含逗号且不是 M3U（#EXTM3U 开头）/JSON。 */
private fun looksLikeCsv(text: String): Boolean {
    val first = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return false
    if (first.startsWith("#")) return false
    return first.contains(',')
}

/**
 * 只有歌名/歌手条目的搜索匹配：网易云优先、QQ 兜底，
 * 用迁移页同一套相似度打分，低于 55 分视为未匹配（不硬凑）。
 */
private suspend fun searchMatch(
    vm: AppViewModel, name: String, artist: String,
): Track? {
    val src = Track(
        id = "", name = name,
        artists = listOf(artist).filter { it.isNotBlank() },
        album = "", source = "local",
    )
    var best: Pair<Track, Int>? = null
    for (source in listOf("netease", "qq")) {
        try {
            val cands = vm.gd.search(source, "$name $artist".trim(), 1, 5)
            for (cand in cands) {
                val s = scoreMatch(src, cand)
                if (best == null || s > best!!.second) best = cand to s
            }
            if ((best?.second ?: 0) >= 75) break
        } catch (e: Exception) { /* 单音源失败换下一个 */ }
    }
    return best?.takeIf { it.second >= 55 }?.first
}
