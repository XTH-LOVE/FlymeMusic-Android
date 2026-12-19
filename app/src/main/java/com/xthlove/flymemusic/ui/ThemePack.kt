package com.xthlove.flymemusic.ui

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.Color
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID
import com.xthlove.flymemusic.data.LEGACY_THEME_STYLE_IDS
import com.xthlove.flymemusic.data.THEME_STYLE_IDS
import com.xthlove.flymemusic.data.USER_THEME_ID_REGEX
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 用户主题包（批次 2）：zip 导入/导出 + schema 1 manifest
 * 严格校验 + extends 继承内置主题覆写 + 安装/删除/分享。
 *
 * ## 包格式（schema 1，作者文档见 docs/theme-pack-schema1.md）
 * zip 内只允许：
 * - `manifest.json`（必需，根目录）
 * - `preview.png|jpg|webp`（可选，预览图）
 * - `assets/<name>.png|jpg|webp`（可选，空状态图等）
 * - `README.md`（可选）
 * manifest 字段：schema/id/name/nameEn/desc/author/version/
 * extends/palette/surfaces/typography/shapes/components/
 * emptyState/preview。除 schema/id/name 外全可选；未知字段、
 * 类型不对、数值越界、枚举不在白名单一律整包拒绝——主题包
 * 是别人给的文件，按不可信输入处理，不做「能解析多少算多少」。
 *
 * ## 安全口径
 * - id 必须 user- 前缀（[USER_THEME_ID_REGEX]），冒充不了内置
 * - extends 只能指向内置主题（空气大圆角/六配色/五主题包；已删五主题自动迁移空气大圆角），
 *   不能继承用户包（无链、无环），动态配色不可继承
 * - zip：条目数/总解压大小/单文件大小全封顶，流式读取计数，
 *   不信条目声明的 size；路径穿越（../、绝对路径、反斜杠、
 *   空段）直接拒绝；重复条目拒绝
 * - 图片：扩展名与魔数必须一致，尺寸/像素封顶，只解 bounds
 *   校验、不全量解码（预览解码在 UI 层采样进行）
 * - 解析出的主题必须过 [validateThemeStyle]（token 完整性 +
 *   对比度下限）才允许预览安装；颜色映射走与内置主题包
 *   相同的对比度钳制，包作者写出多离谱的颜色也钳到达标
 * - 预览阶段只在内存解析，不落盘；用户点「安装」才写
 *   filesDir/theme-packs/<id>/ 资产 + Store manifest 数组
 *
 * 壁纸自定义（用户选图做全局背景）排在后续批次，本批不做：
 * 它与跟随壁纸动态色、全局封面取色三者叠加规则未定，
 * 先把主题包/工作室/图标三条线做扎实。
 */

/** 主题包校验/解析失败：message 是给用户看的人话。 */
class ThemePackException(message: String) : Exception(message)

// ---------------- manifest 模型（部分规格，null = 继承/默认） ----------------

data class ThemePackEmptyState(
    val style: String = "line",
    val title: String? = null,
    val hint: String? = null,
    /** assets/ 下的图片路径（zip 内相对路径），可空。 */
    val image: String? = null,
)

data class ThemePackPalette(
    val seed: Color? = null,
    val seedDark: Color? = null,
    val tintHue: Double? = null,
    val tintChroma: Double? = null,
    val glowOpacity: Double? = null,
    val light: DshColorOverrides = DshColorOverrides(),
    val dark: DshColorOverrides = DshColorOverrides(),
)

data class ThemePackManifest(
    val id: String,
    val name: String,
    val nameEn: String? = null,
    val desc: String = "",
    val author: String? = null,
    val version: String = "1.0.0",
    /** 继承的内置主题 id（dsh-mist/pack-paper…），可空。 */
    val extends: String? = null,
    val palette: ThemePackPalette? = null,
    val surfaces: DshSurfaceSpec? = null,
    val typography: DshTypographySpec? = null,
    val shapes: DshShapeSpec? = null,
    val components: DshComponentSpec? = null,
    val emptyState: ThemePackEmptyState? = null,
    /** preview.png 等预览图路径，可空。 */
    val preview: String? = null,
    /** 原始 manifest JSON（导出/落盘原样保留作者字段）。 */
    val raw: JSONObject,
) {
    fun toJsonString(): String = raw.toString(2)
}

/** 已解析的用户主题：manifest + 生成的主题定义（已过 ThemeGuard）。 */
data class ResolvedUserTheme(
    val manifest: ThemePackManifest,
    val style: ThemeStyleDef,
)

/** zip 解析结果（纯内存，未落盘）：预览用它，安装才写盘。 */
data class ParsedThemePack(
    val manifest: ThemePackManifest,
    val resolved: ResolvedUserTheme,
    /** assets/ 与 preview 图片字节（路径 → 字节）。 */
    val assets: Map<String, ByteArray>,
)

// ---------------- 限额（不可信输入口径） ----------------

object ThemePackLimits {
    const val MAX_ZIP_BYTES = 8 * 1024 * 1024
    const val MAX_ENTRIES = 32
    const val MAX_TOTAL_UNCOMPRESSED = 16 * 1024 * 1024
    const val MAX_MANIFEST_BYTES = 256 * 1024
    const val MAX_IMAGE_BYTES = 4 * 1024 * 1024
    const val MAX_README_BYTES = 64 * 1024
    const val MAX_IMAGE_DIMENSION = 4096
    const val MAX_IMAGE_PIXELS = 16 * 1024 * 1024
    const val MAX_INSTALLED_PACKS = 24
}

private val ASSET_PATH_REGEX =
    Regex("^assets/[a-z0-9][a-z0-9._-]{0,63}\\.(png|jpg|jpeg|webp)$")
private val PREVIEW_PATH_REGEX =
    Regex("^preview\\.(png|jpg|jpeg|webp)$")
private val VERSION_REGEX = Regex("^\\d+\\.\\d+\\.\\d+$")

