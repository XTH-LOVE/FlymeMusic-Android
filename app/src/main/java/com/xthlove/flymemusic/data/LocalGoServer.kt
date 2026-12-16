package com.xthlove.flymemusic.data

import android.content.Context
import com.xthlove.flymemusic.mobile.Mobile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 内嵌 go-music-api 本地服务（gomobile AAR，app/libs/gomusic.aar）。
 * App 启动时在 127.0.0.1 随机端口拉起，cookies.json 放私有目录，
 * 不对外暴露；出口 IP 即手机自身（国内 IP 对国内平台更友好）。
 * 设置页填了远程服务器地址时优先远程，留空用本地。
 */
object LocalGoServer {
    @Volatile var baseUrl: String = ""
        private set
    @Volatile private var starting = false

    val running: Boolean get() = baseUrl.isNotBlank() && Mobile.isRunning()

    /** 幂等启动 + 健康检查；失败静默（回落链还有 Meting/GD/官方）。 */
    suspend fun ensureStarted(context: Context) {
        if (running || starting) return
        starting = true
        try {
            val dataDir = File(context.filesDir, "gomusic").apply { mkdirs() }
            val port = withContext(Dispatchers.IO) {
                Mobile.start(0, dataDir.absolutePath)
            }
            val base = "http://127.0.0.1:$port"
            // 健康检查：等服务真正能响应再对外宣称可用
            repeat(20) {
                val (code, _) = Http.getDiag("$base/healthz", timeoutMs = 2_000)
                if (code in 200..299) {
                    baseUrl = base
                    return
                }
                delay(150)
            }
        } catch (_: Exception) {
            baseUrl = ""
        } finally {
            starting = false
        }
    }
}
