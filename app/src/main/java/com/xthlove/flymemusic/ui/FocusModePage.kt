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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import com.xthlove.flymemusic.data.focusWorkMin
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
 * 40. 专注模式番茄钟 + 纯音乐：25/5 可调、轮次目标、专注期自动
 * 播真实纯音乐/轻音乐（音源搜索，不是合成音）、阶段结束提示音 +
 * 震动、专注记录本地统计。
 *
 * 如实限制：
 * - 计时在 App 进程内（[FocusSession] 单例，离开页面不断）；
 *   杀掉 App / 系统回收进程后计时停止，不会补响（没有前台服务/
 *   精确闹钟，接入需另加，见报告）。
 * - 专注音乐占用播放队列，期间临时切到列表循环，结束/放弃时
 *   恢复原来的播放模式。
 * - 震动需要 VIBRATE 普通权限在清单声明（待接入共享改动）；
 *   未声明时捕获异常并提示，提示音不受影响。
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
        ensureMusic(vm)
    }

    private fun beginBreak(vm: AppViewModel) {
        val s = _state.value
        val totalSec = s.breakMin * 60L
        endAtMs = System.currentTimeMillis() + totalSec * 1000
        _state.value = s.copy(
            phase = Phase.BREAK, paused = false,
            totalSec = totalSec, remainSec = totalSec,
        )
        if (vm.store.focusPauseOnBreak) vm.player.pause()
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
        if (s.phase == Phase.FOCUS) ensureMusic(vm)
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

    /** 阶段结束提示：提示音（ToneGenerator）+ 震动（需 VIBRATE 权限声明）。 */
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
                    vm.toast("震动需要 VIBRATE 权限声明（待接入），提示音已响")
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
                "番茄钟配纯音乐：专注时自动播，休息时停下来。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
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
                        fontSize = 15.sp, lineHeight = 19.sp,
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
                            .clip(RoundedCornerShape(999.dp)).background(c.inset),
                    ) {
                        Box(
                            Modifier.fillMaxWidth(progress.coerceIn(0f, 1f))
                                .height(8.dp).clip(RoundedCornerShape(999.dp))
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
                            CircularProgressIndicator(
                                color = c.ink, modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "正在搜纯音乐…", fontSize = 13.sp, color = c.ink2,
                            )
                        }
                        state.musicError != null -> Text(
                            state.musicError!!,
                            fontSize = 13.sp, lineHeight = 17.sp, color = c.warn,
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
                            "震动需要 VIBRATE 权限在清单声明（待接入）；未声明时只响提示音并提示一次。",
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
                            fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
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
                                    fontSize = 13.sp, color = c.ink2,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "${r.actualSec / 60} 分钟" +
                                        if (r.completed) " · 完成" else " · 提前结束",
                                    fontSize = 13.sp,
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
            label, fontSize = 15.sp, lineHeight = 19.sp, color = c.ink,
            modifier = Modifier.weight(1f),
        )
        SceneActionChip(Icons.Outlined.Remove, "减少") { onDelta(-1) }
        Spacer(Modifier.width(10.dp))
        Text(
            value, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.ink,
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
            label, fontSize = 15.sp, lineHeight = 19.sp, color = c.ink,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun FocusStatBox(label: String, value: String, modifier: Modifier = Modifier) {
    val c = LocalFlyme.current
    Box(
        modifier.clip(RoundedCornerShape(16.dp)).background(c.inset)
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Column {
            Text(label, fontSize = 12.sp, color = c.ink3)
            Spacer(Modifier.height(4.dp))
            Text(
                value, fontSize = 17.sp, lineHeight = 21.sp,
                fontWeight = FontWeight.Bold, color = c.ink,
            )
        }
    }
}

private fun focusDateText(ms: Long): String =
    SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(ms))
