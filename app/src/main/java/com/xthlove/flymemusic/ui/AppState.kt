package com.xthlove.flymemusic.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xthlove.flymemusic.data.*
import com.xthlove.flymemusic.player.PlayerController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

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
    val player = PlayerController(app, store, gd)
    /** AI 音乐管家引擎（对话/工具/AI DJ），入口页与播放页 chip 共用同一实例。 */
    val ai by lazy { com.xthlove.flymemusic.ai.AiEngine(this) }

    init {
        // 拉起内嵌本地 Go 音乐服务（127.0.0.1，失败静默走回落链）
        viewModelScope.launch { LocalGoServer.ensureStarted(app) }
        // 提前初始化 AI 引擎：AI DJ 开关持久化后冷启动也要能续播
        viewModelScope.launch { ai }
        // 冷启动挂载：副歌循环/每首音量记忆/足迹自动记录
        runCatching {
            val b3 = com.xthlove.flymemusic.data.Batch3BStore.get(app)
            com.xthlove.flymemusic.player.ChorusLoopEngine.attach(player, b3)
            com.xthlove.flymemusic.player.TrackVolumeEngine.attach(player, b3)
            com.xthlove.flymemusic.data.FootprintEngine.attach(app, player, b3)
        }
    }

    private val _screen = MutableStateFlow<Screen>(Screen.Tabs)
    val screen: StateFlow<Screen> = _screen
    private val backStack = mutableListOf<Screen>()

    private val _tab = MutableStateFlow(0) // 0发现 1曲库 2统计 3我的
    val tab: StateFlow<Int> = _tab

    /** 系统功能首次确认请求（AppRoot 的 SystemGateHost 统一弹窗）。 */
    val systemGateRequest = MutableStateFlow<SystemGateRequest?>(null)

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast
    fun toast(msg: String) { _toast.value = msg }
    fun clearToast() { _toast.value = null }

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
        backStack.add(_screen.value)
        _screen.value = screen
    }
    fun back(): Boolean {
        if (backStack.isEmpty()) return false
        _screen.value = backStack.removeAt(backStack.lastIndex)
        return true
    }
    fun setTab(i: Int) {
        _tab.value = i
        if (_screen.value != Screen.Tabs) {
            backStack.clear(); _screen.value = Screen.Tabs
        }
    }

    init { player.connect() }
}
