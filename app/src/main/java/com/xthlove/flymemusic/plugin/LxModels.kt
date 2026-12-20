package com.xthlove.flymemusic.plugin

import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.formatDuration
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * LX Music 自定义音源协议模型（纯逻辑，可单测）。
 *
 * 兼容面（公开 LX 脚本格式）：
 * - 脚本头注释元数据 @name/@description/@version/@author/@homepage
 * - send(EVENT_NAMES.inited, { sources: { <key>: { name, type:'music',
 *   actions:['musicUrl','lyric','pic'], qualitys:['128k','320k','flac'] } } })
 * - on(EVENT_NAMES.request, ({action, source, info}) => Promise)
 *   musicUrl: info={type, musicInfo} 返回直链字符串
 *   lyric:    info={musicInfo} 返回 {lyric,tlyric,rlyric,lxlyric} 或字符串
 *   pic:      info={musicInfo} 返回封面 URL 字符串
 * - search 为 Flyme 扩展动作（LX 标准无此动作，脚本声明了才调用）：
 *   info={keyword,page,limit} 返回歌曲对象数组。标准 LX 脚本只有
 *   musicUrl（至多 lyric/pic），搜索由宿主按子源平台走平台曲库
 *   （与 LX Music 本体一致：本体搜歌、脚本取链），见 LxSourceManager。
 *
 * 平台键映射：网易 wy / QQ tx / 酷狗 kg / 酷我 kw / 咪咕 mg（LX 标准键，
 * 个别脚本把 QQ 写成 qq，按别名匹配但分发时原样传脚本声明的键）。
 * 脚本也可声明自定义键；经 LX 子源搜索得到的曲目 source 记为
 * `lx:<脚本id>:<键>`，播放/歌词/封面再路由回该脚本，脚本失败时
 * GdApi 按平台键回落到对应平台通道。
 */
object LxProtocol {
    const val MAX_SCRIPT_BYTES = 2 * 1024 * 1024
    val ACTIONS = listOf("musicUrl", "lyric", "pic", "search")

    /** Flyme 平台 source -> LX 标准键；无映射返回 null。 */
    fun lxKeyOf(source: String): String? = when (source) {
        "netease" -> "wy"
        "qq" -> "tx"
        "kugou" -> "kg"
        "kuwo" -> "kw"
        "migu" -> "mg"
        else -> null
    }

    /** LX 子源键 -> Flyme 平台 source（宿主搜索/回落用）；自定义键返回 null。 */
    fun platformOfKey(key: String): String? = when (key.lowercase()) {
        "wy", "netease" -> "netease"
        "tx", "qq" -> "qq"
        "kg", "kugou" -> "kugou"
        "kw", "kuwo" -> "kuwo"
        "mg", "migu" -> "migu"
        else -> null
    }

    /** 脚本声明键与目标键是否同一平台（qq~tx、netease~wy 等别名等价）。 */
    fun keyMatches(declaredKey: String, wantKey: String): Boolean {
        if (declaredKey.equals(wantKey, ignoreCase = true)) return true
        val a = platformOfKey(declaredKey) ?: return false
        return a == platformOfKey(wantKey)
    }

    /** 子源键的人话平台名（搜索筛选/音源管理展示）。 */
    fun keyLabel(key: String): String = when (platformOfKey(key)) {
        "netease" -> "网易云音乐"
        "qq" -> "QQ音乐"
        "kugou" -> "酷狗音乐"
        "kuwo" -> "酷我音乐"
        "migu" -> "咪咕音乐"
        else -> key
    }

    /** 解析 `lx:<脚本id>:<键>` 形式的曲目来源；非此形式返回 null。 */
    fun parseLxTrackSource(source: String): Pair<String, String>? {
        if (!source.startsWith("lx:")) return null
        val rest = source.removePrefix("lx:")
        val idx = rest.lastIndexOf(':')
        if (idx <= 0 || idx == rest.length - 1) return null
        return rest.substring(0, idx) to rest.substring(idx + 1)
    }

    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** 脚本内静态出现的域名（导入确认时提示；动态拼接的域名运行时另行记录）。 */
    fun staticHosts(script: String): List<String> {
        val re = Regex("""https?://([A-Za-z0-9.\-]+)(?::\d+)?""")
        return re.findAll(script).map { it.groupValues[1].lowercase() }
            .distinct().take(24).toList()
    }

