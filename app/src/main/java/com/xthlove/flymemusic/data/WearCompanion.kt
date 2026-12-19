package com.xthlove.flymemusic.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Wear OS 伴侣（手机端）数据层接口骨架。
 *
 * 现状如实说明（2026-12-18）：
 * - 本工程还没有 Wear OS 手表端 App（没有 wear 模块），
 *   也没有引入 play-services-wearable 依赖；
 * - 因此手机端暂时无法通过 Wearable Data Layer 把歌名/队列
 *   推到手表，也收不到手表发来的自定义指令；
 * - 现在手表能用的只有系统自带的媒体控制：手机播放时，
 *   Wear OS 的媒体控件会经 MediaSession 显示当前歌曲并能
 *   播放/暂停/切歌/调音量（本 App 的 PlaybackService 已是
 *   MediaLibrarySession，这是系统行为，不需要手表端 App）。
 *
 * 本文件只定义将来接 Data Layer 时的协议与接口，不假装已连接：
 * [WearDataLayer.isAvailable] 恒为 false，页面据此明示状态。
 *
 * 将来真正接入的步骤（需手表端 App 配合，单做手机端不够）：
 * 1. 新建 wear 模块（同包名 com.xthlove.flymemusic，
 *    applicationId 相同、签名相同，Wear OS 才认是同一应用）；
 * 2. 手机与手表两端都加 play-services-wearable 依赖；
 * 3. 手机端实现 [WearDataLayer]：用 PutDataMapRequest 把
 *    [WearNowPlaying] 写到 [PATH_NOW_PLAYING]（DataClient，
 *    带时间戳防旧数据覆盖），队列写 [PATH_QUEUE]；
 * 4. 手机端注册 WearableListenerService 监听
 *    [PATH_COMMAND] 的 MessageClient 消息，解析为
 *    [WearCommand] 后转交 PlayerController；
 * 5. 手表端读 DataItem 显示、发 Message 下指令；
 *    两端协议字段以本文件为准，不另起一套。
 * 在第 1 步完成前，任何「已连接手表」的展示都是假的，不做。
 */

/** Data Layer 路径（将来两端共用，先定死避免手表端返工）。 */
object WearPaths {
    const val NOW_PLAYING = "/flyme/now-playing"
    const val QUEUE = "/flyme/queue"
    const val COMMAND = "/flyme/command"
    const val CAPABILITY = "flyme_music_wear_companion"
}

/** 推给手表的正在播放快照（字段与 NowPlayingBridge 快照对齐）。 */
data class WearNowPlaying(
    val trackKey: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val lyricLine: String,
    /** 快照生成时间（epoch ms），手表端据此丢弃过期数据。 */
    val updatedAtMs: Long,
)

/** 队列条目（只带手表列表展示需要的字段，不带音源私有 extra）。 */
data class WearQueueItem(
    val trackKey: String,
    val title: String,
    val artist: String,
    val isCurrent: Boolean,
)

/** 手表发给手机的指令（将来经 MessageClient 到达）。 */
sealed interface WearCommand {
    data object TogglePlay : WearCommand
    data object Next : WearCommand
    data object Previous : WearCommand
    data class PlayQueueIndex(val index: Int) : WearCommand
    /** 音量 0..1（相对媒体音量上限）。 */
    data class SetVolume(val fraction: Float) : WearCommand
    data class SeekTo(val positionMs: Long) : WearCommand
}

/**
 * 数据层抽象：页面与播放逻辑只依赖此接口。
 * 真实现需要 play-services-wearable + 手表端 App，见文件头步骤。
 */
interface WearDataLayer {
    /** Data Layer 是否可用（依赖已引入且有已配对节点时才为 true）。 */
    val isAvailable: Boolean

    /** 不可用原因（给页面明示，不让用户猜）；可用时为空。 */
    val unavailableReason: String

    /** 推送正在播放快照；不可用时返回 false，不抛异常、不假装成功。 */
    suspend fun publishNowPlaying(snapshot: WearNowPlaying): Boolean

    /** 推送队列；不可用时返回 false。 */
    suspend fun publishQueue(items: List<WearQueueItem>): Boolean

    /** 手表指令流；不可用时为空流（永远不发射，不伪造指令）。 */
    fun commands(): Flow<WearCommand>
}

/**
 * 当前唯一实现：未接入。
 * 等 wear 模块与依赖就绪后，用真实现替换 [WearCompanion.dataLayer]，
 * 页面代码不用改（它只读 isAvailable / unavailableReason）。
 */
object UnavailableWearDataLayer : WearDataLayer {
    override val isAvailable: Boolean = false
    override val unavailableReason: String =
        "还没有 Wear OS 手表端 App，手机与手表之间的数据通道未建立。" +
            "现在手表只能用系统媒体控件（播放时自动出现）；" +
            "歌词、队列等自定义内容要等手表端 App 做好后才能同步。"
    override suspend fun publishNowPlaying(snapshot: WearNowPlaying): Boolean = false
    override suspend fun publishQueue(items: List<WearQueueItem>): Boolean = false
    override fun commands(): Flow<WearCommand> = emptyFlow()
}

object WearCompanion {
    /** 当前数据层实现（将来替换为真实现时只改这一处）。 */
    val dataLayer: WearDataLayer = UnavailableWearDataLayer
}
