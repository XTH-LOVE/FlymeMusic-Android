package com.xthlove.flymemusic.ui

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backspace
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.R
import com.xthlove.flymemusic.data.AppLanguage
import com.xthlove.flymemusic.data.PinHasher
import com.xthlove.flymemusic.data.appLanguage
import com.xthlove.flymemusic.data.appLockActive
import com.xthlove.flymemusic.data.appLockBiometric
import com.xthlove.flymemusic.data.appLockEnabled
import com.xthlove.flymemusic.data.appLockFailCount
import com.xthlove.flymemusic.data.appLockLockedUntilMs
import com.xthlove.flymemusic.data.appLockPinHash
import com.xthlove.flymemusic.data.appLockTimeoutMin
import com.xthlove.flymemusic.data.guestMode
import com.xthlove.flymemusic.data.isPrivatePlaylist
import com.xthlove.flymemusic.data.privatePlaylistIds
import com.xthlove.flymemusic.data.togglePrivatePlaylist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 应用锁与隐私页（设置/功能搜索入口）。 */
data object PrivacyLockScreen : Screen

/** 界面语言页。 */
data object LanguageScreen : Screen

/**
 * 隐私歌单临时显示状态（进程内）：解锁验证通过后置 true，
 * 切后台重新上锁/退出访客/进程重启后回到隐藏。
 * 访客模式下永远不显示（各页判断时 guest 优先）。
 */
object PrivacyReveal {
    val revealed = MutableStateFlow(false)
}

// ---------- 生物识别（框架 BiometricPrompt，无新依赖） ----------

/**
 * 系统生物识别是否可用：API≥28 且已录入指纹/人脸。
 * 允许设备锁屏凭据作为备选（忘记 PIN 时的真实恢复路径，
 * 前提是用户开启了生物识别解锁；页面明说这一取舍）。
 */
fun biometricAvailable(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 28) return false
    return try {
        val manager = context.getSystemService(BiometricManager::class.java)
        if (Build.VERSION.SDK_INT >= 30) {
            manager?.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            ) == BiometricManager.BIOMETRIC_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            manager?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
        }
    } catch (e: Exception) {
        false
    }
}

fun authenticateBiometric(
    activity: Activity,
    title: String,
    subtitle: String,
    onSuccess: () -> Unit,
    onError: (String) -> Unit,
) {
    if (Build.VERSION.SDK_INT < 28) {
        onError("这台手机系统版本不支持生物识别解锁")
        return
    }
    try {
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle(subtitle)
            .apply {
                if (Build.VERSION.SDK_INT >= 30) {
                    setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_WEAK or
                            BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                    )
                } else {
                    @Suppress("DEPRECATION")
                    setDeviceCredentialAllowed(true)
                }
            }
            .build()
        prompt.authenticate(
            CancellationSignal(),
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult?,
                ) {
                    onSuccess()
                }

                override fun onAuthenticationError(
                    errorCode: Int,
                    errString: CharSequence?,
                ) {
                    // 用户主动取消不吵，只回 PIN 键盘
                    // 框架常量带 BIOMETRIC_ 前缀；无 negative button（已允许设备凭据）
                    if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                    ) {
                        onError(errString?.toString() ?: "生物识别失败，请输 PIN")
                    }
                }
            },
        )
    } catch (e: Exception) {
        onError("生物识别调不起来，请输 PIN")
    }
}

// ---------- PIN 键盘 ----------

/**
 * PIN 输入键盘：圆点指示 + 大数字键（4–6 位，点确认提交；
 * 输满 6 位自动提交）。[error] 非空时红字提示并由调用方清空。
 */
