package com.xthlove.flymemusic.widget

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.os.Bundle
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.xthlove.flymemusic.R
import org.json.JSONObject

/**
 * 媒体通知装饰层：委托 Media3 默认通知（播放控制/锁屏/耳机线控
 * 全部标准通道），只做两件尽力而为的事：
 *
 * 1. 锁屏歌词：把通知第二行换成当前歌词行、歌手移到 subText。
 *    歌词行变化时经 [NowPlayingBridge.notificationRefresher] 主动
 *    刷新通知。锁屏上最终怎么排版由系统决定（部分 ROM 只显示
 *    标题+歌手），这里保证数据真实送达，不保证每台机器都露出来。
 *
 * 2. HyperOS 焦点通知 / 超级岛：按小米公开规范往 extras 写
 *    miui.focus.param（param_v2）+ miui.focus.pics/actions。
 *    限制必须说清：正式上岛要小米开发者账号、上架应用、场景预审
 *    与白名单（见小米超级岛开发指南），本 App 未走该流程，未获
 *    焦点通知权限时系统会忽略这些 extras、退化为普通媒体通知
 *    （filterWhenNoPermission=false 已设置）。所以这里是
 *    「规范就绪、等权限」，不是已支持超级岛。媒体播放状态本身
 *    走标准 MediaSession 通知，这是系统识别播放的正规通道。
 */
