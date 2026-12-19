package com.xthlove.flymemusic.ui

import android.content.Context
import android.os.Build
import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 主题引擎（批次 1）：OKLCH 色彩推导 + 中性色阶 + 对比度守卫。
 *
 * 配色数值、推导规则与中性色阶移植自 dsh-Go（ccch1mneyyy/dsh-Go）
 * 的 accent / oklch / palette / surfaces / theme_pack 设计，
 * 该项目以 MIT 许可证授权：
 *
 * SPDX-FileCopyrightText: 2026 CikeSeven
 * SPDX-License-Identifier: MIT
 *
 * 移植范围仅限配色数值与推导算法；不使用其品牌、吉祥物、Logo
 * 与原文案。OKLab 矩阵出自 Björn Ottosson (2020)，公有领域。
 * 关于页「开源许可」同步保留 dsh-Go MIT 条目。
 *
 * ## 比例纪律（照搬 dsh-Go palette 的配比口径）
 * 70% 中性面（底色 + 玻璃/卡面）、25% 文字与细线、≤5% 强调色。
 * 强调色只出现在主按钮、选中态、正在播放、链接与进度上；
 * 大面积面色一律走中性色阶，强调色铺多了就不「静」了。
 * 本引擎生成的 [FlymeColors] 遵守此纪律：air/surface/inset/glass
 * 全是中性阶，emerald/selected 只承担点缀与选中填充。
 *
 * ## 明暗与配色分离
 * 明暗模式（Store.darkMode：system/light/dark/solar）与配色
 * （Store.themeStyle 选中的预设/主题包/自定义/壁纸）是两个独立
 * 选择：每套配色都同时提供浅、深两套 [FlymeColors]，明暗只决定
 * 用哪一套，换配色不改明暗、换明暗不改配色。
 */

// ---------------- OKLCH（移植 oklch.dart） ----------------

/**
 * 一个 OKLCH 颜色：明度 [l]（0–1）、彩度 [c]、色相 [h]（度）。
 * 整套配色都在这里推：同一个明度在任何色相上看起来一样亮，
 * 所以「换色相、留明度」就能让各套配色的对比度落在同一档。
 */
data class Oklch(val l: Double, val c: Double, val h: Double) {

    /** 转回 sRGB。超出色域时只降彩度（明度/色相不动），对比度不受影响。 */
    fun toColor(alpha: Float = 1f): Color {
        val ll = l.coerceIn(0.0, 1.0)
        var cc = max(0.0, c)
        var rgb = linear(ll, cc, h)
        if (!inGamut(rgb)) {
            var lo = 0.0
            var hi = cc
            repeat(24) {
                val mid = (lo + hi) / 2
                if (inGamut(linear(ll, mid, h))) lo = mid else hi = mid
            }
            cc = lo
            rgb = linear(ll, cc, h)
        }
        fun channel(v: Double): Float =
            toGamma(v.coerceIn(0.0, 1.0)).toFloat().coerceIn(0f, 1f)
        return Color(
            red = channel(rgb.first), green = channel(rgb.second),
            blue = channel(rgb.third), alpha = alpha,
        )
    }

    companion object {
        fun fromColor(color: Color): Oklch {
            val r = toLinear(color.red.toDouble())
            val g = toLinear(color.green.toDouble())
            val b = toLinear(color.blue.toDouble())
            val lp = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
            val mp = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
            val sp = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
            val l = 0.2104542553 * lp + 0.7936177850 * mp - 0.0040720468 * sp
            val a = 1.9779984951 * lp - 2.4285922050 * mp + 0.4505937099 * sp
            val bb = 0.0259040371 * lp + 0.7827717662 * mp - 0.8086757660 * sp
            val c = sqrt(a * a + bb * bb)
            val h = ((atan2(bb, a) * 180 / Math.PI) % 360 + 360) % 360
            return Oklch(l, c, h)
        }

        private fun linear(l: Double, c: Double, h: Double): Triple<Double, Double, Double> {
            val rad = h * Math.PI / 180
            val a = c * cos(rad)
            val b = c * sin(rad)
            val lp = l + 0.3963377774 * a + 0.2158037573 * b
            val mp = l - 0.1055613458 * a - 0.0638541728 * b
            val sp = l - 0.0894841775 * a - 1.2914855480 * b
            val l3 = lp * lp * lp
            val m3 = mp * mp * mp
            val s3 = sp * sp * sp
            return Triple(
                4.0767416621 * l3 - 3.3077115913 * m3 + 0.2309699292 * s3,
                -1.2684380046 * l3 + 2.6097574011 * m3 - 0.3413193965 * s3,
                -0.0041960863 * l3 - 0.7034186147 * m3 + 1.7076147010 * s3,
            )
        }

        private fun inGamut(rgb: Triple<Double, Double, Double>): Boolean {
            val eps = 1e-4
            fun ok(v: Double) = v >= -eps && v <= 1 + eps
            return ok(rgb.first) && ok(rgb.second) && ok(rgb.third)
        }

        private fun cbrt(v: Double): Double =
            if (v < 0) -(-v).pow(1.0 / 3.0) else v.pow(1.0 / 3.0)

        private fun toLinear(v: Double): Double =
            if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)

