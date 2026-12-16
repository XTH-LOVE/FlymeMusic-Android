package com.xthlove.flymemusic.data

import org.json.JSONObject

/**
 * 自有 go-music-api 服务器客户端（guohuiyuan/go-music-api）。
 * 地址在设置页「音源 → 自有音乐服务器」配置，默认空 = 未启用，
 * 未启用时上层（GdApi）完全不调用本类，行为与接入前一致。
 *
 * 实测要点（2026-12-16，见 ~/workspace/go-music-api/TEST-REPORT.md）：
 * - 信封 {code,msg,data}；搜索/歌词失败被吞成 200 + songs:null / lyric:""，
 *   只能按空结果判断；直链失败是 HTTP 500 + msg。
 * - extra 是平台私有字段，必须原样保存（Track.extra）并在 url/lyric 透传。
 * - url 可能返回字面量 "None"（kuwo auto 的 bug），必须校验 http 前缀；
 *   quality 可能被降级为 preview（试听），当失败处理走跨源兜底。
 * - 首请求慢（冷连接），超时给 30s。
 */
class GoMusicApi(
    private val baseProvider: () -> String,
    private val tokenProvider: () -> String,
) {
    constructor(store: Store) : this(
        // 设置页填了远程地址用远程，留空用内嵌本地 Go 服务
        { store.goMusicBaseUrl.ifBlank { LocalGoServer.baseUrl } },
        { if (store.goMusicBaseUrl.isBlank()) "" else store.goMusicToken },
    )

    /** 当前实际走的是内嵌本地服务（而非远程服务器）。 */
    val isLocal: Boolean get() = normalizeBase(baseProvider()) == LocalGoServer.baseUrl &&
        LocalGoServer.baseUrl.isNotBlank()

    companion object {
        /** 自有服务器支持、且 App 暴露的全部音源。 */
        val SOURCES = listOf(
            "netease", "qq", "joox",
            "kugou", "kuwo", "migu", "soda", "bilibili", "fivesing",
        )
        /** 只有自有服务器能搜的音源（GD/官方链路不支持）。 */
        val GO_ONLY_SOURCES = listOf("kugou", "kuwo", "migu", "soda", "bilibili", "fivesing")
        private const val TIMEOUT_MS = 30_000
    }

    val enabled: Boolean get() = normalizeBase(baseProvider()).isNotBlank()

    /** 容错：补 http://、去尾斜杠、去掉误填的 /api/v1 后缀。 */
    private fun normalizeBase(raw: String): String {
        var b = raw.trim().trimEnd('/')
        if (b.isBlank()) return ""
        if (!b.startsWith("http://") && !b.startsWith("https://")) b = "http://$b"
        if (b.endsWith("/api/v1")) b = b.removeSuffix("/api/v1").trimEnd('/')
        return b
    }

    private fun headers(token: String): Map<String, String> =
        if (token.isBlank()) emptyMap() else mapOf("X-API-Token" to token)

    /** GET 并解信封，返回 data 对象；失败抛 IllegalStateException（msg 透出）。 */
    private suspend fun getData(
        path: String,
        base: String = normalizeBase(baseProvider()),
        token: String = tokenProvider().trim(),
    ): JSONObject {
        if (base.isBlank()) throw IllegalStateException("未配置自有音乐服务器")
        val (code, text) = Http.getDiag(base + path, TIMEOUT_MS, headers(token))
        if (code == -1) throw IllegalStateException("连不上自有服务器：$text")
        val env = try { JSONObject(text) } catch (e: Exception) {
            throw IllegalStateException("自有服务器返回了非 JSON 内容（HTTP $code）")
        }
        val envCode = env.optInt("code", code)
        if (code !in 200..299 || envCode != 200) {
            throw IllegalStateException(
                env.optString("msg").ifBlank { "自有服务器错误 HTTP $code" }
            )
        }
        return env.optJSONObject("data") ?: JSONObject()
    }

    /**
     * 测试连接：调热门榜（轻量，实测约 1s）验证地址与令牌。
     * 传入未保存的表单值即可测，成功返回给用户看的一句话。
     */
    suspend fun testConnection(baseUrl: String, token: String): String {
        val base = normalizeBase(baseUrl)
        if (base.isBlank()) throw IllegalStateException("先填服务器地址")
        val started = System.currentTimeMillis()
        val data = getData("/api/v1/ranking/hot?source=netease&limit=5", base, token.trim())
        val n = data.optJSONArray("songs")?.length() ?: 0
        val ms = System.currentTimeMillis() - started
        return "连接成功（${ms}ms，热门榜返回 $n 首）"
    }

    /**
     * 搜索单个音源。失败被服务端吞成空结果，与真没搜到无法区分：
     * 自有独占音源空结果自动重试一次（实测酷狗首次空、重试即出），
     * 网易/QQ/Joox 不重试，尽快回落现有链路。
     */
    suspend fun search(source: String, keyword: String): List<Track> {
        val path = "/api/v1/music/search?q=${Http.enc(keyword)}&type=song&sources=${Http.enc(source)}"
        var songs = parseSongs(getData(path), source)
        if (songs.isEmpty() && source in GO_ONLY_SOURCES) {
            songs = parseSongs(getData(path), source)
        }
        return songs
    }

    private fun parseSongs(data: JSONObject, fallbackSource: String): List<Track> {
        val arr = data.optJSONArray("songs") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            val name = o.optString("name")
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            val cover = o.optString("cover")
            val extra = o.optJSONObject("extra")
            Track(
                id = id,
                name = name,
                artists = listOf(o.optString("artist")).filter { it.isNotBlank() },
                album = o.optString("album"),
                source = o.optString("source").ifBlank { fallbackSource },
                picId = cover,
                urlId = id,
                lyricId = id,
                durationMs = o.optLong("duration") * 1000,
                coverUrl = cover,
                albumId = o.optString("album_id"),
                extra = if (extra != null && extra.length() > 0) extra.toString() else "",
            )
        }
    }

    /** url/lyric 共用的歌曲参数：id/source + 完整字段 + extra 透传。 */
    private fun songParams(track: Track, id: String): String {
        val params = linkedMapOf(
            "id" to id,
            "source" to track.source,
            "name" to track.name,
            "artist" to track.artists.joinToString("/"),
            "album" to track.album,
            "album_id" to track.albumId,
            "cover" to track.coverUrl,
            "duration" to (track.durationMs / 1000).toString(),
        )
        if (track.extra.isNotBlank()) params["extra"] = track.extra
        return params.entries.joinToString("&") { "${it.key}=${Http.enc(it.value)}" }
    }

    /**
     * 候选 id：自有服务器搜来的歌（带 extra）id 即其 id；
     * QQ 官方链路的歌 id 是数字 songid、urlId 才是 mid，自有服务器大概率认 mid，
     * 故无 extra 时先试 urlId，失败再试 id。其余音源 id 与 urlId 通常一致。
     */
    private fun candidateIds(track: Track): List<String> =
        if (track.extra.isNotBlank()) listOf(track.id)
        else listOf(track.urlId, track.id).distinct().filter { it.isNotBlank() }

    /**
     * 取播放直链。br 映射音质档：999→lossless、320→higher、其余→standard；
     * 高档失败降 standard 再试（不支持的档位服务端直接 500 不降级）。
     * 校验 http 前缀（防 "None"），preview 试听档当失败。
     */
    suspend fun streamUrl(track: Track, br: Int): String {
        val mapped = when {
            br >= 999 -> "lossless"
            br >= 320 -> "higher"
            else -> "standard"
        }
        val qualities = listOf(mapped, "standard").distinct()
        var lastError: Exception? = null
        for ((index, id) in candidateIds(track).withIndex()) {
            // 备选 id 只试 standard，避免失败链路拖太久
            for (quality in if (index == 0) qualities else listOf("standard")) {
                try {
                    val data = getData(
                        "/api/v1/music/url?${songParams(track, id)}&quality=$quality"
                    )
                    val url = data.optString("url")
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        throw IllegalStateException("自有服务器未返回有效直链")
                    }
                    if (data.optString("quality") == "preview") {
                        throw IllegalStateException("自有服务器只返回试听片段")
                    }
                    return url
                } catch (e: Exception) {
                    lastError = e
                }
            }
        }
        throw IllegalStateException(lastError?.message ?: "自有服务器取直链失败")
    }

    /** 歌词：失败被吞成空字符串，返回空列表由上层回落。 */
    suspend fun lyric(track: Track): List<LyricLine> {
        for (id in candidateIds(track)) {
            val data = try {
                getData("/api/v1/music/lyric?${songParams(track, id)}")
            } catch (e: Exception) {
                continue
            }
            val lines = parseLrc(data.optString("lyric"))
            if (lines.isNotEmpty()) return lines
        }
        return emptyList()
    }
}
