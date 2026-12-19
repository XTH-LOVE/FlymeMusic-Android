package com.xthlove.flymemusic.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64

/**
 * 一起听大厅（0.4.0 方案 C）：公开房间列表走 Supabase PostgREST
 * 表 together_rooms（建表 SQL 见仓库 supabase/040_together_lobby.sql，
 * 须在 Supabase 控制台手动执行一次；未执行时本文件所有调用降级，
 * 见 [LobbyResult.available]，私密口令房间完全不受影响）。
 *
 * 信任边界（重要）：大厅行只是「展示信息」，任何人都能往表里写一行
 * 自称某房名/房主（RLS 只能防改别人的行，防不了新造一行）。
 * 因此大厅数据绝不授信：不 pin 公钥、不据此认房主。点房间加入走
 * 原有 SceneTogetherSession.joinByCode —— 先取官网 KV 里房主签名
 * 快照 pin 公钥，KV 没有才 TOFU 接受第一份验签自洽的实时状态，
 * 之后每条状态仍逐条验签（TogetherHostAuth）。大厅行被冒充的
 * 最坏结果是点进去连不上/连到冒充者自己的房间，而冒充者拿不到
 * 真房主私钥，伪造不了真房间的同步状态。
 *
 * 防改行：房主首次发布时生成随机 owner token（只存本机 Store），
 * 表里只存其 SHA-256；update/delete 的 RLS 策略要求请求头
 * X-Lobby-Token 的哈希与行内一致，知道口令的人改不了、删不掉
 * 别人的大厅行（与官网 KV 写令牌同一思路）。
 *
 * 过期清理：房主每 [HEARTBEAT_MS] 心跳 upsert 一次（人数/正在播），
 * updated_at 由服务端触发器强制写 now()（客户端改不了时间）；
 * 列表查询只取 updated_at 在 [FRESH_MS] 内的行，客户端再复核一遍，
 * 房主退出时主动 DELETE，崩溃/断网则靠过期自然消失，不留假房间。
 */
data class LobbyRoom(
    /** 6 位房间口令（加入时走 joinByCode，不直接授信）。 */
    val code: String,
    val roomName: String,
    val hostName: String,
    val memberCount: Int,
    val nowTitle: String,
    val nowArtist: String,
    val isPlaying: Boolean,
    /** 服务端 updated_at（毫秒）；展示「x 秒前更新」与过期复核用。 */
    val updatedAtMs: Long,
)

/**
 * 大厅拉取结果。available=false 表示大厅不可用（未建表/无权限/断网），
 * rooms 必为空、message 是给用户看的人话；available=true 且 rooms
 * 为空才是「现在真没人开公开房」。两者 UI 文案必须分开，
 * 绝不拿假房间填充。
 */
data class LobbyResult(
    val available: Boolean,
    val rooms: List<LobbyRoom> = emptyList(),
    val message: String = "",
)

object TogetherLobby {
    /** 房主心跳间隔：20 秒一次 upsert（人数/正在播随之刷新）。 */
    const val HEARTBEAT_MS = 30_000L

    /** 行新鲜度上限：超过 120 秒没心跳视为房间已结束，列表过滤掉。 */
    const val FRESH_MS = 120_000L

    private const val TABLE = "together_rooms"
    private val memoryTokens = mutableMapOf<String, String>()

    private fun endpoint(store: Store?): String? {
        val base = SupabaseTogetherConfig.url(store)
        // 与实时通道同一规矩：只允许 https，不降级明文
        if (!base.startsWith("https://", ignoreCase = true)) return null
        return "$base/rest/v1/$TABLE"
    }

    private fun headers(store: Store?): Map<String, String> {
        val key = SupabaseTogetherConfig.key(store)
        // publishable key 不是 JWT：只放 apikey 头（anon 角色），
        // 绝不塞进 Authorization: Bearer——云端会把它当无效令牌
        // 拒绝，表现为大厅永远 401。与 AccountSync/CommunityApi
        // 同一口径；大厅不要求登录，没有用户 JWT 可带。
        return mapOf(
            "apikey" to key,
            "Accept" to "application/json",
        )
    }

    /** 本机 owner token（按口令存 Store）；没有就生成一个。 */
    private fun tokenFor(store: Store?, code: String): String {
        memoryTokens[code]?.let { return it }
        store?.getString("togetherLobbyToken:$code", "")
            ?.takeIf { it.isNotBlank() }
            ?.also { memoryTokens[code] = it; return it }
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        memoryTokens[code] = token
        store?.putString("togetherLobbyToken:$code", token)
        return token
    }

