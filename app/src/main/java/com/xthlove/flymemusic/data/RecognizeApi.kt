package com.xthlove.flymemusic.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 听歌识曲识别接口（AudD）。
 *
 * 现实限制（2026-12-16 核实）：网易云/QQ/Shazam 都没有公开免 Key 的
 * 识别 API；开源方案（audfprint 等）需要自建指纹库，无法识别任意歌曲。
 * AudD 是可用的第三方识别服务，但必须有 api_token（官网可申请试用），
 * 无 token 时本类直接抛错说明，绝不假装识别成功。录音本身在本地完成，
 * 只有用户点「识别」且填了 token 时才把录音上传到 AudD。
 */
object RecognizeApi {

    data class Result(
        val title: String,
        val artist: String,
        val album: String,
        val releaseDate: String,
    )

    /** 上传 WAV 录音识别；识别不到返回 null，接口/网络错误抛错写明原因。 */
    suspend fun recognize(wavFile: File, apiToken: String): Result? =
        withContext(Dispatchers.IO) {
            if (apiToken.isBlank()) {
                throw IllegalStateException("还没有填 AudD token，无法识别")
            }
            val boundary = "----FlymeMusic${System.currentTimeMillis()}"
            val conn = URL("https://api.audd.io/").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.setRequestProperty("User-Agent", Http.UA)
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            try {
                conn.outputStream.use { out ->
                    fun field(name: String, value: String) {
                        out.write("--$boundary\r\n".toByteArray())
                        out.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray())
                        out.write("$value\r\n".toByteArray())
                    }
                    field("api_token", apiToken)
                    field("return", "apple_music,spotify")
                    out.write("--$boundary\r\n".toByteArray())
                    out.write(
                        ("Content-Disposition: form-data; name=\"file\"; " +
                            "filename=\"recording.wav\"\r\n").toByteArray()
                    )
                    out.write("Content-Type: audio/wav\r\n\r\n".toByteArray())
                    wavFile.inputStream().use { it.copyTo(out) }
                    out.write("\r\n--$boundary--\r\n".toByteArray())
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.use { BoundedIo.readTextCapped(it, 1024 * 1024) } ?: ""
                val obj = try {
                    JSONObject(text)
                } catch (e: Exception) {
                    throw IllegalStateException("识别服务返回异常（HTTP $code）")
                }
                if (obj.optString("status") != "success") {
                    val err = obj.optJSONObject("error")
                    throw IllegalStateException(
                        "识别失败：${err?.optString("error_message")?.ifBlank { null } ?: "HTTP $code"}"
                    )
                }
                val r = obj.optJSONObject("result") ?: return@withContext null
                val title = r.optString("title")
                if (title.isBlank()) return@withContext null
                Result(
                    title = title,
                    artist = r.optString("artist"),
                    album = r.optString("album"),
                    releaseDate = r.optString("release_date"),
                )
            } finally {
                conn.disconnect()
            }
        }
}
