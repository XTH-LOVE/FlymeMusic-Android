package com.xthlove.flymemusic.ui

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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.ai.AiRadioSettings
import com.xthlove.flymemusic.ai.SmartIntroMode
import com.xthlove.flymemusic.data.MoodKind
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.WeatherApi
import com.xthlove.flymemusic.data.WeatherNow
import com.xthlove.flymemusic.data.moodQueriesLocal
import kotlinx.coroutines.launch
import java.util.Calendar

data object SmartRadioHome : Screen

/** 时段档位：按本地小时自动判定，也可手动指定。 */
private data class TimeSlot(
    val label: String,
    val queries: List<String>,
)

private val TIME_SLOTS = listOf(
    TimeSlot("清晨", listOf("清晨 轻快 华语", "早安 治愈")),
    TimeSlot("上午", listOf("工作 专注 轻音乐", "上午 清新 流行")),
    TimeSlot("午间", listOf("午后 放松 民谣", "午间 舒缓")),
    TimeSlot("下午", listOf("下午茶 爵士", "午后 慵懒 流行")),
    TimeSlot("傍晚", listOf("黄昏 治愈 华语", "下班 放松 流行")),
    TimeSlot("深夜", listOf("深夜 治愈 慢歌", "夜晚 安静 民谣")),
)

private fun autoTimeSlot(): TimeSlot {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when (hour) {
        in 5..8 -> TIME_SLOTS[0]
        in 9..11 -> TIME_SLOTS[1]
        in 12..13 -> TIME_SLOTS[2]
        in 14..17 -> TIME_SLOTS[3]
        in 18..21 -> TIME_SLOTS[4]
        else -> TIME_SLOTS[5]
    }
}

/**
 * 智能电台 + AI 串词：
 * - 按心情 / 时段（自动或手动）/ 真实天气（已设城市才查，
 *   没设如实说明并跳过）组合搜索词，真实音源搜索组队列。
 *   搜索词优先让 AI 模型按情境生成，模型不可用走本地词表，
 *   来源如实标注；歌曲一律来自真实搜索，不编造歌名。
 * - 串词：歌曲之间由 AI 生成串词文本（无 AI Key / 模型失败
 *   用本地模板并标注），可选 TTS 朗读，也可只看文本或关闭。
 *   开场串词在开播时生成，之后每首歌间串场走 AiRadioHost。
 */
