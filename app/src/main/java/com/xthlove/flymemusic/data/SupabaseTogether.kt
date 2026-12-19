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
 * 一起听 · Supabase Realtime 实时同步。
 *
 * 通道：wss://<project>.supabase.co/realtime/v1/websocket?apikey=<publishable>
 * Phoenix 协议（vsn=1.0.0 JSON）：topic = realtime:together:<6位口令>，
 * Broadcast 事件 state（房主播放状态快照）/ request_state（成员进房索取）/
 * chat·emoji（聊天）/ request_track（客人点歌）/ request_add（客人搜歌申请
 * 加歌，0.3.0 新增）/ request_result（房主审批结果回执，0.3.0 新增），
 * Presence track 维护实时成员名单。未知事件旧版直接忽略，新旧互通。
 * publishable key 为公开密钥，可入代码，
 * 设置里可改地址/密钥（Store 键 supabaseTogetherUrl / supabaseTogetherKey）。
 *
 * 无第三方 WebSocket 库：SSLSocket 手写 RFC6455 客户端帧（掩码/分片/心跳），
 * 断线指数退避重连；连不上时会话层回落官网 KV 短口令与长链接。
 * 协议已用脚本对真实项目自测：握手 101、broadcast 到达、presence 事件正常。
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

/** 最小 WebSocket 客户端（文本帧，客户端掩码，支持分片与 ping/pong）。 */
private class WsClient(
    private val host: String,
    private val port: Int,
    private val path: String,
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
                candidate.connect(InetSocketAddress(addr, port), 8_000)
                candidate.soTimeout = 15_000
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
        ssl.soTimeout = 15_000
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
     * connected 只在频道订阅被服务器确认（phx_reply ok）后才为 true；
     * detail 是最近一次诊断人话（断开原因/状态被拒原因），
     * 加入失败时会话层拿它拼「哪一步断了」，不再只报一句连不上。
     */
    data class RtState(
        val connected: Boolean = false,
        val status: String = "",
        val detail: String = "",
    )

    private val _state = MutableStateFlow(RtState())
    val state: StateFlow<RtState> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var client: WsClient? = null
    private var topic: String = ""
    // ref 由心跳线程、读线程（track）与业务线程（broadcast）并发取号，
    // 必须原子递增：撞号会让 phx_reply 对错请求、join 确认被误判。
    private val refSeq = AtomicInteger(0)

    @Volatile private var onStateRoom: ((SceneTogetherRoom) -> Unit)? = null
    @Volatile private var onPresence: ((List<SceneTogetherMember>) -> Unit)? = null
    @Volatile private var onRequestState: (() -> SceneTogetherRoom?)? = null
    @Volatile private var onEvent: ((String, JSONObject) -> Unit)? = null
    @Volatile private var pendingRoom: SceneTogetherRoom? = null
    /** 本机在 Presence 里的 key（会话层据此认出「我」那一行）。 */
    @Volatile var ownPresenceKey: String = ""
        private set
    @Volatile private var lastRequestStateAt: Long = 0
    @Volatile private var lastRequestAddAt: Long = 0
    @Volatile private var lastHostPushAt: Long = 0

    // ---- 本次 start 的诊断（加入流程拼失败原因用）----
    /** 频道订阅是否被服务器确认过（phx_reply ok）。 */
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
    @Volatile private var joinRef: String = ""
    @Volatile private var joinSentAt: Long = 0
    @Volatile private var lastInboundAt: Long = 0
    @Volatile private var pendingTrack: (() -> Unit)? = null

    val isConnected: Boolean get() = _state.value.connected

    /** 客人重复索取房主状态（加入等待期每 2.5 秒一次，防单次索取丢失）。 */
    fun requestState(): Boolean = broadcastRaw("request_state", JSONObject())

    /** 断开原因人话化：给用户看哪一步断，不甩英文异常。 */
    private fun humanize(e: Exception): String {
        val msg = e.message ?: ""
        return when {
            e is java.net.UnknownHostException ->
                "实时服务器域名解析失败（网络/DNS 问题）"
            e is java.net.SocketTimeoutException ->
                "连接实时服务器超时（网络太慢或被拦）"
            e is javax.net.ssl.SSLException ->
                "与实时服务器的 TLS 握手失败（证书或网络中间拦截）"
            msg.contains("401") || msg.contains("403") ->
                "实时服务器拒绝了连接（密钥无效或无权订阅该频道）"
            msg.contains("频道订阅被拒绝") -> msg
            msg.contains("订阅超时") -> msg
            msg.contains("心跳无回应") -> msg
            msg.contains("握手") -> "实时通道握手失败（$msg）"
            e is java.net.ConnectException ->
                "连不上实时服务器（网络不通或被防火墙拦）"
            else -> "实时通道断开（${e.javaClass.simpleName}）"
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
    ) {
        stop()
        this.onStateRoom = onStateRoom
        this.onPresence = onPresence
        this.onRequestState = onRequestState
        this.onEvent = onEvent
        currentRole = role
        joinConfirmed = false
        sawHostPresence = false
        lastStateDropReason = ""
        lastError = ""
        topic = "realtime:together:$code"
        val base = SupabaseTogetherConfig.url(store)
        val key = SupabaseTogetherConfig.key(store)
        // 只允许 https（wss）：配置被改成 http 时直接不连，不降级明文
        val uri = try { URI(base) } catch (e: Exception) { null }
        val host = uri?.takeIf { it.scheme.equals("https", ignoreCase = true) }?.host
        if (host.isNullOrBlank()) {
            _state.value = RtState(false, "实时通道地址不是 https，已拒绝连接")
            return
        }
        val port = if (uri.port > 0) uri.port else 443
        val path = "/realtime/v1/websocket?apikey=" +
            URLEncoder.encode(key, "UTF-8") + "&vsn=1.0.0"
        val presenceKey = "$nickname-${role.name}-${System.currentTimeMillis() % 100000}"
        ownPresenceKey = presenceKey
        job = scope.launch {
            var backoff = 1_000L
            while (isActive) {
                try {
                    _state.value = RtState(false, "实时通道连接中…", lastError)
                    val ws = WsClient(host, port, path)
                    client = ws
                    ws.connect()
                    // 只发 phx_join；等服务器 phx_reply ok 才算连上，
                    // 再 track Presence + 索取/补发状态（见 handle）。
                    // 旧版发完 join 就报「已连接」，订阅被拒也假装成功，
                    // 客人只能干等超时还不知道断在哪一步。
                    joinConfirmed = false
                    joinSentAt = System.currentTimeMillis()
                    lastInboundAt = joinSentAt
                    pendingTrack = {
                        trackPresence(ws, nickname, role, presenceKey)
                        if (role == SceneTogetherRole.GUEST) {
                            broadcastRaw("request_state", JSONObject())
                        }
                        pendingRoom?.let { broadcastState(it); pendingRoom = null }
                    }
                    joinChannel(ws, presenceKey)
                    _state.value = RtState(false, "频道订阅中…", lastError)
                    // 心跳 + 看门狗：25 秒发心跳；订阅 12 秒没确认、
                    // 或 65 秒没收到任何入站消息（NAT/切后台把 socket
                    // 悄悄掐了，read 会永远阻塞假装在线）就主动断开重连。
                    val heartbeat = launch {
                        var lastBeatAt = System.currentTimeMillis()
                        while (isActive) {
                            // 订阅未确认时 5 秒快查超时，确认后 10 秒
                            // 一醒即可（心跳 25 秒、假死判定 65 秒，
                            // 10 秒粒度足够），少唤醒一半
                            delay(if (joinConfirmed) 10_000 else 5_000)
                            val now = System.currentTimeMillis()
                            if (!joinConfirmed && now - joinSentAt > 12_000) {
                                lastError = "频道订阅超时（服务器没确认订阅）"
                                ws.close(); break
                            }
                            if (joinConfirmed && now - lastInboundAt > 65_000) {
                                lastError = "实时通道心跳无回应（连接已假死）"
                                ws.close(); break
                            }
                            if (now - lastBeatAt >= 25_000) {
                                lastBeatAt = now
                                val sent = runCatching {
                                    ws.sendText(
                                        JSONObject().apply {
                                            put("topic", "phoenix")
                                            put("event", "heartbeat")
                                            put("payload", JSONObject())
                                            put("ref", nextRef())
                                        }.toString()
                                    )
                                }.isSuccess
                                if (!sent) { ws.close(); break }
                            }
                        }
                    }
                    try {
                        val presence = mutableMapOf<String, SceneTogetherMember>()
                        while (isActive) {
                            val msg = JSONObject(ws.readText())
                            lastInboundAt = System.currentTimeMillis()
                            handle(msg, presence)
                            if (joinConfirmed) backoff = 1_000L
                        }
                    } finally {
                        heartbeat.cancel()
                    }
                } catch (e: Exception) {
                    if (!isActive) break
                    val reason = humanize(e)
                    // 看门狗主动断开时 lastError 已写明原因，优先用它
                    val detail = lastError.ifBlank { reason }
                    lastError = detail
                    joinConfirmed = false
                    _state.value = RtState(
                        false,
                        "$detail，${backoff / 1000} 秒后重连",
                        detail,
                    )
                    client?.close(); client = null
                    delay(backoff)
                    // 上限 15 秒：客人加入只等 20 秒，房主退避太久
                    // 会整段错过加入窗口
                    backoff = (backoff * 2).coerceAtMost(15_000L)
                }
            }
        }
    }

    private fun nextRef(): String = refSeq.incrementAndGet().toString()

    /**
     * 只发 phx_join 并记下 ref；确认回复在 handle 里处理。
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
                        }
                    })
                })
                put("ref", nextRef()); put("join_ref", joinRef)
            }.toString()
        )
    }

    private fun handle(msg: JSONObject, presence: MutableMap<String, SceneTogetherMember>) {
        when (msg.optString("event")) {
            "phx_reply" -> {
                // 只认 phx_join 那条回复；心跳/track 的回复忽略
                if (msg.optString("ref") != joinRef || joinConfirmed) return
                val payload = msg.optJSONObject("payload") ?: return
                if (payload.optString("status") == "ok") {
                    joinConfirmed = true
                    lastError = ""
                    _state.value = RtState(true, "实时同步已连接")
                    // 订阅确认后才 track + 索取/补发状态
                    val track = pendingTrack; pendingTrack = null
                    runCatching { track?.invoke() }
                } else {
                    val resp = payload.optJSONObject("response")
                    val why = resp?.optString("reason")?.ifBlank { null }
                        ?: resp?.toString()?.take(120)
                        ?: payload.optString("status")
                    lastError = "频道订阅被拒绝（$why）"
                    _state.value = RtState(false, lastError, lastError)
                    // 断开触发退避重连，原因保留在 lastError 给加入流程
                    client?.close()
                }
            }
            "phx_error", "phx_close" -> {
                lastError = "频道被服务器关闭（${msg.optString("event")}）"
                client?.close()
            }
            "broadcast" -> {
                val payload = msg.optJSONObject("payload") ?: return
                when (payload.optString("event")) {
                    "state" -> {
                        val inner = payload.optJSONObject("payload") ?: return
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
                        // 房间号必须与本频道一致、外层 seq 与快照一致、
                        // 且房主签名验得过，才交给会话层（pin 校验在会话层）。
                        // 拒绝原因记下来，加入失败时能说清是签名这一步断的。
                        val topicCode = topic.removePrefix("realtime:together:")
                        if (room.roomId != topicCode) {
                            lastStateDropReason =
                                "状态里的房间号与口令不一致（${room.roomId} ≠ $topicCode）"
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
                        if (payload.optString("event") == "request_add") {
                            val now = System.currentTimeMillis()
                            if (now - lastRequestAddAt < 800) return
                            lastRequestAddAt = now
                        }
                        val inner = payload.optJSONObject("payload") ?: JSONObject()
                        onEvent?.invoke(payload.optString("event"), inner)
                    }
                }
            }
            "presence_state" -> {
                presence.clear()
                noteRawPresence(msg.optJSONObject("payload"))
                mergePresence(msg.optJSONObject("payload"), presence)
                onPresence?.invoke(presence.values.toList())
                maybeHostPush(presence)
            }
            "presence_diff" -> {
                val payload = msg.optJSONObject("payload") ?: return
                noteRawPresence(payload.optJSONObject("joins"))
                mergePresence(payload.optJSONObject("joins"), presence)
                val leaves = payload.optJSONObject("leaves")
                if (leaves != null) {
                    val it = leaves.keys()
                    while (it.hasNext()) presence.remove(it.next())
                }
                onPresence?.invoke(presence.values.toList())
                maybeHostPush(presence)
            }
        }
    }

    /** 诊断用：Presence 原始 role 里有没有自称房主的人（不做 pin 降级）。 */
    private fun noteRawPresence(obj: JSONObject?) {
        if (obj == null) return
        val keys = obj.keys()
        while (keys.hasNext()) {
            val metas = obj.optJSONObject(keys.next())
                ?.optJSONArray("metas") ?: continue
            for (i in 0 until metas.length()) {
                if (metas.optJSONObject(i)?.optString("role") == "HOST") {
                    sawHostPresence = true
                }
            }
        }
    }

    /**
     * 房主见到有客人在线就主动推一份当前状态（限频 2 秒）：
     * 客人那次 request_state 若在房主断线/重连窗口里发丢，
     * 不用再等客人重发；房主重连后 presence_state 里有客人也会补推。
     */
    private fun maybeHostPush(presence: Map<String, SceneTogetherMember>) {
        if (currentRole != SceneTogetherRole.HOST || !isConnected) return
        if (presence.keys.none { it != ownPresenceKey }) return
        val now = System.currentTimeMillis()
        if (now - lastHostPushAt < 2_000) return
        lastHostPushAt = now
        onRequestState?.invoke()?.let { broadcastState(it) }
    }

    private fun mergePresence(
        obj: JSONObject?,
        presence: MutableMap<String, SceneTogetherMember>,
    ) {
        if (obj == null) return
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val metas = obj.optJSONObject(key)?.optJSONArray("metas") ?: continue
            if (metas.length() == 0) continue
            val meta = metas.optJSONObject(0) ?: continue
            val nickname = meta.optString("nickname").ifBlank { "成员" }.take(32)
            // 自称 HOST 必须亮出与 pin/自身一致的房主公钥，否则按客人显示，
            // 防知道口令的人在成员名单里冒充房主
            val expectedPub = TogetherHostAuth.expectedHostPubKey()
            val isHost = meta.optString("role") == "HOST" &&
                expectedPub.isNotBlank() &&
                meta.optString("hostPub") == expectedPub
            presence[key] = SceneTogetherMember(
                nickname = nickname,
                role = if (isHost) SceneTogetherRole.HOST
                    else SceneTogetherRole.GUEST,
                joinedAtMs = meta.optLong("at", System.currentTimeMillis()),
                origin = "实时在线",
                presenceKey = key,
            )
        }
    }

    /**
     * 通用广播事件（聊天/表情/点歌申请等）。
     * 返回是否真写进了已连接的 socket：未连接/写失败返回 false，
     * 会话层据此进 outbox 待补发，绝不假装已送达。
     * 注意 Phoenix broadcast 无 ack，true 只代表已发出、不代表对方收到。
     */
    fun broadcastEvent(event: String, payload: JSONObject): Boolean =
        broadcastRaw(event, payload)

    private fun broadcastRaw(event: String, payload: JSONObject): Boolean {
        val ws = client ?: return false
        if (!isConnected) return false
        return runCatching {
            ws.sendText(
                JSONObject().apply {
                    put("topic", topic); put("event", "broadcast")
                    put("payload", JSONObject().apply {
                        put("type", "broadcast"); put("event", event)
                        put("payload", payload)
                    })
                    put("ref", nextRef()); put("join_ref", joinRef)
                }.toString()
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
        })
    }

    fun stop() {
        job?.cancel(); job = null
        client?.close(); client = null
        pendingRoom = null
        pendingTrack = null
        currentRole = null
        joinConfirmed = false
        joinRef = ""
        ownPresenceKey = ""
        _state.value = RtState()
    }
}
