package com.xthlove.flymemusic.data

import com.xthlove.flymemusic.ai.YearPersonaData
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import kotlin.math.roundToInt

/**
 * 听歌足迹分享链接（0.4.0 方案 D）：年度报告 / 音乐人格摘要
 * 编码进官网落地页链接，朋友点开就能看足迹卡，不用先装 App。
 *
 * 三种链接（与统一分享深链对照表同一口径，见 ui/UnifiedShare.kt）：
 * - 官网长链（默认，离线生成、不上传任何数据）：
 *   https://flyme-music-android.pages.dev/share.html#d=<base64url(JSON)>
 *   摘要放在 URL 片段（# 后）里，浏览器请求落地页时不会把片段
 *   发给服务器，不进服务器日志；只有拿到链接的人能解出摘要。
 *   没装 App 的朋友点开直接在网页看足迹卡。
 * - App 深链：flymemusic://footprint?d=<同一份摘要>（口令形
 *   flymemusic://footprint?c=<6 位口令>），已装 App 点开在
 *   App 内看足迹卡；官网形 https://flyme-music-android.pages.dev
 *   /footprint?d= 同样命中（落地页拉起 App）。
 * - 口令短链（用户主动点「生成短链口令」才走网络）：
 *   https://flyme-music-android.pages.dev/share/<6 位口令>
 *   同一份摘要存官网 KV 30 天后自动过期（/api/share），落地页
 *   按口令取回展示。生成失败如实报错并回落长链，不假装成功。
 *
 * 隐私口径：
 * - 只编码用户在预览面板里逐项确认过的摘要字段（白名单见
 *   [summaryJson]），不含账号、密钥、设备标识、播放明细；
 * - 昵称默认隐藏，用户打开开关并填写才进链接（App 本身无账号，
 *   昵称只是这次分享的手写署名，不落盘）；
 * - 数据全部来自 [YearPersonaData] 真实统计（时长为真实聆听
 *   分钟数，旧记录为曲长估算，与统计页/人格长图同口径），
 *   数据不足时上层直接提示、不生成链接，绝不编造。
 */
object FootprintShare {

    /** 与 TogetherDeepLink.SITE / AppUpdate.OFFICIAL_SITE 同一官网。 */
    const val SITE = "https://flyme-music-android.pages.dev"

    /** 短链口令格式（与一起听同字母表：去掉易混的 I/L/O/0/1）。 */
    private val CODE_RE = Regex("^[ABCDEFGHJKMNPQRSTUVWXYZ23456789]{6}$")

    /** 用户在预览面板确认的分享选项；默认隐藏昵称、展示喜好与时段。 */
    data class Options(
        val showNickname: Boolean = false,
        val nickname: String = "",
        val showFavorites: Boolean = true,
        val showPeriods: Boolean = true,
    )

    /**
     * 摘要 JSON（v1，白名单字段，落地页 share.html 与官网
     * /api/share 校验共用同一份定义，改字段须三处同步）：
     * v / period / nick? / plays / mins / days / songs / artists /
     * peakMonth / peakPlays / tag / evidence / tags[] /
     * topArtist{n,c}? / topSong{n,a,c}? / periods[4]?
     * （? = 用户关掉对应开关时整字段不出现，不是空值占位。）
     */
    fun summaryJson(data: YearPersonaData, options: Options): JSONObject {
        val json = JSONObject()
        json.put("v", 1)
        json.put("period", data.periodLabel.take(12))
        if (options.showNickname) {
            options.nickname.trim().take(16)
                .takeIf { it.isNotBlank() }
                ?.let { json.put("nick", it) }
        }
        json.put("plays", data.plays)
        // 真实聆听总分钟（四舍五入到分钟）；落地页按 mins/60 显示小时
        json.put("mins", (data.totalMs / 60_000.0).roundToInt())
        json.put("days", data.activeDays)
        json.put("songs", data.distinctSongs)
        json.put("artists", data.distinctArtists)
        json.put("peakMonth", data.peakMonth)
        json.put("peakPlays", data.peakMonthPlays)
        json.put("tag", data.mainTag.name.take(12))
        json.put("evidence", data.mainTag.evidence.take(60))
        json.put(
            "tags",
            JSONArray(data.tags.drop(1).take(3).map { it.name.take(12) }),
        )
        if (options.showFavorites) {
            data.topArtists.firstOrNull()?.let { (name, count) ->
                json.put(
                    "topArtist",
                    JSONObject().put("n", name.take(40)).put("c", count),
                )
            }
            data.topSongs.firstOrNull()?.let { (name, artist, count) ->
                json.put(
                    "topSong",
                    JSONObject()
                        .put("n", name.take(40))
                        .put("a", artist.take(40))
                        .put("c", count),
                )
            }
        }
        if (options.showPeriods) {
            // 四时段占比整数百分比（清晨/午后/夜晚/深夜），
            // 与人格卡/长图同一 periodShares 口径；四舍五入后
            // 合计可能是 99~101，落地页按原值展示不凑整。
            json.put(
                "periods",
                JSONArray(data.periodShares.map { (it * 100).roundToInt() }),
            )
        }
        return json
    }

