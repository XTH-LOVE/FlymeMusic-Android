package com.xthlove.flymemusic.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.xthlove.flymemusic.data.AutomationRunner
import com.xthlove.flymemusic.data.AutomationScheduler
import com.xthlove.flymemusic.data.AutomationStore
import com.xthlove.flymemusic.data.AutomationTask
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 自动化任务：起床电台 / 睡眠定时暂停 / 下载清理 / 新歌检查。
 * 每项独立开关（开启时逐项确认授权）、独立时间、执行历史。
 * 调度走 AlarmManager（工程无 WorkManager 依赖）：有精确闹钟
 * 权限准时触发，没有则系统可能延迟，页面如实标注并给设置入口。
 */
data object AutomationHome : Screen

private fun taskIcon(task: AutomationTask): ImageVector = when (task) {
    AutomationTask.WAKE_RADIO -> Icons.Outlined.WbSunny
    AutomationTask.SLEEP_PAUSE -> Icons.Outlined.Bedtime
    AutomationTask.DOWNLOAD_CLEANUP -> Icons.Outlined.CleaningServices
    AutomationTask.NEW_SONG_CHECK -> Icons.Outlined.NotificationsActive
}

private fun taskEnableExplain(task: AutomationTask): String = when (task) {
    AutomationTask.WAKE_RADIO ->
        "每天到设定时间，自动播放你选的来源（收藏/最近/上次队列，随机顺序），" +
            "并发一条通知。手机静音/勿扰时声音听系统安排；" +
            "厂商省电策略可能延迟或拦下后台播放，执行历史里能看到结果。"
    AutomationTask.SLEEP_PAUSE ->
        "每天到设定时间，如果正在播放就暂停；没在播什么都不做。" +
            "这是每天重复的定时暂停，和播放页一次性的「定时关闭」互不影响。"
    AutomationTask.DOWNLOAD_CLEANUP ->
        "每天到设定时间，清理下载目录里的残留文件（删歌留下的封面/歌词/" +
            "未完成片段等）。不会删除已下载的歌曲；" +
            "选「残留+播放缓存」还会清空播放缓存（下次播要重新加载）。"
    AutomationTask.NEW_SONG_CHECK ->
        "每天到设定时间，检查关注歌手的新歌/新专辑（网易云官方数据），" +
            "有更新发通知。没关注歌手时只记历史、不发请求。"
}

private fun nextTriggerText(hour: Int, minute: Int): String {
    val at = AutomationScheduler.nextTriggerMs(hour, minute)
    val cal = Calendar.getInstance().apply { timeInMillis = at }
    val today = Calendar.getInstance()
    val day = when {
        cal.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR) &&
            cal.get(Calendar.YEAR) == today.get(Calendar.YEAR) -> "今天"
        else -> "明天"
    }
    return "下次 $day %02d:%02d".format(hour, minute)
}

