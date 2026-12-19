package com.xthlove.flymemusic.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 0.4.0 方案 B：歌单社区数据层（广场 / 发布 / 点赞 / 评论 / 关注）。
 *
 * 通道：Supabase PostgREST（/rest/v1/community_*），建表 SQL 见
 * 仓库 supabase/040_community.sql。地址/公开密钥复用一起听同一套
 * 配置（[SupabaseTogetherConfig]，设置里可改），不另设一份。
 *
 * 登录态复用方案 A（[AccountSyncManager]）：session 经 Keystore
 * AES-GCM 加密存在 SharedPreferences "flyme-account" 的 "session"
 * 键（资料在 "profile" 键），社区只经管理器 state 读取，绝不另存
 * 一份明文 token。access token 过期/被拒时走管理器 syncNow 触发
 * 其内部刷新（refresh token 轮换后由管理器回写加密存储），
 * 社区不自己刷新，避免轮换后方案 A 手里的旧 refresh token 失效。
 *
 * 降级口径：未建表（404 / PGRST205 / 42P01）抛 [CommunityError.NotSetup]，
 * UI 给人话空状态说明需执行 SQL；绝不造假数据演示。未登录可浏览，
 * 写操作抛 [CommunityError.AuthRequired] 由 UI 提示登录。
 */
object CommunityConfig {
    /** 与 SQL check 约束一致的分类（「全部」只是筛选，不落库）。 */
    val CATEGORIES = listOf("华语", "欧美", "日韩", "纯音乐", "治愈", "运动", "睡前", "其他")
    const val MAX_TRACKS = 500
}

sealed class CommunityError(message: String) : Exception(message) {
    /** 社区表还没建（需在 Supabase 执行 supabase/040_community.sql）。 */
    class NotSetup : CommunityError("歌单社区还没开通：需要在 Supabase 执行建表 SQL（supabase/040_community.sql）后才能使用。")
    /** 未登录或登录已过期，写操作被拒。 */
    class AuthRequired : CommunityError("请先登录账号，再发布、点赞、评论或关注。")
    class Network(detail: String) : CommunityError("网络连接失败：$detail")
    class Server(val code: Int, detail: String) : CommunityError(detail)
}

// ------------------------------------------------------------------ 模型

data class CommunityPlaylist(
    val id: String,
    val ownerId: String,
    val authorName: String,
    val title: String,
    val description: String,
    val category: String,
    val coverUrl: String,
    val tracks: List<Track>,
    val trackCount: Int,
    val likeCount: Int,
    val commentCount: Int,
    val createdAt: String,
) {
    companion object {
        fun fromJson(o: JSONObject): CommunityPlaylist {
            val arr = o.optJSONArray("tracks")
            val tracks = mutableListOf<Track>()
            if (arr != null) for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i)?.let {
                    runCatching { Track.fromJson(it) }.getOrNull()
                } ?: continue
                if (t.id.isNotBlank() && t.name.isNotBlank()) tracks.add(t)
            }
            return CommunityPlaylist(
                id = o.optString("id"),
                ownerId = o.optString("owner_id"),
                authorName = o.optString("author_name").ifBlank { "一位听友" },
                title = o.optString("title").ifBlank { "未命名歌单" },
                description = o.optString("description"),
                category = o.optString("category").ifBlank { "其他" },
                coverUrl = o.optString("cover_url"),
                tracks = tracks,
                trackCount = o.optInt("track_count", tracks.size),
                likeCount = o.optInt("like_count"),
                commentCount = o.optInt("comment_count"),
                createdAt = o.optString("created_at"),
            )
        }
    }
}

data class CommunityComment(
    val id: String,
    val playlistId: String,
    val authorId: String,
    val authorName: String,
    val body: String,
    val createdAt: String,
)

data class CommunityFollow(
    val followeeId: String,
    val followeeName: String,
)

enum class CommunitySort { HOT, LATEST }

// ------------------------------------------------------------------ 登录态

