package com.xthlove.flymemusic.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.SurfaceView
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.xthlove.flymemusic.data.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 发现与内容功能的新页面路由（Screen 为 sealed interface，同模块内扩展）
data object ContentDaily : Screen
data object ContentFm : Screen
data class ContentComments(val track: Track) : Screen
data class ContentMv(val mvId: String, val title: String) : Screen
data object ContentFollows : Screen
data object ContentImportExport : Screen
data object ContentRecognize : Screen
data object ContentSourceHealth : Screen

@Composable
fun rememberContentStore(): ContentStore {
    val context = LocalContext.current
    return remember { ContentStore.get(context) }
}

// ================= 每日推荐 =================

@Composable
fun DailyRecommendPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun load() {
        loading = true; error = null
        scope.launch {
            try { tracks = ContentApi.dailySongs().filter { vm.store.isSourceEnabled(it.source) } }
            catch (e: Exception) { error = e.message ?: "每日推荐加载失败" }
            loading = false
        }
    }
    LaunchedEffect(Unit) { load() }
    val cal = java.util.Calendar.getInstance()
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "每日推荐")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(64.dp)
                        .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                        .background(c.selected),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "${cal.get(java.util.Calendar.DAY_OF_MONTH)}",
                            style = FlymeType.stat,
                            color = c.onInk,
                        )
                        Text(
                            "${cal.get(java.util.Calendar.MONTH) + 1}月",
                            style = FlymeType.micro,
                            color = c.onInk,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("今日推荐", style = FlymeType.section, color = c.ink)
                    Text(
                        "网易云官方每日推荐 ${tracks.size} 首，每天更新",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            if (tracks.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PlayAllButton(tracks.size) { vm.player.playQueue(tracks, 0) }
                    Box(
                        Modifier.height(48.dp)
                            .flymeClickable("存为歌单") {
                                val p = PlaylistIO.addPlaylistToStore(
                                    vm.store,
                                    "每日推荐 ${cal.get(java.util.Calendar.MONTH) + 1}月${cal.get(java.util.Calendar.DAY_OF_MONTH)}日",
                                    tracks,
                                )
                                vm.toast("已存为歌单「${p.name}」")
                            }
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.inset)
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("存为歌单", style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold, color = c.ink)
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        when {
            loading -> item { LoadingCard("正在加载每日推荐…") }
            error != null -> item { EmptyCard("每日推荐没加载出来", error!!, "重试") { load() } }
            tracks.isEmpty() -> item { EmptyCard("今天还没有推荐", "稍后再来看看。", "重试") { load() } }
            else -> item { TrackListCard(vm, tracks) }
        }
    }
}

// ================= 私人 FM =================

/**
 * FM 续播引擎：独立于页面存活，队列快播完时自动向官方 FM 接口
 * 再拉一批追加（无限续播）。用户切去播别的队列时自动停止续播；
 * 点「停止 FM」只停续播，不停当前歌曲。
 */
object FmEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val fmKeys = mutableSetOf<String>()
    private var observeJob: Job? = null
    @Volatile private var fetching = false

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    fun start(vm: AppViewModel, content: ContentStore) {
        val cur = vm.player.state.value.current
        if (_active.value && cur != null && cur.key in fmKeys) return
        _error.value = null
        scope.launch {
            try {
                val batch = ContentApi.fmSongs(5, content.fmDisliked.value)
                    .filter { vm.store.isSourceEnabled(it.source) }
                fmKeys.clear()
                fmKeys.addAll(batch.map { it.key })
                _active.value = true
                vm.player.playQueue(batch, 0)
                observe(vm, content)
            } catch (e: Exception) {
                _active.value = false
                _error.value = e.message ?: "私人 FM 启动失败"
            }
        }
    }

    private fun observe(vm: AppViewModel, content: ContentStore) {
        observeJob?.cancel()
        observeJob = scope.launch {
            vm.player.state.collect { s ->
                val cur = s.current ?: return@collect
                if (!_active.value) return@collect
                if (cur.key !in fmKeys) {
                    // 用户已切去播其他队列，停止续播
                    stop()
                    return@collect
                }
                val remaining = s.queue.size - 1 - s.currentIndex
                if (remaining <= 2 && !fetching) {
                    fetching = true
                    scope.launch {
                        try {
                            val batch = ContentApi.fmSongs(3, content.fmDisliked.value)
                        .filter { vm.store.isSourceEnabled(it.source) }
                                .filter { it.key !in fmKeys }
                            if (batch.isNotEmpty()) {
                                fmKeys.addAll(batch.map { it.key })
                                vm.player.enqueue(batch)
                            }
                        } catch (e: Exception) {
                            _error.value = "FM 续播拉取失败：${e.message ?: "网络异常"}，播完当前队列后点重新开始"
                        } finally {
                            fetching = false
                        }
                    }
                }
            }
        }
    }

    fun skip(vm: AppViewModel, content: ContentStore) {
        val s = vm.player.state.value
        if (s.currentIndex + 1 < s.queue.size) {
            vm.player.next()
            return
        }
        scope.launch {
            try {
                val batch = ContentApi.fmSongs(3, content.fmDisliked.value)
                        .filter { vm.store.isSourceEnabled(it.source) }
                fmKeys.addAll(batch.map { it.key })
                _active.value = true
                vm.player.playQueue(s.queue + batch, s.queue.size)
                observe(vm, content)
            } catch (e: Exception) {
                _error.value = e.message ?: "FM 拉取下一首失败"
            }
        }
    }

    fun stop() {
        _active.value = false
        observeJob?.cancel()
        observeJob = null
    }
}

