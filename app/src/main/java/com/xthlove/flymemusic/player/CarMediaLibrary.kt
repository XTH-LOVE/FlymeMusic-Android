package com.xthlove.flymemusic.player

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.xthlove.flymemusic.data.ContentStore
import com.xthlove.flymemusic.data.DownloadManager
import com.xthlove.flymemusic.data.LocalPlayback
import com.xthlove.flymemusic.data.DownloadStatus
import com.xthlove.flymemusic.data.ExternalPrivacy
import com.xthlove.flymemusic.data.GdApi
import com.xthlove.flymemusic.data.NeteaseApi
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.dataSaver
import com.xthlove.flymemusic.data.isPrivatePlaylist
import com.xthlove.flymemusic.widget.NowPlayingBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 车机媒体库的 mediaId 编码（纯字符串逻辑，可单测）。
 *
 * 浏览树节点 id：[ROOT] / [RECOMMEND] / [FAVORITES] / [PLAYLISTS] /
 * [RECENTS] / [DOWNLOADS] / [LOCAL] / `user:<自建歌单id>` / `saved:<source>:<歌单id>` /
 * `adhoc:<token>`（小组件点播临时队列）/ `search:<token>`（语音搜索结果）。
 * 可播条目 id：`t|<节点id>|<队列下标>|<trackKey>`，下标 -1 = 播放全部、
 * -2 = 随机播放全部。这样车机点任意一首时能还原「整个队列 + 点的是
 * 第几首」，而不是只播孤零零一首（下一首/上一首才有意义）。
 */
object CarMediaIds {
    const val ROOT = "root"
    const val ROOT_RECENT = "root-recent"
    const val ROOT_SUGGESTED = "root-suggested"
    const val ROOT_OFFLINE = "root-offline"
    const val RECOMMEND = "recommend"
    const val FAVORITES = "favorites"
    const val PLAYLISTS = "playlists"
    const val RECENTS = "recents"
    const val DOWNLOADS = "downloads"
    const val LOCAL = "local"

    /**
     * LibraryParams → 根节点：车机按场景要不同的根（最近播放供
     * 恢复播放、离线根供无网浏览、推荐根供首页推荐位）。
     * 多个标志同时为真时按 recent > offline > suggested 取一
     * （与 Media3 官方示例的优先序一致）；全假/null 走普通根。
     */
    fun rootIdFor(
        isRecent: Boolean,
        isOffline: Boolean,
        isSuggested: Boolean,
    ): String = when {
        isRecent -> ROOT_RECENT
        isOffline -> ROOT_OFFLINE
        isSuggested -> ROOT_SUGGESTED
        else -> ROOT
    }

    const val INDEX_PLAY_ALL = -1
    const val INDEX_SHUFFLE_ALL = -2

    fun userNode(playlistId: String) = "user:$playlistId"
    fun savedNode(source: String, playlistId: String) = "saved:$source:$playlistId"
    fun adhocNode(token: String) = "adhoc:$token"
    fun searchNode(token: String) = "search:$token"

    fun encodeTrack(node: String, index: Int, trackKey: String): String =
        "t|$node|$index|$trackKey"

    data class ParsedTrack(val node: String, val index: Int, val trackKey: String)

    fun decodeTrack(mediaId: String): ParsedTrack? {
        if (!mediaId.startsWith("t|")) return null
        val parts = mediaId.split("|", limit = 4)
        if (parts.size < 4) return null
        val index = parts[2].toIntOrNull() ?: return null
        if (parts[1].isBlank()) return null
        return ParsedTrack(parts[1], index, parts[3])
    }

    /** Media3 分页：page 从 0 起，pageSize<=0 视为整表。 */
    fun <T> pageOf(list: List<T>, page: Int, pageSize: Int): List<T> {
        if (pageSize <= 0) return if (page <= 0) list else emptyList()
        val from = page.coerceAtLeast(0) * pageSize
        if (from >= list.size) return emptyList()
        return list.subList(from, minOf(list.size, from + pageSize))
    }

    /** 语音点歌 query 清洗：「播放周杰伦的晴天」→「周杰伦 晴天」。 */
    fun cleanVoiceQuery(raw: String): String {
        var q = raw.trim()
        val prefixes = listOf(
            "我想听", "我要听", "来一首", "放一首", "播一首", "播放一下",
            "播放", "放一下", "听一下", "play ",
        )
        for (p in prefixes) {
            if (q.lowercase().startsWith(p)) {
                q = q.substring(p.length).trim()
                break
            }
        }
        // 「歌手 的 歌名」→ 空格分隔，搜索引擎对「的」不友好；
        // 只处理恰好一个「的」且两侧都非空的情况，避免误伤歌名本身
        val de = q.indexOf('的')
        if (de > 0 && de < q.length - 1 && q.indexOf('的', de + 1) < 0) {
            q = q.substring(0, de).trim() + " " + q.substring(de + 1).trim()
        }
        return q.trim()
    }
}

