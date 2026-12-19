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
import com.xthlove.flymemusic.data.FLOATING_LYRIC_COLORS
import com.xthlove.flymemusic.data.FloatingLyricDoubleTap
import com.xthlove.flymemusic.data.FloatingLyricStyle
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.floatingLyricBgAlpha
import com.xthlove.flymemusic.data.floatingLyricColorId
import com.xthlove.flymemusic.data.floatingLyricDoubleTap
import com.xthlove.flymemusic.data.floatingLyricEnabled
import com.xthlove.flymemusic.data.floatingLyricFontSp
import com.xthlove.flymemusic.data.floatingLyricLocked
import com.xthlove.flymemusic.data.floatingLyricPosX
import com.xthlove.flymemusic.data.floatingLyricPosY
import com.xthlove.flymemusic.data.floatingLyricShowNext
import com.xthlove.flymemusic.data.floatingLyricShowTitle
import com.xthlove.flymemusic.data.floatingLyricSingleTapToggle
import com.xthlove.flymemusic.data.floatingLyricStyle
import com.xthlove.flymemusic.data.floatingLyricWidthPct
import kotlin.math.abs

/**
 * 桌面歌词悬浮窗：TYPE_APPLICATION_OVERLAY 窗口显示当前歌词行，
 * 歌词数据来自 NowPlayingBridge 快照（PlayerController ticker
 * 每 500ms 发布，这里轮询快照去重刷新）。
 *
 * 样式与手势（第五批升级，设置在「桌面歌词」页，改动实时生效）：
 * - 三种样式：胶囊 / 极简文字（无底+描边阴影）/ 卡片双行；
 * - 字号、文字颜色、底色不透明度、窗口宽度可调；
 * - 可选显示歌名行与下一句歌词；
 * - 拖动移动并记住位置；双击切歌/播放暂停/打开 App（可关），
 *   单击播放/暂停（默认关，防拖动误触）；
 * - 锁定穿透：FLAG_NOT_TOUCHABLE，点按直达下层应用，
 *   此时不能拖动/双击/点 ✕，只能回 App 内或通知栏关闭。
 *
 * 前置条件：系统悬浮窗权限（SYSTEM_ALERT_WINDOW），必须用户在
 * 系统设置里手动授予（Settings.canDrawOverlays 检查，
 * ACTION_MANAGE_OVERLAY_PERMISSION 跳转），App 无法代开；
 * 设置页先说明再跳转。无权限时 start() 直接返回 false 不硬闯。
 *
 * 以前台服务（specialUse）保活；通知栏有常驻低优先级通知
 * 可点回 App/关闭（锁定穿透时这是主要关闭路径之一）。
 * 部分 ROM（小米等）还有单独的「后台弹出界面/悬浮窗」二级开关，
 * 授权后仍不显示时需在系统应用设置里再开，设置页文案已说明。
 */
class FloatingLyricService : Service() {
    private var windowManager: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var lyricView: TextView? = null
    private var titleView: TextView? = null
    private var nextView: TextView? = null
    private var closeView: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastText = ""
    private var lastSettingsSig = ""
    private var lastTapAtMs = 0L
    private var pendingSingleTap: Runnable? = null