data class CommunitySession(
    val accessToken: String,
    val refreshToken: String = "",
    val userId: String = "",
    val email: String = "",
    val nickname: String = "",
    val expiresAtMs: Long = 0L,
) {
    val displayName: String
        // 用户名账号回落到解码还原的用户名（中文等），不露编码前缀
        get() = nickname.ifBlank {
            accountUsernameOf(email) ?: email.substringBefore('@')
        }.ifBlank { "我" }
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        expiresAtMs in 1..(nowMs + 60_000L)
}

object CommunitySessionStore {
    /**
     * 同步读当前 session（不发请求）；无登录返回 null。
     * 优先读 UI bind 的共享管理器 state（登录/退出立刻反映），
     * 未 bind 时新建管理器读加密存储。昵称取方案 A 资料缓存，
     * 没有则回落 JWT user_metadata / 邮箱前缀。
     */
    fun current(context: Context, store: Store?): CommunitySession? {
        val st = manager(context, store).state.value
        val s = st.session ?: return null
        if (s.accessToken.isBlank() || s.userId.isBlank()) return null
        val claims = jwtClaims(s.accessToken)
        return CommunitySession(
            accessToken = s.accessToken,
            refreshToken = s.refreshToken,
            userId = s.userId,
            email = s.email,
            nickname = st.profile?.takeIf { it.boundTo(s.userId) }
                ?.nickname.orEmpty().ifBlank {
                claims?.optJSONObject("user_metadata")?.let {
                    it.optString("nickname").ifBlank { it.optString("display_name") }
                        .ifBlank { it.optString("name") }
                }.orEmpty()
            },
            expiresAtMs = s.expiresAtMs,
        )
    }

    /** AppViewModel 持有的共享管理器（UI 进入社区时 bind）：刷新与
     * 自动同步共用同一把锁，避免两个实例同时轮换 refresh token。 */
    @Volatile
    private var boundManager: AccountSyncManager? = null

    fun bind(manager: AccountSyncManager) {
        boundManager = manager
    }

    fun manager(context: Context, store: Store?): AccountSyncManager =
        boundManager ?: AccountSyncManager(
            context.applicationContext, store ?: Store(context.applicationContext),
        )

    private fun jwtClaims(token: String): JSONObject? = runCatching {
        val parts = token.split('.')
        if (parts.size < 2) return null
        val payload = Base64.getUrlDecoder().decode(
            parts[1].padEnd((parts[1].length + 3) / 4 * 4, '='),
        )
        JSONObject(String(payload, Charsets.UTF_8))
    }.getOrNull()
}

// ------------------------------------------------------------------ PostgREST

object CommunityApi {
    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private class Raw(val code: Int, val body: String)

