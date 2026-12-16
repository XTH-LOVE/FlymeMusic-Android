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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.Track
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 21 时光机点歌：日历选日期 → 当天真实播放记录（Store.events，
 * 每次播放一条）→ 按当时顺序成队列播放。
 *
 * 数据口径如实标注：历史只存歌名/歌手/来源/时间/时长，不存封面与
 * 直链；回放时优先用收藏/最近/自建歌单里的完整 Track（带封面与
 * 平台私有字段），对不上的按来源+ID 重新解析，个别音源（如需要
 * 私有字段的平台）可能解析失败，播放器会报错而不是假装在播。
 * 没有记录的日子明说没有，不拿推荐歌冒充回忆。
 */
@Composable
fun TimeMachinePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val events by vm.store.events.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    val playerState by vm.player.state.collectAsState()

    val zone = remember { ZoneId.systemDefault() }
    val today = remember { LocalDate.now(zone) }
    // 有记录的日子 → 当天次数（日历格子上的点与数字）
    val byDay = remember(events) {
        events.groupBy {
            java.time.Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate()
        }
    }
    val earliestDay = remember(byDay) { byDay.keys.minOrNull() }
    var month by remember { mutableStateOf(YearMonth.from(today)) }
    var selected by remember {
        mutableStateOf(
            // 默认落在最近一个有记录的日子；完全没记录就停在今天
            byDay.keys.maxOrNull() ?: today,
        )
    }
    var dedupe by remember { mutableStateOf(false) }

    val dayEvents = remember(byDay, selected) {
        (byDay[selected] ?: emptyList()).sortedBy { it.at }
    }
    // 完整 Track 索引：收藏/最近/自建歌单里对得上的用原曲（封面/私有字段齐全）
    val trackIndex = remember(favorites, recents, userPlaylists) {
        buildMap {
            (favorites + recents + userPlaylists.flatMap { it.tracks })
                .forEach { put(it.key, it) }
        }
    }
    val queueTracks = remember(dayEvents, trackIndex, dedupe) {
        val src = if (dedupe) dayEvents.distinctBy { it.trackKey } else dayEvents
        src.take(200).map { ev -> trackIndex[ev.trackKey] ?: ev.toTrack() }
    }
    val unresolved = remember(dayEvents, trackIndex) {
        dayEvents.count { it.trackKey !in trackIndex }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "时光机点歌")
            Text(
                "选一天，把那天听过的歌按当时顺序整队回放。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))

            if (events.isEmpty()) {
                EmptyState(
                    "还没有播放记录",
                    "先听几首歌，记录攒下来之后就能按日期回放了。" +
                        "这里只用你的真实播放历史，不会拿推荐歌冒充回忆。",
                    icon = Icons.Outlined.History,
                )
                Spacer(Modifier.height(14.dp))
            } else {
                // 快捷日子：今天/昨天/一周前/去年今天，没记录也如实显示
                val shortcuts = listOf(
                    "今天" to today,
                    "昨天" to today.minusDays(1),
                    "一周前" to today.minusWeeks(1),
                    "去年今天" to today.minusYears(1),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    shortcuts.forEach { (label, date) ->
                        val count = byDay[date]?.size ?: 0
                        val active = selected == date
                        Box(
                            Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                                .background(if (active) c.ink else c.inset)
                                .flymeClickable(
                                    "$label，${date.monthValue}月${date.dayOfMonth}日，" +
                                        if (count > 0) "$count 次播放" else "没有记录",
                                ) {
                                    selected = date
                                    month = YearMonth.from(date)
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    label, fontSize = 14.sp, lineHeight = 18.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (active) c.onInk else c.ink,
                                )
                                Text(
                                    if (count > 0) "$count 首" else "无记录",
                                    fontSize = 11.sp, lineHeight = 14.sp,
                                    color = if (active) c.onInk else c.ink3,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))

                // ---- 日历 ----
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val canPrev = earliestDay == null ||
                                month > YearMonth.from(earliestDay)
                            GlassCircleButton(
                                Icons.Outlined.ChevronLeft, "上个月",
                            ) { if (canPrev) month = month.minusMonths(1) }
                            Text(
                                "${month.year} 年 ${month.monthValue} 月",
                                fontSize = 17.sp, lineHeight = 22.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.Center,
                            )
                            val canNext = month < YearMonth.from(today)
                            GlassCircleButton(
                                Icons.Outlined.ChevronRight, "下个月",
                            ) { if (canNext) month = month.plusMonths(1) }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(Modifier.fillMaxWidth()) {
                            listOf("一", "二", "三", "四", "五", "六", "日")
                                .forEach { w ->
                                    Text(
                                        w, fontSize = 12.sp, lineHeight = 16.sp,
                                        color = c.ink3, textAlign = TextAlign.Center,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                        }
                        Spacer(Modifier.height(6.dp))
                        val first = month.atDay(1)
                        val lead = first.dayOfWeek.value - 1 // 周一为首列
                        val cells = lead + month.lengthOfMonth()
                        val rows = (cells + 6) / 7
                        for (r in 0 until rows) {
                            Row(Modifier.fillMaxWidth()) {
                                for (col in 0 until 7) {
                                    val dayNum = r * 7 + col - lead + 1
                                    Box(
                                        Modifier.weight(1f).aspectRatio(1f),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (dayNum in 1..month.lengthOfMonth()) {
                                            val date = month.atDay(dayNum)
                                            val count = byDay[date]?.size ?: 0
                                            val isFuture = date.isAfter(today)
                                            val isSelected = date == selected
                                            Column(
                                                Modifier.size(44.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        when {
                                                            isSelected -> c.ink
                                                            count > 0 -> c.inset
                                                            else -> c.surface
                                                        },
                                                    )
                                                    .then(
                                                        if (isFuture) Modifier
                                                        else Modifier.flymeClickable(
                                                            "${date.monthValue}月${dayNum}日，" +
                                                                if (count > 0) "$count 次播放"
                                                                else "没有记录",
                                                        ) { selected = date },
                                                    ),
                                                horizontalAlignment =
                                                    Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.Center,
                                            ) {
                                                Text(
                                                    "$dayNum",
                                                    fontSize = 15.sp, lineHeight = 18.sp,
                                                    fontWeight = if (count > 0 || isSelected)
                                                        FontWeight.SemiBold
                                                    else FontWeight.Normal,
                                                    color = when {
                                                        isSelected -> c.onInk
                                                        isFuture -> c.ink3
                                                        count > 0 -> c.ink
                                                        else -> c.ink3
                                                    },
                                                )
                                                if (count > 0) {
                                                    Text(
                                                        "$count",
                                                        fontSize = 9.sp, lineHeight = 11.sp,
                                                        color = if (isSelected) c.onInk
                                                        else c.emerald,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "格子里的数字是当天播放次数；最早记录 " +
                                (earliestDay?.let {
                                    "${it.year} 年 ${it.monthValue} 月 ${it.dayOfMonth} 日"
                                } ?: "—") + "，共 ${byDay.size} 天有记录。",
                            fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))

                // ---- 当天清单 ----
                val dateLabel = "${selected.year} 年 ${selected.monthValue} 月 " +
                    "${selected.dayOfMonth} 日"
                Text(
                    dateLabel, fontSize = 20.sp, lineHeight = 26.sp,
                    fontWeight = FontWeight.Bold, color = c.ink,
                )
                Spacer(Modifier.height(6.dp))
                if (dayEvents.isEmpty()) {
                    Text(
                        "这一天没有播放记录。换一个带数字的日子试试。",
                        fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                    )
                } else {
                    val totalMin = dayEvents.sumOf { it.durationMs } / 60_000
                    val topArtist = dayEvents.groupingBy { it.artist }
                        .eachCount().maxByOrNull { it.value }
                    Text(
                        "听了 ${dayEvents.size} 次 · 约 $totalMin 分钟" +
                            (topArtist?.let { " · 最常听 ${it.key}（${it.value} 次）" } ?: ""),
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PlayAllButton(queueTracks.size) {
                            vm.player.playQueue(queueTracks, 0)
                            vm.toast("正在回放 $dateLabel 的 ${queueTracks.size} 首")
                        }
                        Box(
                            Modifier.clip(RoundedCornerShape(999.dp))
                                .background(if (dedupe) c.ink else c.inset)
                                .flymeClickable(
                                    if (dedupe) "已去重，点按恢复含重复" else "去重：同一首只留一次",
                                ) { dedupe = !dedupe }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Text(
                                if (dedupe) "已去重" else "去重",
                                fontSize = 13.sp, lineHeight = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (dedupe) c.onInk else c.ink2,
                            )
                        }
                    }
                    if (dayEvents.size > 200) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "当天记录超过 200 次，回放队列只取前 200 首。",
                            fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }

        // 当天曲目（时间顺序；重复播放如实重复出现，除非开了去重）
        if (dayEvents.isNotEmpty()) {
            val shown = if (dedupe) dayEvents.distinctBy { it.trackKey } else dayEvents
            val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
            items(shown.size, key = { "tm:$selected:$it:${shown[it].at}" }) { i ->
                val ev = shown[i]
                val track = queueTracks.getOrNull(i)
                val isCurrent = playerState.current?.key == ev.trackKey
                FlymeCard(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    onClick = {
                        if (track != null) vm.player.playQueue(queueTracks, i)
                    },
                    clickLabel = "从《${ev.name}》开始回放这一天",
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            java.time.Instant.ofEpochMilli(ev.at)
                                .atZone(zone).format(timeFmt),
                            fontSize = 13.sp, lineHeight = 17.sp, color = c.ink3,
                            modifier = Modifier.size(width = 48.dp, height = 20.dp),
                        )
                        CoverImage(
                            track?.let { vm.coverOf(it) } ?: "",
                            ev.name, 44, 10,
                        )
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                ev.name, fontSize = 16.sp, lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isCurrent) c.emerald else c.ink,
                                maxLines = 1,
                            )
                            Text(
                                "${ev.artist} · ${Track.SOURCE_LABELS[ev.source] ?: ev.source}",
                                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                                maxLines = 1,
                            )
                        }
                        if (ev.trackKey !in trackIndex) {
                            Text(
                                "重新解析", fontSize = 11.sp, lineHeight = 14.sp,
                                color = c.ink3,
                            )
                        }
                    }
                }
            }
            item {
                Spacer(Modifier.height(6.dp))
                Text(
                    if (unresolved > 0)
                        "其中 $unresolved 次记录不在收藏/最近/歌单里，播放时按来源和歌曲 ID " +
                            "重新解析直链与封面；个别音源需要平台私有字段，可能解析失败，" +
                            "失败时播放器会直接报错。"
                    else
                        "当天的歌都能在收藏/最近/歌单里对上完整信息，封面与直链照常解析。",
                    fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                )
            }
        }
    }
}

/** 历史记录还原成可播 Track：ID 从 trackKey（source:id）拆，封面/私有字段缺失。 */
private fun PlayEvent.toTrack(): Track {
    val sep = trackKey.indexOf(':')
    val id = if (sep >= 0) trackKey.substring(sep + 1) else trackKey
    return Track(
        id = id,
        name = name,
        artists = artist.split(" / ").filter { it.isNotBlank() },
        album = "",
        source = source,
        durationMs = durationMs,
    )
}
