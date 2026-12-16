package com.xthlove.flymemusic.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.danmakuAlpha
import com.xthlove.flymemusic.data.danmakuEnabled
import com.xthlove.flymemusic.data.danmakuSpeed
import com.xthlove.flymemusic.data.headsetDoubleAction
import com.xthlove.flymemusic.data.headsetTapEnabled
import com.xthlove.flymemusic.data.headsetTripleAction
import com.xthlove.flymemusic.data.headsetTapWindowMs
import com.xthlove.flymemusic.data.partyFlashAck
import com.xthlove.flymemusic.data.partyFlashEnabled
import com.xthlove.flymemusic.data.partyFlashIntensity
import com.xthlove.flymemusic.data.partyFlashScreen
import com.xthlove.flymemusic.data.partyFlashTorch
import com.xthlove.flymemusic.data.photoMusicUseAi
import com.xthlove.flymemusic.data.shakeNextEnabled
import com.xthlove.flymemusic.data.shakeSensitivity

/**
 * 第三批 A 设置区：照片配乐 / 歌词弹幕 / 节拍闪光灯 / 摇一摇 /
 * 耳机多击。待接入：SettingsPages 的 LazyColumn 里加一行
 * item { PartySettingsSection(vm) { vm.navigate(Screen.PhotoMusic) } }。
 * 文案如实写清限制与代价（光敏、单击延迟、耳机差异）。
 */
