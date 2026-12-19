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

/** SAF 导入的文件夹（tree Uri 持久授权，重启后可重扫）。 */
data class LocalFolder(
    val uri: String,
    val name: String,
    val addedAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("uri", uri); put("name", name); put("addedAt", addedAt)
    }
    companion object {
        fun fromJson(o: JSONObject) = LocalFolder(
            o.optString("uri"), o.optString("name"), o.optLong("addedAt"),
        )
    }
}

/**
 * 智能歌单规则（0.3.0 D 批）：不存歌曲本体，每次打开按规则从
 * 收藏/最近/自建歌单/已下载/本地导入的真实曲库里现筛，
 * 曲库变了结果自动变。sort: recent/name/artist/duration/longest。
 */
data class SmartPlaylistRule(
    val id: String,
    val name: String,
    /** 歌名/专辑包含（空 = 不限）。 */
    val keyword: String = "",
    /** 歌手包含（空 = 不限）。 */
    val artist: String = "",
    /** 音源 key，any = 全部。 */
    val source: String = "any",
    val onlyFavorites: Boolean = false,
    val onlyDownloaded: Boolean = false,
    val onlyLocal: Boolean = false,
    val minDurationMin: Int = 0,
    val maxDurationMin: Int = 0,
    val sort: String = "recent",
    val limit: Int = 100,
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("keyword", keyword)
        put("artist", artist); put("source", source)
        put("onlyFavorites", onlyFavorites)
        put("onlyDownloaded", onlyDownloaded); put("onlyLocal", onlyLocal)
        put("minDurationMin", minDurationMin)
        put("maxDurationMin", maxDurationMin)
        put("sort", sort); put("limit", limit); put("createdAt", createdAt)
    }
    companion object {
        fun fromJson(o: JSONObject) = SmartPlaylistRule(
            id = o.optString("id"), name = o.optString("name"),
            keyword = o.optString("keyword"), artist = o.optString("artist"),
            source = o.optString("source", "any").ifBlank { "any" },
            onlyFavorites = o.optBoolean("onlyFavorites"),
            onlyDownloaded = o.optBoolean("onlyDownloaded"),
            onlyLocal = o.optBoolean("onlyLocal"),
            minDurationMin = o.optInt("minDurationMin"),
            maxDurationMin = o.optInt("maxDurationMin"),
            sort = o.optString("sort", "recent").ifBlank { "recent" },
            limit = o.optInt("limit", 100).coerceIn(1, 500),
            createdAt = o.optLong("createdAt"),
        )
    }
}

/**
 * 按规则筛曲库（纯函数，UI 传入真实池子）：
 * [pool] 顺序即 recent 口径（调用方把最近/收藏排前面）；
 * [favoriteKeys]/[downloadedKeys] 为真实集合，不猜。
 */
fun evaluateSmartPlaylist(
    rule: SmartPlaylistRule,
    pool: List<Track>,
    favoriteKeys: Set<String>,
    downloadedKeys: Set<String>,
): List<Track> {
    val kw = rule.keyword.trim().lowercase()
    val ar = rule.artist.trim().lowercase()
    val filtered = TrackIdentity.distinctSameSong(pool).filter { t ->
        (kw.isBlank() || t.name.lowercase().contains(kw) ||
            t.album.lowercase().contains(kw)) &&
            (ar.isBlank() || t.artists.any { it.lowercase().contains(ar) }) &&
            (rule.source == "any" || t.source == rule.source) &&
            (!rule.onlyFavorites ||
                TrackIdentity.identityKey(t) in favoriteKeys) &&
            (!rule.onlyDownloaded ||
                TrackIdentity.identityKey(t) in downloadedKeys) &&
            (!rule.onlyLocal || t.source == "local") &&
            (rule.minDurationMin <= 0 ||
                t.durationMs >= rule.minDurationMin * 60_000L) &&
            (rule.maxDurationMin <= 0 ||
                (t.durationMs in 1..rule.maxDurationMin * 60_000L))
    }
    val sorted = when (rule.sort) {
        "name" -> filtered.sortedBy { it.name.lowercase() }
        "artist" -> filtered.sortedWith(
            compareBy({ it.artistText.lowercase() }, { it.name.lowercase() }))
        "duration" -> filtered.sortedBy { it.durationMs }
        "longest" -> filtered.sortedByDescending { it.durationMs }
        else -> filtered // recent：保持池子顺序
    }
    return sorted.take(rule.limit.coerceIn(1, 500))
}

