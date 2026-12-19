package com.xthlove.flymemusic.ai

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.xthlove.flymemusic.voice.SentenceSplitter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import java.util.UUID

/**
 * 33 歌词朗读专用 TTS：语速/音调可调、逐行排队朗读。
 * 与 AiTts 分开的原因：AiTts 面向 AI 回复（剥 Markdown、固定语速），
 * 这里要保留诗行停顿并让用户调语速音调；互不干扰，各自实例。
 *
 * - 初始化异步：ready=false 时 speak 返回 false，页面如实提示；
 * - 每行一个 utterance，行间靠标点/队列自然停顿；
 * - speaking 状态供页面切换「朗读/停止」并恢复被压低的音乐音量；
 * - 打断：新一轮 speakLines/speakText 或 stop 立刻停旧句，
 *   会话号过滤迟到回调，状态不被旧句误报。系统 TTS 为朗读兜底。
 */
class PoemTts(context: Context) : TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready
    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** 当前朗读到第几行（0 起），-1=未在读；页面高亮当前行。 */
    private val _currentLine = MutableStateFlow(-1)
    val currentLine: StateFlow<Int> = _currentLine

    private var rate = 0.92f
    private var pitch = 1.0f
    private var pendingLines = 0

    /** 当前朗读会话号：打断/新一轮后旧 utterance 回调一律忽略。 */
    @Volatile
    private var activeSession: String? = null

    private fun isActive(utteranceId: String?): Boolean {
        val session = activeSession ?: return false
        return utteranceId?.startsWith("flyme-poem-$session-") == true
    }

    init {
        try {
            tts = TextToSpeech(context.applicationContext, this)
        } catch (_: Exception) {
            _error.value = "这台手机暂时用不了语音朗读"
        }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            _error.value = "语音朗读初始化失败，可在系统设置里检查语音引擎"
            return
        }
        val engine = tts ?: return
        val result = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
        if (result == TextToSpeech.LANG_MISSING_DATA ||
            result == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            engine.language = Locale.getDefault()
            _error.value = "系统缺少中文语音包，朗读可能不自然"
        }
        engine.setSpeechRate(rate)
        engine.setPitch(pitch)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (!isActive(utteranceId)) return
                _speaking.value = true
                utteranceId?.substringAfterLast('-')?.toIntOrNull()?.let {
                    _currentLine.value = it
                }
            }
            override fun onDone(utteranceId: String?) {
                if (!isActive(utteranceId)) return
                pendingLines -= 1
                if (pendingLines <= 0) {
                    _speaking.value = false
                    _currentLine.value = -1
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (!isActive(utteranceId)) return
                pendingLines -= 1
                if (pendingLines <= 0) {
                    _speaking.value = false
                    _currentLine.value = -1
                }
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                onError(utteranceId)
            }
        })
        _ready.value = true
    }

    fun setRate(value: Float) {
        rate = value.coerceIn(0.5f, 2f)
        try { tts?.setSpeechRate(rate) } catch (_: Exception) { }
    }

    fun setPitch(value: Float) {
        pitch = value.coerceIn(0.5f, 2f)
        try { tts?.setPitch(pitch) } catch (_: Exception) { }
    }

    /**
     * 逐行朗读。lines 为已清洗的诗行/歌词行；空行跳过但下标对齐
     * 原列表（高亮不错位）。未就绪/全空返回 false，不假装在读。
     */
    fun speakLines(lines: List<String>): Boolean {
        val engine = tts ?: return false
        if (!_ready.value) return false
        val indexed = lines.withIndex().filter { it.value.isNotBlank() }
        if (indexed.isEmpty()) return false
        stop()
        engine.setSpeechRate(rate)
        engine.setPitch(pitch)
        pendingLines = indexed.size
        val session = UUID.randomUUID().toString().take(8)
        activeSession = session
        indexed.forEachIndexed { order, (index, line) ->
            val mode = if (order == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            // utteranceId 尾缀带原行下标，onStart 解析后高亮对应行
            engine.speak(line.trim(), mode, Bundle(), "flyme-poem-$session-$index")
        }
        _speaking.value = true
        return true
    }

    /**
     * 整段文本逐句朗读（非诗行场景）：SentenceSplitter 切句后
     * 逐句排队，currentLine 报告当前句序号。新一轮自动打断旧的。
     */
    fun speakText(text: String): Boolean {
        val sentences = SentenceSplitter.split(text.trim())
        if (sentences.isEmpty()) return false
        return speakLines(sentences)
    }

    /** 立刻打断（用户操作/新朗读时）：停引擎并作废旧队列回调。 */
    fun interrupt() = stop()

    fun stop() {
        activeSession = null
        try { tts?.stop() } catch (_: Exception) { }
        pendingLines = 0
        _speaking.value = false
        _currentLine.value = -1
    }

    fun shutdown() {
        stop()
        try { tts?.shutdown() } catch (_: Exception) { }
        tts = null
        _ready.value = false
    }
}
