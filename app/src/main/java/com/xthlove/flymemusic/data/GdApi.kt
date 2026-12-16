package com.xthlove.flymemusic.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 音源分发（网易云/QQ/Joox/本地 + 自有服务器的酷狗/酷我/咪咕/汽水/B站/5sing）：
 * - 配了自有 go-music-api 服务器时，搜索/直链/歌词优先走自有服务器，
 *   失败或空结果回落下面的现有链路；没配地址时行为与接入前完全一致。
 * - 网易搜索走官方 cloudsearch（与歌单详情同一 parseSong，自带封面），
 *   官方被风控/无结果时回落 GD types=search；播放统一 GD types=url。
 *   旧版网易搜索走 GD：结果无封面，搜完批量补封面（最多 60 个
 *   types=pic）把并发闸门占满，点播的 types=url 排队等候——这就是
 *   「搜索歌放不出来、歌单歌秒播」的根因，接口与 id 本身并无不同。
 * - Joox 搜索走 GD 聚合 types=search/url/pic/lyric
 * - QQ 搜索/歌词走 QQ 官方接口，播放经 Joox 匹配（GD 不支持 tencent 源）
 * - 酷我/B站/Hi歌已下线；旧收藏里残留的已下线音源曲目播放/歌词经 Joox 兜底
 *
 * 健壮性（装机反馈修复）：GD 接口偶发空响应/HTML 错误页/空直链，
 * 网页版靠重试+码率阶梯+跨源兜底。原生版对齐：
 * call() 三次重试、streamUrl 码率逐档回落（请求值→320→192→128）、
 * 本源拿不到直链时跨源（Joox↔网易）按歌名+歌手匹配兜底，
 * 失败原因具体透出（HTTP 码/接口 detail/无直链），不再笼统报「音源问题」。
 */
