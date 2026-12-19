package com.xthlove.flymemusic.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.AppUpdate
import com.xthlove.flymemusic.data.DownloadManager
import com.xthlove.flymemusic.data.UpdateCheck
import com.xthlove.flymemusic.data.UpdateInfo
import com.xthlove.flymemusic.data.UpdateInstaller
import com.xthlove.flymemusic.data.cleanReleaseNotes
import com.xthlove.flymemusic.data.dataSaver
import com.xthlove.flymemusic.data.formatBytes
import com.xthlove.flymemusic.data.isUpdateVersionSuppressed
import com.xthlove.flymemusic.data.trafficMonthBytes
import com.xthlove.flymemusic.data.trafficMonthKey
import com.xthlove.flymemusic.data.updateAutoCheck
import com.xthlove.flymemusic.data.updateDismissedVersion
import com.xthlove.flymemusic.data.updateLastCheckAt
import com.xthlove.flymemusic.data.updateManifestUrl
import com.xthlove.flymemusic.data.updateMirror
import com.xthlove.flymemusic.data.updateSkippedVersion
import com.xthlove.flymemusic.data.updateSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 手动检查更新触发总线：设置/关于页点「检查更新」发一次，UpdateHost 统一处理弹窗。 */
object UpdateBus {
    val requests = MutableStateFlow(0)
    fun request() { requests.value += 1 }
}

/**
 * 自更新宿主：启动自动检查（开关开且距上次 >24h，静默、只在有新版时弹窗）
 * + 手动检查（无新版/失败也给人话提示）+ 下载进度 + 校验后拉起安装。
 *
 * 下载体验：进度显示百分比 + 速度；下载中可关弹窗转后台（toast 带
 * 「查看进度」入口，设置/关于页点「检查更新」也能重开），也可取消
 * （已下部分保留、重试断点续传）。后台下完不擅自拉安装器，toast
 * 提示点「安装」回弹窗走原校验/权限门流程。
 * 「稍后再说 / 跳过此版本」都记下版本号：自动检查不再弹同一版，
 * 更高版本照常弹；手动检查不受影响。
 */
