package com.xthlove.flymemusic.data

import java.time.ZoneId

/**
 * 第五批（歌词海报工坊 / 听歌挑战 / 桌面歌词升级 / Wear 伴侣）本地数据。
 *
 * 全部挂在 Store 通用 settings 通道上（扩展属性，与 ExperienceStore 同套路），
 * 不改 Store 本体；写入 bump settingsVersion，页面靠它感知变化。
 * 挑战数据口径：打卡只认真实播放事件（今日真实聆听达到门槛才可打卡），
 * 猜歌结果只记真实作答；徽章全部由本地真实数据推导，不预置假进度。
 */

// ---------------- 桌面歌词悬浮窗样式 ----------------

/** 悬浮窗样式：胶囊（默认）/ 极简文字（无底）/ 卡片（双行+下一句）。 */
enum class FloatingLyricStyle(val id: String, val label: String) {
    CAPSULE("capsule", "胶囊"),
    MINIMAL("minimal", "极简文字"),
    CARD("card", "卡片双行"),
    ;

    companion object {
        fun fromId(id: String): FloatingLyricStyle =
            entries.firstOrNull { it.id == id } ?: CAPSULE
    }
}

/** 悬浮窗双击动作。 */
enum class FloatingLyricDoubleTap(val id: String, val label: String) {
    NEXT("next", "下一首"),
    TOGGLE("toggle", "播放/暂停"),
    OPEN_APP("open", "打开 App"),
    NONE("none", "无动作"),
    ;

    companion object {
        fun fromId(id: String): FloatingLyricDoubleTap =
            entries.firstOrNull { it.id == id } ?: NEXT
    }
}

/** 悬浮窗文字颜色预设（id → ARGB）；cover = 跟随封面取色（服务侧用快照无色时回落白）。 */
val FLOATING_LYRIC_COLORS: List<Pair<String, Int>> = listOf(
    "white" to 0xFFFFFFFF.toInt(),
    "warm" to 0xFFFFE3B3.toInt(),
    "mint" to 0xFF9FE8C1.toInt(),
    "sky" to 0xFFA8D8FF.toInt(),
    "pink" to 0xFFFFC2D4.toInt(),
    "ink" to 0xFF111114.toInt(),
)

var Store.floatingLyricStyle: FloatingLyricStyle
    get() = FloatingLyricStyle.fromId(getString("floatingLyricStyle", "capsule"))
    set(v) = putString("floatingLyricStyle", v.id)

/** 歌词字号 sp，13..24。 */
var Store.floatingLyricFontSp: Int
    get() = getInt("floatingLyricFontSp", 16).coerceIn(13, 24)
    set(v) = putInt("floatingLyricFontSp", v.coerceIn(13, 24))

var Store.floatingLyricColorId: String
    get() = getString("floatingLyricColorId", "white")
    set(v) = putString("floatingLyricColorId", v)

/** 底色不透明度 0..1（极简样式恒无底，此值不生效）。 */
var Store.floatingLyricBgAlpha: Float
    get() = getFloat("floatingLyricBgAlpha", 0.70f).coerceIn(0f, 1f)
    set(v) = putFloat("floatingLyricBgAlpha", v.coerceIn(0f, 1f))

/** 窗口宽度占屏宽比例 0.5..1.0。 */
var Store.floatingLyricWidthPct: Float
    get() = getFloat("floatingLyricWidthPct", 0.86f).coerceIn(0.5f, 1f)
    set(v) = putFloat("floatingLyricWidthPct", v.coerceIn(0.5f, 1f))

/**
 * 锁定穿透：开后窗口 FLAG_NOT_TOUCHABLE，点按直达下层应用，
 * 也不能拖动/双击/点关闭——只能回本页或通知栏关闭，页面须明说。
 */
var Store.floatingLyricLocked: Boolean
    get() = getBoolean("floatingLyricLocked", false)
    set(v) = putBoolean("floatingLyricLocked", v)

var Store.floatingLyricDoubleTap: FloatingLyricDoubleTap
    get() = FloatingLyricDoubleTap.fromId(getString("floatingLyricDoubleTap", "next"))
    set(v) = putString("floatingLyricDoubleTap", v.id)

