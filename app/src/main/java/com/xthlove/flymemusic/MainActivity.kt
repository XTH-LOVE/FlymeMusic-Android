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
            } catch (_: Exception) { /* 写日志失败不掩盖原崩溃 */ }
            prev?.uncaughtException(thread, e)
        }
    }

    fun read(ctx: Context): String? = try {
        val f = file(ctx)
        if (f.exists()) f.readText().takeIf { it.isNotBlank() } else null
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
     * 前台耳机键分发（第三批A 耳机多击）：开关开启时
     * HEADSETHOOK/PLAY_PAUSE 交 HeadsetTapBus 结算并消费；
     * 其余按键（含音量/明确的媒体指令）走系统默认。
     * 后台路径见 PlaybackService 的 MediaSession 回调。
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (HeadsetTapBus.onMediaKey(event.keyCode, event.action)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLog.install(applicationContext)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val crash = CrashLog.read(this)
        setContent {
            AppRoot()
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