    /** 摘要 → base64url（无填充），与歌单分享同一编码套路。 */
    fun encodePayload(data: YearPersonaData, options: Options): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            summaryJson(data, options).toString().toByteArray(Charsets.UTF_8),
        )

    /** 长链：摘要只在片段里，不经服务器。 */
    fun longLink(payload: String): String = "$SITE/share.html#d=$payload"

    /** 口令短链（官网 worker /share/<口令> 跳落地页按口令取数）。 */
    fun shortLink(code: String): String = "$SITE/share/$code"

    /** App 深链（长链形）：已装 App 点开在 App 内看足迹卡。 */
    fun appLink(payload: String): String = "flymemusic://footprint?d=$payload"

    /** App 深链（口令形）：App 内按口令向官网取摘要再展示。 */
    fun appCodeLink(code: String): String = "flymemusic://footprint?c=$code"

    /**
     * 系统分享文案：链接之外把关键数字直接写进正文——官网新页
     * 还没部署、或对方浏览器打不开链接时，正文也能看清足迹，
     * 不只剩一个点不开的链接（降级说明见交付报告）。
     */
    fun shareText(
        data: YearPersonaData,
        options: Options,
        link: String,
        code: String = "",
        payload: String = "",
    ): String = buildString {
        val who = if (options.showNickname) {
            options.nickname.trim().take(16).ifBlank { "我" }
        } else {
            "我"
        }
        append("${who}的${data.periodLabel}听歌足迹 · Flyme Music\n")
        append("音乐人格：${data.mainTag.name}（${data.mainTag.evidence}）\n")
        append(
            "累计聆听约 ${data.hoursText} 小时 · ${data.plays} 次播放 · " +
                "活跃 ${data.activeDays} 天\n",
        )
        if (options.showFavorites) {
            data.topArtists.firstOrNull()?.let {
                append("最爱歌手：${it.first}（${it.second} 次）\n")
            }
            data.topSongs.firstOrNull()?.let {
                append("最常回放：《${it.first}》${it.second}（${it.third} 次）\n")
            }
        }
        append("点链接看完整足迹卡：$link")
        if (code.isNotBlank()) append("\n足迹口令：$code（30 天内有效）")
        // 已装 App 的朋友可走深链在 App 内看（同一份摘要）
        when {
            payload.isNotBlank() ->
                append("\n已装 Flyme Music 也可点：${appLink(payload)}")
            code.isNotBlank() ->
                append("\n已装 Flyme Music 也可点：${appCodeLink(code)}")
        }
    }


    // ---------------- 接收方：深链解析与口令取回 ----------------

    /** 解析出的足迹摘要（v1 白名单字段，与落地页 share.html 同口径）。 */
    data class Summary(
        val period: String,
        val nick: String,
        val plays: Int,
        val mins: Int,
        val days: Int,
        val songs: Int,
        val artists: Int,
        val peakMonth: Int,
        val peakPlays: Int,
        val tag: String,
        val evidence: String,
        val tags: List<String>,
        val topArtist: Pair<String, Int>?,
        val topSong: Triple<String, String, Int>?,
        val periods: List<Int>?,
    ) {
        val hoursText: String get() = "%.1f".format(mins / 60.0)
    }

    /** 足迹深链解析结果：summary 与 code 二选一（口令需再取数）。 */
    data class ParsedLink(val summary: Summary?, val code: String = "")

    private fun clampInt(v: Int, max: Int): Int = v.coerceIn(0, max)

    /** 摘要 payload → Summary；字段白名单+钳制，坏数据返回 null。 */
    fun decodePayload(payload: String): Summary? {
        if (payload.length < 20 || payload.length > 4000) return null
        return try {
            val json = JSONObject(
                String(
                    Base64.getUrlDecoder().decode(payload),
                    Charsets.UTF_8,
                ),
            )
            if (json.optInt("v") != 1) return null
            val tag = json.optString("tag").take(12)
            val plays = clampInt(json.optInt("plays"), 10_000_000)
            if (tag.isBlank() || plays <= 0) return null
            val tagsArr = json.optJSONArray("tags")
            val periodsArr = json.optJSONArray("periods")
            val topArtistObj = json.optJSONObject("topArtist")
            val topSongObj = json.optJSONObject("topSong")
            Summary(
                period = json.optString("period").take(12)
                    .ifBlank { "这一年" },
                nick = json.optString("nick").take(16),
                plays = plays,
                mins = clampInt(json.optInt("mins"), 10_000_000),
                days = clampInt(json.optInt("days"), 10_000),
                songs = clampInt(json.optInt("songs"), 1_000_000),
                artists = clampInt(json.optInt("artists"), 100_000),
                peakMonth = clampInt(json.optInt("peakMonth"), 12),
                peakPlays = clampInt(json.optInt("peakPlays"), 1_000_000),
                tag = tag,
                evidence = json.optString("evidence").take(60),
                tags = if (tagsArr == null) emptyList() else {
                    (0 until minOf(tagsArr.length(), 3)).map {
                        tagsArr.optString(it).take(12)
                    }.filter { it.isNotBlank() }
                },
                topArtist = topArtistObj?.optString("n")?.take(40)
                    ?.takeIf { it.isNotBlank() }?.let { name ->
                        name to clampInt(
                            topArtistObj.optInt("c"), 1_000_000,
                        )
                    },
                topSong = topSongObj?.optString("n")?.take(40)
                    ?.takeIf { it.isNotBlank() }?.let { name ->
                        Triple(
                            name,
                            topSongObj.optString("a").take(40),
                            clampInt(topSongObj.optInt("c"), 1_000_000),
                        )
                    },
                periods = if (periodsArr != null &&
                    periodsArr.length() == 4
                ) {
                    (0 until 4).map {
                        clampInt(periodsArr.optInt(it), 100)
                    }
                } else {
                    null
                },
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 解析足迹深链；不是足迹链接返回 null。兼容：
     * flymemusic://footprint?d= / ?c= / ?code=、
     * SITE/footprint?d= / ?c=、SITE/share.html#d= / #c=、
     * SITE/share/<口令>。
     */
    fun parseLink(uriText: String): ParsedLink? {
        val text = uriText.trim()
        val lower = text.lowercase()
        val isApp = lower.startsWith("flymemusic://footprint")
        val isWeb = lower.startsWith("$SITE/footprint") ||
            lower.startsWith("$SITE/share.html") ||
            lower.startsWith("$SITE/share/")
        if (!isApp && !isWeb) return null
        Regex("""[#?&]d=([A-Za-z0-9_-]+)""").find(text)?.let { m ->
            decodePayload(m.groupValues[1])?.let {
                return ParsedLink(summary = it)
            }
            return null
        }
        Regex("""[#?&](?:c|code)=([A-Za-z0-9]{6})""").find(text)?.let { m ->
            val code = m.groupValues[1].uppercase()
            if (CODE_RE.matches(code)) return ParsedLink(null, code)
        }
        Regex("""/share/([A-Za-z0-9]{6})(?:[/?#]|$)""").find(text)?.let { m ->
            val code = m.groupValues[1].uppercase()
            if (CODE_RE.matches(code)) return ParsedLink(null, code)
        }
        return null
    }

    /** 按口令向官网取摘要（30 天有效）；失败返回 null。 */
    suspend fun fetchByCode(code: String): Summary? {
        val normalized = code.trim().uppercase()
        if (!CODE_RE.matches(normalized)) return null
        return try {
            val resp = JSONObject(
                Http.get("$SITE/api/share?code=$normalized", timeoutMs = 12_000),
            )
            decodePayload(resp.optString("payload"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** 短链发布结果：code 非空即成功，error 为给用户看的真实原因。 */
    data class ShortLinkResult(val code: String?, val error: String = "")

    /**
     * 把同一份摘要发布到官网 /api/share 换 6 位口令（KV 存 30 天，
     * 不可覆盖、不可改，过期自动消失）。只在用户主动点
     * 「生成短链口令」时调用；失败返回原因，调用方回落长链。
     */
    suspend fun publishShortLink(payload: String): ShortLinkResult {
        return try {
            val body = JSONObject().put("payload", payload)
            val resp = JSONObject(
                Http.postJson("$SITE/api/share", body.toString(), timeoutMs = 12_000),
            )
            val code = resp.optString("code").uppercase()
            if (CODE_RE.matches(code)) {
                ShortLinkResult(code)
            } else {
                ShortLinkResult(
                    null,
                    when (resp.optString("error")) {
                        "kv_not_bound" -> "官网短链服务还没开通，先用长链分享"
                        "rate_limited" -> "生成太频繁，稍等一分钟再试，或先用长链"
                        "bad_payload" -> "摘要数据被官网拒绝，先用长链分享"
                        else -> "短链生成失败，先用长链分享"
                    },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ShortLinkResult(null, "网络不通，短链没生成，先用长链分享")
        }
    }
}