    private val pollRunnable = object : Runnable {
        override fun run() {
            // 设置改动实时生效：签名变了就重建窗口外观（不重启服务）
            val sig = settingsSignature()
            if (sig != lastSettingsSig && rootView != null) {
                lastSettingsSig = sig
                rebuildWindow()
            }
            refreshLyric()
            // 自适应轮询省电：播放中 1 秒一查（歌词行变化粒度），
            // 暂停/无播放 5 秒一查；原 400ms 固定轮询全天唤醒
            val playing = NowPlayingBridge.snapshot?.isPlaying == true
            handler.postDelayed(
                this, if (playing) POLL_PLAYING_MS else POLL_IDLE_MS,
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        startForegroundWithNotification()
        lastSettingsSig = settingsSignature()
        showWindow()
        handler.post(pollRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // 通知栏关闭同步关掉设置开关（与点 ✕ 同口径），
            // 不影响宠物悬浮窗（合并管理、共存不互斥）
            try {
                store().floatingLyricEnabled = false
            } catch (e: Exception) { /* 忽略 */ }
            stopSelf()
            return START_NOT_STICKY
        }
        // 权限被用户在系统设置里收回时窗口加不上，服务自停不空转
        if (!canDraw(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_REFRESH) {
            lastSettingsSig = settingsSignature()
            rebuildWindow()
            refreshLyric(force = true)
        } else if (rootView == null) {
            showWindow()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollRunnable)
        pendingSingleTap?.let { handler.removeCallbacks(it) }
        removeWindow()
        isRunning = false
        super.onDestroy()
    }

    private fun store(): Store = Store.get(this)

    private fun settingsSignature(): String = try {
        val s = store()
        listOf(
            s.floatingLyricStyle.id, s.floatingLyricFontSp,
            s.floatingLyricColorId, s.floatingLyricBgAlpha,
            s.floatingLyricWidthPct, s.floatingLyricLocked,
            s.floatingLyricDoubleTap.id, s.floatingLyricSingleTapToggle,
            s.floatingLyricShowTitle, s.floatingLyricShowNext,
        ).joinToString("|")
    } catch (e: Exception) {
        ""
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
        val locked = try { store().floatingLyricLocked } catch (e: Exception) { false }
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setContentTitle("桌面歌词已开启")
            .setContentText(
                if (locked) "已锁定穿透，点按直达下层应用；在此关闭"
                else "悬浮窗显示当前歌词行，可拖动，双击切歌"
            )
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

    /** 设置变化后重建窗口（保留当前位置，不跳回默认位）。 */
    private fun rebuildWindow() {
        val oldX = params?.x
        val oldY = params?.y
        removeWindow()
        showWindow()
        val lp = params ?: return
        val view = rootView ?: return
        if (oldX != null && oldY != null) {
            lp.x = oldX
            lp.y = oldY
            try {
                windowManager?.updateViewLayout(view, lp)
            } catch (e: Exception) { /* 窗口已移除时忽略 */ }
        }
        lastText = ""
        // 锁定状态变化同步到通知文案（锁定后通知栏是主要关闭路径）
        startForegroundWithNotification()
    }

    private fun showWindow() {
        if (!canDraw(this) || rootView != null) return
        val wm = getSystemService(WindowManager::class.java) ?: return
        windowManager = wm
        val s = store()
        val style = s.floatingLyricStyle
        val locked = s.floatingLyricLocked
        val fontSp = s.floatingLyricFontSp.toFloat()
        val textColor = FLOATING_LYRIC_COLORS
            .firstOrNull { it.first == s.floatingLyricColorId }?.second
            ?: Color.WHITE
        val showTitle = s.floatingLyricShowTitle || style == FloatingLyricStyle.CARD
        val showNext = s.floatingLyricShowNext || style == FloatingLyricStyle.CARD
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val title = TextView(this).apply {
            textSize = (fontSp - 5f).coerceAtLeast(10f)
            setTextColor(withAlpha(textColor, 0.70f))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = if (showTitle) View.VISIBLE else View.GONE
        }
        val lyric = TextView(this).apply {
            textSize = fontSp
            setTextColor(textColor)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            // 极简无底时阴影就是可读性保障，加重一档
            if (style == FloatingLyricStyle.MINIMAL) {
                setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
            } else {
                setShadowLayer(4f, 0f, 1f, 0x66000000)
            }
        }
        val next = TextView(this).apply {
            textSize = (fontSp - 3f).coerceAtLeast(11f)
            setTextColor(withAlpha(textColor, 0.55f))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = if (showNext) View.VISIBLE else View.GONE
        }
        val close = TextView(this).apply {
            text = "✕"
            textSize = 14f
            setTextColor(withAlpha(textColor, 0.80f))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            contentDescription = "关闭桌面歌词"
            // 锁定穿透时整个窗口不收触摸，✕ 不显示免得误导
            visibility = if (locked) View.GONE else View.VISIBLE
            setOnClickListener {
                // 关闭即同步关掉设置开关，避免下次进 App 又自动拉起
                try {
                    store().floatingLyricEnabled = false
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
            addView(next)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            when (style) {
                FloatingLyricStyle.CAPSULE -> {
                    setPadding(dp(16), dp(10), dp(6), dp(10))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(20).toFloat()
                        setColor(bgColor(s.floatingLyricBgAlpha))
                    }
                }
                FloatingLyricStyle.CARD -> {
                    setPadding(dp(18), dp(14), dp(8), dp(14))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(24).toFloat()
                        setColor(bgColor(s.floatingLyricBgAlpha))
                        setStroke(dp(1), 0x33FFFFFF)
                    }
                }
                FloatingLyricStyle.MINIMAL -> {
                    setPadding(dp(12), dp(6), dp(2), dp(6))
                    background = null
                }
            }
            addView(textColumn)
            addView(close)
        }
        titleView = title
        lyricView = lyric
        nextView = next
        closeView = close
        rootView = root

        val screenW = resources.displayMetrics.widthPixels
        val width = (screenW * s.floatingLyricWidthPct).toInt()
            .coerceIn(dp(180), screenW)
        val savedX = s.floatingLyricPosX
        val savedY = s.floatingLyricPosY
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (locked) {
            // 锁定穿透：点按直达下层应用；同时不收任何触摸
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        val lp = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (savedX >= 0) savedX.coerceIn(0, (screenW - width).coerceAtLeast(0))
                else (screenW - width) / 2
            y = if (savedY >= 0) savedY else dp(72)
        }
        params = lp
        if (!locked) attachGestures(root, lp, wm)
        try {
            wm.addView(root, lp)
        } catch (e: Exception) {
            rootView = null
            stopSelf()
            return
        }
        lastText = ""
        refreshLyric(force = true)
    }

    private fun bgColor(alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255).toInt()
        return Color.argb(a, 0x11, 0x11, 0x14)
    }

    private fun withAlpha(color: Int, alpha: Float): Int =
        Color.argb(
            (alpha.coerceIn(0f, 1f) * 255).toInt(),
            Color.red(color), Color.green(color), Color.blue(color),
        )

    /**
     * 手势：拖动（超阈值）/ 单击 / 双击。
     * 关闭钮是子 View 先消费点击，不会被这里吞掉。
     * 双击开启时单击延迟 300ms 判定，避免双击先触发单击。
     */
    private fun attachGestures(
        view: View,
        lp: WindowManager.LayoutParams,
        wm: WindowManager,
    ) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var downAtMs = 0L
        var dragging = false
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX; downRawY = event.rawY
                    startX = lp.x; startY = lp.y
                    downAtMs = System.currentTimeMillis()
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && abs(dx) + abs(dy) > 12) dragging = true
                    if (dragging) {
                        val screenW = resources.displayMetrics.widthPixels
                        lp.x = (startX + dx.toInt())
                            .coerceIn(0, (screenW - lp.width).coerceAtLeast(0))
                        lp.y = (startY + dy.toInt()).coerceAtLeast(0)
                        try {
                            wm.updateViewLayout(view, lp)
                        } catch (e: Exception) { /* 窗口已移除时忽略 */ }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        // 记住位置，下次开启/重建还在原地
                        try {
                            store().floatingLyricPosX = lp.x
                            store().floatingLyricPosY = lp.y
                        } catch (e: Exception) { /* 忽略 */ }
                    } else if (System.currentTimeMillis() - downAtMs < 400) {
                        onTap()
                    }
                    true
                }
                else -> dragging
            }
        }
    }

    private fun onTap() {
        val s = store()
        val doubleTap = s.floatingLyricDoubleTap
        val now = System.currentTimeMillis()
        if (doubleTap != FloatingLyricDoubleTap.NONE &&
            now - lastTapAtMs < DOUBLE_TAP_MS
        ) {
            pendingSingleTap?.let { handler.removeCallbacks(it) }
            pendingSingleTap = null
            lastTapAtMs = 0L
            when (doubleTap) {
                FloatingLyricDoubleTap.NEXT -> NowPlayingBridge.next(this)
                FloatingLyricDoubleTap.TOGGLE -> NowPlayingBridge.toggle(this)
                FloatingLyricDoubleTap.OPEN_APP -> openApp()
                FloatingLyricDoubleTap.NONE -> Unit
            }
            return
        }
        lastTapAtMs = now
        if (!s.floatingLyricSingleTapToggle) return
        if (doubleTap == FloatingLyricDoubleTap.NONE) {
            NowPlayingBridge.toggle(this)
        } else {
            val runnable = Runnable { NowPlayingBridge.toggle(this) }
            pendingSingleTap = runnable
            handler.postDelayed(runnable, DOUBLE_TAP_MS)
        }
    }

    private fun openApp() {
        try {
            startActivity(
                Intent(this, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
            )
        } catch (e: Exception) { /* 后台启动被拒时静默 */ }
    }

    private fun refreshLyric(force: Boolean = false) {
        if (rootView == null) return
        // 经隐私门取快照：上锁后悬浮歌词不露歌名歌词
        val snap = NowPlayingBridge.loadSnapshot(this)
        val title: String
        val lyric: String
        val nextLine: String
        if (snap == null || snap.title.isBlank()) {
            title = "Flyme Music"
            lyric = "暂无播放"
            nextLine = ""
        } else {
            title = if (snap.artist.isBlank()) snap.title
                else "${snap.title} · ${snap.artist}"
            lyric = snap.lyricLine.trim().ifBlank {
                if (snap.isPlaying) "♪ ${snap.title}" else "已暂停"
            }
            nextLine = snap.lyricNext.trim()
        }
        val key = "$title|$lyric|$nextLine"
        if (!force && key == lastText) return
        lastText = key
        titleView?.text = title
        lyricView?.text = lyric
        nextView?.let {
            it.text = nextLine
            // 下一句为空时收起占位，不留空白行
            val wantNext = try {
                val s = store()
                s.floatingLyricShowNext ||
                    s.floatingLyricStyle == FloatingLyricStyle.CARD
            } catch (e: Exception) { false }
            it.visibility = if (wantNext && nextLine.isNotBlank()) {
                View.VISIBLE
            } else {
                View.GONE
            }
        }
    }

    private fun removeWindow() {
        val view = rootView ?: return
        rootView = null
        titleView = null
        lyricView = null
        nextView = null
        closeView = null
        try {
            windowManager?.removeView(view)
        } catch (e: Exception) { /* 已被系统移除时忽略 */ }
    }

    companion object {
        private const val CHANNEL_ID = "floating_lyric"
        private const val NOTIFICATION_ID = 4201
        private const val POLL_PLAYING_MS = 1_000L
        private const val POLL_IDLE_MS = 5_000L
        private const val DOUBLE_TAP_MS = 300L
        const val ACTION_STOP = "com.xthlove.flymemusic.floating.STOP"
        const val ACTION_REFRESH = "com.xthlove.flymemusic.floating.REFRESH"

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

        /** 设置改动后让运行中的悬浮窗立即重建外观；未运行则无事发生。 */
        fun refresh(context: Context) {
            if (!isRunning) return
            try {
                context.startService(
                    Intent(context, FloatingLyricService::class.java)
                        .setAction(ACTION_REFRESH),
                )
            } catch (e: Exception) { /* 服务不在时忽略，轮询签名也会兜底 */ }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, FloatingLyricService::class.java))
            } catch (e: Exception) { /* 忽略 */ }
        }
    }
}
