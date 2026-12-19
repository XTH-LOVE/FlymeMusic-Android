package com.xthlove.flymemusic.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.data.formatBytes
import com.xthlove.flymemusic.voice.OfflineAsrEvent
import com.xthlove.flymemusic.voice.OfflineAsrReadiness
import com.xthlove.flymemusic.voice.OfflineAsrSession
import com.xthlove.flymemusic.voice.SherpaBridge
import com.xthlove.flymemusic.voice.VoiceGuidePolicy
import com.xthlove.flymemusic.voice.VoiceModelPack
import com.xthlove.flymemusic.voice.VoiceModelState
import com.xthlove.flymemusic.voice.VoiceModelStore
import com.xthlove.flymemusic.voice.VoiceTextMatch
import com.xthlove.flymemusic.voice.setVoiceModelSha256
import com.xthlove.flymemusic.voice.setVoiceModelUrlOverride
import com.xthlove.flymemusic.voice.voiceAsrMode
import com.xthlove.flymemusic.voice.voiceGuideAutoShown
import com.xthlove.flymemusic.voice.voiceGuideNeverRemind
import com.xthlove.flymemusic.voice.voiceModelActualSha256
import com.xthlove.flymemusic.voice.voiceModelSha256
import com.xthlove.flymemusic.voice.voiceModelUrlOverride
import com.xthlove.flymemusic.voice.voicePreferOffline
import com.xthlove.flymemusic.voice.voiceTtsRate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 离线语音路由：模型管理 / 试说与挑战。
 * Screen 为 sealed interface，同包扩展（与 Batch5HubPage 同套路）。
 */
data object VoiceModels : Screen
data object VoicePlay : Screen

/**
 * 语音输入控制器：各语音入口（语音点歌/AI 语音/搜索语音/
 * 车载控制/试说）共用同一条链：
 *
 * 录音首次确认门禁 → RECORD_AUDIO 权限 → 离线优先
 * （模型+引擎就绪走 OfflineAsrSession，流式 partial 逐字回调）→
 * 未就绪先弹下载引导（讲清好处，可跳过用系统识别、
 * 可选不再提醒）→ 系统 SpeechRecognizer 兜底。
 *
 * 没下载/引擎缺失时绝不假装离线识别：引导里如实说明状态。
 * 调用方须在组合里放 [Dialogs] 渲染引导弹窗。
 * [systemFallback] 非空时系统兜底走调用方原有实现
 * （车载/AI 页的错误处理与连续模式不被改动），
 * 为空时用本控制器内置的系统识别（搜索页用）。
 */
class VoiceInputController internal constructor() {
    var listening by mutableStateOf(false)
        internal set
    var partial by mutableStateOf("")
        internal set
    var level by mutableFloatStateOf(0f)
        internal set
    /** 当前在用哪条通道（界面标注，如「离线流式识别」「系统识别」）。 */
    var engineLabel by mutableStateOf("")
        internal set
    var showGuide by mutableStateOf(false)
        internal set

    internal var toggleAction: (Boolean) -> Unit = {}
    internal var stopAction: () -> Unit = {}
    internal var endedAction: () -> Unit = {}

    /** 系统兜底识别结束时调用方回报，同步聆听状态。 */
    fun notifyEnded() = endedAction()
    internal var dialogsContent: @Composable (AppViewModel) -> Unit = {}

    /** skipGuide=true 用于连续语音自动续听，不反复弹下载引导。 */
    fun toggle(skipGuide: Boolean = false) = toggleAction(skipGuide)
    fun stop() = stopAction()
}

