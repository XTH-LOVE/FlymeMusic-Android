package com.xthlove.flymemusic.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.animateColorAsState
import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExitToApp
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.LobbyResult
import com.xthlove.flymemusic.data.SceneTogetherCode
import com.xthlove.flymemusic.data.SceneTogetherRole
import com.xthlove.flymemusic.data.SceneTogetherRoom
import com.xthlove.flymemusic.data.SceneTogetherSession
import com.xthlove.flymemusic.data.SceneTogetherShortCode
import com.xthlove.flymemusic.data.TogetherLobby
import com.xthlove.flymemusic.data.TogetherDelivery
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.formatDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 一起听 · 页面版房间（播放页式排版）：
 * 正在播放（封面取色背景 + 大封面 + 歌词同步滚动 + 进度 + 房主控制）
 * 在上，口令/成员次之，点歌·加歌审批、行式队列（单卡分组行，不再
 * 逐首一张卡）、搜歌申请加歌、聊天（圆角气泡 + 细线图标表情 +
 * 玻璃胶囊输入框）在下。
 * 实时同步走 Supabase Realtime，断线回落官网 KV 短口令与长链接；
 * 深链 flymemusic://together/<口令> 与官网链接直达本页自动加入。
 */
@Composable
fun SceneTogetherPage(vm: AppViewModel, initialLink: String = "") {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playerState by vm.player.state.collectAsState()
    val session by SceneTogetherSession.state.collectAsState()
    // 入场动效（动效 14）：强度 + 已播登记（滚走滚回不重播，
    // 新成员/新房间才弹入）；加入成功庆祝只在「本页停留期间
    // 以成员身份进入新房间」时触发，已在房内打开页面不庆祝，
    // 自己建房（房主）也不庆祝。
    val motionIntensity = rememberFlymeMotionIntensity()
    val entranceRegistry = remember { mutableSetOf<Any>() }
    var celebrateKey by remember { mutableStateOf<String?>(null) }
    // 表情喷洒：收到/发出纯表情消息时全屏爱心粒子（受动效强度控制）
    var sprayKey by remember { mutableStateOf<String?>(null) }
    val lastChatId = session.chat.lastOrNull()?.id
    LaunchedEffect(lastChatId) {
        val last = session.chat.lastOrNull() ?: return@LaunchedEffect
        if (REACTION_GLYPHS.containsKey(last.text.trim())) {
            sprayKey = last.id.ifBlank { "spray-${last.atMs}" }
        }
    }
    // 结束小票
    val lastSummary by SceneTogetherSession.lastSummary.collectAsState()
    val roomWatch = remember {
        object {
            var initialized = false
            var roomId = ""
        }
    }
    LaunchedEffect(session.roomId, session.isHost) {
        val id = session.roomId
        if (!roomWatch.initialized) {
            roomWatch.initialized = true
            roomWatch.roomId = id
            return@LaunchedEffect
        }
        if (id.isNotBlank() && id != roomWatch.roomId && !session.isHost) {
            celebrateKey = "$id:${session.joinedAtMs}"
        }
        roomWatch.roomId = id
    }

    var nickname by remember {
        // 昵称自动取账号昵称（没登录/没设昵称时用上次一起听昵称）
        mutableStateOf(
            vm.account.state.value.profile?.nickname?.trim()?.ifBlank { null }
                ?: vm.store.getString("sceneTogetherNickname", ""))
    }
    var roomName by remember { mutableStateOf("") }
    // 创建时是否公开上大厅：默认私密，每次进页都默认关，须用户主动打开
    var publicLobbyChoice by remember { mutableStateOf(false) }
    // 公开房间大厅（null=还没拉完第一轮；available=false 为未开通/断网降级）
    var lobby by remember { mutableStateOf<LobbyResult?>(null) }
    var lobbyLoading by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var parsed by remember { mutableStateOf<SceneTogetherRoom?>(null) }
    var parseError by remember { mutableStateOf<String?>(null) }
    var joining by remember { mutableStateOf(false) }
    var chatInput by remember { mutableStateOf("") }
    // 搜歌申请加歌
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<Track>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf(false) }
    var requestedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    // 统一分享面板（房间邀请 / 当前歌曲，见 UnifiedShare.kt）
    var shareContent by remember { mutableStateOf<UnifiedShareContent?>(null) }

    fun saveNickname() = vm.store.putString("sceneTogetherNickname", nickname.trim())

    fun joinByCodeFlow(code: String) {
        // 防重复触发：大厅连点/口令输入框逐字触发时只跑一条连接，
        // 两条并行加入会互相覆盖会话状态（连接不上的一类根源）
        if (joining) return
        joining = true; parseError = null
        scope.launch {
            saveNickname()
            // 详细版失败原因直接展示：说清断在官网快照/频道订阅/
            // 房主不在线/签名哪一步，不再一句「没连上房主」
            val error = SceneTogetherSession.joinByCodeDetailed(
                vm.player, code, nickname.trim())
            if (error == null) vm.toast("已加入一起听（实时同步）")
            else parseError = error
            joining = false
        }
    }

    fun refreshLobby() {
        if (lobbyLoading) return
        lobbyLoading = true
        scope.launch {
            lobby = TogetherLobby.fetchRooms(vm.store)
            lobbyLoading = false
        }
    }

    fun parse(text: String) {
        if (SceneTogetherShortCode.isShortCode(text) && !session.isInRoom) {
            joinByCodeFlow(text)
            return
        }
        val room = SceneTogetherCode.decodeAny(text)
        parsed = room
        // 逐字输入口令时前 5 位还不是完整口令，别提前报「解析不了」
        // 吓人；输满/粘贴链接仍解析不了才报错
        val cleaned = text.trim().filter { it.isLetterOrDigit() }
        val stillTypingCode = cleaned.length in 1..5 &&
            text.trim().none { it == '/' || it == ':' || it == '.' }
        parseError = if (room == null && text.isNotBlank() && !stillTypingCode)
            "解析不了：链接可能少了字符，或口令抄错了（口令是 6 位）" else null
        if (room != null && room.tracks.any { it.name.startsWith("歌曲 ") }) {
            scope.launch {
                val hydrated = SceneTogetherCode.hydrate(room)
                if (parsed?.roomId == room.roomId) parsed = hydrated
            }
        }
    }

    LaunchedEffect(Unit) { SceneTogetherSession.attachStore(vm.store) }
    // 未进房时拉大厅并每 30 秒自动刷新（房主心跳 20 秒、90 秒过期，
    // 30 秒一刷足够新）；进房后停刷，退出回大厅自动恢复
    LaunchedEffect(session.room == null) {
        if (session.room != null) return@LaunchedEffect
        while (true) {
            lobbyLoading = true
            lobby = TogetherLobby.fetchRooms(vm.store)
            lobbyLoading = false
            delay(30_000)
        }
    }
    // 在一起听页时聊天算已读；离开后新消息累积未读（入口角标）
    DisposableEffect(Unit) {
        SceneTogetherSession.setChatVisible(true)
        onDispose { SceneTogetherSession.setChatVisible(false) }
    }
    // 深链直达：口令自动加入、长链接自动加入；已在该房间只提示，
    // 已在别的房间不擅自退房，提示先退出。同一链接只处理一次。
    LaunchedEffect(initialLink) {
        if (initialLink.isBlank()) return@LaunchedEffect
        if (!SceneTogetherSession.claimDeepLink(initialLink)) return@LaunchedEffect
        val cur = SceneTogetherSession.state.value
        if (SceneTogetherShortCode.isShortCode(initialLink)) {
            val code = SceneTogetherShortCode.normalize(initialLink)
            when {
                cur.isInRoom &&
                    (cur.shortCode == code || cur.roomId == code) ->
                    vm.toast("你已在这个一起听房间里")
                cur.isInRoom -> {
                    pasteText = code
                    parseError = "你已在房间 ${cur.shortCode.ifBlank { cur.roomId }}，" +
                        "先退出当前房间，再加入 $code"
                }
                else -> joinByCodeFlow(code)
            }
        } else {
            val room = SceneTogetherCode.decodeAny(initialLink)
            when {
                room == null -> parseError = "这个一起听链接解析不了，可能已过期"
                cur.isInRoom && cur.roomId == room.roomId ->
                    vm.toast("你已在这个一起听房间里")
                cur.isInRoom -> {
                    parsed = room
                    parseError = "你已在别的房间，确认要切换请先退出当前房间"
                }
                else -> {
                    saveNickname()
                    SceneTogetherSession.join(
                        vm.player, room, nickname.trim(),
                        SceneTogetherShortCode.normalize(room.roomId),
                    )
                    vm.toast("已加入一起听")
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        if (SceneTogetherSession.state.value.isHost) {
            SceneTogetherSession.hostSync(vm.player)
        }
    }
    // 房主快照变化自动发布官网 KV 兜底（同一口令写回）；
    // 发布失败回写 kvStatus 在房内明说（朋友只能实时加入），
    // 不再静默失败让房主以为口令离线也能用
    LaunchedEffect(session.isHost, session.room?.syncSeq) {
        val room = session.room
        if (session.isHost && room != null) {
            val result = SceneTogetherShortCode.publishDetailed(
                room, session.shortCode)
            if (result.code.isNotBlank()) {
                SceneTogetherSession.setShortCode(result.code)
            }
            SceneTogetherSession.setKvStatus(result.error)
        }
    }

    fun copyText(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        vm.toast("$label 已复制")
    }

    fun shareRoom(room: SceneTogetherRoom) {
        val code = session.shortCode.ifBlank { room.roomId }
        shareContent = togetherShareContent(room.roomName, code)
    }

    fun runSearch() {
        val q = searchQuery.trim()
        if (q.isBlank() || searching) return
        searching = true; searchError = null; searched = true
        scope.launch {
            try {
                searchResults = vm.gd.search("netease", q, 1, 20)
                if (searchResults.isEmpty()) searchError = "没搜到，换个关键词试试"
            } catch (e: Exception) {
                searchResults = emptyList()
                searchError = "搜索失败：${e.message ?: "网络异常"}"
            }
            searching = false
        }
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
                        "在大厅挑一间公开房间直接加入，或创建房间把邀请链接发给朋友，" +
                            "也可以输入 6 位口令加入私密房。同队列、同进度、实时聊天点歌。",
                        style = FlymeType.bodySmall, color = c.ink2,
                    )
                    if (joining) {
                        Spacer(Modifier.height(10.dp))
                        Text("正在连接房主…（最长约 20 秒，请让房主保持在线）",
                            style = FlymeType.caption, color = c.ink2)
                    }
                    parseError?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, style = FlymeType.caption, color = c.warn)
                    }
                    // ---------- 公开房间大厅（方案 C） ----------
                    // 大厅行只作展示、不授信：点房间走 joinByCode 原流程，
                    // 加入后仍 pin 房主公钥并逐条验签（见 TogetherLobby 注释）。
                    // 未建表/断网时 lobby.available=false 显示人话降级，
                    // 不造假房间；下面的私密口令加入照常可用。
                    SectionTitle(
                        "公开房间大厅",
                        action = if (lobbyLoading) "刷新中…" else "刷新",
                    ) { refreshLobby() }
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            val result = lobby
                            when {
                                result == null -> Text(
                                    "正在看看现在有哪些公开房间…",
                                    style = FlymeType.bodySmall, color = c.ink2,
                                    modifier = Modifier.padding(vertical = 10.dp),
                                )
                                !result.available -> Text(
                                    result.message,
                                    style = FlymeType.bodySmall, color = c.ink2,
                                    modifier = Modifier.padding(vertical = 10.dp),
                                )
                                result.rooms.isEmpty() -> Text(
                                    "现在没有公开房间。创建房间时打开「公开上大厅」，" +
                                        "你的房间就会出现在这里，等大家来一起听。",
                                    style = FlymeType.bodySmall, color = c.ink2,
                                    modifier = Modifier.padding(vertical = 10.dp),
                                )
                                else -> result.rooms.forEachIndexed { i, lobbyRoom ->
                                    // 房间卡入场（动效 14）：逐间错峰弹入，
                                    // 大厅 30 秒刷新同房间不重播、新房间才入场
                                    val rowProgress = rememberEntranceProgress(
                                        key = "lobby:${lobbyRoom.code}",
                                        index = i,
                                        intensity = motionIntensity,
                                        registry = entranceRegistry,
                                    )
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .entranceFx(
                                                rowProgress, motionIntensity,
                                                riseDp = 30f, startScale = 0.82f,
                                            )
                                            .flymeClickable(
                                                "加入公开房间 ${lobbyRoom.roomName.ifBlank { lobbyRoom.code }}",
                                                enabled = !joining,
                                            ) { joinByCodeFlow(lobbyRoom.code) }
                                            .padding(vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            Modifier.size(44.dp).clip(CircleShape)
                                                .background(c.inset),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                Icons.Outlined.Groups, null, tint = c.ink,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                lobbyRoom.roomName
                                                    .ifBlank { "一起听房间" },
                                                style = FlymeType.cardTitle,
                                                fontWeight = FontWeight.SemiBold,
                                                color = c.ink, maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                "房主 ${lobbyRoom.hostName.ifBlank { "未署名" }}" +
                                                    " · ${lobbyRoom.memberCount} 人" +
                                                    " · 口令 ${lobbyRoom.code}",
                                                style = FlymeType.caption,
                                                color = c.ink2, maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (lobbyRoom.nowTitle.isNotBlank()) {
                                                Text(
                                                    (if (lobbyRoom.isPlaying) "正在播 " else "已暂停 ") +
                                                        "《${lobbyRoom.nowTitle}》" +
                                                        (if (lobbyRoom.nowArtist.isNotBlank()) {
                                                            " · ${lobbyRoom.nowArtist}"
                                                        } else ""),
                                                    style = FlymeType.caption,
                                                    color = c.ink2, maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            if (joining) "连接中" else "加入",
                                            style = FlymeType.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = c.ink,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(
                                                    FlymeTokens.radiusChip))
                                                .background(c.inset)
                                                .padding(horizontal = 14.dp, vertical = 7.dp),
                                        )
                                    }
                                    if (i < result.rooms.lastIndex) {
                                        Box(Modifier.fillMaxWidth().height(0.5.dp)
                                            .background(c.hairline))
                                    }
                                }
                            }
                            if (result?.available == true && result.rooms.isNotEmpty()) {
                                Text(
                                    "点房间即可加入，加入时仍会校验房主签名；" +
                                        "连不上说明房主已离开，刷新大厅再挑一间。",
                                    style = FlymeType.micro, color = c.ink3,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    SectionTitle("创建房间")
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            val cur = playerState.current
                            if (cur == null || playerState.queue.isEmpty()) {
                                Text("先播放一首歌，再用当前队列创建房间。",
                                    style = FlymeType.bodySmall, color = c.ink2)
                                Spacer(Modifier.height(10.dp))
                                InkPillButton("去发现页选歌") { vm.setTab(0) }
                            } else {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CoverImage(vm.coverOf(cur), cur.name, 56, 14)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(cur.name, style = FlymeType.cardTitle,
                                            fontWeight = FontWeight.SemiBold, color = c.ink,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${cur.artistText} · 队列 ${playerState.queue.size} 首",
                                            style = FlymeType.caption, color = c.ink2,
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
                                Spacer(Modifier.height(14.dp))
                                LobbySwitchRow(
                                    checked = publicLobbyChoice,
                                    subtitle = if (publicLobbyChoice) {
                                        "所有人能在大厅看到房名、人数和正在播的歌，点一下就能加入"
                                    } else {
                                        "私密房：只有拿到口令或链接的人能加入（默认）"
                                    },
                                ) { publicLobbyChoice = it }
                                Spacer(Modifier.height(14.dp))
                                InkPillButton(
                                    if (publicLobbyChoice) "创建公开房间" else "创建私密房间",
                                ) {
                                    saveNickname()
                                    val created = SceneTogetherSession.createAsHost(
                                        vm.player, nickname.trim(), roomName.trim(),
                                        publicLobby = publicLobbyChoice)
                                    if (created == null) vm.toast(
                                        SceneTogetherSession.lastCreateError
                                            .ifBlank { "建房失败，请重试" })
                                    else vm.toast(
                                        "房间 ${created.roomId} 已创建" +
                                            if (publicLobbyChoice) "，正在上大厅" else "")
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
                            // 反馈贴着输入框：页首那份滚出屏幕就看不见了
                            if (joining) {
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "正在连接房主…（最长约 20 秒，请让房主保持在线）",
                                    style = FlymeType.caption, color = c.ink2,
                                )
                            } else parseError?.let { err ->
                                Spacer(Modifier.height(10.dp))
                                Text(err, style = FlymeType.caption, color = c.warn)
                            }
                            parsed?.let { r ->
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    (r.roomName.ifBlank { "房间 ${r.roomId}" }) +
                                        " · 房主 ${r.hostName.ifBlank { "未署名" }}" +
                                        " · 队列 ${r.tracks.size} 首",
                                    style = FlymeType.bodySmall, color = c.ink)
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
                // ---------- 正在播放（播放页式，在最上） ----------
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (current != null) {
                            CoverImage(vm.coverOf(current), current.name, 208, 26)
                            Spacer(Modifier.height(16.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(current.name, style = FlymeType.titleLarge,
                                        fontWeight = FontWeight.Bold, color = c.ink,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(current.artistText, style = FlymeType.body, color = c.ink2,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Box(
                                    Modifier.size(48.dp)
                                        .flymeClickable("分享歌曲《${current.name}》") {
                                            shareContent = songShareContent(current)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Outlined.Share, null, tint = c.ink,
                                        modifier = Modifier.size(22.dp))
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            TogetherLyrics(vm, palette.deep)
                            Spacer(Modifier.height(12.dp))
                            val dur = playerState.durationMs
                                .takeIf { it > 0 } ?: current.durationMs
                            val frac = if (dur > 0)
                                (playerState.positionMs.toFloat() / dur)
                                    .coerceIn(0f, 1f) else 0f
                            if (session.isHost && dur > 0) {
                                // 房主拖进度：松手 seek，hostWatch 检测到
                                // 位置跳变后自动广播，客人跟随新锚点
                                var dragFrac by remember(current.key) {
                                    mutableStateOf<Float?>(null)
                                }
                                Slider(
                                    value = dragFrac ?: frac,
                                    onValueChange = { dragFrac = it },
                                    onValueChangeFinished = {
                                        dragFrac?.let {
                                            vm.player.seekTo((it * dur).toLong())
                                        }
                                        dragFrac = null
                                    },
                                    colors = SliderDefaults.colors(
                                        thumbColor = palette.button,
                                        activeTrackColor = palette.button,
                                        inactiveTrackColor = c.inset,
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                        .height(28.dp),
                                )
                            } else {
                                Box(
                                    Modifier.fillMaxWidth().height(5.dp)
                                        .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                        .background(c.inset),
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth(frac).height(5.dp)
                                            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                            .background(palette.button))
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(Modifier.fillMaxWidth()) {
                                Text(formatDuration(playerState.positionMs),
                                    style = FlymeType.micro, color = c.ink2)
                                Spacer(Modifier.weight(1f))
                                Text(formatDuration(dur),
                                    style = FlymeType.micro, color = c.ink2)
                            }
                            Spacer(Modifier.height(12.dp))
                            if (session.isHost) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(18.dp),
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
                                Spacer(Modifier.height(6.dp))
                                Text("你的操作会实时同步给所有成员",
                                    style = FlymeType.micro, color = c.ink2)
                            } else {
                                Row(
                                    Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                        .background(c.inset)
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier.size(8.dp).clip(CircleShape)
                                            .background(
                                                if (playerState.isPlaying)
                                                    c.emerald else c.ink3))
                                    Spacer(Modifier.width(7.dp))
                                    Text(
                                        when {
                                            session.hostLeft ->
                                                "房主已离开 · 房间结束"
                                            session.hostOffline ->
                                                "房主掉线 · 等待重连"
                                            playerState.isPlaying ->
                                                "正在跟随房主播放"
                                            else -> "房主已暂停"
                                        },
                                        style = FlymeType.caption, fontWeight = FontWeight.SemiBold,
                                        color = c.ink)
                                }
                            }
                        } else {
                            Text("等待房主播放…", style = FlymeType.body, color = c.ink2,
                                modifier = Modifier.padding(vertical = 32.dp))
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                }

                // ---------- 口令 + 成员（次之，合并一张卡） ----------
                item {
                    // 房间卡入场（动效 14）：进房时整卡上浮弹入，
                    // 同房间滚走滚回不重播
                    val roomCardProgress = rememberEntranceProgress(
                        key = "roomcard:${room.roomId}",
                        intensity = motionIntensity,
                        registry = entranceRegistry,
                    )
                    FlymeCard(
                        Modifier.fillMaxWidth().entranceFx(
                            roomCardProgress, motionIntensity,
                            riseDp = 40f, startScale = 0.85f,
                        ),
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            // 双头像 + 同步状态：房主与我（或首位成员）叠放
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box {
                                    val hostMember = session.members.firstOrNull {
                                        it.role == SceneTogetherRole.HOST
                                    }
                                    val otherMember = session.members.firstOrNull {
                                        it.isMe &&
                                            it.role != SceneTogetherRole.HOST
                                    } ?: session.members.firstOrNull {
                                        it.role != SceneTogetherRole.HOST
                                    }
                                    Box(
                                        Modifier.size(44.dp).clip(CircleShape)
                                            .background(palette.button),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            (hostMember?.nickname ?: "房").take(1),
                                            style = FlymeType.body,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White)
                                    }
                                    if (otherMember != null) {
                                        Box(
                                            Modifier.padding(start = 30.dp)
                                                .size(44.dp).clip(CircleShape)
                                                .background(c.inset),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                otherMember.nickname.take(1),
                                                style = FlymeType.body,
                                                fontWeight = FontWeight.Bold,
                                                color = c.ink)
                                        }
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        when {
                                            session.hostLeft -> "房间已结束"
                                            session.hostOffline ->
                                                "房主掉线 · 等待重连或接任"
                                            session.realtime ->
                                                "同步中 · ${session.members.size} 人" +
                                                    if (session.clockCalibrated)
                                                        " · 时钟已校准" else ""
                                            else -> session.realtimeStatus
                                                .ifBlank { "连接中…" }
                                        },
                                        style = FlymeType.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = c.ink)
                                    Text(
                                        "已播 ${session.playedCount} 首 · " +
                                            "进度误差目标半秒内",
                                        style = FlymeType.micro, color = c.ink2)
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Groups, null, tint = palette.deep,
                                    modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        room.roomName.ifBlank { "一起听房间" } +
                                            " · ${if (session.isHost) "我是房主" else "成员"}",
                                        style = FlymeType.cardTitle,
                                        fontWeight = FontWeight.SemiBold, color = c.ink)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            Modifier.size(7.dp).clip(CircleShape)
                                                .background(
                                                    if (session.realtime)
                                                        c.emerald else c.ink3))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            if (session.realtime) "实时同步中"
                                            else session.realtimeStatus
                                                .ifBlank { "实时通道连接中…" },
                                            style = FlymeType.micro,
                                            color = if (session.realtime)
                                                c.emerald else c.ink2)
                                    }
                                }
                                val code = session.shortCode.ifBlank { room.roomId }
                                if (code.isNotBlank()) {
                                    // 口令缩成一行小胶囊，点按复制
                                    Text(
                                        "口令 $code",
                                        style = FlymeType.caption,
                                        fontWeight = FontWeight.Bold,
                                        color = palette.deep,
                                        letterSpacing = 1.sp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(
                                                FlymeTokens.radiusChip))
                                            .background(c.inset)
                                            .flymeClickable("复制房间口令 $code") {
                                                copyText("一起听口令", code)
                                            }
                                            .padding(
                                                horizontal = 12.dp,
                                                vertical = 7.dp),
                                    )
                                }
                            }
                            if (!session.silent && session.status.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Text(session.status, style = FlymeType.caption, color = c.ink2)
                            }
                            // 官网快照没存上时明说：口令只在房主在线时有效
                            if (session.isHost && session.kvStatus.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Text(session.kvStatus, style = FlymeType.caption, color = c.ink2)
                            }
                            Spacer(Modifier.height(14.dp))
                            val ticketCode = session.shortCode.ifBlank { room.roomId }
                            if (ticketCode.isNotBlank()) {
                                TearTicketInvite(
                                    roomName = room.roomName,
                                    code = ticketCode,
                                    accent = palette.deep,
                                    onShare = { shareRoom(room) },
                                    onCopy = { copyText("一起听口令", ticketCode) },
                                )
                                Spacer(Modifier.height(12.dp))
                                // 邀请二维码（本地生成）：扫码打开官网链接直达房间
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TogetherQrImage(
                                        com.xthlove.flymemusic.data
                                            .TogetherDeepLink.webLink(ticketCode),
                                        96.dp)
                                    Spacer(Modifier.width(14.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("扫码进房间",
                                            style = FlymeType.body,
                                            fontWeight = FontWeight.SemiBold,
                                            color = c.ink)
                                        Text(
                                            "朋友扫码打开链接直接加入；" +
                                                "也可以点下面分享邀请链接。",
                                            style = FlymeType.caption,
                                            color = c.ink2)
                                    }
                                }
                                Spacer(Modifier.height(12.dp))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                SceneActionChip(
                                    Icons.Outlined.Share, "分享邀请链接",
                                    filled = true, tint = palette.button,
                                ) { shareRoom(room) }
                                SceneActionChip(Icons.Outlined.ContentCopy, "复制口令") {
                                    copyText(
                                        "一起听口令",
                                        session.shortCode.ifBlank { room.roomId })
                                }
                                SceneActionChip(Icons.Outlined.ExitToApp, "退出") {
                                    SceneTogetherSession.exitRoom()
                                    vm.toast("已退出房间，播放不受影响")
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            Box(Modifier.fillMaxWidth().height(0.5.dp)
                                .background(c.hairline))
                            Spacer(Modifier.height(10.dp))
                            Text("成员 ${session.members.size} 人",
                                style = FlymeType.bodySmall, fontWeight = FontWeight.SemiBold,
                                color = c.ink)
                            session.members.forEachIndexed { memberIdx, m ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    // 成员头像逐个弹入（动效 14）：真实
                                    // 成员名单错峰入场，新成员加入时
                                    // 单独弹入，已在场成员不重播
                                    val avatarProgress =
                                        rememberEntranceProgress(
                                            key = "member:${room.roomId}:" +
                                                m.presenceKey.ifBlank {
                                                    "${m.nickname}:${m.joinedAtMs}"
                                                },
                                            index = memberIdx,
                                            intensity = motionIntensity,
                                            registry = entranceRegistry,
                                        )
                                    Box(
                                        Modifier.size(38.dp)
                                            .entranceFx(
                                                avatarProgress, motionIntensity,
                                                riseDp = 6f, startScale = 0.3f,
                                            )
                                            .clip(CircleShape)
                                            .background(
                                                if (m.role == SceneTogetherRole.HOST)
                                                    palette.button else c.inset),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(m.nickname.take(1), style = FlymeType.body,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (m.role == SceneTogetherRole.HOST)
                                                Color.White else c.ink)
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(m.nickname, style = FlymeType.body,
                                                fontWeight = FontWeight.SemiBold,
                                                color = c.ink,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier
                                                    .weight(1f, fill = false))
                                            if (m.role == SceneTogetherRole.HOST) {
                                                Spacer(Modifier.width(6.dp))
                                                Text(
                                                    "房主", style = FlymeType.micro,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = Color.White,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(
                                                            FlymeTokens.radiusChip))
                                                        .background(palette.button)
                                                        .padding(
                                                            horizontal = 8.dp,
                                                            vertical = 2.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            when {
                                                m.isMe -> "我 · ${m.origin}"
                                                else -> m.origin
                                            },
                                            style = FlymeType.micro, color = c.ink2)
                                    }
                                    if (m.origin == "实时在线") {
                                        Box(Modifier.size(8.dp).clip(CircleShape)
                                            .background(c.emerald))
                                    }
                                    if (session.isHost && !m.isMe &&
                                        m.role != SceneTogetherRole.HOST) {
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            "移出", style = FlymeType.caption,
                                            color = c.warn,
                                            modifier = Modifier
                                                .flymeClickable(
                                                    "将 ${m.nickname} 移出房间") {
                                                    val r = SceneTogetherSession
                                                        .kickMember(m)
                                                    vm.toast(r.message)
                                                }
                                                .padding(8.dp))
                                    }
                                }
                            }
                            if (session.isHost) {
                                Spacer(Modifier.height(6.dp))
                                LobbySwitchRow(
                                    checked = session.isPublicLobby,
                                    subtitle = when {
                                        session.isPublicLobby &&
                                            session.lobbyStatus.isNotBlank() ->
                                            session.lobbyStatus
                                        session.isPublicLobby ->
                                            "所有人能在大厅看到并加入这间房"
                                        else ->
                                            "私密房：只有拿到口令或链接的人能加入"
                                    },
                                ) { SceneTogetherSession.setPublicLobby(it) }
                            }
                            if (session.isHost) {
                                Spacer(Modifier.height(6.dp))
                                PermissionSwitchRow(
                                    title = "允许客人加歌",
                                    subtitle = if (session.allowGuestAdd)
                                        "客人搜到的歌直接入队并标注点歌人"
                                    else "客人加歌会被回绝（切歌申请不受影响）",
                                    checked = session.allowGuestAdd,
                                ) {
                                    SceneTogetherSession.setGuestPermissions(
                                        it, session.allowGuestSkip)
                                }
                                PermissionSwitchRow(
                                    title = "允许客人切歌",
                                    subtitle = if (session.allowGuestSkip)
                                        "客人点队列里的歌直接切过去"
                                    else "客人点歌先申请，你批准才切",
                                    checked = session.allowGuestSkip,
                                ) {
                                    SceneTogetherSession.setGuestPermissions(
                                        session.allowGuestAdd, it)
                                }
                            } else {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "客人权限：加歌" +
                                        (if (session.allowGuestAdd) "开" else "关") +
                                        " · 切歌" +
                                        (if (session.allowGuestSkip) "开（点队列直接切）"
                                        else "申请制"),
                                    style = FlymeType.caption, color = c.ink2)
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("静默共听", style = FlymeType.body,
                                        fontWeight = FontWeight.SemiBold, color = c.ink)
                                    Text("照常同步，但不更新状态提示",
                                        style = FlymeType.caption, color = c.ink2)
                                }
                                Switch(
                                    checked = session.silent,
                                    modifier = Modifier.a11ySwitch("静默共听", session.silent),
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
                }

                // ---------- 点歌 / 加歌申请（房主审批） ----------
                if (session.isHost && session.requests.isNotEmpty()) {
                    item {
                        SectionTitle("待审批 ${session.requests.size} 条")
                        FlymeCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                session.requests.forEachIndexed { i, req ->
                                    val reqTrack = req.track
                                        ?: room.tracks.firstOrNull {
                                            it.key == req.trackKey
                                        }
                                    Row(
                                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (reqTrack != null) {
                                            CoverImage(
                                                vm.coverOf(reqTrack), reqTrack.name, 44, 12)
                                            Spacer(Modifier.width(12.dp))
                                        }
                                        Column(Modifier.weight(1f)) {
                                            Text("《${req.trackName}》",
                                                style = FlymeType.body,
                                                fontWeight = FontWeight.SemiBold,
                                                color = c.ink,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis)
                                            Text(
                                                "${req.nickname} " +
                                                    (if (req.isAdd) "申请加歌"
                                                    else "点歌（切到这首）") +
                                                    if (req.applyCount > 1) {
                                                        " · 申请了 ${req.applyCount} 次，已合并"
                                                    } else "",
                                                style = FlymeType.micro, color = c.ink2)
                                        }
                                        SceneActionChip(
                                            Icons.Filled.PlayArrow,
                                            if (req.isAdd) "通过入队" else "播放",
                                            filled = true, tint = palette.button,
                                        ) {
                                            // 真实结果：歌已不在队列/已处理时
                                            // 如实提示，不假装已通过
                                            val result = SceneTogetherSession
                                                .approveRequest(vm.player, req)
                                            vm.toast(result.message)
                                        }
                                        Spacer(Modifier.width(4.dp))
                                        Text("拒绝", style = FlymeType.caption, color = c.warn,
                                            modifier = Modifier
                                                .flymeClickable("拒绝申请") {
                                                    val result =
                                                        SceneTogetherSession
                                                            .dismissRequest(req)
                                                    vm.toast(result.message)
                                                }.padding(8.dp))
                                    }
                                    if (i < session.requests.lastIndex) {
                                        Box(Modifier.fillMaxWidth().height(0.5.dp)
                                            .background(c.hairline))
                                    }
                                }
                            }
                        }
                    }
                }

                // ---------- 播放队列（行式分组，不逐首卡） ----------
                item {
                    SectionTitle(
                        if (session.isHost) "播放队列（点按切歌）"
                        else "播放队列（点按向房主点歌）")
                }
                itemsIndexed(room.tracks) { index, track ->
                    val isCurrent = current?.key == track.key
                    val shape = when {
                        room.tracks.size == 1 ->
                            RoundedCornerShape(FlymeTokens.radiusCard)
                        index == 0 -> RoundedCornerShape(
                            topStart = FlymeTokens.radiusCard,
                            topEnd = FlymeTokens.radiusCard)
                        index == room.tracks.lastIndex -> RoundedCornerShape(
                            bottomStart = FlymeTokens.radiusCard,
                            bottomEnd = FlymeTokens.radiusCard)
                        else -> RoundedCornerShape(0.dp)
                    }
                    Column(
                        Modifier.fillMaxWidth().clip(shape).background(c.surface),
                    ) {
                        Row(
                            Modifier.fillMaxWidth()
                                .flymeClickable(
                                    if (session.isHost) "切到 ${track.name}"
                                    else "点歌 ${track.name}",
                                    mergeDescendants = false,
                                ) {
                                    if (session.isHost) {
                                        vm.player.playClicked(room.tracks, track, index)
                                        scope.launch {
                                            delay(600)
                                            SceneTogetherSession.hostSync(vm.player)
                                        }
                                    } else {
                                        // 已申请过/断线未送达都如实提示
                                        val result = SceneTogetherSession
                                            .requestTrack(index)
                                        vm.toast(result.message)
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.width(26.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isCurrent) {
                                    FineIcon(
                                        FineGlyph.Eq, palette.deep,
                                        Modifier.size(18.dp))
                                } else {
                                    Text("${index + 1}", style = FlymeType.caption,
                                        color = c.ink2)
                                }
                            }
                            CoverImage(vm.coverOf(track), track.name, 44, 12)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(track.name, style = FlymeType.body,
                                    fontWeight = if (isCurrent) FontWeight.Bold
                                        else FontWeight.SemiBold,
                                    color = if (isCurrent) palette.deep else c.ink,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    track.artistText +
                                        (session.queueAttribution[track.key]
                                            ?.let { " · $it 点的" } ?: ""),
                                    style = FlymeType.caption, color = c.ink2,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (track.durationMs > 0) {
                                Text(formatDuration(track.durationMs),
                                    style = FlymeType.micro, color = c.ink2)
                                Spacer(Modifier.width(8.dp))
                            }
                            if (isCurrent) {
                                Text(if (playerState.isPlaying) "播放中" else "已暂停",
                                    style = FlymeType.micro, color = palette.deep,
                                    fontWeight = FontWeight.SemiBold)
                            } else {
                                FineIcon(
                                    if (session.isHost) FineGlyph.Play
                                    else FineGlyph.Plus,
                                    c.ink2, Modifier.size(20.dp))
                            }
                        }
                        if (index < room.tracks.lastIndex) {
                            Box(
                                Modifier.fillMaxWidth().padding(start = 96.dp)
                                    .height(0.5.dp).background(c.hairline))
                        }
                    }
                }

                // ---------- 搜歌申请加歌 ----------
                item {
                    SectionTitle(
                        if (session.isHost) "搜歌加入队列" else "搜歌申请加歌")
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                if (session.isHost)
                                    "搜到的歌点「加入」直接进队列，成员端实时更新。"
                                else
                                    "搜到的歌点「申请」发给房主，房主通过后加入队列。",
                                style = FlymeType.caption, color = c.ink2)
                            Spacer(Modifier.height(12.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Row(
                                    Modifier.weight(1f).glass(999)
                                        .padding(start = 16.dp, end = 8.dp,
                                            top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FineIcon(FineGlyph.Search, c.ink2,
                                        Modifier.size(19.dp))
                                    Spacer(Modifier.width(8.dp))
                                    BasicTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        singleLine = true,
                                        textStyle = FlymeType.body.copy(color = c.ink),
                                        cursorBrush = SolidColor(palette.deep),
                                        keyboardOptions = KeyboardOptions(
                                            imeAction = ImeAction.Search),
                                        keyboardActions = KeyboardActions(
                                            onSearch = { runSearch() }),
                                        modifier = Modifier.weight(1f)
                                            .padding(vertical = 8.dp),
                                        decorationBox = { inner ->
                                            if (searchQuery.isEmpty()) {
                                                Text("歌名 / 歌手", style = FlymeType.body,
                                                    color = c.ink2)
                                            }
                                            inner()
                                        },
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                SceneActionChip(
                                    Icons.Outlined.Search,
                                    if (searching) "搜索中" else "搜索",
                                    filled = true, tint = palette.button,
                                ) { runSearch() }
                            }
                            searchError?.let {
                                Spacer(Modifier.height(10.dp))
                                Text(it, style = FlymeType.caption, color = c.warn)
                            }
                            if (searched && !searching && searchResults.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                searchResults.forEachIndexed { i, track ->
                                    val inQueue = room.tracks.any { it.key == track.key }
                                    val myReq = session.myRequests.firstOrNull {
                                        it.kind == "add" &&
                                            it.track?.key == track.key
                                    }
                                    val requested = myReq?.status == "pending"
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        CoverImage(
                                            vm.coverOf(track), track.name, 44, 12)
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(track.name, style = FlymeType.body,
                                                fontWeight = FontWeight.SemiBold,
                                                color = c.ink, maxLines = 1,
                                                overflow = TextOverflow.Ellipsis)
                                            Text(track.artistText, style = FlymeType.caption, color = c.ink2,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis)
                                        }
                                        when {
                                            inQueue -> Text("已在队列",
                                                style = FlymeType.caption, color = c.ink2)
                                            requested -> Text("已申请",
                                                style = FlymeType.caption, color = c.emerald,
                                                fontWeight = FontWeight.SemiBold)
                                            myReq?.status == "undelivered" ->
                                                Text("未送达·待补发",
                                                    style = FlymeType.caption, color = c.warn,
                                                    fontWeight = FontWeight.SemiBold)
                                            myReq?.status == "rejected" ->
                                                SceneActionChip(
                                                    Icons.Outlined.Add, "重新申请",
                                                    filled = true,
                                                    tint = palette.button,
                                                ) {
                                                    if (SceneTogetherSession
                                                            .reapplyRequest(
                                                                myReq.requestId)
                                                    ) {
                                                        vm.toast(
                                                            "已重新申请《${track.name}》")
                                                    }
                                                }
                                            else -> SceneActionChip(
                                                Icons.Outlined.Add,
                                                if (session.isHost) "加入"
                                                else if (session.allowGuestAdd) "加歌"
                                                else "已关闭",
                                                filled = !session.isHost,
                                                tint = palette.button,
                                            ) {
                                                if (session.isHost) {
                                                    vm.player.enqueue(listOf(track))
                                                    scope.launch {
                                                        delay(300)
                                                        SceneTogetherSession
                                                            .hostSync(vm.player)
                                                    }
                                                    vm.toast("《${track.name}》已加入队列")
                                                } else if (!session.allowGuestAdd) {
                                                    vm.toast("房主关了客人加歌")
                                                } else if (
                                                    SceneTogetherSession
                                                        .requestAddTrack(track)
                                                ) {
                                                    requestedKeys =
                                                        requestedKeys + track.key
                                                    vm.toast(
                                                        "《${track.name}》正在加入队列")
                                                } else {
                                                    vm.toast("这首歌无法加歌")
                                                }
                                            }
                                        }
                                    }
                                    if (i < searchResults.lastIndex) {
                                        Box(Modifier.fillMaxWidth().height(0.5.dp)
                                            .background(c.hairline))
                                    }
                                }
                            }
                        }
                    }
                }

                // ---------- 聊天 / 表情 ----------
                item {
                    SectionTitle(
                        if (session.unreadChat > 0) {
                            "房间聊天 · ${session.unreadChat} 条未读"
                        } else "房间聊天")
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            if (session.chat.isEmpty()) {
                                Text("发个表情或说句话，房间里的人都能看到。",
                                    style = FlymeType.caption, color = c.ink2)
                            } else {
                                session.chat.takeLast(30).forEach { msg ->
                                    if (msg.nickname == "系统") {
                                        Row(
                                            Modifier.fillMaxWidth()
                                                .padding(vertical = 4.dp),
                                            horizontalArrangement = Arrangement.Center,
                                        ) {
                                            Text(
                                                msg.text, style = FlymeType.micro, color = c.ink2,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(
                                                        FlymeTokens.radiusChip))
                                                    .background(c.inset)
                                                    .padding(
                                                        horizontal = 12.dp,
                                                        vertical = 5.dp),
                                            )
                                        }
                                    } else {
                                        Row(
                                            Modifier.fillMaxWidth()
                                                .padding(vertical = 3.dp),
                                            horizontalArrangement = if (msg.mine)
                                                Arrangement.End else Arrangement.Start,
                                        ) {
                                            Column(
                                                Modifier.widthIn(max = 300.dp)
                                                    .clip(
                                                        if (msg.mine)
                                                            RoundedCornerShape(
                                                                20.dp, 20.dp, 6.dp, 20.dp)
                                                        else
                                                            RoundedCornerShape(
                                                                20.dp, 20.dp, 20.dp, 6.dp))
                                                    .background(
                                                        if (msg.mine) palette.button
                                                        else c.inset)
                                                    .padding(
                                                        horizontal = 14.dp,
                                                        vertical = 9.dp),
                                            ) {
                                                if (!msg.mine) {
                                                    Text(msg.nickname, style = FlymeType.micro,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = c.ink2)
                                                }
                                                val glyph = REACTION_GLYPHS[msg.text.trim()]
                                                if (msg.voicePath.isNotBlank()) {
                                                    VoiceBubble(
                                                        msg = msg,
                                                        tint = if (msg.mine)
                                                            Color.White
                                                        else palette.deep,
                                                    )
                                                } else if (glyph != null) {
                                                    FineIcon(
                                                        glyph,
                                                        if (msg.mine) Color.White
                                                        else palette.deep,
                                                        Modifier.size(26.dp))
                                                } else {
                                                    Text(msg.text, style = FlymeType.body,
                                                        color = if (msg.mine) Color.White
                                                            else c.ink)
                                                }
                                                if (msg.mine &&
                                                    msg.delivery ==
                                                    TogetherDelivery.PENDING
                                                ) {
                                                    Text(
                                                        "未送达 · 重连后自动补发",
                                                        style = FlymeType.micro,
                                                        color = Color.White
                                                            .copy(alpha = 0.85f),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                REACTIONS.forEach { (glyph, wire, label) ->
                                    Box(
                                        Modifier.size(42.dp).clip(CircleShape)
                                            .background(c.inset)
                                            .flymeClickable("发送表情：$label") {
                                                SceneTogetherSession.sendChat(wire)
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        FineIcon(glyph, palette.deep,
                                            Modifier.size(21.dp))
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            // 长按语音条（不是实时连麦，录完发到房间点按播放）
                            VoiceRecordButton(vm)
                            Spacer(Modifier.height(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Row(
                                    Modifier.weight(1f).glass(999)
                                        .padding(start = 18.dp, end = 6.dp,
                                            top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    BasicTextField(
                                        value = chatInput,
                                        onValueChange = { chatInput = it },
                                        singleLine = true,
                                        textStyle = FlymeType.body.copy(color = c.ink),
                                        cursorBrush = SolidColor(palette.deep),
                                        keyboardOptions = KeyboardOptions(
                                            imeAction = ImeAction.Send),
                                        keyboardActions = KeyboardActions(
                                            onSend = {
                                                if (chatInput.isNotBlank()) {
                                                    SceneTogetherSession
                                                        .sendChat(chatInput)
                                                    chatInput = ""
                                                }
                                            }),
                                        modifier = Modifier.weight(1f)
                                            .padding(vertical = 8.dp),
                                        decorationBox = { inner ->
                                            if (chatInput.isEmpty()) {
                                                Text("说点什么…", style = FlymeType.body,
                                                    color = c.ink2)
                                            }
                                            inner()
                                        },
                                    )
                                    Box(
                                        Modifier.size(40.dp).clip(CircleShape)
                                            .background(palette.button)
                                            .flymeClickable("发送") {
                                                if (chatInput.isNotBlank()) {
                                                    SceneTogetherSession
                                                        .sendChat(chatInput)
                                                    chatInput = ""
                                                }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Outlined.Send, null,
                                            tint = Color.White,
                                            modifier = Modifier.size(19.dp))
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    SceneNote(
                        "实时同步：房主切歌/暂停秒级到达成员，" +
                            "聊天、点歌与加歌申请实时广播，成员名单实时在线。" +
                            "邀请链接点开直达房间；断线自动重连，连不上时凭口令/链接也能加入。" +
                            "进度按房主锚点推算并校正漂移。")
                }
            }
        }
        // 加入成功庆祝（动效 14）：浮层不拦截触摸，播完自撤；
        // 加入结果同时有 toast，读屏不重复播报
        JoinCelebration(
            triggerKey = celebrateKey,
            intensity = motionIntensity,
            accent = palette.deep,
            modifier = Modifier.align(Alignment.TopCenter)
                .padding(top = 84.dp),
            onFinished = { celebrateKey = null },
        )
        EmojiSpray(
            triggerKey = sprayKey,
            intensity = motionIntensity,
            accent = palette.deep,
            modifier = Modifier.fillMaxSize(),
            onFinished = { sprayKey = null },
        )
        // 一起听结束小票（退出房间后展示，关掉即清）
        if (room == null) {
            lastSummary?.let { summary ->
                TogetherSummaryDialog(summary) {
                    SceneTogetherSession.clearSummary()
                }
            }
        }
        // 统一分享面板宿主（房间邀请 / 当前歌曲）
        shareContent?.let { content ->
            UnifiedShareSheet(
                content = content,
                onToast = { vm.toast(it) },
                onDismiss = { shareContent = null },
            )
        }
    }
}

/** 表情按钮：界面细线图标，线协议仍发 emoji 文本（旧版照常显示表情）。 */
private val REACTIONS: List<Triple<FineGlyph, String, String>> = listOf(
    Triple(FineGlyph.Heart, "❤️", "喜欢"),
    Triple(FineGlyph.Sparkle, "✨", "闪耀"),
    Triple(FineGlyph.Eq, "🎵", "好听"),
    Triple(FineGlyph.Comment, "💬", "聊聊"),
    Triple(FineGlyph.Check, "👍", "赞"),
    Triple(FineGlyph.Moon, "🌙", "夜听"),
)

/** 收到的纯表情消息在新版渲染为细线图标（含旧版发来的常用表情）。 */
private val REACTION_GLYPHS: Map<String, FineGlyph> = mapOf(
    "❤️" to FineGlyph.Heart, "❤" to FineGlyph.Heart,
    "✨" to FineGlyph.Sparkle, "🎉" to FineGlyph.Sparkle,
    "🎵" to FineGlyph.Eq, "🎶" to FineGlyph.Eq, "🔥" to FineGlyph.Eq,
    "💬" to FineGlyph.Comment,
    "👍" to FineGlyph.Check, "👏" to FineGlyph.Check,
    "🌙" to FineGlyph.Moon, "😭" to FineGlyph.Moon,
)

/** 房间内歌词：逐字扫光（有逐字轴）/ 逐行高亮，自动滚动居中。 */
@Composable
private fun TogetherLyrics(vm: AppViewModel, deep: Color) {
    val c = LocalFlyme.current
    val state by vm.player.state.collectAsState()
    val lyrics = state.lyrics
    if (lyrics.isEmpty()) {
        Text("暂无歌词", style = FlymeType.bodySmall, color = c.ink2)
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
    Box(Modifier.fillMaxWidth().heightIn(max = 230.dp)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 66.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            itemsIndexed(lyrics) { i, line ->
                val active = i == idx
                val color by animateColorAsState(
                    if (active) deep else c.ink2, label = "lyricColor")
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
                                    style = FlymeType.sheetTitle,
                                    fontWeight = FontWeight.Bold,
                                    color = if (finePos >= w.startMs) deep
                                        else c.ink2,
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
                        Text(line.translation, style = FlymeType.caption, color = c.ink2,
                            textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

/** 「公开上大厅」开关行（创建卡与房内房主卡共用，样式同静默共听）。 */
@Composable
private fun LobbySwitchRow(
    checked: Boolean,
    subtitle: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("公开上大厅", style = FlymeType.body,
                fontWeight = FontWeight.SemiBold, color = c.ink)
            Text(subtitle, style = FlymeType.caption, color = c.ink2)
        }
        Switch(
            checked = checked,
            modifier = Modifier.a11ySwitch("公开上大厅", checked),
            onCheckedChange = onCheckedChange,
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
    filled: Boolean = false,
    tint: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(if (filled) tint else c.inset)
            .flymeClickable(label, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null,
            tint = if (filled) Color.White else c.ink,
            modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = FlymeType.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = if (filled) Color.White else c.ink)
    }
}

/** 邀请二维码：ZXing 本地生成（不引外部服务），白底黑码保证可扫。 */
@Composable
private fun TogetherQrImage(content: String, size: Dp) {
    val bitmap = remember(content) {
        runCatching {
            val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
                content, com.google.zxing.BarcodeFormat.QR_CODE, 512, 512,
                mapOf(
                    com.google.zxing.EncodeHintType.MARGIN to 1,
                    com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8",
                ),
            )
            val bmp = android.graphics.Bitmap.createBitmap(
                matrix.width, matrix.height,
                android.graphics.Bitmap.Config.ARGB_8888)
            for (x in 0 until matrix.width) {
                for (y in 0 until matrix.height) {
                    bmp.setPixel(
                        x, y,
                        if (matrix[x, y]) android.graphics.Color.BLACK
                        else android.graphics.Color.WHITE)
                }
            }
            bmp
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap.asImageBitmap(), "一起听邀请二维码",
            Modifier.size(size).clip(RoundedCornerShape(14.dp)),
        )
    }
}

/** 房主客人权限开关行（加歌/切歌，与大厅开关同风格）。 */
@Composable
private fun PermissionSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = FlymeType.body,
                fontWeight = FontWeight.SemiBold, color = c.ink)
            Text(subtitle, style = FlymeType.caption, color = c.ink2)
        }
        Switch(
            checked = checked,
            modifier = Modifier.a11ySwitch(title, checked),
            onCheckedChange = onCheckedChange,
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

/** 表情喷洒：爱心/闪光粒子从底部升起散开，受动效强度控制，不拦截触摸。 */
@Composable
private fun EmojiSpray(
    triggerKey: String?,
    intensity: Int,
    accent: Color,
    modifier: Modifier = Modifier,
    onFinished: () -> Unit,
) {
    if (triggerKey == null || intensity <= 0) {
        LaunchedEffect(triggerKey) {
            if (triggerKey != null) onFinished()
        }
        return
    }
    val progress = remember(triggerKey) { Animatable(0f) }
    LaunchedEffect(triggerKey) {
        progress.snapTo(0f)
        progress.animateTo(
            1f,
            androidx.compose.animation.core.tween(
                1400, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        )
        onFinished()
    }
    val c = LocalFlyme.current
    val colors = listOf(accent, c.emerald, Color(0xFFE5484D))
    Box(modifier) {
        val count = if (intensity == 1) 8 else 16
        for (i in 0 until count) {
            val p = progress.value
            // 确定性散布：横向铺开、纵向升起、轻微左右摆
            val xFrac = 0.08f + 0.84f * (i % 8) / 7f
            val rise = (0.25f + 0.55f * ((i * 37) % 10) / 9f) * p
            val sway = kotlin.math.sin((p * 6f + i).toDouble()).toFloat() * 14f
            Box(
                Modifier.fillMaxSize()
                    .padding(
                        start = (xFrac * 320).dp,
                        top = (520 - rise * 520).dp,
                    )
                    .graphicsLayer {
                        alpha = (1f - p).coerceIn(0f, 1f)
                        translationX = sway
                        val sc = 0.7f + 0.6f * p
                        scaleX = sc; scaleY = sc
                    },
            ) {
                FineIcon(
                    if (i % 3 == 2) FineGlyph.Sparkle else FineGlyph.Heart,
                    colors[i % colors.size],
                    Modifier.size(22.dp),
                )
            }
        }
    }
}

/** 语音条气泡：点按播放/停止（MediaPlayer 单例互斥）。 */
@Composable
private fun VoiceBubble(
    msg: com.xthlove.flymemusic.data.TogetherChatMsg,
    tint: Color,
) {
    var playing by remember(msg.id) { mutableStateOf(false) }
    val player = remember { MediaPlayer() }
    DisposableEffect(msg.id) {
        onDispose {
            runCatching { player.stop() }
            runCatching { player.release() }
        }
    }
    Row(
        Modifier.flymeClickable(
            if (playing) "停止播放语音" else "播放语音 ${msg.voiceDurMs / 1000} 秒",
        ) {
            if (playing) {
                runCatching { player.stop() }
                playing = false
            } else {
                runCatching {
                    player.reset()
                    player.setDataSource(msg.voicePath)
                    player.setOnCompletionListener { playing = false }
                    player.prepare()
                    player.start()
                    playing = true
                }
            }
        }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            null, tint = tint, modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            "语音 ${(msg.voiceDurMs + 999) / 1000}″",
            style = FlymeType.body, color = tint,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * 长按录语音条：按住录、松开发送（≤60 秒自动停）。
 * 麦克风权限只在第一次长按时申请；没权限/录失败如实提示。
 * 这是语音条消息，不是实时连麦。
 */
@Composable
private fun VoiceRecordButton(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    var recording by remember { mutableStateOf(false) }
    var recordSecs by remember { mutableStateOf(0) }
    val recorderRef = remember { object { var recorder: MediaRecorder? = null; var file: java.io.File? = null; var startedAt = 0L } }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) vm.toast("没给麦克风权限，录不了语音条")
        else vm.toast("已授权，再长按一次开始录")
    }
    fun stopAndSend() {
        val recorder = recorderRef.recorder ?: return
        recorderRef.recorder = null
        recording = false
        val durMs = System.currentTimeMillis() - recorderRef.startedAt
        val ok = runCatching { recorder.stop() }.isSuccess
        runCatching { recorder.release() }
        val file = recorderRef.file
        if (!ok || file == null || durMs < 600) {
            vm.toast("录得太短了，长按住说话再松开")
            return
        }
        val result = SceneTogetherSession.sendVoice(file, durMs)
        vm.toast(result.message)
    }
    LaunchedEffect(recording) {
        if (!recording) return@LaunchedEffect
        recordSecs = 0
        while (recording && recordSecs < 60) {
            delay(1000)
            recordSecs++
        }
        if (recording) stopAndSend()
    }
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(if (recording) c.warn else c.inset)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        val granted = ContextCompat.checkSelfPermission(
                            context, Manifest.permission.RECORD_AUDIO,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!granted) {
                            permissionLauncher.launch(
                                Manifest.permission.RECORD_AUDIO)
                            return@detectTapGestures
                        }
                        val dir = java.io.File(
                            context.cacheDir, "together-voice")
                            .apply { mkdirs() }
                        val file = java.io.File(
                            dir, "rec-${System.currentTimeMillis()}.m4a")
                        val recorder = MediaRecorder()
                        val started = runCatching {
                            recorder.setAudioSource(
                                MediaRecorder.AudioSource.MIC)
                            recorder.setOutputFormat(
                                MediaRecorder.OutputFormat.MPEG_4)
                            recorder.setAudioEncoder(
                                MediaRecorder.AudioEncoder.AAC)
                            recorder.setAudioSamplingRate(16000)
                            recorder.setAudioEncodingBitRate(32000)
                            recorder.setOutputFile(file.absolutePath)
                            recorder.prepare()
                            recorder.start()
                        }.isSuccess
                        if (!started) {
                            runCatching { recorder.release() }
                            vm.toast("录音启动失败，检查麦克风是否被占用")
                            return@detectTapGestures
                        }
                        recorderRef.recorder = recorder
                        recorderRef.file = file
                        recorderRef.startedAt = System.currentTimeMillis()
                        recording = true
                        tryAwaitRelease()
                        if (recording) stopAndSend()
                    },
                )
            }
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.Mic, null,
            tint = if (recording) Color.White else c.ink,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            if (recording) "正在录音 $recordSecs 秒 · 松开发送"
            else "长按说话（语音条，非实时连麦）",
            style = FlymeType.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = if (recording) Color.White else c.ink,
        )
    }
}

/** 一起听结束小票：时长/首数/谁点最多，票据风。 */
@Composable
private fun TogetherSummaryDialog(
    summary: com.xthlove.flymemusic.data.TogetherSummary,
    onDismiss: () -> Unit,
) {
    val c = LocalFlyme.current
    Dialog(onDismissRequest = onDismiss) {
        FlymeCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp)) {
                Text(
                    "一起听小票", style = FlymeType.sheetTitle,
                    fontWeight = FontWeight.Bold, color = c.ink)
                Spacer(Modifier.height(4.dp))
                Text(
                    summary.roomName, style = FlymeType.caption, color = c.ink2)
                Spacer(Modifier.height(14.dp))
                val mins = summary.durationMs / 60_000
                SummaryRow("一起听了", if (mins >= 1) "$mins 分钟" else "不到 1 分钟")
                SummaryRow("播了", "${summary.playedCount} 首")
                SummaryRow("成员", "${summary.memberCount} 人")
                if (summary.topRequester.isNotBlank()) {
                    SummaryRow(
                        "点歌最多",
                        "${summary.topRequester} · ${summary.topRequestCount} 首")
                }
                SummaryRow("聊天", "${summary.chatCount} 条")
                if (summary.trackNames.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth().height(0.5.dp)
                        .background(c.hairline))
                    Spacer(Modifier.height(10.dp))
                    Text(
                        summary.trackNames.takeLast(8)
                            .joinToString(" · ") { "《$it》" },
                        style = FlymeType.caption, color = c.ink2)
                }
                Spacer(Modifier.height(18.dp))
                InkPillButton("收下小票") { onDismiss() }
            }
        }
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = FlymeType.bodySmall, color = c.ink2)
        Spacer(Modifier.weight(1f))
        Text(
            value, style = FlymeType.body,
            fontWeight = FontWeight.SemiBold, color = c.ink)
    }
}
