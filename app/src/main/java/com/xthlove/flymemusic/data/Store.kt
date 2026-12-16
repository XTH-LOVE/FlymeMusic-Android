package com.xthlove.flymemusic.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.Locale

/**
 * 当日发现页缓存：推荐池子 + 当日展示批次 + 歌曲池/展示 + 榜单。
 * 任一板块为空表示那块当日还没成功拉到，UI 只补拉缺失板块。
 */
data class DailyDiscoverCache(
    val pool: List<PlaylistSummary> = emptyList(),
    val recommend: List<PlaylistSummary> = emptyList(),
    val moreRecommend: List<PlaylistSummary> = emptyList(),
    val songPool: List<Track> = emptyList(),
    val recSongs: List<Track> = emptyList(),
    val newSongs: List<Track> = emptyList(),
    val toplists: List<PlaylistSummary> = emptyList(),
)

/** 当日歌单广场某分类缓存：已加载列表 + 分页游标。 */
data class DailySquareCache(
    val playlists: List<PlaylistSummary>,
    val nextOffset: Int,
    val endReached: Boolean,
)

/**
 * 本地持久化：单 JSON 文件 + StateFlow。收藏/最近/播放记录/自建歌单/
 * 保存的歌单/搜索历史/设置/网易云 cookie 全部在这里。
 */
class Store(context: Context) {
    private val file = File(context.filesDir, "flyme-store.json")

    /** GD 搜索/歌词/封面磁盘缓存目录（降请求量，防风控）。 */
    val gdCacheDir: File = File(context.cacheDir, "gd-cache").apply { mkdirs() }
    private var root: JSONObject = load()

    private fun load(): JSONObject = try {
        if (file.exists()) JSONObject(file.readText()) else JSONObject()
    } catch (e: Exception) { JSONObject() }

    @Synchronized
    private fun save() {
        try { file.writeText(root.toString()) } catch (e: Exception) { /* 忽略写失败 */ }
    }

    // ---------- 通用 ----------
    private fun trackList(key: String): MutableList<Track> {
        val arr = root.optJSONArray(key) ?: return mutableListOf()
        return (0 until arr.length()).map { Track.fromJson(arr.getJSONObject(it)) }.toMutableList()
    }
    private fun putTrackList(key: String, list: List<Track>) {
        root.put(key, JSONArray(list.map { it.toJson() })); save()
    }

    // ---------- 收藏 ----------
    private val _favorites = MutableStateFlow<List<Track>>(trackList("favorites"))
    val favorites: StateFlow<List<Track>> = _favorites
    fun isFavorite(track: Track) = _favorites.value.any { it.key == track.key }
    fun toggleFavorite(track: Track): Boolean {
        val list = _favorites.value.toMutableList()
        val removed = list.removeAll { it.key == track.key }
        if (!removed) list.add(0, track)
        _favorites.value = list; putTrackList("favorites", list)
        return !removed
    }

    // ---------- 最近播放 ----------
    private val _recents = MutableStateFlow<List<Track>>(trackList("recents"))
    val recents: StateFlow<List<Track>> = _recents
    fun addRecent(track: Track) {
        val list = _recents.value.toMutableList()
        list.removeAll { it.key == track.key }
        list.add(0, track)
        val trimmed = list.take(100)
        _recents.value = trimmed; putTrackList("recents", trimmed)
    }
    fun clearRecents() { _recents.value = emptyList(); putTrackList("recents", emptyList()) }

    // ---------- 播放记录（统计） ----------
    private val _events = MutableStateFlow(loadEvents())
    val events: StateFlow<List<PlayEvent>> = _events
    private fun loadEvents(): List<PlayEvent> {
        val arr = root.optJSONArray("events") ?: return emptyList()
        return (0 until arr.length()).map { PlayEvent.fromJson(arr.getJSONObject(it)) }
    }
    fun addEvent(e: PlayEvent) {
        val list = (_events.value + e).takeLast(5000)
        _events.value = list
        root.put("events", JSONArray(list.map { it.toJson() })); save()
    }

