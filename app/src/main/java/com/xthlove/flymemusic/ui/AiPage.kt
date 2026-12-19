package com.xthlove.flymemusic.ui

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.xthlove.flymemusic.ai.AiBaseUrl
import com.xthlove.flymemusic.ai.AiClient
import com.xthlove.flymemusic.ai.AiModelConfig
import com.xthlove.flymemusic.ai.AiMsg
import com.xthlove.flymemusic.ai.AiPlaylistPreview
import com.xthlove.flymemusic.ai.AiTextCleaner
import com.xthlove.flymemusic.ai.AiTts
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Flyme Music AI 助手页：与发现/曲库/统计/我的同一套 Apple 启发设计语言
 * （空气底、近白内容卡 26dp、墨色主色、玻璃只留控件层、大留白）。
 * 助手回复不用客服气泡，像备忘录/Apple Music 一样直接排版在空气底上；
 * 用户消息为墨色胶囊。模型切换与配置均为底部表单，填 Key 后自动拉取上游模型。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val engine = vm.ai
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val conversation by engine.conversation.collectAsState()
    val version by engine.version.collectAsState()
    val busy by engine.busy.collectAsState()
    val motion = rememberFlymeMotionEnabled()
    val connState by engine.connState.collectAsState()
    val configs by engine.aiStore.configs.collectAsState()
    val activeId by engine.aiStore.activeId.collectAsState()
    val activeCfg = configs.firstOrNull { it.id == activeId } ?: configs.first()
    val favorites by vm.store.favorites.collectAsState()
    val playerState by vm.player.state.collectAsState()

    // 输入草稿按对话持久化：进页恢复当前对话草稿，切对话先存旧
    // 再载新，绝不串话；发送成功后清空对应草稿（见 sendCurrent）。
    val conversationId = conversation?.id
    var input by remember {
        mutableStateOf(engine.aiStore.draftFor(conversationId))
    }
    var inputConversationId by remember { mutableStateOf(conversationId) }
    val queuedText by engine.queuedText.collectAsState()
    var showModels by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showMemory by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    // 语音：自动发送 / 回复朗读 / 连续对话（偏好持久化在 AiStore）
    var voiceAutoSend by remember { mutableStateOf(engine.aiStore.voiceAutoSend) }
    var ttsOn by remember { mutableStateOf(engine.aiStore.ttsEnabled) }
    var continuous by remember { mutableStateOf(engine.aiStore.continuousVoice) }
    val tts = remember { AiTts(context) }
    val ttsSpeaking by tts.speaking.collectAsState()
    var lastSpokenId by remember { mutableStateOf<String?>(null) }
    var voiceErrorStreak by remember { mutableIntStateOf(0) }
    // 语音开始前输入框里已打的文字：partial 只往后接，绝不冲掉
    var voiceBaseInput by remember { mutableStateOf("") }
    // 本页是否压低过音乐音量（只恢复自己压的，不抢陪听串场的 duck）
    var duckedByVoice by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            tts.shutdown()
            if (duckedByVoice) vm.player.setDuckFactor(1f)
        }
    }
    // 聆听/朗读时把音乐压到 22%，说完恢复——不暂停、不动队列
    LaunchedEffect(listening, ttsSpeaking) {
        if (listening || ttsSpeaking) {
            duckedByVoice = true
            vm.player.setDuckFactor(0.22f)
        } else if (duckedByVoice) {
            duckedByVoice = false
            vm.player.setDuckFactor(1f)
        }
    }
    var pendingImage by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val messages = remember(version, conversation) { conversation?.messages?.toList() ?: emptyList() }

    // 草稿落盘：输入停顿 600ms 后保存（切对话/离页时另有即时保存）
    LaunchedEffect(input, inputConversationId) {
        delay(600)
        engine.aiStore.saveDraft(inputConversationId, input)
    }
    // 切对话：先把当前输入存回它所属的对话，再载入新对话草稿
    LaunchedEffect(conversationId) {
        if (inputConversationId != conversationId) {
            engine.aiStore.saveDraft(inputConversationId, input)
            input = engine.aiStore.draftFor(conversationId)
            inputConversationId = conversationId
            pendingImage = null
        }
    }
    // 离页即时保存草稿（防抖还没到点就退出也不丢）
    val latestInput by rememberUpdatedState(input)
    val latestInputConversationId by rememberUpdatedState(inputConversationId)
    DisposableEffect(Unit) {
        onDispose {
            engine.aiStore.saveDraft(
                latestInputConversationId, latestInput,
            )
        }
    }

    // ---- 流式跟随滚动：仅在底部附近跟随，上滑看历史不抢滚 ----
    // stickToBottom=是否粘在底部跟随；用户上滑离开底部即脱离，
    // 滑回底部附近或点「回到底部」胶囊重新粘住。
    var stickToBottom by remember { mutableStateOf(true) }
    // 程序触发的滚动（跟随/回到底部/切对话定位）不算用户上滑
    var programmaticScroll by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val nearBottom by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()
            if (lastVisible == null || info.totalItemsCount == 0) {
                true
            } else {
                val thresholdPx = with(density) { 180.dp.roundToPx() }
                lastVisible.index == info.totalItemsCount - 1 &&
                    lastVisible.offset + lastVisible.size -
                    info.viewportEndOffset <= thresholdPx
            }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to nearBottom }
            .collect { (scrolling, near) ->
                if (programmaticScroll) return@collect
                if (near) stickToBottom = true
                else if (scrolling) stickToBottom = false
            }
    }
    // 切对话/进页：直接定位到底部并恢复跟随（看最新一条）
    LaunchedEffect(conversationId) {
        stickToBottom = true
        if (messages.isNotEmpty()) {
            programmaticScroll = true
            try {
                listState.scrollToItem(messages.lastIndex, Int.MAX_VALUE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { /* 列表未就绪时下一轮跟随补上 */ }
            finally {
                programmaticScroll = false
            }
        }
    }
    // 新消息/流式增字/卡片出现：粘底才跟随，不粘底只亮胶囊
    val lastMsg = messages.lastOrNull()
    LaunchedEffect(
        messages.size, lastMsg?.text?.length,
        lastMsg?.trackGroups?.size, lastMsg?.tracks?.size,
        lastMsg?.toolStatus,
    ) {
        if (stickToBottom && messages.isNotEmpty()) {
            programmaticScroll = true
            try {
                listState.scrollToItem(messages.lastIndex, Int.MAX_VALUE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { /* 列表未就绪时下一轮跟随补上 */ }
            finally {
                programmaticScroll = false
            }
        }
    }

    LaunchedEffect(Unit) { engine.refreshConnState() }

    val speechRecognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            SpeechRecognizer.createSpeechRecognizer(context)
        } else null
    }
    DisposableEffect(Unit) { onDispose { speechRecognizer?.destroy() } }

    // 识别最终文本统一处理（离线/系统两条链共用）：与已打文字拼接，
    // 自动发送/连续模式直接发，忙碌排队不丢字
    fun handleVoiceFinal(text: String) {
        voiceErrorStreak = 0
        if (text.isBlank()) return
        val combined = if (voiceBaseInput.isBlank()) text
            else "$voiceBaseInput $text"
        voiceBaseInput = ""
        if (voiceAutoSend || continuous) {
            if (engine.send(combined)) {
                input = ""
                engine.aiStore.saveDraft(inputConversationId, "")
                stickToBottom = true
            } else {
                input = combined
                vm.toast("语音内容已放回输入框，稍后再点发送")
            }
        } else {
            input = combined
        }
    }

    // 离线优先控制器：模型就绪走离线（partial 逐字进输入框），
    // 未就绪先引导下载，可跳过走系统识别（startListening 原实现）
    var startSystemListen: () -> Unit = {}
    val voice = rememberVoiceInput(
        vm = vm,
        onPartial = { text ->
            input = if (voiceBaseInput.isBlank()) text
                else "$voiceBaseInput $text"
        },
        onFinal = { text -> handleVoiceFinal(text) },
        onError = { message -> vm.toast(message) },
        onListeningChange = { active ->
            listening = active
            if (active) voiceBaseInput = input.trim()
        },
        systemFallback = { startSystemListen() },
        systemStop = {
            speechRecognizer?.stopListening()
            listening = false
        },
    )
    voice.Dialogs(vm)

    fun startListening() {
        val recognizer = speechRecognizer
        if (recognizer == null) {
            vm.toast("这台手机暂时用不了语音输入")
            voice.notifyEnded()
            return
        }
        // 记下已打文字，识别结果接在后面（旧版 partial 直接覆盖输入框）
        voiceBaseInput = input.trim()
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { listening = true }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { listening = false }
            override fun onError(error: Int) {
                listening = false
                voice.notifyEnded()
                // 错误分类型说人话，并给出下一步；不再一律「没听清」
                val message = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH ->
                        "没听清你说的内容，靠近一点再试一次"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                        "没听到说话声，点麦克风后直接说就行"
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "网络不通，语音识别需要联网，检查网络后再试"
                    SpeechRecognizer.ERROR_AUDIO ->
                        "麦克风录音出问题了，检查有没有被其他应用占用"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        "没有麦克风权限，去系统设置里给 Flyme Music 打开"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                        "语音识别正忙，稍等一下再试"
                    SpeechRecognizer.ERROR_SERVER ->
                        "语音识别服务暂时不可用，过会儿再试，或先打字"
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                        "系统缺少中文语音识别语言包，可在系统设置里下载"
                    else -> "语音识别失败，先打字也可以"
                }
                // 连续模式：没听清/超时自动再听（连错 5 次停下，避免死循环耗电）
                val retryable = error == SpeechRecognizer.ERROR_NO_MATCH ||
                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (continuous && retryable && voiceErrorStreak < 5) {
                    voiceErrorStreak += 1
                    scope.launch {
                        delay(700)
                        if (continuous && !busy) startListening()
                    }
                } else {
                    if (continuous) {
                        continuous = false
                        engine.aiStore.continuousVoice = false
                    }
                    vm.toast(message)
                }
            }
            override fun onResults(results: Bundle?) {
                listening = false
                voice.notifyEnded()
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty().trim()
                handleVoiceFinal(text)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                if (text.isNotBlank()) {
                    input = if (voiceBaseInput.isBlank()) text
                        else "$voiceBaseInput $text"
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        recognizer.startListening(intent)
    }
    startSystemListen = { startListening() }

    fun requestListen(fromUser: Boolean = true) {
        // 用户开口/自动续听前先打断朗读，避免自己听自己
        tts.interrupt()
        voice.toggle(skipGuide = !fromUser)
    }

    fun scheduleContinuousListen() {
        scope.launch {
            delay(600)
            if (continuous && !busy && !listening && !ttsSpeaking) {
                        requestListen(fromUser = false)
                    }
        }
    }

    // 上次开着连续语音，进页自动续听（开关状态与实际聆听一致）
    LaunchedEffect(Unit) { if (continuous) scheduleContinuousListen() }

    // 回复完成 → 朗读（开朗读时）；连续且不开朗读 → 直接再听
    var wasBusy by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        if (wasBusy && !busy) {
            val last = messages.lastOrNull { it.role == "assistant" }
            val spoken = if (ttsOn && last != null && last.text.isNotBlank() &&
                last.id != lastSpokenId
            ) {
                lastSpokenId = last.id
                tts.speak(AiTextCleaner.cleanFinal(last.text))
            } else false
            if (ttsOn && !spoken && continuous) scheduleContinuousListen()
            if (!ttsOn && continuous) scheduleContinuousListen()
        }
        wasBusy = busy
    }
    // 朗读结束 → 连续模式自动再听
    var wasSpeaking by remember { mutableStateOf(false) }
    LaunchedEffect(ttsSpeaking) {
        if (wasSpeaking && !ttsSpeaking && continuous && !busy) {
            scheduleContinuousListen()
        }
        wasSpeaking = ttsSpeaking
    }

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                // 降采样解码走 PhotoImport：单次复制到私有目录再
                // 处理，HEIC/HEIF 兜底，失败给人话原因
                var error: String? = null
                val dataUrl = withContext(Dispatchers.IO) {
                    try {
                        val bmp = com.xthlove.flymemusic.data.PhotoImport
                            .decodeFromUri(context, uri, 1024)
                        val out = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                        bmp.recycle()
                        "data:image/jpeg;base64," +
                            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                    } catch (e: com.xthlove.flymemusic.data.PhotoImportException) {
                        error = e.message
                        null
                    } catch (e: Exception) {
                        null
                    }
                }
                if (dataUrl != null) {
                    pendingImage = dataUrl
                } else {
                    vm.toast(error ?: "图片没读出来，换一张试试")
                }
            }
        }
    }

    fun sendCurrent() {
        // 用户发新消息立刻打断朗读，不跟回复抢话
        tts.interrupt()
        val text = input
        val image = pendingImage
        if (text.isBlank() && image == null) return
        // 忙碌期发送排队一条（引擎受理才清输入/草稿）；
        // 已有一条排队时引擎拒绝并提示，输入原样保留不丢
        if (engine.send(text, image)) {
            input = ""
            pendingImage = null
            engine.aiStore.saveDraft(inputConversationId, "")
            stickToBottom = true
        }
    }

    // 大屏双栏：左对话列表 + 右聊天；手机/平板单栏（列表走历史弹层）
    TwoPaneLayout(
        list = { AiConversationPane(vm) },
        detail = {
    // 输入栏避让：键盘弹起跟随键盘上移（imePadding），无键盘时
    // 只避让迷你播放器一层（AI 页已隐藏底部标签栏，见 AppRoot）。
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    Column(
        Modifier.fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        // ---------- 顶部：返回 / 标题与模型 / 记忆 / 历史 / 新建（玻璃圆钮） ----------
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassCircleButton(Icons.Outlined.ArrowBack, "返回") { vm.back() }
            Spacer(Modifier.width(12.dp))
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(FlymeTokens.radiusCover))
                    .flymeClickable(
                        "切换模型，当前 ${activeCfg.name}", mergeDescendants = false,
                    ) { showModels = true }
                    .padding(vertical = 2.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AiGlowDot(size = 18, active = busy)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        "AI 助手", style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Icon(
                        Icons.Outlined.ExpandMore, "切换模型",
                        tint = c.ink3, modifier = Modifier.size(17.dp),
                    )
                }
                // 顶栏只留人话：模型名；连不上时说清下一步，不拼技术串
                Text(
                    if (connState.startsWith("已连接")) activeCfg.name
                    else "连接有问题，点这里看看",
                    style = FlymeType.micro,
                    color = if (connState.startsWith("已连接")) c.ink2 else c.warn,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            GlassCircleButton(Icons.Outlined.Psychology, "长期记忆") { showMemory = true }
            Spacer(Modifier.width(8.dp))
            GlassCircleButton(Icons.Outlined.History, "对话历史") { showHistory = true }
            Spacer(Modifier.width(8.dp))
            GlassCircleButton(Icons.Outlined.AddComment, "新建对话") { engine.newConversation() }
        }
        if (playerState.current != null && messages.isNotEmpty()) {
            Text(
                "正在播放《${playerState.current!!.name}》，可以直接问我这首歌",
                style = FlymeType.micro, color = c.ink3,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
            )
        }

        // ---------- 聊天区 ----------
        if (messages.isEmpty()) {
            Box(Modifier.weight(1f)) {
                AiWelcome(
                    busy = busy,
                    // 带当前播放/一起听/时段/偏好的动态建议，非写死文案
                    suggestions = remember(
                        playerState.current?.key, favorites.size,
                    ) { engine.entrySuggestions() },
                    onPick = { engine.send(it) },
                )
            }
        } else {
            Box(Modifier.weight(1f)) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    items(messages, key = { it.id }) { msg ->
                        AiMessage(
                            vm = vm, msg = msg, busy = busy,
                            isLast = msg.id == messages.lastOrNull()?.id,
                            favoriteKeys = favorites.map { it.key }.toSet(),
                        )
                    }
                }
                // 上滑看历史时流式回复不抢滚，底部浮「回到底部」胶囊；
                // 点按平滑滚回并恢复粘底跟随
                // 全限定名：避免外层 ColumnScope.AnimatedVisibility 扩展抢占
                androidx.compose.animation.AnimatedVisibility(
                    visible = !stickToBottom && !nearBottom,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp),
                    enter = fadeIn(FlymeMotion.tweenFast(motion)) +
                        slideInVertically(FlymeMotion.tweenFast(motion)) { it / 2 },
                    exit = fadeOut(FlymeMotion.tweenMicro(motion)) +
                        slideOutVertically(FlymeMotion.tweenMicro(motion)) { it / 2 },
                ) {
                    Row(
                        Modifier
                            .shadow(
                                4.dp, RoundedCornerShape(FlymeTokens.radiusChip),
                                ambientColor = Color(0x1F111114),
                                spotColor = Color(0x1F111114),
                            )
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.inkBrush())
                            .flymeClickable(
                                if (busy) "正在回复，回到底部看最新"
                                else "回到底部",
                            ) {
                                stickToBottom = true
                                scope.launch {
                                    programmaticScroll = true
                                    try {
                                        listState.animateScrollToItem(
                                            messages.lastIndex, Int.MAX_VALUE,
                                        )
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        /* 列表未就绪时下一轮跟随补上 */
                                    } finally {
                                        programmaticScroll = false
                                    }
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            Icons.Outlined.KeyboardArrowDown, null,
                            tint = c.onInk, modifier = Modifier.size(17.dp),
                        )
                        Text(
                            if (busy) "正在回复 · 回到底部" else "回到底部",
                            style = FlymeType.caption,
                            fontWeight = FontWeight.SemiBold, color = c.onInk,
                        )
                    }
                }
            }
        }

        // ---------- 底部两层之一：快捷行（一句话点歌 / 快捷指令 / 语音开关同一行横滑） ----------
        // 欢迎页已有建议卡，空对话时不再重复出快捷 chips，只留点歌与语音
        var showSceneRadio by remember { mutableStateOf(false) }
        if (showSceneRadio) {
            SceneRadioCard(vm, collapsible = false)
            Spacer(Modifier.height(8.dp))
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AiQuickChip("一句话点歌", active = showSceneRadio) {
                showSceneRadio = !showSceneRadio
            }
            if (messages.isNotEmpty()) {
                // 快捷行同样带上下文（当前歌/一起听/时段），非写死五句
                val chips = remember(playerState.current?.key) {
                    engine.entrySuggestions()
                }
                chips.forEach { prompt ->
                    // 忙碌期点快捷指令排队一条，不禁用不丢弃
                    AiQuickChip(prompt) { engine.send(prompt) }
                }
            }
            Box(
                Modifier.width(0.5.dp).height(26.dp).background(c.hairline),
            )
            AiVoiceToggle(
                Icons.Outlined.GraphicEq, "连续语音", continuous,
            ) { on ->
                continuous = on
                engine.aiStore.continuousVoice = on
                if (on) {
                    // 连续对话必然自动发送；开启即开始聆听
                    voiceAutoSend = true
                    engine.aiStore.voiceAutoSend = true
                    voiceErrorStreak = 0
                    vm.toast("连续语音已开启，说完自动发送，回复后继续听")
                    if (!busy && !listening) requestListen()
                } else {
                    voice.stop()
                    speechRecognizer?.stopListening()
                    listening = false
                    tts.stop()
                }
            }
            AiVoiceToggle(Icons.Outlined.VolumeUp, "朗读回复", ttsOn) { on ->
                ttsOn = on
                engine.aiStore.ttsEnabled = on
                if (!on) tts.stop()
                else if (!tts.ready.value) {
                    vm.toast(tts.error.value ?: "语音朗读准备中，下一条回复开始朗读")
                }
            }
            AiVoiceToggle(Icons.Outlined.Mic, "语音自动发送", voiceAutoSend) { on ->
                voiceAutoSend = on
                engine.aiStore.voiceAutoSend = on
            }
            if (ttsSpeaking) {
                AiVoiceToggle(Icons.Outlined.VolumeOff, "停止朗读", true) {
                    tts.stop()
                }
            }
            if (listening) {
                Text(
                    "正在听…说完自动发送",
                    style = FlymeType.caption, color = c.warn,
                    modifier = Modifier.padding(top = 9.dp)
                        .a11yLiveRegion("正在聆听"),
                )
            }
        }

        // ---------- 输入区：浮动玻璃胶囊 ----------
        Column(
            Modifier.padding(
                bottom = when {
                    imeVisible -> 10.dp
                    playerState.current != null -> 92.dp // 迷你播放器 66 + dock 边距
                    else -> 14.dp
                },
            ),
        ) {
            // 排队条：忙碌期排队的那条可见可取消，取消后文字放回输入框
            queuedText?.let { queued ->
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp)
                        .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                        .background(c.insetBrush())
                        .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.Schedule, null,
                        tint = c.ink2, modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        "排队中，回复完自动发送：$queued",
                        style = FlymeType.caption, color = c.ink2,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                            .a11yLiveRegion("有一条消息排队中，回复结束后自动发送"),
                    )
                    InsetIconButton(
                        icon = Icons.Outlined.Close, desc = "取消排队并放回输入框",
                        visualSize = 32, touchSize = 40, iconSize = 16,
                    ) {
                        engine.cancelQueued()?.let { text ->
                            input = if (input.isBlank()) text
                            else "$input\n$text"
                        }
                    }
                }
            }
            if (pendingImage != null) {
                Row(
                    Modifier.padding(start = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Image, null, tint = c.ink2, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("已添加图片", style = FlymeType.caption, color = c.ink2)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "移除", style = FlymeType.caption, color = c.warn,
                        modifier = Modifier.clickable { pendingImage = null },
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().glass(28).padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                if (activeCfg.vision) {
                    InsetIconButton(
                        icon = Icons.Outlined.AddPhotoAlternate, desc = "添加图片",
                        visualSize = 38, touchSize = 42, iconSize = 19,
                    ) {
                        vm.launchAfterSystemConfirm(scope, SystemGates.STORAGE_FILES) {
                            imagePicker.launch("image/*")
                        }
                    }
                }
                InsetIconButton(
                    icon = if (listening) Icons.Outlined.StopCircle else Icons.Outlined.Mic,
                    desc = if (listening) "停止语音输入" else "语音输入",
                    visualSize = 38, touchSize = 42, iconSize = 19,
                    active = listening,
                ) {
                    if (listening) {
                        voice.stop()
                        speechRecognizer?.stopListening(); listening = false
                    } else {
                        requestListen()
                    }
                }
                Box(Modifier.weight(1f).padding(vertical = 9.dp)) {
                    if (input.isEmpty()) {
                        Text(
                            if (listening) "正在听你说…" else "想听什么，或者问问这首歌…",
                            style = FlymeType.body, color = c.ink3,
                        )
                    }
                    BasicTextField(
                        value = input, onValueChange = { input = it },
                        textStyle = FlymeType.body.copy(color = c.ink),
                        cursorBrush = SolidColor(c.ink),
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth().semantics {
                            contentDescription = "输入消息"
                        },
                    )
                }
                if (busy) {
                    InkCircleButton(
                        icon = Icons.Outlined.Stop, desc = "停止生成",
                        size = 44, iconSize = 18,
                    ) { engine.stop(); tts.stop() }
                    // 忙碌期有输入时同时给排队发送钮：排一条，
                    // 当前回复结束后自动发出，不用等、也不丢字
                    if (input.isNotBlank() || pendingImage != null) {
                        Spacer(Modifier.width(6.dp))
                        InkCircleButton(
                            icon = Icons.Outlined.ArrowUpward,
                            desc = "排队发送，回复结束后自动发出",
                            size = 44, iconSize = 20,
                        ) { sendCurrent() }
                    }
                } else {
                    val canSend = input.isNotBlank() || pendingImage != null
                    if (canSend) {
                        InkCircleButton(
                            icon = Icons.Outlined.ArrowUpward, desc = "发送消息",
                            size = 44, iconSize = 20,
                        ) { sendCurrent() }
                    } else {
                        InsetIconButton(
                            icon = Icons.Outlined.ArrowUpward, desc = "发送消息（先输入内容）",
                            visualSize = 44, touchSize = 44, iconSize = 20,
                            tint = c.ink3, enabled = false,
                        ) { }
                    }
                }
            }
        }
    }

        },
    )

    if (showMemory) AiMemorySheet(vm = vm, onDismiss = { showMemory = false })
    if (showModels) AiModelSheet(vm = vm, onDismiss = { showModels = false })
    if (showHistory) {
        AiHistorySheet(
            vm = vm,
            onDismiss = { showHistory = false },
            onOpen = { id -> engine.openConversation(id); showHistory = false },
        )
    }
}

