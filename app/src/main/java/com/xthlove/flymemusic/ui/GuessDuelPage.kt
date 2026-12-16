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
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.Batch4AStore
import com.xthlove.flymemusic.data.ContentApi
import com.xthlove.flymemusic.data.DuelRecord
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.duelScore
import com.xthlove.flymemusic.data.duelWinner
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.random.Random

/**
 * 38. 双人猜歌对战：同一台手机两人轮流，听真实歌曲前奏四选一。
 * 每题先交接（把手机交给答题人，选项不提前露出），轮次交替、
 * 分别计分/连对，结束结算胜负并把战绩存本地（同名视为同一人）。
 * 出题池与单人猜歌同口径：收藏或每日推荐/新歌，都是真实歌曲；
 * 游戏占用播放队列，页面明说。
 */

private enum class DuelPhase {
    SETUP, LOADING, HANDOVER, LISTENING, ANSWERING, REVEALED, FINISHED,
}

private data class DuelQuestion(val answer: Track, val options: List<Track>)

@Composable
fun GuessDuelPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { Batch4AStore.get(context) }
    val favorites by vm.store.favorites.collectAsState()
    val duels by store.duels.collectAsState()
    val playerState by vm.player.state.collectAsState()

    var nameA by remember { mutableStateOf("玩家一") }
    var nameB by remember { mutableStateOf("玩家二") }
    var sourceIdx by remember { mutableIntStateOf(if (favorites.size >= 4) 0 else 1) }
    var difficultyIdx by remember { mutableIntStateOf(1) } // 0简单8s 1普通5s 2困难3s
    val snippetSec = listOf(8, 5, 3)[difficultyIdx]
    var roundsIdx by remember { mutableIntStateOf(1) } // 每人 3 / 5 题
    val roundsEach = listOf(3, 5)[roundsIdx]

    var phase by remember { mutableStateOf(DuelPhase.SETUP) }
    var error by remember { mutableStateOf<String?>(null) }
    var questions by remember { mutableStateOf<List<DuelQuestion>>(emptyList()) }
    var round by remember { mutableIntStateOf(0) }
    var scoreA by remember { mutableIntStateOf(0) }
    var scoreB by remember { mutableIntStateOf(0) }
    var correctA by remember { mutableIntStateOf(0) }
    var correctB by remember { mutableIntStateOf(0) }
    var streakA by remember { mutableIntStateOf(0) }
    var streakB by remember { mutableIntStateOf(0) }
    var pickedKey by remember { mutableStateOf<String?>(null) }
    var replays by remember { mutableIntStateOf(0) }
    var lastGain by remember { mutableIntStateOf(0) }
    var remainSec by remember { mutableIntStateOf(20) }
    var answerStartAt by remember { mutableStateOf(0L) }
    var snippetJob by remember { mutableStateOf<Job?>(null) }
    var timerJob by remember { mutableStateOf<Job?>(null) }

    val question = questions.getOrNull(round)
    val currentPlayer = round % 2 // 0 = A，1 = B，交替答题
    val currentName = if (currentPlayer == 0) nameA else nameB
    val nextName = if (currentPlayer == 0) nameB else nameA

    fun stopJobs() {
        snippetJob?.cancel(); snippetJob = null
        timerJob?.cancel(); timerJob = null
    }

    fun playSnippet(q: DuelQuestion) {
        stopJobs()
        phase = DuelPhase.LISTENING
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
                error = "这首歌暂时播不了，本题作废，不计分"
                pickedKey = ""
                lastGain = 0
                phase = DuelPhase.REVEALED
                return@launch
            }
            delay(snippetSec * 1000L)
            if (vm.player.state.value.current?.key == q.answer.key) vm.player.pause()
            if (phase == DuelPhase.LISTENING) {
                phase = DuelPhase.ANSWERING
                answerStartAt = System.currentTimeMillis()
                remainSec = 20
                timerJob = scope.launch {
                    while (remainSec > 0 && phase == DuelPhase.ANSWERING) {
                        delay(1000)
                        if (phase == DuelPhase.ANSWERING) remainSec -= 1
                    }
                    if (phase == DuelPhase.ANSWERING) {
                        pickedKey = ""
                        lastGain = 0
                        if (currentPlayer == 0) streakA = 0 else streakB = 0
                        phase = DuelPhase.REVEALED
                    }
                }
            }
        }
    }

    fun startGame() {
        val a = nameA.trim().ifBlank { "玩家一" }
        val b = nameB.trim().ifBlank { "玩家二" }
        nameA = a; nameB = b
        stopJobs()
        phase = DuelPhase.LOADING
        error = null
        scope.launch {
            try {
                val pool: List<Track> = if (sourceIdx == 0) {
                    favorites.filter { it.source != "local" }
                } else {
                    val daily = try {
                        ContentApi.dailySongs()
                    } catch (_: Exception) {
                        emptyList()
                    }
                    val fresh = if (daily.size >= 12) daily
                    else daily + vm.netease.newSongs(30)
                    fresh.filter { vm.store.isSourceEnabled(it.source) }
                }
                val distinct = pool.distinctBy { it.name.trim() }
                val total = roundsEach * 2
                if (distinct.size < maxOf(4, total)) {
                    error = if (sourceIdx == 0) {
                        "收藏里不同歌名的在线歌曲不足 ${maxOf(4, total)} 首，" +
                            "先收藏几首、减少题数或改用推荐出题"
                    } else {
                        "推荐歌曲暂时拿不到，检查网络后再试"
                    }
                    phase = DuelPhase.SETUP
                    return@launch
                }
                val rnd = Random(System.nanoTime())
                val answers = distinct.shuffled(rnd).take(total)
                questions = answers.map { ans ->
                    val distractors = distinct
                        .filter { it.name.trim() != ans.name.trim() }
                        .shuffled(rnd).take(3)
                    DuelQuestion(ans, (distractors + ans).shuffled(rnd))
                }
                round = 0
                scoreA = 0; scoreB = 0
                correctA = 0; correctB = 0
                streakA = 0; streakB = 0
                pickedKey = null; replays = 0; lastGain = 0
                phase = DuelPhase.HANDOVER
            } catch (e: Exception) {
                error = e.message ?: "出题失败，稍后再试"
                phase = DuelPhase.SETUP
            }
        }
    }

    fun pick(option: Track) {
        val q = question ?: return
        if (phase != DuelPhase.ANSWERING) return
        timerJob?.cancel()
        pickedKey = option.key
        val streakBefore = if (currentPlayer == 0) streakA else streakB
        if (option.key == q.answer.key) {
            lastGain = (duelScore(
                snippetSec, System.currentTimeMillis() - answerStartAt, streakBefore,
            ) - replays * 15).coerceAtLeast(10)
            if (currentPlayer == 0) {
                scoreA += lastGain; correctA += 1; streakA += 1
            } else {
                scoreB += lastGain; correctB += 1; streakB += 1
            }
        } else {
            lastGain = 0
            if (currentPlayer == 0) streakA = 0 else streakB = 0
        }
        phase = DuelPhase.REVEALED
    }

    fun nextRound() {
        if (round + 1 >= questions.size) {
            phase = DuelPhase.FINISHED
            store.addDuel(
                DuelRecord(
                    id = UUID.randomUUID().toString(),
                    nameA = nameA, nameB = nameB,
                    scoreA = scoreA, scoreB = scoreB,
                    correctA = correctA, correctB = correctB,
                    roundsEach = roundsEach,
                ),
            )
        } else {
            round += 1
            pickedKey = null; replays = 0; lastGain = 0; error = null
            phase = DuelPhase.HANDOVER
        }
    }

    val phaseNow = rememberUpdatedState(phase)
    DisposableEffect(Unit) {
        onDispose {
            snippetJob?.cancel(); timerJob?.cancel()
            if (phaseNow.value == DuelPhase.LISTENING ||
                phaseNow.value == DuelPhase.ANSWERING
            ) {
                vm.player.pause()
            }
        }
    }

    @Composable
    fun ScoreBoard() {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(
                Triple(nameA, scoreA, streakA),
                Triple(nameB, scoreB, streakB),
            ).forEachIndexed { idx, (name, score, streak) ->
                val active = phase != DuelPhase.FINISHED && currentPlayer == idx
                Box(
                    Modifier.weight(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (active) c.ink else c.surface)
                        .border(
                            1.dp, if (active) c.ink else c.hairline,
                            RoundedCornerShape(18.dp),
                        )
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Column {
                        Text(
                            name + if (active) " · 答题中" else "",
                            fontSize = 13.sp, lineHeight = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (active) c.onInk else c.ink2,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "$score 分" + if (streak >= 2) " · 连对 $streak" else "",
                            fontSize = 20.sp, lineHeight = 25.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (active) c.onInk else c.ink,
                        )
                    }
                }
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "双人猜歌对战")
            Text(
                "两个人轮流听前奏猜歌名，答得越快、连对越多，分越高。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
        }

        when (phase) {
            DuelPhase.SETUP, DuelPhase.LOADING -> item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        SceneCardTitle("两位玩家")
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = nameA,
                                onValueChange = { if (it.length <= 8) nameA = it },
                                label = { Text("玩家一") }, singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = nameB,
                                onValueChange = { if (it.length <= 8) nameB = it },
                                label = { Text("玩家二") }, singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        val winsA = store.duelWins(nameA.trim())
                        val winsB = store.duelWins(nameB.trim())
                        if (winsA > 0 || winsB > 0) {
                            Spacer(Modifier.height(8.dp))
                            SceneNote(
                                "历史胜场（同名累计）：${nameA.trim()} $winsA 胜 · " +
                                    "${nameB.trim()} $winsB 胜",
                            )
                        }
                        Spacer(Modifier.height(16.dp))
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
                        Spacer(Modifier.height(16.dp))
                        SceneCardTitle("题数")
                        Spacer(Modifier.height(10.dp))
                        SegmentedControl(
                            listOf("每人 3 题", "每人 5 题"),
                            roundsIdx,
                        ) { roundsIdx = it }
                        Spacer(Modifier.height(14.dp))
                        SceneNote(
                            "两人交替答题，每题 20 秒；重听一次扣 15 分。" +
                                "游戏会占用当前播放队列，开始后正在播的歌会被换掉。",
                        )
                        error?.let {
                            Spacer(Modifier.height(10.dp))
                            Text(it, fontSize = 13.sp, lineHeight = 17.sp, color = c.warn)
                        }
                        Spacer(Modifier.height(14.dp))
                        if (phase == DuelPhase.LOADING) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    color = c.ink, modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text("正在出题…", fontSize = 14.sp, color = c.ink2)
                            }
                        } else {
                            InkPillButton("开始对战") { startGame() }
                        }
                    }
                }
                if (duels.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    SectionTitle("最近战绩")
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            duels.take(5).forEach { d ->
                                Text(
                                    "${d.nameA} ${d.scoreA} : ${d.scoreB} ${d.nameB}" +
                                        when (d.winner) {
                                            0 -> " · ${d.nameA} 胜"
                                            1 -> " · ${d.nameB} 胜"
                                            else -> " · 平局"
                                        },
                                    fontSize = 14.sp, lineHeight = 20.sp, color = c.ink,
                                )
                            }
                        }
                    }
                }
            }

            DuelPhase.FINISHED -> item {
                val winner = duelWinner(scoreA, scoreB)
                ScoreBoard()
                Spacer(Modifier.height(14.dp))
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            Icons.Outlined.EmojiEvents, null, tint = c.emerald,
                            modifier = Modifier.size(44.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            when (winner) {
                                0 -> "$nameA 赢了"
                                1 -> "$nameB 赢了"
                                else -> "平局"
                            },
                            fontSize = 30.sp, lineHeight = 36.sp,
                            fontWeight = FontWeight.Bold, color = c.ink,
                        )
                        Text(
                            "$nameA $scoreA 分（答对 $correctA/$roundsEach） · " +
                                "$nameB $scoreB 分（答对 $correctB/$roundsEach）",
                            fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            InkPillButton("再来一局") { startGame() }
                            SceneActionChip(Icons.Outlined.PlayArrow, "播放我的收藏") {
                                if (favorites.isNotEmpty()) {
                                    vm.player.playQueue(favorites.shuffled(), 0)
                                    vm.toast("已随机播放收藏")
                                } else {
                                    vm.toast("收藏是空的")
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        SceneActionChip(Icons.Outlined.Replay, "换人 / 改设置") {
                            phase = DuelPhase.SETUP
                        }
                    }
                }
            }

            else -> item {
                val q = question
                if (q != null) {
                    ScoreBoard()
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "第 ${round + 1} / ${questions.size} 题 · " +
                            "${currentName}的第 ${round / 2 + 1} 题",
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(14.dp))

                    when (phase) {
                        DuelPhase.HANDOVER -> {
                            FlymeCard(Modifier.fillMaxWidth()) {
                                Column(
                                    Modifier.padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text(
                                        "把手机交给 $currentName",
                                        fontSize = 22.sp, lineHeight = 28.sp,
                                        fontWeight = FontWeight.Bold, color = c.ink,
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        "准备好后点开始，会播放 $snippetSec 秒前奏，" +
                                            "然后四选一，20 秒内作答。",
                                        fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                                    )
                                    Spacer(Modifier.height(18.dp))
                                    InkPillButton("$currentName 开始听前奏") {
                                        playSnippet(q)
                                    }
                                }
                            }
                        }

                        else -> {
                            FlymeCard(Modifier.fillMaxWidth()) {
                                Column(
                                    Modifier.padding(20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    if (phase == DuelPhase.REVEALED) {
                                        CoverImage(
                                            vm.coverOf(q.answer), q.answer.name, 96, 20,
                                        )
                                        Spacer(Modifier.height(12.dp))
                                        Text(
                                            "《${q.answer.name}》",
                                            fontSize = 20.sp, lineHeight = 26.sp,
                                            fontWeight = FontWeight.Bold, color = c.ink,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            q.answer.artistText,
                                            fontSize = 14.sp, lineHeight = 19.sp,
                                            color = c.ink2,
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            when {
                                                pickedKey == q.answer.key ->
                                                    "$currentName 答对了 +$lastGain 分"
                                                error != null -> "本题作废"
                                                pickedKey.isNullOrEmpty() ->
                                                    "$currentName 超时了，正确答案是它"
                                                else -> "$currentName 答错了，正确答案是它"
                                            },
                                            fontSize = 15.sp, lineHeight = 20.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (pickedKey == q.answer.key) {
                                                c.emerald
                                            } else {
                                                c.warn
                                            },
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
                                            Text(
                                                "?", fontSize = 44.sp,
                                                fontWeight = FontWeight.Bold, color = c.ink3,
                                            )
                                        }
                                        Spacer(Modifier.height(12.dp))
                                        Text(
                                            when (phase) {
                                                DuelPhase.LISTENING ->
                                                    if (playerState.loading) {
                                                        "正在加载前奏…"
                                                    } else {
                                                        "$currentName 正在听前奏（$snippetSec 秒）…"
                                                    }
                                                else -> "$currentName，这是哪首歌？还剩 $remainSec 秒"
                                            },
                                            fontSize = 16.sp, lineHeight = 21.sp,
                                            fontWeight = FontWeight.SemiBold, color = c.ink,
                                        )
                                        Spacer(Modifier.height(10.dp))
                                        SceneActionChip(
                                            Icons.Outlined.Replay,
                                            if (phase == DuelPhase.LISTENING) {
                                                "重听前奏"
                                            } else {
                                                "再听一次（-15 分）"
                                            },
                                        ) {
                                            if (phase == DuelPhase.ANSWERING) replays += 1
                                            playSnippet(q)
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(14.dp))

                            if (phase == DuelPhase.ANSWERING ||
                                phase == DuelPhase.REVEALED
                            ) {
                                q.options.forEach { option ->
                                    val revealed = phase == DuelPhase.REVEALED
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
                                            .border(
                                                1.5.dp, borderColor,
                                                RoundedCornerShape(18.dp),
                                            )
                                            .flymeClickable(
                                                "选项《${option.name}》",
                                                enabled = phase == DuelPhase.ANSWERING,
                                            ) { pick(option) }
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    "《${option.name}》",
                                                    fontSize = 16.sp, lineHeight = 20.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = c.ink, maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (revealed) {
                                                    Text(
                                                        option.artistText,
                                                        fontSize = 13.sp, lineHeight = 17.sp,
                                                        color = c.ink2, maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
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
                            }

                            if (phase == DuelPhase.REVEALED) {
                                Spacer(Modifier.height(4.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    InkPillButton(
                                        if (round + 1 >= questions.size) {
                                            "看结算"
                                        } else {
                                            "下一题交给 $nextName"
                                        },
                                    ) { nextRound() }
                                    SceneActionChip(
                                        Icons.Outlined.PlayArrow, "听完整首",
                                    ) {
                                        vm.player.playQueue(listOf(q.answer), 0)
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            SceneNote(
                                "片段是歌曲真实开头；加载直链的时间不计入前奏长度。" +
                                    "选项歌手名在揭晓后才显示，避免靠歌手猜。",
                            )
                        }
                    }
                }
            }
        }
    }
}
