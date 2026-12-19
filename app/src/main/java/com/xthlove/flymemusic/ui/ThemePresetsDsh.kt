package com.xthlove.flymemusic.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * dsh-Go 内置配色预设与主题包（批次 1，原值复刻）。
 *
 * 六套配色（雾蓝/黛青/暮紫/松石/琥珀/石墨）与五套主题包
 * （纸墨书卷/竹韵青瓷/极夜终端/落樱手账/琥珀咖啡馆）的
 * 颜色、色相、彩度、材质/字体/形状参数逐项照 dsh-Go 原值
 * 移植，该项目以 MIT 许可证授权：
 *
 * SPDX-FileCopyrightText: 2026 CikeSeven
 * SPDX-License-Identifier: MIT
 *
 * 只借配色数值与设计语言；不使用其品牌、吉祥物、Logo 与
 * 原文案（主题包的问候语/输入提示等文案不移植，空状态
 * hero 样式只保留类型名备查，Flyme 不渲染其吉祥物）。
 * 关于页「开源许可」同步保留 dsh-Go MIT 条目。
 *
 * id 命名空间：dsh 配色用
 * dsh- 前缀、主题包用 pack- 前缀避免撞名；原始 id 保存在
 * [DshAccent.id] / [DshThemePack.originalId] 里不丢。
 * 全部新 id 已同步进 data/Store.THEME_STYLE_IDS，防自愈误杀。
 */

// ---------------- 六套配色预设（原值） ----------------

object DshAccents {

    /** 复刻配色首项：雾蓝。品牌蓝同色相，低彩度。 */
    val mist = DshAccent(
        id = "mist", label = "雾蓝",
        seed = Color(0xFF4B67B4), pressed = Color(0xFF3D569D),
        container = Color(0xFFDEE8FF), onContainer = Color(0xFF213262),
        bubble = Color(0xFFD9E4FD), glow = Color(0xFFABC3FC),
        seedDark = Color(0xFF97B1F0), pressedDark = Color(0xFF859EDC),
        onSeedDark = Color(0xFF121C34),
        containerDark = Color(0xFF2E3C5F),
        onContainerDark = Color(0xFFD8E1F6),
        bubbleDark = Color(0xFF293144), glowDark = Color(0xFF51679D),
        tintHue = NeutralTones.BASE_HUE, tintChroma = 1.0,
        haze = Color(0xFFD5CBEB), hazeDark = Color(0xFF514765),
    )

    /** 黛青：墨蓝偏青（238°），比雾蓝沉一档，彩度收到 0.085。 */
    val daiqing = DshAccent(
        id = "daiqing", label = "黛青",
        seed = Color(0xFF236185), pressed = Color(0xFF145071),
        container = Color(0xFFDBEAF5), onContainer = Color(0xFF123950),
        bubble = Color(0xFFD6E7F3), glow = Color(0xFFA2CAE5),
        seedDark = Color(0xFF8CB9D7), pressedDark = Color(0xFF79A6C4),
        onSeedDark = Color(0xFF0D1F2B),
        containerDark = Color(0xFF274152),
        onContainerDark = Color(0xFFD5E3ED),
        bubbleDark = Color(0xFF26333C), glowDark = Color(0xFF466E88),
        tintHue = 238.0, tintChroma = 0.9,
        haze = Color(0xFFC7D0EC), hazeDark = Color(0xFF444C66),
    )

    /** 暮紫：灰调薰衣草（300°，彩度 0.075），光晕配灰玫瑰。 */
    val dusk = DshAccent(
        id = "dusk", label = "暮紫",
        seed = Color(0xFF726291), pressed = Color(0xFF61517D),
        container = Color(0xFFEAE5F4), onContainer = Color(0xFF392F4C),
        bubble = Color(0xFFE6E1F1), glow = Color(0xFFC8BDE1),
        seedDark = Color(0xFFB8ABD2), pressedDark = Color(0xFFA598BF),
        onSeedDark = Color(0xFF1F1A29),
        containerDark = Color(0xFF40394F),
        onContainerDark = Color(0xFFE2DEEC),
        bubbleDark = Color(0xFF332F3B), glowDark = Color(0xFF6D6284),
        tintHue = 295.0, tintChroma = 0.85,
        haze = Color(0xFFE6C7D7), hazeDark = Color(0xFF5F4353),
    )

    /** 松石：低饱和青绿（186°，彩度 0.068），中性只带三成青。 */
    val turquoise = DshAccent(
        id = "turquoise", label = "松石",
        seed = Color(0xFF34766F), pressed = Color(0xFF296760),
        container = Color(0xFFDBECE9), onContainer = Color(0xFF123D39),
        bubble = Color(0xFFD6E8E6), glow = Color(0xFFA3CEC8),
        seedDark = Color(0xFF8DBEB7), pressedDark = Color(0xFF7BABA4),
        onSeedDark = Color(0xFF0D211F),
        containerDark = Color(0xFF274340),
        onContainerDark = Color(0xFFD6E5E2),
        bubbleDark = Color(0xFF263533), glowDark = Color(0xFF47726D),
        tintHue = 190.0, tintChroma = 0.7,
        haze = Color(0xFFB9D7E3), hazeDark = Color(0xFF34525E),
    )