/** 克制的智能光点：极淡多色晕染，思考时缓慢呼吸，只作点缀。
 *  减少动效/退后台时静止，不跑无限呼吸。 */
@Composable
private fun AiGlowDot(size: Int, active: Boolean) {
    val breathe = if (rememberFlymeMotionEnabled() && rememberFlymeResumed()) {
        val transition = rememberInfiniteTransition(label = "glow")
        transition.animateFloat(
            initialValue = 0.75f, targetValue = 1f,
            animationSpec = FlymeMotion.breatheSpec(active),
            label = "breathe",
        ).value
    } else 0.9f
    Canvas(Modifier.size(size.dp)) {
        val center = Offset(this.size.width / 2, this.size.height / 2)
        val radius = this.size.minDimension / 2 * breathe
        drawCircle(
            brush = Brush.sweepGradient(
                colors = listOf(
                    Color(0xFF8FD0B2), Color(0xFF7FA8D9), Color(0xFFB9A7E6),
                    Color(0xFFF0A6B8), Color(0xFFF2C48D), Color(0xFF8FD0B2),
                ),
                center = center,
            ),
            radius = radius, center = center, alpha = 0.55f,
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White.copy(alpha = 0.5f), Color.White.copy(alpha = 0f)),
                center = center, radius = radius * 0.85f,
            ),
            radius = radius * 0.85f, center = center,
        )
    }
}

