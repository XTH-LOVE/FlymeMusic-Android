package com.xthlove.flymemusic.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Flyme Music AI 音乐管家核心层：模型配置、密钥加密存储、对话持久化、
 * OpenAI 兼容客户端（SSE 流式 + function calling）。
 * 不依赖 UI；业务工具执行在 AiEngine。
 */

// ---------------- 模型配置 ----------------

data class AiModelConfig(
    val id: String,
    var name: String,
    var baseUrl: String,
    var modelId: String,
    var temperature: Double = 0.8,
    var maxTokens: Int = 2048,
    var timeoutSec: Int = 60,
    var stream: Boolean = true,
    var tools: Boolean = true,
    var vision: Boolean = false,
    /** 内置通道：走正式站 /api/ai，无需用户 Key，开箱可用。 */
    val builtin: Boolean = false,
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("name", name); put("baseUrl", baseUrl); put("modelId", modelId)
        put("temperature", temperature); put("maxTokens", maxTokens); put("timeoutSec", timeoutSec)
        put("stream", stream); put("tools", tools); put("vision", vision); put("builtin", builtin)
    }
    companion object {
        fun fromJson(o: JSONObject) = AiModelConfig(
            // optStringOrEmpty：JSON null 不能变成字面量 "null"——
            // id="null" 会让 Key 查不到（误报 Key 无效）、
            // modelId="null" 会让上游报模型不存在，看着像配置被重置。
            // 旧字段名（base_url/apiBase/model 等）一并兼容迁移。
            id = o.optStringOrEmpty("id").trim(),
            name = o.optStringOrEmpty("name")
                .ifBlank { o.optStringOrEmpty("label") }.trim(),
            baseUrl = o.optStringOrEmpty("baseUrl")
                .ifBlank { o.optStringOrEmpty("base_url") }
                .ifBlank { o.optStringOrEmpty("apiBase") }
                .ifBlank { o.optStringOrEmpty("url") }.trim(),
            modelId = o.optStringOrEmpty("modelId")
                .ifBlank { o.optStringOrEmpty("model") }
                .ifBlank { o.optStringOrEmpty("modelName") }.trim(),
            temperature = o.optDouble("temperature", 0.8),
            maxTokens = o.optInt("maxTokens", 2048),
            timeoutSec = o.optInt("timeoutSec", 60),
            stream = o.optBoolean("stream", true),
            tools = o.optBoolean("tools", true),
            vision = o.optBoolean("vision", false),
            builtin = o.optBoolean("builtin", false),
        )
        val BUILTIN = AiModelConfig(
            id = "flyme-cloud", name = "Flyme Music 云端",
            baseUrl = "https://flyme-music.pages.dev/api/ai", modelId = "",
            builtin = true,
        )
        /** 服务预设：只预填接口地址；填完 Key 后自动拉取上游模型列表供点选，不用手写模型名。 */
        fun presets(): List<AiModelConfig> = listOf(
            AiModelConfig("qwen", "通义千问",
                "https://dashscope.aliyuncs.com/compatible-mode/v1", ""),
            AiModelConfig("deepseek", "DeepSeek",
                "https://api.deepseek.com/v1", ""),
            AiModelConfig("openai", "OpenAI 兼容服务",
                "https://api.openai.com/v1", "", vision = true),
            AiModelConfig("ollama", "Ollama 本地模型",
                "http://127.0.0.1:11434/v1", ""),
            AiModelConfig("custom", "自定义服务", "", ""),
        )
    }
}

/**
 * 自定义 Base URL 强制 https：http 会把 API Key 与对话明文发到网络上，
 * 直接拒绝并给人话提示。唯一例外是本机回环（Ollama 等本地模型，
 * 流量不出设备）：localhost / 127.0.0.1 / ::1 / 模拟器宿主 10.0.2.2。
 * 无 scheme 时按 https 补全（旧习惯保留），其它 scheme 一律拒绝。
 */
object AiBaseUrl {
    private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1", "10.0.2.2")

    private fun hostOf(url: String): String {
        val afterScheme = url.substringAfter("://", url)
        val authority = afterScheme.substringBefore('/').substringBefore('?')
            .substringBefore('#').substringAfterLast('@')
        return if (authority.startsWith("[")) {
            authority.substringBefore(']').removePrefix("[")
        } else {
            authority.substringBefore(':')
        }.lowercase()
    }

    fun isLoopback(url: String): Boolean = hostOf(url.trim()) in LOOPBACK_HOSTS

    /** 校验并规范化；不合法抛 IllegalStateException（message 直接给用户看）。 */
    fun normalize(raw: String): String {
        val base = raw.trim().trimEnd('/')
        if (base.isBlank()) throw IllegalStateException("先填接口地址")
        if (base.any { it.isWhitespace() }) {
            throw IllegalStateException("接口地址里不能有空格，检查一下再保存")
        }
        val scheme = base.substringBefore("://", "").lowercase()
        return when {
            scheme == "https" -> base
            scheme == "http" && isLoopback(base) -> base
            scheme == "http" -> throw IllegalStateException(
                "接口地址必须用 https:// 开头：http 会明文泄露 API Key 和对话内容。" +
                    "请把地址改成 https:// 再保存" +
                    "（只有本机 Ollama 的 127.0.0.1/localhost 可以用 http）"
            )
            scheme.isNotEmpty() && base.contains("://") -> throw IllegalStateException(
                "接口地址只支持 https:// 开头，请检查后重新填写"
            )
            else -> "https://$base"
        }
    }

    /** UI 保存前校验：合法返回 null，不合法返回给用户看的原因。 */
    fun errorOrNull(raw: String): String? = try {
        normalize(raw); null
    } catch (e: IllegalStateException) {
        e.message
    }
}

/** API Key 经 Android Keystore AES-GCM 加密后存 SharedPreferences，不进源码/日志/备份 JSON。 */
class AiKeyVault(context: Context) {
    private val prefs = context.getSharedPreferences("flyme-ai-keys", Context.MODE_PRIVATE)

    /** 最近一次加密/解密失败原因（给用户看，不静默吞掉）。成功后清除。 */
    @Volatile var lastError: String? = null
        private set

    /** 串行化 Keystore 操作：并发首填时两个线程各生成一把密钥会互相覆盖。 */
    private val lock = Any()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        // 别名已存在但条目取不出（系统密钥库暂时异常/条目类型不对）时
        // 绝不能 generateKey 同别名——那会覆盖旧密钥，让所有已存的
        // Key 密文永久解不开（表现为「Key 明明是好的却老要重新导入」）。
        // 只有别名确实不存在（首次使用）才生成。
        if (ks.containsAlias(ALIAS)) {
            throw IllegalStateException("系统密钥库暂时读不出加密密钥")
        }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    /**
     * 加密保存 Key。返回是否成功：失败绝不明文落盘，也绝不静默——
     * 调用方必须把 [lastError] 提示给用户（旧版吞掉异常，用户以为
     * 已保存，之后请求一直无 Key/401 还找不到原因）。
     */
    fun put(configId: String, apiKey: String): Boolean = synchronized(lock) {
        // 粘贴常带首尾空格/换行：带空格的 Key 发出去必 401，
        // 用户还以为 Key 本身坏了。存之前先 trim。
        val trimmed = apiKey.trim()
        if (trimmed.isBlank()) {
            prefs.edit().remove(configId).commit()
            lastError = null
            return true
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val enc = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
            val stored = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(enc, Base64.NO_WRAP)
            val committed = prefs.edit().putString(configId, stored).commit()
            if (!committed) {
                lastError = "API Key 保存失败（本机存储写入失败），没有保存，请重试"
                return false
            }
            lastError = null
            true
        } catch (e: Exception) {
            lastError = "API Key 加密保存失败，没有保存（不会明文保存），" +
                "请重试；反复失败请重启 App 后再填"
            false
        }
    }

    fun hasStored(configId: String): Boolean =
        prefs.getString(configId, null)?.isNotBlank() == true

    fun get(configId: String): String = synchronized(lock) {
        val stored = prefs.getString(configId, null)?.takeIf { it.isNotBlank() }
            ?: return ""
        // Keystore 在开机后/锁屏切换等时刻会偶发暂时失败：重试一次，
        // 且无论成败都绝不删除已存密文——删了才是真丢 Key。
        var lastFailure: Exception? = null
        repeat(2) {
            try {
                val parts = stored.split(":", limit = 2)
                require(parts.size == 2) { "stored key format" }
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE, key(),
                    GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)),
                )
                val plain = String(
                    cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)),
                    Charsets.UTF_8,
                )
                lastError = null
                return plain.trim()
            } catch (e: Exception) {
                lastFailure = e
            }
        }
        // 区分「密文真解不开」与「暂时读不出」：前者（GCM 校验失败/
        // 格式损坏）才需要重填；后者原 Key 还在，明说不用重新导入，
        // 免得用户反复粘贴一把本来就好的 Key。
        val undecryptable = lastFailure is javax.crypto.AEADBadTagException ||
            lastFailure is javax.crypto.BadPaddingException ||
            lastFailure is IllegalArgumentException
        lastError = if (undecryptable) {
            "已保存的 API Key 解密失败（可能换过设备、恢复过备份或系统密钥失效），" +
                "请在模型管理里重新填写一次 Key；已选模型不用重选"
        } else {
            "已保存的 API Key 暂时读不出来（系统密钥库忙），原 Key 还在、" +
                "不用重新导入，稍等一下再试；反复出现请重启 App"
        }
        ""
    }

    fun remove(configId: String) {
        synchronized(lock) { prefs.edit().remove(configId).commit() }
    }
    fun clearAll() {
        synchronized(lock) { prefs.edit().clear().commit() }
    }

    private companion object { const val ALIAS = "flyme-ai-key-v1" }
}