    /** 琥珀：克制的金棕（70°，彩度 0.082），页面转米白纸/暖炭。 */
    val amber = DshAccent(
        id = "amber", label = "琥珀",
        seed = Color(0xFF8D6636), pressed = Color(0xFF7A5528),
        container = Color(0xFFF2E6D9), onContainer = Color(0xFF483011),
        bubble = Color(0xFFEEE2D3), glow = Color(0xFFDCBE9D),
        seedDark = Color(0xFFCCAC87), pressedDark = Color(0xFFB99975),
        onSeedDark = Color(0xFF271A0C),
        containerDark = Color(0xFF4C3A25),
        onContainerDark = Color(0xFFEADFD3),
        bubbleDark = Color(0xFF392F24), glowDark = Color(0xFF7F6343),
        tintHue = 75.0, tintChroma = 0.75,
        haze = Color(0xFFEAC8C1), hazeDark = Color(0xFF64443D),
    )

    /** 石墨：中性灰，浅色近黑、深色近白，中性只留一丝冷调。 */
    val graphite = DshAccent(
        id = "graphite", label = "石墨",
        seed = Color(0xFF2C2E32), pressed = Color(0xFF1D1F23),
        container = Color(0xFFE3E6EC), onContainer = Color(0xFF2C2E32),
        bubble = Color(0xFFE0E3E8), glow = Color(0xFFBBBEC3),
        seedDark = Color(0xFFE5E8ED), pressedDark = Color(0xFFCED1D6),
        onSeedDark = Color(0xFF191B1E),
        containerDark = Color(0xFF3B3D41),
        onContainerDark = Color(0xFFDEE1E7),
        bubbleDark = Color(0xFF2E3034), glowDark = Color(0xFF616368),
        tintHue = 262.0, tintChroma = 0.25,
        haze = Color(0xFFCED1D6), hazeDark = Color(0xFF4A4D52),
    )

    /** 设置页顺序（与 dsh-Go presets 一致）。 */
    val presets: List<DshAccent> =
        listOf(mist, daiqing, dusk, turquoise, amber, graphite)

    /** Flyme 主题 id（dsh- 前缀）。 */
    fun themeId(accent: DshAccent): String = "dsh-" + accent.id

    fun byThemeId(themeId: String): DshAccent? =
        presets.firstOrNull { themeId(it) == themeId }
}

// ---------------- 主题包规格（原值） ----------------

/** 主题包材质规格（ThemeSurfaceSpec 原值，枚举存类型名）。 */
data class DshSurfaceSpec(
    val preset: String = "glass",
    val chromeBlur: Double? = null, val sheetBlur: Double? = null,
    val cardOpacity: Double? = null, val pillOpacity: Double? = null,
    val hairlineWidth: Double? = null, val rimOpacity: Double? = null,
    val shadowOpacity: Double? = null,
    val pattern: String = "none", val patternOpacity: Double = 0.06,
    val patternScale: Double = 1.0, val glowLayout: String = "corners",
    val backdropGradient: String = "vertical",
)

/** 主题包字体规格（ThemeTypographySpec 原值）。 */
data class DshTypographySpec(
    val uiFont: String = "system", val readingFont: String = "system",
    val headingFont: String = "system", val codeFont: String = "JetBrainsMono",
    val readingScale: Double = 1.0, val readingLineHeight: Double = 1.55,
    val headingScale: Double = 1.0, val readingLetterSpacing: Double = 0.0,
    val headingLetterSpacing: Double = 0.0, val headingWeight: Int? = null,
    val codeScale: Double = 1.0,
)

/** 主题包形状规格（ThemeShapeSpec 原值）。 */
data class DshShapeSpec(
    val cornerScale: Double = 1.0, val borderWidth: Double = 0.5,
    val turnGap: Double = 24.0, val inTurnGap: Double = 8.0,
    val gutter: Double = 16.0, val cornerStyle: String = "squircle",
    val bubbleCorners: String = "uniform", val bubbleRadius: Double? = null,
    val cardRadius: Double? = null, val codeRadius: Double? = null,
    val composerRadius: Double? = null, val bubblePadH: Double = 16.0,
    val bubblePadV: Double = 8.0, val bubbleMaxWidth: Double = 0.82,
)

/** 主题包组件规格（ThemeComponentSpec 原值，文案字段不移植）。 */
data class DshComponentSpec(
    val headerStyle: String = "glass", val composerStyle: String = "floatingGlass",
    val sendButtonStyle: String = "primary",
    val sendButtonShape: String = "circle",
    val userBubbleStyle: String = "soft", val assistantStyle: String = "plain",
    val useReadingFontForReply: Boolean = false,
    val suggestionCardStyle: String = "glass",
    val codeBlockStyle: String = "well", val codeHeaderStyle: String = "plain",
    val turnDivider: String = "none", val headingStyle: String = "plain",
    val headerTitleFont: String = "ui", val bulletStyle: String = "dot",
)

/**
 * 一套主题包：配色 seed + 明暗覆写 + 材质/字体/形状/组件规格。
 * [themeId] 为 Flyme 主题 id（pack- 前缀），[originalId] 为
 * dsh-Go 原始 id。空状态问候文案与吉祥物不移植。
 */
data class DshThemePack(
    val originalId: String,
    val name: String,
    val nameEn: String,
    val desc: String,
    val seed: Color,
    val seedDark: Color?,
    val tintHue: Double?,
    val tintChroma: Double,
    val glowOpacity: Double,
    val light: DshColorOverrides,
    val dark: DshColorOverrides,
    val surfaces: DshSurfaceSpec,
    val typography: DshTypographySpec,
    val shapes: DshShapeSpec,
    val components: DshComponentSpec,
) {
    val themeId: String get() = "pack-" + originalId
}

