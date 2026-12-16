package com.xthlove.flymemusic.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.xthlove.flymemusic.data.LyricLine
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * 歌词舞台（演唱会提词器）：封面放大虚化作流动背景 + 取色深色罩，
 * 当前句逐字大字居中、发光、随鼓点极轻微胀缩；上一句/下一句
 * 小字淡显在上下，换句时整组上推淡入。复用播放页已有的逐字
 * 歌词数据与精细位置，不新增请求。
 *
 * 背景虚化用 Modifier.blur（API 31+ 真虚化；低版本系统自动
 * 退化为不虚化，靠深色罩 + 渐变仍保证大字可读，不假装虚化）。
 * 流动 = 背景图随运动时钟缓慢平移/缩放（phase 绘制层读取），
 * 暂停缓停、减少动态时静止（由调用方 phase/motionEnabled 控制）。
 */
@Composable
fun LyricStage(
    trackName: String,
    artistText: String,
    coverUrl: String,
    palette: CoverPalette,
    lyrics: List<LyricLine>,
    currentIndex: Int,
    finePosMs: State<Long>,
    offsetMs: Long,
    isPlaying: Boolean,
    loading: Boolean,
    showTrans: Boolean,
    hasTrans: Boolean,
    phase: State<Float>?,
    beat: State<BeatVisuals>?,
    hapticOn: Boolean,
    onToggleTrans: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeekToLine: (Long) -> Unit,
    onExit: () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(Color(0xFF0B0B0E))) {
        // ---- 背景：封面放大虚化 + 缓慢流动 ----
        if (coverUrl.isNotBlank()) {
            AsyncImage(
                model = coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
                    .graphicsLayer {
                        // 放大 1.35 倍盖住虚化边缘；随 phase 缓慢漂移
                        val t = phase?.value ?: 0f
                        val driftX = cos((t / 46f * 2 * PI).toFloat()) * 26f
                        val driftY = sin((t / 58f * 2 * PI).toFloat()) * 20f
                        scaleX = 1.38f; scaleY = 1.38f
                        translationX = driftX; translationY = driftY
                    }
                    .blur(64.dp),
            )
        }
        // 取色深色罩：上深下更深，中间透出封面色气；保证白字对比
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(
                        palette.deep.copy(alpha = 0.62f),
                        Color.Black.copy(alpha = 0.42f),
                        Color.Black.copy(alpha = 0.72f),
                    )
                )
            )
        )
        // 鼓点光晕（舞台版更含蓄，只在画面中心轻轻透光）
        if (beat != null) {
            BeatGlow(
                palette = palette, beat = beat, dark = true,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Column(
            Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 30.dp)
                .padding(top = 14.dp, bottom = 20.dp),
        ) {
            // ---- 顶栏：歌名/歌手 + 退出舞台 ----
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        trackName, fontSize = 19.sp, lineHeight = 24.sp,
                        fontWeight = FontWeight.Bold, color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        artistText, fontSize = 14.sp, lineHeight = 18.sp,
                        color = Color.White.copy(alpha = 0.72f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    Modifier.size(44.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                        .flymeClickable("退出歌词舞台", haptic = hapticOn) { onExit() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.FullscreenExit, null,
                        tint = Color.White, modifier = Modifier.size(21.dp),
                    )
                }
            }

            // ---- 舞台主体：上句 / 当前句 / 下句 ----
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (lyrics.isEmpty()) {
                    Text(
                        "暂无歌词", fontSize = 22.sp, lineHeight = 28.sp,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                } else {
                    // 换句整组上推淡入，像提词器翻页
                    AnimatedContent(
                        targetState = currentIndex,
                        transitionSpec = {
                            (fadeIn(tween(460, easing = FastOutSlowInEasing)) +
                                slideInVertically(tween(460, easing = FastOutSlowInEasing)) { it / 5 })
                                .togetherWith(
                                    fadeOut(tween(260)) +
                                        slideOutVertically(tween(360, easing = FastOutSlowInEasing)) { -it / 6 }
                                )
                        },
                        label = "lyricStageLine",
                    ) { idx ->
                        val prev = lyrics.getOrNull(idx - 1)
                        val cur = lyrics.getOrNull(idx)
                        val next = lyrics.getOrNull(idx + 1)
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            StageSideLine(prev?.text, hapticOn) {
                                prev?.let { onSeekToLine(it.timeMs) }
                            }
                            Spacer(Modifier.height(30.dp))
                            if (cur != null) {
                                // 当前句：鼓点极轻微胀缩（+1.6% 上限，克制）
                                Box(
                                    Modifier.graphicsLayer {
                                        val p = beat?.value?.pulse ?: 0f
                                        val s = 1f + p * 0.016f
                                        scaleX = s; scaleY = s
                                    }
                                ) {
                                    if (cur.words.isNotEmpty()) {
                                        val pos = finePosMs.value - offsetMs
                                        val lineEnd = lyrics.getOrNull(idx + 1)?.timeMs
                                            ?: (cur.words.last().startMs +
                                                max(cur.words.last().durMs, 400L))
                                        Text(
                                            stageKaraokeText(cur, pos, lineEnd),
                                            fontSize = 40.sp, lineHeight = 54.sp,
                                            fontWeight = FontWeight.Bold,
                                            textAlign = TextAlign.Center,
                                            style = TextStyle(
                                                shadow = Shadow(
                                                    color = palette.accent.copy(alpha = 0.55f),
                                                    offset = Offset(0f, 0f),
                                                    blurRadius = 26f,
                                                ),
                                            ),
                                        )
                                    } else {
                                        Text(
                                            cur.text.ifBlank { "···" },
                                            fontSize = 40.sp, lineHeight = 54.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            textAlign = TextAlign.Center,
                                            style = TextStyle(
                                                shadow = Shadow(
                                                    color = palette.accent.copy(alpha = 0.55f),
                                                    offset = Offset(0f, 0f),
                                                    blurRadius = 26f,
                                                ),
                                            ),
                                        )
                                    }
                                }
                                if (showTrans && cur.translation.isNotBlank()) {
                                    Spacer(Modifier.height(16.dp))
                                    Text(
                                        cur.translation,
                                        fontSize = 19.sp, lineHeight = 26.sp,
                                        color = Color.White.copy(alpha = 0.82f),
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            } else {
                                Text(
                                    "···", fontSize = 40.sp, lineHeight = 54.sp,
                                    fontWeight = FontWeight.Bold, color = Color.White,
                                )
                            }
                            Spacer(Modifier.height(30.dp))
                            StageSideLine(next?.text, hapticOn) {
                                next?.let { onSeekToLine(it.timeMs) }
                            }
                        }
                    }
                }
            }

            // ---- 底栏：翻译（有数据才出现）+ 播放 ----
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasTrans) {
                    Box(
                        Modifier.size(48.dp)
                            .clip(CircleShape)
                            .background(
                                if (showTrans) Color.White.copy(alpha = 0.30f)
                                else Color.White.copy(alpha = 0.14f)
                            )
                            .border(0.75.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                            .flymeClickable(
                                if (showTrans) "隐藏歌词翻译" else "显示歌词翻译",
                                haptic = hapticOn, selected = showTrans,
                            ) { onToggleTrans() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Outlined.Translate, null,
                            tint = Color.White, modifier = Modifier.size(21.dp),
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier.size(64.dp)
                        .flymeClickable(
                            if (loading) "正在加载"
                            else if (isPlaying) "暂停" else "播放",
                            haptic = hapticOn, pressScale = 0.94f,
                        ) { onTogglePlay() }
                        .shadow(16.dp, CircleShape)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.92f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (loading) {
                        CircularProgressIndicator(
                            Modifier.size(26.dp),
                            color = palette.deep, strokeWidth = 2.5.dp,
                        )
                    } else {
                        FineIcon(
                            if (isPlaying) FineGlyph.Pause else FineGlyph.Play,
                            palette.deep, Modifier.size(28.dp),
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                // 与左侧等宽占位，播放钮保持居中
                Spacer(Modifier.size(48.dp))
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "点上一句 / 下一句可跳转",
                fontSize = 12.sp, lineHeight = 16.sp,
                color = Color.White.copy(alpha = 0.45f),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 舞台上/下句：小字淡显，可点按跳转；无句时占位保持版式稳定。 */
@Composable
private fun StageSideLine(text: String?, hapticOn: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .then(
                if (!text.isNullOrBlank()) Modifier.flymeClickable(
                    "跳到这一句：$text", haptic = hapticOn, pressScale = 0.99f,
                ) { onClick() } else Modifier
            )
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text?.ifBlank { "···" } ?: " ",
            fontSize = 19.sp, lineHeight = 26.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White.copy(alpha = 0.42f),
            textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 舞台逐字扫光：未唱为半透明白、已唱为纯白（发光由 TextStyle
 * shadow 承担）。与普通歌词页 karaokeText 同一羽化算法，
 * 舞台字号大、羽化宽度略放宽，扫光更柔。
 */
private fun stageKaraokeText(
    line: LyricLine, posMs: Long, lineEndMs: Long,
): AnnotatedString = buildAnnotatedString {
    val played = Color.White
    val unplayed = Color.White.copy(alpha = 0.38f)
    for (word in line.words) {
        val dur = when {
            word.durMs > 0 -> word.durMs
            lineEndMs > word.startMs -> lineEndMs - word.startMs
            else -> 400L
        }
        val chars = word.text.toList()
        if (chars.isEmpty()) continue
        val perChar = dur.toFloat() / chars.size
        for ((i, ch) in chars.withIndex()) {
            val charStart = word.startMs + perChar * i
            val raw = ((posMs - charStart) / perChar + 0.45f).coerceIn(0f, 1f)
            val t = raw * raw * (3f - 2f * raw)
            withStyle(SpanStyle(color = lerp(unplayed, played, t))) {
                append(ch.toString())
            }
        }
    }
}
