package com.xthlove.flymemusic.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.ai.PoemTts
import com.xthlove.flymemusic.data.LyricLine
import kotlinx.coroutines.launch

/**
 * 33 AI 朗读歌词成诗：
 * - 当前歌词经 AI（AiEngine.oneShotText，复用用户模型配置）改写成诗；
 * - 诗或歌词原文都可 TTS 朗读，语速/音调可调并持久化；
 * - 无模型/模型失败时如实报错并提供原文朗读兜底，不把原文
 *   冒充 AI 诗作；
 * - 朗读时自动压低音乐音量（ducking），读完/停止恢复。
 */
private val POEM_STYLES = listOf("现代诗", "古风", "短诗")
private val CREDIT_RE = Regex(
    "^(作词|作曲|编曲|制作人?|出品|发行|录音|混音|母带|OP|SP|词|曲)\\s*[:：]",
)

private fun cleanLyricLines(lines: List<LyricLine>): List<String> =
    lines.map { it.text.trim() }
        .filter { it.isNotBlank() && !CREDIT_RE.containsMatchIn(it) }

@Composable
fun LyricPoemPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val store = rememberBatch3BEngines(vm)
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val playerState by vm.player.state.collectAsState()
    val prefsVer by store.prefsVersion.collectAsState()
    val current = playerState.current

    val tts = remember { PoemTts(context) }
    val ttsReady by tts.ready.collectAsState()
    val speaking by tts.speaking.collectAsState()
    val ttsError by tts.error.collectAsState()
    val currentLine by tts.currentLine.collectAsState()

    var rate by remember(prefsVer) { mutableStateOf(store.poemRate) }
    var pitch by remember(prefsVer) { mutableStateOf(store.poemPitch) }
    LaunchedEffect(rate, pitch) {
        tts.setRate(rate)
        tts.setPitch(pitch)
    }
    // 朗读时压低音乐，读完恢复（与 AI 陪听串场同一 ducking 通道）
    LaunchedEffect(speaking) {
        vm.player.setDuckFactor(if (speaking) 0.22f else 1f)
    }
    DisposableEffect(tts) {
        onDispose {
            tts.shutdown()
            vm.player.setDuckFactor(1f)
        }
    }

    // 歌词：优先播放器已加载的；没有就现拉（网易 YRC 优先，同播放器口径）
    var fetchedLines by remember(current?.key) { mutableStateOf<List<LyricLine>>(emptyList()) }
    var lyricLoading by remember(current?.key) {
        mutableStateOf(current != null && playerState.lyrics.isEmpty())
    }
    LaunchedEffect(current?.key, playerState.lyrics.isEmpty()) {
        val track = current ?: return@LaunchedEffect
        if (playerState.lyrics.isNotEmpty() || fetchedLines.isNotEmpty()) return@LaunchedEffect
        lyricLoading = true
        fetchedLines = try {
            if (track.source == "netease") {
                val yrc = try {
                    vm.netease.lyricYrc(track.lyricId)
                } catch (_: Exception) { emptyList() }
                if (yrc.isNotEmpty()) yrc else vm.gd.lyric(track)
            } else vm.gd.lyric(track)
        } catch (_: Exception) { emptyList() }
        lyricLoading = false
    }
    val lyricLines = remember(playerState.lyrics, fetchedLines) {
        cleanLyricLines(playerState.lyrics.ifEmpty { fetchedLines })
    }

    var styleIndex by remember { mutableStateOf(0) }
    var poem by remember(current?.key) { mutableStateOf("") }
    var poemModel by remember(current?.key) { mutableStateOf("") }
    var aiBusy by remember { mutableStateOf(false) }
    var aiError by remember(current?.key) { mutableStateOf<String?>(null) }
    // 正在朗读的是诗还是原文（高亮行对齐用）
    var readingPoem by remember { mutableStateOf(false) }

    fun rewriteToPoem() {
        val track = current ?: return
        if (aiBusy || lyricLines.isEmpty()) return
        aiBusy = true
        aiError = null
        val style = POEM_STYLES[styleIndex]
        val styleGuide = when (style) {
            "古风" -> "改写成古风诗词：五言或七言为主，可分上下阕，保留原歌词的意象与情感，不要生僻字堆砌。"
            "短诗" -> "改写成一首短诗：不超过 8 行，每行短促有力，像俳句一样留白。"
            else -> "改写成现代诗：分行分节，意象鲜明，保留原歌词的核心情感与关键意象，不要逐句翻译腔。"
        }
        scope.launch {
            val result = vm.ai.oneShotText(
                system = "你是诗人。把用户给的歌词改写成诗。$styleGuide" +
                    "只输出诗本身（可带一个标题行），不要解释、不要前言后记、不要 Markdown 符号。",
                user = "歌曲：《${track.name}》- ${track.artistText}\n歌词：\n" +
                    lyricLines.take(60).joinToString("\n"),
                maxTokens = 800,
                timeoutMs = 40_000,
            )
            aiBusy = false
            if (result.text.isNullOrBlank()) {
                aiError = result.error.ifBlank { "模型没有返回内容" }
            } else {
                poem = result.text.trim()
                poemModel = result.modelName
            }
        }
    }

    fun speak(lines: List<String>, isPoem: Boolean) {
        if (speaking) {
            tts.stop()
            return
        }
        readingPoem = isPoem
        if (!tts.speakLines(lines)) {
            vm.toast(
                when {
                    !ttsReady -> "语音朗读还没准备好，稍等一下再点"
                    lines.isEmpty() -> "没有可朗读的文本"
                    else -> ttsError ?: "朗读启动失败"
                },
            )
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌词成诗")
            if (current == null) {
                EmptyState(
                    "先播放一首歌",
                    "播放任意歌曲后回来，这里会把它的歌词改写成诗并朗读给你听。",
                    icon = Icons.Outlined.MenuBook,
                )
                return@item
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                CoverImage(playerState.coverUrl.ifBlank { current.coverUrl }, current.name, 56, 14)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        current.name, fontSize = 18.sp, lineHeight = 23.sp,
                        fontWeight = FontWeight.Bold, color = c.ink,
                    )
                    Text(
                        "${current.artistText} · 歌词 ${lyricLines.size} 行",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))

            when {
                lyricLoading && lyricLines.isEmpty() -> LoadingCard("正在拉歌词…")
                lyricLines.isEmpty() -> EmptyState(
                    "这首歌没有歌词",
                    "音源没有返回歌词文本，没法改写或朗读。换一首有歌词的歌试试。",
                    icon = Icons.Outlined.MenuBook,
                )
                else -> {
                    // 风格 + 改写
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                "改写风格", fontSize = 16.sp, lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Spacer(Modifier.height(10.dp))
                            SegmentedControl(POEM_STYLES, styleIndex) { styleIndex = it }
                            Spacer(Modifier.height(14.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                InkPillButton(
                                    when {
                                        aiBusy -> "AI 改写中…"
                                        poem.isBlank() -> "AI 改写成诗"
                                        else -> "换一首诗"
                                    },
                                ) { rewriteToPoem() }
                                if (aiBusy) {
                                    CircularProgressIndicator(
                                        Modifier.size(20.dp),
                                        color = c.ink2, strokeWidth = 2.dp,
                                    )
                                }
                            }
                            if (aiError != null) {
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "AI 改写没成功：$aiError。" +
                                        "可以检查 AI 助手里的模型配置，或直接朗读歌词原文（下面按钮），" +
                                        "原文朗读不会冒充诗作。",
                                    fontSize = 13.sp, lineHeight = 17.sp, color = c.warn,
                                )
                            }
                        }
                    }

                    // 诗作
                    if (poem.isNotBlank()) {
                        Spacer(Modifier.height(14.dp))
                        FlymeCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(20.dp)) {
                                poem.lines().forEachIndexed { i, line ->
                                    val active = speaking && readingPoem && i == currentLine
                                    Text(
                                        line.ifBlank { " " },
                                        fontSize = 17.sp, lineHeight = 27.sp,
                                        fontWeight = if (active) FontWeight.Bold
                                            else FontWeight.Normal,
                                        color = if (active) c.emerald else c.ink,
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    InkPillButton(
                                        if (speaking && readingPoem) "停止朗读" else "朗读这首诗",
                                    ) { speak(poem.lines(), isPoem = true) }
                                    Box(
                                        Modifier.height(48.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(c.inset)
                                            .flymeClickable("复制诗作") {
                                                clipboard.setText(AnnotatedString(poem))
                                                vm.toast("诗已复制")
                                            }
                                            .padding(horizontal = 18.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                Icons.Outlined.ContentCopy, null,
                                                tint = c.ink, modifier = Modifier.size(17.dp),
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                "复制", fontSize = 14.sp, lineHeight = 18.sp,
                                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                            )
                                        }
                                    }
                                }
                                if (poemModel.isNotBlank()) {
                                    Spacer(Modifier.height(8.dp))
                                    Batch3BNote("由 $poemModel 改写 · 朗读用系统语音引擎")
                                }
                            }
                        }
                    }

                    // 原文朗读 + 语速音调
                    Spacer(Modifier.height(14.dp))
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (speaking && !readingPoem) Icons.Outlined.Stop
                                    else Icons.Outlined.RecordVoiceOver,
                                    null, tint = c.ink, modifier = Modifier.size(22.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "朗读歌词原文", fontSize = 16.sp, lineHeight = 20.sp,
                                        fontWeight = FontWeight.SemiBold, color = c.ink,
                                    )
                                    Text(
                                        "不经 AI，逐行读原歌词；无模型时这是兜底读法",
                                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                                    )
                                }
                                InkPillButton(
                                    if (speaking && !readingPoem) "停止" else "朗读",
                                ) { speak(lyricLines, isPoem = false) }
                            }
                            Spacer(Modifier.height(8.dp))
                            Batch3BSliderRow(
                                label = "语速",
                                valueText = "%.2f×".format(rate),
                                value = rate,
                                valueRange = 0.5f..2f,
                                onValueChange = { rate = it },
                                onValueChangeFinished = { store.poemRate = rate },
                            )
                            Batch3BSliderRow(
                                label = "音调",
                                valueText = "%.2f".format(pitch),
                                value = pitch,
                                valueRange = 0.5f..2f,
                                onValueChange = { pitch = it },
                                onValueChangeFinished = { store.poemPitch = pitch },
                            )
                            if (ttsError != null) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    ttsError ?: "",
                                    fontSize = 13.sp, lineHeight = 17.sp, color = c.warn,
                                )
                            }
                        }
                    }

                    // 原文预览（朗读时高亮当前行）
                    Spacer(Modifier.height(14.dp))
                    SectionTitle("歌词原文")
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            lyricLines.take(80).forEachIndexed { i, line ->
                                val active = speaking && !readingPoem && i == currentLine
                                Text(
                                    line,
                                    fontSize = 15.sp, lineHeight = 23.sp,
                                    fontWeight = if (active) FontWeight.Bold
                                        else FontWeight.Normal,
                                    color = if (active) c.emerald else c.ink2,
                                )
                            }
                            if (lyricLines.size > 80) {
                                Text(
                                    "……共 ${lyricLines.size} 行，朗读会读完全部",
                                    fontSize = 13.sp, lineHeight = 17.sp, color = c.ink3,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Batch3BNote(
                "AI 改写复用你在 AI 助手里配置的模型；没配模型或请求失败会明说原因，" +
                    "并可用原文朗读兜底。朗读期间音乐自动压低音量，读完恢复。" +
                    "语速/音调保存在本机。",
            )
        }
    }
}