@Composable
fun PartySettingsSection(
    vm: AppViewModel,
    onOpenPhotoMusic: (() -> Unit)? = null,
) {
    val c = LocalFlyme.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val settingsVer by vm.store.settingsVersion.collectAsState()

    var danmaku by remember(settingsVer) { mutableStateOf(vm.store.danmakuEnabled) }
    var danmakuSpeed by remember(settingsVer) {
        mutableFloatStateOf(vm.store.danmakuSpeed)
    }
    var danmakuAlpha by remember(settingsVer) {
        mutableFloatStateOf(vm.store.danmakuAlpha)
    }
    var flash by remember(settingsVer) { mutableStateOf(vm.store.partyFlashEnabled) }
    var flashTorch by remember(settingsVer) {
        mutableStateOf(vm.store.partyFlashTorch)
    }
    var flashScreen by remember(settingsVer) {
        mutableStateOf(vm.store.partyFlashScreen)
    }
    var flashIntensity by remember(settingsVer) {
        mutableFloatStateOf(vm.store.partyFlashIntensity)
    }
    var showFlashWarning by remember { mutableStateOf(false) }
    var shake by remember(settingsVer) { mutableStateOf(vm.store.shakeNextEnabled) }
    var shakeSens by remember(settingsVer) {
        mutableFloatStateOf(vm.store.shakeSensitivity)
    }
    var headset by remember(settingsVer) {
        mutableStateOf(vm.store.headsetTapEnabled)
    }
    var headsetWindow by remember(settingsVer) {
        mutableIntStateOf(vm.store.headsetTapWindowMs)
    }
    var headsetDouble by remember(settingsVer) {
        mutableStateOf(vm.store.headsetDoubleAction)
    }
    var headsetTriple by remember(settingsVer) {
        mutableStateOf(vm.store.headsetTripleAction)
    }
    var photoAi by remember(settingsVer) {
        mutableStateOf(vm.store.photoMusicUseAi)
    }

    @Composable
    fun SwitchRow(
        title: String,
        desc: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title, fontSize = 16.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                Text(desc, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
            }
            Switch(
                checked = checked,
                onCheckedChange = onChange,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = c.ink,
                    checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                ),
                modifier = Modifier.semantics { contentDescription = "$title 开关" },
            )
        }
    }

    @Composable
    fun SliderRow(
        label: String,
        value: Float,
        range: ClosedFloatingPointRange<Float>,
        valueText: String,
        onChange: (Float) -> Unit,
        onFinished: () -> Unit,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label, fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2,
                modifier = Modifier.width(52.dp),
            )
            Slider(
                value = value,
                onValueChange = onChange,
                onValueChangeFinished = onFinished,
                valueRange = range,
                colors = SliderDefaults.colors(
                    thumbColor = c.ink, activeTrackColor = c.ink,
                    inactiveTrackColor = c.hairline,
                ),
                modifier = Modifier.weight(1f)
                    .semantics { contentDescription = label },
            )
            Text(
                valueText, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                modifier = Modifier.width(52.dp),
            )
        }
    }

    @Composable
    fun Divider() {
        HorizontalDivider(
            Modifier.padding(horizontal = 16.dp),
            color = c.hairline, thickness = 0.5.dp,
        )
    }

    Column {
        SectionTitle("玩法与互动")
        FlymeCard(Modifier.fillMaxWidth()) {
            // ---------- 26 照片配乐 ----------
            if (onOpenPhotoMusic != null) {
                Row(
                    Modifier.fillMaxWidth()
                        .flymeClickable("打开照片配乐") { onOpenPhotoMusic() }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "照片配乐", fontSize = 16.sp, lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Text(
                            "选一张照片，按色调氛围配歌，生成分享图或 12 秒短视频",
                            fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                        )
                    }
                    androidx.compose.material3.Icon(
                        Icons.Outlined.KeyboardArrowRight,
                        null, tint = c.ink3, modifier = Modifier.width(22.dp),
                    )
                }
                Divider()
            }
            SwitchRow(
                "照片配乐用 AI 判断氛围",
                "把本地分析出的色调描述（不是照片）发给当前 AI 模型生成氛围词；" +
                    "模型不可用时自动用本地规则，页面会明示来源",
                photoAi,
            ) {
                photoAi = it; vm.store.photoMusicUseAi = it
            }
            Divider()

            // ---------- 27 歌词弹幕 ----------
            SwitchRow(
                "歌词弹幕",
                "歌词页上部横飘当前句与下一句，不挡底部控制；" +
                    "歌词页底部也有快速开关",
                danmaku,
            ) {
                danmaku = it; vm.store.danmakuEnabled = it
            }
            if (danmaku) {
                SliderRow(
                    "速度", danmakuSpeed, 0.5f..2f,
                    "${"%.1f".format(danmakuSpeed)}x",
                    onChange = { danmakuSpeed = it },
                    onFinished = { vm.store.danmakuSpeed = danmakuSpeed },
                )
                SliderRow(
                    "透明度", danmakuAlpha, 0.25f..1f,
                    "${(danmakuAlpha * 100).toInt()}%",
                    onChange = { danmakuAlpha = it },
                    onFinished = { vm.store.danmakuAlpha = danmakuAlpha },
                )
                Spacer(Modifier.height(8.dp))
            }
            Divider()

            // ---------- 28 节拍闪光灯 ----------
            SwitchRow(
                "节拍闪光灯派对",
                "按歌曲真实鼓点闪手机闪光灯和屏幕，播放时生效，默认关。" +
                    "已做限频（每秒最多闪 3 次）与 5 分钟自动停止",
                flash,
            ) { on ->
                if (on) {
                    // 系统功能首次确认（含光敏提示），确认后才启用闪光灯
                    vm.launchAfterSystemConfirm(scope, SystemGates.FLASHLIGHT) {
                        vm.store.partyFlashAck = true
                        flash = true; vm.store.partyFlashEnabled = true
                        vm.toast("播放歌曲时闪光灯会随鼓点闪烁")
                    }
                } else {
                    flash = false; vm.store.partyFlashEnabled = false
                }
            }
            if (flash) {
                SwitchRow("闪光灯", "驱动手机背部闪光灯（被相机占用时只闪屏幕）", flashTorch) {
                    flashTorch = it; vm.store.partyFlashTorch = it
                }
                SwitchRow("屏幕闪烁", "屏幕叠一层随鼓点的白闪（透明度已封顶）", flashScreen) {
                    flashScreen = it; vm.store.partyFlashScreen = it
                }
                SliderRow(
                    "强度", flashIntensity, 0.2f..1f,
                    "${(flashIntensity * 100).toInt()}%",
                    onChange = { flashIntensity = it },
                    onFinished = { vm.store.partyFlashIntensity = flashIntensity },
                )
                Text(
                    "光敏提示：闪烁可能诱发光敏性不适，有癫痫史或对闪光敏感请勿开启，" +
                        "也不要对着他人眼睛闪。慢歌鼓点弱时会闪得稀疏，属正常。",
                    fontSize = 12.sp, lineHeight = 16.sp, color = c.warn,
                    modifier = Modifier.padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp),
                )
            }
            Divider()

            // ---------- 29 摇一摇 ----------
            SwitchRow(
                "摇一摇切歌",
                "来回摇手机切到下一首。需连续反向摇动才触发，" +
                    "走路、放桌上一般不会误触；触发后 1.6 秒内不重复切",
                shake,
            ) { on ->
                if (on) {
                    vm.launchAfterSystemConfirm(scope, SystemGates.SENSORS) {
                        shake = true; vm.store.shakeNextEnabled = true
                    }
                } else {
                    shake = false; vm.store.shakeNextEnabled = false
                }
            }
            if (shake) {
                SliderRow(
                    "灵敏度", shakeSens, 0f..1f,
                    "${(shakeSens * 100).toInt()}%",
                    onChange = { shakeSens = it },
                    onFinished = { vm.store.shakeSensitivity = shakeSens },
                )
                Text(
                    "误触多就调低，摇不动就调高。放口袋里走路建议先关掉。",
                    fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp),
                )
            }
            Divider()

            // ---------- 30 耳机多击 ----------
            SwitchRow(
                "耳机多击控制",
                "耳机键单击播放/暂停，双击/三击动作可在下方自定义。" +
                    "开启后单击会延迟约 0.4 秒等连击判定，这是多击识别的代价",
                headset,
            ) {
                headset = it; vm.store.headsetTapEnabled = it
            }
            if (headset) {
                Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    Text(
                        "连击判定窗", fontSize = 14.sp, lineHeight = 18.sp,
                        color = c.ink2,
                    )
                    Spacer(Modifier.height(8.dp))
                    val options = listOf(280, 380, 500)
                    SegmentedControl(
                        options.map { "${it}ms" },
                        options.indexOf(headsetWindow).coerceAtLeast(1),
                    ) { i ->
                        headsetWindow = options[i]
                        vm.store.headsetTapWindowMs = headsetWindow
                    }
                    Spacer(Modifier.height(12.dp))
                    val actionKeys = listOf("next", "previous", "favorite", "voice", "none")
                    val actionLabels = listOf("下一首", "上一首", "收藏", "AI助手", "无")
                    Text("双击动作", fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
                    Spacer(Modifier.height(8.dp))
                    SegmentedControl(
                        actionLabels,
                        actionKeys.indexOf(headsetDouble).coerceAtLeast(0),
                    ) { i ->
                        headsetDouble = actionKeys[i]
                        vm.store.headsetDoubleAction = headsetDouble
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("三击动作", fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
                    Spacer(Modifier.height(8.dp))
                    SegmentedControl(
                        actionLabels,
                        actionKeys.indexOf(headsetTriple).coerceAtLeast(1),
                    ) { i ->
                        headsetTriple = actionKeys[i]
                        vm.store.headsetTripleAction = headsetTriple
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "耳机差异：有线单键线控和部分蓝牙耳机发「耳机键」事件，" +
                            "由这里识别多击；多数真无线耳机双击已在耳机里译成" +
                            "「下一首」直接发来，本来就能切歌，不受此开关影响；" +
                            "敲耳机壳的手势由耳机自己识别，App 只能收到它译出的媒体键。",
                        fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                    )
                }
            }
        }
    }

    if (showFlashWarning) {
        AlertDialog(
            onDismissRequest = { showFlashWarning = false },
            title = { Text("光敏安全提示") },
            text = {
                Text(
                    "节拍闪光灯会让手机闪光灯和屏幕随鼓点快速闪烁" +
                        "（已限频：每秒最多 3 次，连续运行 5 分钟自动停止）。\n\n" +
                        "如果你或周围的人有癫痫史、对闪光敏感，或正在驾驶，" +
                        "请不要开启。也不要把闪光灯对着他人的眼睛。\n\n" +
                        "确认了解风险后再开启。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.store.partyFlashAck = true
                    vm.store.partyFlashEnabled = true
                    flash = true
                    showFlashWarning = false
                    vm.toast("播放歌曲时闪光灯会随鼓点闪烁")
                }) { Text("了解风险，开启") }
            },
            dismissButton = {
                TextButton(onClick = { showFlashWarning = false }) {
                    Text("取消")
                }
            },
        )
    }
}