class GdApi(
    private val baseProvider: () -> String,
    private val cacheDir: File? = null,
    /** 自有 go-music-api 服务器；未配置地址时 enabled=false，本层完全不调用。 */
    private val goMusic: GoMusicApi? = null,
    /** 音源/通道开关来源；为空时全部视为开启（测试/独立构造）。 */
    private val store: Store? = null,
) {
    constructor(store: Store) : this({ store.gdApiBase }, store.gdCacheDir, GoMusicApi(store), store)

    private val goEnabled: Boolean get() = goMusic?.enabled == true

    private fun sourceEnabled(source: String): Boolean =
        store?.isSourceEnabled(source) ?: true

    /** 通道开关：go/meting/gd 可关；官方与跨源匹配不设开关。 */
    private fun channelEnabled(channel: Channel): Boolean = when (channel) {
        Channel.LOCAL_GO, Channel.REMOTE_GO -> store?.isChannelEnabled("go") ?: true
        Channel.METING -> store?.isChannelEnabled("meting") ?: true
        Channel.GD -> store?.isChannelEnabled("gd") ?: true
        Channel.OFFICIAL, Channel.CROSS -> true
    }

    private fun List<Channel>.enabledOnly(): List<Channel> = filter { channelEnabled(it) }

    private fun base(): String = baseProvider().trim()
        .ifBlank { "https://music-api.gdstudio.xyz/api.php" }

    /** GD 被 Cloudflare 拦截/限流：不再重试、不再跨源连环请求，直接给人话。 */
    class GdBlockedException : IllegalStateException(
        "音源被拦截了，关掉 VPN 或换个节点再试"
    )

    companion object {
        /**
         * GD 全局并发闸门。装机实锤：旧版点一首歌就并发解析整张歌单
         * （238 首），GD 被打到限流、大量返回空直链（本机 60 并发实测
         * 15/60 空）。所有 GD 请求最多 2 并发。
         */
        private val gate = Semaphore(2)

        /** 补封面（types=pic）专用低优先级闸门：不与直链/搜索抢 gate。 */
        private val picGate = Semaphore(1)

        /** 正在解析播放直链时补封面让路（fillCovers 提前收尾）。 */
        @Volatile private var resolvingStream = false

        /** 最近一次 GD 请求的诊断信息（请求 URL/HTTP 码/响应前 200 字）。 */
        @Volatile var lastDiagnostic: String = ""
            private set

        /**
         * Cloudflare 拦截冷却：403 Just a moment 多为 VPN 出口 IP 被标记，
         * 继续请求只会加重风控。冷却 60s 内直连不再发请求，只试代理兜底；
         * 代理也失败则 60s 内直接报错，不连环 hammering。
         */
        @Volatile private var directBlockedUntil = 0L
        @Volatile private var proxyFailedUntil = 0L

        // 内存缓存：key=完整参数串。直链签名过期快，只短缓存 3 分钟；
        // 搜索 10 分钟；歌词/封面 24 小时（另有磁盘缓存）。
        private val memCache = HashMap<String, Pair<Long, String>>()

        // 自有 Cloudflare Pages 代理兜底（正式站优先，预览站备选）。
        // 契约：GET /api/proxy?url=<enc>&referer=<enc>，来源校验要求
        // Referer 主机与站点一致；目标白名单含 music-api.gdstudio.xyz。
        // 实测（2026-12-16）：校验可过，但 GD 对 CF 出口回 429，成功率
        // 不保证，只作兜底尝试一次。
        private val PROXY_HOSTS = listOf(
            "flyme-music.pages.dev",
            "flyme-music-preview.pages.dev",
        )
    }

    private fun ttlMs(params: Map<String, String>): Long = when (params["types"]) {
        "url" -> 3 * 60_000L
        "search" -> 10 * 60_000L
        else -> 24 * 3600_000L // lyric / pic
    }

    private fun cacheKey(params: Map<String, String>): String =
        params.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" }

    private fun diskFile(key: String): File? {
        val dir = cacheDir ?: return null
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir, hash)
    }

    private fun readCache(params: Map<String, String>): String? {
        val key = cacheKey(params)
        val now = System.currentTimeMillis()
        synchronized(memCache) {
            memCache[key]?.let { (exp, text) -> if (exp > now) return text }
        }
        // 直链不落盘（签名过期快）；搜索/歌词/封面读磁盘
        if (params["types"] == "url") return null
        val f = diskFile(key) ?: return null
        return try {
            if (!f.exists()) null
            else {
                val raw = f.readText()
                val nl = raw.indexOf('\n')
                val exp = raw.substring(0, nl).toLong()
                if (exp > now) raw.substring(nl + 1).also {
                    synchronized(memCache) { memCache[key] = exp to it }
                } else null
            }
        } catch (_: Exception) { null }
    }

    private fun writeCache(params: Map<String, String>, text: String) {
        val key = cacheKey(params)
        val exp = System.currentTimeMillis() + ttlMs(params)
        synchronized(memCache) {
            if (memCache.size > 400) memCache.clear()
            memCache[key] = exp to text
        }
        if (params["types"] == "url") return
        try { diskFile(key)?.writeText("$exp\n$text") } catch (_: Exception) { }
    }

    private fun isCloudflareBlock(code: Int, text: String): Boolean =
        (code == 403 || code == 503) &&
            (text.contains("Just a moment", true) ||
                text.contains("cf-challenge", true) ||
                text.contains("challenges.cloudflare.com", true))

    /** 校验响应是可用 JSON；detail 型明确拒绝抛 IllegalStateException。 */
    private fun validateJson(text: String): String? {
        val trimmed = text.trim()
        if (!trimmed.startsWith("[") && !trimmed.startsWith("{")) return null
        if (trimmed.startsWith("{")) {
            val detail = try { JSONObject(trimmed).optString("detail") } catch (_: Exception) { "" }
            if (detail.isNotBlank()) throw IllegalStateException(detail)
        }
        return text
    }

    /** 经自有 Pages 代理转发一次 GD 请求；成功返回 JSON 文本，失败 null。 */
    private suspend fun callViaProxy(url: String): String? {
        for (host in PROXY_HOSTS) {
            val proxyUrl = "https://$host/api/proxy?url=${Http.enc(url)}" +
                "&referer=${Http.enc("https://music.gdstudio.xyz/")}"
            val (code, text) = gate.withPermit {
                Http.getDiag(proxyUrl, headers = Http.GD_HEADERS + ("Referer" to "https://$host/"))
            }
            lastDiagnostic = "GET $url\n(via proxy $host) HTTP $code\n" + text.take(200)
            if (code in 200..299) {
                try { validateJson(text)?.let { return it } } catch (e: IllegalStateException) { throw e }
            }
            // 正式站被限流/拦截才试预览站；其余情况不连环请求
            if (code != 429 && code != 403 && code != 503) break
        }
        return null
    }

    /**
     * GD 调用：缓存 → 直连（浏览器头）→ 被 Cloudflare 拦/限流进冷却并
     * 试代理兜底 → 人话报错。普通网络错误重试一次。
     */
    private suspend fun call(params: Map<String, String>): String {
        readCache(params)?.let { return it }
        val qs = params.entries.joinToString("&") { "${it.key}=${Http.enc(it.value)}" }
        val sep = if (base().contains("?")) "&" else "?"
        val url = base() + sep + qs
        val now = System.currentTimeMillis()

        if (now < directBlockedUntil) {
            // 冷却中：不再直连；代理刚失败过也不再试，直接人话报错
            if (now < proxyFailedUntil) {
                lastDiagnostic = "GET $url\nCloudflare 拦截冷却中，未发请求"
                throw GdBlockedException()
            }
            callViaProxy(url)?.let { writeCache(params, it); return it }
            proxyFailedUntil = System.currentTimeMillis() + 60_000
            throw GdBlockedException()
        }

        var lastError: Exception? = null
        repeat(2) { attempt ->
            val sem = if (params["types"] == "pic") picGate else gate
            val (code, text) = sem.withPermit { Http.getDiag(url, headers = Http.GD_HEADERS) }
            lastDiagnostic = "GET $url\nHTTP $code\n" + text.take(200)
            if (isCloudflareBlock(code, text) || code == 429) {
                lastDiagnostic = "GET $url\nHTTP $code（Cloudflare 拦截）\n" + text.take(200)
                directBlockedUntil = System.currentTimeMillis() + 60_000
                callViaProxy(url)?.let { writeCache(params, it); return it }
                proxyFailedUntil = System.currentTimeMillis() + 60_000
                throw GdBlockedException()
            }
            if (code in 200..299) {
                validateJson(text)?.let { writeCache(params, it); return it }
                lastError = IllegalStateException("接口返回了非 JSON 内容")
            } else {
                lastError = Http.HttpException(code, "HTTP $code")
            }
            if (attempt == 0) delay(700)
        }
        throw IllegalStateException("GD 接口请求失败：${lastError?.message ?: "网络异常"}")
    }

    suspend fun search(source: String, query: String, page: Int = 1, count: Int = 30): List<Track> {
        // 音源开关：关掉的音源不参与搜索（设置→音源可重新开启）
        if (!sourceEnabled(source)) {
            throw IllegalStateException(
                "「${Track.SOURCE_LABELS[source] ?: source}」音源已在设置中关闭"
            )
        }
        // 自有服务器优先：配了地址先走自有（按所选音源），失败/空结果
        // 回落下面现有 GD/官方链路；酷狗等独占音源无回落，空即空、错即报错。
        if (source in GoMusicApi.GO_ONLY_SOURCES && !goEnabled) {
            throw IllegalStateException("本地音乐服务启动中，稍后再试")
        }
        // 搜索回落链：本地Go/自有 → 官方（自带封面，搜索场景提前）
        // → Meting → GD；健康度排序、失败换下一个。
        val candidates = mutableListOf<Channel>()
        if (goEnabled && source in GoMusicApi.SOURCES) candidates += goChannel
        if (source in listOf("netease", "qq")) candidates += Channel.OFFICIAL
        if (MetingApi.supports(source)) candidates += Channel.METING
        if (source in listOf("netease", "joox")) candidates += Channel.GD
        if (candidates.isEmpty()) {
            throw IllegalStateException("该音源已下线，请用网易云/QQ/Joox")
        }
        var lastError: Exception? = null
        for (channel in ChannelHealth.ordered(
            candidates.enabledOnly(), mapOf(Channel.OFFICIAL to -2),
        )) {
            val started = System.currentTimeMillis()
            try {
                val result = when (channel) {
                    Channel.LOCAL_GO, Channel.REMOTE_GO ->
                        goMusic!!.search(source, query)
                            .drop((page - 1).coerceAtLeast(0) * count).take(count)
                    Channel.OFFICIAL -> if (source == "qq") {
                        ExtraApi.searchQq(query, page, count)
                    } else {
                        NeteaseApi().searchSongs(query, page, count)
                    }
                    Channel.METING -> MetingApi.search(source, query)
                        .drop((page - 1).coerceAtLeast(0) * count).take(count)
                    Channel.GD -> gdSearch(source, query, page, count)
                    else -> emptyList()
                }
                ChannelHealth.record(
                    channel, result.isNotEmpty(), System.currentTimeMillis() - started,
                )
                if (result.isNotEmpty()) return result
            } catch (e: Exception) {
                lastError = e
                ChannelHealth.record(
                    channel, false, System.currentTimeMillis() - started, isBlocked(e),
                )
            }
        }
        if (source in GoMusicApi.GO_ONLY_SOURCES) {
            throw IllegalStateException("搜索失败：${lastError?.message ?: "无结果"}")
        }
        return emptyList()
    }

    private suspend fun gdSearch(
        source: String, query: String, page: Int, count: Int,
    ): List<Track> {
        val text = call(mapOf(
            "types" to "search", "source" to source, "name" to query,
            "count" to count.toString(), "pages" to page.toString(),
        ))
        val arr = try { JSONArray(text) } catch (e: Exception) {
            throw IllegalStateException("搜索结果解析失败")
        }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            val name = o.optString("name")
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            // artist 可能是数组也可能是字符串；id 可能是数字也可能是字符串
            val artists = when (val a = o.opt("artist")) {
                is JSONArray -> a.toStringList().filter { it.isNotBlank() }
                is String -> listOf(a).filter { it.isNotBlank() }
                else -> emptyList()
            }
            Track(
                id = id, name = name,
                artists = artists,
                album = o.optString("album"), source = o.optString("source", source).ifBlank { source },
                picId = o.optString("pic_id"),
                // 取直链必须用 url_id（歌曲 id），pic_id 是封面 id，误用恒返回空 url
                urlId = o.optString("url_id").ifBlank { id },
                lyricId = o.optString("lyric_id").ifBlank { id },
            )
        }
    }

    /**
     * 取播放直链。失败抛 IllegalStateException 并写明原因，
     * 调用方直接把 message 给用户看。
     */
    suspend fun streamUrl(track: Track, br: Int): String {
        if (track.localUri.isNotBlank()) return track.localUri
        resolvingStream = true
        try { return streamUrlInner(track, br) } finally { resolvingStream = false }
    }

    private val goChannel: Channel
        get() = if (goMusic?.isLocal == true) Channel.LOCAL_GO else Channel.REMOTE_GO

    private fun isBlocked(e: Exception): Boolean =
        e is GdBlockedException ||
            (e.message?.contains("403") == true) ||
            (e.message?.contains("429") == true)

    /**
     * 直链统一回落链（健康度自适应排序，见 SourceRouter）：
     * 本地Go/自有服务器 → Meting（网易/QQ，有 FLAC）→ GD（网易/Joox）
     * → 跨源匹配兜底。失败自动换下一个，被拦进冷却跳过。
     */
    private suspend fun streamUrlInner(track: Track, br: Int): String {
        val candidates = mutableListOf<Channel>()
        if (goEnabled && track.source in GoMusicApi.SOURCES) candidates += goChannel
        if (MetingApi.supports(track.source)) candidates += Channel.METING
        if (track.source in listOf("netease", "joox")) candidates += Channel.GD
        for (channel in ChannelHealth.ordered(candidates.enabledOnly())) {
            val started = System.currentTimeMillis()
            try {
                val url = when (channel) {
                    Channel.LOCAL_GO, Channel.REMOTE_GO -> goMusic!!.streamUrl(track, br)
                    Channel.METING -> MetingApi.streamUrl(track, br)
                    Channel.GD -> gdStreamUrl(track.source, track.urlId, br)
                        ?: throw IllegalStateException("GD 空直链")
                    else -> throw IllegalStateException("不支持的通道")
                }
                ChannelHealth.record(channel, true, System.currentTimeMillis() - started)
                return url
            } catch (e: Exception) {
                ChannelHealth.record(
                    channel, false, System.currentTimeMillis() - started, isBlocked(e),
                )
                // 继续换下一个通道，不再因 GD 被拦直接放弃
            }
        }
        // 本源全通道失败：跨源匹配兜底（QQ/已下线源经 Joox 再备网易；
        // 目标音源被用户关掉时不参与跨源回落）
        val started = System.currentTimeMillis()
        val cross = if (track.source in listOf("netease", "joox")) {
            val alt = if (track.source == "joox") "netease" else "joox"
            if (sourceEnabled(alt)) resolveViaSource(track, alt, br) else null
        } else {
            resolveViaJoox(track, br)
        }
        ChannelHealth.record(
            Channel.CROSS, cross != null, System.currentTimeMillis() - started,
        )
        return cross ?: throw IllegalStateException(
            "「${track.name}」暂无可播放链接（各通道均未返回，可能是版权下架）"
        )
    }

    /** GD types=url，码率逐档回落：请求值→320→192→128（只降不升，与网页版一致）。 */
    private suspend fun gdStreamUrl(source: String, urlId: String, br: Int): String? {
        val ladder = listOf(br, 320, 192, 128).filter { it in 1..br || it == br }
            .distinct().sortedDescending()
        for (candidate in ladder) {
            val text = try {
                call(mapOf(
                    "types" to "url", "source" to source,
                    "id" to urlId, "br" to candidate.toString(),
                ))
            } catch (e: GdBlockedException) { throw e
            } catch (e: Exception) { continue }
            val url = try { JSONObject(text).optString("url") } catch (e: Exception) { "" }
            if (url.isNotBlank()) return url
            // 空直链多为限流抽风：等一下同码率再试一次，再降档
            delay(900)
            val retryText = try {
                call(mapOf(
                    "types" to "url", "source" to source,
                    "id" to urlId, "br" to candidate.toString(),
                ))
            } catch (e: GdBlockedException) { throw e
            } catch (e: Exception) { continue }
            val retryUrl = try { JSONObject(retryText).optString("url") } catch (e: Exception) { "" }
            if (retryUrl.isNotBlank()) return retryUrl
        }
        return null
    }

    suspend fun picUrl(track: Track, size: Int = 500): String? {
        if (track.coverUrl.isNotBlank()) return track.coverUrl
        if (track.picId.startsWith("http")) return track.picId
        if (track.picId.isBlank() || track.source !in listOf("netease", "joox")) return null
        // 通道开关：GD 关了不走 GD 补封面，Meting 关了不走 Meting 兜底
        if (channelEnabled(Channel.GD)) {
            val text = try {
                call(mapOf(
                    "types" to "pic", "source" to track.source,
                    "id" to track.picId, "size" to size.toString(),
                ))
            } catch (e: Exception) { null }
            val url = text?.let {
                try { JSONObject(it).optString("url") } catch (e: Exception) { "" }
            } ?: ""
            if (url.isNotBlank()) return url
        }
        if (!channelEnabled(Channel.METING)) return null
        // GD 补不到封面时 Meting type=pic 兜底（网易）
        return try { MetingApi.picUrl(track) } catch (e: Exception) { null }
    }

    /**
     * 批量补封面：搜索结果缺 coverUrl 时用 pic_id 走 GD types=pic。
     * 按 source:picId 去重（同专辑只请求一次），并发 ≤3（GD 全局闸门
     * 实际 ≤2），结果走 call() 现有内存+磁盘缓存（24h）。补不到的
     * 保持空 coverUrl，UI 用取色渐变占位。最多补前 24 首，且走
     * picGate 低优先级闸门、播放直链解析中直接让路，绝不堵点播。
     */
    suspend fun fillCovers(tracks: List<Track>, size: Int = 300): List<Track> {
        val need = tracks.filter {
            it.coverUrl.isBlank() && it.picId.isNotBlank() &&
                !it.picId.startsWith("http") && it.source in listOf("netease", "joox")
        }.take(24)
        if (need.isEmpty()) return tracks
        val byPic = need.distinctBy { "${it.source}:${it.picId}" }
        val gate3 = Semaphore(3)
        val resolved = coroutineScope {
            byPic.map { t ->
                async {
                    gate3.withPermit {
                        if (resolvingStream) "${t.source}:${t.picId}" to null
                        else "${t.source}:${t.picId}" to (try { picUrl(t, size) } catch (e: Exception) { null })
                    }
                }
            }.awaitAll().toMap()
        }
        if (resolved.values.all { it.isNullOrBlank() }) return tracks
        return tracks.map { t ->
            if (t.coverUrl.isBlank()) {
                resolved["${t.source}:${t.picId}"]?.takeIf { it.isNotBlank() }
                    ?.let { t.copy(coverUrl = it) } ?: t
            } else t
        }
    }

    suspend fun lyric(track: Track): List<LyricLine> {
        // 歌词统一回落链：本地Go/自有 → Meting（网易/QQ）→ GD/官方
        if (track.source !in GoMusicApi.SOURCES && track.source !in listOf("netease", "joox", "qq")) {
            val match = matchInSource(track, "joox") ?: return emptyList()
            return lyric(match)
        }
        val candidates = mutableListOf<Channel>()
        if (goEnabled && track.source in GoMusicApi.SOURCES) candidates += goChannel
        if (MetingApi.supports(track.source)) candidates += Channel.METING
        candidates += if (track.source == "qq") Channel.OFFICIAL else Channel.GD
        for (channel in ChannelHealth.ordered(candidates.enabledOnly())) {
            val started = System.currentTimeMillis()
            val lines = try {
                when (channel) {
                    Channel.LOCAL_GO, Channel.REMOTE_GO -> goMusic!!.lyric(track)
                    Channel.METING -> MetingApi.lyric(track)
                    Channel.OFFICIAL -> ExtraApi.qqLyric(track.lyricId)
                    Channel.GD -> {
                        val text = call(
                            mapOf(
                                "types" to "lyric", "source" to track.source,
                                "id" to track.lyricId,
                            ),
                        )
                        val o = JSONObject(text)
                        parseLrc(o.optString("lyric"), o.optString("tlyric"))
                    }
                    else -> emptyList()
                }
            } catch (e: Exception) {
                ChannelHealth.record(
                    channel, false, System.currentTimeMillis() - started, isBlocked(e),
                )
                continue
            }
            ChannelHealth.record(
                channel, lines.isNotEmpty(), System.currentTimeMillis() - started,
            )
            if (lines.isNotEmpty()) return lines
        }
        return emptyList()
    }

    /** 在目标音源按歌名+歌手匹配同一首歌（同名优先，歌手命中加分）。 */
    private suspend fun matchInSource(track: Track, source: String): Track? {
        if (!sourceEnabled(source)) return null
        val query = track.name + " " + (track.artists.firstOrNull() ?: "")
        val results = try { search(source, query, 1, 8) } catch (e: Exception) { return null }
        if (results.isEmpty()) return null
        fun norm(s: String) = s.lowercase()
            .replace(Regex("[\\s()（）《》.,!?'\"-]"), "")
        val wantName = norm(track.name)
        val wantArtist = norm(track.artists.firstOrNull() ?: "")
        return results.maxByOrNull { r ->
            var score = 0
            if (norm(r.name) == wantName) score += 2
            else if (norm(r.name).contains(wantName) || wantName.contains(norm(r.name))) score += 1
            if (wantArtist.isNotBlank() && r.artists.any { norm(it).contains(wantArtist) || wantArtist.contains(norm(it)) }) score += 2
            score
        }?.takeIf { norm(it.name).contains(wantName) || wantName.contains(norm(it.name)) }
            ?: results.firstOrNull { norm(it.name) == wantName }
    }

    private suspend fun resolveViaSource(track: Track, source: String, br: Int): String? {
        val match = matchInSource(track, source) ?: return null
        if (goEnabled && channelEnabled(goChannel)) {
            try { return goMusic!!.streamUrl(match, br) } catch (e: Exception) { /* 回落 GD */ }
        }
        if (!channelEnabled(Channel.GD)) return null
        return gdStreamUrl(source, match.urlId, br)
    }

    /** QQ/已下线音源播放：按歌名+歌手在 Joox 重新匹配取直链（备网易）。 */
    private suspend fun resolveViaJoox(track: Track, br: Int): String? =
        resolveViaSource(track, "joox", br) ?: resolveViaSource(track, "netease", br)

    /** 搜索联想：用网易云 legacy 接口，原生直连。 */
    suspend fun suggestions(query: String): List<String> {
        val text = Http.getChecked(
            "https://music.163.com/api/search/suggest/web?s=${Http.enc(query)}&limit=8",
            mapOf("Referer" to "https://music.163.com"),
        )
        val result = JSONObject(text).optJSONObject("result") ?: return emptyList()
        val songs = result.optJSONArray("songs") ?: return emptyList()
        return (0 until songs.length()).map {
            val s = songs.getJSONObject(it)
            val ar = s.optJSONArray("artists")?.optJSONObject(0)?.optString("name") ?: ""
            if (ar.isBlank()) s.optString("name") else "${s.optString("name")} $ar"
        }
    }
}
