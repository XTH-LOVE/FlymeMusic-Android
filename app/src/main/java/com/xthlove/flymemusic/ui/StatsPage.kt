package com.xthlove.flymemusic.ui

import android.content.Intent
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import com.xthlove.flymemusic.ai.AiClient
import com.xthlove.flymemusic.ai.AiTextCleaner
import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.Stats
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * 统计数字滚动：入场/切换周月年时从当前值滚到真值
 * （FlymeMotion.tweenReveal 强减速落点，终值与真值严格相等）；
 * 减少动效或 App 退后台直接 snap 真值，不跑动画不空转。
 * 调用方在页面层 remember，列表滚动卸载卡片时不重播。
 */
@Composable
private fun rememberCountUp(target: Float, motion: Boolean, resumed: Boolean): Float {
    val anim = remember { Animatable(0f) }
    LaunchedEffect(target, motion, resumed) {
        if (!motion || !resumed) anim.snapTo(target)
        else if (anim.value != target) anim.animateTo(target, FlymeMotion.tweenReveal())
    }
    return anim.value
}

@Composable
fun StatsPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val events by vm.store.events.collectAsState()
    val context = LocalContext.current
    val year = Calendar.getInstance().get(Calendar.YEAR)
    // 聚合只在 events 变化时重算，避免每次重组扫全量播放记录
    val yearEvents = remember(events) { Stats.yearEvents(events) }
    val yearMs = remember(yearEvents) { Stats.totalListenedMs(yearEvents) }
    val daily = remember(events) { Stats.dailyMs(events, 7) }
    // 周/月/年范围切换：榜单与主卡都按所选范围（真按年，不再拿全量冒充年度）
    var range by remember { mutableStateOf(Stats.Range.YEAR) }
    val rangeEvents = remember(events, range) { Stats.rangeEvents(events, range) }
    val rangeMs = remember(rangeEvents) { Stats.totalListenedMs(rangeEvents) }
    val topSongs = remember(rangeEvents) { Stats.topSongsWeighted(rangeEvents, 10) }
    val topArtists = remember(rangeEvents) { Stats.topArtistsWeighted(rangeEvents, 5) }
    val monthly = remember(events) { Stats.monthlyBuckets(events, 12) }
    val truncated = Stats.eventsTruncated(events)
    // 主卡数字滚动（真值先算好，动画只决定显示到哪一步）
    val motionIntensity = rememberFlymeMotionIntensity()
    val motion = motionIntensity > 0
    val resumed = rememberFlymeResumed()
    // 图表生长（动效 16）已播登记：页面层持有，列表滚走滚回
    // 不重播；切周/月/年靠 nonce 换 key 重播一次。
    val growRegistry = remember { mutableSetOf<Any>() }
    var chartGrowNonce by remember { mutableIntStateOf(0) }
    val rangeSongs = remember(rangeEvents) {
        rangeEvents.map { it.trackKey }.distinct().size
    }
    val rangeArtists = remember(rangeEvents) {
        rangeEvents.map { it.artist }.distinct().size
    }
    val rangeActiveDays = remember(rangeEvents) { Stats.activeDays(rangeEvents) }
    val targetHours = rangeMs / 3_600_000f
    val animatedHours = rememberCountUp(targetHours, motion, resumed)
    val animatedPlays = rememberCountUp(rangeEvents.size.toFloat(), motion, resumed)
    val animatedSongs = rememberCountUp(rangeSongs.toFloat(), motion, resumed)
    val animatedArtists = rememberCountUp(rangeArtists.toFloat(), motion, resumed)
    val animatedActiveDays = rememberCountUp(rangeActiveDays.toFloat(), motion, resumed)
    val favorites by vm.store.favorites.collectAsState()
    var showReportSheet by remember { mutableStateOf(false) }
    val reportPalette = LocalCoverPalette.current
    val profile = remember(events) { computeListeningProfile(events) }
    val statsSummary = remember(events, favorites) {
        buildStatsSummary(events, profile, favorites.size)
    }
    val localInsight = remember(events, favorites) {
        buildLocalInsight(events, profile, favorites.size)
    }

    // ---- AI 解读状态（提升到页面层，列表滚动不丢；成品进进程内缓存防重复调用）----
    val scope = rememberCoroutineScope()
    val insightFingerprint = "${events.size}:${events.lastOrNull()?.at ?: 0}:" +
        "${favorites.size}:${Stats.totalListenedMs(events) / 60_000}"
    // 解读缓存落盘（Store）：进程内缓存重启就丢、每次冷启动重新花模型额度；
    // 指纹一致（数据没变）直接读落盘成品，点「刷新解读」才重新生成。
    var insightText by remember {
        mutableStateOf(
            when {
                AiInsightCache.fingerprint == insightFingerprint ->
                    AiInsightCache.text
                vm.store.getString("aiInsightFingerprint", "") ==
                    insightFingerprint ->
                    vm.store.getString("aiInsightText", "")
                else -> ""
            },
        )
    }
    var insightModel by remember {
        mutableStateOf(
            when {
                AiInsightCache.fingerprint == insightFingerprint ->
                    AiInsightCache.modelName
                vm.store.getString("aiInsightFingerprint", "") ==
                    insightFingerprint ->
                    vm.store.getString("aiInsightModel", "")
                else -> ""
            },
        )
    }
    var insightLoading by remember { mutableStateOf(false) }
    var insightNote by remember { mutableStateOf<String?>(null) }
    var insightJob by remember { mutableStateOf<Job?>(null) }
    var insightClient by remember { mutableStateOf<AiClient?>(null) }
    DisposableEffect(Unit) {
        onDispose { insightClient?.cancel(); insightJob?.cancel() }
    }

    fun generateInsight() {
        if (events.isEmpty() || insightLoading) return
        insightLoading = true
        insightNote = null
        insightText = ""
        insightJob = scope.launch {
            try {
                // 复用现有模型配置与客户端（与 AiEngine 同一套解析：内置云端先探活补 modelId）
                var cfg = vm.ai.aiStore.active
                if (cfg.builtin) {
                    val (ok, model) = AiClient.builtinStatus()
                    if (!ok) throw IllegalStateException("Flyme Music 云端 AI 未配置")
                    if (cfg.modelId.isBlank()) cfg = cfg.copy(modelId = model)
                }
                if (cfg.baseUrl.isBlank() || cfg.modelId.isBlank()) {
                    throw IllegalStateException("当前模型配置不完整，请在 AI 助手的模型管理里补全")
                }
                // 与 AiEngine 同口径：没存 Key/暂时读不出先说清，
                // 不拿无鉴权请求撞 401 误报 Key 无效，更不清除配置
                val apiKey = if (cfg.builtin) "" else {
                    val stored = vm.ai.aiStore.keys.get(cfg.id)
                    when {
                        stored.isNotBlank() -> stored
                        vm.ai.aiStore.keys.hasStored(cfg.id) ->
                            throw IllegalStateException(
                                vm.ai.aiStore.keys.lastError
                                    ?: "已保存的 API Key 暂时读不出来，原 Key 还在，稍后再试",
                            )
                        com.xthlove.flymemusic.ai.AiBaseUrl.isLoopback(cfg.baseUrl) -> ""
                        else -> throw IllegalStateException(
                            "「${cfg.name}」还没保存 Key，请在 AI 助手的模型管理里填一次；" +
                                "已选模型保留着，不用重选",
                        )
                    }
                }
                val client = AiClient(cfg.copy(temperature = 0.7, maxTokens = 900), apiKey)
                insightClient = client
                val messages = JSONArray()
                    .put(
                        JSONObject().put("role", "system").put(
                            "content",
                            "你是 Flyme Music 的音乐品味分析师。只依据用户给出的真实听歌统计写作，" +
                                "绝不编造没出现的歌曲、歌手、曲风或数字。用中文输出三段，" +
                                "每段先单独一行写小标题（依次为：品味画像、趋势变化、聆听建议），" +
                                "然后 2 到 3 句话。语气克制高级，像 Apple Music 的年度回顾文案；" +
                                "不要用列表符号、不要用 Markdown、不要复述全部数字，挑最有代表性的说。" +
                                "建议要具体可执行（例如探索方向、聆听时段调整），但不要推荐具体歌名。",
                        ),
                    )
                    .put(
                        JSONObject().put("role", "user").put(
                            "content",
                            "这是我的真实听歌统计，请解读：\n$statsSummary",
                        ),
                    )
                var raw = ""
                val completion = client.complete(messages, null) { piece ->
                    // onDelta 在 IO 线程回调，切回主线程更新 UI 状态
                    raw += piece
                    val visible = AiTextCleaner.visible(raw, streaming = true)
                    if (visible.isNotBlank()) {
                        scope.launch(Dispatchers.Main) { insightText = visible }
                    }
                }
                val finalText = AiTextCleaner.cleanFinal(completion.text)
                    .ifBlank { AiTextCleaner.cleanFinal(raw) }
                if (finalText.isBlank()) throw IllegalStateException("模型没有返回内容")
                insightText = finalText
                insightModel = cfg.name
                AiInsightCache.fingerprint = insightFingerprint
                AiInsightCache.text = finalText
                AiInsightCache.modelName = cfg.name
                vm.store.putString("aiInsightFingerprint", insightFingerprint)
                vm.store.putString("aiInsightText", finalText)
                vm.store.putString("aiInsightModel", cfg.name)
                vm.ai.aiStore.addUsage(cfg.id, completion.promptTokens, completion.completionTokens)
            } catch (e: CancellationException) {
                // 用户点停止或离开页面：保留已流出的部分，没有则回落本地解读
                if (insightText.isBlank()) insightNote = "已停止生成"
            } catch (e: Exception) {
                insightText = ""
                insightNote = e.message ?: "请求失败"
            } finally {
                insightLoading = false
                insightClient = null
            }
        }
    }

    // 内置云端模型免费开箱：首次进入自动生成；用户自配模型不自动花额度，等点按。
    var insightAutoStarted by remember { mutableStateOf(false) }
    LaunchedEffect(events.isNotEmpty()) {
        if (!insightAutoStarted && events.isNotEmpty()) {
            insightAutoStarted = true
            if (insightText.isBlank() && vm.ai.aiStore.active.builtin) generateInsight()
        }
    }

    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        state = rememberTabListState(vm), // 重按统计 Tab 回顶部
        modifier = Modifier.align(Alignment.TopCenter)
            .widthIn(max = flymeContentMaxWidth()).fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 190.dp),
    ) {
        item {
            Text(
                "真实聆听 · 本地统计",
                style = FlymeType.micro.copy(letterSpacing = 1.2.sp),
                color = c.ink3, maxLines = 1,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                androidx.compose.ui.res.stringResource(
                    com.xthlove.flymemusic.R.string.stats_title,
                ),
                style = FlymeType.display.copy(
                    fontSize = (FlymeType.display.fontSize.value * 1.14f).sp,
                    lineHeight = (FlymeType.display.fontSize.value * 1.22f).sp,
                    letterSpacing = (-0.6).sp,
                ),
                fontWeight = FontWeight.Bold, color = c.ink,
            )
            Spacer(Modifier.height(18.dp))
            // 周 / 月 / 年范围切换（榜单、主卡、趋势图同步切换）
            Row(
                Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                    .background(c.inset).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Stats.Range.entries.forEach { r ->
                    val selected = range == r
                    Box(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(if (selected) c.surface else Color.Transparent)
                            .flymeClickable("查看${r.label}统计") {
                                if (range != r) {
                                    range = r
                                    chartGrowNonce++
                                }
                            }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            r.label, style = FlymeType.label,
                            fontWeight = if (selected) FontWeight.SemiBold
                                else FontWeight.Normal,
                            color = if (selected) c.ink else c.ink2,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth(), radius = FlymeTokens.radiusHero.value.toInt()) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 22.dp)) {
                    Text(
                        when (range) {
                            Stats.Range.YEAR -> "$year 年累计聆听"
                            Stats.Range.MONTH -> "本月累计聆听"
                            Stats.Range.WEEK -> "最近 7 天累计聆听"
                        },
                        style = FlymeType.caption, color = c.ink2)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        // 读屏读真值，不读滚动中的中间数
                        modifier = Modifier.a11yLabel(
                            "累计聆听 ${Stats.hoursText(rangeMs)} 小时",
                        ),
                    ) {
                        // 数字作主角：放大一档、等宽数字、字距收紧，单位退后一档；
                        // 入场/切范围滚动到真值，落点显示真值文本
                        Text(
                            if (animatedHours == targetHours) Stats.hoursText(rangeMs)
                            else "%.1f".format(animatedHours),
                            fontSize = 58.sp, lineHeight = 62.sp,
                            fontWeight = FontWeight.Bold, color = c.ink,
                            style = FlymeType.stat.copy(
                                fontSize = 58.sp, lineHeight = 62.sp,
                                letterSpacing = (-1.2).sp,
                            ),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("小时", style = FlymeType.section, fontWeight = FontWeight.SemiBold,
                            color = c.ink2, modifier = Modifier.padding(bottom = 9.dp))
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("共播放 ${animatedPlays.roundToInt()} 次", style = FlymeType.caption, color = c.ink2)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatTile("歌曲", "${animatedSongs.roundToInt()}", "首", Modifier.weight(1f))
                        StatTile("歌手", "${animatedArtists.roundToInt()}", "位", Modifier.weight(1f))
                        StatTile("活跃", "${animatedActiveDays.roundToInt()}", "天", Modifier.weight(1f))
                    }
                    if (truncated) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "播放记录已达 ${Stats.EVENT_CAP} 条上限，更早的记录已被" +
                                "自动清理，以下统计只覆盖保留下来的记录。",
                            style = FlymeType.micro, color = c.warn,
                        )
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(12.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.GridView, "数据洞察",
                    "时段×星期热力图 · 月历热力 · 峰值时段与连听天数",
                ) { vm.navigate(InsightsHeatmapScreen) }
            }
        }

        item { SectionTitle("AI 解读") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(FlymeTokens.radiusTile)).background(c.inset),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.AutoAwesome, null, tint = c.ink,
                                modifier = Modifier.size(22.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("AI 品味解读", style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink)
                            Text(
                                when {
                                    insightLoading -> "正在读你的听歌数据…"
                                    insightText.isNotBlank() ->
                                        "由 ${insightModel.ifBlank { "AI 模型" }} 基于真实统计生成"
                                    events.isEmpty() -> "有播放记录后，这里会生成解读"
                                    else -> "本地规则速览 · 点下方按钮用 AI 深度解读"
                                },
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                        if (insightText.isNotBlank() && !insightLoading) {
                            Box(
                                Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                    .background(c.emerald.copy(alpha = 0.14f))
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Text("AI 生成", style = FlymeType.micro,
                                    fontWeight = FontWeight.SemiBold, color = c.emerald)
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    when {
                        events.isEmpty() -> Text(
                            "听几首歌回来，AI 会从时长、常听歌手、时段分布和一周趋势里，" +
                                "读出你的品味画像并给出聆听建议。",
                            style = FlymeType.body, color = c.ink2,
                        )
                        insightLoading && insightText.isBlank() -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FlymeLoadingIndicator(
                                modifier = Modifier.size(18.dp),
                                color = c.ink, strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text("正在生成解读…", style = FlymeType.body, color = c.ink2)
                        }
                        else -> InsightText(insightText.ifBlank { localInsight })
                    }
                    if (!insightLoading && insightNote != null && events.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "模型暂不可用（$insightNote），以上为本地规则解读，数字同样来自你的真实统计。",
                            style = FlymeType.caption, color = c.ink3,
                        )
                    }
                    if (events.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            // 主按钮：生成 / 刷新 / 停止
                            Row(
                                Modifier.height(48.dp)
                                    .flymeClickable(
                                        when {
                                            insightLoading -> "停止生成 AI 解读"
                                            insightText.isNotBlank() -> "刷新 AI 解读"
                                            else -> "生成 AI 深度解读"
                                        },
                                    ) {
                                        if (insightLoading) {
                                            insightClient?.cancel()
                                            insightJob?.cancel()
                                        } else generateInsight()
                                    }
                                    .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                    .background(c.inkBrush())
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (insightLoading) Icons.Outlined.Stop
                                    else if (insightText.isNotBlank()) Icons.Outlined.Refresh
                                    else Icons.Outlined.AutoAwesome,
                                    null, tint = c.onInk, modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    when {
                                        insightLoading -> "停止"
                                        insightText.isNotBlank() -> "刷新解读"
                                        else -> "AI 深度解读"
                                    },
                                    style = FlymeType.label,
                                    fontWeight = FontWeight.SemiBold, color = c.onInk,
                                )
                            }
                            // 追问：带统计上下文跳 AI 助手（新对话直接发出，问题与数据可见）
                            Row(
                                Modifier.height(48.dp)
                                    .flymeClickable("追问 AI 助手，带上听歌统计") {
                                        if (vm.ai.busy.value) {
                                            vm.toast("AI 正在回复上一条，先去看看")
                                        } else {
                                            vm.ai.newConversation()
                                            vm.ai.send(
                                                "这是我的真实听歌统计：\n$statsSummary\n" +
                                                    "基于这些数据，我的音乐品味有什么特点？" +
                                                    "接下来可以探索哪些方向？请结合我常听的歌手给具体建议。",
                                            )
                                        }
                                        vm.navigate(Screen.Ai)
                                    }
                                    .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                    .background(c.insetBrush())
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Outlined.Forum, null, tint = c.ink,
                                    modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(7.dp))
                                Text("追问 AI 助手", style = FlymeType.label,
                                    fontWeight = FontWeight.SemiBold, color = c.ink)
                            }
                        }
                    }
                }
            }
        }

        if (events.isEmpty()) {
            item { Spacer(Modifier.height(12.dp)) }
            item {
                EmptyState(
                    "还没有播放记录", "听几首歌，这里会长出你的听歌报告。",
                    icon = Icons.Outlined.BarChart, action = "去发现",
                ) { vm.setTab(0) }
            }
        }

        item {
            SectionTitle(
                when (range) {
                    Stats.Range.WEEK -> "最近 7 天"
                    Stats.Range.MONTH -> "最近 6 个月"
                    Stats.Range.YEAR -> "最近 12 个月"
                })
        }
        item {
            // 趋势数据：周看逐日，月/年看逐月聚合（月聚合口径见 Stats.monthlyBuckets）
            val chartData: List<Pair<String, Long>> = when (range) {
                Stats.Range.WEEK -> listOf(
                    "6天前", "5天前", "4天前", "3天前", "前天", "昨天", "今天",
                ).zip(daily)
                Stats.Range.MONTH -> monthly.takeLast(6)
                    .map { it.label to it.listenedMs }
                Stats.Range.YEAR -> monthly.map { it.label to it.listenedMs }
            }
            val chartValues = chartData.map { it.second }
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    val max = (chartValues.maxOrNull() ?: 1L).coerceAtLeast(1L).toFloat()
                    val peakIdx = chartValues.indices.maxByOrNull { chartValues[it] } ?: 0
                    Box(Modifier.fillMaxWidth()) {
                        if (chartValues.getOrElse(peakIdx) { 0L } > 0) {
                            Box(
                                Modifier.align(Alignment.TopEnd)
                                    .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                    .background(c.emerald.copy(alpha = 0.14f))
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text("峰值 ${Stats.hoursText(chartValues[peakIdx])} 小时",
                                    style = FlymeType.micro, fontWeight = FontWeight.SemiBold, color = c.emerald)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    val ink = c.ink; val emerald = c.emerald; val inset = c.inset
                    // 柱状/折线入场生长（动效 16）：逐柱错峰长到真值，
                    // 折线连各柱顶端随生长抬升；progress=1 时因子严格
                    // 为 1，终值与真实数据相等。绘制层读进度不重组。
                    val chartProgress = rememberGrowProgress(
                        key = "chart:$range:$chartGrowNonce",
                        intensity = motionIntensity,
                        resumed = resumed,
                        registry = growRegistry,
                    )
                    Canvas(
                        Modifier.fillMaxWidth().height(140.dp).a11yLabel(
                            "聆听趋势柱状图，最近一期听了 " +
                                "${Stats.hoursText(chartValues.lastOrNull() ?: 0)} 小时",
                        ),
                    ) {
                        // 等分槽位：每柱居中于自己的槽，与下方
                        // 等宽标签逐个对齐（旧版柱距与标签 SpaceBetween 错位）
                        val progress = chartProgress.value
                        val slot = size.width / chartValues.size
                        val barW = slot * 0.52f
                        val grownHeights = chartValues.mapIndexed { i, v ->
                            (v / max) * size.height * 0.92f *
                                growFactor(
                                    progress, i, chartValues.size,
                                    motionIntensity,
                                )
                        }
                        chartValues.forEachIndexed { i, _ ->
                            val h = grownHeights[i]
                            val x = i * slot + (slot - barW) / 2
                            drawRoundRect(
                                color = inset,
                                topLeft = Offset(x, 0f),
                                size = Size(barW, size.height),
                                cornerRadius = CornerRadius(barW / 2, barW / 2),
                            )
                            if (h > 0) drawRoundRect(
                                color = if (i == peakIdx) emerald else ink,
                                topLeft = Offset(x, size.height - h),
                                size = Size(barW, h),
                                cornerRadius = CornerRadius(barW / 2, barW / 2),
                            )
                        }
                        // 趋势折线：连各期柱顶（零值落在基线），
                        // 随柱生长抬升、逐点淡入，峰值点翡翠绿。
                        if (chartValues.size > 1 &&
                            chartValues.any { it > 0 }
                        ) {
                            val points = grownHeights.mapIndexed { i, h ->
                                Offset(
                                    i * slot + slot / 2,
                                    size.height - h,
                                )
                            }
                            val linePath = Path().apply {
                                moveTo(points.first().x, points.first().y)
                                points.drop(1).forEach {
                                    lineTo(it.x, it.y)
                                }
                            }
                            drawPath(
                                path = linePath,
                                color = ink.copy(alpha = 0.45f),
                                style = Stroke(
                                    width = 2f * density,
                                    cap = StrokeCap.Round,
                                ),
                            )
                            points.forEachIndexed { i, point ->
                                val local = growLocal(
                                    progress, i, chartValues.size,
                                )
                                drawCircle(
                                    color = if (i == peakIdx) {
                                        emerald.copy(alpha = local)
                                    } else {
                                        ink.copy(alpha = 0.55f * local)
                                    },
                                    radius = (if (i == peakIdx) 4f else 2.5f) *
                                        density,
                                    center = point,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth()) {
                        chartData.forEach { (label, _) ->
                            Text(
                                label, style = FlymeType.micro, color = c.ink3,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        item { SectionTitle("时光机") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(48.dp).clip(RoundedCornerShape(FlymeTokens.radiusInner)).background(c.inset),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.HourglassEmpty, null, tint = c.ink) }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        Stats.timeMachine(events) ?: "还没有播放记录，听几首歌再回来看看。",
                        style = FlymeType.body, color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item { SectionTitle("音乐日记") }
        item {
            // 最近 30 天活跃日历点阵
            val daily30 = Stats.dailyMs(events, 30)
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("最近 30 天", style = FlymeType.caption, color = c.ink2)
                    Spacer(Modifier.height(12.dp))
                    val max = (daily30.maxOrNull() ?: 1L).coerceAtLeast(1L).toFloat()
                    // 热力入场生长（动效 16）：逐格错峰缩放淡入，
                    // 终态与真值深浅一致；生长完撤下图层不占滚动性能
                    val heat30Progress = rememberGrowProgress(
                        key = "heat30",
                        intensity = motionIntensity,
                        resumed = resumed,
                        registry = growRegistry,
                    )
                    val heat30Growing by remember {
                        derivedStateOf { heat30Progress.value < 1f }
                    }
                    // 格宽按可用宽度自适应：固定 26dp 在窄屏会溢出卡片裁掉右列
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val cell = minOf(
                            26.dp,
                            (maxWidth - 6.dp * 9) / 10,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            daily30.chunked(10).forEachIndexed { rowIdx, row ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    row.forEachIndexed { colIdx, v ->
                                        val alpha = if (v == 0L) 0.08f else 0.25f + 0.75f * (v / max)
                                        Box(
                                            Modifier.size(cell)
                                                .then(
                                                    if (heat30Growing) {
                                                        Modifier.growCellFx(
                                                            heat30Progress,
                                                            rowIdx * 10 + colIdx,
                                                            daily30.size,
                                                            motionIntensity,
                                                        )
                                                    } else {
                                                        Modifier
                                                    },
                                                )
                                                .clip(RoundedCornerShape(cell * 0.31f))
                                                .background(c.ink.copy(alpha = alpha)),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("颜色越深，那天听得越久。", style = FlymeType.caption, color = c.ink3)
                }
            }
        }

        item { SectionTitle("听歌日历") }
        item {
            // 最近 20 周热力格（每格一天，墨色深浅=播放次数）
            val dayMs = 24L * 3600 * 1000
            val todayStart = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val counts = LongArray(140)
            events.forEach { e ->
                val d = ((todayStart - e.at) / dayMs).toInt()
                if (d in 0 until 140) counts[139 - d]++
            }
            val maxC = (counts.maxOrNull() ?: 1L).coerceAtLeast(1L).toFloat()
            // 按星期对齐：首日是周几就在首列上方补几个空位，
            // 每列固定周一→周日、今天落在最后一列对应行
            val firstDay = Calendar.getInstance().apply {
                timeInMillis = todayStart - 139 * dayMs
            }
            val leadBlanks = (firstDay.get(Calendar.DAY_OF_WEEK) + 5) % 7
            val cells: List<Long?> = List(leadBlanks) { null } + counts.toList()
            val weeks = cells.chunked(7)
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("最近 20 周 · 共 ${counts.sum()} 次播放", style = FlymeType.caption, color = c.ink2)
                    Spacer(Modifier.height(12.dp))
                    // 热力入场生长（动效 16）：按周列错峰，终态深浅
                    // 与真实播放次数一致；生长完撤下图层
                    val heat20Progress = rememberGrowProgress(
                        key = "heat20",
                        intensity = motionIntensity,
                        resumed = resumed,
                        registry = growRegistry,
                    )
                    val heat20Growing by remember {
                        derivedStateOf { heat20Progress.value < 1f }
                    }
                    // 格宽按可用宽度自适应：固定 11dp×20 列在窄屏溢出裁切
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val cell = minOf(
                            11.dp,
                            (maxWidth - 3.dp * (weeks.size - 1)) / weeks.size,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            weeks.forEachIndexed { weekIdx, week ->
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    week.forEachIndexed { dayIdx, v ->
                                        if (v == null) {
                                            Spacer(Modifier.size(cell))
                                        } else {
                                            val alpha = if (v == 0L) 0.07f else 0.25f + 0.75f * (v / maxC)
                                            Box(
                                                Modifier.size(cell)
                                                    .then(
                                                        if (heat20Growing) {
                                                            Modifier.growCellFx(
                                                                heat20Progress,
                                                                weekIdx * 7 + dayIdx,
                                                                cells.size,
                                                                motionIntensity,
                                                            )
                                                        } else {
                                                            Modifier
                                                        },
                                                    )
                                                    .clip(RoundedCornerShape(cell * 0.27f))
                                                    .background(
                                                        if (v > 0 && v.toFloat() == maxC) c.emerald
                                                        else c.ink.copy(alpha = alpha),
                                                    ),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("少 → 多，翡翠绿为最投入的一天。", style = FlymeType.caption, color = c.ink3)
                }
            }
        }

        if (topArtists.isNotEmpty()) {
            item { SectionTitle("${range.label}最常听的歌手") }
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    topArtists.forEachIndexed { i, ranked ->
                        val name = ranked.name; val count = ranked.count
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${i + 1}", style = FlymeType.cardTitle, fontWeight = FontWeight.SemiBold,
                                color = if (i == 0) c.emerald else c.ink3,
                                modifier = Modifier.width(32.dp))
                            Text(name, style = FlymeType.body, color = c.ink, modifier = Modifier.weight(1f))
                            Text(
                                "$count 次 · ${Stats.hoursText(ranked.listenedMs)} 小时",
                                style = FlymeType.caption, color = c.ink2)
                        }
                    }
                }
            }
        }

        if (topSongs.isNotEmpty()) {
            item { SectionTitle("${range.label}最常回放") }
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    topSongs.forEachIndexed { i, ranked ->
                        val e = ranked.event; val count = ranked.count
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${i + 1}", style = FlymeType.cardTitle, fontWeight = FontWeight.SemiBold,
                                color = if (i == 0) c.emerald else c.ink3,
                                modifier = Modifier.width(32.dp))
                            Column(Modifier.weight(1f)) {
                                Text(e.name, style = FlymeType.body, color = c.ink)
                                Text(e.artist, style = FlymeType.caption, color = c.ink2)
                            }
                            Text(
                                "$count 次 · ${Stats.hoursText(ranked.listenedMs)} 小时",
                                style = FlymeType.caption, color = c.ink2)
                        }
                    }
                }
            }
        }

        item { SectionTitle("年度听歌人格") }
        item { YearPersonaCard(vm) }

        item { SectionTitle("报告") }
        item {
            // 报告入口并组：一张卡两行 + 发丝分隔，不再两张大卡堆叠
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth()
                        .flymeClickable("分享年度听歌报告") {
                            val text = buildString {
                                append("我的 $year 听歌报告 · Flyme Music\n")
                                append("累计聆听 ${Stats.hoursText(yearMs)} 小时，共 ${yearEvents.size} 次\n")
                                append("听过 ${yearEvents.map { it.trackKey }.distinct().size} 首歌、")
                                append("${yearEvents.map { it.artist }.distinct().size} 位歌手，活跃 ${Stats.activeDays(yearEvents)} 天\n")
                                Stats.topArtists(yearEvents, 1).firstOrNull()?.let {
                                    append("今年最常听的歌手：${it.first}（${it.second} 次）\n")
                                }
                                Stats.topSongs(yearEvents, 1).firstOrNull()?.let {
                                    append("今年最常回放：《${it.first.name}》（${it.second} 次）")
                                }
                            }
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
                            }
                            context.startActivity(Intent.createChooser(intent, "分享听歌报告"))
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(FlymeTokens.radiusTile)).background(c.inset),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.Share, null, tint = c.ink, modifier = Modifier.size(22.dp)) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("分享年度报告", style = FlymeType.cardTitle, fontWeight = FontWeight.SemiBold, color = c.ink)
                        Text("把今年的聆听数据发给朋友", style = FlymeType.caption, color = c.ink2)
                    }
                    FlymeChevron()
                }
                EntryDivider()
                Row(
                    Modifier.fillMaxWidth()
                        .flymeClickable("生成听歌报告长图") {
                            if (events.isEmpty()) vm.toast("还没有播放记录，听几首歌再来生成")
                            else showReportSheet = true
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(FlymeTokens.radiusTile)).background(c.inset),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.Image, null, tint = c.ink, modifier = Modifier.size(22.dp)) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("生成报告长图", style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink)
                        Text("累计时长、常听歌手、时段分布拼成一张图，保存或分享",
                            style = FlymeType.caption, color = c.ink2)
                    }
                    FlymeChevron()
                }
            }
            Spacer(Modifier.height(12.dp))
            // 足迹分享链接（方案 D）：预览确认后生成官网落地页链接
            FootprintShareEntry(vm)
        }
    }
    if (showReportSheet) {
        ListeningReportSheet(vm, reportPalette) { showReportSheet = false }
    }
    }
}

