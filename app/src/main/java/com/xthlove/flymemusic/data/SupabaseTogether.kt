package com.xthlove.flymemusic.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.coroutineContext

/**
 * 一起听 · 实时同步信令（自建后端优先，Supabase Realtime 备用）。
 *
 * 2026-12-26 迁移：优先连自建后端 Altare 的 /together/ws
 * （wss://xth-altare.go.altare.global/together/ws，协议见后端
 * server.js 注释：join/joined/presence/event/ping-pong JSON 帧，
 * 按 6 位口令分房、只转发不落盘）；自建连不上或断开时自动回落
 * Supabase Realtime（Phoenix 协议，topic = realtime:together:<口令>），
 * 状态文案如实标明当前走哪条。账号/社区/工坊仍走 Supabase，不在此迁。
 * 注意：新旧版本走不同信令时互相看不见（旧版只在 Supabase），
 * 双方都更新到带自建信令的版本、或自建全挂时双双回落 Supabase，
 * 才能同房。未知事件旧版直接忽略，新旧互通。
 *
 * 事件：state（房主播放状态快照，签名校验）/ request_state（成员进房
 * 索取）/ chat·emoji（聊天）/ request_track（客人点歌）/ request_add
 * （客人搜歌申请加歌）/ request_result（房主审批回执）/ host_left
 * （房主签名离开）。Presence 维护实时成员名单（nickname/role/hostPub）。
 * publishable key 为公开密钥，可入代码，设置里可改地址/密钥
 * （Store 键 supabaseTogetherUrl / supabaseTogetherKey /
 * togetherSelfUrl）。
 *
 * 无第三方 WebSocket 库：SSLSocket 手写 RFC6455 客户端帧（掩码/分片/心跳），
 * 两条信令共用同一 WsClient；断线指数退避重连，每轮先试自建。
 * Supabase 协议已用脚本对真实项目自测；自建协议已用本地双客户端
 * 脚本验证（presence/双向转发/断线通知），线上部署后待真机双机验。
 */
object SupabaseTogetherConfig {
    const val DEFAULT_URL = "https://huenavcpmgtjrmhabthy.supabase.co"
    const val DEFAULT_KEY = "sb_publishable_5_LwI8xAvan6-C5wP4C3bA_BpQQieya"

    fun url(store: Store?): String =
        store?.getString("supabaseTogetherUrl", "")?.trim()?.trimEnd('/')
            ?.ifBlank { DEFAULT_URL } ?: DEFAULT_URL

    fun key(store: Store?): String =
        store?.getString("supabaseTogetherKey", "")?.trim()
            ?.ifBlank { DEFAULT_KEY } ?: DEFAULT_KEY

    fun save(store: Store, url: String, key: String) {
        store.putString("supabaseTogetherUrl", url.trim().trimEnd('/'))
        store.putString("supabaseTogetherKey", key.trim())
    }
}

/**
 * 自建一起听信令地址：与自有后端通道（GdApi altare）同一域名，
 * 信令端点固定 /together/ws。Store 键 togetherSelfUrl 可覆盖
 * （换服务器时不用发版），只接受 https。
 */
object SelfTogetherConfig {
    const val DEFAULT_URL = "https://xth-altare.go.altare.global"

    fun url(store: Store?): String =
        store?.getString("togetherSelfUrl", "")?.trim()?.trimEnd('/')
            ?.ifBlank { DEFAULT_URL } ?: DEFAULT_URL
}

