package com.xthlove.flymemusic.player

import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.silenceSkipEnabled
import com.xthlove.flymemusic.data.silenceSkipGap
import com.xthlove.flymemusic.data.silenceSkipGapSec
import com.xthlove.flymemusic.data.silenceSkipIntro
import com.xthlove.flymemusic.data.silenceSkipIntroSec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 23 静音段 / 长前奏跳过引擎。
 *
 * 实现方式（为什么不用音频波形分析）：判定完全基于**歌词时间轴**，
 * 不挂 PCM 处理器。理由：①静音判定靠电平阈值会被安静段落/弱起/
 * 混响尾巴误伤，且不同歌曲母带电平差异大；②歌词首句与句间间隔
 * 是确定性数据，可解释、可复现。代价也如实标注在 UI 上：曲中
 * 「长间奏」里其实有乐器声，按歌词间隔判定照样会跳；无歌词/
 * 纯音乐不跳（没有时间轴就没有依据，绝不瞎跳）。
 *
 * - 长前奏：过滤制作名单行后第一句演唱时间 firstVocalMs；
 *   firstVocalMs ≥ 阈值且播放从曲首自然开始时，seek 到
 *   firstVocalMs - 800ms（留一点起唱前的呼吸）。
 * - 长间奏：相邻两句之间，上一句演唱结束（逐字轴末字结束，
 *   无逐字轴按 4.5 秒估）到下一句开始的空档 ≥ 阈值，且播放
 *   自然进入空档 1.5 秒后，seek 到下一句 - 800ms。
 *
 * 误跳防护（缺一不可）：
 * 1. 默认关，用户在创意页明确打开才生效；
 * 2. 只在 isPlaying 且歌词已加载、当前曲与歌词对得上时判定；
 * 3. 前奏只跳一次/每首实例；用户手动 seek 回前奏不重复拽
 *    （位置跳变即视为手动干预，该段标记已处理）；
 * 4. 手动 seek 进间奏中段不跳（要求位置连续推进自然进入）；
 * 5. 首句 > 90 秒 / 间隔 > 60 秒视为歌词时间轴可疑，不跳；
 * 6. 曲尾 10 秒内的空档不跳（尾奏/淡出不是静音段）；
 * 7. AB 循环开启时不跳（用户正在精听一段）；
 * 8. seek 目标距当前位置不足 2 秒不跳（省一次无意义跳转）；
 * 9. 单曲循环自然重播（位置从曲尾回到曲首）视为新实例，
 *    前奏可再跳；手动拖回曲首则按第 3 条不拽。
 *
 * 接入点：PlayerController 的 500ms ticker 每拍调 [onTick] 一次
 * （一行共享改动）；seek 经回调走播放器本体，不绕 UI 状态。
 */
object SilenceSkipEngine {

    /** 最近一次跳过说明（创意页展示，让用户知道刚才为什么跳了）。 */
    private val _lastSkip = MutableStateFlow<String?>(null)
    val lastSkip: StateFlow<String?> = _lastSkip

    // 当前曲实例状态：key = trackKey#队列下标（同歌在队列出现多次也分开）
    private var instanceKey: String = ""
    private var introHandled: Boolean = false
    private var lastPosMs: Long = -1
    /** 已处理（跳过或手动干预抑制）的间奏：下一句起始时间集合。 */
    private val handledGaps = mutableSetOf<Long>()

    private val creditRe = Regex(
        """^\s*(作词|作曲|编曲|制作人|监制|演唱|原唱|词|曲|编|混音|录音|母带|吉他|贝斯|鼓|键盘|和声|出品|发行|OP|SP)\s*[:：]""",
    )

    /** 过滤制作名单/空行后的演唱行。 */
    fun vocalLines(lyrics: List<LyricLine>): List<LyricLine> =
        lyrics.filter { it.text.isNotBlank() && !creditRe.containsMatchIn(it.text) }

    /** 一句的演唱结束估算：逐字轴末字结束优先，否则行首 + 4.5s。 */
    fun lineEndMs(line: LyricLine): Long {
        val lastWord = line.words.maxByOrNull { it.startMs }
        return if (lastWord != null) {
            lastWord.startMs + if (lastWord.durMs > 0) lastWord.durMs else 600
        } else {
            line.timeMs + 4_500
        }
    }

    data class Gap(val silenceStartMs: Long, val nextLineMs: Long) {
        val lengthMs: Long get() = nextLineMs - silenceStartMs
    }

