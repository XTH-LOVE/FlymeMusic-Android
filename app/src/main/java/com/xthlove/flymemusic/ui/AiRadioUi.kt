package com.xthlove.flymemusic.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.xthlove.flymemusic.ai.AiRadioFreq
import com.xthlove.flymemusic.ai.AiRadioSettings
import com.xthlove.flymemusic.ai.AiSceneRadio
import com.xthlove.flymemusic.ai.YearPersona
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * AI 组 UI 卡片：陪听电台设置 / 一句话点歌 / 年度听歌人格。
 * 入口：设置页 AI 区（陪听设置）、发现页今日电台区 + AI 页快捷
 * （一句话点歌）、统计页 + 我的页（年度人格）。
 */

// ---------------- AI 陪听电台设置 ----------------

@Composable
fun AiRadioSettingsCard(vm: AppViewModel) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val radio = vm.ai.radio
    val status by radio.status.collectAsState()
    val speaking by radio.speaking.collectAsState()
    val ttsError by radio.ttsError.collectAsState()
    var enabled by remember(settingsVer) {
        mutableStateOf(AiRadioSettings.enabled(vm.store))
    }
    var freq by remember(settingsVer) {
        mutableStateOf(AiRadioSettings.freq(vm.store))
    }
    var volume by remember(settingsVer) {
        mutableFloatStateOf(AiRadioSettings.volume(vm.store))
    }

    FlymeCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(12.dp))
                        .background(c.inset),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Outlined.Podcasts, null, tint = c.ink) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "AI 陪听电台", fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        "歌与歌之间语音串场介绍下一首，串场时音乐自动压低音量",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { on ->
                        enabled = on
                        AiRadioSettings.setEnabled(vm.store, on)
                        radio.onEnabledChanged(on)
                        vm.toast(if (on) "AI 陪听已开启，切歌时串场" else "AI 陪听已关闭")
                    },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = c.ink,
                        checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                    ),
                )
            }
            if (enabled) {
                Spacer(Modifier.height(14.dp))
                Text(
                    "串场频率", fontSize = 14.sp, lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                Spacer(Modifier.height(8.dp))
                SegmentedControl(
                    AiRadioFreq.entries.map { it.label },
                    AiRadioFreq.entries.indexOf(freq).coerceAtLeast(0),
                ) { i ->
                    freq = AiRadioFreq.entries[i]
                    AiRadioSettings.setFreq(vm.store, freq)
                }
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "串场音量", fontSize = 14.sp, lineHeight = 18.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${(volume * 100).toInt()}%", fontSize = 13.sp,
                        lineHeight = 17.sp, color = c.ink2,
                    )
                }
                Slider(
                    value = volume,
                    onValueChange = { volume = it },
                    onValueChangeFinished = {
                        AiRadioSettings.setVolume(vm.store, volume)
                    },
                    valueRange = 0.1f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = c.ink, activeTrackColor = c.ink,
                        inactiveTrackColor = c.inset,
                    ),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AiRadioPill(
                        icon = Icons.Outlined.VolumeUp, label = "试听串场",
                    ) { radio.preview() }
                    if (speaking) {
                        AiRadioPill(
                            icon = Icons.Outlined.VolumeOff, label = "停止串场",
                        ) { radio.stopSpeaking() }
                    }
                }
                val note = status.ifBlank { ttsError ?: "" }
                if (note.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(note, fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "文案由 AI 模型生成；模型不可用时用本地模板（只拼真实歌名/歌手），" +
                        "状态行会注明来源。语音用系统朗读引擎。",
                    fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                )
            }
        }
    }
}

@Composable
private fun AiRadioPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
            .border(0.5.dp, c.hairline, RoundedCornerShape(999.dp))
            .flymeClickable(label, enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = c.ink, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                label, fontSize = 13.sp, lineHeight = 17.sp,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
        }
    }
}

// ---------------- 一句话点歌 ----------------

/**
 * 一句话点歌卡：输入场景或点快捷场景 → 真实搜索组队列开播。
 * collapsible=true（AI 页）默认收起只露标题行，省聊天区空间；
 * 发现页今日电台区直接展开。
 */
