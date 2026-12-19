package com.xthlove.flymemusic.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 账号与云同步（0.4.0 方案 A）。
 *
 * 登录三条路，共用同一套会话/同步：
 * 1) 用户名+密码（默认，无邮箱可用）：Supabase Auth 只认邮箱，
 *    App 内部把用户名映射成合成邮箱走 /auth/v1/signup 与
 *    /auth/v1/token?grant_type=password（映射规则见
 *    [syntheticEmailForUsername]：旧式纯字母/数字/下划线用户名
 *    原样作邮箱前缀兼容老账号，中文等其余名字编码后作前缀，
 *    显示时再解码还原）。合成邮箱从不外显、也收不到任何邮件
 *    ——所以这类账号密码忘了无法找回，UI 必须明说。
 *    **前置条件（App 内改不了）**：云端后台
 *    Authentication → Providers → Email 必须关掉 Confirm email，
 *    否则注册后云端等一封永远到不了的确认信、不会返回会话，
 *    账号建了也登不进。注册前 App 先查 /auth/v1/settings 的
 *    mailer_autoconfirm，没关就直接报错、不创建这种死账号
 *    （实测当前项目该值为 false，这就是登不上的唯一卡点）；
 *    关掉之前已注册的未确认账号，关掉后仍可能登不进，需管理员
 *    在后台手动确认或删掉后重新注册。
 * 2) Magic Link 邮箱链接（保留为选项；免费版邮件模板改不了、
 *    加不了数字验证码）。POST /auth/v1/otp 带
 *    redirect_to=flymemusic://auth-callback 发邮件，用户点链接后
 *    云端跳回 App、fragment 带 access/refresh token，
 *    [AccountSyncManager.handleAuthCallback] 解析存会话；数字验证码
 *    （/auth/v1/verify）保留为备选，邮件模板将来配了验证码可用。
 *    前置条件：云端后台 Redirect URLs 白名单须含
 *    flymemusic://auth-callback，否则链接跳 Site URL 回不来。
 *    邮箱账号的好处是能靠邮箱重新登录（等同找回）。
 * 会话（access/refresh token）经
 * Android Keystore AES-GCM 加密存本机，不进 Store JSON、不进备份；
 * access token 到期前自动用 refresh token 刷新，刷新被拒才要求
 * 重新登录。退出只清本机会话，本地数据原样保留。
 *
 * 同步：PostgREST 两张表（建表 SQL 见仓库 supabase/040_account_sync.sql，
 * RLS 仅本人读写）：
 * - profiles：昵称/头像链接；
 * - user_data：按 kind 分段的 JSON（favorites / playlists / stats /
 *   settings / theme），upsert 上传、pull 拉取后本地合并再回传。
 *
 * 冲突合并口径：
 * - 收藏/歌单/已收藏歌单：并集；删除带墓碑时间戳，删除晚于加入才
 *   真删，不会被另一台设备「复活」；同歌单两边都改过时名字取较新
 *   一边、曲目取并集；
 * - 设置/主题：整段后写胜（各自计时），两边不重叠的键取并集；
 *   密钥/服务器地址/同意记录等不在白名单内，永不上云；
 * - 统计：播放事件按（时刻+曲目）并集，同一事件时长取较大值，
 *   总量因此只增不减（取大）；清空统计带 clearedAt，之前的事件
 *   同步时丢弃。
 *
 * 降级：不登录本地功能全部可用；云端表未建/网络失败时如实提示、
 * 本地照常使用，绝不假报同步成功。项目地址/公开密钥与一起听共用
 * 一份配置（设置可改，留空恢复默认；改项目会退出当前登录）。
 */

data class AccountProfile(
    val nickname: String = "",
    val avatarUrl: String = "",
    val updatedAt: Long = 0L,
    /**
     * 本机选图头像的文件路径（filesDir/avatar/ 下的裁剪图）。
     * 只存本机缓存、永不上云；显示时优先于 [avatarUrl]。
     * 云端资料更新胜出（另一台设备改了头像）时它会被丢弃，
     * 跟随云端头像，不在本机留一张过期的脸。
     */
    val localAvatarPath: String = "",
    /**
     * 这份资料属于哪个账号。资料缓存必须绑 userId：换账号登录时
     * 上一个账号的昵称/头像绝不能串到新账号（更不能被同步合并
     * 推上新账号的云端）。空 = 未绑定（旧版缓存/未登录资料），
     * 一律不展示、不合并、不上云。
     */
    val userId: String = "",
)

/** 资料是否确实属于该账号（未绑定或属于别人都算否）。 */
internal fun AccountProfile.boundTo(userId: String): Boolean =
    userId.isNotBlank() && this.userId == userId

data class AccountSession(
    val userId: String,
    val email: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMs: Long,
)

enum class AccountSyncStatus { SignedOut, Idle, Syncing, Error, NeedsSetup }

data class AccountState(
    val session: AccountSession? = null,
    val profile: AccountProfile? = null,
    val status: AccountSyncStatus = AccountSyncStatus.SignedOut,
    val message: String = "未登录，本地功能全部可用",
    val lastSyncAt: Long = 0L,
    val autoSync: Boolean = true,
) {
    val signedIn: Boolean get() = session != null
    val syncing: Boolean get() = status == AccountSyncStatus.Syncing
}

/** 给用户看的人话错误；needsSetup=云端表未建，authExpired=需重新登录。 */
class AccountException(
    message: String,
    val needsSetup: Boolean = false,
    val authExpired: Boolean = false,
) : Exception(message)

// ---------------- 用户名账号（合成邮箱映射，纯逻辑，可单测） ----------------

/**
 * 用户名账号的合成邮箱域名：Supabase Auth 只认邮箱，App 内部把
 * 用户名映射成合成邮箱（映射规则见 [syntheticEmailForUsername]）。
 * 该域名只作账号标识、从不外显，也没有任何邮箱服务——确认信/
 * 找回信永远发不到，所以云端必须关掉 Confirm email 才能注册即
 * 登录（见文件头注释），且这类账号密码忘了无法找回。改域名等于
 * 换一套账号，老账号全失效，绝不能随手改。
 */
const val USERNAME_EMAIL_DOMAIN = "users.flyme-music.app"

/**
 * 旧版用户名规则（3–20 位小写字母/数字/下划线，规范化后判定）：
 * 这类名字历史上直接作合成邮箱前缀（foo@users.flyme-music.app），
 * 映射必须保持原样，老账号才能继续登录；其余名字走编码映射。
 */
private val LEGACY_USERNAME_REGEX = Regex("^[a-z0-9_]{3,20}$")

/** 用户名最长字数（按 Unicode 字符数算，中文一字算一字）。 */
const val USERNAME_MAX_LENGTH = 24

/** 邮箱前缀（@ 之前）的长度上限，编码后的用户名也不能超过。 */
private const val MAX_EMAIL_LOCAL_LENGTH = 64

/** 编码映射的前缀；旧版用户名不含连字符，不会与编码结果撞车。 */
private const val ENCODED_USERNAME_PREFIX = "u-"

/** 用户名可用的标点（字母/数字之外）；其余字符一律不收。 */
private val USERNAME_PUNCTUATION = setOf(
    '_'.code, '-'.code, '·'.code, '・'.code, '•'.code,
    '.'.code, '~'.code, '\''.code, '’'.code,
)

/**
 * 单个字符（Unicode 码点）能不能出现在用户名里：任意语言的
 * 字母/数字（含中文）、组合音标（如带重音的字母拆开写时），
 * 以及 _ - · . 等常用标点。空格、@、控制字符、表情符号不收。
 */
fun isAllowedUsernameCodePoint(codePoint: Int): Boolean =
    Character.isLetterOrDigit(codePoint) ||
        codePoint in USERNAME_PUNCTUATION ||
        Character.getType(codePoint) ==
            Character.NON_SPACING_MARK.toInt() ||
        Character.getType(codePoint) ==
            Character.COMBINING_SPACING_MARK.toInt()

/** 字符串拆成 Unicode 码点列表（增补平面字符不拆成两半）。 */
private fun codePointsOf(s: String): List<Int> {
    val out = ArrayList<Int>(s.length)
    var i = 0
    while (i < s.length) {
        val cp = Character.codePointAt(s, i)
        out.add(cp)
        i += Character.charCount(cp)
    }
    return out
}

/**
 * 输入框过滤：只留用户名可用字符，最多 [USERNAME_MAX_LENGTH] 字。
 * 保留大小写原样（规范化在校验/提交时做），粘贴进来的空格、@
 * 等会被直接去掉，与旧版输入框行为一致。
 */
fun filterUsernameInput(raw: String): String {
    val sb = StringBuilder()
    var count = 0
    for (cp in codePointsOf(raw)) {
        if (count >= USERNAME_MAX_LENGTH) break
        if (isAllowedUsernameCodePoint(cp)) {
            sb.appendCodePoint(cp)
            count++
        }
    }
    return sb.toString()
}

/** 规范化形式：去首尾空白、统一小写（不分大小写，与旧版一致）。 */
private fun canonicalUsername(raw: String): String =
    raw.trim().lowercase(Locale.US)

/** 规范化用户名（去空白、转小写）；不合法返回 null。 */
fun normalizedUsername(raw: String): String? =
    canonicalUsername(raw).takeIf { usernameError(it) == null }

/**
 * 用户名校验的人话错误；合法返回 null。
 * 规则：1–24 字，中文/任意字母数字 + _ - · . 等常用标点；
 * 至少含一个字母或数字（旧版纯下划线名如 ___ 除外，保老账号
 * 能登录）；不能以标点开头或结尾（下划线除外，同旧版）；
 * 编码进合成邮箱前缀后不能超过 64 字符——中文一字占 3 字节，
 * 纯中文名实际最多约 12 字，超了在这里说人话拦下。
 */
fun usernameError(raw: String): String? {
    val name = canonicalUsername(raw)
    if (name.isEmpty()) return "先填一个用户名"
    val codePoints = codePointsOf(name)
    if (codePoints.size > USERNAME_MAX_LENGTH) {
        return "用户名最多 $USERNAME_MAX_LENGTH 个字"
    }
    if (codePoints.any { !isAllowedUsernameCodePoint(it) }) {
        return "用户名可以用中文、字母、数字和 _ - · .，" +
            "不能有空格、@ 等符号"
    }
    if (!LEGACY_USERNAME_REGEX.matches(name)) {
        if (codePoints.none { Character.isLetterOrDigit(it) }) {
            return "用户名里至少要有一个中文、字母或数字"
        }
        fun isEdgeOk(cp: Int): Boolean =
            Character.isLetterOrDigit(cp) || cp == '_'.code ||
                Character.getType(cp) ==
                    Character.NON_SPACING_MARK.toInt() ||
                Character.getType(cp) ==
                    Character.COMBINING_SPACING_MARK.toInt()
        if (!Character.isLetterOrDigit(codePoints.first()) &&
            codePoints.first() != '_'.code
        ) {
            return "用户名要以中文、字母、数字或下划线开头"
        }
        if (!isEdgeOk(codePoints.last())) {
            return "用户名要以中文、字母、数字或下划线结尾"
        }
    }
    if (usernameLocalPart(name).length > MAX_EMAIL_LOCAL_LENGTH) {
        return "这个名字太长了：中文等字符占位多，" +
            "中文名最多约 12 个字，缩短一点再试"
    }
    return null
}

/** base32hex 字母表（小写，邮箱前缀不分大小写也不会丢信息）。 */
private const val BASE32HEX_ALPHABET = "0123456789abcdefghijklmnopqrstuv"

/** 字节 -> base32hex（无填充符，邮箱前缀里不放 =）。 */
private fun base32HexEncode(bytes: ByteArray): String {
    val sb = StringBuilder((bytes.size * 8 + 4) / 5)
    var buffer = 0
    var bits = 0
    for (b in bytes) {
        buffer = (buffer shl 8) or (b.toInt() and 0xFF)
        bits += 8
        while (bits >= 5) {
            bits -= 5
            sb.append(BASE32HEX_ALPHABET[(buffer shr bits) and 31])
        }
        buffer = buffer and ((1 shl bits) - 1)
    }
    if (bits > 0) {
        sb.append(BASE32HEX_ALPHABET[(buffer shl (5 - bits)) and 31])
    }
    return sb.toString()
}

/** base32hex -> 字节；含非法字符或长度不可能时返回 null。 */
private fun base32HexDecode(text: String): ByteArray? {
    if (text.isEmpty()) return null
    val out = ArrayList<Byte>(text.length * 5 / 8)
    var buffer = 0
    var bits = 0
    for (ch in text) {
        val value = BASE32HEX_ALPHABET.indexOf(ch)
        if (value < 0) return null
        buffer = (buffer shl 5) or value
        bits += 5
        if (bits >= 8) {
            bits -= 8
            out.add(((buffer shr bits) and 0xFF).toByte())
        }
        buffer = buffer and ((1 shl bits) - 1)
    }
    // 尾部填充位必须全 0，且重新编码须与原文一致（规范形式），
    // 否则不是本 App 编出来的名字，不硬解。
    if (buffer != 0) return null
    val bytes = ByteArray(out.size) { out[it] }
    if (base32HexEncode(bytes) != text) return null
    return bytes
}

/**
 * 规范化用户名对应的合成邮箱前缀（@ 之前）：
 * - 旧版名字（3–20 位小写字母/数字/下划线）原样返回，兼容老账号；
 * - 其余名字（中文、带 - · . 、1–2 位、21–24 位等）编码为
 *   「u-」+ base32hex(UTF-8 字节)，结果只含小写字母/数字/连字符，
 *   是合法邮箱前缀且可逆（见 [accountUsernameOf] 解码还原）。
 *   字面叫 u-xxxx 的名字也会被再编码一层，不会与编码结果撞车。
 */
