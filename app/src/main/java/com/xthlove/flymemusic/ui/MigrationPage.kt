package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.PlaylistIO
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.launch
import kotlin.math.max

// ---------- 歌单迁移：网易/QQ/酷狗/酷我任一作源，逐首跨音源搜索匹配 ----------
private fun normalize(s: String): String =
    s.lowercase().filter { it.isLetterOrDigit() }

private fun lcsDice(a: String, b: String): Double {
    if (a.isEmpty() || b.isEmpty()) return 0.0
    val dp = IntArray(b.length + 1)
    for (i in 1..a.length) {
        var prev = 0
        for (j in 1..b.length) {
            val tmp = dp[j]
            dp[j] = if (a[i - 1] == b[j - 1]) prev + 1 else max(dp[j], dp[j - 1])
            prev = tmp
        }
    }
    return 2.0 * dp[b.length] / (a.length + b.length)
}

private val VERSION_RE = Regex(
    "live|现场|演唱会|remix|混音|remaster|cover|翻唱|翻自|demo|acoustic|不插电|instrumental|伴奏|纯音乐|dj|mv",
    RegexOption.IGNORE_CASE,
)

fun scoreMatch(src: Track, cand: Track): Int {
    val a = normalize(src.name); val b = normalize(cand.name)
    val nameSim = when {
        a == b -> 100.0
        a.contains(b) || b.contains(a) -> 82.0
        else -> lcsDice(a, b) * 100
    }
    val artistSim = src.artists.maxOfOrNull { sa ->
        cand.artists.maxOfOrNull { ca ->
            val x = normalize(sa); val y = normalize(ca)
            when {
                x == y -> 100.0
                x.contains(y) || y.contains(x) -> 55.0
                else -> 0.0
            }
        } ?: 0.0
    } ?: 0.0
    var score = nameSim * 0.65 + artistSim * 0.35
    val srcVer = VERSION_RE.findAll(src.name).map { it.value.lowercase() }.toSet()
    val candVer = VERSION_RE.findAll(cand.name).map { it.value.lowercase() }.toSet()
    if (srcVer != candVer) score -= 25
    if (src.durationMs > 0 && cand.durationMs > 0) {
        val diff = kotlin.math.abs(src.durationMs - cand.durationMs) / 1000
        if (diff > 30) score -= 30 else if (diff > 10) score -= 15
    }
    return score.toInt().coerceIn(0, 100)
}

