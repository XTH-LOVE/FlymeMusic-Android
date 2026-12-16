package com.xthlove.flymemusic.data

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * 歌词心电图（创意组 A-16）的真实计算层：只用歌词本身算，不编造。
 *
 * 每行三个可解释分量（全部来自真实歌词数据）：
 * 1. 情绪极性 valence ∈ [-1,1]：内置中文/英文情绪词典逐词匹配计分，
 *    否定词（不/没/别/never…）翻转其后情绪词；无情绪词的行靠
 *    相邻行插值（标注 interpolated，UI 上画虚线段区分）。
 * 2. 唤醒度 arousal ∈ [0,1]：情绪词强度 + 感叹/问号/重复字 +
 *    逐字密度（有 YRC 逐字轴时用真实字/秒；无逐字轴时用
 *    本行字数 ÷ 到下一行的时间间隔估算演唱密度）。
 * 3. 能量 energy ∈ [0,1]：arousal 与密度归一化的加权合成，
 *    不是音频实测——音频实测能量由播放中的 SpectrumBus 旁路
 *    采样叠加显示（见 LyricEcgPage），两者口径分开标注。
 *
 * 分段：按能量/极性的滑动窗口变化切「段落」（主歌/副歌只是
 * 位置启发式命名，UI 明说为估算分段，不冒充官方结构标注）。
 */
data class EcgPoint(
    val timeMs: Long,
    val lineIndex: Int,
    val text: String,
    /** -1 消极 … +1 积极；无情绪词且无法插值时为 0。 */
    val valence: Float,
    /** 0 平静 … 1 激昂。 */
    val arousal: Float,
    /** 0 … 1 合成能量（歌词侧估算，非音频实测）。 */
    val energy: Float,
    /** 本行命中的情绪词（给 UI 做可解释标注）。 */
    val hits: List<String>,
    /** 本行无情绪词、极性由相邻行插值而来。 */
    val interpolated: Boolean,
    /** 演唱密度：字/秒（逐字轴或行间隔估算）。 */
    val charsPerSec: Float,
)

data class EcgSegment(
    val startMs: Long,
    val endMs: Long,
    val label: String,
    val avgValence: Float,
    val avgEnergy: Float,
    val peakLineIndex: Int,
)

data class LyricEcgResult(
    val points: List<EcgPoint>,
    val segments: List<EcgSegment>,
    /** 全曲平均极性 / 能量峰值行下标 / 情绪词覆盖率。 */
    val avgValence: Float,
    val peakIndex: Int,
    val valleyIndex: Int,
    val lexiconCoverage: Float,
    val durationMs: Long,
)

object LyricEmotion {

    // 词 -> (极性 -1..1, 强度 0..1)。常用歌词情绪词，中英各一份。
    private val LEXICON: Map<String, Pair<Float, Float>> = buildMap {
        fun put(words: String, v: Float, a: Float) =
            words.split(' ').filter { it.isNotBlank() }.forEach { put(it, v to a) }
        // 积极·高唤醒
        put("爱 喜欢 幸福 快乐 开心 笑 阳光 梦想 希望 自由 飞翔 拥抱 亲吻 心动 甜蜜 温暖 光芒 勇敢 绽放 燃烧 狂欢 庆祝 胜利 璀璨 闪耀", 0.9f, 0.85f)
        put("love happy smile sunshine dream hope free fly kiss sweet warm brave shine celebrate joy dance forever young alive heart", 0.9f, 0.85f)
        // 积极·低唤醒
        put("安静 温柔 平静 安心 陪伴 守候 港湾 微风 月光 星光 晚安 梦乡 依偎 轻柔 淡淡 悠然", 0.65f, 0.3f)
        put("gentle calm peace moon star dreamy soft tender quiet home stay", 0.65f, 0.3f)
        // 消极·高唤醒
        put("痛 疼 哭 泪 恨 怒 怕 恐惧 绝望 崩溃 疯狂 撕裂 挣扎 呐喊 毁灭 坠落 窒息 心碎 伤口 鲜血", -0.9f, 0.9f)
        put("pain cry tears hate fear broken scream fall dying hurt angry crazy burn war", -0.9f, 0.9f)
        // 消极·低唤醒
        put("孤单 孤独 寂寞 想念 思念 离别 再见 遗憾 错过 失去 忘记 回忆 曾经 远方 漂泊 流浪 黑夜 寒冷 雨 雪 冬天 凋零 枯萎 空荡 沉默 无奈 叹息 忧伤 悲伤 难过 失落 迷茫", -0.7f, 0.35f)
        put("lonely miss goodbye lost memory rain snow winter dark cold empty silence sad blue alone gone yesterday", -0.7f, 0.35f)
        // 中性高唤醒（推进感）
        put("走 跑 冲 追 等 寻找 方向 路 远方 天空 海 浪 风 火 光 夜", 0.15f, 0.55f)
        put("run chase road sky sea wind fire light night wait find", 0.15f, 0.55f)
    }