@Composable
fun UpdateHost(vm: AppViewModel, startupReady: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<UpdateInfo?>(null) }
    var dialogVisible by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf(0f) }
    var progressText by remember { mutableStateOf("") }
    var downloaded by remember { mutableStateOf<File?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    // PackageInstaller 会话已提交、等系统确认/回执中
    var installing by remember { mutableStateOf(false) }
    // 上次会话安装失败且值得回落旧 Intent 安装器重试
    var canFallbackInstall by remember { mutableStateOf(false) }

    suspend fun doCheck(manual: Boolean) {
        // 手动检查绕过节流缓存 TTL（仍走 ETag 条件请求）；自动检查吃缓存
        when (val result = AppUpdate.check(context, vm.store, forceRefresh = manual)) {
            is UpdateCheck.Available -> {
                // 下载进行中不换 info，防后台下载与新弹窗状态串台
                if (downloading) return
                if (!manual &&
                    vm.store.isUpdateVersionSuppressed(result.info.version)
                ) {
                    // 同一版已稍后/跳过：自动检查不弹（手动检查仍展示）
                    return
                }
                info = result.info; downloaded = null; errorText = null
                installing = false; canFallbackInstall = false
                progress = 0f; progressText = ""
                dialogVisible = true
            }
            is UpdateCheck.UpToDate ->
                if (manual) vm.toast("已是最新版本（${result.current}）")
            is UpdateCheck.Failed ->
                if (manual) vm.toast(result.message)
        }
    }

    /** 稍后再说：记版本、关弹窗；info/已下文件保留，手动检查可重开。 */
    fun dismissLater(current: UpdateInfo) {
        vm.store.updateDismissedVersion = current.version
        dialogVisible = false
    }

    /** 下载中关弹窗：转后台继续下，toast 给回入口。 */
    fun closeToBackground(current: UpdateInfo) {
        dialogVisible = false
        vm.toastWithAction(
            "正在后台下载新版本 ${current.version}…", "查看进度",
        ) { dialogVisible = true }
    }

    /**
     * 校验已通过的包走 PackageInstaller 会话安装（未知来源权限门
     * 流程不变）。会话提交后等系统确认框与回执（[UpdateInstaller.results]）；
     * 提交前被拒（校验/权限/空间/ROM）按分类人话提示，
     * 值得回落的给「用系统安装器重试」入口。
     */
    fun installDownloaded(file: File) {
        if (installing) return
        scope.launch {
            val can = AppUpdate.canInstall(context)
            if (vm.confirmSystemFirstUse(SystemGates.INSTALL_UNKNOWN, can)) {
                if (!can) {
                    vm.toast("请先允许 Flyme Music 安装应用，回来再点安装")
                    AppUpdate.openInstallPermission(context)
                } else {
                    installing = true
                    errorText = null
                    canFallbackInstall = false
                    val current = info
                    val started = withContext(Dispatchers.IO) {
                        UpdateInstaller.install(
                            context, file,
                            expectedVersion = current?.version.orEmpty(),
                            expectedSha256 = current?.sha256.orEmpty(),
                        )
                    }
                    when (started) {
                        is UpdateInstaller.StartResult.Started -> {
                            progressText = "已提交系统安装，请在系统弹窗里确认…"
                            dialogVisible = true
                        }
                        is UpdateInstaller.StartResult.Rejected -> {
                            installing = false
                            val r = started.result
                            errorText = r.message
                            canFallbackInstall = r.canFallbackIntent
                            if (r.kind ==
                                UpdateInstaller.FailureKind.INVALID_APK
                            ) {
                                // 校验不过的包不留着反复点安装
                                downloaded = null
                            }
                            if (r.kind ==
                                UpdateInstaller.FailureKind.PERMISSION_UNKNOWN_SOURCE
                            ) {
                                AppUpdate.openInstallPermission(context)
                            }
                            dialogVisible = true
                        }
                    }
                }
            } else vm.toast(systemGateDeclinedText(SystemGates.INSTALL_UNKNOWN))
        }
    }

    /** 回落旧 Intent 安装器（会话被 ROM 拦/超时时的人工重试）。 */
    fun fallbackInstall(file: File) {
        scope.launch {
            val can = AppUpdate.canInstall(context)
            if (!can) {
                vm.toast("请先允许 Flyme Music 安装应用，回来再点安装")
                AppUpdate.openInstallPermission(context)
            } else if (!UpdateInstaller.fallbackIntentInstall(context, file)) {
                errorText = "安装包校验不通过，已停止安装，请重新下载"
                downloaded = null
                canFallbackInstall = false
                dialogVisible = true
            } else {
                errorText = null
                canFallbackInstall = false
                progressText = "已拉起系统安装器，请按系统提示完成安装"
            }
        }
    }

    // 会话安装回执：成功多半进程已被系统重启（这里只作兜底提示），
    // 失败按分类人话回弹窗，并按 canFallbackIntent 给回落入口
    LaunchedEffect(Unit) {
        UpdateInstaller.results.collect { r ->
            installing = false
            if (r.success) {
                vm.toast("新版本已安装完成")
                dialogVisible = false
            } else {
                errorText = r.message
                canFallbackInstall = r.canFallbackIntent
                if (r.kind == UpdateInstaller.FailureKind.INVALID_APK) {
                    downloaded = null
                }
                if (info != null) {
                    dialogVisible = true
                } else {
                    vm.toast(r.message)
                }
            }
        }
    }

    // 进程在安装途中被杀时回执落了盘：下次打开补报一次失败原因
    LaunchedEffect(Unit) {
        UpdateInstaller.consumePersistedResult(context)?.let { r ->
            vm.toast("上次更新安装没完成：${r.message}")
        }
    }

    // 看门狗：会话提交后 3 分钟没回执（ROM 吞回执/确认框被关），
    // 放弃会话并给回落入口，不让弹窗永远停在「等待确认」
    LaunchedEffect(installing) {
        if (installing) {
            delay(3L * 60 * 1000)
            if (installing) {
                UpdateInstaller.abandonActive(context)
                installing = false
                errorText = "等系统安装确认超时了（可能被系统拦截）。" +
                    "可以改用系统安装器再试一次"
                canFallbackInstall = downloaded != null
                dialogVisible = true
            }
        }
    }

    fun startDownload(current: UpdateInfo) {
        downloading = true; errorText = null; progress = 0f
        canFallbackInstall = false
        progressText = "正在连接…"
        // 速度估算（IO 线程回调里更新）：瞬时速度做指数平滑，
        // 换通道/续传导致 done 回退时重置基线；UI 文案 200ms 节流
        var lastDone = -1L
        var lastAt = 0L
        var speedBytesPerSec = 0.0
        var lastUiAt = 0L
        downloadJob = scope.launch {
            try {
                val file = AppUpdate.download(context, vm.store, current) { done, total ->
                    val now = System.currentTimeMillis()
                    if (lastDone < 0 || done < lastDone) {
                        lastDone = done; lastAt = now
                    } else if (now > lastAt) {
                        val instant = (done - lastDone) * 1000.0 / (now - lastAt)
                        speedBytesPerSec = if (speedBytesPerSec <= 0) instant
                            else speedBytesPerSec * 0.7 + instant * 0.3
                        lastDone = done; lastAt = now
                    }
                    if (now - lastUiAt >= 200 || (total > 0 && done >= total)) {
                        lastUiAt = now
                        progress = if (total > 0)
                            (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                        val percent = if (total > 0)
                            "${(done * 100 / total).coerceIn(0, 100)}% · " else ""
                        val speed = if (speedBytesPerSec > 0)
                            " · ${formatBytes(speedBytesPerSec.toLong())}/s" else ""
                        progressText = percent + if (total > 0)
                            "已下载 ${formatBytes(done)} / ${formatBytes(total)}"
                        else "已下载 ${formatBytes(done)}"
                        progressText += speed
                    }
                }
                val problem = AppUpdate.verifyApk(context, file, current.version)
                if (problem != null) {
                    file.delete()
                    errorText = problem
                    if (!dialogVisible) {
                        vm.toastWithAction("更新包校验不通过", "查看") {
                            dialogVisible = true
                        }
                    }
                } else {
                    downloaded = file
                    progress = 1f
                    progressText = "下载完成（100%），校验通过"
                    if (dialogVisible) {
                        installDownloaded(file)
                    } else {
                        // 后台下完不擅自弹安装器，点 toast 回弹窗再装
                        vm.toastWithAction(
                            "新版本 ${current.version} 已下载并校验通过", "安装",
                        ) { dialogVisible = true }
                    }
                }
            } catch (e: CancellationException) {
                errorText = "已取消下载。已下载部分保留，点重试可断点续传。"
                progressText = ""
                if (!dialogVisible) vm.toast("已取消更新下载")
            } catch (e: Exception) {
                errorText = "下载失败：${e.message ?: "网络异常"}。" +
                    "已下载部分保留，点重试可断点续传；" +
                    "也可以在设置里换镜像加速地址。"
                if (!dialogVisible) {
                    vm.toastWithAction("更新下载失败", "查看") {
                        dialogVisible = true
                    }
                }
            }
            downloading = false
            downloadJob = null
        }
    }

    // 启动自动检查：等开屏结束（startupReady）再跑，不挡开屏动画
    LaunchedEffect(startupReady) {
        if (!startupReady) return@LaunchedEffect
        if (vm.store.updateAutoCheck &&
            System.currentTimeMillis() - vm.store.updateLastCheckAt > 24L * 3600 * 1000
        ) {
            doCheck(manual = false)
        }
    }

    val requestCount by UpdateBus.requests.collectAsState()
    LaunchedEffect(requestCount) {
        if (requestCount > 0) {
            // 后台下载中/已下完：手动检查直接重开弹窗看进度/安装，
            // 不重新联网检查（也免得把已下状态冲掉）
            if (info != null && (downloading || downloaded != null || installing)) {
                dialogVisible = true
            } else {
                vm.toast("正在检查更新…")
                doCheck(manual = true)
            }
        }
    }

    val current = info ?: return
    if (!dialogVisible) return
    AlertDialog(
        onDismissRequest = {
            // 下载中点外部/返回 = 转后台；安装等待中只关弹窗不取消会话；
            // 否则等同「稍后再说」
            when {
                downloading -> closeToBackground(current)
                installing -> dialogVisible = false
                else -> dismissLater(current)
            }
        },
        title = { Text("发现新版本 ${current.version}") },
        text = {
            Column {
                Text(
                    "当前版本 ${AppUpdate.currentVersion(context)}" +
                        if (current.apkSize > 0) " · 安装包 ${formatBytes(current.apkSize)}" else "" +
                        when (current.channel) {
                            "site" -> " · 官网通道"
                            "github" -> " · GitHub 通道"
                            "site+github" -> " · 官网+GitHub 双通道"
                            else -> ""
                        },
                    style = FlymeType.caption,
                )
                Spacer(Modifier.height(10.dp))
                Column(
                    Modifier.heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    // 说明是 Markdown 原文，轻量渲染（标题/列表/粗体/链接/代码）
                    ReleaseNotesMarkdown(current.notes)
                }
                if (downloading || downloaded != null || installing) {
                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(progressText, style = FlymeType.caption)
                }
                errorText?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = FlymeType.caption)
                }
                if (canFallbackInstall && downloaded != null && !installing) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = { fallbackInstall(downloaded!!) }) {
                        Text("用系统安装器重试")
                    }
                }
                if (!downloading && !installing && downloaded == null) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = {
                        vm.store.updateSkippedVersion = current.version
                        dialogVisible = false
                        info = null
                        vm.toast("已跳过 ${current.version}，有更新版本时再提醒")
                    }) { Text("跳过此版本") }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !installing,
                onClick = {
                    val ready = downloaded
                    when {
                        downloading -> closeToBackground(current)
                        ready != null -> installDownloaded(ready)
                        else -> startDownload(current)
                    }
                },
            ) {
                Text(
                    when {
                        installing -> "等待系统确认…"
                        downloading -> "后台下载"
                        downloaded != null -> "安装"
                        errorText != null -> "重试下载"
                        else -> "下载并安装"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    when {
                        downloading -> downloadJob?.cancel()
                        // 安装等待中关弹窗不取消会话，回执回来再提示
                        installing -> dialogVisible = false
                        else -> dismissLater(current)
                    }
                },
            ) {
                Text(
                    when {
                        downloading -> "取消下载"
                        installing -> "先关掉"
                        else -> "稍后再说"
                    },
                )
            }
        },
    )
}

