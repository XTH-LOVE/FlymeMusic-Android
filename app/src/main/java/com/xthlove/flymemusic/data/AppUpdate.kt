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

/**
 * 更新源：填 GitHub 仓库「owner/repo」走 Releases 最新版，
 * 或填完整 https 地址（GitHub API 的 releases/latest 响应格式）。
 * 原生版若另建仓库，改这里即可，不用发新版。
 */
var Store.updateSource: String
    get() = getString("updateSource", "XTH-LOVE/flyme-music")
    set(v) = putString("updateSource", v)

/** 国内镜像加速前缀（拼在下载地址前），留空不用。默认 gh-proxy，可改。 */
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
    val apkUrl: String,
    val apkSize: Long,
    val pageUrl: String,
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

    /** 查 GitHub Releases 最新版，挑 .apk 附件（多个时优先带 release/arm64 字样的）。 */
    suspend fun check(ctx: Context, store: Store): UpdateCheck {
        val current = currentVersion(ctx)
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
     * 下载 APK 到 cache/update/，支持断点续传（Range）；
     * 直连失败自动换镜像前缀重试。onProgress(已下, 总量)。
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
        val candidates = buildList {
            add(info.apkUrl)
            if (mirror.isNotBlank() && !info.apkUrl.startsWith(mirror)) {
                add(mirror.trimEnd('/') + "/" + info.apkUrl)
            }
        }
        var lastError: Exception? = null
        for (url in candidates) {
            try {
                downloadOnce(url, file, info.apkSize, onProgress)
                if (info.apkSize <= 0 || file.length() == info.apkSize) {
                    return@withContext file
                }
                lastError = IllegalStateException("下载不完整，请重试")
            } catch (e: Exception) {
                lastError = e // 换镜像/重试时保留已下部分续传
            }
        }
        throw lastError ?: IllegalStateException("下载失败")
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