@Composable
fun rememberVoiceInput(
    vm: AppViewModel,
    onPartial: (String) -> Unit,
    onFinal: (String) -> Unit,
    onError: (String) -> Unit,
    onListeningChange: (Boolean) -> Unit = {},
    systemFallback: (() -> Unit)? = null,
    systemStop: (() -> Unit)? = null,
): VoiceInputController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { VoiceInputController() }
    val session = remember { OfflineAsrSession(context) }
    val models = remember { VoiceModelStore.get(context) }
    val latestPartial by rememberUpdatedState(onPartial)
    val latestFinal by rememberUpdatedState(onFinal)
    val latestError by rememberUpdatedState(onError)
    val latestListening by rememberUpdatedState(onListeningChange)
    val latestFallback by rememberUpdatedState(systemFallback)
    val latestSystemStop by rememberUpdatedState(systemStop)

    var systemRecognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var pendingStart by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun setListening(value: Boolean) {
        if (controller.listening != value) {
            controller.listening = value
            latestListening(value)
        }
        if (!value) controller.level = 0f
    }

    fun startOffline(kindLabel: String) {
        controller.partial = ""
        controller.engineLabel = kindLabel
        setListening(true)
        val started = session.start { event ->
            // 事件来自录音/解码线程，切回主线程再动 Compose 状态
            scope.launch(Dispatchers.Main) {
                when (event) {
                    is OfflineAsrEvent.Partial -> {
                        controller.partial = event.text
                        latestPartial(event.text)
                    }
                    is OfflineAsrEvent.Final -> {
                        controller.partial = ""
                        latestFinal(event.text)
                    }
                    is OfflineAsrEvent.Level -> controller.level = event.level
                    is OfflineAsrEvent.Error -> latestError(event.message)
                    OfflineAsrEvent.Ended -> setListening(false)
                }
            }
        }
        if (!started) setListening(false)
    }

    fun startSystem() {
        val fallback = latestFallback
        if (fallback != null) {
            controller.engineLabel = "系统识别"
            controller.partial = ""
            setListening(true)
            fallback()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            latestError("这台手机没有可用的语音识别服务，改用打字")
            return
        }
        val recognizer = systemRecognizer
            ?: SpeechRecognizer.createSpeechRecognizer(context)
                .also { systemRecognizer = it }
        controller.partial = ""
        controller.engineLabel = "系统识别"
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = setListening(true)
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                controller.level =
                    ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                setListening(false)
                latestError(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH ->
                            "没听清，靠近一点再点麦克风说一次"
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                            "没听到说话声，点麦克风后直接说"
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                            "系统识别需要联网；下载离线模型后不用联网也能说"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                            "没有麦克风权限，已切换到打字输入"
                        else -> "语音识别失败，可点键盘打字"
                    },
                )
            }
            override fun onResults(results: Bundle?) {
                setListening(false)
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty().trim()
                controller.partial = ""
                if (text.isNotBlank()) latestFinal(text)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                if (text.isNotBlank()) {
                    controller.partial = text
                    latestPartial(text)
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = android.content.Intent(
            RecognizerIntent.ACTION_RECOGNIZE_SPEECH,
        ).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        runCatching { recognizer.startListening(intent) }
            .onFailure {
                setListening(false)
                latestError("语音识别启动失败，可点键盘打字")
            }
    }

    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val action = pendingStart
        pendingStart = null
        if (granted) {
            action?.invoke()
        } else {
            latestError("没有麦克风权限，已切换到打字输入")
        }
    }

    /** 门禁+权限通过后执行 start（录音权限首次确认门禁）。 */
    fun withMicPermission(start: () -> Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        scope.launch {
            if (vm.confirmSystemFirstUse(SystemGates.RECORD_AUDIO, granted)) {
                if (granted) {
                    start()
                } else {
                    pendingStart = start
                    micPermission.launch(Manifest.permission.RECORD_AUDIO)
                }
            } else {
                latestError(systemGateDeclinedText(SystemGates.RECORD_AUDIO))
            }
        }
    }

    fun requestStart(skipGuide: Boolean) {
        if (controller.listening || session.isRunning) {
            session.stop(finalize = true)
            latestSystemStop?.invoke()
            runCatching { systemRecognizer?.stopListening() }
            if (!session.isRunning) setListening(false)
            return
        }
        val preferOffline = vm.store.voicePreferOffline
        models.refresh() // 状态与磁盘对齐，别拿旧缓存判未就绪
        val readiness = session.readiness()
        when {
            preferOffline && readiness is OfflineAsrReadiness.Ready ->
                withMicPermission { startOffline(readiness.kind.label) }
            preferOffline && !skipGuide &&
                readiness is OfflineAsrReadiness.NotReady &&
                VoiceGuidePolicy.shouldShowAtVoiceEntry(
                modelReady = false,
                neverRemind = vm.store.voiceGuideNeverRemind,
            ) -> controller.showGuide = true
            else -> {
                // 落系统识别前把离线没就绪的原因说清，不静默
                if (preferOffline &&
                    readiness is OfflineAsrReadiness.NotReady
                ) {
                    latestError(readiness.reason + "，先用系统识别")
                }
                withMicPermission { startSystem() }
            }
        }
    }

    controller.toggleAction = { skipGuide -> requestStart(skipGuide) }
    controller.stopAction = {
        session.stop(finalize = false)
        latestSystemStop?.invoke()
        runCatching { systemRecognizer?.cancel() }
        setListening(false)
    }
    controller.endedAction = { setListening(false) }

    DisposableEffect(Unit) {
        onDispose {
            session.stop(finalize = false)
            runCatching { systemRecognizer?.destroy() }
        }
    }

    // 引导弹窗宿主：调用方在组合里调用 controller.Dialogs(vm)
    controller.dialogsContent = { dialogVm ->
        if (controller.showGuide) {
            VoiceGuideDialog(
                vm = dialogVm,
                onDismiss = { controller.showGuide = false },
                onUseSystem = {
                    controller.showGuide = false
                    withMicPermission { startSystem() }
                },
            )
        }
    }
    return controller
}

