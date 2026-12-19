package com.xthlove.flymemusic.data

import android.content.Context
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale

/**
* 播客 / 有声书模式的数据层（独立 JSON 文件 flyme-podcast.json，
* 不动主 Store 结构，与 ContentStore / Batch4AStore 同一套路）。
*
* - 订阅：用户粘贴 RSS 地址或导入 OPML，真实抓取并解析 feed；
* 节目列表缓存落盘，离线也能看已订阅列表（播放仍需联网，
* 除非音频本身在本地）。
* - 章节：只认 feed 里真实给出的章节——Podcasting 2.0
* <podcast:chapters url>（JSON）、Podlove <psc:chapters> 内嵌、
* 或节目简介里成行的「00:12:34 标题」时间戳（≥3 行才认）。
* 没有章节就显示没有，绝不编造。
* - 断点：每集/每文件一条进度（key = Track.key），播放中由
* ui 层节流写入，播完（≥98% 或距尾 <15 秒）记为已听完，
* 再次点播从头开始。
* - 本地有声书：SAF 导入的音频文件按书名分组（导入时填的
* 书名，或文件内嵌专辑名），自然序排列，整组连播续播。
*/

data class PodcastChapter(val startMs: Long, val title: String)

data class PodcastEpisode(
    /** 稳定 id：guid 或音频地址的哈希，作 Track.id。 */
    val id: String,
    val title: String,
    val audioUrl: String,
    val publishedAt: Long = 0,
    val durationMs: Long = 0,
    val description: String = "",
    val coverUrl: String = "",
    /** Podcasting 2.0 章节 JSON 地址（feed 真给了才有）。 */
    val chaptersUrl: String = "",
    /** 内嵌/简介时间戳解析出的章节（没有就是空，不假装）。 */
    val chapters: List<PodcastChapter> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("title", title); put("audioUrl", audioUrl)
        put("publishedAt", publishedAt); put("durationMs", durationMs)
        put("description", description); put("coverUrl", coverUrl)
        put("chaptersUrl", chaptersUrl)
        put("chapters", JSONArray(chapters.map {
                    JSONObject().put("t", it.startMs).put("title", it.title)
                }))
    }

    companion object {
        fun fromJson(o: JSONObject): PodcastEpisode {
            val ch = o.optJSONArray("chapters")
            val chapters = if (ch == null) emptyList() else
            (0 until ch.length()).mapNotNull { i ->
                val c = ch.optJSONObject(i)?: return@mapNotNull null
                PodcastChapter(c.optLong("t"), c.optString("title"))
            }
            return PodcastEpisode(
                id = o.optString("id"), title = o.optString("title"),
                audioUrl = o.optString("audioUrl"),
                publishedAt = o.optLong("publishedAt"),
                durationMs = o.optLong("durationMs"),
                description = o.optString("description"),
                coverUrl = o.optString("coverUrl"),
                chaptersUrl = o.optString("chaptersUrl"),
                chapters = chapters,
            )
        }
    }
}

data class PodcastFeed(
    val feedUrl: String,
    val title: String,
    val author: String = "",
    val description: String = "",
    val coverUrl: String = "",
    val episodes: List<PodcastEpisode> = emptyList(),
    val fetchedAt: Long = 0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("feedUrl", feedUrl); put("title", title); put("author", author)
        put("description", description); put("coverUrl", coverUrl)
        put("fetchedAt", fetchedAt)
        put("episodes", JSONArray(episodes.map { it.toJson()}))
    }

    companion object {
        fun fromJson(o: JSONObject): PodcastFeed {
            val arr = o.optJSONArray("episodes")
            val eps = if (arr == null) emptyList() else
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { PodcastEpisode.fromJson(it)}
            }
            return PodcastFeed(
                feedUrl = o.optString("feedUrl"), title = o.optString("title"),
                author = o.optString("author"),
                description = o.optString("description"),
                coverUrl = o.optString("coverUrl"),
                episodes = eps, fetchedAt = o.optLong("fetchedAt"),
            )
        }
    }
}