// ---------------- 欢迎页 ----------------

@Composable
private fun AiWelcome(
    busy: Boolean,
    suggestions: List<String>,
    onPick: (String) -> Unit,
) {
    val c = LocalFlyme.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(top = 28.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AiGlowDot(size = 26, active = busy)
            Spacer(Modifier.width(9.dp))
            Text(
                "Flyme Music AI 助手", style = FlymeType.caption,
                fontWeight = FontWeight.SemiBold, color = c.ink2,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "想听点什么？", style = FlymeType.display,
            fontWeight = FontWeight.Bold, color = c.ink,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "找歌、建歌单、聊歌词，或者按你的品味挑几首。\n直接说就行，歌曲都来自真实音源。",
            style = FlymeType.body, color = c.ink2,
        )

        Spacer(Modifier.height(28.dp))
        Text(
            "试试这样说", style = FlymeType.section,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
        Spacer(Modifier.height(12.dp))
        val icons = listOf(
            Icons.Outlined.Nightlight, Icons.Outlined.FavoriteBorder,
            Icons.Outlined.QueueMusic, Icons.Outlined.AutoAwesome,
            Icons.Outlined.GraphicEq,
        )
        val suggestionItems = suggestions.mapIndexed { i, text ->
            icons[i % icons.size] to text
        }
        FlymeCard(Modifier.fillMaxWidth()) {
            Column {
                suggestionItems.forEachIndexed { index, (icon, text) ->
                    Row(
                        Modifier.fillMaxWidth()
                            .flymeClickable(text) { onPick(text) } // 忙碌期排队发送
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(38.dp).clip(RoundedCornerShape(FlymeTokens.radiusCover))
                                .background(c.insetBrush()),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(icon, null, tint = c.ink, modifier = Modifier.size(19.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text, style = FlymeType.body, color = c.ink,
                            modifier = Modifier.weight(1f),
                        )
                        FlymeChevron()
                    }
                    if (index < suggestionItems.lastIndex) {
                        Box(
                            Modifier.fillMaxWidth().padding(start = 66.dp, end = 16.dp)
                                .height(0.5.dp).background(c.hairline),
                        )
                    }
                }
            }
        }
    }
}

// ---------------- 消息排版 ----------------

@Composable
private fun AiMessage(
    vm: AppViewModel, msg: AiMsg, busy: Boolean, isLast: Boolean,
    favoriteKeys: Set<String>,
) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    val engine = vm.ai
    val clipboard = LocalClipboardManager.current
    if (msg.role == "user") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                Modifier.widthIn(max = 300.dp)
                    .clip(RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp))
                    .background(c.selectedBrush(tint))
                    .padding(horizontal = 16.dp, vertical = 11.dp),
            ) {
                Column {
                    if (msg.hasImage) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Outlined.Image, null,
                                tint = if (c.dark) Color(0xFF111114) else Color.White.copy(alpha = 0.75f),
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                "图片", style = FlymeType.micro,
                                color = if (c.dark) Color(0xFF111114) else Color.White.copy(alpha = 0.75f),
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                    }
                    if (msg.text.isNotBlank()) {
                        Text(
                            msg.text, style = FlymeType.body,
                            color = if (c.dark) Color(0xFF111114) else Color.White,
                        )
                    }
                }
            }
        }
        return
    }

    // 助手回复：无气泡，直接排版在空气底上，像一页安静的文字
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        if (msg.toolStatus != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AiGlowDot(size = 16, active = true)
                Spacer(Modifier.width(8.dp))
                Text(msg.toolStatus!!, style = FlymeType.caption, color = c.ink2)
            }
            Spacer(Modifier.height(10.dp))
        }
        val streaming = busy && isLast
        if (msg.text.isNotBlank() || streaming) {
            SelectionContainer {
                MarkdownText(msg.text, streaming = streaming)
            }
        }
        // 多工具卡片：歌单预览/待确认/歌曲组各渲染各的，互不覆盖
        // （旧版 tracks 卡在有 preview 时直接隐藏，多工具结果丢一半）
        val previews = msg.previews.ifEmpty {
            listOfNotNull(msg.preview)
        }
        previews.forEach { preview ->
            Spacer(Modifier.height(12.dp))
            AiPlaylistPreviewCard(vm, msg, preview)
        }
        val pendings = msg.pendings.ifEmpty {
            listOfNotNull(msg.pending)
        }
        pendings.forEach { pending ->
            Spacer(Modifier.height(12.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        pending.title, style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        pending.tracks.take(5).joinToString("、") { "《${it.name}》" } +
                            if (pending.tracks.size > 5) " 等 ${pending.tracks.size} 首" else "",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(14.dp))
                    if (pending.done) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Check, null, tint = c.emerald, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("已完成", style = FlymeType.label, color = c.emerald)
                        }
                    } else {
                        InkPillButton("确认") { engine.confirmPending(msg, pending) }
                    }
                }
            }
        }
        val trackGroups = msg.trackGroups.ifEmpty {
            if (msg.tracks.isNotEmpty()) {
                listOf(com.xthlove.flymemusic.ai.AiTrackGroup("歌曲", msg.tracks))
            } else emptyList()
        }
        trackGroups.forEach { group ->
            Spacer(Modifier.height(12.dp))
            if (trackGroups.size > 1) {
                Text(
                    group.title, style = FlymeType.label,
                    fontWeight = FontWeight.SemiBold, color = c.ink2,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                )
            }
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(vertical = 6.dp)) {
                    group.tracks.take(12).forEachIndexed { index, track ->
                        AiTrackRow(
                            vm = vm, track = track,
                            isFavorite = track.key in favoriteKeys,
                            onPlay = {
                                vm.player.playClicked(group.tracks, track, index)
                            },
                        )
                        if (index < minOf(group.tracks.size, 12) - 1) {
                            Box(
                                Modifier.fillMaxWidth().padding(start = 79.dp, end = 16.dp)
                                    .height(0.5.dp).background(c.hairline),
                            )
                        }
                    }
                }
            }
        }
        if (msg.tracks.isNotEmpty()) {
            Row(
                Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AiMiniChip(Icons.Filled.PlayArrow, "全部播放") {
                    vm.player.playQueue(msg.tracks, 0)
                }
                AiMiniChip(Icons.Outlined.PlaylistAdd, "加入队列") {
                    vm.player.enqueue(msg.tracks)
                    vm.toast("已加入队列 ${msg.tracks.size} 首")
                }
            }
            if (msg.isRecommendation) {
                Row(
                    Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AiMiniChip(Icons.Outlined.ThumbUp, "喜欢") {
                        msg.tracks.forEach { engine.recordFeedback(it, "like") }
                        vm.toast("记下了，以后多推这类")
                    }
                    AiMiniChip(Icons.Outlined.ThumbDown, "不喜欢") {
                        msg.tracks.forEach { engine.recordFeedback(it, "dislike") }
                        vm.toast("记下了，以后少推这类")
                    }
                    AiMiniChip(Icons.Outlined.Refresh, "换一批") {
                        engine.send("换一批推荐，不要刚才那些")
                    }
                    AiMiniChip(Icons.Outlined.AutoAwesome, "更多类似") {
                        engine.send("再来一些和刚才推荐类似风格的歌")
                    }
                }
            }
        }
        if (msg.error != null) {
            Spacer(Modifier.height(10.dp))
            Text(msg.error!!, style = FlymeType.caption, color = c.warn)
        }
        if (!busy && msg.text.isNotBlank()) {
            // 纯图标圆钮，无文字标签（读屏标签保留）
            Row(
                Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                InsetIconButton(
                    icon = Icons.Outlined.ContentCopy, desc = "复制回复",
                    visualSize = 34, touchSize = 42, iconSize = 16,
                ) {
                    clipboard.setText(AnnotatedString(AiTextCleaner.cleanFinal(msg.text)))
                    vm.toast("已复制")
                }
                if (isLast) {
                    InsetIconButton(
                        icon = Icons.Outlined.Refresh, desc = "重新生成回复",
                        visualSize = 34, touchSize = 42, iconSize = 16,
                    ) { engine.regenerate() }
                }
            }
        }
    }
}

