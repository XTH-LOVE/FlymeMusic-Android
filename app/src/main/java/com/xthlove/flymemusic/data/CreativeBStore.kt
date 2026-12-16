package com.xthlove.flymemusic.data

/**
 * 创意组 B（21–25）设置键：以扩展属性挂在 Store 通用 settings
 * 通道上（同 ExperienceStore 套路），不改 Store 本体；写入同样
 * bump settingsVersion，设置页/创意页能感知变化。
 *
 * - 23 静音段/长前奏跳过：总开关 + 前奏/间奏两个子开关 + 阈值（秒）
 * - 24 耳机摘下外放续播：开关 + 音量保护子开关
 * 21/22/25 无持久设置（日期/拼图选择/续写风格都是页内状态）。
 */

/** 23 总开关，默认关（会主动 seek，必须用户明确打开）。 */
var Store.silenceSkipEnabled: Boolean
    get() = getBoolean("silenceSkipEnabled", false)
    set(v) = putBoolean("silenceSkipEnabled", v)

/** 23 子开关：跳过长前奏（歌词首句之前）。 */
var Store.silenceSkipIntro: Boolean
    get() = getBoolean("silenceSkipIntro", true)
    set(v) = putBoolean("silenceSkipIntro", v)

/** 23 子开关：跳过曲中长间奏/静音段（歌词长间隔）。 */
var Store.silenceSkipGap: Boolean
    get() = getBoolean("silenceSkipGap", true)
    set(v) = putBoolean("silenceSkipGap", v)

/** 23 前奏阈值（秒）：首句晚于此才跳，8..45，默认 15。 */
var Store.silenceSkipIntroSec: Int
    get() = getInt("silenceSkipIntroSec", 15).coerceIn(8, 45)
    set(v) = putInt("silenceSkipIntroSec", v.coerceIn(8, 45))

/** 23 间奏阈值（秒）：歌词间隔（扣掉上一句演唱时长）达到此才跳，6..30，默认 12。 */
var Store.silenceSkipGapSec: Int
    get() = getInt("silenceSkipGapSec", 12).coerceIn(6, 30)
    set(v) = putInt("silenceSkipGapSec", v.coerceIn(6, 30))

/**
 * 24 耳机摘下外放续播，默认关。开启后 ACTION_AUDIO_BECOMING_NOISY
 * 不再暂停，系统把媒体路由切回扬声器继续播；关闭保持现有
 * pauseOnNoisy 行为。优先级高于 pauseOnNoisy（见 PlaybackService）。
 */
var Store.headphoneSpeakerContinue: Boolean
    get() = getBoolean("headphoneSpeakerContinue", false)
    set(v) = putBoolean("headphoneSpeakerContinue", v)

/**
 * 24 音量保护，默认开：外放续播瞬间若媒体音量高于上限 60%，
 * 先降到 50% 再出声，避免耳机大音量直接外放炸场。
 */
var Store.headphoneSpeakerVolumeGuard: Boolean
    get() = getBoolean("headphoneSpeakerVolumeGuard", true)
    set(v) = putBoolean("headphoneSpeakerVolumeGuard", v)
