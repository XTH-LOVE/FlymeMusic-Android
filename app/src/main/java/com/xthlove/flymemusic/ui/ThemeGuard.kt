package com.xthlove.flymemusic.ui

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.isSpecified
import com.xthlove.flymemusic.data.Store

/**
 * 主题安全网（闪退自愈）：三层防线，任一层兜住都不至于进不来。
 *
 * 1. 切换前校验 [validateThemeStyle]：目标主题 token 不完整/非法
 *    直接拒绝切换、不落盘（见 ThemeStylePage.selectTheme）；
 *    FlymeTheme 组合时再验一遍，不合格回落默认空气大圆角主题。
 * 2. 启动标记：每次冷启动先同步写「启动中」标记（独立
 *    SharedPreferences + commit，不走 Store 的 300ms 合并写，
 *    崩溃也吞不掉），成功进主页后清除。若下次启动发现标记
 *    还在，说明上次没活着走到主页（崩溃/被杀在启动期），
 *    判定崩溃循环：主题落盘回默认空气、本次启动进安全模式。
 *    正常切后台走 onStop 清标记，不误判；配置变化重建
 *    （savedInstanceState 非空）不做判定。
 * 3. 崩溃日志关联：上次崩溃堆栈带主题帧（CrashLog 写入时
 *    打标，或旧版本遗留日志文本命中主题关键词）且尚未处理过，
 *    同样回默认主题 + 安全模式——覆盖「进主页后切主题当场崩」
 *    这种启动标记已清除的场景，第一次重启就自愈，不用再崩一次。
 *
 * 安全模式取舍：只覆盖本次启动的生效值（默认空气大圆角主题、动效
 * 强度归 0、关全局封面取色/OLED/日升日落、跳过开屏），不改
 * 用户存下来的动效/取色等设置，下次正常启动自动恢复；唯一
 * 落盘改动是主题回空气——不落盘的话下次启动还会踩同一套
 * 主题，循环断不了。用户进设置重新选主题即恢复正常使用。
 */
object ThemeGuard {

    /** 本次启动是否安全模式（进程级，重启即重新判定）。 */
    @Volatile
    var safeMode: Boolean = false
        private set

    /**
     * 自愈提示（人话）：AppRoot 主页顶部横幅展示，用户点掉后
     * 清除。本次启动内只生成一次。
     */
    @Volatile
    var recoveryNotice: String? = null
        private set

    fun dismissRecoveryNotice() {
        recoveryNotice = null
    }

    private const val PREFS = "theme-guard"
    private const val KEY_STARTING = "launchStartingAt"
    private const val KEY_FAILURES = "consecutiveFailedLaunches"
    private const val KEY_THEME_CRASH_PENDING = "themeCrashPending"
    private const val KEY_HANDLED_CRASH = "handledCrashFingerprint"

    /** 崩溃堆栈里出现这些帧/词，判定与主题相关。 */
    private val THEME_CRASH_MARKERS = listOf(
        "ThemeStylePage", "ThemeStyles", "FlymeTheme", "ThemeGuard",
        "ThemeEngine", "ThemePresetsDsh", "DshAccent", "NeutralTones",
        "AirBackground", "LocalFlyme", "FlymeTokens", "FlymeType",
        "themeStyleById", "validateThemeStyle", "SplashCover",
        "ThemePack", "UserThemeRegistry", "ThemeStudio",
        "LauncherIcon", "resolveThemePack",
    )

    fun isThemeRelatedCrash(text: String): Boolean =
        THEME_CRASH_MARKERS.any { text.contains(it) }

    /**
     * 崩溃处理器里调用（进程即将死亡）：堆栈与主题相关就同步
     * 打标，下次启动 [beginLaunch] 消费。只写小 prefs 并 commit，
     * 不碰 Store（合并写来不及落盘）。
     */
    fun noteCrash(ctx: Context, stackText: String) {
        if (!isThemeRelatedCrash(stackText)) return
        runCatching {
            prefs(ctx).edit().putBoolean(KEY_THEME_CRASH_PENDING, true).commit()
        }
    }