/** 最小 WebSocket 客户端（文本帧，客户端掩码，支持分片与 ping/pong）。 */
private class WsClient(
    private val host: String,
    private val port: Int,
    private val path: String,
    private val connectTimeoutMs: Int = 8_000,
    private val handshakeTimeoutMs: Int = 15_000,
) {
    private var socket: Socket? = null
    private var input: BufferedInputStream? = null
    private val sendLock = Any()
    private val random = SecureRandom()

    fun connect() {
        // 逐个试解析出的全部地址（IPv6 不通的网络上 Socket(host) 只试
        // 第一个地址会一直挂到系统超时，REST 走 HttpURLConnection 有
        // 回落、这里没有——表现为大厅能刷、实时通道永远连不上）。
        // 每个地址 8 秒连接超时；socket 提前赋值，stop() 能掐断
        // 正在进行的连接，不留僵尸连接事后又 join 进旧房间。
        val addresses = InetAddress.getAllByName(host)
        var raw: Socket? = null
        var lastError: Exception? = null
        for (addr in addresses) {
            val candidate = Socket()
            socket = candidate
            try {
                candidate.tcpNoDelay = true
                candidate.connect(InetSocketAddress(addr, port), connectTimeoutMs)
                candidate.soTimeout = handshakeTimeoutMs
                raw = candidate
                break
            } catch (e: Exception) {
                lastError = e
                try { candidate.close() } catch (_: Exception) { }
                if (socket === candidate) socket = null
            }
        }
        val connected = raw ?: throw (lastError
            ?: IllegalStateException("无法连接实时服务器"))
        val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
            .createSocket(connected, host, port, true) as SSLSocket
        socket = ssl
        // TLS 主机名校验：手写 SSLSocket 默认只验链不验主机名，
        // 必须显式开 endpoint identification + SNI，否则任意有效证书
        // （别的域名）都能冒充 Supabase 中间人。握手前设置才生效。
        // 个别 Android 版本设置 sslParameters 可能抛错：抛错不等于
        // 放行，改走握手后手动主机名校验（见下），绝不裸连。
        var endpointIdSet = false
        try {
            ssl.sslParameters = ssl.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
                serverNames = try {
                    listOf(SNIHostName(host))
                } catch (e: IllegalArgumentException) {
                    emptyList() // IP 字面量不能作 SNI，主机名校验仍按 IP SAN 走
                }
            }
            endpointIdSet = true
        } catch (e: Exception) {
            endpointIdSet = false
        }
        try {
            ssl.enabledProtocols = ssl.supportedProtocols
                .filter { it == "TLSv1.3" || it == "TLSv1.2" }
                .ifEmpty { ssl.enabledProtocols.toList() }
                .toTypedArray()
        } catch (e: Exception) {
            // 协议列表设置失败就用系统默认，不因此断连
        }
        ssl.soTimeout = handshakeTimeoutMs
        ssl.startHandshake() // 证书链不对在这里抛错，不进 WebSocket 握手
        if (!endpointIdSet) {
            // endpoint identification 没设上时手动验主机名，
            // 与 HttpsURLConnection 同一校验器，验不过立刻断开
            val verifier = javax.net.ssl.HttpsURLConnection
                .getDefaultHostnameVerifier()
            if (!verifier.verify(host, ssl.session)) {
                try { ssl.close() } catch (_: Exception) { }
                throw IllegalStateException("TLS 证书主机名不符，已拒绝连接")
            }
        }
        input = BufferedInputStream(ssl.getInputStream())
        val keyBytes = ByteArray(16).also { random.nextBytes(it) }
        val key = Base64.getEncoder().encodeToString(keyBytes)
        val hostHeader = if (port == 443) host else "$host:$port"
        val req = "GET $path HTTP/1.1\r\nHost: $hostHeader\r\nUpgrade: websocket\r\n" +
            "Connection: Upgrade\r\nSec-WebSocket-Key: $key\r\n" +
            "Sec-WebSocket-Version: 13\r\n\r\n"
        ssl.getOutputStream().apply { write(req.toByteArray()); flush() }
        val head = StringBuilder()
        val buf = ByteArray(1)
        while (!head.endsWith("\r\n\r\n")) {
            val n = input!!.read(buf)
            if (n < 0) throw IllegalStateException("握手被关闭")
            head.append(buf[0].toInt().toChar())
            if (head.length > 8192) throw IllegalStateException("握手响应过长")
        }
        if (!head.contains(" 101 ")) {
            throw IllegalStateException("握手失败：${head.lineSequence().firstOrNull()}")
        }
        // 校验 Sec-WebSocket-Accept = Base64(SHA1(key + RFC6455 GUID))，
        // 确认对端真的是 WebSocket 服务端而非随便回 101 的中间盒子
        val expectedAccept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                    .toByteArray(Charsets.US_ASCII)))
        val accept = head.lineSequence()
            .firstOrNull { it.startsWith("Sec-WebSocket-Accept:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()
        if (accept != expectedAccept) {
            throw IllegalStateException("握手校验失败（Accept 不符）")
        }
        ssl.soTimeout = 0
    }

    fun sendText(text: String) {
        val data = text.toByteArray(Charsets.UTF_8)
        synchronized(sendLock) {
            val out = socket?.getOutputStream() ?: throw IllegalStateException("未连接")
            val mask = ByteArray(4).also { random.nextBytes(it) }
            val head = ByteArrayOutputStream()
            head.write(0x81)
            when {
                data.size < 126 -> head.write(0x80 or data.size)
                data.size < 65536 -> {
                    head.write(0x80 or 126)
                    head.write(data.size ushr 8); head.write(data.size)
                }
                else -> {
                    head.write(0x80 or 127)
                    for (i in 7 downTo 0) head.write((data.size.toLong() ushr (i * 8)).toInt())
                }
            }
            head.write(mask)
            out.write(head.toByteArray())
            out.write(ByteArray(data.size) { i -> (data[i].toInt() xor mask[i % 4].toInt()).toByte() })
            out.flush()
        }
    }

    private fun sendPong() {
        synchronized(sendLock) {
            val out = socket?.getOutputStream() ?: return
            val mask = ByteArray(4).also { random.nextBytes(it) }
            out.write(byteArrayOf(0x8A.toByte(), 0x80.toByte()) + mask)
            out.flush()
        }
    }

    private fun readFully(n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input!!.read(buf, off, n - off)
            if (r < 0) throw IllegalStateException("连接关闭")
            off += r
        }
        return buf
    }

    /** 读一条完整文本消息；ping 自动回 pong，close 抛异常。 */
    fun readText(): String {
        val payload = ByteArrayOutputStream()
        while (true) {
            val b0 = input!!.read(); if (b0 < 0) throw IllegalStateException("连接关闭")
            val b1 = input!!.read(); if (b1 < 0) throw IllegalStateException("连接关闭")
            val fin = b0 and 0x80 != 0
            val op = b0 and 0x0F
            // 服务端帧不得带 RSV 位、不得掩码（RFC6455）；控制帧不得分片
            if (b0 and 0x70 != 0) throw IllegalStateException("帧格式非法（RSV）")
            if (b1 and 0x80 != 0) throw IllegalStateException("帧格式非法（服务端掩码）")
            if (op >= 8 && !fin) throw IllegalStateException("帧格式非法（控制帧分片）")
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                val e = readFully(2); len = ((e[0].toInt() and 0xFF) shl 8 or (e[1].toInt() and 0xFF)).toLong()
            } else if (len == 127L) {
                len = readFully(8).fold(0L) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF).toLong() }
            }
            if (len < 0 || len > 1_000_000) throw IllegalStateException("消息过大")
            if (op >= 8 && len > 125) throw IllegalStateException("控制帧过长")
            if (payload.size() + len > 1_000_000) {
                throw IllegalStateException("分片消息过大")
            }
            val data = if (len > 0) readFully(len.toInt()) else ByteArray(0)
            when (op) {
                9 -> sendPong()
                8 -> throw IllegalStateException("对方关闭连接")
                1, 2, 0 -> {
                    payload.write(data)
                    if (fin) return payload.toString(Charsets.UTF_8.name())
                }
            }
        }
    }

    fun close() {
        try { socket?.close() } catch (e: Exception) { }
        socket = null
    }
}

