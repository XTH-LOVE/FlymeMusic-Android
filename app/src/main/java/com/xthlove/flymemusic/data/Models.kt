package com.xthlove.flymemusic.data

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

/**
 * 曲目身份判定（点歌错位防线）：[Track.key] = "source:id" 在 id 缺失/
 * 为 "0" 时多首共用（QQ 接口偶发无 songid），只认 key 会把点中的歌
 * 认成共用 key 的另一首（队列定位/同队列复用/本地文件命中全中招）。
 * id 有效时 key 即身份；id 无效时必须歌名+歌手（+urlId 有值时）都对上
 * 才算同一首。纯函数，可单测。
 */
object TrackIdentity {

    /** id 是否能单独标识一首歌（非空且不是占位 "0"）。 */
    fun hasValidId(track: Track): Boolean =
        track.id.isNotBlank() && track.id != "0"

    /** 两条记录是否为同一首歌（不要求同一实例/封面等展示字段一致）。 */
    fun sameSong(a: Track, b: Track): Boolean {
        if (a.key != b.key) return false
        if (hasValidId(a)) return true
        // 共用占位 key：歌名+歌手必须一致，urlId 两边都有值时也须一致
        // （QQ 的 urlId 是 mid，能区分同名同歌手的不同版本）
        if (a.name != b.name || a.artists != b.artists) return false
        return a.urlId.isBlank() || b.urlId.isBlank() || a.urlId == b.urlId
    }

    /**
     * 统一身份键（缓存/in-flight/下载/播放缓存/收藏状态集合共用，
     * 全工程只此一份口径）：id 有效时就是 [Track.key]；id 缺失/
     * 为 "0" 时拼 urlId+歌名+全部歌手，共用 qq:0 的不同歌键
     * 不同、不会互相命中缓存/下载/状态。注意 sameSong 允许
     * urlId 一边为空时判同一首，identityKey 则宁可分开（缓存
     * 未命中走重解析）也不许错命中另一首。
     */
    fun identityKey(track: Track): String =
        if (hasValidId(track)) track.key
        else "${track.key}|${track.urlId}|${track.name}|" +
            track.artists.joinToString("/")

    /** 按 sameSong 去重保首个：distinctBy{key} 会把共用 qq:0 的多首塌成一首。 */
    fun distinctSameSong(tracks: List<Track>): List<Track> {
        val out = ArrayList<Track>(tracks.size)
        for (t in tracks) {
            if (out.none { sameSong(it, t) }) out.add(t)
        }
        return out
    }

    /**
     * 身份指纹（拼进 mediaId 用）：共用 key 的不同歌指纹不同，
     * 窗口 item 对回队列时能验明正身。只取身份字段，封面回填/
     * 本地路径变化不改变指纹。
     */
    fun fingerprint(track: Track): String {
        val raw = "${track.name}|${track.artists.joinToString("/")}|${track.urlId}"
        var hash = 5381
        for (ch in raw) hash = hash * 33 + ch.code
        return (hash.toLong() and 0xFFFFFFFFL).toString(16)
    }
}

/** 一首歌的统一模型，字段口径与网页版 MusicTrack 对齐。
 * @Immutable：字段全 val、列表入队即快照拷贝（QueueMapping.snapshot），
 * Compose 可跳过未变曲目的重组（列表行/迷你栏/播放页标题）。 */