object DshThemePacks {

    /** 纸墨书卷：宣纸颗粒、朱砂印章、宋体长文。 */
    val paper = DshThemePack(
        originalId = "paper", name = "纸墨书卷", nameEn = "Paper & Ink",
        desc = "宣纸底、朱砂强调，衬线标题，纸面无光晕",
        seed = Color(0xFFA14732), seedDark = Color(0xFFE4A58C),
        tintHue = 74.0, tintChroma = 0.30, glowOpacity = 0.0,
        light = DshColorOverrides(
            backdropTop = Color(0xFFF7F4EC), backdropBottom = Color(0xFFF3EEE2),
            surface = Color(0xFFF7F4EC), onSurface = Color(0xFF1F1D19),
            onSurfaceVariant = Color(0xFF5A544B),
            textTertiary = Color(0xFF7D7467),
            outlineVariant = Color(0xFFDDD6C8), heading = Color(0xFF2B221C),
            link = Color(0xFF33577A), rule = Color(0xFFA14732),
            userBubble = Color(0xFFEAE3D4), onUserBubble = Color(0xFF1F1E1B),
            userBubbleBorder = Color(0xFFD9CFBD),
            composerFill = Color(0xFFFBF8F1),
            composerBorder = Color(0xFFD6CEC0),
            codeWellBg = Color(0xFFEFEBE1), codeWellHeader = Color(0xFFE7E1D4),
            codeWellFg = Color(0xFF24211C), codeWellBorder = Color(0xFFD9D1C2),
            inlineCodeBg = Color(0xFFEDE6D8), inlineCodeFg = Color(0xFF873927),
            syntaxKeyword = Color(0xFFA14732), syntaxString = Color(0xFF5F6F32),
            syntaxNumber = Color(0xFF96611A), syntaxComment = Color(0xFF968D7C),
            syntaxFunction = Color(0xFF2F4F6F), syntaxType = Color(0xFF7A4A63),
            patternInk = Color(0xFF5A4A3A),
        ),
        dark = DshColorOverrides(
            backdropTop = Color(0xFF181614), backdropBottom = Color(0xFF141210),
            surface = Color(0xFF181614), onSurface = Color(0xFFECE7DE),
            onSurfaceVariant = Color(0xFFB4ACA0),
            textTertiary = Color(0xFF92897D),
            outlineVariant = Color(0xFF332E29), heading = Color(0xFFF2E7D8),
            rule = Color(0xFFE4A58C),
            userBubble = Color(0xFF2F2A25), onUserBubble = Color(0xFFECE9E2),
            userBubbleBorder = Color(0xFF423B33),
            composerFill = Color(0xFF211E1A),
            composerBorder = Color(0xFF3B352E),
            codeWellBg = Color(0xFF211E1B), codeWellHeader = Color(0xFF282420),
            codeWellFg = Color(0xFFEAE4DA), codeWellBorder = Color(0xFF3A342E),
            inlineCodeBg = Color(0xFF2A2521), inlineCodeFg = Color(0xFFE4A58C),
            syntaxKeyword = Color(0xFFE4A58C), syntaxString = Color(0xFFB5C28A),
            syntaxNumber = Color(0xFFE0B872), syntaxComment = Color(0xFF7F776B),
            syntaxFunction = Color(0xFF9DB8D2), syntaxType = Color(0xFFCFA6C0),
            patternInk = Color(0xFFE8DCC8),
        ),
        surfaces = DshSurfaceSpec(
            preset = "paper", hairlineWidth = 1.0,
            pattern = "grain", patternOpacity = 0.05,
        ),
        typography = DshTypographySpec(
            readingFont = "serif", headingFont = "serif",
            readingLineHeight = 1.72, readingLetterSpacing = 0.2,
            headingScale = 1.12, headingLetterSpacing = 0.6,
            headingWeight = 600,
        ),
        shapes = DshShapeSpec(cornerScale = 0.7, borderWidth = 1.0, turnGap = 30.0),
        components = DshComponentSpec(
            headerStyle = "ghost", composerStyle = "solidPaper",
            sendButtonStyle = "ink", sendButtonShape = "squircle",
            userBubbleStyle = "soft", assistantStyle = "plain",
            useReadingFontForReply = true, suggestionCardStyle = "paper",
            codeBlockStyle = "outlined", turnDivider = "dots",
            headingStyle = "underline", headerTitleFont = "heading",
        ),
    )

