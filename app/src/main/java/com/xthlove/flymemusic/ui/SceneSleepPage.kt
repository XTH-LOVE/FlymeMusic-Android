package com.xthlove.flymemusic.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.SceneAmbient
import com.xthlove.flymemusic.data.SceneSleepSession

/**
 * 12. 睡眠电台页：时长/渐弱/环境音设置与运行状态。
 * 合成与会话见 data/SceneSleep.kt；设置持久化走 Store 既有 get/put。
 */
@Composable
fun SceneSleepPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val session by SceneSleepSession.state.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()

    var totalMin by remember {
        mutableIntStateOf(vm.store.getInt("sceneSleepTotalMin", 30))
    }
    var fadeMin by remember {
        mutableIntStateOf(vm.store.getInt("sceneSleepFadeMin", 5))
    }
    var ambient by remember {
        mutableStateOf(SceneAmbient.fromId(vm.store.getString("sceneSleepAmbient", "rain")))
    }
    var ambientVolume by remember {
        mutableFloatStateOf(vm.store.getFloat("sceneSleepAmbientVolume", 0.5f))
    }
    // 音乐来源：0当前队列 1收藏随机 2最近播放 3只要环境音
    var musicSource by remember { mutableIntStateOf(0) }

    fun persist() {
        vm.store.putInt("sceneSleepTotalMin", totalMin)
        vm.store.putInt("sceneSleepFadeMin", fadeMin)
        vm.store.putString("sceneSleepAmbient", ambient.id)
        vm.store.putFloat("sceneSleepAmbientVolume", ambientVolume)
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "睡眠电台")
            Text(
                "设定时长后音乐会慢慢变小声，最后停下；可以叠一层本地合成的雨声或海浪。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            // 29 睡眠月亮：运行中按真实剩余时间升起，渐弱同步收暗；
            // 未开始时停在山后低位预览，不假装已有进度
            val motionIntensity = rememberFlymeMotionIntensity()
            val moonProgress = if (session.running && session.totalMin > 0) {
                val totalSec = session.totalMin * 60f
                (1f - session.remainSec / totalSec).coerceIn(0f, 1f)
            } else {
                0.06f
            }
            SleepMoonScene(
                progress = moonProgress,
                fadeFactor = if (session.running) session.fadeFactor else 1f,
                intensity = motionIntensity,
                modifier = Modifier.fillMaxWidth().height(168.dp),
                showPercent = session.running,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (session.running) {
                    "月亮随定时进度升起，渐弱时月光同步变暗"
                } else {
                    "开始后月亮会随剩余时间慢慢升起"
                },
                style = FlymeType.micro, color = c.ink3,
            )
            Spacer(Modifier.height(16.dp))
        }

        if (session.running) {
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            "%d:%02d".format(session.remainSec / 60, session.remainSec % 60),
                            fontSize = 44.sp, lineHeight = 50.sp,
                            fontWeight = FontWeight.Bold, color = c.ink,
                        )
                        Text(
                            "后停止 · 共 ${session.totalMin} 分钟 · 最后 ${session.fadeMin} 分钟渐弱" +
                                if (session.ambient != SceneAmbient.NONE)
                                    " · ${session.ambient.label}" else "",
                            style = FlymeType.caption, color = c.ink2,
                        )
                        if (session.fadeFactor < 1f) {
                            Spacer(Modifier.height(6.dp))
                            Text("正在渐弱，当前音量约 ${(session.fadeFactor * 100).toInt()}%",
                                style = FlymeType.caption, color = c.emerald)
                        }
                        if (session.ambient != SceneAmbient.NONE) {
                            Spacer(Modifier.height(14.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("环境音", style = FlymeType.caption, color = c.ink2)
                                Spacer(Modifier.width(12.dp))
                                Slider(
                                    value = session.ambientVolume,
                                    onValueChange = {
                                        ambientVolume = it
                                        SceneSleepSession.setAmbientVolume(it)
                                    },
                                    onValueChangeFinished = { persist() },
                                    valueRange = 0f..1f,
                                    modifier = Modifier.weight(1f).a11ySlider(
                                        "环境音音量", "${(session.ambientVolume * 100).toInt()}%",
                                    ),
                                    colors = SliderDefaults.colors(
                                        thumbColor = c.ink, activeTrackColor = c.ink,
                                        inactiveTrackColor = c.inset),
                                )
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        InkPillButton("取消睡眠定时") {
                            SceneSleepSession.cancel()
                            vm.toast("已取消，系统媒体音量已恢复")
                        }
                        Spacer(Modifier.height(8.dp))
                        SceneNote("离开本页定时继续；到时暂停播放（不清空队列），" +
                            "系统媒体音量恢复到开始前的值。")
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
        }

        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    SceneCardTitle("睡眠时长")
                    Spacer(Modifier.height(10.dp))
                    SceneChips(
                        listOf("15 分钟", "30 分钟", "45 分钟", "60 分钟", "90 分钟"),
                        listOf(15, 30, 45, 60, 90).indexOf(totalMin).coerceAtLeast(0),
                    ) { totalMin = listOf(15, 30, 45, 60, 90)[it]; persist() }
                    Spacer(Modifier.height(16.dp))
                    SceneCardTitle("最后渐弱")
                    Spacer(Modifier.height(10.dp))
                    SceneChips(
                        listOf("1 分钟", "3 分钟", "5 分钟", "10 分钟", "全程"),
                        when (fadeMin) {
                            1 -> 0; 3 -> 1; 5 -> 2; 10 -> 3; else -> 4
                        },
                    ) {
                        fadeMin = listOf(1, 3, 5, 10, totalMin)[it]
                            .coerceAtMost(totalMin)
                        persist()
                    }
                    Spacer(Modifier.height(16.dp))
                    SceneCardTitle("环境音（本地合成，不下载）")
                    Spacer(Modifier.height(10.dp))
                    SceneChips(
                        SceneAmbient.entries.map { it.label },
                        SceneAmbient.entries.indexOf(ambient),
                    ) { ambient = SceneAmbient.entries[it]; persist() }
                    Spacer(Modifier.height(6.dp))
                    SceneNote(ambient.hint)
                    if (ambient != SceneAmbient.NONE) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("环境音量", style = FlymeType.caption, color = c.ink2)
                            Spacer(Modifier.width(12.dp))
                            Slider(
                                value = ambientVolume,
                                onValueChange = { ambientVolume = it },
                                onValueChangeFinished = { persist() },
                                valueRange = 0f..1f,
                                modifier = Modifier.weight(1f).a11ySlider(
                                    "环境音音量", "${(ambientVolume * 100).toInt()}%",
                                ),
                                colors = SliderDefaults.colors(
                                    thumbColor = c.ink, activeTrackColor = c.ink,
                                    inactiveTrackColor = c.inset),
                            )
                            Text("${(ambientVolume * 100).toInt()}%",
                                style = FlymeType.caption, color = c.ink2)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    SceneCardTitle("音乐来源")
                    Spacer(Modifier.height(10.dp))
                    SegmentedControl(
                        listOf("当前队列", "收藏随机", "最近播放", "只要环境音"),
                        musicSource,
                    ) { musicSource = it }
                    Spacer(Modifier.height(8.dp))
                    SceneNote(
                        when (musicSource) {
                            0 -> if (playerState.current != null)
                                "继续播当前队列《${playerState.current!!.name}》起的歌"
                            else "当前没有在播的歌，开始后只有环境音"
                            1 -> "从收藏 ${favorites.size} 首里随机播放"
                            2 -> "从最近播放 ${recents.size} 首里顺序播放"
                            else -> "不播音乐，只放环境音并定时停止"
                        },
                    )
                    Spacer(Modifier.height(14.dp))
                    InkPillButton(
                        if (session.running) "按新设置重新开始" else "开始睡眠电台",
                    ) {
                        persist()
                        when (musicSource) {
                            1 -> if (favorites.isNotEmpty())
                                vm.player.playQueue(favorites.shuffled(), 0)
                            else vm.toast("收藏是空的，只放环境音")
                            2 -> if (recents.isNotEmpty())
                                vm.player.playQueue(recents, 0)
                            else vm.toast("还没有最近播放，只放环境音")
                            3 -> vm.player.pause()
                            else -> Unit
                        }
                        SceneSleepSession.start(
                            context, vm.player, totalMin,
                            fadeMin.coerceAtMost(totalMin), ambient, ambientVolume,
                        )
                        vm.toast("睡眠电台已开始，$totalMin 分钟后停止")
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(14.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    SceneCardTitle("如实说明")
                    Spacer(Modifier.height(8.dp))
                    SceneNote(
                        "环境音是手机本地实时合成的（滤波噪声），不是录音文件，" +
                            "不耗流量；雨声带随机雨滴颗粒，海浪是约 11 秒一个呼吸周期。\n" +
                            "音乐渐弱改的是系统媒体音量（播放器暂无独立音量接口），" +
                            "渐弱期间其他 App 的媒体声也会变小；结束或取消后自动恢复" +
                            "开始前的音量。定时期间请勿手动调音量，会被渐弱逻辑覆盖。",
                    )
                }
            }
        }
    }
}
