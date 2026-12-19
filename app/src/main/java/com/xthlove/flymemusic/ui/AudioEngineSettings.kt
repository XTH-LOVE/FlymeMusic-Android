package com.xthlove.flymemusic.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import com.xthlove.flymemusic.data.EQ_PROFILE_DEFAULT_KEY
import com.xthlove.flymemusic.data.deviceEqMemoryEnabled
import com.xthlove.flymemusic.data.deviceEqProfiles
import com.xthlove.flymemusic.data.floatOutputEnabled
import com.xthlove.flymemusic.data.stereoWidth
import com.xthlove.flymemusic.player.AudioEngineState
import com.xthlove.flymemusic.player.pcmEncodingLabel
import kotlin.math.roundToInt

/**
 * 0.4.0 方案 E 音质引擎设置区：Float PCM 输出 / 声场宽度 /
 * 耳机分设备 EQ 记忆。文案人话且如实：实际输出格式读处理器
 * configure 实测（AudioEngineState.actualOutput），开关状态
 * 不冒充实际格式；不支持浮点时明说已回落 16 位。
 */
@Composable
fun AudioEngineSettingsSection(vm: AppViewModel) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val actual by AudioEngineState.actualOutput.collectAsState()
    val eqStatus by AudioEngineState.eqDeviceStatus.collectAsState()

    var floatOn by remember(settingsVer) {
        mutableStateOf(vm.store.floatOutputEnabled)
    }
    var width by remember(settingsVer) {
        mutableFloatStateOf(vm.store.stereoWidth)
    }
    var deviceEqOn by remember(settingsVer) {
        mutableStateOf(vm.store.deviceEqMemoryEnabled)
    }
    val profiles = remember(settingsVer) { vm.store.deviceEqProfiles() }

    @Composable
    fun switchColors() = SwitchDefaults.colors(
        checkedTrackColor = c.ink,
        checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
    )

    Column {
        SectionTitle("音质引擎")
        FlymeCard(Modifier.fillMaxWidth()) {
            // ---------- Float PCM 输出 ----------
            Row(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Float 高精度输出",
                        style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        "把声音转成浮点格式再处理和输出，调均衡、声场时" +
                            "少一点精度损失；普通 16 位歌曲不会凭空变高清。" +
                            "设备不支持或浮点播放失败时自动回落 16 位，" +
                            "不影响播歌，切换后下一首歌生效。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                Switch(
                    checked = floatOn,
                    onCheckedChange = { on ->
                        floatOn = on
                        vm.player.setFloatOutput(on)
                        if (on && !AudioEngineState.floatCapable) {
                            vm.toast("这台设备不支持浮点输出，已自动用 16 位")
                        }
                    },
                    colors = switchColors(),
                    modifier = Modifier.a11ySwitch("Float 高精度输出", floatOn),
                )
            }
            Column(
                Modifier.padding(horizontal = 16.dp).padding(bottom = 14.dp),
            ) {
                val a = actual
                Text(
                    if (a == null) {
                        "实际输出：还没播放，播一首歌后这里显示真实格式"
                    } else {
                        // configure 实测值：播放中即当前格式，
                        // 停播后为最近一次，不冒充当前状态
                        val rate = if (a.sampleRate % 1000 == 0) {
                            "${a.sampleRate / 1000}kHz"
                        } else {
                            "%.1fkHz".format(
                                java.util.Locale.US, a.sampleRate / 1000f,
                            )
                        }
                        "最近一次实际输出：${pcmEncodingLabel(a.outputEncoding)}" +
                            " · $rate · ${a.channelCount} 声道" +
                            "（进入处理链的是 ${pcmEncodingLabel(a.inputEncoding)}）"
                    },
                    style = FlymeType.caption,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                Text(
                    when {
                        floatOn && a != null &&
                            a.outputEncoding != C.ENCODING_PCM_FLOAT ->
                            "已开启但实际是 16 位：${AudioEngineState.floatCapabilityReason}。" +
                                "如果刚切换开关，下一首歌再看这里。"
                        floatOn ->
                            "${AudioEngineState.floatCapabilityReason}。" +
                                "蓝牙耳机最终还会经蓝牙编码传输，" +
                                "那一层由系统决定，应用看不到。"
                        else ->
                            "当前用 16 位输出（与旧版一致）。" +
                                AudioEngineState.floatCapabilityReason + "。"
                    },
                    style = FlymeType.micro, color = c.ink3,
                )
            }

            HorizontalDivider(
                Modifier.padding(horizontal = 16.dp),
                color = c.hairline, thickness = 0.5.dp,
            )

            // ---------- 均衡器山丘预览（28） ----------
            // 只读展示已保存的真实频段值（毫贝尔），调整仍在
            // 播放页均衡器面板；这里不另设一套控制，避免两处打架。
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                val eqOn = remember(settingsVer) { vm.store.eqEnabled }
                val savedBands = remember(settingsVer) {
                    vm.store.eqBands.map { it.toFloat() }
                        .ifEmpty { List(5) { 0f } }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "均衡器曲线",
                            style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Text(
                            if (eqOn) "均衡器已开启，曲线是当前保存的频段增益；" +
                                "在播放页点均衡器图标可拖动调整。"
                            else "均衡器未开启，曲线是上次保存的频段增益；" +
                                "在播放页点均衡器图标可开启并调整。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                EqHill(
                    levelsMb = savedBands,
                    rangeMb = 1500f,
                    lineColor = c.emerald,
                    gridColor = c.ink3,
                    intensity = rememberFlymeMotionIntensity(),
                    modifier = Modifier.fillMaxWidth().height(84.dp),
                    contentDescription = "均衡器频段曲线预览，只读",
                )
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth()) {
                    listOf("低频", "中低", "中频", "中高", "高频")
                        .take(savedBands.size)
                        .forEach { label ->
                            Text(
                                label, style = FlymeType.micro, color = c.ink3,
                                modifier = Modifier.weight(1f),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                }
            }

            HorizontalDivider(
                Modifier.padding(horizontal = 16.dp),
                color = c.hairline, thickness = 0.5.dp,
            )

            // ---------- 声场宽度 ----------
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "声场宽度",
                            style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Text(
                            "把左右声道的差异放大或缩小：往左收窄、" +
                                "往右更开阔。100% 是原声，完全不处理；" +
                                "拉太宽人声会发虚，单声道歌曲无效。",
                            style = FlymeType.caption,
                            color = c.ink2,
                        )
                    }
                    Text(
                        "${(width * 100).roundToInt()}%",
                        style = FlymeType.body,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                }
                Slider(
                    value = width,
                    onValueChange = { v ->
                        width = v
                        vm.player.setStereoWidth(v, persist = false)
                    },
                    onValueChangeFinished = {
                        vm.player.setStereoWidth(width, persist = true)
                    },
                    valueRange = 0f..2f,
                    steps = 39,
                    colors = SliderDefaults.colors(
                        thumbColor = c.ink, activeTrackColor = c.ink,
                        inactiveTrackColor = c.hairline,
                    ),
                    modifier = Modifier.fillMaxWidth()
                        .a11ySlider(
                            "声场宽度",
                            "${(width * 100).roundToInt()}%",
                        ),
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        "窄（0% 单声道）", style = FlymeType.micro, color = c.ink3,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "原声 100%", style = FlymeType.micro, color = c.ink3,
                    )
                    Text(
                        "宽 200%", style = FlymeType.micro, color = c.ink3,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (width != 1f) {
                    TextButton(
                        onClick = {
                            width = 1f
                            vm.player.setStereoWidth(1f, persist = true)
                        },
                        contentPadding = PaddingValues(
                            horizontal = 0.dp, vertical = 4.dp,
                        ),
                    ) {
                        Text("恢复原声", style = FlymeType.caption, color = c.ink)
                    }
                }
            }

            HorizontalDivider(
                Modifier.padding(horizontal = 16.dp),
                color = c.hairline, thickness = 0.5.dp,
            )

            // ---------- 耳机分设备 EQ ----------
            Row(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "耳机均衡记忆",
                        style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        "每副耳机记住自己的均衡器设置，连上自动切换；" +
                            "调均衡时会自动记到当前耳机上。认不出具体" +
                            "耳机时用默认设置，有线耳机只能按类型记一份。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                Switch(
                    checked = deviceEqOn,
                    onCheckedChange = { on ->
                        deviceEqOn = on
                        vm.player.setDeviceEqMemory(on)
                    },
                    colors = switchColors(),
                    modifier = Modifier.a11ySwitch("耳机均衡记忆", deviceEqOn),
                )
            }
            Column(
                Modifier.padding(horizontal = 16.dp).padding(bottom = 14.dp),
            ) {
                val identity = eqStatus.identity
                Text(
                    if (identity == null) {
                        "当前设备：扬声器或认不出的设备（用默认均衡）"
                    } else {
                        "当前设备：${identity.label}（${identity.kind}）" +
                            if (deviceEqOn) {
                                if (eqStatus.hasProfile) {
                                    "，已记住它的均衡"
                                } else {
                                    "，还没记过，调整均衡后会自动记住"
                                }
                            } else {
                                ""
                            }
                    },
                    style = FlymeType.caption,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                if (profiles.isNotEmpty()) {
                    val names = profiles.entries.joinToString("、") {
                        (key, profile) ->
                        if (key == EQ_PROFILE_DEFAULT_KEY) {
                            "默认"
                        } else {
                            profile.label
                        }
                    }
                    Text(
                        "已记住 ${profiles.size} 份：$names",
                        style = FlymeType.micro, color = c.ink3,
                    )
                    TextButton(
                        onClick = {
                            vm.player.clearDeviceEqProfiles()
                            vm.toast("已清除耳机均衡档案，当前均衡不变")
                        },
                        contentPadding = PaddingValues(
                            horizontal = 0.dp, vertical = 4.dp,
                        ),
                    ) {
                        Text(
                            "清除已记住的耳机均衡",
                            style = FlymeType.caption, color = c.ink,
                        )
                    }
                }
            }
        }
    }
}