@Immutable
data class Track(
    val id: String,
    val name: String,
    val artists: List<String>,
    val album: String,
    val source: String, // netease / qq / joox / kugou / kuwo / migu / soda / bilibili / fivesing / local
    val picId: String = "",
    val urlId: String = id,
    val lyricId: String = id,
    val durationMs: Long = 0,
    val coverUrl: String = "",
    val localUri: String = "",
    val albumId: String = "",
    val artistIds: List<String> = emptyList(),
    /** go-music-api 平台私有字段（JSON 字符串），取直链/歌词时必须原样透传；旧收藏无此字段为空。 */
    val extra: String = "",
    /** 是否 VIP/付费歌曲（网易 fee=1/4 等真实标记；无数据为 false，不造假）。 */
    val isVip: Boolean = false,
) {
    val key: String get() = "$source:$id"
    val artistText: String get() = artists.joinToString(" / ").ifBlank { "未知歌手" }
    val sourceLabel: String
        get() = SOURCE_LABELS[source]
            ?: if (source.startsWith("lx:")) "自定义音源" else source

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name)
        put("artists", JSONArray(artists)); put("album", album)
        put("source", source); put("picId", picId); put("urlId", urlId)
        put("lyricId", lyricId); put("durationMs", durationMs)
        put("coverUrl", coverUrl); put("localUri", localUri)
        put("albumId", albumId); put("artistIds", JSONArray(artistIds))
        if (extra.isNotBlank()) put("extra", extra)
        if (isVip) put("isVip", true)
    }

    companion object {
        val SOURCE_LABELS = mapOf(
            "netease" to "网易云", "qq" to "QQ",
            "joox" to "Joox", "local" to "本地",
            "kugou" to "酷狗", "kuwo" to "酷我", "migu" to "咪咕",
            "soda" to "汽水", "bilibili" to "B站", "fivesing" to "5sing",
            "podcast" to "播客", "audiobook" to "有声书",
        )
        fun fromJson(o: JSONObject): Track = Track(
            id = o.optString("id"), name = o.optString("name"),
            artists = o.optJSONArray("artists").toStringList(),
            album = o.optString("album"), source = o.optString("source", "netease"),
            picId = o.optString("picId"), urlId = o.optString("urlId", o.optString("id")),
            lyricId = o.optString("lyricId", o.optString("id")),
            durationMs = o.optLong("durationMs"), coverUrl = o.optString("coverUrl"),
            localUri = o.optString("localUri"), albumId = o.optString("albumId"),
            artistIds = o.optJSONArray("artistIds").toStringList(),
            // extra 存 JSON 字符串；兼容误存为 JSON 对象的情况
            extra = when (val e = o.opt("extra")) {
                is JSONObject -> e.toString()
                is String -> e
                else -> ""
            },
            isVip = o.optBoolean("isVip", false),
        )
    }
}

fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    return (0 until length()).map { optString(it) }
}

@Immutable
data class PlaylistSummary(
    val id: String,
    val name: String,
    val coverUrl: String,
    val playCount: Long = 0,
    val trackCount: Int = 0,
    val description: String = "",
    val source: String = "netease", // netease / qq / user
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("coverUrl", coverUrl)
        put("playCount", playCount); put("trackCount", trackCount)
        put("description", description); put("source", source)
    }
    companion object {
        fun fromJson(o: JSONObject) = PlaylistSummary(
            o.optString("id"), o.optString("name"), o.optString("coverUrl"),
            o.optLong("playCount"), o.optInt("trackCount"),
            o.optString("description"), o.optString("source", "netease"),
        )
    }
}

/** 用户自建歌单。 */
data class UserPlaylist(
    val id: String,
    var name: String,
    val tracks: MutableList<Track> = mutableListOf(),
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("createdAt", createdAt)
        put("tracks", JSONArray(tracks.map { it.toJson() }))
    }
    companion object {
        fun fromJson(o: JSONObject): UserPlaylist {
            val arr = o.optJSONArray("tracks")
            val list = mutableListOf<Track>()
            if (arr != null) for (i in 0 until arr.length()) list.add(Track.fromJson(arr.getJSONObject(i)))
            return UserPlaylist(o.optString("id"), o.optString("name"), list, o.optLong("createdAt"))
        }
    }
}

/** 一次播放记录，统计口径与网页版一致：按曲目时长估算聆听时长。 */
data class PlayEvent(
    val trackKey: String,
    val name: String,
    val artist: String,
    val source: String,
    val at: Long,
    val durationMs: Long,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("k", trackKey); put("n", name); put("a", artist)
        put("s", source); put("at", at); put("d", durationMs)
    }
    companion object {
        fun fromJson(o: JSONObject) = PlayEvent(
            o.optString("k"), o.optString("n"), o.optString("a"),
            o.optString("s"), o.optLong("at"), o.optLong("d"),
        )
    }
}

/** 逐字歌词的一个字/词：绝对起始时间 + 时长（毫秒）。durMs=0 表示持续到行尾。 */
@Immutable
data class LyricWord(val startMs: Long, val durMs: Long, val text: String)

@Immutable
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String = "",
    /** 逐字时间轴（网易 YRC / 增强 LRC 才有），为空时逐行高亮兜底。 */
    val words: List<LyricWord> = emptyList(),
    /** 罗马音（网易 romalrc/yromalrc），无数据为空。 */
    val romaji: String = "",
)