/** 可被 extends 的内置主题 id（动态配色 seed 不固定，不可继承）。 */
val THEME_PACK_EXTENDABLE_IDS: Set<String> =
    THEME_STYLE_IDS - setOf("dsh-custom", "dsh-wallpaper")

// ---------------- manifest 严格解析 ----------------

private fun fail(msg: String): Nothing = throw ThemePackException(msg)

private fun checkUnknownKeys(obj: JSONObject, allowed: Set<String>, where: String) {
    val it = obj.keys()
    while (it.hasNext()) {
        val k = it.next()
        if (k !in allowed) fail("$where 有不认识的字段「$k」，已拒绝这个主题包")
    }
}

private fun optString(
    obj: JSONObject, key: String, maxLen: Int, where: String,
): String? {
    if (!obj.has(key) || obj.isNull(key)) return null
    val v = obj.opt(key)
    if (v !is String) fail("$where.$key 必须是文字")
    val t = v.trim()
    if (t.length > maxLen) fail("$where.$key 太长（最多 $maxLen 字）")
    if (t.any { it.code < 0x20 || it.code == 0x7F }) {
        fail("$where.$key 含控制字符")
    }
    return t.ifEmpty { null }
}

private fun optDouble(
    obj: JSONObject, key: String, min: Double, max: Double, where: String,
): Double? {
    if (!obj.has(key) || obj.isNull(key)) return null
    val v = obj.opt(key)
    if (v !is Number) fail("$where.$key 必须是数字")
    val d = v.toDouble()
    if (!d.isFinite() || d < min || d > max) {
        fail("$where.$key 超出范围 $min–$max")
    }
    return d
}

private fun optInt(
    obj: JSONObject, key: String, min: Int, max: Int, where: String,
): Int? {
    if (!obj.has(key) || obj.isNull(key)) return null
    val v = obj.opt(key)
    if (v !is Number) fail("$where.$key 必须是整数")
    val d = v.toDouble()
    if (!d.isFinite() || d != Math.floor(d) || d < min || d > max) {
        fail("$where.$key 必须是 $min–$max 的整数")
    }
    return d.toInt()
}

private fun optBool(obj: JSONObject, key: String, where: String): Boolean? {
    if (!obj.has(key) || obj.isNull(key)) return null
    val v = obj.opt(key)
    if (v !is Boolean) fail("$where.$key 必须是 true/false")
    return v
}

private fun optEnum(
    obj: JSONObject, key: String, allowed: Set<String>, where: String,
): String? {
    val v = optString(obj, key, 32, where) ?: return null
    if (v !in allowed) fail("$where.$key 的值「$v」不在允许范围")
    return v
}

private fun optObject(obj: JSONObject, key: String, where: String): JSONObject? {
    if (!obj.has(key) || obj.isNull(key)) return null
    return obj.optJSONObject(key) ?: fail("$where.$key 必须是对象")
}

/** 颜色字符串：#RRGGBB 或 #AARRGGBB，其余格式一律拒绝。 */
fun parseThemePackColor(text: String, where: String): Color {
    val hex = text.trim()
    if (!Regex("^#[0-9a-fA-F]{6}$").matches(hex) &&
        !Regex("^#[0-9a-fA-F]{8}$").matches(hex)
    ) {
        fail("$where 不是 #RRGGBB 颜色")
    }
    val v = hex.substring(1).toLong(16)
    return if (hex.length == 7) {
        Color(0xFF000000L or v)
    } else {
        Color(v)
    }
}

/** Color → #AARRGGBB（工作室保存/导出用）。 */
fun themePackColorHex(color: Color): String {
    fun ch(f: Float) = (f.coerceIn(0f, 1f) * 255).toInt()
    return "#%02X%02X%02X%02X".format(
        ch(color.alpha), ch(color.red), ch(color.green), ch(color.blue),
    )
}

private val OVERRIDE_FIELDS = listOf(
    "backdropTop", "backdropBottom", "glowPrimary", "glowSecondary",
    "surface", "onSurface", "onSurfaceVariant", "outline",
    "outlineVariant", "primary", "onPrimary", "primaryContainer",
    "onPrimaryContainer", "userBubble", "onUserBubble",
    "assistantBubble", "onAssistantBubble", "codeWellBg",
    "codeWellHeader", "codeWellFg", "codeWellBorder", "link",
    "heading", "rule", "userBubbleBorder", "assistantBorder",
    "composerFill", "composerBorder", "sendButton", "onSendButton",
    "inlineCodeBg", "inlineCodeFg", "patternInk", "cardFill",
    "chromeFill", "sheetFill", "hairline", "textTertiary",
    "success", "warning", "danger", "info", "syntaxKeyword",
    "syntaxString", "syntaxNumber", "syntaxComment",
    "syntaxFunction", "syntaxType",
)

private fun parseOverrides(obj: JSONObject?, where: String): DshColorOverrides {
    if (obj == null) return DshColorOverrides()
    checkUnknownKeys(obj, OVERRIDE_FIELDS.toSet(), where)
    fun c(key: String): Color? =
        optString(obj, key, 9, where)?.let { parseThemePackColor(it, "$where.$key") }
    return DshColorOverrides(
        backdropTop = c("backdropTop"), backdropBottom = c("backdropBottom"),
        glowPrimary = c("glowPrimary"), glowSecondary = c("glowSecondary"),
        surface = c("surface"), onSurface = c("onSurface"),
        onSurfaceVariant = c("onSurfaceVariant"), outline = c("outline"),
        outlineVariant = c("outlineVariant"), primary = c("primary"),
        onPrimary = c("onPrimary"), primaryContainer = c("primaryContainer"),
        onPrimaryContainer = c("onPrimaryContainer"),
        userBubble = c("userBubble"), onUserBubble = c("onUserBubble"),
        assistantBubble = c("assistantBubble"),
        onAssistantBubble = c("onAssistantBubble"),
        codeWellBg = c("codeWellBg"), codeWellHeader = c("codeWellHeader"),
        codeWellFg = c("codeWellFg"), codeWellBorder = c("codeWellBorder"),
        link = c("link"), heading = c("heading"), rule = c("rule"),
        userBubbleBorder = c("userBubbleBorder"),
        assistantBorder = c("assistantBorder"),
        composerFill = c("composerFill"), composerBorder = c("composerBorder"),
        sendButton = c("sendButton"), onSendButton = c("onSendButton"),
        inlineCodeBg = c("inlineCodeBg"), inlineCodeFg = c("inlineCodeFg"),
        patternInk = c("patternInk"), cardFill = c("cardFill"),
        chromeFill = c("chromeFill"), sheetFill = c("sheetFill"),
        hairline = c("hairline"), textTertiary = c("textTertiary"),
        success = c("success"), warning = c("warning"),
        danger = c("danger"), info = c("info"),
        syntaxKeyword = c("syntaxKeyword"), syntaxString = c("syntaxString"),
        syntaxNumber = c("syntaxNumber"), syntaxComment = c("syntaxComment"),
        syntaxFunction = c("syntaxFunction"), syntaxType = c("syntaxType"),
    )
}

