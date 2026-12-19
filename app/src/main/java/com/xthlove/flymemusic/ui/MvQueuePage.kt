package com.xthlove.flymemusic.ui

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Intent
import android.graphics.drawable.Icon
import android.content.Context
import android.os.Build
import android.util.Rational
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.xthlove.flymemusic.data.ContentApi
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.formatCount
import com.xthlove.flymemusic.data.formatDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data object MvQueueHome : Screen

/**
 * 画中画共享状态：哪个 ExoPlayer 正在放 MV（单首 MV 页与
 * MV 队列页共用）、是否已进入 PiP 小窗。
 * MainActivity 的 onUserLeaveHint / onPictureInPictureModeChanged
 * 与 AppRoot 的 PiP 画面都读这里，不各记一份。
 */
object MvPipState {
    /** 当前 MV 播放器（页面退出时清掉）。 */
    @Volatile
    var activeExo: ExoPlayer? = null

    /** MV 切下一首的回调（PiP 遥控按钮用，队列页注册）。 */
    @Volatile
    var onNext: (() -> Unit)? = null

    private val _inPip = MutableStateFlow(false)
    val inPip: StateFlow<Boolean> = _inPip

    fun setInPip(on: Boolean) {
        _inPip.value = on
    }

    val isMvPlaying: Boolean
        get() = activeExo?.isPlaying == true

    const val ACTION_PIP_TOGGLE = "com.xthlove.flymemusic.PIP_TOGGLE"
    const val ACTION_PIP_NEXT = "com.xthlove.flymemusic.PIP_NEXT"

    /** 进入画中画小窗（16:9 + 播放/暂停、下一首遥控按钮）。
     *  不支持/失败返回 false，调用方人话提示。 */
    fun enterPip(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return try {
            fun action(code: Int, act: String, title: String, iconRes: Int) =
                RemoteAction(
                    Icon.createWithResource(activity, iconRes),
                    title, title,
                    PendingIntent.getBroadcast(
                        activity, code,
                        Intent(act).setPackage(activity.packageName),
                        PendingIntent.FLAG_UPDATE_CURRENT or
                            PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
            val builder = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .setActions(
                    listOf(
                        action(
                            1, ACTION_PIP_TOGGLE, "播放/暂停",
                            android.R.drawable.ic_media_pause,
                        ),
                        action(
                            2, ACTION_PIP_NEXT, "下一首",
                            android.R.drawable.ic_media_next,
                        ),
                    ),
                )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setAutoEnterEnabled(isMvPlaying)
            }
            activity.enterPictureInPictureMode(builder.build())
        } catch (_: Exception) {
            false
        }
    }
}

/** PiP 小窗画面：只放视频面，绑定当前 MV 播放器。 */
@Composable
fun MvPipSurface() {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).also { sv ->
                    MvPipState.activeExo?.setVideoSurfaceView(sv)
                }
            },
            update = { sv -> MvPipState.activeExo?.setVideoSurfaceView(sv) },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private data class MvQueueItem(
    val track: Track,
    val mvId: String,
)

/**
 * MV 播放队列 + 画中画：
 * - 队列来源：当前播放队列（没有就用收藏/最近），逐首查真实
 *   mvid，只把有 MV 的歌排进来连播；查不到的如实计数说明。
 * - 连播：播完自动下一首；播放失败人话提示并自动跳过，
 *   连续失败 3 首停住，不无限循环报错。
 * - 切歌同步：「跟随当前歌曲」开时，音乐队列切到哪首，
 *   MV 就跳到那首的 MV；MV 连播期间音乐保持暂停避免双声，
 *   队列顺序与音乐队列一致。
 * - 画中画：点按钮进小窗，或播放中按 Home 自动进小窗
 *   （MainActivity.onUserLeaveHint），小窗可暂停/下一首。
 */