    /** 竹韵青瓷：青瓷釉色、水波纹、青竹细线。 */
    val bambooCeladon = DshThemePack(
        originalId = "bamboo-celadon", name = "竹韵青瓷",
        nameEn = "Bamboo Celadon",
        desc = "青瓷釉面、玻璃卡片，衬线标题带湖青气",
        seed = Color(0xFF2B6A58), seedDark = Color(0xFF7FC7B0),
        tintHue = 162.0, tintChroma = 0.42, glowOpacity = 0.62,
        light = DshColorOverrides(
            backdropTop = Color(0xFFEBF4EF), backdropBottom = Color(0xFFF7FAF8),
            glowPrimary = Color(0xFFA2D6C4), glowSecondary = Color(0xFFCBE2E8),
            chromeFill = Color(0xCCF4FAF6), textTertiary = Color(0xFF5D766D),
            heading = Color(0xFF194B3E), link = Color(0xFF1F6A62),
            userBubble = Color(0xFFD9EAE2), onUserBubble = Color(0xFF14322A),
            userBubbleBorder = Color(0xFFB4D3C6),
            composerFill = Color(0xE6F7FBF8),
            composerBorder = Color(0xFFBDD8CC),
            sendButton = Color(0xFF2B6A58), onSendButton = Color(0xFFF4FAF7),
            rule = Color(0xFF4E9A82),
            codeWellBg = Color(0xFFE9F0EC), codeWellHeader = Color(0xFFDFEAE4),
            codeWellBorder = Color(0xFFC9DBD2),
            inlineCodeBg = Color(0xFFE2EEE8), inlineCodeFg = Color(0xFF1F5445),
            syntaxKeyword = Color(0xFF1F6B57), syntaxString = Color(0xFF8A6A2A),
            syntaxNumber = Color(0xFF9A5B3A), syntaxComment = Color(0xFF8A9A92),
            syntaxFunction = Color(0xFF2A5F86), syntaxType = Color(0xFF4F5F9A),
            patternInk = Color(0xFF2B6A58),
        ),
        dark = DshColorOverrides(
            backdropTop = Color(0xFF111A17), backdropBottom = Color(0xFF17211D),
            glowPrimary = Color(0xFF2E6B58), glowSecondary = Color(0xFF2A4E59),
            chromeFill = Color(0xCC182420), textTertiary = Color(0xFF7D978D),
            heading = Color(0xFF9BE0C9), link = Color(0xFF7FC7B0),
            userBubble = Color(0xFF21332C), onUserBubble = Color(0xFFE4EFEA),
            userBubbleBorder = Color(0xFF345247),
            composerFill = Color(0xE61B2924),
            composerBorder = Color(0xFF324F44),
            sendButton = Color(0xFF7FC7B0), onSendButton = Color(0xFF0E261F),
            rule = Color(0xFF7FC7B0),
            codeWellBg = Color(0xFF1A2521), codeWellHeader = Color(0xFF202E29),
            codeWellBorder = Color(0xFF2E423B),
            inlineCodeBg = Color(0xFF1F2E29), inlineCodeFg = Color(0xFF9AD6C2),
            syntaxKeyword = Color(0xFF7FC7B0), syntaxString = Color(0xFFD9C48A),
            syntaxNumber = Color(0xFFE0A583), syntaxComment = Color(0xFF6E8279),
            syntaxFunction = Color(0xFF8FBDE0), syntaxType = Color(0xFFA9B4E6),
            patternInk = Color(0xFF7FC7B0),
        ),
        surfaces = DshSurfaceSpec(
            preset = "glass", chromeBlur = 14.0, cardOpacity = 0.72,
            hairlineWidth = 0.8, pattern = "waves", patternOpacity = 0.045,
            patternScale = 1.25, glowLayout = "center",
            backdropGradient = "radial",
        ),
        typography = DshTypographySpec(
            readingFont = "serif", headingFont = "serif",
            readingLineHeight = 1.66, readingLetterSpacing = 0.1,
            headingScale = 1.08, headingLetterSpacing = 1.0,
        ),
        shapes = DshShapeSpec(
            cornerScale = 1.05, borderWidth = 0.8, turnGap = 26.0,
            bubbleCorners = "leaf",
        ),
        components = DshComponentSpec(
            headerStyle = "glass", composerStyle = "floatingGlass",
            sendButtonStyle = "primary", userBubbleStyle = "outlined",
            assistantStyle = "leftRule", useReadingFontForReply = true,
            suggestionCardStyle = "paper", codeBlockStyle = "well",
            turnDivider = "fade", headingStyle = "marker",
            bulletStyle = "diamond",
        ),
    )