    fun hasHttpHost(script: String): Boolean =
        Regex("""http://[A-Za-z0-9.\-]+""").containsMatchIn(script)

    /** 是否像 LX 脚本（含 inited 声明）；仅作导入警告，不硬拦动态构造的脚本。 */
    fun looksLikeLxScript(script: String): Boolean =
        script.contains("inited") || script.contains("EVENT_NAMES")

    /**
     * 码率 -> LX 音质类型。脚本声明了 qualitys 时向下取最近可用档
     * （999=无损优先 -> flac24bit/flac；192 无标准档，取 320k 或降 128k）。
     */
    fun pickQuality(br: Int, qualitys: List<String>): String {
        // 只降不升：请求档以下取最近可用档。旧版 128k 请求会
        // 升到 192/320k、192k 请求先拿 320k，省流/低音质设置
        // 被脚本绕过；声明档全高于请求档时返回空串（无候选，
        // 回落内置通道），绝不拿更高档冒充。
        val want = when {
            br >= 999 -> listOf(
                "flac24bit", "flac", "hires", "master", "atmos_plus", "atmos",
                "320k", "192k", "128k",
            )
            br >= 320 -> listOf("320k", "192k", "128k")
            br >= 192 -> listOf("192k", "128k")
            else -> listOf("128k")
        }
        if (qualitys.isEmpty()) return want.first()
        return want.firstOrNull { it in qualitys } ?: ""
    }

    /** Track -> LX musicInfo（字段口径与 LX 桌面端一致）。 */
    fun musicInfo(track: Track, lxKey: String, qualitys: List<String>): JSONObject {
        val info = JSONObject()
        // search 返回的原始对象存在 extra 里，先铺底保证 songmid/hash 等私有字段不丢
        if (track.extra.isNotBlank()) {
            try {
                val extra = JSONObject(track.extra)
                extra.keys().forEach { k -> info.put(k, extra.opt(k)) }
            } catch (_: Exception) { /* extra 非 JSON 时忽略 */ }
        }
        info.put("name", track.name)
        // 部分脚本（咪咕按歌名取链等）读 songName 而非 name，两个都给
        if (info.optString("songName").isBlank()) info.put("songName", track.name)
        info.put("singer", track.artists.joinToString(" / "))
        info.put("source", lxKey)
        // 平台 ID 字段逐平台对齐（2026-12-20 用用户脚本实测：
        // 聚合脚本 songId = hash ?? songmid ?? id 全平台共用，
        // kg 强依赖 hash、mg 强依赖 copyrightId，缺了直接抛
        // 「无法获取歌曲ID」；tx/wy/kw 用 songmid）。
        // extra 铺底可能带串台字段：非酷狗曲目 extra 里的 hash
        // 会被脚本 hash 优先取走当歌曲 ID，必须剔除；copyrightId
        // 同理只留咪咕。
        val platform = platformOfKey(lxKey)
        if (platform != "kugou") info.remove("hash")
        if (platform != "migu") info.remove("copyrightId")
        // 可用 id：urlId/id 互为兜底，QQ 占位 "0" 不算可用
        fun usable(v: String) = v.takeIf { it.isNotBlank() && it != "0" }
        val primaryId = usable(track.urlId) ?: usable(track.id) ?: ""
        val extraSongmid = usable(info.optString("songmid"))
        when (platform) {
            "kugou" -> {
                // 酷狗 id 本身即文件 hash（Go 搜索口径），
                // extra.hash 优先，其次 urlId/id；songmid 同步给 hash
                val hash = usable(info.optString("hash")) ?: primaryId
                info.put("hash", hash)
                info.put("songmid", hash)
            }
            "migu" -> {
                val cid = usable(info.optString("copyrightId"))
                    ?: usable(track.id) ?: primaryId
                info.put("copyrightId", cid)
                info.put("songmid", extraSongmid ?: cid)
            }
            else -> {
                // tx=songmid(mid)、wy=歌曲 id、kw=rid，
                // 三者都在 urlId（QQ 官方搜索 urlId=mid）
                info.put("songmid", extraSongmid ?: primaryId)
            }
        }
        // LX 桌面端 musicInfo 带 id；不少脚本 wy/mg 直接读 musicInfo.id。
        // QQ 的 id 是数字 songid、songmid 是 mid，分开给；
        // id 为占位 "0"/空时用 primaryId 兜底，不给脚本喂假 id。
        val extraId = usable(info.optString("id"))
        info.put("id", extraId ?: usable(track.id) ?: primaryId)
        info.put("albumName", track.album)
        if (track.albumId.isNotBlank()) info.put("albumId", track.albumId)
        // QQ 专辑 mid 存在 picId（封面拼 URL 用），脚本读 albumMid 时给上
        if (platformOfKey(lxKey) == "qq" &&
            info.optString("albumMid").isBlank() && track.picId.isNotBlank() &&
            !track.picId.startsWith("http")
        ) {
            info.put("albumMid", track.picId)
            if (info.optString("albumId").isBlank()) {
                info.put("albumId", track.picId)
            }
        }
        info.put("interval", formatDuration(track.durationMs))
        if (track.coverUrl.isNotBlank()) info.put("img", track.coverUrl)
        val types = JSONArray()
        val typeMap = JSONObject()
        qualitys.ifEmpty { listOf("128k", "320k", "flac") }.forEach { q ->
            types.put(JSONObject().put("type", q).put("size", ""))
            typeMap.put(q, JSONObject().put("size", ""))
        }
        info.put("types", types)
        info.put("_types", typeMap)
        // Flyme 扩展字段：脚本可据此区分平台原始 id（标准脚本忽略即可）
        info.put("flymeSource", track.source)
        info.put("flymeId", track.id)
        platformOfKey(lxKey)?.let { info.put("flymePlatform", it) }
        return info
    }