@Composable
fun AutomationPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    var resumeTick by remember { mutableIntStateOf(0) }
    var confirmEnable by remember { mutableStateOf<AutomationTask?>(null) }
    var timeTarget by remember { mutableStateOf<AutomationTask?>(null) }
    var runningTask by remember { mutableStateOf<AutomationTask?>(null) }
    var confirmClearHistory by remember { mutableStateOf(false) }

    // 从系统设置回来（刚授精确闹钟/通知权限）时重排并刷新状态
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                AutomationScheduler.rescheduleAll(context)
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val canExact = remember(settingsVer, resumeTick) {
        AutomationScheduler.canExact(context)
    }
    val notifyGranted = remember(resumeTick) {
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
    }
    val history = remember(settingsVer) { AutomationStore.history(vm.store) }

    fun applyEnabled(task: AutomationTask, enabled: Boolean) {
        AutomationStore.setEnabled(vm.store, task, enabled)
        AutomationScheduler.reschedule(context, task)
        vm.toast(
            if (enabled) {
                val cfg = AutomationStore.config(vm.store, task)
                "已开启「${task.title}」，${nextTriggerText(cfg.hour, cfg.minute)}执行"
            } else {
                "已关闭「${task.title}」"
            },
        )
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "自动化任务")
            Text(
                "四项任务各自独立开关、独立时间，默认全关，开启时逐项确认。" +
                    "调度用系统闹钟：有精确闹钟权限准时执行，没有时系统可能" +
                    "延迟几分钟；开机后会自动恢复排程。执行结果都记在下方历史里。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            if (!canExact) {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Alarm, null, tint = c.warn)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "精确闹钟未授权", style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "现在任务可能被系统延迟几分钟到十几分钟（起床电台尤其明显）。" +
                                "去系统设置允许「闹钟和提醒」后回到本页，会自动按准时重排。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                        Spacer(Modifier.height(10.dp))
                        InkPillButton("去系统设置授权") {
                            runCatching {
                                val intent = Intent(
                                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                    Uri.parse("package:${context.packageName}"),
                                )
                                context.startActivity(intent)
                            }.onFailure {
                                vm.toast("打不开系统设置页，请到系统设置里搜「闹钟和提醒」")
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            if (!notifyGranted) {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "通知未授权", style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "起床电台/新歌检查的提醒发不出来（任务本身照常执行，" +
                                "结果记在历史里）。需要提醒就去系统设置打开通知。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                        Spacer(Modifier.height(10.dp))
                        InkPillButton("去打开通知") {
                            runCatching {
                                val intent = Intent(
                                    Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                                ).putExtra(
                                    Settings.EXTRA_APP_PACKAGE, context.packageName,
                                )
                                context.startActivity(intent)
                            }.onFailure {
                                vm.toast("打不开系统设置页，请到系统设置里搜「通知」")
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }

        items(AutomationTask.entries, key = { it.id }) { task ->
            val config = AutomationStore.config(vm.store, task)
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(48.dp)
                                .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                                .background(c.insetBrush()),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(taskIcon(task), null, tint = c.ink)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                task.title, style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                task.desc, style = FlymeType.caption, color = c.ink2,
                            )
                        }
                        FlymeSwitch(
                            checked = config.enabled,
                            onCheckedChange = { on ->
                                if (on) confirmEnable = task
                                else applyEnabled(task, false)
                            },
                            desc = task.title,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(c.inset)
                                .border(
                                    0.5.dp, c.hairline,
                                    RoundedCornerShape(FlymeTokens.radiusChip),
                                )
                                .flymeClickable("设置${task.title}时间") {
                                    timeTarget = task
                                }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                        ) {
                            Text(
                                "每天 ${config.timeText}",
                                style = FlymeType.body,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            if (config.enabled) {
                                nextTriggerText(config.hour, config.minute) +
                                    if (canExact) " · 准时" else " · 可能延迟"
                            } else {
                                "已关闭"
                            },
                            style = FlymeType.caption, color = c.ink3,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            enabled = runningTask == null,
                            onClick = {
                                runningTask = task
                                scope.launch {
                                    val entry = AutomationRunner.run(
                                        context, task, trigger = "manual",
                                    )
                                    runningTask = null
                                    vm.toast(
                                        if (entry.ok) entry.detail
                                        else "执行失败，看下方历史",
                                    )
                                }
                            },
                        ) {
                            Text(
                                if (runningTask == task) "执行中…" else "立即执行一次",
                            )
                        }
                    }
                    // 每项的专属选项
                    when (task) {
                        AutomationTask.WAKE_RADIO -> {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "播放来源", style = FlymeType.caption, color = c.ink3,
                            )
                            Spacer(Modifier.height(6.dp))
                            val source = AutomationStore.wakeSource(vm.store)
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AutomationChip(
                                    "我的收藏",
                                    source == AutomationStore.WAKE_SOURCE_FAVORITES,
                                ) {
                                    AutomationStore.setWakeSource(
                                        vm.store, AutomationStore.WAKE_SOURCE_FAVORITES,
                                    )
                                }
                                AutomationChip(
                                    "最近播放",
                                    source == AutomationStore.WAKE_SOURCE_RECENTS,
                                ) {
                                    AutomationStore.setWakeSource(
                                        vm.store, AutomationStore.WAKE_SOURCE_RECENTS,
                                    )
                                }
                                AutomationChip(
                                    "上次队列",
                                    source == AutomationStore.WAKE_SOURCE_LAST_QUEUE,
                                ) {
                                    AutomationStore.setWakeSource(
                                        vm.store, AutomationStore.WAKE_SOURCE_LAST_QUEUE,
                                    )
                                }
                            }
                        }
                        AutomationTask.DOWNLOAD_CLEANUP -> {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "清理范围", style = FlymeType.caption, color = c.ink3,
                            )
                            Spacer(Modifier.height(6.dp))
                            val mode = AutomationStore.cleanupMode(vm.store)
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AutomationChip(
                                    "只清残留",
                                    mode == AutomationStore.CLEANUP_ORPHANS,
                                ) {
                                    AutomationStore.setCleanupMode(
                                        vm.store, AutomationStore.CLEANUP_ORPHANS,
                                    )
                                }
                                AutomationChip(
                                    "残留+播放缓存",
                                    mode == AutomationStore.CLEANUP_ORPHANS_CACHE,
                                ) {
                                    AutomationStore.setCleanupMode(
                                        vm.store, AutomationStore.CLEANUP_ORPHANS_CACHE,
                                    )
                                }
                            }
                        }
                        AutomationTask.NEW_SONG_CHECK -> {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "关注名单与歌手动态提醒页同一份；通知开关也跟随那一页的设置。",
                                style = FlymeType.caption, color = c.ink3,
                            )
                        }
                        AutomationTask.SLEEP_PAUSE -> {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "只暂停、不发通知，不吵你睡觉。",
                                style = FlymeType.caption, color = c.ink3,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        item {
            SectionTitle(
                "执行历史",
                action = if (history.isEmpty()) null else "清空",
                onAction = if (history.isEmpty()) null else {
                    { confirmClearHistory = true }
                },
            )
            if (history.isEmpty()) {
                Text(
                    "还没有执行记录。开启任务到点执行、或点「立即执行一次」，结果会记在这里。",
                    style = FlymeType.caption, color = c.ink3,
                )
            }
        }
        items(history.size, key = { idx ->
            val e = history[idx]; "${e.task.id}-${e.atMs}-$idx"
        }) { idx ->
            val entry = history[idx]
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            entry.task.title, style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            (if (entry.trigger == "manual") "手动" else "到点") +
                                " · " + SimpleDateFormat(
                                    "MM-dd HH:mm", Locale.getDefault(),
                                ).format(Date(entry.atMs)),
                            style = FlymeType.caption, color = c.ink3,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (entry.ok) "成功" else "失败",
                            style = FlymeType.caption,
                            fontWeight = FontWeight.Bold,
                            color = if (entry.ok) c.emerald else c.warn,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(entry.detail, style = FlymeType.caption, color = c.ink2)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    confirmEnable?.let { task ->
        AlertDialog(
            onDismissRequest = { confirmEnable = null },
            title = { Text("开启「${task.title}」？") },
            text = { Text(taskEnableExplain(task)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmEnable = null
                    applyEnabled(task, true)
                }) { Text("开启") }
            },
            dismissButton = {
                TextButton(onClick = { confirmEnable = null }) { Text("取消") }
            },
        )
    }

    timeTarget?.let { task ->
        val config = AutomationStore.config(vm.store, task)
        var hour by remember(task.id) { mutableIntStateOf(config.hour) }
        var minute by remember(task.id) { mutableIntStateOf(config.minute) }
        AlertDialog(
            onDismissRequest = { timeTarget = null },
            title = { Text("${task.title}时间") },
            text = {
                Column {
                    Text(
                        "每天 %02d:%02d 执行".format(hour, minute),
                        style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(12.dp))
                    TimeStepperRow("小时", hour, 0, 23) { hour = it }
                    Spacer(Modifier.height(8.dp))
                    TimeStepperRow("分钟", minute, 0, 59, step = 5) { minute = it }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "分钟按 5 分钟步进；改完立刻按新时间重排。",
                        style = FlymeType.caption, color = c.ink3,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    AutomationStore.setTime(vm.store, task, hour, minute)
                    AutomationScheduler.reschedule(context, task)
                    timeTarget = null
                    vm.toast(
                        "「${task.title}」改到每天 %02d:%02d".format(hour, minute) +
                            if (AutomationStore.config(vm.store, task).enabled) {
                                "，${nextTriggerText(hour, minute)}执行"
                            } else {
                                "（任务还关着，开启后生效）"
                            },
                    )
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { timeTarget = null }) { Text("取消") }
            },
        )
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text("清空执行历史") },
            text = { Text("只清记录，不影响任务开关与排程。") },
            confirmButton = {
                TextButton(onClick = {
                    AutomationStore.clearHistory(vm.store)
                    confirmClearHistory = false
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun AutomationChip(text: String, active: Boolean, onClick: () -> Unit) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    Box(
        Modifier.height(48.dp)
            .flymeClickable(text, selected = if (active) true else null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.height(38.dp)
                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                .background(if (active) c.selectedBrush(tint) else c.insetBrush())
                .border(
                    0.5.dp, c.highlightBorderBrush(),
                    RoundedCornerShape(FlymeTokens.radiusChip),
                )
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text, style = FlymeType.caption, fontWeight = FontWeight.SemiBold,
                color = if (active) c.onInk else c.ink2, maxLines = 1,
            )
        }
    }
}

@Composable
private fun TimeStepperRow(
    label: String,
    value: Int,
    min: Int,
    max: Int,
    step: Int = 1,
    onChange: (Int) -> Unit,
) {
    val c = LocalFlyme.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = FlymeType.body, color = c.ink2, modifier = Modifier.width(56.dp))
        TextButton(onClick = {
            val next = value - step
            onChange(if (next < min) max - ((min - next - 1) % (max - min + 1)) else next)
        }) { Text("−") }
        Text(
            "%02d".format(value), style = FlymeType.cardTitle,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
        TextButton(onClick = {
            val next = value + step
            onChange(if (next > max) min + ((next - max - 1) % (max - min + 1)) else next)
        }) { Text("+") }
    }
}
