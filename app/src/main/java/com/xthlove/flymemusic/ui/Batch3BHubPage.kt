package com.xthlove.flymemusic.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xthlove.flymemusic.data.Batch3BStore
import com.xthlove.flymemusic.data.FootprintEngine
import com.xthlove.flymemusic.player.ChorusLoopEngine
import com.xthlove.flymemusic.player.TrackVolumeEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 第三批 B（31–35）路由。Screen 为 sealed interface，同包同模块内
 * 扩展，与 CreativeAHubPage / SceneHubPage 同一套路；本组不改
 * AppState.kt / AppRoot.kt，协调者按报告接入点统一接线：
 * AppRoot 的 when(screen) 加 6 个分支 + 「我的」/发现页加入口行。
 */
data object Batch3BHub : Screen
/** 31 每日歌单盲盒。 */
data object Batch3BBlindBox : Screen
/** 32 听歌足迹地图（城市卡片墙 + 时间线，无地图 SDK）。 */
data object Batch3BFootprint : Screen
/** 33 AI 朗读歌词成诗。 */
data object Batch3BLyricPoem : Screen
/** 34 副歌循环。 */
data object Batch3BChorusLoop : Screen
/** 35 每首歌音量记忆。 */
data object Batch3BTrackVolume : Screen

/**
 * 武装本组三个单例引擎（副歌循环/音量记忆/足迹自动记录）。
 * 各页面进入时也会调，attach 幂等；协调者若把这一句放进
 * AppViewModel init，冷启动第一首歌就能自动套用音量记忆与
 * 已启用的副歌段（见报告待接入）。
 */
@Composable
internal fun rememberBatch3BEngines(vm: AppViewModel): Batch3BStore {
    val context = LocalContext.current
    val store = Batch3BStore.get(context)
    LaunchedEffect(vm) {
        ChorusLoopEngine.attach(vm.player, store)
        TrackVolumeEngine.attach(vm.player, store)
        FootprintEngine.attach(context, vm.player, store)
    }
    return store
}

/** 本组共用：页脚说明小字（限制/隐私如实写，不藏着）。 */
@Composable
internal fun Batch3BNote(text: String) {
    val c = LocalFlyme.current
    Text(text, style = FlymeType.micro, color = c.ink3)
}

/** 本组共用：卡片内开关行（与 ExperienceSettings 同风格）。 */
@Composable
internal fun Batch3BSwitchRow(
    title: String,
    hint: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, style = FlymeType.cardTitle,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
            if (hint.isNotBlank()) {
                Text(hint, style = FlymeType.caption, color = c.ink2)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            modifier = Modifier.a11ySwitch(title, checked),
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = c.ink,
                checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
            ),
        )
    }
}

/** 本组共用：带标签与数值尾巴的滑杆行。 */
@Composable
internal fun Batch3BSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit = {},
) {
    val c = LocalFlyme.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label, style = FlymeType.caption, color = c.ink2,
            modifier = Modifier.width(52.dp),
        )
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = c.ink, activeTrackColor = c.ink,
                inactiveTrackColor = c.hairline,
            ),
            modifier = Modifier.weight(1f).a11ySlider(label, valueText),
        )
        Text(
            valueText, style = FlymeType.caption, color = c.ink2,
            modifier = Modifier.width(56.dp),
        )
    }
}

/** 时间戳 → 「M月d日 HH:mm」（足迹/盲盒历史用）。 */
internal fun batch3BDateTimeText(atMs: Long): String =
    if (atMs <= 0L) "" else SimpleDateFormat("M月d日 HH:mm", Locale.CHINA)
        .format(Date(atMs))

/** 时间戳 → 「yyyy年M月d日」。 */
internal fun batch3BDateText(atMs: Long): String =
    if (atMs <= 0L) "" else SimpleDateFormat("yyyy年M月d日", Locale.CHINA)
        .format(Date(atMs))

/** 第三批 B 入口中心：五个功能的统一入口，状态行都是真实数据。 */
@Composable
fun Batch3BHubPage(vm: AppViewModel) {
    val content = rememberContentStore()
    var showFeatureSearch by remember { mutableStateOf(false) }
    val c = LocalFlyme.current
    val store = rememberBatch3BEngines(vm)
    val playerState by vm.player.state.collectAsState()
    val blindBoxes by store.blindBoxes.collectAsState()
    val footprints by store.footprints.collectAsState()
    val trackVolumes by store.trackVolumes.collectAsState()
    val chorusState by ChorusLoopEngine.state.collectAsState()
    val current = playerState.current
    val todayBox = blindBoxes.firstOrNull { it.date == vm.store.todayKey() }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "听歌实验室")
            Text(
                "每天拆一盒、攒足迹，或让播放更顺手。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            FeatureSearchBar { showFeatureSearch = true }
            if (showFeatureSearch) {
                FeatureSearchSheet(vm) { showFeatureSearch = false }
            }
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                HubGroupLabel("每天一玩", first = true)
                EntryRow(
                    Icons.Outlined.CardGiftcard, "歌单盲盒",
                    when {
                        todayBox == null -> "每天拆一盒未知歌单，今天还没生成"
                        !todayBox.opened -> "每天拆一盒未知歌单，今天的已备好"
                        else -> "今天已拆开：${todayBox.playlist?.name ?: "本地歌曲盲盒"}"
                    },
                ) { content.recordFeatureUse("blind-box"); vm.navigate(Batch3BBlindBox) }
                EntryRow(
                    Icons.Outlined.Place, "听歌足迹",
                    if (footprints.isEmpty()) "在哪些城市听过歌，点亮成足迹墙"
                    else "听歌城市足迹墙 · 已点亮 ${footprints.size} 座",
                ) { content.recordFeatureUse("footprint"); vm.navigate(Batch3BFootprint) }
                EntryRow(
                    Icons.Outlined.MenuBook, "歌词成诗",
                    if (current != null) "把《${current.name}》的歌词改成诗朗读"
                    else "播放一首歌，把它的歌词改成诗朗读",
                ) { content.recordFeatureUse("lyric-poem"); vm.navigate(Batch3BLyricPoem) }
                HubGroupLabel("播放习惯")
                EntryRow(
                    Icons.Outlined.Repeat, "副歌循环",
                    when {
                        chorusState.enabled ->
                            "副歌单曲循环中：《${chorusState.trackName}》${chorusState.loopCount} 次"
                        current != null -> "只循环《${current.name}》的副歌段落"
                        else -> "播放一首歌，只循环它的副歌段落"
                    },
                ) { content.recordFeatureUse("chorus-loop"); vm.navigate(Batch3BChorusLoop) }
                EntryRow(
                    Icons.Outlined.VolumeUp, "每首歌音量记忆",
                    if (trackVolumes.isEmpty()) "太响的歌调低一次，下次自动套用"
                    else "每首歌记住自己的音量 · 已记 ${trackVolumes.size} 首",
                ) { content.recordFeatureUse("track-volume"); vm.navigate(Batch3BTrackVolume) }
            }
            Spacer(Modifier.height(16.dp))
            Batch3BNote(
                "盲盒来自推荐池或你的收藏，每天拆一次；足迹只存城市名；" +
                    "副歌识别不准可手动微调；音量记忆只能调低。",
            )
        }
    }
}
