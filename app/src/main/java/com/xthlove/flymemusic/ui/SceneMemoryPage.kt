package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.Track
import java.util.Calendar

/**
 * 14. 回忆相册：按年月聚合真实播放历史（Store.events，上限 5000 条），
 * 每月最爱歌曲自动成册，封面拼贴，可播放该月歌单。
 *
 * 曲目还原：先按 trackKey 在收藏/最近/自建歌单/上次队列里找完整 Track；
 * 找不到的用 PlayEvent 里的歌名/歌手/来源拼一个最小 Track
 * （id 取自 trackKey），播放时走既有解析链，封面可能缺失用占位。
 * 聆听时长口径与统计页一致：按曲目时长估算，不是实际听完时长。
 */
internal data class SceneMemoryMonthData(
    val year: Int,
    val month: Int, // 1..12
    val playCount: Int,
    val listenMs: Long,
    val activeDays: Int,
    val topArtist: String,
    /** 该月歌曲按播放次数降序（同次数按最近播放），已还原为 Track。 */
    val tracks: List<Pair<Track, Int>>,
)

internal fun sceneMemoryMonths(
    events: List<PlayEvent>,
    knownTracks: List<Track>,
): List<SceneMemoryMonthData> {
    if (events.isEmpty()) return emptyList()
    val knownByKey = knownTracks.associateBy { it.key }
    fun resolve(e: PlayEvent): Track = knownByKey[e.trackKey] ?: run {
        val sep = e.trackKey.indexOf(':')
        Track(
            id = if (sep > 0) e.trackKey.substring(sep + 1) else e.trackKey,
            name = e.name,
            artists = listOf(e.artist),
            album = "",
            source = e.source.ifBlank { "netease" },
            durationMs = 0L, // 0.3.0起事件时长为真实聆听毫秒，非曲长，未知曲长置0
        )
    }
    val cal = Calendar.getInstance()
    return events
        .groupBy { e ->
            cal.timeInMillis = e.at
            cal.get(Calendar.YEAR) to (cal.get(Calendar.MONTH) + 1)
        }
        .map { (ym, monthEvents) ->
            val byTrack = monthEvents.groupBy { it.trackKey }
            val tracks = byTrack.values
                .map { list ->
                    val latest = list.maxBy { it.at }
                    resolve(latest) to list.size
                }
                .sortedWith(
                    compareByDescending<Pair<Track, Int>> { it.second }
                        .thenByDescending { pair ->
                            byTrack[pair.first.key]?.maxOf { it.at } ?: 0L
                        },
                )
            SceneMemoryMonthData(
                year = ym.first,
                month = ym.second,
                playCount = monthEvents.size,
                listenMs = monthEvents.sumOf { it.durationMs },
                activeDays = monthEvents.map { e ->
                    cal.timeInMillis = e.at
                    cal.get(Calendar.DAY_OF_MONTH)
                }.distinct().size,
                topArtist = monthEvents.groupingBy { it.artist }.eachCount()
                    .maxByOrNull { it.value }?.key ?: "",
                tracks = tracks,
            )
        }
        .sortedWith(compareByDescending<SceneMemoryMonthData> { it.year }
            .thenByDescending { it.month })
}

@Composable
private fun rememberSceneMonths(vm: AppViewModel): List<SceneMemoryMonthData> {
    val events by vm.store.events.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    return remember(events, favorites, recents, userPlaylists) {
        sceneMemoryMonths(
            events,
            favorites + recents + userPlaylists.flatMap { it.tracks } +
                vm.store.lastQueue,
        )
    }
}

/** 封面拼贴：最多 4 张，1 张全幅、2 张对半、3 张左大右二、4 张田字格。 */
@Composable
private fun CoverCollage(vm: AppViewModel, tracks: List<Track>, name: String) {
    val covers = tracks.take(4)
    Box(
        Modifier.fillMaxWidth().aspectRatio(1.6f)
            .clip(RoundedCornerShape(FlymeTokens.radiusInner)),
    ) {
        when {
            covers.isEmpty() -> Box(Modifier.fillMaxSize().background(LocalFlyme.current.inset), contentAlignment = Alignment.Center) { Text(name, color = LocalFlyme.current.ink3) }
            covers.size == 1 ->
                Box(Modifier.fillMaxSize()) {
                    CollageCell(vm, covers[0])
                }
            covers.size == 2 -> Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxSize()) { CollageCell(vm, covers[0]) }
                Box(Modifier.weight(1f).fillMaxSize()) { CollageCell(vm, covers[1]) }
            }
            covers.size == 3 -> Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1.4f).fillMaxSize()) { CollageCell(vm, covers[0]) }
                Column(Modifier.weight(1f).fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) { CollageCell(vm, covers[1]) }
                    Box(Modifier.weight(1f).fillMaxWidth()) { CollageCell(vm, covers[2]) }
                }
            }
            else -> Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Box(Modifier.weight(1f).fillMaxSize()) { CollageCell(vm, covers[0]) }
                    Box(Modifier.weight(1f).fillMaxSize()) { CollageCell(vm, covers[1]) }
                }
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Box(Modifier.weight(1f).fillMaxSize()) { CollageCell(vm, covers[2]) }
                    Box(Modifier.weight(1f).fillMaxSize()) { CollageCell(vm, covers[3]) }
                }
            }
        }
    }
}

