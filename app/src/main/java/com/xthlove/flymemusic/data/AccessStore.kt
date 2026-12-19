package com.xthlove.flymemusic.data

/**
 * 无障碍 / 简化模式 / 专注白噪音 / 跑步心率设置键。
 * 以扩展属性挂 Store 通用 settings 通道（与 ExperienceStore 同套路），
 * 写入 bump settingsVersion，主题层与各页即时感知。
 */

/** 色觉模式：off / redgreen（红绿友好）/ blueyellow（蓝黄友好）。 */
var Store.colorVisionMode: String
    get() = getString("colorVisionMode", "off")
        .takeIf { it in setOf("off", "redgreen", "blueyellow") } ?: "off"
    set(v) = putString("colorVisionMode", v)

/** 大字体档位 0..3：标准 / 大 / 特大 / 超大（倍率见 [fontScaleFactor]）。 */
var Store.fontScaleLevel: Int
    get() = getInt("fontScaleLevel", 0).coerceIn(0, 3)
    set(v) = putInt("fontScaleLevel", v.coerceIn(0, 3))

/** 档位 → 字体倍率（叠加在系统字体缩放之上，主题层封顶防布局崩坏）。 */
fun fontScaleFactor(level: Int): Float = when (level.coerceIn(0, 3)) {
    1 -> 1.15f
    2 -> 1.30f
    3 -> 1.45f
    else -> 1.0f
}

val FONT_SCALE_LABELS = listOf("标准", "大", "特大", "超大")

/**
 * 简化模式：off / child（儿童）/ elder（老人）。
 * 不进账号云同步白名单：一台设备开了不该把另一台也锁进简化界面。
 */
var Store.simpleMode: String
    get() = getString("simpleMode", "off")
        .takeIf { it in setOf("off", "child", "elder") } ?: "off"
    set(v) = putString("simpleMode", v)

/**
 * 简化模式内容过滤开关（儿童默认开、老人默认关，由进入时写入）。
 * 口径如实：只是按歌名/歌手关键词粗筛，平台没有给本 App 的
 * 分级数据，无法保证过滤掉所有不适合儿童的内容，家长仍需陪同。
 */
var Store.simpleContentFilter: Boolean
    get() = getBoolean("simpleContentFilter", true)
    set(v) = putBoolean("simpleContentFilter", v)

/** 内容过滤关键词（命中歌名/歌手即在简化模式隐藏；纯函数可单测）。 */
internal val SIMPLE_FILTER_KEYWORDS = listOf(
    "explicit", "脏话", "粗口", "夜店", "酒吧", "蹦迪", "dj版", "dj 版",
    "喊麦", "社会摇", "18禁", "成人", "情欲", "暧昧挑逗",
)

fun simpleContentAllowed(track: Track, filterOn: Boolean): Boolean {
    if (!filterOn) return true
    val hay = "${track.name} ${track.artistText}".lowercase()
    return SIMPLE_FILTER_KEYWORDS.none { hay.contains(it) }
}

/** 专注白噪音：off / white / pink / brown / rain / ocean / cafe（本地合成）。 */
var Store.focusNoiseMode: String
    get() = getString("focusNoiseMode", "off")
    set(v) = putString("focusNoiseMode", v)

/** 专注白噪音音量 0..1。 */
var Store.focusNoiseVolume: Float
    get() = getFloat("focusNoiseVolume", 0.35f).coerceIn(0f, 1f)
    set(v) = putFloat("focusNoiseVolume", v.coerceIn(0f, 1f))

/**
 * 专注歌单来源：空 = 按风格搜索纯音乐；"favorites" = 我的收藏；
 * 其余为自建歌单 id。歌单被删/为空时回落风格搜索并在页内说明。
 */
var Store.focusPlaylistId: String
    get() = getString("focusPlaylistId", "")
    set(v) = putString("focusPlaylistId", v)

/** 跑步手动心率（次/分钟，0 = 未填）与填写时间。 */
var Store.runManualHeartRate: Int
    get() = getInt("runManualHeartRate", 0).coerceIn(0, 220)
    set(v) = putInt("runManualHeartRate", v.coerceIn(0, 220))

var Store.runHeartRateAt: Long
    get() = getString("runHeartRateAt", "0").toLongOrNull() ?: 0L
    set(v) = putString("runHeartRateAt", v.toString())
