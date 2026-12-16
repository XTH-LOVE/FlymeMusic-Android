package com.xthlove.flymemusic.ai

import androidx.lifecycle.viewModelScope
import com.xthlove.flymemusic.data.ExtraApi
import com.xthlove.flymemusic.data.Stats
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.ui.AppViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Flyme Music AI 音乐管家引擎：
 * - 对话编排（多轮、流式、工具循环、意图兜底、错误恢复）
 * - 16 个受控工具全部接现有业务层（GdApi 回落链/网易官方/QQ 官方/PlayerController/Store）
 * - AI 歌单生成、歌词理解上下文、偏好推荐、AI DJ 连续播放
 * 真实歌曲只来自音源层；模型只能引用搜索结果的 ref，编造的歌进不了卡片。
 */
/** 一次性模型调用结果：text 非空=模型真返回；为空时 error 说明原因，调用方走本地兜底并明说。 */
data class AiOneShot(
    val text: String?,
    val modelName: String = "",
    val error: String = "",
)

class AiEngine(private val vm: AppViewModel) {
    val aiStore = AiStore(vm.store, vm.getApplication())

    /** AI 陪听电台宿主（歌间 TTS 串场 + ducking），init 时拉起观察播放状态。 */
    val radio: AiRadioHost by lazy { AiRadioHost(vm, this) }

    private val _conversation = MutableStateFlow<AiConversation?>(null)
    val conversation: StateFlow<AiConversation?> = _conversation
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy
    private val _connState = MutableStateFlow("未检测")
    val connState: StateFlow<String> = _connState
    private val _djStatus = MutableStateFlow("")
    val djStatus: StateFlow<String> = _djStatus

    private var job: Job? = null
    private var client: AiClient? = null

    /** 工具搜索结果注册表：ref -> 真实 Track，模型只能引用这里的歌。 */
    private val registry = LinkedHashMap<String, Track>()
    private var refSeq = 0

    init {
        viewModelScopeSafe.launch { refreshConnState() }
        observeDjAndSkips()
        refreshMemoryFromLibrary()
        // 陪听开关持久化后冷启动也要生效（宿主内部按开关决定是否串场）
        viewModelScopeSafe.launch { radio }
    }

