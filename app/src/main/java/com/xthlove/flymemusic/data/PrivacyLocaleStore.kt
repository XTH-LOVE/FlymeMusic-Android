package com.xthlove.flymemusic.data

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * 语言 / 应用锁 / 隐私歌单 / 访客模式的本机设置（扩展属性挂 Store
 * 通用 settings 通道，与 BatchBStore 同套路，不改 Store 本体）。
 *
 * 安全口径（别夸大）：
 * - PIN 只存 PBKDF2-HMAC-SHA256 加盐哈希（12 万轮），不存明文；
 *   但 4–6 位 PIN 空间小，拿到本机数据文件的人可离线穷举——
 *   应用锁防的是「借手机的人顺手翻」，不是防取证级攻击，页面明说。
 * - 应用锁相关键进 ImportExport.SENSITIVE_SETTINGS：备份不导出、
 *   不导入，换机需重设 PIN；也不进账号云同步白名单。
 * - 访客模式 / 隐私歌单只是界面隐藏，不加密歌曲与歌单数据。
 */

// ---------- 界面语言 ----------

/** 界面语言：简体中文（默认）/ English / 繁體中文。 */
enum class AppLanguage(val id: String, val nativeLabel: String, val locale: Locale) {
    ZH("zh", "简体中文", Locale.SIMPLIFIED_CHINESE),
    EN("en", "English", Locale.ENGLISH),
    ZH_TW("zh-TW", "繁體中文", Locale.TRADITIONAL_CHINESE),
    ;

    companion object {
        fun fromId(id: String): AppLanguage =
            entries.firstOrNull { it.id == id } ?: ZH
    }
}

/** 界面语言 id（zh/en/zh-TW），默认简体中文；本机偏好不进云同步。 */
var Store.appLanguage: AppLanguage
    get() = AppLanguage.fromId(getString("appLanguage", AppLanguage.ZH.id))
    set(v) = putString("appLanguage", v.id)

object AppLocale {
    /**
     * attachBaseContext 阶段读已存语言：此时 Store 还没建，直接解析
     * flyme-store.json 的 settings.appLanguage（与 Store 同一文件）。
     * 读不到/损坏回落简体中文，绝不因语言设置拖垮冷启动。
     */
    fun storedLanguage(base: Context): AppLanguage = try {
        val file = File(base.filesDir, "flyme-store.json")
        if (!file.exists()) {
            AppLanguage.ZH
        } else {
            val text = BoundedIo.readFileTextCapped(
                file, BoundedIo.MAX_SYNC_BYTES,
            ) ?: return AppLanguage.ZH
            val root = JSONObject(text)
            val id = root.optJSONObject("settings")
                ?.optString("appLanguage", AppLanguage.ZH.id)
                ?: AppLanguage.ZH.id
            AppLanguage.fromId(id)
        }
    } catch (e: Exception) {
        AppLanguage.ZH
    }

    /**
     * 把语言套到 Context 上（stringResource 随之走 values-en /
     * values-zh-rTW；未资源化的文案仍是中文硬编码，属已知漏译，
     * 不假装全量翻译）。切换语言后需 Activity.recreate() 生效。
     */
    fun wrap(base: Context, language: AppLanguage): Context {
        val config = Configuration(base.resources.configuration)
        config.setLocale(language.locale)
        config.setLocales(LocaleList(language.locale))
        return base.createConfigurationContext(config)
    }
}

// ---------- 应用锁 ----------

/** 应用锁开关。开启前必须先设 PIN（UI 保证），无 PIN 时视为未启用。 */
var Store.appLockEnabled: Boolean
    get() = getBoolean("appLockEnabled", false)
    set(v) = putBoolean("appLockEnabled", v)

/** PIN 的 PBKDF2 哈希串（见 [PinHasher]），空 = 未设 PIN。绝不存明文。 */
var Store.appLockPinHash: String
    get() = getString("appLockPinHash", "")
    set(v) = putString("appLockPinHash", v)

/** 是否允许生物识别解锁（还需系统已录入指纹/人脸且 API≥28）。 */
var Store.appLockBiometric: Boolean
    get() = getBoolean("appLockBiometric", true)
    set(v) = putBoolean("appLockBiometric", v)

/**
 * 切后台多久后重新上锁（分钟）：0 = 立即，1/5/15 = 宽限期。
 * 冷启动只要应用锁开着就上锁，不受宽限期影响。
 */
var Store.appLockTimeoutMin: Int
    get() = getInt("appLockTimeoutMin", 1).let {
        if (it in listOf(0, 1, 5, 15)) it else 1
    }
    set(v) = putInt(
        "appLockTimeoutMin",
        if (v in listOf(0, 1, 5, 15)) v else 1,
    )

/** 应用锁是否真正生效（开关开 + 已设 PIN）。 */
val Store.appLockActive: Boolean
    get() = appLockEnabled && appLockPinHash.isNotBlank()

/** 连续输错次数与锁定截止时刻（防顺手乱试；重启不清零）。 */
var Store.appLockFailCount: Int
    get() = getInt("appLockFailCount", 0).coerceAtLeast(0)
    set(v) = putInt("appLockFailCount", v.coerceAtLeast(0))

var Store.appLockLockedUntilMs: Long
    get() = getString("appLockLockedUntilMs", "0").toLongOrNull() ?: 0L
    set(v) = putString("appLockLockedUntilMs", v.toString())

object PinHasher {
    private const val ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16

