package com.xthlove.flymemusic.plugin

import android.content.Context
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.parseLrc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * 自定义音源（LX 脚本）门面：导入/开关/删除 + 播放链路接入。
 *
 * 回落策略（与现有通道的关系）：
 * - 用户导入的 LX 音源默认启用（示例脚本除外）且优先级最高，
 *   排在本地Go/Meting/GD/官方之前；失败/无候选回落现有通道。
 * - musicUrl：启用脚本按健康分排序先试，
 *   单脚本动作超时 20s、连续失败 5 次冷却 2 分钟跳过；全部失败/无候选
 *   返回 null，由 GdApi 继续走现有通道（本地Go/Meting/GD/跨源）。
 * - lyric/pic：同样脚本先试，拿不到再走现有通道；脚本未声明该动作
 *   直接跳过、不记失败（标准聚合脚本只有 musicUrl）。
 * - search：来源为 `lx:<脚本id>:<键>`（搜索页 LX 子源筛选）。
 *   脚本声明了 search 扩展动作才调脚本；标准 LX 脚本无 search，
 *   由宿主按子源平台（wy→网易/tx→QQ/kg→酷狗/kw→酷我/mg→咪咕）
 *   走平台曲库搜索（与 LX Music 本体一致），结果打标 lx 来源，
 *   播放时路由回该脚本取链、失败回落平台通道。
 * - 子源平台逐个开关（disabledKeys）：关掉的平台不参与搜索与取链。
 * 脚本会话懒创建，冷启动不执行任何用户脚本；导入/启用后由 UI
 * 触发一次初始化，好让子源平台立刻出现在音源管理与搜索筛选里。
 */
class LxSourceManager private constructor(context: Context) {
    private val appContext = context.applicationContext
    val store = LxStore(appContext)
    private val engine = LxEngine(appContext, store)

    val scripts: StateFlow<List<LxScriptRecord>> = store.scripts

    fun logsOf(id: String): List<String> = engine.logsOf(id)

    /**
     * 最近一次 musicUrl 解析中每个脚本的失败原因（2026-12-20
     * 诊断增强：旧版 LX 全失败只给笼统报错，用户无从判断是
     * 脚本死了、冷却了还是没候选）。GdApi 最终报错时汇总展示。
     */
    private val musicUrlFailures =
        java.util.Collections.synchronizedList(mutableListOf<String>())

    fun lastMusicUrlFailures(): List<String> =
        synchronized(musicUrlFailures) { musicUrlFailures.toList() }

    private fun noteMusicUrlFailure(line: String) {
        synchronized(musicUrlFailures) {
            if (line !in musicUrlFailures) musicUrlFailures += line
        }
    }

    // ---------- 导入 / 管理 ----------

    /** 导入（或同内容更新）脚本；更新时销毁旧会话，下次使用按新正文重建。 */
    fun import(
        script: String,
        origin: String,
        fallbackName: String,
        enabled: Boolean,
    ): Pair<LxScriptRecord, Boolean> {
        val (record, updated) = store.import(script, origin, fallbackName, enabled)
        if (updated) engine.destroy(record.id)
        return record to updated
    }

    fun setEnabled(id: String, enabled: Boolean) {
        store.setEnabled(id, enabled)
        if (!enabled) engine.destroy(id)
    }

    /** 子源平台开关（音源管理页逐平台行）。 */
    fun setSubEnabled(id: String, key: String, enabled: Boolean) =
        store.setSubEnabled(id, key, enabled)

    /** 一条可搜索的 LX 子源（启用脚本 × 已开启的子源平台）。 */
    data class SubSource(val record: LxScriptRecord, val def: LxSourceDef) {
        /** 搜索来源标识 `lx:<脚本id>:<键>`（键原样用脚本声明的）。 */
        val sourceId: String get() = "lx:${record.id}:${def.key}"
    }

    /** 全部可搜索子源：搜索页筛选与音源管理共用这一份口径。 */
    fun subSources(): List<SubSource> = store.scripts.value
        .filter { it.enabled }
        .flatMap { record ->
            record.sources
                .filter { record.isSubEnabled(it.key) }
                .map { SubSource(record, it) }
        }

