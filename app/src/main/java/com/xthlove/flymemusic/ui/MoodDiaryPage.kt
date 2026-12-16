package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.Batch4AStore
import com.xthlove.flymemusic.data.MoodDiaryEntry
import com.xthlove.flymemusic.data.MoodKind
import com.xthlove.flymemusic.data.diaryAiOptIn
import com.xthlove.flymemusic.data.moodQueriesLocal
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 36. 心情日记配乐：选心情 + 写日记 → 配一队真实歌曲开播，
 * 日记本地保存、列表可回看重播。
 *
 * 隐私：日记只存 Batch4AStore 的独立本地文件（不进备份导出）。
 * 默认本地规则配乐（心情 + 正文关键词 → 搜索词，正文不出设备）；
 * 只有用户显式打开 AI 开关，正文才会发给当前 AI 服务换搜索词，
 * AI 只能给搜索词、给不出歌，歌曲仍来自真实音源搜索。
 * AI 失败/未配置时如实标注并回落本地规则，不假装 AI 回答。
 */
@Composable
fun MoodDiaryPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { Batch4AStore.get(context) }
    val diary by store.diary.collectAsState()
    val settingsVer by vm.store.settingsVersion.collectAsState()

    var moodIdx by remember { mutableIntStateOf(1) } // 默认平静
    val mood = MoodKind.entries[moodIdx]
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var deleteId by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    // settingsVer 变化时重读开关
    val aiOptIn = remember(settingsVer) { vm.store.diaryAiOptIn }

    fun saveEntry(
        reason: String,
        aiUsed: Boolean,
        tracks: List<com.xthlove.flymemusic.data.Track>,
        entryMood: MoodKind = mood,
        entryText: String = text.trim(),
    ): MoodDiaryEntry {
        val entry = MoodDiaryEntry(
            id = UUID.randomUUID().toString(),
            moodId = entryMood.id,
            text = entryText,
            reason = reason,
            aiUsed = aiUsed,
            tracks = tracks,
        )
        store.addDiary(entry)
        return entry
    }

    fun generateAndPlay() {
        if (busy) return
        if (text.isBlank()) {
            error = "先写一句今天的心情，再配乐"
            return
        }
        busy = true
        error = null
        val diaryText = text.trim()
        val useAi = aiOptIn
        scope.launch {
            var queries = moodQueriesLocal(mood, diaryText)
            var reason = "本地规则：按「${mood.label}」心情" +
                if (queries.size > mood.queries.size || queries.firstOrNull() !in mood.queries)
                    "和日记里的关键词" else ""
            var aiUsed = false
            if (useAi) {
                val shot = vm.ai.oneShotText(
                    system = "你是音乐配乐助手。根据用户的心情和日记，给出适合的中文音乐搜索词。" +
                        "只输出 JSON，不要解释：{\"queries\":[\"搜索词1\",\"搜索词2\",\"搜索词3\"]," +
                        "\"reason\":\"一句话说明为什么这样配\"}。不要编造具体歌名。",
                    user = "心情：${mood.label}\n日记：${diaryText.take(500)}",
                    maxTokens = 300,
                    timeoutMs = 25_000,
                )
                val parsed = shot.text?.let { parseAiQueries(it) }
                if (parsed != null) {
                    queries = parsed.first
                    reason = "AI 配乐：${parsed.second.ifBlank { "按日记内容选的搜索方向" }}"
                    aiUsed = true
                } else {
                    reason = "AI 没接上（${shot.error.ifBlank { "返回内容无法解析" }}），已用本地规则配乐"
                }
            }
            try {
                val preview = vm.ai.buildPlaylistPreview(
                    "${mood.label}日记配乐", reason, queries, 15,
                )
                val tracks = preview.tracks
                    .filter { vm.store.isSourceEnabled(it.source) }
                if (tracks.isEmpty()) {
                    saveEntry("$reason；这次没搜到可播的歌", aiUsed, emptyList(), mood, diaryText)
                    error = "日记已保存，但这次没搜到可播的歌，检查网络后再写一篇试试"
                } else {
                    saveEntry(reason, aiUsed, tracks, mood, diaryText)
                    vm.player.playQueue(tracks, 0)
                    vm.toast("已按「${mood.label}」配了 ${tracks.size} 首，开始播放")
                    text = ""
                }
            } catch (e: Exception) {
                saveEntry(reason, aiUsed, emptyList(), mood, diaryText)
                error = "日记已保存，配乐搜索失败：${e.message ?: "网络异常"}"
            }
            busy = false
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "心情日记")
            Text(
                "写下今天，配一队歌。日记只存在这台手机里，不上传、不进备份导出。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    SceneCardTitle("现在的心情")
                    Spacer(Modifier.height(10.dp))
                    SceneChips(MoodKind.entries.map { it.label }, moodIdx) { moodIdx = it }
                    Spacer(Modifier.height(16.dp))
                    OutlinedTextField(
                        value = text,
                        onValueChange = { if (it.length <= 1000) text = it },
                        label = { Text("今天发生了什么") },
                        placeholder = { Text("比如：加班到很晚，外面在下雨，有点想家") },
                        minLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    SceneNote("${text.length} / 1000 字")
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "用 AI 理解日记配乐",
                                fontSize = 15.sp, lineHeight = 19.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                if (aiOptIn) "已开启：生成时正文会发给当前 AI 服务换搜索词"
                                else "默认关：只用本地规则，正文不出设备",
                                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                            )
                        }
                        Switch(
                            checked = aiOptIn,
                            onCheckedChange = { vm.store.diaryAiOptIn = it },
                        )
                    }
                    error?.let {
                        Spacer(Modifier.height(10.dp))
                        Text(it, fontSize = 13.sp, lineHeight = 17.sp, color = c.warn)
                    }
                    Spacer(Modifier.height(16.dp))
                    if (busy) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                color = c.ink, modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                if (aiOptIn) "AI 理解中，再去真实音源搜歌…"
                                else "按心情去真实音源搜歌…",
                                fontSize = 14.sp, color = c.ink2,
                            )
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            InkPillButton("配乐并播放") { generateAndPlay() }
                            SceneActionChip(Icons.Outlined.PlayArrow, "只保存日记") {
                                if (text.isBlank()) {
                                    error = "先写一句再保存"
                                } else {
                                    saveEntry("未配乐", false, emptyList())
                                    text = ""
                                    error = null
                                    vm.toast("日记已保存到本机")
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            SectionTitle(
                "我的日记 ${diary.size} 篇",
                action = if (diary.isNotEmpty()) "清空" else null,
                onAction = if (diary.isNotEmpty()) ({ confirmClear = true }) else null,
            )
            if (diary.isEmpty()) {
                EmptyCard("还没有日记", "写下第一篇，配一队属于今天的歌。")
            }
        }
        items(diary, key = { it.id }, contentType = { "diary" }) { entry ->
            val expanded = expandedId == entry.id
            FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(12.dp).clip(CircleShape)
                                .background(moodColor(entry.mood.hue)),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            entry.mood.label,
                            fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            diaryDateText(entry.createdAt),
                            fontSize = 12.sp, color = c.ink3,
                        )
                        Spacer(Modifier.weight(1f))
                        if (entry.aiUsed) {
                            Text("AI 配乐", fontSize = 12.sp, color = c.emerald)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        entry.text,
                        fontSize = 15.sp, lineHeight = 21.sp, color = c.ink,
                        maxLines = if (expanded) Int.MAX_VALUE else 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().flymeClickable(
                            if (expanded) "收起日记" else "展开日记全文",
                        ) { expandedId = if (expanded) null else entry.id },
                    )
                    if (entry.reason.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        SceneNote(entry.reason)
                    }
                    if (expanded && entry.tracks.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        entry.tracks.take(8).forEach { t ->
                            Text(
                                "《${t.name}》· ${t.artistText}",
                                fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (entry.tracks.size > 8) {
                            SceneNote("…共 ${entry.tracks.size} 首")
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (entry.tracks.isNotEmpty()) {
                            SceneActionChip(
                                Icons.Outlined.PlayArrow,
                                "重播配乐 ${entry.tracks.size} 首",
                            ) {
                                vm.player.playQueue(entry.tracks, 0)
                                vm.toast("正在播放这篇日记的配乐")
                            }
                        }
                        SceneActionChip(Icons.Outlined.DeleteOutline, "删除") {
                            deleteId = entry.id
                        }
                    }
                }
            }
        }
    }

    deleteId?.let { id ->
        AlertDialog(
            onDismissRequest = { deleteId = null },
            title = { Text("删除这篇日记？") },
            text = { Text("正文和当时配的歌单都会从本机删除，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    store.removeDiary(id)
                    deleteId = null
                    vm.toast("日记已删除")
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteId = null }) { Text("取消") }
            },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空全部日记？") },
            text = { Text("共 ${diary.size} 篇，只删本机记录，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    store.clearDiary()
                    confirmClear = false
                    vm.toast("日记已清空")
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

/** 解析 AI 返回的 {"queries":[...],"reason":"..."}，不合规返回 null 走本地规则。 */
private fun parseAiQueries(raw: String): Pair<List<String>, String>? {
    val start = raw.indexOf('{')
    val end = raw.lastIndexOf('}')
    if (start < 0 || end <= start) return null
    return try {
        val obj = JSONObject(raw.substring(start, end + 1))
        val arr = obj.optJSONArray("queries") ?: return null
        val queries = (0 until arr.length())
            .map { arr.optString(it).trim() }
            .filter { it.isNotBlank() && it.length <= 30 }
            .distinct()
            .take(4)
        if (queries.isEmpty()) null
        else queries to obj.optString("reason").trim().take(80)
    } catch (_: Exception) {
        null
    }
}

private fun moodColor(hue: Float): Color {
    val argb = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.45f, 0.82f))
    return Color(argb)
}

private fun diaryDateText(ms: Long): String =
    SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.CHINA).format(Date(ms))
