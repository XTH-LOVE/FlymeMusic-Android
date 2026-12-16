package com.xthlove.flymemusic.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.launch

/**
 * 22 封面拼图墙：收藏/最近播放的真实封面拼成壁纸尺寸图片，
 * 网格/马赛克两种排版，生成预览后保存到相册或系统分享
 * （复用 ShareCards 的 saveBitmapToGallery/shareBitmap）。
 * 封面加载失败的张数如实提示并用占位图，不拿别的图冒充。
 */
@Composable
fun CoverWallPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()

    var sourceIdx by remember { mutableIntStateOf(0) } // 0收藏 1最近
    val pool = if (sourceIdx == 0) favorites else recents
    // 顺序与选择：切来源时重置为全选原序；打乱只动顺序
    var orderKeys by remember(sourceIdx, pool.size) {
        mutableStateOf(pool.map { it.key })
    }
    var selectedKeys by remember(sourceIdx, pool.size) {
        mutableStateOf(pool.map { it.key }.toSet())
    }
    val byKey = remember(pool) { pool.associateBy { it.key } }
    val orderedPool = orderKeys.mapNotNull { byKey[it] }
        .ifEmpty { pool }
    val selected = orderedPool.filter { it.key in selectedKeys }

    var layoutIdx by remember { mutableIntStateOf(0) } // 0网格 1马赛克
    var sizeIdx by remember { mutableIntStateOf(0) }
    val sizes = listOf(
        Triple("手机壁纸", 1080, 2400),
        Triple("高清壁纸", 1440, 3200),
        Triple("方形图", 1080, 1080),
    )
    var cols by remember { mutableIntStateOf(4) }
    var gapIdx by remember { mutableIntStateOf(1) } // 0无 1细 2宽
    var darkBg by remember { mutableStateOf(true) }
    var withTitle by remember { mutableStateOf(true) }

    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var previewKey by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }

    val specKey = listOf(
        sourceIdx, selected.map { it.key }.joinToString(","),
        layoutIdx, sizeIdx, cols, gapIdx, darkBg, withTitle,
    ).joinToString("|")
    val previewFresh = preview != null && previewKey == specKey

    fun generate() {
        if (busy || selected.isEmpty()) return
        busy = true
        note = null
        val (_, w, h) = sizes[sizeIdx]
        val gapPx = listOf(0, 6, 14)[gapIdx] * w / 1080
        val spec = CoverWallSpec(
            width = w, height = h, cols = cols,
            layout = if (layoutIdx == 0) CoverWallLayout.GRID
            else CoverWallLayout.MOSAIC,
            gapPx = gapPx, darkBg = darkBg,
            title = if (withTitle) {
                if (sourceIdx == 0) "我的收藏" else "最近在听"
            } else "",
        )
        // 主线程先把已缓存封面填进 Track，渲染器在 IO 线程不再碰 UI 缓存
        val tracks = selected.take(60).map { t ->
            if (t.coverUrl.isNotBlank()) t
            else vm.coverOf(t).takeIf { it.isNotBlank() }
                ?.let { t.copy(coverUrl = it) } ?: t
        }
        scope.launch {
            try {
                val result = renderCoverWall(context, vm, tracks, spec)
                preview = result.bitmap
                previewKey = specKey
                note = buildString {
                    append("已拼 ${result.placedCount} 张 · ${w}×${h}")
                    if (selected.size > 60) {
                        append("（选中 ${selected.size} 首，只取前 60 张）")
                    }
                    if (result.placedCount < tracks.size) {
                        append("（马赛克格子满了，${tracks.size - result.placedCount} 张没放下，减小列数或换网格试试）")
                    }
                    if (result.placeholderCount > 0) {
                        append("；${result.placeholderCount} 张封面没加载到，用了占位图")
                    }
                }
            } catch (e: Exception) {
                note = "生成失败：${e.message ?: "未知错误"}"
            } finally {
                busy = false
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "封面拼图墙")
            Text(
                "把收藏的封面拼成一张壁纸，保存或分享出去。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            SegmentedControl(listOf("我的收藏", "最近播放"), sourceIdx) {
                sourceIdx = it
            }
            Spacer(Modifier.height(14.dp))

            if (pool.isEmpty()) {
                EmptyState(
                    if (sourceIdx == 0) "还没有收藏" else "还没有最近播放",
                    if (sourceIdx == 0) "先收藏几首歌，它们的封面就能拼成壁纸。"
                    else "先听几首歌，最近播放的封面就能拼成壁纸。",
                    icon = Icons.Outlined.GridView,
                )
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "已选 ${selected.size} / ${pool.size} 首",
                        fontSize = 15.sp, lineHeight = 19.sp,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                    TextAction("全选") { selectedKeys = pool.map { it.key }.toSet() }
                    Spacer(Modifier.size(14.dp))
                    TextAction("清空") { selectedKeys = emptySet() }
                    Spacer(Modifier.size(14.dp))
                    TextAction("打乱顺序") {
                        orderKeys = orderedPool.map { it.key }.shuffled()
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "点封面增减选择；拼图按这里的顺序排，最多拼 60 张。",
                    fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                )
                Spacer(Modifier.height(12.dp))
            }
        }

        // 可选封面墙（4 列行式，避免嵌套 Lazy 网格）
        if (pool.isNotEmpty()) {
            items(orderedPool.chunked(4), key = { row ->
                "cw:" + row.joinToString(",") { it.key }
            }) { row ->
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    row.forEach { track ->
                        val on = track.key in selectedKeys
                        Box(
                            Modifier.weight(1f).aspectRatio(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .flymeClickable(
                                    "《${track.name}》，${track.artistText}，" +
                                        if (on) "已选，点按取消" else "未选，点按选中",
                                    selected = on,
                                ) {
                                    selectedKeys = if (on) {
                                        selectedKeys - track.key
                                    } else {
                                        selectedKeys + track.key
                                    }
                                },
                        ) {
                            val coverUrl = vm.coverOf(track)
                            if (coverUrl.isNotBlank()) {
                                AsyncImage(
                                    coverUrl, null, Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                            } else {
                                Box(
                                    Modifier.fillMaxSize().background(c.inset),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        track.name.take(1).ifBlank { "♪" },
                                        fontSize = 22.sp, lineHeight = 28.sp,
                                        fontWeight = FontWeight.SemiBold, color = c.ink3,
                                    )
                                }
                            }
                            if (!on) {
                                Box(
                                    Modifier.fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.45f)),
                                )
                            } else {
                                Box(
                                    Modifier.align(Alignment.TopEnd)
                                        .padding(6.dp).size(22.dp)
                                        .clip(CircleShape).background(c.ink),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Outlined.Check, null,
                                        tint = c.onInk,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }

        if (pool.isNotEmpty()) {
            item {
                Spacer(Modifier.height(8.dp))
                FlymeCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "排版", fontSize = 16.sp, lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.height(10.dp))
                        SegmentedControl(listOf("网格", "马赛克"), layoutIdx) {
                            layoutIdx = it
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "尺寸", fontSize = 16.sp, lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.height(10.dp))
                        SegmentedControl(
                            listOf("壁纸", "高清", "方形"), sizeIdx,
                        ) { sizeIdx = it }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "${sizes[sizeIdx].first} ${sizes[sizeIdx].second}×${sizes[sizeIdx].third}",
                            fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                        )
                        Spacer(Modifier.height(14.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "列数 $cols", fontSize = 16.sp, lineHeight = 20.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                                Text(
                                    "列越多每张封面越小",
                                    fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                                )
                            }
                            StepperButton("−", "减少列数") {
                                cols = (cols - 1).coerceAtLeast(3)
                            }
                            Spacer(Modifier.size(10.dp))
                            StepperButton("+", "增加列数") {
                                cols = (cols + 1).coerceAtMost(6)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "间隙与底色", fontSize = 16.sp, lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.height(10.dp))
                        FilterChips(listOf("无间隙", "细间隙", "宽间隙"), gapIdx) {
                            gapIdx = it
                        }
                        Spacer(Modifier.height(10.dp))
                        SegmentedControl(
                            listOf("深色底", "浅色底"), if (darkBg) 0 else 1,
                        ) { darkBg = it == 0 }
                    }
                    SettingSwitch(
                        "标题条",
                        "底部写「${if (sourceIdx == 0) "我的收藏" else "最近在听"}」和张数",
                        withTitle,
                    ) { withTitle = it }
                }
                Spacer(Modifier.height(16.dp))

                if (selected.isEmpty()) {
                    Text(
                        "先选至少一首歌的封面。",
                        fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
                    )
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        InkPillButton(
                            if (busy) "生成中…" else if (previewFresh) "重新生成"
                            else "生成拼图",
                        ) { generate() }
                    }
                }
                if (busy) {
                    Spacer(Modifier.height(14.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) { CircularProgressIndicator(color = c.ink) }
                }
                note?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(it, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                }

                preview?.let { bmp ->
                    Spacer(Modifier.height(16.dp))
                    Box(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(c.inset),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bmp.asImageBitmap(), "封面拼图预览",
                            modifier = Modifier
                                .fillMaxWidth(if (bmp.height > bmp.width) 0.62f else 1f)
                                .aspectRatio(bmp.width.toFloat() / bmp.height),
                            contentScale = ContentScale.Fit,
                        )
                    }
                    if (!previewFresh) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "设置或选择已变，这是上一版预览，重新生成后才能保存/分享新版。",
                            fontSize = 12.sp, lineHeight = 16.sp, color = c.warn,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            Modifier.weight(1f).height(52.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(c.inset)
                                .flymeClickable("保存到相册", enabled = previewFresh && !busy) {
                                    scope.launch {
                                        val ok = saveBitmapToGallery(
                                            context, bmp,
                                            "flyme-cover-wall-${System.currentTimeMillis()}.png",
                                        )
                                        vm.toast(
                                            if (ok) "拼图已保存到相册（Pictures/FlymeMusic）"
                                            else "保存失败，可改用分享",
                                        )
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "保存到相册", fontSize = 15.sp, lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                        }
                        Box(
                            Modifier.weight(1f).height(52.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(c.ink)
                                .flymeClickable("分享拼图", enabled = previewFresh && !busy) {
                                    scope.launch {
                                        val ok = shareBitmap(
                                            context, bmp,
                                            "flyme-cover-wall-${System.currentTimeMillis()}.png",
                                            "分享封面拼图",
                                        )
                                        if (!ok) vm.toast("分享失败，请重试")
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "分享", fontSize = 15.sp, lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold, color = c.onInk,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TextAction(text: String, onClick: () -> Unit) {
    val c = LocalFlyme.current
    Box(
        Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
            .flymeClickable(text, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text, fontSize = 13.sp, lineHeight = 17.sp,
            fontWeight = FontWeight.SemiBold, color = c.ink2,
        )
    }
}

@Composable
private fun StepperButton(text: String, desc: String, onClick: () -> Unit) {
    val c = LocalFlyme.current
    Box(
        Modifier.size(44.dp).clip(CircleShape).background(c.inset)
            .flymeClickable(desc, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, fontSize = 20.sp, lineHeight = 24.sp,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
    }
}
