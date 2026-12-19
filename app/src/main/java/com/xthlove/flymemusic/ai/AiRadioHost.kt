package com.xthlove.flymemusic.ai

import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.player.PlayMode
import com.xthlove.flymemusic.ui.AppViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import kotlin.random.Random

/** AI 陪听串场频率：每首 / 每 3 首 / 随机（约四成概率）。 */
enum class AiRadioFreq(val label: String) {
    EVERY("每首"),
    EVERY3("每 3 首"),
    RANDOM("随机"),
    ;

    companion object {
        fun fromName(name: String): AiRadioFreq =
            entries.firstOrNull { it.name == name } ?: EVERY3
    }
}

/**
 * AI 陪听电台设置（存 Store 通用 settings，不改 Store 结构）：
 * 开关 / TTS 音量 / 串场频率。UI 订阅 store.settingsVersion 刷新。
 */
object AiRadioSettings {
    fun enabled(store: Store): Boolean = store.getBoolean("aiRadioEnabled", false)
    fun setEnabled(store: Store, on: Boolean) = store.putBoolean("aiRadioEnabled", on)

    /** TTS 朗读音量 0.1..1（KEY_PARAM_VOLUME），默认 0.9。 */
    fun volume(store: Store): Float =
        store.getFloat("aiRadioVolume", 0.9f).coerceIn(0.1f, 1f)
    fun setVolume(store: Store, v: Float) =
        store.putFloat("aiRadioVolume", v.coerceIn(0.1f, 1f))

    fun freq(store: Store): AiRadioFreq =
        AiRadioFreq.fromName(store.getString("aiRadioFreq", AiRadioFreq.EVERY3.name))
    fun setFreq(store: Store, f: AiRadioFreq) = store.putString("aiRadioFreq", f.name)

    /**
     * 智能电台串词模式：OFF 关串词 / TEXT 只生成文本展示 /
     * TTS 文本 + 语音朗读。与旧 aiRadioEnabled 开关联动：
     * OFF 即关、TEXT/TTS 即开，设置页旧开关与电台页不打架。
     */
    fun introMode(store: Store): SmartIntroMode {
        if (!enabled(store)) return SmartIntroMode.OFF
        return SmartIntroMode.fromName(
            store.getString("smartRadioIntroMode", SmartIntroMode.TTS.name),
        )
    }

    fun setIntroMode(store: Store, mode: SmartIntroMode) {
        store.putString("smartRadioIntroMode", mode.name)
        setEnabled(store, mode != SmartIntroMode.OFF)
    }

    /** 智能电台情境（心情/时段/天气拼成的一句），串词生成时带上。 */
    fun radioContext(store: Store): String =
        store.getString("smartRadioContext", "")
    fun setRadioContext(store: Store, ctx: String) =
        store.putString("smartRadioContext", ctx)
}

/** 智能电台串词模式（可关 / 只看文本 / 文本+朗读）。 */
enum class SmartIntroMode(val label: String) {
    OFF("关串词"),
    TEXT("只看文本"),
    TTS("文本+朗读"),
    ;

    companion object {
        fun fromName(name: String): SmartIntroMode =
            entries.firstOrNull { it.name == name } ?: TTS
    }
}

/** 最近一条串词（文本 + 来源如实标注），智能电台页展示。 */
data class RadioIntro(
    val text: String,
    /** true = AI 模型生成；false = 本地模板（无 Key/模型失败时）。 */
    val usedModel: Boolean,
    val trackName: String,
    val at: Long = System.currentTimeMillis(),
)

/**
 * AI 陪听电台宿主：歌间 TTS 语音串场介绍下一首。
 *
 * 时序（不打断播放队列逻辑）：只观察 PlayerController.state 的曲目
 * 变化，切到新曲（即上一首的「下一首」）后在其前奏上串场；串场时
 * 经 player.setDuckFactor 压低音乐音量，说完/出错/被切歌打断都恢复。
 * 不暂停、不改队列、不参与切歌决策。
 *
 * 文案：优先 AI 模型生成（只给真实歌名/歌手/专辑，禁止编造背景）；
 * 模型不可用/超时/文案没提到歌名时用本地模板（同样只用真实字段），
 * 状态行如实标注来源。顺序/列表循环模式下提前预生成下一首文案，
 * 切歌即念，不等模型；随机模式下一首不可预测，切歌时生成（6 秒
 * 超时转模板）。
 */