/** 设置页「更新与流量」区：自更新开关/更新源/镜像、流量统计、省流模式。 */
@Composable
fun UpdateSettingsSection(vm: AppViewModel) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    var autoCheck by remember(settingsVer) { mutableStateOf(vm.store.updateAutoCheck) }
    var saver by remember(settingsVer) { mutableStateOf(vm.store.dataSaver) }
    var showSourceEdit by remember { mutableStateOf(false) }
    var showMirrorEdit by remember { mutableStateOf(false) }
    var showManifestEdit by remember { mutableStateOf(false) }

    val trafficText = remember(settingsVer) {
        val cal = java.util.Calendar.getInstance()
        val monthKey = "%04d-%02d".format(
            cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1,
        )
        val bytes = if (vm.store.trafficMonthKey == monthKey)
            vm.store.trafficMonthBytes else 0L
        "本月播放流量约 ${formatBytes(bytes)}（按码率×时长估算，本地与已下载不计）"
    }

    SectionTitle("更新与流量")
    FlymeCard(Modifier.fillMaxWidth()) {
        EntryRow(
            Icons.Outlined.SystemUpdate, "检查更新",
            "当前版本 ${AppUpdate.currentVersion(LocalContext.current)} · GitHub + 官网双通道",
        ) { UpdateBus.request() }
        SettingSwitch(
            "自动检查更新",
            "启动时静默检查（每天最多一次），有新版才弹窗",
            autoCheck,
        ) { autoCheck = it; vm.store.updateAutoCheck = it }
        EntryRow(
            Icons.Outlined.Link, "更新源",
            vm.store.updateSource.ifBlank { "未设置" },
        ) { showSourceEdit = true }
        EntryRow(
            Icons.Outlined.Link, "官网版本清单",
            vm.store.updateManifestUrl.ifBlank { "未启用（仅 GitHub 通道）" },
        ) { showManifestEdit = true }
        EntryRow(
            Icons.Outlined.Link, "镜像加速地址",
            vm.store.updateMirror.ifBlank { "未启用（直连 GitHub 下载）" },
        ) { showMirrorEdit = true }
        EntryRow(Icons.Outlined.DataUsage, "流量统计", trafficText) { }
        SettingSwitch(
            "省流模式",
            "播放音质压到 128k，下载强制仅 WiFi；关掉恢复你设置的音质",
            saver,
        ) {
            saver = it; vm.store.dataSaver = it
            DownloadManager.dataSaver = it
            vm.toast(if (it) "省流模式已开" else "省流模式已关")
        }
        EntryRow(
            Icons.Outlined.CloudUpload, "备份与恢复",
            "导出分享到网盘/邮箱，换机导入恢复",
        ) { vm.navigate(Screen.Storage) }
    }

    if (showSourceEdit) {
        TextInputDialog(
            "更新源", "GitHub 仓库 owner/repo 或完整地址",
            vm.store.updateSource,
            onDismiss = { showSourceEdit = false },
        ) { v ->
            if (v.isNotBlank()) vm.store.updateSource = v.trim()
            showSourceEdit = false
        }
    }
    if (showManifestEdit) {
        TextInputDialog(
            "官网版本清单", "version.json 地址，留空停用官网通道",
            vm.store.updateManifestUrl,
            onDismiss = { showManifestEdit = false },
        ) { v ->
            vm.store.updateManifestUrl = v.trim()
            showManifestEdit = false
        }
    }
    if (showMirrorEdit) {
        TextInputDialog(
            "镜像加速地址", "前缀地址，留空直连",
            vm.store.updateMirror,
            onDismiss = { showMirrorEdit = false },
        ) { v ->
            vm.store.updateMirror = v.trim()
            showMirrorEdit = false
        }
    }
}