class LyricNotificationProvider(
    private val context: Context,
) : MediaNotification.Provider {

    private val delegate = DefaultMediaNotificationProvider(context).apply {
        setSmallIcon(R.drawable.ic_stat_music)
    }

    @Volatile private var lastSession: MediaSession? = null
    @Volatile private var lastCustomLayout: ImmutableList<CommandButton>? = null
    @Volatile private var lastActionFactory: MediaNotification.ActionFactory? = null
    @Volatile private var lastCallback: MediaNotification.Provider.Callback? = null
    private var focusSequence = 0L

    init {
        NowPlayingBridge.notificationRefresher = { refresh() }
    }

    override fun createNotification(
        session: MediaSession,
        customLayout: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        callback: MediaNotification.Provider.Callback,
    ): MediaNotification {
        lastSession = session
        lastCustomLayout = customLayout
        lastActionFactory = actionFactory
        lastCallback = callback
        // 委托方封面异步加载完会经 callback 再发一版通知，
        // 包装 callback 保证那一版同样带歌词行与焦点 extras
        val wrapped = object : MediaNotification.Provider.Callback {
            override fun onNotificationChanged(notification: MediaNotification) {
                callback.onNotificationChanged(decorate(session, notification))
            }
        }
        val base = delegate.createNotification(session, customLayout, actionFactory, wrapped)
        return decorate(session, base)
    }

    /**
     * 只改通知 extras（android.text / android.subText + 焦点参数），
     * 不重建通知：NotificationCompat.Builder(context, notification)
     * 识别不了 MediaStyle 模板，重建会丢媒体控制样式。
     */
    private fun decorate(
        session: MediaSession,
        base: MediaNotification,
    ): MediaNotification {
        val snap = NowPlayingBridge.snapshot ?: return base
        // 快照与会话当前曲对不上（切歌瞬间）时不装饰，防歌词串歌
        val mediaId = try {
            session.player.currentMediaItem?.mediaId
        } catch (e: Exception) {
            null
        }
        if (mediaId != null &&
            com.xthlove.flymemusic.player.QueueMapping
                .trackKeyOfMediaId(mediaId) != snap.trackKey) return base
        return try {
            val lyric = snap.lyricLine.trim()
            if (lyric.isNotBlank()) {
                base.notification.extras.putCharSequence(
                    Notification.EXTRA_TEXT, lyric,
                )
                base.notification.extras.putCharSequence(
                    Notification.EXTRA_SUB_TEXT, snap.artist,
                )
            }
            if (NowPlayingBridge.isXiaomiFamily()) {
                injectFocusExtras(base.notification, snap, lyric)
            }
            base
        } catch (e: Exception) {
            base
        }
    }

    override fun handleCustomCommand(
        session: MediaSession,
        action: String,
        extras: Bundle,
    ): Boolean = delegate.handleCustomCommand(session, action, extras)

    /** 歌词行变化时重发通知（复用上次的会话与按钮工厂）。 */
    private fun refresh() {
        val session = lastSession ?: return
        val layout = lastCustomLayout ?: return
        val factory = lastActionFactory ?: return
        val callback = lastCallback ?: return
        try {
            callback.onNotificationChanged(
                createNotification(session, layout, factory, callback)
            )
        } catch (e: Exception) { /* 服务已销毁等，静默 */ }
    }

    /**
     * 小米焦点通知 / 超级岛参数（param_v2）。结构按小米开发指南与
     * 阿里云 EMAS 超级岛指南的公开示例；未获权限时系统忽略。
     */
    private fun injectFocusExtras(
        notification: Notification,
        snap: NowPlayingSnapshot,
        lyric: String,
    ) {
        try {
            focusSequence++
            val content = lyric.ifBlank { snap.artist }
            val param = JSONObject().put(
                "param_v2", JSONObject()
                    .put("protocol", 1)
                    .put("business", "music")
                    .put("enableFloat", false)
                    .put("islandFirstFloat", false)
                    .put("updatable", true)
                    .put("reopen", "reopen")
                    .put("filterWhenNoPermission", false)
                    .put("sequence", focusSequence)
                    .put("ticker", snap.title)
                    .put("tickerPic", "miui.focus.pic_ticker")
                    .put("aodTitle", snap.title)
                    .put("aodPic", "miui.focus.pic_aod")
                    .put(
                        "param_island", JSONObject()
                            .put("islandProperty", 1)
                            .put(
                                "bigIslandArea", JSONObject()
                                    .put(
                                        "imageTextInfoLeft", JSONObject()
                                            .put("type", 1)
                                            .put(
                                                "picInfo", JSONObject()
                                                    .put("type", 1)
                                                    .put("pic", "miui.focus.pic_cover"),
                                            )
                                            .put(
                                                "textInfo", JSONObject()
                                                    .put("frontTitle", snap.artist)
                                                    .put("title", snap.title)
                                                    .put("content", content)
                                                    .put("useHighLight", false),
                                            ),
                                    )
                                    .put(
                                        "picInfo", JSONObject()
                                            .put("type", 1)
                                            .put("pic", "miui.focus.pic_cover"),
                                    ),
                            )
                            .put(
                                "smallIslandArea", JSONObject()
                                    .put(
                                        "picInfo", JSONObject()
                                            .put("type", 1)
                                            .put("pic", "miui.focus.pic_cover"),
                                    ),
                            )
                            .put(
                                "shareData", JSONObject()
                                    .put("title", "${snap.title} - ${snap.artist}"),
                            ),
                    )
                    .put(
                        "baseInfo", JSONObject()
                            .put("type", 2)
                            .put("title", snap.title)
                            .put("content", content)
                            .put("colorTitle", "#1A9E6F"),
                    )
                    .put(
                        "hintInfo", JSONObject()
                            .put("type", 1)
                            .put("title", if (snap.isPlaying) "暂停" else "播放")
                            .put(
                                "actionInfo", JSONObject()
                                    .put("action", "miui.focus.action_toggle"),
                            ),
                    ),
            )

            val icon = coverIcon(snap)
            val pics = Bundle().apply {
                putParcelable("miui.focus.pic_ticker", icon)
                putParcelable("miui.focus.pic_aod", icon)
                putParcelable("miui.focus.pic_cover", icon)
            }
            val toggleIntent = PendingIntent.getBroadcast(
                context, 201,
                Intent(context, MusicWidgetProvider::class.java)
                    .setAction(MusicWidgetProvider.ACTION_TOGGLE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val toggleAction = Notification.Action.Builder(
                Icon.createWithResource(context, R.drawable.ic_stat_music),
                if (snap.isPlaying) "暂停" else "播放",
                toggleIntent,
            ).build()
            val actions = Bundle().apply {
                putParcelable("miui.focus.action_toggle", toggleAction)
            }

            notification.extras.putString("miui.focus.param", param.toString())
            notification.extras.putBundle("miui.focus.pics", pics)
            notification.extras.putBundle("miui.focus.actions", actions)
        } catch (e: Exception) {
            // extras 注入失败不影响普通媒体通知
        }
    }

    /** 岛图优先用已缓存的封面位图，没有则用 App 音乐图标。 */
    private fun coverIcon(snap: NowPlayingSnapshot): Icon {
        try {
            if (snap.coverUrl.startsWith("http")) {
                val cache = NowPlayingBridge.coverCacheFile(context, snap.coverUrl)
                if (cache.exists() && cache.length() > 0) {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                    val bitmap = BitmapFactory.decodeFile(cache.path, opts)
                    if (bitmap != null) return Icon.createWithBitmap(bitmap)
                }
            }
        } catch (e: Exception) { /* 回退图标 */ }
        return Icon.createWithResource(context, R.drawable.ic_stat_music)
    }
}
