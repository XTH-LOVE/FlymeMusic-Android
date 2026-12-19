package com.xthlove.flymemusic.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.xthlove.flymemusic.data.CreativeAStore

/**
 * 创意组 A（16–20）路由。Screen 为 sealed interface，同包同模块内
 * 扩展，与 SceneHubPage.kt 的 Scene* 路由同一套路；本组不改
 * AppState.kt/AppRoot.kt，协调者按报告接入点统一接线：
 * AppRoot 的 when(screen) 加 6 个分支 + 「我的」/发现页加入口行。
 */
data object CreativeAHub : Screen
/** 16 歌词心电图（当前歌曲）。 */
data object CreativeLyricEcg : Screen
/** 17 双人耳机分声道。 */
data object CreativeDualEar : Screen
/** 18 哼唱找歌单。 */
data object CreativeHumPlaylist : Screen
/** 19 天气电台。 */
data object CreativeWeatherRadio : Screen
/** 20 歌词手账。 */
data object CreativeLyricJournal : Screen

/** 创意玩法中心：五个功能的统一入口。 */
@Composable
fun CreativeAHubPage(vm: AppViewModel) {
    val content = rememberContentStore()
    var showFeatureSearch by remember { mutableStateOf(false) }
    val c = LocalFlyme.current
    val playerState by vm.player.state.collectAsState()
    val journal by CreativeAStore.get(LocalContext.current)
        .journal.collectAsState()
    val current = playerState.current

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "创意玩法")
            Text(
                "围绕正在播的歌做文章，或换个听法。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            FeatureSearchBar { showFeatureSearch = true }
            if (showFeatureSearch) {
                FeatureSearchSheet(vm) { showFeatureSearch = false }
            }
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                HubGroupLabel("围绕这首歌", first = true)
                EntryRow(
                    Icons.Outlined.ShowChart, "歌词心电图",
                    if (current != null) "看《${current.name}》的情绪曲线，点段落跳转"
                    else "播放一首歌，看它的情绪与能量曲线",
                ) { content.recordFeatureUse("lyric-ecg"); vm.navigate(CreativeLyricEcg) }
                EntryRow(
                    Icons.Outlined.Book, "歌词手账",
                    if (journal.isEmpty()) "收藏喜欢的歌词句，排版导出成图"
                    else "收藏歌词句排版导出 · 已收 ${journal.size} 句",
                ) { content.recordFeatureUse("journal"); vm.navigate(CreativeLyricJournal) }
                HubGroupLabel("换个听法")
                EntryRow(
                    Icons.Outlined.Headphones, "双人耳机分声道",
                    "一副耳机两人分：左耳一首、右耳一首",
                ) { content.recordFeatureUse("dual-ear"); vm.navigate(CreativeDualEar) }
                EntryRow(
                    Icons.Outlined.Mic, "哼唱找歌单",
                    "哼一段旋律，按音高轮廓找同风格的歌",
                ) { content.recordFeatureUse("hum"); vm.navigate(CreativeHumPlaylist) }
                EntryRow(
                    Icons.Outlined.WbSunny, "天气电台",
                    "按你这里的真实天气配一队歌开播",
                ) { content.recordFeatureUse("weather"); vm.navigate(CreativeWeatherRadio) }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "心电图按歌词文本计算，音频能量单独标注；哼唱只找同风格、"
                    + "不认歌名；天气来自公开天气服务。",
                style = FlymeType.micro, color = c.ink3,
            )
        }
    }
}
