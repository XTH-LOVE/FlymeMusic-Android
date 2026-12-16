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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
                "心电图看情绪起伏，分耳各听一首，哼一段找同风格，"
                    + "按天气配歌，把喜欢的歌词句做成手账。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.ShowChart, "歌词心电图",
                    if (current != null) "《${current.name}》的情绪与能量曲线，点段落跳转"
                    else "先播放一首歌，再看它的情绪曲线",
                ) { vm.navigate(CreativeLyricEcg) }
                EntryRow(
                    Icons.Outlined.Headphones, "双人耳机分声道",
                    "左耳一首、右耳一首，音量各自调",
                ) { vm.navigate(CreativeDualEar) }
                EntryRow(
                    Icons.Outlined.Mic, "哼唱找歌单",
                    "哼一段旋律，按轮廓找同风格的歌",
                ) { vm.navigate(CreativeHumPlaylist) }
                EntryRow(
                    Icons.Outlined.WbSunny, "天气电台",
                    "真实天气配歌，生成队列直接开播",
                ) { vm.navigate(CreativeWeatherRadio) }
                EntryRow(
                    Icons.Outlined.Book, "歌词手账",
                    if (journal.isEmpty()) "收藏喜欢的歌词句，排版导出成图"
                    else "已收藏 ${journal.size} 句，可排版导出",
                ) { vm.navigate(CreativeLyricJournal) }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "说明：心电图是歌词文本的真实计算（情绪词+演唱密度），"
                    + "音频实测能量单独叠加标注；哼唱没有识别接口，"
                    + "只按音高轮廓找同风格，不假装认出歌名；"
                    + "天气来自 Open-Meteo 免 Key 接口。",
                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
            )
        }
    }
}
