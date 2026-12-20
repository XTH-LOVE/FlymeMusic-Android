package com.xthlove.flymemusic.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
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
    /** 用户导入的 LX 自定义音源脚本；为空时不参与（测试/独立构造）。 */
    private val lx: com.xthlove.flymemusic.plugin.LxSourceManager? = null,
) {
    constructor(store: Store) : this(
        { store.gdApiBase }, store.gdCacheDir, GoMusicApi(store), store,
        com.xthlove.flymemusic.plugin.LxSourceManager.get(store.appContext),
    )

    private val goEnabled: Boolean get() = goMusic?.enabled == true

    /**
     * 本地 Go 服务按需拉起（2026-12-20 真机反馈修复）：旧逻辑
     * 先判 goEnabled（baseUrl 为空即未启用）直接报错，而拉起
     * 只发生在 GoMusicApi.getData 内部，酷狗/酷我/咪咕等
     * GO_ONLY 音源永远走不到 getData，服务永远启动不了，
     * 一直报「本地音乐服务启动中」。判启用前先拉起再判。
     */
    private suspend fun ensureGoStarted() {
        if (goMusic != null && !goEnabled) LocalGoServer.ensureStarted()
    }

    private fun sourceEnabled(source: String): Boolean =
        store?.isSourceEnabled(source) ?: true

    /** 通道开关：go/meting/gd/altare 可关；官方与跨源匹配不设开关。 */
    private fun channelEnabled(channel: Channel): Boolean = when (channel) {
        Channel.LOCAL_GO, Channel.REMOTE_GO -> store?.isChannelEnabled("go") ?: true
        Channel.METING -> store?.isChannelEnabled("meting") ?: true
        Channel.GD -> store?.isChannelEnabled("gd") ?: true
        Channel.ALTARE -> store?.isChannelEnabled("altare") ?: true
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
        /** 单曲直链整体解析截止（所有通道+跨源合计）。 */
        const val RESOLVE_DEADLINE_MS = 30_000L

        /** 软截止：已有暂存候选时超过此时长不再试新通道。 */
        private const val SOFT_DEADLINE_MS = 20_000L

        /** 新尝试启动截止：避免单次尝试跨过硬截止丢掉暂存。 */
        private const val HARD_ATTEMPT_DEADLINE_MS = 24_000L

        // 歌词统一缓存（所有通道结果，含官方 YRC/LX/Meting/Go）：
        // 旧版只有 GD call() 有缓存，官方/Meting/Go 每次切回都重请求，
        // GD 一超时整首歌词长时间空白。内存+磁盘 24h，空结果只记
        // 60s 负缓存防连环 hammering、到时自动重试。
        private val lyricMemCache = HashMap<String, Pair<Long, List<LyricLine>>>()
        private val lyricNegativeCache = HashMap<String, Long>()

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

    /**
     * 空结果判定：空数组 / 空直链 / 空封面 / 空歌词多为限流抽风或
     * 临时无数据，绝不能缓存——旧版把 {"url":""} 缓存 3 分钟，
     * 同码率重试直接命中缓存的空直链、切回来也一直空。
     */
    private fun isEmptyResult(params: Map<String, String>, text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isBlank() || trimmed == "[]" || trimmed == "{}") return true
        return try {
            when {
                trimmed.startsWith("[") -> JSONArray(trimmed).length() == 0
                trimmed.startsWith("{") -> {
                    val o = JSONObject(trimmed)
                    when (params["types"]) {
                        "url", "pic" -> o.optString("url").isBlank()
                        "lyric" -> o.optString("lyric").isBlank() &&
                            o.optString("tlyric").isBlank()
                        "search" -> o.length() == 0
                        else -> false
                    }
                }
                else -> true
            }
        } catch (_: Exception) { true }
    }

    private fun readCache(params: Map<String, String>): String? {
        val key = cacheKey(params)
        val now = System.currentTimeMillis()
        synchronized(memCache) {
            memCache[key]?.let { (exp, text) ->
                if (exp > now && !isEmptyResult(params, text)) return text
                memCache.remove(key) // 过期/历史空结果一律淘汰，不再命中
            }
        }
        // 直链不落盘（签名过期快）；搜索/歌词/封面读磁盘
        if (params["types"] == "url") return null
        val f = diskFile(key) ?: return null
        return try {
            if (!f.exists()) null
            else {
                val raw = BoundedIo.readFileTextCapped(f, BoundedIo.MAX_TEXT_BYTES)
                    ?: return null
                val nl = raw.indexOf('\n')
                val exp = raw.substring(0, nl).toLong()
                val body = raw.substring(nl + 1)
                if (exp > now && !isEmptyResult(params, body)) body.also {
                    synchronized(memCache) { memCache[key] = exp to it }
                } else {
                    // 历史版本落盘的空结果删掉，下次真请求
                    try { f.delete() } catch (_: Exception) { }
                    null
                }
            }
        } catch (_: Exception) { null }
    }

    private fun writeCache(params: Map<String, String>, text: String) {
        if (isEmptyResult(params, text)) return // 空结果不缓存（见 isEmptyResult）
        val key = cacheKey(params)
        val exp = System.currentTimeMillis() + ttlMs(params)
        synchronized(memCache) {
            if (memCache.size > 400) memCache.clear()
            memCache[key] = exp to text
        }
        if (params["types"] == "url") return
        try { diskFile(key)?.writeText("$exp\n$text") } catch (_: Exception) { }
    }

    /** 失效一条缓存（试听/无效直链被拒后调用，不许重试再命中）。 */
    private fun evictCache(params: Map<String, String>) {
        val key = cacheKey(params)
        synchronized(memCache) { memCache.remove(key) }
        try { diskFile(key)?.delete() } catch (_: Exception) { }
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
    private suspend fun callViaProxy(url: String, timeoutMs: Int = 15_000): String? {
        for (host in PROXY_HOSTS) {
            val proxyUrl = "https://$host/api/proxy?url=${Http.enc(url)}" +
                "&referer=${Http.enc("https://music.gdstudio.xyz/")}"
            val (code, text) = gate.withPermit {
                Http.getDiag(proxyUrl, timeoutMs = timeoutMs, headers = Http.GD_HEADERS + ("Referer" to "https://$host/"))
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
     * 自有后端调用（2026-12-20 接入）：https://xth-altare.go.altare.global/music/api
     * 协议兼容 GD（types=search|lyric|pic，source=netease|qq|kuwo）。
     * 只接搜索/歌词/封面备用：新加坡出口 types=url 网易/酷我直链实测
     * 为空（地区限制），播放直链绝不走这里，继续走现有通道。
     * 不走 GD 代理/冷却/并发闸门，不写 GD params 缓存（防污染），
     * 歌词由 lyric() 统一缓存兜住；搜索/封面结果不缓存，量小可接受。
     */
    private suspend fun altareCall(
        params: Map<String, String>,
        timeoutMs: Int = 8_000,
    ): String {
        val qs = params.entries.joinToString("&") { "${it.key}=${Http.enc(it.value)}" }
        val url = "https://xth-altare.go.altare.global/music/api?$qs"
        val (code, text) = Http.getDiag(url, timeoutMs = timeoutMs)
        lastDiagnostic = "GET $url\nHTTP $code\n" + text.take(200)
        if (code !in 200..299) {
            throw IllegalStateException("自有后端请求失败：HTTP $code")
        }
        return validateJson(text)
            ?: throw IllegalStateException("自有后端返回了非 JSON 内容")
    }

    /**
     * GD 调用：缓存 → 直连（浏览器头）→ 被 Cloudflare 拦/限流进冷却并
     * 试代理兜底 → 人话报错。普通网络错误重试一次。
     */
    private suspend fun call(
        params: Map<String, String>,
        timeoutMs: Int = 15_000,
        attempts: Int = 2,
        allowProxy: Boolean = true,
    ): String {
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
            if (allowProxy) {
                callViaProxy(url, timeoutMs)?.let { writeCache(params, it); return it }
                proxyFailedUntil = System.currentTimeMillis() + 60_000
            }
            throw GdBlockedException()
        }

        var lastError: Exception? = null
        repeat(attempts.coerceAtLeast(1)) { attempt ->
            val sem = if (params["types"] == "pic") picGate else gate
            val (code, text) = sem.withPermit {
                Http.getDiag(url, timeoutMs = timeoutMs, headers = Http.GD_HEADERS)
            }
            lastDiagnostic = "GET $url\nHTTP $code\n" + text.take(200)
            if (isCloudflareBlock(code, text) || code == 429) {
                lastDiagnostic = "GET $url\nHTTP $code（Cloudflare 拦截）\n" + text.take(200)
                directBlockedUntil = System.currentTimeMillis() + 60_000
                if (allowProxy) {
                    callViaProxy(url, timeoutMs)?.let { writeCache(params, it); return it }
                }
                proxyFailedUntil = System.currentTimeMillis() + 60_000
                throw GdBlockedException()
            }
            if (code in 200..299) {
                validateJson(text)?.let { writeCache(params, it); return it }
                lastError = IllegalStateException("接口返回了非 JSON 内容")
            } else {
                lastError = Http.HttpException(code, "HTTP $code")
            }
            if (attempt < attempts - 1) delay(700)
        }
        throw IllegalStateException("GD 接口请求失败：${lastError?.message ?: "网络异常"}")
    }

    suspend fun search(source: String, query: String, page: Int = 1, count: Int = 30): List<Track> {
        // LX 子源搜索（source=lx:<脚本id>:<键>）：标准 LX 脚本无
        // search 动作，宿主按子源平台搜曲库、脚本负责取链（见
        // LxSourceManager.searchBySourceId）。用户已在音源管理里
        // 逐平台开关子源，故宿主搜索绕过平台/通道开关——酷狗/酷我/
        // 咪咕平台默认关闭时，LX 子源仍应能搜。
        if (source.startsWith("lx:")) {
            val manager = lx ?: throw IllegalStateException("自定义音源不可用")
            return manager.searchBySourceId(source, query, page, count) { platform ->
                searchPlatform(platform, query, page, count, bypassToggles = true)
            }
        }
        return searchPlatform(source, query, page, count, bypassToggles = false)
    }

    private suspend fun searchPlatform(
        source: String,
        query: String,
        page: Int,
        count: Int,
        bypassToggles: Boolean,
    ): List<Track> {
        // 音源开关：关掉的音源不参与搜索（设置→音源可重新开启）
        if (!bypassToggles && !sourceEnabled(source)) {
            throw IllegalStateException(
                "「${Track.SOURCE_LABELS[source] ?: source}」音源已在设置中关闭"
            )
        }
        // 自有服务器优先：配了地址先走自有（按所选音源），失败/空结果
        // 回落下面现有 GD/官方链路；酷狗等独占音源无回落，空即空、错即报错。
        if (source in GoMusicApi.SOURCES) ensureGoStarted()
        if (source in GoMusicApi.GO_ONLY_SOURCES && !goEnabled) {
            throw IllegalStateException(
                "本地音乐服务启动失败" +
                    (LocalGoServer.lastError.takeIf { it.isNotBlank() }
                        ?.let { "：$it" } ?: "，稍后再试"),
            )
        }
        // 搜索回落链：本地Go/自有 → 官方（自带封面，搜索场景提前）
        // → Meting → GD；健康度排序、失败换下一个。
        val candidates = mutableListOf<Channel>()
        if (goEnabled && source in GoMusicApi.SOURCES) candidates += goChannel
        if (source in listOf("netease", "qq")) candidates += Channel.OFFICIAL
        if (MetingApi.supports(source)) candidates += Channel.METING
        if (source in listOf("netease", "joox")) candidates += Channel.GD
        // 自有后端搜索备用（只 netease/qq，不借此复活 kuwo 平台搜索）
        if (source in listOf("netease", "qq")) candidates += Channel.ALTARE
        if (candidates.isEmpty()) {
            throw IllegalStateException("该音源已下线，请用网易云/QQ/Joox")
        }
        var lastError: Exception? = null
        val orderedCandidates = ChannelHealth.ordered(
            if (bypassToggles) candidates else candidates.enabledOnly(),
            mapOf(Channel.OFFICIAL to -2),
        )
        for (channel in orderedCandidates) {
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
                    Channel.ALTARE -> altareSearch(source, query, page, count)
                    else -> emptyList()
                }
                ChannelHealth.record(
                    channel, result.isNotEmpty(), System.currentTimeMillis() - started,
                )
                if (result.isNotEmpty()) return result
            } catch (e: CancellationException) {
                throw e // 切歌取消：不记失败、不再试下一通道占配额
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
        return parseGdSearch(text, source)
    }

    /** 自有后端搜索：协议与 GD 一致，解析共用 parseGdSearch。 */
    private suspend fun altareSearch(
        source: String, query: String, page: Int, count: Int,
    ): List<Track> {
        val text = altareCall(mapOf(
            "types" to "search", "source" to source, "name" to query,
            "count" to count.toString(), "pages" to page.toString(),
        ))
        return parseGdSearch(text, source)
    }

    private fun parseGdSearch(text: String, source: String): List<Track> {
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
    suspend fun streamUrl(
        track: Track,
        br: Int,
        onProgress: ((String) -> Unit)? = null,
        excludeUrls: Set<String> = emptySet(),
    ): String {
        if (track.localUri.isNotBlank()) {
            // 本地文件已删/为空（file:// 可直接验）：不把坏路径交给播放器
            // 干等报错，有在线身份就回落在线源；纯本地歌明确报错。
            val localFile = if (track.localUri.startsWith("file://")) {
                try { File(java.net.URI(track.localUri)) } catch (_: Exception) { null }
            } else null
            if (localFile == null || (localFile.exists() && localFile.length() > 0)) {
                return track.localUri
            }
            if (track.source == "local") {
                throw IllegalStateException("本地文件已损坏或被删除，无法播放")
            }
            // 落到下面在线解析（streamUrlInner 不看 localUri）
        }
        resolvingStream = true
        try {
            onProgress?.invoke("正在解析播放链接…")
            // 整体解析截止在 streamUrlInner 内执行：超时也要先
            // 捞暂存候选兜底，不能把已拿到的可播链一起丢掉报错。
            return streamUrlInner(track, br, onProgress, excludeUrls)
        } finally { resolvingStream = false }
    }

    private val goChannel: Channel
        get() = if (goMusic?.isLocal == true) Channel.LOCAL_GO else Channel.REMOTE_GO

    private fun isBlocked(e: Exception): Boolean =
        e is GdBlockedException ||
            (e.message?.contains("403") == true) ||
            (e.message?.contains("429") == true)

    /**
     * LX 子源曲目（source=lx:<脚本id>:<键>）的平台回落形态：
     * 脚本取链/歌词/封面失败后，按子源平台（wy→netease 等）
     * 还原成平台曲目走内置通道。旧逻辑拿 lx: 来源去匹配通道，
     * 一个候选都选不上，只能跨源 Joox 兜底，脚本一失败就播不了。
     */
    private fun platformTrack(track: Track): Track {
        val (_, key) = com.xthlove.flymemusic.plugin.LxProtocol
            .parseLxTrackSource(track.source) ?: return track
        val platform = try {
            if (track.extra.isNotBlank()) {
                JSONObject(track.extra).optString("flymePlatform")
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }.ifBlank {
            com.xthlove.flymemusic.plugin.LxProtocol.platformOfKey(key) ?: ""
        }
        if (platform.isBlank()) return track
        var fb = track.copy(source = platform)
        if (platform == "qq") {
            // LX·QQ 回落必须保留 mid：QQ 内置通道（Meting/Go/
            // 歌词）认的是 songmid（urlId），数字 songid 拿去
            // 取链恒失败。mid 可能只在 extra.songmid 里（脚本
            // 搜索结果），urlId 为空/占位 "0" 时从 extra 补回，
            // 并把 songmid 写回 extra 供 Go 通道透传。
            val extraObj = try {
                if (track.extra.isNotBlank()) JSONObject(track.extra)
                else JSONObject()
            } catch (_: Exception) { JSONObject() }
            val mid = listOf(
                track.urlId, extraObj.optString("songmid"),
                track.lyricId, track.id,
            ).firstOrNull { it.isNotBlank() && it != "0" } ?: ""
            if (mid.isNotBlank()) {
                if (extraObj.optString("songmid").isBlank()) {
                    extraObj.put("songmid", mid)
                }
                fb = fb.copy(
                    urlId = mid,
                    lyricId = fb.lyricId.takeIf {
                        it.isNotBlank() && it != "0"
                    } ?: mid,
                    extra = extraObj.toString(),
                )
            }
        }
        return fb
    }

    /** 解析过程中的暂存候选（可疑/未验证/探测被拒）与试听痕迹。 */
    private class ResolveState(
        val excludeUrls: Set<String> = emptySet(),
        val onProgress: ((String) -> Unit)? = null,
    ) {
        val stash = mutableListOf<Triple<StreamCandidate, StreamClassification, StreamProbe?>>()
        /** 试听池：主池全空时最后一搏（见 StreamGuard.pickBest）。 */
        val previewStash = mutableListOf<Triple<StreamCandidate, StreamClassification, StreamProbe?>>()
        var sawPreview = false
        var lastError: Exception? = null
        var durationMs: Long = 0
        /** 请求档码率上限（只降不升）：声明码率超限的候选拒绝。 */
        var maxKbps: Int = Int.MAX_VALUE
    }

    /**
     * 试一组候选（某通道的音质阶梯）：逐个产出→探测→判定。
     * 整曲立即返回；试听/无效记失败并继续换档；可疑/未验证
     * 先暂存、继续找整曲（软截止后停，暂存兜底）。
     * 通道健康度按阶段结果记一次，不按档位连环扣分。
     *
     * [stopOnPlayableStash] 只给 LX 阶段：LX 是用户选定/启用的
     * 首选音源，拿到超档完整版或可疑（探测已证是音频、只是
     * 时长证据不足）候选即视为 LX 成功，立即停下由调用方采用
     * 暂存，不再试其余 LX 档位/脚本，更不跑内置通道。未验证/
     * 探测被拒证据太弱，仍继续试其余 LX 候选找可验证的，
     * LX 阶梯跑完后由调用方优先采用暂存（见 resolveCandidates）。
     */
    private suspend fun tryAttempts(
        attempts: List<suspend () -> StreamCandidate?>,
        durationMs: Long,
        channel: Channel?,
        startedAt: Long,
        state: ResolveState,
        stopOnPlayableStash: Boolean = false,
        stageBudgetMs: Long = 12_000L,
        attemptCapMs: Long = 9_000L,
    ): String? {
        val stageStarted = System.currentTimeMillis()
        var stageFailed = false
        var stageBlocked = false
        for (attempt in attempts) {
            // 通道级预算：单个慢通道（GD types=url 实测可挂满
            // 15s、本地 Go 30s、LX 脚本 15s×多档）不许吃光
            // 30s 总截止，后面的 Meting/GD 快速通道必须轮得到。
            // 旧版只有总截止，慢通道串行叠加后整单超时、
            // 所有音源都播不了，就是这个根因。
            if (System.currentTimeMillis() - stageStarted > stageBudgetMs) break
            val elapsed = System.currentTimeMillis() - startedAt
            // 软截止：已有暂存可用就别再耗；无暂存也别逼近
            // 30s 硬截止（超时会把暂存一起丢掉变报错）。
            if (elapsed > SOFT_DEADLINE_MS && state.stash.isNotEmpty()) break
            if (elapsed > HARD_ATTEMPT_DEADLINE_MS) break
            // 单次尝试预算封顶：LX 单脚本可跑 15 秒，若在总预算
            // 后段才启动，旧版会跨过 30 秒硬截止、整单超时把
            // 已暂存的可播候选一起丢掉。按剩余预算截断本次
            // 尝试（留 1.5 秒收尾），超时只废这一档、暂存保留。
            val budgetMs = minOf(
                RESOLVE_DEADLINE_MS - elapsed - 1_500, attemptCapMs,
            )
            if (budgetMs <= 0) break
            val probed = try {
                withTimeoutOrNull(budgetMs) {
                    val c = attempt() ?: return@withTimeoutOrNull null
                    c.channel = channel
                    val pr = c.preProbe ?: Http.probeStream(c.url)
                    if (pr != null && pr.status in 200..299 &&
                        pr.finalUrl.isNotBlank()
                    ) {
                        c.url = pr.finalUrl
                    }
                    c to pr
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.lastError = e
                stageFailed = true
                if (isBlocked(e)) stageBlocked = true
                continue
            }
            if (probed == null) {
                // 尝试超时/无候选：记失败继续下一档，不丢暂存
                stageFailed = true
                continue
            }
            val (candidate, probe) = probed
            if (candidate.url in state.excludeUrls) {
                // 重试不许拿回同一条已确认播坏/试听的链
                candidate.onRejected?.invoke(StreamVerdict.INVALID)
                stageFailed = true
                state.onProgress?.invoke("上一条链接不可用，正在换一条…")
                continue
            }
            if (candidate.declaredKbps > state.maxKbps) {
                // 超请求档不硬拒：LX/QQ 常只回 320k/无损完整版，
                // 硬拒会把非网易源整批杀掉（周杰伦回归）。记罚分，
                // 暂存择优时请求档内优先，实在只有它也播。
                candidate.penalty = 1
            }
            state.onProgress?.invoke("已拿到${candidate.label}链接，正在校验完整版…")
            val cls = StreamGuard.classify(durationMs, candidate, probe)
            when (cls.verdict) {
                StreamVerdict.FULL -> {
                    if (candidate.penalty > 0) {
                        // 超档完整版先暂存，继续找请求档内整曲；
                        // LX 阶段例外：已是完整版，暂存即成功，
                        // 不为省一点码率再跑别的档位/通道（周杰伦
                        // 回归：超档罚分暂存后跑完所有内置才播）。
                        state.stash += Triple(candidate, cls, probe)
                        if (stopOnPlayableStash) break
                        continue
                    }
                    candidate.onAccepted?.invoke()
                    if (channel != null) {
                        ChannelHealth.record(
                            channel, true,
                            System.currentTimeMillis() - stageStarted,
                        )
                    }
                    return candidate.url
                }
                StreamVerdict.PREVIEW, StreamVerdict.INVALID -> {
                    if (cls.verdict == StreamVerdict.PREVIEW) {
                        state.sawPreview = true
                        state.previewStash += Triple(candidate, cls, probe)
                    }
                    // 试听/无效链失效缓存，绝不让重试再命中它
                    candidate.onRejected?.invoke(cls.verdict)
                    stageFailed = true
                    state.onProgress?.invoke(
                        if (cls.verdict == StreamVerdict.PREVIEW) {
                            "${candidate.label}只有试听片段，正在换源找完整版…"
                        } else {
                            "${candidate.label}链接无效，正在换一个…"
                        },
                    )
                }
                StreamVerdict.SUSPECT, StreamVerdict.UNKNOWN,
                StreamVerdict.PROBE_BLOCKED -> {
                    state.stash += Triple(candidate, cls, probe)
                    // LX 可疑候选（已证是音频）即成功采用，不再
                    // 加载别的音源；未验证/探测被拒先试完其余
                    // LX 候选，阶梯结束仍优先于内置（见上）。
                    if (stopOnPlayableStash &&
                        cls.verdict == StreamVerdict.SUSPECT
                    ) break
                }
            }
        }
        if (channel != null && stageFailed &&
            state.stash.none { it.first.channel == channel }
        ) {
            ChannelHealth.record(
                channel, false,
                System.currentTimeMillis() - stageStarted, stageBlocked,
            )
        }
        return null
    }

    /**
     * 直链统一回落链（健康度自适应排序，见 SourceRouter）+
     * 试听防线（见 StreamGuard）：LX 独占首选（成功含暂存
     * 可播即采用、不碰其他通道，全失败才回落）→ 本地Go/自有
     * → Meting → GD → 跨源匹配。每条候选都过时长校验；
     * 试听自动换档/换通道/换跨源（跨源不再等本源全失败，
     * 本源只有试听时也走跨源找整曲，如 QQ→Joox）。
     * 只有可疑候选时用最可信的可疑；全链只有试听时试听池
     * 最后一搏并如实提示。
     */
    private suspend fun streamUrlInner(
        track: Track,
        br: Int,
        onProgress: ((String) -> Unit)?,
        excludeUrls: Set<String>,
    ): String {
        val startedAt = System.currentTimeMillis()
        val state = ResolveState(excludeUrls, onProgress)
        state.durationMs = track.durationMs
        state.maxKbps = if (br >= 999) 900 else br
        // 总预算到点先捞暂存：旧版 withTimeoutOrNull 包在外层，
        // 超时直接报错，已暂存的可播候选（LX 慢脚本后段才
        // 拿到等）全丢。取消在途尝试后用最可信暂存兜底。
        val resolved = withTimeoutOrNull(RESOLVE_DEADLINE_MS) {
            resolveCandidates(track, br, startedAt, state)
        }
        if (resolved != null) return resolved
        pickBestStash(state, startedAt)?.let { return it }
        throw IllegalStateException(
            "「${track.name}」解析超时（${RESOLVE_DEADLINE_MS / 1000} 秒），" +
                "网络或音源不稳定，稍后重试或换一首",
        )
    }

    private suspend fun resolveCandidates(
        track: Track,
        br: Int,
        startedAt: Long,
        state: ResolveState,
    ): String {
        var durationMs = state.durationMs
        val fb = platformTrack(track)
        if (durationMs <= 0) durationMs = fb.durationMs
        state.durationMs = durationMs

        // 音源顺序（用户纠正）：用什么搜的就先用什么播。
        // LX 子源搜的歌先 LX；网易/QQ/Joox 等平台搜的歌先
        // 该平台内置通道，失败/只有试听再回落 LX，最后跨源。
        // LX 不再无条件最高独占——旧逻辑所有歌先跑 LX 慢脚本，
        // 吃光预算后内置快速通道轮不到，全部播不了。
        suspend fun lxStage(): String? {
            val manager = lx ?: return null
            state.onProgress?.invoke("正在用自定义音源解析…")
            val lxAttempts = withTimeoutOrNull(6_000L) {
                manager.musicUrlCandidates(track, br)
            } ?: emptyList()
            if (lxAttempts.isEmpty()) return null
            tryAttempts(
                lxAttempts, durationMs, null, startedAt, state,
                stopOnPlayableStash = true,
                stageBudgetMs = 16_000L,
                // 聚合脚本逐后端串行试错，wy 实测 12 秒才成功
                // （2026-12-20 用户脚本 Node 实测）；旧单次上限
                // 9 秒到点取消，脚本永远差一口气、表现为全失败
                attemptCapMs = 14_000L,
            )?.let { return it }
            // 只采用 LX 自己的暂存（channel==null），不抢先
            // 采用内置暂存跳过后面的跨源找完整版
            val lxStash = state.stash.filter { it.first.channel == null }
            val best = StreamGuard.pickBest(
                lxStash, emptyList(), state.durationMs, state.excludeUrls,
            )
            if (best != null && !best.second) {
                best.first.onAccepted?.invoke()
                return best.first.url
            }
            return null
        }

        suspend fun builtinStage(): String? {
            val label = Track.SOURCE_LABELS[fb.source] ?: fb.source
            state.onProgress?.invoke("正在用${label}音源解析…")
            if (fb.source in GoMusicApi.SOURCES) ensureGoStarted()
            val candidates = mutableListOf<Channel>()
            if (goEnabled && fb.source in GoMusicApi.SOURCES) {
                candidates += goChannel
            }
            if (MetingApi.supports(fb.source)) candidates += Channel.METING
            if (fb.source in listOf("netease", "joox")) {
                candidates += Channel.GD
            }
            for (channel in ChannelHealth.ordered(candidates.enabledOnly())) {
                val attempts = when (channel) {
                    Channel.LOCAL_GO, Channel.REMOTE_GO ->
                        goMusic!!.streamCandidates(fb, br)
                    Channel.METING -> MetingApi.streamCandidates(fb, br)
                    Channel.GD -> gdCandidates(fb.source, fb.urlId, br)
                    else -> emptyList()
                }
                tryAttempts(attempts, durationMs, channel, startedAt, state)
                    ?.let { return it }
            }
            return null
        }

        val searchedViaLx = track.source.startsWith("lx:")
        val firstStage = if (searchedViaLx) lxStage() else builtinStage()
        if (firstStage != null) return firstStage
        state.onProgress?.invoke(
            if (searchedViaLx) {
                "自定义音源未拿到可用链接，正在回落内置音源…"
            } else {
                "本源未拿到完整版，正在回落自定义音源…"
            },
        )
        val secondStage = if (searchedViaLx) builtinStage() else lxStage()
        if (secondStage != null) return secondStage

        // 跨源匹配找整曲（2026-12-20 扩围：旧版只试 joox/netease，
        // 周杰伦等版权歌网易只有翻唱、QQ 只有试听，酷我/酷狗/咪咕
        // 明明有完整版却不在名单里，永远播不了）。顺序
        // joox→kuwo→kugou→migu→qq→netease，排除本源自身；
        // 未开启的源不参与（下方 sourceEnabled 检查）。酷狗/酷我/
        // 咪咕靠本地 Go 搜索，Go 没起来时 matchInSource 吞错
        // 返回 null 继续下一个源，不中断整条跨源链；总预算/
        // 软截止逻辑不变，源多了也不会拖过解析截止。
        val crossSources = listOf(
            "joox", "kuwo", "kugou", "migu", "qq", "netease",
        ).filter { it != fb.source }
        for (alt in crossSources) {
            if (!sourceEnabled(alt)) continue
            val elapsed = System.currentTimeMillis() - startedAt
            if (elapsed > SOFT_DEADLINE_MS && state.stash.isNotEmpty()) break
            if (elapsed > HARD_ATTEMPT_DEADLINE_MS) break
            val match = matchInSource(fb, alt) ?: continue
            // 原曲时长未知时借跨源匹配的时长，结尾复核暂存候选
            if (durationMs <= 0 && match.durationMs > 0) {
                durationMs = match.durationMs
                state.durationMs = durationMs
            }
            state.onProgress?.invoke(
                "本源暂无完整版，正在跨源（${Track.SOURCE_LABELS[alt] ?: alt}）找…",
            )
            val crossDurationMs = durationMs
            val attempts = mutableListOf<suspend () -> StreamCandidate?>()
            if (goEnabled && channelEnabled(goChannel) &&
                alt in GoMusicApi.SOURCES
            ) {
                attempts += goMusic!!.streamCandidates(match, br)
            }
            if (channelEnabled(Channel.METING) && MetingApi.supports(alt)) {
                attempts += MetingApi.streamCandidates(match, br)
            }
            // GD 只支持 netease/joox，酷我/酷狗/咪咕/QQ 跨源
            // 只走 Go/Meting，不拿 GD 去打不支持的源
            if (channelEnabled(Channel.GD) &&
                alt in listOf("netease", "joox")
            ) {
                attempts += gdCandidates(alt, match.urlId, br)
            }
            tryAttempts(
                attempts, crossDurationMs, Channel.CROSS, startedAt, state,
            )?.let { return it }
        }
        pickBestStash(state, startedAt)?.let { return it }
        // LX 全失败时把每个脚本的失败原因带进报错（2026-12-20
        // 诊断增强），不再只给笼统失败
        val lxDetail = lx?.lastMusicUrlFailures()
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("；", prefix = "。LX 音源：")
            ?: ""
        if (state.sawPreview) {
            throw IllegalStateException(
                "「${track.name}」各音源只返回试听片段，已换源仍无完整版，" +
                    "稍后重试或换一首$lxDetail",
            )
        }
        throw IllegalStateException(
            "「${track.name}」暂无可播放链接（各通道均未返回，可能是版权下架）" +
                (state.lastError?.message?.let { "：$it" } ?: "") + lxDetail,
        )
    }

    /**
     * 无整曲时用最可信的暂存（可疑 > 未验证 > 探测被拒，同级
     * 估算时长更长优先）；试听/无效/已排除的坏链永不采用。
     * 时长后补齐时复核暂存：当初因时长未知判可疑的 60s 片段，
     * 此时能确认为试听的直接剔除。总预算超时也走这里兜底。
     */
    private fun pickBestStash(
        state: ResolveState,
        startedAt: Long,
        allowPreview: Boolean = true,
    ): String? {
        val (candidate, isPreview) = StreamGuard.pickBest(
            state.stash, state.previewStash, state.durationMs, state.excludeUrls,
        ) ?: return null
        // LX 阶段判定成功时不许拿试听池充数：只有试听说明 LX
        // 未成功，须回落内置找完整版（试听最后一搏在全链末尾）。
        // 此时不触发 onAccepted/进度，候选原样保留在池中。
        if (isPreview && !allowPreview) return null
        if (isPreview) {
            state.onProgress?.invoke("各音源暂无完整版，先播试听片段，稍后可重试换完整版")
        }
        candidate.onAccepted?.invoke()
        candidate.channel?.let { channel ->
            ChannelHealth.record(
                channel, !isPreview, System.currentTimeMillis() - startedAt,
            )
        }
        return candidate.url
    }

    /**
     * GD types=url 候选（码率逐档回落：请求值→320→192→128，
     * 只降不升）。响应 JSON 带 size/br（实测整曲 size 与时长
     * 吻合），一并交给 StreamGuard 判试听；旧代码只取 url
     * 把 size/br 丢掉。被判试听/无效时失效该参数的内存缓存，
     * 不让 3 分钟缓存把试听链再喂回来。
     */
    private fun gdCandidates(
        source: String,
        urlId: String,
        br: Int,
    ): List<suspend () -> StreamCandidate?> {
        val ladder = listOf(br, 320, 192, 128).filter { it in 1..br || it == br }
            .distinct().sortedDescending()
        return ladder.map { candidateBr ->
            suspend {
                val params = mapOf(
                    "types" to "url", "source" to source,
                    "id" to urlId, "br" to candidateBr.toString(),
                )
                // GD types=url 实测可挂满超时：单次 8s、不重试、
                // 不走慢代理，空/超时立刻降档或换 Meting/Go，
                // 不再同档连打两次把总预算吃光
                val text = call(
                    params, timeoutMs = 8_000, attempts = 1,
                    allowProxy = false,
                )
                val obj = try { JSONObject(text) } catch (e: Exception) { null }
                val url = obj?.optString("url") ?: ""
                if (url.isBlank()) throw IllegalStateException("GD 空直链")
                StreamCandidate(
                    url = url,
                    label = "GD·${candidateBr}k",
                    declaredKbps = obj?.optInt("br")?.takeIf { it > 0 }
                        ?: candidateBr,
                    declaredBytes = obj?.optLong("size") ?: 0,
                    onRejected = { evictCache(params) },
                )
            }
        }
    }

    suspend fun picUrl(track: Track, size: Int = 500): String? {
        if (track.coverUrl.isNotBlank()) return track.coverUrl
        if (track.picId.startsWith("http")) return track.picId
        // 用户导入的 LX 音源优先级最高：先问脚本，拿不到再走 GD/Meting
        lx?.tryPic(track)?.let { return it }
        // LX 子源曲目还原平台形态（wy→netease 等）再补封面
        val fb = platformTrack(track)
        if (fb.picId.isBlank() || fb.source !in listOf("netease", "joox")) {
            return null
        }
        // 通道开关：GD 关了不走 GD 补封面，Meting 关了不走 Meting 兜底
        if (channelEnabled(Channel.GD)) {
            val text = try {
                call(mapOf(
                    "types" to "pic", "source" to fb.source,
                    "id" to fb.picId, "size" to size.toString(),
                ))
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { null }
            val url = text?.let {
                try { JSONObject(it).optString("url") } catch (e: Exception) { "" }
            } ?: ""
            if (url.isNotBlank()) return url
        }
        if (fb.source == "netease" && channelEnabled(Channel.ALTARE)) {
            // 自有后端封面备用（GD 失败后、Meting 兜底前）
            val text = try {
                altareCall(mapOf(
                    "types" to "pic", "source" to fb.source,
                    "id" to fb.picId, "size" to size.toString(),
                ), timeoutMs = 6_000)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { null }
            val url = text?.let {
                try { JSONObject(it).optString("url") } catch (e: Exception) { "" }
            } ?: ""
            if (url.isNotBlank()) return url
        }
        if (channelEnabled(Channel.METING)) {
            // GD 补不到封面时 Meting type=pic 兜底（网易）
            try {
                MetingApi.picUrl(fb)?.let { return it }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { /* 封面补不到用渐变占位 */ }
        }
        return null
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
                        else "${t.source}:${t.picId}" to (try { picUrl(t, size) }
                            catch (e: CancellationException) { throw e }
                            catch (e: Exception) { null })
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

    private fun lyricCacheKey(fb: Track): String =
        "lyric-cache:v1:${fb.source}:${fb.lyricId}:${fb.name}:" +
            (fb.artists.firstOrNull() ?: "")

    private fun readLyricCache(fb: Track): List<LyricLine>? {
        val key = lyricCacheKey(fb)
        val now = System.currentTimeMillis()
        synchronized(lyricMemCache) {
            lyricMemCache[key]?.let { (exp, lines) ->
                if (exp > now && lines.isNotEmpty()) return lines
                lyricMemCache.remove(key)
            }
        }
        val f = diskFile(key) ?: return null
        return try {
            if (!f.exists()) null
            else {
                val raw = BoundedIo.readFileTextCapped(f, BoundedIo.MAX_TEXT_BYTES)
                    ?: return null
                val nl = raw.indexOf('\n')
                val exp = raw.substring(0, nl).toLong()
                if (exp <= now) { try { f.delete() } catch (_: Exception) { }; null }
                else {
                    val arr = JSONArray(raw.substring(nl + 1))
                    val lines = (0 until arr.length()).map { i ->
                        val o = arr.getJSONObject(i)
                        val wordsArr = o.optJSONArray("w")
                        LyricLine(
                            timeMs = o.optLong("t"),
                            text = o.optString("text"),
                            translation = o.optString("tr"),
                            words = if (wordsArr == null) emptyList() else
                                (0 until wordsArr.length()).map { j ->
                                    val w = wordsArr.getJSONObject(j)
                                    LyricWord(w.optLong("s"), w.optLong("d"), w.optString("x"))
                                },
                            romaji = o.optString("ro"),
                        )
                    }.filter { it.text.isNotBlank() || it.words.isNotEmpty() }
                    lines.takeIf { it.isNotEmpty() }?.also {
                        synchronized(lyricMemCache) { lyricMemCache[key] = exp to it }
                    }
                }
            }
        } catch (_: Exception) { null }
    }

    private fun writeLyricCache(fb: Track, lines: List<LyricLine>) {
        if (lines.isEmpty()) return
        val key = lyricCacheKey(fb)
        val exp = System.currentTimeMillis() + 24 * 3600_000L
        synchronized(lyricMemCache) {
            if (lyricMemCache.size > 200) lyricMemCache.clear()
            lyricMemCache[key] = exp to lines
            lyricNegativeCache.remove(key)
        }
        try {
            val arr = JSONArray(lines.map { line ->
                JSONObject()
                    .put("t", line.timeMs).put("text", line.text)
                    .put("tr", line.translation).put("ro", line.romaji)
                    .put("w", JSONArray(line.words.map { w ->
                        JSONObject().put("s", w.startMs).put("d", w.durMs).put("x", w.text)
                    }))
            })
            diskFile(key)?.writeText("$exp\n$arr")
        } catch (_: Exception) { }
    }

    /**
     * 歌词回落链（超时修复，2026-12-19 用户报 GD types=lyric
     * HTTP -1 timeout）：旧版各通道串行且超时叠加——网易官方
     * 20s+20s、LX 无上限、Go 30s、Meting 12s、GD 15s×2 次
     * +代理 15s×2，GD 并发闸门排队还不计时，整链最长能拖
     * 一分多钟才放弃，期间歌词一直空白。
     * 现在：统一缓存先行；每通道硬超时（官方/LX/Meting/Go
     * 4–6s、GD 6s 单次不走代理）；整链 18s 总截止；任一
     * 通道超时立即换备用通道，不重试同一坏通道；全失败记
     * 60s 负缓存。调用方异步执行，失败只空歌词、不卡播放。
     */
    suspend fun lyric(track: Track): List<LyricLine> {
        // LX 子源曲目还原平台形态走平台歌词（标准脚本无 lyric 动作）
        val fb = platformTrack(track)
        readLyricCache(fb)?.let { return it }
        val key = lyricCacheKey(fb)
        synchronized(lyricNegativeCache) {
            val until = lyricNegativeCache[key] ?: 0L
            if (until > System.currentTimeMillis()) return emptyList()
        }
        val deadline = System.currentTimeMillis() + 18_000L
        suspend fun bounded(
            budgetMs: Long,
            block: suspend () -> List<LyricLine>,
        ): List<LyricLine> {
            val remain = deadline - System.currentTimeMillis()
            if (remain <= 0) return emptyList()
            return try {
                withTimeoutOrNull(minOf(budgetMs, remain)) { block() }
                    ?: emptyList()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
        fun hit(lines: List<LyricLine>): List<LyricLine>? =
            lines.takeIf { it.isNotEmpty() }?.also { writeLyricCache(fb, it) }

        // 网易云官方 lyric/v1 优先：YRC 逐字+翻译+罗马音一次拿全，
        // 6s 不回来立刻换 LX/Meting/GD，不再等满 20s+20s
        if (fb.source == "netease" && fb.lyricId.isNotBlank()) {
            hit(bounded(6_000) { NeteaseApi().lyricYrc(fb.lyricId) })
                ?.let { return it }
        }
        // 用户导入的 LX 音源：4s 上限，脚本卡住不拖整链
        lx?.let { manager ->
            hit(bounded(4_000) { manager.tryLyric(track) })?.let { return it }
        }
        if (fb.source !in GoMusicApi.SOURCES &&
            fb.source !in listOf("netease", "joox", "qq")
        ) {
            val remain = deadline - System.currentTimeMillis()
            val jooxTrack = if (remain <= 0) null else try {
                withTimeoutOrNull(minOf(6_000L, remain)) {
                    matchInSource(fb, "joox")
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            if (jooxTrack == null) {
                synchronized(lyricNegativeCache) {
                    lyricNegativeCache[key] = System.currentTimeMillis() + 60_000L
                }
                return emptyList()
            }
            return lyric(jooxTrack)
        }
        if (fb.source in GoMusicApi.SOURCES) ensureGoStarted()
        val candidates = mutableListOf<Channel>()
        if (goEnabled && fb.source in GoMusicApi.SOURCES) candidates += goChannel
        if (MetingApi.supports(fb.source)) candidates += Channel.METING
        candidates += if (fb.source == "qq") Channel.OFFICIAL else Channel.GD
        // 自有后端歌词备用（netease/qq/kuwo；joox 后端不支持）
        if (fb.source in listOf("netease", "qq", "kuwo")) candidates += Channel.ALTARE
        for (channel in ChannelHealth.ordered(candidates.enabledOnly())) {
            if (System.currentTimeMillis() >= deadline) break
            val started = System.currentTimeMillis()
            val budget = when (channel) {
                Channel.GD -> 7_000L
                else -> 6_000L
            }
            var failed = false
            val lines = bounded(budget) {
                try {
                    when (channel) {
                        Channel.LOCAL_GO, Channel.REMOTE_GO -> goMusic!!.lyric(fb)
                        Channel.METING -> MetingApi.lyric(fb)
                        Channel.OFFICIAL -> ExtraApi.qqLyric(fb.lyricId)
                        Channel.ALTARE -> {
                            val text = altareCall(mapOf(
                                "types" to "lyric", "source" to fb.source,
                                "id" to fb.lyricId,
                            ), timeoutMs = 6_000)
                            val o = JSONObject(text)
                            parseLrc(o.optString("lyric"), o.optString("tlyric"))
                        }
                        Channel.GD -> {
                            // GD 歌词单次 6s、不重试、不走慢代理：
                            // 超时立即换 Meting/Go/官方备用，不 hammering
                            val text = call(
                                mapOf(
                                    "types" to "lyric", "source" to fb.source,
                                    "id" to fb.lyricId,
                                ),
                                timeoutMs = 6_000,
                                attempts = 1,
                                allowProxy = false,
                            )
                            val o = JSONObject(text)
                            parseLrc(o.optString("lyric"), o.optString("tlyric"))
                        }
                        else -> emptyList()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    ChannelHealth.record(
                        channel, false,
                        System.currentTimeMillis() - started, isBlocked(e),
                    )
                    emptyList()
                }
            }
            if (!failed) {
                ChannelHealth.record(
                    channel, lines.isNotEmpty(),
                    System.currentTimeMillis() - started,
                )
            }
            hit(lines)?.let { return it }
        }
        synchronized(lyricNegativeCache) {
            if (lyricNegativeCache.size > 200) lyricNegativeCache.clear()
            lyricNegativeCache[key] = System.currentTimeMillis() + 60_000L
        }
        return emptyList()
    }

    /**
     * 在目标音源按歌名+歌手匹配同一首歌。歌手必命中、时长过
     * 阈值才算同一首：旧版歌手只加分不设门槛、时长完全不看，
     * 同名不同歌手/不同版本（Live 时长差一分钟）也会被当
     * 跨源整曲播出去，听感就是播错歌。宁可匹配不到报错，
     * 不拿错歌兜底。
     */
    private suspend fun matchInSource(track: Track, source: String): Track? {
        if (!sourceEnabled(source)) return null
        val query = track.name + " " + (track.artists.firstOrNull() ?: "")
        val results = try { search(source, query, 1, 8) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { return null }
        if (results.isEmpty()) return null
        fun norm(s: String) = s.lowercase()
            .replace(Regex("[\\s()（）《》.,!?'\"-]"), "")
        fun artistParts(t: Track): List<String> = t.artists
            .flatMap { it.split("/", "&", "、", ",", "feat.", "Feat.") }
            .map { norm(it) }.filter { it.isNotBlank() }
        val wantName = norm(track.name)
        val wantArtists = artistParts(track)
        // 歌手别名归一：周杰伦=Jay Chou 等版权歌跨源写法不一，
        // 严格必命中会把正确完整版全拦下。
        val aliases = mapOf(
            "jaychou" to "周杰伦", "周杰倫" to "周杰伦",
            "jjlin" to "林俊杰", "林俊傑" to "林俊杰",
            "easonchan" to "陈奕迅", "陳奕迅" to "陈奕迅",
            "gem" to "邓紫棋", "鄧紫棋" to "邓紫棋",
            "jolin" to "蔡依林", "蔡依林" to "蔡依林",
            "mayday" to "五月天", "五月天" to "五月天",
        )
        fun canon(a: String) = aliases[a] ?: a
        fun artistHit(r: Track): Boolean {
            if (wantArtists.isEmpty()) return true // 原曲无歌手数据时无从校验
            val got = artistParts(r).map { canon(it) }
            return wantArtists.map { canon(it) }.any { w ->
                got.any { g -> g == w || g.contains(w) || w.contains(g) }
            }
        }
        fun durationOk(r: Track): Boolean {
            if (track.durationMs <= 0 || r.durationMs <= 0) return true
            val diff = kotlin.math.abs(track.durationMs - r.durationMs)
            // 阈值：8 秒或曲长 6% 取大者（各源时长口径差几秒
            // 正常，Live/伴奏/剪辑版差几十秒必须拦下）
            return diff <= maxOf(8_000L, track.durationMs * 6 / 100)
        }
        fun versionTags(t: Track): Set<String> {
            val text = norm(t.name + " " + t.album)
            return listOf(
                "live", "remix", "伴奏", "纯音乐", "instrumental",
                "acoustic", "demo", "重录", "翻唱", "现场", "演唱会",
            ).filter { it in text }.toSet()
        }
        val wantTags = versionTags(track)
        fun nameOk(r: Track): Boolean {
            val name = norm(r.name)
            return name == wantName || name.contains(wantName) ||
                wantName.contains(name)
        }
        // 第一梯队严格（歌手+时长+版本）；全空时第二梯队放宽
        // 时长到 25 秒/12%、版本标签只拦伴奏/翻唱——宁可播
        // 同歌不同剪辑，也不能跨源整批匹配不到全播不了。
        val strict = results.filter { r ->
            nameOk(r) && artistHit(r) && durationOk(r) &&
                versionTags(r) == wantTags
        }
        val pool = strict.ifEmpty {
            results.filter { r ->
                val diff = kotlin.math.abs(track.durationMs - r.durationMs)
                nameOk(r) && artistHit(r) &&
                    (track.durationMs <= 0 || r.durationMs <= 0 ||
                        diff <= maxOf(25_000L, track.durationMs * 12 / 100)) &&
                    versionTags(r).none { it in setOf("伴奏", "翻唱", "instrumental") }
            }
        }
        return pool
            .maxByOrNull { r ->
                var score = 0
                if (norm(r.name) == wantName) score += 4
                if (track.durationMs > 0 && r.durationMs > 0) {
                    val diffSec = kotlin.math.abs(
                        track.durationMs - r.durationMs,
                    ) / 1000
                    score += (10 - diffSec).coerceAtLeast(0).toInt()
                }
                score
            }
    }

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
