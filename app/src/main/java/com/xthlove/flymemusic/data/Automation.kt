package com.xthlove.flymemusic.data

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.widget.NowPlayingBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * 自动化任务（起床电台 / 睡眠定时暂停 / 下载清理 / 新歌检查）。
 *
 * 调度口径（如实）：工程没有 WorkManager 依赖，本批不新增依赖，
 * 用 AlarmManager 每日一次性闹钟 + 执行后重排下一天实现：
 * - 有精确闹钟权限（Android 12+ 需用户在系统设置授予
 *   SCHEDULE_EXACT_ALARM）时 setExactAndAllowWhileIdle，到点准时；
 * - 没有时退化为 setAndAllowWhileIdle，系统可能延迟几分钟到
 *   十几分钟，页面明说并给去系统设置的入口，不假装准时；
 * - 开机/时区变化/应用更新后由 [AutomationBootReceiver] 重排，
 *   打开 App 时也会重排一次兜底；
 * - 厂商省电策略可能杀后台/拦闹钟，执行历史里能看到到底跑没跑。
 *
 * 授权口径：四项各自独立开关，默认全关；开启时页面逐项说明
 * 会做什么，用户确认才打开。配置与历史只存本机 Store，
 * 不进账号云同步（闹钟是设备本地的事）。
 */
enum class AutomationTask(
    val id: String,
    val title: String,
    val desc: String,
    val defaultHour: Int,
    val defaultMinute: Int,
    val requestCode: Int,
    val notificationId: Int,
) {
    WAKE_RADIO(
        "wakeRadio", "起床电台",
        "到点自动播放你选的歌单来源，并发一条通知",
        7, 30, 7101, 7101,
    ),
    SLEEP_PAUSE(
        "sleepPause", "睡眠定时暂停",
        "到点暂停正在播放的音乐（没在播则什么都不做）",
        23, 0, 7102, 7102,
    ),
    DOWNLOAD_CLEANUP(
        "downloadCleanup", "下载清理",
        "到点清理下载残留文件（不会删已下载的歌曲）",
        3, 30, 7103, 7103,
    ),
    NEW_SONG_CHECK(
        "newSongCheck", "新歌检查",
        "到点检查关注歌手的新歌/新专辑，有更新发通知",
        9, 0, 7104, 7104,
    ),
    ;

    companion object {
        fun of(id: String?): AutomationTask? =
            entries.firstOrNull { it.id == id }
    }
}

data class AutomationConfig(
    val task: AutomationTask,
    val enabled: Boolean,
    val hour: Int,
    val minute: Int,
) {
    val timeText: String get() = "%02d:%02d".format(hour, minute)
}

data class AutomationHistoryEntry(
    val task: AutomationTask,
    val atMs: Long,
    val ok: Boolean,
    val detail: String,
    /** alarm=到点自动 / manual=页面手动立即执行。 */
    val trigger: String,
)

object AutomationStore {
    private const val KEY_HISTORY = "automationHistoryV1"
    private const val HISTORY_CAP = 50

    // 起床电台来源：favorites / recents / lastQueue
    const val WAKE_SOURCE_FAVORITES = "favorites"
    const val WAKE_SOURCE_RECENTS = "recents"
    const val WAKE_SOURCE_LAST_QUEUE = "lastQueue"
    // 下载清理范围：orphans=只清残留 / orphansCache=残留+播放缓存
    const val CLEANUP_ORPHANS = "orphans"
    const val CLEANUP_ORPHANS_CACHE = "orphansCache"

    fun config(store: Store, task: AutomationTask): AutomationConfig =
        AutomationConfig(
            task = task,
            enabled = store.getBoolean("automation.${task.id}.enabled", false),
            hour = store.getInt("automation.${task.id}.hour", task.defaultHour)
                .coerceIn(0, 23),
            minute = store.getInt("automation.${task.id}.minute", task.defaultMinute)
                .coerceIn(0, 59),
        )

    fun setEnabled(store: Store, task: AutomationTask, enabled: Boolean) =
        store.putBoolean("automation.${task.id}.enabled", enabled)

    fun setTime(store: Store, task: AutomationTask, hour: Int, minute: Int) {
        store.putInt("automation.${task.id}.hour", hour.coerceIn(0, 23))
        store.putInt("automation.${task.id}.minute", minute.coerceIn(0, 59))
    }

    fun wakeSource(store: Store): String =
        store.getString("automation.wakeRadio.source", WAKE_SOURCE_FAVORITES)
            .takeIf {
                it in setOf(
                    WAKE_SOURCE_FAVORITES, WAKE_SOURCE_RECENTS,
                    WAKE_SOURCE_LAST_QUEUE,
                )
            } ?: WAKE_SOURCE_FAVORITES

