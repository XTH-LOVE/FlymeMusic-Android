package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.ModeComment
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.xthlove.flymemusic.data.CommunityAlerts
import com.xthlove.flymemusic.data.CommunityApi
import com.xthlove.flymemusic.data.CommunityComment
import com.xthlove.flymemusic.data.CommunityConfig
import com.xthlove.flymemusic.data.CommunityError
import com.xthlove.flymemusic.data.CommunityPlaylist
import com.xthlove.flymemusic.data.CommunitySession
import com.xthlove.flymemusic.data.CommunitySessionStore
import com.xthlove.flymemusic.data.CommunitySort
import com.xthlove.flymemusic.data.UserPlaylist
import kotlinx.coroutines.launch

/**
 * 0.4.0 方案 B：歌单社区（广场 + 详情）。
 * 入口：发现页「歌单社区」卡（[CommunityHomeEntry]，带关注新歌单红点）
 * 与全局功能搜索（FeatureSearch 注册 community-square）。
 * 未登录可浏览；发布/点赞/评论/关注提示登录。未建表时空状态人话
 * 说明需执行 supabase/040_community.sql，不展示任何假数据。
 */
data object CommunitySquare : Screen
data class CommunityDetail(val playlistId: String) : Screen

private fun communityErrorText(e: Exception): String = when (e) {
    is CommunityError -> e.message ?: "社区服务暂时不可用，稍后再试。"
    else -> friendlyErrorMessage(e.message)
}

/** 收藏到本地：整份曲目复制进自建歌单（本地可播、可改名），重复收藏不复制第二份。 */
private fun collectToLocal(vm: AppViewModel, p: CommunityPlaylist): String {
    val keys = p.tracks.map { it.key }
    val existing = vm.store.userPlaylists.value.firstOrNull {
        it.name == p.title && it.tracks.map { t -> t.key } == keys
    }
    if (existing != null) return "《${p.title}》已经在你的歌单里了"
    var name = p.title
    if (vm.store.userPlaylists.value.any { it.name == name }) {
        name = "${p.title}（广场收藏）"
        var n = 2
        while (vm.store.userPlaylists.value.any { it.name == name }) {
            name = "${p.title}（广场收藏 $n）"; n++
        }
    }
    vm.store.createPlaylistWithTracks(name, p.tracks)
    return "已收藏到本地歌单《$name》"
}

@Composable
private fun CommunityPill(
    text: String,
    icon: ImageVector? = null,
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    Box(
        Modifier.height(48.dp)
            .flymeClickable(text, selected = if (active) true else null,
                enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.height(38.dp)
                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                .background(if (active) c.selectedBrush(tint) else c.insetBrush())
                .border(
                    0.5.dp, c.highlightBorderBrush(),
                    RoundedCornerShape(FlymeTokens.radiusChip),
                )
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    icon, null, modifier = Modifier.size(16.dp),
                    tint = if (active) c.onInk else c.ink2,
                )
                Spacer(Modifier.width(5.dp))
            }
            Text(
                text, style = FlymeType.caption, fontWeight = FontWeight.SemiBold,
                color = if (active) c.onInk else c.ink2, maxLines = 1,
            )
        }
    }
}

@Composable
private fun CommunityNote(text: String) {
    val c = LocalFlyme.current
    Text(text, style = FlymeType.micro, color = c.ink3)
}

/** 未建表空状态：说清要做什么，不拿假歌单填充。 */
@Composable
private fun CommunityNotSetup(onRetry: () -> Unit) {
    EmptyState(
        title = "歌单社区还没开通",
        hint = "社区数据表还没建好。管理员在 Supabase 的 SQL Editor 里执行仓库中的 " +
            "supabase/040_community.sql 后，这里就会出现大家发布的歌单。" +
            "在那之前不会展示任何演示数据。",
        icon = Icons.Outlined.CloudOff,
        action = "我已建表，重新加载",
        onAction = onRetry,
    )
}

