package com.xthlove.flymemusic.player

import com.xthlove.flymemusic.data.Batch3BStore
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 35 每首歌音量记忆引擎（单例）：
 * - 观察当前歌曲变化，切到有记忆的歌自动下发衰减因子，
 *   切到没记忆的歌恢复 1.0（原始音量）。
 * - 因子经 PlayerController.setTrackVolumeFactor 进入音量包络，
 *   与淡入淡出/响度均衡/AI 串场压低相乘，互不覆盖。
 * - 只能衰减（≤100%）：播放器 setVolume 上限就是 1，想更响请用
 *   系统媒体音量或响度均衡，页面如实说明，不假装能增益到 150%。
 *
 * attach 幂等；页面/入口中心调用即可。冷启动后第一首歌也要自动
 * 应用的话，协调者把 attach 放进 AppViewModel init（见报告）。
 */
object TrackVolumeEngine {
    /** 当前歌曲实际生效的因子（1=原始音量），页面滑杆与之同步。 */
    private val _currentFactor = MutableStateFlow(1f)
    val currentFactor: StateFlow<Float> = _currentFactor

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: PlayerController? = null
    private var batchStore: Batch3BStore? = null
    private var watchJob: Job? = null

    fun attach(player: PlayerController, store: Batch3BStore) {
        batchStore = store
        if (this.player === player && watchJob?.isActive == true) return
        this.player = player
        watchJob?.cancel()
        watchJob = scope.launch {
            player.state
                .map { it.current?.key ?: "" }
                .distinctUntilChanged()
                .collect { key -> applyForKey(key) }
        }
    }

    private fun applyForKey(key: String) {
        val factor = if (key.isBlank()) 1f
            else batchStore?.volumeFactorFor(key) ?: 1f
        _currentFactor.value = factor
        player?.setTrackVolumeFactor(factor)
    }

    /**
     * 用户调当前歌音量：立即生效并落盘（调回 100% 自动清除记忆）。
     * 滑杆拖动中可高频调用，下发只是 setVolume；落盘由存储层
     * 整文件重写，页面应在松手时再调 [persistCurrent]，拖动中
     * 传 persist=false 只听效果。
     */
    fun setForCurrent(track: Track, factor: Float, persist: Boolean = true) {
        val f = factor.coerceIn(0.05f, 1f)
        _currentFactor.value = f
        player?.setTrackVolumeFactor(f)
        if (persist) batchStore?.setTrackVolume(track, f)
    }

    fun persistCurrent(track: Track) {
        batchStore?.setTrackVolume(track, _currentFactor.value)
    }

    /** 清除某首歌的记忆；若正是当前歌，音量立即恢复原始。 */
    fun clearFor(key: String) {
        batchStore?.removeTrackVolume(key)
        if (player?.state?.value?.current?.key == key) applyForKey(key)
    }

    fun clearAll() {
        batchStore?.clearTrackVolumes()
        applyForKey(player?.state?.value?.current?.key ?: "")
    }
}
