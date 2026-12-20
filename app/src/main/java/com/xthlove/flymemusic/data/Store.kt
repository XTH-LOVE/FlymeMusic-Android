package com.xthlove.flymemusic.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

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
 * 账号云同步的设置白名单（0.4.0，见 data/AccountSync.kt）。
 * 只同步普通偏好；密钥/服务器地址/更新源/AI 配置/同意记录/系统确认/
 * 位置与天气缓存/对话与记忆等一律不进云端。主题键单独成段同步，
 * 与普通设置各自后写胜。
 */
internal val THEME_SYNC_KEYS = setOf(
    "darkMode", "themeStyle", "oledBlack", "dynamicAccent",
    // 自定义色相与已安装主题包随主题同步；跟随壁纸的 seed 是
    // 本机壁纸推导、不进云端（换设备按那台的壁纸重新推）
    "themeCustomHue", "installedThemePacks",
    // 无障碍外观随主题同步；简化模式是单设备状态，不同步（见 AccessStore）
    "colorVisionMode", "fontScaleLevel",
)

/**
 * 合法主题风格 id 全集（与 ui/ThemeStyles.kt 的 THEME_STYLES +
 * ui/ThemePresetsDsh.kt 的 DSH_THEME_STYLES / 动态配色一一对应；
 * id 清单放 data 层，Store 校验不反向依赖 ui）。
 * 新增主题时两处同步加 id，否则新主题会被校验挡下切不过去，
 * 甚至被 getter 自愈误杀回默认空气大圆角主题。
 *
 * 明暗与配色分离：darkMode（system/light/dark/solar）独立选择，
 * 每套配色/主题包都自带浅深两套 token，明暗只决定用哪一套。
 */
val THEME_STYLE_IDS = setOf(
    // Apple 启发空气大圆角（默认定稿）
    "air",
    // dsh-Go 六配色（内置配色预设，原始 id 见 ThemePresetsDsh）
    "dsh-mist", "dsh-daiqing", "dsh-dusk",
    "dsh-turquoise", "dsh-amber", "dsh-graphite",
    // dsh-Go 五主题包（可安装/卸载，见 installedThemePacks）
    "pack-paper", "pack-bamboo-celadon", "pack-terminal-noir",
    "pack-sakura-card", "pack-amber-cafe",
    // 动态配色：自定义色相 / 跟随壁纸（seed 现推，见 ThemeEngine）
    "dsh-custom", "dsh-wallpaper",
)

/** 五套可安装主题包的主题 id（默认全部已安装，可卸载）。 */
val THEME_PACK_IDS = listOf(
    "pack-paper", "pack-bamboo-celadon", "pack-terminal-noir",
    "pack-sakura-card", "pack-amber-cafe",
)

/** 默认（安全）主题 id：非法值/崩溃自愈一律回它。 */
const val DEFAULT_THEME_STYLE_ID = "air"

/**
 * 用户主题包 id（批次 2，主题包 zip 导入/主题工作室保存）：
 * 固定 user- 前缀 + 小写 slug，与内置 id 命名空间隔离，
 * 导入包冒充不了内置主题。包本体（manifest）存在
 * [Store.userThemePacksJson]，图片资产在 filesDir/theme-packs/；
 * id 合法只代表格式对，包不存在时渲染层回落默认空气大圆角、
 * 不改用户选择（重新导入同 id 包自动恢复，见 ui/Theme.kt）。
 */
val USER_THEME_ID_REGEX = Regex("^user-[a-z0-9][a-z0-9-]{2,47}$")

/** 已删除的其他自有五主题：旧存档/备份/云同步读到时迁移到默认空气大圆角。 */
val LEGACY_THEME_STYLE_IDS = setOf("stream", "dot", "lab", "paper", "cast")

/** 主题 id 是否合法：内置全集或用户主题包格式。 */
fun isValidThemeStyleId(id: String): Boolean =
    id in THEME_STYLE_IDS || USER_THEME_ID_REGEX.matches(id)

/** 旧主题与非法值归一到默认空气大圆角，合法值原样保留。 */
fun normalizeThemeStyleId(id: String): String =
    if (isValidThemeStyleId(id)) id else DEFAULT_THEME_STYLE_ID
internal val SETTINGS_SYNC_KEYS = setOf(
    "gapless", "aiPersona", "autoplayNext", "playMode", "lyricBlur", "lyricDepthBlur",
    "ambientMotion", "motionIntensity", "beatPulse", "lyricScale", "lyricTransV2",
    "splashSound", "splashHaptic",
    "lyricOffsetMs", "lyricRomaji", "qualityBr", "speed", "sleepTimerMin",
    "eqEnabled", "eqBands", "eqPreset", "crossfadeEnabled", "crossfadeSec",
    "loudnessNorm", "pauseOnNoisy", "hapticFeedback",
    "disabledSources", "disabledChannels", "sourceDefaultsApplied",
    "aiRadioEnabled", "aiRadioFreq", "aiRadioVolume", "aiTtsEnabled",
    "smartRadioIntroMode",
    "aiContinuousVoice", "aiVoiceAutoSend", "aiDjEnabled", "aiDjMood",
    "aiMemoryEnabled", "aiProfileEnabled",
    "autoMixEnabled", "autoMixSec", "autoMixBeatAlign",
    "ambientMode", "ambientVolume", "danmakuEnabled", "danmakuAlpha",
    "danmakuSpeed", "danmakuDensity", "danmakuTextScale",
    "dualEarVolL", "dualEarVolR", "floatingLyricEnabled",
    "petOverlayEnabled",
    "focusAutoNext", "focusBreakMin", "focusEndSound", "focusEndVibrate",
    "focusMusicStyle", "focusPauseOnBreak", "focusTargetCycles",
    "focusWorkMin", "focusNoiseMode", "focusNoiseVolume",
    "headphoneSpeakerContinue",
    "headphoneSpeakerVolumeGuard", "headsetDoubleAction",
    "headsetTapEnabled", "headsetTapWindowMs", "headsetTripleAction",
    "partyFlashEnabled", "partyFlashIntensity", "partyFlashScreen",
    "partyFlashTorch", "photoMusicUseAi", "quietTogether",
    "sceneGuessBestScore", "sceneRunBpm", "sceneSleepAmbient",
    "sceneSleepAmbientVolume", "sceneSleepFadeMin", "sceneSleepTotalMin",
    "sceneTogetherNickname", "shakeNextEnabled", "shakeSensitivity",
    "silenceSkipEnabled", "silenceSkipGap", "silenceSkipGapSec",
    "silenceSkipIntro", "silenceSkipIntroSec", "vinylEnabled",
    "vinylIntensity", "vocalMode", "vocalStrength",
    // 音质引擎开关随账号同步；耳机 EQ 档案含本机设备信息，不同步
    "floatOutputEnabled", "stereoWidth", "deviceEqMemoryEnabled",
    "birthdayMonth", "birthdayDay", "birthYear", "meMusicCardCollapsed",
    "carModeLastOn", "updateAutoCheck", "dataSaver",
)

