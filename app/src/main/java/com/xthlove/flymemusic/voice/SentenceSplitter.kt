package com.xthlove.flymemusic.voice

/**
* TTS 逐句切分（纯逻辑，可单测）。
*
* 口径：
* - 按句末标点（。！？!?；;… 与换行）切句，标点留在句尾，朗读停顿自然；
* - 小数点/英文缩写里的 '.' 不切（前后都是字母数字时视为句内）；
* - 过长单句再按逗号/顿号软切，仍超长硬切，保证单条 utterance
* 不超过系统 TTS 上限（部分引擎约 4000 字符，这里取保守值）；
* - 空句丢弃；不改变原文顺序与内容（除首尾空白）。
*/
object SentenceSplitter {

/** 单条 utterance 保守上限（字符）。 */
const val MAX_UTTERANCE_CHARS = 240

private val HARD_END = setOf('。', '！', '？', '!', '?', '；', ';', '…')
private val SOFT_END = setOf('，', ',', '、', '：', ':')

fun split(raw: String, maxChars: Int = MAX_UTTERANCE_CHARS): List<String> {
val text = raw.trim()
if (text.isEmpty()) return emptyList()
val sentences = mutableListOf<String>()
val cur = StringBuilder()
var i = 0
while (i < text.length) {
val ch = text[i]
cur.append(ch)
val isNewline = ch == '\n'
val isDotEnd = ch == '.' &&
(i + 1 >= text.length || text[i + 1].isWhitespace()) &&
(i == 0 ||!text[i - 1].isDigit())
if (isNewline || ch in HARD_END || isDotEnd) {
// 连续句末标点（如「？！」「……」）并入同一句，不切碎
while (i + 1 < text.length &&
(text[i + 1] in HARD_END || text[i + 1] == '.')
) {
i++
cur.append(text[i])
}
// 句末的右引号/右括号跟句走
while (i + 1 < text.length && text[i + 1] in "」』”’）)]") {
i++
cur.append(text[i])
}
flush(sentences, cur)
}
i++
}
flush(sentences, cur)
return sentences.flatMap { chunkLong(it, maxChars)}
}

private fun flush(out: MutableList<String>, cur: StringBuilder) {
val s = cur.toString().trim()
if (s.isNotEmpty()) out.add(s)
cur.setLength(0)
}

/** 超长句软切：优先在上限内的最后一个逗号/顿号处断，其次硬切。 */
private fun chunkLong(sentence: String, maxChars: Int): List<String> {
if (sentence.length <= maxChars) return listOf(sentence)
val parts = mutableListOf<String>()
var rest = sentence
while (rest.length > maxChars) {
val window = rest.take(maxChars)
val softCut = window.lastIndexOfAny(SOFT_END.toCharArray())
val cut = if (softCut > maxChars / 3) softCut + 1 else maxChars
parts.add(rest.substring(0, cut).trim())
rest = rest.substring(cut).trim()
}
if (rest.isNotEmpty()) parts.add(rest)
return parts.filter { it.isNotEmpty()}
}
}

/** 语音文本归一化 + 相似度（说歌名挑战判分、指令匹配共用，纯逻辑）。 */
object VoiceTextMatch {

/** 去标点/空白/语气词尾，统一小写与全半角数字，方便比对。 */
fun normalize(raw: String): String {
val sb = StringBuilder()
for (ch in raw.lowercase()) {
when {
ch.isWhitespace() -> Unit
ch in "，。！？、；：·…—-「」『』“”‘’（）()《》〈〉[]{}<>\"'`~!?,.;:" -> Unit
ch in '０'..'９' -> sb.append('0' + (ch - '０'))
else -> sb.append(ch)
}
}
return sb.toString()
.removePrefix("播放")
.removePrefix("我想听")
.removePrefix("来一首")
.removeSuffix("这首歌")
.removeSuffix("谢谢")
}

/** 0..1 相似度：完全一致=1；包含关系按长度比给分；否则编辑距离。 */
fun similarity(aRaw: String, bRaw: String): Float {
val a = normalize(aRaw)
val b = normalize(bRaw)
if (a.isEmpty() || b.isEmpty()) return 0f
if (a == b) return 1f
if (a.contains(b) || b.contains(a)) {
val ratio = minOf(a.length, b.length).toFloat() /
maxOf(a.length, b.length)
// 包含但多出一大截时不给满分，避免「江南」蹭「江南style大合唱」
return (0.72f + 0.28f * ratio).coerceAtMost(0.98f)
}
val dist = levenshtein(a, b)
return (1f - dist.toFloat() / maxOf(a.length, b.length))
.coerceIn(0f, 1f)
}

private fun levenshtein(a: String, b: String): Int {
var prev = IntArray(b.length + 1) { it}
var cur = IntArray(b.length + 1)
for (i in 1..a.length) {
cur[0] = i
for (j in 1..b.length) {
val cost = if (a[i - 1] == b[j - 1]) 0 else 1
cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
}
val tmp = prev; prev = cur; cur = tmp
}
return prev[b.length]
}
}

/**
* 离线语音下载引导的展示决策（纯逻辑，可单测）。
*
* 口径（用户要求：优先推荐下载、讲清好处、可跳过不再骚扰）：
* - 模型已就绪或用户选了「不再提醒」→ 永不弹；
* - 首启自动引导只弹一次（跳过后不再自动弹，语音入口仍可提示）；
* - 点语音入口时未就绪 → 弹引导（可选择先用系统识别），
* 除非已选不再提醒。
*/
object VoiceGuidePolicy {

fun shouldAutoShow(
modelReady: Boolean,
neverRemind: Boolean,
autoShownBefore: Boolean,
): Boolean =!modelReady &&!neverRemind &&!autoShownBefore

fun shouldShowAtVoiceEntry(
modelReady: Boolean,
neverRemind: Boolean,
): Boolean =!modelReady &&!neverRemind
}