/** 覆写合并：over 非空字段盖 base（extends 继承口径）。 */
private fun mergeOverrides(
    base: DshColorOverrides, over: DshColorOverrides,
): DshColorOverrides = DshColorOverrides(
    backdropTop = over.backdropTop ?: base.backdropTop,
    backdropBottom = over.backdropBottom ?: base.backdropBottom,
    glowPrimary = over.glowPrimary ?: base.glowPrimary,
    glowSecondary = over.glowSecondary ?: base.glowSecondary,
    surface = over.surface ?: base.surface,
    onSurface = over.onSurface ?: base.onSurface,
    onSurfaceVariant = over.onSurfaceVariant ?: base.onSurfaceVariant,
    outline = over.outline ?: base.outline,
    outlineVariant = over.outlineVariant ?: base.outlineVariant,
    primary = over.primary ?: base.primary,
    onPrimary = over.onPrimary ?: base.onPrimary,
    primaryContainer = over.primaryContainer ?: base.primaryContainer,
    onPrimaryContainer = over.onPrimaryContainer ?: base.onPrimaryContainer,
    userBubble = over.userBubble ?: base.userBubble,
    onUserBubble = over.onUserBubble ?: base.onUserBubble,
    assistantBubble = over.assistantBubble ?: base.assistantBubble,
    onAssistantBubble = over.onAssistantBubble ?: base.onAssistantBubble,
    codeWellBg = over.codeWellBg ?: base.codeWellBg,
    codeWellHeader = over.codeWellHeader ?: base.codeWellHeader,
    codeWellFg = over.codeWellFg ?: base.codeWellFg,
    codeWellBorder = over.codeWellBorder ?: base.codeWellBorder,
    link = over.link ?: base.link,
    heading = over.heading ?: base.heading,
    rule = over.rule ?: base.rule,
    userBubbleBorder = over.userBubbleBorder ?: base.userBubbleBorder,
    assistantBorder = over.assistantBorder ?: base.assistantBorder,
    composerFill = over.composerFill ?: base.composerFill,
    composerBorder = over.composerBorder ?: base.composerBorder,
    sendButton = over.sendButton ?: base.sendButton,
    onSendButton = over.onSendButton ?: base.onSendButton,
    inlineCodeBg = over.inlineCodeBg ?: base.inlineCodeBg,
    inlineCodeFg = over.inlineCodeFg ?: base.inlineCodeFg,
    patternInk = over.patternInk ?: base.patternInk,
    cardFill = over.cardFill ?: base.cardFill,
    chromeFill = over.chromeFill ?: base.chromeFill,
    sheetFill = over.sheetFill ?: base.sheetFill,
    hairline = over.hairline ?: base.hairline,
    textTertiary = over.textTertiary ?: base.textTertiary,
    success = over.success ?: base.success,
    warning = over.warning ?: base.warning,
    danger = over.danger ?: base.danger,
    info = over.info ?: base.info,
    syntaxKeyword = over.syntaxKeyword ?: base.syntaxKeyword,
    syntaxString = over.syntaxString ?: base.syntaxString,
    syntaxNumber = over.syntaxNumber ?: base.syntaxNumber,
    syntaxComment = over.syntaxComment ?: base.syntaxComment,
    syntaxFunction = over.syntaxFunction ?: base.syntaxFunction,
    syntaxType = over.syntaxType ?: base.syntaxType,
)

private fun parsePalette(obj: JSONObject?): ThemePackPalette? {
    if (obj == null) return null
    checkUnknownKeys(
        obj,
        setOf("seed", "seedDark", "tintHue", "tintChroma", "glowOpacity", "light", "dark"),
        "palette",
    )
    return ThemePackPalette(
        seed = optString(obj, "seed", 9, "palette")
            ?.let { parseThemePackColor(it, "palette.seed") },
        seedDark = optString(obj, "seedDark", 9, "palette")
            ?.let { parseThemePackColor(it, "palette.seedDark") },
        tintHue = optDouble(obj, "tintHue", 0.0, 360.0, "palette"),
        tintChroma = optDouble(obj, "tintChroma", 0.0, 1.5, "palette"),
        glowOpacity = optDouble(obj, "glowOpacity", 0.0, 1.0, "palette"),
        light = parseOverrides(optObject(obj, "light", "palette"), "palette.light"),
        dark = parseOverrides(optObject(obj, "dark", "palette"), "palette.dark"),
    )
}