/** 渲染语音控制器的下载引导弹窗（各入口组合里调用一次）。 */
@Composable
fun VoiceInputController.Dialogs(vm: AppViewModel) {
    // 直接调用控制器上登记的弹窗内容。此前这里读一张从未
    // put 过的登记表，引导弹窗永远不渲染，点麦克风毫无反应。
    dialogsContent(vm)
}

/**
 * 离线语音下载引导：讲清好处（离线/快/隐私）、如实报状态
 * （模型没下/引擎未内置）、可跳过、可选不再提醒。
 */
@Composable
fun VoiceGuideDialog(
    vm: AppViewModel,
    onDismiss: () -> Unit,
    onUseSystem: (() -> Unit)? = null,
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val models = remember { VoiceModelStore.get(context) }
    val states by models.states.collectAsState()
    val engineMissing = !SherpaBridge.isAvailable()
    val streamingState = states[VoiceModelPack.ZIPFORMER_STREAM]
    var neverRemind by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(Icons.Outlined.CloudOff, null, tint = c.ink)
        },
        title = {
            Text(
                "下载离线语音，断网也能点歌",
                style = FlymeType.title, fontWeight = FontWeight.SemiBold,
                color = c.ink,
            )
        },
        text = {
            Column {
                Text(
                    "好处先说清：\n" +
                        "· 离线可用：没网、地铁、车载都能语音点歌和搜索\n" +
                        "· 更快：边说边出字，不用等云端返回\n" +
                        "· 更隐私：声音只在手机里识别，不上传\n\n" +
                        "推荐先下「流式 Zipformer」约 " +
                        "${formatBytes(VoiceModelPack.ZIPFORMER_STREAM.approxBytes)}" +
                        "（实际大小以下载页为准），下一次长期用；" +
                        "SenseVoice 约 " +
                        "${formatBytes(VoiceModelPack.SENSE_VOICE.approxBytes)}" +
                        "，整句识别更准、多语言，可后下。",
                    style = FlymeType.caption, color = c.ink2,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    when {
                        engineMissing ->
                            "如实说明：当前版本还没内置离线识别引擎" +
                                "（sherpa-onnx），模型可以先下载备着，" +
                                "引擎随后续版本打包后自动启用；" +
                                "现在语音先走系统识别。"
                        streamingState is VoiceModelState.Ready ->
                            "流式模型已就绪，点麦克风就能离线识别。"
                        streamingState is VoiceModelState.Downloading ->
                            "流式模型正在下载，下完自动启用离线识别。"
                        else -> "模型还没下载，下载前语音走系统识别（需要联网）。"
                    },
                    style = FlymeType.caption,
                    color = if (engineMissing) c.warn else c.ink2,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth()
                        .flymeClickable("不再提醒离线语音下载") {
                            neverRemind = !neverRemind
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(22.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (neverRemind) c.ink else c.inset),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (neverRemind) {
                            Text(
                                "✓", style = FlymeType.caption,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "不再提醒（设置里可恢复）",
                        style = FlymeType.bodySmall, color = c.ink,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (neverRemind) vm.store.voiceGuideNeverRemind = true
                vm.store.voiceGuideAutoShown = true
                onDismiss()
                vm.navigate(VoiceModels)
            }) {
                Text("去下载", color = c.ink, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            Row {
                if (onUseSystem != null) {
                    TextButton(onClick = {
                        if (neverRemind) {
                            vm.store.voiceGuideNeverRemind = true
                        }
                        onUseSystem()
                    }) { Text("先用系统识别", color = c.ink2) }
                }
                TextButton(onClick = {
                    if (neverRemind) vm.store.voiceGuideNeverRemind = true
                    vm.store.voiceGuideAutoShown = true
                    onDismiss()
                }) { Text("跳过", color = c.ink2) }
            }
        },
    )
}

/**
 * 首启自动引导宿主（AppRoot 同意书之后挂载）：
 * 只自动弹一次，跳过后不再自动骚扰，语音入口仍可提示。
 */
@Composable
fun VoiceGuideAutoHost(vm: AppViewModel) {
    val context = LocalContext.current
    val models = remember { VoiceModelStore.get(context) }
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(1600)
        val ready = models.anyAsrReady() && SherpaBridge.isAvailable()
        if (VoiceGuidePolicy.shouldAutoShow(
                modelReady = ready,
                neverRemind = vm.store.voiceGuideNeverRemind,
                autoShownBefore = vm.store.voiceGuideAutoShown,
            )
        ) {
            show = true
        }
    }
    if (show) {
        VoiceGuideDialog(
            vm = vm,
            onDismiss = {
                vm.store.voiceGuideAutoShown = true
                show = false
            },
        )
    }
}

/** 语音模型管理页：下载/暂停/续传/删除/校验/改源，大小与状态如实。 */
@Composable
fun VoiceModelPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val models = remember { VoiceModelStore.get(context) }
    val states by models.states.collectAsState()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    var preferOffline by remember(settingsVer) {
        mutableStateOf(vm.store.voicePreferOffline)
    }
    var asrMode by remember(settingsVer) { mutableStateOf(vm.store.voiceAsrMode) }
    var ttsRate by remember(settingsVer) {
        mutableFloatStateOf(vm.store.voiceTtsRate)
    }
    var editPack by remember { mutableStateOf<VoiceModelPack?>(null) }
    var deletePack by remember { mutableStateOf<VoiceModelPack?>(null) }

    LaunchedEffect(Unit) { models.refresh() }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "离线语音模型")
            Text(
                "模型按需下载、不进安装包；下好后断网也能语音点歌、" +
                    "搜索和 AI 对话，声音不出手机。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(14.dp))

            // 引擎状态卡（缺失如实说，不假装可用）
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.RecordVoiceOver, null,
                            tint = c.ink, modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "识别引擎（sherpa-onnx）",
                            style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        when (val a = SherpaBridge.availability()) {
                            SherpaBridge.Availability.Available ->
                                "已内置（arm64），模型下好即可离线识别。"
                            is SherpaBridge.Availability.Unavailable ->
                                a.reason + "。模型可先下载备着，" +
                                    "引擎打包进后续版本后自动启用。"
                        },
                        style = FlymeType.caption,
                        color = if (SherpaBridge.isAvailable()) {
                            c.ink2
                        } else {
                            c.warn
                        },
                    )
                }
            }
            Spacer(Modifier.height(14.dp))

            FlymeCard(Modifier.fillMaxWidth()) {
                SettingSwitch(
                    title = "优先离线识别",
                    desc = "模型就绪时先用离线；关掉则走系统识别",
                    initial = preferOffline,
                ) { on ->
                    preferOffline = on
                    vm.store.voicePreferOffline = on
                }
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .height(0.5.dp).background(c.hairline),
                )
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        "识别模式", style = FlymeType.cardTitle, color = c.ink,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            "auto" to "自动（流式优先）",
                            "streaming" to "流式出字",
                            "sensevoice" to "SenseVoice",
                        ).forEach { (value, label) ->
                            val active = asrMode == value
                            Box(
                                Modifier.clip(
                                    RoundedCornerShape(FlymeTokens.radiusChip),
                                ).background(if (active) c.ink else c.inset)
                                    .flymeClickable("识别模式 $label") {
                                        asrMode = value
                                        vm.store.voiceAsrMode = value
                                    }
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                            ) {
                                Text(
                                    label, style = FlymeType.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (active) Color.White else c.ink,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "流式边说边出字，点歌搜索最跟手；" +
                            "SenseVoice 整句更准、支持粤语日韩英。",
                        style = FlymeType.micro, color = c.ink3,
                    )
                }
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .height(0.5.dp).background(c.hairline),
                )
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "AI 朗读语速", style = FlymeType.cardTitle,
                            color = c.ink, modifier = Modifier.weight(1f),
                        )
                        Text(
                            "%.1f×".format(ttsRate),
                            style = FlymeType.bodySmall, color = c.ink2,
                        )
                    }
                    Slider(
                        value = ttsRate,
                        onValueChange = { ttsRate = it },
                        onValueChangeFinished = {
                            vm.store.voiceTtsRate = ttsRate
                        },
                        valueRange = 0.6f..1.6f,
                        steps = 9,
                        modifier = Modifier.a11ySlider(
                            "AI 朗读语速", "%.1f 倍".format(ttsRate),
                        ),
                    )
                    Text(
                        "朗读走系统语音引擎逐句播报；点麦克风或发新消息会立刻打断。",
                        style = FlymeType.micro, color = c.ink3,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))

            VoiceModelPack.entries.forEach { pack ->
                VoicePackCard(
                    vm = vm,
                    pack = pack,
                    state = states[pack] ?: VoiceModelState.NotDownloaded(),
                    onDownload = { models.startDownload(pack) },
                    onPause = { models.pauseDownload(pack) },
                    onDelete = { deletePack = pack },
                    onEditSource = { editPack = pack },
                    onVerify = {
                        scope.launch {
                            vm.toast(models.verifyInstalled(pack))
                        }
                    },
                )
                Spacer(Modifier.height(12.dp))
            }

            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.SportsEsports, "试说与说歌名挑战",
                    "真实识别驱动：边说边出字、说对歌名直接播放",
                ) { vm.navigate(VoicePlay) }
                EntryRow(
                    Icons.Outlined.Refresh, "恢复下载引导提醒",
                    if (vm.store.voiceGuideNeverRemind) {
                        "当前已选不再提醒，点这里恢复"
                    } else {
                        "引导提醒开着，语音入口未就绪时会提示下载"
                    },
                ) {
                    vm.store.voiceGuideNeverRemind = false
                    vm.store.voiceGuideAutoShown = false
                    vm.toast("已恢复离线语音下载引导")
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "下载源默认是 sherpa-onnx 官方发布地址；" +
                    "官方未提供可核实的 SHA-256，内置不写死校验值，" +
                    "可在每个模型「下载源与校验」里填入核实过的值强制校验，" +
                    "下载后也会算出实际值供核对。大小为约数，" +
                    "真实大小以下载进度与落盘占用为准。",
                style = FlymeType.micro, color = c.ink3,
            )
        }
    }

    editPack?.let { pack ->
        VoiceSourceEditDialog(
            vm = vm,
            pack = pack,
            onDismiss = { editPack = null },
        )
    }
    deletePack?.let { pack ->
        AlertDialog(
            onDismissRequest = { deletePack = null },
            title = { Text("删除「${pack.title}」？") },
            text = {
                Text(
                    "模型文件和下载断点都会删掉，之后语音走系统识别，" +
                        "想用离线再重新下载。",
                    style = FlymeType.caption, color = c.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    models.delete(pack)
                    deletePack = null
                    vm.toast("已删除${pack.title}")
                }) { Text("删除", color = c.warn) }
            },
            dismissButton = {
                TextButton(onClick = { deletePack = null }) {
                    Text("取消", color = c.ink2)
                }
            },
        )
    }
}

