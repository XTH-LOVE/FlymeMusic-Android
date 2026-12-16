package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

// 酷狗/酷我/咪咕/汽水/B站/5sing 走自有 go-music-api 服务器，始终显示，
// 未配服务器时点选/搜索会提示去设置里配置（让用户知道有这些源可用）。
private val FILTERS = listOf(
    "全部" to "all", "收藏" to "fav", "网易云" to "netease", "QQ" to "qq",
    "Joox" to "joox",
    "酷狗" to "kugou", "酷我" to "kuwo", "咪咕" to "migu",
    "汽水" to "soda", "B站" to "bilibili", "5sing" to "fivesing",
    "本地" to "local",
)

@Composable
fun LibraryPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    var query by remember { mutableStateOf("") }
    // 音源开关：关掉的平台音源在筛选里同步隐藏（全部/收藏常驻）
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val filters = remember(settingsVer) {
        FILTERS.filter { it.second in listOf("all", "fav") || vm.store.isSourceEnabled(it.second) }
    }
    var filterKey by remember { mutableStateOf("all") }
    // 当前选中的音源被关掉时自动回落到「全部」
    val currentFilter = filters.firstOrNull { it.second == filterKey } ?: filters.first()
    var results by remember { mutableStateOf<List<Track>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()
    val rawHistory by vm.store.searchHistory.collectAsState()
    val content = rememberContentStore()
    val deletedHistory by content.deletedHistory.collectAsState()
    // 单删过的词用墓碑过滤（Store 本体只有整表清空）
    val history = rawHistory.filter { it !in deletedHistory }
    var hotTitle by remember { mutableStateOf("热搜榜") }
    var hotWords by remember { mutableStateOf<List<com.xthlove.flymemusic.data.ContentApi.HotWord>>(emptyList()) }
    var hotError by remember { mutableStateOf<String?>(null) }
    var hotLoading by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    var suggestJob by remember { mutableStateOf<Job?>(null) }
    var actionTrack by remember { mutableStateOf<Track?>(null) }

    var searchJob by remember { mutableStateOf<Job?>(null) }
    var debounceJob by remember { mutableStateOf<Job?>(null) }
    var searchedQuery by remember { mutableStateOf("") }

    fun doSearch(q: String = query, sourceOverride: String? = null) {
        val source = sourceOverride ?: currentFilter.second
        if (q.isBlank() || source == "fav" || source == "local") return
        searching = true; searchError = null; suggestions = emptyList()
        searchedQuery = q
        content.undeleteSearchHistoryWord(q)
        vm.store.addSearchHistory(q)
        searchJob?.cancel()
        searchJob = scope.launch {
            try {
                results = when (source) {
                    "all" -> coroutineScope {
                        // 全部：开启的网易/QQ/Joox 真并行合并（关掉的不参与）
                        val parts = listOf("netease", "qq", "joox")
                            .filter { vm.store.isSourceEnabled(it) }.map { s ->
                            async { runCatching { vm.gd.search(s, q) }.getOrDefault(emptyList()) }
                        }.awaitAll()
                        // 网易云结果排前面，其余随后
                        parts.flatten().distinctBy { it.key }
                    }
                    else -> vm.gd.search(source, q)
                }
                if (results.isEmpty()) searchError =
                    "「$q」在${FILTERS.firstOrNull { it.second == source }?.first ?: "该音源"}没有搜到，换个关键词或音源试试"
                // 缺封面的结果用 pic_id 批量补（并发≤3+缓存），补到再刷新列表；
                // 补不到的行由 CoverImage 取色渐变+首字占位
                if (results.any { it.coverUrl.isBlank() && it.picId.isNotBlank() }) {
                    val snapshot = results
                    launch {
                        val filled = runCatching { vm.gd.fillCovers(snapshot) }.getOrNull()
                        if (filled != null && searchedQuery == q && results === snapshot) {
                            filled.forEach { if (it.coverUrl.isNotBlank()) vm.rememberCover(it) }
                            results = filled
                        }
                    }
                }
            } catch (e: Exception) {
                results = emptyList()
                searchError = "搜索失败：${e.message ?: "网络异常"}"
            }
            searching = false
        }
    }

    fun loadHotWords() {
        hotLoading = true; hotError = null
        scope.launch {
            try {
                val (title, words) = com.xthlove.flymemusic.data.ContentApi.hotWords()
                hotTitle = title; hotWords = words
            } catch (e: Exception) {
                hotError = e.message ?: "热搜榜加载失败"
            }
            hotLoading = false
        }
    }
    LaunchedEffect(Unit) { loadHotWords() }

    val inSearch = query.isNotBlank() && searchedQuery == query
    // 封面异步补齐后触发行重组
    val coverVer by vm.coverVersion.collectAsState()
    val shown: List<Track> = when {
        inSearch && currentFilter.second != "local" -> results
        currentFilter.second == "fav" -> favorites
        currentFilter.second == "local" ->
            (recents + favorites).distinctBy { it.key }.filter { it.source == "local" }
        else -> (recents + favorites).distinctBy { it.key }
    }

    Box(Modifier.fillMaxSize()) {
        val favoriteKeys = remember(favorites) { favorites.map { it.key }.toSet() }
        LazyColumn(
            Modifier.align(Alignment.TopCenter)
                .widthIn(max = flymeContentMaxWidth()).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 190.dp),
        ) {
            item {
                Text("曲库", fontSize = 33.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, color = c.ink)
                Spacer(Modifier.height(16.dp))
                // 52dp 玻璃搜索胶囊
                Row(
                    Modifier.fillMaxWidth().height(52.dp).glass(999).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Search, null, tint = c.ink3, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text("搜索歌曲、歌手、专辑或歌单", fontSize = 16.sp, lineHeight = 20.sp, color = c.ink3)
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { v ->
                                query = v
                                suggestJob?.cancel()
                                if (v.isNotBlank()) {
                                    suggestJob = scope.launch {
                                        delay(350)
                                        try { suggestions = vm.gd.suggestions(v) }
                                        catch (e: Exception) { suggestions = emptyList() }
                                    }
                                } else suggestions = emptyList()
                                // 输入停顿自动搜，不用非按回车（装机反馈「搜不到」多半卡在这）
                                debounceJob?.cancel()
                                if (v.isNotBlank() && currentFilter.second !in listOf("fav", "local")) {
                                    debounceJob = scope.launch {
                                        delay(700)
                                        doSearch(v)
                                    }
                                }
                            },
                            singleLine = true,
                            textStyle = TextStyle(fontSize = 16.sp, color = c.ink),
                            cursorBrush = SolidColor(c.ink),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { doSearch() }),
                            modifier = Modifier.fillMaxWidth().semantics {
                                contentDescription = "搜索歌曲、歌手、专辑或歌单"
                            },
                        )
                    }
                    if (query.isEmpty()) {
                        Box(
                            Modifier.size(48.dp).flymeClickable("听歌识曲") {
                                vm.navigate(ContentRecognize)
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.Mic, null, tint = c.ink2,
                                modifier = Modifier.size(22.dp))
                        }
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            Modifier.size(48.dp).flymeClickable("清空搜索") {
                                query = ""; results = emptyList(); searchError = null; searchedQuery = ""
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.Close, null, tint = c.ink3,
                                modifier = Modifier.size(20.dp))
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    filters.forEach { (label, srcKey) ->
                        val active = srcKey == currentFilter.second
                        Box(
                            Modifier.clip(RoundedCornerShape(999.dp))
                                .background(if (active) c.ink else c.surface)
                                .border(0.5.dp, c.hairline, RoundedCornerShape(999.dp))
                                .flymeClickable(label, role = Role.Tab, selected = active) {
                                    filterKey = srcKey
                                    val src = srcKey
                                    if (query.isNotBlank()) doSearch(query, src)
                                }
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                        ) {
                            Text(label, fontSize = 14.sp, lineHeight = 18.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) (if (c.dark) androidx.compose.ui.graphics.Color(0xFF111114) else androidx.compose.ui.graphics.Color.White) else c.ink2)
                        }
                    }
                }
            }

            if (suggestions.isNotEmpty() && query.isNotBlank()) {
                item {
                    Spacer(Modifier.height(12.dp))
                    FlymeCard(Modifier.fillMaxWidth()) {
                        suggestions.forEach { s ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .flymeClickable("搜索 $s") { query = s; doSearch(s) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Outlined.Search, null, tint = c.ink3,
                                    modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(10.dp))
                                Text(s, fontSize = 15.sp, lineHeight = 19.sp, color = c.ink)
                            }
                        }
                    }
                }
            }

            if (query.isBlank() && history.isNotEmpty()) {
                item {
                    SectionTitle("搜索历史", "清空") {
                        vm.store.clearSearchHistory()
                        content.clearDeletedHistory()
                    }
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        history.forEach { h ->
                            Row(
                                Modifier.clip(RoundedCornerShape(999.dp))
                                    .background(c.surface)
                                    .border(0.5.dp, c.hairline, RoundedCornerShape(999.dp))
                                    .flymeClickable("再次搜索 $h") { query = h; doSearch(h) }
                                    .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(h, fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
                                Spacer(Modifier.width(2.dp))
                                Box(
                                    Modifier.size(28.dp)
                                        .flymeClickable("删除搜索历史 $h") {
                                            content.deleteSearchHistoryWord(h)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Outlined.Close, null, tint = c.ink3,
                                        modifier = Modifier.size(15.dp))
                                }
                            }
                        }
                    }
                }
            }

            if (query.isBlank()) {
                item { SectionTitle(hotTitle, "刷新") { loadHotWords() } }
                item {
                    when {
                        hotLoading -> LoadingCard("正在加载热搜榜…")
                        hotError != null -> EmptyCard(
                            "热搜榜没加载出来", hotError!!, "重试",
                        ) { loadHotWords() }
                        else -> FlymeCard(Modifier.fillMaxWidth()) {
                            hotWords.take(10).forEachIndexed { i, hot ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .flymeClickable("搜索热词 ${hot.word}") {
                                            query = hot.word; doSearch(hot.word)
                                        }
                                        .padding(horizontal = 16.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "${i + 1}",
                                        fontSize = 15.sp, lineHeight = 19.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (i < 3) c.warn else c.ink3,
                                        modifier = Modifier.width(28.dp),
                                    )
                                    Text(
                                        hot.word, fontSize = 15.sp, lineHeight = 19.sp,
                                        color = c.ink, modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    )
                                    if (hot.heat > 0) {
                                        Text(
                                            com.xthlove.flymemusic.data.formatCount(hot.heat),
                                            fontSize = 12.sp, lineHeight = 15.sp, color = c.ink3,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                SectionTitle(
                    when {
                        searching -> "搜索中…"
                        currentFilter.second == "local" -> "本地歌曲 ${shown.size} 首"
                        inSearch && results.isNotEmpty() -> "搜索结果 ${results.size} 首"
                        currentFilter.second == "fav" -> "我的收藏 ${favorites.size} 首"
                        else -> "最近与收藏 ${shown.size} 首"
                    }
                )
            }
            when {
                searching -> item { TrackSkeletonRows(rows = 5, label = "正在搜索…") }
                searchError != null && inSearch -> item {
                    ErrorState("没有搜到", searchError) { doSearch() }
                }
                shown.isEmpty() -> item {
                    when (currentFilter.second) {
                        "local" -> EmptyState(
                            "还没有本地歌曲", "去本地音乐扫描或导入设备里的歌。",
                            icon = Icons.Outlined.LibraryMusic, action = "去导入",
                        ) { vm.navigate(Screen.LocalMusic) }
                        "fav" -> EmptyState(
                            "还没有收藏", "点歌曲右边的爱心，喜欢的歌会出现在这里。",
                            icon = Icons.Outlined.FavoriteBorder, action = "去发现",
                        ) { vm.setTab(0) }
                        else -> EmptyState(
                            "这里还空着", "搜索一首歌开始播放，或去发现页看看推荐。",
                            icon = Icons.Outlined.Search, action = "去发现",
                        ) { vm.setTab(0) }
                    }
                }
                // 长列表虚拟化：每首一个 Lazy item（key+contentType），不再整表组合
                else -> trackRows(
                    tracks = shown,
                    coverOf = { vm.coverOf(it) },
                    isFavorite = { it.key in favoriteKeys },
                    keyPrefix = "library",
                    onPlay = { i -> shown.getOrNull(i)?.let { vm.player.playClicked(shown, it, i) } },
                    onToggleFavorite = { vm.store.toggleFavorite(it) },
                    onMore = { actionTrack = it },
                )
            }

            item { SectionTitle("更多入口") }
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    EntryRow(Icons.Outlined.QueueMusic, "歌单广场", "按分类逛歌单") {
                        vm.navigate(Screen.PlaylistSquare)
                    }
                    EntryRow(Icons.Outlined.EmojiEvents, "排行榜", "网易云与 QQ 官方榜单") {
                        vm.navigate(Screen.Charts)
                    }
                    EntryRow(Icons.Outlined.LibraryMusic, "本地音乐", "扫描与导入设备里的歌") {
                        vm.navigate(Screen.LocalMusic)
                    }
                    EntryRow(Icons.Outlined.Download, "下载与离线", "下载队列、已下载与离线播放") {
                        vm.navigate(Screen.Downloads)
                    }
                    EntryRow(Icons.Outlined.Schedule, "播放历史", "听过什么都在这里") {
                        vm.navigate(Screen.History)
                    }
                    EntryRow(Icons.Outlined.Mic, "听歌识曲", "录一段正在播放的音乐来识别") {
                        vm.navigate(ContentRecognize)
                    }
                    EntryRow(Icons.Outlined.SwapHoriz, "歌单导入导出", "链接导入 · JSON/M3U · 备份恢复") {
                        vm.navigate(ContentImportExport)
                    }
                }
            }
        }
        actionTrack?.let { t ->
            TrackActionsSheet(vm, t) { actionTrack = null }
        }
    }
}

@Composable
fun EntryRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String, hint: String, onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth()
            .flymeClickable(if (hint.isBlank()) title else "$title，$hint", onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(c.inset),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = c.ink, modifier = Modifier.size(22.dp)) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
            if (hint.isNotBlank()) {
                Text(hint, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
            }
        }
        Text("›", fontSize = 22.sp, lineHeight = 28.sp, color = c.ink3,
            modifier = Modifier.clearAndSetSemantics { })
    }
}
