package com.xthlove.flymemusic.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 0.4.0 方案 E 音质引擎设置键（Float 输出 / 声场宽度 / 耳机分设备 EQ）。
 * 以扩展属性挂在 Store 的通用 settings 通道上，避免改 Store 本体；
 * 写入同样 bump settingsVersion，设置页能感知变化。
 * 处理器与设备识别在 player/AudioEngine.kt，入口在
 * ui/AudioEngineSettings.kt，调度在 PlayerController。
 */

/**
 * Float PCM 输出开关（默认关，保持旧版 16bit 链路与无缝裁剪行为）。
 * 开启后处理链与 AudioTrack 走 32 位浮点 PCM（24 位有效精度）；
 * 设备不支持时自动回落 16bit 并在设置页如实显示实际格式。
 * 切换在下一次音频链配置（切歌/重新播放）时生效。
 */
var Store.floatOutputEnabled: Boolean
    get() = getBoolean("floatOutputEnabled", false)
    set(v) = putBoolean("floatOutputEnabled", v)

/**
 * 声场宽度 0..2：1 = 原声（不逐样本处理，仍拷自有缓冲交出），
 * <1 收窄（0 = 单声道），>1 加宽。拖动即时生效。
 */
var Store.stereoWidth: Float
    get() = getFloat("stereoWidth", 1f).coerceIn(0f, 2f)
    set(v) = putFloat("stereoWidth", v.coerceIn(0f, 2f))

/**
 * 耳机分设备 EQ 记忆开关（默认关）：开启后每副可识别的耳机
 * 各存一份 EQ（开关/预设/频段），连接时自动切换；
 * 认不出具体设备（扬声器/无标识）时用默认档案。
 */
var Store.deviceEqMemoryEnabled: Boolean
    get() = getBoolean("deviceEqMemoryEnabled", false)
    set(v) = putBoolean("deviceEqMemoryEnabled", v)

/** 一份 EQ 档案：与全局 eqEnabled/eqPreset/eqBands 同口径。 */
data class EqDeviceProfile(
    /** 设备显示名（蓝牙耳机名/有线耳机等），设置页展示用。 */
    val label: String,
    val enabled: Boolean,
    val preset: String,
    /** 各频段增益，单位毫贝（mB），与系统 Equalizer 一致。 */
    val bandsMb: List<Int>,
)

/** 默认档案键：扬声器/无标识设备用这一份。 */
const val EQ_PROFILE_DEFAULT_KEY = "default"

/**
 * 全部 EQ 档案的原始 JSON（键 = 设备标识哈希/类型键，见
 * player/AudioEngine.kt 的设备识别；不存蓝牙 MAC 原文）。
 * 只存本机、不进账号同步白名单：换手机耳机档案没有意义，
 * 设备名也属于本机信息。
 */
var Store.deviceEqProfilesJson: String
    get() = getString("deviceEqProfiles", "")
    set(v) = putString("deviceEqProfiles", v)

/** 解析全部档案；损坏的条目逐项跳过，不整表丢失。 */
fun Store.deviceEqProfiles(): Map<String, EqDeviceProfile> =
    parseEqDeviceProfiles(deviceEqProfilesJson)

/** 写回全部档案（上限 32 份，防无限膨胀；默认档案不被挤掉）。 */
fun Store.saveDeviceEqProfiles(profiles: Map<String, EqDeviceProfile>) {
    val capped = if (profiles.size <= 32) {
        profiles
    } else {
        val kept = profiles.entries
            .filter { it.key != EQ_PROFILE_DEFAULT_KEY }
            .takeLast(31)
        (kept + profiles.entries.filter { it.key == EQ_PROFILE_DEFAULT_KEY })
            .associate { it.key to it.value }
    }
    deviceEqProfilesJson = serializeEqDeviceProfiles(capped)
}

/** 存/更新一份档案，其余不动。 */
fun Store.putDeviceEqProfile(key: String, profile: EqDeviceProfile) {
    val all = deviceEqProfiles().toMutableMap()
    all[key] = profile
    saveDeviceEqProfiles(all)
}

/** 纯函数：档案表 -> JSON 字符串（可单测）。 */
fun serializeEqDeviceProfiles(profiles: Map<String, EqDeviceProfile>): String {
    val root = JSONObject()
    for ((key, p) in profiles) {
        root.put(
            key,
            JSONObject()
                .put("label", p.label)
                .put("enabled", p.enabled)
                .put("preset", p.preset)
                .put("bands", JSONArray(p.bandsMb)),
        )
    }
    return root.toString()
}

/** 纯函数：JSON 字符串 -> 档案表（可单测，逐项容错）。 */
fun parseEqDeviceProfiles(json: String): Map<String, EqDeviceProfile> {
    if (json.isBlank()) return emptyMap()
    val root = try {
        JSONObject(json)
    } catch (_: Exception) {
        return emptyMap()
    }
    val out = LinkedHashMap<String, EqDeviceProfile>()
    val keys = root.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        val o = root.optJSONObject(key) ?: continue
        val bandsArr = o.optJSONArray("bands")
        val bands = if (bandsArr == null) {
            emptyList()
        } else {
            (0 until bandsArr.length()).map { bandsArr.optInt(it, 0) }
        }
        out[key] = EqDeviceProfile(
            label = o.optString("label", key),
            enabled = o.optBoolean("enabled", false),
            preset = o.optString("preset", "flat").ifBlank { "flat" },
            bandsMb = bands,
        )
    }
    return out
}
