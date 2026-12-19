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
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.DirectionsRun
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
    var showFeatureSearch by remember { mutableStateOf(false) }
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
                "按场景听歌，都用你的曲库和播放记录。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            FeatureSearchBar { showFeatureSearch = true }
            if (showFeatureSearch) {
                FeatureSearchSheet(vm) { showFeatureSearch = false }
            }
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                HubGroupLabel("一起与对局", first = true)
                EntryRow(
                    Icons.Outlined.Groups, "一起听",
                    when {
                        together.isHost -> "同队列同进度一起听 · 我是房主 ${together.members.size} 人"
                        together.isInRoom -> "同队列同进度一起听 · 同步中"
                        else -> "建房发口令，同队列同进度一起听"
                    },
                ) { content.recordFeatureUse("together"); vm.navigate(SceneTogether()) }
                EntryRow(
                    Icons.Outlined.Quiz, "猜歌游戏",
                    if (favorites.size >= 4) "从你的收藏出题，听前奏四选一猜歌名"
                    else "听前奏四选一猜歌名计分",
                ) { content.recordFeatureUse("guess"); vm.navigate(SceneGuess) }
                HubGroupLabel("场景陪伴")
                EntryRow(
                    Icons.Outlined.Bedtime, "睡眠电台",
                    if (sleep.running) "定时渐弱助眠 · 还剩 ${sleep.remainSec / 60} 分钟"
                    else "定时渐弱到停止，可叠雨声海浪",
                ) { content.recordFeatureUse("sleep"); vm.navigate(SceneSleep) }
                EntryRow(
                    Icons.Outlined.DirectionsRun, "跑步配速",
                    "按实测步频选配速歌，跑起来不掉队",
                ) { content.recordFeatureUse("run"); vm.navigate(SceneRun) }
                HubGroupLabel("记录与提醒")
                EntryRow(
                    Icons.Outlined.PhotoAlbum, "回忆相册",
                    if (events.isEmpty()) "按年月翻你最爱听的歌"
                    else "按月翻听歌回忆 · 已记录 ${events.size} 次",
                ) { content.recordFeatureUse("memory"); vm.navigate(SceneMemory) }
                EntryRow(
                    Icons.Outlined.NotificationsActive, "歌手动态提醒",
                    when {
                        follows.isEmpty() -> "关注歌手，新歌新专辑在这里提醒"
                        updateCount > 0 -> "关注歌手有新作 · $updateCount 位更新"
                        else -> "关注歌手的新歌提醒 · 已关注 ${follows.size} 位"
                    },
                ) { content.recordFeatureUse("artist-alerts"); vm.navigate(SceneArtistAlerts) }
            }
            RecentFeaturesRow(vm, content)
            SectionTitle("全部玩法中心")
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.AutoAwesome, "创意玩法",
                    "心电图、分耳、哼唱、天气与手账",
                ) {
                    content.recordFeatureUse("creative-a")
                    vm.navigate(CreativeAHub)
                }
                EntryRow(
                    Icons.Outlined.CalendarMonth, "时光与拼图",
                    "时光机、封面墙与播放小机关",
                ) {
                    content.recordFeatureUse("creative-b")
                    vm.navigate(CreativeBHub)
                }
                EntryRow(
                    Icons.Outlined.CardGiftcard, "听歌实验室",
                    "盲盒、足迹、歌词成诗与副歌循环",
                ) {
                    content.recordFeatureUse("batch3b")
                    vm.navigate(Batch3BHub)
                }
                EntryRow(
                    Icons.Outlined.Timer, "心情与专注",
                    "日记配乐、歌词壁纸与番茄钟",
                ) {
                    content.recordFeatureUse("batch4a")
                    vm.navigate(Batch4AHub)
                }
                EntryRow(
                    Icons.Outlined.Album, "听歌小玩法",
                    "黑胶做旧、歌词学习、生日与车载",
                ) {
                    content.recordFeatureUse("batchb")
                    vm.navigate(BatchBHub)
                }
                EntryRow(
                    Icons.Outlined.Image, "海报与挑战",
                    "歌词海报、每日猜歌与桌面歌词",
                ) {
                    content.recordFeatureUse("batch5")
                    vm.navigate(Batch5Hub)
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "一起听为 6 位口令建房实时同步；歌手提醒只查新歌；" +
                    "跑步无真实 BPM 时用节奏关键词兜底。",
                style = FlymeType.micro, color = c.ink3,
            )
        }
    }
}

/**
 * Hub 入口卡内分组标签：micro 小字 + 发丝线分隔，仍是一张卡、
 * 不另起卡片叠阴影（去塑料）。各玩法中心共用。
 */
@Composable
internal fun HubGroupLabel(text: String, first: Boolean = false) {
    val c = LocalFlyme.current
    if (!first) {
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                .height(0.5.dp).background(c.hairline),
        )
    }
    Text(
        text, style = FlymeType.micro, fontWeight = FontWeight.Medium,
        color = c.ink3,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
    )
}

/** 场景页共用小标题行（避免各页重复写样式）。 */
@Composable
internal fun SceneNote(text: String) {
    val c = LocalFlyme.current
    Text(text, style = FlymeType.micro, color = c.ink3)
}

@Composable
internal fun SceneCardTitle(text: String) {
    val c = LocalFlyme.current
    Text(text, style = FlymeType.cardTitle,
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
                Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                    .background(if (active) c.ink else c.inset)
                    .flymeClickable(label, selected = active) { onSelect(i) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    label, style = FlymeType.body,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) c.onInk else c.ink2,
                )
            }
        }
    }
}