private fun usernameLocalPart(canonicalName: String): String =
    if (LEGACY_USERNAME_REGEX.matches(canonicalName)) {
        canonicalName
    } else {
        ENCODED_USERNAME_PREFIX +
            base32HexEncode(canonicalName.toByteArray(Charsets.UTF_8))
    }

/**
 * 用户名对应的合成邮箱（注册/登录实际提交给云端的地址）；
 * 用户名不合法返回 null。合成邮箱只作账号标识，绝不外显。
 */
fun syntheticEmailForUsername(raw: String): String? =
    normalizedUsername(raw)?.let {
        "${usernameLocalPart(it)}@$USERNAME_EMAIL_DOMAIN"
    }

/** 密码校验的人话错误；合法返回 null（6–72 位，72 是云端上限）。 */
fun passwordError(raw: String): String? = when {
    raw.isEmpty() -> "先填密码"
    raw.length < 6 -> "密码至少 6 位"
    raw.length > 72 -> "密码最多 72 位"
    else -> null
}

/**
 * 密码强度 0–3（弱/中/强/很强）+ 人话提示，仅作引导不拦截：
 * 长度与字符种类（小写/大写/数字/符号）各计分。太短直接 0。
 */
fun passwordStrength(raw: String): Pair<Int, String> {
    if (raw.length < 6) return 0 to "至少 6 位，建议 10 位以上"
    var score = 0
    if (raw.length >= 10) score++
    if (raw.length >= 14) score++
    val kinds = listOf(
        raw.any { it.isLowerCase() }, raw.any { it.isUpperCase() },
        raw.any { it.isDigit() }, raw.any { !it.isLetterOrDigit() },
    ).count { it }
    if (kinds >= 2) score++
    if (kinds >= 3) score++
    val level = when {
        score >= 4 -> 3
        score >= 3 -> 2
        score >= 1 -> 1
        else -> 0
    }
    val hint = when (level) {
        3 -> "很强，记住它——忘了找不回"
        2 -> "强"
        1 -> "中等，加长一点或混入数字符号更稳"
        else -> "偏弱，换个长一点、带数字的"
    }
    return level to hint
}

/**
 * 合成邮箱对应的用户名（显示名）；普通邮箱账号返回 null。
 * 编码前缀（u- + base32hex）解码还原成原用户名（中文等）；
 * 解不出来、或解出的名字按规则本不该走编码（伪造/外部建的
 * 账号）时原样返回前缀，不冒充别人的名字。
 */
fun accountUsernameOf(email: String): String? {
    val suffix = "@$USERNAME_EMAIL_DOMAIN"
    val lower = email.trim().lowercase(Locale.US)
    if (!lower.endsWith(suffix)) return null
    val local = lower.removeSuffix(suffix)
    if (local.isBlank()) return null
    if (local.startsWith(ENCODED_USERNAME_PREFIX)) {
        val bytes = base32HexDecode(
            local.removePrefix(ENCODED_USERNAME_PREFIX),
        )
        if (bytes != null) {
            val decoded = String(bytes, Charsets.UTF_8)
            // 严格校验：合法 UTF-8、本身是规范化用户名、且重新
            // 映射恰好得到这个前缀，三者齐了才认是编码名字。
            if (decoded.toByteArray(Charsets.UTF_8).contentEquals(bytes) &&
                normalizedUsername(decoded) == decoded &&
                usernameLocalPart(decoded) == local
            ) {
                return decoded
            }
        }
    }
    return local
}

/** 账号对外显示名：用户名账号显示 @用户名，绝不露合成邮箱。 */
fun accountDisplayId(email: String): String =
    accountUsernameOf(email)?.let { "@$it" } ?: email

/**
 * 解析 /auth/v1/settings 里的 mailer_autoconfirm：
 * true=云端关了邮箱确认、注册直接返回会话；false=开着确认，
 * 用户名账号注册了也登不进（确认信发不到合成邮箱）；
 * 字段缺失/响应看不懂返回 null，调用方按「预检没结果」处理，
 * 不拦截正常注册。
 */
internal fun parseMailerAutoconfirm(settingsBody: String): Boolean? {
    val obj = runCatching { JSONObject(settingsBody) }.getOrNull()
        ?: return null
    // 只认布尔值：字段缺失/为 null/类型不对都算预检没结果，
    // 不能把「看不懂」误判成 false 去拦截注册。
    return obj.opt("mailer_autoconfirm") as? Boolean
}

// ---------------- 同步数据模型与合并（纯逻辑，可单测） ----------------

internal data class FavEntry(val track: Track, val addedAt: Long)

internal data class FavoritesSync(
    val entries: List<FavEntry> = emptyList(),
    val removed: Map<String, Long> = emptyMap(),
    val updatedAt: Long = 0L,
)

internal data class PlaylistEntry(val playlist: UserPlaylist, val updatedAt: Long)

internal data class SavedEntry(val summary: PlaylistSummary, val addedAt: Long) {
    val syncKey: String get() = "${summary.source}:${summary.id}"
}

internal data class PlaylistsSync(
    val playlists: List<PlaylistEntry> = emptyList(),
    val deleted: Map<String, Long> = emptyMap(),
    val saved: List<SavedEntry> = emptyList(),
    val savedRemoved: Map<String, Long> = emptyMap(),
    val updatedAt: Long = 0L,
)

internal data class StatsSync(
    val events: List<PlayEvent> = emptyList(),
    val clearedAt: Long = 0L,
    val updatedAt: Long = 0L,
)

internal data class SettingsSync(
    val values: Map<String, Any> = emptyMap(),
    val updatedAt: Long = 0L,
)

/** 墓碑保留期：超过半年的删除记录在合并时清理，避免无限膨胀。 */
internal const val TOMBSTONE_KEEP_MS = 180L * 24 * 3600 * 1000

private fun mergeTombstones(
    a: Map<String, Long>, b: Map<String, Long>, now: Long,
): Map<String, Long> {
    val out = HashMap<String, Long>()
    for ((k, v) in a.entries + b.entries) {
        val cur = out[k]
        if (cur == null || v > cur) out[k] = v
    }
    return out.filterValues { it > now - TOMBSTONE_KEEP_MS }
}

/** 同一首歌两边信息互补：本机路径/封面优先保留有的那份。 */
private fun richerTrack(newer: Track, older: Track): Track = newer.copy(
    localUri = newer.localUri.ifBlank { older.localUri },
    coverUrl = newer.coverUrl.ifBlank { older.coverUrl },
    extra = newer.extra.ifBlank { older.extra },
)

internal fun mergeFavorites(
    a: FavoritesSync, b: FavoritesSync, now: Long = System.currentTimeMillis(),
): FavoritesSync {
    val removed = mergeTombstones(a.removed, b.removed, now)
    val byKey = LinkedHashMap<String, FavEntry>()
    for (entry in a.entries + b.entries) {
        val cur = byKey[entry.track.key]
        byKey[entry.track.key] = when {
            cur == null -> entry
            entry.addedAt >= cur.addedAt ->
                entry.copy(track = richerTrack(entry.track, cur.track))
            else -> cur.copy(track = richerTrack(cur.track, entry.track))
        }
    }
    val entries = byKey.values
        .filter { (removed[it.track.key] ?: 0L) <= it.addedAt }
        .sortedByDescending { it.addedAt }
    return FavoritesSync(
        entries = entries,
        removed = removed,
        updatedAt = maxOf(a.updatedAt, b.updatedAt),
    )
}

internal fun mergePlaylists(
    a: PlaylistsSync, b: PlaylistsSync, now: Long = System.currentTimeMillis(),
): PlaylistsSync {
    val deleted = mergeTombstones(a.deleted, b.deleted, now)
    val byId = LinkedHashMap<String, PlaylistEntry>()
    for (entry in a.playlists + b.playlists) {
        val cur = byId[entry.playlist.id]
        byId[entry.playlist.id] = if (cur == null) entry else {
            val (newer, older) =
                if (entry.updatedAt >= cur.updatedAt) entry to cur else cur to entry
            // 名字/创建时间取较新一边，曲目取并集（较新顺序在前）
            val tracks = LinkedHashMap<String, Track>()
            newer.playlist.tracks.forEach { tracks[it.key] = it }
            older.playlist.tracks.forEach { t ->
                val existing = tracks[t.key]
                tracks[t.key] =
                    if (existing == null) t else richerTrack(existing, t)
            }
            PlaylistEntry(
                playlist = UserPlaylist(
                    id = newer.playlist.id,
                    name = newer.playlist.name,
                    tracks = tracks.values.toMutableList(),
                    createdAt = newer.playlist.createdAt,
                ),
                updatedAt = maxOf(newer.updatedAt, older.updatedAt),
            )
        }
    }
    val playlists = byId.values
        .filter { (deleted[it.playlist.id] ?: 0L) <= it.updatedAt }
        .sortedBy { it.playlist.createdAt }

    val savedRemoved = mergeTombstones(a.savedRemoved, b.savedRemoved, now)
    val savedByKey = LinkedHashMap<String, SavedEntry>()
    for (entry in a.saved + b.saved) {
        val cur = savedByKey[entry.syncKey]
        if (cur == null || entry.addedAt >= cur.addedAt) {
            savedByKey[entry.syncKey] = entry
        }
    }
    val saved = savedByKey.values
        .filter { (savedRemoved[it.syncKey] ?: 0L) <= it.addedAt }
        .sortedByDescending { it.addedAt }

    return PlaylistsSync(
        playlists = playlists,
        deleted = deleted,
        saved = saved,
        savedRemoved = savedRemoved,
        updatedAt = maxOf(a.updatedAt, b.updatedAt),
    )
}

internal fun mergeStats(a: StatsSync, b: StatsSync): StatsSync {
    val clearedAt = maxOf(a.clearedAt, b.clearedAt)
    val byIdentity = LinkedHashMap<String, PlayEvent>()
    for (e in a.events + b.events) {
        if (clearedAt > 0 && e.at <= clearedAt) continue
        val identity = "${e.at}|${e.trackKey}|${e.name}"
        val cur = byIdentity[identity]
        // 同一事件两边时长不一致（播放中回写进度不同）取较大值
        if (cur == null || e.durationMs > cur.durationMs) {
            byIdentity[identity] = e
        }
    }
    return StatsSync(
        events = byIdentity.values.sortedBy { it.at }.takeLast(5000),
        clearedAt = clearedAt,
        updatedAt = maxOf(a.updatedAt, b.updatedAt),
    )
}

/** 设置/主题：整段后写胜，不重叠的键取并集。 */
internal fun mergeSettings(a: SettingsSync, b: SettingsSync): SettingsSync {
    val (winner, loser) = if (a.updatedAt >= b.updatedAt) a to b else b to a
    return SettingsSync(
        values = loser.values + winner.values,
        updatedAt = maxOf(a.updatedAt, b.updatedAt),
    )
}

// ---------------- payload 编解码 ----------------

/** 上云的曲目剥掉本机文件路径（换台设备也打不开，只会误导播放）。 */
private fun Track.forCloud(): Track = copy(localUri = "")

internal fun FavoritesSync.toJson(): JSONObject = JSONObject().apply {
    put("v", 1); put("updatedAt", updatedAt)
    put("items", JSONArray(entries.map { e ->
        JSONObject().put("addedAt", e.addedAt)
            .put("track", e.track.forCloud().toJson())
    }))
    put("removed", JSONObject(removed))
}

internal fun parseFavoritesSync(o: JSONObject?): FavoritesSync {
    if (o == null) return FavoritesSync()
    val items = o.optJSONArray("items")
    val entries = mutableListOf<FavEntry>()
    if (items != null) for (i in 0 until items.length()) {
        val item = items.optJSONObject(i) ?: continue
        val trackObj = item.optJSONObject("track") ?: continue
        val track = runCatching { Track.fromJson(trackObj) }.getOrNull()
            ?: continue
        if (track.id.isBlank()) continue
        entries.add(FavEntry(track, item.optLong("addedAt")))
    }
    return FavoritesSync(
        entries = entries,
        removed = o.optJSONObject("removed").toLongMap(),
        updatedAt = o.optLong("updatedAt"),
    )
}

internal fun PlaylistsSync.toJson(): JSONObject = JSONObject().apply {
    put("v", 1); put("updatedAt", updatedAt)
    put("playlists", JSONArray(playlists.map { e ->
        JSONObject().put("updatedAt", e.updatedAt)
            .put("playlist", JSONObject().apply {
                put("id", e.playlist.id); put("name", e.playlist.name)
                put("createdAt", e.playlist.createdAt)
                put("tracks", JSONArray(
                    e.playlist.tracks.map { it.forCloud().toJson() },
                ))
            })
    }))
    put("deleted", JSONObject(deleted))
    put("saved", JSONArray(saved.map { e ->
        JSONObject().put("addedAt", e.addedAt)
            .put("summary", e.summary.toJson())
    }))
    put("savedRemoved", JSONObject(savedRemoved))
}

internal fun parsePlaylistsSync(o: JSONObject?): PlaylistsSync {
    if (o == null) return PlaylistsSync()
    val playlists = mutableListOf<PlaylistEntry>()
    val arr = o.optJSONArray("playlists")
    if (arr != null) for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        val pObj = item.optJSONObject("playlist") ?: continue
        val playlist = runCatching { UserPlaylist.fromJson(pObj) }.getOrNull()
            ?: continue
        if (playlist.id.isBlank()) continue
        playlists.add(PlaylistEntry(playlist, item.optLong("updatedAt")))
    }
    val saved = mutableListOf<SavedEntry>()
    val savedArr = o.optJSONArray("saved")
    if (savedArr != null) for (i in 0 until savedArr.length()) {
        val item = savedArr.optJSONObject(i) ?: continue
        val sObj = item.optJSONObject("summary") ?: continue
        val summary = runCatching { PlaylistSummary.fromJson(sObj) }
            .getOrNull() ?: continue
        if (summary.id.isBlank()) continue
        saved.add(SavedEntry(summary, item.optLong("addedAt")))
    }
    return PlaylistsSync(
        playlists = playlists,
        deleted = o.optJSONObject("deleted").toLongMap(),
        saved = saved,
        savedRemoved = o.optJSONObject("savedRemoved").toLongMap(),
        updatedAt = o.optLong("updatedAt"),
    )
}

