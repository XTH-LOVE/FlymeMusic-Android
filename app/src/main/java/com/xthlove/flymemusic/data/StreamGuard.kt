package com.xthlove.flymemusic.data

/**
 * 试听片段防线（修「所有音源只有 1 分钟」）。
 *
 * 根因：旧解析链是「先到先得」——LX 脚本最优先、其后本地 Go /
 * Meting / GD / 跨源，任何通道只要返回一个非空 URL 就直接播，
 * 从不校验这个 URL 是整曲还是试听片段。于是：
 * - LX 聚合脚本的完整版后端全失败时，最后的试听后端（如脚本
 *   注释自述「只回 ~1 分钟试听片段」的 vkeys）返回试听链，
 *   宿主照单全收，还把脚本记为成功；完整版的内置通道根本
 *   没机会试（LX 排第一且成功即返回）。
 * - 本地 Go 对 VIP 歌可能返回试听链但 quality 仍标
 *   standard/higher（只有 soda 等少数平台标 preview），
 *   旧代码只认 quality=="preview" 一个标记。
 * - Meting QQ type=url 实测返回 HTTP 200 空 body（text/html），
 *   旧代码把接口 URL 本身当直链返回并记通道成功，跨源 Joox
 *   完整版兜底永远轮不到。
 * - GD 返回 JSON 带 size/br（实测 320k 整曲 size 与时长吻合），
 *   旧代码只取 url 把 size/br 丢掉，无从判断。
 * - 试听链还会被 PlayerController 直链缓存（150s）与 GD
 *   types=url 内存缓存（3 分钟）缓存，重试仍命中同一条。
 *
 * 修法：每个通道/档位产出 [StreamCandidate]，统一过
 * [classify]：用声明码率/文件大小（GD size、Go quality、
 * LX 音质、Meting 请求档）+ Range 探测的真实总字节数估算
 * 实际时长，与歌曲时长比对。整曲立即采用；试听/无效继续
 * 换档位、换通道、换跨源；可疑先暂存、找完整版优先，
 * 实在只有可疑才用可疑；只有试听时明确报错，不播 1 分钟。
 */

/** 候选直链的判定结果。 */
enum class StreamVerdict {
    /** 估算时长与歌曲时长吻合（或无试听迹象且大小合理）：整曲。 */
    FULL,

    /** 大小/时长对不上但证据不足（短歌/未知时长/无总大小）：暂存，继续找整曲。 */
    SUSPECT,

    /** 探测本身失败（超时/断网）：无法证伪，暂存，继续找可验证的整曲。 */
    UNKNOWN,

    /** 试听标记或估算时长远小于歌曲时长：绝不采用，换源/换档。 */
    PREVIEW,

    /** 不是音频（HTML/JSON 错误页、空 body、404 等）：绝不采用。 */
    INVALID,

    /** 探测被拒（403，Range/UA 可能被 CDN 拦）：播放器未必播不了，最后兜底。 */
    PROBE_BLOCKED,
}

/** Range 探测结果（见 Http.probeStream）。totalBytes=-1 表示未知。 */
data class StreamProbe(
    val status: Int,
    val totalBytes: Long,
    val contentType: String,
    val finalUrl: String,
)

/**
 * 一条候选直链。[declaredKbps] 是通道声明的实际码率
 * （GD br / Go quality 换算 / LX 音质 / Meting 请求档），
 * [declaredBytes] 是通道声明的文件大小（GD size），
 * [preProbe] 是通道已顺带拿到的探测结果（Meting 跟随重定向
 * 时已探过，避免二次请求）。[onAccepted]/[onRejected] 供
 * 通道记健康度与失效缓存（试听链不许留在缓存里）。
 */
class StreamCandidate(
    /** 探测跟随重定向后会更新为最终 CDN 地址。 */
    var url: String,
    val label: String,
    /** 由 GdApi 候选循环回填（记通道健康度用）。 */
    var channel: Channel? = null,
    val declaredKbps: Int = 0,
    val declaredBytes: Long = 0,
    val qualityLabel: String = "",
    val preProbe: StreamProbe? = null,
    val onAccepted: (() -> Unit)? = null,
    val onRejected: ((StreamVerdict) -> Unit)? = null,
    /** 排序罚分（超请求档的完整版=1）：只影响暂存择优，不硬拒。 */
    var penalty: Int = 0,
)

data class StreamClassification(
    val verdict: StreamVerdict,
    /** 按大小/码率估算的实际时长，0=估不出来。 */
    val estDurationMs: Long = 0,
    val reason: String = "",
)

object StreamGuard {

    /** URL/档位里的试听标记（命中即试听，不用再估算）。 */
    private val TRIAL_MARKERS = listOf(
        "preview", "freetrial", "free-trial", "free_trial",
        "mp3-preview", "audiopreview", "audio-preview",
        "only_vip", "onlyvip", "opi30s",
    )

