package com.xthlove.flymemusic.ui

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import com.xthlove.flymemusic.data.Audiobook
import com.xthlove.flymemusic.data.AudiobookFile
import com.xthlove.flymemusic.data.PodcastApi
import com.xthlove.flymemusic.data.PodcastChapter
import com.xthlove.flymemusic.data.PodcastEpisode
import com.xthlove.flymemusic.data.PodcastFeed
import com.xthlove.flymemusic.data.PodcastStore
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.formatDuration
import com.xthlove.flymemusic.data.toTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data object PodcastHome : Screen

/**
 * 断点续播记录器：冷启动挂载（AppViewModel init），观察播放状态，
 * 播客/有声书每推进约 5 秒或暂停/听完时写一次进度。
 * 离开播客页、迷你播放器继续播时也照常记录。
 */
object PodcastProgressTracker {
    private var attached = false

    fun attach(vm: AppViewModel) {
        if (attached) return
        attached = true
        val store = PodcastStore.get(vm.getApplication())
        var lastKey: String? = null
        var lastSavedPos = -1L
        vm.viewModelScope.launch {
            vm.player.state.collect { s ->
                val cur = s.current ?: return@collect
                if (cur.source != "podcast" && cur.source != "audiobook") {
                    return@collect
                }
                val pos = s.positionMs
                val dur = if (s.durationMs > 0) s.durationMs else cur.durationMs
                val keyChanged = cur.key != lastKey
                val due = keyChanged ||
                    kotlin.math.abs(pos - lastSavedPos) >= 5_000 ||
                    !s.isPlaying
                if (!due || pos < 0) return@collect
                // 刚切到新一集且位置在开头：别把旧断点冲成 0
                if (keyChanged && pos < 3_000 && s.loading) return@collect
                lastKey = cur.key
                lastSavedPos = pos
                withContext(Dispatchers.IO) {
                    store.saveProgress(cur.key, pos, dur)
                }
            }
        }
    }
}

private val SPEED_OPTIONS = listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
private val SLEEP_OPTIONS = listOf(0, 15, 30, 45, 60)

/**
 * 播客 / 有声书模式：RSS 订阅（粘贴地址 / OPML 导入）、节目列表、
 * 倍速、断点续播、睡眠定时、章节（feed 真给了才显示）、
 * 本地有声书文件分组续播。播放复用主播放队列（连播/通知栏/
 * 迷你播放器全通），倍速与睡眠走播放器现成功能。
 */