internal fun StatsSync.toJson(): JSONObject = JSONObject().apply {
    put("v", 1); put("updatedAt", updatedAt); put("clearedAt", clearedAt)
    put("events", JSONArray(events.map { it.toJson() }))
}

internal fun parseStatsSync(o: JSONObject?): StatsSync {
    if (o == null) return StatsSync()
    val arr = o.optJSONArray("events")
    val events = mutableListOf<PlayEvent>()
    if (arr != null) for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        runCatching { PlayEvent.fromJson(item) }.getOrNull()
            ?.let { events.add(it) }
    }
    return StatsSync(
        events = events,
        clearedAt = o.optLong("clearedAt"),
        updatedAt = o.optLong("updatedAt"),
    )
}

internal fun SettingsSync.toJson(): JSONObject = JSONObject().apply {
    put("v", 1); put("updatedAt", updatedAt)
    put("values", JSONObject(values))
}

internal fun parseSettingsSync(
    o: JSONObject?, allowedKeys: Set<String>,
): SettingsSync {
    if (o == null) return SettingsSync()
    val valuesObj = o.optJSONObject("values") ?: return SettingsSync(
        updatedAt = o.optLong("updatedAt"),
    )
    val values = LinkedHashMap<String, Any>()
    val keys = valuesObj.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        if (key !in allowedKeys) continue // 云端塞的非白名单键一律不落地
        val v = valuesObj.opt(key)
        if (v is String || v is Boolean || v is Int ||
            v is Long || v is Double
        ) values[key] = v
    }
    return SettingsSync(values, o.optLong("updatedAt"))
}

private fun JSONObject?.toLongMap(): Map<String, Long> {
    if (this == null) return emptyMap()
    val out = LinkedHashMap<String, Long>()
    val keys = keys()
    while (keys.hasNext()) {
        val key = keys.next()
        val v = optLong(key)
        if (v > 0) out[key] = v
    }
    return out
}

// ---------------- 云端 payload 结构校验（防洗云端） ----------------

/**
 * 云端某段 payload 是否结构完好；完好返回 null，损坏返回人话
 * 原因。同步合并前必须逐段校验：旧版 parse* 对损坏字段一律
 * 按空处理（items 不是数组就当没收藏、payload 不是对象就当
 * 这段不存在），随后把合并结果整段回写云端——云端原本的
 * 数据就被一份「解析失败的空」洗掉了，且不可恢复。现在任一
 * 段损坏就整轮中止同步：不合并、不回写本机、不上传，云端
 * 原样保留，用户看到明确原因。只校验本 App 自己写出的结构
 * （v=1）；未来版本（v>1）也中止，旧版 App 不许把新版数据
 * 按旧结构解析后洗掉。
 */
internal fun validateRemoteSection(
    kind: String,
    payload: JSONObject,
    settingsKeys: Set<String> = emptySet(),
): String? {
    fun bad(what: String) = "云端「$kind」数据损坏（$what）"
    val v = payload.opt("v")
    if (v != null && v !== JSONObject.NULL) {
        if (v !is Number) return bad("版本号不是数字")
        if (v.toInt() != 1) {
            return "云端「$kind」是更新版本的数据（v=${v.toInt()}），" +
                "当前版本读不懂"
        }
    }
    val updatedAt = payload.opt("updatedAt")
    if (updatedAt !is Number || updatedAt.toLong() < 0) {
        return bad("缺少有效的更新时间")
    }
    fun longMap(name: String): String? {
        val o = payload.opt(name) as? JSONObject
            ?: return bad("$name 不是对象")
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val value = o.opt(k)
            if (k.isBlank() || value !is Number || value.toLong() < 0) {
                return bad("$name 里有无效记录")
            }
        }
        return null
    }
    fun trackOk(o: Any?): Boolean {
        val t = o as? JSONObject ?: return false
        val id = t.opt("id") as? String ?: return false
        if (id.isBlank()) return false
        val artists = t.opt("artists")
        if (artists != null && artists !== JSONObject.NULL) {
            val arr = artists as? JSONArray ?: return false
            for (i in 0 until arr.length()) {
                if (arr.opt(i) !is String) return false
            }
        }
        return true
    }
    return when (kind) {
        "favorites" -> {
            val items = payload.opt("items") as? JSONArray
                ?: return bad("items 不是数组")
            for (i in 0 until items.length()) {
                val item = items.opt(i) as? JSONObject
                    ?: return bad("第 ${i + 1} 条收藏不是对象")
                val addedAt = item.opt("addedAt")
                if (addedAt !is Number || addedAt.toLong() < 0) {
                    return bad("第 ${i + 1} 条收藏时间无效")
                }
                if (!trackOk(item.opt("track"))) {
                    return bad("第 ${i + 1} 条收藏曲目无效")
                }
            }
            longMap("removed")
        }
        "playlists" -> {
            val playlists = payload.opt("playlists") as? JSONArray
                ?: return bad("playlists 不是数组")
            for (i in 0 until playlists.length()) {
                val item = playlists.opt(i) as? JSONObject
                    ?: return bad("第 ${i + 1} 个歌单不是对象")
                val at = item.opt("updatedAt")
                if (at !is Number || at.toLong() < 0) {
                    return bad("第 ${i + 1} 个歌单时间无效")
                }
                val pl = item.opt("playlist") as? JSONObject
                    ?: return bad("第 ${i + 1} 个歌单内容无效")
                if ((pl.opt("id") as? String).isNullOrBlank()) {
                    return bad("第 ${i + 1} 个歌单缺 id")
                }
                val tracks = pl.opt("tracks") as? JSONArray
                    ?: return bad("第 ${i + 1} 个歌单曲目不是数组")
                for (j in 0 until tracks.length()) {
                    if (!trackOk(tracks.opt(j))) {
                        return bad("第 ${i + 1} 个歌单里有无效曲目")
                    }
                }
            }
            val saved = payload.opt("saved") as? JSONArray
                ?: return bad("saved 不是数组")
            for (i in 0 until saved.length()) {
                val item = saved.opt(i) as? JSONObject
                    ?: return bad("第 ${i + 1} 条已收藏歌单不是对象")
                val at = item.opt("addedAt")
                if (at !is Number || at.toLong() < 0) {
                    return bad("第 ${i + 1} 条已收藏歌单时间无效")
                }
                val summary = item.opt("summary") as? JSONObject
                    ?: return bad("第 ${i + 1} 条已收藏歌单内容无效")
                if ((summary.opt("id") as? String).isNullOrBlank()) {
                    return bad("第 ${i + 1} 条已收藏歌单缺 id")
                }
            }
            longMap("deleted") ?: longMap("savedRemoved")
        }
        "stats" -> {
            val clearedAt = payload.opt("clearedAt")
            if (clearedAt !is Number || clearedAt.toLong() < 0) {
                return bad("clearedAt 无效")
            }
            val events = payload.opt("events") as? JSONArray
                ?: return bad("events 不是数组")
            for (i in 0 until events.length()) {
                val e = events.opt(i) as? JSONObject
                    ?: return bad("第 ${i + 1} 条播放记录不是对象")
                val at = e.opt("at")
                val d = e.opt("d")
                if ((e.opt("k") as? String).isNullOrBlank() ||
                    at !is Number || at.toLong() <= 0 ||
                    d !is Number || d.toLong() < 0
                ) return bad("第 ${i + 1} 条播放记录无效")
            }
            null
        }
        "settings", "theme" -> {
            val values = payload.opt("values") as? JSONObject
                ?: return bad("values 不是对象")
            val keys = values.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                // 非白名单键本就不落地（防云端塞密钥类键），
                // 不因它中止；白名单键值必须是标量
                if (k !in settingsKeys) continue
                val value = values.opt(k)
                if (value !is String && value !is Boolean &&
                    value !is Number
                ) return bad("设置「$k」的值类型不对")
            }
            null
        }
        else -> null // 未知 kind 不合并也不回写，原样保留在云端
    }
}

// ---------------- 加密会话存储 ----------------

/** 会话与资料缓存经 Keystore AES-GCM 加密存 SharedPreferences。 */
/**
 * 登录深链绑定（防 Login CSRF）：发登录邮件时在本机生成 PKCE
 * verifier 与随机 state，verifier 只存本机加密保险柜，challenge
 * 随请求发给云端，state 拼进 redirect_to。回跳只接受带 code
 * 且 state 与本机记录一致的链接，再用 verifier 换会话——别人
 * 发来的登录链接（哪怕 token 本身有效）在这台手机上换不到
 * 会话，登不进别人的账号。旧式 fragment 直接带 access_token
 * 的回跳一律拒绝。
 */
internal object PkceAuth {
    private val random = java.security.SecureRandom()

    fun newVerifier(): String {
        val bytes = ByteArray(32).also { random.nextBytes(it) }
        return base64Url(bytes)
    }

    fun newState(): String {
        val bytes = ByteArray(24).also { random.nextBytes(it) }
        return base64Url(bytes)
    }

    fun challengeOf(verifier: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return base64Url(digest)
    }

    private fun base64Url(bytes: ByteArray): String =
        java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(bytes)

    /** 待完成登录记录是否仍有效（30 分钟内、邮箱一致）。 */
    fun pendingValid(
        createdAtMs: Long,
        pendingEmail: String,
        nowMs: Long,
    ): Boolean =
        pendingEmail.isNotBlank() &&
            nowMs - createdAtMs in 0..PENDING_TTL_MS

    const val PENDING_TTL_MS = 30 * 60 * 1000L
}

private class AccountVault(context: Context) {
    private val prefs =
        context.getSharedPreferences("flyme-account", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)
            ?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        )
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or
                    KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    /** 加密保存；失败返回 false，绝不明文落盘。 */
    fun put(name: String, plain: String): Boolean = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val stored = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) +
            ":" + Base64.encodeToString(enc, Base64.NO_WRAP)
        prefs.edit().putString(name, stored).commit()
    } catch (e: Exception) {
        false
    }

    fun get(name: String): String? {
        val stored = prefs.getString(name, null) ?: return null
        return try {
            val (ivB64, encB64) = stored.split(":", limit = 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, key(),
                GCMParameterSpec(
                    128, Base64.decode(ivB64, Base64.NO_WRAP),
                ),
            )
            String(
                cipher.doFinal(Base64.decode(encB64, Base64.NO_WRAP)),
                Charsets.UTF_8,
            )
        } catch (e: Exception) {
            null // 解密失败按未登录处理，用户重新登录即可
        }
    }

    fun remove(name: String) { prefs.edit().remove(name).apply() }

    private companion object { const val ALIAS = "flyme-account-v1" }
}

// ---------------- 账号同步管理器 ----------------

