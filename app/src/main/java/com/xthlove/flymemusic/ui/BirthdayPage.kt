package com.xthlove.flymemusic.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.birthYear
import com.xthlove.flymemusic.data.birthdayDay
import com.xthlove.flymemusic.data.birthdayMonth
import com.xthlove.flymemusic.data.birthdaySet
import com.xthlove.flymemusic.data.daysUntilBirthday
import com.xthlove.flymemusic.data.isBirthdayToday
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.random.Random

/**
 * 43. 生日歌单。
 *
 * - 设置生日月/日（出生年可选）：生日当天首页祝福卡
 *   （[BirthdayHomeCard]，协调者插到发现页顶部）+ 本页专属歌单；
 *   非生日可随时预览，倒计时如实显示。
 * - 专属歌单是真实歌曲：按「生日歌 / 出生那年经典 /
 *   成长年代经典」等关键词走现有搜索链（GdApi.search 网易云），
 *   结果按板块展示并标注搜索口径；没填出生年就只搜生日歌 +
 *   华语经典，明说口径，不假装知道年龄。另有一板块从你的
 *   收藏/最近播放里按日期种子抽歌（同一天结果稳定）。
 * - 搜索失败如实报错并可重试，不塞假歌单。
 */
@Composable
fun BirthdayPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()
    val scope = rememberCoroutineScope()

    var month by remember(settingsVer) { mutableIntStateOf(vm.store.birthdayMonth) }
    var day by remember(settingsVer) { mutableIntStateOf(vm.store.birthdayDay) }
    var yearText by remember(settingsVer) {
        mutableStateOf(
            vm.store.birthYear.takeIf { it > 0 }?.toString() ?: "",
        )
    }
    var sections by remember { mutableStateOf<List<Pair<String, List<Track>>>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var loadedFor by remember { mutableStateOf("") }

    val isToday = remember(settingsVer) { vm.store.isBirthdayToday() }
    val daysUntil = remember(settingsVer) { vm.store.daysUntilBirthday() }
    val birthYear = yearText.toIntOrNull() ?: 0

    fun queries(): List<Pair<String, String>> {
        val list = mutableListOf(
            "生日歌" to "生日快乐歌",
            "Happy Birthday" to "Happy Birthday",
        )
        if (birthYear in 1920..Calendar.getInstance().get(Calendar.YEAR)) {
            val decade = birthYear / 10 * 10
            list += "${birthYear}年 · 你出生那年的歌" to "${birthYear}年经典老歌"
            list += "${decade}年代经典" to "${decade}年代经典歌曲"
            val teenYear = birthYear + 18
            if (teenYear <= Calendar.getInstance().get(Calendar.YEAR)) {
                list += "${teenYear}年 · 十八岁那年" to "${teenYear}年热门歌曲"
            }
        } else {
            list += "华语经典" to "华语经典老歌"
            list += "经典怀旧" to "经典怀旧歌曲"
        }
        return list
    }

    fun load() {
        if (loading) return
        loading = true
        error = null
        scope.launch {
            try {
                val out = mutableListOf<Pair<String, List<Track>>>()
                val seen = mutableSetOf<String>()
                for ((title, query) in queries()) {
                    val tracks = try {
                        vm.gd.search("netease", query, page = 1, count = 12)
                    } catch (e: Exception) {
                        emptyList()
                    }.filter { seen.add(it.key) }.take(8)
                    if (tracks.isNotEmpty()) out += title to tracks
                }
                // 个人板块：收藏 + 最近播放，按今天日期种子抽，同一天稳定
                val personal = (favorites + recents).distinctBy { it.key }
                if (personal.isNotEmpty()) {
                    val seed = vm.store.todayKey().hashCode().toLong()
                    val picked = personal.shuffled(Random(seed)).take(8)
                    out += "从你的收藏与最近播放里挑的" to picked
                }
                if (out.isEmpty()) {
                    error = "歌单没加载出来，检查网络后重试"
                } else {
                    sections = out
                    loadedFor = "$month-$day-$birthYear"
                }
            } catch (e: Exception) {
                error = e.message ?: "歌单没加载出来"
            } finally {
                loading = false
            }
        }
    }

    // 进页自动预览一次；生日/出生年改了重新拉
    LaunchedEffect(month, day, birthYear) {
        if (loadedFor != "$month-$day-$birthYear") load()
    }

    val allTracks = sections.flatMap { it.second }.distinctBy { it.key }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "生日歌单")
            when {
                isToday -> {
                    Text(
                        "生日快乐！",
                        fontSize = 30.sp, lineHeight = 38.sp,
                        fontWeight = FontWeight.Bold, color = c.ink,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "今天是你的生日，这份歌单是为你准备的。" +
                            "愿新的一岁，喜欢的歌都单曲循环。",
                        fontSize = 15.sp, lineHeight = 21.sp, color = c.ink2,
                    )
                }
                vm.store.birthdaySet -> Text(
                    "距你的生日还有 $daysUntil 天，先预览这份专属歌单，" +
                        "生日当天首页会有祝福卡。",
                    fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                )
                else -> Text(
                    "设置生日后，生日当天首页会有祝福，" +
                        "这里会生成一份按年份与经典拼的专属歌单。非生日也能预览。",
                    fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                )
            }
            Spacer(Modifier.height(16.dp))

            // ---------- 生日设置 ----------
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    BatchBCardTitle("你的生日")
                    Spacer(Modifier.height(12.dp))
                    Text("月份", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                    Spacer(Modifier.height(8.dp))
                    BirthdayChips(
                        options = (1..12).map { "${it}月" },
                        selected = month - 1,
                    ) { i ->
                        month = i + 1
                        vm.store.birthdayMonth = month
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("日期", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                    Spacer(Modifier.height(8.dp))
                    BirthdayChips(
                        options = (1..31).map { "${it}日" },
                        selected = day - 1,
                    ) { i ->
                        day = i + 1
                        vm.store.birthdayDay = day
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "出生年（可选，填了才能按你出生那年选歌）",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = yearText,
                            onValueChange = { v ->
                                yearText = v.filter { it.isDigit() }.take(4)
                                if (yearText.length == 4) {
                                    vm.store.birthYear = yearText.toInt()
                                } else if (yearText.isEmpty()) {
                                    vm.store.birthYear = 0
                                }
                            },
                            placeholder = { Text("如 2005，可不填") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Number,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        if (vm.store.birthdaySet) {
                            Spacer(Modifier.width(12.dp))
                            Text(
                                "清除生日",
                                fontSize = 14.sp, lineHeight = 18.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink2,
                                modifier = Modifier
                                    .flymeClickable("清除已设置的生日") {
                                        month = 0; day = 0; yearText = ""
                                        vm.store.birthdayMonth = 0
                                        vm.store.birthdayDay = 0
                                        vm.store.birthYear = 0
                                        vm.toast("生日已清除")
                                    }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                            )
                        }
                    }
                    if (birthYear == 0) {
                        Spacer(Modifier.height(8.dp))
                        BatchBNote(
                            "没填出生年：歌单按生日歌 + 华语经典拼，" +
                                "不按你的年龄选歌。",
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))

            // ---------- 歌单操作 ----------
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    BatchBCardTitle(
                        if (isToday) "今日专属歌单" else "专属歌单预览",
                    )
                    BatchBNote(
                        if (allTracks.isNotEmpty()) {
                            "共 ${allTracks.size} 首真实歌曲，按板块标注来源口径"
                        } else {
                            "歌曲来自现有搜索链，失败会明说"
                        },
                    )
                }
                if (allTracks.isNotEmpty()) {
                    InkPillButton("播放全部") {
                        vm.player.playQueue(allTracks, 0)
                        vm.toast("开始播放生日歌单")
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            when {
                loading && sections.isEmpty() -> LoadingCard("正在拼你的生日歌单…")
                error != null && sections.isEmpty() -> EmptyCard(
                    "歌单没加载出来", error!!, action = "重试",
                ) { load() }
            }
            if (allTracks.isNotEmpty()) {
                Row {
                    Text(
                        "存为我的歌单",
                        fontSize = 14.sp, lineHeight = 18.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        modifier = Modifier
                            .flymeClickable("把生日歌单存为我的歌单") {
                                val name = if (isToday) "生日歌单"
                                else "生日歌单预览"
                                val playlist = vm.store.createPlaylist(name)
                                allTracks.forEach {
                                    vm.store.addToPlaylist(playlist.id, it)
                                }
                                vm.toast("已存为歌单「$name」，共 ${allTracks.size} 首")
                            }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "换一批",
                        fontSize = 14.sp, lineHeight = 18.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink2,
                        modifier = Modifier
                            .flymeClickable("重新加载生日歌单") { load() }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
        }

        sections.forEach { (title, tracks) ->
            item(key = "birthday-section:$title") {
                Spacer(Modifier.height(12.dp))
                SectionTitle(title)
            }
            trackRows(
                tracks = tracks,
                coverOf = { vm.coverOf(it) },
                isFavorite = { t -> favorites.any { it.key == t.key } },
                currentKey = playerState.current?.key,
                keyPrefix = "birthday:$title",
                onPlay = { index -> vm.player.playClicked(tracks, tracks[index], index) },
                onToggleFavorite = { vm.store.toggleFavorite(it) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BirthdayChips(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val c = LocalFlyme.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEachIndexed { i, label ->
            val active = i == selected
            Box(
                Modifier.clip(RoundedCornerShape(999.dp))
                    .background(if (active) c.ink else c.inset)
                    .flymeClickable(label, selected = active) { onSelect(i) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    label, fontSize = 14.sp, lineHeight = 18.sp,
                    fontWeight = if (active) FontWeight.SemiBold
                    else FontWeight.Medium,
                    color = if (active) {
                        if (c.dark) androidx.compose.ui.graphics.Color(0xFF111114)
                        else androidx.compose.ui.graphics.Color.White
                    } else c.ink2,
                )
            }
        }
    }
}

/**
 * 首页生日祝福卡：生日当天显示祝福 + 进歌单；生日前 7 天内
 * 显示倒计时；其余时间不占位（返回空）。协调者把本组件插到
 * 发现页列表顶部即可，onOpen 跳 [BatchBBirthday]。
 */
@Composable
fun BirthdayHomeCard(vm: AppViewModel, onOpen: () -> Unit) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val isToday = remember(settingsVer) { vm.store.isBirthdayToday() }
    val daysUntil = remember(settingsVer) { vm.store.daysUntilBirthday() }
    if (!isToday && daysUntil !in 1..7) return

    FlymeCard(
        Modifier.fillMaxWidth(),
        onClick = onOpen,
        clickLabel = if (isToday) "打开生日歌单" else "预览生日歌单",
    ) {
        Column(Modifier.padding(18.dp)) {
            Text(
                if (isToday) "生日快乐" else "生日快到了",
                fontSize = 22.sp, lineHeight = 28.sp,
                fontWeight = FontWeight.Bold, color = c.ink,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (isToday) {
                    "为你准备了一份专属歌单，点开听听今年的这一份。"
                } else {
                    "还有 $daysUntil 天就是你的生日，专属歌单可以先预览。"
                },
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                if (isToday) "打开生日歌单 ›" else "预览歌单 ›",
                fontSize = 14.sp, lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
        }
    }
}