// ---------------- 对话模型 ----------------

/** AI 生成歌单预览：用户确认后才真正保存（有副作用操作先确认）。 */
data class AiPlaylistPreview(
    val name: String,
    val description: String,
    val tracks: List<Track>,
    var savedPlaylistId: String = "",
) {
    fun toJson() = JSONObject().apply {
        put("name", name); put("description", description)
        put("savedPlaylistId", savedPlaylistId)
        put("tracks", JSONArray(tracks.map { it.toJson() }))
    }
    companion object {
        fun fromJson(o: JSONObject): AiPlaylistPreview {
            val arr = o.optJSONArray("tracks")
            val list = mutableListOf<Track>()
            if (arr != null) for (i in 0 until arr.length()) list.add(Track.fromJson(arr.getJSONObject(i)))
            return AiPlaylistPreview(
                o.optString("name"), o.optString("description"), list,
                o.optString("savedPlaylistId"),
            )
        }
    }
}

/** 待用户确认的副作用操作（建歌单/加歌单/批量收藏）。 */
data class AiPendingAction(
    val kind: String, // create_playlist / add_to_playlist / favorite_tracks
    val title: String,
    val playlistId: String = "",
    val playlistName: String = "",
    val description: String = "",
    val tracks: List<Track> = emptyList(),
    var done: Boolean = false,
) {
    fun toJson() = JSONObject().apply {
        put("kind", kind); put("title", title); put("playlistId", playlistId)
        put("playlistName", playlistName); put("description", description); put("done", done)
        put("tracks", JSONArray(tracks.map { it.toJson() }))
    }
    companion object {
        fun fromJson(o: JSONObject): AiPendingAction {
            val arr = o.optJSONArray("tracks")
            val list = mutableListOf<Track>()
            if (arr != null) for (i in 0 until arr.length()) list.add(Track.fromJson(arr.getJSONObject(i)))
            return AiPendingAction(
                o.optString("kind"), o.optString("title"), o.optString("playlistId"),
                o.optString("playlistName"), o.optString("description"), list,
                o.optBoolean("done"),
            )
        }
    }
}

/** 一次工具调用产出的歌曲卡片组（多工具各一张卡，不互相覆盖）。 */
data class AiTrackGroup(
    val title: String,
    val tracks: List<Track>,
) {
    fun toJson() = JSONObject().apply {
        put("title", title)
        put("tracks", JSONArray(tracks.map { it.toJson() }))
    }
    companion object {
        fun fromJson(o: JSONObject): AiTrackGroup {
            val arr = o.optJSONArray("tracks")
            val list = mutableListOf<Track>()
            if (arr != null) for (i in 0 until arr.length()) {
                list.add(Track.fromJson(arr.getJSONObject(i)))
            }
            return AiTrackGroup(o.optString("title", "歌曲"), list)
        }
    }
}

data class AiMsg(
    val id: String,
    val role: String, // user / assistant
    var text: String = "",
    var tracks: List<Track> = emptyList(),
    var preview: AiPlaylistPreview? = null,
    var pending: AiPendingAction? = null,
    var toolStatus: String? = null,
    var error: String? = null,
    var hasImage: Boolean = false,
    /** 是否推荐类回复（显示喜欢/不喜欢/换一批反馈行）。 */
    var isRecommendation: Boolean = false,
    val at: Long = System.currentTimeMillis(),
    /** 多工具卡片：每组一张卡；tracks 为全部歌曲合并视图（兼容旧逻辑）。 */
    val trackGroups: MutableList<AiTrackGroup> = mutableListOf(),
    /** 多个歌单预览（preview 为第一份的兼容镜像）。 */
    val previews: MutableList<AiPlaylistPreview> = mutableListOf(),
    /** 多个待确认操作（pending 为第一份的兼容镜像）。 */
    val pendings: MutableList<AiPendingAction> = mutableListOf(),
    /**
     * 用户附图 data URL（仅内存保留供「重新生成」复用，不落盘——
     * base64 进对话 JSON 会撑爆存储；重启后 hasImage 仍在但原图不在，
     * 重新生成会如实按纯文本重发）。
     */
    var imageDataUrl: String? = null,
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("role", role); put("text", text); put("at", at)
        put("hasImage", hasImage); put("isRecommendation", isRecommendation)
        error?.let { put("error", it) }
        if (tracks.isNotEmpty()) put("tracks", JSONArray(tracks.map { it.toJson() }))
        preview?.let { put("preview", it.toJson()) }
        pending?.let { put("pending", it.toJson()) }
        if (trackGroups.isNotEmpty()) {
            put("trackGroups", JSONArray(trackGroups.map { it.toJson() }))
        }
        if (previews.isNotEmpty()) {
            put("previews", JSONArray(previews.map { it.toJson() }))
        }
        if (pendings.isNotEmpty()) {
            put("pendings", JSONArray(pendings.map { it.toJson() }))
        }
    }
    companion object {
        fun fromJson(o: JSONObject): AiMsg {
            val arr = o.optJSONArray("tracks")
            val list = mutableListOf<Track>()
            if (arr != null) for (i in 0 until arr.length()) list.add(Track.fromJson(arr.getJSONObject(i)))
            val preview = o.optJSONObject("preview")
                ?.let { AiPlaylistPreview.fromJson(it) }
            val pending = o.optJSONObject("pending")
                ?.let { AiPendingAction.fromJson(it) }
            fun <T> parseList(key: String, parse: (JSONObject) -> T): MutableList<T> {
                val a = o.optJSONArray(key) ?: return mutableListOf()
                return (0 until a.length()).map { parse(a.getJSONObject(it)) }
                    .toMutableList()
            }
            val previews = parseList("previews") { AiPlaylistPreview.fromJson(it) }
            if (previews.isEmpty() && preview != null) previews.add(preview)
            val pendings = parseList("pendings") { AiPendingAction.fromJson(it) }
            if (pendings.isEmpty() && pending != null) pendings.add(pending)
            return AiMsg(
                id = o.optString("id"), role = o.optString("role", "assistant"),
                text = o.optString("text"), tracks = list,
                preview = previews.firstOrNull() ?: preview,
                pending = pendings.firstOrNull() ?: pending,
                error = o.optString("error").ifBlank { null },
                hasImage = o.optBoolean("hasImage"),
                isRecommendation = o.optBoolean("isRecommendation"),
                at = o.optLong("at"),
                trackGroups = parseList("trackGroups") { AiTrackGroup.fromJson(it) },
                previews = previews,
                pendings = pendings,
            )
        }
    }
}

data class AiConversation(
    val id: String,
    var title: String = "新对话",
    val messages: MutableList<AiMsg> = mutableListOf(),
    var updatedAt: Long = System.currentTimeMillis(),
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("title", title); put("updatedAt", updatedAt)
        put("messages", JSONArray(messages.map { it.toJson() }))
    }
    companion object {
        fun fromJson(o: JSONObject): AiConversation {
            val arr = o.optJSONArray("messages")
            val list = mutableListOf<AiMsg>()
            if (arr != null) for (i in 0 until arr.length()) list.add(AiMsg.fromJson(arr.getJSONObject(i)))
            return AiConversation(
                o.optString("id"), o.optString("title", "新对话"), list, o.optLong("updatedAt"),
            )
        }
    }
}

// ---------------- 持久化（配置/对话/用量/偏好） ----------------

class AiStore(private val store: Store, context: Context) {
    val keys = AiKeyVault(context)
    /** 长期偏好记忆（跨对话，本地存储，AI 页可查看/删除）。 */
    val memory = AiMemoryStore(store)

    private val _configs = MutableStateFlow(loadConfigs())
    val configs: StateFlow<List<AiModelConfig>> = _configs
    private val _activeId = MutableStateFlow(
        store.getString("aiActiveConfigId", AiModelConfig.BUILTIN.id)
            .trim().ifBlank { AiModelConfig.BUILTIN.id },
    )
    val activeId: StateFlow<String> = _activeId

    // 上次与 Store 对齐过的原文：Store 被备份恢复/同步回写整库替换后，
    // 内存里的旧列表不能继续当真相、更不能在下次保存时把新数据冲掉。
    @Volatile private var alignedConfigsRaw: String =
        store.getString("aiConfigsV1", "")
    @Volatile private var alignedActiveRaw: String = _activeId.value