/** 把翻译/罗马音 LRC 按时间就近（≤800ms）挂到主歌词行上。 */
private fun attachSideLyrics(
    lines: List<LyricLine>, tlyric: String, romaji: String,
): List<LyricLine> {
    if (lines.isEmpty() || (tlyric.isBlank() && romaji.isBlank())) return lines
    fun sideMap(text: String): List<Pair<Long, String>> {
        if (text.isBlank()) return emptyList()
        val timeRe = Regex("""\[(\d+):(\d+(?:\.\d+)?)]""")
        val out = mutableListOf<Pair<Long, String>>()
        for (raw in text.lines()) {
            val matches = timeRe.findAll(raw).toList()
            if (matches.isEmpty()) continue
            val content = raw.replace(timeRe, "")
                .replace(Regex("""<\d+:\d+(?:\.\d+)?>"""), "").trim()
            if (content.isBlank()) continue
            for (m in matches) {
                val t = m.groupValues[1].toLong() * 60_000 +
                    (m.groupValues[2].toDouble() * 1000).toLong()
                out.add(t to content)
            }
        }
        return out.sortedBy { it.first }
    }
    val trans = sideMap(tlyric)
    val roma = sideMap(romaji)
    fun nearest(side: List<Pair<Long, String>>, t: Long): String {
        if (side.isEmpty()) return ""
        var best = ""; var bestDiff = Long.MAX_VALUE
        for ((st, s) in side) {
            val d = kotlin.math.abs(st - t)
            if (d < bestDiff) { bestDiff = d; best = s }
            if (st > t + 800) break
        }
        return if (bestDiff <= 800) best else ""
    }
    return lines.map { line ->
        line.copy(
            translation = line.translation.ifBlank { nearest(trans, line.timeMs) },
            romaji = line.romaji.ifBlank { nearest(roma, line.timeMs) },
        )
    }
}

/**
 * 歌词行归一化（修「一句出现两遍 / 只显示翻译 / 翻译按钮没用」三连）：
 *
 * 根因：Meting type=lrc 与本地 Go 多个平台返回的是**双语合并 LRC**——
 * 原文行与翻译行同时间戳交替混在同一份文本里。旧 parseLrc 把翻译行
 * 也当主行，于是同一句出现两遍（原文+翻译各一行）、看起来像只显示
 * 翻译，且 translation 字段为空导致翻译按钮隐藏/无反应。
 *
 * 修法：按时间聚类（≤100ms 视为同一句），同簇多行时选出原文行
 * （优先带逐字轴的；其次非中文行——外语歌的中文行是翻译；再其次
 * 第一行），其余不同文本挂到原文的 translation 副行；同簇同文本
 * 只留一行。另去掉与原文相同的 translation/romaji（避免副行重复
 * 原文），以及相邻 ≤600ms 的同文本重复行（增强 LRC 与普通行叠加）。
 * 副歌在不同时间重复出现不受影响。
 */
fun normalizeLyricLines(lines: List<LyricLine>): List<LyricLine> {
    if (lines.isEmpty()) return lines
    fun normText(s: String) = s.trim().replace(Regex("\\s+"), " ")
    fun cjkRatio(s: String): Double {
        val chars = s.filter { !it.isWhitespace() }
        if (chars.isEmpty()) return 0.0
        return chars.count { it in '一'..'鿿' }.toDouble() / chars.length
    }
    val sorted = lines
        .map { it.copy(text = normText(it.text)) }
        .filter { it.text.isNotBlank() }
        .sortedBy { it.timeMs }
    // 按时间聚类：与簇首行时间差 ≤100ms 归为同一句
    val clusters = mutableListOf<MutableList<LyricLine>>()
    for (line in sorted) {
        val last = clusters.lastOrNull()
        if (last != null && line.timeMs - last.first().timeMs <= 100) last.add(line)
        else clusters.add(mutableListOf(line))
    }
    val out = mutableListOf<LyricLine>()
    for (cluster in clusters) {
        val distinct = cluster.distinctBy { it.text }
        val main = when {
            distinct.size == 1 -> distinct.first()
            else -> distinct.firstOrNull { it.words.isNotEmpty() }
                ?: distinct.minByOrNull { cjkRatio(it.text) }
                    ?.takeIf { cjkRatio(it.text) < 0.5 }
                ?: distinct.first()
        }
        // 同簇其余文本 = 翻译（已有 translation 时不覆盖）
        val sideTrans = distinct.firstOrNull { it.text != main.text }?.text ?: ""
        var merged = main.copy(
            translation = main.translation.ifBlank { sideTrans },
        )
        if (normText(merged.translation) == merged.text) {
            merged = merged.copy(translation = "")
        }
        if (normText(merged.romaji) == merged.text) {
            merged = merged.copy(romaji = "")
        }
        // 相邻同文本重复（≤600ms）只留一行，保留信息更全的那行
        val prev = out.lastOrNull()
        if (prev != null && prev.text == merged.text &&
            merged.timeMs - prev.timeMs <= 600
        ) {
            val richer = when {
                merged.words.isNotEmpty() && prev.words.isEmpty() -> merged
                merged.translation.isNotBlank() && prev.translation.isBlank() ->
                    prev.copy(translation = merged.translation)
                else -> prev
            }
            out[out.lastIndex] = richer
        } else {
            out.add(merged)
        }
    }
    return out
}

