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
import androidx.compose.runtime.*
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
    val content = rememberContentStore()
    var showFeatureSearch by remember { mutableStateOf(false) }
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
            SubPageHeader(vm, "时光与拼图")
            Text(
                "用你的收藏、播放记录和正在播的歌，不编数据。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            FeatureSearchBar { showFeatureSearch = true }
            if (showFeatureSearch) {
                FeatureSearchSheet(vm) { showFeatureSearch = false }
            }
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                HubGroupLabel("回看与创作", first = true)
                EntryRow(
                    Icons.Outlined.CalendarMonth, "时光机点歌",
                    if (events.isEmpty()) "选一天，整队回放那天听过的歌"
                    else "选一天回放那天的歌 · 已记录 ${events.size} 次",
                ) { content.recordFeatureUse("time-machine"); vm.navigate(CreativeTimeMachine) }
                EntryRow(
                    Icons.Outlined.GridView, "封面拼图墙",
                    if (favorites.isEmpty()) "把收藏封面拼成壁纸，保存或分享"
                    else "收藏封面拼壁纸导出 · 共 ${favorites.size} 首",
                ) { content.recordFeatureUse("cover-wall"); vm.navigate(CreativeCoverWall) }
                EntryRow(
                    Icons.Outlined.AutoAwesome, "AI 续写歌词",
                    playerState.current?.let { "接着《${it.name}》的歌词续写一段做海报" }
                        ?: "接着正在播的歌的歌词续写一段",
                ) { content.recordFeatureUse("lyric-continue"); vm.navigate(CreativeLyricContinue) }
                HubGroupLabel("播放小机关")
                EntryRow(
                    Icons.Outlined.SkipNext, "静音段跳过",
                    if (silenceOn) "长前奏与间奏自动快进 · 已开启"
                    else "长前奏与间奏自动快进 · 默认关",
                ) { content.recordFeatureUse("playback-tweaks"); vm.navigate(CreativePlaybackTweaks) }
                EntryRow(
                    Icons.Outlined.Headphones, "摘耳机外放续播",
                    if (speakerOn) "摘下耳机切外放继续播 · 已开启"
                    else "摘下耳机不暂停、切外放续播 · 默认关",
                ) { content.recordFeatureUse("playback-tweaks"); vm.navigate(CreativePlaybackTweaks) }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "静音段按歌词时间轴判定，无歌词不跳；AI 续写需已配置模型，" +
                    "没配置会明说，不拿模板冒充。",
                style = FlymeType.micro, color = c.ink3,
            )
        }
    }
}