// ---------- 共享状态：单例 + 后台合并写 ----------
/**
 * 全进程唯一一份 Store 状态。旧版每个 `Store(context)` 都自己 load 一份
 * root 快照、save() 整份覆盖文件：播放服务/小组件/下载器各自 new 的
 * 实例拿着旧快照一写，就把主实例刚存的收藏/设置/队列冲掉（旧快照
 * 覆盖）。现所有实例共享同一 [SharedStoreState]（root + 全部
 * StateFlow），`Store(context)` 与 [Store.get] 等价，怎么构造都安全。
 *
 * 落盘走单线程后台写队列：变更只打脏标记并合并（300ms 窗口内多次
 * 变更并成一次），快照在写线程上按最新 root 现取——绝不拿排队时的
 * 旧快照覆盖新数据；主线程（播放中切歌/位置节拍/设置）不再同步
 * 写整份 JSON。关键时刻（导入/暂停/切后台）走 [saveSync]/[Store.flush]
 * 经同一队列同步落盘，保证与后台写不并发、不乱序。
 */
private class SharedStoreState(val appContext: Context) {
    val file = File(appContext.filesDir, "flyme-store.json")

    /** GD 搜索/歌词/封面磁盘缓存目录（降请求量，防风控）。 */
    val gdCacheDir: File = File(appContext.cacheDir, "gd-cache").apply { mkdirs() }

    @Volatile
    var root: JSONObject = AtomicJsonFile.readJsonObject(file)

    /** root 结构变更与写快照共用一把锁，防并发 put 与 toString 撞车。 */
    val lock = Any()

    val favoritesFlow = MutableStateFlow<List<Track>>(parseTrackList(root, "favorites"))
    val recentsFlow = MutableStateFlow<List<Track>>(parseTrackList(root, "recents"))
    val eventsFlow = MutableStateFlow(parseEvents(root))
    val userPlaylistsFlow = MutableStateFlow(parseUserPlaylists(root))
    val savedPlaylistsFlow = MutableStateFlow(parseSavedPlaylists(root))
    val searchHistoryFlow = MutableStateFlow(
        root.optJSONArray("searchHistory").toStringList(),
    )
    val settingsVersionFlow = MutableStateFlow(0)

    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "flyme-store-writer").apply { isDaemon = true }
    }
    private val generation = AtomicLong(0)
    private var writeScheduled = false // 仅在 lock 内读写

    /** 紧急落盘标记：暂停/停止时置位，写线程跳过合并窗口立即写。 */
    @Volatile
    private var urgent = false

    /** 打脏并调度后台合并写（非阻塞，播放主线程可放心调用）。 */
    fun scheduleSave() {
        generation.incrementAndGet()
        synchronized(lock) {
            if (writeScheduled) return
            writeScheduled = true
        }
        writer.execute { drainWrites() }
    }

    /** 紧急调度：跳过合并窗口尽快落盘（仍在写线程，不阻塞主线程）。 */
    fun scheduleSaveUrgent() {
        urgent = true
        scheduleSave()
    }

    private fun drainWrites() {
        // 合并窗口：连续变更（切歌连写队列+最近+事件）并成一次落盘；
        // 紧急标记置位时提前结束窗口（暂停/停止后进程可能很快被杀）
        val deadline = System.currentTimeMillis() + SAVE_DEBOUNCE_MS
        while (!urgent && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(30) } catch (_: InterruptedException) { break }
        }
        urgent = false
        var failures = 0
        while (true) {
            val gen = generation.get()
            // 快照现取最新 root：排队期间的新变更一并写出，不写旧快照
            val text = synchronized(lock) {
                runCatching { root.toString() }.getOrNull()
            }
            val ok = text != null && AtomicJsonFile.writeText(file, text)
            if (!ok && failures < 3) {
                // 并发变更撞上快照/瞬时 IO 失败：稍等重试，别丢这次落盘
                failures++
                try { Thread.sleep(120) } catch (_: InterruptedException) { }
                continue
            }
            synchronized(lock) {
                if (generation.get() == gen) {
                    writeScheduled = false
                    return
                }
            }
            // 写期间又有新变更：不睡了，立刻写最新快照
            failures = 0
        }
    }

    /**
     * 同步落盘（导入校验/暂停/切后台等关键时刻）：经同一单线程队列
     * 执行，与后台合并写串行，返回是否真写成功。
     */
    fun saveSync(): Boolean {
        generation.incrementAndGet()
        val future = writer.submit<Boolean> {
            val text = synchronized(lock) {
                runCatching { root.toString() }.getOrNull()
            }
            text != null && AtomicJsonFile.writeText(file, text)
        }
        return try {
            future.get(10, TimeUnit.SECONDS)
        } catch (e: Exception) {
            false
        }
    }

    companion object {
        /** 后台合并写窗口：窗口内多次变更只落盘一次。 */
        const val SAVE_DEBOUNCE_MS = 300L
    }
}