// ---------- 更新说明轻量 Markdown 渲染（自写，不引新依赖） ----------
//
// 支持：标题 #~######、无序/有序/任务列表、引用、代码围栏、
// 分割线、表格行（压成一行）、段落；行内 **粗体**/__粗体__、
// *斜体*、~~删除线~~、`行内代码`、[文字](链接)、![图](url)
// （图片只显示 alt 文字，不加载远程图）、裸 https 链接。
// 链接安全：只认 https 且带主机名的链接可点，点击时再验一次；
// javascript:/file:/intent: 等一律只显示文字，绝不拉起。

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Bullet(val indent: Int, val marker: String, val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Code(val text: String) : MdBlock
    data object Rule : MdBlock
}

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val blocks = mutableListOf<MdBlock>()
    val paragraph = mutableListOf<String>()
    fun flushParagraph() {
        if (paragraph.isNotEmpty()) {
            blocks.add(MdBlock.Paragraph(paragraph.joinToString("\n")))
            paragraph.clear()
        }
    }
    var inFence = false
    val fence = mutableListOf<String>()
    for (rawLine in raw.replace("\r\n", "\n").replace('\r', '\n').lines()) {
        val line = rawLine.trimEnd()
        val trimmed = line.trim()
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            if (inFence) {
                flushParagraph()
                blocks.add(MdBlock.Code(fence.joinToString("\n")))
                fence.clear()
            }
            inFence = !inFence
            continue
        }
        if (inFence) {
            fence.add(line)
            continue
        }
        if (trimmed.isBlank()) {
            flushParagraph()
            continue
        }
        // 分割线 / 表格分隔行
        if (trimmed.matches(Regex("""([-*_])(\s*\1){2,}"""))) {
            flushParagraph()
            blocks.add(MdBlock.Rule)
            continue
        }
        if (trimmed.all { it in "|-: " } && '-' in trimmed && '|' in trimmed) {
            continue
        }
        // 表格行压成一行文字
        if (trimmed.startsWith("|") && trimmed.endsWith("|") &&
            trimmed.count { it == '|' } >= 2
        ) {
            paragraph.add(
                trimmed.trim('|').split('|')
                    .map { it.trim() }.filter { it.isNotEmpty() }
                    .joinToString(" · "),
            )
            continue
        }
        val heading = Regex("""^(#{1,6})\s+(.*)$""").find(trimmed)
        if (heading != null) {
            flushParagraph()
            blocks.add(
                MdBlock.Heading(
                    heading.groupValues[1].length,
                    heading.groupValues[2].trim().trimEnd('#').trim(),
                ),
            )
            continue
        }
        val quote = Regex("""^>\s?(.*)$""").find(trimmed)
        if (quote != null) {
            flushParagraph()
            blocks.add(MdBlock.Quote(quote.groupValues[1]))
            continue
        }
        val indent = (line.length - line.trimStart().length) / 2
        val task = Regex("""^[-*+]\s+\[([ xX])]\s+(.*)$""").find(trimmed)
        val bullet = Regex("""^[-*+]\s+(.*)$""").find(trimmed)
        val ordered = Regex("""^(\d{1,3})[.)]\s+(.*)$""").find(trimmed)
        when {
            task != null -> {
                flushParagraph()
                val done = task.groupValues[1].lowercase() == "x"
                blocks.add(
                    MdBlock.Bullet(indent, if (done) "✓" else "○", task.groupValues[2]),
                )
            }
            bullet != null -> {
                flushParagraph()
                blocks.add(MdBlock.Bullet(indent, "·", bullet.groupValues[1]))
            }
            ordered != null -> {
                flushParagraph()
                blocks.add(
                    MdBlock.Bullet(indent, "${ordered.groupValues[1]}.", ordered.groupValues[2]),
                )
            }
            else -> paragraph.add(trimmed)
        }
        if (blocks.size >= 200) break
    }
    if (inFence && fence.isNotEmpty()) {
        blocks.add(MdBlock.Code(fence.joinToString("\n")))
    }
    flushParagraph()
    return blocks
}