/** 回复反馈钮：纯图标圆钮（喜欢/不喜欢/换一批/更多类似），label 只作读屏标签。 */
@Composable
private fun AiMiniChip(icon: ImageVector, label: String, onClick: () -> Unit) {
    InsetIconButton(
        icon = icon, desc = label,
        visualSize = 38, touchSize = 44, iconSize = 17,
        onClick = onClick,
    )
}

/** 歌曲行：与曲库 TrackRow 同一语言（封面 52/12dp、17 半粗歌名、13 次级信息）。 */
@Composable
private fun AiTrackRow(
    vm: AppViewModel, track: Track, isFavorite: Boolean, onPlay: () -> Unit,
) {
    val c = LocalFlyme.current
    var showMenu by remember { mutableStateOf(false) }
    var showAddTo by remember { mutableStateOf(false) }
    val coverVersion by vm.coverVersion.collectAsState()
    val cover = remember(track.key, coverVersion) { vm.coverOf(track) }
    Row(
        Modifier.fillMaxWidth()
            .flymeClickable(
                "播放《${track.name}》，${track.artistText}",
                pressScale = 0.985f, mergeDescendants = false, onClick = onPlay,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(cover, track.name, 48, FlymeTokens.radiusCover.value.toInt())
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.name, style = FlymeType.body,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (track.album.isNotBlank()) "${track.artistText} · ${track.album}"
                else track.artistText,
                style = FlymeType.caption, color = c.ink2,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        InsetIconButton(
            icon = if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            desc = if (isFavorite) "取消收藏《${track.name}》" else "收藏《${track.name}》",
            visualSize = 36, touchSize = 44, iconSize = 18, active = isFavorite,
        ) {
            val now = vm.store.toggleFavorite(track)
            vm.toast(if (now) "已收藏" else "已取消收藏")
        }
        Box {
            InsetIconButton(
                icon = Icons.Outlined.MoreVert, desc = "《${track.name}》的更多操作",
                visualSize = 36, touchSize = 44, iconSize = 19,
            ) { showMenu = true }
            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                DropdownMenuItem(
                    text = { Text("加入播放队列", style = FlymeType.body) },
                    onClick = {
                        showMenu = false
                        vm.player.enqueue(listOf(track))
                        vm.toast("已加入队列")
                    },
                )
                DropdownMenuItem(
                    text = { Text("添加到歌单", style = FlymeType.body) },
                    onClick = { showMenu = false; showAddTo = true },
                )
                if (track.albumId.isNotBlank()) {
                    DropdownMenuItem(
                        text = { Text("查看专辑", style = FlymeType.body) },
                        onClick = {
                            showMenu = false
                            vm.navigate(Screen.AlbumDetail(track.albumId))
                        },
                    )
                }
                if (track.artistIds.isNotEmpty()) {
                    DropdownMenuItem(
                        text = { Text("查看歌手", style = FlymeType.body) },
                        onClick = {
                            showMenu = false
                            vm.navigate(
                                Screen.ArtistDetail(
                                    track.artistIds.first(),
                                    track.artists.firstOrNull() ?: "",
                                ),
                            )
                        },
                    )
                }
            }
        }
    }
    if (showAddTo) AddToPlaylistDialog(vm, track) { showAddTo = false }
}