    val active: AiModelConfig
        get() {
            refreshFromStore()
            return _configs.value.firstOrNull { it.id == _activeId.value }
                // 选中 id 对不上任何配置（恢复/迁移异常）时不悄悄
                // 重置回云端：优先用用户自配且已选好模型的那个，
                // 且不改写已存的选中 id，配置回来即自动恢复。
                ?: _configs.value.firstOrNull { !it.builtin && it.modelId.isNotBlank() }
                ?: _configs.value.first()
        }

    /** Store 原文变了（恢复/同步/另一实例写入）就重新对齐内存。 */
    fun refreshFromStore() {
        val raw = store.getString("aiConfigsV1", "")
        val activeRaw = store.getString("aiActiveConfigId", AiModelConfig.BUILTIN.id)
            .trim().ifBlank { AiModelConfig.BUILTIN.id }
        if (raw != alignedConfigsRaw) {
            alignedConfigsRaw = raw
            _configs.value = loadConfigs()
        }
        if (activeRaw != alignedActiveRaw) {
            alignedActiveRaw = activeRaw
            _activeId.value = activeRaw
        }
    }

    private fun loadConfigs(): List<AiModelConfig> {
        val raw = store.getString("aiConfigsV1", "")
        val byId = LinkedHashMap<String, AiModelConfig>()
        if (raw.isNotBlank()) {
            val arr = try {
                JSONArray(raw)
            } catch (e: Exception) {
                // 整段解析不了也不能直接丢：先把原文留一份副本，
                // 之后任何 saveConfigs 都不会把可恢复的数据彻底冲掉。
                if (store.getString("aiConfigsV1UnreadableBackup", "").isBlank()) {
                    store.putString("aiConfigsV1UnreadableBackup", raw)
                }
                null
            }
            if (arr != null) {
                // 逐条容错：一条损坏/非对象只跳过该条。旧版一条抛错
                // 整表回退只剩云端，选中模型就「被重置」，
                // Key 还在保险柜里却对不上任何配置。
                for (i in 0 until arr.length()) {
                    val cfg = arr.optJSONObject(i)?.let {
                        runCatching { AiModelConfig.fromJson(it) }.getOrNull()
                    } ?: continue
                    if (cfg.id.isBlank()) continue
                    // 同 id 重复：后一条覆盖前一条，位置保持首次出现处
                    byId[cfg.id] = cfg
                }
            }
        }
        val list = byId.values.toMutableList()
        if (list.none { it.builtin }) list.add(0, AiModelConfig.BUILTIN.copy())
        return list
    }

    /**
     * 落盘配置并同步刷盘。Store 普通 putString 走 300ms 合并写，
     * 进程在这窗口被杀/闪退，配置与选中模型就丢了、Key 却已同步
     * commit 进保险柜——正是「模型老重置、Key 要重新导入」的来源。
     * AI 配置是低频关键写，必须 flush 确认。返回是否真落盘。
     */
    private fun saveConfigs(): Boolean {
        val raw = JSONArray(_configs.value.map { it.toJson() }).toString()
        store.putString("aiConfigsV1", raw)
        alignedConfigsRaw = raw
        _configs.value = _configs.value.toList()
        return store.flush()
    }

    /**
     * 保存模型配置。成功返回 null；失败返回给用户看的原因且不切换
     * （Base URL 非 https / Key 加密失败 / 落盘失败都不静默）。
     * apiKey 为 null 或空白 = 保留已存 Key，绝不因留空保存把 Key 删掉；
     * 草稿里空白的模型名/地址/名称 = 保留原配置值，不重置已选模型。
     */
    fun upsertConfig(cfg: AiModelConfig, apiKey: String?): String? {
        refreshFromStore()
        val existing = _configs.value.firstOrNull { it.id == cfg.id }
        val merged = if (existing == null) cfg else cfg.copy(
            name = cfg.name.ifBlank { existing.name },
            baseUrl = cfg.baseUrl.ifBlank { existing.baseUrl },
            modelId = cfg.modelId.ifBlank { existing.modelId },
        )
        val normalized = if (merged.builtin) merged else try {
            merged.copy(baseUrl = AiBaseUrl.normalize(merged.baseUrl))
        } catch (e: IllegalStateException) {
            return e.message ?: "接口地址不合法"
        }
        if (!apiKey.isNullOrBlank() && !keys.put(normalized.id, apiKey)) {
            return keys.lastError ?: "API Key 保存失败，没有保存，请重试"
        }
        val list = _configs.value.toMutableList()
        val idx = list.indexOfFirst { it.id == normalized.id }
        if (idx >= 0) list[idx] = normalized else list.add(normalized)
        _configs.value = list
        if (!saveConfigs()) {
            return "模型配置没能写入本机存储，没有保存成功，请重试" +
                "（Key 若已填好会保留，不用重新导入）"
        }
        return null
    }

    fun deleteConfig(id: String) {
        if (id == AiModelConfig.BUILTIN.id) return
        refreshFromStore()
        _configs.value = _configs.value.filter { it.id != id }
        keys.remove(id)
        if (_activeId.value == id) setActive(AiModelConfig.BUILTIN.id)
        saveConfigs()
    }

    /** 切换选中模型并同步落盘；id 不存在则拒绝，不写悬空选中。 */
    fun setActive(id: String): Boolean {
        refreshFromStore()
        if (_configs.value.none { it.id == id }) return false
        _activeId.value = id
        alignedActiveRaw = id
        store.putString("aiActiveConfigId", id)
        return store.flush()
    }

    // Token 用量：configId -> [prompt, completion, requests]
    fun usageOf(configId: String): Triple<Long, Long, Long> {
        val o = try { JSONObject(store.getString("aiUsageV1", "{}")) } catch (e: Exception) { JSONObject() }
        val a = o.optJSONArray(configId) ?: return Triple(0, 0, 0)
        return Triple(a.optLong(0), a.optLong(1), a.optLong(2))
    }

    fun addUsage(configId: String, prompt: Long, completion: Long) {
        val o = try { JSONObject(store.getString("aiUsageV1", "{}")) } catch (e: Exception) { JSONObject() }
        val cur = usageOf(configId)
        o.put(configId, JSONArray(listOf(cur.first + prompt, cur.second + completion, cur.third + 1)))
        store.putString("aiUsageV1", o.toString())
    }

    // 对话历史
    private val _conversations = MutableStateFlow(loadConversations())
    val conversations: StateFlow<List<AiConversation>> = _conversations

