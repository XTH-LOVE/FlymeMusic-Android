package com.xthlove.flymemusic.data

import com.xthlove.flymemusic.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import kotlin.random.Random

/**
 * 10. 一起听 · 完整房间模式（无自有服务器）。
 *
 * 房间状态 = 一份可编码的同步快照：
 * 房间号 + 房间名 + 房主昵称 + 同步序号 seq + 队列 + 当前下标 +
 * 锚点时刻（墙钟）+ 锚点处进度 + 播放/暂停状态。
 * 载体（同一份快照）：
 * - 短口令 [SceneTogetherShortCode]：6 位字母数字，快照存官网
 *   Cloudflare（/api/together），输入短口令即可加入，成员还会
 *   自动轮询房主同步更新，不用反复粘贴；
 * - 链接 [SceneTogetherLink]：JSON→GZIP→Base64Url，带完整歌名/封面；
 * - 长口令 [SceneTogetherCode]：紧凑二进制→Base32，短口令服务
 *   不可用时的离线兜底（旧长链接/长口令照常兼容解析）。
 *
 * 同步模型：加入方按「现在-锚点」推算应播位置并跳过去，
 * 之后每 2 秒漂移校正（>1.5 秒 seek、下标不同切歌）。
 * 房主暂停/切歌后点房主控制按钮（或「生成同步更新」），
 * seq+1 的新链接/口令发给成员，成员粘贴即跟随（同房间号识别）。
 *
 * 精度限制（如实，也写在页面上）：
 * - 无实时通道：房主动作不会自动到达成员，必须发新链接/口令；
 *   成员列表是本地登记，不是实时在线名单（见 [SceneTogetherMember]）。
 * - 双方时钟差直接变成进度差；校正粒度约 1.5 秒，非毫秒同步。
 * - 时长未知的歌无法跨曲推算；本地歌对方没文件，建房时剔除。
 */
data class SceneTogetherRoom(
    val tracks: List<Track>,
    val startIndex: Int,
    /** 锚点墙钟毫秒：positionMs 是这一时刻的进度。 */
    val anchorAtMs: Long,
    val positionMs: Long,
    val playing: Boolean,
    val hostName: String = "",
    /** 房间号（建房生成，同步更新不变；旧版链接为空）。 */
    val roomId: String = "",
    val roomName: String = "",
    /** 同步序号：房主每次生成更新 +1，成员据此判断新旧。 */
    val syncSeq: Int = 1,
    /** 建房时因本地文件被剔除的歌曲数（仅本机提示，不进编码）。 */
    val droppedLocal: Int = 0,
)

enum class SceneTogetherRole { HOST, GUEST }

/**
 * 成员（本地登记，非实时在线）：无服务器时本机只能知道
 * 「房主昵称（链接/口令携带）+ 我自己 + 手动登记的人」。
 * origin 标明来源，页面明说不是实时在线名单。
 */
data class SceneTogetherMember(
    val nickname: String,
    val role: SceneTogetherRole,
    val joinedAtMs: Long,
    /** 本机（我）/ 链接携带 / 本地登记 */
    val origin: String,
)

object SceneTogetherLink {
    const val SCHEME = "flymemusic"
    const val HOST = "together"
    const val MAX_TRACKS = 50
    private const val VERSION = 2

    fun newRoomId(): String =
        (1..6).map { "ABCDEFGHJKMNPQRSTUVWXYZ23456789"[Random.nextInt(31)] }
            .joinToString("")

    /**
     * 从当前播放状态生成房间快照。传 [base] 时保留房间号/房间名/房主，
     * seq 在 base 基础上 +1（房主同步更新）；不传则视为新房间 seq=1。
     */
    fun roomFromPlayer(
        player: PlayerController,
        hostName: String = "",
        roomName: String = "",
        base: SceneTogetherRoom? = null,
    ): SceneTogetherRoom? {
        val s = player.state.value
        if (s.queue.isEmpty() || s.current == null) return null
        val shareable = s.queue.filter { it.source != "local" && it.localUri.isBlank() }
        if (shareable.isEmpty()) return null
        val capped = shareable.take(MAX_TRACKS)
        val idx = capped.indexOfFirst { it.key == s.current.key }
        return SceneTogetherRoom(
            tracks = capped,
            startIndex = if (idx >= 0) idx else 0,
            anchorAtMs = System.currentTimeMillis(),
            positionMs = if (idx >= 0) player.currentPositionMs() else 0L,
            playing = s.isPlaying && idx >= 0,
            hostName = hostName.ifBlank { base?.hostName ?: "" },
            roomId = base?.roomId?.ifBlank { newRoomId() } ?: newRoomId(),
            roomName = roomName.ifBlank { base?.roomName ?: "" },
            syncSeq = (base?.syncSeq ?: 0) + 1,
            droppedLocal = s.queue.size - shareable.size,
        )
    }