    /** 极夜终端：切角荧光线框、工程网格、全等宽排版。 */
    val terminalNoir = DshThemePack(
        originalId = "terminal-noir", name = "极夜终端",
        nameEn = "Terminal Noir",
        desc = "等宽排版、荧光青线框，小圆角硬朗克制",
        seed = Color(0xFF0D736A), seedDark = Color(0xFF2DD4BF),
        tintHue = 192.0, tintChroma = 0.16, glowOpacity = 0.16,
        light = DshColorOverrides(
            backdropTop = Color(0xFFF2F5F4), backdropBottom = Color(0xFFECF1F0),
            chromeFill = Color(0xF0F4F7F6), textTertiary = Color(0xFF5E7370),
            userBubble = Color(0xFFE3ECEA), onUserBubble = Color(0xFF102422),
            userBubbleBorder = Color(0xFF9DC4BE),
            composerFill = Color(0xFFF8FAFA),
            composerBorder = Color(0xFF8FB8B2),
            sendButton = Color(0xFF0D736A), onSendButton = Color(0xFFF2FBF9),
            heading = Color(0xFF0D736A), link = Color(0xFF0D736A),
            rule = Color(0xFF0D736A),
            codeWellBg = Color(0xFFE7ECEB), codeWellHeader = Color(0xFFDBE3E1),
            codeWellBorder = Color(0xFFC2CFCC),
            inlineCodeBg = Color(0xFFDFE9E7), inlineCodeFg = Color(0xFF0B5F58),
            syntaxKeyword = Color(0xFF0D736A), syntaxString = Color(0xFF8A5A00),
            syntaxNumber = Color(0xFFB0483A), syntaxComment = Color(0xFF8B9997),
            syntaxFunction = Color(0xFF1F5FA8), syntaxType = Color(0xFF6A4FB0),
            patternInk = Color(0xFF0D736A),
        ),
        dark = DshColorOverrides(
            backdropTop = Color(0xFF0B1012), backdropBottom = Color(0xFF10171B),
            surface = Color(0xFF0B1012), chromeFill = Color(0xF00E1518),
            onSurface = Color(0xFFE2ECEB),
            onSurfaceVariant = Color(0xFF94AEB0),
            textTertiary = Color(0xFF668085),
            outlineVariant = Color(0xFF25353B),
            userBubble = Color(0xFF142428), onUserBubble = Color(0xFFD9F3EE),
            userBubbleBorder = Color(0xFF2A5B57),
            composerFill = Color(0xFF10181C),
            composerBorder = Color(0xFF29494C),
            sendButton = Color(0xFF2DD4BF), onSendButton = Color(0xFF06201E),
            heading = Color(0xFF2DD4BF), link = Color(0xFF5EEAD4),
            rule = Color(0xFF2DD4BF),
            codeWellBg = Color(0xFF11181B), codeWellHeader = Color(0xFF182125),
            codeWellFg = Color(0xFFDCEBE9), codeWellBorder = Color(0xFF27373D),
            inlineCodeBg = Color(0xFF15242A), inlineCodeFg = Color(0xFF5EEAD4),
            syntaxKeyword = Color(0xFF2DD4BF), syntaxString = Color(0xFFFACC6B),
            syntaxNumber = Color(0xFFF59E8B), syntaxComment = Color(0xFF5F7378),
            syntaxFunction = Color(0xFF7CC4FA), syntaxType = Color(0xFFC4A7F5),
            patternInk = Color(0xFF2DD4BF),
        ),
        surfaces = DshSurfaceSpec(
            preset = "outlined", hairlineWidth = 1.0, pattern = "grid",
            patternOpacity = 0.055, patternScale = 1.1,
        ),
        typography = DshTypographySpec(
            uiFont = "mono", readingFont = "mono", headingFont = "mono",
            readingLineHeight = 1.5,
        ),
        shapes = DshShapeSpec(
            cornerScale = 0.5, cornerStyle = "bevel", bubbleRadius = 10.0,
            cardRadius = 10.0, codeRadius = 8.0, composerRadius = 12.0,
            borderWidth = 1.0, turnGap = 20.0, inTurnGap = 6.0,
            gutter = 14.0,
        ),
        components = DshComponentSpec(
            headerStyle = "outlined", composerStyle = "outlined",
            sendButtonStyle = "primary", sendButtonShape = "square",
            userBubbleStyle = "outlined", assistantStyle = "leftRule",
            useReadingFontForReply = true, suggestionCardStyle = "outlined",
            codeBlockStyle = "outlined", turnDivider = "dashed",
            headingStyle = "accent", bulletStyle = "dash",
            headerTitleFont = "code",
        ),
    )