    /** musicUrl 结果：字符串直链，或 {url} 对象（部分脚本的变体）。 */
    fun parseMusicUrl(value: Any?): String? {
        val url = when (value) {
            is String -> value
            is JSONObject -> value.optString("url")
            else -> ""
        }.trim()
        return url.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    fun parsePic(value: Any?): String? = parseMusicUrl(value)

    data class LxLyric(
        val lyric: String,
        val tlyric: String = "",
        val rlyric: String = "",
        val lxlyric: String = "",
    )

    fun parseLyric(value: Any?): LxLyric? = when (value) {
        is String -> value.takeIf { it.isNotBlank() }?.let { LxLyric(it) }
        is JSONObject -> {
            val l = LxLyric(
                lyric = value.optString("lyric"),
                tlyric = value.optString("tlyric"),
                rlyric = value.optString("rlyric"),
                lxlyric = value.optString("lxlyric"),
            )
            l.takeIf { it.lyric.isNotBlank() || it.lxlyric.isNotBlank() }
        }
        else -> null
    }

    /** lxlyric 逐字标签 `<起始ms,时长ms>` 去掉后按普通 LRC 解析（逐字轴暂不还原）。 */
    fun lxlyricToLrc(lxlyric: String): String =
        lxlyric.replace(Regex("""<\d+,\d+>"""), "")

    /** search 结果数组 -> Track 列表（source 记 lx:<脚本id>:<键>，原始对象存 extra）。 */
    fun parseSearchResults(value: Any?, scriptId: String, lxKey: String): List<Track> {
        val arr = when (value) {
            is JSONArray -> value
            is JSONObject -> value.optJSONArray("list") ?: return emptyList()
            else -> return emptyList()
        }
        val out = mutableListOf<Track>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name")
                .ifBlank { o.optString("songName") }
                .ifBlank { o.optString("title") }
            // 酷狗结果常只有 hash、咪咕只有 copyrightId，都可作曲目 id
            val songmid = o.optString("songmid")
                .ifBlank { o.optString("hash") }
                .ifBlank { o.optString("copyrightId") }
                .ifBlank { o.optString("id") }
            if (name.isBlank() || songmid.isBlank()) continue
            val singer = o.optString("singer").ifBlank { o.optString("artist") }
                .ifBlank {
                    o.optJSONArray("artists")?.let { a ->
                        (0 until a.length()).mapNotNull { j ->
                            a.optJSONObject(j)?.optString("name")
                                ?: a.optString(j).takeIf { it.isNotBlank() }
                        }.joinToString(" / ")
                    }.orEmpty()
                }
            val interval = o.optString("interval")
            out.add(
                Track(
                    id = songmid,
                    name = name,
                    artists = singer.split(Regex("""\s*/\s*|\s*&\s*"""))
                        .map { it.trim() }.filter { it.isNotBlank() },
                    album = o.optString("albumName").ifBlank { o.optString("album") },
                    source = "lx:$scriptId:$lxKey",
                    picId = o.optString("img"),
                    urlId = songmid,
                    lyricId = songmid,
                    durationMs = parseIntervalMs(interval),
                    coverUrl = o.optString("img"),
                    albumId = o.optString("albumId"),
                    extra = o.toString(),
                ),
            )
        }
        return out
    }