class AccountSyncManager(context: Context, private val store: Store) {
    private val vault = AccountVault(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private var autoStarted = false
    private var autoJob: Job? = null
    @Volatile private var lastSyncedFingerprint: String? = null

    private val _state = MutableStateFlow(loadInitialState())
    val state: StateFlow<AccountState> = _state

    /** 与一起听共用同一份项目配置（设置可改，留空恢复默认）。 */
    fun configUrl(): String = SupabaseTogetherConfig.url(store)
    fun configKey(): String = SupabaseTogetherConfig.key(store)

    private fun loadInitialState(): AccountState {
        val session = vault.get("session")?.let { text ->
            runCatching {
                val o = JSONObject(text)
                AccountSession(
                    userId = o.optString("userId"),
                    email = o.optString("email"),
                    accessToken = o.optString("accessToken"),
                    refreshToken = o.optString("refreshToken"),
                    expiresAtMs = o.optLong("expiresAtMs"),
                ).takeIf {
                    it.userId.isNotBlank() && it.accessToken.isNotBlank()
                }
            }.getOrNull()
        }
        // 资料缓存只认与当前会话同一 userId 的那份；未登录时不
        // 展示任何缓存资料（绑定的缓存留在 vault 里，同一账号
        // 重新登录时 finishLogin 再取回，换账号则直接丢弃）。
        val profile = session?.let { loadProfileCache(it.userId) }
        val lastSyncAt = if (
            session != null &&
            store.getString("accountLastSyncUser", "") == session.userId
        ) store.getString("accountLastSyncAt", "0").toLongOrNull() ?: 0L
        else 0L
        return AccountState(
            session = session,
            profile = profile,
            status = if (session == null) AccountSyncStatus.SignedOut
                else AccountSyncStatus.Idle,
            message = if (session == null) "未登录，本地功能全部可用"
                else "已登录，点「立即同步」或等自动同步",
            lastSyncAt = lastSyncAt,
            autoSync = store.getBoolean("accountAutoSync", true),
        )
    }

    private fun saveSession(session: AccountSession): Boolean = vault.put(
        "session",
        JSONObject()
            .put("userId", session.userId)
            .put("email", session.email)
            .put("accessToken", session.accessToken)
            .put("refreshToken", session.refreshToken)
            .put("expiresAtMs", session.expiresAtMs)
            .toString(),
    )

    /**
     * 取绑定到 [userId] 的资料缓存；不属于该账号（含旧版无
     * userId 的未绑定缓存）直接删掉并返回 null，绝不串号。
     */
    private fun loadProfileCache(userId: String): AccountProfile? {
        val text = vault.get("profile") ?: return null
        val profile = runCatching {
            val o = JSONObject(text)
            AccountProfile(
                nickname = o.optString("nickname"),
                avatarUrl = o.optString("avatarUrl"),
                updatedAt = o.optLong("updatedAt"),
                localAvatarPath = o.optString("localAvatarPath"),
                userId = o.optString("userId"),
            )
        }.getOrNull()
        if (profile == null || !profile.boundTo(userId)) {
            vault.remove("profile")
            return null
        }
        return profile
    }

    private fun saveProfileCache(profile: AccountProfile) {
        // 未绑定账号的资料不落缓存：存了就是下次换号串昵称的源头
        if (profile.userId.isBlank()) {
            vault.remove("profile")
            return
        }
        vault.put(
            "profile",
            JSONObject()
                .put("nickname", profile.nickname)
                .put("avatarUrl", profile.avatarUrl)
                .put("updatedAt", profile.updatedAt)
                .put("localAvatarPath", profile.localAvatarPath)
                .put("userId", profile.userId)
                .toString(),
        )
    }

    // ---------- 自动同步 ----------

    /**
     * 冷启动挂载（同意书通过后由 AppViewModel 调用）：已登录且开了
     * 自动同步就先同步一次；之后收藏/歌单/统计/设置变化后防抖
     * 15 秒自动同步。指纹没变（合并回写触发的变更）不重复同步。
     */
    fun startAuto() {
        if (autoStarted) return
        autoStarted = true
        scope.launch {
            if (_state.value.signedIn && _state.value.autoSync) {
                syncNow(manual = false)
            }
        }
        scope.launch { store.favorites.collect { scheduleAuto() } }
        scope.launch { store.userPlaylists.collect { scheduleAuto() } }
        scope.launch { store.savedPlaylists.collect { scheduleAuto() } }
        scope.launch { store.events.collect { scheduleAuto() } }
        scope.launch { store.settingsVersion.collect { scheduleAuto() } }
    }

    private fun scheduleAuto() {
        val st = _state.value
        if (!st.signedIn || !st.autoSync) return
        if (fingerprint() == lastSyncedFingerprint) return
        autoJob?.cancel()
        autoJob = scope.launch {
            delay(AUTO_SYNC_DEBOUNCE_MS)
            if (fingerprint() != lastSyncedFingerprint) {
                syncNow(manual = false)
            }
        }
    }

    fun setAutoSync(on: Boolean) {
        store.putBoolean("accountAutoSync", on)
        _state.value = _state.value.copy(autoSync = on)
        if (on && _state.value.signedIn) {
            scope.launch { syncNow(manual = false) }
        }
    }

    /** 本地可同步内容的廉价指纹：判断自动同步有没有真变化。 */
    private fun fingerprint(): String {
        val meta = store.syncMetaSnapshot()
        val sb = StringBuilder()
        sb.append(store.favorites.value.joinToString(",") { it.key })
        sb.append('|')
        sb.append(store.userPlaylists.value.joinToString(",") {
            "${it.id}:${it.name}:${it.tracks.size}"
        })
        sb.append('|')
        sb.append(store.savedPlaylists.value.joinToString(",") {
            "${it.source}:${it.id}"
        })
        val events = store.events.value
        sb.append('|').append(events.size).append(':')
            .append(events.lastOrNull()?.at ?: 0L).append(':')
            .append(events.sumOf { it.durationMs })
        sb.append('|').append(meta.optLong("settingsUpdatedAt"))
            .append(':').append(meta.optLong("themeUpdatedAt"))
            .append(':').append(meta.optLong("statsClearedAt"))
        sb.append('|')
            .append(store.syncSettingsSnapshot(SETTINGS_SYNC_KEYS).hashCode())
            .append(':')
            .append(store.syncSettingsSnapshot(THEME_SYNC_KEYS).hashCode())
        return sb.toString()
    }

    // ---------- 登录 / 退出 ----------

    /** 上次发送登录邮件的邮箱（预填账号页；登录成功后清除）。 */
    fun pendingEmail(): String = store.getString("accountPendingEmail", "")

    /** 上次登录成功的用户名（预填账号页；只存用户名，永不存密码）。 */
    fun lastUsername(): String = store.getString("accountLastUsername", "")

    /**
     * 注册前预检云端是否开着邮箱确认：GET /auth/v1/settings 看
     * mailer_autoconfirm。明确为 false（开着 Confirm email）才
     * 返回 true 拦截注册；请求失败、非 2xx、字段缺失都返回
     * false——预检只是避免建死账号，绝不因预检本身故障挡住
     * 正常注册（真开着确认时注册后无会话的兜底还会再报）。
     */
    private suspend fun emailConfirmationRequired(): Boolean {
        val (code, body) = try {
            request(
                "GET", "/auth/v1/settings", null,
                bearer = null, timeoutMs = 8_000,
            )
        } catch (e: IOException) {
            return false
        } catch (e: AccountException) {
            return false
        }
        if (code !in 200..299) return false
        return parseMailerAutoconfirm(body) == false
    }

    /**
     * 用户名+密码注册并直接登录：合成邮箱走 /auth/v1/signup。
     * 先预检 Confirm email（见 [emailConfirmationRequired]）：
     * 还开着就直接报错、不创建登不进的死账号，并指明管理员
     * 在后台关掉它（唯一卡点，关掉后注册即登录）。云端关了
     * 确认时注册响应直接带会话，立即同步；响应没带会话时先
     * 试一次密码登录兜底（预检与注册之间设置被改等情况），
     * 仍不行才如实报错，绝不假报成功。
     * 用户名被占用：关确认时云端回 422；开确认时云端为防枚举
     * 回一个 identities 为空的假 user，两种都翻成人话。
     */
    suspend fun signUpWithUsername(
        rawUsername: String, password: String,
    ): String {
        val username = checkedUsername(rawUsername)
        checkedPassword(password)
        val email = syntheticEmailForUsername(username)
            ?: throw AccountException(
                usernameError(rawUsername) ?: "用户名不合法，换一个试试",
            )
        if (emailConfirmationRequired()) {
            throw AccountException(
                "现在还不能注册：云端开着邮箱确认（Confirm email），" +
                    "而用户名账号没有真邮箱、收不到确认信，注册了也" +
                    "登不进，所以没有为你创建账号。请管理员在 " +
                    "Supabase 后台 Authentication → Providers → " +
                    "Email 里关掉 Confirm email——这是唯一的卡点，" +
                    "关掉后回来注册即可直接登录，不用等邮件。",
            )
        }
        val (code, body) = try {
            request(
                "POST", "/auth/v1/signup",
                JSONObject().put("email", email)
                    .put("password", password)
                    .put("data", JSONObject().put("username", username))
                    .toString(),
                bearer = null,
            )
        } catch (e: IOException) {
            throw AccountException("连不上云端，检查网络后再试")
        }
        if (code !in 200..299) {
            throw AccountException(
                authErrorText(code, body, usernameMode = true),
            )
        }
        parseSession(body, email)?.let { return finishLogin(it) }
        // 没返回会话：要么用户名已被占用（假 user），要么云端还开着
        // 邮箱确认、在等一封发不到合成邮箱的确认信。
        val user = runCatching { JSONObject(body) }.getOrNull()
            ?.optJSONObject("user")
            ?: runCatching { JSONObject(body) }.getOrNull()
        val identities = user?.optJSONArray("identities")
        if (identities != null && identities.length() == 0) {
            throw AccountException("这个用户名已被占用，换一个试试")
        }
        // 兜底：账号可能其实已建好且能直接登录（预检后云端设置
        // 刚被改、或响应没带会话），试一次密码登录再下结论。
        // 429 是限流，如实报限流，不误导成邮箱确认问题。
        try {
            val (loginCode, loginBody) = request(
                "POST", "/auth/v1/token?grant_type=password",
                JSONObject().put("email", email)
                    .put("password", password).toString(),
                bearer = null,
            )
            if (loginCode in 200..299) {
                parseSession(loginBody, email)?.let {
                    return finishLogin(it)
                }
            }
            if (loginCode == 429) {
                throw AccountException(
                    authErrorText(loginCode, loginBody, usernameMode = true),
                )
            }
        } catch (e: IOException) {
            // 兜底登录连不上：落到下面的邮箱确认说明，不假报成功
        }
        throw AccountException(
            "账号没能直接登录：云端还开着邮箱确认，而用户名账号" +
                "没有真邮箱、收不到确认信。请管理员在 Supabase 后台" +
                " Authentication → Providers → Email 里关掉" +
                " Confirm email，再回来注册（已建的这个账号可能需" +
                "管理员手动确认或删除后重注册）。",
        )
    }

    /**
     * 用户名+密码登录：合成邮箱走
     * /auth/v1/token?grant_type=password，成功立即同步一次。
     * 密码忘了没有找回路（无邮箱），错误文案里明说。
     */
    suspend fun signInWithUsername(
        rawUsername: String, password: String,
    ): String {
        val username = checkedUsername(rawUsername)
        if (password.isEmpty()) throw AccountException("先填密码")
        val email = syntheticEmailForUsername(username)
            ?: throw AccountException(
                usernameError(rawUsername) ?: "用户名不合法，换一个试试",
            )
        val (code, body) = try {
            request(
                "POST", "/auth/v1/token?grant_type=password",
                JSONObject().put("email", email)
                    .put("password", password).toString(),
                bearer = null,
            )
        } catch (e: IOException) {
            throw AccountException("连不上云端，检查网络后再试")
        }
        if (code !in 200..299) {
            throw AccountException(
                authErrorText(code, body, usernameMode = true),
            )
        }
        val session = parseSession(body, email)
            ?: throw AccountException("登录没成功，云端没返回会话，稍后再试")
        return finishLogin(session)
    }

    private fun checkedUsername(raw: String): String {
        usernameError(raw)?.let { throw AccountException(it) }
        return normalizedUsername(raw)
            ?: throw AccountException(
                "用户名可以用中文、字母、数字和 _ - · .，1–24 个字",
            )
    }

    private fun checkedPassword(password: String) {
        passwordError(password)?.let { throw AccountException(it) }
    }

    /**
     * 发送 Magic Link 登录邮件（主登录方式）：/auth/v1/otp 带
     * redirect_to=flymemusic://auth-callback，用户在手机邮件里点
     * 链接后云端 302 跳回 App，fragment 里带 access/refresh token，
     * 由 [handleAuthCallback] 解析存会话。免费版邮件模板改不了、
     * 加不了数字验证码，所以链接是唯一可靠入口；同一封邮件若模板
     * 将来配了验证码，[verifyOtp] 仍可作备选。
     *
     * 前置条件（App 内改不了）：云端后台 Authentication 的
     * Redirect URLs 白名单必须包含 flymemusic://auth-callback**
     * （带通配符，state 拼在 query 里；只登记精确地址时云端会
     * 忽略 redirect_to、链接跳到 Site URL 回不来）。
     */
    suspend fun sendMagicLink(rawEmail: String): String {
        val email = checkedEmail(rawEmail)
        requestLoginEmail(email, magicLink = true)
        return "登录链接已发到 $email，打开邮件点链接自动登录"
    }

    /** 发送邮箱验证码（备选：仅当邮件模板含数字验证码时有用）。 */
    suspend fun sendOtp(rawEmail: String): String {
        val email = checkedEmail(rawEmail)
        requestLoginEmail(email, magicLink = false)
        return "验证码已发到 $email，查收邮件后填进来"
    }

    private fun checkedEmail(rawEmail: String): String {
        val email = rawEmail.trim().lowercase(Locale.US)
        if (!EMAIL_REGEX.matches(email)) {
            throw AccountException("邮箱格式不对，检查一下再发")
        }
        return email
    }

    /**
     * 发登录邮件：链接与验证码是同一封（云端按模板渲染），
     * 都带 redirect_to，保证邮件里的链接点开能跳回 App。
     */
    private suspend fun requestLoginEmail(email: String, magicLink: Boolean) {
        // PKCE + state 绑定：verifier/state 只存本机加密保险柜，
        // 回跳必须带回同一 state 并用 verifier 换会话（见 PkceAuth）
        val verifier = PkceAuth.newVerifier()
        val state = PkceAuth.newState()
        val pendingSaved = vault.put(
            "pkcePending",
            JSONObject()
                .put("verifier", verifier)
                .put("state", state)
                .put("email", email)
                .put("createdAt", System.currentTimeMillis())
                .toString(),
        )
        if (!pendingSaved) {
            throw AccountException("登录信息加密保存失败，没有发送，请重试")
        }
        val redirect = "$AUTH_REDIRECT?state=${enc(state)}"
        val (code, body) = try {
            request(
                "POST", "/auth/v1/otp?redirect_to=${enc(redirect)}",
                JSONObject().put("email", email)
                    .put("create_user", true)
                    .put("code_challenge", PkceAuth.challengeOf(verifier))
                    .put("code_challenge_method", "s256")
                    .toString(),
                bearer = null,
            )
        } catch (e: IOException) {
            vault.remove("pkcePending")
            throw AccountException("连不上云端，检查网络后再试")
        }
        if (code !in 200..299) {
            vault.remove("pkcePending")
            throw AccountException(authErrorText(code, body, magicLink))
        }
        store.putString("accountPendingEmail", email)
    }

    /**
     * 验码登录（备选）并立即同步一次。登录成功但同步降级（表未建/
     * 断网）时仍算登录成功，返回文案会如实说明同步没完成。
     */
    suspend fun verifyOtp(rawEmail: String, rawCode: String): String {
        val email = rawEmail.trim().lowercase(Locale.US)
        val token = rawCode.trim()
        if (!EMAIL_REGEX.matches(email)) {
            throw AccountException("邮箱格式不对，检查一下再试")
        }
        if (token.length !in 4..10 || !token.all { it.isDigit() }) {
            throw AccountException("验证码是邮件里的数字，填完整再登录")
        }
        val (code, body) = try {
            request(
                "POST", "/auth/v1/verify",
                JSONObject().put("type", "email")
                    .put("email", email).put("token", token).toString(),
                bearer = null,
            )
        } catch (e: IOException) {
            throw AccountException("连不上云端，检查网络后再试")
        }
        if (code !in 200..299) throw AccountException(authErrorText(code, body))
        val session = parseSession(body, email)
            ?: throw AccountException("登录没成功，云端没返回会话，稍后再试")
        return finishLogin(session)
    }

    /**
     * 处理 Magic Link 回跳 flymemusic://auth-callback#access_token=…。
     * 不是登录回调返回 null（交给其他深链解析）；是回调但链接失效
     * 抛人话 AccountException；成功返回提示文案（已存会话并同步）。
     * 深链任何 App/网页都能伪造触发，所以存会话前先拿 access token
     * 向云端 /auth/v1/user 验真并取 userId/邮箱；断网时退而解 JWT
     * 本地存会话，首次同步 401 会自动清掉假会话，不会长期假登录。
     */
    suspend fun handleAuthCallback(rawUrl: String): String? {
        val params = parseAuthCallback(rawUrl) ?: return null
        // 回调处理不随界面重组/离开页面被取消：链接只能用一次，
        // 中途取消会把这次登录弄丢（HTTP 都有超时，不会无限挂）。
        return withContext(NonCancellable) {
            handleAuthCallbackParams(params)
        }
    }

    private suspend fun handleAuthCallbackParams(
        params: Map<String, String>,
    ): String {
        val error = params["error"].orEmpty()
        val errorCode = params["error_code"].orEmpty()
        if (error.isNotBlank() || errorCode.isNotBlank()) {
            throw AccountException(
                if (errorCode == "otp_expired" || error == "access_denied") {
                    "登录链接已过期或已用过，重新发送一封再点"
                } else {
                    "登录链接无效，重新发送一封再点"
                },
            )
        }
        // 旧式回跳 fragment 直接带 access_token：任何人都能把自己
        // 的有效 token 拼成深链投递过来（Login CSRF），一律拒绝，
        // 只认 PKCE code 回跳
        if (params["access_token"].orEmpty().isNotBlank() ||
            params["refresh_token"].orEmpty().isNotBlank()
        ) {
            throw AccountException(
                "旧式登录链接已停用，请在本机重新发送登录邮件再点新链接",
            )
        }
        val authCode = params["code"].orEmpty()
        if (authCode.isBlank()) {
            throw AccountException("登录链接里没有登录信息，重新发送一封再点")
        }
        val pending = vault.get("pkcePending")
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        val verifier = pending?.optString("verifier").orEmpty()
        val pendingState = pending?.optString("state").orEmpty()
        val pendingEmail = pending?.optString("email").orEmpty()
        val createdAt = pending?.optLong("createdAt") ?: 0L
        if (verifier.isBlank() || pendingState.isBlank() ||
            !PkceAuth.pendingValid(
                createdAt, pendingEmail, System.currentTimeMillis(),
            )
        ) {
            throw AccountException(
                "这次登录不是在这台手机上发起的，或已超时；" +
                    "请在本机重新发送登录邮件",
            )
        }
        // state 必须与发信时本机记录一致（常数时间比较防时序猜测）
        val callbackState = params["state"].orEmpty()
        if (!java.security.MessageDigest.isEqual(
                callbackState.toByteArray(Charsets.UTF_8),
                pendingState.toByteArray(Charsets.UTF_8),
            )
        ) {
            throw AccountException(
                "登录链接与本机发起的登录对不上，已拒绝；" +
                    "请在本机重新发送登录邮件",
            )
        }
        // code 只能用一次：换会话前先作废本机记录，失败也要重发
        vault.remove("pkcePending")
        val (code, body) = try {
            request(
                "POST", "/auth/v1/token?grant_type=pkce",
                JSONObject()
                    .put("auth_code", authCode)
                    .put("code_verifier", verifier)
                    .toString(),
                bearer = null,
            )
        } catch (e: IOException) {
            throw AccountException(
                "连不上云端，这次登录没完成；联网后重新发送登录链接",
            )
        }
        if (code !in 200..299) {
            throw AccountException("登录链接已失效，重新发送一封再点")
        }
        val session = parseSession(body, pendingEmail)
            ?: throw AccountException("登录没成功，云端没返回会话，稍后再试")
        if (!session.email.equals(pendingEmail, ignoreCase = true)) {
            throw AccountException(
                "登录账号与本机发起的邮箱对不上，已拒绝登录",
            )
        }
        return finishLogin(session)
    }

    /** 登录成功收尾：加密存会话 -> 置登录态 -> 立即同步一次。 */
    private suspend fun finishLogin(session: AccountSession): String {
        if (!saveSession(session)) {
            throw AccountException(
                "登录信息加密保存失败，没有登录，请重试；" +
                    "反复失败请重启 App 后再试",
            )
        }
        vault.remove("pkcePending")
        store.putString("accountPendingEmail", "")
        accountUsernameOf(session.email)?.let {
            store.putString("accountLastUsername", it)
        }
        _state.value = _state.value.copy(
            session = session,
            // 只恢复绑定本账号的资料缓存；上一个账号的昵称/头像
            // 在这里就被丢弃，同步合并也拿不到它（防串号上云）
            profile = loadProfileCache(session.userId),
            status = AccountSyncStatus.Idle,
            message = "已登录，正在同步…",
            lastSyncAt = if (
                store.getString("accountLastSyncUser", "") == session.userId
            ) store.getString("accountLastSyncAt", "0").toLongOrNull() ?: 0L
            else 0L,
        )
        val syncMessage = syncNow(manual = true)
        return if (_state.value.status == AccountSyncStatus.Idle) {
            "登录成功，$syncMessage"
        } else {
            "登录成功，但$syncMessage"
        }
    }

    /**
     * 解析回调 URL 的 fragment+query 参数；非
     * flymemusic://auth-callback 返回 null。query 先、fragment 后，
     * 同名以 fragment 为准（云端把令牌放 fragment，错误也放那里）。
     */
    private fun parseAuthCallback(rawUrl: String): Map<String, String>? {
        val url = rawUrl.trim()
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return null
        if (!url.substring(0, schemeEnd).equals("flymemusic", true)) {
            return null
        }
        val rest = url.substring(schemeEnd + 3)
        val host = rest.takeWhile { it !in "/?#" }
        if (!host.equals("auth-callback", true)) return null
        val tail = rest.substring(host.length)
        // 路径只允许空或单个 /，防 auth-callback.xxx 式混淆
        val path = tail.takeWhile { it !in "?#" }
        if (path.isNotEmpty() && path != "/") return null
        val query = tail.substringAfter('?', "").substringBefore('#')
        val fragment = tail.substringAfter('#', "")
        val params = LinkedHashMap<String, String>()
        for (part in listOf(query, fragment)) {
            if (part.isBlank()) continue
            for (pair in part.split('&')) {
                if (pair.isBlank()) continue
                val key = percentDecode(pair.substringBefore('='))
                val value = percentDecode(pair.substringAfter('=', ""))
                if (key.isNotBlank()) params[key] = value
            }
        }
        return params
    }

    /** 只做 %XX 解码，+ 保持原样（令牌里的 + 不是空格）。 */
    private fun percentDecode(s: String): String = try {
        java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (e: Exception) {
        s
    }

    /** 解 JWT payload（不验签名，只取 sub/email/exp 兜底）。 */
    private fun jwtClaims(token: String): JSONObject? {
        val payload = token.split('.').getOrNull(1) ?: return null
        return runCatching {
            val bytes = Base64.decode(
                payload,
                Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
            )
            JSONObject(String(bytes, Charsets.UTF_8))
        }.getOrNull()
    }

    /** 退出登录：通知云端作废会话（失败也照常清本机），本地数据保留。 */
    suspend fun signOut(): String {
        val session = _state.value.session
        if (session != null) {
            runCatching {
                request(
                    "POST", "/auth/v1/logout", "{}",
                    bearer = session.accessToken, timeoutMs = 8_000,
                )
            }
        }
        clearLocalSession("已退出登录，本地收藏歌单都还在")
        return "已退出登录，本地数据保留"
    }

    /**
     * 删除账号：先删头像对象，再调服务端 RPC delete_own_account
     * 删 auth 用户（级联删资料/同步/社区数据，见
     * supabase/050_delete_account.sql）。RPC 未部署时降级为逐表
     * 删本人云端数据行并如实说明登录账号本身还没删掉，绝不
     * 假报已注销。本地收藏歌单保留（只删云端账号与同步数据）。
     */
    suspend fun deleteAccount(): String {
        val session = _state.value.session
            ?: return "还没登录，没有可删除的账号"
        val avatarGone = deleteAvatarObject(session)
        val (code, body) = try {
            request(
                "POST", "/rest/v1/rpc/delete_own_account", "{}",
                bearer = session.accessToken,
            )
        } catch (e: IOException) {
            return "连不上云端，账号还没删除，联网后再试"
        } catch (e: AccountException) {
            return "连不上云端，账号还没删除，联网后再试"
        }
        if (code in 200..299) {
            vault.remove("profile")
            clearLocalSession("账号已删除，本地收藏歌单都还在")
            return if (avatarGone) {
                "账号已删除，云端数据已清除，本地数据保留"
            } else {
                "账号已删除；云端头像文件没删掉，可联系开发者清理"
            }
        }
        // RPC 未部署（404/PGRST202）：降级删本人数据行
        val lower = body.lowercase(Locale.US)
        val rpcMissing = code == 404 || "pgrst202" in lower ||
            "delete_own_account" in lower
        if (!rpcMissing) {
            return "删除账号失败（云端返回 $code），账号还在，稍后再试"
        }
        val uid = enc(session.userId)
        val targets = listOf(
            "/rest/v1/community_comments?author_id=eq.$uid",
            "/rest/v1/community_likes?user_id=eq.$uid",
            "/rest/v1/community_follows?follower_id=eq.$uid",
            "/rest/v1/community_playlists?owner_id=eq.$uid",
            "/rest/v1/workshop_installs?user_id=eq.$uid",
            "/rest/v1/workshop_items?owner_id=eq.$uid",
            "/rest/v1/user_data?user_id=eq.$uid",
            "/rest/v1/profiles?id=eq.$uid",
        )
        var failed = 0
        for (path in targets) {
            val ok = try {
                val (c, _) = request(
                    "DELETE", path, null, bearer = session.accessToken,
                )
                // 表还没建（404）等于本来就没有数据，不算失败
                c in 200..299 || c == 404
            } catch (e: Exception) {
                false
            }
            if (!ok) failed++
        }
        runCatching {
            request(
                "POST", "/auth/v1/logout", "{}",
                bearer = session.accessToken, timeoutMs = 8_000,
            )
        }
        vault.remove("profile")
        clearLocalSession("云端数据已删除，已退出登录")
        return if (failed == 0 && avatarGone) {
            "云端数据已全部删除并已退出登录；登录账号本身需管理员" +
                "在云端执行 supabase/050_delete_account.sql 后才能" +
                "彻底注销，在此之前不要再用它登录同步"
        } else {
            "云端数据大部分已删除并已退出登录，但有 $failed 处" +
                "没删掉；登录账号本身需管理员执行 " +
                "supabase/050_delete_account.sql 后才能彻底注销"
        }
    }

    private fun clearLocalSession(
        message: String,
        dropProfileCache: Boolean = false,
    ) {
        vault.remove("session")
        // 换云端项目时旧项目资料缓存一并丢弃（userId 只在原项目
        // 内有意义）；普通退出保留绑定缓存，同一账号重登可恢复
        // 本机头像，但退出后绝不继续展示上一个账号的昵称/头像。
        if (dropProfileCache) vault.remove("profile")
        lastSyncedFingerprint = null
        _state.value = _state.value.copy(
            session = null,
            profile = null,
            status = AccountSyncStatus.SignedOut,
            message = message,
            lastSyncAt = 0L,
        )
    }

    /**
     * 改云端项目配置（与一起听共用）：留空恢复默认。
     * 换项目后旧会话对新项目无效，直接退出登录避免拿旧令牌请求。
     */
    fun updateConfig(url: String, key: String): String {
        val changed = url.trim().trimEnd('/') != configUrl() ||
            key.trim() != configKey()
        SupabaseTogetherConfig.save(store, url, key)
        return if (changed && _state.value.signedIn) {
            clearLocalSession("云端项目已更换，请重新登录", dropProfileCache = true)
            "已保存，云端项目变了，请重新登录"
        } else {
            "已保存，下次同步/一起听生效"
        }
    }

    // ---------- 资料（昵称/头像） ----------

    /**
     * 保存昵称（头像链接为备选）：先存本机缓存，再上云。
     * [avatarUrl] 传 null 表示不改头像（只改昵称时用，避免把
     * 已上传的云端头像链接被空/旧的输入框值覆盖洗掉）；传空串
     * 表示清掉链接，传链接须 https 开头。改资料必须已登录：
     * 未登录资料没有 userId 可绑，存下来只会在换号时串号。
     * 云端表未建或断网时如实说明只存了本机，下次同步会带上
     * （资料按更新时间合并）。
     */
    suspend fun updateProfile(nickname: String, avatarUrl: String?): String {
        val session = _state.value.session
            ?: throw AccountException("请先登录账号，再修改昵称和头像")
        val name = nickname.trim()
        if (name.isEmpty() || name.length > 24) {
            throw AccountException("昵称填 1 到 24 个字")
        }
        val old = _state.value.profile?.takeIf { it.boundTo(session.userId) }
        val avatar = avatarUrl?.trim() ?: old?.avatarUrl ?: ""
        if (avatarUrl != null && avatar.isNotEmpty() &&
            !avatar.startsWith("https://")
        ) {
            throw AccountException(
                "头像链接填 https 开头，或点「从相册选择」用本地图片",
            )
        }
        if (avatar.length > 500) throw AccountException("头像链接太长了")
        // 保存昵称/链接不清掉本机选图头像（显示仍优先本地图，
        // 要换回链接/首字头像用「移除头像」或重新选图）
        val profile = AccountProfile(
            nickname = name,
            avatarUrl = avatar,
            updatedAt = System.currentTimeMillis(),
            localAvatarPath = old?.localAvatarPath ?: "",
            userId = session.userId,
        )
        saveProfileCache(profile)
        if (_state.value.session?.userId == session.userId) {
            _state.value = _state.value.copy(profile = profile)
        }
        return try {
            val fresh = ensureFresh(session)
            upsertProfile(fresh, profile)
            // 显式把头像从云端桶链接改成别的/清空时，旧的公开
            // 头像文件一并删掉，不留还能打开的孤儿对象
            var orphanNote = ""
            if (avatarUrl != null && old != null &&
                isOwnAvatarObjectUrl(old.avatarUrl, session.userId) &&
                !isOwnAvatarObjectUrl(avatar, session.userId)
            ) {
                val deleted = runCatching { deleteAvatarObject(fresh) }
                    .getOrDefault(false)
                if (!deleted) {
                    orphanNote = "；旧的云端头像文件没删掉，" +
                        "可用「移除头像」再试一次"
                }
            }
            if (_state.value.session?.userId == session.userId) {
                _state.value = _state.value.copy(
                    status = AccountSyncStatus.Idle,
                    message = "资料已同步到云端",
                )
            }
            "资料已同步到云端$orphanNote"
        } catch (e: AccountException) {
            if (e.authExpired) {
                clearLocalSession("登录已过期，请重新登录")
                throw e
            }
            if (_state.value.session?.userId == session.userId) {
                _state.value = _state.value.copy(
                    status = if (e.needsSetup) AccountSyncStatus.NeedsSetup
                        else AccountSyncStatus.Error,
                    message = e.message ?: "资料同步失败",
                )
            }
            "资料已保存在本机，云端还没同步上：${e.message}"
        }
    }

    /** 头像链接是否指向本账号在 avatars 桶里的对象。 */
    private fun isOwnAvatarObjectUrl(url: String, userId: String): Boolean =
        url.contains("/storage/v1/object/public/avatars/$userId/avatar.jpg")

    /**
     * 删云端 avatars 桶里本账号的头像对象（{userId}/avatar.jpg）。
     * 返回 true = 对象已不存在（删掉、或桶/对象本就没有）；
     * false = 没删掉（无权限/断网/云端错误），调用方必须如实
     * 提示且保留可重试状态，绝不假报已移除——公开桶里的文件
     * 不删，旧链接永远能打开。
     */
    private suspend fun deleteAvatarObject(session: AccountSession): Boolean {
        if (!configUrl().startsWith("https://", ignoreCase = true)) return false
        val (code, body) = try {
            request(
                "DELETE",
                "/storage/v1/object/avatars/${enc(session.userId)}/avatar.jpg",
                null, bearer = session.accessToken,
            )
        } catch (e: IOException) {
            return false
        } catch (e: AccountException) {
            return false
        }
        if (code in 200..299) return true
        // 桶还没建/对象不存在：本来就没有可删的，视为已清
        val lower = body.lowercase(Locale.US)
        if (code == 404 || "bucket not found" in lower ||
            "object not found" in lower || "not_found" in lower
        ) return true
        return false
    }

    /**
     * 本地选图设头像（主入口）：相册图降采样、按 EXIF 转正、
     * 中心裁方、压成 512px JPEG 存本机 filesDir/avatar/，各处
     * 头像立即显示。再尝试上传到云端 Storage 的 avatars 桶并
     * 验证公开链接真的能打开，成功才把链接写进资料同步（换
     * 设备可见）；桶还没建/不公开/断网时只存本机并如实说明，
     * 绝不把打不开的链接同步出去。建桶 SQL 见仓库
     * supabase/040_avatar_storage.sql（需在云端控制台手动运行
     * 一次），没建之前走「只存本机」。必须已登录（资料绑
     * userId，未登录选图会在换号时串头像）。
     */
    suspend fun setLocalAvatar(context: Context, uri: Uri): String {
        val session = _state.value.session
            ?: throw AccountException("请先登录账号，再设置头像")
        val appContext = context.applicationContext
        val saved = withContext(Dispatchers.IO) {
            val bytes = decodeAvatarJpeg(appContext, uri)
            val dir = File(appContext.filesDir, "avatar").apply { mkdirs() }
            val target = File(dir, "avatar-${System.currentTimeMillis()}.jpg")
            val tmp = File(dir, target.name + ".tmp")
            FileOutputStream(tmp).use { it.write(bytes) }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw AccountException("头像保存失败，稍后再试")
            }
            // 只留最新一张，旧头像文件清掉不占地方
            dir.listFiles()?.forEach { f ->
                if (f != target) runCatching { f.delete() }
            }
            target.absolutePath to bytes
        }
        // 解码期间账号被切换/退出：这张图不许落到新账号头上
        if (_state.value.session?.userId != session.userId) {
            withContext(Dispatchers.IO) {
                runCatching { File(saved.first).delete() }
            }
            throw AccountException("账号已切换，这次头像没有保存，重新选一次")
        }
        val old = _state.value.profile?.takeIf { it.boundTo(session.userId) }
        val nickname = old?.nickname?.ifBlank { null }
            ?: (accountUsernameOf(session.email)
                ?: session.email.substringBefore('@')).ifBlank { null }
            ?: "Flyme 用户"
        var profile = AccountProfile(
            nickname = nickname,
            avatarUrl = old?.avatarUrl ?: "",
            updatedAt = System.currentTimeMillis(),
            localAvatarPath = saved.first,
            userId = session.userId,
        )
        saveProfileCache(profile)
        _state.value = _state.value.copy(profile = profile)
        val (publicUrl, failReason) = try {
            uploadAvatar(session, saved.second)
        } catch (e: AccountException) {
            if (e.authExpired) {
                clearLocalSession("登录已过期，请重新登录")
                throw e
            }
            null to (e.message ?: "上传失败")
        }
        if (_state.value.session?.userId != session.userId) {
            // 上传期间换号：云端对象已覆盖到旧账号名下（无害，
            // 本就是旧账号的头像），但资料缓存绝不写给新账号
            return "账号已切换，头像没有保存到当前账号"
        }
        if (publicUrl == null) {
            return "头像已保存在本机并立即显示。云端头像存储还没准备好" +
                "（$failReason），暂时不能跨设备同步；" +
                "在云端建好公开的 avatars 存储桶后，重新选一次即可同步"
        }
        profile = profile.copy(
            avatarUrl = publicUrl,
            updatedAt = System.currentTimeMillis(),
        )
        saveProfileCache(profile)
        _state.value = _state.value.copy(profile = profile)
        return try {
            upsertProfile(ensureFresh(session), profile)
            _state.value = _state.value.copy(
                status = AccountSyncStatus.Idle,
                message = "头像已同步到云端",
            )
            "头像已保存并同步到云端，换设备登录也能看到"
        } catch (e: Exception) {
            if (e is AccountException && e.authExpired) {
                clearLocalSession("登录已过期，请重新登录")
                throw e
            }
            "头像已上传云端并在本机显示，资料同步没完成，下次同步会带上"
        }
    }

    /**
     * 移除头像：云端对象、云端资料链接、本机文件三处都清。
     * 顺序是先删云端对象、再清云端资料链接、最后删本机文件：
     * 对象删不掉就保留当前状态可点「移除头像」重试并如实
     * 说明；链接清不掉则本机照常移除、靠下次同步带上清空。
     * 旧版只清链接不删对象，公开桶里
     * 的头像文件凭旧链接永远能打开，等于没移除。
     */
    suspend fun removeAvatar(): String {
        val session = _state.value.session
            ?: throw AccountException("请先登录账号，再移除头像")
        val old = _state.value.profile?.takeIf { it.boundTo(session.userId) }
        if (old == null ||
            (old.avatarUrl.isBlank() && old.localAvatarPath.isBlank())
        ) {
            return "现在没有头像，显示的是昵称首字"
        }
        val fresh = try {
            ensureFresh(session)
        } catch (e: AccountException) {
            if (e.authExpired) {
                clearLocalSession("登录已过期，请重新登录")
                throw e
            }
            return "头像还没移除：${e.message}。联网后点「移除头像」重试"
        }
        // 1) 删云端对象（哪怕当前链接是外部图，桶里也可能留着
        //    之前上传的孤儿对象，一并清掉）
        if (!deleteAvatarObject(fresh)) {
            return "头像还没移除：云端头像文件没删掉（断网或云端" +
                "存储权限未放行），旧链接可能还能打开。" +
                "检查网络后点「移除头像」重试；若云端还没运行" +
                "头像存储 SQL（supabase/040_avatar_storage.sql）" +
                "请先运行它。"
        }
        if (_state.value.session?.userId != session.userId) {
            return "账号已切换，当前账号的头像没有改动"
        }
        // 2) 清云端资料里的链接
        val profile = old.copy(
            avatarUrl = "",
            localAvatarPath = "",
            updatedAt = System.currentTimeMillis(),
            userId = session.userId,
        )
        var linkNote = ""
        try {
            upsertProfile(fresh, profile)
        } catch (e: Exception) {
            if (e is AccountException && e.authExpired) {
                clearLocalSession("登录已过期，请重新登录")
                throw e
            }
            // 对象已删（隐私目标达成），链接清不掉只是留个打不
            // 开的死链：本机照常移除，缓存里已记下清空且时间
            // 更新，下次同步会把清空带上云端
            linkNote = "；云端资料里的链接还没清掉，下次同步会带上"
        }
        // 3) 删本机文件 + 更新缓存/状态
        withContext(Dispatchers.IO) {
            if (old.localAvatarPath.isNotBlank()) {
                runCatching { File(old.localAvatarPath).delete() }
            }
        }
        saveProfileCache(profile)
        if (_state.value.session?.userId == session.userId) {
            _state.value = _state.value.copy(profile = profile)
        }
        return "头像已移除（云端文件已删），显示昵称首字$linkNote"
    }

    /**
     * 上传头像到 Storage avatars 桶（{userId}/avatar.jpg，覆盖式）。
     * 成功且公开链接免登录能打开才返回链接；否则返回失败原因，
     * 调用方保留本机头像、不写坏链接进资料。
     */
    private suspend fun uploadAvatar(
        session: AccountSession,
        jpeg: ByteArray,
    ): Pair<String?, String?> {
        if (!configUrl().startsWith("https://", ignoreCase = true)) {
            return null to "云端项目地址不是 https"
        }
        val fresh = ensureFresh(session)
        val objectPath = "${enc(fresh.userId)}/avatar.jpg"
        val (code, _) = requestBytes(
            "POST",
            "/storage/v1/object/avatars/$objectPath",
            jpeg, "image/jpeg",
            bearer = fresh.accessToken,
            extraHeaders = mapOf("x-upsert" to "true"),
        )
        if (code !in 200..299) {
            return null to when (code) {
                400, 404 -> "avatars 存储桶不存在"
                401, 403 -> "avatars 存储桶没有给登录用户上传权限"
                else -> "上传返回 $code"
            }
        }
        val publicUrl = "${configUrl()}/storage/v1/object/public/" +
            "avatars/$objectPath?v=${System.currentTimeMillis()}"
        // 私有桶上传能成功但公开链接打不开：验证不过就不采用
        val readable = withContext(Dispatchers.IO) {
            runCatching {
                val conn = URL(publicUrl).openConnection() as HttpURLConnection
                try {
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 10_000
                    conn.responseCode in 200..299 &&
                        (conn.contentType ?: "").startsWith("image/")
                } finally {
                    try { conn.disconnect() } catch (_: Exception) { }
                }
            }.getOrDefault(false)
        }
        return if (readable) {
            publicUrl to null
        } else {
            null to "avatars 存储桶不是公开桶，链接打不开"
        }
    }

    /**
     * 选图 → 中心裁方 → 512px JPEG 字节。
     * 解码走 [PhotoImport]：选完立即单次复制到私有目录再处理
     * （临时 Uri 反复打开在部分机型会失效），HEIC/HEIF 走
     * ImageDecoder 兜底，EXIF 转正与降采样都在里面。
     * 失败抛 [AccountException] 带人话原因，不再统一「读不出来」。
     */
    private fun decodeAvatarJpeg(context: Context, uri: Uri): ByteArray {
        val bitmap = try {
            PhotoImport.decodeFromUri(context, uri, 1024)
        } catch (e: PhotoImportException) {
            throw AccountException(e.message ?: "这张图片读不出来，换一张试试")
        }
        val side = minOf(bitmap.width, bitmap.height)
        var square = Bitmap.createBitmap(
            bitmap,
            (bitmap.width - side) / 2, (bitmap.height - side) / 2,
            side, side,
        )
        if (square !== bitmap) bitmap.recycle()
        if (side > 512) {
            val scaled = Bitmap.createScaledBitmap(square, 512, 512, true)
            if (scaled !== square) square.recycle()
            square = scaled
        }
        val out = ByteArrayOutputStream()
        val ok = square.compress(Bitmap.CompressFormat.JPEG, 88, out)
        square.recycle()
        if (!ok || out.size() == 0) {
            throw AccountException("头像图片处理失败，换一张试试")
        }
        return out.toByteArray()
    }

    // ---------- 同步主流程 ----------

    /**
     * 拉云端 -> 本地合并 -> 回写本机 -> 上传合并结果。
     * 任一步失败都如实写进状态，不更新「上次同步」时间。
     */
    suspend fun syncNow(manual: Boolean): String {
        val session = _state.value.session
            ?: return "还没登录，登录后才能同步"
        if (!syncMutex.tryLock()) return "正在同步，等这一轮完成"
        try {
            _state.value = _state.value.copy(
                status = AccountSyncStatus.Syncing,
                message = "正在同步…",
            )
            val summary = try {
                syncOnce(ensureFresh(session))
            } catch (e: RestException) {
                if (e.code == 401) {
                    // 时钟偏差等导致令牌被拒：强制刷新后重试一轮
                    syncOnce(forceRefresh(session))
                } else throw e
            }
            val now = System.currentTimeMillis()
            store.putString("accountLastSyncAt", now.toString())
            store.putString("accountLastSyncUser", session.userId)
            lastSyncedFingerprint = fingerprint()
            _state.value = _state.value.copy(
                status = AccountSyncStatus.Idle,
                message = summary,
                lastSyncAt = now,
            )
            return summary
        } catch (e: CancellationException) {
            throw e
        } catch (e: AccountException) {
            if (e.authExpired) {
                clearLocalSession("登录已过期，请重新登录")
                return "登录已过期，请重新登录；本地数据照常可用"
            }
            _state.value = _state.value.copy(
                status = if (e.needsSetup) AccountSyncStatus.NeedsSetup
                    else AccountSyncStatus.Error,
                message = e.message ?: "同步失败",
            )
            return e.message ?: "同步失败，本地数据照常可用"
        } catch (e: RestException) {
            val text = restErrorText(e)
            _state.value = _state.value.copy(
                status = if (e.needsSetup) AccountSyncStatus.NeedsSetup
                    else AccountSyncStatus.Error,
                message = text,
            )
            return text
        } catch (e: IOException) {
            val text = "连不上云端，同步没完成；本地数据照常可用，联网后重试"
            _state.value = _state.value.copy(
                status = AccountSyncStatus.Error, message = text,
            )
            return text
        } catch (e: Exception) {
            val text = "同步没完成（${e.message ?: "未知问题"}）；" +
                "本地数据照常可用，稍后重试"
            _state.value = _state.value.copy(
                status = AccountSyncStatus.Error, message = text,
            )
            return text
        } finally {
            syncMutex.unlock()
        }
    }

    private suspend fun syncOnce(session: AccountSession): String {
        // 先把云端两张表都拉到，任一未建就整轮降级、不动本地数据
        val remoteProfile = pullProfile(session)
        val remoteSections = pullSections(session)
        // 云端任一段结构损坏就整轮中止：不合并、不回写、不上传，
        // 绝不把解析失败当空数据洗掉云端（见 validateRemoteSection）
        for ((kind, payload) in remoteSections) {
            val keys = when (kind) {
                "settings" -> SETTINGS_SYNC_KEYS
                "theme" -> THEME_SYNC_KEYS
                else -> emptySet()
            }
            validateRemoteSection(kind, payload, keys)?.let { reason ->
                throw AccountException(
                    "$reason，已停止同步以免覆盖云端数据；" +
                        "本地数据照常可用，云端原样保留。" +
                        "请升级 App 或联系管理员检查云端数据后再同步。",
                )
            }
        }

        // 本地资料只认绑定本账号的，上一个账号的资料不参与合并
        val localProfile = _state.value.profile
            ?.takeIf { it.boundTo(session.userId) }
        val now = System.currentTimeMillis()
        val mergedProfile = when {
            remoteProfile == null && localProfile == null -> AccountProfile(
                // 用户名账号用解码还原的用户名（中文等），不露编码前缀
                nickname = (accountUsernameOf(session.email)
                    ?: session.email.substringBefore('@'))
                    .ifBlank { "Flyme 用户" },
                avatarUrl = "",
                updatedAt = now,
                userId = session.userId,
            )
            remoteProfile == null -> localProfile!!
            localProfile == null -> remoteProfile
            localProfile.updatedAt >= remoteProfile.updatedAt -> localProfile
            else -> remoteProfile
        }.copy(userId = session.userId)

        val meta = store.syncMetaSnapshot()
        var localFavorites = localFavoritesSync(meta)
        var localPlaylists = localPlaylistsSync(meta)
        var localStats = localStatsSync(meta)
        var localSettings = localSettingsSync(meta, SETTINGS_SYNC_KEYS, "settingsUpdatedAt")
        var localTheme = localSettingsSync(meta, THEME_SYNC_KEYS, "themeUpdatedAt")
        // 首次同步（云端还没有这一段）时给旧设置打上现在的时间，
        // 之后换设备以云端为准，不会两边旧设置互相覆盖打架
        if ("settings" !in remoteSections && localSettings.updatedAt == 0L &&
            localSettings.values.isNotEmpty()
        ) localSettings = localSettings.copy(updatedAt = now)
        if ("theme" !in remoteSections && localTheme.updatedAt == 0L &&
            localTheme.values.isNotEmpty()
        ) localTheme = localTheme.copy(updatedAt = now)

        val mergedFavorites = mergeFavorites(
            localFavorites, parseFavoritesSync(remoteSections["favorites"]),
        )
        val mergedPlaylists = mergePlaylists(
            localPlaylists, parsePlaylistsSync(remoteSections["playlists"]),
        )
        val mergedStats = mergeStats(
            localStats, parseStatsSync(remoteSections["stats"]),
        )
        val mergedSettings = mergeSettings(
            localSettings,
            parseSettingsSync(remoteSections["settings"], SETTINGS_SYNC_KEYS),
        )
        val mergedTheme = mergeSettings(
            localTheme,
            parseSettingsSync(remoteSections["theme"], THEME_SYNC_KEYS),
        )

        // 合并结果先回写本机（云端新数据立刻可见），再上传
        store.applySyncedData(
            favorites = mergedFavorites.entries.map { it.track },
            userPlaylists = mergedPlaylists.playlists.map { it.playlist },
            savedPlaylists = mergedPlaylists.saved.map { it.summary },
            events = mergedStats.events,
            settingsValues = mergedSettings.values,
            themeValues = mergedTheme.values,
            meta = mergedMeta(
                meta, mergedFavorites, mergedPlaylists, mergedStats,
                mergedSettings, mergedTheme,
            ),
        )
        saveProfileCache(mergedProfile)
        if (_state.value.session?.userId == session.userId) {
            _state.value = _state.value.copy(profile = mergedProfile)
        }

        try {
            pushSections(
                session,
                mapOf(
                    "favorites" to mergedFavorites.toJson(),
                    "playlists" to mergedPlaylists.toJson(),
                    "stats" to mergedStats.toJson(),
                    "settings" to mergedSettings.toJson(),
                    "theme" to mergedTheme.toJson(),
                ),
                remoteSections,
            )
            if (remoteProfile == null ||
                mergedProfile.updatedAt > remoteProfile.updatedAt
            ) {
                upsertProfile(session, mergedProfile)
            }
        } catch (e: RestException) {
            if (e.code == 401) throw e // 交给上层刷新令牌后整轮重试
            throw AccountException(
                "已把云端数据合并到本机，但上传没成功：" +
                    "${restErrorText(e)}本地数据可用，稍后点立即同步重试",
                needsSetup = e.needsSetup,
            )
        } catch (e: IOException) {
            throw AccountException(
                "已把云端数据合并到本机，但上传时连不上云端；" +
                    "本地数据可用，联网后点立即同步重试",
            )
        }

        return "已同步：收藏 ${mergedFavorites.entries.size} 首 · " +
            "歌单 ${mergedPlaylists.playlists.size} 个 · " +
            "统计 ${mergedStats.events.size} 次播放"
    }

    // ---------- 本地段组装 ----------

    private fun metaLongMap(meta: JSONObject, section: String): Map<String, Long> =
        meta.optJSONObject(section).toLongMap()

    private fun localFavoritesSync(meta: JSONObject): FavoritesSync {
        val added = metaLongMap(meta, "favAdded")
        val removed = metaLongMap(meta, "favRemoved")
        val entries = store.favorites.value.map {
            FavEntry(it, added[it.key] ?: 0L)
        }
        return FavoritesSync(
            entries = entries,
            removed = removed,
            updatedAt = maxOf(
                entries.maxOfOrNull { it.addedAt } ?: 0L,
                removed.values.maxOrNull() ?: 0L,
            ),
        )
    }

    private fun localPlaylistsSync(meta: JSONObject): PlaylistsSync {
        val updated = metaLongMap(meta, "playlistUpdated")
        val deleted = metaLongMap(meta, "playlistDeleted")
        val savedAdded = metaLongMap(meta, "savedAdded")
        val savedRemoved = metaLongMap(meta, "savedRemoved")
        val playlists = store.userPlaylists.value.map {
            PlaylistEntry(it, updated[it.id] ?: it.createdAt)
        }
        val saved = store.savedPlaylists.value.map {
            SavedEntry(it, savedAdded["${it.source}:${it.id}"] ?: 0L)
        }
        return PlaylistsSync(
            playlists = playlists,
            deleted = deleted,
            saved = saved,
            savedRemoved = savedRemoved,
            updatedAt = listOf(
                playlists.maxOfOrNull { it.updatedAt } ?: 0L,
                deleted.values.maxOrNull() ?: 0L,
                saved.maxOfOrNull { it.addedAt } ?: 0L,
                savedRemoved.values.maxOrNull() ?: 0L,
            ).max(),
        )
    }

    private fun localStatsSync(meta: JSONObject): StatsSync {
        val events = store.events.value
        return StatsSync(
            events = events,
            clearedAt = meta.optLong("statsClearedAt"),
            updatedAt = meta.optLong("statsUpdatedAt")
                .takeIf { it > 0 }
                ?: (events.maxOfOrNull { it.at } ?: 0L),
        )
    }

    private fun localSettingsSync(
        meta: JSONObject, keys: Set<String>, stampKey: String,
    ): SettingsSync = SettingsSync(
        values = store.syncSettingsSnapshot(keys),
        updatedAt = meta.optLong(stampKey),
    )

    private fun mergedMeta(
        base: JSONObject,
        favorites: FavoritesSync,
        playlists: PlaylistsSync,
        stats: StatsSync,
        settings: SettingsSync,
        theme: SettingsSync,
    ): JSONObject {
        val meta = JSONObject(base.toString())
        meta.put("favAdded", JSONObject(
            favorites.entries.filter { it.addedAt > 0 }
                .associate { it.track.key to it.addedAt },
        ))
        meta.put("favRemoved", JSONObject(favorites.removed))
        meta.put("playlistUpdated", JSONObject(
            playlists.playlists.associate { it.playlist.id to it.updatedAt },
        ))
        meta.put("playlistDeleted", JSONObject(playlists.deleted))
        meta.put("savedAdded", JSONObject(
            playlists.saved.filter { it.addedAt > 0 }
                .associate { it.syncKey to it.addedAt },
        ))
        meta.put("savedRemoved", JSONObject(playlists.savedRemoved))
        meta.put("statsUpdatedAt", stats.updatedAt)
        meta.put("statsClearedAt", stats.clearedAt)
        meta.put("settingsUpdatedAt", settings.updatedAt)
        meta.put("themeUpdatedAt", theme.updatedAt)
        return meta
    }

    // ---------- 会话刷新 ----------

    private suspend fun ensureFresh(session: AccountSession): AccountSession {
        if (session.expiresAtMs - System.currentTimeMillis() > 60_000L) {
            return session
        }
        return forceRefresh(session)
    }

    private suspend fun forceRefresh(session: AccountSession): AccountSession {
        if (session.refreshToken.isBlank()) {
            throw AccountException("登录已过期，请重新登录", authExpired = true)
        }
        val (code, body) = try {
            request(
                "POST", "/auth/v1/token?grant_type=refresh_token",
                JSONObject().put("refresh_token", session.refreshToken)
                    .toString(),
                bearer = null,
            )
        } catch (e: IOException) {
            throw AccountException(
                "连不上云端，同步没完成；本地数据照常可用，联网后重试",
            )
        }
        if (code !in 200..299) {
            throw AccountException("登录已过期，请重新登录", authExpired = true)
        }
        val refreshed = parseSession(body, session.email)
            ?: throw AccountException("登录已过期，请重新登录", authExpired = true)
        // 刷新只换令牌、不换人：userId 变了说明会话已被顶替，
        // 不接管新身份（资料缓存仍绑旧账号，接管必串号）
        if (refreshed.userId != session.userId) {
            throw AccountException("登录已过期，请重新登录", authExpired = true)
        }
        // refresh token 轮换：新会话必须落盘，否则下次刷新必失败
        saveSession(refreshed)
        _state.value = _state.value.copy(session = refreshed)
        return refreshed
    }

    private fun parseSession(body: String, fallbackEmail: String): AccountSession? {
        val o = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val access = o.optString("access_token")
        val refresh = o.optString("refresh_token")
        val user = o.optJSONObject("user")
        val userId = user?.optString("id").orEmpty()
        if (access.isBlank() || userId.isBlank()) return null
        val expiresAt = when {
            o.optLong("expires_at") > 0 -> o.optLong("expires_at") * 1000
            o.optLong("expires_in") > 0 ->
                System.currentTimeMillis() + o.optLong("expires_in") * 1000
            else -> System.currentTimeMillis() + 3600_000L
        }
        return AccountSession(
            userId = userId,
            email = user?.optString("email")?.ifBlank { fallbackEmail }
                ?: fallbackEmail,
            accessToken = access,
            refreshToken = refresh,
            expiresAtMs = expiresAt,
        )
    }

    // ---------- PostgREST ----------

    private class RestException(
        val code: Int, val body: String, val needsSetup: Boolean,
    ) : Exception("HTTP $code")

    private suspend fun pullProfile(session: AccountSession): AccountProfile? {
        val (code, body) = request(
            "GET",
            "/rest/v1/profiles?select=nickname,avatar_url,updated_at" +
                "&id=eq.${enc(session.userId)}",
            null, bearer = session.accessToken,
        )
        if (code !in 200..299) throw restException(code, body)
        val arr = runCatching { JSONArray(body) }.getOrNull()
            ?: throw AccountException(
                "云端返回的资料看不懂，已停止同步以免覆盖云端资料",
            )
        if (arr.length() == 0) return null
        val row = arr.optJSONObject(0)
            ?: throw AccountException(
                "云端资料行损坏，已停止同步以免覆盖云端资料",
            )
        // 字段类型/时间看不懂就中止：按空/0 处理会让本地资料
        // 「胜出」并回写，把云端昵称头像洗掉
        val nickname = row.opt("nickname")
        val avatarUrl = row.opt("avatar_url")
        val updatedAtRaw = row.opt("updated_at")
        if ((nickname != null && nickname !== JSONObject.NULL &&
                nickname !is String) ||
            (avatarUrl != null && avatarUrl !== JSONObject.NULL &&
                avatarUrl !is String) ||
            updatedAtRaw !is String ||
            parseIsoMs(updatedAtRaw) <= 0
        ) {
            throw AccountException(
                "云端资料字段损坏，已停止同步以免覆盖云端资料",
            )
        }
        return AccountProfile(
            nickname = nickname as? String ?: "",
            avatarUrl = avatarUrl as? String ?: "",
            updatedAt = parseIsoMs(updatedAtRaw),
            userId = session.userId,
        )
    }

    private suspend fun upsertProfile(
        session: AccountSession, profile: AccountProfile,
    ) {
        val (code, body) = try {
            request(
                "POST", "/rest/v1/profiles?on_conflict=id",
                JSONObject()
                    .put("id", session.userId)
                    .put("nickname", profile.nickname)
                    .put("avatar_url", profile.avatarUrl)
                    .put("updated_at", isoMs(profile.updatedAt))
                    .toString(),
                bearer = session.accessToken,
                prefer = "resolution=merge-duplicates,return=minimal",
            )
        } catch (e: IOException) {
            throw AccountException("连不上云端")
        }
        if (code !in 200..299) {
            val rest = restException(code, body)
            throw AccountException(restErrorText(rest), needsSetup = rest.needsSetup)
        }
    }

    private suspend fun pullSections(
        session: AccountSession,
    ): Map<String, JSONObject> {
        val (code, body) = request(
            "GET",
            "/rest/v1/user_data?select=kind,payload" +
                "&user_id=eq.${enc(session.userId)}",
            null, bearer = session.accessToken,
        )
        if (code !in 200..299) throw restException(code, body)
        val arr = runCatching { JSONArray(body) }.getOrNull()
            ?: throw AccountException(
                "云端返回的数据看不懂，已停止同步以免覆盖云端数据",
            )
        val out = HashMap<String, JSONObject>()
        for (i in 0 until arr.length()) {
            // 任一行看不懂（非对象/kind 无效/payload 不是对象）
            // 都中止整轮：跳过它等于当这段不存在，合并后回写
            // 就会把云端这段洗成空
            val row = arr.optJSONObject(i)
                ?: throw AccountException(
                    "云端数据行损坏，已停止同步以免覆盖云端数据",
                )
            val kind = row.opt("kind") as? String
            if (kind.isNullOrBlank()) {
                throw AccountException(
                    "云端数据行缺 kind，已停止同步以免覆盖云端数据",
                )
            }
            val payload = row.optJSONObject("payload")
                ?: throw AccountException(
                    "云端「$kind」数据损坏（payload 不是对象），" +
                        "已停止同步以免覆盖云端数据",
                )
            if (kind in out) {
                throw AccountException(
                    "云端「$kind」数据重复，已停止同步以免覆盖云端数据",
                )
            }
            out[kind] = payload
        }
        return out
    }

    /** JSON 规范化字符串（对象键排序），供段内容相等比较。 */
    private fun canonicalJson(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> {
            val keys = mutableListOf<String>()
            val it = value.keys()
            while (it.hasNext()) keys.add(it.next())
            keys.sorted().joinToString(",", "{", "}") { k ->
                JSONObject.quote(k) + ":" + canonicalJson(value.opt(k))
            }
        }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") {
            canonicalJson(value.opt(it))
        }
        is String -> JSONObject.quote(value)
        else -> value.toString()
    }

