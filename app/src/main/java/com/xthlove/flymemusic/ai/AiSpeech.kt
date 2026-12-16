package com.xthlove.flymemusic.ai

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import java.util.UUID

/**
 * 系统 TextToSpeech 朗读封装（AI 回复朗读/连续语音对话用）。
 * - 初始化异步：ready=false 时 speak 返回 false，调用方给用户提示，不假装朗读。
 * - 朗读前剥 Markdown/代码块/歌曲 ref，避免念出符号。
 * - speaking 状态供连续模式在朗读结束后自动重新聆听。
 */
class AiTts(context: Context) : TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready
    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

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
        val result = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
        if (result == TextToSpeech.LANG_MISSING_DATA ||
            result == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            // 中文语音包缺失时退默认语言，仍尝试朗读并如实提示
            engine.language = Locale.getDefault()
            _error.value = "系统缺少中文语音包，朗读可能不自然"
        }
        engine.setSpeechRate(1.0f)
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

    /** 朗读一段回复；未就绪/文本为空返回 false。长文本分句排队，避免单条超限。 */
    fun speak(rawText: String): Boolean {
        val engine = tts ?: return false
        if (!_ready.value) return false
        val text = stripForSpeech(rawText)
        if (text.isBlank()) return false
        stop()
        val chunks = chunkForSpeech(text)
        chunks.forEachIndexed { index, chunk ->
            val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine.speak(chunk, mode, Bundle(), "flyme-ai-${UUID.randomUUID()}")
        }
        _speaking.value = true
        return true
    }

    fun stop() {
        try { tts?.stop() } catch (e: Exception) { /* 忽略 */ }
        _speaking.value = false
    }

    fun shutdown() {
        stop()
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

        private fun chunkForSpeech(text: String): List<String> {
            if (text.length <= 240) return listOf(text)
            val parts = mutableListOf<String>()
            var rest = text
            while (rest.length > 240) {
                val cut = rest.take(240).lastIndexOfAny(charArrayOf('。', '！', '？', '；', '，'))
                    .takeIf { it > 80 } ?: 239
                parts.add(rest.substring(0, cut + 1))
                rest = rest.substring(cut + 1)
            }
            if (rest.isNotBlank()) parts.add(rest)
            return parts
        }
    }
}