// ---------------- AI 解读：缓存 / 摘要 / 本地规则兜底 ----------------

/** 进程内缓存：同一份统计数据不重复调用模型，点「刷新解读」才重新生成。 */
private object AiInsightCache {
    var fingerprint: String = ""
    var text: String = ""
    var modelName: String = ""
}

/** 解读正文排版：三段小标题加粗，其余正文。AI 与本地规则共用同一格式。 */
@Composable
private fun InsightText(text: String) {
    val c = LocalFlyme.current
    val headings = setOf("品味画像", "趋势变化", "聆听建议")
    val annotated = remember(text) {
        buildAnnotatedString {
            text.lines().forEachIndexed { i, line ->
                if (i > 0) append("\n")
                val trimmed = line.trim().trim('：', ':', '#', '*', ' ')
                if (trimmed in headings) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(trimmed) }
                } else {
                    append(line.trim())
                }
            }
        }
    }
    Text(annotated, style = FlymeType.body.copy(lineHeight = 24.sp), color = c.ink)
}

/**
 * 给模型与「追问」的真实统计摘要。口径：时长为真实聆听（旧记录为曲长估算）；
 * 时段按播放次数；榜单按聆听时长权重且真按年；快速切歌为估算并注明定义；
 * 无曲风字段，不提供也不让模型编风格。
 */
