package com.xthlove.flymemusic.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 统一状态组件：空状态 / 失败重试 / 骨架屏。
 * 文案口径：标题说清「发生了什么」，提示说清「下一步能做什么」；
 * 失败一律给真实重试动作，不放假按钮。入场为轻淡入上浮（Apple 式克制动效）。
 */

/** 把原始异常信息翻成人话；已是人话的原样返回（截断防刷屏）。 */
fun friendlyErrorMessage(raw: String?): String {
    val msg = raw?.trim().orEmpty()
    if (msg.isBlank()) return "网络开小差了，稍后再试。"
    val lower = msg.lowercase()
    return when {
        "unknownhost" in lower || "unable to resolve" in lower ->
            "连不上网络，检查一下连接再重试。"
        "timeout" in lower || "timed out" in lower ->
            "等太久了，网络可能不稳定，再试一次。"
        "403" in msg -> "音源暂时拒绝了请求，稍后再试或换个音源。"
        "429" in msg -> "请求太频繁，稍等一下再重试。"
        "500" in msg || "502" in msg || "503" in msg ->
            "服务暂时不可用，稍后再试。"
        msg.length > 80 -> msg.take(80) + "…"
        else -> msg
    }
}

@Composable
private fun StateEnter(content: @Composable () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(320)) + slideInVertically(tween(320)) { it / 6 },
    ) { content() }
}

/**
 * 空状态卡：图标圆 + 标题 + 提示 + 可选真实动作。
 * compact=true 时减小内边距（底部表单/小卡内使用）。
 */
@Composable
fun EmptyState(
    title: String,
    hint: String,
    icon: ImageVector = Icons.Outlined.MusicNote,
    action: String? = null,
    compact: Boolean = false,
    onAction: (() -> Unit)? = null,
) {
    val c = LocalFlyme.current
    StateEnter {
        FlymeCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = if (compact) 20.dp else 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(56.dp).clip(CircleShape).background(c.inset),
                    contentAlignment = Alignment.Center,
                ) { Icon(icon, null, tint = c.ink2, modifier = Modifier.size(26.dp)) }
                Spacer(Modifier.height(14.dp))
                Text(
                    title, fontSize = 17.sp, lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.a11yLabel("$title。$hint"),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    hint, fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                    textAlign = TextAlign.Center,
                )
                if (action != null && onAction != null) {
                    Spacer(Modifier.height(18.dp))
                    InkPillButton(action, onAction)
                }
            }
        }
    }
}

/** 失败状态卡：人话原因 + 重试（onRetry 必须真实重新加载）。 */
@Composable
fun ErrorState(
    title: String,
    message: String?,
    retryLabel: String = "重试",
    onRetry: () -> Unit,
) {
    val c = LocalFlyme.current
    val friendly = friendlyErrorMessage(message)
    StateEnter {
        FlymeCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(56.dp).clip(CircleShape)
                        .background(c.warn.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.CloudOff, null, tint = c.warn,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    title, fontSize = 17.sp, lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.a11yLiveRegion("$title。$friendly"),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    friendly, fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(18.dp))
                InkPillButton(retryLabel, onRetry)
            }
        }
    }
}

// ---------------- 骨架屏 ----------------

@Composable
private fun shimmerAlpha(): Float {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.45f, targetValue = 0.9f,
        animationSpec = infiniteRepeatable(
            tween(900, easing = LinearEasing), RepeatMode.Reverse,
        ),
        label = "skeletonAlpha",
    )
    return alpha
}

@Composable
private fun SkeletonBox(modifier: Modifier, radius: Int = 8) {
    val c = LocalFlyme.current
    Box(
        modifier.clip(RoundedCornerShape(radius.dp))
            .background(c.inset.copy(alpha = shimmerAlpha())),
    )
}

/**
 * 歌曲列表骨架：与 TrackRow 同几何（封面 52/12dp + 两行文字），
 * 加载完成时布局不跳。label 供读屏播报。
 */
@Composable
fun TrackSkeletonRows(rows: Int = 5, label: String = "正在加载…") {
    FlymeCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(vertical = 6.dp).a11yLiveRegion(label),
        ) {
            repeat(rows) { i ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SkeletonBox(Modifier.size(52.dp), radius = 12)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        SkeletonBox(
                            Modifier.fillMaxWidth(if (i % 2 == 0) 0.55f else 0.42f)
                                .height(16.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                        SkeletonBox(Modifier.fillMaxWidth(0.36f).height(12.dp))
                    }
                    Spacer(Modifier.width(16.dp))
                    SkeletonBox(Modifier.width(34.dp).height(12.dp))
                }
            }
        }
    }
}

/** 歌单网格骨架（封面方块 + 标题行），列数随窗口分级。 */
@Composable
fun PlaylistGridSkeleton(rows: Int = 3, label: String = "正在加载歌单…") {
    val columns = flymeGridColumns()
    Column(
        Modifier.fillMaxWidth().a11yLiveRegion(label),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        repeat(rows) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                repeat(columns) {
                    Column(Modifier.weight(1f)) {
                        SkeletonBox(
                            Modifier.fillMaxWidth().height(150.dp), radius = 20,
                        )
                        Spacer(Modifier.height(10.dp))
                        SkeletonBox(Modifier.fillMaxWidth(0.8f).height(14.dp))
                        Spacer(Modifier.height(6.dp))
                        SkeletonBox(Modifier.fillMaxWidth(0.5f).height(11.dp))
                    }
                }
            }
        }
    }
}

/** 通用卡片骨架（标题 + 若干行），统计/我的等非列表加载用。 */
@Composable
fun CardSkeleton(lines: Int = 3, label: String = "正在加载…") {
    FlymeCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp).a11yLiveRegion(label)) {
            SkeletonBox(Modifier.fillMaxWidth(0.4f).height(18.dp))
            Spacer(Modifier.height(16.dp))
            repeat(lines) { i ->
                SkeletonBox(
                    Modifier.fillMaxWidth(if (i == lines - 1) 0.62f else 0.92f)
                        .height(13.dp),
                )
                if (i < lines - 1) Spacer(Modifier.height(10.dp))
            }
        }
    }
}
