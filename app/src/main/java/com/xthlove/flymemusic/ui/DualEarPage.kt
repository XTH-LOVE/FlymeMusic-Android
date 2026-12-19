package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.formatDuration
import com.xthlove.flymemusic.player.DualEarPlayer
import com.xthlove.flymemusic.player.DualEarSideState
import com.xthlove.flymemusic.player.EarSide
import kotlinx.coroutines.launch

/**
 * 17 双人耳机分声道：左耳一首、右耳一首。
 * 进入页面暂停主播放器（避免三首叠播）；离开页面释放双播放器。
 * 实现与限制见 DualEarPlayer 类注释，页面底部同步明说。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DualEarPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val player = remember {
        DualEarPlayer(context, vm.gd) { vm.store.qualityBr }
    }
    val state by player.state.collectAsState()
    var picking by remember { mutableStateOf<EarSide?>(null) }

    LaunchedEffect(Unit) {
        // 恢复上次音量；主播放器暂停让位
        player.setVolume(EarSide.LEFT, vm.store.getFloat("dualEarVolL", 0.8f))
        player.setVolume(EarSide.RIGHT, vm.store.getFloat("dualEarVolR", 0.8f))
        vm.player.pause()
    }
    DisposableEffect(Unit) {
        onDispose { player.release() }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "双人耳机分声道")
            Text(
                "一副耳机两个人分：一人戴左耳、一人戴右耳，各听各的歌。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))

            EarSideCard(
                vm = vm, title = "左耳", sideState = state.left,
                accent = Color(0xFF7C5CFC),
                onPick = { picking = EarSide.LEFT },
                onToggle = { player.toggle(EarSide.LEFT) },
                onVolume = {
                    player.setVolume(EarSide.LEFT, it)
                    vm.store.putFloat("dualEarVolL", it)
                },
            )
            Spacer(Modifier.height(12.dp))
            EarSideCard(
                vm = vm, title = "右耳", sideState = state.right,
                accent = Color(0xFF1DB584),
                onPick = { picking = EarSide.RIGHT },
                onToggle = { player.toggle(EarSide.RIGHT) },
                onVolume = {
                    player.setVolume(EarSide.RIGHT, it)
                    vm.store.putFloat("dualEarVolR", it)
                },
            )

            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth()) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    InkPillButton(
                        if (state.left.playing || state.right.playing) "两边都暂停" else "两边都播放",
                    ) { player.toggleBoth() }
                }
                Spacer(Modifier.width(12.dp))
                Box(
                    Modifier.size(48.dp).clip(CircleShape).background(c.inset)
                        .flymeClickable("左右互换歌曲") {
                            if (state.left.track != null && state.right.track != null) {
                                player.swap()
                            } else {
                                vm.toast("两边都选好歌才能互换")
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.SwapHoriz, null, tint = c.ink, modifier = Modifier.size(22.dp))
                }
            }

            Spacer(Modifier.height(18.dp))
            CreativeNote(
                "实现方式：两个独立播放器各挂一个声道隔离处理器——"
                    + "先把歌曲混成单声道（保住左右两边的内容），再只写"
                    + "目标声道、另一侧静音；音量各自独立。\n"
                    + "限制：离开本页即停止（没有通知栏控制）；两首歌各自"
                    + "缓冲不做同步；单声道混音会丢立体声声场；若系统"
                    + "无障碍里开了「单声道音频」，两边会被系统重新混到一起，"
                    + "需关掉它。主播放器已自动暂停，回去点播放即可恢复。",
            )
        }
    }

    picking?.let { side ->
        ModalBottomSheet(
            onDismissRequest = { picking = null },
            containerColor = c.surface,
        ) {
            DualEarPicker(vm, side) { track ->
                picking = null
                player.play(side, track)
            }
        }
    }
}

@Composable
private fun EarSideCard(
    vm: AppViewModel,
    title: String,
    sideState: DualEarSideState,
    accent: Color,
    onPick: () -> Unit,
    onToggle: () -> Unit,
    onVolume: (Float) -> Unit,
) {
    val c = LocalFlyme.current
    val track = sideState.track
    FlymeCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.Headphones, null, tint = accent, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        title, style = FlymeType.caption, color = c.ink2,
                    )
                    Text(
                        track?.name ?: "还没选歌",
                        style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        when {
                            sideState.error != null -> sideState.error
                            track == null -> "点「选歌」从收藏/最近/搜索里挑"
                            sideState.loading -> "正在解析播放链接…"
                            else -> "${track.artistText} · " +
                                "${formatDuration(sideState.positionMs)} / " +
                                formatDuration(
                                    if (sideState.durationMs > 0) sideState.durationMs
                                    else track.durationMs,
                                )
                        },
                        style = FlymeType.caption,
                        color = if (sideState.error != null) c.warn else c.ink2,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (track != null) {
                    CoverImage(vm.coverOf(track), track.name, 48, 12)
                    Spacer(Modifier.width(10.dp))
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).background(c.ink)
                            .flymeClickable(
                                if (sideState.playing) "暂停${title}" else "播放${title}",
                            ) { onToggle() },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (sideState.loading) {
                            FlymeLoadingIndicator(
                                Modifier.size(22.dp),
                                color = if (c.dark) Color(0xFF111114) else Color.White,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                if (sideState.playing) Icons.Filled.Pause
                                else Icons.Filled.PlayArrow,
                                null,
                                tint = if (c.dark) Color(0xFF111114) else Color.White,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("音量", style = FlymeType.caption, color = c.ink2)
                Slider(
                    value = sideState.volume,
                    onValueChange = onVolume,
                    valueRange = 0f..1f,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                        .a11ySlider("音量", "${(sideState.volume * 100).toInt()}%"),
                )
                Text(
                    "${(sideState.volume * 100).toInt()}%",
                    style = FlymeType.caption, color = c.ink2,
                )
                Spacer(Modifier.width(12.dp))
                Box(
                    Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(FlymeTokens.radiusChip))
                        .background(c.inset)
                        .flymeClickable("为${title}选歌") { onPick() }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text(
                        if (track == null) "选歌" else "换一首",
                        style = FlymeType.body,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                }
            }
        }
    }
}

/** 选歌面板：收藏 / 最近播放 / 搜索，三路真实数据。 */
@Composable
private fun DualEarPicker(vm: AppViewModel, side: EarSide, onPick: (Track) -> Unit) {
    val c = LocalFlyme.current
    val scope = rememberCoroutineScope()
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Track>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        Text(
            if (side == EarSide.LEFT) "给左耳选歌" else "给右耳选歌",
            style = FlymeType.sheetTitle,
            fontWeight = FontWeight.Bold, color = c.ink,
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            CreativeTextField(
                value = query, placeholder = "搜索歌名或歌手",
                modifier = Modifier.weight(1f),
            ) { query = it }
            Spacer(Modifier.width(10.dp))
            InkPillButton(if (searching) "搜索中" else "搜索") {
                if (query.isBlank() || searching) return@InkPillButton
                searching = true; message = null
                scope.launch {
                    try {
                        results = vm.gd.search("netease", query.trim(), 1, 20)
                        if (results.isEmpty()) message = "没搜到，换个关键词试试"
                    } catch (e: Exception) {
                        message = e.message ?: "搜索失败"
                    } finally {
                        searching = false
                    }
                }
            }
        }
        if (message != null) {
            Spacer(Modifier.height(8.dp))
            Text(friendlyErrorMessage(message), style = FlymeType.caption, color = c.warn)
        }
        val shown = when {
            results.isNotEmpty() -> "搜索结果" to results
            favorites.isNotEmpty() -> "我的收藏" to favorites.take(20)
            else -> "最近播放" to recents.take(20)
        }
        Spacer(Modifier.height(14.dp))
        CreativeSectionTitle(shown.first)
        Spacer(Modifier.height(4.dp))
        if (shown.second.isEmpty()) {
            CreativeNote("这里还没有歌，先在上面搜索一首。")
        } else {
            LazyColumn(Modifier.height(360.dp)) {
                itemsIndexed(
                    shown.second,
                    key = { i, t -> "dualear:${t.key}:$i" },
                    contentType = { _, _ -> "track" },
                ) { _, track ->
                    Box(Modifier.animateItem()) {
                    TrackRow(
                        track = track,
                        coverUrl = vm.coverOf(track),
                        isFavorite = vm.store.isFavorite(track),
                        onClick = { onPick(track) },
                        onToggleFavorite = { vm.store.toggleFavorite(track) },
                    )
                    }
                }
            }
        }
    }
}
