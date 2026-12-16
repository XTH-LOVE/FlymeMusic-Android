package com.xthlove.flymemusic.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 第三批 B（31–35）本地存储，独立 JSON 文件 `flyme-batch3b.json`，
 * 不动主 Store 结构（与 CreativeAStore / ContentStore 同一套路）。
 *
 * - 31 每日歌单盲盒：按日期一条，生成即落盘（密封态），拆开只记
 *   openedAt，当日重复进入看到的是同一盒、同一内容。
 * - 32 听歌足迹：只存城市名/地区名与听歌样本，**不存经纬度**
 *   （定位只在内存里反查城市名，查完即弃）。
 * - 34 副歌循环：按歌曲记用户微调过的起止与开关。
 * - 35 每首歌音量记忆：按歌曲记衰减因子（0.05..1，1 = 不记忆）。
 * - 33 朗读语速/音调、32 自动记录开关等小偏好也放这里。
 */

/** 一天的盲盒。openedAt=0 表示还没拆；playlist 为空表示本地歌曲盲盒。 */
data class BlindBoxRecord(
    val date: String, // yyyy-MM-dd（本地日期，与 Store.todayKey 同口径）
    val generatedAt: Long,
    val openedAt: Long = 0L,
    val playlist: PlaylistSummary? = null,
    val tracks: List<Track> = emptyList(),
    /** 内容来源说明，如「网易云推荐池」「你的收藏与最近播放」，如实标注。 */
    val sourceLabel: String = "",
) {
    val opened: Boolean get() = openedAt > 0L

    fun toJson(): JSONObject = JSONObject().apply {
        put("date", date); put("generatedAt", generatedAt); put("openedAt", openedAt)
        playlist?.let { put("playlist", it.toJson()) }
        put("tracks", JSONArray(tracks.map { it.toJson() }))
        put("sourceLabel", sourceLabel)
    }

    companion object {
        fun fromJson(o: JSONObject): BlindBoxRecord {
            val arr = o.optJSONArray("tracks")
            val tracks = mutableListOf<Track>()
            if (arr != null) for (i in 0 until arr.length()) {
                try {
                    val t = Track.fromJson(arr.getJSONObject(i))
                    if (t.id.isNotBlank() && t.name.isNotBlank()) tracks.add(t)
                } catch (_: Exception) { /* 坏项跳过 */ }
            }
            return BlindBoxRecord(
                date = o.optString("date"),
                generatedAt = o.optLong("generatedAt"),
                openedAt = o.optLong("openedAt"),
                playlist = o.optJSONObject("playlist")?.let {
                    try { PlaylistSummary.fromJson(it) } catch (_: Exception) { null }
                }?.takeIf { it.id.isNotBlank() && it.name.isNotBlank() },
                tracks = tracks,
                sourceLabel = o.optString("sourceLabel"),
            )
        }
    }
}

/** 一个听歌城市足迹（城市级，不含坐标）。 */
data class FootprintEntry(
    val id: String,
    val city: String,
    /** 省/州等上一级地区名，可空；与 city 一起做合并键，避免同名城市混淆。 */
    val region: String = "",
    /** 最近一次记录方式：manual=手动添加，location=定位反查。 */
    val source: String = "manual",
    val count: Int = 1,
    val firstAt: Long = System.currentTimeMillis(),
    val lastAt: Long = System.currentTimeMillis(),
    val lastTrackName: String = "",
    val lastArtist: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("city", city); put("region", region)
        put("source", source); put("count", count)
        put("firstAt", firstAt); put("lastAt", lastAt)
        put("lastTrackName", lastTrackName); put("lastArtist", lastArtist)
    }

    companion object {
        fun fromJson(o: JSONObject) = FootprintEntry(
            id = o.optString("id"), city = o.optString("city"),
            region = o.optString("region"), source = o.optString("source", "manual"),
            count = o.optInt("count", 1).coerceAtLeast(1),
            firstAt = o.optLong("firstAt"), lastAt = o.optLong("lastAt"),
            lastTrackName = o.optString("lastTrackName"),
            lastArtist = o.optString("lastArtist"),
        )
    }
}

