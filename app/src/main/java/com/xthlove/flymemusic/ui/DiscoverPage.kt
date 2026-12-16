package com.xthlove.flymemusic.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.xthlove.flymemusic.data.*
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.ln
import kotlin.random.Random

/**
 * 页面回到前台可见时回调。每日刷新口径：同一天内回前台不拉新
 * （用当日缓存），只有跨天（日期变了）才触发；首次进入由
 * LaunchedEffect 走缓存/拉新判断，这里靠 shouldRefresh 避免重复。
 */
@Composable
internal fun RefreshOnResume(shouldRefresh: () -> Boolean, onRefresh: () -> Unit) {
    val context = LocalContext.current
    val currentShould by rememberUpdatedState(shouldRefresh)
    val currentRefresh by rememberUpdatedState(onRefresh)
    DisposableEffect(context) {
        val activity = context as? ComponentActivity
        if (activity == null) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME && currentShould()) currentRefresh()
            }
            activity.lifecycle.addObserver(observer)
            onDispose { activity.lifecycle.removeObserver(observer) }
        }
    }
}

/** 时段关键词：歌单名/简介命中时加权，让推荐跟着一天的节奏走。 */
private fun timeKeywords(hour: Int): List<String> = when (hour) {
    in 5..9 -> listOf("清晨", "早上", "早安", "晨间", "通勤", "元气", "起床")
    in 10..13 -> listOf("午后", "上午", "学习", "工作", "专注", "咖啡")
    in 14..17 -> listOf("下午", "午后", "咖啡", "慵懒", "放松", "学习")
    in 18..22 -> listOf("夜晚", "晚上", "晚安", "治愈", "放松", "微醺")
    else -> listOf("深夜", "夜晚", "失眠", "晚安", "安静", "治愈")
}

/** 加权无放回抽样（Efraimidis–Spirakis）：权重越高越容易被抽中，但不保证。 */
private fun <T> weightedSample(items: List<T>, count: Int, weight: (T) -> Double): List<T> =
    items.map { item ->
        val w = weight(item).coerceAtLeast(0.05)
        item to ln(Random.nextDouble().coerceAtLeast(1e-9)) / w
    }.sortedByDescending { it.second }.take(count).map { it.first }

/** 「换一批」小胶囊：图标 + 文字，忙碌时转小菊花，内容区不闪烁。 */
@Composable
private fun SwapPillButton(busy: Boolean, label: String = "换一批", onClick: () -> Unit) {
    val c = LocalFlyme.current
    Box(
        Modifier.minTouchTarget()
            .flymeClickable(if (busy) "正在换一批" else label, enabled = !busy, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
                .border(0.5.dp, c.hairline, RoundedCornerShape(999.dp))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) {
                CircularProgressIndicator(
                    Modifier.size(14.dp), color = c.ink2, strokeWidth = 2.dp,
                )
            } else {
                Icon(Icons.Outlined.Refresh, null, tint = c.ink2, modifier = Modifier.size(15.dp))
            }
            Spacer(Modifier.width(5.dp))
            Text(label, fontSize = 13.sp, lineHeight = 17.sp,
                fontWeight = FontWeight.SemiBold, color = c.ink2)
        }
    }
}

/** 板块标题行：标题 + 可选「换一批」胶囊 + 可选右侧文字入口。 */
@Composable
private fun SectionHeader(
    title: String,
    swapBusy: Boolean = false,
    onSwap: (() -> Unit)? = null,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(top = 30.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 21.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold,
            color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f))
        if (onSwap != null) SwapPillButton(swapBusy, onClick = onSwap)
        if (action != null && onAction != null) {
            Box(
                Modifier.minTouchTarget()
                    .flymeClickable("$title：$action", onClick = onAction)
                    .padding(start = 10.dp, end = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(action, fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
            }
        }
    }
}