@Composable
fun SmartRadioPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val scope = rememberCoroutineScope()
    val playerState by vm.player.state.collectAsState()
    val lastIntro by vm.ai.radio.lastIntro.collectAsState()
    val radioStatus by vm.ai.radio.status.collectAsState()

    var mood by remember { mutableStateOf(MoodKind.CALM) }
    var slotIndex by remember { mutableIntStateOf(-1) } // -1 自动
    var useWeather by remember { mutableStateOf(true) }
    var weather by remember { mutableStateOf<WeatherNow?>(null) }
    var weatherNote by remember { mutableStateOf<String?>(null) }
    var queue by remember { mutableStateOf<List<Track>>(emptyList()) }
    var generating by remember { mutableStateOf(false) }
    var queueNote by remember { mutableStateOf<String?>(null) }
    var introMode by remember {
        mutableStateOf(AiRadioSettings.introMode(vm.store))
    }

    val slot = if (slotIndex < 0) autoTimeSlot() else TIME_SLOTS[slotIndex]
    val cityLabel = vm.store.getString("weatherCityLabel", "")

    fun contextText(w: WeatherNow?): String = buildString {
        append("${slot.label}、心情${mood.label}")
        if (w != null) {
            append("，${w.placeLabel}${w.condition} ${w.tempC.toInt()}°C")
        }
    }

    fun generate(autoPlay: Boolean) {
        if (generating) return
        generating = true
        queueNote = null
        scope.launch {
            try {
                // 天气：开关开且已设城市才查真实天气；没设城市如实跳过
                var w: WeatherNow? = null
                weatherNote = null
                if (useWeather) {
                    val lat = vm.store.getString("weatherLat", "")
                        .toDoubleOrNull()
                    val lon = vm.store.getString("weatherLon", "")
                        .toDoubleOrNull()
                    if (cityLabel.isBlank() || lat == null || lon == null) {
                        weatherNote =
                            "还没设置天气城市，这次没带天气（去天气电台选个城市即可）"
                    } else {
                        w = try {
                            WeatherApi.current(cityLabel, lat, lon)
                        } catch (e: Exception) {
                            weatherNote =
                                "天气没查到（${e.message ?: "网络异常"}），这次没带天气"
                            null
                        }
                    }
                }
                weather = w
                val ctx = contextText(w)
                AiRadioSettings.setRadioContext(vm.store, ctx)

                // 搜索词：AI 模型按情境生成优先，失败走本地词表
                val localQueries = (
                    moodQueriesLocal(mood, "") + slot.queries +
                        (w?.let {
                            WeatherApi.moodKeywords(it).map { p -> p.second }
                        } ?: emptyList())
                    ).distinct().take(5)
                var queries = localQueries
                var usedModel = false
                var modelError = ""
                val result = vm.ai.oneShotText(
                    system = "你是音乐电台编排。把电台情境解析成 3 到 5 个" +
                        "适合在音乐平台搜索的中文搜索词（风格/氛围/场景组合，" +
                        "如「深夜 治愈 华语」「雨天 民谣」）。只输出 JSON：" +
                        "{\"queries\":[\"...\",\"...\"]}，不要歌名、歌手名或解释。",
                    user = "电台情境：$ctx",
                    maxTokens = 300,
                    timeoutMs = 15_000,
                )
                val parsed = result.text?.let {
                    com.xthlove.flymemusic.ai.AiSceneRadio.parseQueries(it)
                }.orEmpty()
                if (parsed.isNotEmpty()) {
                    queries = parsed
                    usedModel = true
                } else {
                    modelError = result.error.ifBlank { "模型没给出可用搜索词" }
                }

                val tracks = searchKeywordQueue(
                    vm, queries, perGroup = 8, total = 24,
                )
                if (tracks.isEmpty()) {
                    queue = emptyList()
                    queueNote = "按「$ctx」没搜到合适的歌，换个心情再试"
                    return@launch
                }
                queue = tracks
                queueNote = if (usedModel) {
                    "AI 按「$ctx」编排，真实搜索组了 ${tracks.size} 首"
                } else {
                    "模型不可用（$modelError），用本地词表按「$ctx」组了 ${tracks.size} 首"
                }
                if (autoPlay) {
                    vm.player.playQueue(tracks, 0)
                    vm.toast("智能电台开播：$ctx")
                    // 开场串词（关串词时不生成；文本/朗读按模式）
                    vm.ai.radio.openingIntro(tracks.first())
                }
            } catch (e: Exception) {
                queueNote = e.message ?: "生成电台失败，稍后再试"
            } finally {
                generating = false
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "智能电台")
            Text(
                "按心情、时段和真实天气组一队歌，AI 在歌与歌之间为你串词。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(14.dp))

            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.Radio, null, tint = c.ink,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "现在的心情", style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MoodKind.entries.forEach { m ->
                            RadioChip(m.label, mood == m) { mood = m }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "时段（自动：${autoTimeSlot().label}）",
                        style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RadioChip("自动", slotIndex < 0) { slotIndex = -1 }
                        TIME_SLOTS.forEachIndexed { i, s ->
                            RadioChip(s.label, slotIndex == i) { slotIndex = i }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "带上真实天气", style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                if (cityLabel.isBlank()) {
                                    "还没设置城市，先去天气电台选一个"
                                } else {
                                    "城市：$cityLabel（Open-Meteo 实时天气）"
                                },
                                style = FlymeType.micro, color = c.ink3,
                            )
                        }
                        FlymeSwitch(
                            checked = useWeather,
                            onCheckedChange = { useWeather = it },
                            desc = "带上真实天气",
                        )
                    }
                    if (cityLabel.isBlank()) {
                        Spacer(Modifier.height(8.dp))
                        InkPillButton("去天气电台选城市") {
                            vm.navigate(CreativeWeatherRadio)
                        }
                    }
                    val w = weather
                    if (w != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "${w.placeLabel} ${w.condition} ${w.tempC.toInt()}°C" +
                                "（体感 ${w.feelsLikeC.toInt()}°C）",
                            style = FlymeType.caption, color = c.ink2,
                        )
                    }
                    if (weatherNote != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            weatherNote!!, style = FlymeType.micro,
                            color = c.ink3,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))

            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.AutoAwesome, null, tint = c.ink,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "AI 串词", style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "歌与歌之间生成一句串词。没配 AI Key 或模型失败时用本地模板，会如实标注。",
                        style = FlymeType.micro, color = c.ink3,
                    )
                    Spacer(Modifier.height(10.dp))
                    SegmentedControl(
                        SmartIntroMode.entries.map { it.label },
                        SmartIntroMode.entries.indexOf(introMode)
                            .coerceAtLeast(0),
                    ) { i ->
                        introMode = SmartIntroMode.entries[i]
                        AiRadioSettings.setIntroMode(vm.store, introMode)
                        vm.ai.radio.onEnabledChanged(
                            introMode != SmartIntroMode.OFF,
                        )
                    }
                    val intro = lastIntro
                    if (intro != null && introMode != SmartIntroMode.OFF) {
                        Spacer(Modifier.height(12.dp))
                        Box(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                                .background(c.inset)
                                .padding(14.dp),
                        ) {
                            Column {
                                Text(
                                    "「${intro.text}」",
                                    style = FlymeType.body,
                                    color = c.ink,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    (if (intro.usedModel) {
                                        "AI 生成串词"
                                    } else {
                                        "本地模板串词（无 AI Key 或模型未响应）"
                                    }) + " · 《${intro.trackName}》",
                                    style = FlymeType.micro,
                                    color = c.ink3,
                                )
                            }
                        }
                    }
                    if (radioStatus.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            radioStatus, style = FlymeType.micro,
                            color = c.ink3,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                InkPillButton(
                    if (generating) "正在编排…" else "生成并开播",
                ) { generate(autoPlay = true) }
                InkPillButton("只生成队列") { generate(autoPlay = false) }
            }
            if (queueNote != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    queueNote!!, style = FlymeType.caption,
                    color = c.ink2,
                )
            }
            if (queue.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "电台队列 · ${queue.size} 首",
                        style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                    InkPillButton("播放队列") {
                        vm.player.playQueue(queue, 0)
                        scope.launch {
                            vm.ai.radio.openingIntro(queue.first())
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }

        itemsIndexed(queue, key = { _, t -> t.key }) { index, track ->
            val active = playerState.current?.key == track.key &&
                playerState.queue.any { it.key == track.key }
            FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                Row(
                    Modifier.fillMaxWidth()
                        .flymeClickable("播放 ${track.name}") {
                            vm.player.playClicked(queue, track, index)
                        }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CoverImage(track.coverUrl, track.name, 48, 12)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            track.name, style = FlymeType.body,
                            fontWeight = if (active) FontWeight.Bold
                            else FontWeight.SemiBold,
                            color = c.ink, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            track.artistText +
                                if (active) {
                                    if (playerState.isPlaying) " · 正在播放"
                                    else " · 已暂停"
                                } else {
                                    ""
                                },
                            style = FlymeType.caption,
                            color = c.ink2, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        if (active && playerState.isPlaying) {
                            Icons.Filled.Pause
                        } else {
                            Icons.Filled.PlayArrow
                        },
                        null, tint = c.ink, modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RadioChip(label: String, selected: Boolean, onClick: () -> Unit) {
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
