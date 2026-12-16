package com.xthlove.flymemusic.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 关注的歌手（本地关注，更新检查基线存在这里）。 */
data class FollowedArtist(
    val id: String,
    val name: String,
    val coverUrl: String = "",
    val followedAt: Long = System.currentTimeMillis(),
    /** 关注/上次确认时的专辑数与歌曲数，检查时与官方数据比对。 */
    val albumSize: Int = 0,
    val musicSize: Int = 0,
    val latestAlbumId: String = "",
    val latestAlbumName: String = "",
    val lastCheckedAt: Long = 0,
    /** 检查发现有新专辑/新歌时为 true，用户点开歌手页或「知道了」后清掉。 */
    val hasUpdate: Boolean = false,
    val updateNote: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("coverUrl", coverUrl)
        put("followedAt", followedAt); put("albumSize", albumSize)
        put("musicSize", musicSize); put("latestAlbumId", latestAlbumId)
        put("latestAlbumName", latestAlbumName); put("lastCheckedAt", lastCheckedAt)
        put("hasUpdate", hasUpdate); put("updateNote", updateNote)
    }
    companion object {
        fun fromJson(o: JSONObject) = FollowedArtist(
            id = o.optString("id"), name = o.optString("name"),
            coverUrl = o.optString("coverUrl"), followedAt = o.optLong("followedAt"),
            albumSize = o.optInt("albumSize"), musicSize = o.optInt("musicSize"),
            latestAlbumId = o.optString("latestAlbumId"),
            latestAlbumName = o.optString("latestAlbumName"),
            lastCheckedAt = o.optLong("lastCheckedAt"),
            hasUpdate = o.optBoolean("hasUpdate"), updateNote = o.optString("updateNote"),
        )
    }
}

/**
 * 发现与内容功能的本地存储（独立 JSON 文件，不动主 Store 结构）：
 * 关注歌手 / FM 不喜欢 / 搜索历史单删墓碑 / 听歌识曲 AudD token。
 *
 * 搜索历史本体在 Store 里（只有整表清空），单删用墓碑实现：
 * 显示时过滤墓碑词，重新搜索该词时自动撤销墓碑，清空历史时墓碑一并清掉。
 */
class ContentStore private constructor(context: Context) {
    private val file = File(context.filesDir, "flyme-content.json")
    private var root: JSONObject = try {
        if (file.exists()) JSONObject(file.readText()) else JSONObject()
    } catch (e: Exception) { JSONObject() }

    @Synchronized
    private fun save() {
        try { file.writeText(root.toString()) } catch (e: Exception) { /* 忽略写失败 */ }
    }

    // ---------- 关注歌手 ----------
    private val _follows = MutableStateFlow(loadFollows())
    val follows: StateFlow<List<FollowedArtist>> = _follows
    private fun loadFollows(): List<FollowedArtist> {
        val arr = root.optJSONArray("follows") ?: return emptyList()
        return (0 until arr.length()).map { FollowedArtist.fromJson(arr.getJSONObject(it)) }
            .filter { it.id.isNotBlank() }
    }
    private fun saveFollows() {
        root.put("follows", JSONArray(_follows.value.map { it.toJson() })); save()
    }
    fun isFollowing(artistId: String) = _follows.value.any { it.id == artistId }
    fun follow(artist: FollowedArtist) {
        if (isFollowing(artist.id)) return
        _follows.value = listOf(artist) + _follows.value; saveFollows()
    }
    fun unfollow(artistId: String) {
        _follows.value = _follows.value.filter { it.id != artistId }; saveFollows()
    }
    fun updateFollow(artist: FollowedArtist) {
        _follows.value = _follows.value.map { if (it.id == artist.id) artist else it }
        saveFollows()
    }
    /** 用户已看到更新：清提醒标记，并把基线推进到当前数据。 */
    fun markUpdateSeen(artistId: String) {
        val cur = _follows.value.firstOrNull { it.id == artistId } ?: return
        updateFollow(cur.copy(hasUpdate = false, updateNote = ""))
    }

    // ---------- 私人 FM 不喜欢 ----------
    private val _fmDisliked = MutableStateFlow(
        root.optJSONArray("fmDisliked").toStringList().toSet())
    val fmDisliked: StateFlow<Set<String>> = _fmDisliked
    fun dislikeFm(trackKey: String) {
        if (trackKey in _fmDisliked.value) return
        val next = (_fmDisliked.value + trackKey).toList().takeLast(500).toSet()
        _fmDisliked.value = next
        root.put("fmDisliked", JSONArray(next.toList())); save()
    }
    fun clearFmDisliked() {
        _fmDisliked.value = emptySet()
        root.put("fmDisliked", JSONArray()); save()
    }

    // ---------- 搜索历史单删墓碑 ----------
    private val _deletedHistory = MutableStateFlow(
        root.optJSONArray("deletedSearchHistory").toStringList().toSet())
    val deletedHistory: StateFlow<Set<String>> = _deletedHistory
    private fun saveDeletedHistory() {
        root.put("deletedSearchHistory", JSONArray(_deletedHistory.value.toList())); save()
    }
    fun deleteSearchHistoryWord(word: String) {
        _deletedHistory.value = _deletedHistory.value + word; saveDeletedHistory()
    }
    /** 重新搜索该词：撤销墓碑，让它重新出现在历史里。 */
    fun undeleteSearchHistoryWord(word: String) {
        if (word !in _deletedHistory.value) return
        _deletedHistory.value = _deletedHistory.value - word; saveDeletedHistory()
    }
    fun clearDeletedHistory() {
        _deletedHistory.value = emptySet(); saveDeletedHistory()
    }

    // ---------- 听歌识曲 AudD token（用户自备，本地保存） ----------
    private val _auddToken = MutableStateFlow(root.optString("auddToken"))
    val auddToken: StateFlow<String> = _auddToken
    fun setAuddToken(token: String) {
        _auddToken.value = token.trim()
        root.put("auddToken", _auddToken.value); save()
    }

    // ---------- 备份导出/导入（不含 AudD token） ----------
    fun exportJson(): JSONObject = JSONObject().apply {
        put("follows", JSONArray(_follows.value.map { it.toJson() }))
        put("fmDisliked", JSONArray(_fmDisliked.value.toList()))
        put("deletedSearchHistory", JSONArray(_deletedHistory.value.toList()))
    }

    fun importJson(obj: JSONObject) {
        root.put("follows", obj.optJSONArray("follows") ?: JSONArray())
        root.put("fmDisliked", obj.optJSONArray("fmDisliked") ?: JSONArray())
        root.put("deletedSearchHistory", obj.optJSONArray("deletedSearchHistory") ?: JSONArray())
        save()
        _follows.value = loadFollows()
        _fmDisliked.value = root.optJSONArray("fmDisliked").toStringList().toSet()
        _deletedHistory.value = root.optJSONArray("deletedSearchHistory").toStringList().toSet()
    }

    companion object {
        @Volatile private var instance: ContentStore? = null
        fun get(context: Context): ContentStore =
            instance ?: synchronized(this) {
                instance ?: ContentStore(context.applicationContext).also { instance = it }
            }
    }
}