@Composable
fun PinPad(
    pin: String,
    onPinChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
    enabled: Boolean = true,
) {
    val c = LocalFlyme.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(6) { i ->
                Box(
                    Modifier.size(14.dp).clip(CircleShape)
                        .background(if (i < pin.length) c.ink else c.inset),
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
        )
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                row.forEach { digit ->
                    PinKey(digit, enabled) {
                        if (pin.length < 6) {
                            val next = pin + digit
                            onPinChange(next)
                            if (next.length == 6) onSubmit(next)
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            // 确认（4–5 位时用；6 位自动提交）
            Box(
                Modifier.size(72.dp).clip(CircleShape)
                    .background(
                        if (enabled && pin.length in 4..5) c.ink else c.inset,
                    )
                    .flymeClickable("确认 PIN") {
                        if (enabled && pin.length in 4..6) onSubmit(pin)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Check, null,
                    tint = if (enabled && pin.length in 4..5) {
                        c.onInk
                    } else {
                        c.ink3
                    },
                    modifier = Modifier.size(28.dp),
                )
            }
            PinKey("0", enabled) {
                if (pin.length < 6) {
                    val next = pin + "0"
                    onPinChange(next)
                    if (next.length == 6) onSubmit(next)
                }
            }
            Box(
                Modifier.size(72.dp).clip(CircleShape).background(c.inset)
                    .flymeClickable("删除一位") {
                        if (enabled && pin.isNotEmpty()) {
                            onPinChange(pin.dropLast(1))
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Backspace, null, tint = c.ink,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}

@Composable
private fun PinKey(digit: String, enabled: Boolean, onClick: () -> Unit) {
    val c = LocalFlyme.current
    Box(
        Modifier.size(72.dp).clip(CircleShape).background(c.surface)
            .flymeClickable("数字 $digit") { if (enabled) onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            digit, style = FlymeType.headline,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) c.ink else c.ink3,
        )
    }
}

/**
 * 验 PIN 的统一逻辑（含失败计数与冷却）：
 * 连错 5 次起冷却 30 秒×(错次-4)，封顶 5 分钟；成功清零。
 * PBKDF2 在 IO 线程算，不卡键盘动画。
 */
suspend fun verifyPinWithCooldown(
    vm: AppViewModel,
    pin: String,
): PinVerifyResult {
    val now = System.currentTimeMillis()
    val lockedUntil = vm.store.appLockLockedUntilMs
    if (now < lockedUntil) {
        return PinVerifyResult.CoolingDown(
            ((lockedUntil - now) / 1000).toInt() + 1,
        )
    }
    val ok = withContext(Dispatchers.IO) {
        PinHasher.verify(pin, vm.store.appLockPinHash)
    }
    return if (ok) {
        vm.store.appLockFailCount = 0
        vm.store.appLockLockedUntilMs = 0
        PinVerifyResult.Success
    } else {
        val fails = vm.store.appLockFailCount + 1
        vm.store.appLockFailCount = fails
        if (fails >= 5) {
            val cooldownSec = minOf(30 * (fails - 4), 300)
            vm.store.appLockLockedUntilMs = now + cooldownSec * 1000L
            PinVerifyResult.Wrong(cooldownSec)
        } else {
            PinVerifyResult.Wrong(0)
        }
    }
}

sealed interface PinVerifyResult {
    data object Success : PinVerifyResult
    data class Wrong(val cooldownSec: Int) : PinVerifyResult
    data class CoolingDown(val remainSec: Int) : PinVerifyResult
}

// ---------- 锁定门禁（AppRoot 全屏盖层） ----------

/**
 * 应用锁盖层：冷启动/切后台超时后由 AppRoot 显示，盖住全部内容
 * （含迷你播放器；播放本身不停，锁屏/通知栏控制不受影响——
 * 这是防顺手翻的锁，不是停播开关，页面明说）。
 */
@Composable
fun AppLockGate(vm: AppViewModel, onUnlocked: () -> Unit) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var showForgot by remember { mutableStateOf(false) }
    val biometricOn = vm.store.appLockBiometric && biometricAvailable(context)

    fun tryBiometric() {
        val activity = context as? Activity ?: return
        authenticateBiometric(
            activity, "解锁 Flyme Music", "验证指纹/人脸，或用手机锁屏密码",
            onSuccess = {
                vm.store.appLockFailCount = 0
                vm.store.appLockLockedUntilMs = 0
                onUnlocked()
            },
            onError = { error = it },
        )
    }

    // 进锁屏自动弹一次生物识别（开着且可用时）
    LaunchedEffect(Unit) {
        if (biometricOn) tryBiometric()
    }

    Column(
        Modifier.fillMaxSize().background(c.air)
            .padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Icon(
            Icons.Outlined.Lock, null, tint = c.ink,
            modifier = Modifier.size(44.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.lock_title),
            style = FlymeType.headline,
            fontWeight = FontWeight.Bold, color = c.ink,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.lock_enter_pin),
            style = FlymeType.body, color = c.ink2,
        )
        Spacer(Modifier.height(28.dp))
        PinPad(
            pin = pin,
            onPinChange = { pin = it; error = "" },
            onSubmit = { entered ->
                if (checking) return@PinPad
                checking = true
                scope.launch {
                    when (val result = verifyPinWithCooldown(vm, entered)) {
                        PinVerifyResult.Success -> onUnlocked()
                        is PinVerifyResult.Wrong -> {
                            error = if (result.cooldownSec > 0) {
                                "PIN 不对，已连错多次，请 ${result.cooldownSec} 秒后再试"
                            } else {
                                "PIN 不对，再试一次"
                            }
                            pin = ""
                        }
                        is PinVerifyResult.CoolingDown -> {
                            error = "输错次数太多，请 ${result.remainSec} 秒后再试"
                            pin = ""
                        }
                    }
                    checking = false
                }
            },
            enabled = !checking,
        )
        Spacer(Modifier.height(16.dp))
        if (error.isNotBlank()) {
            Text(
                error, style = FlymeType.bodySmall, color = c.warn,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
        }
        if (biometricOn) {
            Row(
                Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                    .background(c.inset)
                    .flymeClickable("用生物识别解锁") { tryBiometric() }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.Fingerprint, null, tint = c.ink,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.lock_biometric),
                    style = FlymeType.body,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        TextButton(onClick = { showForgot = true }) {
            Text(stringResource(R.string.lock_forgot), color = c.ink2)
        }
        Spacer(Modifier.weight(1f))
    }

    if (showForgot) {
        AlertDialog(
            onDismissRequest = { showForgot = false },
            title = { Text("忘记 PIN 怎么办") },
            text = { Text(forgotPinText(biometricOn)) },
            confirmButton = {
                TextButton(onClick = { showForgot = false }) { Text("知道了") }
            },
        )
    }
}

/** 忘记 PIN 的如实恢复说明（不假装有后门/找回）。 */
fun forgotPinText(biometricOn: Boolean): String = buildString {
    append("PIN 只以加盐哈希存在本机，开发者和服务器都不知道你的 PIN，没有找回通道。\n\n")
    if (biometricOn) {
        append("你开着生物识别解锁：点「用生物识别解锁」，用指纹/人脸或手机锁屏密码即可进入，进去后在「应用锁与隐私」里重设 PIN。\n\n")
    } else {
        append("生物识别解锁未开启或本机不可用时，没有别的解锁办法。\n\n")
    }
    append(
        "实在进不去，只能在系统设置里清除 Flyme Music 的应用数据或卸载重装——" +
            "本机收藏、歌单、下载与统计会一并清掉；登录过账号并同步过的数据，" +
            "重装登录后可从云端恢复。清除前请先确认。",
    )
}

// ---------- 隐私设置页 ----------

@Composable
fun PrivacyLockPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val playlists by vm.store.userPlaylists.collectAsState()
    val revealed by PrivacyReveal.revealed.collectAsState()

    val lockActive = remember(settingsVer) { vm.store.appLockActive }
    val hasPin = remember(settingsVer) { vm.store.appLockPinHash.isNotBlank() }
    val biometricOn = remember(settingsVer) { vm.store.appLockBiometric }
    val biometricOk = remember { biometricAvailable(context) }
    val timeoutMin = remember(settingsVer) { vm.store.appLockTimeoutMin }
    val guest = remember(settingsVer) { vm.store.guestMode }
    val privateIds = remember(settingsVer) { vm.store.privatePlaylistIds }

    // PIN 设置流程：setup=设新PIN两遍 / change=验旧后设新 / verify=仅验证
    var pinFlow by remember { mutableStateOf<String?>(null) }
    var pinStep by remember { mutableIntStateOf(0) }
    var firstPin by remember { mutableStateOf("") }
    var pinInput by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf("") }
    var afterVerify by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun startPinFlow(flow: String, after: (() -> Unit)? = null) {
        pinFlow = flow
        pinStep = 0
        firstPin = ""
        pinInput = ""
        pinError = ""
        afterVerify = after
    }

    fun requireVerify(action: () -> Unit) {
        if (vm.store.appLockActive) {
            startPinFlow("verify", action)
        } else {
            action()
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, stringResource(R.string.privacy_title))
            Text(
                "借手机给别人听歌时，锁住收藏、歌单、统计和账号。" +
                    "应用锁防的是顺手翻看，不是加密保险箱——歌曲与歌单数据仍在本机明文存储。",
                style = FlymeType.caption, color = c.ink2,
            )
        }

        item { SectionTitle("应用锁") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                BatchBSwitchRow(
                    title = "应用锁",
                    hint = when {
                        lockActive -> "已开启：冷启动与切后台超时后需 PIN/生物识别解锁"
                        hasPin -> "已设 PIN，打开开关即启用"
                        else -> "先设一个 4–6 位 PIN 再启用"
                    },
                    checked = lockActive,
                ) { on ->
                    if (on) {
                        if (hasPin) {
                            vm.store.appLockEnabled = true
                            vm.toast("应用锁已开启")
                        } else {
                            startPinFlow("setup")
                        }
                    } else {
                        requireVerify {
                            vm.store.appLockEnabled = false
                            PrivacyReveal.revealed.value = false
                            vm.toast("应用锁已关闭（PIN 保留，可随时再开）")
                        }
                    }
                }
                if (hasPin) {
                    EntryRow(
                        Icons.Outlined.Lock, "修改 PIN",
                        "需先验证当前 PIN",
                    ) { startPinFlow("change") }
                    EntryRow(
                        Icons.Outlined.VisibilityOff, "清除 PIN",
                        "清除后应用锁与访客退出保护同时失效",
                    ) {
                        requireVerify {
                            vm.store.appLockPinHash = ""
                            vm.store.appLockEnabled = false
                            vm.toast("PIN 已清除")
                        }
                    }
                }
                BatchBSwitchRow(
                    title = "生物识别解锁",
                    hint = when {
                        !biometricOk && Build.VERSION.SDK_INT < 28 ->
                            "这台手机系统版本太低，不支持"
                        !biometricOk ->
                            "系统未录入指纹/人脸，先去系统设置录入"
                        else ->
                            "指纹/人脸或手机锁屏密码可解锁（忘记 PIN 时靠它恢复）"
                    },
                    checked = biometricOn && biometricOk,
                ) { on ->
                    if (biometricOk) {
                        vm.store.appLockBiometric = on
                    } else {
                        vm.toast("本机生物识别不可用，无法开启")
                    }
                }
                Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    Text(
                        "切后台后重新上锁", style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "冷启动只要应用锁开着就上锁；宽限期内切回来不用输 PIN。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(10.dp))
                    SegmentedControl(
                        listOf("立即", "1 分钟", "5 分钟", "15 分钟"),
                        listOf(0, 1, 5, 15).indexOf(timeoutMin).coerceAtLeast(0),
                    ) { i ->
                        vm.store.appLockTimeoutMin = listOf(0, 1, 5, 15)[i]
                    }
                }
            }
        }

        item { SectionTitle("访客模式") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                BatchBSwitchRow(
                    title = "访客模式",
                    hint = if (guest) {
                        "已开启：收藏、统计、账号、历史与隐私歌单已隐藏"
                    } else {
                        "开启后隐藏收藏/统计/账号/历史，顶部有访客横幅"
                    },
                    checked = guest,
                ) { on ->
                    if (on) {
                        vm.store.guestMode = true
                        vm.store.flush()
                        PrivacyReveal.revealed.value = false
                        // 立即离开隐私设置页，访客拿到手机时不在设置里
                        vm.back()
                        vm.toast(
                            if (hasPin) {
                                "访客模式已开启，退出需验 PIN"
                            } else {
                                "访客模式已开启（未设 PIN，任何人可退出）"
                            },
                        )
                    } else {
                        requireVerify {
                            vm.store.guestMode = false
                            vm.toast("已退出访客模式")
                        }
                    }
                }
                Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    BatchBNote(
                        if (hasPin) {
                            "退出访客模式需验 PIN/生物识别。访客期间播放照常，" +
                                "新播放仍会记入统计（只是看不到），介意的话先暂停再借出。"
                        } else {
                            "还没设 PIN：访客模式只是隐藏入口，拿到手机的人点横幅就能退出。" +
                                "想真防翻看，先在上面设 PIN 再开访客。"
                        },
                    )
                }
            }
        }

        item { SectionTitle("隐私歌单") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    BatchBNote(
                        "标为隐私的自建歌单在曲库与「我的」默认隐藏；" +
                            "验证后临时显示，切后台上锁或重启后重新隐藏。" +
                            "只隐藏入口，不加密歌单内容。",
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.inset)
                            .flymeClickable(
                                if (revealed) "重新隐藏隐私歌单" else "显示隐私歌单",
                            ) {
                                if (revealed) {
                                    PrivacyReveal.revealed.value = false
                                } else {
                                    requireVerify {
                                        PrivacyReveal.revealed.value = true
                                        vm.toast("隐私歌单已临时显示")
                                    }
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (revealed) {
                                Icons.Outlined.VisibilityOff
                            } else {
                                Icons.Outlined.Visibility
                            },
                            null, tint = c.ink, modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (revealed) "重新隐藏" else "显示隐私歌单",
                            style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                    }
                }
                if (playlists.isEmpty()) {
                    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                        BatchBNote("还没有自建歌单，先去曲库新建一个再回来标记。")
                    }
                }
            }
        }
        if (playlists.isNotEmpty()) {
            items(playlists, key = { it.id }) { playlist ->
                val isPrivate = playlist.id in privateIds
                FlymeCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    BatchBSwitchRow(
                        title = playlist.name.ifBlank { "未命名歌单" },
                        hint = "${playlist.tracks.size} 首" +
                            if (isPrivate) " · 已隐藏" else " · 正常显示",
                        checked = isPrivate,
                    ) {
                        val nowPrivate =
                            vm.store.togglePrivatePlaylist(playlist.id)
                        vm.toast(
                            if (nowPrivate) {
                                "《${playlist.name}》已设为隐私歌单"
                            } else {
                                "《${playlist.name}》已取消隐私标记"
                            },
                        )
                    }
                }
            }
        }

        item { SectionTitle("忘记 PIN 与安全边界") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    BatchBNote(forgotPinText(biometricOn && biometricOk))
                    Spacer(Modifier.height(10.dp))
                    BatchBNote(
                        "PIN 以加盐哈希（PBKDF2 12 万轮）存在本机，不进备份、不进云同步。" +
                            "但 4–6 位数字空间小，拿到本机数据文件的人可以离线穷举——" +
                            "重要数据请同时用好手机本身的锁屏。连错 5 次起会冷却等待。",
                    )
                }
            }
        }
    }

    // PIN 流程弹窗（设/改/验共用键盘）
    val flow = pinFlow
    if (flow != null) {
        val title = when {
            flow == "setup" && pinStep == 0 -> "设置 PIN（4–6 位数字）"
            flow == "setup" -> "再输一遍确认"
            flow == "change" && pinStep == 0 -> "验证当前 PIN"
            flow == "change" && pinStep == 1 -> "设置新 PIN（4–6 位数字）"
            flow == "change" -> "再输一遍新 PIN"
            else -> "验证 PIN"
        }
        AlertDialog(
            onDismissRequest = { pinFlow = null },
            title = { Text(title) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PinPad(
                        pin = pinInput,
                        onPinChange = { pinInput = it; pinError = "" },
                        onSubmit = { entered ->
                            scope.launch {
                                when (flow) {
                                    "setup" -> {
                                        if (pinStep == 0) {
                                            firstPin = entered
                                            pinStep = 1
                                            pinInput = ""
                                        } else if (entered == firstPin) {
                                            vm.store.appLockPinHash =
                                                withContext(Dispatchers.IO) {
                                                    PinHasher.hash(entered)
                                                }
                                            vm.store.appLockEnabled = true
                                            vm.store.appLockFailCount = 0
                                            vm.store.flush()
                                            pinFlow = null
                                            vm.toast("PIN 已设置，应用锁已开启")
                                        } else {
                                            pinError = "两次输入不一致，重新设置"
                                            pinStep = 0
                                            firstPin = ""
                                            pinInput = ""
                                        }
                                    }
                                    "change" -> {
                                        if (pinStep == 0) {
                                            when (
                                                verifyPinWithCooldown(vm, entered)
                                            ) {
                                                PinVerifyResult.Success -> {
                                                    pinStep = 1
                                                    pinInput = ""
                                                }
                                                else -> {
                                                    pinError = "当前 PIN 不对"
                                                    pinInput = ""
                                                }
                                            }
                                        } else if (pinStep == 1) {
                                            firstPin = entered
                                            pinStep = 2
                                            pinInput = ""
                                        } else if (entered == firstPin) {
                                            vm.store.appLockPinHash =
                                                withContext(Dispatchers.IO) {
                                                    PinHasher.hash(entered)
                                                }
                                            pinFlow = null
                                            vm.toast("PIN 已修改")
                                        } else {
                                            pinError = "两次新 PIN 不一致，重新设置"
                                            pinStep = 1
                                            firstPin = ""
                                            pinInput = ""
                                        }
                                    }
                                    else -> { // verify
                                        when (
                                            val r = verifyPinWithCooldown(
                                                vm, entered,
                                            )
                                        ) {
                                            PinVerifyResult.Success -> {
                                                val action = afterVerify
                                                pinFlow = null
                                                afterVerify = null
                                                action?.invoke()
                                            }
                                            is PinVerifyResult.Wrong -> {
                                                pinError = if (
                                                    r.cooldownSec > 0
                                                ) {
                                                    "PIN 不对，请 ${r.cooldownSec} 秒后再试"
                                                } else {
                                                    "PIN 不对"
                                                }
                                                pinInput = ""
                                            }
                                            is PinVerifyResult.CoolingDown -> {
                                                pinError =
                                                    "请 ${r.remainSec} 秒后再试"
                                                pinInput = ""
                                            }
                                        }
                                    }
                                }
                            }
                        },
                    )
                    if (pinError.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            pinError, style = FlymeType.bodySmall,
                            color = c.warn, textAlign = TextAlign.Center,
                        )
                    }
                    if (flow == "verify" && vm.store.appLockBiometric &&
                        biometricAvailable(context)
                    ) {
                        Spacer(Modifier.height(12.dp))
                        TextButton(onClick = {
                            val activity = context as? Activity
                                ?: return@TextButton
                            authenticateBiometric(
                                activity, "验证身份", "指纹/人脸或手机锁屏密码",
                                onSuccess = {
                                    val action = afterVerify
                                    pinFlow = null
                                    afterVerify = null
                                    action?.invoke()
                                },
                                onError = { pinError = it },
                            )
                        }) {
                            Text("用生物识别验证", color = c.ink)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { pinFlow = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

// ---------- 访客隐藏占位与退出 ----------

/** 访客模式下打开收藏/统计/账号等页时的占位（不露任何真实数据）。 */
@Composable
fun GuestHiddenPage(vm: AppViewModel, what: String) {
    val c = LocalFlyme.current
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Outlined.VisibilityOff, null, tint = c.ink3,
            modifier = Modifier.size(44.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "访客模式下$what 已隐藏",
            style = FlymeType.sheetTitle,
            fontWeight = FontWeight.SemiBold, color = c.ink,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "退出访客模式后恢复显示。发现、搜索与播放不受影响。",
            style = FlymeType.bodySmall, color = c.ink2,
            textAlign = TextAlign.Center,
        )
    }
}

// ---------- 界面语言页 ----------

@Composable
fun LanguagePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val current = remember(settingsVer) { vm.store.appLanguage }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, stringResource(R.string.language_title))
            Text(
                stringResource(R.string.language_hint),
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
        }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                AppLanguage.entries.forEachIndexed { index, language ->
                    if (index > 0) EntryDivider()
                    Row(
                        Modifier.fillMaxWidth()
                            .flymeClickable(
                                "切换界面语言为${language.nativeLabel}",
                                selected = language == current,
                            ) {
                                if (language != current) {
                                    vm.store.appLanguage = language
                                    // attachBaseContext 读文件，必须先同步落盘
                                    vm.store.flush()
                                    // 语言在 attachBaseContext 注入，
                                    // 重建 Activity 后全界面按新语言资源重组
                                    (context as? Activity)?.recreate()
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                language.nativeLabel,
                                style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                when (language) {
                                    AppLanguage.ZH -> "默认 · 全部文案"
                                    AppLanguage.EN -> "English · core screens"
                                    AppLanguage.ZH_TW -> "繁體 · 核心頁面"
                                },
                                style = FlymeType.caption,
                                color = c.ink2,
                            )
                        }
                        if (language == current) {
                            Icon(
                                Icons.Outlined.Check, null, tint = c.ink,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
            }
        }
        item {
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    BatchBCardTitle("翻译覆盖范围（如实说明）")
                    Spacer(Modifier.height(8.dp))
                    BatchBNote(
                        "已资源化并翻译：底部导航、发现/曲库/统计/我的的标题与主要入口、" +
                            "设置分区、下载与离线主要文案、车载与本批新页面标题等核心文案" +
                            "（79 条字符串，英/繁全量对应）。",
                    )
                    Spacer(Modifier.height(6.dp))
                    BatchBNote(
                        "尚未翻译：大量功能子页、AI 对话、歌词与歌曲信息、toast 提示等" +
                            "仍是中文硬编码，切换 English/繁體后这些地方会回落简体中文，" +
                            "不是漏显示。后续版本会逐步补齐。",
                    )
                    Spacer(Modifier.height(6.dp))
                    BatchBNote(
                        "歌曲名、歌手名、歌词按音源原文显示，不做翻译。" +
                            "语音点歌识别语言跟随界面语言。",
                    )
                }
            }
        }
    }
}

/**
 * 退出访客模式弹窗（AppRoot 横幅用）：设了 PIN 必须验 PIN/生物识别；
 * 没设 PIN 时明说任何人可退出，点确认即退（不假装有保护）。
 */
@Composable
fun GuestExitDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val hasPin = vm.store.appLockPinHash.isNotBlank()

    fun exitGuest() {
        vm.store.guestMode = false
        vm.store.flush()
        onDismiss()
        vm.toast("已退出访客模式")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("退出访客模式") },
        text = {
            if (hasPin) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "输入 PIN 验证是机主本人",
                        style = FlymeType.bodySmall, color = c.ink2,
                    )
                    Spacer(Modifier.height(16.dp))
                    PinPad(
                        pin = pin,
                        onPinChange = { pin = it; error = "" },
                        onSubmit = { entered ->
                            scope.launch {
                                when (
                                    val r = verifyPinWithCooldown(vm, entered)
                                ) {
                                    PinVerifyResult.Success -> exitGuest()
                                    is PinVerifyResult.Wrong -> {
                                        error = if (r.cooldownSec > 0) {
                                            "PIN 不对，请 ${r.cooldownSec} 秒后再试"
                                        } else {
                                            "PIN 不对"
                                        }
                                        pin = ""
                                    }
                                    is PinVerifyResult.CoolingDown -> {
                                        error = "请 ${r.remainSec} 秒后再试"
                                        pin = ""
                                    }
                                }
                            }
                        },
                    )
                    if (error.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            error, style = FlymeType.bodySmall,
                            color = c.warn, textAlign = TextAlign.Center,
                        )
                    }
                    if (vm.store.appLockBiometric &&
                        biometricAvailable(context)
                    ) {
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = {
                            val activity = context as? Activity
                                ?: return@TextButton
                            authenticateBiometric(
                                activity, "退出访客模式",
                                "指纹/人脸或手机锁屏密码",
                                onSuccess = { exitGuest() },
                                onError = { error = it },
                            )
                        }) {
                            Text("用生物识别验证", color = c.ink)
                        }
                    }
                }
            } else {
                Text(
                    "还没设 PIN，访客模式只是隐藏入口，任何人都能退出。" +
                        "想让退出需要验证，先去「应用锁与隐私」设 PIN。",
                )
            }
        },
        confirmButton = {
            if (!hasPin) {
                TextButton(onClick = { exitGuest() }) {
                    Text("退出访客", color = c.ink)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