@Composable
fun PodcastPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { PodcastStore.get(context) }
    val feeds by store.feeds.collectAsState()
    val books by store.books.collectAsState()
    val progress by store.progress.collectAsState()
    val playerState by vm.player.state.collectAsState()

    var tab by remember { mutableStateOf(0) } // 0 播客 1 有声书
    var feedInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf<String?>(null) }
    var selectedFeedUrl by remember { mutableStateOf<String?>(null) }
    var episodeQuery by remember { mutableStateOf("") }
    var expandedBook by remember { mutableStateOf<String?>(null) }
    var bookNameInput by remember { mutableStateOf("") }
    var speed by remember { mutableStateOf(store.speed) }

    val selectedFeed = feeds.firstOrNull { it.feedUrl == selectedFeedUrl }
    val current = playerState.current
    val spokenCurrent = current?.takeIf {
        it.source == "podcast" || it.source == "audiobook"
    }

    fun playEpisodes(feed: PodcastFeed, index: Int) {
        val tracks = feed.episodes.map { it.toTrack(feed) }
        val track = tracks.getOrNull(index) ?: return
        val resume = store.progressOf(track.key)?.resumeMs ?: 0
        vm.player.setSpeed(speed)
        vm.player.playClicked(tracks, track, index, startPositionMs = resume)
        if (resume > 0) {
            vm.toast("从 ${formatDuration(resume)} 断点续播")
        }
    }

    fun playBook(book: Audiobook, index: Int) {
        val tracks = book.files.map { it.toTrack(book) }
        val track = tracks.getOrNull(index) ?: return
        val resume = store.progressOf(track.key)?.resumeMs ?: 0
        vm.player.setSpeed(speed)
        vm.player.playClicked(tracks, track, index, startPositionMs = resume)
        if (resume > 0) {
            vm.toast("从 ${formatDuration(resume)} 断点续播")
        }
    }

    fun subscribe(url: String) {
        if (busy != null) return
        busy = "正在抓取订阅…"
        scope.launch {
            try {
                val feed = PodcastApi.fetchFeed(url)
                withContext(Dispatchers.IO) { store.upsertFeed(feed) }
                selectedFeedUrl = feed.feedUrl
                feedInput = ""
                vm.toast("已订阅《${feed.title}》，${feed.episodes.size} 集")
            } catch (e: Exception) {
                vm.toast(e.message ?: "订阅失败，检查地址后重试")
            } finally {
                busy = null
            }
        }
    }

    val opmlLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = "正在导入 OPML…"
            try {
                val xml = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)
                        ?.use {
                            com.xthlove.flymemusic.data.BoundedIo
                                .readTextCapped(it, 8 * 1024 * 1024)
                        }
                        ?: throw IllegalStateException("这个文件读不出来")
                }
                val urls = PodcastApi.parseOpml(xml)
                if (urls.isEmpty()) {
                    vm.toast("这个 OPML 里没有订阅地址")
                    return@launch
                }
                var ok = 0
                var fail = 0
                for (u in urls) {
                    busy = "正在导入订阅 ${ok + fail + 1}/${urls.size}…"
                    try {
                        val feed = PodcastApi.fetchFeed(u)
                        withContext(Dispatchers.IO) { store.upsertFeed(feed) }
                        ok++
                    } catch (_: Exception) {
                        fail++
                    }
                }
                vm.toast(
                    if (fail == 0) "OPML 导入完成：$ok 个订阅"
                    else "OPML 导入完成：成功 $ok 个，失败 $fail 个（地址失效或连不上）",
                )
            } catch (e: Exception) {
                vm.toast(e.message ?: "OPML 导入失败")
            } finally {
                busy = null
            }
        }
    }

    val bookLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            busy = "正在导入 ${uris.size} 个文件…"
            try {
                val read = withContext(Dispatchers.IO) {
                    uris.mapNotNull { uri ->
                        // 持久授权验证真的拿到才引用原文件；拿不到
                        // 就复制到私有目录，否则重启后章节播不了
                        val persisted = com.xthlove.flymemusic.data
                            .LocalImportFiles.tryPersistRead(context, uri)
                        val effective = if (persisted) {
                            uri
                        } else {
                            runCatching {
                                val name = audiobookDisplayName(context, uri)
                                Uri.fromFile(
                                    com.xthlove.flymemusic.data
                                        .LocalImportFiles.copyToPrivate(
                                            context, uri, "audiobooks",
                                            name.ifBlank { "audiobook.mp3" },
                                        ),
                                )
                            }.getOrNull()
                        }
                        effective?.let {
                            readAudiobookFile(context, it, uri)
                        }
                    }
                }
                if (read.isEmpty()) {
                    vm.toast("这些文件读不出来，换一批试试")
                    return@launch
                }
                // 分组：用户填了书名就整批一本；没填按文件内嵌专辑名分组，
                // 再没有就归到「我的有声书」。
                val groups = if (bookNameInput.isNotBlank()) {
                    mapOf(bookNameInput.trim() to read.map { it.first })
                } else {
                    read.groupBy { it.second.ifBlank { "我的有声书" } }
                        .mapValues { (_, v) -> v.map { it.first } }
                }
                withContext(Dispatchers.IO) {
                    groups.forEach { (name, files) ->
                        store.addBookFiles(name, "", files)
                    }
                }
                expandedBook = groups.keys.firstOrNull()
                vm.toast(
                    "已导入 ${read.size} 个文件，分到 ${groups.size} 本书，重启后仍在",
                )
            } catch (e: Exception) {
                vm.toast(e.message ?: "导入失败")
            } finally {
                busy = null
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "播客 · 有声书")
            Text(
                "订阅播客 RSS、导入本地有声书，倍速、断点续播、睡眠定时都在这里。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(14.dp))
            SegmentedControl(listOf("播客", "有声书"), tab) { tab = it }
            Spacer(Modifier.height(14.dp))

            if (spokenCurrent != null) {
                SpokenNowPlayingCard(
                    vm = vm,
                    track = spokenCurrent,
                    isPlaying = playerState.isPlaying,
                    positionMs = playerState.positionMs,
                    durationMs = playerState.durationMs,
                    speed = speed,
                    onSpeed = { s ->
                        speed = s
                        store.speed = s
                        vm.player.setSpeed(s)
                    },
                    sleepRemainMin = playerState.sleepRemainMin,
                    sleepAfterCurrent = playerState.sleepAfterCurrent,
                    chapters = chaptersForCurrent(feeds, spokenCurrent),
                    chaptersUrl = chaptersUrlForCurrent(feeds, spokenCurrent),
                )
                Spacer(Modifier.height(14.dp))
            }
            if (busy != null) {
                Text(busy!!, style = FlymeType.caption, color = c.ink2)
                Spacer(Modifier.height(10.dp))
            }
        }

        if (tab == 0) {
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "添加订阅", style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.height(8.dp))
                        FlymeTextField(
                            value = feedInput,
                            onValueChange = { feedInput = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = "粘贴播客 RSS 订阅地址",
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            InkPillButton("订阅") {
                                if (feedInput.isBlank()) {
                                    vm.toast("先粘贴订阅地址")
                                } else {
                                    subscribe(feedInput)
                                }
                            }
                            InkPillButton("导入 OPML") {
                                opmlLauncher.launch(
                                    arrayOf("text/*", "application/xml", "*/*"),
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "在播客 App 的分享/导出里能拿到 RSS 地址或 OPML 文件。",
                            style = FlymeType.micro, color = c.ink3,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
            }

            if (selectedFeed == null) {
                if (feeds.isEmpty()) {
                    item {
                        EmptyCard(
                            "还没有订阅",
                            "粘贴一个播客 RSS 地址，或导入 OPML 订阅列表",
                        )
                    }
                } else {
                    items(feeds, key = { it.feedUrl }) { feed ->
                        FeedRow(
                            feed = feed,
                            onOpen = {
                                selectedFeedUrl = feed.feedUrl
                                episodeQuery = ""
                            },
                            onRefresh = {
                                if (busy == null) {
                                    busy = "正在刷新《${feed.title}》…"
                                    scope.launch {
                                        try {
                                            val fresh =
                                                PodcastApi.fetchFeed(feed.feedUrl)
                                            withContext(Dispatchers.IO) {
                                                store.upsertFeed(fresh)
                                            }
                                            vm.toast(
                                                "《${fresh.title}》已刷新，${fresh.episodes.size} 集",
                                            )
                                        } catch (e: Exception) {
                                            vm.toast(
                                                e.message ?: "刷新失败，稍后再试",
                                            )
                                        } finally {
                                            busy = null
                                        }
                                    }
                                }
                            },
                            onRemove = {
                                scope.launch(Dispatchers.IO) {
                                    store.removeFeed(feed.feedUrl)
                                }
                                vm.toast("已取消订阅《${feed.title}》")
                            },
                        )
                    }
                }
            } else {
                val feed = selectedFeed
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CoverImage(feed.coverUrl, feed.title, 52, 14)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                feed.title, style = FlymeType.title,
                                fontWeight = FontWeight.Bold, color = c.ink,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                listOf(feed.author, "${feed.episodes.size} 集")
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · "),
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                        InkPillButton("全部订阅") { selectedFeedUrl = null }
                    }
                    if (feed.description.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            feed.description, style = FlymeType.caption,
                            color = c.ink2, maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    FlymeTextField(
                        value = episodeQuery,
                        onValueChange = { episodeQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "搜索这一档的节目",
                    )
                    Spacer(Modifier.height(12.dp))
                }
                val shown = feed.episodes.withIndex().filter { (_, ep) ->
                    episodeQuery.isBlank() ||
                        ep.title.contains(episodeQuery, ignoreCase = true)
                }
                if (shown.isEmpty()) {
                    item { EmptyCard("没找到节目", "换个关键词试试") }
                } else {
                    items(shown, key = { it.value.id }) { (index, ep) ->
                        EpisodeRow(
                            episode = ep,
                            feed = feed,
                            progress = progress["podcast:${ep.id}"],
                            isCurrent = current?.key == "podcast:${ep.id}",
                            isPlaying = playerState.isPlaying &&
                                current?.key == "podcast:${ep.id}",
                            onPlay = { playEpisodes(feed, index) },
                        )
                    }
                }
            }
        } else {
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "导入本地有声书", style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.height(8.dp))
                        FlymeTextField(
                            value = bookNameInput,
                            onValueChange = { bookNameInput = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = "书名（不填按文件专辑名分组）",
                        )
                        Spacer(Modifier.height(10.dp))
                        InkPillButton("选择音频文件") {
                            bookLauncher.launch(arrayOf("audio/*"))
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "一次选同一本书的全部章节文件，按文件名自然序排列连播；授权会持久保存，重启仍可播。",
                            style = FlymeType.micro, color = c.ink3,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            if (books.isEmpty()) {
                item {
                    EmptyCard(
                        "还没有有声书",
                        "导入手机里的有声书音频文件，按书分组、断点续播",
                    )
                }
            } else {
                items(books, key = { it.name }) { book ->
                    BookCard(
                        book = book,
                        expanded = expandedBook == book.name,
                        progress = progress,
                        currentKey = current?.key,
                        isPlaying = playerState.isPlaying,
                        onToggle = {
                            expandedBook =
                                if (expandedBook == book.name) null else book.name
                        },
                        onPlayFile = { index -> playBook(book, index) },
                        onContinue = {
                            // 继续听：最近更新断点所在文件，否则第一章
                            val tracks = book.files.map { it.toTrack(book) }
                            val idx = tracks.indices.maxByOrNull { i ->
                                progress[tracks[i].key]?.updatedAt ?: 0L
                            }?.takeIf { i ->
                                (progress[tracks[i].key]?.updatedAt ?: 0L) > 0
                            } ?: 0
                            playBook(book, idx)
                        },
                        onRemove = {
                            scope.launch(Dispatchers.IO) {
                                store.removeBook(book.name)
                            }
                            vm.toast("已移除《${book.name}》（文件本身不动）")
                        },
                    )
                }
            }
        }
    }
}

private fun chaptersForCurrent(
    feeds: List<PodcastFeed>, track: Track,
): List<PodcastChapter> {
    if (track.source != "podcast") return emptyList()
    val epId = track.id
    return feeds.firstNotNullOfOrNull { feed ->
        feed.episodes.firstOrNull { it.id == epId }?.chapters
            ?.takeIf { it.isNotEmpty() }
    } ?: emptyList()
}

private fun chaptersUrlForCurrent(
    feeds: List<PodcastFeed>, track: Track,
): String {
    if (track.source != "podcast") return ""
    return feeds.firstNotNullOfOrNull { feed ->
        feed.episodes.firstOrNull { it.id == track.id }?.chaptersUrl
            ?.takeIf { it.isNotBlank() }
    } ?: ""
}

/** 正在听的播客/有声书控制卡：倍速、睡眠、章节跳转。 */
@Composable
private fun SpokenNowPlayingCard(
    vm: AppViewModel,
    track: Track,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    speed: Float,
    onSpeed: (Float) -> Unit,
    sleepRemainMin: Int,
    sleepAfterCurrent: Boolean,
    chapters: List<PodcastChapter>,
    chaptersUrl: String,
) {
    val c = LocalFlyme.current
    var remoteChapters by remember(track.key, chaptersUrl) {
        mutableStateOf<List<PodcastChapter>>(emptyList())
    }
    var chaptersLoading by remember(track.key) { mutableStateOf(false) }
    var showChapters by remember(track.key) { mutableStateOf(false) }
    val allChapters = chapters.ifEmpty { remoteChapters }

    LaunchedEffect(track.key, chaptersUrl) {
        if (chapters.isEmpty() && chaptersUrl.isNotBlank()) {
            chaptersLoading = true
            remoteChapters = try {
                PodcastApi.fetchChapters(chaptersUrl)
            } catch (_: Exception) {
                emptyList()
            }
            chaptersLoading = false
        }
    }

    FlymeCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (track.source == "podcast") Icons.Outlined.Podcasts
                    else Icons.Outlined.LibraryBooks,
                    null, tint = c.ink, modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        track.name, style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${track.album} · ${formatDuration(positionMs)} / " +
                            formatDuration(
                                if (durationMs > 0) durationMs
                                else track.durationMs,
                            ),
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                InkCircleButton(
                    icon = Icons.Outlined.SkipPrevious, desc = "上一集",
                    size = 44, iconSize = 22,
                ) { vm.player.previous() }
                Spacer(Modifier.width(8.dp))
                InkCircleButton(
                    icon = if (isPlaying) Icons.Filled.Pause
                    else Icons.Filled.PlayArrow,
                    desc = if (isPlaying) "暂停" else "播放",
                    size = 52, iconSize = 28,
                ) { vm.player.togglePlay() }
                Spacer(Modifier.width(8.dp))
                InkCircleButton(
                    icon = Icons.Outlined.SkipNext, desc = "下一集",
                    size = 44, iconSize = 22,
                ) { vm.player.next() }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "倍速", style = FlymeType.caption,
                fontWeight = FontWeight.SemiBold, color = c.ink2,
            )
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SPEED_OPTIONS.forEach { s ->
                    ChipButton(
                        label = if (s == 1f) "1x" else "${s}x",
                        selected = kotlin.math.abs(speed - s) < 0.01f,
                    ) { onSpeed(s) }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Bedtime, null, tint = c.ink2,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    when {
                        sleepAfterCurrent -> "睡眠：播完本集停止"
                        sleepRemainMin > 0 -> "睡眠：约 $sleepRemainMin 分钟后停止"
                        else -> "睡眠定时"
                    },
                    style = FlymeType.caption,
                    fontWeight = FontWeight.SemiBold, color = c.ink2,
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SLEEP_OPTIONS.forEach { min ->
                    ChipButton(
                        label = if (min == 0) "关闭" else "$min 分钟",
                        selected = if (min == 0) {
                            sleepRemainMin == 0 && !sleepAfterCurrent
                        } else {
                            sleepRemainMin == min
                        },
                    ) {
                        vm.player.setSleepAfterCurrent(false)
                        vm.player.setSleepTimer(min)
                    }
                }
                ChipButton("播完本集", sleepAfterCurrent) {
                    vm.player.setSleepTimer(0)
                    vm.player.setSleepAfterCurrent(!sleepAfterCurrent)
                }
            }
            Spacer(Modifier.height(12.dp))
            when {
                chaptersLoading -> Text(
                    "正在读取章节…", style = FlymeType.caption,
                    color = c.ink3,
                )
                allChapters.isEmpty() -> Text(
                    "这集没有章节信息", style = FlymeType.caption,
                    color = c.ink3,
                )
                else -> {
                    ChipButton(
                        if (showChapters) "收起章节（${allChapters.size}）"
                        else "章节（${allChapters.size}）",
                        showChapters,
                    ) { showChapters = !showChapters }
                    if (showChapters) {
                        Spacer(Modifier.height(8.dp))
                        val activeIdx = allChapters.indexOfLast {
                            it.startMs <= positionMs
                        }
                        allChapters.forEachIndexed { i, ch ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .flymeClickable("跳到章节 ${ch.title}") {
                                        vm.player.seekTo(ch.startMs)
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    formatDuration(ch.startMs),
                                    style = FlymeType.caption,
                                    color = if (i == activeIdx) c.ink else c.ink3,
                                    fontWeight = if (i == activeIdx) {
                                        FontWeight.Bold
                                    } else {
                                        FontWeight.Normal
                                    },
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    ch.title, style = FlymeType.bodySmall,
                                    color = if (i == activeIdx) c.ink else c.ink2,
                                    fontWeight = if (i == activeIdx) {
                                        FontWeight.SemiBold
                                    } else {
                                        FontWeight.Normal
                                    },
                                    modifier = Modifier.weight(1f),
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
private fun ChipButton(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalFlyme.current
    Box(
        Modifier.height(38.dp)
            .flymeClickable(label, selected = selected, onClick = onClick)
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) c.ink else c.inset)
            .border(
                0.5.dp, if (selected) c.ink else c.hairline,
                RoundedCornerShape(999.dp),
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, style = FlymeType.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) c.onInk else c.ink2,
        )
    }
}

@Composable
private fun FeedRow(
    feed: PodcastFeed,
    onOpen: () -> Unit,
    onRefresh: () -> Unit,
    onRemove: () -> Unit,
) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .flymeClickable("打开播客 ${feed.title}", onClick = onOpen)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverImage(feed.coverUrl, feed.title, 52, 14)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    feed.title, style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOf(feed.author, "${feed.episodes.size} 集")
                        .filter { it.isNotBlank() }.joinToString(" · "),
                    style = FlymeType.caption, color = c.ink2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier.size(44.dp)
                    .flymeClickable("刷新 ${feed.title}", onClick = onRefresh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Refresh, null, tint = c.ink2,
                    modifier = Modifier.size(20.dp),
                )
            }
            Box(
                Modifier.size(44.dp)
                    .flymeClickable("取消订阅 ${feed.title}", onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.DeleteOutline, null, tint = c.ink3,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun EpisodeRow(
    episode: PodcastEpisode,
    feed: PodcastFeed,
    progress: com.xthlove.flymemusic.data.ListenProgress?,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit,
) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Column(
            Modifier.fillMaxWidth()
                .flymeClickable("播放 ${episode.title}", onClick = onPlay)
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        episode.title, style = FlymeType.body,
                        fontWeight = if (isCurrent) FontWeight.Bold
                        else FontWeight.SemiBold,
                        color = c.ink, maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = mutableListOf<String>()
                    if (episode.publishedAt > 0) {
                        meta.add(
                            SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
                                .format(Date(episode.publishedAt)),
                        )
                    }
                    if (episode.durationMs > 0) {
                        meta.add(formatDuration(episode.durationMs))
                    }
                    if (episode.chapters.isNotEmpty() ||
                        episode.chaptersUrl.isNotBlank()
                    ) {
                        meta.add("有章节")
                    }
                    when {
                        progress?.finished == true -> meta.add("已听完")
                        (progress?.resumeMs ?: 0) > 0 -> meta.add(
                            "听到 ${formatDuration(progress!!.positionMs)}",
                        )
                    }
                    if (meta.isNotEmpty()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            meta.joinToString(" · "), style = FlymeType.micro, color = c.ink3,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    null, tint = c.ink, modifier = Modifier.size(26.dp),
                )
            }
            if (progress != null && !progress.finished &&
                progress.fraction > 0f
            ) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress.fraction },
                    modifier = Modifier.fillMaxWidth().height(3.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = c.ink,
                    trackColor = c.inset,
                )
            }
        }
    }
}

