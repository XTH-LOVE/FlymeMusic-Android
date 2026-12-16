package com.xthlove.flymemusic.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.AppUpdate
import com.xthlove.flymemusic.data.DownloadManager
import com.xthlove.flymemusic.data.UpdateCheck
import com.xthlove.flymemusic.data.UpdateInfo
import com.xthlove.flymemusic.data.backupRemind
import com.xthlove.flymemusic.data.dataSaver
import com.xthlove.flymemusic.data.formatBytes
import com.xthlove.flymemusic.data.lastBackupAt
import com.xthlove.flymemusic.data.trafficMonthBytes
import com.xthlove.flymemusic.data.trafficMonthKey
import com.xthlove.flymemusic.data.updateAutoCheck
import com.xthlove.flymemusic.data.updateLastCheckAt
import com.xthlove.flymemusic.data.updateManifestUrl
import com.xthlove.flymemusic.data.updateMirror
import com.xthlove.flymemusic.data.updateSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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
 * 另带备份提醒：超 30 天没备份启动时 toast 一次。
 */
@Composable
fun UpdateHost(vm: AppViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<UpdateInfo?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var progressText by remember { mutableStateOf("") }
    var downloaded by remember { mutableStateOf<File?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    suspend fun doCheck(manual: Boolean) {
        when (val result = AppUpdate.check(context, vm.store)) {
            is UpdateCheck.Available -> {
                info = result.info; downloaded = null; errorText = null
            }
            is UpdateCheck.UpToDate ->
                if (manual) vm.toast("已是最新版本（${result.current}）")
            is UpdateCheck.Failed ->
                if (manual) vm.toast(result.message)
        }
    }

    // 启动自动检查 + 备份提醒
    LaunchedEffect(Unit) {
        if (vm.store.backupRemind) {
            val last = vm.store.lastBackupAt
            val overdue = last == 0L ||
                System.currentTimeMillis() - last > 30L * 24 * 3600 * 1000
            if (overdue && vm.store.favorites.value.isNotEmpty()) {
                vm.toast("好久没备份了，去「设置 → 存储管理」导出一份吧")
            }
        }
        if (vm.store.updateAutoCheck &&
            System.currentTimeMillis() - vm.store.updateLastCheckAt > 24L * 3600 * 1000
        ) {
            doCheck(manual = false)
        }
    }

    val requestCount by UpdateBus.requests.collectAsState()
    LaunchedEffect(requestCount) {
        if (requestCount > 0) {
            vm.toast("正在检查更新…")
            doCheck(manual = true)
        }
    }

    val current = info ?: return
    AlertDialog(
        onDismissRequest = { if (!downloading) info = null },
        title = { Text("发现新版本 ${current.version}") },
        text = {
            Column {
                Text(
                    "当前版本 ${AppUpdate.currentVersion(context)}" +
                        if (current.apkSize > 0) " · 安装包 ${formatBytes(current.apkSize)}" else "",
                    fontSize = 13.sp, lineHeight = 18.sp,
                )
                Spacer(Modifier.height(10.dp))
                Column(
                    Modifier.heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(current.notes, fontSize = 14.sp, lineHeight = 20.sp)
                }
                if (downloading) {
                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(progressText, fontSize = 13.sp, lineHeight = 18.sp)
                }
                errorText?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, fontSize = 13.sp, lineHeight = 18.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !downloading,
                onClick = {
                    val ready = downloaded
                    if (ready != null) {
                        scope.launch {
                            val can = AppUpdate.canInstall(context)
                            if (vm.confirmSystemFirstUse(
                                    SystemGates.INSTALL_UNKNOWN, can)
                            ) {
                                if (!can) {
                                    vm.toast("请先允许 Flyme Music 安装应用，回来再点安装")
                                    AppUpdate.openInstallPermission(context)
                                } else {
                                    AppUpdate.install(context, ready)
                                }
                            } else vm.toast(
                                systemGateDeclinedText(SystemGates.INSTALL_UNKNOWN))
                        }
                        return@TextButton
                    }
                    downloading = true; errorText = null; progress = 0f
                    progressText = "正在下载…"
                    scope.launch {
                        try {
                            val file = AppUpdate.download(context, vm.store, current) { done, total ->
                                progress = if (total > 0)
                                    (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                                progressText = if (total > 0)
                                    "已下载 ${formatBytes(done)} / ${formatBytes(total)}"
                                else "已下载 ${formatBytes(done)}"
                            }
                            val problem = AppUpdate.verifyApk(context, file)
                            if (problem != null) {
                                file.delete()
                                errorText = problem
                            } else {
                                downloaded = file
                                progressText = "下载完成，校验通过"
                                val can = AppUpdate.canInstall(context)
                                if (vm.confirmSystemFirstUse(
                                        SystemGates.INSTALL_UNKNOWN, can)
                                ) {
                                    if (!can) {
                                        vm.toast("请先允许 Flyme Music 安装应用，回来再点安装")
                                        AppUpdate.openInstallPermission(context)
                                    } else {
                                        AppUpdate.install(context, file)
                                    }
                                } else vm.toast(
                                    systemGateDeclinedText(
                                        SystemGates.INSTALL_UNKNOWN))
                            }
                        } catch (e: Exception) {
                            errorText = "下载失败：${e.message ?: "网络异常"}。" +
                                "已下载部分保留，点重试可断点续传；" +
                                "也可以在设置里换镜像加速地址。"
                        }
                        downloading = false
                    }
                },
            ) {
                Text(
                    when {
                        downloading -> "下载中…"
                        downloaded != null -> "安装"
                        errorText != null -> "重试下载"
                        else -> "下载并安装"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(
                enabled = !downloading,
                onClick = { info = null },
            ) { Text("稍后再说") }
        },
    )
}

/** 设置页「更新与流量」区：自更新开关/更新源/镜像、流量统计、省流模式、备份提醒。 */
@Composable
fun UpdateSettingsSection(vm: AppViewModel) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    var autoCheck by remember(settingsVer) { mutableStateOf(vm.store.updateAutoCheck) }
    var saver by remember(settingsVer) { mutableStateOf(vm.store.dataSaver) }
    var remind by remember(settingsVer) { mutableStateOf(vm.store.backupRemind) }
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
    val lastBackupText = remember(settingsVer) {
        val last = vm.store.lastBackupAt
        if (last == 0L) "还没有备份过"
        else "上次备份 " + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(last))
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
        SettingSwitch(
            "备份自动提醒",
            "$lastBackupText；超过 30 天没备份，启动时提醒一次",
            remind,
        ) { remind = it; vm.store.backupRemind = it }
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