@Composable
fun MvQueuePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playerState by vm.player.state.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()

    var items by remember { mutableStateOf<List<MvQueueItem>>(emptyList()) }
    var resolving by remember { mutableStateOf(false) }
    var resolveNote by remember { mutableStateOf<String?>(null) }
    var index by remember { mutableIntStateOf(-1) }
    var info by remember { mutableStateOf<ContentApi.MvInfo?>(null) }
    var quality by remember { mutableIntStateOf(-1) }
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var notice by remember { mutableStateOf<String?>(null) }
    var followCurrent by remember { mutableStateOf(true) }
    var consecutiveFailures by remember { mutableIntStateOf(0) }

    val exo = remember { ExoPlayer.Builder(context).build() }

    fun humanMvError(e: PlaybackException): String = when {
        e.errorCodeName.contains("NETWORK") ||
            e.errorCodeName.contains("IO") ->
            "网络不稳，这个 MV 没加载出来"
        e.errorCodeName.contains("DECODER") ||
            e.errorCodeName.contains("FORMAT") ->
            "这个 MV 的格式手机播不了"
        else -> "这个 MV 播放失败"
    }

    fun playAt(i: Int, auto: Boolean = false) {
        val item = items.getOrNull(i) ?: return
        index = i
        info = null
        if (!auto) consecutiveFailures = 0
        vm.player.pause()
        scope.launch {
            try {
                val mv = ContentApi.mvDetail(item.mvId)
                if (index != i) return@launch // 已切走，旧结果作废
                info = mv
                val best = mv.urls.maxByOrNull { it.first } ?: mv.urls.first()
                quality = best.first
                exo.setMediaItem(MediaItem.fromUri(best.second))
                exo.prepare()
                exo.playWhenReady = true
            } catch (e: Exception) {
                if (index != i) return@launch
                consecutiveFailures++
                notice = "《${item.track.name}》的 MV 没打开" +
                    "（${e.message ?: "接口没返回"}）"
                if (consecutiveFailures < 3 && i + 1 < items.size) {
                    notice += "，已自动跳到下一首"
                    playAt(i + 1, auto = true)
                } else if (i + 1 >= items.size) {
                    notice += "，队列里没有下一首了"
                } else {
                    notice += "，连续几个都打不开，先停在这里，检查网络后点一首重试"
                }
            }
        }
    }

    fun next(auto: Boolean = false) {
        if (items.isEmpty()) return
        val target = index + 1
        if (target >= items.size) {
            notice = "MV 队列播完了"
            exo.pause()
            return
        }
        playAt(target, auto = auto)
    }

    // 建队列：当前播放队列优先（只取网易云曲目，MV 数据来自网易云），
    // 没有就用收藏+最近。逐首查 mvid，查到的才入队。
    LaunchedEffect(Unit) {
        resolving = true
        val source = playerState.queue
            .filter { it.source == "netease" }
            .ifEmpty {
                (favorites + recents).filter { it.source == "netease" }
                    .distinctBy { it.key }
            }
            .take(40)
        if (source.isEmpty()) {
            resolving = false
            resolveNote = "先播几首网易云的歌，或收藏一些歌，这里会把有 MV 的排成队列"
            return@LaunchedEffect
        }
        val found = mutableListOf<MvQueueItem>()
        var checked = 0
        for (track in source) {
            checked++
            resolveNote = "正在查哪些歌有 MV（$checked/${source.size}）…"
            val mvId = try {
                ContentApi.songMvId(track.id)
            } catch (_: Exception) {
                0L
            }
            if (mvId > 0) found.add(MvQueueItem(track, mvId.toString()))
        }
        items = found
        resolving = false
        resolveNote = when {
            found.isEmpty() ->
                "这 ${source.size} 首歌都没有 MV，换个队列再来"
            found.size < source.size ->
                "${source.size} 首里 ${found.size} 首有 MV，已排成连播队列"
            else -> "${found.size} 首都有 MV，已排成连播队列"
        }
        if (found.isNotEmpty()) {
            // 从当前歌曲的 MV 开始（队列里有的话），否则第一首
            val start = found.indexOfFirst {
                it.track.key == playerState.current?.key
            }.takeIf { it >= 0 } ?: 0
            playAt(start)
        }
    }

    // 切歌同步：跟随开时，音乐切到哪首 MV 跳到哪首
    LaunchedEffect(playerState.current?.key, followCurrent) {
        if (!followCurrent || items.isEmpty()) return@LaunchedEffect
        val key = playerState.current?.key ?: return@LaunchedEffect
        val target = items.indexOfFirst { it.track.key == key }
        if (target >= 0 && target != index) {
            notice = "已跟随当前歌曲切到《${items[target].track.name}》的 MV"
            playAt(target)
        }
    }

    DisposableEffect(Unit) {
        MvPipState.activeExo = exo
        MvPipState.onNext = { next() }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (playing) consecutiveFailures = 0
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) next(auto = true)
            }

            override fun onPlayerError(e: PlaybackException) {
                consecutiveFailures++
                val name = items.getOrNull(index)?.track?.name ?: "这个 MV"
                notice = "《$name》${humanMvError(e)}"
                if (consecutiveFailures < 3 && index + 1 < items.size) {
                    notice += "，已自动跳到下一首"
                    playAt(index + 1, auto = true)
                } else if (index + 1 >= items.size) {
                    notice += "，队列里没有下一首了"
                } else {
                    notice += "，连续几个都播不了，先停在这里，检查网络后重试"
                }
            }
        }
        exo.addListener(listener)
        onDispose {
            exo.removeListener(listener)
            if (MvPipState.activeExo === exo) MvPipState.activeExo = null
            MvPipState.onNext = null
            exo.release()
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            positionMs = exo.currentPosition.coerceAtLeast(0)
            durationMs = exo.duration.coerceAtLeast(0)
            delay(500)
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "MV 队列")
            Text(
                "把队列里有 MV 的歌排成连播，可进画中画小窗边看边用手机。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(14.dp))

            if (items.isNotEmpty() || info != null) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                        .background(Color.Black),
                ) {
                    AndroidView(
                        factory = { ctx ->
                            SurfaceView(ctx).also { exo.setVideoSurfaceView(it) }
                        },
                        update = { exo.setVideoSurfaceView(it) },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (!isPlaying) {
                        Box(
                            Modifier.align(Alignment.Center).size(64.dp)
                                .flymeClickable("播放 MV") { exo.play() }
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f))
                                .border(
                                    0.75.dp,
                                    Color.White.copy(alpha = 0.35f),
                                    CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.PlayArrow, null, tint = Color.White,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                val mv = info
                Text(
                    mv?.name?.takeIf { it.isNotBlank() }
                        ?: items.getOrNull(index)?.track?.name
                        ?: "MV",
                    style = FlymeType.title,
                    fontWeight = FontWeight.Bold, color = c.ink,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (mv != null) {
                    Text(
                        "${mv.artist} · 播放 ${formatCount(mv.playCount)}" +
                            " · 第 ${index + 1}/${items.size} 首",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Slider(
                    value = if (durationMs > 0) {
                        positionMs.toFloat() / durationMs
                    } else {
                        0f
                    },
                    onValueChange = { f ->
                        if (durationMs > 0) exo.seekTo((f * durationMs).toLong())
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = c.ink,
                        activeTrackColor = c.ink,
                        inactiveTrackColor = c.inset,
                    ),
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        formatDuration(positionMs), style = FlymeType.caption, color = c.ink2,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        formatDuration(durationMs), style = FlymeType.caption, color = c.ink2,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    InkCircleButton(
                        icon = Icons.Outlined.SkipPrevious, desc = "上一个 MV",
                        size = 48, iconSize = 24,
                    ) {
                        if (index > 0) playAt(index - 1)
                        else vm.toast("已经是队列第一首了")
                    }
                    InkCircleButton(
                        icon = if (isPlaying) Icons.Filled.Pause
                        else Icons.Filled.PlayArrow,
                        desc = if (isPlaying) "暂停" else "播放",
                        size = 56, iconSize = 30,
                    ) { if (exo.isPlaying) exo.pause() else exo.play() }
                    InkCircleButton(
                        icon = Icons.Outlined.SkipNext, desc = "下一个 MV",
                        size = 48, iconSize = 24,
                    ) { next() }
                    Spacer(Modifier.weight(1f))
                    // 清晰度（只列接口真实返回的档位）
                    mv?.urls?.forEach { (br, url) ->
                        val activeQ = br == quality
                        Box(
                            Modifier.height(38.dp)
                                .flymeClickable(
                                    "清晰度 ${br}p", selected = activeQ,
                                ) {
                                    if (!activeQ) {
                                        val pos = exo.currentPosition
                                        quality = br
                                        exo.setMediaItem(MediaItem.fromUri(url))
                                        exo.prepare()
                                        exo.seekTo(pos)
                                        exo.playWhenReady = true
                                    }
                                }
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (activeQ) c.ink else c.inset)
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "${br}p", style = FlymeType.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (activeQ) c.onInk else c.ink2,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    InkPillButton("画中画小窗") {
                        val activity = context as? Activity
                        if (activity == null ||
                            !MvPipState.enterPip(activity)
                        ) {
                            vm.toast("这台手机没能进入画中画，检查系统画中画权限")
                        }
                    }
                    Box(
                        Modifier.height(48.dp)
                            .flymeClickable(
                                "跟随当前歌曲", selected = followCurrent,
                            ) { followCurrent = !followCurrent }
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (followCurrent) c.ink else c.inset)
                            .padding(horizontal = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Outlined.PictureInPictureAlt, null,
                                tint = if (followCurrent) c.onInk else c.ink2,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (followCurrent) "跟随当前歌曲：开"
                                else "跟随当前歌曲：关",
                                style = FlymeType.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (followCurrent) c.onInk else c.ink2,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "播放中按 Home 也会自动进小窗；MV 连播时音乐保持暂停，避免两个声音叠在一起。",
                    style = FlymeType.micro, color = c.ink3,
                )
            }

            if (notice != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    notice!!, style = FlymeType.caption, color = c.warn,
                )
            }
            if (resolveNote != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    resolveNote!!, style = FlymeType.caption,
                    color = c.ink2,
                )
            }
            if (resolving) {
                Spacer(Modifier.height(12.dp))
                LoadingCard("正在组 MV 队列…")
            }
            Spacer(Modifier.height(14.dp))
        }

        if (!resolving && items.isEmpty()) {
            item {
                EmptyCard(
                    "队列里没有 MV",
                    resolveNote ?: "先播几首有 MV 的歌再来",
                    "返回",
                ) { vm.back() }
            }
        } else {
            itemsIndexed(items, key = { _, item -> item.mvId }) { i, item ->
                val active = i == index
                FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    Row(
                        Modifier.fillMaxWidth()
                            .flymeClickable("播放 ${item.track.name} 的 MV") {
                                playAt(i)
                            }
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CoverImage(item.track.coverUrl, item.track.name, 48, 12)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.track.name, style = FlymeType.body,
                                fontWeight = if (active) FontWeight.Bold
                                else FontWeight.SemiBold,
                                color = c.ink, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                item.track.artistText +
                                    if (active) {
                                        if (isPlaying) " · 正在播放" else " · 已暂停"
                                    } else {
                                        ""
                                    },
                                style = FlymeType.caption,
                                color = c.ink2, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            if (active && isPlaying) Icons.Filled.Pause
                            else Icons.Filled.PlayArrow,
                            null, tint = c.ink, modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
        }
    }
}
