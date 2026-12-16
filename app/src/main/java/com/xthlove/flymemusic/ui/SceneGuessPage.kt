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
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.CircularProgressIndicator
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
import com.xthlove.flymemusic.data.ContentApi
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * 11. 猜歌游戏：从收藏/推荐真实歌曲出题，播放前奏片段，
 * 四选一猜歌名，计分 + 连对奖励 + 结算。
 *
 * 出题池：收藏（≥4 首不同歌名才可用）或每日推荐/新歌（真实接口）。
 * 片段就是歌曲开头 snippetSec 秒（真实播放，播完自动暂停）；
 * 游戏会占用播放队列，开始前页面明说，结束后可一键恢复收藏队列。
 */

/** 计分（纯函数，可单测）：基础分随片段变短而升高，答得快有加分，
 *  连对有奖励，重听扣分，下限 10 分。 */
internal fun sceneGuessScore(
    snippetSec: Int,
    answerMs: Long,
    streakBefore: Int,
    replays: Int,
): Int {
    val base = when {
        snippetSec <= 3 -> 150
        snippetSec <= 5 -> 120
        else -> 100
    }
    val speedBonus = (30 - (answerMs / 1000).toInt()).coerceIn(0, 30)
    val streakBonus = (streakBefore * 10).coerceAtMost(50)
    return (base + speedBonus + streakBonus - replays * 15).coerceAtLeast(10)
}

private enum class GuessPhase { SETUP, LOADING, LISTENING, ANSWERING, REVEALED, FINISHED }

private data class GuessQuestion(val answer: Track, val options: List<Track>)

