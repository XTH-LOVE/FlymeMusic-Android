package com.xthlove.flymemusic.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExitToApp
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Send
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.SceneTogetherCode
import com.xthlove.flymemusic.data.SceneTogetherLink
import com.xthlove.flymemusic.data.SceneTogetherRole
import com.xthlove.flymemusic.data.SceneTogetherRoom
import com.xthlove.flymemusic.data.SceneTogetherSession
import com.xthlove.flymemusic.data.SceneTogetherShortCode
import com.xthlove.flymemusic.data.formatDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 一起听 · 页面版房间（像正常播放页一样丰满）：
 * 封面取色背景 + 大封面 + 歌名歌手 + 逐字/逐行歌词同步滚动 +
 * 进度 + 成员头像与房主标识 + 口令大字分享 + 聊天/表情 +
 * 点歌队列 + 房主控制 / 成员申请切歌。
 * 实时同步走 Supabase Realtime，断线回落官网 KV 短口令与长链接。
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
    var joining by remember { mutableStateOf(false) }
    var chatInput by remember { mutableStateOf("") }

    fun saveNickname() = vm.store.putString("sceneTogetherNickname", nickname.trim())

    fun parse(text: String) {
        if (SceneTogetherShortCode.isShortCode(text) && !session.isInRoom) {
            joining = true; parseError = null
            scope.launch {
                saveNickname()
                val ok = SceneTogetherSession.joinByCode(vm.player, text, nickname.trim())
                if (ok) vm.toast("已加入一起听（实时同步）")
                else {
                    val room = SceneTogetherShortCode.fetch(text)
                    parsed = room
                    parseError = if (room == null)
                        "没连上房主：确认房主在线且口令正确，或让房主发链接" else null
                }
                joining = false
            }
            return
        }
        val room = SceneTogetherCode.decodeAny(text)
        parsed = room
        parseError = if (room == null && text.isNotBlank())
            "解析不了：链接可能少了字符，或口令抄错了" else null
        if (room != null && room.tracks.any { it.name.startsWith("歌曲 ") }) {
            scope.launch {
                val hydrated = SceneTogetherCode.hydrate(room)
                if (parsed?.roomId == room.roomId) parsed = hydrated
            }
        }
    }
    LaunchedEffect(Unit) { SceneTogetherSession.attachStore(vm.store) }
    LaunchedEffect(initialLink) { if (initialLink.isNotBlank()) parse(initialLink) }
    LaunchedEffect(Unit) {
        if (SceneTogetherSession.state.value.isHost) {
            SceneTogetherSession.hostSync(vm.player)
        }
    }
    // 房主快照变化自动发布官网 KV 兜底（同一口令写回）
    LaunchedEffect(session.isHost, session.room?.syncSeq) {
        val room = session.room
        if (session.isHost && room != null) {
            SceneTogetherShortCode.publish(room, session.shortCode)
                ?.let { SceneTogetherSession.setShortCode(it) }
        }
    }

    fun copyText(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        vm.toast("$label 已复制")
    }

    fun shareRoom(room: SceneTogetherRoom) {
        val short = session.shortCode.ifBlank { room.roomId }
        val text = "来 Flyme Music 一起听" +
            (if (room.roomName.isNotBlank()) "「${room.roomName}」" else "") +
            "，口令：$short"
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(send, "分享一起听房间"))
    }

    val room = session.room
    val current = playerState.current
    val palette = rememberCoverPalette(
        if (current != null) vm.coverOf(current) else "", c.dark)

    Box(Modifier.fillMaxSize()) {
        if (room != null) {
            // 封面取色背景（克制浅色玻璃晕染）
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(palette.bgTop, palette.bgMid, palette.bgBottom)))
            )
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
        ) {
            item { SubPageHeader(vm, "一起听") }

            if (room == null) {
                item {
                    Text(
                        "创建房间把 6 位口令发给朋友，或输入口令加入，" +
                            "同队列、同进度、实时聊天点歌。",
                        fontSize = 14.sp, lineHeight = 20.sp, color = c.ink2,
                    )
                    Spacer(Modifier.height(16.dp))
                    SectionTitle("创建房间")
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            val cur = playerState.current
                            if (cur == null || playerState.queue.isEmpty()) {
                                Text("先播放一首歌，再用当前队列创建房间。",
                                    fontSize = 14.sp, lineHeight = 20.sp, color = c.ink2)
                                Spacer(Modifier.height(10.dp))
                                InkPillButton("去发现页选歌") { vm.setTab(0) }
                            } else {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CoverImage(vm.coverOf(cur), cur.name, 56, 14)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(cur.name, fontSize = 16.sp, lineHeight = 21.sp,
                                            fontWeight = FontWeight.SemiBold, color = c.ink,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${cur.artistText} · 队列 ${playerState.queue.size} 首",
                                            fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Spacer(Modifier.height(12.dp))
                                OutlinedTextField(nickname, { nickname = it },
                                    label = { Text("我的昵称（房主名）") },
                                    singleLine = true, modifier = Modifier.fillMaxWidth())
                                Spacer(Modifier.height(10.dp))
                                OutlinedTextField(roomName, { roomName = it },
                                    label = { Text("房间名（可选）") },
                                    placeholder = { Text("例如：周五夜听") },
                                    singleLine = true, modifier = Modifier.fillMaxWidth())
                                Spacer(Modifier.height(12.dp))
                                InkPillButton("创建房间") {
                                    saveNickname()
                                    val created = SceneTogetherSession.createAsHost(
                                        vm.player, nickname.trim(), roomName.trim())
                                    if (created == null) vm.toast("队列里没有可分享的在线歌曲")
                                    else vm.toast("房间 ${created.roomId} 已创建")
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    SectionTitle("用口令或链接加入")
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            OutlinedTextField(nickname, { nickname = it },
                                label = { Text("我的昵称") },
                                singleLine = true, modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(pasteText, { pasteText = it; parse(it) },
                                label = { Text("输入 6 位口令，或粘贴链接") },
                                placeholder = { Text("例如 ABC123") },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 2, maxLines = 4)
                            if (joining) {
                                Spacer(Modifier.height(8.dp))
                                Text("正在连接房主…", fontSize = 13.sp, color = c.ink2)
                            }
                            parseError?.let {
                                Spacer(Modifier.height(8.dp))
                                Text(it, fontSize = 13.sp, lineHeight = 18.sp, color = c.warn)
                            }
                            parsed?.let { r ->
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    (r.roomName.ifBlank { "房间 ${r.roomId}" }) +
                                        " · 房主 ${r.hostName.ifBlank { "未署名" }}" +
                                        " · 队列 ${r.tracks.size} 首",
                                    fontSize = 14.sp, lineHeight = 19.sp, color = c.ink)
                                Spacer(Modifier.height(10.dp))
                                InkPillButton("加入并同步播放") {
                                    saveNickname()
                                    SceneTogetherSession.join(
                                        vm.player, r, nickname.trim(),
                                        SceneTogetherShortCode.normalize(pasteText))
                                    vm.toast("已加入一起听")
                                }
                            }
                        }
                    }
                }
            } else {
                // ---------- 房间头：口令 + 状态 + 分享/退出 ----------
                item {
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Groups, null, tint = palette.deep)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    room.roomName.ifBlank { "一起听房间" } +
                                        " · ${if (session.isHost) "我是房主" else "成员"}",
                                    fontSize = 16.sp, lineHeight = 21.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (session.realtime) "● 实时同步中（Supabase）"
                                else "○ ${session.realtimeStatus.ifBlank { "实时通道连接中…" }}",
                                fontSize = 12.sp, lineHeight = 16.sp,
                                color = if (session.realtime) c.emerald else c.ink3)
                            val code = session.shortCode.ifBlank { room.roomId }
                            if (code.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Text("房间口令", fontSize = 12.sp, color = c.ink3)
                                Text(code, fontSize = 40.sp, lineHeight = 46.sp,
                                    fontWeight = FontWeight.Bold, color = palette.deep,
                                    letterSpacing = 4.sp)
                            }
                            if (!session.silent && session.status.isNotBlank()) {
                                Text(session.status, fontSize = 13.sp,
                                    lineHeight = 18.sp, color = c.ink2,
                                    textAlign = TextAlign.Center)
                            }
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                SceneActionChip(Icons.Outlined.Share, "分享口令") {
                                    shareRoom(room)
                                }
                                SceneActionChip(Icons.Outlined.ContentCopy, "复制") {
                                    copyText("一起听口令", code)
                                }
                                SceneActionChip(Icons.Outlined.ExitToApp, "退出") {
                                    SceneTogetherSession.exitRoom()
                                    vm.toast("已退出房间，播放不受影响")
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }

                // ---------- 成员头像行 ----------
                item {
                    SectionTitle("成员 ${session.members.size} 人")
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            session.members.forEach { m ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier.size(38.dp).clip(CircleShape)
                                            .background(
                                                if (m.role == SceneTogetherRole.HOST)
                                                    palette.button else c.inset),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(m.nickname.take(1), fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (m.role == SceneTogetherRole.HOST)
                                                Color.White else c.ink)
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            m.nickname +
                                                if (m.role == SceneTogetherRole.HOST)
                                                    " 👑 房主" else "",
                                            fontSize = 15.sp, lineHeight = 20.sp,
                                            fontWeight = FontWeight.SemiBold, color = c.ink)
                                        Text(m.origin, fontSize = 12.sp,
                                            lineHeight = 16.sp, color = c.ink3)
                                    }
                                    if (m.origin == "实时在线") {
                                        Box(Modifier.size(8.dp).clip(CircleShape)
                                            .background(c.emerald))
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("静默共听", fontSize = 15.sp, lineHeight = 20.sp,
                                        fontWeight = FontWeight.SemiBold, color = c.ink)
                                    Text("照常同步，但不更新状态提示",
                                        fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2)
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
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }

                // ---------- 正在播放 + 歌词 ----------
                item {
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (current != null) {
                                CoverImage(vm.coverOf(current), current.name, 180, 24)
                                Spacer(Modifier.height(14.dp))
                                Text(current.name, fontSize = 22.sp, lineHeight = 28.sp,
                                    fontWeight = FontWeight.Bold, color = c.ink,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(current.artistText, fontSize = 15.sp,
                                    lineHeight = 20.sp, color = c.ink2,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(14.dp))
                                TogetherLyrics(vm, palette.deep)
                                Spacer(Modifier.height(12.dp))
                                // 进度
                                val dur = playerState.durationMs
                                    .takeIf { it > 0 } ?: current.durationMs
                                val frac = if (dur > 0)
                                    (playerState.positionMs.toFloat() / dur)
                                        .coerceIn(0f, 1f) else 0f
                                Box(
                                    Modifier.fillMaxWidth().height(5.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(c.inset),
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth(frac).height(5.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(palette.button))
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(Modifier.fillMaxWidth()) {
                                    Text(formatDuration(playerState.positionMs),
                                        fontSize = 12.sp, color = c.ink3)
                                    Spacer(Modifier.weight(1f))
                                    Text(formatDuration(dur),
                                        fontSize = 12.sp, color = c.ink3)
                                }
                                Spacer(Modifier.height(10.dp))
                                if (session.isHost) {
                                    Row(
                                        horizontalArrangement =
                                            Arrangement.spacedBy(18.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        HostRoundButton(
                                            Icons.Filled.SkipPrevious, "上一首", 52) {
                                            scope.launch {
                                                SceneTogetherSession.hostControl(
                                                    vm.player,
                                                    SceneTogetherSession.HostAction.PREVIOUS)
                                            }
                                        }
                                        HostRoundButton(
                                            if (playerState.isPlaying)
                                                Icons.Filled.Pause
                                            else Icons.Filled.PlayArrow,
                                            if (playerState.isPlaying) "暂停" else "播放",
                                            68, filled = true, tint = palette.button,
                                        ) {
                                            scope.launch {
                                                SceneTogetherSession.hostControl(
                                                    vm.player,
                                                    SceneTogetherSession.HostAction.TOGGLE)
                                            }
                                        }
                                        HostRoundButton(
                                            Icons.Filled.SkipNext, "下一首", 52) {
                                            scope.launch {
                                                SceneTogetherSession.hostControl(
                                                    vm.player,
                                                    SceneTogetherSession.HostAction.NEXT)
                                            }
                                        }
                                    }
                                    Text("你的操作会实时同步给所有成员",
                                        fontSize = 12.sp, color = c.ink3)
                                } else {
                                    Text(
                                        if (playerState.isPlaying)
                                            "正在跟随房主播放" else "房主已暂停",
                                        fontSize = 13.sp, color = c.ink2)
                                }
                            } else {
                                Text("等待房主播放…", fontSize = 15.sp, color = c.ink2)
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }

                // ---------- 点歌申请（房主） ----------
                if (session.isHost && session.requests.isNotEmpty()) {
                    item {
                        SectionTitle("点歌申请")
                        FlymeCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                session.requests.forEach { req ->
                                    Row(
                                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text("《${req.trackName}》",
                                                fontSize = 15.sp, lineHeight = 20.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = c.ink)
                                            Text("${req.nickname} 点的",
                                                fontSize = 12.sp, color = c.ink3)
                                        }
                                        SceneActionChip(
                                            Icons.Filled.PlayArrow, "播放") {
                                            SceneTogetherSession.approveRequest(
                                                vm.player, req)
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Text("忽略", fontSize = 13.sp, color = c.warn,
                                            modifier = Modifier
                                                .flymeClickable("忽略点歌") {
                                                    SceneTogetherSession
                                                        .dismissRequest(req)
                                                }.padding(8.dp))
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                }

                // ---------- 聊天 / 表情 ----------
                item {
                    SectionTitle("房间聊天")
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            if (session.chat.isEmpty()) {
                                Text("发个表情或说句话，房间里的人都能看到。",
                                    fontSize = 13.sp, lineHeight = 18.sp, color = c.ink3)
                            } else {
                                session.chat.takeLast(30).forEach { msg ->
                                    Row(
                                        Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                        horizontalArrangement = if (msg.mine)
                                            Arrangement.End else Arrangement.Start,
                                    ) {
                                        Column(
                                            Modifier.clip(RoundedCornerShape(16.dp))
                                                .background(
                                                    if (msg.mine) palette.button
                                                    else c.inset)
                                                .padding(horizontal = 12.dp,
                                                    vertical = 8.dp),
                                        ) {
                                            if (!msg.mine) {
                                                Text(msg.nickname, fontSize = 11.sp,
                                                    color = c.ink3)
                                            }
                                            Text(msg.text, fontSize = 15.sp,
                                                lineHeight = 20.sp,
                                                color = if (msg.mine) Color.White
                                                    else c.ink)
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("❤️", "👏", "🔥", "😭", "🎉", "👍")
                                    .forEach { e ->
                                        Box(
                                            Modifier.size(40.dp).clip(CircleShape)
                                                .background(c.inset)
                                                .flymeClickable("发送表情 $e") {
                                                    SceneTogetherSession.sendChat(e)
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) { Text(e, fontSize = 18.sp) }
                                    }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(chatInput, { chatInput = it },
                                    label = { Text("说点什么…") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f))
                                Spacer(Modifier.width(10.dp))
                                Box(
                                    Modifier.size(48.dp).clip(CircleShape)
                                        .background(palette.button)
                                        .flymeClickable("发送") {
                                            if (chatInput.isNotBlank()) {
                                                SceneTogetherSession.sendChat(chatInput)
                                                chatInput = ""
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Outlined.Send, null,
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }

                // ---------- 点歌队列 ----------
                item {
                    SectionTitle(
                        if (session.isHost) "播放队列（点按切歌）"
                        else "播放队列（点按向房主点歌）")
                }
                itemsIndexed(room.tracks) { index, track ->
                    val isCurrent = current?.key == track.key
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth()
                                .flymeClickable(
                                    if (session.isHost) "切到 ${track.name}"
                                    else "点歌 ${track.name}",
                                ) {
                                    if (session.isHost) {
                                        vm.player.playQueue(room.tracks, index)
                                        scope.launch {
                                            delay(600)
                                            SceneTogetherSession.hostSync(vm.player)
                                        }
                                    } else {
                                        SceneTogetherSession.requestTrack(index)
                                        vm.toast("已向房主点歌《${track.name}》")
                                    }
                                }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CoverImage(vm.coverOf(track), track.name, 48, 12)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(track.name, fontSize = 15.sp, lineHeight = 20.sp,
                                    fontWeight = if (isCurrent) FontWeight.Bold
                                        else FontWeight.SemiBold,
                                    color = if (isCurrent) palette.deep else c.ink,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(track.artistText, fontSize = 13.sp,
                                    lineHeight = 18.sp, color = c.ink2,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (isCurrent) {
                                Text(if (playerState.isPlaying) "播放中" else "已暂停",
                                    fontSize = 12.sp, color = palette.deep,
                                    fontWeight = FontWeight.SemiBold)
                            } else {
                                Icon(Icons.Outlined.QueueMusic, null, tint = c.ink3,
                                    modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                item {
                    Spacer(Modifier.height(6.dp))
                    SceneNote(
                        "实时同步走 Supabase Realtime：房主切歌/暂停秒级到达成员，" +
                            "聊天与点歌实时广播，成员名单实时在线。断线自动重连，" +
                            "连不上时凭口令/链接也能加入。进度按房主锚点推算并校正漂移。")
                }
            }
        }
    }
}

/** 房间内歌词：逐字扫光（有逐字轴）/ 逐行高亮，自动滚动居中。 */
@Composable
private fun TogetherLyrics(vm: AppViewModel, deep: Color) {
    val c = LocalFlyme.current
    val state by vm.player.state.collectAsState()
    val lyrics = state.lyrics
    if (lyrics.isEmpty()) {
        Text("暂无歌词", fontSize = 14.sp, color = c.ink3)
        return
    }
    var finePos by remember { mutableLongStateOf(state.positionMs) }
    LaunchedEffect(state.isPlaying, state.current?.key) {
        while (state.isPlaying) {
            finePos = vm.player.currentPositionMs()
            delay(50)
        }
        finePos = state.positionMs
    }
    val idx = lyrics.indexOfLast { it.timeMs <= finePos }
    val listState = rememberLazyListState()
    LaunchedEffect(idx) {
        if (idx >= 0) {
            val viewport = listState.layoutInfo.viewportSize.height
            listState.animateScrollToItem(
                idx, if (viewport > 0) -(viewport * 0.38f).toInt() else 0)
        }
    }
    Box(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 70.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            itemsIndexed(lyrics) { i, line ->
                val active = i == idx
                val color by animateColorAsState(
                    if (active) deep else c.ink3, label = "lyricColor")
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (active && line.words.isNotEmpty()) {
                        // 逐字扫光：已唱字深色，未唱字浅色
                        Row(horizontalArrangement = Arrangement.Center) {
                            line.words.forEach { w ->
                                Text(
                                    w.text,
                                    fontSize = 19.sp, lineHeight = 26.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (finePos >= w.startMs) deep
                                        else c.ink3,
                                )
                            }
                        }
                    } else {
                        Text(
                            line.text,
                            fontSize = if (active) 19.sp else 15.sp,
                            lineHeight = if (active) 26.sp else 21.sp,
                            fontWeight = if (active) FontWeight.Bold
                                else FontWeight.Normal,
                            color = color, textAlign = TextAlign.Center,
                        )
                    }
                    if (active && line.translation.isNotBlank()) {
                        Text(line.translation, fontSize = 13.sp,
                            lineHeight = 18.sp, color = c.ink2,
                            textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun HostRoundButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    size: Int,
    filled: Boolean = false,
    tint: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier.size(size.dp).clip(CircleShape)
            .background(if (filled) tint else c.inset)
            .flymeClickable(label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null,
            tint = if (filled) Color.White else c.ink,
            modifier = Modifier.size((size * 0.45f).dp))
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
