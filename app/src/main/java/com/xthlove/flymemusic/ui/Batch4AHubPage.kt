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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
                "写日记配乐、把歌词设成壁纸、双人猜歌、给歌单做封面、番茄钟专注。" +
                    "日记与记录只存本机，歌曲都来自真实音源。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.MenuBook, "心情日记配乐",
                    if (diary.isEmpty()) "写下今天的心情，配一队真实歌曲开播"
                    else "已写 ${diary.size} 篇 · 最近「${diary.first().mood.label}」",
                ) { vm.navigate(Batch4MoodDiary) }
                EntryRow(
                    Icons.Outlined.Wallpaper, "歌词壁纸",
                    playerState.current?.let { "把《${it.name}》的歌词做成壁纸" }
                        ?: "先播放一首歌，再把它的歌词做成壁纸",
                ) { vm.navigate(Batch4LyricWallpaper) }
                EntryRow(
                    Icons.Outlined.SportsEsports, "双人猜歌对战",
                    if (duels.isEmpty()) "同机两人轮流听前奏猜歌名"
                    else "已对战 ${duels.size} 局 · 最近 ${duels.first().nameA} ${duels.first().scoreA} : ${duels.first().scoreB} ${duels.first().nameB}",
                ) { vm.navigate(Batch4GuessDuel) }
                EntryRow(
                    Icons.Outlined.AutoAwesome, "歌单封面生成",
                    if (coverMeta.isEmpty()) "为自建歌单本地绘制专属封面"
                    else "已有 ${coverMeta.size} 个歌单用了生成封面",
                ) { vm.navigate(Batch4PlaylistCover()) }
                EntryRow(
                    Icons.Outlined.Timer, "专注模式",
                    when {
                        focusState.phase != FocusSession.Phase.IDLE &&
                            focusState.phase != FocusSession.Phase.DONE ->
                            "进行中 · 还剩 ${focusState.remainSec / 60}:${"%02d".format(focusState.remainSec % 60)}"
                        stats.totalCount > 0 ->
                            "今日专注 ${stats.todayMin} 分钟 · 累计 ${stats.totalMin} 分钟"
                        else -> "25 分钟专注 + 纯音乐，时长可调"
                    },
                ) { vm.navigate(Batch4Focus) }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "说明：歌单封面是本地 Canvas 绘制（当前没有 AI 生图接口，页面内明说）；" +
                    "日记默认只用本地规则配乐，正文不出设备，打开 AI 开关后才会发给当前 AI 服务。",
                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
            )
        }
    }
}
