package com.xthlove.flymemusic.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * 第四批 B（41–45）设置键：以扩展属性挂在 Store 通用 settings
 * 通道上（同 ExperienceStore / CreativeBStore 套路），不改
 * Store 本体；写入同样 bump settingsVersion，页面能感知变化。
 *
 * - 41 黑胶复古：开关 + 强度
 * - 42 歌词学习：生词本（JSON 字符串存 settings，上限 500 条）
 * - 43 生日歌单：生日月/日（+ 可选出生年，0 = 未填）
 * - 44 车载大字：是否记住上次进入（仅页内开关状态，不自动进）
 * - 45 静默共听：静默开关（关掉校正提示文案的强调展示）
 */

// ---------- 41 黑胶复古音效 ----------

/** 黑胶复古开关，默认关（会改音色，必须用户明确打开）。 */
var Store.vinylEnabled: Boolean
    get() = getBoolean("vinylEnabled", false)
    set(v) = putBoolean("vinylEnabled", v)

/** 黑胶强度 0..1：同时控制高频滚降深度与噼啪噪声密度/音量。 */
var Store.vinylIntensity: Float
    get() = getFloat("vinylIntensity", 0.3f).coerceIn(0f, 1f)
    set(v) = putFloat("vinylIntensity", v.coerceIn(0f, 1f))

// ---------- 43 生日歌单 ----------

/** 生日月 1..12，0 = 未设置。 */
var Store.birthdayMonth: Int
    get() = getInt("birthdayMonth", 0).coerceIn(0, 12)
    set(v) = putInt("birthdayMonth", v.coerceIn(0, 12))

/** 生日日 1..31，0 = 未设置。 */
var Store.birthdayDay: Int
    get() = getInt("birthdayDay", 0).coerceIn(0, 31)
    set(v) = putInt("birthdayDay", v.coerceIn(0, 31))

/**
 * 出生年（可选），0 = 未填。填了才能按「你出生那年 / 成长年代」
 * 搜真实歌曲；不填则专属歌单退化为经典老歌 + 生日歌搜索，
 * 页面会如实标注是哪种口径，不假装知道年龄。
 */
var Store.birthYear: Int
    get() = getInt("birthYear", 0)
    set(v) = putInt(
        "birthYear",
        if (v in 1920..Calendar.getInstance().get(Calendar.YEAR)) v else 0,
    )

/** 生日是否已完整设置（月+日都合法）。 */
val Store.birthdaySet: Boolean
    get() = birthdayMonth in 1..12 && birthdayDay in 1..31

/** 今天是不是生日（按本机本地日期；2 月 29 日生日在平年按 2 月 28 日算）。 */
fun Store.isBirthdayToday(now: Calendar = Calendar.getInstance()): Boolean {
    if (!birthdaySet) return false
    val m = now.get(Calendar.MONTH) + 1
    val d = now.get(Calendar.DAY_OF_MONTH)
    if (m == birthdayMonth && d == birthdayDay) return true
    // 闰日生日：平年没有 2/29，提前到 2/28 祝福，不让祝福落空
    if (birthdayMonth == 2 && birthdayDay == 29 && m == 2 && d == 28) {
        val year = now.get(Calendar.YEAR)
        val leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
        return !leap
    }
    return false
}

/** 距下次生日还有几天（今天生日返回 0，未设置返回 -1）。 */
fun Store.daysUntilBirthday(now: Calendar = Calendar.getInstance()): Int {
    if (!birthdaySet) return -1
    if (isBirthdayToday(now)) return 0
    val today = (now.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    fun candidate(year: Int): Calendar = (today.clone() as Calendar).apply {
        set(Calendar.YEAR, year)
        set(Calendar.MONTH, birthdayMonth - 1)
        // 2/29 在平年 Calendar 会滚到 3/1，钳回 2/28 与 isBirthdayToday 一致
        val maxDay = getActualMaximum(Calendar.DAY_OF_MONTH)
        set(Calendar.DAY_OF_MONTH, minOf(birthdayDay, maxDay))
    }
    var next = candidate(today.get(Calendar.YEAR))
    if (!next.after(today)) next = candidate(today.get(Calendar.YEAR) + 1)
    return ((next.timeInMillis - today.timeInMillis) / 86_400_000L).toInt()
}

// ---------- 44 车载大字模式 ----------

/**
 * 车载大字模式上次是否开启。只用于入口页提示「上次开过」，
 * 冷启动不自动进入（驾驶场景由用户主动进，避免误入大字界面
 * 后找不到正常入口）。
 */
var Store.carModeLastOn: Boolean
    get() = getBoolean("carModeLastOn", false)
    set(v) = putBoolean("carModeLastOn", v)

// ---------- 45 静默共听 ----------

/**
 * 静默共听开关，默认开：开启时共听页只做状态展示，
 * 不弹 toast、不强调校正次数；关闭则显示完整同步细节。
 * 只影响本机展示，不影响一起听本身的同步行为。
 */
var Store.quietTogether: Boolean
    get() = getBoolean("quietTogether", true)
    set(v) = putBoolean("quietTogether", v)

// ---------- 42 歌词学习生词本 ----------

/** 一条生词：词本身 + 出处（歌名/原句/翻译）+ 收藏时间。 */
data class VocabWord(
    val word: String,
    val lineText: String = "",
    val translation: String = "",
    val trackName: String = "",
    val trackKey: String = "",
    val addedAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("w", word); put("line", lineText); put("trans", translation)
        put("track", trackName); put("key", trackKey); put("at", addedAt)
    }

    companion object {
        fun fromJson(o: JSONObject) = VocabWord(
            word = o.optString("w"),
            lineText = o.optString("line"),
            translation = o.optString("trans"),
            trackName = o.optString("track"),
            trackKey = o.optString("key"),
            addedAt = o.optLong("at"),
        )
    }
}

private const val VOCAB_MAX = 500

/** 生词本（新收藏在前）。存 settings 的 JSON 字符串，坏数据返回空表不崩。 */
fun Store.vocabWords(): List<VocabWord> = try {
    val arr = JSONArray(getString("vocabWords", "[]"))
    (0 until arr.length()).mapNotNull { i ->
        arr.optJSONObject(i)?.let { VocabWord.fromJson(it) }
            ?.takeIf { it.word.isNotBlank() }
    }
} catch (e: Exception) {
    emptyList()
}

private fun Store.saveVocabWords(list: List<VocabWord>) {
    putString(
        "vocabWords",
        JSONArray(list.take(VOCAB_MAX).map { it.toJson() }).toString(),
    )
}

/**
 * 收藏一个生词。同词（忽略大小写）已存在则更新出处并置顶，
 * 不重复占位。返回 true = 新增，false = 已存在（已置顶）。
 */
fun Store.addVocabWord(word: VocabWord): Boolean {
    val clean = word.copy(word = word.word.trim())
    if (clean.word.isBlank()) return false
    val list = vocabWords().toMutableList()
    val existed = list.removeAll { it.word.equals(clean.word, ignoreCase = true) }
    list.add(0, clean)
    saveVocabWords(list)
    return !existed
}

fun Store.removeVocabWord(word: String) {
    saveVocabWords(
        vocabWords().filterNot { it.word.equals(word.trim(), ignoreCase = true) },
    )
}

fun Store.clearVocabWords() = saveVocabWords(emptyList())