    fun setWakeSource(store: Store, source: String) =
        store.putString("automation.wakeRadio.source", source)

    fun cleanupMode(store: Store): String =
        store.getString("automation.downloadCleanup.mode", CLEANUP_ORPHANS)
            .takeIf { it in setOf(CLEANUP_ORPHANS, CLEANUP_ORPHANS_CACHE) }
            ?: CLEANUP_ORPHANS

    fun setCleanupMode(store: Store, mode: String) =
        store.putString("automation.downloadCleanup.mode", mode)

    fun history(store: Store): List<AutomationHistoryEntry> {
        val arr = runCatching {
            JSONArray(store.getString(KEY_HISTORY, "[]"))
        }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val task = AutomationTask.of(o.optString("task"))
                ?: return@mapNotNull null
            AutomationHistoryEntry(
                task = task,
                atMs = o.optLong("atMs"),
                ok = o.optBoolean("ok"),
                detail = o.optString("detail"),
                trigger = o.optString("trigger").ifBlank { "alarm" },
            )
        }.sortedByDescending { it.atMs }
    }

    fun appendHistory(store: Store, entry: AutomationHistoryEntry) {
        val next = (listOf(entry) + history(store)).take(HISTORY_CAP)
        val arr = JSONArray(next.map { e ->
            JSONObject()
                .put("task", e.task.id)
                .put("atMs", e.atMs)
                .put("ok", e.ok)
                .put("detail", e.detail.take(300))
                .put("trigger", e.trigger)
        })
        store.putString(KEY_HISTORY, arr.toString())
    }

    fun clearHistory(store: Store) = store.putString(KEY_HISTORY, "[]")
}

object AutomationScheduler {
    const val ACTION_RUN = "com.xthlove.flymemusic.action.AUTOMATION_RUN"
    const val EXTRA_TASK = "automation_task"