private fun parseSurfaces(obj: JSONObject?, base: DshSurfaceSpec): DshSurfaceSpec? {
    if (obj == null) return null
    checkUnknownKeys(
        obj,
        setOf(
            "preset", "chromeBlur", "sheetBlur", "cardOpacity",
            "pillOpacity", "hairlineWidth", "rimOpacity",
            "shadowOpacity", "pattern", "patternOpacity",
            "patternScale", "glowLayout", "backdropGradient",
        ),
        "surfaces",
    )
    return base.copy(
        preset = optEnum(
            obj, "preset",
            setOf("glass", "paper", "outlined", "elevated", "minimal"),
            "surfaces",
        ) ?: base.preset,
        chromeBlur = optDouble(obj, "chromeBlur", 0.0, 64.0, "surfaces")
            ?: base.chromeBlur,
        sheetBlur = optDouble(obj, "sheetBlur", 0.0, 64.0, "surfaces")
            ?: base.sheetBlur,
        cardOpacity = optDouble(obj, "cardOpacity", 0.0, 1.0, "surfaces")
            ?: base.cardOpacity,
        pillOpacity = optDouble(obj, "pillOpacity", 0.0, 1.0, "surfaces")
            ?: base.pillOpacity,
        hairlineWidth = optDouble(obj, "hairlineWidth", 0.0, 4.0, "surfaces")
            ?: base.hairlineWidth,
        rimOpacity = optDouble(obj, "rimOpacity", 0.0, 1.0, "surfaces")
            ?: base.rimOpacity,
        shadowOpacity = optDouble(obj, "shadowOpacity", 0.0, 1.0, "surfaces")
            ?: base.shadowOpacity,
        pattern = optEnum(
            obj, "pattern",
            setOf("none", "grain", "waves", "grid", "dots"), "surfaces",
        ) ?: base.pattern,
        patternOpacity = optDouble(obj, "patternOpacity", 0.0, 1.0, "surfaces")
            ?: base.patternOpacity,
        patternScale = optDouble(obj, "patternScale", 0.25, 4.0, "surfaces")
            ?: base.patternScale,
        glowLayout = optEnum(
            obj, "glowLayout", setOf("corners", "center", "top"), "surfaces",
        ) ?: base.glowLayout,
        backdropGradient = optEnum(
            obj, "backdropGradient",
            setOf("vertical", "radial", "diagonal", "none"), "surfaces",
        ) ?: base.backdropGradient,
    )
}

private fun parseTypography(
    obj: JSONObject?, base: DshTypographySpec,
): DshTypographySpec? {
    if (obj == null) return null
    checkUnknownKeys(
        obj,
        setOf(
            "uiFont", "readingFont", "headingFont", "codeFont",
            "readingScale", "readingLineHeight", "headingScale",
            "readingLetterSpacing", "headingLetterSpacing",
            "headingWeight", "codeScale",
        ),
        "typography",
    )
    val fonts = setOf("system", "serif", "mono", "JetBrainsMono", "monospace")
    return base.copy(
        uiFont = optEnum(obj, "uiFont", fonts, "typography") ?: base.uiFont,
        readingFont = optEnum(obj, "readingFont", fonts, "typography")
            ?: base.readingFont,
        headingFont = optEnum(obj, "headingFont", fonts, "typography")
            ?: base.headingFont,
        codeFont = optEnum(obj, "codeFont", fonts, "typography")
            ?: base.codeFont,
        readingScale = optDouble(obj, "readingScale", 0.8, 1.4, "typography")
            ?: base.readingScale,
        readingLineHeight = optDouble(
            obj, "readingLineHeight", 1.2, 2.2, "typography",
        ) ?: base.readingLineHeight,
        headingScale = optDouble(obj, "headingScale", 0.8, 1.4, "typography")
            ?: base.headingScale,
        readingLetterSpacing = optDouble(
            obj, "readingLetterSpacing", -1.0, 4.0, "typography",
        ) ?: base.readingLetterSpacing,
        headingLetterSpacing = optDouble(
            obj, "headingLetterSpacing", -1.0, 4.0, "typography",
        ) ?: base.headingLetterSpacing,
        headingWeight = optInt(obj, "headingWeight", 100, 900, "typography")
            ?: base.headingWeight,
        codeScale = optDouble(obj, "codeScale", 0.8, 1.4, "typography")
            ?: base.codeScale,
    )
}

private fun parseShapes(obj: JSONObject?, base: DshShapeSpec): DshShapeSpec? {
    if (obj == null) return null
    checkUnknownKeys(
        obj,
        setOf(
            "cornerScale", "borderWidth", "turnGap", "inTurnGap",
            "gutter", "cornerStyle", "bubbleCorners", "bubbleRadius",
            "cardRadius", "codeRadius", "composerRadius", "bubblePadH",
            "bubblePadV", "bubbleMaxWidth",
        ),
        "shapes",
    )
    return base.copy(
        cornerScale = optDouble(obj, "cornerScale", 0.3, 1.8, "shapes")
            ?: base.cornerScale,
        borderWidth = optDouble(obj, "borderWidth", 0.0, 4.0, "shapes")
            ?: base.borderWidth,
        turnGap = optDouble(obj, "turnGap", 0.0, 64.0, "shapes")
            ?: base.turnGap,
        inTurnGap = optDouble(obj, "inTurnGap", 0.0, 32.0, "shapes")
            ?: base.inTurnGap,
        gutter = optDouble(obj, "gutter", 0.0, 48.0, "shapes") ?: base.gutter,
        cornerStyle = optEnum(
            obj, "cornerStyle", setOf("squircle", "round", "bevel"), "shapes",
        ) ?: base.cornerStyle,
        bubbleCorners = optEnum(
            obj, "bubbleCorners", setOf("uniform", "leaf", "tail"), "shapes",
        ) ?: base.bubbleCorners,
        bubbleRadius = optDouble(obj, "bubbleRadius", 0.0, 64.0, "shapes")
            ?: base.bubbleRadius,
        cardRadius = optDouble(obj, "cardRadius", 0.0, 64.0, "shapes")
            ?: base.cardRadius,
        codeRadius = optDouble(obj, "codeRadius", 0.0, 64.0, "shapes")
            ?: base.codeRadius,
        composerRadius = optDouble(obj, "composerRadius", 0.0, 64.0, "shapes")
            ?: base.composerRadius,
        bubblePadH = optDouble(obj, "bubblePadH", 0.0, 48.0, "shapes")
            ?: base.bubblePadH,
        bubblePadV = optDouble(obj, "bubblePadV", 0.0, 48.0, "shapes")
            ?: base.bubblePadV,
        bubbleMaxWidth = optDouble(obj, "bubbleMaxWidth", 0.5, 1.0, "shapes")
            ?: base.bubbleMaxWidth,
    )
}

