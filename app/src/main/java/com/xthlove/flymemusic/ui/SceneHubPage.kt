package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.DirectionsRun
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.SceneSleepSession
import com.xthlove.flymemusic.data.SceneTogetherSession

/**
 * 场景组（10–15）路由。Screen 为 sealed interface，同包同模块内扩展，
 * 与 ContentPages.kt 的 Content* 路由同一套路；本文件不改
 * AppState.kt/AppRoot.kt，协调者按报告里的接入点统一接线。
 */
data object SceneHub : Screen
/** 一起听；link 非空时进页自动解析（深链/分享打开走这里）。 */
data class SceneTogether(val link: String = "") : Screen
data object SceneGuess : Screen
data object SceneSleep : Screen
data object SceneRun : Screen
data object SceneMemory : Screen
data class SceneMemoryMonth(val year: Int, val month: Int) : Screen
data object SceneArtistAlerts : Screen

/** 场景中心：六个场景的统一入口，协调者只需在「我的」加一行进这里。 */
@Composable
fun SceneHubPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val together by SceneTogetherSession.state.collectAsState()
    val sleep by SceneSleepSession.state.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val events by vm.store.events.collectAsState()
    val content = rememberContentStore()
    val follows by content.follows.collectAsState()
    val updateCount = follows.count { it.hasUpdate }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "听歌场景")
            Text(
                "一起听、猜歌、睡眠、跑步、回忆与歌手提醒，都用你的真实曲库和播放记录。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.Groups, "一起听",
                    when {
                        together.isHost -> "我是房主 · 成员登记 ${together.members.size} 人"
                        together.isInRoom -> "同步中 · 已校正 ${together.corrections} 次"
                        else -> "创建房间，链接/口令加入同队列同进度"
                    },
                ) { vm.navigate(SceneTogether()) }
                EntryRow(
                    Icons.Outlined.Quiz, "猜歌游戏",
                    if (favorites.size >= 4) "从你的收藏出题，听前奏猜歌名"
                    else "听前奏猜歌名，四选一计分",
                ) { vm.navigate(SceneGuess) }
                EntryRow(
                    Icons.Outlined.Bedtime, "睡眠电台",
                    if (sleep.running) "运行中 · 还剩 ${sleep.remainSec / 60} 分钟"
                    else "定时渐弱到停止，可叠雨声海浪",
                ) { vm.navigate(SceneSleep) }
                EntryRow(
                    Icons.Outlined.DirectionsRun, "跑步配速",
                    "按步频 BPM 选歌，传感器实测步频",
                ) { vm.navigate(SceneRun) }
                EntryRow(
                    Icons.Outlined.PhotoAlbum, "回忆相册",
                    if (events.isEmpty()) "按年月整理你最爱听的歌"
                    else "已记录 ${events.size} 次播放，按月成册",
                ) { vm.navigate(SceneMemory) }
                EntryRow(
                    Icons.Outlined.NotificationsActive, "歌手动态提醒",
                    when {
                        follows.isEmpty() -> "关注歌手后，新歌在这里提醒"
                        updateCount > 0 -> "$updateCount 位歌手有新作品"
                        else -> "关注 ${follows.size} 位 · 只提醒新歌新专辑"
                    },
                ) { vm.navigate(SceneArtistAlerts) }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "说明：一起听是无服务器的链接同步（房主切歌需重新发链接）；" +
                    "歌手提醒只查新歌，巡演没有数据源；跑步选歌没有真实 BPM 数据时" +
                    "用节奏关键词搜索兜底。各页内都有如实标注。",
                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
            )
        }
    }
}

/** 场景页共用小标题行（避免各页重复写样式）。 */
@Composable
internal fun SceneNote(text: String) {
    val c = LocalFlyme.current
    Text(text, fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3)
}

@Composable
internal fun SceneCardTitle(text: String) {
    val c = LocalFlyme.current
    Text(text, fontSize = 16.sp, lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold, color = c.ink)
}

/** 可换行筛选 chips（既有 FilterChips 是单行不滚动，选项多时会溢出）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SceneChips(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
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
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            ) {
                Text(
                    label, fontSize = 14.sp, lineHeight = 18.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) c.onInk else c.ink2,
                )
            }
        }
    }
}
