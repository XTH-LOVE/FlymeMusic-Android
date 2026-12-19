package com.xthlove.flymemusic.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.Accessibility
import androidx.compose.material.icons.outlined.ChildCare
import androidx.compose.material.icons.outlined.Elderly
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.FONT_SCALE_LABELS
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.colorVisionMode
import com.xthlove.flymemusic.data.fontScaleLevel
import com.xthlove.flymemusic.data.simpleContentAllowed
import com.xthlove.flymemusic.data.simpleContentFilter
import com.xthlove.flymemusic.data.simpleMode

/**
 * 无障碍（色觉模式 / 大字体 / 读屏说明）与儿童·老人简化模式。
 *
 * - 色觉/字体在主题层生效（Theme.withColorVision + Density 倍率），
 *   本页只写设置并给预览；开启色觉模式时 AppRoot 停用封面取色，
 *   避免封面色把强调色又染回红绿。
 * - 简化模式是单设备状态（不云同步）：开启后 Tabs 根页换成
 *   [SimpleHomePage] 大字大按钮少入口，底部标签栏隐藏；
 *   退出需长按 + 二次确认，防儿童/老人误触退出。
 * - 内容过滤只是歌名/歌手关键词粗筛（平台无分级数据给本 App），
 *   页内如实说明，不能替代家长陪同。
 */
data object AccessHub : Screen

private val COLOR_VISION_OPTIONS = listOf(
    "off" to "关闭",
    "redgreen" to "红绿友好",
    "blueyellow" to "蓝黄友好",
)

@Composable
fun AccessHubPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val colorVision = remember(settingsVer) { vm.store.colorVisionMode }
    val fontLevel = remember(settingsVer) { vm.store.fontScaleLevel }
    val simple = remember(settingsVer) { vm.store.simpleMode }
    val filterOn = remember(settingsVer) { vm.store.simpleContentFilter }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "无障碍与简化模式")
            Text(
                "色觉友好配色、大字体、读屏标签，以及给儿童和老人的简化界面。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
        }

        item { SectionTitle("色觉模式") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    SceneChips(
                        COLOR_VISION_OPTIONS.map { it.second },
                        COLOR_VISION_OPTIONS.indexOfFirst { it.first == colorVision }
                            .coerceAtLeast(0),
                    ) { vm.store.colorVisionMode = COLOR_VISION_OPTIONS[it].first }
                    Spacer(Modifier.height(14.dp))
                    // 预览：强调/警示/辅色当前实际颜色 + 文字标签（不只靠颜色）
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        ColorSwatch(c.emerald, "强调")
                        ColorSwatch(c.warn, "警示")
                        ColorSwatch(c.accent2, "辅色")
                    }
                    Spacer(Modifier.height(10.dp))
                    SceneNote(
                        when (colorVision) {
                            "redgreen" -> "红绿友好：强调改蓝色、警示改琥珀色，" +
                                "好坏状态不再只靠红绿区分；封面取色已自动停用。"
                            "blueyellow" -> "蓝黄友好：强调改品红色、辅色改深青色，" +
                                "靠色相和明度双重拉开；封面取色已自动停用。"
                            else -> "开启后全站强调色与警示色换成对应色觉友好的配色，" +
                                "状态同时有图标和文字，不只靠颜色。"
                        },
                    )
                }
            }
        }

        item { SectionTitle("大字体") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    SceneChips(FONT_SCALE_LABELS, fontLevel) {
                        vm.store.fontScaleLevel = it
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "预览：这是一行示例文字",
                        style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        modifier = Modifier.a11yLabel(
                            "字体预览，当前档位${FONT_SCALE_LABELS[fontLevel]}",
                        ),
                    )
                    Spacer(Modifier.height(8.dp))
                    SceneNote(
                        "在系统字体大小之上再放大，最高约 1.75 倍封顶防布局崩坏；" +
                            "超大档下个别长标题会省略号截断，歌名在播放页仍完整显示。",
                    )
                }
            }
        }

        item { SectionTitle("读屏（TalkBack）") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "主要页面（发现、曲库、统计、我的、播放页与各功能页）的按钮、" +
                            "开关、滑杆都带读屏标签与状态播报；底部标签栏可按「标签页」" +
                            "角色切换，区块标题可按标题跳转。封面图为装饰图，读屏会跳过，" +
                            "歌名歌手由文字行朗读。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(8.dp))
                    SceneNote(
                        "如发现某处读屏念不出或念错，把页面名发给开发者即可针对性补标签。",
                    )
                }
            }
        }

        item { SectionTitle("儿童 / 老人简化模式") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "大字、大按钮、少入口：只保留播放控制、收藏、歌单与最近听过。" +
                            "退出需要长按退出按钮再二次确认，防误触。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SimpleEnterButton(
                            Icons.Outlined.ChildCare, "儿童模式",
                            Modifier.weight(1f),
                        ) {
                            vm.store.simpleContentFilter = true
                            vm.store.simpleMode = "child"
                            vm.setTab(0)
                        }
                        SimpleEnterButton(
                            Icons.Outlined.Elderly, "老人模式",
                            Modifier.weight(1f),
                        ) {
                            vm.store.simpleContentFilter = false
                            vm.store.simpleMode = "elder"
                            vm.setTab(0)
                        }
                    }
                    if (simple != "off") {
                        Spacer(Modifier.height(10.dp))
                        SceneNote(
                            "当前已开启${if (simple == "child") "儿童" else "老人"}模式，" +
                                "回主页即是简化界面。",
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "内容过滤", style = FlymeType.body,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                "儿童模式默认开，老人模式默认关，可在此改",
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                        Switch(
                            checked = filterOn,
                            onCheckedChange = { vm.store.simpleContentFilter = it },
                            modifier = Modifier.a11ySwitch("简化模式内容过滤", filterOn),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    SceneNote(
                        "过滤口径如实说明：平台没有给本 App 歌曲分级数据，" +
                            "这里只是按歌名/歌手关键词（如夜店、喊麦、explicit）粗筛隐藏，" +
                            "不能保证挡住所有不适合儿童的内容，儿童使用仍建议家长陪同；" +
                            "被过滤的歌在正常模式下不受影响。",
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Accessibility, null, tint = c.ink3,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                SceneNote("色觉与字体设置随账号云同步；简化模式只在本机生效。")
            }
        }
    }
}

