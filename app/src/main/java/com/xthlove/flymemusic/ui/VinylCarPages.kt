package com.xthlove.flymemusic.ui

import android.app.Activity
import android.view.WindowManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.carModeLastOn
import com.xthlove.flymemusic.data.formatDuration
import com.xthlove.flymemusic.data.vinylEnabled
import com.xthlove.flymemusic.data.vinylIntensity
import com.xthlove.flymemusic.player.VinylEffect
import com.xthlove.flymemusic.player.VinylEffectState

/**
 * 41. 老歌黑胶复古音效页：开关 + 强度。
 * 声音实现见 player/VinylEffect.kt（本地合成噼啪噪声 +
 * 高频滚降，与音乐同一条 PCM 链混音）。
 */
@Composable
fun VinylEffectPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val playerState by vm.player.state.collectAsState()
    var enabled by remember(settingsVer) { mutableStateOf(vm.store.vinylEnabled) }
    var intensity by remember(settingsVer) {
        mutableFloatStateOf(vm.store.vinylIntensity)
    }
    // 进页先把持久化初值同步给音频状态（冷启动后第一次进页也对齐）
    DisposableEffect(Unit) {
        VinylEffectState.syncFrom(vm.store)
        onDispose { }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "黑胶复古")
            Text(
                "给歌曲叠上黑胶唱片的盘面噼啪声，并把高频滚降做旧，" +
                    "听老歌更有年代感。噪声是本机实时合成的，不是录音素材。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                BatchBSwitchRow(
                    title = "黑胶复古音效",
                    hint = if (enabled) {
                        "已开启，正在播放的歌曲即时生效"
                    } else {
                        "开启后对所有歌曲生效，关掉立即恢复原声"
                    },
                    checked = enabled,
                ) { on ->
                    enabled = on
                    VinylEffect.setEnabled(vm.store, on)
                    vm.toast(if (on) "黑胶复古已开启" else "黑胶复古已关闭")
                }
                if (enabled) {
                    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "做旧强度", style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                when {
                                    intensity < 0.34f -> "轻 · 淡淡盘面声"
                                    intensity < 0.72f -> "中 · 像旧唱片"
                                    else -> "重 · 划痕感明显"
                                },
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                        Slider(
                            value = intensity,
                            modifier = Modifier.a11ySlider(
                                "黑胶效果强度", "${(intensity * 100).toInt()}%",
                            ),
                            onValueChange = { v ->
                                intensity = v
                                // 拖动中只改音频状态即时试听，松手才落盘
                                VinylEffectState.intensity = v
                            },
                            onValueChangeFinished = {
                                VinylEffect.setIntensity(vm.store, intensity)
                            },
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = c.ink,
                                activeTrackColor = c.ink,
                                inactiveTrackColor = c.inset,
                            ),
                        )
                        Row(Modifier.fillMaxWidth()) {
                            Text(
                                "高频更亮 · 噼啪稀疏", style = FlymeType.micro, color = c.ink3,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "高频更闷 · 噼啪密集", style = FlymeType.micro, color = c.ink3,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        SegmentedControl(
                            listOf("轻", "中", "重"),
                            when {
                                intensity < 0.34f -> 0
                                intensity < 0.72f -> 1
                                else -> 2
                            },
                        ) { i ->
                            val v = listOf(0.25f, 0.5f, 0.85f)[i]
                            intensity = v
                            VinylEffect.setIntensity(vm.store, v)
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    BatchBCardTitle("听感说明")
                    Spacer(Modifier.height(8.dp))
                    BatchBNote(
                        "高频滚降：强度越大，高频截止越低（约 12kHz 到 3.8kHz），" +
                            "声音越闷、越像老唱片；同时有一点轻微饱和染色。",
                    )
                    Spacer(Modifier.height(6.dp))
                    BatchBNote(
                        "噼啪噪声：随机触发的短脉冲加一层很轻的盘面底噪，" +
                            "左右声道各自独立。安静段落最明显，副歌时会被音乐盖住，" +
                            "这是真黑胶也有的听感。",
                    )
                    Spacer(Modifier.height(6.dp))
                    BatchBNote(
                        "噪声与音乐在同一条播放链混音：暂停时噼啪声跟着停，" +
                            "切歌不断。没有做转速抖动（wow/flutter），音高不会飘。",
                    )
                    val cur = playerState.current
                    if (cur != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "当前歌曲：《${cur.name}》${cur.artistText}" +
                                if (playerState.isPlaying) " · 播放中" else " · 已暂停",
                            style = FlymeType.caption, color = c.ink2,
                        )
                    } else {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "现在没有正在播放的歌曲，先播一首老歌再回来调强度。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 44. 车载大字模式：歌名/歌手、上一首/播放/下一首、收藏、
 * 语音点歌/控制（CarVoiceBar，系统识别+文本降级），
 * 按钮 88–128dp、间距拉开防误触；可锁定（锁定后收藏与退出
 * 隐藏，长按锁图标解锁，颠簸时不会误退）。进入时保持屏幕常亮，
 * 退出恢复。不是 Android Auto 界面，是手机支架场景的大字页；
 * 车机/蓝牙按键仍走 MediaSession（PlaybackService 已有）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CarModePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val state by vm.player.state.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    var locked by remember { mutableStateOf(false) }
    val track = state.current
    val isFav = track != null && favorites.any { it.key == track.key }

    // 进入记下「开过」，保持常亮；离开恢复系统熄屏策略
    DisposableEffect(Unit) {
        vm.store.carModeLastOn = true
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = 12.dp, bottom = 24.dp),
    ) {
        // 顶栏：退出与锁定，离主按钮区远，防误触
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (!locked) {
                Box(
                    Modifier.size(64.dp).clip(RoundedCornerShape(FlymeTokens.radiusInner))
                        .background(c.inset)
                        .combinedClickable(
                            onClick = {
                                vm.store.carModeLastOn = false
                                vm.back()
                            },
                        )
                        .semantics { contentDescription = "退出车载大字模式" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.Close, null, tint = c.ink,
                        modifier = Modifier.size(32.dp))
                }
            } else {
                Spacer(Modifier.size(64.dp))
            }
            Spacer(Modifier.weight(1f))
            Text(
                if (locked) "已锁定 · 长按锁解锁" else "车载大字",
                style = FlymeType.title,
                fontWeight = FontWeight.SemiBold, color = c.ink2,
            )
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(64.dp).clip(RoundedCornerShape(FlymeTokens.radiusInner))
                    .background(c.inset)
                    .combinedClickable(
                        onClick = { if (!locked) locked = true },
                        onLongClick = { if (locked) locked = false },
                    )
                    .semantics {
                        contentDescription =
                            if (locked) "长按解锁" else "锁定，防止误触退出"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (locked) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                    null, tint = c.ink, modifier = Modifier.size(30.dp),
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        // 歌名区：大字、居中、两行封顶
        if (track == null) {
            Text(
                "还没有在播的歌",
                style = FlymeType.display,
                fontWeight = FontWeight.Bold, color = c.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "先在发现页选一首歌播放，再回来用大字模式",
                style = FlymeType.title, color = c.ink2,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                CoverImage(
                    state.coverUrl.ifBlank { track.coverUrl }, track.name, 180, 28,
                )
            }
            Spacer(Modifier.height(22.dp))
            Text(
                track.name,
                fontSize = 36.sp, lineHeight = 44.sp,
                fontWeight = FontWeight.Bold, color = c.ink,
                textAlign = TextAlign.Center, maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                track.artistText,
                style = FlymeType.titleLarge, color = c.ink2,
                textAlign = TextAlign.Center, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            // 进度只读大字（驾驶时不提供拖动，防分心误触）
            val dur = if (state.durationMs > 0) state.durationMs else track.durationMs
            Text(
                "${formatDuration(state.positionMs)} / ${formatDuration(dur)}" +
                    if (state.loading) " · 加载中" else "",
                style = FlymeType.sheetTitle, color = c.ink3,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            if (dur > 0) {
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.fillMaxWidth().height(8.dp)
                        .clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.inset),
                ) {
                    val frac = (state.positionMs.toFloat() / dur).coerceIn(0f, 1f)
                    Box(
                        Modifier.fillMaxWidth(frac).height(8.dp)
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.ink),
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))

        // 主按钮区：上一首 / 播放 / 下一首，间距 20dp 防连误触
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CarBigButton(
                icon = Icons.Filled.SkipPrevious, desc = "上一首",
                sizeDp = 96, iconDp = 52,
                container = c.inset, tint = c.ink,
                modifier = Modifier.weight(1f),
            ) { vm.player.previous() }
            CarBigButton(
                icon = if (state.isPlaying) Icons.Filled.Pause
                else Icons.Filled.PlayArrow,
                desc = if (state.isPlaying) "暂停" else "播放",
                sizeDp = 128, iconDp = 68,
                container = c.ink,
                tint = if (c.dark) Color(0xFF111114) else Color.White,
                modifier = Modifier.weight(1.25f),
            ) { vm.player.togglePlay() }
            CarBigButton(
                icon = Icons.Filled.SkipNext, desc = "下一首",
                sizeDp = 96, iconDp = 52,
                container = c.inset, tint = c.ink,
                modifier = Modifier.weight(1f),
            ) { vm.player.next() }
        }

        Spacer(Modifier.height(20.dp))

        // 收藏：整行大按钮；锁定时隐藏，避免误触改收藏
        if (!locked && track != null) {
            Row(
                Modifier.fillMaxWidth().height(76.dp)
                    .clip(RoundedCornerShape(FlymeTokens.radiusCard)).background(c.inset)
                    .combinedClickable(onClick = {
                        val nowFav = vm.store.toggleFavorite(track)
                        vm.toast(if (nowFav) "已收藏" else "已取消收藏")
                    })
                    .semantics {
                        contentDescription =
                            if (isFav) "取消收藏《${track.name}》"
                            else "收藏《${track.name}》"
                    },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (isFav) Icons.Filled.Favorite
                    else Icons.Outlined.FavoriteBorder,
                    null,
                    tint = if (isFav) Color(0xFFE0657A) else c.ink,
                    modifier = Modifier.size(34.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    if (isFav) "已收藏" else "收藏这首歌",
                    style = FlymeType.titleLarge,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
            }
        } else {
            // 占位保持布局不跳动
            Spacer(Modifier.height(76.dp))
        }

        Spacer(Modifier.height(14.dp))

        // 语音点歌/控制：锁定时也保留（驾驶中主要交互），
        // 无识别服务/无权限时自动降级打字（见 CarVoice.kt）
        CarVoiceBar(vm)

        Spacer(Modifier.height(14.dp))
        BatchBNote(
            "驾驶时请只用方向盘/蓝牙按键或语音，屏幕只看一眼歌名。" +
                "本页保持屏幕常亮，退出后恢复系统熄屏。",
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CarBigButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    desc: String,
    sizeDp: Int,
    iconDp: Int,
    container: Color,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier.height(sizeDp.dp).clip(CircleShape).background(container)
            .combinedClickable(onClick = onClick)
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(iconDp.dp))
    }
}