/** 一集播客 → 播放队列 Track：直链放 localUri，播放层直通不解析。 */
fun PodcastEpisode.toTrack(feed: PodcastFeed): Track = Track(
    id = id,
    name = title.ifBlank { "未命名节目"},
    artists = listOf(feed.author.ifBlank { feed.title}),
    album = feed.title,
    source = "podcast",
    durationMs = durationMs,
    coverUrl = coverUrl.ifBlank { feed.coverUrl},
    localUri = audioUrl,
)

/** 本地有声书的一个文件（SAF content Uri，持久授权后重启可播）。 */
data class AudiobookFile(
    val uri: String,
    val title: String,
    val durationMs: Long = 0,
) {
    /** 稳定 id：Uri 哈希。 */
    val id: String get() = podcastHash(uri)

    fun toJson(): JSONObject = JSONObject().apply {
        put("uri", uri); put("title", title); put("durationMs", durationMs)
    }

    companion object {
        fun fromJson(o: JSONObject) = AudiobookFile(
            o.optString("uri"), o.optString("title"), o.optLong("durationMs"),
        )
    }
}

data class Audiobook(
    val name: String,
    val author: String = "",
    val files: List<AudiobookFile> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name); put("author", author)
        put("files", JSONArray(files.map { it.toJson()}))
    }

    companion object {
        fun fromJson(o: JSONObject): Audiobook {
            val arr = o.optJSONArray("files")
            val files = if (arr == null) emptyList() else
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { AudiobookFile.fromJson(it)}
            }
            return Audiobook(o.optString("name"), o.optString("author"), files)
        }
    }
}

fun AudiobookFile.toTrack(book: Audiobook): Track = Track(
    id = id,
    name = title.ifBlank { "未命名章节"},
    artists = listOf(book.author.ifBlank { "有声书"}),
    album = book.name,
    source = "audiobook",
    durationMs = durationMs,
    localUri = uri,
)

/** 断点进度：positionMs / durationMs + 是否听完。 */
data class ListenProgress(
    val positionMs: Long,
    val durationMs: Long,
    val finished: Boolean,
    val updatedAt: Long,
) {
    val fraction: Float
    get() = if (durationMs > 0)
    (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    /** 续播起点：听完或刚开头都从头，太靠尾也从头（防点开即结束）。 */
    val resumeMs: Long
    get() = when {
        finished -> 0
        positionMs < 5_000 -> 0
        durationMs > 0 && durationMs - positionMs < 15_000 -> 0
        else -> positionMs
    }
}

internal fun podcastHash(s: String): String =
MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
.joinToString("") { "%02x".format(it)}.take(24)

/** 自然序比较（第2集 < 第10集），有声书文件排序用。 */
fun naturalCompare(a: String, b: String): Int {
    var i = 0; var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]; val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            var na = 0L; var nb = 0L
            while (i < a.length && a[i].isDigit()) { na = na * 10 + (a[i] - '0'); i++}
            while (j < b.length && b[j].isDigit()) { nb = nb * 10 + (b[j] - '0'); j++}
            if (na!= nb) return na.compareTo(nb)
        } else {
            if (ca!= cb) return ca.compareTo(cb)
            i++; j++
        }
    }
    return (a.length - i).compareTo(b.length - j)
}

class PodcastStore private constructor(context: Context) {
    private val file = File(context.filesDir, "flyme-podcast.json")
    private val lock = Any()
    private var root: JSONObject = AtomicJsonFile.readJsonObject(file)

    private val _feeds = MutableStateFlow(parseFeeds(root))
    val feeds: StateFlow<List<PodcastFeed>> = _feeds
    private val _books = MutableStateFlow(parseBooks(root))
    val books: StateFlow<List<Audiobook>> = _books
    private val _progress = MutableStateFlow(parseProgress(root))
    val progress: StateFlow<Map<String, ListenProgress>> = _progress

    /** 播客倍速（与音乐共用播放器倍速，点播节目时应用此值）。 */
    var speed: Float
    get() = synchronized(lock) {
        root.optJSONObject("settings")?.optDouble("speed", 1.0)
        ?.toFloat()?.coerceIn(0.5f, 3f)?: 1f
    }
    set(v) = synchronized(lock) {
        val s = root.optJSONObject("settings")?: JSONObject()
        s.put("speed", v.coerceIn(0.5f, 3f).toDouble())
        root.put("settings", s); saveLocked()
    }