@Composable
private fun AddToPlaylistDialog(vm: AppViewModel, track: Track, onDismiss: () -> Unit) {
    val playlists by vm.store.userPlaylists.collectAsState()
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加到歌单", style = FlymeType.sheetTitle) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (playlists.isEmpty()) {
                    Text("还没有自建歌单，在下方新建一个。", style = FlymeType.label)
                }
                playlists.forEach { p ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            vm.store.addToPlaylist(p.id, track)
                            vm.toast("已加入《${p.name}》")
                            onDismiss()
                        }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.QueueMusic, null, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("${p.name}（${p.tracks.size} 首）", style = FlymeType.body)
                    }
                }
                Spacer(Modifier.height(10.dp))
                FlymeTextField(
                    value = newName, onValueChange = { newName = it },
                    label = "新建歌单名", singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (newName.isNotBlank()) {
                        val p = vm.store.createPlaylist(newName.trim())
                        vm.store.addToPlaylist(p.id, track)
                        vm.toast("已创建并加入《${p.name}》")
                        onDismiss()
                    }
                },
            ) { Text("新建并加入") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun AiPlaylistPreviewCard(
    vm: AppViewModel, msg: AiMsg, preview: AiPlaylistPreview,
) {
    val c = LocalFlyme.current
    val favorites by vm.store.favorites.collectAsState()
    FlymeCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 6.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        preview.name, style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        modifier = Modifier.weight(1f), maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${preview.tracks.size} 首", style = FlymeType.caption,
                        color = c.ink2,
                    )
                }
                if (preview.description.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        preview.description, style = FlymeType.caption, color = c.ink2,
                    )
                }
            }
            preview.tracks.take(8).forEachIndexed { index, track ->
                AiTrackRow(
                    vm = vm, track = track,
                    isFavorite = favorites.any { it.key == track.key },
                    onPlay = { vm.player.playClicked(preview.tracks, track, index) },
                )
                if (index < minOf(preview.tracks.size, 8) - 1) {
                    Box(
                        Modifier.fillMaxWidth().padding(start = 79.dp, end = 16.dp)
                            .height(0.5.dp).background(c.hairline),
                    )
                }
            }
            if (preview.tracks.size > 8) {
                Text(
                    "还有 ${preview.tracks.size - 8} 首…",
                    style = FlymeType.caption, color = c.ink3,
                    modifier = Modifier.padding(start = 16.dp, top = 6.dp),
                )
            }
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InkPillButton("一键播放") { vm.player.playQueue(preview.tracks, 0) }
                if (preview.savedPlaylistId.isBlank()) {
                    Box(
                        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.insetBrush())
                            .clickable { vm.ai.savePreview(msg, preview) }
                            .padding(horizontal = 20.dp, vertical = 11.dp),
                    ) {
                        Text(
                            "保存歌单", style = FlymeType.label,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Check, null, tint = c.emerald, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("已保存", style = FlymeType.label, color = c.emerald)
                    }
                }
            }
        }
    }
}

// ---------------- 轻量 Markdown（正文 15/22，流式光标） ----------------

@Composable
private fun MarkdownText(markdown: String, streaming: Boolean = false) {
    val c = LocalFlyme.current
    // 展示层最后一道清洗：旧历史的乱码尾巴不显示；流式时半截标记/未闭合代码块不闪现
    val cleaned = remember(markdown, streaming) {
        AiTextCleaner.visible(markdown, streaming)
    }
    val motionIntensity = rememberFlymeMotionIntensity()
    val resumed = rememberFlymeResumed()
    // 流式光标：只在真流式且拉满档时闪烁（旧版每条历史回复都
    // 各跑一条）；克制档停装饰循环、关闭档/退后台光标静止常亮，
    // 仍表明正在生成。
    val cursorAlpha = if (streaming && motionIntensity >= 2 && resumed) {
        val transition = rememberInfiniteTransition(label = "cursor")
        transition.animateFloat(
            initialValue = 1f, targetValue = 0f,
            animationSpec = FlymeMotion.cursorSpec(),
            label = "cursorAlpha",
        ).value
    } else 1f
    // 打字机（动效 30）：真实流式块逐字揭示，与原逐词浮现融合
    // 为一层——未打出的尾字透明、刚打出的 8 字由淡到实（下限
    // 0.35 保证可读）；正文始终完整在 AnnotatedString 里，
    // 不切片、不挡选中复制、布局不跳，停流即落定全实。
    // 历史回复 streaming=false 直接全实，不播入场。
    val typewriterHidden by rememberTypewriterHidden(
        textLength = cleaned.length,
        streaming = streaming,
        intensity = motionIntensity,
        resumed = resumed,
    )
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        var inCode = false
        val codeBuf = StringBuilder()
        val lines = cleaned.lines()
        // 未打出字数按原始行从尾部往前分摊（跨行块也逐行藏尾），
        // 渲染行因标记剥离略短时至多多藏标记字数，瞬态可接受
        val suffixAfter = IntArray(lines.size)
        var suffix = 0
        for (i in lines.lastIndex downTo 0) {
            suffixAfter[i] = suffix
            suffix += lines[i].length + 1
        }
        lines.forEachIndexed { lineIndex, rawLine ->
            val line = rawLine.trimEnd()
            val isLastLine = lineIndex == lines.lastIndex
            val hiddenInLine = (typewriterHidden - suffixAfter[lineIndex])
                .coerceIn(0, rawLine.length)
            fun withCursor(text: AnnotatedString): AnnotatedString =
                if (streaming && (isLastLine || hiddenInLine > 0)) {
                    buildAnnotatedString {
                        append(text)
                        if (hiddenInLine > 0 && text.isNotEmpty()) {
                            val hideStart =
                                maxOf(0, text.length - hiddenInLine)
                            // 刚打出的字渐实（原逐词浮现融合于此）：
                            // 前锋前 8 字 alpha 0.35→1，只叠颜色，
                            // 不动字重/字体样式
                            val settleStart = maxOf(0, hideStart - 8)
                            val settleCount = hideStart - settleStart
                            for (i in settleStart until hideStart) {
                                val alpha = 0.35f + 0.65f *
                                    (i - settleStart + 1).toFloat() /
                                    settleCount
                                if (alpha < 1f) {
                                    addStyle(
                                        SpanStyle(
                                            color = c.ink.copy(alpha = alpha),
                                        ),
                                        i, i + 1,
                                    )
                                }
                            }
                            // 未打出的尾字透明但仍在文本里：
                            // 选中复制拿到的是完整真实内容
                            if (hideStart < text.length) {
                                addStyle(
                                    SpanStyle(
                                        color = c.ink.copy(alpha = 0f),
                                    ),
                                    hideStart, text.length,
                                )
                            }
                        }
                        if (isLastLine) {
                            withStyle(
                                SpanStyle(
                                    color = c.ink.copy(alpha = cursorAlpha),
                                ),
                            ) {
                                append(" ▍")
                            }
                        }
                    }
                } else text
            when {
                line.startsWith("```") -> {
                    if (inCode) {
                        Box(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(FlymeTokens.radiusCover))
                                .background(c.insetBrush()).padding(12.dp),
                        ) {
                            Text(
                                codeBuf.toString().trimEnd(),
                                style = FlymeType.caption,
                                fontFamily = FontFamily.Monospace, color = c.ink,
                            )
                        }
                        codeBuf.clear()
                    }
                    inCode = !inCode
                }
                inCode -> codeBuf.appendLine(line)
                line.isBlank() -> Spacer(Modifier.height(3.dp))
                line.startsWith("### ") -> Text(
                    withCursor(inlineMarkdown(line.removePrefix("### "))),
                    style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                line.startsWith("## ") || line.startsWith("# ") -> Text(
                    withCursor(inlineMarkdown(line.removePrefix("## ").removePrefix("# "))),
                    style = FlymeType.sheetTitle,
                    fontWeight = FontWeight.Bold, color = c.ink,
                )
                line.startsWith("> ") -> Row {
                    Box(
                        Modifier.width(3.dp).height(22.dp)
                            .clip(RoundedCornerShape(2.dp)).background(c.ink3),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        withCursor(inlineMarkdown(line.removePrefix("> "))),
                        style = FlymeType.body, color = c.ink2,
                        modifier = Modifier.weight(1f),
                    )
                }
                line.matches(Regex("""^[-*•]\s+.*""")) -> Row {
                    Text("•", style = FlymeType.body, color = c.ink2)
                    Spacer(Modifier.width(9.dp))
                    Text(
                        withCursor(inlineMarkdown(line.replace(Regex("""^[-*•]\s+"""), ""))),
                        style = FlymeType.body, color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                }
                line.matches(Regex("""^\d+[.、]\s+.*""")) -> Row {
                    Text(
                        line.substringBefore(" ").substringBefore("、") + ".",
                        style = FlymeType.body, color = c.ink2,
                    )
                    Spacer(Modifier.width(9.dp))
                    Text(
                        withCursor(inlineMarkdown(line.replace(Regex("""^\d+[.、]\s+"""), ""))),
                        style = FlymeType.body, color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                }
                else -> Text(
                    withCursor(inlineMarkdown(line)),
                    style = FlymeType.body, color = c.ink,
                )
            }
        }
        if (streaming && cleaned.isBlank()) {
            Text(
                "▍", style = FlymeType.body,
                color = c.ink.copy(alpha = cursorAlpha),
            )
        }
    }
}

/** 行内 Markdown：**加粗**、`代码`、[文字](链接) 只显文字。中文不斜体。 */
private fun inlineMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    var rest = text
    val pattern = Regex("""(\*\*.+?\*\*|`[^`]+?`|\[[^\]]+?]\([^)]+?\))""")
    while (rest.isNotEmpty()) {
        val m = pattern.find(rest)
        if (m == null) {
            append(rest)
            break
        }
        append(rest.substring(0, m.range.first))
        val token = m.value
        when {
            token.startsWith("**") -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                append(token.removeSurrounding("**"))
            }
            token.startsWith("`") -> withStyle(
                SpanStyle(fontFamily = FontFamily.Monospace, fontSize = FlymeType.caption.fontSize),
            ) { append(token.removeSurrounding("`")) }
            else -> append(token.substringAfter("[").substringBefore("]"))
        }
        rest = rest.substring(m.range.last + 1)
    }
}

