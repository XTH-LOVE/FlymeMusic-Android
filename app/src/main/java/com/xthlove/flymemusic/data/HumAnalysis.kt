package com.xthlove.flymemusic.data

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 哼唱分析（创意组 A-18）的本地信号处理：自相关音高检测 +
 * 能量包络节奏估计。纯本地计算，只提取「轮廓特征」——
 * 本 App 没有哼唱识别接口（AudD 只认原曲指纹，哼唱认不了；
 * 免 Key 的哼唱识别服务不存在），因此绝不假装识别出歌名，
 * 只用音高走向/音域/节奏/快慢映射到同风格搜索词组歌单。
 */
data class PitchPoint(val timeMs: Long, val freqHz: Float, val rms: Float)

data class HumProfile(
    val durationMs: Long,
    val points: List<PitchPoint>,
    /** 有声帧占比 0..1，太低说明没哼出声/太吵。 */
    val voicedRatio: Float,
    val medianFreqHz: Float,
    /** 音域（半音数，p10..p90）。 */
    val rangeSemitones: Float,
    /** 上行/下行/平稳的帧间走向占比。 */
    val risingRatio: Float,
    val fallingRatio: Float,
    /** 音符段数（音高稳定段）与每秒音符数。 */
    val noteCount: Int,
    val notesPerSec: Float,
    /** 能量包络峰估计的节奏 BPM（无明显脉冲时为 null，不编造）。 */
    val bpm: Double?,
    /** 一句话轮廓描述（口径与上面数字一致）。 */
    val summary: String,
    /** 同风格搜索词（真实搜索用）。 */
    val keywords: List<Pair<String, String>>,
)

object HumAnalysis {