    private fun parseFeeds(r: JSONObject): List<PodcastFeed> {
        val arr = r.optJSONArray("feeds")?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { PodcastFeed.fromJson(it)}
        }.filter { it.feedUrl.isNotBlank()}
    }

    private fun parseBooks(r: JSONObject): List<Audiobook> {
        val arr = r.optJSONArray("books")?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { Audiobook.fromJson(it)}
        }.filter { it.name.isNotBlank() && it.files.isNotEmpty()}
    }

    private fun parseProgress(r: JSONObject): Map<String, ListenProgress> {
        val obj = r.optJSONObject("progress")?: return emptyMap()
        val out = mutableMapOf<String, ListenProgress>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val o = obj.optJSONObject(k)?: continue
            out[k] = ListenProgress(
                o.optLong("pos"), o.optLong("dur"),
                o.optBoolean("fin"), o.optLong("at"),
            )
        }
        return out
    }

    private fun saveLocked() {
        root.put("feeds", JSONArray(_feeds.value.map { it.toJson()}))
        root.put("books", JSONArray(_books.value.map { it.toJson()}))
        val prog = JSONObject()
        // 进度只留最近 500 条，防无限膨胀
        _progress.value.entries.sortedByDescending { it.value.updatedAt}
        .take(500).forEach { (k, v) ->
            prog.put(k, JSONObject().apply {
                    put("pos", v.positionMs); put("dur", v.durationMs)
                    put("fin", v.finished); put("at", v.updatedAt)
                })
        }
        root.put("progress", prog)
        AtomicJsonFile.writeText(file, root.toString())
    }

    /** 订阅/刷新：同 feedUrl 覆盖更新（保留在列表原位）。 */
    fun upsertFeed(feed: PodcastFeed) = synchronized(lock) {
        val list = _feeds.value.toMutableList()
        val idx = list.indexOfFirst { it.feedUrl == feed.feedUrl}
        if (idx >= 0) list[idx] = feed else list.add(0, feed)
        _feeds.value = list
        saveLocked()
    }

    fun removeFeed(feedUrl: String) = synchronized(lock) {
        _feeds.value = _feeds.value.filter { it.feedUrl!= feedUrl}
        saveLocked()
    }

    /** 导入有声书文件：同名书合并（同 Uri 去重），文件自然序。 */
    fun addBookFiles(name: String, author: String, files: List<AudiobookFile>) =
    synchronized(lock) {
        if (files.isEmpty()) return@synchronized
        val list = _books.value.toMutableList()
        val idx = list.indexOfFirst { it.name == name}
        if (idx >= 0) {
            val old = list[idx]
            val merged = (old.files + files).distinctBy { it.uri}
            .sortedWith { a, b -> naturalCompare(a.title, b.title)}
            list[idx] = old.copy(
                author = old.author.ifBlank { author}, files = merged,
            )
        } else {
            list.add(
                0, Audiobook(
                    name, author,
                    files.distinctBy { it.uri}.sortedWith { a, b ->
                        naturalCompare(a.title, b.title)
                    },
                ),
            )
        }
        _books.value = list
        saveLocked()
    }

    fun removeBook(name: String) = synchronized(lock) {
        _books.value = _books.value.filter { it.name!= name}
        saveLocked()
    }

    fun progressOf(trackKey: String): ListenProgress? = _progress.value[trackKey]

    /**
    * 写断点。position/duration 来自播放器真实状态；
    * ≥98% 或距尾 <15 秒记听完。位置回退超过 30 秒且非听完
    * 状态时仍以新位置为准（用户主动拖回重听）。
    */
    fun saveProgress(trackKey: String, positionMs: Long, durationMs: Long) =
    synchronized(lock) {
        if (positionMs < 0) return@synchronized
        val finished = durationMs > 0 &&
        (positionMs >= durationMs * 98 / 100 ||
            durationMs - positionMs < 15_000)
        val next = ListenProgress(
            positionMs, durationMs, finished, System.currentTimeMillis(),
        )
        if (_progress.value[trackKey] == next) return@synchronized
        _progress.value = _progress.value + (trackKey to next)
        saveLocked()
    }

    fun clearProgress(trackKey: String) = synchronized(lock) {
        if (trackKey in _progress.value) {
            _progress.value = _progress.value - trackKey
            saveLocked()
        }
    }

    companion object {
        @Volatile private var instance: PodcastStore? = null
        fun get(context: Context): PodcastStore =
        instance?: synchronized(this) {
            instance?: PodcastStore(context.applicationContext)
            .also { instance = it}
        }
    }
}

