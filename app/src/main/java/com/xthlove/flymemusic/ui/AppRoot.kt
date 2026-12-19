package com.xthlove.flymemusic.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xthlove.flymemusic.data.AccountException
import com.xthlove.flymemusic.data.appLockActive
import com.xthlove.flymemusic.data.appLockTimeoutMin
import com.xthlove.flymemusic.data.guestMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.xthlove.flymemusic.data.colorVisionMode
import com.xthlove.flymemusic.data.fontScaleLevel
import com.xthlove.flymemusic.data.simpleMode

@Composable
fun AppRoot(
    vm: AppViewModel = viewModel(),
    deepLink: String? = null,
    onDeepLinkConsumed: () -> Unit = {},
) {
    val settingsVer by vm.store.settingsVersion.collectAsState()
    // 安全模式（崩溃自愈本次启动，见 ThemeGuard）：生效值覆盖为
    // 默认空气大圆角主题 + 跟随系统明暗 + 关 OLED/封面取色，用户存的
    // 设置不动，下次正常启动自动恢复；主题本身已落盘回 air。
    val safeMode = ThemeGuard.safeMode
    val darkMode = remember(settingsVer, safeMode) {
        if (safeMode) "system" else vm.store.darkMode
    }
    val oledBlack = remember(settingsVer, safeMode) {
        !safeMode && vm.store.oledBlack
    }
    // 全局封面取色开关（与旧「跟随歌曲取色」同一持久化键，见 Store.dynamicAccent）
    val themeStyle = remember(settingsVer, safeMode) {
        if (safeMode) com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID else vm.store.themeStyle
    }
    // 全局封面取色只在默认空气大圆角生效；其他主题封面色只留播放页/迷你环点缀
    // 色觉模式开启时停用封面取色，避免封面色把强调色染回红绿
    val colorVision = remember(settingsVer) { vm.store.colorVisionMode }
    val simpleMode = remember(settingsVer) { vm.store.simpleMode }
    val fontFactor = remember(settingsVer, simpleMode) {
        val user = com.xthlove.flymemusic.data.fontScaleFactor(
            vm.store.fontScaleLevel,
        )
        // 简化模式保底放大：老人 1.3、儿童 1.15（用户档更高时从用户）
        maxOf(user, when (simpleMode) {
            "elder" -> 1.30f
            "child" -> 1.15f
            else -> 1.0f
        })
    }
    val coverTintOn = remember(settingsVer, colorVision, safeMode) {
        !safeMode && vm.store.dynamicAccent &&
            vm.store.themeStyle == com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID && colorVision == "off"
    }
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
    FlymeTheme(darkMode, oledBlack, solarState, themeStyle, colorVision, fontFactor) {
      GlobalTintProvider(vm, coverTintOn, LocalFlyme.current.dark) {
        val c = LocalFlyme.current
        val inPip by MvPipState.inPip.collectAsState()
        val screen by vm.screen.collectAsState()
        val tab by vm.tab.collectAsState()
        val navDepth by vm.navDepth.collectAsState()
        val toast by vm.toastItem.collectAsState()
        val online = rememberOnlineState()
        var showPlayer by remember { mutableStateOf(false) }
        // 应用锁：冷启动即锁（开着且设了 PIN）；切后台超宽限期回前台再锁。
        // 访客模式与锁相互独立：访客可正常听歌，只隐藏收藏/统计/账号。
        var appLocked by remember {
            mutableStateOf(vm.store.appLockActive)
        }
        val guestMode = remember(settingsVer) { vm.store.guestMode }
        val lockContext = androidx.compose.ui.platform.LocalContext.current
        // 外部表面隐私门同步：上锁/解锁、访客开关变化时立刻刷新
        // 小组件，不让桌面上残留机主歌单/歌名
        LaunchedEffect(appLocked, guestMode) {
            com.xthlove.flymemusic.data.ExternalPrivacy
                .setAppUnlocked(!appLocked)
            com.xthlove.flymemusic.widget.PlaylistWidgetProvider
                .refreshAll(lockContext)
            com.xthlove.flymemusic.widget.MusicWidgetProvider
                .refreshAll(lockContext)
            com.xthlove.flymemusic.widget.LyricWidgetProvider
                .refreshAll(lockContext)
            // 锁屏歌词通知同步按新隐私状态重刷（上锁即抹歌名歌词）
            try {
                com.xthlove.flymemusic.widget.NowPlayingBridge
                    .notificationRefresher?.invoke()
            } catch (e: Exception) { /* 通知服务不在时静默 */ }
        }
        var showGuestExit by remember { mutableStateOf(false) }
        DisposableEffect(lockContext) {
            val activity = lockContext as? androidx.activity.ComponentActivity
            var backgroundAt = 0L
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_STOP ->
                        backgroundAt = System.currentTimeMillis()
                    androidx.lifecycle.Lifecycle.Event.ON_START -> {
                        if (vm.store.appLockActive && backgroundAt > 0) {
                            val awayMs = System.currentTimeMillis() - backgroundAt
                            val timeoutMs =
                                vm.store.appLockTimeoutMin * 60_000L
                            if (awayMs >= timeoutMs) {
                                appLocked = true
                                PrivacyReveal.revealed.value = false
                            }
                        }
                        backgroundAt = 0L
                    }
                    else -> Unit
                }
            }
            activity?.lifecycle?.addObserver(observer)
            onDispose { activity?.lifecycle?.removeObserver(observer) }
        }
        // 整歌单离线同步：启动补一次 + 回到 WiFi 自动补齐
        // （仅 WiFi 开关在 OfflineSync 内部门禁，非 WiFi 不入队）
        DisposableEffect(vm) {
            val unregister =
                com.xthlove.flymemusic.data.OfflineSync.registerWifiCallback(
                    lockContext,
                ) {
                    com.xthlove.flymemusic.data.OfflineSync
                        .syncNow(lockContext, vm.store, vm.gd)
                }
            onDispose { unregister() }
        }
        LaunchedEffect(Unit) {
            runCatching {
                com.xthlove.flymemusic.data.OfflineSync
                    .syncNow(lockContext, vm.store, vm.gd)
            }
        }
        var showQueue by remember { mutableStateOf(false) }
        // 分享歌单链接待预览导入（点链接先预览确认，不直接建歌单）
        var pendingPlaylistImport by remember {
            mutableStateOf<SongShare.SharedPlaylist?>(null)
        }
        // 分享主题包链接待预览安装 / 分享足迹链接待查看
        // （统一分享深链，见 UnifiedShare.kt 对照表）
        var pendingThemeImport by remember {
            mutableStateOf<ThemeShareLink.Parsed?>(null)
        }
        var pendingFootprint by remember {
            mutableStateOf<com.xthlove.flymemusic.data.FootprintShare.Summary?>(null)
        }
        // 统一歌曲菜单宿主：TrackRow 长按经 LocalTrackMenu 打开，
        // 状态挂在这里，行滚出屏幕被回收时弹层不跟着消失。
        val trackMenuTrack = remember {
            mutableStateOf<com.xthlove.flymemusic.data.Track?>(null)
        }
        val openTrackMenu = remember {
            { t: com.xthlove.flymemusic.data.Track -> trackMenuTrack.value = t }
        }
        // 系统动画关闭（倍率 0）或安全模式时不展示启动封面，
        // 直接进主页（安全模式先保进得来，不跑开屏动画）
        val animatorScale = rememberAnimatorScale()
        var showSplash by remember {
            mutableStateOf(animatorScale > 0f && !ThemeGuard.safeMode)
        }
        // 封面飞入转场单一进度源：克隆层位置/透明度与播放页真封面
        // 透明度都由它派生，时序天然对齐（旧版两套动画各跑各的，
        // 克隆淡出时真封面早已在别的位置显形 → 中间闪一下封面）。
        // Animatable 以 State 形式下传、只在覆盖层/绘制层读取，
        // 逐帧不重组整树。
        val coverFly = remember { Animatable(0f) }
        LaunchedEffect(showPlayer, animatorScale) {
            if (animatorScale <= 0f) {
                coverFly.snapTo(if (showPlayer) 1f else 0f)
            } else {
                coverFly.animateTo(
                    if (showPlayer) 1f else 0f,
                    tween(if (showPlayer) 480 else 400, easing = FastOutSlowInEasing),
                )
            }
        }
        // 真封面只在克隆落点重合的末段（进度 0.84→1）交叉淡入，
        // 飞行全程隐藏，画面上永远只有一张封面
        val discCoverAlpha = remember {
            derivedStateOf { ((coverFly.value - 0.84f) / 0.16f).coerceIn(0f, 1f) }
        }
        val coverFlyState = remember { derivedStateOf { coverFly.value } }
        // 迷你封面透明度：克隆一起飞迷你封面（含进度环）就淡出，
        // 画面上只剩克隆一张；关闭回落末段再淡入与克隆重合。
        // 旧版迷你封面全程可见，与飞行克隆双显。
        val miniCoverAlpha = remember {
            derivedStateOf { (1f - coverFly.value / 0.06f).coerceIn(0f, 1f) }
        }
        // 唱片旋转角与克隆层共享：克隆飞行中转到真封面当前角度，
        // 落点交叉淡化不跳角
        val discRotation = remember { Animatable(0f) }
        // 飞入起落点实测 bounds（根坐标 px）：迷你封面与唱片中心封面
        // 各自回报，克隆层按实测插值，不再用估算位置对不齐真封面
        var miniCoverBounds by remember { mutableStateOf<Rect?>(null) }
        var discCoverBounds by remember { mutableStateOf<Rect?>(null) }

        // 首次进入同意书门禁：未同意当前条款版本时只展示同意页，
        // 主界面不组合（不加载推荐/不发请求）；同意后持久化不再弹，
        // 条款重大变更升 CONSENT_VERSION 后老用户重新同意。
        var consentAgreed by remember {
            mutableStateOf(vm.store.consentVersion >= CONSENT_VERSION)
        }
        if (!consentAgreed) {
            val activity = androidx.compose.ui.platform.LocalContext.current
                as? android.app.Activity
            // 同意书页稳定组合即算启动成功（主题已在这页渲染），
            // 清启动标记防下次误判崩溃循环（见 ThemeGuard）
            val guardContext = androidx.compose.ui.platform.LocalContext.current
            LaunchedEffect(Unit) {
                delay(800)
                ThemeGuard.markHomeReached(guardContext)
            }
            // 首启顺序：开屏动画先播完 → 同意书 → 首页。
            // 开屏期间只组合 SplashCover（不组合同意书/主界面），
            // 播完或点按跳过后 showSplash=false 再露出同意书；
            // 系统动画关/安全模式时 showSplash 初始即 false，直接同意书。
            if (showSplash) {
                SplashCover { showSplash = false }
                return@GlobalTintProvider
            }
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
                            showSplash = false
                        },
                        onDisagree = { activity?.finish() },
                    )
                }
            }
            return@GlobalTintProvider
        }

        // 主界面已组合且存活过启动期：清启动标记、失败计数归零。
        // 若启动期崩溃走不到这里，下次启动 ThemeGuard 判定
        // 崩溃循环并自愈（回默认主题 + 安全模式）。
        val homeGuardContext = androidx.compose.ui.platform.LocalContext.current
        LaunchedEffect(Unit) {
            delay(800)
            ThemeGuard.markHomeReached(homeGuardContext)
        }

        // 锁定时返回键不导航（防在锁盖层下翻页）
        BackHandler(enabled = appLocked) { }
        BackHandler(enabled = showPlayer && !appLocked) { showPlayer = false }
        BackHandler(enabled = !showPlayer && screen != Screen.Tabs) {
            // 栈空兜底回 Tab 根页，绝不把返回键吞掉困在详情页
            if (!vm.back()) vm.setTab(tab)
        }
        // 非发现 Tab 按返回先回发现，不直接退出；发现页不拦截，
        // 交给系统退出（播放服务继续后台播放）
        BackHandler(
            enabled = !showPlayer && screen == Screen.Tabs && tab != 0 &&
                simpleMode == "off",
        ) { vm.setTab(0) }
        // 简化模式根页：返回键不退出 App（防儿童/老人误触），
        // 退出走页内长按+确认；子页返回仍回简化主页
        BackHandler(
            enabled = !showPlayer && screen == Screen.Tabs && simpleMode != "off",
        ) { vm.toast("退出简化模式请长按页面底部的退出按钮") }

        // 深链直达（同意书之后才处理）：Magic Link 登录回调 /
        // 统一分享深链（一起听/歌曲/歌单/主题包/足迹）。
        // 未同意时 deepLink 不消费、
        // 留在 MainActivity 待处理状态，同意后这里再处理（登录不丢）。
        LaunchedEffect(deepLink) {
            val link = deepLink?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
            onDeepLinkConsumed()
            showPlayer = false; showQueue = false
            // Magic Link 登录回调优先：解析令牌存会话并同步，
            // 成功/失败都落到账号页看结果（访客模式不导航，只提示）
            try {
                vm.account.handleAuthCallback(link)?.let { msg ->
                    vm.toast(msg)
                    if (!vm.store.guestMode) vm.navigate(Screen.Account)
                    return@LaunchedEffect
                }
            } catch (e: AccountException) {
                vm.toast(e.message ?: "登录链接无效，重新发送一封再点")
                if (!vm.store.guestMode) vm.navigate(Screen.Account)
                return@LaunchedEffect
            }
            // 统一分享深链回放（歌曲播放/歌单导入/一起听加入/
            // 主题包预览安装/足迹看卡，口径见 UnifiedShare.kt）
            when (val route = ShareDeepLink.parse(link)) {
                is ShareRoute.Together ->
                    vm.navigate(SceneTogether(route.joinInput))
                is ShareRoute.Song -> {
                    vm.player.playQueue(listOf(route.track), 0)
                    vm.toast("正在播放《${route.track.name}》")
                }
                is ShareRoute.Playlist ->
                    // 先预览再导入；重复点同一链接由弹窗内指纹去重，
                    // 不会重复创建歌单
                    pendingPlaylistImport = route.shared
                is ShareRoute.Theme ->
                    // 先预览再安装，不直接落盘切换
                    pendingThemeImport = route.parsed
                is ShareRoute.Footprint ->
                    pendingFootprint = route.summary
                is ShareRoute.FootprintCode -> {
                    val summary = com.xthlove.flymemusic.data
                        .FootprintShare.fetchByCode(route.code)
                    if (summary != null) {
                        pendingFootprint = summary
                    } else {
                        vm.toast("足迹口令不存在或已过期，让朋友重新分享")
                    }
                }
                null -> Unit
            }
        }

        // 歌单小组件直达：持续收集落页请求（冷启动与已在前台点
        // 小组件两条路都到这里，消费后清除防重复落页）
        val widgetTab by com.xthlove.flymemusic.widget.WidgetLaunch
            .pendingTab.collectAsState()
        LaunchedEffect(widgetTab) {
            if (widgetTab in 0..3) {
                vm.setTab(widgetTab)
                com.xthlove.flymemusic.widget.WidgetLaunch.clearPendingTab()
            }
        }
        // 播放器一次性提示（自动跳过坏歌等）→ toast
        val playerNotice by remember(vm) {
            vm.player.state.map { it.notice }.distinctUntilChanged()
        }.collectAsState(initial = null)
        LaunchedEffect(playerNotice) {
            playerNotice?.let { msg ->
                vm.toast(msg)
                vm.player.clearNotice()
            }
        }
        // 歌单小组件数据刷新：收藏/自建歌单/最近播放变化即刷，
        // 不等系统周期更新（切歌路径另有 NowPlayingBridge 兜底）
        val widgetContext = androidx.compose.ui.platform.LocalContext.current
        LaunchedEffect(vm) {
            kotlinx.coroutines.flow.combine(
                vm.store.favorites,
                vm.store.userPlaylists,
                vm.store.recents,
            ) { fav, playlists, recents ->
                Triple(fav.size, playlists.map { it.id to it.tracks.size },
                    recents.firstOrNull()?.key)
            }.distinctUntilChanged().collect {
                com.xthlove.flymemusic.widget.PlaylistWidgetProvider
                    .refreshAll(widgetContext)
            }
        }
        // 歌手动态提醒：启动进主页时到期检查一次（频率/开关在提醒页设置，
        // 未到期或无关注歌手时 checkIfDue 直接返回，不发请求）
        val artistAlertContext = androidx.compose.ui.platform.LocalContext.current
        LaunchedEffect(Unit) {
            runCatching {
                com.xthlove.flymemusic.data.SceneArtistAlerts.checkIfDue(
                    artistAlertContext, vm.store,
                    com.xthlove.flymemusic.data.ContentStore.get(artistAlertContext),
                )
            }
        }
        // 系统功能首次确认弹窗宿主（各功能触发前统一走这里）
        SystemGateHost(vm)
        // 离线语音下载引导：同意后首启自动弹一次，可跳过不再骚扰
        VoiceGuideAutoHost(vm)
        // 通知权限延后：同意后不立刻弹，等用户首次真正需要通知时
        // 才确认并申请——首次播放（锁屏/通知栏媒体卡靠它，旧版只在
        // 下载/歌手提醒页申请，没进过这两页的用户锁屏永远没歌曲卡）、
        // 下载与离线、歌手动态提醒。拒绝不再骚扰（设置可重置）；
        // 已授予直接放行不补弹。
        val notifContext = androidx.compose.ui.platform.LocalContext.current
        val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
        ) { }
        val notifPlayerState by vm.player.state.collectAsState()
        LaunchedEffect(screen, notifPlayerState.isPlaying) {
            val needsNotification = screen == Screen.Downloads ||
                screen == SceneArtistAlerts || notifPlayerState.isPlaying
            if (needsNotification &&
                android.os.Build.VERSION.SDK_INT >= 33) {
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
        UpdateHost(vm, startupReady = !showSplash)
        Box(Modifier.fillMaxSize()) {
            AirBackground()
            // edge-to-edge：内容区避开状态栏与挖孔（横屏刘海在侧边也避让），
            // 列表滚动不再钻到时间/电量下面；平板/横屏内容限宽居中
            // （AdaptiveContent），离线时顶部横幅直达离线/本地。
            CompositionLocalProvider(
                LocalOnline provides online,
                LocalAppViewModel provides vm,
                LocalTrackMenu provides openTrackMenu,
            ) {
            Column(
                Modifier.fillMaxSize().windowInsetsPadding(
                    WindowInsets.statusBars.union(WindowInsets.displayCutout),
                ),
            ) {
            // 崩溃自愈提示：人话讲清已恢复默认主题，点「知道了」消失
            var recoveryNotice by remember {
                mutableStateOf(ThemeGuard.recoveryNotice)
            }
            recoveryNotice?.let { notice ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                        .background(c.inset)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        notice,
                        style = FlymeType.caption, color = c.ink2,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.surface)
                            .flymeClickable("知道了，关闭恢复提示") {
                                recoveryNotice = null
                                ThemeGuard.dismissRecoveryNotice()
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text(
                            "知道了",
                            style = FlymeType.bodySmall,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                    }
                }
            }
            if (guestMode) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                        .background(c.inset)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        androidx.compose.ui.res.stringResource(
                            com.xthlove.flymemusic.R.string.guest_banner,
                        ),
                        style = FlymeType.caption, color = c.ink2,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.surface)
                            .flymeClickable("退出访客模式") {
                                showGuestExit = true
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text(
                            androidx.compose.ui.res.stringResource(
                                com.xthlove.flymemusic.R.string.guest_exit,
                            ),
                            style = FlymeType.bodySmall,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = !online,
                enter = fadeIn(tween(260)) +
                    slideInVertically(tween(260)) { -it / 2 },
                exit = fadeOut(tween(200)) +
                    slideOutVertically(tween(200)) { -it / 2 },
            ) {
                OfflineBanner(
                    onDownloads = { vm.navigate(Screen.Downloads) },
                    onLocal = { vm.navigate(Screen.LocalMusic) },
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
            AdaptiveContent {
            // 页面状态保存：切 tab / 进详情再回来，列表滚动位置等
            // saveable 状态不丢（LazyListState/ScrollState 内部走
            // rememberSaveable，holder 负责跨组合销毁保存/恢复）。
            val tabStateHolder = androidx.compose.runtime.saveable
                .rememberSaveableStateHolder()
            // 方向感知转场：Tab 间淡入横移（方向随 Tab 序），
            // 进详情右滑入、返回反向滑出（方向由导航深度判定）。
            // 迷你播放器/底栏/播放页覆盖层在转场之外，不受影响。
            AnimatedContent(
                targetState = NavTarget(screen, tab, navDepth),
                transitionSpec = {
                    navTransition(initialState, targetState, animatorScale)
                },
                label = "navTransition",
            ) { target ->
            when (val s = target.screen) {
                Screen.Tabs -> if (simpleMode != "off") {
                    // 简化模式：根页换大字大按钮主页（重启仍停在这里，
                    // 退出走页内长按+确认，不走返回键防误触）
                    SimpleHomePage(vm)
                } else tabStateHolder.SaveableStateProvider(target.tab) {
                    when (target.tab) {
                        0 -> DiscoverPage(vm)
                        1 -> LibraryPage(vm)
                        2 -> if (guestMode) {
                            GuestHiddenPage(vm, "听歌统计")
                        } else {
                            StatsPage(vm)
                        }
                        else -> MePage(vm)
                    }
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
                VoiceModels -> VoiceModelPage(vm)
                VoicePlay -> VoicePlayPage(vm)
                Screen.Account -> AccountPage(vm)
                Screen.ThemeStyles -> ThemeStylePage(vm)
                Screen.ThemeStudio -> ThemeStudioPage(vm)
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
                PodcastHome -> PodcastPage(vm)
                MvQueueHome -> MvQueuePage(vm)
                SmartRadioHome -> SmartRadioPage(vm)
                ContentFollows -> FollowedArtistsPage(vm)
                ContentImportExport -> ImportExportPage(vm)
                ContentRecognize -> RecognizePage(vm)
                ContentSourceHealth -> SourceHealthPage(vm)
                LxSources -> LxSourcesPage(vm)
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
                Batch5Hub -> Batch5HubPage(vm)
                Batch5PosterStudio -> LyricPosterStudioPage(vm)
                Batch5Challenge -> ListenChallengePage(vm)
                Batch5FloatingLyric -> FloatingLyricSettingsPage(vm)
                Batch5WearCompanion -> WearCompanionPage(vm)
                PrivacyLockScreen -> PrivacyLockPage(vm)
                LanguageScreen -> LanguagePage(vm)
                InsightsHeatmapScreen -> InsightsHeatmapPage(vm)
                CommunitySquare -> CommunitySquarePage(vm)
                is CommunityDetail -> CommunityDetailPage(vm, s.playlistId)
                WorkshopHome -> WorkshopPage(vm)
                AutomationHome -> AutomationPage(vm)
                AccessHub -> AccessHubPage(vm)
            }
            }
            }
            }
            }
            }

            // 底部 dock：迷你播放器 + 浮动玻璃标签栏。
            // AI 页隐藏标签栏：输入栏只需避让迷你播放器一层，
            // 不再与双层 dock 冲突（返回靠 AI 页顶部返回钮）。
            // 同意书回看页自带底部按钮栏，整层 dock 隐藏避免遮挡。
            // 简化模式根页自带大播放控制，整层 dock 隐藏少入口防误触；
            // 进子页后恢复迷你播放器（标签栏仍隐藏，返回回简化主页）。
            val simpleRoot = simpleMode != "off" && screen == Screen.Tabs
            if (screen != Screen.Consent && !simpleRoot) Column(
                Modifier.align(Alignment.BottomCenter)
                    .widthIn(max = flymeDockMaxWidth())
                    .fillMaxWidth()
                    .windowInsetsPadding(
                        WindowInsets.navigationBars
                            .union(WindowInsets.displayCutout),
                    )
                    .padding(horizontal = 16.dp)
                    .padding(bottom = flymeDockBottomPadding()),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                MiniPlayer(
                    vm, onOpen = { showPlayer = true },
                    onQueue = { showQueue = true },
                    onCoverBounds = { miniCoverBounds = it },
                    coverAlpha = if (animatorScale > 0f) miniCoverAlpha else null,
                )
                if (screen != Screen.Ai && simpleMode == "off") {
                    BottomBar(tab) { vm.setTab(it) }
                }
            }

            // 播放页只淡入淡出、不滑动不缩放：旧版整页 slide+scale 时
            // 真唱片位置一直在动，克隆封面按静态估算位飞，两张封面
            // 中途错位双显（真机「中间闪一下专辑封面」）。现在页面
            // 静止淡入，动感全交给克隆封面一条轨迹。
            AnimatedVisibility(
                visible = showPlayer,
                // 必须满宽：不给尺寸时 AnimatedVisibility 按内容测量，
                // 播放页 Pager 可能拿到超屏宽约束导致整页右偏被裁
                modifier = Modifier.fillMaxSize(),
                enter = fadeIn(tween(340, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(260, easing = FastOutSlowInEasing)),
            ) {
                PlayerPage(
                    vm,
                    onClose = { showPlayer = false },
                    discCoverAlpha = if (animatorScale > 0f) discCoverAlpha else null,
                    onDiscCoverBounds = { discCoverBounds = it },
                    discRotation = discRotation,
                )
            }

            // 封面飞入：克隆封面在迷你封面实测位与唱片中心封面实测位
            // 之间插值，末段与真封面同位交叉淡化；关闭反向。见 CoverFlyOverlay。
            if (animatorScale > 0f) {
                CoverFlyOverlay(vm, coverFlyState, miniCoverBounds, discCoverBounds, discRotation)
            }

            if (showQueue) QueueSheet(vm) { showQueue = false }

            // 分享歌单导入预览（深链点开先预览，确认才导入、去重）
            pendingPlaylistImport?.let { shared ->
                PlaylistShareImportDialog(vm, shared) {
                    pendingPlaylistImport = null
                }
            }

            // 分享主题包预览安装（深链点开先预览，确认才安装）
            pendingThemeImport?.let { parsed ->
                ThemeShareImportDialog(vm, parsed) {
                    pendingThemeImport = null
                }
            }

            // 分享足迹卡查看（深链点开在 App 内看卡）
            pendingFootprint?.let { summary ->
                FootprintShareViewDialog(vm, summary) {
                    pendingFootprint = null
                }
            }

            // 歌曲行长按的统一菜单（下一首/加入队列/下载/收藏…）
            trackMenuTrack.value?.let { t ->
                TrackQuickSheet(vm, t, onDismiss = { trackMenuTrack.value = null })
            }

            // 动效 10 · 收藏飞入宿主：小封面弧线飞向曲库 Tab，
            // 盖在底栏之上绘制（触发走 FavoriteFlyBus，见 RowMotionFx）
            FavoriteFlyHost()

            // 应用锁盖层：盖住全部内容（含迷你播放器），播放不停；
            // 解锁后才露出界面。访客退出弹窗同层。
            if (appLocked) {
                AppLockGate(vm) { appLocked = false }
            }
            if (showGuestExit) {
                GuestExitDialog(vm) { showGuestExit = false }
            }

            // 启动封面：主页在下层同步组合，开屏等音效播完后
            // 缓慢淡出（SplashCover 内部先淡，退出再 650ms 减速
            // 淡出微缩衔接），点按可跳过（见 SplashCover.kt）
            AnimatedVisibility(
                visible = showSplash,
                exit = androidx.compose.animation.fadeOut(
                    androidx.compose.animation.core.tween(
                        650,
                        easing = androidx.compose.animation.core
                            .FastOutSlowInEasing,
                    )
                ) + androidx.compose.animation.scaleOut(
                    targetScale = 0.97f,
                    animationSpec = androidx.compose.animation.core.tween(
                        650,
                        easing = androidx.compose.animation.core
                            .FastOutSlowInEasing,
                    ),
                ),
            ) {
                SplashCover { showSplash = false }
            }

            // 开屏期间不渲染 toast（任何来源），结束后再显示，
            // 不挡开屏小音符；计时也随之延后，不会被开屏吃掉
            if (!showSplash) toast?.let { item ->
                LaunchedEffect(item.id) {
                    delay(item.durationMs)
                    vm.dismissToast(item.id)
                }
                Snackbar(
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .widthIn(max = flymeDockMaxWidth())
                        .padding(horizontal = 20.dp).padding(bottom = 156.dp),
                    containerColor = c.ink,
                    contentColor = if (c.dark) Color(0xFF111114) else Color.White,
                    shape = RoundedCornerShape(14.dp),
                    action = item.actionLabel?.let { label ->
                        {
                            Box(
                                Modifier.minTouchTarget()
                                    .flymeClickable(label) {
                                        item.action?.invoke()
                                        vm.dismissToast(item.id)
                                    }
                                    .padding(horizontal = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    label, style = FlymeType.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (c.dark) Color(0xFF111114)
                                    else Color(0xFF7EE2B8),
                                )
                            }
                        }
                    },
                ) {
                    Text(
                        item.text, style = FlymeType.bodySmall,
                        modifier = Modifier.a11yLiveRegion(item.text),
                    )
                }
            }
            // 画中画小窗覆盖层：盖住全部 App 界面只露 MV 视频面。
            // 主界面保持组合（不提前 return），否则 MV 页被销毁、
            // ExoPlayer 被释放，小窗立刻黑屏。
            if (inPip) {
                MvPipSurface()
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

/** 导航转场目标：页面 + Tab + 深度（深度判进/退方向）。 */
private data class NavTarget(
    val screen: Screen,
    val tab: Int,
    val depth: Int,
)

/**
 * 方向感知页面转场：
 * - Tab↔Tab：淡入 + 小幅横移，方向随 Tab 左右序；
 * - 进详情（深度变大）：新页自右滑入，旧页左移淡出（视差）；
 * - 返回（深度变小）：反向——旧页右滑出，新页自左淡入；
 * - 同深度替换（栈封顶修剪等）：纯淡入淡出。
 * 系统动画关闭（倍率 0）时无转场直接切换。
 */
private fun navTransition(
    initial: NavTarget,
    target: NavTarget,
    animatorScale: Float,
): ContentTransform {
    if (animatorScale <= 0f) {
        return EnterTransition.None togetherWith ExitTransition.None
    }
    val transform = when {
        initial.screen == Screen.Tabs && target.screen == Screen.Tabs -> {
            val dir = if (target.tab > initial.tab) 1 else -1
            (fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) {
                    dir * it / 8
                }) togetherWith
                (fadeOut(tween(200, easing = FastOutSlowInEasing)) +
                    slideOutHorizontally(
                        tween(300, easing = FastOutSlowInEasing),
                    ) { -dir * it / 8 })
        }
        target.depth > initial.depth ||
            (target.depth == initial.depth &&
                initial.screen != Screen.Tabs &&
                target.screen != Screen.Tabs) -> {
            (fadeIn(tween(260, easing = FastOutSlowInEasing)) +
                slideInHorizontally(tween(340, easing = FastOutSlowInEasing)) {
                    it / 3
                }) togetherWith
                (fadeOut(tween(240, easing = FastOutSlowInEasing)) +
                    slideOutHorizontally(
                        tween(340, easing = FastOutSlowInEasing),
                    ) { -it / 8 })
        }
        target.depth < initial.depth -> {
            (fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                slideInHorizontally(tween(320, easing = FastOutSlowInEasing)) {
                    -it / 8
                }) togetherWith
                (fadeOut(tween(220, easing = FastOutSlowInEasing)) +
                    slideOutHorizontally(
                        tween(320, easing = FastOutSlowInEasing),
                    ) { it / 3 })
        }
        else -> fadeIn(tween(220, easing = FastOutSlowInEasing)) togetherWith
            fadeOut(tween(180, easing = FastOutSlowInEasing))
    }
    // using 是 AnimatedContentTransitionScope 成员，独立函数里直接构造
    return ContentTransform(
        transform.targetContentEnter,
        transform.initialContentExit,
        transform.targetContentZIndex,
        SizeTransform(clip = false),
    )
}

/**
 * Tab 页列表状态：saveable 恢复滚动位置（切 Tab/进详情回来不丢），
 * 重按当前 Tab 时平滑滚回顶部。
 */
@Composable
fun rememberTabListState(vm: AppViewModel): LazyListState {
    val state = rememberLazyListState()
    LaunchedEffect(vm) {
        vm.tabReselect.collect {
            runCatching { state.animateScrollToItem(0) }
        }
    }
    return state
}

/**
 * 底部标签栏（动效 12 · 液态指示器）：图标 + 小字标签
 * （首启不用猜图标含义，读屏标签同名）。
 * 选中胶囊是单一液态指示器：位置以「Tab 位」浮点弹簧滑动
 * （FlymeMotion.springMorph，可中断、连点改向不跳），横向
 * 拉伸量由弹簧瞬时速度驱动——滑得越快拉得越长、纵向同步
 * 压扁，落位速度归零自动收回正形，像一滴液体被甩过去再
 * 凝住；图标/标签颜色与图标缩放按胶囊与该项的接近度连续
 * 插值（胶囊滑到哪、哪项亮到哪），不做各切各的跳变。
 * 强度：2 拉满；1 幅度乘 FlymeMotion.amplitude（拉伸/缩放
 * 减半，滑动保留）；0 snap 直接落位、无拉伸无按压缩放。
 * 选中填充走 c.selectedBrush(tint)：主题色 + 全局封面取色。
 * 近实色玻璃照旧，高 60dp。
 */
@Composable
private fun BottomBar(tab: Int, onSelect: (Int) -> Unit) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    val intensity = rememberFlymeMotionIntensity()
    val amp = FlymeMotion.amplitude(intensity)
    val density = LocalDensity.current
    val items = listOf(
        Triple(
            Icons.Outlined.Explore, Icons.Filled.Explore,
            androidx.compose.ui.res.stringResource(
                com.xthlove.flymemusic.R.string.tab_discover,
            ),
        ),
        Triple(
            Icons.Outlined.LibraryMusic, Icons.Filled.LibraryMusic,
            androidx.compose.ui.res.stringResource(
                com.xthlove.flymemusic.R.string.tab_library,
            ),
        ),
        Triple(
            Icons.Outlined.BarChart, Icons.Filled.BarChart,
            androidx.compose.ui.res.stringResource(
                com.xthlove.flymemusic.R.string.tab_stats,
            ),
        ),
        Triple(
            Icons.Outlined.Person, Icons.Filled.Person,
            androidx.compose.ui.res.stringResource(
                com.xthlove.flymemusic.R.string.tab_me,
            ),
        ),
    )
    // 胶囊位置（Tab 位浮点）：首帧即当前 Tab，不从 0 滑入；
    // 切 Tab 弹簧追赶，强度 0 直接 snap。连点时 animateTo
    // 从当前位/速度续跑（可中断继承速度），液态感不断。
    val indicatorPos = remember { Animatable(tab.toFloat()) }
    LaunchedEffect(tab, intensity) {
        if (intensity <= 0) {
            indicatorPos.snapTo(tab.toFloat())
        } else {
            indicatorPos.animateTo(
                tab.toFloat(),
                FlymeMotion.springMorph(intensity > 0),
            )
        }
    }
    // 读 value/velocity 触发本栏重组：只有 4 项 + 胶囊，
    // 成本可忽略；换来图标接近度插值与拉伸同帧对齐。
    val pos = indicatorPos.value
    // 速度单位 Tab/秒：单格滑动峰值约 8–12、三格约 25+，
    // 系数 0.011 使单格拉伸约 10%、跨格封顶 26%（克制档再减半）
    val stretch = (kotlin.math.abs(indicatorPos.velocity) * 0.022f)
        .coerceAtMost(0.48f) * amp
    Box(
        Modifier.fillMaxWidth().height(60.dp).glass(999)
            .padding(horizontal = 6.dp, vertical = 5.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val itemWidth = (maxWidth - 4.dp * (items.size - 1)) / items.size
            Box(
                Modifier.offset(x = (itemWidth + 4.dp) * pos)
                    .width(itemWidth).fillMaxHeight()
                    .graphicsLayer {
                        // 液态形变只走绘制层：横拉 + 纵压，
                        // 不参与布局、四项位置纹丝不动
                        scaleX = 1f + stretch
                        scaleY = 1f - stretch * 0.38f
                    }
                    .shadow(
                        3.dp, RoundedCornerShape(FlymeTokens.radiusChip),
                        ambientColor = Color(0x1A111114),
                        spotColor = Color(0x1A111114),
                    )
                    .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                    .background(c.selectedBrush(tint))
                    .border(
                        0.5.dp, c.highlightBorderBrush(),
                        RoundedCornerShape(FlymeTokens.radiusChip),
                    ),
            )
        }
        Row(
            Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
        items.forEachIndexed { i, (outlineIcon, filledIcon, label) ->
            val active = i == tab
            // 接近度：胶囊正压该项为 1、相邻项为 0，滑动中连续变化
            val closeness = (1f - kotlin.math.abs(pos - i)).coerceIn(0f, 1f)
            // 颜色随接近度在未选/选中间插值，与胶囊同帧；
            // 强度 0 时 pos 已 snap，颜色即最终态
            val fg = lerp(c.ink3, c.onInk, closeness)
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                    .flymeClickable(
                        label,
                        role = androidx.compose.ui.semantics.Role.Tab,
                        selected = active,
                        pressScale = 1f - 0.02f * amp,
                    ) { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        if (active) filledIcon else outlineIcon, null,
                        tint = fg,
                        modifier = Modifier.size(21.dp).graphicsLayer {
                            // 图标微缩放 + 轻微上浮，随接近度生长；
                            // 拉满档落位 1.08，克制档约 1.04，关闭档 1
                            val s = 1f + 0.18f * amp * closeness
                            scaleX = s; scaleY = s
                            translationY = with(density) {
                                (-3.5f * amp * closeness).dp.toPx()
                            }
                        },
                    )
                    Text(
                        label, style = FlymeType.micro,
                        fontWeight = if (active) FontWeight.SemiBold
                        else FontWeight.Medium,
                        color = fg,
                    )
                }
            }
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
private fun MiniPlayer(
    vm: AppViewModel, onOpen: () -> Unit, onQueue: () -> Unit,
    /** 封面实测 bounds 回报（封面飞入转场的起点）。 */
    onCoverBounds: ((Rect?) -> Unit)? = null,
    /** 飞入转场期间封面+进度环透明度（克隆起飞即淡出防双显）。 */
    coverAlpha: State<Float>? = null,
) {
    val c = LocalFlyme.current
    val state by vm.player.state.collectAsState()
    val track = state.current ?: return
    val favorites by vm.store.favorites.collectAsState()
    val isFav = favorites.any { it.key == track.key }
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val guestMode = remember(settingsVer) { vm.store.guestMode }
    // Morph 展开：长按迷你栏在原地长高，露出下一首；
    // 收起态与用户参考图一模一样，展开不跳页、不遮底栏
    var morphExpanded by remember { mutableStateOf(false) }
    // morph 用可中断弹簧（60fps 量尺）：长按连点中途反向不跳变、
    // 继承当前速度；减少动效时 snap 落位。高度与内容淡入同节奏。
    val morphMotion = rememberFlymeMotionEnabled()
    val morphHeight by animateDpAsState(
        if (morphExpanded) 96.dp else 58.dp,
        FlymeMotion.springMorph(morphMotion), label = "miniMorph",
    )
    // 迷你栏被隐藏（简化模式根页等）时清掉旧 bounds，克隆层回落估算位，
    // 不从过期位置起飞
    DisposableEffect(Unit) { onDispose { onCoverBounds?.invoke(null) } }
    Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Box(
            Modifier.fillMaxWidth().height(morphHeight)
                .flymeClickable(
                    "打开播放页《${track.name}》，长按展开",
                    pressScale = 0.99f, mergeDescendants = false,
                    onLongClick = { morphExpanded = !morphExpanded },
                ) { onOpen() }
                .glass(24),
        ) {
          Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().height(58.dp).padding(start = 74.dp, end = 4.dp),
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
                    style = FlymeType.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (track.isVip) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier.border(
                            0.75.dp, c.ink3, RoundedCornerShape(4.dp),
                        ).padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text(
                            "VIP", fontSize = 9.5.sp, lineHeight = 12.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink2,
                        )
                    }
                }
                // 红心收藏（访客模式隐藏，避免暴露/误改收藏）
                if (!guestMode) Box(
                    Modifier.size(48.dp)
                        .flymeClickable(if (isFav) "取消收藏" else "收藏") {
                            val added = vm.store.toggleFavorite(track)
                            if (added) vm.toast("已收藏")
                            else vm.toastWithAction("已取消收藏", "撤销") {
                                vm.store.toggleFavorite(track)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (isFav) Icons.Filled.Favorite
                        else Icons.Outlined.FavoriteBorder,
                        null,
                        tint = if (isFav) Color(0xFFE5484D) else c.ink,
                        modifier = Modifier.size(22.dp),
                    )
                }
                // 播放/暂停三角（图样式实心；进度环绕封面，见下方）
                Box(
                    Modifier.size(48.dp)
                        .flymeClickable(if (state.isPlaying) "暂停" else "播放") {
                            vm.player.togglePlay()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (state.isPlaying) Icons.Filled.Pause
                        else Icons.Filled.PlayArrow,
                        null, tint = c.ink, modifier = Modifier.size(25.dp),
                    )
                }
                // 最右边：播放队列
                Box(
                    Modifier.size(48.dp)
                        .flymeClickable("播放队列，共 ${state.queue.size} 首") { onQueue() },
                    contentAlignment = Alignment.Center,
                ) {
                    FineIcon(FineGlyph.Queue, c.ink, Modifier.size(22.dp))
                }
            }
            AnimatedVisibility(
                visible = morphExpanded,
                enter = fadeIn(FlymeMotion.tweenFast(morphMotion)),
                exit = fadeOut(FlymeMotion.tweenMicro(morphMotion)),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 74.dp, end = 16.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        val next = state.queue.getOrNull(state.currentIndex + 1)
                        Text(
                            if (next != null) "下一首 · ${next.name}" else "队列里没有下一首",
                            style = FlymeType.caption, color = c.ink2,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "长按收起",
                            style = FlymeType.micro, color = c.ink3,
                        )
                    }
                }
            }
          }
        }
        // 方形大圆角封面，略向上探出条身（图样式），带柔影；
        // 外绕一圈播放进度环：底环发丝色 + 取色纯色进度（圆角端点），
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
                .size(60.dp)
                .graphicsLayer { alpha = coverAlpha?.value ?: 1f },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .onGloballyPositioned { coords ->
                        onCoverBounds?.invoke(
                            Rect(
                                offset = coords.positionInRoot(),
                                size = Size(
                                    coords.size.width.toFloat(),
                                    coords.size.height.toFloat(),
                                ),
                            )
                        )
                    }
                    .shadow(
                        3.dp, RoundedCornerShape(FlymeTokens.radiusCover),
                        ambientColor = Color(0x1F111114), spotColor = Color(0x1F111114),
                    ).clip(RoundedCornerShape(FlymeTokens.radiusCover)),
            ) {
                CoverImage(state.coverUrl.ifBlank { track.coverUrl }, track.name, 52, 12)
            }
            Canvas(Modifier.fillMaxSize()) {
                val strokePx = 2.2.dp.toPx()
                val inset = strokePx / 2f + 0.5.dp.toPx()
                val rectSize = Size(size.width - inset * 2, size.height - inset * 2)
                val corner = CornerRadius(15.dp.toPx(), 15.dp.toPx())
                // 底环
                drawRoundRect(
                    color = c.ink.copy(alpha = if (c.dark) 0.18f else 0.10f),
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
                        color = palette.accent,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                }
            }
        }
    }
}


