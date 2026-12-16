package com.xthlove.flymemusic.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 创意组 A（16–20）的本地存储，独立 JSON 文件，
 * 不动主 Store 结构（与 ContentStore 同一套路）。
 * 目前只存歌词手账收藏句；天气城市/双人音量等简单偏好
 * 走 Store 的通用 get/put，不在此重复。
 */
data class JournalEntry(
    val id: String,
    val line: String,
    val translation: String = "",
    val trackName: String,
    val artist: String,
    val coverUrl: String = "",
    /** 收藏时歌词行的时间点，点条目可跳回原曲该句（需队列里有这首歌）。 */
    val timeMs: Long = 0,
    val trackKey: String = "",
    val note: String = "",
    /** 手账纸面样式 id（见 LyricJournalPage 的 JOURNAL_STYLES）。 */
    val styleId: String = "paper",
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("line", line); put("translation", translation)
        put("trackName", trackName); put("artist", artist)
        put("coverUrl", coverUrl); put("timeMs", timeMs)
        put("trackKey", trackKey); put("note", note)
        put("styleId", styleId); put("createdAt", createdAt)
    }
    companion object {
        fun fromJson(o: JSONObject) = JournalEntry(
            id = o.optString("id"), line = o.optString("line"),
            translation = o.optString("translation"),
            trackName = o.optString("trackName"), artist = o.optString("artist"),
            coverUrl = o.optString("coverUrl"), timeMs = o.optLong("timeMs"),
            trackKey = o.optString("trackKey"), note = o.optString("note"),
            styleId = o.optString("styleId", "paper"),
            createdAt = o.optLong("createdAt"),
        )
    }
}

class CreativeAStore private constructor(context: Context) {
    private val file = File(context.filesDir, "flyme-creative-a.json")
    private var root: JSONObject = try {
        if (file.exists()) JSONObject(file.readText()) else JSONObject()
    } catch (_: Exception) { JSONObject() }

    @Synchronized
    private fun save() {
        try { file.writeText(root.toString()) } catch (_: Exception) { /* 写失败忽略 */ }
    }

    private val _journal = MutableStateFlow(loadJournal())
    val journal: StateFlow<List<JournalEntry>> = _journal

    private fun loadJournal(): List<JournalEntry> {
        val arr = root.optJSONArray("journal") ?: return emptyList()
        return (0 until arr.length()).map { JournalEntry.fromJson(arr.getJSONObject(it)) }
            .filter { it.line.isNotBlank() }
            .sortedByDescending { it.createdAt }
    }

    private fun saveJournal() {
        root.put("journal", JSONArray(_journal.value.map { it.toJson() })); save()
    }

    /** 同一首歌同一句不重复收藏；返回是否真的新增。 */
    fun addJournal(entry: JournalEntry): Boolean {
        if (_journal.value.any { it.trackKey == entry.trackKey && it.line == entry.line }) {
            return false
        }
        _journal.value = listOf(entry) + _journal.value
        saveJournal()
        return true
    }

    fun removeJournal(id: String) {
        _journal.value = _journal.value.filter { it.id != id }
        saveJournal()
    }

    fun updateJournal(entry: JournalEntry) {
        _journal.value = _journal.value.map { if (it.id == entry.id) entry else it }
        saveJournal()
    }

    fun isCollected(trackKey: String, line: String): Boolean =
        _journal.value.any { it.trackKey == trackKey && it.line == line }

    companion object {
        @Volatile private var instance: CreativeAStore? = null
        fun get(context: Context): CreativeAStore =
            instance ?: synchronized(this) {
                instance ?: CreativeAStore(context.applicationContext).also { instance = it }
            }
    }
}
