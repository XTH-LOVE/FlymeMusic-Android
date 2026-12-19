package com.xthlove.flymemusic.voice

import com.xthlove.flymemusic.data.Store

/**
 * 离线语音偏好（Store 扩展属性，与 ExperienceStore 同套路）。
 * 模型文件本身存 filesDir/voice-models/，不进 Store JSON；
 * 这里只存开关、引导状态与可配置的下载源/校验值。
 */

/** 优先用离线识别（模型就绪时）；关掉则走系统识别。默认开。 */
var Store.voicePreferOffline: Boolean
    get() = getBoolean("voicePreferOffline", true)
    set(v) = putBoolean("voicePreferOffline", v)

/** 首启自动下载引导是否已展示过（只自动弹一次）。 */
var Store.voiceGuideAutoShown: Boolean
    get() = getBoolean("voiceGuideAutoShown", false)
    set(v) = putBoolean("voiceGuideAutoShown", v)

/** 用户选了「不再提醒」：自动引导与语音入口引导都不再弹。 */
var Store.voiceGuideNeverRemind: Boolean
    get() = getBoolean("voiceGuideNeverRemind", false)
    set(v) = putBoolean("voiceGuideNeverRemind", v)

/** 识别模式：auto（流式优先）/ streaming（zipformer）/ sensevoice。 */
var Store.voiceAsrMode: String
    get() = getString("voiceAsrMode", "auto")
    set(v) {
        if (v in setOf("auto", "streaming", "sensevoice")) {
            putString("voiceAsrMode", v)
        }
    }

/** AI 朗读语速倍率（系统 TTS），0.6–1.6。 */
var Store.voiceTtsRate: Float
    get() = getFloat("voiceTtsRate", 1.0f).coerceIn(0.6f, 1.6f)
    set(v) = putFloat("voiceTtsRate", v.coerceIn(0.6f, 1.6f))

/**
 * 某模型包的自定义下载地址（空=用内置官方地址）。
 * 官方地址失效/想走镜像时在模型管理页改；只接受 https
 * （或回环/局域网 http，与 NetPolicy 同口径，校验在下载层）。
 */
fun Store.voiceModelUrlOverride(packId: String): String =
    getString("voiceModelUrl_$packId", "")

fun Store.setVoiceModelUrlOverride(packId: String, url: String) =
    putString("voiceModelUrl_$packId", url.trim())

/**
 * 某模型包期望的 SHA-256（64 位十六进制，空=未配置）。
 * 内置不写死任何 SHA：官方发布页未提供可核实的校验值时
 * 绝不编造；用户/维护者核实后在此填入，下载完成强制校验，
 * 不匹配即判失败并可重试。未配置时下载后计算并展示实际值，
 * 供事后核对。
 */
fun Store.voiceModelSha256(packId: String): String =
    getString("voiceModelSha256_$packId", "")

fun Store.setVoiceModelSha256(packId: String, sha: String) =
    putString("voiceModelSha256_$packId", sha.trim().lowercase())

/** 下载完成后算出的实际 SHA-256（展示核对用，非期望值）。 */
fun Store.voiceModelActualSha256(packId: String): String =
    getString("voiceModelActualSha256_$packId", "")

fun Store.setVoiceModelActualSha256(packId: String, sha: String) =
    putString("voiceModelActualSha256_$packId", sha.trim().lowercase())
