package com.xthlove.flymemusic.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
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

/** 时段场景（改版第1处）：天气压成一行后，场景入口接管主推与歌单加权。 */
private data class DayScene(val label: String, val line: String, val keywords: List<String>)

private val dayScenes = listOf(
    DayScene("清晨", "用一首轻快的歌打开今天", listOf("清晨", "早上", "早安", "晨间", "通勤", "元气", "起床")),
    DayScene("午后", "咖啡和阳光的味道", listOf("午后", "下午", "咖啡", "慵懒", "放松", "学习", "专注")),
    DayScene("夜晚", "把一天慢慢放下", listOf("夜晚", "晚上", "晚安", "治愈", "放松", "微醺")),
    DayScene("深夜", "陪你到睡意来临", listOf("深夜", "失眠", "晚安", "安静", "治愈")),
)

private fun sceneIndexForHour(hour: Int): Int = when (hour) {
    in 5..9 -> 0
    in 10..17 -> 1
    in 18..22 -> 2
    else -> 3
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
            Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.insetBrush())
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) {
                FlymeLoadingIndicator(
                    Modifier.size(14.dp), color = c.ink2, strokeWidth = 2.dp,
                )
            } else {
                Icon(Icons.Outlined.Refresh, null, tint = c.ink2, modifier = Modifier.size(15.dp))
            }
            Spacer(Modifier.width(5.dp))
            Text(label, style = FlymeType.caption,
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
    compactTop: Boolean = false,
    onAction: (() -> Unit)? = null,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(
            top = if (compactTop) 18.dp else FlymeTokens.sectionGap,
            bottom = FlymeTokens.cardGap,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = FlymeType.section, fontWeight = FontWeight.SemiBold,
            color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f))
        if (onSwap != null) SwapPillButton(swapBusy, onClick = onSwap)
        if (action != null && onAction != null) {
            Box(
                Modifier.minTouchTarget()
                    .flymeClickable("$title：$action", onClick = onAction)
                    .padding(start = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                        .background(c.insetBrush())
                        .padding(start = 13.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(action.removeSuffix("›").trimEnd(), style = FlymeType.caption,
                        fontWeight = FontWeight.SemiBold, color = c.ink2)
                    FlymeChevron(size = 15, color = c.ink3)
                }
            }
        }
    }
}