    // ---------- 自建歌单 ----------
    private val _userPlaylists = MutableStateFlow(loadUserPlaylists())
    val userPlaylists: StateFlow<List<UserPlaylist>> = _userPlaylists
    private fun loadUserPlaylists(): List<UserPlaylist> {
        val arr = root.optJSONArray("userPlaylists") ?: return emptyList()
        return (0 until arr.length()).map { UserPlaylist.fromJson(arr.getJSONObject(it)) }
    }
    private fun saveUserPlaylists() {
        root.put("userPlaylists", JSONArray(_userPlaylists.value.map { it.toJson() })); save()
    }
    fun createPlaylist(name: String): UserPlaylist {
        val p = UserPlaylist("u${System.currentTimeMillis()}", name)
        _userPlaylists.value = _userPlaylists.value + p; saveUserPlaylists(); return p
    }
    fun deletePlaylist(id: String) {
        _userPlaylists.value = _userPlaylists.value.filter { it.id != id }; saveUserPlaylists()
    }
    fun renamePlaylist(id: String, name: String) {
        _userPlaylists.value.firstOrNull { it.id == id }?.name = name
        _userPlaylists.value = _userPlaylists.value.toList(); saveUserPlaylists()
    }
    fun addToPlaylist(id: String, track: Track) {
        val p = _userPlaylists.value.firstOrNull { it.id == id } ?: return
        if (p.tracks.none { it.key == track.key }) p.tracks.add(track)
        _userPlaylists.value = _userPlaylists.value.toList(); saveUserPlaylists()
    }
    fun removeFromPlaylist(id: String, trackKey: String) {
        val p = _userPlaylists.value.firstOrNull { it.id == id } ?: return
        p.tracks.removeAll { it.key == trackKey }
        _userPlaylists.value = _userPlaylists.value.toList(); saveUserPlaylists()
    }

    // ---------- 保存的在线歌单 ----------
    private val _savedPlaylists = MutableStateFlow(loadSaved())
    val savedPlaylists: StateFlow<List<PlaylistSummary>> = _savedPlaylists
    private fun loadSaved(): List<PlaylistSummary> {
        val arr = root.optJSONArray("savedPlaylists") ?: return emptyList()
        return (0 until arr.length()).map { PlaylistSummary.fromJson(arr.getJSONObject(it)) }
    }
    fun isSavedPlaylist(p: PlaylistSummary) =
        _savedPlaylists.value.any { it.source == p.source && it.id == p.id }
    fun toggleSavedPlaylist(p: PlaylistSummary): Boolean {
        val list = _savedPlaylists.value.toMutableList()
        val removed = list.removeAll { it.source == p.source && it.id == p.id }
        if (!removed) list.add(0, p)
        _savedPlaylists.value = list
        root.put("savedPlaylists", JSONArray(list.map { it.toJson() })); save()
        return !removed
    }

    // ---------- 搜索历史 ----------
    private val _searchHistory = MutableStateFlow(
        root.optJSONArray("searchHistory").toStringList())
    val searchHistory: StateFlow<List<String>> = _searchHistory
    fun addSearchHistory(q: String) {
        if (q.isBlank()) return
        val list = (listOf(q) + _searchHistory.value.filter { it != q }).take(20)
        _searchHistory.value = list
        root.put("searchHistory", JSONArray(list)); save()
    }
    fun clearSearchHistory() {
        _searchHistory.value = emptyList()
        root.put("searchHistory", JSONArray()); save()
    }

    // ---------- 设置 ----------
    private fun settings(): JSONObject =
        root.optJSONObject("settings") ?: JSONObject().also { root.put("settings", it) }
    fun getString(key: String, def: String): String = settings().optString(key, def)
    fun putString(key: String, v: String) { settings().put(key, v); save(); bumpSettings() }
    fun getBoolean(key: String, def: Boolean): Boolean = settings().optBoolean(key, def)
    fun putBoolean(key: String, v: Boolean) { settings().put(key, v); save(); bumpSettings() }
    fun getInt(key: String, def: Int): Int = settings().optInt(key, def)
    fun putInt(key: String, v: Int) { settings().put(key, v); save(); bumpSettings() }
    fun getFloat(key: String, def: Float): Float =
        settings().optDouble(key, def.toDouble()).toFloat()
    fun putFloat(key: String, v: Float) { settings().put(key, v.toDouble()); save(); bumpSettings() }

    private val _settingsVersion = MutableStateFlow(0)
    val settingsVersion: StateFlow<Int> = _settingsVersion
    private fun bumpSettings() { _settingsVersion.value += 1 }

