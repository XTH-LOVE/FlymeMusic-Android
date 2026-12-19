package com.xthlove.flymemusic.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.CreativeAStore
import com.xthlove.flymemusic.data.JournalEntry
import com.xthlove.flymemusic.data.LyricLine
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.formatDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 手账纸面样式：纸色 / 墨色 / 点缀色。cover 为当前封面取色。 */
data class JournalStyle(
    val id: String, val label: String,
    val paper: Color, val ink: Color, val accent: Color,
)

val JOURNAL_STYLES = listOf(
    JournalStyle("paper", "米纸", Color(0xFFF7F1E3), Color(0xFF3A3428), Color(0xFFB7791F)),
    JournalStyle("white", "素白", Color(0xFFFFFFFF), Color(0xFF111114), Color(0xFF7C5CFC)),
    JournalStyle("pink", "淡粉", Color(0xFFFDF0F2), Color(0xFF4A2B33), Color(0xFFE0657A)),
    JournalStyle("mint", "薄荷", Color(0xFFEDF7F2), Color(0xFF1E3A30), Color(0xFF1DB584)),
    JournalStyle("night", "夜色", Color(0xFF17171C), Color(0xFFF2F2F5), Color(0xFFF59E0B)),
    JournalStyle("cover", "封面取色", Color(0xFFF7F1E3), Color(0xFF111114), Color(0xFF7C5CFC)),
)

private fun styleOf(entry: JournalEntry, palette: CoverPalette): JournalStyle {
    val base = JOURNAL_STYLES.firstOrNull { it.id == entry.styleId } ?: JOURNAL_STYLES.first()
    return if (base.id == "cover") {
        base.copy(paper = palette.bgMid, ink = palette.deep, accent = palette.accent)
    } else base
}

