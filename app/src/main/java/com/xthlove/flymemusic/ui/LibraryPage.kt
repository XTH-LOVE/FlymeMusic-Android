package com.xthlove.flymemusic.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.ContentApi
import com.xthlove.flymemusic.data.guestMode
import com.xthlove.flymemusic.data.privatePlaylistIds
import com.xthlove.flymemusic.data.DownloadManager
import com.xthlove.flymemusic.data.DownloadStatus
import com.xthlove.flymemusic.data.PlaylistSummary
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.TrackIdentity
import com.xthlove.flymemusic.data.evaluateSmartPlaylist
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 曲库（0.3.0 D 批重做）：
 * - 搜索做实：歌曲/歌手/专辑/歌单分区 + 分页加载；歌曲「全部」
 *   合并全部已开启音源（网易/QQ/Joox + 本地 Go 的酷狗/酷我/
 *   咪咕/汽水/B站/5sing），单源失败只标注不整批失败；
 *   歌手/专辑/歌单分区走网易云官方 cloudsearch（详情页同口径）。
 * - 搜索只搜在线音源：不再带「我的收藏与本地」段（收藏/本地
 *   在我的页与本地音乐页找），结果区不被本地命中占首屏。
 * - 首屏减负：筛选胶囊收敛一行横滑（默认只露常用 + 更多展开），
 *   热搜默认 5 条可展开，我的歌单/智能歌单/最近使用/入口分组。
 * - 离线筛选：已下载 + 播放缓存 + 本地导入，断网可播的都在这。
 */
// 单源筛选跟随设置开关（2026-12-20 用户反馈后改为跟随开关：
// 旧版只给全部/网易云/QQ/Joox，设置里开启酷狗/酷我/咪咕等后
// 搜索页不出现对应按钮，用户以为没生效）。filters 已按
// isSourceEnabled 过滤，开启哪个平台就出现哪个按钮，平台按钮
// 多了在胶囊行横滑即可。收藏/本地/离线不占搜索筛选（我的页
// 与本地音乐/下载页有入口）；「全部」合并全部已开启音源搜索。
// 其后追加导入 LX 脚本声明的子源平台（LX·QQ音乐/LX·酷狗音乐…，
// 音源管理里逐平台开关），单选时按该平台搜曲库、播放走脚本取链；
// 不并入「全部」（与平台结果重复、去重会把 LX 条目挤掉）。
private val SOURCE_FILTERS = listOf(
    "全部" to "all", "网易云" to "netease", "QQ" to "qq", "Joox" to "joox",
    "酷狗" to "kugou", "酷我" to "kuwo", "咪咕" to "migu",
    "汽水" to "soda", "B站" to "bilibili", "5sing" to "fivesing",
)
private val NETWORK_SOURCES = listOf(
    "netease", "qq", "joox", "kugou", "kuwo", "migu",
    "soda", "bilibili", "fivesing",
)
private val LOCAL_FILTERS = emptySet<String>() // 收藏/本地/离线筛选已移除

/**
 * 「全部」搜索排序（用户定）：网易云优先，其余按 NETWORK_SOURCES 顺序。
 * 同名同歌手跨源去重时保留排序靠前的那条（即网易云优先保留）。
 */
private fun allSearchRank(source: String): Int =
    NETWORK_SOURCES.indexOf(source).let { if (it < 0) NETWORK_SOURCES.size else it }

private fun normSongText(s: String): String = s.lowercase()
    .replace(Regex("[\\s\\p{Punct}·・、，,。．.\\-—_~～!！?？:：;；'\"“”‘’()（）\\[\\]【】]"), "")

/** 版本标记：同名同歌手但版本不同（Live/伴奏/重录…）绝不互相吞。 */
private val VERSION_TAGS = listOf(
    "live", "remix", "伴奏", "纯音乐", "instrumental", "acoustic",
    "demo", "重录", "翻唱", "cover", "dj", "sped", "slowed",
    "现场", "演唱会", "钢琴版", "吉他版", "女声版", "男声版",
)

private fun versionTags(t: Track): Set<String> {
    val text = normSongText(t.name + " " + t.album)
    return VERSION_TAGS.filter { it in text }.toSet()
}

/**
 * 「全部」跨源同歌判定：歌名+首位歌手归一化一致、版本标记一致，
 * 且时长不冲突（两边都已知时差 ≤12 秒；差得远的是不同版本/
 * 现场版，保留两条）。旧版只认歌名+歌手，同名同歌手的
 * Live/伴奏/重录版会被网易原版吞掉。
 */
private fun isSameSongVersion(a: Track, b: Track): Boolean {
    fun firstArtist(t: Track) = t.artists.firstOrNull()
        ?.split("/", "&", "、", ",")?.firstOrNull().orEmpty()
    if (normSongText(a.name) != normSongText(b.name)) return false
    val artistA = normSongText(firstArtist(a))
    val artistB = normSongText(firstArtist(b))
    if (artistA.isBlank() || artistA != artistB) return false
    if (versionTags(a) != versionTags(b)) return false
    if (a.durationMs > 0 && b.durationMs > 0 &&
        kotlin.math.abs(a.durationMs - b.durationMs) > 12_000
    ) return false
    return true
}

/** 跨源去重保首个（调用方先按网易优先排序，保留的即网易那条）。 */
private fun dedupCrossSource(tracks: List<Track>): List<Track> {
    val out = ArrayList<Track>(tracks.size)
    for (t in tracks) {
        if (out.none { TrackIdentity.sameSong(it, t) || isSameSongVersion(it, t) }) {
            out.add(t)
        }
    }
    return out
}
private const val SONG_PAGE_SIZE = 30
private const val PART_PAGE_SIZE = 20

