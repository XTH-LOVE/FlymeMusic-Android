package com.xthlove.flymemusic.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.data.HumAnalysis
import com.xthlove.flymemusic.data.HumProfile
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private const val HUM_SAMPLE_RATE = 44_100
private const val HUM_MAX_SEC = 15

/**
 * 18 哼唱找歌单。
 *
 * 限制明说：本 App 没有哼唱识别接口——听歌识曲的 AudD 只认
 * 原曲指纹，哼唱旋律认不了；免 Key 的哼唱识别服务也不存在。
 * 因此这里不假装识别出歌名：本地自相关提取音高轮廓/音域/
 * 节奏特征，再结合用户描述（风格/心情/年代）映射成搜索词，
 * 用现有音源真实搜索出同风格歌单，可播放、可存为歌单。
 */
@Composable
fun HumPlaylistPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var recording by remember { mutableStateOf(false) }
    var recordSec by remember { mutableIntStateOf(0) }
    var levels by remember { mutableStateOf<List<Float>>(emptyList()) }
    var profile by remember { mutableStateOf<HumProfile?>(null) }
    var analyzing by remember { mutableStateOf(false) }
    var description by remember { mutableStateOf("") }
    var mood by remember { mutableStateOf("") }
    var generating by remember { mutableStateOf(false) }
    var playlist by remember { mutableStateOf<List<Track>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var recordJob by remember { mutableStateOf<Job?>(null) }
    val stopRequested = remember { java.util.concurrent.atomic.AtomicBoolean(false) }

    DisposableEffect(Unit) {
        onDispose {
            stopRequested.set(true)
            recordJob?.cancel()
        }
    }

    fun startRecording() {
        if (recording) return
        vm.player.pause()
        profile = null; playlist = emptyList(); message = null
        levels = emptyList(); recordSec = 0
        stopRequested.set(false)
        recording = true
        recordJob = scope.launch {
            val pcm = ByteArrayOutputStream()
            try {
                withContext(Dispatchers.IO) {
                    val minBuf = AudioRecord.getMinBufferSize(
                        HUM_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                    )
                    val recorder = AudioRecord(
                        MediaRecorder.AudioSource.MIC, HUM_SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        max(minBuf, HUM_SAMPLE_RATE),
                    )
                    try {
                        recorder.startRecording()
                        val buffer = ShortArray(HUM_SAMPLE_RATE / 10)
                        val startedAt = System.currentTimeMillis()
                        while (!stopRequested.get()) {
                            val read = recorder.read(buffer, 0, buffer.size)
                            if (read <= 0) continue
                            var sumSq = 0.0
                            for (i in 0 until read) {
                                val v = buffer[i]
                                pcm.write(v.toInt() and 0xFF)
                                pcm.write((v.toInt() shr 8) and 0xFF)
                                sumSq += (v / 32768.0) * (v / 32768.0)
                            }
                            val rms = sqrt(sumSq / read).toFloat()
                            val elapsed = ((System.currentTimeMillis() - startedAt) / 1000).toInt()
                            withContext(Dispatchers.Main) {
                                levels = (levels + rms).takeLast(120)
                                recordSec = elapsed
                            }
                            if (elapsed >= HUM_MAX_SEC) break
                        }
                    } finally {
                        try { recorder.stop() } catch (_: Exception) { }
                        recorder.release()
                    }
                }
                recording = false
                analyzing = true
                val bytes = pcm.toByteArray()
                val samples = ShortArray(bytes.size / 2) { i ->
                    ((bytes[i * 2 + 1].toInt() shl 8) or (bytes[i * 2].toInt() and 0xFF)).toShort()
                }
                profile = withContext(Dispatchers.Default) {
                    HumAnalysis.analyze(samples, HUM_SAMPLE_RATE)
                }
                if (profile == null) message = "录音太短，哼满 3 秒以上再停"
            } catch (e: Exception) {
                recording = false
                message = "录音失败：${e.message ?: "麦克风不可用"}"
            } finally {
                analyzing = false
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) startRecording()
        else {
            message = "需要麦克风权限才能录哼唱。"
            vm.toastWithAction("麦克风权限未开启", "去系统设置") {
                openAppSettings(context)
            }
        }
    }

    fun generate() {
        if (generating) return
        val keywords = mutableListOf<String>()
        profile?.keywords?.forEach { keywords += it.second }
        if (description.isNotBlank()) keywords += description.trim()
        if (mood.isNotBlank()) keywords += mood
        if (keywords.isEmpty()) {
            message = "先哼一段，或写一句描述/选个心情，再生成歌单"
            return
        }
        generating = true; message = null
        scope.launch {
            try {
                playlist = searchKeywordQueue(vm, keywords.distinct(), perGroup = 8, total = 24)
                if (playlist.isEmpty()) message = "没搜到合适的歌，换个描述再试"
            } catch (e: Exception) {
                message = e.message ?: "生成失败"
            } finally {
                generating = false
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "哼唱找歌单")
            CreativeNote(
                "先说清楚：这里没有哼唱识别接口，认不出你哼的是哪首歌。"
                    + "它只在本地分析音高轮廓和节奏，找风格相近的歌组一张单。",
            )
            Spacer(Modifier.height(16.dp))

            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    // 录音波形（真实电平）
                    Canvas(
                        Modifier.fillMaxWidth().height(72.dp)
                            .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                            .background(c.inset),
                    ) {
                        val midY = size.height / 2
                        if (levels.isEmpty()) {
                            drawLine(
                                Color(0xFF9CA3AF), Offset(0f, midY),
                                Offset(size.width, midY), 2f,
                            )
                        } else {
                            val barW = size.width / 120f
                            levels.forEachIndexed { i, level ->
                                val amp = (level * 3.2f).coerceIn(0.02f, 1f) * midY * 0.92f
                                drawLine(
                                    color = if (recording) Color(0xFFE0657A) else Color(0xFF7C5CFC),
                                    start = Offset(i * barW + barW / 2, midY - amp),
                                    end = Offset(i * barW + barW / 2, midY + amp),
                                    strokeWidth = max(2f, barW * 0.6f),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        InkPillButton(
                            when {
                                recording -> "停止 · ${recordSec}s"
                                analyzing -> "分析中…"
                                profile != null -> "重新哼一段"
                                else -> "开始哼唱"
                            },
                        ) {
                            when {
                                recording -> stopRequested.set(true)
                                analyzing -> Unit
                                ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.RECORD_AUDIO,
                                ) == PackageManager.PERMISSION_GRANTED -> startRecording()
                                else -> scope.launch {
                                    if (vm.confirmSystemFirstUse(
                                            SystemGates.RECORD_AUDIO)
                                    ) {
                                        permissionLauncher.launch(
                                            Manifest.permission.RECORD_AUDIO)
                                    } else vm.toast(
                                        systemGateDeclinedText(
                                            SystemGates.RECORD_AUDIO))
                                }
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "哼 5–15 秒副歌部分效果最好",
                            style = FlymeType.micro, color = c.ink3,
                        )
                    }
                }
            }

            profile?.let { p ->
                Spacer(Modifier.height(12.dp))
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        CreativeSectionTitle("音高轮廓", "本地自相关提取")
                        Spacer(Modifier.height(8.dp))
                        PitchContour(p)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            p.summary, style = FlymeType.caption, color = c.ink,
                        )
                        Text(
                            buildString {
                                append("有声帧 ${(p.voicedRatio * 100).toInt()}%")
                                if (p.medianFreqHz > 0) {
                                    append(" · 中位音高 ${p.medianFreqHz.toInt()}Hz")
                                }
                                append(" · 约 ${p.noteCount} 个音符段")
                                p.bpm?.let { append(" · 节奏约 ${it.toInt()} BPM") }
                            },
                            style = FlymeType.micro, color = c.ink2,
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            CreativeSectionTitle("补充描述", "可选，帮歌单更准")
            Spacer(Modifier.height(8.dp))
            CreativeTextField(
                value = description,
                placeholder = "例如：老歌 / 女声 / 吉他弹唱 / 粤语",
                modifier = Modifier.fillMaxWidth(),
            ) { description = it }
            Spacer(Modifier.height(10.dp))
            Row {
                listOf("治愈", "伤感", "热血", "安静", "怀旧").forEach { m ->
                    val selected = mood == m
                    Box(
                        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(if (selected) c.ink else c.inset)
                            .flymeClickable(
                                "心情 $m", selected = if (selected) true else null,
                            ) { mood = if (selected) "" else m }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(
                            m, style = FlymeType.caption,
                            color = if (selected) {
                                if (c.dark) Color(0xFF111114) else Color.White
                            } else c.ink,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
            }

            Spacer(Modifier.height(16.dp))
            InkPillButton(if (generating) "生成中…" else "生成同风格歌单") { generate() }
            if (message != null) {
                Spacer(Modifier.height(10.dp))
                Text(friendlyErrorMessage(message), style = FlymeType.caption, color = c.warn)
            }

            if (playlist.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        CreativeSectionTitle("同风格歌单", "${playlist.size} 首 · 真实搜索结果")
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.inset)
                            .flymeClickable("存为我的歌单") {
                                val created = vm.store.createPlaylist("哼唱同风格")
                                playlist.forEach { vm.store.addToPlaylist(created.id, it) }
                                vm.toast("已存为歌单「哼唱同风格」")
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text("存为歌单", style = FlymeType.caption, color = c.ink)
                    }
                }
                Spacer(Modifier.height(8.dp))
                TrackListCard(vm, playlist)
            }
        }
    }
}

/** 音高轮廓曲线：横轴时间，纵轴半音（相对中位音高）。 */
@Composable
private fun PitchContour(profile: HumProfile) {
    val c = LocalFlyme.current
    val voiced = profile.points.filter { it.freqHz > 0f }
    Canvas(
        Modifier.fillMaxWidth().height(96.dp)
            .clip(RoundedCornerShape(FlymeTokens.radiusInner))
            .background(c.inset),
    ) {
        if (voiced.size < 2 || profile.durationMs <= 0) return@Canvas
        val median = max(profile.medianFreqHz, 1f)
        fun semi(f: Float) = (12 * ln(f / median) / ln(2.0)).toFloat()
        val range = max(profile.rangeSemitones / 2 + 2f, 4f)
        var prev: Offset? = null
        var prevTime = -1L
        for (p in profile.points) {
            if (p.freqHz <= 0f) { prev = null; continue }
            val x = p.timeMs.toFloat() / profile.durationMs * size.width
            val y = size.height / 2 - semi(p.freqHz) / range * (size.height / 2 * 0.88f)
            val cur = Offset(x, y.coerceIn(4f, size.height - 4f))
            val before = prev
            if (before != null && p.timeMs - prevTime <= 120L) {
                drawLine(Color(0xFF7C5CFC), before, cur, 2.5f)
            }
            drawCircle(Color(0xFF7C5CFC), 2.2f, cur)
            prev = cur; prevTime = p.timeMs
        }
        // 中位音高参考线
        drawLine(
            Color(0xFF9CA3AF).copy(alpha = 0.6f),
            Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1f,
        )
    }
}