object TogetherRealtime {
    /**
     * connected 只在入房被服务器确认（自建 joined / Supabase phx_reply ok）
     * 后才为 true；detail 是最近一次诊断人话（断开原因/状态被拒原因），
     * 加入失败时会话层拿它拼「哪一步断了」，不再只报一句连不上。
     * transport 标明当前走哪条信令（"self"=自建后端，"supabase"=备用），
     * 状态文案同步如实区分，绝不假装已迁。
     */
    data class RtState(
        val connected: Boolean = false,
        val status: String = "",
        val detail: String = "",
        val transport: String = "",
    )

    private enum class Transport(val id: String, val label: String) {
        SELF("self", "自建信令"),
        SUPABASE("supabase", "Supabase 备用信令"),
    }

    private data class Endpoint(
        val transport: Transport, val host: String, val port: Int, val path: String,
    )

    /** Presence 原始条目（两条信令统一成这个形状再做 pin 校验/名单构建）。 */
    private data class RawMember(
        val key: String, val nickname: String, val role: String,
        val hostPub: String, val at: Long, val candPub: String = "",
    )

    private val _state = MutableStateFlow(RtState())
    val state: StateFlow<RtState> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var client: WsClient? = null
    @Volatile private var activeTransport: Transport? = null
    private var topic: String = ""
    private var roomCode: String = ""
    // ref 由心跳线程、读线程（track）与业务线程（broadcast）并发取号，
    // 必须原子递增：撞号会让 phx_reply 对错请求、join 确认被误判。
    private val refSeq = AtomicInteger(0)

    @Volatile private var onStateRoom: ((SceneTogetherRoom) -> Unit)? = null
    @Volatile private var onPresence: ((List<SceneTogetherMember>) -> Unit)? = null
    @Volatile private var onRequestState: (() -> SceneTogetherRoom?)? = null
    @Volatile private var onEvent: ((String, JSONObject) -> Unit)? = null
    @Volatile private var onKicked: (() -> Unit)? = null
    /**
     * 本机时钟相对自建信令服务器的偏移估算（服务器时间-本机时间，毫秒）。
     * ping/pong 往返估算，取低 RTT 样本平滑；Supabase 备用时无服务器
     * 时间参照，保持 0（不假装校准）。房主与客人各测一份，state 广播
     * 带房主偏移，客人用 (房主偏移-本机偏移) 把锚点换算到本机墙钟。
     */
    @Volatile var clockOffsetMs: Long = 0
        private set
    /** 最近一份房主 state 携带的房主时钟偏移（毫秒）。 */
    @Volatile var hostClockOffsetMs: Long = 0
        private set
    @Volatile private var bestRttMs: Long = Long.MAX_VALUE
    @Volatile private var pendingRoom: SceneTogetherRoom? = null
    /** 本机在 Presence 里的 key（会话层据此认出「我」那一行）。 */
    @Volatile var ownPresenceKey: String = ""
        private set
    @Volatile private var lastRequestStateAt: Long = 0
    @Volatile private var lastRequestAddAt: Long = 0
    @Volatile private var lastHostPushAt: Long = 0

    // ---- 本次 start 的诊断（加入流程拼失败原因用）----
    /** 入房是否被服务器确认过（自建 joined / phx_reply ok）。 */
    @Volatile var joinConfirmed: Boolean = false
        private set
    /** Presence 里是否见过自称房主的人（原始 role，不做 pin 降级）。 */
    @Volatile var sawHostPresence: Boolean = false
        private set
    /** 最近一份房主状态被拒的原因（签名/房间号/seq）；空=没拒过。 */
    @Volatile var lastStateDropReason: String = ""
        private set
    /** 最近一次断开/订阅失败的人话原因。 */
    @Volatile var lastError: String = ""
        private set
    @Volatile private var currentRole: SceneTogetherRole? = null
    @Volatile private var currentNickname: String = ""

    @Volatile private var joinRef: String = ""
    @Volatile private var joinSentAt: Long = 0
    @Volatile private var lastInboundAt: Long = 0
    /** 最近一份 Presence 名单（入房确认后房主补推状态用）。 */
    @Volatile private var lastPresence: Map<String, SceneTogetherMember> = emptyMap()