    // 设置键
    var gapless: Boolean
        get() = getBoolean("gapless", true)
        set(v) = putBoolean("gapless", v)
    var darkMode: String // system / light / dark
        get() = getString("darkMode", "system")
        set(v) = putString("darkMode", v)
    var oledBlack: Boolean // 深色模式下纯黑背景
        get() = getBoolean("oledBlack", false)
        set(v) = putBoolean("oledBlack", v)
    var aiPersona: String // gentle / sharp / chuuni
        get() = getString("aiPersona", "gentle")
        set(v) = putString("aiPersona", v)
    var autoplayNext: Boolean
        get() = getBoolean("autoplayNext", true)
        set(v) = putBoolean("autoplayNext", v)
    /**
     * 统一播放模式（PlayerController.PlayMode 的 name）：
     * SEQUENCE / REPEAT_ALL / REPEAT_ONE / SHUFFLE。
     * 默认 REPEAT_ALL，保持旧版「列表循环」默认。
     */
    var playMode: String
        get() = getString("playMode", "REPEAT_ALL")
        set(v) = putString("playMode", v)
    var lyricBlur: Boolean
        get() = getBoolean("lyricBlur", true)
        set(v) = putBoolean("lyricBlur", v)
    var ambientMotion: Boolean
        get() = getBoolean("ambientMotion", true)
        set(v) = putBoolean("ambientMotion", v)
    /**
     * 封面节拍律动：ExoPlayer PCM 频谱/鼓点分析驱动唱片呼吸与光晕
     * （player/SpectrumAnalyzer.kt，免录音权限）。默认开；
     * 与 ambientMotion 叠加生效（动态效果关或系统动画缩放为 0 时停）。
     */
    var beatPulse: Boolean
        get() = getBoolean("beatPulse", true)
        set(v) = putBoolean("beatPulse", v)
    /** 歌词舞台模式（提词器大字 + 封面虚化背景），记住上次选择。 */
    var lyricStageMode: Boolean
        get() = getBoolean("lyricStageMode", false)
        set(v) = putBoolean("lyricStageMode", v)
    /**
     * 按专辑封面定全局颜色（原「跟随歌曲取色」实验开关合并至此，
     * 沿用同一键，老用户开关状态不丢）：浅色模式下全站随当前封面取色，
     * 深色模式自动不启用。注入与生效范围见 AppRoot.GlobalTintProvider。
     */
    var dynamicAccent: Boolean
        get() = getBoolean("dynamicAccent", false)
        set(v) = putBoolean("dynamicAccent", v)
    /**
     * 首次进入同意书：已同意的条款版本（见 ui/ConsentPage.kt CONSENT_VERSION）。
     * 0 = 从未同意；条款重大变更升版本后老用户重新弹同意页。
     */
    var consentVersion: Int
        get() = getInt("consentVersion", 0)
        set(v) = putInt("consentVersion", v)
    /** 同意时间（epoch 毫秒字符串），回看页展示用。 */
    var consentAcceptedAt: String
        get() = getString("consentAcceptedAt", "")
        set(v) = putString("consentAcceptedAt", v)
    // ---------- 系统功能首次使用确认（见 ui/SystemGate.kt） ----------
    /** 状态："" 从未确认 / "confirmed" 已确认 / "declined" 已拒绝（不再骚扰）。 */
    fun systemGateState(key: String): String = getString("sysGate_$key", "")
    fun setSystemGateState(key: String, state: String) = putString("sysGate_$key", state)
    /** 设置页重置：清掉全部确认记录，各功能首次使用重新弹说明。 */
    fun resetSystemGates() {
        val settings = settings()
        val keys = mutableListOf<String>()
        val it = settings.keys()
        while (it.hasNext()) {
            val k = it.next()
            if (k.startsWith("sysGate_")) keys.add(k)
        }
        keys.forEach { settings.remove(it) }
        save(); bumpSettings()
    }
    val systemGateConfirmedCount: Int
        get() {
            var n = 0
            val it = settings().keys()
            while (it.hasNext()) {
                val k = it.next()
                if (k.startsWith("sysGate_") && settings().optString(k) == "confirmed") n++
            }
            return n
        }

