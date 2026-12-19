package com.xthlove.flymemusic.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.xthlove.flymemusic.data.WearCompanion
import com.xthlove.flymemusic.data.checkinDays
import com.xthlove.flymemusic.data.dailyGuessRecord
import com.xthlove.flymemusic.data.floatingLyricEnabled
import com.xthlove.flymemusic.data.petOverlayEnabled
import com.xthlove.flymemusic.data.posterMadeCount
import com.xthlove.flymemusic.data.streakOf
import com.xthlove.flymemusic.data.todayEpochDay
import com.xthlove.flymemusic.widget.FloatingLyricService
import com.xthlove.flymemusic.widget.PetOverlayService

/**
 * 第五批路由：歌词海报工坊 / 听歌挑战 / 桌面歌词设置 / Wear 伴侣。
 * Screen 为 sealed interface，同包扩展（与 Batch4AHubPage 同套路）。
 */
data object Batch5Hub : Screen
/** 歌词海报工坊：选句+封面取色多模板生成图片保存/分享。 */
data object Batch5PosterStudio : Screen
/** 听歌挑战：每日猜歌（前奏/歌词）+ 打卡连续天数 + 成就徽章。 */
data object Batch5Challenge : Screen
/** 悬浮窗设置（桌面歌词 + 宠物合并管理）：样式/宠物/锁定/双击。 */
data object Batch5FloatingLyric : Screen
/** Wear 伴侣控制页（手机端）：大按钮/队列/音量 + 数据层状态。 */
data object Batch5WearCompanion : Screen

/** 第五批中心：四个功能的统一入口，副标题带真实本地数据。 */
@Composable
fun Batch5HubPage(vm: AppViewModel) {
    val content = rememberContentStore()
    var showFeatureSearch by remember { mutableStateOf(false) }
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val today = todayEpochDay()
    val checkinStreak = remember(settingsVer) {
        streakOf(vm.store.checkinDays, today)
    }
    val dailyDone = remember(settingsVer) {
        vm.store.dailyGuessRecord.startsWith("$today|")
    }
    val posterCount = remember(settingsVer) { vm.store.posterMadeCount }
    val floatingRunning =
        vm.store.floatingLyricEnabled && FloatingLyricService.isRunning
    val petRunning =
        vm.store.petOverlayEnabled && PetOverlayService.isRunning

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "海报与挑战")
            Text(
                "做海报、每日猜歌，或把歌词放到桌面上。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            FeatureSearchBar { showFeatureSearch = true }
            if (showFeatureSearch) {
                FeatureSearchSheet(vm) { showFeatureSearch = false }
            }
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                HubGroupLabel("创作与挑战", first = true)
                EntryRow(
                    Icons.Outlined.Image, "歌词海报工坊",
                    playerState.current?.let {
                        "选《${it.name}》的歌词句做海报保存分享" +
                            if (posterCount > 0) " · 已做 $posterCount 张" else ""
                    } ?: if (posterCount > 0) {
                        "选歌词句配模板做海报 · 已做 $posterCount 张"
                    } else {
                        "选歌词句，配封面取色模板做海报"
                    },
                ) {
                    content.recordFeatureUse("poster-studio")
                    vm.navigate(Batch5PosterStudio)
                }
                EntryRow(
                    Icons.Outlined.CalendarMonth, "听歌挑战",
                    buildString {
                        append(
                            if (dailyDone) "每日猜一首打卡 · 今日已完成"
                            else "每日猜一首打卡 · 今日还没答"
                        )
                        if (checkinStreak > 0) {
                            append(" · 连打 $checkinStreak 天")
                        }
                    },
                ) {
                    content.recordFeatureUse("listen-challenge")
                    vm.navigate(Batch5Challenge)
                }
                HubGroupLabel("桌面与手表")
                EntryRow(
                    Icons.Outlined.PictureInPictureAlt, "悬浮窗 · 歌词与宠物",
                    when {
                        floatingRunning && petRunning ->
                            "歌词与宠物都运行中，点开调样式与大小"
                        floatingRunning -> "歌词悬浮窗运行中，宠物也可同时开"
                        petRunning -> "宠物运行中，歌词悬浮窗也可同时开"
                        else -> "歌词悬浮桌面、宠物陪听，可同时开"
                    },
                ) {
                    content.recordFeatureUse("floating-lyric")
                    vm.navigate(Batch5FloatingLyric)
                }
                EntryRow(
                    Icons.Outlined.Watch, "Wear 伴侣",
                    if (WearCompanion.dataLayer.isAvailable) {
                        "大按钮控制播放与音量 · 手表已连接"
                    } else {
                        "大按钮控制播放与音量 · 手表端未接入"
                    },
                ) {
                    content.recordFeatureUse("wear-companion")
                    vm.navigate(Batch5WearCompanion)
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "悬浮窗需系统权限，页内先说明再授权；Wear 暂无手表端 App，" +
                    "伴侣页控制手机播放。",
                style = FlymeType.micro, color = c.ink3,
            )
        }
    }
}