    val isConnected: Boolean get() = _state.value.connected

    /** 客人重复索取房主状态（加入等待期每 2.5 秒一次，防单次索取丢失）。 */
    fun requestState(): Boolean = broadcastRaw("request_state", JSONObject())

    /** 断开原因人话化：给用户看哪一步断，不甩英文异常。 */
    private fun humanize(e: Exception, transport: Transport): String {
        val msg = e.message ?: ""
        val who = transport.label
        return when {
            e is java.net.UnknownHostException ->
                "${who}域名解析失败（网络/DNS 问题）"
            e is java.net.SocketTimeoutException ->
                "连接${who}超时（网络太慢或被拦）"
            e is javax.net.ssl.SSLException ->
                "与${who}的 TLS 握手失败（证书或网络中间拦截）"
            msg.contains("401") || msg.contains("403") ->
                "${who}拒绝了连接（密钥无效或无权订阅该频道）"
            msg.contains("频道订阅被拒绝") -> msg
            msg.contains("订阅超时") -> msg
            msg.contains("入房被拒绝") -> msg
            msg.contains("入房超时") -> msg
            msg.contains("心跳无回应") -> msg
            msg.contains("握手") -> "${who}握手失败（$msg）"
            e is java.net.ConnectException ->
                "连不上${who}（网络不通或被防火墙拦）"
            else -> "${who}断开（${e.javaClass.simpleName}）"
        }
    }

    fun start(
        store: Store?,
        code: String,
        nickname: String,
        role: SceneTogetherRole,
        onStateRoom: (SceneTogetherRoom) -> Unit,
        onPresence: (List<SceneTogetherMember>) -> Unit,
        onRequestState: () -> SceneTogetherRoom?,
        onEvent: (String, JSONObject) -> Unit = { _, _ -> },
        onKicked: () -> Unit = {},
    ) {
        stop()
        this.onStateRoom = onStateRoom
        this.onPresence = onPresence
        this.onRequestState = onRequestState
        this.onEvent = onEvent
        this.onKicked = onKicked
        currentRole = role
        currentNickname = nickname
        joinConfirmed = false
        sawHostPresence = false
        lastStateDropReason = ""
        lastError = ""
        clockOffsetMs = 0; hostClockOffsetMs = 0; bestRttMs = Long.MAX_VALUE
        roomCode = code
        topic = "realtime:together:$code"
        // 两条信令都只允许 https（wss），配置被改成 http 直接跳过该条，不降级明文
        val endpoints = mutableListOf<Endpoint>()
        parseEndpoint(SelfTogetherConfig.url(store))?.let { (host, port) ->
            endpoints += Endpoint(Transport.SELF, host, port, "/together/ws")
        }
        parseEndpoint(SupabaseTogetherConfig.url(store))?.let { (host, port) ->
            val key = SupabaseTogetherConfig.key(store)
            endpoints += Endpoint(
                Transport.SUPABASE, host, port,
                "/realtime/v1/websocket?apikey=" +
                    URLEncoder.encode(key, "UTF-8") + "&vsn=1.0.0",
            )
        }
        if (endpoints.isEmpty()) {
            _state.value = RtState(false, "实时通道地址不是 https，已拒绝连接")
            return
        }
        val presenceKey = "$nickname-${role.name}-${System.currentTimeMillis() % 100000}"
        ownPresenceKey = presenceKey
        job = scope.launch {
            var backoff = 1_000L
            while (isActive) {
                // 每轮先试自建信令，连不上/断开再试 Supabase 备用；
                // 备用断开后下一轮仍先试自建，自建恢复即自动迁回。
                var lastDetail = ""
                for (endpoint in endpoints) {
                    if (!isActive) break
                    try {
                        _state.value = RtState(
                            false,
                            if (endpoint.transport == Transport.SELF)
                                "自建信令连接中…"
                            else
                                "自建信令连不上，改走 Supabase 备用信令…",
                            lastError,
                            endpoint.transport.id,
                        )
                        runSession(endpoint, code, nickname, role, presenceKey)
                        // runSession 正常返回只发生在协程取消时
                        break
                    } catch (e: Exception) {
                        if (!isActive) break
                        // 这条信令成功连上过：退避重置，断线重连不越等越久
                        if (joinConfirmed) backoff = 1_000L
                        val detail = lastError.ifBlank {
                            humanize(e, endpoint.transport)
                        }
                        lastError = detail
                        lastDetail = detail
                        joinConfirmed = false
                        client?.close(); client = null
                        activeTransport = null
                        // 本轮还有下一条信令就立刻切换，不等退避
                        // （客人加入只等 20 秒，退避会整段错过窗口）
                    }
                }
                if (!isActive) break
                _state.value = RtState(
                    false,
                    "$lastDetail，${backoff / 1000} 秒后重连",
                    lastDetail,
                )
                delay(backoff)
                // 上限 15 秒：客人加入只等 20 秒，房主退避太久
                // 会整段错过加入窗口
                backoff = (backoff * 2).coerceAtMost(15_000L)
            }
        }
    }

    private fun parseEndpoint(base: String): Pair<String, Int>? {
        val uri = try { URI(base) } catch (e: Exception) { return null }
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        return host to if (uri.port > 0) uri.port else 443
    }