@Composable
fun MigrationPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    val targets = listOf(
        "netease" to "网易云", "qq" to "QQ", "joox" to "Joox",
        "kugou" to "酷狗", "kuwo" to "酷我",
    )
    var sourcePlatform by remember { mutableStateOf("netease") }
    var selected by remember { mutableStateOf(setOf("qq", "joox")) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<List<String>>(emptyList()) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌单迁移")
            Text(
                "把网易云 / QQ / 酷狗 / 酷我歌单逐首匹配到其他音源，生成本地歌单，" +
                    "未匹配的逐首列在结果里。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth().height(52.dp).glass(999).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    if (link.isEmpty()) {
                        Text("粘贴歌单链接，或选平台后输 ID", style = FlymeType.body, color = c.ink3)
                    }
                    BasicTextField(
                        value = link, onValueChange = { link = it }, singleLine = true,
                        textStyle = FlymeType.body.copy(color = c.ink),
                        cursorBrush = SolidColor(c.ink),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("源平台（输纯 ID 时用；粘贴链接自动识别）", style = FlymeType.cardTitle, fontWeight = FontWeight.SemiBold, color = c.ink)
            Spacer(Modifier.height(10.dp))
            SceneChips(
                PlaylistIO.LINK_SOURCES.map { it.second },
                PlaylistIO.LINK_SOURCES.indexOfFirst { it.first == sourcePlatform }
                    .coerceAtLeast(0),
            ) { sourcePlatform = PlaylistIO.LINK_SOURCES[it].first }
            Spacer(Modifier.height(16.dp))
            Text("目标音源", style = FlymeType.cardTitle, fontWeight = FontWeight.SemiBold, color = c.ink)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                targets.forEach { (id, label) ->
                    val active = id in selected
                    Box(
                        Modifier.minTouchTarget()
                            .flymeClickable(
                                "目标音源 $label", selected = active,
                            ) {
                                selected = if (active) selected - id else selected + id
                            }
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(if (active) c.ink else c.surface)
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(label, style = FlymeType.body,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) (if (c.dark) Color(0xFF111114) else Color.White) else c.ink2)
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            InkPillButton(if (running) "迁移中…" else "开始迁移") {
                if (running) return@InkPillButton
                val input = link.trim()
                if (input.isEmpty()) {
                    vm.toast("请粘贴歌单链接，或选平台后输入歌单 ID")
                    return@InkPillButton
                }
                if (selected.isEmpty()) { vm.toast("至少选一个目标音源"); return@InkPillButton }
                running = true; result = emptyList()
                scope.launch {
                    try {
                        progress = "正在拉取源歌单…"
                        val parsed = PlaylistIO.linkFromId(sourcePlatform, input)
                            ?: PlaylistIO.parseLink(input)
                            ?: throw IllegalStateException(
                                "没认出这是歌单链接，请粘贴网易云/QQ/酷狗/酷我的歌单分享链接，" +
                                    "或选好源平台后只输入歌单 ID")
                        val (srcName, srcTracks) = PlaylistIO.fetchLinkedPlaylist(parsed)
                        if (srcTracks.isEmpty()) {
                            throw IllegalStateException("源歌单里没有歌曲或已设为私密")
                        }
                        val matched = mutableListOf<Track>()
                        val unmatched = mutableListOf<String>()
                        var failures = 0
                        for ((i, src) in srcTracks.withIndex()) {
                            progress = "正在匹配 ${i + 1}/${srcTracks.size} 首…"
                            var best: Pair<Track, Int>? = null
                            for (target in targets.map { it.first }.filter { it in selected }) {
                                try {
                                    val cands = vm.gd.search(target,
                                        "${src.name} ${src.artists.firstOrNull() ?: ""}", 1, 5)
                                    for (cand in cands) {
                                        val s = scoreMatch(src, cand)
                                        if (best == null || s > best!!.second) best = cand to s
                                    }
                                    if ((best?.second ?: 0) >= 75) break
                                } catch (e: Exception) { failures++ }
                            }
                            val b = best
                            when {
                                b != null && b.second >= 75 -> matched.add(b.first)
                                b != null && b.second >= 55 ->
                                    unmatched.add("《${src.name}》相似度不足（${b.second}），未自动加入")
                                b != null ->
                                    unmatched.add("《${src.name}》没有找到足够相似的版本")
                                else ->
                                    unmatched.add("《${src.name}》在目标音源中没有搜到")
                            }
                        }
                        val playlist = PlaylistIO.addPlaylistToStore(
                            vm.store, srcName, matched,
                        )
                        val report = PlaylistIO.MatchReport(
                            srcName, srcTracks.size, matched.size, unmatched,
                            if (failures > 0) "$failures 个音源搜索失败已跳过" else "",
                        )
                        result = listOf(
                            "迁移完成：共 ${report.total} 首，已匹配 ${report.matched} 首，" +
                                "未匹配 ${report.unmatched.size} 首",
                            "已生成本地歌单「${playlist.name}」",
                        ) + (if (failures > 0) listOf("$failures 个音源搜索失败已跳过") else emptyList()) +
                            listOf("未匹配清单：") + unmatched
                        progress = ""
                    } catch (e: Exception) {
                        progress = ""
                        result = listOf("迁移失败：${e.message ?: "网络异常"}")
                    }
                    running = false
                }
            }
            if (progress.isNotBlank()) {
                Spacer(Modifier.height(16.dp))
                LoadingCard(progress)
            }
        }
        if (result.isNotEmpty()) {
            item { SectionTitle("结果") }
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        result.forEach { line ->
                            Text(line, style = FlymeType.caption, color = c.ink2)
                        }
                    }
                }
            }
        }
    }
}
