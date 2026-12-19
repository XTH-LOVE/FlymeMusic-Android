package com.xthlove.flymemusic.ui

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.Batch4AStore
import com.xthlove.flymemusic.data.FocusRecord
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.focusAutoNext
import com.xthlove.flymemusic.data.focusBreakMin
import com.xthlove.flymemusic.data.focusEndSound
import com.xthlove.flymemusic.data.focusEndVibrate
import com.xthlove.flymemusic.data.focusMusicStyle
import com.xthlove.flymemusic.data.focusPauseOnBreak
import com.xthlove.flymemusic.data.focusStats
import com.xthlove.flymemusic.data.focusTargetCycles
import com.xthlove.flymemusic.data.ambientMode
import com.xthlove.flymemusic.data.ambientVolume
import com.xthlove.flymemusic.data.focusNoiseMode
import com.xthlove.flymemusic.data.focusNoiseVolume
import com.xthlove.flymemusic.data.focusPlaylistId
import com.xthlove.flymemusic.data.focusWorkMin
import com.xthlove.flymemusic.player.AmbientMixer
import com.xthlove.flymemusic.player.AmbientMode
import com.xthlove.flymemusic.player.PlayMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 40. 专注模式番茄钟 + 纯音乐/白噪音：25/5 可调、轮次目标、专注期
 * 自动播真实纯音乐（音源搜索）或自选歌单/收藏，可叠加本地合成
 * 白噪音/粉红/棕噪音/雨声等（AmbientMixer，无音频素材）、阶段结束
 * 提示音 + 震动、专注记录本地统计。专注结束恢复原环境音设置。
 *
 * 如实限制：
 * - 计时在 App 进程内（[FocusSession] 单例，离开页面不断）；
 *   杀掉 App / 系统回收进程后计时停止，不会补响（没有前台服务/
 *   精确闹钟，接入需另加，见报告）。
 * - 专注音乐占用播放队列，期间临时切到列表循环，结束/放弃时
 *   恢复原来的播放模式。
 * - 震动用 VIBRATE 普通权限（已在 AndroidManifest 声明）；
 *   极少数 ROM 拦截时捕获异常并提示，提示音不受影响。
 */

private val FOCUS_STYLES = listOf(
    "piano" to "钢琴纯音乐",
    "light" to "轻音乐",
    "lofi" to "Lo-fi",
    "ambient" to "氛围纯音乐",
)

private fun focusQueries(style: String): List<String> = when (style) {
    "light" -> listOf("轻音乐 纯音乐", "治愈 轻音乐")
    "lofi" -> listOf("lofi 纯音乐", "lofi beats 纯音乐")
    "ambient" -> listOf("氛围 纯音乐", "环境音乐 纯音乐")
    else -> listOf("钢琴 纯音乐", "轻音乐 钢琴")
}

object FocusSession {
    enum class Phase { IDLE, FOCUS, BREAK, DONE }