private fun buildStatsSummary(
    events: List<PlayEvent>,
    profile: ListeningProfile,
    favoriteCount: Int,
): String {
    if (events.isEmpty()) return "暂无播放记录。"
    val yearEvents = Stats.yearEvents(events)
    // 年度榜单真按年（旧版拿全量榜单冒充年度喂模型）
    val topArtists = Stats.topArtists(yearEvents, 5)
    val topSongs = Stats.topSongs(yearEvents, 5)
    val sources = events.groupingBy { it.source }.eachCount()
        .entries.sortedByDescending { it.value }.take(3)
        .joinToString("、") { "${Track.SOURCE_LABELS[it.key] ?: it.key} ${it.value} 次" }
    return buildString {
        append("累计聆听约 ${Stats.hoursText(profile.totalMs)} 小时，共 ${profile.plays} 次播放，")
        append("听过 ${profile.distinctSongs} 首歌、${profile.distinctArtists} 位歌手，")
        append("活跃 ${profile.activeDays} 天，当前连续听歌 ${profile.currentStreak} 天")
        append("（最长 ${profile.longestStreak} 天）。\n")
        append("今年聆听约 ${Stats.hoursText(yearEvents.sumOf { it.durationMs })} 小时、")
        append("${yearEvents.size} 次；收藏 $favoriteCount 首。\n")
        append("今年常听歌手（按聆听时长排序）：" +
            topArtists.joinToString("、") { "${it.first} ${it.second} 次" } + "。\n")
        append(
            "今年最常回放（按聆听时长排序）：" + topSongs.joinToString("、") {
                "《${it.first.name}》${it.first.artist} ${it.second} 次"
            } + "。\n",
        )
        append(
            "时段分布（按播放次数）：清晨 5–11 点 ${percentText(profile.periodShare(0))}、" +
                "午后 11–18 点 ${percentText(profile.periodShare(1))}、" +
                "夜晚 18–23 点 ${percentText(profile.periodShare(2))}、" +
                "深夜 23–5 点 ${percentText(profile.periodShare(3))}。\n",
        )
        append("本周聆听约 ${Stats.hoursText(profile.weekMs)} 小时")
        weekDeltaText(profile)?.let { append("，$it") }
        append("；本月播放 ${profile.monthPlays} 次")
        profile.monthTopArtist?.let { append("，本月最常听 ${it.first}（${it.second} 次）") }
        append("。\n")
        profile.quickSkipRatio?.let {
            append("快速切歌估算占比 ${percentText(it)}" +
                "（上一首听了不到 30 秒就切走的转换占比，估算值仅供参考）。\n")
        }
        if (Stats.eventsTruncated(events)) {
            append("注意：播放记录已达 ${Stats.EVENT_CAP} 条上限并截断，" +
                "以上只覆盖保留下来的记录，不要推断更早的听歌习惯。\n")
        }
        if (sources.isNotBlank()) append("音源分布：$sources。")
    }
}