/** 只放行 https + 有主机名的链接（点击时与渲染时各验一次）。 */
private fun safeMarkdownUrl(url: String): String? {
    val u = url.trim()
    if (!u.startsWith("https://", ignoreCase = true)) return null
    val host = try {
        Uri.parse(u).host.orEmpty()
    } catch (_: Exception) {
        ""
    }
    if (host.isBlank() || ('.' !in host && host != "localhost")) return null
    if (u.any { it.isWhitespace() || it == '"' || it == '\'' || it == '<' }) {
        return null
    }
    return u
}

private const val MD_URL_TAG = "md-url"

/** 行内 Markdown → AnnotatedString（粗体/斜体/删除线/代码/链接）。 */
private fun markdownInline(
    text: String,
    linkColor: androidx.compose.ui.graphics.Color,
    codeBackground: androidx.compose.ui.graphics.Color,
): AnnotatedString {
    // 顺序即优先级：代码最先（内部不再解析），图片先于链接
    val patterns = listOf(
        Regex("""`([^`]+)`""") to "code",
        Regex("""!\[([^\]]*)]\(([^)\s]+)\)""") to "image",
        Regex("""\[([^\]]+)]\(([^)\s]+)\)""") to "link",
        Regex("""\*\*([^*]+)\*\*""") to "bold",
        Regex("""__([^_]+)__""") to "bold",
        Regex("""~~([^~]+)~~""") to "strike",
        Regex("""\*([^*\s][^*]*)\*""") to "italic",
        Regex("""(?<![A-Za-z0-9_])_([^_\s][^_]*)_(?![A-Za-z0-9_])""") to "italic",
        Regex("""https://[^\s<>()\[\]]+""") to "autolink",
    )
    return buildAnnotatedString {
        var rest = text
        while (rest.isNotEmpty()) {
            var best: MatchResult? = null
            var bestKind = ""
            for ((regex, kind) in patterns) {
                val m = regex.find(rest) ?: continue
                if (best == null || m.range.first < best.range.first) {
                    best = m; bestKind = kind
                }
            }
            if (best == null) {
                append(rest)
                break
            }
            if (best.range.first > 0) append(rest.substring(0, best.range.first))
            val inner = best.groupValues.getOrElse(1) { "" }
            when (bestKind) {
                "code" -> withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBackground,
                    ),
                ) { append(inner) }
                "image" -> append(inner.ifBlank { "（图片）" })
                "link", "autolink" -> {
                    val url = if (bestKind == "link") {
                        best.groupValues.getOrElse(2) { "" }
                    } else {
                        best.value.trimEnd('.', ',', '。', '，', ';', '；')
                    }
                    val label = if (bestKind == "link") inner else url
                    val safe = safeMarkdownUrl(url)
                    if (safe != null) {
                        pushStringAnnotation(MD_URL_TAG, safe)
                        withStyle(
                            SpanStyle(
                                color = linkColor,
                                textDecoration = TextDecoration.Underline,
                            ),
                        ) { append(label) }
                        pop()
                    } else {
                        append(label)
                    }
                    if (bestKind == "autolink" && url.length < best.value.length) {
                        append(best.value.substring(url.length))
                    }
                }
                "bold" -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    append(markdownInline(inner, linkColor, codeBackground))
                }
                "strike" -> withStyle(
                    SpanStyle(textDecoration = TextDecoration.LineThrough),
                ) { append(markdownInline(inner, linkColor, codeBackground)) }
                "italic" -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(markdownInline(inner, linkColor, codeBackground))
                }
                else -> append(best.value)
            }
            rest = rest.substring(best.range.last + 1)
        }
    }
}

