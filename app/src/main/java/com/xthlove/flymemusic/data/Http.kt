package com.xthlove.flymemusic.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

/**
 * 有界读取：所有网络/文件/解压输入的统一上限，防恶意或损坏的
 * 响应把整份内容读进内存 OOM。超限抛 [IOException]（人话原因），
 * 调用方按普通网络/文件失败处理，绝不截断后当完整数据解析。
 */
object BoundedIo {
    const val MAX_TEXT_BYTES = 8 * 1024 * 1024
    const val MAX_SYNC_BYTES = 32 * 1024 * 1024
    const val MAX_BACKUP_CHARS = 48 * 1024 * 1024

    fun readBytesCapped(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw IOException("内容超过 ${maxBytes / 1024 / 1024}MB 上限，已停止读取")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun readTextCapped(
        input: InputStream,
        maxBytes: Int = MAX_TEXT_BYTES,
    ): String = readBytesCapped(input, maxBytes).toString(Charsets.UTF_8)

    /** 文件有界读：先看长度再读，超限返回 null（缓存类调用方直接当未命中）。 */
    fun readFileTextCapped(file: java.io.File, maxBytes: Int): String? = try {
        if (!file.isFile || file.length() > maxBytes) null
        else file.inputStream().use { readTextCapped(it, maxBytes) }
    } catch (e: Exception) {
        null
    }
}

/**
 * 明文 HTTP 收敛策略。AndroidManifest 仍须 usesCleartextTraffic=true
 * （平台 CDN 直链、用户局域网 Go 服务、LX 脚本与播客源都可能只有
 * http，且 networkSecurityConfig 无法按局域网网段放行），所以
 * 收敛在代码层执行：
 * - 带凭据（Authorization/apikey/Cookie/令牌头）的请求只许 https
 *   或回环/局域网 http，公网明文直接拒绝，绝不把令牌发出去；
 * - 无凭据的公网 http GET 先升级 https 试，失败才回落原 http
 *   （播客源等只有 http 的公开内容不被一刀切打死）；
 * - 播放直链探测/下载不带凭据，不在此列（签名 URL 改 scheme
 *   可能失效），其风险在隐私政策里明说。
 */
object NetPolicy {
    private val CREDENTIAL_HEADERS = setOf(
        "authorization", "apikey", "cookie", "x-api-token",
        "x-api-key", "proxy-authorization",
    )

    fun hostOf(url: String): String = try {
        URI(url.trim()).host?.lowercase().orEmpty()
    } catch (e: Exception) {
        ""
    }

    /** 回环/局域网/链路本地主机（明文可接受的范围）。 */
    fun isLocalHost(host: String): Boolean {
        val h = host.trim().trim('[', ']').trimEnd('.').lowercase()
        if (h == "localhost" || h.endsWith(".localhost") ||
            h.endsWith(".local") || h.endsWith(".lan") || h == "::1"
        ) return true
        val parts = h.split(".")
        if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
            val a = parts[0].toInt(); val b = parts[1].toInt()
            return a == 127 || a == 10 || (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) || (a == 169 && b == 254) ||
                (a == 100 && b in 64..127)
        }
        return h.startsWith("fe80:") ||
            (h.contains(":") && (h.startsWith("fc") || h.startsWith("fd")))
    }

    fun isCleartextPublic(url: String): Boolean =
        url.trim().startsWith("http://", ignoreCase = true) &&
            !isLocalHost(hostOf(url))

    /** 带凭据请求的目标校验；不合规抛 IOException 说明原因。 */
    fun requireSecureForCredentials(
        url: String,
        headers: Map<String, String>,
    ) {
        val hasCredential = headers.keys.any {
            it.lowercase() in CREDENTIAL_HEADERS
        }
        if (hasCredential && isCleartextPublic(url)) {
            throw IOException(
                "拒绝把登录凭据发到明文 http 地址（${hostOf(url)}），" +
                    "请改用 https 地址",
            )
        }
    }

    /** 公网 http 的 https 升级版；不适用返回 null。 */
    fun upgradedHttps(url: String): String? =
        if (isCleartextPublic(url)) {
            "https://" + url.trim().substringAfter("://")
        } else {
            null
        }
}