    /** Android 12+ 精确闹钟是否已获系统授予（低版本恒 true）。 */
    fun canExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return am.canScheduleExactAlarms()
    }

    /** 下一次触发时刻：今天该时间还没到就今天，否则明天。 */
    fun nextTriggerMs(
        hour: Int, minute: Int, nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        // 留 30 秒余量：刚改完时间/刚执行完重排时不立刻再触发
        if (cal.timeInMillis <= nowMs + 30_000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun pendingIntent(context: Context, task: AutomationTask): PendingIntent {
        val intent = Intent(context, AutomationReceiver::class.java).apply {
            action = ACTION_RUN
            putExtra(EXTRA_TASK, task.id)
        }
        return PendingIntent.getBroadcast(
            context, task.requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** 按当前配置重排一项：关着就取消，开着就排下一次。返回触发时刻（关着为 0）。 */
    fun reschedule(context: Context, task: AutomationTask): Long {
        val ctx = context.applicationContext
        val store = Store.get(ctx)
        val config = AutomationStore.config(store, task)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(ctx, task)
        if (!config.enabled) {
            am.cancel(pi)
            return 0L
        }
        val at = nextTriggerMs(config.hour, config.minute)
        try {
            if (canExact(ctx)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                // 无精确闹钟权限：非精确闹钟，系统可能延迟，页面如实说明
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: SecurityException) {
            // 权限在检查与排程之间被收回：退化非精确，不让设置页崩
            runCatching {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
        return at
    }

    fun rescheduleAll(context: Context) {
        AutomationTask.entries.forEach { task ->
            runCatching { reschedule(context, task) }
        }
    }
}

/** 到点执行入口（exported=false，只有本应用的 PendingIntent 能触发）。 */
class AutomationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val task = AutomationTask.of(intent?.getStringExtra(AutomationScheduler.EXTRA_TASK))
            ?: return
        val ctx = context.applicationContext
        // 先排明天再执行：本次执行失败/被杀也不丢后续每天的闹钟
        runCatching { AutomationScheduler.reschedule(ctx, task) }
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                AutomationRunner.run(ctx, task, trigger = "alarm")
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * 开机/时区/时间变化/应用更新后重排全部闹钟。
 * exported=true 只做重排（闹钟配置读本机 Store），
 * 即使被别的程序伪造广播也只是按现有配置重排，无副作用。
 */
class AutomationBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        runCatching { AutomationScheduler.rescheduleAll(context) }
    }
}

object AutomationRunner {
    private const val CHANNEL_ID = "automation_tasks"

    /** 执行一项并写历史。手动立即执行与到点执行共用。 */
    suspend fun run(
        context: Context, task: AutomationTask, trigger: String,
    ): AutomationHistoryEntry {
        val ctx = context.applicationContext
        val store = Store.get(ctx)
        // 到点触发时再验一次开关：用户刚关掉但闹钟已在路上时不执行
        if (trigger == "alarm" &&
            !AutomationStore.config(store, task).enabled
        ) {
            val entry = AutomationHistoryEntry(
                task, System.currentTimeMillis(), ok = true,
                detail = "任务已关闭，本次跳过", trigger = trigger,
            )
            AutomationStore.appendHistory(store, entry)
            return entry
        }
        val entry = try {
            val detail = when (task) {
                AutomationTask.WAKE_RADIO -> runWakeRadio(ctx, store)
                AutomationTask.SLEEP_PAUSE -> runSleepPause(ctx)
                AutomationTask.DOWNLOAD_CLEANUP -> runDownloadCleanup(ctx, store)
                AutomationTask.NEW_SONG_CHECK -> runNewSongCheck(ctx, store)
            }
            AutomationHistoryEntry(
                task, System.currentTimeMillis(), ok = true,
                detail = detail, trigger = trigger,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AutomationHistoryEntry(
                task, System.currentTimeMillis(), ok = false,
                detail = "执行失败：${e.message ?: e.javaClass.simpleName}",
                trigger = trigger,
            )
        }
        AutomationStore.appendHistory(store, entry)
        return entry
    }

    private fun runWakeRadio(context: Context, store: Store): String {
        val source = AutomationStore.wakeSource(store)
        val (label, tracks) = when (source) {
            AutomationStore.WAKE_SOURCE_RECENTS ->
                "最近播放" to store.recents.value
            AutomationStore.WAKE_SOURCE_LAST_QUEUE ->
                "上次队列" to store.lastQueue
            else -> "我的收藏" to store.favorites.value
        }
        val playable = tracks.filter { it.id.isNotBlank() && it.name.isNotBlank() }
        if (playable.isEmpty()) {
            notify(
                context, AutomationTask.WAKE_RADIO,
                "起床电台没找到可播的歌",
                "「$label」是空的，先收藏/播放几首，或在自动化任务里换个来源。",
            )
            return "「$label」没有可播的歌，只发了通知，未播放"
        }
        val queue = playable.shuffled().take(50)
        NowPlayingBridge.playTracks(context, queue, 0)
        notify(
            context, AutomationTask.WAKE_RADIO,
            "起床电台开始播放",
            "正在播放「$label」共 ${queue.size} 首，点开可暂停/切歌。",
        )
        // playTracks 是异步下发（控制器/媒体会话），这里只能确认
        // 已下发，不能谎称已出声；真机被省电策略拦时历史仍是这条
        return "已下发播放「$label」${queue.size} 首（随机顺序）"
    }

    private fun runSleepPause(context: Context): String {
        return when (NowPlayingBridge.pauseIfPlaying(context)) {
            true -> "已暂停正在播放的音乐"
            false -> "当时没有在播放，未做任何事"
            null -> "已向播放服务发送暂停（界面不在时无法确认当时是否在播）"
        }
    }

    private fun runDownloadCleanup(context: Context, store: Store): String {
        DownloadManager.ensureInit(context)
        val (files, freed) = DownloadManager.cleanupOrphans()
        var detail = "清理残留 $files 个文件，释放 ${formatBytes(freed)}"
        if (AutomationStore.cleanupMode(store) ==
            AutomationStore.CLEANUP_ORPHANS_CACHE
        ) {
            val cacheFreed = DownloadManager.clearStreamCache()
            detail += "；清空播放缓存释放 ${formatBytes(cacheFreed)}"
        }
        detail += "（未动已下载歌曲）"
        return detail
    }

    private suspend fun runNewSongCheck(context: Context, store: Store): String {
        val content = ContentStore.get(context)
        if (content.follows.value.isEmpty()) {
            return "还没有关注歌手，未检查（去歌手页关注后自动生效）"
        }
        val result = SceneArtistAlerts.checkAll(context, store, content)
        return buildString {
            append("检查了 ${result.checked} 位关注歌手")
            if (result.failures > 0) append("，${result.failures} 位检查失败")
            if (result.newlyUpdated.isNotEmpty()) {
                append("；有新作品：${result.newlyUpdated.joinToString("、")}")
            } else {
                append("；暂无新作品")
            }
        }
    }

    private fun notify(
        context: Context, task: AutomationTask, title: String, text: String,
    ) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) return // 没通知权限就只写历史，不假装已通知
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "自动化任务",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = "起床电台等自动化任务的执行提醒" },
            )
        }
        val launch = context.packageManager
            .getLaunchIntentForPackage(context.packageName)
            ?.apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        val pending = launch?.let {
            PendingIntent.getActivity(
                context, task.notificationId, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .apply { if (pending != null) setContentIntent(pending) }
            .build()
        try {
            NotificationManagerCompat.from(context)
                .notify(task.notificationId, notification)
        } catch (e: SecurityException) { /* 权限被收回时静默 */ }
    }
}