/** RSS / OPML 抓取与解析。失败抛带人话原因的异常，UI 直接展示。 */
object PodcastApi {

    private val TEXT_TAGS = setOf(
        "title", "guid", "id", "pubdate", "published", "updated",
        "itunes:duration", "description", "itunes:summary", "summary",
        "content:encoded", "itunes:author", "author", "managingeditor",
        "subtitle", "url",
    )

    suspend fun fetchFeed(feedUrl: String): PodcastFeed {
        val url = feedUrl.trim()
        if (!url.startsWith("http://") &&!url.startsWith("https://")) {
            throw IllegalStateException("订阅地址要以 http:// 或 https:// 开头")
        }
        val xml = try {
            Http.getChecked(
                url, timeoutMs = 25_000,
                headers = mapOf(
                    "Accept" to "application/rss+xml, application/xml, text/xml, */*",
                ),
            )
        } catch (e: Http.HttpException) {
            throw IllegalStateException("订阅地址打不开（服务器返回 ${e.code}），检查地址是否正确")
        } catch (e: Exception) {
            throw IllegalStateException("订阅地址连不上：${e.message?: "网络异常"}")
        }
        return withContext(Dispatchers.Default) { parseFeed(url, xml)}
    }

    /** Podcasting 2.0 章节 JSON：{chapters:[{startTime,title}]}。 */
    suspend fun fetchChapters(url: String): List<PodcastChapter> {
        val text = Http.getChecked(url, timeoutMs = 15_000)
        val arr = JSONObject(text).optJSONArray("chapters")?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i)?: return@mapNotNull null
            if (o.optBoolean("toc", true) == false) return@mapNotNull null
            val title = o.optString("title").trim()
            if (title.isBlank()) null
            else PodcastChapter((o.optDouble("startTime") * 1000).toLong(), title)
        }.sortedBy { it.startMs}
    }

    /** OPML 里全部 outline 的 xmlUrl（订阅导入用）。 */
    fun parseOpml(xml: String): List<String> {
        val urls = mutableListOf<String>()
        runCatching {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(StringReader(xml))
            var event = parser.eventType
            while (event!= XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG &&
                    parser.name.equals("outline", ignoreCase = true)
                ) {
                    val u = parser.getAttributeValue(null, "xmlUrl")
                    ?: parser.getAttributeValue(null, "xmlurl")
                    if (!u.isNullOrBlank()) urls.add(u.trim())
                }
                event = parser.next()
            }
        }
        return urls.distinct()
    }

    internal fun parseFeed(feedUrl: String, xml: String): PodcastFeed {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(xml))

        var feedTitle = ""; var feedAuthor = ""
        var feedDesc = ""; var feedCover = ""
        val episodes = mutableListOf<PodcastEpisode>()

        var inItem = false
        var inImage = false
        // 当前 item 字段
        var title = ""; var guid = ""; var audio = ""
        var pubDate = ""; var duration = ""; var desc = ""
        var epCover = ""; var chaptersUrl = ""
        var pscChapters = mutableListOf<PodcastChapter>()

        var event = parser.eventType
        while (event!= XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name?.lowercase(Locale.US)?: ""
                    when {
                        name == "item" || name == "entry" -> {
                            inItem = true
                            title = ""; guid = ""; audio = ""; pubDate = ""
                            duration = ""; desc = ""; epCover = ""
                            chaptersUrl = ""; pscChapters = mutableListOf()
                        }
                        name == "image" &&!inItem -> inImage = true
                        name == "enclosure" && inItem -> {
                            val type = parser.getAttributeValue(null, "type")?: ""
                            val u = parser.getAttributeValue(null, "url")?: ""
                            // 只认音频 enclosure；type 缺失时按扩展名兜底
                            if (u.isNotBlank() && (type.startsWith("audio") ||
                                    type.isBlank() && isAudioUrl(u))
                            ) audio = u
                        }
                        name == "link" && inItem -> {
                            // Atom: <link rel="enclosure" type="audio/.." href="..">
                            val rel = parser.getAttributeValue(null, "rel")?: ""
                            val type = parser.getAttributeValue(null, "type")?: ""
                            val href = parser.getAttributeValue(null, "href")?: ""
                            if (rel == "enclosure" && type.startsWith("audio") &&
                                href.isNotBlank()
                            ) audio = href
                        }
                        name == "itunes:image" -> {
                            val href = parser.getAttributeValue(null, "href")?: ""
                            if (href.isNotBlank()) {
                                if (inItem) epCover = href else feedCover = href
                            }
                        }
                        name == "podcast:chapters" && inItem -> {
                            chaptersUrl =
                            parser.getAttributeValue(null, "url")?: ""
                        }
                        name == "psc:chapter" && inItem -> {
                            val start = parser.getAttributeValue(null, "start")?: ""
                            val t = parser.getAttributeValue(null, "title")?: ""
                            val ms = parseTimestampMs(start)
                            if (ms >= 0 && t.isNotBlank()) {
                                pscChapters.add(PodcastChapter(ms, t.trim()))
                            }
                        }
                        name in TEXT_TAGS -> {
                            // 文本型标签：读到 END_TAG 为止的文本。容器标签（channel/rss 等）
                            // 不在表里、正常下钻，绝不能 readText 把整个频道吞掉。
                            val text = readText(parser)
                            when {
                                inItem && name == "title" -> title = text
                                inItem && (name == "guid" || name == "id") ->
                                if (guid.isBlank()) guid = text
                                inItem && (name == "pubdate" || name == "published" ||
                                    name == "updated") ->
                                if (pubDate.isBlank()) pubDate = text
                                inItem && name == "itunes:duration" -> duration = text
                                inItem && (name == "description" ||
                                    name == "itunes:summary" || name == "summary" ||
                                    name == "content:encoded") ->
                                if (text.length > desc.length) desc = text
                                !inItem && name == "title" ->
                                if (feedTitle.isBlank()) feedTitle = text
                                !inItem && (name == "itunes:author" ||
                                    name == "author" || name == "managingeditor") ->
                                if (feedAuthor.isBlank()) feedAuthor = text
                                !inItem && (name == "description" ||
                                    name == "itunes:summary" || name == "subtitle") ->
                                if (text.length > feedDesc.length) feedDesc = text
                                inImage && name == "url" ->
                                if (feedCover.isBlank()) feedCover = text
                            }
                            // readText 已推进到该标签 END_TAG，跳过 next 的重复处理
                            event = parser.eventType
                            continue
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val name = parser.name?.lowercase(Locale.US)?: ""
                    when {
                        name == "image" -> inImage = false
                        (name == "item" || name == "entry") && inItem -> {
                            inItem = false
                            if (audio.isNotBlank()) {
                                val cleanDesc = stripHtml(desc)
                                val chapters = when {
                                    pscChapters.isNotEmpty() ->
                                    pscChapters.sortedBy { it.startMs}
                                    else -> chaptersFromDescription(cleanDesc)
                                }
                                episodes.add(
                                    PodcastEpisode(
                                        id = podcastHash(guid.ifBlank { audio}),
                                        title = stripHtml(title).ifBlank { "未命名节目"},
                                        audioUrl = audio,
                                        publishedAt = parsePubDate(pubDate),
                                        durationMs = parseDurationMs(duration),
                                        description = cleanDesc.take(2000),
                                        coverUrl = epCover,
                                        chaptersUrl = chaptersUrl,
                                        chapters = chapters,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }
        if (episodes.isEmpty()) {
            throw IllegalStateException(
                "这个地址里没找到带音频的节目，确认它是播客 RSS 订阅地址",
            )
        }
        return PodcastFeed(
            feedUrl = feedUrl,
            title = stripHtml(feedTitle).ifBlank { "未命名播客"},
            author = stripHtml(feedAuthor),
            description = stripHtml(feedDesc).take(1000),
            coverUrl = feedCover,
            episodes = episodes.sortedByDescending { it.publishedAt},
            fetchedAt = System.currentTimeMillis(),
        )
    }

    /** 读当前 START_TAG 的纯文本（嵌套标签的文本一并拼上）。 */
    private fun readText(parser: XmlPullParser): String {
        val sb = StringBuilder()
        var depth = 1
        var event = parser.next()
        while (event!= XmlPullParser.END_DOCUMENT && depth > 0) {
            when (event) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.TEXT, XmlPullParser.CDSECT ->
                if (depth == 1) sb.append(parser.text?: "")
            }
            if (depth > 0) event = parser.next()
        }
        return sb.toString().trim()
    }

    private fun isAudioUrl(u: String): Boolean {
        val path = u.substringBefore('?').lowercase(Locale.US)
        return listOf(".mp3", ".m4a", ".aac", ".ogg", ".opus", ".wav", ".flac")
        .any { path.endsWith(it)}
    }

    internal fun stripHtml(s: String): String = s
    .replace(Regex("(?is)<br\\s*/?>"), "\n")
    .replace(Regex("(?is)</p>"), "\n")
    .replace(Regex("(?s)<[^>]+>"), "")
    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
    .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
    .lines().map { it.trim()}.filter { it.isNotEmpty()}
    .joinToString("\n")

    /** itunes:duration：秒数 / mm:ss / hh:mm:ss。 */
    internal fun parseDurationMs(s: String): Long {
        val t = s.trim()
        if (t.isBlank()) return 0
        t.toLongOrNull()?.let { return it * 1000}
        val parts = t.split(":").mapNotNull { it.trim().toLongOrNull()}
        if (parts.isEmpty() || parts.size!= t.split(":").size) return 0
        var sec = 0L
        for (p in parts) sec = sec * 60 + p
        return sec * 1000
    }

    /** "00:12:34" / "12:34" → 毫秒，解析不了返回 -1。 */
    internal fun parseTimestampMs(s: String): Long {
        val m = Regex("""^(?:(\d+):)?([0-5]?\d):([0-5]\d)(?:\.\d+)?$""")
        .matchEntire(s.trim())?: return -1
        val h = m.groupValues[1].toLongOrNull()?: 0
        return ((h * 60 + m.groupValues[2].toLong()) * 60 +
            m.groupValues[3].toLong()) * 1000
    }

    /**
    * 简介里成行的时间戳章节，如「00:03:20 开场」。
    * 至少 3 行、时间递增才认，避免把正文里偶然出现的时间当章节。
    */
    internal fun chaptersFromDescription(desc: String): List<PodcastChapter> {
        val re = Regex(
            """^\s*[\[(]?\s*[-—:：、.．]?\s*(.+)$""",
        )
        val out = mutableListOf<PodcastChapter>()
        for (line in desc.lines()) {
            val m = re.matchEntire(line.trim())?: continue
            val ms = parseTimestampMs(m.groupValues[1])
            val title = m.groupValues[2].trim()
            if (ms >= 0 && title.isNotBlank() && title.length <= 80) {
                out.add(PodcastChapter(ms, title))
            }
        }
        if (out.size < 3) return emptyList()
        val sorted = out.sortedBy { it.startMs}
        // 时间戳必须大体递增且首章不太靠后，否则多半不是章节表
        if (sorted.first().startMs > 10 * 60_000) return emptyList()
        return sorted.distinctBy { it.startMs}
    }

    private fun parsePubDate(s: String): Long {
        val t = s.trim()
        if (t.isBlank()) return 0
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "yyyy-MM-dd'T'HH:mm:ssZ",
            "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
            "yyyy-MM-dd HH:mm:ss",
        )
        for (p in patterns) {
            try {
                // ISO 的 +08:00 冒号去掉才能被 Z 解析
                val normalized = if (p.contains("'T'"))
                t.replace(Regex("""([+-]\d{2}):(\d{2})$"""), "$1$2")
                .replace("Z", "+0000") else t
                return SimpleDateFormat(p, Locale.US).parse(normalized)?.time?: 0
            } catch (_: Exception) { /* 试下一个格式 */}
        }
        return 0
    }
}