@Composable
private fun VoicePackCard(
    vm: AppViewModel,
    pack: VoiceModelPack,
    state: VoiceModelState,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onDelete: () -> Unit,
    onEditSource: () -> Unit,
    onVerify: () -> Unit,
) {
    val c = LocalFlyme.current
    val actualSha = vm.store.voiceModelActualSha256(pack.id)
    FlymeCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        pack.title, style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        pack.desc, style = FlymeType.caption, color = c.ink2,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                VoiceStateBadge(state)
            }
            Spacer(Modifier.height(10.dp))
            when (state) {
                is VoiceModelState.NotDownloaded -> {
                    Text(
                        if (state.partialBytes > 0) {
                            "已下 ${formatBytes(state.partialBytes)}，" +
                                "可断点续传 · 包约 " +
                                formatBytes(pack.approxBytes)
                        } else {
                            "未下载 · 包约 ${formatBytes(pack.approxBytes)}" +
                                "（实际以下载为准）"
                        },
                        style = FlymeType.bodySmall, color = c.ink2,
                    )
                }
                is VoiceModelState.Downloading -> {
                    val fraction = if (state.totalBytes > 0) {
                        (state.downloadedBytes.toFloat() / state.totalBytes)
                            .coerceIn(0f, 1f)
                    } else {
                        -1f
                    }
                    if (fraction >= 0f) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth().height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = c.ink,
                            trackColor = c.inset,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "下载中 ${formatBytes(state.downloadedBytes)} / " +
                                "${formatBytes(state.totalBytes)}" +
                                "（${(fraction * 100).toInt()}%）" +
                                if (state.source.isNotBlank()) {
                                    " · ${state.source}"
                                } else {
                                    ""
                                },
                            style = FlymeType.bodySmall, color = c.ink2,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = c.ink,
                            trackColor = c.inset,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "下载中，已下 ${formatBytes(state.downloadedBytes)}" +
                                "（服务器未给总大小）" +
                                if (state.source.isNotBlank()) {
                                    " · ${state.source}"
                                } else {
                                    ""
                                },
                            style = FlymeType.bodySmall, color = c.ink2,
                        )
                    }
                }
                is VoiceModelState.Verifying -> {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = c.ink,
                        trackColor = c.inset,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        state.stage, style = FlymeType.bodySmall, color = c.ink2,
                    )
                }
                is VoiceModelState.Ready -> {
                    Text(
                        "已就绪 · 占用 ${formatBytes(state.sizeOnDisk)}" +
                            if (actualSha.isNotBlank()) {
                                "\n实际 SHA-256：${actualSha.take(16)}…"
                            } else {
                                ""
                            },
                        style = FlymeType.bodySmall, color = c.ink2,
                    )
                }
                is VoiceModelState.Failed -> {
                    Text(
                        state.message +
                            if (state.partialBytes > 0) {
                                "（断点 ${formatBytes(state.partialBytes)} 已保留）"
                            } else {
                                ""
                            },
                        style = FlymeType.bodySmall, color = c.warn,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state) {
                    is VoiceModelState.Downloading,
                    is VoiceModelState.Verifying -> {
                        VoiceActionChip(
                            Icons.Outlined.PauseCircleOutline, "暂停", primary = false,
                        ) { onPause() }
                    }
                    is VoiceModelState.Ready -> {
                        VoiceActionChip(
                            Icons.Outlined.VerifiedUser, "校验", primary = false,
                        ) { onVerify() }
                        VoiceActionChip(
                            Icons.Outlined.DeleteOutline, "删除", primary = false,
                        ) { onDelete() }
                    }
                    is VoiceModelState.Failed -> {
                        VoiceActionChip(
                            Icons.Outlined.Refresh, "重试下载", primary = true,
                        ) { onDownload() }
                        if (state.partialBytes > 0) {
                            VoiceActionChip(
                                Icons.Outlined.DeleteOutline, "删断点",
                                primary = false,
                            ) { onDelete() }
                        }
                    }
                    is VoiceModelState.NotDownloaded -> {
                        VoiceActionChip(
                            Icons.Outlined.Download,
                            if (state.partialBytes > 0) "继续下载" else "下载",
                            primary = true,
                        ) { onDownload() }
                        if (state.partialBytes > 0) {
                            VoiceActionChip(
                                Icons.Outlined.DeleteOutline, "删断点",
                                primary = false,
                            ) { onDelete() }
                        }
                    }
                }
                VoiceActionChip(
                    Icons.Outlined.Refresh, "下载源与校验", primary = false,
                ) { onEditSource() }
            }
        }
    }
}