    /** PIN 合法性：4–6 位纯数字（与设置页/解锁页键盘一致）。 */
    fun isValidPin(pin: String): Boolean =
        pin.length in 4..6 && pin.all { it.isDigit() }

    /** 生成 "v1:轮数:盐B64:哈希B64"。 */
    fun hash(pin: String): String {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val derived = derive(pin, salt, ITERATIONS)
        val enc = Base64.getEncoder()
        return "v1:$ITERATIONS:${enc.encodeToString(salt)}:" +
            enc.encodeToString(derived)
    }

    /** 常量时间比对；格式损坏一律 false，不抛异常给 UI。 */
    fun verify(pin: String, stored: String): Boolean = try {
        val parts = stored.split(":")
        if (parts.size != 4 || parts[0] != "v1") {
            false
        } else {
            val iterations = parts[1].toInt()
            val salt = Base64.getDecoder().decode(parts[2])
            val expected = Base64.getDecoder().decode(parts[3])
            val actual = derive(pin, salt, iterations)
            MessageDigest.isEqual(expected, actual)
        }
    } catch (e: Exception) {
        false
    }

    private fun derive(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}

// ---------- 隐私歌单 ----------

/**
 * 被标为隐私的自建歌单 id 集合：曲库/我的页默认隐藏，
 * 在隐私页或歌单页经解锁（应用锁开时）后临时显示。
 * 只隐藏入口，歌单数据本身不加密（页面明说）。
 */
var Store.privatePlaylistIds: Set<String>
    get() = getString("privatePlaylistIds", "")
        .split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet()
    set(v) = putString("privatePlaylistIds", v.joinToString(","))

fun Store.isPrivatePlaylist(id: String): Boolean = id in privatePlaylistIds

/** 切换某自建歌单的隐私标记，返回切换后是否隐私。 */
fun Store.togglePrivatePlaylist(id: String): Boolean {
    val cur = privatePlaylistIds.toMutableSet()
    val nowPrivate = if (id in cur) {
        cur.remove(id); false
    } else {
        cur.add(id); true
    }
    privatePlaylistIds = cur
    return nowPrivate
}

// ---------- 访客模式 ----------

/**
 * 访客模式：借手机给别人听歌时隐藏收藏/统计/账号/历史与隐私歌单。
 * 持久化（进程被杀重启仍是访客，不会自己露出来）；退出访客时
 * 若已设 PIN 必须验 PIN/生物识别，没设 PIN 则任何人可退出——
 * 开启前 UI 会明说这一点，不假装有保护。
 */
var Store.guestMode: Boolean
    get() = getBoolean("guestMode", false)
    set(v) = putBoolean("guestMode", v)

/**
 * 外部表面隐私门：MediaSession 浏览树（车机/其他控制器）、桌面
 * 小组件、锁屏歌词等 App 界面之外的入口统一经这里判断，不能
 * 绕过访客模式 / 隐私歌单 / 应用锁枚举机主曲库。
 *
 * 口径：
 * - 访客模式：收藏/最近/歌单/本地/已下载一律不对外枚举，只留
 *   公开推荐与在线搜索；正在播放的曲目（访客自己点的）可显示，
 *   但收藏态不显示、收藏动作不执行；
 * - 应用锁已上锁：曲库枚举与正在播放元数据都隐藏，播放恢复
 *   不对外交付上次队列；仅保留播放/暂停/切歌等传输控制；
 * - 隐私歌单：永远不进外部枚举与搜索池，其中的曲目也从
 *   收藏/最近的外部列表里滤掉（歌单名与曲目都不露）。
 * 解锁状态由 AppRoot 在上锁/解锁时同步进来；进程冷启动默认
 * 未解锁（应用锁开着时外部表面先按已锁处理）。
 */
object ExternalPrivacy {
    @Volatile
    private var appUnlocked: Boolean = false

    fun setAppUnlocked(unlocked: Boolean) {
        appUnlocked = unlocked
    }

    /** 应用锁当前是否把外部表面挡住。 */
    fun lockBlocks(store: Store): Boolean =
        store.appLockActive && !appUnlocked

    /** 曲库类枚举（收藏/歌单/最近/本地/下载）是否隐藏。 */
    fun libraryHidden(store: Store): Boolean =
        store.guestMode || lockBlocks(store)

    /** 正在播放元数据（歌名/歌手/歌词/封面）是否隐藏。 */
    fun nowPlayingHidden(store: Store): Boolean = lockBlocks(store)

    /** 收藏态展示与收藏动作是否隐藏/禁用。 */
    fun favoriteHidden(store: Store): Boolean = libraryHidden(store)

    /** 隐私歌单里的全部曲目 key（外部列表逐首过滤用）。 */
    fun privateTrackKeys(store: Store): Set<String> {
        val ids = store.privatePlaylistIds
        if (ids.isEmpty()) return emptySet()
        return store.userPlaylists.value
            .filter { it.id in ids }
            .flatMap { it.tracks }
            .map { it.key }
            .toSet()
    }

    /** 外部可见的自建歌单（隐私歌单永远排除）。 */
    fun visibleUserPlaylists(store: Store): List<UserPlaylist> {
        val ids = store.privatePlaylistIds
        return store.userPlaylists.value.filter { it.id !in ids }
    }

    /** 滤掉隐私歌单曲目后的外部曲目列表。 */
    fun filterPrivateTracks(store: Store, tracks: List<Track>): List<Track> {
        val keys = privateTrackKeys(store)
        if (keys.isEmpty()) return tracks
        return tracks.filter { it.key !in keys }
    }
}