    /**
     * 只上传与云端现有内容不同的段：合并结果与远端逐段规范化
     * 比较（键序无关），没变的段不发请求。无变化时整轮零上传。
     * 拉取仍全量（合并需要），增量拉取需服务端 updated_at 协议，
     * 属后续优化。
     */
    private suspend fun pushSections(
        session: AccountSession,
        sections: Map<String, JSONObject>,
        remoteSections: Map<String, JSONObject>,
    ) {
        val changed = sections.filter { (kind, payload) ->
            val remote = remoteSections[kind]
            remote == null ||
                canonicalJson(payload) != canonicalJson(remote)
        }
        if (changed.isEmpty()) return
        val rows = JSONArray(changed.map { (kind, payload) ->
            JSONObject()
                .put("user_id", session.userId)
                .put("kind", kind)
                .put("payload", payload)
                .put(
                    "updated_at",
                    isoMs(payload.optLong("updatedAt")
                        .takeIf { it > 0 } ?: System.currentTimeMillis()),
                )
        })
        val (code, body) = request(
            "POST", "/rest/v1/user_data?on_conflict=user_id,kind",
            rows.toString(),
            bearer = session.accessToken,
            prefer = "resolution=merge-duplicates,return=minimal",
        )
        if (code !in 200..299) throw restException(code, body)
    }

