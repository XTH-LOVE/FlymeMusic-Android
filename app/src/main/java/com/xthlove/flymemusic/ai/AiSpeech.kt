package com.xthlove.flymemusic.ai

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.voice.SentenceSplitter
import com.xthlove.flymemusic.voice.voiceTtsRate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * 系统 TextToSpeech 朗读封装（AI 回复朗读/连续语音对话用）。
 * 这是朗读的兜底通道：离线识别只管「听」，「说」始终走系统
 * TTS（无中文语音包时如实提示，不假装朗读）。
 *
 * - 初始化异步：ready=false 时 speak 返回 false，调用方给用户提示；
 * - 逐句切分：[SentenceSplitter] 按句末标点切句逐条排队，
 *   停顿自然、单条不超引擎上限；[enqueueSentence] 支持 AI
 *   流式生成时一句一句往后接，不必等全文；
 * - 打断：新一轮 speak / [interrupt] / [stop] 立刻停旧句并
 *   作废旧队列（代际号过滤迟到的 utterance 回调，
 *   speaking 状态不被旧句误报）；
 * - 语速读设置 voiceTtsRate，每次朗读前同步；
 * - 朗读前剥 Markdown/代码块/歌曲 ref，避免念出符号；
 * - speaking 状态供连续模式在朗读结束后自动重新聆听。
 */
class AiTts(context: Context) : TextToSpeech.OnInitListener {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready
    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** 当前正在朗读的句子（界面跟读高亮用），null=未在读。 */
    private val _currentSentence = MutableStateFlow<String?>(null)
    val currentSentence: StateFlow<String?> = _currentSentence

    /** 代际号：打断/新一轮朗读时 +1，旧 utterance 回调直接忽略。 */
    private val generation = AtomicInteger(0)
    /** 本代际还剩几句没读完。 */
    private val pending = AtomicInteger(0)
    private val sentenceByUtterance = mutableMapOf<String, String>()

    init {
        try {
            tts = TextToSpeech(appContext, this)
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
        val result = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
        if (result == TextToSpeech.LANG_MISSING_DATA ||
            result == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            // 中文语音包缺失时退默认语言，仍尝试朗读并如实提示
            engine.language = Locale.getDefault()
            _error.value = "系统缺少中文语音包，朗读可能不自然"
        }
        engine.setSpeechRate(Store(appContext).voiceTtsRate)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (!isCurrent(utteranceId)) return
                _speaking.value = true
                _currentSentence.value =
                    synchronized(sentenceByUtterance) {
                        sentenceByUtterance[utteranceId]
                    }
            }

            override fun onDone(utteranceId: String?) = onUtteranceEnd(utteranceId)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = onUtteranceEnd(utteranceId)

            override fun onError(utteranceId: String?, errorCode: Int) =
                onUtteranceEnd(utteranceId)
        })
        _ready.value = true
    }

    private fun isCurrent(utteranceId: String?): Boolean {
        val gen = utteranceId
            ?.substringAfter("flyme-ai-")
            ?.substringBefore('-')
            ?.toIntOrNull() ?: return false
        return gen == generation.get()
    }

    private fun onUtteranceEnd(utteranceId: String?) {
        if (!isCurrent(utteranceId)) return
        synchronized(sentenceByUtterance) {
            sentenceByUtterance.remove(utteranceId)
        }
        if (pending.decrementAndGet() <= 0) {
            pending.set(0)
            _speaking.value = false
            _currentSentence.value = null
        }
    }

    /**
     * 朗读一段回复：打断旧朗读，逐句排队。未就绪/文本为空
     * 返回 false，不假装在读。
     */
    fun speak(rawText: String): Boolean {
        val engine = tts ?: return false
        if (!_ready.value) return false
        val text = stripForSpeech(rawText)
        if (text.isBlank()) return false
        val sentences = SentenceSplitter.split(text)
        if (sentences.isEmpty()) return false
        interrupt()
        engine.setSpeechRate(Store(appContext).voiceTtsRate)
        pending.set(sentences.size)
        sentences.forEachIndexed { index, sentence ->
            val mode = if (index == 0) {
                TextToSpeech.QUEUE_FLUSH
            } else {
                TextToSpeech.QUEUE_ADD
            }
            enqueue(engine, sentence, mode)
        }
        _speaking.value = true
        return true
    }

    /**
     * 流式逐句追加：AI 还在生成时把已成句的部分先读起来，
     * 接在当前队列后面不打断。未就绪/空句返回 false。
     */
    fun enqueueSentence(rawSentence: String): Boolean {
        val engine = tts ?: return false
        if (!_ready.value) return false
        val text = stripForSpeech(rawSentence)
        if (text.isBlank()) return false
        val sentences = SentenceSplitter.split(text)
        if (sentences.isEmpty()) return false
        engine.setSpeechRate(Store(appContext).voiceTtsRate)
        pending.addAndGet(sentences.size)
        sentences.forEach { sentence ->
            enqueue(engine, sentence, TextToSpeech.QUEUE_ADD)
        }
        _speaking.value = true
        return true
    }

    private fun enqueue(engine: TextToSpeech, sentence: String, mode: Int) {
        val id = "flyme-ai-${generation.get()}-${UUID.randomUUID()}"
        synchronized(sentenceByUtterance) { sentenceByUtterance[id] = sentence }
        engine.speak(sentence, mode, Bundle(), id)
    }

    /**
     * 立刻打断朗读（用户点麦克风/发新消息/点停止时调用）：
     * 停引擎、作废旧队列、状态归零。
     */
    fun interrupt() {
        generation.incrementAndGet()
        pending.set(0)
        synchronized(sentenceByUtterance) { sentenceByUtterance.clear() }
        try { tts?.stop() } catch (e: Exception) { /* 忽略 */ }
        _speaking.value = false
        _currentSentence.value = null
    }

    fun stop() = interrupt()

    fun shutdown() {
        interrupt()
        try { tts?.shutdown() } catch (e: Exception) { /* 忽略 */ }
        tts = null
        _ready.value = false
    }

    companion object {
        /** Markdown/协议文本 → 可朗读纯文本。 */
        fun stripForSpeech(raw: String): String {
            var text = raw
            text = text.replace(Regex("```[\\s\\S]*?```"), " ")
            text = text.replace(Regex("`([^`]*)`"), "$1")
            text = text.replace(Regex("\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
            text = text.replace(Regex("(?m)^#{1,6}\\s*"), "")
            text = text.replace(Regex("(\\*\\*|__|\\*|_)"), "")
            text = text.replace(Regex("(?m)^\\s*[-*+]\\s+"), "")
            text = text.replace(Regex("\\bt\\d+\\b"), "") // 歌曲 ref 不念
            text = text.replace(Regex("[#>|~]"), " ")
            return text.replace(Regex("\\s+"), " ").trim().take(1200)
        }
    }
}
