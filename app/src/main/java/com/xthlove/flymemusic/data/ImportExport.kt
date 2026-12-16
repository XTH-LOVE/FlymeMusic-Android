package com.xthlove.flymemusic.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 歌单导入导出与整机备份恢复。
 *
 * - 链接导入：网易云 / QQ 音乐歌单分享链接（含分享文案里混排的链接、
 *   163cn.tv / c.y.qq.com 短链跟随重定向解析），拉官方歌单详情后
 *   存为本地自建歌单（曲目带完整音源信息，可直接播放）。
 * - 本地歌单导出 JSON（自有格式，曲目全字段）/ M3U（#EXTINF +
 *   #FLYME: 注释行内嵌曲目 JSON，本 App 导入可无损恢复；其他播放器
 *   读到的是歌名/歌手/时长与参考链接）。
 * - 导入 JSON（自有格式 / 裸曲目数组）/ M3U（内嵌恢复优先；
 *   带 http 直链的条目按网络音频导入；只有歌名歌手的条目由 UI 层
 *   逐首搜索匹配，匹配不到如实计数，不造假曲目）。
 * - 备份：收藏/歌单/历史/设置（主 Store 全量，剔除自有服务器 token）
 *   + 关注歌手/FM 不喜欢（ContentStore，不含 AudD token）打包 JSON；
 *   恢复兼容旧版存储页导出的纯 Store JSON。
 */
object PlaylistIO {

    // ---------- 分享链接解析 ----------

    data class ParsedLink(val source: String, val id: String) // netease / qq

    private val urlRe = Regex("""https?://[^\s"'<>，。；、）】]+""")

    /**
     * 从粘贴文本（可为整段分享文案）里解析歌单链接。
     * 短链先跟随重定向拿到真实地址再抠 id；解析不到返回 null。
     */
    suspend fun parseLink(text: String): ParsedLink? {
        val raw = text.trim()
        if (raw.isBlank()) return null
        // 纯数字 ID：无法区分平台，交给调用方让用户选；这里按网易云试
        val urls = urlRe.findAll(raw).map { it.value.trimEnd('/', '.', ')') }.toList()
        val candidates = if (urls.isNotEmpty()) urls else listOf(raw)
        for (url in candidates) {
            parseDirect(url)?.let { return it }
            // 短链：163cn.tv / c.y.qq.com/base/fcgi-bin/u?__= 等，跟随重定向
            if (url.contains("163cn.tv") || url.contains("c.y.qq.com") ||
                url.contains("y.qq.com") || url.contains("music.163.com")
            ) {
                resolveRedirect(url)?.let { finalUrl -> parseDirect(finalUrl)?.let { return it } }
            }
        }
        return null
    }

    private fun parseDirect(url: String): ParsedLink? {
        val u = url.replace("/#/", "/")
        // 网易云：music.163.com/playlist?id=123、/playlist/123、?id= 在 playlist 路径下
        if (u.contains("music.163.com") || u.contains("163cn")) {
            Regex("""playlist[/?#].*?[?&]id=(\d+)""").find(u)?.let {
                return ParsedLink("netease", it.groupValues[1])
            }
            Regex("""/playlist/(\d+)""").find(u)?.let {
                return ParsedLink("netease", it.groupValues[1])
            }
            Regex("""[?&]id=(\d+)""").find(u)?.let {
                if (u.contains("playlist")) return ParsedLink("netease", it.groupValues[1])
            }
        }
        // QQ：y.qq.com/n/ryqq/playlist/123、disstid=123、/playlist/123.html
        if (u.contains("y.qq.com") || u.contains("c.y.qq.com")) {
            Regex("""disstid=(\d+)""").find(u)?.let { return ParsedLink("qq", it.groupValues[1]) }
            Regex("""/playlist/(\d+)""").find(u)?.let { return ParsedLink("qq", it.groupValues[1]) }
            Regex("""[?&]id=(\d+)""").find(u)?.let {
                if (u.contains("playlist") || u.contains("taoge")) {
                    return ParsedLink("qq", it.groupValues[1])
                }
            }
        }
        return null
    }

    /** 手动跟随重定向（最多 4 跳），返回最终 URL。 */
    private suspend fun resolveRedirect(url: String): String? {
        var current = url
        repeat(4) {
            val (code, location) = try {
                Http.headLocation(current, timeoutMs = 10_000)
            } catch (e: Exception) {
                return null
            }
            if (code in 300..399 && location.isNotBlank()) {
                current = when {
                    location.startsWith("http") -> location
                    location.startsWith("/") -> {
                        val host = Regex("""^(https?://[^/]+)""").find(current)?.groupValues?.get(1)
                            ?: return null
                        host + location
                    }
                    else -> return null
                }
                parseDirect(current)?.let { return current }
            } else {
                return current
            }
        }
        return current
    }