/**
 * 解析 LRC。支持增强 LRC 逐字标签 `<mm:ss.xx>字<mm:ss.xx>字`
 * （QQ/酷狗经本地 Go 返回时常见），逐字时间挂到 words 做卡拉 OK 高亮；
 * 没有逐字标签就是普通逐行歌词。翻译/罗马音按时间就近对齐。
 */
fun parseLrc(lrc: String, tlyric: String = "", romaji: String = ""): List<LyricLine> {
    val timeRe = Regex("""\[(\d+):(\d+(?:\.\d+)?)]""")
    val wordRe = Regex("""<(\d+):(\d+(?:\.\d+)?)>""")
    fun tagMs(min: String, sec: String): Long =
        min.toLong() * 60_000 + (sec.toDouble() * 1000).toLong()
    val lines = mutableListOf<LyricLine>()
    for (raw in lrc.lines()) {
        val matches = timeRe.findAll(raw).toList()
        if (matches.isEmpty()) continue
        val body = raw.replace(timeRe, "")
        // 逐字标签：<时间>文本<时间>文本…；标签前若有文本归到行首时间
        val wordMatches = wordRe.findAll(body).toList()
        val words = mutableListOf<LyricWord>()
        if (wordMatches.isNotEmpty()) {
            val head = body.substring(0, wordMatches.first().range.first)
            if (head.isNotBlank()) {
                words.add(LyricWord(tagMs(matches[0].groupValues[1], matches[0].groupValues[2]), 0, head))
            }
            for ((i, wm) in wordMatches.withIndex()) {
                val start = tagMs(wm.groupValues[1], wm.groupValues[2])
                val textEnd = if (i + 1 < wordMatches.size) wordMatches[i + 1].range.first else body.length
                val text = body.substring(wm.range.last + 1, textEnd)
                if (text.isEmpty()) continue
                val nextStart = if (i + 1 < wordMatches.size)
                    tagMs(wordMatches[i + 1].groupValues[1], wordMatches[i + 1].groupValues[2]) else 0L
                words.add(LyricWord(start, if (nextStart > start) nextStart - start else 0, text))
            }
        }
        val content = body.replace(wordRe, "").trim()
        for (m in matches) {
            val t = tagMs(m.groupValues[1], m.groupValues[2])
            // 多时间标签重复行只给第一行挂逐字轴，其余逐行
            lines.add(LyricLine(t, content, words = if (m == matches[0]) words else emptyList()))
        }
    }
    return normalizeLyricLines(attachSideLyrics(lines.sortedBy { it.timeMs }, tlyric, romaji))
}

/**
 * 解析网易云 YRC 逐字歌词：
 * `[行起始ms,行时长ms](字起始ms,字时长ms,0)字(…)字…`，
 * 行首的 JSON 制作名单行（{"t":…,"c":[…]}）跳过。
 * 翻译（ytlrc/tlyric）与罗马音（yromalrc/romalrc）按时间就近对齐。
 */
fun parseYrc(yrc: String, tlyric: String = "", romaji: String = ""): List<LyricLine> {
    val lineRe = Regex("""^\[(\d+),(\d+)](.*)$""")
    val wordRe = Regex("""\((\d+),(\d+),\d+\)""")
    val lines = mutableListOf<LyricLine>()
    for (raw in yrc.lines()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("{")) continue
        val lm = lineRe.find(line) ?: continue
        val lineStart = lm.groupValues[1].toLong()
        val body = lm.groupValues[3]
        val wordMatches = wordRe.findAll(body).toList()
        if (wordMatches.isEmpty()) {
            val text = body.trim()
            if (text.isNotBlank()) lines.add(LyricLine(lineStart, text))
            continue
        }
        val words = mutableListOf<LyricWord>()
        for ((i, wm) in wordMatches.withIndex()) {
            val textEnd = if (i + 1 < wordMatches.size) wordMatches[i + 1].range.first else body.length
            val text = body.substring(wm.range.last + 1, textEnd)
            if (text.isEmpty()) continue
            words.add(LyricWord(wm.groupValues[1].toLong(), wm.groupValues[2].toLong(), text))
        }
        val text = words.joinToString("") { it.text }.trim()
        if (text.isNotBlank()) lines.add(LyricLine(lineStart, text, words = words))
    }
    return normalizeLyricLines(attachSideLyrics(lines.sortedBy { it.timeMs }, tlyric, romaji))
}

fun formatDuration(ms: Long): String {
    if (ms <= 0) return "--:--"
    val totalSec = ms / 1000
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}

fun formatCount(n: Long): String = when {
    n >= 100_000_000 -> "%.1f亿".format(n / 100_000_000.0)
    n >= 10_000 -> "%.1f万".format(n / 10_000.0)
    else -> n.toString()
}
