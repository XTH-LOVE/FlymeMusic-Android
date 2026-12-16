package com.xthlove.flymemusic.data

/**
 * 体验组设置键（AutoMix / 人声处理 / 环境音 / 悬浮歌词）。
 * 以扩展属性挂在 Store 的通用 settings 通道上，避免改 Store 本体；
 * 写入同样 bump settingsVersion，设置页能感知互斥开关的变化。
 */

/** AutoMix 无缝串烧：与无缝播放、淡入淡出三者互斥（PlayerController 保证）。 */
var Store.autoMixEnabled: Boolean
    get() = getBoolean("autoMixEnabled", false)
    set(v) = putBoolean("autoMixEnabled", v)

/** AutoMix 交叉混音时长（秒），4..16。 */
var Store.autoMixSec: Int
    get() = getInt("autoMixSec", 8).coerceIn(4, 16)
    set(v) = putInt("autoMixSec", v.coerceIn(4, 16))

/** AutoMix 是否把混音起点对齐到估算的节拍上。 */
var Store.autoMixBeatAlign: Boolean
    get() = getBoolean("autoMixBeatAlign", true)
    set(v) = putBoolean("autoMixBeatAlign", v)

/** 人声处理模式：off / vocal（人声增强）/ karaoke（伴奏削弱跟唱）。 */
var Store.vocalMode: String
    get() = getString("vocalMode", "off")
    set(v) = putString("vocalMode", v)

/** 人声处理强度 0..1。 */
var Store.vocalStrength: Float
    get() = getFloat("vocalStrength", 0.7f).coerceIn(0f, 1f)
    set(v) = putFloat("vocalStrength", v.coerceIn(0f, 1f))

/** 环境音效：off / rain（雨声）/ cafe（咖啡馆）/ ocean（海浪），本地合成。 */
var Store.ambientMode: String
    get() = getString("ambientMode", "off")
    set(v) = putString("ambientMode", v)

/** 环境音效音量 0..1（相对媒体音量）。 */
var Store.ambientVolume: Float
    get() = getFloat("ambientVolume", 0.35f).coerceIn(0f, 1f)
    set(v) = putFloat("ambientVolume", v.coerceIn(0f, 1f))

/** 桌面歌词悬浮窗开关（实际显示还需系统悬浮窗权限）。 */
var Store.floatingLyricEnabled: Boolean
    get() = getBoolean("floatingLyricEnabled", false)
    set(v) = putBoolean("floatingLyricEnabled", v)