    private val NEGATIONS = listOf("不", "没", "别", "无", "未", "莫", "never", "no ", "not ", "don't", "cant", "can't")

    /** 分析整首歌词；durationMs<=0 时用最后一行时间 + 4 秒估算。 */
    fun analyze(lines: List<LyricLine>, durationMs: Long): LyricEcgResult? {
        val usable = lines.filter { it.text.isNotBlank() }
        if (usable.size < 2) return null
        val dur = if (durationMs > usable.last().timeMs) durationMs
        else usable.last().timeMs + 4_000L

        // 第一遍：逐行原始分
        data class Raw(
            val valence: Float?, val arousal: Float,
            val hits: List<String>, val cps: Float,
        )
        val raws = usable.mapIndexed { i, line ->
            val text = line.text
            val lower = text.lowercase()
            var vSum = 0f; var aSum = 0f; var wSum = 0f
            val hits = mutableListOf<String>()
            for ((word, va) in LEXICON) {
                var from = 0
                while (true) {
                    val at = lower.indexOf(word, from)
                    if (at < 0) break
                    // 否定翻转：词前 3 个字符内有否定词
                    val before = lower.substring(max(0, at - 3), at)
                    val negated = NEGATIONS.any { before.contains(it) }
                    val v = if (negated) -va.first else va.first
                    vSum += v * va.second; aSum += va.second; wSum += va.second
                    if (hits.size < 4 && word !in hits) hits += word
                    from = at + word.length
                }
            }
            // 标点与重复字带来的唤醒
            var punct = 0f
            punct += text.count { it == '!' || it == '！' } * 0.25f
            punct += text.count { it == '?' || it == '？' } * 0.12f
            punct += text.count { it == '…' } * 0.05f
            val repeated = (1 until text.length).count { text[it] == text[it - 1] }
            punct += min(0.2f, repeated * 0.05f)

            // 演唱密度：有逐字轴用真实字/秒，否则字数÷行间隔
            val chars = text.count { !it.isWhitespace() }
            val cps: Float = if (line.words.isNotEmpty()) {
                val spanMs = (line.words.last().startMs +
                    max(line.words.last().durMs, 200L) - line.words.first().startMs)
                    .coerceAtLeast(300L)
                chars * 1000f / spanMs
            } else {
                val nextMs = usable.getOrNull(i + 1)?.timeMs ?: dur
                val gapSec = ((nextMs - line.timeMs).coerceIn(800L, 12_000L)) / 1000f
                chars / gapSec
            }
            val valence = if (wSum > 0f) (vSum / wSum).coerceIn(-1f, 1f) else null
            val arousalLex = if (wSum > 0f) (aSum / max(1f, hits.size.toFloat())) else 0.3f
            Raw(valence, (arousalLex * 0.75f + punct).coerceIn(0f, 1f), hits, cps)
        }

        // 密度归一化（本曲内分位式：用对数压缩后按最大值缩放）
        val maxLogCps = raws.maxOf { ln(1f + it.cps) }.coerceAtLeast(0.1f)

        // 第二遍：极性插值 + 能量合成 + 平滑（3 点滑动平均，保峰值）
        val filledValence = FloatArray(raws.size)
        val interpolated = BooleanArray(raws.size)
        val knownIdx = raws.indices.filter { raws[it].valence != null }
        for (i in raws.indices) {
            val v = raws[i].valence
            if (v != null) { filledValence[i] = v; continue }
            interpolated[i] = true
            val prev = knownIdx.lastOrNull { it < i }
            val next = knownIdx.firstOrNull { it > i }
            filledValence[i] = when {
                prev != null && next != null -> {
                    val t = (i - prev).toFloat() / (next - prev)
                    raws[prev].valence!! * (1 - t) + raws[next].valence!! * t
                }
                prev != null -> raws[prev].valence!!
                next != null -> raws[next].valence!!
                else -> 0f
            }
        }
        fun smooth(values: FloatArray, i: Int): Float {
            val a = values[max(0, i - 1)]; val b = values[i]
            val c = values[min(values.lastIndex, i + 1)]
            return a * 0.25f + b * 0.5f + c * 0.25f
        }
        val energyRaw = FloatArray(raws.size) { i ->
            val density = ln(1f + raws[i].cps) / maxLogCps
            (raws[i].arousal * 0.55f + density * 0.30f +
                abs(filledValence[i]) * 0.15f).coerceIn(0f, 1f)
        }
        val points = usable.mapIndexed { i, line ->
            EcgPoint(
                timeMs = line.timeMs,
                lineIndex = i,
                text = line.text,
                valence = smooth(filledValence, i).coerceIn(-1f, 1f),
                arousal = raws[i].arousal,
                energy = smooth(energyRaw, i).coerceIn(0f, 1f),
                hits = raws[i].hits,
                interpolated = interpolated[i],
                charsPerSec = raws[i].cps,
            )
        }

        val peak = points.indices.maxByOrNull { points[it].energy } ?: 0
        val valley = points.indices.minByOrNull { points[it].valence } ?: 0
        return LyricEcgResult(
            points = points,
            segments = segment(points, dur),
            avgValence = points.map { it.valence }.average().toFloat(),
            peakIndex = peak,
            valleyIndex = valley,
            lexiconCoverage = knownIdx.size.toFloat() / raws.size,
            durationMs = dur,
        )
    }

