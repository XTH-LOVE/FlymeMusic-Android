package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.R
import com.xthlove.flymemusic.data.HeatmapStats
import com.xthlove.flymemusic.data.Stats
import java.util.Calendar
import kotlin.math.ln
import kotlin.math.max

/** 数据洞察热力图页（统计页入口 + 功能搜索）。 */
data object InsightsHeatmapScreen : Screen

private val WEEKDAY_LABELS = listOf("一", "二", "三", "四", "五", "六", "日")

/**
 * 数据洞察：时段×星期热力（最近 12 周）、月历热力（可翻月）、
 * 洞察卡（峰值时段/最活跃星期/夜听占比/连听天数）。
 * 全部来自本机播放记录真实聚合，口径见 HeatmapStats 注释；
 * 无数据时明说，不画假热力。
 */
@Composable
fun InsightsHeatmapPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val events by vm.store.events.collectAsState()
    val now = remember { System.currentTimeMillis() }
    val grid = remember(events) { HeatmapStats.weekdayHour(events, 12, now) }
    val insights = remember(events) { HeatmapStats.insights(events, 12, now) }
    val maxCellMs = remember(grid) {
        grid.maxOf { row -> row.maxOf { it.listenedMs } }
    }
    var selectedCell by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    val todayCal = remember { Calendar.getInstance() }
    var viewYear by remember { mutableIntStateOf(todayCal.get(Calendar.YEAR)) }
    var viewMonth by remember {
        mutableIntStateOf(todayCal.get(Calendar.MONTH) + 1)
    }
    val monthCells = remember(events, viewYear, viewMonth) {
        HeatmapStats.monthCalendar(events, viewYear, viewMonth, now)
    }
    val maxDayMs = remember(monthCells) {
        monthCells.maxOfOrNull { it.listenedMs } ?: 0L
    }
    var selectedDay by remember { mutableStateOf<HeatmapStats.DayCell?>(null) }
    val isCurrentMonth = viewYear == todayCal.get(Calendar.YEAR) &&
        viewMonth == todayCal.get(Calendar.MONTH) + 1

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, stringResource(R.string.insights_title))
            Text(
                "按本机播放记录真实聚合：时长为实际聆听（旧记录为曲长估算），" +
                    "按开始播放的本地时间落格。点任意格子看明细。",
                style = FlymeType.caption, color = c.ink2,
            )
            if (Stats.eventsTruncated(events)) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "播放记录已达 ${Stats.EVENT_CAP} 条上限，更早记录已被清理，" +
                        "以下只覆盖保留下来的记录。",
                    style = FlymeType.micro, color = c.warn,
                )
            }
        }

        // ---- 洞察卡 ----
        item { SectionTitle("洞察") }
        item {
            FlymeCard(Modifier.fillMaxWidth(), radius = 28) {
                Column(Modifier.padding(20.dp)) {
                    if (insights.windowPlays == 0) {
                        Text(
                            "最近 12 周还没有播放记录，听几首歌回来再看。",
                            style = FlymeType.body, color = c.ink2,
                        )
                    } else {
                        Text(
                            "最近 12 周听了 ${Stats.hoursText(insights.windowMs)} 小时" +
                                " · ${insights.windowPlays} 次" +
                                " · ${insights.activeDaysInWindow} 天有听歌",
                            style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.height(12.dp))
                        val peakWeekday = insights.peakWeekday
                        val peakHour = insights.peakHour
                        if (peakWeekday != null && peakHour != null) {
                            InsightLine(
                                "峰值时段",
                                "周${WEEKDAY_LABELS[peakWeekday]} ${peakHour}:00–" +
                                    "${(peakHour + 1) % 24}:00 最常听" +
                                    "（累计 ${minutesText(insights.peakMs)}）",
                            )
                        }
                        insights.busiestWeekday?.let { day ->
                            InsightLine(
                                "最活跃星期",
                                "周${WEEKDAY_LABELS[day]}听得最多",
                            )
                        }
                        insights.nightShare?.let { share ->
                            InsightLine(
                                "夜听占比",
                                "23 点到凌晨 5 点开始的播放占聆听时长 " +
                                    "${(share * 100).toInt()}%",
                            )
                        }
                        InsightLine(
                            "连听天数",
                            "当前连续 ${insights.currentStreakDays} 天" +
                                " · 历史最长 ${insights.longestStreakDays} 天",
                        )
                    }
                }
            }
        }

        // ---- 时段 × 星期热力 ----
        item { SectionTitle(stringResource(R.string.insights_heatmap)) }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "最近 12 周 · 行=星期，列=小时，颜色越深听得越久",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(12.dp))
                    // 小时刻度（每 6 小时一个）
                    Row(Modifier.fillMaxWidth()) {
                        Spacer(Modifier.width(28.dp))
                        listOf(0, 6, 12, 18).forEach { hour ->
                            Text(
                                "$hour",
                                style = FlymeType.micro,
                                color = c.ink3,
                                modifier = Modifier.weight(6f),
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    for (row in 0..6) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                WEEKDAY_LABELS[row],
                                style = FlymeType.micro,
                                color = c.ink2,
                                modifier = Modifier.width(28.dp),
                            )
                            Row(
                                Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                for (col in 0..23) {
                                    val cell = grid[row][col]
                                    val selected = selectedCell == (row to col)
                                    Box(
                                        Modifier.weight(1f).aspectRatio(0.72f)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(
                                                heatColor(
                                                    cell.listenedMs, maxCellMs,
                                                    c.ink, c.inset, selected,
                                                ),
                                            )
                                            .flymeClickable(
                                                "周${WEEKDAY_LABELS[row]} " +
                                                    "$col 点，播放 ${cell.plays} 次，" +
                                                    minutesText(cell.listenedMs),
                                            ) {
                                                selectedCell = row to col
                                            },
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    val sel = selectedCell
                    Text(
                        if (sel == null) {
                            "点一格看那个时段听了多少。"
                        } else {
                            val cell = grid[sel.first][sel.second]
                            "周${WEEKDAY_LABELS[sel.first]} ${sel.second}:00–" +
                                "${(sel.second + 1) % 24}:00 · 播放 ${cell.plays} 次" +
                                " · 聆听 ${minutesText(cell.listenedMs)}" +
                                "（最近 12 周累计）"
                        },
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(8.dp))
                    HeatLegend()
                }
            }
        }

        // ---- 月历热力 ----
        item { SectionTitle(stringResource(R.string.insights_calendar)) }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                                .background(c.inset)
                                .flymeClickable("上个月") {
                                    if (viewMonth == 1) {
                                        viewMonth = 12; viewYear--
                                    } else {
                                        viewMonth--
                                    }
                                    selectedDay = null
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.ChevronLeft, null, tint = c.ink,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Text(
                            "$viewYear 年 $viewMonth 月",
                            style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (isCurrentMonth) c.inset.copy(alpha = 0.4f)
                                    else c.inset,
                                )
                                .flymeClickable("下个月") {
                                    if (!isCurrentMonth) {
                                        if (viewMonth == 12) {
                                            viewMonth = 1; viewYear++
                                        } else {
                                            viewMonth++
                                        }
                                        selectedDay = null
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.ChevronRight, null,
                                tint = if (isCurrentMonth) c.ink3 else c.ink,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        WEEKDAY_LABELS.forEach { label ->
                            Text(
                                label,
                                style = FlymeType.micro,
                                color = c.ink3, textAlign = TextAlign.Center,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    monthCells.chunked(7).forEach { week ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            week.forEach { day ->
                                if (day.day == 0) {
                                    Spacer(Modifier.weight(1f).aspectRatio(1f))
                                } else {
                                    val selected = selectedDay?.day == day.day
                                    Box(
                                        Modifier.weight(1f).aspectRatio(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(
                                                when {
                                                    day.isFuture ->
                                                        c.inset.copy(alpha = 0.35f)
                                                    else -> heatColor(
                                                        day.listenedMs, maxDayMs,
                                                        c.ink, c.inset, selected,
                                                    )
                                                },
                                            )
                                            .flymeClickable(
                                                "$viewMonth 月 ${day.day} 日" +
                                                    if (day.isFuture) {
                                                        "，还没到"
                                                    } else {
                                                        "，播放 ${day.plays} 次，" +
                                                            minutesText(
                                                                day.listenedMs,
                                                            )
                                                    },
                                            ) {
                                                if (!day.isFuture) {
                                                    selectedDay = day
                                                }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            "${day.day}",
                                            style = FlymeType.caption,
                                            fontWeight = if (day.isToday) {
                                                FontWeight.Bold
                                            } else {
                                                FontWeight.Medium
                                            },
                                            color = when {
                                                day.isFuture -> c.ink3
                                                heatIsDark(
                                                    day.listenedMs, maxDayMs,
                                                ) -> c.onInk
                                                else -> c.ink
                                            },
                                        )
                                    }
                                }
                            }
                            // 尾行不满 7 格时补空位对齐
                            repeat(7 - week.size) {
                                Spacer(Modifier.weight(1f).aspectRatio(1f))
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                    val monthMs = monthCells.sumOf { it.listenedMs }
                    val monthPlays = monthCells.sumOf { it.plays }
                    Text(
                        selectedDay?.let { day ->
                            "$viewMonth 月 ${day.day} 日 · 播放 ${day.plays} 次" +
                                " · 聆听 ${minutesText(day.listenedMs)}" +
                                if (day.isToday) "（今天，持续累计中）" else ""
                        } ?: "本月累计聆听 ${Stats.hoursText(monthMs)} 小时" +
                            " · $monthPlays 次，点一天看明细。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(16.dp))
            BatchBNote(
                "口径：时长为实际聆听毫秒（暂停/缓冲不计；0.3.0 前旧记录为整首曲长估算，" +
                    "总量因此略偏高）。跨小时的长播放整段记在开始那一格，不拆分估算。" +
                    "颜色按对数刻度映射，避免一格超长把其他格子全压成浅色。",
            )
        }
    }
}

@Composable
private fun InsightLine(label: String, value: String) {
    val c = LocalFlyme.current
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(
            label, style = FlymeType.bodySmall, color = c.ink2,
            modifier = Modifier.width(96.dp),
        )
        Text(
            value, style = FlymeType.body, color = c.ink,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun HeatLegend() {
    val c = LocalFlyme.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("少", style = FlymeType.micro, color = c.ink3)
        Spacer(Modifier.width(6.dp))
        listOf(0.06f, 0.25f, 0.45f, 0.68f, 0.92f).forEach { alpha ->
            Box(
                Modifier.size(14.dp).clip(RoundedCornerShape(3.dp))
                    .background(c.ink.copy(alpha = alpha)),
            )
            Spacer(Modifier.width(3.dp))
        }
        Spacer(Modifier.width(3.dp))
        Text("多", style = FlymeType.micro, color = c.ink3)
    }
}

/** 对数刻度热力色：0 用 inset 底色，其余按 ln 比例叠墨色。 */
private fun heatColor(
    ms: Long,
    maxMs: Long,
    ink: Color,
    inset: Color,
    selected: Boolean,
): Color {
    if (selected) return ink
    if (ms <= 0 || maxMs <= 0) return inset
    val ratio = (ln(1.0 + ms) / ln(1.0 + max(1L, maxMs))).toFloat()
        .coerceIn(0.08f, 1f)
    return ink.copy(alpha = 0.12f + ratio * 0.82f)
}

private fun heatIsDark(ms: Long, maxMs: Long): Boolean {
    if (ms <= 0 || maxMs <= 0) return false
    val ratio = ln(1.0 + ms) / ln(1.0 + max(1L, maxMs))
    return ratio > 0.62
}

private fun minutesText(ms: Long): String = when {
    ms <= 0 -> "0 分钟"
    ms < 60_000 -> "不到 1 分钟"
    ms < 3600_000 -> "${ms / 60_000} 分钟"
    else -> "%.1f 小时".format(ms / 3600_000.0)
}