private fun parseTrackList(from: JSONObject, key: String): MutableList<Track> {
    val arr = from.optJSONArray(key) ?: return mutableListOf()
    // 单条损坏只跳过该条，不整库崩溃/清空
    return (0 until arr.length()).mapNotNull { i ->
        arr.optJSONObject(i)?.let { runCatching { Track.fromJson(it) }.getOrNull() }
    }.toMutableList()
}

private fun parseEvents(from: JSONObject): List<PlayEvent> {
    val arr = from.optJSONArray("events") ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
        arr.optJSONObject(i)?.let { runCatching { PlayEvent.fromJson(it) }.getOrNull() }
    }
}

private fun parseUserPlaylists(from: JSONObject): List<UserPlaylist> {
    val arr = from.optJSONArray("userPlaylists") ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
        arr.optJSONObject(i)?.let { runCatching { UserPlaylist.fromJson(it) }.getOrNull() }
    }
}

private fun parseSavedPlaylists(from: JSONObject): List<PlaylistSummary> {
    val arr = from.optJSONArray("savedPlaylists") ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
        arr.optJSONObject(i)?.let {
            runCatching { PlaylistSummary.fromJson(it) }.getOrNull()
        }
    }
}


/**
 * 本地持久化：单 JSON 文件 + StateFlow。收藏/最近/播放记录/自建歌单/
 * 保存的歌单/搜索历史/设置/网易云 cookie 全部在这里。
 *
 * 单例语义：所有实例共享同一份状态（见 [SharedStoreState]），
 * 任意处 `Store(context)` 都拿到同一 root/StateFlow，不再有旧快照
 * 互相覆盖；落盘后台合并写，主线程不阻塞。推荐用 [Store.get] 表达意图。
 */
class Store(context: Context) {
    private val shared = obtainShared(context)
    private val file: File get() = shared.file

    /** GD 搜索/歌词/封面磁盘缓存目录（降请求量，防风控）。 */
    val gdCacheDir: File get() = shared.gdCacheDir

    /** 应用 Context（自定义音源脚本存储/沙箱等子系统取用）。 */
    val appContext: Context get() = shared.appContext

    init {
        // 干净音频默认一次性迁移：任何入口（UI/播放服务冷启/
        // 小组件）首次构造 Store 就执行，赶在一切状态恢复之前
        applyCleanAudioDefaultsV1()
    }

    /**
     * 老用户一次性迁移（cleanAudioDefaultsV1）：显式关闭全部
     * 音频增强，回到干净原声——旧版增强叠加（EQ/响度/人声/
     * 声场/黑胶/Float）是 FLAC 爆音的增益来源，用户想用哪项
     * 再自己逐项打开。显式写值（不是删键靠默认）：同步快照
     * 里有明确的关，另一台设备旧值不会把增强同步回来；
     * 写入经 put* 打 settingsUpdatedAt 时间戳。
     *
     * 潜伏强度一并调低：人声强度封顶 0.4、黑胶强度封顶 0.3
     * （低于封顶的保留），耳机 EQ 档案全部置 enabled=false
     * （频段保留，重新启用记忆时不会一连接就开 EQ）。
     *
     * 迁移标记 cleanAudioDefaultsV1 只存本机：不进
     * SETTINGS_SYNC_KEYS 白名单、不进备份白名单——每台设备
     * 各自迁移一次，同步/导入不会把标记带过来跳过本机迁移。
     */
    private fun applyCleanAudioDefaultsV1() {
        if (getBoolean("cleanAudioDefaultsV1", false)) return
        putBoolean("eqEnabled", false)
        putString("eqPreset", "flat")
        putString("eqBands", "0,0,0,0,0")
        putBoolean("loudnessNorm", false)
        putString("vocalMode", "off")
        putFloat("vocalStrength", getFloat("vocalStrength", 0.4f).coerceIn(0f, 0.4f))
        putBoolean("vinylEnabled", false)
        putFloat("vinylIntensity", getFloat("vinylIntensity", 0.3f).coerceIn(0f, 0.3f))
        putBoolean("floatOutputEnabled", false)
        putFloat("stereoWidth", 1f)
        putBoolean("deviceEqMemoryEnabled", false)
        putString("ambientMode", "off")
        // 耳机 EQ 档案潜伏开关全关（解析失败就清掉坏档案）
        val profilesJson = getString("deviceEqProfiles", "")
        if (profilesJson.isNotBlank()) {
            try {
                val profiles = JSONObject(profilesJson)
                val keys = profiles.keys()
                while (keys.hasNext()) {
                    profiles.optJSONObject(keys.next())
                        ?.put("enabled", false)
                }
                putString("deviceEqProfiles", profiles.toString())
            } catch (_: Exception) {
                putString("deviceEqProfiles", "")
            }
        }
        putBoolean("cleanAudioDefaultsV1", true)
    }
    private var root: JSONObject
        get() = shared.root
        set(v) { shared.root = v }

    /** 后台合并落盘（非阻塞）；关键时刻用 [flush] 同步落盘。 */
    private fun save() = shared.scheduleSave()

    private fun saveSync(): Boolean = shared.saveSync()

    /** 立即把待写变更同步落盘（导入等必须确认成功的时刻调用）。 */
    fun flush(): Boolean = shared.saveSync()

    /** 尽快后台落盘不阻塞主线程（暂停/停止播放时调用）。 */
    fun flushAsync() = shared.scheduleSaveUrgent()

    // ---------- 账号云同步元数据（0.4.0） ----------
    /**
     * 同步合并要用的时间戳与删除墓碑，存 root 顶层 "accountSyncMeta"：
     * favAdded/favRemoved、playlistUpdated/playlistDeleted、
     * savedAdded/savedRemoved（键->epoch 毫秒），以及
     * settingsUpdatedAt/themeUpdatedAt/statsUpdatedAt/statsClearedAt。
     * 没有墓碑的话，一台设备删掉的收藏会被另一台的并集同步「复活」。
     * 旧数据没有这些时间戳时按 0 处理（并集保留，不误删）。
     */
    private fun syncMeta(): JSONObject = synchronized(shared.lock) {
        root.optJSONObject("accountSyncMeta")
            ?: JSONObject().also { root.put("accountSyncMeta", it) }
    }