private val PARTITIONS = listOf(
    "all" to "全部", "songs" to "歌曲", "artists" to "歌手",
    "albums" to "专辑", "playlists" to "歌单",
)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun LibraryPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val content = rememberContentStore()

    var query by remember { mutableStateOf("") }
    // 动效 21 · 搜索框展开：聚焦态驱动图标位移/取消钮滑入/历史区展开
    var searchFocused by remember { mutableStateOf(false) }
    val motionIntensity = rememberFlymeMotionIntensity()
    val motionAmp = FlymeMotion.amplitude(motionIntensity)
    val searchIconShift by animateFloatAsState(
        if (searchFocused) -14f * motionAmp else 0f,
        FlymeMotion.springExpand(motionIntensity > 0),
        label = "searchIconShift",
    )
    val settingsVer by vm.store.settingsVersion.collectAsState()
    // LX 子源筛选：已启用脚本声明且未被逐平台关掉的子源平台。
    // 脚本导入后若还没初始化过（sources 为空），进页自动初始化一次，
    // 否则子源平台永远不出现在搜索选项里（真机反馈）。
    val lxManager = remember {
        com.xthlove.flymemusic.plugin.LxSourceManager.get(context)
    }
    val lxScripts by lxManager.scripts.collectAsState()
    LaunchedEffect(Unit) { lxManager.ensureAllInited() }
    val filters = remember(settingsVer, lxScripts) {
        val base = SOURCE_FILTERS.filter {
            it.second == "all" || vm.store.isSourceEnabled(it.second)
        }
        val subs = lxManager.subSources()
        val nameCounts = subs.groupingBy { it.def.name }.eachCount()
        base + subs.map { sub ->
            val label = if ((nameCounts[sub.def.name] ?: 0) > 1) {
                "LX·${sub.def.name}(${sub.record.meta.name.take(6)})"
            } else {
                "LX·${sub.def.name}"
            }
            label to sub.sourceId
        }
    }
    var filterKey by remember { mutableStateOf("all") }
    // LX 子源胶囊默认上限：脚本一多胶囊排成长龙，默认只露前 6 个，
    // 其余收进「LX 更多」展开；当前选中的子源永远露在外面
    var lxExpanded by remember { mutableStateOf(false) }
    val currentFilter = filters.firstOrNull { it.second == filterKey }
        ?: filters.first()
    var partition by remember { mutableStateOf("all") }

    val rawFavorites by vm.store.favorites.collectAsState()
    val rawRecents by vm.store.recents.collectAsState()
    val rawUserPlaylists by vm.store.userPlaylists.collectAsState()
    // 访客模式：收藏/最近/自建歌单整体不可见（搜索本地池也不带）；
    // 隐私歌单默认隐藏，验证后临时显示（PrivacyReveal）
    val guestMode = remember(settingsVer) { vm.store.guestMode }
    val privateIds = remember(settingsVer) { vm.store.privatePlaylistIds }
    val privacyRevealed by PrivacyReveal.revealed.collectAsState()
    val favorites = if (guestMode) emptyList() else rawFavorites
    val recents = if (guestMode) emptyList() else rawRecents
    val userPlaylists = when {
        guestMode -> emptyList()
        privacyRevealed -> rawUserPlaylists
        else -> rawUserPlaylists.filter { it.id !in privateIds }
    }
    val localImports by content.localImports.collectAsState()
    val smartPlaylists by content.smartPlaylists.collectAsState()
    val rawHistory by vm.store.searchHistory.collectAsState()
    val deletedHistory by content.deletedHistory.collectAsState()
    val history = rawHistory.filter { it !in deletedHistory }
    val favoriteKeys = remember(favorites) {
        favorites.map { TrackIdentity.identityKey(it) }.toSet()
    }

    LaunchedEffect(Unit) { DownloadManager.ensureInit(context, vm.gd) }
    val downloadItems by DownloadManager.items.collectAsState()
    val cachedKeys by DownloadManager.cachedKeys.collectAsState()
    val downloadSettings by DownloadManager.settings.collectAsState()
    val downloadedTracks = remember(downloadItems) {
        downloadItems.filter { it.status == DownloadStatus.DONE }
            .map { DownloadManager.localTrack(it) }
    }
    val cachedTracks = remember(cachedKeys) {
        DownloadManager.streamCacheTracks()
    }
    // 自动下载收藏：开关开着时收藏变化即补队列（enqueue 内部去重）
    LaunchedEffect(favorites, downloadSettings.autoDownloadFavorites) {
        if (downloadSettings.autoDownloadFavorites) {
            DownloadManager.autoDownloadFavorites(context, favorites, vm.gd)
        }
    }

    // ---- 搜索状态 ----
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var searchedQuery by remember { mutableStateOf("") }
    var searchGen by remember { mutableIntStateOf(0) }
    var songResults by remember { mutableStateOf<List<Track>>(emptyList()) }
    var songPage by remember { mutableIntStateOf(0) }
    var songHasMore by remember { mutableStateOf(false) }
    var songLoading by remember { mutableStateOf(false) }
    var songLoadingMore by remember { mutableStateOf(false) }
    var songError by remember { mutableStateOf<String?>(null) }
    var songMoreError by remember { mutableStateOf<String?>(null) }
    var sourceNotes by remember { mutableStateOf<List<String>>(emptyList()) }

    var artistResults by remember {
        mutableStateOf<List<ContentApi.ArtistHit>>(emptyList())
    }
    var artistPage by remember { mutableIntStateOf(0) }
    var artistHasMore by remember { mutableStateOf(false) }
    var artistLoading by remember { mutableStateOf(false) }
    var artistError by remember { mutableStateOf<String?>(null) }

    var albumResults by remember {
        mutableStateOf<List<ContentApi.AlbumHit>>(emptyList())
    }
    var albumPage by remember { mutableIntStateOf(0) }
    var albumHasMore by remember { mutableStateOf(false) }
    var albumLoading by remember { mutableStateOf(false) }
    var albumError by remember { mutableStateOf<String?>(null) }

    var playlistResults by remember {
        mutableStateOf<List<PlaylistSummary>>(emptyList())
    }
    var playlistPage by remember { mutableIntStateOf(0) }
    var playlistHasMore by remember { mutableStateOf(false) }
    var playlistLoading by remember { mutableStateOf(false) }
    var playlistError by remember { mutableStateOf<String?>(null) }

    var suggestJob by remember { mutableStateOf<Job?>(null) }
    var debounceJob by remember { mutableStateOf<Job?>(null) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var actionTrack by remember { mutableStateOf<Track?>(null) }
    var showFeatureSearch by remember { mutableStateOf(false) }
    var managePlaylistId by remember { mutableStateOf<String?>(null) }
    var showSmartSheet by remember { mutableStateOf(false) }
    var smartRuleId by remember { mutableStateOf<String?>(null) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var playlistListSort by remember { mutableStateOf("created") }
    var hotExpanded by remember { mutableStateOf(false) }

    var hotTitle by remember { mutableStateOf("热搜榜") }
    var hotWords by remember {
        mutableStateOf<List<ContentApi.HotWord>>(emptyList())
    }
    var hotError by remember { mutableStateOf<String?>(null) }
    var hotLoading by remember { mutableStateOf(true) }
    fun loadHotWords() {
        hotLoading = true; hotError = null
        scope.launch {
            try {
                val (title, words) = ContentApi.hotWords()
                hotTitle = title; hotWords = words
            } catch (e: Exception) {
                hotError = e.message ?: "热搜榜加载失败"
            }
            hotLoading = false
        }
    }
    LaunchedEffect(Unit) { loadHotWords() }

    // 搜索框聚焦：发现页点搜索切过来时自动聚焦弹键盘；
    // 请求消费后清零，之后手动切到曲库不会误弹。
    val searchFocusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val focusRequest by vm.librarySearchFocusRequest.collectAsState()
    LaunchedEffect(focusRequest) {
        if (focusRequest > 0) {
            vm.librarySearchFocusRequest.value = 0
            delay(80)
            runCatching { searchFocusRequester.requestFocus() }
            keyboard?.show()
        }
    }

    /** 拉一页歌曲：全部=已开启音源并行合并；单源只拉该源。 */
    suspend fun fetchSongPage(
        q: String, source: String, page: Int,
    ): Triple<List<Track>, Boolean, List<String>> {
        val sources = if (source == "all") {
            NETWORK_SOURCES.filter { vm.store.isSourceEnabled(it) }
        } else {
            listOf(source)
        }
        if (sources.isEmpty()) {
            throw IllegalStateException("没有开启的音源，去设置→音源开启至少一个")
        }
        val outcomes = coroutineScope {
            sources.map { s ->
                async {
                    s to runCatching {
                        vm.gd.search(s, q, page, SONG_PAGE_SIZE)
                    }
                }
            }.awaitAll()
        }
        val notes = mutableListOf<String>()
        val merged = mutableListOf<Track>()
        var anyFull = false
        var anySuccess = false
        for ((s, result) in outcomes) {
            val label = Track.SOURCE_LABELS[s]
                ?: filters.firstOrNull { it.second == s }?.first
                ?: s
            result.onSuccess { list ->
                anySuccess = true
                if (list.size >= SONG_PAGE_SIZE) anyFull = true
                merged += list
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                notes += "$label：${e.message ?: "搜索失败"}"
            }
        }
        if (!anySuccess && merged.isEmpty()) {
            throw IllegalStateException(
                notes.firstOrNull() ?: "搜索失败，稍后再试"
            )
        }
        // 全部搜索：网易云排最前，其余音源其后（组内保持各源原序）；
        // 同名同歌手跨源去重，保留网易云那条。单源搜索不重排不去重。
        val ordered = if (source == "all") {
            dedupCrossSource(merged.sortedBy { allSearchRank(it.source) })
        } else {
            // 单源去重走 sameSong：QQ id="0" 多首共用 key，
            // distinctBy{key} 会塌成一首、其余歌搜不到也点不到
            TrackIdentity.distinctSameSong(merged)
        }
        return Triple(ordered, anyFull, notes)
    }

    fun fillCoversAsync(batch: List<Track>, gen: Int) {
        if (batch.none { it.coverUrl.isBlank() && it.picId.isNotBlank() }) return
        scope.launch {
            val filled = runCatching { vm.gd.fillCovers(batch) }.getOrNull()
                ?: return@launch
            if (gen != searchGen) return@launch
            val byKey = filled.associateBy { TrackIdentity.identityKey(it) }
            filled.forEach {
                if (it.coverUrl.isNotBlank()) vm.rememberCover(it)
            }
            songResults = songResults.map { old ->
                val f = byKey[TrackIdentity.identityKey(old)]
                if (f != null && old.coverUrl.isBlank() &&
                    f.coverUrl.isNotBlank()
                ) old.copy(coverUrl = f.coverUrl) else old
            }
        }
    }

    /**
     * 发起搜索。[recordHistory] 只在明确提交时为 true（键盘搜索键、
     * 点联想词/历史/热搜、切音源、重试）；输入防抖的自动搜索传 false，
     * 组词半成品和随手试探不进搜索历史。
     */
    fun doSearch(
        q: String = query,
        sourceOverride: String? = null,
        recordHistory: Boolean = true,
    ) {
        val source = sourceOverride ?: currentFilter.second
        if (q.isBlank() || source in LOCAL_FILTERS) return
        val gen = ++searchGen
        searchedQuery = q
        partition = "all"
        suggestions = emptyList()
        if (recordHistory) {
            val word = q.trim()
            content.undeleteSearchHistoryWord(word)
            vm.store.addSearchHistory(word)
        }
        songLoading = true; songError = null; songMoreError = null
        songResults = emptyList(); songPage = 0; songHasMore = false
        sourceNotes = emptyList()
        val neteaseOn = vm.store.isSourceEnabled("netease")
        artistLoading = neteaseOn; artistError = null
        artistResults = emptyList(); artistPage = 0; artistHasMore = false
        albumLoading = neteaseOn; albumError = null
        albumResults = emptyList(); albumPage = 0; albumHasMore = false
        playlistLoading = neteaseOn; playlistError = null
        playlistResults = emptyList(); playlistPage = 0
        playlistHasMore = false
        searchJob?.cancel()
        searchJob = scope.launch {
            launch {
                try {
                    val (list, hasMore, notes) = fetchSongPage(q, source, 1)
                    if (gen != searchGen) return@launch
                    songResults = list; songPage = 1
                    songHasMore = hasMore; sourceNotes = notes
                    // 空结果不是错误：songError 只留给网络/音源全挂，
                    // 空列表走空状态（给清空重搜/只搜网易云/看热搜出路）
                    fillCoversAsync(list, gen)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (gen == searchGen) {
                        songError = "搜索失败：${e.message ?: "网络异常"}"
                    }
                }
                if (gen == searchGen) songLoading = false
            }
            if (neteaseOn) {
                launch {
                    try {
                        val page = ContentApi.searchArtists(
                            q, 1, PART_PAGE_SIZE)
                        if (gen != searchGen) return@launch
                        artistResults = page.items; artistPage = 1
                        artistHasMore = page.hasMore
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (gen == searchGen) {
                            artistError = e.message ?: "歌手搜索失败"
                        }
                    }
                    if (gen == searchGen) artistLoading = false
                }
                launch {
                    try {
                        val page = ContentApi.searchAlbums(
                            q, 1, PART_PAGE_SIZE)
                        if (gen != searchGen) return@launch
                        albumResults = page.items; albumPage = 1
                        albumHasMore = page.hasMore
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (gen == searchGen) {
                            albumError = e.message ?: "专辑搜索失败"
                        }
                    }
                    if (gen == searchGen) albumLoading = false
                }
                launch {
                    try {
                        val page = ContentApi.searchPlaylists(
                            q, 1, PART_PAGE_SIZE)
                        if (gen != searchGen) return@launch
                        playlistResults = page.items; playlistPage = 1
                        playlistHasMore = page.hasMore
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (gen == searchGen) {
                            playlistError = e.message ?: "歌单搜索失败"
                        }
                    }
                    if (gen == searchGen) playlistLoading = false
                }
            }
        }
    }

    /** 清空搜索回首屏；[refocus] 时重新聚焦弹键盘（清空重搜）。 */
    fun clearSearch(refocus: Boolean) {
        query = ""; searchedQuery = ""
        // 世代 +1：已发出的补封面等异步回写全部作废，旧结果不串回
        searchGen++
        searchJob?.cancel(); debounceJob?.cancel(); suggestJob?.cancel()
        songLoading = false; songLoadingMore = false; suggestions = emptyList()
        songResults = emptyList(); songError = null; songMoreError = null
        sourceNotes = emptyList()
        artistResults = emptyList(); artistLoading = false; artistError = null
        albumResults = emptyList(); albumLoading = false; albumError = null
        playlistResults = emptyList(); playlistLoading = false
        playlistError = null
        if (refocus) {
            scope.launch {
                delay(50)
                runCatching { searchFocusRequester.requestFocus() }
                keyboard?.show()
            }
        } else {
            keyboard?.hide()
        }
    }

    /** 明确提交一个词（联想/历史/热搜点按）：收键盘 + 记历史。 */
    fun submitSearchWord(word: String) {
        query = word
        keyboard?.hide()
        doSearch(word)
    }

    fun loadMoreSongs() {
        if (songLoading || songLoadingMore || !songHasMore) return
        val gen = searchGen
        val q = searchedQuery
        val source = currentFilter.second
        if (q.isBlank() || source in LOCAL_FILTERS) return
        songLoadingMore = true; songMoreError = null
        scope.launch {
            try {
                val (list, hasMore, notes) =
                    fetchSongPage(q, source, songPage + 1)
                if (gen != searchGen) return@launch
                // 分页合并后重新网易优先排序+去重：第二页的网易
                // 结果不能排在第一页 QQ/Joox 后面（旧版直接追加，
                // 翻页后网易优先失效）；去重保版本（见
                // dedupCrossSource），单源走 sameSong 不塌 qq:0。
                val knownIds = songResults
                    .map { TrackIdentity.identityKey(it) }.toSet()
                val mergedResults = if (source == "all") {
                    dedupCrossSource(
                        (songResults + list)
                            .sortedBy { allSearchRank(it.source) },
                    )
                } else {
                    TrackIdentity.distinctSameSong(songResults + list)
                }
                val fresh = mergedResults.filter {
                    TrackIdentity.identityKey(it) !in knownIds
                }
                songResults = mergedResults
                songPage += 1
                // 整页都是已见过的（音源不分页时）视为到底，防死循环加载
                songHasMore = hasMore && fresh.isNotEmpty()
                if (notes.isNotEmpty()) sourceNotes = notes
                fillCoversAsync(fresh, gen)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == searchGen) {
                    songMoreError = e.message ?: "加载更多失败"
                }
            }
            if (gen == searchGen) songLoadingMore = false
        }
    }

    fun loadMoreArtists() {
        if (artistLoading || !artistHasMore) return
        val gen = searchGen
        artistLoading = true
        scope.launch {
            try {
                val page = ContentApi.searchArtists(
                    searchedQuery, artistPage + 1, PART_PAGE_SIZE)
                if (gen != searchGen) return@launch
                val known = artistResults.map { it.id }.toSet()
                val fresh = page.items.filter { it.id !in known }
                artistResults = artistResults + fresh
                artistPage += 1
                artistHasMore = page.hasMore && fresh.isNotEmpty()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == searchGen) artistError = e.message ?: "加载失败"
            }
            if (gen == searchGen) artistLoading = false
        }
    }

    fun loadMoreAlbums() {
        if (albumLoading || !albumHasMore) return
        val gen = searchGen
        albumLoading = true
        scope.launch {
            try {
                val page = ContentApi.searchAlbums(
                    searchedQuery, albumPage + 1, PART_PAGE_SIZE)
                if (gen != searchGen) return@launch
                val known = albumResults.map { it.id }.toSet()
                val fresh = page.items.filter { it.id !in known }
                albumResults = albumResults + fresh
                albumPage += 1
                albumHasMore = page.hasMore && fresh.isNotEmpty()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == searchGen) albumError = e.message ?: "加载失败"
            }
            if (gen == searchGen) albumLoading = false
        }
    }

    fun loadMorePlaylists() {
        if (playlistLoading || !playlistHasMore) return
        val gen = searchGen
        playlistLoading = true
        scope.launch {
            try {
                val page = ContentApi.searchPlaylists(
                    searchedQuery, playlistPage + 1, PART_PAGE_SIZE)
                if (gen != searchGen) return@launch
                val known = playlistResults.map { it.id }.toSet()
                val fresh = page.items.filter { it.id !in known }
                playlistResults = playlistResults + fresh
                playlistPage += 1
                playlistHasMore = page.hasMore && fresh.isNotEmpty()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == searchGen) {
                    playlistError = e.message ?: "加载失败"
                }
            }
            if (gen == searchGen) playlistLoading = false
        }
    }

    val inSearch = query.isNotBlank() && searchedQuery == query &&
        currentFilter.second !in LOCAL_FILTERS
    val coverVer by vm.coverVersion.collectAsState()

    val myPlaylistMatches = remember(userPlaylists, query) {
        val q = query.trim().lowercase()
        if (q.isBlank()) emptyList()
        else userPlaylists.filter { it.name.lowercase().contains(q) }
    }

    val smartPool = remember(
        favorites, recents, userPlaylists, downloadedTracks, localImports,
    ) {
        smartPlaylistPool(
            favorites, recents,
            userPlaylists.flatMap { it.tracks.toList() },
            downloadedTracks, localImports,
        )
    }
    val downloadedKeys = remember(downloadItems, cachedKeys) {
        downloadItems.filter { it.status == DownloadStatus.DONE }
            .map { it.key }.toSet() + cachedKeys
    }
    val sortedUserPlaylists = remember(userPlaylists, playlistListSort) {
        when (playlistListSort) {
            "name" -> userPlaylists.sortedBy { it.name.lowercase() }
            "count" -> userPlaylists.sortedByDescending { it.tracks.size }
            else -> userPlaylists.sortedByDescending { it.createdAt }
        }
    }

    // 搜索语音输入：离线优先（partial 逐字进搜索框），未就绪先
    // 引导下载，可跳过走系统识别；说完自动提交搜索并记历史
    val voiceSearch = rememberVoiceInput(
        vm = vm,
        onPartial = { text -> query = text },
        onFinal = { text ->
            query = text
            doSearch(text)
        },
        onError = { message -> vm.toast(message) },
    )
    voiceSearch.Dialogs(vm)

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = rememberTabListState(vm), // 重按曲库 Tab 回顶部
            modifier = Modifier.align(Alignment.TopCenter)
                .widthIn(max = flymeContentMaxWidth()).fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 14.dp, bottom = 190.dp,
            ),
        ) {
            item {
                // kicker + 大标题：小字说明本页构成，大字只留页名，密度靠留白分层
                Text(
                    "收藏 · 歌单 · 本地",
                    style = FlymeType.micro.copy(letterSpacing = 1.2.sp),
                    color = c.ink3, maxLines = 1,
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        androidx.compose.ui.res.stringResource(
                            com.xthlove.flymemusic.R.string.library_title,
                        ),
                        style = FlymeType.display.copy(
                            fontSize = (FlymeType.display.fontSize.value * 1.14f).sp,
                            lineHeight = (FlymeType.display.fontSize.value * 1.22f).sp,
                            letterSpacing = (-0.6).sp,
                        ),
                        fontWeight = FontWeight.Bold, color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                    GlassCircleButton(Icons.Outlined.Apps, "搜索全部功能") {
                        showFeatureSearch = true
                    }
                }
                Spacer(Modifier.height(20.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                Row(
                    Modifier.weight(1f).height(52.dp).glass(999)
                        .padding(start = 18.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.Search, null,
                        tint = if (searchFocused) c.ink else c.ink3,
                        modifier = Modifier.size(20.dp).graphicsLayer {
                            translationX = searchIconShift * density.density
                        },
                    )
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                "搜索歌曲、歌手、专辑或歌单",
                                style = FlymeType.body,
                                color = c.ink3,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { v ->
                                query = v
                                suggestJob?.cancel()
                                if (v.isNotBlank() &&
                                    currentFilter.second !in LOCAL_FILTERS
                                ) {
                                    suggestJob = scope.launch {
                                        delay(350)
                                        try {
                                            suggestions = vm.gd.suggestions(v)
                                        } catch (e: Exception) {
                                            suggestions = emptyList()
                                        }
                                    }
                                } else {
                                    suggestions = emptyList()
                                }
                                debounceJob?.cancel()
                                if (v.isNotBlank() &&
                                    currentFilter.second !in LOCAL_FILTERS
                                ) {
                                    debounceJob = scope.launch {
                                        delay(700)
                                        // 自动搜索不写历史：只有明确提交才记
                                        doSearch(v, recordHistory = false)
                                    }
                                }
                                if (v.isBlank()) {
                                    searchedQuery = ""
                                    searchJob?.cancel()
                                    songLoading = false
                                }
                            },
                            singleLine = true,
                            textStyle = FlymeType.body.copy(color = c.ink),
                            cursorBrush = SolidColor(c.ink),
                            keyboardOptions = KeyboardOptions(
                                imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    // 明确提交：收键盘看结果 + 写搜索历史
                                    keyboard?.hide()
                                    debounceJob?.cancel()
                                    doSearch()
                                }),
                            modifier = Modifier.fillMaxWidth()
                                .onFocusChanged { searchFocused = it.isFocused }
                                .focusRequester(searchFocusRequester)
                                .semantics {
                                    contentDescription = "搜索歌曲、歌手、专辑或歌单"
                                },
                        )
                    }
                    if (query.isEmpty()) {
                        Box(
                            Modifier.size(48.dp).flymeClickable("听歌识曲") {
                                content.recordFeatureUse("recognize")
                                vm.navigate(ContentRecognize)
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Mic, null, tint = c.ink2,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    } else {
                        Box(
                            Modifier.size(48.dp).flymeClickable("清空搜索") {
                                clearSearch(refocus = true)
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Close, null, tint = c.ink3,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                // 取消钮滑入：聚焦时从右侧展开，点按清搜索+收键盘+失焦
                AnimatedVisibility(
                    visible = searchFocused,
                    enter = expandHorizontally(
                        FlymeMotion.springExpand(motionIntensity > 0),
                        expandFrom = Alignment.End,
                    ) + fadeIn(FlymeMotion.tweenFast(motionIntensity > 0)),
                    exit = shrinkHorizontally(
                        FlymeMotion.springExpand(motionIntensity > 0),
                        shrinkTowards = Alignment.End,
                    ) + fadeOut(FlymeMotion.tweenMicro(motionIntensity > 0)),
                ) {
                    Box(
                        Modifier.height(52.dp)
                            .flymeClickable("取消搜索") {
                                clearSearch(refocus = false)
                                keyboard?.hide()
                                focusManager.clearFocus()
                            }
                            .padding(start = 14.dp, end = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "取消", style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                    }
                }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                        .background(
                            if (voiceSearch.listening) c.warn else c.inset,
                        )
                        .flymeClickable(
                            if (voiceSearch.listening) {
                                "停止语音搜索"
                            } else {
                                "语音搜索，说歌名歌手"
                            },
                        ) { voiceSearch.toggle() }
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (voiceSearch.listening) {
                            Icons.Outlined.StopCircle
                        } else {
                            Icons.Outlined.Mic
                        },
                        null,
                        tint = if (voiceSearch.listening) {
                            Color.White
                        } else {
                            c.ink
                        },
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        when {
                            voiceSearch.listening &&
                                voiceSearch.partial.isNotBlank() ->
                                "听到：「${voiceSearch.partial}」…"
                            voiceSearch.listening ->
                                "正在听…说歌名或歌手，说完自动搜索"
                            else -> "语音搜索 · 说歌名或歌手"
                        },
                        style = FlymeType.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (voiceSearch.listening) {
                            Color.White
                        } else {
                            c.ink
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(14.dp))
                // 筛选胶囊：基础音源全露；LX 子源默认上限 6 个，
                // 超出收进「LX 更多 +N」展开（选中项保露不被收起）
                val baseFilters = filters.filter {
                    !it.second.startsWith("lx:")
                }
                val lxFilters = filters - baseFilters.toSet()
                val lxCap = 6
                val visibleLx = when {
                    lxExpanded || lxFilters.size <= lxCap -> lxFilters
                    lxFilters.any { it.second == currentFilter.second } ->
                        lxFilters.filter {
                            it.second == currentFilter.second ||
                                lxFilters.indexOf(it) < lxCap - 1
                        }
                    else -> lxFilters.take(lxCap)
                }
                val hiddenLxCount = lxFilters.size - visibleLx.size
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    (baseFilters + visibleLx).forEach { (label, srcKey) ->
                        val active = srcKey == currentFilter.second
                        FilterPill(label, active) {
                            filterKey = srcKey
                            if (query.isNotBlank() && srcKey !in LOCAL_FILTERS) {
                                // 切音源重搜算明确提交：收键盘 + 记历史
                                keyboard?.hide()
                                doSearch(query, srcKey)
                            }
                        }
                    }
                    if (lxFilters.size > lxCap) {
                        FilterPill(
                            if (lxExpanded) "收起 LX" else "LX 更多 +$hiddenLxCount",
                            false,
                        ) { lxExpanded = !lxExpanded }
                    }
                }
                if (inSearch) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PARTITIONS.forEach { (key, label) ->
                            val count = when (key) {
                                "songs" -> songResults.size
                                "artists" -> artistResults.size
                                "albums" -> albumResults.size
                                "playlists" -> playlistResults.size
                                else -> 0
                            }
                            FilterPill(
                                if (count > 0) "$label $count" else label,
                                partition == key,
                            ) { partition = key }
                        }
                    }
                    if (!vm.store.isSourceEnabled("netease")) {
                        Text(
                            "网易云音源已关闭，歌手/专辑/歌单分区暂不可用" +
                                "（歌曲仍搜其他已开启音源）。",
                            style = FlymeType.micro, color = c.ink3,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                    if (sourceNotes.isNotEmpty() && songResults.isNotEmpty()) {
                        Text(
                            "部分音源没搜到：" + sourceNotes.joinToString("；"),
                            style = FlymeType.micro, color = c.ink3,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                }
            }

            if (suggestions.isNotEmpty() && query.isNotBlank() && !inSearch) {
                item {
                    Spacer(Modifier.height(12.dp))
                    FlymeCard(Modifier.fillMaxWidth()) {
                        suggestions.forEach { s ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .flymeClickable("搜索 $s") {
                                        submitSearchWord(s)
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Outlined.Search, null, tint = c.ink3,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    s, style = FlymeType.body,
                                    color = c.ink,
                                )
                            }
                        }
                    }
                }
            }

            if (inSearch) {
                // ---------- 分区搜索结果 ----------
                when (partition) {
                    "artists" -> {
                        item { SectionTitle("歌手 ${artistResults.size}") }
                        when {
                            artistLoading && artistResults.isEmpty() ->
                                item { TrackSkeletonRows(5, "正在搜歌手…") }
                            artistError != null && artistResults.isEmpty() ->
                                item {
                                    ErrorState("歌手搜索失败", artistError) {
                                        doSearch()
                                    }
                                }
                            artistResults.isEmpty() -> item {
                                EmptyState(
                                    "没有这个歌手", "换个关键词试试。",
                                    icon = Icons.Outlined.Person,
                                    action = "清空重搜",
                                ) { clearSearch(refocus = true) }
                            }
                            else -> {
                                items(
                                    artistResults,
                                    key = { "artist-${it.id}" },
                                    contentType = { "artist" },
                                ) { a ->
                                    ArtistRow(a) {
                                        vm.navigate(
                                            Screen.ArtistDetail(a.id, a.name))
                                    }
                                }
                                item {
                                    LoadMoreRow(
                                        loading = artistLoading,
                                        hasMore = artistHasMore,
                                        error = artistError,
                                    ) { loadMoreArtists() }
                                }
                            }
                        }
                    }
                    "albums" -> {
                        item { SectionTitle("专辑 ${albumResults.size}") }
                        when {
                            albumLoading && albumResults.isEmpty() ->
                                item { TrackSkeletonRows(5, "正在搜专辑…") }
                            albumError != null && albumResults.isEmpty() ->
                                item {
                                    ErrorState("专辑搜索失败", albumError) {
                                        doSearch()
                                    }
                                }
                            albumResults.isEmpty() -> item {
                                EmptyState(
                                    "没有这张专辑", "换个关键词试试。",
                                    icon = Icons.Outlined.Album,
                                    action = "清空重搜",
                                ) { clearSearch(refocus = true) }
                            }
                            else -> {
                                items(
                                    albumResults,
                                    key = { "album-${it.id}" },
                                    contentType = { "album" },
                                ) { a ->
                                    AlbumRow(a) {
                                        vm.navigate(Screen.AlbumDetail(a.id))
                                    }
                                }
                                item {
                                    LoadMoreRow(
                                        loading = albumLoading,
                                        hasMore = albumHasMore,
                                        error = albumError,
                                    ) { loadMoreAlbums() }
                                }
                            }
                        }
                    }
                    "playlists" -> {
                        item { SectionTitle("歌单 ${playlistResults.size}") }
                        when {
                            playlistLoading && playlistResults.isEmpty() ->
                                item { TrackSkeletonRows(5, "正在搜歌单…") }
                            playlistError != null && playlistResults.isEmpty() ->
                                item {
                                    ErrorState("歌单搜索失败", playlistError) {
                                        doSearch()
                                    }
                                }
                            playlistResults.isEmpty() -> item {
                                EmptyState(
                                    "没有这个歌单", "换个关键词试试。",
                                    icon = Icons.Outlined.QueueMusic,
                                    action = "清空重搜",
                                ) { clearSearch(refocus = true) }
                            }
                            else -> {
                                items(
                                    playlistResults,
                                    key = { "pl-${it.source}-${it.id}" },
                                    contentType = { "playlist" },
                                ) { p ->
                                    PlaylistHitRow(p) {
                                        vm.navigate(Screen.PlaylistDetail(p))
                                    }
                                }
                                item {
                                    LoadMoreRow(
                                        loading = playlistLoading,
                                        hasMore = playlistHasMore,
                                        error = playlistError,
                                    ) { loadMorePlaylists() }
                                }
                            }
                        }
                    }
                    "songs" -> {
                        item {
                            SectionTitle(
                                when {
                                    songLoading -> "搜索中…"
                                    else -> "歌曲 ${songResults.size}" +
                                        if (songHasMore) "+" else ""
                                }
                            )
                        }
                        songSection(
                            vm = vm, loading = songLoading,
                            error = songError, results = songResults,
                            favoriteKeys = favoriteKeys, coverVer = coverVer,
                            searchedQuery = searchedQuery,
                            showNeteaseOnly = currentFilter.second != "netease" &&
                                vm.store.isSourceEnabled("netease"),
                            hotWords = hotWords.take(5).map { it.word },
                            onRetry = { doSearch() },
                            onClearSearch = { clearSearch(refocus = true) },
                            onNeteaseOnly = {
                                filterKey = "netease"
                                keyboard?.hide()
                                doSearch(searchedQuery, "netease")
                            },
                            onShowHot = {
                                filterKey = "all"
                                clearSearch(refocus = false)
                                if (hotWords.isEmpty()) loadHotWords()
                            },
                            onHotWord = { submitSearchWord(it) },
                            onMore = { actionTrack = it },
                        )
                        if (songResults.isNotEmpty()) {
                            item {
                                LoadMoreRow(
                                    loading = songLoadingMore,
                                    hasMore = songHasMore,
                                    error = songMoreError,
                                    autoKey = songPage,
                                ) { loadMoreSongs() }
                            }
                        }
                    }
                    else -> {
                        // 全部：我的歌单 + 歌手/专辑/歌单预览 + 歌曲
                        // （「我的收藏与本地」段已删，搜索只搜在线）
                        if (myPlaylistMatches.isNotEmpty()) {
                            item { SectionTitle("我的歌单") }
                            item {
                                FlymeCard(Modifier.fillMaxWidth()) {
                                    myPlaylistMatches.forEach { p ->
                                        EntryRow(
                                            Icons.Outlined.QueueMusic, p.name,
                                            "${p.tracks.size} 首 · 自建歌单",
                                        ) {
                                            vm.navigate(
                                                Screen.UserPlaylistDetail(p.id))
                                        }
                                    }
                                }
                            }
                        }
                        if (artistResults.isNotEmpty()) {
                            item {
                                SectionTitle("歌手", "查看全部") {
                                    partition = "artists"
                                }
                            }
                            item {
                                Row(
                                    Modifier.horizontalScroll(
                                        rememberScrollState()),
                                    horizontalArrangement =
                                        Arrangement.spacedBy(14.dp),
                                ) {
                                    artistResults.take(8).forEach { a ->
                                        Column(
                                            Modifier.width(76.dp)
                                                .flymeClickable("歌手 ${a.name}") {
                                                    vm.navigate(
                                                        Screen.ArtistDetail(
                                                            a.id, a.name))
                                                },
                                            horizontalAlignment =
                                                Alignment.CenterHorizontally,
                                        ) {
                                            CoverImage(a.coverUrl, a.name, 64, 999)
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                a.name, style = FlymeType.caption, color = c.ink,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (albumResults.isNotEmpty()) {
                            item {
                                SectionTitle("专辑", "查看全部") {
                                    partition = "albums"
                                }
                            }
                            items(
                                albumResults.take(4),
                                key = { "album-pre-${it.id}" },
                                contentType = { "album" },
                            ) { a ->
                                AlbumRow(a) {
                                    vm.navigate(Screen.AlbumDetail(a.id))
                                }
                            }
                        }
                        if (playlistResults.isNotEmpty()) {
                            item {
                                SectionTitle("歌单", "查看全部") {
                                    partition = "playlists"
                                }
                            }
                            items(
                                playlistResults.take(4),
                                key = { "pl-pre-${it.id}" },
                                contentType = { "playlist" },
                            ) { p ->
                                PlaylistHitRow(p) {
                                    vm.navigate(Screen.PlaylistDetail(p))
                                }
                            }
                        }
                        item {
                            SectionTitle(
                                when {
                                    songLoading -> "歌曲搜索中…"
                                    else -> "歌曲 ${songResults.size}" +
                                        if (songHasMore) "+" else ""
                                },
                                if (songResults.isNotEmpty()) "只看歌曲" else null,
                            ) { partition = "songs" }
                        }
                        songSection(
                            vm = vm, loading = songLoading,
                            error = songError, results = songResults,
                            favoriteKeys = favoriteKeys, coverVer = coverVer,
                            searchedQuery = searchedQuery,
                            showNeteaseOnly = currentFilter.second != "netease" &&
                                vm.store.isSourceEnabled("netease"),
                            hotWords = hotWords.take(5).map { it.word },
                            onRetry = { doSearch() },
                            onClearSearch = { clearSearch(refocus = true) },
                            onNeteaseOnly = {
                                filterKey = "netease"
                                keyboard?.hide()
                                doSearch(searchedQuery, "netease")
                            },
                            onShowHot = {
                                filterKey = "all"
                                clearSearch(refocus = false)
                                if (hotWords.isEmpty()) loadHotWords()
                            },
                            onHotWord = { submitSearchWord(it) },
                            onMore = { actionTrack = it },
                        )
                        if (songResults.isNotEmpty()) {
                            item {
                                LoadMoreRow(
                                    loading = songLoadingMore,
                                    hasMore = songHasMore,
                                    error = songMoreError,
                                    autoKey = songPage,
                                ) { loadMoreSongs() }
                            }
                        }
                    }
                }
            } else {
                // ---------- 首屏 / 本地筛选 ----------
                if (query.isBlank() && history.isNotEmpty()) {
                    // 搜索历史重做：卡片列表行（时钟图标 + 词 + 删除），
                    // 不再横滑小胶囊挤成一排；最多露 8 条，整行可点重搜
                    item {
                      AnimatedVisibility(
                        visible = searchFocused,
                        enter = expandVertically(
                            FlymeMotion.springExpand(motionIntensity > 0),
                        ) + fadeIn(FlymeMotion.tweenFast(motionIntensity > 0)),
                        exit = shrinkVertically(
                            FlymeMotion.springExpand(motionIntensity > 0),
                        ) + fadeOut(FlymeMotion.tweenMicro(motionIntensity > 0)),
                      ) {
                       Column {
                        SectionTitle("搜索历史", "清空") {
                            val snapshot = rawHistory
                            vm.store.clearSearchHistory()
                            content.clearDeletedHistory()
                            vm.toastWithAction("搜索历史已清空", "撤销") {
                                snapshot.asReversed().forEach {
                                    vm.store.addSearchHistory(it)
                                }
                            }
                        }
                        FlymeCard(Modifier.fillMaxWidth()) {
                            history.take(8).forEachIndexed { i, h ->
                                if (i > 0) EntryDivider()
                                Row(
                                    Modifier.fillMaxWidth()
                                        .flymeClickable("再次搜索 $h") {
                                            submitSearchWord(h)
                                        }
                                        .padding(start = 16.dp, end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Outlined.Schedule, null,
                                        tint = c.ink3,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        h, style = FlymeType.body,
                                        color = c.ink, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                            .padding(vertical = 13.dp),
                                    )
                                    Box(
                                        Modifier.size(48.dp).flymeClickable(
                                            "删除搜索历史 $h",
                                        ) {
                                            content.deleteSearchHistoryWord(h)
                                            vm.toastWithAction(
                                                "已删除搜索记录「$h」", "撤销",
                                            ) {
                                                content.undeleteSearchHistoryWord(h)
                                            }
                                        },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Outlined.Close, null,
                                            tint = c.ink3,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                       }
                      }
                    }
                }

                if (query.isBlank() && currentFilter.second == "all") {
                    item {
                        SectionTitle(
                            hotTitle,
                            if (hotWords.size > 5) {
                                if (hotExpanded) "收起" else "展开"
                            } else {
                                "刷新"
                            },
                        ) {
                            if (hotWords.size > 5) hotExpanded = !hotExpanded
                            else loadHotWords()
                        }
                    }
                    item {
                        when {
                            hotLoading -> LoadingCard("正在加载热搜榜…")
                            hotError != null -> EmptyCard(
                                "热搜榜没加载出来", hotError!!, "重试",
                            ) { loadHotWords() }
                            else -> FlymeCard(Modifier.fillMaxWidth()) {
                                hotWords.take(if (hotExpanded) 10 else 5)
                                    .forEachIndexed { i, hot ->
                                        Row(
                                            Modifier.fillMaxWidth()
                                                .flymeClickable(
                                                    "搜索热词 ${hot.word}",
                                                ) {
                                                    submitSearchWord(hot.word)
                                                }
                                                .padding(
                                                    horizontal = 16.dp,
                                                    vertical = 11.dp,
                                                ),
                                            verticalAlignment =
                                                Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                "${i + 1}",
                                                style = FlymeType.body,
                                                fontWeight = FontWeight.Bold,
                                                color = if (i < 3) c.warn
                                                else c.ink3,
                                                modifier = Modifier.width(28.dp),
                                            )
                                            Text(
                                                hot.word, style = FlymeType.body, color = c.ink,
                                                modifier = Modifier.weight(1f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (hot.heat > 0) {
                                                Text(
                                                    com.xthlove.flymemusic.data
                                                        .formatCount(hot.heat),
                                                    style = FlymeType.micro,
                                                    color = c.ink3,
                                                )
                                            }
                                        }
                                    }
                            }
                        }
                    }

                    // 我的歌单 + 智能歌单
                    item {
                        SectionTitle("我的歌单", "新建") {
                            showCreatePlaylist = true
                        }
                    }
                    item {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                "created" to "最近创建", "name" to "名称",
                                "count" to "歌曲数",
                            ).forEach { (key, label) ->
                                FilterPill(label, playlistListSort == key) {
                                    playlistListSort = key
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    if (sortedUserPlaylists.isEmpty() &&
                        smartPlaylists.isEmpty()
                    ) {
                        item {
                            EmptyCard(
                                "还没有自建歌单",
                                "在歌曲的「···」里新建，或点右上角「新建」。" +
                                    "智能歌单按规则自动筛你的曲库。",
                                "新建歌单",
                            ) { showCreatePlaylist = true }
                        }
                    } else {
                        items(
                            sortedUserPlaylists,
                            key = { "my-pl-${it.id}" },
                            contentType = { "my-playlist" },
                        ) { p ->
                            FlymeCard(
                                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .flymeClickable("歌单 ${p.name}") {
                                            vm.navigate(
                                                Screen.UserPlaylistDetail(p.id))
                                        }
                                        .padding(
                                            horizontal = 16.dp, vertical = 12.dp,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    PlaylistMosaicCover(
                                        p.id, p.name, 52, 14,
                                        tracks = p.tracks,
                                        coverOf = { vm.coverOf(it) },
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            p.name, style = FlymeType.cardTitle,
                                            fontWeight = FontWeight.SemiBold,
                                            color = c.ink, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            "${p.tracks.size} 首",
                                            style = FlymeType.caption,
                                            color = c.ink2,
                                        )
                                    }
                                    Box(
                                        Modifier.size(48.dp).flymeClickable(
                                            "管理歌单 ${p.name}",
                                        ) { managePlaylistId = p.id },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Outlined.MoreHoriz, null,
                                            tint = c.ink3,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                            }
                        }
                        items(
                            smartPlaylists,
                            key = { "smart-${it.id}" },
                            contentType = { "smart-playlist" },
                        ) { rule ->
                            val count = evaluateSmartPlaylist(
                                rule, smartPool, favoriteKeys, downloadedKeys,
                            ).size
                            FlymeCard(
                                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .flymeClickable("智能歌单 ${rule.name}") {
                                            smartRuleId = rule.id
                                            showSmartSheet = true
                                        }
                                        .padding(
                                            horizontal = 16.dp, vertical = 12.dp,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier.size(52.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(c.inset),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Outlined.AutoAwesome, null,
                                            tint = c.ink,
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            rule.name, style = FlymeType.cardTitle,
                                            fontWeight = FontWeight.SemiBold,
                                            color = c.ink, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            "智能歌单 · 当前 $count 首",
                                            style = FlymeType.caption,
                                            color = c.ink2,
                                        )
                                    }
                                    FlymeChevron(size = 18, color = c.ink3)
                                }
                            }
                        }
                    }
                    item {
                        Spacer(Modifier.height(4.dp))
                        ManagePill("新建智能歌单") {
                            smartRuleId = null
                            showSmartSheet = true
                        }
                    }
                }

                if (query.isBlank() && currentFilter.second == "all") {
                    item { RecentFeaturesRow(vm, content) }
                    item { SectionTitle("找歌") }
                    item {
                        FlymeCard(Modifier.fillMaxWidth()) {
                            EntryRow(
                                Icons.Outlined.QueueMusic, "歌单广场",
                                "按分类逛歌单",
                            ) {
                                content.recordFeatureUse("square")
                                vm.navigate(Screen.PlaylistSquare)
                            }
                            EntryRow(
                                Icons.Outlined.EmojiEvents, "排行榜",
                                "网易云与 QQ 官方榜单",
                            ) {
                                content.recordFeatureUse("charts")
                                vm.navigate(Screen.Charts)
                            }
                            EntryRow(
                                Icons.Outlined.Mic, "听歌识曲",
                                "录一段正在播放的音乐来识别",
                            ) {
                                content.recordFeatureUse("recognize")
                                vm.navigate(ContentRecognize)
                            }
                        }
                    }
                    item { SectionTitle("我的") }
                    item {
                        FlymeCard(Modifier.fillMaxWidth()) {
                            EntryRow(
                                Icons.Outlined.LibraryMusic, "本地音乐",
                                "扫描、导入文件与文件夹",
                            ) {
                                content.recordFeatureUse("local")
                                vm.navigate(Screen.LocalMusic)
                            }
                            EntryRow(
                                Icons.Outlined.Download, "下载与离线",
                                "下载队列、播放缓存与离线播放",
                            ) {
                                content.recordFeatureUse("downloads")
                                vm.navigate(Screen.Downloads)
                            }
                            EntryRow(
                                Icons.Outlined.Schedule, "播放历史",
                                "听过什么都在这里",
                            ) {
                                content.recordFeatureUse("history")
                                vm.navigate(Screen.History)
                            }
                            EntryRow(
                                Icons.Outlined.SwapHoriz, "歌单导入导出",
                                "链接导入 · JSON/M3U · 备份恢复",
                            ) {
                                content.recordFeatureUse("import-export")
                                vm.navigate(ContentImportExport)
                            }
                        }
                    }
                    item { SectionTitle("玩法中心") }
                    item {
                        FlymeCard(Modifier.fillMaxWidth()) {
                            EntryRow(
                                Icons.Outlined.Search, "搜索全部功能",
                                "睡眠、盲盒、壁纸、缓存…一搜直达",
                            ) { showFeatureSearch = true }
                            EntryRow(
                                Icons.Outlined.Groups, "听歌场景",
                                "一起听、猜歌、睡眠、跑步与回忆",
                            ) {
                                content.recordFeatureUse("scene-hub")
                                vm.navigate(SceneHub)
                            }
                            EntryRow(
                                Icons.Outlined.AutoAwesome, "创意玩法",
                                "心电图、分耳、哼唱、天气与手账",
                            ) {
                                content.recordFeatureUse("creative-a")
                                vm.navigate(CreativeAHub)
                            }
                            EntryRow(
                                Icons.Outlined.CardGiftcard, "听歌实验室",
                                "盲盒、足迹、歌词成诗与副歌循环",
                            ) {
                                content.recordFeatureUse("batch3b")
                                vm.navigate(Batch3BHub)
                            }
                        }
                    }
                }
            }
        }

        actionTrack?.let { t ->
            TrackQuickSheet(vm, t, onDismiss = { actionTrack = null })
        }
        if (showFeatureSearch) {
            FeatureSearchSheet(vm) { showFeatureSearch = false }
        }
        managePlaylistId?.let { id ->
            PlaylistManageSheet(vm, id) { managePlaylistId = null }
        }
        if (showSmartSheet) {
            SmartPlaylistSheet(vm, smartRuleId) { showSmartSheet = false }
        }
        if (showCreatePlaylist) {
            TextInputDialog(
                "新建歌单", "歌单名称", "",
                onDismiss = { showCreatePlaylist = false },
            ) { name ->
                if (name.isNotBlank()) {
                    val p = vm.store.createPlaylist(name.trim())
                    vm.toast("已创建「${p.name}」")
                }
                showCreatePlaylist = false
            }
        }
    }
}

/**
 * 歌曲分区列表（全部/歌曲共用）：骨架/错误/空/虚拟化行。
 * 空结果与网络错误拆分：错误（音源全挂）才给重试；空结果给
 * 清空重搜/只搜网易云/看热搜等出路，不误导用户反复重试。
 */
private fun androidx.compose.foundation.lazy.LazyListScope.songSection(
    vm: AppViewModel,
    loading: Boolean,
    error: String?,
    results: List<Track>,
    favoriteKeys: Set<String>,
    coverVer: Int,
    searchedQuery: String,
    showNeteaseOnly: Boolean,
    hotWords: List<String>,
    onRetry: () -> Unit,
    onClearSearch: () -> Unit,
    onNeteaseOnly: () -> Unit,
    onShowHot: () -> Unit,
    onHotWord: (String) -> Unit,
    onMore: (Track) -> Unit,
) {
    when {
        loading && results.isEmpty() ->
            item { TrackSkeletonRows(rows = 5, label = "正在搜索…") }
        error != null && results.isEmpty() ->
            item { ErrorState("搜索失败", error) { onRetry() } }
        results.isEmpty() -> item {
            SearchEmptyState(
                query = searchedQuery,
                showNeteaseOnly = showNeteaseOnly,
                hotWords = hotWords,
                onClearSearch = onClearSearch,
                onNeteaseOnly = onNeteaseOnly,
                onShowHot = onShowHot,
                onHotWord = onHotWord,
            )
        }
        else -> trackRows(
            tracks = results,
            coverOf = { vm.coverOf(it) },
            isFavorite = { TrackIdentity.identityKey(it) in favoriteKeys },
            keyPrefix = "search-songs",
            onPlay = { i, track ->
                vm.player.playClicked(results, track, i)
            },
            onToggleFavorite = { vm.store.toggleFavorite(it) },
            onMore = onMore,
        )
    }
}

/** 搜索空结果：不是错误，不给重试；给出路（清空重搜/只搜网易云/看热搜+热词直达）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchEmptyState(
    query: String,
    showNeteaseOnly: Boolean,
    hotWords: List<String>,
    onClearSearch: () -> Unit,
    onNeteaseOnly: () -> Unit,
    onShowHot: () -> Unit,
    onHotWord: (String) -> Unit,
) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(56.dp).clip(androidx.compose.foundation.shape.CircleShape)
                    .background(c.inset),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Search, null, tint = c.ink2,
                    modifier = Modifier.size(26.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "没有搜到「$query」",
                style = FlymeType.cardTitle, fontWeight = FontWeight.SemiBold,
                color = c.ink,
                modifier = Modifier.semantics {
                    contentDescription = "没有搜到 $query，换个关键词或试试下面的出路"
                },
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "换个关键词，或试试下面的出路。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(18.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(
                    8.dp, Alignment.CenterHorizontally,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ManagePill("清空重搜") { onClearSearch() }
                if (showNeteaseOnly) {
                    ManagePill("只搜网易云") { onNeteaseOnly() }
                }
                ManagePill("看热搜") { onShowHot() }
            }
            if (hotWords.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Text(
                    "大家都在搜", style = FlymeType.micro,
                    color = c.ink3,
                )
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(
                        8.dp, Alignment.CenterHorizontally,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    hotWords.forEach { word ->
                        ManagePill(word) { onHotWord(word) }
                    }
                }
            }
        }
    }
}

/**
 * 分页尾行：滚到可见即自动加载下一页（autoKey 变化防重复触发），
 * 失败停自动重试并给手动重试；到底显示小字。
 */
@Composable
private fun LoadMoreRow(
    loading: Boolean,
    hasMore: Boolean,
    error: String?,
    autoKey: Int = 0,
    onLoadMore: () -> Unit,
) {
    val c = LocalFlyme.current
    LaunchedEffect(autoKey, hasMore, error) {
        if (hasMore && error == null && !loading) onLoadMore()
    }
    Box(
        Modifier.fillMaxWidth().padding(vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp), color = c.ink3,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "正在加载更多…", style = FlymeType.caption,
                    color = c.ink2,
                )
            }
            error != null -> ManagePill("加载失败，点按重试", warn = true) {
                onLoadMore()
            }
            hasMore -> ManagePill("加载更多") { onLoadMore() }
            else -> Text(
                "已经到底了", style = FlymeType.micro,
                color = c.ink3,
            )
        }
    }
}

@Composable
private fun FilterPill(label: String, active: Boolean, onClick: () -> Unit) {
    val c = LocalFlyme.current
    Box(
        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(if (active) c.ink else c.surface)
            .border(0.5.dp, c.hairline, RoundedCornerShape(FlymeTokens.radiusChip))
            .flymeClickable(label, role = Role.Tab, selected = active) {
                onClick()
            }
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Text(
            label, style = FlymeType.body,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (active) c.onInk else c.ink2,
        )
    }
}

@Composable
private fun ArtistRow(a: ContentApi.ArtistHit, onClick: () -> Unit) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().flymeClickable("歌手 ${a.name}") { onClick() }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverImage(a.coverUrl, a.name, 52, 999)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    a.name, style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val sub = listOfNotNull(
                    a.musicSize.takeIf { it > 0 }?.let { "$it 首歌" },
                    a.albumSize.takeIf { it > 0 }?.let { "$it 张专辑" },
                ).joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(
                        sub, style = FlymeType.caption,
                        color = c.ink2,
                    )
                }
            }
            FlymeChevron(size = 18, color = c.ink3)
        }
    }
}

@Composable
private fun AlbumRow(a: ContentApi.AlbumHit, onClick: () -> Unit) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().flymeClickable("专辑 ${a.name}") { onClick() }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverImage(a.coverUrl, a.name, 52, 12)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    a.name, style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val year = if (a.publishTimeMs > 0) {
                    java.text.SimpleDateFormat(
                        "yyyy", java.util.Locale.CHINA,
                    ).format(java.util.Date(a.publishTimeMs))
                } else ""
                val sub = listOf(a.artist, year,
                    a.size.takeIf { it > 0 }?.let { "$it 首" } ?: "")
                    .filter { it.isNotBlank() }.joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(
                        sub, style = FlymeType.caption,
                        color = c.ink2, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            FlymeChevron(size = 18, color = c.ink3)
        }
    }
}

@Composable
private fun PlaylistHitRow(p: PlaylistSummary, onClick: () -> Unit) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().flymeClickable("歌单 ${p.name}") { onClick() }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverImage(p.coverUrl, p.name, 52, 12)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    p.name, style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${p.trackCount} 首 · 播放 " +
                        com.xthlove.flymemusic.data.formatCount(p.playCount) +
                        if (p.description.isNotBlank()) {
                            " · ${p.description}"
                        } else {
                            ""
                        },
                    style = FlymeType.caption, color = c.ink2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            FlymeChevron(size = 18, color = c.ink3)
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
            .flymeClickable(
                if (hint.isBlank()) title else "$title，$hint",
                pressScale = 0.99f, onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(FlymeTokens.radiusCover)).background(c.inset),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = c.ink, modifier = Modifier.size(20.dp)) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = FlymeType.body, fontWeight = FontWeight.SemiBold, color = c.ink)
            if (hint.isNotBlank()) {
                Text(hint, style = FlymeType.caption, color = c.ink2)
            }
        }
        FlymeChevron(size = 17, color = c.ink3)
    }
}