class AiRadioHost(
    private val vm: AppViewModel,
    private val engine: AiEngine,
) : TextToSpeech.OnInitListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val store get() = vm.store

    private var tts: TextToSpeech? = null
    private var ttsInitStarted = false
    private val _ttsReady = MutableStateFlow(false)
    val ttsReady: StateFlow<Boolean> = _ttsReady
    private val _ttsError = MutableStateFlow<String?>(null)
    val ttsError: StateFlow<String?> = _ttsError
    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking
    /** 最近一次串场状态（文案来源/TTS 异常），设置页展示，不假装成功。 */
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status
    /** 最近一条串词全文（智能电台页展示；只看文本模式也更新）。 */
    private val _lastIntro = MutableStateFlow<RadioIntro?>(null)
    val lastIntro: StateFlow<RadioIntro?> = _lastIntro

    /** 已切歌次数（频率判定用）；冷启动恢复的第一首不计、不念。 */
    private var transitionCount = 0
    private var lastIdentity: String? = null
    private var lastTrack: Track? = null
    private var introJob: Job? = null
    private var prefetchJob: Job? = null
    private var safetyJob: Job? = null
    /** 预生成的串场文案：trackKey -> (文案, 是否 AI 生成, 生成时的上一首 key)。
     *  实际上一首对不上（跳歌/换队列）时不用，避免串场词提错上一首。 */
    private val prefetched = mutableMapOf<String, Triple<String, Boolean, String>>()
    private var currentUtterance: String? = null

    init {
        scope.launch {
            vm.player.state.collect { s ->
                val cur = s.current
                val identity = if (cur == null) null else "${s.currentIndex}:${cur.key}"
                if (identity == lastIdentity) return@collect
                val prevTrack = lastTrack
                val isFirst = lastIdentity == null
                lastIdentity = identity
                lastTrack = cur
                // 切歌打断正在进行的串场：停 TTS、恢复音量，旧文案作废
                stopSpeaking(restoreDuck = true)
                introJob?.cancel()
                if (cur == null || isFirst) return@collect
                // 播客/有声书是人声内容，串场会压住节目本身，不念
                if (cur.source == "podcast" || cur.source == "audiobook") {
                    return@collect
                }
                // 只有真正在播/正在加载新曲才算一次歌间过渡
                // （恢复暂停态、播完停住不念）
                if (!s.isPlaying && !s.loading) return@collect
                transitionCount++
                if (AiRadioSettings.enabled(store) &&
                    shouldSpeak(transitionCount, AiRadioSettings.freq(store))
                ) {
                    introJob = scope.launch { speakIntro(prevTrack, cur, identity!!) }
                }
                prefetchNext(s.queue, s.currentIndex, s.playMode, cur)
            }
        }
    }

    private fun shouldSpeak(count: Int, freq: AiRadioFreq): Boolean = when (freq) {
        AiRadioFreq.EVERY -> true
        // 第 1 次过渡念，之后每隔 2 首念一次
        AiRadioFreq.EVERY3 -> (count - 1) % 3 == 0
        AiRadioFreq.RANDOM -> Random.nextFloat() < 0.4f
    }

    /** 顺序/列表循环可预测下一首：提前生成文案，切歌即念。 */
    private fun prefetchNext(
        queue: List<Track>, index: Int, mode: PlayMode, current: Track,
    ) {
        prefetchJob?.cancel()
        if (!AiRadioSettings.enabled(store) || queue.size < 2) return
        val nextIndex = when (mode) {
            PlayMode.SEQUENCE -> if (index + 1 < queue.size) index + 1 else -1
            PlayMode.REPEAT_ALL -> (index + 1) % queue.size
            // 单曲循环不换歌；随机下一首不可预测，不预生成（省模型调用）
            PlayMode.REPEAT_ONE, PlayMode.SHUFFLE -> -1
        }
        if (nextIndex < 0) return
        val next = queue[nextIndex]
        if (next.key == current.key || prefetched.containsKey(next.key)) return
        // 下一次过渡会不会念：随机模式不确定，不预生成
        val freq = AiRadioSettings.freq(store)
        if (freq == AiRadioFreq.RANDOM) return
        if (!shouldSpeak(transitionCount + 1, freq)) return
        prefetchJob = scope.launch {
            // 预生成给足时间；失败也存模板，切歌时直接念
            val intro = generateIntro(current, next, timeoutMs = 20_000)
            prefetched[next.key] = Triple(intro.first, intro.second, current.key)
            if (prefetched.size > 4) prefetched.remove(prefetched.keys.first())
        }
    }

    private suspend fun speakIntro(prev: Track?, next: Track, identity: String) {
        val cached = prefetched.remove(next.key)
            ?.takeIf { it.third == prev?.key }
        val (text, usedModel) = if (cached != null) {
            cached.first to cached.second
        } else {
            generateIntro(prev, next, timeoutMs = 6_000)
        }
        // 生成期间又切歌/关开关/暂停：不念过期串场
        val s = vm.player.state.value
        if ("${s.currentIndex}:${s.current?.key}" != identity) return
        if (!AiRadioSettings.enabled(store)) return
        if (!s.isPlaying && !s.loading) return
        if (s.error != null) return
        _lastIntro.value = RadioIntro(text, usedModel, next.name)
        if (AiRadioSettings.introMode(store) == SmartIntroMode.TEXT) {
            _status.value = "串词（只看文本）：" +
                if (usedModel) "AI 生成" else "本地模板"
            return
        }
        speak(text) { ok ->
            _status.value = if (ok) {
                "上次串场：《${next.name}》" +
                    if (usedModel) "（AI 生成文案）" else "（本地模板文案）"
            } else {
                _ttsError.value ?: "语音串场没能播出，检查系统语音引擎"
            }
        }
    }

    /**
     * 生成串场文案：模型优先，失败/超时/没提到歌名一律本地模板。
     * 返回 (文案, 是否 AI 生成)。
     */
    private suspend fun generateIntro(
        prev: Track?, next: Track, timeoutMs: Long,
    ): Pair<String, Boolean> {
        val persona = when (store.aiPersona) {
            "sharp" -> "毒舌乐评人，犀利幽默但别刻薄"
            "chuuni" -> "热血中二的深夜电台 DJ"
            else -> "温柔陪伴的老朋友"
        }
        val prevText = prev?.let { "上一首是${it.artistText}的《${it.name}》。" } ?: ""
        val ctx = AiRadioSettings.radioContext(store)
        val ctxText = if (ctx.isNotBlank()) "当前电台情境：$ctx，串词贴合这个情境。" else ""
        val result = engine.oneShotText(
            system = "你是 Flyme Music 的 AI 陪听电台主持人，性格：$persona。" +
                "用中文写一句歌间串场（40 到 70 字），自然引出下一首歌，" +
                "必须提到下一首的歌名和歌手。只能使用给出的真实信息，" +
                "绝不编造歌曲背景、年份、故事或歌词。不要 Markdown、不要引号包裹整句。",
            user = "${ctxText}${prevText}下一首：《${next.name}》— ${next.artistText}" +
                (if (next.album.isNotBlank()) "，专辑《${next.album}》" else "") +
                "。请写串场词。",
            maxTokens = 200,
            timeoutMs = timeoutMs,
        )
        val text = result.text?.trim()?.replace("\n", " ")
        return if (!text.isNullOrBlank() && text.contains(next.name)) {
            text.take(120) to true
        } else {
            templateIntro(prev, next) to false
        }
    }

    /** 本地模板：只拼真实字段（歌名/歌手/专辑），轮换句式避免每首一样。 */
    private fun templateIntro(prev: Track?, next: Track): String {
        val ctx = AiRadioSettings.radioContext(store)
        val ctxPart = if (ctx.isNotBlank()) "这个$ctx，" else ""
        val artistPart = if (next.artists.isNotEmpty()) "${next.artistText}的" else ""
        val albumPart = if (next.album.isNotBlank()) "，收录在专辑《${next.album}》里" else ""
        return when (transitionCount % 3) {
            0 -> "${ctxPart}接下来这首，是${artistPart}《${next.name}》$albumPart，一起听。"
            1 -> if (prev != null) {
                "听完《${prev.name}》，下一首换个心情：${artistPart}《${next.name}》$albumPart。"
            } else {
                "下一首，${artistPart}《${next.name}》$albumPart，送给你。"
            }
            else -> "把耳朵交给${artistPart}《${next.name}》${albumPart}吧。"
        }
    }

    // ---------------- TTS ----------------

    private fun ensureTts() {
        if (ttsInitStarted) return
        ttsInitStarted = true
        try {
            tts = TextToSpeech(vm.getApplication(), this)
        } catch (e: Exception) {
            _ttsError.value = "这台手机暂时用不了语音朗读"
        }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            _ttsError.value = "语音朗读初始化失败，可在系统设置里检查语音引擎"
            return
        }
        val engineTts = tts ?: return
        val result = engineTts.setLanguage(Locale.SIMPLIFIED_CHINESE)
        if (result == TextToSpeech.LANG_MISSING_DATA ||
            result == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            engineTts.language = Locale.getDefault()
            _ttsError.value = "系统缺少中文语音包，串场可能不自然"
        }
        engineTts.setSpeechRate(1.0f)
        engineTts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { _speaking.value = true }
            override fun onDone(utteranceId: String?) = onUtteranceEnd(utteranceId)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = onUtteranceEnd(utteranceId)
            override fun onError(utteranceId: String?, errorCode: Int) =
                onUtteranceEnd(utteranceId)
        })
        _ttsReady.value = true
    }

    private fun onUtteranceEnd(utteranceId: String?) {
        if (utteranceId != null && utteranceId != currentUtterance) return
        // 回调在 binder 线程，音量恢复切回主线程
        scope.launch {
            _speaking.value = false
            safetyJob?.cancel()
            vm.player.setDuckFactor(1f)
        }
    }

    /**
     * 念一段串场：先 ducking 压低音乐，TTS 结束/出错恢复；
     * 另设安全超时（按字数估算），防回调丢失音量一直被压。
     * onResult(false) = TTS 未就绪/播出失败，调用方如实提示。
     */
    fun speak(text: String, onResult: (Boolean) -> Unit = {}) {
        ensureTts()
        scope.launch {
            val ready = _ttsReady.value || withTimeoutOrNull(3_000) {
                _ttsReady.first { it }
            } != null
            val engineTts = tts
            if (!ready || engineTts == null) {
                onResult(false)
                return@launch
            }
            stopSpeaking(restoreDuck = false)
            vm.player.setDuckFactor(DUCK_FACTOR)
            val utteranceId = "flyme-radio-${UUID.randomUUID()}"
            currentUtterance = utteranceId
            val params = Bundle().apply {
                putFloat(
                    TextToSpeech.Engine.KEY_PARAM_VOLUME,
                    AiRadioSettings.volume(store),
                )
            }
            val code = engineTts.speak(
                text, TextToSpeech.QUEUE_FLUSH, params, utteranceId,
            )
            if (code != TextToSpeech.SUCCESS) {
                vm.player.setDuckFactor(1f)
                _ttsError.value = "语音串场播出失败"
                onResult(false)
                return@launch
            }
            _speaking.value = true
            safetyJob?.cancel()
            safetyJob = scope.launch {
                // 中文 TTS 约每秒 4-5 字，给足余量封顶 25 秒
                delay((text.length * 320L + 4_000).coerceAtMost(25_000))
                if (currentUtterance == utteranceId) {
                    _speaking.value = false
                    vm.player.setDuckFactor(1f)
                }
            }
            onResult(true)
        }
    }

    /** 停止串场并恢复音乐音量（关开关/切歌打断/用户手动停）。 */
    fun stopSpeaking(restoreDuck: Boolean = true) {
        try { tts?.stop() } catch (e: Exception) { /* 忽略 */ }
        _speaking.value = false
        safetyJob?.cancel()
        currentUtterance = null
        if (restoreDuck) vm.player.setDuckFactor(1f)
    }

    /**
     * 智能电台开场串词：为队列第一首生成（AI 优先、模板兜底并
     * 如实标注来源），按串词模式决定是否朗读。返回生成的串词；
     * 串词关闭时返回 null（不生成、不假装）。
     */
    suspend fun openingIntro(first: Track): RadioIntro? {
        val mode = AiRadioSettings.introMode(store)
        if (mode == SmartIntroMode.OFF) return null
        val (text, usedModel) = generateIntro(null, first, timeoutMs = 8_000)
        val intro = RadioIntro(text, usedModel, first.name)
        _lastIntro.value = intro
        _status.value = "开场串词：" + if (usedModel) "AI 生成" else "本地模板"
        if (mode == SmartIntroMode.TTS) {
            speak(text) { ok ->
                if (!ok) {
                    _status.value =
                        _ttsError.value ?: "语音串场没能播出，检查系统语音引擎"
                }
            }
        }
        return intro
    }

    /** 设置页试听：用当前曲（没有则示例句）念一句，验证 TTS 与音量。 */
    fun preview() {
        val cur = vm.player.state.value.current
        val text = if (cur != null) {
            templateIntro(null, cur)
        } else {
            "你好，我是你的 AI 陪听主持人，开启后会在歌与歌之间为你串场介绍下一首。"
        }
        speak(text) { ok ->
            _status.value = if (ok) "试听中：$text"
            else _ttsError.value ?: "语音朗读准备中，稍后再试"
            if (!ok) vm.toast(_status.value)
        }
    }

    /** 开关变更时调用：关掉立即停串场恢复音量；打开预热 TTS。 */
    fun onEnabledChanged(on: Boolean) {
        if (on) ensureTts() else {
            introJob?.cancel()
            prefetchJob?.cancel()
            prefetched.clear()
            stopSpeaking(restoreDuck = true)
        }
    }

    companion object {
        /** 串场时音乐压低到的比例（ducking）。 */
        const val DUCK_FACTOR = 0.22f
    }
}