    /**
     * 一条信令的完整会话：连接→入房→心跳/看门狗→读循环。
     * 断开/失败抛异常，由 start 的循环决定切备用或退避重连。
     */
    private suspend fun runSession(
        endpoint: Endpoint,
        code: String,
        nickname: String,
        role: SceneTogetherRole,
        presenceKey: String,
    ) {
        // 身份以最新为准（房主转移后重连须以新房主身份入房，
        // 不能用 start 时捕获的旧 role 把自己降回客人）
        val role = currentRole ?: role
        val nickname = currentNickname.ifBlank { nickname }
        val self = endpoint.transport == Transport.SELF
        // 自建尝试给短超时：连不上要尽快切备用，别吃掉客人 20 秒加入窗口
        val ws = WsClient(
            endpoint.host, endpoint.port, endpoint.path,
            connectTimeoutMs = if (self) 5_000 else 8_000,
            handshakeTimeoutMs = if (self) 6_000 else 15_000,
        )
        client = ws
        activeTransport = endpoint.transport
        ws.connect()
        joinConfirmed = false
        joinSentAt = System.currentTimeMillis()
        lastInboundAt = joinSentAt
        if (self) {
            ws.sendText(
                JSONObject().apply {
                    put("type", "join"); put("code", code)
                    put("key", presenceKey); put("nickname", nickname)
                    put("role", role.name)
                    put("at", System.currentTimeMillis())
                    // 房主亮出公钥，客人据此识别真房主（与 pin 不符的 HOST 降级显示）
                    if (role == SceneTogetherRole.HOST) {
                        TogetherHostAuth.expectedHostPubKey()
                            .takeIf { it.isNotBlank() }
                            ?.let { put("hostPub", it) }
                    } else {
                        // 客人亮候选公钥：房主退出转移时据此签授权声明
                        TogetherHostAuth.candidatePubKey()
                            .takeIf { it.isNotBlank() }
                            ?.let { put("candPub", it) }
                    }
                }.toString()
            )
        } else {
            joinChannel(ws, presenceKey)
        }
        _state.value = RtState(
            false,
            if (self) "自建信令入房中…" else "频道订阅中…",
            lastError, endpoint.transport.id,
        )
        // 心跳 + 看门狗：25 秒发心跳；入房确认超时（自建 6 秒/
        // Supabase 12 秒）、或 65 秒没收到任何入站消息（NAT/切后台
        // 把 socket 悄悄掐了，read 会永远阻塞假装在线）就主动断开，
        // 交给外层切备用/重连。
        val joinTimeoutMs = if (self) 6_000L else 12_000L
        val heartbeat = scope.launch {
            var lastBeatAt = System.currentTimeMillis()
            while (isActive) {
                // 未确认时 2 秒快查超时，确认后 10 秒一醒即可
                // （心跳 25 秒、假死判定 65 秒，10 秒粒度足够）
                delay(if (joinConfirmed) 10_000 else 2_000)
                val now = System.currentTimeMillis()
                if (!joinConfirmed && now - joinSentAt > joinTimeoutMs) {
                    lastError = if (self)
                        "自建信令入房超时（服务器没确认入房）"
                    else
                        "频道订阅超时（服务器没确认订阅）"
                    ws.close(); break
                }
                if (joinConfirmed && now - lastInboundAt > 65_000) {
                    lastError = "${endpoint.transport.label}心跳无回应（连接已假死）"
                    ws.close(); break
                }
                if (now - lastBeatAt >= 25_000) {
                    lastBeatAt = now
                    val sent = runCatching {
                        ws.sendText(
                            if (self) {
                                JSONObject().apply {
                                    put("type", "ping")
                                    put("t0", System.currentTimeMillis())
                                }.toString()
                            } else {
                                JSONObject().apply {
                                    put("topic", "phoenix")
                                    put("event", "heartbeat")
                                    put("payload", JSONObject())
                                    put("ref", nextRef())
                                }.toString()
                            }
                        )
                    }.isSuccess
                    if (!sent) { ws.close(); break }
                }
            }
        }
        try {
            val presence = mutableMapOf<String, SceneTogetherMember>()
            while (coroutineContext.isActive) {
                val msg = JSONObject(ws.readText())
                lastInboundAt = System.currentTimeMillis()
                if (self) {
                    handleSelf(msg, presence, ws, role)
                } else {
                    handleSupabase(msg, presence, ws, nickname, role, presenceKey)
                }
            }
        } finally {
            heartbeat.cancel()
        }
    }

    /** 入房确认后的统一动作：报已连接、客人索取状态、补发暂存状态。 */
    private fun onJoined(transport: Transport, role: SceneTogetherRole) {
        joinConfirmed = true
        lastError = ""
        _state.value = RtState(
            true,
            if (transport == Transport.SELF)
                "实时同步已连接（自建信令）"
            else
                "实时同步已连接（Supabase 备用信令）",
            "",
            transport.id,
        )
        if (transport == Transport.SELF) {
            // 入房先测一轮时钟偏移（之后靠 25 秒心跳 ping 持续修正）
            client?.let { ws ->
                runCatching {
                    ws.sendText(JSONObject().apply {
                        put("type", "ping")
                        put("t0", System.currentTimeMillis())
                    }.toString())
                }
            }
        }
        if (role == SceneTogetherRole.GUEST) {
            broadcastRaw("request_state", JSONObject())
        }
        pendingRoom?.let { broadcastState(it); pendingRoom = null }
        // 房主（重）入房时名单里已有客人：主动补推一份状态，
        // 不等客人再发 request_state（名单可能在确认前就到了）
        maybeHostPush(lastPresence)
    }

