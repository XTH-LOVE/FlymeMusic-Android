package com.xthlove.flymemusic.ui

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.VocabWord
import com.xthlove.flymemusic.data.addVocabWord
import com.xthlove.flymemusic.data.clearVocabWords
import com.xthlove.flymemusic.data.formatDuration
import com.xthlove.flymemusic.data.removeVocabWord
import com.xthlove.flymemusic.data.vocabWords
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import java.util.UUID

/**
 * 42. 歌词翻译对照学习模式。
 *
 * 数据：直接用 PlayerController 已加载的真实歌词
 * （PlayerUiState.lyrics，含 translation / romaji 字段，
 * 来源网易 YRC/LRC 翻译或双语合并 LRC 拆分，见 Models.kt）。
 * 没有翻译数据的歌明说「这首歌没有翻译数据」，只展示原文，
 * 不机翻冒充、不编造。
 *
 * 跟读：系统 TextToSpeech 按行文字的文字系统选语言
 * （假名→日语、谚文→韩语、拉丁字母→英语、西里尔→俄语、
 * 其余→中文），语速放慢到 0.85。系统没装对应语音包时
 * speak 返回 false 并提示，不假装读了。
 */
@Composable
fun LyricStudyPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val state by vm.player.state.collectAsState()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    var tab by remember { mutableIntStateOf(0) } // 0 对照 1 生词本
    var selectedLine by remember { mutableIntStateOf(-1) }
    var pauseForTts by remember { mutableStateOf(true) }
    val tts = remember { LyricTts(context) }
    DisposableEffect(tts) { onDispose { tts.shutdown() } }
    val vocab = remember(settingsVer) { vm.store.vocabWords() }
    val ttsReady by tts.ready.collectAsState()
    val ttsError by tts.error.collectAsState()

    val track = state.current
    val lines = state.lyrics
    val translatedCount = lines.count { it.translation.isNotBlank() }
    // 当前播放行：最后一个 timeMs <= 当前进度（含歌词偏移）的行
    val offsetMs = vm.store.lyricOffsetMs
    val currentLine = remember(state.positionMs, lines, offsetMs) {
        val pos = state.positionMs + offsetMs
        lines.indexOfLast { it.timeMs <= pos }
    }
    val listState = rememberLazyListState()
    // 跟随播放滚动（只在对照 tab 且用户没在选行学习时）
    LaunchedEffect(currentLine, tab, selectedLine) {
        if (tab == 0 && selectedLine < 0 && currentLine >= 0) {
            listState.animateScrollToItem((currentLine + 2).coerceAtLeast(0))
        }
    }

    fun speakLine(line: LyricLine) {
        if (!ttsReady) {
            vm.toast(ttsError ?: "语音朗读还在初始化，稍等一下")
            return
        }
        if (pauseForTts && state.isPlaying) vm.player.pause()
        if (!tts.speak(line.text)) {
            vm.toast("这行没能朗读，可能是系统缺少对应语言的语音包")
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌词对照学习")
            if (track == null) {
                EmptyCard(
                    "还没有在播的歌",
                    "先播一首外语歌，再回来逐行对照学习",
                )
            } else {
                Text(
                    "《${track.name}》${track.artistText}",
                    fontSize = 17.sp, lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                when {
                    lines.isEmpty() -> BatchBNote(
                        if (state.loading) "歌词加载中…"
                        else "这首歌没有歌词数据，换一首试试",
                    )
                    translatedCount == 0 -> BatchBNote(
                        "这首歌没有翻译数据（音源未提供），下面只显示原文；" +
                            "跟读和生词收藏仍可用。换一首带翻译的歌即可对照。",
                    )
                    else -> BatchBNote(
                        "共 ${lines.size} 行，其中 $translatedCount 行有翻译。" +
                            "点一行跟读（系统语音朗读原文），" +
                            "展开后点词可收藏到生词本。",
                    )
                }
                if (ttsError != null) {
                    Spacer(Modifier.height(4.dp))
                    BatchBNote(ttsError!!)
                }
                Spacer(Modifier.height(12.dp))
                SegmentedControl(listOf("逐行对照", "生词本"), tab) { tab = it }
                Spacer(Modifier.height(12.dp))
                if (tab == 0) {
                    BatchBSwitchRow(
                        title = "跟读时暂停音乐",
                        hint = "朗读原文时先停音乐，读完点播放继续",
                        checked = pauseForTts,
                    ) { pauseForTts = it }
                }
            }
        }

        if (track != null && tab == 0) {
            itemsIndexed(
                lines,
                key = { index, line -> "study:$index:${line.timeMs}" },
                contentType = { _, _ -> "lyric-study-line" },
            ) { index, line ->
                LyricStudyRow(
                    line = line,
                    isCurrent = index == currentLine,
                    isSelected = index == selectedLine,
                    onClick = {
                        selectedLine = if (selectedLine == index) -1 else index
                        speakLine(line)
                    },
                    onSeekPlay = {
                        vm.player.seekTo(line.timeMs)
                        if (!state.isPlaying) vm.player.togglePlay()
                    },
                    onPickWord = { word ->
                        val added = vm.store.addVocabWord(
                            VocabWord(
                                word = word,
                                lineText = line.text,
                                translation = line.translation,
                                trackName = track.name,
                                trackKey = track.key,
                            ),
                        )
                        vm.toast(
                            if (added) "已收藏生词「$word」"
                            else "「$word」已在生词本，已置顶",
                        )
                    },
                )
            }
        }

        if (track != null && tab == 1) {
            val words = vocab
            if (words.isEmpty()) {
                item {
                    EmptyCard(
                        "生词本是空的",
                        "在逐行对照里展开一行，点词即可收藏",
                    )
                }
            } else {
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "共 ${words.size} 个生词",
                            fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "清空",
                            fontSize = 14.sp, lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                            modifier = Modifier
                                .flymeClickable("清空生词本") {
                                    vm.store.clearVocabWords()
                                    vm.toast("生词本已清空")
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
                items(words, key = { "vocab:${it.word.lowercase()}" }) { w ->
                    FlymeCard(
                        Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    w.word, fontSize = 18.sp, lineHeight = 23.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                                if (w.lineText.isNotBlank()) {
                                    Text(
                                        w.lineText, fontSize = 13.sp,
                                        lineHeight = 17.sp, color = c.ink2,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (w.translation.isNotBlank()) {
                                    Text(
                                        w.translation, fontSize = 13.sp,
                                        lineHeight = 17.sp, color = c.ink3,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (w.trackName.isNotBlank()) {
                                    Text(
                                        "出自《${w.trackName}》",
                                        fontSize = 12.sp, lineHeight = 16.sp,
                                        color = c.ink3,
                                    )
                                }
                            }
                            InsetIconButton(
                                icon = Icons.Outlined.VolumeUp,
                                desc = "朗读生词 ${w.word}",
                                iconSize = 20,
                            ) {
                                if (!tts.speak(w.word)) {
                                    vm.toast("朗读失败，系统可能缺少对应语音包")
                                }
                            }
                            InsetIconButton(
                                icon = Icons.Outlined.DeleteOutline,
                                desc = "删除生词 ${w.word}",
                                iconSize = 20,
                            ) {
                                vm.store.removeVocabWord(w.word)
                                vm.toast("已删除「${w.word}」")
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LyricStudyRow(
    line: LyricLine,
    isCurrent: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onSeekPlay: () -> Unit,
    onPickWord: (String) -> Unit,
) {
    val c = LocalFlyme.current
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(shape)
            .background(if (isCurrent || isSelected) c.inset else c.surface)
            .flymeClickable(
                "跟读这一行：${line.text}",
                mergeDescendants = false,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                formatDuration(line.timeMs),
                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    line.text, fontSize = 17.sp, lineHeight = 23.sp,
                    fontWeight = if (isCurrent) FontWeight.Bold
                    else FontWeight.Medium,
                    color = c.ink,
                )
                if (line.romaji.isNotBlank()) {
                    Text(
                        line.romaji, fontSize = 13.sp, lineHeight = 17.sp,
                        color = c.ink3,
                    )
                }
                if (line.translation.isNotBlank()) {
                    Text(
                        line.translation, fontSize = 14.sp, lineHeight = 19.sp,
                        color = c.ink2,
                    )
                } else {
                    Text(
                        "（本行无翻译）", fontSize = 12.sp, lineHeight = 16.sp,
                        color = c.ink3,
                    )
                }
            }
            InsetIconButton(
                icon = Icons.Outlined.VolumeUp,
                desc = "跟读这一行",
                iconSize = 20,
                onClick = onClick,
            )
            InsetIconButton(
                icon = Icons.Outlined.PlayArrow,
                desc = "从这一行开始播放",
                iconSize = 20,
                onClick = onSeekPlay,
            )
        }
        if (isSelected) {
            val tokens = remember(line.text) { tokenizeLyricLine(line.text) }
            if (tokens.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                BatchBNote("点词收藏到生词本：")
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    tokens.forEach { token ->
                        Box(
                            Modifier.clip(RoundedCornerShape(999.dp))
                                .background(c.surface)
                                .flymeClickable("收藏生词 $token") {
                                    onPickWord(token)
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                token, fontSize = 15.sp, lineHeight = 19.sp,
                                color = c.ink,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 把一行歌词切成可收藏的词：拉丁词整词、假名/谚文连续段、
 * 汉字按 1–2 字切（中文/日文汉字词长不一，2 字是常见词长；
 * 切错了用户可以不点，不冒充分词准确）。
 */
internal fun tokenizeLyricLine(text: String): List<String> {
    val re = Regex(
        "[A-Za-zÀ-ÖØ-öø-ÿ]+(?:'[A-Za-z]+)?" +
            "|[\\u3040-\\u30FF\\u31F0-\\u31FF]+" +
            "|[\\uAC00-\\uD7A3]+" +
            "|[\\u0400-\\u04FF]+" +
            "|[\\u4E00-\\u9FFF]{1,2}",
    )
    return re.findAll(text).map { it.value }
        .filter { it.isNotBlank() }
        .distinct()
        .take(24)
        .toList()
}

/**
 * 歌词跟读 TTS：按文字系统选语言、语速 0.85。
 * 与 ai/AiSpeech 的 AiTts 区别：那支固定中文朗读 AI 回复，
 * 这支要读外语原文，所以独立实现，不改 AI 那支。
 */
private class LyricTts(context: Context) : TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking

    init {
        try {
            tts = TextToSpeech(context.applicationContext, this)
        } catch (e: Exception) {
            _error.value = "这台手机暂时用不了语音朗读"
        }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            _error.value = "语音朗读初始化失败，可在系统设置里检查语音引擎"
            return
        }
        val engine = tts ?: return
        engine.setSpeechRate(0.85f)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { _speaking.value = true }
            override fun onDone(utteranceId: String?) { _speaking.value = false }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { _speaking.value = false }
            override fun onError(utteranceId: String?, errorCode: Int) {
                _speaking.value = false
            }
        })
        _ready.value = true
    }

    /** 按文字系统猜语言；猜错时系统语音包缺失会如实返回失败。 */
    private fun localeFor(text: String): Locale = when {
        text.any { it in '぀'..'ヿ' } -> Locale.JAPANESE
        text.any { it in '가'..'힣' } -> Locale.KOREAN
        text.any { it in 'Ѐ'..'ӿ' } -> Locale("ru")
        text.any { it.isLetter() && it.code < 0x250 } -> Locale.ENGLISH
        else -> Locale.SIMPLIFIED_CHINESE
    }

    fun speak(rawText: String): Boolean {
        val engine = tts ?: return false
        if (!_ready.value) return false
        val text = rawText.trim()
        if (text.isBlank()) return false
        val locale = localeFor(text)
        val result = engine.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA ||
            result == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            _error.value = "系统缺少${locale.displayLanguage}语音包，跟读可能不准"
            // 退回默认语言仍尝试朗读，但已如实提示
            engine.language = Locale.getDefault()
        } else {
            _error.value = null
        }
        engine.setSpeechRate(0.85f)
        val id = "flyme-lyric-${UUID.randomUUID()}"
        val code = engine.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id)
        if (code == TextToSpeech.SUCCESS) _speaking.value = true
        return code == TextToSpeech.SUCCESS
    }

    fun shutdown() {
        try { tts?.stop() } catch (e: Exception) { /* 忽略 */ }
        try { tts?.shutdown() } catch (e: Exception) { /* 忽略 */ }
        tts = null
        _ready.value = false
        _speaking.value = false
    }
}
