package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.Stats
import com.xthlove.flymemusic.data.Track
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Calendar

/**
 * 「我的」：纯本地功能页（无账号、无登录）。
 * 顶部是个人音乐名片（大数字/常听歌手墙/时段画像/关键词/一周热度，
 * 全部真实统计，与统计页的图表分析定位区分）；收藏/历史/本地
 * 音乐入口与设置分组延续空气底/近白卡 26 圆角/墨色设计语言。
 */
@Composable
fun MePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()
    val events by vm.store.events.collectAsState()
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    val saved by vm.store.savedPlaylists.collectAsState()
    var showCreate by remember { mutableStateOf(false) }
    var gapless by remember(settingsVer) { mutableStateOf(vm.store.gapless) }

    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        Modifier.align(Alignment.TopCenter)
            .widthIn(max = flymeContentMaxWidth()).fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 190.dp),
    ) {
        item {
            Text("我的", fontSize = 33.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, color = c.ink)
            Spacer(Modifier.height(16.dp))
            MusicCard(vm, events, favorites, recents, userPlaylists.flatMap { it.tracks })
        }

        item { SectionTitle("我的音乐") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.FavoriteBorder, "我的收藏", "${favorites.size} 首") {
                    vm.navigate(Screen.Favorites)
                }
                EntryRow(Icons.Outlined.Schedule, "最近播放", "${recents.size} 首") {
                    vm.navigate(Screen.History)
                }
                EntryRow(Icons.Outlined.LibraryMusic, "本地音乐", "扫描与导入设备里的歌") {
                    vm.navigate(Screen.LocalMusic)
                }
                EntryRow(Icons.Outlined.Download, "下载与离线", "下载队列、已下载与离线播放") {
                    vm.navigate(Screen.Downloads)
                }
                EntryRow(Icons.Outlined.BarChart, "听歌统计", "本周 ${Stats.hoursText(Stats.weekMs(events))} 小时") {
                    vm.setTab(2)
                }
                EntryRow(Icons.Outlined.AutoAwesome, "AI 助手", "聊聊你的音乐品味") {
                    vm.navigate(Screen.Ai)
                }
                EntryRow(Icons.Outlined.Groups, "听歌场景", "一起听 · 猜歌 · 睡眠 · 跑步 · 回忆") {
                    vm.navigate(SceneHub)
                }
                EntryRow(Icons.Outlined.AutoAwesome, "创意玩法", "歌词心电图 · 双人耳机 · 哼唱 · 天气电台 · 手账") {
                    vm.navigate(CreativeAHub)
                }
                EntryRow(Icons.Outlined.History, "时光与拼图", "时光机 · 封面墙 · 静音跳过 · AI续写") {
                    vm.navigate(CreativeBHub)
                }
                EntryRow(Icons.Outlined.Science, "听歌实验室", "盲盒 · 足迹 · 朗读成诗 · 副歌循环 · 音量记忆") {
                    vm.navigate(Batch3BHub)
                }
                EntryRow(Icons.Outlined.PhotoCamera, "照片配乐", "选一张照片，配一首歌") {
                    vm.navigate(Screen.PhotoMusic)
                }
                EntryRow(Icons.Outlined.FavoriteBorder, "心情与专注", "心情日记 · 歌词壁纸 · 双人猜歌 · 番茄钟") {
                    vm.navigate(Batch4AHub)
                }
                EntryRow(Icons.Outlined.Album, "听歌小玩法", "黑胶复古 · 歌词学习 · 生日歌单 · 车载大字 · 静默共听") {
                    vm.navigate(BatchBHub)
                }
                val content = rememberContentStore()
                val follows by content.follows.collectAsState()
                val updateCount = follows.count { it.hasUpdate }
                EntryRow(
                    Icons.Outlined.Person, "关注歌手",
                    when {
                        follows.isEmpty() -> "在歌手页关注，新作品在这里提醒"
                        updateCount > 0 -> "${follows.size} 位 · $updateCount 位有新作品"
                        else -> "${follows.size} 位 · 打开自动检查更新"
                    },
                ) {
                    vm.navigate(ContentFollows)
                }
                EntryRow(
                    Icons.Outlined.SwapHoriz, "歌单导入导出",
                    "链接导入网易/QQ 歌单 · JSON/M3U · 备份恢复",
                ) {
                    vm.navigate(ContentImportExport)
                }
            }
        }

        item { SectionTitle("年度听歌人格") }
        item { YearPersonaCard(vm) }

        item { SectionTitle("我的歌单", "新建") { showCreate = true } }
        if (userPlaylists.isEmpty() && saved.isEmpty()) {
            item {
                EmptyState(
                    "还没有歌单", "新建一个自己的歌单，或在歌单详情里收藏在线歌单。",
                    icon = Icons.Outlined.QueueMusic, action = "新建歌单",
                ) { showCreate = true }
            }
        } else {
            items(userPlaylists, key = { "user:${it.id}" }, contentType = { "playlist" }) { p ->
                FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    onClick = { vm.navigate(Screen.UserPlaylistDetail(p.id)) },
                    clickLabel = "打开歌单《${p.name}》，${p.tracks.size} 首") {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CoverImage(p.tracks.firstOrNull()?.coverUrl ?: "", p.name, 52, 12)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                            Text("${p.tracks.size} 首 · 自建", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                        }
                        Text("›", fontSize = 22.sp, lineHeight = 28.sp, color = c.ink3)
                    }
                }
            }
            items(saved, key = { "saved:${it.source}:${it.id}" }, contentType = { "playlist" }) { p ->
                FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    onClick = { vm.navigate(Screen.PlaylistDetail(p)) },
                    clickLabel = "打开歌单《${p.name}》，${p.trackCount} 首") {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CoverImage(p.coverUrl, p.name, 52, 12)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold,
                                color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${p.trackCount} 首 · 已收藏", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                        }
                        Text("›", fontSize = 22.sp, lineHeight = 28.sp, color = c.ink3)
                    }
                }
            }
        }

        item { SectionTitle("播放") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(c.inset),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.AllInclusive, null, tint = c.ink, modifier = Modifier.size(22.dp)) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("无缝播放", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                        Text("提前预加载下一首，衔接不断", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                    }
                    val haptics = rememberFlymeHaptics()
                    Switch(
                        checked = gapless,
                        onCheckedChange = { haptics.select(); gapless = it; vm.store.gapless = it },
                        modifier = Modifier.a11yLabel(
                            "无缝播放", if (gapless) "已开启" else "已关闭",
                        ),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                            checkedTrackColor = c.ink,
                            uncheckedThumbColor = c.ink3,
                            uncheckedTrackColor = c.inset,
                        ),
                    )
                }
            }
        }

        item { SectionTitle("设置") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.Settings, "设置", "音源、音质、主题与更新") {
                    vm.navigate(Screen.Settings)
                }
                EntryRow(Icons.Outlined.SwapHoriz, "歌单迁移", "把网易云歌单匹配到 QQ / Joox") {
                    vm.navigate(Screen.Migration)
                }
                EntryRow(Icons.Outlined.Storage, "存储管理", "缓存与数据占用") {
                    vm.navigate(Screen.Storage)
                }
                EntryRow(Icons.Outlined.Info, "关于 Flyme Music", "版本 0.1.5") {
                    vm.navigate(Screen.About)
                }
            }
        }

        item { SectionTitle("关于与合规") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.PrivacyTip, "隐私政策", "数据如何处理与保护") {
                    vm.navigate(Screen.Privacy)
                }
                EntryRow(Icons.Outlined.Description, "用户协议", "服务条款与版权声明") {
                    vm.navigate(Screen.Terms)
                }
                EntryRow(Icons.Outlined.Code, "开源许可", "第三方组件与许可证") {
                    vm.navigate(Screen.Licenses)
                }
                EntryRow(Icons.Outlined.AdminPanelSettings, "权限与数据清单", "权限用途与本地数据管理") {
                    vm.navigate(Screen.PermissionsData)
                }
                EntryRow(Icons.Outlined.HelpOutline, "使用注意事项", "常见问题与排查方法") {
                    vm.navigate(Screen.Faq)
                }
                EntryRow(Icons.Outlined.FavoriteBorder, "致谢与鸣谢", "音源接口与开源项目") {
                    vm.navigate(Screen.Credits)
                }
            }
        }
    }
    }

    if (showCreate) {
        TextInputDialog("新建歌单", "歌单名称", "", onDismiss = { showCreate = false }) { name ->
            if (name.isNotBlank()) vm.store.createPlaylist(name.trim())
            showCreate = false
        }
    }
}

