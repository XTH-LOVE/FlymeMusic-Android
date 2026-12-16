package com.xthlove.flymemusic.data

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar

/**
 * 第四批 A（36–40）的本地存储，独立 JSON 文件
 * （flyme-batch4a.json），不动主 Store 结构，与
 * CreativeAStore / ContentStore 同一套路。
 *
 * 隐私口径：
 * - 心情日记正文只存本文件（应用私有目录），不进主 Store，
 *   因此也不进设置页的备份导出；删 App / 清数据即消失。
 * - 只有用户在日记页显式打开「AI 理解日记」开关时，正文才会
 *   发给当前配置的 AI 服务（见 MoodDiaryPage），默认关。
 * - 专注记录、双人对战战绩、歌单封面元数据同样只存本地。
 * - 生成的歌单封面 PNG 存 filesDir/playlist-covers/。
 */

// ---------------- 36 心情日记 ----------------

/** 心情档位：本地规则配乐的搜索词与展示色相都在这里，纯数据可单测。 */
enum class MoodKind(
    val id: String,
    val label: String,
    /** 本地规则配乐搜索词（真实音源搜索用，不是写死的歌单）。 */
    val queries: List<String>,
    val hue: Float,
) {
    HAPPY("happy", "开心", listOf("欢快 华语流行", "元气 流行", "快乐 歌曲"), 42f),
    CALM("calm", "平静", listOf("治愈 轻音乐", "舒缓 钢琴", "安静 民谣"), 165f),
    SAD("sad", "难过", listOf("伤感 情歌", "治愈 慢歌", "emo 华语"), 215f),
    ANXIOUS("anxious", "焦虑", listOf("放松 纯音乐", "冥想 钢琴", "舒缓 轻音乐"), 190f),
    TIRED("tired", "疲惫", listOf("治愈 慢歌", "睡前 轻音乐", "温柔 民谣"), 265f),
    MISSING("missing", "想念", listOf("想念 情歌", "思念 华语流行", "异地恋 歌曲"), 330f),
    EXCITED("excited", "兴奋", listOf("燃 华语流行", "动感 流行", "热血 歌曲"), 8f),
    FOCUSED("focused", "专注", listOf("专注 纯音乐", "钢琴 纯音乐", "lofi 纯音乐"), 140f),
    ;

    companion object {
        fun fromId(id: String): MoodKind = entries.firstOrNull { it.id == id } ?: CALM
    }
}

/**
 * 本地规则配乐：心情基础词 + 日记正文关键词命中追加的词。
 * 全程本地字符串匹配，正文不出设备。返回去重后至多 4 个搜索词，
 * 供真实音源搜索（AiEngine.buildPlaylistPreview / searchMulti）。
 */
fun moodQueriesLocal(mood: MoodKind, diaryText: String): List<String> {
    val keywordRules: List<Pair<List<String>, String>> = listOf(
        listOf("雨", "下雨", "阴天") to "雨天 歌曲",
        listOf("夜", "失眠", "凌晨", "睡不着") to "深夜 治愈",
        listOf("海", "海边", "夏天", "夏日") to "夏日 清新",
        listOf("冬", "雪", "冷") to "冬日 温暖 歌曲",
        listOf("工作", "加班", "上班", "开会") to "工作 放松 轻音乐",
        listOf("考试", "学习", "复习", "作业") to "学习 纯音乐",
        listOf("跑步", "健身", "运动") to "运动 燃 歌曲",
        listOf("她", "他", "喜欢", "恋爱", "女朋友", "男朋友") to "甜蜜 情歌",
        listOf("家", "回家", "爸妈", "妈妈", "爸爸") to "思乡 歌曲",
        listOf("旅行", "路上", "远方", "出发") to "旅行 民谣",
        listOf("生日") to "生日 快乐 歌曲",
        listOf("毕业", "告别", "再见") to "毕业 告别 歌曲",
        listOf("咖啡", "下午茶") to "咖啡馆 爵士 轻音乐",
        listOf("累", "疲惫", "撑不住") to "治愈 慢歌",
        listOf("哭", "眼泪", "难受") to "伤感 治愈",
        listOf("开心", "快乐", "哈哈", "好消息") to "欢快 流行",
    )
    val out = mutableListOf<String>()
    for ((words, query) in keywordRules) {
        if (words.any { diaryText.contains(it) } && query !in out) out.add(query)
        if (out.size >= 2) break
    }
    for (q in mood.queries) {
        if (q !in out) out.add(q)
        if (out.size >= 4) break
    }
    return out.take(4)
}