/** 单击动作：toggle=播放/暂停，none=无（默认无，避免拖动误触）。 */
var Store.floatingLyricSingleTapToggle: Boolean
    get() = getBoolean("floatingLyricSingleTapToggle", false)
    set(v) = putBoolean("floatingLyricSingleTapToggle", v)

var Store.floatingLyricShowTitle: Boolean
    get() = getBoolean("floatingLyricShowTitle", true)
    set(v) = putBoolean("floatingLyricShowTitle", v)

var Store.floatingLyricShowNext: Boolean
    get() = getBoolean("floatingLyricShowNext", false)
    set(v) = putBoolean("floatingLyricShowNext", v)

/** 拖动后记住的位置（px，-1 = 默认居中靠上）。 */
var Store.floatingLyricPosX: Int
    get() = getInt("floatingLyricPosX", -1)
    set(v) = putInt("floatingLyricPosX", v)

var Store.floatingLyricPosY: Int
    get() = getInt("floatingLyricPosY", -1)
    set(v) = putInt("floatingLyricPosY", v)

// ---------------- 听歌挑战：打卡 / 每日猜歌 / 徽章 ----------------

/** 打卡门槛：今日真实聆听满 10 分钟才可打卡（防点一下就打卡刷天数）。 */
const val CHECKIN_MIN_LISTENED_MS: Long = 10 * 60_000L

/** 已打卡日期（epochDay 集合，本地时区）。 */
var Store.checkinDays: Set<Long>
    get() = getString("challengeCheckinDays", "")
        .split(',').mapNotNull { it.trim().toLongOrNull() }.toSet()
    set(v) = putString(
        "challengeCheckinDays",
        v.sorted().takeLast(730).joinToString(","),
    )

/** 每日猜歌记录："epochDay|mode|correct(0/1)|trackKey"，只留最近一次（今日题）。 */
var Store.dailyGuessRecord: String
    get() = getString("challengeDailyGuess", "")
    set(v) = putString("challengeDailyGuess", v)

/** 猜歌累计：答题总数 / 答对总数（每日题与练习都计入，真实作答才写）。 */
var Store.guessTotalCount: Int
    get() = getInt("challengeGuessTotal", 0)
    set(v) = putInt("challengeGuessTotal", v.coerceAtLeast(0))

var Store.guessCorrectCount: Int
    get() = getInt("challengeGuessCorrect", 0)
    set(v) = putInt("challengeGuessCorrect", v.coerceAtLeast(0))

/** 海报工坊累计生成（保存/分享成功才计）数，喂徽章。 */
var Store.posterMadeCount: Int
    get() = getInt("posterMadeCount", 0)
    set(v) = putInt("posterMadeCount", v.coerceAtLeast(0))

fun todayEpochDay(nowMs: Long = System.currentTimeMillis()): Long =
    java.time.Instant.ofEpochMilli(nowMs)
        .atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

/**
 * 连续天数（纯函数）：今天已在集合里从今天往回数；
 * 今天还没打卡/没听时从昨天往回数（连续记录先不断，与统计页口径一致）。
 */
fun streakOf(days: Set<Long>, today: Long): Int {
    var cursor = when {
        today in days -> today
        today - 1 in days -> today - 1
        else -> return 0
    }
    var streak = 0
    while (cursor in days) {
        streak++
        cursor--
    }
    return streak
}

/** 历史最长连续（纯函数）。 */
fun longestStreakOf(days: Set<Long>): Int {
    var best = 0
    var run = 0
    var prev = Long.MIN_VALUE
    for (d in days.sorted()) {
        run = if (d == prev + 1) run + 1 else 1
        if (run > best) best = run
        prev = d
    }
    return best
}