@Composable
private fun ColorSwatch(color: Color, label: String) {
    val c = LocalFlyme.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.a11yLabel("${label}色预览"),
    ) {
        Box(
            Modifier.size(36.dp).clip(CircleShape).background(color)
                .border(0.5.dp, c.hairline, CircleShape),
        )
        Spacer(Modifier.height(4.dp))
        Text(label, style = FlymeType.micro, color = c.ink2)
    }
}

@Composable
private fun SimpleEnterButton(
    icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        modifier.heightIn(min = 64.dp)
            .clip(RoundedCornerShape(FlymeTokens.radiusInner))
            .background(c.inset)
            .flymeClickable("开启$label", onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = c.ink, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                label, style = FlymeType.title,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
        }
    }
}

// ---------------- 简化模式主页 ----------------

/**
 * 简化主页：Tabs 根页在 simpleMode != off 时由 AppRoot 直接渲染本页
 * （不走导航栈，重启 App 仍停在简化界面）。入口只有四块：
 * 正在播放大控制 / 我的收藏 / 我的歌单（页内展开）/ 最近听过。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SimpleHomePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val mode = remember(settingsVer) { vm.store.simpleMode }
    val filterOn = remember(settingsVer) { vm.store.simpleContentFilter }
    val elder = mode == "elder"
    val playerState by vm.player.state.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()
    val userPlaylists by vm.store.userPlaylists.collectAsState()

    var expandedPlaylist by remember { mutableStateOf<String?>(null) }
    var confirmExit by remember { mutableStateOf(false) }
    var exitHint by remember { mutableStateOf(false) }

    fun visible(tracks: List<Track>): List<Track> =
        tracks.filter { simpleContentAllowed(it, filterOn) }

    val favVisible = visible(favorites)
    val recentVisible = visible(recents).take(20)
    val current = playerState.current

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text(
                if (elder) "听歌" else "听音乐",
                style = FlymeType.display,
                fontWeight = FontWeight.Bold, color = c.ink,
                modifier = Modifier.a11yHeading(),
            )
            Text(
                if (elder) "点下面的大按钮就能听歌" else "点一首歌，马上播放",
                style = FlymeType.title, color = c.ink2,
            )
        }

        // 正在播放 + 大控制
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (current != null) {
                        CoverImage(vm.coverOf(current), current.name, 120, 20)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            current.name,
                            style = FlymeType.stat,
                            fontWeight = FontWeight.Bold, color = c.ink,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.a11yLabel(
                                "正在播放《${current.name}》，${current.artistText}",
                            ),
                        )
                        Text(
                            current.artistText,
                            style = FlymeType.title, color = c.ink2,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(
                            "还没开始听歌",
                            style = FlymeType.titleLarge,
                            fontWeight = FontWeight.Bold, color = c.ink,
                        )
                        Text(
                            "从下面选一首吧",
                            style = FlymeType.title, color = c.ink2,
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BigControlButton(
                            Icons.Filled.SkipPrevious, "上一首", 72,
                        ) { vm.player.previous() }
                        BigControlButton(
                            if (playerState.isPlaying) Icons.Filled.Pause
                            else Icons.Filled.PlayArrow,
                            if (playerState.isPlaying) "暂停" else "播放",
                            96, primary = true,
                        ) { vm.player.togglePlay() }
                        BigControlButton(
                            Icons.Filled.SkipNext, "下一首", 72,
                        ) { vm.player.next() }
                    }
                    if (current != null) {
                        Spacer(Modifier.height(14.dp))
                        val fav = vm.store.isFavorite(current)
                        Box(
                            Modifier.heightIn(min = 60.dp)
                                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(c.inset)
                                .flymeClickable(
                                    if (fav) "取消喜欢《${current.name}》"
                                    else "喜欢《${current.name}》",
                                    selected = fav,
                                ) { vm.store.toggleFavorite(current) }
                                .padding(horizontal = 26.dp, vertical = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (fav) Icons.Filled.Favorite
                                    else Icons.Outlined.FavoriteBorder,
                                    null,
                                    tint = if (fav) c.warn else c.ink,
                                    modifier = Modifier.size(28.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (fav) "已喜欢" else "喜欢这首歌",
                                    style = FlymeType.sheetTitle,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                            }
                        }
                    }
                }
            }
        }

        item { SimpleSectionTitle("我喜欢的歌") }
        if (favVisible.isEmpty()) {
            item { SimpleEmpty(if (filterOn && favorites.isNotEmpty()) {
                "喜欢的歌被内容过滤隐藏了"
            } else "还没有喜欢的歌，听歌时点「喜欢这首歌」") }
        } else {
            items(favVisible, key = { "fav:${it.key}" }) { t ->
                SimpleTrackRow(vm, t, current?.key == t.key) {
                    vm.player.playClicked(favVisible, t)
                }
            }
        }

        item { SimpleSectionTitle("我的歌单") }
        if (userPlaylists.isEmpty()) {
            item { SimpleEmpty("还没有歌单") }
        } else {
            items(userPlaylists, key = { "pl:${it.id}" }) { p ->
                val tracks = visible(p.tracks)
                val expanded = expandedPlaylist == p.id
                Column {
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 76.dp)
                            .clip(RoundedCornerShape(FlymeTokens.radiusCard))
                            .background(c.surface)
                            .flymeClickable(
                                "歌单《${p.name}》，${tracks.size} 首" +
                                    if (expanded) "，点按收起" else "，点按展开",
                                selected = expanded,
                            ) {
                                expandedPlaylist = if (expanded) null else p.id
                            }
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CoverImage(
                                tracks.firstOrNull()?.let { vm.coverOf(it) } ?: "",
                                p.name, 56, 14,
                            )
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    p.name, style = FlymeType.titleLarge,
                                    fontWeight = FontWeight.Bold, color = c.ink,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${tracks.size} 首歌",
                                    style = FlymeType.cardTitle, color = c.ink2,
                                )
                            }
                            Text(
                                if (expanded) "收起" else "打开",
                                style = FlymeType.title, fontWeight = FontWeight.SemiBold,
                                color = c.emerald,
                            )
                        }
                    }
                    if (expanded) {
                        Spacer(Modifier.height(10.dp))
                        if (tracks.isEmpty()) {
                            SimpleEmpty("这个歌单里没有可听的歌")
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                tracks.forEach { t ->
                                    SimpleTrackRow(vm, t, current?.key == t.key) {
                                        vm.player.playClicked(tracks, t)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item { SimpleSectionTitle("最近听过") }
        if (recentVisible.isEmpty()) {
            item { SimpleEmpty("还没有听过歌") }
        } else {
            items(recentVisible, key = { "recent:${it.key}" }) { t ->
                SimpleTrackRow(vm, t, current?.key == t.key) {
                    vm.player.playClicked(recentVisible, t)
                }
            }
        }

        // 退出：长按才弹确认，普通点按只给提示（防误触）
        item {
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier.fillMaxWidth().heightIn(min = 72.dp)
                    .clip(RoundedCornerShape(FlymeTokens.radiusCard))
                    .border(1.dp, c.hairline, RoundedCornerShape(FlymeTokens.radiusCard))
                    .semantics {
                        contentDescription = "退出简化模式，需要长按"
                        role = Role.Button
                    }
                    .combinedClickable(
                        onClick = { exitHint = true },
                        onLongClick = { confirmExit = true },
                    )
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "长按这里退出简化模式",
                    style = FlymeType.sheetTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink2,
                )
            }
            if (exitHint) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "要退出的话，请按住上面的按钮不要松手。",
                    style = FlymeType.cardTitle, color = c.warn,
                    modifier = Modifier.a11yLiveRegion("请长按退出按钮"),
                )
            }
            if (filterOn) {
                Spacer(Modifier.height(8.dp))
                SceneNote("内容过滤已开启：部分歌曲按关键词被隐藏（粗筛，不能替代家长陪同）。")
            }
        }
    }

    if (confirmExit) {
        AlertDialog(
            onDismissRequest = { confirmExit = false },
            title = {
                Text(
                    "退出简化模式？", style = FlymeType.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    "退出后恢复正常界面，功能入口会变多。",
                    style = FlymeType.title,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmExit = false
                    vm.store.simpleMode = "off"
                    vm.toast("已退出简化模式")
                }) {
                    Text("确认退出", style = FlymeType.sheetTitle, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmExit = false }) {
                    Text("不退出", style = FlymeType.sheetTitle)
                }
            },
        )
    }
}

@Composable
private fun BigControlButton(
    icon: ImageVector, label: String, sizeDp: Int,
    primary: Boolean = false, onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier.size(sizeDp.dp).clip(CircleShape)
            .background(if (primary) c.ink else c.inset)
            .flymeClickable(label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, null,
            tint = if (primary) c.onInk else c.ink,
            modifier = Modifier.size((sizeDp * 0.45f).dp),
        )
    }
}

@Composable
private fun SimpleSectionTitle(title: String) {
    val c = LocalFlyme.current
    Text(
        title, style = FlymeType.stat,
        fontWeight = FontWeight.Bold, color = c.ink,
        modifier = Modifier.a11yHeading(),
    )
}

@Composable
private fun SimpleEmpty(text: String) {
    val c = LocalFlyme.current
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(FlymeTokens.radiusCard))
            .background(c.surface)
            .padding(horizontal = 20.dp, vertical = 22.dp),
    ) {
        Text(text, style = FlymeType.sheetTitle, color = c.ink2)
    }
}

@Composable
private fun SimpleTrackRow(
    vm: AppViewModel, track: Track, playing: Boolean, onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier.fillMaxWidth().heightIn(min = 84.dp)
            .clip(RoundedCornerShape(FlymeTokens.radiusCard))
            .background(c.surface)
            .flymeClickable(
                "播放《${track.name}》，${track.artistText}" +
                    if (playing) "，正在播放" else "",
                selected = playing,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CoverImage(vm.coverOf(track), track.name, 60, 14)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    track.name, style = FlymeType.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (playing) c.emerald else c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    track.artistText, style = FlymeType.cardTitle,
                    color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                Icons.Filled.PlayArrow, null,
                tint = if (playing) c.emerald else c.ink3,
                modifier = Modifier.size(34.dp),
            )
        }
    }
}