    data class State(
        val phase: Phase = Phase.IDLE,
        val paused: Boolean = false,
        val remainSec: Long = 0,
        val totalSec: Long = 0,
        val cycle: Int = 0,
        val targetCycles: Int = 4,
        val workMin: Int = 25,
        val breakMin: Int = 5,
        val musicStyle: String = "piano",
        val musicLoading: Boolean = false,
        val musicError: String? = null,
        val tracksCount: Int = 0,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var tickerJob: Job? = null
    private var musicJob: Job? = null
    private var endAtMs = 0L
    private var remainMsWhenPaused = 0L
    private var focusStartedAt = 0L
    private var focusTracks: List<Track> = emptyList()
    private var loadedStyle: String = ""
    private var previousPlayMode: PlayMode? = null
    private var vibrateWarned = false

    fun start(vm: AppViewModel) {
        val s = _state.value
        if (s.phase == Phase.FOCUS || s.phase == Phase.BREAK) {
            if (s.paused) resume(vm)
            return
        }
        previousPlayMode = vm.player.state.value.playMode
        _state.value = State(
            phase = Phase.FOCUS,
            cycle = 1,
            targetCycles = vm.store.focusTargetCycles,
            workMin = vm.store.focusWorkMin,
            breakMin = vm.store.focusBreakMin,
            musicStyle = vm.store.focusMusicStyle,
            tracksCount = focusTracks.size,
        )
        beginFocus(vm)
    }

    private fun beginFocus(vm: AppViewModel) {
        val s = _state.value
        val totalSec = s.workMin * 60L
        focusStartedAt = System.currentTimeMillis()
        endAtMs = focusStartedAt + totalSec * 1000
        _state.value = s.copy(
            phase = Phase.FOCUS, paused = false,
            totalSec = totalSec, remainSec = totalSec, musicError = null,
        )
        startTicker(vm)
        applyNoise(vm)
        ensureMusic(vm)
    }

    /** 专注白噪音生效：覆盖当前环境音（不写 ambientMode 设置，结束恢复）。 */
    fun applyNoise(vm: AppViewModel) {
        val mode = AmbientMode.fromId(vm.store.focusNoiseMode)
        if (mode == AmbientMode.OFF) {
            restoreAmbient(vm)
        } else {
            AmbientMixer.setMode(mode, vm.store.focusNoiseVolume)
        }
    }

    /** 恢复用户原来的环境音设置。 */
    fun restoreAmbient(vm: AppViewModel) {
        AmbientMixer.setMode(
            AmbientMode.fromId(vm.store.ambientMode), vm.store.ambientVolume,
        )
    }

    private fun beginBreak(vm: AppViewModel) {
        val s = _state.value
        val totalSec = s.breakMin * 60L
        endAtMs = System.currentTimeMillis() + totalSec * 1000
        _state.value = s.copy(
            phase = Phase.BREAK, paused = false,
            totalSec = totalSec, remainSec = totalSec,
        )
        if (vm.store.focusPauseOnBreak) {
            vm.player.pause()
            AmbientMixer.setMode(AmbientMode.OFF, vm.store.focusNoiseVolume)
        }
        startTicker(vm)
    }

    private fun startTicker(vm: AppViewModel) {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                val remainMs = endAtMs - System.currentTimeMillis()
                if (remainMs <= 0) {
                    _state.value = _state.value.copy(remainSec = 0)
                    onPhaseComplete(vm, skipped = false)
                    break
                }
                _state.value = _state.value.copy(
                    remainSec = (remainMs + 999) / 1000,
                )
                delay(250)
            }
        }
    }

    fun pause(vm: AppViewModel) {
        val s = _state.value
        if ((s.phase != Phase.FOCUS && s.phase != Phase.BREAK) || s.paused) return
        remainMsWhenPaused = (endAtMs - System.currentTimeMillis()).coerceAtLeast(0)
        tickerJob?.cancel()
        _state.value = s.copy(paused = true, remainSec = (remainMsWhenPaused + 999) / 1000)
        vm.player.pause()
        AmbientMixer.setMode(AmbientMode.OFF, vm.store.focusNoiseVolume)
    }

    fun resume(vm: AppViewModel) {
        val s = _state.value
        if (!s.paused) return
        // 休息后手动开始下一轮时 remainMsWhenPaused 已设为整段专注时长
        if (s.phase == Phase.FOCUS && focusStartedAt == 0L) {
            focusStartedAt = System.currentTimeMillis()
        }
        endAtMs = System.currentTimeMillis() + remainMsWhenPaused
        _state.value = s.copy(paused = false)
        startTicker(vm)
        if (s.phase == Phase.FOCUS) {
            applyNoise(vm)
            ensureMusic(vm)
        }
    }

    /** 跳过当前阶段（专注跳过按未完成记录真实时长）。 */
    fun skipPhase(vm: AppViewModel) {
        val s = _state.value
        if (s.phase != Phase.FOCUS && s.phase != Phase.BREAK) return
        tickerJob?.cancel()
        onPhaseComplete(vm, skipped = true)
    }

    fun abandon(vm: AppViewModel) {
        val s = _state.value
        if (s.phase == Phase.FOCUS) recordFocus(vm, completed = false)
        tickerJob?.cancel()
        musicJob?.cancel()
        vm.player.pause()
        restoreAmbient(vm)
        restorePlayMode(vm)
        focusStartedAt = 0L
        _state.value = State(
            workMin = vm.store.focusWorkMin,
            breakMin = vm.store.focusBreakMin,
            targetCycles = vm.store.focusTargetCycles,
            musicStyle = vm.store.focusMusicStyle,
            tracksCount = focusTracks.size,
        )
    }

    private fun onPhaseComplete(vm: AppViewModel, skipped: Boolean) {
        val s = _state.value
        when (s.phase) {
            Phase.FOCUS -> {
                recordFocus(vm, completed = !skipped)
                alert(vm)
                if (s.cycle >= s.targetCycles) {
                    tickerJob?.cancel()
                    vm.player.pause()
                    restoreAmbient(vm)
                    restorePlayMode(vm)
                    focusStartedAt = 0L
                    _state.value = s.copy(
                        phase = Phase.DONE, paused = false, remainSec = 0,
                    )
                    vm.toast("专注完成，共 ${s.targetCycles} 轮")
                } else {
                    beginBreak(vm)
                    vm.toast("专注结束，休息 ${s.breakMin} 分钟")
                }
            }
            Phase.BREAK -> {
                alert(vm)
                val nextCycle = s.cycle + 1
                if (vm.store.focusAutoNext) {
                    _state.value = s.copy(cycle = nextCycle)
                    beginFocus(vm)
                    vm.toast("休息结束，开始第 $nextCycle 轮专注")
                } else {
                    // 停在下一轮专注的暂停态，等手动开始
                    focusStartedAt = 0L
                    remainMsWhenPaused = s.workMin * 60_000L
                    _state.value = s.copy(
                        phase = Phase.FOCUS, paused = true, cycle = nextCycle,
                        totalSec = s.workMin * 60L,
                        remainSec = s.workMin * 60L,
                    )
                    vm.toast("休息结束，点继续开始第 $nextCycle 轮")
                }
            }
            else -> Unit
        }
    }

    private fun recordFocus(vm: AppViewModel, completed: Boolean) {
        val s = _state.value
        val actualSec = if (completed) {
            s.totalSec
        } else {
            (s.totalSec - s.remainSec).coerceAtLeast(0)
        }
        if (actualSec < 60 && !completed) return // 不足 1 分钟的放弃不记
        val context: Application = vm.getApplication()
        Batch4AStore.get(context).addFocusRecord(
            FocusRecord(
                id = UUID.randomUUID().toString(),
                startedAt = if (focusStartedAt > 0) focusStartedAt
                else System.currentTimeMillis() - actualSec * 1000,
                plannedMin = s.workMin,
                actualSec = actualSec,
                completed = completed,
                musicStyle = s.musicStyle,
            ),
        )
    }

    private fun ensureMusic(vm: AppViewModel) {
        // 专注歌单来源：自选歌单/收藏优先；歌单为空或已删则回落风格搜索
        val playlistId = vm.store.focusPlaylistId
        if (playlistId.isNotBlank()) {
            val picked = if (playlistId == "favorites") {
                vm.store.favorites.value
            } else {
                vm.store.userPlaylists.value
                    .firstOrNull { it.id == playlistId }?.tracks ?: emptyList()
            }
            if (picked.isNotEmpty()) {
                val cacheKey = "playlist:$playlistId:${picked.size}:" +
                    (picked.firstOrNull()?.key ?: "")
                if (focusTracks.isEmpty() || loadedStyle != cacheKey) {
                    focusTracks = picked
                    loadedStyle = cacheKey
                    _state.value = _state.value.copy(
                        musicLoading = false, musicError = null,
                        tracksCount = picked.size,
                    )
                }
                val currentKey = vm.player.state.value.current?.key
                if (currentKey != null && focusTracks.any { it.key == currentKey }) {
                    if (!vm.player.state.value.isPlaying) vm.player.togglePlay()
                } else {
                    vm.player.setPlayMode(PlayMode.REPEAT_ALL)
                    vm.player.playQueue(focusTracks, 0)
                }
                return
            }
            _state.value = _state.value.copy(
                musicError = "选的专注歌单是空的或已删除，这轮改用风格搜索纯音乐",
            )
        }
        val style = _state.value.musicStyle
        if (focusTracks.isNotEmpty() && loadedStyle == style) {
            // 已有队列：当前曲在专注队列里就续播，否则重播队列
            val currentKey = vm.player.state.value.current?.key
            if (currentKey != null && focusTracks.any { it.key == currentKey }) {
                if (!vm.player.state.value.isPlaying) vm.player.togglePlay()
            } else {
                vm.player.setPlayMode(PlayMode.REPEAT_ALL)
                vm.player.playQueue(focusTracks, 0)
            }
            return
        }
        musicJob?.cancel()
        _state.value = _state.value.copy(musicLoading = true, musicError = null)
        musicJob = scope.launch {
            try {
                val preview = vm.ai.buildPlaylistPreview(
                    "专注纯音乐", "番茄钟专注配乐",
                    focusQueries(style), 20,
                )
                val tracks = preview.tracks
                    .filter { vm.store.isSourceEnabled(it.source) }
                if (tracks.isEmpty()) {
                    _state.value = _state.value.copy(
                        musicLoading = false,
                        musicError = "纯音乐没搜到，这轮先安静专注，检查网络后下一轮自动重试",
                    )
                    loadedStyle = ""
                } else {
                    focusTracks = tracks
                    loadedStyle = style
                    _state.value = _state.value.copy(
                        musicLoading = false, tracksCount = tracks.size,
                    )
                    // 只在仍处于专注期时开播，避免休息期被音乐打断
                    val now = _state.value
                    if (now.phase == Phase.FOCUS && !now.paused) {
                        vm.player.setPlayMode(PlayMode.REPEAT_ALL)
                        vm.player.playQueue(tracks, 0)
                    }
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    musicLoading = false,
                    musicError = "纯音乐搜索失败：${e.message ?: "网络异常"}，计时继续",
                )
                loadedStyle = ""
            }
        }
    }

    private fun restorePlayMode(vm: AppViewModel) {
        previousPlayMode?.let { vm.player.setPlayMode(it) }
        previousPlayMode = null
    }

    /** 阶段结束提示：提示音（ToneGenerator）+ 震动（VIBRATE 已在清单声明）。 */
    private fun alert(vm: AppViewModel) {
        val context: Application = vm.getApplication()
        if (vm.store.focusEndSound) {
            scope.launch {
                var tone: ToneGenerator? = null
                try {
                    tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
                    tone.startTone(ToneGenerator.TONE_PROP_BEEP, 700)
                    delay(800)
                } catch (_: Exception) {
                    // 提示音失败不影响计时
                } finally {
                    runCatching { tone?.release() }
                }
            }
        }
        if (vm.store.focusEndVibrate) {
            try {
                val vibrator: Vibrator? =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE)
                            as? VibratorManager)?.defaultVibrator
                    } else {
                        @Suppress("DEPRECATION")
                        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                    }
                vibrator?.vibrate(
                    VibrationEffect.createWaveform(
                        longArrayOf(0, 220, 120, 220), -1,
                    ),
                )
            } catch (_: SecurityException) {
                if (!vibrateWarned) {
                    vibrateWarned = true
                    vm.toast("震动被系统拦截，提示音已响")
                }
            } catch (_: Exception) {
                // 震动失败不影响计时
            }
        }
    }
}

