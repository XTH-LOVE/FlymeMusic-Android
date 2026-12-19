package com.xthlove.flymemusic.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.xthlove.flymemusic.MainActivity
import com.xthlove.flymemusic.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 下载前台服务：只负责保活进程 + 进度通知，下载逻辑全在
 * [DownloadManager]。队列空了自动停；从后台启动被系统拒绝时
 * 静默降级（下载仍在进程内跑，进程被杀后靠 .part 断点续传）。
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observeJob: Job? = null
    private var lastSummary = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DownloadManager.ensureInit(this)
        // 通知栏暂停/取消按钮
        when (intent?.action) {
            ACTION_PAUSE -> {
                DownloadManager.pauseAllActive()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CANCEL -> {
                DownloadManager.cancelAllActive()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        createChannel()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIFICATION_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (observeJob?.isActive != true) {
            observeJob = scope.launch {
                DownloadManager.items.collect { items ->
                    val active = items.filter { it.isActive }
                    if (active.isEmpty()) {
                        stopSelf()
                    } else {
                        val summary = summaryOf(active)
                        if (summary != lastSummary) {
                            lastSummary = summary
                            val nm = getSystemService(NotificationManager::class.java)
                            nm?.notify(NOTIFICATION_ID, buildNotification())
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** dataSync 前台服务超时（Android 14/15）：停服务，下载靠断点续传。 */
    override fun onTimeout(startId: Int) {
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    private fun summaryOf(active: List<DownloadItem>): String {
        val current = active.firstOrNull { it.status == DownloadStatus.DOWNLOADING }
        val waiting = active.count { it.status == DownloadStatus.WAITING_WIFI }
        return buildString {
            append(active.size).append('|')
            append(current?.key).append('|')
            append(((current?.progress ?: 0f) * 100).toInt()).append('|')
            append(waiting)
        }
    }

    private fun buildNotification(): Notification {
        val items = DownloadManager.items.value
        val active = items.filter { it.isActive }
        val current = active.firstOrNull { it.status == DownloadStatus.DOWNLOADING }
        val waitingWifi = active.any { it.status == DownloadStatus.WAITING_WIFI } &&
            current == null
        val doneCount = items.count { it.status == DownloadStatus.DONE }
        val title = when {
            waitingWifi -> "等待 WiFi 下载"
            current != null -> "正在下载 ${current.track.name}"
            else -> "下载队列"
        }
        val text = buildString {
            append("队列 ${active.size} 首 · 已下载 $doneCount 首")
            if (current != null && current.totalBytes > 0) {
                append(" · ${formatBytes(current.downloadedBytes)} / ")
                append(formatBytes(current.totalBytes))
            }
        }
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        if (current != null) {
            builder.setProgress(
                100, (current.progress * 100).toInt().coerceIn(0, 100),
                current.totalBytes <= 0,
            )
        } else if (active.isNotEmpty()) {
            builder.setProgress(0, 0, true)
        }
        // 暂停/取消按钮（旧版通知只能点开 App 才能停下载）
        if (active.isNotEmpty()) {
            val multi = active.size > 1
            builder.addAction(
                android.R.drawable.ic_media_pause,
                if (multi) "暂停全部" else "暂停",
                actionIntent(ACTION_PAUSE, 1),
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                if (multi) "取消全部" else "取消",
                actionIntent(ACTION_CANCEL, 2),
            )
        }
        return builder.build()
    }

    private fun actionIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this, requestCode,
            Intent(this, DownloadService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "离线下载", NotificationManager.IMPORTANCE_LOW,
                ).apply { description = "下载进度与等待 WiFi 状态" }
            )
        }
    }

    companion object {
        private const val CHANNEL_ID = "flyme_downloads"
        private const val NOTIFICATION_ID = 2001
        const val ACTION_PAUSE = "com.xthlove.flymemusic.download.PAUSE"
        const val ACTION_CANCEL = "com.xthlove.flymemusic.download.CANCEL"

        fun start(context: Context) {
            try {
                val intent = Intent(context, DownloadService::class.java)
                if (Build.VERSION.SDK_INT >= 26) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                // 后台启动前台服务被拒：降级为进程内下载，不打扰用户
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, DownloadService::class.java))
            } catch (e: Exception) { /* 已停 */ }
        }
    }
}