    private fun loadConversations(): List<AiConversation> {
        val raw = store.getString("aiConversationsV1", "")
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { AiConversation.fromJson(arr.getJSONObject(it)) }
                .sortedByDescending { it.updatedAt }
        } catch (e: Exception) { emptyList() }
    }

    fun saveConversation(conv: AiConversation) {
        conv.updatedAt = System.currentTimeMillis()
        val list = (listOf(conv) + _conversations.value.filter { it.id != conv.id })
            .sortedByDescending { it.updatedAt }.take(50)
        _conversations.value = list
        persistConversations()
    }

    fun deleteConversation(id: String) {
        _conversations.value = _conversations.value.filter { it.id != id }
        persistConversations()
        saveDraft(id, "") // 对话删了草稿一并清，不留孤儿草稿串到新对话
    }

    fun clearConversations() {
        _conversations.value = emptyList()
        persistConversations()
        draftPrefs.edit().clear().apply()
    }

    // ---------------- 输入草稿（按对话隔离持久化） ----------------
    // 独立 SharedPreferences：不走 Store.putString，避免每敲几个字就
    // bump settingsVersion 触发整树重组；也不进备份导出（草稿是临时输入）。
    // key = 对话 id；尚未落盘的新对话（conversation==null）用固定键，
    // 首次发送建对话后由页面把该键清空，不会串到别的对话。
    private val draftPrefs = context.applicationContext
        .getSharedPreferences("ai-drafts", Context.MODE_PRIVATE)

    private fun draftKey(conversationId: String?): String =
        conversationId?.takeIf { it.isNotBlank() } ?: "__new__"

    /** 取某对话的草稿（无则空串）。 */
    fun draftFor(conversationId: String?): String {
        val raw = draftPrefs.getString(draftKey(conversationId), "") ?: ""
        if (raw.isBlank()) return ""
        return try {
            JSONObject(raw).optString("t")
        } catch (e: Exception) {
            raw // 兼容/损坏时按原文返回，不丢用户输入
        }
    }

    /** 保存某对话草稿；空文本即删除。封顶条数与单条长度防膨胀。 */
    fun saveDraft(conversationId: String?, text: String) {
        val key = draftKey(conversationId)
        val editor = draftPrefs.edit()
        if (text.isBlank()) {
            editor.remove(key).apply()
            return
        }
        val capped = text.take(4_000)
        if (draftFor(conversationId) == capped) return
        editor.putString(
            key,
            JSONObject().put("t", capped)
                .put("at", System.currentTimeMillis()).toString(),
        )
        // 封顶 50 份：超了删最旧的（按 at；解析失败的按最旧处理）
        val all = draftPrefs.all
        if (all.size >= 50) {
            val sorted = all.entries.sortedBy { (_, v) ->
                try {
                    JSONObject(v as? String ?: "").optLong("at")
                } catch (e: Exception) {
                    0L
                }
            }
            sorted.take(all.size - 49).forEach { (k, _) ->
                if (k != key) editor.remove(k)
            }
        }
        editor.apply()
    }

    fun renameConversation(id: String, title: String) {
        _conversations.value.firstOrNull { it.id == id }?.title = title
        _conversations.value = _conversations.value.toList()
        persistConversations()
    }

    private fun persistConversations() {
        // 图片 base64 不落盘（AiMsg 只存 hasImage 标记）；单对话消息上限 200 条
        store.putString(
            "aiConversationsV1",
            JSONArray(_conversations.value.map { c ->
                if (c.messages.size > 200) {
                    c.copy(messages = c.messages.takeLast(200).toMutableList()).toJson()
                } else c.toJson()
            }).toString(),
        )
    }

    // 偏好：音乐画像采集 / AI DJ / 反馈
    var profileEnabled: Boolean
        get() = store.getBoolean("aiProfileEnabled", true)
        set(v) = store.putBoolean("aiProfileEnabled", v)
    var djEnabled: Boolean
        get() = store.getBoolean("aiDjEnabled", false)
        set(v) = store.putBoolean("aiDjEnabled", v)
    var djMood: String
        get() = store.getString("aiDjMood", "")
        set(v) = store.putString("aiDjMood", v)

    // 语音：识别后自动发送 / 回复朗读 / 连续对话（朗读完自动再听）
    var voiceAutoSend: Boolean
        get() = store.getBoolean("aiVoiceAutoSend", true)
        set(v) = store.putBoolean("aiVoiceAutoSend", v)
    var ttsEnabled: Boolean
        get() = store.getBoolean("aiTtsEnabled", false)
        set(v) = store.putBoolean("aiTtsEnabled", v)
    var continuousVoice: Boolean
        get() = store.getBoolean("aiContinuousVoice", false)
        set(v) = store.putBoolean("aiContinuousVoice", v)

    /** 推荐反馈：trackKey -> like/dislike/skip 计数，JSON 存 settings。 */
    fun feedback(): JSONObject =
        try { JSONObject(store.getString("aiFeedbackV1", "{}")) } catch (e: Exception) { JSONObject() }

    fun recordFeedback(trackKey: String, kind: String) {
        val o = feedback()
        val entry = o.optJSONObject(trackKey) ?: JSONObject()
        entry.put(kind, entry.optInt(kind) + 1)
        o.put(trackKey, entry)
        store.putString("aiFeedbackV1", o.toString())
    }

    fun dislikedKeys(): Set<String> {
        val o = feedback()
        val out = mutableSetOf<String>()
        o.keys().forEach { k ->
            val e = o.optJSONObject(k)
            if (e != null && e.optInt("dislike") > e.optInt("like")) out.add(k)
        }
        return out
    }
}

// ---------------- OpenAI 兼容客户端 ----------------

data class AiToolCall(val id: String, val name: String, var arguments: String)

data class AiCompletion(
    val text: String,
    val toolCalls: List<AiToolCall>,
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
)

class AiHttpException(val code: Int, message: String) : Exception(message)

/** org.json 的 optString 对 JSONObject.NULL 返回字面量 "null"，是回复尾巴乱码的头号来源；一律走这里。 */
internal fun JSONObject.optStringOrEmpty(name: String): String = when (val v = opt(name)) {
    null, JSONObject.NULL -> ""
    is String -> v
    is JSONObject, is JSONArray -> v.toString()
    else -> v.toString()
}

/**
 * delta/message 的 content 提取：字符串直取；null/缺失为空（绝不变成 "null"）；
 * 数组形态（[{type:text,text:…}]，部分上游/多模态）只拼 text 部分；对象形态取 text/content。
 */
internal fun aiContentText(value: Any?): String = when (value) {
    null, JSONObject.NULL -> ""
    is String -> value
    is JSONArray -> buildString {
        for (i in 0 until value.length()) {
            when (val part = value.opt(i)) {
                is String -> append(part)
                is JSONObject -> append(
                    part.optStringOrEmpty("text").ifBlank { part.optStringOrEmpty("content") },
                )
                else -> Unit
            }
        }
    }
    is JSONObject -> value.optStringOrEmpty("text")
        .ifBlank { value.optStringOrEmpty("content") }
    else -> ""
}

/**
 * 回复正文清洗：正文只留人话。工具协议块（flyme-tool/tool_call/DSML/function）、
 * 思考块（think）、特殊 token（<|im_end|> 等）、[DONE]、usage 等元数据 JSON 尾巴、
 * 字面量转义（\n、\uXXXX）、孤立代理项/替换符/control 字符，一律不进正文。
 * visible(streaming=true) 额外缓冲半截标记：未闭合的代码块/协议块不展示，
 * 尾部疑似标记前缀（<thi、``、[DO、\u4e、孤立高代理项等）先扣住，下一片到了再判定，避免闪现乱码。
 */