    /** 落樱手账：樱粉柔光、点阵手账纸、便签卡片。 */
    val sakuraCard = DshThemePack(
        originalId = "sakura-card", name = "落樱手账",
        nameEn = "Sakura Journal",
        desc = "樱粉柔光、大圆角卡片，手账便签气质",
        seed = Color(0xFFB85A7C), seedDark = Color(0xFFF2A7C3),
        tintHue = 342.0, tintChroma = 0.65, glowOpacity = 0.85,
        light = DshColorOverrides(
            backdropTop = Color(0xFFFDF5F8), backdropBottom = Color(0xFFF9EEF4),
            glowPrimary = Color(0xFFF5BFD3), glowSecondary = Color(0xFFE3D2F6),
            chromeFill = Color(0xD4FFF7FA), textTertiary = Color(0xFF8E6E7B),
            heading = Color(0xFF943D5E), link = Color(0xFFB85A7C),
            rule = Color(0xFFD987A5),
            userBubble = Color(0xFFF6E2EA), onUserBubble = Color(0xFF361A26),
            userBubbleBorder = Color(0xFFEDC9D8),
            assistantBubble = Color(0xFFFFFAFC),
            onAssistantBubble = Color(0xFF2A1D23),
            assistantBorder = Color(0xFFF1D3DF),
            composerFill = Color(0xE8FFF8FB),
            composerBorder = Color(0xFFEDD0DC),
            sendButton = Color(0xFFA6466A), onSendButton = Color(0xFFFFF8FA),
            codeWellBg = Color(0xFFFBF1F5), codeWellHeader = Color(0xFFF6E4EC),
            codeWellBorder = Color(0xFFEFD3DE),
            inlineCodeBg = Color(0xFFF8E6EE), inlineCodeFg = Color(0xFF8E3F5C),
            syntaxKeyword = Color(0xFFB85A7C), syntaxString = Color(0xFF7A6FB0),
            syntaxNumber = Color(0xFFB0704A), syntaxComment = Color(0xFFA898A0),
            syntaxFunction = Color(0xFF4F7FA8), syntaxType = Color(0xFF8A5FA8),
            patternInk = Color(0xFFB85A7C),
        ),
        dark = DshColorOverrides(
            backdropTop = Color(0xFF1B1418), backdropBottom = Color(0xFF23191F),
            glowPrimary = Color(0xFF7D3E56), glowSecondary = Color(0xFF56426B),
            chromeFill = Color(0xCC241A1F), textTertiary = Color(0xFF9F8491),
            heading = Color(0xFFF6BCD2), link = Color(0xFFF2A7C3),
            rule = Color(0xFFD985A7),
            userBubble = Color(0xFF392630), onUserBubble = Color(0xFFF6E6ED),
            userBubbleBorder = Color(0xFF593A49),
            assistantBubble = Color(0xFF261D22),
            onAssistantBubble = Color(0xFFF0E4E9),
            assistantBorder = Color(0xFF45333D),
            composerFill = Color(0xE6281D23),
            composerBorder = Color(0xFF4B3641),
            sendButton = Color(0xFFF2A7C3), onSendButton = Color(0xFF331420),
            codeWellBg = Color(0xFF2A1F25), codeWellHeader = Color(0xFF33262D),
            codeWellBorder = Color(0xFF46333C),
            inlineCodeBg = Color(0xFF33252C), inlineCodeFg = Color(0xFFF2A7C3),
            syntaxKeyword = Color(0xFFF2A7C3), syntaxString = Color(0xFFC3B6F2),
            syntaxNumber = Color(0xFFF0B894), syntaxComment = Color(0xFF8A7780),
            syntaxFunction = Color(0xFF9CC6EA), syntaxType = Color(0xFFD4A9E8),
            patternInk = Color(0xFFF2A7C3),
        ),
        surfaces = DshSurfaceSpec(
            preset = "glass", cardOpacity = 0.78, rimOpacity = 0.9,
            shadowOpacity = 0.5, pattern = "dots", patternOpacity = 0.11,
            patternScale = 0.8, backdropGradient = "diagonal",
        ),
        typography = DshTypographySpec(readingLineHeight = 1.6),
        shapes = DshShapeSpec(
            cornerScale = 1.32, borderWidth = 0.6, turnGap = 24.0,
            bubbleCorners = "tail",
        ),
        components = DshComponentSpec(
            headerStyle = "glass", composerStyle = "floatingGlass",
            sendButtonStyle = "primary", userBubbleStyle = "soft",
            assistantStyle = "card", suggestionCardStyle = "glass",
            codeBlockStyle = "card", turnDivider = "fade",
            headingStyle = "marker", bulletStyle = "diamond",
        ),
    )

    /** 琥珀咖啡馆：琥珀暖灯、燕麦卡片、细腻纸纹。 */
    val amberCafe = DshThemePack(
        originalId = "amber-cafe", name = "琥珀咖啡馆",
        nameEn = "Amber Café",
        desc = "暖灯琥珀、燕麦卡片，衬线标题如杯垫字",
        seed = Color(0xFF9A5B1F), seedDark = Color(0xFFE8B272),
        tintHue = 52.0, tintChroma = 0.45, glowOpacity = 0.62,
        light = DshColorOverrides(
            backdropTop = Color(0xFFFBF6EE), backdropBottom = Color(0xFFF2E8D8),
            glowPrimary = Color(0xFFF0CFA6), glowSecondary = Color(0xFFEADBC4),
            chromeFill = Color(0xFFFFFAF1), textTertiary = Color(0xFF826E5B),
            heading = Color(0xFF7B4414), link = Color(0xFF9A5B1F),
            userBubble = Color(0xFFF0E2CC), onUserBubble = Color(0xFF2C1E12),
            userBubbleBorder = Color(0xFFE2CEB1),
            assistantBubble = Color(0xFFFFFBF4),
            onAssistantBubble = Color(0xFF271D15),
            assistantBorder = Color(0xFFE6D8C0),
            composerFill = Color(0xFFFFFCF6),
            composerBorder = Color(0xFFE3D4BC),
            sendButton = Color(0xFF9A5B1F), onSendButton = Color(0xFFFFF9F0),
            rule = Color(0xFFC98A3C),
            codeWellBg = Color(0xFFF2E9DA), codeWellHeader = Color(0xFFE9DEC9),
            codeWellBorder = Color(0xFFDDD0B8),
            inlineCodeBg = Color(0xFFF0E4D0), inlineCodeFg = Color(0xFF7A4514),
            syntaxKeyword = Color(0xFF9A5B1F), syntaxString = Color(0xFF5E7039),
            syntaxNumber = Color(0xFFA8432E), syntaxComment = Color(0xFF9A8E7C),
            syntaxFunction = Color(0xFF3E5F7A), syntaxType = Color(0xFF7A4A63),
            patternInk = Color(0xFF6B4423),
        ),
        dark = DshColorOverrides(
            backdropTop = Color(0xFF191410), backdropBottom = Color(0xFF211A14),
            glowPrimary = Color(0xFF704922), glowSecondary = Color(0xFF4F3D2D),
            chromeFill = Color(0xFF231C16), textTertiary = Color(0xFF978675),
            heading = Color(0xFFF0C68E), link = Color(0xFFE8B272),
            userBubble = Color(0xFF33271D), onUserBubble = Color(0xFFF3E9DE),
            userBubbleBorder = Color(0xFF4C3A2B),
            assistantBubble = Color(0xFF241D17),
            onAssistantBubble = Color(0xFFEDE4D9),
            assistantBorder = Color(0xFF3E3125),
            composerFill = Color(0xFF261E17),
            composerBorder = Color(0xFF453629),
            sendButton = Color(0xFFE8B272), onSendButton = Color(0xFF2B1A09),
            rule = Color(0xFFE8B272),
            codeWellBg = Color(0xFF221B15), codeWellHeader = Color(0xFF2B221A),
            codeWellBorder = Color(0xFF3E3227),
            inlineCodeBg = Color(0xFF2B2119), inlineCodeFg = Color(0xFFE8B272),
            syntaxKeyword = Color(0xFFE8B272), syntaxString = Color(0xFFB9C78E),
            syntaxNumber = Color(0xFFE89A7C), syntaxComment = Color(0xFF857868),
            syntaxFunction = Color(0xFF9FBAD0), syntaxType = Color(0xFFD2A8C2),
            patternInk = Color(0xFFE8C9A0),
        ),
        surfaces = DshSurfaceSpec(
            preset = "elevated", hairlineWidth = 0.8, shadowOpacity = 0.75,
            pattern = "grain", patternOpacity = 0.035, glowLayout = "top",
            backdropGradient = "diagonal",
        ),
        typography = DshTypographySpec(
            readingFont = "serif", headingFont = "serif",
            readingLineHeight = 1.64, headingWeight = 700,
        ),
        shapes = DshShapeSpec(
            cornerScale = 1.1, borderWidth = 0.8, turnGap = 24.0,
            bubbleMaxWidth = 0.80,
        ),
        components = DshComponentSpec(
            headerStyle = "minimal", composerStyle = "solidPaper",
            sendButtonStyle = "tonal", sendButtonShape = "squircle",
            userBubbleStyle = "soft", assistantStyle = "quote",
            useReadingFontForReply = true, suggestionCardStyle = "paper",
            codeBlockStyle = "well", turnDivider = "hairline",
            headingStyle = "underline", bulletStyle = "square",
        ),
    )