@Composable
fun SceneRadioCard(vm: AppViewModel, collapsible: Boolean = false) {
    val c = LocalFlyme.current
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(!collapsible) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }

    fun start(scene: String) {
        val trimmed = scene.trim()
        if (trimmed.isBlank() || busy) return
        busy = true
        note = "正在按「$trimmed」找歌…"
        scope.launch {
            try {
                val result = AiSceneRadio.buildAndPlay(vm, trimmed)
                note = result.note
                if (result.tracks.isNotEmpty()) vm.toast(result.note)
            } catch (e: Exception) {
                note = "组队列失败：${e.message ?: "网络异常"}，稍后再试"
            } finally {
                busy = false
            }
        }
    }

    FlymeCard(Modifier.fillMaxWidth(), radius = 24) {
        Column(Modifier.padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth().then(
                    if (collapsible) {
                        Modifier.flymeClickable(
                            if (expanded) "收起一句话点歌" else "展开一句话点歌",
                        ) { expanded = !expanded }
                    } else Modifier,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.AutoAwesome, null, tint = c.emerald)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "一句话点歌", fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        "说个场景，直接组好队列开播",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                }
                if (collapsible) {
                    Icon(
                        if (expanded) Icons.Outlined.ExpandLess
                        else Icons.Outlined.ExpandMore,
                        null, tint = c.ink3,
                    )
                }
            }
            if (expanded) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(999.dp))
                            .background(c.inset)
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                    ) {
                        if (input.isEmpty()) {
                            Text(
                                "比如：下雨天开车听的歌",
                                fontSize = 14.sp, lineHeight = 18.sp, color = c.ink3,
                            )
                        }
                        BasicTextField(
                            value = input,
                            onValueChange = { input = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                fontSize = 14.sp, lineHeight = 18.sp, color = c.ink,
                            ),
                            cursorBrush = SolidColor(c.ink),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { start(input) }),
                            modifier = Modifier.fillMaxWidth().semantics {
                                contentDescription = "输入想听的场景"
                            },
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(999.dp))
                            .background(c.ink)
                            .flymeClickable("按场景生成队列并播放", enabled = !busy) {
                                start(input)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                Modifier.size(18.dp),
                                color = if (c.dark) Color(0xFF111114) else Color.White,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                Icons.Outlined.PlayArrow, null,
                                tint = if (c.dark) Color(0xFF111114) else Color.White,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AiSceneRadio.PRESETS.forEach { preset ->
                        Box(
                            Modifier.clip(RoundedCornerShape(999.dp))
                                .background(c.inset)
                                .flymeClickable("$preset，开播", enabled = !busy) {
                                    input = preset
                                    start(preset)
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                preset, fontSize = 13.sp, lineHeight = 17.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                        }
                    }
                }
                if (note.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(note, fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2)
                }
            }
        }
    }
}

// ---------------- 年度听歌人格 ----------------

@Composable
fun YearPersonaCard(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val events by vm.store.events.collectAsState()
    val result = remember(events) { YearPersona.compute(events) }
    val data = result.data
    var interpretation by remember(events.size) { mutableStateOf("") }
    var interpNote by remember(events.size) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }

    fun ensureInterpretation(onReady: (String) -> Unit) {
        if (data == null) return
        if (interpretation.isNotBlank()) {
            onReady(interpretation)
            return
        }
        busy = true
        scope.launch {
            try {
                val (text, usedModel, error) = YearPersona.interpret(vm, data)
                interpretation = text
                interpNote = if (usedModel) {
                    "AI 解读 · 只依据本机真实统计"
                } else {
                    "模型不可用（$error），以下为本地规则解读，只用真实统计"
                }
                onReady(text)
            } catch (e: Exception) {
                // 解读生成异常也给本地版，不让分享卡死
                val text = YearPersona.localInterpretation(data)
                interpretation = text
                interpNote = "解读生成异常，以下为本地规则解读，只用真实统计"
                onReady(text)
            } finally {
                busy = false
            }
        }
    }

    FlymeCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(12.dp))
                        .background(c.inset),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Outlined.AutoAwesome, null, tint = c.emerald) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "年度听歌人格", fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        if (data == null) "真实统计生成，不编造"
                        else "${data.periodLabel} · ${data.plays} 次播放 · " +
                            "约 ${data.hoursText} 小时 · 活跃 ${data.activeDays} 天",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            if (data == null) {
                Text(
                    result.insufficientReason,
                    fontSize = 14.sp, lineHeight = 20.sp, color = c.ink2,
                )
            } else {
                Text(
                    data.mainTag.name, fontSize = 30.sp, lineHeight = 36.sp,
                    fontWeight = FontWeight.Bold, color = c.ink,
                )
                Text(
                    data.mainTag.evidence, fontSize = 13.sp, lineHeight = 17.sp,
                    color = c.ink2,
                )
                if (data.tags.size > 1) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        data.tags.drop(1).forEach { tag ->
                            Box(
                                Modifier.clip(RoundedCornerShape(999.dp))
                                    .background(c.inset)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    tag.name, fontSize = 13.sp, lineHeight = 17.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                            }
                        }
                    }
                }
                if (interpretation.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        interpretation, fontSize = 14.sp, lineHeight = 21.sp,
                        color = c.ink,
                    )
                    if (interpNote.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            interpNote, fontSize = 12.sp, lineHeight = 16.sp,
                            color = c.ink3,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AiRadioPill(
                        icon = Icons.Outlined.AutoAwesome,
                        label = if (busy) "生成中…" else "生成人格解读",
                        enabled = !busy && !sharing,
                    ) { ensureInterpretation { } }
                    AiRadioPill(
                        icon = Icons.Outlined.Share,
                        label = if (sharing) "制图分享中…" else "分享报告长图",
                        enabled = !busy && !sharing,
                    ) {
                        sharing = true
                        ensureInterpretation { text ->
                            scope.launch {
                                try {
                                    val file = withContext(Dispatchers.IO) {
                                        YearPersona.renderReport(context, data, text)
                                    }
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        file,
                                    )
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "image/png"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        putExtra(
                                            Intent.EXTRA_TEXT,
                                            "我的${data.periodLabel}听歌人格：" +
                                                "${data.mainTag.name} · Flyme Music",
                                        )
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(
                                        Intent.createChooser(intent, "分享听歌人格报告"),
                                    )
                                } catch (e: Exception) {
                                    vm.toast("报告图生成失败：${e.message ?: "未知错误"}")
                                } finally {
                                    sharing = false
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