    /** 元数据深拷贝快照（同步组装 payload 时读，避免并发改动）。 */
    fun syncMetaSnapshot(): JSONObject = synchronized(shared.lock) {
        JSONObject(syncMeta().toString())
    }

    private fun stampMeta(section: String, key: String) {
        synchronized(shared.lock) {
            val meta = syncMeta()
            val sec = meta.optJSONObject(section)
                ?: JSONObject().also { meta.put(section, it) }
            sec.put(key, System.currentTimeMillis())
        }
    }

    private fun unstampMeta(section: String, key: String) {
        synchronized(shared.lock) {
            syncMeta().optJSONObject(section)?.remove(key)
        }
    }

    private fun stampMetaValue(key: String) {
        synchronized(shared.lock) {
            syncMeta().put(key, System.currentTimeMillis())
        }
    }

    // ---------- 通用 ----------
    private fun trackList(key: String): MutableList<Track> = trackListOf(root, key)

    private fun trackListOf(from: JSONObject, key: String): MutableList<Track> =
        parseTrackList(from, key)

    private fun putTrackList(key: String, list: List<Track>) {
        synchronized(shared.lock) {
            root.put(key, JSONArray(list.map { it.toJson() }))
        }
        save()
    }

    // ---------- 收藏 ----------
    private val _favorites get() = shared.favoritesFlow
    val favorites: StateFlow<List<Track>> = _favorites
    fun isFavorite(track: Track) =
        _favorites.value.any { TrackIdentity.sameSong(it, track) }
    fun toggleFavorite(track: Track): Boolean {
        // 访客模式：收藏只读，任何入口都不能改机主收藏
        if (guestMode) return isFavorite(track)
        val list = _favorites.value.toMutableList()
        val removed = list.removeAll { TrackIdentity.sameSong(it, track) }
        if (!removed) list.add(0, track)
        _favorites.value = list; putTrackList("favorites", list)
        // 云同步墓碑/加入时间：删掉的收藏不能被另一台设备并集复活
        if (removed) {
            stampMeta("favRemoved", track.key); unstampMeta("favAdded", track.key)
        } else {
            stampMeta("favAdded", track.key); unstampMeta("favRemoved", track.key)
        }
        save()
        return !removed
    }

    // ---------- 最近播放 ----------
    private val _recents get() = shared.recentsFlow
    val recents: StateFlow<List<Track>> = _recents
    fun addRecent(track: Track) {
        val list = _recents.value.toMutableList()
        list.removeAll { TrackIdentity.sameSong(it, track) }
        list.add(0, track)
        val trimmed = list.take(100)
        _recents.value = trimmed; putTrackList("recents", trimmed)
    }
    fun clearRecents() { _recents.value = emptyList(); putTrackList("recents", emptyList()) }

    // ---------- 播放记录（统计） ----------
    private val _events get() = shared.eventsFlow
    val events: StateFlow<List<PlayEvent>> = _events
    private fun loadEvents(): List<PlayEvent> = loadEventsOf(root)

    private fun loadEventsOf(from: JSONObject): List<PlayEvent> = parseEvents(from)

    fun addEvent(e: PlayEvent) {
        synchronized(shared.lock) {
            val list = (_events.value + e).takeLast(5000)
            _events.value = list
            root.put("events", JSONArray(list.map { it.toJson() }))
        }
        stampMetaValue("statsUpdatedAt")
        save()
    }

    /**
     * 回写一次播放的真实聆听时长（0.3.0 起 durationMs = 实际听的毫秒，
     * 不再是整首曲长）：按事件时刻 + 曲目 key 定位最后一条匹配记录。
     * 播放中周期性调用（后台合并写，不阻塞主线程）；找不到（已被
     * 5000 条上限挤掉/已清空）静默忽略。
     */
    fun updateEventListenedMs(at: Long, trackKey: String, listenedMs: Long) {
        synchronized(shared.lock) {
            val list = _events.value
            val idx = list.indexOfLast { it.at == at && it.trackKey == trackKey }
            if (idx < 0) return
            if (list[idx].durationMs == listenedMs) return
            val updated = list.toMutableList()
            updated[idx] = updated[idx].copy(durationMs = listenedMs.coerceAtLeast(0))
            _events.value = updated
            root.put("events", JSONArray(updated.map { it.toJson() }))
        }
        stampMetaValue("statsUpdatedAt")
        save()
    }

    // ---------- 自建歌单 ----------
    private val _userPlaylists get() = shared.userPlaylistsFlow
    val userPlaylists: StateFlow<List<UserPlaylist>> = _userPlaylists
    private fun loadUserPlaylists(): List<UserPlaylist> = loadUserPlaylistsOf(root)

    private fun loadUserPlaylistsOf(from: JSONObject): List<UserPlaylist> =
        parseUserPlaylists(from)

    private fun saveUserPlaylists() {
        synchronized(shared.lock) {
            root.put(
                "userPlaylists",
                JSONArray(_userPlaylists.value.map { it.toJson() }),
            )
        }
        save()
    }