/**
 * Android Auto / AAOS 媒体库：浏览树 + 语音搜索 + 点播。
 * 根按 LibraryParams 分场景（最近/离线/推荐/普通，见
 * [CarMediaIds.rootIdFor]）；离线根与根目录「已下载」同源，
 * 都是正式下载 + 播放流缓存，不走 MediaStore 扫描。
 *
 * 点播两条路（关键设计，勿改成服务侧整队下发）：
 * 1. PlayerController 在进程内（手机 App 开过/后台播放中）：委托它
 *    playQueue——队列、随机/循环、直链过期重解析、歌词/统计全走
 *    既有完整逻辑，车机只是另一个遥控器。onSetMediaItems 返回空
 *    列表会让 Media3 清一次播放器，所以委托动作延后一拍执行，
 *    保证清除发生在 playQueue 之前、不会把刚播的歌清掉。
 * 2. 只有播放服务被车机拉起（App 界面进程不在）：服务侧兜底队列——
 *    只解析当前一首的直链下发（直链几分钟就过期，整队预解析既
 *    过期又打爆音源闸门），下一首/上一首/播完自动下一首时现解析，
 *    并把队列落盘 lastQueue，之后打开 App 能无缝接上同一队列。
 */
class CarMediaLibrary(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val store: Store get() = Store.get(context)
    private val netease = NeteaseApi()
    private val gd by lazy { GdApi(store) }

    @Volatile private var sessionRef: MediaLibraryService.MediaLibrarySession? = null

    // 推荐/本地/在线歌单详情缓存（车机反复进出目录不重复打网络/扫盘）
    @Volatile private var recommendCache: List<Track> = emptyList()
    @Volatile private var recommendCacheAt = 0L
    @Volatile private var localCache: List<Track> = emptyList()
    @Volatile private var localCacheAt = 0L
    private val savedDetailCache = ConcurrentHashMap<String, List<Track>>()

    // ---- 服务侧兜底队列（PlayerController 不在时） ----
    @Volatile private var fallbackQueue: List<Track> = emptyList()
    @Volatile private var fallbackIndex = -1
    @Volatile private var fallbackActive = false
    private var fallbackListenerAttached = false

    fun release() {
        scope.cancel()
        sessionRef = null
    }

    // ================= 浏览树 =================

    private fun folderItem(
        id: String,
        title: String,
        subtitle: String,
        coverUrl: String = "",
        mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
    ): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setDisplayTitle(title)
                .setSubtitle(subtitle)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(mediaType)
                .apply {
                    if (coverUrl.startsWith("http")) {
                        setArtworkUri(Uri.parse(coverUrl))
                    }
                }
                .build(),
        )
        .build()

    private fun trackItem(track: Track, node: String, index: Int): MediaItem =
        MediaItem.Builder()
            .setMediaId(CarMediaIds.encodeTrack(node, index, track.key))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.name)
                    .setDisplayTitle(track.name)
                    .setArtist(track.artistText)
                    .setAlbumArtist(track.artistText)
                    .setAlbumTitle(track.album)
                    .setSubtitle(track.artistText)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .apply {
                        if (track.durationMs > 0) setDurationMs(track.durationMs)
                        if (track.coverUrl.isNotBlank()) {
                            setArtworkUri(Uri.parse(track.coverUrl))
                        }
                    }
                    .build(),
            )
            .build()

    private fun playAllItem(node: String, shuffle: Boolean): MediaItem =
        MediaItem.Builder()
            .setMediaId(
                CarMediaIds.encodeTrack(
                    node,
                    if (shuffle) CarMediaIds.INDEX_SHUFFLE_ALL
                    else CarMediaIds.INDEX_PLAY_ALL,
                    "",
                ),
            )
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(if (shuffle) "随机播放全部" else "播放全部")
                    .setDisplayTitle(if (shuffle) "随机播放全部" else "播放全部")
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build(),
            )
            .build()

    /**
     * 根节点条目本身（onGetLibraryRoot / onGetItem 用）。
     * 场景根（最近/离线/推荐）的子项直接是可播曲目，
     * 车机拿根 id 调 onGetChildren 即可，不用再跳一层目录。
     */
    private fun rootItem(rootId: String): MediaItem = when (rootId) {
        CarMediaIds.ROOT_RECENT -> folderItem(
            rootId, "最近播放", "最近听过的歌曲",
            mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
        )
        CarMediaIds.ROOT_OFFLINE -> folderItem(
            rootId, "离线音乐", "已下载与播放缓存",
            mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
        )
        CarMediaIds.ROOT_SUGGESTED -> folderItem(
            rootId, "为你推荐", "推荐歌曲",
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        )
        else -> folderItem(
            CarMediaIds.ROOT, "Flyme Music", "",
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        )
    }

    private suspend fun rootChildren(): List<MediaItem> {
        val s = store
        // 外部隐私门：应用锁上锁时不枚举任何曲库；访客只留公开推荐
        if (ExternalPrivacy.lockBlocks(s)) {
            return listOf(
                folderItem(
                    CarMediaIds.RECOMMEND, "已锁定",
                    "请先在手机上解锁 Flyme Music",
                    mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
                ),
            )
        }
        if (ExternalPrivacy.libraryHidden(s)) {
            return listOf(
                folderItem(
                    CarMediaIds.RECOMMEND, "推荐歌曲", "为你挑选",
                    mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
                ),
            )
        }
        // 已下载计数走真实离线列表（文件已丢的不虚报）
        val offline = try {
            offlineTracks()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        return listOf(
            folderItem(
                CarMediaIds.RECOMMEND, "推荐歌曲", "为你挑选",
                mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
            ),
            folderItem(
                CarMediaIds.FAVORITES, "我喜欢的音乐",
                "${s.favorites.value.size} 首",
                s.favorites.value.firstOrNull()?.coverUrl.orEmpty(),
                MediaMetadata.MEDIA_TYPE_PLAYLIST,
            ),
            folderItem(
                CarMediaIds.PLAYLISTS, "我的歌单",
                "${ExternalPrivacy.visibleUserPlaylists(s).size + s.savedPlaylists.value.size} 个歌单",
                mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
            ),
            folderItem(
                CarMediaIds.RECENTS, "最近播放",
                "${s.recents.value.size} 首",
                s.recents.value.firstOrNull()?.coverUrl.orEmpty(),
                MediaMetadata.MEDIA_TYPE_PLAYLIST,
            ),
            folderItem(
                CarMediaIds.DOWNLOADS, "已下载",
                if (offline.isNotEmpty()) "${offline.size} 首 · 离线可听"
                else "下载与播放缓存",
                offline.firstOrNull()?.coverUrl.orEmpty(),
                MediaMetadata.MEDIA_TYPE_PLAYLIST,
            ),
            folderItem(
                CarMediaIds.LOCAL, "本地音乐", "手机里的歌曲",
                mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
            ),
        )
    }

    private fun playlistChildren(): List<MediaItem> {
        val s = store
        if (ExternalPrivacy.libraryHidden(s)) return emptyList()
        val user = ExternalPrivacy.visibleUserPlaylists(s).map { p ->
            folderItem(
                CarMediaIds.userNode(p.id), p.name, "${p.tracks.size} 首",
                p.tracks.firstOrNull()?.coverUrl.orEmpty(),
                MediaMetadata.MEDIA_TYPE_PLAYLIST,
            )
        }
        val saved = s.savedPlaylists.value.map { p ->
            folderItem(
                CarMediaIds.savedNode(p.source, p.id), p.name,
                if (p.trackCount > 0) "${p.trackCount} 首" else "在线歌单",
                p.coverUrl, MediaMetadata.MEDIA_TYPE_PLAYLIST,
            )
        }
        // 收藏也放进歌单目录，车机少跳一层
        val fav = folderItem(
            CarMediaIds.FAVORITES, "我喜欢的音乐",
            "${s.favorites.value.size} 首",
            s.favorites.value.firstOrNull()?.coverUrl.orEmpty(),
            MediaMetadata.MEDIA_TYPE_PLAYLIST,
        )
        return listOf(fav) + user + saved
    }

    /** 节点 → 曲目列表（可播目录）；纯目录节点返回 null。 */
    suspend fun tracksForNode(node: String): List<Track>? {
        val s = store
        // 外部隐私门：访客/上锁时曲库节点一律空；隐私歌单永远空；
        // 收藏/最近里混入的隐私歌单曲目逐首滤掉
        val libraryNode = node in setOf(
            CarMediaIds.FAVORITES, CarMediaIds.RECENTS,
            CarMediaIds.LOCAL, CarMediaIds.DOWNLOADS,
            CarMediaIds.ROOT_RECENT, CarMediaIds.ROOT_OFFLINE,
        ) || node.startsWith("user:") || node.startsWith("saved:") ||
            node.startsWith("adhoc:")
        if (libraryNode && ExternalPrivacy.libraryHidden(s)) {
            return emptyList()
        }
        if (node.startsWith("user:") &&
            s.isPrivatePlaylist(node.removePrefix("user:"))
        ) {
            return emptyList()
        }
        if (ExternalPrivacy.lockBlocks(s) &&
            (node == CarMediaIds.RECOMMEND ||
                node == CarMediaIds.ROOT_SUGGESTED ||
                node.startsWith("search:"))
        ) {
            return emptyList()
        }
        val tracks = tracksForNodeInternal(node) ?: return null
        return ExternalPrivacy.filterPrivateTracks(s, tracks)
    }

    private suspend fun tracksForNodeInternal(node: String): List<Track>? = when {
        node == CarMediaIds.FAVORITES -> store.favorites.value
        node == CarMediaIds.RECENTS -> store.recents.value
        node == CarMediaIds.RECOMMEND -> recommendTracks()
        node == CarMediaIds.LOCAL -> localTracks()
        node == CarMediaIds.DOWNLOADS -> offlineTracks()
        node == CarMediaIds.ROOT_RECENT -> store.recents.value
        node == CarMediaIds.ROOT_SUGGESTED -> recommendTracks()
        // 离线根 = 已下载 + 播放流缓存（App 自己落盘、断网真能播的），
        // 不走 MediaStore 本地扫描——那批在「本地音乐」目录里，
        // 且无权限时为空，会让车机离线根看起来像没歌
        node == CarMediaIds.ROOT_OFFLINE -> offlineTracks()
        node.startsWith("user:") -> store.userPlaylists.value
            .firstOrNull { it.id == node.removePrefix("user:") }
            ?.tracks?.toList() ?: emptyList()
        node.startsWith("saved:") -> savedPlaylistTracks(node)
        node.startsWith("adhoc:") -> adhocQueues[node.removePrefix("adhoc:")]
        node.startsWith("search:") -> searchQueues[node.removePrefix("search:")]
        else -> null
    }

    private suspend fun childrenOf(parentId: String): List<MediaItem> = when (parentId) {
        CarMediaIds.ROOT -> rootChildren()
        CarMediaIds.PLAYLISTS -> playlistChildren()
        else -> {
            val tracks = tracksForNode(parentId) ?: return emptyList()
            if (tracks.isEmpty()) {
                emptyList()
            } else {
                // 播放全部/随机打头：车机上少点几下，也满足驾驶安全
                listOf(
                    playAllItem(parentId, shuffle = false),
                    playAllItem(parentId, shuffle = true),
                ) + tracks.mapIndexed { i, t -> trackItem(t, parentId, i) }
            }
        }
    }

    private suspend fun recommendTracks(): List<Track> {
        val now = System.currentTimeMillis()
        if (recommendCache.isNotEmpty() && now - recommendCacheAt < 30 * 60_000) {
            return recommendCache
        }
        // 当日发现缓存优先（与手机首页同一批，不额外打网络）
        val cached = try {
            store.loadDailyDiscover()?.let { d ->
                (d.recSongs + d.newSongs + d.songPool)
                    .distinctBy { it.key }.take(50)
            }.orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        val tracks = if (cached.isNotEmpty()) {
            cached
        } else {
            try {
                withContext(Dispatchers.IO) { netease.newSongs(30) }
            } catch (e: Exception) {
                emptyList()
            }
        }
        if (tracks.isNotEmpty()) {
            recommendCache = tracks
            recommendCacheAt = now
        }
        return tracks
    }

    private suspend fun savedPlaylistTracks(node: String): List<Track> {
        savedDetailCache[node]?.let { return it }
        val rest = node.removePrefix("saved:")
        val sep = rest.indexOf(':')
        if (sep <= 0) return emptyList()
        val source = rest.substring(0, sep)
        val id = rest.substring(sep + 1)
        if (source != "netease") return emptyList()
        val tracks = try {
            withContext(Dispatchers.IO) { netease.playlistDetail(id).tracks }
        } catch (e: Exception) {
            emptyList()
        }
        if (tracks.isNotEmpty()) savedDetailCache[node] = tracks
        return tracks
    }

    /**
     * 离线可播列表：正式下载（DONE 且文件/公共副本还在，最近下载在前）
     * + 播放流缓存（最近使用在前），同曲以正式下载为准去重。
     * 每首带本地 Uri（localTrack / streamCacheTracks 已填），
     * 点播走 playableItem 的 localUriFor 本地优先，断网可播。
     */
    private suspend fun offlineTracks(): List<Track> =
        withContext(Dispatchers.IO) {
            DownloadManager.ensureInit(context)
            val done = DownloadManager.items.value
                .filter { it.status == DownloadStatus.DONE }
                .sortedByDescending { it.completedAt }
                .filter { DownloadManager.isDownloaded(it.track) }
                .map { DownloadManager.localTrack(it) }
            val cached = DownloadManager.streamCacheTracks()
            (done + cached).distinctBy { it.key }
        }

    private suspend fun localTracks(): List<Track> {
        val now = System.currentTimeMillis()
        if (localCache.isNotEmpty() && now - localCacheAt < 60_000) return localCache
        val tracks = withContext(Dispatchers.IO) {
            val imported = try {
                ContentStore.get(context).localImports.value
            } catch (e: Exception) {
                emptyList()
            }
            val scanned = scanMediaStore()
            val seen = imported.map { it.localUri }.toHashSet()
            imported + scanned.filter { it.localUri !in seen }
        }
        localCache = tracks
        localCacheAt = now
        return tracks
    }

    private fun scanMediaStore(): List<Track> {
        if (ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_MEDIA_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }
        val result = mutableListOf<Track>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
        )
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                "${MediaStore.Audio.Media.TITLE} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val albumIdIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    val uri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id,
                    )
                    val albumId = cursor.getLong(albumIdIdx)
                    val cover = ContentUris.withAppendedId(
                        Uri.parse("content://media/external/audio/albumart"), albumId,
                    )
                    result.add(
                        Track(
                            id = "local-$id",
                            name = cursor.getString(titleIdx) ?: "未知歌曲",
                            artists = listOf(cursor.getString(artistIdx) ?: "未知歌手"),
                            album = cursor.getString(albumIdx) ?: "",
                            source = "local",
                            durationMs = cursor.getLong(durIdx),
                            coverUrl = cover.toString(),
                            localUri = uri.toString(),
                        ),
                    )
                    if (result.size >= 1000) break
                }
            }
        } catch (e: Exception) {
            /* 无权限/媒体库不可用时返回已扫到的部分 */
        }
        return result
    }

    // ================= 搜索（语音点歌） =================

    suspend fun searchTracks(rawQuery: String): List<Track> {
        val query = CarMediaIds.cleanVoiceQuery(rawQuery)
        if (query.isBlank()) return emptyList()
        // 应用锁上锁：外部搜索整体关闭，不借语音点歌绕过锁屏
        if (ExternalPrivacy.lockBlocks(store)) return emptyList()
        searchCache[query]?.let { return it }
        // 本地先行：收藏/最近/自建歌单里有同名歌时排前面，
        // 语音点「我喜欢的那首」类请求命中率更高，也省一次网络
        val s = store
        // 访客模式本地池为空（只搜在线）；隐私歌单曲目永不进搜索池
        val localPool = if (ExternalPrivacy.libraryHidden(s)) {
            emptyList()
        } else {
            ExternalPrivacy.filterPrivateTracks(
                s,
                (s.favorites.value + s.recents.value +
                    ExternalPrivacy.visibleUserPlaylists(s)
                        .flatMap { it.tracks })
                    .distinctBy { it.key },
            )
        }
        val terms = query.split(Regex("\\s+")).filter { it.isNotBlank() }
        val localHits = localPool.filter { t ->
            terms.all { term ->
                t.name.contains(term, ignoreCase = true) ||
                    t.artistText.contains(term, ignoreCase = true)
            }
        }
        val online = try {
            withContext(Dispatchers.IO) { netease.searchSongs(query, 1, 30) }
        } catch (e: Exception) {
            try {
                withContext(Dispatchers.IO) { gd.search("netease", query, 1, 30) }
            } catch (e2: Exception) {
                emptyList()
            }
        }
        // 歌名完全一致的排最前（语音点歌通常就要那一首）
        val merged = (localHits + online).distinctBy { it.key }
            .sortedByDescending { t ->
                when {
                    t.name.equals(query, ignoreCase = true) -> 3
                    terms.any { t.name.equals(it, ignoreCase = true) } -> 2
                    t.name.contains(query, ignoreCase = true) -> 1
                    else -> 0
                }
            }
            .take(30)
            .let { ExternalPrivacy.filterPrivateTracks(s, it) }
        if (merged.isNotEmpty()) {
            searchCache[query] = merged
            if (searchCache.size > 8) searchCache.remove(searchCache.keys.first())
        }
        return merged
    }

    // ================= 点播 =================

    /** 把浏览条目还原成「队列 + 起始下标」；还原不了返回 null。 */
    private suspend fun resolveQueue(
        parsed: CarMediaIds.ParsedTrack,
    ): Pair<List<Track>, Int>? {
        val tracks = tracksForNode(parsed.node)
        if (tracks.isNullOrEmpty()) {
            // 节点数据已失效（歌单被删/临时队列过期）：按 key 在
            // 本地收藏/最近里找那一首单播，不让车机点了没反应
            if (parsed.trackKey.isBlank()) return null
            val single = findTrackByKey(parsed.trackKey) ?: return null
            return listOf(single) to 0
        }
        return when (parsed.index) {
            CarMediaIds.INDEX_PLAY_ALL -> tracks to 0
            CarMediaIds.INDEX_SHUFFLE_ALL -> tracks.shuffled() to 0
            else -> {
                // 列表在浏览后被改过时下标可能错位：以 trackKey 校准
                val idx = when {
                    parsed.index in tracks.indices &&
                        (parsed.trackKey.isBlank() ||
                            tracks[parsed.index].key == parsed.trackKey) ->
                        parsed.index
                    parsed.trackKey.isNotBlank() ->
                        tracks.indexOfFirst { it.key == parsed.trackKey }
                    else -> -1
                }
                if (idx < 0) null else tracks to idx
            }
        }
    }

    private fun findTrackByKey(key: String): Track? {
        val s = store
        // 访客/上锁时不按 key 兜底找机主曲库；隐私歌单曲目永不兜底
        if (ExternalPrivacy.libraryHidden(s)) return null
        if (key in ExternalPrivacy.privateTrackKeys(s)) return null
        return (s.favorites.value + s.recents.value + s.lastQueue +
            ExternalPrivacy.visibleUserPlaylists(s).flatMap { it.tracks })
            .firstOrNull { it.key == key }
    }

    /**
     * 现解析一首的播放直链并组装可播 MediaItem（服务侧兜底用）。
     * 本地档位够用走本地，请求档高于本地档在线升档、失败回落
     * 本地（与 PlayerController 同口径）；只解析不触发整曲缓存。
     */
    private suspend fun playableItem(track: Track, queueIndex: Int): MediaItem {
        val url = withContext(Dispatchers.IO) {
            val effective = if (store.dataSaver) {
                minOf(store.qualityBr, 128)
            } else store.qualityBr
            val local = DownloadManager.localPlaybackFor(context, track)
            val localUsable = local?.takeIf {
                val br = it.br
                track.source == "local" || br == null || effective <= br
            } ?: track.localUri.takeIf {
                it.isNotBlank() && track.source == "local"
            }?.let { LocalPlayback(it, null) }
            localUsable?.uri ?: try {
                gd.streamUrl(track.copy(localUri = ""), effective)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // 取消语义不吞、不回落
            } catch (e: Exception) {
                local?.uri ?: throw e
            }
        }
        return MediaItem.Builder()
            // mediaId 与 PlayerController 下发格式一致（key#下标），
            // 之后打开 App 时 syncFromPlayer 能对回同一队列位置
            .setMediaId(QueueMapping.mediaIdFor(queueIndex, track))
            .setUri(url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.name)
                    .setDisplayTitle(track.name)
                    .setArtist(track.artistText)
                    .setAlbumArtist(track.artistText)
                    .setAlbumTitle(track.album)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setTrackNumber(queueIndex + 1)
                    .apply {
                        if (track.durationMs > 0) setDurationMs(track.durationMs)
                        if (track.coverUrl.isNotBlank()) {
                            setArtworkUri(Uri.parse(track.coverUrl))
                        }
                    }
                    .build(),
            )
            .build()
    }

    /**
     * 统一播放入口：有 PlayerController 就委托（延后一拍，见类注释），
     * 没有就走服务侧兜底并返回要下发给播放器的单曲 item。
     * 返回 null 表示已委托、调用方应回空列表给 Media3。
     */
    private suspend fun playQueueInternal(
        tracks: List<Track>,
        index: Int,
        startPositionMs: Long = 0,
    ): MediaItem? {
        if (tracks.isEmpty()) return null
        val idx = index.coerceIn(0, tracks.lastIndex)
        if (NowPlayingBridge.playQueue(context, tracks, idx, startPositionMs)) {
            fallbackActive = false
            return null
        }
        val item = playableItem(tracks[idx], idx)
        fallbackQueue = tracks
        fallbackIndex = idx
        fallbackActive = true
        PlaybackService.queueSize = tracks.size
        registerFallbackHandlers()
        try {
            store.saveLastQueue(tracks, idx, startPositionMs)
            store.addRecent(tracks[idx])
        } catch (e: Exception) { /* 落盘失败不挡播放 */ }
        NowPlayingBridge.publishExternal(
            context, tracks[idx], isPlaying = true,
        )
        return item
    }

    /** 兜底队列的切歌回调 + 播完自动下一首（仅服务单独存活时）。 */
    private fun registerFallbackHandlers() {
        if (NowPlayingBridge.hasController()) return
        PlaybackService.onExternalNext = { fallbackStep(+1) }
        PlaybackService.onExternalPrevious = { fallbackStep(-1) }
        val player = sessionRef?.player ?: return
        if (!fallbackListenerAttached) {
            fallbackListenerAttached = true
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED &&
                        fallbackActive && !NowPlayingBridge.hasController()
                    ) {
                        fallbackStep(+1, wrap = false)
                    }
                }
            })
        }
    }

    private fun fallbackStep(delta: Int, wrap: Boolean = true) {
        if (!fallbackActive || fallbackQueue.isEmpty()) return
        if (NowPlayingBridge.hasController()) {
            fallbackActive = false
            return
        }
        var next = fallbackIndex + delta
        if (next !in fallbackQueue.indices) {
            if (!wrap) return
            next = if (delta > 0) 0 else fallbackQueue.lastIndex
        }
        val tracks = fallbackQueue
        scope.launch {
            try {
                val item = playableItem(tracks[next], next)
                // 解析期间用户可能已在 App 里接管播放，别抢
                if (!fallbackActive || NowPlayingBridge.hasController()) {
                    return@launch
                }
                fallbackIndex = next
                sessionRef?.player?.let { p ->
                    p.setMediaItem(item)
                    p.prepare()
                    p.play()
                }
                try {
                    store.saveLastQueue(tracks, next, 0)
                    store.addRecent(tracks[next])
                } catch (e: Exception) { /* 同上 */ }
                NowPlayingBridge.publishExternal(
                    context, tracks[next], isPlaying = true,
                )
            } catch (e: Exception) {
                // 坏歌跳下一首（最多连跳 3 首防死循环）
                if (delta > 0 && next + 1 < tracks.size) {
                    fallbackIndex = next
                    fallbackStep(+1, wrap = false)
                }
            }
        }
    }

    // ================= MediaLibrarySession.Callback =================

    inner class Callback : MediaLibraryService.MediaLibrarySession.Callback {

        /**
         * 按 LibraryParams 返回对应根：isRecent→最近播放、
         * isOffline→离线音乐（已下载+流缓存）、
         * isSuggested→为你推荐，否则普通浏览根。
         * 不覆写时 Media3 默认实现只回普通根，车机的恢复播放/
         * 离线/推荐位拿不到各自的根。PlaybackService 已委托到这里。
         */
        override fun onGetLibraryRoot(
            session: MediaLibraryService.MediaLibrarySession,
            controller: MediaSession.ControllerInfo,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            sessionRef = session
            val rootId = CarMediaIds.rootIdFor(
                isRecent = params?.isRecent == true,
                isOffline = params?.isOffline == true,
                isSuggested = params?.isSuggested == true,
            )
            return immediate(LibraryResult.ofItem(rootItem(rootId), params))
        }

        override fun onGetChildren(
            session: MediaLibraryService.MediaLibrarySession,
            controller: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            sessionRef = session
            return future {
                val all = childrenOf(parentId)
                LibraryResult.ofItemList(
                    CarMediaIds.pageOf(all, page, pageSize), params,
                )
            }
        }

        override fun onGetItem(
            session: MediaLibraryService.MediaLibrarySession,
            controller: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = future {
            val parsed = CarMediaIds.decodeTrack(mediaId)
            val item = if (parsed != null) {
                val tracks = tracksForNode(parsed.node).orEmpty()
                val track = tracks.getOrNull(parsed.index)
                    ?: findTrackByKey(parsed.trackKey)
                track?.let { trackItem(it, parsed.node, parsed.index.coerceAtLeast(0)) }
            } else {
                // 场景根（root-recent/offline/suggested）不在根目录列表里，
                // 单独认；普通目录走根目录/歌单目录查找
                when (mediaId) {
                    CarMediaIds.ROOT, CarMediaIds.ROOT_RECENT,
                    CarMediaIds.ROOT_OFFLINE, CarMediaIds.ROOT_SUGGESTED ->
                        rootItem(mediaId)
                    else -> rootChildren().firstOrNull { it.mediaId == mediaId }
                        ?: playlistChildren().firstOrNull { it.mediaId == mediaId }
                }
            }
            if (item != null) {
                LibraryResult.ofItem(item, null)
            } else {
                LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            }
        }

        override fun onSubscribe(
            session: MediaLibraryService.MediaLibrarySession,
            controller: MediaSession.ControllerInfo,
            parentId: String,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            sessionRef = session
            // 订阅后先报一次当前条数，车机据此拉 children
            scope.launch {
                try {
                    val count = childrenOf(parentId).size
                    session.notifyChildrenChanged(controller, parentId, count, params)
                } catch (e: Exception) { /* 控制器已断开 */ }
            }
            return immediate(LibraryResult.ofVoid(params))
        }

        override fun onSearch(
            session: MediaLibraryService.MediaLibrarySession,
            controller: MediaSession.ControllerInfo,
            query: String,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            sessionRef = session
            return future {
                val results = searchTracks(query)
                // 结果登记成可播节点，点结果时能还原整个搜索队列
                val token = registerSearchQueue(results)
                searchTokens[CarMediaIds.cleanVoiceQuery(query)] = token
                try {
                    session.notifySearchResultChanged(
                        controller, query, results.size, params,
                    )
                } catch (e: Exception) { /* 控制器已断开 */ }
                LibraryResult.ofVoid(params)
            }
        }

        override fun onGetSearchResult(
            session: MediaLibraryService.MediaLibrarySession,
            controller: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
            val results = searchTracks(query)
            val token = searchTokens[CarMediaIds.cleanVoiceQuery(query)]
                ?: registerSearchQueue(results).also {
                    searchTokens[CarMediaIds.cleanVoiceQuery(query)] = it
                }
            val node = CarMediaIds.searchNode(token)
            val items = results.mapIndexed { i, t -> trackItem(t, node, i) }
            LibraryResult.ofItemList(
                CarMediaIds.pageOf(items, page, pageSize), params,
            )
        }

        override fun onAddMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = future {
            val out = mutableListOf<MediaItem>()
            for (item in mediaItems) {
                val query = item.requestMetadata.searchQuery
                val parsed = CarMediaIds.decodeTrack(item.mediaId)
                when {
                    !query.isNullOrBlank() -> {
                        val first = searchTracks(query).firstOrNull()
                        if (first != null) out.add(playableItem(first, 0))
                    }
                    parsed != null -> {
                        val resolved = resolveQueue(parsed)
                        if (resolved != null) {
                            val (tracks, idx) = resolved
                            out.add(playableItem(tracks[idx], idx))
                        }
                    }
                    // 任意 URI 直达只认本 App 自己的控制器；其他
                    // 控制器塞进来的 file/content/http 地址一律不播，
                    // 防借 MediaSession 读本机文件或打内网
                    item.localConfiguration != null &&
                        controller.packageName == context.packageName ->
                        out.add(item)
                }
            }
            out
        }

        override fun onSetMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = future {
            val empty = MediaSession.MediaItemsWithStartPosition(
                emptyList(), -1, 0,
            )
            val target = mediaItems.getOrNull(startIndex.coerceAtLeast(0))
                ?: mediaItems.firstOrNull()
                ?: return@future empty
            val query = target.requestMetadata.searchQuery
            if (!query.isNullOrBlank()) {
                // 语音「播放 XXX」：搜到就整队播，第一首即最匹配
                val results = searchTracks(query)
                if (results.isEmpty()) return@future empty
                val item = playQueueInternal(results, 0)
                    ?: return@future empty
                return@future MediaSession.MediaItemsWithStartPosition(
                    listOf(item), 0, 0,
                )
            }
            val parsed = CarMediaIds.decodeTrack(target.mediaId)
            if (parsed == null) {
                // 不是浏览树条目：只认本 App 自己下发的直链条目，
                // 其他控制器构造的任意 URI 不原样下发
                if (controller.packageName != context.packageName) {
                    return@future empty
                }
                return@future MediaSession.MediaItemsWithStartPosition(
                    mediaItems, startIndex, startPositionMs,
                )
            }
            val resolved = resolveQueue(parsed) ?: return@future empty
            val (tracks, idx) = resolved
            val item = playQueueInternal(
                tracks, idx,
                startPositionMs = if (startPositionMs > 0) startPositionMs else 0,
            ) ?: return@future empty
            MediaSession.MediaItemsWithStartPosition(
                listOf(item), 0,
                if (startPositionMs > 0) startPositionMs else 0,
            )
        }

    }

    private fun <T> immediate(value: T): ListenableFuture<T> =
        SettableFuture.create<T>().apply { set(value) }

    private fun <T> future(block: suspend () -> T): ListenableFuture<T> {
        val f = SettableFuture.create<T>()
        scope.launch {
            try {
                f.set(block())
            } catch (e: Exception) {
                f.setException(e)
            }
        }
        return f
    }

    companion object {
        // 临时队列登记表（小组件点播/搜索结果）：同进程内有效，
        // 进程被杀后条目失效时 resolveQueue 按 trackKey 兜底单播
        private val adhocQueues = ConcurrentHashMap<String, List<Track>>()
        private val searchQueues = ConcurrentHashMap<String, List<Track>>()
        private val searchCache = ConcurrentHashMap<String, List<Track>>()
        private val searchTokens = ConcurrentHashMap<String, String>()
        private val tokenSeq = AtomicLong(0)

        /** 登记一个临时播放队列，返回可编码进 mediaId 的节点 id。 */
        fun registerAdhocQueue(tracks: List<Track>): String {
            val token = "a${tokenSeq.incrementAndGet()}"
            adhocQueues[token] = tracks.toList()
            if (adhocQueues.size > 8) {
                adhocQueues.remove(adhocQueues.keys.first())
            }
            return CarMediaIds.adhocNode(token)
        }

        private fun registerSearchQueue(tracks: List<Track>): String {
            val token = "s${tokenSeq.incrementAndGet()}"
            searchQueues[token] = tracks.toList()
            if (searchQueues.size > 8) {
                searchQueues.remove(searchQueues.keys.first())
            }
            return token
        }

        /** 延后一拍执行（等 Media3 清播放器的动作先落下）。 */
        fun postDelayed(block: () -> Unit) {
            Handler(Looper.getMainLooper()).postDelayed(block, 80)
        }
    }
}