    private suspend fun raw(
        store: Store?, method: String, path: String,
        body: String? = null, accessToken: String = "",
        prefer: String = "",
    ): Raw = withContext(Dispatchers.IO) {
        val base = SupabaseTogetherConfig.url(store)
        val key = SupabaseTogetherConfig.key(store)
        if (!base.startsWith("https://", ignoreCase = true)) {
            throw CommunityError.Network("社区服务地址不是 https，已拒绝连接")
        }
        val conn = URL("$base$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("apikey", key)
            // 未登录只带 apikey（anon 角色公开读）；登录后带用户 JWT，
            // RLS 的 auth.uid() 才有值。publishable key 不冒充 Bearer。
            if (accessToken.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $accessToken")
            }
            conn.setRequestProperty("Accept", "application/json")
            if (prefer.isNotBlank()) conn.setRequestProperty("Prefer", prefer)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let {
                BoundedIo.readTextCapped(it)
            } ?: ""
            Raw(code, text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CommunityError) {
            throw e
        } catch (e: Exception) {
            throw CommunityError.Network(e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun failIfError(r: Raw, authed: Boolean) {
        if (r.code in 200..299) return
        val o = runCatching { JSONObject(r.body) }.getOrNull()
        val pgCode = o?.optString("code").orEmpty()
        val msg = o?.optString("message").orEmpty()
            .ifBlank { o?.optString("msg").orEmpty() }
            .ifBlank { o?.optString("error_description").orEmpty() }
        when {
            r.code == 404 || pgCode == "PGRST205" || pgCode == "42P01" ||
                msg.contains("Could not find the table", ignoreCase = true) ->
                throw CommunityError.NotSetup()
            r.code == 401 || pgCode == "PGRST301" ||
                (r.code == 403 && !authed) ->
                throw CommunityError.AuthRequired()
            r.code == 403 ->
                throw CommunityError.Server(r.code, "没有权限做这个操作（可能不是你发布的内容）。")
            r.code == 409 ->
                throw CommunityError.Server(r.code, "已经操作过了，不用重复点。")
            else -> throw CommunityError.Server(
                r.code, msg.ifBlank { "社区服务返回了错误（${r.code}），稍后再试。" },
            )
        }
    }

    /**
     * 严格解析列表响应：解析不了就抛错，绝不返回空表冒充
     * 「真没数据」（旧版 JSONArray 解析失败一律 emptyList，
     * 广场/评论会假空，用户以为没人发帖/没评论）。
     * 真空表是服务端明确返回的 []，与损坏严格区分。
     */
    private fun strictArray(body: String, what: String): JSONArray =
        runCatching { JSONArray(body) }.getOrNull()
            ?: throw CommunityError.Server(
                0, "${what}数据看不懂（不是空的），刷新重试；" +
                    "反复出现请联系管理员检查云端数据。",
            )

    /** 写操作回执严格解析：return=representation 必须真有行。 */
    private fun strictReceipt(body: String, what: String): JSONObject {
        val arr = strictArray(body, what)
        return arr.optJSONObject(0)
            ?: throw CommunityError.Server(
                0, "${what}结果没确认下来（云端没返回记录），刷新看看。",
            )
    }

    /**
     * 取可用 session：未过期直接用；过期则经方案 A 管理器刷新
     * （见 [refreshViaAccount]）。刷新失败/未登录时，requireAuth
     * 抛提示登录，否则返回 null 按未登录浏览（不拿死 token 撞 401）。
     */
    suspend fun session(
        context: Context, store: Store?, requireAuth: Boolean = false,
    ): CommunitySession? {
        val cur = CommunitySessionStore.current(context, store)
        if (cur == null) {
            if (requireAuth) throw CommunityError.AuthRequired()
            return null
        }
        if (!cur.isExpired()) return cur
        val refreshed = refreshViaAccount(context, store, cur)
        if (refreshed != null) return refreshed
        if (requireAuth) throw CommunityError.AuthRequired()
        return null
    }

    /**
     * 经方案 A 刷新登录态：管理器 syncNow 内部先 ensureFresh
     * （过期才刷、轮换后回写加密存储），401 时还会强制刷新重试；
     * 社区只在 token 过期/被拒时调用，顺带完成一轮账号同步。
     * 若正有另一轮同步在跑（tryLock 失败），稍等后重读加密存储。
     * 返回刷新后的 session；仍过期/已退出返回 null。
     */
    private suspend fun refreshViaAccount(
        context: Context, store: Store?, stale: CommunitySession,
    ): CommunitySession? {
        repeat(2) { attempt ->
            val mgr = CommunitySessionStore.manager(context, store)
            runCatching { mgr.syncNow(manual = false) }
            val now = CommunitySessionStore.current(context, store)
            if (now != null && !now.isExpired() &&
                (now.accessToken != stale.accessToken || attempt == 1)
            ) {
                return now
            }
            if (now == null) return null // 刷新被拒，管理器已清会话
            if (attempt == 0) kotlinx.coroutines.delay(1_500L)
        }
        return CommunitySessionStore.current(context, store)
            ?.takeIf { !it.isExpired() }
    }

    /** 带登录态的请求：401 时经方案 A 刷新后重试一次。 */
    private suspend fun authedRaw(
        context: Context, store: Store?, method: String, path: String,
        body: String? = null, prefer: String = "",
    ): Pair<Raw, CommunitySession> {
        val s = session(context, store, requireAuth = true)!!
        var r = raw(store, method, path, body, s.accessToken, prefer)
        if (r.code == 401) {
            // 时钟偏差等导致未过期 token 被拒：强制走一轮方案 A
            // 同步刷新（其 syncNow 对 401 会 forceRefresh 后重试），
            // 再用新 token 重发本请求。
            val mgr = CommunitySessionStore.manager(context, store)
            runCatching { mgr.syncNow(manual = false) }
            val fresh = CommunitySessionStore.current(context, store)
            if (fresh != null && fresh.accessToken != s.accessToken) {
                r = raw(store, method, path, body, fresh.accessToken, prefer)
                return r to fresh
            }
        }
        return r to s
    }

    private const val PLAYLIST_COLS =
        "id,owner_id,author_name,title,description,category,cover_url," +
            "tracks,track_count,like_count,comment_count,created_at"

    /** 广场列表：热门（点赞数）/ 最新 / 分类（分类内按热门）。未登录可读。 */
    suspend fun listPlaylists(
        context: Context, store: Store?,
        sort: CommunitySort, category: String? = null, limit: Int = 60,
    ): List<CommunityPlaylist> {
        val s = session(context, store)
        val order = if (sort == CommunitySort.LATEST && category == null) {
            "created_at.desc"
        } else {
            "like_count.desc,created_at.desc"
        }
        val catFilter = if (category.isNullOrBlank()) ""
            else "&category=eq.${enc(category)}"
        val r = raw(
            store, "GET",
            "/rest/v1/community_playlists?select=$PLAYLIST_COLS" +
                "$catFilter&order=$order&limit=${limit.coerceIn(1, 100)}",
            accessToken = s?.accessToken ?: "",
        )
        failIfError(r, authed = s != null)
        val arr = strictArray(r.body, "广场歌单")
        return (0 until arr.length()).map { i ->
            val row = arr.optJSONObject(i)
                ?: throw CommunityError.Server(0, "广场歌单数据损坏，刷新重试。")
            val playlist = runCatching {
                CommunityPlaylist.fromJson(row)
            }.getOrNull()
                ?: throw CommunityError.Server(0, "广场歌单数据损坏，刷新重试。")
            if (playlist.id.isBlank() || playlist.ownerId.isBlank()) {
                throw CommunityError.Server(0, "广场歌单数据损坏（缺作者），刷新重试。")
            }
            playlist
        }
    }

    suspend fun playlist(
        context: Context, store: Store?, id: String,
    ): CommunityPlaylist? {
        val s = session(context, store)
        val r = raw(
            store, "GET",
            "/rest/v1/community_playlists?select=$PLAYLIST_COLS&id=eq.${enc(id)}&limit=1",
            accessToken = s?.accessToken ?: "",
        )
        failIfError(r, authed = s != null)
        val arr = strictArray(r.body, "歌单")
        if (arr.length() == 0) return null // 真不存在/已删除
        val row = arr.optJSONObject(0)
            ?: throw CommunityError.Server(0, "歌单数据损坏，刷新重试。")
        val playlist = CommunityPlaylist.fromJson(row)
        if (playlist.id != id || playlist.ownerId.isBlank()) {
            throw CommunityError.Server(0, "歌单数据损坏（作者对不上），刷新重试。")
        }
        return playlist
    }

    /**
     * 发布自建歌单到广场：同一本地歌单重复发布走 upsert 更新标题/曲目，
     * 不刷屏。本地文件歌曲（source=local）别人播不了，发布前剔除；
     * 返回 (发布结果, 被剔除的本地歌曲数)。
     */
    suspend fun publish(
        context: Context, store: Store?, local: UserPlaylist,
        title: String, description: String, category: String,
    ): Pair<CommunityPlaylist, Int> {
        val playable = local.tracks.filter { it.source != "local" && it.id.isNotBlank() }
            .take(CommunityConfig.MAX_TRACKS)
        val skipped = local.tracks.size - playable.size
        if (playable.isEmpty()) {
            throw CommunityError.Server(0, "这个歌单里没有可分享的在线歌曲（本地文件歌曲别人播不了）。")
        }
        val s = session(context, store, requireAuth = true)!!
        if (s.userId.isBlank()) throw CommunityError.AuthRequired()
        val tracksJson = JSONArray(playable.map { t ->
            // 剔除本机路径与平台私有字段，不把设备信息发到广场
            t.copy(localUri = "", extra = "").toJson()
        })
        val payload = JSONObject()
            .put("owner_id", s.userId)
            .put("source_local_id", local.id)
            .put("author_name", s.displayName.take(40))
            .put("title", title.trim().take(80))
            .put("description", description.trim().take(500))
            .put("category", category.takeIf { it in CommunityConfig.CATEGORIES } ?: "其他")
            .put("cover_url", playable.firstOrNull { it.coverUrl.isNotBlank() }
                ?.coverUrl?.take(2000) ?: "")
            .put("tracks", tracksJson)
            .put("track_count", playable.size)
        val (r, _) = authedRaw(
            context, store, "POST",
            "/rest/v1/community_playlists?on_conflict=owner_id,source_local_id",
            body = payload.toString(),
            prefer = "resolution=merge-duplicates,return=representation",
        )
        failIfError(r, authed = true)
        val saved = CommunityPlaylist.fromJson(
            strictReceipt(r.body, "发布"),
        )
        // 作者身份以云端回执为准校验：owner 不是自己就绝不
        // 报发布成功（防会话串号/云端把帖子记到别人名下）。
        // author_name 由云端触发器按资料派生（见建表 SQL），
        // 客户端传的名字只是旧库兜底，不作身份依据。
        if (saved.id.isBlank() || saved.ownerId != s.userId) {
            throw CommunityError.Server(
                r.code, "发布结果作者对不上，已停止确认，请到广场核对。",
            )
        }
        return saved to skipped
    }

    /** 我点过赞的歌单 id 集合（未登录返回空集，不报错）。 */
    suspend fun myLikedIds(context: Context, store: Store?): Set<String> {
        val s = session(context, store) ?: return emptySet()
        if (s.userId.isBlank()) return emptySet()
        val r = raw(
            store, "GET",
            "/rest/v1/community_likes?select=playlist_id" +
                "&user_id=eq.${enc(s.userId)}&limit=500",
            accessToken = s.accessToken,
        )
        failIfError(r, authed = true)
        val arr = strictArray(r.body, "点赞记录")
        return (0 until arr.length()).map { i ->
            arr.optJSONObject(i)?.optString("playlist_id")
                ?.takeIf { it.isNotBlank() }
                ?: throw CommunityError.Server(0, "点赞记录数据损坏，刷新重试。")
        }.toSet()
    }

    /** 点赞/取消点赞，返回操作后是否为已赞。 */
    suspend fun setLiked(
        context: Context, store: Store?, playlistId: String, liked: Boolean,
    ): Boolean {
        val s = session(context, store, requireAuth = true)!!
        if (s.userId.isBlank()) throw CommunityError.AuthRequired()
        val (r, _) = if (liked) {
            authedRaw(
                context, store, "POST", "/rest/v1/community_likes",
                body = JSONObject()
                    .put("playlist_id", playlistId)
                    .put("user_id", s.userId).toString(),
                prefer = "return=representation",
            )
        } else {
            authedRaw(
                context, store, "DELETE",
                "/rest/v1/community_likes?playlist_id=eq.${enc(playlistId)}" +
                    "&user_id=eq.${enc(s.userId)}",
                prefer = "return=representation",
            )
        }
        if (r.code == 409 && liked) return true // 已赞过，视为成功
        failIfError(r, authed = true)
        if (liked) {
            val row = strictReceipt(r.body, "点赞")
            if (row.optString("playlist_id") != playlistId ||
                row.optString("user_id") != s.userId
            ) throw CommunityError.Server(0, "点赞结果对不上，刷新看看。")
        }
        // 取消点赞删到 0 行 = 本来就没赞，目标状态已达成，幂等成功
        return liked
    }

    suspend fun comments(
        context: Context, store: Store?, playlistId: String,
    ): List<CommunityComment> {
        val s = session(context, store)
        val r = raw(
            store, "GET",
            "/rest/v1/community_comments" +
                "?select=id,playlist_id,author_id,author_name,body,created_at" +
                "&playlist_id=eq.${enc(playlistId)}&order=created_at.asc&limit=200",
            accessToken = s?.accessToken ?: "",
        )
        failIfError(r, authed = s != null)
        val arr = strictArray(r.body, "评论")
        return (0 until arr.length()).map { i ->
            val o = arr.optJSONObject(i)
                ?: throw CommunityError.Server(0, "评论数据损坏，刷新重试。")
            val comment = CommunityComment(
                id = o.optString("id"),
                playlistId = o.optString("playlist_id"),
                authorId = o.optString("author_id"),
                authorName = o.optString("author_name").ifBlank { "一位听友" },
                body = o.optString("body"),
                createdAt = o.optString("created_at"),
            )
            if (comment.id.isBlank() || comment.authorId.isBlank() ||
                comment.body.isBlank() ||
                comment.playlistId != playlistId
            ) throw CommunityError.Server(0, "评论数据损坏，刷新重试。")
            comment
        }
    }

    suspend fun addComment(
        context: Context, store: Store?, playlistId: String, body: String,
    ): CommunityComment {
        val text = body.trim().take(500)
        if (text.isBlank()) throw CommunityError.Server(0, "评论不能为空。")
        val s = session(context, store, requireAuth = true)!!
        if (s.userId.isBlank()) throw CommunityError.AuthRequired()
        val (r, _) = authedRaw(
            context, store, "POST", "/rest/v1/community_comments",
            body = JSONObject()
                .put("playlist_id", playlistId)
                .put("author_id", s.userId)
                .put("author_name", s.displayName.take(40))
                .put("body", text).toString(),
            prefer = "return=representation",
        )
        failIfError(r, authed = true)
        val o = strictReceipt(r.body, "评论")
        val saved = CommunityComment(
            id = o.optString("id"), playlistId = o.optString("playlist_id"),
            authorId = o.optString("author_id"),
            authorName = o.optString("author_name").ifBlank { s.displayName },
            body = o.optString("body"), createdAt = o.optString("created_at"),
        )
        if (saved.id.isBlank() || saved.authorId != s.userId ||
            saved.playlistId != playlistId
        ) {
            throw CommunityError.Server(
                r.code, "评论结果作者对不上，已停止确认，刷新核对。",
            )
        }
        return saved
    }

    suspend fun deleteComment(context: Context, store: Store?, commentId: String) {
        // 必须验回执：RLS 下删别人的/不存在的评论 PostgREST 也
        // 回 2xx 只是删了 0 行，return=minimal 时 UI 会假报
        // 「已删除」并把本地那条抹掉，刷新后它还在。
        val (r, _) = authedRaw(
            context, store, "DELETE",
            "/rest/v1/community_comments?id=eq.${enc(commentId)}",
            prefer = "return=representation",
        )
        failIfError(r, authed = true)
        val arr = strictArray(r.body, "删除评论")
        val deleted = (0 until arr.length()).any {
            arr.optJSONObject(it)?.optString("id") == commentId
        }
        if (!deleted) {
            throw CommunityError.Server(
                403, "这条评论没删掉：可能不是你的评论，或已被删除，刷新看看。",
            )
        }
    }

    /** 我关注的作者（未登录返回空表）。 */
    suspend fun myFollows(
        context: Context, store: Store?,
    ): List<CommunityFollow> {
        val s = session(context, store) ?: return emptyList()
        if (s.userId.isBlank()) return emptyList()
        val r = raw(
            store, "GET",
            "/rest/v1/community_follows?select=followee_id,followee_name" +
                "&follower_id=eq.${enc(s.userId)}&limit=500",
            accessToken = s.accessToken,
        )
        failIfError(r, authed = true)
        val arr = strictArray(r.body, "关注列表")
        return (0 until arr.length()).map { i ->
            val o = arr.optJSONObject(i)
                ?: throw CommunityError.Server(0, "关注列表数据损坏，刷新重试。")
            val id = o.optString("followee_id")
            if (id.isBlank()) {
                throw CommunityError.Server(0, "关注列表数据损坏，刷新重试。")
            }
            CommunityFollow(id, o.optString("followee_name"))
        }
    }

    /** 关注/取关作者，返回操作后是否为已关注。 */
    suspend fun setFollowing(
        context: Context, store: Store?,
        authorId: String, authorName: String, following: Boolean,
    ): Boolean {
        val s = session(context, store, requireAuth = true)!!
        if (s.userId.isBlank()) throw CommunityError.AuthRequired()
        if (authorId == s.userId) {
            throw CommunityError.Server(0, "这是你自己发布的歌单，不用关注自己。")
        }
        val (r, _) = if (following) {
            authedRaw(
                context, store, "POST",
                "/rest/v1/community_follows?on_conflict=follower_id,followee_id",
                body = JSONObject()
                    .put("follower_id", s.userId)
                    .put("followee_id", authorId)
                    // followee_name 由云端触发器按作者资料派生，
                    // 客户端传值只是旧库兜底，防冒充作者名
                    .put("followee_name", authorName.take(40)).toString(),
                prefer = "resolution=merge-duplicates,return=representation",
            )
        } else {
            authedRaw(
                context, store, "DELETE",
                "/rest/v1/community_follows?follower_id=eq.${enc(s.userId)}" +
                    "&followee_id=eq.${enc(authorId)}",
                prefer = "return=representation",
            )
        }
        failIfError(r, authed = true)
        if (following) {
            val row = strictReceipt(r.body, "关注")
            if (row.optString("follower_id") != s.userId ||
                row.optString("followee_id") != authorId
            ) throw CommunityError.Server(0, "关注结果对不上，刷新看看。")
        }
        // 取关删到 0 行 = 本来就没关注，目标状态已达成，幂等成功
        return following
    }

    /** 关注作者在某时刻之后新发布的歌单（新歌单提醒的拉取比对）。 */
    suspend fun followedNewPlaylists(
        context: Context, store: Store?,
        authorIds: List<String>, sinceIso: String,
    ): List<CommunityPlaylist> {
        if (authorIds.isEmpty()) return emptyList()
        val s = session(context, store) ?: return emptyList()
        val ids = authorIds.joinToString(",") { enc(it) }
        val r = raw(
            store, "GET",
            "/rest/v1/community_playlists?select=$PLAYLIST_COLS" +
                "&owner_id=in.($ids)&created_at=gt.${enc(sinceIso)}" +
                "&order=created_at.desc&limit=50",
            accessToken = s.accessToken,
        )
        failIfError(r, authed = true)
        val arr = strictArray(r.body, "关注作者新歌单")
        return (0 until arr.length()).map { i ->
            val row = arr.optJSONObject(i)
                ?: throw CommunityError.Server(0, "新歌单数据损坏。")
            val playlist = CommunityPlaylist.fromJson(row)
            if (playlist.id.isBlank() || playlist.ownerId.isBlank()) {
                throw CommunityError.Server(0, "新歌单数据损坏。")
            }
            playlist
        }.filter { it.ownerId != s.userId }
    }

    fun isoOf(epochMs: Long): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date(epochMs))
    }

    /** ISO 时间 → 相对人话（刚刚 / x 分钟前 / x 天前 / 日期）。 */
    fun relativeTime(iso: String): String {
        val t = parseIso(iso) ?: return ""
        val diff = System.currentTimeMillis() - t
        return when {
            diff < 60_000 -> "刚刚"
            diff < 3600_000 -> "${diff / 60_000} 分钟前"
            diff < 86400_000 -> "${diff / 3600_000} 小时前"
            diff < 30L * 86400_000 -> "${diff / 86400_000} 天前"
            else -> SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(t))
        }
    }

    fun parseIso(iso: String): Long? {
        if (iso.isBlank()) return null
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
        )
        // PostgREST 微秒精度截到毫秒；时区既试 XXX 形态，
        // 也试去掉冒号的 Z 形态（部分 Android 版本对 X 支持不全）
        val base = iso.replace(Regex("""\.(\d{3})\d+"""), ".$1")
        val candidates = listOf(
            base,
            base.replace(Regex("""([+-]\d{2}):(\d{2})$"""), "$1$2"),
            if (base.endsWith("+00:00")) base.dropLast(6) + "Z" else base,
        ).distinct()
        val allPatterns = patterns + listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
            "yyyy-MM-dd'T'HH:mm:ssZ",
        )
        for (norm in candidates) {
            for (p in allPatterns) {
                runCatching {
                    val f = SimpleDateFormat(p, Locale.US)
                    if (p.endsWith("'Z'")) f.timeZone = TimeZone.getTimeZone("UTC")
                    return f.parse(norm)?.time
                }
            }
        }
        return null
    }
}