    // 裸 "trial" 只认路径段（/trial/、_trial. 等），签名 token 里
    // 偶然含 trial 子串不许把完整版误杀成试听。
    private val TRIAL_SEGMENT = Regex("(^|[/_.\\-])trial([/_.\\-]|$)")

    fun hasTrialMarker(url: String, qualityLabel: String = ""): Boolean {
        if (qualityLabel.equals("preview", ignoreCase = true)) return true
        val u = url.lowercase()
        return TRIAL_MARKERS.any { it in u } || TRIAL_SEGMENT.containsMatchIn(u)
    }

    /** Go quality 名 -> 名义码率 kbps（实测 qualities 接口口径）。 */
    fun goQualityKbps(quality: String): Int = when (quality.lowercase()) {
        "preview" -> 0
        "low" -> 64
        "standard" -> 128
        "higher" -> 192
        "high" -> 320
        "ultra" -> 640
        "lossless", "hires", "atmos", "atmos_51", "spatial",
        "vivid", "master" -> 900
        else -> 0
    }

    /** LX 音质名 -> 名义码率 kbps。 */
    fun lxQualityKbps(quality: String): Int = when (quality.trim().lowercase()) {
        "128k", "128", "lq", "standard" -> 128
        "192k", "192" -> 192
        "320k", "320", "hq", "high" -> 320
        "flac", "flac24bit", "flac24", "sq", "lossless", "hires",
        "hi-res", "atmos", "atmos_plus", "atmos+", "master" -> 900
        else -> 0
    }

    /** QQ/Joox 文件名前缀 -> 码率（M500=128k、M800=320k、F000=FLAC）。 */
    private fun filenameKbps(url: String): Int {
        val path = url.substringBefore('?').uppercase()
        return when {
            "/M800" in path -> 320
            "/M500" in path -> 128
            "/F000" in path -> 900
            else -> 0
        }
    }

    /**
     * 按大小/码率估算时长。无损档名义 900kbps 但 FLAC 实际
     * 平均常在 600–1100，用 550 作保守下限估算，避免整曲
     * FLAC 被误判成试听；试听 FLAC（60s）在此口径下估算
     * 仍远小于整曲时长，不会漏放。
     */
    fun estimateDurationMs(bytes: Long, kbps: Int): Long {
        if (bytes <= 0 || kbps <= 0) return 0
        // MP3 档声明常是上限：VBR 实际平均可低 15-40%（LX/QQ
        // 标 320k 实测平均 180-260k 常见），按声明值估算会把
        // 完整版估短近半、误判试听。打 85 折估算，60s 试听
        // 估算仍远小于整曲，不会漏放。
        val effectiveKbps = when {
            kbps >= 700 -> 550
            kbps >= 128 -> kbps * 85 / 100
            else -> kbps
        }
        return bytes * 8 / effectiveKbps
    }