    /**
     * 分析单声道 PCM16 采样（录音页直接喂原始 short 数组）。
     * 帧长 46ms、步进 23ms；自相关限 70–1000Hz（人声哼唱范围），
     * 归一化自相关峰 < 0.55 或 RMS 太低判无声帧。
     */
    fun analyze(samples: ShortArray, sampleRate: Int): HumProfile? {
        if (samples.size < sampleRate / 2) return null
        val frameLen = (sampleRate * 0.046).toInt()
        val hop = (sampleRate * 0.023).toInt()
        val minPeriod = sampleRate / 1000
        val maxPeriod = sampleRate / 70
        val points = mutableListOf<PitchPoint>()
        var start = 0
        while (start + frameLen <= samples.size) {
            var sumSq = 0.0
            for (i in start until start + frameLen) {
                val v = samples[i] / 32768.0; sumSq += v * v
            }
            val rms = sqrt(sumSq / frameLen).toFloat()
            val timeMs = start * 1000L / sampleRate
            if (rms < 0.012f) {
                points += PitchPoint(timeMs, 0f, rms)
            } else {
                // 归一化自相关找周期（带八度抑制：取第一个够高的峰）
                var bestLag = -1; var bestCorr = 0f
                var lag = minPeriod
                val corrs = FloatArray(maxPeriod - minPeriod + 1)
                while (lag <= maxPeriod && start + frameLen + lag <= samples.size + frameLen) {
                    val n = frameLen - lag
                    if (n <= 0) break
                    var num = 0.0; var d1 = 0.0; var d2 = 0.0
                    for (i in 0 until n) {
                        val a = samples[start + i] / 32768.0
                        val b = samples[start + i + lag] / 32768.0
                        num += a * b; d1 += a * a; d2 += b * b
                    }
                    val corr = if (d1 > 0 && d2 > 0) (num / sqrt(d1 * d2)).toFloat() else 0f
                    corrs[lag - minPeriod] = corr
                    if (corr > bestCorr) { bestCorr = corr; bestLag = lag }
                    lag++
                }
                // 八度抑制：若一半周期处也有 ≥90% 的相关，取更短周期（更高音）
                if (bestLag > minPeriod * 2) {
                    val half = bestLag / 2
                    if (half >= minPeriod && corrs[half - minPeriod] >= bestCorr * 0.9f) {
                        bestLag = half
                    }
                }
                val freq = if (bestLag > 0 && bestCorr >= 0.55f) {
                    sampleRate.toFloat() / bestLag
                } else 0f
                points += PitchPoint(timeMs, freq, rms)
            }
            start += hop
        }
        if (points.isEmpty()) return null
        // 中值滤波去毛刺（3 点）
        val smoothed = points.mapIndexed { i, p ->
            val window = listOfNotNull(
                points.getOrNull(i - 1)?.freqHz, p.freqHz,
                points.getOrNull(i + 1)?.freqHz,
            ).filter { it > 0f }.sorted()
            val f = if (p.freqHz > 0f && window.isNotEmpty()) window[window.size / 2] else p.freqHz
            p.copy(freqHz = f)
        }
        val voiced = smoothed.filter { it.freqHz > 0f }
        val durationMs = samples.size * 1000L / sampleRate
        val voicedRatio = voiced.size.toFloat() / smoothed.size
        if (voiced.size < 8) {
            return HumProfile(
                durationMs, smoothed, voicedRatio, 0f, 0f, 0f, 0f, 0, 0f, null,
                "没听清哼唱（有声帧太少），靠近麦克风再哼一段试试",
                emptyList(),
            )
        }
        val freqs = voiced.map { it.freqHz }.sorted()
        val median = freqs[freqs.size / 2]
        val p10 = freqs[(freqs.size * 0.1).toInt()]
        val p90 = freqs[min(freqs.lastIndex, (freqs.size * 0.9).toInt())]
        val rangeSemi = (12 * ln(p90 / max(p10, 1f)) / ln(2.0)).toFloat()

        var rising = 0; var falling = 0; var steps = 0
        var notes = 1
        var lastSemi = semiOf(voiced.first().freqHz)
        for (i in 1 until voiced.size) {
            val d = semiOf(voiced[i].freqHz) - semiOf(voiced[i - 1].freqHz)
            if (abs(d) > 0.35f) {
                steps++
                if (d > 0) rising++ else falling++
            }
            if (abs(semiOf(voiced[i].freqHz) - lastSemi) > 1.2f) {
                notes++; lastSemi = semiOf(voiced[i].freqHz)
            }
        }
        val risingRatio = if (steps > 0) rising.toFloat() / steps else 0f
        val fallingRatio = if (steps > 0) falling.toFloat() / steps else 0f
        val notesPerSec = notes * 1000f / max(durationMs, 1L)
        val bpm = estimateBpm(smoothed)

        val tempoWord = when {
            bpm != null && bpm >= 115 -> "节奏偏快"
            bpm != null && bpm <= 75 -> "节奏舒缓"
            notesPerSec >= 2.2f -> "音符密集"
            notesPerSec <= 0.9f -> "长音舒展"
            else -> "速度适中"
        }
        val rangeWord = when {
            rangeSemi >= 12f -> "音域跨度大"
            rangeSemi >= 7f -> "音域适中"
            else -> "音域集中"
        }
        val contourWord = when {
            risingRatio > fallingRatio + 0.2f -> "旋律一路往上走"
            fallingRatio > risingRatio + 0.2f -> "旋律缓缓往下沉"
            else -> "旋律起伏回环"
        }
        val summary = "$tempoWord · $rangeWord（约 ${"%.0f".format(rangeSemi)} 个半音）· $contourWord"

        // 轮廓 -> 同风格搜索词（明说是风格相近，不是识别结果）
        val keywords = mutableListOf<Pair<String, String>>()
        when {
            (bpm != null && bpm >= 115) || notesPerSec >= 2.2f ->
                keywords += "快节奏" to "快节奏 流行"
            (bpm != null && bpm <= 75) || notesPerSec <= 0.9f ->
                keywords += "慢歌" to "慢歌 情歌"
            else -> keywords += "中速抒情" to "抒情 流行"
        }
        when {
            rangeSemi >= 12f -> keywords += "大开大合" to "高音 励志"
            fallingRatio > risingRatio + 0.2f -> keywords += "低沉走向" to "伤感 情歌"
            risingRatio > fallingRatio + 0.2f -> keywords += "上扬走向" to "治愈 阳光"
            else -> keywords += "回环旋律" to "民谣 治愈"
        }
        keywords += "哼唱同风格" to "华语 流行 经典"
        return HumProfile(
            durationMs, smoothed, voicedRatio, median, rangeSemi,
            risingRatio, fallingRatio, notes, notesPerSec, bpm,
            summary, keywords.distinctBy { it.second },
        )
    }

    private fun semiOf(freqHz: Float): Float =
        (12 * ln(freqHz / 440f) / ln(2.0)).toFloat()

    /** 能量包络自相关估 BPM（50–160），峰值不够突出返回 null。 */
    private fun estimateBpm(points: List<PitchPoint>): Double? {
        if (points.size < 40) return null
        val hopMs = (points[1].timeMs - points[0].timeMs).coerceAtLeast(1L).toDouble()
        val env = FloatArray(points.size) { points[it].rms }
        val mean = env.average().toFloat()
        for (i in env.indices) env[i] -= mean
        val minLag = (60_000.0 / 160 / hopMs).toInt().coerceAtLeast(2)
        val maxLag = (60_000.0 / 50 / hopMs).toInt().coerceAtMost(env.size / 2)
        if (maxLag <= minLag) return null
        var bestLag = -1; var best = 0.0; var second = 0.0
        for (lag in minLag..maxLag) {
            var sum = 0.0
            for (i in 0 until env.size - lag) sum += env[i] * env[i + lag]
            sum /= (env.size - lag)
            if (sum > best) { second = best; best = sum; bestLag = lag }
            else if (sum > second) second = sum
        }
        if (bestLag <= 0 || best <= 0 || best < second * 1.15) return null
        return 60_000.0 / (bestLag * hopMs)
    }
}
