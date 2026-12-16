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
     * 取直链：type=url 是 302 跳转，先探 Location 验证可用并拿到最终 CDN
     * 地址（ExoPlayer 本可跟随，但提前验证才能在回落链里判断成败）。
     * QQ 的 id 用 songmid（Track.urlId），网易用歌曲 id。
     */
    suspend fun streamUrl(track: Track, br: Int): String {
        val server = serverOf(track.source)
            ?: throw IllegalStateException("Meting 不支持音源 ${track.source}")
        val id = if (track.source == "qq") track.urlId.ifBlank { track.id } else track.urlId
        val ladder = listOf(metingBr(br), 320, 128).distinct()
            .filter { it <= metingBr(br) }
        var lastError: Exception? = null
        for (candidate in ladder) {
            val url = "$BASE?server=$server&type=url&id=${Http.enc(id)}&br=$candidate"
            try {
                val (code, location) = Http.headLocation(url)
                when {
                    code in 300..399 && location.startsWith("http") -> return location
                    code in 200..299 -> return url // QQ 实测 200 直出，交给播放器
                    else -> lastError = IllegalStateException("Meting HTTP $code")
                }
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
            timeoutMs = 12_000,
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
