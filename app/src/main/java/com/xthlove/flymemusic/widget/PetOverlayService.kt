package com.xthlove.flymemusic.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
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
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.MainActivity
import com.xthlove.flymemusic.R
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.petOverlayDockSide
import com.xthlove.flymemusic.data.petOverlayEnabled
import com.xthlove.flymemusic.data.petOverlayPosX
import com.xthlove.flymemusic.data.petOverlayPosY
import com.xthlove.flymemusic.data.petOverlaySizeDp
import kotlin.math.abs
import kotlin.math.sin

/**
 * 宠物悬浮窗：原图 cut 主体（res/drawable-nodpi/splash_icon.png，
 * 透明底红音符小脸，不拆不重画不改色）悬浮在其他应用上方，
 * 状态动画跟随播放状态：
 * - 播放中：蹦跳（上下弹跳 + 落地压扁回弹）；
 * - 暂停/暂无播放：睡觉（缓慢呼吸缩放 + 头顶 Zzz 浮动）；
 * - 切歌：扭动（左右摇摆衰减 + 放大一跳），扭完回到当前状态。
 * 动效强度跟随全局设置（Store.motionIntensity）：0 静止只留
 * Zzz 标识，1 幅度减半放慢，2 拉满。
 *
 * 交互：
 * - 点宠物：展开小面板（歌名/歌手、当前歌词行、上一首/
 *   播放暂停/下一首、打开 App、贴边收起、关闭宠物），
 *   再点宠物收起面板；
 * - 拖动移动并记住位置；拖到屏幕边缘附近松手自动贴边收起
 *   （只露出一半多，半透明），点一下展开并开面板，关面板
 *   后自动收回同一边；长按在贴边收起/展开之间切换；
 * - 面板与歌词数据来自 NowPlayingBridge 快照（经隐私门，
 *   上锁后不露歌名歌词），控制走 NowPlayingBridge 同一通道。
 *
 * 与桌面歌词悬浮窗合并管理、共存不互斥：两个独立开关可同时
 * 开，共用同一项系统悬浮窗权限与首次确认门禁，统一启停在
 * [OverlayWindows]。以前台服务（specialUse）保活，通知栏有
 * 常驻低优先级通知可点回 App/关闭宠物（关闭同步关开关）。
 * 无权限时 start() 直接返回 false 不硬闯，设置页走引导。
 */
class PetOverlayService : Service() {

    private enum class PetMode { PLAYING, SLEEPING }

    private var windowManager: WindowManager? = null
    private var rootView: FrameLayout? = null
    private var petView: ImageView? = null
    private var zzzView: TextView? = null
    private var params: WindowManager.LayoutParams? = null

    private var panelView: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var panelTitle: TextView? = null
    private var panelLyric: TextView? = null
    private var panelToggle: TextView? = null

    private val handler = Handler(Looper.getMainLooper())
    private var mode: PetMode = PetMode.SLEEPING
    private var lastTrackKey = ""
    private var lastPanelText = ""
    private var panelOpen = false
    private var expandedFromDock = false
    private var dragging = false
    private var windowAnimating = false

    private var loopAnimator: ValueAnimator? = null
    private var wiggleAnimator: ValueAnimator? = null
    private var moveAnimator: ValueAnimator? = null
    private var longPressRunnable: Runnable? = null

    private val pollRunnable = object : Runnable {
        override fun run() {
            refreshState()
            val playing = NowPlayingBridge.snapshot?.isPlaying == true
            handler.postDelayed(
                this,
                if (playing || panelOpen) POLL_ACTIVE_MS else POLL_IDLE_MS,
            )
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
            // 通知栏关闭同步关掉设置开关，避免下次进 App 又自动拉起
            try {
                store().petOverlayEnabled = false
            } catch (e: Exception) { /* 忽略 */ }
            stopSelf()
            return START_NOT_STICKY
        }
        // 权限被收回或开关已关：自停不空转（OverlayWindows 对账兜底）
        if (!canDraw(this) || !store().petOverlayEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_REFRESH) {
            rebuildWindow()
        } else if (rootView == null) {
            showWindow()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollRunnable)
        longPressRunnable?.let { handler.removeCallbacks(it) }
        // 先关面板（展开态关面板会把贴边状态落盘），再停动画
        closePanel()
        loopAnimator?.cancel()
        wiggleAnimator?.cancel()
        moveAnimator?.cancel()
        removeWindow()
        isRunning = false
        super.onDestroy()
    }

