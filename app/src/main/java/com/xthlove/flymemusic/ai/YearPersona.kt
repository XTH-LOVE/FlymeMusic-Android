package com.xthlove.flymemusic.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.Stats
import com.xthlove.flymemusic.ui.AppViewModel
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar

/** 人格标签 + 触发证据（每条都由真实统计阈值触发，可核对）。 */
data class PersonaTag(val name: String, val evidence: String)

/** 年度听歌人格的真实统计底座（全部来自本机播放记录）。 */
data class YearPersonaData(
    /** "2026 年" 或 "近一年"（今年数据不足时回退近 365 天并如实标注）。 */
    val periodLabel: String,
    val plays: Int,
    val totalMs: Long,
    val activeDays: Int,
    val distinctSongs: Int,
    val distinctArtists: Int,
    val topArtists: List<Pair<String, Int>>,
    /** (歌名, 歌手, 次数) */
    val topSongs: List<Triple<String, String, Int>>,
    /** 四时段占比：清晨 5-11 / 午后 11-18 / 夜晚 18-23 / 深夜 23-5。 */
    val periodShares: List<Float>,
    val peakMonth: Int,
    val peakMonthPlays: Int,
    val firstDateText: String,
    val tags: List<PersonaTag>,
) {
    val mainTag: PersonaTag get() = tags.first()
    val hoursText: String get() = Stats.hoursText(totalMs)
}

/** data 为空 = 数据不足，insufficientReason 如实说明差多少，不编造人格。 */
data class YearPersonaResult(
    val data: YearPersonaData?,
    val insufficientReason: String = "",
)

/**
 * 年度听歌人格：真实统计 → 规则人格标签（带证据）→ AI 解读
 * （模型不可用时本地模板并明说）→ Canvas 长图报告分享。
 *
 * 数据口径：优先今年播放记录；今年不足门槛但近 365 天足够时
 * 用近一年并在标题/图上如实标注；两者都不足直接提示还差多少。
 * 时长按曲目时长估算（与统计页一致），图上注明。
 */
object YearPersona {

    const val MIN_PLAYS = 20
    const val MIN_ACTIVE_DAYS = 3
    val PERIOD_LABELS = listOf("清晨", "午后", "夜晚", "深夜")

    fun compute(events: List<PlayEvent>): YearPersonaResult {
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val yearEvents = Stats.yearEvents(events)
        val yearDays = Stats.activeDays(yearEvents)
        if (yearEvents.size >= MIN_PLAYS && yearDays >= MIN_ACTIVE_DAYS) {
            return YearPersonaResult(build("$year 年", yearEvents))
        }
        val cutoff = System.currentTimeMillis() - 365L * 86_400_000L
        val recent = events.filter { it.at >= cutoff }
        val recentDays = Stats.activeDays(recent)
        if (recent.size >= MIN_PLAYS && recentDays >= MIN_ACTIVE_DAYS) {
            return YearPersonaResult(build("近一年", recent))
        }
        val plays = maxOf(yearEvents.size, recent.size)
        val days = maxOf(yearDays, recentDays)
        return YearPersonaResult(
            null,
            "数据还不够生成听歌人格：目前记录了 $plays 次播放、活跃 $days 天，" +
                "至少需要 $MIN_PLAYS 次播放且活跃 $MIN_ACTIVE_DAYS 天。" +
                "多听几天再来，不会用假数据凑报告。",
        )
    }