/** 一首歌的音量记忆（衰减因子，1 为原始音量不入表）。 */
data class TrackVolumeEntry(
    val key: String, // Track.key = source:id
    val name: String,
    val artist: String,
    val factor: Float,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key); put("name", name); put("artist", artist)
        put("factor", factor.toDouble()); put("updatedAt", updatedAt)
    }

    companion object {
        fun fromJson(o: JSONObject) = TrackVolumeEntry(
            key = o.optString("key"), name = o.optString("name"),
            artist = o.optString("artist"),
            factor = o.optDouble("factor", 1.0).toFloat().coerceIn(0.05f, 1f),
            updatedAt = o.optLong("updatedAt"),
        )
    }
}

/** 一首歌的副歌循环偏好（识别结果经用户微调后落盘，下次自动套用）。 */
data class ChorusSegmentPref(
    val key: String,
    val name: String,
    val startMs: Long,
    val endMs: Long,
    val enabled: Boolean,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key); put("name", name)
        put("startMs", startMs); put("endMs", endMs)
        put("enabled", enabled); put("updatedAt", updatedAt)
    }

    companion object {
        fun fromJson(o: JSONObject) = ChorusSegmentPref(
            key = o.optString("key"), name = o.optString("name"),
            startMs = o.optLong("startMs").coerceAtLeast(0L),
            endMs = o.optLong("endMs").coerceAtLeast(0L),
            enabled = o.optBoolean("enabled", false),
            updatedAt = o.optLong("updatedAt"),
        )
    }
}

class Batch3BStore private constructor(context: Context) {
    private val file = File(context.filesDir, "flyme-batch3b.json")
    private var root: JSONObject = try {
        if (file.exists()) JSONObject(file.readText()) else JSONObject()
    } catch (_: Exception) { JSONObject() }

    @Synchronized
    private fun save() {
        try { file.writeText(root.toString()) } catch (_: Exception) { /* 写失败忽略 */ }
    }

    /** 小偏好变更计数，页面 collect 后重读 poemRate 等普通属性。 */
    private val _prefsVersion = MutableStateFlow(0)
    val prefsVersion: StateFlow<Int> = _prefsVersion
    private fun bumpPrefs() { _prefsVersion.value += 1 }

    // ---------- 31 歌单盲盒 ----------
    private val _blindBoxes = MutableStateFlow(loadBlindBoxes())
    val blindBoxes: StateFlow<List<BlindBoxRecord>> = _blindBoxes

    private fun loadBlindBoxes(): List<BlindBoxRecord> {
        val arr = root.optJSONArray("blindBoxes") ?: return emptyList()
        val out = mutableListOf<BlindBoxRecord>()
        for (i in 0 until arr.length()) {
            try {
                val r = BlindBoxRecord.fromJson(arr.getJSONObject(i))
                if (r.date.isNotBlank() && (r.playlist != null || r.tracks.isNotEmpty())) out.add(r)
            } catch (_: Exception) { /* 坏项跳过 */ }
        }
        return out.sortedByDescending { it.date }
    }

    private fun saveBlindBoxes() {
        root.put("blindBoxes", JSONArray(_blindBoxes.value.map { it.toJson() })); save()
    }

    fun blindBox(date: String): BlindBoxRecord? =
        _blindBoxes.value.firstOrNull { it.date == date }

    /**
     * 落盘一盒（按日期 upsert，上限 60 天）。
     * 已拆开的盒子不允许被未拆版本覆盖——当日只拆一次的硬保证在存储层。
     */
    fun saveBlindBox(record: BlindBoxRecord) {
        val existing = blindBox(record.date)
        if (existing != null && existing.opened && !record.opened) return
        val merged = if (existing != null && existing.opened && record.openedAt == 0L) {
            record.copy(openedAt = existing.openedAt)
        } else record
        _blindBoxes.value = (listOf(merged) +
            _blindBoxes.value.filter { it.date != record.date })
            .sortedByDescending { it.date }.take(60)
        saveBlindBoxes()
    }