/**
 * 迷你播放器 → 播放页封面飞入（共享元素降级实现，重做版）。
 *
 * 旧版三宗罪（真机「中间闪一下专辑封面」）：
 * 1. 落点是估算值（屏高 36%、屏宽 62%），与真唱片中心封面（圆形、
 *    盘径 52%）位置尺寸都对不上，克隆淡出时真封面在别处显形；
 * 2. 克隆图走 CoverImage，尺寸动画中途跨过 160/360/720 分桶，
 *    请求重建 + 150ms crossfade，飞行中段闪一次；
 * 3. 真封面全程可见、整页还在 slide+scale，双显错位。
 *
 * 现做法：起落点用两端实测 bounds 插值；克隆图固定 720 桶、
 * 禁 crossfade、与唱片封面同缓存键；真封面飞行中隐藏（见
 * discCoverAlpha），克隆末段（0.84→1）已与真封面同位同尺寸
 * 且圆角 morph 成圆，与真封面交叉淡化；起段克隆与迷你封面
 * 完全重合、alpha 恒 1 出现/消失均不可见。关闭时同一进度反向。
 * 不拦截触摸，纯视觉层。
 */
@Composable
private fun BoxScope.CoverFlyOverlay(
    vm: AppViewModel,
    fly: State<Float>,
    miniBounds: Rect?,
    discBounds: Rect?,
    discRotation: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
) {
    val t = fly.value
    if (t <= 0.001f || t >= 0.999f) return
    val state by vm.player.state.collectAsState()
    val track = state.current ?: return
    val coverUrl = state.coverUrl.ifBlank { track.coverUrl }
    val ctx = LocalContext.current
    // 固定分桶 + 禁 crossfade：飞行中请求恒定，绝不重载闪烁；
    // 缓存键与唱片中心封面（720 桶）一致，落点交叉淡化同图同像素
    val request = remember(coverUrl) {
        if (coverUrl.isBlank()) null else ImageRequest.Builder(ctx)
            .data(coverUrl)
            .size(720)
            .memoryCacheKey("$coverUrl@720")
            .diskCacheKey(coverUrl)
            .crossfade(false)
            .build()
    }
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = maxWidth.value
        val h = maxHeight.value
        // 实测 bounds（px）→ dp；未测到时用估算兜底（首次打开唱片
        // 尚未组合，测到后落点自动修正，修正量随 t 渐入不跳变）
        fun Rect.toDpRect(): FloatArray = with(density) {
            floatArrayOf(left.toDp().value, top.toDp().value, width.toDp().value)
        }
        // 旧 bounds 清理兜底：旋转/分屏后过期 bounds 中心可能落到
        // 当前窗口外或尺寸离谱，校验不过就回落估算位，不错位飞行
        fun Rect?.validDpRect(): FloatArray? {
            val r = this?.toDpRect() ?: return null
            val cx = r[0] + r[2] / 2f; val cy = r[1] + r[2] / 2f
            return if (r[2] > 0f && r[2] <= minOf(w, h) * 0.9f &&
                cx in 0f..w && cy in 0f..h
            ) r else null
        }
        val start = miniBounds.validDpRect()
            ?: floatArrayOf(24f, h - 145f, 52f)
        val endSizeFallback = minOf(w * 0.40f, 190f)
        val end = discBounds.validDpRect()
            ?: floatArrayOf((w - endSizeFallback) / 2f, h * 0.34f - endSizeFallback / 2f, endSizeFallback)
        val left = start[0] + (end[0] - start[0]) * t
        val top = start[1] + (end[1] - start[1]) * t
        val size = start[2] + (end[2] - start[2]) * t
        // 圆角：迷你封面 12dp → 末段 morph 成圆（与中心封面 CircleShape 重合）
        val morph = ((t - 0.55f) / 0.45f).coerceIn(0f, 1f)
        val morphEased = morph * morph * (3f - 2f * morph)
        val radius = 12f + (size / 2f - 12f) * morphEased
        // alpha：全程不透明，只在落点重合的末段与真封面交叉淡化
        val alpha = if (t > 0.84f) (1f - t) / 0.16f else 1f
        Box(
            Modifier
                .offset(x = left.dp, y = top.dp)
                .size(size.dp)
                .graphicsLayer {
                    this.alpha = alpha.coerceIn(0f, 1f)
                    // 转角对齐：飞行后段转到真封面当前角度（取
                    // [-180,180] 等效角走最短弧），落点不跳角；
                    // 关闭反向时随 morph 退回正向与迷你封面重合
                    val discAngle = ((discRotation.value + 180f) % 360f + 360f) % 360f - 180f
                    rotationZ = discAngle * morphEased
                }
                .shadow(
                    10.dp, RoundedCornerShape(radius.dp),
                    ambientColor = Color(0x24111114),
                    spotColor = Color(0x24111114),
                )
                .clip(RoundedCornerShape(radius.dp))
                .background(Color(0xFF2A2A30)),
            contentAlignment = Alignment.Center,
        ) {
            if (request != null) {
                AsyncImage(
                    request, null, Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Text(
                    track.name.take(1).ifBlank { "♪" },
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = (size * 0.42f).sp, lineHeight = (size * 0.55f).sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
