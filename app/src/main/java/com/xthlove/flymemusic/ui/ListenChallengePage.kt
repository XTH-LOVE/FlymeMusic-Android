package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.CHECKIN_MIN_LISTENED_MS
import com.xthlove.flymemusic.data.ContentApi
import com.xthlove.flymemusic.data.Stats
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.challengeBadges
import com.xthlove.flymemusic.data.checkinDays
import com.xthlove.flymemusic.data.dailyGuessRecord
import com.xthlove.flymemusic.data.dailyPickIndex
import com.xthlove.flymemusic.data.guessCorrectCount
import com.xthlove.flymemusic.data.guessTotalCount
import com.xthlove.flymemusic.data.listeningDays
import com.xthlove.flymemusic.data.longestStreakOf
import com.xthlove.flymemusic.data.posterMadeCount
import com.xthlove.flymemusic.data.streakOf
import com.xthlove.flymemusic.data.todayEpochDay
import com.xthlove.flymemusic.data.todayListenedMs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * 听歌挑战：每日猜歌（前奏/歌词两种题面）+ 听歌打卡 + 成就徽章。
 *
 * 数据口径（真实本地，不刷数）：
 * - 打卡门槛：今日真实聆听满 10 分钟（播放事件口径）才可打卡，
 *   一天一次；连续天数按打卡日期算，听歌连续天数按播放事件算，
 *   两个数分开显示不混。
 * - 每日题：同一天同一出题池恒定一题（日期种子），答过即锁定，
 *   明天换题；练习题不限次。猜歌累计只记真实作答。
 * - 徽章全部由本地真实数据推导（见 challengeBadges），
 *   未解锁显示真实进度，不预置假进度。
 * - 出题池：收藏优先（≥4 首不同歌名），不足时用每日推荐/新歌；
 *   歌词题面取真实歌词行，取不到自动回落前奏题面并明说。
 */

private enum class ChallengeGuessMode(val label: String) {
    INTRO("听前奏"),
    LYRIC("看歌词"),
}

private enum class ChallengePhase { IDLE, LOADING, LISTENING, ANSWERING, REVEALED }

private data class ChallengeQuestion(
    val answer: Track,
    val options: List<Track>,
    val mode: ChallengeGuessMode,
    /** 歌词题面（真实歌词行，歌名已打码）；前奏题面为空。 */
    val lyricClue: String = "",
    val isDaily: Boolean,
)

