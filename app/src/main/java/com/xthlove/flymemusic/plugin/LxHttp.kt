package com.xthlove.flymemusic.plugin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

/**
 * lx.request 的宿主执行层：脚本联网的唯一通道。
 *
 * 约束（权限隔离的一部分）：
 * - 只允许 http/https；拒绝回环/内网/链路本地地址（防脚本探测局域网与
 *   本机服务，如内嵌 Go 服务 127.0.0.1）与 .local/.lan 域名；
 * - 超时钳制 1–30s（默认 15s），响应体上限 4MB；
 * - 请求头清洗（去 Host/Content-Length/Connection 等逐跳头与 CRLF 注入）；
 * - 实际访问域名经 [onHost] 回报记录，详情页可查。
 * 并发与频率限流在引擎层按脚本执行（见 LxEngine）。
 */
object LxHttp {
    const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
    const val MAX_REQUEST_BODY_BYTES = 1024 * 1024
    private const val MAX_HEADERS = 64
    private const val MAX_HEADER_VALUE_CHARS = 8 * 1024
    private const val MAX_HEADERS_TOTAL_CHARS = 32 * 1024
    // 脚本未给 timeout 时的兜底：聚合脚本单后端多为 5–8s，
    // 兜底 15s 会把整个 musicUrl 动作拖过宿主超时。
    const val DEFAULT_TIMEOUT_MS = 10_000

    class LxHttpException(message: String) : Exception(message)

    /** 校验 URL 并返回 host；不合规抛 LxHttpException（人话原因回脚本）。 */
    fun validateUrl(url: String): String {
        val uri = try {
            URI(url.trim())
        } catch (_: Exception) {
            throw LxHttpException("URL 无法解析")
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            throw LxHttpException("只允许 http/https 请求")
        }
        // userinfo 会让「看起来是 A 域名、实际连 B」成为可能，一律拒绝
        if (uri.userInfo != null) {
            throw LxHttpException("URL 不允许带用户名密码")
        }
        val host = uri.host?.lowercase()?.trimEnd('.')
            ?: throw LxHttpException("URL 缺少域名")
        if (host.contains('%')) {
            throw LxHttpException("URL 域名不合法")
        }
        if (isPrivateHost(host)) {
            throw LxHttpException("禁止访问本机/内网地址：$host")
        }
        return host
    }

    /**
     * DNS rebinding 防护：域名解析出的每一个地址都必须是公网，
     * 只要有一个落回环/内网/保留段就整请求拒绝（攻击者域名
     * 同时返回公网+内网地址时，连接层可能挑中内网那个）。
     * 每一跳重定向都重新校验。残留：校验解析与 HttpURLConnection
     * 实际连接是两次解析，理论上仍有 TOCTOU 窗口；真 pinning
     * 需自写 socket/TLS，风险与收益不成比例，见隐私政策说明。
     */
    suspend fun validateResolvedHost(host: String) {
        if (parseIpLiteral(host) != null) return // 字面量已在 validateUrl 判过
        val addresses = try {
            withContext(Dispatchers.IO) {
                java.net.InetAddress.getAllByName(host)
            }
        } catch (e: Exception) {
            throw LxHttpException("域名解析失败：$host")
        }
        if (addresses.isEmpty() ||
            addresses.any { isPrivateAddress(it.address) }
        ) {
            throw LxHttpException("禁止访问本机/内网地址：$host")
        }
    }

    /**
     * 回环/内网/保留地址判定（纯逻辑，可单测）。覆盖数字 IP
     * 变体（2130706433、0x7f000001、0177.0.0.1、127.1）、
     * IPv4-mapped IPv6（::ffff:127.0.0.1）、组播与保留段；
     * 形似 IP 却解析不了的一律按内网拒绝（fail-closed）。
     */
    fun isPrivateHost(host: String): Boolean {
        val h = host.trim().trim('[', ']').trimEnd('.').lowercase()
        if (h == "localhost" || h.endsWith(".localhost") ||
            h.endsWith(".local") || h.endsWith(".lan") ||
            h.endsWith(".internal") || h.endsWith(".home.arpa")
        ) return true
        parseIpLiteral(h)?.let { return isPrivateAddress(it) }
        // 形似数字 IP（纯数字/点/十六进制）但解析失败：不放行
        if (h.isNotEmpty() && h.all { it.isDigit() || it == '.' } ||
            h.startsWith("0x")
        ) return true
        return false
    }