    /** 拆盒：只在第一次调用时记 openedAt，之后重复调用不改时间。 */
    fun markBlindBoxOpened(date: String): BlindBoxRecord? {
        val cur = blindBox(date) ?: return null
        if (cur.opened) return cur
        val opened = cur.copy(openedAt = System.currentTimeMillis())
        _blindBoxes.value = _blindBoxes.value.map { if (it.date == date) opened else it }
        saveBlindBoxes()
        return opened
    }

    // ---------- 32 听歌足迹 ----------
    private val _footprints = MutableStateFlow(loadFootprints())
    val footprints: StateFlow<List<FootprintEntry>> = _footprints

    private fun loadFootprints(): List<FootprintEntry> {
        val arr = root.optJSONArray("footprints") ?: return emptyList()
        val out = mutableListOf<FootprintEntry>()
        for (i in 0 until arr.length()) {
            try {
                val e = FootprintEntry.fromJson(arr.getJSONObject(i))
                if (e.city.isNotBlank()) out.add(e)
            } catch (_: Exception) { /* 坏项跳过 */ }
        }
        return out.sortedByDescending { it.lastAt }
    }

    private fun saveFootprints() {
        root.put("footprints", JSONArray(_footprints.value.map { it.toJson() })); save()
    }

    /**
     * 记一次足迹：同城市+地区合并（次数+1、更新最近歌曲），
     * 否则新建。track 可空（手动添加时没在放歌）。
     */
    fun recordFootprint(
        city: String,
        region: String = "",
        source: String = "manual",
        track: Track? = null,
    ): FootprintEntry? {
        val cleanCity = city.trim().take(40)
        if (cleanCity.isBlank()) return null
        val cleanRegion = region.trim().take(40)
        val now = System.currentTimeMillis()
        val existing = _footprints.value.firstOrNull {
            it.city == cleanCity && it.region == cleanRegion
        }
        val entry = if (existing != null) {
            existing.copy(
                source = source,
                count = existing.count + 1,
                lastAt = now,
                lastTrackName = track?.name ?: existing.lastTrackName,
                lastArtist = track?.artistText ?: existing.lastArtist,
            )
        } else {
            FootprintEntry(
                id = "fp$now",
                city = cleanCity, region = cleanRegion, source = source,
                count = 1, firstAt = now, lastAt = now,
                lastTrackName = track?.name ?: "",
                lastArtist = track?.artistText ?: "",
            )
        }
        _footprints.value = (listOf(entry) +
            _footprints.value.filter { it.id != entry.id })
            .sortedByDescending { it.lastAt }.take(200)
        saveFootprints()
        return entry
    }

    fun removeFootprint(id: String) {
        _footprints.value = _footprints.value.filter { it.id != id }
        saveFootprints()
    }

    fun clearFootprints() {
        _footprints.value = emptyList()
        saveFootprints()
    }

    /** 32 自动记录开关（默认关；开也还要定位权限，见 FootprintEngine）。 */
    var footprintAutoRecord: Boolean
        get() = root.optBoolean("footprintAutoRecord", false)
        set(v) { root.put("footprintAutoRecord", v); save(); bumpPrefs() }

    // ---------- 33 朗读偏好 ----------
    /** TTS 语速 0.5..2.0，默认 0.92（读诗稍慢）。 */
    var poemRate: Float
        get() = root.optDouble("poemRate", 0.92).toFloat().coerceIn(0.5f, 2f)
        set(v) { root.put("poemRate", v.coerceIn(0.5f, 2f).toDouble()); save(); bumpPrefs() }

    /** TTS 音调 0.5..2.0，默认 1.0。 */
    var poemPitch: Float
        get() = root.optDouble("poemPitch", 1.0).toFloat().coerceIn(0.5f, 2f)
        set(v) { root.put("poemPitch", v.coerceIn(0.5f, 2f).toDouble()); save(); bumpPrefs() }