    /**
     * 估算分段：以能量滑动均值相对全曲均值的升降切段，
     * 最短段 12 秒；命名只用位置+能量描述（开场/推进/高潮/回落/尾声），
     * 不冒充主歌副歌的官方结构。
     */
    private fun segment(points: List<EcgPoint>, dur: Long): List<EcgSegment> {
        if (points.size < 6) return emptyList()
        val mean = points.map { it.energy }.average().toFloat()
        val cuts = mutableListOf(0)
        var lastCutMs = points.first().timeMs
        for (i in 2 until points.size - 2) {
            val before = (points[i - 2].energy + points[i - 1].energy) / 2
            val after = (points[i].energy + points[i + 1].energy) / 2
            val crossing = (before - mean) * (after - mean) < 0 &&
                abs(after - before) > 0.08f
            if (crossing && points[i].timeMs - lastCutMs >= 12_000L) {
                cuts += i; lastCutMs = points[i].timeMs
            }
        }
        cuts += points.size
        val segs = mutableListOf<EcgSegment>()
        for (s in 0 until cuts.size - 1) {
            val from = cuts[s]; val to = cuts[s + 1]
            if (to <= from) continue
            val slice = points.subList(from, to)
            val avgE = slice.map { it.energy }.average().toFloat()
            val label = when {
                s == 0 -> "开场"
                s == cuts.size - 2 -> "尾声"
                avgE >= mean + 0.10f -> "高潮段"
                avgE <= mean - 0.10f -> "回落段"
                else -> "推进段"
            }
            segs += EcgSegment(
                startMs = slice.first().timeMs,
                endMs = if (to < points.size) points[to].timeMs else dur,
                label = label,
                avgValence = slice.map { it.valence }.average().toFloat(),
                avgEnergy = avgE,
                peakLineIndex = slice.maxByOrNull { it.energy }?.lineIndex ?: from,
            )
        }
        return segs
    }

    /** 一句话情绪定性（给页面标题用，口径与 avgValence 一致）。 */
    fun moodLabel(avgValence: Float, avgEnergy: Float): String = when {
        avgValence > 0.35f && avgEnergy > 0.55f -> "明亮热烈"
        avgValence > 0.35f -> "温暖治愈"
        avgValence < -0.35f && avgEnergy > 0.55f -> "撕心裂肺"
        avgValence < -0.35f -> "低落思念"
        avgEnergy > 0.6f -> "张力拉满"
        avgEnergy < 0.35f -> "平静克制"
        else -> "悲喜交织"
    }
}