    /**
     * 冷启动判定，MainActivity.onCreate 在 setContent 前调用。
     * [crashLog] 为上次崩溃日志全文（无则 null），
     * [isRecreate] 为 savedInstanceState 非空（旋转/语言切换等
     * 重建，不是新启动，不判定、只续标记）。
     */
    fun beginLaunch(ctx: Context, crashLog: String?, isRecreate: Boolean) {
        val prefs = prefs(ctx)
        var recover = false
        var repeated = false
        if (!isRecreate) {
            val previousUnfinished = prefs.getLong(KEY_STARTING, 0L) > 0L
            if (previousUnfinished) {
                val failures = prefs.getInt(KEY_FAILURES, 0) + 1
                prefs.edit().putInt(KEY_FAILURES, failures).commit()
                recover = true
                repeated = failures >= 2
            }
            if (prefs.getBoolean(KEY_THEME_CRASH_PENDING, false)) {
                prefs.edit().remove(KEY_THEME_CRASH_PENDING).commit()
                recover = true
            }
            // 旧版本崩溃没有打标机制：靠日志文本认，且同一份日志
            // 只处理一次（指纹记账），免得用户恢复后又被旧日志
            // 把主题打回默认。
            if (!crashLog.isNullOrBlank() && isThemeRelatedCrash(crashLog)) {
                val fingerprint = crashLog.length.toString() + ":" +
                    crashLog.hashCode().toString()
                if (prefs.getString(KEY_HANDLED_CRASH, null) != fingerprint) {
                    prefs.edit()
                        .putString(KEY_HANDLED_CRASH, fingerprint).commit()
                    recover = true
                }
            }
        }
        // 先写本次启动标记再组合界面：启动期崩溃时标记必然在。
        prefs.edit()
            .putLong(KEY_STARTING, System.currentTimeMillis()).commit()
        if (recover) enterSafeMode(ctx, repeated)
    }

    /**
     * 成功到达主页（或同意书页稳定组合）后调用：清启动标记、
     * 连续失败计数归零。下次启动不再误判。
     */
    fun markHomeReached(ctx: Context) {
        runCatching {
            prefs(ctx).edit()
                .remove(KEY_STARTING)
                .putInt(KEY_FAILURES, 0)
                .apply()
        }
    }

    /**
     * 正常切后台（onStop）：还没进主页就退到后台属于用户行为，
     * 清标记防系统回收进程后误判崩溃循环。真崩溃时进程直接
     * 死亡、onStop 不会执行，标记保留，判定不受影响。
     */
    fun noteCleanStop(ctx: Context) {
        runCatching {
            prefs(ctx).edit().remove(KEY_STARTING).apply()
        }
    }