object Http {
    const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /**
     * 阻塞式 HttpURLConnection 的真取消：协程被取消（切歌/超时）时立刻
     * disconnect() 掐断 socket，旧解析请求不再占着 GD 并发闸门/配额
     * 等 readTimeout；断开引发的 IOException 在已取消时统一转回
     * CancellationException，绝不被上层 catch(Exception) 吞成普通失败
     * 后继续连环重试下一通道。
     */
    private suspend fun <T> cancellableIo(
        create: () -> HttpURLConnection,
        block: suspend (HttpURLConnection) -> T,
    ): T = withContext(Dispatchers.IO) {
        val conn = create()
        // Job 无 invokeOnCancellation（那是 CancellableContinuation 的）：
        // 用 invokeOnCompletion 且仅取消时 disconnect，等价原意
        val handle = currentCoroutineContext()[kotlinx.coroutines.Job]
            ?.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    try { conn.disconnect() } catch (_: Exception) { }
                }
            }
        try {
            val result = block(conn)
            ensureActive()
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isActive) throw CancellationException("请求已取消")
            throw e
        } finally {
            handle?.dispose()
            try { conn.disconnect() } catch (_: Exception) { }
        }
    }

    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 20_000,
    ): String {
        NetPolicy.requireSecureForCredentials(url, headers)
        // 无凭据公网 http 先升级 https，失败回落原地址（见 NetPolicy）
        val upgraded = NetPolicy.upgradedHttps(url)
        if (upgraded != null) {
            try {
                return getOnce(upgraded, headers, timeoutMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // https 不通才回落明文公开内容
            }
        }
        return getOnce(url, headers, timeoutMs)
    }

    private suspend fun getOnce(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): String = cancellableIo({ URL(url).openConnection() as HttpURLConnection }) { conn ->
        conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
        conn.setRequestProperty("User-Agent", UA)
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        stream?.use { BoundedIo.readTextCapped(it) } ?: ""
    }

    class HttpException(val code: Int, message: String) : Exception(message)

    /** 带状态码校验的 GET：非 2xx 抛 HttpException，调用方能透出真实原因。 */
    suspend fun getChecked(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 15_000,
    ): String {
        NetPolicy.requireSecureForCredentials(url, headers)
        val upgraded = NetPolicy.upgradedHttps(url)
        if (upgraded != null) {
            try {
                return getCheckedOnce(upgraded, headers, timeoutMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                // https 有响应但报错（如 404）也回落试原 http 源
                return getCheckedOnce(url, headers, timeoutMs)
            } catch (e: Exception) {
                return getCheckedOnce(url, headers, timeoutMs)
            }
        }
        return getCheckedOnce(url, headers, timeoutMs)
    }

    private suspend fun getCheckedOnce(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): String = cancellableIo({ URL(url).openConnection() as HttpURLConnection }) { conn ->
        conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "application/json, text/plain, */*")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.use { BoundedIo.readTextCapped(it) } ?: ""
        if (code !in 200..299) throw HttpException(code, "HTTP $code")
        text
    }

    /** GD 接口用的完整浏览器特征头：缺这些更容易被 Cloudflare 风控拦（403 Just a moment）。 */
    val GD_HEADERS = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 14; Redmi K100 Pro Max) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
        "Referer" to "https://music.gdstudio.xyz/",
        "Origin" to "https://music.gdstudio.xyz",
        "Sec-Fetch-Dest" to "empty",
        "Sec-Fetch-Mode" to "cors",
        "Sec-Fetch-Site" to "same-site",
    )

    /** 诊断用 GET：不抛错，返回 (HTTP 码, 响应文本)，网络异常码为 -1。 */
    suspend fun getDiag(
        url: String,
        timeoutMs: Int = 15_000,
        headers: Map<String, String> = emptyMap(),
    ): Pair<Int, String> {
        // 诊断通道同样不许把凭据发到公网明文；不做 https 升级，
        // 诊断要看的正是配置的那个地址本身通不通
        try {
            NetPolicy.requireSecureForCredentials(url, headers)
        } catch (e: Exception) {
            return -1 to (e.message ?: "地址不安全")
        }
        return cancellableIo({ URL(url).openConnection() as HttpURLConnection }) { conn ->
            conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "application/json, text/plain, */*")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            try {
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.use { BoundedIo.readTextCapped(it) } ?: ""
                code to text
            } catch (e: CancellationException) {
                throw e // 取消不是「网络异常 -1」，吞掉会让上层继续连环请求占配额
            } catch (e: Exception) {
                // disconnect 掐断引发的 IOException：已取消则转回取消
                currentCoroutineContext().ensureActive()
                -1 to (e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** 不跟随重定向的探测：返回 (HTTP 码, Location)，Meting type=url/pic 用。 */
    suspend fun headLocation(
        url: String,
        timeoutMs: Int = 12_000,
    ): Pair<Int, String> =
        cancellableIo({ URL(url).openConnection() as HttpURLConnection }) { conn ->
            conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", UA)
            conn.responseCode to (conn.getHeaderField("Location") ?: "")
        }

    /**
     * 直链探测（试听防线用）：Range bytes=0-1023 只取文件头，
     * 手动跟随重定向拿到最终 CDN 地址与总字节数
     * （Content-Range 总长优先；服务端忽略 Range 回 200 时
     * 用 Content-Length）。只读 1KB 就断开，不下载整曲。
     * 网络失败返回 null（无法证伪，由 StreamGuard 按 UNKNOWN
     * 处理）；协程取消照常抛 CancellationException。
     * 响应头若是 HTML/JSON 错误页（哪怕 Content-Type 伪装
     * octet-stream），按首字节嗅探改标 text/html 让上层判无效——
     * Meting QQ 空 body/错误页旧版被当直链就是栽在这里。
     */
    suspend fun probeStream(
        url: String,
        timeoutMs: Int = 6_000,
    ): StreamProbe? = withContext(Dispatchers.IO) {
        var current = url
        var connRef: HttpURLConnection? = null
        val handle = currentCoroutineContext()[kotlinx.coroutines.Job]
            ?.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    try { connRef?.disconnect() } catch (_: Exception) { }
                }
            }
        try {
            repeat(6) {
                val conn = URL(current).openConnection() as HttpURLConnection
                connRef = conn
                try {
                    conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
                    conn.instanceFollowRedirects = false
                    conn.setRequestProperty("User-Agent", UA)
                    conn.setRequestProperty("Accept", "*/*")
                    conn.setRequestProperty("Range", "bytes=0-1023")
                    val code = conn.responseCode
                    if (code in 301..308) {
                        val location = conn.getHeaderField("Location")
                        if (!location.isNullOrBlank()) {
                            current = URL(URL(current), location).toString()
                            return@repeat
                        }
                    }
                    val contentRange = conn.getHeaderField("Content-Range") ?: ""
                    val rangeTotal = contentRange.substringAfter('/', "")
                        .trim().toLongOrNull()
                    val contentLength = conn.contentLengthLong
                    val total = when {
                        rangeTotal != null && rangeTotal > 0 -> rangeTotal
                        code == 200 && contentLength >= 0 -> contentLength
                        else -> -1L
                    }
                    var type = conn.contentType ?: ""
                    // 嗅探首字节：错误页常伪装成 octet-stream
                    try {
                        val stream = if (code in 200..299) conn.inputStream
                            else conn.errorStream
                        val head = ByteArray(512)
                        val n = stream?.read(head) ?: -1
                        if (n > 0) {
                            val text = String(head, 0, n, Charsets.UTF_8)
                                .trimStart('\uFEFF', ' ', '\n', '\r', '\t')
                            if (text.startsWith("<") || text.startsWith("{")) {
                                type = "text/html"
                            }
                        } else if (code in 200..299 && total < 0) {
                            // 200 无长度且读不到字节：空 body
                            return@withContext StreamProbe(code, 0, type, current)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) { /* 嗅探失败只看响应头 */ }
                    return@withContext StreamProbe(code, total, type, current)
                } finally {
                    try { conn.disconnect() } catch (_: Exception) { }
                }
            }
            null // 重定向过多
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isActive) throw CancellationException("请求已取消")
            null
        } finally {
            handle?.dispose()
        }
    }

    suspend fun postForm(
        url: String,
        form: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 20_000,
    ): Pair<String, Map<String, List<String>>> {
        NetPolicy.requireSecureForCredentials(url, headers)
        if (NetPolicy.isCleartextPublic(url)) {
            throw IOException("拒绝向明文 http 地址提交表单数据，请改用 https")
        }
        return cancellableIo({ URL(url).openConnection() as HttpURLConnection }) { conn ->
        conn.requestMethod = "POST"
        conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
        conn.doOutput = true
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        val body = form.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.use { BoundedIo.readTextCapped(it) } ?: ""
        text to conn.headerFields.filterKeys { it != null }
        }
    }

    suspend fun postJson(
        url: String,
        json: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 30_000,
    ): String {
        NetPolicy.requireSecureForCredentials(url, headers)
        if (NetPolicy.isCleartextPublic(url)) {
            throw IOException("拒绝向明文 http 地址提交数据，请改用 https")
        }
        return cancellableIo({ URL(url).openConnection() as HttpURLConnection }) { conn ->
            conn.requestMethod = "POST"
            conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Content-Type", "application/json")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            stream?.use { BoundedIo.readTextCapped(it) } ?: ""
        }
    }
}

fun String.toJsonObject(): JSONObject = JSONObject(this)
fun String.toJsonArray(): JSONArray = JSONArray(this)
