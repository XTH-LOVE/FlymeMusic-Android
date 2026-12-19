package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.SceneTogetherLink
import com.xthlove.flymemusic.data.SceneTogetherRole
import com.xthlove.flymemusic.data.SceneTogetherSession
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.formatDuration
import com.xthlove.flymemusic.data.quietTogether
import com.xthlove.flymemusic.player.PlayerUiState
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 45. 静默共听：一起听的安静状态展示层。
 *
 * 定位：不聊天、不弹提示、不抢注意力，只把「房间队列 /
 * 同步状态 / 成员」安静地摆出来。创建房间、链接口令加入、
 * 同步播放暂停切歌、房主控制、退出等完整一起听能力由
 * 场景组（10）在 SceneTogetherPage / SceneTogetherSession
 * 实现；本页只读其状态展示，退出与跳转复用其接口。
 *
 * 数据来源：直接映射 [SceneTogetherSession.state] 的实时模型——
 * role 判定本机是房主还是成员，members 来自 Supabase Realtime
 * Presence（实时在线名单）并合并本地登记，shortCode 为 6 位
 * 房间口令，realtime/realtimeStatus 为实时通道连接状态。
 * 房主暂停/切歌经实时广播自动到达成员，不再需要重发链接；
 * 实时通道未连通时回落链接锚点推算，页面如实标注连接状态。
 */

/** 成员展示项。onlineKnown=false 表示在线状态无数据源，不假装在线。 */
data class QuietMember(
    val name: String,
    val roleLabel: String,
    val isSelf: Boolean = false,
    val onlineKnown: Boolean = false,
    val online: Boolean = false,
)

/** 静默共听展示快照：UI 只认这个模型，与一起听实现解耦。 */
data class QuietTogetherSnapshot(
    val inRoom: Boolean,
    val hostName: String = "",
    /** 6 位房间口令（Supabase 实时房间）；纯长链接加入时为房间号。 */
    val roomCode: String? = null,
    /** 本机是否房主（session.role == HOST）。 */
    val isHost: Boolean = false,
    /** Supabase Realtime 实时通道是否已连接。 */
    val realtime: Boolean = false,
    val realtimeStatus: String = "",
    val queue: List<Track> = emptyList(),
    /** 按锚点推算房主此刻应播到的下标/进度。 */
    val expectedIndex: Int = -1,
    val expectedPositionMs: Long = 0,
    /** 房主最近一次同步快照是否在播（实时广播持续刷新）。 */
    val hostPlayingSnapshot: Boolean = false,
    val anchorAtMs: Long = 0,
    val joinedAtMs: Long = 0,
    val lastDriftMs: Long = 0,
    val corrections: Int = 0,
    val status: String = "",
    /** 成员名单：Presence 实时在线 + 本地登记（来源在 roleLabel 标注）。 */
    val knownMembers: List<QuietMember> = emptyList(),
    /** 成员总数（实时名单人数；未连通时为已知登记人数）。 */
    val memberCount: Int? = null,
)

/** Supabase 实时模型 → 展示快照：房主/成员/口令/连接状态全部读会话真实状态。 */
internal fun quietSnapshotFrom(
    session: SceneTogetherSession.State,
    nowMs: Long,
): QuietTogetherSnapshot {
    val room = session.room ?: return QuietTogetherSnapshot(inRoom = false)
    val (expIndex, expPos) = SceneTogetherLink.expectedAt(room, nowMs)
    val members = session.members.map { m ->
        val isSelf = m.origin.startsWith("本机") ||
            (m.origin == "实时在线" && m.nickname == session.myNickname &&
                m.role == session.role)
        QuietMember(
            name = m.nickname.ifBlank { "成员" },
            roleLabel = buildString {
                append(if (m.role == SceneTogetherRole.HOST) "房主" else "成员")
                if (isSelf) append(" · 本机")
                if (m.origin == "本地登记") append(" · 本地登记")
            },
            isSelf = isSelf,
            onlineKnown = m.origin == "实时在线" || isSelf,
            online = m.origin == "实时在线" || isSelf,
        )
    }.ifEmpty {
        // 会话刚建/刚加入、Presence 名单未到时，先列房主与本机占位
        listOf(
            QuietMember(
                name = room.hostName.ifBlank { "房主" },
                roleLabel = "房主",
                isSelf = session.isHost,
                onlineKnown = session.isHost,
                online = session.isHost,
            ),
        )
    }
    return QuietTogetherSnapshot(
        inRoom = true,
        hostName = room.hostName,
        roomCode = session.shortCode.ifBlank { room.roomId }.ifBlank { null },
        isHost = session.isHost,
        realtime = session.realtime,
        realtimeStatus = session.realtimeStatus,
        queue = room.tracks,
        expectedIndex = expIndex,
        expectedPositionMs = expPos,
        hostPlayingSnapshot = room.playing,
        anchorAtMs = room.anchorAtMs,
        joinedAtMs = session.joinedAtMs,
        lastDriftMs = session.lastDriftMs,
        corrections = session.corrections,
        status = session.status,
        knownMembers = members,
        memberCount = members.size,
    )
}

