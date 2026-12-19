package com.xthlove.flymemusic.data

import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * 发现与内容功能接口（热搜 / 每日推荐 / 私人 FM / 评论 / MV / 歌手动态）。
 *
 * 全部走网易云官方 legacy 接口（与 NeteaseApi 同口径：Referer + os cookie，
 * 无账号登录），2026-12-16 逐项实测：
 * - 热搜 GET /api/search/hot?type=1111 → result.hots[].first（10 条）
 * - 每日推荐 GET /api/v3/discovery/recommend/songs → data.dailySongs（30 首，
 *   未登录为官方当日推荐，非账号个性化）
 * - 私人 FM GET /api/v1/radio/get → data[0]，每次只回 1 首且连续调用不重复
 * - 评论 GET /api/v1/resource/comments/R_SO_4_{id}?limit&offset
 *   → hotComments（仅第一页）+ comments + total
 * - MV：歌曲详情 /api/song/detail?ids=[id] 的 mvid>0 才有 MV；
 *   /api/mv/detail?id={mvid} → data.brs{清晰度: mp4 直链}
 * - 歌手 /api/artist/{id} → artist.albumSize / musicSize（更新检查基线）；
 *   /api/artist/albums/{id} 偶发 -460 风控，拿不到时只报数量变化
 */
object ContentApi {
    private val netease = NeteaseApi()

    private fun headers(): Map<String, String> = mapOf(
        "Referer" to "https://music.163.com",
        "Cookie" to "os=pc; appver=2.9.7; mode=31",
    )

