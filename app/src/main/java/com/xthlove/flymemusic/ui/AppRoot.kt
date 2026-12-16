package com.xthlove.flymemusic.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
fun AppRoot(vm: AppViewModel = viewModel()) {
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val darkMode = remember(settingsVer) { vm.store.darkMode }
    val oledBlack = remember(settingsVer) { vm.store.oledBlack }
    // 全局封面取色开关（与旧「跟随歌曲取色」同一持久化键，见 Store.dynamicAccent）
    val coverTintOn = remember(settingsVer) { vm.store.dynamicAccent }
    // 日升日落：主题选「日升日落」时每分钟重算时段（清晨/午间/黄昏/夜晚），
    // 跨时段自动切浅深与色温；坐标用天气城市，无坐标本地时近似。
    var solarState by remember {
        mutableStateOf(com.xthlove.flymemusic.data.SolarTheme.stateNow(vm.store))
    }
    LaunchedEffect(darkMode, settingsVer) {
        while (true) {
            solarState = com.xthlove.flymemusic.data.SolarTheme.stateNow(vm.store)
            delay(60_000)
        }
    }
    FlymeTheme(darkMode, oledBlack, solarState) {
      GlobalTintProvider(vm, coverTintOn, LocalFlyme.current.dark) {
        val c = LocalFlyme.current
        val screen by vm.screen.collectAsState()
        val tab by vm.tab.collectAsState()
        val toast by vm.toast.collectAsState()
        var showPlayer by remember { mutableStateOf(false) }
        var showQueue by remember { mutableStateOf(false) }
        // 系统动画关闭（倍率 0）时不展示启动封面，直接进主页
        val animatorScale = rememberAnimatorScale()
        var showSplash by remember { mutableStateOf(animatorScale > 0f) }

        // 首次进入同意书门禁：未同意当前条款版本时只展示同意页，
        // 主界面不组合（不加载推荐/不发请求）；同意后持久化不再弹，
        // 条款重大变更升 CONSENT_VERSION 后老用户重新同意。
        var consentAgreed by remember {
            mutableStateOf(vm.store.consentVersion >= CONSENT_VERSION)
        }
        if (!consentAgreed) {
            val activity = androidx.compose.ui.platform.LocalContext.current
                as? android.app.Activity
            Box(Modifier.fillMaxSize()) {
                AirBackground()
                Box(
                    Modifier.fillMaxSize()
                        .windowInsetsPadding(WindowInsets.statusBars),
                ) {
                    ConsentPage(
                        vm, review = false,
                        onAgree = {
                            vm.store.consentVersion = CONSENT_VERSION
                            vm.store.consentAcceptedAt =
                                System.currentTimeMillis().toString()
                            consentAgreed = true
                        },
                        onDisagree = { activity?.finish() },
                    )
                }
                AnimatedVisibility(
                    visible = showSplash,
                    exit = fadeOut(tween(320)) +
                        scaleOut(targetScale = 0.985f, animationSpec = tween(320)),
                ) {
                    SplashCover { showSplash = false }
                }
            }
            return@GlobalTintProvider
        }

        BackHandler(enabled = showPlayer) { showPlayer = false }
        BackHandler(enabled = !showPlayer && screen != Screen.Tabs) { vm.back() }

        // 歌单小组件直达：消费落页请求
        LaunchedEffect(Unit) {
            val tabReq = com.xthlove.flymemusic.widget.WidgetLaunch
                .consumeTab(vm.getApplication())
            if (tabReq in 0..3) vm.setTab(tabReq)
        }
        // 系统功能首次确认弹窗宿主（各功能触发前统一走这里）
        SystemGateHost(vm)
        // 通知权限：同意书之后首次确认，确认才申请系统权限，
        // 拒绝不再骚扰（设置可重置）；已授予直接放行不补弹。
        val notifContext = androidx.compose.ui.platform.LocalContext.current
        val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
        ) { }
        LaunchedEffect(Unit) {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                    notifContext, android.Manifest.permission.POST_NOTIFICATIONS,
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (!granted &&
                    vm.store.systemGateState(SystemGates.NOTIFICATIONS.key).isEmpty()
                ) {
                    if (vm.confirmSystemFirstUse(SystemGates.NOTIFICATIONS)) {
                        notifLauncher.launch(
                            android.Manifest.permission.POST_NOTIFICATIONS,
                        )
                    }
                } else if (granted) {
                    vm.confirmSystemFirstUse(SystemGates.NOTIFICATIONS, true)
                }
            }
        }
        PartyHost(vm) {
        UpdateHost(vm)
        Box(Modifier.fillMaxSize()) {
            AirBackground()
            // edge-to-edge：内容区避开状态栏，列表滚动不再钻到时间/电量下面
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
            when (val s = screen) {
                Screen.Tabs -> when (tab) {
                    0 -> DiscoverPage(vm)
                    1 -> LibraryPage(vm)
                    2 -> StatsPage(vm)
                    else -> MePage(vm)
                }
                is Screen.PlaylistDetail -> PlaylistDetailPage(vm, s.summary)
                is Screen.UserPlaylistDetail -> UserPlaylistDetailPage(vm, s.id)
                is Screen.AlbumDetail -> AlbumDetailPage(vm, s.id)
                is Screen.ArtistDetail -> ArtistDetailPage(vm, s.id, s.name)
                Screen.Charts -> ChartsPage(vm)
                Screen.PlaylistSquare -> PlaylistSquarePage(vm)
                Screen.LocalMusic -> LocalMusicPage(vm)
                Screen.Downloads -> DownloadsPage(vm)
                Screen.History -> HistoryPage(vm)
                Screen.Favorites -> FavoritesPage(vm)
                Screen.Settings -> SettingsPage(vm)
                Screen.Storage -> StoragePage(vm)
                Screen.Ai -> AiPage(vm)
                Screen.Migration -> MigrationPage(vm)
                Screen.About -> AboutPage(vm)
                Screen.Consent -> ConsentPage(
                    vm, review = true, onClose = { vm.back() },
                )
                Screen.Privacy -> PrivacyPage(vm)
                Screen.Terms -> TermsPage(vm)
                Screen.Licenses -> LicensesPage(vm)
                Screen.PermissionsData -> PermissionsDataPage(vm)
                Screen.Faq -> FaqPage(vm)
                Screen.Credits -> CreditsPage(vm)
                ContentDaily -> DailyRecommendPage(vm)
                ContentFm -> PersonalFmPage(vm)
                is ContentComments -> CommentsPage(vm, s.track)
                is ContentMv -> MvPlayerPage(vm, s.mvId, s.title)
                ContentFollows -> FollowedArtistsPage(vm)
                ContentImportExport -> ImportExportPage(vm)
                ContentRecognize -> RecognizePage(vm)
                ContentSourceHealth -> SourceHealthPage(vm)
                SceneHub -> SceneHubPage(vm)
                is SceneTogether -> SceneTogetherPage(vm, s.link)
                SceneGuess -> SceneGuessPage(vm)
                SceneSleep -> SceneSleepPage(vm)
                SceneRun -> SceneRunPage(vm)
                SceneMemory -> SceneMemoryPage(vm)
                is SceneMemoryMonth -> SceneMemoryMonthPage(vm, s.year, s.month)
                SceneArtistAlerts -> SceneArtistAlertsPage(vm)
                CreativeAHub -> CreativeAHubPage(vm)
                CreativeLyricEcg -> LyricEcgPage(vm)
                CreativeDualEar -> DualEarPage(vm)
                CreativeHumPlaylist -> HumPlaylistPage(vm)
                CreativeWeatherRadio -> WeatherRadioPage(vm)
                CreativeLyricJournal -> LyricJournalPage(vm)
                CreativeBHub -> CreativeBHubPage(vm)
                CreativeTimeMachine -> TimeMachinePage(vm)
                CreativeCoverWall -> CoverWallPage(vm)
                CreativePlaybackTweaks -> CreativePlaybackPage(vm)
                CreativeLyricContinue -> LyricContinuePage(vm)
                Batch3BHub -> Batch3BHubPage(vm)
                Batch3BBlindBox -> BlindBoxPage(vm)
                Batch3BFootprint -> FootprintPage(vm)
                Batch3BLyricPoem -> LyricPoemPage(vm)
                Batch3BChorusLoop -> ChorusLoopPage(vm)
                Batch3BTrackVolume -> TrackVolumePage(vm)
                Batch4AHub -> Batch4AHubPage(vm)
                Batch4MoodDiary -> MoodDiaryPage(vm)
                Batch4LyricWallpaper -> LyricWallpaperPage(vm)
                Batch4GuessDuel -> GuessDuelPage(vm)
                is Batch4PlaylistCover -> PlaylistCoverGenPage(vm, s.playlistId)
                Batch4Focus -> FocusModePage(vm)
                BatchBHub -> BatchBHubPage(vm)
                BatchBVinyl -> VinylEffectPage(vm)
                BatchBLyricStudy -> LyricStudyPage(vm)
                BatchBBirthday -> BirthdayPage(vm)
                BatchBCarMode -> CarModePage(vm)
                BatchBQuietTogether -> QuietTogetherPage(vm)
                Screen.PhotoMusic -> PhotoMusicPage(vm) { vm.back() }
            }
            }

            // 底部 dock：迷你播放器 + 浮动玻璃标签栏。
            // AI 页隐藏标签栏：输入栏只需避让迷你播放器一层，
            // 不再与双层 dock 冲突（返回靠 AI 页顶部返回钮）。
            // 同意书回看页自带底部按钮栏，整层 dock 隐藏避免遮挡。
            if (screen != Screen.Consent) Column(
                Modifier.align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MiniPlayer(vm, onOpen = { showPlayer = true }, onQueue = { showQueue = true })
                if (screen != Screen.Ai) {
                    BottomBar(tab) { vm.setTab(it) }
                }
            }

            // 共享元素式展开：自迷你播放器所在的底部放大淡入（缩放原点在底部），
            // 背景取色与迷你栏同一调色盘，进入只展开、不再二次变色；返回同理收回。
            AnimatedVisibility(
                visible = showPlayer,
                // 必须满宽：不给尺寸时 AnimatedVisibility 按内容测量，
                // 播放页 Pager 可能拿到超屏宽约束导致整页右偏被裁
                modifier = Modifier.fillMaxSize(),
                enter = slideInVertically(tween(440, easing = FastOutSlowInEasing)) { it / 4 } +
                    fadeIn(tween(320, easing = FastOutSlowInEasing)) +
                    scaleIn(
                        initialScale = 0.96f,
                        transformOrigin = TransformOrigin(0.5f, 1f),
                        animationSpec = tween(440, easing = FastOutSlowInEasing),
                    ),
                exit = slideOutVertically(tween(360, easing = FastOutSlowInEasing)) { it / 4 } +
                    fadeOut(tween(260, easing = FastOutSlowInEasing)) +
                    scaleOut(
                        targetScale = 0.96f,
                        transformOrigin = TransformOrigin(0.5f, 1f),
                        animationSpec = tween(360, easing = FastOutSlowInEasing),
                    ),
            ) {
                PlayerPage(vm) { showPlayer = false }
            }

            if (showQueue) QueueSheet(vm) { showQueue = false }

            // 启动封面：主页在下层同步组合，封面约 1.7s 编排后淡出，
            // 点按可跳过，不拖慢冷启动（见 SplashCover.kt）
            AnimatedVisibility(
                visible = showSplash,
                exit = androidx.compose.animation.fadeOut(
                    androidx.compose.animation.core.tween(320)
                ) + androidx.compose.animation.scaleOut(
                    targetScale = 0.985f,
                    animationSpec = androidx.compose.animation.core.tween(320),
                ),
            ) {
                SplashCover { showSplash = false }
            }

            toast?.let { msg ->
                LaunchedEffect(msg) { delay(2400); vm.clearToast() }
                Snackbar(
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .padding(horizontal = 24.dp).padding(bottom = 170.dp),
                    containerColor = c.ink,
                    contentColor = if (c.dark) Color(0xFF111114) else Color.White,
                    shape = RoundedCornerShape(16.dp),
                ) { Text(msg, fontSize = 14.sp, lineHeight = 18.sp) }
            }
        }
        }
      }
    }
}