/**
 * 发现与内容功能的本地存储（独立 JSON 文件，不动主 Store 结构）：
 * 关注歌手 / FM 不喜欢 / 搜索历史单删墓碑 / 听歌识曲 AudD token /
 * 最近使用功能 / SAF 本地导入与文件夹 / 智能歌单 / 歌单排序偏好。
 *
 * 搜索历史本体在 Store 里（只有整表清空），单删用墓碑实现：
 * 显示时过滤墓碑词，重新搜索该词时自动撤销墓碑，清空历史时墓碑一并清掉。
 */
class ContentStore private constructor(context: Context) {
    private val file = File(context.filesDir, "flyme-content.json")
    private var root: JSONObject = AtomicJsonFile.readJsonObject(file)

    @Synchronized
    private fun save() {
        AtomicJsonFile.writeText(file, root.toString())
    }

    // ---------- 关注歌手 ----------
    private val _follows = MutableStateFlow(loadFollows())
    val follows: StateFlow<List<FollowedArtist>> = _follows
    private fun loadFollows(): List<FollowedArtist> {
        val arr = root.optJSONArray("follows") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { runCatching { FollowedArtist.fromJson(it) }.getOrNull() }
        }.filter { it.id.isNotBlank() }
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

    // ---------- 最近使用功能（功能搜索/入口重组） ----------
    private val _recentFeatures = MutableStateFlow(
        root.optJSONArray("recentFeatures").toStringList())
    val recentFeatures: StateFlow<List<String>> = _recentFeatures
    fun recordFeatureUse(featureId: String) {
        if (featureId.isBlank()) return
        val next = (listOf(featureId) +
            _recentFeatures.value.filter { it != featureId }).take(12)
        if (next == _recentFeatures.value) return
        _recentFeatures.value = next
        root.put("recentFeatures", JSONArray(next)); save()
    }
    fun clearRecentFeatures() {
        _recentFeatures.value = emptyList()
        root.put("recentFeatures", JSONArray()); save()
    }

