package com.xthlove.flymemusic.ai

import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.Stats
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * AI 长期偏好记忆（跨对话沉淀，全部存本地 Store，不上传）：
 * - 来源：对话中明确表达的偏好（chat）、收藏（favorite）、播放历史（history）、
 *   推荐反馈（feedback）、用户手动添加（manual）。
 * - 每条是一句人话，AI 页可查看/删除/清空/手动添加；发送时注入 system prompt。
 * - 提炼是确定性规则（不调模型）：显式偏好句式 + 收藏/历史聚合阈值，避免编造。
 */
data class AiMemoryEntry(
    val id: String,
    val text: String,
    val source: String, // chat / favorite / history / feedback / manual
    val createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = System.currentTimeMillis(),
    var hits: Int = 1,
) {
    val sourceLabel: String
        get() = when (source) {
            "chat" -> "对话"
            "favorite" -> "收藏"
            "history" -> "听歌历史"
            "feedback" -> "推荐反馈"
            else -> "手动添加"
        }

    fun toJson() = JSONObject().apply {
        put("id", id); put("text", text); put("source", source)
        put("createdAt", createdAt); put("updatedAt", updatedAt); put("hits", hits)
    }

    companion object {
        fun fromJson(o: JSONObject) = AiMemoryEntry(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            text = o.optString("text"),
            source = o.optString("source", "manual"),
            createdAt = o.optLong("createdAt"),
            updatedAt = o.optLong("updatedAt"),
            hits = o.optInt("hits", 1),
        )
    }
}

class AiMemoryStore(private val store: Store) {
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<AiMemoryEntry>> = _entries

    var enabled: Boolean
        get() = store.getBoolean("aiMemoryEnabled", true)
        set(v) = store.putBoolean("aiMemoryEnabled", v)

    private fun load(): List<AiMemoryEntry> {
        val raw = store.getString("aiMemoryV1", "")
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { AiMemoryEntry.fromJson(arr.getJSONObject(it)) }
                .filter { it.text.isNotBlank() }
                .sortedByDescending { it.updatedAt }
        } catch (e: Exception) { emptyList() }
    }

    private fun persist() {
        store.putString(
            "aiMemoryV1",
            JSONArray(_entries.value.take(MAX_ENTRIES).map { it.toJson() }).toString(),
        )
    }

    /**
     * 添加一条记忆：与已有条目高度相似（互相包含）时合并计数，不重复堆条目。
     * 返回 true 表示新增，false 表示合并到已有/被忽略。
     */
    fun add(text: String, source: String): Boolean {
        val cleaned = text.trim().trim('。', '，', ',', '；', ';', ' ')
        if (cleaned.length < 4 || cleaned.length > 80) return false
        val list = _entries.value.toMutableList()
        val existing = list.firstOrNull { e ->
            val a = normalize(e.text); val b = normalize(cleaned)
            a == b || (a.length >= 6 && b.contains(a)) || (b.length >= 6 && a.contains(b))
        }
        if (existing != null) {
            existing.hits += 1
            existing.updatedAt = System.currentTimeMillis()
            _entries.value = list.sortedByDescending { it.updatedAt }
            persist()
            return false
        }
        list.add(0, AiMemoryEntry(UUID.randomUUID().toString(), cleaned, source))
        _entries.value = list.take(MAX_ENTRIES)
        persist()
        return true
    }

    fun delete(id: String) {
        _entries.value = _entries.value.filter { it.id != id }
        persist()
    }

    fun clear() {
        _entries.value = emptyList()
        persist()
    }

    /** 注入 system prompt 的记忆块；关闭或为空时返回空串。 */
    fun promptBlock(): String {
        if (!enabled || _entries.value.isEmpty()) return ""
        val lines = _entries.value.take(24).joinToString("\n") { "- ${it.text}" }
        return "长期记忆（用户偏好，跨对话沉淀；与本轮表达冲突时以本轮为准，不要逐条复述）：\n$lines"
    }

    private fun normalize(s: String): String =
        s.lowercase().replace(Regex("[\\s，。,.；;：:！!？?《》「」\"']"), "")

    companion object { const val MAX_ENTRIES = 60 }
}

/** 从用户一句话里提取显式偏好（保守句式，宁缺毋滥）。 */
object AiMemoryExtractor {
    private val patterns = listOf(
        // 记住：xxx / 记一下 xxx
        Regex("""(?:请)?记住[：:，,]?\s*(.+)"""),
        Regex("""(?:我)?(?:很|特别|最|超)?喜欢听?\s*(.+)"""),
        Regex("""(?:我)?(?:不喜欢|讨厌|受不了|别推荐|不要推荐|少推荐)\s*(.+)"""),
        Regex("""以后(?:都)?\s*(.+)"""),
        Regex("""(?:睡前|开车|跑步|运动|学习|工作|通勤|洗澡|做饭)(?:时|的时候)?(?:我)?(?:喜欢|爱|想)听?\s*(.+)"""),
    )

    fun fromUserText(raw: String): List<String> {
        val text = raw.trim()
        if (text.length < 5 || text.length > 120) return emptyList()
        // 疑问句/指令找歌不算偏好陈述
        if (text.contains("？") || text.contains("?")) return emptyList()
        val out = mutableListOf<String>()
        for ((index, regex) in patterns.withIndex()) {
            val match = regex.find(text) ?: continue
            val body = match.groupValues[1].trim()
                .trim('。', '，', ',', '；', ';', '吧', '哦', '啊')
            if (body.length < 2 || body.length > 40) continue
            // 过滤把整句指令误当偏好的情况
            if (body.contains("歌单") && index != 0) continue
            val entry = when (index) {
                0 -> body
                1 -> "喜欢$body"
                2 -> "不喜欢$body"
                3 -> "以后$body"
                else -> text.trim('。')
            }
            if (entry.length in 4..60) out.add(entry)
            break // 一句话只沉淀一条，避免噪声
        }
        return out
    }

    /**
     * 从收藏/历史聚合提炼（阈值触发，无数据不编造）：
     * 收藏歌手 ≥2 首、常听歌手 ≥8 次、单曲回放 ≥6 次。
     */
    fun fromLibrary(
        favorites: List<Track>,
        events: List<PlayEvent>,
    ): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        favorites.groupBy { it.artistText }
            .filter { (artist, tracks) -> artist.isNotBlank() && tracks.size >= 2 }
            .entries.sortedByDescending { it.value.size }.take(3)
            .forEach { (artist, tracks) ->
                out.add("收藏了 ${tracks.size} 首 $artist 的歌，偏爱这位歌手" to "favorite")
            }
        Stats.topArtists(events, 3)
            .filter { it.second >= 8 }
            .forEach { (artist, count) ->
                out.add("常听 $artist（已播放 $count 次）" to "history")
            }
        Stats.topSongs(events, 3)
            .filter { it.second >= 6 }
            .forEach { (event, count) ->
                out.add("反复回放《${event.name}》— ${event.artist}（$count 次）" to "history")
            }
        return out
    }
}