    private fun restException(code: Int, body: String): RestException {
        val lower = body.lowercase(Locale.US)
        val needsSetup = code == 404 ||
            "pgrst205" in lower ||
            "could not find the table" in lower ||
            "42p01" in lower ||
            ("relation" in lower && "does not exist" in lower)
        return RestException(code, body, needsSetup)
    }

    private fun restErrorText(e: RestException): String = when {
        e.needsSetup ->
            "云端数据表还没建好，同步没完成；本地数据照常可用。" +
                "请在云端控制台的 SQL 编辑器里运行建表脚本" +
                "（仓库 supabase/040_account_sync.sql）后再同步。"
        e.code == 401 || e.code == 403 ->
            "云端拒绝了这次同步（权限不对），本地数据照常可用；" +
                "请确认建表脚本里的访问规则已生效，或退出后重新登录再试。"
        e.code == 429 -> "同步太频繁了，稍等一下再试；本地数据照常可用。"
        e.code in 500..599 -> "云端暂时不可用，同步没完成；本地数据照常可用，稍后重试。"
        else -> "同步没完成（云端返回 ${e.code}）；本地数据照常可用，稍后重试。"
    }

    private fun authErrorText(
        code: Int, body: String, magicLink: Boolean = false,
        usernameMode: Boolean = false,
    ): String {
        val o = runCatching { JSONObject(body) }.getOrNull()
        val raw = listOf(
            o?.optString("msg"), o?.optString("message"),
            o?.optString("error_description"), o?.optString("error"),
        ).firstOrNull { !it.isNullOrBlank() }.orEmpty()
        val lower = (raw + " " + o?.optString("error_code").orEmpty())
            .lowercase(Locale.US)
        return when {
            "rate limit" in lower || "rate_limit" in lower ||
                code == 429 -> when {
                usernameMode -> "试得太频繁了，稍等一分钟再试"
                magicLink -> "登录邮件发得太频繁了，稍等一分钟再试"
                else -> "验证码发得太频繁了，稍等一分钟再试"
            }
            // 用户名被占用（云端关邮箱确认时才明说；开着时是假 user，
            // 在 signUpWithUsername 里按 identities 为空判定）
            "already registered" in lower || "already been registered" in lower ||
                "user_already_exists" in lower || "email_exists" in lower ->
                if (usernameMode) "这个用户名已被占用，换一个试试"
                else "这个邮箱已经注册过了，直接登录即可"
            "invalid login credentials" in lower ||
                "invalid_credentials" in lower ->
                "用户名或密码不对。用户名账号没有绑定邮箱，" +
                    "密码忘了无法找回，只能重新注册一个新账号" +
                    "（旧账号的云端数据找不回）"
            "weak password" in lower || "weak_password" in lower ||
                ("password" in lower && "at least" in lower) ->
                "密码太弱了，换个至少 6 位、带数字的"
            "email not confirmed" in lower ||
                "email_not_confirmed" in lower -> when {
                usernameMode ->
                    "这个账号还没激活：云端开着邮箱确认，而用户名" +
                        "账号收不到确认信。请管理员在 Supabase 后台" +
                        " Authentication → Providers → Email 里关掉" +
                        " Confirm email；这个账号可能还需管理员手动" +
                        "确认或删除后重新注册"
                magicLink -> "这个邮箱还没完成确认，重新发送登录链接再点"
                else -> "这个邮箱还没完成确认，重新发送验证码再登录"
            }
            "expired" in lower || ("invalid" in lower && "token" in lower) ->
                if (magicLink) "登录链接已过期，重新发送一封再点"
                else "验证码不对或已过期，重新发送一次再填"
            "signups not allowed" in lower || "signup is disabled" in lower ||
                "signup_disabled" in lower ->
                "云端还没开启注册，请先在云端控制台开启邮箱登录"
            "invalid email" in lower || "unable to validate email" in lower ||
                "email_address_invalid" in lower ->
                if (usernameMode) "这个用户名云端不接受，换一个试试"
                else "邮箱格式不对，检查一下再试"
            code in 500..599 -> "云端暂时不可用，稍后再试"
            raw.isNotBlank() -> "没成功：$raw"
            else -> "没成功（云端返回 $code），稍后再试"
        }
    }