// ------------------------------------------------- 关注作者新歌单提醒（本地）

/**
 * 新歌单提醒：无推送服务，靠「打开发现页/广场时拉取比对」——
 * 记录上次检查时刻与已提醒歌单 id，发现关注作者的新歌单就
 * 累计红点数并（有通知权限时）发一条本地通知。首次检查只建
 * 基线不提醒，避免把关注作者的历史歌单全报成「新」。
 * App 完全关闭时不会后台检查，页面文案如实说明。
 */
object CommunityAlerts {
    private const val PREFS = "flyme-community"
    private const val KEY_LAST_CHECK = "followLastCheckAt"
    private const val KEY_LAST_ATTEMPT = "followLastAttemptAt"
    private const val KEY_UNREAD = "followUnreadCount"
    private const val KEY_SEEN_IDS = "followSeenPlaylistIds"
    private const val CHANNEL_ID = "community_updates"
    private const val THROTTLE_MS = 30 * 60_000L

    private val _unread = MutableStateFlow(0)
    val unread: StateFlow<Int> = _unread
    private var loaded = false

    fun unreadCount(context: Context): Int {
        ensureLoaded(context)
        return _unread.value
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        _unread.value = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_UNREAD, 0).coerceAtLeast(0)
    }

    /** 进广场看过后清红点。 */
    fun markSeen(context: Context) {
        ensureLoaded(context)
        _unread.value = 0
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_UNREAD, 0).apply()
    }

    /**
     * 拉取比对一次（30 分钟节流，force 可绕过）。
     * 返回本轮新发现的歌单；未登录/未建表/网络失败静默返回空，
     * 不打扰发现页（广场页内另有明确状态说明）。
     */
    suspend fun checkFollowedNew(
        context: Context, store: Store?, force: Boolean = false,
    ): List<CommunityPlaylist> {
        ensureLoaded(context)
        val ctx = context.applicationContext
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong(KEY_LAST_ATTEMPT, 0L) < THROTTLE_MS) {
            return emptyList()
        }
        prefs.edit().putLong(KEY_LAST_ATTEMPT, now).apply()
        val follows = runCatching { CommunityApi.myFollows(ctx, store) }
            .getOrNull() ?: return emptyList()
        if (follows.isEmpty()) return emptyList()
        val lastCheck = prefs.getLong(KEY_LAST_CHECK, 0L)
        if (lastCheck <= 0L) {
            // 首次只建基线：历史歌单不算「新」
            prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
            return emptyList()
        }
        val fresh = runCatching {
            CommunityApi.followedNewPlaylists(
                ctx, store, follows.map { it.followeeId },
                CommunityApi.isoOf(lastCheck),
            )
        }.getOrNull() ?: return emptyList()
        val seen = prefs.getStringSet(KEY_SEEN_IDS, emptySet()) ?: emptySet()
        val news = fresh.filter { it.id !in seen }
        val newSeen = (seen + fresh.map { it.id }).toList().takeLast(200).toSet()
        prefs.edit()
            .putLong(KEY_LAST_CHECK, now)
            .putStringSet(KEY_SEEN_IDS, newSeen)
            .apply()
        if (news.isNotEmpty()) {
            val total = _unread.value + news.size
            _unread.value = total
            prefs.edit().putInt(KEY_UNREAD, total).apply()
            postNotification(ctx, news)
        }
        return news
    }

    private fun postNotification(context: Context, news: List<CommunityPlaylist>) {
        val ctx = context.applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return // 没通知权限就只亮红点，不假装已通知
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "关注作者新歌单",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = "关注的作者在歌单广场发布新歌单时提醒" },
            )
        }
        val first = news.first()
        val text = if (news.size == 1) {
            "${first.authorName} 发布了《${first.title}》"
        } else {
            "${first.authorName} 等发布了 ${news.size} 张新歌单"
        }
        val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            ?.apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP }
        val pending = launch?.let {
            PendingIntent.getActivity(
                ctx, 0xC040, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("关注的作者有新歌单")
            .setContentText(text)
            .setAutoCancel(true)
            .apply { if (pending != null) setContentIntent(pending) }
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(0xC040, notification)
        } catch (e: SecurityException) { /* 权限被收回时静默，红点仍在 */ }
    }
}
