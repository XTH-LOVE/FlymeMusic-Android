package com.xthlove.flymemusic.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import com.xthlove.flymemusic.data.guestMode
import com.xthlove.flymemusic.data.privatePlaylistIds
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Calendar

/**
 * 「我的」：本地功能页 + 账号与云同步入口（0.4.0，不登录全可用）。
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
    // 长尾功能默认折叠进「更多」，常用入口靠前（真机反馈功能太杂）
    var moreExpanded by remember { mutableStateOf(false) }
    // 访客模式隐藏收藏/统计/账号/歌单；隐私歌单默认隐藏，
    // 验证后临时显示（PrivacyReveal），访客下永远不显示
    val guestMode = remember(settingsVer) { vm.store.guestMode }
    val privateIds = remember(settingsVer) { vm.store.privatePlaylistIds }
    val privacyRevealed by PrivacyReveal.revealed.collectAsState()
    val visiblePlaylists = if (guestMode) {
        emptyList()
    } else if (privacyRevealed) {
        userPlaylists
    } else {
        userPlaylists.filter { it.id !in privateIds }
    }
    val hiddenPrivateCount = userPlaylists.size - visiblePlaylists.size

    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        state = rememberTabListState(vm), // 重按我的 Tab 回顶部
        modifier = Modifier.align(Alignment.TopCenter)
            .widthIn(max = flymeContentMaxWidth()).fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 190.dp),
    ) {
        item {
            Text(
                "我的音乐名片",
                style = FlymeType.micro.copy(letterSpacing = 1.2.sp),
                color = c.ink3, maxLines = 1,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                androidx.compose.ui.res.stringResource(
                    com.xthlove.flymemusic.R.string.me_title,
                ),
                style = FlymeType.display.copy(
                    fontSize = (FlymeType.display.fontSize.value * 1.14f).sp,
                    lineHeight = (FlymeType.display.fontSize.value * 1.22f).sp,
                    letterSpacing = (-0.6).sp,
                ),
                fontWeight = FontWeight.Bold, color = c.ink,
            )
            Spacer(Modifier.height(20.dp))
            if (guestMode) {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp)) {
                        Text(
                            "访客模式",
                            style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "收藏、统计、账号与歌单已隐藏。发现、搜索、本地音乐与播放照常使用。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                    }
                }
            } else {
                MusicCard(
                    vm, events, favorites, recents,
                    visiblePlaylists.flatMap { it.tracks },
                )
                Spacer(Modifier.height(12.dp))
                AccountEntryCard(vm)
            }
        }

        item {
            SectionTitle(
                androidx.compose.ui.res.stringResource(
                    com.xthlove.flymemusic.R.string.me_my_music,
                ),
            )
        }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                if (!guestMode) {
                    EntryRow(Icons.Outlined.FavoriteBorder, androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.me_favorites), "${favorites.size} 首") {
                        vm.navigate(Screen.Favorites)
                    }
                    EntryRow(Icons.Outlined.Schedule, androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.me_recent), "${recents.size} 首") {
                        vm.navigate(Screen.History)
                    }
                }
                EntryRow(Icons.Outlined.LibraryMusic, androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.me_local), "扫描与导入设备里的歌") {
                    vm.navigate(Screen.LocalMusic)
                }
                EntryRow(Icons.Outlined.Download, androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.me_downloads), "下载队列、已下载与离线播放") {
                    vm.navigate(Screen.Downloads)
                }
                if (!guestMode) {
                    EntryRow(Icons.Outlined.BarChart, androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.me_stats), "本周 ${Stats.hoursText(Stats.weekMs(events))} 小时") {
                        vm.setTab(2)
                    }
                }
                EntryDivider()
                EntryRow(Icons.Outlined.AutoAwesome, "AI 助手", "聊聊你的音乐品味") {
                    vm.navigate(Screen.Ai)
                }
                EntryRow(Icons.Outlined.Groups, "听歌场景", "一起听 · 猜歌 · 睡眠 · 跑步 · 回忆") {
                    vm.navigate(SceneHub)
                }
                EntryRow(Icons.Outlined.Storefront, "创意工坊", "主题与音源投稿 · 精选 · 分享码安装") {
                    vm.navigate(WorkshopHome)
                }
                EntryRow(Icons.Outlined.Alarm, "自动化任务", "起床电台 · 睡眠暂停 · 下载清理 · 新歌检查") {
                    vm.navigate(AutomationHome)
                }
                EntryRow(
                    if (moreExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    if (moreExpanded) "收起更多" else "更多玩法与工具",
                    "创意玩法 · 实验室 · 海报挑战 · 导入导出 · 无障碍",
                ) { moreExpanded = !moreExpanded }
                if (moreExpanded) {
                    if (!guestMode) {
                        EntryRow(Icons.Outlined.GridView, "数据洞察", "听歌热力图 · 月历 · 洞察卡") {
                            vm.navigate(InsightsHeatmapScreen)
                        }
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
                    EntryRow(Icons.Outlined.Image, "海报与挑战", "歌词海报工坊 · 每日猜歌打卡 · 桌面歌词 · Wear 伴侣") {
                        vm.navigate(Batch5Hub)
                    }
                    EntryDivider()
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
                        "链接导入网易/QQ/酷狗/酷我 · JSON/M3U/CSV · 匹配报告",
                    ) {
                        vm.navigate(ContentImportExport)
                    }
                    EntryRow(
                        Icons.Outlined.Accessibility, "无障碍与简化模式",
                        "色盲友好配色 · 大字体 · 儿童/老人简化界面",
                    ) {
                        vm.navigate(AccessHub)
                    }
                }
            }
        }

        if (!guestMode && moreExpanded) {
            item { SectionTitle("年度听歌人格") }
            item { YearPersonaCard(vm) }
            item {
                Spacer(Modifier.height(12.dp))
                // 足迹分享链接（方案 D）：与统计页同一入口卡/预览面板
                FootprintShareEntry(vm)
            }
        }

        if (!guestMode) {
        item { SectionTitle(androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.me_my_playlists), androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.me_new_playlist)) { showCreate = true } }
        if (hiddenPrivateCount > 0 && !privacyRevealed) {
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    EntryRow(
                        Icons.Outlined.VisibilityOff,
                        "$hiddenPrivateCount 个隐私歌单已隐藏",
                        "在「应用锁与隐私」验证后临时显示",
                    ) { vm.navigate(PrivacyLockScreen) }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (visiblePlaylists.isEmpty() && saved.isEmpty() &&
            hiddenPrivateCount == 0
        ) {
            item {
                EmptyState(
                    "还没有歌单", "新建一个自己的歌单，或在歌单详情里收藏在线歌单。",
                    icon = Icons.Outlined.QueueMusic, action = "新建歌单",
                ) { showCreate = true }
            }
        } else {
            items(visiblePlaylists, key = { "user:${it.id}" }, contentType = { "playlist" }) { p ->
                PlaylistListRow(
                    title = p.name, subtitle = "${p.tracks.size} 首 · 自建",
                    clickLabel = "打开歌单《${p.name}》，${p.tracks.size} 首",
                    onClick = { vm.navigate(Screen.UserPlaylistDetail(p.id)) },
                ) {
                    UserPlaylistCoverImage(p.id, p.name, 52,
                        FlymeTokens.radiusCover.value.toInt(),
                        fallbackUrl = p.tracks.firstOrNull()?.coverUrl ?: "")
                }
            }
            items(saved, key = { "saved:${it.source}:${it.id}" }, contentType = { "playlist" }) { p ->
                PlaylistListRow(
                    title = p.name, subtitle = "${p.trackCount} 首 · 已收藏",
                    clickLabel = "打开歌单《${p.name}》，${p.trackCount} 首",
                    onClick = { vm.navigate(Screen.PlaylistDetail(p)) },
                ) {
                    CoverImage(p.coverUrl, p.name, 52,
                        FlymeTokens.radiusCover.value.toInt())
                }
            }
        }

        }

        item { SectionTitle(androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.me_settings_section)) }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                // 精简：界面语言/应用锁/存储/关于/无缝播放都在
                // 设置页里有正式入口，这里不再重复一份；
                // 只留设置总入口 + 设置里没有的歌单迁移
                EntryRow(
                    Icons.Outlined.Settings, "设置",
                    "音源、音质、主题、语言、隐私、存储与更新",
                ) {
                    vm.navigate(Screen.Settings)
                }
                EntryRow(Icons.Outlined.SwapHoriz, "歌单迁移", "把网易云歌单匹配到 QQ / Joox") {
                    vm.navigate(Screen.Migration)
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
        title = { Text(title, style = FlymeType.sheetTitle, fontWeight = FontWeight.SemiBold) },
        text = {
            FlymeTextField(
                value = text, onValueChange = { text = it },
                label = label, singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }) {
                Text("确定", style = FlymeType.label, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", style = FlymeType.label) }
        },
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
 * 时长为真实聆听（旧记录为曲长估算，与 Stats 一致）；时段按播放次数；
 * 快速切歌为估算，公式在 Stats.quickSkipRatio 一处维护
 * （旧公式在真实聆听口径下恒为 0，已废弃）。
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
    // 快速切歌估算（公式见 Stats.quickSkipRatio，样本不足为 null）
    return ListeningProfile(
        totalMs = Stats.totalListenedMs(events),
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
        quickSkipRatio = Stats.quickSkipRatio(events),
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

    // 名片可收起（选择持久化）：收起只留标题行 + 一行摘要，把首屏还给入口
    var collapsed by remember {
        mutableStateOf(vm.store.getString("meMusicCardCollapsed", "0") == "1")
    }
    val tint = LocalGlobalTint.current
    FlymeCard(Modifier.fillMaxWidth(), radius = FlymeTokens.radiusHero.value.toInt()) {
        Column(Modifier.padding(20.dp)) {
            Row(
                Modifier.fillMaxWidth().flymeClickable(
                    if (collapsed) "展开音乐名片" else "收起音乐名片",
                    mergeDescendants = false,
                ) {
                    collapsed = !collapsed
                    vm.store.putString("meMusicCardCollapsed", if (collapsed) "1" else "0")
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "音乐名片", style = FlymeType.sheetTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        if (events.isEmpty()) "听几首歌，名片就会长出来"
                        else "累计 ${profile.plays} 次播放 · 活跃 ${profile.activeDays} 天",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                if (profile.currentStreak >= 2) {
                    Row(
                        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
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
                            "连续 ${profile.currentStreak} 天", style = FlymeType.caption, fontWeight = FontWeight.SemiBold, color = c.emerald,
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                FineIcon(
                    if (collapsed) FineGlyph.ChevronDown else FineGlyph.ChevronUp,
                    c.ink3, Modifier.size(20.dp),
                )
            }
            if (collapsed && events.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "累计 ${Stats.hoursText(profile.totalMs)} 小时 · " +
                        "听过 ${profile.distinctSongs} 首歌 · " +
                        "遇见 ${profile.distinctArtists} 位歌手",
                    style = FlymeType.caption, color = c.ink2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            AnimatedVisibility(
                visible = !collapsed,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
            Column {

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
                        "还没有播放记录", style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "常听歌手、时段画像和你的听歌关键词，\n都会从真实播放里生成。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(16.dp))
                    InkPillButton("去发现听歌") { vm.setTab(0) }
                }
                return@Column
            }

            // 大数字：累计时长 + 歌曲/歌手（小样数字滚动：
            // 入场从 0 滚到真值，读屏仍报真值）
            val motionIntensity = rememberFlymeMotionIntensity()
            val animatedHours = rememberCountUpValue(
                (profile.totalMs / 3_600_000.0).toFloat(), motionIntensity,
            )
            val animatedSongs = rememberCountUpValue(
                profile.distinctSongs.toFloat(), motionIntensity,
            )
            val animatedArtists = rememberCountUpValue(
                profile.distinctArtists.toFloat(), motionIntensity,
            )
            Spacer(Modifier.height(20.dp))
            Text("累计聆听", style = FlymeType.caption, color = c.ink3)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    "%.1f".format(animatedHours), fontSize = 54.sp, lineHeight = 62.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    modifier = Modifier.a11yLabel(
                        "累计聆听 ${Stats.hoursText(profile.totalMs)} 小时",
                    ),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    "小时", style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    modifier = Modifier.padding(bottom = 9.dp),
                )
                Spacer(Modifier.weight(1f))
                Column(
                    Modifier.padding(bottom = 8.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    Text(
                        "听过 ${animatedSongs.toInt()} 首歌", style = FlymeType.caption, color = c.ink2,
                    )
                    Text(
                        "遇见 ${animatedArtists.toInt()} 位歌手", style = FlymeType.caption, color = c.ink2,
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
                    style = FlymeType.caption, fontWeight = FontWeight.SemiBold,
                    color = c.ink3, letterSpacing = 1.sp,
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    keywords.forEachIndexed { i, word ->
                        Box(
                            Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(if (i == 0) c.selectedBrush(tint) else c.insetBrush())
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                word, style = FlymeType.caption,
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
                Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(FlymeTokens.radiusChip))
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
                                PERIOD_LABELS[i], style = FlymeType.micro,
                                color = c.ink2,
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            percentText(profile.periodShare(i)), style = FlymeType.body, fontWeight = FontWeight.SemiBold,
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
                                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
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
                            style = FlymeType.micro,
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
                    style = FlymeType.caption, color = c.ink2,
                )
            }
            }
            }
        }
    }
}

@Composable
private fun CardSectionLabel(title: String, trailing: String, trailingEmerald: Boolean = false) {
    val c = LocalFlyme.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title, style = FlymeType.caption, fontWeight = FontWeight.SemiBold,
            color = c.ink3, letterSpacing = 1.sp, modifier = Modifier.weight(1f),
        )
        Text(
            trailing, style = FlymeType.micro,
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
    val tileRequest = rememberSizedImageRequest(coverUrl, if (big) 720 else 360)
    Box(
        modifier.clip(RoundedCornerShape(FlymeTokens.radiusInner)).background(c.inset)
            .a11yLabel("$name，播放 $count 次"),
    ) {
        if (tileRequest != null) {
            AsyncImage(
                model = tileRequest, contentDescription = null,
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
                    name, style = if (big) FlymeType.cardTitle else FlymeType.caption,
                    fontWeight = FontWeight.SemiBold, color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (!compact) {
                    Text(
                        "$count 次", style = FlymeType.micro,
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