/** 拉新失败但有旧数据时的小字标注，不打断浏览。 */
@Composable
private fun StaleNote(text: String) {
    val c = LocalFlyme.current
    Row(
        Modifier.padding(bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.CloudOff, null, tint = c.ink3, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(5.dp))
        Text(text, fontSize = 12.sp, lineHeight = 15.sp, color = c.ink3)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    var segment by remember { mutableIntStateOf(0) }
    val events by vm.store.events.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    val saved by vm.store.savedPlaylists.collectAsState()
    val scope = rememberCoroutineScope()

    // ---- 推荐歌单：大池子 + 分批抽样 ----
    var pool by remember { mutableStateOf<List<PlaylistSummary>>(emptyList()) }
    var recommend by remember { mutableStateOf<List<PlaylistSummary>>(emptyList()) }
    var moreRecommend by remember { mutableStateOf<List<PlaylistSummary>>(emptyList()) }
    var recommendError by remember { mutableStateOf<String?>(null) }
    var recommendStale by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var swapping by remember { mutableStateOf(false) }
    val shownPlaylistIds = remember { mutableSetOf<String>() }

    // ---- 推荐歌曲：歌曲池 + 分批抽样 ----
    var songPool by remember { mutableStateOf<List<Track>>(emptyList()) }
    var recSongs by remember { mutableStateOf<List<Track>>(emptyList()) }
    var songError by remember { mutableStateOf<String?>(null) }
    var songStale by remember { mutableStateOf(false) }
    var songLoading by remember { mutableStateOf(false) }
    var songSwapping by remember { mutableStateOf(false) }
    val shownSongKeys = remember { mutableSetOf<String>() }

    var newSongs by remember { mutableStateOf<List<Track>>(emptyList()) }
    var toplists by remember { mutableStateOf<List<PlaylistSummary>>(emptyList()) }
    // 本页数据所属的本地日期（yyyy-MM-dd）；回前台时与今天比，跨天才拉新
    var loadedDate by remember { mutableStateOf("") }

    /** 偏好歌手权重：收藏 > 最近播放 > 播放记录，实时读 Store。 */
    fun preferredArtistWeights(): Map<String, Double> {
        val weights = mutableMapOf<String, Double>()
        fun add(name: String, w: Double) {
            val key = name.trim()
            if (key.isNotEmpty()) weights[key] = (weights[key] ?: 0.0) + w
        }
        vm.store.favorites.value.forEach { t -> t.artists.forEach { add(it, 3.0) } }
        vm.store.recents.value.take(30).forEach { t -> t.artists.forEach { add(it, 2.0) } }
        vm.store.events.value.takeLast(200).forEach { e ->
            e.artist.split(" / ").forEach { add(it, 0.5) }
        }
        return weights
    }

    fun playlistWeight(p: PlaylistSummary, artistWeights: Map<String, Double>): Double {
        var w = 1.0
        val text = p.name + " " + p.description
        if (timeKeywords(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)).any { it in text }) w += 2.0
        val artistHit = artistWeights.entries
            .filter { it.key.length >= 2 && it.key in text }
            .maxOfOrNull { it.value } ?: 0.0
        w += minOf(artistHit, 6.0) * 0.8
        if (p.playCount > 0) w += ln(p.playCount.toDouble() + 1.0) / ln(10_000_000.0) * 0.5
        return w
    }

    /** 从池子里抽一批：避开已展示与 exclude，池子抽干才重置已展示记录。 */
    fun pickPlaylists(count: Int, excludeIds: Set<String>): List<PlaylistSummary> {
        var candidates = pool.filter { it.id !in shownPlaylistIds && it.id !in excludeIds }
        if (candidates.size < count) {
            shownPlaylistIds.clear()
            shownPlaylistIds.addAll(excludeIds)
            candidates = pool.filter { it.id !in excludeIds }
        }
        val artistWeights = preferredArtistWeights()
        val picked = weightedSample(candidates, count) { playlistWeight(it, artistWeights) }
        shownPlaylistIds.addAll(picked.map { it.id })
        return picked
    }

    fun applyPool(newPool: List<PlaylistSummary>, avoidIds: Set<String>) {
        pool = newPool
        recommend = pickPlaylists(12, avoidIds)
        moreRecommend = pickPlaylists(12, recommend.map { it.id }.toSet())
    }

    /** 把当前歌单板块写入当日缓存（拉新/换一批后调用，同日重进直接用）。 */
    fun persistPlaylists() {
        vm.store.saveDailyDiscover(
            pool = pool, recommend = recommend, moreRecommend = moreRecommend,
        )
    }

    /** 把当前歌曲板块写入当日缓存。 */
    fun persistSongs() {
        vm.store.saveDailyDiscover(
            songPool = songPool, recSongs = recSongs, newSongs = newSongs,
        )
    }

    fun loadRecommendPool(avoidIds: Set<String>, onDone: () -> Unit) {
        scope.launch {
            try {
                // 音源开关：网易云关掉时推荐不参与，明确说明而非空转
                if (!vm.store.isSourceEnabled("netease")) {
                    throw IllegalStateException("网易云音源已关闭，推荐暂停；可在设置「音源」里重新开启")
                }
                applyPool(
                    vm.netease.recommendPool()
                        .filter { vm.store.isSourceEnabled(it.source) },
                    avoidIds,
                )
                persistPlaylists()
                recommendError = null
                recommendStale = false
            } catch (e: Exception) {
                // 有旧数据就保留并标注；没有才错误卡
                if (recommend.isEmpty()) recommendError = e.message ?: "推荐暂时没加载出来"
                else recommendStale = true
            }
            onDone()
        }
    }

    fun pickSongs() {
        var candidates = songPool.filter { it.key !in shownSongKeys }
        if (candidates.size < 6) {
            shownSongKeys.clear()
            shownSongKeys.addAll(recSongs.map { it.key })
            candidates = songPool.filter { it.key !in shownSongKeys }
            if (candidates.size < 6) candidates = songPool
        }
        val artistWeights = preferredArtistWeights()
        val favoriteKeys = vm.store.favorites.value.map { it.key }.toSet()
        val recentKeys = vm.store.recents.value.take(20).map { it.key }.toSet()
        val picked = weightedSample(candidates, 6) { t ->
            var w = 1.0 + minOf(
                t.artists.maxOfOrNull { artistWeights[it] ?: 0.0 } ?: 0.0, 6.0,
            ) * 0.9
            if (t.key in favoriteKeys) w *= 0.35 // 已收藏的少推，留位置给新歌
            if (t.key in recentKeys) w *= 0.6
            w
        }
        shownSongKeys.addAll(picked.map { it.key })
        recSongs = picked
    }

    /** 歌曲池：新歌推荐 + 随机语种新歌榜 + 偏好歌手搜索，合并去重。 */
    fun loadSongPool(onDone: () -> Unit) {
        scope.launch {
            try {
                val topArtist = preferredArtistWeights().entries
                    .sortedByDescending { it.value }.take(5)
                    .randomOrNull()?.key
                val a = async { runCatching { vm.netease.newSongs(30) } }
                val b = async {
                    runCatching {
                        vm.netease.topSongs(listOf(0, 7, 7, 96, 8, 16).random())
                    }
                }
                val d = async {
                    if (topArtist == null) Result.success<List<Track>>(emptyList())
                    else runCatching { vm.netease.searchSongs(topArtist, 1, 20) }
                }
                val merged = listOf(a.await(), b.await(), d.await())
                    .flatMap { it.getOrDefault(emptyList()) }
                    .filter { vm.store.isSourceEnabled(it.source) }
                    .distinctBy { it.key }
                    .shuffled()
                if (merged.isEmpty()) throw IllegalStateException("推荐歌曲暂时没加载出来")
                songPool = merged
                newSongs = merged.take(12)
                pickSongs()
                persistSongs()
                songError = null
                songStale = false
            } catch (e: Exception) {
                if (recSongs.isEmpty()) songError = e.message ?: "推荐歌曲暂时没加载出来"
                else songStale = true
            }
            onDone()
        }
    }

    fun loadToplists() {
        scope.launch {
            try {
                toplists = vm.netease.toplists()
                vm.store.saveDailyDiscover(toplists = toplists)
            } catch (e: Exception) { /* 榜单失败保留旧/空，下次进页再补 */ }
        }
    }

    /**
     * 整页拉新并覆盖当日缓存：下拉刷新 / 错误卡重试 / 跨天回前台走这里，
     * 旧内容保留不闪烁。手动刷新不受每日一次限制。
     */
    fun refreshAll() {
        if (refreshing) return
        refreshing = true
        loadedDate = vm.store.todayKey()
        val avoid = (recommend + moreRecommend).map { it.id }.toSet()
        loadRecommendPool(avoid) { refreshing = false }
        if (!songLoading) {
            songLoading = true
            loadSongPool { songLoading = false }
        }
        loadToplists()
    }

    /**
     * 进页面（组合创建）入口，每日首次刷新口径：
     * 当日缓存命中就直接展示（展示批次也还原，同日重进不换样），
     * 只补拉缓存里缺失的板块（比如早上某板块拉失败过）；
     * 无当日缓存（当天第一次打开/跨天）才整页拉新并落盘。
     */
    fun loadInitial() {
        loadedDate = vm.store.todayKey()
        val cache = vm.store.loadDailyDiscover()
        if (cache == null) {
            refreshAll()
            return
        }
        // 音源开关可能在缓存后被关掉，恢复时按当前开关过滤
        pool = cache.pool.filter { vm.store.isSourceEnabled(it.source) }
        recommend = cache.recommend.filter { vm.store.isSourceEnabled(it.source) }
        moreRecommend = cache.moreRecommend.filter { vm.store.isSourceEnabled(it.source) }
        if (recommend.isEmpty() && pool.isNotEmpty()) {
            recommend = pickPlaylists(12, moreRecommend.map { it.id }.toSet())
        }
        if (moreRecommend.isEmpty() && pool.isNotEmpty()) {
            moreRecommend = pickPlaylists(12, recommend.map { it.id }.toSet())
        }
        shownPlaylistIds.addAll((recommend + moreRecommend).map { it.id })
        songPool = cache.songPool.filter { vm.store.isSourceEnabled(it.source) }
        recSongs = cache.recSongs.filter { vm.store.isSourceEnabled(it.source) }
        newSongs = cache.newSongs.filter { vm.store.isSourceEnabled(it.source) }
        if (newSongs.isEmpty()) newSongs = songPool.take(12)
        if (recSongs.isEmpty() && songPool.isNotEmpty()) pickSongs()
        shownSongKeys.addAll(recSongs.map { it.key })
        toplists = cache.toplists
        // 只补缺失板块，已缓存的同日不重复拉
        if (pool.isEmpty() && !refreshing) {
            refreshing = true
            loadRecommendPool(emptySet()) { refreshing = false }
        }
        if (songPool.isEmpty() && !songLoading) {
            songLoading = true
            loadSongPool { songLoading = false }
        }
        if (toplists.isEmpty()) loadToplists()
    }

    /** 换一批歌单：池子还有没展示过的就本地抽，抽干了才重新拉池子。 */
    fun swapRecommend() {
        if (swapping || refreshing) return
        val unseen = pool.count { it.id !in shownPlaylistIds }
        if (pool.isNotEmpty() && unseen >= 12) {
            recommend = pickPlaylists(12, moreRecommend.map { it.id }.toSet())
            moreRecommend = pickPlaylists(12, recommend.map { it.id }.toSet())
            persistPlaylists() // 换一批后的展示批次也更新当日缓存
        } else {
            swapping = true
            val avoid = (recommend + moreRecommend).map { it.id }.toSet()
            loadRecommendPool(avoid) { swapping = false }
        }
    }

    fun swapSongs() {
        if (songSwapping || songLoading) return
        val unseen = songPool.count { it.key !in shownSongKeys }
        if (songPool.isNotEmpty() && unseen >= 6) {
            pickSongs()
            persistSongs()
        } else {
            songSwapping = true
            loadSongPool { songSwapping = false }
        }
    }

    // 进页面走当日缓存判断（每天第一次才拉新）；同日回前台不拉，
    // 只有跨天回前台才拉新（旧的 90 秒回前台拉新已去掉）
    LaunchedEffect(Unit) { loadInitial() }
    RefreshOnResume(
        shouldRefresh = {
            loadedDate.isNotEmpty() && loadedDate != vm.store.todayKey()
        },
    ) { refreshAll() }

    val cal = Calendar.getInstance()
    val weekDays = listOf("星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六")
    val dateText = "${cal.get(Calendar.MONTH) + 1}月${cal.get(Calendar.DAY_OF_MONTH)}日${weekDays[cal.get(Calendar.DAY_OF_WEEK) - 1]}"

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { refreshAll() },
        modifier = Modifier.fillMaxSize(),
    ) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 190.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(dateText, fontSize = 14.sp, lineHeight = 20.sp, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("今日聆听", fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold, color = c.ink, maxLines = 1)
                }
                GlassCircleButton(Icons.Outlined.Search, "搜索") { vm.setTab(1) }
                Spacer(Modifier.width(10.dp))
                GlassCircleButton(Icons.Outlined.Mic, "听歌识曲") { vm.navigate(ContentRecognize) }
                Spacer(Modifier.width(10.dp))
                GlassCircleButton(Icons.Outlined.Schedule, "最近播放") { vm.navigate(Screen.History) }
            }
            Spacer(Modifier.height(16.dp))
            SegmentedControl(listOf("推荐", "歌单", "电台"), segment) { segment = it }
            Spacer(Modifier.height(16.dp))
        }

        when (segment) {
            0 -> {
                item {
                    // 天气电台卡：首页最上面（头部下方首位），真实天气点按开播
                    Spacer(Modifier.height(4.dp))
                    HomeWeatherCard(vm)
                }
                item {
            // 每日推荐 + 私人 FM 固定入口（天气卡下方、推荐歌曲上方）
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FlymeCard(Modifier.weight(1f), onClick = { vm.navigate(ContentDaily) }) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(c.ink),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "${cal.get(Calendar.DAY_OF_MONTH)}",
                                fontSize = 20.sp, lineHeight = 24.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (c.dark) Color(0xFF111114) else Color.White,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("每日推荐", fontSize = 16.sp, lineHeight = 22.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(2.dp))
                            Text("今日 30 首", fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                FlymeCard(Modifier.weight(1f), onClick = { vm.navigate(ContentFm) }) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(c.inset),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Outlined.Radio, null, tint = c.ink) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("私人 FM", fontSize = 16.sp, lineHeight = 22.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(2.dp))
                            Text("无限续播", fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
                }
                item {
                    SectionHeader(
                        "推荐歌曲", swapBusy = songSwapping,
                        onSwap = { swapSongs() },
                    )
                    if (songStale) StaleNote("网络不佳，显示上次推荐")
                }
                item {
                    when {
                        recSongs.isEmpty() && (songLoading || songSwapping) ->
                            LoadingCard("正在为你挑歌…")
                        recSongs.isEmpty() && songError != null -> EmptyCard(
                            "推荐歌曲没加载出来", "网络恢复后点重试。", "重试",
                        ) { refreshAll() }
                        else -> FlymeCard(Modifier.fillMaxWidth()) {
                            recSongs.forEachIndexed { i, t ->
                                TrackRow(
                                    track = t, coverUrl = vm.coverOf(t),
                                    isFavorite = vm.store.isFavorite(t),
                                    onClick = { vm.player.playClicked(recSongs, t, i) },
                                    onToggleFavorite = { vm.store.toggleFavorite(t) },
                                )
                            }
                        }
                    }
                }
                item {
                    SectionHeader("每日推荐", action = "全部 ›") { vm.navigate(ContentDaily) }
                    val dailyCovers = (newSongs + recSongs).distinctBy { it.key }.take(12)
                    if (dailyCovers.isEmpty()) {
                        if (songLoading) LoadingCard("正在准备今日推荐…")
                    } else {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(dailyCovers, key = { it.key }) { t ->
                                Column(
                                    Modifier.width(104.dp)
                                        .flymeClickable("播放《${t.name}》") {
                                            vm.player.playClicked(dailyCovers, t, dailyCovers.indexOf(t))
                                        },
                                ) {
                                    CoverImage(vm.coverOf(t), t.name, 104, 18)
                                    Spacer(Modifier.height(7.dp))
                                    Text(t.name, fontSize = 14.sp, lineHeight = 20.sp,
                                        fontWeight = FontWeight.SemiBold, color = c.ink,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Spacer(Modifier.height(1.dp))
                                    Text(t.artistText, fontSize = 12.sp, lineHeight = 17.sp, color = c.ink2,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                item {
                    SectionHeader(
                        "为你推荐", swapBusy = swapping,
                        onSwap = { swapRecommend() },
                        action = "歌单广场 ›",
                    ) { vm.navigate(Screen.PlaylistSquare) }
                    if (recommendStale) StaleNote("网络不佳，显示上次推荐")
                }
                item {
                    when {
                        recommend.isEmpty() && (refreshing || swapping) ->
                            LoadingCard("正在加载推荐歌单…")
                        recommend.isEmpty() && recommendError != null -> EmptyCard(
                            "推荐暂时没加载出来", "网络恢复后点重试，歌单会回到这里。", "重试",
                        ) { refreshAll() }
                        else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(recommend, key = { it.id }) { p ->
                                PlaylistCard(p) { vm.navigate(Screen.PlaylistDetail(p)) }
                            }
                        }
                    }
                }
                if (moreRecommend.isNotEmpty()) {
                    item {
                        SectionHeader(
                            "更多推荐歌单",
                            action = "歌单广场 ›",
                        ) { vm.navigate(Screen.PlaylistSquare) }
                    }
                    item {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(moreRecommend, key = { it.id }) { p ->
                                PlaylistCard(p) { vm.navigate(Screen.PlaylistDetail(p)) }
                            }
                        }
                    }
                }
                item {
                    // 今日电台 / AI 为你开播：心情场景一键开播（真实歌曲池抽队列）
                    val hour = cal.get(Calendar.HOUR_OF_DAY)
                    val scene = when (hour) {
                        in 5..9 -> "清晨元气" to "用一首轻快的歌打开今天"
                        in 10..13 -> "上午专注" to "不打扰的背景律动"
                        in 14..17 -> "午后慵懒" to "咖啡和阳光的味道"
                        in 18..22 -> "夜晚治愈" to "把一天慢慢放下"
                        else -> "深夜安静" to "陪你到睡意来临"
                    }
                    FlymeCard(Modifier.fillMaxWidth(), radius = 28) {
                        Column(Modifier.padding(20.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("今日电台", fontSize = 15.sp, lineHeight = 19.sp, color = c.ink2)
                                    Text(scene.first, fontSize = 28.sp, lineHeight = 34.sp,
                                        fontWeight = FontWeight.Bold, color = c.ink)
                                    Text(scene.second, fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
                                }
                                Box(
                                    Modifier.size(56.dp)
                                        .flymeClickable("AI 为你开播") {
                                            val poolSongs = (recSongs + newSongs + songPool)
                                                .distinctBy { it.key }.shuffled()
                                            if (poolSongs.isNotEmpty()) {
                                                vm.player.playClicked(poolSongs, poolSongs.first(), 0)
                                                vm.toast("今日电台开播")
                                            } else vm.navigate(ContentFm)
                                        }
                                        .shadow(10.dp, androidx.compose.foundation.shape.CircleShape,
                                            ambientColor = Color(0x2E111114), spotColor = Color(0x2E111114))
                                        .clip(androidx.compose.foundation.shape.CircleShape)
                                        .background(c.ink),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    FineIcon(FineGlyph.Play, if (c.dark) Color(0xFF111114) else Color.White,
                                        Modifier.size(24.dp))
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(listOf("清晨", "专注", "治愈", "运动", "伤感", "睡前")) { mood ->
                                    Box(
                                        Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
                                            .flymeClickable("$mood 场景开播") {
                                                val poolSongs = (recSongs + newSongs + songPool)
                                                    .distinctBy { it.key }.shuffled()
                                                if (poolSongs.isNotEmpty()) {
                                                    vm.player.playClicked(poolSongs, poolSongs.first(), 0)
                                                    vm.toast("$mood 电台开播")
                                                } else vm.navigate(Screen.Ai)
                                            }
                                            .padding(horizontal = 14.dp, vertical = 8.dp),
                                    ) {
                                        Text(mood, fontSize = 14.sp, lineHeight = 18.sp,
                                            fontWeight = FontWeight.SemiBold, color = c.ink)
                                    }
                                }
                                item {
                                    Box(
                                        Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
                                            .flymeClickable("让 AI 为你开播") { vm.navigate(Screen.Ai) }
                                            .padding(horizontal = 14.dp, vertical = 8.dp),
                                    ) {
                                        Text("AI 为你开播 ›", fontSize = 14.sp, lineHeight = 18.sp,
                                            fontWeight = FontWeight.SemiBold, color = c.ink)
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    // 一句话点歌：场景描述直接组队列开播（真实搜索）
                    SceneRadioCard(vm)
                    Spacer(Modifier.height(4.dp))
                }
                item { SectionTitle("AI 助手") }
                item {
                    FlymeCard(Modifier.fillMaxWidth(), onClick = { vm.navigate(Screen.Ai) }) {
                        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(c.inset),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Outlined.AutoAwesome, null, tint = c.ink) }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text("聊聊你的音乐品味", fontSize = 17.sp, lineHeight = 22.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink)
                                Text("根据你的聆听记录生成小结与推荐", fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
                            }
                            Text("›", fontSize = 22.sp, lineHeight = 28.sp, color = c.ink3)
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(16.dp))
                    SceneTogetherHomeEntry(vm)
                    BirthdayHomeCard(vm) { vm.navigate(BatchBBirthday) }
                }
            }
            1 -> {
                item {
                    SectionHeader(
                        "推荐歌单", swapBusy = swapping,
                        onSwap = { swapRecommend() },
                        action = "歌单广场 ›",
                    ) { vm.navigate(Screen.PlaylistSquare) }
                    if (recommendStale) StaleNote("网络不佳，显示上次推荐")
                }
                if (recommend.isEmpty() && (refreshing || swapping)) item { LoadingCard() }
                else if (recommend.isEmpty() && recommendError != null) item {
                    EmptyCard("推荐暂时没加载出来", "网络恢复后点重试，歌单会回到这里。", "重试") { refreshAll() }
                } else {
                    items((recommend + moreRecommend).chunked(2)) { row ->
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            row.forEach { p ->
                                Box(Modifier.weight(1f)) {
                                    PlaylistCard(p, fill = true) { vm.navigate(Screen.PlaylistDetail(p)) }
                                }
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(12.dp))
                    FlymeCard(Modifier.fillMaxWidth(), onClick = { vm.navigate(ContentImportExport) }) {
                        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(c.inset),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Outlined.SwapHoriz, null, tint = c.ink) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("歌单导入导出", fontSize = 16.sp, lineHeight = 20.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink)
                                Text("链接导入网易/QQ 歌单 · JSON/M3U · 备份恢复",
                                    fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                            }
                            Text("›", fontSize = 22.sp, lineHeight = 28.sp, color = c.ink3)
                        }
                    }
                }
                item { SectionTitle("我的歌单") }
                if (userPlaylists.isEmpty() && saved.isEmpty()) {
                    item { EmptyCard("还没有歌单", "在「我的」里新建，或收藏在线歌单。") }
                } else {
                    items(userPlaylists) { p ->
                        FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp),
                            onClick = { vm.navigate(Screen.UserPlaylistDetail(p.id)) }) {
                            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                CoverImage("", p.name, 52, 12)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(p.name, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                                    Text("${p.tracks.size} 首", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                                }
                                Text("›", fontSize = 22.sp, lineHeight = 28.sp, color = c.ink3)
                            }
                        }
                    }
                    items(saved) { p ->
                        FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp),
                            onClick = { vm.navigate(Screen.PlaylistDetail(p)) }) {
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
            }
            else -> {
                item { SectionTitle("官方榜单", "排行榜 ›") { vm.navigate(Screen.Charts) } }
                if (toplists.isEmpty()) item { LoadingCard("正在加载榜单…") }
                else items(toplists.take(10)) { p ->
                    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        onClick = { vm.navigate(Screen.PlaylistDetail(p)) }) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            CoverImage(p.coverUrl, p.name, 52, 12)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.name, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                                Text("播放 ${formatCount(p.playCount)}", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                            }
                            Text("›", fontSize = 22.sp, lineHeight = 28.sp, color = c.ink3)
                        }
                    }
                }
                item { SectionTitle("每日新歌") }
                if (newSongs.isEmpty() && songError != null) item {
                    EmptyCard("新歌没加载出来", "网络恢复后点重试。", "重试") { refreshAll() }
                }
                else if (newSongs.isEmpty()) item { LoadingCard("正在加载新歌…") }
                else item {
                    FlymeCard(Modifier.fillMaxWidth()) {
                        newSongs.take(10).forEachIndexed { i, t ->
                            TrackRow(
                                track = t, coverUrl = vm.coverOf(t),
                                isFavorite = vm.store.isFavorite(t),
                                onClick = { vm.player.playClicked(newSongs, t, i) },
                                onToggleFavorite = { vm.store.toggleFavorite(t) },
                            )
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
fun StatTile(label: String, value: String, unit: String, modifier: Modifier = Modifier) {
    val c = LocalFlyme.current
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(c.inset).padding(14.dp),
    ) {
        Text(label, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, fontSize = 24.sp, lineHeight = 31.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
            Spacer(Modifier.width(2.dp))
            Text(unit, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}

@Composable
fun PlaylistCard(p: PlaylistSummary, fill: Boolean = false, onClick: () -> Unit) {
    val c = LocalFlyme.current
    FlymeCard(if (fill) Modifier.fillMaxWidth() else Modifier.width(150.dp), onClick = onClick) {
        Column(Modifier.padding(12.dp)) {
            CoverImage(p.coverUrl, p.name, if (fill) 150 else 126, 16)
            Spacer(Modifier.height(10.dp))
            Text(p.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.ink,
                maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 21.sp)
            Text(
                if (p.playCount > 0) "播放 ${formatCount(p.playCount)}" else "${p.trackCount} 首",
                fontSize = 12.sp, lineHeight = 17.sp, color = c.ink3,
            )
        }
    }
}
