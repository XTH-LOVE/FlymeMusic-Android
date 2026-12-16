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
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.ai.AiClient
import com.xthlove.flymemusic.ai.AiModelConfig
import com.xthlove.flymemusic.ai.AiMsg
import com.xthlove.flymemusic.ai.AiTextCleaner
import com.xthlove.flymemusic.ai.AiTts
import com.xthlove.flymemusic.data.Track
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
    val connState by engine.connState.collectAsState()
    val configs by engine.aiStore.configs.collectAsState()
    val activeId by engine.aiStore.activeId.collectAsState()
    val activeCfg = configs.firstOrNull { it.id == activeId } ?: configs.first()
    val favorites by vm.store.favorites.collectAsState()
    val playerState by vm.player.state.collectAsState()

    var input by remember { mutableStateOf("") }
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
    DisposableEffect(Unit) { onDispose { tts.shutdown() } }
    var pendingImage by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val messages = remember(version, conversation) { conversation?.messages?.toList() ?: emptyList() }

    LaunchedEffect(Unit) { engine.refreshConnState() }
    LaunchedEffect(messages.size, messages.lastOrNull()?.text?.length) {
        if (messages.isNotEmpty()) runCatching { listState.scrollToItem(messages.lastIndex) }
    }

    val speechRecognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            SpeechRecognizer.createSpeechRecognizer(context)
        } else null
    }
    DisposableEffect(Unit) { onDispose { speechRecognizer?.destroy() } }
    fun startListening() {
        val recognizer = speechRecognizer
        if (recognizer == null) {
            vm.toast("这台手机暂时用不了语音输入")
            return
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { listening = true }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { listening = false }
            override fun onError(error: Int) {
                listening = false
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
                    vm.toast("没听清，再试一次")
                }
            }
            override fun onResults(results: Bundle?) {
                listening = false
                voiceErrorStreak = 0
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty().trim()
                if (text.isBlank()) return
                if (voiceAutoSend || continuous) {
                    // 语音自动发送：识别完直接发，不用再点发送
                    input = ""
                    engine.send(text)
                } else {
                    input = if (input.isBlank()) text else "$input $text"
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                if (text.isNotBlank()) input = text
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
    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) startListening() else {
            if (continuous) {
                continuous = false
                engine.aiStore.continuousVoice = false
            }
            vm.toast("需要麦克风权限才能语音输入")
        }
    }

    fun requestListen() {
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        scope.launch {
            if (vm.confirmSystemFirstUse(SystemGates.RECORD_AUDIO, granted)) {
                if (granted) startListening()
                else micPermission.launch(Manifest.permission.RECORD_AUDIO)
            } else vm.toast(systemGateDeclinedText(SystemGates.RECORD_AUDIO))
        }
    }

    fun scheduleContinuousListen() {
        scope.launch {
            delay(600)
            if (continuous && !busy && !listening && !ttsSpeaking) requestListen()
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
                val dataUrl = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            val bmp = BitmapFactory.decodeStream(stream) ?: return@use null
                            val scale = minOf(1f, 1024f / maxOf(bmp.width, bmp.height))
                            val scaled = if (scale < 1f) {
                                Bitmap.createScaledBitmap(
                                    bmp, (bmp.width * scale).toInt(),
                                    (bmp.height * scale).toInt(), true,
                                )
                            } else bmp
                            val out = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
                            "data:image/jpeg;base64," +
                                Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        }
                    }.getOrNull()
                }
                if (dataUrl != null) pendingImage = dataUrl else vm.toast("图片没读出来，换一张试试")
            }
        }
    }

    fun sendCurrent() {
        val text = input
        val image = pendingImage
        if (text.isBlank() && image == null) return
        input = ""
        pendingImage = null
        engine.send(text, image)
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
            Spacer(Modifier.width(14.dp))
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                    .clickable { showModels = true }.padding(vertical = 2.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AiGlowDot(size = 18, active = busy)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        "AI 助手", fontSize = 17.sp, lineHeight = 22.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Icon(
                        Icons.Outlined.ExpandMore, "切换模型",
                        tint = c.ink3, modifier = Modifier.size(17.dp),
                    )
                }
                Text(
                    "${activeCfg.name}${activeCfg.modelId.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""}" +
                        if (connState.startsWith("已连接")) "" else " · $connState",
                    fontSize = 12.sp, lineHeight = 15.sp, color = c.ink2,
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
                fontSize = 12.sp, lineHeight = 15.sp, color = c.ink3,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
            )
        }

        // ---------- 聊天区 ----------
        if (messages.isEmpty()) {
            Box(Modifier.weight(1f)) {
                AiWelcome(
                    busy = busy,
                    onPick = { engine.send(it) },
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(top = 14.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                items(messages, key = { it.id }) { msg ->
                    AiMessage(
                        vm = vm, msg = msg, busy = busy,
                        isLast = msg.id == messages.lastOrNull()?.id,
                        favoriteKeys = favorites.map { it.key }.toSet(),
                    )
                }
            }
        }

        // ---------- 一句话点歌快捷（默认收起，展开输入场景开播） ----------
        SceneRadioCard(vm, collapsible = true)
        Spacer(Modifier.height(4.dp))

        // ---------- 快捷指令 ----------
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val chips = listOf(
                "帮我找歌" to "帮我找一些好听的歌",
                "创建歌单" to "给我创建一个适合冬天晚上听的情歌歌单，20 首左右",
                "分析歌词" to "分析一下当前这首歌的歌词讲的是什么",
                "推荐音乐" to "根据我的听歌习惯推荐一些音乐",
                "分析我的音乐品味" to "分析一下我的音乐品味",
            )
            chips.forEach { (label, prompt) ->
                Box(
                    Modifier.height(38.dp)
                        .flymeClickable(label, enabled = !busy) { engine.send(prompt) }
                        .shadow(3.dp, RoundedCornerShape(999.dp),
                            ambientColor = Color(0x14111114), spotColor = Color(0x14111114))
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.glassBrush())
                        .border(0.5.dp, c.highlightBorderBrush(), RoundedCornerShape(999.dp))
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, fontSize = 13.sp, lineHeight = 17.sp,
                        fontWeight = FontWeight.Medium, color = c.ink)
                }
            }
        }

        // ---------- 语音开关：连续对话 / 朗读回复 / 自动发送 ----------
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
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
                    fontSize = 13.sp, lineHeight = 17.sp, color = c.warn,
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
            if (pendingImage != null) {
                Row(
                    Modifier.padding(start = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Image, null, tint = c.ink2, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("已添加图片", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "移除", fontSize = 13.sp, lineHeight = 17.sp, color = c.warn,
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
                        speechRecognizer?.stopListening(); listening = false
                    } else {
                        requestListen()
                    }
                }
                Box(Modifier.weight(1f).padding(vertical = 9.dp)) {
                    if (input.isEmpty()) {
                        Text(
                            if (listening) "正在听你说…" else "想听什么，或者问问这首歌…",
                            fontSize = 15.sp, lineHeight = 20.sp, color = c.ink3,
                        )
                    }
                    BasicTextField(
                        value = input, onValueChange = { input = it },
                        textStyle = androidx.compose.ui.text.TextStyle(
                            fontSize = 15.sp, lineHeight = 20.sp, color = c.ink,
                        ),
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
                } else {
                    val canSend = input.isNotBlank() || pendingImage != null
                    if (canSend) {
                        InkCircleButton(
                            icon = Icons.Outlined.ArrowUpward, desc = "发送消息",
                            size = 44, iconSize = 20,
                        ) { sendCurrent() }
                    } else {
                        InsetIconButton(
                            icon = Icons.Outlined.ArrowUpward, desc = "发送消息",
                            visualSize = 44, touchSize = 44, iconSize = 20,
                            tint = c.ink3,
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

/** 克制的智能光点：极淡多色晕染，思考时缓慢呼吸，只作点缀。 */
@Composable
private fun AiGlowDot(size: Int, active: Boolean) {
    val transition = rememberInfiniteTransition(label = "glow")
    val breathe by transition.animateFloat(
        initialValue = 0.75f, targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(if (active) 900 else 2600, easing = LinearEasing),
            RepeatMode.Reverse,
        ),
        label = "breathe",
    )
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
            radius = radius, center = center, alpha = 0.9f,
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White.copy(alpha = 0.9f), Color.White.copy(alpha = 0f)),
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
    onPick: (String) -> Unit,
) {
    val c = LocalFlyme.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(top = 30.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AiGlowDot(size = 26, active = busy)
            Spacer(Modifier.width(9.dp))
            Text(
                "Flyme Music AI 助手", fontSize = 13.sp, lineHeight = 17.sp,
                fontWeight = FontWeight.SemiBold, color = c.ink2,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "想听点什么？", fontSize = 33.sp, lineHeight = 40.sp,
            fontWeight = FontWeight.Bold, color = c.ink,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "找歌、建歌单、聊歌词，或者按你的品味挑几首。\n直接说就行，歌曲都来自真实音源。",
            fontSize = 15.sp, lineHeight = 22.sp, color = c.ink2,
        )

        Spacer(Modifier.height(28.dp))
        Text(
            "试试这样说", fontSize = 21.sp, lineHeight = 27.sp,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
        Spacer(Modifier.height(12.dp))
        val suggestions = listOf(
            Icons.Outlined.Nightlight to "推荐一些适合晚上听的歌",
            Icons.Outlined.FavoriteBorder to "找一些和《晴天》类似的音乐",
            Icons.Outlined.QueueMusic to "建一个周杰伦情歌歌单，20 首",
            Icons.Outlined.AutoAwesome to "我现在想听伤感的歌，帮我挑挑",
        )
        FlymeCard(Modifier.fillMaxWidth()) {
            Column {
                suggestions.forEachIndexed { index, (icon, text) ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable(enabled = !busy) { onPick(text) }
                            .padding(horizontal = 16.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(38.dp).clip(RoundedCornerShape(11.dp))
                                .background(c.inset),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(icon, null, tint = c.ink, modifier = Modifier.size(19.dp))
                        }
                        Spacer(Modifier.width(13.dp))
                        Text(
                            text, fontSize = 15.sp, lineHeight = 20.sp, color = c.ink,
                            modifier = Modifier.weight(1f),
                        )
                        Text("›", fontSize = 20.sp, lineHeight = 24.sp, color = c.ink3)
                    }
                    if (index < suggestions.lastIndex) {
                        Box(
                            Modifier.fillMaxWidth().padding(start = 67.dp, end = 16.dp)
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
    val engine = vm.ai
    val clipboard = LocalClipboardManager.current
    if (msg.role == "user") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                Modifier.widthIn(max = 300.dp)
                    .clip(RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp))
                    .background(c.ink)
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
                                "图片", fontSize = 12.sp, lineHeight = 15.sp,
                                color = if (c.dark) Color(0xFF111114) else Color.White.copy(alpha = 0.75f),
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                    }
                    if (msg.text.isNotBlank()) {
                        Text(
                            msg.text, fontSize = 15.sp, lineHeight = 21.sp,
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
                Text(msg.toolStatus!!, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
            }
            Spacer(Modifier.height(10.dp))
        }
        val streaming = busy && isLast
        if (msg.text.isNotBlank() || streaming) {
            SelectionContainer {
                MarkdownText(msg.text, streaming = streaming)
            }
        }
        msg.preview?.let {
            Spacer(Modifier.height(14.dp))
            AiPlaylistPreviewCard(vm, msg)
        }
        msg.pending?.let { pending ->
            Spacer(Modifier.height(14.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    Text(
                        pending.title, fontSize = 16.sp, lineHeight = 21.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        pending.tracks.take(5).joinToString("、") { "《${it.name}》" } +
                            if (pending.tracks.size > 5) " 等 ${pending.tracks.size} 首" else "",
                        fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
                    )
                    Spacer(Modifier.height(14.dp))
                    if (pending.done) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Check, null, tint = c.emerald, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("已完成", fontSize = 14.sp, lineHeight = 18.sp, color = c.emerald)
                        }
                    } else {
                        InkPillButton("确认") { engine.confirmPending(msg) }
                    }
                }
            }
        }
        if (msg.tracks.isNotEmpty() && msg.preview == null) {
            Spacer(Modifier.height(14.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(vertical = 6.dp)) {
                    msg.tracks.take(12).forEachIndexed { index, track ->
                        AiTrackRow(
                            vm = vm, track = track,
                            isFavorite = track.key in favoriteKeys,
                            onPlay = { vm.player.playClicked(msg.tracks, track, index) },
                        )
                        if (index < minOf(msg.tracks.size, 12) - 1) {
                            Box(
                                Modifier.fillMaxWidth().padding(start = 79.dp, end = 16.dp)
                                    .height(0.5.dp).background(c.hairline),
                            )
                        }
                    }
                }
            }
            Row(
                Modifier.padding(top = 10.dp),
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
                        if (!busy) engine.send("换一批推荐，不要刚才那些")
                    }
                    AiMiniChip(Icons.Outlined.AutoAwesome, "更多类似") {
                        if (!busy) engine.send("再来一些和刚才推荐类似风格的歌")
                    }
                }
            }
        }
        if (msg.error != null) {
            Spacer(Modifier.height(10.dp))
            Text(msg.error!!, fontSize = 13.sp, lineHeight = 18.sp, color = c.warn)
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
        CoverImage(cover, track.name, 48, 10)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.name, fontSize = 15.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (track.album.isNotBlank()) "${track.artistText} · ${track.album}"
                else track.artistText,
                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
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
                    text = { Text("加入播放队列") },
                    onClick = {
                        showMenu = false
                        vm.player.enqueue(listOf(track))
                        vm.toast("已加入队列")
                    },
                )
                DropdownMenuItem(
                    text = { Text("添加到歌单") },
                    onClick = { showMenu = false; showAddTo = true },
                )
                if (track.albumId.isNotBlank()) {
                    DropdownMenuItem(
                        text = { Text("查看专辑") },
                        onClick = {
                            showMenu = false
                            vm.navigate(Screen.AlbumDetail(track.albumId))
                        },
                    )
                }
                if (track.artistIds.isNotEmpty()) {
                    DropdownMenuItem(
                        text = { Text("查看歌手") },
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
        title = { Text("添加到歌单") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (playlists.isEmpty()) {
                    Text("还没有自建歌单，在下方新建一个。", fontSize = 14.sp, lineHeight = 19.sp)
                }
                playlists.forEach { p ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            vm.store.addToPlaylist(p.id, track)
                            vm.toast("已加入《${p.name}》")
                            onDismiss()
                        }.padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.QueueMusic, null, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("${p.name}（${p.tracks.size} 首）", fontSize = 15.sp, lineHeight = 20.sp)
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = newName, onValueChange = { newName = it },
                    label = { Text("新建歌单名") }, singleLine = true,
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
private fun AiPlaylistPreviewCard(vm: AppViewModel, msg: AiMsg) {
    val c = LocalFlyme.current
    val preview = msg.preview ?: return
    val favorites by vm.store.favorites.collectAsState()
    FlymeCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 6.dp)) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        preview.name, fontSize = 17.sp, lineHeight = 22.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        modifier = Modifier.weight(1f), maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${preview.tracks.size} 首", fontSize = 13.sp, lineHeight = 17.sp,
                        color = c.ink2,
                    )
                }
                if (preview.description.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        preview.description, fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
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
                    fontSize = 13.sp, lineHeight = 17.sp, color = c.ink3,
                    modifier = Modifier.padding(start = 18.dp, top = 6.dp),
                )
            }
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InkPillButton("一键播放") { vm.player.playQueue(preview.tracks, 0) }
                if (preview.savedPlaylistId.isBlank()) {
                    Box(
                        Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
                            .clickable { vm.ai.savePreview(msg) }
                            .padding(horizontal = 22.dp, vertical = 12.dp),
                    ) {
                        Text(
                            "保存歌单", fontSize = 15.sp, lineHeight = 19.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Check, null, tint = c.emerald, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("已保存", fontSize = 14.sp, lineHeight = 18.sp, color = c.emerald)
                    }
                }
            }
        }
    }
}

// ---------------- 轻量 Markdown（正文 16/24，流式光标） ----------------

@Composable
private fun MarkdownText(markdown: String, streaming: Boolean = false) {
    val c = LocalFlyme.current
    // 展示层最后一道清洗：旧历史的乱码尾巴不显示；流式时半截标记/未闭合代码块不闪现
    val cleaned = remember(markdown, streaming) {
        AiTextCleaner.visible(markdown, streaming)
    }
    val transition = rememberInfiniteTransition(label = "cursor")
    val cursorAlpha by transition.animateFloat(
        initialValue = 1f, targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(530, easing = LinearEasing), RepeatMode.Reverse),
        label = "cursorAlpha",
    )
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        var inCode = false
        val codeBuf = StringBuilder()
        val lines = cleaned.lines()
        lines.forEachIndexed { lineIndex, rawLine ->
            val line = rawLine.trimEnd()
            val isLastLine = lineIndex == lines.lastIndex
            fun withCursor(text: AnnotatedString): AnnotatedString =
                if (streaming && isLastLine) {
                    buildAnnotatedString {
                        append(text)
                        withStyle(SpanStyle(color = c.ink.copy(alpha = cursorAlpha))) {
                            append(" ▍")
                        }
                    }
                } else text
            when {
                line.startsWith("```") -> {
                    if (inCode) {
                        Box(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .background(c.inset).padding(14.dp),
                        ) {
                            Text(
                                codeBuf.toString().trimEnd(),
                                fontSize = 13.sp, lineHeight = 18.sp,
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
                    fontSize = 17.sp, lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                line.startsWith("## ") || line.startsWith("# ") -> Text(
                    withCursor(inlineMarkdown(line.removePrefix("## ").removePrefix("# "))),
                    fontSize = 20.sp, lineHeight = 26.sp,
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
                        fontSize = 15.sp, lineHeight = 22.sp, color = c.ink2,
                        modifier = Modifier.weight(1f),
                    )
                }
                line.matches(Regex("""^[-*•]\s+.*""")) -> Row {
                    Text("•", fontSize = 16.sp, lineHeight = 24.sp, color = c.ink2)
                    Spacer(Modifier.width(9.dp))
                    Text(
                        withCursor(inlineMarkdown(line.replace(Regex("""^[-*•]\s+"""), ""))),
                        fontSize = 16.sp, lineHeight = 24.sp, color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                }
                line.matches(Regex("""^\d+[.、]\s+.*""")) -> Row {
                    Text(
                        line.substringBefore(" ").substringBefore("、") + ".",
                        fontSize = 16.sp, lineHeight = 24.sp, color = c.ink2,
                    )
                    Spacer(Modifier.width(9.dp))
                    Text(
                        withCursor(inlineMarkdown(line.replace(Regex("""^\d+[.、]\s+"""), ""))),
                        fontSize = 16.sp, lineHeight = 24.sp, color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                }
                else -> Text(
                    withCursor(inlineMarkdown(line)),
                    fontSize = 16.sp, lineHeight = 24.sp, color = c.ink,
                )
            }
        }
        if (streaming && cleaned.isBlank()) {
            Text(
                "▍", fontSize = 16.sp, lineHeight = 24.sp,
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
                SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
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
                .padding(horizontal = 16.dp).padding(bottom = 36.dp),
        ) {
            Text(
                "选择模型", fontSize = 21.sp, lineHeight = 27.sp,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "云端助手打开就能用；也可以接入你自己的模型，Key 只加密保存在这台手机里。",
                fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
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
                                    engine.aiStore.setActive(cfg.id)
                                    scope.launch { engine.refreshConnState() }
                                    onDismiss()
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(38.dp).clip(RoundedCornerShape(11.dp))
                                    .background(c.inset),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    if (cfg.builtin) Icons.Outlined.CloudDone
                                    else Icons.Outlined.AutoAwesome,
                                    null, tint = c.ink, modifier = Modifier.size(19.dp),
                                )
                            }
                            Spacer(Modifier.width(13.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    cfg.name, fontSize = 15.sp, lineHeight = 20.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                                Text(
                                    when {
                                        cfg.builtin -> "无需设置，打开就能聊"
                                        cfg.modelId.isNotBlank() -> cfg.modelId
                                        else -> "还没选模型，点右侧完成设置"
                                    } + if (usage.third > 0) " · 已聊 ${usage.third} 次" else "",
                                    fontSize = 12.sp, lineHeight = 15.sp, color = c.ink2,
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
                                Modifier.fillMaxWidth().padding(start = 67.dp, end = 16.dp)
                                    .height(0.5.dp).background(c.hairline),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(28.dp))
            Text(
                "接入自己的模型", fontSize = 21.sp, lineHeight = 27.sp,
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
                                .padding(horizontal = 16.dp, vertical = 15.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                preset.name, fontSize = 15.sp, lineHeight = 20.sp,
                                color = c.ink, modifier = Modifier.weight(1f),
                            )
                            Text(
                                if (preset.id == "ollama") "本地运行，免 Key"
                                else "填 Key 自动选模型",
                                fontSize = 12.sp, lineHeight = 15.sp, color = c.ink3,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("›", fontSize = 20.sp, lineHeight = 24.sp, color = c.ink3)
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

            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "让助手了解我的品味", fontSize = 15.sp, lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Text(
                            "参考你的收藏和听歌记录来推荐；关掉后不再参考",
                            fontSize = 12.sp, lineHeight = 15.sp, color = c.ink2,
                        )
                    }
                    Switch(
                        checked = profileOn,
                        onCheckedChange = {
                            profileOn = it
                            engine.aiStore.profileEnabled = it
                        },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = c.ink,
                            checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "隐私：Key 加密保存在本机，不会上传到我们的服务器；对话记录也只存在本机。",
                fontSize = 12.sp, lineHeight = 17.sp, color = c.ink3,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }

    editing?.let { cfg ->
        AiModelEditSheet(
            vm = vm, initial = cfg,
            onDismiss = { editing = null },
            onSaved = { saved, apiKey ->
                engine.aiStore.upsertConfig(saved, apiKey)
                engine.aiStore.setActive(saved.id)
                editing = null
                scope.launch { engine.refreshConnState() }
                vm.toast("已切换到 ${saved.name}")
                onDismiss()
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
    var name by remember { mutableStateOf(initial.name) }
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var modelId by remember { mutableStateOf(initial.modelId) }
    var apiKey by remember { mutableStateOf("") }
    val storedKey = remember { vm.ai.aiStore.keys.get(initial.id) }
    var temperature by remember { mutableFloatStateOf(initial.temperature.toFloat()) }
    var stream by remember { mutableStateOf(initial.stream) }
    var tools by remember { mutableStateOf(initial.tools) }
    var vision by remember { mutableStateOf(initial.vision) }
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
                .padding(horizontal = 16.dp).padding(bottom = 36.dp),
        ) {
            Text(
                if (initial.builtin) "云端助手" else initial.name,
                fontSize = 21.sp, lineHeight = 27.sp,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (initial.builtin) "已经为你准备好，不用做任何设置，打开就能聊。"
                else "填好 Key，模型列表会自动拉取，点选一个就能用。",
                fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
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
                                "模型", fontSize = 15.sp, lineHeight = 20.sp, color = c.ink2,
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
                                    fontSize = 15.sp, lineHeight = 20.sp,
                                    fontWeight = if (modelId.isNotBlank()) FontWeight.SemiBold
                                    else FontWeight.Normal,
                                    color = if (modelId.isNotBlank()) c.ink else c.ink3,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                when {
                                    fetching -> Text(
                                        "正在向服务商确认可用模型",
                                        fontSize = 12.sp, lineHeight = 15.sp, color = c.ink3,
                                    )
                                    fetchError != null -> Text(
                                        fetchError!!, fontSize = 12.sp, lineHeight = 15.sp,
                                        color = c.warn,
                                    )
                                    fetchedModels.isNotEmpty() -> Text(
                                        "已获取 ${fetchedModels.size} 个模型，点选即可",
                                        fontSize = 12.sp, lineHeight = 15.sp, color = c.emerald,
                                    )
                                }
                            }
                            if (fetching) {
                                CircularProgressIndicator(
                                    Modifier.size(17.dp), color = c.ink, strokeWidth = 2.dp,
                                )
                            } else if (fetchedModels.isNotEmpty()) {
                                Text("›", fontSize = 20.sp, lineHeight = 24.sp, color = c.ink3)
                            }
                        }
                        if (fetchError != null && !fetching) {
                            Row(
                                Modifier.padding(bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Text(
                                    "重新获取", fontSize = 13.sp, lineHeight = 17.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                    modifier = Modifier.clickable { fetchNow() },
                                )
                                Text(
                                    "手动填写模型名", fontSize = 13.sp, lineHeight = 17.sp,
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
                    fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )

                Spacer(Modifier.height(20.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .clickable { showAdvanced = !showAdvanced }
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "更多设置", fontSize = 15.sp, lineHeight = 20.sp,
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
                                        "回答的随意程度", fontSize = 15.sp, lineHeight = 20.sp,
                                        color = c.ink, modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "%.1f".format(temperature),
                                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                                    )
                                }
                                Slider(
                                    value = temperature, onValueChange = { temperature = it },
                                    valueRange = 0f..1.5f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = c.ink, activeTrackColor = c.ink,
                                        inactiveTrackColor = c.inset,
                                    ),
                                )
                                Row(Modifier.fillMaxWidth()) {
                                    Text(
                                        "更稳妥", fontSize = 12.sp, lineHeight = 15.sp,
                                        color = c.ink3, modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "更有想象力", fontSize = 12.sp, lineHeight = 15.sp,
                                        color = c.ink3,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (testResult != null) {
                Spacer(Modifier.height(14.dp))
                Text(
                    testResult!!, fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onDelete != null) {
                    Box(
                        Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
                            .clickable { onDelete() }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Text(
                            "删除", fontSize = 15.sp, lineHeight = 19.sp,
                            fontWeight = FontWeight.SemiBold, color = c.warn,
                        )
                    }
                }
                if (!initial.builtin) {
                    Box(
                        Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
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
                            fontSize = 15.sp, lineHeight = 19.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                InkPillButton(if (initial.builtin) "就用它" else "保存并使用") {
                    when {
                        initial.builtin -> onSaved(draft(), null)
                        baseUrl.isBlank() -> vm.toast("先填接口地址")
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
        Modifier.fillMaxWidth().padding(vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, fontSize = 15.sp, lineHeight = 20.sp, color = c.ink2,
            modifier = Modifier.width(76.dp),
        )
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    placeholder, fontSize = 15.sp, lineHeight = 20.sp, color = c.ink3,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value, onValueChange = onChange,
                textStyle = androidx.compose.ui.text.TextStyle(
                    fontSize = 15.sp, lineHeight = 20.sp, color = c.ink,
                ),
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
        Modifier.fillMaxWidth().padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, fontSize = 15.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
            Text(body, fontSize = 12.sp, lineHeight = 15.sp, color = c.ink2)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = c.ink,
                checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
            ),
        )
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
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 30.dp),
        ) {
            Text(
                "选择模型", fontSize = 21.sp, lineHeight = 27.sp,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "共 ${models.size} 个可用模型，点一个就行",
                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(14.dp))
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
                            "搜索模型", fontSize = 15.sp, lineHeight = 20.sp, color = c.ink3,
                        )
                    }
                    BasicTextField(
                        value = query, onValueChange = { query = it },
                        textStyle = androidx.compose.ui.text.TextStyle(
                            fontSize = 15.sp, lineHeight = 20.sp, color = c.ink,
                        ),
                        cursorBrush = SolidColor(c.ink),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            if (filtered.isEmpty()) {
                Text(
                    "没有匹配的模型，换个关键词试试",
                    fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 18.dp),
                )
            } else {
                FlymeCard(Modifier.fillMaxWidth()) {
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(filtered, key = { it }) { model ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { onPick(model) }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    model, fontSize = 15.sp, lineHeight = 20.sp,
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
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 34.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "对话历史", fontSize = 21.sp, lineHeight = 27.sp,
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
                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(16.dp))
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
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        conv.title, fontSize = 15.sp, lineHeight = 20.sp,
                                        fontWeight = FontWeight.SemiBold, color = c.ink,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${conv.messages.size} 条消息 · " +
                                            java.text.SimpleDateFormat(
                                                "MM-dd HH:mm", java.util.Locale.CHINA,
                                            ).format(java.util.Date(conv.updatedAt)),
                                        fontSize = 12.sp, lineHeight = 15.sp, color = c.ink2,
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
            title = { Text("重命名对话") },
            text = {
                OutlinedTextField(
                    value = renameText, onValueChange = { renameText = it },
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
                .shadow(
                    if (on) 10.dp else 3.dp, CircleShape,
                    ambientColor = Color(0x1F111114), spotColor = Color(0x1F111114),
                )
                .clip(CircleShape)
                .background(if (on) c.inkBrush() else c.glassBrush())
                .border(0.5.dp, c.highlightBorderBrush(), CircleShape),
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
                "对话", fontSize = 21.sp, lineHeight = 27.sp,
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
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                        ) {
                            Text(
                                conv.title, fontSize = 15.sp, lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${conv.messages.size} 条消息",
                                fontSize = 12.sp, lineHeight = 15.sp, color = c.ink2,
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
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 34.dp),
        ) {
            Text(
                "长期记忆", fontSize = 21.sp, lineHeight = 27.sp,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "助手会记住你的偏好，跨对话生效。只保存在这台手机里，可随时删除。",
                fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "启用长期记忆", fontSize = 15.sp, lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Text(
                            "关掉后不再参考，也不再记新的",
                            fontSize = 12.sp, lineHeight = 15.sp, color = c.ink2,
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = {
                            enabled = it
                            engine.aiStore.memory.enabled = it
                        },
                        modifier = Modifier.a11yLabel(
                            "启用长期记忆", if (enabled) "已开启" else "已关闭",
                        ),
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = c.ink,
                            checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = draft, onValueChange = { draft = it },
                    label = { Text("手动添加一条偏好") },
                    placeholder = { Text("如：睡前喜欢听钢琴曲") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                InkPillButton("添加") {
                    if (draft.isNotBlank()) {
                        val added = engine.aiStore.memory.add(draft.trim(), "manual")
                        vm.toast(if (added) "已记住" else "这条已经记过了")
                        draft = ""
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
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
                                        entry.text, fontSize = 15.sp, lineHeight = 20.sp,
                                        color = c.ink,
                                    )
                                    Text(
                                        entry.sourceLabel +
                                            if (entry.hits > 1) " · 提到 ${entry.hits} 次" else "",
                                        fontSize = 12.sp, lineHeight = 15.sp, color = c.ink2,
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
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "共 ${entries.size} 条",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        Text(
                            "重新提炼", fontSize = 14.sp, lineHeight = 18.sp, color = c.ink,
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
                            "清空全部", fontSize = 14.sp, lineHeight = 18.sp, color = c.warn,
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
            title = { Text("清空长期记忆") },
            text = { Text("助手会忘掉记住的全部偏好，收藏和听歌记录不受影响。确定吗？") },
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