private fun parseComponents(
    obj: JSONObject?, base: DshComponentSpec,
): DshComponentSpec? {
    if (obj == null) return null
    checkUnknownKeys(
        obj,
        setOf(
            "headerStyle", "composerStyle", "sendButtonStyle",
            "sendButtonShape", "userBubbleStyle", "assistantStyle",
            "useReadingFontForReply", "suggestionCardStyle",
            "codeBlockStyle", "codeHeaderStyle", "turnDivider",
            "headingStyle", "headerTitleFont", "bulletStyle",
        ),
        "components",
    )
    return base.copy(
        headerStyle = optEnum(
            obj, "headerStyle",
            setOf("glass", "ghost", "outlined", "minimal"), "components",
        ) ?: base.headerStyle,
        composerStyle = optEnum(
            obj, "composerStyle",
            setOf("floatingGlass", "solidPaper", "outlined"), "components",
        ) ?: base.composerStyle,
        sendButtonStyle = optEnum(
            obj, "sendButtonStyle",
            setOf("primary", "ink", "tonal"), "components",
        ) ?: base.sendButtonStyle,
        sendButtonShape = optEnum(
            obj, "sendButtonShape",
            setOf("circle", "squircle", "square"), "components",
        ) ?: base.sendButtonShape,
        userBubbleStyle = optEnum(
            obj, "userBubbleStyle", setOf("soft", "outlined"), "components",
        ) ?: base.userBubbleStyle,
        assistantStyle = optEnum(
            obj, "assistantStyle",
            setOf("plain", "leftRule", "card", "quote"), "components",
        ) ?: base.assistantStyle,
        useReadingFontForReply = optBool(
            obj, "useReadingFontForReply", "components",
        ) ?: base.useReadingFontForReply,
        suggestionCardStyle = optEnum(
            obj, "suggestionCardStyle",
            setOf("glass", "paper", "outlined"), "components",
        ) ?: base.suggestionCardStyle,
        codeBlockStyle = optEnum(
            obj, "codeBlockStyle",
            setOf("well", "outlined", "card"), "components",
        ) ?: base.codeBlockStyle,
        codeHeaderStyle = optEnum(
            obj, "codeHeaderStyle", setOf("plain"), "components",
        ) ?: base.codeHeaderStyle,
        turnDivider = optEnum(
            obj, "turnDivider",
            setOf("none", "dots", "fade", "dashed", "hairline"), "components",
        ) ?: base.turnDivider,
        headingStyle = optEnum(
            obj, "headingStyle",
            setOf("plain", "underline", "marker", "accent"), "components",
        ) ?: base.headingStyle,
        headerTitleFont = optEnum(
            obj, "headerTitleFont", setOf("ui", "heading", "code"), "components",
        ) ?: base.headerTitleFont,
        bulletStyle = optEnum(
            obj, "bulletStyle",
            setOf("dot", "diamond", "dash", "square"), "components",
        ) ?: base.bulletStyle,
    )
}

private fun parseEmptyState(obj: JSONObject?): ThemePackEmptyState? {
    if (obj == null) return null
    checkUnknownKeys(obj, setOf("style", "title", "hint", "image"), "emptyState")
    val image = optString(obj, "image", 80, "emptyState")
    if (image != null && !ASSET_PATH_REGEX.matches(image)) {
        fail("emptyState.image 必须是 assets/ 下的 png/jpg/webp 路径")
    }
    return ThemePackEmptyState(
        style = optEnum(
            obj, "style",
            setOf("line", "dots", "rings", "wave", "none"), "emptyState",
        ) ?: "line",
        title = optString(obj, "title", 40, "emptyState"),
        hint = optString(obj, "hint", 120, "emptyState"),
        image = image,
    )
}

/**
 * 严格解析 manifest（schema 1）。任何字段非法整包拒绝，
 * 抛 [ThemePackException]（人话原因）。extends 的基底规格
 * 在这里就合并好：manifest.surfaces 等存的是「基底 + 覆写」
 * 的完整规格，解析层不用再判继承。
 */
fun parseThemePackManifest(root: JSONObject): ThemePackManifest {
    checkUnknownKeys(
        root,
        setOf(
            "schema", "id", "name", "nameEn", "desc", "author",
            "version", "extends", "palette", "surfaces",
            "typography", "shapes", "components", "emptyState",
            "preview",
        ),
        "manifest",
    )
    val schema = optInt(root, "schema", 1, 1, "manifest")
        ?: fail("manifest 缺少 schema（应为 1）")
    if (schema != 1) fail("不支持的主题包 schema：$schema")
    val id = optString(root, "id", 53, "manifest")
        ?: fail("manifest 缺少 id")
    if (!USER_THEME_ID_REGEX.matches(id)) {
        fail("主题包 id 必须是 user- 开头的小写字母/数字/连字符")
    }
    val name = optString(root, "name", 40, "manifest")
        ?: fail("manifest 缺少 name")
    val version = optString(root, "version", 16, "manifest") ?: "1.0.0"
    if (!VERSION_REGEX.matches(version)) fail("version 必须是 x.y.z 格式")
    // 继承已删自有五主题的旧包迁移到默认空气大圆角，不整包拒绝
    val extends = optString(root, "extends", 40, "manifest")
        ?.let { if (it in LEGACY_THEME_STYLE_IDS) DEFAULT_THEME_STYLE_ID else it }
    if (extends != null && extends !in THEME_PACK_EXTENDABLE_IDS) {
        fail("extends 只能继承内置主题（$extends 不可继承）")
    }
    val preview = optString(root, "preview", 32, "manifest")
    if (preview != null && !PREVIEW_PATH_REGEX.matches(preview)) {
        fail("preview 必须是根目录的 preview.png/jpg/webp")
    }
    val basePack = extends?.let { DshThemePacks.byThemeId(it) }
    return ThemePackManifest(
        id = id,
        name = name,
        nameEn = optString(root, "nameEn", 60, "manifest"),
        desc = optString(root, "desc", 160, "manifest") ?: "",
        author = optString(root, "author", 60, "manifest"),
        version = version,
        extends = extends,
        palette = parsePalette(optObject(root, "palette", "manifest")),
        surfaces = parseSurfaces(
            optObject(root, "surfaces", "manifest"),
            basePack?.surfaces ?: DshSurfaceSpec(),
        ),
        typography = parseTypography(
            optObject(root, "typography", "manifest"),
            basePack?.typography ?: DshTypographySpec(),
        ),
        shapes = parseShapes(
            optObject(root, "shapes", "manifest"),
            basePack?.shapes ?: DshShapeSpec(),
        ),
        components = parseComponents(
            optObject(root, "components", "manifest"),
            basePack?.components ?: DshComponentSpec(),
        ),
        emptyState = parseEmptyState(optObject(root, "emptyState", "manifest")),
        preview = preview,
        raw = root,
    )
}