    private fun enterSafeMode(ctx: Context, repeated: Boolean) {
        safeMode = true
        // 主题落盘回默认空气：断循环的唯一持久化改动。
        // setter 自带 id 校验；同步 flush 确保立刻落盘，
        // 哪怕本次启动又出问题，盘上也已是安全主题。
        runCatching {
            val store = Store.get(ctx.applicationContext)
            if (store.themeStyle != com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID) {
                store.themeStyle = com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID
                store.flush()
            }
        }
        recoveryNotice = if (repeated) {
            "连续几次没能正常打开，已自动恢复默认主题，" +
                "本次先关掉动效保平安。想换主题去设置里重新选就行。"
        } else {
            "上次打开时出了点问题，已自动恢复默认主题，" +
                "本次先关掉动效。想换主题去设置里重新选就行。"
        }
    }

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

// ---------------- 主题 token 完整性校验 ----------------

/**
 * 校验一套主题的全部 token 是否可安全渲染。
 * 返回 null = 合格；非 null = 不合格原因（给日志/提示用）。
 * 覆盖：id/名称非空、明暗变体 styleId 与 dark 标记自洽、
 * mesh 恰好 3 色、meshAlpha 与全部颜色分量有限且在 0..1、
 * 形状半径/间距/阴影有限且在 0..1000dp、字阶每档字号与
 * 行高已指定且为正、关键角色对比度下限（见下）。切换前与
 * FlymeTheme 组合时各验一遍，不合格的主题永远不会被落盘、
 * 也不会被渲染。动态配色（自定义色相/跟随壁纸）现推的
 * 定义同样过这道校验，seed 再离谱也先钳制再验。
 *
 * 对比度下限（批次 1 新增）：三档文字与选中前景 ≥4.5:1
 * （WCAG 正文口径，硬门槛）；强调/警示/强调前景 ≥3:1
 * （非文字下限，兼容原六主题的品牌色档位）。dsh 配色与
 * 主题包生成时已钳到 ≥4.5:1，单测按更严口径逐条验。
 */
fun validateThemeStyle(style: ThemeStyleDef): String? {
    if (style.id.isBlank()) return "主题 id 为空"
    if (style.name.isBlank()) return "主题名称为空"
    validateColors(style.light, style, expectDark = style.forcedDark)
        ?.let { return "浅色变体$it" }
    validateColors(style.dark, style, expectDark = true)
        ?.let { return "深色变体$it" }
    val s = style.shape
    val shapeValues = listOf(
        s.radiusCard, s.radiusHero, s.radiusInner, s.radiusCover,
        s.radiusCoverLarge, s.radiusTile, s.radiusChip, s.cardPadding,
        s.stripPaddingH, s.stripPaddingV, s.sectionGap, s.cardGap,
        s.shadowAmbient, s.shadowContact, s.borderHairline, s.borderGlass,
    )
    if (shapeValues.any { !it.value.isFinite() || it.value < 0f || it.value > 1000f }) {
        return "形状 token 超出 0..1000dp"
    }
    val t = style.type
    val textStyles = listOf(
        t.display, t.headline, t.section, t.sheetTitle, t.stat,
        t.cardTitle, t.bodyLarge, t.body, t.label, t.caption, t.micro,
        t.title, t.titleLarge, t.bodySmall,
    )
    if (textStyles.any { !isValidTextStyle(it) }) return "字阶 token 非法"
    return null
}

/**
 * 按 id 查主题并校验；未知 id 或 token 不合格都返回原因。
 * 动态配色按参数现推后校验：[customHue] 为自定义色相，
 * [wallpaperSeed] 为壁纸 seed（取不到时跟随壁纸直接判
 * 不合格，调用方如实提示不支持，不拿固定色冒充）。
 */
fun validateThemeStyleId(
    id: String,
    customHue: Float = 267f,
    wallpaperSeed: Color? = null,
): String? {
    if (id == "dsh-wallpaper" && wallpaperSeed == null) {
        return "此设备取不到壁纸动态色（需要 Android 12 或更高版本）"
    }
    val style = themeStyleById(id, customHue, wallpaperSeed)
    if (style.id != id) return "未知主题 id：$id"
    return validateThemeStyle(style)
}

private fun validateColors(
    colors: FlymeColors,
    style: ThemeStyleDef,
    expectDark: Boolean,
): String? {
    if (colors.styleId != style.id) return "styleId 与主题不一致"
    if (colors.dark != expectDark) return "明暗标记与变体不一致"
    if (colors.mesh.size != 3) return "mesh 必须恰好 3 色"
    if (!colors.meshAlpha.isFinite() ||
        colors.meshAlpha < 0f || colors.meshAlpha > 1f
    ) return "meshAlpha 超出 0..1"
    val all = listOf(
        colors.air, colors.surface, colors.inset, colors.ink,
        colors.ink2, colors.ink3, colors.hairline, colors.glass,
        colors.glassBorder, colors.emerald, colors.warn, colors.accent2,
        colors.accent3, colors.selected, colors.onSelected,
        colors.onAccent,
    ) + colors.mesh
    if (all.any { !isValidColor(it) }) return "颜色分量非法"
    // 对比度下限：文字角色硬门槛 4.5:1，强调角色 3:1。
    // 半透明卡面先合成到空气底上再算（与真机叠色口径一致）
    val air = colors.air.copy(alpha = 1f)
    val surface = compositeOver(colors.surface, air)
    val textChecks = listOf(
        "主文字" to contrastRatio(colors.ink.copy(alpha = 1f), air),
        "次级文字" to contrastRatio(colors.ink2.copy(alpha = 1f), air),
        "三级文字" to contrastRatio(colors.ink3.copy(alpha = 1f), air),
        "卡面主文字" to contrastRatio(colors.ink.copy(alpha = 1f), surface),
        "选中前景" to contrastRatio(
            colors.onSelected.copy(alpha = 1f),
            colors.selected.copy(alpha = 1f),
        ),
    )
    textChecks.firstOrNull { it.second < 4.5 }?.let {
        return it.first + "对比度不足 4.5:1"
    }
    val accentChecks = listOf(
        "强调色" to contrastRatio(colors.emerald.copy(alpha = 1f), air),
        "警示色" to contrastRatio(colors.warn.copy(alpha = 1f), air),
        "强调前景" to contrastRatio(
            colors.onAccent.copy(alpha = 1f),
            colors.emerald.copy(alpha = 1f),
        ),
    )
    accentChecks.firstOrNull { it.second < 3.0 }?.let {
        return it.first + "对比度不足 3:1"
    }
    return null
}

private fun isValidColor(color: Color): Boolean =
    color.red.isFinite() && color.green.isFinite() &&
        color.blue.isFinite() && color.alpha.isFinite() &&
        color.red in 0f..1f && color.green in 0f..1f &&
        color.blue in 0f..1f && color.alpha in 0f..1f

private fun isValidTextStyle(style: TextStyle): Boolean {
    if (!style.fontSize.isSpecified) return false
    val size = style.fontSize.value
    if (!size.isFinite() || size <= 0f || size > 96f) return false
    if (style.lineHeight.isSpecified) {
        val height = style.lineHeight.value
        if (!height.isFinite() || height <= 0f) return false
    }
    if (style.letterSpacing.isSpecified &&
        !style.letterSpacing.value.isFinite()
    ) return false
    return true
}
