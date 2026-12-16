package com.xthlove.flymemusic.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.ambientMode
import com.xthlove.flymemusic.data.ambientVolume
import com.xthlove.flymemusic.data.autoMixBeatAlign
import com.xthlove.flymemusic.data.autoMixEnabled
import com.xthlove.flymemusic.data.autoMixSec
import com.xthlove.flymemusic.data.floatingLyricEnabled
import com.xthlove.flymemusic.data.vocalMode
import com.xthlove.flymemusic.data.vocalStrength
import com.xthlove.flymemusic.player.AmbientMode
import com.xthlove.flymemusic.player.ExperienceAudioState
import com.xthlove.flymemusic.player.VocalMode
import com.xthlove.flymemusic.widget.FloatingLyricService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 体验组设置区：AutoMix 无缝串烧 / 人声增强与伴奏削弱 /
 * 环境音效（本地合成）/ 桌面歌词悬浮窗。
 * 文案如实写清效果上限，不把近似实现吹成 AI 分轨/录音素材。
 */
@Composable
fun ExperienceSettingsSection(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsVer by vm.store.settingsVersion.collectAsState()

    var autoMix by remember(settingsVer) { mutableStateOf(vm.store.autoMixEnabled) }
    var autoMixSec by remember(settingsVer) { mutableIntStateOf(vm.store.autoMixSec) }
    var beatAlign by remember(settingsVer) { mutableStateOf(vm.store.autoMixBeatAlign) }
    var floating by remember(settingsVer) {
        mutableStateOf(vm.store.floatingLyricEnabled && FloatingLyricService.isRunning)
    }
    var canOverlay by remember(settingsVer) {
        mutableStateOf(FloatingLyricService.canDraw(context))
    }
    // 当前曲估算 BPM（AutoMix 开时轮询展示，测不出就如实说）
    var bpmText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(autoMix) {
        if (!autoMix) {
            bpmText = null
            return@LaunchedEffect
        }
        while (true) {
            val bpm = ExperienceAudioState.beat.estimateBpm()
            bpmText = if (bpm != null) {
                "当前歌曲估算约 ${bpm.toInt()} BPM，混音起点会对齐节拍"
            } else {
                "当前歌曲暂未测出稳定节拍（慢歌/弱鼓点常见），将直接交叉混音"
            }
            delay(2000)
        }
    }

    val overlayLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        canOverlay = FloatingLyricService.canDraw(context)
        if (canOverlay && vm.store.floatingLyricEnabled) {
            floating = FloatingLyricService.start(context)
            vm.toast(if (floating) "桌面歌词已开启，可拖动" else "悬浮窗启动失败，请重试")
        } else if (!canOverlay) {
            floating = false
            vm.store.floatingLyricEnabled = false
            vm.toast("未授予悬浮窗权限，桌面歌词未开启")
        }
    }

    Column {
    SectionTitle("音效与体验")
    FlymeCard(Modifier.fillMaxWidth()) {
        // ---------- AutoMix ----------
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "AutoMix 无缝串烧", fontSize = 16.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                Text(
                    "下一首提前预载，结尾与下一首开头重叠交叉混音（DJ 式串烧）；" +
                        "与无缝播放、淡入淡出互斥，开一个会自动关另两个",
                    fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                )
            }
            Switch(
                checked = autoMix,
                onCheckedChange = { on ->
                    autoMix = on
                    vm.player.setAutoMix(on)
                },
                colors = SwitchDefaults.colors(
                    checkedTrackColor = c.ink,
                    checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                ),
                modifier = Modifier.semantics { contentDescription = "AutoMix 开关" },
            )
        }
        if (autoMix) {
            Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
                Text(
                    "交叉混音时长", fontSize = 16.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                Spacer(Modifier.height(10.dp))
                val secOptions = listOf(4, 6, 8, 12, 16)
                SegmentedControl(
                    secOptions.map { "${it}秒" },
                    secOptions.indexOf(autoMixSec).coerceAtLeast(2),
                ) { i ->
                    autoMixSec = secOptions[i]
                    vm.player.setAutoMixSec(autoMixSec)
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "节拍对齐", fontSize = 16.sp, lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Text(
                            bpmText ?: "分析当前歌曲节拍，把混音起点对到拍子上",
                            fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                        )
                    }
                    Switch(
                        checked = beatAlign,
                        onCheckedChange = {
                            beatAlign = it
                            vm.store.autoMixBeatAlign = it
                        },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = c.ink,
                            checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                        ),
                        modifier = Modifier.semantics { contentDescription = "节拍对齐开关" },
                    )
                }
                Text(
                    "说明：节拍由能量分析估算，慢歌可能测不出；不做变速对拍，" +
                        "两首速度差很多时仍是淡化衔接。弱网预载失败会自动退回普通切歌。",
                    fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                )
                Spacer(Modifier.height(8.dp))
            }
        }

        HorizontalDivider(
            Modifier.padding(horizontal = 16.dp), color = c.hairline, thickness = 0.5.dp,
        )

        // ---------- 人声 / 环境音（与播放页均衡器面板共用） ----------
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            VocalAmbientControls(vm)
        }

        HorizontalDivider(
            Modifier.padding(horizontal = 16.dp), color = c.hairline, thickness = 0.5.dp,
        )

        // ---------- 桌面歌词悬浮窗 ----------
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "桌面歌词悬浮窗", fontSize = 16.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                Text(
                    "在其他应用上方显示当前歌词行，可拖动，点 ✕ 关闭",
                    fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                )
            }
            Switch(
                checked = floating,
                onCheckedChange = { on ->
                    if (on) {
                        // 系统功能首次确认：确认后才跳系统设置授权
                        scope.launch {
                            val can = FloatingLyricService.canDraw(context)
                            if (vm.confirmSystemFirstUse(SystemGates.OVERLAY, can)) {
                                vm.store.floatingLyricEnabled = true
                                canOverlay = can
                                if (can) {
                                    floating = FloatingLyricService.start(context)
                                    if (!floating) vm.toast("悬浮窗启动失败，请重试")
                                } else {
                                    floating = false
                                    overlayLauncher.launch(
                                        FloatingLyricService
                                            .overlayPermissionIntent(context)
                                    )
                                }
                            } else {
                                floating = false
                                vm.toast(systemGateDeclinedText(SystemGates.OVERLAY))
                            }
                        }
                    } else {
                        floating = false
                        vm.store.floatingLyricEnabled = false
                        FloatingLyricService.stop(context)
                    }
                },
                colors = SwitchDefaults.colors(
                    checkedTrackColor = c.ink,
                    checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                ),
                modifier = Modifier.semantics { contentDescription = "桌面歌词开关" },
            )
        }
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Text(
                if (canOverlay) {
                    "悬浮窗权限已授予。小米等机型若仍不显示，再到系统设置 → 应用 → " +
                        "Flyme Music → 权限里打开「显示悬浮窗/后台弹出界面」。"
                } else {
                    "需要系统悬浮窗权限：点开上方开关会跳转系统设置，找到 Flyme Music " +
                        "并允许「显示在其他应用上层」，返回后自动开启。App 无法替你打开这个权限。"
                },
                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
            )
            if (!canOverlay) {
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = {
                        vm.store.floatingLyricEnabled = true
                        overlayLauncher.launch(
                            FloatingLyricService.overlayPermissionIntent(context)
                        )
                    },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                ) {
                    Text("去系统设置授权悬浮窗", fontSize = 14.sp, color = c.ink)
                }
            }
        }
    }
    }
}

