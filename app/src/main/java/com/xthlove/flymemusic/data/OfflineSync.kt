package com.xthlove.flymemusic.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * 整歌单离线同步：在已有 DownloadManager（队列/断点续传/仅 WiFi/
 * 公共目录副本）之上加一层「选歌单 → 持续补齐」。
 *
 * 口径：
 * - 同步对象 = 收藏（特殊 id [FAVORITES_ID]）+ 勾选的自建歌单；
 *   歌单新增歌曲后，下次同步（进下载页/回 WiFi/手动点）自动补进
 *   队列，已下载/已排队的由 DownloadManager.enqueue 内部跳过；
 * - 「仅 WiFi 同步」开启时：非 WiFi 不入队（等回 WiFi 自动补），
 *   且开启瞬间把 DownloadManager 的全局仅 WiFi 一并打开——下载器
 *   没有逐条网络策略，不这样做的话入队后切移动网仍会走流量；
 *   UI 明说这一联动，关掉同步开关不会反向关全局设置；
 * - 空间预估按 时长×码率 估（无损档按约 900kbps 估，实际以音源
 *   返回文件为准）；时长未知的歌按 4 分钟估并单独计数标注；
 *   下载完成会同步一份到公共音乐目录，设备实际占用约为双份，
 *   预估同时给出含副本数字，不只报好看的那个。
 */

const val OFFLINE_SYNC_FAVORITES_ID = "favorites"

/** 勾选了离线同步的歌单 id 集合（含 [OFFLINE_SYNC_FAVORITES_ID]）。 */
var Store.offlineSyncPlaylistIds: Set<String>
    get() = getString("offlineSyncPlaylistIds", "")
        .split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet()
    set(v) = putString("offlineSyncPlaylistIds", v.joinToString(","))

/** 仅 WiFi 同步（默认开，防整歌单同步吃移动流量）。 */
var Store.offlineSyncWifiOnly: Boolean
    get() = getBoolean("offlineSyncWifiOnly", true)
    set(v) = putBoolean("offlineSyncWifiOnly", v)

object OfflineSync {

    data class Estimate(
        /** 还需要下载的在线歌曲数（去重后）。 */
        val toDownload: Int,
        val alreadyDone: Int,
        val alreadyQueued: Int,
        val localSkipped: Int,
        /** 时长未知、按 4 分钟估的歌曲数。 */
        val unknownDuration: Int,
        /** 私有目录预估字节（不含公共目录副本）。 */
        val bytesPrivate: Long,
    ) {
        /** 含公共目录副本的设备实际占用预估（约双份）。 */
        val bytesWithPublicCopy: Long get() = bytesPrivate * 2
    }

    /** 某码率档的预估 kbps：无损档（999）按约 900 估，其余按档位。 */
    fun estimateKbps(br: Int): Int = if (br >= 999) 900 else br.coerceAtLeast(64)

    /**
     * 预估一批歌还要占多少空间。已下载（同档或更高）与已在队列的
     * 不计入待下载；本地歌跳过。纯计算，不发请求。
     */
    fun estimate(
        tracks: List<Track>,
        br: Int,
        items: List<DownloadItem>,
    ): Estimate {
        val byKey = items.associateBy { it.key }
        var toDownload = 0
        var alreadyDone = 0
        var alreadyQueued = 0
        var localSkipped = 0
        var unknown = 0
        var bytes = 0L
        val kbps = estimateKbps(br)
        for (track in tracks.distinctBy { it.key }) {
            if (track.source == "local" ||
                (track.localUri.isNotBlank() && byKey[track.key] == null)
            ) {
                localSkipped++
                continue
            }
            val item = byKey[track.key]
            when {
                item == null || item.status == DownloadStatus.FAILED ||
                    item.status == DownloadStatus.PAUSED -> {
                    toDownload++
                    val seconds = if (track.durationMs > 0) {
                        track.durationMs / 1000.0
                    } else {
                        unknown++
                        240.0
                    }
                    bytes += (seconds * kbps * 1000 / 8).toLong()
                }
                item.status == DownloadStatus.DONE && item.br >= br ->
                    alreadyDone++
                item.status == DownloadStatus.DONE -> {
                    // 已下载但低于当前档：同步会触发升档重下，计入待下载
                    toDownload++
                    val seconds = if (track.durationMs > 0) {
                        track.durationMs / 1000.0
                    } else {
                        unknown++
                        240.0
                    }
                    bytes += (seconds * kbps * 1000 / 8).toLong()
                }
                else -> alreadyQueued++
            }
        }
        return Estimate(
            toDownload, alreadyDone, alreadyQueued, localSkipped,
            unknown, bytes,
        )
    }

    /** 当前勾选歌单的全部歌曲（收藏 + 自建歌单，去重保序）。 */
    fun syncTracks(store: Store): List<Track> {
        val ids = store.offlineSyncPlaylistIds
        if (ids.isEmpty()) return emptyList()
        val out = LinkedHashMap<String, Track>()
        if (OFFLINE_SYNC_FAVORITES_ID in ids) {
            store.favorites.value.forEach { out[it.key] = it }
        }
        store.userPlaylists.value
            .filter { it.id in ids }
            .forEach { playlist ->
                playlist.tracks.forEach { out[it.key] = it }
            }
        return out.values.toList()
    }

    data class SyncResult(
        val enqueued: EnqueueResult?,
        /** 因仅 WiFi 且当前非 WiFi 而推迟（未入队）。 */
        val deferredForWifi: Boolean,
        val trackCount: Int,
    )

    /**
     * 执行一次同步补齐。仅 WiFi 开且不在 WiFi 时直接推迟，
     * 不入队、不走流量；回 WiFi 后由网络回调/进页再次调用。
     */
    fun syncNow(context: Context, store: Store, gd: GdApi?): SyncResult {
        val tracks = syncTracks(store)
        if (tracks.isEmpty()) {
            return SyncResult(null, deferredForWifi = false, trackCount = 0)
        }
        if (store.offlineSyncWifiOnly &&
            !DownloadManager.isWifiNow(context)
        ) {
            return SyncResult(null, deferredForWifi = true, trackCount = tracks.size)
        }
        val result = DownloadManager.enqueue(context, tracks, gd)
        return SyncResult(result, deferredForWifi = false, trackCount = tracks.size)
    }

    /** 失败清单（下载页「失败重试」区与一键重试共用）。 */
    fun failedItems(items: List<DownloadItem>): List<DownloadItem> =
        items.filter { it.status == DownloadStatus.FAILED }

    /** 一键重试全部失败项，返回重试首数。 */
    fun retryAllFailed(context: Context, gd: GdApi?): Int {
        val failed = failedItems(DownloadManager.items.value)
        failed.forEach { DownloadManager.resume(context, it.key, gd) }
        return failed.size
    }

    /**
     * 注册「回到 WiFi」回调（整歌单同步自动补齐用）。
     * 返回注销函数；注册失败返回空操作注销，不抛异常。
     */
    fun registerWifiCallback(
        context: Context,
        onWifi: () -> Unit,
    ): () -> Unit {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return {}
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: Network,
                caps: NetworkCapabilities,
            ) {
                if ((caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                ) {
                    onWifi()
                }
            }
        }
        return try {
            cm.registerDefaultNetworkCallback(callback)
            val unregister: () -> Unit = {
                runCatching { cm.unregisterNetworkCallback(callback) }
            }
            unregister
        } catch (e: Exception) {
            {}
        }
    }
}