/**
 * 当前曲调色盘单一来源 + 全局封面取色注入。
 * 调色盘在此统一计算并缓存（与开关无关）：迷你播放器、全局取色、播放页
 * 共读同一状态，切歌只 morph 一次，进播放页不再先中性色再封面色跳变。
 * 全局取色仅开关开 + 浅色 + 有当前歌曲时生效，strength 750ms 淡入淡出
 * （开关/深浅色切换/无歌曲回落默认空气底）；深色不启用（设置里置灰说明），
 * 切回浅色自动恢复。只订阅封面 URL / 有无歌曲两个去重流，
 * 播放进度节拍不触发整树重组。
 */
@Composable
private fun GlobalTintProvider(
    vm: AppViewModel,
    enabled: Boolean,
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    val coverUrl by remember(vm) {
        vm.player.state
            .map { it.coverUrl.ifBlank { it.current?.coverUrl ?: "" } }
            .distinctUntilChanged()
    }.collectAsState(initial = "")
    val hasTrack by remember(vm) {
        vm.player.state.map { it.current != null }.distinctUntilChanged()
    }.collectAsState(initial = false)
    // 始终按当前封面计算（封面图走全局缓存、采样 64×64，成本低），
    // 保证点开播放页的瞬间已是封面色，与迷你栏完全一致
    val palette = rememberCoverPalette(coverUrl, dark)
    val strength by animateFloatAsState(
        targetValue = if (enabled && !dark && hasTrack) 1f else 0f,
        animationSpec = tween(750, easing = FastOutSlowInEasing),
        label = "globalTintStrength",
    )
    CompositionLocalProvider(
        LocalCoverPalette provides palette,
        LocalGlobalTint provides if (strength > 0.01f) GlobalTint(palette, strength) else null,
        content = content,
    )
}