    /** 拉取链接歌单的曲目（官方接口）。返回 歌单名 to 曲目。 */
    suspend fun fetchLinkedPlaylist(link: ParsedLink): Pair<String, List<Track>> =
        when (link.source) {
            "qq" -> {
                val (summary, tracks) = ExtraApi.qqPlaylistDetail(link.id)
                summary.name to tracks
            }
            else -> {
                val detail = NeteaseApi().playlistDetail(link.id)
                detail.summary.name to detail.tracks
            }
        }

    // ---------- 存入本地歌单 ----------

    /**
     * 把一批曲目存为新的自建歌单。走 Store 导出→追加→导入的合并路径，
     * 一次落盘（逐首 addToPlaylist 会反复整表写文件，大歌单很慢）。
     */
    fun addPlaylistToStore(store: Store, name: String, tracks: List<Track>): UserPlaylist {
        val playlist = UserPlaylist(
            id = "u${System.currentTimeMillis()}",
            name = name.ifBlank { "导入的歌单" },
            tracks = tracks.distinctBy { it.key }.toMutableList(),
        )
        try {
            val root = JSONObject(store.exportJson())
            val arr = root.optJSONArray("userPlaylists") ?: JSONArray()
            arr.put(playlist.toJson())
            root.put("userPlaylists", arr)
            if (store.importJson(root.toString())) return playlist
        } catch (e: Exception) { /* 走下面的逐首兜底 */ }
        val created = store.createPlaylist(playlist.name)
        playlist.tracks.forEach { store.addToPlaylist(created.id, it) }
        return created
    }

    // ---------- 歌单 JSON ----------

    fun playlistToJson(name: String, tracks: List<Track>): String = JSONObject().apply {
        put("app", "FlymeMusic")
        put("type", "playlist")
        put("version", 1)
        put("name", name)
        put("exportedAt", System.currentTimeMillis())
        put("tracks", JSONArray(tracks.map { it.toJson() }))
    }.toString(2)

