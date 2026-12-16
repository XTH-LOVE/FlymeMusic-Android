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
 * 接口假设（与场景组对齐点，完整模型落地后只改下面的
 * [quietSnapshotFrom] 映射，页面 UI 不动）：
 * - 当前已落地模型：SceneTogetherSession.state 是
 *   State(room, joinedAtMs, lastDriftMs, corrections, status)，
 *   room 是 SceneTogetherRoom(tracks, startIndex, anchorAtMs,
 *   positionMs, playing, hostName, droppedLocal)，推算位置用
 *   SceneTogetherLink.expectedAt(room, now)，退出用
 *   SceneTogetherSession.leave()。
 * - 完整模型预期新增：房间口令/邀请码、成员列表
 *   （昵称/是否房主/在线状态）、本机角色（房主/客人）、
 *   房主控制事件（暂停/切歌同步）。映射层已预留
 *   [QuietTogetherSnapshot.roomCode] / members / isHost
 *   字段；场景组字段名确定后在映射函数里填入即可。
 *
 * 诚实边界（页面上同样明说）：当前是无服务器的链接房间，
 * 没有在线人数统计——成员区只显示已知信息（房主署名 + 你），
 * 其余明确标注「未知」，绝不编造在线人数或成员名单。
 * 房主暂停/切歌客人不会实时知道（需房主重新发链接），
 * 本机暂停也不会同步给房主。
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
    /** 房间口令/邀请码；链接房间模型下为 null（链接本身即口令）。 */
    val roomCode: String? = null,
    /** 本机是否房主；当前模型无法判定（加入者视角），为 null 表示未知。 */
    val isHost: Boolean? = null,
    val queue: List<Track> = emptyList(),
    /** 按锚点推算房主此刻应播到的下标/进度。 */
    val expectedIndex: Int = -1,
    val expectedPositionMs: Long = 0,
    /** 快照生成时房主是否在播（不是实时状态）。 */
    val hostPlayingSnapshot: Boolean = false,
    val anchorAtMs: Long = 0,
    val joinedAtMs: Long = 0,
    val lastDriftMs: Long = 0,
    val corrections: Int = 0,
    val status: String = "",
    /** 已知成员（房主署名 + 你）；完整成员列表落地后由映射层填全。 */
    val knownMembers: List<QuietMember> = emptyList(),
    /** 成员总数；无服务器统计时为 null，UI 显示「未知」不编造。 */
    val memberCount: Int? = null,
)

/** 当前链接房间模型 → 展示快照。完整一起听落地后只改这里。 */
internal fun quietSnapshotFrom(
    session: SceneTogetherSession.State,
    nowMs: Long,
): QuietTogetherSnapshot {
    val room = session.room ?: return QuietTogetherSnapshot(inRoom = false)
    val (expIndex, expPos) = SceneTogetherLink.expectedAt(room, nowMs)
    val members = mutableListOf<QuietMember>()
    members += QuietMember(
        name = room.hostName.ifBlank { "房主（未署名）" },
        roleLabel = "房主",
        onlineKnown = false,
    )
    members += QuietMember(
        name = "你",
        roleLabel = "客人 · 本机",
        isSelf = true,
        onlineKnown = true,
        online = true,
    )
    return QuietTogetherSnapshot(
        inRoom = true,
        hostName = room.hostName,
        roomCode = null, // 链接即口令，无独立房间码
        isHost = null, // 当前模型只有加入者视角，无法判定本机是否房主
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
        memberCount = null, // 无服务器，不统计在线人数
    )
}

@Composable
fun QuietTogetherPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val session by SceneTogetherSession.state.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    var quiet by remember(settingsVer) { mutableStateOf(vm.store.quietTogether) }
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
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))

            if (!snap.inRoom) {
                EmptyCard(
                    "还没加入一起听",
                    "去一起听页创建房间或粘贴朋友的链接加入，" +
                        "加入后这里会安静地显示同步状态",
                    action = "去一起听",
                ) { vm.navigate(SceneTogether()) }
                Spacer(Modifier.height(14.dp))
                BatchBNote(
                    "说明：一起听是无服务器的链接同步，没有在线人数统计，" +
                        "本页不会显示编造的人数或成员名单。",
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
                            "房主此刻应播：《${expectedTrack.name}》" +
                                "${expectedTrack.artistText} · " +
                                "${formatDuration(snap.expectedPositionMs)} / " +
                                formatDuration(expectedTrack.durationMs),
                            fontSize = 14.sp, lineHeight = 19.sp, color = c.ink,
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
                            fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        syncStatusLine(snap, playerState),
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                    if (!quiet) {
                        Spacer(Modifier.height(6.dp))
                        BatchBNote(
                            "同步细节：链接锚点 " +
                                "${formatClock(snap.anchorAtMs)} 生成，" +
                                "快照时房主${if (snap.hostPlayingSnapshot) "在播" else "暂停"}；" +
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
                            fontSize = 15.sp, lineHeight = 19.sp,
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
                        "本机暂停/继续只影响你自己，不会同步给房主；" +
                            "房主暂停或切歌你这边也不会实时知道，需要房主重新发链接。",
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
                        if (snap.memberCount == null) {
                            "链接房间没有服务器统计在线人数，" +
                                "下面只列已知成员，其余同听者未知，不编造人数。"
                        } else {
                            "共 ${snap.memberCount} 人在房间里。"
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
                                    fontSize = 15.sp, lineHeight = 19.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    member.name, fontSize = 15.sp,
                                    lineHeight = 19.sp,
                                    fontWeight = FontWeight.Medium, color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    member.roleLabel, fontSize = 12.sp,
                                    lineHeight = 16.sp, color = c.ink3,
                                )
                            }
                            Text(
                                when {
                                    !member.onlineKnown -> "在线状态未知"
                                    member.online -> "本机"
                                    else -> "离线"
                                },
                                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                            )
                        }
                    }
                    if (snap.roomCode != null) {
                        Spacer(Modifier.height(8.dp))
                        BatchBNote("房间口令：${snap.roomCode}")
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
            BatchBNote("高亮行是按链接锚点推算房主此刻在播的歌；点歌会本机切过去，不同步给房主。")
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
                onPlay = { index ->
                    vm.player.playClicked(snap.queue, snap.queue[index], index)
                },
                onToggleFavorite = { vm.store.toggleFavorite(it) },
            )
            item {
                Spacer(Modifier.height(14.dp))
                Text(
                    "去一起听页（创建/加入/房主控制）›",
                    fontSize = 14.sp, lineHeight = 18.sp,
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
}

/** 一行同步状态文案：对齐/漂移/暂停都如实说。 */
private fun syncStatusLine(
    snap: QuietTogetherSnapshot,
    playerState: PlayerUiState,
): String {
    if (!snap.hostPlayingSnapshot) {
        return "房主分享时是暂停状态：定位到快照位置后等你点播放，" +
            "之后不会自动追赶（房主恢复播放需重新发链接）。"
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
        else -> "与房主进度基本对齐（链接时钟推算，误差通常在 1.5 秒内）。"
    }
}

private fun formatClock(ms: Long): String {
    if (ms <= 0) return "未知时间"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
}