    private fun store(): Store = Store.get(this)

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density).toInt()

    private fun petPx(): Int = dp(store().petOverlaySizeDp)

    /** 窗口比宠物大一圈，给蹦跳/Zzz 留活动空间不被裁。 */
    private fun windowPx(): Int = petPx() + dp(28)

    private fun startForegroundWithNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "宠物悬浮窗", NotificationManager.IMPORTANCE_LOW,
                ).apply { description = "宠物悬浮窗运行中" }
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 311,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this, 312,
            Intent(this, PetOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setContentTitle("宠物悬浮窗已开启")
            .setContentText("点宠物展开播放面板，可拖动，拖到边缘贴边收起")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(R.drawable.ic_stat_music, "关闭宠物", stopIntent)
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

    /** 设置变化（大小等）后重建窗口，保留位置/贴边/面板状态。 */
    private fun rebuildWindow() {
        val wasPanelOpen = panelOpen
        // 重建不收回贴边：保持展开态，面板重开后位置不变
        closePanel(reDock = false)
        val oldX = params?.x
        val oldY = params?.y
        removeWindow()
        showWindow()
        val lp = params ?: return
        val view = rootView ?: return
        if (oldX != null && oldY != null && store().petOverlayDockSide < 0) {
            lp.x = oldX
            lp.y = oldY
            updateLayout(view, lp)
        }
        if (wasPanelOpen) openPanel()
        refreshState(force = true)
    }

    private fun showWindow() {
        if (!canDraw(this) || rootView != null) return
        val wm = getSystemService(WindowManager::class.java) ?: return
        windowManager = wm
        val pet = ImageView(this).apply {
            // 原图 cut 主体整图使用，不拆不重画不改色
            setImageResource(R.drawable.splash_icon)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Flyme Music 宠物，点按展开播放面板"
        }
        val zzz = TextView(this).apply {
            text = "Zzz"
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setShadowLayer(5f, 0f, 1f, 0xAA000000.toInt())
            visibility = View.GONE
        }
        val size = windowPx()
        val root = FrameLayout(this).apply {
            addView(
                pet,
                FrameLayout.LayoutParams(petPx(), petPx()).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(2)
                },
            )
            addView(
                zzz,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.END
                    topMargin = dp(0)
                    rightMargin = dp(2)
                },
            )
        }
        petView = pet
        zzzView = zzz
        rootView = root

        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val s = store()
        val dockSide = s.petOverlayDockSide
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // 不加 FLAG_LAYOUT_IN_SCREEN：贴边收起要允许窗口
            // 一部分移出屏幕，只露出一半多主体
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            y = if (s.petOverlayPosY >= 0) {
                s.petOverlayPosY.coerceIn(0, (screenH - size).coerceAtLeast(0))
            } else {
                (screenH * 0.45f).toInt()
            }
            x = when {
                dockSide >= 0 -> dockedX(dockSide)
                s.petOverlayPosX >= 0 -> s.petOverlayPosX
                    .coerceIn(freeMinX(), freeMaxX())
                else -> screenW - size - dp(8)
            }
        }
        params = lp
        root.alpha = if (dockSide >= 0) DOCK_ALPHA else 1f
        attachGestures(root, lp, wm)
        try {
            wm.addView(root, lp)
        } catch (e: Exception) {
            rootView = null
            stopSelf()
            return
        }
        lastTrackKey = ""
        refreshState(force = true)
    }

    // ---------- 位置：自由 / 贴边收起 ----------

    private fun freeMinX(): Int = -dp(14)

    private fun freeMaxX(): Int =
        resources.displayMetrics.widthPixels - windowPx() + dp(14)

    /** 贴边收起的窗口 x：主体只露出一半多，其余藏进屏幕外。 */
    private fun dockedX(side: Int): Int {
        val pet = petPx()
        val inset = dp(14) // 窗口内宠物左缘偏移（居中留白的一半）
        return if (side == 0) {
            -(inset + (pet * 0.45f).toInt())
        } else {
            resources.displayMetrics.widthPixels - inset - (pet * 0.55f).toInt()
        }
    }

    private fun fullyVisibleX(side: Int): Int =
        if (side == 0) freeMinX() else freeMaxX()

    private fun nearestSide(): Int {
        val lp = params ?: return 1
        val center = lp.x + windowPx() / 2
        return if (center < resources.displayMetrics.widthPixels / 2) 0 else 1
    }

    private fun updateLayout(view: View, lp: WindowManager.LayoutParams) {
        try {
            windowManager?.updateViewLayout(view, lp)
        } catch (e: Exception) { /* 窗口已移除时忽略 */ }
    }

    private fun animateWindowX(targetX: Int, onEnd: (() -> Unit)? = null) {
        val lp = params ?: return
        val view = rootView ?: return
        moveAnimator?.cancel()
        if (lp.x == targetX) {
            onEnd?.invoke()
            return
        }
        windowAnimating = true
        moveAnimator = ValueAnimator.ofInt(lp.x, targetX).apply {
            duration = 260
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                lp.x = it.animatedValue as Int
                updateLayout(view, lp)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    windowAnimating = false
                    onEnd?.invoke()
                }

                override fun onAnimationCancel(animation: Animator) {
                    windowAnimating = false
                }
            })
            start()
        }
    }

    /** 贴边收起：滑到指定边只露一半多，记住边与高度。 */
    private fun dock(side: Int) {
        val lp = params ?: return
        try {
            store().petOverlayDockSide = side
            store().petOverlayPosY = lp.y
        } catch (e: Exception) { /* 忽略 */ }
        rootView?.alpha = DOCK_ALPHA
        animateWindowX(dockedX(side))
    }

    /** 从贴边展开到完全可见（不改自由位置记忆，关面板再收回）。 */
    private fun undockToEdge(side: Int, onEnd: (() -> Unit)? = null) {
        rootView?.alpha = 1f
        animateWindowX(fullyVisibleX(side), onEnd)
    }

    private fun saveFreePosition() {
        val lp = params ?: return
        try {
            store().petOverlayDockSide = -1
            store().petOverlayPosX = lp.x
            store().petOverlayPosY = lp.y
        } catch (e: Exception) { /* 忽略 */ }
    }

    // ---------- 手势：拖动 / 点按 / 长按 ----------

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
        var longPressed = false
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX; downRawY = event.rawY
                    startX = lp.x; startY = lp.y
                    downAtMs = System.currentTimeMillis()
                    dragging = false
                    longPressed = false
                    moveAnimator?.cancel()
                    val runnable = Runnable {
                        if (!dragging) {
                            longPressed = true
                            view.performHapticFeedback(
                                HapticFeedbackConstants.LONG_PRESS,
                            )
                            onLongPress()
                        }
                    }
                    longPressRunnable = runnable
                    handler.postDelayed(runnable, LONG_PRESS_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && abs(dx) + abs(dy) > dp(8)) {
                        dragging = true
                        longPressRunnable?.let { handler.removeCallbacks(it) }
                        if (panelOpen) closePanel(reDock = false)
                        view.alpha = 1f
                    }
                    if (dragging) {
                        val screenH = resources.displayMetrics.heightPixels
                        lp.x = (startX + dx.toInt())
                            .coerceIn(freeMinX(), freeMaxX())
                        lp.y = (startY + dy.toInt())
                            .coerceIn(0, (screenH - windowPx()).coerceAtLeast(0))
                        updateLayout(view, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    longPressRunnable?.let { handler.removeCallbacks(it) }
                    when {
                        longPressed -> Unit // 长按已处理，抬手不再点按
                        dragging -> {
                            dragging = false
                            onDragRelease()
                        }
                        System.currentTimeMillis() - downAtMs < 400 -> onTap()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressRunnable?.let { handler.removeCallbacks(it) }
                    dragging = false
                    true
                }
                else -> dragging
            }
        }
    }

    private fun onDragRelease() {
        val lp = params ?: return
        val screenW = resources.displayMetrics.widthPixels
        val center = lp.x + windowPx() / 2
        val nearEdge = center < dp(72) || center > screenW - dp(72)
        expandedFromDock = false
        if (nearEdge) {
            dock(nearestSide())
        } else {
            rootView?.alpha = 1f
            saveFreePosition()
        }
    }

    private fun onTap() {
        if (panelOpen) {
            closePanel()
            return
        }
        val side = store().petOverlayDockSide
        if (side >= 0) {
            // 贴边状态点一下：展开到完全可见并打开面板，
            // 关面板后自动收回同一边
            expandedFromDock = true
            undockToEdge(side) { openPanel() }
        } else {
            openPanel()
        }
    }

    private fun onLongPress() {
        if (panelOpen) closePanel(reDock = false)
        val side = store().petOverlayDockSide
        if (side >= 0) {
            // 长按展开并停在边缘完全可见，之后按自由位置记
            expandedFromDock = false
            undockToEdge(side) { saveFreePosition() }
        } else {
            dock(nearestSide())
        }
    }

    // ---------- 小面板 ----------

    private fun pillButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(10), dp(6), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(0x33FFFFFF)
            }
            contentDescription = label
            setOnClickListener { onClick() }
        }

    private fun textButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(Color.argb(200, 255, 255, 255))
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(8), dp(6), dp(8))
            contentDescription = label
            setOnClickListener { onClick() }
        }

    private fun openPanel() {
        if (panelOpen || !canDraw(this)) return
        val wm = windowManager ?: return
        val petLp = params ?: return
        val screenW = resources.displayMetrics.widthPixels
        val panelW = minOf(dp(300), screenW - dp(32))

        val title = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val lyric = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.argb(215, 255, 255, 255))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val prev = pillButton("上一首") { NowPlayingBridge.previous(this) }
        val toggle = pillButton("播放") { NowPlayingBridge.toggle(this) }
        val next = pillButton("下一首") { NowPlayingBridge.next(this) }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(prev, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(
                toggle,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f)
                    .apply { leftMargin = dp(8); rightMargin = dp(8) },
            )
            addView(next, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                textButton("打开 App") { openApp() },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(
                textButton("贴边收起") {
                    closePanel(reDock = false)
                    dock(nearestSide())
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(
                textButton("关闭宠物") {
                    try {
                        store().petOverlayEnabled = false
                    } catch (e: Exception) { /* 忽略 */ }
                    stopSelf()
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.argb(235, 0x11, 0x11, 0x14))
                setStroke(dp(1), 0x33FFFFFF)
            }
            addView(title)
            addView(lyric, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) })
            addView(controls, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) })
            addView(actions, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) })
        }
        panelTitle = title
        panelLyric = lyric
        panelToggle = toggle
        panelView = panel

        // 先量高再定位：宠物在下半屏面板开在上方，反之开在下方
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(panelW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val panelH = panel.measuredHeight
        val screenH = resources.displayMetrics.heightPixels
        val petCenterX = petLp.x + windowPx() / 2
        val lp = WindowManager.LayoutParams(
            panelW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (petCenterX - panelW / 2)
                .coerceIn(dp(8), (screenW - panelW - dp(8)).coerceAtLeast(dp(8)))
            y = if (petLp.y + windowPx() / 2 > screenH / 2) {
                (petLp.y - panelH - dp(10)).coerceAtLeast(dp(8))
            } else {
                (petLp.y + windowPx() + dp(10))
                    .coerceAtMost((screenH - panelH - dp(8)).coerceAtLeast(dp(8)))
            }
        }
        panelParams = lp
        try {
            wm.addView(panel, lp)
            panelOpen = true
            lastPanelText = ""
            refreshState(force = true)
        } catch (e: Exception) {
            panelView = null
            panelOpen = false
        }
    }

    private fun closePanel(reDock: Boolean = true) {
        val view = panelView
        panelView = null
        panelParams = null
        panelTitle = null
        panelLyric = null
        panelToggle = null
        val wasOpen = panelOpen
        panelOpen = false
        if (view != null) {
            try {
                windowManager?.removeView(view)
            } catch (e: Exception) { /* 已被系统移除时忽略 */ }
        }
        if (wasOpen && reDock && expandedFromDock) {
            expandedFromDock = false
            val side = store().petOverlayDockSide
            if (side >= 0) dock(side)
        }
    }

    private fun openApp() {
        closePanel()
        try {
            startActivity(
                Intent(this, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
            )
        } catch (e: Exception) { /* 后台启动被拒时静默 */ }
    }

    // ---------- 状态动画 ----------

    private fun refreshState(force: Boolean = false) {
        if (rootView == null) return
        // 经隐私门取快照：上锁后宠物面板不露歌名歌词
        val snap = NowPlayingBridge.loadSnapshot(this)
        val playing = snap?.isPlaying == true
        val newMode = if (playing) PetMode.PLAYING else PetMode.SLEEPING
        val trackKey = snap?.trackKey ?: ""
        if (trackKey.isNotBlank() && lastTrackKey.isNotBlank() &&
            trackKey != lastTrackKey
        ) {
            startWiggle()
        }
        if (trackKey.isNotBlank()) lastTrackKey = trackKey
        if (force || newMode != mode) {
            mode = newMode
            restartLoop()
        }
        if (panelOpen) refreshPanel(snap, playing)
    }

    private fun refreshPanel(snap: NowPlayingSnapshot?, playing: Boolean) {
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
        val key = "$title|$lyric|$playing"
        if (key == lastPanelText) return
        lastPanelText = key
        panelTitle?.text = title
        panelLyric?.text = lyric
        panelToggle?.text = if (playing) "暂停" else "播放"
        panelToggle?.contentDescription = if (playing) "暂停" else "播放"
    }

    /**
     * 状态循环动画：播放蹦跳 / 睡觉呼吸+Zzz。
     * 动效强度 0 静止（睡觉只留 Zzz 标识），1 幅度减半放慢。
     */
    private fun restartLoop() {
        loopAnimator?.cancel()
        loopAnimator = null
        val pet = petView ?: return
        val zzz = zzzView
        pet.translationY = 0f
        pet.scaleX = 1f
        pet.scaleY = 1f
        if (wiggleAnimator?.isRunning != true) pet.rotation = 0f
        val intensity = try {
            store().motionIntensity
        } catch (e: Exception) {
            2
        }
        zzz?.visibility = if (mode == PetMode.SLEEPING) View.VISIBLE else View.GONE
        if (intensity <= 0) {
            zzz?.alpha = 0.9f
            zzz?.translationY = 0f
            return
        }
        val amp = if (intensity == 1) 0.5f else 1f
        val duration = when {
            mode == PetMode.PLAYING && intensity == 1 -> 760L
            mode == PetMode.PLAYING -> 540L
            intensity == 1 -> 3600L
            else -> 2600L
        }
        loopAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            addUpdateListener { anim ->
                val phase = anim.animatedValue as Float
                val wave = sin(phase * Math.PI * 2).toFloat()
                when (mode) {
                    PetMode.PLAYING -> {
                        // 蹦跳：上跳时拉长、落地时压扁
                        val hop = abs(wave)
                        pet.translationY = -dp(11) * amp * hop
                        pet.scaleY = 1f + 0.07f * amp * wave
                        pet.scaleX = 1f - 0.05f * amp * wave
                    }
                    PetMode.SLEEPING -> {
                        // 睡觉：缓慢呼吸 + Zzz 上浮淡入淡出
                        val breath = 1f + 0.035f * amp * wave
                        pet.scaleX = breath
                        pet.scaleY = breath
                        pet.translationY = dp(2) * amp * wave
                        zzz?.alpha = 0.35f + 0.55f * abs(wave)
                        zzz?.translationY = -dp(6) * amp * phase
                    }
                }
            }
            start()
        }
    }

    /** 切歌扭动：左右摇摆衰减 + 放大一跳，扭完回当前状态循环。 */
    private fun startWiggle() {
        val pet = petView ?: return
        val intensity = try {
            store().motionIntensity
        } catch (e: Exception) {
            2
        }
        if (intensity <= 0) return
        val amp = if (intensity == 1) 0.5f else 1f
        wiggleAnimator?.cancel()
        wiggleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 680
            addUpdateListener { anim ->
                val phase = anim.animatedValue as Float
                val decay = 1f - phase
                pet.rotation =
                    (sin(phase * Math.PI * 5) * 14 * amp * decay).toFloat()
                val pop = 1f + 0.12f * amp * sin(phase * Math.PI).toFloat()
                pet.scaleX = pop
                pet.scaleY = pop
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    pet.rotation = 0f
                    restartLoop()
                }

                override fun onAnimationCancel(animation: Animator) {
                    pet.rotation = 0f
                }
            })
            start()
        }
    }

    private fun removeWindow() {
        val view = rootView ?: return
        rootView = null
        petView = null
        zzzView = null
        params = null
        try {
            windowManager?.removeView(view)
        } catch (e: Exception) { /* 已被系统移除时忽略 */ }
    }

    companion object {
        private const val CHANNEL_ID = "pet_overlay"
        private const val NOTIFICATION_ID = 4202
        private const val POLL_ACTIVE_MS = 600L
        private const val POLL_IDLE_MS = 2_500L
        private const val LONG_PRESS_MS = 550L
        private const val DOCK_ALPHA = 0.88f
        const val ACTION_STOP = "com.xthlove.flymemusic.pet.STOP"
        const val ACTION_REFRESH = "com.xthlove.flymemusic.pet.REFRESH"

        @Volatile var isRunning: Boolean = false
            private set

        fun canDraw(context: Context): Boolean =
            Settings.canDrawOverlays(context)

        /** 无权限返回 false（调用方走引导），不抛异常。 */
        fun start(context: Context): Boolean {
            if (!canDraw(context)) return false
            return try {
                ContextCompat.startForegroundService(
                    context, Intent(context, PetOverlayService::class.java),
                )
                true
            } catch (e: Exception) {
                false
            }
        }

        /** 设置改动后让运行中的宠物立即重建；未运行则无事发生。 */
        fun refresh(context: Context) {
            if (!isRunning) return
            try {
                context.startService(
                    Intent(context, PetOverlayService::class.java)
                        .setAction(ACTION_REFRESH),
                )
            } catch (e: Exception) { /* 服务不在时忽略 */ }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, PetOverlayService::class.java))
            } catch (e: Exception) { /* 忽略 */ }
        }
    }
}