data class MoodDiaryEntry(
    val id: String,
    val moodId: String,
    val text: String,
    /** 配乐理由：AI 生成或本地规则说明，如实标注来源。 */
    val reason: String = "",
    /** 是否用了 AI 理解正文（用户显式开启时才为 true）。 */
    val aiUsed: Boolean = false,
    /** 当时配的真实歌曲快照，列表回看时可原样重播。 */
    val tracks: List<Track> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
) {
    val mood: MoodKind get() = MoodKind.fromId(moodId)
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("moodId", moodId); put("text", text)
        put("reason", reason); put("aiUsed", aiUsed)
        put("tracks", JSONArray(tracks.map { it.toJson() }))
        put("createdAt", createdAt)
    }
    companion object {
        fun fromJson(o: JSONObject): MoodDiaryEntry {
            val arr = o.optJSONArray("tracks")
            val list = mutableListOf<Track>()
            if (arr != null) for (i in 0 until arr.length()) {
                runCatching { list.add(Track.fromJson(arr.getJSONObject(i))) }
            }
            return MoodDiaryEntry(
                id = o.optString("id"), moodId = o.optString("moodId", "calm"),
                text = o.optString("text"), reason = o.optString("reason"),
                aiUsed = o.optBoolean("aiUsed"), tracks = list,
                createdAt = o.optLong("createdAt"),
            )
        }
    }
}

// ---------------- 38 双人猜歌对战 ----------------

/** 对战计分（纯函数）：答对基础分随前奏变短升高 + 速度奖励 + 连对奖励。 */
fun duelScore(snippetSec: Int, answerMs: Long, streakBefore: Int): Int {
    val base = when {
        snippetSec <= 3 -> 150
        snippetSec <= 5 -> 120
        else -> 100
    }
    val speedBonus = (20 - (answerMs / 1000).toInt()).coerceIn(0, 20)
    val streakBonus = (streakBefore * 10).coerceAtMost(40)
    return base + speedBonus + streakBonus
}

/** 胜负判定（纯函数）：返回 0 / 1 为胜方下标，-1 为平局。 */
fun duelWinner(scoreA: Int, scoreB: Int): Int = when {
    scoreA > scoreB -> 0
    scoreB > scoreA -> 1
    else -> -1
}

data class DuelRecord(
    val id: String,
    val nameA: String,
    val nameB: String,
    val scoreA: Int,
    val scoreB: Int,
    val correctA: Int,
    val correctB: Int,
    val roundsEach: Int,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val winner: Int get() = duelWinner(scoreA, scoreB)
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("nameA", nameA); put("nameB", nameB)
        put("scoreA", scoreA); put("scoreB", scoreB)
        put("correctA", correctA); put("correctB", correctB)
        put("roundsEach", roundsEach); put("createdAt", createdAt)
    }
    companion object {
        fun fromJson(o: JSONObject) = DuelRecord(
            id = o.optString("id"), nameA = o.optString("nameA"),
            nameB = o.optString("nameB"), scoreA = o.optInt("scoreA"),
            scoreB = o.optInt("scoreB"), correctA = o.optInt("correctA"),
            correctB = o.optInt("correctB"), roundsEach = o.optInt("roundsEach"),
            createdAt = o.optLong("createdAt"),
        )
    }
}

// ---------------- 40 专注模式 ----------------

data class FocusRecord(
    val id: String,
    val startedAt: Long,
    /** 计划专注分钟数。 */
    val plannedMin: Int,
    /** 实际专注秒数（提前结束按真实时长记，不凑整）。 */
    val actualSec: Long,
    /** 是否完整走完一个专注期。 */
    val completed: Boolean,
    val musicStyle: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("startedAt", startedAt); put("plannedMin", plannedMin)
        put("actualSec", actualSec); put("completed", completed)
        put("musicStyle", musicStyle)
    }
    companion object {
        fun fromJson(o: JSONObject) = FocusRecord(
            id = o.optString("id"), startedAt = o.optLong("startedAt"),
            plannedMin = o.optInt("plannedMin"), actualSec = o.optLong("actualSec"),
            completed = o.optBoolean("completed"),
            musicStyle = o.optString("musicStyle"),
        )
    }
}

data class FocusStats(
    val todayMin: Long,
    val weekMin: Long,
    val totalMin: Long,
    val completedCount: Int,
    val totalCount: Int,
    /** 连续有专注记录的天数（含今天；今天还没记录时从昨天起算）。 */
    val streakDays: Int,
)