    /** 全部候选间奏空档（UI 预览「这首会跳几段」也用它）。 */
    fun gaps(lyrics: List<LyricLine>): List<Gap> {
        val lines = vocalLines(lyrics)
        if (lines.size < 2) return emptyList()
        val out = mutableListOf<Gap>()
        for (i in 0 until lines.lastIndex) {
            val start = lineEndMs(lines[i])
            val next = lines[i + 1].timeMs
            if (next > start) out.add(Gap(start, next))
        }
        return out
    }

    /** 首句演唱时间；无歌词/全是名单行返回 -1。 */
    fun firstVocalMs(lyrics: List<LyricLine>): Long =
        vocalLines(lyrics).firstOrNull()?.timeMs ?: -1

    /**
     * ticker 每拍调用。返回 true 表示已 seek（调用方无需再处理）。
     * [seek] 必须是播放器本体的 seekTo（毫秒）。
     */
    fun onTick(store: Store, state: PlayerUiState, posMs: Long, seek: (Long) -> Unit): Boolean {
        val current = state.current ?: run { reset(""); return false }
        val key = "${current.key}#${state.currentIndex}"
        if (key != instanceKey) {
            // 切歌：新实例。位置若不在曲首附近（恢复播放/手动 seek 起播），
            // 前奏视为已处理，不拽用户。
            instanceKey = key
            introHandled = posMs > 4_000
            handledGaps.clear()
            lastPosMs = posMs
        }
        val prevPos = lastPosMs
        lastPosMs = posMs

        if (!store.silenceSkipEnabled || !state.isPlaying) return false
        if (state.lyrics.isEmpty()) return false
        if (state.abA >= 0 && state.abB > state.abA) return false // AB 精听中不打扰

        val duration = state.durationMs
        // 位置连续性：本拍与上拍差 0..2s = 自然推进；跳变 = 手动 seek/切歌过渡
        val continuous = prevPos >= 0 && posMs - prevPos in 0..2_000
        // 单曲循环自然重播：上拍在曲尾、本拍回曲首 → 新实例，前奏可再跳
        val loopRestart = duration > 0 && prevPos > duration - 3_000 && posMs < 1_500
        if (loopRestart) {
            introHandled = false
            handledGaps.clear()
        }

        // ---- 长前奏 ----
        if (store.silenceSkipIntro && !introHandled) {
            val first = firstVocalMs(state.lyrics)
            val threshold = store.silenceSkipIntroSec * 1_000L
            when {
                first < 0 || first > 90_000 -> introHandled = true // 无依据/时间轴可疑
                first < threshold -> introHandled = true // 前奏不长，不跳
                posMs >= first - 1_500 -> introHandled = true // 已唱到首句附近
                !continuous && !loopRestart && prevPos > 4_000 -> {
                    // 手动 seek 进前奏（含拖回曲首重听）：尊重用户，这首不再拽
                    introHandled = true
                }
                posMs <= 4_000 || continuous -> {
                    val target = (first - 800).coerceAtLeast(0)
                    if (target - posMs >= 2_000) {
                        introHandled = true
                        lastPosMs = target
                        seek(target)
                        _lastSkip.value =
                            "已跳过《${current.name}》${first / 1000} 秒长前奏"
                        return true
                    }
                    introHandled = true
                }
            }
        }

        // ---- 曲中长间奏/静音 ----
        if (store.silenceSkipGap) {
            val threshold = store.silenceSkipGapSec * 1_000L
            for (gap in gaps(state.lyrics)) {
                if (gap.nextLineMs in handledGaps) continue
                if (gap.lengthMs < threshold || gap.lengthMs > 60_000) continue
                if (duration > 0 && gap.nextLineMs > duration - 10_000) continue
                if (posMs < gap.silenceStartMs + 1_500) continue // 还没进空档/刚进
                if (posMs >= gap.nextLineMs - 2_500) {
                    // 已接近下一句（或手动 seek 到空档尾）：标记处理，不跳
                    if (posMs < gap.nextLineMs) handledGaps.add(gap.nextLineMs)
                    continue
                }
                if (!continuous) {
                    // 手动 seek 进空档中段：抑制这一段，不拽
                    handledGaps.add(gap.nextLineMs)
                    continue
                }
                val target = (gap.nextLineMs - 800).coerceAtLeast(0)
                if (target - posMs < 2_000) {
                    handledGaps.add(gap.nextLineMs)
                    continue
                }
                handledGaps.add(gap.nextLineMs)
                lastPosMs = target
                seek(target)
                _lastSkip.value =
                    "已快进《${current.name}》${gap.lengthMs / 1000} 秒间奏"
                return true
            }
        }
        return false
    }

    private fun reset(key: String) {
        instanceKey = key
        introHandled = false
        handledGaps.clear()
        lastPosMs = -1
    }
}
