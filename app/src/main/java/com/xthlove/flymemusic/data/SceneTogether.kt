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
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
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
    /**
     * 房主公钥（建房时生成的 EC P-256 密钥对，X.509 编码 Base64）。
     * 客人首次加入时 pin 住它，之后只跟随该公钥验签通过的状态；
     * 只知道 6 位口令的人没有私钥，伪造不了房主状态。
     * 旧版链接/长口令无此字段（空），只能手动粘贴加入、不自动跟随。
     */
    val hostPubKey: String = "",
    /** 房主私钥对本快照的 ECDSA 签名（Base64，见 [TogetherHostAuth]）。 */
    val hostSig: String = "",
)

/**
 * 房主身份与状态签名。
 *
 * 为什么不用 HMAC：HMAC 密钥一旦发给客人验签，拿到口令进频道的人
 * 也能拿到密钥反过来伪造。非对称签名则私钥只在房主本机内存里，
 * 公钥随快照公开，客人 pin 公钥后逐条验签。
 * 首次 pin 的信任来源：官网 KV 快照（写入口令保护，见 _worker.js）
 * 或用户亲手粘贴的链接；纯口令实时加入且 KV 无快照时为 TOFU
 * （信任进房后第一份验签自洽的状态），之后公钥变化一律拒绝。
 */
object TogetherHostAuth {
    /** syncSeq 绝对上限：房主每同步一次 +1，10 万次远超真实房间寿命。 */
    const val MAX_SYNC_SEQ = 100_000
    /** 客人接受的单次 seq 跳跃上限，防伪造大 seq 锁死后续真更新。 */
    const val MAX_SEQ_JUMP = 10_000

    @Volatile private var hostPrivateKey: PrivateKey? = null
    @Volatile private var ownPubKey: String = ""
    @Volatile private var pinnedPubKey: String = ""
    @Volatile private var pinnedRoomId: String = ""
    /**
     * 客人候选房主密钥对：进房时生成、公钥随 Presence 公开（candPub）。
     * 房主退出转移时旧房主用旧私钥签授权声明指定继任者公钥，
     * 继任者把候选密钥提升为房主密钥，客人验旧签名后 re-pin。
     */
    @Volatile private var candidatePrivateKey: PrivateKey? = null
    @Volatile private var candidatePubKey: String = ""

    /** 建房：生成一次性房主密钥对，返回公钥（Base64）；失败返回空。 */
    fun newHostKeyPair(): String = try {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"))
        val pair = gen.generateKeyPair()
        hostPrivateKey = pair.private
        ownPubKey = Base64.getEncoder().encodeToString(pair.public.encoded)
        pinnedPubKey = ""; pinnedRoomId = ""
        ownPubKey
    } catch (e: Exception) {
        hostPrivateKey = null; ownPubKey = ""
        ""
    }

    /** 用房主私钥给快照签名；无私钥/签名失败返回 null（不发无签名状态）。 */
    fun sign(room: SceneTogetherRoom): SceneTogetherRoom? {
        val key = hostPrivateKey ?: return null
        if (ownPubKey.isBlank() || room.roomId.isBlank()) return null
        return try {
            val unsigned = room.copy(hostPubKey = ownPubKey, hostSig = "")
            val sig = Signature.getInstance("SHA256withECDSA").apply {
                initSign(key); update(canonical(unsigned))
            }.sign()
            unsigned.copy(hostSig = Base64.getEncoder().encodeToString(sig))
        } catch (e: Exception) {
            null
        }
    }

    /** 验签：公钥/签名齐全、seq 在合理范围、签名对快照内容成立。 */
    fun verify(room: SceneTogetherRoom): Boolean {
        if (room.roomId.isBlank() || room.hostPubKey.isBlank() ||
            room.hostSig.isBlank() || room.syncSeq !in 1..MAX_SYNC_SEQ
        ) return false
        return try {
            val pub = KeyFactory.getInstance("EC").generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(room.hostPubKey)))
            Signature.getInstance("SHA256withECDSA").apply {
                initVerify(pub); update(canonical(room.copy(hostSig = "")))
            }.verify(Base64.getDecoder().decode(room.hostSig))
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 客人加入房间时 pin 房主公钥：快照验签通过才 pin；
     * 无签名/验签失败的旧版快照不 pin（之后不自动跟随任何广播）。
     * 同时清掉本机可能残留的房主私钥（客人身份不能再签状态）。
     */
    fun pinForGuest(room: SceneTogetherRoom) {
        hostPrivateKey = null; ownPubKey = ""
        if (verify(room)) {
            pinnedPubKey = room.hostPubKey; pinnedRoomId = room.roomId
        } else {
            pinnedPubKey = ""; pinnedRoomId = ""
        }
    }

    /** 自动跟随的门槛：已 pin、同房间、公钥与 pin 一致且验签通过。 */
    fun isPinnedAndValid(room: SceneTogetherRoom): Boolean =
        pinnedPubKey.isNotBlank() && pinnedRoomId == room.roomId &&
            pinnedPubKey == room.hostPubKey && verify(room)

    /** 当前期望的房主公钥（房主看自己的，客人看 pin 的）；无则空。 */
    fun expectedHostPubKey(): String =
        ownPubKey.ifBlank { pinnedPubKey }

    /** 本机是房主且这份快照确由本机房主私钥签名（广播前自检）。 */
    fun isOwnHostRoom(room: SceneTogetherRoom): Boolean =
        ownPubKey.isNotBlank() && ownPubKey == room.hostPubKey && verify(room)

    fun clear() {
        hostPrivateKey = null; ownPubKey = ""
        pinnedPubKey = ""; pinnedRoomId = ""
        candidatePrivateKey = null; candidatePubKey = ""
    }

    /** 客人进房：生成候选房主密钥对，返回候选公钥（随 Presence 公开）。 */
    fun newCandidateKeyPair(): String = try {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"))
        val pair = gen.generateKeyPair()
        candidatePrivateKey = pair.private
        candidatePubKey = Base64.getEncoder().encodeToString(pair.public.encoded)
        candidatePubKey
    } catch (e: Exception) {
        candidatePrivateKey = null; candidatePubKey = ""
        ""
    }

    fun candidatePubKey(): String = candidatePubKey

    /**
     * 继任者提升：候选密钥变房主密钥并 pin 自己。
     * 成功返回新房主公钥；无候选密钥返回空（不能接任）。
     */
    fun promoteCandidate(roomId: String): String {
        val priv = candidatePrivateKey ?: return ""
        if (candidatePubKey.isBlank()) return ""
        hostPrivateKey = priv
        ownPubKey = candidatePubKey
        candidatePrivateKey = null; candidatePubKey = ""
        pinnedPubKey = ownPubKey; pinnedRoomId = roomId
        return ownPubKey
    }

    /** 客人 re-pin 新房主公钥（转移授权验签通过后调用）。 */
    fun repin(newPubKey: String, roomId: String) {
        if (newPubKey.isBlank() || roomId.isBlank()) return
        pinnedPubKey = newPubKey; pinnedRoomId = roomId
    }

    private fun signText(text: String): String {
        val key = hostPrivateKey ?: return ""
        if (ownPubKey.isBlank()) return ""
        return try {
            val sig = Signature.getInstance("SHA256withECDSA").apply {
                initSign(key); update(text.toByteArray(Charsets.UTF_8))
            }.sign()
            Base64.getEncoder().encodeToString(sig)
        } catch (e: Exception) { "" }
    }

