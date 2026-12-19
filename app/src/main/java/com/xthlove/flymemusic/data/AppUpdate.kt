package com.xthlove.flymemusic.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile

// ---------- 自更新 / 流量设置（Store 扩展，键都在 settings 里） ----------

/** 自动检查更新，默认开（启动后静默查，24 小时最多一次）。 */
var Store.updateAutoCheck: Boolean
    get() = getBoolean("updateAutoCheck", true)
    set(v) = putBoolean("updateAutoCheck", v)

/** 原生版官方仓库（自更新查其 Releases）。旧网页版仓库 flyme-music 不再作更新源。 */
const val OFFICIAL_REPO = "XTH-LOVE/FlymeMusic-Android"

/** 官方网站（Cloudflare Pages，国内访问优先走此域名）。 */
const val OFFICIAL_SITE = "https://flyme-music-android.pages.dev"

/** 官网版本清单默认地址（自更新第二通道，格式见 checkSiteManifest）。 */
const val OFFICIAL_VERSION_JSON = "$OFFICIAL_SITE/version.json"

/** 旧默认更新源的各种存法，读到即迁移覆盖为新仓库。 */
private val LEGACY_UPDATE_SOURCES = setOf(
    "xth-love/flyme-music",
    "https://github.com/xth-love/flyme-music",
    "github.com/xth-love/flyme-music",
    "https://api.github.com/repos/xth-love/flyme-music/releases/latest",
)

/**
 * 更新源：填 GitHub 仓库「owner/repo」走 Releases 最新版，
 * 或填完整 https 地址（GitHub API 的 releases/latest 响应格式）。
 * 默认查新仓库 FlymeMusic-Android；旧配置存的旧仓库地址自动迁移覆盖，
 * 用户自填的其他更新源不受影响。
 */
var Store.updateSource: String
    get() {
        val saved = getString("updateSource", OFFICIAL_REPO)
        if (saved.trim().trimEnd('/').lowercase() in LEGACY_UPDATE_SOURCES) {
            putString("updateSource", OFFICIAL_REPO)
            return OFFICIAL_REPO
        }
        return saved
    }
    set(v) = putString("updateSource", v)

/**
 * 官网版本清单地址（双通道之一）：与 GitHub 并行竞速检查，
 * 下载时清单里的官网直链排第一。留空停用官网通道。
 */
var Store.updateManifestUrl: String
    get() = getString("updateManifestUrl", OFFICIAL_VERSION_JSON)
    set(v) = putString("updateManifestUrl", v)

/** 国内镜像加速前缀（拼在 GitHub 下载地址前），留空不用。默认 gh-proxy，可改。 */
var Store.updateMirror: String
    get() = getString("updateMirror", "https://gh-proxy.com/")
    set(v) = putString("updateMirror", v)

var Store.updateLastCheckAt: Long
    get() = getString("updateLastCheckAt", "0").toLongOrNull() ?: 0L
    set(v) = putString("updateLastCheckAt", v.toString())

/**
 * 用户点过「稍后再说」的版本（不带 v 前缀）：自动检查不再弹同一版，
 * 更高版本照常弹；手动检查不受影响（用户主动问就如实展示）。
 */
var Store.updateDismissedVersion: String
    get() = getString("updateDismissedVersion", "")
    set(v) = putString("updateDismissedVersion", v.trim().trimStart('v', 'V'))

/** 用户点过「跳过此版本」的版本，语义同上（与稍后再说分开记，便于日后区分）。 */
var Store.updateSkippedVersion: String
    get() = getString("updateSkippedVersion", "")
    set(v) = putString("updateSkippedVersion", v.trim().trimStart('v', 'V'))

/** 该版本是否已被用户稍后/跳过（自动弹窗抑制判断，版本号忽略 v 前缀）。 */
fun Store.isUpdateVersionSuppressed(version: String): Boolean {
    val v = version.trim().trimStart('v', 'V')
    if (v.isBlank()) return false
    return v == updateDismissedVersion || v == updateSkippedVersion
}

/**
 * Release 说明轻量 Markdown 清洗：只去符号、留文字，不做富文本渲染。
 * 处理标题 #、加粗/斜体/删除线、行内代码与代码围栏、链接/图片、
 * 列表符（转 ·）、引用、分割线、表格、HTML 标签与多余空行。
 * 下划线斜体（_x_）不处理，避免误伤文件名/标识符里的下划线。
 */
fun cleanReleaseNotes(raw: String): String {
    if (raw.isBlank()) return raw.trim()
    val out = mutableListOf<String>()
    var inFence = false
    for (rawLine in raw.replace("\r\n", "\n").replace('\r', '\n').lines()) {
        var line = rawLine.trimEnd()
        val trimmed = line.trim()
        // 代码围栏整行去掉，围栏内文字原样保留（只去行尾空白）
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            inFence = !inFence
            continue
        }
        if (inFence) {
            out.add(line)
            continue
        }
        // 分割线 / 表格分隔行整行去掉
        if (trimmed.matches(Regex("""([-*_])(\s*\1){2,}""")) ||
            trimmed.matches(Regex("""\|?[\s:|-]+\|?""")) && '-' in trimmed &&
            trimmed.count { it == '|' } >= 1 && trimmed.all { it in "|-: " }
        ) {
            continue
        }
        // 表格行：| a | b | → a · b
        if (trimmed.startsWith("|") && trimmed.endsWith("|") &&
            trimmed.count { it == '|' } >= 2
        ) {
            line = trimmed.trim('|').split('|')
                .map { it.trim() }.filter { it.isNotEmpty() }
                .joinToString(" · ")
        }
        line = line
            // 标题 / 引用前缀
            .replace(Regex("""^\s{0,3}#{1,6}(?:\s+|(?=[\u4e00-\u9fff]))"""), "")
            .replace(Regex("""^\s{0,3}>\s?"""), "")
            // 任务列表 / 无序列表 → ·
            .replace(Regex("""^(\s*)[-*+]\s+\[[ xX]]\s+"""), "$1· ")
            .replace(Regex("""^(\s*)[-*+]\s+"""), "$1· ")
            // 图片 ![alt](url) → alt；链接 [text](url) → text
            .replace(Regex("""!\[([^\]]*)]\([^)]*\)"""), "$1")
            .replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1")
            // 行内代码 / 加粗 / 删除线 / 斜体（星号版）
            .replace(Regex("""`([^`]+)`"""), "$1")
            .replace(Regex("""\*\*([^*]+)\*\*"""), "$1")
            .replace(Regex("""__([^_]+)__"""), "$1")
            .replace(Regex("""~~([^~]+)~~"""), "$1")
            .replace(Regex("""\*([^*\s][^*]*)\*"""), "$1")
            // HTML：<br> 换行，其余标签去掉留文字
            .replace(Regex("""(?i)<br\s*/?>"""), "\n")
            .replace(Regex("""</?[A-Za-z][^>]*>"""), "")
            // 转义符 \* \# 等还原为字面字符
            .replace(Regex("""\\([\\`*_{}\[\]()#+\-.!|])"""), "$1")
            .trimEnd()
        out.add(line)
    }
    // 连续空行压成一个，首尾空行去掉
    val collapsed = mutableListOf<String>()
    for (line in out) {
        if (line.isBlank() && (collapsed.isEmpty() || collapsed.last().isBlank())) {
            continue
        }
        collapsed.add(line)
    }
    while (collapsed.isNotEmpty() && collapsed.last().isBlank()) {
        collapsed.removeAt(collapsed.lastIndex)
    }
    return collapsed.joinToString("\n").trim()
}