    /** 解析歌单 JSON：自有格式 / {tracks:[...]} / 裸曲目数组。解析不到返回 null。 */
    fun parsePlaylistJson(text: String): Pair<String, List<Track>>? {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return null
        return try {
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                "导入的歌单" to parseTrackArray(arr)
            } else {
                val obj = JSONObject(trimmed)
                val arr = obj.optJSONArray("tracks") ?: return null
                obj.optString("name").ifBlank { "导入的歌单" } to parseTrackArray(arr)
            }
        } catch (e: Exception) {
            null
        }?.takeIf { it.second.isNotEmpty() }
    }

    private fun parseTrackArray(arr: JSONArray): List<Track> =
        (0 until arr.length()).mapNotNull {
            val o = arr.optJSONObject(it) ?: return@mapNotNull null
            val t = Track.fromJson(o)
            if (t.name.isBlank()) null else t
        }

    // ---------- 歌单 M3U ----------

    fun playlistToM3u(name: String, tracks: List<Track>): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#PLAYLIST:$name")
        tracks.forEach { t ->
            val sec = if (t.durationMs > 0) t.durationMs / 1000 else -1
            appendLine("#EXTINF:$sec,${t.artistText} - ${t.name}")
            // 内嵌完整曲目信息，Flyme Music 导入时无损恢复音源/封面/歌词 id
            appendLine("#FLYME:${t.toJson()}")
            appendLine(referenceUrl(t))
        }
    }

    /** M3U 条目的参考链接：本地直链原样；在线曲目给平台歌曲页（仅供其他播放器参考）。 */
    private fun referenceUrl(t: Track): String = when {
        t.localUri.startsWith("http") -> t.localUri
        t.source == "netease" -> "https://music.163.com/song?id=${t.id}"
        t.source == "qq" -> "https://y.qq.com/n/ryqq/songDetail/${t.urlId}"
        else -> t.localUri.ifBlank { "flyme://${t.source}/${t.id}" }
    }

    data class M3uEntry(
        val name: String,
        val artist: String,
        val durationSec: Long,
        val url: String,
        /** 本 App 导出的 M3U 内嵌曲目（有则直接恢复，不用搜索匹配）。 */
        val embedded: Track?,
    )

    /** 解析 M3U：返回 歌单名 to 条目。 */
    fun parseM3u(text: String): Pair<String, List<M3uEntry>> {
        var playlistName = "导入的歌单"
        val entries = mutableListOf<M3uEntry>()
        var pendingName = ""
        var pendingArtist = ""
        var pendingSec = -1L
        var pendingEmbedded: Track? = null
        for (rawLine in text.lines()) {
            val line = rawLine.trim().trimStart('\uFEFF')
            when {
                line.startsWith("#PLAYLIST:") ->
                    playlistName = line.removePrefix("#PLAYLIST:").trim().ifBlank { playlistName }
                line.startsWith("#EXTINF:") -> {
                    val body = line.removePrefix("#EXTINF:")
                    pendingSec = body.substringBefore(',').trim().toLongOrNull() ?: -1
                    val title = body.substringAfter(',', "").trim()
                    // 常见格式「歌手 - 歌名」，也兼容只有歌名
                    val dash = title.indexOf(" - ")
                    if (dash > 0) {
                        pendingArtist = title.substring(0, dash).trim()
                        pendingName = title.substring(dash + 3).trim()
                    } else {
                        pendingArtist = ""
                        pendingName = title
                    }
                }
                line.startsWith("#FLYME:") -> {
                    pendingEmbedded = try {
                        Track.fromJson(JSONObject(line.removePrefix("#FLYME:")))
                    } catch (e: Exception) { null }
                }
                line.isBlank() || line.startsWith("#") -> Unit
                else -> {
                    entries.add(
                        M3uEntry(
                            name = pendingEmbedded?.name ?: pendingName.ifBlank {
                                line.substringAfterLast('/').substringBeforeLast('.')
                            },
                            artist = pendingEmbedded?.artistText ?: pendingArtist,
                            durationSec = pendingSec,
                            url = line,
                            embedded = pendingEmbedded,
                        )
                    )
                    pendingName = ""; pendingArtist = ""; pendingSec = -1; pendingEmbedded = null
                }
            }
        }
        return playlistName to entries.filter { it.name.isNotBlank() }
    }

    // ---------- 整机备份 ----------

    /**
     * 打包备份 JSON：收藏/歌单/历史/设置 + 关注/FM 不喜欢。
     * 出于安全剔除自有服务器 token 与 AudD token，恢复时保留本机现有的。
     */
    fun buildBackup(store: Store, content: ContentStore): String {
        val storeRoot = JSONObject(store.exportJson())
        storeRoot.optJSONObject("settings")?.remove("goMusicToken")
        return JSONObject().apply {
            put("app", "FlymeMusic")
            put("type", "backup")
            put("version", 1)
            put("exportedAt", System.currentTimeMillis())
            put("store", storeRoot)
            put("content", content.exportJson())
        }.toString(2)
    }

    /**
     * 恢复备份，返回给用户看的结果说明。兼容旧版纯 Store JSON。
     * 失败抛 IllegalStateException 写明原因。
     */
    fun restoreBackup(store: Store, content: ContentStore, text: String): String {
        val obj = try {
            JSONObject(text.trim())
        } catch (e: Exception) {
            throw IllegalStateException("备份文件不是有效的 JSON")
        }
        val storePart: JSONObject
        val contentPart: JSONObject?
        if (obj.optString("type") == "backup" && obj.has("store")) {
            storePart = obj.optJSONObject("store")
                ?: throw IllegalStateException("备份文件缺少数据部分")
            contentPart = obj.optJSONObject("content")
        } else if (obj.has("favorites") || obj.has("userPlaylists") || obj.has("settings")) {
            // 旧版存储页导出的纯 Store JSON
            storePart = obj
            contentPart = null
        } else {
            throw IllegalStateException("这不是 Flyme Music 的备份文件")
        }
        // 备份里没有 token 时保留本机现有的，别把已配置的服务器令牌清掉
        val settings = storePart.optJSONObject("settings") ?: JSONObject().also {
            storePart.put("settings", it)
        }
        if (settings.optString("goMusicToken").isBlank() && store.goMusicToken.isNotBlank()) {
            settings.put("goMusicToken", store.goMusicToken)
        }
        if (!store.importJson(storePart.toString())) {
            throw IllegalStateException("备份数据损坏，恢复失败")
        }
        contentPart?.let { content.importJson(it) }
        val favCount = store.favorites.value.size
        val playlistCount = store.userPlaylists.value.size
        val followCount = content.follows.value.size
        return "备份已恢复：收藏 $favCount 首、自建歌单 $playlistCount 个、关注歌手 $followCount 位"
    }
}