    private suspend fun get(path: String): JSONObject {
        val text = Http.get("https://music.163.com$path", headers())
        val obj = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw IllegalStateException("网易云接口返回了非 JSON 内容")
        }
        val code = obj.optInt("code", 200)
        if (code != 200 && code != 0) {
            throw IllegalStateException(
                if (code in listOf(-462, 462, -460, 460, 512))
                    "网易云暂时拦截了该请求（$code），稍等片刻重试"
                else obj.optString("message").ifBlank { "网易云接口错误 code=$code" }
            )
        }
        return obj
    }

    // ---------- 热搜榜 ----------

    data class HotWord(val word: String, val heat: Long = 0)

    /** 网易云热搜榜；失败时回落 QQ 热搜词（真实接口，非本地词表）。 */
    suspend fun hotWords(): Pair<String, List<HotWord>> {
        try {
            val r = get("/api/search/hot?type=1111")
            val hots = r.optJSONObject("result")?.optJSONArray("hots")
            if (hots != null && hots.length() > 0) {
                val words = (0 until hots.length()).mapNotNull {
                    val w = hots.getJSONObject(it).optString("first").trim()
                    if (w.isBlank()) null else HotWord(w)
                }
                if (words.isNotEmpty()) return "网易云热搜" to words
            }
            throw IllegalStateException("热搜榜为空")
        } catch (neteaseError: Exception) {
            // QQ 热搜词兜底（c.y.qq.com gethotkey，带热度值）
            val text = Http.getChecked(
                "https://c.y.qq.com/splcloud/fcgi-bin/gethotkey.fcg?format=json",
                mapOf("Referer" to "https://y.qq.com/"),
            ).trimStart('\uFEFF')
            val arr = JSONObject(text).optJSONObject("data")?.optJSONArray("hotkey")
                ?: throw neteaseError
            val words = (0 until arr.length()).mapNotNull {
                val o = arr.getJSONObject(it)
                val w = o.optString("k").trim()
                if (w.isBlank()) null else HotWord(w, o.optLong("n"))
            }.take(20)
            if (words.isEmpty()) throw neteaseError
            return "QQ 音乐热搜" to words
        }
    }

    // ---------- 每日推荐 ----------

    /** 每日推荐歌曲（未登录为官方当日推荐 30 首，播放走统一解析链）。 */
    suspend fun dailySongs(): List<Track> {
        val r = get("/api/v3/discovery/recommend/songs")
        val arr = r.optJSONObject("data")?.optJSONArray("dailySongs")
            ?: throw IllegalStateException("每日推荐暂时没有数据")
        return (0 until arr.length()).map { netease.parseSong(arr.getJSONObject(it)) }
            .filter { it.id.isNotBlank() && it.id != "0" && it.name.isNotBlank() }
    }

    // ---------- 私人 FM ----------

    /**
     * 拉一批 FM 歌曲：接口每次只回 1 首，顺序调用攒够 [count] 首，
     * 跳过 [excludeKeys]（不喜欢）与批内重复。单次失败不整批失败，
     * 攒到几首算几首；一首都没有才抛错。
     */
    suspend fun fmSongs(count: Int, excludeKeys: Set<String> = emptySet()): List<Track> {
        val out = mutableListOf<Track>()
        var lastError: Exception? = null
        var tries = 0
        while (out.size < count && tries < count + 4) {
            tries++
            try {
                val r = get("/api/v1/radio/get")
                val arr = r.optJSONArray("data")
                if (arr != null && arr.length() > 0) {
                    val t = netease.parseSong(arr.getJSONObject(0))
                    if (t.id.isNotBlank() && t.id != "0" && t.name.isNotBlank() &&
                        t.key !in excludeKeys && out.none { it.key == t.key }
                    ) out.add(t)
                }
            } catch (e: Exception) {
                lastError = e
                if (out.isEmpty() && tries >= 2) break
            }
            if (out.size < count) delay(250)
        }
        if (out.isEmpty()) {
            throw lastError ?: IllegalStateException("私人 FM 暂时没有歌曲，稍后再试")
        }
        return out
    }

    // ---------- 评论 ----------

    data class SongComment(
        val nickname: String,
        val avatarUrl: String,
        val content: String,
        val likedCount: Long,
        val timeMs: Long,
        val replyTo: String = "",
    )

    data class CommentPage(
        val hot: List<SongComment>,
        val latest: List<SongComment>,
        val total: Long,
    )

    /** 歌曲评论（只读）：第一页带热门评论，latest 按 offset 分页。 */
    suspend fun comments(songId: String, offset: Int = 0, limit: Int = 20): CommentPage {
        val r = get("/api/v1/resource/comments/R_SO_4_$songId?limit=$limit&offset=$offset")
        fun parse(arrName: String): List<SongComment> {
            val arr = r.optJSONArray(arrName) ?: return emptyList()
            return (0 until arr.length()).mapNotNull {
                val c = arr.getJSONObject(it)
                val content = c.optString("content").trim()
                if (content.isBlank()) return@mapNotNull null
                val user = c.optJSONObject("user")
                val replied = c.optJSONArray("beReplied")?.optJSONObject(0)
                SongComment(
                    nickname = user?.optString("nickname")?.ifBlank { "网易云用户" } ?: "网易云用户",
                    avatarUrl = user?.optString("avatarUrl") ?: "",
                    content = content,
                    likedCount = c.optLong("likedCount"),
                    timeMs = c.optLong("time"),
                    replyTo = replied?.optJSONObject("user")?.optString("nickname") ?: "",
                )
            }
        }
        return CommentPage(
            hot = if (offset == 0) parse("hotComments") else emptyList(),
            latest = parse("comments"),
            total = r.optLong("total"),
        )
    }

    // ---------- MV ----------

    /** 查歌曲是否有 MV：返回 mvid，0 = 无 MV（入口不显示）。 */
    suspend fun songMvId(songId: String): Long {
        val r = get("/api/song/detail?ids=%5B$songId%5D")
        val song = r.optJSONArray("songs")?.optJSONObject(0) ?: return 0
        return song.optLong("mvid")
    }

    data class MvInfo(
        val id: String,
        val name: String,
        val artist: String,
        val coverUrl: String,
        val playCount: Long,
        val durationMs: Long,
        /** 清晰度（240/480/720/1080）→ mp4 直链，已按清晰度升序。 */
        val urls: List<Pair<Int, String>>,
    )

    suspend fun mvDetail(mvId: String): MvInfo {
        val r = get("/api/mv/detail?id=$mvId")
        val d = r.optJSONObject("data") ?: throw IllegalStateException("MV 不存在或已下架")
        val brs = d.optJSONObject("brs") ?: throw IllegalStateException("MV 没有可播放的清晰度")
        val urls = mutableListOf<Pair<Int, String>>()
        val keys = brs.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val url = brs.optString(k)
            val br = k.toIntOrNull()
            if (br != null && url.startsWith("http")) urls.add(br to url)
        }
        if (urls.isEmpty()) throw IllegalStateException("MV 没有可播放的清晰度")
        return MvInfo(
            id = mvId,
            name = d.optString("name"),
            artist = d.optString("artistName"),
            coverUrl = d.optString("cover"),
            playCount = d.optLong("playCount"),
            durationMs = d.optLong("duration"),
            urls = urls.sortedBy { it.first },
        )
    }

    // ---------- 歌手动态（关注更新检查） ----------

    data class ArtistStats(
        val name: String,
        val coverUrl: String,
        val albumSize: Int,
        val musicSize: Int,
    )

    suspend fun artistStats(artistId: String): ArtistStats {
        val r = get("/api/artist/$artistId")
        val a = r.optJSONObject("artist") ?: throw IllegalStateException("歌手不存在")
        return ArtistStats(
            name = a.optString("name"),
            coverUrl = a.optString("picUrl").let { if (it.isBlank()) "" else "$it?param=400y400" },
            albumSize = a.optInt("albumSize"),
            musicSize = a.optInt("musicSize"),
        )
    }

    // ---------- 分区搜索（歌手 / 专辑 / 歌单） ----------
    //
    // 走网易云官方 cloudsearch 的 type 分区（与 NeteaseApi.searchSongs
    // 同一接口、同一口径）：type=100 歌手 / 10 专辑 / 1000 歌单，
    // limit+offset 分页，result 里带 *Count 总数。歌手/专辑详情页
    // 本来就是网易云口径（ArtistDetail/AlbumDetail），故分区搜索
    // 只走网易云；歌曲分区仍由 GdApi 全音源合并（见 LibraryPage）。
    // 字段全部防御式解析：缺字段给空值/0，不造假。

    data class ArtistHit(
        val id: String,
        val name: String,
        val coverUrl: String = "",
        val albumSize: Int = 0,
        val musicSize: Int = 0,
    )

    data class AlbumHit(
        val id: String,
        val name: String,
        val coverUrl: String = "",
        val artist: String = "",
        val publishTimeMs: Long = 0,
        val size: Int = 0,
    )

    /** 一页分区搜索结果；[total] 为接口报告总数（-1 = 接口没给）。 */
    data class SearchPage<T>(
        val items: List<T>,
        val total: Long = -1,
        val page: Int = 1,
        val pageSize: Int = 20,
    ) {
        val hasMore: Boolean
            get() = items.isNotEmpty() && items.size >= pageSize &&
                (total < 0 || page.toLong() * pageSize < total)
    }

    private fun coverParam(url: String, size: Int = 400): String =
        if (url.isBlank() || url.contains("param=")) url else "$url?param=${size}y$size"

    private suspend fun cloudSearch(
        query: String, type: Int, page: Int, count: Int,
    ): JSONObject {
        val offset = (page - 1).coerceAtLeast(0) * count
        val r = get(
            "/api/cloudsearch/pc?s=${Http.enc(query)}&type=$type" +
                "&limit=$count&offset=$offset"
        )
        return r.optJSONObject("result")
            ?: throw IllegalStateException("搜索暂时没有返回结果，稍后再试")
    }

    suspend fun searchArtists(
        query: String, page: Int = 1, count: Int = 20,
    ): SearchPage<ArtistHit> {
        val result = cloudSearch(query, 100, page, count)
        val arr = result.optJSONArray("artists")
        val items = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optLong("id").toString()
            val name = o.optString("name").trim()
            if (id == "0" || name.isBlank()) return@mapNotNull null
            ArtistHit(
                id = id, name = name,
                coverUrl = coverParam(
                    o.optString("picUrl").ifBlank { o.optString("img1v1Url") }
                ),
                albumSize = o.optInt("albumSize"),
                musicSize = o.optInt("musicSize"),
            )
        }
        return SearchPage(items, result.optLong("artistCount", -1), page, count)
    }

    suspend fun searchAlbums(
        query: String, page: Int = 1, count: Int = 20,
    ): SearchPage<AlbumHit> {
        val result = cloudSearch(query, 10, page, count)
        val arr = result.optJSONArray("albums")
        val items = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optLong("id").toString()
            val name = o.optString("name").trim()
            if (id == "0" || name.isBlank()) return@mapNotNull null
            val artist = o.optJSONObject("artist")?.optString("name")
                ?: o.optJSONArray("artists")?.optJSONObject(0)?.optString("name")
                ?: ""
            AlbumHit(
                id = id, name = name,
                coverUrl = coverParam(
                    o.optString("picUrl").ifBlank { o.optString("blurPicUrl") }
                ),
                artist = artist,
                publishTimeMs = o.optLong("publishTime"),
                size = o.optInt("size"),
            )
        }
        return SearchPage(items, result.optLong("albumCount", -1), page, count)
    }

    suspend fun searchPlaylists(
        query: String, page: Int = 1, count: Int = 20,
    ): SearchPage<PlaylistSummary> {
        val result = cloudSearch(query, 1000, page, count)
        val arr = result.optJSONArray("playlists")
        val items = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optLong("id").toString()
            val name = o.optString("name").trim()
            if (id == "0" || name.isBlank()) return@mapNotNull null
            val creator = o.optJSONObject("creator")?.optString("nickname") ?: ""
            PlaylistSummary(
                id = id, name = name,
                coverUrl = coverParam(o.optString("coverImgUrl")),
                playCount = o.optDouble("playCount").toLong(),
                trackCount = o.optInt("trackCount"),
                description = o.optString("description").ifBlank {
                    if (creator.isBlank()) "" else "by $creator"
                },
                source = "netease",
            )
        }
        return SearchPage(items, result.optLong("playlistCount", -1), page, count)
    }

    data class LatestAlbum(val id: String, val name: String, val coverUrl: String, val publishTimeMs: Long)

    /**
     * 歌手最新专辑（按发布时间取最新一张）。该接口偶发 -460 风控，
     * 失败抛错由调用方降级为只看 albumSize/musicSize 数量变化。
     */
    suspend fun latestAlbum(artistId: String): LatestAlbum? {
        val r = get("/api/artist/albums/$artistId?limit=10&offset=0")
        val arr = r.optJSONArray("hotAlbums") ?: return null
        var best: LatestAlbum? = null
        for (i in 0 until arr.length()) {
            val a = arr.getJSONObject(i)
            val t = a.optLong("publishTime")
            if (best == null || t > best.publishTimeMs) {
                best = LatestAlbum(
                    id = a.optLong("id").toString(),
                    name = a.optString("name"),
                    coverUrl = a.optString("picUrl").let { if (it.isBlank()) "" else "$it?param=400y400" },
                    publishTimeMs = t,
                )
            }
        }
        return best
    }
}
