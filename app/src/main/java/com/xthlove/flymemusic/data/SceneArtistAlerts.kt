package com.xthlove.flymemusic.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

/**
 * 15. 歌手动态提醒：关注歌手新歌检查 + 本地通知。
 *
 * 数据源：网易云官方接口（[ContentApi.artistStats] 专辑/歌曲计数 +
 * [ContentApi.latestAlbum] 最新专辑），关注名单与基线复用既有
 * [ContentStore]，与「关注歌手」页同一份数据、互不打架。
 * 巡演/演出信息没有任何可用数据源，本功能只做新歌/新专辑，页面明说。
 *
 * 检查时机（如实）：工程没有 WorkManager 依赖，App 完全关闭时
 * 不会在后台自动检查；检查发生在 ①打开本页且已到期 ②手动点检查
 * ③AppRoot 启动进主页时调用 [checkIfDue]，每次打开 App 到期检查。
 * 频率设置只是「多久到期一次」，不是后台闹钟。
 */
object SceneArtistAlerts {
    const val CHANNEL_ID = "scene_artist_updates"

    // 设置键（走 Store 既有 get/put，不改 Store.kt）
    private const val KEY_FREQ_HOURS = "sceneArtistAlertFreqHours" // 0=仅手动
    private const val KEY_NOTIFY = "sceneArtistAlertNotify"
    private const val KEY_LAST_RUN = "sceneArtistAlertLastRunAt"

    fun freqHours(store: Store): Int = store.getInt(KEY_FREQ_HOURS, 12)
    fun setFreqHours(store: Store, hours: Int) = store.putInt(KEY_FREQ_HOURS, hours)
    fun notifyEnabled(store: Store): Boolean = store.getBoolean(KEY_NOTIFY, true)
    fun setNotifyEnabled(store: Store, on: Boolean) = store.putBoolean(KEY_NOTIFY, on)
    fun lastRunAt(store: Store): Long =
        store.getString(KEY_LAST_RUN, "0").toLongOrNull() ?: 0L

    /** 是否到期该自动检查（频率为仅手动时恒 false）。 */
    fun isDue(store: Store, nowMs: Long = System.currentTimeMillis()): Boolean {
        val freq = freqHours(store)
        if (freq <= 0) return false
        return nowMs - lastRunAt(store) >= freq * 3600_000L
    }

    data class CheckResult(
        val checked: Int,
        val failures: Int,
        /** 本轮新发现有更新的歌手名（已发通知的也在这里）。 */
        val newlyUpdated: List<String>,
    )

    /**
     * 检查全部关注歌手。基线为 0（关注时没拿到统计）时只建立基线、
     * 不报更新，避免第一次检查全员「有新歌」的假提醒。
     * 顺序请求 + 间隔，避免并发打官方接口被风控（与既有页面一致）。
     */
    suspend fun checkAll(
        context: Context,
        store: Store,
        content: ContentStore,
        notify: Boolean = notifyEnabled(store),
    ): CheckResult {
        var failures = 0
        val newly = mutableListOf<String>()
        val artists = content.follows.value
        for (artist in artists) {
            try {
                val stats = ContentApi.artistStats(artist.id)
                val latest = try { ContentApi.latestAlbum(artist.id) }
                    catch (e: Exception) { null }
                val hasBaseline = artist.albumSize > 0 || artist.musicSize > 0
                val newAlbums = stats.albumSize - artist.albumSize
                val newSongs = stats.musicSize - artist.musicSize
                val latestChanged = latest != null &&
                    artist.latestAlbumId.isNotBlank() && latest.id != artist.latestAlbumId
                val hasUpdate = hasBaseline &&
                    (newAlbums > 0 || newSongs > 0 || latestChanged)
                val note = when {
                    !hasUpdate -> ""
                    latestChanged -> "新专辑《${latest!!.name}》"
                    newAlbums > 0 -> "新增 $newAlbums 张专辑"
                    else -> "新增 $newSongs 首歌曲"
                }
                content.updateFollow(
                    artist.copy(
                        name = stats.name.ifBlank { artist.name },
                        coverUrl = stats.coverUrl.ifBlank { artist.coverUrl },
                        albumSize = stats.albumSize,
                        musicSize = stats.musicSize,
                        latestAlbumId = latest?.id ?: artist.latestAlbumId,
                        latestAlbumName = latest?.name ?: artist.latestAlbumName,
                        lastCheckedAt = System.currentTimeMillis(),
                        hasUpdate = hasUpdate || artist.hasUpdate,
                        updateNote = note.ifBlank { artist.updateNote },
                    )
                )
                if (hasUpdate && !artist.hasUpdate) {
                    newly.add(stats.name.ifBlank { artist.name })
                    if (notify) postNotification(
                        context, artist.id,
                        stats.name.ifBlank { artist.name }, note)
                }
            } catch (e: Exception) {
                failures++
            }
            delay(300)
        }
        store.putString(KEY_LAST_RUN, System.currentTimeMillis().toString())
        return CheckResult(artists.size, failures, newly)
    }

    /** 到期才检查；供页面进入与 App 启动（AppRoot）时调用。 */
    suspend fun checkIfDue(
        context: Context, store: Store, content: ContentStore,
    ): CheckResult? {
        if (!isDue(store) || content.follows.value.isEmpty()) return null
        return checkAll(context, store, content)
    }

    private fun postNotification(
        context: Context, artistId: String, artistName: String, note: String,
    ) {
        val ctx = context.applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return // 没通知权限就只在页内标红点，不假装已通知
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "歌手新歌提醒",
                    NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "关注的歌手发布新专辑或新歌时提醒"
                })
        }
        val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            ?.apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP }
        val pending = launch?.let {
            PendingIntent.getActivity(
                ctx, artistId.hashCode(), it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("$artistName 有新作品")
            .setContentText(note)
            .setAutoCancel(true)
            .apply { if (pending != null) setContentIntent(pending) }
            .build()
        try {
            NotificationManagerCompat.from(ctx)
                .notify(artistId.hashCode(), notification)
        } catch (e: SecurityException) { /* 权限被收回时静默 */ }
    }
}