@Composable
private fun BookCard(
    book: Audiobook,
    expanded: Boolean,
    progress: Map<String, com.xthlove.flymemusic.data.ListenProgress>,
    currentKey: String?,
    isPlaying: Boolean,
    onToggle: () -> Unit,
    onPlayFile: (Int) -> Unit,
    onContinue: () -> Unit,
    onRemove: () -> Unit,
) {
    val c = LocalFlyme.current
    val totalMs = book.files.sumOf { it.durationMs }
    val finishedCount = book.files.count {
        progress["audiobook:${it.id}"]?.finished == true
    }
    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Column(Modifier.padding(14.dp)) {
            Row(
                Modifier.fillMaxWidth()
                    .flymeClickable(
                        if (expanded) "收起 ${book.name}" else "展开 ${book.name}",
                        onClick = onToggle,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverImage("", book.name, 52, 14)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        book.name, style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        buildString {
                            append("${book.files.size} 个文件")
                            if (totalMs > 0) {
                                append(" · 共 ${formatDuration(totalMs)}")
                            }
                            if (finishedCount > 0) {
                                append(" · 听完 $finishedCount")
                            }
                        },
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                Text(
                    if (expanded) "收起" else "展开",
                    style = FlymeType.caption, color = c.ink2,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                InkPillButton("继续听") { onContinue() }
                ChipButton("移除这本书", false) { onRemove() }
            }
            if (expanded) {
                Spacer(Modifier.height(8.dp))
                book.files.forEachIndexed { index, file ->
                    val key = "audiobook:${file.id}"
                    val prog = progress[key]
                    Row(
                        Modifier.fillMaxWidth()
                            .flymeClickable("播放 ${file.title}") {
                                onPlayFile(index)
                            }
                            .padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                file.title, style = FlymeType.bodySmall,
                                color = if (currentKey == key) c.ink else c.ink2,
                                fontWeight = if (currentKey == key) {
                                    FontWeight.Bold
                                } else {
                                    FontWeight.Normal
                                },
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            val meta = mutableListOf<String>()
                            if (file.durationMs > 0) {
                                meta.add(formatDuration(file.durationMs))
                            }
                            when {
                                prog?.finished == true -> meta.add("已听完")
                                (prog?.resumeMs ?: 0) > 0 -> meta.add(
                                    "听到 ${formatDuration(prog!!.positionMs)}",
                                )
                            }
                            if (meta.isNotEmpty()) {
                                Text(
                                    meta.joinToString(" · "),
                                    style = FlymeType.micro,
                                    color = c.ink3,
                                )
                            }
                        }
                        Icon(
                            if (isPlaying && currentKey == key) {
                                Icons.Filled.Pause
                            } else {
                                Icons.Filled.PlayArrow
                            },
                            null, tint = c.ink2, modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun audiobookDisplayName(context: Context, uri: Uri): String {
    return try {
        context.contentResolver.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) ?: "" else ""
        } ?: ""
    } catch (_: Exception) {
        ""
    }
}

/**
 * 读有声书文件元数据：标题/时长/内嵌专辑名（分组用）。
 * [uri] 是实际播放地址（原 SAF Uri 或私有副本 file://），
 * 文件名从 [nameUri]（原始选择 Uri）取，私有副本的文件名是
 * 内容哈希，不能当章节名。
 */
private fun readAudiobookFile(
    context: Context, uri: Uri, nameUri: Uri = uri,
): Pair<AudiobookFile, String>? {
    val displayName = audiobookDisplayName(context, nameUri)
    var title = ""
    var album = ""
    var durationMs = 0L
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        title = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_TITLE,
        )?.trim() ?: ""
        album = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_ALBUM,
        )?.trim() ?: ""
        durationMs = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_DURATION,
        )?.toLongOrNull() ?: 0L
    } catch (_: Exception) {
        // 元数据读不到就用文件名，时长播放时以播放器为准
    } finally {
        try {
            retriever.release()
        } catch (_: Exception) {
        }
    }
    val fallback = displayName.substringBeforeLast('.').trim()
    val finalTitle = title.ifBlank { fallback }
    if (finalTitle.isBlank()) return null
    return AudiobookFile(uri.toString(), finalTitle, durationMs) to album
}