/** 省流模式：播放音质压到 128k、下载强制仅 WiFi。 */
var Store.dataSaver: Boolean
    get() = getBoolean("dataSaver", false)
    set(v) = putBoolean("dataSaver", v)

/** 本月播放流量估算（字节，字符串存 Long 防溢出），按码率×时长累计。 */
var Store.trafficMonthKey: String
    get() = getString("trafficMonthKey", "")
    set(v) = putString("trafficMonthKey", v)
var Store.trafficMonthBytes: Long
    get() = getString("trafficMonthBytes", "0").toLongOrNull() ?: 0L
    set(v) = putString("trafficMonthBytes", v.toString())

/** 上次备份时间（仅记录，不提醒）。 */
var Store.lastBackupAt: Long
    get() = getString("lastBackupAt", "0").toLongOrNull() ?: 0L
    set(v) = putString("lastBackupAt", v.toString())

data class UpdateInfo(
    val version: String,
    /** 更新说明原文（Markdown，UI 轻量渲染；纯文本兜底走 cleanReleaseNotes）。 */
    val notes: String,
    /** 主下载地址（官网直链优先时即官网地址，否则 GitHub 地址）。 */
    val apkUrl: String,
    val apkSize: Long,
    val pageUrl: String,
    /** 全部下载通道，按优先级：官网直链 → GitHub 直连（镜像在 download 时追加）。 */
    val downloadUrls: List<String> = listOf(apkUrl),
    /** 清单/GitHub 资产提供的 SHA-256（可选），下载后校验，不符换通道重试。 */
    val sha256: String = "",
    /**
     * 目标 versionCode（官网清单必填、GitHub 通道读 Release 里的
     * version.json 资产补齐；0 = 通道没给）。版本新旧判断
     * versionCode 优先，缺失才比 versionName。
     */
    val versionCode: Long = 0L,
    /** 信息来源通道："site"（官网清单）/ "github" / "site+github"（已合并）。 */
    val channel: String = "",
)

sealed interface UpdateCheck {
    data class Available(val info: UpdateInfo) : UpdateCheck
    data class UpToDate(val current: String) : UpdateCheck
    data class Failed(val message: String) : UpdateCheck
}

object AppUpdate {
    /** APK 下载硬上限（清单未声明大小时兜底，防通道返回无限流）。 */
    private const val MAX_APK_BYTES = 256L * 1024 * 1024

    /** 查更新响应体上限（Release JSON/清单都远小于此，防恶意大响应）。 */
    private const val MAX_CHECK_BYTES = 2 * 1024 * 1024

    /**
     * 查更新节流缓存 TTL：自动检查在 TTL 内直接用上次响应体解析，
     * 不发网络请求；手动检查绕过 TTL，但带 ETag/Last-Modified
     * 条件请求，未变更时 304 复用缓存体（省流量、防 GitHub 限流）。
     */
    private const val CHECK_CACHE_TTL_MS = 30L * 60 * 1000

    /** 网络全挂时允许拿多旧的缓存兜底（再旧宁可报错不误导）。 */
    private const val CHECK_CACHE_STALE_MS = 7L * 24 * 3600 * 1000

    /** 更新说明原文上限（防超长 body 撑爆弹窗/缓存）。 */
    private const val MAX_NOTES_CHARS = 20_000

    /** 并发 check 串行化：后到者等先到者完事后命中 TTL 缓存，不双发请求。 */
    private val checkMutex = Mutex()