    private fun parseIntervalMs(interval: String): Long {
        val parts = interval.trim().split(":")
        if (parts.size !in 2..3) return 0
        return try {
            var sec = 0L
            for (p in parts) sec = sec * 60 + p.toLong()
            sec * 1000
        } catch (_: Exception) { 0 }
    }
}

/** 脚本头注释元数据。 */
data class LxScriptMeta(
    val name: String = "",
    val description: String = "",
    val version: String = "",
    val author: String = "",
    val homepage: String = "",
) {
    companion object {
        fun parse(script: String, fallbackName: String = ""): LxScriptMeta {
            // 只看文件头 4KB 内的注释行，避免正文字符串误匹配
            val head = script.take(4096)
            fun field(tag: String): String {
                val re = Regex("""(?m)^\s*\*?\s*@$tag\s+(.+?)\s*$""")
                return re.find(head)?.groupValues?.get(1)?.trim().orEmpty()
            }
            return LxScriptMeta(
                name = field("name").ifBlank { fallbackName },
                description = field("description"),
                version = field("version"),
                author = field("author"),
                homepage = field("homepage"),
            )
        }
    }
}

/** inited 声明的一个平台源。 */
data class LxSourceDef(
    val key: String,
    val name: String,
    val actions: List<String>,
    val qualitys: List<String>,
) {
    fun supports(action: String): Boolean =
        actions.isEmpty() || action in actions

    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key); put("name", name)
        put("actions", JSONArray(actions)); put("qualitys", JSONArray(qualitys))
    }

    companion object {
        fun fromJson(o: JSONObject): LxSourceDef = LxSourceDef(
            key = o.optString("key"),
            name = o.optString("name"),
            actions = o.optJSONArray("actions").toStrings(),
            qualitys = o.optJSONArray("qualitys").toStrings(),
        )

        /** 解析 inited 的 data：{ sources: { key: {...} } }。 */
        fun parseInited(data: JSONObject?): List<LxSourceDef> {
            val sources = data?.optJSONObject("sources") ?: return emptyList()
            val out = mutableListOf<LxSourceDef>()
            sources.keys().forEach { key ->
                val o = sources.optJSONObject(key) ?: return@forEach
                if (o.optString("type", "music") != "music") return@forEach
                out.add(
                    LxSourceDef(
                        key = key,
                        name = o.optString("name").ifBlank { key },
                        actions = o.optJSONArray("actions").toStrings()
                            .filter { it in LxProtocol.ACTIONS },
                        qualitys = o.optJSONArray("qualitys").toStrings(),
                    ),
                )
            }
            return out
        }
    }
}

