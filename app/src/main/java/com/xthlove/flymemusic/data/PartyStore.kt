package com.xthlove.flymemusic.data

/**
 * 第三批 A（照片配乐 / 歌词弹幕 / 节拍闪光灯 / 摇一摇 / 耳机敲击）设置键。
 * 与 ExperienceStore 同一模式：扩展属性挂 Store 通用 settings 通道，
 * 不改 Store 本体；写入 bump settingsVersion，设置页/播放页能感知。
 */

// ---------- 27 歌词弹幕 ----------
/** 歌词弹幕模式开关，默认关（不打扰原歌词页）。 */
var Store.danmakuEnabled: Boolean
    get() = getBoolean("danmakuEnabled", false)
    set(v) = putBoolean("danmakuEnabled", v)

/** 弹幕速度倍率 0.5..2.0；默认 0.8 慢飘，一句能从容读完。 */
var Store.danmakuSpeed: Float
    get() = getFloat("danmakuSpeed", 0.8f).coerceIn(0.5f, 2f)
    set(v) = putFloat("danmakuSpeed", v.coerceIn(0.5f, 2f))

/** 弹幕不透明度 0.25..1.0；默认 0.95，字够实、压在封面底上也看得清。 */
var Store.danmakuAlpha: Float
    get() = getFloat("danmakuAlpha", 0.95f).coerceIn(0.25f, 1f)
    set(v) = putFloat("danmakuAlpha", v.coerceIn(0.25f, 1f))

/**
 * 弹幕密度 0..1：同屏上限 2..5 条、轨道 2..3 条；
 * <0.35 只飘当前句（默认 0.25 清爽档），≥0.35 加下一句，
 * ≥0.75 再加上一句。内容恒为真实歌词行，不造假弹幕。
 */
var Store.danmakuDensity: Float
    get() = getFloat("danmakuDensity", 0.25f).coerceIn(0f, 1f)
    set(v) = putFloat("danmakuDensity", v.coerceIn(0f, 1f))

/** 弹幕字号倍率 0.85..1.3，默认 1.05 略放大；对下一条飘入的弹幕生效。 */
var Store.danmakuTextScale: Float
    get() = getFloat("danmakuTextScale", 1.05f).coerceIn(0.85f, 1.3f)
    set(v) = putFloat("danmakuTextScale", v.coerceIn(0.85f, 1.3f))

/**
 * 一次性把旧默认（密度 50% / 速度 1.0 / 不透明度 85%）换成清爽
 * 可读默认：旧版同屏最多 8 条、4 轨挤在一条带里，用户反馈太密
 * 看不清。只迁一次（标记键不进同步白名单、每台设备各迁一次），
 * 之后用户在设置里怎么调都尊重，不再覆盖。
 */
fun Store.migrateDanmakuReadableDefaults() {
    if (getBoolean("danmakuReadableV2", false)) return
    danmakuDensity = 0.25f
    danmakuSpeed = 0.8f
    danmakuAlpha = 0.95f
    danmakuTextScale = 1.05f
    putBoolean("danmakuReadableV2", true)
}

/** 设置页「恢复清爽默认」：与一次性迁移同一组数值。 */
fun Store.resetDanmakuReadableDefaults() {
    danmakuDensity = 0.25f
    danmakuSpeed = 0.8f
    danmakuAlpha = 0.95f
    danmakuTextScale = 1.05f
    putBoolean("danmakuReadableV2", true)
}

// ---------- 28 节拍闪光灯派对 ----------
/** 节拍闪光灯派对模式，默认关；开启前须先确认光敏提示（见 partyFlashAck）。 */
var Store.partyFlashEnabled: Boolean
    get() = getBoolean("partyFlashEnabled", false)
    set(v) = putBoolean("partyFlashEnabled", v)

/** 用户已读光敏安全提示（首次开启时弹窗确认后置 true）。 */
var Store.partyFlashAck: Boolean
    get() = getBoolean("partyFlashAck", false)
    set(v) = putBoolean("partyFlashAck", v)

/** 是否同时驱动手机闪光灯（关 = 只闪屏幕）。 */
var Store.partyFlashTorch: Boolean
    get() = getBoolean("partyFlashTorch", true)
    set(v) = putBoolean("partyFlashTorch", v)

/** 是否同时闪屏幕（关 = 只闪闪光灯）。 */
var Store.partyFlashScreen: Boolean
    get() = getBoolean("partyFlashScreen", true)
    set(v) = putBoolean("partyFlashScreen", v)

/** 闪烁强度 0.2..1.0（屏幕闪层透明度上限与触发门限共同缩放）。 */
var Store.partyFlashIntensity: Float
    get() = getFloat("partyFlashIntensity", 0.6f).coerceIn(0.2f, 1f)
    set(v) = putFloat("partyFlashIntensity", v.coerceIn(0.2f, 1f))

// ---------- 29 摇一摇切歌 ----------
/** 摇一摇切歌开关，默认关（防口袋/走路误触，用户主动开）。 */
var Store.shakeNextEnabled: Boolean
    get() = getBoolean("shakeNextEnabled", false)
    set(v) = putBoolean("shakeNextEnabled", v)

/** 摇一摇灵敏度 0..1：越高越容易触发（幅度阈值越低）。 */
var Store.shakeSensitivity: Float
    get() = getFloat("shakeSensitivity", 0.5f).coerceIn(0f, 1f)
    set(v) = putFloat("shakeSensitivity", v.coerceIn(0f, 1f))

// ---------- 30 耳机敲击/线控多击 ----------
/**
 * 耳机多击识别开关，默认关。开启后单击播放/暂停会延迟一个判定窗
 * （等双击/三击），这是多击识别的固有代价，设置页文案已明说。
 */
var Store.headsetTapEnabled: Boolean
    get() = getBoolean("headsetTapEnabled", false)
    set(v) = putBoolean("headsetTapEnabled", v)

/** 多击判定窗（毫秒）250..600，窗内连击计数，窗外结算。 */
var Store.headsetTapWindowMs: Int
    get() = getInt("headsetTapWindowMs", 380).coerceIn(250, 600)
    set(v) = putInt("headsetTapWindowMs", v.coerceIn(250, 600))

/** 耳机双击/三击动作：next/previous/favorite/voice/none，单击恒播放/暂停。 */
var Store.headsetDoubleAction: String
    get() = getString("headsetDoubleAction", "next")
    set(v) = putString("headsetDoubleAction", v)
var Store.headsetTripleAction: String
    get() = getString("headsetTripleAction", "previous")
    set(v) = putString("headsetTripleAction", v)

// ---------- 26 照片配乐 ----------
/**
 * 照片配乐是否尝试用 AI 模型解读画面色调（把本地分析出的色调描述
 * 发给当前模型生成氛围词与搜索词）。模型不可用/失败自动回落本地规则，
 * UI 明示来源。默认开（无模型配置时直接走本地，不报错打扰）。
 */
var Store.photoMusicUseAi: Boolean
    get() = getBoolean("photoMusicUseAi", true)
    set(v) = putBoolean("photoMusicUseAi", v)