/**
 * 底部标签栏：纯图标无下方文字（读屏标签保留）。
 * 选中项渐变胶囊（墨色，全局取色时带封面色气） + 实心图标放大，未选线条图标 ink3；高 60dp。
 */
@Composable
private fun BottomBar(tab: Int, onSelect: (Int) -> Unit) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    val items = listOf(
        Triple(Icons.Outlined.Explore, Icons.Filled.Explore, "发现"),
        Triple(Icons.Outlined.LibraryMusic, Icons.Filled.LibraryMusic, "曲库"),
        Triple(Icons.Outlined.BarChart, Icons.Filled.BarChart, "统计"),
        Triple(Icons.Outlined.Person, Icons.Filled.Person, "我的"),
    )
    Row(
        Modifier.fillMaxWidth().height(60.dp).glass(999)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items.forEachIndexed { i, (outlineIcon, filledIcon, label) ->
            val active = i == tab
            val iconScale by androidx.compose.animation.core.animateFloatAsState(
                targetValue = if (active) 1.1f else 1f,
                animationSpec = androidx.compose.animation.core.spring(
                    dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
                    stiffness = androidx.compose.animation.core.Spring.StiffnessMedium,
                ),
                label = "bottomBarIconScale",
            )
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .flymeClickable(
                        label,
                        role = androidx.compose.ui.semantics.Role.Tab,
                        selected = active,
                    ) { onSelect(i) }
                    .then(
                        if (active) Modifier
                            .shadow(
                                10.dp, RoundedCornerShape(999.dp),
                                ambientColor = Color(0x2E111114), spotColor = Color(0x2E111114),
                            )
                            .clip(RoundedCornerShape(999.dp))
                            .background(c.selectedBrush(tint))
                            .border(0.75.dp, c.highlightBorderBrush(), RoundedCornerShape(999.dp))
                        else Modifier.clip(RoundedCornerShape(999.dp)),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (active) filledIcon else outlineIcon, null,
                    tint = if (active) c.onInk else c.ink3,
                    modifier = Modifier.size(24.dp).graphicsLayer {
                        scaleX = iconScale; scaleY = iconScale
                    },
                )
            }
        }
    }
}