/** 可点链接的文本（点击偏移查 URL 注解，验过才拉浏览器）。 */
@Suppress("DEPRECATION") // ClickableText 在当前 Compose 仍可用，避开新 LinkAnnotation 兼容面
@Composable
private fun MarkdownText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val c = LocalFlyme.current
    val annotated = remember(text, c.emerald, c.inset) {
        markdownInline(text, c.emerald, c.inset)
    }
    ClickableText(
        text = annotated,
        style = style.copy(color = c.ink2),
        modifier = modifier,
        onClick = { offset ->
            annotated.getStringAnnotations(MD_URL_TAG, offset, offset)
                .firstOrNull()?.item
                ?.let { safeMarkdownUrl(it) }
                ?.let { url ->
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    } catch (_: Exception) {
                        // 没浏览器/被拦：静默，不让说明链接弄崩弹窗
                    }
                }
        },
    )
}

/** 更新说明 Markdown 渲染入口（弹窗内滚动区调用）。 */
@Composable
fun ReleaseNotesMarkdown(raw: String) {
    val c = LocalFlyme.current
    val blocks = remember(raw) { parseMarkdownBlocks(raw) }
    if (blocks.isEmpty()) {
        Text(
            cleanReleaseNotes(raw).ifBlank { "（发布说明为空）" },
            style = FlymeType.caption,
            color = c.ink2,
        )
        return
    }
    Column {
        blocks.forEachIndexed { index, block ->
            if (index > 0) {
                Spacer(
                    Modifier.height(
                        if (block is MdBlock.Heading) 12.dp else 6.dp,
                    ),
                )
            }
            when (block) {
                is MdBlock.Heading -> MarkdownText(
                    block.text,
                    style = when (block.level) {
                        1 -> FlymeType.cardTitle
                        2 -> FlymeType.bodyLarge
                        else -> FlymeType.body
                    }.copy(fontWeight = FontWeight.Bold),
                )
                is MdBlock.Paragraph -> MarkdownText(
                    block.text,
                    style = FlymeType.caption.copy(lineHeight = 19.sp),
                )
                is MdBlock.Bullet -> Row(
                    Modifier.padding(start = (block.indent.coerceAtMost(3) * 14).dp),
                ) {
                    Text(
                        block.marker,
                        style = FlymeType.caption.copy(fontWeight = FontWeight.Bold),
                        color = c.emerald,
                        modifier = Modifier.width(20.dp),
                    )
                    MarkdownText(
                        block.text,
                        style = FlymeType.caption.copy(lineHeight = 19.sp),
                        modifier = Modifier.weight(1f),
                    )
                }
                is MdBlock.Quote -> Row {
                    Spacer(
                        Modifier.width(3.dp).height(18.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(c.emerald),
                    )
                    Spacer(Modifier.width(8.dp))
                    MarkdownText(
                        block.text,
                        style = FlymeType.caption.copy(
                            lineHeight = 19.sp,
                            fontStyle = FontStyle.Italic,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
                is MdBlock.Code -> Text(
                    block.text,
                    style = FlymeType.caption.copy(
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 18.sp,
                    ),
                    color = c.ink2,
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.inset)
                        .padding(10.dp),
                )
                MdBlock.Rule -> Spacer(
                    Modifier.fillMaxWidth().height(1.dp).background(c.hairline),
                )
            }
        }
    }
}