    private fun build(label: String, events: List<PlayEvent>): YearPersonaData {
        val plays = events.size
        val topArtists = Stats.topArtists(events, 5)
        val topSongs = Stats.topSongs(events, 5)
            .map { Triple(it.first.name, it.first.artist, it.second) }
        val periodCounts = IntArray(4)
        val monthCounts = IntArray(12)
        var weekendPlays = 0
        val cal = Calendar.getInstance()
        events.forEach { e ->
            cal.timeInMillis = e.at
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            periodCounts[when (hour) {
                in 5..10 -> 0
                in 11..17 -> 1
                in 18..22 -> 2
                else -> 3
            }]++
            monthCounts[cal.get(Calendar.MONTH)]++
            val dow = cal.get(Calendar.DAY_OF_WEEK)
            if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) weekendPlays++
        }
        val shares = periodCounts.map { it.toFloat() / plays }
        val peakMonthIdx = monthCounts.indices.maxByOrNull { monthCounts[it] } ?: 0
        val distinctSongs = events.map { it.trackKey }.distinct().size
        val distinctArtists = events.map { it.artist }.distinct().size
        val freshRatio = distinctSongs.toFloat() / plays
        val topArtistShare = (topArtists.firstOrNull()?.second ?: 0).toFloat() / plays
        val topSong = topSongs.firstOrNull()
        val topSongShare = (topSong?.third ?: 0).toFloat() / plays
        val weekendShare = weekendPlays.toFloat() / plays
        val peakShare = monthCounts[peakMonthIdx].toFloat() / plays

        fun pct(f: Float) = "${(f * 100).toInt()}%"
        // 标签按辨识度排序，全部阈值触发并附证据；一个都没触发给均衡型
        val tags = mutableListOf<PersonaTag>()
        if (shares[3] >= 0.30f) {
            tags += PersonaTag("夜猫子型", "深夜（23-5 点）播放占 ${pct(shares[3])}")
        }
        if (topSong != null && topSong.third >= 8 && topSongShare >= 0.12f) {
            tags += PersonaTag(
                "单曲循环型",
                "《${topSong.first}》回放 ${topSong.third} 次，占 ${pct(topSongShare)}",
            )
        }
        if (shares[0] >= 0.40f) {
            tags += PersonaTag("清晨启动型", "清晨（5-11 点）播放占 ${pct(shares[0])}")
        }
        if (topArtistShare >= 0.30f && topArtists.isNotEmpty()) {
            tags += PersonaTag(
                "专一型",
                "${topArtists[0].first} 占全部播放 ${pct(topArtistShare)}",
            )
        }
        if (plays >= 30 && freshRatio >= 0.75f) {
            tags += PersonaTag(
                "探索家型",
                "$plays 次播放听了 $distinctSongs 首不同的歌",
            )
        }
        if (plays >= 30 && freshRatio <= 0.35f) {
            tags += PersonaTag(
                "回放型",
                "$plays 次播放只听了 $distinctSongs 首歌，喜欢的反复听透",
            )
        }
        if (distinctArtists >= 30 && topArtistShare < 0.15f) {
            tags += PersonaTag("博爱型", "听过 $distinctArtists 位歌手，不偏科")
        }
        if (weekendShare >= 0.45f) {
            tags += PersonaTag("周末限定型", "周末播放占 ${pct(weekendShare)}")
        }
        if (peakShare >= 0.35f) {
            tags += PersonaTag(
                "月度沉浸型",
                "${peakMonthIdx + 1} 月播放 ${monthCounts[peakMonthIdx]} 次，占 ${pct(peakShare)}",
            )
        }
        if (shares.max() < 0.35f) {
            tags += PersonaTag(
                "全天候型",
                "四个时段分布均匀，最高时段也只占 ${pct(shares.max())}",
            )
        }
        if (tags.isEmpty()) {
            val dominant = shares.indices.maxByOrNull { shares[it] } ?: 0
            tags += PersonaTag(
                "均衡聆听型",
                "最常在${PERIOD_LABELS[dominant]}听歌，占 ${pct(shares[dominant])}",
            )
        }