object AiTextCleaner {
    private val thinkClosed = Regex(
        """<(think|thinking|reasoning)>.*?</\1>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val toolFenceClosed = Regex(
        """```(?:flyme-tool|tool_call|tool_code|function_call)\b.*?```""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val toolTagClosed = Regex(
        """<(tool_call|toolcall|function_calls|function-calls)>.*?</\1>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val functionTagClosed = Regex(
        """<function=[^>\n]*>.*?</function>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val invokeClosed = Regex(
        """<invoke\b[^>]*>.*?</invoke>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val dsmlClosed = Regex(
        """<[^>\n]*DSML[^>\n]*>.*?</[^>\n]*DSML[^>\n]*>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val specialToken = Regex("""<\|[^|>\n]{0,48}\|>""")
    private val doneLine = Regex("""(?m)^[ \t]*(?:data:[ \t]*)?\[DONE\][ \t]*$""", RegexOption.IGNORE_CASE)
    private val literalUnicode = Regex("""\\u([0-9a-fA-F]{4})""")
    private val partialEscapeTail = Regex("""\\(?:u[0-9a-fA-F]{0,3})?$""")

    /** 流式尾部扣留判定用的标记全集（尾巴是其真前缀就先不展示）。 */
    private val markers = listOf(
        "```flyme-tool", "```tool_call", "<think>", "</think>", "<thinking>",
        "<tool_call>", "<function_calls>", "<function=", "[DONE]", "<|im_end|>",
        "<|endoftext|>", "<|end_of_turn|>", "[TOOL_CALLS]",
    )

    fun cleanFinal(raw: String): String {
        var text = raw.replace("\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n')
        text = stripBadChars(text)
        // 整段是上游 JSON 信封（content 被二次编码时）：只在确为补全信封时拆出正文
        unwrapEnvelope(text.trim())?.let { text = it }
        // 无开标签的思考尾巴：…思考…</think>正文（部分推理模型这样吐）
        val strayClose = Regex("""</(?:think|thinking|reasoning)>""", RegexOption.IGNORE_CASE)
            .find(text)
        if (strayClose != null &&
            !Regex("""<(?:think|thinking|reasoning)>""", RegexOption.IGNORE_CASE)
                .containsMatchIn(text.substring(0, strayClose.range.first))
        ) {
            text = text.substring(strayClose.range.last + 1)
        }
        text = thinkClosed.replace(text, "")
        text = toolFenceClosed.replace(text, "")
        text = toolTagClosed.replace(text, "")
        text = functionTagClosed.replace(text, "")
        text = dsmlClosed.replace(text, "")
        text = invokeClosed.replace(text, "")
        // 未闭合的协议/思考块：从标记处截到结尾（多为 max_tokens 截断或协议泄漏）
        text = cutUnclosed(text)
        text = specialToken.replace(text, "")
        text = text.replace("</s>", "")
        text = doneLine.replace(text, "")
        text = Regex("""\[DONE\]\s*$""", RegexOption.IGNORE_CASE).replace(text, "")
        // [TOOL_CALLS] 后跟 JSON 的协议尾巴
        Regex("""\[TOOL_CALLS\]\s*[\[{]""").find(text)?.let {
            text = text.substring(0, it.range.first)
        }
        text = stripMetadataTail(text)
        text = unescapeLiterals(text)
        // content:null 旧 bug 的残留形态：结尾连排 null / 独立行 null / 句读后粘连 null
        text = Regex("""(?:null){2,}\s*$""").replace(text, "")
        text = Regex("""\n[ \t]*null[ \t]*$""").replace(text, "")
        text = Regex("""([。！？.!?…])null\s*$""").replace(text, "$1")
        if (text.trim() == "null") text = ""
        text = Regex("""\n{3,}""").replace(text, "\n\n")
        return text.trim()
    }

    /** 流式可见文本：扣住未闭合代码块与半截标记，其余同 cleanFinal。 */
    fun visible(raw: String, streaming: Boolean): String {
        if (!streaming) return cleanFinal(raw)
        var text = raw
        // 未闭合的 ``` 代码块整块扣住（闭合后一次出现；flyme-tool 块则被 cleanFinal 剥掉）
        val fenceStarts = Regex("""(?m)^[ \t]*```""").findAll(text).map { it.range.first }.toList()
        if (fenceStarts.size % 2 == 1) text = text.substring(0, fenceStarts.last())
        // 尾部半截转义 / 孤立高代理项先扣住，等下一片拼齐
        partialEscapeTail.find(text)?.let { text = text.substring(0, it.range.first) }
        if (text.isNotEmpty() && text.last().isHighSurrogate()) text = text.dropLast(1)
        // 尾部是某标记的真前缀（如 <thi、``、[DO、<|im_）先扣住
        val maxCheck = minOf(text.length, markers.maxOf { it.length } - 1)
        for (len in maxCheck downTo 1) {
            val suffix = text.takeLast(len)
            if (markers.any { it.length > len && it.startsWith(suffix, ignoreCase = true) }) {
                text = text.dropLast(len)
                break
            }
        }
        // 尾部半截 Markdown 标记（** / * / `）不闪现
        text = Regex("""(\*\*|\*|`)$""").replace(text, "")
        return cleanFinal(text)
    }

    /** 截掉未闭合的思考/工具协议块（标记出现但没有对应闭合）。 */
    private fun cutUnclosed(text: String): String {
        var cut = text.length
        val openers = listOf(
            Regex("""<(?:think|thinking|reasoning)>""", RegexOption.IGNORE_CASE) to
                Regex("""</(?:think|thinking|reasoning)>""", RegexOption.IGNORE_CASE),
            Regex("""```(?:flyme-tool|tool_call|tool_code|function_call)\b""", RegexOption.IGNORE_CASE) to
                Regex("""```"""),
            Regex("""<(?:tool_call|toolcall|function_calls|function-calls)>""", RegexOption.IGNORE_CASE) to
                Regex("""</(?:tool_call|toolcall|function_calls|function-calls)>""", RegexOption.IGNORE_CASE),
            Regex("""<function=[^>\n]*>""", RegexOption.IGNORE_CASE) to
                Regex("""</function>""", RegexOption.IGNORE_CASE),
            Regex("""<[^>\n]*DSML[^>\n]*>""", RegexOption.IGNORE_CASE) to
                Regex("""</[^>\n]*DSML[^>\n]*>""", RegexOption.IGNORE_CASE),
        )
        for ((open, close) in openers) {
            for (m in open.findAll(text)) {
                if (m.range.first >= cut) break
                if (!close.containsMatchIn(text.substring(m.range.last + 1))) {
                    cut = minOf(cut, m.range.first)
                    break
                }
            }
        }
        return text.substring(0, cut)
    }

    /** 剥掉拼进正文尾巴的元数据 JSON（usage / finish_reason / 原始 SSE chunk 行）。 */
    private fun stripMetadataTail(text: String): String {
        var t = text.trimEnd()
        while (true) {
            // 原始 SSE 行残留：data: {...}
            val dataLine = Regex("""(?m)^[ \t]*data:[ \t]*\{.*$""").find(t)
            if (dataLine != null && dataLine.range.last >= t.length - 1) {
                t = t.substring(0, dataLine.range.first).trimEnd()
                continue
            }
            if (!t.endsWith("}")) break
            val start = matchingBraceStart(t) ?: break
            val tail = t.substring(start)
            val isMetadata = listOf(
                "\"usage\"", "\"prompt_tokens\"", "\"completion_tokens\"",
                "\"total_tokens\"", "\"finish_reason\"", "\"tool_calls\"",
            ).any { tail.contains(it) } && start > 0
            if (!isMetadata) break
            t = t.substring(0, start).trimEnd()
        }
        return t
    }

    /** 找与结尾 } 配对的 { 位置（字符串感知的括号匹配）。 */
    private fun matchingBraceStart(t: String): Int? {
        var depth = 0
        var inString = false
        var i = t.length - 1
        while (i >= 0) {
            val ch = t[i]
            when {
                inString -> if (ch == '"' && (i == 0 || t[i - 1] != '\\')) inString = false
                ch == '"' -> inString = true
                ch == '}' -> depth++
                ch == '{' -> { depth--; if (depth == 0) return i }
            }
            i--
        }
        return null
    }

    /** 整段为补全信封 JSON 时拆正文；普通 JSON 回答（无 choices/usage 等信封键）原样保留。 */
    private fun unwrapEnvelope(trimmed: String): String? {
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        val o = try { JSONObject(trimmed) } catch (e: Exception) { return null }
        val choice = o.optJSONArray("choices")?.optJSONObject(0)
        if (choice != null) {
            val msg = choice.optJSONObject("message") ?: choice.optJSONObject("delta")
            val content = aiContentText(msg?.opt("content"))
                .ifBlank { aiContentText(choice.opt("text")) }
            return content
        }
        if (o.has("usage") || o.has("prompt_tokens")) return ""
        return null
    }

    /** 字面量转义泄漏：\n 成片出现且真实换行缺席/更少时才还原，避免误伤正文里谈转义符。 */
    private fun unescapeLiterals(text: String): String {
        var t = text
        val literalNewlines = Regex("""\\n""").findAll(t).count()
        val realNewlines = t.count { it == '\n' }
        if (literalNewlines >= 2 && literalNewlines > realNewlines ||
            literalNewlines == 1 && realNewlines == 0 && t.length > 40
        ) {
            t = t.replace("\\r\\n", "\n").replace("\\n", "\n")
                .replace("\\r", "\n").replace("\\t", "\t")
        }
        // \uXXXX 成片泄漏（≥2 个）才还原；单个可能是正文在谈编码
        if (literalUnicode.findAll(t).count() >= 2) {
            t = literalUnicode.replace(t) { m ->
                val code = m.groupValues[1].toInt(16)
                if (code in 0xD800..0xDFFF) "" else code.toChar().toString()
            }
        }
        return t
    }

    /** 去掉替换符、孤立代理项与控制字符（保留换行/制表）。 */
    private fun stripBadChars(text: String): String = buildString(text.length) {
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch == '\uFFFD' -> i++
                ch.isHighSurrogate() -> {
                    if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                        append(ch); append(text[i + 1]); i += 2
                    } else i++
                }
                ch.isLowSurrogate() -> i++
                ch == '\n' || ch == '\t' -> { append(ch); i++ }
                ch.isISOControl() -> i++
                else -> { append(ch); i++ }
            }
        }
    }
}

/**
 * SSE/NDJSON 流式解析器（内置 /api/ai 通道与直连 OpenAI 兼容通道共用同一套）：
 * - 标准 SSE：多行 data: 按事件拼接、注释心跳行忽略、[DONE] 终止；
 * - 无空行分隔的连排 data:、一包多 JSON、JSON 后粘 [DONE] 都能拆；
 * - 上游无视 stream 返回整包 JSON / NDJSON（Ollama 形态）也能读；
 * - content 为 null/数组/对象、tool_calls 分片（name/arguments/id 碎片、缺 index、
 *   arguments 为对象、旧式 function_call）都正确拼装，元数据不进正文。
 * 逐行喂入即可单测；onDelta 只回调正文增量。
 */
class AiSseParser(private val onDelta: (String) -> Unit) {
    private val sb = StringBuilder()
    private val calls = sortedMapOf<Int, AiToolCall>()
    private var promptTokens = 0L
    private var completionTokens = 0L
    var done = false
        private set
    private val dataBuf = StringBuilder()
    private val plainBuf = StringBuilder()

    fun feedLine(line: String) {
        if (done) return
        val t = line.trimEnd('\r', '\n')
        when {
            t.isBlank() -> flushEvent()
            t.startsWith(":") -> Unit // SSE 注释/心跳
            t.startsWith("data:") -> {
                if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                dataBuf.append(t.removePrefix("data:").removePrefix(" "))
            }
            t.startsWith("event:") || t.startsWith("id:") || t.startsWith("retry:") -> Unit
            else -> {
                flushEvent()
                val trimmed = t.trim()
                val obj = if (trimmed.startsWith("{")) {
                    try { JSONObject(trimmed) } catch (e: Exception) { null }
                } else null
                if (obj != null) handleObject(obj)
                else if (trimmed == "[DONE]") done = true
                else plainBuf.appendLine(t) // 可能是整包 pretty JSON 的一行，finish 时再试
            }
        }
    }

    fun finish(): AiCompletion {
        flushEvent()
        if (plainBuf.isNotBlank() && sb.isEmpty()) {
            try { handleObject(JSONObject(plainBuf.toString().trim())) } catch (e: Exception) { }
        }
        return AiCompletion(
            sb.toString(),
            calls.values.filter { it.name.isNotBlank() },
            promptTokens, completionTokens,
        )
    }

