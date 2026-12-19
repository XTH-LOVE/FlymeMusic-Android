package com.xthlove.flymemusic.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.data.RecognizeApi
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sqrt

private const val SAMPLE_RATE = 44_100
private const val MAX_RECORD_SEC = 12

/**
 * 听歌识曲：本地录音（波形/电平真实显示）+ AudD 识别。
 *
 * 限制如实说明：没有公开免 Key 的识别接口，识别需要用户自备
 * AudD token（官网可申请试用）。没填 token 时只能录音/试听/保存，
 * 页面明说，不假装识别成功。填了 token 后录音上传 AudD 识别，
 * 结果再在本 App 音源里搜索出可播放的歌。
 */
@Composable
fun RecognizePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val content = rememberContentStore()
    val scope = rememberCoroutineScope()
    val token by content.auddToken.collectAsState()
    var tokenInput by remember(token) { mutableStateOf(token) }

    var recording by remember { mutableStateOf(false) }
    var recordSec by remember { mutableIntStateOf(0) }
    var levels by remember { mutableStateOf<List<Float>>(emptyList()) }
    var wavFile by remember { mutableStateOf<File?>(null) }
    var recognizing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<RecognizeApi.Result?>(null) }
    var resultTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var micDenied by remember { mutableStateOf(false) }
    var recordJob by remember { mutableStateOf<Job?>(null) }
    // 阻塞读循环不响应协程取消，用标志位停录音
    val stopRequested = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            recordJob?.cancel()
            mediaPlayer?.release()
        }
    }

    fun stopRecording() {
        stopRequested.set(true)
    }

    fun startRecording() {
        if (recording) return
        // 录音前暂停正在播放的音乐，避免把自己的歌录进去
        vm.player.pause()
        mediaPlayer?.release(); mediaPlayer = null
        result = null; resultTracks = emptyList(); message = null
        levels = emptyList(); recordSec = 0
        stopRequested.set(false)
        recording = true
        recordJob = scope.launch {
            val pcm = ByteArrayOutputStream()
            try {
                withContext(Dispatchers.IO) {
                    val minBuf = AudioRecord.getMinBufferSize(
                        SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                    )
                    val recorder = AudioRecord(
                        MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        maxOf(minBuf, SAMPLE_RATE),
                    )
                    try {
                        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                            throw IllegalStateException("麦克风初始化失败")
                        }
                        recorder.startRecording()
                        val buffer = ShortArray(2048)
                        val startedAt = System.currentTimeMillis()
                        var lastSec = -1
                        while (true) {
                            val read = recorder.read(buffer, 0, buffer.size)
                            if (read <= 0) break
                            var sumSq = 0.0
                            for (i in 0 until read) {
                                val s = buffer[i]
                                sumSq += s.toDouble() * s
                                pcm.write(s.toInt() and 0xFF)
                                pcm.write((s.toInt() shr 8) and 0xFF)
                            }
                            val rms = sqrt(sumSq / read) / 32768.0
                            val elapsed = (System.currentTimeMillis() - startedAt) / 1000
                            withContext(Dispatchers.Main) {
                                levels = (levels + rms.toFloat().coerceIn(0f, 1f))
                                    .takeLast(48)
                                if (elapsed.toInt() != lastSec) {
                                    lastSec = elapsed.toInt()
                                    recordSec = lastSec
                                }
                            }
                            if (elapsed >= MAX_RECORD_SEC || stopRequested.get()) break
                        }
                    } finally {
                        try { recorder.stop() } catch (e: Exception) { }
                        recorder.release()
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 用户手动停止：用已录到的部分
            } catch (e: Exception) {
                message = humanizeUserMessage(e.message, "录音失败，麦克风不可用")
            }
            recording = false
            val bytes = pcm.toByteArray()
            if (bytes.size > SAMPLE_RATE) { // 至少约 0.5 秒
                val file = File(context.cacheDir, "recognize.wav")
                withContext(Dispatchers.IO) { writeWav(file, bytes) }
                wavFile = file
                if (message == null) {
                    message = if (token.isBlank()) {
                        "录音完成。还没填识曲密钥，暂时无法识别（见下方说明），可以先试听或保存录音。"
                    } else {
                        "录音完成，点「开始识别」上传到识曲服务识别。"
                    }
                }
            } else if (message == null) {
                message = "录音太短，靠近音源再录一次（建议 5 秒以上）。"
                wavFile = null
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) { micDenied = false; startRecording() }
        else {
            micDenied = true
            message = "需要麦克风权限才能听歌识曲。"
        }
    }

    fun onRecordClick() {
        if (recording) {
            stopRecording()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        scope.launch {
            if (vm.confirmSystemFirstUse(SystemGates.RECORD_AUDIO, granted)) {
                if (granted) startRecording()
                else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            } else message = systemGateDeclinedText(SystemGates.RECORD_AUDIO)
        }
    }

    fun recognize() {
        val file = wavFile ?: return
        if (token.isBlank()) {
            message = "还没有填识曲密钥。主流音乐平台没有公开免费的识别接口，" +
                "填入识曲密钥后才能识别（下方可申请试用）。"
            return
        }
        recognizing = true
        message = null
        scope.launch {
            try {
                val r = RecognizeApi.recognize(file, token)
                if (r == null) {
                    result = null; resultTracks = emptyList()
                    message = "没识别出来，靠近音源、录长一点再试。"
                } else {
                    result = r
                    resultTracks = try {
                        vm.gd.search("netease", "${r.title} ${r.artist}".trim())
                    } catch (e: Exception) { emptyList() }
                    if (resultTracks.isEmpty()) {
                        message = "识别到了，但本 App 音源里没搜到可播放的版本。"
                    }
                }
            } catch (e: Exception) {
                message = humanizeUserMessage(e.message, "识别失败，稍后再试")
            }
            recognizing = false
        }
    }

    val saveWavLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/wav"),
    ) { uri ->
        val file = wavFile
        if (uri != null && file != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                }
                vm.toast("录音已保存")
            } catch (e: Exception) {
                vm.toast("保存失败：${e.message ?: "无法写入"}")
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "听歌识曲")
            FlymeCard(Modifier.fillMaxWidth(), radius = 28) {
                Column(
                    Modifier.fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // 实时电平波形
                    val ink = c.ink
                    val emerald = c.emerald
                    Canvas(Modifier.fillMaxWidth().height(72.dp)) {
                        val bars = 48
                        val barW = size.width / bars
                        for (i in 0 until bars) {
                            val level = levels.getOrNull(
                                levels.size - bars + i,
                            )?.coerceIn(0.03f, 1f) ?: 0.03f
                            val h = size.height * (0.08f + 0.92f * level)
                            drawRoundRect(
                                color = if (recording) emerald else ink.copy(alpha = 0.35f),
                                topLeft = Offset(i * barW + barW * 0.2f, (size.height - h) / 2),
                                size = Size(barW * 0.6f, h),
                                cornerRadius = CornerRadius(barW * 0.3f, barW * 0.3f),
                            )
                        }
                    }
                    if (token.isBlank() && !recording) {
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "先说清：识别需要你自己的识曲密钥（下方可申请试用并保存）。" +
                                "没填密钥时可以录音、试听和保存，但暂时识别不了歌名。",
                            style = FlymeType.caption, color = c.warn,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        when {
                            recording -> "正在听… ${recordSec}s / ${MAX_RECORD_SEC}s，点按钮停止"
                            wavFile != null -> "录音完成（约 ${recordSec}s）"
                            else -> "把手机靠近正在播放的音乐，点按钮开始听"
                        },
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(20.dp))
                    Box(
                        Modifier.size(76.dp)
                            .flymeClickable(if (recording) "停止录音" else "开始录音") {
                                onRecordClick()
                            }
                            .clip(CircleShape)
                            .background(if (recording) c.warn else c.ink),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (recording) Icons.Outlined.Stop else Icons.Outlined.Mic,
                            if (recording) "停止录音" else "开始录音",
                            tint = if (c.dark && !recording) Color(0xFF111114) else Color.White,
                            modifier = Modifier.size(34.dp),
                        )
                    }
                    if (message != null) {
                        Spacer(Modifier.height(16.dp))
                        Text(message!!, style = FlymeType.caption, color = c.ink2)
                    }
                    if (micDenied) {
                        Spacer(Modifier.height(10.dp))
                        PermissionSettingsButton("去系统设置允许麦克风")
                    }
                    if (wavFile != null && !recording) {
                        Spacer(Modifier.height(18.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            InkPillButton(if (recognizing) "识别中…" else "开始识别") {
                                if (!recognizing) recognize()
                            }
                            Box(
                                Modifier.minTouchTarget()
                                    .flymeClickable("试听录音") {
                                        try {
                                            mediaPlayer?.release()
                                            mediaPlayer = MediaPlayer().apply {
                                                setDataSource(wavFile!!.absolutePath)
                                                prepare()
                                                start()
                                            }
                                        } catch (e: Exception) {
                                            vm.toast("录音试听失败")
                                        }
                                    }
                                    .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                    .background(c.inset)
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.PlayArrow, null, tint = c.ink,
                                        modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("试听", style = FlymeType.body,
                                        fontWeight = FontWeight.SemiBold, color = c.ink)
                                }
                            }
                            Box(
                                Modifier.minTouchTarget()
                                    .flymeClickable("保存录音") {
                                        vm.launchAfterSystemConfirm(
                                            scope, SystemGates.STORAGE_FILES,
                                        ) { saveWavLauncher.launch("flyme-recording.wav") }
                                    }
                                    .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                    .background(c.inset)
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                            ) {
                                Text("保存录音", style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold, color = c.ink)
                            }
                        }
                    }
                }
            }
        }

        if (result != null) {
            item { SectionTitle("识别结果") }
            item {
                val r = result!!
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp)) {
                        Text(r.title, style = FlymeType.sheetTitle,
                            fontWeight = FontWeight.Bold, color = c.ink)
                        Text(
                            listOf(r.artist, r.album, r.releaseDate)
                                .filter { it.isNotBlank() }.joinToString(" · "),
                            style = FlymeType.caption, color = c.ink2,
                        )
                    }
                }
            }
            if (resultTracks.isNotEmpty()) {
                item { SectionTitle("在本 App 播放") }
                item { TrackListCard(vm, resultTracks) }
            }
        }

        item { SectionTitle("识别服务设置") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "主流音乐平台没有公开免费的识别接口，" +
                            "本功能使用第三方识曲服务，需要你自己的识曲密钥（官网可申请试用）。" +
                            "录音只在你点「开始识别」时上传，密钥只保存在本机。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(12.dp))
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(FlymeTokens.radiusInner))
                            .background(c.inset).padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        if (tokenInput.isEmpty()) {
                            Text("粘贴识曲密钥", style = FlymeType.caption, color = c.ink3)
                        }
                        BasicTextField(
                            value = tokenInput,
                            onValueChange = { tokenInput = it },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            textStyle = FlymeType.caption.copy(color = c.ink),
                            cursorBrush = SolidColor(c.ink),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        InkPillButton("保存密钥") {
                            content.setAuddToken(tokenInput)
                            vm.toast(if (tokenInput.isBlank()) "识曲密钥已清空" else "识曲密钥已保存")
                        }
                        Box(
                            Modifier.minTouchTarget()
                                .flymeClickable("去官网申请识曲密钥") {
                                    try {
                                        context.startActivity(
                                            Intent(
                                                Intent.ACTION_VIEW,
                                                Uri.parse("https://audd.io/"),
                                            )
                                        )
                                    } catch (e: Exception) {
                                        vm.toast("打不开浏览器，稍后再试")
                                    }
                                }
                                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(c.surface)
                                .border(0.5.dp, c.hairline, RoundedCornerShape(FlymeTokens.radiusChip))
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                        ) {
                            Text("去官网申请试用", style = FlymeType.body,
                                fontWeight = FontWeight.SemiBold, color = c.ink)
                        }
                    }
                    if (token.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text("已保存识曲密钥，录音后可直接识别。",
                            style = FlymeType.micro, color = c.emerald)
                    }
                }
            }
        }
    }
}

/** PCM16 单声道写 WAV 头。 */
private fun writeWav(file: File, pcm: ByteArray) {
    val byteRate = SAMPLE_RATE * 2
    FileOutputStream(file).use { out ->
        fun writeIntLE(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
        }
        fun writeShortLE(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
        }
        out.write("RIFF".toByteArray()); writeIntLE(36 + pcm.size)
        out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); writeIntLE(16)
        writeShortLE(1); writeShortLE(1) // PCM, mono
        writeIntLE(SAMPLE_RATE); writeIntLE(byteRate)
        writeShortLE(2); writeShortLE(16) // block align, bits
        out.write("data".toByteArray()); writeIntLE(pcm.size)
        out.write(pcm)
    }
}
