package com.xthlove.flymemusic.ui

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.FollowedArtist
import com.xthlove.flymemusic.data.SceneArtistAlerts
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 15. 歌手动态提醒页：关注名单（复用 ContentStore）、检查频率、
 * 本地通知开关、立即检查、最新专辑歌曲一键播放。
 * 检查与通知逻辑见 data/SceneArtistAlerts.kt；巡演无数据源，只做新歌。
 */
@Composable
fun SceneArtistAlertsPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val content = rememberContentStore()
    val follows by content.follows.collectAsState()
    val scope = rememberCoroutineScope()

    var freqHours by remember {
        mutableIntStateOf(SceneArtistAlerts.freqHours(vm.store))
    }
    var notifyOn by remember {
        mutableStateOf(SceneArtistAlerts.notifyEnabled(vm.store))
    }
    var checking by remember { mutableStateOf(false) }
    var lastRunAt by remember {
        mutableStateOf(SceneArtistAlerts.lastRunAt(vm.store))
    }
    // 展开看最新专辑歌曲的歌手 id → 曲目（null=加载中）
    var expandedId by remember { mutableStateOf<String?>(null) }
    var albumTracks by remember { mutableStateOf<List<Track>?>(null) }
    var albumError by remember { mutableStateOf<String?>(null) }

    fun runCheck(manual: Boolean) {
        if (checking || follows.isEmpty()) return
        checking = true
        scope.launch {
            val result = SceneArtistAlerts.checkAll(context, vm.store, content)
            checking = false
            lastRunAt = SceneArtistAlerts.lastRunAt(vm.store)
            if (manual || result.newlyUpdated.isNotEmpty()) {
                vm.toast(
                    when {
                        result.failures == result.checked && result.checked > 0 ->
                            "检查失败，网络恢复后再试"
                        result.newlyUpdated.isNotEmpty() ->
                            "发现新作品：${result.newlyUpdated.joinToString("、")}"
                        result.failures > 0 ->
                            "检查完成，${result.failures} 位歌手暂时查不到"
                        else -> "检查完成，暂无新作品"
                    },
                )
            }
        }
    }

    // 进页时到期自动检查（频率设置决定到期与否）
    LaunchedEffect(Unit) {
        if (SceneArtistAlerts.isDue(vm.store)) runCheck(manual = false)
    }

    fun toggleAlbum(artist: FollowedArtist) {
        if (expandedId == artist.id) {
            expandedId = null
            return
        }
        expandedId = artist.id
        albumTracks = null
        albumError = null
        scope.launch {
            try {
                val albumId = artist.latestAlbumId
                if (albumId.isBlank()) {
                    // 还没检查过基线：先查最新专辑再拉曲目
                    val latest = com.xthlove.flymemusic.data.ContentApi
                        .latestAlbum(artist.id)
                    if (latest == null) {
                        albumError = "暂时查不到这位歌手的专辑"
                        albumTracks = emptyList()
                        return@launch
                    }
                    albumTracks = vm.netease.albumDetail(latest.id).tracks
                } else {
                    albumTracks = vm.netease.albumDetail(albumId).tracks
                }
            } catch (e: Exception) {
                albumError = e.message ?: "最新专辑加载失败"
                albumTracks = emptyList()
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌手动态提醒") {
                if (follows.isNotEmpty()) {
                    GlassCircleButton(Icons.Outlined.Refresh, "立即检查") {
                        runCheck(manual = true)
                    }
                }
            }
            Text(
                "关注的歌手发布新专辑或新歌时提醒你。数据来自网易云官方接口；" +
                    "巡演、演出信息没有可用数据源，这里只提醒新歌。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            if (checking) {
                LoadingCard("正在检查歌手动态…")
                Spacer(Modifier.height(12.dp))
            }
        }

        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    SceneCardTitle("检查频率")
                    Spacer(Modifier.height(10.dp))
                    SceneChips(
                        listOf("仅手动", "每 6 小时", "每 12 小时", "每天"),
                        listOf(0, 6, 12, 24).indexOf(freqHours).coerceAtLeast(0),
                    ) {
                        freqHours = listOf(0, 6, 12, 24)[it]
                        SceneArtistAlerts.setFreqHours(vm.store, freqHours)
                    }
                    Spacer(Modifier.height(8.dp))
                    SceneNote(
                        "频率是「到期后下次打开 App/本页时检查」，不是后台闹钟：" +
                            "App 完全关闭时不会在后台偷偷联网检查。" +
                            if (lastRunAt > 0) " 上次检查 " + SimpleDateFormat(
                                "MM-dd HH:mm", Locale.CHINA).format(Date(lastRunAt)) + "。"
                            else " 还没有检查过。",
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("发现新歌时发本地通知", fontSize = 15.sp,
                                lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                                color = c.ink)
                            Text("通知在检查发现更新的那一刻发出，需要通知权限",
                                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                        }
                        Switch(
                            checked = notifyOn,
                            onCheckedChange = {
                                notifyOn = it
                                SceneArtistAlerts.setNotifyEnabled(vm.store, it)
                            },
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
            Spacer(Modifier.height(6.dp))
        }

        item { SectionTitle("关注的歌手 ${follows.size} 位") }
        if (follows.isEmpty()) {
            item {
                EmptyState(
                    "还没有关注歌手",
                    "在歌手页点「关注」，之后新专辑和新歌会在这里提醒你。",
                    icon = Icons.Outlined.NotificationsActive,
                    action = "去发现页找歌手",
                ) { vm.setTab(0) }
            }
        } else {
            items(follows.size) { i ->
                val artist = follows[i]
                FlymeCard(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    onClick = {
                        content.markUpdateSeen(artist.id)
                        vm.navigate(Screen.ArtistDetail(artist.id, artist.name))
                    },
                    clickLabel = "打开歌手 ${artist.name} 的主页",
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                CoverImage(artist.coverUrl, artist.name, 56, 999)
                                if (artist.hasUpdate) {
                                    Box(
                                        Modifier.align(Alignment.TopEnd).size(12.dp)
                                            .clip(CircleShape).background(c.emerald)
                                            .border(2.dp, c.surface, CircleShape),
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(artist.name, fontSize = 17.sp, lineHeight = 22.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    when {
                                        artist.hasUpdate &&
                                            artist.updateNote.isNotBlank() ->
                                            artist.updateNote
                                        artist.latestAlbumName.isNotBlank() ->
                                            "最新专辑《${artist.latestAlbumName}》"
                                        artist.albumSize > 0 ->
                                            "${artist.albumSize} 张专辑 · ${artist.musicSize} 首歌"
                                        else -> "尚未建立检查基线，点右上角刷新检查"
                                    },
                                    fontSize = 13.sp, lineHeight = 17.sp,
                                    color = if (artist.hasUpdate) c.emerald else c.ink2,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (artist.lastCheckedAt > 0) {
                                    Text(
                                        "上次检查 " + SimpleDateFormat(
                                            "MM-dd HH:mm", Locale.CHINA)
                                            .format(Date(artist.lastCheckedAt)),
                                        fontSize = 12.sp, lineHeight = 15.sp,
                                        color = c.ink3,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SceneActionChip(
                                Icons.Outlined.PlayArrow,
                                if (expandedId == artist.id) "收起最新专辑"
                                else "看最新专辑歌曲",
                            ) { toggleAlbum(artist) }
                            if (artist.hasUpdate) {
                                SceneActionChip(
                                    Icons.Outlined.NotificationsActive, "知道了",
                                ) { content.markUpdateSeen(artist.id) }
                            }
                        }
                        if (expandedId == artist.id) {
                            Spacer(Modifier.height(12.dp))
                            when {
                                albumTracks == null ->
                                    Text("正在加载最新专辑…", fontSize = 13.sp,
                                        color = c.ink2)
                                albumError != null ->
                                    Text(albumError!!, fontSize = 13.sp, color = c.warn)
                                albumTracks!!.isEmpty() ->
                                    Text("这张专辑暂时没有可播曲目", fontSize = 13.sp,
                                        color = c.ink2)
                                else -> {
                                    val list = albumTracks!!
                                    InkPillButton("播放整张专辑 ${list.size} 首") {
                                        vm.player.playQueue(list, 0)
                                        content.markUpdateSeen(artist.id)
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    list.take(10).forEachIndexed { idx, t ->
                                        Row(
                                            Modifier.fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .flymeClickable("播放《${t.name}》") {
                                                    vm.player.playQueue(list, idx)
                                                    content.markUpdateSeen(artist.id)
                                                }
                                                .padding(horizontal = 8.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text("${idx + 1}", fontSize = 13.sp,
                                                color = c.ink3,
                                                modifier = Modifier.width(24.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(t.name, fontSize = 14.sp,
                                                    lineHeight = 18.sp, color = c.ink,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis)
                                                Text(t.artistText, fontSize = 12.sp,
                                                    lineHeight = 16.sp, color = c.ink2,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                    }
                                    if (list.size > 10) {
                                        SceneNote("仅显示前 10 首，播放整张专辑包含全部 ${list.size} 首。")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