// ---------------- extends 解析 → ThemeStyleDef ----------------

/**
 * 把 manifest 解析成可渲染主题（过 ThemeGuard 校验）。
 *
 * 继承口径：
 * - extends 五主题包：基底包全部规格为底，palette 覆写
 *   字段级合并（seed/tint/glow 与明暗覆写逐字段盖），
 *   surfaces/typography/shapes/components 同理
 * - extends 六配色：配色为底；palette 给了 seed 就换 seed
 *   重新推导，没给就沿用原配色色阶 + 覆写
 * - 无 extends：seed 缺省雾蓝，规格走默认
 * 形状/字阶：manifest 给了 shapes/typography 用规格生成，
 * 没给且继承配色时沿用基底形状字阶。
 */
fun resolveThemePack(manifest: ThemePackManifest): ResolvedUserTheme {
    val basePack = manifest.extends?.let { DshThemePacks.byThemeId(it) }
    val baseAccent = manifest.extends?.let { DshAccents.byThemeId(it) }
    val baseStyle = manifest.extends?.let { ext ->
        THEME_STYLES.firstOrNull { it.id == ext }
    }
    val palette = manifest.palette
    val seed = palette?.seed ?: basePack?.seed ?: baseAccent?.seed
        ?: baseStyle?.light?.emerald ?: DshAccents.mist.seed
    val resolvedPack = DshThemePack(
        originalId = manifest.id,
        name = manifest.name,
        nameEn = manifest.nameEn ?: manifest.name,
        desc = manifest.desc,
        seed = seed,
        seedDark = palette?.seedDark ?: basePack?.seedDark,
        tintHue = palette?.tintHue ?: basePack?.tintHue
            ?: baseAccent?.tintHue,
        tintChroma = palette?.tintChroma ?: basePack?.tintChroma
            ?: baseAccent?.tintChroma ?: 0.8,
        glowOpacity = palette?.glowOpacity ?: basePack?.glowOpacity ?: 1.0,
        light = mergeOverrides(
            basePack?.light ?: DshColorOverrides(),
            palette?.light ?: DshColorOverrides(),
        ),
        dark = mergeOverrides(
            basePack?.dark ?: DshColorOverrides(),
            palette?.dark ?: DshColorOverrides(),
        ),
        surfaces = manifest.surfaces ?: basePack?.surfaces ?: DshSurfaceSpec(),
        typography = manifest.typography ?: basePack?.typography
            ?: DshTypographySpec(),
        shapes = manifest.shapes ?: basePack?.shapes ?: DshShapeSpec(),
        components = manifest.components ?: basePack?.components
            ?: DshComponentSpec(),
    )
    val desc = manifest.desc.ifBlank { "用户主题包" }
    val style = if (basePack != null || baseStyle == null) {
        // 主题包基底或无基底：与内置主题包同一条生成路
        packThemeStyleAs(resolvedPack, manifest.id, manifest.name, desc)
    } else {
        // 六配色基底
        val flat = resolvedPack.surfaces.preset == "paper" ||
            resolvedPack.surfaces.preset == "outlined" ||
            (manifest.surfaces == null && baseStyle.light.flat)
        val light: FlymeColors
        val dark: FlymeColors
        if (palette == null) {
            light = baseStyle.light.copy(styleId = manifest.id)
            dark = baseStyle.dark.copy(styleId = manifest.id)
        } else {
            val accent = when {
                palette.seed != null -> DshAccent.derive(
                    palette.seed, id = manifest.id, label = manifest.name,
                )
                baseAccent != null -> baseAccent
                else -> DshAccent.derive(
                    seed, id = manifest.id, label = manifest.name,
                )
            }.let { a ->
                a.copy(
                    tintHue = palette.tintHue ?: a.tintHue,
                    tintChroma = palette.tintChroma ?: a.tintChroma,
                    seedDark = palette.seedDark ?: a.seedDark,
                )
            }
            light = accent.toFlymeColors(
                manifest.id, dark = false, overrides = resolvedPack.light,
                glowOpacity = resolvedPack.glowOpacity, flat = flat,
            )
            dark = accent.toFlymeColors(
                manifest.id, dark = true, overrides = resolvedPack.dark,
                glowOpacity = resolvedPack.glowOpacity, flat = flat,
            )
        }
        ThemeStyleDef(
            id = manifest.id, name = manifest.name, desc = desc,
            forcedDark = false, light = light, dark = dark,
            shape = if (manifest.shapes != null) {
                packShape(resolvedPack)
            } else {
                baseStyle.shape
            },
            type = if (manifest.typography != null) {
                packType(resolvedPack)
            } else {
                baseStyle.type
            },
        )
    }
    validateThemeStyle(style)?.let {
        fail("这套主题没通过安全校验（$it），已拒绝")
    }
    return ResolvedUserTheme(manifest, style)
}

// ---------------- 已安装注册表 ----------------