/** 专注统计（纯函数，nowMs 可注入便于单测）。 */
fun focusStats(records: List<FocusRecord>, nowMs: Long): FocusStats {
    fun dayStart(ms: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = ms
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
    val today = dayStart(nowMs)
    val weekStart = today - 6L * 24 * 3600 * 1000
    val todayMin = records.filter { it.startedAt >= today }.sumOf { it.actualSec } / 60
    val weekMin = records.filter { it.startedAt >= weekStart }.sumOf { it.actualSec } / 60
    val totalMin = records.sumOf { it.actualSec } / 60
    val days = records.map { dayStart(it.startedAt) }.toSet()
    var streak = 0
    var cursor = if (today in days) today else today - 24L * 3600 * 1000
    while (cursor in days) {
        streak++
        cursor -= 24L * 3600 * 1000
    }
    return FocusStats(
        todayMin = todayMin, weekMin = weekMin, totalMin = totalMin,
        completedCount = records.count { it.completed },
        totalCount = records.size, streakDays = streak,
    )
}

// ---------------- 39 歌单封面 ----------------

data class PlaylistCoverMeta(
    val playlistId: String,
    /** 样式 id：collage / gradient / vinyl / type（见 PlaylistCoverGenPage）。 */
    val styleId: String,
    val seed: Int,
    /** 封面副标题（AI 文案或本地规则生成，来源在页面明说）。 */
    val subtitle: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("playlistId", playlistId); put("styleId", styleId)
        put("seed", seed); put("subtitle", subtitle); put("updatedAt", updatedAt)
    }
    companion object {
        fun fromJson(o: JSONObject) = PlaylistCoverMeta(
            playlistId = o.optString("playlistId"),
            styleId = o.optString("styleId", "collage"),
            seed = o.optInt("seed"), subtitle = o.optString("subtitle"),
            updatedAt = o.optLong("updatedAt"),
        )
    }
}

// ---------------- 存储本体 ----------------

class Batch4AStore private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "flyme-batch4a.json")
    private var root: JSONObject = try {
        if (file.exists()) JSONObject(file.readText()) else JSONObject()
    } catch (_: Exception) { JSONObject() }

    @Synchronized
    private fun save() {
        try { file.writeText(root.toString()) } catch (_: Exception) { /* 写失败忽略 */ }
    }

    // ---- 36 日记 ----
    private val _diary = MutableStateFlow(loadDiary())
    val diary: StateFlow<List<MoodDiaryEntry>> = _diary

    private fun loadDiary(): List<MoodDiaryEntry> {
        val arr = root.optJSONArray("diary") ?: return emptyList()
        return (0 until arr.length())
            .mapNotNull { runCatching { MoodDiaryEntry.fromJson(arr.getJSONObject(it)) }.getOrNull() }
            .filter { it.id.isNotBlank() }
            .sortedByDescending { it.createdAt }
    }

    fun addDiary(entry: MoodDiaryEntry) {
        _diary.value = (listOf(entry) + _diary.value).take(500)
        root.put("diary", JSONArray(_diary.value.map { it.toJson() })); save()
    }

    fun removeDiary(id: String) {
        _diary.value = _diary.value.filter { it.id != id }
        root.put("diary", JSONArray(_diary.value.map { it.toJson() })); save()
    }

    fun clearDiary() {
        _diary.value = emptyList()
        root.put("diary", JSONArray()); save()
    }

    // ---- 38 对战战绩 ----
    private val _duels = MutableStateFlow(loadDuels())
    val duels: StateFlow<List<DuelRecord>> = _duels

    private fun loadDuels(): List<DuelRecord> {
        val arr = root.optJSONArray("duels") ?: return emptyList()
        return (0 until arr.length())
            .mapNotNull { runCatching { DuelRecord.fromJson(arr.getJSONObject(it)) }.getOrNull() }
            .sortedByDescending { it.createdAt }
    }

    fun addDuel(record: DuelRecord) {
        _duels.value = (listOf(record) + _duels.value).take(200)
        root.put("duels", JSONArray(_duels.value.map { it.toJson() })); save()
    }

    /** 某名字累计胜场（同名视为同一人，页面明说）。 */
    fun duelWins(name: String): Int = _duels.value.count {
        (it.winner == 0 && it.nameA == name) || (it.winner == 1 && it.nameB == name)
    }

    // ---- 40 专注记录 ----
    private val _focusRecords = MutableStateFlow(loadFocus())
    val focusRecords: StateFlow<List<FocusRecord>> = _focusRecords

    private fun loadFocus(): List<FocusRecord> {
        val arr = root.optJSONArray("focus") ?: return emptyList()
        return (0 until arr.length())
            .mapNotNull { runCatching { FocusRecord.fromJson(arr.getJSONObject(it)) }.getOrNull() }
            .sortedByDescending { it.startedAt }
    }

    fun addFocusRecord(record: FocusRecord) {
        _focusRecords.value = (listOf(record) + _focusRecords.value).take(2000)
        root.put("focus", JSONArray(_focusRecords.value.map { it.toJson() })); save()
    }

    // ---- 39 歌单封面 ----
    private val _coverMeta = MutableStateFlow(loadCoverMeta())
    val coverMeta: StateFlow<Map<String, PlaylistCoverMeta>> = _coverMeta

    /** 封面文件变化计数，列表页据此重读图片（文件路径不变、内容变）。 */
    private val _coverVersion = MutableStateFlow(0)
    val coverVersion: StateFlow<Int> = _coverVersion

    private fun loadCoverMeta(): Map<String, PlaylistCoverMeta> {
        val obj = root.optJSONObject("playlistCovers") ?: return emptyMap()
        val out = mutableMapOf<String, PlaylistCoverMeta>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            runCatching { PlaylistCoverMeta.fromJson(obj.getJSONObject(k)) }
                .getOrNull()?.let { out[k] = it }
        }
        return out
    }

    private fun coverDir(): File =
        File(appContext.filesDir, "playlist-covers").apply { mkdirs() }

    /** 歌单封面文件（可能不存在；id 做文件名安全化）。 */
    fun coverFile(playlistId: String): File {
        val safe = playlistId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(coverDir(), "$safe.png")
    }

    fun hasCover(playlistId: String): Boolean =
        _coverMeta.value.containsKey(playlistId) && coverFile(playlistId).exists()

    /** 应用生成封面：写 PNG + 元数据，返回是否成功。调用方放 IO 线程。 */
    @Synchronized
    fun saveCover(meta: PlaylistCoverMeta, bitmap: Bitmap): Boolean {
        val ok = try {
            FileOutputStream(coverFile(meta.playlistId)).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } catch (_: Exception) { false }
        if (!ok) return false
        _coverMeta.value = _coverMeta.value + (meta.playlistId to meta)
        val obj = JSONObject()
        _coverMeta.value.values.forEach { obj.put(it.playlistId, it.toJson()) }
        root.put("playlistCovers", obj); save()
        _coverVersion.value += 1
        return true
    }

    @Synchronized
    fun removeCover(playlistId: String) {
        runCatching { coverFile(playlistId).delete() }
        _coverMeta.value = _coverMeta.value - playlistId
        val obj = JSONObject()
        _coverMeta.value.values.forEach { obj.put(it.playlistId, it.toJson()) }
        root.put("playlistCovers", obj); save()
        _coverVersion.value += 1
    }

    companion object {
        @Volatile private var instance: Batch4AStore? = null
        fun get(context: Context): Batch4AStore =
            instance ?: synchronized(this) {
                instance ?: Batch4AStore(context.applicationContext).also { instance = it }
            }
    }
}