/**
 * 20 歌词手账：收藏歌词句 -> 纸感排版 -> 导出图片。
 * 收藏入口三处：本页「当前歌曲歌词」长按任意一句；
 * 播放页/歌词页长按（待协调者把 [collectLyricLine] 接到
 * LyricsView 行的 combinedClickable onLongClick，见报告）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LyricJournalPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val store = remember { CreativeAStore.get(context) }
    val entries by store.journal.collectAsState()
    val state by vm.player.state.collectAsState()
    val palette = LocalCoverPalette.current
    val scope = rememberCoroutineScope()

    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = entries.firstOrNull { it.id == selectedId } ?: entries.firstOrNull()
    var showLyrics by remember { mutableStateOf(false) }
    var editingNote by remember { mutableStateOf<JournalEntry?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun export(entry: JournalEntry, share: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val bitmap = withContext(Dispatchers.Default) {
                renderJournalBitmap(entry, styleOf(entry, palette))
            }
            val name = "flyme-journal-${entry.id}.png"
            val ok = if (share) {
                shareBitmap(context, bitmap, name, "分享歌词手账")
            } else {
                saveBitmapToGallery(context, bitmap, name)
            }
            busy = false
            vm.toast(
                when {
                    ok && share -> "已打开系统分享"
                    ok -> "已保存到相册 Pictures/FlymeMusic"
                    share -> "分享失败，请重试"
                    else -> "保存失败，可改用分享"
                },
            )
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌词手账")
            Text(
                "把打动你的那一句歌词，贴进手账里。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))

            // 当前歌曲收藏入口
            val track = state.current
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    CreativeSectionTitle(
                        "从当前歌曲收藏",
                        track?.let { "《${it.name}》" } ?: "未播放",
                    )
                    Spacer(Modifier.height(6.dp))
                    CreativeNote(
                        when {
                            track == null -> "先播放一首歌，再回来长按收藏歌词句。"
                            state.lyrics.isEmpty() -> "这首歌暂时没拿到歌词。"
                            else -> "展开歌词，长按任意一句即可收藏进手账。"
                        },
                    )
                    if (track != null && state.lyrics.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        InkPillButton(if (showLyrics) "收起歌词" else "展开歌词长按收藏") {
                            showLyrics = !showLyrics
                        }
                        if (showLyrics) {
                            Spacer(Modifier.height(10.dp))
                            state.lyrics.take(80).forEach { line ->
                                val collected = store.isCollected(track.key, line.text)
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(FlymeTokens.radiusCover))
                                        .background(if (collected) c.inset else Color.Transparent)
                                        .combinedClickable(
                                            onClick = { vm.player.seekTo(line.timeMs) },
                                            onLongClick = {
                                                val added = collectLyricLine(
                                                    vm, track, line, state.coverUrl,
                                                )
                                                vm.toast(
                                                    if (added) "已收藏进手账"
                                                    else "这一句已经在手账里了",
                                                )
                                            },
                                        )
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        line.text, style = FlymeType.body,
                                        color = c.ink, modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        if (collected) "已收藏" else formatDuration(line.timeMs),
                                        style = FlymeType.micro, color = c.ink3,
                                    )
                                }
                            }
                            if (state.lyrics.size > 80) {
                                CreativeNote("只显示前 80 行，长按收藏；其余行请在歌词页长按（接入后）。")
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            CreativeSectionTitle("我的手账", if (entries.isEmpty()) "" else "${entries.size} 句")
            Spacer(Modifier.height(8.dp))

            if (entries.isEmpty()) {
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp)) {
                        Text(
                            "手账还是空的", style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.height(6.dp))
                        CreativeNote("播放一首歌，展开上面的歌词，长按喜欢的那一句。")
                    }
                }
            } else if (selected != null) {
                // 排版预览（与导出图同一套版式参数的 Compose 版）
                JournalCardPreview(selected, styleOf(selected, palette))
                Spacer(Modifier.height(12.dp))
                // 纸面样式
                Row {
                    JOURNAL_STYLES.forEach { style ->
                        val isSel = selected.styleId == style.id
                        Box(
                            Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(
                                    if (style.id == "cover") palette.bgMid else style.paper,
                                )
                                .border(
                                    if (isSel) 2.dp else 0.5.dp,
                                    if (isSel) c.ink else c.hairline,
                                    RoundedCornerShape(FlymeTokens.radiusChip),
                                )
                                .flymeClickable(
                                    "纸面样式 ${style.label}",
                                    selected = if (isSel) true else null,
                                ) {
                                    store.updateJournal(selected.copy(styleId = style.id))
                                }
                                .padding(horizontal = 13.dp, vertical = 8.dp),
                        ) {
                            Text(
                                style.label, style = FlymeType.caption,
                                color = if (style.id == "night") Color.White else c.ink,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth()) {
                    JournalActionButton(Icons.Outlined.Download, "保存图片", Modifier.weight(1f)) {
                        export(selected, share = false)
                    }
                    Spacer(Modifier.width(10.dp))
                    JournalActionButton(Icons.Outlined.Share, "分享", Modifier.weight(1f)) {
                        export(selected, share = true)
                    }
                    Spacer(Modifier.width(10.dp))
                    JournalActionButton(Icons.Outlined.Delete, "删除", Modifier.weight(1f)) {
                        store.removeJournal(selected.id)
                        selectedId = null
                        vm.toast("已从手账删除")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.inset)
                        .flymeClickable("给这一句写批注") { editingNote = selected }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text(
                        if (selected.note.isBlank()) "写一句批注" else "改批注",
                        style = FlymeType.caption, color = c.ink,
                    )
                }

                Spacer(Modifier.height(16.dp))
                FlymeCard(Modifier.fillMaxWidth()) {
                    entries.forEachIndexed { i, entry ->
                        if (i > 0) {
                            Box(
                                Modifier.fillMaxWidth().padding(start = 16.dp)
                                    .height(0.5.dp).background(c.hairline),
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth()
                                .flymeClickable(
                                    "手账句：${entry.line}，出自《${entry.trackName}》",
                                    selected = if (entry.id == selected.id) true else null,
                                ) { selectedId = entry.id }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.line, style = FlymeType.body,
                                    color = c.ink, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "《${entry.trackName}》· ${entry.artist}",
                                    style = FlymeType.micro, color = c.ink3,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (entry.id == selected.id) {
                                Text("●", style = FlymeType.micro, color = c.ink)
                            }
                        }
                    }
                }
            }
        }
    }

    editingNote?.let { entry ->
        var note by remember(entry.id) { mutableStateOf(entry.note) }
        AlertDialog(
            onDismissRequest = { editingNote = null },
            title = { Text("批注") },
            text = {
                CreativeTextField(
                    value = note, placeholder = "写下这一句为什么打动你",
                    modifier = Modifier.fillMaxWidth(),
                ) { note = it }
            },
            confirmButton = {
                TextButton(onClick = {
                    store.updateJournal(entry.copy(note = note.trim()))
                    editingNote = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editingNote = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun JournalActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        modifier.height(48.dp)
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(c.inset)
            .flymeClickable(label, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = c.ink, modifier = Modifier.width(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = FlymeType.caption, color = c.ink)
    }
}

/** 手账卡预览：纸面 + 横线 + 大字歌词 + 出处，与导出图同版式。 */
@Composable
fun JournalCardPreview(entry: JournalEntry, style: JournalStyle) {
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(FlymeTokens.radiusCard))
            .background(style.paper)
            .border(0.5.dp, style.ink.copy(alpha = 0.12f), RoundedCornerShape(FlymeTokens.radiusCard))
            .padding(horizontal = 28.dp, vertical = 30.dp),
    ) {
        Column {
            Box(
                Modifier.width(44.dp).height(4.dp)
                    .clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(style.accent),
            )
            Spacer(Modifier.height(22.dp))
            Text(
                "“${entry.line}”",
                style = FlymeType.stat,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Serif,
                color = style.ink,
            )
            if (entry.translation.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    entry.translation, style = FlymeType.body,
                    color = style.ink.copy(alpha = 0.65f),
                )
            }
            if (entry.note.isNotBlank()) {
                Spacer(Modifier.height(16.dp))
                Text(
                    "✎ ${entry.note}", style = FlymeType.caption,
                    color = style.accent,
                )
            }
            Spacer(Modifier.height(26.dp))
            Text(
                "《${entry.trackName}》· ${entry.artist}",
                style = FlymeType.caption,
                color = style.ink.copy(alpha = 0.75f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                journalDate(entry.createdAt) + " · Flyme Music 歌词手账",
                style = FlymeType.micro,
                color = style.ink.copy(alpha = 0.5f),
            )
        }
    }
}

