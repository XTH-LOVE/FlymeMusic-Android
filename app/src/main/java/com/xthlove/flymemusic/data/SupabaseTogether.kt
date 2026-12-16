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
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.coroutineContext

/**
 * 一起听 · Supabase Realtime 实时同步。
 *
 * 通道：wss://<project>.supabase.co/realtime/v1/websocket?apikey=<publishable>
 * Phoenix 协议（vsn=1.0.0 JSON）：topic = realtime:together:<6位口令>，
 * Broadcast 事件 state（房主播放状态快照）/ request_state（成员进房索取），
 * Presence track 维护实时成员名单。publishable key 为公开密钥，可入代码，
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
private class WsClient(private val host: String, private val path: String) {
    private var socket: Socket? = null
    private var input: BufferedInputStream? = null
    private val sendLock = Any()
    private val random = SecureRandom()

    fun connect() {
        val raw = Socket(host, 443).apply { soTimeout = 15_000; tcpNoDelay = true }
        val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
            .createSocket(raw, host, 443, true)
        ssl.soTimeout = 15_000
        socket = ssl
        input = BufferedInputStream(ssl.getInputStream())
        val keyBytes = ByteArray(16).also { random.nextBytes(it) }
        val key = Base64.getEncoder().encodeToString(keyBytes)
        val req = "GET $path HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\n" +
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
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                val e = readFully(2); len = ((e[0].toInt() and 0xFF) shl 8 or (e[1].toInt() and 0xFF)).toLong()
            } else if (len == 127L) {
                len = readFully(8).fold(0L) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF).toLong() }
            }
            if (len > 4_000_000) throw IllegalStateException("消息过大")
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
    data class RtState(val connected: Boolean = false, val status: String = "")

    private val _state = MutableStateFlow(RtState())
    val state: StateFlow<RtState> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var client: WsClient? = null
    private var topic: String = ""
    private var refSeq = 0

    @Volatile private var onStateRoom: ((SceneTogetherRoom) -> Unit)? = null
    @Volatile private var onPresence: ((List<SceneTogetherMember>) -> Unit)? = null
    @Volatile private var onRequestState: (() -> SceneTogetherRoom?)? = null
    @Volatile private var onEvent: ((String, JSONObject) -> Unit)? = null
    @Volatile private var pendingRoom: SceneTogetherRoom? = null

    val isConnected: Boolean get() = _state.value.connected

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
        topic = "realtime:together:$code"
        val base = SupabaseTogetherConfig.url(store)
        val key = SupabaseTogetherConfig.key(store)
        val host = base.removePrefix("https://").removePrefix("http://")
            .substringBefore('/').substringBefore(':')
        val path = "/realtime/v1/websocket?apikey=$key&vsn=1.0.0"
        val presenceKey = "$nickname-${role.name}-${System.currentTimeMillis() % 100000}"
        job = scope.launch {
            var backoff = 1_000L
            while (isActive) {
                try {
                    _state.value = RtState(false, "实时通道连接中…")
                    val ws = WsClient(host, path)
                    client = ws
                    ws.connect()
                    joinChannel(ws, nickname, role, presenceKey)
                    _state.value = RtState(true, "实时同步已连接")
                    backoff = 1_000L
                    // 进房即索取房主当前状态（成员）；房主收到 request_state 会回广播
                    if (role == SceneTogetherRole.GUEST) broadcastRaw("request_state", JSONObject())
                    pendingRoom?.let { broadcastState(it); pendingRoom = null }
                    val heartbeat = launch {
                        while (isActive) {
                            delay(25_000)
                            runCatching {
                                ws.sendText(
                                    JSONObject().apply {
                                        put("topic", "phoenix"); put("event", "heartbeat")
                                        put("payload", JSONObject()); put("ref", nextRef())
                                    }.toString()
                                )
                            }
                        }
                    }
                    try {
                        val presence = mutableMapOf<String, SceneTogetherMember>()
                        while (isActive) {
                            val msg = JSONObject(ws.readText())
                            handle(msg, presence)
                        }
                    } finally {
                        heartbeat.cancel()
                    }
                } catch (e: Exception) {
                    if (!isActive) break
                    _state.value = RtState(false, "实时通道断开，${backoff / 1000} 秒后重连")
                    client?.close(); client = null
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(30_000L)
                }
            }
        }
    }

    private fun nextRef(): String = (++refSeq).toString()

    private fun joinChannel(
        ws: WsClient, nickname: String, role: SceneTogetherRole, presenceKey: String,
    ) {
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
                put("ref", nextRef()); put("join_ref", "1")
            }.toString()
        )
        ws.sendText(
            JSONObject().apply {
                put("topic", topic); put("event", "presence")
                put("payload", JSONObject().apply {
                    put("event", "track")
                    put("payload", JSONObject().apply {
                        put("nickname", nickname); put("role", role.name)
                        put("at", System.currentTimeMillis())
                    })
                })
                put("ref", nextRef()); put("join_ref", "1")
            }.toString()
        )
    }

    private fun handle(msg: JSONObject, presence: MutableMap<String, SceneTogetherMember>) {
        when (msg.optString("event")) {
            "broadcast" -> {
                val payload = msg.optJSONObject("payload") ?: return
                when (payload.optString("event")) {
                    "state" -> {
                        val inner = payload.optJSONObject("payload") ?: return
                        val link = inner.optString("link")
                        if (link.isNotBlank()) {
                            SceneTogetherLink.decode(link)?.let { onStateRoom?.invoke(it) }
                        }
                    }
                    "request_state" -> {
                        onRequestState?.invoke()?.let { broadcastState(it) }
                    }
                    else -> {
                        val inner = payload.optJSONObject("payload") ?: JSONObject()
                        onEvent?.invoke(payload.optString("event"), inner)
                    }
                }
            }
            "presence_state" -> {
                presence.clear()
                mergePresence(msg.optJSONObject("payload"), presence)
                onPresence?.invoke(presence.values.toList())
            }
            "presence_diff" -> {
                val payload = msg.optJSONObject("payload") ?: return
                mergePresence(payload.optJSONObject("joins"), presence)
                val leaves = payload.optJSONObject("leaves")
                if (leaves != null) {
                    val it = leaves.keys()
                    while (it.hasNext()) presence.remove(it.next())
                }
                onPresence?.invoke(presence.values.toList())
            }
        }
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
            val nickname = meta.optString("nickname").ifBlank { "成员" }
            presence[key] = SceneTogetherMember(
                nickname = nickname,
                role = if (meta.optString("role") == "HOST") SceneTogetherRole.HOST
                    else SceneTogetherRole.GUEST,
                joinedAtMs = meta.optLong("at", System.currentTimeMillis()),
                origin = "实时在线",
            )
        }
    }

    /** 通用广播事件（聊天/表情/点歌申请等）。 */
    fun broadcastEvent(event: String, payload: JSONObject) = broadcastRaw(event, payload)

    private fun broadcastRaw(event: String, payload: JSONObject) {
        val ws = client ?: return
        runCatching {
            ws.sendText(
                JSONObject().apply {
                    put("topic", topic); put("event", "broadcast")
                    put("payload", JSONObject().apply {
                        put("type", "broadcast"); put("event", event)
                        put("payload", payload)
                    })
                    put("ref", nextRef()); put("join_ref", "1")
                }.toString()
            )
        }
    }

    /** 房主广播当前播放状态快照；未连接时暂存，连上自动补发。 */
    fun broadcastState(room: SceneTogetherRoom) {
        if (client == null || !isConnected) {
            pendingRoom = room
            return
        }
        broadcastRaw("state", JSONObject().apply {
            put("link", SceneTogetherLink.encode(room))
            put("seq", room.syncSeq)
        })
    }

    fun stop() {
        job?.cancel(); job = null
        client?.close(); client = null
        pendingRoom = null
        _state.value = RtState()
    }
}
