package com.xthlove.flymemusic.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.R
import com.xthlove.flymemusic.data.CarVoiceCommand
import com.xthlove.flymemusic.data.CarVoiceParser
import com.xthlove.flymemusic.data.appLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 车载语音条：大麦克风按钮 + 文本降级入口。
 *
 * 识别链（VoiceInputController 统一）：录音首次确认门禁 →
 * RECORD_AUDIO 权限 → 离线优先（模型+引擎就绪走离线流式/
 * SenseVoice，partial 实时上状态行）→ 未就绪先弹下载引导
 * （可跳过）→ 系统语音识别兜底（本文件原实现）。
 * 任一环不通都降级到文本输入，指令解析与执行走同一条
 * execute，不假装能听。驾驶安全：按钮 76dp 高，状态一行大字。
 */
@Composable
fun CarVoiceBar(vm: AppViewModel, modifier: Modifier = Modifier) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var listening by remember { mutableStateOf(false) }
    var status by remember {
        mutableStateOf("点麦克风说「播放江南」「下一首」「暂停」")
    }
    var showTextInput by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }

    val recognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            runCatching { SpeechRecognizer.createSpeechRecognizer(context) }
                .getOrNull()
        } else {
            null
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }
        }
    }

    fun execute(raw: String) {
        val command = CarVoiceParser.parse(raw)
        status = "听到：「$raw」"
        when (command) {
            CarVoiceCommand.Next -> {
                vm.player.next(); status = "已切到下一首"
            }
            CarVoiceCommand.Previous -> {
                vm.player.previous(); status = "已切到上一首"
            }
            CarVoiceCommand.Pause -> {
                vm.player.pause(); status = "已暂停"
            }
            CarVoiceCommand.Resume -> {
                vm.player.togglePlay(); status = "继续播放"
            }
            CarVoiceCommand.Favorite -> {
                val track = vm.player.state.value.current
                if (track == null) {
                    status = "现在没有在播的歌"
                } else if (vm.store.isFavorite(track)) {
                    status = "《${track.name}》已经在收藏里了"
                } else {
                    vm.store.toggleFavorite(track)
                    status = "已收藏《${track.name}》"
                }
            }
            CarVoiceCommand.Unfavorite -> {
                val track = vm.player.state.value.current
                if (track != null && vm.store.isFavorite(track)) {
                    vm.store.toggleFavorite(track)
                    status = "已取消收藏《${track.name}》"
                } else {
                    status = "这首歌不在收藏里"
                }
            }
            CarVoiceCommand.VolumeUp -> {
                adjustVolume(context, raise = true)
                status = "音量已调大"
            }
            CarVoiceCommand.VolumeDown -> {
                adjustVolume(context, raise = false)
                status = "音量已调小"
            }
            is CarVoiceCommand.PlaySong -> {
                if (searching) {
                    status = "正在找上一首，稍等一下"
                    return
                }
                searching = true
                status = "正在找「${command.query}」…"
                scope.launch {
                    try {
                        val results = searchForVoice(vm, command.query)
                        if (results.isEmpty()) {
                            status = "没找到「${command.query}」，换个说法试试"
                        } else {
                            vm.player.playQueue(results, 0)
                            status = "正在播放《${results.first().name}》" +
                                " · ${results.first().artistText}"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = "搜索失败：${e.message ?: "网络异常"}"
                    } finally {
                        searching = false
                    }
                }
            }
            is CarVoiceCommand.Unknown -> {
                status = "没听懂「$raw」，可以说：播放+歌名 / 下一首 / 暂停 / 收藏这首"
            }
        }
    }

    // 离线优先控制器：final 走同一 execute，partial 实时上状态行；
    // 系统兜底用本文件原 startListening（权限已由控制器门禁链保证）
    var startListeningRef: () -> Unit = {}
    val voice = rememberVoiceInput(
        vm = vm,
        onPartial = { text -> status = "听到：「$text」…" },
        onFinal = { text -> execute(text) },
        onError = { message -> status = message },
        onListeningChange = { active ->
            listening = active
            if (active) status = "正在听…说完自动识别"
        },
        systemFallback = { startListeningRef() },
        systemStop = {
            runCatching { recognizer?.stopListening() }
            listening = false
        },
    )
    voice.Dialogs(vm)

    fun startListening() {

        val rec = recognizer
        if (rec == null) {
            status = "这台手机没有可用的语音识别服务，改用打字"
            showTextInput = true
            voice.notifyEnded()
            return
        }
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                listening = true
                status = "正在听…说完自动识别"
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { listening = false }
            override fun onError(error: Int) {
                listening = false
                voice.notifyEnded()
                status = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH ->
                        "没听清，靠近一点再点麦克风说一次，或点键盘打字"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                        "没听到说话声，点麦克风后直接说"
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "语音识别需要联网，检查网络或点键盘打字"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        "没有麦克风权限，已切换到打字输入"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                        "语音识别正忙，稍等一下再试"
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                        "系统缺少当前语言的识别包，已切换到打字输入"
                    else -> "语音识别失败，可点键盘打字"
                }
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                ) {
                    showTextInput = true
                }
            }

            override fun onResults(results: Bundle?) {
                listening = false
                voice.notifyEnded()
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty().trim()
                if (text.isNotBlank()) execute(text)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                if (text.isNotBlank()) status = "听到：「$text」…"
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE,
                vm.store.appLanguage.locale.toLanguageTag(),
            )
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        runCatching { rec.startListening(intent) }
            .onFailure {
                listening = false
                voice.notifyEnded()
                status = "语音识别启动失败，已切换到打字输入"
                showTextInput = true
            }
    }
    startListeningRef = { startListening() }

    Column(modifier) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                Modifier.weight(1f).height(76.dp)
                    .clip(RoundedCornerShape(FlymeTokens.radiusCard))
                    .background(if (listening) c.warn else c.ink)
                    .flymeClickable(
                        if (listening) "停止聆听" else "语音点歌",
                    ) { voice.toggle() },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.Mic, null,
                    tint = if (c.dark && !listening) {
                        Color(0xFF111114)
                    } else {
                        Color.White
                    },
                    modifier = Modifier.size(34.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    if (listening) {
                        stringResource(R.string.car_listening)
                    } else {
                        stringResource(R.string.car_voice)
                    },
                    style = FlymeType.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (c.dark && !listening) {
                        Color(0xFF111114)
                    } else {
                        Color.White
                    },
                )
            }
            Box(
                Modifier.size(width = 76.dp, height = 76.dp)
                    .clip(RoundedCornerShape(FlymeTokens.radiusCard))
                    .background(c.inset)
                    .flymeClickable("打字输入指令（语音不可用时）") {
                        showTextInput = true
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Keyboard, null, tint = c.ink,
                    modifier = Modifier.size(32.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            status,
            style = FlymeType.bodyLarge, color = c.ink2,
            textAlign = TextAlign.Center, maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (showTextInput) {
        var input by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showTextInput = false },
            title = { Text("打字点歌 / 控制") },
            text = {
                Column {
                    Text(
                        "和语音同一套指令：播放+歌名、下一首、上一首、" +
                            "暂停、继续播放、收藏这首、大声点。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(12.dp))
                    FlymeTextField(
                        value = input,
                        onValueChange = { input = it },
                        placeholder = "例如：播放周杰伦的晴天",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("下一首", "暂停", "收藏这首").forEach { word ->
                            Box(
                                Modifier.clip(
                                    RoundedCornerShape(FlymeTokens.radiusChip),
                                ).background(c.inset)
                                    .flymeClickable(word) {
                                        showTextInput = false
                                        execute(word)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                            ) {
                                Text(
                                    word, style = FlymeType.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = c.ink,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val text = input.trim()
                    showTextInput = false
                    if (text.isNotBlank()) execute(text)
                }) { Text("执行", color = c.ink) }
            },
            dismissButton = {
                TextButton(onClick = { showTextInput = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

private fun adjustVolume(context: Context, raise: Boolean) {
    val audio = context.getSystemService(Context.AUDIO_SERVICE)
        as? AudioManager ?: return
    audio.adjustStreamVolume(
        AudioManager.STREAM_MUSIC,
        if (raise) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
        AudioManager.FLAG_SHOW_UI,
    )
}

/**
 * 语音点歌搜索：按网易云→QQ→Joox 顺序试已开启音源，
 * 第一个有结果的整表入队播首首（后面自动续播同搜索结果）。
 */
private suspend fun searchForVoice(
    vm: AppViewModel,
    query: String,
): List<com.xthlove.flymemusic.data.Track> {
    var lastError: Exception? = null
    for (source in listOf("netease", "qq", "joox")) {
        if (!vm.store.isSourceEnabled(source)) continue
        try {
            val results = vm.gd.search(source, query, 1, 20)
            if (results.isNotEmpty()) return results
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = e
        }
    }
    if (lastError != null) throw lastError
    return emptyList()
}