    var lyricScale: Float
        get() = getFloat("lyricScale", 1f)
        set(v) = putFloat("lyricScale", v)
    /**
     * 歌词翻译副行开关，默认关（只显示原文）。
     * 换新键 lyricTransV2：旧版默认开且双语合并歌词把翻译当主行显示，
     * 用户反馈「不想要翻译还是显示」，新键让所有人回到默认关，
     * 想看翻译再手动打开（打开后持久化）。
     */
    var lyricTrans: Boolean
        get() = getBoolean("lyricTransV2", false)
        set(v) = putBoolean("lyricTransV2", v)
    var lyricOffsetMs: Long
        get() = getInt("lyricOffsetMs", 0).toLong()
        set(v) = putInt("lyricOffsetMs", v.toInt())
    var qualityBr: Int // GD 码率 kbps
        get() = getInt("qualityBr", 320)
        set(v) = putInt("qualityBr", v)
    var gdApiBase: String
        get() = getString("gdApiBase", "https://music-api.gdstudio.xyz/api.php")
        set(v) = putString("gdApiBase", v)
    /** 自有 go-music-api 服务器地址，空 = 未启用（行为与未接入前一致）。 */
    var goMusicBaseUrl: String
        get() = getString("goMusicBaseUrl", "")
        set(v) = putString("goMusicBaseUrl", v)
    /** 自有服务器可选访问令牌，请求头 X-API-Token，空 = 不带。 */
    var goMusicToken: String
        get() = getString("goMusicToken", "")
        set(v) = putString("goMusicToken", v)
    var playbackSpeed: Float
        get() = getFloat("speed", 1f)
        set(v) = putFloat("speed", v)
    var sleepTimerMin: Int
        get() = getInt("sleepTimerMin", 0)
        set(v) = putInt("sleepTimerMin", v)
    var eqEnabled: Boolean
        get() = getBoolean("eqEnabled", false)
        set(v) = putBoolean("eqEnabled", v)
    var eqBands: List<Int>
        get() = getString("eqBands", "").split(",").mapNotNull { it.toIntOrNull() }
        set(v) = putString("eqBands", v.joinToString(","))
    // ---------- 播放细节（淡入淡出/响度/耳机/触觉/罗马音） ----------
    /** 切歌淡入淡出，与无缝播放互斥（PlayerController 保证开一关一）。 */
    var crossfadeEnabled: Boolean
        get() = getBoolean("crossfadeEnabled", false)
        set(v) = putBoolean("crossfadeEnabled", v)
    var crossfadeSec: Int
        get() = getInt("crossfadeSec", 4).coerceIn(1, 12)
        set(v) = putInt("crossfadeSec", v.coerceIn(1, 12))
    /** 响度均衡：实测每首 RMS 后自动增益拉平（见 PlayerController）。 */
    var loudnessNorm: Boolean
        get() = getBoolean("loudnessNorm", false)
        set(v) = putBoolean("loudnessNorm", v)
    /** 已测得的每首增益 dB，格式 key=gain;key=gain（key 含冒号不含 = 与 ;）。 */
    var loudnessGains: String
        get() = getString("loudnessGains", "")
        set(v) = putString("loudnessGains", v)
    /** 当前均衡器预设名，手动调滑杆后为 custom。 */
    var eqPreset: String
        get() = getString("eqPreset", "flat")
        set(v) = putString("eqPreset", v)
    var pauseOnNoisy: Boolean
        get() = getBoolean("pauseOnNoisy", true)
        set(v) = putBoolean("pauseOnNoisy", v)
    var hapticFeedback: Boolean
        get() = getBoolean("hapticFeedback", true)
        set(v) = putBoolean("hapticFeedback", v)
    var lyricRomaji: Boolean
        get() = getBoolean("lyricRomaji", false)
        set(v) = putBoolean("lyricRomaji", v)

    // ---------- 音源开关（平台音源 + 解析通道） ----------
    /**
     * 平台音源开关：关掉的音源不参与搜索/推荐/跨源回落，搜索页筛选
     * 同步隐藏。已收藏/队列里的该音源歌曲仍可直接播放（不误伤存量）。
     * 存「已关闭」集合，新增音源默认开。至少保留一个平台音源开启。
     */
    val disabledSources: Set<String>
        get() = getString("disabledSources", "").split(",")
            .map { it.trim() }.filter { it.isNotBlank() }.toSet()

    fun isSourceEnabled(source: String): Boolean = source !in disabledSources

    /** 返回 false = 这是最后一个开启的音源，拒绝关闭（UI 提示）。 */
    fun setSourceEnabled(source: String, enabled: Boolean): Boolean {
        val cur = disabledSources.toMutableSet()
        if (enabled) cur.remove(source) else {
            val remaining = PLATFORM_SOURCES.count { it != source && it !in cur }
            if (remaining <= 0) return false
            cur.add(source)
        }
        putString("disabledSources", cur.joinToString(","))
        return true
    }