@Composable
private fun VoiceStateBadge(state: VoiceModelState) {
    val c = LocalFlyme.current
    val (label, bg, fg) = when (state) {
        is VoiceModelState.Ready -> Triple("已就绪", c.emerald, Color.White)
        is VoiceModelState.Downloading -> Triple("下载中", c.ink, Color.White)
        is VoiceModelState.Verifying -> Triple("校验中", c.ink, Color.White)
        is VoiceModelState.Failed -> Triple("失败", c.warn, Color.White)
        is VoiceModelState.NotDownloaded ->
            if (state.partialBytes > 0) {
                Triple("可续传", c.inset, c.ink)
            } else {
                Triple("未下载", c.inset, c.ink2)
            }
    }
    Box(
        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            label, style = FlymeType.micro, fontWeight = FontWeight.SemiBold,
            color = fg,
        )
    }
}

@Composable
private fun VoiceActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(if (primary) c.ink else c.inset)
            .flymeClickable(label, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon, null,
            tint = if (primary) Color.White else c.ink,
            modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            label, style = FlymeType.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = if (primary) Color.White else c.ink,
        )
    }
}

/** 下载源/SHA 配置：留空=官方地址/不强制校验；填了就按填的来。 */
@Composable
private fun VoiceSourceEditDialog(
    vm: AppViewModel,
    pack: VoiceModelPack,
    onDismiss: () -> Unit,
) {
    val c = LocalFlyme.current
    var url by remember {
        mutableStateOf(vm.store.voiceModelUrlOverride(pack.id))
    }
    var sha by remember { mutableStateOf(vm.store.voiceModelSha256(pack.id)) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${pack.title} · 下载源与校验") },
        text = {
            Column {
                Text(
                    "默认官方地址：\n${pack.defaultUrl}",
                    style = FlymeType.micro, color = c.ink3,
                )
                Spacer(Modifier.height(10.dp))
                FlymeTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = "自定义下载地址（留空用官方）",
                    placeholder = "https://…",
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                FlymeTextField(
                    value = sha,
                    onValueChange = { sha = it },
                    label = "期望 SHA-256（留空不强制校验）",
                    placeholder = "64 位十六进制",
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "官方未提供可核实的校验值，内置不写死；" +
                        "填入后下载完成强制比对，不符删包判失败。" +
                        "明文 http 公网地址会被拒绝（防模型被换）。",
                    style = FlymeType.micro, color = c.ink3,
                )
                error?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, style = FlymeType.caption, color = c.warn)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val trimmedUrl = url.trim()
                val trimmedSha = sha.trim()
                when {
                    trimmedUrl.isNotEmpty() &&
                        !trimmedUrl.startsWith("https://", true) &&
                        !trimmedUrl.startsWith("http://", true) ->
                        error = "下载地址要以 https:// 开头"
                    trimmedSha.isNotEmpty() &&
                        !VoiceModelStore.isValidSha256(trimmedSha) ->
                        error = "SHA-256 应为 64 位十六进制"
                    else -> {
                        vm.store.setVoiceModelUrlOverride(pack.id, trimmedUrl)
                        vm.store.setVoiceModelSha256(pack.id, trimmedSha)
                        vm.toast("已保存${pack.title}的下载源与校验设置")
                        onDismiss()
                    }
                }
            }) {
                Text("保存", color = c.ink, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = c.ink2)
            }
        },
    )
}