private fun journalDate(ms: Long): String =
    SimpleDateFormat("yyyy 年 M 月 d 日", Locale.CHINA).format(Date(ms))

/**
 * 收藏一句歌词进手账（播放页/歌词页长按接入点）。
 * 返回是否新增（重复收藏返回 false）。
 */
fun collectLyricLine(
    vm: AppViewModel,
    track: Track,
    line: LyricLine,
    coverUrl: String = track.coverUrl,
): Boolean {
    // 需要 Context 取 store：经 player 状态拿不到，改由调用方页面
    // 用 CreativeAStore.get(context)；这里用 vm 的 Application。
    val store = CreativeAStore.get(vm.getApplication<android.app.Application>())
    return store.addJournal(
        JournalEntry(
            id = "j${System.currentTimeMillis()}",
            line = line.text,
            translation = line.translation,
            trackName = track.name,
            artist = track.artistText,
            coverUrl = coverUrl,
            timeMs = line.timeMs,
            trackKey = track.key,
        ),
    )
}

/** 导出图渲染：1080×1350 纸感手账卡（与预览同版式）。 */
fun renderJournalBitmap(entry: JournalEntry, style: JournalStyle): Bitmap {
    val w = 1080; val h = 1350
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    canvas.drawColor(style.paper.toArgb())

    // 纸面横线（手账感）
    val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = style.ink.copy(alpha = 0.07f).toArgb()
        strokeWidth = 2f
    }
    var y = 180f
    while (y < h - 140f) {
        canvas.drawLine(72f, y, w - 72f, y, linePaint)
        y += 92f
    }
    // 左侧装订红线
    val marginPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = style.accent.copy(alpha = 0.35f).toArgb()
        strokeWidth = 3f
    }
    canvas.drawLine(120f, 0f, 120f, h.toFloat(), marginPaint)

    val left = 168f
    val textWidth = w - left.toInt() - 96

    // 点缀短线
    val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = style.accent.toArgb()
    }
    canvas.drawRoundRect(left, 150f, left + 120f, 162f, 6f, 6f, accentPaint)

    var cursorY = 250f
    fun drawTextBlock(
        text: String, size: Float, color: Color,
        bold: Boolean = false, serif: Boolean = false, lineSpacing: Float = 1.45f,
    ) {
        if (text.isBlank()) return
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color.toArgb()
            textSize = size
            typeface = when {
                serif && bold -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
                serif -> Typeface.SERIF
                bold -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                else -> Typeface.SANS_SERIF
            }
        }
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, lineSpacing)
            .build()
        canvas.save()
        canvas.translate(left, cursorY)
        layout.draw(canvas)
        canvas.restore()
        cursorY += layout.height + 36f
    }

    drawTextBlock("“${entry.line}”", 72f, style.ink, bold = true, serif = true)
    drawTextBlock(entry.translation, 42f, style.ink.copy(alpha = 0.65f))
    if (entry.note.isNotBlank()) {
        drawTextBlock("✎ ${entry.note}", 40f, style.accent)
    }

    // 底部出处
    val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = style.ink.copy(alpha = 0.75f).toArgb()
        textSize = 40f
        typeface = Typeface.SANS_SERIF
    }
    canvas.drawText(
        "《${entry.trackName}》· ${entry.artist}",
        left, h - 190f, footerPaint,
    )
    footerPaint.color = style.ink.copy(alpha = 0.5f).toArgb()
    footerPaint.textSize = 34f
    canvas.drawText(
        journalDate(entry.createdAt) + " · Flyme Music 歌词手账",
        left, h - 120f, footerPaint,
    )
    return bitmap
}

/**
 * 播放页「更多」面板入口 chip：点按进手账页；
 * 歌词行长按收藏请接 [collectLyricLine] 到 LyricsView 的
 * combinedClickable(onLongClick = { collectLyricLine(vm, track, line, coverUrl) })。
 */
@Composable
fun LyricJournalEntryChip(vm: AppViewModel, onBeforeNavigate: () -> Unit = {}) {
    val c = LocalFlyme.current
    Box(
        Modifier.minTouchTarget().clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(c.inset)
            .border(0.5.dp, c.hairline, RoundedCornerShape(FlymeTokens.radiusChip))
            .flymeClickable("歌词手账") {
                onBeforeNavigate()
                vm.navigate(CreativeLyricJournal)
            }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text("手账", style = FlymeType.caption, color = c.ink)
    }
}