    /**
     * 静默初始化（导入/启用/进搜索页时）：拿到 sources 声明即可，
     * 不记健康度成败（初始化失败只写 lastError 给详情页看），
     * 避免还没播歌就先吃一记失败进冷却。
     */
    suspend fun initQuiet(id: String): List<LxSourceDef>? {
        val record = store.get(id) ?: return null
        if (!record.enabled) return null
        return try {
            engine.ensureInited(record)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            store.update(id) {
                it.copy(lastError = (e.message ?: "初始化失败").take(300))
            }
            null
        }
    }

    /** 把所有「已启用但还没声明子源」的脚本初始化一遍（顺序执行）。 */
    suspend fun ensureAllInited() {
        store.scripts.value
            .filter { it.enabled && it.sources.isEmpty() }
            .forEach { initQuiet(it.id) }
    }

    fun delete(id: String) {
        engine.destroy(id)
        store.delete(id)
    }

    fun move(id: String, delta: Int) = store.move(id, delta)

    /** 自写协议示例脚本（模拟数据）；导入后默认不启用，避免误当真音源。 */
    fun sampleScript(): String = try {
        appContext.assets.open("lx/sample-source.js").bufferedReader().readText()
    } catch (_: Exception) {
        ""
    }

    /** 测试初始化：执行脚本并返回其声明的 sources（详情页「测试」用）。 */
    suspend fun testInit(id: String): List<LxSourceDef> {
        val record = store.get(id) ?: throw IllegalStateException("脚本不存在")
        val started = System.currentTimeMillis()
        return try {
            val sources = engine.ensureInited(record)
            store.recordResult(id, true, System.currentTimeMillis() - started)
            sources
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            store.recordResult(
                id, false, System.currentTimeMillis() - started,
                e.message ?: "初始化失败",
            )
            throw e
        }
    }

    // ---------- 播放链路 ----------

    private data class Candidate(
        val record: LxScriptRecord,
        val sourceKey: String,
        val def: LxSourceDef?,
    )

    /**
     * 找能处理该曲目的启用脚本：lx: 来源只认原脚本；平台曲目按 LX 标准键
     * 匹配脚本 inited 声明（未初始化过的脚本 sources 为空，靠首次
     * ensureInited 后才有声明——为此未声明的启用脚本也纳入候选试一次，
     * 初始化后按声明过滤，不匹配则跳过且不记失败）。
     */
    private fun candidates(track: Track, action: String): List<Candidate> {
        val lxTrack = LxProtocol.parseLxTrackSource(track.source)
        val enabled = store.scripts.value.filter { it.enabled && !it.inCooldown() }
        val list = if (lxTrack != null) {
            val (scriptId, key) = lxTrack
            enabled.filter { it.id == scriptId && it.isSubEnabled(key) }
                .mapNotNull { record ->
                    val def = record.sources.firstOrNull {
                        LxProtocol.keyMatches(it.key, key)
                    }
                    when {
                        // 已声明但不支持该动作（如只有 musicUrl 的脚本
                        // 被问 lyric）：直接跳过，旧逻辑照样调用、吃
                        // 「action not support」并记失败拖进冷却。
                        def != null && !def.supports(action) -> null
                        // 分发键原样用脚本声明的键（qq/tx 别名不改写）
                        def != null -> Candidate(record, def.key, def)
                        record.sources.isEmpty() -> Candidate(record, key, null)
                        else -> null
                    }
                }
        } else {
            val key = LxProtocol.lxKeyOf(track.source) ?: return emptyList()
            enabled.mapNotNull { record ->
                if (!record.isSubEnabled(key)) return@mapNotNull null
                val def = record.sources.firstOrNull {
                    LxProtocol.keyMatches(it.key, key)
                }
                when {
                    def != null && def.supports(action) ->
                        Candidate(record, def.key, def)
                    def == null && record.sources.isEmpty() ->
                        Candidate(record, key, null) // 未初始化，先试后验
                    else -> null
                }
            }
        }
        return list.sortedBy { it.record.score() }
    }