    private fun nextRef(): String = refSeq.incrementAndGet().toString()

    /**
     * 只发 phx_join 并记下 ref；确认回复在 handleSupabase 里处理。
     * join_ref 必须等于本次 phx_join 的 ref（Phoenix 协议）：之后
     * track/broadcast 都带这个 joinRef。旧版写死 "1"，只在第一次
     * join 时碰巧对上（refSeq 从 0 起）；重连后 ref 已递增，
     * 服务端会把 join_ref 对不上的 presence/broadcast 当作不属于
     * 本次订阅丢弃，表现为断线重连后成员名单/状态再也刷不出来。
     */
    private fun joinChannel(ws: WsClient, presenceKey: String) {
        val ref = nextRef()
        joinRef = ref
        ws.sendText(
            JSONObject().apply {
                put("topic", topic); put("event", "phx_join")
                put("payload", JSONObject().apply {
                    put("config", JSONObject().apply {
                        put("broadcast", JSONObject().apply {
                            put("ack", false); put("self", false)
                        })
                        put("presence", JSONObject().apply { put("key", presenceKey) })
                    })
                })
                put("ref", ref); put("join_ref", ref)
            }.toString()
        )
    }

    /** 订阅确认后才登记 Presence（官方客户端同序，避免 track 被丢）。 */
    private fun trackPresence(
        ws: WsClient, nickname: String, role: SceneTogetherRole, presenceKey: String,
    ) {
        ws.sendText(
            JSONObject().apply {
                put("topic", topic); put("event", "presence")
                put("payload", JSONObject().apply {
                    put("event", "track")
                    put("payload", JSONObject().apply {
                        put("nickname", nickname); put("role", role.name)
                        put("at", System.currentTimeMillis())
                        // 房主亮出公钥，客人据此识别真房主（与 pin 不符的 HOST 降级显示）
                        if (role == SceneTogetherRole.HOST) {
                            TogetherHostAuth.expectedHostPubKey()
                                .takeIf { it.isNotBlank() }
                                ?.let { put("hostPub", it) }
                        } else {
                            TogetherHostAuth.candidatePubKey()
                                .takeIf { it.isNotBlank() }
                                ?.let { put("candPub", it) }
                        }
                    })
                })
                put("ref", nextRef()); put("join_ref", joinRef)
            }.toString()
        )
    }

    /** 自建信令入站分发（协议见后端 server.js /together/ws 注释）。 */
    private fun handleSelf(
        msg: JSONObject,
        presence: MutableMap<String, SceneTogetherMember>,
        ws: WsClient,
        role: SceneTogetherRole,
    ) {
        when (msg.optString("type")) {
            "joined" -> {
                if (joinConfirmed) return
                applyPresence(parseSelfMembers(msg), presence, replaceAll = true)
                onJoined(Transport.SELF, role)
            }
            "presence" -> {
                applyPresence(parseSelfMembers(msg), presence, replaceAll = true)
            }
            "event" -> {
                val inner = msg.optJSONObject("payload") ?: JSONObject()
                handleBroadcast(msg.optString("event"), inner)
            }
            "pong" -> {
                // 时钟偏移估算：offset = ((t1-t0)+(t2-t3))/2，
                // 只采信 RTT 不劣于历史最佳 2 倍的样本并平滑，
                // 防网络抖动把偏移估歪反而害进度
                val t0 = msg.optLong("t0", 0)
                val t1 = msg.optLong("t1", 0)
                val t2 = msg.optLong("t2", 0)
                val t3 = System.currentTimeMillis()
                if (t0 > 0 && t1 > 0 && t2 > 0) {
                    val rtt = (t3 - t0) - (t2 - t1)
                    if (rtt in 0..5_000 && rtt <= bestRttMs * 2) {
                        if (rtt < bestRttMs) bestRttMs = rtt
                        val sample = ((t1 - t0) + (t2 - t3)) / 2
                        clockOffsetMs = if (clockOffsetMs == 0L) sample
                            else (clockOffsetMs * 3 + sample) / 4
                    }
                }
            }
            "kicked" -> {
                lastError = "已被房主移出房间"
                onKicked?.invoke()
                ws.close()
            }
            "error" -> {
                lastError = "自建信令入房被拒绝（${msg.optString("reason")}）"
                _state.value = RtState(false, lastError, lastError, Transport.SELF.id)
                ws.close()
            }
            // 未知 type 忽略
        }
    }