/**
 * 人声增强/伴奏削弱 + 环境音效控件（设置页与播放页均衡器面板共用）。
 * 人声处理是声道差分（mid/side），不是 AI 分轨；环境音是本地合成。
 */
@Composable
fun VocalAmbientControls(vm: AppViewModel) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    var vocalMode by remember(settingsVer) {
        mutableStateOf(VocalMode.fromId(vm.store.vocalMode))
    }
    var vocalStrength by remember(settingsVer) {
        mutableFloatStateOf(vm.store.vocalStrength)
    }
    var ambientMode by remember(settingsVer) {
        mutableStateOf(AmbientMode.fromId(vm.store.ambientMode))
    }
    var ambientVolume by remember(settingsVer) {
        mutableFloatStateOf(vm.store.ambientVolume)
    }

    Text(
        "人声处理", fontSize = 16.sp, lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold, color = c.ink,
    )
    Text(
        "人声增强让中央人声更靠前；伴奏削弱压低中央人声方便跟唱。" +
            "声道差分原理：带混响的人声削不干净，单声道歌曲不生效，不是 AI 分轨。",
        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
    )
    Spacer(Modifier.height(10.dp))
    SegmentedControl(
        VocalMode.entries.map { it.label },
        vocalMode.ordinal,
    ) { i ->
        vocalMode = VocalMode.entries[i]
        vm.player.setVocalMode(vocalMode)
    }
    if (vocalMode != VocalMode.OFF) {
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "强度", fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2,
                modifier = Modifier.width(44.dp),
            )
            Slider(
                value = vocalStrength,
                onValueChange = { vocalStrength = it },
                onValueChangeFinished = { vm.player.setVocalStrength(vocalStrength) },
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(
                    thumbColor = c.ink, activeTrackColor = c.ink,
                    inactiveTrackColor = c.hairline,
                ),
                modifier = Modifier.weight(1f)
                    .semantics { contentDescription = "人声处理强度" },
            )
            Text(
                "${(vocalStrength * 100).toInt()}%", fontSize = 13.sp,
                lineHeight = 17.sp, color = c.ink2,
                modifier = Modifier.width(44.dp),
            )
        }
    }

    Spacer(Modifier.height(18.dp))
    Text(
        "环境音效", fontSize = 16.sp, lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold, color = c.ink,
    )
    Text(
        "雨声/咖啡馆/海浪由本地实时合成（无音频素材），与音乐叠加播放，" +
            "音乐暂停时也能单独听；是氛围模拟，不是真实录音。",
        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
    )
    Spacer(Modifier.height(10.dp))
    SegmentedControl(
        AmbientMode.entries.map { it.label },
        ambientMode.ordinal,
    ) { i ->
        ambientMode = AmbientMode.entries[i]
        vm.player.setAmbientMode(ambientMode)
    }
    if (ambientMode != AmbientMode.OFF) {
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "音量", fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2,
                modifier = Modifier.width(44.dp),
            )
            Slider(
                value = ambientVolume,
                onValueChange = {
                    ambientVolume = it
                    vm.player.setAmbientVolume(it, persist = false)
                },
                onValueChangeFinished = {
                    vm.player.setAmbientVolume(ambientVolume, persist = true)
                },
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(
                    thumbColor = c.ink, activeTrackColor = c.ink,
                    inactiveTrackColor = c.hairline,
                ),
                modifier = Modifier.weight(1f)
                    .semantics { contentDescription = "环境音效音量" },
            )
            Text(
                "${(ambientVolume * 100).toInt()}%", fontSize = 13.sp,
                lineHeight = 17.sp, color = c.ink2,
                modifier = Modifier.width(44.dp),
            )
        }
    }
}
