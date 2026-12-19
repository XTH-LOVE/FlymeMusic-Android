package com.xthlove.flymemusic.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * 创意工坊数据层（主题投稿 / LX 音源分享码）。
 *
 * 通道：Supabase PostgREST（/rest/v1/workshop_*），建表 SQL 见
 * 仓库 supabase/060_workshop.sql。地址/公开密钥与登录态复用
 * 社区同一套（[SupabaseTogetherConfig] + [CommunityApi.session]，
 * session 加密存储与刷新都归账号同步管理器，工坊不另存 token）。
 *
 * 降级口径与社区一致：未建表（404 / PGRST205 / 42P01）抛
 * [WorkshopError.NotSetup]，UI 给人话空状态说明需执行 SQL；
 * 绝不造假投稿演示。未登录可浏览/预览/安装到本机，投稿与
 * 安装计数需登录（未登录安装不计数，页面如实说明）。
 *
 * 载荷口径：
 * - 主题：只上传 manifest JSON（不带 zip 资产图），preview /
 *   空状态图片引用投稿前剥离；安装走 ThemePack 严格校验。
 * - LX 音源：用户自愿公开分享的脚本正文。App 不内置任何第三方
 *   脚本；工坊里出现的脚本都是投稿者自己公开的，安装前 UI 必须
 *   展示来源/域名/指纹并经用户确认（见 WorkshopPage 风险提示）。
 */
enum class WorkshopKind(val wire: String, val label: String) {
    THEME("theme", "主题"),
    LX_SOURCE("lx_source", "音源"),
    ;

    companion object {
        fun of(wire: String): WorkshopKind? =
            entries.firstOrNull { it.wire == wire }
    }
}

enum class WorkshopSort { FEATURED, HOT, LATEST }

sealed class WorkshopError(message: String) : Exception(message) {
    /** 工坊表还没建（需在 Supabase 执行 supabase/060_workshop.sql）。 */
    class NotSetup : WorkshopError(
        "创意工坊还没开通：需要在 Supabase 执行全部建表 SQL 后才能使用。",
    )

    /** 未登录或登录已过期，写操作被拒。 */
    class AuthRequired : WorkshopError("请先登录账号，再投稿或管理自己的投稿。")
    class Network(detail: String) : WorkshopError("网络连接失败：$detail")
    class Server(val code: Int, detail: String) : WorkshopError(detail)
}

data class WorkshopItem(
    val id: String,
    val ownerId: String,
    val authorName: String,
    val kind: WorkshopKind,
    val sourceLocalId: String,
    val title: String,
    val description: String,
    /** theme=manifest JSON；lx_source={"script": "...", ...}。 */
    val payload: JSONObject,
    val payloadSha256: String,
    val shareCode: String,
    val featured: Boolean,
    val status: String,
    val installCount: Int,
    val createdAt: String,
) {
    val hidden: Boolean get() = status == "hidden"

    companion object {
        fun fromJson(o: JSONObject): WorkshopItem {
            val kind = WorkshopKind.of(o.optString("kind"))
                ?: throw WorkshopError.Server(0, "工坊投稿类型看不懂，刷新重试。")
            val payload = o.optJSONObject("payload")
                ?: throw WorkshopError.Server(0, "工坊投稿内容损坏，刷新重试。")
            return WorkshopItem(
                id = o.optString("id"),
                ownerId = o.optString("owner_id"),
                authorName = o.optString("author_name").ifBlank { "一位听友" },
                kind = kind,
                sourceLocalId = o.optString("source_local_id"),
                title = o.optString("title").ifBlank { "未命名投稿" },
                description = o.optString("description"),
                payload = payload,
                payloadSha256 = o.optString("payload_sha256"),
                shareCode = o.optString("share_code"),
                featured = o.optBoolean("is_featured"),
                status = o.optString("status").ifBlank { "published" },
                installCount = o.optInt("install_count"),
                createdAt = o.optString("created_at"),
            )
        }
    }
}