    private fun parseSelfMembers(msg: JSONObject): List<RawMember> {
        val arr = msg.optJSONArray("members") ?: return emptyList()
        val out = mutableListOf<RawMember>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val key = m.optString("key")
            if (key.isBlank()) continue
            out += RawMember(
                key = key,
                nickname = m.optString("nickname"),
                role = m.optString("role"),
                hostPub = m.optString("hostPub"),
                at = m.optLong("at", System.currentTimeMillis()),
                candPub = m.optString("candPub"),
            )
        }
        return out
    }

    private fun handleSupabase(
        msg: JSONObject,
        presence: MutableMap<String, SceneTogetherMember>,
        ws: WsClient,
        nickname: String,
        role: SceneTogetherRole,
        presenceKey: String,
    ) {
        when (msg.optString("event")) {
            "phx_reply" -> {
                // 只认 phx_join 那条回复；心跳/track 的回复忽略
                if (msg.optString("ref") != joinRef || joinConfirmed) return
                val payload = msg.optJSONObject("payload") ?: return
                if (payload.optString("status") == "ok") {
                    // 订阅确认后才 track，再走统一入房动作
                    runCatching { trackPresence(ws, nickname, role, presenceKey) }
                    onJoined(Transport.SUPABASE, role)
                } else {
                    val resp = payload.optJSONObject("response")
                    val why = resp?.optString("reason")?.ifBlank { null }
                        ?: resp?.toString()?.take(120)
                        ?: payload.optString("status")
                    lastError = "频道订阅被拒绝（$why）"
                    _state.value = RtState(false, lastError, lastError, Transport.SUPABASE.id)
                    // 断开触发外层退避重连，原因保留在 lastError 给加入流程
                    ws.close()
                }
            }
            "phx_error", "phx_close" -> {
                lastError = "频道被服务器关闭（${msg.optString("event")}）"
                ws.close()
            }
            "broadcast" -> {
                val payload = msg.optJSONObject("payload") ?: return
                val inner = payload.optJSONObject("payload") ?: JSONObject()
                handleBroadcast(payload.optString("event"), inner)
            }
            "presence_state" -> {
                applyPresence(
                    parseSupabaseMembers(msg.optJSONObject("payload")),
                    presence, replaceAll = true,
                )
            }
            "presence_diff" -> {
                val payload = msg.optJSONObject("payload") ?: return
                val leaves = payload.optJSONObject("leaves")
                val leaveKeys = mutableListOf<String>()
                if (leaves != null) {
                    val it = leaves.keys()
                    while (it.hasNext()) leaveKeys += it.next()
                }
                applyPresence(
                    parseSupabaseMembers(payload.optJSONObject("joins")),
                    presence, replaceAll = false, leaveKeys = leaveKeys,
                )
            }
        }
    }

    private fun parseSupabaseMembers(obj: JSONObject?): List<RawMember> {
        if (obj == null) return emptyList()
        val out = mutableListOf<RawMember>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val metas = obj.optJSONObject(key)?.optJSONArray("metas") ?: continue
            if (metas.length() == 0) continue
            val meta = metas.optJSONObject(0) ?: continue
            out += RawMember(
                key = key,
                nickname = meta.optString("nickname"),
                role = meta.optString("role"),
                hostPub = meta.optString("hostPub"),
                at = meta.optLong("at", System.currentTimeMillis()),
                candPub = meta.optString("candPub"),
            )
        }
        return out
    }

    /**
     * 两条信令共用的广播事件处理：state 验签/房间号/seq、request_state
     * 与 request_add 限频，其余事件原样交会话层。未知事件旧版直接忽略，
     * 新旧互通。
     */
    private fun handleBroadcast(event: String, inner: JSONObject) {
        when (event) {
            "state" -> {
                val link = inner.optString("link")
                if (link.isBlank()) {
                    lastStateDropReason = "房主状态为空"
                    return
                }
                val room = SceneTogetherLink.decode(link)
                if (room == null) {
                    lastStateDropReason = "房主状态解析不了（数据损坏或版本不一致）"
                    return
                }
                // 房间号必须与本房间口令一致、外层 seq 与快照一致、
                // 且房主签名验得过，才交给会话层（pin 校验在会话层）。
                // 拒绝原因记下来，加入失败时能说清是签名这一步断的。
                if (room.roomId != roomCode) {
                    lastStateDropReason =
                        "状态里的房间号与口令不一致（${room.roomId} ≠ $roomCode）"
                    return
                }
                if (inner.has("seq") &&
                    inner.optLong("seq") != room.syncSeq.toLong()) {
                    lastStateDropReason = "状态序号对不上（可能被篡改）"
                    return
                }
                if (!TogetherHostAuth.verify(room)) {
                    lastStateDropReason = "房主签名验不过"
                    return
                }
                lastStateDropReason = ""
                onStateRoom?.invoke(room)
            }
            "request_state" -> {
                // 限频：任何人知道口令都能发 request_state，
                // 不限频会被用来刷房主广播（放大/耗电）
                val now = System.currentTimeMillis()
                if (now - lastRequestStateAt < 2_000) return
                lastRequestStateAt = now
                onRequestState?.invoke()?.let { broadcastState(it) }
            }
            else -> {
                // 加歌申请限频：知道口令的人能刷 request_add，
                // 800ms 内只放行一条，防房主审批队列被灌满
                if (event == "request_add") {
                    val now = System.currentTimeMillis()
                    if (now - lastRequestAddAt < 800) return
                    lastRequestAddAt = now
                }
                onEvent?.invoke(event, inner)
            }
        }
    }

    /**
     * Presence 名单统一构建：原始 role 记诊断（sawHostPresence）；
     * 自称 HOST 必须亮出与 pin/自身一致的房主公钥，否则按客人显示，
     * 防知道口令的人在成员名单里冒充房主。
     */
    private fun applyPresence(
        raw: List<RawMember>,
        presence: MutableMap<String, SceneTogetherMember>,
        replaceAll: Boolean,
        leaveKeys: List<String> = emptyList(),
    ) {
        if (raw.any { it.role == "HOST" }) sawHostPresence = true
        if (replaceAll) presence.clear()
        val expectedPub = TogetherHostAuth.expectedHostPubKey()
        for (m in raw) {
            val isHost = m.role == "HOST" &&
                expectedPub.isNotBlank() &&
                m.hostPub == expectedPub
            presence[m.key] = SceneTogetherMember(
                nickname = m.nickname.ifBlank { "成员" }.take(32),
                role = if (isHost) SceneTogetherRole.HOST
                    else SceneTogetherRole.GUEST,
                joinedAtMs = m.at,
                origin = "实时在线",
                presenceKey = m.key,
                candPub = m.candPub,
            )
        }
        for (k in leaveKeys) presence.remove(k)
        lastPresence = presence.toMap()
        onPresence?.invoke(presence.values.toList())
        maybeHostPush(presence)
    }

    /**
     * 房主见到有客人在线就主动推一份当前状态（限频 2 秒）：
     * 客人那次 request_state 若在房主断线/重连窗口里发丢，
     * 不用再等客人重发；房主重连后 presence 里有客人也会补推。
     */
    private fun maybeHostPush(presence: Map<String, SceneTogetherMember>) {
        if (currentRole != SceneTogetherRole.HOST || !isConnected) return
        if (presence.keys.none { it != ownPresenceKey }) return
        val now = System.currentTimeMillis()
        if (now - lastHostPushAt < 2_000) return
        lastHostPushAt = now
        onRequestState?.invoke()?.let { broadcastState(it) }
    }

    /**
     * 通用广播事件（聊天/表情/点歌申请等）。
     * 返回是否真写进了已连接的 socket：未连接/写失败返回 false，
     * 会话层据此进 outbox 待补发，绝不假装已送达。
     * 注意两条信令都无 ack，true 只代表已发出、不代表对方收到。
     */
    fun broadcastEvent(event: String, payload: JSONObject): Boolean =
        broadcastRaw(event, payload)

    private fun broadcastRaw(event: String, payload: JSONObject): Boolean {
        val ws = client ?: return false
        if (!isConnected) return false
        return runCatching {
            ws.sendText(
                if (activeTransport == Transport.SELF) {
                    JSONObject().apply {
                        put("type", "event"); put("event", event)
                        put("payload", payload)
                    }.toString()
                } else {
                    JSONObject().apply {
                        put("topic", topic); put("event", "broadcast")
                        put("payload", JSONObject().apply {
                            put("type", "broadcast"); put("event", event)
                            put("payload", payload)
                        })
                        put("ref", nextRef()); put("join_ref", joinRef)
                    }.toString()
                }
            )
        }.isSuccess
    }

    /** 房主广播当前播放状态快照；未连接时暂存，连上自动补发。 */
    fun broadcastState(room: SceneTogetherRoom) {
        // 只广播自己签名过的状态（公钥须与本机房主密钥一致）
        if (!TogetherHostAuth.isOwnHostRoom(room)) return
        if (client == null || !isConnected) {
            pendingRoom = room
            return
        }
        broadcastRaw("state", JSONObject().apply {
            put("link", SceneTogetherLink.encode(room))
            put("seq", room.syncSeq)
            put("rid", room.roomId)
            put("clockOffsetMs", clockOffsetMs)
        })
    }

    /**
     * 更新本机 Presence 身份（房主转移后新房主亮 HOST+新公钥）。
     * 自建走 presence_update；Supabase 重新 track 覆盖 metas。
     * 未连接返回 false（重连入房时会带最新身份，见 start 的 role
     * 由会话层在转移后以新 role 重新 start 或等重连）。
     */
    fun updatePresence(nickname: String, role: SceneTogetherRole): Boolean {
        val ws = client ?: return false
        if (!isConnected) return false
        currentRole = role
        currentNickname = nickname
        return runCatching {
            if (activeTransport == Transport.SELF) {
                ws.sendText(JSONObject().apply {
                    put("type", "presence_update")
                    put("nickname", nickname); put("role", role.name)
                    if (role == SceneTogetherRole.HOST) {
                        put("hostPub", TogetherHostAuth.expectedHostPubKey())
                        put("candPub", "")
                    } else {
                        put("candPub", TogetherHostAuth.candidatePubKey())
                    }
                }.toString())
            } else {
                trackPresence(ws, nickname, role, ownPresenceKey)
            }
        }.isSuccess
    }

    /**
     * 房主踢人（信令层）：自建后端断开目标并封禁本房重进；
     * Supabase 备用无服务端踢人，只靠会话层签名 kick 事件
     * 让诚实客户端自己退出。此处返回信令层是否已发出。
     */
    fun kickMember(presenceKey: String): Boolean {
        val ws = client ?: return false
        if (!isConnected || activeTransport != Transport.SELF) return false
        return runCatching {
            ws.sendText(JSONObject().apply {
                put("type", "kick"); put("key", presenceKey)
            }.toString())
        }.isSuccess
    }

    fun stop() {
        job?.cancel(); job = null
        client?.close(); client = null
        activeTransport = null
        pendingRoom = null
        lastPresence = emptyMap()
        currentRole = null
        joinConfirmed = false
        joinRef = ""
        ownPresenceKey = ""
        _state.value = RtState()
    }
}
