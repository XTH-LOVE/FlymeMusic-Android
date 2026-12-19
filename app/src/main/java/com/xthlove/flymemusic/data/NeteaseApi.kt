package com.xthlove.flymemusic.data

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/**
 * 网易云官方 legacy 接口（music.163.com/api/ 路径）原生直连，
 * 与网页版 neteasePublicGet 同口径（Referer + os cookie）。无账号登录。
 * 搜索与歌单详情同走官方接口、同一 parseSong 构造 Track（自带封面/
 * 时长，id=urlId=歌曲 id），播放再统一走 GD types=url 取直链——
 * 搜索歌与歌单歌是完全相同的解析链路。
 */
class NeteaseApi {
    private fun headers(): Map<String, String> = mapOf(
        "Referer" to "https://music.163.com",
        "Cookie" to "os=pc; appver=2.9.7; mode=31",
    )

    private suspend fun get(path: String, timeoutMs: Int = 20_000): JSONObject {
        val text = Http.get("https://music.163.com$path", headers(), timeoutMs)
        val obj = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw IllegalStateException("网易云暂时没返回可用内容，稍后再试")
        }
        val code = obj.optInt("code", 200)
        if (code != 200 && code != 0) {
            // 错误只给人话，不把 code=404 之类原文甩给用户
            throw IllegalStateException(
                when (code) {
                    -462, 462, -460, 460, 512 -> "网易云暂时拦截了请求，稍等片刻再试"
                    404 -> "网易云这边暂时没找到要加载的内容，稍后再试"
                    401, 403 -> "网易云暂时拒绝了请求，稍后再试"
                    else -> "网易云暂时没返回内容，稍后再试"
                }
            )
        }
        return obj
    }

    /** 解析两种歌曲结构：legacy(artists/album/duration) 与新版(ar/al/dt)。 */
    fun parseSong(o: JSONObject): Track {
        val artistsArr = o.optJSONArray("artists") ?: o.optJSONArray("ar")
        val artists = mutableListOf<String>(); val artistIds = mutableListOf<String>()
        if (artistsArr != null) for (i in 0 until artistsArr.length()) {
            val a = artistsArr.getJSONObject(i)
            artists.add(a.optString("name")); artistIds.add(a.optLong("id").toString())
        }
        val albumObj = o.optJSONObject("album") ?: o.optJSONObject("al")
        val cover = albumObj?.optString("picUrl") ?: albumObj?.optString("blurPicUrl") ?: ""
        return Track(
            id = o.optLong("id").toString(),
            name = o.optString("name"),
            artists = artists,
            album = albumObj?.optString("name") ?: "",
            source = "netease",
            picId = (albumObj?.optLong("pic") ?: 0).toString(),
            durationMs = o.optLong("duration", o.optLong("dt")),
            coverUrl = if (cover.isNotBlank()) "$cover?param=500y500" else "",
            albumId = (albumObj?.optLong("id") ?: 0).toString(),
            artistIds = artistIds,
            // fee: 1=VIP 专享，4=付费专辑，0/8=免费
            isVip = o.optInt("fee") == 1 || o.optInt("fee") == 4,
        )
    }

    private fun parseSongs(arr: JSONArray?): List<Track> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { parseSong(arr.getJSONObject(it)) }
    }

    private fun parsePlaylistSummary(o: JSONObject): PlaylistSummary = PlaylistSummary(
        id = o.optLong("id").toString(),
        name = o.optString("name"),
        coverUrl = o.optString("picUrl").ifBlank { o.optString("coverImgUrl") }
            .let { if (it.isBlank()) "" else "$it?param=400y400" },
        playCount = o.optDouble("playCount").toLong(),
        trackCount = o.optInt("trackCount"),
        description = o.optString("copywriter").ifBlank { o.optString("description") },
        source = "netease",
    )

    /**
     * 官方 cloudsearch 搜索：与歌单详情同一 parseSong，Track 自带
     * 封面/时长/albumId/artistIds，id 即歌曲 id。实测（2026-12-16）
     * 搜「童话镇」首条 id=413829859，与 GD search 的 id/url_id 一致，
     * 播放走 GD types=url 同样秒回直链。
     */
    suspend fun searchSongs(query: String, page: Int = 1, count: Int = 30): List<Track> {
        val offset = (page - 1).coerceAtLeast(0) * count
        val r = get("/api/cloudsearch/pc?s=${Http.enc(query)}&type=1&limit=$count&offset=$offset")
        val songs = r.optJSONObject("result")?.optJSONArray("songs") ?: return emptyList()
        return parseSongs(songs).filter { it.id.isNotBlank() && it.id != "0" && it.name.isNotBlank() }
    }

    suspend fun recommendPlaylists(limit: Int = 30): List<PlaylistSummary> {
        val r = get("/api/personalized/playlist?limit=$limit")
        val arr = r.optJSONArray("result") ?: return emptyList()
        return (0 until arr.length()).map { parsePlaylistSummary(arr.getJSONObject(it)) }
            .filter { it.id.isNotBlank() && it.id != "0" && it.name.isNotBlank() }
    }

    /**
     * 分类歌单（歌单广场 / 推荐池子）：走 /api/playlist/list，支持 cat
     * 分类与 offset 分页，同一分类换 offset 就能拿到完全不同的一批——
     * 这是修「推荐永远同一批」的关键接口。
     *
     * 注意（2026-12-16 curl 实测）：旧路径 /api/top/playlist 已下线，
     * 返回 code=404「接口未找到」，是歌单广场 404 的根因，不要再用；
     * 新路径 order=new 返回空数组（total=0，全部/华语均如此），只有
     * order=hot 有数据，故 order 参数保留签名兼容调用方、实际恒为 hot，
     * 随机性靠随机 offset。返回 playlists 数组，字段走
     * parsePlaylistSummary（coverImgUrl）。接口失败抛人话异常，由 UI
     * 决定保留旧数据还是错误卡，不造假数据。
     */
    suspend fun topPlaylists(
        cat: String = "全部",
        limit: Int = 30,
        offset: Int = 0,
        @Suppress("UNUSED_PARAMETER") order: String = "hot",
    ): List<PlaylistSummary> {
        val r = get(
            "/api/playlist/list?cat=${Http.enc(cat)}&limit=$limit" +
                "&offset=${offset.coerceAtLeast(0)}&order=hot"
        )
        val arr = r.optJSONArray("playlists") ?: return emptyList()
        return (0 until arr.length()).map { parsePlaylistSummary(arr.getJSONObject(it)) }
            .filter { it.id.isNotBlank() && it.id != "0" && it.name.isNotBlank() }
    }

    /**
     * 推荐大池子：personalized 大批量 + 「全部」随机 offset 段 +
     * 两个随机分类的随机段，并行拉取、合并去重、打乱顺序。
     * personalized 无登录态每次返回同一批且顺序固定，只靠它必然
     * 「不更新」；playlist/list 的随机 offset 段保证每次拉新池子都
     * 不同，UI 再从池子里加权抽样分批（换一批不重复）。拉新节奏由
     * UI 的每日缓存控制（每天首次 + 手动），这里只负责拉。
     * 全部来源都失败才抛异常；部分失败用成功的部分。
     */
    suspend fun recommendPool(): List<PlaylistSummary> = coroutineScope {
        val cats = listOf(
            "华语", "流行", "治愈", "夜晚", "轻音乐", "摇滚", "民谣",
            "电子", "古风", "学习", "运动", "欧美", "说唱", "爵士",
        ).shuffled().take(2)
        val jobs = listOf(
            async { runCatching { recommendPlaylists(100) } },
            async {
                runCatching {
                    topPlaylists(
                        "全部", limit = 50,
                        offset = Random.nextInt(0, 9) * 50,
                    )
                }
            },
        ) + cats.map { cat ->
            async {
                runCatching {
                    topPlaylists(
                        cat, limit = 30,
                        offset = Random.nextInt(0, 6) * 30,
                    )
                }
            }
        }
        val results = jobs.map { it.await() }
        val merged = results.flatMap { it.getOrDefault(emptyList()) }
            .distinctBy { it.id }
            .shuffled()
        if (merged.isEmpty()) {
            throw results.firstNotNullOfOrNull { it.exceptionOrNull() }
                ?: IllegalStateException("推荐暂时没加载出来")
        }
        merged
    }

    suspend fun highQualityPlaylists(cat: String, limit: Int = 30, before: Long = 0): List<PlaylistSummary> {
        val r = get("/api/playlist/highquality/list?cat=${Http.enc(cat)}&limit=$limit&before=$before")
        val arr = r.optJSONArray("playlists") ?: return emptyList()
        return (0 until arr.length()).map { parsePlaylistSummary(arr.getJSONObject(it)) }
    }

    data class PlaylistDetail(val summary: PlaylistSummary, val tracks: List<Track>)

    suspend fun playlistDetail(id: String): PlaylistDetail {
        val r = get("/api/playlist/detail?id=$id")
        val result = r.optJSONObject("result") ?: r.optJSONObject("playlist")
            ?: throw IllegalStateException("歌单不存在")
        val summary = PlaylistSummary(
            id = result.optLong("id").toString(), name = result.optString("name"),
            coverUrl = result.optString("coverImgUrl") + "?param=600y600",
            playCount = result.optDouble("playCount").toLong(),
            trackCount = result.optInt("trackCount"),
            description = result.optString("description"), source = "netease",
        )
        return PlaylistDetail(summary, parseSongs(result.optJSONArray("tracks")))
    }

    /** 官方排行榜列表（每项本身是歌单）。 */
    suspend fun toplists(): List<PlaylistSummary> {
        val r = get("/api/toplist")
        val arr = r.optJSONArray("list") ?: return emptyList()
        return (0 until arr.length()).map { parsePlaylistSummary(arr.getJSONObject(it)) }
    }

    suspend fun newSongs(limit: Int = 30): List<Track> {
        val r = get("/api/personalized/newsong?limit=$limit")
        val arr = r.optJSONArray("result") ?: return emptyList()
        return (0 until arr.length()).map {
            val item = arr.getJSONObject(it)
            parseSong(item.optJSONObject("song") ?: item)
        }.filter { it.id.isNotBlank() && it.id != "0" && it.name.isNotBlank() }
    }

    /**
     * 新歌榜歌曲池：/api/top/song?type=（0 全部 / 7 华语 / 96 欧美 /
     * 8 日本 / 16 韩国），返回 data 数组。与 personalized/newsong
     * 合并后给首页「推荐歌曲」做随机抽样，换一批有足够池子。
     */
    suspend fun topSongs(type: Int = 0): List<Track> {
        val r = get("/api/top/song?type=$type")
        val arr = r.optJSONArray("data") ?: return emptyList()
        return parseSongs(arr)
            .filter { it.id.isNotBlank() && it.id != "0" && it.name.isNotBlank() }
    }

    data class AlbumDetail(val name: String, val coverUrl: String, val artist: String,
                           val description: String, val tracks: List<Track>)

    suspend fun albumDetail(id: String): AlbumDetail {
        val r = get("/api/album/$id")
        val album = r.optJSONObject("album") ?: throw IllegalStateException("专辑不存在")
        return AlbumDetail(
            name = album.optString("name"),
            coverUrl = album.optString("picUrl") + "?param=600y600",
            artist = album.optJSONObject("artist")?.optString("name") ?: "",
            description = album.optString("description"),
            tracks = parseSongs(album.optJSONArray("songs")),
        )
    }

    data class ArtistDetail(val name: String, val coverUrl: String, val brief: String,
                            val hotSongs: List<Track>, val albums: List<PlaylistSummary>)

    suspend fun artistDetail(id: String): ArtistDetail {
        val r = get("/api/artist/$id")
        val artist = r.optJSONObject("artist") ?: throw IllegalStateException("歌手不存在")
        var albums = emptyList<PlaylistSummary>()
        try {
            val ar = get("/api/artist/albums/$id?limit=30")
            val arr = ar.optJSONArray("hotAlbums")
            if (arr != null) albums = (0 until arr.length()).map {
                val a = arr.getJSONObject(it)
                PlaylistSummary(a.optLong("id").toString(), a.optString("name"),
                    a.optString("picUrl") + "?param=400y400", 0, a.optInt("size"),
                    a.optString("publishTime"), "netease-album")
            }
        } catch (e: Exception) { /* 专辑列表被风控时只显示热门歌曲 */ }
        return ArtistDetail(
            name = artist.optString("name"),
            coverUrl = artist.optString("picUrl") + "?param=600y600",
            brief = artist.optString("briefDesc"),
            hotSongs = parseSongs(r.optJSONArray("hotSongs")),
            albums = albums,
        )
    }

    /**
     * 官方歌词 v1 接口：一次拿全 lrc / yrc（逐字）/ tlyric / ytlrc /
     * romalrc / yromalrc。优先 YRC 逐字轴做卡拉 OK 高亮，
     * 无 YRC 时用 lrc 逐行；翻译与罗马音按时间就近对齐。
     * 实测（2026-12-16）：有逐字数据的歌返回 yrc 字段，
     * 格式 `[行始,行长](字始,字长,0)字…`；无逐字则只有 lrc。
     * 拿不到任何歌词返回空列表，由上层回落 GD/本地 Go 歌词链。
     */
    suspend fun lyricYrc(songId: String): List<LyricLine> {
        val r = get(
            "/api/song/lyric/v1?id=$songId&cp=false&tv=0&lv=0&rv=0&kv=0&yv=0&ytv=0&yrtv=0",
            timeoutMs = 6_000,
        )
        fun field(name: String): String =
            r.optJSONObject(name)?.optString("lyric")?.trim().orEmpty()
        val trans = field("ytlrc").ifBlank { field("tlyric") }
        val roma = field("yromalrc").ifBlank { field("romalrc") }
        val yrc = field("yrc")
        if (yrc.isNotBlank()) {
            val lines = parseYrc(yrc, trans, roma)
            if (lines.isNotEmpty()) return lines
        }
        val lrc = field("lrc")
        if (lrc.isNotBlank()) {
            // lrc 里可能混有 JSON 制作名单行，parseLrc 无时间标签自动跳过
            val lines = parseLrc(lrc, trans, roma)
            if (lines.isNotEmpty()) return lines
        }
        return emptyList()
    }

    /** 热门评论（歌曲）。 */
    suspend fun hotComments(songId: String): List<Pair<String, String>> {
        val r = get("/api/v1/resource/comments/R_SO_4_$songId?limit=20")
        val arr = r.optJSONArray("hotComments") ?: r.optJSONArray("comments") ?: return emptyList()
        return (0 until arr.length()).map {
            val c = arr.getJSONObject(it)
            (c.optJSONObject("user")?.optString("nickname") ?: "") to c.optString("content")
        }
    }
}
