package com.xthlove.flymemusic.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xthlove.flymemusic.data.*
import com.xthlove.flymemusic.player.PlayerController
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Tabs : Screen
    data class PlaylistDetail(val summary: PlaylistSummary) : Screen
    data class UserPlaylistDetail(val id: String) : Screen
    data class AlbumDetail(val id: String) : Screen
    data class ArtistDetail(val id: String, val name: String = "") : Screen
    data object Charts : Screen
    data object PlaylistSquare : Screen
    data object LocalMusic : Screen
    data object Downloads : Screen
    data object History : Screen
    data object Favorites : Screen
    data object Settings : Screen
    data object Account : Screen
    data object ThemeStyles : Screen
    data object ThemeStudio : Screen
    data object Storage : Screen
    data object Ai : Screen
    data object Migration : Screen
    data object About : Screen
    data object Consent : Screen
    data object Privacy : Screen
    data object Terms : Screen
    data object Licenses : Screen
    data object PermissionsData : Screen
    data object Faq : Screen
    data object Credits : Screen
    data object PhotoMusic : Screen
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val store = Store(app)
    val gd = GdApi(store)
    /** 自有 go-music-api 服务器（设置页测试连接用；分发在 GdApi 内部）。 */
    val goMusic = GoMusicApi(store)
    val netease = NeteaseApi()
    /** 账号与云同步（0.4.0）：邮箱验证码登录 + 收藏/歌单/统计/设置同步。 */
    val account = AccountSyncManager(app, store)
    val player = PlayerController(app, store, gd)
    /** AI 音乐管家引擎（对话/工具/AI DJ），入口页与播放页 chip 共用同一实例。 */
    val ai by lazy { com.xthlove.flymemusic.ai.AiEngine(this) }

    init {
        // 同意门禁：未同意当前版同意书前，不初始化内嵌 Go 服务、
        // 不初始化 AI 引擎（其 init 会探活云端 AI 通道）。
        // 已同意的老用户立即初始化；首次/重签用户点「同意并进入」
        // 写 consentVersion 后 settingsVersion 变化，这里随即补初始化，
        // 无需重启 App。CONSENT_VERSION 见 ui/ConsentPage.kt。
        viewModelScope.launch {
            var initialized = false
            store.settingsVersion.collect {
                if (!initialized && store.consentVersion >= CONSENT_VERSION) {
                    initialized = true
                    // 内嵌本地 Go 服务不再启动常驻（无鉴权、回环可
                    // 探测）：只登记 Context，真正用本地音源时按需
                    // 拉起，闲置自动停机（见 LocalGoServer）
                    LocalGoServer.registerContext(app)
                    // 提前初始化 AI 引擎：AI DJ 开关持久化后冷启动也要能续播
                    launch { ai }
                    // 账号自动同步（已登录才联网；未登录零请求）
                    account.startAuto()
                }
            }
        }
        // 冷启动挂载：副歌循环/每首音量记忆/足迹自动记录
        runCatching {
            val b3 = com.xthlove.flymemusic.data.Batch3BStore.get(app)
            com.xthlove.flymemusic.player.ChorusLoopEngine.attach(player, b3)
            com.xthlove.flymemusic.player.TrackVolumeEngine.attach(player, b3)
            com.xthlove.flymemusic.data.FootprintEngine.attach(app, player, b3)
        }
        // 播客/有声书断点续播记录（离开播客页也照常记）
        runCatching { PodcastProgressTracker.attach(this) }
    }

    private val _screen = MutableStateFlow<Screen>(Screen.Tabs)
    val screen: StateFlow<Screen> = _screen
    private val backStack = mutableListOf<Screen>()

    /**
     * 导航深度（返回栈大小）：AppRoot 转场靠它判方向——
     * 变深=详情右滑入，变浅=返回反向滑出。
     */
    private val _navDepth = MutableStateFlow(0)
    val navDepth: StateFlow<Int> = _navDepth

    private val _tab = MutableStateFlow(0) // 0发现 1曲库 2统计 3我的
    val tab: StateFlow<Int> = _tab

    /**
     * 重按当前 Tab 事件（无回放）：当前 Tab 页收到后滚回顶部。
     * 用 SharedFlow 而非计数 StateFlow，切 Tab 进入页面时不会
     * 因为旧计数误触发回顶。
     */
    private val _tabReselect = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
    )
    val tabReselect: SharedFlow<Unit> = _tabReselect

    /** 系统功能首次确认请求（AppRoot 的 SystemGateHost 统一弹窗）。 */
    val systemGateRequest = MutableStateFlow<SystemGateRequest?>(null)

    /**
     * Toast 队列（单一上屏边界）：所有提示先经 humanizeUserMessage 翻成人话，
     * 原文只进诊断日志；队列逐条展示不互相覆盖，同文案去重，
     * 停留时长按长度算（带动作的最少 5 秒，方便点撤销/重试）。
     */
    data class ToastItem(
        val id: Long,
        val text: String,
        val actionLabel: String? = null,
        val action: (() -> Unit)? = null,
    ) {
        val durationMs: Long
            get() = maxOf(
                if (actionLabel != null) 5_000L else 0L,
                (1_800L + text.length * 90L).coerceIn(2_200L, 6_000L),
            )
    }

    private val _toastQueue = MutableStateFlow<List<ToastItem>>(emptyList())
    /** 当前展示的 toast（队首）；AppRoot 按 durationMs 计时后调 dismissToast。 */
    val toastItem: StateFlow<ToastItem?> = _toastQueue
        .map { it.firstOrNull() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private var toastSeq = 0L

    fun toast(msg: String) = enqueueToast(msg, null, null)

    /** 带动作的 toast：删除类传「撤销」，失败类传「重试」，权限类传「去系统设置」。 */
    fun toastWithAction(msg: String, actionLabel: String, action: () -> Unit) =
        enqueueToast(msg, actionLabel, action)

    private fun enqueueToast(msg: String, actionLabel: String?, action: (() -> Unit)?) {
        val shown = humanizeUserMessage(msg)
        if (shown != msg.trim()) {
            val app = getApplication<Application>()
            viewModelScope.launch {
                withContext(Dispatchers.IO) { DiagnosticLog.append(app, msg, shown) }
            }
        }
        val queue = _toastQueue.value
        // 同文案已在队首/队列中：不重复排队（连点收藏等场景防刷屏）
        if (queue.any { it.text == shown && it.actionLabel == actionLabel }) return
        val item = ToastItem(++toastSeq, shown, actionLabel, action)
        // 队列封顶 5 条：超出的丢最旧的无动作项，带撤销的优先保留
        var next = queue + item
        while (next.size > 5) {
            val drop = next.indexOfFirst { it.actionLabel == null }
                .takeIf { it >= 0 } ?: 0
            next = next.toMutableList().also { it.removeAt(drop) }
        }
        _toastQueue.value = next
    }

    fun dismissToast(id: Long) {
        _toastQueue.value = _toastQueue.value.filter { it.id != id }
    }

    /** 兼容旧调用：清掉当前展示的一条。 */
    fun clearToast() {
        _toastQueue.value = _toastQueue.value.drop(1)
    }

    // 封面缓存：trackKey -> url；inFlight 防同一行重组时重复发请求
    private val coverCache = mutableMapOf<String, String>()
    private val coverInFlight = mutableSetOf<String>()
    private val _coverVersion = MutableStateFlow(0)
    val coverVersion: StateFlow<Int> = _coverVersion

    /** 批量补封面后把结果塞进缓存，其他页面同曲直接命中。 */
    fun rememberCover(track: Track) {
        if (track.coverUrl.isNotBlank() && coverCache[track.key] != track.coverUrl) {
            coverCache[track.key] = track.coverUrl
            _coverVersion.value += 1
        }
    }

    fun coverOf(track: Track): String {
        if (track.coverUrl.isNotBlank()) return track.coverUrl
        coverCache[track.key]?.let { return it }
        if (track.picId.isNotBlank() && track.source in listOf("netease", "joox") &&
            coverInFlight.add(track.key)
        ) {
            viewModelScope.launch {
                try {
                    gd.picUrl(track, 300)?.let {
                        coverCache[track.key] = it; _coverVersion.value += 1
                    }
                } catch (e: Exception) { /* 封面失败用取色渐变占位 */ }
                finally { coverInFlight.remove(track.key) }
            }
        }
        return ""
    }

    fun navigate(screen: Screen) {
        // 访客模式守卫：收藏/历史/账号/隐私与语言设置页不可达
        // （入口隐藏之外再加一层，深链/功能搜索也进不去）；
        // 统计 Tab 在 AppRoot 换占位页，不走 navigate。
        if (store.guestMode && screen in GUEST_BLOCKED_SCREENS) {
            toast("访客模式下已隐藏，退出访客后恢复")
            return
        }
        // 防重复入栈：已在该页时连点入口/双击不再叠一层相同页面，
        // 返回时不会出现「退一层还是同一页」
        if (_screen.value == screen) return
        backStack.add(_screen.value)
        // 栈深封顶：歌手→专辑→歌手式循环跳转不无限堆栈，
        // 超限丢最旧一层（根部 Tabs 尽量保留在栈底）
        while (backStack.size > 32) {
            val drop = backStack.indexOfFirst { it != Screen.Tabs }
                .takeIf { it >= 0 } ?: 0
            backStack.removeAt(drop)
        }
        _screen.value = screen
        _navDepth.value = backStack.size
    }
    fun back(): Boolean {
        if (backStack.isEmpty()) return false
        _screen.value = backStack.removeAt(backStack.lastIndex)
        _navDepth.value = backStack.size
        return true
    }
    /** 设置页搜索种子：功能搜索点设置行时写入，设置页消费后按行过滤。 */
    val settingsSeed = MutableStateFlow<String?>(null)

    fun openSettingsAt(query: String) {
        settingsSeed.value = query
        navigate(Screen.Settings)
    }

    fun setTab(i: Int) {
        // 已在该 Tab 且在 Tab 根页：视为重按，通知页面滚回顶部
        if (i == _tab.value && _screen.value == Screen.Tabs) {
            _tabReselect.tryEmit(Unit)
            return
        }
        _tab.value = i
        if (_screen.value != Screen.Tabs) {
            backStack.clear(); _screen.value = Screen.Tabs
            _navDepth.value = 0
        }
    }

    /**
     * 曲库搜索聚焦请求（发现页点搜索时写入，曲库消费后清零）：
     * 用计数而非布尔，重复点搜索也能再次聚焦；消费清零保证之后
     * 手动切到曲库不会误弹键盘。
     */
    val librarySearchFocusRequest = MutableStateFlow(0)

    /** 切到曲库并让搜索框自动聚焦弹键盘（发现页搜索入口）。 */
    fun openLibrarySearch() {
        librarySearchFocusRequest.value += 1
        setTab(1)
    }

    init { player.connect() }
}


/** 访客模式下禁止导航到的页面（收藏/历史/账号/隐私设置）。 */
private val GUEST_BLOCKED_SCREENS: Set<Screen> = setOf(
    Screen.Favorites, Screen.History, Screen.Account, PrivacyLockScreen,
)