    private fun verifyText(pubB64: String, text: String, sigB64: String): Boolean {
        if (pubB64.isBlank() || sigB64.isBlank()) return false
        return try {
            val pub = KeyFactory.getInstance("EC").generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(pubB64)))
            Signature.getInstance("SHA256withECDSA").apply {
                initVerify(pub); update(text.toByteArray(Charsets.UTF_8))
            }.verify(Base64.getDecoder().decode(sigB64))
        } catch (e: Exception) { false }
    }

    /**
     * 房主转移授权声明签名：覆盖 房间号|继任者公钥|继任者presenceKey|
     * 基准seq|时刻。客人用 pin 的旧房主公钥验，验过才 re-pin 新公钥，
     * 知道口令的人伪造不了（没有旧房主私钥）。
     */
    fun signTransfer(
        roomId: String, newHostPub: String, newHostKey: String,
        baseSeq: Int, atMs: Long,
    ): String = signText(
        "flyme-together-transfer-v1|$roomId|$newHostPub|$newHostKey|$baseSeq|$atMs")

    fun verifyTransfer(
        roomId: String, newHostPub: String, newHostKey: String,
        baseSeq: Int, atMs: Long, sigB64: String,
    ): Boolean {
        if (abs(System.currentTimeMillis() - atMs) > 10 * 60_000L) return false
        return verifyText(
            expectedHostPubKey(),
            "flyme-together-transfer-v1|$roomId|$newHostPub|$newHostKey|$baseSeq|$atMs",
            sigB64,
        )
    }

    /**
     * 带载荷的房主事件签名（权限设置/队列归属/踢人）：签名覆盖
     * 事件名|房间号|时刻|载荷规范串，客人验 pin 公钥后才认。
     */
    fun signHostPayload(
        roomId: String, event: String, atMs: Long, payloadCanonical: String,
    ): String = signText(
        "flyme-together-hostpayload-v1|$event|$roomId|$atMs|$payloadCanonical")

    fun verifyHostPayload(
        roomId: String, event: String, atMs: Long,
        payloadCanonical: String, sigB64: String,
    ): Boolean {
        if (pinnedRoomId.isNotBlank() && pinnedRoomId != roomId) return false
        if (abs(System.currentTimeMillis() - atMs) > 10 * 60_000L) return false
        return verifyText(
            expectedHostPubKey(),
            "flyme-together-hostpayload-v1|$event|$roomId|$atMs|$payloadCanonical",
            sigB64,
        )
    }

    /**
     * 给房主事件（如 host_left）签名：覆盖 事件名|房间号|时刻，
     * 与状态快照签名分开——旧版客人忽略未知事件，新版客人验签后
     * 才认「房主离开」，知道口令的人伪造不了（重放旧签名会因
     * 时刻过期被拒，见 verifyHostEvent 的时效窗）。
     */
    fun signHostEvent(roomId: String, event: String, atMs: Long): String {
        val key = hostPrivateKey ?: return ""
        if (ownPubKey.isBlank() || roomId.isBlank()) return ""
        return try {
            val sig = Signature.getInstance("SHA256withECDSA").apply {
                initSign(key)
                update("flyme-together-event-v1|$event|$roomId|$atMs"
                    .toByteArray(Charsets.UTF_8))
            }.sign()
            Base64.getEncoder().encodeToString(sig)
        } catch (e: Exception) {
            ""
        }
    }

    /** 验房主事件签名：公钥须与 pin 一致（或本机房主公钥），时刻在 ±10 分钟内。 */
    fun verifyHostEvent(
        roomId: String, event: String, atMs: Long, sigB64: String,
    ): Boolean {
        val expected = expectedHostPubKey()
        if (expected.isBlank() || sigB64.isBlank() || roomId.isBlank()) return false
        if (pinnedRoomId.isNotBlank() && pinnedRoomId != roomId) return false
        if (abs(System.currentTimeMillis() - atMs) > 10 * 60_000L) return false
        return try {
            val pub = KeyFactory.getInstance("EC").generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(expected)))
            Signature.getInstance("SHA256withECDSA").apply {
                initVerify(pub)
                update("flyme-together-event-v1|$event|$roomId|$atMs"
                    .toByteArray(Charsets.UTF_8))
            }.verify(Base64.getDecoder().decode(sigB64))
        } catch (e: Exception) {
            false
        }
    }

    /** seq 单调校验：必须变大，但单次跳跃不得超过上限（防锁死）。 */
    fun isAcceptableSeq(newSeq: Int, lastSeq: Int): Boolean =
        newSeq in 1..MAX_SYNC_SEQ && newSeq > lastSeq &&
            newSeq - lastSeq <= MAX_SEQ_JUMP

    /**
     * 签名覆盖的规范字节串：长度前缀逐字段拼接，避免字段边界歧义；
     * 不依赖 JSONObject 键序/GZIP 头时间戳，跨设备重算一致。
     */
    private fun canonical(room: SceneTogetherRoom): ByteArray {
        val sb = StringBuilder("flyme-together-v1")
        fun field(v: Any) {
            val s = v.toString()
            sb.append('|').append(s.length).append(':').append(s)
        }
        field(room.roomId); field(room.syncSeq); field(room.anchorAtMs)
        field(room.positionMs); field(room.playing); field(room.startIndex)
        field(room.hostName); field(room.roomName); field(room.hostPubKey)
        field(room.tracks.size)
        for (t in room.tracks) {
            field(t.source); field(t.id); field(t.name)
            field(t.artists.joinToString("\u0001")); field(t.album)
            field(t.picId); field(t.urlId); field(t.lyricId)
            field(t.durationMs); field(t.coverUrl); field(t.albumId)
            field(t.artistIds.joinToString("\u0001")); field(t.isVip)
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }
}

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
    /** 本机（我）/ 链接携带 / 本地登记 / 实时在线 / 已离开 */
    val origin: String,
    /** Supabase Presence key（实时名单去重/认出自己用；本地登记为空）。 */
    val presenceKey: String = "",
    /** 是否本机自己（按 presenceKey 认定，不靠昵称猜）。 */
    val isMe: Boolean = false,
    /** 客人候选房主公钥（Presence 公开，房主转移指定继任者用）。 */
    val candPub: String = "",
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
        // seq 到顶不再生成更新（防溢出/锁死客人），需退出重建房间
        if ((base?.syncSeq ?: 0) >= TogetherHostAuth.MAX_SYNC_SEQ) return null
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
            // 同步更新沿用建房公钥；签名由会话层对新快照重新签
            hostPubKey = base?.hostPubKey ?: "",
            hostSig = "",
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
            if (room.hostPubKey.isNotBlank()) put("hpub", room.hostPubKey)
            if (room.hostSig.isNotBlank()) put("hsig", room.hostSig)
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
        // 深链任何人都能构造：压缩前/后都设上限，防 GZIP 炸弹 OOM
        if (payload.length > 512 * 1024) return null
        val bytes = Base64.getUrlDecoder().decode(payload)
        val jsonText = GZIPInputStream(ByteArrayInputStream(bytes)).use {
            BoundedIo.readTextCapped(it, 2 * 1024 * 1024)
        }
        val o = JSONObject(jsonText)
        if (o.optInt("v") !in 1..VERSION) return null
        val arr = o.optJSONArray("tracks") ?: return null
        val tracks = (0 until arr.length()).map { Track.fromJson(arr.getJSONObject(it)) }
            .filter { it.id.isNotBlank() && it.name.isNotBlank() && it.source != "local" }
            .take(MAX_TRACKS)
        if (tracks.isEmpty()) return null
        // seq 越界（含 Int.MAX_VALUE 锁死客人）直接判无效，不做 coerce 兜底
        val seq = o.optLong("seq", 1)
        if (seq !in 1..TogetherHostAuth.MAX_SYNC_SEQ.toLong()) return null
        SceneTogetherRoom(
            tracks = tracks,
            startIndex = o.optInt("i").coerceIn(0, tracks.lastIndex),
            anchorAtMs = o.optLong("at"),
            positionMs = o.optLong("pos").coerceIn(0, 86_400_000L),
            playing = o.optBoolean("play", true),
            hostName = o.optString("host"),
            roomId = o.optString("rid"),
            roomName = o.optString("rname"),
            syncSeq = seq.toInt(),
            hostPubKey = o.optString("hpub"),
            hostSig = o.optString("hsig"),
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
        val seqLong = varLong()
        if (seqLong !in 1..TogetherHostAuth.MAX_SYNC_SEQ.toLong()) return null
        val seq = seqLong.toInt()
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
            syncSeq = seq,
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

    /**
     * KV 写令牌：首次发布某口令时服务端生成并返回，之后覆盖同一口令
     * 必须带令牌（服务端只存其 SHA-256）。令牌按口令存本机 Store，
     * 不进分享文案；知道口令的人只能读快照、改不了快照。
     */
    @Volatile private var storeRef: Store? = null
    private val memoryTokens = mutableMapOf<String, String>()

    fun attachStore(store: Store) { storeRef = store }

    private fun tokenFor(code: String): String =
        memoryTokens[code]
            ?: storeRef?.getString("togetherWriteToken:$code", "")?.ifBlank { null }
                ?.also { memoryTokens[code] = it }
            ?: ""

    private fun saveToken(code: String, token: String) {
        if (token.isBlank()) return
        memoryTokens[code] = token
        storeRef?.putString("togetherWriteToken:$code", token)
    }

    /** 归一化用户输入：去空格横线、大写、易混字符纠正；非 6 位返回空。 */
    fun normalize(text: String): String {
        val cleaned = text.uppercase().filter { it.isLetterOrDigit() }
            .map { when (it) { 'O' -> '0'; 'I', 'L' -> '1'; else -> it } }
            .joinToString("")
        return if (CODE_RE.matches(cleaned)) cleaned else ""
    }

    fun isShortCode(text: String): Boolean = normalize(text).isNotEmpty()

    /** KV 存取结果：code/room 与 error 人话二选一，失败不再静默。 */
    data class KvResult(
        val code: String = "",
        val room: SceneTogetherRoom? = null,
        val error: String = "",
    )

    private fun kvErrorHuman(error: String): String = when (error) {
        // 2026-12-18 实测官网 /api/together 返回 503 kv_not_bound：
        // Pages 项目没绑 TOGETHER_KV，快照存取全灭。必须如实告诉
        // 房主/客人这一步断了，而不是让他们以为口令本身有问题。
        "kv_not_bound" -> "官网口令服务还没开通（服务端 KV 未绑定）"
        "write_token_required" -> "这个口令已被占用，写不进官网快照"
        "rate_limited" -> "官网口令服务请求太频繁，稍后再试"
        "not_found" -> "官网没有这个口令的快照（房主没存上或已过期）"
        "bad_code" -> "口令格式不对"
        "bad_payload" -> "房间快照数据不合规，官网拒收"
        else -> "官网口令服务出错（$error）"
    }

    /**
     * 发布/更新快照（详细版）：成功返回口令，失败返回人话原因。
     * 传 existingCode 时写回同一口令；只发布房主签名过的快照；
     * 已有口令覆盖必须带写令牌，令牌不对服务端 403 不硬闯。
     */
    suspend fun publishDetailed(
        room: SceneTogetherRoom, existingCode: String = "",
    ): KvResult {
        if (!TogetherHostAuth.verify(room)) {
            return KvResult(error = "房间快照签名自检没过，没存官网")
        }
        return try {
            val wanted = normalize(existingCode)
            val body = JSONObject().apply {
                put("payload", SceneTogetherLink.encode(room))
                if (wanted.isNotEmpty()) {
                    put("code", wanted)
                    tokenFor(wanted).takeIf { it.isNotBlank() }
                        ?.let { put("writeToken", it) }
                }
            }
            val resp = JSONObject(Http.postJson(API, body.toString(), timeoutMs = 12_000))
            val error = resp.optString("error")
            if (error.isNotBlank()) return KvResult(error = kvErrorHuman(error))
            val code = resp.optString("code").uppercase()
            if (!CODE_RE.matches(code)) {
                return KvResult(error = "官网返回的口令格式不对")
            }
            saveToken(code, resp.optString("writeToken"))
            KvResult(code = code)
        } catch (e: Exception) {
            KvResult(error = "连不上官网口令服务（网络问题）")
        }
    }

    /** 发布/更新快照，返回 6 位口令；失败返回 null（详细原因见 publishDetailed）。 */
    suspend fun publish(room: SceneTogetherRoom, existingCode: String = ""): String? =
        publishDetailed(room, existingCode).code.ifBlank { null }

    /**
     * 按短口令取房间快照（详细版）：区分服务未开通/快照不存在/
     * 签名验不过/断网，加入失败时能说清断在哪一步。
     * KV 里的快照也必须房主验签通过才算数（无签名旧快照一律拒绝，
     * 24 小时过期后自然消失），防止 KV 被写入口令绕过时客人跟随假状态。
     */
    suspend fun fetchDetailed(code: String): KvResult {
        val normalized = normalize(code)
        if (normalized.isEmpty()) return KvResult(error = "口令格式不对（要 6 位字母数字）")
        return try {
            val resp = Http.get("$API?code=$normalized", timeoutMs = 12_000)
            val obj = JSONObject(resp)
            val error = obj.optString("error")
            if (error.isNotBlank()) return KvResult(error = kvErrorHuman(error))
            val payload = obj.optString("payload")
            if (payload.isBlank()) {
                return KvResult(error = "官网没有这个口令的快照（房主没存上或已过期）")
            }
            val room = SceneTogetherLink.decode(payload)
                ?: return KvResult(error = "官网快照解析不了（数据损坏或版本不一致）")
            if (!TogetherHostAuth.verify(room)) {
                return KvResult(error = "官网快照的房主签名验不过，已拒绝")
            }
            KvResult(code = normalized, room = room)
        } catch (e: Exception) {
            KvResult(error = "连不上官网口令服务（网络问题）")
        }
    }

    /** 按短口令取房间快照；失败返回 null（详细原因见 fetchDetailed）。 */
    suspend fun fetch(code: String): SceneTogetherRoom? = fetchDetailed(code).room
}

/**
 * 一起听深链（0.3.0 C 批）：
 * - App 链接 flymemusic://together/<6位口令>（Manifest VIEW intent-filter 直达房间）；
 * - 官网链接 https://flyme-music-android.pages.dev/together/<口令>（落地页尝试拉起
 *   App，未安装则提示下载 + 显示口令；已装 App 时系统也可能直接给 App 打开）；
 * - 旧长链接 flymemusic://together?d=<payload> 保持原样兼容。
 * 分享文案同时带官网链接与口令：对方没装 App 也能先看落地页下载，
 * 装了点链接直达房间，链接被吞时还能手输口令。
 */
object TogetherDeepLink {
    const val SITE = "https://flyme-music-android.pages.dev"

    fun appLink(code: String): String =
        "flymemusic://together/${SceneTogetherShortCode.normalize(code).ifBlank { code }}"

    fun webLink(code: String): String =
        "$SITE/together/${SceneTogetherShortCode.normalize(code).ifBlank { code }}"

    /** 分享房间的系统分享文案（链接 + 口令双保险）。 */
    fun shareText(roomName: String, code: String): String {
        val title = if (roomName.isNotBlank()) "「$roomName」" else ""
        return "来 Flyme Music 一起听$title，点链接直接进房间：${webLink(code)}" +
            "（房间口令 $code，没装 App 打开链接下载）"
    }