    fun currentVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0.0.0"
    } catch (e: Exception) { "0.0.0" }

    fun currentVersionCode(ctx: Context): Long = try {
        versionCodeOf(ctx.packageManager.getPackageInfo(ctx.packageName, 0))
    } catch (e: Exception) { 0L }

    /** longVersionCode 是 API 28+，minSdk 26 的设备走旧字段。 */
    private fun versionCodeOf(info: android.content.pm.PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()

    /** 本机支持的 ABI（按偏好序）；APK 带原生库时必须命中其一。 */
    private fun supportedAbis(): List<String> =
        Build.SUPPORTED_ABIS?.toList().orEmpty()

    /**
     * 文件名/清单声明的 ABI 是否与本机冲突。只认明确写出的 ABI 标记：
     * 声明了本机不支持的 ABI（如 x86_64 包发给 arm64 手机）即冲突；
     * 没写 ABI 的不靠文件名猜，下载后查 APK 内 lib/ 目录定论。
     */
    private fun abiNameConflicts(name: String): Boolean {
        val n = name.lowercase()
        val supported = supportedAbis().map { it.lowercase() }
        val known = listOf(
            "arm64-v8a", "armeabi-v7a", "armeabi", "x86_64", "x86", "arm64", "arm32",
        )
        val declared = known.filter { token ->
            // arm64 是 arm64-v8a 的子串、x86 是 x86_64 的子串，避免重复判定
            token in n && !(token == "arm64" && "arm64-v8a" in n) &&
                !(token == "x86" && "x86_64" in n) &&
                !(token == "armeabi" && "armeabi-v7a" in n)
        }
        if (declared.isEmpty()) return false
        return declared.none { token ->
            when (token) {
                "arm64" -> "arm64-v8a" in supported
                "arm32" -> supported.any { it.startsWith("armeabi") }
                else -> token in supported
            }
        }
    }

    /** 版本名比较：去掉 v 前缀与 -后缀，逐段比数字。>0 表示 a 更新。 */
    fun compareVersionNames(a: String, b: String): Int {
        fun parts(v: String) = v.trim().trimStart('v', 'V')
            .substringBefore('-').substringBefore('+')
            .split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val pa = parts(a); val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }; val y = pb.getOrElse(i) { 0 }
            if (x != y) return if (x > y) 1 else -1
        }
        return 0
    }

    /** 版本名是否更新（仅比名字；有 versionCode 时优先用 [isNewerInfo]）。 */
    fun isNewer(latest: String, current: String): Boolean =
        compareVersionNames(latest, current) > 0

    /**
     * 目标是否真比当前新：versionCode 优先——两边都有 code 时
     * 只看 code（同名热修复 code 大即新版；名字大但 code 不大
     * 视为降级/造假不更新），任一缺 code 才回落比 versionName。
     */
    fun isNewerInfo(ctx: Context, info: UpdateInfo): Boolean {
        val curCode = currentVersionCode(ctx)
        if (info.versionCode > 0 && curCode > 0) {
            return info.versionCode > curCode
        }
        return isNewer(info.version, currentVersion(ctx))
    }

    /** 两份更新信息谁更新：versionCode 优先，缺失比 versionName。 */
    private fun compareInfos(a: UpdateInfo, b: UpdateInfo): Int {
        if (a.versionCode > 0 && b.versionCode > 0 &&
            a.versionCode != b.versionCode
        ) {
            return if (a.versionCode > b.versionCode) 1 else -1
        }
        return compareVersionNames(a.version, b.version)
    }

    private fun apiUrl(source: String): String {
        val s = source.trim()
        return if (s.startsWith("http://") || s.startsWith("https://")) s
        else "https://api.github.com/repos/$s/releases/latest"
    }

    /**
     * 双通道并行竞速检查更新：官网清单（Cloudflare，国内稳）与
     * GitHub Releases 同时发请求，任一先查到新版即用（只给另一
     * 通道一个短宽限期合并下载直链，不等它超时）；一通道失败/
     * 已最新时等另一通道定论，两边都失败才报失败。
     * 用户自填非官方更新源时只走 GitHub 通道（不混官网清单）；
     * 更新源留空且清单在时只走官网通道。
     *
     * 节流：[forceRefresh]=false（自动检查）时 TTL 内复用缓存响应；
     * 手动检查传 true 绕过 TTL，但仍发 ETag/Last-Modified 条件
     * 请求，304 时复用缓存体。网络失败且有未过期太久的缓存时
     * 拿缓存兜底解析，不因一时断网就报检查失败。
     */
    suspend fun check(
        ctx: Context,
        store: Store,
        forceRefresh: Boolean = false,
    ): UpdateCheck = checkMutex.withLock {
        val current = currentVersion(ctx)
        val official = store.updateSource.trim().trimEnd('/')
            .equals(OFFICIAL_REPO, ignoreCase = true)
        val siteEnabled = official && store.updateManifestUrl.isNotBlank()
        val githubEnabled = store.updateSource.isNotBlank()
        val result = when {
            siteEnabled && githubEnabled -> raceChannels(
                site = { fetchSiteManifest(ctx, store, current, forceRefresh) },
                github = { checkGithub(ctx, store, current, forceRefresh) },
            )
            siteEnabled -> fetchSiteManifest(ctx, store, current, forceRefresh)
            githubEnabled -> checkGithub(ctx, store, current, forceRefresh)
            else -> UpdateCheck.Failed("更新源和官网清单都没设置")
        }
        if (result !is UpdateCheck.Failed) {
            store.updateLastCheckAt = System.currentTimeMillis()
        }
        result
    }

    /**
     * 竞速合并：先完成者若是新版，给另一通道短宽限合并后采用；
     * 先完成者已最新/失败则等另一通道（它可能查到更新的版，
     * 如官网清单还没跟上时 GitHub 先有新版）。
     */
    private suspend fun raceChannels(
        site: suspend () -> UpdateCheck,
        github: suspend () -> UpdateCheck,
    ): UpdateCheck = coroutineScope {
        val siteD = async { site() }
        val githubD = async { github() }
        try {
            val (firstIsSite, first) = select<Pair<Boolean, UpdateCheck>> {
                siteD.onAwait { true to it }
                githubD.onAwait { false to it }
            }
            val otherD = if (firstIsSite) githubD else siteD
            if (first is UpdateCheck.Available) {
                // 官网先到：GitHub 只补直链，宽限短；
                // GitHub 先到：多等一会儿官网（官网直链国内优先）
                val graceMs = if (firstIsSite) 600L else 2_000L
                val other = withTimeoutOrNull(graceMs) { otherD.await() }
                if (other == null) {
                    otherD.cancel()
                    first
                } else {
                    mergeResults(
                        siteResult = if (firstIsSite) first else other,
                        githubResult = if (firstIsSite) other else first,
                    )
                }
            } else {
                // 先到者没查到新版：等另一通道定论再合并
                val other = otherD.await()
                mergeResults(
                    siteResult = if (firstIsSite) first else other,
                    githubResult = if (firstIsSite) other else first,
                )
            }
        } catch (e: CancellationException) {
            siteD.cancel(); githubD.cancel()
            throw e
        }
    }

    /** 两通道结果合并：新版优先、版本高者胜、同版合并下载通道。 */
    private fun mergeResults(
        siteResult: UpdateCheck,
        githubResult: UpdateCheck,
    ): UpdateCheck {
        val siteInfo = (siteResult as? UpdateCheck.Available)?.info
        val githubInfo = (githubResult as? UpdateCheck.Available)?.info
        return when {
            siteInfo != null && githubInfo != null -> {
                val cmp = compareInfos(siteInfo, githubInfo)
                when {
                    cmp > 0 -> UpdateCheck.Available(siteInfo)
                    cmp < 0 -> UpdateCheck.Available(githubInfo)
                    else -> {
                        // 同版本但 SHA 不一致：不混用两边直链（防串包/
                        // 篡改），整份采用官网清单（官网优先口径）
                        val shaConflict = siteInfo.sha256.isNotBlank() &&
                            githubInfo.sha256.isNotBlank() &&
                            siteInfo.sha256 != githubInfo.sha256
                        if (shaConflict) {
                            UpdateCheck.Available(siteInfo)
                        } else {
                            val urls = (siteInfo.downloadUrls +
                                githubInfo.downloadUrls).distinct()
                            UpdateCheck.Available(
                                siteInfo.copy(
                                    apkUrl = urls.first(),
                                    downloadUrls = urls,
                                    sha256 = siteInfo.sha256
                                        .ifBlank { githubInfo.sha256 },
                                    apkSize = if (siteInfo.apkSize > 0) {
                                        siteInfo.apkSize
                                    } else {
                                        githubInfo.apkSize
                                    },
                                    versionCode = maxOf(
                                        siteInfo.versionCode,
                                        githubInfo.versionCode,
                                    ),
                                    // 说明取更长的那份（GitHub body 通常更全）
                                    notes = if (githubInfo.notes.length >
                                        siteInfo.notes.length
                                    ) {
                                        githubInfo.notes
                                    } else {
                                        siteInfo.notes
                                    },
                                    channel = "site+github",
                                ),
                            )
                        }
                    }
                }
            }
            siteInfo != null -> siteResult
            githubInfo != null -> githubResult
            siteResult is UpdateCheck.UpToDate -> siteResult
            githubResult is UpdateCheck.UpToDate -> githubResult
            else -> UpdateCheck.Failed(
                "检查更新失败：官网通道" +
                    "（${(siteResult as? UpdateCheck.Failed)?.message ?: "无结果"}）；" +
                    "GitHub 通道" +
                    "（${(githubResult as? UpdateCheck.Failed)?.message ?: "无结果"}）",
            )
        }
    }

    // ---------- 查更新缓存（TTL + ETag/Last-Modified） ----------

    private data class CachedCheck(
        val url: String,
        val etag: String,
        val lastModified: String,
        val fetchedAt: Long,
        val body: String,
    )

    private fun checkCacheFile(ctx: Context, channel: String): File =
        File(File(ctx.cacheDir, "update-check").apply { mkdirs() }, "$channel.json")

    private fun readCheckCache(ctx: Context, channel: String): CachedCheck? = try {
        val text = BoundedIo.readFileTextCapped(
            checkCacheFile(ctx, channel), MAX_CHECK_BYTES + 64 * 1024,
        ) ?: return null
        val o = JSONObject(text)
        CachedCheck(
            url = o.optString("url"),
            etag = o.optString("etag"),
            lastModified = o.optString("lastModified"),
            fetchedAt = o.optLong("fetchedAt"),
            body = o.optString("body"),
        ).takeIf { it.body.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    private fun writeCheckCache(ctx: Context, channel: String, c: CachedCheck) {
        try {
            val o = JSONObject()
                .put("url", c.url)
                .put("etag", c.etag)
                .put("lastModified", c.lastModified)
                .put("fetchedAt", c.fetchedAt)
                .put("body", c.body)
            checkCacheFile(ctx, channel).writeText(o.toString())
        } catch (_: Exception) {
            // 缓存写失败不影响本次检查结果
        }
    }

    /**
     * 带缓存的条件 GET：TTL 内（且非强制）直接回缓存体；
     * 否则发 If-None-Match / If-Modified-Since，304 回缓存体并
     * 刷新时间；200 回新体并落缓存。请求失败时有未太旧的缓存
     * 则回缓存体兜底，没有才抛错（HttpException 带状态码）。
     * 缓存按 URL 校验：用户改了更新源/清单地址，旧缓存自动失效。
     */
    private suspend fun fetchCheckBody(
        ctx: Context,
        channel: String,
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        forceRefresh: Boolean,
    ): String {
        val cached = readCheckCache(ctx, channel)
            ?.takeIf { it.url == url }
        val now = System.currentTimeMillis()
        if (!forceRefresh && cached != null &&
            now - cached.fetchedAt < CHECK_CACHE_TTL_MS
        ) {
            return cached.body
        }
        // 公网明文 http 先升级 https 试（与 Http.getChecked 同口径）
        val attempts = listOfNotNull(NetPolicy.upgradedHttps(url), url).distinct()
        var lastError: Exception? = null
        for (attemptUrl in attempts) {
            try {
                val condHeaders = headers.toMutableMap()
                cached?.etag?.takeIf { it.isNotBlank() }
                    ?.let { condHeaders["If-None-Match"] = it }
                cached?.lastModified?.takeIf { it.isNotBlank() }
                    ?.let { condHeaders["If-Modified-Since"] = it }
                when (val r = conditionalGet(attemptUrl, condHeaders, timeoutMs)) {
                    is ConditionalResult.Body -> {
                        writeCheckCache(
                            ctx, channel,
                            CachedCheck(
                                url = url,
                                etag = r.etag,
                                lastModified = r.lastModified,
                                fetchedAt = System.currentTimeMillis(),
                                body = r.text,
                            ),
                        )
                        return r.text
                    }
                    ConditionalResult.NotModified -> {
                        if (cached != null) {
                            writeCheckCache(
                                ctx, channel,
                                cached.copy(
                                    fetchedAt = System.currentTimeMillis(),
                                ),
                            )
                            return cached.body
                        }
                        throw IOException("服务器返回未变更但本地没有缓存")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        // 失败兜底：未太旧的缓存仍可解析（断网/限流时不误报）
        if (cached != null && now - cached.fetchedAt < CHECK_CACHE_STALE_MS) {
            return cached.body
        }
        throw lastError ?: IOException("检查更新请求失败")
    }

    private sealed interface ConditionalResult {
        data class Body(
            val text: String,
            val etag: String,
            val lastModified: String,
        ) : ConditionalResult

        data object NotModified : ConditionalResult
    }

    /** 单次条件 GET（可取消：协程取消即断连接，与 Http 同口径）。 */
    private suspend fun conditionalGet(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): ConditionalResult = withContext(Dispatchers.IO) {
        NetPolicy.requireSecureForCredentials(url, headers)
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", Http.UA)
        conn.setRequestProperty("Accept", "application/json, text/plain, */*")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        val job = currentCoroutineContext()[Job]
        val handle = job?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                try {
                    conn.disconnect()
                } catch (_: Exception) {
                }
            }
        }
        try {
            val code = conn.responseCode
            when {
                code == 304 -> ConditionalResult.NotModified
                code in 200..299 -> {
                    val text = conn.inputStream.use {
                        BoundedIo.readTextCapped(it, MAX_CHECK_BYTES)
                    }
                    ConditionalResult.Body(
                        text = text,
                        etag = conn.getHeaderField("ETag").orEmpty(),
                        lastModified = conn.getHeaderField("Last-Modified")
                            .orEmpty(),
                    )
                }
                else -> {
                    // 读掉错误体再抛（连接复用/错误信息完整性）
                    try {
                        conn.errorStream?.use {
                            BoundedIo.readTextCapped(it, 64 * 1024)
                        }
                    } catch (_: Exception) {
                    }
                    throw Http.HttpException(code, "HTTP $code")
                }
            }
        } catch (e: Exception) {
            if (job?.isActive == false && e !is CancellationException) {
                throw CancellationException()
            }
            throw e
        } finally {
            handle?.dispose()
            try {
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /** 查 GitHub Releases 最新版，挑 .apk 附件（多个时优先带 release/本机 ABI 字样的）。 */
    private suspend fun checkGithub(
        ctx: Context,
        store: Store,
        current: String,
        forceRefresh: Boolean,
    ): UpdateCheck {
        val text = try {
            fetchCheckBody(
                ctx, "github", apiUrl(store.updateSource),
                mapOf(
                    "Accept" to "application/vnd.github+json",
                    "X-GitHub-Api-Version" to "2022-11-28",
                ),
                timeoutMs = 15_000,
                forceRefresh = forceRefresh,
            )
        } catch (e: Http.HttpException) {
            return UpdateCheck.Failed(
                when (e.code) {
                    404 -> "更新源还没有发布版本（或仓库地址不对）"
                    403 -> "GitHub 接口限流，稍后再试"
                    else -> "检查更新失败（HTTP ${e.code}），稍后再试"
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return UpdateCheck.Failed("检查更新失败，网络可能连不上 GitHub，稍后再试")
        }
        val parsed = parseGithubRelease(text, current)
        val info = (parsed as? UpdateCheck.Available)?.info ?: return parsed
        // GitHub 响应本身没有 versionCode：Release 里带 version.json
        // 资产时顺手读它补齐（发版流水线固定上传），读不到不影响
        // 本通道结果（回落比 versionName）。校验与官网 worker 同口径：
        // version 必须与 tag 一致、sha 与资产 digest 不冲突才采信。
        if (info.versionCode > 0) return parsed
        val manifest = fetchGithubManifestAsset(text, info) ?: return parsed
        return UpdateCheck.Available(
            info.copy(
                versionCode = manifest.first,
                sha256 = info.sha256.ifBlank { manifest.second },
                notes = info.notes.ifBlank { manifest.third },
            ),
        )
    }

    /** 读 Release 资产 version.json，返回 (versionCode, sha256, notes)；不合规返回 null。 */
    private suspend fun fetchGithubManifestAsset(
        releaseJson: String,
        info: UpdateInfo,
    ): Triple<Long, String, String>? {
        val assetUrl = try {
            val assets = JSONObject(releaseJson).optJSONArray("assets")
                ?: return null
            var found = ""
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val name = a.optString("name")
                if (name == "version.json" || name == "release-manifest.json") {
                    found = a.optString("browser_download_url")
                    break
                }
            }
            found
        } catch (_: Exception) {
            return null
        }
        if (assetUrl.isBlank() ||
            !assetUrl.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        val text = try {
            when (val r = conditionalGet(assetUrl, emptyMap(), timeoutMs = 8_000)) {
                is ConditionalResult.Body -> r.text
                ConditionalResult.NotModified -> return null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        return try {
            if (!text.trimStart().startsWith("{")) return null
            val o = JSONObject(text)
            val version = o.optString("version").trim().trimStart('v', 'V')
            val code = o.optLong("versionCode", 0)
            val sha = o.optString("sha256").trim().lowercase()
                .removePrefix("sha256:")
            when {
                version != info.version -> null
                code <= 0 -> null
                sha.isNotBlank() && !sha.matches(Regex("[0-9a-f]{64}")) -> null
                info.sha256.isNotBlank() && sha.isNotBlank() &&
                    sha != info.sha256 -> null
                else -> Triple(
                    code, sha,
                    o.optString("notes").trim().take(MAX_NOTES_CHARS),
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 解析 GitHub releases/latest 响应（纯解析，不发请求）。 */
    private fun parseGithubRelease(
        text: String,
        current: String,
    ): UpdateCheck {
        return try {
            val o = JSONObject(text)
            val tag = o.optString("tag_name").ifBlank { o.optString("name") }
            if (tag.isBlank()) return UpdateCheck.Failed("更新源没有返回版本号")
            if (!isNewer(tag, current)) return UpdateCheck.UpToDate(current)
            val assets = o.optJSONArray("assets")
            var best: JSONObject? = null
            var bestScore = -1
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name").lowercase()
                    if (!name.endsWith(".apk")) continue
                    // 文件名明说 ABI 且本机不支持的资产直接排除，不下载错架构包
                    if (abiNameConflicts(name)) continue
                    var score = 0
                    if ("release" in name) score += 2
                    if (supportedAbis().any { it.lowercase() in name }) score += 2
                    else if ("arm64" in name) score += 1
                    if ("debug" in name) score -= 4
                    if (score > bestScore) { bestScore = score; best = a }
                }
            }
            val apkUrl = best?.optString("browser_download_url").orEmpty()
            if (apkUrl.isBlank()) {
                return UpdateCheck.Failed("发现新版 $tag，但发布里没有 APK 安装包")
            }
            // GitHub 资产 digest（sha256:<hex>）作下载后校验值
            val digest = best?.optString("digest").orEmpty().trim().lowercase()
            val sha256 = digest.removePrefix("sha256:")
                .takeIf { digest.startsWith("sha256:") &&
                    it.matches(Regex("[0-9a-f]{64}")) } ?: ""
            UpdateCheck.Available(
                UpdateInfo(
                    version = tag.trimStart('v', 'V'),
                    // 说明保留 Markdown 原文，UI 轻量渲染
                    notes = o.optString("body").trim()
                        .take(MAX_NOTES_CHARS)
                        .ifBlank { "（发布说明为空）" },
                    apkUrl = apkUrl,
                    apkSize = best?.optLong("size") ?: 0L,
                    pageUrl = o.optString("html_url"),
                    sha256 = sha256,
                    channel = "github",
                ),
            )
        } catch (e: Exception) {
            UpdateCheck.Failed("更新源返回的内容看不懂，稍后再试")
        }
    }

    /**
     * 官网版本清单（version.json）约定格式，字段容错解析：
     * {
     *   "version": "0.2.5",            // 或 tag_name / versionName，可带 v 前缀
     *   "versionCode": 13,             // 官方清单必填（结构化发版），
     *                                  // 缺失视为清单不完整、不提供更新
     *   "notes": "更新说明…",          // 或 body / changelog / releaseNotes，字符串或字符串数组
     *   "apkUrl": "https://…/FlymeMusic-0.2.5-release.apk", // 或 downloadUrl / url / apk，可为相对路径
     *   "size": 11984736,              // 或 apkSize / fileSize，可选
     *   "sha256": "…",                 // 或 checksum，可选，下载后校验
     *   "pageUrl": "https://flyme-music-android.pages.dev/", // 或 html_url / homepage，可选
     *   "downloads": ["https://…apk"] // 可选，额外下载通道（字符串或 {"url":…} 对象）
     * }
     * 与 site/_worker.js 口径一致：worker 优先读 Release 资产
     * version.json（含 version/versionCode/sha256/size/notes，
     * version 须与 tag 一致），再组装官网 /version.json 输出。
     */
    private suspend fun fetchSiteManifest(
        ctx: Context,
        store: Store,
        current: String,
        forceRefresh: Boolean,
    ): UpdateCheck {
        val manifestUrl = store.updateManifestUrl.trim()
        if (manifestUrl.isBlank()) return UpdateCheck.Failed("官网清单未启用")
        val text = try {
            fetchCheckBody(
                ctx, "site", manifestUrl,
                mapOf("Accept" to "application/json"),
                timeoutMs = 12_000,
                forceRefresh = forceRefresh,
            )
        } catch (e: Http.HttpException) {
            return UpdateCheck.Failed("官网清单 HTTP ${e.code}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return UpdateCheck.Failed("官网清单连不上")
        }
        return parseSiteManifest(ctx, text, manifestUrl, current)
    }

    /** 解析官网 version.json 清单（纯解析，不发请求）。 */
    private fun parseSiteManifest(
        ctx: Context,
        text: String,
        manifestUrl: String,
        current: String,
    ): UpdateCheck {
        // 官网未放 version.json 时 SPA 兜底会返回首页 HTML，识别后明说未发布
        if (!text.trimStart().startsWith("{")) {
            return UpdateCheck.Failed("官网清单尚未发布")
        }
        return try {
            val o = JSONObject(text)
            // worker 在清单缺失时回 503 + error 字段：如实透出，不当新版
            val workerError = o.optString("error").trim()
            if (workerError.isNotBlank()) {
                return UpdateCheck.Failed(
                    o.optString("message").trim()
                        .ifBlank { "官网清单暂时不可用（$workerError）" },
                )
            }
            fun str(vararg keys: String): String {
                for (k in keys) {
                    val v = o.optString(k).trim()
                    if (v.isNotBlank() && v != "null") return v
                }
                return ""
            }
            val tag = str("version", "tag_name", "versionName", "name")
            if (tag.isBlank()) return UpdateCheck.Failed("官网清单没有版本号")
            // 官方清单必须带 versionCode（结构化发版约定）：缺失
            // 说明发版没补 manifest，宁可报清单不完整也不靠
            // versionName 猜。用户自配清单保持兼容、仍可省略。
            val manifestCode = o.optLong("versionCode", 0)
            if (manifestCode <= 0 &&
                manifestUrl.startsWith(OFFICIAL_SITE)
            ) {
                return UpdateCheck.Failed(
                    "官网清单缺少 versionCode，发版清单不完整",
                )
            }
            // 新旧判断 versionCode 优先：code 在时只看 code
            // （同名热修复 code 大即新版；名字大 code 不大是降级包）
            val curCode = currentVersionCode(ctx)
            val newer = if (manifestCode > 0 && curCode > 0) {
                manifestCode > curCode
            } else {
                isNewer(tag, current)
            }
            if (!newer) return UpdateCheck.UpToDate(current)
            // 清单声明 ABI 且本机不支持时不提供下载
            val declaredAbi = str("abi", "arch", "architecture")
            if (declaredAbi.isNotBlank() && abiNameConflicts(declaredAbi)) {
                return UpdateCheck.Failed("官网清单的安装包架构与本机不符")
            }
            // SHA 字段给了就必须是合法 64 位十六进制，畸形不静默降级为不校验
            val manifestSha = str("sha256", "checksum").lowercase()
                .removePrefix("sha256:")
            if (manifestSha.isNotBlank() &&
                !manifestSha.matches(Regex("[0-9a-f]{64}"))) {
                return UpdateCheck.Failed("官网清单的校验值格式不对")
            }
            fun resolve(u: String): String = when {
                u.isBlank() -> ""
                u.startsWith("http://") || u.startsWith("https://") -> u
                u.startsWith("/") -> OFFICIAL_SITE + u
                else -> manifestUrl.substringBeforeLast('/', OFFICIAL_SITE) + "/" + u
            }
            val urls = mutableListOf<String>()
            resolve(str("apkUrl", "downloadUrl", "url", "apk"))
                .takeIf { it.isNotBlank() }?.let { urls.add(it) }
            o.optJSONArray("downloads")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i)
                    val u = when (item) {
                        is JSONObject -> item.optString("url")
                            .ifBlank { item.optString("apkUrl") }
                        else -> item?.toString().orEmpty()
                    }
                    resolve(u.trim()).takeIf { it.isNotBlank() }?.let { urls.add(it) }
                }
            }
            val distinct = urls.distinct()
                .filter { !abiNameConflicts(it.substringAfterLast('/')) }
            if (distinct.isEmpty()) {
                return UpdateCheck.Failed("官网清单发现新版 $tag，但没有适合本机的 APK 下载地址")
            }
            val notesRaw = o.opt("notes") ?: o.opt("body")
                ?: o.opt("changelog") ?: o.opt("releaseNotes")
            // 说明保留 Markdown 原文（数组转无序列表），UI 轻量渲染
            val notes = when (notesRaw) {
                is org.json.JSONArray -> (0 until notesRaw.length())
                    .joinToString("\n") { "- " + notesRaw.optString(it) }
                else -> notesRaw?.toString().orEmpty()
            }.trim().take(MAX_NOTES_CHARS).ifBlank { "（发布说明为空）" }
            val size = listOf("size", "apkSize", "fileSize")
                .firstNotNullOfOrNull { o.optLong(it).takeIf { v -> v > 0 } } ?: 0L
            UpdateCheck.Available(
                UpdateInfo(
                    version = tag.trimStart('v', 'V'),
                    notes = notes,
                    apkUrl = distinct.first(),
                    apkSize = size,
                    pageUrl = resolve(str("pageUrl", "html_url", "homepage"))
                        .ifBlank { OFFICIAL_SITE },
                    downloadUrls = distinct,
                    sha256 = manifestSha,
                    versionCode = manifestCode,
                    channel = "site",
                ),
            )
        } catch (e: Exception) {
            UpdateCheck.Failed("官网清单内容看不懂")
        }
    }

    /**
     * 下载 APK 到 cache/update/，支持断点续传（Range）；
     * 通道顺序官网直链→GitHub直连→镜像加速，失败自动切换。onProgress(已下, 总量)。
     * 可取消：调用方取消协程后立即断开当前连接并抛 [CancellationException]
     * （不换通道重试），已下部分保留在缓存文件里，下次 Range 续传。
     */
    suspend fun download(
        ctx: Context,
        store: Store,
        info: UpdateInfo,
        onProgress: (Long, Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        // 目标版本必须真比当前新（versionCode 优先；清单/调用方
        // 造假时不下载降级包，同名热修复 code 大则放行）
        if (!isNewerInfo(ctx, info)) {
            throw IllegalStateException("目标版本不比当前版本新，已停止下载")
        }
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        // 版本号来自远端清单，拼文件名先消毒防路径穿越
        val safeVersion = info.version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val file = File(dir, "flyme-music-$safeVersion.apk")
        if (file.exists() && info.apkSize > 0 && file.length() == info.apkSize) {
            // 缓存命中也验：SHA（清单给了时）+ 包名/签名/版本/ABI，
            // 任一不过删缓存走正常下载，不把旧坏包直接送去安装
            val shaOk = info.sha256.isBlank() ||
                sha256Of(file) == info.sha256.lowercase()
            if (shaOk && verifyApk(ctx, file, info.version) == null) {
                onProgress(file.length(), info.apkSize)
                return@withContext file
            }
            file.delete()
        }
        val mirror = store.updateMirror.trim()
        // 通道顺序：官网直链（Cloudflare）→ GitHub 直连 → 镜像加速（仅 GitHub 地址）
        // 只走 https：明文通道的包即使有签名校验也不该进下载链
        val candidates = buildList {
            addAll(info.downloadUrls.ifEmpty { listOf(info.apkUrl) })
            if (mirror.isNotBlank()) {
                info.downloadUrls
                    .filter { it.contains("github.com") && !it.startsWith(mirror) }
                    .forEach { add(mirror.trimEnd('/') + "/" + it) }
            }
        }.distinct().filter { it.startsWith("https://", ignoreCase = true) }
        if (candidates.isEmpty()) {
            throw IllegalStateException("没有可用的 https 下载通道")
        }
        val job = currentCoroutineContext()[Job]
        var lastError: Exception? = null
        for (url in candidates) {
            currentCoroutineContext().ensureActive()
            try {
                downloadOnce(url, file, info.apkSize, job, onProgress)
                currentCoroutineContext().ensureActive()
                if (info.apkSize > 0 && file.length() != info.apkSize) {
                    lastError = IllegalStateException("下载不完整，请重试")
                    continue
                }
                if (info.sha256.isNotBlank() &&
                    sha256Of(file) != info.sha256.lowercase()) {
                    file.delete() // 校验不符可能是坏包/串包，删掉换通道重下
                    lastError = IllegalStateException("安装包校验不通过，已换通道重试")
                    continue
                }
                // 每通道下完即验包（包名/签名/版本>当前/ABI），
                // 镜像给假包时删掉换下一通道，不等到安装环节才发现
                val problem = verifyApk(ctx, file, info.version)
                if (problem != null) {
                    file.delete()
                    lastError = IllegalStateException(problem)
                    continue
                }
                return@withContext file
            } catch (e: CancellationException) {
                throw e // 用户取消：不换通道，已下部分留作续传
            } catch (e: Exception) {
                if (job?.isActive == false) throw CancellationException()
                lastError = e // 换通道/重试时保留已下部分续传
            }
        }
        throw lastError ?: IllegalStateException("下载失败")
    }

    /** 文件 SHA-256（流式）；UpdateInstaller 装前复验共用。 */
    internal fun sha256Of(file: File): String {
        // 流式计算，不把整个 APK 读进内存
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun downloadOnce(
        url: String,
        file: File,
        expectedSize: Long,
        job: Job?,
        onProgress: (Long, Long) -> Unit,
    ) {
        var existing = if (file.exists()) file.length() else 0L
        if (expectedSize > 0 && existing > expectedSize) {
            file.delete(); existing = 0
        }
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", Http.UA)
        if (existing > 0) conn.setRequestProperty("Range", "bytes=$existing-")
        // 阻塞读不响应协程取消：取消时主动断连接打断 read，
        // 否则要等 readTimeout（30s）才停得下来
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                try { conn.disconnect() } catch (_: Exception) { }
            }
        }
        try {
            val code = conn.responseCode
            val append = code == 206 && existing > 0
            if (code !in 200..299) throw IllegalStateException("下载失败（HTTP $code）")
            val total = when {
                expectedSize > 0 -> expectedSize
                conn.contentLengthLong > 0 ->
                    conn.contentLengthLong + if (append) existing else 0
                else -> 0L
            }
            var done = if (append) existing else 0L
            conn.inputStream.use { input ->
                java.io.FileOutputStream(file, append).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (job?.isActive == false) throw CancellationException()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        // 硬上限：清单没给大小时也不许无限写盘
                        val cap = if (expectedSize > 0) expectedSize
                            else MAX_APK_BYTES
                        if (done > cap) {
                            throw IllegalStateException(
                                "安装包大小异常，已停止下载",
                            )
                        }
                        onProgress(done, total)
                    }
                }
            }
        } catch (e: Exception) {
            // 断连接打断 read 抛的是 IOException，按取消语义上报
            if (job?.isActive == false && e !is CancellationException) {
                throw CancellationException()
            }
            throw e
        } finally {
            cancelHandle?.dispose()
            conn.disconnect()
        }
    }

    /**
     * 安装前校验（fail-closed）：包名一致、签名证书与当前 App 相同、
     * 版本真比当前新（给了 [expectedVersion] 还须与清单版本一致）、
     * 原生库 ABI 与本机匹配。任何一项读不到/对不上都拒绝，
     * 不再「读不到签名就放行交给系统」。返回 null = 通过。
     */
    fun verifyApk(
        ctx: Context,
        file: File,
        expectedVersion: String = "",
    ): String? {
        val pm = ctx.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return "安装包损坏或不是有效的 APK，已停止安装"
        if (archive.packageName != ctx.packageName) {
            return "安装包不是 Flyme Music（包名不符），已停止安装"
        }
        // 版本：versionCode 优先——两边 code 都读得到时只看 code
        // （同名热修复 code 大放行；名字大但 code 不大是降级包拒绝）；
        // code 读不到才回落比 versionName。清单说几版就得是几版。
        val archiveVersion = archive.versionName?.trimStart('v', 'V').orEmpty()
        if (archiveVersion.isBlank()) {
            return "安装包没有版本号，已停止安装"
        }
        if (expectedVersion.isNotBlank() &&
            archiveVersion != expectedVersion.trim().trimStart('v', 'V')) {
            return "安装包版本与更新清单不一致，已停止安装"
        }
        val curCode = currentVersionCode(ctx)
        val archiveCode = versionCodeOf(archive)
        if (curCode > 0 && archiveCode > 0) {
            if (archiveCode <= curCode) {
                return "安装包版本号不比当前版本新，已停止安装"
            }
        } else if (!isNewer(archiveVersion, currentVersion(ctx))) {
            return "安装包版本不比当前版本新，已停止安装"
        }
        // ABI：APK 带 lib/<abi>/ 原生库时必须有本机支持的 ABI
        val apkAbis = try {
            val found = mutableSetOf<String>()
            ZipFile(file).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val name = entries.nextElement().name
                    if (name.startsWith("lib/")) {
                        name.split('/').getOrNull(1)
                            ?.takeIf { it.isNotBlank() }?.let { found.add(it) }
                    }
                }
            }
            found
        } catch (e: Exception) {
            return "安装包读取失败，已停止安装"
        }
        if (apkAbis.isNotEmpty() &&
            apkAbis.none { abi -> supportedAbis().any { it.equals(abi, true) } }) {
            return "安装包架构（${apkAbis.joinToString()}）与本机不符，已停止安装"
        }
        fun certHashes(info: android.content.pm.PackageInfo): Set<String> {
            val signers = info.signingInfo?.apkContentsSigners ?: return emptySet()
            return signers.map { sig ->
                MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                    .joinToString("") { "%02x".format(it) }
            }.toSet()
        }
        val current = try {
            pm.getPackageInfo(ctx.packageName, flags)
        } catch (e: Exception) { null }
            ?: return "读不到当前版本签名，无法确认安装包真伪，已停止安装"
        val mine = certHashes(current)
        val theirs = certHashes(archive)
        if (mine.isEmpty() || theirs.isEmpty()) {
            return "安装包或当前版本没有可校验的签名，已停止安装"
        }
        if (mine.intersect(theirs).isEmpty()) {
            return "安装包签名与当前版本不一致，可能是假包，已停止安装"
        }
        return null
    }

    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /** 跳系统「允许安装未知应用」设置页（本 App 的那一页）。 */
    fun openInstallPermission(ctx: Context) {
        try {
            ctx.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${ctx.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            try {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) { }
        }
    }

    /**
     * 拉起系统安装器（FileProvider 授权，cache/update 已在 file_paths）。
     * 拉起前再验一次包（防下载校验后缓存文件被换），验不过不拉起、
     * 返回 false；调用方应据此提示用户（旧调用方忽略返回值也不误装）。
     */
    fun install(ctx: Context, file: File): Boolean {
        if (verifyApk(ctx, file) != null) return false
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
        return true
    }
}