    /**
     * 一次性模型调用（陪听串场文案 / 一句话点歌场景解析 / 年度人格解读共用）：
     * 复用当前模型配置与密钥（含内置云端探活补 modelId），非流式、无工具，
     * 超时主动断连接。任何失败都返回 text=null + 原因，绝不假装模型回答，
     * 调用方据此走本地兜底并向用户明说。
     */
    suspend fun oneShotText(
        system: String,
        user: String,
        maxTokens: Int = 600,
        timeoutMs: Long = 25_000,
    ): AiOneShot {
        var cfg = aiStore.active
        if (cfg.builtin) {
            val (ok, model) = AiClient.builtinStatus()
            if (!ok) return AiOneShot(null, error = "云端 AI 未配置")
            if (cfg.modelId.isBlank()) cfg = cfg.copy(modelId = model)
        }
        if (cfg.baseUrl.isBlank() || cfg.modelId.isBlank()) {
            return AiOneShot(null, error = "当前模型配置不完整")
        }
        val apiKey = if (cfg.builtin) "" else aiStore.keys.get(cfg.id)
        val effective = cfg.copy(
            maxTokens = maxTokens.coerceIn(64, 4096),
            timeoutSec = (timeoutMs / 1000).toInt().coerceIn(10, 120),
            stream = false, tools = false,
        )
        val client = AiClient(effective, apiKey)
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", user))
        return try {
            // async + 超时断连接：阻塞式 socket 读不响应协程取消，
            // 靠 client.cancel() 断开连接让 IO 线程退出
            val completion = coroutineScope {
                val deferred = async { client.complete(messages, null) { } }
                val result = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                    deferred.await()
                }
                if (result == null) { client.cancel(); deferred.cancel() }
                result
            }
            if (completion == null) {
                AiOneShot(null, error = "模型响应超时")
            } else {
                aiStore.addUsage(cfg.id, completion.promptTokens, completion.completionTokens)
                val text = AiTextCleaner.cleanFinal(completion.text)
                if (text.isBlank()) AiOneShot(null, error = "模型没有返回内容")
                else AiOneShot(text, modelName = cfg.name)
            }
        } catch (e: CancellationException) {
            client.cancel()
            throw e
        } catch (e: Exception) {
            AiOneShot(null, error = e.message ?: "模型请求失败")
        }
    }

    /** 从收藏/播放历史提炼长期记忆（阈值触发，去重合并）；返回新增条数。 */
    fun refreshMemoryFromLibrary(): Int {
        if (!aiStore.memory.enabled || !aiStore.profileEnabled) return 0
        var added = 0
        AiMemoryExtractor.fromLibrary(
            vm.store.favorites.value, vm.store.events.value,
        ).forEach { (text, source) ->
            if (aiStore.memory.add(text, source)) added++
        }
        return added
    }

    private val viewModelScopeSafe get() = vm.viewModelScope

    private fun bump() { _version.value += 1 }

    // ---------------- 对话管理 ----------------

    fun openConversation(id: String?) {
        _conversation.value = when {
            id == null -> null
            else -> aiStore.conversations.value.firstOrNull { it.id == id }
        }
        bump()
    }

    fun newConversation() {
        _conversation.value = null
        bump()
    }

    private fun ensureConversation(): AiConversation {
        _conversation.value?.let { return it }
        val conv = AiConversation(UUID.randomUUID().toString())
        _conversation.value = conv
        return conv
    }

    private fun persist() {
        _conversation.value?.let { aiStore.saveConversation(it) }
        bump()
    }

    suspend fun refreshConnState() {
        val cfg = aiStore.active
        _connState.value = if (cfg.builtin) {
            val (ok, model) = AiClient.builtinStatus()
            if (ok) "已连接 · ${model.ifBlank { "云端模型" }}" else "云端未配置"
        } else if (cfg.baseUrl.isBlank() || cfg.modelId.isBlank()) {
            "未配置完整"
        } else {
            "待检测 · ${cfg.modelId}"
        }
    }

    // ---------------- 发送主流程 ----------------

    fun stop() {
        client?.cancel()
        job?.cancel()
        _busy.value = false
        _conversation.value?.messages?.lastOrNull { it.role == "assistant" }?.let {
            it.toolStatus = null
            // 停在半截协议块/标记上时，落盘前清干净，不把半截乱码留给历史
            it.text = AiTextCleaner.cleanFinal(it.text)
            if (it.text.isBlank()) it.text = "已停止生成。"
        }
        persist()
    }

    fun regenerate() {
        val conv = _conversation.value ?: return
        val lastUser = conv.messages.lastOrNull { it.role == "user" } ?: return
        // 移除最后一轮 assistant 回复后重发
        while (conv.messages.isNotEmpty() && conv.messages.last().role == "assistant") {
            conv.messages.removeAt(conv.messages.lastIndex)
        }
        conv.messages.remove(lastUser)
        bump()
        send(lastUser.text)
    }

    fun send(text: String, imageDataUrl: String? = null) {
        val trimmed = text.trim()
        if ((trimmed.isBlank() && imageDataUrl == null) || _busy.value) return
        // 长期记忆：对话中明确表达的偏好跨对话沉淀（本地，可在 AI 页查看/删除）
        if (aiStore.memory.enabled && imageDataUrl == null) {
            AiMemoryExtractor.fromUserText(trimmed)
                .forEach { aiStore.memory.add(it, "chat") }
        }
        val conv = ensureConversation()
        if (conv.messages.none { it.role == "user" }) {
            conv.title = trimmed.take(18).ifBlank { "图片对话" }
        }
        conv.messages.add(
            AiMsg(
                UUID.randomUUID().toString(), "user",
                text = trimmed.ifBlank { "看看这张图片" },
                hasImage = imageDataUrl != null,
            ),
        )
        val reply = AiMsg(UUID.randomUUID().toString(), "assistant", toolStatus = "思考中…")
        conv.messages.add(reply)
        _busy.value = true
        persist()

        job = viewModelScopeSafe.launch {
            try {
                // 确定性播放指令本地直达（暂停/切歌/播放某首），不依赖模型
                if (imageDataUrl == null && tryLocalCommand(trimmed, reply)) {
                    reply.toolStatus = null
                    persist()
                    return@launch
                }
                runModelLoop(conv, reply, imageDataUrl)
            } catch (e: CancellationException) {
                reply.toolStatus = null
                if (reply.text.isBlank()) reply.text = "已停止生成。"
            } catch (e: Exception) {
                reply.toolStatus = null
                // 模型不可用时本地兜底：歌单/推荐/找歌仍用真实音源完成
                val fallbackOk = tryLocalFallback(trimmed, reply, e)
                if (!fallbackOk) {
                    reply.error = e.message ?: "AI 请求失败"
                    if (reply.text.isBlank()) {
                        reply.text = "这次没连上模型：${reply.error}\n" +
                            "可以检查模型配置（右上角模型入口）后点「重新生成」，" +
                            "或直接让我找歌、建歌单、推荐——这些不依赖模型也能完成。"
                    }
                }
            } finally {
                _busy.value = false
                reply.toolStatus = null
                // 落盘前最后一道清洗：协议块/元数据/半截标记不进历史
                if (reply.text.isNotBlank()) {
                    reply.text = AiTextCleaner.cleanFinal(reply.text)
                }
                persist()
            }
        }
    }

    /** 本地确定性指令：暂停/继续/下一首/上一首/播放《X》。命中返回 true。 */
    private suspend fun tryLocalCommand(text: String, reply: AiMsg): Boolean {
        val t = text.replace(" ", "")
        when {
            t in listOf("暂停", "暂停播放", "停一下", "pause") -> {
                if (vm.player.state.value.isPlaying) vm.player.togglePlay()
                reply.text = "已暂停。"
                return true
            }
            t in listOf("继续", "继续播放", "播放", "play") -> {
                if (!vm.player.state.value.isPlaying) vm.player.togglePlay()
                reply.text = vm.player.state.value.current?.let { "继续播放《${it.name}》。" }
                    ?: "当前没有正在播放的歌曲，先让我找一首吧。"
                return true
            }
            t in listOf("下一首", "切歌", "next") -> {
                vm.player.next()
                reply.text = "已切到下一首。"
                return true
            }
            t in listOf("上一首", "previous") -> {
                vm.player.previous()
                reply.text = "已切到上一首。"
                return true
            }
        }
        val playMatch = Regex("""^(?:播放|放一首|来一首|我想听|想听)\s*《?(.+?)》?$""")
            .find(text.trim())
        if (playMatch != null) {
            val query = playMatch.groupValues[1].trim()
            if (query.isNotBlank() && query.length <= 40) {
                reply.toolStatus = "正在找《$query》…"
                bump()
                val results = searchMulti(query, 8)
                if (results.isNotEmpty()) {
                    vm.player.playQueue(results, 0)
                    reply.text = "为你播放《${results[0].name}》— ${results[0].artistText}。" +
                        if (results.size > 1) "后面还排了 ${results.size - 1} 首相关歌曲。" else ""
                    reply.tracks = results
                    return true
                }
                reply.text = "没找到《$query》，换个关键词或歌手名试试。"
                return true
            }
        }
        return false
    }

    /** 模型失败兜底：找歌/建歌单/推荐用真实音源本地完成，不假装模型回答。 */
    private suspend fun tryLocalFallback(text: String, reply: AiMsg, cause: Exception): Boolean {
        return try {
            when {
                text.contains("歌单") -> {
                    val preview = buildPlaylistPreview(text, text, listOf(text), 20)
                    if (preview.tracks.isEmpty()) return false
                    reply.preview = preview
                    reply.text = "模型暂时不可用（${cause.message}），我先按你的描述从真实音源" +
                        "整理了一份歌单预览，确认后保存。"
                    true
                }
                text.contains("推荐") || text.contains("找歌") || text.contains("听什么") -> {
                    val tracks = recommendTracks(text, 10)
                    if (tracks.isEmpty()) return false
                    reply.tracks = tracks
                    reply.isRecommendation = true
                    reply.text = "模型暂时不可用（${cause.message}），先按你的听歌偏好" +
                        "从真实音源挑了这些。"
                    true
                }
                else -> false
            }
        } catch (e: Exception) { false }
    }

    // ---------------- 模型循环（流式 + 工具） ----------------

    private suspend fun runModelLoop(
        conv: AiConversation, reply: AiMsg, imageDataUrl: String?,
    ) {
        var cfg = aiStore.active
        if (cfg.builtin) {
            val (ok, model) = AiClient.builtinStatus()
            if (!ok) throw IllegalStateException("Flyme Music 云端 AI 未配置")
            if (cfg.modelId.isBlank()) cfg = cfg.copy(modelId = model)
            _connState.value = "已连接 · ${model.ifBlank { "云端模型" }}"
        }
        if (cfg.baseUrl.isBlank() || cfg.modelId.isBlank()) {
            throw IllegalStateException("当前模型配置不完整，请在模型管理里填 Base URL 与 Model ID")
        }
        val apiKey = if (cfg.builtin) "" else aiStore.keys.get(cfg.id)
        val messages = buildMessages(conv, imageDataUrl, cfg)
        val tools = if (cfg.tools) toolDefinitions() else null
        var useTools = tools
        var round = 0
        // 已确认保留的正文（意图轮的开场白）；本轮原始增量单独累积，展示时过清洗器，
        // 协议块/半截标记不闪现，重试时整轮回滚不与上一 attempt 拼接成乱码。
        var baseText = ""
        fun joinVisible(visible: String): String = when {
            baseText.isBlank() -> visible
            visible.isBlank() -> baseText
            else -> "$baseText\n\n$visible"
        }
        while (round < 5) {
            round++
            reply.toolStatus = if (round == 1) "思考中…" else "整理结果…"
            bump()
            val c = AiClient(cfg, apiKey)
            client = c
            var rawRound = ""
            val completion = try {
                completeWithRetry(
                    c, messages, useTools,
                    onDelta = { piece ->
                        rawRound += piece
                        reply.text = joinVisible(AiTextCleaner.visible(rawRound, streaming = true))
                        bump()
                    },
                    onRetryReset = {
                        rawRound = ""
                        reply.text = baseText
                        bump()
                    },
                )
            } catch (e: AiHttpException) {
                // 模型不支持 function calling 时降级为结构化意图解析，不假装调用
                if (useTools != null && e.code in listOf(400, 404, 422)) {
                    useTools = null
                    baseText = ""
                    reply.text = ""
                    messages.put(
                        JSONObject().put("role", "system").put(
                            "content",
                            "当前模型不支持原生工具调用。需要操作音乐时，输出一行 " +
                                "```flyme-tool\n{\"tool\":\"工具名\",\"args\":{...}}\n``` " +
                                "我会执行并把结果发回给你。",
                        ),
                    )
                    continue
                }
                throw e
            }
            aiStore.addUsage(cfg.id, completion.promptTokens, completion.completionTokens)

            // 意图兜底：文本里带 flyme-tool 代码块
            val intentCalls = if (completion.toolCalls.isEmpty()) {
                parseIntentCalls(completion.text)
            } else emptyList()
            val calls = completion.toolCalls.ifEmpty { intentCalls }
            // 本轮正文（已剥协议块/思考/元数据）；原生工具轮的开场白不保留，意图轮保留
            val roundText = AiTextCleaner.cleanFinal(completion.text)
            if (calls.isEmpty()) {
                reply.text = joinVisible(roundText)
                    .ifBlank { "我没有生成出内容，换个说法再试试。" }
                return
            }
            baseText = if (intentCalls.isNotEmpty()) joinVisible(roundText) else ""
            reply.text = baseText
            // 回填 assistant tool_calls 消息（原生协议）或清洗后文本（意图协议，
            // 不把协议块/乱码尾巴喂回模型，避免它照着续写）
            if (completion.toolCalls.isNotEmpty()) {
                messages.put(assistantToolCallMessage(completion))
            } else {
                messages.put(
                    JSONObject().put("role", "assistant")
                        .put("content", roundText.ifBlank { "（调用工具）" }),
                )
            }
            for (call in calls) {
                reply.toolStatus = toolStatusText(call.name)
                bump()
                val result = executeTool(call.name, parseArgs(call.arguments), reply)
                if (completion.toolCalls.isNotEmpty()) {
                    messages.put(
                        JSONObject().put("role", "tool")
                            .put("tool_call_id", call.id)
                            .put("content", result),
                    )
                } else {
                    messages.put(
                        JSONObject().put("role", "user")
                            .put("content", "[工具 ${call.name} 执行结果]\n$result\n请基于结果继续回答，不要重复调用同一工具。"),
                    )
                }
            }
            reply.toolStatus = "整理结果…"
            reply.text = baseText
            bump()
            // 下一轮让模型基于工具结果作答，增量从 baseText 之后续排
        }
        reply.text = AiTextCleaner.cleanFinal(reply.text)
        if (reply.text.isBlank()) reply.text = "处理完成，结果在上方卡片里。"
    }

    private suspend fun completeWithRetry(
        c: AiClient, messages: JSONArray, tools: JSONArray?,
        onDelta: (String) -> Unit,
        onRetryReset: () -> Unit = {},
    ): AiCompletion {
        var last: Exception? = null
        for (attempt in 0..1) {
            try {
                return c.complete(messages, tools, onDelta)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiHttpException) {
                if (e.code in 500..599 && attempt == 0) {
                    // 已流出的半截正文回滚，重试从头流，不拼成两段粘连的乱码
                    last = e; onRetryReset(); delay(1200); continue
                }
                throw e
            } catch (e: Exception) {
                // 网络类错误重试一次（同样先回滚已展示的半截）
                if (attempt == 0) { last = e; onRetryReset(); delay(1200); continue }
                throw IllegalStateException("网络请求失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
        throw last ?: IllegalStateException("请求失败")
    }

    private fun parseArgs(raw: String): JSONObject {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return JSONObject()
        try { return JSONObject(trimmed) } catch (e: Exception) { }
        // arguments 被二次编码成字符串、或尾巴粘了残段时，抠出第一个完整 JSON 对象
        extractJsonObject(trimmed, 0)?.let {
            try { return JSONObject(it) } catch (e: Exception) { }
        }
        return JSONObject()
    }

    /** 从 from 起找第一个括号平衡的 JSON 对象原文（字符串感知）；无则 null。 */
    private fun extractJsonObject(text: String, from: Int): String? {
        val start = text.indexOf('{', from)
        if (start < 0) return null
        var depth = 0
        var inString = false
        var i = start
        while (i < text.length) {
            val ch = text[i]
            when {
                inString -> if (ch == '\\') i++ else if (ch == '"') inString = false
                ch == '"' -> inString = true
                ch == '{' -> depth++
                ch == '}' -> { depth--; if (depth == 0) return text.substring(start, i + 1) }
            }
            i++
        }
        return null
    }

    /**
     * 意图工具解析：```flyme-tool```（含未闭合截断）、<tool_call>JSON</tool_call>、
     * <function=名>JSON</function> 三种泄漏形态都识别成真调用执行，
     * 而不是只把协议文本剥掉假装没发生。args/arguments/parameters 三种键名都认，
     * 参数为字符串时再解一层。
     */
    private fun parseIntentCalls(text: String): List<AiToolCall> {
        val calls = mutableListOf<AiToolCall>()
        fun addCall(name: String, argsJson: String) {
            if (name.isBlank()) return
            val call = AiToolCall("intent_${calls.size}", name, argsJson)
            if (calls.none { it.name == call.name && it.arguments == call.arguments }) {
                calls += call
            }
        }
        fun addFromObject(o: JSONObject, fallbackName: String = "") {
            val name = o.optStringOrEmpty("tool")
                .ifBlank { o.optStringOrEmpty("name") }
                .ifBlank { fallbackName }
            val argsRaw = o.opt("args") ?: o.opt("arguments") ?: o.opt("parameters")
            val args = when (argsRaw) {
                null, JSONObject.NULL -> "{}"
                is JSONObject -> argsRaw.toString()
                is String -> parseArgs(argsRaw).toString()
                else -> "{}"
            }
            addCall(name, args)
        }
        // flyme-tool 代码块：闭合或未闭合都按括号平衡抠 JSON
        Regex("""```flyme-tool\b""", RegexOption.IGNORE_CASE).findAll(text).forEach { m ->
            extractJsonObject(text, m.range.last + 1)?.let { json ->
                try { addFromObject(JSONObject(json)) } catch (e: Exception) { }
            }
        }
        // <tool_call>…</tool_call>（未闭合也抠）
        Regex("""<tool_call>""", RegexOption.IGNORE_CASE).findAll(text).forEach { m ->
            extractJsonObject(text, m.range.last + 1)?.let { json ->
                try { addFromObject(JSONObject(json)) } catch (e: Exception) { }
            }
        }
        // <function=名>{…}</function>
        Regex("""<function=([A-Za-z0-9_]+)>""").findAll(text).forEach { m ->
            val json = extractJsonObject(text, m.range.last + 1)
            if (json != null) {
                try { addFromObject(JSONObject(json), m.groupValues[1]) }
                catch (e: Exception) { addCall(m.groupValues[1], "{}") }
            } else addCall(m.groupValues[1], "{}")
        }
        return calls
    }

    private fun assistantToolCallMessage(completion: AiCompletion): JSONObject {
        val arr = JSONArray()
        completion.toolCalls.forEach { call ->
            arr.put(
                JSONObject().put("id", call.id).put("type", "function").put(
                    "function",
                    JSONObject().put("name", call.name).put("arguments", call.arguments),
                ),
            )
        }
        val cleaned = AiTextCleaner.cleanFinal(completion.text)
        return JSONObject().put("role", "assistant")
            .put("content", cleaned.ifBlank { JSONObject.NULL })
            .put("tool_calls", arr)
    }

    // ---------------- 上下文组装 ----------------

    private fun buildMessages(
        conv: AiConversation, imageDataUrl: String?, cfg: AiModelConfig,
    ): JSONArray {
        val arr = JSONArray()
        arr.put(JSONObject().put("role", "system").put("content", systemPrompt(cfg)))
        // 上下文管理：最近 16 条消息，单条截断 4000 字，控制成本
        val history = conv.messages.dropLast(1).takeLast(16)
        history.forEach { msg ->
            val content = buildString {
                // 历史里的旧乱码尾巴不喂回模型，避免它照着续写
                val body = if (msg.role == "assistant") {
                    AiTextCleaner.cleanFinal(msg.text)
                } else msg.text
                append(body.take(4000))
                if (msg.tracks.isNotEmpty()) {
                    append("\n[已展示歌曲：")
                    append(msg.tracks.take(10).joinToString("；") {
                        "${refOf(it)}《${it.name}》${it.artistText}"
                    })
                    append("]")
                }
                msg.preview?.let { append("\n[已生成歌单预览《${it.name}》${it.tracks.size} 首]") }
            }
            if (msg.role == "user" && msg === history.lastOrNull { it.role == "user" } &&
                imageDataUrl != null && cfg.vision
            ) {
                arr.put(
                    JSONObject().put("role", "user").put(
                        "content",
                        JSONArray()
                            .put(JSONObject().put("type", "text").put("text", content))
                            .put(
                                JSONObject().put("type", "image_url").put(
                                    "image_url",
                                    JSONObject().put("url", imageDataUrl),
                                ),
                            ),
                    ),
                )
            } else {
                arr.put(JSONObject().put("role", msg.role).put("content", content))
            }
        }
        return arr
    }

    private fun systemPrompt(cfg: AiModelConfig): String {
        val persona = when (vm.store.aiPersona) {
            "sharp" -> "毒舌乐评人，犀利幽默敢吐槽，但推荐要靠谱"
            "chuuni" -> "中二电台，热血夸张的深夜 DJ"
            else -> "温柔陪伴，轻柔自然像老朋友"
        }
        val player = vm.player.state.value
        val current = player.current
        val nowPlaying = if (current == null) {
            "当前没有正在播放的歌曲。"
        } else {
            val lyricPreview = player.lyrics.take(8).joinToString(" / ") { it.text }
            "当前播放：《${current.name}》— ${current.artistText}，专辑《${current.album}》，" +
                "状态：${if (player.isPlaying) "播放中" else "已暂停"}，" +
                "队列 ${player.queue.size} 首（第 ${player.currentIndex + 1} 首）。" +
                if (lyricPreview.isNotBlank()) "歌词片段：$lyricPreview" else ""
        }
        val profile = if (aiStore.profileEnabled) profileSummary() else "用户已关闭音乐画像采集，不要引用其听歌历史。"
        val memoryBlock = aiStore.memory.promptBlock()
        return """
你是 Flyme Music 的 AI 音乐管家，性格：$persona。用中文回答，简洁有温度，适当用 Markdown（小标题、加粗、列表）。
你能通过工具真正操作 Flyme Music：搜索真实歌曲、播放、建歌单、看榜单、读歌词、分析偏好、AI DJ。
铁律：
1. 歌曲只能来自工具返回的结果，引用时用 ref（如 t3）。绝不编造歌曲、歌手、歌词、榜单数据；工具没找到就如实说。
2. 用户要找歌/推荐/相似歌曲时先调 search_music 或 get_recommendations，再基于结果回答；卡片会自动展示，不要在正文里逐首罗列全部歌曲，点评 2-3 首即可。
3. 建歌单用 create_playlist_preview（给搜索词数组和首数），系统会生成预览等用户确认保存；不要声称已保存。
4. 用户明确说播放某首歌时用 play_music 直接播放；暂停/切歌用对应工具。
5. 问「这首歌」默认指当前播放歌曲；分析歌词先调 get_lyrics 拿真实歌词再解读（含义、隐喻、情绪、故事、翻译、背景）。
6. 推荐要结合用户偏好与当前心情场景，并说明推荐理由。
$nowPlaying
用户画像：$profile
$memoryBlock
当前模型：${cfg.name}（${cfg.modelId}）。
""".trimIndent()
    }

    fun profileSummary(): String {
        val events = vm.store.events.value
        val favorites = vm.store.favorites.value
        if (events.isEmpty() && favorites.isEmpty()) return "暂无听歌数据（新用户）。"
        val topArtists = Stats.topArtists(events, 5)
            .joinToString("、") { "${it.first}(${it.second}次)" }
        val topSongs = Stats.topSongs(events, 5)
            .joinToString("、") { "《${it.first.name}》" }
        val favArtists = favorites.groupBy { it.artistText }
            .entries.sortedByDescending { it.value.size }.take(3)
            .joinToString("、") { it.key }
        return "本周听歌 ${Stats.hoursText(Stats.weekMs(events))} 小时；" +
            "常听歌手：${topArtists.ifBlank { "暂无" }}；常回放：${topSongs.ifBlank { "暂无" }}；" +
            "收藏 ${favorites.size} 首${if (favArtists.isNotBlank()) "（偏爱 $favArtists）" else ""}；" +
            "最近播放：${vm.store.recents.value.take(5).joinToString("、") { "《${it.name}》" }}"
    }

    // ---------------- 工具定义 ----------------

    private fun toolDef(
        name: String, desc: String, props: JSONObject, required: List<String>,
    ): JSONObject = JSONObject().put("type", "function").put(
        "function",
        JSONObject().put("name", name).put("description", desc).put(
            "parameters",
            JSONObject().put("type", "object").put("properties", props)
                .put("required", JSONArray(required)),
        ),
    )

    private fun strProp(desc: String) = JSONObject().put("type", "string").put("description", desc)
    private fun intProp(desc: String) = JSONObject().put("type", "integer").put("description", desc)
    private fun boolProp(desc: String) = JSONObject().put("type", "boolean").put("description", desc)

    private fun toolDefinitions(): JSONArray {
        val arr = JSONArray()
        arr.put(toolDef("search_music", "在真实音源搜索歌曲（多音源聚合）",
            JSONObject().put("query", strProp("搜索关键词：歌名/歌手/风格/场景"))
                .put("source", strProp("音源：all/netease/qq/joox/kugou/kuwo/migu/soda/bilibili/fivesing，默认 all"))
                .put("limit", intProp("返回首数，默认 10")),
            listOf("query")))
        arr.put(toolDef("search_artist", "搜索歌手并返回其热门歌曲",
            JSONObject().put("name", strProp("歌手名")), listOf("name")))
        arr.put(toolDef("search_album", "搜索专辑并返回专辑曲目",
            JSONObject().put("name", strProp("专辑名")), listOf("name")))
        arr.put(toolDef("get_lyrics", "获取真实歌词（不传 ref 则取当前播放歌曲）",
            JSONObject().put("ref", strProp("歌曲 ref，如 t3；可省略")), emptyList()))
        arr.put(toolDef("get_music_charts", "获取音乐排行榜",
            JSONObject().put("chart", strProp("榜单关键词，如 热歌/新歌/飙升，可省略")), emptyList()))
        arr.put(toolDef("get_playlist", "查看歌单：不传参数列出用户歌单，传 id/name 看详情",
            JSONObject().put("id", strProp("歌单 id")).put("name", strProp("歌单名")), emptyList()))
        arr.put(toolDef("create_playlist_preview",
            "按需求生成歌单预览：给多个搜索词，系统真实搜索、筛选去重、排序后展示预览，用户确认才保存",
            JSONObject().put("name", strProp("歌单名")).put("description", strProp("歌单描述"))
                .put("queries", JSONObject().put("type", "array")
                    .put("items", JSONObject().put("type", "string"))
                    .put("description", "2-5 个搜索词，如 [\"周杰伦 情歌\",\"周杰伦 冬天\"]"))
                .put("count", intProp("目标首数，默认 20")),
            listOf("name", "queries")))
        arr.put(toolDef("create_playlist", "用已搜索到的歌曲 ref 创建歌单（需用户确认）",
            JSONObject().put("name", strProp("歌单名")).put("description", strProp("描述"))
                .put("refs", JSONObject().put("type", "array")
                    .put("items", JSONObject().put("type", "string"))
                    .put("description", "歌曲 ref 数组")),
            listOf("name", "refs")))
        arr.put(toolDef("add_to_playlist", "把歌曲加入已有歌单（需用户确认）",
            JSONObject().put("playlist_name", strProp("目标歌单名"))
                .put("refs", JSONObject().put("type", "array")
                    .put("items", JSONObject().put("type", "string"))),
            listOf("playlist_name", "refs")))
        arr.put(toolDef("get_recommendations", "基于用户偏好/心情/场景推荐真实歌曲",
            JSONObject().put("mood", strProp("心情或场景，如 晚上/伤感/运动"))
                .put("seed", strProp("种子歌曲或歌手，可省略"))
                .put("limit", intProp("首数默认 10")), emptyList()))
        arr.put(toolDef("play_music", "播放歌曲：传 ref 播已搜到的歌，传 query 先搜再播，不传则继续播放",
            JSONObject().put("ref", strProp("歌曲 ref")).put("query", strProp("歌名关键词")),
            emptyList()))
        arr.put(toolDef("pause_music", "暂停播放", JSONObject(), emptyList()))
        arr.put(toolDef("next_track", "下一首", JSONObject(), emptyList()))
        arr.put(toolDef("previous_track", "上一首", JSONObject(), emptyList()))
        arr.put(toolDef("get_player_state", "查看播放器状态与队列", JSONObject(), emptyList()))
        arr.put(toolDef("get_current_song", "查看当前播放歌曲详情", JSONObject(), emptyList()))
        arr.put(toolDef("get_user_music_profile", "分析用户音乐偏好画像", JSONObject(), emptyList()))
        arr.put(toolDef("set_ai_dj", "开关 AI DJ 连续播放",
            JSONObject().put("enabled", boolProp("是否开启")).put("mood", strProp("心情风格，可省略")),
            listOf("enabled")))
        return arr
    }

    private fun toolStatusText(name: String): String = when (name) {
        "search_music" -> "正在多音源找歌…"
        "search_artist" -> "正在查歌手…"
        "search_album" -> "正在查专辑…"
        "get_lyrics" -> "正在取真实歌词…"
        "get_music_charts" -> "正在看排行榜…"
        "get_playlist" -> "正在查看歌单…"
        "create_playlist_preview", "create_playlist" -> "正在整理歌单…"
        "add_to_playlist" -> "正在准备加入歌单…"
        "get_recommendations" -> "正在按你的偏好挑歌…"
        "play_music" -> "正在播放…"
        "pause_music", "next_track", "previous_track" -> "正在控制播放器…"
        "get_user_music_profile" -> "正在分析你的音乐品味…"
        "set_ai_dj" -> "正在设置 AI DJ…"
        else -> "正在处理…"
    }

    // ---------------- 工具执行 ----------------

    private fun refOf(track: Track): String {
        registry.entries.firstOrNull { it.value.key == track.key }?.let { return it.key }
        val ref = "t${++refSeq}"
        registry[ref] = track
        if (registry.size > 200) registry.remove(registry.keys.first())
        return ref
    }

    private fun trackJson(track: Track): JSONObject = JSONObject()
        .put("ref", refOf(track)).put("name", track.name)
        .put("artist", track.artistText).put("album", track.album)
        .put("source", track.sourceLabel)

    private fun tracksJson(tracks: List<Track>): String =
        JSONArray(tracks.map { trackJson(it) }).toString()

    /** 多音源聚合搜索：网易+QQ+Joox 并行，去重（同名同歌手优先网易）。 */
    suspend fun searchMulti(query: String, limit: Int = 10): List<Track> = coroutineScope {
        // 音源开关：关掉的平台不参与 AI 搜索
        val sources = listOf("netease", "qq", "joox")
            .filter { vm.store.isSourceEnabled(it) }
        val results = sources.map { s ->
            async { runCatching { vm.gd.search(s, query, 1, limit) }.getOrDefault(emptyList()) }
        }.awaitAll()
        val seen = mutableSetOf<String>()
        val merged = mutableListOf<Track>()
        // 交错合并保证多源都有曝光，网易排前
        val maxLen = results.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (list in results) {
                val t = list.getOrNull(i) ?: continue
                val dedupeKey = t.name.lowercase().trim() + "|" +
                    (t.artists.firstOrNull()?.lowercase()?.trim() ?: "")
                if (seen.add(dedupeKey)) merged.add(t)
            }
        }
        vm.gd.fillCovers(merged.take(limit)).also { filled ->
            filled.forEach { vm.rememberCover(it) }
        }
    }

    private suspend fun executeTool(name: String, args: JSONObject, reply: AiMsg): String {
        return try {
            when (name) {
                "search_music" -> {
                    val query = args.optString("query")
                    val source = args.optString("source", "all")
                    val limit = args.optInt("limit", 10).coerceIn(1, 30)
                    val tracks = if (source == "all" || source.isBlank()) {
                        searchMulti(query, limit)
                    } else {
                        vm.gd.fillCovers(vm.gd.search(source, query, 1, limit))
                    }
                    if (tracks.isNotEmpty()) reply.tracks = tracks
                    if (tracks.isEmpty()) "音源没有搜到「$query」的歌曲，如实告诉用户并建议换关键词。"
                    else "搜到 ${tracks.size} 首（卡片已展示）：${tracksJson(tracks)}"
                }
                "search_artist" -> {
                    val artistName = args.optString("name")
                    val tracks = searchMulti(artistName, 12)
                        .filter { t -> t.artists.any { it.contains(artistName) || artistName.contains(it) } }
                        .ifEmpty { searchMulti(artistName, 10) }
                    val artistId = tracks.firstOrNull { it.artistIds.isNotEmpty() }
                        ?.artistIds?.firstOrNull()
                    var brief = ""
                    if (artistId != null) {
                        brief = runCatching { vm.netease.artistDetail(artistId).brief }
                            .getOrDefault("")
                    }
                    if (tracks.isNotEmpty()) reply.tracks = tracks
                    "歌手「$artistName」${if (brief.isNotBlank()) "简介：${brief.take(300)}。" else ""}" +
                        "热门歌曲 ${tracks.size} 首：${tracksJson(tracks)}"
                }
                "search_album" -> {
                    val albumName = args.optString("name")
                    val found = searchMulti(albumName, 15)
                    val albumId = found.firstOrNull {
                        it.albumId.isNotBlank() && it.album.contains(albumName.take(4))
                    }?.albumId ?: found.firstOrNull { it.albumId.isNotBlank() }?.albumId
                    if (albumId != null) {
                        val detail = vm.netease.albumDetail(albumId)
                        val tracks = vm.gd.fillCovers(detail.tracks)
                        if (tracks.isNotEmpty()) reply.tracks = tracks
                        "专辑《${detail.name}》— ${detail.artist}，共 ${tracks.size} 首：${tracksJson(tracks)}"
                    } else {
                        val tracks = found.filter { it.album.isNotBlank() }
                        if (tracks.isNotEmpty()) reply.tracks = tracks
                        "没定位到完整专辑，相关歌曲 ${tracks.size} 首：${tracksJson(tracks)}"
                    }
                }
                "get_lyrics" -> {
                    val ref = args.optString("ref")
                    val track = registry[ref] ?: vm.player.state.value.current
                        ?: return "当前没有播放歌曲，也没有指定 ref，无法取歌词。"
                    val lines = vm.player.state.value
                        .takeIf { it.current?.key == track.key }?.lyrics
                        ?.takeIf { it.isNotEmpty() } ?: vm.gd.lyric(track)
                    if (lines.isEmpty()) {
                        "《${track.name}》音源没有返回歌词，如实告诉用户，不要编造歌词。"
                    } else {
                        val text = lines.take(120).joinToString("\n") { line ->
                            if (line.translation.isNotBlank()) {
                                "${line.text}（${line.translation}）"
                            } else line.text
                        }
                        "《${track.name}》— ${track.artistText} 真实歌词：\n$text"
                    }
                }
                "get_music_charts" -> {
                    val keyword = args.optString("chart")
                    val charts = vm.netease.toplists()
                    val target = charts.firstOrNull {
                        keyword.isNotBlank() && it.name.contains(keyword)
                    } ?: charts.firstOrNull { it.name.contains("热歌") } ?: charts.firstOrNull()
                        ?: return "排行榜暂时拿不到。"
                    val detail = vm.netease.playlistDetail(target.id)
                    val tracks = vm.gd.fillCovers(detail.tracks.take(15))
                    if (tracks.isNotEmpty()) reply.tracks = tracks
                    "榜单「${target.name}」前 ${tracks.size} 首：${tracksJson(tracks)}。" +
                        "其他可用榜单：${charts.take(8).joinToString("、") { it.name }}"
                }
                "get_playlist" -> {
                    val id = args.optString("id")
                    val pname = args.optString("name")
                    val userPlaylists = vm.store.userPlaylists.value
                    when {
                        id.isBlank() && pname.isBlank() -> {
                            "用户自建歌单 ${userPlaylists.size} 个：" +
                                userPlaylists.joinToString("；") {
                                    "《${it.name}》${it.tracks.size} 首"
                                }.ifBlank { "（暂无）" } +
                                "。收藏 ${vm.store.favorites.value.size} 首。"
                        }
                        else -> {
                            val mine = userPlaylists.firstOrNull {
                                it.id == id || it.name == pname
                            }
                            if (mine != null) {
                                if (mine.tracks.isNotEmpty()) reply.tracks = mine.tracks.take(20)
                                "歌单《${mine.name}》共 ${mine.tracks.size} 首：${tracksJson(mine.tracks.take(20))}"
                            } else if (id.isNotBlank()) {
                                val detail = vm.netease.playlistDetail(id)
                                val tracks = vm.gd.fillCovers(detail.tracks.take(20))
                                if (tracks.isNotEmpty()) reply.tracks = tracks
                                "歌单《${detail.summary.name}》共 ${detail.tracks.size} 首，前 ${tracks.size} 首：${tracksJson(tracks)}"
                            } else "没找到名为「$pname」的歌单。"
                        }
                    }
                }
                "create_playlist_preview" -> {
                    val queries = args.optJSONArray("queries")?.let { arr ->
                        (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
                    } ?: emptyList()
                    val count = args.optInt("count", 20).coerceIn(3, 50)
                    val preview = buildPlaylistPreview(
                        args.optString("name", "AI 歌单"),
                        args.optString("description"),
                        queries.ifEmpty { listOf(args.optString("name")) },
                        count,
                    )
                    if (preview.tracks.isEmpty()) {
                        "按这些搜索词没找到足够歌曲，告诉用户换个描述再试。"
                    } else {
                        reply.preview = preview
                        "已生成歌单预览《${preview.name}》${preview.tracks.size} 首并展示给用户，" +
                            "等用户点「保存歌单」确认，不要声称已保存。曲目：${tracksJson(preview.tracks)}"
                    }
                }
                "create_playlist" -> {
                    val refs = args.optJSONArray("refs")?.let { arr ->
                        (0 until arr.length()).map { arr.optString(it) }
                    } ?: emptyList()
                    val tracks = refs.mapNotNull { registry[it] }
                    if (tracks.isEmpty()) {
                        "refs 无效：只能用搜索结果里的 ref。先 search_music 再建歌单。"
                    } else {
                        reply.pending = AiPendingAction(
                            kind = "create_playlist",
                            title = "创建歌单《${args.optString("name", "AI 歌单")}》· ${tracks.size} 首",
                            playlistName = args.optString("name", "AI 歌单"),
                            description = args.optString("description"),
                            tracks = tracks,
                        )
                        "已生成待确认操作，用户确认后才会真正创建歌单。"
                    }
                }
                "add_to_playlist" -> {
                    val pname = args.optString("playlist_name")
                    val refs = args.optJSONArray("refs")?.let { arr ->
                        (0 until arr.length()).map { arr.optString(it) }
                    } ?: emptyList()
                    val tracks = refs.mapNotNull { registry[it] }
                    val target = vm.store.userPlaylists.value.firstOrNull { it.name == pname }
                    when {
                        tracks.isEmpty() -> "refs 无效，先搜索歌曲再加入歌单。"
                        target == null -> "没有名为「$pname」的自建歌单。现有歌单：" +
                            vm.store.userPlaylists.value.joinToString("、") { it.name }
                        else -> {
                            reply.pending = AiPendingAction(
                                kind = "add_to_playlist",
                                title = "把 ${tracks.size} 首歌加入《$pname》",
                                playlistId = target.id,
                                playlistName = pname,
                                tracks = tracks,
                            )
                            "已生成待确认操作，用户确认后才会加入。"
                        }
                    }
                }
                "get_recommendations" -> {
                    val mood = args.optString("mood")
                    val seed = args.optString("seed")
                    val limit = args.optInt("limit", 10).coerceIn(3, 20)
                    val tracks = recommendTracks(
                        listOf(mood, seed).filter { it.isNotBlank() }.joinToString(" "),
                        limit,
                    )
                    if (tracks.isNotEmpty()) {
                        reply.tracks = tracks
                        reply.isRecommendation = true
                    }
                    if (tracks.isEmpty()) "暂时没挑到合适的歌，如实告诉用户。"
                    else "推荐 ${tracks.size} 首（卡片已展示）：${tracksJson(tracks)}。" +
                        "结合用户偏好说明推荐理由。"
                }
                "play_music" -> {
                    val ref = args.optString("ref")
                    val query = args.optString("query")
                    when {
                        registry[ref] != null -> {
                            val track = registry[ref]!!
                            val queue = reply.tracks.ifEmpty { listOf(track) }
                            vm.player.playClicked(queue, track)
                            "已开始播放《${track.name}》— ${track.artistText}。"
                        }
                        query.isNotBlank() -> {
                            val results = searchMulti(query, 8)
                            if (results.isEmpty()) "没搜到「$query」，无法播放。"
                            else {
                                vm.player.playQueue(results, 0)
                                reply.tracks = results
                                "已开始播放《${results[0].name}》— ${results[0].artistText}。"
                            }
                        }
                        else -> {
                            if (!vm.player.state.value.isPlaying) vm.player.togglePlay()
                            "已继续播放。"
                        }
                    }
                }
                "pause_music" -> {
                    if (vm.player.state.value.isPlaying) vm.player.togglePlay()
                    "已暂停播放。"
                }
                "next_track" -> { vm.player.next(); "已切到下一首。" }
                "previous_track" -> { vm.player.previous(); "已切到上一首。" }
                "get_player_state" -> {
                    val s = vm.player.state.value
                    "状态：${if (s.isPlaying) "播放中" else "已暂停"}；" +
                        "当前：${s.current?.let { "《${it.name}》— ${it.artistText}" } ?: "无"}；" +
                        "队列 ${s.queue.size} 首，当前位置第 ${s.currentIndex + 1} 首；" +
                        "随机：${if (s.shuffle) "开" else "关"}；AI DJ：${if (aiStore.djEnabled) "开" else "关"}。" +
                        if (s.queue.isNotEmpty()) {
                            "队列曲目：" + s.queue.take(15).joinToString("、") { "《${it.name}》" }
                        } else ""
                }
                "get_current_song" -> {
                    val cur = vm.player.state.value.current
                    if (cur == null) "当前没有正在播放的歌曲。"
                    else {
                        reply.tracks = listOf(cur)
                        "当前歌曲：${tracksJson(listOf(cur))}，专辑《${cur.album}》，音源 ${cur.sourceLabel}。"
                    }
                }
                "get_user_music_profile" -> {
                    if (!aiStore.profileEnabled) {
                        "用户已关闭音乐画像采集，无法分析偏好。可以建议用户在模型管理里开启。"
                    } else {
                        "用户音乐画像：${profileSummary()}"
                    }
                }
                "set_ai_dj" -> {
                    val enabled = args.optBoolean("enabled")
                    setDj(enabled, args.optString("mood"))
                    if (enabled) "AI DJ 已开启，会根据当前歌曲风格自动续播，用户可随时关闭。"
                    else "AI DJ 已关闭，队列完全由用户控制。"
                }
                else -> "未知工具 $name，不要再调用它。"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "工具 $name 执行失败：${e.message ?: e.javaClass.simpleName}。如实告诉用户，不要编造结果。"
        }
    }

    /** 歌单生成：多搜索词真实搜索 → 去重 → 歌手交错排序 → 预览。 */
    suspend fun buildPlaylistPreview(
        name: String, description: String, queries: List<String>, count: Int,
    ): AiPlaylistPreview {
        val perQuery = (count / queries.size.coerceAtLeast(1)) + 6
        val pools = coroutineScope {
            queries.map { q ->
                async { runCatching { searchMulti(q, perQuery) }.getOrDefault(emptyList()) }
            }.awaitAll()
        }
        val disliked = aiStore.dislikedKeys()
        val seen = mutableSetOf<String>()
        val picked = mutableListOf<Track>()
        val maxLen = pools.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (pool in pools) {
                val t = pool.getOrNull(i) ?: continue
                val key = t.name.lowercase().trim() + "|" +
                    (t.artists.firstOrNull()?.lowercase()?.trim() ?: "")
                if (t.key in disliked) continue
                if (seen.add(key)) picked.add(t)
                if (picked.size >= count) break
            }
            if (picked.size >= count) break
        }
        // 歌手交错：避免同一歌手连排
        val ordered = mutableListOf<Track>()
        val remaining = picked.toMutableList()
        while (remaining.isNotEmpty()) {
            val lastArtist = ordered.lastOrNull()?.artists?.firstOrNull()
            val next = remaining.firstOrNull { it.artists.firstOrNull() != lastArtist }
                ?: remaining.first()
            ordered.add(next)
            remaining.remove(next)
        }
        ordered.forEach { refOf(it) }
        return AiPlaylistPreview(name, description, ordered)
    }

    /** 偏好推荐：心情/种子 + 常听歌手 + 收藏歌手 + 新歌，过滤不喜欢与刚听过的。 */
    suspend fun recommendTracks(hint: String, limit: Int): List<Track> {
        val queries = mutableListOf<String>()
        if (hint.isNotBlank()) queries.add(hint)
        if (aiStore.profileEnabled) {
            Stats.topArtists(vm.store.events.value, 3).forEach { queries.add(it.first) }
            vm.store.favorites.value.groupBy { it.artistText }
                .entries.sortedByDescending { it.value.size }.take(2)
                .forEach { queries.add(it.key) }
            vm.player.state.value.current?.artists?.firstOrNull()?.let { queries.add(it) }
        }
        if (queries.isEmpty()) queries.addAll(listOf("华语流行", "治愈"))
        val pools = coroutineScope {
            queries.distinct().take(4).map { q ->
                async { runCatching { searchMulti(q, limit) }.getOrDefault(emptyList()) }
            }.awaitAll()
        }
        val disliked = aiStore.dislikedKeys()
        val recentKeys = vm.store.recents.value.take(10).map { it.key }.toSet()
        val seen = mutableSetOf<String>()
        val out = mutableListOf<Track>()
        val maxLen = pools.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (pool in pools) {
                val t = pool.getOrNull(i) ?: continue
                if (t.key in disliked || t.key in recentKeys) continue
                val key = t.name.lowercase().trim() + "|" +
                    (t.artists.firstOrNull()?.lowercase()?.trim() ?: "")
                if (seen.add(key)) out.add(t)
                if (out.size >= limit) return out
            }
        }
        if (out.size < limit) {
            // 新歌兜底
            runCatching { vm.netease.newSongs() }.getOrDefault(emptyList())
                .filter { it.key !in disliked && seen.add(it.name.lowercase()) }
                .take(limit - out.size)
                .forEach { out.add(it) }
        }
        return vm.gd.fillCovers(out)
    }

    // ---------------- 确认操作执行（UI 调用） ----------------

    fun confirmPending(msg: AiMsg) {
        val pending = msg.pending ?: return
        if (pending.done) return
        when (pending.kind) {
            "create_playlist" -> {
                val p = vm.store.createPlaylist(pending.playlistName)
                pending.tracks.forEach { vm.store.addToPlaylist(p.id, it) }
                vm.toast("歌单《${pending.playlistName}》已保存")
            }
            "add_to_playlist" -> {
                pending.tracks.forEach { vm.store.addToPlaylist(pending.playlistId, it) }
                vm.toast("已加入《${pending.playlistName}》")
            }
            "favorite_tracks" -> {
                pending.tracks.forEach {
                    if (!vm.store.isFavorite(it)) vm.store.toggleFavorite(it)
                }
                vm.toast("已收藏 ${pending.tracks.size} 首")
            }
        }
        pending.done = true
        persist()
    }

    fun savePreview(msg: AiMsg) {
        val preview = msg.preview ?: return
        if (preview.savedPlaylistId.isNotBlank()) return
        val p = vm.store.createPlaylist(preview.name)
        preview.tracks.forEach { vm.store.addToPlaylist(p.id, it) }
        preview.savedPlaylistId = p.id
        vm.toast("歌单《${preview.name}》已保存")
        persist()
    }

    fun recordFeedback(track: Track, kind: String) {
        aiStore.recordFeedback(track.key, kind)
        // 反馈也沉淀为长期记忆，跨对话影响推荐
        if (aiStore.memory.enabled) {
            when (kind) {
                "like" -> aiStore.memory.add(
                    "喜欢《${track.name}》这类歌（${track.artistText}）", "feedback",
                )
                "dislike" -> aiStore.memory.add(
                    "不喜欢《${track.name}》这类歌（${track.artistText}），少推荐", "feedback",
                )
            }
        }
        vm.toast(if (kind == "like") "记下了，会多推这类" else "记下了，会少推这类")
    }

    // ---------------- AI DJ ----------------

    fun setDj(enabled: Boolean, mood: String = "") {
        aiStore.djEnabled = enabled
        if (mood.isNotBlank()) aiStore.djMood = mood
        _djStatus.value = if (enabled) {
            "AI DJ 已开启${if (aiStore.djMood.isNotBlank()) " · ${aiStore.djMood}" else ""}，会按当前风格自动续播"
        } else ""
        bump()
    }

    private var lastTrackKey: String? = null
    private var lastTrackStartedAt = 0L
    private var djFilling = false
    private val djPlayedKeys = mutableSetOf<String>()

    private fun observeDjAndSkips() {
        viewModelScopeSafe.launch {
            vm.player.state.collect { s ->
                val cur = s.current
                if (cur != null && cur.key != lastTrackKey) {
                    // 跳过记录：上一首听了不到 30 秒就切走
                    val prevKey = lastTrackKey
                    if (prevKey != null && aiStore.profileEnabled &&
                        System.currentTimeMillis() - lastTrackStartedAt in 3_000..30_000
                    ) {
                        aiStore.recordFeedback(prevKey, "skip")
                    }
                    lastTrackKey = cur.key
                    lastTrackStartedAt = System.currentTimeMillis()
                    djPlayedKeys.add(cur.key)
                    if (djPlayedKeys.size > 100) djPlayedKeys.clear()
                }
                // AI DJ：队列剩余 <=2 首时按当前风格续播，用户队列优先（只追加不替换）
                if (aiStore.djEnabled && cur != null && !djFilling &&
                    s.queue.isNotEmpty() && s.queue.size < 80 &&
                    s.currentIndex >= s.queue.size - 2
                ) {
                    djFilling = true
                    launch {
                        try {
                            val hint = listOf(
                                aiStore.djMood,
                                cur.artists.firstOrNull() ?: "",
                            ).filter { it.isNotBlank() }.joinToString(" ")
                            val candidates = recommendTracks(hint, 8)
                                .filter {
                                    it.key !in djPlayedKeys &&
                                        s.queue.none { q -> q.key == it.key }
                                }
                                .take(3)
                            if (candidates.isNotEmpty()) {
                                vm.player.enqueue(candidates)
                                _djStatus.value = "AI DJ 已续上 ${candidates.size} 首：" +
                                    candidates.joinToString("、") { "《${it.name}》" }
                            }
                        } catch (e: Exception) {
                            _djStatus.value = "AI DJ 续播失败，稍后重试"
                        } finally {
                            djFilling = false
                        }
                    }
                }
            }
        }
    }

    /** 模型连接测试（UI 调用），更新连接状态。 */
    suspend fun testConfig(cfg: AiModelConfig, apiKey: String?): String {
        val key = apiKey ?: if (cfg.builtin) "" else aiStore.keys.get(cfg.id)
        var effective = cfg
        if (cfg.builtin && cfg.modelId.isBlank()) {
            val (ok, model) = AiClient.builtinStatus()
            if (!ok) return "云端 AI 未配置"
            effective = cfg.copy(modelId = model)
        }
        val result = AiClient(effective, key).testConnection()
        if (aiStore.activeId.value == cfg.id) {
            _connState.value = "已连接 · ${effective.modelId}"
        }
        return result
    }
}