    /**
     * 把外部打开的 URI 归一化成一起听页能直接吃的加入输入：
     * 短口令形态返回 6 位口令；旧长链接（?d=）原样返回；
     * 不是一起听链接返回 null。兼容：
     * flymemusic://together/ABC123、flymemusic://together?code=ABC123、
     * https://flyme-music-android.pages.dev/together/ABC123（及 ?code=）。
     */
    fun parseJoinInput(uriText: String): String? {
        val text = uriText.trim()
        if (text.isBlank()) return null
        val lower = text.lowercase()
        val isApp = lower.startsWith("flymemusic://together")
        val isWeb = lower.startsWith("$SITE/together")
        if (!isApp && !isWeb) return null
        // 旧长链接 payload：整串交给页面 decodeAny
        if (text.contains("d=") && SceneTogetherLink.decode(text) != null) return text
        // ?code=ABC123
        Regex("""[?&]code=([A-Za-z0-9]{6})""").find(text)?.let {
            SceneTogetherShortCode.normalize(it.groupValues[1])
                .takeIf { c -> c.isNotEmpty() }?.let { c -> return c }
        }
        // /together/ABC123（允许尾随斜杠与查询串）
        Regex("""/together/([A-Za-z0-9]{6})(?:[/?#]|$)""").find(text)?.let {
            SceneTogetherShortCode.normalize(it.groupValues[1])
                .takeIf { c -> c.isNotEmpty() }?.let { c -> return c }
        }
        return null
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
enum class TogetherDelivery { SENT, PENDING, FAILED }

data class TogetherChatMsg(
    val nickname: String, val text: String, val atMs: Long, val mine: Boolean = false,
    /** 消息 id（outbox 补发去重用；旧版消息无此字段为空）。 */
    val id: String = "",
    /** 本机发出消息的送达态：PENDING=断线未发出、重连自动补发；不假发送成功。 */
    val delivery: TogetherDelivery = TogetherDelivery.SENT,
    /** 语音条：本地音频文件路径（收到后落缓存目录）；空=普通文字/表情。 */
    val voicePath: String = "",
    /** 语音条时长毫秒（>0 且 voicePath 非空时页面渲染语音条）。 */
    val voiceDurMs: Long = 0,
)

/** 我发出的点歌/加歌申请（客人侧状态：待审批/未送达/被拒可重申请）。 */
data class MyTogetherRequest(
    val requestId: String,
    val kind: String, // track / add
    val trackIndex: Int = -1,
    val track: Track? = null,
    val trackName: String = "",
    /** pending 待房主审批 / undelivered 未送达待补发 / rejected 被房主拒绝 */
    val status: String = "pending",
    val atMs: Long = System.currentTimeMillis(),
    /** 点的是哪首歌（source:id）；重申请按 key 在当前队列里找，不认旧下标。 */
    val trackKey: String = track?.key ?: "",
    /** 申请时看到的房间队列版本（room.syncSeq）；房主据此知道队列是否已变。 */
    val queueVersion: Int = 0,
)

/**
 * 成员申请（房主审批队列）：
 * - kind="track"：点歌，申请切到队列里的某首（request_track 事件）。
 *   新版客人带 trackKey + queueVersion（申请时看到的 syncSeq），
 *   房主按 key 在当前队列里定位，队列增删重排后也不会错播到别的歌；
 *   旧版客人只带 index + name，房主校验该下标处歌名一致才认，
 *   对不上就回「队列已变化」结果，绝不按下标硬播。
 * - kind="add"：0.3.0 客人搜歌加歌申请（request_add 事件，track 为申请曲目），
 *   房主一键通过后入队并广播新状态。旧版房主不认识 request_add 会直接忽略，
 *   旧版客人收到 request_result 同样忽略，协议向后兼容。
 * 同一人对同一首歌的重复申请合并为一条（mergedRequestIds 记下被合并的
 * reqId，审批结果逐个回给每个 reqId，旧版客人也不会等不到回音）。
 */
data class TogetherRequest(
    val nickname: String, val trackIndex: Int, val trackName: String, val atMs: Long,
    val kind: String = "track",
    val track: Track? = null,
    val requestId: String = "",
    /** 点歌目标的 key（旧版协议由房主按 index+name 校验后补齐）；加歌即 track.key。 */
    val trackKey: String = track?.key ?: "",
    /** 客人申请时看到的队列版本（syncSeq）；旧版客人无此字段为 0。 */
    val queueVersion: Int = 0,
    /** 同人同歌被合并进来的其他 reqId（审批结果要逐个通知）。 */
    val mergedRequestIds: List<String> = emptyList(),
) {
    val isAdd: Boolean get() = kind == "add" && track != null
    /** 这条申请一共被申请了几次（首发 + 合并次数），UI 如实展示。 */
    val applyCount: Int get() = 1 + mergedRequestIds.size
    val allRequestIds: List<String>
        get() = (listOf(requestId) + mergedRequestIds).filter { it.isNotBlank() }
}

/**
 * 点歌/审批动作的真实结果（页面直接拿 message 给用户看）：
 * ok=false 时什么都没发生（没播放、没入队、没发假成功回执），
 * message 写明原因；不允许调用方无条件 toast「已通过/已切到」。
 */
data class TogetherActionResult(val ok: Boolean, val message: String)

/**
 * 一起听结束小票数据：时长/播了几首/谁点最多/聊了多少。
 * leave() 时生成并留在 lastSummary，页面退出后弹小票展示。
 */
data class TogetherSummary(
    val roomName: String,
    val durationMs: Long,
    val playedCount: Int,
    val topRequester: String,
    val topRequestCount: Int,
    val chatCount: Int,
    val memberCount: Int,
    val trackNames: List<String>,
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
        /** 我发出的申请（客人侧：被拒保留、可一键重申请）。 */
        val myRequests: List<MyTogetherRequest> = emptyList(),
        /** 未读聊天条数（不在一起听页时累积，进页清零；入口角标用）。 */
        val unreadChat: Int = 0,
        /** 房主已确认离开（签名 host_left）：房间结束态，不再跟随校正。 */
        val hostLeft: Boolean = false,
        /** 房主实时名单消失（疑似掉线，未收到离开广播）：等待重连。 */
        val hostOffline: Boolean = false,
        /** 本房间是否公开上大厅（仅房主；默认私密，创建时可选、房内可切换）。 */
        val isPublicLobby: Boolean = false,
        /** 大厅发布状态人话（已上大厅/未开通/被占用…）；空表示私密房不展示。 */
        val lobbyStatus: String = "",
        /**
         * 官网口令快照状态人话（仅房主）：空=已存上或未尝试；
         * 非空=没存上及原因，此时朋友只能在房主在线时实时加入，
         * 页面必须明说，不能让房主以为口令离线也能用。
         */
        val kvStatus: String = "",
        /** 客人权限（房主可关）：允许客人直接加歌入队。默认开。 */
        val allowGuestAdd: Boolean = true,
        /** 客人权限（房主可关）：允许客人直接切歌。默认关（走申请审批）。 */
        val allowGuestSkip: Boolean = false,
        /** 队列归属：trackKey -> 点歌人昵称（房主广播，页面标注谁点的）。 */
        val queueAttribution: Map<String, String> = emptyMap(),
        /** 本次一起听已播曲目数（小票统计）。 */
        val playedCount: Int = 0,
        /** 时钟偏移校准是否已测得（自建信令 ping 估算；备用信令为 false）。 */
        val clockCalibrated: Boolean = false,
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
    /** 大厅心跳（仅公开房房主）：周期 upsert 人数/正在播，退出时取消并删行。 */
    private var lobbyJob: Job? = null
    private var rtCollectJob: Job? = null
    /** 一起听页是否在前台（聊天未读判定；页面 DisposableEffect 设置）。 */
    @Volatile private var chatVisible = false
    /** 已见聊天 id（outbox 补发/重连重放去重）。 */
    private val seenChatIds = mutableSetOf<String>()
    /** 房主已处理过的申请 reqId（补发重放不重复进审批队列）。 */
    private val seenRequestIds = mutableSetOf<String>()
    /** 曾在实时名单里见过房主（之后消失才判掉线，进房初期不误判）。 */
    @Volatile private var seenHostOnline = false
    /** 房主掉线起始时刻（选举继任计时；0=房主在线）。 */
    @Volatile private var hostOfflineSinceMs: Long = 0
    /** 已处理转移声明的时刻（防重放同一份授权）。 */
    @Volatile private var lastTransferAtMs: Long = 0
    /** 小票统计：已播曲目 key 序列与点歌人计数（本机视角）。 */
    private val playedTrackKeys = mutableListOf<String>()
    private val playedTrackNames = mutableListOf<String>()
    private val requesterCounts = mutableMapOf<String, Int>()
    @Volatile private var lastCountedTrackKey: String = ""
    /** 漂移微调是否正在占用播放速度（恢复用户速度判定）。 */
    @Volatile private var driftSpeedActive = false
    /** 客人自动加歌限频（昵称 -> 上次自动入队时刻）。 */
    private val lastAutoAddAt = mutableMapOf<String, Long>()

    private val _lastSummary = MutableStateFlow<TogetherSummary?>(null)
    /** 最近一次结束的一起听小票（页面展示后调 clearSummary）。 */
    val lastSummary: StateFlow<TogetherSummary?> = _lastSummary
    fun clearSummary() { _lastSummary.value = null }

    /** outbox：断线时未发出的广播（聊天/申请），重连后按序补发。 */
    private data class OutboxItem(
        val event: String, val payload: org.json.JSONObject,
        val chatId: String = "", val requestId: String = "",
    )
    private val outbox = mutableListOf<OutboxItem>()

    /** 页面进出一起听页时调用：可见即清未读。 */
    fun setChatVisible(visible: Boolean) {
        chatVisible = visible
        if (visible && _state.value.unreadChat > 0) {
            _state.value = _state.value.copy(unreadChat = 0)
        }
    }

    private fun bumpUnread(cur: State): State =
        if (chatVisible || cur.silent) cur
        else cur.copy(unreadChat = (cur.unreadChat + 1).coerceAtMost(99))

    /**
     * 发广播，失败进 outbox。返回是否已发出。
     * 聊天/申请都走这里，断线不假成功、重连补发（见 flushOutbox）。
     */
    private fun broadcastOrQueue(
        event: String, payload: org.json.JSONObject,
        chatId: String = "", requestId: String = "",
    ): Boolean {
        if (TogetherRealtime.broadcastEvent(event, payload)) return true
        synchronized(outbox) {
            if (outbox.size < 50) {
                outbox.add(OutboxItem(event, payload, chatId, requestId))
            }
        }
        return false
    }

    /** 重连后补发 outbox；仍失败的留队等下次连接。 */
    private fun flushOutbox() {
        val items = synchronized(outbox) { outbox.toList().also { outbox.clear() } }
        if (items.isEmpty()) return
        val stillPending = mutableListOf<OutboxItem>()
        var sentChatIds = emptySet<String>()
        var sentRequestIds = emptySet<String>()
        for (item in items) {
            if (TogetherRealtime.broadcastEvent(item.event, item.payload)) {
                if (item.chatId.isNotBlank()) sentChatIds += item.chatId
                if (item.requestId.isNotBlank()) sentRequestIds += item.requestId
            } else {
                stillPending.add(item)
            }
        }
        if (stillPending.isNotEmpty()) {
            synchronized(outbox) { outbox.addAll(0, stillPending) }
        }
        if (sentChatIds.isNotEmpty() || sentRequestIds.isNotEmpty()) {
            val cur = _state.value
            _state.value = cur.copy(
                chat = cur.chat.map {
                    if (it.id in sentChatIds) {
                        it.copy(delivery = TogetherDelivery.SENT)
                    } else it
                },
                myRequests = cur.myRequests.map {
                    if (it.requestId in sentRequestIds &&
                        it.status == "undelivered"
                    ) it.copy(status = "pending") else it
                },
                status = if (cur.silent) cur.status
                    else "已重连，未送达的消息已补发",
            )
        }
    }
    private var storeRef: Store? = null
    private var playerRef: PlayerController? = null
    /** 本机发出的申请 id（客人匹配房主 request_result 用）。 */
    private val myRequestIds = mutableSetOf<String>()
    /** 最近处理过的深链，避免返回房间页时重复自动加入/弹提示。 */
    private var lastDeepLinkHandled: String = ""

    /** 深链只处理一次：同一链接重复进入页面返回 false。 */
    fun claimDeepLink(link: String): Boolean {
        if (link.isBlank() || link == lastDeepLinkHandled) return false
        lastDeepLinkHandled = link
        return true
    }

    /** 页面进房前注入 Store（Supabase 配置/KV 写令牌读取）；可重复调用。 */
    fun attachStore(store: Store) {
        storeRef = store
        SceneTogetherShortCode.attachStore(store)
    }

    /** 启动实时信令（自建后端优先、Supabase 备用，失败自动重连，会话层另有 KV/长链接兜底）。 */
    private fun startRealtime(code: String, nickname: String, role: SceneTogetherRole) {
        if (code.isBlank()) return
        TogetherRealtime.start(
            store = storeRef, code = code, nickname = nickname, role = role,
            onStateRoom = { room ->
                scope.launch {
                    val cur = _state.value
                    // 只跟随同房间、pin 公钥验签通过、seq 单调且跳跃合理的状态；
                    // 知道口令进频道伪造的广播在这里被挡掉
                    if (cur.role == SceneTogetherRole.GUEST &&
                        cur.room != null && room.roomId == cur.room.roomId &&
                        TogetherHostAuth.isPinnedAndValid(room) &&
                        TogetherHostAuth.isAcceptableSeq(room.syncSeq, cur.lastSyncSeq)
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
                    val ownKey = TogetherRealtime.ownPresenceKey
                    val marked = online.map {
                        it.copy(isMe = ownKey.isNotBlank() &&
                            it.presenceKey == ownKey)
                    }
                    val hostOnline = marked.any {
                        it.role == SceneTogetherRole.HOST
                    }
                    if (hostOnline) seenHostOnline = true
                    // 客人视角：房主曾在线、现在从实时名单消失且没收到
                    // 签名离开广播 → 判掉线等待重连（不误报房间结束）；
                    // 房主回来自动清除。名单本身每次 presence_diff 实时刷新。
                    val hostOffline = cur.role == SceneTogetherRole.GUEST &&
                        !cur.hostLeft && seenHostOnline && !hostOnline
                    // 房主掉线计时：超过 30 秒没回来且名单里还有客人，
                    // 按入房先后选举继任者（见 maybeElectSuccessor）
                    if (hostOffline) {
                        if (hostOfflineSinceMs == 0L) {
                            hostOfflineSinceMs = System.currentTimeMillis()
                        }
                    } else {
                        hostOfflineSinceMs = 0
                    }
                    val newMembers = marked.sortedBy {
                        if (it.role == SceneTogetherRole.HOST) 0 else 1
                    } + local.filter { l ->
                        marked.none { it.nickname == l.nickname }
                    }
                    _state.value = cur.copy(
                        members = newMembers,
                        hostOffline = hostOffline,
                        status = when {
                            cur.silent -> cur.status
                            hostOffline -> "房主好像掉线了，正在等他重连…"
                            cur.hostOffline && hostOnline -> "房主已重连，继续同步"
                            else -> cur.status
                        },
                    )
                    // 公开房人数变了立刻刷新大厅（人数不变不发，防 presence 抖动刷接口）
                    if (cur.isHost && cur.isPublicLobby &&
                        newMembers.size != cur.members.size
                    ) {
                        publishLobbyOnce()
                    }
                    if (hostOffline) maybeElectSuccessor(marked)
                }
            },
            onRequestState = {
                if (_state.value.isHost) {
                    // 新成员/重连成员索取状态时，顺带补发权限设置与
                    // 队列归属（签名事件，客人验签后更新本地展示）
                    broadcastRoomSettings()
                    broadcastAttribution()
                    _state.value.room
                } else null
            },
            onEvent = { event, payload ->
                scope.launch { handleRoomEvent(event, payload) }
            },
            onKicked = {
                scope.launch {
                    // 信令层被踢（自建后端已断开并封禁本房）：退出房间，
                    // 小票照常生成，状态如实说明
                    if (_state.value.room != null) {
                        leave()
                        _state.value = _state.value.copy(
                            status = "你已被房主移出房间")
                    }
                }
            },
        )
        // 单 collector：重复进房/重连不叠加收集器（旧版每次 start 都新开一个）
        rtCollectJob?.cancel()
        rtCollectJob = scope.launch {
            TogetherRealtime.state.collect { rt ->
                val cur = _state.value
                if (cur.room != null) {
                    _state.value = cur.copy(
                        realtime = rt.connected, realtimeStatus = rt.status,
                        clockCalibrated = rt.transport == "self" &&
                            TogetherRealtime.clockOffsetMs != 0L)
                }
                // 重连成功：补发断线期间积压的聊天/申请；
                // 客人再索取一次房主当前状态，补齐断线期间的进度变化
                if (rt.connected) {
                    flushOutbox()
                    if (_state.value.role == SceneTogetherRole.GUEST &&
                        !_state.value.hostLeft) {
                        TogetherRealtime.requestState()
                    }
                }
            }
        }
    }

    /**
     * 房主监听本地播放变化自动实时广播：切歌/暂停/继续之外，
     * 拖进度（seek）与改队列（增删/重排/清空）同样广播——
     * 旧版只看曲目与播放态，房主拖进度/改队列客人永远跟不上，
     * 还会被客人侧旧锚点漂移校正的观感掩盖。
     * seek 判定：实际位置与「上次位置 + 流逝时间」偏差 >2.5 秒
     * （正常播放/缓冲偏差远小于此；暂停时位置跳变即 seek）。
     * 广播节流：两次同步至少间隔 800ms，连续拖动合并为尾随一次。
     */
    private fun startHostWatch(player: PlayerController) {
        hostWatchJob?.cancel()
        hostWatchJob = scope.launch {
            var lastKey = player.state.value.current?.key
            var lastPlaying = player.state.value.isPlaying
            var lastQueueSig = player.state.value.queue
                .joinToString("\u0001") { it.key }
            var lastPosMs = player.currentPositionMs()
            var lastTickAt = System.currentTimeMillis()
            var lastSyncAt = 0L
            var pendingSync = false
            while (true) {
                delay(700)
                if (!_state.value.isHost) break
                val s = player.state.value
                val now = System.currentTimeMillis()
                val pos = player.currentPositionMs()
                val queueSig = s.queue.joinToString("\u0001") { it.key }
                val expectedPos = if (lastPlaying && s.isPlaying &&
                    s.current?.key == lastKey
                ) lastPosMs + (now - lastTickAt) else lastPosMs
                val seeked = s.current?.key == lastKey && !s.loading &&
                    abs(pos - expectedPos) > 2_500
                if (s.current?.key != lastKey) countPlayed(s.current)
                val changed = s.current?.key != lastKey ||
                    s.isPlaying != lastPlaying || queueSig != lastQueueSig ||
                    seeked
                lastKey = s.current?.key; lastPlaying = s.isPlaying
                lastQueueSig = queueSig; lastPosMs = pos; lastTickAt = now
                if (changed && !s.loading) pendingSync = true
                if (pendingSync && !s.loading && now - lastSyncAt >= 800) {
                    pendingSync = false
                    lastSyncAt = now
                    hostSync(player)
                }
            }
        }
    }

    /**
     * 创建房间（房主）：以当前队列建房，返回房间快照供生成链接/口令。
     * publicLobby 默认 false（私密房，只靠口令/链接加入）；true 时
     * 房主心跳把房名/人数/正在播发布到一起听大厅（TogetherLobby），
     * 大厅未开通也不影响建房，lobbyStatus 如实提示。
     */
    fun createAsHost(
        player: PlayerController,
        nickname: String,
        roomName: String,
        publicLobby: Boolean = false,
    ): SceneTogetherRoom? {
        // 建房先生成一次性房主密钥对，快照签名后才算房间成立；
        // 失败原因写 lastCreateError，页面原样提示，不再一律
        // 报「队列里没有可分享的在线歌曲」误导排查
        lastCreateError = ""
        if (TogetherHostAuth.newHostKeyPair().isBlank()) {
            lastCreateError = "建房失败：房主签名密钥生成不了（系统加密组件异常）"
            return null
        }
        val unsigned = SceneTogetherLink.roomFromPlayer(player, nickname, roomName)
            ?: run {
                TogetherHostAuth.clear()
                lastCreateError = "建房失败：队列里没有可分享的在线歌曲" +
                    "（本地文件对方播不了，先放一首在线歌）"
                return null
            }
        val room = TogetherHostAuth.sign(unsigned)
            ?: run {
                TogetherHostAuth.clear()
                lastCreateError = "建房失败：房间快照签名失败，请重试"
                return null
            }
        stopLobbyHeartbeat(remove = true) // 上一间公开房的大厅行先撤下
        job?.cancel(); job = null
        seenHostOnline = false
        resetSessionStats()
        val me = SceneTogetherMember(
            nickname.ifBlank { "房主" }, SceneTogetherRole.HOST,
            System.currentTimeMillis(), "本机（我）", isMe = true)
        playerRef = player
        _state.value = State(
            room = room, role = SceneTogetherRole.HOST,
            myNickname = me.nickname, members = listOf(me),
            joinedAtMs = System.currentTimeMillis(),
            status = "房间已创建，把短口令发给朋友",
            silent = _state.value.silent,
            shortCode = room.roomId,
            allowGuestAdd = storeRef?.getString("togetherAllowGuestAdd", "1") != "0",
            allowGuestSkip = storeRef?.getString("togetherAllowGuestSkip", "0") == "1",
            isPublicLobby = publicLobby,
            lobbyStatus = if (publicLobby) "正在上大厅…" else "",
        )
        startRealtime(room.roomId, me.nickname, SceneTogetherRole.HOST)
        TogetherRealtime.broadcastState(room)
        startHostWatch(player)
        if (publicLobby) startLobbyHeartbeat()
        return room
    }

    /**
     * 房主切换公开/私密：公开即开始心跳上大厅，私密即停心跳并删大厅行。
     * 非房主调用无效果。发布失败只更新 lobbyStatus，不动房间本身。
     */
    fun setPublicLobby(publicLobby: Boolean) {
        val cur = _state.value
        if (!cur.isHost || cur.room == null) return
        if (cur.isPublicLobby == publicLobby) return
        if (!publicLobby) stopLobbyHeartbeat(remove = true)
        _state.value = cur.copy(
            isPublicLobby = publicLobby,
            lobbyStatus = if (publicLobby) "正在上大厅…" else "",
        )
        if (publicLobby) startLobbyHeartbeat()
    }

    /** 停大厅心跳；remove=true 时顺手删大厅行（退房/转私密/换房前调用）。 */
    private fun stopLobbyHeartbeat(remove: Boolean) {
        lobbyJob?.cancel(); lobbyJob = null
        val cur = _state.value
        if (remove && cur.isHost && cur.isPublicLobby && cur.room != null) {
            val code = cur.shortCode.ifBlank { cur.room.roomId }
            scope.launch { TogetherLobby.removeRoom(storeRef, code) }
        }
    }

    /**
     * 大厅心跳：立即发布一次，之后每 TogetherLobby.HEARTBEAT_MS
     * 用最新人数（实时成员名单）与正在播（房主当前曲）刷新大厅行；
     * updated_at 由服务端写 now()，超 TogetherLobby.FRESH_MS 没心跳
     * 大厅自动过滤（崩溃/断网不留假房间）。切歌时 hostSync 也会
     * 顺手触发一次即时心跳（见 hostSync），不用等满 20 秒。
     */
    private fun startLobbyHeartbeat() {
        lobbyJob?.cancel()
        lobbyJob = scope.launch {
            while (true) {
                publishLobbyOnce()
                delay(TogetherLobby.HEARTBEAT_MS)
                if (!_state.value.isHost || !_state.value.isPublicLobby) break
            }
        }
    }

    /** 发布一次大厅行；失败原因写回 lobbyStatus（成功写「已上大厅」）。 */
    private suspend fun publishLobbyOnce() {
        val cur = _state.value
        val room = cur.room ?: return
        if (!cur.isHost || !cur.isPublicLobby) return
        val current = playerRef?.state?.value?.current
            ?: room.tracks.getOrNull(room.startIndex)
        val error = TogetherLobby.publishHeartbeat(
            store = storeRef,
            code = cur.shortCode.ifBlank { room.roomId },
            roomName = room.roomName.ifBlank { "一起听房间" },
            hostName = cur.myNickname,
            memberCount = cur.members.size.coerceAtLeast(1),
            nowTitle = current?.name ?: "",
            nowArtist = current?.artistText ?: "",
            isPlaying = playerRef?.state?.value?.isPlaying ?: room.playing,
        )
        // 发布期间可能已退房/转私密，别把旧状态写回新会话
        val after = _state.value
        if (after.isHost && after.isPublicLobby && after.roomId == room.roomId) {
            _state.value = after.copy(
                lobbyStatus = error ?: "已上大厅，陌生人也能在列表里看到并加入",
            )
        }
    }

    /**
     * 房主生成同步更新：按当前播放状态刷新快照（seq+1）。
     * 房主在播放页手动暂停/切歌后回本页点「生成同步更新」也走这里。
     */
    fun hostSync(player: PlayerController): SceneTogetherRoom? {
        val cur = _state.value
        if (!cur.isHost) return null
        val unsigned = SceneTogetherLink.roomFromPlayer(
            player, cur.myNickname, cur.room?.roomName ?: "", base = cur.room,
        ) ?: return null
        // 签名失败就不广播（宁可不同步，也不发客人无法验真伪的状态）
        val room = TogetherHostAuth.sign(unsigned) ?: return null
        _state.value = cur.copy(
            room = room,
            status = if (cur.silent) cur.status
                else "已同步 #${room.syncSeq}（实时广播给成员）",
        )
        TogetherRealtime.broadcastState(room)
        // 公开房切歌/暂停后立刻刷新大厅「正在播」，不等下一轮心跳
        if (_state.value.isPublicLobby) scope.launch { publishLobbyOnce() }
        return room
    }

    fun setShortCode(code: String) {
        if (code.isNotBlank()) _state.value = _state.value.copy(shortCode = code)
    }

    /** 最近一次建房失败的人话原因（createAsHost 返回 null 时页面提示用）。 */
    @Volatile var lastCreateError: String = ""
        private set

    /**
     * 官网口令快照发布结果回写（页面发布后调用）：
     * error 空=已存上，清空提示；非空=没存上，房内明说
     * 朋友只能在房主在线时实时加入、别关 App。
     */
    fun setKvStatus(error: String) {
        val cur = _state.value
        if (!cur.isHost || cur.room == null) return
        val text = if (error.isBlank()) ""
            else "口令快照没存上官网（$error）：朋友只能在你保持" +
                "在线、App 开着时实时加入，你退出房间口令就失效"
        if (cur.kvStatus != text) _state.value = cur.copy(kvStatus = text)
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
        // pin 房主公钥（验签通过才 pin）；旧版无签名快照加入后不自动跟随广播
        TogetherHostAuth.pinForGuest(room)
        // 生成候选房主密钥（公钥随 Presence 公开，房主转移时可被指定继任）
        TogetherHostAuth.newCandidateKeyPair()
        resetSessionStats()
        stopLobbyHeartbeat(remove = true) // 若上一身份是公开房房主，先撤大厅行
        job?.cancel(); job = null
        seenHostOnline = false
        val now = System.currentTimeMillis()
        val me = SceneTogetherMember(
            nickname.ifBlank { "我" }, SceneTogetherRole.GUEST, now,
            "本机（我）", isMe = true)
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
        // 实时频道恒以房间号为 topic（KV 口令可能与房间号不同，别混用）
        startRealtime(room.roomId, me.nickname, SceneTogetherRole.GUEST)
        startGuestSync(player, room)
    }

    /**
     * 仅凭 6 位口令加入（详细版）：优先取官网 KV 快照（写令牌
     * 保护、已验签）pin 房主公钥；KV 没有时再进 Supabase 实时
     * 频道索取房主状态，只接受房间号与口令一致且验签自洽的
     * 第一份状态（TOFU pin）。实时等待 20 秒、每 2.5 秒重发
     * 一次索取（旧版只发一次等 8 秒：房主在重连退避/切后台
     * 窗口里就整段错过，KV 又没快照兜底时必失败）。
     * 成功返回 null；失败返回人话原因，说清断在哪一步：
     * 口令格式 / 官网快照 / 频道订阅 / 房主不在线 / 签名验不过。
     */
    suspend fun joinByCodeDetailed(
        player: PlayerController, code: String, nickname: String,
    ): String? {
        val normalized = SceneTogetherShortCode.normalize(code)
        if (normalized.isEmpty()) {
            return "加入失败：口令格式不对，要 6 位字母数字（检查有没有抄错）"
        }
        playerRef = player
        val kv = SceneTogetherShortCode.fetchDetailed(normalized)
        if (kv.room != null) {
            join(player, kv.room, nickname, normalized)
            return null
        }
        val received = kotlinx.coroutines.CompletableDeferred<SceneTogetherRoom?>()
        TogetherRealtime.start(
            store = storeRef, code = normalized,
            nickname = nickname.ifBlank { "我" }, role = SceneTogetherRole.GUEST,
            onStateRoom = { room ->
                if (room.roomId == normalized && TogetherHostAuth.verify(room) &&
                    !received.isCompleted
                ) received.complete(room)
            },
            onPresence = { },
            onRequestState = { null },
        )
        val deadline = System.currentTimeMillis() + 20_000
        var room: SceneTogetherRoom? = null
        try {
            while (room == null && System.currentTimeMillis() < deadline) {
                // 订阅确认后首发索取在 TogetherRealtime 内完成；
                // 这里周期重发，覆盖房主重连/索取丢失的窗口
                TogetherRealtime.requestState()
                room = kotlinx.coroutines.withTimeoutOrNull(2_500) { received.await() }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            TogetherRealtime.stop()
            throw e
        }
        if (room != null) {
            join(player, room, nickname, normalized)
            return null
        }
        // 先读诊断再 stop（stop 会清订阅确认标记）
        val subscribed = TogetherRealtime.joinConfirmed ||
            TogetherRealtime.isConnected
        val sawHost = TogetherRealtime.sawHostPresence
        val dropReason = TogetherRealtime.lastStateDropReason
        val rtError = TogetherRealtime.lastError
            .ifBlank { TogetherRealtime.state.value.detail }
        TogetherRealtime.stop()
        val kvPart = "官网快照也取不到（${kv.error}）"
        return when {
            dropReason.isNotBlank() ->
                "加入失败：收到房主状态但被拒（$dropReason）。" +
                    "双方 App 版本可能不一致，请都更新到同一版本再试；$kvPart"
            !subscribed ->
                "加入失败：实时频道没连上" +
                    (if (rtError.isNotBlank()) "（$rtError）" else "") +
                    "。检查网络后重试；$kvPart，或让房主发邀请链接"
            !sawHost ->
                "加入失败：频道已连上，但没看到房主在线——房主可能" +
                    "已退出房间、切后台断线，或口令抄错。让房主回到" +
                    "一起听页保持在线再试；$kvPart"
            else ->
                "加入失败：看到房主在线，但他一直没回播放状态——" +
                    "房主的实时通道可能假死，让房主退出房间重新建房" +
                    "再发新口令；$kvPart"
        }
    }

    /** 仅凭 6 位口令加入；成功 true（失败原因见 joinByCodeDetailed）。 */
    suspend fun joinByCode(
        player: PlayerController, code: String, nickname: String,
    ): Boolean = joinByCodeDetailed(player, code, nickname) == null

    /**
     * 成员跟随房主同步更新（粘贴新链接/口令）。
     * 同房间号且 seq 更新才接受；返回是否已跟随。
     * 不同房间号视为加入新房间（保留我的昵称与静默设置）。
     */
    fun applySyncUpdate(player: PlayerController, room: SceneTogetherRoom): Boolean {
        val cur = _state.value
        val sameRoom = cur.room != null && room.roomId.isNotBlank() &&
            cur.room.roomId == room.roomId
        if (sameRoom) {
            // 同房间自动跟随：必须 pin 公钥验签通过 + seq 单调合理跳跃
            if (!TogetherHostAuth.isPinnedAndValid(room)) return false
            if (!TogetherHostAuth.isAcceptableSeq(room.syncSeq, cur.lastSyncSeq)) {
                return false
            }
            if (cur.hostLeft) return false // 房间已结束，不再被旧状态拉回
        }
        if (!sameRoom) {
            // 经此入口换房间只接受签名状态（手动粘贴旧链接走 join，不受此限）
            if (!TogetherHostAuth.verify(room)) return false
            join(player, room, cur.myNickname, cur.shortCode)
            return true
        }
        _state.value = cur.copy(
            room = room,
            hostOffline = false,
            status = if (cur.silent) cur.status
                else "已跟随房主同步更新 #${room.syncSeq}",
        )
        alignGuestToRoom(player, room)
        ensureGuestLoop(player)
        return true
    }

    /**
     * 把客人播放器对齐到房主快照：
     * - 目标曲目与当前曲目相同（房主拖进度/改队列/暂停继续）：
     *   只 seek/暂停/继续 + 原地对齐队列顺序，不 playQueue 重载——
     *   重载会让客人闪断重连、位置被旧锚点拉回；
     * - 目标曲目不同（房主切歌）：整队 playQueue 到目标位置。
     */
    private fun alignGuestToRoom(player: PlayerController, room: SceneTogetherRoom) {
        val (expIndex, expPos) =
            SceneTogetherLink.expectedAt(room, hostNowMs())
        val target = room.tracks.getOrNull(expIndex) ?: return
        countPlayed(target)
        val s = player.state.value
        if (s.current?.key != target.key) {
            startGuestSync(player, room)
            return
        }
        reconcileGuestQueue(player, room)
        when {
            room.playing && !player.state.value.isPlaying &&
                !player.state.value.loading -> player.togglePlay()
            !room.playing && player.state.value.isPlaying -> player.pause()
        }
        val drift = player.currentPositionMs() - expPos
        if (abs(drift) > 1_200) player.seekTo(expPos)
    }

    /**
     * 原地把本机队列对齐到房主队列（不打断当前曲目）：
     * 先删房主队列里没有的（从后往前删、不动当前曲），
     * 再逐位移动/补齐缺失曲目。重复曲目按出现次数对齐。
     */
    private fun reconcileGuestQueue(player: PlayerController, room: SceneTogetherRoom) {
        val targetKeys = room.tracks.map { it.key }
        if (player.state.value.queue.map { it.key } == targetKeys) return
        val allowance = targetKeys.groupingBy { it }.eachCount().toMutableMap()
        val queueNow = player.state.value.queue
        val keep = BooleanArray(queueNow.size)
        queueNow.forEachIndexed { i, t ->
            val left = allowance[t.key] ?: 0
            if (left > 0) {
                keep[i] = true
                allowance[t.key] = left - 1
            }
        }
        for (i in queueNow.lastIndex downTo 0) {
            if (!keep[i] && i != player.state.value.currentIndex) {
                player.removeFromQueue(i)
            }
        }
        for (i in room.tracks.indices) {
            val curQueue = player.state.value.queue
            if (curQueue.getOrNull(i)?.key == room.tracks[i].key) continue
            val j = (i + 1 until curQueue.size)
                .firstOrNull { curQueue[it].key == room.tracks[i].key }
            if (j != null) {
                player.moveInQueue(j, i)
            } else {
                // 缺失曲目：追加到队尾再移到目标位（当前曲不断）
                player.addToQueue(room.tracks[i])
                val last = player.state.value.queue.lastIndex
                if (last > i) player.moveInQueue(last, i)
            }
        }
    }

    /** 客人首次对齐（进房/房主切歌）：整队播放到锚点推算位置。 */
    private fun startGuestSync(player: PlayerController, room: SceneTogetherRoom) {
        val (index, pos) = SceneTogetherLink.expectedAt(room, hostNowMs())
        player.playQueue(room.tracks, index, startPositionMs = pos)
        if (!room.playing) {
            scope.launch {
                var waited = 0L
                while (waited < 10_000 && !player.state.value.isPlaying) {
                    delay(200); waited += 200
                }
                // 期间可能已收到新同步更新，只暂停仍是这份快照的情况
                if (_state.value.room?.syncSeq == room.syncSeq &&
                    _state.value.room?.roomId == room.roomId &&
                    _state.value.room?.playing == false
                ) player.pause()
            }
        }
        ensureGuestLoop(player)
    }

    /**
     * 客人漂移校正循环（单实例）：每 2 秒按最新房主快照推算，
     * 曲目不一致切歌、漂移 >1.5 秒 seek；每约 6 秒拉官网 KV
     * 快照兜底（实时通道断时房主更新仍能到达，seq 单调校验
     * 保证旧快照不会把客人拉回旧锚点）。
     */
    private fun ensureGuestLoop(player: PlayerController) {
        if (job?.isActive == true) return
        job = scope.launch {
            var pollTick = 0
            while (true) {
                delay(2_000)
                val curState = _state.value
                if (curState.role != SceneTogetherRole.GUEST ||
                    curState.room == null || curState.hostLeft
                ) {
                    restoreDriftSpeed(player)
                    break
                }
                pollTick++
                // 房主掉线超 30 秒选举继任（presence 不再变化时靠这里计时触发）
                if (curState.hostOffline) {
                    maybeElectSuccessor(curState.members)
                    if (_state.value.isHost) break
                }
                val code = curState.shortCode
                if (code.isNotBlank() && pollTick % 3 == 0) {
                    val fresh = SceneTogetherShortCode.fetch(code)
                    val curRoom = _state.value.room
                    if (fresh != null && curRoom != null &&
                        fresh.roomId == curRoom.roomId &&
                        TogetherHostAuth.isPinnedAndValid(fresh) &&
                        TogetherHostAuth.isAcceptableSeq(
                            fresh.syncSeq, curRoom.syncSeq)
                    ) {
                        applySyncUpdate(player, fresh)
                        continue
                    }
                }
                val cur = _state.value.room ?: break
                val s = player.state.value
                if (s.loading) continue
                if (!cur.playing) {
                    // 房主已暂停（广播可能漏掉、KV 已更新）：跟随暂停
                    restoreDriftSpeed(player)
                    if (s.isPlaying) player.pause()
                    continue
                }
                if (!s.isPlaying) continue // 客人自己暂停，不强行拉起
                val (expIndex, expPos) =
                    SceneTogetherLink.expectedAt(cur, hostNowMs())
                val expTrack = cur.tracks.getOrNull(expIndex) ?: continue
                // 按曲目 key 判定而非下标：队列有重复曲目/刚对齐顺序时
                // 下标差不该触发整队重载把进度拉回旧锚点
                val trackMismatch = s.current?.key != expTrack.key
                val drift = if (trackMismatch) 0L
                    else player.currentPositionMs() - expPos
                _state.value = _state.value.copy(lastDriftMs = drift)
                countPlayed(expTrack)
                when {
                    trackMismatch -> {
                        restoreDriftSpeed(player)
                        player.playQueue(cur.tracks, expIndex, startPositionMs = expPos)
                        bump("已切到房主当前歌曲并对齐")
                    }
                    abs(drift) > 1_500 -> {
                        restoreDriftSpeed(player)
                        player.seekTo(expPos)
                        bump("进度漂移 ${"%.1f".format(drift / 1000.0)} 秒，已校正")
                    }
                    else -> {
                        // 小漂移变速微调追平（目标误差半秒内），不 seek
                        driftSpeedAdjust(player, drift)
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

    /**
     * 按 trackKey 在队列里定位：下标提示处正好是这首就用它
     * （队列里有重复曲目时尊重客人点的那一首），否则找离提示
     * 下标最近的同 key 位置；队列里没有返回 -1。
     */
    private fun resolveTrackIndex(
        queue: List<Track>, trackKey: String, hintIndex: Int,
    ): Int {
        if (trackKey.isBlank() || queue.isEmpty()) return -1
        if (queue.getOrNull(hintIndex)?.key == trackKey) return hintIndex
        return queue.indices.filter { queue[it].key == trackKey }
            .minByOrNull { abs(it - hintIndex.coerceAtLeast(0)) } ?: -1
    }

    /** 房主当前真实队列（播放器队列优先，房间快照兜底；快照最多 50 首）。 */
    private fun hostQueueTracks(room: SceneTogetherRoom): List<Track> =
        playerRef?.state?.value?.queue?.takeIf { it.isNotEmpty() } ?: room.tracks

    /**
     * 在审批队列里找这条申请的最新版本（合并后 mergedRequestIds
     * 会变，UI 手里的旧对象不能直接拿来删/批）。找不到 = 已被
     * 处理过（批准/拒绝/挤掉），调用方必须如实报「已处理」，
     * 不能重复播放或再发一份假结果。
     */
    private fun liveRequest(request: TogetherRequest): TogetherRequest? {
        val list = _state.value.requests
        if (request.requestId.isNotBlank()) {
            list.firstOrNull {
                request.requestId in it.allRequestIds
            }?.let { return it }
        }
        return list.firstOrNull {
            it.nickname == request.nickname && it.kind == request.kind &&
                it.trackKey == request.trackKey && it.atMs == request.atMs
        }
    }

    /**
     * 新申请进审批队列：同人同歌合并（reqId 记入 mergedRequestIds，
     * 结果逐个通知；同一 reqId 重复到达直接忽略，防 outbox 重放）。
     * 队列上限 20 条，挤掉最旧的时返回被挤掉的申请，调用方给它
     * 发「申请太多被挤掉、可重新申请」的真实结果，不让客人干等。
     */
    private fun mergeOrAddRequest(
        cur: State, req: TogetherRequest,
    ): Pair<State, List<TogetherRequest>> {
        if (req.requestId.isNotBlank()) {
            // 同一 reqId 重复到达（outbox 补发/重连重放）直接忽略，
            // 哪怕原申请已被批准/拒绝移出队列，也不重新进审批
            if (!seenRequestIds.add(req.requestId)) {
                return cur to emptyList()
            }
            if (seenRequestIds.size > 300) seenRequestIds.clear()
        }
        val dupIdx = cur.requests.indexOfFirst {
            it.nickname == req.nickname && it.kind == req.kind &&
                it.trackKey.isNotBlank() && it.trackKey == req.trackKey
        }
        if (dupIdx >= 0) {
            val old = cur.requests[dupIdx]
            val merged = old.copy(
                // 点歌位置按最新一次申请的解析结果更新（队列可能已变）
                trackIndex = if (req.kind == "track") req.trackIndex
                    else old.trackIndex,
                queueVersion = maxOf(old.queueVersion, req.queueVersion),
                mergedRequestIds = (old.mergedRequestIds + req.requestId)
                    .filter { it.isNotBlank() && it != old.requestId }
                    .distinct().take(10),
            )
            return cur.copy(
                requests = cur.requests.toMutableList()
                    .also { it[dupIdx] = merged },
                status = if (cur.silent) cur.status
                    else "${req.nickname} 又申请了一次《${req.trackName}》，已合并",
            ) to emptyList()
        }
        val next = cur.requests + req
        val evicted = if (next.size > 20) next.dropLast(20) else emptyList()
        return cur.copy(
            requests = next.takeLast(20),
            status = if (cur.silent) cur.status else if (req.isAdd) {
                "${req.nickname} 申请加歌《${req.trackName}》"
            } else "${req.nickname} 点歌《${req.trackName}》",
        ) to evicted
    }

    private fun handleRoomEvent(event: String, payload: org.json.JSONObject) {
        val cur = _state.value
        if (cur.room == null) return
        when (event) {
            "chat", "emoji" -> {
                // 聊天/点歌无身份签名（客人无密钥），只做长度上限防刷屏撑爆状态
                val msgId = payload.optString("msgId").take(64)
                // outbox 补发可能与首发重复到达，按 msgId 去重
                if (msgId.isNotBlank() && !seenChatIds.add(msgId)) return
                if (seenChatIds.size > 300) seenChatIds.clear()
                val msg = TogetherChatMsg(
                    nickname = payload.optString("nickname")
                        .ifBlank { "成员" }.take(32),
                    text = payload.optString("text").take(500),
                    atMs = payload.optLong("at", System.currentTimeMillis()),
                    id = msgId,
                )
                if (msg.text.isBlank()) return
                _state.value = bumpUnread(
                    cur.copy(chat = (cur.chat + msg).takeLast(100)))
            }
            "host_left" -> {
                // 房主离开：必须房主私钥签名（pin 公钥验签+时效窗），
                // 知道口令的人伪造/重放不了。收到后进明确结束态：
                // 停漂移校正、名单标房主已离开、当前队列可继续本地听。
                if (cur.isHost || cur.hostLeft) return
                val room = cur.room ?: return
                val at = payload.optLong("at", 0)
                val sig = payload.optString("sig")
                if (!TogetherHostAuth.verifyHostEvent(
                        room.roomId, "host_left", at, sig)
                ) return
                job?.cancel(); job = null
                val sys = TogetherChatMsg(
                    "系统", "房主已离开，房间结束。可以继续听当前队列，或退出房间。",
                    System.currentTimeMillis())
                _state.value = bumpUnread(cur.copy(
                    hostLeft = true,
                    hostOffline = false,
                    members = cur.members.map {
                        if (it.role == SceneTogetherRole.HOST) {
                            it.copy(origin = "已离开")
                        } else it
                    },
                    chat = (cur.chat + sys).takeLast(100),
                    status = if (cur.silent) cur.status
                        else "房主已离开，房间结束（当前队列可继续本地播放）",
                ))
            }
            "request_track" -> {
                if (!cur.isHost) return
                val room = cur.room ?: return
                val nickname = payload.optString("nickname")
                    .ifBlank { "成员" }.take(32)
                val hintIndex = payload.optInt("index", -1)
                val name = payload.optString("name").take(120)
                val reqId = payload.optString("reqId").take(64)
                if (reqId.isNotBlank() && reqId in seenRequestIds) return
                // 新版带 trackKey+queueVersion；旧版只有 index+name。
                val trackKey = payload.optString("trackKey").take(160)
                val queueVersion = payload.optInt("queueVersion", 0)
                    .coerceAtLeast(0)
                val queue = hostQueueTracks(room)
                // 按 key 校验：队列增删重排后下标会漂，key 不会。
                // 旧版无 key 时只认「下标处歌名与申请一致」，对不上
                // 说明队列已变、无法确认点的是哪首，宁可回绝也不错播。
                val resolvedIndex: Int
                val resolvedTrack: Track?
                if (trackKey.isNotBlank()) {
                    // 只认房主当前真实队列：快照滞后时歌可能已被房主
                    // 删掉，拿旧快照兜底会把删掉的歌又播回来
                    resolvedIndex = resolveTrackIndex(queue, trackKey, hintIndex)
                    resolvedTrack = queue.getOrNull(resolvedIndex)
                } else {
                    val atHint = queue.getOrNull(hintIndex)
                    if (atHint != null && name.isNotBlank() &&
                        atHint.name == name
                    ) {
                        resolvedTrack = atHint
                        resolvedIndex = resolveTrackIndex(
                            queue, atHint.key, hintIndex)
                    } else {
                        resolvedTrack = null
                        resolvedIndex = -1
                    }
                }
                if (resolvedTrack == null) {
                    // 点的歌已不在队列（或旧版下标已对不上）：立刻回
                    // 真实结果，客人保留申请可重申请；不进审批队列
                    // 让房主批一条注定播错/播不了的申请。无 reqId 的
                    // 极旧版客人收不到回执，只能丢弃。
                    if (reqId.isNotBlank()) {
                        seenRequestIds.add(reqId)
                        if (seenRequestIds.size > 300) seenRequestIds.clear()
                        broadcastRequestResult(
                            TogetherRequest(
                                nickname = nickname,
                                trackIndex = hintIndex,
                                trackName = name.ifBlank { "这首歌" },
                                atMs = System.currentTimeMillis(),
                                requestId = reqId,
                                trackKey = trackKey,
                                queueVersion = queueVersion,
                            ),
                            approved = false, reason = "track_gone",
                        )
                    }
                    if (!cur.silent) {
                        _state.value = cur.copy(
                            status = "$nickname 点的《${name.ifBlank { "歌曲" }}》" +
                                "已不在队列里，已通知对方重新申请",
                        )
                    }
                    return
                }
                val req = TogetherRequest(
                    nickname = nickname,
                    trackIndex = resolvedIndex,
                    trackName = resolvedTrack.name,
                    atMs = System.currentTimeMillis(),
                    track = resolvedTrack,
                    requestId = reqId,
                    trackKey = resolvedTrack.key,
                    queueVersion = queueVersion,
                )
                if (cur.allowGuestSkip) {
                    // 房主开了客人切歌：直接切，不进审批队列
                    val player = playerRef
                    if (player != null) {
                        player.playQueue(hostQueueTracks(room), resolvedIndex)
                        noteAttribution(resolvedTrack.key, nickname)
                        broadcastRequestResult(
                            req, approved = true, reason = "approved_track")
                        if (!cur.silent) {
                            _state.value = cur.copy(
                                status = "$nickname 切到了《${resolvedTrack.name}》")
                        }
                        scope.launch { delay(600); hostSync(player) }
                        return
                    }
                }
                val (next, evicted) = mergeOrAddRequest(cur, req)
                _state.value = next
                evicted.forEach {
                    broadcastRequestResult(
                        it, approved = false, reason = "request_expired")
                }
            }
            "request_add" -> {
                // 客人搜歌加歌申请：曲目字段逐项校验+截断，本地歌/空 id 直接丢弃；
                // 同一人对同一首歌的重复申请合并为一条（结果逐个 reqId 通知）
                if (!cur.isHost) return
                if (!cur.allowGuestAdd) {
                    // 房主关了客人加歌：明确回绝，不进审批队列装没看见
                    val reqId0 = payload.optString("reqId").take(64)
                    if (reqId0.isNotBlank()) {
                        broadcastRequestResult(
                            TogetherRequest(
                                nickname = payload.optString("nickname")
                                    .ifBlank { "成员" }.take(32),
                                trackIndex = -1,
                                trackName = payload.optJSONObject("track")
                                    ?.optString("name")?.take(120) ?: "这首歌",
                                atMs = System.currentTimeMillis(),
                                kind = "add", requestId = reqId0,
                            ),
                            approved = false, reason = "add_disabled",
                        )
                    }
                    return
                }
                val trackObj = payload.optJSONObject("track") ?: return
                val raw = try { Track.fromJson(trackObj) } catch (e: Exception) { return }
                if (raw.id.isBlank() || raw.name.isBlank() || raw.source == "local") return
                val track = raw.copy(
                    id = raw.id.take(128),
                    name = raw.name.take(120),
                    artists = raw.artists.take(8).map { it.take(64) },
                    album = raw.album.take(120),
                    source = raw.source.take(32),
                    picId = raw.picId.take(128),
                    urlId = raw.urlId.take(128),
                    lyricId = raw.lyricId.take(128),
                    coverUrl = raw.coverUrl
                        .takeIf { it.startsWith("http") }?.take(1024) ?: "",
                    // extra 是音源解析要透传的平台私有字段，保留；
                    // 超长说明数据异常，整段丢弃而不是截断成坏 JSON
                    extra = raw.extra.takeIf { it.length <= 8192 } ?: "",
                    localUri = "",
                    durationMs = raw.durationMs.coerceIn(0, 86_400_000L),
                )
                val req = TogetherRequest(
                    nickname = payload.optString("nickname")
                        .ifBlank { "成员" }.take(32),
                    trackIndex = -1,
                    trackName = track.name,
                    atMs = System.currentTimeMillis(),
                    kind = "add",
                    track = track,
                    requestId = payload.optString("reqId").take(64),
                    trackKey = track.key,
                    queueVersion = payload.optInt("queueVersion", 0)
                        .coerceAtLeast(0),
                )
                // 全员可加歌（房主可关）：开着就直接入队+标注点歌人，
                // 不走审批；同一人 5 秒内只自动入一首防刷队列
                val player = playerRef
                val nowMs = System.currentTimeMillis()
                val lastAuto = lastAutoAddAt[req.nickname] ?: 0
                if (player != null && nowMs - lastAuto >= 5_000) {
                    lastAutoAddAt[req.nickname] = nowMs
                    val already = player.state.value.queue
                        .any { it.key == track.key }
                    if (!already) player.enqueue(listOf(track))
                    noteAttribution(track.key, req.nickname)
                    broadcastRequestResult(
                        req, approved = true,
                        reason = if (already) "already_in_queue"
                            else "approved_add")
                    if (!cur.silent) {
                        _state.value = _state.value.copy(
                            status = "${req.nickname} 加了《${track.name}》到队列")
                    }
                    scope.launch { delay(300); hostSync(player) }
                    return
                }
                val (next, evicted) = mergeOrAddRequest(cur, req)
                _state.value = next
                evicted.forEach {
                    broadcastRequestResult(
                        it, approved = false, reason = "request_expired")
                }
            }
            "request_result" -> {
                // 房主审批结果：只认自己发出的申请（reqId 匹配），
                // 昵称撞名也不会误报；旧版客人忽略此事件（兼容）
                val reqId = payload.optString("reqId")
                if (reqId.isBlank() || reqId !in myRequestIds) return
                myRequestIds.remove(reqId)
                val approved = payload.optBoolean("approved", false)
                val name = payload.optString("name").take(120)
                val kind = payload.optString("kind")
                // reason 是新字段：旧版房主不带，按 approved+kind 兜底文案；
                // 未知 reason 不编造细节，回落通用说法。
                val text = when (payload.optString("reason")) {
                    "approved_track" -> "房主已通过点歌，正在播放《$name》"
                    "approved_add" -> "房主已通过《$name》，已加入队列"
                    "approved_add_hidden" ->
                        "房主已通过《$name》并加入队列，但房间队列较长，" +
                            "你这边暂时可能看不到"
                    "already_in_queue" -> "《$name》已经在队列里了，不用重复加"
                    "track_gone" ->
                        "《$name》已经不在房间队列里了，这次没播成，" +
                            "可以重新申请"
                    "request_expired" ->
                        "申请《$name》时待审批的太多了，这条被挤掉了，" +
                            "可以重新申请"
                    "add_failed" -> "《$name》没能加入队列，可以重新申请"
                    "add_disabled" -> "房主关了客人加歌，这次没加上"
                    "rejected" -> "房主未通过《$name》，可以重新申请"
                    else -> if (approved) {
                        if (kind == "add") "房主已通过《$name》，已加入队列"
                        else "房主已通过点歌，正在播放《$name》"
                    } else "房主未通过《$name》，可以重新申请"
                }
                val sys = TogetherChatMsg(
                    "系统", text, System.currentTimeMillis(), mine = false)
                _state.value = bumpUnread(cur.copy(
                    chat = (cur.chat + sys).takeLast(100),
                    // 被拒保留申请记录供一键重申请；通过则清掉
                    myRequests = if (approved) {
                        cur.myRequests.filter { it.requestId != reqId }
                    } else {
                        cur.myRequests.map {
                            if (it.requestId == reqId) {
                                it.copy(status = "rejected")
                            } else it
                        }
                    },
                    status = if (cur.silent) cur.status else text,
                ))
            }
            "room_settings" -> {
                if (cur.isHost) return
                val room = cur.room ?: return
                val allowAdd = payload.optBoolean("allowGuestAdd", true)
                val allowSkip = payload.optBoolean("allowGuestSkip", false)
                val at = payload.optLong("at", 0)
                if (!TogetherHostAuth.verifyHostPayload(
                        room.roomId, "room_settings", at,
                        settingsCanonical(allowAdd, allowSkip),
                        payload.optString("sig"))
                ) return
                _state.value = cur.copy(
                    allowGuestAdd = allowAdd, allowGuestSkip = allowSkip)
            }
            "queue_attribution" -> {
                if (cur.isHost) return
                val room = cur.room ?: return
                val mapObj = payload.optJSONObject("map") ?: return
                val map = mutableMapOf<String, String>()
                val keys = mapObj.keys()
                while (keys.hasNext() && map.size < 100) {
                    val k = keys.next()
                    map[k.take(160)] = mapObj.optString(k).take(32)
                }
                val at = payload.optLong("at", 0)
                if (!TogetherHostAuth.verifyHostPayload(
                        room.roomId, "queue_attribution", at,
                        attributionCanonical(map), payload.optString("sig"))
                ) return
                // 点歌人计数同步（小票「谁点最多」客人视角也准）
                requesterCounts.clear()
                map.values.forEach {
                    requesterCounts[it] = (requesterCounts[it] ?: 0) + 1
                }
                _state.value = cur.copy(queueAttribution = map)
            }
            "host_transfer" -> handleHostTransfer(payload)
            "kick" -> {
                if (cur.isHost) return
                val room = cur.room ?: return
                val key = payload.optString("key")
                val nick = payload.optString("nickname")
                val at = payload.optLong("at", 0)
                if (!TogetherHostAuth.verifyHostPayload(
                        room.roomId, "kick", at,
                        "key=$key;nick=$nick", payload.optString("sig"))
                ) return
                val mine = key == TogetherRealtime.ownPresenceKey ||
                    (key.isBlank() && nick == cur.myNickname)
                if (!mine) return
                leave()
                _state.value = _state.value.copy(
                    status = "你已被房主移出房间")
            }
            "voice" -> {
                // 语音条（非实时连麦）：Base64 音频落缓存，点按播放
                val msgId = payload.optString("msgId").take(64)
                if (msgId.isNotBlank() && !seenChatIds.add(msgId)) return
                if (seenChatIds.size > 300) seenChatIds.clear()
                val durMs = payload.optLong("durMs", 0)
                val b64 = payload.optString("audioB64")
                if (durMs !in 1..60_000 || b64.isBlank() ||
                    b64.length > 500_000) return
                val ctx = storeRef?.appContext ?: return
                val bytes = try {
                    android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                } catch (e: Exception) { return }
                if (bytes.isEmpty() || bytes.size > 360_000) return
                val dir = java.io.File(ctx.cacheDir, "together-voice")
                    .apply { mkdirs() }
                val file = java.io.File(
                    dir, "v-${msgId.ifBlank { System.currentTimeMillis().toString() }}.m4a")
                try { file.writeBytes(bytes) } catch (e: Exception) { return }
                val msg = TogetherChatMsg(
                    nickname = payload.optString("nickname")
                        .ifBlank { "成员" }.take(32),
                    text = "[语音]",
                    atMs = payload.optLong("at", System.currentTimeMillis()),
                    id = msgId,
                    voicePath = file.absolutePath, voiceDurMs = durMs,
                )
                _state.value = bumpUnread(
                    cur.copy(chat = (cur.chat + msg).takeLast(100)))
            }
        }
    }

    /**
     * 发送聊天/表情：已连接才算发出；断线进 outbox 并在气泡上标
     * 「未送达·重连后自动补发」，绝不假发送成功。
     */
    fun sendChat(text: String) {
        val cur = _state.value
        val t = text.trim()
        if (t.isBlank() || cur.room == null) return
        val msgId = "m${System.currentTimeMillis()}-${(1000..9999).random()}"
        seenChatIds.add(msgId)
        val sent = broadcastOrQueue(
            if (t.length <= 4 && t.any { it.code > 0x2000 }) "emoji" else "chat",
            org.json.JSONObject().apply {
                put("nickname", cur.myNickname); put("text", t)
                put("at", System.currentTimeMillis()); put("msgId", msgId)
            },
            chatId = msgId,
        )
        val msg = TogetherChatMsg(
            cur.myNickname, t, System.currentTimeMillis(), mine = true,
            id = msgId,
            delivery = if (sent) TogetherDelivery.SENT
                else TogetherDelivery.PENDING,
        )
        _state.value = cur.copy(
            chat = (cur.chat + msg).takeLast(100),
            status = if (sent || cur.silent) cur.status
                else "当前断线，消息未送达，重连后自动补发",
        )
    }

    private fun newRequestId(): String =
        "${System.currentTimeMillis()}-${(1000..9999).random()}"

    /**
     * 成员点歌：申请切到队列里的某首。带 trackKey + queueVersion
     * （申请时看到的 syncSeq），同时保留 index + name 兼容旧版房主
     * （旧版忽略多余字段、按下标播；新版房主按 key 校验不错播）。
     * 同一首歌已有待审批/未送达申请时不重复发，如实回「已申请过」；
     * 之前被拒的同歌申请会被这次新申请替换（即重申请）。
     */
    fun requestTrack(index: Int): TogetherActionResult {
        val cur = _state.value
        val room = cur.room
            ?: return TogetherActionResult(false, "不在房间里，没法点歌")
        if (cur.isHost) {
            return TogetherActionResult(false, "你是房主，直接点队列就能切歌")
        }
        if (cur.hostLeft) {
            return TogetherActionResult(false, "房主已离开，房间结束了")
        }
        val track = room.tracks.getOrNull(index)
            ?: return TogetherActionResult(
                false, "队列已经变了，这首歌不在当前队列里")
        val existing = cur.myRequests.firstOrNull {
            it.kind == "track" && it.trackKey == track.key &&
                it.status in listOf("pending", "undelivered")
        }
        if (existing != null) {
            val msg = if (existing.status == "undelivered") {
                "《${track.name}》的点歌还没送达，重连后会自动补发"
            } else "已经向房主点过《${track.name}》了，等房主处理"
            if (!cur.silent) _state.value = cur.copy(status = msg)
            return TogetherActionResult(true, msg)
        }
        val reqId = newRequestId()
        myRequestIds.add(reqId)
        val sent = broadcastOrQueue(
            "request_track",
            org.json.JSONObject().apply {
                put("v", 2); put("reqId", reqId)
                put("nickname", cur.myNickname); put("index", index)
                put("name", track.name)
                put("trackKey", track.key)
                put("queueVersion", room.syncSeq)
            },
            requestId = reqId,
        )
        val nextMine = (cur.myRequests.filter {
            !(it.kind == "track" && it.trackKey == track.key)
        } + MyTogetherRequest(
            requestId = reqId, kind = "track", trackIndex = index,
            track = track, trackName = track.name,
            status = if (sent) "pending" else "undelivered",
            trackKey = track.key, queueVersion = room.syncSeq,
        )).takeLast(20)
        myRequestIds.retainAll(nextMine.map { it.requestId }.toSet())
        val msg = when {
            !sent -> "当前断线，点歌未送达，重连后自动补发"
            cur.allowGuestSkip -> "正在切到《${track.name}》"
            else -> "已向房主点歌《${track.name}》"
        }
        _state.value = cur.copy(
            myRequests = nextMine,
            status = if (cur.silent) cur.status else msg,
        )
        // ok=申请已受理（已发出或已进断线补发队列），message 区分两者
        return TogetherActionResult(true, msg)
    }

    /**
     * 客人搜歌申请加歌：把曲目发给房主审批，通过后入队。
     * 房主是旧版时不认识 request_add、不会有回音，文案如实说是「已申请」。
     * 本地歌没有可分享的音源信息，直接拒绝。返回是否已发出
     * （已有同歌待审批申请时不重复发，返回 true 表示申请确实在路上）。
     * extra 保留透传（音源解析要用），只清本机 localUri。
     */
    fun requestAddTrack(track: Track): Boolean {
        val cur = _state.value
        val room = cur.room ?: return false
        if (cur.isHost || cur.hostLeft) return false
        if (track.source == "local" || track.id.isBlank()) return false
        val existing = cur.myRequests.firstOrNull {
            it.kind == "add" && it.trackKey == track.key &&
                it.status in listOf("pending", "undelivered")
        }
        if (existing != null) {
            if (!cur.silent) {
                _state.value = cur.copy(
                    status = if (existing.status == "undelivered") {
                        "《${track.name}》的申请还没送达，重连后会自动补发"
                    } else "已经申请过《${track.name}》了，等房主通过",
                )
            }
            return true
        }
        val reqId = newRequestId()
        myRequestIds.add(reqId)
        val sent = broadcastOrQueue(
            "request_add",
            org.json.JSONObject().apply {
                put("v", 2); put("reqId", reqId)
                put("nickname", cur.myNickname)
                put("at", System.currentTimeMillis())
                put("trackKey", track.key)
                put("queueVersion", room.syncSeq)
                put("track", track.copy(localUri = "").toJson())
            },
            requestId = reqId,
        )
        val nextMine = (cur.myRequests.filter {
            !(it.kind == "add" && it.trackKey == track.key)
        } + MyTogetherRequest(
            requestId = reqId, kind = "add", track = track,
            trackName = track.name,
            status = if (sent) "pending" else "undelivered",
            trackKey = track.key, queueVersion = room.syncSeq,
        )).takeLast(20)
        myRequestIds.retainAll(nextMine.map { it.requestId }.toSet())
        _state.value = cur.copy(
            myRequests = nextMine,
            status = if (cur.silent) cur.status else if (sent) {
                "已向房主申请加歌《${track.name}》，等房主通过"
            } else "当前断线，申请未送达，重连后自动补发",
        )
        return true
    }

    /**
     * 被拒的申请一键重申请（新 reqId，旧记录在新申请发出后替换）。
     * 点歌按 trackKey 在当前房间队列里重新定位——队列变过也不
     * 会点到旧下标上的另一首歌；歌已不在队列时保留被拒记录
     * 并返回 false，不假装重申请成功。
     */
    fun reapplyRequest(requestId: String): Boolean {
        val cur = _state.value
        val req = cur.myRequests
            .firstOrNull { it.requestId == requestId } ?: return false
        if (req.status == "pending") return false
        return when {
            req.kind == "add" && req.track != null ->
                requestAddTrack(req.track)
            req.kind == "track" -> {
                val key = req.trackKey.ifBlank { req.track?.key ?: "" }
                val idx = cur.room?.tracks
                    ?.let { resolveTrackIndex(it, key, req.trackIndex) }
                    ?: -1
                if (idx < 0) {
                    if (!cur.silent) {
                        _state.value = cur.copy(
                            status = "《${req.trackName}》已不在房间队列里，" +
                                "暂时没法重新点歌",
                        )
                    }
                    false
                } else {
                    requestTrack(idx).ok
                }
            }
            else -> false
        }
    }

    /**
     * 房主把审批结果回给申请人：合并过的申请逐个 reqId 通知，
     * reason 写明真实原因（旧版客人忽略多余字段，只看 approved）。
     * 回执走 outbox，房主断线时客人不会永远等不到结果。
     */
    private fun broadcastRequestResult(
        request: TogetherRequest, approved: Boolean, reason: String,
    ) {
        for (reqId in request.allRequestIds) {
            broadcastOrQueue(
                "request_result",
                org.json.JSONObject().apply {
                    put("v", 2); put("reqId", reqId)
                    put("nickname", request.nickname)
                    put("name", request.trackName)
                    put("kind", request.kind)
                    put("approved", approved)
                    put("reason", reason)
                },
            )
        }
    }

    /**
     * 房主批准申请，返回真实结果（页面据此提示，不假成功）：
     * - 点歌（track）：按 trackKey 在当前真实队列里定位再切歌，
     *   队列变过也播对的那首；歌已不在队列则不播放、回
     *   track_gone，客人保留申请可重申请；
     * - 加歌（add）：入队后校验确实在队列里才报通过；已在队列
     *   报 already_in_queue；入队失败回 add_failed 可重申请。
     * 申请已被处理过（重复点批准）直接报已处理，不重复播放/入队。
     */
    fun approveRequest(
        player: PlayerController, request: TogetherRequest,
    ): TogetherActionResult {
        val cur = _state.value
        val room = cur.room
            ?: return TogetherActionResult(false, "不在房间里")
        if (!cur.isHost) {
            return TogetherActionResult(false, "只有房主能审批申请")
        }
        val live = liveRequest(request)
            ?: return TogetherActionResult(
                false, "这条申请已经处理过了")
        if (live.isAdd) {
            val track = live.track!!
            // 只认播放器真实队列：快照里有但房主已删掉的歌不算已在队列
            val already = player.state.value.queue
                .any { it.key == track.key }
            if (!already) player.enqueue(listOf(track))
            val inQueueNow = player.state.value.queue
                .any { it.key == track.key }
            if (inQueueNow) noteAttribution(track.key, live.nickname)
            _state.value = cur.copy(
                requests = cur.requests - live,
                status = if (cur.silent) cur.status else when {
                    already -> "《${track.name}》已在队列里"
                    inQueueNow ->
                        "已通过 ${live.nickname} 的加歌《${track.name}》"
                    else -> "《${track.name}》没能加入队列"
                },
            )
            if (!already && !inQueueNow) {
                broadcastRequestResult(
                    live, approved = false, reason = "add_failed")
                return TogetherActionResult(
                    false, "《${track.name}》没能加入队列，已通知申请人")
            }
            // 房间快照最多带 50 首可分享曲目：新歌排在 50 名外时
            // 成员端暂时看不到，结果里如实说明，不假装全员可见
            val shareableIndex = player.state.value.queue
                .filter { it.source != "local" && it.localUri.isBlank() }
                .indexOfFirst { it.key == track.key }
            val hidden = !already &&
                shareableIndex >= SceneTogetherLink.MAX_TRACKS
            broadcastRequestResult(
                live, approved = true,
                reason = when {
                    already -> "already_in_queue"
                    hidden -> "approved_add_hidden"
                    else -> "approved_add"
                },
            )
            scope.launch {
                delay(300)
                val synced = hostSync(player)
                if (synced != null &&
                    synced.tracks.none { it.key == track.key } &&
                    !_state.value.silent
                ) {
                    _state.value = _state.value.copy(
                        status = "《${track.name}》已入本机队列，但房间队列已满 " +
                            "${SceneTogetherLink.MAX_TRACKS} 首，成员端暂时看不到")
                }
            }
            return TogetherActionResult(
                true,
                when {
                    already -> "《${track.name}》已经在队列里了"
                    hidden -> "已通过，《${track.name}》已入队" +
                        "（队列较长，成员端暂时可能看不到）"
                    else -> "已通过，《${track.name}》已入队"
                },
            )
        }
        // 点歌：在播放器真实队列里按 key 定位（快照最多 50 首且
        // 可能滞后，拿它兜底会复活房主已删的歌）；仅当播放器
        // 队列为空时才用房间快照整队恢复。找不到 = 歌已不在队列
        val playerQueue = player.state.value.queue
        var targetQueue = playerQueue
        var targetIndex = resolveTrackIndex(
            playerQueue, live.trackKey, live.trackIndex)
        if (targetIndex < 0 && playerQueue.isEmpty()) {
            targetQueue = room.tracks
            targetIndex = resolveTrackIndex(
                room.tracks, live.trackKey, live.trackIndex)
        }
        if (targetIndex < 0) {
            _state.value = cur.copy(
                requests = cur.requests - live,
                status = if (cur.silent) cur.status
                    else "《${live.trackName}》已不在队列里，没有播放",
            )
            broadcastRequestResult(
                live, approved = false, reason = "track_gone")
            return TogetherActionResult(
                false,
                "队列里已经没有《${live.trackName}》了，没有播放，" +
                    "已通知申请人重新申请",
            )
        }
        val target = targetQueue[targetIndex]
        noteAttribution(target.key, live.nickname)
        player.playQueue(targetQueue, targetIndex)
        // playQueue 同步落定当前曲目；校验播的确实是申请的那首
        if (player.state.value.current?.key != target.key) {
            _state.value = cur.copy(requests = cur.requests - live)
            broadcastRequestResult(
                live, approved = false, reason = "track_gone")
            return TogetherActionResult(
                false, "没能切到《${target.name}》，已通知申请人重新申请")
        }
        _state.value = cur.copy(
            requests = cur.requests - live,
            status = if (cur.silent) cur.status
                else "已切到 ${live.nickname} 点的《${target.name}》",
        )
        broadcastRequestResult(
            live, approved = true, reason = "approved_track")
        scope.launch {
            delay(600)
            hostSync(player)
        }
        return TogetherActionResult(true, "已切到《${target.name}》")
    }

    /**
     * 房主拒绝申请：只对仍在审批队列里的申请发拒绝回执，
     * 客人保留申请记录可一键重申请。已处理过的如实返回。
     */
    fun dismissRequest(request: TogetherRequest): TogetherActionResult {
        val cur = _state.value
        if (!cur.isHost) {
            return TogetherActionResult(false, "只有房主能审批申请")
        }
        val live = liveRequest(request)
            ?: return TogetherActionResult(false, "这条申请已经处理过了")
        _state.value = cur.copy(
            requests = cur.requests - live,
            status = if (cur.silent) cur.status
                else "已拒绝 ${live.nickname} 的《${live.trackName}》",
        )
        broadcastRequestResult(live, approved = false, reason = "rejected")
        return TogetherActionResult(
            true, "已拒绝《${live.trackName}》，对方可以重新申请")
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

    // ---------- 小票统计 ----------
    private fun resetSessionStats() {
        playedTrackKeys.clear(); playedTrackNames.clear()
        requesterCounts.clear(); lastCountedTrackKey = ""
        hostOfflineSinceMs = 0; driftSpeedActive = false
        lastAutoAddAt.clear()
    }

    /** 记录正在播的曲目（切歌时计数，小票用；同曲重复校正不重复计）。 */
    private fun countPlayed(track: Track?) {
        if (track == null || track.key == lastCountedTrackKey) return
        lastCountedTrackKey = track.key
        playedTrackKeys += track.key
        playedTrackNames += track.name
        val cur = _state.value
        if (cur.room != null) {
            _state.value = cur.copy(playedCount = playedTrackKeys.size)
        }
    }

    private fun buildSummary(cur: State): TogetherSummary? {
        val room = cur.room ?: return null
        val top = requesterCounts.maxByOrNull { it.value }
        return TogetherSummary(
            roomName = room.roomName.ifBlank { "一起听房间" },
            durationMs = (System.currentTimeMillis() - cur.joinedAtMs)
                .coerceAtLeast(0),
            playedCount = playedTrackKeys.size,
            topRequester = top?.key ?: "",
            topRequestCount = top?.value ?: 0,
            chatCount = cur.chat.count { !it.text.startsWith("房主") },
            memberCount = cur.members.size,
            trackNames = playedTrackNames.toList(),
        )
    }

    // ---------- 时钟校准 ----------
    /**
     * 把本机墙钟换算成房主墙钟：锚点 anchorAtMs 是房主墙钟，
     * 客人推算进度前先加 (房主偏移-本机偏移)。偏移由自建信令
     * ping/pong 估算（相对同一服务器），备用信令时两者为 0 不校准。
     */
    private fun hostNowMs(): Long = System.currentTimeMillis() +
        (TogetherRealtime.hostClockOffsetMs - TogetherRealtime.clockOffsetMs)
            .coerceIn(-600_000, 600_000)

    // ---------- 权限设置与队列归属（房主签名广播） ----------
    private fun settingsCanonical(allowAdd: Boolean, allowSkip: Boolean): String =
        "add=${if (allowAdd) 1 else 0};skip=${if (allowSkip) 1 else 0}"

    private fun broadcastRoomSettings() {
        val cur = _state.value
        val room = cur.room ?: return
        if (!cur.isHost) return
        val at = System.currentTimeMillis()
        val sig = TogetherHostAuth.signHostPayload(
            room.roomId, "room_settings", at,
            settingsCanonical(cur.allowGuestAdd, cur.allowGuestSkip))
        if (sig.isBlank()) return
        broadcastOrQueue("room_settings", org.json.JSONObject().apply {
            put("v", 1); put("at", at); put("sig", sig)
            put("allowGuestAdd", cur.allowGuestAdd)
            put("allowGuestSkip", cur.allowGuestSkip)
        })
    }

    /** 房主改客人权限：立即生效、记 Store 下次建房沿用、签名广播全员。 */
    fun setGuestPermissions(allowAdd: Boolean, allowSkip: Boolean) {
        val cur = _state.value
        if (!cur.isHost || cur.room == null) return
        storeRef?.putString("togetherAllowGuestAdd", if (allowAdd) "1" else "0")
        storeRef?.putString("togetherAllowGuestSkip", if (allowSkip) "1" else "0")
        _state.value = cur.copy(
            allowGuestAdd = allowAdd, allowGuestSkip = allowSkip,
            status = if (cur.silent) cur.status else
                "客人权限已更新：加歌${if (allowAdd) "开" else "关"}、" +
                    "切歌${if (allowSkip) "开" else "关"}",
        )
        broadcastRoomSettings()
    }

    private fun attributionCanonical(map: Map<String, String>): String =
        map.entries.sortedBy { it.key }
            .joinToString(";") { "${it.key}=${it.value}" }

    private fun broadcastAttribution() {
        val cur = _state.value
        val room = cur.room ?: return
        if (!cur.isHost || cur.queueAttribution.isEmpty()) return
        val at = System.currentTimeMillis()
        val sig = TogetherHostAuth.signHostPayload(
            room.roomId, "queue_attribution", at,
            attributionCanonical(cur.queueAttribution))
        if (sig.isBlank()) return
        broadcastOrQueue("queue_attribution", org.json.JSONObject().apply {
            put("v", 1); put("at", at); put("sig", sig)
            put("map", org.json.JSONObject(cur.queueAttribution))
        })
    }

    /** 记一首歌是谁点的（房主本地 + 广播全员标注）。 */
    private fun noteAttribution(trackKey: String, nickname: String) {
        if (trackKey.isBlank() || nickname.isBlank()) return
        val cur = _state.value
        if (cur.queueAttribution[trackKey] == nickname) return
        _state.value = cur.copy(
            queueAttribution = cur.queueAttribution + (trackKey to nickname))
        requesterCounts[nickname] = (requesterCounts[nickname] ?: 0) + 1
        broadcastAttribution()
    }

    // ---------- 踢人 ----------
    /**
     * 房主踢人：签名 kick 事件（诚实客户端验签后退出）+ 自建信令
     * 服务端断开封禁双保险。返回人话结果，不假成功。
     */
    fun kickMember(member: SceneTogetherMember): TogetherActionResult {
        val cur = _state.value
        val room = cur.room
            ?: return TogetherActionResult(false, "不在房间里")
        if (!cur.isHost) return TogetherActionResult(false, "只有房主能踢人")
        if (member.isMe) return TogetherActionResult(false, "不能踢自己")
        val at = System.currentTimeMillis()
        val canonical = "key=${member.presenceKey};nick=${member.nickname}"
        val sig = TogetherHostAuth.signHostPayload(
            room.roomId, "kick", at, canonical)
        val sentEvent = broadcastOrQueue("kick", org.json.JSONObject().apply {
            put("v", 1); put("at", at); put("sig", sig)
            put("key", member.presenceKey); put("nickname", member.nickname)
        })
        val sentSignal = member.presenceKey.isNotBlank() &&
            TogetherRealtime.kickMember(member.presenceKey)
        _state.value = cur.copy(
            members = cur.members.filter {
                it.presenceKey != member.presenceKey ||
                    it.nickname != member.nickname
            },
            status = if (cur.silent) cur.status
                else "已将 ${member.nickname} 移出房间",
        )
        return TogetherActionResult(
            sentEvent || sentSignal,
            if (sentEvent || sentSignal) "已将 ${member.nickname} 移出房间"
            else "当前断线，踢人指令没发出去，重连后再试",
        )
    }

    // ---------- 房主转移 ----------
    /**
     * 房主主动退出时先转移：挑入房最早、带候选公钥的客人，
     * 用旧房主私钥签授权声明广播。成功返回 true（客人端继任，
     * 房间不散）；没有合格继任者返回 false，调用方走 host_left 结束。
     */
    private fun tryTransferHost(): Boolean {
        val cur = _state.value
        val room = cur.room ?: return false
        if (!cur.isHost) return false
        val successor = cur.members
            .filter {
                !it.isMe && it.role == SceneTogetherRole.GUEST &&
                    it.candPub.isNotBlank() && it.presenceKey.isNotBlank() &&
                    it.origin == "实时在线"
            }
            .minByOrNull { it.joinedAtMs } ?: return false
        val at = System.currentTimeMillis()
        val sig = TogetherHostAuth.signTransfer(
            room.roomId, successor.candPub, successor.presenceKey,
            room.syncSeq, at)
        if (sig.isBlank()) return false
        return TogetherRealtime.broadcastEvent(
            "host_transfer", org.json.JSONObject().apply {
                put("v", 1); put("at", at); put("sig", sig)
                put("newHostKey", successor.presenceKey)
                put("newHostPub", successor.candPub)
                put("newHostName", successor.nickname)
                put("baseSeq", room.syncSeq)
                put("verified", true)
            })
    }

    /**
     * 继任者接任：提升候选密钥为房主密钥、以当前播放状态生成
     * seq 连续的新快照广播、Presence 亮新房主身份、启动房主监听。
     */
    private fun becomeHost(verified: Boolean) {
        val cur = _state.value
        val room = cur.room ?: return
        val player = playerRef ?: return
        val newPub = TogetherHostAuth.promoteCandidate(room.roomId)
        if (newPub.isBlank()) return
        job?.cancel(); job = null // 停客人漂移循环
        restoreDriftSpeed(player)
        seenHostOnline = true
        hostOfflineSinceMs = 0
        _state.value = cur.copy(
            role = SceneTogetherRole.HOST,
            hostLeft = false, hostOffline = false,
            members = cur.members.map {
                when {
                    it.isMe -> it.copy(role = SceneTogetherRole.HOST)
                    it.role == SceneTogetherRole.HOST ->
                        it.copy(role = SceneTogetherRole.GUEST, origin = "已离开")
                    else -> it
                }
            },
            status = if (verified)
                "原房主已退出，你已接任房主，房间继续"
            else
                "房主掉线超过 30 秒，你已接任房主（未经原房主签名确认），房间继续",
        )
        TogetherRealtime.updatePresence(cur.myNickname, SceneTogetherRole.HOST)
        // 以当前播放状态发新快照（seq 在旧 seq 上 +1，客人单调校验通过）
        hostSync(player)
        startHostWatch(player)
        broadcastRoomSettings()
        broadcastAttribution()
    }

    /** 客人收到转移声明：验旧房主签名后 re-pin；我是继任者则接任。 */
    private fun handleHostTransfer(payload: org.json.JSONObject) {
        val cur = _state.value
        val room = cur.room ?: return
        if (cur.isHost) return
        val at = payload.optLong("at", 0)
        if (at <= lastTransferAtMs) return // 重放旧声明不认
        val newHostPub = payload.optString("newHostPub")
        val newHostKey = payload.optString("newHostKey")
        val baseSeq = payload.optInt("baseSeq", 0)
        val verified = payload.optBoolean("verified", false)
        if (newHostPub.isBlank() || newHostKey.isBlank()) return
        if (verified) {
            val sig = payload.optString("sig")
            if (!TogetherHostAuth.verifyTransfer(
                    room.roomId, newHostPub, newHostKey, baseSeq, at, sig)
            ) return // 签名不过：伪造转移，忽略
        } else {
            // 未签名选举声明：只在房主确实已从名单消失时才认，
            // 且声明者必须是名单里入房最早的客人（诚实客户端同算一人）
            val hostPresent = cur.members.any {
                it.role == SceneTogetherRole.HOST && it.origin == "实时在线"
            }
            if (hostPresent) return
            val earliest = cur.members
                .filter {
                    it.role == SceneTogetherRole.GUEST &&
                        it.origin == "实时在线" &&
                        it.presenceKey.isNotBlank()
                }
                .minByOrNull { it.joinedAtMs } ?: return
            if (earliest.presenceKey != newHostKey) return
        }
        lastTransferAtMs = at
        val iAmSuccessor = newHostKey == TogetherRealtime.ownPresenceKey
        if (iAmSuccessor) {
            becomeHost(verified)
            return
        }
        TogetherHostAuth.repin(newHostPub, room.roomId)
        seenHostOnline = false
        hostOfflineSinceMs = 0
        val name = payload.optString("newHostName").ifBlank { "新房主" }
        _state.value = cur.copy(
            hostLeft = false, hostOffline = false,
            status = if (cur.silent) cur.status else
                "房主已转移给 $name，继续同步" +
                    if (verified) "" else "（原房主掉线选举，未经签名确认）",
        )
        // 向新房主索取当前状态补齐
        TogetherRealtime.requestState()
    }

    /**
     * 房主掉线选举：房主从名单消失超 30 秒、我是入房最早的客人
     * 且带候选公钥时，自荐接任并广播未签名声明（文案如实标注
     * 未经原房主签名确认）。房主回来（名单再现 HOST）则不触发。
     */
    private fun maybeElectSuccessor(online: List<SceneTogetherMember>) {
        val cur = _state.value
        if (cur.isHost || cur.hostLeft || cur.room == null) return
        if (hostOfflineSinceMs == 0L) return
        if (System.currentTimeMillis() - hostOfflineSinceMs < 30_000) return
        val guests = online.filter {
            it.role == SceneTogetherRole.GUEST && it.presenceKey.isNotBlank()
        }
        val earliest = guests.minByOrNull { it.joinedAtMs } ?: return
        if (earliest.presenceKey != TogetherRealtime.ownPresenceKey) return
        if (TogetherHostAuth.candidatePubKey().isBlank()) return
        val at = System.currentTimeMillis()
        lastTransferAtMs = at
        TogetherRealtime.broadcastEvent(
            "host_transfer", org.json.JSONObject().apply {
                put("v", 1); put("at", at); put("sig", "")
                put("newHostKey", TogetherRealtime.ownPresenceKey)
                put("newHostPub", TogetherHostAuth.candidatePubKey())
                put("newHostName", cur.myNickname)
                put("baseSeq", cur.lastSyncSeq)
                put("verified", false)
            })
        becomeHost(verified = false)
    }

    // ---------- 漂移微调 ----------
    private fun restoreDriftSpeed(player: PlayerController) {
        if (!driftSpeedActive) return
        driftSpeedActive = false
        player.setSpeedTransient(storeRef?.playbackSpeed ?: 1f)
    }

    /**
     * 小漂移变速微调：0.35~1.5 秒漂移按比例调速（±10% 封顶）
     * 慢慢追平，不 seek 不卡顿；回到 0.35 秒内恢复用户速度。
     * 大漂移由调用方 seek。返回是否已处理（处理了就不用 seek）。
     */
    private fun driftSpeedAdjust(player: PlayerController, driftMs: Long): Boolean {
        val base = storeRef?.playbackSpeed ?: 1f
        val absDrift = abs(driftMs)
        if (absDrift <= 350) {
            restoreDriftSpeed(player)
            return true
        }
        if (absDrift > 1_500) {
            restoreDriftSpeed(player)
            return false
        }
        val factor = (1.0 - driftMs / 10_000.0).coerceIn(0.90, 1.10)
        player.setSpeedTransient((base * factor).toFloat())
        driftSpeedActive = true
        return true
    }

    // ---------- 语音条 ----------
    /**
     * 发语音条：音频文件（AAC/m4a，≤60 秒）Base64 随事件广播，
     * 不是实时连麦——对方收到后点按播放。文件过大/读失败如实返回。
     */
    fun sendVoice(file: java.io.File, durMs: Long): TogetherActionResult {
        val cur = _state.value
        if (cur.room == null) {
            return TogetherActionResult(false, "不在房间里，没法发语音")
        }
        if (durMs <= 0 || durMs > 60_000) {
            return TogetherActionResult(false, "语音条最长 60 秒")
        }
        val bytes = try { file.readBytes() } catch (e: Exception) { null }
            ?: return TogetherActionResult(false, "语音文件读不了，没发出去")
        if (bytes.isEmpty() || bytes.size > 360_000) {
            return TogetherActionResult(
                false, "语音太长了（文件过大），录短一点再发")
        }
        val msgId = "v${System.currentTimeMillis()}-${(1000..9999).random()}"
        seenChatIds.add(msgId)
        val b64 = android.util.Base64.encodeToString(
            bytes, android.util.Base64.NO_WRAP)
        val sent = broadcastOrQueue("voice", org.json.JSONObject().apply {
            put("nickname", cur.myNickname)
            put("at", System.currentTimeMillis()); put("msgId", msgId)
            put("durMs", durMs); put("audioB64", b64)
        }, chatId = msgId)
        val msg = TogetherChatMsg(
            cur.myNickname, "[语音]", System.currentTimeMillis(), mine = true,
            id = msgId,
            delivery = if (sent) TogetherDelivery.SENT
                else TogetherDelivery.PENDING,
            voicePath = file.absolutePath, voiceDurMs = durMs,
        )
        _state.value = cur.copy(
            chat = (cur.chat + msg).takeLast(100),
            status = if (sent || cur.silent) cur.status
                else "当前断线，语音未送达，重连后自动补发",
        )
        return TogetherActionResult(
            true, if (sent) "语音已发送" else "当前断线，语音重连后自动补发")
    }

    /**
     * 退出房间：房主先广播签名 host_left 让客人进明确结束态
     * （不是默默消失、客人还对着旧锚点校正），再停通道清状态；
     * 当前播放不受影响。断线时广播发不出去，客人靠实时名单
     * 房主消失判掉线、KV 快照过期后自然结束，如实不假装已通知。
     */
    fun leave() {
        val cur = _state.value
        // 结束小票先生成（退出后页面展示）
        buildSummary(cur)?.let { _lastSummary.value = it }
        playerRef?.let { restoreDriftSpeed(it) }
        if (cur.isHost && cur.room != null) {
            // 先尝试转移房主给最早入房的客人（房间不散）；
            // 没有合格继任者才广播 host_left 结束房间
            if (tryTransferHost()) {
                // 转移声明已广播，跳过 host_left 直接清理本机
            } else {
            val at = System.currentTimeMillis()
            val sig = TogetherHostAuth.signHostEvent(
                cur.room.roomId, "host_left", at)
            if (sig.isNotBlank()) {
                TogetherRealtime.broadcastEvent(
                    "host_left",
                    org.json.JSONObject().apply {
                        put("v", 2); put("at", at); put("sig", sig)
                        put("nickname", cur.myNickname)
                    },
                )
            }
            }
        }
        job?.cancel(); job = null
        hostWatchJob?.cancel(); hostWatchJob = null
        rtCollectJob?.cancel(); rtCollectJob = null
        // 公开房退出：停心跳并删大厅行（删不掉靠 90 秒过期清理，不阻塞退出）
        stopLobbyHeartbeat(remove = true)
        synchronized(outbox) { outbox.clear() }
        seenChatIds.clear()
        seenRequestIds.clear()
        seenHostOnline = false
        TogetherRealtime.stop()
        TogetherHostAuth.clear()
        myRequestIds.clear()
        lastDeepLinkHandled = ""
        _state.value = State(silent = _state.value.silent)
    }

    fun exitRoom() = leave()
}
