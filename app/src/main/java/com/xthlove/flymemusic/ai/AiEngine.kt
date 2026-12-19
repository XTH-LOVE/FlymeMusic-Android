package com.xthlove.flymemusic.ai

import androidx.lifecycle.viewModelScope
import com.xthlove.flymemusic.data.ExtraApi
import com.xthlove.flymemusic.data.SceneTogetherSession
import com.xthlove.flymemusic.data.Stats
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.player.PlayMode
import com.xthlove.flymemusic.ui.AppViewModel
import com.xthlove.flymemusic.ui.SceneTogether
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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

    /**
     * 生成忙碌期的排队消息（只排一条）：忙碌时 send 不再静默丢弃，
     * 先排队、当前回复结束（或用户点停止）后自动发出；已有一条排队
     * 时再发返回 false 并提示，调用方保留输入不清空。
     * conversationId 绑定排队时的对话，发出时切回该对话，绝不串话。
     */
    private data class QueuedSend(
        val text: String,
        val imageDataUrl: String?,
        val imageMarker: Boolean,
        val conversationId: String?,
    )
    private val _queued = MutableStateFlow<QueuedSend?>(null)
    /** 排队中消息的展示文本（null=无排队），AI 页胶囊条用。 */
    val queuedText: StateFlow<String?> =
        kotlinx.coroutines.flow.MutableStateFlow<String?>(null).also { out ->
            // 与 _queued 同步的只读投影（避免把内部结构暴露给 UI）
            viewModelScopeSafe.launch {
                _queued.collect { q ->
                    out.value = q?.text?.ifBlank { "图片消息" }
                }
            }
        }
    private val _connState = MutableStateFlow("未检测")
    val connState: StateFlow<String> = _connState
    private val _djStatus = MutableStateFlow("")
    val djStatus: StateFlow<String> = _djStatus

    private var job: Job? = null
    private var client: AiClient? = null

    /**
     * 停止代次：stop() 自增。已收到但还没执行的工具调用、下一轮
     * 模型请求都先核代次，点停止后绝不继续执行（旧版只 cancel
     * job/client，响应已收完时工具循环仍会把工具跑完，如自动
     * 播放/切歌/建歌单在用户点停止后照样发生）。
     */
    @Volatile private var stopEpoch = 0

    private fun checkNotStopped(epoch: Int) {
        if (epoch != stopEpoch) throw CancellationException("已停止生成")
    }

    /**
     * 取 Key：解密失败明确抛原因；根本没存过 Key 也先说清，
     * 不拿无鉴权请求去撞 401 再误报「Key 无效」。
     * 本机回环（Ollama）免 Key。任何情况都不清除配置/已选模型。
     */
    private fun resolveApiKey(cfg: AiModelConfig): String {
        if (cfg.builtin) return ""
        val key = aiStore.keys.get(cfg.id)
        if (key.isNotBlank()) return key
        if (aiStore.keys.hasStored(cfg.id)) {
            throw IllegalStateException(
                aiStore.keys.lastError
                    ?: "已保存的 API Key 暂时读不出来，原 Key 还在，稍后再试"
            )
        }
        if (AiBaseUrl.isLoopback(cfg.baseUrl)) return ""
        throw IllegalStateException(
            "「${cfg.name}」还没保存 Key，请在模型管理里填一次；" +
                "已选模型 ${cfg.modelId.ifBlank { "（未选）" }} 保留着，不用重选"
        )
    }

    /**
     * 工具搜索结果注册表：ref -> 真实 Track，模型只能引用这里的歌。
     * 打开历史对话时按消息顺序重建（见 rebuildRegistry），重启后
     * 「收藏第二组第 11 首」这类引用仍能落到界面上那首歌；
     * ref 按重建顺序确定性分配，同一对话每次重建结果一致。
     */
    private val registry = LinkedHashMap<String, Track>()
    private var refSeq = 0
    /** 忙碌期切对话时 registry 待重建标记（在途工具的 ref 不能中途换义）。 */
    private var registryRebuildPending = false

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
        AiBaseUrl.errorOrNull(cfg.baseUrl)?.let {
            return AiOneShot(null, error = it)
        }
        val apiKey = try {
            resolveApiKey(cfg)
        } catch (e: IllegalStateException) {
            return AiOneShot(null, error = e.message ?: "API Key 读取失败")
        }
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
        // 重启/切对话后重建引用注册表：历史里可见的每组每首重新
        // 分配稳定 ref，模型下一轮按上下文里的组/序/ref 选歌不落空。
        // 忙碌期先标记待重建，在途一轮的工具 ref 不能中途被换义，
        // 本轮收尾（finally）再按当前对话重建。
        if (_busy.value) registryRebuildPending = true
        else rebuildRegistry(_conversation.value)
        bump()
    }

    fun newConversation() {
        _conversation.value = null
        // 新对话不继承旧对话的 ref：模型幻觉引用旧 ref 时工具直接
        // 判定无效，而不是误操作上一段对话的歌。
        if (_busy.value) registryRebuildPending = true
        else rebuildRegistry(null)
        bump()
    }

    /**
     * 按对话消息顺序重建 registry：每条助手消息的全部可见曲目
     * （多组、每组界面可见前 12 首；歌单预览可见前 8 首）依次
     * 注册。顺序固定 => 同一对话重启前后 ref 分配一致。
     */
    private fun rebuildRegistry(conv: AiConversation?) {
        registry.clear()
        refSeq = 0
        registryRebuildPending = false
        conv?.messages?.forEach { msg -> registerVisibleTracks(msg) }
    }

    /** 把一条消息的全部可见曲目注册进 registry（已注册的保持原 ref）。 */
    private fun registerVisibleTracks(msg: AiMsg) {
        visibleGroups(msg).forEach { group ->
            group.tracks.take(VISIBLE_PER_GROUP).forEach { refOf(it) }
        }
        visiblePreviews(msg).forEach { preview ->
            preview.tracks.take(VISIBLE_PER_PREVIEW).forEach { refOf(it) }
        }
        visiblePendings(msg).forEach { pending ->
            pending.tracks.take(VISIBLE_PER_PENDING).forEach { refOf(it) }
        }
    }

    /** 界面实际展示的歌曲组（与 AiPage 口径一致：无分组时 tracks 为一组）。 */
    private fun visibleGroups(msg: AiMsg): List<AiTrackGroup> =
        msg.trackGroups.ifEmpty {
            if (msg.tracks.isNotEmpty()) {
                listOf(AiTrackGroup("歌曲", msg.tracks))
            } else emptyList()
        }

    private fun visiblePreviews(msg: AiMsg): List<AiPlaylistPreview> =
        msg.previews.ifEmpty { listOfNotNull(msg.preview) }

    private fun visiblePendings(msg: AiMsg): List<AiPendingAction> =
        msg.pendings.ifEmpty { listOfNotNull(msg.pending) }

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
        } else if (AiBaseUrl.errorOrNull(cfg.baseUrl) != null) {
            "接口地址需改成 https://"
        } else if (!aiStore.keys.hasStored(cfg.id) &&
            !AiBaseUrl.isLoopback(cfg.baseUrl)
        ) {
            // 只查「存没存」，不在这里解密：有存档就当 Key 还在，
            // 暂时读不出由真正发请求时区分提示，不先吓用户重填。
            "还没保存 Key · ${cfg.modelId}"
        } else {
            "待检测 · ${cfg.modelId}"
        }
    }

    // ---------------- 发送主流程 ----------------

    fun stop() {
        stopEpoch++ // 先作废已收到未执行的工具调用，再断连接/取消任务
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
        // 排队消息不因停止而丢弃：停掉当前这轮后立刻发出排队那条
        dispatchQueuedIfIdle()
    }

    fun regenerate() {
        // 忙碌/有排队时不重生成：先删消息再排队会把上下文删乱
        if (_busy.value || _queued.value != null) {
            vm.toast("正在回复中，等这条结束再重新生成")
            return
        }
        val conv = _conversation.value ?: return
        val lastUser = conv.messages.lastOrNull { it.role == "user" } ?: return
        // 移除最后一轮 assistant 回复后重发；附图一并带上
        // （旧版只重发文字，图片对话重新生成就丢图）
        while (conv.messages.isNotEmpty() && conv.messages.last().role == "assistant") {
            conv.messages.removeAt(conv.messages.lastIndex)
        }
        conv.messages.remove(lastUser)
        bump()
        send(
            lastUser.text,
            imageDataUrl = lastUser.imageDataUrl,
            imageMarker = lastUser.hasImage,
        )
    }

    /**
     * 发送一条消息。返回 true=已受理（立即发送或忙碌期排队一条，
     * 当前回复结束后自动发出）；false=未受理（空消息，或已有一条
     * 排队），调用方必须保留输入/语音文本，不得静默丢弃。
     */
    fun send(
        text: String, imageDataUrl: String? = null,
        imageMarker: Boolean = false,
    ): Boolean {
        val trimmed = text.trim()
        if (trimmed.isBlank() && imageDataUrl == null) return false
        if (_busy.value) {
            if (_queued.value != null) {
                vm.toast("已有一条排队消息，等它发出后再发下一条")
                return false
            }
            _queued.value = QueuedSend(
                trimmed, imageDataUrl, imageMarker,
                _conversation.value?.id,
            )
            vm.toast("已排队，当前回复结束后自动发送")
            return true
        }
        startSend(trimmed, imageDataUrl, imageMarker)
        return true
    }

    /** 取消排队消息，返回其文本供页面放回输入框（用户主动取消也不丢字）。 */
    fun cancelQueued(): String? {
        val q = _queued.value ?: return null
        _queued.value = null
        return q.text
    }

    /**
     * 空闲时发出排队消息：先切回排队时绑定的对话（期间用户切走
     * 看历史也不会串话；该对话已被删则落到新对话，消息不丢），
     * 再走正常发送。忙碌期切对话遗留的 registry 重建也在这里补。
     */
    private fun dispatchQueuedIfIdle() {
        if (_busy.value) return
        val q = _queued.value
        if (q == null) {
            if (registryRebuildPending) rebuildRegistry(_conversation.value)
            return
        }
        _queued.value = null
        if (q.conversationId != _conversation.value?.id) {
            openConversation(q.conversationId)
        } else if (registryRebuildPending) {
            rebuildRegistry(_conversation.value)
        }
        startSend(q.text, q.imageDataUrl, q.imageMarker)
    }

    private fun startSend(
        trimmed: String, imageDataUrl: String?,
        imageMarker: Boolean,
    ) {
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
                hasImage = imageDataUrl != null || imageMarker,
                imageDataUrl = imageDataUrl,
            ),
        )
        val reply = AiMsg(UUID.randomUUID().toString(), "assistant", toolStatus = "思考中…")
        conv.messages.add(reply)
        _busy.value = true
        persist()

        val epoch = stopEpoch
        job = viewModelScopeSafe.launch {
            try {
                // 确定性播放指令本地直达（暂停/切歌/播放某首），不依赖模型
                if (imageDataUrl == null && tryLocalCommand(trimmed, reply)) {
                    checkNotStopped(epoch)
                    reply.toolStatus = null
                    persist()
                    return@launch
                }
                runModelLoop(conv, reply, imageDataUrl, epoch)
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
                // 旧任务迟到收尾不许清掉新一轮的 busy（停止后立刻重发）
                if (epoch == stopEpoch) _busy.value = false
                reply.toolStatus = null
                // 落盘前最后一道清洗：协议块/元数据/半截标记不进历史
                if (reply.text.isNotBlank()) {
                    reply.text = AiTextCleaner.cleanFinal(reply.text)
                }
                persist()
                // 忙碌期排队的那条在这里自动发出（停止路径已发则为空操作）
                dispatchQueuedIfIdle()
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
            // 收藏当前歌曲
            t in listOf("收藏", "收藏这首", "收藏这首歌", "喜欢这首", "喜欢这首歌") -> {
                val cur = vm.player.state.value.current
                reply.text = when {
                    cur == null -> "当前没有正在播放的歌曲，先让我找一首吧。"
                    vm.store.isFavorite(cur) -> "《${cur.name}》已经在收藏里了。"
                    else -> {
                        vm.store.toggleFavorite(cur)
                        addTracks(reply, "已收藏", listOf(cur))
                        "已收藏《${cur.name}》— ${cur.artistText}。"
                    }
                }
                return true
            }
            t in listOf("取消收藏", "取消收藏这首", "不喜欢这首") -> {
                val cur = vm.player.state.value.current
                reply.text = when {
                    cur == null -> "当前没有正在播放的歌曲。"
                    !vm.store.isFavorite(cur) -> "《${cur.name}》本来就不在收藏里。"
                    else -> {
                        vm.store.toggleFavorite(cur)
                        "已取消收藏《${cur.name}》。"
                    }
                }
                return true
            }
            // 播放模式
            t in listOf("随机播放", "单曲循环", "列表循环", "顺序播放") -> {
                val mode = when (t) {
                    "随机播放" -> PlayMode.SHUFFLE
                    "单曲循环" -> PlayMode.REPEAT_ONE
                    "列表循环" -> PlayMode.REPEAT_ALL
                    else -> PlayMode.SEQUENCE
                }
                vm.player.setPlayMode(mode)
                reply.text = "已切换为${mode.label}。"
                return true
            }
            // 当前歌曲 / 当前歌词行（本地直答，不依赖模型）
            t in listOf("这首歌叫什么", "现在播的什么", "当前歌曲", "正在播放什么") -> {
                val cur = vm.player.state.value.current
                reply.text = if (cur == null) "当前没有正在播放的歌曲。"
                    else "正在播放《${cur.name}》— ${cur.artistText}，专辑《${cur.album}》。"
                if (cur != null) addTracks(reply, "当前歌曲", listOf(cur))
                return true
            }
            t in listOf("刚才那句", "刚才那句歌词", "这句歌词", "当前歌词") -> {
                val player = vm.player.state.value
                val posMs = vm.player.currentPositionMs()
                val idx = player.lyrics.indexOfLast { it.timeMs <= posMs }
                reply.text = when {
                    player.current == null -> "当前没有正在播放的歌曲。"
                    player.lyrics.isEmpty() ->
                        "《${player.current.name}》的歌词还没加载出来，稍等一下再问我。"
                    idx < 0 -> "歌曲刚开始，第一句是「${player.lyrics.first().text}」。"
                    else -> {
                        val line = player.lyrics[idx]
                        "刚才唱到的是「${line.text}」" +
                            (line.translation.takeIf { it.isNotBlank() }
                                ?.let { "（译：$it）" } ?: "") +
                            "。想让我解读这句的意思，直接问就行。"
                    }
                }
                return true
            }
            // 一起听
            t in listOf("一起听", "打开一起听", "一起听状态") -> {
                val session = SceneTogetherSession.state.value
                if (t == "一起听状态" && session.isInRoom) {
                    reply.text = "一起听房间口令 " +
                        "${session.shortCode.ifBlank { session.roomId }}，" +
                        "你是${if (session.isHost) "房主" else "成员"}，" +
                        "成员 ${session.members.size} 人" +
                        if (session.unreadChat > 0) {
                            "，有 ${session.unreadChat} 条未读聊天。"
                        } else "。"
                } else {
                    vm.navigate(SceneTogether())
                    reply.text = "已打开一起听页面。"
                }
                return true
            }
            t in listOf("退出一起听", "离开房间", "退出房间") -> {
                val session = SceneTogetherSession.state.value
                reply.text = if (!session.isInRoom) "当前不在一起听房间里。"
                    else {
                        SceneTogetherSession.leave()
                        "已退出一起听房间，当前播放不受影响。"
                    }
                return true
            }
            t in listOf("清空队列", "清空播放队列") -> {
                vm.player.clearQueue()
                reply.text = "已清空队列，只保留当前歌曲继续播放。"
                return true
            }
            t in listOf("取消定时", "取消定时关闭") -> {
                vm.player.setSleepTimer(0)
                vm.player.setSleepAfterCurrent(false)
                reply.text = "已取消定时关闭。"
                return true
            }
            t in listOf("播完这首停", "播完当前歌曲后停止", "听完这首就停") -> {
                vm.player.setSleepAfterCurrent(true)
                reply.text = "已设置：播完当前歌曲后自动停止。"
                return true
            }
        }
        // 按组/序引用界面可见曲目：「收藏第二组第 11 首」本地确定性
        // 落点（重启打开历史对话后也准，不依赖模型猜 ref）。
        // 以最近一条带歌曲组的助手消息为准，组/序与界面编号一致，
        // 每组只认界面可见的前 12 首。
        Regex(
            "^(收藏|取消收藏|播放|加入队列|下一首播放|下一首放)" +
                "第([0-9一二三四五六七八九十]+)组" +
                "第([0-9一二三四五六七八九十]+)首歌?$",
        ).find(t)?.let { m ->
            val groupNo = parseCnNumber(m.groupValues[2])
            val trackNo = parseCnNumber(m.groupValues[3])
            // 向后找最近一条能满足该组/序的结果：中间的「已收藏」
            // 单曲回执组不遮挡更早的多组列表
            val allMessages = _conversation.value?.messages ?: emptyList()
            val groups = allMessages.lastOrNull { msg ->
                visibleGroups(msg).getOrNull(groupNo - 1)
                    ?.tracks?.take(VISIBLE_PER_GROUP)
                    ?.getOrNull(trackNo - 1) != null
            }?.let { visibleGroups(it) }
                ?: allMessages.lastOrNull {
                    visibleGroups(it).isNotEmpty()
                }?.let { visibleGroups(it) }
                ?: emptyList()
            val group = groups.getOrNull(groupNo - 1)
            val track = group?.tracks?.take(VISIBLE_PER_GROUP)
                ?.getOrNull(trackNo - 1)
            if (group == null || track == null) {
                reply.text = when {
                    groups.isEmpty() ->
                        "这段对话里还没有歌曲列表，先让我找几首歌吧。"
                    group == null ->
                        "最近一次结果只有 ${groups.size} 组，没有第 $groupNo 组。"
                    else ->
                        "第 $groupNo 组界面上只展示前 " +
                            "${minOf(group.tracks.size, VISIBLE_PER_GROUP)} 首，" +
                            "没有第 $trackNo 首。"
                }
                return true
            }
            // 注册表同步登记，保证后续模型轮次引用同一 ref
            refOf(track)
            when (m.groupValues[1]) {
                "收藏" -> {
                    if (vm.store.isFavorite(track)) {
                        reply.text = "第 $groupNo 组第 $trackNo 首《${track.name}》" +
                            "已经在收藏里了。"
                    } else {
                        vm.store.toggleFavorite(track)
                        addTracks(reply, "已收藏", listOf(track))
                        reply.text = "已收藏第 $groupNo 组第 $trackNo 首" +
                            "《${track.name}》— ${track.artistText}。"
                    }
                }
                "取消收藏" -> {
                    if (!vm.store.isFavorite(track)) {
                        reply.text = "第 $groupNo 组第 $trackNo 首《${track.name}》" +
                            "本来就不在收藏里。"
                    } else {
                        vm.store.toggleFavorite(track)
                        reply.text = "已取消收藏第 $groupNo 组第 $trackNo 首" +
                            "《${track.name}》。"
                    }
                }
                "播放" -> {
                    vm.player.playClicked(group.tracks, track, trackNo - 1)
                    addTracks(reply, "为你播放", listOf(track))
                    reply.text = "为你播放第 $groupNo 组第 $trackNo 首" +
                        "《${track.name}》— ${track.artistText}。"
                }
                "加入队列" -> {
                    vm.player.addToQueue(track)
                    addTracks(reply, "已加入队列", listOf(track))
                    reply.text = "第 $groupNo 组第 $trackNo 首《${track.name}》" +
                        "已加入播放队列末尾。"
                }
                else -> { // 下一首播放 / 下一首放
                    vm.player.playNext(track)
                    addTracks(reply, "已加入队列", listOf(track))
                    reply.text = "第 $groupNo 组第 $trackNo 首《${track.name}》" +
                        "已设为下一首播放。"
                }
            }
            return true
        }
        // 定时关闭 N 分钟
        Regex("^(?:定时关闭|定时|睡眠定时)\\s*(\\d{1,3})\\s*分钟$")
            .find(text.trim())?.let { m ->
                val minutes = m.groupValues[1].toInt()
                vm.player.setSleepTimer(minutes)
                reply.text = "已设置定时关闭：$minutes 分钟后自动暂停。"
                return true
            }
        // 快进/快退 N 秒
        Regex("^(快进|快退)\\s*(\\d{1,3})\\s*秒$")
            .find(text.trim())?.let { m ->
                val delta = m.groupValues[2].toInt() *
                    if (m.groupValues[1] == "快进") 1 else -1
                val target = (vm.player.currentPositionMs() + delta * 1000L)
                    .coerceAtLeast(0)
                vm.player.seekTo(target)
                reply.text = "已${m.groupValues[1]} ${m.groupValues[2]} 秒，" +
                    "到第 ${target / 1000} 秒。"
                return true
            }
        // 加入队列 / 下一首播放《X》
        Regex("^(加入队列|下一首播放|下一首放)\\s*《?(.+?)》?$")
            .find(text.trim())?.let { m ->
                val query = m.groupValues[2].trim()
                if (query.isNotBlank() && query.length <= 40) {
                    reply.toolStatus = "正在找《$query》…"
                    bump()
                    val results = searchMulti(query, 5)
                    if (results.isEmpty()) {
                        reply.text = "没找到《$query》，换个关键词试试。"
                    } else {
                        val track = results[0]
                        if (m.groupValues[1] == "加入队列") {
                            vm.player.addToQueue(track)
                            reply.text = "《${track.name}》已加入播放队列末尾。"
                        } else {
                            vm.player.playNext(track)
                            reply.text = "《${track.name}》已设为下一首播放。"
                        }
                        addTracks(reply, "已加入队列", listOf(track))
                    }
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
                    addTracks(reply, "为你播放", results)
                    return true
                }
                reply.text = "没找到《$query》，换个关键词或歌手名试试。"
                return true
            }
        }
        return false
    }

    /** 中文/阿拉伯数字解析（组/序引用用）：一..九十九，解析失败返回 0。 */
    private fun parseCnNumber(raw: String): Int {
        raw.toIntOrNull()?.let { return it }
        val digits = mapOf(
            '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5,
            '六' to 6, '七' to 7, '八' to 8, '九' to 9,
        )
        return when {
            raw.length == 1 && raw[0] == '十' -> 10
            raw.length == 1 -> digits[raw[0]] ?: 0
            raw.length == 2 && raw[0] == '十' -> 10 + (digits[raw[1]] ?: 0)
            raw.length == 2 && raw[1] == '十' -> (digits[raw[0]] ?: 0) * 10
            raw.length == 3 && raw[1] == '十' ->
                (digits[raw[0]] ?: 0) * 10 + (digits[raw[2]] ?: 0)
            else -> 0
        }
    }

    /** 模型失败兜底：找歌/建歌单/推荐用真实音源本地完成，不假装模型回答。 */
    private suspend fun tryLocalFallback(text: String, reply: AiMsg, cause: Exception): Boolean {
        return try {
            when {
                // 模型不可用时确定性意图仍本地完成（不假装模型回答）
                text.contains("歌词") -> {
                    val cur = vm.player.state.value.current
                    if (cur == null) return false
                    val lines = vm.player.state.value.lyrics
                        .takeIf { it.isNotEmpty() } ?: vm.gd.lyric(cur)
                    if (lines.isEmpty()) return false
                    val posMs = vm.player.currentPositionMs()
                    val idx = lines.indexOfLast { it.timeMs <= posMs }
                    reply.text = "模型暂时不可用（${cause.message}），先给你真实歌词。" +
                        (if (idx >= 0) "当前唱到「${lines[idx].text}」。\n" else "\n") +
                        lines.take(40).joinToString("\n") { it.text }
                    true
                }
                text.contains("榜单") || text.contains("排行") -> {
                    val charts = vm.netease.toplists()
                    val target = charts.firstOrNull { it.name.contains("热歌") }
                        ?: charts.firstOrNull() ?: return false
                    val detail = vm.netease.playlistDetail(target.id)
                    val tracks = vm.gd.fillCovers(detail.tracks.take(15))
                    if (tracks.isEmpty()) return false
                    addTracks(reply, "榜单 · ${target.name}", tracks)
                    reply.text = "模型暂时不可用（${cause.message}），" +
                        "这是「${target.name}」前 ${tracks.size} 首，点任意一首就能听。"
                    true
                }
                text.contains("一起听") -> {
                    val session = SceneTogetherSession.state.value
                    reply.text = if (session.isInRoom) {
                        "模型暂时不可用（${cause.message}）。一起听房间口令 " +
                            "${session.shortCode.ifBlank { session.roomId }}，" +
                            "成员 ${session.members.size} 人。"
                    } else {
                        vm.navigate(SceneTogether())
                        "模型暂时不可用（${cause.message}），已为你打开一起听页面。"
                    }
                    true
                }
                text.contains("歌单") -> {
                    val preview = buildPlaylistPreview(text, text, listOf(text), 20)
                    if (preview.tracks.isEmpty()) return false
                    addPreview(reply, preview)
                    reply.text = "模型暂时不可用（${cause.message}），我先按你的描述从真实音源" +
                        "整理了一份歌单预览，确认后保存。"
                    true
                }
                text.contains("推荐") || text.contains("找歌") || text.contains("听什么") -> {
                    val tracks = recommendTracks(text, 10)
                    if (tracks.isEmpty()) return false
                    addTracks(reply, "为你推荐", tracks)
                    reply.isRecommendation = true
                    reply.text = "模型暂时不可用（${cause.message}），先按你的听歌偏好" +
                        "从真实音源挑了这些。"
                    true
                }
                else -> false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { false }
    }

    // ---------------- 模型循环（流式 + 工具） ----------------

    private suspend fun runModelLoop(
        conv: AiConversation, reply: AiMsg, imageDataUrl: String?,
        epoch: Int,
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
        AiBaseUrl.errorOrNull(cfg.baseUrl)?.let { throw IllegalStateException(it) }
        val apiKey = resolveApiKey(cfg)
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
            checkNotStopped(epoch)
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
            // 响应收完与执行工具之间用户点了停止：工具一个都不执行
            checkNotStopped(epoch)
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
                // 每个工具执行前都核停止代次+协程取消：点停止后
                // 已收到的剩余工具调用全部作废，不再播放/切歌/建歌单
                checkNotStopped(epoch)
                currentCoroutineContext().ensureActive()
                reply.toolStatus = toolStatusText(call.name)
                bump()
                val result = executeTool(call.name, parseArgs(call.arguments), reply)
                checkNotStopped(epoch)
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

    /**
     * 发一轮生成请求：不自动重试。
     * 旧版 5xx/网络错误自动重发一次：POST 生成请求可能已在上游
     * 生成并计费（5xx/断连发生在生成之后），重发 = 重复计费，
     * 还可能重复产出工具调用。现只发一次（请求带 Idempotency-Key
     * 幂等标记，见 AiClient），失败明确报错由用户决定是否重发；
     * 已流出的半截正文回滚，不留粘连乱码。
     */
    private suspend fun completeWithRetry(
        c: AiClient, messages: JSONArray, tools: JSONArray?,
        onDelta: (String) -> Unit,
        onRetryReset: () -> Unit = {},
    ): AiCompletion {
        try {
            return c.complete(messages, tools, onDelta)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AiHttpException) {
            onRetryReset()
            throw e
        } catch (e: Exception) {
            onRetryReset()
            throw IllegalStateException(
                "网络请求失败：${e.message ?: e.javaClass.simpleName}。" +
                    "为避免重复计费没有自动重试，确认网络后点「重新生成」"
            )
        }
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

    /**
     * 一条消息的全部可见曲目序列化：歌曲组按界面顺序编号
     * （第 1 组/第 2 组…，每组可见前 12 首，组内序从 1 起），
     * 每首带稳定 ref；歌单预览（可见前 8 首）与待确认操作
     * （可见前 5 首）单独标注、不占组号，避免与用户说的
     * 「第 N 组」错位。序列化同时把这些歌登记进 registry，
     * 模型回传的 ref 在工具执行时必然能解析。
     */
    private fun visibleTracksText(msg: AiMsg): String = buildString {
        visibleGroups(msg).forEachIndexed { gi, group ->
            val visible = group.tracks.take(VISIBLE_PER_GROUP)
            if (visible.isEmpty()) return@forEachIndexed
            val title = group.title.replace(Regex("[\\[\\]\\n]"), " ").trim()
            append(
                "\n[第${gi + 1}组「$title」共${group.tracks.size}首" +
                    "，界面可见前${visible.size}首：",
            )
            append(visible.mapIndexed { i, t ->
                "${i + 1}. ${refOf(t)}《${t.name}》${t.artistText}"
            }.joinToString("；"))
            append("]")
        }
        visiblePreviews(msg).forEach { preview ->
            val visible = preview.tracks.take(VISIBLE_PER_PREVIEW)
            if (visible.isEmpty()) return@forEach
            append(
                "\n[歌单预览《${preview.name}》共${preview.tracks.size}首" +
                    "，界面可见前${visible.size}首：",
            )
            append(visible.mapIndexed { i, t ->
                "${i + 1}. ${refOf(t)}《${t.name}》${t.artistText}"
            }.joinToString("；"))
            append("]")
        }
        visiblePendings(msg).forEach { pending ->
            val visible = pending.tracks.take(VISIBLE_PER_PENDING)
            if (visible.isEmpty()) return@forEach
            append(
                "\n[待确认操作「${pending.title}」共${pending.tracks.size}首" +
                    "，界面可见前${visible.size}首：",
            )
            append(visible.mapIndexed { i, t ->
                "${i + 1}. ${refOf(t)}《${t.name}》${t.artistText}"
            }.joinToString("；"))
            append("]")
        }
    }

    private fun buildMessages(
        conv: AiConversation, imageDataUrl: String?, cfg: AiModelConfig,
    ): JSONArray {
        val arr = JSONArray()
        arr.put(JSONObject().put("role", "system").put("content", systemPrompt(cfg)))
        // 上下文管理：最近 16 条原文 + 更早对话的本地摘要。
        // 旧版硬切 16 条，长对话里用户早先说的偏好/歌单需求直接消失，
        // 模型会「失忆」；摘要由本地抽取每轮要点（不调模型、不编造），
        // 总量封顶控制成本。
        val allHistory = conv.messages.dropLast(1)
        val history = allHistory.takeLast(16)
        val older = allHistory.dropLast(16)
        if (older.isNotEmpty()) {
            arr.put(
                JSONObject().put("role", "system").put(
                    "content",
                    "以下是本对话更早部分的本地摘要（原文已省略，" +
                        "细节以用户最新说法为准）：\n" + summarizeHistory(older),
                ),
            )
        }
        history.forEach { msg ->
            val content = buildString {
                // 历史里的旧乱码尾巴不喂回模型，避免它照着续写
                val body = if (msg.role == "assistant") {
                    AiTextCleaner.cleanFinal(msg.text)
                } else msg.text
                append(body.take(4000))
                // 全部可见曲目按组序列化（多组、每组界面可见前 12 首，
                // 带组号/组内序/稳定 ref）：旧版只带扁平前 10 首，
                // 「第二组第 11 首」在上下文里根本不存在，模型只能瞎选。
                append(visibleTracksText(msg))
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

    /**
     * 更早对话的本地要点摘要：逐轮抽用户诉求与助手结论，封顶 6000 字。
     * 可见曲目以紧凑形式带组号/组内序/ref（每组前 12 首全带），
     * 用户隔很多轮再说「收藏第二组第 11 首」仍有据可依；
     * 摘要同时登记 registry，ref 不落空。
     */
    private fun summarizeHistory(older: List<AiMsg>): String {
        val sb = StringBuilder()
        for (msg in older) {
            val body = if (msg.role == "assistant") {
                AiTextCleaner.cleanFinal(msg.text)
            } else msg.text
            val line = body.replace(Regex("\\s+"), " ").trim()
            val groups = visibleGroups(msg)
            if (line.isBlank() && groups.isEmpty() && msg.preview == null) {
                continue
            }
            val who = if (msg.role == "user") "用户" else "助手"
            sb.append("- ").append(who).append("：")
                .append(line.take(if (msg.role == "user") 90 else 110))
            groups.forEachIndexed { gi, group ->
                val visible = group.tracks.take(VISIBLE_PER_GROUP)
                if (visible.isEmpty()) return@forEachIndexed
                sb.append("（第${gi + 1}组：")
                    .append(visible.mapIndexed { i, t ->
                        "${i + 1}.${refOf(t)}《${t.name}》"
                    }.joinToString("、"))
                    .append("）")
            }
            visiblePreviews(msg).forEach { preview ->
                sb.append("（歌单预览《${preview.name}》${preview.tracks.size}首）")
                preview.tracks.take(VISIBLE_PER_PREVIEW)
                    .forEach { refOf(it) }
            }
            visiblePendings(msg).forEach { pending ->
                pending.tracks.take(VISIBLE_PER_PENDING)
                    .forEach { refOf(it) }
            }
            if (msg.hasImage) sb.append("（附过图片）")
            sb.append("\n")
            if (sb.length > 6000) break
        }
        return sb.toString().trim().ifBlank { "（更早对话无实质内容）" }
    }

    /**
     * 入口建议（动态）：带当前播放/一起听/时段/偏好上下文，
     * 不是写死的四句。AI 页欢迎区与快捷行共用。
     */
    fun entrySuggestions(): List<String> {
        val out = mutableListOf<String>()
        val player = vm.player.state.value
        val cur = player.current
        val together = SceneTogetherSession.state.value
        if (cur != null) {
            out += "刚才那句歌词是什么意思？"
            out += "找一些和《${cur.name}》类似的音乐"
        }
        if (together.isInRoom) {
            out += if (together.isHost) "看看一起听房间现在什么情况"
                else "帮我往一起听房间里加一首歌"
        }
        val hour = java.util.Calendar.getInstance()
            .get(java.util.Calendar.HOUR_OF_DAY)
        out += when (hour) {
            in 5..10 -> "推荐一些适合早上通勤听的歌"
            in 11..17 -> "推荐一些适合下午专注时听的歌"
            in 18..22 -> "推荐一些适合晚上放松听的歌"
            else -> "推荐一些适合深夜安静听的歌"
        }
        val topArtist = Stats.topArtists(vm.store.events.value, 1)
            .firstOrNull()?.first
        if (topArtist != null) {
            out += "建一个${topArtist}的歌单，20 首"
        } else {
            out += "建一个适合冬天晚上听的情歌歌单，20 首"
        }
        if (vm.store.favorites.value.isNotEmpty()) {
            out += "根据我的收藏和听歌习惯推荐一些音乐"
        } else {
            out += "分析一下我的音乐品味"
        }
        return out.distinct().take(5)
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
            // 当前歌词行（按播放位置定位）+ 前后各两句：用户问
            // 「刚才那句/这句什么意思」能直接答，不用先调 get_lyrics
            // 猜是哪句。旧版只给歌词开头 8 句，问到副歌就答不上。
            val posMs = vm.player.currentPositionMs()
            val lines = player.lyrics
            val idx = lines.indexOfLast { it.timeMs <= posMs }
            val lyricContext = when {
                lines.isEmpty() -> "歌词尚未加载，问歌词先调 get_lyrics。"
                idx < 0 -> "歌曲刚开始，第一句歌词是「${lines.first().text}」。"
                else -> {
                    val from = (idx - 2).coerceAtLeast(0)
                    val to = (idx + 2).coerceAtMost(lines.lastIndex)
                    val around = (from..to).joinToString(" / ") { i ->
                        if (i == idx) "▶${lines[i].text}" else lines[i].text
                    }
                    "当前进度 ${posMs / 1000} 秒，正在唱到「${lines[idx].text}」" +
                        (lines[idx].translation.takeIf { it.isNotBlank() }
                            ?.let { "（译：$it）" } ?: "") +
                        "。上下文（▶为当前句）：$around"
                }
            }
            val nextUp = player.queue
                .drop(player.currentIndex + 1).take(3)
                .joinToString("、") { "《${it.name}》" }
            "当前播放：《${current.name}》— ${current.artistText}，专辑《${current.album}》，" +
                "状态：${if (player.isPlaying) "播放中" else "已暂停"}，" +
                "队列 ${player.queue.size} 首（第 ${player.currentIndex + 1} 首）" +
                (if (nextUp.isNotBlank()) "，接下来：$nextUp" else "") +
                "。$lyricContext"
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
5. 问「这首歌」默认指当前播放歌曲；问「刚才那句/这句」指上面标 ▶ 的当前歌词行，可直接解读；分析整首歌词先调 get_lyrics 拿真实歌词再解读（含义、隐喻、情绪、故事、翻译、背景）。
6. 推荐要结合用户偏好与当前心情场景，并说明推荐理由。
7. 队列增删移位用 queue_music，收藏用 favorite_music，定时关闭用 set_sleep_timer，播放模式/进度跳转用 set_play_mode/seek_music，一起听房间用 together_music；这些都接真实功能，不要只口头答应。
8. 历史消息里的歌曲按「[第N组「组名」…：1. ref《歌名》歌手；2. …]」标注，组号与组内序都从 1 开始、与用户界面上看到的分组顺序一致（歌单预览/待确认操作单独标注，不占组号）。用户说「第N组第M首」时，直接取该标注里第 N 组第 M 首的 ref 调工具，不要重新搜索、不要按歌名猜；标注里没有的组/序就如实说没有。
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
        arr.put(toolDef("queue_music",
            "操作播放队列：add_next 下一首播放 / add_end 加入队尾 / remove 移除第 index 首 / move 把第 from 首移到第 to 首 / clear 清空队列只留当前 / play_index 播放队列第 index 首。index 从 1 开始",
            JSONObject().put("action", strProp("add_next/add_end/remove/move/clear/play_index"))
                .put("ref", strProp("歌曲 ref（add 类需要）"))
                .put("query", strProp("歌名关键词（无 ref 时先搜）"))
                .put("index", intProp("第几首，从 1 开始"))
                .put("from", intProp("move 起始位置，从 1 开始"))
                .put("to", intProp("move 目标位置，从 1 开始")),
            listOf("action")))
        arr.put(toolDef("favorite_music",
            "收藏操作：favorite 收藏 / unfavorite 取消收藏 / toggle 切换 / list 查看收藏。不传 ref/query 时指当前播放歌曲；传 refs 数组批量收藏需用户确认",
            JSONObject().put("action", strProp("favorite/unfavorite/toggle/list"))
                .put("ref", strProp("歌曲 ref，可省略"))
                .put("query", strProp("歌名关键词，可省略"))
                .put("refs", JSONObject().put("type", "array")
                    .put("items", JSONObject().put("type", "string"))
                    .put("description", "批量收藏的 ref 数组")),
            listOf("action")))
        arr.put(toolDef("set_sleep_timer",
            "定时关闭：minutes 分钟后暂停（0 取消）；after_current=true 表示播完当前歌曲后停止",
            JSONObject().put("minutes", intProp("分钟数，0 为取消"))
                .put("after_current", boolProp("播完当前歌曲后停止")),
            emptyList()))
        arr.put(toolDef("set_play_mode", "设置播放模式：顺序播放/列表循环/单曲循环/随机播放",
            JSONObject().put("mode", strProp("sequence/repeat_all/repeat_one/shuffle 或中文名")),
            listOf("mode")))
        arr.put(toolDef("seek_music", "跳转播放进度：position_sec 跳到第几秒，或 delta_sec 快进/快退秒数（负数快退）",
            JSONObject().put("position_sec", intProp("目标秒数"))
                .put("delta_sec", intProp("相对秒数")),
            emptyList()))
        arr.put(toolDef("together_music",
            "一起听房间：status 查看状态 / open 打开一起听页 / create 用当前队列创建房间 / join 用 6 位口令加入 / leave 退出房间 / chat 发房间聊天 / request_add 申请加歌（客人）",
            JSONObject().put("action", strProp("status/open/create/join/leave/chat/request_add"))
                .put("code", strProp("6 位房间口令（join 需要）"))
                .put("text", strProp("聊天内容（chat 需要）"))
                .put("ref", strProp("歌曲 ref（request_add 需要）"))
                .put("query", strProp("歌名关键词（request_add 无 ref 时先搜）"))
                .put("nickname", strProp("昵称，可省略")),
            listOf("action")))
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
        "queue_music" -> "正在调整队列…"
        "favorite_music" -> "正在处理收藏…"
        "set_sleep_timer" -> "正在设置定时关闭…"
            "set_play_mode", "seek_music" -> "正在控制播放器…"
        "together_music" -> "正在处理一起听…"
        else -> "正在处理…"
    }

    // ---------------- 工具执行 ----------------

    /**
     * 工具产出歌曲入卡：每组一张卡追加，不覆盖先前工具的卡片；
     * tracks 同步合并（去重）供全部播放/历史上下文兼容。
     */
    private fun addTracks(reply: AiMsg, title: String, tracks: List<Track>) {
        if (tracks.isEmpty()) return
        reply.trackGroups.add(AiTrackGroup(title, tracks.take(20)))
        val merged = (reply.tracks + tracks).distinctBy { it.key }
        reply.tracks = merged.take(40)
    }

    private fun addPreview(reply: AiMsg, preview: AiPlaylistPreview) {
        reply.previews.add(preview)
        if (reply.preview == null) reply.preview = preview
    }

    private fun addPending(reply: AiMsg, action: AiPendingAction) {
        reply.pendings.add(action)
        if (reply.pending == null) reply.pending = action
    }

    private fun refOf(track: Track): String {
        registry.entries.firstOrNull { it.value.key == track.key }?.let { entry ->
            // 已注册保持原 ref（稳定），同时移到队尾保活：
            // 当前上下文里反复引用的歌不被新搜索结果淘汰掉
            registry.remove(entry.key)
            registry[entry.key] = entry.value
            return entry.key
        }
        val ref = "t${++refSeq}"
        registry[ref] = track
        // 封顶 800：整段历史对话的可见曲目（多组×12 首）+ 工具
        // 搜索结果都装得下；超了淘汰最久未引用的
        while (registry.size > 800) registry.remove(registry.keys.first())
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
            async {
                try { vm.gd.search(s, query, 1, limit) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { emptyList() }
            }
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
                    addTracks(reply, "搜索结果", tracks)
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
                        brief = try { vm.netease.artistDetail(artistId).brief }
                            catch (e: CancellationException) { throw e }
                            catch (e: Exception) { "" }
                    }
                    addTracks(reply, "歌手热门", tracks)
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
                        addTracks(reply, "专辑曲目", tracks)
                        "专辑《${detail.name}》— ${detail.artist}，共 ${tracks.size} 首：${tracksJson(tracks)}"
                    } else {
                        val tracks = found.filter { it.album.isNotBlank() }
                        addTracks(reply, "相关歌曲", tracks)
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
                    addTracks(reply, "榜单 · ${target.name}", tracks)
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
                                addTracks(reply, "歌单 · ${mine.name}", mine.tracks.take(20))
                                "歌单《${mine.name}》共 ${mine.tracks.size} 首：${tracksJson(mine.tracks.take(20))}"
                            } else if (id.isNotBlank()) {
                                val detail = vm.netease.playlistDetail(id)
                                val tracks = vm.gd.fillCovers(detail.tracks.take(20))
                                addTracks(reply, "歌单 · ${detail.summary.name}", tracks)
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
                        addPreview(reply, preview)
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
                        addPending(reply, AiPendingAction(
                            kind = "create_playlist",
                            title = "创建歌单《${args.optString("name", "AI 歌单")}》· ${tracks.size} 首",
                            playlistName = args.optString("name", "AI 歌单"),
                            description = args.optString("description"),
                            tracks = tracks,
                        ))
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
                            addPending(reply, AiPendingAction(
                                kind = "add_to_playlist",
                                title = "把 ${tracks.size} 首歌加入《$pname》",
                                playlistId = target.id,
                                playlistName = pname,
                                tracks = tracks,
                            ))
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
                        addTracks(reply, "为你推荐", tracks)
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
                                addTracks(reply, "正在播放", results)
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
                        addTracks(reply, "当前歌曲", listOf(cur))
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
            "queue_music" -> executeQueueTool(args, reply)
            "favorite_music" -> executeFavoriteTool(args, reply)
            "set_sleep_timer" -> {
                    val minutes = args.optInt("minutes", -1)
                    when {
                        args.has("after_current") -> {
                            val on = args.optBoolean("after_current")
                            vm.player.setSleepAfterCurrent(on)
                            if (on) "已设置：播完当前歌曲后自动停止。"
                            else "已取消「播完当前歌曲后停止」。"
                        }
                        minutes > 0 -> {
                            vm.player.setSleepTimer(minutes.coerceAtMost(600))
                            "已设置定时关闭：$minutes 分钟后自动暂停。"
                        }
                        minutes == 0 -> {
                            vm.player.setSleepTimer(0)
                            vm.player.setSleepAfterCurrent(false)
                            "已取消定时关闭。"
                        }
                        else -> "需要告诉我定时分钟数，或设置播完当前歌曲后停止。"
                    }
                }
            "set_play_mode" -> {
                    val mode = when (args.optString("mode").trim().lowercase()) {
                        "sequence", "顺序", "顺序播放" -> PlayMode.SEQUENCE
                        "repeat_all", "列表循环", "循环" -> PlayMode.REPEAT_ALL
                        "repeat_one", "单曲循环" -> PlayMode.REPEAT_ONE
                        "shuffle", "随机", "随机播放" -> PlayMode.SHUFFLE
                        else -> null
                    }
                    if (mode == null) "没认出播放模式，可选：顺序播放/列表循环/单曲循环/随机播放。"
                    else {
                        vm.player.setPlayMode(mode)
                        "已切换为${mode.label}。"
                    }
                }
            "seek_music" -> {
                    val cur = vm.player.state.value.current
                    when {
                        cur == null -> "当前没有正在播放的歌曲，无法跳转进度。"
                        args.has("position_sec") -> {
                            val sec = args.optInt("position_sec").coerceAtLeast(0)
                            vm.player.seekTo(sec * 1000L)
                            "已跳到《${cur.name}》第 $sec 秒。"
                        }
                        args.has("delta_sec") -> {
                            val delta = args.optInt("delta_sec")
                            val target = (vm.player.currentPositionMs() +
                                delta * 1000L).coerceAtLeast(0)
                            vm.player.seekTo(target)
                            "已${if (delta >= 0) "快进" else "快退"} " +
                                "${kotlin.math.abs(delta)} 秒，到第 ${target / 1000} 秒。"
                        }
                        else -> "需要 position_sec（跳到第几秒）或 delta_sec（快进/快退秒数）。"
                    }
                }
            "together_music" -> executeTogetherTool(args, reply)
                else -> "未知工具 $name，不要再调用它。"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "工具 $name 执行失败：${e.message ?: e.javaClass.simpleName}。如实告诉用户，不要编造结果。"
        }
    }

    /** 按 ref/query 解析一首真实歌曲（工具共用）；找不到返回 null。 */
    private suspend fun resolveTrackArg(args: JSONObject): Track? {
        registry[args.optString("ref")]?.let { return it }
        val query = args.optString("query")
        if (query.isNotBlank()) return searchMulti(query, 5).firstOrNull()
        return null
    }

    private suspend fun executeQueueTool(args: JSONObject, reply: AiMsg): String {
        val player = vm.player
        val queue = player.state.value.queue
        return when (args.optString("action")) {
            "add_next", "add_end" -> {
                val track = resolveTrackArg(args)
                    ?: return "没找到要加入队列的歌曲，先 search_music 再用 ref 加入。"
                val ok = if (args.optString("action") == "add_next") {
                    player.playNext(track)
                } else player.addToQueue(track)
                addTracks(reply, "已加入队列", listOf(track))
                if (ok) {
                    if (args.optString("action") == "add_next") {
                        "《${track.name}》已设为下一首播放。"
                    } else "《${track.name}》已加入播放队列末尾。"
                } else "加入队列失败，队列状态可能已变化。"
            }
            "remove" -> {
                val index = args.optInt("index", 0) - 1
                val target = queue.getOrNull(index)
                    ?: return "队列里没有第 ${index + 1} 首（共 ${queue.size} 首）。"
                if (player.removeFromQueue(index)) {
                    "已从队列移除《${target.name}》。"
                } else "移除失败，队列状态可能已变化。"
            }
            "move" -> {
                val from = args.optInt("from", 0) - 1
                val to = args.optInt("to", 0) - 1
                val target = queue.getOrNull(from)
                    ?: return "队列里没有第 ${from + 1} 首（共 ${queue.size} 首）。"
                if (to !in queue.indices) {
                    "目标位置第 ${to + 1} 首超出队列（共 ${queue.size} 首）。"
                } else if (player.moveInQueue(from, to)) {
                    "已把《${target.name}》移到第 ${to + 1} 首。"
                } else "移动失败，队列状态可能已变化。"
            }
            "clear" -> {
                if (queue.isEmpty()) "队列已经是空的。"
                else {
                    player.clearQueue()
                    "已清空队列，只保留当前歌曲继续播放。"
                }
            }
            "play_index" -> {
                val index = args.optInt("index", 0) - 1
                val target = queue.getOrNull(index)
                    ?: return "队列里没有第 ${index + 1} 首（共 ${queue.size} 首）。"
                player.playAt(index)
                "已开始播放队列第 ${index + 1} 首《${target.name}》。"
            }
            else -> "未知队列操作，可选 add_next/add_end/remove/move/clear/play_index。"
        }
    }

    private suspend fun executeFavoriteTool(args: JSONObject, reply: AiMsg): String {
        val action = args.optString("action", "toggle")
        if (action == "list") {
            val favorites = vm.store.favorites.value
            if (favorites.isEmpty()) return "收藏夹还是空的，听到喜欢的歌可以让我收藏。"
            addTracks(reply, "我的收藏", favorites.take(20))
            return "收藏共 ${favorites.size} 首（卡片已展示前 " +
                "${minOf(favorites.size, 20)} 首）：${tracksJson(favorites.take(20))}"
        }
        // 批量收藏走待确认卡（confirmPending 的 favorite_tracks 分支，
        // 旧版无工具能生成它、是死代码，现已接通）
        val refs = args.optJSONArray("refs")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }
        } ?: emptyList()
        if (refs.isNotEmpty()) {
            val tracks = refs.mapNotNull { registry[it] }
                .filter { !vm.store.isFavorite(it) }
            if (tracks.isEmpty()) return "这些歌都已经收藏过了，或 ref 无效。"
            addPending(reply, AiPendingAction(
                kind = "favorite_tracks",
                title = "收藏 ${tracks.size} 首歌",
                tracks = tracks,
            ))
            return "已生成待确认操作，用户确认后才会批量收藏 ${tracks.size} 首。"
        }
        val track = resolveTrackArg(args) ?: vm.player.state.value.current
            ?: return "当前没有播放歌曲，也没有指定要收藏的歌。"
        val isFav = vm.store.isFavorite(track)
        return when (action) {
            "favorite" -> if (isFav) "《${track.name}》已经在收藏里了。"
                else {
                    vm.store.toggleFavorite(track)
                    addTracks(reply, "已收藏", listOf(track))
                    "已收藏《${track.name}》— ${track.artistText}。"
                }
            "unfavorite" -> if (!isFav) "《${track.name}》本来就不在收藏里。"
                else {
                    vm.store.toggleFavorite(track)
                    "已取消收藏《${track.name}》。"
                }
            else -> {
                val now = vm.store.toggleFavorite(track)
                if (now) "已收藏《${track.name}》。" else "已取消收藏《${track.name}》。"
            }
        }
    }

    private suspend fun executeTogetherTool(args: JSONObject, reply: AiMsg): String {
        val session = SceneTogetherSession.state.value
        return when (args.optString("action")) {
            "status" -> if (!session.isInRoom) {
                "当前不在一起听房间里。可以让我创建房间，或用 6 位口令加入。"
            } else {
                "一起听房间「${session.room?.roomName?.ifBlank { session.roomId }}」" +
                    "口令 ${session.shortCode.ifBlank { session.roomId }}，" +
                    "你是${if (session.isHost) "房主" else "成员"}，" +
                    "成员 ${session.members.size} 人，" +
                    (if (session.hostLeft) "房主已离开、房间已结束。"
                     else if (session.realtime) "实时同步中。"
                     else "实时通道未连接（${session.realtimeStatus}）。") +
                    if (session.unreadChat > 0) {
                        "有 ${session.unreadChat} 条未读聊天。"
                    } else ""
            }
            "open" -> {
                vm.navigate(SceneTogether())
                "已打开一起听页面。"
            }
            "create" -> {
                if (session.isInRoom) {
                    "已经在房间里了（口令 ${session.shortCode.ifBlank { session.roomId }}），" +
                        "先退出再创建新房间。"
                } else if (vm.player.state.value.current == null) {
                    "先播放一首歌，再用当前队列创建一起听房间。"
                } else {
                    SceneTogetherSession.attachStore(vm.store)
                    val nickname = args.optString("nickname").ifBlank {
                        vm.store.getString("sceneTogetherNickname", "房主")
                    }
                    val room = SceneTogetherSession.createAsHost(
                        vm.player, nickname, "")
                    if (room == null) {
                        "创建房间失败：队列里可能只有本地歌曲，换个队列再试。"
                    } else {
                        vm.navigate(SceneTogether())
                        "一起听房间已创建，口令 ${room.roomId}，" +
                            "已打开房间页，把口令发给朋友即可加入。"
                    }
                }
            }
            "join" -> {
                val code = args.optString("code").trim()
                if (code.isBlank()) "需要 6 位房间口令才能加入。"
                else if (session.isInRoom) {
                    "已经在房间里了，先退出当前房间再加入新的。"
                } else {
                    SceneTogetherSession.attachStore(vm.store)
                    val nickname = args.optString("nickname").ifBlank {
                        vm.store.getString("sceneTogetherNickname", "我")
                    }
                    val ok = SceneTogetherSession.joinByCode(
                        vm.player, code, nickname)
                    if (ok) {
                        vm.navigate(SceneTogether())
                        "已加入一起听房间 $code，正在与房主进度对齐。"
                    } else {
                        "没连上房主：确认口令正确且房主在线，或让房主发邀请链接。"
                    }
                }
            }
            "leave" -> if (!session.isInRoom) "当前不在一起听房间里。"
                else {
                    SceneTogetherSession.leave()
                    "已退出一起听房间，当前播放不受影响。"
                }
            "chat" -> {
                val text = args.optString("text").trim()
                when {
                    !session.isInRoom -> "当前不在一起听房间里，没法发房间聊天。"
                    text.isBlank() -> "要发什么内容？告诉我聊天文字。"
                    else -> {
                        SceneTogetherSession.sendChat(text)
                        if (session.realtime) "已发到房间聊天：「$text」"
                        else "当前断线，消息已进待补发队列，重连后自动发出。"
                    }
                }
            }
            "request_add" -> {
                if (!session.isInRoom) "当前不在一起听房间里。"
                else if (session.isHost) {
                    "你是房主，可以直接用 queue_music 把歌加入队列。"
                } else {
                    val track = resolveTrackArg(args)
                    when {
                        track == null -> "没找到要申请的歌曲，先 search_music 再申请。"
                        SceneTogetherSession.requestAddTrack(track) ->
                            "已向房主申请加歌《${track.name}》，等房主通过" +
                                if (session.realtime) "。" else "（断线待补发）。"
                        else -> "这首歌无法申请加歌（本地歌曲或房间已结束）。"
                    }
                }
            }
            else -> "未知一起听操作，可选 status/open/create/join/leave/chat/request_add。"
        }
    }

    /** 歌单生成：多搜索词真实搜索 → 去重 → 歌手交错排序 → 预览。 */
    suspend fun buildPlaylistPreview(
        name: String, description: String, queries: List<String>, count: Int,
    ): AiPlaylistPreview {
        val perQuery = (count / queries.size.coerceAtLeast(1)) + 6
        val pools = coroutineScope {
            queries.map { q ->
                async {
                    try { searchMulti(q, perQuery) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { emptyList() }
                }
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
                async {
                    try { searchMulti(q, limit) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { emptyList() }
                }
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
            (try { vm.netease.newSongs() }
             catch (e: CancellationException) { throw e }
             catch (e: Exception) { emptyList() })
                .filter { it.key !in disliked && seen.add(it.name.lowercase()) }
                .take(limit - out.size)
                .forEach { out.add(it) }
        }
        return vm.gd.fillCovers(out)
    }

    // ---------------- 确认操作执行（UI 调用） ----------------

    fun confirmPending(msg: AiMsg, target: AiPendingAction? = null) {
        val pending = target ?: msg.pending ?: return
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

    fun savePreview(msg: AiMsg, target: AiPlaylistPreview? = null) {
        val preview = target ?: msg.preview ?: return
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
        if (!cfg.builtin) {
            AiBaseUrl.errorOrNull(cfg.baseUrl)?.let { throw IllegalStateException(it) }
        }
        val key = apiKey?.trim()?.takeIf { it.isNotBlank() } ?: resolveApiKey(cfg)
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

    private companion object {
        /** 与 AiPage 展示口径一致：歌曲组每组可见 12 首。 */
        const val VISIBLE_PER_GROUP = 12
        /** 歌单预览卡可见 8 首。 */
        const val VISIBLE_PER_PREVIEW = 8
        /** 待确认卡文案可见 5 首歌名。 */
        const val VISIBLE_PER_PENDING = 5
    }
}