/**
 * 试说演示 + 说歌名挑战：全部由真实识别结果驱动。
 * 离线就绪时是离线识别秀（流式逐字上屏+电平动画+耗时统计）；
 * 未就绪时先引导下载，也可先用系统识别体验，不假装离线。
 */
@Composable
fun VoicePlayPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val scope = rememberCoroutineScope()
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()

    var mode by remember { mutableStateOf("demo") } // demo / challenge
    var heard by remember { mutableStateOf("") }
    var finalText by remember { mutableStateOf("") }
    var status by remember {
        mutableStateOf("点大麦克风，随便说一句话试试")
    }
    var levelHistory by remember { mutableStateOf(listOf<Float>()) }
    var startedAt by remember { mutableStateOf(0L) }
    var firstPartialMs by remember { mutableStateOf<Long?>(null) }
    var finalMs by remember { mutableStateOf<Long?>(null) }
    var score by remember { mutableStateOf<Float?>(null) }
    var playing by remember { mutableStateOf(false) }

    val presetTargets = listOf(
        "晴天", "江南", "夜曲", "稻香", "起风了", "光年之外", "告白气球", "七里香",
    )
    val targetPool = remember(favorites, recents) {
        (favorites.map { it.name } + recents.map { it.name })
            .distinct().filter { it.length in 2..12 }
            .ifEmpty { presetTargets }
    }
    var target by remember { mutableStateOf(presetTargets.first()) }
    LaunchedEffect(targetPool) {
        if (target !in targetPool) target = targetPool.first()
    }

    val voice = rememberVoiceInput(
        vm = vm,
        onPartial = { text ->
            heard = text
            if (firstPartialMs == null && startedAt > 0) {
                firstPartialMs = System.currentTimeMillis() - startedAt
            }
        },
        onFinal = { text ->
            finalText = text
            heard = text
            if (startedAt > 0) {
                finalMs = System.currentTimeMillis() - startedAt
            }
            if (mode == "challenge") {
                val s = VoiceTextMatch.similarity(text, target)
                score = s
                status = when {
                    s >= 0.85f -> "说对了！「$text」就是《$target》，点播放听这首"
                    s >= 0.55f -> "很接近了，你说的是「$text」，目标是《$target》"
                    else -> "你说的是「$text」，目标是《$target》，再试一次"
                }
            } else {
                status = "识别完成：「$text」"
            }
        },
        onError = { message -> status = message },
        onListeningChange = { listening ->
            if (listening) {
                startedAt = System.currentTimeMillis()
                firstPartialMs = null
                finalMs = null
                heard = ""
                finalText = ""
                if (mode == "challenge") score = null
                status = if (mode == "challenge") {
                    "正在听…请说出《$target》"
                } else {
                    "正在听…说话时文字会实时出现"
                }
            }
        },
    )
    voice.Dialogs(vm)

    LaunchedEffect(voice.level, voice.listening) {
        if (voice.listening) {
            levelHistory = (levelHistory + voice.level).takeLast(28)
        }
    }

    val pulse = rememberInfiniteTransition(label = "voicePulse")
    val pulseScale by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            tween(650), RepeatMode.Reverse,
        ),
        label = "voicePulseScale",
    )
    val cursorAlpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.15f,
        animationSpec = infiniteRepeatable(
            tween(500), RepeatMode.Reverse,
        ),
        label = "voiceCursor",
    )

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "试说与挑战")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("demo" to "试说演示", "challenge" to "说歌名挑战")
                    .forEach { (value, label) ->
                        val active = mode == value
                        Box(
                            Modifier.clip(
                                RoundedCornerShape(FlymeTokens.radiusChip),
                            ).background(if (active) c.ink else c.inset)
                                .flymeClickable(label) {
                                    mode = value
                                    score = null
                                    status = if (value == "challenge") {
                                        "点麦克风，说出下面的歌名"
                                    } else {
                                        "点大麦克风，随便说一句话试试"
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Text(
                                label, style = FlymeType.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) Color.White else c.ink,
                            )
                        }
                    }
            }
            Spacer(Modifier.height(16.dp))

            if (mode == "challenge") {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            "请说出这首歌名", style = FlymeType.caption,
                            color = c.ink2,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "《$target》", style = FlymeType.headline,
                            fontWeight = FontWeight.Bold, color = c.ink,
                            textAlign = TextAlign.Center,
                        )
                        score?.let { s ->
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "匹配度 ${(s * 100).toInt()}%" +
                                    if (s >= 0.85f) " · 挑战成功" else "",
                                style = FlymeType.body,
                                fontWeight = FontWeight.SemiBold,
                                color = if (s >= 0.85f) c.emerald else c.warn,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            VoiceActionChip(
                                Icons.Outlined.Refresh, "换一首", primary = false,
                            ) {
                                target = targetPool
                                    .filter { it != target }
                                    .randomOrNull() ?: target
                                score = null
                                heard = ""
                                finalText = ""
                                status = "点麦克风，说出《$target》"
                            }
                            if ((score ?: 0f) >= 0.85f) {
                                VoiceActionChip(
                                    Icons.Outlined.PlayArrow,
                                    if (playing) "正在找歌…" else "播放这首",
                                    primary = true,
                                ) {
                                    if (!playing) {
                                        playing = true
                                        scope.launch {
                                            try {
                                                val results = withContext(
                                                    Dispatchers.IO,
                                                ) {
                                                    vm.gd.search(
                                                        "netease", target, 1, 10,
                                                    )
                                                }
                                                if (results.isEmpty()) {
                                                    status =
                                                        "没找到《$target》，换一首试试"
                                                } else {
                                                    vm.player.playQueue(results, 0)
                                                    status =
                                                        "正在播放《${results.first().name}》"
                                                }
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                status =
                                                    "搜索失败：${e.message ?: "网络异常"}"
                                            } finally {
                                                playing = false
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }

            // 实时出字舞台
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // 真实电平条（麦克风 RMS 驱动）
                    Row(
                        Modifier.height(44.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val bars = if (levelHistory.isEmpty()) {
                            List(28) { 0.04f }
                        } else {
                            levelHistory
                        }
                        bars.forEach { level ->
                            Box(
                                Modifier.width(4.dp)
                                    .height((6 + level * 38).dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(
                                        if (voice.listening) c.ink else c.inset,
                                    ),
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier.size(92.dp)
                            .scale(if (voice.listening) pulseScale else 1f)
                            .clip(CircleShape)
                            .background(if (voice.listening) c.warn else c.ink)
                            .flymeClickable(
                                if (voice.listening) "停止聆听" else "开始说话",
                            ) { voice.toggle() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (voice.listening) {
                                Icons.Outlined.StopCircle
                            } else {
                                Icons.Outlined.Mic
                            },
                            null, tint = Color.White,
                            modifier = Modifier.size(42.dp),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    if (heard.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                heard, style = FlymeType.titleLarge,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                textAlign = TextAlign.Center,
                            )
                            if (voice.listening) {
                                Text(
                                    "▍", style = FlymeType.titleLarge,
                                    color = c.ink,
                                    modifier = Modifier.alpha(cursorAlpha),
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(
                        status, style = FlymeType.body, color = c.ink2,
                        textAlign = TextAlign.Center,
                    )
                    val stats = buildList {
                        if (voice.engineLabel.isNotBlank()) {
                            add("通道：${voice.engineLabel}")
                        }
                        firstPartialMs?.let { add("首字 ${it}ms") }
                        finalMs?.let { add("整句 ${it}ms") }
                        if (finalText.isNotBlank()) {
                            add("${finalText.length} 字")
                        }
                    }
                    if (stats.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stats.joinToString(" · "),
                            style = FlymeType.micro, color = c.ink3,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.Download, "离线语音模型",
                    "下载后断网也能识别，边说边出字",
                ) { vm.navigate(VoiceModels) }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "演示与挑战都用真实识别结果计分和出字；" +
                    "离线模型未就绪时会先引导下载，也可先用系统识别体验。",
                style = FlymeType.micro, color = c.ink3,
            )
        }
    }
}