    /**
     * 判定一条候选。[trackDurationMs] 为歌曲真实时长（0=未知），
     * [probe] 为 Range 探测结果（null=探测网络失败）。
     */
    fun classify(
        trackDurationMs: Long,
        candidate: StreamCandidate,
        probe: StreamProbe?,
    ): StreamClassification {
        if (hasTrialMarker(candidate.url, candidate.qualityLabel)) {
            return StreamClassification(
                StreamVerdict.PREVIEW, 0, "试听标记（${candidate.label}）",
            )
        }
        if (probe != null) {
            val type = probe.contentType.lowercase()
            when {
                // 探测被拒不等于播不了：不少 CDN 拒 Range/无 Referer
                // 的探测（403/405/416/400/429/5xx），播放器正常
                // GET 却能播。旧版除 403 外一律判 INVALID 硬杀，
                // LX/QQ 完整版整批被误杀。只有 404/410 是真没了。
                probe.status !in 200..299 &&
                    probe.status != 404 && probe.status != 410 ->
                    return StreamClassification(
                        StreamVerdict.PROBE_BLOCKED, 0,
                        "探测被拒 HTTP ${probe.status}",
                    )
                probe.status !in 200..299 -> return StreamClassification(
                    StreamVerdict.INVALID, 0, "探测 HTTP ${probe.status}",
                )
                // text/plain 不判无效：部分 CDN 就这么发音频；
                // 真错误页已被探测首字节嗅探改标 text/html。
                type.contains("text/html") || type.contains("application/json") ->
                    return StreamClassification(
                        StreamVerdict.INVALID, 0,
                        "返回的不是音频（$type）",
                    )
                // 200 但总大小为 0：Meting QQ 空 body 就是这种，
                // 旧代码把接口 URL 当直链播，必然失败还记成功。
                probe.totalBytes == 0L -> return StreamClassification(
                    StreamVerdict.INVALID, 0, "直链为空（0 字节）",
                )
            }
        }

        val bytes = when {
            probe != null && probe.totalBytes > 0 -> probe.totalBytes
            candidate.declaredBytes > 0 -> candidate.declaredBytes
            else -> 0L
        }
        val kbps = candidate.declaredKbps.takeIf { it > 0 }
            ?: filenameKbps(candidate.url)
        val estMs = estimateDurationMs(bytes, kbps)

        if (trackDurationMs > 90_000 && estMs > 0) {
            val ratio = estMs.toDouble() / trackDurationMs
            return when {
                // 试听硬判要双证据：比例极低，或估算就是经典
                // 30/60s 片段长。估算 >80s 又比例过半的更像
                // VBR 完整版被低估/版本时长差，只暂存可疑、
                // 优先找更可信的，实在没有也播它，不全失败。
                ratio < 0.50 || (ratio < 0.62 && estMs <= 80_000) ->
                    StreamClassification(
                        StreamVerdict.PREVIEW, estMs,
                        "估算时长 ${estMs / 1000}s 远小于歌曲 ${trackDurationMs / 1000}s",
                    )
                ratio < 0.80 -> StreamClassification(
                    StreamVerdict.SUSPECT, estMs,
                    "估算时长 ${estMs / 1000}s 小于歌曲 ${trackDurationMs / 1000}s",
                )
                else -> StreamClassification(StreamVerdict.FULL, estMs, "时长吻合")
            }
        }
        if (trackDurationMs > 90_000 && bytes > 0 && kbps <= 0) {
            // 码率未知时看隐含码率：整曲不可能低于 40kbps，
            // 试听片段摊到整曲时长上隐含码率极低。
            val impliedKbps = bytes * 8 / (trackDurationMs / 1000)
            return when {
                impliedKbps < 28 -> StreamClassification(
                    StreamVerdict.PREVIEW, 0, "隐含码率 ${impliedKbps}kbps 过低",
                )
                impliedKbps < 64 -> StreamClassification(
                    StreamVerdict.SUSPECT, 0, "隐含码率 ${impliedKbps}kbps 偏低",
                )
                else -> StreamClassification(StreamVerdict.FULL, 0, "大小合理")
            }
        }
        if (probe == null && bytes <= 0) {
            // 探测网络失败且无声明大小：无法证伪，暂存待比对。
            return StreamClassification(StreamVerdict.UNKNOWN, 0, "探测失败")
        }
        if (estMs in 1..80_000 && trackDurationMs <= 90_000) {
            // 时长未知/短歌且文件估算 ≤80s：可能是试听也可能
            // 本来就是短歌，先暂存，别的通道有更长的整曲优先。
            return StreamClassification(
                StreamVerdict.SUSPECT, estMs, "估算时长 ${estMs / 1000}s 偏短",
            )
        }
        if (bytes <= 0) {
            // 拿不到总大小（chunked 流式）：无法验证，暂存。
            return StreamClassification(StreamVerdict.SUSPECT, 0, "无总大小可验证")
        }
        return StreamClassification(StreamVerdict.FULL, estMs, "大小合理")
    }

    /**
     * 暂存择优（纯逻辑）：整曲 > 可疑 > 未验证 > 探测被拒，
     * 同级罚分低（请求档内）优先、估算时长长优先。时长后
     * 补齐时复核：当初判可疑、现在能确认试听的降入试听池。
     * 主池全空时最后一搏用试听池最佳（估算最长）——宁可播
     * 试听并如实提示（播放侧还会再换一次完整版），不能
     * 全部候选被判试听就整首播不了。返回 (候选, 是否试听)。
     */
    fun pickBest(
        stash: List<Triple<StreamCandidate, StreamClassification, StreamProbe?>>,
        previewStash: List<Triple<StreamCandidate, StreamClassification, StreamProbe?>>,
        trackDurationMs: Long,
        excludeUrls: Set<String>,
    ): Pair<StreamCandidate, Boolean>? {
        val reclassified = if (trackDurationMs > 90_000) {
            stash.map { (candidate, _, probe) ->
                Triple(candidate, classify(trackDurationMs, candidate, probe), probe)
            }
        } else {
            stash
        }
        val usable = reclassified.filter {
            it.second.verdict != StreamVerdict.PREVIEW &&
                it.second.verdict != StreamVerdict.INVALID &&
                it.first.url !in excludeUrls
        }
        val best = usable.minWithOrNull(
            compareBy<Triple<StreamCandidate, StreamClassification, StreamProbe?>> {
                when (it.second.verdict) {
                    StreamVerdict.FULL -> 0
                    StreamVerdict.SUSPECT -> 1
                    StreamVerdict.UNKNOWN -> 2
                    else -> 3
                }
            }.thenBy { it.first.penalty }
                .thenByDescending { it.second.estDurationMs },
        )
        if (best != null) return best.first to false
        val previews = (previewStash + reclassified.filter {
            it.second.verdict == StreamVerdict.PREVIEW
        }).filter { it.first.url !in excludeUrls }
            .distinctBy { it.first.url }
        val bestPreview = previews.maxWithOrNull(
            compareBy<Triple<StreamCandidate, StreamClassification, StreamProbe?>> {
                it.second.estDurationMs
            }.thenBy { it.first.declaredBytes },
        )
        return bestPreview?.let { it.first to true }
    }
}