// ---------------- 模型切换（底部表单） ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiModelSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val engine = vm.ai
    val scope = rememberCoroutineScope()
    val configs by engine.aiStore.configs.collectAsState()
    val activeId by engine.aiStore.activeId.collectAsState()
    var editing by remember { mutableStateOf<AiModelConfig?>(null) }
    var profileOn by remember { mutableStateOf(engine.aiStore.profileEnabled) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.air) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(bottom = 32.dp),
        ) {
            Text(
                "选择模型", style = FlymeType.section,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "云端助手打开就能用；也可以接入你自己的模型，Key 只加密保存在这台手机里。",
                style = FlymeType.caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column {
                    configs.forEachIndexed { index, cfg ->
                        val usage = engine.aiStore.usageOf(cfg.id)
                        val isActive = cfg.id == activeId
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    if (!engine.aiStore.setActive(cfg.id)) {
                                        vm.toast("切换没能写入本机存储，重启后可能要再点一次")
                                    }
                                    scope.launch { engine.refreshConnState() }
                                    onDismiss()
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(38.dp).clip(RoundedCornerShape(FlymeTokens.radiusCover))
                                    .background(c.insetBrush()),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    if (cfg.builtin) Icons.Outlined.CloudDone
                                    else Icons.Outlined.AutoAwesome,
                                    null, tint = c.ink, modifier = Modifier.size(19.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    cfg.name, style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                                Text(
                                    when {
                                        cfg.builtin -> "无需设置，打开就能聊"
                                        cfg.modelId.isNotBlank() -> cfg.modelId
                                        else -> "还没选模型，点右侧完成设置"
                                    } + if (usage.third > 0) " · 已聊 ${usage.third} 次" else "",
                                    style = FlymeType.micro, color = c.ink2,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isActive) {
                                Icon(
                                    Icons.Filled.Check, "当前使用",
                                    tint = c.ink, modifier = Modifier.size(19.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                            }
                            InsetIconButton(
                                icon = Icons.Outlined.Edit, desc = "设置${cfg.name}",
                                visualSize = 34, touchSize = 40, iconSize = 16,
                            ) { editing = cfg.copy() }
                        }
                        if (index < configs.lastIndex) {
                            Box(
                                Modifier.fillMaxWidth().padding(start = 66.dp, end = 16.dp)
                                    .height(0.5.dp).background(c.hairline),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(28.dp))
            Text(
                "接入自己的模型", style = FlymeType.section,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column {
                    AiModelConfig.presets().forEachIndexed { index, preset ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    editing = preset.copy(
                                        id = preset.id + "-" + System.currentTimeMillis() % 100000,
                                    )
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                preset.name, style = FlymeType.body,
                                color = c.ink, modifier = Modifier.weight(1f),
                            )
                            Text(
                                if (preset.id == "ollama") "本地运行，免 Key"
                                else "填 Key 自动选模型",
                                style = FlymeType.micro, color = c.ink3,
                            )
                            Spacer(Modifier.width(6.dp))
                            FlymeChevron()
                        }
                        if (index < AiModelConfig.presets().lastIndex) {
                            Box(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                                    .height(0.5.dp).background(c.hairline),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "让助手了解我的品味", style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Text(
                            "参考你的收藏和听歌记录来推荐；关掉后不再参考",
                            style = FlymeType.micro, color = c.ink2,
                        )
                    }
                    FlymeSwitch(
                        checked = profileOn,
                        onCheckedChange = {
                            profileOn = it
                            engine.aiStore.profileEnabled = it
                        },
                        desc = "让助手了解我的品味",
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "隐私：Key 加密保存在本机，不会上传到我们的服务器；对话记录也只存在本机。",
                style = FlymeType.micro, color = c.ink3,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }

    editing?.let { cfg ->
        AiModelEditSheet(
            vm = vm, initial = cfg,
            onDismiss = { editing = null },
            onSaved = { saved, apiKey ->
                // 保存失败（非 https 地址 / Key 加密失败）明确提示，
                // 不关闭表单、不切换模型，绝不静默装作已保存
                val saveError = engine.aiStore.upsertConfig(saved, apiKey)
                if (saveError != null) {
                    vm.toast(saveError)
                } else {
                    if (!engine.aiStore.setActive(saved.id)) {
                        vm.toast("配置已保存，但切换没能写入本机存储，重启后可能要再点一次这个模型")
                    }
                    editing = null
                    scope.launch { engine.refreshConnState() }
                    vm.toast("已切换到 ${saved.name}")
                    onDismiss()
                }
            },
            onDelete = if (!cfg.builtin && configs.any { it.id == cfg.id }) {
                {
                    engine.aiStore.deleteConfig(cfg.id)
                    editing = null
                    scope.launch { engine.refreshConnState() }
                }
            } else null,
        )
    }
}

// ---------------- 模型配置（底部表单 + 自动获取上游模型） ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiModelEditSheet(
    vm: AppViewModel,
    initial: AiModelConfig,
    onDismiss: () -> Unit,
    onSaved: (AiModelConfig, String?) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val c = LocalFlyme.current
    val scope = rememberCoroutineScope()
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var baseUrl by remember(initial.id) { mutableStateOf(initial.baseUrl) }
    var modelId by remember(initial.id) { mutableStateOf(initial.modelId) }
    var apiKey by remember(initial.id) { mutableStateOf("") }
    val storedKey = remember(initial.id) { vm.ai.aiStore.keys.get(initial.id) }
    // 存过但这次没读出来 != 没存：留空保存必须保留原 Key，
    // 占位文案也要说清，免得用户以为 Key 丢了反复重新导入
    val storedButUnreadable = remember(initial.id) {
        storedKey.isBlank() && vm.ai.aiStore.keys.hasStored(initial.id)
    }
    var temperature by remember(initial.id) { mutableFloatStateOf(initial.temperature.toFloat()) }
    var stream by remember(initial.id) { mutableStateOf(initial.stream) }
    var tools by remember(initial.id) { mutableStateOf(initial.tools) }
    var vision by remember(initial.id) { mutableStateOf(initial.vision) }
    var showAdvanced by remember { mutableStateOf(false) }
    var manualModel by remember { mutableStateOf(false) }

    // 自动获取上游模型：地址/Key 变化后防抖拉取，点选即填，不用手写模型名
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var fetching by remember { mutableStateOf(false) }
    var fetchError by remember { mutableStateOf<String?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }

    val effectiveKey = apiKey.ifBlank { storedKey }
    val noKeyNeeded = baseUrl.contains("11434") || baseUrl.contains("ollama", true) ||
        baseUrl.contains("127.0.0.1") || baseUrl.contains("localhost")

    fun fetchNow() {
        if (baseUrl.isBlank() || fetching) return
        AiBaseUrl.errorOrNull(baseUrl)?.let { fetchError = it; return }
        fetching = true
        fetchError = null
        scope.launch {
            runCatching { AiClient.fetchModels(baseUrl, effectiveKey) }
                .onSuccess { models ->
                    fetchedModels = models
                    if (modelId.isBlank() && models.size == 1) modelId = models.first()
                }
                .onFailure { fetchError = it.message ?: "没能获取到模型列表" }
            fetching = false
        }
    }
    LaunchedEffect(baseUrl, apiKey) {
        if (initial.builtin || baseUrl.isBlank()) return@LaunchedEffect
        if (effectiveKey.isBlank() && !noKeyNeeded) return@LaunchedEffect
        delay(900)
        fetchNow()
    }

    fun draft() = initial.copy(
        name = name.ifBlank { "我的模型" },
        baseUrl = baseUrl.trim(),
        modelId = modelId.trim(),
        temperature = temperature.toDouble(),
        stream = stream, tools = tools, vision = vision,
    )

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.air) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(bottom = 32.dp),
        ) {
            Text(
                if (initial.builtin) "云端助手" else initial.name,
                style = FlymeType.section,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (initial.builtin) "已经为你准备好，不用做任何设置，打开就能聊。"
                else "填好 Key，模型列表会自动拉取，点选一个就能用。",
                style = FlymeType.caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 4.dp),
            )

            if (!initial.builtin) {
                Spacer(Modifier.height(16.dp))
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        SheetField("名称", name, { name = it }, "给这个模型起个名字")
                        SheetDivider()
                        SheetField(
                            "接口地址", baseUrl, { baseUrl = it },
                            "https://api.deepseek.com/v1",
                        )
                        SheetDivider()
                        SheetField(
                            "Key", apiKey, { apiKey = it },
                            if (storedKey.isNotBlank()) "已保存，留空不修改"
                            else if (storedButUnreadable) "已保存（暂时读不出），留空保留原 Key"
                            else if (noKeyNeeded) "本地模型可留空"
                            else "粘贴服务商给你的 Key",
                            password = true,
                        )
                        SheetDivider()
                        // 模型选择行：自动拉取状态 + 点选
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(enabled = fetchedModels.isNotEmpty()) {
                                    showPicker = true
                                }
                                .padding(vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "模型", style = FlymeType.body, color = c.ink2,
                                modifier = Modifier.width(76.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    modelId.ifBlank {
                                        when {
                                            fetching -> "正在获取模型列表…"
                                            fetchedModels.isNotEmpty() -> "点这里选择模型"
                                            else -> "填好 Key 后自动获取"
                                        }
                                    },
                                    style = FlymeType.body,
                                    fontWeight = if (modelId.isNotBlank()) FontWeight.SemiBold
                                    else FontWeight.Normal,
                                    color = if (modelId.isNotBlank()) c.ink else c.ink3,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                when {
                                    fetching -> Text(
                                        "正在向服务商确认可用模型",
                                        style = FlymeType.micro, color = c.ink3,
                                    )
                                    fetchError != null -> Text(
                                        if (modelId.isNotBlank()) {
                                            "没拉到最新模型列表，继续用已选的 $modelId，" +
                                                "不用重新填 Key"
                                        } else fetchError!!,
                                        style = FlymeType.micro,
                                        color = if (modelId.isNotBlank()) c.ink2 else c.warn,
                                    )
                                    fetchedModels.isNotEmpty() -> Text(
                                        "已获取 ${fetchedModels.size} 个模型，点选即可",
                                        style = FlymeType.micro, color = c.emerald,
                                    )
                                }
                            }
                            if (fetching) {
                                CircularProgressIndicator(
                                    Modifier.size(17.dp), color = c.ink, strokeWidth = 2.dp,
                                )
                            } else if (fetchedModels.isNotEmpty()) {
                                FlymeChevron()
                            }
                        }
                        if (fetchError != null && !fetching) {
                            Row(
                                Modifier.padding(bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Text(
                                    "重新获取", style = FlymeType.caption,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                    modifier = Modifier.clickable { fetchNow() },
                                )
                                Text(
                                    "手动填写模型名", style = FlymeType.caption,
                                    color = c.ink2,
                                    modifier = Modifier.clickable { manualModel = true },
                                )
                            }
                        }
                        if (manualModel) {
                            SheetDivider()
                            SheetField(
                                "模型名", modelId, { modelId = it },
                                "例如 deepseek-chat",
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "Key 只加密保存在这台手机里，不会上传。",
                    style = FlymeType.micro, color = c.ink3,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )

                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(FlymeTokens.radiusCover))
                        .clickable { showAdvanced = !showAdvanced }
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "更多设置", style = FlymeType.body,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (showAdvanced) Icons.Outlined.ExpandLess
                        else Icons.Outlined.ExpandMore,
                        null, tint = c.ink3, modifier = Modifier.size(18.dp),
                    )
                }
                if (showAdvanced) {
                    Spacer(Modifier.height(10.dp))
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            SheetSwitchRow("逐字显示回答", "像打字一样慢慢出现", stream) { stream = it }
                            SheetDivider()
                            SheetSwitchRow(
                                "允许助手搜歌和控制播放",
                                "关掉后只能聊天，不能找歌建歌单", tools,
                            ) { tools = it }
                            SheetDivider()
                            SheetSwitchRow("支持看图片", "可以发图片给助手", vision) { vision = it }
                            SheetDivider()
                            Column(Modifier.padding(vertical = 12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "回答的随意程度", style = FlymeType.body,
                                        color = c.ink, modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "%.1f".format(temperature),
                                        style = FlymeType.caption, color = c.ink2,
                                    )
                                }
                                Slider(
                                    value = temperature, onValueChange = { temperature = it },
                                    modifier = Modifier.a11ySlider(
                                        "回复随机程度", "%.1f".format(temperature),
                                    ),
                                    valueRange = 0f..1.5f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = c.ink, activeTrackColor = c.ink,
                                        inactiveTrackColor = c.inset,
                                    ),
                                )
                                Row(Modifier.fillMaxWidth()) {
                                    Text(
                                        "更稳妥", style = FlymeType.micro,
                                        color = c.ink3, modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "更有想象力", style = FlymeType.micro,
                                        color = c.ink3,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (testResult != null) {
                Spacer(Modifier.height(12.dp))
                Text(
                    testResult!!, style = FlymeType.caption, color = c.ink2,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onDelete != null) {
                    Box(
                        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.insetBrush())
                            .clickable { onDelete() }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Text(
                            "删除", style = FlymeType.label,
                            fontWeight = FontWeight.SemiBold, color = c.warn,
                        )
                    }
                }
                if (!initial.builtin) {
                    Box(
                        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.insetBrush())
                            .clickable(enabled = !testing) {
                                if (modelId.isBlank()) {
                                    vm.toast("先选一个模型再测试")
                                } else {
                                    testing = true
                                    testResult = "正在测试能不能连上…"
                                    scope.launch {
                                        testResult = runCatching {
                                            vm.ai.testConfig(draft(), apiKey.ifBlank { null })
                                        }.getOrElse { "没连上：${it.message}" }
                                        testing = false
                                    }
                                }
                            }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Text(
                            if (testing) "测试中…" else "测试连接",
                            style = FlymeType.label,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                InkPillButton(if (initial.builtin) "就用它" else "保存并使用") {
                    when {
                        initial.builtin -> onSaved(draft(), null)
                        baseUrl.isBlank() -> vm.toast("先填接口地址")
                        AiBaseUrl.errorOrNull(baseUrl) != null ->
                            vm.toast(AiBaseUrl.errorOrNull(baseUrl)!!)
                        modelId.isBlank() -> {
                            if (fetchedModels.isNotEmpty()) showPicker = true
                            else vm.toast("还没选模型，填好 Key 会自动获取")
                        }
                        else -> onSaved(draft(), apiKey.ifBlank { null })
                    }
                }
            }
        }
    }

    if (showPicker) {
        AiModelPickerSheet(
            models = fetchedModels,
            selected = modelId,
            onDismiss = { showPicker = false },
            onPick = { picked ->
                modelId = picked
                showPicker = false
            },
        )
    }
}

@Composable
private fun SheetField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    password: Boolean = false,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, style = FlymeType.body, color = c.ink2,
            modifier = Modifier.width(76.dp),
        )
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    placeholder, style = FlymeType.body, color = c.ink3,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value, onValueChange = onChange,
                textStyle = FlymeType.body.copy(color = c.ink),
                cursorBrush = SolidColor(c.ink),
                singleLine = true,
                visualTransformation = if (password) {
                    androidx.compose.ui.text.input.PasswordVisualTransformation()
                } else {
                    androidx.compose.ui.text.input.VisualTransformation.None
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SheetDivider() {
    val c = LocalFlyme.current
    Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.hairline))
}

@Composable
private fun SheetSwitchRow(
    title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, style = FlymeType.body,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
            Text(body, style = FlymeType.micro, color = c.ink2)
        }
        FlymeSwitch(checked = checked, onCheckedChange = onChange, desc = title)
    }
}

/** 上游模型选择器：可搜索，点选即填。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiModelPickerSheet(
    models: List<String>,
    selected: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val c = LocalFlyme.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, models) {
        if (query.isBlank()) models
        else models.filter { it.contains(query.trim(), ignoreCase = true) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.air) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 32.dp),
        ) {
            Text(
                "选择模型", style = FlymeType.section,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "共 ${models.size} 个可用模型，点一个就行",
                style = FlymeType.caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth().glass(999)
                    .padding(horizontal = 16.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Search, null, tint = c.ink3, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(9.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            "搜索模型", style = FlymeType.body, color = c.ink3,
                        )
                    }
                    BasicTextField(
                        value = query, onValueChange = { query = it },
                        textStyle = FlymeType.body.copy(color = c.ink),
                        cursorBrush = SolidColor(c.ink),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            if (filtered.isEmpty()) {
                Text(
                    "没有匹配的模型，换个关键词试试",
                    style = FlymeType.label, color = c.ink2,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 18.dp),
                )
            } else {
                FlymeCard(Modifier.fillMaxWidth()) {
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(filtered, key = { it }) { model ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { onPick(model) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    model, style = FlymeType.body,
                                    fontWeight = if (model == selected) FontWeight.SemiBold
                                    else FontWeight.Normal,
                                    color = c.ink, modifier = Modifier.weight(1f),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (model == selected) {
                                    Icon(
                                        Icons.Filled.Check, "已选择",
                                        tint = c.ink, modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            if (model != filtered.last()) {
                                Box(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                                        .height(0.5.dp).background(c.hairline),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------- 对话历史（底部表单） ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiHistorySheet(
    vm: AppViewModel, onDismiss: () -> Unit, onOpen: (String) -> Unit,
) {
    val c = LocalFlyme.current
    val engine = vm.ai
    val conversations by engine.aiStore.conversations.collectAsState()
    var renaming by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.air) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 32.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "对话历史", style = FlymeType.section,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                InkPillButton("新建对话") {
                    engine.newConversation()
                    onDismiss()
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "只保存在这台手机里",
                style = FlymeType.caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            if (conversations.isEmpty()) {
                EmptyState(
                    "还没有聊过", "回去和助手说第一句话吧。",
                    icon = Icons.Outlined.AddComment, compact = true,
                )
            } else {
                FlymeCard(Modifier.fillMaxWidth()) {
                    LazyColumn(Modifier.heightIn(max = 460.dp)) {
                        items(conversations, key = { it.id }) { conv ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { onOpen(conv.id) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        conv.title, style = FlymeType.body,
                                        fontWeight = FontWeight.SemiBold, color = c.ink,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${conv.messages.size} 条消息 · " +
                                            java.text.SimpleDateFormat(
                                                "MM-dd HH:mm", java.util.Locale.CHINA,
                                            ).format(java.util.Date(conv.updatedAt)),
                                        style = FlymeType.micro, color = c.ink2,
                                    )
                                }
                                InsetIconButton(
                                    icon = Icons.Outlined.Edit, desc = "重命名对话",
                                    visualSize = 34, touchSize = 40, iconSize = 16,
                                ) { renaming = conv.id; renameText = conv.title }
                                InsetIconButton(
                                    icon = Icons.Outlined.DeleteOutline, desc = "删除对话",
                                    visualSize = 34, touchSize = 40, iconSize = 17,
                                    tint = c.warn,
                                ) {
                                    engine.aiStore.deleteConversation(conv.id)
                                    if (engine.conversation.value?.id == conv.id) {
                                        engine.newConversation()
                                    }
                                    vm.toast("已删除对话")
                                }
                            }
                            if (conv.id != conversations.last().id) {
                                Box(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                                        .height(0.5.dp).background(c.hairline),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    renaming?.let { id ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("重命名对话", style = FlymeType.sheetTitle) },
            text = {
                FlymeTextField(
                    value = renameText, onValueChange = { renameText = it },
                    label = "对话名称",
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (renameText.isNotBlank()) {
                        engine.aiStore.renameConversation(id, renameText.trim())
                    }
                    renaming = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renaming = null }) { Text("取消") }
            },
        )
    }
}

// ---------------- 语音开关 / 双栏对话列表 / 长期记忆 ----------------

/** 快捷指令胶囊（底部快捷行共用）：inset 面，active 为墨色填充。 */
@Composable
private fun AiQuickChip(
    label: String,
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    Box(
        Modifier.height(38.dp)
            .flymeClickable(label, enabled = enabled, selected = if (active) true else null, onClick = onClick)
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(if (active) c.selectedBrush(tint) else c.insetBrush())
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, style = FlymeType.caption,
            fontWeight = FontWeight.Medium,
            color = if (active) c.onInk else c.ink,
        )
    }
}

/** 语音开关：纯图标圆钮，选中墨色填充，读屏报开关状态（label 只作读屏标签）。 */
@Composable
private fun AiVoiceToggle(
    icon: ImageVector, label: String, on: Boolean, onChange: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier.size(48.dp)
            .flymeClickable(label, role = Role.Switch, selected = on) { onChange(!on) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(42.dp)
                .clip(CircleShape)
                .background(if (on) c.inkBrush() else c.insetBrush()),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon, null,
                tint = if (on) c.onInk else c.ink2,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/** 大屏双栏左栏：真实对话列表（点选打开，当前对话高亮）。 */
@Composable
private fun AiConversationPane(vm: AppViewModel) {
    val c = LocalFlyme.current
    val engine = vm.ai
    val conversations by engine.aiStore.conversations.collectAsState()
    val current by engine.conversation.collectAsState()
    Column(Modifier.fillMaxSize().padding(start = 16.dp, top = 10.dp, bottom = 92.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "对话", style = FlymeType.section,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                modifier = Modifier.weight(1f),
            )
            GlassCircleButton(Icons.Outlined.AddComment, "新建对话") {
                engine.newConversation()
            }
        }
        Spacer(Modifier.height(12.dp))
        if (conversations.isEmpty()) {
            EmptyState(
                "还没有聊过", "在右边和助手说第一句话吧。",
                icon = Icons.Outlined.AddComment, compact = true,
            )
        } else {
            FlymeCard(Modifier.fillMaxWidth().weight(1f)) {
                LazyColumn {
                    items(conversations, key = { it.id }, contentType = { "conversation" }) { conv ->
                        val active = conv.id == current?.id
                        Column(
                            Modifier.fillMaxWidth()
                                .background(if (active) c.inset else Color.Transparent)
                                .flymeClickable(
                                    "打开对话：${conv.title}",
                                    selected = active,
                                ) { engine.openConversation(conv.id) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Text(
                                conv.title, style = FlymeType.body,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${conv.messages.size} 条消息",
                                style = FlymeType.micro, color = c.ink2,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 长期记忆管理：查看来源/删除/清空/手动添加/重新提炼。
 * 记忆只存本机；关闭后不再注入对话，也不再沉淀新条目。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiMemorySheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val engine = vm.ai
    val entries by engine.aiStore.memory.entries.collectAsState()
    var enabled by remember { mutableStateOf(engine.aiStore.memory.enabled) }
    var draft by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.air) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 32.dp),
        ) {
            Text(
                "长期记忆", style = FlymeType.section,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "助手会记住你的偏好，跨对话生效。只保存在这台手机里，可随时删除。",
                style = FlymeType.caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "启用长期记忆", style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Text(
                            "关掉后不再参考，也不再记新的",
                            style = FlymeType.micro, color = c.ink2,
                        )
                    }
                    FlymeSwitch(
                        checked = enabled,
                        onCheckedChange = {
                            enabled = it
                            engine.aiStore.memory.enabled = it
                        },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FlymeTextField(
                    value = draft, onValueChange = { draft = it },
                    label = "手动添加一条偏好",
                    placeholder = "如：睡前喜欢听钢琴曲",
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                InkPillButton("添加") {
                    if (draft.isNotBlank()) {
                        val added = engine.aiStore.memory.add(draft.trim(), "manual")
                        vm.toast(if (added) "已记住" else "这条已经记过了")
                        draft = ""
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (entries.isEmpty()) {
                EmptyState(
                    "还没有长期记忆",
                    "和助手聊聊你的喜好，或收藏、常听一些歌，这里会自动沉淀。",
                    icon = Icons.Outlined.Psychology, compact = true,
                    action = "从收藏与历史提炼",
                ) {
                    val added = engine.refreshMemoryFromLibrary()
                    vm.toast(
                        if (added > 0) "提炼出 $added 条偏好"
                        else "收藏和听歌记录还不够，先多听几首",
                    )
                }
            } else {
                FlymeCard(Modifier.fillMaxWidth()) {
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(entries, key = { it.id }, contentType = { "memory" }) { entry ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        entry.text, style = FlymeType.body,
                                        color = c.ink,
                                    )
                                    Text(
                                        entry.sourceLabel +
                                            if (entry.hits > 1) " · 提到 ${entry.hits} 次" else "",
                                        style = FlymeType.micro, color = c.ink2,
                                    )
                                }
                                InsetIconButton(
                                    icon = Icons.Outlined.DeleteOutline,
                                    desc = "删除记忆：${entry.text}",
                                    visualSize = 36, touchSize = 44, iconSize = 18,
                                    tint = c.warn,
                                ) {
                                    engine.aiStore.memory.delete(entry.id)
                                    vm.toast("已忘记这条")
                                }
                            }
                            if (entry.id != entries.last().id) {
                                Box(
                                    Modifier.fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .height(0.5.dp).background(c.hairline),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "共 ${entries.size} 条",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        Text(
                            "重新提炼", style = FlymeType.label, color = c.ink,
                            modifier = Modifier.minTouchTarget()
                                .flymeClickable("从收藏与历史重新提炼记忆") {
                                    val added = engine.refreshMemoryFromLibrary()
                                    vm.toast(
                                        if (added > 0) "新增 $added 条偏好"
                                        else "没有新的偏好可提炼",
                                    )
                                }
                                .padding(horizontal = 4.dp),
                        )
                        Text(
                            "清空全部", style = FlymeType.label, color = c.warn,
                            modifier = Modifier.minTouchTarget()
                                .flymeClickable("清空全部长期记忆") { confirmClear = true }
                                .padding(horizontal = 4.dp),
                        )
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空长期记忆", style = FlymeType.sheetTitle) },
            text = { Text("助手会忘掉记住的全部偏好，收藏和听歌记录不受影响。确定吗？", style = FlymeType.body) },
            confirmButton = {
                TextButton(onClick = {
                    engine.aiStore.memory.clear()
                    confirmClear = false
                    vm.toast("长期记忆已清空")
                }) { Text("清空", color = c.warn) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}
