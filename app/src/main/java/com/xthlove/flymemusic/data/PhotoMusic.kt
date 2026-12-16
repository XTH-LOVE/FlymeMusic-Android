package com.xthlove.flymemusic.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import com.xthlove.flymemusic.ui.AppViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 26 照片配乐引擎：选图 → 本地像素分析（色调/明暗/冷暖/对比）
 * → 氛围判定（本地规则，或把色调描述交给当前 AI 模型生成氛围词）
 * → 用氛围词去真实音源搜索配歌 → 生成分享图（照片+封面+歌名排版）。
 *
 * 诚实边界：
 * - 本地分析只看颜色统计，不识别画面内容（不知道是海边还是人像），
 *   氛围词来自色调规则，UI 明示「按色调推荐」；
 * - AI 路径把色调描述文本发给用户配置的模型（oneShotText），
 *   不是把照片发给视觉模型；模型不可用自动回落本地规则并明示；
 * - 歌曲全部来自 AiEngine.searchMulti 的真实音源搜索结果，
 *   模型只能给搜索词，编不出歌。
 */

/** 一张照片的色调分析结果（本地像素统计）。 */
data class PhotoTone(
    /** 平均亮度 0..1。 */
    val brightness: Float,
    /** 平均饱和度 0..1。 */
    val saturation: Float,
    /** 暖色像素占比 0..1（红/橙/黄且有饱和度）。 */
    val warmRatio: Float,
    /** 冷色像素占比 0..1（绿/青/蓝/紫且有饱和度）。 */
    val coolRatio: Float,
    /** 绿色系占比（草木/森林感）。 */
    val greenRatio: Float,
    /** 蓝色系占比（天空/海水感）。 */
    val blueRatio: Float,
    /** 亮度标准差 0..1（画面对比/层次）。 */
    val contrast: Float,
    /** 主色（饱和度加权色相直方图峰值色），ARGB。 */
    val dominantColor: Int,
    /** 深色版主色（分享图底色），ARGB。 */
    val deepColor: Int,
) {
    /** 给 AI 模型/日志的色调描述（纯文本，不含照片本身）。 */
    fun describe(): String {
        fun pct(v: Float) = "${(v * 100).toInt()}%"
        val brightWord = when {
            brightness > 0.72f -> "画面很明亮"
            brightness > 0.52f -> "画面偏明亮"
            brightness > 0.34f -> "画面明暗适中"
            brightness > 0.18f -> "画面偏暗"
            else -> "画面很暗（夜晚感）"
        }
        val satWord = when {
            saturation > 0.5f -> "色彩浓烈鲜艳"
            saturation > 0.32f -> "色彩饱满"
            saturation > 0.18f -> "色彩柔和"
            else -> "色彩很淡、接近黑白/低饱和"
        }
        val tempWord = when {
            warmRatio > coolRatio + 0.18f -> "整体偏暖（红橙黄多）"
            coolRatio > warmRatio + 0.18f -> "整体偏冷（蓝绿多）"
            else -> "冷暖均衡"
        }
        val extra = buildList {
            if (greenRatio > 0.28f) add("绿色很多（像草木/森林）")
            if (blueRatio > 0.28f) add("蓝色很多（像天空/海水）")
            if (contrast > 0.26f) add("明暗对比强")
            if (contrast < 0.10f) add("画面很柔和、对比低")
        }.joinToString("，")
        return "$brightWord，$satWord，$tempWord" +
            "（暖色${pct(warmRatio)}/冷色${pct(coolRatio)}）" +
            if (extra.isNotBlank()) "，$extra" else ""
    }
}

/** 氛围判定结果：氛围词 + 搜索词 + 来源（ai/local，明示给用户）。 */
data class PhotoMood(
    val label: String,
    val queries: List<String>,
    val fromAi: Boolean,
    val aiModelName: String = "",
)

object PhotoMusic {

