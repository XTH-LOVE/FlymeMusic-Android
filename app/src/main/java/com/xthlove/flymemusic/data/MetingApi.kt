package com.xthlove.flymemusic.data

import org.json.JSONArray

/**
 * qijieya Meting 备用端点（https://api.qijieya.cn/meting/）。
 * 参数：server=netease/tencent、type=search/url/pic/lrc/song/playlist、id、br。
 * 实测（2026-12-16）：网易 type=url&br=320 返回 302 到网易 CDN mp3，
 * br=2000 返回 FLAC 无损直链；QQ search 正常、type=url 返回 200；
 * 网易 search 海外 IP 返回 []（地域过滤，国内可能正常）。
 * 用作 GD 被 Cloudflare 拦/限流/空直链时的备用通道（见 GdApi 回落链）。
 */
object MetingApi {
    private const val BASE = "https://api.qijieya.cn/meting/"

    private fun serverOf(source: String): String? = when (source) {
        "netease" -> "netease"
        "qq" -> "tencent"
        else -> null
    }

    fun supports(source: String): Boolean = serverOf(source) != null

    /** br 映射：999 无损档→2000 FLAC，其余原样（320/192/128）。 */
    private fun metingBr(br: Int): Int = if (br >= 999) 2000 else br

    /**
     * 直链候选（码率阶梯）：type=url 网易是 302 跳 CDN，QQ
     * 实测（2026-12-18）返回 HTTP 200 空 body（text/html）——
     * 旧代码把「200 直出」当成功、把接口 URL 本身当直链返回
     * 并记通道成功，播放器必然失败且跨源 Joox 完整版永远
     * 轮不到。这里用 Range 探测跟随重定向拿到最终地址+
     * 总字节数一并交给 StreamGuard 判定：空 body/HTML 判
     * 无效继续降档/换源，真音频流（200 chunked）带探测
     * 结果暂存比对。QQ 的 id 用 songmid，网易用歌曲 id。
     */
    fun streamCandidates(
        track: Track,
        br: Int,
    ): List<suspend () -> StreamCandidate?> {
        val server = serverOf(track.source) ?: return emptyList()
        val id = if (track.source == "qq") track.urlId.ifBlank { track.id }
            else track.urlId
        val ladder = listOf(metingBr(br), 320, 128).distinct()
            .filter { it <= metingBr(br) }
        return ladder.map { candidateBr ->
            suspend {
                val apiUrl = "$BASE?server=$server&type=url" +
                    "&id=${Http.enc(id)}&br=$candidateBr"
                val probe = Http.probeStream(apiUrl)
                    ?: throw IllegalStateException("Meting 探测失败")
                if (probe.status !in 200..299) {
                    throw IllegalStateException("Meting HTTP ${probe.status}")
                }
                StreamCandidate(
                    // 302 已跟随到 CDN 最终地址；200 流式则用接口地址
                    url = probe.finalUrl,
                    label = "Meting·${candidateBr}k",
                    declaredKbps = if (candidateBr >= 2000) 900 else candidateBr,
                    preProbe = probe,
                )
            }
        }
    }

    /** 取直链（无校验版，保留给非播放链路的简单调用方）。 */
    suspend fun streamUrl(track: Track, br: Int): String {
        var lastError: Exception? = null
        for (attempt in streamCandidates(track, br)) {
            try {
                return attempt()?.url
                    ?: throw IllegalStateException("Meting 未返回直链")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // 切歌取消不降档重试占配额
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException("Meting 未返回直链：${lastError?.message ?: "未知"}")
    }

    /** 歌词：type=lrc 返回 LRC 文本。 */
    suspend fun lyric(track: Track): List<LyricLine> {
        val server = serverOf(track.source) ?: return emptyList()
        val id = if (track.source == "qq") track.lyricId.ifBlank { track.urlId } else track.lyricId
        val text = Http.getChecked(
            "$BASE?server=$server&type=lrc&id=${Http.enc(id)}",
            timeoutMs = 6_000,
        )
        return parseLrc(text)
    }

    /** 封面：type=pic 302 到图片地址。 */
    suspend fun picUrl(track: Track): String? {
        val server = serverOf(track.source) ?: return null
        val url = "$BASE?server=$server&type=pic&id=${Http.enc(track.id)}"
        val (code, location) = Http.headLocation(url)
        return when {
            code in 300..399 && location.startsWith("http") -> location
            code in 200..299 -> url
            else -> null
        }
    }

    /** 搜索：type=search&id=关键词。返回曲目 url/pic/lrc 为本接口二次链接。 */
    suspend fun search(source: String, query: String): List<Track> {
        val server = serverOf(source) ?: return emptyList()
        val text = Http.getChecked(
            "$BASE?server=$server&type=search&id=${Http.enc(query)}",
            timeoutMs = 15_000,
        )
        val arr = try { JSONArray(text) } catch (e: Exception) { return emptyList() }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name").ifBlank { o.optString("title") }
            if (name.isBlank()) return@mapNotNull null
            // 二次链接里抠原始 id：...&id=xxx&...；抠不到用链接本身占位
            fun idFrom(link: String): String =
                Regex("[?&]id=([^&]+)").find(link)?.groupValues?.get(1) ?: ""
            val rawId = idFrom(o.optString("url")).ifBlank { o.optString("id") }
            if (rawId.isBlank()) return@mapNotNull null
            val artist = o.optString("artist").ifBlank { o.optString("author") }
            Track(
                id = rawId, name = name,
                artists = listOf(artist).filter { it.isNotBlank() },
                album = o.optString("album"),
                source = source,
                picId = rawId, urlId = rawId, lyricId = rawId,
                coverUrl = o.optString("pic").takeIf { it.startsWith("http") } ?: "",
            )
        }
    }
}
