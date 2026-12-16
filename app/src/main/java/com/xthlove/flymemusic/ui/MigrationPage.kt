package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import com.xthlove.flymemusic.data.Http
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.toStringList
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

// ---------- 歌单迁移：网易云作源，逐首跨音源搜索匹配（与网页版同打分） ----------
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
    val targets = listOf("qq" to "QQ", "joox" to "Joox", "netease" to "网易云")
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
                "把网易云歌单逐首匹配到其他音源，生成本地歌单。",
                fontSize = 14.sp, color = c.ink2, lineHeight = 21.sp,
            )
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth().height(52.dp).glass(999).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    if (link.isEmpty()) {
                        Text("粘贴网易云歌单链接或 ID", fontSize = 15.sp, lineHeight = 19.sp, color = c.ink3)
                    }
                    BasicTextField(
                        value = link, onValueChange = { link = it }, singleLine = true,
                        textStyle = TextStyle(fontSize = 15.sp, color = c.ink),
                        cursorBrush = SolidColor(c.ink),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("目标音源", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                targets.forEach { (id, label) ->
                    val active = id in selected
                    Box(
                        Modifier.clip(RoundedCornerShape(999.dp))
                            .background(if (active) c.ink else c.surface)
                            .clickable {
                                selected = if (active) selected - id else selected + id
                            }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(label, fontSize = 14.sp, lineHeight = 18.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) (if (c.dark) Color(0xFF111114) else Color.White) else c.ink2)
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            InkPillButton(if (running) "迁移中…" else "开始迁移") {
                if (running) return@InkPillButton
                val id = Regex("""id=(\d+)""").find(link)?.groupValues?.get(1)
                    ?: Regex("""playlist/(\d+)""").find(link)?.groupValues?.get(1)
                    ?: link.trim().takeIf { it.all { ch -> ch.isDigit() } && it.isNotEmpty() }
                if (link.contains("y.qq.com")) {
                    vm.toast("暂不支持 QQ 歌单导入，可先导入网易云歌单")
                    return@InkPillButton
                }
                if (id == null) {
                    vm.toast("请粘贴网易云歌单链接，或输入网易云歌单 ID")
                    return@InkPillButton
                }
                if (selected.isEmpty()) { vm.toast("至少选一个目标音源"); return@InkPillButton }
                running = true; result = emptyList()
                scope.launch {
                    try {
                        progress = "正在拉取源歌单…"
                        val detail = vm.netease.playlistDetail(id)
                        val matched = mutableListOf<Track>()
                        val unmatched = mutableListOf<String>()
                        var failures = 0
                        for ((i, src) in detail.tracks.withIndex()) {
                            progress = "正在匹配 ${i + 1}/${detail.tracks.size} 首…"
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
                        val playlist = vm.store.createPlaylist(detail.summary.name)
                        matched.forEach { vm.store.addToPlaylist(playlist.id, it) }
                        result = listOf(
                            "迁移完成：已匹配 ${matched.size} 首，未匹配 ${unmatched.size} 首",
                            "已生成本地歌单「${detail.summary.name}」",
                        ) + (if (failures > 0) listOf("$failures 个音源搜索失败已跳过") else emptyList()) +
                            unmatched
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
                            Text(line, fontSize = 14.sp, color = c.ink2, lineHeight = 21.sp)
                        }
                    }
                }
            }
        }
    }
}
