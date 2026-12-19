package com.xthlove.flymemusic.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.xthlove.flymemusic.data.AccountException
import com.xthlove.flymemusic.data.AccountSyncStatus
import com.xthlove.flymemusic.data.accountDisplayId
import com.xthlove.flymemusic.data.accountUsernameOf
import com.xthlove.flymemusic.data.filterUsernameInput
import com.xthlove.flymemusic.data.passwordError
import com.xthlove.flymemusic.data.passwordStrength
import com.xthlove.flymemusic.data.usernameError
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 账号与云同步（0.4.0）：分段 登录 / 注册 / 邮件链接。
 * 登录/注册是用户名+密码直接创建账号（无邮箱，用户名可起中文，
 * 内部合成邮箱映射见 data/AccountSync.kt；密码忘了无法找回，
 * 页面明说）；
 * 邮件链接（Magic Link，无密码，点链接跳回 App，数字验证码折叠
 * 为备选）保留为选项，好处是能靠邮箱重新登录。
 * 收藏/歌单/统计/设置/主题跨设备同步。不登录本地功能全部可用；
 * 云端表未建或断网时页面如实显示降级状态，不假报成功。
 * 入口：「我的」页账号卡 + 设置页「账号与同步」。
 */

/** 「我的」/设置共用的账号入口行：头像 + 昵称/状态，一眼看清登录态。 */
@Composable
fun AccountEntryCard(vm: AppViewModel) {
    val c = LocalFlyme.current
    val state by vm.account.state.collectAsState()
    val session = state.session
    FlymeCard(
        Modifier.fillMaxWidth(),
        onClick = { vm.navigate(Screen.Account) },
        clickLabel = if (session == null) "账号与同步，未登录"
            else "账号与同步，已登录 ${accountDisplayId(session.email)}",
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AccountAvatar(
                nickname = state.profile?.nickname
                    ?: session?.let { sessionDisplayName(it.email) } ?: "",
                avatarUrl = state.profile?.avatarUrl ?: "",
                sizeDp = 48,
                localAvatarPath = state.profile?.localAvatarPath ?: "",
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (session == null) "账号与同步"
                    else state.profile?.nickname?.ifBlank { null }
                        ?: sessionDisplayName(session.email),
                    style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        session == null ->
                            "未登录 · 本地功能全部可用，登录后跨设备同步"
                        state.syncing -> "正在同步…"
                        state.status == AccountSyncStatus.NeedsSetup ->
                            "已登录 · 云端数据表还没建好，本地照常可用"
                        state.status == AccountSyncStatus.Error ->
                            "已登录 · 上次同步没完成，点进来重试"
                        state.lastSyncAt > 0 ->
                            "已登录 · 上次同步 ${formatSyncTime(state.lastSyncAt)}"
                        else -> "已登录 · 还没同步过"
                    },
                    style = FlymeType.caption, color = c.ink2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            FlymeChevron()
        }
    }
}

/**
 * 账号头像（入口卡/账号页/资料编辑共用）：本机选图优先，其次
 * 云端链接，都没有显示昵称首字。本地文件名带时间戳，
 * 换图后各处立即刷新，不吃旧缓存。
 */