    // ---------- 本地导入（文件复制到私有目录存 file://；
    // 文件夹持久授权引用或复制兜底，重启仍在） ----------
    private val _localImports = MutableStateFlow(loadLocalImports())
    val localImports: StateFlow<List<Track>> = _localImports
    private fun loadLocalImports(): List<Track> {
        val arr = root.optJSONArray("localImports") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                runCatching { Track.fromJson(it) }.getOrNull()
            }
        }.filter { it.localUri.isNotBlank() }
    }
    private fun saveLocalImports() {
        root.put("localImports", JSONArray(_localImports.value.map { it.toJson() }))
        save()
    }
    /** 合并导入（按 localUri 去重，新导入排前面）。返回实际新增数。 */
    fun addLocalImports(tracks: List<Track>): Int {
        val known = _localImports.value.map { it.localUri }.toSet()
        val fresh = tracks.filter {
            it.localUri.isNotBlank() && it.localUri !in known
        }.distinctBy { it.localUri }
        if (fresh.isEmpty()) return 0
        _localImports.value = (fresh + _localImports.value).take(3000)
        saveLocalImports()
        return fresh.size
    }
    fun removeLocalImport(localUri: String) {
        _localImports.value = _localImports.value.filter { it.localUri != localUri }
        saveLocalImports()
    }
    fun clearLocalImports() {
        _localImports.value = emptyList(); saveLocalImports()
    }

    private val _localFolders = MutableStateFlow(loadLocalFolders())
    val localFolders: StateFlow<List<LocalFolder>> = _localFolders
    private fun loadLocalFolders(): List<LocalFolder> {
        val arr = root.optJSONArray("localFolders") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                runCatching { LocalFolder.fromJson(it) }.getOrNull()
            }
        }.filter { it.uri.isNotBlank() }
    }
    private fun saveLocalFolders() {
        root.put("localFolders", JSONArray(_localFolders.value.map { it.toJson() }))
        save()
    }
    fun addLocalFolder(folder: LocalFolder) {
        if (_localFolders.value.any { it.uri == folder.uri }) return
        _localFolders.value = listOf(folder) + _localFolders.value
        saveLocalFolders()
    }
    fun removeLocalFolder(uri: String) {
        _localFolders.value = _localFolders.value.filter { it.uri != uri }
        saveLocalFolders()
    }

    // ---------- 内嵌歌词探测标记（本地页徽标，避免每次重解析文件） ----------
    private val _embeddedLyricMarks = MutableStateFlow(loadLyricMarks())
    /** trackKey -> 是否有内嵌歌词（只记探测过的）。 */
    val embeddedLyricMarks: StateFlow<Map<String, Boolean>> = _embeddedLyricMarks
    private fun loadLyricMarks(): Map<String, Boolean> {
        val o = root.optJSONObject("embeddedLyricMarks") ?: return emptyMap()
        val out = mutableMapOf<String, Boolean>()
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = o.optBoolean(k)
        }
        return out
    }
    fun markEmbeddedLyric(trackKey: String, hasLyric: Boolean) {
        if (_embeddedLyricMarks.value[trackKey] == hasLyric) return
        val next = (_embeddedLyricMarks.value + (trackKey to hasLyric))
            .entries.toList().takeLast(1000).associate { it.key to it.value }
        _embeddedLyricMarks.value = next
        root.put("embeddedLyricMarks", JSONObject(next)); save()
    }

    // ---------- 智能歌单 ----------
    private val _smartPlaylists = MutableStateFlow(loadSmartPlaylists())
    val smartPlaylists: StateFlow<List<SmartPlaylistRule>> = _smartPlaylists
    private fun loadSmartPlaylists(): List<SmartPlaylistRule> {
        val arr = root.optJSONArray("smartPlaylists") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                runCatching { SmartPlaylistRule.fromJson(it) }.getOrNull()
            }
        }.filter { it.id.isNotBlank() && it.name.isNotBlank() }
    }
    private fun saveSmartPlaylists() {
        root.put(
            "smartPlaylists",
            JSONArray(_smartPlaylists.value.map { it.toJson() }),
        )
        save()
    }
    fun upsertSmartPlaylist(rule: SmartPlaylistRule) {
        val cur = _smartPlaylists.value
        _smartPlaylists.value =
            if (cur.any { it.id == rule.id }) {
                cur.map { if (it.id == rule.id) rule else it }
            } else {
                listOf(rule) + cur
            }
        saveSmartPlaylists()
    }
    fun deleteSmartPlaylist(id: String) {
        _smartPlaylists.value = _smartPlaylists.value.filter { it.id != id }
        saveSmartPlaylists()
    }

    // ---------- 自建歌单排序偏好（歌单管理页记住每张歌单的排序） ----------
    private val _playlistSortVersion = MutableStateFlow(0)
    val playlistSortVersion: StateFlow<Int> = _playlistSortVersion
    fun playlistSort(playlistId: String): String =
        root.optJSONObject("playlistSorts")?.optString(playlistId)
            ?.ifBlank { "manual" } ?: "manual"
    fun setPlaylistSort(playlistId: String, sort: String) {
        val o = root.optJSONObject("playlistSorts") ?: JSONObject()
        o.put(playlistId, sort)
        root.put("playlistSorts", o); save()
        _playlistSortVersion.value += 1
    }

    // ---------- 备份导出/导入（不含 AudD token / 本地导入 Uri） ----------
    fun exportJson(): JSONObject = JSONObject().apply {
        put("follows", JSONArray(_follows.value.map { it.toJson() }))
        put("fmDisliked", JSONArray(_fmDisliked.value.toList()))
        put("deletedSearchHistory", JSONArray(_deletedHistory.value.toList()))
        put("recentFeatures", JSONArray(_recentFeatures.value))
        put("smartPlaylists", JSONArray(_smartPlaylists.value.map { it.toJson() }))
        // localImports/localFolders 是本机 SAF Uri，换机无意义，不进备份
    }

    fun importJson(obj: JSONObject) {
        // 只替换备份里确实存在且类型正确的键；缺键保留本机数据，不整表清空。
        // AudD token 不在导出范围内，导入也绝不接受外部文件写入 token。
        listOf(
            "follows", "fmDisliked", "deletedSearchHistory",
            "recentFeatures", "smartPlaylists",
        ).forEach { key ->
            obj.optJSONArray(key)?.let { root.put(key, it) }
        }
        save()
        _follows.value = loadFollows()
        _fmDisliked.value = root.optJSONArray("fmDisliked").toStringList().toSet()
        _deletedHistory.value = root.optJSONArray("deletedSearchHistory").toStringList().toSet()
        _recentFeatures.value = root.optJSONArray("recentFeatures").toStringList()
        _smartPlaylists.value = loadSmartPlaylists()
    }

    companion object {
        @Volatile private var instance: ContentStore? = null
        fun get(context: Context): ContentStore =
            instance ?: synchronized(this) {
                instance ?: ContentStore(context.applicationContext).also { instance = it }
            }
    }
}
