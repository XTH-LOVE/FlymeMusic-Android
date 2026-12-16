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
import kotlinx.coroutines.launch

/**
 * 歌单导入导出与备份恢复页：
 * - 粘贴网易云/QQ 歌单分享链接（或整段分享文案）导入为本地歌单
 * - 从文件导入 JSON / M3U 歌单（SAF）
 * - 本地歌单/收藏导出 JSON / M3U（SAF 保存）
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
    var busy by remember { mutableStateOf<String?>(null) }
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

    fun exportPlaylist(name: String, tracks: List<Track>, asM3u: Boolean) {
        if (tracks.isEmpty()) {
            vm.toast("这个歌单是空的，没有可导出的歌曲")
            return
        }
        val safeName = name.replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "歌单" }
        pendingLabel = "歌单「$name」"
        vm.launchAfterSystemConfirm(scope, SystemGates.STORAGE_FILES) {
            if (asM3u) {
                pendingContent = PlaylistIO.playlistToM3u(name, tracks)
                exportM3uLauncher.launch("$safeName.m3u")
            } else {
                pendingContent = PlaylistIO.playlistToJson(name, tracks)
                exportJsonLauncher.launch("$safeName.json")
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
                        ?.bufferedReader(Charsets.UTF_8)?.readText()
                        ?: throw IllegalStateException("读不到文件内容")
                    val trimmed = text.trimStart()
                    if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                        val parsed = PlaylistIO.parsePlaylistJson(text)
                            ?: throw IllegalStateException("JSON 里没有可识别的曲目")
                        val p = PlaylistIO.addPlaylistToStore(vm.store, parsed.first, parsed.second)
                        vm.toast("已导入歌单「${p.name}」，${p.tracks.size} 首")
                    } else {
                        val (name, entries) = PlaylistIO.parseM3u(text)
                        if (entries.isEmpty()) throw IllegalStateException("M3U 里没有条目")
                        val tracks = mutableListOf<Track>()
                        var unmatched = 0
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
                                    // 只有歌名歌手的条目：逐首搜索匹配（上限 100 首）
                                    if (tracks.size + unmatched >= 100) {
                                        unmatched++
                                        continue
                                    }
                                    busy = "正在匹配歌曲 ${index + 1}/${entries.size}…"
                                    val hit = try {
                                        vm.gd.search(
                                            "netease",
                                            "${entry.name} ${entry.artist}".trim(),
                                        ).firstOrNull()
                                    } catch (e: Exception) { null }
                                    if (hit != null) tracks.add(hit) else unmatched++
                                }
                            }
                        }
                        if (tracks.isEmpty()) {
                            throw IllegalStateException("没有匹配到可播放的歌曲")
                        }
                        val p = PlaylistIO.addPlaylistToStore(vm.store, name, tracks)
                        vm.toast(
                            "已导入歌单「${p.name}」，${p.tracks.size} 首" +
                                if (unmatched > 0) "，$unmatched 首没匹配到已跳过" else ""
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
            try {
                val text = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)?.readText()
                    ?: throw IllegalStateException("读不到文件内容")
                vm.toast(PlaylistIO.restoreBackup(vm.store, content, text))
            } catch (e: Exception) {
                vm.toast("恢复失败：${e.message ?: "文件格式不对"}")
            }
        }
    }

    fun importFromLink() {
        val text = linkText.trim()
        if (text.isBlank() || busy != null) return
        scope.launch {
            busy = "正在解析链接…"
            try {
                val link = PlaylistIO.parseLink(text)
                    ?: throw IllegalStateException(
                        "没认出这是歌单链接，请粘贴网易云或 QQ 音乐的歌单分享链接")
                busy = "正在拉取歌单曲目…"
                val (name, tracks) = PlaylistIO.fetchLinkedPlaylist(link)
                if (tracks.isEmpty()) throw IllegalStateException("这个歌单里没有歌曲或已设为私密")
                val p = PlaylistIO.addPlaylistToStore(vm.store, name, tracks)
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
                        "粘贴网易云 / QQ 音乐歌单分享链接（整段分享文案也可以），导入为本地歌单。",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                    Spacer(Modifier.height(12.dp))
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .background(c.inset).padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        if (linkText.isEmpty()) {
                            Text(
                                "https://music.163.com/playlist?id=…",
                                fontSize = 14.sp, lineHeight = 18.sp, color = c.ink3,
                            )
                        }
                        BasicTextField(
                            value = linkText,
                            onValueChange = { linkText = it },
                            textStyle = TextStyle(fontSize = 14.sp, color = c.ink),
                            cursorBrush = SolidColor(c.ink),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    InkPillButton(if (busy != null) "导入中…" else "导入歌单") { importFromLink() }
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
                        onJson = { exportPlaylist("我的收藏", favorites, asM3u = false) },
                        onM3u = { exportPlaylist("我的收藏", favorites, asM3u = true) },
                    )
                }
            }
            items(userPlaylists) { p ->
                ExportRow(
                    name = p.name, count = p.tracks.size,
                    onJson = { exportPlaylist(p.name, p.tracks, asM3u = false) },
                    onM3u = { exportPlaylist(p.name, p.tracks, asM3u = true) },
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
                    "给其他播放器读到的是歌名、歌手与参考链接。",
                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
            )
        }
    }
}

@Composable
private fun ExportRow(name: String, count: Int, onJson: () -> Unit, onM3u: () -> Unit) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(c.inset),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.QueueMusic, null, tint = c.ink, modifier = Modifier.size(22.dp)) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, fontSize = 16.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("$count 首", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
            }
            Box(
                Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
                    .clickable { onJson() }.padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text("JSON", fontSize = 13.sp, lineHeight = 17.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink)
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
                    .border(0.5.dp, c.hairline, RoundedCornerShape(999.dp))
                    .clickable { onM3u() }.padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text("M3U", fontSize = 13.sp, lineHeight = 17.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink)
            }
        }
    }
}