    private fun flushEvent() {
        if (dataBuf.isEmpty()) return
        val payload = dataBuf.toString()
        dataBuf.clear()
        handlePayload(payload)
    }

    private fun handlePayload(payload: String) {
        var p = payload.trim()
        if (p.isBlank()) return
        if (p.equals("[DONE]", ignoreCase = true)) { done = true; return }
        // 一包多 JSON / JSON 后粘 [DONE]：按括号平衡逐个拆
        for (chunk in splitJsonObjects(p)) {
            if (chunk.equals("[DONE]", ignoreCase = true)) { done = true; continue }
            val o = try { JSONObject(chunk) } catch (e: Exception) { continue }
            handleObject(o)
            if (done) return
        }
        p = "" // 已处理
    }

    /** 字符串感知的顶层 JSON 对象切分；非 JSON 残段（如 [DONE]）原样返回。 */
    private fun splitJsonObjects(p: String): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < p.length) {
            while (i < p.length && p[i].isWhitespace()) i++
            if (i >= p.length) break
            if (p[i] != '{') {
                val rest = p.substring(i).trim()
                if (rest.isNotBlank()) out += rest
                break
            }
            var depth = 0
            var inString = false
            var j = i
            while (j < p.length) {
                val ch = p[j]
                when {
                    inString -> if (ch == '\\') j++ else if (ch == '"') inString = false
                    ch == '"' -> inString = true
                    ch == '{' -> depth++
                    ch == '}' -> { depth--; if (depth == 0) break }
                }
                j++
            }
            if (j >= p.length) { out += p.substring(i); break }
            out += p.substring(i, j + 1)
            i = j + 1
        }
        return out
    }

    private fun handleObject(o: JSONObject) {
        o.optJSONObject("usage")?.let {
            promptTokens = it.optLong("prompt_tokens", promptTokens)
            completionTokens = it.optLong("completion_tokens", completionTokens)
        }
        val choice = o.optJSONArray("choices")?.optJSONObject(0)
        if (choice == null) {
            // Ollama/直连形态：{message:{content},done:true} 或裸 delta
            val msg = o.optJSONObject("message") ?: o.optJSONObject("delta")
            if (msg != null) emitDelta(msg)
            if (o.optBoolean("done")) done = true
            // 流中途 error 事件：抛给上层走错误/兜底，不把错误 JSON 当正文
            val err = o.optJSONObject("error")?.optStringOrEmpty("message")
            if (!err.isNullOrBlank() && sb.isEmpty() && calls.isEmpty()) {
                throw AiHttpException(200, err)
            }
            return
        }
        val delta = choice.optJSONObject("delta")
            ?: choice.optJSONObject("message")
            ?: choice
        emitDelta(delta)
        // 个别上游把 tool_calls 放在 choice 层而非 delta 层
        if (delta !== choice) choice.optJSONArray("tool_calls")?.let { mergeToolCalls(it) }
    }

    private fun emitDelta(delta: JSONObject) {
        // reasoning_content / reasoning 是思考过程，永不进正文
        val piece = aiContentText(delta.opt("content"))
            .ifBlank { aiContentText(delta.opt("text")) }
        if (piece.isNotEmpty()) {
            sb.append(piece)
            onDelta(piece)
        }
        delta.optJSONArray("tool_calls")?.let { mergeToolCalls(it) }
        delta.optJSONObject("tool_calls")?.let { mergeToolCalls(JSONArray().put(it)) }
        // 旧式 function_call 分片
        delta.optJSONObject("function_call")?.let { fn ->
            mergeCall(0, "", fn.optStringOrEmpty("name"), fn.optStringOrEmpty("arguments"))
        }
    }

    private fun mergeToolCalls(arr: JSONArray) {
        for (i in 0 until arr.length()) {
            val tc = arr.optJSONObject(i) ?: continue
            val fn = tc.optJSONObject("function") ?: tc
            val argsRaw = fn.opt("arguments")
            val args = when (argsRaw) {
                null, JSONObject.NULL -> ""
                is String -> argsRaw
                else -> argsRaw.toString()
            }
            mergeCall(
                tc.optInt("index", i),
                tc.optStringOrEmpty("id"),
                fn.optStringOrEmpty("name"),
                args,
            )
        }
    }

    private fun mergeCall(index: Int, id: String, namePiece: String, argsPiece: String) {
        var idx = index
        val existing = calls[idx]
        // 缺 index 的上游每片都报 0：新 id 出现说明是另一个调用，另开一格
        if (existing != null && id.isNotBlank() && existing.id.isNotBlank() &&
            existing.id != id && !existing.id.startsWith("call_")
        ) {
            idx = (calls.keys.maxOrNull() ?: -1) + 1
        }
        val cur = calls[idx]
        if (cur == null) {
            calls[idx] = AiToolCall(id.ifBlank { "call_$idx" }, namePiece, argsPiece)
            return
        }
        val mergedId = when {
            cur.id.startsWith("call_") && id.isNotBlank() -> id
            else -> cur.id
        }
        // name 可能是碎片、也可能每片重复全名：能拼则拼、重复则取全的
        val mergedName = when {
            namePiece.isBlank() -> cur.name
            cur.name.isBlank() -> namePiece
            namePiece.startsWith(cur.name) -> namePiece
            cur.name.startsWith(namePiece) -> cur.name
            else -> cur.name + namePiece
        }
        calls[idx] = AiToolCall(mergedId, mergedName, cur.arguments + argsPiece)
    }
}

/**
 * OpenAI 兼容 /chat/completions 客户端：SSE 流式、function calling、
 * 多模态图片（image_url data URL）、可取消（disconnect）、用量回读。
 * 内置通道 baseUrl 指向正式站 /api/ai，路径同为 /chat/completions。
 */
class AiClient(private val cfg: AiModelConfig, private val apiKey: String) {
    @Volatile private var conn: HttpURLConnection? = null
    @Volatile private var cancelled = false

    /**
     * 本逻辑请求的幂等标记：一个 AiClient 实例只发一轮生成请求，
     * 标记随请求发出；上游若支持 Idempotency-Key，任何重发都不会
     * 重复生成/计费。引擎侧同时不再自动重试生成类请求（见 AiEngine）。
     */
    private val idempotencyKey: String = java.util.UUID.randomUUID().toString()

    /** 请求总时限（连接+发送+流式接收合计），不是单次 read 的空闲超时。 */
    private val totalTimeoutMs: Long = cfg.timeoutSec.coerceIn(10, 300) * 1000L

    fun cancel() {
        cancelled = true
        try { conn?.disconnect() } catch (e: Exception) { }
    }

    private fun endpoint(): String {
        // 自定义地址强制 https（本机回环除外），http 直接拒绝并提示
        val base = AiBaseUrl.normalize(cfg.baseUrl)
        return if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
    }

    private fun remainingMs(deadlineAt: Long): Long =
        deadlineAt - System.currentTimeMillis()

    private fun checkDeadline(deadlineAt: Long) {
        if (cancelled) throw CancellationException("已停止生成")
        if (remainingMs(deadlineAt) <= 0) {
            try { conn?.disconnect() } catch (e: Exception) { }
            throw AiHttpException(
                0,
                "模型响应超时（总时限 ${totalTimeoutMs / 1000} 秒），" +
                    "已停止等待，可重试或在模型设置里调大超时",
            )
        }
    }

    /**
     * 有界读取：总截止 + 响应大小上限。每次底层读前把 readTimeout
     * 压到剩余总时限，慢速滴流也不能无限拖；超上限立即断开报错，
     * 不把无界响应读进内存。truncate=true 时只取上限内部分（错误体）。
     */
    private fun readBounded(
        c: HttpURLConnection,
        input: InputStream,
        deadlineAt: Long,
        maxBytes: Int,
        truncate: Boolean = false,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        val buffered = BufferedInputStream(input)
        while (true) {
            checkDeadline(deadlineAt)
            c.readTimeout = remainingMs(deadlineAt).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
            val n = buffered.read(buf)
            if (n < 0) break
            if (out.size() + n > maxBytes) {
                if (truncate) {
                    out.write(buf, 0, (maxBytes - out.size()).coerceAtLeast(0))
                    break
                }
                try { c.disconnect() } catch (e: Exception) { }
                throw AiHttpException(
                    0,
                    "模型响应过大（超过 ${maxBytes / 1024 / 1024}MB 上限），已停止接收",
                )
            }
            out.write(buf, 0, n)
        }
        checkDeadline(deadlineAt)
        return out.toByteArray()
    }

