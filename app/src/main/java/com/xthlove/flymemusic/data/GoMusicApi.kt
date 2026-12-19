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

    /**
     * 容错：去尾斜杠、去掉误填的 /api/v1 后缀。没写 scheme 时，
     * 公网域名默认 https（令牌不走明文），回环/局域网地址才补
     * http（家里 NAS/电脑自建服务通常只有 http）。
     */
    private fun normalizeBase(raw: String): String {
        var b = raw.trim().trimEnd('/')
        if (b.isBlank()) return ""
        if (!b.startsWith("http://", ignoreCase = true) &&
            !b.startsWith("https://", ignoreCase = true)
        ) {
            val host = b.substringBefore('/').substringBefore(':')
                .trim('[', ']')
            b = if (NetPolicy.isLocalHost(host)) "http://$b"
            else "https://$b"
        }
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
        timeoutMs: Int = TIMEOUT_MS,
    ): JSONObject {
        var effectiveBase = base
        if (effectiveBase.isBlank()) {
            // 未配远程服务器：按需拉起内嵌本地 Go 服务再试
            LocalGoServer.ensureStarted()
            effectiveBase = normalizeBase(baseProvider())
        }
        if (effectiveBase.isBlank()) {
            throw IllegalStateException("未配置自有音乐服务器")
        }
        if (effectiveBase == LocalGoServer.baseUrl) {
            LocalGoServer.touch()
        }
        // 令牌绝不发明文公网：用户显式填了 http 公网地址又配了
        // 令牌时直接报错指路，不静默裸奔也不静默丢令牌
        if (token.isNotBlank() && NetPolicy.isCleartextPublic(effectiveBase)) {
            throw IllegalStateException(
                "自有服务器是明文 http 公网地址，为保护令牌已拒绝" +
                    "发送；请把地址改成 https，或去掉令牌",
            )
        }
        val (code, text) = Http.getDiag(effectiveBase + path, timeoutMs, headers(token))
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
    private fun candidateIds(track: Track): List<String> {
        // LX·QQ 回落曲目 extra 里只有 flymePlatform（+songmid），
        // 不是 Go 搜索的私有 extra：旧版见 extra 非空就只试数字
        // songid，mid 被丢掉、Go 通道恒失败。QQ 一律 mid 优先。
        val mid = try {
            if (track.extra.isNotBlank()) {
                JSONObject(track.extra).optString("songmid")
            } else {
                ""
            }
        } catch (_: Exception) { "" }
        if (track.source == "qq") {
            return listOf(mid, track.urlId, track.id)
                .filter { it.isNotBlank() && it != "0" }.distinct()
        }
        val hasGoExtra = try {
            track.extra.isNotBlank() && JSONObject(track.extra).let { o ->
                o.keys().asSequence().any { it != "flymePlatform" }
            }
        } catch (_: Exception) { false }
        return if (hasGoExtra) listOf(track.id)
        else listOf(track.urlId, track.id).distinct()
            .filter { it.isNotBlank() }
    }

    /**
     * 音质档位阶梯（实测 qualities 接口口径）：high=320k、
     * higher=192k、standard=128k。旧映射 br320→higher 是错的：
     * 网易 higher 只有 192k，QQ/酷我/咪咕根本没有 higher 档
     * （直接 500 后降 standard=128k），用户选 320k 实际听
     * 192/128k；br999 失败也只降 standard，跳过 320k。
     * 不支持的档位服务端快速 500，阶梯逐档试不拖太久；
     * 网易还有 standard 文件不存在但 higher 可用的情况
     * （实测），阶梯覆盖后不再一档失败就整通道放弃。
     */
    private fun qualityLadder(br: Int): List<String> = when {
        br >= 999 -> listOf("lossless", "high", "higher", "standard")
        br >= 320 -> listOf("high", "higher", "standard")
        br >= 192 -> listOf("higher", "standard")
        // 只降不升：128k 请求不再升 higher(192k) 兜底
        else -> listOf("standard")
    }

    /**
     * 直链候选（id × 音质阶梯）：每个候选带实际 quality 换算的
     * 声明码率，供 StreamGuard 估算时长判试听。VIP 歌可能返回
     * 试听链但 quality 仍标 standard/higher（只有 soda 等少数
     * 平台标 preview），不能只认 preview 标记——判定统一在
     * GdApi 的候选循环里做，这里只产出候选、不提前接受。
     * 校验 http 前缀（防 kuwo auto 的字面量 "None"）。
     */
    fun streamCandidates(
        track: Track,
        br: Int,
    ): List<suspend () -> StreamCandidate?> {
        val attempts = mutableListOf<suspend () -> StreamCandidate?>()
        for ((index, id) in candidateIds(track).withIndex()) {
            // 备选 id 只试 standard，避免失败链路拖太久
            val qualities = if (index == 0) qualityLadder(br)
                else listOf("standard")
            for (quality in qualities) {
                attempts += {
                    val data = getData(
                        "/api/v1/music/url?${songParams(track, id)}&quality=$quality",
                        timeoutMs = 8_000,
                    )
                    val url = data.optString("url")
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        throw IllegalStateException("自有服务器未返回有效直链")
                    }
                    val actualQuality = data.optString("quality")
                        .ifBlank { quality }
                    StreamCandidate(
                        url = url,
                        label = "本地Go·$actualQuality",
                        declaredKbps = StreamGuard.goQualityKbps(actualQuality),
                        qualityLabel = actualQuality,
                    )
                }
            }
        }
        return attempts
    }

    /** 取播放直链（无校验版，保留给非播放链路的简单调用方）。 */
    suspend fun streamUrl(track: Track, br: Int): String {
        var lastError: Exception? = null
        for (attempt in streamCandidates(track, br)) {
            try {
                val candidate = attempt() ?: continue
                if (candidate.qualityLabel == "preview") {
                    throw IllegalStateException("自有服务器只返回试听片段")
                }
                return candidate.url
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException(lastError?.message ?: "自有服务器取直链失败")
    }

    /** 歌词：失败被吞成空字符串，返回空列表由上层回落。 */
    suspend fun lyric(track: Track): List<LyricLine> {
        for (id in candidateIds(track)) {
            val data = try {
                getData("/api/v1/music/lyric?${songParams(track, id)}", timeoutMs = 6_000)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                continue
            }
            val lines = parseLrc(data.optString("lyric"))
            if (lines.isNotEmpty()) return lines
        }
        return emptyList()
    }
}