/** 发现页入口卡：进入广场；关注作者有新歌单时亮红点计数。 */
@Composable
fun CommunityHomeEntry(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val unread by CommunityAlerts.unread.collectAsState()
    LaunchedEffect(vm.account) { CommunitySessionStore.bind(vm.account) }
    LaunchedEffect(Unit) {
        CommunityAlerts.unreadCount(context)
        // 打开发现页时拉取比对一次（内部 30 分钟节流、未登录/未建表静默）
        CommunityAlerts.checkFollowedNew(context, vm.store)
    }
    Spacer(Modifier.height(16.dp))
    FlymeCard(Modifier.fillMaxWidth(), onClick = { vm.navigate(CommunitySquare) }) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(52.dp)
                    .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                    .background(c.insetBrush()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Groups, null, tint = c.ink)
                if (unread > 0) {
                    Box(
                        Modifier.align(Alignment.TopEnd)
                            .size(20.dp).clip(CircleShape)
                            .background(Color(0xFFE5484D)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (unread > 99) "99+" else unread.toString(),
                            style = FlymeType.micro, color = Color.White,
                            fontWeight = FontWeight.Bold, maxLines = 1,
                        )
                    }
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "歌单社区", style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                Text(
                    if (unread > 0) "关注的作者发布了 $unread 张新歌单，点开看看"
                    else "逛听友发布的歌单 · 发布你的自建歌单",
                    style = FlymeType.caption, color = c.ink2,
                )
            }
            FlymeChevron()
        }
    }
}

// ------------------------------------------------------------------ 广场

