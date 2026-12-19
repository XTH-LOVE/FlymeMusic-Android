package com.xthlove.flymemusic.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.Batch3BStore
import com.xthlove.flymemusic.data.BlindBoxRecord
import com.xthlove.flymemusic.data.PlaylistSummary
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.formatCount
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 31 歌单盲盒：每天一盒，按日期种子从真实歌单池里抽，
 * 生成即落盘密封，拆开动画后揭晓；当日只拆一次（存储层保证
 * 已拆的盒子不会被覆盖），重复进入看的是同一盒内容。
 *
 * 抽取来源（页面标注）：优先发现页当日推荐池缓存，其次现拉
 * 网易云推荐池；断网/音源关闭时退到你的收藏+最近播放拼一盒
 * 本地盲盒；什么都没有就报错重试，不编造歌单。
 */
private suspend fun generateBlindBox(
    vm: AppViewModel,
    store: Batch3BStore,
    date: String,
): BlindBoxRecord {
    val seed = date.hashCode().toLong() * 31L + 17L
    val rng = Random(seed)

    // 1) 在线歌单池
    var pool: List<PlaylistSummary> = vm.store.loadDailyDiscover()?.let { cache ->
        (cache.pool + cache.recommend + cache.moreRecommend + cache.toplists)
            .distinctBy { "${it.source}:${it.id}" }
            .filter { vm.store.isSourceEnabled(it.source) && it.id.isNotBlank() }
    } ?: emptyList()
    var poolLabel = "发现页今日推荐池"
    if (pool.isEmpty() && vm.store.isSourceEnabled("netease")) {
        pool = try {
            vm.netease.recommendPool()
        } catch (_: Exception) { emptyList() }
        poolLabel = "网易云推荐池"
    }
    if (pool.isNotEmpty()) {
        // 按 id 排序后用日期种子抽：同一天池子内容不变则结果不变，
        // 且生成后立即落盘，之后池子刷新也不影响今天这盒
        val sorted = pool.sortedBy { "${it.source}:${it.id}" }
        val picked = sorted[rng.nextInt(sorted.size)]
        val tracks: List<Track> = if (picked.source == "netease") {
            try {
                vm.netease.playlistDetail(picked.id).tracks.take(30)
            } catch (_: Exception) { emptyList() }
        } else emptyList()
        return BlindBoxRecord(
            date = date,
            generatedAt = System.currentTimeMillis(),
            playlist = picked,
            tracks = tracks,
            sourceLabel = poolLabel,
        ).also { store.saveBlindBox(it) }
    }

    // 2) 本地兜底：收藏 + 最近播放，日期种子洗牌取 12 首
    val local = (vm.store.favorites.value + vm.store.recents.value)
        .distinctBy { it.key }
    if (local.isNotEmpty()) {
        return BlindBoxRecord(
            date = date,
            generatedAt = System.currentTimeMillis(),
            playlist = null,
            tracks = local.shuffled(rng).take(12),
            sourceLabel = "你的收藏与最近播放（在线歌单池暂时拉不到）",
        ).also { store.saveBlindBox(it) }
    }

    throw IllegalStateException("在线歌单池拉不到，本地也没有收藏/最近播放，先去听几首歌再来拆")
}