object WorkshopApi {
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
            throw WorkshopError.Network("工坊服务地址不是 https，已拒绝连接")
        }
        val conn = URL("$base$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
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
            val text = stream?.let { BoundedIo.readTextCapped(it) } ?: ""
            Raw(code, text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: WorkshopError) {
            throw e
        } catch (e: Exception) {
            throw WorkshopError.Network(e.message ?: e.javaClass.simpleName)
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
                throw WorkshopError.NotSetup()
            r.code == 401 || pgCode == "PGRST301" ||
                (r.code == 403 && !authed) ->
                throw WorkshopError.AuthRequired()
            r.code == 403 ->
                throw WorkshopError.Server(r.code, "没有权限做这个操作（可能不是你投稿的内容）。")
            r.code == 409 ->
                throw WorkshopError.Server(r.code, "已经操作过了，不用重复点。")
            r.code == 413 || pgCode == "23514" ->
                throw WorkshopError.Server(r.code, "投稿内容超过大小上限，已拒绝。")
            else -> throw WorkshopError.Server(
                r.code, msg.ifBlank { "工坊服务返回了错误（${r.code}），稍后再试。" },
            )
        }
    }

    /** 严格解析列表：解析不了就抛错，绝不返回空表冒充「真没投稿」。 */
    private fun strictArray(body: String, what: String): JSONArray =
        runCatching { JSONArray(body) }.getOrNull()
            ?: throw WorkshopError.Server(
                0, "${what}数据看不懂（不是空的），刷新重试；" +
                    "反复出现请联系管理员检查云端数据。",
            )

    private fun strictReceipt(body: String, what: String): JSONObject {
        val arr = strictArray(body, what)
        return arr.optJSONObject(0)
            ?: throw WorkshopError.Server(
                0, "${what}结果没确认下来（云端没返回记录），刷新看看。",
            )
    }

    private fun parseItems(body: String, what: String): List<WorkshopItem> {
        val arr = strictArray(body, what)
        return (0 until arr.length()).map { i ->
            val row = arr.optJSONObject(i)
                ?: throw WorkshopError.Server(0, "${what}数据损坏，刷新重试。")
            val item = WorkshopItem.fromJson(row)
            if (item.id.isBlank() || item.ownerId.isBlank() ||
                item.shareCode.isBlank()
            ) {
                throw WorkshopError.Server(0, "${what}数据损坏（缺作者/分享码），刷新重试。")
            }
            item
        }
    }

    /**
     * 带登录态的请求：401 时经账号同步管理器刷新后重试一次
     * （与 CommunityApi.authedRaw 同口径，刷新归管理器管，
     * 避免 refresh token 轮换后旧 token 失效）。
     */
    private suspend fun authedRaw(
        context: Context, store: Store?, method: String, path: String,
        body: String? = null, prefer: String = "",
    ): Pair<Raw, CommunitySession> {
        val s = try {
            CommunityApi.session(context, store, requireAuth = true)!!
        } catch (e: CommunityError.AuthRequired) {
            throw WorkshopError.AuthRequired()
        }
        var r = raw(store, method, path, body, s.accessToken, prefer)
        if (r.code == 401) {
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

    private suspend fun sessionOrNull(
        context: Context, store: Store?,
    ): CommunitySession? = try {
        CommunityApi.session(context, store)
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        null
    }

    private const val COLS =
        "id,owner_id,author_name,kind,source_local_id,title,description," +
            "payload,payload_sha256,share_code,is_featured,status," +
            "install_count,created_at"

    /**
     * 浏览投稿：精选（管理员上架）/ 热门（安装量）/ 最新，
     * 可按类型过滤。未登录可读；被下架的只有作者本人能看到
     * （RLS），列表里标 hidden 供「我的投稿」展示。
     */
    suspend fun list(
        context: Context, store: Store?,
        sort: WorkshopSort, kind: WorkshopKind? = null, limit: Int = 60,
    ): List<WorkshopItem> {
        val s = sessionOrNull(context, store)
        val order = when (sort) {
            WorkshopSort.FEATURED ->
                "is_featured.desc,install_count.desc,created_at.desc"
            WorkshopSort.HOT -> "install_count.desc,created_at.desc"
            WorkshopSort.LATEST -> "created_at.desc"
        }
        val filters = buildString {
            if (sort == WorkshopSort.FEATURED) append("&is_featured=eq.true")
            if (kind != null) append("&kind=eq.${kind.wire}")
            // 公开浏览只看已发布（自己的下架帖在「我的投稿」里看）
            append("&status=eq.published")
        }
        val r = raw(
            store, "GET",
            "/rest/v1/workshop_items?select=$COLS$filters" +
                "&order=$order&limit=${limit.coerceIn(1, 100)}",
            accessToken = s?.accessToken ?: "",
        )
        failIfError(r, authed = s != null)
        return parseItems(r.body, "工坊投稿")
    }

    /** 我的投稿（含被下架的，RLS 只给本人）。未登录抛 AuthRequired。 */
    suspend fun myItems(context: Context, store: Store?): List<WorkshopItem> {
        val (r, s) = authedRaw(
            context, store, "GET",
            "/rest/v1/workshop_items?select=$COLS" +
                "&owner_id=eq.${enc(s0(context, store))}" +
                "&order=created_at.desc&limit=100",
        )
        failIfError(r, authed = true)
        val items = parseItems(r.body, "我的投稿")
        if (items.any { it.ownerId != s.userId }) {
            throw WorkshopError.Server(0, "我的投稿数据对不上（混入了别人的），刷新重试。")
        }
        return items
    }

    // authedRaw 内部已取 session；这里先取 userId 拼过滤条件，
    // 两次取的是同一份加密存储，不会串号（回执再验 owner）。
    private suspend fun s0(context: Context, store: Store?): String = try {
        CommunityApi.session(context, store, requireAuth = true)!!.userId
    } catch (e: CommunityError.AuthRequired) {
        throw WorkshopError.AuthRequired()
    }

    /** 分享码归一化：去空白/连字符、转大写；格式不对返回 null。 */
    fun normalizeShareCode(input: String): String? {
        val code = input.trim().uppercase()
            .replace("-", "").replace(" ", "")
            .removePrefix("FLYME-").removePrefix("FLYME")
        return code.takeIf { it.matches(Regex("^[A-HJ-NP-Z2-9]{8}$")) }
    }

    /** 凭分享码取投稿（预览/安装入口）。不存在返回 null（真不存在）。 */
    suspend fun byShareCode(
        context: Context, store: Store?, codeInput: String,
    ): WorkshopItem? {
        val code = normalizeShareCode(codeInput)
            ?: throw WorkshopError.Server(0, "分享码格式不对：应为 8 位字母数字。")
        val s = sessionOrNull(context, store)
        val r = raw(
            store, "GET",
            "/rest/v1/workshop_items?select=$COLS" +
                "&share_code=eq.${enc(code)}&limit=1",
            accessToken = s?.accessToken ?: "",
        )
        failIfError(r, authed = s != null)
        val items = parseItems(r.body, "分享码投稿")
        val item = items.firstOrNull() ?: return null
        if (item.shareCode != code) {
            throw WorkshopError.Server(0, "分享码投稿对不上，已停止打开。")
        }
        return item
    }

    /**
     * 投稿（或更新同本地作品的已有投稿，分享码不变）。
     * [payload] 由调用方按 kind 组好并先行本地校验；这里再查
     * 大小与必填，云端 check 约束与守卫触发器是最后一道。
     */
    suspend fun publish(
        context: Context, store: Store?,
        kind: WorkshopKind, sourceLocalId: String,
        title: String, description: String, payload: JSONObject,
    ): WorkshopItem {
        val cleanTitle = title.trim().take(80)
        if (cleanTitle.isBlank()) {
            throw WorkshopError.Server(0, "投稿标题不能为空。")
        }
        if (sourceLocalId.isBlank() || sourceLocalId.length > 128) {
            throw WorkshopError.Server(0, "投稿来源标识不对，已停止投稿。")
        }
        val payloadText = payload.toString()
        val cap = if (kind == WorkshopKind.THEME) 256 * 1024 else 2_200_000
        if (payloadText.toByteArray(Charsets.UTF_8).size > cap) {
            throw WorkshopError.Server(0, "投稿内容太大，超过工坊上限。")
        }
        val sha = MessageDigest.getInstance("SHA-256")
            .digest(payloadText.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val s = try {
            CommunityApi.session(context, store, requireAuth = true)!!
        } catch (e: CommunityError.AuthRequired) {
            throw WorkshopError.AuthRequired()
        }
        if (s.userId.isBlank()) throw WorkshopError.AuthRequired()
        val body = JSONObject()
            .put("owner_id", s.userId)
            .put("kind", kind.wire)
            .put("source_local_id", sourceLocalId)
            .put("author_name", s.displayName.take(40))
            .put("title", cleanTitle)
            .put("description", description.trim().take(500))
            .put("payload", payload)
            .put("payload_sha256", sha)
            // share_code / is_featured / status / install_count
            // 一律不传：服务端生成与守卫说了算，传了也会被覆盖
        val (r, _) = authedRaw(
            context, store, "POST",
            "/rest/v1/workshop_items?on_conflict=owner_id,kind,source_local_id",
            body = body.toString(),
            prefer = "resolution=merge-duplicates,return=representation",
        )
        failIfError(r, authed = true)
        val saved = WorkshopItem.fromJson(strictReceipt(r.body, "投稿"))
        if (saved.id.isBlank() || saved.ownerId != s.userId ||
            saved.kind != kind || saved.sourceLocalId != sourceLocalId ||
            saved.shareCode.isBlank()
        ) {
            throw WorkshopError.Server(
                r.code, "投稿结果对不上，已停止确认，请到「我的投稿」核对。",
            )
        }
        return saved
    }

    /** 删除自己的投稿（验回执：RLS 下删别人的也回 2xx 只是删 0 行）。 */
    suspend fun deleteMine(context: Context, store: Store?, itemId: String) {
        val (r, _) = authedRaw(
            context, store, "DELETE",
            "/rest/v1/workshop_items?id=eq.${enc(itemId)}",
            prefer = "return=representation",
        )
        failIfError(r, authed = true)
        val arr = strictArray(r.body, "删除投稿")
        val deleted = (0 until arr.length()).any {
            arr.optJSONObject(it)?.optString("id") == itemId
        }
        if (!deleted) {
            throw WorkshopError.Server(
                403, "这条投稿没删掉：可能不是你的投稿，或已被删除，刷新看看。",
            )
        }
    }

    /**
     * 记录一次安装（登录用户才计数，同一人重复安装只算一次）。
     * 未登录/未建表/网络失败都静默返回 false——本地安装已经完成，
     * 计数失败不该把「已安装」说成失败；UI 不据此报错。
     */
    suspend fun recordInstall(
        context: Context, store: Store?, itemId: String,
    ): Boolean {
        val s = sessionOrNull(context, store) ?: return false
        if (s.userId.isBlank()) return false
        return try {
            val (r, _) = authedRaw(
                context, store, "POST", "/rest/v1/workshop_installs",
                body = JSONObject()
                    .put("item_id", itemId)
                    .put("user_id", s.userId).toString(),
                prefer = "return=representation",
            )
            // 409 = 已记录过，目标状态已达成
            r.code in 200..299 || r.code == 409
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }
}
