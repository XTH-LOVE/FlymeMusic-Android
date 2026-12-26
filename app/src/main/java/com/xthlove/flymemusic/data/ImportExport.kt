package com.xthlove.flymemusic.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64

/**
 * 歌单导入导出与整机备份恢复。
 *
 * - 链接导入：网易云 / QQ / 酷狗 / 酷我歌单分享链接（含分享文案里
 *   混排的链接、163cn.tv / c.y.qq.com 短链跟随重定向解析），或选平台
 *   后输纯歌单 ID；拉平台公开歌单详情后存为本地自建歌单。
 *   咪咕/汽水等无公开歌单接口的平台不在此列，可用 CSV/M3U 中转。
 * - 本地歌单导出 JSON（自有格式，曲目全字段）/ M3U（#EXTINF +
 *   #FLYME: 注释行内嵌曲目 JSON，本 App 导入可无损恢复）/ CSV
 *   （歌名歌手专辑+平台 id，表格软件可读）。
 * - 导入 JSON / M3U / CSV（内嵌/平台 id 恢复优先；带 http 直链的
 *   条目按网络音频导入；只有歌名歌手的条目由 UI 层逐首搜索匹配，
 *   匹配不到进 [MatchReport] 未匹配清单，不造假曲目）。
 * - 备份：收藏/歌单/历史/设置（主 Store 全量，剔除自有服务器 token）
 *   + 关注歌手/FM 不喜欢（ContentStore，不含 AudD token）
 *   + 创意数据（歌词手帐/盲盒·足迹·副歌·音量记忆/心情日记·猜歌·专注·
 *   歌单封面元数据，三个独立 JSON 文件按顶层键白名单打包）
 *   + 生成的歌单封面 PNG（Base64 内嵌，带体积上限）打包 JSON（v2）；
 *   恢复兼容 v1 备份与旧版存储页导出的纯 Store JSON。
 *   下载的音频文件本体不进备份（体积过大，换机后重新下载）。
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
                url.contains("y.qq.com") || url.contains("music.163.com") ||
                url.contains("kugou.com") || url.contains("kuwo.cn")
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
        // 酷狗：kugou.com/yy/special/single/123.html、m.kugou.com/plist/list/123、
        // kugou.com/songlist/123（新版分享）、specialid=123
        if (u.contains("kugou.com")) {
            Regex("""special/single/(\d+)""").find(u)?.let {
                return ParsedLink("kugou", it.groupValues[1])
            }
            Regex("""plist/list/(\d+)""").find(u)?.let {
                return ParsedLink("kugou", it.groupValues[1])
            }
            Regex("""songlist/(\d+)""").find(u)?.let {
                return ParsedLink("kugou", it.groupValues[1])
            }
            Regex("""specialid=(\d+)""").find(u)?.let {
                return ParsedLink("kugou", it.groupValues[1])
            }
        }
        // 酷我：kuwo.cn/playlist_detail/123、kuwo.cn/playlist/123、pid=123
        if (u.contains("kuwo.cn")) {
            Regex("""playlist_detail/(\d+)""").find(u)?.let {
                return ParsedLink("kuwo", it.groupValues[1])
            }
            Regex("""playlist/(\d+)""").find(u)?.let {
                return ParsedLink("kuwo", it.groupValues[1])
            }
            Regex("""[?&]pid=(\d+)""").find(u)?.let {
                return ParsedLink("kuwo", it.groupValues[1])
            }
        }
        return null
    }

    /** 纯 ID 直达：平台由用户在 UI 选（纯数字无法区分平台，不猜）。 */
    fun linkFromId(source: String, id: String): ParsedLink? {
        val clean = id.trim()
        if (clean.isEmpty() || !clean.all { it.isDigit() }) return null
        if (source !in setOf("netease", "qq", "kugou", "kuwo")) return null
        return ParsedLink(source, clean)
    }

    val LINK_SOURCES = listOf(
        "netease" to "网易云", "qq" to "QQ", "kugou" to "酷狗", "kuwo" to "酷我",
    )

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

    /** 拉取链接歌单的曲目（各平台公开接口）。返回 歌单名 to 曲目。 */
    suspend fun fetchLinkedPlaylist(link: ParsedLink): Pair<String, List<Track>> =
        when (link.source) {
            "qq" -> {
                val (summary, tracks) = ExtraApi.qqPlaylistDetail(link.id)
                summary.name to tracks
            }
            "kugou" -> fetchKugouPlaylist(link.id)
            "kuwo" -> fetchKuwoPlaylist(link.id)
            else -> {
                val detail = NeteaseApi().playlistDetail(link.id)
                detail.summary.name to detail.tracks
            }
        }

    /**
     * 酷狗歌单：mobilecdn 公开接口按 specialid 拉曲目（分页 300/页，
     * 最多 5 页）。曲目以 hash 为 id（与本地 Go 服务酷狗音源口径一致），
     * filename 为「歌手 - 歌名」。接口无歌单名时用「酷狗歌单 id」，
     * 不编造。私密/已删歌单返回空，UI 如实报错。
     */
    private suspend fun fetchKugouPlaylist(id: String): Pair<String, List<Track>> {
        val tracks = mutableListOf<Track>()
        var name = ""
        for (page in 1..5) {
            val url = "https://mobilecdnbj.kugou.com/api/v5/special/song" +
                "?specialid=$id&version=9108&plat=0&pagesize=300&page=$page" +
                "&area_code=1&with_res_tag=0&show_privilege=1"
            val text = Http.get(url, timeoutMs = 15_000)
            val data = JSONObject(text).optJSONObject("data") ?: break
            if (name.isBlank()) {
                name = data.optString("specialname").ifBlank {
                    data.optJSONObject("special")?.optString("specialname") ?: ""
                }
            }
            val info = data.optJSONArray("info") ?: break
            if (info.length() == 0) break
            for (i in 0 until info.length()) {
                val o = info.optJSONObject(i) ?: continue
                val hash = o.optString("hash")
                val filename = o.optString("filename")
                if (hash.isBlank() || filename.isBlank()) continue
                val dash = filename.indexOf(" - ")
                val artist = if (dash > 0) filename.substring(0, dash).trim() else ""
                val title = if (dash > 0) filename.substring(dash + 3).trim() else filename
                tracks.add(
                    Track(
                        id = hash, name = title,
                        artists = listOf(artist).filter { it.isNotBlank() },
                        album = o.optString("album_name"), source = "kugou",
                        urlId = hash, lyricId = hash,
                        durationMs = o.optLong("duration") * 1000,
                        coverUrl = o.optString("imgurl").replace("{size}", "300"),
                    )
                )
            }
            if (info.length() < 300) break
        }
        return name.ifBlank { "酷狗歌单 $id" } to tracks.distinctBy { it.key }
    }

    /**
     * 酷我歌单：nplserver 公开接口按 pid 拉曲目（每页 200，最多 5 页）。
     * musicrid 形如 MUSIC_123，取数字为 id（与酷我音源口径一致）。
     */
    private suspend fun fetchKuwoPlaylist(id: String): Pair<String, List<Track>> {
        val tracks = mutableListOf<Track>()
        var name = ""
        for (page in 0 until 5) {
            val url = "https://nplserver.kuwo.cn/pl.svc?op=getlistinfo&pid=$id" +
                "&pn=$page&rn=200&encode=utf8&keyset=pl2012&identity=kuwo&pcmp4=1"
            val text = Http.get(url, timeoutMs = 15_000)
            val root = JSONObject(text)
            if (name.isBlank()) name = root.optString("title")
            val list = root.optJSONArray("musiclist") ?: break
            if (list.length() == 0) break
            for (i in 0 until list.length()) {
                val o = list.optJSONObject(i) ?: continue
                val rid = o.optString("musicrid").removePrefix("MUSIC_")
                val title = o.optString("name")
                if (rid.isBlank() || title.isBlank()) continue
                tracks.add(
                    Track(
                        id = rid, name = title,
                        artists = listOf(o.optString("artist"))
                            .filter { it.isNotBlank() },
                        album = o.optString("album"), source = "kuwo",
                        urlId = rid, lyricId = rid,
                        durationMs = o.optLong("duration") * 1000,
                        coverUrl = o.optString("pic"),
                    )
                )
            }
            if (list.length() < 200) break
        }
        return name.ifBlank { "酷我歌单 $id" } to tracks.distinctBy { it.key }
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

    // ---------- 歌单 CSV ----------

    /**
     * CSV 导出：表头 name,artist,album,durationSec,source,id,url。
     * 带 source+id 的行本 App 导入可直接恢复曲目；给表格软件/其他
     * 工具读到的是歌名歌手专辑。字段含逗号/引号/换行时按 RFC4180 引号包裹。
     */
    fun playlistToCsv(tracks: List<Track>): String = buildString {
        appendLine("name,artist,album,durationSec,source,id,url")
        tracks.forEach { t ->
            appendLine(
                listOf(
                    t.name, t.artistText, t.album,
                    if (t.durationMs > 0) (t.durationMs / 1000).toString() else "",
                    t.source, t.id, referenceUrl(t),
                ).joinToString(",") { csvCell(it) }
            )
        }
    }

    private fun csvCell(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + s.replace("\"", "\"\"") + "\""
        } else s

    data class CsvEntry(
        val name: String,
        val artist: String,
        val album: String,
        val durationSec: Long,
        val source: String,
        val id: String,
        val url: String,
    )

    /**
     * 解析 CSV：认表头（name/title/歌名、artist/歌手 等中英别名，
     * 顺序任意）；无表头时按「歌名,歌手」两列起猜。解析不到返回空表。
     */
    fun parseCsv(text: String): List<CsvEntry> {
        val rows = parseCsvRows(text.trimStart('\uFEFF'))
            .filter { row -> row.any { it.isNotBlank() } }
        if (rows.isEmpty()) return emptyList()
        val header = rows.first().map { it.trim().lowercase() }
        val aliases = mapOf(
            "name" to listOf("name", "title", "song", "歌名", "歌曲", "歌曲名"),
            "artist" to listOf("artist", "artists", "singer", "歌手", "演唱"),
            "album" to listOf("album", "专辑"),
            "durationSec" to listOf("durationsec", "duration", "时长", "时长秒"),
            "source" to listOf("source", "平台", "音源"),
            "id" to listOf("id", "歌曲id"),
            "url" to listOf("url", "link", "链接", "地址"),
        )
        val col = aliases.mapValues { (_, names) ->
            header.indexOfFirst { it in names }
        }
        val hasHeader = (col["name"] ?: -1) >= 0
        val body = if (hasHeader) rows.drop(1) else rows
        fun cell(row: List<String>, key: String, fallback: Int): String {
            val idx = if (hasHeader) col[key] ?: -1 else fallback
            return if (idx in row.indices) row[idx].trim() else ""
        }
        return body.mapNotNull { row ->
            val name = cell(row, "name", 0)
            if (name.isBlank()) return@mapNotNull null
            CsvEntry(
                name = name,
                artist = cell(row, "artist", 1),
                album = cell(row, "album", 2),
                durationSec = cell(row, "durationSec", 3).toLongOrNull() ?: -1,
                source = cell(row, "source", 4),
                id = cell(row, "id", 5),
                url = cell(row, "url", 6),
            )
        }
    }

    /** RFC4180 行解析：引号内逗号/换行不拆行，双引号转义。 */
    private fun parseCsvRows(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        var cell = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                inQuotes && ch == '"' && i + 1 < text.length && text[i + 1] == '"' -> {
                    cell.append('"'); i++
                }
                ch == '"' -> inQuotes = !inQuotes
                !inQuotes && ch == ',' -> {
                    row.add(cell.toString()); cell = StringBuilder()
                }
                !inQuotes && (ch == '\n' || ch == '\r') -> {
                    if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row.add(cell.toString()); cell = StringBuilder()
                    rows.add(row); row = mutableListOf()
                }
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) {
            row.add(cell.toString()); rows.add(row)
        }
        return rows
    }

    // ---------- 匹配报告 ----------

    /**
     * 一次导入/迁移的匹配报告：总数、成功数、未匹配清单（逐首写明
     * 歌名与原因）。UI 展示 + 可导出 txt，不再只有一句 toast 计数。
     */
    data class MatchReport(
        val title: String,
        val total: Int,
        val matched: Int,
        val unmatched: List<String>,
        val note: String = "",
    ) {
        fun toText(): String = buildString {
            appendLine("Flyme Music 歌单匹配报告")
            appendLine("歌单：$title")
            appendLine("共 $total 首，成功 $matched 首，未匹配 ${unmatched.size} 首")
            if (note.isNotBlank()) appendLine(note)
            if (unmatched.isNotEmpty()) {
                appendLine()
                appendLine("未匹配清单：")
                unmatched.forEachIndexed { i, line -> appendLine("${i + 1}. $line") }
            }
        }
    }

    // ---------- 整机备份 ----------

    // ---------- 创意数据文件（独立 JSON + 歌单封面图） ----------

    /**
     * 创意数据文件清单：备份段名 -> (文件名, 顶层键白名单及期望类型)。
     * 只打包/恢复白名单内的键，文件里将来新增的敏感键不会被顺带带出，
     * 来路不明的备份也不能借此往这些文件塞任意键。
     * 类型：array / object / boolean / number。
     */
    private val CREATIVE_FILES: Map<String, Pair<String, Map<String, String>>> = mapOf(
        "creativeA" to ("flyme-creative-a.json" to mapOf(
            "journal" to "array",
        )),
        "batch3b" to ("flyme-batch3b.json" to mapOf(
            "blindBoxes" to "array",
            "footprints" to "array",
            "chorusPrefs" to "array",
            "trackVolumes" to "array",
            "footprintAutoRecord" to "boolean",
            "poemRate" to "number",
            "poemPitch" to "number",
        )),
        "batch4a" to ("flyme-batch4a.json" to mapOf(
            "diary" to "array",
            "duels" to "array",
            "focus" to "array",
            "playlistCovers" to "object",
        )),
    )

    private const val COVER_DIR = "playlist-covers"
    private const val MAX_COVER_BYTES = 2 * 1024 * 1024
    private const val MAX_COVERS_TOTAL_BYTES = 12 * 1024 * 1024
    private const val MAX_COVERS = 100
    private val COVER_NAME_RE = Regex("""^[A-Za-z0-9_-]+\.png$""")

    /**
     * 由主 Store 推导 filesDir：Store 只暴露 gdCacheDir（cacheDir/gd-cache），
     * files 与 cache 同为应用数据目录下的兄弟目录。推导失败返回 null，
     * 备份退化为 v1 内容（不假装打包了创意数据）。
     */
    private fun filesDirOf(store: Store): File? = try {
        val cacheDir = store.gdCacheDir.parentFile
        val dataDir = cacheDir?.parentFile
        dataDir?.let { File(it, "files") }?.takeIf { it.isDirectory }
    } catch (e: Exception) {
        null
    }

    /** 按白名单过滤一份创意 JSON（键不存在/类型不对直接丢弃该键）。 */
    private fun filterCreative(section: String, obj: JSONObject): JSONObject {
        val whitelist = CREATIVE_FILES[section]?.second ?: return JSONObject()
        val out = JSONObject()
        for ((key, type) in whitelist) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val ok = when (type) {
                "array" -> obj.optJSONArray(key) != null
                "object" -> obj.optJSONObject(key) != null
                "boolean" -> obj.opt(key) is Boolean
                "number" -> obj.opt(key) is Number
                else -> false
            }
            if (ok) out.put(key, obj.get(key))
        }
        return out
    }

    private fun readCreative(filesDir: File): JSONObject {
        val creative = JSONObject()
        for ((section, spec) in CREATIVE_FILES) {
            val file = File(filesDir, spec.first)
            if (!file.isFile) continue
            val obj = try {
                val text = BoundedIo.readFileTextCapped(
                    file, BoundedIo.MAX_SYNC_BYTES,
                ) ?: continue
                JSONObject(text)
            } catch (e: Exception) {
                continue // 单个文件损坏不阻断整份备份
            }
            val filtered = filterCreative(section, obj)
            if (filtered.length() > 0) creative.put(section, filtered)
        }
        return creative
    }

    /** 歌单封面 PNG -> {文件名: Base64}，超上限的跳过并计数。 */
    private fun readCovers(filesDir: File): Pair<JSONObject, Int> {
        val covers = JSONObject()
        var skipped = 0
        var total = 0L
        val dir = File(filesDir, COVER_DIR)
        val files = dir.listFiles()
            ?.filter { it.isFile && COVER_NAME_RE.matches(it.name) }
            ?.sortedBy { it.name }
            ?: return covers to 0
        for (file in files) {
            if (covers.length() >= MAX_COVERS ||
                file.length() > MAX_COVER_BYTES ||
                total + file.length() > MAX_COVERS_TOTAL_BYTES
            ) {
                skipped++
                continue
            }
            try {
                val bytes = file.readBytes()
                if (!isPng(bytes)) { skipped++; continue }
                covers.put(file.name, Base64.getEncoder().encodeToString(bytes))
                total += bytes.size
            } catch (e: Exception) {
                skipped++
            }
        }
        return covers to skipped
    }

    private fun isPng(bytes: ByteArray): Boolean =
        bytes.size > 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()

    /**
     * 打包备份 JSON（v2）：收藏/歌单/历史/设置 + 关注/FM 不喜欢 +
     * 创意数据 + 歌单封面图。出于安全剔除密钥类配置与 AudD token，
     * 恢复时保留本机现有的。
     */
    fun buildBackup(store: Store, content: ContentStore): String =
        buildBackupInternal(filesDirOf(store), store, content)

    /** 同上，显式传 Context 时 filesDir 不靠推导（新调用方优先用这个）。 */
    fun buildBackup(context: Context, store: Store, content: ContentStore): String =
        buildBackupInternal(context.filesDir, store, content)

    private fun buildBackupInternal(
        filesDir: File?, store: Store, content: ContentStore,
    ): String {
        // 导出走白名单：只带可迁移段与已知普通设置，敏感配置、
        // 未知键、队列/日缓存/同步墓碑一律不进备份文件
        val fullRoot = JSONObject(store.exportJson())
        val storeRoot = JSONObject()
        for (section in ALLOWED_STORE_SECTIONS) {
            fullRoot.optJSONArray(section)?.let {
                storeRoot.put(section, it)
            }
        }
        val exportedSettings = JSONObject()
        fullRoot.optJSONObject("settings")?.let { settings ->
            val it = settings.keys()
            while (it.hasNext()) {
                val key = it.next()
                if (key in ALLOWED_SETTINGS) {
                    exportedSettings.put(key, settings.get(key))
                }
            }
        }
        storeRoot.put("settings", exportedSettings)
        return JSONObject().apply {
            put("app", "FlymeMusic")
            put("type", "backup")
            put("version", 2)
            put("exportedAt", System.currentTimeMillis())
            put("store", storeRoot)
            put("content", content.exportJson())
            if (filesDir != null) {
                val creative = readCreative(filesDir)
                if (creative.length() > 0) put("creative", creative)
                val (covers, skipped) = readCovers(filesDir)
                if (covers.length() > 0) put("covers", covers)
                if (skipped > 0) put("coversSkipped", skipped)
            }
        }.toString(2)
    }

    /**
     * 备份导入白名单：以下敏感配置不从备份文件导入，一律保留本机
     * 现有值（恶意/来路不明的备份不能借恢复改掉更新源、把 AI 对话
     * 指到陌生接口、伪造同意记录或塞入密钥）。需要更换时请到
     * 设置里手动填写。键名 -> 给用户看的名称。
     */
    private val SENSITIVE_SETTINGS = mapOf(
        "updateSource" to "更新源",
        "updateManifestUrl" to "更新清单地址",
        "updateMirror" to "更新镜像",
        "gdApiBase" to "解析接口地址",
        "goMusicBaseUrl" to "自有音乐服务器地址",
        "goMusicToken" to "自有服务器令牌",
        "togetherSelfUrl" to "一起听自建信令地址",
        "supabaseTogetherUrl" to "一起听服务地址",
        "supabaseTogetherKey" to "一起听密钥",
        // 账号同步开关/记录不随备份迁移（会话本身加密存本机，不进备份）
        "accountAutoSync" to "账号自动同步开关",
        "accountLastSyncAt" to "账号同步记录",
        "accountLastSyncUser" to "账号同步记录",
        "aiConfigsV1" to "AI 接口配置",
        "aiActiveConfigId" to "AI 当前接口",
        "consentVersion" to "同意记录",
        "consentAcceptedAt" to "同意记录",
        // 隐私/安全授权类：备份不能替用户打开「日记发给 AI」或闪光派对确认
        "diaryAiOptIn" to "日记 AI 授权",
        // 应用锁/访客/隐私歌单：PIN 哈希绝不进备份，锁状态不随备份迁移
        "appLockEnabled" to "应用锁开关",
        "appLockPinHash" to "应用锁 PIN",
        "appLockBiometric" to "生物识别解锁开关",
        "appLockTimeoutMin" to "应用锁宽限期",
        "appLockFailCount" to "应用锁失败计数",
        "appLockLockedUntilMs" to "应用锁冷却记录",
        "guestMode" to "访客模式",
        "privatePlaylistIds" to "隐私歌单标记",
        "partyFlashAck" to "闪光派对安全确认",
    )

    /** 密钥类键名（token/key/secret/password/cookie），导出剔除、导入跳过。 */
    private fun isSecretKey(key: String): Boolean {
        val k = key.lowercase()
        return listOf("token", "secret", "password", "cookie").any { it in k } ||
            k.endsWith("key")
    }

    private fun isSensitiveSetting(key: String): Boolean =
        key in SENSITIVE_SETTINGS || key.startsWith("sysGate_") || isSecretKey(key)

    /**
     * 设置白名单：备份导出/导入只认这些已知普通偏好与用户数据键。
     * 未知键（未来版本新增、恶意备份塞入）一律丢弃，不再靠黑名单
     * 猜敏感键——黑名单漏一个，备份就能改掉它。敏感键（服务器
     * 地址/令牌/同意记录/应用锁/访客/隐私标记/位置）不在表内，
     * 恢复时保留本机值。新增设置键时记得同步加进这里，否则它
     * 不随备份迁移（宁可少迁，不可误迁）。
     */
    private val ALLOWED_SETTINGS = setOf(
        "aiContinuousVoice", "aiConversationsV1", "aiDjEnabled",
        "aiDjMood", "aiFeedbackV1", "aiInsightFingerprint",
        "aiInsightModel", "aiInsightText", "aiMemoryEnabled",
        "aiMemoryV1", "aiPersona", "aiProfileEnabled",
        "aiRadioEnabled", "aiRadioFreq", "aiRadioVolume",
        "aiTtsEnabled", "aiUsageV1", "aiVoiceAutoSend",
        "ambientMode", "ambientMotion", "ambientVolume",
        "appLanguage", "autoMixBeatAlign", "autoMixEnabled",
        "autoMixSec", "autoplayNext", "beatPulse",
        "birthYear", "birthdayDay", "birthdayMonth",
        "carModeLastOn", "challengeCheckinDays",
        "challengeDailyGuess", "challengeGuessCorrect",
        "challengeGuessTotal", "colorVisionMode",
        "crossfadeEnabled", "crossfadeSec", "danmakuAlpha",
        "danmakuDensity", "danmakuEnabled", "danmakuReadableV2",
        "danmakuSpeed", "danmakuTextScale", "darkMode",
        "dataSaver", "deviceEqMemoryEnabled", "deviceEqProfiles",
        "disabledChannels", "disabledSources", "dualEarVolL",
        "dualEarVolR", "dynamicAccent", "eqBands", "eqEnabled",
        "eqPreset", "floatOutputEnabled", "floatingLyricBgAlpha",
        "floatingLyricColorId", "floatingLyricDoubleTap",
        "floatingLyricEnabled", "floatingLyricFontSp",
        "floatingLyricLocked", "floatingLyricPosX",
        "floatingLyricPosY", "floatingLyricShowNext",
        "floatingLyricShowTitle", "floatingLyricSingleTapToggle",
        "floatingLyricStyle", "floatingLyricWidthPct",
        "petOverlayEnabled", "petOverlaySizeDp", "petOverlayPosX",
        "petOverlayPosY", "petOverlayDockSide",
        "focusAutoNext", "focusBreakMin", "focusEndSound",
        "focusEndVibrate", "focusMusicStyle", "focusNoiseMode",
        "focusNoiseVolume", "focusPauseOnBreak", "focusPlaylistId",
        "focusTargetCycles", "focusWorkMin", "fontScaleLevel",
        "gapless", "hapticFeedback", "headphoneSpeakerContinue",
        "headphoneSpeakerVolumeGuard", "headsetDoubleAction",
        "headsetTapEnabled", "headsetTapWindowMs",
        "headsetTripleAction", "loudnessGains", "loudnessNorm",
        "lyricBlur", "lyricDepthBlur", "lyricOffsetMs", "lyricRomaji", "lyricScale",
        "lyricTransV2", "meMusicCardCollapsed",
        "offlineSyncPlaylistIds", "offlineSyncWifiOnly",
        "oledBlack", "partyFlashEnabled", "partyFlashIntensity",
        "partyFlashScreen", "partyFlashTorch", "pauseOnNoisy",
        "photoMusicUseAi", "playMode", "posterMadeCount",
        "quietTogether", "runHeartRateAt", "runManualHeartRate",
        "sceneGuessBestScore", "sceneRunBpm", "sceneSleepAmbient",
        "sceneSleepAmbientVolume", "sceneSleepFadeMin",
        "sceneSleepTotalMin", "sceneTogetherNickname",
        "shakeNextEnabled", "shakeSensitivity",
        "silenceSkipEnabled", "silenceSkipGap", "silenceSkipGapSec",
        "silenceSkipIntro", "silenceSkipIntroSec",
        "simpleContentFilter", "simpleMode", "sleepTimerMin",
        "smartRadioContext", "smartRadioIntroMode",
        "sourceDefaultsApplied", "speed", "stereoWidth",
        // 主题（批次 1/2 遗留修正）：选择 + 自定义色相 +
        // 已安装主题包 + 用户主题包 manifest 一起迁移，
        // 只带 themeStyle 会让恢复后色相/安装状态对不上
        "themeStyle", "themeCustomHue", "installedThemePacks",
        "userThemePacks", "launcherIconVariant",
        "updateAutoCheck", "vinylEnabled",
        "vinylIntensity", "vocabWords", "vocalMode",
        "vocalStrength", "weatherCityLabel",
    )

    /** 主 Store 可随备份迁移的顶层段（队列/日缓存/同步墓碑不迁）。 */
    private val ALLOWED_STORE_SECTIONS = listOf(
        "favorites", "recents", "events", "userPlaylists",
        "savedPlaylists", "searchHistory",
    )

    // 恢复数量上限：防恶意/损坏备份把整库撑爆
    private const val MAX_BACKUP_CHARS = 48 * 1024 * 1024
    private const val MAX_FAVORITES = 20_000
    private const val MAX_RECENTS = 2_000
    private const val MAX_EVENTS = 100_000
    private const val MAX_PLAYLISTS = 1_000
    private const val MAX_TRACKS_PER_PLAYLIST = 5_000
    private const val MAX_TOTAL_PLAYLIST_TRACKS = 100_000
    private const val MAX_SEARCH_HISTORY = 1_000
    private const val MAX_CONTENT_ITEMS = 20_000
    private const val MAX_SETTING_KEYS = 400
    private const val MAX_SETTING_STRING_CHARS = 1024 * 1024

    /** 校验备份各段数量/体积，超限整份拒绝（不截断冒充完整）。 */
    private fun validateBackupSizes(
        storePart: JSONObject, contentPart: JSONObject?,
    ) {
        fun arrLen(obj: JSONObject, key: String): Int =
            obj.optJSONArray(key)?.length() ?: 0
        fun check(cond: Boolean, what: String) {
            if (!cond) {
                throw IllegalStateException(
                    "备份文件的$what 数量异常，已拒绝恢复",
                )
            }
        }
        check(arrLen(storePart, "favorites") <= MAX_FAVORITES, "收藏")
        check(arrLen(storePart, "recents") <= MAX_RECENTS, "最近播放")
        check(arrLen(storePart, "events") <= MAX_EVENTS, "听歌记录")
        check(
            arrLen(storePart, "searchHistory") <= MAX_SEARCH_HISTORY,
            "搜索历史",
        )
        check(
            arrLen(storePart, "savedPlaylists") <= MAX_PLAYLISTS,
            "保存的歌单",
        )
        val userPlaylists = storePart.optJSONArray("userPlaylists")
        check(
            (userPlaylists?.length() ?: 0) <= MAX_PLAYLISTS, "自建歌单",
        )
        var totalTracks = 0
        if (userPlaylists != null) {
            for (i in 0 until userPlaylists.length()) {
                val tracks = userPlaylists.optJSONObject(i)
                    ?.optJSONArray("tracks")?.length() ?: 0
                check(tracks <= MAX_TRACKS_PER_PLAYLIST, "单个歌单曲目")
                totalTracks += tracks
            }
        }
        check(totalTracks <= MAX_TOTAL_PLAYLIST_TRACKS, "歌单曲目总")
        val settingsKeys = storePart.optJSONObject("settings")?.length() ?: 0
        check(settingsKeys <= MAX_SETTING_KEYS, "设置")
    }

    /** 恢复备份：白名单过滤后事务化写入，失败整份回滚。 */
    fun restoreBackup(store: Store, content: ContentStore, text: String): String {
        if (text.length > MAX_BACKUP_CHARS) {
            throw IllegalStateException("备份文件过大，已拒绝恢复")
        }
        val root = try { JSONObject(text) } catch (e: Exception) {
            throw IllegalStateException("备份文件损坏，无法解析")
        }
        val storePart = root.optJSONObject("store")
            ?: throw IllegalStateException("备份文件缺少数据段")
        val contentPart = root.optJSONObject("content")
        val filesDir = filesDirOf(store)
        val creativeToWrite = mutableMapOf<String, JSONObject>()
        root.optJSONObject("creative")?.let { creative ->
            for (section in CREATIVE_FILES.keys) {
                creative.optJSONObject(section)?.let {
                    val filtered = filterCreative(section, it)
                    if (filtered.length() > 0) creativeToWrite[section] = filtered
                }
            }
        }
        val coversToWrite = mutableMapOf<String, ByteArray>()
        root.optJSONObject("covers")?.let { covers ->
            val names = mutableListOf<String>()
            val it = covers.keys()
            while (it.hasNext()) names.add(it.next())
            var total = 0L
            for (name in names) {
                if (!COVER_NAME_RE.matches(name) || coversToWrite.size >= MAX_COVERS) continue
                val bytes = try {
                    Base64.getDecoder().decode(covers.optString(name))
                } catch (e: Exception) { continue }
                if (bytes.size > MAX_COVER_BYTES ||
                    total + bytes.size > MAX_COVERS_TOTAL_BYTES || !isPng(bytes)
                ) continue
                coversToWrite[name] = bytes
                total += bytes.size
            }
        }
        validateBackupSizes(storePart, contentPart)
        val settings = storePart.optJSONObject("settings") ?: JSONObject()
        // 主题风格未知 id 归一为默认 air，不让坏值进本机设置。
        // 合法全集走 Store.THEME_STYLE_IDS + 用户包格式
        // （批次 2 修正：此前只认原六主题，dsh 配色/主题包/
        // 自定义色相恢复后全被打回空气风）
        if (settings.has("themeStyle") &&
            !isValidThemeStyleId(settings.optString("themeStyle"))
        ) {
            settings.put("themeStyle", DEFAULT_THEME_STYLE_ID)
        }
        // 自定义色相：数字且有限才保留并钳到 0–360，坏值丢弃
        // （保留本机现值，不拿 267 冒充备份里的选择）
        if (settings.has("themeCustomHue")) {
            val hue = settings.opt("themeCustomHue")
            val d = (hue as? Number)?.toDouble()
            if (d == null || !d.isFinite()) {
                settings.remove("themeCustomHue")
            } else {
                settings.put("themeCustomHue", d.coerceIn(0.0, 360.0))
            }
        }
        // 已安装主题包：只留五套内置包 id，坏值过滤
        if (settings.has("installedThemePacks")) {
            val raw = settings.opt("installedThemePacks")
            if (raw !is String) {
                settings.remove("installedThemePacks")
            } else {
                settings.put(
                    "installedThemePacks",
                    THEME_PACK_IDS.filter { id ->
                        raw.split(",").map { it.trim() }.contains(id)
                    }.joinToString(","),
                )
            }
        }
        // 用户主题包 manifest 数组：浅校验（JSON 数组/条数/
        // 总长/id 格式/schema），逐条严格校验在 ui 层注册表
        // 加载时做，非法条目丢弃不拖垮恢复；浅校验不过整键丢弃
        if (settings.has("userThemePacks")) {
            val raw = settings.opt("userThemePacks")
            val ok = raw is String &&
                raw.length <= Store.MAX_USER_THEME_PACKS_CHARS &&
                runCatching {
                    val arr = JSONArray(raw)
                    arr.length() <= 24 && (0 until arr.length()).all { i ->
                        val o = arr.optJSONObject(i)
                        o != null && o.optInt("schema", -1) == 1 &&
                            USER_THEME_ID_REGEX.matches(o.optString("id"))
                    }
                }.getOrDefault(false)
            if (!ok) settings.remove("userThemePacks")
        }
        // 桌面图标底色款：只认已知款式名（真值以系统 alias 为准，
        // 恢复后展示对齐、用户点选才真正切换，不静默改图标）
        if (settings.has("launcherIconVariant") &&
            settings.optString("launcherIconVariant") !in setOf(
                "default", "mist", "daiqing", "dusk",
                "turquoise", "amber", "graphite", "sakura", "paper",
            )
        ) {
            settings.remove("launcherIconVariant")
        }
        // 以本机现有库为底，只覆盖白名单段与白名单设置：敏感配置
        // 与未知键不导入（保留本机值），缺失段不清空本机数据，
        // 队列/日缓存/同步墓碑等本机状态不被备份冲掉
        val localRoot = try {
            JSONObject(store.exportJson())
        } catch (e: Exception) {
            JSONObject()
        }
        val sanitized = JSONObject(localRoot.toString())
        for (section in ALLOWED_STORE_SECTIONS) {
            val arr = storePart.optJSONArray(section)
            if (arr != null) sanitized.put(section, arr)
        }
        val mergedSettings = try {
            JSONObject(
                localRoot.optJSONObject("settings")?.toString() ?: "{}",
            )
        } catch (e: Exception) {
            JSONObject()
        }
        val skipped = mutableListOf<String>()
        var unknownSkipped = 0
        val importedKeys = mutableListOf<String>()
        val keyIt = settings.keys()
        while (keyIt.hasNext()) importedKeys.add(keyIt.next())
        for (key in importedKeys) {
            when {
                key in ALLOWED_SETTINGS ->
                    mergedSettings.put(key, settings.get(key))
                isSensitiveSetting(key) -> {
                    val label = SENSITIVE_SETTINGS[key] ?: "密钥类配置"
                    if (label !in skipped) skipped.add(label)
                }
                else -> unknownSkipped++
            }
        }
        sanitized.put("settings", mergedSettings)

        // ---- 事务化恢复：先快照，任一步失败整份回滚 ----
        val storeSnapshot = store.exportJson()
        val contentSnapshot = content.exportJson()
        val creativeSnapshot = mutableMapOf<String, ByteArray?>()
        val coverSnapshot = mutableMapOf<String, ByteArray?>()
        if (filesDir != null) {
            for ((section, spec) in CREATIVE_FILES) {
                if (section !in creativeToWrite) continue
                val f = File(filesDir, spec.first)
                creativeSnapshot[section] = try {
                    if (f.isFile) BoundedIo.readBytesCapped(
                        f.inputStream(), 32 * 1024 * 1024,
                    ) else null
                } catch (e: Exception) {
                    throw IllegalStateException(
                        "本机创意数据读取失败，已取消恢复",
                    )
                }
            }
            val coverDir = File(filesDir, COVER_DIR)
            for (name in coversToWrite.keys) {
                val f = File(coverDir, name)
                coverSnapshot[name] = try {
                    if (f.isFile) BoundedIo.readBytesCapped(
                        f.inputStream(), MAX_COVER_BYTES * 2,
                    ) else null
                } catch (e: Exception) {
                    throw IllegalStateException(
                        "本机歌单封面读取失败，已取消恢复",
                    )
                }
            }
        }
        fun rollback() {
            runCatching { store.importJson(storeSnapshot) }
            runCatching { content.importJson(contentSnapshot) }
            if (filesDir != null) {
                for ((section, bytes) in creativeSnapshot) {
                    val fileName = CREATIVE_FILES[section]?.first
                        ?: continue
                    val target = File(filesDir, fileName)
                    runCatching {
                        if (bytes == null) target.delete()
                        else AtomicJsonFile.writeText(
                            target, String(bytes, Charsets.UTF_8),
                        )
                    }
                }
                val coverDir = File(filesDir, COVER_DIR)
                for ((name, bytes) in coverSnapshot) {
                    val target = File(coverDir, name)
                    runCatching {
                        if (bytes == null) target.delete()
                        else target.writeBytes(bytes)
                    }
                }
            }
        }
        var creativeRestored = false
        var coversRestored = 0
        try {
            if (!store.importJson(sanitized.toString())) {
                throw IllegalStateException(
                    "备份数据损坏，恢复失败，本机数据未改动",
                )
            }
            contentPart?.let { content.importJson(it) }
            if (filesDir != null &&
                (creativeToWrite.isNotEmpty() || coversToWrite.isNotEmpty())
            ) {
                for ((section, data) in creativeToWrite) {
                    val fileName = CREATIVE_FILES[section]?.first
                        ?: continue
                    val target = File(filesDir, fileName)
                    val merged = try {
                        val snap = creativeSnapshot[section]
                        if (snap != null) filterCreative(
                            section,
                            JSONObject(String(snap, Charsets.UTF_8)),
                        ) else JSONObject()
                    } catch (e: Exception) {
                        JSONObject()
                    }
                    val keys = mutableListOf<String>()
                    val keyIt2 = data.keys()
                    while (keyIt2.hasNext()) keys.add(keyIt2.next())
                    for (key in keys) merged.put(key, data.get(key))
                    if (!AtomicJsonFile.writeText(
                            target, merged.toString(),
                        )
                    ) {
                        throw IllegalStateException(
                            "创意数据写入失败，已回滚整份恢复",
                        )
                    }
                    creativeRestored = true
                }
                if (coversToWrite.isNotEmpty()) {
                    val dir = File(filesDir, COVER_DIR)
                    if (!dir.exists() && !dir.mkdirs()) {
                        throw IllegalStateException(
                            "歌单封面目录创建失败，已回滚整份恢复",
                        )
                    }
                    for ((name, bytes) in coversToWrite) {
                        // 临时文件 + 改名，避免半写封面
                        val tmp = File(dir, "$name.tmp")
                        try {
                            tmp.writeBytes(bytes)
                            if (!tmp.renameTo(File(dir, name))) {
                                File(dir, name).writeBytes(bytes)
                                tmp.delete()
                            }
                        } catch (e: Exception) {
                            runCatching { tmp.delete() }
                            throw IllegalStateException(
                                "歌单封面写入失败，已回滚整份恢复",
                            )
                        }
                        coversRestored++
                    }
                }
            }
        } catch (e: IllegalStateException) {
            rollback()
            throw e
        } catch (e: Exception) {
            rollback()
            throw IllegalStateException(
                "恢复失败，已回滚本机数据：${e.message ?: "未知错误"}",
            )
        }
        val favCount = store.favorites.value.size
        val playlistCount = store.userPlaylists.value.size
        val followCount = content.follows.value.size
        val base = StringBuilder(
            "备份已恢复：收藏 $favCount 首、自建歌单 $playlistCount 个、" +
                "关注歌手 $followCount 位",
        )
        if (creativeRestored || coversRestored > 0) {
            base.append("；创意数据")
            if (coversRestored > 0) base.append("与歌单封面 $coversRestored 张")
            base.append("已写入，重启 App 后生效（重启前请勿修改手帐/日记等创意内容）")
        }
        if (skipped.isNotEmpty()) {
            base.append(
                "。已跳过敏感配置（${skipped.joinToString("、")}），" +
                    "保留本机现有设置；如需更换请到设置里手动填写",
            )
        }
        if (unknownSkipped > 0) {
            base.append("。另有 $unknownSkipped 项不认识的设置已跳过")
        }
        return base.toString()
    }
}
