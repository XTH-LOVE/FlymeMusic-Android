package com.xthlove.flymemusic.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.SceneTogetherCode
import com.xthlove.flymemusic.data.SceneTogetherLink
import com.xthlove.flymemusic.data.SceneTogetherMembersStore
import com.xthlove.flymemusic.data.SceneTogetherRole
import com.xthlove.flymemusic.data.SceneTogetherRoom
import com.xthlove.flymemusic.data.SceneTogetherSession
import com.xthlove.flymemusic.data.formatDuration
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 10. 一起听 · 完整房间模式页：
 * 创建房间 / 链接与口令加入 / 成员本地登记 / 房主控制生成同步更新 /
 * 成员跟随更新 / 静默共听 / 退出房间。
 * 原理与精度限制见 data/SceneTogether.kt，页面同样如实写明。
 */
@Composable
fun SceneTogetherPage(vm: AppViewModel, initialLink: String = "") {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playerState by vm.player.state.collectAsState()
    val session by SceneTogetherSession.state.collectAsState()

    var nickname by remember {
        mutableStateOf(vm.store.getString("sceneTogetherNickname", ""))
    }
    var roomName by remember { mutableStateOf("") }
    var pasteText by remember { mutableStateOf(initialLink) }
    var parsed by remember { mutableStateOf<SceneTogetherRoom?>(null) }
    var parseError by remember { mutableStateOf<String?>(null) }
    var hydrating by remember { mutableStateOf(false) }
    var memberInput by remember { mutableStateOf("") }
    var hostBusy by remember { mutableStateOf(false) }

    fun saveNickname() {
        vm.store.putString("sceneTogetherNickname", nickname.trim())
    }

    fun parse(text: String) {
        val room = SceneTogetherCode.decodeAny(text)
        parsed = room
        parseError = if (room == null && text.isNotBlank())
            "解析不了：链接可能少了字符，或口令抄错了（口令带校验，错一位都会被拦下）"
        else null
        // 口令不带歌名，联网补全；链接自带歌名无需补
        if (room != null && room.tracks.any { it.name.startsWith("歌曲 ") }) {
            hydrating = true
            scope.launch {
                val hydrated = SceneTogetherCode.hydrate(room)
                if (parsed?.roomId == room.roomId &&
                    parsed?.syncSeq == room.syncSeq
                ) parsed = hydrated
                hydrating = false
            }
        }
    }
    LaunchedEffect(initialLink) { if (initialLink.isNotBlank()) parse(initialLink) }
    // 房主从播放页手动暂停/切歌后回来：进页自动按当前状态刷新同步快照，
    // 保证下面展示的链接/口令不是旧状态（seq 随之 +1）
    LaunchedEffect(Unit) {
        if (SceneTogetherSession.state.value.isHost) {
            SceneTogetherSession.hostSync(vm.player)
        }
    }

    // 成员本地登记持久化（按房间号）
    LaunchedEffect(session.roomId) {
        if (session.roomId.isNotBlank()) {
            SceneTogetherSession.restoreMembers(
                SceneTogetherMembersStore.load(vm.store, session.roomId))
        }
    }
    LaunchedEffect(session.members, session.roomId) {
        if (session.isInRoom && session.roomId.isNotBlank()) {
            SceneTogetherMembersStore.save(vm.store, session.roomId, session.members)
        }
    }

    fun copyText(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        vm.toast("$label 已复制")
    }

    fun shareRoom(room: SceneTogetherRoom) {
        val link = SceneTogetherLink.encode(room)
        val code = SceneTogetherCode.encode(room)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(
                Intent.EXTRA_TEXT,
                "来 Flyme Music 一起听${if (room.roomName.isNotBlank()) "「${room.roomName}」" else ""}" +
                    "（同步 #${room.syncSeq}）\n链接：$link\n口令：$code",
            )
        }
        context.startActivity(Intent.createChooser(send, "分享一起听房间"))
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "一起听")
            Text(
                "创建房间后把链接或口令发给朋友，对方打开就同队列、同进度；" +
                    "房主切歌/暂停后生成同步更新，成员粘贴即跟随。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
        }

        // ---------- 房间状态 / 成员 / 静默 / 退出 ----------
        session.room?.let { room ->
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Groups, null, tint = c.emerald)
                            Spacer(Modifier.width(8.dp))
                            SceneCardTitle(
                                room.roomName.ifBlank { "一起听房间" } +
                                    " · ${if (session.isHost) "我是房主" else "成员"}",
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "房间号 ${room.roomId.ifBlank { "旧版链接无房间号" }} · " +
                                "同步 #${room.syncSeq} · 队列 ${room.tracks.size} 首 · " +
                                if (room.playing) "房主播放中" else "房主已暂停",
                            fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                        )
                        if (!session.silent) {
                            Text(
                                session.status +
                                    if (!session.isHost)
                                        " · 已校正 ${session.corrections} 次" else "",
                                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        SceneCardTitle("成员（本地登记 ${session.members.size} 人）")
                        Spacer(Modifier.height(6.dp))
                        session.members.forEach { m ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier.size(34.dp).clip(CircleShape)
                                        .background(
                                            if (m.role == SceneTogetherRole.HOST)
                                                c.emerald else c.inset),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(m.nickname.take(1), fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (m.role == SceneTogetherRole.HOST)
                                            c.onInk else c.ink)
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        m.nickname +
                                            if (m.role == SceneTogetherRole.HOST) "（房主）" else "",
                                        fontSize = 15.sp, lineHeight = 19.sp,
                                        fontWeight = FontWeight.SemiBold, color = c.ink,
                                    )
                                    Text(
                                        "${m.origin} · " + SimpleDateFormat(
                                            "HH:mm", Locale.CHINA).format(Date(m.joinedAtMs)),
                                        fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                                    )
                                }
                                if (m.origin == "本地登记") {
                                    Text(
                                        "移除", fontSize = 13.sp, color = c.warn,
                                        modifier = Modifier
                                            .flymeClickable("移除成员 ${m.nickname}") {
                                                SceneTogetherSession.removeMember(m.nickname)
                                            }
                                            .padding(8.dp),
                                    )
                                }
                            }
                        }
                        SceneNote("无服务器时看不到实时在线名单：这里是房主昵称（链接/口令携带）" +
                            "+ 你自己 + 手动登记的人，不代表对方此刻在线。")
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = memberInput,
                                onValueChange = { memberInput = it },
                                label = { Text("登记成员昵称") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(10.dp))
                            SceneActionChip(Icons.Outlined.PersonAdd, "登记") {
                                if (memberInput.isNotBlank()) {
                                    SceneTogetherSession.registerMember(memberInput)
                                    memberInput = ""
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("静默共听", fontSize = 15.sp, lineHeight = 20.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink)
                                Text("照常同步校正，但不更新状态提示",
                                    fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                            }
                            Switch(
                                checked = session.silent,
                                onCheckedChange = { SceneTogetherSession.setSilent(it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor =
                                        if (c.dark) Color(0xFF111114) else Color.White,
                                    checkedTrackColor = c.ink,
                                    uncheckedThumbColor = c.ink3,
                                    uncheckedTrackColor = c.inset,
                                ),
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        InkPillButton("退出房间") {
                            SceneTogetherSession.exitRoom()
                            if (!session.silent) vm.toast("已退出房间，播放不受影响")
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
        }

        // ---------- 房主控制 + 分享同步更新 ----------
        if (session.isHost) {
            item {
                val room = session.room!!
                SectionTitle("房主控制")
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        SceneNote("下面的按钮会真的控制你的播放，并自动生成同步更新" +
                            "（序号 +1）；但更新不会自动到达成员——把新链接/口令发过去，" +
                            "成员粘贴后跟随。")
                        Spacer(Modifier.height(12.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            HostControlButton(
                                Icons.Filled.SkipPrevious, "上一首并同步", hostBusy,
                            ) {
                                hostBusy = true
                                scope.launch {
                                    SceneTogetherSession.hostControl(
                                        vm.player,
                                        SceneTogetherSession.HostAction.PREVIOUS)
                                    hostBusy = false
                                }
                            }
                            HostControlButton(
                                if (playerState.isPlaying) Icons.Filled.Pause
                                else Icons.Filled.PlayArrow,
                                if (playerState.isPlaying) "暂停并同步" else "继续并同步",
                                hostBusy,
                            ) {
                                hostBusy = true
                                scope.launch {
                                    SceneTogetherSession.hostControl(
                                        vm.player,
                                        SceneTogetherSession.HostAction.TOGGLE)
                                    hostBusy = false
                                }
                            }
                            HostControlButton(
                                Icons.Filled.SkipNext, "下一首并同步", hostBusy,
                            ) {
                                hostBusy = true
                                scope.launch {
                                    SceneTogetherSession.hostControl(
                                        vm.player,
                                        SceneTogetherSession.HostAction.NEXT)
                                    hostBusy = false
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        SceneActionChip(Icons.Outlined.Refresh, "按当前进度生成同步更新") {
                            val updated = SceneTogetherSession.hostSync(vm.player)
                            if (updated == null) vm.toast("队列里没有可分享的在线歌曲")
                            else if (!session.silent)
                                vm.toast("已生成同步更新 #${updated.syncSeq}")
                        }
                        Spacer(Modifier.height(14.dp))
                        SceneCardTitle("发给成员（同步 #${room.syncSeq}）")
                        Spacer(Modifier.height(8.dp))
                        val link = remember(room.syncSeq, room.anchorAtMs) {
                            SceneTogetherLink.encode(room)
                        }
                        val code = remember(room.syncSeq, room.anchorAtMs) {
                            SceneTogetherCode.encode(room)
                        }
                        Box(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .background(c.inset).padding(12.dp),
                        ) {
                            Column {
                                Text("口令", fontSize = 12.sp, color = c.ink3)
                                Text(code, fontSize = 14.sp, lineHeight = 19.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink)
                                Spacer(Modifier.height(8.dp))
                                Text("链接", fontSize = 12.sp, color = c.ink3)
                                Text(link, fontSize = 12.sp, lineHeight = 16.sp,
                                    color = c.ink2, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (room.droppedLocal > 0) {
                            Spacer(Modifier.height(8.dp))
                            SceneNote("队列里有 ${room.droppedLocal} 首本地歌曲，" +
                                "对方设备上没有文件，已从房间中剔除。")
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SceneActionChip(Icons.Outlined.Share, "分享") {
                                shareRoom(room)
                            }
                            SceneActionChip(Icons.Outlined.ContentCopy, "复制口令") {
                                copyText("一起听口令", code)
                            }
                            SceneActionChip(Icons.Outlined.ContentCopy, "复制链接") {
                                copyText("一起听链接", link)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }

        // ---------- 创建房间 ----------
        if (!session.isInRoom) {
            item {
                SectionTitle("创建房间")
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        val cur = playerState.current
                        if (cur == null || playerState.queue.isEmpty()) {
                            Text("先播放一首歌，再用当前队列创建房间。",
                                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2)
                            Spacer(Modifier.height(10.dp))
                            InkPillButton("去发现页选歌") { vm.setTab(0) }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CoverImage(vm.coverOf(cur), cur.name, 52, 12)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(cur.name, fontSize = 16.sp, lineHeight = 20.sp,
                                        fontWeight = FontWeight.SemiBold, color = c.ink,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${cur.artistText} · 队列 ${playerState.queue.size} 首 · " +
                                            if (playerState.isPlaying) "播放中" else "已暂停",
                                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            OutlinedTextField(
                                value = nickname,
                                onValueChange = { nickname = it },
                                label = { Text("我的昵称（房主名）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(
                                value = roomName,
                                onValueChange = { roomName = it },
                                label = { Text("房间名（可选）") },
                                placeholder = { Text("例如：周五夜听") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(12.dp))
                            InkPillButton("创建房间") {
                                saveNickname()
                                val room = SceneTogetherSession.createAsHost(
                                    vm.player, nickname.trim(), roomName.trim())
                                if (room == null) vm.toast("队列里没有可分享的在线歌曲")
                                else vm.toast("房间 ${room.roomId} 已创建")
                            }
                        }
                    }
                }
            }
        }

        // ---------- 加入 / 跟随同步更新 ----------
        if (!session.isHost) {
            item {
                SectionTitle(
                    if (session.isInRoom) "跟随房主同步更新" else "用链接或口令加入",
                )
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        if (!session.isInRoom) {
                            OutlinedTextField(
                                value = nickname,
                                onValueChange = { nickname = it },
                                label = { Text("我的昵称") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        OutlinedTextField(
                            value = pasteText,
                            onValueChange = { pasteText = it; parse(it) },
                            label = { Text("粘贴一起听链接或口令") },
                            placeholder = { Text("flymemusic://together?d=… 或 XXXX-XXXX-…") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2, maxLines = 4,
                        )
                        parseError?.let {
                            Spacer(Modifier.height(8.dp))
                            Text(it, fontSize = 13.sp, lineHeight = 17.sp, color = c.warn)
                        }
                        parsed?.let { room ->
                            val (index, pos) = SceneTogetherLink.expectedAt(
                                room, System.currentTimeMillis())
                            val track = room.tracks[index]
                            val sameRoom = session.isInRoom &&
                                room.roomId.isNotBlank() &&
                                room.roomId == session.roomId
                            val stale = sameRoom && room.syncSeq <= session.lastSyncSeq
                            Spacer(Modifier.height(12.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CoverImage(vm.coverOf(track), track.name, 52, 12)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "将从《${track.name}》${formatDuration(pos)} 处开始",
                                        fontSize = 15.sp, lineHeight = 20.sp,
                                        fontWeight = FontWeight.SemiBold, color = c.ink,
                                    )
                                    Text(
                                        (room.roomName.ifBlank { "房间 ${room.roomId}" }) +
                                            " · 房主 ${room.hostName.ifBlank { "未署名" }}" +
                                            " · 同步 #${room.syncSeq}" +
                                            " · 队列 ${room.tracks.size} 首" +
                                            if (room.playing) " · 播放中" else " · 已暂停",
                                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                                    )
                                    if (hydrating) {
                                        Text("正在联网补全口令里的歌名…",
                                            fontSize = 12.sp, color = c.ink3)
                                    }
                                    if (stale) {
                                        Text("这是旧的同步更新（当前已是 #${session.lastSyncSeq}），" +
                                            "请让房主发最新的",
                                            fontSize = 12.sp, color = c.warn)
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            InkPillButton(
                                when {
                                    stale -> "旧更新，不跟随"
                                    sameRoom -> "跟随同步更新 #${room.syncSeq}"
                                    session.isInRoom -> "切换到这个房间"
                                    else -> "加入并同步播放"
                                },
                            ) {
                                if (!stale) {
                                    saveNickname()
                                    val ok = if (session.isInRoom) {
                                        SceneTogetherSession.applySyncUpdate(vm.player, room)
                                    } else {
                                        SceneTogetherSession.join(
                                            vm.player, room, nickname.trim())
                                        true
                                    }
                                    if (ok && !session.silent) {
                                        vm.toast(
                                            if (sameRoom) "已跟随房主同步"
                                            else "已加入一起听")
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        SceneNote("口令本身编码了队列和进度（无服务器，做不到 6 位短码，" +
                            "队列越长口令越长）；口令不带歌名，加入时联网补全，" +
                            "补全失败仍可播放、歌名显示为歌曲 id。")
                    }
                }
            }
        }

        item {
            SectionTitle("同步精度说明")
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    SceneNote(
                        "这是无自有服务器的方案：链接/口令里只有队列与生成时刻的" +
                            "进度和播放状态，靠两台设备的时钟推算位置，每 2 秒校正" +
                            "一次漂移（超过 1.5 秒才 seek）。\n" +
                            "· 房主暂停/切歌不会自动到达成员，必须发新的链接/口令，" +
                            "成员粘贴跟随（同步序号会递增，旧更新会被拒绝）\n" +
                            "· 成员列表是本地登记，不是实时在线名单\n" +
                            "· 两台手机时钟差多少，进度就差多少（通常几百毫秒到数秒）\n" +
                            "· 网络慢时解析直链耗时会被校正追回，但可能听到一次跳跃\n" +
                            "适合「同一时间听同一首」，做不到合唱级的毫秒同步。",
                    )
                }
            }
        }
    }
}

@Composable
private fun HostControlButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    busy: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(56.dp).clip(CircleShape).background(c.inset)
                .flymeClickable(label, enabled = !busy, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = if (busy) c.ink3 else c.ink,
                modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(label, fontSize = 12.sp, lineHeight = 16.sp, color = c.ink2)
    }
}

@Composable
internal fun SceneActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
            .flymeClickable(label, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = c.ink, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 14.sp, lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold, color = c.ink)
    }
}