@Composable
fun SceneGuessPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val scope = rememberCoroutineScope()
    val favorites by vm.store.favorites.collectAsState()
    val playerState by vm.player.state.collectAsState()

    var sourceIdx by remember { mutableIntStateOf(if (favorites.size >= 4) 0 else 1) }
    var difficultyIdx by remember { mutableIntStateOf(1) } // 0简单8s 1普通5s 2困难3s
    val snippetSec = listOf(8, 5, 3)[difficultyIdx]
    var phase by remember { mutableStateOf(GuessPhase.SETUP) }
    var error by remember { mutableStateOf<String?>(null) }
    var questions by remember { mutableStateOf<List<GuessQuestion>>(emptyList()) }
    var round by remember { mutableIntStateOf(0) }
    var score by remember { mutableIntStateOf(0) }
    var streak by remember { mutableIntStateOf(0) }
    var bestStreak by remember { mutableIntStateOf(0) }
    var correctCount by remember { mutableIntStateOf(0) }
    var pickedKey by remember { mutableStateOf<String?>(null) }
    var replays by remember { mutableIntStateOf(0) }
    var lastGain by remember { mutableIntStateOf(0) }
    var remainSec by remember { mutableIntStateOf(20) }
    var answerStartAt by remember { mutableStateOf(0L) }
    var bestScore by remember {
        mutableIntStateOf(vm.store.getInt("sceneGuessBestScore", 0))
    }
    var snippetJob by remember { mutableStateOf<Job?>(null) }
    var timerJob by remember { mutableStateOf<Job?>(null) }

    val question = questions.getOrNull(round)

    fun stopJobs() {
        snippetJob?.cancel(); snippetJob = null
        timerJob?.cancel(); timerJob = null
    }

    fun playSnippet(q: GuessQuestion) {
        stopJobs()
        phase = GuessPhase.LISTENING
        vm.player.playQueue(listOf(q.answer), 0)
        snippetJob = scope.launch {
            // 等真正出声再计片段时长，解析直链的时间不算进前奏
            var waited = 0L
            while (waited < 15_000) {
                val s = vm.player.state.value
                if (s.current?.key == q.answer.key && s.isPlaying) break
                if (s.error != null) break
                delay(200); waited += 200
            }
            if (vm.player.state.value.error != null) {
                error = "这首歌暂时播不了，已跳过本题"
                phase = GuessPhase.REVEALED
                pickedKey = ""
                return@launch
            }
            delay(snippetSec * 1000L)
            if (vm.player.state.value.current?.key == q.answer.key) vm.player.pause()
            if (phase == GuessPhase.LISTENING) {
                phase = GuessPhase.ANSWERING
                answerStartAt = System.currentTimeMillis()
                remainSec = 20
                timerJob = scope.launch {
                    while (remainSec > 0 && phase == GuessPhase.ANSWERING) {
                        delay(1000)
                        if (phase == GuessPhase.ANSWERING) remainSec -= 1
                    }
                    if (phase == GuessPhase.ANSWERING) {
                        // 超时按答错结算
                        pickedKey = ""
                        streak = 0
                        lastGain = 0
                        phase = GuessPhase.REVEALED
                    }
                }
            }
        }
    }

    fun startGame() {
        stopJobs()
        phase = GuessPhase.LOADING
        error = null
        scope.launch {
            try {
                val pool: List<Track> = if (sourceIdx == 0) {
                    favorites.filter { it.source != "local" }
                } else {
                    val daily = try { ContentApi.dailySongs() } catch (e: Exception) {
                        emptyList()
                    }
                    val fresh = if (daily.size >= 8) daily else
                        daily + vm.netease.newSongs(30)
                    fresh.filter { vm.store.isSourceEnabled(it.source) }
                }
                val distinct = pool.distinctBy { it.name.trim() }
                if (distinct.size < 4) {
                    error = if (sourceIdx == 0)
                        "收藏里不同歌名的在线歌曲不足 4 首，先收藏几首或改用推荐出题"
                    else "推荐歌曲暂时拿不到，检查网络后再试"
                    phase = GuessPhase.SETUP
                    return@launch
                }
                val rnd = Random(System.nanoTime())
                val answers = distinct.shuffled(rnd).take(10)
                questions = answers.map { ans ->
                    val distractors = distinct
                        .filter { it.name.trim() != ans.name.trim() }
                        .shuffled(rnd).take(3)
                    GuessQuestion(ans, (distractors + ans).shuffled(rnd))
                }
                round = 0; score = 0; streak = 0; bestStreak = 0
                correctCount = 0; pickedKey = null; replays = 0; lastGain = 0
                playSnippet(questions[0])
            } catch (e: Exception) {
                error = e.message ?: "出题失败，稍后再试"
                phase = GuessPhase.SETUP
            }
        }
    }

    fun pick(option: Track) {
        val q = question ?: return
        if (phase != GuessPhase.ANSWERING) return
        timerJob?.cancel()
        pickedKey = option.key
        if (option.key == q.answer.key) {
            lastGain = sceneGuessScore(
                snippetSec, System.currentTimeMillis() - answerStartAt, streak, replays)
            score += lastGain
            streak += 1
            bestStreak = maxOf(bestStreak, streak)
            correctCount += 1
        } else {
            lastGain = 0
            streak = 0
        }
        phase = GuessPhase.REVEALED
    }

    fun nextRound() {
        if (round + 1 >= questions.size) {
            phase = GuessPhase.FINISHED
            if (score > bestScore) {
                bestScore = score
                vm.store.putInt("sceneGuessBestScore", score)
            }
        } else {
            round += 1
            pickedKey = null; replays = 0; lastGain = 0
            playSnippet(questions[round])
        }
    }

    val phaseNow = rememberUpdatedState(phase)
    DisposableEffect(Unit) {
        onDispose {
            snippetJob?.cancel(); timerJob?.cancel()
            // 离开页面别让题目片段继续播（队列已被游戏占用）
            if (phaseNow.value == GuessPhase.LISTENING ||
                phaseNow.value == GuessPhase.ANSWERING
            ) {
                vm.player.pause()
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "猜歌游戏")
            Text(
                "听一小段前奏，从四个歌名里选出正确答案。答得越快、连对越多，分越高。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
        }

        when (phase) {
            GuessPhase.SETUP, GuessPhase.LOADING -> item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        SceneCardTitle("出题来源")
                        Spacer(Modifier.height(10.dp))
                        SegmentedControl(
                            listOf("我的收藏 ${favorites.size} 首", "每日推荐"),
                            sourceIdx,
                        ) { sourceIdx = it }
                        Spacer(Modifier.height(16.dp))
                        SceneCardTitle("前奏长度")
                        Spacer(Modifier.height(10.dp))
                        SegmentedControl(
                            listOf("简单 8 秒", "普通 5 秒", "困难 3 秒"),
                            difficultyIdx,
                        ) { difficultyIdx = it }
                        Spacer(Modifier.height(14.dp))
                        SceneNote("每局 10 题，每题 20 秒作答；重听一次扣 15 分。" +
                            "游戏会占用当前播放队列，开始后正在播的歌会被换掉。" +
                            if (bestScore > 0) " 历史最高 $bestScore 分。" else "")
                        error?.let {
                            Spacer(Modifier.height(10.dp))
                            Text(it, fontSize = 13.sp, lineHeight = 17.sp, color = c.warn)
                        }
                        Spacer(Modifier.height(14.dp))
                        if (phase == GuessPhase.LOADING) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    color = c.ink, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(10.dp))
                                Text("正在出题…", fontSize = 14.sp, color = c.ink2)
                            }
                        } else {
                            InkPillButton("开始游戏") { startGame() }
                        }
                    }
                }
            }

            GuessPhase.FINISHED -> item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Icons.Outlined.EmojiEvents, null, tint = c.emerald,
                            modifier = Modifier.size(44.dp))
                        Spacer(Modifier.height(10.dp))
                        Text("$score 分", fontSize = 34.sp, lineHeight = 40.sp,
                            fontWeight = FontWeight.Bold, color = c.ink)
                        Text(
                            "答对 $correctCount / ${questions.size} 题 · 最高连对 $bestStreak" +
                                if (score >= bestScore && score > 0) " · 新纪录" else
                                    " · 历史最高 $bestScore 分",
                            fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            InkPillButton("再来一局") { startGame() }
                            SceneActionChip(Icons.Outlined.PlayArrow, "播放我的收藏") {
                                if (favorites.isNotEmpty()) {
                                    vm.player.playQueue(
                                        favorites.shuffled(), 0)
                                    vm.toast("已随机播放收藏")
                                } else vm.toast("收藏是空的")
                            }
                        }
                    }
                }
            }

            else -> item {
                val q = question
                if (q != null) {
                    // 进度与分数
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("第 ${round + 1} / ${questions.size} 题",
                            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                        Text("$score 分" + if (streak >= 2) " · 连对 $streak" else "",
                            fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            color = if (streak >= 2) c.emerald else c.ink)
                    }
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier.fillMaxWidth().height(6.dp)
                            .clip(RoundedCornerShape(999.dp)).background(c.inset),
                    ) {
                        Box(
                            Modifier.fillMaxWidth(
                                (round + if (phase == GuessPhase.REVEALED) 1 else 0)
                                    .toFloat() / questions.size.coerceAtLeast(1))
                                .height(6.dp).clip(RoundedCornerShape(999.dp))
                                .background(c.emerald),
                        )
                    }
                    Spacer(Modifier.height(14.dp))

                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (phase == GuessPhase.REVEALED) {
                                CoverImage(vm.coverOf(q.answer), q.answer.name, 96, 20)
                                Spacer(Modifier.height(12.dp))
                                Text("《${q.answer.name}》", fontSize = 20.sp,
                                    lineHeight = 26.sp, fontWeight = FontWeight.Bold,
                                    color = c.ink, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Text(q.answer.artistText, fontSize = 14.sp,
                                    lineHeight = 19.sp, color = c.ink2)
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    when {
                                        pickedKey == q.answer.key -> "答对了 +$lastGain 分"
                                        pickedKey.isNullOrEmpty() -> "超时了，正确答案是它"
                                        else -> "答错了，正确答案是它"
                                    },
                                    fontSize = 15.sp, lineHeight = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (pickedKey == q.answer.key) c.emerald else c.warn,
                                )
                                error?.let {
                                    Spacer(Modifier.height(6.dp))
                                    SceneNote(it)
                                }
                            } else {
                                Box(
                                    Modifier.size(96.dp).clip(CircleShape)
                                        .background(c.inset),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("?", fontSize = 44.sp, fontWeight = FontWeight.Bold,
                                        color = c.ink3)
                                }
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    when (phase) {
                                        GuessPhase.LISTENING ->
                                            if (playerState.loading) "正在加载前奏…"
                                            else "正在播放前奏（$snippetSec 秒）…"
                                        else -> "这是哪首歌？还剩 $remainSec 秒"
                                    },
                                    fontSize = 16.sp, lineHeight = 21.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                                Spacer(Modifier.height(10.dp))
                                SceneActionChip(
                                    Icons.Outlined.Replay,
                                    if (phase == GuessPhase.LISTENING) "重听前奏" else "再听一次（-15 分）",
                                ) {
                                    if (phase == GuessPhase.ANSWERING) replays += 1
                                    playSnippet(q)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))

                    // 四选一
                    q.options.forEach { option ->
                        val revealed = phase == GuessPhase.REVEALED
                        val isAnswer = option.key == q.answer.key
                        val isPicked = option.key == pickedKey
                        val borderColor = when {
                            revealed && isAnswer -> c.emerald
                            revealed && isPicked -> c.warn
                            else -> c.hairline
                        }
                        Box(
                            Modifier.fillMaxWidth().padding(bottom = 10.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(c.surface)
                                .border(1.5.dp, borderColor, RoundedCornerShape(18.dp))
                                .flymeClickable(
                                    "选项《${option.name}》",
                                    enabled = phase == GuessPhase.ANSWERING,
                                ) { pick(option) }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("《${option.name}》", fontSize = 16.sp,
                                        lineHeight = 20.sp,
                                        fontWeight = FontWeight.SemiBold, color = c.ink,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (revealed) {
                                        Text(option.artistText, fontSize = 13.sp,
                                            lineHeight = 17.sp, color = c.ink2,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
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

                    if (phase == GuessPhase.REVEALED) {
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            InkPillButton(
                                if (round + 1 >= questions.size) "看结算" else "下一题",
                            ) { nextRound() }
                            SceneActionChip(Icons.Outlined.PlayArrow, "听完整首") {
                                vm.player.playQueue(listOf(q.answer), 0)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    SceneNote("片段是歌曲真实开头；加载直链的时间不计入前奏长度。" +
                        "选项歌手名在揭晓后才显示，避免靠歌手猜。")
                }
            }
        }
    }
}