@Composable
fun ListenChallengePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val scope = rememberCoroutineScope()
    val events by vm.store.events.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val playerState by vm.player.state.collectAsState()

    val today = todayEpochDay()
    val checkins = remember(settingsVer) { vm.store.checkinDays }
    val checkinStreak = streakOf(checkins, today)
    val checkinLongest = longestStreakOf(checkins)
    val checkedToday = today in checkins
    val todayMs = remember(events) { todayListenedMs(events) }
    val listenStreak = remember(events) { streakOf(listeningDays(events), today) }
    val guessTotal = remember(settingsVer) { vm.store.guessTotalCount }
    val guessCorrect = remember(settingsVer) { vm.store.guessCorrectCount }
    val badges = remember(
        checkinStreak, checkins.size, listenStreak, events, settingsVer,
    ) {
        challengeBadges(
            checkinStreak = checkinStreak,
            checkinTotal = checkins.size,
            listeningStreak = listenStreak,
            totalListenedMs = Stats.totalListenedMs(events),
            totalPlays = events.size,
            guessCorrect = guessCorrect,
            guessTotal = guessTotal,
            posterMade = vm.store.posterMadeCount,
        )
    }
    val unlockedCount = badges.count { it.unlocked }

    // 每日题记录："epochDay|mode|correct|trackKey"
    val dailyRecord = remember(settingsVer) { vm.store.dailyGuessRecord }
    val dailyDoneToday = dailyRecord.startsWith("$today|")
    val dailyCorrectToday = dailyDoneToday &&
        dailyRecord.split('|').getOrNull(2) == "1"

    var modeIdx by remember { mutableIntStateOf(0) }
    val mode = ChallengeGuessMode.entries[modeIdx]
    var phase by remember { mutableStateOf(ChallengePhase.IDLE) }
    var question by remember { mutableStateOf<ChallengeQuestion?>(null) }
    var pickedKey by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var snippetJob by remember { mutableStateOf<Job?>(null) }

    fun stopSnippet() {
        snippetJob?.cancel()
        snippetJob = null
    }

    fun playSnippet(q: ChallengeQuestion) {
        stopSnippet()
        phase = ChallengePhase.LISTENING
        vm.player.playQueue(listOf(q.answer), 0)
        snippetJob = scope.launch {
            var waited = 0L
            while (waited < 15_000) {
                val s = vm.player.state.value
                if (s.current?.key == q.answer.key && s.isPlaying) break
                if (s.error != null) break
                delay(200); waited += 200
            }
            if (vm.player.state.value.error != null) {
                error = "这首歌暂时播不了，换一题试试"
                phase = ChallengePhase.IDLE
                question = null
                return@launch
            }
            delay(5_000)
            if (vm.player.state.value.current?.key == q.answer.key) {
                vm.player.pause()
            }
            if (phase == ChallengePhase.LISTENING) {
                phase = ChallengePhase.ANSWERING
            }
        }
    }

    fun startQuestion(daily: Boolean) {
        stopSnippet()
        phase = ChallengePhase.LOADING
        error = null
        pickedKey = null
        scope.launch {
            try {
                val favPool = favorites.filter { it.source != "local" }
                    .distinctBy { it.name.trim() }
                val pool: List<Track> = if (favPool.size >= 4) {
                    favPool
                } else {
                    val dailySongs = try {
                        ContentApi.dailySongs()
                    } catch (e: Exception) {
                        emptyList()
                    }
                    val fresh = if (dailySongs.size >= 8) {
                        dailySongs
                    } else {
                        dailySongs + vm.netease.newSongs(30)
                    }
                    fresh.filter { vm.store.isSourceEnabled(it.source) }
                        .distinctBy { it.name.trim() }
                }
                if (pool.size < 4) {
                    error = "出题池不足 4 首不同歌名，先收藏几首或检查网络后再试"
                    phase = ChallengePhase.IDLE
                    return@launch
                }
                val answerIdx = if (daily) {
                    dailyPickIndex(today, pool.size)
                } else {
                    Random(System.nanoTime()).nextInt(pool.size)
                }
                val answer = pool[answerIdx]
                val rnd = if (daily) {
                    Random(today * 31L + answerIdx)
                } else {
                    Random(System.nanoTime())
                }
                val distractors = pool
                    .filter { it.name.trim() != answer.name.trim() }
                    .shuffled(rnd).take(3)
                val options = (distractors + answer).shuffled(rnd)

                // 歌词题面：取真实歌词行，挑一句信息量足的并打码歌名
                var clue = ""
                var effectiveMode = mode
                if (mode == ChallengeGuessMode.LYRIC) {
                    val lines = try {
                        vm.gd.lyric(answer)
                    } catch (e: Exception) {
                        emptyList()
                    }
                    val candidates = lines.map { it.text.trim() }
                        .filter { it.length in 6..40 }
                        .filter { !it.contains("作词") && !it.contains("作曲") }
                    clue = if (candidates.isEmpty()) {
                        ""
                    } else {
                        candidates[(today % candidates.size).toInt()
                            .coerceIn(0, candidates.lastIndex)]
                            .replace(answer.name, "＿＿")
                    }
                    if (clue.isBlank()) {
                        effectiveMode = ChallengeGuessMode.INTRO
                        error = "这首歌暂时没有可用歌词，本题改听前奏"
                    }
                }
                val q = ChallengeQuestion(
                    answer = answer,
                    options = options,
                    mode = effectiveMode,
                    lyricClue = clue,
                    isDaily = daily,
                )
                question = q
                if (effectiveMode == ChallengeGuessMode.INTRO) {
                    playSnippet(q)
                } else {
                    phase = ChallengePhase.ANSWERING
                }
            } catch (e: Exception) {
                error = e.message ?: "出题失败，稍后再试"
                phase = ChallengePhase.IDLE
            }
        }
    }

    fun pick(option: Track) {
        val q = question ?: return
        if (phase != ChallengePhase.ANSWERING) return
        stopSnippet()
        pickedKey = option.key
        val correct = option.key == q.answer.key
        // 真实作答才记账：累计 + 每日题锁定
        vm.store.guessTotalCount += 1
        if (correct) vm.store.guessCorrectCount += 1
        if (q.isDaily) {
            vm.store.dailyGuessRecord =
                "$today|${q.mode.name}|${if (correct) 1 else 0}|${q.answer.key}"
        }
        phase = ChallengePhase.REVEALED
    }

    val phaseNow = rememberUpdatedState(phase)
    DisposableEffect(Unit) {
        onDispose {
            snippetJob?.cancel()
            if (phaseNow.value == ChallengePhase.LISTENING) {
                vm.player.pause()
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "听歌挑战")
            Text(
                "每日一题猜歌、听满打卡、攒成就徽章。全部按真实听歌记录算，" +
                    "不刷数。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
        }

        // ---- 打卡 ----
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.CalendarMonth, null, tint = c.ink,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        SceneCardTitle("听歌打卡")
                        Spacer(Modifier.weight(1f))
                        Text(
                            "连续 $checkinStreak 天",
                            style = FlymeType.body,
                            fontWeight = FontWeight.SemiBold,
                            color = if (checkinStreak > 0) c.emerald else c.ink2,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    val todayMin = todayMs / 60_000L
                    val needMin = CHECKIN_MIN_LISTENED_MS / 60_000L
                    // 今日进度条
                    Box(
                        Modifier.fillMaxWidth().height(8.dp)
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.inset),
                    ) {
                        Box(
                            Modifier.fillMaxWidth(
                                (todayMs.toFloat() / CHECKIN_MIN_LISTENED_MS)
                                    .coerceIn(0f, 1f)
                            ).height(8.dp)
                                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(c.emerald),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            checkedToday ->
                                "今天已打卡 · 今日已听 $todayMin 分钟" +
                                    if (checkinLongest > checkinStreak) {
                                        " · 历史最长连续 $checkinLongest 天"
                                    } else {
                                        ""
                                    }
                            todayMs >= CHECKIN_MIN_LISTENED_MS ->
                                "今日已听 $todayMin 分钟，可以打卡了"
                            else ->
                                "今日已听 $todayMin / $needMin 分钟，" +
                                    "听满 $needMin 分钟即可打卡（按真实播放记录算）"
                        },
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Text(
                        "连续听歌 $listenStreak 天（按播放记录，与打卡分开算）" +
                            " · 累计打卡 ${checkins.size} 天",
                        style = FlymeType.micro, color = c.ink3,
                    )
                    Spacer(Modifier.height(14.dp))
                    if (checkedToday) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.Check, null, tint = c.emerald,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "今日打卡完成，明天继续",
                                style = FlymeType.body,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                        }
                    } else {
                        InkPillButton(
                            if (todayMs >= CHECKIN_MIN_LISTENED_MS) {
                                "今日打卡"
                            } else {
                                "还没听满 $needMin 分钟"
                            }
                        ) {
                            if (todayMs >= CHECKIN_MIN_LISTENED_MS) {
                                vm.store.checkinDays = checkins + today
                                vm.toast("打卡成功，连续 ${checkinStreak + 1} 天")
                            } else {
                                vm.toast(
                                    "今日真实聆听还差 " +
                                        "${needMin - todayMin} 分钟，听满再来打卡"
                                )
                            }
                        }
                    }
                    // 最近 7 天打卡点阵
                    Spacer(Modifier.height(16.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val weekLabels = listOf("一", "二", "三", "四", "五", "六", "日")
                        for (offset in 6 downTo 0) {
                            val day = today - offset
                            val done = day in checkins
                            val isToday = offset == 0
                            val dow = java.time.LocalDate.ofEpochDay(day)
                                .dayOfWeek.value // 1=周一
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    Modifier.size(34.dp).clip(CircleShape)
                                        .background(
                                            when {
                                                done -> c.emerald
                                                isToday -> c.inset
                                                else -> c.inset.copy(alpha = 0.55f)
                                            }
                                        )
                                        .then(
                                            if (isToday && !done) {
                                                Modifier.border(
                                                    1.5.dp, c.ink3, CircleShape,
                                                )
                                            } else {
                                                Modifier
                                            }
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (done) {
                                        Icon(
                                            Icons.Filled.Check, null,
                                            tint = Color.White,
                                            modifier = Modifier.size(17.dp),
                                        )
                                    } else {
                                        Text(
                                            weekLabels[dow - 1],
                                            style = FlymeType.micro,
                                            color = c.ink3,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    if (isToday) "今天" else "周${weekLabels[dow - 1]}",
                                    style = FlymeType.micro,
                                    color = if (isToday) c.ink else c.ink3,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // ---- 每日猜歌 ----
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.Quiz, null, tint = c.ink,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        SceneCardTitle("每日猜歌")
                        Spacer(Modifier.weight(1f))
                        Text(
                            "累计猜对 $guessCorrect / $guessTotal",
                            style = FlymeType.caption, color = c.ink2,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    SegmentedControl(
                        ChallengeGuessMode.entries.map { it.label },
                        modeIdx,
                    ) { modeIdx = it }
                    Spacer(Modifier.height(10.dp))
                    SceneNote(
                        when {
                            dailyDoneToday && dailyCorrectToday ->
                                "今日每日题已答对，明天换新题；下面可以继续练习。"
                            dailyDoneToday ->
                                "今日每日题已答过，明天换新题；下面可以继续练习。"
                            mode == ChallengeGuessMode.INTRO ->
                                "每日题全天同一首：听 5 秒前奏，从四个歌名里选。" +
                                    "游戏会占用当前播放队列。"
                            else ->
                                "每日题全天同一首：看一句真实歌词（歌名已打码），" +
                                    "从四个歌名里选。取不到歌词时自动改听前奏。"
                        }
                    )
                    error?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, style = FlymeType.caption, color = c.warn)
                    }
                    Spacer(Modifier.height(14.dp))
                    when (phase) {
                        ChallengePhase.IDLE -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (!dailyDoneToday) {
                                    InkPillButton("开始今日题") {
                                        startQuestion(daily = true)
                                    }
                                }
                                SceneActionChip(
                                    Icons.Outlined.Replay, "练习一题",
                                ) { startQuestion(daily = false) }
                            }
                        }
                        ChallengePhase.LOADING -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                FlymeLoadingIndicator(
                                    color = c.ink, modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text("正在出题…", style = FlymeType.caption, color = c.ink2)
                            }
                        }
                        else -> {
                            val q = question
                            if (q != null) {
                                ChallengeQuestionBody(
                                    vm = vm,
                                    q = q,
                                    phase = phase,
                                    pickedKey = pickedKey,
                                    loading = playerState.loading,
                                    onReplay = { playSnippet(q) },
                                    onPick = { pick(it) },
                                    onNext = {
                                        phase = ChallengePhase.IDLE
                                        question = null
                                        pickedKey = null
                                    },
                                    onPractice = { startQuestion(daily = false) },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // ---- 成就徽章 ----
        item {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.EmojiEvents, null, tint = c.ink,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "成就徽章", style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "已解锁 $unlockedCount / ${badges.size}",
                    style = FlymeType.caption, color = c.ink2,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(vertical = 6.dp)) {
                    badges.forEach { badge ->
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(46.dp).clip(CircleShape)
                                    .background(
                                        if (badge.unlocked) {
                                            c.emerald.copy(alpha = 0.16f)
                                        } else {
                                            c.inset
                                        }
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    if (badge.unlocked) {
                                        Icons.Outlined.EmojiEvents
                                    } else {
                                        Icons.Outlined.Lock
                                    },
                                    null,
                                    tint = if (badge.unlocked) c.emerald else c.ink3,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    badge.title,
                                    style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (badge.unlocked) c.ink else c.ink2,
                                )
                                Text(
                                    badge.hint,
                                    style = FlymeType.micro,
                                    color = c.ink3,
                                )
                            }
                            Text(
                                badge.progress,
                                style = FlymeType.micro,
                                color = if (badge.unlocked) c.emerald else c.ink3,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            SceneNote(
                "徽章进度全部来自本机真实记录：打卡天数、播放事件、" +
                    "猜歌作答与海报生成数。清掉播放历史后，相关进度会相应减少。",
            )
        }
    }
}

@Composable
private fun ChallengeQuestionBody(
    vm: AppViewModel,
    q: ChallengeQuestion,
    phase: ChallengePhase,
    pickedKey: String?,
    loading: Boolean,
    onReplay: () -> Unit,
    onPick: (Track) -> Unit,
    onNext: () -> Unit,
    onPractice: () -> Unit,
) {
    val c = LocalFlyme.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (phase == ChallengePhase.REVEALED) {
            CoverImage(vm.coverOf(q.answer), q.answer.name, 88, 20)
            Spacer(Modifier.height(10.dp))
            Text(
                "《${q.answer.name}》",
                style = FlymeType.sheetTitle,
                fontWeight = FontWeight.Bold, color = c.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                q.answer.artistText, style = FlymeType.caption,
                color = c.ink2,
            )
            Spacer(Modifier.height(6.dp))
            val correct = pickedKey == q.answer.key
            Text(
                when {
                    correct && q.isDaily -> "答对了，今日题完成"
                    correct -> "答对了"
                    q.isDaily -> "答错了，今日题到此为止，明天再来"
                    else -> "答错了，正确答案是它"
                },
                style = FlymeType.body,
                fontWeight = FontWeight.SemiBold,
                color = if (correct) c.emerald else c.warn,
            )
        } else if (q.mode == ChallengeGuessMode.LYRIC) {
            Text(
                "这句歌词出自哪首歌？",
                style = FlymeType.body,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                    .background(c.inset)
                    .padding(horizontal = 18.dp, vertical = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "「${q.lyricClue}」",
                    style = FlymeType.sheetTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
            }
        } else {
            Box(
                Modifier.size(88.dp).clip(CircleShape).background(c.inset),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "?", fontSize = 40.sp, lineHeight = 44.sp,
                    fontWeight = FontWeight.Bold, color = c.ink3,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                when {
                    phase == ChallengePhase.LISTENING && loading ->
                        "正在加载前奏…"
                    phase == ChallengePhase.LISTENING ->
                        "正在播放前奏（5 秒）…"
                    else -> "这是哪首歌？"
                },
                style = FlymeType.cardTitle,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
            Spacer(Modifier.height(10.dp))
            SceneActionChip(Icons.Outlined.Replay, "再听一次") { onReplay() }
        }
        Spacer(Modifier.height(16.dp))
        q.options.forEach { option ->
            val revealed = phase == ChallengePhase.REVEALED
            val isAnswer = option.key == q.answer.key
            val isPicked = option.key == pickedKey
            val borderColor = when {
                revealed && isAnswer -> c.emerald
                revealed && isPicked -> c.warn
                else -> c.hairline
            }
            Box(
                Modifier.fillMaxWidth().padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                    .background(c.surface)
                    .border(
                        1.5.dp, borderColor,
                        RoundedCornerShape(FlymeTokens.radiusInner),
                    )
                    .flymeClickable(
                        "选项《${option.name}》",
                        enabled = phase == ChallengePhase.ANSWERING,
                    ) { onPick(option) }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "《${option.name}》",
                            style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (revealed) {
                            Text(
                                option.artistText,
                                style = FlymeType.micro,
                                color = c.ink2,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (revealed && isAnswer) {
                        Icon(Icons.Filled.Check, null, tint = c.emerald)
                    } else if (revealed && isPicked) {
                        Icon(Icons.Filled.Close, null, tint = c.warn)
                    }
                }
            }
        }
        if (phase == ChallengePhase.REVEALED) {
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                InkPillButton("完成") { onNext() }
                SceneActionChip(Icons.Outlined.PlayArrow, "听完整首") {
                    vm.player.playQueue(listOf(q.answer), 0)
                }
                SceneActionChip(Icons.Outlined.Replay, "练习一题") { onPractice() }
            }
        }
    }
}