/** 拉新失败但有旧数据时的小字标注，不打断浏览。 */
@Composable
private fun StaleNote(text: String) {
    val c = LocalFlyme.current
    Row(
        Modifier.padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.CloudOff, null, tint = c.ink3, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(5.dp))
        Text(text, style = FlymeType.micro, color = c.ink3)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    var segment by remember { mutableIntStateOf(0) }
    // 改版第1处：时段场景（默认按当前时段，可手动切换）
    var sceneIndex by remember {
        mutableIntStateOf(sceneIndexForHour(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)))
    }
    val events by vm.store.events.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    val saved by vm.store.savedPlaylists.collectAsState()
    val scope = rememberCoroutineScope()
    val online = LocalOnline.current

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
    var toplistLoading by remember { mutableStateOf(false) }
    var toplistError by remember { mutableStateOf<String?>(null) }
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
        if (dayScenes[sceneIndex].keywords.any { it in text }) w += 2.0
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
                val freshPool = vm.netease.recommendPool()
                    .filter { vm.store.isSourceEnabled(it.source) }
                // 成功但空池子也要落到错误卡给重试，不能留一片空白
                if (freshPool.isEmpty()) {
                    throw IllegalStateException("推荐暂时没加载出来")
                }
                applyPool(freshPool, avoidIds)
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
        if (toplistLoading) return
        toplistLoading = true
        scope.launch {
            try {
                toplists = vm.netease.toplists()
                vm.store.saveDailyDiscover(toplists = toplists)
                toplistError = null
            } catch (e: Exception) {
                // 失败必须落到错误态，不能让榜单区无限骨架
                if (toplists.isEmpty()) {
                    toplistError = e.message ?: "榜单暂时没加载出来"
                }
            } finally {
                toplistLoading = false
            }
        }
    }

    /**
     * 整页拉新并覆盖当日缓存：下拉刷新 / 错误卡重试 / 跨天回前台走这里，
     * 旧内容保留不闪烁。手动刷新不受每日一次限制。
     */
    fun refreshAll() {
        if (!online) {
            // 离线不发请求、不刷错误卡；全局横幅已指路离线/本地
            vm.toast("当前离线，联网后推荐会自动回来")
            return
        }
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
            if (online) refreshAll()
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
        // 只补缺失板块，已缓存的同日不重复拉；离线只展示缓存不补拉
        if (!online) return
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
    LaunchedEffect(online) {
        if (online && loadedDate.isNotEmpty() &&
            recommend.isEmpty() && recSongs.isEmpty() && toplists.isEmpty()
        ) {
            loadInitial()
        }
    }
    RefreshOnResume(
        shouldRefresh = {
            loadedDate.isNotEmpty() && loadedDate != vm.store.todayKey()
        },
    ) { refreshAll() }

    val cal = Calendar.getInstance()
    val weekDays = listOf("星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六")
    val dateText = "${cal.get(Calendar.MONTH) + 1}月${cal.get(Calendar.DAY_OF_MONTH)}日${weekDays[cal.get(Calendar.DAY_OF_WEEK) - 1]}"

    // 下拉刷新唱片（动效 15）：指示器换实体唱片，跟手浮现转动、
    // 刷新中持续转、完成收起；触发仍走真实 refreshAll（整页拉新
    // 覆盖当日缓存），松手未过阈值不触发，与旧行为一致。
    val motionIntensity = rememberFlymeMotionIntensity()
    // 小样 Anime.js stagger：推荐歌曲行错峰入场已播登记，
    // 滚动重组不重播，换一批新歌才再播
    val recStaggerRegistry = remember { mutableSetOf<Any>() }
    val pullState = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { refreshAll() },
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            VinylPullRefreshIndicator(
                fraction = pullState.distanceFraction,
                refreshing = refreshing,
                intensity = motionIntensity,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        },
    ) {
    LazyColumn(
        state = rememberTabListState(vm), // 重按发现 Tab 回顶部
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 190.dp),
    ) {
        item {
            // 定稿：天气横条在首页最上；标题行压缩，首屏尽量见歌
            HomeWeatherCard(vm)
            // 大字留白（借编辑排版语言，不抄版式）：日期作 kicker 拉开字距，
            // 标题放大一档并收紧行高，标题与分段之间留足呼吸，首屏仍见歌。
            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        dateText,
                        style = FlymeType.micro.copy(letterSpacing = 1.2.sp),
                        color = c.ink3, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.discover_today),
                        style = FlymeType.display.copy(
                            fontSize = (FlymeType.display.fontSize.value * 1.14f).sp,
                            lineHeight = (FlymeType.display.fontSize.value * 1.22f).sp,
                            letterSpacing = (-0.6).sp,
                        ),
                        fontWeight = FontWeight.Bold, color = c.ink, maxLines = 1,
                    )
                }
                GlassCircleButton(Icons.Outlined.Search, "搜索") { vm.openLibrarySearch() }
                Spacer(Modifier.width(4.dp))
                GlassCircleButton(Icons.Outlined.Mic, "听歌识曲") { vm.navigate(ContentRecognize) }
                Spacer(Modifier.width(4.dp))
                GlassCircleButton(Icons.Outlined.Schedule, "最近播放") { vm.navigate(Screen.History) }
            }
            Spacer(Modifier.height(18.dp))
            SegmentedControl(listOf("推荐", "歌单", "电台"), segment) { segment = it }
            Spacer(Modifier.height(16.dp))
        }
        if (!online && recommend.isEmpty() && recSongs.isEmpty() &&
            newSongs.isEmpty() && toplists.isEmpty()
        ) {
            item {
                EmptyState(
                    "离线也能听",
                    "在线推荐联网后自动回来；现在可以听已下载的歌，" +
                        "或打开本地音乐。",
                    icon = Icons.Outlined.CloudOff,
                    action = "听离线歌曲",
                ) { vm.navigate(Screen.Downloads) }
                Spacer(Modifier.height(12.dp))
                FlymeCard(
                    Modifier.fillMaxWidth(),
                    onClick = { vm.navigate(Screen.LocalMusic) },
                    clickLabel = "打开本地音乐",
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.LibraryMusic, null, tint = c.ink,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "本地音乐", style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                "手机里的歌，不用网", style = FlymeType.caption,
                                color = c.ink2,
                            )
                        }
                        FlymeChevron()
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }

        when (segment) {
            0 -> {
                item {
                    // 改版第1处：时段场景入口（天气已压成顶部一行横条）。
                    // 切换场景真实影响：主推歌曲挑选 + 歌单加权重抽 + 今日电台文案/波形。
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        dayScenes.forEachIndexed { idx, sc ->
                            val selected = idx == sceneIndex
                            Box(
                                Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                    .background(if (selected) c.selectedBrush(tint) else c.insetBrush())
                                    .flymeClickable("${sc.label}场景") {
                                        if (idx != sceneIndex) {
                                            sceneIndex = idx
                                            if (pool.isNotEmpty()) {
                                                recommend = pickPlaylists(
                                                    12, moreRecommend.map { it.id }.toSet(),
                                                )
                                                moreRecommend = pickPlaylists(
                                                    12, recommend.map { it.id }.toSet(),
                                                )
                                                persistPlaylists()
                                            }
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 9.dp),
                            ) {
                                Text(
                                    sc.label, style = FlymeType.label,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) c.onInk else c.ink2,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    // 改版第2处：大封面主推卡（真实封面/真实歌曲，点按即播）。
                    // 主推按场景关键词在歌曲池里挑，挑不到按场景序号轮换，绝不编歌。
                    val heroPool = (recSongs + newSongs + songPool).distinctBy { it.key }
                    val hero = heroPool.firstOrNull { t ->
                        dayScenes[sceneIndex].keywords.any { k ->
                            k in t.name || k in t.album
                        }
                    } ?: heroPool.getOrNull(sceneIndex % maxOf(heroPool.size, 1))
                    if (hero != null) {
                        val heroIndex = heroPool.indexOf(hero)
                        FlymeCard(
                            Modifier.fillMaxWidth(),
                            radius = FlymeTokens.radiusHero.value.toInt(),
                            onClick = { vm.player.playClicked(heroPool, hero, heroIndex) },
                            clickLabel = "播放主推《${hero.name}》，${hero.artistText}",
                        ) {
                            Row(
                                Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CoverImage(
                                    vm.coverOf(hero), hero.name, 112,
                                    FlymeTokens.radiusCoverLarge.value.toInt(),
                                )
                                Spacer(Modifier.width(16.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "${dayScenes[sceneIndex].label}主推",
                                        style = FlymeType.caption,
                                        fontWeight = FontWeight.SemiBold, color = c.emerald,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        hero.name, style = FlymeType.sheetTitle,
                                        fontWeight = FontWeight.Bold, color = c.ink,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        hero.artistText, style = FlymeType.caption,
                                        color = c.ink2, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            Modifier.size(40.dp)
                                                .clip(androidx.compose.foundation.shape.CircleShape)
                                                .background(c.selectedBrush(tint)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            FineIcon(
                                                FineGlyph.Play, c.onInk,
                                                Modifier.size(20.dp),
                                            )
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            dayScenes[sceneIndex].line,
                                            style = FlymeType.caption, color = c.ink2,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    // 每日推荐 + 私人 FM 入口保留（压缩成一行小卡，主推在上）
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FlymeCard(Modifier.weight(1f), onClick = { vm.navigate(ContentDaily) }) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier.size(44.dp).clip(RoundedCornerShape(FlymeTokens.radiusTile)).background(c.selectedBrush(tint)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "${cal.get(Calendar.DAY_OF_MONTH)}",
                                        style = FlymeType.sheetTitle,
                                        fontWeight = FontWeight.Bold,
                                        color = c.onInk,
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.discover_daily), style = FlymeType.cardTitle,
                                        fontWeight = FontWeight.SemiBold, color = c.ink,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Spacer(Modifier.height(2.dp))
                                    Text("今日 30 首", style = FlymeType.caption, color = c.ink2,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        FlymeCard(Modifier.weight(1f), onClick = { vm.navigate(ContentFm) }) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier.size(44.dp).clip(RoundedCornerShape(FlymeTokens.radiusTile)).background(c.insetBrush()),
                                    contentAlignment = Alignment.Center,
                                ) { Icon(Icons.Outlined.Radio, null, tint = c.ink) }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.discover_fm), style = FlymeType.cardTitle,
                                        fontWeight = FontWeight.SemiBold, color = c.ink,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Spacer(Modifier.height(2.dp))
                                    Text("无限续播", style = FlymeType.caption, color = c.ink2,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                item {
                    SectionHeader(
                        "推荐歌曲", swapBusy = songSwapping,
                        onSwap = { swapSongs() }, compactTop = true,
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
                        // 离线首启等空且无错误：也不能渲染一张空卡
                        recSongs.isEmpty() -> EmptyCard(
                            "推荐歌曲还没来",
                            if (online) "点重试再拉一次。" else "联网后点重试，推荐会自动回来。",
                            "重试",
                        ) { refreshAll() }
                        else -> FlymeCard(Modifier.fillMaxWidth()) {
                            recSongs.forEachIndexed { i, t ->
                                key("${t.key}:$i") {
                                    StaggerEntrance(
                                        key = "rec:${t.key}",
                                        index = i,
                                        intensity = motionIntensity,
                                        registry = recStaggerRegistry,
                                    ) {
                                        TrackRow(
                                            track = t, coverUrl = vm.coverOf(t),
                                            isFavorite = vm.store.isFavorite(t),
                                            rank = i + 1,
                                            onClick = { vm.player.playClicked(recSongs, t, i) },
                                            onToggleFavorite = { vm.store.toggleFavorite(t) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    SectionHeader("今日值得听", action = "全部") { vm.navigate(ContentDaily) }
                    val dailyCovers = (newSongs + recSongs).distinctBy { it.key }.take(12)
                    if (dailyCovers.isEmpty()) {
                        // 空且不在加载：给重试出路，不留只有标题的空板块
                        if (songLoading || songSwapping) {
                            LoadingCard("正在准备今日推荐…")
                        } else {
                            EmptyCard(
                                "今日推荐没加载出来",
                                "网络恢复后点重试，歌会回到这里。",
                                "重试",
                            ) { refreshAll() }
                        }
                    } else {
                        DailyExpandedCard(
                            tracks = dailyCovers,
                            coverOf = { vm.coverOf(it) },
                            dayOfMonth = cal.get(Calendar.DAY_OF_MONTH),
                            onPlayTrack = { t, i -> vm.player.playClicked(dailyCovers, t, i) },
                            onPlayAll = {
                                dailyCovers.firstOrNull()?.let {
                                    vm.player.playClicked(dailyCovers, it, 0)
                                }
                            },
                            onOpenAll = { vm.navigate(ContentDaily) },
                        )
                    }
                }
                item {
                    SectionHeader(
                        "为你推荐", swapBusy = swapping,
                        onSwap = { swapRecommend() },
                        action = "歌单广场",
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
                        recommend.isEmpty() -> EmptyCard(
                            "推荐歌单还没来",
                            if (online) "点重试再拉一次。" else "联网后点重试，歌单会自动回来。",
                            "重试",
                        ) { refreshAll() }
                        else -> FanDeckPlaylists(
                            playlists = recommend,
                            onOpen = { vm.navigate(Screen.PlaylistDetail(it)) },
                        )
                    }
                }
                if (moreRecommend.isNotEmpty()) {
                    item {
                        SectionHeader(
                            "换个口味",
                            action = "歌单广场",
                        ) { vm.navigate(Screen.PlaylistSquare) }
                    }
                    item {
                        // 第二排用小卡，与首排大卡拉开层级，不再两排一个样
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(moreRecommend, key = { it.id }) { p ->
                                PlaylistCard(p, compact = true) {
                                    vm.navigate(Screen.PlaylistDetail(p))
                                }
                            }
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(FlymeTokens.sectionGap))
                    // 今日电台 / AI 为你开播：心情场景一键开播（真实歌曲池抽队列）
                    val scene = dayScenes[sceneIndex].label to dayScenes[sceneIndex].line
                    FlymeCard(Modifier.fillMaxWidth(), radius = FlymeTokens.radiusHero.value.toInt()) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("今日电台", style = FlymeType.caption, color = c.ink2)
                                    Text(scene.first, style = FlymeType.section,
                                        fontWeight = FontWeight.Bold, color = c.ink)
                                    Text(scene.second, style = FlymeType.caption, color = c.ink2)
                                }
                                Box(
                                    Modifier.size(52.dp)
                                        .flymeClickable("AI 为你开播") {
                                            val poolSongs = (recSongs + newSongs + songPool)
                                                .distinctBy { it.key }.shuffled()
                                            if (poolSongs.isNotEmpty()) {
                                                vm.player.playClicked(poolSongs, poolSongs.first(), 0)
                                                vm.toast("今日电台开播")
                                            } else vm.navigate(ContentFm)
                                        }
                                        .clip(androidx.compose.foundation.shape.CircleShape)
                                        .background(c.selectedBrush(tint)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    FineIcon(FineGlyph.Play, c.onInk,
                                        Modifier.size(24.dp))
                                }
                            }
                            // 小样波形描边：时段场景变化时重描一次
                            WaveformDrawIn(
                                key = "radio:${scene.first}",
                                color = c.accentColor(tint),
                                intensity = motionIntensity,
                                modifier = Modifier.fillMaxWidth().height(28.dp)
                                    .padding(top = 6.dp),
                            )
                            Spacer(Modifier.height(12.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(listOf("清晨", "专注", "治愈", "运动", "伤感", "睡前")) { mood ->
                                    Box(
                                        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.insetBrush())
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
                                        Text(mood, style = FlymeType.label,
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
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(48.dp).clip(RoundedCornerShape(FlymeTokens.radiusInner)).background(c.insetBrush()),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Outlined.AutoAwesome, null, tint = c.ink) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("聊聊你的音乐品味", style = FlymeType.cardTitle,
                                    fontWeight = FontWeight.SemiBold, color = c.ink)
                                Text("根据你的聆听记录生成小结与推荐", style = FlymeType.caption, color = c.ink2)
                            }
                            FlymeChevron()
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(12.dp))
                    SceneTogetherHomeEntry(vm)
                    CommunityHomeEntry(vm)
                    BirthdayHomeCard(vm) { vm.navigate(BatchBBirthday) }
                }
            }
            1 -> {
                item {
                    SectionHeader(
                        "推荐歌单", swapBusy = swapping,
                        onSwap = { swapRecommend() },
                        action = "歌单广场",
                    ) { vm.navigate(Screen.PlaylistSquare) }
                    if (recommendStale) StaleNote("网络不佳，显示上次推荐")
                }
                if (recommend.isEmpty() && (refreshing || swapping)) item { LoadingCard() }
                else if (recommend.isEmpty() && recommendError != null) item {
                    EmptyCard("推荐暂时没加载出来", "网络恢复后点重试，歌单会回到这里。", "重试") { refreshAll() }
                } else {
                    // 改版第3处：横滑扇形歌单（复用已有扇形组件）
                    item {
                        FanDeckPlaylists(
                            playlists = recommend,
                            onOpen = { vm.navigate(Screen.PlaylistDetail(it)) },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    items((recommend.drop(7) + moreRecommend).chunked(2)) { row ->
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
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(48.dp).clip(RoundedCornerShape(FlymeTokens.radiusTile)).background(c.insetBrush()),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Outlined.SwapHoriz, null, tint = c.ink) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("歌单导入导出", style = FlymeType.cardTitle,
                                    fontWeight = FontWeight.SemiBold, color = c.ink)
                                Text("链接导入网易/QQ 歌单 · JSON/M3U · 备份恢复",
                                    style = FlymeType.caption, color = c.ink2)
                            }
                            FlymeChevron()
                        }
                    }
                }
                item { SectionTitle("我的歌单") }
                if (userPlaylists.isEmpty() && saved.isEmpty()) {
                    item { EmptyCard("还没有歌单", "在「我的」里新建，或收藏在线歌单。") }
                } else {
                    items(userPlaylists) { p ->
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
                    items(saved) { p ->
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
            else -> {
                item { SectionTitle("官方榜单", "排行榜") { vm.navigate(Screen.Charts) } }
                if (toplists.isEmpty() && toplistLoading) item {
                    LoadingCard("正在加载榜单…")
                } else if (toplists.isEmpty()) item {
                    // 失败/未加载都给真实重试，不再无限骨架
                    EmptyCard(
                        "榜单没加载出来",
                        toplistError ?: "网络恢复后点重试，榜单会回到这里。",
                        "重试",
                    ) { loadToplists() }
                } else items(toplists.take(10)) { p ->
                    PlaylistListRow(
                        title = p.name,
                        subtitle = "播放 ${formatCount(p.playCount)}",
                        clickLabel = "打开榜单《${p.name}》",
                        onClick = { vm.navigate(Screen.PlaylistDetail(p)) },
                    ) {
                        CoverImage(p.coverUrl, p.name, 52,
                            FlymeTokens.radiusCover.value.toInt())
                    }
                }
                item { SectionTitle("每日新歌") }
                if (newSongs.isEmpty() && songError != null) item {
                    EmptyCard("新歌没加载出来", "网络恢复后点重试。", "重试") { refreshAll() }
                }
                else if (newSongs.isEmpty() && (songLoading || songSwapping)) item {
                    LoadingCard("正在加载新歌…")
                } else if (newSongs.isEmpty()) item {
                    EmptyCard("新歌没加载出来", "网络恢复后点重试。", "重试") { refreshAll() }
                }
                else item {
                    FlymeCard(Modifier.fillMaxWidth()) {
                        newSongs.take(10).forEachIndexed { i, t ->
                            key("${t.key}:$i") {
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
}

@Composable
fun StatTile(label: String, value: String, unit: String, modifier: Modifier = Modifier) {
    val c = LocalFlyme.current
    Column(
        modifier.clip(RoundedCornerShape(FlymeTokens.radiusInner)).background(c.insetBrush()).padding(12.dp),
    ) {
        Text(label, style = FlymeType.caption, color = c.ink2)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = FlymeType.stat, fontWeight = FontWeight.SemiBold, color = c.ink)
            Spacer(Modifier.width(2.dp))
            Text(unit, style = FlymeType.caption, color = c.ink2, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}

@Composable
fun PlaylistCard(
    p: PlaylistSummary,
    fill: Boolean = false,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    // 封面随卡内宽正方形（fillWidth），不再写死 150dp 在窄屏网格里溢出
    FlymeCard(
        when {
            fill -> Modifier.fillMaxWidth()
            compact -> Modifier.width(118.dp)
            else -> Modifier.width(150.dp)
        },
        onClick = onClick,
    ) {
        Column(Modifier.padding(12.dp)) {
            CoverImage(
                p.coverUrl, p.name, if (compact) 98 else 126,
                FlymeTokens.radiusCoverLarge.value.toInt(), fillWidth = true,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                p.name, style = FlymeType.body, fontWeight = FontWeight.SemiBold,
                color = c.ink, maxLines = if (compact) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                if (p.playCount > 0) "播放 ${formatCount(p.playCount)}" else "${p.trackCount} 首",
                style = FlymeType.micro, color = c.ink3, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
