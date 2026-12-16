package com.xthlove.flymemusic.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.danmakuAlpha
import com.xthlove.flymemusic.data.danmakuEnabled
import com.xthlove.flymemusic.data.danmakuSpeed
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 27 歌词弹幕模式：当前句（实）+ 下一句（淡、延迟飘入）以弹幕
 * 形式横飘过歌词页上部区域，三条轨道轮换。
 *
 * 不遮挡控制：覆盖层只占歌词页顶部一条带（调用方给高度与上边距，
 * 底部播放控制不在覆盖范围内），且整层不注册任何 pointerInput，
 * 触摸直接穿透到歌词列表（滑动/seek 不受影响）；读屏语义清空，
 * 不与歌词列表重复朗读。
 *
 * 开关/速度/透明度读 Store（设置页 PartySettingsSection 调，
 * 歌词页底部 [DanmakuToggleButton] 快速开关），settingsVersion
 * 变化即时生效。暂停时不再飘入新句，已飘出的飘完消失。
 */

private data class DanmakuItem(
    val id: Long,
    val text: String,
    val lane: Int,
    val isNext: Boolean,
)

@Composable
fun LyricDanmakuOverlay(
    vm: AppViewModel,
    palette: CoverPalette,
    modifier: Modifier = Modifier,
) {
    // hooks 全部无条件调用，enabled 只门控渲染（条件式 hooks 会崩）
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val enabled = remember(settingsVer) { vm.store.danmakuEnabled }
    val speed = remember(settingsVer) { vm.store.danmakuSpeed }
    val alpha = remember(settingsVer) { vm.store.danmakuAlpha }

    val state by vm.player.state.collectAsState()
    val offsetMs = vm.store.lyricOffsetMs
    val idx = state.lyrics.indexOfLast { it.timeMs + offsetMs <= state.positionMs }
    val trackKey = state.current?.key

    val items = remember { mutableStateListOf<DanmakuItem>() }
    // 切歌/关开关清空残留弹幕
    LaunchedEffect(trackKey, enabled) { if (!enabled) items.clear() }
    // 当前行变化 → 飘入当前句 + 延迟飘入下一句
    LaunchedEffect(idx, trackKey, state.isPlaying, enabled) {
        if (!enabled || !state.isPlaying || idx < 0) return@LaunchedEffect
        val current = state.lyrics.getOrNull(idx)?.text?.trim().orEmpty()
        val next = state.lyrics.getOrNull(idx + 1)?.text?.trim().orEmpty()
        val baseId = (trackKey.hashCode().toLong() shl 32) or
            (idx.toLong() and 0xFFFFFFFFL)
        if (current.isNotBlank() && items.none { it.id == baseId }) {
            items.add(DanmakuItem(baseId, current, lane = idx % 3, isNext = false))
        }
        if (next.isNotBlank()) {
            launch {
                delay(1400)
                // 延迟期间已切行/暂停则不再飘下一句，避免错位
                val nowIdx = vm.player.state.value.let { s ->
                    s.lyrics.indexOfLast { it.timeMs + offsetMs <= s.positionMs }
                }
                if (nowIdx == idx && vm.player.state.value.isPlaying &&
                    items.none { it.id == baseId + 1 }
                ) {
                    items.add(
                        DanmakuItem(
                            baseId + 1, next,
                            lane = (idx + 1) % 3, isNext = true,
                        ),
                    )
                }
            }
        }
    }

    if (!enabled) return
    BoxWithConstraints(
        modifier.clearAndSetSemantics { },
    ) {
        val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
        items.toList().forEach { item ->
            key(item.id) {
                DanmakuLine(
                    item = item,
                    widthPx = widthPx,
                    speed = speed,
                    alpha = alpha * if (item.isNext) 0.62f else 1f,
                    palette = palette,
                    onDone = { items.remove(item) },
                )
            }
        }
    }
}

@Composable
private fun DanmakuLine(
    item: DanmakuItem,
    widthPx: Float,
    speed: Float,
    alpha: Float,
    palette: CoverPalette,
    onDone: () -> Unit,
) {
    // x 从屏外右（1.05）匀速飘到屏外左（-1.15），时长随速度缩放
    val x = remember(item.id) { Animatable(1.05f) }
    LaunchedEffect(item.id, speed) {
        val durationMs = (9200 / speed.coerceIn(0.5f, 2f)).toInt()
        x.animateTo(
            targetValue = -1.15f,
            animationSpec = tween(durationMs, easing = LinearEasing),
        )
        onDone()
    }
    Box(
        Modifier
            .fillMaxSize()
            .offset { IntOffset(0, item.lane * 40.dp.roundToPx()) },
    ) {
        Text(
            text = item.text,
            fontSize = if (item.isNext) 15.sp else 17.sp,
            lineHeight = 22.sp,
            fontWeight = if (item.isNext) FontWeight.Medium else FontWeight.SemiBold,
            color = palette.deep.copy(alpha = alpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                shadow = Shadow(
                    color = Color.White.copy(alpha = 0.55f * alpha),
                    blurRadius = 6f,
                ),
            ),
            modifier = Modifier
                .graphicsLayer {
                    translationX = x.value * widthPx
                    this.alpha = alpha
                }
                .clip(RoundedCornerShape(999.dp))
                .background(Color.White.copy(alpha = 0.28f * alpha))
                .padding(horizontal = 14.dp, vertical = 5.dp),
        )
    }
}

/**
 * 歌词页底部快速开关（与翻译/罗马音/舞台同排）。
 * PlayerPage 的 PlayerIconAction 是 private，这里自带同款玻璃圆钮
 * 样式（42dp 视觉 / 48dp 触摸），避免改共享组件可见性。
 */
@Composable
fun DanmakuToggleButton(
    vm: AppViewModel,
    palette: CoverPalette,
    hapticOn: Boolean = true,
) {
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val on = remember(settingsVer) { vm.store.danmakuEnabled }
    val c = LocalFlyme.current
    Box(
        Modifier
            .size(48.dp)
            .flymeClickable(
                if (on) "关闭歌词弹幕" else "开启歌词弹幕",
                selected = on, haptic = hapticOn, pressScale = 0.92f,
            ) {
                vm.store.danmakuEnabled = !on
                vm.toast(if (!on) "歌词弹幕已开启" else "歌词弹幕已关闭")
            },
    ) {
        Box(
            Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(
                    if (on) palette.button.copy(alpha = 0.24f)
                    else Color.White.copy(alpha = if (c.dark) 0.10f else 0.45f),
                ),
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            androidx.compose.material3.Icon(
                Icons.Outlined.Subtitles,
                contentDescription = null,
                tint = if (on) palette.deep else palette.deepSoft,
                modifier = Modifier.size(21.dp),
            )
        }
    }
}
