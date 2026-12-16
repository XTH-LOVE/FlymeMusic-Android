package com.xthlove.flymemusic.ui

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.headphoneSpeakerContinue
import com.xthlove.flymemusic.data.headphoneSpeakerVolumeGuard
import com.xthlove.flymemusic.data.silenceSkipEnabled
import com.xthlove.flymemusic.data.silenceSkipGap
import com.xthlove.flymemusic.data.silenceSkipGapSec
import com.xthlove.flymemusic.data.silenceSkipIntro
import com.xthlove.flymemusic.data.silenceSkipIntroSec
import com.xthlove.flymemusic.player.PlaybackService
import com.xthlove.flymemusic.player.SilenceSkipEngine
import kotlinx.coroutines.delay

/**
 * 23 静音段/长前奏跳过 + 24 耳机摘下外放续播的设置页。
 * 两个功能默认都关；开关写入 Store 并同步 PlaybackService 的
 * companion 标志（同进程即时生效，服务重启时读持久化初值）。
 */
@Composable
fun CreativePlaybackPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val lastSkip by SilenceSkipEngine.lastSkip.collectAsState()

    var silenceOn by remember(settingsVer) {
        mutableStateOf(vm.store.silenceSkipEnabled)
    }
    var introOn by remember(settingsVer) {
        mutableStateOf(vm.store.silenceSkipIntro)
    }
    var gapOn by remember(settingsVer) {
        mutableStateOf(vm.store.silenceSkipGap)
    }
    var introSec by remember(settingsVer) {
        mutableIntStateOf(vm.store.silenceSkipIntroSec)
    }
    var gapSec by remember(settingsVer) {
        mutableIntStateOf(vm.store.silenceSkipGapSec)
    }
    var speakerOn by remember(settingsVer) {
        mutableStateOf(vm.store.headphoneSpeakerContinue)
    }
    var volumeGuard by remember(settingsVer) {
        mutableStateOf(vm.store.headphoneSpeakerVolumeGuard)
    }
    var pauseOnNoisy by remember(settingsVer) {
        mutableStateOf(vm.store.pauseOnNoisy)
    }

    // 当前输出设备实况（每 2 秒刷一次，摘/戴耳机能看到变化）
    var outputLabel by remember { mutableStateOf(currentOutputLabel(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            outputLabel = currentOutputLabel(context)
            delay(2_000)
        }
    }

    // 当前曲的跳过预览：按当前阈值，这首会跳哪几段（真实歌词时间轴）
    val current = playerState.current
    val previewText = remember(current?.key, playerState.lyrics, introSec, gapSec) {
        if (current == null) "当前没有歌曲在播。"
        else if (playerState.lyrics.isEmpty()) {
            "《${current.name}》还没有歌词（或歌词加载中）：没有时间轴就不跳，纯音乐同理。"
        } else {
            val first = SilenceSkipEngine.firstVocalMs(playerState.lyrics)
            val gaps = SilenceSkipEngine.gaps(playerState.lyrics)
                .filter { it.lengthMs >= gapSec * 1_000L && it.lengthMs <= 60_000 }
            buildString {
                append("《${current.name}》首句在 ${first / 1000} 秒")
                append(
                    if (first >= introSec * 1_000L) "，达到前奏阈值会跳过；"
                    else "，前奏不跳；",
                )
                append(
                    if (gaps.isEmpty()) "没有达到阈值的长间奏。"
                    else "有 ${gaps.size} 段长间奏（" +
                        gaps.joinToString("、") { "${it.lengthMs / 1000} 秒" } +
                        "）会快进。",
                )
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "播放小机关")
            Text(
                "两个默认关闭的开关，打开前先看清它们会做什么。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )

            SectionTitle("静音段跳过")
            FlymeCard(Modifier.fillMaxWidth()) {
                SettingSwitch(
                    "自动跳过长前奏与长间奏",
                    "按歌词时间轴判定：首句太晚就跳到首句前，句间空档太长就快进到下一句前",
                    silenceOn,
                ) { on ->
                    silenceOn = on
                    vm.store.silenceSkipEnabled = on
                    vm.toast(if (on) "静音段跳过已开启" else "静音段跳过已关闭")
                }
                SettingSwitch(
                    "跳过长前奏",
                    "过滤制作名单后，第一句演唱晚于阈值才跳",
                    introOn, enabled = silenceOn,
                ) { on -> introOn = on; vm.store.silenceSkipIntro = on }
                ThresholdRow(
                    "前奏阈值", introSec, "秒", enabled = silenceOn && introOn,
                    onMinus = {
                        introSec = (introSec - 1).coerceAtLeast(8)
                        vm.store.silenceSkipIntroSec = introSec
                    },
                    onPlus = {
                        introSec = (introSec + 1).coerceAtMost(45)
                        vm.store.silenceSkipIntroSec = introSec
                    },
                )
                SettingSwitch(
                    "快进长间奏",
                    "上一句唱完到下一句之间的空档达到阈值才快进",
                    gapOn, enabled = silenceOn,
                ) { on -> gapOn = on; vm.store.silenceSkipGap = on }
                ThresholdRow(
                    "间奏阈值", gapSec, "秒", enabled = silenceOn && gapOn,
                    onMinus = {
                        gapSec = (gapSec - 1).coerceAtLeast(6)
                        vm.store.silenceSkipGapSec = gapSec
                    },
                    onPlus = {
                        gapSec = (gapSec + 1).coerceAtMost(30)
                        vm.store.silenceSkipGapSec = gapSec
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "这首会怎么跳", fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(previewText, fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2)
                    lastSkip?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "最近一次：$it",
                            fontSize = 13.sp, lineHeight = 18.sp, color = c.emerald,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "原理与边界：判定只看歌词时间轴，不分析音频波形——电平判定会被" +
                    "安静段落和混响尾巴误伤。代价是间奏里其实有乐器声也会被快进；" +
                    "无歌词、纯音乐不跳。误跳防护：手动拖动进度进前奏/间奏不会被拽走、" +
                    "每段只跳一次、首句超过 90 秒或空档超过 60 秒视为歌词时间可疑不跳、" +
                    "曲尾 10 秒不跳、AB 循环精听时不跳。",
                fontSize = 12.sp, lineHeight = 17.sp, color = c.ink3,
            )

            SectionTitle("耳机摘下外放续播")
            FlymeCard(Modifier.fillMaxWidth()) {
                SettingSwitch(
                    "摘下耳机切外放继续播",
                    "有线耳机拔出或蓝牙耳机断开时不暂停，系统把声音切回扬声器继续播",
                    speakerOn,
                ) { on ->
                    speakerOn = on
                    vm.store.headphoneSpeakerContinue = on
                    PlaybackService.continueOnSpeaker = on
                    vm.toast(
                        if (on) "已开启：摘耳机将外放续播" else "已关闭：摘耳机恢复暂停",
                    )
                }
                SettingSwitch(
                    "外放音量保护",
                    "续播瞬间媒体音量高于 60% 时先降到一半，避免耳机大音量直接外放",
                    volumeGuard, enabled = speakerOn,
                ) { on ->
                    volumeGuard = on
                    vm.store.headphoneSpeakerVolumeGuard = on
                    PlaybackService.speakerVolumeGuard = on
                }
                SettingSwitch(
                    "耳机拔出自动暂停",
                    if (speakerOn) "外放续播开启时此项不生效（续播优先）"
                    else "关闭外放续播后，摘耳机按此项决定是否暂停",
                    pauseOnNoisy, enabled = !speakerOn,
                ) { on ->
                    pauseOnNoisy = on
                    vm.player.setPauseOnNoisy(on)
                }
            }
            Spacer(Modifier.height(12.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "当前声音输出", fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        outputLabel, fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "媒体播放的路由由系统管理：耳机断开后自动回扬声器，" +
                            "本功能做的只是「不暂停」。个别机型蓝牙断开时系统可能" +
                            "先短暂静音再出声，属系统行为。",
                        fontSize = 12.sp, lineHeight = 17.sp, color = c.ink3,
                    )
                }
            }
        }
    }
}

@Composable
private fun ThresholdRow(
    title: String, value: Int, unit: String, enabled: Boolean,
    onMinus: () -> Unit, onPlus: () -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, fontSize = 16.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) c.ink else c.ink3,
            )
            Text(
                "当前 $value $unit", fontSize = 13.sp, lineHeight = 17.sp,
                color = if (enabled) c.ink2 else c.ink3,
            )
        }
        ThresholdButton("−", "${title}减少 1 $unit", enabled, onMinus)
        Spacer(Modifier.size(10.dp))
        ThresholdButton("+", "${title}增加 1 $unit", enabled, onPlus)
    }
}

@Composable
private fun ThresholdButton(
    text: String, desc: String, enabled: Boolean, onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier.size(44.dp).clip(CircleShape)
            .background(if (enabled) c.inset else c.surface)
            .flymeClickable(desc, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, fontSize = 20.sp, lineHeight = 24.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) c.ink else c.ink3,
        )
    }
}

/** 系统当前输出设备列表（真实读取 AudioManager，不猜）。 */
private fun currentOutputLabel(context: Context): String {
    return try {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val labels = devices.mapNotNull { d ->
            when (d.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET -> "有线耳机"
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "蓝牙音频"
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "扬声器"
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "听筒"
                else -> null
            }
        }.distinct()
        if (labels.isEmpty()) "未检测到输出设备"
        else "已连接：${labels.joinToString("、")}（摘下耳机后系统自动切回扬声器）"
    } catch (_: Exception) {
        "读取输出设备失败"
    }
}
