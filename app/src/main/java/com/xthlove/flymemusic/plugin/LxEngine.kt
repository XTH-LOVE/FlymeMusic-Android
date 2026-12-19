package com.xthlove.flymemusic.plugin

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream

/**
 * LX 脚本沙箱引擎：系统 WebView（Chromium V8）隔离执行。
 *
 * 为什么不用 QuickJS：工程与本地 Maven 缓存均无 QuickJS/Rhino 依赖，
 * 离线无法引入；WebView 是系统自带完整 JS 引擎（async/await/Promise/
 * 现代语法全支持，兼容面优于 Rhino 子集），零 APK 体积增量。
 * MeloX 的 LX QuickJS 沙箱经验只在宣传材料中出现，本机无其源码可参考，
 * 协议实现按 LX 公开格式自研（见 docs/LX_SOURCES.md）。
 *
 * 隔离措施：
 * - 每脚本一个独立隐藏 WebView，about:blank 空页面，无 DOM 内容；
 * - 关闭文件/内容访问、DOM 存储、数据库、混合内容、缓存；
 * - shouldInterceptRequest 拦截一切页面网络（fetch/XHR/图片等全堵），
 *   联网只能走 lx.request 宿主通道（域名校验/超时/限流/记录）；
 * - 桥对象只暴露 postMessage/callSync 两个方法，不给文件/账号/密钥；
 * - 前置脚本再封 fetch/XHR/WebSocket/Worker/localStorage 等旁路；
 * - 动作超时即销毁该 WebView（同步死循环脚本无法软中断，只能销毁），
 *   下次使用重建会话；禁用/删除脚本立即销毁。
 *
 * 限制：WebView 须在主线程创建；每启用脚本常驻一个 WebView 实例
 * （内存数 MB 级），故会话懒创建、闲置不主动保活之外的事。
 */