internal fun JSONArray?.toStrings(): List<String> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotBlank() } }
}

/** 一条已导入脚本的持久化记录（脚本正文单独存文件）。 */
data class LxScriptRecord(
    val id: String,
    val meta: LxScriptMeta,
    val origin: String, // 文件名 / 粘贴 / URL / 示例
    val sha256: String,
    val sizeBytes: Int,
    val enabled: Boolean,
    val order: Int,
    val installedAt: Long,
    val sources: List<LxSourceDef> = emptyList(),
    /** 用户在音源管理里关掉的子源平台键（wy/tx/kg/kw/mg…）；默认全开。 */
    val disabledKeys: Set<String> = emptySet(),
    // 健康度（EWMA，与 ChannelHealth 同口径）
    val successEwma: Double = 0.7,
    val latencyEwmaMs: Double = 800.0,
    val samples: Int = 0,
    val consecutiveFail: Int = 0,
    val cooldownUntil: Long = 0,
    val lastError: String = "",
    val lastOkAt: Long = 0,
    val recentHosts: List<String> = emptyList(),
    val updateAlert: String = "",
) {
    /** 排序分：越小越先试。失败惩罚主导，手动顺序小权重。 */
    fun score(now: Long = System.currentTimeMillis()): Double =
        (1.0 - successEwma) * 2000.0 +
            minOf(latencyEwmaMs, 5000.0) / 5.0 +
            order * 100.0 +
            if (cooldownUntil > now) 100_000.0 else 0.0

    fun inCooldown(now: Long = System.currentTimeMillis()): Boolean = cooldownUntil > now

    /** 某子源平台是否开启（脚本总开关之外、逐平台开关）。 */
    fun isSubEnabled(key: String): Boolean =
        disabledKeys.none { LxProtocol.keyMatches(it, key) }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", meta.name); put("description", meta.description)
        put("version", meta.version); put("author", meta.author)
        put("homepage", meta.homepage)
        put("origin", origin); put("sha256", sha256); put("sizeBytes", sizeBytes)
        put("enabled", enabled); put("order", order); put("installedAt", installedAt)
        put("sources", JSONArray(sources.map { it.toJson() }))
        put("disabledKeys", JSONArray(disabledKeys.toList()))
        put("successEwma", successEwma); put("latencyEwmaMs", latencyEwmaMs)
        put("samples", samples); put("consecutiveFail", consecutiveFail)
        put("cooldownUntil", cooldownUntil); put("lastError", lastError)
        put("lastOkAt", lastOkAt); put("recentHosts", JSONArray(recentHosts))
        put("updateAlert", updateAlert)
    }

    companion object {
        fun fromJson(o: JSONObject): LxScriptRecord = LxScriptRecord(
            id = o.optString("id"),
            meta = LxScriptMeta(
                name = o.optString("name"), description = o.optString("description"),
                version = o.optString("version"), author = o.optString("author"),
                homepage = o.optString("homepage"),
            ),
            origin = o.optString("origin"), sha256 = o.optString("sha256"),
            sizeBytes = o.optInt("sizeBytes"), enabled = o.optBoolean("enabled", true),
            order = o.optInt("order"), installedAt = o.optLong("installedAt"),
            sources = o.optJSONArray("sources")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                    .map { LxSourceDef.fromJson(it) }
            } ?: emptyList(),
            disabledKeys = o.optJSONArray("disabledKeys").toStrings().toSet(),
            successEwma = o.optDouble("successEwma", 0.7),
            latencyEwmaMs = o.optDouble("latencyEwmaMs", 800.0),
            samples = o.optInt("samples"), consecutiveFail = o.optInt("consecutiveFail"),
            cooldownUntil = o.optLong("cooldownUntil"), lastError = o.optString("lastError"),
            lastOkAt = o.optLong("lastOkAt"),
            recentHosts = o.optJSONArray("recentHosts").toStrings(),
            updateAlert = o.optString("updateAlert"),
        )
    }
}
