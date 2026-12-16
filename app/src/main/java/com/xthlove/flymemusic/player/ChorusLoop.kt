package com.xthlove.flymemusic.player

import com.xthlove.flymemusic.data.Batch3BStore
import com.xthlove.flymemusic.data.ChorusSegmentPref
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 34 副歌循环：歌词重复段落检测（真实计算，非写死时间点）+ 循环引擎。
 *
 * 检测原理：把歌词行归一化（去标点/空格/大小写）后，找**重复出现的
 * 连续行块**——副歌的定义特征就是整段重复。块越长、出现次数越多，
 * 越像副歌；取第一次出现的位置作为循环段。找不到整段重复时退到
 * 「单行重复 ≥3 次」的钩子句；再找不到就如实返回 null，页面提示
 * 手动框选，不假装识别成功。
 */
data class ChorusSegment(
    val startMs: Long,
    val endMs: Long,
    /** 段内歌词行原文（第一次出现的那份）。 */
    val lines: List<String>,
    /** 这段在全曲出现的次数。 */
    val occurrences: Int,
    /** 识别依据说明，页面如实展示。 */
    val reason: String,
)

object ChorusDetector {
    private val creditRe = Regex(
        "^(作词|作曲|编曲|制作人?|出品|发行|录音|混音|母带|吉他|贝斯|鼓|键盘|和声|OP|SP|词|曲)\\s*[:：]",
    )

    private fun normalize(text: String): String =
        text.lowercase().filter { it.isLetterOrDigit() }

    /**
     * 识别副歌段。lyrics 为当前曲歌词行（已归一化过翻译合并），
     * durationMs 为歌曲总时长（0=未知）。识别不到返回 null。
     */
    fun detect(lyrics: List<LyricLine>, durationMs: Long = 0L): ChorusSegment? {
        val lines = lyrics
            .filter { it.text.isNotBlank() && !creditRe.containsMatchIn(it.text.trim()) }
            .sortedBy { it.timeMs }
        if (lines.size < 6) return null
        val norm = lines.map { normalize(it.text) }
        // 归一化后为空的行（纯标点/拟声符号）不参与匹配，但保留下标对齐
        val usable = norm.map { it.length >= 2 }

        // 从长块往短块找：整段重复优先于单句重复
        val maxBlock = minOf(10, lines.size / 2)
        for (blockLen in maxBlock downTo 2) {
            val seen = LinkedHashMap<String, MutableList<Int>>()
            for (i in 0..lines.size - blockLen) {
                if ((i until i + blockLen).any { !usable[it] }) continue
                val key = (i until i + blockLen).joinToString("\u0001") { norm[it] }
                seen.getOrPut(key) { mutableListOf() }.add(i)
            }
            // 候选：出现 ≥2 次且互不重叠；评分=块长×次数，同分取首次出现更靠后
            // （副歌一般不在开头；主歌偶然重复两句的首次位置通常更靠前）
            var best: Pair<List<Int>, Int>? = null // 非重叠出现位置 to 评分
            for ((_, starts) in seen) {
                if (starts.size < 2) continue
                val nonOverlap = mutableListOf<Int>()
                var nextAllowed = -1
                for (s in starts) {
                    if (s >= nextAllowed) {
                        nonOverlap.add(s)
                        nextAllowed = s + blockLen
                    }
                }
                if (nonOverlap.size < 2) continue
                val score = blockLen * 10 + nonOverlap.size * 3 +
                    if (nonOverlap.first() >= lines.size / 6) 2 else 0
                if (best == null || score > best.second) best = nonOverlap to score
            }
            val starts = best?.first ?: continue
            val first = starts.first()
            val startMs = lines[first].timeMs
            val endMs = segmentEnd(lines, first + blockLen, durationMs)
            if (endMs - startMs < 4_000L) continue // 太短不像副歌，继续找短块
            return ChorusSegment(
                startMs = startMs,
                endMs = endMs,
                lines = (first until first + blockLen).map { lines[it].text },
                occurrences = starts.size,
                reason = "这 $blockLen 句歌词在全曲整段重复了 ${starts.size} 次，" +
                    "按副歌的重复特征识别",
            )
        }

        // 兜底：单行钩子句重复 ≥3 次（如洗脑副歌只有一句）
        val counts = LinkedHashMap<String, MutableList<Int>>()
        norm.forEachIndexed { i, n -> if (usable[i]) counts.getOrPut(n) { mutableListOf() }.add(i) }
        val hook = counts.values
            .filter { it.size >= 3 }
            .maxByOrNull { it.size }
            ?: return null
        val first = hook.first()
        val startMs = lines[first].timeMs
        var endMs = segmentEnd(lines, first + 1, durationMs)
        // 单句太短时把后面一句也框进来，循环不至于碎
        if (endMs - startMs < 6_000L && first + 2 <= lines.lastIndex) {
            endMs = segmentEnd(lines, first + 2, durationMs)
        }
        if (endMs - startMs < 3_000L) return null
        return ChorusSegment(
            startMs = startMs,
            endMs = endMs,
            lines = listOf(lines[first].text),
            occurrences = hook.size,
            reason = "没有整段重复，但这一句重复了 ${hook.size} 次，按钩子句识别",
        )
    }