    private fun sha256Hex(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * 拉公开房间列表（未过期、按最近更新排序、最多 50 间）。
     * 未建表（404 / PGRST205 / 42P01）与无权限、断网都返回
     * available=false + 人话，不抛异常、不造假数据。
     */
    suspend fun fetchRooms(store: Store?): LobbyResult {
        val base = endpoint(store)
            ?: return LobbyResult(false, message = "大厅地址不是 https，已拒绝连接")
        val since = Instant.ofEpochMilli(System.currentTimeMillis() - FRESH_MS).toString()
        val url = base +
            "?select=code,room_name,host_name,member_count,now_title,now_artist,is_playing,updated_at" +
            "&is_public=eq.true" +
            "&updated_at=gt." + URLEncoder.encode(since, "UTF-8") +
            "&order=updated_at.desc&limit=50"
        val (code, body) = try {
            request("GET", url, null, headers(store))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return LobbyResult(false, message = "大厅暂时连不上，检查网络后点「刷新」重试；私密口令照常可用")
        }
        if (code !in 200..299) return unavailable(code, body)
        val now = System.currentTimeMillis()
        val rooms = try {
            val arr = JSONArray(body)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val roomCode = SceneTogetherShortCode.normalize(o.optString("code"))
                if (roomCode.isEmpty()) return@mapNotNull null
                val updatedAtMs = try {
                    Instant.parse(o.optString("updated_at")).toEpochMilli()
                } catch (e: Exception) {
                    return@mapNotNull null
                }
                // 客户端复核过期（服务端过滤之外再挡一层时钟/缓存问题）；
                // updated_at 明显在未来（>2 分钟）的行也丢弃，不展示可疑行
                if (now - updatedAtMs > FRESH_MS || updatedAtMs - now > 120_000) {
                    return@mapNotNull null
                }
                LobbyRoom(
                    code = roomCode,
                    roomName = o.optString("room_name").take(40),
                    hostName = o.optString("host_name").take(24),
                    memberCount = o.optInt("member_count", 1).coerceIn(1, 999),
                    nowTitle = o.optString("now_title").take(80),
                    nowArtist = o.optString("now_artist").take(80),
                    isPlaying = o.optBoolean("is_playing", false),
                    updatedAtMs = updatedAtMs,
                )
            }.distinctBy { it.code }
        } catch (e: Exception) {
            return LobbyResult(false, message = "大厅数据读不懂，先用私密口令加入吧")
        }
        return LobbyResult(true, rooms)
    }

    /**
     * 房主发布/心跳：upsert 本房间一行（人数/正在播/播放态）。
     * 返回 null=成功；非 null 是给房主看的人话失败原因（大厅未开通/
     * 口令行已被他人占用/断网），房间本身与实时同步不受影响。
     */
    suspend fun publishHeartbeat(
        store: Store?,
        code: String,
        roomName: String,
        hostName: String,
        memberCount: Int,
        nowTitle: String,
        nowArtist: String,
        isPlaying: Boolean,
    ): String? {
        val normalized = SceneTogetherShortCode.normalize(code)
        if (normalized.isEmpty()) return "口令格式不对，无法上大厅"
        val base = endpoint(store) ?: return "大厅地址不是 https，已拒绝连接"
        val token = tokenFor(store, normalized)
        val body = JSONObject().apply {
            put("code", normalized)
            put("room_name", roomName.take(40))
            put("host_name", hostName.take(24))
            put("member_count", memberCount.coerceIn(1, 999))
            put("now_title", nowTitle.take(80))
            put("now_artist", nowArtist.take(80))
            put("is_playing", isPlaying)
            put("is_public", true)
            put("owner_token_hash", sha256Hex(token))
            // updated_at 不传：服务端触发器强制 now()，防伪造新鲜度
        }.toString()
        val (status, respBody) = try {
            request(
                "POST", "$base?on_conflict=code", body,
                headers(store) + mapOf(
                    "Content-Type" to "application/json",
                    "Prefer" to "resolution=merge-duplicates,return=minimal",
                    "X-Lobby-Token" to token,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return "大厅暂时连不上，房间照常可用，稍后自动重试上大厅"
        }
        return when {
            status in 200..299 -> null
            isTableMissing(status, respBody) ->
                "大厅还没开通（服务端未建表），房间照常可用，朋友用口令加入"
            status == 401 || status == 403 ->
                "这个口令的大厅行已被占用或无权更新，房间照常可用"
            else -> "上大厅失败（$status），房间照常可用，稍后自动重试"
        }
    }

    /** 房主退出/转私密：删掉大厅行；失败靠过期清理兜底，不阻塞退出。 */
    suspend fun removeRoom(store: Store?, code: String) {
        val normalized = SceneTogetherShortCode.normalize(code)
        if (normalized.isEmpty()) return
        val base = endpoint(store) ?: return
        val token = memoryTokens[normalized]
            ?: store?.getString("togetherLobbyToken:$normalized", "")
                ?.takeIf { it.isNotBlank() } ?: return
        try {
            request(
                "DELETE", "$base?code=eq.$normalized", null,
                headers(store) + mapOf(
                    "Prefer" to "return=minimal",
                    "X-Lobby-Token" to token,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 删不掉就等 90 秒过期，绝不因此卡住退出房间
        }
    }

    private fun isTableMissing(status: Int, body: String): Boolean =
        status == 404 || body.contains("PGRST205") ||
            body.contains("42P01") ||
            (body.contains("together_rooms") &&
                (body.contains("schema cache") || body.contains("does not exist")))

    private fun unavailable(status: Int, body: String): LobbyResult = when {
        isTableMissing(status, body) -> LobbyResult(
            false,
            message = "大厅还没开通：服务端还没建 together_rooms 表" +
                "（执行仓库 supabase/040_together_lobby.sql 后即可）。" +
                "私密口令房间照常可用。",
        )
        status == 401 || status == 403 -> LobbyResult(
            false,
            message = "大厅暂时无权读取（服务端权限未放行），私密口令照常可用。",
        )
        else -> LobbyResult(
            false,
            message = "大厅暂时不可用（$status），私密口令照常可用。",
        )
    }

    /** 最小 PostgREST 请求：返回 (HTTP 码, 响应文本)，网络异常抛给调用方映射。 */
    private suspend fun request(
        method: String,
        url: String,
        jsonBody: String?,
        headers: Map<String, String>,
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.setRequestProperty("User-Agent", Http.UA)
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (jsonBody != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let {
                BoundedIo.readTextCapped(it)
            } ?: ""
            status to text
        } finally {
            conn.disconnect()
        }
    }
}