@Composable
fun AccountAvatar(
    nickname: String,
    avatarUrl: String,
    sizeDp: Int,
    localAvatarPath: String = "",
) {
    val c = LocalFlyme.current
    val request = rememberSizedImageRequest(avatarUrl, sizeDp * 3)
    val localFile = remember(localAvatarPath) {
        // 文件在但已损坏（旧版本残留/被清理截断）时不占位空白，
        // 回落云端链接或昵称首字；512px JPEG 读尺寸开销可忽略
        localAvatarPath.takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?.takeIf { it.isFile && it.length() > 0 }
            ?.takeIf { file ->
                val bounds = android.graphics.BitmapFactory.Options()
                    .apply { inJustDecodeBounds = true }
                runCatching {
                    android.graphics.BitmapFactory.decodeFile(
                        file.absolutePath, bounds,
                    )
                }
                bounds.outWidth > 0 && bounds.outHeight > 0
            }
    }
    Box(
        Modifier.size(sizeDp.dp).clip(CircleShape).background(c.inset)
            .border(
                1.dp,
                c.ink.copy(alpha = if (c.dark) 0.20f else 0.12f),
                CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (localFile != null) {
            AsyncImage(
                model = localFile, contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else if (request != null) {
            AsyncImage(
                model = request, contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Text(
                nickname.trim().take(1).ifBlank { "♪" },
                fontSize = (sizeDp / 2).sp,
                fontWeight = FontWeight.SemiBold, color = c.ink2,
            )
        }
    }
}

private fun formatSyncTime(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

/** 无昵称时的显示名：用户名账号解码还原（中文等），不露编码前缀。 */
private fun sessionDisplayName(email: String): String =
    accountUsernameOf(email) ?: email.substringBefore('@')

@Composable
fun AccountPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val scope = rememberCoroutineScope()
    val state by vm.account.state.collectAsState()
    val session = state.session

    // 分段：0 登录 / 1 注册 / 2 邮件链接；默认落在用户名登录
    var tab by remember { mutableIntStateOf(0) }
    var username by remember { mutableStateOf(vm.account.lastUsername()) }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var formError by remember { mutableStateOf<String?>(null) }
    var email by remember {
        mutableStateOf(
            session?.email?.takeIf { accountUsernameOf(it) == null }
                ?: vm.account.pendingEmail(),
        )
    }
    var code by remember { mutableStateOf("") }
    var linkSent by remember { mutableStateOf(false) }
    var showCodeLogin by remember { mutableStateOf(false) }
    var cooldown by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var showConfig by remember { mutableStateOf(false) }
    var showSignOut by remember { mutableStateOf(false) }
    var showDeleteAccount by remember { mutableStateOf(false) }
    var deleteBusy by remember { mutableStateOf(false) }
    // 本地选图头像：系统 Photo Picker（免存储权限），选完立即保存
    val context = LocalContext.current
    var avatarBusy by remember { mutableStateOf(false) }
    val avatarPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null || avatarBusy) return@rememberLauncherForActivityResult
        avatarBusy = true
        scope.launch {
            try {
                vm.toast(vm.account.setLocalAvatar(context, uri))
            } catch (e: AccountException) {
                vm.toast(e.message ?: "头像保存失败")
            } finally {
                avatarBusy = false
            }
        }
    }
    fun pickAvatar() {
        if (avatarBusy) return
        vm.launchAfterSystemConfirm(scope, SystemGates.STORAGE_FILES) {
            try {
                avatarPicker.launch(
                    PickVisualMediaRequest(
                        ActivityResultContracts.PickVisualMedia.ImageOnly,
                    ),
                )
            } catch (_: Exception) {
                vm.toast("系统相册打不开，请检查系统图片选择器")
            }
        }
    }

    // 邮箱本地校验：空/格式不对当场在表单里说清，不发请求、
    // 不只靠一闪而过的 toast（登录失败看不清原因是老问题）
    fun emailLocalError(): String? {
        val e = email.trim()
        return when {
            e.isEmpty() -> "先填邮箱，再发送登录链接"
            !e.contains('@') || e.startsWith('@') || e.endsWith('@') ||
                !e.substringAfter('@').contains('.') ->
                "邮箱格式不对，检查一下 @ 和后面的域名"
            else -> null
        }
    }

    LaunchedEffect(cooldown) {
        if (cooldown > 0) {
            delay(1000)
            cooldown -= 1
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp, bottom = 190.dp,
        ),
    ) {
        item { SubPageHeader(vm, "账号与同步") }

        if (session == null) {
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AccountAvatar("", "", 52)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "登录后跨设备同步",
                                    style = FlymeType.cardTitle,
                                    fontWeight = FontWeight.SemiBold,
                                    color = c.ink,
                                )
                                Text(
                                    "收藏、歌单、统计、设置与主题",
                                    style = FlymeType.caption, color = c.ink2,
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "不登录也能用全部本地功能。登录后数据同步到" +
                                "云端，换手机登录同一账号即可恢复。",
                            style = FlymeType.body, color = c.ink2,
                        )
                        Spacer(Modifier.height(16.dp))
                        SegmentedControl(
                            listOf("登录", "注册", "邮件链接"), tab,
                        ) {
                            tab = it
                            formError = null
                        }
                        Spacer(Modifier.height(16.dp))

                        if (tab == 2) {
                            // 邮件链接登录（保留为选项）：不用设密码，
                            // 点邮件链接跳回 App；好处是能靠邮箱重新
                            // 登录（等同找回），坏处是要等邮件。
                            Text(
                                "不用设密码，点邮件里的链接自动登录。" +
                                    "以后换设备或忘了账号，靠邮箱就能" +
                                    "重新登录。",
                                style = FlymeType.body, color = c.ink2,
                            )
                            Spacer(Modifier.height(14.dp))
                            FlymeTextField(
                                value = email,
                                onValueChange = { email = it; formError = null },
                                label = "邮箱", placeholder = "you@example.com",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(12.dp))
                            InkPillButton(
                                when {
                                    busy -> "处理中…"
                                    cooldown > 0 -> "${cooldown} 秒后重发"
                                    linkSent -> "重新发送登录链接"
                                    else -> "发送登录链接"
                                },
                            ) {
                                if (busy || cooldown > 0) return@InkPillButton
                                val localError = emailLocalError()
                                if (localError != null) {
                                    formError = localError
                                    return@InkPillButton
                                }
                                busy = true
                                formError = null
                                scope.launch {
                                    try {
                                        vm.toast(
                                            vm.account.sendMagicLink(email.trim()),
                                        )
                                        linkSent = true
                                        cooldown = 60
                                    } catch (e: AccountException) {
                                        // 失败原因常驻表单里，toast 消失也能看清
                                        formError = e.message ?: "发送失败，稍后再试"
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                            if (formError != null) {
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    formError!!,
                                    style = FlymeType.caption, color = c.warn,
                                )
                            }
                            if (linkSent) {
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    "打开这台手机的邮箱，点邮件里的登录" +
                                        "链接，会自动回到 App 完成登录。" +
                                        "请不要在电脑上点：链接只能用一" +
                                        "次，在电脑上点过就失效了。没收到" +
                                        "看看垃圾邮件；过期就重新发送。若" +
                                        "点开后没跳回 App，把链接复制到" +
                                        "手机浏览器打开。",
                                    style = FlymeType.caption, color = c.ink3,
                                )
                            }
                            // 备选：邮件模板将来配了数字验证码时可用；
                            // 现在的邮件只有链接，默认折叠不误导
                            Spacer(Modifier.height(6.dp))
                            TextButton(
                                onClick = { showCodeLogin = !showCodeLogin },
                            ) {
                                Text(
                                    if (showCodeLogin) "收起验证码登录"
                                    else "邮件里有数字验证码？用验证码登录",
                                    style = FlymeType.label, color = c.ink2,
                                )
                            }
                            if (showCodeLogin) {
                                FlymeTextField(
                                    value = code,
                                    onValueChange = {
                                        code = it.filter { ch -> ch.isDigit() }
                                            .take(10)
                                        formError = null
                                    },
                                    label = "验证码",
                                    placeholder = "邮件里的数字验证码",
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(12.dp))
                                InkPillButton(
                                    if (busy) "登录中…" else "登录并同步",
                                ) {
                                    if (busy) return@InkPillButton
                                    val localError = emailLocalError()
                                        ?: if (code.isBlank()) {
                                            "先填邮件里的数字验证码；" +
                                                "没有数字就点邮件里的链接"
                                        } else null
                                    if (localError != null) {
                                        formError = localError
                                        return@InkPillButton
                                    }
                                    busy = true
                                    formError = null
                                    scope.launch {
                                        try {
                                            vm.toast(
                                                vm.account.verifyOtp(
                                                    email.trim(), code,
                                                ),
                                            )
                                            code = ""
                                        } catch (e: AccountException) {
                                            formError = e.message
                                                ?: "登录失败，检查验证码后重试"
                                        } finally {
                                            busy = false
                                        }
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    if (linkSent) {
                                        "只有邮件里真的有数字验证码时才填" +
                                            "这里；没有数字就点邮件里的链接。"
                                    } else {
                                        "先点上面发送登录邮件；只有邮件里" +
                                            "真的有数字验证码时才填这里。"
                                    },
                                    style = FlymeType.caption, color = c.ink3,
                                )
                            }
                        } else {
                            // 用户名+密码（登录/注册共用表单）：无邮箱
                            // 直接创建账号；代价是密码忘了无法找回，
                            // 注册页必须明说并让用户输两遍防手误。
                            val registering = tab == 1
                            AccountField(
                                value = username,
                                onValueChange = {
                                    // 中文/字母/数字 + _ - · . 都收，
                                    // 最多 24 字（过滤规则在数据层）
                                    username = filterUsernameInput(it)
                                    formError = null
                                },
                                label = "用户名",
                                placeholder = "中文或英文，如：小明 / xiaoming",
                                hint = when {
                                    username.isEmpty() -> if (registering) {
                                        "1–24 个字，中文、英文、数字和 " +
                                            "_ - · . 都可以"
                                    } else {
                                        null
                                    }
                                    usernameError(username) != null ->
                                        usernameError(username)
                                    registering ->
                                        "不分大小写，注册后就是你的账号名"
                                    else -> null
                                },
                                hintWarn = username.isNotEmpty() &&
                                    usernameError(username) != null,
                            )
                            Spacer(Modifier.height(12.dp))
                            AccountField(
                                value = password,
                                onValueChange = {
                                    password = it.take(72)
                                    formError = null
                                },
                                label = "密码",
                                placeholder = if (registering) {
                                    "至少 6 位"
                                } else {
                                    "注册时设的密码"
                                },
                                isPassword = true,
                                passwordVisible = showPassword,
                                onTogglePassword = {
                                    showPassword = !showPassword
                                },
                            )
                            if (registering && password.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                PasswordStrengthBar(password)
                            }
                            if (registering) {
                                Spacer(Modifier.height(12.dp))
                                AccountField(
                                    value = confirmPassword,
                                    onValueChange = {
                                        confirmPassword = it.take(72)
                                        formError = null
                                    },
                                    label = "再输一次密码",
                                    placeholder = "和上面一致",
                                    isPassword = true,
                                    passwordVisible = showPassword,
                                    onTogglePassword = {
                                        showPassword = !showPassword
                                    },
                                    hint = if (
                                        confirmPassword.isNotEmpty() &&
                                        confirmPassword != password
                                    ) "两次输入的密码不一致" else null,
                                    hintWarn = true,
                                )
                                Spacer(Modifier.height(14.dp))
                                Text(
                                    "请记住密码：用户名账号不绑定邮箱，" +
                                        "密码忘了无法找回，旧账号的云端" +
                                        "数据也找不回。想能靠邮箱找回，" +
                                        "请改用「邮件链接」登录。",
                                    style = FlymeType.caption, color = c.warn,
                                )
                            }
                            if (formError != null) {
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    formError!!,
                                    style = FlymeType.caption, color = c.warn,
                                )
                                // 登录失败给明确出路，不让人对着错误发呆：
                                // 没账号去注册，或改走能靠邮箱找回的邮件链接
                                if (!registering) {
                                    Row {
                                        TextButton(onClick = {
                                            tab = 1; formError = null
                                        }) {
                                            Text(
                                                "没有账号？去注册",
                                                style = FlymeType.label,
                                                color = c.ink,
                                            )
                                        }
                                        TextButton(onClick = {
                                            tab = 2; formError = null
                                        }) {
                                            Text(
                                                "改用邮件链接登录",
                                                style = FlymeType.label,
                                                color = c.ink2,
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(16.dp))
                            InkPillButton(
                                when {
                                    busy && registering -> "创建中…"
                                    busy -> "登录中…"
                                    registering -> "创建账号并登录"
                                    else -> "登录并同步"
                                },
                            ) {
                                if (busy) return@InkPillButton
                                val localError = usernameError(username)
                                    ?: passwordError(password)
                                    ?: if (
                                        registering &&
                                        confirmPassword != password
                                    ) "两次输入的密码不一致" else null
                                if (localError != null) {
                                    formError = localError
                                    return@InkPillButton
                                }
                                busy = true
                                formError = null
                                scope.launch {
                                    try {
                                        val msg = if (registering) {
                                            vm.account.signUpWithUsername(
                                                username, password,
                                            )
                                        } else {
                                            vm.account.signInWithUsername(
                                                username, password,
                                            )
                                        }
                                        password = ""
                                        confirmPassword = ""
                                        vm.toast(msg)
                                    } catch (e: AccountException) {
                                        formError = e.message ?: "没成功，稍后再试"
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                            if (!registering) {
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    "还没有账号？切到上面「注册」直接创建，" +
                                        "不用邮箱。忘记密码：用户名账号" +
                                        "没有绑定邮箱，无法找回，只能重新" +
                                        "注册新账号。",
                                    style = FlymeType.caption, color = c.ink3,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AccountAvatar(
                                nickname = state.profile?.nickname
                                    ?: sessionDisplayName(session.email),
                                avatarUrl = state.profile?.avatarUrl ?: "",
                                sizeDp = 60,
                                localAvatarPath =
                                    state.profile?.localAvatarPath ?: "",
                            )
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    state.profile?.nickname?.ifBlank { null }
                                        ?: sessionDisplayName(session.email),
                                    style = FlymeType.sheetTitle,
                                    fontWeight = FontWeight.SemiBold,
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    accountDisplayId(session.email),
                                    style = FlymeType.caption, color = c.ink2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        // 同步状态行：颜色+文案都如实反映真实状态
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                when (state.status) {
                                    AccountSyncStatus.Syncing ->
                                        Icons.Outlined.Sync
                                    AccountSyncStatus.Idle ->
                                        Icons.Outlined.CloudDone
                                    AccountSyncStatus.NeedsSetup ->
                                        Icons.Outlined.CloudOff
                                    else -> Icons.Outlined.CloudOff
                                },
                                null,
                                tint = when (state.status) {
                                    AccountSyncStatus.Idle -> c.emerald
                                    AccountSyncStatus.Syncing -> c.ink2
                                    else -> c.warn
                                },
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                state.message,
                                style = FlymeType.body, color = c.ink,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (state.lastSyncAt > 0) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "上次同步成功：${formatSyncTime(state.lastSyncAt)}",
                                style = FlymeType.caption, color = c.ink3,
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            InkPillButton(
                                if (state.syncing) "同步中…" else "立即同步",
                            ) {
                                if (state.syncing) return@InkPillButton
                                scope.launch {
                                    vm.toast(vm.account.syncNow(manual = true))
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "自动同步",
                                    style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold,
                                    color = c.ink,
                                )
                                Text(
                                    "打开 App 和数据变化后自动同步",
                                    style = FlymeType.caption, color = c.ink2,
                                )
                            }
                            FlymeSwitch(
                                checked = state.autoSync,
                                onCheckedChange = { vm.account.setAutoSync(it) },
                                desc = "自动同步",
                            )
                        }
                    }
                }
            }

            item { SectionTitle("个人资料") }
            item {
                // 表单状态绑账号+资料版本：换账号时旧昵称/链接
                // 输入框不许串到新账号
                var nickname by remember(
                    session.userId, state.profile?.updatedAt,
                ) {
                    mutableStateOf(state.profile?.nickname ?: "")
                }
                // 链接只是备选：默认折叠。已上传的云端头像链接
                // 不进输入框（改昵称保存时传 null 不动头像，
                // 不会被空/旧输入值洗掉）；外部链接才预填。
                val savedAvatarUrl = state.profile?.avatarUrl ?: ""
                val savedIsUploaded =
                    "/storage/v1/object/public/avatars/" in savedAvatarUrl
                var avatarUrl by remember(
                    session.userId, state.profile?.updatedAt,
                ) {
                    mutableStateOf(
                        if (savedIsUploaded) "" else savedAvatarUrl,
                    )
                }
                var showAvatarLink by remember(session.userId) {
                    mutableStateOf(false)
                }
                var saving by remember { mutableStateOf(false) }
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp)) {
                        // 头像：本地选图为主入口，链接只是备选
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AccountAvatar(
                                nickname = nickname.ifBlank {
                                    state.profile?.nickname ?: ""
                                },
                                avatarUrl = if (showAvatarLink) avatarUrl
                                    else savedAvatarUrl,
                                sizeDp = 72,
                                localAvatarPath =
                                    state.profile?.localAvatarPath ?: "",
                            )
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                InkPillButton(
                                    if (avatarBusy) "保存中…" else "从相册选择头像",
                                ) { pickAvatar() }
                                if (
                                    (state.profile?.localAvatarPath ?: "")
                                        .isNotBlank() ||
                                    (state.profile?.avatarUrl ?: "").isNotBlank()
                                ) {
                                    Spacer(Modifier.height(6.dp))
                                    TextButton(
                                        onClick = {
                                            if (avatarBusy) return@TextButton
                                            avatarBusy = true
                                            scope.launch {
                                                try {
                                                    vm.toast(
                                                        vm.account.removeAvatar(),
                                                    )
                                                    // 只有真移除成功
                                                    // 才清输入框；失败
                                                    // 保留可重试状态
                                                    if (vm.account.state.value
                                                            .profile?.avatarUrl
                                                            .isNullOrBlank()
                                                    ) {
                                                        avatarUrl = ""
                                                        showAvatarLink = false
                                                    }
                                                } catch (e: AccountException) {
                                                    vm.toast(
                                                        e.message ?: "移除失败",
                                                    )
                                                } finally {
                                                    avatarBusy = false
                                                }
                                            }
                                        },
                                    ) {
                                        Text(
                                            "移除头像",
                                            style = FlymeType.label,
                                            color = c.warn,
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "选图会自动裁成方形存到本机，各处头像立即更新。" +
                                "云端头像存储准备好时会自动上传同步，换设备" +
                                "也能看到；没准备好时只存本机，保存时会如实" +
                                "告诉你。",
                            style = FlymeType.caption, color = c.ink3,
                        )
                        Spacer(Modifier.height(16.dp))
                        FlymeTextField(
                            value = nickname,
                            onValueChange = { nickname = it },
                            label = "昵称",
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(4.dp))
                        // 备选入口：折叠的文字按钮，不与选图/昵称抢层级
                        TextButton(
                            onClick = { showAvatarLink = !showAvatarLink },
                        ) {
                            Text(
                                when {
                                    showAvatarLink -> "收起图片链接"
                                    savedAvatarUrl.isNotBlank() &&
                                        !savedIsUploaded ->
                                        "备选：当前头像来自图片链接，点开修改"
                                    else -> "备选：不用相册，填图片链接"
                                },
                                style = FlymeType.label, color = c.ink2,
                            )
                        }
                        if (showAvatarLink) {
                            FlymeTextField(
                                value = avatarUrl,
                                onValueChange = { avatarUrl = it },
                                label = "头像图片链接（https）",
                                placeholder = "https://…",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "填链接保存后头像改用这张图；清空链接" +
                                    "保存则去掉链接头像。本机选图仍" +
                                    "优先显示，要彻底去掉用「移除头像」。",
                                style = FlymeType.caption, color = c.ink3,
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        InkPillButton(if (saving) "保存中…" else "保存资料") {
                            if (saving) return@InkPillButton
                            saving = true
                            scope.launch {
                                try {
                                    vm.toast(
                                        vm.account.updateProfile(
                                            nickname,
                                            // 没展开备选链接就传
                                            // null：只改昵称，
                                            // 不动现有头像
                                            if (showAvatarLink) avatarUrl
                                            else null,
                                        ),
                                    )
                                } catch (e: AccountException) {
                                    vm.toast(e.message ?: "保存失败")
                                } finally {
                                    saving = false
                                }
                            }
                        }
                    }
                }
            }
        }

        item { SectionTitle("同步说明") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    SyncNote(
                        "同步什么",
                        "收藏、我的歌单与收藏的在线歌单、听歌统计、" +
                            "普通设置与主题、昵称和头像。本地选图头像在云端" +
                            "头像存储准备好时才会上传；密钥、服务器地址、" +
                            "AI 对话和其余本机文件不会上云。",
                    )
                    SyncNote(
                        "两台设备都改了怎么办",
                        "收藏和歌单取两边合并，删掉的不会被另一台恢复；" +
                            "设置和主题以最后修改的为准；统计把两边的" +
                            "播放记录合并，时长只增不减。",
                    )
                    SyncNote(
                        "用户名账号与找回密码",
                        "用户名可以起中文，账号不绑定邮箱，注册不用" +
                            "等邮件；代价是" +
                            "密码忘了无法找回，只能重新注册新账号，旧" +
                            "账号的云端数据找不回。邮件链接账号不用记" +
                            "密码，靠邮箱就能重新登录。",
                    )
                    SyncNote(
                        "没网或云端没准备好",
                        "本地功能照常可用，页面会如实提示同步没完成；" +
                            "联网后点「立即同步」即可补上，不会假报成功。",
                    )
                    if (state.status == AccountSyncStatus.NeedsSetup) {
                        SyncNote(
                            "云端数据表还没建",
                            "在云端控制台的 SQL 编辑器里运行仓库的 " +
                                "supabase/040_account_sync.sql 建表后，" +
                                "回来点「立即同步」。建表前本地数据不受影响。",
                        )
                    }
                }
            }
        }

        item { SectionTitle("云端服务") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.Dns, "云端项目配置",
                    "与一起听共用 · 留空恢复默认项目",
                ) { showConfig = true }
                if (session != null) {
                    EntryDivider()
                    EntryRow(
                        Icons.Outlined.Logout, "退出登录",
                        "只退出账号，本地收藏歌单都保留",
                    ) { showSignOut = true }
                    EntryDivider()
                    EntryRow(
                        Icons.Outlined.DeleteForever, "删除账号",
                        "删云端账号与同步/社区数据，本地数据保留",
                    ) { showDeleteAccount = true }
                }
            }
        }
    }

    if (showConfig) {
        AccountConfigDialog(vm) { showConfig = false }
    }
    if (showDeleteAccount) {
        AlertDialog(
            onDismissRequest = { if (!deleteBusy) showDeleteAccount = false },
            title = {
                Text(
                    "删除账号？", style = FlymeType.sheetTitle,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    "将删除云端账号本身，以及云端同步数据、资料、" +
                        "社区发布的歌单/评论/点赞/关注和云端头像，" +
                        "删掉后不能恢复。手机本地的收藏、歌单和" +
                        "统计会保留，只是不会再同步。",
                    style = FlymeType.body, color = c.ink2,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !deleteBusy,
                    onClick = {
                        deleteBusy = true
                        scope.launch {
                            val msg = vm.account.deleteAccount()
                            deleteBusy = false
                            showDeleteAccount = false
                            vm.toast(msg)
                        }
                    },
                ) {
                    Text(
                        if (deleteBusy) "删除中…" else "确认删除",
                        style = FlymeType.label,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !deleteBusy,
                    onClick = { showDeleteAccount = false },
                ) {
                    Text("取消", style = FlymeType.label)
                }
            },
        )
    }
    if (showSignOut) {
        AlertDialog(
            onDismissRequest = { showSignOut = false },
            title = {
                Text(
                    "退出登录？", style = FlymeType.sheetTitle,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    "退出后不再自动同步，本地收藏、歌单和统计都保留；" +
                        "云端数据也不会删除，重新登录即可继续同步。",
                    style = FlymeType.body, color = c.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showSignOut = false
                    scope.launch { vm.toast(vm.account.signOut()) }
                }) {
                    Text(
                        "退出登录", style = FlymeType.label,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showSignOut = false }) {
                    Text("取消", style = FlymeType.label)
                }
            },
        )
    }
}

/**
 * 账号表单输入框：与 FlymeTextField 同一套形状/配色，额外支持
 * 密码遮罩+显隐切换与字段下的人话提示（FlymeTextField 没有这些
 * 参数，只在账号页本地补，不动共享组件）。
 */
@Composable
private fun AccountField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    hint: String? = null,
    hintWarn: Boolean = false,
    isPassword: Boolean = false,
    passwordVisible: Boolean = false,
    onTogglePassword: (() -> Unit)? = null,
) {
    val c = LocalFlyme.current
    Column {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label, style = FlymeType.caption) },
            placeholder = {
                Text(placeholder, style = FlymeType.body, color = c.ink3)
            },
            singleLine = true,
            textStyle = FlymeType.body.copy(color = c.ink),
            shape = RoundedCornerShape(FlymeTokens.radiusInner),
            visualTransformation = if (isPassword && !passwordVisible) {
                PasswordVisualTransformation()
            } else {
                VisualTransformation.None
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = if (isPassword) {
                    KeyboardType.Password
                } else {
                    // 用户名可起中文，必须给普通文本键盘（Ascii
                    // 会把输入法锁在英文，中文名根本打不出来）
                    KeyboardType.Text
                },
            ),
            trailingIcon = if (isPassword && onTogglePassword != null) {
                {
                    IconButton(onClick = onTogglePassword) {
                        Icon(
                            if (passwordVisible) {
                                Icons.Outlined.VisibilityOff
                            } else {
                                Icons.Outlined.Visibility
                            },
                            contentDescription = if (passwordVisible) {
                                "隐藏密码"
                            } else {
                                "显示密码"
                            },
                            tint = c.ink3,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            } else {
                null
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = c.ink,
                unfocusedBorderColor = c.hairline,
                focusedContainerColor = c.surface,
                unfocusedContainerColor = c.inset.copy(alpha = 0.55f),
                focusedLabelColor = c.ink2,
                unfocusedLabelColor = c.ink2,
                cursorColor = c.ink,
            ),
        )
        if (hint != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                hint, style = FlymeType.caption,
                color = if (hintWarn) c.warn else c.ink3,
            )
        }
    }
}

/** 密码强度：四格细条 + 人话提示，颜色只用墨色/翡翠/警告三档。 */
@Composable
private fun PasswordStrengthBar(password: String) {
    val c = LocalFlyme.current
    val (level, hint) = passwordStrength(password)
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(4) { i ->
                Box(
                    Modifier.weight(1f).height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(
                            when {
                                i > level -> c.inset
                                level == 0 -> c.warn
                                level >= 2 -> c.emerald
                                else -> c.ink2
                            },
                        ),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "密码强度：$hint", style = FlymeType.caption,
            color = if (level == 0) c.warn else c.ink3,
        )
    }
}

@Composable
private fun SyncNote(title: String, body: String) {
    val c = LocalFlyme.current
    Column(Modifier.padding(bottom = 14.dp)) {
        Text(
            title, style = FlymeType.body,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
        Spacer(Modifier.height(3.dp))
        Text(body, style = FlymeType.body, color = c.ink2)
    }
}

/** 云端项目配置：地址 + 公开密钥，留空恢复默认（与一起听共用）。 */
@Composable
private fun AccountConfigDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    var url by remember { mutableStateOf(vm.account.configUrl()) }
    var key by remember { mutableStateOf(vm.account.configKey()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("云端项目配置") },
        text = {
            Column {
                Text(
                    "账号同步与一起听共用同一个云端项目。填你自己的" +
                        "项目地址和公开密钥即可；留空保存恢复默认项目。" +
                        "私密密钥不要填。换项目后需要重新登录。" +
                        "自建项目还需在云端后台把 " +
                        "flymemusic://auth-callback 加入登录重定向" +
                        "白名单，否则邮件链接回不到 App；用户名注册" +
                        "还需在 Authentication → Providers → Email" +
                        " 里关掉 Confirm email，否则注册后登不进。",
                    style = FlymeType.caption, color = c.ink2,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = url, onValueChange = { url = it },
                    label = { Text("项目地址") },
                    placeholder = { Text("https://你的项目地址") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = key, onValueChange = { key = it },
                    label = { Text("公开密钥") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.toast(vm.account.updateConfig(url, key))
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