    // ---------- 34 副歌循环偏好 ----------
    private val _chorusPrefs = MutableStateFlow(loadChorusPrefs())
    val chorusPrefs: StateFlow<List<ChorusSegmentPref>> = _chorusPrefs

    private fun loadChorusPrefs(): List<ChorusSegmentPref> {
        val arr = root.optJSONArray("chorusPrefs") ?: return emptyList()
        val out = mutableListOf<ChorusSegmentPref>()
        for (i in 0 until arr.length()) {
            try {
                val p = ChorusSegmentPref.fromJson(arr.getJSONObject(i))
                if (p.key.isNotBlank() && p.endMs > p.startMs) out.add(p)
            } catch (_: Exception) { /* 坏项跳过 */ }
        }
        return out.sortedByDescending { it.updatedAt }
    }

    private fun saveChorusPrefs() {
        root.put("chorusPrefs", JSONArray(_chorusPrefs.value.map { it.toJson() })); save()
    }

    fun chorusPref(key: String): ChorusSegmentPref? =
        _chorusPrefs.value.firstOrNull { it.key == key }

    fun saveChorusPref(pref: ChorusSegmentPref) {
        if (pref.endMs <= pref.startMs) return
        _chorusPrefs.value = (listOf(pref) +
            _chorusPrefs.value.filter { it.key != pref.key })
            .sortedByDescending { it.updatedAt }.take(300)
        saveChorusPrefs()
    }

    fun removeChorusPref(key: String) {
        _chorusPrefs.value = _chorusPrefs.value.filter { it.key != key }
        saveChorusPrefs()
    }

    // ---------- 35 每首歌音量记忆 ----------
    private val _trackVolumes = MutableStateFlow(loadTrackVolumes())
    val trackVolumes: StateFlow<List<TrackVolumeEntry>> = _trackVolumes

    private fun loadTrackVolumes(): List<TrackVolumeEntry> {
        val arr = root.optJSONArray("trackVolumes") ?: return emptyList()
        val out = mutableListOf<TrackVolumeEntry>()
        for (i in 0 until arr.length()) {
            try {
                val e = TrackVolumeEntry.fromJson(arr.getJSONObject(i))
                if (e.key.isNotBlank() && e.factor < 0.995f) out.add(e)
            } catch (_: Exception) { /* 坏项跳过 */ }
        }
        return out.sortedByDescending { it.updatedAt }
    }

    private fun saveTrackVolumes() {
        root.put("trackVolumes", JSONArray(_trackVolumes.value.map { it.toJson() })); save()
    }

    fun volumeFactorFor(key: String): Float? =
        _trackVolumes.value.firstOrNull { it.key == key }?.factor

    /**
     * 记一首歌的音量因子。调回 100%（≥0.995）即清除记忆——
     * 原始音量不需要记，列表里也不该留一条「100%」。
     */
    fun setTrackVolume(track: Track, factor: Float) {
        val f = factor.coerceIn(0.05f, 1f)
        if (f >= 0.995f) {
            removeTrackVolume(track.key)
            return
        }
        val entry = TrackVolumeEntry(
            key = track.key, name = track.name, artist = track.artistText,
            factor = f, updatedAt = System.currentTimeMillis(),
        )
        _trackVolumes.value = (listOf(entry) +
            _trackVolumes.value.filter { it.key != track.key })
            .sortedByDescending { it.updatedAt }.take(500)
        saveTrackVolumes()
    }

    fun removeTrackVolume(key: String) {
        if (_trackVolumes.value.none { it.key == key }) return
        _trackVolumes.value = _trackVolumes.value.filter { it.key != key }
        saveTrackVolumes()
    }

    fun clearTrackVolumes() {
        _trackVolumes.value = emptyList()
        saveTrackVolumes()
    }

    companion object {
        @Volatile private var instance: Batch3BStore? = null
        fun get(context: Context): Batch3BStore =
            instance ?: synchronized(this) {
                instance ?: Batch3BStore(context.applicationContext).also { instance = it }
            }
    }
}