/**
 * 本地规则解读：模型不可用/未生成时的兜底，同样只用真实统计，
 * 每句都由阈值规则触发，数据不够的维度不硬凑。
 */
private fun buildLocalInsight(
    events: List<PlayEvent>,
    profile: ListeningProfile,
    favoriteCount: Int,
): String {
    if (events.isEmpty()) return ""
    val topArtist = Stats.topArtists(events, 1).firstOrNull()
    val topSong = Stats.topSongs(events, 1).firstOrNull()
    val dominant = profile.dominantPeriod
    val dominantShare = profile.periodShare(dominant)
    val freshRatio = if (profile.plays > 0) {
        profile.distinctSongs.toFloat() / profile.plays
    } else 0f

    val portrait = buildString {
        append("累计聆听约 ${Stats.hoursText(profile.totalMs)} 小时、${profile.plays} 次播放，")
        append("听过 ${profile.distinctSongs} 首歌和 ${profile.distinctArtists} 位歌手。")
        topArtist?.let {
            append("最常听的是 ${it.first}（${it.second} 次，占 ${percentText(it.second.toFloat() / profile.plays)}）。")
        }
        when {
            profile.plays >= 20 && freshRatio <= 0.35f ->
                append("回放浓度很高，是会把喜欢的歌反复听透的类型。")
            profile.plays >= 20 && freshRatio >= 0.8f ->
                append("新歌占比很高，探索欲明显强于单曲循环。")
        }
        if (dominantShare >= 0.4f) {
            append("听歌时间集中在${PERIOD_LABELS[dominant]}（${percentText(dominantShare)}），时段偏好很鲜明。")
        } else if (profile.plays >= 20) {
            append("四个时段分布比较均匀，是全天候型听众。")
        }
    }
    val trend = buildString {
        append("本周聆听约 ${Stats.hoursText(profile.weekMs)} 小时")
        weekDeltaText(profile)?.let { append("，$it") }
        append("。")
        if (profile.currentStreak >= 2) {
            append("已经连续听歌 ${profile.currentStreak} 天")
            if (profile.longestStreak > profile.currentStreak) {
                append("，最长纪录是 ${profile.longestStreak} 天")
            }
            append("。")
        }
        profile.monthTopArtist?.takeIf { profile.monthPlays >= 5 }?.let {
            append("本月最常听 ${it.first}，播放 ${it.second} 次。")
        }
        topSong?.takeIf { it.second >= 5 }?.let {
            append("《${it.first.name}》回放了 ${it.second} 次，是近期的心头好。")
        }
    }
    val advice = buildString {
        when {
            dominant == 3 && dominantShare >= 0.35f ->
                append("深夜占比不低，睡前可以把音量和节奏一起放缓，给耳朵留一点收尾时间。")
            dominant == 0 && dominantShare >= 0.35f ->
                append("清晨是你的主场，可以为起床和通勤单独建一个歌单，把状态拉满。")
            else -> append("可以按时段拆两个歌单：专注时听熟悉的，放松时再探索新歌。")
        }
        when {
            profile.plays >= 20 && freshRatio <= 0.35f ->
                append("偶尔从常听歌手的其他专辑里挑几首没听过的，往往会有惊喜。")
            profile.plays >= 20 && freshRatio >= 0.8f ->
                append("探索的同时记得把真正喜欢的歌收藏下来，沉淀成自己的核心曲库。")
            favoriteCount == 0 ->
                append("遇到喜欢的歌点一下收藏，之后 AI 推荐和画像都会更准。")
            else -> append("收藏已经有 $favoriteCount 首，定期整理一次，删掉不再心动的。")
        }
        profile.quickSkipRatio?.takeIf { it >= 0.3f }?.let {
            append("听不到 30 秒就切歌的比例偏高（估算 ${percentText(it)}），" +
                "可以试着让一首歌播完再决定去留。")
        }
    }
    return "品味画像\n$portrait\n\n趋势变化\n$trend\n\n聆听建议\n$advice"
}