@Composable
fun TextInputDialog(
    title: String, label: String, initial: String,
    onDismiss: () -> Unit, onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                label = { Text(label) }, singleLine = true,
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }) { Text("确定") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

// ---------------- 个人音乐名片 ----------------

/** 时段口径（按播放开始时刻）：清晨 5–11 / 午后 11–18 / 夜晚 18–23 / 深夜 23–5。 */
internal val PERIOD_LABELS = listOf("清晨", "午后", "夜晚", "深夜")

internal fun periodIndexOf(hour: Int): Int = when (hour) {
    in 5..10 -> 0
    in 11..17 -> 1
    in 18..22 -> 2
    else -> 3
}

/**
 * 听歌画像聚合（「我的」名片与统计页 AI 解读共用同一口径）：
 * 时长按曲目时长估算（与 Stats 一致）；时段按播放次数；
 * 快速切歌为估算——相邻两次播放间隔 <60 秒且上一首时长 >90 秒，
 * 视为没听完就切走（事件无跳过标记，只能如此估算并明示）。
 */
internal data class ListeningProfile(
    val totalMs: Long,
    val plays: Int,
    val distinctSongs: Int,
    val distinctArtists: Int,
    val activeDays: Int,
    val periodCounts: List<Int>,
    val currentStreak: Int,
    val longestStreak: Int,
    val weekMs: Long,
    val prevWeekMs: Long,
    val daily7: List<Long>,
    val monthPlays: Int,
    val monthTopArtist: Pair<String, Int>?,
    val quickSkipRatio: Float?,
) {
    val dominantPeriod: Int get() = periodCounts.indices.maxByOrNull { periodCounts[it] } ?: 0
    fun periodShare(i: Int): Float =
        if (plays == 0) 0f else periodCounts[i].toFloat() / plays
}

internal fun computeListeningProfile(events: List<PlayEvent>): ListeningProfile {
    val zone = ZoneId.systemDefault()
    val cal = Calendar.getInstance()
    val periodCounts = IntArray(4)
    val now = Calendar.getInstance()
    val curYear = now.get(Calendar.YEAR)
    val curMonth = now.get(Calendar.MONTH)
    var monthPlays = 0
    val monthArtists = mutableMapOf<String, Int>()
    events.forEach { e ->
        cal.timeInMillis = e.at
        periodCounts[periodIndexOf(cal.get(Calendar.HOUR_OF_DAY))]++
        if (cal.get(Calendar.YEAR) == curYear && cal.get(Calendar.MONTH) == curMonth) {
            monthPlays++
            monthArtists[e.artist] = (monthArtists[e.artist] ?: 0) + 1
        }
    }
    // 连续听歌天数（本地日期）
    val days = events.map {
        Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate().toEpochDay()
    }.distinct().sorted()
    var longest = 0
    var run = 0
    var prev = Long.MIN_VALUE
    days.forEach { d ->
        run = if (d == prev + 1) run + 1 else 1
        if (run > longest) longest = run
        prev = d
    }
    val today = LocalDate.now(zone).toEpochDay()
    val daySet = days.toHashSet()
    var cursor = when {
        today in daySet -> today
        today - 1 in daySet -> today - 1 // 今天还没听，连续记录先不断
        else -> -1L
    }
    var streak = 0
    while (cursor >= 0 && cursor in daySet) { streak++; cursor-- }
    // 快速切歌估算
    val sorted = events.sortedBy { it.at }
    var eligible = 0
    var quick = 0
    for (i in 1 until sorted.size) {
        val gap = sorted[i].at - sorted[i - 1].at
        if (sorted[i - 1].durationMs > 90_000 && gap in 1 until 60_000) quick++
        if (sorted[i - 1].durationMs > 90_000) eligible++
    }
    return ListeningProfile(
        totalMs = events.sumOf { it.durationMs },
        plays = events.size,
        distinctSongs = events.map { it.trackKey }.distinct().size,
        distinctArtists = events.map { it.artist }.distinct().size,
        activeDays = Stats.activeDays(events),
        periodCounts = periodCounts.toList(),
        currentStreak = streak,
        longestStreak = longest,
        weekMs = Stats.weekMs(events),
        prevWeekMs = Stats.prevWeekMs(events),
        daily7 = Stats.dailyMs(events, 7),
        monthPlays = monthPlays,
        monthTopArtist = monthArtists.entries.maxByOrNull { it.value }
            ?.let { it.key to it.value },
        quickSkipRatio = if (eligible >= 10) quick.toFloat() / eligible else null,
    )
}

@Composable
private fun MusicCard(
    vm: AppViewModel,
    events: List<PlayEvent>,
    favorites: List<Track>,
    recents: List<Track>,
    playlistTracks: List<Track>,
) {
    val c = LocalFlyme.current
    val profile = remember(events) { computeListeningProfile(events) }
    val topArtists = remember(events) { Stats.topArtists(events, 7) }
    val topSong = remember(events) { Stats.topSongs(events, 1).firstOrNull() }
    // 歌手封面：播放事件不带封面，从最近播放/收藏/自建歌单按歌手名匹配真实曲目封面；
    // 匹配不到的歌手用首字占位，不拿别人的封面凑数。coverOf 会异步补图，coverVersion 触发刷新。
    val coverVer by vm.coverVersion.collectAsState()
    val coverTracks = remember(recents, favorites, playlistTracks) {
        val map = LinkedHashMap<String, Track>()
        (recents + favorites + playlistTracks).forEach { t ->
            (listOf(t.artistText) + t.artists).forEach { k ->
                val cur = map[k]
                if (cur == null || (cur.coverUrl.isBlank() && t.coverUrl.isNotBlank())) map[k] = t
            }
        }
        map
    }
    val wall = remember(topArtists, coverTracks, coverVer) {
        topArtists.map { (name, count) ->
            val track = coverTracks[name]
                ?: coverTracks[name.substringBefore(" / ").trim()]
            Triple(name, count, track?.let { vm.coverOf(it) } ?: "")
        }
    }

    FlymeCard(Modifier.fillMaxWidth(), radius = 28) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "音乐名片", fontSize = 20.sp, lineHeight = 26.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        if (events.isEmpty()) "听几首歌，名片就会长出来"
                        else "累计 ${profile.plays} 次播放 · 活跃 ${profile.activeDays} 天",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                }
                if (profile.currentStreak >= 2) {
                    Row(
                        Modifier.clip(RoundedCornerShape(999.dp))
                            .background(c.emerald.copy(alpha = 0.14f))
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                            .a11yLabel("连续听歌 ${profile.currentStreak} 天"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.LocalFireDepartment, null, tint = c.emerald,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "连续 ${profile.currentStreak} 天", fontSize = 13.sp,
                            lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = c.emerald,
                        )
                    }
                }
            }

            if (events.isEmpty()) {
                Spacer(Modifier.height(22.dp))
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        Icons.Outlined.Album, null, tint = c.ink3,
                        modifier = Modifier.size(40.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "还没有播放记录", fontSize = 16.sp, lineHeight = 21.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "常听歌手、时段画像和你的听歌关键词，\n都会从真实播放里生成。",
                        fontSize = 13.sp, lineHeight = 19.sp, color = c.ink2,
                    )
                    Spacer(Modifier.height(16.dp))
                    InkPillButton("去发现听歌") { vm.setTab(0) }
                }
                return@Column
            }

            // 大数字：累计时长 + 歌曲/歌手
            Spacer(Modifier.height(20.dp))
            Text("累计聆听", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink3)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    Stats.hoursText(profile.totalMs), fontSize = 54.sp, lineHeight = 62.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    modifier = Modifier.a11yLabel(
                        "累计聆听 ${Stats.hoursText(profile.totalMs)} 小时",
                    ),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    "小时", fontSize = 18.sp, lineHeight = 24.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    modifier = Modifier.padding(bottom = 9.dp),
                )
                Spacer(Modifier.weight(1f))
                Column(
                    Modifier.padding(bottom = 8.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    Text(
                        "听过 ${profile.distinctSongs} 首歌", fontSize = 14.sp,
                        lineHeight = 19.sp, color = c.ink2,
                    )
                    Text(
                        "遇见 ${profile.distinctArtists} 位歌手", fontSize = 14.sp,
                        lineHeight = 19.sp, color = c.ink2,
                    )
                }
            }

            // 关键词（全部真实数据规则生成，门槛不够就不出）
            val keywords = remember(profile, topSong, favorites.size) {
                musicKeywords(profile, topSong, favorites.size)
            }
            if (keywords.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                val month = Calendar.getInstance().get(Calendar.MONTH) + 1
                Text(
                    if (profile.monthPlays >= 5) "${month}月关键词" else "听歌关键词",
                    fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold,
                    color = c.ink3, letterSpacing = 1.sp,
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    keywords.forEachIndexed { i, word ->
                        Box(
                            Modifier.clip(RoundedCornerShape(999.dp))
                                .background(if (i == 0) c.ink else c.inset)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                word, fontSize = 13.sp, lineHeight = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (i == 0) c.onInk else c.ink,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // 常听歌手墙（封面拼贴）
            if (wall.isNotEmpty()) {
                Spacer(Modifier.height(22.dp))
                CardSectionLabel("常听歌手", "按播放次数")
                Spacer(Modifier.height(12.dp))
                when {
                    wall.size >= 3 -> {
                        Row(
                            Modifier.fillMaxWidth().height(176.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ArtistTile(wall[0], Modifier.weight(1.25f).fillMaxHeight(), big = true)
                            Column(
                                Modifier.weight(1f).fillMaxHeight(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ArtistTile(wall[1], Modifier.fillMaxWidth().weight(1f), big = false)
                                ArtistTile(wall[2], Modifier.fillMaxWidth().weight(1f), big = false)
                            }
                        }
                        if (wall.size > 3) {
                            Spacer(Modifier.height(8.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                wall.drop(3).forEach { item ->
                                    ArtistTile(item, Modifier.weight(1f).height(84.dp), big = false, compact = true)
                                }
                                // 不足 4 个时补空位保持等宽
                                repeat(4 - (wall.size - 3)) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                    wall.size == 2 -> Row(
                        Modifier.fillMaxWidth().height(140.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ArtistTile(wall[0], Modifier.weight(1f).fillMaxHeight(), big = true)
                        ArtistTile(wall[1], Modifier.weight(1f).fillMaxHeight(), big = true)
                    }
                    else -> ArtistTile(wall[0], Modifier.fillMaxWidth().height(140.dp), big = true)
                }
            }

            // 时段画像
            Spacer(Modifier.height(22.dp))
            val dominant = profile.dominantPeriod
            CardSectionLabel(
                "时段画像",
                "最爱${PERIOD_LABELS[dominant]}听歌 · ${percentText(profile.periodShare(dominant))}",
            )
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(999.dp))
                    .a11yLabel(
                        "时段分布：" + PERIOD_LABELS.indices.joinToString("，") {
                            "${PERIOD_LABELS[it]} ${percentText(profile.periodShare(it))}"
                        },
                    ),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // 墨色深浅区分时段，翡翠绿只给占比最高的一段（正向高光）
                val alphas = listOf(0.32f, 0.52f, 0.78f, 1f)
                PERIOD_LABELS.indices.forEach { i ->
                    val share = profile.periodShare(i)
                    if (share > 0f) {
                        Box(
                            Modifier.weight(share.coerceAtLeast(0.03f)).fillMaxHeight()
                                .background(
                                    if (i == dominant) c.emerald
                                    else c.ink.copy(alpha = alphas[i]),
                                ),
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth()) {
                val periodIcons = listOf(
                    Icons.Outlined.WbTwilight, Icons.Outlined.WbSunny,
                    Icons.Outlined.NightsStay, Icons.Outlined.Bedtime,
                )
                PERIOD_LABELS.indices.forEach { i ->
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                periodIcons[i], null,
                                tint = if (i == dominant) c.emerald else c.ink3,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                PERIOD_LABELS[i], fontSize = 12.sp, lineHeight = 16.sp,
                                color = c.ink2,
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            percentText(profile.periodShare(i)), fontSize = 15.sp,
                            lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                            color = if (i == dominant) c.emerald else c.ink,
                        )
                    }
                }
            }

            // 最近一周热度
            Spacer(Modifier.height(22.dp))
            val weekDelta = weekDeltaText(profile)
            CardSectionLabel(
                "最近一周",
                "本周 ${Stats.hoursText(profile.weekMs)} 小时" +
                    (weekDelta?.let { " · $it" } ?: ""),
                trailingEmerald = profile.prevWeekMs > 0 && profile.weekMs > profile.prevWeekMs,
            )
            Spacer(Modifier.height(12.dp))
            val maxDay = (profile.daily7.maxOrNull() ?: 1L).coerceAtLeast(1L).toFloat()
            val today = LocalDate.now()
            Row(
                Modifier.fillMaxWidth().a11yLabel(
                    "最近一周热度，今天听了 ${Stats.hoursText(profile.daily7.lastOrNull() ?: 0)} 小时",
                ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                profile.daily7.forEachIndexed { i, ms ->
                    val isToday = i == profile.daily7.lastIndex
                    val frac = ms / maxDay
                    Column(
                        Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.width(22.dp)
                                .height(if (ms == 0L) 5.dp else (10 + 38 * frac).dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    when {
                                        ms == 0L -> c.inset
                                        isToday -> c.emerald
                                        else -> c.ink.copy(alpha = 0.82f)
                                    },
                                ),
                        )
                        Spacer(Modifier.height(7.dp))
                        Text(
                            if (isToday) "今"
                            else "一二三四五六日"[today.minusDays((6 - i).toLong()).dayOfWeek.value - 1].toString(),
                            fontSize = 11.sp, lineHeight = 14.sp,
                            fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isToday) c.ink else c.ink3,
                        )
                    }
                }
            }
            if (profile.longestStreak > profile.currentStreak && profile.longestStreak >= 3) {
                Spacer(Modifier.height(14.dp))
                Text(
                    "最长连续听歌 ${profile.longestStreak} 天",
                    fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                )
            }
        }
    }
}

@Composable
private fun CardSectionLabel(title: String, trailing: String, trailingEmerald: Boolean = false) {
    val c = LocalFlyme.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold,
            color = c.ink3, letterSpacing = 1.sp, modifier = Modifier.weight(1f),
        )
        Text(
            trailing, fontSize = 12.sp, lineHeight = 16.sp,
            fontWeight = if (trailingEmerald) FontWeight.SemiBold else FontWeight.Normal,
            color = if (trailingEmerald) c.emerald else c.ink3,
        )
    }
}

@Composable
private fun ArtistTile(
    item: Triple<String, Int, String>,
    modifier: Modifier,
    big: Boolean,
    compact: Boolean = false,
) {
    val c = LocalFlyme.current
    val (name, count, coverUrl) = item
    Box(
        modifier.clip(RoundedCornerShape(18.dp)).background(c.inset)
            .a11yLabel("$name，播放 $count 次"),
    ) {
        if (coverUrl.isNotBlank()) {
            AsyncImage(
                model = coverUrl, contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    name.take(1).ifBlank { "♪" },
                    fontSize = if (big) 44.sp else 26.sp,
                    lineHeight = if (big) 52.sp else 32.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink3,
                )
            }
        }
        Box(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color(0x99000000)),
                    ),
                )
                .padding(start = 12.dp, end = 12.dp, top = 20.dp, bottom = 10.dp),
        ) {
            Column {
                Text(
                    name, fontSize = if (big) 17.sp else 13.sp,
                    lineHeight = if (big) 22.sp else 17.sp,
                    fontWeight = FontWeight.SemiBold, color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (!compact) {
                    Text(
                        "$count 次", fontSize = 12.sp, lineHeight = 16.sp,
                        color = Color.White.copy(alpha = 0.78f),
                    )
                }
            }
        }
    }
}

internal fun percentText(share: Float): String = "${(share * 100).toInt()}%"

/** 本周 vs 上周变化文案；上周无数据时不硬算百分比。 */
internal fun weekDeltaText(profile: ListeningProfile): String? = when {
    profile.prevWeekMs <= 0 -> null
    profile.weekMs > profile.prevWeekMs ->
        "比上周 +${((profile.weekMs - profile.prevWeekMs) * 100 / profile.prevWeekMs)}%"
    profile.weekMs < profile.prevWeekMs ->
        "比上周 −${((profile.prevWeekMs - profile.weekMs) * 100 / profile.prevWeekMs)}%"
    else -> "与上周持平"
}

/**
 * 关键词：全部由真实统计规则生成，数据不够的维度直接不出，不编风格词
 * （播放事件没有曲风字段）。顺序：本月常听歌手 → 时段词 → 行为词 → 回放/收藏。
 */
private fun musicKeywords(
    profile: ListeningProfile,
    topSong: Pair<PlayEvent, Int>?,
    favoriteCount: Int,
): List<String> {
    val out = mutableListOf<String>()
    if (profile.monthPlays >= 5) {
        profile.monthTopArtist?.let { out.add("本月 · ${it.first.substringBefore(" / ")}") }
    }
    val dominantShare = profile.periodShare(profile.dominantPeriod)
    when {
        dominantShare >= 0.4f -> out.add(
            listOf("清晨派", "午后听歌人", "夜晚常驻", "深夜派")[profile.dominantPeriod],
        )
        profile.plays >= 20 -> out.add("全天候听歌")
    }
    if (profile.plays >= 20) {
        val freshRatio = profile.distinctSongs.toFloat() / profile.plays
        when {
            freshRatio <= 0.35f -> out.add("单曲循环型")
            freshRatio >= 0.8f -> out.add("探索型听众")
        }
    }
    if (topSong != null && topSong.second >= 10) {
        out.add("《${topSong.first.name}》回放 ${topSong.second} 次")
    } else if (favoriteCount >= 20) {
        out.add("收藏 $favoriteCount 首")
    }
    return out.take(4)
}