/**
 * 已安装用户主题注册表：Store.userThemePacksJson 的内存镜像，
 * 供 themeStyleById（无 Context 的纯函数）解析 user- id。
 * FlymeTheme 组合时先 [sync] 再解析；安装/删除/工作室保存
 * 后也立即 sync。非法条目（备份导入的坏值等）逐条丢弃，
 * 不拖垮整表；当前选中的包被丢弃时渲染层回落默认空气大圆角。
 */
object UserThemeRegistry {
    @Volatile
    private var themes: Map<String, ResolvedUserTheme> = emptyMap()

    @Volatile
    private var lastJsonHash: Int = 0

    @Synchronized
    fun sync(json: String): List<ResolvedUserTheme> {
        val hash = json.length * 31 + json.hashCode()
        if (hash == lastJsonHash) return themes.values.toList()
        lastJsonHash = hash
        val out = LinkedHashMap<String, ResolvedUserTheme>()
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until minOf(arr.length(), ThemePackLimits.MAX_INSTALLED_PACKS)) {
                val obj = arr.optJSONObject(i) ?: continue
                runCatching {
                    val resolved = resolveThemePack(parseThemePackManifest(obj))
                    out[resolved.manifest.id] = resolved
                }
            }
        }
        themes = out
        return out.values.toList()
    }

    fun style(id: String): ThemeStyleDef? = themes[id]?.style

    fun resolved(id: String): ResolvedUserTheme? = themes[id]

    fun all(): List<ResolvedUserTheme> = themes.values.toList()

    fun emptyState(id: String): ThemePackEmptyState? =
        themes[id]?.manifest?.emptyState
}

// ---------------- zip 解析（纯内存，预览不落盘） ----------------

private fun checkEntryName(name: String) {
    if (name.isEmpty() || name.startsWith("/") || name.contains('\\') ||
        name.any { it.code < 0x20 || it.code == 0x7F }
    ) {
        fail("主题包里有非法路径「$name」，已拒绝")
    }
    val segments = name.removeSuffix("/").split("/")
    if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
        fail("主题包里有路径穿越「$name」，已拒绝")
    }
    if (segments.size > 2) fail("主题包目录太深「$name」，已拒绝")
}

private fun imageKind(bytes: ByteArray): String? {
    fun starts(vararg b: Int): Boolean =
        bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
    return when {
        starts(0x89, 0x50, 0x4E, 0x47) -> "png"
        starts(0xFF, 0xD8, 0xFF) -> "jpg"
        bytes.size >= 12 &&
            String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp"
        else -> null
    }
}

private fun validateImage(name: String, bytes: ByteArray) {
    val ext = name.substringAfterLast('.').lowercase()
        .let { if (it == "jpeg") "jpg" else it }
    val kind = imageKind(bytes)
        ?: fail("「$name」不是 png/jpg/webp 图片，已拒绝")
    if (kind != ext) fail("「$name」扩展名与图片内容不一致，已拒绝")
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    val w = opts.outWidth
    val h = opts.outHeight
    if (w < 16 || h < 16 || w > ThemePackLimits.MAX_IMAGE_DIMENSION ||
        h > ThemePackLimits.MAX_IMAGE_DIMENSION ||
        w.toLong() * h > ThemePackLimits.MAX_IMAGE_PIXELS
    ) {
        fail("「$name」图片尺寸异常（${w}×${h}），已拒绝")
    }
}

/**
 * 解析主题包 zip（纯内存）：条目白名单 + 大小封顶 + 路径
 * 穿越拒绝 + 图片魔数/尺寸校验 + manifest 严格解析 +
 * extends 解析 + ThemeGuard 校验。任一步失败整包拒绝。
 * 调用方负责先把文件读入并封顶 [ThemePackLimits.MAX_ZIP_BYTES]。
 */
fun parseThemePackZip(bytes: ByteArray): ParsedThemePack {
    if (bytes.size > ThemePackLimits.MAX_ZIP_BYTES) {
        fail("主题包文件太大（上限 8MB），已拒绝")
    }
    if (bytes.size < 4 || bytes[0] != 'P'.code.toByte() ||
        bytes[1] != 'K'.code.toByte()
    ) {
        fail("这不是 zip 主题包文件")
    }
    val assets = LinkedHashMap<String, ByteArray>()
    var manifestBytes: ByteArray? = null
    var entryCount = 0
    var total = 0L
    val seen = HashSet<String>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            entryCount++
            if (entryCount > ThemePackLimits.MAX_ENTRIES) {
                fail("主题包文件太多（上限 ${ThemePackLimits.MAX_ENTRIES} 个），已拒绝")
            }
            val name = entry.name
            checkEntryName(name)
            if (!seen.add(name)) fail("主题包里有重复文件「$name」，已拒绝")
            if (entry.isDirectory) {
                if (name != "assets/") fail("主题包里有不允许的目录「$name」")
                continue
            }
            val cap = when {
                name == "manifest.json" -> ThemePackLimits.MAX_MANIFEST_BYTES
                name == "README.md" -> ThemePackLimits.MAX_README_BYTES
                PREVIEW_PATH_REGEX.matches(name) ||
                    ASSET_PATH_REGEX.matches(name) ->
                    ThemePackLimits.MAX_IMAGE_BYTES
                else -> fail("主题包里有不允许的文件「$name」，已拒绝")
            }
            // 流式计数读取：不信条目声明 size，超限立即停
            val out = ByteArrayOutputStream()
            val buf = ByteArray(32 * 1024)
            var readTotal = 0L
            while (true) {
                val n = zip.read(buf)
                if (n < 0) break
                readTotal += n
                total += n
                if (readTotal > cap) fail("「$name」太大了，已拒绝这个主题包")
                if (total > ThemePackLimits.MAX_TOTAL_UNCOMPRESSED) {
                    fail("主题包解压后太大，已拒绝")
                }
                out.write(buf, 0, n)
            }
            val data = out.toByteArray()
            when {
                name == "manifest.json" -> manifestBytes = data
                name == "README.md" -> Unit // 只验大小，不使用
                else -> {
                    validateImage(name, data)
                    assets[name] = data
                }
            }
        }
    }
    val manifestData = manifestBytes
        ?: fail("主题包缺少 manifest.json，已拒绝")
    val root = try {
        JSONObject(String(manifestData, Charsets.UTF_8))
    } catch (e: Exception) {
        fail("manifest.json 不是合法 JSON，已拒绝")
    }
    val manifest = parseThemePackManifest(root)
    // manifest 引用的图片必须真的在包里（预览所见即安装所得）
    manifest.preview?.let {
        if (it !in assets) fail("manifest 引用的预览图 $it 不在包里，已拒绝")
    }
    manifest.emptyState?.image?.let {
        if (it !in assets) fail("manifest 引用的空状态图 $it 不在包里，已拒绝")
    }
    return ParsedThemePack(manifest, resolveThemePack(manifest), assets)
}