/**
 * 迷你播放器：照用户新参考图复刻（整体小一号）——白色圆角条（近实色），
 * 左侧方形大圆角封面略向上探出条身，中间一行「歌名 - 歌手」，
 * 右侧依次 VIP 徽标（仅歌曲确有 VIP 标记时）、红心收藏、播放三角、
 * 播放队列按钮（最右边）。无关闭钮；点条身进播放页。
 * 条高 58dp，封面 52dp 上探 8dp；AI 页输入栏避让仍按旧 92dp 留白，
 * 只会更宽松，不冲突。
 */
@Composable
private fun MiniPlayer(vm: AppViewModel, onOpen: () -> Unit, onQueue: () -> Unit) {
    val c = LocalFlyme.current
    val state by vm.player.state.collectAsState()
    val track = state.current ?: return
    val favorites by vm.store.favorites.collectAsState()
    val isFav = favorites.any { it.key == track.key }
    Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Box(
            Modifier.fillMaxWidth().height(58.dp)
                .flymeClickable(
                    "打开播放页《${track.name}》",
                    pressScale = 0.985f, mergeDescendants = false,
                ) { onOpen() }
                .glass(24),
        ) {
            Row(
                Modifier.fillMaxSize().padding(start = 76.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(
                            color = c.ink, fontWeight = FontWeight.SemiBold,
                        )) { append(track.name) }
                        if (track.artistText.isNotBlank()) {
                            withStyle(SpanStyle(color = c.ink2)) {
                                append(" - ${track.artistText}")
                            }
                        }
                    },
                    fontSize = 14.sp, lineHeight = 19.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (track.isVip) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier.border(
                            1.dp, c.ink2, RoundedCornerShape(4.dp),
                        ).padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text(
                            "VIP", fontSize = 10.sp, lineHeight = 13.sp,
                            fontWeight = FontWeight.Bold, color = c.ink2,
                        )
                    }
                }
                // 红心收藏
                Box(
                    Modifier.size(42.dp)
                        .flymeClickable(if (isFav) "取消收藏" else "收藏") {
                            val added = vm.store.toggleFavorite(track)
                            vm.toast(if (added) "已收藏" else "已取消收藏")
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (isFav) Icons.Filled.Favorite
                        else Icons.Outlined.FavoriteBorder,
                        null,
                        tint = if (isFav) Color(0xFFE5484D) else c.ink,
                        modifier = Modifier.size(23.dp),
                    )
                }
                // 播放/暂停三角（图样式实心；进度环绕封面，见下方）
                Box(
                    Modifier.size(42.dp)
                        .flymeClickable(if (state.isPlaying) "暂停" else "播放") {
                            vm.player.togglePlay()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (state.isPlaying) Icons.Filled.Pause
                        else Icons.Filled.PlayArrow,
                        null, tint = c.ink, modifier = Modifier.size(27.dp),
                    )
                }
                // 最右边：播放队列
                Box(
                    Modifier.size(42.dp)
                        .flymeClickable("播放队列，共 ${state.queue.size} 首") { onQueue() },
                    contentAlignment = Alignment.Center,
                ) {
                    FineIcon(FineGlyph.Queue, c.ink, Modifier.size(24.dp))
                }
            }
        }
        // 方形大圆角封面，略向上探出条身（图样式），带柔影；
        // 外绕一圈播放进度环：底环发丝色 + 取色渐变进度（圆角端点），
        // 进度平滑推进（位置节拍间用动画补间，不跳格）。
        val palette = LocalCoverPalette.current
        val rawProgress = if (state.durationMs > 0) {
            (state.positionMs.toFloat() / state.durationMs.toFloat())
                .coerceIn(0f, 1f)
        } else 0f
        val progress by animateFloatAsState(
            targetValue = rawProgress,
            animationSpec = tween(450, easing = FastOutSlowInEasing),
            label = "miniCoverProgress",
        )
        Box(
            Modifier.padding(start = 8.dp)
                .offset(y = (-10).dp)
                .size(60.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.shadow(
                    6.dp, RoundedCornerShape(12.dp),
                    ambientColor = Color(0x2E111114), spotColor = Color(0x2E111114),
                ).clip(RoundedCornerShape(12.dp)),
            ) {
                CoverImage(state.coverUrl.ifBlank { track.coverUrl }, track.name, 52, 12)
            }
            Canvas(Modifier.fillMaxSize()) {
                val strokePx = 2.6.dp.toPx()
                val inset = strokePx / 2f + 0.5.dp.toPx()
                val rectSize = Size(size.width - inset * 2, size.height - inset * 2)
                val corner = CornerRadius(15.dp.toPx(), 15.dp.toPx())
                // 底环
                drawRoundRect(
                    color = c.ink.copy(alpha = if (c.dark) 0.22f else 0.12f),
                    topLeft = Offset(inset, inset), size = rectSize,
                    cornerRadius = corner,
                    style = Stroke(width = strokePx),
                )
                if (progress > 0.001f) {
                    // 圆角矩形周长路径，从顶部中央起顺时针取进度段
                    val path = Path().apply {
                        addRoundRect(
                            androidx.compose.ui.geometry.RoundRect(
                                left = inset, top = inset,
                                right = inset + rectSize.width,
                                bottom = inset + rectSize.height,
                                cornerRadius = corner,
                            ),
                        )
                    }
                    val measure = PathMeasure()
                    measure.setPath(path, false)
                    val segment = Path()
                    // PathMeasure 起点在左上圆角后；旋转起点到顶部中央：
                    // 先取 [start, length] 再补 [0, ...]，视觉上从顶部出发
                    val length = measure.length
                    val startAt = length * 0.375f
                    val drawLen = length * progress
                    if (drawLen <= length - startAt) {
                        measure.getSegment(startAt, startAt + drawLen, segment, true)
                    } else {
                        measure.getSegment(startAt, length, segment, true)
                        measure.getSegment(0f, drawLen - (length - startAt), segment, false)
                    }
                    drawPath(
                        path = segment,
                        brush = Brush.sweepGradient(
                            listOf(palette.deep, palette.accent, palette.deep),
                            center = Offset(size.width / 2, size.height / 2),
                        ),
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                }
            }
        }
    }
}
