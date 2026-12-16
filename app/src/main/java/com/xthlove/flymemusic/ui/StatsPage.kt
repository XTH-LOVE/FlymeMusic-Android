package com.xthlove.flymemusic.ui

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

@Composable
fun StatsPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val events by vm.store.events.collectAsState()
    val context = LocalContext.current
    val year = Calendar.getInstance().get(Calendar.YEAR)
    // 聚合只在 events 变化时重算，避免每次重组扫全量播放记录
    val yearEvents = remember(events) { Stats.yearEvents(events) }
    val yearMs = remember(yearEvents) { yearEvents.sumOf { it.durationMs } }
    val daily = remember(events) { Stats.dailyMs(events, 7) }
    val topSongs = remember(events) { Stats.topSongs(events, 10) }
    val topArtists = remember(events) { Stats.topArtists(events, 5) }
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
    val insightFingerprint = "${events.size}:${events.lastOrNull()?.at ?: 0}:${favorites.size}"
    var insightText by remember {
        mutableStateOf(
            if (AiInsightCache.fingerprint == insightFingerprint) AiInsightCache.text else "",
        )
    }
    var insightModel by remember {
        mutableStateOf(
            if (AiInsightCache.fingerprint == insightFingerprint) AiInsightCache.modelName else "",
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
                val apiKey = if (cfg.builtin) "" else vm.ai.aiStore.keys.get(cfg.id)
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
        Modifier.align(Alignment.TopCenter)
            .widthIn(max = flymeContentMaxWidth()).fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 190.dp),
    ) {
        item {
            Text("听歌统计", fontSize = 33.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, color = c.ink)
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth(), radius = 28) {
                Column(Modifier.padding(20.dp)) {
                    Text("$year 年累计聆听", fontSize = 15.sp, lineHeight = 19.sp, color = c.ink2)
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(Stats.hoursText(yearMs), fontSize = 60.sp, lineHeight = 68.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink)
                        Spacer(Modifier.width(6.dp))
                        Text("小时", fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold,
                            color = c.ink, modifier = Modifier.padding(bottom = 10.dp))
                    }
                    Text("共播放 ${yearEvents.size} 次", fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        StatTile("歌曲", "${yearEvents.map { it.trackKey }.distinct().size}", "首", Modifier.weight(1f))
                        StatTile("歌手", "${yearEvents.map { it.artist }.distinct().size}", "位", Modifier.weight(1f))
                        StatTile("活跃", "${Stats.activeDays(yearEvents)}", "天", Modifier.weight(1f))
                    }
                }
            }
        }

        item { SectionTitle("AI 解读") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(c.inset),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.AutoAwesome, null, tint = c.ink,
                                modifier = Modifier.size(22.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("AI 品味解读", fontSize = 17.sp, lineHeight = 22.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink)
                            Text(
                                when {
                                    insightLoading -> "正在读你的听歌数据…"
                                    insightText.isNotBlank() ->
                                        "由 ${insightModel.ifBlank { "AI 模型" }} 基于真实统计生成"
                                    events.isEmpty() -> "有播放记录后，这里会生成解读"
                                    else -> "本地规则速览 · 点下方按钮用 AI 深度解读"
                                },
                                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                            )
                        }
                        if (insightText.isNotBlank() && !insightLoading) {
                            Box(
                                Modifier.clip(RoundedCornerShape(999.dp))
                                    .background(c.emerald.copy(alpha = 0.14f))
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Text("AI 生成", fontSize = 12.sp, lineHeight = 16.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.emerald)
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    when {
                        events.isEmpty() -> Text(
                            "听几首歌回来，AI 会从时长、常听歌手、时段分布和一周趋势里，" +
                                "读出你的品味画像并给出聆听建议。",
                            fontSize = 15.sp, lineHeight = 23.sp, color = c.ink2,
                        )
                        insightLoading && insightText.isBlank() -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = c.ink, strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text("正在生成解读…", fontSize = 15.sp, lineHeight = 21.sp, color = c.ink2)
                        }
                        else -> InsightText(insightText.ifBlank { localInsight })
                    }
                    if (!insightLoading && insightNote != null && events.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "模型暂不可用（$insightNote），以上为本地规则解读，数字同样来自你的真实统计。",
                            fontSize = 13.sp, lineHeight = 19.sp, color = c.ink3,
                        )
                    }
                    if (events.isNotEmpty()) {
                        Spacer(Modifier.height(18.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(c.inkBrush())
                                    .padding(horizontal = 20.dp),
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
                                    fontSize = 15.sp, lineHeight = 20.sp,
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
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(c.insetBrush())
                                    .padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Outlined.Forum, null, tint = c.ink,
                                    modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(7.dp))
                                Text("追问 AI 助手", fontSize = 15.sp, lineHeight = 20.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink)
                            }
                        }
                    }
                }
            }
        }

        if (events.isEmpty()) {
            item { Spacer(Modifier.height(16.dp)) }
            item {
                EmptyState(
                    "还没有播放记录", "听几首歌，这里会长出你的听歌报告。",
                    icon = Icons.Outlined.BarChart, action = "去发现",
                ) { vm.setTab(0) }
            }
        }

        item { SectionTitle("最近 7 天") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    val max = (daily.maxOrNull() ?: 1L).coerceAtLeast(1L).toFloat()
                    val peakIdx = daily.indices.maxByOrNull { daily[it] } ?: 0
                    Box(Modifier.fillMaxWidth()) {
                        if (daily[peakIdx] > 0) {
                            Box(
                                Modifier.align(Alignment.TopEnd)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(c.emerald.copy(alpha = 0.14f))
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text("峰值 ${Stats.hoursText(daily[peakIdx])} 小时",
                                    fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = c.emerald)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    val ink = c.ink; val emerald = c.emerald; val inset = c.inset
                    Canvas(
                        Modifier.fillMaxWidth().height(140.dp).a11yLabel(
                            "最近 7 天柱状图，今天听了 " +
                                "${Stats.hoursText(daily.lastOrNull() ?: 0)} 小时",
                        ),
                    ) {
                        val barW = size.width / (daily.size * 1.6f)
                        val gap = (size.width - barW * daily.size) / (daily.size - 1).coerceAtLeast(1)
                        daily.forEachIndexed { i, v ->
                            val h = (v / max) * size.height * 0.92f
                            val x = i * (barW + gap)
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
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        val labels = listOf("6天前", "5天前", "4天前", "3天前", "前天", "昨天", "今天")
                        labels.forEach { Text(it, fontSize = 11.sp, lineHeight = 14.sp, color = c.ink3) }
                    }
                }
            }
        }

        item { SectionTitle("时光机") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(c.inset),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.HourglassEmpty, null, tint = c.ink) }
                    Spacer(Modifier.width(14.dp))
                    Text(
                        Stats.timeMachine(events) ?: "还没有播放记录，听几首歌再回来看看。",
                        fontSize = 15.sp, color = c.ink, lineHeight = 22.sp,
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
                Column(Modifier.padding(20.dp)) {
                    Text("最近 30 天", fontSize = 15.sp, lineHeight = 19.sp, color = c.ink2)
                    Spacer(Modifier.height(12.dp))
                    val max = (daily30.maxOrNull() ?: 1L).coerceAtLeast(1L).toFloat()
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        daily30.chunked(10).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                row.forEach { v ->
                                    val alpha = if (v == 0L) 0.08f else 0.25f + 0.75f * (v / max)
                                    Box(
                                        Modifier.size(26.dp).clip(RoundedCornerShape(8.dp))
                                            .background(c.ink.copy(alpha = alpha)),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("颜色越深，那天听得越久。", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink3)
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
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    Text("最近 20 周 · 共 ${counts.sum()} 次播放", fontSize = 15.sp, lineHeight = 19.sp, color = c.ink2)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        counts.toList().chunked(7).forEach { week ->
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                week.forEach { v ->
                                    val alpha = if (v == 0L) 0.07f else 0.25f + 0.75f * (v / maxC)
                                    Box(
                                        Modifier.size(11.dp).clip(RoundedCornerShape(3.dp))
                                            .background(
                                                if (v > 0 && v.toFloat() == maxC) c.emerald
                                                else c.ink.copy(alpha = alpha),
                                            ),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("少 → 多，翡翠绿为最投入的一天。", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink3)
                }
            }
        }

        if (topArtists.isNotEmpty()) {
            item { SectionTitle("最常听的歌手") }
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    topArtists.forEachIndexed { i, (name, count) ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${i + 1}", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                                color = if (i == 0) c.emerald else c.ink3,
                                modifier = Modifier.width(32.dp))
                            Text(name, fontSize = 16.sp, lineHeight = 20.sp, color = c.ink, modifier = Modifier.weight(1f))
                            Text("$count 次", fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
                        }
                    }
                }
            }
        }

        if (topSongs.isNotEmpty()) {
            item { SectionTitle("最常回放") }
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    topSongs.forEachIndexed { i, (e, count) ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${i + 1}", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                                color = if (i == 0) c.emerald else c.ink3,
                                modifier = Modifier.width(32.dp))
                            Column(Modifier.weight(1f)) {
                                Text(e.name, fontSize = 16.sp, lineHeight = 20.sp, color = c.ink)
                                Text(e.artist, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                            }
                            Text("$count 次", fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
                        }
                    }
                }
            }
        }

        item { SectionTitle("年度听歌人格") }
        item { YearPersonaCard(vm) }

        item { SectionTitle("报告") }
        item {
            FlymeCard(Modifier.fillMaxWidth(), clickLabel = "分享年度听歌报告", onClick = {
                val text = buildString {
                    append("我的 $year 听歌报告 · Flyme Music\n")
                    append("累计聆听 ${Stats.hoursText(yearMs)} 小时，共 ${yearEvents.size} 次\n")
                    append("听过 ${yearEvents.map { it.trackKey }.distinct().size} 首歌、")
                    append("${yearEvents.map { it.artist }.distinct().size} 位歌手，活跃 ${Stats.activeDays(yearEvents)} 天\n")
                    topArtists.firstOrNull()?.let { append("最常听的歌手：${it.first}（${it.second} 次）\n") }
                    topSongs.firstOrNull()?.let { append("最常回放：《${it.first.name}》（${it.second} 次）") }
                }
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
                }
                context.startActivity(Intent.createChooser(intent, "分享听歌报告"))
            }) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(c.inset),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.Share, null, tint = c.ink) }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("分享年度报告", fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                        Text("把今年的聆听数据发给朋友", fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
                    }
                    Text("›", fontSize = 22.sp, lineHeight = 28.sp, color = c.ink3)
                }
            }
            Spacer(Modifier.height(12.dp))
            FlymeCard(Modifier.fillMaxWidth(), clickLabel = "生成听歌报告长图", onClick = {
                if (events.isEmpty()) vm.toast("还没有播放记录，听几首歌再来生成")
                else showReportSheet = true
            }) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(c.inset),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.Image, null, tint = c.ink) }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("生成报告长图", fontSize = 17.sp, lineHeight = 22.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink)
                        Text("累计时长、常听歌手、时段分布拼成一张图，保存或分享",
                            fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
                    }
                    Text("›", fontSize = 22.sp, lineHeight = 28.sp, color = c.ink3)
                }
            }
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
    Text(annotated, fontSize = 15.sp, lineHeight = 24.sp, color = c.ink)
}

/**
 * 给模型与「追问」的真实统计摘要。口径：时长按曲目时长估算；时段按播放次数；
 * 快速切歌为间隔估算并注明；无曲风字段，不提供也不让模型编风格。
 */
private fun buildStatsSummary(
    events: List<PlayEvent>,
    profile: ListeningProfile,
    favoriteCount: Int,
): String {
    if (events.isEmpty()) return "暂无播放记录。"
    val yearEvents = Stats.yearEvents(events)
    val topArtists = Stats.topArtists(events, 5)
    val topSongs = Stats.topSongs(events, 5)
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
        append("常听歌手：" + topArtists.joinToString("、") { "${it.first} ${it.second} 次" } + "。\n")
        append(
            "最常回放：" + topSongs.joinToString("、") {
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
            append("快速切歌估算占比 ${percentText(it)}（相邻播放间隔不足 1 分钟的比例，仅供参考）。\n")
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
            append("快速切歌的比例偏高（估算 ${percentText(it)}），可以试着让一首歌播完再决定去留。")
        }
    }
    return "品味画像\n$portrait\n\n趋势变化\n$trend\n\n聆听建议\n$advice"
}

