package com.xthlove.flymemusic.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

// ---------- 自更新 / 流量 / 备份提醒设置（Store 扩展，键都在 settings 里） ----------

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
 * 官网版本清单地址（双通道第二通道）：GitHub 检查失败/超时时自动查此清单，
 * 下载时清单里的官网直链排第一。留空停用第二通道。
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

/** 备份自动提醒（超 30 天没备份启动时提醒一次）与上次备份时间。 */
var Store.backupRemind: Boolean
    get() = getBoolean("backupRemind", true)
    set(v) = putBoolean("backupRemind", v)
var Store.lastBackupAt: Long
    get() = getString("lastBackupAt", "0").toLongOrNull() ?: 0L
    set(v) = putString("lastBackupAt", v.toString())

data class UpdateInfo(
    val version: String,
    val notes: String,
    /** 主下载地址（官网直链优先时即官网地址，否则 GitHub 地址）。 */
    val apkUrl: String,
    val apkSize: Long,
    val pageUrl: String,
    /** 全部下载通道，按优先级：官网直链 → GitHub 直连（镜像在 download 时追加）。 */
    val downloadUrls: List<String> = listOf(apkUrl),
    /** 官网清单提供的 SHA-256（可选），下载后校验，不符换通道重试。 */
    val sha256: String = "",
)

sealed interface UpdateCheck {
    data class Available(val info: UpdateInfo) : UpdateCheck
    data class UpToDate(val current: String) : UpdateCheck
    data class Failed(val message: String) : UpdateCheck
}

object AppUpdate {