        private fun toGamma(v: Double): Double =
            if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1.0 / 2.4) - 0.055
    }
}

/**
 * 把 [color] 换到另一种色调上：明度不变，色相转 [hueShift] 度，
 * 彩度乘 [chromaScale]，透明度保留。中性色跟着配色走就靠它：
 * 雾蓝的整条中性色阶原样转到别的色相上，明度一点不动，
 * 各级文字的对比度也就跟着不动。
 */
fun retint(color: Color, hueShift: Double, chromaScale: Double): Color {
    if (hueShift == 0.0 && chromaScale == 1.0) return color
    val o = Oklch.fromColor(color)
    return Oklch(o.l, o.c * chromaScale, (o.h + hueShift) % 360)
        .toColor(alpha = color.alpha)
}

// ---------------- WCAG 对比度 ----------------

/** WCAG 2.x 相对亮度（sRGB）。 */
fun relativeLuminance(color: Color): Double {
    fun f(v: Float): Double {
        val d = v.toDouble()
        return if (d <= 0.04045) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * f(color.red) + 0.7152 * f(color.green) +
        0.0722 * f(color.blue)
}

/** WCAG 2.x 对比度（1–21）。半透明色按不透明计，调用方先合成。 */
fun contrastRatio(a: Color, b: Color): Double {
    val la = relativeLuminance(a)
    val lb = relativeLuminance(b)
    val hi = max(la, lb)
    val lo = min(la, lb)
    return (hi + 0.05) / (lo + 0.05)
}

/** 把半透明 [fg] 合成到不透明 [bg] 上（对比度校验用）。 */
fun compositeOver(fg: Color, bg: Color): Color {
    val a = fg.alpha
    return Color(
        red = fg.red * a + bg.red * (1 - a),
        green = fg.green * a + bg.green * (1 - a),
        blue = fg.blue * a + bg.blue * (1 - a),
        alpha = 1f,
    )
}

/**
 * 对比度钳制：色相、彩度不动，只沿 OKLCH 明度移动 [color]，
 * 直到它对 [bg] 的对比度 ≥ [minRatio]；已达标原样返回。
 * 方向由底色明暗决定（浅底往暗走、深底往亮走），二分 24 步
 * 停在离原色最近的达标明度上。预设原值保存在预设数据里，
 * 只有映射进 FlymeColors 的文字/强调角色过这道钳制。
 */
fun clampContrast(color: Color, bg: Color, minRatio: Double): Color {
    if (contrastRatio(color, bg) >= minRatio) return color
    val o = Oklch.fromColor(color)
    val darkBg = relativeLuminance(bg) < 0.18
    var pass = if (darkBg) 1.0 else 0.0
    var fail = o.l
    repeat(24) {
        val mid = (pass + fail) / 2
        if (contrastRatio(Oklch(mid, o.c, o.h).toColor(), bg) >= minRatio) {
            pass = mid
        } else {
            fail = mid
        }
    }
    return Oklch(pass, o.c, o.h).toColor(alpha = color.alpha)
}

// ---------------- 中性色阶（移植 palette.dart NeutralTones） ----------------

/**
 * 雾蓝玻璃中性色常量（原值）：浅色晨雾蓝纸面、深色深海石板。
 * 浅深都不用纯白/纯黑做大面积面色；纯白只出现在玻璃高光与
 * 主按钮字上。换配色时整条色阶经 [NeutralTones.of] 转色相，
 * 明度不动，文字对比度不随配色变。
 */
object DshPalette {
    // 浅色：晨雾
    val mistTop = Color(0xFFEBF1FE)
    val mistBottom = Color(0xFFF6F7FC)
    val mist = Color(0xFFF0F4FD)
    val mistLowest = Color(0xFFFBFCFF)
    val mistLow = Color(0xFFF6F9FE)
    val mistContainer = Color(0xFFEEF1F9)
    val mistHigh = Color(0xFFE7EBF4)
    val mistHighest = Color(0xFFDFE4EE)
    val ink = Color(0xFF1E232E)
    val inkMuted = Color(0xFF4F5562)
    val inkFaint = Color(0xFF646974)
    val inkGhost = Color(0xFFA1A5AC)
    val outlineLight = Color(0xFF7E838D)
    val ruleLight = Color(0xFFDCE0E8)
    val shadowInk = Color(0xFF0B152D)

    // 深色：深海石板
    val nightTop = Color(0xFF1D222C)
    val nightBottom = Color(0xFF1B1C23)
    val night = Color(0xFF1C1F28)
    val nightLowest = Color(0xFF14171E)
    val nightLow = Color(0xFF232730)
    val nightContainer = Color(0xFF272C36)
    val nightHigh = Color(0xFF2D323C)
    val nightHighest = Color(0xFF343944)
    val paper = Color(0xFFE6E9F0)
    val paperMuted = Color(0xFFB6BBC5)
    val paperFaint = Color(0xFF9A9EA9)
    val paperGhost = Color(0xFF656971)
    val outlineDark = Color(0xFF737781)
    val ruleDark = Color(0xFF343841)
    val shadowNight = Color(0xFF03060D)

    // 语义辅助色（不随配色转）：板岩蓝灰、暮紫、错误砖玫红
    val slate = Color(0xFF545E6F)
    val slateContainer = Color(0xFFE2E6F0)
    val slateLift = Color(0xFFB3BED2)
    val onSlateLift = Color(0xFF1A2230)
    val dusk = Color(0xFF6B578F)
    val duskContainer = Color(0xFFECE5FB)
    val onDuskContainer = Color(0xFF3B2C54)
    val duskLift = Color(0xFFBEAEDE)
    val onDuskLift = Color(0xFF251C36)
    val duskContainerDark = Color(0xFF3E3451)
    val onDuskContainerDark = Color(0xFFE4DDF3)
    val danger = Color(0xFFA54743)
    val onDanger = Color(0xFFFDF9F8)
    val dangerContainer = Color(0xFFFFE2E0)
    val onDangerContainer = Color(0xFF642724)
    val dangerLift = Color(0xFFE69089)
    val onDangerLift = Color(0xFF331513)
    val dangerContainerDark = Color(0xFF542C29)
    val onDangerContainerDark = Color(0xFFF8D9D7)
    val scrim = Color(0xFF0B111F)
}

/**
 * 一套配色下的全部中性色。[defaults] 就是雾蓝常量；别的配色由
 * [of] 把它整条转到 tintHue、彩度乘 tintChroma，明度一点不动
 * ——文字对比度、玻璃层次在每套配色里都一样（单测逐条验）。
 */
data class NeutralTones(
    val mistTop: Color, val mistBottom: Color, val mist: Color,
    val mistLowest: Color, val mistLow: Color, val mistContainer: Color,
    val mistHigh: Color, val mistHighest: Color,
    val ink: Color, val inkMuted: Color, val inkFaint: Color,
    val inkGhost: Color, val outlineLight: Color, val ruleLight: Color,
    val shadowInk: Color, val slate: Color, val slateContainer: Color,
    val inverseSurface: Color, val onInverseSurface: Color,
    val scrim: Color, val codeWell: Color, val codeWellHeader: Color,
    val codeWellBorder: Color, val lineNumber: Color, val comment: Color,
    val nightTop: Color, val nightBottom: Color, val night: Color,
    val nightLowest: Color, val nightLow: Color,
    val nightContainer: Color, val nightHigh: Color,
    val nightHighest: Color, val paper: Color, val paperMuted: Color,
    val paperFaint: Color, val paperGhost: Color,
    val outlineDark: Color, val ruleDark: Color, val shadowNight: Color,
    val slateLift: Color, val onSlateLift: Color, val smoke: Color,
    val sheetDark: Color, val codeWellDark: Color,
    val codeWellHeaderDark: Color, val codeWellBorderDark: Color,
    val lineNumberDark: Color, val commentDark: Color,
    val terminal: Color, val terminalKey: Color,
) {
    companion object {
        /** 雾蓝中性色所在的色相。 */
        const val BASE_HUE = 266.0

        val defaults = NeutralTones(
            mistTop = DshPalette.mistTop, mistBottom = DshPalette.mistBottom,
            mist = DshPalette.mist, mistLowest = DshPalette.mistLowest,
            mistLow = DshPalette.mistLow,
            mistContainer = DshPalette.mistContainer,
            mistHigh = DshPalette.mistHigh,
            mistHighest = DshPalette.mistHighest,
            ink = DshPalette.ink, inkMuted = DshPalette.inkMuted,
            inkFaint = DshPalette.inkFaint, inkGhost = DshPalette.inkGhost,
            outlineLight = DshPalette.outlineLight,
            ruleLight = DshPalette.ruleLight,
            shadowInk = DshPalette.shadowInk, slate = DshPalette.slate,
            slateContainer = DshPalette.slateContainer,
            inverseSurface = Color(0xFF252A35),
            onInverseSurface = Color(0xFFECEEF4),
            scrim = DshPalette.scrim, codeWell = Color(0xFFEDF0F6),
            codeWellHeader = Color(0xFFE7EBF3),
            codeWellBorder = Color(0xFFDBDEE5),
            lineNumber = Color(0xFF7D8088), comment = Color(0xFF636975),
            nightTop = DshPalette.nightTop,
            nightBottom = DshPalette.nightBottom, night = DshPalette.night,
            nightLowest = DshPalette.nightLowest,
            nightLow = DshPalette.nightLow,
            nightContainer = DshPalette.nightContainer,
            nightHigh = DshPalette.nightHigh,
            nightHighest = DshPalette.nightHighest,
            paper = DshPalette.paper, paperMuted = DshPalette.paperMuted,
            paperFaint = DshPalette.paperFaint,
            paperGhost = DshPalette.paperGhost,
            outlineDark = DshPalette.outlineDark,
            ruleDark = DshPalette.ruleDark,
            shadowNight = DshPalette.shadowNight,
            slateLift = DshPalette.slateLift,
            onSlateLift = DshPalette.onSlateLift,
            smoke = Color(0xFF292E39), sheetDark = Color(0xFF232832),
            codeWellDark = Color(0xFF14171E),
            codeWellHeaderDark = Color(0xFF1A1E26),
            codeWellBorderDark = Color(0xFF2F333A),
            lineNumberDark = Color(0xFF71747D),
            commentDark = Color(0xFF868C97),
            terminal = Color(0xFF12151C), terminalKey = Color(0xFF262A33),
        )

        private val cache = mutableMapOf<Pair<Double, Double>, NeutralTones>()

        fun forAccent(accent: DshAccent): NeutralTones =
            of(accent.tintHue, accent.tintChroma)

        /** 转到 [tintHue]、彩度乘 [tintChroma] 的整条中性色（带缓存）。 */
        @Synchronized
        fun of(tintHue: Double, tintChroma: Double): NeutralTones {
            if (tintHue == BASE_HUE && tintChroma == 1.0) return defaults
            val key = tintHue to tintChroma
            cache[key]?.let { return it }
            if (cache.size > 32) cache.clear()
            val shift = tintHue - BASE_HUE
            fun t(c: Color) = retint(c, shift, tintChroma)
            val m = defaults
            val out = NeutralTones(
                mistTop = t(m.mistTop), mistBottom = t(m.mistBottom),
                mist = t(m.mist), mistLowest = t(m.mistLowest),
                mistLow = t(m.mistLow), mistContainer = t(m.mistContainer),
                mistHigh = t(m.mistHigh), mistHighest = t(m.mistHighest),
                ink = t(m.ink), inkMuted = t(m.inkMuted),
                inkFaint = t(m.inkFaint), inkGhost = t(m.inkGhost),
                outlineLight = t(m.outlineLight), ruleLight = t(m.ruleLight),
                shadowInk = t(m.shadowInk), slate = t(m.slate),
                slateContainer = t(m.slateContainer),
                inverseSurface = t(m.inverseSurface),
                onInverseSurface = t(m.onInverseSurface),
                scrim = t(m.scrim), codeWell = t(m.codeWell),
                codeWellHeader = t(m.codeWellHeader),
                codeWellBorder = t(m.codeWellBorder),
                lineNumber = t(m.lineNumber), comment = t(m.comment),
                nightTop = t(m.nightTop), nightBottom = t(m.nightBottom),
                night = t(m.night), nightLowest = t(m.nightLowest),
                nightLow = t(m.nightLow),
                nightContainer = t(m.nightContainer),
                nightHigh = t(m.nightHigh), nightHighest = t(m.nightHighest),
                paper = t(m.paper), paperMuted = t(m.paperMuted),
                paperFaint = t(m.paperFaint), paperGhost = t(m.paperGhost),
                outlineDark = t(m.outlineDark), ruleDark = t(m.ruleDark),
                shadowNight = t(m.shadowNight), slateLift = t(m.slateLift),
                onSlateLift = t(m.onSlateLift), smoke = t(m.smoke),
                sheetDark = t(m.sheetDark), codeWellDark = t(m.codeWellDark),
                codeWellHeaderDark = t(m.codeWellHeaderDark),
                codeWellBorderDark = t(m.codeWellBorderDark),
                lineNumberDark = t(m.lineNumberDark),
                commentDark = t(m.commentDark), terminal = t(m.terminal),
                terminalKey = t(m.terminalKey),
            )
            cache[key] = out
            return out
        }
    }
}

// ---------------- 配色（移植 accent.dart AppAccent） ----------------

/**
 * 一套配色：强调色的浅深两套色阶 + 中性色往哪个色调上染。
 * 枚举不了的（自定义色相、跟随壁纸）由 [derive] 现推。
 *
 * 推导规则（OKLCH，所有色同一把尺子）：雾蓝保留品牌蓝
 * 色相 267°、彩度压到 0.125、明度 0.53；其余每套只换色相
 * 和彩度，明度沿用——
 * seed/pressed 0.53/0.47，container/onContainer 0.93/0.33，
 * bubble/glow 0.918/0.819，seedDark/pressedDark 0.764/0.704，
 * onSeedDark 0.231，containerDark/onContainerDark 0.361/0.909，
 * bubbleDark/glowDark 0.314/0.52（彩度按强调彩度比例折算）。
 * 浅色主色上用白字（≥4.5），深色主色上用同色相深墨字（≥7）。
 */
data class DshAccent(
    /** dsh-Go 原始 id（mist/daiqing/…/custom/wallpaper/主题包 id）。 */
    val id: String,
    val label: String,
    val seed: Color, val pressed: Color,
    val container: Color, val onContainer: Color,
    val bubble: Color, val glow: Color,
    val seedDark: Color, val pressedDark: Color, val onSeedDark: Color,
    val containerDark: Color, val onContainerDark: Color,
    val bubbleDark: Color, val glowDark: Color,
    /** 中性色转到的色相（度）。 */
    val tintHue: Double,
    /** 中性色彩度倍数（雾蓝 = 1，石墨接近 0）。 */
    val tintChroma: Double,
    /** 左下角光晕（浅/深，邻近色）。 */
    val haze: Color, val hazeDark: Color,
) {
    /** 浅色主色上的文字：所有配色都是白字。 */
    val onSeed: Color get() = Color.White

    fun seedFor(dark: Boolean): Color = if (dark) seedDark else seed

    companion object {
        const val CUSTOM_ID = "custom"
        const val WALLPAPER_ID = "wallpaper"

        /** 强调彩度上限：再高就不「静」了（雾蓝 0.125）。 */
        const val MAX_CHROMA = 0.13

        /** 色相条、推荐色的明度（与雾蓝相同）。 */
        const val LIGHT_SEED_L = 0.53

        /** 深色主色比浅色主色亮多少（雾蓝 0.53 → 0.764）。 */
        const val DARK_LIFT = 0.234

        /** 强调色在底面上的最低对比度（WCAG 1.4.11 非文字）。 */
        const val MIN_ON_SURFACE = 3.0

        /** 强调色上文字的最低对比度（WCAG 1.4.3 正文）。 */
        const val MIN_TEXT = 4.5

        private val derivedCache = mutableMapOf<Triple<Int, String, String?>, DshAccent>()

        /**
         * 由任意一个颜色推出整套配色（自定义/壁纸/封面 seed 共用）：
         * 取色相、彩度（封顶 [MAX_CHROMA]）和明度（限 0.30–0.60，
         * 深色再提 [DARK_LIFT]），按角色表推出各色；浅、深主色各过
         * 一次 [guard]，离原色最近地调到达标。中性色转到同一色相，
         * 彩度按强调彩度折算（近灰的颜色得到近灰的页面）。
         */
        @Synchronized
        fun derive(pick: Color, id: String = CUSTOM_ID, label: String = "自定义"): DshAccent {
            val key = Triple(pick.hashCode(), id, label)
            derivedCache[key]?.let { return it }
            if (derivedCache.size > 64) derivedCache.clear()
            val out = deriveUncached(pick, id, label)
            derivedCache[key] = out
            return out
        }

        private fun deriveUncached(pick: Color, id: String, label: String): DshAccent {
            val o = Oklch.fromColor(pick)
            val c = min(o.c, MAX_CHROMA)
            val h = o.h
            val k = min(1.0, c / 0.1255)
            val tintChroma = 0.8 * k
            val neutrals = NeutralTones.of(h, tintChroma)
            fun tone(l: Double, ratio: Double) = Oklch(l, c * ratio, h).toColor()
            val onSeedDark = tone(0.231, 0.39)
            val lightL = o.l.coerceIn(0.30, 0.60)
            val seed = guard(
                Oklch(lightL, c, h), dark = false,
                surface = neutrals.mistHighest, onAccent = Color.White,
            )
            val seedDark = guard(
                Oklch(min(0.93, lightL + DARK_LIFT), c * 0.76, h), dark = true,
                surface = neutrals.nightHighest, onAccent = onSeedDark,
            )
            val sl = Oklch.fromColor(seed).l
            val sdl = Oklch.fromColor(seedDark).l
            return DshAccent(
                id = id, label = label,
                seed = seed, pressed = tone(sl - 0.06, 0.95),
                container = tone(0.93, 0.26), onContainer = tone(0.33, 0.70),
                bubble = tone(0.918, 0.29), glow = tone(0.819, 0.68),
                seedDark = seedDark, pressedDark = tone(sdl - 0.06, 0.76),
                onSeedDark = onSeedDark,
                containerDark = tone(0.361, 0.51),
                onContainerDark = tone(0.909, 0.24),
                bubbleDark = tone(0.314, 0.29), glowDark = tone(0.52, 0.72),
                tintHue = h, tintChroma = tintChroma,
                haze = Oklch(0.86, 0.045 * k, h + 33).toColor(),
                hazeDark = Oklch(0.42, 0.05 * k, h + 33).toColor(),
            )
        }

        /** 自定义色相：色相滑杆 seed（雾蓝明度/彩度档）推导全套。 */
        fun deriveFromHue(hue: Double): DshAccent =
            derive(hueColor(hue), id = CUSTOM_ID, label = "自定义色相")

        /**
         * 对比度守卫：色相、彩度不动，只沿明度移动 [start]，直到
         * 强调色对底面 ≥3:1 且其上文字 ≥4.5:1。浅色往暗走（白字），
         * 深色往亮走（深墨字）；已达标原样返回。二分 24 步。
         */
        fun guard(start: Oklch, dark: Boolean, surface: Color, onAccent: Color): Color {
            fun ok(c: Color) = contrastRatio(c, surface) >= MIN_ON_SURFACE &&
                contrastRatio(onAccent, c) >= MIN_TEXT
            val first = start.toColor()
            if (ok(first)) return first
            var pass = if (dark) 1.0 else 0.0
            var fail = start.l
            repeat(24) {
                val mid = (pass + fail) / 2
                if (ok(Oklch(mid, start.c, start.h).toColor())) pass = mid else fail = mid
            }
            return Oklch(pass, start.c, start.h).toColor()
        }

        /** 色相条/推荐色：[hue] 度、雾蓝档彩度与明度。 */
        fun hueColor(hue: Double, chroma: Double = 0.11): Color =
            Oklch(LIGHT_SEED_L, chroma, hue).toColor()
    }
}

// ---------------- 主题包颜色覆写（移植 ThemeColorOverrides） ----------------

/**
 * 主题包细粒度颜色覆写（原值保存，null = 走推导/中性阶）。
 * 字段与 dsh-Go ThemeColorOverrides 一一对应；映射进
 * [FlymeColors] 时只取 Flyme 有对应角色的子集（见
 * [DshAccent.toFlymeColors]），其余保留供后续批次
 * （代码井/语法色等）使用，不丢数据。
 */
data class DshColorOverrides(
    val backdropTop: Color? = null, val backdropBottom: Color? = null,
    val glowPrimary: Color? = null, val glowSecondary: Color? = null,
    val surface: Color? = null, val onSurface: Color? = null,
    val onSurfaceVariant: Color? = null, val outline: Color? = null,
    val outlineVariant: Color? = null, val primary: Color? = null,
    val onPrimary: Color? = null, val primaryContainer: Color? = null,
    val onPrimaryContainer: Color? = null, val userBubble: Color? = null,
    val onUserBubble: Color? = null, val assistantBubble: Color? = null,
    val onAssistantBubble: Color? = null, val codeWellBg: Color? = null,
    val codeWellHeader: Color? = null, val codeWellFg: Color? = null,
    val codeWellBorder: Color? = null, val link: Color? = null,
    val heading: Color? = null, val rule: Color? = null,
    val userBubbleBorder: Color? = null, val assistantBorder: Color? = null,
    val composerFill: Color? = null, val composerBorder: Color? = null,
    val sendButton: Color? = null, val onSendButton: Color? = null,
    val inlineCodeBg: Color? = null, val inlineCodeFg: Color? = null,
    val patternInk: Color? = null, val cardFill: Color? = null,
    val chromeFill: Color? = null, val sheetFill: Color? = null,
    val hairline: Color? = null, val textTertiary: Color? = null,
    val success: Color? = null, val warning: Color? = null,
    val danger: Color? = null, val info: Color? = null,
    val syntaxKeyword: Color? = null, val syntaxString: Color? = null,
    val syntaxNumber: Color? = null, val syntaxComment: Color? = null,
    val syntaxFunction: Color? = null, val syntaxType: Color? = null,
)

// ---------------- 配色 → FlymeColors ----------------

/**
 * 把一套配色（+ 可选主题包覆写）生成 Flyme 明/暗 token。
 *
 * 角色映射（比例纪律：面色全中性、强调 ≤5%）：
 * - air = 中性 mist/night（覆写 backdropBottom 优先，渐变底色）
 * - surface = mistLowest/nightContainer，inset = mistHigh/nightHigh
 *   （不用 Highest 档：inkFaint 对 Highest 仅 4.32:1，High 档 ≥4.5）
 * - ink/ink2/ink3 = ink/inkMuted/inkFaint（深色 paper 三档）
 * - glass = 白 94% / smoke 95%（dsh chrome 玻璃的 Flyme 近实色版，
 *   无 backdrop blur 时文字不透底）；glassBorder 白高光档
 * - emerald = seed/seedDark，selected 同值，onSelected/onAccent
 *   = 白/onSeedDark；覆写 primary/sendButton 优先于 seed
 * - warn = danger/dangerLift（语义色不随配色转）
 * - accent2/accent3 = slate/dusk（深色 lift 档，语义辅助色）
 * - mesh 三团 = glow/haze/container（深色对应档），覆写 glow 优先
 *
 * 对比度钳制：ink 三档对 air、emerald 对 air、onSelected 对
 * selected、warn 对 air 逐项钳到 ≥4.5:1（小字口径）。预设原值
 * 本身保存在 [DshAccent]/覆写数据里不改；个别原值（如落樱
 * seed 对白字 4.38、纸墨三级字 3.97）在 Flyme 小字角色上
 * 不达标，映射时沿明度最小幅度钳制，色相彩度不动。
 */
fun DshAccent.toFlymeColors(
    styleId: String,
    dark: Boolean,
    overrides: DshColorOverrides = DshColorOverrides(),
    glowOpacity: Double = 1.0,
    flat: Boolean = false,
): FlymeColors {
    val n = NeutralTones.forAccent(this)
    val o = overrides
    val air = o.backdropBottom ?: if (dark) n.night else n.mist
    val surface = (o.surface ?: o.assistantBubble ?: o.cardFill
        ?: if (dark) n.nightContainer else n.mistLowest)
        .let { if (it.alpha < 1f) it else it.copy(alpha = if (dark) 0.96f else 0.94f) }
    val inset = o.userBubble ?: o.primaryContainer
        ?: if (dark) n.nightHigh else n.mistHigh
    val inkRaw = o.onSurface ?: o.onAssistantBubble
        ?: if (dark) n.paper else n.ink
    val ink2Raw = o.onSurfaceVariant
        ?: if (dark) n.paperMuted else n.inkMuted
    val ink3Raw = o.textTertiary
        ?: if (dark) n.paperFaint else n.inkFaint
    val selectedRaw = o.sendButton ?: o.primary ?: seedFor(dark)
    val onSelectedRaw = o.onSendButton ?: o.onPrimary
        ?: if (dark) onSeedDark else onSeed
    // emerald 取 seed 不取 link：纸墨的 link 是蓝、seed 是朱砂，
    // 强调/正在播放角色应跟 seed 走，link 只保留在覆写数据里
    val emeraldRaw = o.primary ?: seedFor(dark)
    val warnRaw = o.danger ?: if (dark) DshPalette.dangerLift else DshPalette.danger
    // 钳制顺序：先定底，再钳文字与强调，最后钳强调上的前景。
    // 文字要同时对 air/卡面/inset 三种底达标（主题包 userBubble
    // 比底深一档，只对 air 钳会在 inset 上掉到 4.0 上下），
    // 依次钳三遍、每遍同向移动，最终对三底都达标。
    // 目标留 0.05 余量，避免二分边界浮点误差贴线 4.4999
    val textTarget = DshAccent.MIN_TEXT + 0.05
    val surfaceSolid = compositeOver(surface, air.copy(alpha = 1f))
    val insetSolid = compositeOver(inset, air.copy(alpha = 1f))
    fun clampText(raw: Color): Color = clampContrast(
        clampContrast(
            clampContrast(raw, air, textTarget), surfaceSolid, textTarget,
        ),
        insetSolid, textTarget,
    )
    val ink = clampText(inkRaw)
    val ink2 = clampText(ink2Raw)
    val ink3 = clampText(ink3Raw)
    val emerald = clampContrast(
        clampContrast(emeraldRaw, air, textTarget),
        surfaceSolid, textTarget,
    )
    val warn = clampContrast(
        clampContrast(warnRaw, air, textTarget), surfaceSolid, textTarget,
    )
    val selected = clampContrast(selectedRaw, air, DshAccent.MIN_ON_SURFACE)
    val onSelected = clampContrast(onSelectedRaw, selected, textTarget)
    val onAccent = clampContrast(
        if (dark) onSeedDark else onSeed, emerald, textTarget,
    )
    val glass = o.composerFill ?: o.chromeFill ?: o.sheetFill
        ?: if (dark) n.smoke.copy(alpha = 0.95f) else Color.White.copy(alpha = 0.94f)
    val mesh = listOf(
        o.glowPrimary ?: if (dark) glowDark else glow,
        o.glowSecondary ?: if (dark) hazeDark else haze,
        if (dark) containerDark else container,
    )
    return FlymeColors(
        air = air, surface = surface, inset = inset,
        ink = ink, ink2 = ink2, ink3 = ink3,
        hairline = o.hairline ?: o.outlineVariant ?: o.assistantBorder
            ?: if (dark) n.ruleDark else n.ruleLight,
        glass = glass,
        glassBorder = o.composerBorder
            ?: if (dark) Color.White.copy(alpha = 0.25f)
            else Color.White.copy(alpha = 0.66f),
        emerald = emerald, warn = warn, dark = dark, styleId = styleId,
        accent2 = clampContrast(
            o.heading ?: if (dark) n.slateLift else n.slate,
            air, DshAccent.MIN_ON_SURFACE,
        ),
        accent3 = clampContrast(
            o.rule ?: if (dark) DshPalette.duskLift else DshPalette.dusk,
            air, DshAccent.MIN_ON_SURFACE,
        ),
        selected = selected, onSelected = onSelected, onAccent = onAccent,
        flat = flat, mesh = mesh,
        meshAlpha = (0.5 * glowOpacity).toFloat().coerceIn(0f, 0.85f),
    )
}

// ---------------- 跟随壁纸（Android 12+ 动态色） ----------------

/** 本机是否支持壁纸动态色（Android 12 / API 31 起系统提供）。 */
fun wallpaperDynamicColorSupported(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * 取壁纸动态色 seed（系统 accent1 500 档，由壁纸推导）。
 * Android 12 以下或取不到时返回 null——调用方必须如实提示
 * 「此设备不支持跟随壁纸」，不得拿固定色冒充壁纸色。
 */
fun wallpaperSeedColor(context: Context): Color? {
    if (!wallpaperDynamicColorSupported()) return null
    return runCatching {
        val argb = context.resources.getColor(
            android.R.color.system_accent1_500, context.theme,
        )
        Color(argb)
    }.getOrNull()
}

// ---------------- 对比度自查（单测与报告共用） ----------------

/** 一条对比度检查结果：角色对、实测比值、门槛、是否达标。 */
data class ContrastCheck(
    val name: String, val ratio: Double, val min: Double,
) {
    val pass: Boolean get() = ratio >= min
}

/**
 * 一套 FlymeColors 的关键角色对比度清单：三档文字对底/卡、
 * 强调对底、选中前景对选中填充、警示对底。半透明面先合成到
 * air 上再算，与真机实际叠色口径一致。
 */
fun contrastChecks(colors: FlymeColors): List<ContrastCheck> {
    val air = colors.air.copy(alpha = 1f)
    val surface = compositeOver(colors.surface, air)
    val inset = compositeOver(colors.inset, air)
    fun check(name: String, fg: Color, bg: Color, min: Double = 4.5) =
        ContrastCheck(name, contrastRatio(fg.copy(alpha = 1f), bg), min)
    return listOf(
        check("ink/air", colors.ink, air),
        check("ink2/air", colors.ink2, air),
        check("ink3/air", colors.ink3, air),
        check("ink/surface", colors.ink, surface),
        check("ink2/surface", colors.ink2, surface),
        check("ink3/surface", colors.ink3, surface),
        check("ink3/inset", colors.ink3, inset),
        check("emerald/air", colors.emerald, air),
        check("warn/air", colors.warn, air),
        check("onSelected/selected", colors.onSelected, colors.selected.copy(alpha = 1f)),
        check("onAccent/emerald", colors.onAccent, colors.emerald.copy(alpha = 1f)),
    )
}

/** 色相差（0–180），推导保色相的单测用。 */
fun hueDistance(a: Double, b: Double): Double {
    val d = abs((a - b) % 360)
    return min(d, 360 - d)
}