// ---------------- 设置键（挂 Store 通用 settings，不改 Store 本体） ----------------

/** 36 是否允许把日记正文发给 AI 理解配乐，默认关（隐私）。 */
var Store.diaryAiOptIn: Boolean
    get() = getBoolean("diaryAiOptIn", false)
    set(v) = putBoolean("diaryAiOptIn", v)

/** 40 专注时长（分钟）5..90，默认 25。 */
var Store.focusWorkMin: Int
    get() = getInt("focusWorkMin", 25).coerceIn(5, 90)
    set(v) = putInt("focusWorkMin", v.coerceIn(5, 90))

/** 40 休息时长（分钟）1..30，默认 5。 */
var Store.focusBreakMin: Int
    get() = getInt("focusBreakMin", 5).coerceIn(1, 30)
    set(v) = putInt("focusBreakMin", v.coerceIn(1, 30))

/** 40 目标轮次 1..8，默认 4。 */
var Store.focusTargetCycles: Int
    get() = getInt("focusTargetCycles", 4).coerceIn(1, 8)
    set(v) = putInt("focusTargetCycles", v.coerceIn(1, 8))

/** 40 专注音乐风格：piano / light / lofi / ambient。 */
var Store.focusMusicStyle: String
    get() = getString("focusMusicStyle", "piano")
    set(v) = putString("focusMusicStyle", v)

/** 40 休息结束自动开始下一轮专注，默认开。 */
var Store.focusAutoNext: Boolean
    get() = getBoolean("focusAutoNext", true)
    set(v) = putBoolean("focusAutoNext", v)

/** 40 休息期暂停音乐，默认开（关 = 休息也继续播）。 */
var Store.focusPauseOnBreak: Boolean
    get() = getBoolean("focusPauseOnBreak", true)
    set(v) = putBoolean("focusPauseOnBreak", v)

/** 40 阶段结束提示音，默认开。 */
var Store.focusEndSound: Boolean
    get() = getBoolean("focusEndSound", true)
    set(v) = putBoolean("focusEndSound", v)

/** 40 阶段结束震动，默认开（需 VIBRATE 权限，见报告共享改动）。 */
var Store.focusEndVibrate: Boolean
    get() = getBoolean("focusEndVibrate", true)
    set(v) = putBoolean("focusEndVibrate", v)
