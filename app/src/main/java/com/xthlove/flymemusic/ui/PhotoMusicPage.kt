package com.xthlove.flymemusic.ui

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.Coil
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.xthlove.flymemusic.data.PhotoMood
import com.xthlove.flymemusic.data.PhotoMusic
import com.xthlove.flymemusic.data.PhotoTone
import com.xthlove.flymemusic.data.PhotoVideoMuxer
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.photoMusicUseAi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 26 照片配乐页：选图（系统相册 Photo Picker，免存储权限）
 * → 本地色调分析 → 氛围判定（AI 解读色调描述 / 本地规则，明示来源）
 * → 真实音源配歌列表 → 选一首生成分享图，可保存/分享，
 * 可再合成 12 秒短视频（照片推近 + 歌曲中段，尽力实现，
 * 失败明说原因并保留图片路径）。
 *
 * 入口：我的页「照片配乐」/ 设置页，路由 Screen.PhotoMusic。
 */
@Composable
fun PhotoMusicPage(vm: AppViewModel, onBack: () -> Unit) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var photo by remember { mutableStateOf<Bitmap?>(null) }
    var tone by remember { mutableStateOf<PhotoTone?>(null) }
    var mood by remember { mutableStateOf<PhotoMood?>(null) }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var selected by remember { mutableStateOf<Track?>(null) }
    var shareImage by remember { mutableStateOf<Bitmap?>(null) }
    var phase by remember { mutableStateOf("") } // 分析/配歌/出图/视频进度文案
    var videoProgress by remember { mutableFloatStateOf(-1f) }
    var videoFile by remember { mutableStateOf<File?>(null) }
    var videoError by remember { mutableStateOf("") }
    val busy = phase.isNotBlank()

    fun renderShare(bmp: Bitmap, t: PhotoTone, m: PhotoMood, track: Track) {
        scope.launch {
            phase = "正在生成分享图…"
            val coverUrl = vm.coverOf(track)
            val cover = loadBitmap(context, coverUrl)
            shareImage = withContext(Dispatchers.Default) {
                PhotoMusic.renderShareImage(bmp, t, m, track, cover)
            }
            videoFile = null
            videoError = ""
            phase = ""
        }
    }

    fun runMatch(bmp: Bitmap, t: PhotoTone) {
        scope.launch {
            phase = if (vm.store.photoMusicUseAi) {
                "正在分析色调，请 AI 判断氛围…"
            } else {
                "正在按色调判断氛围…"
            }
            val m = if (vm.store.photoMusicUseAi) {
                PhotoMusic.moodWithAi(vm, t)
            } else {
                PhotoMusic.localMood(t)
            }
            mood = m
            phase = "正在按「${m.label}」去音源配歌…"
            val matched = PhotoMusic.matchTracks(vm, m)
            tracks = matched
            selected = matched.firstOrNull()
            shareImage = null
            videoFile = null
            videoError = ""
            phase = ""
            if (matched.isEmpty()) {
                vm.toast("没配到歌，换一张照片或稍后再试")
            } else if (selected != null) {
                renderShare(bmp, t, m, selected!!)
            }
        }
    }


    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            phase = "正在读取照片…"
            val loaded = try {
                PhotoMusic.loadAndAnalyze(context, uri)
            } catch (e: com.xthlove.flymemusic.data.PhotoImportException) {
                phase = ""
                vm.toast(e.message ?: "这张照片读不出来，换一张试试")
                return@launch
            } catch (e: Exception) {
                phase = ""
                vm.toast("这张照片读不出来，换一张试试")
                return@launch
            }
            photo = loaded.first
            tone = loaded.second
            runMatch(loaded.first, loaded.second)
        }
    }

    fun pickNow() {
        try {
            picker.launch(
                PickVisualMediaRequest(
                    ActivityResultContracts.PickVisualMedia.ImageOnly,
                ),
            )
        } catch (_: Exception) {
            vm.toast("系统相册打不开，请检查系统图片选择器")
        }
    }

    fun pick() {
        scope.launch {
            if (!vm.confirmSystemFirstUse(SystemGates.STORAGE_FILES)) {
                vm.toast(systemGateDeclinedText(SystemGates.STORAGE_FILES))
                return@launch
            }
            pickNow()
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(c.air)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        // 顶栏
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(48.dp)
                    .flymeClickable("返回", haptic = vm.store.hapticFeedback) { onBack() },
                contentAlignment = Alignment.Center,
            ) {
                FineIcon(FineGlyph.ChevronLeft, c.ink, Modifier.size(28.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "照片配乐", style = FlymeType.stat,
                    fontWeight = FontWeight.Bold, color = c.ink,
                )
                Text(
                    "选一张照片，按画面色调给你配一首歌",
                    style = FlymeType.caption, color = c.ink2,
                )
            }
        }

        if (photo == null) {
            Spacer(Modifier.height(28.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(72.dp).clip(CircleShape)
                            .background(c.insetBrush()),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Outlined.PhotoLibrary, null,
                            tint = c.ink, modifier = Modifier.size(32.dp),
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "从相册选一张照片", style = FlymeType.title,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "本地分析照片的色调、明暗与冷暖，判断氛围后去真实音源配歌；" +
                            "照片不会上传。开启 AI 时只把色调描述发给你的模型。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(20.dp))
                    PrimaryPillButton("选择照片", enabled = !busy) { pick() }
                }
            }
        } else {
            val bmp = photo!!
            val t = tone!!
            Spacer(Modifier.height(10.dp))
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "所选照片",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .clip(RoundedCornerShape(FlymeTokens.radiusCard)),
            )
            Spacer(Modifier.height(14.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // 主色色块
                        Box(
                            Modifier.size(18.dp).clip(CircleShape)
                                .background(Color(t.dominantColor)),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            mood?.let { "氛围：${it.label}" } ?: "氛围分析中…",
                            style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            Modifier.size(48.dp).flymeClickable(
                                "换一张照片", enabled = !busy,
                            ) { pick() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Refresh, null,
                                tint = c.ink2, modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        t.describe(),
                        style = FlymeType.caption, color = c.ink2,
                    )
                    mood?.let { m ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (m.fromAi) {
                                "氛围由 AI（${m.aiModelName.ifBlank { "当前模型" }}）" +
                                    "根据色调描述判断，歌曲来自真实音源搜索"
                            } else {
                                "氛围由本地色调规则判断，歌曲来自真实音源搜索"
                            },
                            style = FlymeType.micro, color = c.ink3,
                        )
                    }
                }
            }

            if (busy) {
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FlymeLoadingIndicator(
                        Modifier.size(20.dp), color = c.ink, strokeWidth = 2.5.dp,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(phase, style = FlymeType.caption, color = c.ink2)
                }
            }

            if (tracks.isNotEmpty()) {
                SectionTitle("为这张照片配的歌")
                FlymeCard(Modifier.fillMaxWidth()) {
                    tracks.forEachIndexed { i, track ->
                        key("${track.key}:$i") {
                        TrackRow(
                            track = track,
                            coverUrl = vm.coverOf(track),
                            isFavorite = vm.store.isFavorite(track),
                            isCurrent = selected?.key == track.key,
                            onClick = {
                                selected = track
                                mood?.let { renderShare(bmp, t, it, track) }
                            },
                            onToggleFavorite = { vm.store.toggleFavorite(track) },
                        )
                        if (i < tracks.lastIndex) {
                            Box(
                                Modifier.fillMaxWidth().height(0.5.dp)
                                    .padding(horizontal = 16.dp)
                                    .background(c.hairline),
                            )
                        }
                        }
                    }
                }
                Text(
                    "点一首生成分享图；播放按钮会把这批配歌加入队列连播。",
                    style = FlymeType.micro, color = c.ink3,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            val sel = selected
            val img = shareImage
            if (sel != null && img != null) {
                SectionTitle("分享图")
                Image(
                    bitmap = img.asImageBitmap(),
                    contentDescription = "照片配乐分享图：《${sel.name}》",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth()
                        .aspectRatio(4f / 5f)
                        .clip(RoundedCornerShape(FlymeTokens.radiusCard)),
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SecondaryPillButton(
                        "播放这首", Icons.Outlined.PlayArrow,
                        Modifier.weight(1f), enabled = !busy,
                    ) {
                        // 传被选中的 Track 本体定位：找不到就单播它，
                        // 不 coerce 下标播列表第一首
                        val idx = tracks.indexOfFirst { it.key == sel.key }
                        vm.player.playClicked(tracks, sel, idx)
                        vm.toast("正在播放《${sel.name}》")
                    }
                    SecondaryPillButton(
                        "保存图片", Icons.Outlined.Image,
                        Modifier.weight(1f), enabled = !busy,
                    ) {
                        scope.launch {
                            val ok = saveBitmapToGallery(
                                context, img,
                                "flyme-photo-music-${System.currentTimeMillis()}.png",
                            )
                            vm.toast(if (ok) "已保存到相册 Pictures/FlymeMusic"
                            else "保存失败，可改用分享")
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                PrimaryPillButton("分享图片", enabled = !busy) {
                    scope.launch {
                        val ok = shareBitmap(
                            context, img,
                            "photo-music-${System.currentTimeMillis()}.png",
                            "分享照片配乐",
                        )
                        if (!ok) vm.toast("分享没拉起来，请重试")
                    }
                }

                // 短视频（尽力）
                Spacer(Modifier.height(20.dp))
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Outlined.Movie, null,
                                tint = c.ink, modifier = Modifier.size(22.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "配乐短视频（12 秒）",
                                style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "分享图缓慢推近 + 歌曲中段音频合成 MP4。" +
                                "需要先拿到音频文件：已下载的歌最快；" +
                                "在线歌曲会先下载整首再截段，弱网可能失败，" +
                                "失败时仍可分享上面的图片。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                        if (videoProgress in 0f..1f) {
                            Spacer(Modifier.height(12.dp))
                            LinearProgressIndicator(
                                progress = { videoProgress },
                                modifier = Modifier.fillMaxWidth()
                                    .semantics {
                                        contentDescription =
                                            "视频合成进度 ${(videoProgress * 100).toInt()}%"
                                    },
                                color = c.ink,
                                trackColor = c.hairline,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "合成中 ${(videoProgress * 100).toInt()}%，请保持页面打开",
                                style = FlymeType.micro, color = c.ink3,
                            )
                        }
                        if (videoError.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                videoError, style = FlymeType.caption,
                                color = c.warn,
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        if (videoFile == null) {
                            PrimaryPillButton(
                                "生成短视频",
                                enabled = !busy && videoProgress < 0f,
                            ) {
                                scope.launch {
                                    videoError = ""
                                    videoProgress = 0f
                                    val result = PhotoVideoMuxer.makeVideo(
                                        context, img, sel, vm.gd,
                                    ) { p ->
                                        scope.launch(Dispatchers.Main) {
                                            videoProgress = p
                                        }
                                    }
                                    videoProgress = -1f
                                    when (result) {
                                        is PhotoVideoMuxer.Result.Success -> {
                                            videoFile = result.file
                                            vm.toast("短视频已生成")
                                        }
                                        is PhotoVideoMuxer.Result.Failure ->
                                            videoError = result.reason
                                    }
                                }
                            }
                        } else {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                SecondaryPillButton(
                                    "保存视频", Icons.Outlined.Movie,
                                    Modifier.weight(1f), enabled = !busy,
                                ) {
                                    scope.launch {
                                        val ok = PhotoVideoMuxer
                                            .saveVideoToGallery(context, videoFile!!)
                                        vm.toast(
                                            if (ok) "已保存到相册 Movies/FlymeMusic"
                                            else "保存失败，可改用分享",
                                        )
                                    }
                                }
                                SecondaryPillButton(
                                    "分享视频", Icons.Outlined.Movie,
                                    Modifier.weight(1f), enabled = !busy,
                                ) {
                                    if (!PhotoVideoMuxer.shareVideo(
                                            context, videoFile!!,
                                        )
                                    ) vm.toast("分享没拉起来，请重试")
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(36.dp))
    }
}

@Composable
private fun PrimaryPillButton(
    text: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier.fillMaxWidth().height(52.dp)
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(if (enabled) c.inkBrush() else c.insetBrush())
            .flymeClickable(text, enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, style = FlymeType.body,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) c.onInk else c.ink3,
        )
    }
}

@Composable
private fun SecondaryPillButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        modifier.height(52.dp)
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(c.insetBrush())
            .flymeClickable(text, enabled = enabled) { onClick() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = c.ink, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(7.dp))
        Text(
            text, style = FlymeType.body,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
    }
}

private suspend fun loadBitmap(
    context: android.content.Context,
    url: String,
): Bitmap? {
    if (url.isBlank()) return null
    return try {
        val req = ImageRequest.Builder(context).data(url)
            .allowHardware(false).size(600).build()
        val result = Coil.imageLoader(context).execute(req)
        (result as? SuccessResult)?.drawable?.let {
            (it as? BitmapDrawable)?.bitmap
        }
    } catch (_: Exception) {
        null
    }
}
