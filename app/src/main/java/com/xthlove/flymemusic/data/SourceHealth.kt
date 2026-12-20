package com.xthlove.flymemusic.data

import android.content.Context
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

/**
 * 音源健康自检：逐通道真实发一发轻量请求，报告状态/延迟/被拦原因。
 * 通道与 GdApi 回落链一致：本地 Go / 自有服务器 / Meting / GD / 官方。
 * 只做诊断请求，不改任何配置；重试即重新探测。
 */
object SourceHealth {

    enum class Status { OK, WARN, BLOCKED, ERROR, NOT_CONFIGURED }

    data class Probe(
        val channel: String,
        val status: Status,
        val latencyMs: Long,
        val detail: String,
    )

    val CHANNELS = listOf("本地 Go 服务", "自有音乐服务器", "Meting 备用", "GD 接口", "自有后端", "网易云官方", "QQ 音乐官方")

    /** 并行探测全部通道，结果顺序与 CHANNELS 一致。 */
    suspend fun probeAll(context: Context, store: Store): List<Probe> = coroutineScope {
        CHANNELS.map { name -> async { probeOne(context, store, name) } }
            .map { it.await() }
    }

    suspend fun probeOne(context: Context, store: Store, channel: String): Probe {
        val started = System.currentTimeMillis()
        fun done(status: Status, detail: String) =
            Probe(channel, status, System.currentTimeMillis() - started, detail)
        return try {
            when (channel) {
                "本地 Go 服务" -> {
                    if (!LocalGoServer.running) {
                        // 自检顺带尝试拉起，拉不起来如实报
                        LocalGoServer.ensureStarted(context)
                    }
                    if (LocalGoServer.running) {
                        val (code, _) = Http.getDiag(
                            "${LocalGoServer.baseUrl}/healthz", timeoutMs = 3_000)
                        if (code in 200..299) done(Status.OK, "运行中 · ${LocalGoServer.baseUrl}")
                        else done(Status.WARN, "进程在但健康检查 HTTP $code")
                    } else {
                        done(Status.ERROR, "未启动，酷狗/酷我/咪咕等音源暂不可用，点重试再拉起")
                    }
                }
                "自有音乐服务器" -> {
                    val base = store.goMusicBaseUrl.trim()
                    if (base.isBlank()) {
                        done(Status.NOT_CONFIGURED, "未配置远程地址，当前用本地 Go 服务")
                    } else {
                        val msg = GoMusicApi(store).testConnection(base, store.goMusicToken)
                        done(Status.OK, msg)
                    }
                }
                "Meting 备用" -> {
                    // 用一首已知网易云歌曲探直链跳转（不下载音频）
                    val (code, location) = Http.headLocation(
                        "https://api.qijieya.cn/meting/?server=netease&type=url&id=186016&br=320",
                        timeoutMs = 12_000,
                    )
                    when {
                        code in 300..399 && location.startsWith("http") ->
                            done(Status.OK, "直链跳转正常（HTTP $code）")
                        code in 200..299 -> done(Status.OK, "接口响应正常（HTTP $code）")
                        code == 403 || code == 429 ->
                            done(Status.BLOCKED, "被限流/拦截（HTTP $code），稍后再试")
                        code == -1 -> done(Status.ERROR, "连不上：$location")
                        else -> done(Status.WARN, "异常响应 HTTP $code")
                    }
                }
                "GD 接口" -> {
                    val base = store.gdApiBase.trim()
                        .ifBlank { "https://music-api.gdstudio.xyz/api.php" }
                    val sep = if (base.contains("?")) "&" else "?"
                    val url = base + sep +
                        "types=search&source=netease&name=${Http.enc("周杰伦")}&count=1&pages=1"
                    val (code, text) = Http.getDiag(url, headers = Http.GD_HEADERS)
                    when {
                        code == 403 || code == 429 || text.contains("Just a moment") ->
                            done(Status.BLOCKED, "被 Cloudflare 拦截（HTTP $code），关 VPN 或换节点；冷却期内播放走备用通道")
                        code == -1 -> done(Status.ERROR, "连不上：$text")
                        code in 200..299 -> {
                            val arr = try { JSONArray(text) } catch (e: Exception) { null }
                            when {
                                arr == null -> done(Status.WARN, "响应非 JSON，可能被风控页顶替")
                                arr.length() == 0 -> done(Status.WARN, "接口通但搜索返回空，可能限流中")
                                else -> done(Status.OK, "搜索正常 · $base")
                            }
                        }
                        else -> done(Status.WARN, "异常响应 HTTP $code")
                    }
                }
                "自有后端" -> {
                    // 自建后端（Altare 新加坡）：搜索/歌词/封面备用通道，
                    // 健康检查 ok:true 即通；播放直链不走它（海外出口为空）。
                    val (code, text) = Http.getDiag(
                        "https://xth-altare.go.altare.global/health", timeoutMs = 8_000)
                    val ok = try { JSONObject(text).optBoolean("ok") } catch (e: Exception) { false }
                    when {
                        code == -1 -> done(Status.ERROR, "连不上：$text")
                        code in 200..299 && ok -> done(Status.OK, "搜索/歌词/封面备用正常 · xth-altare.go.altare.global")
                        else -> done(Status.WARN, "异常响应 HTTP $code")
                    }
                }
                "网易云官方" -> {
                    val (code, text) = Http.getDiag(
                        "https://music.163.com/api/search/hot?type=1111",
                        headers = mapOf(
                            "Referer" to "https://music.163.com",
                            "Cookie" to "os=pc; appver=2.9.7; mode=31",
                        ),
                    )
                    val apiCode = try { JSONObject(text).optInt("code", -1) } catch (e: Exception) { -1 }
                    when {
                        code == -1 -> done(Status.ERROR, "连不上：$text")
                        apiCode == 200 -> done(Status.OK, "热搜/搜索/歌单接口正常")
                        apiCode in listOf(-460, 460, -462, 462, 512) ->
                            done(Status.BLOCKED, "被风控拦截（code=$apiCode），稍等片刻或换网络")
                        else -> done(Status.WARN, "异常响应 HTTP $code code=$apiCode")
                    }
                }
                "QQ 音乐官方" -> {
                    val (code, text) = Http.getDiag(
                        "https://c.y.qq.com/splcloud/fcgi-bin/gethotkey.fcg?format=json",
                        headers = mapOf("Referer" to "https://y.qq.com/"),
                    )
                    val apiCode = try {
                        JSONObject(text.trimStart('\uFEFF')).optInt("code", -1)
                    } catch (e: Exception) { -1 }
                    when {
                        code == -1 -> done(Status.ERROR, "连不上：$text")
                        apiCode == 0 -> done(Status.OK, "热搜/搜索/歌单接口正常")
                        code == 403 || code == 429 ->
                            done(Status.BLOCKED, "被限流/拦截（HTTP $code）")
                        else -> done(Status.WARN, "异常响应 HTTP $code code=$apiCode")
                    }
                }
                else -> done(Status.ERROR, "未知通道")
            }
        } catch (e: Exception) {
            val msg = e.message ?: "未知错误"
            val blocked = msg.contains("403") || msg.contains("429") ||
                msg.contains("拦截") || msg.contains("风控")
            done(if (blocked) Status.BLOCKED else Status.ERROR, msg)
        }
    }
}
