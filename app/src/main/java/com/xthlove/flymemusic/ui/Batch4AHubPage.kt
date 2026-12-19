package com.xthlove.flymemusic.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.xthlove.flymemusic.data.Batch4AStore
import com.xthlove.flymemusic.data.focusStats

/**
 * 第四批 A（36–40）路由。Screen 为 sealed interface，同包同模块内
 * 扩展，与 SceneHubPage / CreativeBHubPage 同一套路；本文件不改
 * AppState.kt / AppRoot.kt，协调者按报告里的接入点统一接线：
 * AppRoot 的 when 里加 6 个分支，「我的」加一行进 [Batch4AHub]。
 */
data object Batch4AHub : Screen
/** 36 心情日记配乐。 */
data object Batch4MoodDiary : Screen
/** 37 歌词壁纸导出/设置（当前歌曲）。 */
data object Batch4LyricWallpaper : Screen
/** 38 双人猜歌对战（同机轮流）。 */
data object Batch4GuessDuel : Screen
/** 39 歌单封面生成；playlistId 非空时进页直接选中该自建歌单。 */
data class Batch4PlaylistCover(val playlistId: String = "") : Screen
/** 40 专注模式番茄钟 + 纯音乐。 */
data object Batch4Focus : Screen

/** 第四批 A 中心：五个玩法的统一入口，副标题带真实本地数据。 */
@Composable
fun Batch4AHubPage(vm: AppViewModel) {
    val content = rememberContentStore()
    var showFeatureSearch by remember { mutableStateOf(false) }
    val c = LocalFlyme.current
    val context = LocalContext.current
    val store = Batch4AStore.get(context)
    val diary by store.diary.collectAsState()
    val duels by store.duels.collectAsState()
    val focusRecords by store.focusRecords.collectAsState()
    val coverMeta by store.coverMeta.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val focusState by FocusSession.state.collectAsState()
    val stats = focusStats(focusRecords, System.currentTimeMillis())

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "心情与专注")
            Text(
                "记录心情、做图，或和朋友猜一局。日记只存本机。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            FeatureSearchBar { showFeatureSearch = true }
            if (showFeatureSearch) {
                FeatureSearchSheet(vm) { showFeatureSearch = false }
            }
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                HubGroupLabel("记录与创作", first = true)
                EntryRow(
                    Icons.Outlined.MenuBook, "心情日记配乐",
                    if (diary.isEmpty()) "写下今天的心情，配一队歌开播"
                    else "写心情配一队歌 · 已写 ${diary.size} 篇",
                ) { content.recordFeatureUse("mood-diary"); vm.navigate(Batch4MoodDiary) }
                EntryRow(
                    Icons.Outlined.Wallpaper, "歌词壁纸",
                    playerState.current?.let { "把《${it.name}》的歌词做成壁纸" }
                        ?: "播放一首歌，把它的歌词做成壁纸",
                ) { content.recordFeatureUse("lyric-wallpaper"); vm.navigate(Batch4LyricWallpaper) }
                EntryRow(
                    Icons.Outlined.AutoAwesome, "歌单封面生成",
                    if (coverMeta.isEmpty()) "给自建歌单在本机绘制专属封面"
                    else "给歌单绘制专属封面 · 已做 ${coverMeta.size} 个",
                ) { content.recordFeatureUse("playlist-cover"); vm.navigate(Batch4PlaylistCover()) }
                HubGroupLabel("一起玩与专注")
                EntryRow(
                    Icons.Outlined.SportsEsports, "双人猜歌对战",
                    if (duels.isEmpty()) "同机两人轮流听前奏猜歌名计分"
                    else "听前奏猜歌名 · 已对战 ${duels.size} 局",
                ) { content.recordFeatureUse("guess-duel"); vm.navigate(Batch4GuessDuel) }
                EntryRow(
                    Icons.Outlined.Timer, "专注模式",
                    when {
                        focusState.phase != FocusSession.Phase.IDLE &&
                            focusState.phase != FocusSession.Phase.DONE ->
                            "番茄钟进行中 · 还剩 ${focusState.remainSec / 60}:${"%02d".format(focusState.remainSec % 60)}"
                        stats.totalCount > 0 ->
                            "番茄钟配纯音乐 · 今日已专注 ${stats.todayMin} 分钟"
                        else -> "25 分钟番茄钟配纯音乐，时长可调"
                    },
                ) { content.recordFeatureUse("focus"); vm.navigate(Batch4Focus) }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "歌单封面为本机绘制，不是 AI 生图；日记正文不出设备，" +
                    "打开 AI 开关后才会发送。",
                style = FlymeType.micro, color = c.ink3,
            )
        }
    }
}
