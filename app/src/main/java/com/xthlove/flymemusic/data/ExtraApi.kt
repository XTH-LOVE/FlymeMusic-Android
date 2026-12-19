package com.xthlove.flymemusic.data

import org.json.JSONObject

/**
 * QQ 音源，原生直连（无 CORS 问题）：
 * 官方搜索/榜单/歌词，播放经 Joox 匹配（vkey 需登录/VIP，GD 也不支持 tencent 源）。
 * 酷我/B站/Hi歌已下线删除（GD kuwo 返回不支持、B站搜索返 HTML 被风控）。
 */
object ExtraApi {
    private const val QQ_REFERER = "https://y.qq.com/"
    private val qqHeaders = mapOf("Referer" to QQ_REFERER)

    // ---------- QQ ----------
    suspend fun searchQq(query: String, page: Int = 1, count: Int = 20): List<Track> {
        var text = ""
        for (attempt in 0..1) {
            text = try {
                Http.getChecked(
                    "https://c.y.qq.com/soso/fcgi-bin/search_for_qq_cp?w=${Http.enc(query)}" +
                        "&p=$page&n=$count&format=json",
                    qqHeaders,
                ).trimStart('\uFEFF')
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt == 1) throw IllegalStateException("QQ 搜索请求失败：${e.message}")
                ""
            }
            if (text.startsWith("{")) break
            if (attempt == 1) throw IllegalStateException("QQ 搜索无响应（接口可能限流，稍后再试）")
            kotlinx.coroutines.delay(600)
        }
        val list = JSONObject(text).optJSONObject("data")
            ?.optJSONObject("song")?.optJSONArray("list") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val d = list.getJSONObject(i)
            val mid = d.optString("songmid")
            if (mid.isBlank()) return@mapNotNull null
            val albummid = d.optString("albummid")
            Track(
                id = d.optLong("songid").takeIf { it > 0 }?.toString() ?: mid,
                name = d.optString("songname"),
                artists = d.optJSONArray("singer")?.let { arr ->
                    (0 until arr.length()).map { arr.getJSONObject(it).optString("name") }
                } ?: emptyList(),
                album = d.optString("albumname"),
                source = "qq",
                picId = albummid,
                urlId = mid, lyricId = mid,
                durationMs = d.optLong("interval") * 1000,
                coverUrl = if (albummid.isNotBlank())
                    "https://y.gtimg.cn/music/photo_new/T002R300x300M000$albummid.jpg" else "",
            )
        }
    }

    suspend fun qqLyric(mid: String): List<LyricLine> {
        val text = Http.get(
            "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=" +
                "${Http.enc(mid)}&format=json&nobase64=1&g_tk=5381",
            qqHeaders,
        ).trimStart('\uFEFF')
        val o = JSONObject(text)
        return parseLrc(o.optString("lyric"), o.optString("trans"))
    }

    val QQ_CHARTS = listOf(
        26 to "热歌榜", 27 to "新歌榜", 62 to "飙升榜", 67 to "听歌识曲榜",
        4 to "流行指数榜", 60 to "抖音热歌榜", 5 to "内地榜", 65 to "国风热歌榜",
        66 to "ACG新歌榜", 73 to "游戏音乐榜", 28 to "网络歌曲榜", 52 to "原创榜",
        63 to "DJ舞曲榜",
    )

    suspend fun qqToplists(): List<PlaylistSummary> = QQ_CHARTS.map { (topId, name) ->
        PlaylistSummary(topId.toString(), name, "", 0, 0, "QQ 音乐官方榜单", "qq")
    }

    suspend fun qqChartDetail(topId: String): Pair<PlaylistSummary, List<Track>> {
        val text = Http.get(
            "https://c.y.qq.com/v8/fcg-bin/fcg_v8_toplist_cp.fcg?tpl=3&page=detail&type=top&topid=$topId",
            qqHeaders,
        ).trimStart('\uFEFF')
        val json = JSONObject(text)
        val songlist = json.optJSONArray("songlist")
            ?: throw IllegalStateException("QQ 榜单数据缺失")
        val tracks = (0 until songlist.length()).mapNotNull { i ->
            val d = songlist.getJSONObject(i).optJSONObject("data") ?: return@mapNotNull null
            val mid = d.optString("songmid")
            if (mid.isBlank()) return@mapNotNull null
            val albummid = d.optString("albummid")
            Track(
                id = d.optLong("songid").takeIf { it > 0 }?.toString() ?: mid,
                name = d.optString("songname"),
                artists = d.optJSONArray("singer")?.let { arr ->
                    (0 until arr.length()).map { arr.getJSONObject(it).optString("name") }
                } ?: emptyList(),
                album = d.optString("albumname"),
                source = "qq", picId = albummid, urlId = mid, lyricId = mid,
                durationMs = d.optLong("interval") * 1000,
                coverUrl = if (albummid.isNotBlank())
                    "https://y.gtimg.cn/music/photo_new/T002R300x300M000$albummid.jpg" else "",
            )
        }
        val topinfo = json.optJSONObject("topinfo")
        val summary = PlaylistSummary(
            topId, topinfo?.optString("ListName") ?: "QQ 榜单",
            tracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl ?: "",
            0, json.optInt("total_song_num", tracks.size),
            (topinfo?.optString("info") ?: "").replace("<br>", " "), "qq",
        )
        return summary to tracks
    }

    /** QQ 歌单详情（公开歌单接口）。 */
    suspend fun qqPlaylistDetail(id: String): Pair<PlaylistSummary, List<Track>> {
        // 榜单 id 走榜单详情；普通歌单走 diss 接口
        if (QQ_CHARTS.any { it.first.toString() == id }) return qqChartDetail(id)
        val text = Http.get(
            "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg" +
                "?type=1&json=1&utf8=1&onlysong=0&disstid=$id&format=json",
            qqHeaders,
        ).trimStart('\uFEFF')
        val cd = JSONObject(text).optJSONArray("cdlist")?.optJSONObject(0)
            ?: throw IllegalStateException("QQ 歌单不存在或已设为私密")
        val songlist = cd.optJSONArray("songlist") ?: return PlaylistSummary(
            id, cd.optString("dissname"), cd.optString("logo"), 0, 0, "", "qq") to emptyList()
        val tracks = (0 until songlist.length()).mapNotNull { i ->
            val d = songlist.getJSONObject(i)
            val mid = d.optString("songmid")
            if (mid.isBlank()) return@mapNotNull null
            val albummid = d.optString("albummid")
            Track(
                id = d.optLong("songid").takeIf { it > 0 }?.toString() ?: mid, name = d.optString("songname"),
                artists = d.optJSONArray("singer")?.let { arr ->
                    (0 until arr.length()).map { arr.getJSONObject(it).optString("name") }
                } ?: emptyList(),
                album = d.optString("albumname"), source = "qq",
                picId = albummid, urlId = mid, lyricId = mid,
                durationMs = d.optLong("interval") * 1000,
                coverUrl = if (albummid.isNotBlank())
                    "https://y.gtimg.cn/music/photo_new/T002R300x300M000$albummid.jpg" else "",
            )
        }
        return PlaylistSummary(
            id, cd.optString("dissname"), cd.optString("logo"),
            cd.optLong("visitnum"), tracks.size, cd.optString("desc"), "qq",
        ) to tracks
    }

}