    fun encode(room: SceneTogetherRoom): String {
        val json = JSONObject().apply {
            put("v", VERSION)
            put("rid", room.roomId); put("rname", room.roomName)
            put("seq", room.syncSeq)
            put("i", room.startIndex)
            put("at", room.anchorAtMs)
            put("pos", room.positionMs)
            put("play", room.playing)
            if (room.hostName.isNotBlank()) put("host", room.hostName)
            put("tracks", JSONArray(room.tracks.map { t ->
                t.copy(extra = "", localUri = "").toJson()
            }))
        }
        val bytes = ByteArrayOutputStream().also { bos ->
            GZIPOutputStream(bos).use { it.write(json.toString().toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        return "$SCHEME://$HOST?d=$payload"
    }

    /** 解析链接（兼容 v1 旧链接）或裸 payload；失败返回 null。 */
    fun decode(text: String): SceneTogetherRoom? { return try {
        val payload = extractPayload(text.trim()) ?: return null
        val bytes = Base64.getUrlDecoder().decode(payload)
        val jsonText = GZIPInputStream(ByteArrayInputStream(bytes))
            .readBytes().toString(Charsets.UTF_8)
        val o = JSONObject(jsonText)
        if (o.optInt("v") !in 1..VERSION) return null
        val arr = o.optJSONArray("tracks") ?: return null
        val tracks = (0 until arr.length()).map { Track.fromJson(arr.getJSONObject(it)) }
            .filter { it.id.isNotBlank() && it.name.isNotBlank() && it.source != "local" }
            .take(MAX_TRACKS)
        if (tracks.isEmpty()) return null
        SceneTogetherRoom(
            tracks = tracks,
            startIndex = o.optInt("i").coerceIn(0, tracks.lastIndex),
            anchorAtMs = o.optLong("at"),
            positionMs = o.optLong("pos").coerceAtLeast(0),
            playing = o.optBoolean("play", true),
            hostName = o.optString("host"),
            roomId = o.optString("rid"),
            roomName = o.optString("rname"),
            syncSeq = o.optInt("seq", 1).coerceAtLeast(1),
        )
    } catch (e: Exception) {
        null
    } }

    private fun extractPayload(text: String): String? {
        if (text.isBlank()) return null
        val dIdx = text.indexOf("d=")
        val raw = if (dIdx >= 0) text.substring(dIdx + 2) else text
        val payload = raw.takeWhile { it.isLetterOrDigit() || it == '-' || it == '_' || it == '=' }
        return payload.takeIf { it.length >= 16 }
    }

    /** 推算 [nowMs] 应播到的 (下标, 进度ms)；口径见文件头注释。 */
    fun expectedAt(room: SceneTogetherRoom, nowMs: Long): Pair<Int, Long> {
        var index = room.startIndex.coerceIn(0, room.tracks.lastIndex)
        var pos = room.positionMs.coerceAtLeast(0)
        if (!room.playing) return index to pos
        var elapsed = (nowMs - room.anchorAtMs).coerceAtLeast(0)
        while (true) {
            val dur = room.tracks[index].durationMs
            if (dur <= 0) return index to (pos + elapsed)
            val remainInTrack = dur - pos
            if (elapsed < remainInTrack) return index to (pos + elapsed)
            elapsed -= remainInTrack
            if (index >= room.tracks.lastIndex) return index to dur
            index += 1
            pos = 0
        }
    }
}

/**
 * 口令编解码：紧凑二进制 + Crockford Base32（避开易混字符，
 * 输入时 O→0、I/L→1 自动纠正），4 字符一组，带 1 字节校验和。
 * 只编码音源+id+时长，歌名/封面加入时由 [hydrate] 联网补全；
 * 补全失败仍可播（显示歌曲 id），不假装有歌名。
 */
object SceneTogetherCode {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private val SOURCES = listOf(
        "netease", "qq", "joox", "kugou", "kuwo", "migu", "soda", "bilibili", "fivesing",
    )

    fun encode(room: SceneTogetherRoom): String {
        val out = ByteArrayOutputStream()
        fun varLong(v0: Long) {
            var v = v0
            while (true) {
                val b = (v and 0x7F).toInt()
                v = v ushr 7
                if (v == 0L) { out.write(b); break } else out.write(b or 0x80)
            }
        }
        fun text(s: String, maxBytes: Int) {
            val bytes = s.toByteArray(Charsets.UTF_8).take(maxBytes).toByteArray()
            out.write(bytes.size); out.write(bytes)
        }
        out.write('F'.code); out.write('T'.code); out.write(2)
        text(room.roomId, 12)
        varLong(room.syncSeq.toLong())
        varLong(room.anchorAtMs / 1000)
        varLong(room.positionMs)
        out.write(room.startIndex.coerceIn(0, 255))
        out.write(if (room.playing) 1 else 0)
        text(room.hostName, 24)
        text(room.roomName, 36)
        val tracks = room.tracks.take(SceneTogetherLink.MAX_TRACKS)
        out.write(tracks.size)
        for (t in tracks) {
            val srcIdx = SOURCES.indexOf(t.source)
            out.write(if (srcIdx >= 0) srcIdx else 255)
            if (srcIdx < 0) text(t.source, 16)
            val numericId = t.id.toLongOrNull()
            if (t.source == "netease" && numericId != null) {
                out.write(1); varLong(numericId)
            } else {
                out.write(0); text(t.id, 64)
            }
            varLong((t.durationMs / 1000).coerceAtLeast(0))
        }
        val body = out.toByteArray()
        val checksum = body.fold(0) { acc, b -> (acc + b.toInt()) and 0xFF }
        val full = body + checksum.toByte()
        return base32Encode(full).chunked(4).joinToString("-")
    }

    fun decode(text: String): SceneTogetherRoom? { return try {
        val cleaned = text.uppercase()
            .filter { it.isLetterOrDigit() }
            .map { when (it) { 'O' -> '0'; 'I', 'L' -> '1'; else -> it } }
            .joinToString("")
        // 允许带 FT 前缀文案时从口令本体开始找：本体以固定魔数开头，
        // 这里要求整段就是口令（页面粘贴框已单独收口令）。
        if (cleaned.length < 20) return null
        val full = base32Decode(cleaned) ?: return null
        if (full.size < 10) return null
        val body = full.copyOf(full.size - 1)
        val checksum = body.fold(0) { acc, b -> (acc + b.toInt()) and 0xFF }
        if (checksum != (full.last().toInt() and 0xFF)) return null
        val input = ByteArrayInputStream(body)
        fun readByte(): Int = input.read().also { if (it < 0) throw IllegalStateException() }
        fun varLong(): Long {
            var result = 0L; var shift = 0
            while (true) {
                val b = readByte()
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
                if (shift > 63) throw IllegalStateException()
            }
        }
        fun text(): String {
            val len = readByte()
            val buf = ByteArray(len)
            if (input.read(buf) != len) throw IllegalStateException()
            return buf.toString(Charsets.UTF_8)
        }
        if (readByte() != 'F'.code || readByte() != 'T'.code || readByte() != 2) return null
        val roomId = text()
        val seq = varLong().toInt()
        val anchorAtMs = varLong() * 1000
        val positionMs = varLong()
        val startIndex = readByte()
        val playing = readByte() == 1
        val hostName = text()
        val roomName = text()
        val count = readByte()
        if (count <= 0 || count > SceneTogetherLink.MAX_TRACKS) return null
        val tracks = (0 until count).map {
            val srcByte = readByte()
            val source = if (srcByte == 255) text()
                else SOURCES.getOrNull(srcByte) ?: throw IllegalStateException()
            val id = if (readByte() == 1) varLong().toString() else text()
            val durationMs = varLong() * 1000
            Track(
                id = id, name = "歌曲 $id", artists = emptyList(), album = "",
                source = source, durationMs = durationMs,
            )
        }
        SceneTogetherRoom(
            tracks = tracks,
            startIndex = startIndex.coerceIn(0, tracks.lastIndex),
            anchorAtMs = anchorAtMs, positionMs = positionMs, playing = playing,
            hostName = hostName, roomId = roomId, roomName = roomName,
            syncSeq = seq.coerceAtLeast(1),
        )
    } catch (e: Exception) {
        null
    } }

    /** 统一入口：先按链接解析，再按口令解析。 */
    fun decodeAny(text: String): SceneTogetherRoom? =
        SceneTogetherLink.decode(text) ?: decode(text)

    /**
     * 口令加入后补全歌名/封面/时长：网易云走官方 song/detail 批量接口；
     * 其他音源保持 id 占位（播放走既有解析链）。失败返回原房间，不挡加入。
     */
    suspend fun hydrate(room: SceneTogetherRoom): SceneTogetherRoom {
        val neteaseIds = room.tracks.filter { it.source == "netease" }.map { it.id }
        if (neteaseIds.isEmpty()) return room
        return try {
            val idsParam = neteaseIds.joinToString(",", "[", "]")
            val text = Http.get(
                "https://music.163.com/api/song/detail?ids=" + Http.enc(idsParam),
                mapOf("Referer" to "https://music.163.com",
                    "Cookie" to "os=pc; appver=2.9.7; mode=31"),
            )
            val songs = JSONObject(text).optJSONArray("songs") ?: return room
            val api = NeteaseApi()
            val byId = (0 until songs.length())
                .map { api.parseSong(songs.getJSONObject(it)) }
                .associateBy { it.id }
            room.copy(tracks = room.tracks.map { t ->
                byId[t.id]?.takeIf { t.source == "netease" } ?: t
            })
        } catch (e: Exception) {
            room
        }
    }

    private fun base32Encode(bytes: ByteArray): String {
        val sb = StringBuilder()
        var buffer = 0; var bits = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF); bits += 8
            while (bits >= 5) {
                bits -= 5
                sb.append(ALPHABET[(buffer ushr bits) and 0x1F])
            }
        }
        if (bits > 0) sb.append(ALPHABET[(buffer shl (5 - bits)) and 0x1F])
        return sb.toString()
    }

    private fun base32Decode(text: String): ByteArray? {
        val out = ByteArrayOutputStream()
        var buffer = 0; var bits = 0
        for (ch in text) {
            val v = ALPHABET.indexOf(ch)
            if (v < 0) return null
            buffer = (buffer shl 5) or v; bits += 5
            if (bits >= 8) {
                bits -= 8
                out.write((buffer ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }
}


/**
 * 短口令：6 位字母数字。房间快照（链接 payload）存官网 Cloudflare
 * Pages 的 /api/together（KV，24 小时过期），对方输入 6 位口令
 * 即可加入；房主同步更新写回同一口令，成员自动轮询跟随。
 * 服务不可用（未绑 KV/断网）返回 null，页面回落长链接/长口令。
 */
object SceneTogetherShortCode {
    const val API = "https://flyme-music-android.pages.dev/api/together"
    private val CODE_RE = Regex("^[A-Z0-9]{6}$")

    /** 归一化用户输入：去空格横线、大写、易混字符纠正；非 6 位返回空。 */
    fun normalize(text: String): String {
        val cleaned = text.uppercase().filter { it.isLetterOrDigit() }
            .map { when (it) { 'O' -> '0'; 'I', 'L' -> '1'; else -> it } }
            .joinToString("")
        return if (CODE_RE.matches(cleaned)) cleaned else ""
    }

    fun isShortCode(text: String): Boolean = normalize(text).isNotEmpty()

    /** 发布/更新快照，返回 6 位口令；传 existingCode 时写回同一口令。 */
    suspend fun publish(room: SceneTogetherRoom, existingCode: String = ""): String? {
        return try {
            val body = JSONObject().apply {
                put("payload", SceneTogetherLink.encode(room))
                if (existingCode.isNotBlank()) put("code", existingCode)
            }
            val resp = Http.postJson(API, body.toString(), timeoutMs = 12_000)
            val code = JSONObject(resp).optString("code").uppercase()
            code.takeIf { CODE_RE.matches(it) }
        } catch (e: Exception) {
            null
        }
    }

    /** 按短口令取房间快照；口令不存在/过期/服务不可用返回 null。 */
    suspend fun fetch(code: String): SceneTogetherRoom? {
        val normalized = normalize(code)
        if (normalized.isEmpty()) return null
        return try {
            val resp = Http.get("$API?code=$normalized", timeoutMs = 12_000)
            val payload = JSONObject(resp).optString("payload")
            if (payload.isBlank()) null else SceneTogetherLink.decode(payload)
        } catch (e: Exception) {
            null
        }
    }
}

/** 成员本地登记的持久化（按房间号存 Store，不改 Store.kt）。 */
object SceneTogetherMembersStore {
    private fun key(roomId: String) = "sceneTogetherMembers:$roomId"

    fun load(store: Store, roomId: String): List<SceneTogetherMember> {
        if (roomId.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(store.getString(key(roomId), "[]"))
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                SceneTogetherMember(
                    nickname = o.optString("n"),
                    role = if (o.optString("r") == "HOST") SceneTogetherRole.HOST
                        else SceneTogetherRole.GUEST,
                    joinedAtMs = o.optLong("at"),
                    origin = o.optString("o", "本地登记"),
                )
            }.filter { it.nickname.isNotBlank() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun save(store: Store, roomId: String, members: List<SceneTogetherMember>) {
        if (roomId.isBlank()) return
        val arr = JSONArray(members.map { m ->
            JSONObject().apply {
                put("n", m.nickname); put("r", m.role.name)
                put("at", m.joinedAtMs); put("o", m.origin)
            }
        })
        store.putString(key(roomId), arr.toString())
    }
}

/**
 * 一起听会话（单例，完整房间状态）。静默共听等其他功能直接读
 * [state]：room/role/members/silent/lastSyncSeq 即共听状态，
 * 不要另建一套。离开页面会话继续（客人漂移校正），退出房间才停。
 */
data class TogetherChatMsg(
    val nickname: String, val text: String, val atMs: Long, val mine: Boolean = false,
)

data class TogetherRequest(
    val nickname: String, val trackIndex: Int, val trackName: String, val atMs: Long,
)

object SceneTogetherSession {
    data class State(
        val room: SceneTogetherRoom? = null,
        val role: SceneTogetherRole? = null,
        val myNickname: String = "",
        val members: List<SceneTogetherMember> = emptyList(),
        val joinedAtMs: Long = 0,
        val lastDriftMs: Long = 0,
        val corrections: Int = 0,
        val status: String = "",
        /** 静默共听：照常校正同步，但不更新状态文案、不打扰（页面据此不弹提示）。 */
        val silent: Boolean = false,
        /** 6 位短口令（Supabase 实时房间 / 官网存快照）；空表示只用长链接/长口令。 */
        val shortCode: String = "",
        /** Supabase Realtime 是否已连接（实时同步中）。 */
        val realtime: Boolean = false,
        val realtimeStatus: String = "",
        /** 房间聊天/表情（实时广播，本地保留最近 100 条）。 */
        val chat: List<TogetherChatMsg> = emptyList(),
        /** 成员点歌/切歌申请（房主可见，可一键播放）。 */
        val requests: List<TogetherRequest> = emptyList(),
    ) {
        val isInRoom: Boolean get() = room != null
        val isHost: Boolean get() = role == SceneTogetherRole.HOST
        val roomId: String get() = room?.roomId ?: ""
        val lastSyncSeq: Int get() = room?.syncSeq ?: 0
    }

    enum class HostAction { TOGGLE, PAUSE, RESUME, NEXT, PREVIOUS }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var hostWatchJob: Job? = null
    private var storeRef: Store? = null
    private var playerRef: PlayerController? = null

    /** 页面进房前注入 Store（Supabase 配置读取）；可重复调用。 */
    fun attachStore(store: Store) { storeRef = store }

    /** 启动 Supabase 实时通道（失败自动重连，会话层另有 KV/长链接兜底）。 */
    private fun startRealtime(code: String, nickname: String, role: SceneTogetherRole) {
        if (code.isBlank()) return
        TogetherRealtime.start(
            store = storeRef, code = code, nickname = nickname, role = role,
            onStateRoom = { room ->
                scope.launch {
                    val cur = _state.value
                    if (cur.role == SceneTogetherRole.GUEST &&
                        room.syncSeq > cur.lastSyncSeq
                    ) {
                        playerRef?.let { applySyncUpdate(it, room) }
                    }
                }
            },
            onPresence = { online ->
                scope.launch {
                    val cur = _state.value
                    if (cur.room == null || online.isEmpty()) return@launch
                    val local = cur.members.filter { it.origin == "本地登记" }
                    _state.value = cur.copy(
                        members = online.sortedBy {
                            if (it.role == SceneTogetherRole.HOST) 0 else 1
                        } + local,
                    )
                }
            },
            onRequestState = {
                if (_state.value.isHost) _state.value.room else null
            },
            onEvent = { event, payload ->
                scope.launch { handleRoomEvent(event, payload) }
            },
        )
        scope.launch {
            TogetherRealtime.state.collect { rt ->
                val cur = _state.value
                if (cur.room != null) {
                    _state.value = cur.copy(
                        realtime = rt.connected, realtimeStatus = rt.status)
                }
            }
        }
    }

    /** 房主监听本地播放变化（切歌/暂停/继续）自动实时广播。 */
    private fun startHostWatch(player: PlayerController) {
        hostWatchJob?.cancel()
        hostWatchJob = scope.launch {
            var lastKey = player.state.value.current?.key
            var lastPlaying = player.state.value.isPlaying
            while (true) {
                delay(1_500)
                if (!_state.value.isHost) break
                val s = player.state.value
                if (s.current?.key != lastKey || s.isPlaying != lastPlaying) {
                    lastKey = s.current?.key; lastPlaying = s.isPlaying
                    if (!s.loading) hostSync(player)
                }
            }
        }
    }

    /** 创建房间（房主）：以当前队列建房，返回房间快照供生成链接/口令。 */
    fun createAsHost(
        player: PlayerController,
        nickname: String,
        roomName: String,
    ): SceneTogetherRoom? {
        val room = SceneTogetherLink.roomFromPlayer(player, nickname, roomName)
            ?: return null
        job?.cancel(); job = null
        val me = SceneTogetherMember(
            nickname.ifBlank { "房主" }, SceneTogetherRole.HOST,
            System.currentTimeMillis(), "本机（我）")
        playerRef = player
        _state.value = State(
            room = room, role = SceneTogetherRole.HOST,
            myNickname = me.nickname, members = listOf(me),
            joinedAtMs = System.currentTimeMillis(),
            status = "房间已创建，把短口令发给朋友",
            silent = _state.value.silent,
            shortCode = room.roomId,
        )
        startRealtime(room.roomId, me.nickname, SceneTogetherRole.HOST)
        TogetherRealtime.broadcastState(room)
        startHostWatch(player)
        return room
    }

    /**
     * 房主生成同步更新：按当前播放状态刷新快照（seq+1）。
     * 房主在播放页手动暂停/切歌后回本页点「生成同步更新」也走这里。
     */
    fun hostSync(player: PlayerController): SceneTogetherRoom? {
        val cur = _state.value
        if (!cur.isHost) return null
        val room = SceneTogetherLink.roomFromPlayer(
            player, cur.myNickname, cur.room?.roomName ?: "", base = cur.room,
        ) ?: return null
        _state.value = cur.copy(
            room = room,
            status = if (cur.silent) cur.status
                else "已同步 #${room.syncSeq}（实时广播给成员）",
        )
        TogetherRealtime.broadcastState(room)
        return room
    }

    fun setShortCode(code: String) {
        if (code.isNotBlank()) _state.value = _state.value.copy(shortCode = code)
    }

    /**
     * 房主控制：执行暂停/继续/切歌，等播放状态落定后生成同步更新。
     * 返回新快照（页面据此刷新链接/口令）；非房主返回 null。
     */
    suspend fun hostControl(
        player: PlayerController,
        action: HostAction,
    ): SceneTogetherRoom? {
        if (!_state.value.isHost) return null
        val beforeKey = player.state.value.current?.key
        when (action) {
            HostAction.TOGGLE -> player.togglePlay()
            HostAction.PAUSE -> player.pause()
            HostAction.RESUME -> if (!player.state.value.isPlaying) player.togglePlay()
            HostAction.NEXT -> player.next()
            HostAction.PREVIOUS -> player.previous()
        }
        // 等状态落定：切歌等曲目变化，暂停/继续等 isPlaying 变化，最多 3 秒
        var waited = 0L
        while (waited < 3_000) {
            val s = player.state.value
            val settled = when (action) {
                HostAction.NEXT, HostAction.PREVIOUS ->
                    s.current?.key != beforeKey && !s.loading
                HostAction.PAUSE -> !s.isPlaying
                HostAction.RESUME -> s.isPlaying
                HostAction.TOGGLE -> true
            }
            if (settled) break
            delay(150); waited += 150
        }
        return hostSync(player)
    }

    /** 加入房间（客人）：对齐进度播放并启动漂移校正。 */
    fun join(player: PlayerController, room: SceneTogetherRoom, nickname: String, shortCode: String = "") {
        val silent = _state.value.silent
        job?.cancel(); job = null
        val now = System.currentTimeMillis()
        val me = SceneTogetherMember(
            nickname.ifBlank { "我" }, SceneTogetherRole.GUEST, now, "本机（我）")
        val host = SceneTogetherMember(
            room.hostName.ifBlank { "房主" }, SceneTogetherRole.HOST,
            room.anchorAtMs, "链接携带")
        playerRef = player
        _state.value = State(
            room = room, role = SceneTogetherRole.GUEST,
            myNickname = me.nickname, members = listOf(host, me),
            joinedAtMs = now, silent = silent,
            shortCode = shortCode.ifBlank { room.roomId },
            status = "已加入，正在与房主进度对齐",
        )
        startRealtime(
            shortCode.ifBlank { room.roomId }, me.nickname, SceneTogetherRole.GUEST)
        startGuestSync(player, room)
    }

    /**
     * 仅凭 6 位口令经 Supabase 实时通道加入：进频道索取房主状态，
     * 最多等 8 秒；超时/连不上返回 false，页面回落官网 KV 快照。
     */
    suspend fun joinByCode(
        player: PlayerController, code: String, nickname: String,
    ): Boolean {
        val normalized = SceneTogetherShortCode.normalize(code)
        if (normalized.isEmpty()) return false
        playerRef = player
        val received = kotlinx.coroutines.CompletableDeferred<SceneTogetherRoom?>()
        TogetherRealtime.start(
            store = storeRef, code = normalized,
            nickname = nickname.ifBlank { "我" }, role = SceneTogetherRole.GUEST,
            onStateRoom = { room -> if (!received.isCompleted) received.complete(room) },
            onPresence = { },
            onRequestState = { null },
        )
        val room = kotlinx.coroutines.withTimeoutOrNull(8_000) { received.await() }
        if (room == null) {
            TogetherRealtime.stop()
            return false
        }
        join(player, room, nickname, normalized)
        return true
    }

    /**
     * 成员跟随房主同步更新（粘贴新链接/口令）。
     * 同房间号且 seq 更新才接受；返回是否已跟随。
     * 不同房间号视为加入新房间（保留我的昵称与静默设置）。
     */
    fun applySyncUpdate(player: PlayerController, room: SceneTogetherRoom): Boolean {
        val cur = _state.value
        val sameRoom = cur.room != null && room.roomId.isNotBlank() &&
            cur.room.roomId == room.roomId
        if (sameRoom && room.syncSeq <= cur.lastSyncSeq) return false
        if (!sameRoom) {
            join(player, room, cur.myNickname, cur.shortCode)
            return true
        }
        _state.value = cur.copy(
            room = room,
            status = if (cur.silent) cur.status
                else "已跟随房主同步更新 #${room.syncSeq}",
        )
        startGuestSync(player, room)
        return true
    }

    private fun startGuestSync(player: PlayerController, room: SceneTogetherRoom) {
        job?.cancel()
        val (index, pos) = SceneTogetherLink.expectedAt(room, System.currentTimeMillis())
        player.playQueue(room.tracks, index, startPositionMs = pos)
        if (!room.playing) {
            scope.launch {
                var waited = 0L
                while (waited < 10_000 && !player.state.value.isPlaying) {
                    delay(200); waited += 200
                }
                // 期间可能已收到新同步更新，只暂停仍是这份快照的情况
                if (_state.value.room?.syncSeq == room.syncSeq &&
                    _state.value.room?.roomId == room.roomId
                ) player.pause()
            }
        }
        job = scope.launch {
            var pollTick = 0
            while (true) {
                delay(2_000)
                // 短口令成员：每约 6 秒拉一次官网快照，房主同步更新自动跟随
                pollTick++
                val code = _state.value.shortCode
                if (code.isNotBlank() && pollTick % 3 == 0 &&
                    _state.value.role == SceneTogetherRole.GUEST
                ) {
                    val fresh = SceneTogetherShortCode.fetch(code)
                    val curRoom = _state.value.room
                    if (fresh != null && curRoom != null &&
                        fresh.roomId == curRoom.roomId &&
                        fresh.syncSeq > curRoom.syncSeq
                    ) {
                        _state.value = _state.value.copy(
                            room = fresh,
                            status = if (_state.value.silent) _state.value.status
                                else "已自动跟随房主同步更新 #${fresh.syncSeq}",
                        )
                        startGuestSync(player, fresh)
                        break
                    }
                }
                val cur = _state.value.room ?: break
                if (_state.value.role != SceneTogetherRole.GUEST) break
                if (!cur.playing) continue
                val s = player.state.value
                if (s.loading || !s.isPlaying) continue
                val (expIndex, expPos) =
                    SceneTogetherLink.expectedAt(cur, System.currentTimeMillis())
                val indexMismatch = s.currentIndex != expIndex
                val drift = if (indexMismatch) 0L
                    else player.currentPositionMs() - expPos
                _state.value = _state.value.copy(lastDriftMs = drift)
                when {
                    indexMismatch -> {
                        player.playQueue(cur.tracks, expIndex, startPositionMs = expPos)
                        bump("已切到房主当前歌曲并对齐")
                    }
                    abs(drift) > 1_500 -> {
                        player.seekTo(expPos)
                        bump("进度漂移 ${"%.1f".format(drift / 1000.0)} 秒，已校正")
                    }
                }
            }
        }
    }

    private fun bump(status: String) {
        val cur = _state.value
        _state.value = cur.copy(
            corrections = cur.corrections + 1,
            // 静默共听：只计数，不改状态文案
            status = if (cur.silent) cur.status else status,
        )
    }

    private fun handleRoomEvent(event: String, payload: org.json.JSONObject) {
        val cur = _state.value
        if (cur.room == null) return
        when (event) {
            "chat", "emoji" -> {
                val msg = TogetherChatMsg(
                    nickname = payload.optString("nickname").ifBlank { "成员" },
                    text = payload.optString("text"),
                    atMs = payload.optLong("at", System.currentTimeMillis()),
                )
                if (msg.text.isBlank()) return
                _state.value = cur.copy(chat = (cur.chat + msg).takeLast(100))
            }
            "request_track" -> {
                if (!cur.isHost) return
                val req = TogetherRequest(
                    nickname = payload.optString("nickname").ifBlank { "成员" },
                    trackIndex = payload.optInt("index", -1),
                    trackName = payload.optString("name"),
                    atMs = System.currentTimeMillis(),
                )
                _state.value = cur.copy(
                    requests = (cur.requests + req).takeLast(20),
                    status = if (cur.silent) cur.status
                        else "${req.nickname} 点歌《${req.trackName}》",
                )
            }
        }
    }

    /** 发送聊天/表情（实时广播 + 本地入列）。 */
    fun sendChat(text: String) {
        val cur = _state.value
        val t = text.trim()
        if (t.isBlank() || cur.room == null) return
        val msg = TogetherChatMsg(cur.myNickname, t, System.currentTimeMillis(), mine = true)
        _state.value = cur.copy(chat = (cur.chat + msg).takeLast(100))
        TogetherRealtime.broadcastEvent(
            if (t.length <= 4 && t.any { it.code > 0x2000 }) "emoji" else "chat",
            org.json.JSONObject().apply {
                put("nickname", cur.myNickname); put("text", t)
                put("at", msg.atMs)
            },
        )
    }

    /** 成员申请切到队列某首（房主收到申请后一键播放）。 */
    fun requestTrack(index: Int) {
        val cur = _state.value
        val track = cur.room?.tracks?.getOrNull(index) ?: return
        if (cur.isHost) return
        TogetherRealtime.broadcastEvent(
            "request_track",
            org.json.JSONObject().apply {
                put("nickname", cur.myNickname); put("index", index)
                put("name", track.name)
            },
        )
        _state.value = cur.copy(
            status = if (cur.silent) cur.status else "已向房主点歌《${track.name}》")
    }

    /** 房主批准点歌：切到该曲并实时广播新状态。 */
    fun approveRequest(player: PlayerController, request: TogetherRequest) {
        val cur = _state.value
        val room = cur.room ?: return
        if (!cur.isHost) return
        if (request.trackIndex in room.tracks.indices) {
            player.playQueue(room.tracks, request.trackIndex)
        }
        _state.value = cur.copy(requests = cur.requests - request)
        scope.launch {
            delay(600)
            hostSync(player)
        }
    }

    fun dismissRequest(request: TogetherRequest) {
        _state.value = _state.value.copy(requests = _state.value.requests - request)
    }

    /** 本地登记一位成员（无服务器，只能手动记；重复昵称不重复加）。 */
    fun registerMember(nickname: String) {
        val name = nickname.trim()
        if (name.isBlank() || _state.value.room == null) return
        if (_state.value.members.any { it.nickname == name }) return
        _state.value = _state.value.copy(
            members = _state.value.members + SceneTogetherMember(
                name, SceneTogetherRole.GUEST,
                System.currentTimeMillis(), "本地登记"),
        )
    }

    fun removeMember(nickname: String) {
        _state.value = _state.value.copy(
            members = _state.value.members.filter {
                !(it.nickname == nickname && it.origin == "本地登记")
            },
        )
    }

    /** 合并持久化的本地登记成员（进页时调用，不覆盖本机/房主条目）。 */
    fun restoreMembers(saved: List<SceneTogetherMember>) {
        if (_state.value.room == null || saved.isEmpty()) return
        val existing = _state.value.members.map { it.nickname }.toSet()
        val extra = saved.filter { it.nickname !in existing }
        if (extra.isNotEmpty()) {
            _state.value = _state.value.copy(members = _state.value.members + extra)
        }
    }

    fun setSilent(silent: Boolean) {
        _state.value = _state.value.copy(silent = silent)
    }

    /** 退出房间：停校正、清成员；当前播放不受影响。 */
    fun leave() {
        job?.cancel(); job = null
        hostWatchJob?.cancel(); hostWatchJob = null
        TogetherRealtime.stop()
        _state.value = State(silent = _state.value.silent)
    }

    fun exitRoom() = leave()
}