@Composable
private fun CollageCell(vm: AppViewModel, track: Track) {
    val c = LocalFlyme.current
    val url = vm.coverOf(track)
    val cellRequest = rememberSizedImageRequest(url, 360)
    Box(
        Modifier.fillMaxSize().clip(RoundedCornerShape(2.dp)).background(c.inset),
        contentAlignment = Alignment.Center,
    ) {
        if (cellRequest != null) {
            AsyncImage(cellRequest, null, Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop)
        } else {
            Text(track.name.take(1).ifBlank { "♪" }, style = FlymeType.headline,
                fontWeight = FontWeight.SemiBold, color = c.ink3)
        }
    }
}

@Composable
fun SceneMemoryPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val months = rememberSceneMonths(vm)
    val events by vm.store.events.collectAsState()

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "回忆相册")
            Text(
                "按年月整理你的播放记录，每月最爱听的歌自动成册。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
        }
        if (months.isEmpty()) {
            item {
                EmptyState(
                    "还没有播放记录",
                    "听几首歌之后，这里会按月份长出你的回忆相册。",
                    icon = Icons.Outlined.PhotoAlbum,
                    action = "去发现页听歌",
                ) { vm.setTab(0) }
            }
        } else {
            items(months.size) { i ->
                val m = months[i]
                FlymeCard(
                    Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    onClick = { vm.navigate(SceneMemoryMonth(m.year, m.month)) },
                    clickLabel = "打开 ${m.year} 年 ${m.month} 月回忆相册",
                ) {
                    Column(Modifier.padding(14.dp)) {
                        CoverCollage(vm, m.tracks.map { it.first },
                            "${m.year}年${m.month}月")
                        Spacer(Modifier.height(12.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("${m.year} 年 ${m.month} 月",
                                    style = FlymeType.title,
                                    fontWeight = FontWeight.Bold, color = c.ink)
                                Text(
                                    "播放 ${m.playCount} 次 · ${m.activeDays} 天在听 · " +
                                        "约 ${"%.1f".format(m.listenMs / 3_600_000.0)} 小时" +
                                        if (m.topArtist.isNotBlank())
                                            " · 最常听 ${m.topArtist}" else "",
                                    style = FlymeType.caption, color = c.ink2,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                m.tracks.firstOrNull()?.let { (top, count) ->
                                    Text("本月最爱《${top.name}》· $count 次",
                                        style = FlymeType.caption,
                                        color = c.emerald,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            SceneActionChip(Icons.Outlined.PlayArrow, "播放本月") {
                                vm.player.playQueue(m.tracks.map { it.first }, 0)
                                vm.toast("正在播放 ${m.year} 年 ${m.month} 月的歌")
                            }
                        }
                    }
                }
            }
            item {
                SceneNote("数据来自本机播放记录（最多保留最近 5000 次），" +
                    "时长按曲目长度估算；已从收藏/最近消失的歌仍可尝试播放，" +
                    "封面可能缺失。当前共记录 ${events.size} 次播放。")
            }
        }
    }
}

@Composable
fun SceneMemoryMonthPage(vm: AppViewModel, year: Int, month: Int) {
    val c = LocalFlyme.current
    val months = rememberSceneMonths(vm)
    val data = months.firstOrNull { it.year == year && it.month == month }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "$year 年 $month 月")
            if (data == null) {
                EmptyState(
                    "这个月没有记录",
                    "播放记录可能已被清理，或这个月还没听过歌。",
                    icon = Icons.Outlined.PhotoAlbum,
                )
            } else {
                CoverCollage(vm, data.tracks.map { it.first }, "${year}年${month}月")
                Spacer(Modifier.height(14.dp))
                Text(
                    "播放 ${data.playCount} 次 · ${data.activeDays} 天在听 · " +
                        "约 ${"%.1f".format(data.listenMs / 3_600_000.0)} 小时 · " +
                        "${data.tracks.size} 首不同的歌" +
                        if (data.topArtist.isNotBlank())
                            " · 最常听 ${data.topArtist}" else "",
                    style = FlymeType.caption, color = c.ink2,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    InkPillButton("播放本月歌单") {
                        vm.player.playQueue(data.tracks.map { it.first }, 0)
                    }
                    SceneActionChip(Icons.Outlined.PlayArrow, "随机播放") {
                        vm.player.playQueue(
                            data.tracks.map { it.first }.shuffled(), 0)
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
        if (data != null) {
            item { SectionTitle("本月最爱") }
            items(data.tracks.size) { i ->
                val (track, count) = data.tracks[i]
                FlymeCard(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    onClick = {
                        vm.player.playClicked(data.tracks.map { it.first }, track, i)
                    },
                    clickLabel = "播放《${track.name}》，本月听了 $count 次",
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${i + 1}", style = FlymeType.cardTitle,
                            fontWeight = FontWeight.Bold,
                            color = if (i < 3) c.emerald else c.ink3,
                            modifier = Modifier.width(28.dp))
                        CoverImage(vm.coverOf(track), track.name, 48, 10)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(track.name, style = FlymeType.body,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(track.artistText, style = FlymeType.caption,
                                color = c.ink2, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                        Text("$count 次", style = FlymeType.caption,
                            color = c.ink2)
                    }
                }
            }
        }
    }
}