    /**
     * 从 Uri 解码照片（长边压到 [maxSide]，防大图 OOM）并分析色调。
     * 返回 (bitmap, tone)；读不出返回 null。bitmap 归调用方持有，
     * 分享图/视频都复用它（1080 长边足够出图）。
     */
    suspend fun loadAndAnalyze(
        context: Context,
        uri: Uri,
        maxSide: Int = 1440,
    ): Pair<Bitmap, PhotoTone>? = withContext(Dispatchers.IO) {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            } ?: return@withContext null
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@withContext null
            bmp to analyze(bmp)
        } catch (_: Exception) {
            null
        }
    }

    /** 像素统计：64x64 网格采样，HSV 口径。 */
    fun analyze(bitmap: Bitmap): PhotoTone {
        val grid = 64
        val small = Bitmap.createScaledBitmap(bitmap, grid, grid, true)
        val pixels = IntArray(grid * grid)
        small.getPixels(pixels, 0, grid, 0, 0, grid, grid)
        if (small !== bitmap) small.recycle()

        var sumV = 0f; var sumS = 0f; var sumV2 = 0f
        var warm = 0; var cool = 0; var green = 0; var blue = 0
        var colored = 0
        // 色相直方图 24 桶，饱和度*亮度加权，找主色
        val hueWeight = FloatArray(24)
        val hsv = FloatArray(3)
        for (p in pixels) {
            Color.colorToHSV(p, hsv)
            val (h, s, v) = Triple(hsv[0], hsv[1], hsv[2])
            sumV += v; sumS += s; sumV2 += v * v
            if (s > 0.22f && v > 0.12f) {
                colored++
                when {
                    h < 70f || h >= 330f -> warm++
                    else -> cool++
                }
                if (h in 70f..165f) green++
                if (h in 185f..265f) blue++
                hueWeight[(h / 15f).toInt().coerceIn(0, 23)] += s * (0.35f + v)
            }
        }
        val n = pixels.size.toFloat()
        val brightness = sumV / n
        val variance = max(0f, sumV2 / n - brightness * brightness)
        val peakBucket = hueWeight.indices.maxByOrNull { hueWeight[it] } ?: 0
        val peakHue = peakBucket * 15f + 7.5f
        val hasColor = colored > pixels.size / 12
        val dominant = if (hasColor) {
            Color.HSVToColor(floatArrayOf(peakHue, 0.55f, 0.72f))
        } else {
            val g = (brightness.coerceIn(0.25f, 0.8f) * 255).toInt()
            Color.rgb(g, g, g)
        }
        val deep = if (hasColor) {
            Color.HSVToColor(floatArrayOf(peakHue, 0.62f, 0.20f))
        } else Color.rgb(24, 24, 28)
        return PhotoTone(
            brightness = brightness,
            saturation = sumS / n,
            warmRatio = warm / n,
            coolRatio = cool / n,
            greenRatio = green / n,
            blueRatio = blue / n,
            contrast = sqrt(variance).coerceIn(0f, 1f),
            dominantColor = dominant,
            deepColor = deep,
        )
    }

    /** 本地规则氛围判定：色调 → 氛围词 + 真实搜索词。 */
    fun localMood(tone: PhotoTone): PhotoMood {
        val (label, queries) = when {
            tone.brightness < 0.20f ->
                "夜色氛围" to listOf("夜晚 氛围感", "深夜 独处", "lofi 夜晚")
            tone.blueRatio > 0.30f && tone.brightness > 0.45f ->
                "晴空海边" to listOf("夏日 海边", "清新 旅行", "晴天 心情")
            tone.greenRatio > 0.30f ->
                "林间清新" to listOf("森林 清新", "治愈 钢琴", "春日 微风")
            tone.warmRatio > 0.38f && tone.brightness in 0.30f..0.62f ->
                "落日晚霞" to listOf("落日 晚霞", "黄昏 温柔", "日落 浪漫")
            tone.saturation > 0.48f && tone.brightness > 0.5f ->
                "热烈明快" to listOf("夏日 热烈", "快乐 流行", "派对 动感")
            tone.saturation < 0.16f ->
                "素净留白" to listOf("极简 钢琴", "安静 纯音乐", "素净 治愈")
            tone.coolRatio > tone.warmRatio + 0.15f ->
                "清冷疏离" to listOf("清冷 氛围", "冬日 安静", "疏离 独立音乐")
            tone.warmRatio > tone.coolRatio + 0.15f ->
                "温暖治愈" to listOf("温暖 治愈", "午后 阳光", "温柔 民谣")
            tone.contrast > 0.28f ->
                "光影故事" to listOf("电影感 配乐", "故事感 民谣", "光影 氛围")
            else ->
                "日常温柔" to listOf("治愈 日常", "温柔 流行", "午后 轻音乐")
        }
        return PhotoMood(label, queries, fromAi = false)
    }

    /**
     * AI 氛围判定：把色调描述发给当前模型，要氛围词 + 搜索词 JSON。
     * 失败/无模型/解析不出都回落 [localMood]（fromAi=false），
     * 调用方按 fromAi 明示来源，绝不假装 AI 回答。
     */
    suspend fun moodWithAi(vm: AppViewModel, tone: PhotoTone): PhotoMood {
        val fallback = localMood(tone)
        val shot = try {
            vm.ai.oneShotText(
                system = "你是音乐氛围策划。根据照片的色调描述（不是照片本身）" +
                    "判断画面氛围，给出适合配乐的中文搜索词。" +
                    "只输出 JSON，不要解释：{\"label\":\"四字氛围词\"," +
                    "\"queries\":[\"搜索词1\",\"搜索词2\",\"搜索词3\"]}。" +
                    "搜索词要能在音乐平台搜到真实歌曲，如「落日 晚霞」「治愈 钢琴」。",
                user = "照片色调：${tone.describe()}。本地规则初步判定「${fallback.label}」，" +
                    "可以推翻。给出氛围词和 3 个配乐搜索词。",
                maxTokens = 200,
                timeoutMs = 20_000,
            )
        } catch (_: Exception) {
            return fallback
        }
        val text = shot.text ?: return fallback
        return try {
            val jsonText = text.substring(
                text.indexOf('{').coerceAtLeast(0),
                text.lastIndexOf('}').coerceAtLeast(0) + 1,
            )
            val obj = JSONObject(jsonText)
            val label = obj.optString("label").trim().take(12)
            val arr = obj.optJSONArray("queries")
            val queries = buildList {
                if (arr != null) for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotBlank() }
                        ?.let { add(it.take(20)) }
                }
            }.distinct().take(3)
            if (label.isBlank() || queries.isEmpty()) fallback
            else PhotoMood(label, queries, fromAi = true, aiModelName = shot.modelName)
        } catch (_: Exception) {
            fallback
        }
    }

    /**
     * 按氛围搜索词去真实音源配歌：多词并行 searchMulti，
     * 按歌名+歌手去重、交错排列（每个词轮流出歌），补封面。
     */
    suspend fun matchTracks(
        vm: AppViewModel,
        mood: PhotoMood,
        limit: Int = 12,
    ): List<Track> {
        val pools = coroutineScope {
            mood.queries.map { q ->
                async {
                    runCatching { vm.ai.searchMulti(q, 10) }
                        .getOrDefault(emptyList())
                }
            }.awaitAll()
        }
        val seen = mutableSetOf<String>()
        val out = mutableListOf<Track>()
        var round = 0
        while (out.size < limit) {
            var progressed = false
            for (pool in pools) {
                val t = pool.getOrNull(round) ?: continue
                progressed = true
                val key = t.name.lowercase().trim() + "|" +
                    (t.artists.firstOrNull()?.lowercase()?.trim() ?: "")
                if (seen.add(key)) out.add(t)
                if (out.size >= limit) break
            }
            if (!progressed) break
            round++
        }
        return runCatching { vm.gd.fillCovers(out) }.getOrDefault(out)
    }

    /**
     * 生成分享图（1080x1350，4:5）：上部照片满幅，下部深色带
     * （取照片深色版主色）+ 歌曲封面圆角图 + 歌名/歌手/氛围词。
     * [cover] 为空时画主色占位块+歌名首字，不编造封面。
     */
    fun renderShareImage(
        photo: Bitmap,
        tone: PhotoTone,
        mood: PhotoMood,
        track: Track,
        cover: Bitmap?,
    ): Bitmap {
        val w = 1080; val h = 1350
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // 照片区：上 1020px 满幅裁切（center-crop）
        val photoH = 1020
        canvas.drawBitmap(photo, centerCropSrc(photo, w, photoH),
            Rect(0, 0, w, photoH), paint)
        // 照片底部渐隐到深色带，避免硬切
        paint.shader = LinearGradient(
            0f, photoH - 260f, 0f, photoH.toFloat(),
            Color.TRANSPARENT, tone.deepColor, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, photoH - 260f, w.toFloat(), photoH.toFloat(), paint)
        paint.shader = null
        // 下部深色带
        paint.color = tone.deepColor
        canvas.drawRect(0f, photoH.toFloat(), w.toFloat(), h.toFloat(), paint)

        // 封面（左下，圆角 28），压住照片与色带交界
        val coverSize = 210
        val coverLeft = 64f
        val coverTop = photoH - coverSize * 0.55f
        val coverRect = RectF(
            coverLeft, coverTop, coverLeft + coverSize, coverTop + coverSize,
        )
        canvas.save()
        val clip = android.graphics.Path().apply {
            addRoundRect(coverRect, 28f, 28f, android.graphics.Path.Direction.CW)
        }
        canvas.clipPath(clip)
        if (cover != null) {
            canvas.drawBitmap(
                cover, centerCropSrc(cover, coverSize, coverSize), coverRect, paint,
            )
        } else {
            paint.color = tone.dominantColor
            canvas.drawRect(coverRect, paint)
            paint.color = Color.WHITE
            paint.textSize = 96f
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
            canvas.drawText(
                track.name.take(1).ifBlank { "♪" },
                coverRect.centerX(), coverRect.centerY() + 34f, paint,
            )
        }
        canvas.restore()
        paint.textAlign = Paint.Align.LEFT

        // 文字区（封面右侧）
        val textX = coverLeft + coverSize + 40f
        val textMaxW = w - textX - 56f
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        paint.color = Color.WHITE
        paint.textSize = 54f
        canvas.drawText(ellipsize(paint, track.name, textMaxW), textX, photoH + 96f, paint)
        paint.typeface = android.graphics.Typeface.DEFAULT
        paint.textSize = 38f
        paint.color = Color.argb(210, 255, 255, 255)
        canvas.drawText(
            ellipsize(paint, track.artistText, textMaxW), textX, photoH + 152f, paint,
        )
        paint.textSize = 34f
        paint.color = Color.argb(170, 255, 255, 255)
        canvas.drawText(
            ellipsize(paint, "「${mood.label}」· 为这张照片配的歌", textMaxW),
            textX, photoH + 210f, paint,
        )

        // 右上角小标记
        paint.textSize = 30f
        paint.color = Color.argb(200, 255, 255, 255)
        paint.textAlign = Paint.Align.RIGHT
        paint.setShadowLayer(8f, 0f, 2f, Color.argb(140, 0, 0, 0))
        canvas.drawText("Flyme Music · 照片配乐", w - 48f, 72f, paint)
        paint.clearShadowLayer()
        return out
    }

    private fun centerCropSrc(bmp: Bitmap, dstW: Int, dstH: Int): Rect {
        val srcRatio = bmp.width.toFloat() / bmp.height
        val dstRatio = dstW.toFloat() / dstH
        return if (srcRatio > dstRatio) {
            val cropW = (bmp.height * dstRatio).toInt()
            val left = (bmp.width - cropW) / 2
            Rect(left, 0, left + cropW, bmp.height)
        } else {
            val cropH = (bmp.width / dstRatio).toInt()
            val top = (bmp.height - cropH) / 2
            Rect(0, top, bmp.width, top + cropH)
        }
    }

    private fun ellipsize(paint: Paint, text: String, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.take(end) + "…") > maxWidth) end--
        return text.take(end) + "…"
    }

    /** 两色距离（UI 选文字色等小工具，暂供页面判断深浅）。 */
    fun luminance(color: Int): Float {
        val r = Color.red(color) / 255f
        val g = Color.green(color) / 255f
        val b = Color.blue(color) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    @Suppress("unused")
    private fun hueDistance(a: Float, b: Float): Float {
        val d = abs(a - b) % 360f
        return min(d, 360f - d)
    }
}