@Composable
fun PersonalFmPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val content = rememberContentStore()
    val active by FmEngine.active.collectAsState()
    val fmError by FmEngine.error.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val current = playerState.current
    val inFm = active && current != null

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "私人 FM")
            Text(
                "网易云官方私人 FM，一首接一首无限续播；喜欢进收藏，不喜欢以后不再推。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
        }
        if (!inFm) {
            item {
                FlymeCard(Modifier.fillMaxWidth(), radius = FlymeTokens.radiusHero.value.toInt()) {
                    Column(
                        Modifier.fillMaxWidth().padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.size(72.dp)
                                .clip(CircleShape).background(c.selected),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Radio, null,
                                tint = c.onInk,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Text("私人 FM", style = FlymeType.section, color = c.ink)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            fmError ?: "点开始，FM 会一直播下去，离开这个页面也不会停。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                        Spacer(Modifier.height(16.dp))
                        InkPillButton("开始收听") { FmEngine.start(vm, content) }
                    }
                }
            }
        } else {
            val track = current!!
            item {
                FlymeCard(Modifier.fillMaxWidth(), radius = FlymeTokens.radiusHero.value.toInt()) {
                    Column(
                        Modifier.fillMaxWidth().padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CoverImage(
                            playerState.coverUrl.ifBlank { vm.coverOf(track) },
                            track.name, 200, FlymeTokens.radiusHero.value.toInt(),
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(track.name, style = FlymeType.section, color = c.ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.artistText, style = FlymeType.body,
                            color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (fmError != null) {
                            Spacer(Modifier.height(8.dp))
                            Text(friendlyErrorMessage(fmError), style = FlymeType.caption, color = c.warn)
                        }
                        Spacer(Modifier.height(16.dp))
                        val isFav = favorites.any { it.key == track.key }
                        // 纯图标圆钮，无下方文字（读屏标签保留）
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            InsetIconButton(
                                icon = Icons.Outlined.ThumbDown, desc = "不喜欢，跳过这首",
                                visualSize = 52, touchSize = 56, iconSize = 23, tint = c.ink,
                            ) {
                                content.dislikeFm(track.key)
                                vm.toast("已减少这类推荐")
                                FmEngine.skip(vm, content)
                            }
                            InkCircleButton(
                                icon = if (playerState.isPlaying) Icons.Filled.Pause
                                else Icons.Filled.PlayArrow,
                                desc = if (playerState.isPlaying) "暂停" else "播放",
                                size = 68, iconSize = 34,
                            ) { vm.player.togglePlay() }
                            InsetIconButton(
                                icon = Icons.Filled.SkipNext, desc = "跳过",
                                visualSize = 52, touchSize = 56, iconSize = 26, tint = c.ink,
                            ) { FmEngine.skip(vm, content) }
                        }
                        Spacer(Modifier.height(12.dp))
                        // 喜欢/评论/停止 FM：纯图标圆钮，无文字（读屏标签保留）
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            InsetIconButton(
                                icon = if (isFav) Icons.Filled.Favorite
                                else Icons.Outlined.FavoriteBorder,
                                desc = if (isFav) "已喜欢，取消收藏" else "喜欢，收藏这首",
                                visualSize = 46, touchSize = 52, iconSize = 20,
                                active = isFav, tint = if (isFav) null else c.ink,
                            ) { vm.store.toggleFavorite(track) }
                            if (track.source == "netease") {
                                InsetIconButton(
                                    icon = Icons.Outlined.ModeComment, desc = "查看评论",
                                    visualSize = 46, touchSize = 52, iconSize = 20, tint = c.ink,
                                ) { vm.navigate(ContentComments(track)) }
                            }
                            InsetIconButton(
                                icon = Icons.Outlined.StopCircle, desc = "停止 FM 续播",
                                visualSize = 46, touchSize = 52, iconSize = 21, tint = c.ink,
                            ) {
                                FmEngine.stop()
                                vm.toast("FM 已停止续播，当前歌曲继续播放")
                            }
                        }
                    }
                }
            }
            val upcoming = playerState.queue.drop(playerState.currentIndex + 1).take(5)
            if (upcoming.isNotEmpty()) {
                item { SectionTitle("接下来") }
                item {
                    FlymeCard(Modifier.fillMaxWidth()) {
                        upcoming.forEachIndexed { offset, t ->
                            key("${t.key}:$offset") {
                            TrackRow(
                                track = t, coverUrl = vm.coverOf(t),
                                isFavorite = vm.store.isFavorite(t),
                                onClick = {
                                    // 按队列位置定位这一份，同 key 的
                                    // 已播旧份不能把点击串回去
                                    vm.player.playClicked(
                                        playerState.queue, t,
                                        playerState.currentIndex + 1 + offset,
                                    )
                                },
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

// ================= 歌曲评论 =================

@Composable
fun CommentsPage(vm: AppViewModel, track: Track) {
    val c = LocalFlyme.current
    var hot by remember { mutableStateOf<List<ContentApi.SongComment>>(emptyList()) }
    var latest by remember { mutableStateOf<List<ContentApi.SongComment>>(emptyList()) }
    var total by remember { mutableLongStateOf(0L) }
    var loading by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // 热门先露 5 条，点「展开全部」看完；最新按页加载，到底明说
    var hotExpanded by remember { mutableStateOf(false) }
    var noMore by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun load() {
        loading = true; error = null; noMore = false; hotExpanded = false
        scope.launch {
            try {
                val page = ContentApi.comments(track.id, offset = 0)
                hot = page.hot; latest = page.latest; total = page.total
                noMore = page.latest.size < 20 ||
                    (page.total > 0 && page.latest.size >= page.total)
            } catch (e: Exception) { error = e.message ?: "评论加载失败" }
            loading = false
        }
    }
    LaunchedEffect(track.id) { load() }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌曲评论")
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CoverImage(vm.coverOf(track), track.name, 56, FlymeTokens.radiusCover.value.toInt())
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(track.name, style = FlymeType.cardTitle, color = c.ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.artistText, style = FlymeType.caption, color = c.ink2)
                    }
                    if (total > 0) {
                        Text("${formatCount(total)} 条", style = FlymeType.caption, color = c.ink3)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("评论来自网易云音乐，只读展示", style = FlymeType.micro, color = c.ink3)
        }
        when {
            loading -> item { Spacer(Modifier.height(12.dp)); LoadingCard("正在加载评论…") }
            error != null -> item {
                Spacer(Modifier.height(12.dp))
                EmptyCard("评论没加载出来", error!!, "重试") { load() }
            }
            hot.isEmpty() && latest.isEmpty() -> item {
                Spacer(Modifier.height(12.dp))
                EmptyCard("还没有评论", "这首歌在网易云暂时没有评论。")
            }
            else -> {
                if (hot.isNotEmpty()) {
                    item { SectionTitle("热门评论 · ${hot.size} 条") }
                    val shownHot = if (hotExpanded) hot else hot.take(5)
                    itemsIndexed(shownHot) { index, comment ->
                        CommentCard(comment, floorLabel = "热门 #${index + 1}")
                    }
                    if (hot.size > 5) {
                        item {
                            CommentMoreButton(
                                if (hotExpanded) "收起热门评论"
                                else "展开全部热门评论（共 ${hot.size} 条）",
                            ) { hotExpanded = !hotExpanded }
                        }
                    }
                }
                if (latest.isNotEmpty()) {
                    item { SectionTitle("最新评论") }
                    itemsIndexed(latest) { index, comment ->
                        CommentCard(comment, floorLabel = "#${index + 1}")
                    }
                    item {
                        if (noMore) {
                            Text(
                                "已显示全部评论",
                                style = FlymeType.caption, color = c.ink3,
                                modifier = Modifier.fillMaxWidth()
                                    .padding(vertical = 14.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        } else {
                            CommentMoreButton(
                                if (loadingMore) "加载中…" else "加载更多评论",
                                enabled = !loadingMore,
                            ) {
                                if (!loadingMore) {
                                    loadingMore = true
                                    scope.launch {
                                        try {
                                            val page = ContentApi.comments(
                                                track.id, offset = latest.size)
                                            latest = latest + page.latest
                                            if (page.latest.size < 20) noMore = true
                                            if (page.latest.isEmpty()) {
                                                vm.toast("没有更多评论了")
                                            }
                                        } catch (e: Exception) {
                                            vm.toast("加载失败：${e.message ?: "网络异常"}")
                                        }
                                        loadingMore = false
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

/**
 * 评论卡片（评论页与播放页评论弹窗共用）：明确边框 + 卡面，
 * 头像/昵称/时间一行，楼层与点赞数做成右侧小胶囊，正文完整
 * 显示（超长先露 6 行，点「展开全文」看完，不截断丢字）。
 */
@Composable
internal fun CommentCard(
    comment: ContentApi.SongComment,
    floorLabel: String? = null,
) {
    val c = LocalFlyme.current
    var expanded by remember(comment.nickname, comment.timeMs, comment.content) {
        mutableStateOf(false)
    }
    val longText = comment.content.length > 140
    FlymeCard(
        Modifier.fillMaxWidth().padding(bottom = 12.dp)
            .border(
                1.dp,
                c.ink.copy(alpha = if (c.dark) 0.20f else 0.13f),
                RoundedCornerShape(FlymeTokens.radiusCard),
            ),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CoverImage(comment.avatarUrl, comment.nickname, 42, 999)
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        comment.nickname, style = FlymeType.body,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    val meta = buildString {
                        if (comment.timeMs > 0) {
                            append(
                                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                                    .format(Date(comment.timeMs)),
                            )
                        }
                        if (comment.replyTo.isNotBlank()) {
                            if (isNotEmpty()) append(" · ")
                            append("回复 @${comment.replyTo}")
                        }
                    }
                    if (meta.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            meta, style = FlymeType.micro, color = c.ink3,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    if (floorLabel != null) {
                        Box(
                            Modifier.clip(RoundedCornerShape(999.dp))
                                .background(c.inset)
                                .border(
                                    0.75.dp,
                                    c.ink.copy(alpha = if (c.dark) 0.18f else 0.10f),
                                    RoundedCornerShape(999.dp),
                                )
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                floorLabel, style = FlymeType.micro,
                                fontWeight = FontWeight.SemiBold, color = c.ink2,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.ThumbUp, "点赞数",
                            tint = if (comment.likedCount > 0) c.emerald else c.ink3,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            formatCount(comment.likedCount),
                            style = FlymeType.caption,
                            fontWeight = FontWeight.SemiBold,
                            color = if (comment.likedCount > 0) c.ink else c.ink3,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                comment.content,
                style = FlymeType.body,
                color = c.ink,
                maxLines = if (longText && !expanded) 6 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
            )
            if (longText) {
                Spacer(Modifier.height(6.dp))
                Text(
                    if (expanded) "收起" else "展开全文",
                    style = FlymeType.label,
                    fontWeight = FontWeight.SemiBold, color = c.emerald,
                    modifier = Modifier
                        .flymeClickable(
                            if (expanded) "收起这条评论" else "展开这条评论全文",
                        ) { expanded = !expanded }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                )
            }
        }
    }
}

/** 评论区整行按钮（展开热门 / 加载更多共用）：带边框的胶囊行。 */
@Composable
internal fun CommentMoreButton(
    text: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier.fillMaxWidth().padding(bottom = 12.dp).height(50.dp)
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(c.inset)
            .border(
                1.dp,
                c.ink.copy(alpha = if (c.dark) 0.20f else 0.13f),
                RoundedCornerShape(FlymeTokens.radiusChip),
            )
            .flymeClickable(text, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, style = FlymeType.body,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
    }
}

// ================= MV 播放 =================

@Composable
fun MvPlayerPage(vm: AppViewModel, mvId: String, title: String) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    var info by remember { mutableStateOf<ContentApi.MvInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var quality by remember { mutableIntStateOf(-1) }
    val scope = rememberCoroutineScope()

    val exo = remember {
        ExoPlayer.Builder(context).build()
    }
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var playError by remember { mutableStateOf<String?>(null) }
    var fullscreen by remember { mutableStateOf(false) }

    fun play(url: String) {
        playError = null
        exo.setMediaItem(MediaItem.fromUri(url))
        exo.prepare()
        exo.playWhenReady = true
    }

    LaunchedEffect(mvId) {
        // 看 MV 时暂停音乐播放，避免两个声音叠在一起
        vm.player.pause()
        try {
            val mv = ContentApi.mvDetail(mvId)
            info = mv
            // 默认选最高可用清晰度
            val best = mv.urls.maxByOrNull { it.first } ?: mv.urls.first()
            quality = best.first
            play(best.second)
        } catch (e: Exception) {
            error = e.message ?: "MV 加载失败"
        }
    }
    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
            override fun onPlayerError(e: PlaybackException) {
                playError = "MV 播放失败（${e.errorCodeName}），可切换清晰度或重试"
            }
        }
        exo.addListener(listener)
        // 注册到画中画共享状态：按 Home 自动进小窗
        MvPipState.activeExo = exo
        onDispose {
            exo.removeListener(listener)
            if (MvPipState.activeExo === exo) MvPipState.activeExo = null
            exo.release()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            positionMs = exo.currentPosition.coerceAtLeast(0)
            durationMs = exo.duration.coerceAtLeast(0)
            delay(500)
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "MV")
            when {
                error != null -> EmptyCard("MV 没加载出来", error!!, "返回") { vm.back() }
                info == null -> LoadingCard("正在加载 MV…")
                else -> {
                    val mv = info!!
                    // 16:9 视频面
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(FlymeTokens.radiusInner)).background(Color.Black),
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                SurfaceView(ctx).also { exo.setVideoSurfaceView(it) }
                            },
                            // 退出画中画后重绑回本页 surface，避免黑屏
                            update = { exo.setVideoSurfaceView(it) },
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (!isPlaying && playError == null) {
                            Box(
                                Modifier.align(Alignment.Center).size(56.dp)
                                    .flymeClickable("播放 MV") { exo.play() }
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.45f))
                                    .border(0.5.dp, Color.White.copy(alpha = 0.18f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Filled.PlayArrow, null,
                                    tint = Color.White, modifier = Modifier.size(30.dp))
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(mv.name.ifBlank { title }, style = FlymeType.section, color = c.ink)
                    Text(
                        "${mv.artist} · 播放 ${formatCount(mv.playCount)}",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    if (playError != null) {
                        Spacer(Modifier.height(12.dp))
                        Text(friendlyErrorMessage(playError), style = FlymeType.caption, color = c.warn)
                    }
                    Spacer(Modifier.height(12.dp))
                    // 进度
                    Slider(
                        modifier = Modifier.a11ySlider(
                            "播放进度",
                            "${formatDuration(positionMs)} / ${formatDuration(durationMs)}",
                        ),
                        value = if (durationMs > 0)
                            positionMs.toFloat() / durationMs else 0f,
                        onValueChange = { f ->
                            if (durationMs > 0) exo.seekTo((f * durationMs).toLong())
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = c.selected,
                            activeTrackColor = c.selected,
                            inactiveTrackColor = c.inset,
                        ),
                    )
                    Row(Modifier.fillMaxWidth()) {
                        Text(formatDuration(positionMs), style = FlymeType.caption, color = c.ink2,
                            modifier = Modifier.weight(1f))
                        Text(formatDuration(durationMs), style = FlymeType.caption, color = c.ink2)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        InkCircleButton(
                            icon = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            desc = if (isPlaying) "暂停" else "播放",
                            size = 52, iconSize = 28,
                        ) { if (exo.isPlaying) exo.pause() else exo.play() }
                        // 清晰度切换（只列接口真实返回的档位）
                        mv.urls.forEach { (br, url) ->
                            val activeQ = br == quality
                            Box(
                                Modifier.minTouchTarget()
                                    .flymeClickable(
                                        "清晰度 ${br}p",
                                        role = androidx.compose.ui.semantics.Role.Tab,
                                        selected = activeQ,
                                    ) {
                                        if (!activeQ) {
                                            val pos = exo.currentPosition
                                            quality = br
                                            play(url)
                                            exo.seekTo(pos)
                                        }
                                    }
                                    .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                    .background(if (activeQ) c.selected else c.inset)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "${br}p", style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (activeQ) c.onInk else c.ink2,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        MvActionChip("全屏观看", primary = true) {
                            fullscreen = true
                        }
                        MvActionChip("画中画小窗") {
                            val activity = context as? Activity
                            if (activity == null ||
                                !MvPipState.enterPip(activity)
                            ) {
                                vm.toast("这台手机没能进入画中画，检查系统画中画权限")
                            }
                        }
                        MvActionChip("MV 队列") { vm.navigate(MvQueueHome) }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("MV 来自网易云音乐，清晰度以接口返回为准",
                        style = FlymeType.micro, color = c.ink3)
                }
            }
        }
    }
    if (fullscreen) {
        MvFullscreen(
            exo = exo,
            isPlaying = isPlaying,
            positionMs = positionMs,
            durationMs = durationMs,
            onExit = { fullscreen = false },
        )
    }
}

/** MV 操作胶囊：主操作 selected 实色、次操作 inset 实色，无阴影无描边。 */
@Composable
private fun MvActionChip(
    text: String,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier.height(48.dp)
            .flymeClickable(text, onClick = onClick)
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(if (primary) c.selected else c.inset)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, style = FlymeType.body,
            fontWeight = FontWeight.SemiBold,
            color = if (primary) c.onInk else c.ink,
        )
    }
}

/**
 * MV 全屏：横屏 + 隐藏系统栏，手势捏合缩放/拖动、双击放大还原，
 * 点按显隐控制条（播放暂停/进度/退出），退出恢复竖屏与系统栏。
 */
@Composable
private fun MvFullscreen(
    exo: ExoPlayer,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var showControls by remember { mutableStateOf(true) }

    DisposableEffect(Unit) {
        val activity = context as? Activity
        val prevOrientation = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            activity?.requestedOrientation =
                prevOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    Dialog(
        onDismissRequest = onExit,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            Modifier.fillMaxSize().background(Color.Black)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { showControls = !showControls },
                        onDoubleTap = {
                            if (scale > 1.05f) {
                                scale = 1f; offsetX = 0f; offsetY = 0f
                            } else scale = 2f
                        },
                    )
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 4f)
                        if (scale > 1f) {
                            offsetX += pan.x; offsetY += pan.y
                        } else {
                            offsetX = 0f; offsetY = 0f
                        }
                    }
                },
        ) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).also { exo.setVideoSurfaceView(it) }
                },
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale; scaleY = scale
                    translationX = offsetX; translationY = offsetY
                },
            )
            if (showControls) {
                // 顶部：退出全屏
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .padding(20.dp).size(48.dp)
                        .flymeClickable("退出全屏") { onExit() }
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.FullscreenExit, null,
                        tint = Color.White, modifier = Modifier.size(26.dp),
                    )
                }
                // 底部：播放/暂停 + 进度 + 时间
                Row(
                    Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth().padding(horizontal = 24.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(52.dp)
                            .flymeClickable(if (isPlaying) "暂停" else "播放") {
                                if (exo.isPlaying) exo.pause() else exo.play()
                            }
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (isPlaying) Icons.Filled.Pause
                            else Icons.Filled.PlayArrow,
                            null, tint = Color.White, modifier = Modifier.size(30.dp),
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(
                        formatDuration(positionMs), style = FlymeType.caption, color = Color.White,
                    )
                    Slider(
                        value = if (durationMs > 0)
                            positionMs.toFloat() / durationMs else 0f,
                        onValueChange = { f ->
                            if (durationMs > 0) exo.seekTo((f * durationMs).toLong())
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color.White,
                            inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                        ),
                        modifier = Modifier.weight(1f).padding(horizontal = 10.dp)
                            .a11ySlider(
                                "播放进度",
                                "${formatDuration(positionMs)} / ${formatDuration(durationMs)}",
                            ),
                    )
                    Text(
                        formatDuration(durationMs), style = FlymeType.caption, color = Color.White,
                    )
                }
            }
        }
    }
}

// ================= 关注歌手 =================

/** 检查一位关注歌手的更新并写回 ContentStore，返回结果说明。 */
suspend fun checkArtistUpdate(content: ContentStore, artist: FollowedArtist): String {
    val stats = ContentApi.artistStats(artist.id)
    val latest = try { ContentApi.latestAlbum(artist.id) } catch (e: Exception) { null }
    val newAlbums = stats.albumSize - artist.albumSize
    val newSongs = stats.musicSize - artist.musicSize
    val latestChanged = latest != null && artist.latestAlbumId.isNotBlank() &&
        latest.id != artist.latestAlbumId
    val hasUpdate = newAlbums > 0 || newSongs > 0 || latestChanged
    val note = when {
        latestChanged -> "新专辑《${latest!!.name}》"
        newAlbums > 0 -> "新增 $newAlbums 张专辑"
        newSongs > 0 -> "新增 $newSongs 首歌曲"
        else -> ""
    }
    content.updateFollow(
        artist.copy(
            name = stats.name.ifBlank { artist.name },
            coverUrl = stats.coverUrl.ifBlank { artist.coverUrl },
            albumSize = stats.albumSize,
            musicSize = stats.musicSize,
            latestAlbumId = latest?.id ?: artist.latestAlbumId,
            latestAlbumName = latest?.name ?: artist.latestAlbumName,
            lastCheckedAt = System.currentTimeMillis(),
            hasUpdate = hasUpdate || artist.hasUpdate,
            updateNote = note.ifBlank { artist.updateNote },
        )
    )
    return if (hasUpdate) "${stats.name}：$note" else "${stats.name}：暂无新作品"
}

@Composable
fun FollowedArtistsPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val content = rememberContentStore()
    val follows by content.follows.collectAsState()
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun checkAll() {
        if (checking || follows.isEmpty()) return
        checking = true
        scope.launch {
            var updates = 0
            var failures = 0
            // 顺序检查，避免并发打官方接口被风控
            for (artist in content.follows.value) {
                try {
                    val before = artist.hasUpdate
                    checkArtistUpdate(content, artist)
                    val after = content.follows.value
                        .firstOrNull { it.id == artist.id }?.hasUpdate == true
                    if (after && !before) updates++
                } catch (e: Exception) {
                    failures++
                }
                delay(300)
            }
            checking = false
            vm.toast(
                when {
                    failures == follows.size -> "检查失败，网络恢复后再试"
                    updates > 0 -> "发现 $updates 位歌手有新作品"
                    failures > 0 -> "检查完成，$failures 位歌手暂时查不到"
                    else -> "检查完成，暂无新作品"
                }
            )
        }
    }
    // 进页面自动检查一次（上次检查超过 6 小时才查，避免频繁请求）
    LaunchedEffect(Unit) {
        val stale = content.follows.value.any {
            System.currentTimeMillis() - it.lastCheckedAt > 6 * 3600_000L
        }
        if (stale) checkAll()
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "关注歌手") {
                if (follows.isNotEmpty()) {
                    GlassCircleButton(Icons.Outlined.Refresh, "检查更新") { checkAll() }
                }
            }
            Text(
                "本地关注，不需要账号。打开本页会自动检查新专辑/新歌，有更新会标出来。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            if (checking) {
                LoadingCard("正在检查歌手动态…")
                Spacer(Modifier.height(12.dp))
            }
        }
        if (follows.isEmpty()) {
            item {
                EmptyCard(
                    "还没有关注歌手",
                    "在歌手页点「关注」，新专辑和新歌会在这里提醒你。",
                )
            }
        } else {
            items(follows) { artist ->
                FlymeCard(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    onClick = {
                        content.markUpdateSeen(artist.id)
                        vm.navigate(Screen.ArtistDetail(artist.id, artist.name))
                    },
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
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
                            Text(artist.name, style = FlymeType.cardTitle, color = c.ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                when {
                                    artist.hasUpdate && artist.updateNote.isNotBlank() ->
                                        artist.updateNote
                                    artist.latestAlbumName.isNotBlank() ->
                                        "最新专辑《${artist.latestAlbumName}》"
                                    else -> "${artist.albumSize} 张专辑 · ${artist.musicSize} 首歌"
                                },
                                style = FlymeType.caption,
                                color = if (artist.hasUpdate) c.emerald else c.ink2,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (artist.lastCheckedAt > 0) {
                                Text(
                                    "上次检查 " + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                                        .format(Date(artist.lastCheckedAt)),
                                    style = FlymeType.micro, color = c.ink3,
                                )
                            }
                        }
                        InsetIconButton(
                            icon = Icons.Outlined.Close, desc = "取消关注 ${artist.name}",
                            visualSize = 34, touchSize = 44, iconSize = 16,
                        ) {
                            content.unfollow(artist.id)
                            vm.toast("已取消关注 ${artist.name}")
                        }
                    }
                }
            }
        }
    }
}

// ================= 音源健康自检 =================

@Composable
fun SourceHealthPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    var probes by remember { mutableStateOf<List<SourceHealth.Probe>>(emptyList()) }
    var running by remember { mutableStateOf(false) }
    var retrying by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun runAll() {
        if (running) return
        running = true
        scope.launch {
            probes = SourceHealth.probeAll(context, vm.store)
            running = false
        }
    }
    LaunchedEffect(Unit) { runAll() }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "音源健康自检") {
                GlassCircleButton(Icons.Outlined.Refresh, "一键重试") { runAll() }
            }
            Text(
                "逐个通道真实发请求检测：状态、延迟、被拦原因。播放时会自动按健康度换通道。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            if (running && probes.isEmpty()) {
                LoadingCard("正在逐个检测音源通道…")
                Spacer(Modifier.height(12.dp))
            }
        }
        items(probes) { probe ->
            val (dotColor, statusText) = when (probe.status) {
                SourceHealth.Status.OK -> c.emerald to "正常"
                SourceHealth.Status.WARN -> c.warn to "异常"
                SourceHealth.Status.BLOCKED -> c.warn to "被拦"
                SourceHealth.Status.ERROR -> c.warn to "连不上"
                SourceHealth.Status.NOT_CONFIGURED -> c.ink3 to "未配置"
            }
            FlymeCard(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(dotColor))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(probe.channel, style = FlymeType.cardTitle, color = c.ink,
                                modifier = Modifier.weight(1f))
                            Text(
                                "$statusText · ${probe.latencyMs}ms",
                                style = FlymeType.caption, color = dotColor,
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(probe.detail, style = FlymeType.caption, color = c.ink2)
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier.minTouchTarget()
                            .flymeClickable("重试检测 ${probe.channel}", enabled = retrying == null) {
                                if (retrying == null) {
                                    retrying = probe.channel
                                    scope.launch {
                                        val fresh = SourceHealth.probeOne(
                                            context, vm.store, probe.channel)
                                        probes = probes.map {
                                            if (it.channel == probe.channel) fresh else it
                                        }
                                        retrying = null
                                    }
                                }
                            }
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.inset)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (retrying == probe.channel) "检测中" else "重试",
                            style = FlymeType.label, color = c.ink,
                        )
                    }
                }
            }
        }
        item {
            SectionTitle("播放通道健康度")
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        ChannelHealth.summary(),
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "成功率与延迟来自本次打开 App 后的真实搜索/播放请求；被拦的通道会冷却 60 秒自动跳过。",
                        style = FlymeType.micro, color = c.ink3,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier.fillMaxWidth().height(48.dp)
                    .flymeClickable("一键重试全部", enabled = !running) { runAll() }
                    .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                    .background(c.selected),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (running) "检测中…" else "一键重试全部",
                    style = FlymeType.body, fontWeight = FontWeight.SemiBold,
                    color = c.onInk,
                )
            }
        }
    }
}