    private fun open(body: String, deadlineAt: Long): HttpURLConnection {
        checkDeadline(deadlineAt)
        val c = URL(endpoint()).openConnection() as HttpURLConnection
        conn = c
        c.requestMethod = "POST"
        c.connectTimeout = minOf(20_000L, remainingMs(deadlineAt).coerceAtLeast(1)).toInt()
        c.readTimeout = remainingMs(deadlineAt).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", if (cfg.stream) "text/event-stream" else "application/json")
        c.setRequestProperty("Idempotency-Key", idempotencyKey)
        if (apiKey.isNotBlank()) c.setRequestProperty("Authorization", "Bearer $apiKey")
        if (cfg.builtin) c.setRequestProperty("Origin", "tauri://localhost")
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        checkDeadline(deadlineAt)
        return c
    }

    /**
     * 发起一轮补全。messages 为 OpenAI 格式 JSONArray（由引擎组装，含 system/tool）。
     * onDelta 流式增量回调（主线程外，调用方自行切线程更新 UI 状态）。
     */
    suspend fun complete(
        messages: JSONArray,
        tools: JSONArray?,
        onDelta: (String) -> Unit,
    ): AiCompletion = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("model", cfg.modelId)
            put("messages", messages)
            put("temperature", cfg.temperature)
            put("max_tokens", cfg.maxTokens)
            put("stream", cfg.stream)
            if (cfg.stream && !cfg.builtin) {
                put("stream_options", JSONObject().put("include_usage", true))
            }
            if (tools != null && cfg.tools) {
                put("tools", tools)
                put("tool_choice", "auto")
            }
        }
        val deadlineAt = System.currentTimeMillis() + totalTimeoutMs
        val c = open(body.toString(), deadlineAt)
        try {
            checkDeadline(deadlineAt)
            val code = c.responseCode
            if (code !in 200..299) {
                val errText = c.errorStream?.let {
                    String(
                        readBounded(c, it, deadlineAt, MAX_ERROR_BYTES, truncate = true),
                        Charsets.UTF_8,
                    )
                } ?: ""
                val detail = try {
                    JSONObject(errText).optJSONObject("error")?.optString("message")
                        ?.ifBlank { null } ?: errText.take(200)
                } catch (e: Exception) { errText.take(200) }
                throw AiHttpException(code, friendlyHttpError(code, detail))
            }
            val result = if (cfg.stream) {
                parseSse(c, onDelta, deadlineAt)
            } else {
                parseJson(c, onDelta, deadlineAt)
            }
            // 点停止后即使响应已收完也不把结果交回引擎执行工具调用
            if (cancelled) throw CancellationException("已停止生成")
            result
        } catch (e: java.net.SocketTimeoutException) {
            if (cancelled) throw CancellationException("已停止生成")
            checkDeadline(deadlineAt) // 到总截止则抛人话超时
            throw AiHttpException(0, "连接模型超时，检查网络或接口地址后重试")
        } catch (e: java.io.IOException) {
            if (cancelled) throw CancellationException("已停止生成")
            throw e
        } finally {
            try { c.disconnect() } catch (e: Exception) { }
            conn = null
        }
    }

    private fun friendlyHttpError(code: Int, detail: String): String = when (code) {
        // 401 与 403 必须分开说：403 常见于无该模型权限/额度/地区/
        // 风控，Key 本身可能完全没问题，一律说「Key 无效」会让用户
        // 反复重新导入一把好 Key。两种情况都不清除已存配置。
        401 -> "服务商拒绝了这个 Key（HTTP 401）：Key 可能填错、过期或被停用，" +
            "检查后在模型管理里改一次即可；已选模型保留着，不用重选" +
            detail.let { if (it.isBlank()) "" else "（服务商说：$it）" }
        403 -> "服务商拒绝了这次请求（HTTP 403）：常见是这个 Key 没有该模型的权限、" +
            "额度或地区限制、或被风控，不一定是 Key 填错；已保存的 Key 和模型都保留着" +
            detail.let { if (it.isBlank()) "" else "（服务商说：$it）" }
        404 -> "接口或模型不存在（HTTP 404）：检查接口地址与已选模型名，" +
            "这与 Key 无关，Key 不用重新填"
        429 -> "请求太频繁或额度不足（HTTP 429），稍后再试；Key 与模型配置都保留着"
        in 500..599 -> "模型服务暂时不可用（HTTP $code），稍后再试；" +
            "这是服务商的问题，Key 不用重新填"
        else -> "请求失败（HTTP $code）${detail.let { if (it.isBlank()) "" else "：$it" }}"
    }

    private fun parseJson(
        c: HttpURLConnection,
        onDelta: (String) -> Unit,
        deadlineAt: Long,
    ): AiCompletion {
        val text = String(
            readBounded(c, c.inputStream, deadlineAt, MAX_RESPONSE_BYTES),
            Charsets.UTF_8,
        )
        // 上游无视 stream=false 返回 SSE 时也能读
        if (text.trimStart().startsWith("data:")) {
            val parser = AiSseParser(onDelta)
            text.lineSequence().forEach { parser.feedLine(it) }
            return parser.finish()
        }
        val o = JSONObject(text)
        val choice = o.optJSONArray("choices")?.optJSONObject(0)
            ?: throw AiHttpException(200, "模型没有返回内容")
        val msg = choice.optJSONObject("message") ?: choice.optJSONObject("delta") ?: choice
        // content 为 null（纯工具调用）时是空串，绝不能变成字面量 "null"
        val content = aiContentText(msg.opt("content"))
            .ifBlank { aiContentText(choice.opt("text")) }
        if (content.isNotEmpty()) onDelta(content)
        val calls = mutableListOf<AiToolCall>()
        val arr = msg.optJSONArray("tool_calls") ?: choice.optJSONArray("tool_calls")
        if (arr != null) for (i in 0 until arr.length()) {
            val tc = arr.optJSONObject(i) ?: continue
            val fn = tc.optJSONObject("function") ?: tc
            val argsRaw = fn.opt("arguments")
            val args = when (argsRaw) {
                null, JSONObject.NULL -> "{}"
                is String -> argsRaw.ifBlank { "{}" }
                else -> argsRaw.toString()
            }
            val name = fn.optStringOrEmpty("name")
            if (name.isNotBlank()) {
                calls.add(
                    AiToolCall(
                        tc.optStringOrEmpty("id").ifBlank { "call_$i" }, name, args,
                    ),
                )
            }
        }
        val usage = o.optJSONObject("usage")
        return AiCompletion(
            content, calls,
            usage?.optLong("prompt_tokens") ?: 0,
            usage?.optLong("completion_tokens") ?: 0,
        )
    }

    private fun parseSse(
        c: HttpURLConnection,
        onDelta: (String) -> Unit,
        deadlineAt: Long,
    ): AiCompletion {
        val parser = AiSseParser(onDelta)
        // 有界逐行读：单行/总量/总时限三重上限。旧版 readLine 无界，
        // 异常上游发超大行或慢速滴流可把内存/等待拖到无上限。
        // 按字节切行再 UTF-8 解码，半截多字节字符不会被解成替换符
        // （行内字节完整才解码，SSE 行本身是完整 UTF-8）。
        val input = BufferedInputStream(c.inputStream)
        var totalBytes = 0L
        val lineBuf = ByteArrayOutputStream()
        fun feedLineBytes() {
            val line = String(lineBuf.toByteArray(), Charsets.UTF_8)
                .trimEnd('\r')
            lineBuf.reset()
            parser.feedLine(line)
        }
        val chunk = ByteArray(16 * 1024)
        while (!parser.done) {
            checkDeadline(deadlineAt)
            c.readTimeout = remainingMs(deadlineAt)
                .coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
            val n = input.read(chunk)
            if (n < 0) break
            totalBytes += n
            if (totalBytes > MAX_RESPONSE_BYTES) {
                try { c.disconnect() } catch (e: Exception) { }
                throw AiHttpException(
                    0,
                    "模型响应过大（超过 ${MAX_RESPONSE_BYTES / 1024 / 1024}MB 上限），已停止接收",
                )
            }
            var start = 0
            for (i in 0 until n) {
                if (chunk[i] == '\n'.code.toByte()) {
                    lineBuf.write(chunk, start, i - start)
                    if (lineBuf.size() > MAX_LINE_BYTES) {
                        try { c.disconnect() } catch (e: Exception) { }
                        throw AiHttpException(0, "模型响应单行过大，已停止接收")
                    }
                    feedLineBytes()
                    if (parser.done) break
                    start = i + 1
                }
            }
            if (parser.done) break
            if (start < n) {
                lineBuf.write(chunk, start, n - start)
                if (lineBuf.size() > MAX_LINE_BYTES) {
                    try { c.disconnect() } catch (e: Exception) { }
                    throw AiHttpException(0, "模型响应单行过大，已停止接收")
                }
            }
        }
        if (cancelled) throw CancellationException("已停止生成")
        if (lineBuf.size() > 0 && !parser.done) feedLineBytes()
        return parser.finish()
    }

    /** 连接测试：最小补全请求，返回耗时与模型回复片段；失败抛带原因的异常。 */
    suspend fun testConnection(): String {
        val started = System.currentTimeMillis()
        val msgs = JSONArray().put(
            JSONObject().put("role", "user").put("content", "回复 OK 两个字母即可"),
        )
        val probe = AiModelConfig(
            cfg.id, cfg.name, cfg.baseUrl, cfg.modelId,
            temperature = 0.0, maxTokens = 16, timeoutSec = 30,
            stream = false, tools = false, builtin = cfg.builtin,
        )
        val result = AiClient(probe, apiKey).complete(msgs, null) { }
        val ms = System.currentTimeMillis() - started
        return "连接成功 · ${ms}ms · 模型回复：${result.text.trim().take(40).ifBlank { "(空)" }}"
    }

    companion object {
        /** 单轮响应总量上限（SSE/JSON 合计）。 */
        private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        /** SSE 单行上限。 */
        private const val MAX_LINE_BYTES = 1024 * 1024
        /** 错误响应体读取上限（超出截断，只取人话 detail）。 */
        private const val MAX_ERROR_BYTES = 64 * 1024
        /** 模型列表响应上限与总时限。 */
        private const val MAX_MODELS_BYTES = 1024 * 1024
        private const val FETCH_MODELS_DEADLINE_MS = 25_000L

        /**
         * 解析模型列表响应：兼容 {data:[{id}]}/{models:[{name}]}/
         * {data:["模型名"]}/顶层数组等形态；解析不了返回空表，
         * 不把格式差异误判成 Key 无效。字面量 "null" 不算模型名。
         */
        private fun parseModelList(text: String): List<String> {
            val trimmed = text.trim()
            val arrays = mutableListOf<JSONArray>()
            when {
                trimmed.startsWith("[") ->
                    runCatching { JSONArray(trimmed) }.getOrNull()?.let { arrays += it }
                trimmed.startsWith("{") -> {
                    val o = runCatching { JSONObject(trimmed) }.getOrNull()
                        ?: return emptyList()
                    o.optJSONArray("data")?.let { arrays += it }
                    o.optJSONArray("models")?.let { arrays += it }
                }
                else -> return emptyList()
            }
            val models = mutableListOf<String>()
            for (arr in arrays) {
                for (i in 0 until arr.length()) {
                    val name = when (val item = arr.opt(i)) {
                        is String -> item
                        is JSONObject -> item.optStringOrEmpty("id")
                            .ifBlank { item.optStringOrEmpty("name") }
                            .ifBlank { item.optStringOrEmpty("model") }
                        else -> ""
                    }.trim()
                    if (name.isNotBlank() && name != "null") models += name
                }
            }
            return models.distinct().sorted()
        }

        /**
         * 自动获取上游模型列表：填好接口地址 + Key 后调用，不用用户手写模型名。
         * 兼容 base 已含 /v1（GET {base}/models）与未含（GET {base}/v1/models，再退 {base}/models）；
         * Ollama 额外兜底 GET {root}/api/tags。失败抛人话原因，调用方保留手填。
         */
        suspend fun fetchModels(baseUrl: String, apiKey: String): List<String> =
            withContext(Dispatchers.IO) {
                // 拉模型列表同样带 Key：强制 https（本机回环除外）
                val base = AiBaseUrl.normalize(baseUrl)
                val deadlineAt = System.currentTimeMillis() + FETCH_MODELS_DEADLINE_MS
                val candidates = mutableListOf<String>()
                if (base.endsWith("/v1")) candidates += "$base/models"
                else { candidates += "$base/v1/models"; candidates += "$base/models" }
                val root = base.removeSuffix("/v1")
                if (base.contains("11434") || base.contains("ollama", true)) {
                    candidates += "$root/api/tags"
                }
                // 失败分类：网络失败/地址不对/服务商不给列表，都不等于
                // Key 无效。只有每个候选地址都被明确 401/403 拒绝，
                // 才提示 Key/权限问题。任何失败都不清除已存 Key 与
                // 已选模型（本函数只读，调用方也只展示原因）。
                var lastError = "没能获取到模型列表，可以手动填写模型名"
                var authRejections = 0
                var attempts = 0
                for (url in candidates) {
                    val remaining = deadlineAt - System.currentTimeMillis()
                    if (remaining <= 0) {
                        lastError = "获取模型列表超时（网络问题，与 Key 无关），" +
                            "可以手动填写模型名"
                        break
                    }
                    attempts++
                    try {
                        val c = URL(url).openConnection() as HttpURLConnection
                        val perTry = minOf(12_000L, remaining).toInt()
                        c.connectTimeout = perTry; c.readTimeout = perTry
                        c.setRequestProperty("Accept", "application/json")
                        if (apiKey.isNotBlank()) c.setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
                        val code = c.responseCode
                        if (code !in 200..299) {
                            if (code == 401 || code == 403) authRejections++
                            lastError = when (code) {
                                401, 403 -> "服务商拒绝了拉取模型列表的请求（HTTP $code）"
                                404 -> "这个接口地址没有提供模型列表（HTTP 404），" +
                                    "与 Key 无关，可以手动填写模型名"
                                429 -> "请求太频繁（HTTP 429），稍等一下再试；" +
                                    "与 Key 是否有效无关"
                                in 500..599 -> "服务商暂时不可用（HTTP $code），" +
                                    "稍后再试；与 Key 无关"
                                else -> "获取模型列表失败（HTTP $code），" +
                                    "可以手动填写模型名"
                            }
                            c.disconnect()
                            // 不因首个候选 401/403 就放弃：地址少写/多写
                            // /v1 时网关也会回 401，换个候选可能就通，
                            // Key 本身完全没问题。
                            continue
                        }
                        // 响应大小上限：超 1MB 视为异常响应，不无界读入
                        val text = try {
                            val out = ByteArrayOutputStream()
                            val buf = ByteArray(16 * 1024)
                            BufferedInputStream(c.inputStream).use { input ->
                                while (true) {
                                    val left = deadlineAt - System.currentTimeMillis()
                                    if (left <= 0) {
                                        throw IllegalStateException("获取模型列表超时")
                                    }
                                    c.readTimeout = left.coerceIn(1, 12_000).toInt()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    if (out.size() + n > MAX_MODELS_BYTES) {
                                        throw IllegalStateException("模型列表响应过大")
                                    }
                                    out.write(buf, 0, n)
                                }
                            }
                            String(out.toByteArray(), Charsets.UTF_8)
                        } finally {
                            c.disconnect()
                        }
                        val models = parseModelList(text)
                        if (models.isNotEmpty()) return@withContext models
                        lastError = "服务商返回了空的模型列表，可以手动填写模型名；" +
                            "这不代表 Key 无效"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: java.net.SocketTimeoutException) {
                        lastError = "连接服务商超时（网络问题，与 Key 无关），" +
                            "检查网络后重试，或手动填写模型名"
                    } catch (e: java.net.UnknownHostException) {
                        lastError = "找不到这个接口地址（域名解析失败，与 Key 无关），" +
                            "检查接口地址有没有写错"
                    } catch (e: javax.net.ssl.SSLException) {
                        lastError = "与服务商的安全连接失败（证书/网络问题，与 Key 无关），" +
                            "换个网络再试，或手动填写模型名"
                    } catch (e: java.net.ConnectException) {
                        lastError = "连不上服务商（网络问题，与 Key 无关），" +
                            "检查网络或接口地址后重试"
                    } catch (e: java.io.IOException) {
                        lastError = "网络中断，没拉到模型列表（与 Key 无关），" +
                            "重试或手动填写模型名"
                    } catch (e: Exception) {
                        lastError = "没能解析服务商返回的模型列表，可以手动填写模型名；" +
                            "这不代表 Key 无效"
                    }
                }
                if (attempts > 0 && authRejections == attempts) {
                    lastError = if (apiKey.isBlank()) {
                        "还没填 Key，服务商拒绝了拉取模型列表；填好 Key 后会自动重试，" +
                            "也可以先手动填写模型名"
                    } else {
                        "服务商拒绝了用这个 Key 拉取模型列表：可能是 Key 填错/过期，" +
                            "也可能是这个 Key 没有拉列表的权限或接口地址不对。" +
                            "已保存的 Key 和已选模型都不会被清除——" +
                            "如果聊天能正常用，就不用重新导入 Key，" +
                            "手动填写模型名即可"
                    }
                }
                throw IllegalStateException(lastError)
            }

        /** 内置通道状态：configured + 服务端模型名。 */
        suspend fun builtinStatus(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
            try {
                val c = URL("https://flyme-music.pages.dev/api/ai/status")
                    .openConnection() as HttpURLConnection
                c.connectTimeout = 10_000; c.readTimeout = 10_000
                c.setRequestProperty("Origin", "tauri://localhost")
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8 * 1024)
                BufferedInputStream(c.inputStream).use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (out.size() + n > MAX_ERROR_BYTES) break
                        out.write(buf, 0, n)
                    }
                }
                c.disconnect()
                val text = String(out.toByteArray(), Charsets.UTF_8)
                val o = JSONObject(text)
                o.optBoolean("configured") to o.optString("model")
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { false to "" }
        }
    }
}
