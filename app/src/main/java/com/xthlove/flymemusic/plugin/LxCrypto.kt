package com.xthlove.flymemusic.plugin

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * lx.utils 宿主实现（纯 JVM，可单测）：脚本经桥同步调用，
 * 只做计算、不碰文件/账号/密钥。入参/出参 JSON，字节走 base64。
 * 支持：crypto.md5 / aesEncrypt / rsaEncrypt / randomBytes，
 * buffer.from / bufToString，zlib.inflate / deflate。
 */
object LxCrypto {
    private const val MAX_BYTES = 1024 * 1024
    private val random = SecureRandom()

    /** 桥入口：返回 {ok:true,value} 或 {ok:false,error} 的 JSON 字符串。 */
    fun callSync(payloadJson: String): String {
        return try {
            val p = JSONObject(payloadJson)
            val value: Any = when (p.optString("op")) {
                "md5" -> md5(p.optString("data"))
                "aesEncrypt" -> b64(
                    aesEncrypt(
                        unb64(p.optString("dataB64")), p.optString("mode"),
                        unb64(p.optString("keyB64")), unb64(p.optString("ivB64")),
                    ),
                )
                "rsaEncrypt" -> b64(rsaEncrypt(unb64(p.optString("dataB64")), p.optString("key")))
                "randomBytes" -> b64(randomBytes(p.optInt("size", 16)))
                "bufferFrom" -> b64(bufferFrom(p.optString("data"), p.optString("encoding", "utf8")))
                "bufToString" -> bufToString(unb64(p.optString("dataB64")), p.optString("encoding", "utf8"))
                "zlibInflate" -> b64(zlibInflate(unb64(p.optString("dataB64"))))
                "zlibDeflate" -> b64(zlibDeflate(unb64(p.optString("dataB64"))))
                else -> throw IllegalArgumentException("未知 utils 操作")
            }
            JSONObject().put("ok", true).put("value", value).toString()
        } catch (e: Exception) {
            JSONObject().put("ok", false)
                .put("error", e.message ?: "utils 调用失败").toString()
        }
    }

    fun md5(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * AES 加密。mode 接受 LX 写法：aes-128-ecb / aes-192-cbc / aes-256-cbc，
     * 也接受裸 ecb/cbc（位数由 key 长度决定）。填充 PKCS5（等价 PKCS7）。
     */
    fun aesEncrypt(data: ByteArray, mode: String, key: ByteArray, iv: ByteArray): ByteArray {
        checkSize(data)
        require(key.size in listOf(16, 24, 32)) { "AES key 长度须为 16/24/32 字节" }
        val m = mode.lowercase()
        val cipher = when {
            m.contains("ecb") -> Cipher.getInstance("AES/ECB/PKCS5Padding")
            m.contains("cbc") -> Cipher.getInstance("AES/CBC/PKCS5Padding")
            else -> throw IllegalArgumentException("不支持的 AES 模式：$mode")
        }
        val keySpec = SecretKeySpec(key, "AES")
        if (m.contains("cbc")) {
            require(iv.size == 16) { "AES-CBC 的 iv 须为 16 字节" }
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, IvParameterSpec(iv))
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, keySpec)
        }
        return cipher.doFinal(data)
    }

    /**
     * RSA 公钥加密（PKCS#1 v1.5，与 LX 桌面端一致）。
     * key 接受 PEM（-----BEGIN PUBLIC KEY-----）或裸 base64 的 X.509 DER；
     * PKCS#1 裸公钥不支持。数据超长时按 keySize-11 分块拼接。
     */
    fun rsaEncrypt(data: ByteArray, keyText: String): ByteArray {
        checkSize(data)
        val der = Base64.getMimeDecoder().decode(
            keyText.replace(Regex("""-----BEGIN [^-]+-----"""), "")
                .replace(Regex("""-----END [^-]+-----"""), "")
                .replace(Regex("""\s"""), ""),
        )
        val publicKey = KeyFactory.getInstance("RSA")
            .generatePublic(X509EncodedKeySpec(der))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        // 从编码长度估算模数位数：DER 末尾即模数字节串，块长取 128/256/384/512
        val blockOut = listOf(512, 384, 256, 128).firstOrNull { der.size > it } ?: 128
        val chunk = blockOut - 11
        val out = ByteArrayOutputStream()
        var offset = 0
        do {
            val len = minOf(chunk, data.size - offset)
            out.write(cipher.doFinal(data, offset, len))
            offset += len
        } while (offset < data.size)
        return out.toByteArray()
    }

    fun randomBytes(size: Int): ByteArray =
        ByteArray(size.coerceIn(0, 4096)).also { random.nextBytes(it) }

    fun bufferFrom(data: String, encoding: String): ByteArray = when (encoding.lowercase()) {
        "utf8", "utf-8", "" -> data.toByteArray(Charsets.UTF_8)
        "hex" -> {
            val clean = data.replace(Regex("""\s"""), "")
            require(clean.length % 2 == 0) { "hex 字符串长度须为偶数" }
            ByteArray(clean.length / 2) {
                clean.substring(it * 2, it * 2 + 2).toInt(16).toByte()
            }
        }
        "base64" -> Base64.getMimeDecoder().decode(data)
        "binary", "latin1" -> ByteArray(data.length) { (data[it].code and 0xFF).toByte() }
        else -> throw IllegalArgumentException("不支持的编码：$encoding")
    }.also { checkSize(it) }

    fun bufToString(data: ByteArray, encoding: String): String = when (encoding.lowercase()) {
        "utf8", "utf-8", "" -> String(data, Charsets.UTF_8)
        "hex" -> data.joinToString("") { "%02x".format(it) }
        "base64" -> Base64.getEncoder().encodeToString(data)
        "binary", "latin1" -> buildString(data.size) {
            data.forEach { append((it.toInt() and 0xFF).toChar()) }
        }
        else -> throw IllegalArgumentException("不支持的编码：$encoding")
    }

    /** zlib 解压：先标准 zlib 头，失败再试裸 deflate（部分服务返回 raw）。 */
    fun zlibInflate(data: ByteArray): ByteArray {
        checkSize(data)
        return try {
            inflateWith(data, nowrap = false)
        } catch (_: Exception) {
            inflateWith(data, nowrap = true)
        }
    }

    private fun inflateWith(data: ByteArray, nowrap: Boolean): ByteArray {
        val inflater = Inflater(nowrap)
        inflater.setInput(data)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        try {
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES * 4) throw IllegalArgumentException("解压结果过大")
                }
            }
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }

    fun zlibDeflate(data: ByteArray): ByteArray {
        checkSize(data)
        val deflater = Deflater()
        deflater.setInput(data)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        try {
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
        } finally {
            deflater.end()
        }
        return out.toByteArray()
    }

    private fun checkSize(data: ByteArray) {
        require(data.size <= MAX_BYTES) { "数据过大（上限 1MB）" }
    }

    private fun b64(data: ByteArray): String = Base64.getEncoder().encodeToString(data)

    private fun unb64(text: String): ByteArray =
        if (text.isBlank()) ByteArray(0) else Base64.getMimeDecoder().decode(text)
}