    /**
     * 脚本直链候选（脚本 × 音质阶梯）：旧逻辑第一个脚本返回
     * 任意 URL 就接受并记成功——聚合脚本完整版后端全失败时
     * 最后的试听后端（~1 分钟片段）就这样被当整曲播，内置
     * 完整版通道也没机会试。现在产出候选交给 GdApi 统一
     * 校验：试听则换档位（320k 试听时 128k 常有整曲）、
     * 换脚本，再不行回落内置通道；健康度按最终判定记，
     * 返回试听链记失败不再记成功。候选总数封顶防拖过
     * 整体解析截止。
     */
    suspend fun musicUrlCandidates(
        track: Track,
        br: Int,
    ): List<suspend () -> com.xthlove.flymemusic.data.StreamCandidate?> {
        synchronized(musicUrlFailures) { musicUrlFailures.clear() }
        val attempts =
            mutableListOf<suspend () -> com.xthlove.flymemusic.data.StreamCandidate?>()
        val cands = candidates(track, "musicUrl")
        if (cands.isEmpty()) {
            // 无候选也要说清为什么：没导入/全禁用/全在冷却/
            // 子源平台被关/脚本未声明该平台
            val enabled = store.scripts.value.filter { it.enabled }
            val cooling = enabled.filter { it.inCooldown() }
            noteMusicUrlFailure(
                when {
                    store.scripts.value.isEmpty() -> "未导入任何 LX 脚本"
                    enabled.isEmpty() -> "LX 脚本全部被禁用"
                    cooling.size == enabled.size ->
                        "LX 脚本全部在失败冷却中（${cooling.joinToString("、") { it.meta.name }}）"
                    else -> "没有脚本声明/开启该曲目的子源平台"
                },
            )
        }
        for (candidate in cands) {
            val def = try {
                resolveDef(candidate, "musicUrl")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                store.recordResult(
                    candidate.record.id, false, 0,
                    e.message ?: "初始化失败",
                )
                noteMusicUrlFailure(
                    "${candidate.record.meta.name}：初始化失败 ${e.message ?: ""}",
                )
                null
            } ?: continue
            val picked = LxProtocol.pickQuality(br, def.qualitys)
            if (picked.isBlank()) {
                noteMusicUrlFailure(
                    "${candidate.record.meta.name}·${def.key}：" +
                        "声明音质 ${def.qualitys} 全高于请求档 ${br}k",
                )
                continue // 声明档全高于请求档，只降不升
            }
            // 同一首歌同一脚本只记一次失败：旧版每个音质档位
            // 失败各记一笔，一首歌四档全挂就 consecutiveFail
            // 冲到 4，再加歌词失败直接进 2 分钟冷却，后续所有
            // 歌 LX 候选被 candidates() 全滤掉，表现为「所有
            // LX 音源都听不了」。健康度按「脚本×歌曲」记。
            val failRecorded = java.util.concurrent.atomic.AtomicBoolean(false)
            fun recordFailOnce(latencyMs: Long, error: String) {
                if (failRecorded.compareAndSet(false, true)) {
                    store.recordResult(
                        candidate.record.id, false, latencyMs, error,
                    )
                }
            }
            // 阶梯从 picked 只往下：旧版固定补 320k，128k 请求
            // 试听被拒后反而升到 320k 再试，绕过用户音质设置
            val capKbps = com.xthlove.flymemusic.data.StreamGuard
                .lxQualityKbps(picked)
            val ladder = listOf(
                picked, "320k", "192k", "128k",
            ).distinct().filter { q ->
                (def.qualitys.isEmpty() || q in def.qualitys) &&
                    com.xthlove.flymemusic.data.StreamGuard
                        .lxQualityKbps(q) in 1..capKbps
            }
            for (quality in ladder) {
                attempts += {
                    val started = System.currentTimeMillis()
                    try {
                        val info = JSONObject()
                            .put("type", quality)
                            .put(
                                "musicInfo",
                                LxProtocol.musicInfo(track, def.key, def.qualitys),
                            )
                        val value = engine.callAction(
                            candidate.record, "musicUrl", def.key, info,
                            timeoutMs = MUSIC_URL_TIMEOUT_MS,
                        )
                        val url = LxProtocol.parseMusicUrl(value)
                            ?: throw IllegalStateException("未返回有效直链")
                        com.xthlove.flymemusic.data.StreamCandidate(
                            url = url,
                            label = "LX·${def.key}·$quality",
                            declaredKbps = com.xthlove.flymemusic.data
                                .StreamGuard.lxQualityKbps(quality),
                            qualityLabel = quality,
                            onAccepted = {
                                store.recordResult(
                                    candidate.record.id, true,
                                    System.currentTimeMillis() - started,
                                )
                            },
                            onRejected = { verdict ->
                                recordFailOnce(
                                    System.currentTimeMillis() - started,
                                    "直链被判$verdict（试听/无效）",
                                )
                                noteMusicUrlFailure(
                                    "${candidate.record.meta.name}·${def.key}·$quality：" +
                                        "直链被判$verdict（试听/无效）",
                                )
                            },
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        recordFailOnce(
                            System.currentTimeMillis() - started,
                            e.message ?: "取直链失败",
                        )
                        noteMusicUrlFailure(
                            "${candidate.record.meta.name}·${def.key}·$quality：" +
                                (e.message ?: "取直链失败"),
                        )
                        null
                    }
                }
                if (attempts.size >= 6) return attempts
            }
        }
        return attempts
    }

    /** 现有通道拿不到歌词时的脚本兜底。 */
    suspend fun tryLyric(track: Track): List<LyricLine> {
        for (candidate in candidates(track, "lyric")) {
            val started = System.currentTimeMillis()
            try {
                val def = resolveDef(candidate, "lyric") ?: continue
                val info = JSONObject().put(
                    "musicInfo",
                    LxProtocol.musicInfo(track, def.key, def.qualitys),
                )
                val value = engine.callAction(
                    candidate.record, "lyric", def.key, info,
                )
                val lyric = LxProtocol.parseLyric(value) ?: continue
                val lines = if (lyric.lyric.isNotBlank()) {
                    parseLrc(lyric.lyric, lyric.tlyric, lyric.rlyric)
                } else {
                    parseLrc(LxProtocol.lxlyricToLrc(lyric.lxlyric), lyric.tlyric)
                }
                if (lines.isNotEmpty()) {
                    store.recordResult(
                        candidate.record.id, true,
                        System.currentTimeMillis() - started,
                    )
                    return lines
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                store.recordResult(
                    candidate.record.id, false,
                    System.currentTimeMillis() - started,
                    e.message ?: "取歌词失败",
                )
            }
        }
        return emptyList()
    }

    /** 现有通道拿不到封面时的脚本兜底。 */
    suspend fun tryPic(track: Track): String? {
        for (candidate in candidates(track, "pic")) {
            try {
                val def = resolveDef(candidate, "pic") ?: continue
                val info = JSONObject().put(
                    "musicInfo",
                    LxProtocol.musicInfo(track, def.key, def.qualitys),
                )
                val value = engine.callAction(
                    candidate.record, "pic", def.key, info,
                    timeoutMs = 10_000,
                )
                LxProtocol.parsePic(value)?.let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 封面兜底失败静默，不记健康度（避免拖累播放排序）
            }
        }
        return null
    }

    /**
     * LX 子源搜索。sourceId 形如 `lx:<脚本id>:<键>`。
     *
     * 标准 LX 脚本没有 search 动作（只有 musicUrl/lyric/pic）——
     * 旧实现在此直接抛「该脚本不支持搜索」，等于导入的聚合脚本
     * 根本搜不了。LX Music 本体的做法是本体按平台搜歌、脚本只
     * 取链，这里对齐：脚本声明了 search 扩展才调脚本，否则经
     * [hostSearch] 走宿主平台曲库（wy→netease/tx→qq/kg→kugou/
     * kw→kuwo/mg→migu，由 GdApi 注入、绕过平台开关），结果打标
     * `lx:<脚本id>:<键>` 并在 extra 记 flymePlatform，播放路由回
     * 该脚本、失败时 GdApi 回落对应平台通道。
     */
    suspend fun searchBySourceId(
        sourceId: String,
        keyword: String,
        page: Int,
        count: Int,
        hostSearch: suspend (platform: String) -> List<Track>,
    ): List<Track> {
        val (scriptId, key) = LxProtocol.parseLxTrackSource(sourceId)
            ?: throw IllegalStateException("自定义音源标识无效")
        val record = store.get(scriptId)
            ?: throw IllegalStateException("该自定义音源已被删除")
        if (!record.enabled) {
            throw IllegalStateException("「${record.meta.name}」已在音源管理中禁用")
        }
        if (!record.isSubEnabled(key)) {
            throw IllegalStateException(
                "「${record.meta.name}」的${LxProtocol.keyLabel(key)}子源已关闭，" +
                    "去音源管理里打开",
            )
        }
        val started = System.currentTimeMillis()
        return try {
            val sources = engine.ensureInited(record)
            val def = sources.firstOrNull { LxProtocol.keyMatches(it.key, key) }
                ?: throw IllegalStateException("脚本未声明音源 $key")
            if (def.supports("search") && "search" in def.actions) {
                val info = JSONObject()
                    .put("keyword", keyword).put("page", page).put("limit", count)
                val value = engine.callAction(record, "search", def.key, info)
                val tracks = LxProtocol.parseSearchResults(value, scriptId, def.key)
                // 搜不到歌不是脚本故障，不记失败（旧逻辑记失败拖冷却）
                if (tracks.isNotEmpty()) {
                    store.recordResult(
                        scriptId, true, System.currentTimeMillis() - started,
                    )
                }
                tracks
            } else {
                val platform = LxProtocol.platformOfKey(def.key)
                    ?: throw IllegalStateException(
                        "子源「${def.name}」不是标准平台且脚本未声明 search 动作，无法搜索",
                    )
                hostSearch(platform).map { track ->
                    track.copy(
                        source = "lx:$scriptId:${def.key}",
                        extra = mergeExtraPlatform(track.extra, platform),
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            // 配置类错误（未声明/子源关闭/平台不支持）不是脚本健康问题
            throw e
        } catch (e: Exception) {
            store.recordResult(
                scriptId, false, System.currentTimeMillis() - started,
                e.message ?: "搜索失败",
            )
            throw e
        }
    }

    /** extra 里记宿主平台（GdApi 回落用），保留原有平台私有字段。 */
    private fun mergeExtraPlatform(extra: String, platform: String): String {
        val obj = try {
            if (extra.isBlank()) JSONObject() else JSONObject(extra)
        } catch (_: Exception) {
            JSONObject()
        }
        obj.put("flymePlatform", platform)
        return obj.toString()
    }

    /**
     * 候选的 source 声明：已声明直接用；未初始化的先 ensureInited 再验，
     * 不声明该键/动作返回 null 跳过（不记失败——不是脚本的错）。
     */
    private suspend fun resolveDef(
        candidate: Candidate,
        action: String,
    ): LxSourceDef? {
        candidate.def?.let { return it.takeIf { d -> d.supports(action) } }
        val sources = engine.ensureInited(candidate.record)
        val def = sources.firstOrNull {
            LxProtocol.keyMatches(it.key, candidate.sourceKey)
        } ?: return null
        if (!recordSubEnabled(candidate.record.id, def.key)) return null
        return def.takeIf { it.supports(action) }
    }

    private fun recordSubEnabled(id: String, key: String): Boolean =
        store.get(id)?.isSubEnabled(key) ?: false

    companion object {
        // 聚合脚本按窗口（4 并发）逐批试 10–20 个后端、单后端
        // timeout 5–8s，慢时两三批就过 12s；旧上限到点销毁会话，
        // 表现为「一直转圈然后走别的通道」。15s 与 GdApi 整体
        // 30s 解析截止配合：脚本返回试听链被拒后，还要留足
        // 时间给内置通道/跨源找整曲，不能让脚本吃满预算。
        private const val MUSIC_URL_TIMEOUT_MS = 15_000L

        @Volatile
        private var instance: LxSourceManager? = null

        fun get(context: Context): LxSourceManager =
            instance ?: synchronized(this) {
                instance ?: LxSourceManager(context).also { instance = it }
            }
    }
}