    /**
     * 解析通道开关：go=本地Go/自有服务器，meting=Meting 接口，gd=GD 接口。
     * 关掉的通道不进搜索/直链/歌词回落链。官方通道（网易/QQ）不设开关。
     * 至少保留一个通道开启。
     */
    val disabledChannels: Set<String>
        get() = getString("disabledChannels", "").split(",")
            .map { it.trim() }.filter { it.isNotBlank() }.toSet()

    fun isChannelEnabled(channel: String): Boolean = channel !in disabledChannels

    fun setChannelEnabled(channel: String, enabled: Boolean): Boolean {
        val cur = disabledChannels.toMutableSet()
        if (enabled) cur.remove(channel) else {
            val remaining = PARSE_CHANNELS.count { it != channel && it !in cur }
            if (remaining <= 0) return false
            cur.add(channel)
        }
        putString("disabledChannels", cur.joinToString(","))
        return true
    }

    // ---------- 上次队列（冷启动恢复迷你播放栏） ----------
    /**
     * 上次播放队列快照：队列（上限 200 首）+ 当前下标 + 播放位置。
     * 存 root 顶层、不走 settings（位置节拍保存频繁，不能 bump
     * settingsVersion 引发设置相关重组）。PlayerController 在
     * playQueue/切歌/暂停/位置节拍（节流）时写入，init 时恢复为
     * 暂停态；stopAndClear 时清除。
     */
    val lastQueue: List<Track> get() = trackList("lastQueue")
    val lastIndex: Int get() = root.optInt("lastIndex", -1)
    val lastPositionMs: Long get() = root.optLong("lastPositionMs", 0L)
    val lastQueueSavedAt: Long get() = root.optLong("lastQueueSavedAt", 0L)

    fun saveLastQueue(queue: List<Track>, index: Int, positionMs: Long) {
        val capped = queue.take(LAST_QUEUE_MAX)
        root.put("lastQueue", JSONArray(capped.map { it.toJson() }))
        // 队列被截断时下标也要钳回范围内，避免恢复时越界
        root.put("lastIndex", if (capped.isEmpty()) -1
            else index.coerceIn(0, capped.lastIndex))
        root.put("lastPositionMs", positionMs.coerceAtLeast(0L))
        root.put("lastQueueSavedAt", System.currentTimeMillis())
        save()
    }

    /** 只更新位置（节拍/暂停时用，不重写整个队列 JSON）。 */
    fun saveLastPosition(positionMs: Long) {
        if (root.optJSONArray("lastQueue") == null) return
        root.put("lastPositionMs", positionMs.coerceAtLeast(0L))
        root.put("lastQueueSavedAt", System.currentTimeMillis())
        save()
    }

    fun clearLastQueue() {
        root.remove("lastQueue")
        root.remove("lastIndex")
        root.remove("lastPositionMs")
        root.remove("lastQueueSavedAt")
        save()
    }

    // ---------- 每日推荐缓存（发现页 + 歌单广场） ----------
    /**
     * 每日首次刷新：发现页推荐与歌单广场每天第一次打开时拉新并落盘，
     * 同一天内重进页面/回前台直接用缓存；下拉刷新/换一批/广场手动
     * 刷新仍可拉新并覆盖当日缓存；跨天后旧缓存整体作废。
     *
     * 存 root 顶层 "dailyCache"（不走 settings，不 bump 设置版本）：
     * { date:"yyyy-MM-dd"(本地日期), discover:{...}, square:{分类:{...}} }
     * 体积控制：池子/列表都设上限，歌单简介截断（接口简介可达数百字，
     * 且本文件每次 save() 整份重写，缓存太肥会拖慢所有写入）。
     * 解析逐项容错：坏项跳过、结构损坏返回 null，UI 回落拉新。
     */
    fun todayKey(): String {
        val cal = Calendar.getInstance()
        return "%04d-%02d-%02d".format(
            Locale.US,
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
        )
    }

    private fun dailyCacheForRead(): JSONObject? {
        val o = root.optJSONObject("dailyCache") ?: return null
        return if (o.optString("date") == todayKey()) o else null
    }

