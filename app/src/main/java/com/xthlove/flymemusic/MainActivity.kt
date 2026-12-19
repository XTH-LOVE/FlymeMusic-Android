package com.xthlove.flymemusic

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.player.HeadsetTapBus
import com.xthlove.flymemusic.ui.AppRoot
import com.xthlove.flymemusic.ui.MvPipState
import com.xthlove.flymemusic.widget.WidgetLaunch
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 全局崩溃捕获：写日志到私有目录，下次启动弹窗可复制，方便定位闪退。 */
object CrashLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "crash.log")

    fun install(ctx: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                file(ctx).writeText(
                    "Flyme Music 崩溃日志 $time\n线程: ${thread.name}\n" +
                        "设备: ${Build.MANUFACTURER} ${Build.MODEL} Android ${Build.VERSION.RELEASE}\n\n$sw"
                )
                // 堆栈与主题相关：同步打标，下次启动自动回默认
                // 主题 + 安全模式（见 ui/ThemeGuard.kt）
                com.xthlove.flymemusic.ui.ThemeGuard.noteCrash(ctx, sw.toString())
            } catch (_: Exception) { /* 写日志失败不掩盖原崩溃 */ }
            prev?.uncaughtException(thread, e)
        }
    }

    fun read(ctx: Context): String? = try {
        val f = file(ctx)
        com.xthlove.flymemusic.data.BoundedIo
            .readFileTextCapped(f, 256 * 1024)
            ?.takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }

    fun clear(ctx: Context) { try { file(ctx).delete() } catch (_: Exception) {} }

    /** 一键分享崩溃日志到邮箱/任意应用（纯文本，不含账号信息）。 */
    fun share(ctx: Context, log: String) {
        try {
            val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_SUBJECT, "Flyme Music 崩溃日志")
                putExtra(android.content.Intent.EXTRA_TEXT, log)
            }
            ctx.startActivity(
                android.content.Intent.createChooser(intent, "分享崩溃日志")
            )
        } catch (e: Exception) {
            Toast.makeText(ctx, "没有可用的分享应用", Toast.LENGTH_SHORT).show()
        }
    }
}

class MainActivity : ComponentActivity() {

    /**
     * 界面语言注入：attachBaseContext 阶段按已存语言包装 Context，
     * stringResource 随之走 values-en / values-zh-rTW（默认简体中文）。
     * 语言页切换后 recreate() 重走这里。未资源化文案回落中文。
     */
    override fun attachBaseContext(newBase: Context) {
        val language = com.xthlove.flymemusic.data.AppLocale
            .storedLanguage(newBase)
        super.attachBaseContext(
            com.xthlove.flymemusic.data.AppLocale.wrap(newBase, language),
        )
    }
    /** 待处理的深链（一起听/歌曲/歌单），AppRoot 消费后清空。 */
    private val pendingDeepLink = mutableStateOf<String?>(null)

    /** MV 播放中按 Home/切应用：自动进画中画小窗继续看。 */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (MvPipState.isMvPlaying) {
            MvPipState.enterPip(this)
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration,
    ) {
        super.onPictureInPictureModeChanged(
            isInPictureInPictureMode, newConfig,
        )
        MvPipState.setInPip(isInPictureInPictureMode)
    }