// ---------------- 安装 / 删除 / 导出 ----------------

object ThemePackIo {

    private fun packsDir(context: Context): File =
        File(context.filesDir, "theme-packs")

    fun packDir(context: Context, id: String): File =
        File(packsDir(context), id)

    /**
     * 已安装资产文件（空状态图等）：路径再验一遍白名单 +
     * canonical 前缀，防 manifest 被篡改后读到包外文件。
     */
    fun assetFile(context: Context, id: String, path: String): File? {
        if (!USER_THEME_ID_REGEX.matches(id)) return null
        if (!ASSET_PATH_REGEX.matches(path) &&
            !PREVIEW_PATH_REGEX.matches(path)
        ) {
            return null
        }
        val dir = packDir(context, id)
        val file = File(dir, path)
        val canonicalDir = runCatching { dir.canonicalPath }.getOrNull()
            ?: return null
        val canonicalFile = runCatching { file.canonicalPath }.getOrNull()
            ?: return null
        if (!canonicalFile.startsWith(canonicalDir + File.separator)) {
            return null
        }
        return file.takeIf { it.isFile }
    }

    /**
     * 安装（或覆盖更新同 id 包）：资产先写临时目录再整体
     * 换入，manifest 最后写 Store——任一步失败旧包保持原样。
     * 返回 true = 覆盖了已有同 id 包。
     */
    fun install(
        context: Context, store: Store, parsed: ParsedThemePack,
    ): Boolean {
        val manifest = parsed.manifest
        // 安装前再过一遍 ThemeGuard（预览与安装之间不留缝）
        validateThemeStyle(parsed.resolved.style)?.let {
            fail("这套主题没通过安全校验（$it），已拒绝安装")
        }
        val existing = readManifestArray(store)
        val replaced = existing.any { it.optString("id") == manifest.id }
        if (!replaced && existing.size >= ThemePackLimits.MAX_INSTALLED_PACKS) {
            fail("已安装的主题包太多了（上限 ${ThemePackLimits.MAX_INSTALLED_PACKS} 个），先删几个再装")
        }
        val dir = packDir(context, manifest.id)
        val tmp = File(packsDir(context), manifest.id + ".tmp")
        tmp.deleteRecursively()
        try {
            for ((path, data) in parsed.assets) {
                val target = File(tmp, path)
                target.parentFile?.mkdirs()
                target.writeBytes(data)
            }
            dir.deleteRecursively()
            if (parsed.assets.isNotEmpty()) {
                tmp.renameTo(dir)
            } else {
                tmp.deleteRecursively()
            }
        } catch (e: Exception) {
            tmp.deleteRecursively()
            if (e is ThemePackException) throw e
            fail("主题包写入失败，已取消安装")
        }
        val next = existing.filter { it.optString("id") != manifest.id } +
            manifest.raw
        writeManifestArray(store, next)
        UserThemeRegistry.sync(store.userThemePacksJson)
        return replaced
    }

    /** 工作室保存：只有 manifest、没有资产文件的安装。 */
    fun installManifest(
        context: Context, store: Store, manifest: ThemePackManifest,
    ): Boolean = install(
        context, store,
        ParsedThemePack(manifest, resolveThemePack(manifest), emptyMap()),
    )

    /** 删除用户主题包（资产目录 + manifest 条目）。 */
    fun delete(context: Context, store: Store, id: String) {
        if (!USER_THEME_ID_REGEX.matches(id)) return
        packDir(context, id).deleteRecursively()
        writeManifestArray(
            store,
            readManifestArray(store).filter { it.optString("id") != id },
        )
        UserThemeRegistry.sync(store.userThemePacksJson)
    }

    /**
     * 导出 zip 字节（manifest + 已安装资产）：分享/存文件共用。
     * 资产只收白名单路径且过大小封顶，导出包能被本机重新导入。
     */
    fun exportZip(context: Context, manifest: ThemePackManifest): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toJsonString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            val dir = packDir(context, manifest.id)
            val paths = listOfNotNull(
                manifest.preview, manifest.emptyState?.image,
            ).distinct()
            for (path in paths) {
                val file = assetFile(context, manifest.id, path) ?: continue
                if (file.length() > ThemePackLimits.MAX_IMAGE_BYTES) continue
                zip.putNextEntry(ZipEntry(path))
                zip.write(file.readBytes())
                zip.closeEntry()
            }
            // 其余 assets 一并带走（作者可能放了多张图）
            val assetsDir = File(dir, "assets")
            assetsDir.listFiles()?.sortedBy { it.name }?.forEach { file ->
                val path = "assets/" + file.name
                if (path in paths || !ASSET_PATH_REGEX.matches(path)) {
                    return@forEach
                }
                if (file.length() > ThemePackLimits.MAX_IMAGE_BYTES) {
                    return@forEach
                }
                zip.putNextEntry(ZipEntry(path))
                zip.write(file.readBytes())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun readManifestArray(store: Store): List<JSONObject> {
        val arr = runCatching { JSONArray(store.userThemePacksJson) }
            .getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    private fun writeManifestArray(store: Store, items: List<JSONObject>) {
        val arr = JSONArray()
        items.take(ThemePackLimits.MAX_INSTALLED_PACKS)
            .forEach { arr.put(it) }
        store.userThemePacksJson = arr.toString()
    }
}