    /** 段尾 = 段后第一行的时间；没有下一行则用总时长/末行+4 秒兜底。 */
    private fun segmentEnd(lines: List<LyricLine>, afterIndex: Int, durationMs: Long): Long {
        val next = lines.getOrNull(afterIndex)
        if (next != null) return next.timeMs
        val last = lines.last().timeMs + 4_000L
        return if (durationMs > 0) minOf(last, durationMs) else last
    }
}

/**
 * 副歌循环引擎（单例）：开启后以 150ms 节拍看实时位置，
 * 到段尾 seek 回段首。走 PlayerController 公开的 seekTo，
 * 不改播放器内部队列/模式；与 A-B 循环同时开时两者都会 seek，
 * 页面会提示二选一。
 *
 * 切歌处理：新歌若有「已启用」的保存段（用户上次微调过），自动
 * 按保存段续上循环；否则自动关闭，不把上一首的段套到下一首。
 * attach 幂等，页面/入口中心调用即可；协调者也可放进
 * AppViewModel init 让冷启动就武装（见报告待接入）。
 */
object ChorusLoopEngine {
    data class LoopState(
        val enabled: Boolean = false,
        val trackKey: String = "",
        val trackName: String = "",
        val startMs: Long = 0L,
        val endMs: Long = 0L,
        val loopCount: Int = 0,
        /** 当前段是否来自用户保存的微调（而非本次识别）。 */
        val fromSavedPref: Boolean = false,
    )

    private val _state = MutableStateFlow(LoopState())
    val state: StateFlow<LoopState> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: PlayerController? = null
    private var batchStore: Batch3BStore? = null
    private var watchJob: Job? = null
    private var pollJob: Job? = null
    private var lastSeekAt = 0L

    fun attach(player: PlayerController, store: Batch3BStore) {
        if (this.player === player && watchJob?.isActive == true) {
            batchStore = store
            return
        }
        this.player = player
        batchStore = store
        watchJob?.cancel()
        watchJob = scope.launch {
            player.state
                .map { it.current?.key ?: "" }
                .distinctUntilChanged()
                .collect { key -> onTrackChanged(key) }
        }
    }

    private fun onTrackChanged(key: String) {
        val cur = _state.value
        if (key.isBlank()) {
            if (cur.enabled) disableInternal()
            return
        }
        if (cur.enabled && cur.trackKey == key) return
        val pref = batchStore?.chorusPref(key)
        val track = player?.state?.value?.current
        if (pref != null && pref.enabled && track != null) {
            arm(track, pref.startMs, pref.endMs, fromSavedPref = true)
        } else if (cur.enabled) {
            disableInternal()
        }
    }

    /** 开启循环（页面开关/试听后调用），同时把段落+开关落盘。 */
    fun enable(track: Track, startMs: Long, endMs: Long) {
        if (endMs <= startMs) return
        batchStore?.saveChorusPref(
            ChorusSegmentPref(
                key = track.key, name = track.name,
                startMs = startMs, endMs = endMs, enabled = true,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        arm(track, startMs, endMs, fromSavedPref = false)
    }

    /** 关闭循环；保存段保留（enabled=false），下次进页面还能套用微调值。 */
    fun disable() {
        val cur = _state.value
        if (cur.trackKey.isNotBlank()) {
            batchStore?.chorusPref(cur.trackKey)?.let { pref ->
                batchStore?.saveChorusPref(
                    pref.copy(enabled = false, updatedAt = System.currentTimeMillis()),
                )
            }
        }
        disableInternal()
    }

    /** 循环中微调起止：立即生效并落盘（保持 enabled 状态）。 */
    fun updateSegment(track: Track, startMs: Long, endMs: Long) {
        if (endMs <= startMs) return
        val enabled = _state.value.enabled && _state.value.trackKey == track.key
        batchStore?.saveChorusPref(
            ChorusSegmentPref(
                key = track.key, name = track.name,
                startMs = startMs, endMs = endMs, enabled = enabled,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        if (enabled) {
            _state.value = _state.value.copy(startMs = startMs, endMs = endMs)
        }
    }

    private fun arm(track: Track, startMs: Long, endMs: Long, fromSavedPref: Boolean) {
        _state.value = LoopState(
            enabled = true, trackKey = track.key, trackName = track.name,
            startMs = startMs, endMs = endMs, loopCount = 0,
            fromSavedPref = fromSavedPref,
        )
        startPolling()
    }

    private fun disableInternal() {
        pollJob?.cancel()
        pollJob = null
        _state.value = LoopState()
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (isActive) {
                val s = _state.value
                val p = player
                if (!s.enabled || p == null) break
                val ps = p.state.value
                if (ps.current?.key == s.trackKey && ps.isPlaying) {
                    val pos = p.currentPositionMs()
                    val now = System.currentTimeMillis()
                    // 提前 120ms 触发抵消 seek 延迟；1.2 秒冷却防 seek 未落点时连发
                    if (pos >= s.endMs - 120 && now - lastSeekAt > 1_200) {
                        lastSeekAt = now
                        p.seekTo(s.startMs)
                        _state.value = s.copy(loopCount = s.loopCount + 1)
                    }
                }
                delay(150)
            }
        }
    }
}