@Composable
fun CommunitySquarePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var segment by remember { mutableIntStateOf(0) } // 0热门 1最新 2分类
    var category by remember { mutableStateOf(CommunityConfig.CATEGORIES.first()) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var notSetup by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var playlists by remember { mutableStateOf<List<CommunityPlaylist>>(emptyList()) }
    var session by remember { mutableStateOf<CommunitySession?>(null) }
    var likedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var followingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showPublish by remember { mutableStateOf(false) }
    var bannerUnread by remember {
        mutableIntStateOf(CommunityAlerts.unreadCount(context))
    }

    LaunchedEffect(vm.account) { CommunitySessionStore.bind(vm.account) }
    LaunchedEffect(Unit) {
        // 进广场即视为看过提醒：先记下红点数展示横幅，再清红点；
        // 同时拉取比对一次，本轮新发现的并入横幅。
        val news = CommunityAlerts.checkFollowedNew(context, vm.store)
        if (news.isNotEmpty()) bannerUnread += news.size
        CommunityAlerts.markSeen(context)
    }

    LaunchedEffect(segment, category, reloadKey) {
        loading = true; error = null; notSetup = false
        try {
            session = CommunityApi.session(context, vm.store)
            val sort = if (segment == 1) CommunitySort.LATEST else CommunitySort.HOT
            playlists = CommunityApi.listPlaylists(
                context, vm.store, sort,
                category = if (segment == 2) category else null,
            )
            if (session != null) {
                // 点赞/关注状态拉取失败不能假装「都没点/没关注」
                // （会误导重复操作）：保留旧状态并明确提示
                try {
                    likedIds = CommunityApi.myLikedIds(context, vm.store)
                    followingIds = CommunityApi.myFollows(context, vm.store)
                        .map { it.followeeId }.toSet()
                } catch (e: Exception) {
                    vm.toast(
                        "点赞/关注状态没拉下来（${communityErrorText(e)}），" +
                            "显示的可能不是最新，点刷新重试",
                    )
                }
            } else {
                likedIds = emptySet(); followingIds = emptySet()
            }
        } catch (e: CommunityError.NotSetup) {
            notSetup = true; playlists = emptyList()
        } catch (e: Exception) {
            error = communityErrorText(e); playlists = emptyList()
        } finally {
            loading = false
        }
    }

    fun requireLogin(action: String): Boolean {
        if (session != null) return true
        vm.toastWithAction("请先登录账号，再$action。未登录可以先逛广场。", "去登录") {
            vm.navigate(Screen.Account)
        }
        return false
    }

    fun toggleLike(p: CommunityPlaylist) {
        if (!requireLogin("点赞")) return
        val nowLiked = p.id !in likedIds
        // 乐观更新，失败回滚
        likedIds = if (nowLiked) likedIds + p.id else likedIds - p.id
        playlists = playlists.map {
            if (it.id == p.id) it.copy(
                likeCount = (it.likeCount + if (nowLiked) 1 else -1).coerceAtLeast(0),
            ) else it
        }
        scope.launch {
            try {
                CommunityApi.setLiked(context, vm.store, p.id, nowLiked)
            } catch (e: Exception) {
                likedIds = if (nowLiked) likedIds - p.id else likedIds + p.id
                playlists = playlists.map {
                    if (it.id == p.id) it.copy(
                        likeCount = (it.likeCount + if (nowLiked) -1 else 1)
                            .coerceAtLeast(0),
                    ) else it
                }
                vm.toast(communityErrorText(e))
            }
        }
    }

    fun toggleFollow(p: CommunityPlaylist) {
        if (!requireLogin("关注作者")) return
        if (p.ownerId == session?.userId) {
            vm.toast("这是你自己发布的歌单，不用关注自己。"); return
        }
        val nowFollowing = p.ownerId !in followingIds
        followingIds = if (nowFollowing) followingIds + p.ownerId
            else followingIds - p.ownerId
        scope.launch {
            try {
                CommunityApi.setFollowing(
                    context, vm.store, p.ownerId, p.authorName, nowFollowing,
                )
                vm.toast(
                    if (nowFollowing) "已关注 ${p.authorName}，他发新歌单时会在这里提醒你"
                    else "已取消关注 ${p.authorName}",
                )
            } catch (e: Exception) {
                followingIds = if (nowFollowing) followingIds - p.ownerId
                    else followingIds + p.ownerId
                vm.toast(communityErrorText(e))
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "歌单社区") {
                CommunityPill("发布歌单", Icons.Outlined.Add) {
                    if (requireLogin("发布歌单")) showPublish = true
                }
            }
            Text(
                "听友们发布的歌单都在这里：热门、最新、按分类逛，" +
                    "喜欢的收藏到本地，关注作者后新歌单会有红点提醒。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.Groups, null, tint = c.ink2,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        when {
                            session != null ->
                                "已登录 · ${session!!.displayName}，可以发布、点赞、评论和关注"
                            else -> "未登录可浏览广场；发布、点赞、评论、关注需先登录账号"
                        },
                        style = FlymeType.caption, color = c.ink2,
                        modifier = Modifier.weight(1f),
                    )
                    CommunityPill("刷新", Icons.Outlined.Refresh) { reloadKey++ }
                }
            }
            if (bannerUnread > 0) {
                Spacer(Modifier.height(12.dp))
                FlymeCard(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(9.dp).clip(CircleShape)
                                .background(Color(0xFFE5484D)),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "关注的作者发布了 $bannerUnread 张新歌单，在「最新」里能看到",
                            style = FlymeType.caption, color = c.ink,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            SegmentedControl(listOf("热门", "最新", "分类"), segment) { segment = it }
            if (segment == 2) {
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CommunityConfig.CATEGORIES.forEach { cat ->
                        CommunityPill(cat, active = cat == category) { category = cat }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
        when {
            loading -> item { LoadingCard("正在加载广场歌单…") }
            notSetup -> item { CommunityNotSetup { reloadKey++ } }
            error != null -> item {
                ErrorState("广场没加载出来", error) { reloadKey++ }
            }
            playlists.isEmpty() -> item {
                EmptyState(
                    title = if (segment == 2) "「$category」分类还没有歌单" else "广场还空着",
                    hint = if (session != null) {
                        "把你的自建歌单发布到广场，做第一个分享的人。"
                    } else {
                        "还没有人发布歌单。登录后可以把你的自建歌单发布到这里。"
                    },
                    icon = Icons.Outlined.QueueMusic,
                    action = if (session != null) "发布我的歌单" else null,
                    onAction = if (session != null) ({ showPublish = true }) else null,
                )
            }
            else -> items(playlists, key = { it.id }) { p ->
                CommunityPlaylistCard(
                    p = p,
                    liked = p.id in likedIds,
                    following = p.ownerId in followingIds,
                    mine = p.ownerId == session?.userId,
                    onOpen = { vm.navigate(CommunityDetail(p.id)) },
                    onLike = { toggleLike(p) },
                    onCollect = { vm.toast(collectToLocal(vm, p)) },
                    onFollow = { toggleFollow(p) },
                )
            }
        }
        item {
            Spacer(Modifier.height(10.dp))
            CommunityNote(
                "提醒方式：打开发现页或本页时拉取比对关注作者的新歌单，" +
                    "有新的就亮红点并（已授予通知权限时）发本地通知；" +
                    "应用完全关闭时不会在后台检查。收藏到本地的是曲目副本，" +
                    "之后作者更新广场版本不会改动你本地的歌单。",
            )
        }
    }

    if (showPublish) {
        CommunityPublishDialog(
            vm = vm,
            onDismiss = { showPublish = false },
            onPublished = { saved, skipped ->
                showPublish = false
                vm.toast(
                    if (skipped > 0) {
                        "已发布《${saved.title}》到广场（$skipped 首本地歌曲未分享）"
                    } else "已发布《${saved.title}》到广场",
                )
                segment = 1; reloadKey++
            },
        )
    }
}

@Composable
private fun CommunityPlaylistCard(
    p: CommunityPlaylist,
    liked: Boolean,
    following: Boolean,
    mine: Boolean,
    onOpen: () -> Unit,
    onLike: () -> Unit,
    onCollect: () -> Unit,
    onFollow: () -> Unit,
) {
    val c = LocalFlyme.current
    FlymeCard(
        Modifier.fillMaxWidth().padding(bottom = 12.dp),
        onClick = onOpen,
        clickLabel = "打开歌单《${p.title}》，${p.authorName} 发布，${p.trackCount} 首",
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CoverImage(
                    p.coverUrl.ifBlank { p.tracks.firstOrNull()?.coverUrl ?: "" },
                    p.title, 64, FlymeTokens.radiusCover.value.toInt(),
                )
                Spacer(Modifier.width(13.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        p.title, style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "${p.authorName} · ${p.category} · ${p.trackCount} 首" +
                            CommunityApi.relativeTime(p.createdAt)
                                .takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                        style = FlymeType.caption, color = c.ink2,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (p.description.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            p.description, style = FlymeType.caption, color = c.ink2,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                FlymeChevron()
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CommunityPill(
                    if (p.likeCount > 0) "点赞 ${p.likeCount}" else "点赞",
                    icon = if (liked) Icons.Filled.Favorite
                        else Icons.Outlined.FavoriteBorder,
                    active = liked, onClick = onLike,
                )
                CommunityPill(
                    if (p.commentCount > 0) "评论 ${p.commentCount}" else "评论",
                    icon = Icons.Outlined.ModeComment, onClick = onOpen,
                )
                CommunityPill(
                    "收藏到本地", icon = Icons.Outlined.BookmarkBorder,
                    onClick = onCollect,
                )
                if (!mine) {
                    CommunityPill(
                        if (following) "已关注作者" else "关注作者",
                        icon = if (following) Icons.Outlined.Check
                            else Icons.Outlined.PersonAdd,
                        active = following, onClick = onFollow,
                    )
                } else {
                    CommunityPill("我发布的", icon = Icons.Outlined.Check) { onOpen() }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ 发布

@Composable
private fun CommunityPublishDialog(
    vm: AppViewModel,
    onDismiss: () -> Unit,
    onPublished: (CommunityPlaylist, Int) -> Unit,
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    var selectedId by remember {
        mutableStateOf(userPlaylists.firstOrNull { it.tracks.isNotEmpty() }?.id ?: "")
    }
    val selected: UserPlaylist? = userPlaylists.firstOrNull { it.id == selectedId }
    var title by remember(selectedId) { mutableStateOf(selected?.name ?: "") }
    var description by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(CommunityConfig.CATEGORIES.first()) }
    var busy by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        FlymeCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(20.dp)
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    "发布歌单到广场", style = FlymeType.sheetTitle,
                    fontWeight = FontWeight.Bold, color = c.ink,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "选一张自建歌单分享给所有听友。本地文件歌曲别人播不了，" +
                        "发布时会自动跳过；同一歌单再次发布会更新广场版本，不会重复刷屏。",
                    style = FlymeType.caption, color = c.ink2,
                )
                Spacer(Modifier.height(14.dp))
                if (userPlaylists.isEmpty()) {
                    EmptyState(
                        title = "还没有自建歌单",
                        hint = "先在「我的」或曲库里建一张歌单、加几首歌，再回来发布。",
                        icon = Icons.Outlined.QueueMusic, compact = true,
                    )
                } else {
                    userPlaylists.forEach { p ->
                        val active = p.id == selectedId
                        Row(
                            Modifier.fillMaxWidth()
                                .flymeClickable(
                                    "选择歌单《${p.name}》，${p.tracks.size} 首",
                                    selected = active,
                                ) { selectedId = p.id }
                                .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                                .then(
                                    if (active) Modifier.background(c.insetBrush())
                                    else Modifier.background(c.surface),
                                )
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    p.name, style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${p.tracks.size} 首", style = FlymeType.caption,
                                    color = c.ink2,
                                )
                            }
                            if (active) {
                                Icon(
                                    Icons.Outlined.Check, null, tint = c.ink,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    FlymeTextField(
                        value = title, onValueChange = { title = it },
                        modifier = Modifier.fillMaxWidth(), label = "广场标题",
                    )
                    Spacer(Modifier.height(10.dp))
                    FlymeTextField(
                        value = description, onValueChange = { description = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = "一句话介绍（可选）", singleLine = false,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "分类", style = FlymeType.caption,
                        fontWeight = FontWeight.SemiBold, color = c.ink2,
                    )
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CommunityConfig.CATEGORIES.forEach { cat ->
                            CommunityPill(cat, active = cat == category) {
                                category = cat
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CommunityPill("取消", enabled = !busy) { onDismiss() }
                    Spacer(Modifier.weight(1f))
                    InkPillButton(if (busy) "发布中…" else "发布到广场") {
                        val local = selected
                        when {
                            busy -> Unit
                            local == null -> vm.toast("先选一张要发布的歌单。")
                            local.tracks.isEmpty() ->
                                vm.toast("这张歌单还是空的，先加几首歌再发布。")
                            title.isBlank() -> vm.toast("给歌单起个标题吧。")
                            else -> {
                                busy = true
                                scope.launch {
                                    try {
                                        val (saved, skipped) = CommunityApi.publish(
                                            context, vm.store, local,
                                            title, description, category,
                                        )
                                        onPublished(saved, skipped)
                                    } catch (e: Exception) {
                                        vm.toast(communityErrorText(e))
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ 详情

@Composable
fun CommunityDetailPage(vm: AppViewModel, playlistId: String) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reloadKey by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var notSetup by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var playlist by remember { mutableStateOf<CommunityPlaylist?>(null) }
    var comments by remember { mutableStateOf<List<CommunityComment>>(emptyList()) }
    var commentsError by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf<CommunitySession?>(null) }
    var liked by remember { mutableStateOf(false) }
    var following by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val favorites by vm.store.favorites.collectAsState()
    val favoriteKeys = remember(favorites) { favorites.map { it.key }.toSet() }

    LaunchedEffect(vm.account) { CommunitySessionStore.bind(vm.account) }
    LaunchedEffect(playlistId, reloadKey) {
        loading = true; error = null; notSetup = false
        try {
            session = CommunityApi.session(context, vm.store)
            playlist = CommunityApi.playlist(context, vm.store, playlistId)
            if (playlist == null) {
                error = "这张歌单不存在了，可能已被作者删除。"
            } else {
                // 评论拉取失败与「还没有评论」严格区分，不假空
                commentsError = null
                try {
                    comments = CommunityApi.comments(
                        context, vm.store, playlistId,
                    )
                } catch (e: Exception) {
                    commentsError = communityErrorText(e)
                }
                if (session != null) {
                    try {
                        liked = playlistId in CommunityApi.myLikedIds(
                            context, vm.store,
                        )
                        following = playlist!!.ownerId in CommunityApi
                            .myFollows(context, vm.store)
                            .map { it.followeeId }.toSet()
                    } catch (e: Exception) {
                        vm.toast(
                            "点赞/关注状态没拉下来（${communityErrorText(e)}），" +
                                "点刷新重试",
                        )
                    }
                }
            }
        } catch (e: CommunityError.NotSetup) {
            notSetup = true
        } catch (e: Exception) {
            error = communityErrorText(e)
        } finally {
            loading = false
        }
    }

    fun requireLogin(action: String): Boolean {
        if (session != null) return true
        vm.toastWithAction("请先登录账号，再$action。未登录可以先听歌单。", "去登录") {
            vm.navigate(Screen.Account)
        }
        return false
    }

    val p = playlist
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item { SubPageHeader(vm, "广场歌单") }
        when {
            loading -> item { LoadingCard("正在加载歌单…") }
            notSetup -> item { CommunityNotSetup { reloadKey++ } }
            error != null || p == null -> item {
                ErrorState("歌单没打开", error ?: "这张歌单不存在了。") { reloadKey++ }
            }
            else -> {
                item {
                    FlymeCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(18.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CoverImage(
                                    p.coverUrl.ifBlank {
                                        p.tracks.firstOrNull()?.coverUrl ?: ""
                                    },
                                    p.title, 84,
                                    FlymeTokens.radiusCoverLarge.value.toInt(),
                                )
                                Spacer(Modifier.width(15.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        p.title, style = FlymeType.headline,
                                        fontWeight = FontWeight.Bold, color = c.ink,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        "${p.authorName} · ${p.category} · ${p.trackCount} 首" +
                                            CommunityApi.relativeTime(p.createdAt)
                                                .takeIf { it.isNotBlank() }
                                                ?.let { " · ${it}发布" }.orEmpty(),
                                        style = FlymeType.caption, color = c.ink2,
                                    )
                                    if (p.description.isNotBlank()) {
                                        Spacer(Modifier.height(5.dp))
                                        Text(
                                            p.description, style = FlymeType.caption,
                                            color = c.ink2,
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CommunityPill(
                                    "播放全部", icon = Icons.Outlined.PlayArrow,
                                    active = true,
                                ) {
                                    if (p.tracks.isNotEmpty()) {
                                        vm.player.playQueue(p.tracks, 0)
                                        vm.toast("正在播放《${p.title}》")
                                    }
                                }
                                CommunityPill(
                                    if (p.likeCount > 0) "点赞 ${p.likeCount}" else "点赞",
                                    icon = if (liked) Icons.Filled.Favorite
                                        else Icons.Outlined.FavoriteBorder,
                                    active = liked,
                                ) {
                                    if (!requireLogin("点赞")) return@CommunityPill
                                    val nowLiked = !liked
                                    liked = nowLiked
                                    playlist = p.copy(
                                        likeCount = (p.likeCount +
                                            if (nowLiked) 1 else -1).coerceAtLeast(0),
                                    )
                                    scope.launch {
                                        try {
                                            CommunityApi.setLiked(
                                                context, vm.store, p.id, nowLiked,
                                            )
                                        } catch (e: Exception) {
                                            liked = !nowLiked
                                            playlist = playlist?.copy(
                                                likeCount = (playlist!!.likeCount +
                                                    if (nowLiked) -1 else 1)
                                                    .coerceAtLeast(0),
                                            )
                                            vm.toast(communityErrorText(e))
                                        }
                                    }
                                }
                                CommunityPill(
                                    "收藏到本地",
                                    icon = Icons.Outlined.BookmarkBorder,
                                ) { vm.toast(collectToLocal(vm, p)) }
                                if (p.ownerId != session?.userId) {
                                    CommunityPill(
                                        if (following) "已关注作者" else "关注作者",
                                        icon = if (following) Icons.Outlined.Check
                                            else Icons.Outlined.PersonAdd,
                                        active = following,
                                    ) {
                                        if (!requireLogin("关注作者")) {
                                            return@CommunityPill
                                        }
                                        val nowFollowing = !following
                                        following = nowFollowing
                                        scope.launch {
                                            try {
                                                CommunityApi.setFollowing(
                                                    context, vm.store, p.ownerId,
                                                    p.authorName, nowFollowing,
                                                )
                                                vm.toast(
                                                    if (nowFollowing) {
                                                        "已关注 ${p.authorName}，" +
                                                            "新歌单会有红点提醒"
                                                    } else {
                                                        "已取消关注 ${p.authorName}"
                                                    },
                                                )
                                            } catch (e: Exception) {
                                                following = !nowFollowing
                                                vm.toast(communityErrorText(e))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    SectionTitle("歌曲 · ${p.tracks.size} 首")
                }
                if (p.tracks.isEmpty()) {
                    item {
                        EmptyState(
                            title = "这张歌单里没有可播放的歌曲",
                            hint = "作者发布时曲目可能已失效，收藏到本地也没有可播的歌。",
                            icon = Icons.Outlined.QueueMusic, compact = true,
                        )
                    }
                } else {
                    trackRows(
                        tracks = p.tracks,
                        coverOf = { vm.coverOf(it) },
                        isFavorite = { it.key in favoriteKeys },
                        keyPrefix = "community-${p.id}",
                        onPlay = { i, track ->
                            vm.player.playClicked(p.tracks, track, i)
                        },
                        onToggleFavorite = { vm.store.toggleFavorite(it) },
                    )
                }
                item {
                    SectionTitle(
                        if (comments.isEmpty()) "评论" else "评论 · ${comments.size}",
                    )
                    if (commentsError != null) {
                        ErrorState(
                            "评论没拉下来", commentsError!!,
                        ) { reloadKey++ }
                        Spacer(Modifier.height(12.dp))
                    } else if (comments.isEmpty()) {
                        EmptyState(
                            title = "还没有评论",
                            hint = if (session != null) {
                                "说说你听这张歌单的感受，做第一个留言的人。"
                            } else {
                                "登录后可以发表评论，未登录也能先听歌单。"
                            },
                            icon = Icons.Outlined.ModeComment, compact = true,
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                }
                items(comments, key = { it.id }) { comment ->
                    FlymeCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                        Row(
                            Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Box(
                                Modifier.size(38.dp).clip(CircleShape)
                                    .background(c.insetBrush()),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    comment.authorName.take(1), style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                            }
                            Spacer(Modifier.width(11.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    comment.authorName +
                                        CommunityApi.relativeTime(comment.createdAt)
                                            .takeIf { it.isNotBlank() }
                                            ?.let { " · $it" }.orEmpty(),
                                    style = FlymeType.caption, color = c.ink2,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    comment.body, style = FlymeType.body, color = c.ink,
                                )
                            }
                            val canDelete = session != null &&
                                (comment.authorId == session!!.userId ||
                                    p.ownerId == session!!.userId)
                            if (canDelete) {
                                InsetIconButton(
                                    icon = Icons.Outlined.DeleteOutline,
                                    desc = "删除这条评论",
                                ) {
                                    scope.launch {
                                        try {
                                            CommunityApi.deleteComment(
                                                context, vm.store, comment.id,
                                            )
                                            comments = comments.filter {
                                                it.id != comment.id
                                            }
                                            playlist = playlist?.copy(
                                                commentCount = (playlist!!.commentCount - 1)
                                                    .coerceAtLeast(0),
                                            )
                                            vm.toast("评论已删除")
                                        } catch (e: Exception) {
                                            vm.toast(communityErrorText(e))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FlymeTextField(
                            value = draft, onValueChange = { draft = it },
                            modifier = Modifier.weight(1f),
                            placeholder = if (session != null) {
                                "说说你的感受…"
                            } else {
                                "登录后发表评论"
                            },
                        )
                        Spacer(Modifier.width(10.dp))
                        InkCircleButton(
                            icon = Icons.Outlined.Send,
                            desc = if (sending) "发送中" else "发送评论",
                        ) {
                            if (sending) return@InkCircleButton
                            if (!requireLogin("评论")) return@InkCircleButton
                            if (draft.isBlank()) {
                                vm.toast("先写点什么再发送。")
                                return@InkCircleButton
                            }
                            sending = true
                            scope.launch {
                                try {
                                    val saved = CommunityApi.addComment(
                                        context, vm.store, p.id, draft,
                                    )
                                    comments = comments + saved
                                    playlist = playlist?.copy(
                                        commentCount = playlist!!.commentCount + 1,
                                    )
                                    draft = ""
                                } catch (e: Exception) {
                                    vm.toast(communityErrorText(e))
                                } finally {
                                    sending = false
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    CommunityNote(
                        "评论会公开展示在广场，请友善交流；" +
                            "你可以删除自己的评论，歌单作者可以删除自己歌单下的评论。",
                    )
                }
            }
        }
    }
}
