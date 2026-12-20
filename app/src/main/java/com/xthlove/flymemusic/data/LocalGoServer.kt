package com.xthlove.flymemusic.data

import android.content.Context
import com.xthlove.flymemusic.mobile.Mobile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 内嵌 go-music-api 本地服务（gomobile AAR，app/libs/gomusic.aar）。
 *
 * 安全收敛：AAR 绑定接口（Mobile.start/stop/port/isRunning）没有
 * 鉴权参数，Kotlin 层无法给它加令牌；服务只绑 127.0.0.1 随机
 * 端口，但同机其他 App 在运行期间理论上可探测回环端口调用它。
 * 因此不再 App 启动常驻：真正需要本地音源时按需拉起，闲置
 * [IDLE_STOP_MS] 无请求自动停机，把暴露窗口压到实际使用时段。
 * 真鉴权需重编 AAR（mobile 封装层加随机令牌校验请求头），
 * 见 docs/AGPL_CORRESPONDING_SOURCE.md 的残留说明。
 * cookies.json 放私有目录；设置页填了远程服务器时优先远程。
 */
object LocalGoServer {
    @Volatile var baseUrl: String = ""
        private set
    /** 最近一次启动失败原因（给用户看，不再笼统报启动中）。 */
    @Volatile var lastError: String = ""
        private set
    @Volatile private var starting = false
    @Volatile private var appContext: Context? = null
    @Volatile private var lastUsedAtMs: Long = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var idleWatcherStarted = false

    private const val IDLE_STOP_MS = 10 * 60 * 1000L

    val running: Boolean get() = baseUrl.isNotBlank() && Mobile.isRunning()

    /** 只登记 Context 供按需启动用，不拉起服务。 */
    fun registerContext(context: Context) {
        appContext = context.applicationContext
    }

    /** 本地音源被实际调用时续命（闲置停机计时重置）。 */
    fun touch() {
        lastUsedAtMs = System.currentTimeMillis()
    }

    /** 幂等启动 + 健康检查；失败静默（回落链还有 Meting/GD/官方）。 */
    suspend fun ensureStarted(context: Context? = null) {
        touch()
        if (running) return
        // 已有启动在途时等它完成，不要立刻返回让调用方误判未启用
        var waited = 0
        while (starting && waited < 15_000) {
            delay(150)
            waited += 150
            if (running) return
        }
        if (running || starting) return
        val ctx = context?.applicationContext ?: appContext ?: return
        starting = true
        try {
            val dataDir = File(ctx.filesDir, "gomusic").apply { mkdirs() }
            val port = withContext(Dispatchers.IO) {
                Mobile.start(0, dataDir.absolutePath)
            }
            // AAR 报告的实际端口须与 start 返回一致，不一致按失败处理
            if (port <= 0 || Mobile.port() != port) {
                runCatching { Mobile.stop() }
                baseUrl = ""
                lastError = "本地服务端口异常（port=$port）"
                return
            }
            val base = "http://127.0.0.1:$port"
            // 健康检查：等服务真正能响应再对外宣称可用
            repeat(20) {
                val (code, _) = Http.getDiag("$base/healthz", timeoutMs = 2_000)
                if (code in 200..299) {
                    baseUrl = base
                    lastError = ""
                    touch()
                    startIdleWatcher()
                    return
                }
                delay(150)
            }
            runCatching { Mobile.stop() }
            baseUrl = ""
            lastError = "本地服务健康检查未通过"
        } catch (e: Exception) {
            baseUrl = ""
            lastError = e.message ?: e.javaClass.simpleName
        } finally {
            starting = false
        }
    }

    /** 闲置停机：10 分钟无本地音源请求就关服务，缩小暴露窗口。 */
    private fun startIdleWatcher() {
        if (idleWatcherStarted) return
        idleWatcherStarted = true
        scope.launch {
            while (true) {
                delay(60_000)
                if (baseUrl.isNotBlank() &&
                    System.currentTimeMillis() - lastUsedAtMs > IDLE_STOP_MS
                ) {
                    runCatching { Mobile.stop() }
                    baseUrl = ""
                }
            }
        }
    }
}