    /** 写当日缓存；日期不是今天（含昨天残留）时整份换新，顺带清旧数据。 */
    private fun dailyCacheForWrite(): JSONObject {
        val today = todayKey()
        val cur = root.optJSONObject("dailyCache")
        if (cur != null && cur.optString("date") == today) return cur
        val fresh = JSONObject().put("date", today)
        root.put("dailyCache", fresh)
        return fresh
    }

    private fun parseCachedPlaylists(arr: JSONArray?, max: Int): List<PlaylistSummary> {
        if (arr == null) return emptyList()
        val out = mutableListOf<PlaylistSummary>()
        for (i in 0 until arr.length()) {
            if (out.size >= max) break
            try {
                val o = arr.optJSONObject(i) ?: continue
                val p = PlaylistSummary.fromJson(o)
                if (p.id.isBlank() || p.id == "0" || p.name.isBlank()) continue
                out.add(p)
            } catch (e: Exception) { /* 坏项跳过，不拖垮整份缓存 */ }
        }
        return out
    }

    private fun parseCachedTracks(arr: JSONArray?, max: Int): List<Track> {
        if (arr == null) return emptyList()
        val out = mutableListOf<Track>()
        for (i in 0 until arr.length()) {
            if (out.size >= max) break
            try {
                val o = arr.optJSONObject(i) ?: continue
                val t = Track.fromJson(o)
                if (t.id.isBlank() || t.id == "0" || t.name.isBlank()) continue
                out.add(if (t.source.isBlank()) t.copy(source = "netease") else t)
            } catch (e: Exception) { /* 坏项跳过 */ }
        }
        return out
    }

    private fun cachedPlaylistsJson(list: List<PlaylistSummary>, max: Int): JSONArray =
        JSONArray(list.take(max).map {
            it.copy(description = it.description.take(DAILY_DESC_MAX)).toJson()
        })

    private fun cachedTracksJson(list: List<Track>, max: Int): JSONArray =
        JSONArray(list.take(max).map { it.toJson() })

    /** 当日发现页缓存；不是今天/不存在/全空/损坏都返回 null（UI 拉新）。 */
    fun loadDailyDiscover(): DailyDiscoverCache? = try {
        val d = dailyCacheForRead()?.optJSONObject("discover")
        if (d == null) null else {
            val cache = DailyDiscoverCache(
                pool = parseCachedPlaylists(d.optJSONArray("pool"), DAILY_POOL_MAX),
                recommend = parseCachedPlaylists(d.optJSONArray("recommend"), 24),
                moreRecommend = parseCachedPlaylists(d.optJSONArray("moreRecommend"), 24),
                songPool = parseCachedTracks(d.optJSONArray("songPool"), DAILY_SONG_POOL_MAX),
                recSongs = parseCachedTracks(d.optJSONArray("recSongs"), 12),
                newSongs = parseCachedTracks(d.optJSONArray("newSongs"), 12),
                toplists = parseCachedPlaylists(d.optJSONArray("toplists"), DAILY_TOPLIST_MAX),
            )
            if (cache.pool.isEmpty() && cache.recommend.isEmpty() &&
                cache.songPool.isEmpty() && cache.recSongs.isEmpty() &&
                cache.toplists.isEmpty()
            ) null else cache
        }
    } catch (e: Exception) { null }

    /**
     * 保存当日发现页缓存（局部更新）：传 null 或空列表的板块不覆盖，
     * 这样某个板块拉新失败时不会把当日已缓存的其它板块冲掉。
     */
    @Synchronized
    fun saveDailyDiscover(
        pool: List<PlaylistSummary>? = null,
        recommend: List<PlaylistSummary>? = null,
        moreRecommend: List<PlaylistSummary>? = null,
        songPool: List<Track>? = null,
        recSongs: List<Track>? = null,
        newSongs: List<Track>? = null,
        toplists: List<PlaylistSummary>? = null,
    ) {
        val sections = listOf(pool, recommend, moreRecommend, songPool, recSongs, newSongs, toplists)
        if (sections.all { it.isNullOrEmpty() }) return
        val daily = dailyCacheForWrite()
        val d = daily.optJSONObject("discover")
            ?: JSONObject().also { daily.put("discover", it) }
        pool?.takeIf { it.isNotEmpty() }
            ?.let { d.put("pool", cachedPlaylistsJson(it, DAILY_POOL_MAX)) }
        recommend?.takeIf { it.isNotEmpty() }
            ?.let { d.put("recommend", cachedPlaylistsJson(it, 24)) }
        moreRecommend?.takeIf { it.isNotEmpty() }
            ?.let { d.put("moreRecommend", cachedPlaylistsJson(it, 24)) }
        songPool?.takeIf { it.isNotEmpty() }
            ?.let { d.put("songPool", cachedTracksJson(it, DAILY_SONG_POOL_MAX)) }
        recSongs?.takeIf { it.isNotEmpty() }
            ?.let { d.put("recSongs", cachedTracksJson(it, 12)) }
        newSongs?.takeIf { it.isNotEmpty() }
            ?.let { d.put("newSongs", cachedTracksJson(it, 12)) }
        toplists?.takeIf { it.isNotEmpty() }
            ?.let { d.put("toplists", cachedPlaylistsJson(it, DAILY_TOPLIST_MAX)) }
        save()
    }