    // ---------- HTTP ----------

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private suspend fun request(
        method: String,
        path: String,
        jsonBody: String?,
        bearer: String?,
        prefer: String? = null,
        timeoutMs: Int = 20_000,
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        // 令牌只走 https：配置被改成 http 时拒绝连接，不明文发令牌
        if (!configUrl().startsWith("https://", ignoreCase = true)) {
            throw AccountException(
                "云端项目地址不是 https，已拒绝连接；" +
                    "请在账号页的云端项目配置里改回 https 地址",
            )
        }
        val url = configUrl() + path
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("apikey", configKey())
            // publishable 公开密钥只放 apikey 头，不冒充 Bearer
            // （它不是 JWT，放进 Authorization 会被云端当无效令牌拒）
            if (bearer != null) {
                conn.setRequestProperty("Authorization", "Bearer $bearer")
            }
            conn.setRequestProperty("Accept", "application/json")
            if (prefer != null) conn.setRequestProperty("Prefer", prefer)
            if (jsonBody != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use {
                    it.write(jsonBody.toByteArray(Charsets.UTF_8))
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream
                else conn.errorStream
            val text = stream?.let {
BoundedIo.readTextCapped(it, BoundedIo.MAX_SYNC_BYTES)
            } ?: ""
            code to text
        } finally {
            try { conn.disconnect() } catch (_: Exception) { }
        }
    }

    /** 二进制请求（头像上传）：与 [request] 同口径，只走 https。 */
    private suspend fun requestBytes(
        method: String,
        path: String,
        bytes: ByteArray,
        contentType: String,
        bearer: String?,
        extraHeaders: Map<String, String> = emptyMap(),
        timeoutMs: Int = 30_000,
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        if (!configUrl().startsWith("https://", ignoreCase = true)) {
            throw AccountException(
                "云端项目地址不是 https，已拒绝连接；" +
                    "请在账号页的云端项目配置里改回 https 地址",
            )
        }
        val conn = URL(configUrl() + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("apikey", configKey())
            if (bearer != null) {
                conn.setRequestProperty("Authorization", "Bearer $bearer")
            }
            conn.setRequestProperty("Content-Type", contentType)
            extraHeaders.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream
                else conn.errorStream
            val text = stream?.let {
BoundedIo.readTextCapped(it, BoundedIo.MAX_SYNC_BYTES)
            } ?: ""
            code to text
        } catch (e: IOException) {
            throw AccountException("连不上云端")
        } finally {
            try { conn.disconnect() } catch (_: Exception) { }
        }
    }

    private fun isoMs(ms: Long): String {
        val fmt = SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US,
        )
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(if (ms > 0) ms else System.currentTimeMillis()))
    }

    private fun parseIsoMs(rawText: String): Long {
        if (rawText.isBlank()) return 0L
        // 云端时间戳小数位可能是微秒（6 位），截到毫秒再解析
        val text = rawText.replace(Regex("""\.(\d{3})\d+"""), ".$1")
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                val fmt = SimpleDateFormat(pattern, Locale.US)
                if (pattern.endsWith("'Z'")) {
                    fmt.timeZone = TimeZone.getTimeZone("UTC")
                }
                fmt.parse(text)?.time ?: 0L
            }.getOrNull()
            if (parsed != null && parsed > 0) return parsed
        }
        return 0L
    }

    private companion object {
        /**
         * Magic Link 回跳地址：须与 AndroidManifest 的
         * flymemusic/auth-callback 深链、云端后台 Redirect URLs
         * 白名单三处一致，改一处必须三处一起改。
         */
        const val AUTH_REDIRECT = "flymemusic://auth-callback"
        const val AUTO_SYNC_DEBOUNCE_MS = 15_000L
        val EMAIL_REGEX = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    }
}