    /** PiP 小窗遥控按钮（播放/暂停、下一首）广播接收。 */
    private val pipReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(
            context: Context?, intent: android.content.Intent?,
        ) {
            when (intent?.action) {
                MvPipState.ACTION_PIP_TOGGLE -> {
                    val exo = MvPipState.activeExo ?: return
                    if (exo.isPlaying) exo.pause() else exo.play()
                }
                MvPipState.ACTION_PIP_NEXT -> MvPipState.onNext?.invoke()
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureDeepLink(intent)
        handleWidgetIntent(intent)
    }

    /**
     * 捕获深链（一起听/歌曲/歌单/Magic Link 登录回调）并把 data
     * 从 intent 里摘掉：登录回调 fragment 带 access/refresh token，
     * 不能留在 intent 里被重建/恢复重复投递，也避免令牌长期挂在
     * 系统 intent 记录里；其余 extra（小组件落页）原样保留。
     * 解析与存会话在 AppRoot -> AccountSyncManager.handleAuthCallback。
     */
    private fun captureDeepLink(intent: android.content.Intent?) {
        val data = intent?.dataString?.takeIf { it.isNotBlank() } ?: return
        pendingDeepLink.value = data
        setIntent(android.content.Intent(intent).setData(null))
    }

    /**
     * 前台耳机键分发（第三批A 耳机多击）：开关开启时
     * HEADSETHOOK/PLAY_PAUSE 交 HeadsetTapBus 结算并消费；
     * 其余按键（含音量/明确的媒体指令）走系统默认。
     * 后台路径见 PlaybackService 的 MediaSession 回调。
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (HeadsetTapBus.onMediaKey(event.keyCode, event.action, event.repeatCount)) return true
        return super.dispatchKeyEvent(event)
    }

    /** 小组件落页：冷启动与已在前台（SINGLE_TOP）两条路都消费 extra。 */
    private fun handleWidgetIntent(intent: android.content.Intent?) {
        val tab = intent?.getIntExtra(WidgetLaunch.EXTRA_TAB, -1) ?: -1
        if (tab in 0..3) WidgetLaunch.requestTab(tab)
    }

    /** 内存紧张时清图片内存缓存（磁盘缓存保留，回来不重下），防后台被杀。 */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            runCatching { coil.Coil.imageLoader(this).memoryCache?.clear() }
        }
    }

    override fun onStop() {
        super.onStop()
        // 正常切后台：清启动标记，系统回收进程后不误判崩溃循环
        // （真崩溃进程直接死亡，不会走到这里）
        com.xthlove.flymemusic.ui.ThemeGuard.noteCleanStop(this)
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(pipReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        runCatching { coil.Coil.imageLoader(this).memoryCache?.clear() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLog.install(applicationContext)
        super.onCreate(savedInstanceState)
        // 自动化任务闹钟兜底重排（开机接收器之外再加一层：
        // 厂商省电清掉闹钟后，下次打开 App 自动恢复排程）
        runCatching {
            com.xthlove.flymemusic.data.AutomationScheduler
                .rescheduleAll(applicationContext)
        }
        val pipFilter = android.content.IntentFilter().apply {
            addAction(MvPipState.ACTION_PIP_TOGGLE)
            addAction(MvPipState.ACTION_PIP_NEXT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(
                pipReceiver, pipFilter, Context.RECEIVER_NOT_EXPORTED,
            )
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(pipReceiver, pipFilter)
        }
        // 清旧版预埋的滞留落页请求，再消费本次小组件 extra
        WidgetLaunch.clearStaleRequest(applicationContext)
        handleWidgetIntent(intent)
        enableEdgeToEdge()
        // 通知权限不在开机/同意后直弹：延后到真正需要通知的功能
        // （播放/下载/歌手提醒）首次触发时再走系统功能确认（见 AppRoot）。
        val crash = CrashLog.read(this)
        // 主题自愈判定（setContent 前）：上次启动没走到主页 /
        // 上次崩溃与主题相关 → 回默认空气主题 + 本次安全模式。
        // 配置变化重建（savedInstanceState 非空）不判定。
        com.xthlove.flymemusic.ui.ThemeGuard.beginLaunch(
            this, crash, isRecreate = savedInstanceState != null,
        )
        captureDeepLink(intent)
        setContent {
            val deepLink by pendingDeepLink
            AppRoot(
                deepLink = deepLink,
                onDeepLinkConsumed = { pendingDeepLink.value = null },
            )
            var showCrash by remember { mutableStateOf(crash != null) }
            if (showCrash && crash != null) {
                AlertDialog(
                    onDismissRequest = { showCrash = false; CrashLog.clear(this@MainActivity) },
                    title = { Text("上次闪退日志") },
                    text = {
                        Column {
                            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                                Text(crash)
                            }
                            TextButton(onClick = {
                                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("crash", crash))
                                Toast.makeText(this@MainActivity, "崩溃日志已复制", Toast.LENGTH_SHORT).show()
                            }) { Text("复制日志") }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            CrashLog.share(this@MainActivity, crash)
                        }) { Text("分享日志") }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            showCrash = false; CrashLog.clear(this@MainActivity)
                        }) { Text("知道了") }
                    },
                )
            }
        }
    }
}