@Composable
fun BlindBoxPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val store = rememberBatch3BEngines(vm)
    val scope = rememberCoroutineScope()
    val blindBoxes by store.blindBoxes.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val saved by vm.store.savedPlaylists.collectAsState()
    val today = vm.store.todayKey()
    val todayBox = blindBoxes.firstOrNull { it.date == today }
    val history = blindBoxes.filter { it.date != today && it.opened }

    var generating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var opening by remember { mutableStateOf(false) }
    // 本次进入时是否已经拆过：拆过直接展示，不重播动画
    var revealed by remember(today) { mutableStateOf(false) }
    LaunchedEffect(todayBox?.opened) {
        if (todayBox?.opened == true && !opening) revealed = true
    }

    fun ensureBox() {
        if (generating || store.blindBox(today) != null) return
        generating = true
        error = null
        scope.launch {
            try {
                generateBlindBox(vm, store, today)
            } catch (e: Exception) {
                error = e.message ?: "盲盒生成失败，检查网络后重试"
            } finally {
                generating = false
            }
        }
    }
    LaunchedEffect(today) { ensureBox() }

    // 已拆但歌曲没拉到（生成时详情接口失败）：进页面补拉一次，不重抽
    LaunchedEffect(todayBox?.opened, todayBox?.tracks?.isEmpty()) {
        val box = todayBox ?: return@LaunchedEffect
        val playlist = box.playlist ?: return@LaunchedEffect
        if (box.opened && box.tracks.isEmpty() && playlist.source == "netease") {
            try {
                val tracks = vm.netease.playlistDetail(playlist.id).tracks.take(30)
                if (tracks.isNotEmpty()) store.saveBlindBox(box.copy(tracks = tracks))
            } catch (_: Exception) { /* 保持空，页面提示打开歌单详情看 */ }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌单盲盒")
            Text(
                "每天一盒，按日期抽好封存，拆开才知道里面是哪张歌单。" +
                    "今天拆过就定格了，明天换新的一盒。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(18.dp))
        }

        when {
            generating && todayBox == null -> item {
                LoadingCard("正在为今天封存一盒…")
            }
            error != null && todayBox == null -> item {
                EmptyState(
                    "盲盒还没封好", error ?: "生成失败",
                    icon = Icons.Outlined.CardGiftcard, action = "重试",
                ) { ensureBox() }
            }
            todayBox != null && !revealed -> item {
                BlindBoxSealed(
                    date = today,
                    opening = opening,
                    onOpen = {
                        if (!opening) {
                            opening = true
                            scope.launch {
                                delay(1050) // 与拆盒动画时长对齐
                                store.markBlindBoxOpened(today)
                                revealed = true
                                opening = false
                            }
                        }
                    },
                )
            }
            todayBox != null && revealed -> item {
                AnimatedVisibility(
                    visible = true,
                    enter = fadeIn(tween(420)) + slideInVertically(tween(420)) { it / 6 },
                ) {
                    BlindBoxRevealed(
                        vm = vm,
                        box = todayBox,
                        currentKey = playerState.current?.key,
                        favoriteKeys = favorites.map { it.key }.toSet(),
                        isSaved = todayBox.playlist?.let { p ->
                            saved.any { it.source == p.source && it.id == p.id }
                        } ?: false,
                    )
                }
            }
        }

        if (history.isNotEmpty()) {
            item { SectionTitle("往日盲盒") }
            items(history, key = { it.date }, contentType = { "blindbox-history" }) { box ->
                FlymeCard(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    onClick = {
                        val p = box.playlist
                        when {
                            p != null -> vm.navigate(Screen.PlaylistDetail(p))
                            box.tracks.isNotEmpty() ->
                                vm.player.playClicked(box.tracks, box.tracks.first(), 0)
                        }
                    },
                    clickLabel = "${box.date} 的盲盒：${box.playlist?.name ?: "本地歌曲盲盒"}",
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CoverImage(box.playlist?.coverUrl ?: "", box.playlist?.name ?: "盲盒", 52, 12)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                box.playlist?.name ?: "本地歌曲盲盒 · ${box.tracks.size} 首",
                                style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${box.date} 拆开 · ${box.sourceLabel}",
                                style = FlymeType.caption, color = c.ink2,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text("›", style = FlymeType.titleLarge, color = c.ink3)
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(14.dp))
            Batch3BNote(
                "抽取方式：用今天的日期做种子，从歌单池里抽一张，生成后立即" +
                    "封存落盘——同一天反复进页面、刷新发现页都不会换盒。" +
                    "来源在揭晓页标注；断网时用你的收藏与最近播放拼本地盲盒，也会明说。",
            )
        }
    }
}

/** 密封态：盒子 + 丝带，点按后摇晃放大、彩纸迸发，再揭晓。 */
@Composable
private fun BlindBoxSealed(date: String, opening: Boolean, onOpen: () -> Unit) {
    val c = LocalFlyme.current
    val progress = remember { Animatable(0f) }
    LaunchedEffect(opening) {
        if (opening) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(1000))
        }
    }
    val p = progress.value
    // 摇晃：前 60% 左右摆动渐强，后 40% 放大淡出
    val shake = if (opening && p < 0.6f) sin(p / 0.6f * Math.PI * 6).toFloat() * (p / 0.6f) * 7f else 0f
    val scale = if (opening) 1f + (p - 0.6f).coerceAtLeast(0f) / 0.4f * 0.35f else 1f
    val alpha = if (opening) 1f - ((p - 0.75f).coerceAtLeast(0f) / 0.25f) else 1f

    FlymeCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 34.dp, horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (opening && p > 0.55f) {
                    ConfettiBurst(((p - 0.55f) / 0.45f).coerceIn(0f, 1f))
                }
                Box(
                    Modifier.size(132.dp)
                        .graphicsLayer {
                            rotationZ = shake
                            scaleX = scale
                            scaleY = scale
                            this.alpha = alpha
                        }
                        .clip(RoundedCornerShape(30.dp))
                        .background(c.inset),
                    contentAlignment = Alignment.Center,
                ) {
                    // 丝带十字
                    Box(Modifier.width(18.dp).fillMaxSize().background(c.hairline))
                    Box(Modifier.height(18.dp).fillMaxSize().background(c.hairline))
                    Icon(
                        Icons.Outlined.CardGiftcard, null,
                        tint = c.ink, modifier = Modifier.size(56.dp),
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(
                if (opening) "拆开中…" else "今天的盲盒",
                style = FlymeType.sheetTitle,
                fontWeight = FontWeight.Bold, color = c.ink,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "$date · 里面是一张真实歌单，拆开才知道",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(18.dp))
            InkPillButton(if (opening) "拆开中…" else "拆开盲盒") { onOpen() }
        }
    }
}