    /** 私网/保留地址判定：4 字节 IPv4 或 16 字节 IPv6。 */
    fun isPrivateAddress(bytes: ByteArray): Boolean {
        if (bytes.size == 4) {
            val a = bytes[0].toInt() and 0xFF
            val b = bytes[1].toInt() and 0xFF
            val c = bytes[2].toInt() and 0xFF
            return a == 0 || a == 10 || a == 127 ||
                (a == 100 && b in 64..127) || // CGNAT
                (a == 169 && b == 254) || // 链路本地
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 0 && c == 0) || // 192.0.0.0/24
                (a == 192 && b == 0 && c == 2) || // TEST-NET-1
                (a == 192 && b == 88 && c == 99) || // 6to4 中继（已弃用）
                (a == 192 && b == 168) ||
                (a == 198 && b in 18..19) || // 基准测试段
                (a == 198 && b == 51 && c == 100) || // TEST-NET-2
                (a == 203 && b == 0 && c == 113) || // TEST-NET-3
                a >= 224 // 组播 + 保留 + 广播
        }
        if (bytes.size == 16) {
            val head = bytes.copyOfRange(0, 12)
            // IPv4-mapped ::ffff:a.b.c.d 与 NAT64 64:ff9b::a.b.c.d
            // 都按内嵌 IPv4 判定
            if (head.all { it == 0.toByte() } ||
                (head.copyOfRange(0, 10).all { it == 0.toByte() } &&
                    head[10] == 0xFF.toByte() && head[11] == 0xFF.toByte())
            ) {
                return isPrivateAddress(bytes.copyOfRange(12, 16))
            }
            if (bytes[0] == 0x00.toByte() && bytes[1] == 0x64.toByte() &&
                bytes[2] == 0xFF.toByte() && bytes[3] == 0x9B.toByte() &&
                bytes.copyOfRange(4, 12).all { it == 0.toByte() }
            ) {
                return isPrivateAddress(bytes.copyOfRange(12, 16))
            }
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF) return true // 组播
            if ((b0 and 0xFE) == 0xFC) return true // ULA fc00::/7
            if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true // fe80::/10
            if (b0 == 0x20 && b1 == 0x01 &&
                bytes[2] == 0x0D.toByte() && bytes[3] == 0xB8.toByte()
            ) return true // 文档段 2001:db8::/32
            if (b0 == 0x20 && b1 == 0x01 &&
                bytes[2] == 0.toByte() && bytes[3] == 0.toByte()
            ) return true // Teredo 2001::/32（内嵌 IPv4）
            return false
        }
        return true
    }

    /**
     * 解析 IP 字面量为字节数组；非字面量（域名）返回 null。
     * IPv4 按 inet_aton 语义：单数字（十/十六/八进制）、
     * 127.1、127.0.1 等短写都认，避免绕过。
     */
    fun parseIpLiteral(host: String): ByteArray? {
        val h = host.trim().trim('[', ']').trimEnd('.').lowercase()
        if (h.contains(':')) {
            // IPv6：交给 InetAddress 解析字面量（不触发 DNS）
            return try {
                val addr = java.net.InetAddress.getByName(h)
                addr.address.takeIf { it.size == 16 || it.size == 4 }
            } catch (e: Exception) {
                // 形似 IPv6 却解析不了：返回全零让上层按私网拒绝
                ByteArray(16)
            }
        }
        val parts = h.split('.')
        if (parts.size > 4) return null
        val values = mutableListOf<Long>()
        for (part in parts) {
            val v = parseAtonPart(part) ?: return null
            values.add(v)
        }
        // inet_aton：最后一段吃掉剩余字节
        val n = values.size
        for (i in 0 until n - 1) {
            if (values[i] > 255) return null
        }
        val lastMax = when (n) {
            1 -> 0xFFFFFFFFL
            2 -> 0xFFFFFFL
            3 -> 0xFFFFL
            else -> 0xFFL
        }
        if (values.last() > lastMax) return null
        val bytes = ByteArray(4)
        for (i in 0 until n - 1) bytes[i] = values[i].toByte()
        var last = values.last()
        for (i in 3 downTo n - 1) {
            bytes[i] = (last and 0xFF).toByte()
            last = last shr 8
        }
        return bytes
    }

    private fun parseAtonPart(part: String): Long? {
        if (part.isEmpty()) return null
        return try {
            when {
                part.startsWith("0x") ->
                    part.substring(2).takeIf { it.isNotEmpty() }
                        ?.toLongOrNull(16)
                part.length > 1 && part.startsWith("0") &&
                    part.all { it.isDigit() } ->
                    part.toLongOrNull(8)
                part.all { it.isDigit() } -> part.toLongOrNull(10)
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 执行一次 lx.request。options 为前置脚本规整后的 JSON：
     * {method, headers, body(String|{__lxB64}|null), form, formData, timeout}
     * 返回 resp JSON：{statusCode, statusMessage, headers, body, bodyIsJson}。
     */
    suspend fun execute(
        url: String,
        options: JSONObject,
        onHost: (String) -> Unit = {},
    ): JSONObject = executeInternal(url, options, onHost, depth = 0)

    private suspend fun executeInternal(
        url: String,
        options: JSONObject,
        onHost: (String) -> Unit,
        depth: Int,
    ): JSONObject {
        val host = validateUrl(url)
        validateResolvedHost(host)
        onHost(host)
        val method = options.optString("method", "GET").uppercase()
            .takeIf { it in listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD") }
            ?: throw LxHttpException("不支持的请求方法")
        val timeoutMs = options.optInt("timeout", DEFAULT_TIMEOUT_MS)
            .takeIf { it > 0 }?.coerceIn(1_000, 30_000) ?: DEFAULT_TIMEOUT_MS
        val headers = sanitizeHeaders(options.optJSONObject("headers"))
        val (bodyBytes, contentType) = buildBody(options)

        return try {
            withContext(Dispatchers.IO) {
            val conn = URL(url.trim()).openConnection() as HttpURLConnection
            val handle = currentCoroutineContext()[kotlinx.coroutines.Job]
                ?.invokeOnCompletion { cause ->
                    if (cause is CancellationException) {
                        try { conn.disconnect() } catch (_: Exception) { }
                    }
                }
            try {
                conn.requestMethod = method
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                // 手动跟随重定向：每一跳都过域名校验，防 302 跳内网绕过
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", UA)
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                if (bodyBytes != null && method != "GET" && method != "HEAD") {
                    conn.doOutput = true
                    if (contentType != null &&
                        headers.keys.none { it.equals("Content-Type", true) }
                    ) {
                        conn.setRequestProperty("Content-Type", contentType)
                    }
                    conn.outputStream.use { it.write(bodyBytes) }
                }
                val code = conn.responseCode
                // 脚本显式 followRedirects=false 时不跟随：3xx 原样回脚本，
                // 它靠 Location 头取直链；默认跟随（逐跳过域名校验）。
                val followRedirects =
                    options.opt("followRedirects") != false
                if (followRedirects && code in listOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")
                    if (!location.isNullOrBlank()) {
                        if (depth >= 5) throw LxHttpException("重定向次数过多")
                        throw RedirectSignal(
                            URL(URL(url.trim()), location).toString(), code,
                        )
                    }
                }
                val rawStream =
                    if (code in 200..299 || code in 300..399) {
                        try { conn.inputStream } catch (_: Exception) { conn.errorStream }
                    } else {
                        conn.errorStream
                    }
                // 脚本自带 Accept-Encoding: gzip 时 HttpURLConnection
                // 不再透明解压，须按 Content-Encoding 手动解，否则
                // JSON body 是一堆乱码、脚本解析恒失败。
                val encoding = (conn.contentEncoding ?: "").lowercase()
                val stream = rawStream?.let { s ->
                    try {
                        when {
                            encoding.contains("gzip") -> GZIPInputStream(s)
                            encoding.contains("deflate") -> InflaterInputStream(s)
                            else -> s
                        }
                    } catch (_: Exception) { s }
                }
                val (bytes, truncated) =
                    stream?.let { readCapped(it) } ?: (ByteArray(0) to false)
                val respContentType = conn.contentType ?: ""
                val charset = Regex("""charset=([\w\-]+)""", RegexOption.IGNORE_CASE)
                    .find(respContentType)?.groupValues?.get(1) ?: "UTF-8"
                val text = try {
                    String(bytes, charset(charset))
                } catch (_: Exception) {
                    String(bytes, Charsets.UTF_8)
                }
                val respHeaders = JSONObject()
                conn.headerFields.forEach { (k, v) ->
                    if (k != null && v.isNotEmpty()) {
                        respHeaders.put(k.lowercase(), v.joinToString(", "))
                    }
                }
                val trimmed = text.trimStart()
                JSONObject().apply {
                    put("statusCode", code)
                    put("statusMessage", conn.responseMessage ?: "")
                    put("headers", respHeaders)
                    put("body", text)
                    if (truncated) put("bodyTruncated", true)
                    put(
                        "bodyIsJson",
                        respContentType.contains("json", true) ||
                            trimmed.startsWith("{") || trimmed.startsWith("["),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RedirectSignal) {
                throw e
            } catch (e: LxHttpException) {
                throw e
            } catch (e: Exception) {
                if (!isActive) throw CancellationException("请求已取消")
                throw LxHttpException(e.message ?: "网络请求失败")
            } finally {
                handle?.dispose()
                try { conn.disconnect() } catch (_: Exception) { }
            }
            }
        } catch (r: RedirectSignal) {
            // 303（及 301/302 的 POST）转 GET 且丢 body；307/308 保持原样
            val nextOptions = JSONObject(options.toString())
            if (r.code == 303 || ((r.code == 301 || r.code == 302) && method == "POST")) {
                nextOptions.put("method", "GET")
                nextOptions.remove("body"); nextOptions.remove("form")
                nextOptions.remove("formData")
            }
            executeInternal(r.location, nextOptions, onHost, depth + 1)
        }
    }

    private class RedirectSignal(val location: String, val code: Int) : Exception()

    /** URL 导入脚本下载：同域名校验，上限 2MB，只接受文本。 */
    suspend fun downloadScript(url: String): String {
        validateUrl(url)
        val resp = execute(
            url,
            JSONObject().put("method", "GET").put("timeout", 20_000),
        )
        val code = resp.optInt("statusCode")
        if (code !in 200..299) throw LxHttpException("下载失败：HTTP $code")
        if (resp.optBoolean("bodyTruncated")) {
            throw LxHttpException("脚本超过 2MB 上限")
        }
        val body = resp.optString("body")
        if (body.toByteArray(Charsets.UTF_8).size > LxProtocol.MAX_SCRIPT_BYTES) {
            throw LxHttpException("脚本超过 2MB 上限")
        }
        if (body.isBlank()) throw LxHttpException("下载到的脚本为空")
        return body
    }

    /**
     * 读响应体，上限 4MB。超限截断而非抛错：聚合脚本常用
     * Range 请求探测直链可用性（看 statusCode 200/206 与 headers），
     * 服务端忽略 Range 时返回整首音频（常 >4MB），旧逻辑直接抛
     * 「响应过大」把可用后端判死。截断后 body 不完整，靠 body
     * 解析的脚本本来也用不了这么大的响应，行为不劣化。
     */
    private fun readCapped(stream: java.io.InputStream): Pair<ByteArray, Boolean> {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var truncated = false
        stream.use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > MAX_RESPONSE_BYTES) {
                    out.write(buf, 0, MAX_RESPONSE_BYTES - out.size())
                    truncated = true
                    break
                }
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray() to truncated
    }

    private fun sanitizeHeaders(raw: JSONObject?): Map<String, String> {
        if (raw == null) return emptyMap()
        val blocked = setOf(
            "host", "content-length", "connection", "transfer-encoding",
            "proxy-authorization", "proxy-connection",
            // 交给 HttpURLConnection 透明 gzip：脚本写 br/gzip 时
            // 宿主解不了 brotli、body 会变乱码；去掉后系统自动协商解压。
            "accept-encoding",
        )
        val out = linkedMapOf<String, String>()
        var totalChars = 0
        raw.keys().forEach { k ->
            if (out.size >= MAX_HEADERS) return@forEach
            val key = k.trim()
            val value = raw.optString(k).replace("\r", "").replace("\n", "")
            if (key.isNotEmpty() && key.length <= 128 &&
                value.length <= MAX_HEADER_VALUE_CHARS &&
                key.lowercase() !in blocked &&
                !key.contains("\r") && !key.contains("\n") && !key.contains(":")
            ) {
                totalChars += key.length + value.length
                if (totalChars <= MAX_HEADERS_TOTAL_CHARS) {
                    out[key] = value
                }
            }
        }
        return out
    }

    private fun buildBody(options: JSONObject): Pair<ByteArray?, String?> {
        val (bytes, type) = buildBodyInternal(options)
        if (bytes != null && bytes.size > MAX_REQUEST_BODY_BYTES) {
            throw LxHttpException("请求体超过 1MB 上限")
        }
        return bytes to type
    }

    /** body / form / formData 三选一，返回 (字节, 默认 Content-Type)。 */
    private fun buildBodyInternal(
        options: JSONObject,
    ): Pair<ByteArray?, String?> {
        val form = options.optJSONObject("form")
        if (form != null) {
            val encoded = form.keys().asSequence().joinToString("&") { k ->
                "${URLEncoder.encode(k, "UTF-8")}=" +
                    URLEncoder.encode(form.optString(k), "UTF-8")
            }
            return encoded.toByteArray(Charsets.UTF_8) to
                "application/x-www-form-urlencoded"
        }
        val formData = options.optJSONObject("formData")
        if (formData != null) {
            // 仅字符串字段；文件字段（对象值）明确不支持
            val boundary = "----FlymeLxBoundary" + System.nanoTime()
            val sb = StringBuilder()
            formData.keys().forEach { k ->
                val v = formData.opt(k)
                if (v !is String && v !is Number && v !is Boolean) {
                    throw LxHttpException("formData 只支持字符串字段（文件字段不支持）")
                }
                sb.append("--").append(boundary).append("\r\n")
                    .append("Content-Disposition: form-data; name=\"")
                    .append(k.replace("\"", "")).append("\"\r\n\r\n")
                    .append(v.toString()).append("\r\n")
            }
            sb.append("--").append(boundary).append("--\r\n")
            return sb.toString().toByteArray(Charsets.UTF_8) to
                "multipart/form-data; boundary=$boundary"
        }
        return when (val body = options.opt("body")) {
            null, JSONObject.NULL -> null to null
            is String -> body.toByteArray(Charsets.UTF_8) to null
            is JSONObject -> {
                val b64 = body.optString("__lxB64")
                if (b64.isNotBlank()) {
                    Base64.getMimeDecoder().decode(b64) to "application/octet-stream"
                } else {
                    body.toString().toByteArray(Charsets.UTF_8) to "application/json"
                }
            }
            else -> body.toString().toByteArray(Charsets.UTF_8) to null
        }
    }

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Mobile Safari/537.36 FlymeMusic-LxSource"
}
