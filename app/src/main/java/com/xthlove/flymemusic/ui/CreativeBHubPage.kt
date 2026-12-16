package com.xthlove.flymemusic.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.headphoneSpeakerContinue
import com.xthlove.flymemusic.data.silenceSkipEnabled

/**
 * 创意组 B（21–25）路由。Screen 为 sealed interface，同包同模块内
 * 扩展，与 ContentPages/SceneHubPage 同一套路；不改
 * AppState.kt/AppRoot.kt，协调者按报告接入点统一接线：
 * AppRoot when 里加 5 个分支，「我的」或统计页加一行进 [CreativeBHub]。
 */
data object CreativeBHub : Screen
/** 21 时光机点歌：按日期回放真实播放历史。 */
data object CreativeTimeMachine : Screen
/** 22 封面拼图墙：收藏封面拼壁纸导出。 */
data object CreativeCoverWall : Screen
/** 23+24 播放小机关：静音段跳过 + 耳机摘下外放续播设置。 */
data object CreativePlaybackTweaks : Screen
/** 25 AI 续写歌词：基于当前歌曲真实歌词续写 + 海报。 */
data object CreativeLyricContinue : Screen

/** 创意中心 B：五个玩法的统一入口。 */
@Composable
fun CreativeBHubPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val events by vm.store.events.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val playerState by vm.player.state.collectAsState()
    // settingsVer 变化时重读开关状态（入口副标题如实反映当前设置）
    val silenceOn = remember(settingsVer) { vm.store.silenceSkipEnabled }
    val speakerOn = remember(settingsVer) { vm.store.headphoneSpeakerContinue }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "创意玩法")
            Text(
                "都用你的真实收藏、播放记录和正在播的歌，不编数据。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.CalendarMonth, "时光机点歌",
                    if (events.isEmpty()) "选一天，回放那天听过的歌"
                    else "已记录 ${events.size} 次播放，选一天整队回放",
                ) { vm.navigate(CreativeTimeMachine) }
                EntryRow(
                    Icons.Outlined.GridView, "封面拼图墙",
                    if (favorites.isEmpty()) "收藏封面拼成壁纸，保存或分享"
                    else "${favorites.size} 首收藏的封面，拼成壁纸导出",
                ) { vm.navigate(CreativeCoverWall) }
                EntryRow(
                    Icons.Outlined.SkipNext, "静音段跳过",
                    if (silenceOn) "已开启：长前奏与长间奏自动快进"
                    else "长前奏、长间奏自动快进（默认关）",
                ) { vm.navigate(CreativePlaybackTweaks) }
                EntryRow(
                    Icons.Outlined.Headphones, "摘耳机外放续播",
                    if (speakerOn) "已开启：摘下耳机切外放继续播"
                    else "摘下耳机不暂停，切外放继续播（默认关）",
                ) { vm.navigate(CreativePlaybackTweaks) }
                EntryRow(
                    Icons.Outlined.AutoAwesome, "AI 续写歌词",
                    playerState.current?.let { "为《${it.name}》续写一段并做海报" }
                        ?: "基于正在播的歌的真实歌词续写一段",
                ) { vm.navigate(CreativeLyricContinue) }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "说明：静音段跳过按歌词时间轴判定（间奏有乐器声也会跳，" +
                    "无歌词不跳）；AI 续写需要已配置的模型，没配置会明说，" +
                    "不会拿本地模板冒充。两处开关默认都关。",
                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
            )
        }
    }
}