    /**
     * 一次性建歌单并装入整批曲目（队列「存为歌单」用）：保留队列顺序
     * 与重复曲目，不走 addToPlaylist 的逐首去重。
     */
    fun createPlaylistWithTracks(name: String, tracks: List<Track>): UserPlaylist {
        val p = UserPlaylist(
            "u${System.currentTimeMillis()}", name, tracks.toMutableList(),
        )
        _userPlaylists.value = _userPlaylists.value + p
        stampMeta("playlistUpdated", p.id); unstampMeta("playlistDeleted", p.id)
        saveUserPlaylists()
        return p
    }
    fun createPlaylist(name: String): UserPlaylist {
        val p = UserPlaylist("u${System.currentTimeMillis()}", name)
        _userPlaylists.value = _userPlaylists.value + p
        stampMeta("playlistUpdated", p.id); unstampMeta("playlistDeleted", p.id)
        saveUserPlaylists(); return p
    }
    fun deletePlaylist(id: String) {
        _userPlaylists.value = _userPlaylists.value.filter { it.id != id }
        stampMeta("playlistDeleted", id); unstampMeta("playlistUpdated", id)
        saveUserPlaylists()
    }
    fun renamePlaylist(id: String, name: String) {
        _userPlaylists.value.firstOrNull { it.id == id }?.name = name
        _userPlaylists.value = _userPlaylists.value.toList()
        stampMeta("playlistUpdated", id)
        saveUserPlaylists()
    }
    fun addToPlaylist(id: String, track: Track) {
        val p = _userPlaylists.value.firstOrNull { it.id == id } ?: return
        if (p.tracks.none { TrackIdentity.sameSong(it, track) }) p.tracks.add(track)
        _userPlaylists.value = _userPlaylists.value.toList()
        stampMeta("playlistUpdated", id)
        saveUserPlaylists()
    }
    fun removeFromPlaylist(id: String, trackKey: String) {
        val p = _userPlaylists.value.firstOrNull { it.id == id } ?: return
        p.tracks.removeAll { it.key == trackKey }
        _userPlaylists.value = _userPlaylists.value.toList()
        stampMeta("playlistUpdated", id)
        saveUserPlaylists()
    }

    // ---------- 保存的在线歌单 ----------
    private val _savedPlaylists get() = shared.savedPlaylistsFlow
    val savedPlaylists: StateFlow<List<PlaylistSummary>> = _savedPlaylists
    private fun loadSaved(): List<PlaylistSummary> = loadSavedOf(root)

    private fun loadSavedOf(from: JSONObject): List<PlaylistSummary> =
        parseSavedPlaylists(from)
    fun isSavedPlaylist(p: PlaylistSummary) =
        _savedPlaylists.value.any { it.source == p.source && it.id == p.id }
    fun toggleSavedPlaylist(p: PlaylistSummary): Boolean {
        val list = _savedPlaylists.value.toMutableList()
        val removed = list.removeAll { it.source == p.source && it.id == p.id }
        if (!removed) list.add(0, p)
        _savedPlaylists.value = list
        synchronized(shared.lock) {
            root.put("savedPlaylists", JSONArray(list.map { it.toJson() }))
        }
        val syncKey = "${p.source}:${p.id}"
        if (removed) {
            stampMeta("savedRemoved", syncKey); unstampMeta("savedAdded", syncKey)
        } else {
            stampMeta("savedAdded", syncKey); unstampMeta("savedRemoved", syncKey)
        }
        save()
        return !removed
    }

    // ---------- 搜索历史 ----------
    private val _searchHistory get() = shared.searchHistoryFlow
    val searchHistory: StateFlow<List<String>> = _searchHistory
    fun addSearchHistory(q: String) {
        if (q.isBlank()) return
        val list = (listOf(q) + _searchHistory.value.filter { it != q }).take(20)
        _searchHistory.value = list
        synchronized(shared.lock) { root.put("searchHistory", JSONArray(list)) }
        save()
    }
    fun clearSearchHistory() {
        _searchHistory.value = emptyList()
        synchronized(shared.lock) { root.put("searchHistory", JSONArray()) }
        save()
    }

    // ---------- 设置 ----------
    private fun settings(): JSONObject = synchronized(shared.lock) {
        root.optJSONObject("settings")
            ?: JSONObject().also { root.put("settings", it) }
    }
    fun getString(key: String, def: String): String = settings().optString(key, def)
    fun putString(key: String, v: String) {
        synchronized(shared.lock) { settings().put(key, v) }
        stampSyncSetting(key)
        save(); bumpSettings()
    }
    fun getBoolean(key: String, def: Boolean): Boolean = settings().optBoolean(key, def)
    fun putBoolean(key: String, v: Boolean) {
        synchronized(shared.lock) { settings().put(key, v) }
        stampSyncSetting(key)
        save(); bumpSettings()
    }
    fun getInt(key: String, def: Int): Int = settings().optInt(key, def)
    fun putInt(key: String, v: Int) {
        synchronized(shared.lock) { settings().put(key, v) }
        stampSyncSetting(key)
        save(); bumpSettings()
    }
    fun getFloat(key: String, def: Float): Float =
        settings().optDouble(key, def.toDouble()).toFloat()
    fun putFloat(key: String, v: Float) {
        synchronized(shared.lock) { settings().put(key, v.toDouble()) }
        stampSyncSetting(key)
        save(); bumpSettings()
    }

    /** 白名单设置变更时打同步时间戳；主题键与普通设置分开计时。 */
    private fun stampSyncSetting(key: String) {
        when (key) {
            in THEME_SYNC_KEYS -> stampMetaValue("themeUpdatedAt")
            in SETTINGS_SYNC_KEYS -> stampMetaValue("settingsUpdatedAt")
        }
    }