@Composable
fun FocusModePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val store = remember { Batch4AStore.get(context) }
    val state by FocusSession.state.collectAsState()
    val records by store.focusRecords.collectAsState()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val playerState by vm.player.state.collectAsState()

    val workMin = remember(settingsVer) { vm.store.focusWorkMin }
    val breakMin = remember(settingsVer) { vm.store.focusBreakMin }
    val targetCycles = remember(settingsVer) { vm.store.focusTargetCycles }
    val musicStyle = remember(settingsVer) { vm.store.focusMusicStyle }
    val autoNext = remember(settingsVer) { vm.store.focusAutoNext }
    val pauseOnBreak = remember(settingsVer) { vm.store.focusPauseOnBreak }
    val endSound = remember(settingsVer) { vm.store.focusEndSound }
    val endVibrate = remember(settingsVer) { vm.store.focusEndVibrate }
    val noiseMode = remember(settingsVer) {
        AmbientMode.fromId(vm.store.focusNoiseMode)
    }
    var noiseVolume by remember(settingsVer) {
        mutableFloatStateOf(vm.store.focusNoiseVolume)
    }
    val focusPlaylistId = remember(settingsVer) { vm.store.focusPlaylistId }
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    var auditioning by remember { mutableStateOf(false) }
    // 试听离开页面即停（专注进行中由 FocusSession 接管，不在此停）
    DisposableEffect(Unit) {
        onDispose {
            if (auditioning && FocusSession.state.value.phase !=
                FocusSession.Phase.FOCUS
            ) {
                FocusSession.restoreAmbient(vm)
            }
        }
    }

    val running = state.phase == FocusSession.Phase.FOCUS ||
        state.phase == FocusSession.Phase.BREAK
    val stats = focusStats(records, System.currentTimeMillis())
    val progress = if (state.totalSec > 0) {
        1f - state.remainSec.toFloat() / state.totalSec.toFloat()
    } else {
        0f
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "专注模式")
            Text(
                "番茄钟配纯音乐/自选歌单，可叠加白噪音：专注时自动播，休息时停下来。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))

            FlymeCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        when (state.phase) {
                            FocusSession.Phase.IDLE -> "准备专注"
                            FocusSession.Phase.FOCUS ->
                                if (state.paused) "专注已暂停" else "专注中"
                            FocusSession.Phase.BREAK ->
                                if (state.paused) "休息已暂停" else "休息中"
                            FocusSession.Phase.DONE -> "全部完成"
                        } + if (running || state.phase == FocusSession.Phase.DONE) {
                            " · 第 ${state.cycle} / ${state.targetCycles} 轮"
                        } else {
                            ""
                        },
                        style = FlymeType.body,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.phase == FocusSession.Phase.BREAK) {
                            c.emerald
                        } else {
                            c.ink
                        },
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        if (running || state.phase == FocusSession.Phase.DONE) {
                            "%02d:%02d".format(
                                state.remainSec / 60, state.remainSec % 60,
                            )
                        } else {
                            "%02d:00".format(workMin)
                        },
                        fontSize = 64.sp, lineHeight = 72.sp,
                        fontWeight = FontWeight.Bold, color = c.ink,
                    )
                    Spacer(Modifier.height(12.dp))
                    Box(
                        Modifier.fillMaxWidth().height(8.dp)
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.inset),
                    ) {
                        Box(
                            Modifier.fillMaxWidth(progress.coerceIn(0f, 1f))
                                .height(8.dp).clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(
                                    if (state.phase == FocusSession.Phase.BREAK) {
                                        c.emerald
                                    } else {
                                        c.ink
                                    },
                                ),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    when {
                        state.musicLoading -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FlymeLoadingIndicator(
                                color = c.ink, modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "正在搜纯音乐…", style = FlymeType.caption, color = c.ink2,
                            )
                        }
                        state.musicError != null -> Text(
                            state.musicError!!,
                            style = FlymeType.caption, color = c.warn,
                        )
                        running && state.phase == FocusSession.Phase.FOCUS ->
                            SceneNote(
                                "专注音乐 ${state.tracksCount} 首循环中" +
                                    (playerState.current?.let {
                                        " · 正在播《${it.name}》"
                                    } ?: ""),
                            )
                        running -> SceneNote("休息一下，看看远处")
                        else -> SceneNote(
                            "开始后自动搜索并播放${
                                FOCUS_STYLES.firstOrNull { it.first == musicStyle }
                                    ?.second ?: "纯音乐"
                            }，占用当前播放队列",
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        when {
                            !running -> InkPillButton(
                                if (state.phase == FocusSession.Phase.DONE) {
                                    "再来一组"
                                } else {
                                    "开始专注"
                                },
                            ) { FocusSession.start(vm) }
                            state.paused -> InkPillButton("继续") {
                                FocusSession.resume(vm)
                            }
                            else -> InkPillButton("暂停") {
                                FocusSession.pause(vm)
                            }
                        }
                        if (running) {
                            SceneActionChip(Icons.Outlined.SkipNext, "跳过本段") {
                                FocusSession.skipPhase(vm)
                            }
                            SceneActionChip(Icons.Outlined.Stop, "结束") {
                                FocusSession.abandon(vm)
                                vm.toast("已结束专注")
                            }
                        }
                    }
                    if (running && !state.paused) {
                        Spacer(Modifier.height(10.dp))
                        SceneActionChip(Icons.Outlined.Pause, "暂停计时和音乐") {
                            FocusSession.pause(vm)
                        }
                    }
                    if (running && state.paused) {
                        Spacer(Modifier.height(10.dp))
                        SceneActionChip(Icons.Outlined.PlayArrow, "继续计时和音乐") {
                            FocusSession.resume(vm)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))

            if (!running) {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        SceneCardTitle("时长与轮次")
                        Spacer(Modifier.height(12.dp))
                        FocusStepper("专注时长", "$workMin 分钟") { delta ->
                            vm.store.focusWorkMin = workMin + delta * 5
                        }
                        FocusStepper("休息时长", "$breakMin 分钟") { delta ->
                            vm.store.focusBreakMin = breakMin + delta
                        }
                        FocusStepper("目标轮次", "$targetCycles 轮") { delta ->
                            vm.store.focusTargetCycles = targetCycles + delta
                        }
                        Spacer(Modifier.height(14.dp))
                        SceneCardTitle("专注音乐")
                        Spacer(Modifier.height(10.dp))
                        SceneChips(
                            FOCUS_STYLES.map { it.second },
                            FOCUS_STYLES.indexOfFirst { it.first == musicStyle }
                                .coerceAtLeast(0),
                        ) { vm.store.focusMusicStyle = FOCUS_STYLES[it].first }
                        Spacer(Modifier.height(14.dp))
                        SceneCardTitle("专注歌单")
                        Spacer(Modifier.height(10.dp))
                        val playlistOptions = listOf(
                            "" to "按风格搜索",
                            "favorites" to "我的收藏 (${favorites.size})",
                        ) + userPlaylists.map { it.id to "${it.name} (${it.tracks.size})" }
                        SceneChips(
                            playlistOptions.map { it.second },
                            playlistOptions.indexOfFirst { it.first == focusPlaylistId }
                                .coerceAtLeast(0),
                        ) { vm.store.focusPlaylistId = playlistOptions[it].first }
                        Spacer(Modifier.height(8.dp))
                        SceneNote(
                            "选了歌单/收藏就循环播它；歌单为空或被删时自动回落" +
                                "上面的风格搜索，并在页内提示。",
                        )
                        Spacer(Modifier.height(14.dp))
                        SceneCardTitle("白噪音 / 环境音")
                        Spacer(Modifier.height(10.dp))
                        SceneChips(
                            AmbientMode.entries.map { it.label },
                            noiseMode.ordinal,
                        ) { i ->
                            val mode = AmbientMode.entries[i]
                            vm.store.focusNoiseMode = mode.id
                            if (state.phase == FocusSession.Phase.FOCUS &&
                                !state.paused
                            ) {
                                FocusSession.applyNoise(vm)
                            } else if (auditioning) {
                                AmbientMixer.setMode(mode, noiseVolume)
                            }
                        }
                        if (noiseMode != AmbientMode.OFF) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "音量", style = FlymeType.caption, color = c.ink2,
                                    modifier = Modifier.width(44.dp),
                                )
                                Slider(
                                    value = noiseVolume,
                                    modifier = Modifier.weight(1f)
                                        .a11ySlider(
                                            "白噪音音量",
                                            "${(noiseVolume * 100).toInt()}%",
                                        ),
                                    onValueChange = {
                                        noiseVolume = it
                                        AmbientMixer.setVolume(it)
                                    },
                                    onValueChangeFinished = {
                                        vm.store.focusNoiseVolume = noiseVolume
                                    },
                                    valueRange = 0f..1f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = c.ink,
                                        activeTrackColor = c.ink,
                                        inactiveTrackColor = c.inset,
                                    ),
                                )
                                Text(
                                    "${(noiseVolume * 100).toInt()}%",
                                    style = FlymeType.caption, color = c.ink2,
                                    modifier = Modifier.width(44.dp),
                                )
                            }
                            SceneActionChip(
                                if (auditioning) Icons.Outlined.Pause
                                else Icons.Outlined.PlayArrow,
                                if (auditioning) "停止试听" else "试听",
                            ) {
                                auditioning = !auditioning
                                if (auditioning) {
                                    AmbientMixer.setMode(noiseMode, noiseVolume)
                                } else {
                                    FocusSession.restoreAmbient(vm)
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        SceneNote(
                            "白噪音/粉红/棕噪音/雨声/海浪/咖啡馆均为本地实时合成" +
                                "（无音频素材），与专注音乐叠加；专注结束或放弃时" +
                                "恢复你原来的环境音设置，休息暂停时噪音一并暂停。",
                        )
                        Spacer(Modifier.height(14.dp))
                        FocusSwitchRow(
                            "休息后自动下一轮", autoNext,
                        ) { vm.store.focusAutoNext = it }
                        FocusSwitchRow(
                            "休息时暂停音乐", pauseOnBreak,
                        ) { vm.store.focusPauseOnBreak = it }
                        FocusSwitchRow(
                            "阶段结束提示音", endSound,
                        ) { vm.store.focusEndSound = it }
                        FocusSwitchRow(
                            "阶段结束震动", endVibrate,
                        ) { vm.store.focusEndVibrate = it }
                        SceneNote(
                            "阶段结束时震动提醒（权限已声明，无需额外授权）；个别 ROM 拦截时只响提示音。",
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            SceneCardTitle("专注记录")
            Spacer(Modifier.height(10.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FocusStatBox("今日", "${stats.todayMin} 分钟", Modifier.weight(1f))
                        FocusStatBox("近 7 天", "${stats.weekMin} 分钟", Modifier.weight(1f))
                        FocusStatBox("累计", "${stats.totalMin} 分钟", Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(12.dp))
                    SceneNote(
                        "完成 ${stats.completedCount} / ${stats.totalCount} 段" +
                            if (stats.streakDays > 0) {
                                " · 连续 ${stats.streakDays} 天有专注记录"
                            } else {
                                ""
                            },
                    )
                    if (records.isEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "还没有记录，完成第一段专注后会出现在这里。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                    } else {
                        Spacer(Modifier.height(10.dp))
                        records.take(8).forEach { r ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    focusDateText(r.startedAt),
                                    style = FlymeType.caption, color = c.ink2,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "${r.actualSec / 60} 分钟" +
                                        if (r.completed) " · 完成" else " · 提前结束",
                                    style = FlymeType.caption,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (r.completed) c.emerald else c.ink2,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            SceneNote(
                "计时在 App 进程内运行，离开页面不断；杀掉 App 后计时停止、不会补响。" +
                    "专注期间播放模式临时切到列表循环，结束或放弃时恢复原模式。" +
                    "提前结束不足 1 分钟不记入统计。",
            )
        }
    }
}

@Composable
private fun FocusStepper(label: String, value: String, onDelta: (Int) -> Unit) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, style = FlymeType.body, color = c.ink,
            modifier = Modifier.weight(1f),
        )
        SceneActionChip(Icons.Outlined.Remove, "减少") { onDelta(-1) }
        Spacer(Modifier.width(10.dp))
        Text(
            value, style = FlymeType.body, fontWeight = FontWeight.SemiBold, color = c.ink,
        )
        Spacer(Modifier.width(10.dp))
        SceneActionChip(Icons.Outlined.Add, "增加") { onDelta(1) }
    }
}

@Composable
private fun FocusSwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, style = FlymeType.body, color = c.ink,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onChange,
            modifier = Modifier.a11ySwitch(label, checked))
    }
}

@Composable
private fun FocusStatBox(label: String, value: String, modifier: Modifier = Modifier) {
    val c = LocalFlyme.current
    Box(
        modifier.clip(RoundedCornerShape(FlymeTokens.radiusInner)).background(c.inset)
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Column {
            Text(label, style = FlymeType.micro, color = c.ink3)
            Spacer(Modifier.height(4.dp))
            Text(
                value, style = FlymeType.cardTitle,
                fontWeight = FontWeight.Bold, color = c.ink,
            )
        }
    }
}

private fun focusDateText(ms: Long): String =
    SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(ms))