/** 彩纸迸发：24 个圆点按固定角度飞散+下落，纯 Canvas 无素材。 */
@Composable
private fun ConfettiBurst(progress: Float) {
    val c = LocalFlyme.current
    val colors = listOf(c.emerald, c.warn, c.ink2, Color(0xFFE8B84B), Color(0xFF7FB3D5))
    Canvas(Modifier.size(240.dp)) {
        val center = Offset(size.width / 2, size.height / 2)
        for (i in 0 until 28) {
            val angle = i * (Math.PI * 2 / 28) + (i % 5) * 0.13
            val dist = (46f + (i % 7) * 13f) * progress * density
            val fall = progress * progress * 52f * density
            val pos = Offset(
                center.x + (cos(angle) * dist).toFloat(),
                center.y + (sin(angle) * dist).toFloat() + fall,
            )
            drawCircle(
                color = colors[i % colors.size].copy(alpha = (1f - progress).coerceIn(0f, 1f)),
                radius = (3.5f + (i % 3)) * density,
                center = pos,
            )
        }
    }
}

/** 揭晓态：歌单信息 + 歌曲列表 + 播放/收藏/进详情。 */
@Composable
private fun BlindBoxRevealed(
    vm: AppViewModel,
    box: BlindBoxRecord,
    currentKey: String?,
    favoriteKeys: Set<String>,
    isSaved: Boolean,
) {
    val c = LocalFlyme.current
    val playlist = box.playlist
    Column {
        FlymeCard(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                CoverImage(playlist?.coverUrl ?: "", playlist?.name ?: "本地盲盒", 76, 18)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        playlist?.name ?: "本地歌曲盲盒",
                        style = FlymeType.sheetTitle,
                        fontWeight = FontWeight.Bold, color = c.ink,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        buildString {
                            append(box.sourceLabel)
                            if (playlist != null && playlist.trackCount > 0) {
                                append(" · ${playlist.trackCount} 首")
                            }
                            if (playlist != null && playlist.playCount > 0) {
                                append(" · 播放 ${formatCount(playlist.playCount)}")
                            }
                        },
                        style = FlymeType.caption, color = c.ink2,
                    )
                    val description = playlist?.description
                    if (!description.isNullOrBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            description,
                            style = FlymeType.caption, color = c.ink2,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Row(
                Modifier.padding(horizontal = 18.dp).padding(bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (box.tracks.isNotEmpty()) {
                    InkPillButton("播放全部 ${box.tracks.size} 首") {
                        vm.player.playQueue(box.tracks, 0)
                    }
                }
                if (playlist != null) {
                    Box(
                        Modifier.height(48.dp)
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.inset)
                            .flymeClickable(
                                if (isSaved) "取消收藏这张歌单" else "收藏这张歌单",
                            ) {
                                val nowSaved = vm.store.toggleSavedPlaylist(playlist)
                                vm.toast(if (nowSaved) "已收藏到「我的歌单」" else "已取消收藏")
                            }
                            .padding(horizontal = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (isSaved) Icons.Outlined.Favorite
                                else Icons.Outlined.FavoriteBorder,
                                null, tint = c.ink, modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (isSaved) "已收藏" else "收藏歌单",
                                style = FlymeType.body,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                        }
                    }
                    Box(
                        Modifier.height(48.dp)
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.inset)
                            .flymeClickable("打开歌单详情") {
                                vm.navigate(Screen.PlaylistDetail(playlist))
                            }
                            .padding(horizontal = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "歌单详情", style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            "今天已拆过，明天同一时间换新的一盒。",
            style = FlymeType.caption, color = c.ink2,
        )

        if (box.tracks.isNotEmpty()) {
            SectionTitle("盒中歌曲")
            FlymeCard(Modifier.fillMaxWidth()) {
                box.tracks.take(15).forEachIndexed { i, t ->
                    key("${t.key}:$i") {
                        TrackRow(
                            track = t,
                            coverUrl = vm.coverOf(t),
                            isFavorite = t.key in favoriteKeys,
                            isCurrent = t.key == currentKey,
                            onClick = { vm.player.playClicked(box.tracks, t, i) },
                            onToggleFavorite = { vm.store.toggleFavorite(t) },
                        )
                    }
                }
                if (box.tracks.size > 15) {
                    Text(
                        "还有 ${box.tracks.size - 15} 首，播放全部或进歌单详情查看",
                        style = FlymeType.caption, color = c.ink2,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        } else if (playlist != null) {
            Spacer(Modifier.height(12.dp))
            Batch3BNote("盒中歌曲列表暂时拉不到，点「歌单详情」可以查看并播放全部。")
        }
    }
}
