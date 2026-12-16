package com.xthlove.flymemusic.widget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.MainActivity
import com.xthlove.flymemusic.R
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.floatingLyricEnabled
import kotlin.math.abs

/**
 * 桌面歌词悬浮窗：TYPE_APPLICATION_OVERLAY 窗口显示当前歌词行，
 * 可拖动、可关闭（✕），歌词数据来自 NowPlayingBridge 快照
 * （PlayerController ticker 每 500ms 发布，这里轮询快照去重刷新）。
 *
 * 前置条件：系统悬浮窗权限（SYSTEM_ALERT_WINDOW），必须用户在
 * 系统设置里手动授予（Settings.canDrawOverlays 检查，
 * ACTION_MANAGE_OVERLAY_PERMISSION 跳转），App 无法代开；
 * 设置页有引导文案。无权限时 start() 直接返回 false 不硬闯。
 *
 * 以前台服务（specialUse）保活：后台进程被回收时窗口随服务
 * 一起消失是系统行为；通知栏有常驻低优先级通知可点回 App/关闭。
 * 部分 ROM（小米等）还有单独的「后台弹出界面/悬浮窗」二级开关，
 * 授权后仍不显示时需在系统应用设置里再开，设置页文案已说明。
 */
class FloatingLyricService : Service() {
    private var windowManager: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var lyricView: TextView? = null
    private var titleView: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastText = ""

    private val pollRunnable = object : Runnable {
        override fun run() {
            refreshLyric()
            handler.postDelayed(this, POLL_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        startForegroundWithNotification()
        showWindow()
        handler.post(pollRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        // 权限被用户在系统设置里收回时窗口加不上，服务自停不空转
        if (!canDraw(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (rootView == null) showWindow()
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollRunnable)
        removeWindow()
        isRunning = false
        super.onDestroy()
    }

    private fun startForegroundWithNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "桌面歌词", NotificationManager.IMPORTANCE_LOW,
                ).apply { description = "桌面歌词悬浮窗运行中" }
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 301,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this, 302,
            Intent(this, FloatingLyricService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setContentTitle("桌面歌词已开启")
            .setContentText("悬浮窗显示当前歌词行，可拖动")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(R.drawable.ic_stat_music, "关闭悬浮歌词", stopIntent)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            // 前台服务启动被拒（后台启动限制等）时不硬撑
            stopSelf()
        }
    }

    private fun showWindow() {
        if (!canDraw(this) || rootView != null) return
        val wm = getSystemService(WindowManager::class.java) ?: return
        windowManager = wm
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val title = TextView(this).apply {
            textSize = 11f
            setTextColor(0xB3FFFFFF.toInt())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val lyric = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setShadowLayer(4f, 0f, 1f, 0x66000000)
        }
        val close = TextView(this).apply {
            text = "✕"
            textSize = 14f
            setTextColor(0xCCFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            contentDescription = "关闭桌面歌词"
            setOnClickListener {
                // 关闭即同步关掉设置开关，避免下次进 App 又自动拉起
                try {
                    Store(this@FloatingLyricService).floatingLyricEnabled = false
                } catch (e: Exception) { /* 忽略 */ }
                stopSelf()
            }
        }
        val textColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
            )
            addView(title)
            addView(lyric)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(6), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(0xB3111114.toInt())
            }
            addView(textColumn)
            addView(close)
        }
        titleView = title
        lyricView = lyric
        rootView = root

        val width = (resources.displayMetrics.widthPixels * 0.86).toInt()
        val lp = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (resources.displayMetrics.widthPixels - width) / 2
            y = dp(72)
        }
        params = lp
        attachDrag(root, lp, wm)
        try {
            wm.addView(root, lp)
        } catch (e: Exception) {
            rootView = null
            stopSelf()
            return
        }
        lastText = ""
        refreshLyric()
    }

    /** 拖动：移动超过阈值才算拖（不吞关闭钮点击，关闭钮是子 View 先消费）。 */
    private fun attachDrag(
        view: View,
        lp: WindowManager.LayoutParams,
        wm: WindowManager,
    ) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX; downRawY = event.rawY
                    startX = lp.x; startY = lp.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && abs(dx) + abs(dy) > 12) dragging = true
                    if (dragging) {
                        lp.x = startX + dx.toInt()
                        lp.y = (startY + dy.toInt()).coerceAtLeast(0)
                        try {
                            wm.updateViewLayout(view, lp)
                        } catch (e: Exception) { /* 窗口已移除时忽略 */ }
                    }
                    true
                }
                else -> dragging
            }
        }
    }

    private fun refreshLyric() {
        val snap = NowPlayingBridge.snapshot ?: NowPlayingBridge.loadSnapshot(this)
        val title: String
        val lyric: String
        if (snap == null || snap.title.isBlank()) {
            title = "Flyme Music"
            lyric = "暂无播放"
        } else {
            title = if (snap.artist.isBlank()) snap.title
                else "${snap.title} · ${snap.artist}"
            lyric = snap.lyricLine.trim().ifBlank {
                if (snap.isPlaying) "♪ ${snap.title}" else "已暂停"
            }
        }
        val key = "$title|$lyric"
        if (key == lastText) return
        lastText = key
        titleView?.text = title
        lyricView?.text = lyric
    }

    private fun removeWindow() {
        val view = rootView ?: return
        rootView = null
        try {
            windowManager?.removeView(view)
        } catch (e: Exception) { /* 已被系统移除时忽略 */ }
    }

    companion object {
        private const val CHANNEL_ID = "floating_lyric"
        private const val NOTIFICATION_ID = 4201
        private const val POLL_MS = 400L
        const val ACTION_STOP = "com.xthlove.flymemusic.floating.STOP"

        @Volatile var isRunning: Boolean = false
            private set

        fun canDraw(context: Context): Boolean =
            Settings.canDrawOverlays(context)

        /** 跳转系统悬浮窗授权页（本 App 的那一页）。 */
        fun overlayPermissionIntent(context: Context): Intent =
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:${context.packageName}"),
            )

        /** 无权限返回 false（调用方走引导），不抛异常。 */
        fun start(context: Context): Boolean {
            if (!canDraw(context)) return false
            return try {
                ContextCompat.startForegroundService(
                    context, Intent(context, FloatingLyricService::class.java),
                )
                true
            } catch (e: Exception) {
                false
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, FloatingLyricService::class.java))
            } catch (e: Exception) { /* 忽略 */ }
        }
    }
}