@Composable
fun QuietTogetherPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val session by SceneTogetherSession.state.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    var quiet by remember(settingsVer) { mutableStateOf(vm.store.quietTogether) }
    var shareContent by remember { mutableStateOf<UnifiedShareContent?>(null) }
    // 每秒刷新推算位置（只刷新展示，不触发任何同步动作）
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(session.room) {
        while (session.room != null) {
            delay(1_000)
            nowMs = System.currentTimeMillis()
        }
    }
    val snap = remember(session, nowMs) { quietSnapshotFrom(session, nowMs) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "静默共听")
            Text(
                "安安静静一起听：这里只展示房间队列与同步状态，" +
                    "不聊天、不弹提示。创建房间、口令加入与房主控制在「一起听」页。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))

            if (!snap.inRoom) {
                EmptyCard(
                    "还没加入一起听",
                    "去一起听页创建房间，或用 6 位口令/链接加入，" +
                        "加入后这里会安静地显示同步状态",
                    action = "去一起听",
                ) { vm.navigate(SceneTogether()) }
                Spacer(Modifier.height(14.dp))
                BatchBNote(
                    "说明：一起听走实时同步，房主暂停/切歌会自动" +
                        "同步给成员；加入后这里显示实时成员与同步状态。",
                )
                return@item
            }

            // ---------- 同步状态 ----------
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(10.dp).clip(CircleShape)
                                .background(
                                    if (playerState.isPlaying) c.emerald else c.ink3,
                                ),
                        )
                        Spacer(Modifier.width(8.dp))
                        BatchBCardTitle(
                            if (playerState.isPlaying) "正在共听" else "共听已暂停（本机）",
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    val expectedTrack = snap.queue.getOrNull(snap.expectedIndex)
                    if (expectedTrack != null) {
                        Text(
                            "房主此刻在播：《${expectedTrack.name}》" +
                                "${expectedTrack.artistText} · " +
                                "${formatDuration(snap.expectedPositionMs)} / " +
                                formatDuration(expectedTrack.durationMs),
                            style = FlymeType.caption, color = c.ink,
                        )
                    }
                    val localTrack = playerState.current
                    if (localTrack != null) {
                        Text(
                            "本机正在播：《${localTrack.name}》" +
                                "${localTrack.artistText} · " +
                                "${formatDuration(playerState.positionMs)} / " +
                                formatDuration(
                                    if (playerState.durationMs > 0) {
                                        playerState.durationMs
                                    } else {
                                        localTrack.durationMs
                                    },
                                ),
                            style = FlymeType.caption, color = c.ink2,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        syncStatusLine(snap, playerState),
                        style = FlymeType.caption, color = c.ink2,
                    )
                    if (!quiet) {
                        Spacer(Modifier.height(6.dp))
                        BatchBNote(
                            "同步细节：" +
                                (if (snap.realtime) "实时通道已连接，房主动作自动同步；"
                                 else "实时通道未连接（${snap.realtimeStatus.ifBlank { "连接中" }}），" +
                                     "暂按最近快照推算；") +
                                "最近同步 ${formatClock(snap.anchorAtMs)}，" +
                                "房主${if (snap.hostPlayingSnapshot) "在播" else "暂停"}；" +
                                "本机 ${formatClock(snap.joinedAtMs)} 加入，" +
                                "已自动校正 ${snap.corrections} 次" +
                                if (snap.lastDriftMs != 0L) {
                                    "，上次漂移 " +
                                        "${"%.1f".format(snap.lastDriftMs / 1000.0)} 秒"
                                } else {
                                    ""
                                } +
                                "。校正粒度约 1.5 秒，做不到同声道级同步。",
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Row {
                        InkPillButton(
                            if (playerState.isPlaying) "暂停本机" else "继续播放",
                        ) { vm.player.togglePlay() }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "退出共听",
                            style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold, color = c.ink2,
                            modifier = Modifier
                                .flymeClickable("退出一起听") {
                                    SceneTogetherSession.leave()
                                    vm.toast("已退出一起听，音乐继续本机播放")
                                }
                                .padding(horizontal = 10.dp, vertical = 12.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    BatchBNote(
                        if (snap.isHost) {
                            "你是房主：暂停/继续/切歌会经实时通道自动同步给成员。"
                        } else {
                            "房主暂停或切歌会实时同步到你这边；" +
                                "本机暂停只影响你自己，恢复后自动追回房主进度。"
                        },
                    )
                }
            }
            Spacer(Modifier.height(14.dp))

            // ---------- 成员（已知信息 + 限制说明） ----------
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    BatchBCardTitle("成员")
                    Spacer(Modifier.height(4.dp))
                    BatchBNote(
                        when {
                            snap.realtime ->
                                "实时在线名单，共 ${snap.memberCount ?: 0} 人。"
                            snap.memberCount != null ->
                                "实时通道未连接，下面是已知成员（共 ${snap.memberCount} 人），" +
                                    "连通后自动刷新为实时名单。"
                            else -> "成员名单同步中…"
                        },
                    )
                    Spacer(Modifier.height(10.dp))
                    snap.knownMembers.forEach { member ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(36.dp).clip(CircleShape)
                                    .background(c.inset),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    member.name.take(1),
                                    style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    member.name, style = FlymeType.body,
                                    fontWeight = FontWeight.Medium, color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    member.roleLabel, style = FlymeType.micro, color = c.ink3,
                                )
                            }
                            Text(
                                when {
                                    member.isSelf -> "本机"
                                    !member.onlineKnown -> "待确认"
                                    member.online -> "在线"
                                    else -> "离线"
                                },
                                style = FlymeType.micro, color = c.ink3,
                            )
                        }
                    }
                    val roomCode = snap.roomCode
                    if (roomCode != null) {
                        Spacer(Modifier.height(8.dp))
                        BatchBNote("房间口令：$roomCode")
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "分享邀请链接 ›",
                            style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                            modifier = Modifier
                                .flymeClickable("分享一起听邀请链接") {
                                    shareContent = togetherShareContent(
                                        session.room?.roomName ?: "",
                                        roomCode,
                                    )
                                }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                        )
                    }
                    if (snap.isHost && session.requests.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        BatchBNote(
                            "有 ${session.requests.size} 条点歌/加歌申请待审批，" +
                                "去一起听页处理。")
                    }
                }
            }
            Spacer(Modifier.height(14.dp))

            // ---------- 静默开关 ----------
            FlymeCard(Modifier.fillMaxWidth()) {
                BatchBSwitchRow(
                    title = "静默模式",
                    hint = if (quiet) {
                        "只看状态，不展示校正次数等细节"
                    } else {
                        "展示完整同步细节（锚点、漂移、校正次数）"
                    },
                    checked = quiet,
                ) { on ->
                    quiet = on
                    vm.store.quietTogether = on
                }
            }
            Spacer(Modifier.height(14.dp))
            BatchBCardTitle("房间队列（${snap.queue.size} 首）")
            Spacer(Modifier.height(4.dp))
            BatchBNote("高亮行是房主此刻在播的歌（实时同步）；点歌会本机切过去，不影响其他人。")
            Spacer(Modifier.height(10.dp))
        }

        if (snap.inRoom) {
            trackRows(
                tracks = snap.queue,
                coverOf = { vm.coverOf(it) },
                isFavorite = { t ->
                    vm.store.favorites.value.any { it.key == t.key }
                },
                currentKey = snap.queue.getOrNull(snap.expectedIndex)?.key,
                keyPrefix = "quiet-together",
                onPlay = { index, track ->
                    vm.player.playClicked(snap.queue, track, index)
                },
                onToggleFavorite = { vm.store.toggleFavorite(it) },
            )
            item {
                Spacer(Modifier.height(14.dp))
                Text(
                    "去一起听页（创建/加入/房主控制）›",
                    style = FlymeType.body,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    modifier = Modifier
                        .flymeClickable("打开一起听页") {
                            vm.navigate(SceneTogether())
                        }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                )
            }
        }
    }
    // 统一分享面板宿主（房间邀请）
    shareContent?.let { content ->
        UnifiedShareSheet(
            content = content,
            onToast = { vm.toast(it) },
            onDismiss = { shareContent = null },
        )
    }
}