class LxEngine(
    context: Context,
    private val store: LxStore,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessions = HashMap<String, Session>()
    private val sessionsLock = Any()

    class LxScriptException(message: String) : Exception(message)

    private inner class Session(val record: LxScriptRecord) {
        var webView: WebView? = null
        val initMutex = Mutex()
        @Volatile var initedSources: List<LxSourceDef>? = null
        var initedDeferred = CompletableDeferred<List<LxSourceDef>>()
        val pending = HashMap<Long, CompletableDeferred<Any?>>()
        var actionSeq = 0L
        // 限流：并发 8、每分钟 600 次 lx.request。聚合类脚本单曲
        // 按窗口并发试 10–20 个后端（实测某聚合源 wy 20 个/kg 17 个），
        // 旧上限 60 次/分钟播三四首就耗尽、后续请求全被宿主拒，
        // 脚本记为后端全失败并连带进冷却——真机「导入了用不了」主因之一。
        val httpGate = Semaphore(8)
        val httpTimestamps = ArrayDeque<Long>()
        val logs = ArrayDeque<String>()
        @Volatile var destroyed = false

        fun log(line: String) {
            synchronized(logs) {
                logs.addLast(line)
                while (logs.size > 50) logs.removeFirst()
            }
        }
    }

    fun logsOf(id: String): List<String> {
        val session = synchronized(sessionsLock) { sessions[id] } ?: return emptyList()
        return synchronized(session.logs) { session.logs.toList() }
    }

    /** 销毁某脚本会话（禁用/删除/更新时调用）。 */
    fun destroy(id: String) {
        val session = synchronized(sessionsLock) { sessions.remove(id) } ?: return
        destroySession(session)
    }

    private fun destroySession(session: Session) {
        session.destroyed = true
        synchronized(session.pending) {
            session.pending.values.forEach {
                it.completeExceptionally(LxScriptException("音源脚本已停用"))
            }
            session.pending.clear()
        }
        if (!session.initedDeferred.isCompleted) {
            session.initedDeferred.completeExceptionally(
                LxScriptException("音源脚本已停用"),
            )
        }
        mainHandler.post {
            try {
                session.webView?.apply {
                    stopLoading()
                    loadUrl("about:blank")
                    removeJavascriptInterface(BRIDGE_NAME)
                    destroy()
                }
            } catch (_: Exception) { }
            session.webView = null
        }
    }

    /**
     * 确保会话已初始化（脚本已 send inited），返回声明的 sources。
     * 首次调用创建 WebView 并执行前置脚本+用户脚本，超时 10s。
     */
    suspend fun ensureInited(record: LxScriptRecord): List<LxSourceDef> {
        val session = synchronized(sessionsLock) {
            sessions.getOrPut(record.id) { Session(record) }
        }
        session.initedSources?.let { return it }
        return session.initMutex.withLock {
            session.initedSources?.let { return it }
            if (session.destroyed) throw LxScriptException("音源脚本已停用")
            val script = store.scriptText(record.id)
                ?: throw LxScriptException("脚本文件不存在，请重新导入")
            session.initedDeferred = CompletableDeferred()
            createWebView(session, record, script)
            val sources = withTimeoutOrNull(INIT_TIMEOUT_MS) {
                session.initedDeferred.await()
            } ?: run {
                destroy(record.id)
                throw LxScriptException(
                    "脚本初始化超时（未在 ${INIT_TIMEOUT_MS / 1000} 秒内声明 inited）",
                )
            }
            if (sources.isEmpty()) {
                destroy(record.id)
                throw LxScriptException("脚本未声明任何可用音源（sources 为空）")
            }
            session.initedSources = sources
            store.update(record.id) { it.copy(sources = sources, lastError = "") }
            sources
        }
    }

    /**
     * 调用脚本动作，返回脚本返回值（String/JSONObject/JSONArray/null）。
     * 超时销毁会话并抛 LxScriptException；调用方协程取消则透传取消。
     */
    suspend fun callAction(
        record: LxScriptRecord,
        action: String,
        sourceKey: String,
        info: JSONObject,
        timeoutMs: Long = ACTION_TIMEOUT_MS,
    ): Any? {
        ensureInited(record)
        val session = synchronized(sessionsLock) { sessions[record.id] }
            ?: throw LxScriptException("音源会话不存在")
        val deferred = CompletableDeferred<Any?>()
        val actionId = synchronized(session.pending) {
            if (session.pending.size >= MAX_PENDING) {
                throw LxScriptException("该音源正在处理的请求过多")
            }
            val id = ++session.actionSeq
            session.pending[id] = deferred
            id
        }
        val payload = JSONObject()
            .put("id", actionId).put("action", action)
            .put("source", sourceKey).put("info", info)
        evalJs(session, "globalThis.__lxDispatch($payload)")
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: run {
                    // 超时：脚本可能同步死循环，销毁会话保命，下次重建
                    destroy(record.id)
                    throw LxScriptException(
                        "音源脚本响应超时（${timeoutMs / 1000} 秒）",
                    )
                }
        } catch (e: CancellationException) {
            synchronized(session.pending) { session.pending.remove(actionId) }
            throw e
        }
    }

    private fun evalJs(session: Session, js: String) {
        mainHandler.post {
            if (!session.destroyed) {
                try {
                    session.webView?.evaluateJavascript(js, null)
                } catch (_: Exception) { }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun createWebView(
        session: Session,
        record: LxScriptRecord,
        script: String,
    ) {
        val prelude = loadPrelude(record, script)
        withContext(Dispatchers.Main) {
            val webView = WebView(appContext)
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = false
                databaseEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_NO_CACHE
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mediaPlaybackRequiresUserGesture = true
            }
            // 前置脚本先行，再在 async IIFE 中执行用户脚本（支持顶层 await）；
            // 必须等空页面 onPageFinished 后注入，否则页面提交会冲掉 JS 上下文
            val wrapped = "(async () => {\n" + script + "\n})().catch((e) => {" +
                "console.error('脚本执行失败：' + ((e && e.message) || e));" +
                "globalThis.__lxBridge.postMessage(JSON.stringify({" +
                "type:'scriptError'," +
                "data:{message:String((e && e.message) || e)}}));" +
                "});"
            var injected = false
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (injected || session.destroyed) return
                    injected = true
                    view?.evaluateJavascript(prelude, null)
                    view?.evaluateJavascript(wrapped, null)
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    // 页面层一切网络全堵：联网只能走 lx.request
                    val scheme = request?.url?.scheme?.lowercase()
                    return if (scheme == "about" || scheme == "data") {
                        null
                    } else {
                        WebResourceResponse(
                            "text/plain", "UTF-8",
                            ByteArrayInputStream(ByteArray(0)),
                        )
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    url: String?,
                ): Boolean = true // 禁止任何导航
            }
            webView.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage?): Boolean {
                    message?.let {
                        session.log("[${it.messageLevel()}] ${it.message()}")
                    }
                    return true
                }
            }
            webView.addJavascriptInterface(Bridge(session), BRIDGE_NAME)
            session.webView = webView
            webView.loadDataWithBaseURL(
                "about:blank",
                "<!doctype html><html><head><meta charset=utf-8></head><body></body></html>",
                "text/html", "UTF-8", null,
            )
        }
    }

    private fun loadPrelude(record: LxScriptRecord, script: String): String {
        val template = try {
            appContext.assets.open("lx/prelude.js").bufferedReader().readText()
        } catch (_: Exception) {
            throw LxScriptException("沙箱前置脚本缺失")
        }
        val info = JSONObject().apply {
            put("name", record.meta.name)
            put("description", record.meta.description)
            put("version", record.meta.version)
            put("author", record.meta.author)
            put("homepage", record.meta.homepage)
            // LX 桌面端提供 rawScript；脚本体积已限 2MB，原样给出
            put("rawScript", script)
        }
        val version = try {
            appContext.packageManager
                .getPackageInfo(appContext.packageName, 0).versionName ?: ""
        } catch (_: Exception) { "" }
        // 先替版本号再替脚本信息：rawScript 里若恰好含占位符字样，
        // 后替会把脚本正文一起改掉。
        return template
            .replace("__LX_APP_VERSION__", version.replace("'", ""))
            .replace("__LX_SCRIPT_INFO_JSON__", info.toString())
    }

    /** 桥：脚本能触达宿主的全部表面（仅两个方法）。 */
    private inner class Bridge(private val session: Session) {

        @JavascriptInterface
        fun postMessage(json: String) {
            val msg = try {
                JSONObject(json)
            } catch (_: Exception) {
                return
            }
            when (msg.optString("type")) {
                "inited" -> {
                    val sources = LxSourceDef.parseInited(msg.optJSONObject("data"))
                    if (!session.initedDeferred.isCompleted) {
                        session.initedDeferred.complete(sources)
                    }
                }
                "updateAlert" -> {
                    val data = msg.optJSONObject("data")
                    val log = data?.optString("log").orEmpty()
                    val url = data?.optString("updateUrl").orEmpty()
                    val text = listOf(log, url).filter { it.isNotBlank() }
                        .joinToString(" ")
                    session.log("[updateAlert] $text")
                    store.update(session.record.id) {
                        it.copy(updateAlert = text.take(500))
                    }
                }
                "result" -> {
                    val data = msg.optJSONObject("data") ?: return
                    val id = data.optLong("id")
                    val deferred = synchronized(session.pending) {
                        session.pending.remove(id)
                    } ?: return
                    if (data.optBoolean("ok")) {
                        val value = data.opt("value")
                        deferred.complete(
                            if (value == JSONObject.NULL) null else value,
                        )
                    } else {
                        deferred.completeExceptionally(
                            LxScriptException(
                                data.optString("error").ifBlank { "脚本执行失败" },
                            ),
                        )
                    }
                }
                "http" -> handleHttp(session, msg.optJSONObject("data"))
                "log" -> {
                    val data = msg.optJSONObject("data")
                    session.log(
                        "[${data?.optString("level")}] ${data?.optString("text")}",
                    )
                }
                "scriptError" -> {
                    val message = msg.optJSONObject("data")
                        ?.optString("message").orEmpty()
                    session.log("[error] $message")
                    if (!session.initedDeferred.isCompleted &&
                        session.initedSources == null
                    ) {
                        session.initedDeferred.completeExceptionally(
                            LxScriptException("脚本初始化失败：$message"),
                        )
                    }
                }
            }
        }

        @JavascriptInterface
        fun callSync(json: String): String = LxCrypto.callSync(json)
    }

    private fun handleHttp(session: Session, data: JSONObject?) {
        if (data == null) return
        val reqId = data.optLong("reqId")
        val url = data.optString("url")
        val options = data.optJSONObject("options") ?: JSONObject()
        scope.launch {
            // 频率限流：滑动窗口 60 次/分钟
            val now = System.currentTimeMillis()
            val overLimit = synchronized(session.httpTimestamps) {
                while (session.httpTimestamps.isNotEmpty() &&
                    now - session.httpTimestamps.first() > 60_000
                ) {
                    session.httpTimestamps.removeFirst()
                }
                if (session.httpTimestamps.size >= HTTP_PER_MINUTE) {
                    true
                } else {
                    session.httpTimestamps.addLast(now)
                    false
                }
            }
            if (overLimit) {
                httpDone(session, reqId, "请求过于频繁（每分钟上限 $HTTP_PER_MINUTE 次）", null)
                return@launch
            }
            try {
                val resp = session.httpGate.withPermit {
                    LxHttp.execute(url, options) { host ->
                        store.recordHost(session.record.id, host)
                    }
                }
                httpDone(session, reqId, null, resp)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                httpDone(session, reqId, e.message ?: "网络请求失败", null)
            }
        }
    }

    private fun httpDone(
        session: Session,
        reqId: Long,
        error: String?,
        resp: JSONObject?,
    ) {
        val errJson = if (error == null) "null" else JSONObject.quote(error)
        val respJson = resp?.toString() ?: "null"
        evalJs(session, "globalThis.__lxHttpDone($reqId, $errJson, $respJson)")
    }

    companion object {
        private const val BRIDGE_NAME = "__lxBridge"
        // 初始化时脚本可能先联网拉配置再 send inited，给足 15s
        const val INIT_TIMEOUT_MS = 15_000L
        const val ACTION_TIMEOUT_MS = 25_000L
        private const val MAX_PENDING = 8
        private const val HTTP_PER_MINUTE = 600
    }
}