    /** 内置主题包顺序（与 dsh-Go builtIns 一致）。 */
    val builtIns: List<DshThemePack> =
        listOf(paper, bambooCeladon, terminalNoir, sakuraCard, amberCafe)

    fun byThemeId(themeId: String): DshThemePack? =
        builtIns.firstOrNull { it.themeId == themeId }
}

/**
 * 由主题包构造配色（移植 AppAccent.fromThemePack）：
 * 纸墨书卷保留手工调校的整套色阶（以 seed 识别，fork 它的包
 * 也继承）；其余包由 seed 推导，再叠明暗覆写里的细粒度角色。
 */
fun accentFromThemePack(pack: DshThemePack): DshAccent {
    if (pack.seed == DshThemePacks.paper.seed &&
        pack.seedDark == DshThemePacks.paper.seedDark
    ) {
        return DshAccent(
            id = pack.originalId, label = pack.name,
            seed = pack.seed, pressed = Color(0xFF873927),
            container = pack.light.primaryContainer ?: Color(0xFFF5E4DA),
            onContainer = pack.light.onPrimaryContainer ?: Color(0xFF52271D),
            bubble = pack.light.userBubble ?: Color(0xFFECE8E2),
            glow = pack.light.glowPrimary ?: Color(0xFFD7A790),
            seedDark = pack.seedDark ?: Color(0xFFE4A58C),
            pressedDark = Color(0xFFD39178),
            onSeedDark = Color(0xFF321C16),
            containerDark = pack.dark.primaryContainer ?: Color(0xFF4F352C),
            onContainerDark = pack.dark.onPrimaryContainer ?: Color(0xFFF1DFD5),
            bubbleDark = pack.dark.userBubble ?: Color(0xFF36322E),
            glowDark = pack.dark.glowPrimary ?: Color(0xFF845442),
            tintHue = pack.tintHue ?: 74.0, tintChroma = pack.tintChroma,
            haze = pack.light.glowSecondary ?: Color(0xFFECD4A9),
            hazeDark = pack.dark.glowSecondary ?: Color(0xFF624939),
        )
    }
    val derived = DshAccent.derive(pack.seed, id = pack.originalId, label = pack.name)
    return derived.copy(
        seed = pack.light.primary ?: derived.seed,
        container = pack.light.primaryContainer ?: derived.container,
        onContainer = pack.light.onPrimaryContainer ?: derived.onContainer,
        bubble = pack.light.userBubble ?: derived.bubble,
        glow = pack.light.glowPrimary ?: derived.glow,
        seedDark = pack.dark.primary ?: pack.seedDark ?: derived.seedDark,
        onSeedDark = pack.dark.onPrimary ?: derived.onSeedDark,
        containerDark = pack.dark.primaryContainer ?: derived.containerDark,
        onContainerDark = pack.dark.onPrimaryContainer ?: derived.onContainerDark,
        bubbleDark = pack.dark.userBubble ?: derived.bubbleDark,
        glowDark = pack.dark.glowPrimary ?: derived.glowDark,
        tintHue = pack.tintHue ?: derived.tintHue,
        tintChroma = pack.tintChroma,
        haze = pack.light.glowSecondary ?: derived.haze,
        hazeDark = pack.dark.glowSecondary ?: derived.hazeDark,
    )
}

// ---------------- 配色/主题包 → ThemeStyleDef ----------------