    /** 同步用设置快照：只取白名单里本机已设置的键（值类型原样）。 */
    fun syncSettingsSnapshot(keys: Set<String>): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        synchronized(shared.lock) {
            val settings = settings()
            for (key in keys) {
                val v = settings.opt(key)
                if (v is String || v is Boolean || v is Int ||
                    v is Long || v is Double
                ) out[key] = v
            }
        }
        return out
    }

    private val _settingsVersion get() = shared.settingsVersionFlow
    val settingsVersion: StateFlow<Int> = _settingsVersion
    private fun bumpSettings() { _settingsVersion.value += 1 }

    // 设置键
    var gapless: Boolean
        get() = getBoolean("gapless", true)
        set(v) = putBoolean("gapless", v)
    /**
     * 明暗模式（system / light / dark / solar），与配色
     * （[themeStyle]）独立选择：换明暗不换配色，换配色不换明暗。
     * 非法值不落盘（云端/导入坏值由 FlymeTheme 回落跟随系统）。
     */
    var darkMode: String
        get() = getString("darkMode", "system")
        set(v) {
            if (v in setOf("system", "light", "dark", "solar")) {
                putString("darkMode", v)
            }
        }
    /**
     * 主题风格 id（空气大圆角默认 + dsh 六配色 + 五主题包 +
     * dsh-custom/dsh-wallpaper，见 ui/ThemeStyles.kt 与
     * ui/ThemePresetsDsh.kt，合法全集 [THEME_STYLE_IDS]）。
     * 普通外观偏好：随备份导出/导入（不在敏感白名单内，键名不含
     * token/key 等密钥词，不会被导出剔除）；导入时未知值/已删旧主题归一为默认空气大圆角。
     *
     * 自愈校验（主题闪退修复）：getter 读到非法 id（旧版本残留/
     * 云端同步坏值/导入漏网）自动回默认空气大圆角并落盘修复，不让
     * 坏值每次启动都被读出来；修复直写 JSON + 打同步时间戳，
     * 不 bumpSettings——getter 常在组合期被读，bump 会引发
     * 无意义重组。setter 拒绝非法 id（不落盘、保持现值），
     * token 完整性校验在切换入口做（ui/ThemeGuard.kt）。
     */
    var themeStyle: String
        get() {
            val raw = getString("themeStyle", DEFAULT_THEME_STYLE_ID)
            if (isValidThemeStyleId(raw)) return raw
            synchronized(shared.lock) {
                settings().put("themeStyle", DEFAULT_THEME_STYLE_ID)
            }
            stampMetaValue("themeUpdatedAt")
            save()
            return DEFAULT_THEME_STYLE_ID
        }
        set(v) {
            // 旧代码/旧备份写入已删主题时直接迁移，不留悬空选择
            if (v in LEGACY_THEME_STYLE_IDS) {
                putString("themeStyle", DEFAULT_THEME_STYLE_ID)
                return
            }
            if (!isValidThemeStyleId(v)) return
            putString("themeStyle", v)
        }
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
    /** 歌词景深虚化：默认关（远句清晰），设置里可开，持久化。
     *  用新键 lyricDepthBlur，旧 lyricBlur 默认开的历史值不带入。 */
    var lyricBlur: Boolean
        get() = getBoolean("lyricDepthBlur", false)
        set(v) = putBoolean("lyricDepthBlur", v)
    var ambientMotion: Boolean
        get() = getBoolean("ambientMotion", true)
        set(v) = putBoolean("ambientMotion", v)
    /**
     * 动效强度（09–30 动效批次）：2=拉满（默认）/1=克制（幅度减半、
     * 装饰循环停）/0=关闭（全部 snap 落位，功能不少）。与 ambientMotion
     * 及系统动画缩放叠加，任一关即停，见 ThemeStyles.rememberFlymeMotionIntensity。
     */
    var motionIntensity: Int
        get() = getInt("motionIntensity", 2).coerceIn(0, 2)
        set(v) = putInt("motionIntensity", v.coerceIn(0, 2))
    /**
     * 开屏音效开关（默认开，随账号同步，见 SETTINGS_SYNC_KEYS）。
     * 播放走铃声通道（USAGE_NOTIFICATION_RINGTONE），跟随铃声音量、
     * 静音/振动模式不响，见 ui/SplashSound.kt。
     */
    var splashSound: Boolean
        get() = getBoolean("splashSound", true)
        set(v) = putBoolean("splashSound", v)
    /**
     * 开屏震动开关（默认开，随账号同步，见 SETTINGS_SYNC_KEYS）。
     * 三次落地 boing 震动越蹦越轻 + 收尾小震，见 ui/SplashCover.kt；
     * 另跟随系统触觉反馈设置，动效强度为 0 时不震。
     */
    var splashHaptic: Boolean
        get() = getBoolean("splashHaptic", true)
        set(v) = putBoolean("splashHaptic", v)
    /**
     * 上次完整版开屏对应的包 versionCode（ui/SplashCover.kt）。
     * 0 = 从未播过完整版（首启）；与当前包版本不一致（首启/升级/
     * 降级换包）播 3.4s 完整版，一致播 2s 日常版。本机版本状态，
     * 不进账号同步白名单（换设备各自首启播完整版）。
     */
    var lastSplashVersionCode: Int
        get() = getInt("lastSplashVersionCode", 0)
        set(v) = putInt("lastSplashVersionCode", v)
    /**
     * 封面节拍律动：ExoPlayer PCM 频谱/鼓点分析驱动唱片呼吸与光晕
     * （player/SpectrumAnalyzer.kt，免录音权限）。默认开；
     * 与 ambientMotion 叠加生效（动态效果关或系统动画缩放为 0 时停）。
     */
    var beatPulse: Boolean
        get() = getBoolean("beatPulse", true)
        set(v) = putBoolean("beatPulse", v)
    /**
     * 按专辑封面定全局颜色（原「跟随歌曲取色」实验开关合并至此，
     * 沿用同一键，老用户开关状态不丢）：浅色模式下全站随当前封面取色，
     * 深色模式自动不启用。注入与生效范围见 AppRoot.GlobalTintProvider。
     */
    var dynamicAccent: Boolean
        get() = getBoolean("dynamicAccent", false)
        set(v) = putBoolean("dynamicAccent", v)
    /**
     * 自定义配色色相（0–360 度，色相滑杆）：themeStyle =
     * dsh-custom 时由 ui/ThemeEngine 按雾蓝档明度/彩度推导
     * 全套明暗 token 并过对比度守卫。默认 267（雾蓝色相）。
     */
    var themeCustomHue: Float
        get() = getFloat("themeCustomHue", 267f).let {
            if (it.isFinite()) it.coerceIn(0f, 360f) else 267f
        }
        set(v) = putFloat(
            "themeCustomHue",
            if (v.isFinite()) v.coerceIn(0f, 360f) else 267f,
        )
    /**
     * 已安装主题包 id 集合（逗号分隔落盘，默认五套全装）。
     * 未安装的主题包不可选；卸载当前正在用的包时由主题页
     * 先切回默认空气大圆角主题再卸载，不留悬空选择。非法 id 过滤。
     */
    var installedThemePacks: Set<String>
        get() {
            val raw = getString(
                "installedThemePacks", THEME_PACK_IDS.joinToString(","),
            )
            return raw.split(",").map { it.trim() }
                .filter { it in THEME_PACK_IDS }.toSet()
        }
        set(v) = putString(
            "installedThemePacks",
            THEME_PACK_IDS.filter { it in v }.joinToString(","),
        )
    /**
     * 用户主题包 manifest 数组（JSON 字符串，批次 2）：导入的
     * 主题包与工作室保存的自定义主题都存这里（schema 1，
     * 严格校验与解析在 ui/ThemePack.kt，非法条目加载时丢弃）。
     * 图片资产不进设置、落 filesDir/theme-packs/<id>/。
     * 随备份迁移（ImportExport 白名单），不进账号同步
     * （体积与资产完整性都只适合本机+备份两条路）。
     * 长度封顶防坏值撑爆设置文件，超限拒绝写入。
     */
    var userThemePacksJson: String
        get() = getString("userThemePacks", "[]")
        set(v) {
            if (v.length <= MAX_USER_THEME_PACKS_CHARS) {
                putString("userThemePacks", v)
            }
        }
    /**
     * 桌面图标底色款（批次 2）：default（原图红）/mist/daiqing/dusk/
     * turquoise/amber/graphite/sakura/paper，activity-alias
     * 切换见 ui/ThemePackUi.kt LauncherIconVariants。
     * 真值以 PackageManager 里启用的 alias 为准，这里只记
     * 用户上次选择（重装/系统还原后对齐展示）。
     */
    var launcherIconVariant: String
        get() = getString("launcherIconVariant", "default")
        set(v) = putString("launcherIconVariant", v)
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
        synchronized(shared.lock) { keys.forEach { settings.remove(it) } }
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
     * 存「已关闭」集合。至少保留一个平台音源开启。
     *
     * 默认开关（2026-12-18 实测后定版，见 go-music-api TEST-REPORT）：
     * 网易/QQ/Joox/B站/5sing/本地默认开（可靠通道）；
     * 酷狗（无 Cookie 直链恒失败）、酷我（直链接口坏、返回 "None"）、
     * 汽水（只有试听片段）、咪咕（搜索失效、歌词不稳）默认关，
     * 需要的用户在 设置→音源 里自行开启，开启后不再被默认覆盖
     * （首次手动切换时把默认集合物化落盘并打标记）。
     */
    val disabledSources: Set<String>
        get() {
            val stored = getString("disabledSources", "").split(",")
                .map { it.trim() }.filter { it.isNotBlank() }.toSet()
            return if (getString("sourceDefaultsApplied", "") == "1") stored
            else stored + DEFAULT_DISABLED_SOURCES
        }

    fun isSourceEnabled(source: String): Boolean = source !in disabledSources

    /** 返回 false = 这是最后一个开启的音源，拒绝关闭（UI 提示）。 */
    fun setSourceEnabled(source: String, enabled: Boolean): Boolean {
        // 首次手动切换：先把默认关闭集合物化，再应用本次开关，
        // 之后完全以用户选择为准（默认关的音源开启后不会被打回）。
        val cur = disabledSources.toMutableSet()
        if (enabled) cur.remove(source) else {
            val remaining = PLATFORM_SOURCES.count { it != source && it !in cur }
            if (remaining <= 0) return false
            cur.add(source)
        }
        putString("sourceDefaultsApplied", "1")
        putString("disabledSources", cur.joinToString(","))
        return true
    }

    /**
     * 解析通道开关：go=本地Go/自有服务器，meting=Meting 接口，gd=GD 接口，
     * altare=自有后端（搜索/歌词/封面备用，不取播放直链）。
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
        synchronized(shared.lock) {
            root.put("lastQueue", JSONArray(capped.map { it.toJson() }))
            // 队列被截断时下标也要钳回范围内，避免恢复时越界
            root.put("lastIndex", if (capped.isEmpty()) -1
                else index.coerceIn(0, capped.lastIndex))
            root.put("lastPositionMs", positionMs.coerceAtLeast(0L))
            root.put("lastQueueSavedAt", System.currentTimeMillis())
        }
        save()
    }

    /** 只更新位置（节拍/暂停时用，不重写整个队列 JSON）。 */
    fun saveLastPosition(positionMs: Long) {
        synchronized(shared.lock) {
            if (root.optJSONArray("lastQueue") == null) return
            root.put("lastPositionMs", positionMs.coerceAtLeast(0L))
            root.put("lastQueueSavedAt", System.currentTimeMillis())
        }
        save()
    }

    fun clearLastQueue() {
        synchronized(shared.lock) {
            root.remove("lastQueue")
            root.remove("lastIndex")
            root.remove("lastPositionMs")
            root.remove("lastQueueSavedAt")
        }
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
    fun exportJson(): String = synchronized(shared.lock) { root.toString(2) }

    /**
     * 导入整库 JSON：先完整校验（结构类型 + 全部列表可解析），
     * 校验通过才替换并落盘；任一步失败本机数据原样保留，
     * 绝不先覆盖文件再发现损坏。
     */
    @Synchronized
    fun importJson(text: String): Boolean {
        val obj = try { JSONObject(text) } catch (e: Exception) { return false }
        // 至少含一个已知数据键，任意 JSON 不能把整库冲掉
        val knownKeys = listOf(
            "favorites", "recents", "events", "userPlaylists",
            "savedPlaylists", "searchHistory", "settings",
        )
        if (knownKeys.none { obj.has(it) }) return false
        // 已知键类型必须正确（列表键是数组、settings 是对象）
        for (key in knownKeys - "settings") {
            if (obj.has(key) && obj.optJSONArray(key) == null) return false
        }
        if (obj.has("settings") && obj.optJSONObject("settings") == null) return false
        // 先把全部列表从候选数据解析出来，解析不抛错才动本机数据
        val favorites = trackListOf(obj, "favorites")
        val recents = trackListOf(obj, "recents")
        val events = loadEventsOf(obj)
        val userPlaylists = loadUserPlaylistsOf(obj)
        val saved = loadSavedOf(obj)
        val history = obj.optJSONArray("searchHistory").toStringList()
        val previous = root
        root = obj
        if (!saveSync()) {
            root = previous
            // 回滚后的旧数据也要落盘，盖掉可能已写一半的导入内容
            save()
            return false
        }
        _favorites.value = favorites
        _recents.value = recents
        _events.value = events
        _userPlaylists.value = userPlaylists
        _savedPlaylists.value = saved
        _searchHistory.value = history
        // 导入视为本机最新修改：设置/主题时间戳刷新到现在，
        // 账号同步的后写胜不会拿云端旧值盖掉刚导入的设置
        stampMetaValue("settingsUpdatedAt"); stampMetaValue("themeUpdatedAt")
        bumpSettings()
        save()
        return true
    }

    // ---------- 数据清理（权限与数据清单页） ----------
    fun clearFavorites() {
        // 先给现有收藏逐条打墓碑，云同步不会把清空的收藏并集回来
        _favorites.value.forEach {
            stampMeta("favRemoved", it.key); unstampMeta("favAdded", it.key)
        }
        _favorites.value = emptyList(); putTrackList("favorites", emptyList())
        save()
    }
    fun clearEvents() {
        _events.value = emptyList()
        synchronized(shared.lock) { root.put("events", JSONArray()) }
        // 清空时刻之前的事件同步时一律丢弃（见 AccountSync 统计合并）
        stampMetaValue("statsClearedAt"); stampMetaValue("statsUpdatedAt")
        save()
    }
    fun clearUserPlaylists() {
        _userPlaylists.value.forEach {
            stampMeta("playlistDeleted", it.id)
            unstampMeta("playlistUpdated", it.id)
        }
        _userPlaylists.value = emptyList(); saveUserPlaylists()
    }
    fun clearSavedPlaylists() {
        _savedPlaylists.value.forEach {
            val syncKey = "${it.source}:${it.id}"
            stampMeta("savedRemoved", syncKey); unstampMeta("savedAdded", syncKey)
        }
        _savedPlaylists.value = emptyList()
        synchronized(shared.lock) { root.put("savedPlaylists", JSONArray()) }
        save()
    }

    /**
     * 账号云同步合并结果一次性回写（0.4.0，见 data/AccountSync.kt）：
     * 收藏/歌单/统计/设置/主题与合并后的元数据在同一把锁里落盘，
     * StateFlow 同步刷新。直接写 root、不走 put* 钩子，避免把
     * 远端数据误记成本机刚刚修改（时间戳以合并结果为准）。
     */
    fun applySyncedData(
        favorites: List<Track>,
        userPlaylists: List<UserPlaylist>,
        savedPlaylists: List<PlaylistSummary>,
        events: List<PlayEvent>,
        settingsValues: Map<String, Any>,
        themeValues: Map<String, Any>,
        meta: JSONObject,
    ) {
        synchronized(shared.lock) {
            root.put("favorites", JSONArray(favorites.map { it.toJson() }))
            root.put(
                "userPlaylists",
                JSONArray(userPlaylists.map { it.toJson() }),
            )
            root.put(
                "savedPlaylists",
                JSONArray(savedPlaylists.map { it.toJson() }),
            )
            root.put("events", JSONArray(events.map { it.toJson() }))
            val settings = settings()
            (settingsValues + themeValues).forEach { (k, v) ->
                // 云端主题 id 先过合法名单：坏值归一默认主题，
                // 不让同步把本机已自愈的主题又写坏（getter 还有
                // 一层兜底，这里不让坏值进盘）
                val safe = if (k == "themeStyle" &&
                    (v !is String || !isValidThemeStyleId(v))
                ) DEFAULT_THEME_STYLE_ID else v
                when (safe) {
                    is String, is Boolean, is Int, is Long, is Double ->
                        settings.put(k, safe)
                }
            }
            root.put("accountSyncMeta", meta)
        }
        _favorites.value = favorites
        _userPlaylists.value = userPlaylists
        _savedPlaylists.value = savedPlaylists
        _events.value = events
        bumpSettings()
        save()
    }

    fun storageBytes(): Long = if (file.exists()) file.length() else 0

    companion object {
        @Volatile
        private var sharedState: SharedStoreState? = null

        /** 单例入口（与直接构造等价，状态全进程共享一份）。 */
        fun get(context: Context): Store = Store(context)

        private fun obtainShared(context: Context): SharedStoreState =
            sharedState ?: synchronized(this) {
                sharedState ?: SharedStoreState(context.applicationContext)
                    .also { sharedState = it }
            }

        /** 上次队列持久化上限（首），超出的尾部不落盘。 */
        const val LAST_QUEUE_MAX = 200

        // 每日缓存体积上限（见 saveDailyDiscover/saveDailySquare）
        const val DAILY_POOL_MAX = 160
        const val DAILY_SONG_POOL_MAX = 120
        const val DAILY_TOPLIST_MAX = 40
        const val DAILY_SQUARE_MAX = 90
        const val DAILY_DESC_MAX = 120

        /** 用户主题包 manifest 数组总长上限（约 24 包 × 64KB）。 */
        const val MAX_USER_THEME_PACKS_CHARS = 1536 * 1024

        /** 可开关的平台音源（顺序即设置页展示顺序）。 */
        val PLATFORM_SOURCES = listOf(
            "netease", "qq", "joox", "kugou", "kuwo",
            "migu", "soda", "bilibili", "fivesing", "local",
        )

        /** 可开关的解析通道。 */
        val PARSE_CHANNELS = listOf("go", "meting", "gd", "altare")

        /**
         * 默认关闭的平台音源（实测放不了歌/只有试听片段，见上方说明）：
         * 酷狗、酷我、咪咕、汽水。用户可在设置里开启。
         */
        val DEFAULT_DISABLED_SOURCES = setOf("kugou", "kuwo", "migu", "soda")
    }
}