/** 一行同步状态文案：对齐/漂移/暂停都如实说。 */
private fun syncStatusLine(
    snap: QuietTogetherSnapshot,
    playerState: PlayerUiState,
): String {
    if (!snap.hostPlayingSnapshot) {
        return if (snap.isHost) "你已暂停，成员端会同步暂停；点继续播放即恢复共听。"
        else "房主已暂停，恢复播放后会自动同步到你这边。"
    }
    if (!playerState.isPlaying && !playerState.loading) {
        return "你已暂停，恢复播放后会自动追回房主进度。"
    }
    if (playerState.loading) return "正在加载并与房主进度对齐…"
    val driftSec = snap.lastDriftMs / 1000.0
    return when {
        snap.status.isNotBlank() && snap.corrections > 0 ->
            "${snap.status}。当前与房主进度基本对齐。"
        kotlin.math.abs(driftSec) >= 0.1 ->
            "与房主进度相差约 ${"%.1f".format(kotlin.math.abs(driftSec))} 秒，" +
                "漂移超过 1.5 秒会自动校正。"
        else -> if (snap.realtime) "与房主进度基本对齐（实时同步中）。"
        else "与房主进度基本对齐（按最近快照推算，误差通常在 1.5 秒内）。"
    }
}

private fun formatClock(ms: Long): String {
    if (ms <= 0) return "未知时间"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
}