        val first = events.minByOrNull { it.at }
        val firstText = if (first == null) "" else {
            cal.timeInMillis = first.at
            "${cal.get(Calendar.YEAR)}年${cal.get(Calendar.MONTH) + 1}月" +
                "${cal.get(Calendar.DAY_OF_MONTH)}日"
        }
        return YearPersonaData(
            periodLabel = label,
            plays = plays,
            totalMs = events.sumOf { it.durationMs },
            activeDays = Stats.activeDays(events),
            distinctSongs = distinctSongs,
            distinctArtists = distinctArtists,
            topArtists = topArtists,
            topSongs = topSongs,
            periodShares = shares,
            peakMonth = peakMonthIdx + 1,
            peakMonthPlays = monthCounts[peakMonthIdx],
            firstDateText = firstText,
            tags = tags.take(4),
        )
    }

    /** 给模型/本地模板共用的真实指标摘要（只含已算出的数字）。 */
    fun summaryText(d: YearPersonaData): String = buildString {
        append("${d.periodLabel}共播放 ${d.plays} 次，累计聆听约 ${d.hoursText} 小时，")
        append("活跃 ${d.activeDays} 天，听过 ${d.distinctSongs} 首歌、${d.distinctArtists} 位歌手。")
        append("人格标签：${d.tags.joinToString("、") { "${it.name}（${it.evidence}）" }}。")
        append(
            "时段分布：" + d.periodShares.mapIndexed { i, s ->
                "${PERIOD_LABELS[i]} ${(s * 100).toInt()}%"
            }.joinToString("、") + "。",
        )
        if (d.topArtists.isNotEmpty()) {
            append("常听歌手：" + d.topArtists.joinToString("、") {
                "${it.first} ${it.second} 次"
            } + "。")
        }
        if (d.topSongs.isNotEmpty()) {
            append("最常回放：" + d.topSongs.joinToString("、") {
                "《${it.first}》${it.third} 次"
            } + "。")
        }
        append("最投入的月份是 ${d.peakMonth} 月（${d.peakMonthPlays} 次）。")
        if (d.firstDateText.isNotBlank()) append("记录从 ${d.firstDateText} 开始。")
    }

    /**
     * 人格解读：模型优先（只依据真实指标），失败本地模板。
     * 返回 (解读, 是否 AI 生成, 失败原因)。
     */
    suspend fun interpret(
        vm: AppViewModel, d: YearPersonaData,
    ): Triple<String, Boolean, String> {
        val result = vm.ai.oneShotText(
            system = "你是 Flyme Music 的听歌人格分析师。只依据给出的真实统计写作，" +
                "绝不编造没出现的歌曲、歌手、曲风或数字。用中文写 120 到 180 字解读，" +
                "先点明主标签「${d.mainTag.name}」，再结合时段、回放与歌手偏好展开，" +
                "语气克制高级像年度回顾文案。不要列表、不要 Markdown。",
            user = "我的真实听歌统计：\n${summaryText(d)}",
            maxTokens = 500,
            timeoutMs = 30_000,
        )
        val text = result.text?.trim()
        return if (!text.isNullOrBlank()) {
            Triple(text, true, "")
        } else {
            Triple(localInterpretation(d), false, result.error)
        }
    }

    /** 本地模板解读：每句都由真实指标拼成。 */
    fun localInterpretation(d: YearPersonaData): String {
        val dominant = d.periodShares.indices
            .maxByOrNull { d.periodShares[it] } ?: 0
        return buildString {
            append("你是「${d.mainTag.name}」听众——${d.mainTag.evidence}。")
            append(
                "${d.periodLabel}你一共听了 ${d.plays} 次、约 ${d.hoursText} 小时，" +
                    "在 ${d.activeDays} 天里打开过音乐，听过 ${d.distinctSongs} 首歌、" +
                    "${d.distinctArtists} 位歌手。",
            )
            append(
                "最常听歌的时段是${PERIOD_LABELS[dominant]}" +
                    "（占 ${(d.periodShares[dominant] * 100).toInt()}%），" +
                    "最投入的是 ${d.peakMonth} 月，单月播放 ${d.peakMonthPlays} 次。",
            )
            d.topArtists.firstOrNull()?.let {
                append("陪你最久的歌手是 ${it.first}，一共 ${it.second} 次。")
            }
            d.topSongs.firstOrNull()?.takeIf { it.third >= 3 }?.let {
                append("《${it.first}》被你回放了 ${it.third} 次，是这一年的心头好。")
            }
        }
    }

    // ---------------- Canvas 长图报告 ----------------

    /**
     * 渲染报告长图（1080 宽，高度按内容）并存到 cacheDir/share，
     * 返回文件供 FileProvider 分享。亮色空气底 + 墨色 + 翡翠绿，
     * 与 App 设计 token 一致。
     */
    fun renderReport(context: Context, d: YearPersonaData, interpretation: String): File {
        val width = 1080
        val pad = 72f
        val contentW = width - pad * 2

        val ink = Color.rgb(0x11, 0x11, 0x14)
        val ink2 = Color.rgb(0x63, 0x63, 0x6A)
        val ink3 = Color.rgb(0x6E, 0x6E, 0x76)
        val emerald = Color.rgb(0x0C, 0x7A, 0x52)
        val cardBg = Color.WHITE

        fun textPaint(size: Float, color: Int, bold: Boolean = false) = TextPaint().apply {
            textSize = size
            this.color = color
            isAntiAlias = true
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        fun wrapLayout(text: String, paint: TextPaint, w: Int, spacing: Float = 1.35f) =
            StaticLayout.Builder.obtain(text, 0, text.length, paint, w)
                .setLineSpacing(0f, spacing)
                .build()

        val interpPaint = textPaint(38f, ink)
        val interpLayout = wrapLayout(
            interpretation, interpPaint, (contentW - 96).toInt(),
        )
        // 高度预算：头 360 + 主标签 260 + 标签行 90 + 数据卡 420 +
        // 歌手榜 5*76+90 + 歌曲榜 5*76+90 + 时段 190 + 解读 + 页脚 160
        val height = (360 + 260 + 100 + 430 + 480 + 480 + 200 +
            interpLayout.height + 150 + 180).toInt()

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bgPaint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, 0f, height.toFloat(),
                Color.rgb(0xF3, 0xF4, 0xF6), Color.rgb(0xE6, 0xEF, 0xEA),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val cardPaint = Paint().apply { color = cardBg; isAntiAlias = true }
        fun card(top: Float, h: Float) {
            canvas.drawRoundRect(
                RectF(pad, top, width - pad, top + h), 40f, 40f, cardPaint,
            )
        }
        fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            canvas.drawText(text, x, y, paint)
        }
        /** 超宽省略（按画笔实测截断加 …）。 */
        fun ellipsize(text: String, paint: Paint, maxW: Float): String {
            if (paint.measureText(text) <= maxW) return text
            var t = text
            while (t.isNotEmpty() && paint.measureText("$t…") > maxW) {
                t = t.dropLast(1)
            }
            return "$t…"
        }

        var y = 120f
        drawText("Flyme Music", pad, y, textPaint(34f, emerald, bold = true))
        y += 84f
        drawText("${d.periodLabel}听歌人格", pad, y, textPaint(72f, ink, bold = true))
        y += 58f
        val cal = Calendar.getInstance()
        drawText(
            "生成于 ${cal.get(Calendar.YEAR)}年${cal.get(Calendar.MONTH) + 1}月" +
                "${cal.get(Calendar.DAY_OF_MONTH)}日 · 数据来自本机播放记录",
            pad, y, textPaint(30f, ink2),
        )

        // 主标签
        y += 150f
        drawText(d.mainTag.name, pad, y, textPaint(104f, ink, bold = true))
        y += 62f
        drawText(
            ellipsize(d.mainTag.evidence, textPaint(34f, ink2), contentW),
            pad, y, textPaint(34f, ink2),
        )
        // 其余标签 chips
        y += 44f
        var chipX = pad
        val chipPaint = Paint().apply {
            color = Color.rgb(0xEC, 0xEC, 0xF0); isAntiAlias = true
        }
        val chipText = textPaint(32f, ink)
        d.tags.drop(1).forEach { tag ->
            val w = chipText.measureText(tag.name) + 56f
            if (chipX + w > width - pad) return@forEach
            canvas.drawRoundRect(
                RectF(chipX, y, chipX + w, y + 64f), 32f, 32f, chipPaint,
            )
            drawText(tag.name, chipX + 28f, y + 43f, chipText)
            chipX += w + 20f
        }
        y += 110f

        // 数据卡 2 列 x 3 行
        card(y, 400f)
        val stats = listOf(
            d.hoursText to "累计聆听（小时）",
            "${d.plays}" to "播放次数",
            "${d.activeDays}" to "活跃天数",
            "${d.distinctSongs}" to "听过的歌",
            "${d.distinctArtists}" to "听过的歌手",
            "${d.peakMonth} 月" to "最投入的月份",
        )
        stats.forEachIndexed { i, (value, label) ->
            val col = i % 2
            val row = i / 2
            val x = pad + 48f + col * (contentW / 2)
            val top = y + 44f + row * 124f
            drawText(value, x, top + 52f, textPaint(56f, ink, bold = true))
            drawText(label, x, top + 96f, textPaint(28f, ink3))
        }
        y += 440f

        // 常听歌手（条形）
        card(y, 470f)
        drawText("常听歌手", pad + 48f, y + 72f, textPaint(38f, ink, bold = true))
        val maxArtist = (d.topArtists.firstOrNull()?.second ?: 1).coerceAtLeast(1)
        d.topArtists.forEachIndexed { i, (name, count) ->
            val top = y + 118f + i * 68f
            val namePaint = textPaint(34f, ink)
            drawText(
                ellipsize(name, namePaint, 360f), pad + 48f, top + 34f, namePaint,
            )
            val barX = pad + 440f
            val barW = (contentW - 440f - 150f) * count / maxArtist
            val barPaint = Paint().apply {
                color = if (i == 0) emerald else Color.rgb(0xC9, 0xC9, 0xD1)
                isAntiAlias = true
            }
            canvas.drawRoundRect(
                RectF(barX, top + 6f, barX + barW.coerceAtLeast(18f), top + 34f),
                14f, 14f, barPaint,
            )
            drawText(
                "$count 次", width - pad - 130f, top + 34f, textPaint(30f, ink2),
            )
        }
        y += 510f

        // 最常回放
        card(y, 470f)
        drawText("最常回放", pad + 48f, y + 72f, textPaint(38f, ink, bold = true))
        d.topSongs.forEachIndexed { i, (name, artist, count) ->
            val top = y + 118f + i * 68f
            drawText(
                "${i + 1}", pad + 48f, top + 34f,
                textPaint(34f, if (i == 0) emerald else ink3, bold = true),
            )
            val titlePaint = textPaint(34f, ink)
            drawText(
                ellipsize("《$name》$artist", titlePaint, contentW - 320f),
                pad + 110f, top + 34f, titlePaint,
            )
            drawText(
                "$count 次", width - pad - 130f, top + 34f, textPaint(30f, ink2),
            )
        }
        y += 510f

        // 时段分布
        card(y, 210f)
        drawText("听歌时段", pad + 48f, y + 72f, textPaint(38f, ink, bold = true))
        val segColors = listOf(
            Color.rgb(0xF2, 0xB8, 0x05), Color.rgb(0x2F, 0xBF, 0x8F),
            Color.rgb(0x5B, 0x8D, 0xEF), Color.rgb(0x3B, 0x3B, 0x6D),
        )
        var segX = pad + 48f
        val segTotalW = contentW - 96f
        d.periodShares.forEachIndexed { i, share ->
            if (share <= 0f) return@forEachIndexed
            val w = segTotalW * share
            val p = Paint().apply { color = segColors[i]; isAntiAlias = true }
            canvas.drawRoundRect(
                RectF(segX, y + 104f, segX + w.coerceAtLeast(10f), y + 140f),
                10f, 10f, p,
            )
            segX += w
        }
        val legend = d.periodShares.mapIndexed { i, s ->
            "${PERIOD_LABELS[i]} ${(s * 100).toInt()}%"
        }.joinToString("   ")
        drawText(legend, pad + 48f, y + 188f, textPaint(30f, ink2))
        y += 250f

        // 解读
        val interpCardH = interpLayout.height + 150f
        card(y, interpCardH)
        drawText("人格解读", pad + 48f, y + 72f, textPaint(38f, ink, bold = true))
        canvas.save()
        canvas.translate(pad + 48f, y + 104f)
        interpLayout.draw(canvas)
        canvas.restore()
        y += interpCardH + 56f

        drawText(
            "时长按曲目时长估算 · Flyme Music 本地生成，未上传任何数据",
            pad, y + 40f, textPaint(28f, ink3),
        )

        // 与分享卡片共用 FileProvider 的 cache/share/ 路径
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val file = File(dir, "flyme-persona-${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        return file
    }
}