/** 配色预设的形状/字阶沿用大圆角定稿，只换配色（明暗独立）。 */
internal fun airShape() = ThemeShape(
    26.dp, 28.dp, 18.dp, 12.dp, 16.dp, 14.dp, 999.dp, 18.dp,
    14.dp, 10.dp, 28.dp, 12.dp, 14.dp, 3.dp,
)

fun accentThemeStyle(accent: DshAccent): ThemeStyleDef {
    val id = DshAccents.themeId(accent)
    return ThemeStyleDef(
        id = id, name = accent.label + " · 配色",
        desc = "中性色阶随色相走，强调只点选中与播放",
        forcedDark = false,
        light = accent.toFlymeColors(id, dark = false),
        dark = accent.toFlymeColors(id, dark = true),
        shape = airShape(), type = typeScale(),
    )
}

/** 主题包形状：cornerScale 缩放大圆角，cardRadius 原值优先。 */
internal fun packShape(pack: DshThemePack): ThemeShape {
    val s = pack.shapes
    val k = s.cornerScale.toFloat()
    fun scaled(base: Float) = (base * k).dp
    val flat = pack.surfaces.preset == "paper" ||
        pack.surfaces.preset == "outlined"
    return ThemeShape(
        radiusCard = s.cardRadius?.toFloat()?.dp ?: scaled(26f),
        radiusHero = scaled(28f), radiusInner = scaled(18f),
        radiusCover = scaled(12f), radiusCoverLarge = scaled(16f),
        radiusTile = scaled(14f),
        radiusChip = if (pack.components.sendButtonShape == "square") {
            8.dp
        } else {
            999.dp
        },
        cardPadding = 18.dp, stripPaddingH = 14.dp, stripPaddingV = 10.dp,
        sectionGap = s.turnGap.toFloat().dp, cardGap = 12.dp,
        shadowAmbient = if (flat) 0.dp else 14.dp,
        shadowContact = if (flat) 0.dp else 3.dp,
        borderHairline = s.borderWidth.toFloat().dp,
        borderGlass = (pack.surfaces.hairlineWidth ?: 0.75).toFloat().dp,
    )
}

/** 主题包字阶：serif/mono 标题字体与 headingWeight 原值映射。 */
internal fun packType(pack: DshThemePack): ThemeTypeScale {
    val t = pack.typography
    val titleFamily = when (t.headingFont) {
        "serif" -> FontFamily.Serif
        "mono", "JetBrainsMono", "monospace" -> FontFamily.Monospace
        else -> FontFamily.Default
    }
    val labelFamily = when (t.uiFont) {
        "mono", "JetBrainsMono", "monospace" -> FontFamily.Monospace
        else -> FontFamily.Default
    }
    val weight = when (t.headingWeight) {
        null -> FontWeight.SemiBold
        in 100..400 -> FontWeight.Normal
        in 500..600 -> FontWeight.SemiBold
        else -> FontWeight.Bold
    }
    return typeScale(
        display = (32 * t.headingScale).toInt().coerceIn(28, 38),
        titleWeight = weight, titleFamily = titleFamily,
        labelFamily = labelFamily,
    )
}

fun packThemeStyle(pack: DshThemePack): ThemeStyleDef =
    packThemeStyleAs(pack, pack.themeId, pack.name, pack.desc)

/**
 * 同 [packThemeStyle]，但主题 id/名称/描述由调用方给：
 * 用户导入主题包（批次 2，ui/ThemePack.kt）解析 extends
 * 覆写后以自己的 user- id 落地，颜色/形状/字阶生成与
 * 内置主题包走同一条路、同一套对比度钳制。
 */
fun packThemeStyleAs(
    pack: DshThemePack,
    themeId: String,
    name: String,
    desc: String,
): ThemeStyleDef {
    val accent = accentFromThemePack(pack)
    val flat = pack.surfaces.preset == "paper" ||
        pack.surfaces.preset == "outlined"
    return ThemeStyleDef(
        id = themeId, name = name, desc = desc,
        forcedDark = false,
        light = accent.toFlymeColors(
            themeId, dark = false, overrides = pack.light,
            glowOpacity = pack.glowOpacity, flat = flat,
        ),
        dark = accent.toFlymeColors(
            themeId, dark = true, overrides = pack.dark,
            glowOpacity = pack.glowOpacity, flat = flat,
        ),
        shape = packShape(pack), type = packType(pack),
    )
}

/**
 * 动态配色（自定义色相/跟随壁纸）现推的主题定义。
 * id 固定（dsh-custom / dsh-wallpaper），颜色随 seed 变；
 * 切换与渲染前都过 ThemeGuard 校验，seed 再离谱也钳到达标。
 */
fun dynamicAccentThemeStyle(
    themeId: String,
    name: String,
    desc: String,
    accent: DshAccent,
): ThemeStyleDef = ThemeStyleDef(
    id = themeId, name = name, desc = desc, forcedDark = false,
    light = accent.toFlymeColors(themeId, dark = false),
    dark = accent.toFlymeColors(themeId, dark = true),
    shape = airShape(), type = typeScale(),
)

/** 六配色 + 五主题包的静态主题定义（全部静态主题）。 */
val DSH_THEME_STYLES: List<ThemeStyleDef> =
    DshAccents.presets.map { accentThemeStyle(it) } +
        DshThemePacks.builtIns.map { packThemeStyle(it) }