/** 今日真实聆听毫秒（按播放事件开始日归属，与 Stats.dailyMs 同口径）。 */
fun todayListenedMs(
    events: List<PlayEvent>,
    nowMs: Long = System.currentTimeMillis(),
): Long {
    val zone = ZoneId.systemDefault()
    val today = java.time.Instant.ofEpochMilli(nowMs)
        .atZone(zone).toLocalDate().toEpochDay()
    return events.filter {
        java.time.Instant.ofEpochMilli(it.at)
            .atZone(zone).toLocalDate().toEpochDay() == today
    }.sumOf { Stats.listenedMs(it) }
}

/** 播放事件覆盖的日期集合（听歌连续天数口径）。 */
fun listeningDays(events: List<PlayEvent>): Set<Long> {
    val zone = ZoneId.systemDefault()
    return events.map {
        java.time.Instant.ofEpochMilli(it.at)
            .atZone(zone).toLocalDate().toEpochDay()
    }.toSet()
}

/**
 * 每日题选题下标（纯函数）：同一天同一出题池恒定，
 * 明天自动换题；池子变了下标随之变（收藏增删后当日题可能换，
 * 已答记录按 trackKey 判定，不会重复计分）。
 */
fun dailyPickIndex(epochDay: Long, poolSize: Int): Int {
    if (poolSize <= 0) return -1
    var x = epochDay * 2654435761L
    x = x xor (x ushr 33)
    x *= -49064778989728563L
    x = x xor (x ushr 29)
    return ((x % poolSize) + poolSize).toInt() % poolSize
}

/** 成就徽章（全部由真实本地数据推导，progress 为当前真实进度文案）。 */
data class ChallengeBadge(
    val id: String,
    val title: String,
    val hint: String,
    val unlocked: Boolean,
    val progress: String,
)

fun challengeBadges(
    checkinStreak: Int,
    checkinTotal: Int,
    listeningStreak: Int,
    totalListenedMs: Long,
    totalPlays: Int,
    guessCorrect: Int,
    guessTotal: Int,
    posterMade: Int,
): List<ChallengeBadge> {
    val hours = totalListenedMs / 3_600_000.0
    fun badge(
        id: String, title: String, hint: String,
        unlocked: Boolean, progress: String,
    ) = ChallengeBadge(id, title, hint, unlocked, progress)
    return listOf(
        badge(
            "checkin-3", "三日之约", "连续打卡 3 天",
            checkinStreak >= 3 || checkinTotal >= 3,
            "连续 $checkinStreak 天 · 累计 $checkinTotal 天",
        ),
        badge(
            "checkin-7", "一周听友", "连续打卡 7 天",
            checkinStreak >= 7,
            "连续 $checkinStreak / 7 天",
        ),
        badge(
            "checkin-30", "月度常客", "连续打卡 30 天",
            checkinStreak >= 30,
            "连续 $checkinStreak / 30 天",
        ),
        badge(
            "listen-streak-7", "天天有歌", "连续 7 天都听过歌",
            listeningStreak >= 7,
            "连续听歌 $listeningStreak / 7 天",
        ),
        badge(
            "hours-10", "十小时俱乐部", "累计真实聆听 10 小时",
            hours >= 10.0,
            "已听 %.1f / 10 小时".format(hours),
        ),
        badge(
            "hours-100", "百小时老听众", "累计真实聆听 100 小时",
            hours >= 100.0,
            "已听 %.1f / 100 小时".format(hours),
        ),
        badge(
            "plays-100", "百次播放", "累计播放 100 次",
            totalPlays >= 100,
            "已播 $totalPlays / 100 次",
        ),
        badge(
            "guess-10", "猜歌新手", "累计猜对 10 首",
            guessCorrect >= 10,
            "猜对 $guessCorrect / 10 首（共答 $guessTotal 题）",
        ),
        badge(
            "guess-50", "前奏杀手", "累计猜对 50 首",
            guessCorrect >= 50,
            "猜对 $guessCorrect / 50 首",
        ),
        badge(
            "poster-1", "海报首作", "在海报工坊保存或分享 1 张歌词海报",
            posterMade >= 1,
            "已生成 $posterMade / 1 张",
        ),
        badge(
            "poster-10", "海报工匠", "累计生成 10 张歌词海报",
            posterMade >= 10,
            "已生成 $posterMade / 10 张",
        ),
    )
}
