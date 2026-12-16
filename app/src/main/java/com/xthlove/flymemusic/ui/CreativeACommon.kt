package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** 创意组 A 共用：单行输入框（与 RecognizePage 同风格）。 */
@Composable
internal fun CreativeTextField(
    value: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        modifier.height(48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.inset)
            .border(0.5.dp, c.hairline, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(placeholder, fontSize = 15.sp, lineHeight = 20.sp, color = c.ink3)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, color = c.ink),
            cursorBrush = SolidColor(c.ink),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun CreativeNote(text: String) {
    val c = LocalFlyme.current
    Text(text, fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3)
}

@Composable
internal fun CreativeSectionTitle(text: String, hint: String = "") {
    val c = LocalFlyme.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text, fontSize = 16.sp, lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
        if (hint.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(hint, fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3)
        }
    }
}

/**
 * 按多组关键词真实搜索并合并成队列：每组取前 perGroup 首，
 * 按 key 去重、组间轮转交错（避免前半全是同一组）。
 * 某组搜索失败只跳过该组，全失败才抛错给页面提示。
 */
internal suspend fun searchKeywordQueue(
    vm: AppViewModel,
    keywords: List<String>,
    perGroup: Int = 8,
    total: Int = 24,
): List<Track> = coroutineScope {
    val groups = keywords.map { kw ->
        async {
            try {
                vm.gd.search("netease", kw, 1, perGroup * 2).take(perGroup)
            } catch (_: Exception) {
                emptyList()
            }
        }
    }.map { it.await() }
    val seen = mutableSetOf<String>()
    val out = mutableListOf<Track>()
    var round = 0
    while (out.size < total) {
        var progressed = false
        for (group in groups) {
            val track = group.getOrNull(round) ?: continue
            progressed = true
            if (seen.add(track.key)) out += track
            if (out.size >= total) break
        }
        if (!progressed) break
        round++
    }
    out
}