    /** 当日歌单广场某分类缓存；同日同分类命中才返回，其余 null。 */
    fun loadDailySquare(cat: String): DailySquareCache? = try {
        val entry = dailyCacheForRead()?.optJSONObject("square")?.optJSONObject(cat)
        if (entry == null) null else {
            val playlists = parseCachedPlaylists(
                entry.optJSONArray("playlists"), DAILY_SQUARE_MAX,
            )
            if (playlists.isEmpty()) null else DailySquareCache(
                playlists = playlists,
                nextOffset = maxOf(entry.optInt("nextOffset", playlists.size), playlists.size),
                endReached = entry.optBoolean("endReached", false),
            )
        }
    } catch (e: Exception) { null }

    /** 保存当日歌单广场某分类（手动刷新/加载更多后调用，覆盖旧的）。 */
    @Synchronized
    fun saveDailySquare(
        cat: String,
        playlists: List<PlaylistSummary>,
        nextOffset: Int,
        endReached: Boolean,
    ) {
        if (playlists.isEmpty()) return
        val daily = dailyCacheForWrite()
        val square = daily.optJSONObject("square")
            ?: JSONObject().also { daily.put("square", it) }
        square.put(cat, JSONObject()
            .put("playlists", cachedPlaylistsJson(playlists, DAILY_SQUARE_MAX))
            .put("nextOffset", nextOffset.coerceAtLeast(0))
            .put("endReached", endReached))
        save()
    }

    // ---------- 备份导出/导入 ----------
    fun exportJson(): String = root.toString(2)
    fun importJson(text: String): Boolean = try {
        val obj = JSONObject(text)
        root = obj; save()
        _favorites.value = trackList("favorites")
        _recents.value = trackList("recents")
        _events.value = loadEvents()
        _userPlaylists.value = loadUserPlaylists()
        _savedPlaylists.value = loadSaved()
        _searchHistory.value = root.optJSONArray("searchHistory").toStringList()
        bumpSettings(); true
    } catch (e: Exception) { false }

    // ---------- 数据清理（权限与数据清单页） ----------
    fun clearFavorites() { _favorites.value = emptyList(); putTrackList("favorites", emptyList()) }
    fun clearEvents() {
        _events.value = emptyList(); root.put("events", JSONArray()); save()
    }
    fun clearUserPlaylists() { _userPlaylists.value = emptyList(); saveUserPlaylists() }
    fun clearSavedPlaylists() {
        _savedPlaylists.value = emptyList()
        root.put("savedPlaylists", JSONArray()); save()
    }

    fun storageBytes(): Long = if (file.exists()) file.length() else 0

    companion object {
        /** 上次队列持久化上限（首），超出的尾部不落盘。 */
        const val LAST_QUEUE_MAX = 200

        // 每日缓存体积上限（见 saveDailyDiscover/saveDailySquare）
        const val DAILY_POOL_MAX = 160
        const val DAILY_SONG_POOL_MAX = 120
        const val DAILY_TOPLIST_MAX = 40
        const val DAILY_SQUARE_MAX = 90
        const val DAILY_DESC_MAX = 120

        /** 可开关的平台音源（顺序即设置页展示顺序）。 */
        val PLATFORM_SOURCES = listOf(
            "netease", "qq", "joox", "kugou", "kuwo",
            "migu", "soda", "bilibili", "fivesing", "local",
        )

        /** 可开关的解析通道。 */
        val PARSE_CHANNELS = listOf("go", "meting", "gd")
    }
}