    fun currentVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0.0.0"
    } catch (e: Exception) { "0.0.0" }

    /** 版本号比较：去掉 v 前缀与 -后缀，逐段比数字。 */
    fun isNewer(latest: String, current: String): Boolean {
        fun parts(v: String) = v.trim().trimStart('v', 'V')
            .substringBefore('-').substringBefore('+')
            .split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val a = parts(latest); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun apiUrl(source: String): String {
        val s = source.trim()
        return if (s.startsWith("http://") || s.startsWith("https://")) s
        else "https://api.github.com/repos/$s/releases/latest"
    }

    /**
     * 双通道检查更新：主查 GitHub Releases；失败/超时自动查官网版本清单
     * （Cloudflare 域名，国内更稳）。GitHub 查到新版时也会顺手读一次官网清单，
     * 把官网直链排到下载通道最前面。用户自填非官方更新源时不走官网通道。
     */
    suspend fun check(ctx: Context, store: Store): UpdateCheck {
        val current = currentVersion(ctx)
        val github = checkGithub(ctx, store, current)
        val official = store.updateSource.trim().trimEnd('/')
            .equals(OFFICIAL_REPO, ignoreCase = true)
        if (!official || store.updateManifestUrl.isBlank()) return github
        return when (github) {
            is UpdateCheck.Available -> {
                // 官网清单同版本时把官网直链插到下载通道最前（国内加速优先）
                val site = fetchSiteManifest(store, current, timeoutMs = 8_000)
                val siteInfo = (site as? UpdateCheck.Available)?.info
                if (siteInfo != null && siteInfo.version == github.info.version) {
                    val urls = (siteInfo.downloadUrls + github.info.downloadUrls).distinct()
                    UpdateCheck.Available(
                        github.info.copy(
                            apkUrl = urls.first(),
                            downloadUrls = urls,
                            sha256 = github.info.sha256.ifBlank { siteInfo.sha256 },
                            apkSize = if (github.info.apkSize > 0) github.info.apkSize
                                else siteInfo.apkSize,
                        )
                    )
                } else github
            }
            is UpdateCheck.UpToDate -> github
            is UpdateCheck.Failed -> {
                // GitHub 连不上/限流/无发布：转官网清单通道
                when (val site = fetchSiteManifest(store, current, timeoutMs = 12_000)) {
                    is UpdateCheck.Available, is UpdateCheck.UpToDate -> {
                        store.updateLastCheckAt = System.currentTimeMillis()
                        site
                    }
                    is UpdateCheck.Failed -> UpdateCheck.Failed(
                        github.message + "；官网通道也未查到（${site.message}）"
                    )
                }
            }
        }
    }

    /** 查 GitHub Releases 最新版，挑 .apk 附件（多个时优先带 release/arm64 字样的）。 */
    private suspend fun checkGithub(
        ctx: Context, store: Store, current: String,
    ): UpdateCheck {
        return try {
            val text = Http.getChecked(
                apiUrl(store.updateSource),
                mapOf(
                    "Accept" to "application/vnd.github+json",
                    "X-GitHub-Api-Version" to "2022-11-28",
                ),
                timeoutMs = 15_000,
            )
            store.updateLastCheckAt = System.currentTimeMillis()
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
                    var score = 0
                    if ("release" in name) score += 2
                    if ("arm64" in name) score += 1
                    if ("debug" in name) score -= 4
                    if (score > bestScore) { bestScore = score; best = a }
                }
            }
            val apkUrl = best?.optString("browser_download_url").orEmpty()
            if (apkUrl.isBlank()) {
                return UpdateCheck.Failed("发现新版 $tag，但发布里没有 APK 安装包")
            }
            UpdateCheck.Available(
                UpdateInfo(
                    version = tag.trimStart('v', 'V'),
                    notes = o.optString("body").trim().ifBlank { "（发布说明为空）" },
                    apkUrl = apkUrl,
                    apkSize = best?.optLong("size") ?: 0L,
                    pageUrl = o.optString("html_url"),
                )
            )
        } catch (e: Http.HttpException) {
            UpdateCheck.Failed(
                when (e.code) {
                    404 -> "更新源还没有发布版本（或仓库地址不对）"
                    403 -> "GitHub 接口限流，稍后再试"
                    else -> "检查更新失败（HTTP ${e.code}），稍后再试"
                }
            )
        } catch (e: Exception) {
            UpdateCheck.Failed("检查更新失败，网络可能连不上 GitHub，稍后再试")
        }
    }

    /**
     * 官网版本清单（version.json）约定格式，字段容错解析：
     * {
     *   "version": "0.2.5",            // 或 tag_name / versionName，可带 v 前缀
     *   "versionCode": 13,             // 可选，仅展示/参考
     *   "notes": "更新说明…",          // 或 body / changelog / releaseNotes，字符串或字符串数组
     *   "apkUrl": "https://…/FlymeMusic-0.2.5-release.apk", // 或 downloadUrl / url / apk，可为相对路径
     *   "size": 11984736,              // 或 apkSize / fileSize，可选
     *   "sha256": "…",                 // 或 checksum，可选，下载后校验
     *   "pageUrl": "https://flyme-music-android.pages.dev/", // 或 html_url / homepage，可选
     *   "downloads": ["https://…apk"] // 可选，额外下载通道（字符串或 {"url":…} 对象）
     * }
     */
    private suspend fun fetchSiteManifest(
        store: Store, current: String, timeoutMs: Int,
    ): UpdateCheck {
        val manifestUrl = store.updateManifestUrl.trim()
        if (manifestUrl.isBlank()) return UpdateCheck.Failed("官网清单未启用")
        return try {
            val text = Http.getChecked(
                manifestUrl,
                mapOf("Accept" to "application/json"),
                timeoutMs = timeoutMs,
            )
            // 官网未放 version.json 时 SPA 兜底会返回首页 HTML，识别后明说未发布
            if (!text.trimStart().startsWith("{")) {
                return UpdateCheck.Failed("官网清单尚未发布")
            }
            val o = JSONObject(text)
            fun str(vararg keys: String): String {
                for (k in keys) {
                    val v = o.optString(k).trim()
                    if (v.isNotBlank() && v != "null") return v
                }
                return ""
            }
            val tag = str("version", "tag_name", "versionName", "name")
            if (tag.isBlank()) return UpdateCheck.Failed("官网清单没有版本号")
            if (!isNewer(tag, current)) return UpdateCheck.UpToDate(current)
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
            if (distinct.isEmpty()) {
                return UpdateCheck.Failed("官网清单发现新版 $tag，但没有 APK 下载地址")
            }
            val notesRaw = o.opt("notes") ?: o.opt("body")
                ?: o.opt("changelog") ?: o.opt("releaseNotes")
            val notes = when (notesRaw) {
                is org.json.JSONArray -> (0 until notesRaw.length())
                    .joinToString("\n") { "· " + notesRaw.optString(it) }
                else -> notesRaw?.toString().orEmpty()
            }.trim().ifBlank { "（发布说明为空）" }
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
                    sha256 = str("sha256", "checksum").lowercase(),
                )
            )
        } catch (e: Http.HttpException) {
            UpdateCheck.Failed("官网清单 HTTP ${e.code}")
        } catch (e: Exception) {
            UpdateCheck.Failed("官网清单连不上")
        }
    }

    /**
     * 下载 APK 到 cache/update/，支持断点续传（Range）；
     * 通道顺序官网直链→GitHub直连→镜像加速，失败自动切换。onProgress(已下, 总量)。
     */
    suspend fun download(
        ctx: Context,
        store: Store,
        info: UpdateInfo,
        onProgress: (Long, Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        val file = File(dir, "flyme-music-${info.version}.apk")
        if (file.exists() && info.apkSize > 0 && file.length() == info.apkSize) {
            onProgress(file.length(), info.apkSize)
            return@withContext file
        }
        val mirror = store.updateMirror.trim()
        // 通道顺序：官网直链（Cloudflare）→ GitHub 直连 → 镜像加速（仅 GitHub 地址）
        val candidates = buildList {
            addAll(info.downloadUrls.ifEmpty { listOf(info.apkUrl) })
            if (mirror.isNotBlank()) {
                info.downloadUrls
                    .filter { it.contains("github.com") && !it.startsWith(mirror) }
                    .forEach { add(mirror.trimEnd('/') + "/" + it) }
            }
        }.distinct()
        var lastError: Exception? = null
        for (url in candidates) {
            try {
                downloadOnce(url, file, info.apkSize, onProgress)
                if (info.apkSize > 0 && file.length() != info.apkSize) {
                    lastError = IllegalStateException("下载不完整，请重试")
                    continue
                }
                if (info.sha256.isNotBlank() && sha256Of(file) != info.sha256) {
                    file.delete() // 校验不符可能是坏包/串包，删掉换通道重下
                    lastError = IllegalStateException("安装包校验不通过，已换通道重试")
                    continue
                }
                return@withContext file
            } catch (e: Exception) {
                lastError = e // 换通道/重试时保留已下部分续传
            }
        }
        throw lastError ?: IllegalStateException("下载失败")
    }

    private fun sha256Of(file: File): String {
        // APK 约 12MB，整读计算足够；避免 use+while 组合触发编译器后端问题
        val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun downloadOnce(
        url: String,
        file: File,
        expectedSize: Long,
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
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 安装前校验：包名必须一致、签名证书必须与当前 App 相同，
     * 防下到假包/错包。返回 null = 通过，否则是人话原因。
     */
    fun verifyApk(ctx: Context, file: File): String? {
        val pm = ctx.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return "安装包损坏或不是有效的 APK，已停止安装"
        if (archive.packageName != ctx.packageName) {
            return "安装包不是 Flyme Music（包名不符），已停止安装"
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
        } catch (e: Exception) { null } ?: return null // 读不到本机签名就不拦，交给系统
        val mine = certHashes(current)
        val theirs = certHashes(archive)
        if (mine.isNotEmpty() && theirs.isNotEmpty() && mine.intersect(theirs).isEmpty()) {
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

    /** 拉起系统安装器（FileProvider 授权，cache/update 已在 file_paths）。 */
    fun install(ctx: Context, file: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }
}
