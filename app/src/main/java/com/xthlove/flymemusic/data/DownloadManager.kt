package com.xthlove.flymemusic.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

enum class DownloadStatus { QUEUED, DOWNLOADING, PAUSED, WAITING_WIFI, DONE, FAILED }

data class DownloadItem(
    val track: Track,
    val status: DownloadStatus,
    /** 请求下载的音质档（128/192/320/999 无损优先）；实际文件以音源返回为准。 */
    val br: Int,
    val progress: Float = 0f,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    /** audio 目录下的文件名；未完成时为空（临时文件为 <hash>.part）。 */
    val fileName: String = "",
    val coverFileName: String = "",
    val lyricFileName: String = "",
    val sizeBytes: Long = 0,
    /** 实际落盘格式（MP3/FLAC/M4A…），按文件头识别，不按请求音质猜。 */
    val format: String = "",
    val error: String = "",
    val addedAt: Long = System.currentTimeMillis(),
    val completedAt: Long = 0,
    /** 升级音质重下时保留的旧文件，成功后删除、失败时仍可离线播。 */
    val backupFileName: String = "",
    /** 公共音乐目录副本（MediaStore Uri）：文件管理器可见，Music/<folder>/。 */
    val publicUri: String = "",
    val publicCoverUri: String = "",
    val publicLyricUri: String = "",
    /** 续传校验器：上次响应的 ETag / Last-Modified，续传时 If-Range 校验。 */
    val etag: String = "",
    val lastModified: String = "",
) {
    val key: String get() = TrackIdentity.identityKey(track)
    val isActive: Boolean
        get() = status == DownloadStatus.QUEUED ||
            status == DownloadStatus.DOWNLOADING ||
            status == DownloadStatus.WAITING_WIFI
}

data class DownloadSettings(
    val br: Int = 320,
    val wifiOnly: Boolean = true,
    /** 公共目录子文件夹名：Music/<folder>/，设置页可改。 */
    val folder: String = "FlymeMusic",
    /**
     * 流媒体播放缓存：播过的在线歌后台落盘（以歌曲 key 为键，
     * 不存限时直链），下次播放/断网直接走本地文件。默认开，
     * 受 wifiOnly 约束（仅 WiFi 时移动网络不缓存）。
     */
    val streamCacheEnabled: Boolean = true,
    /** 播放缓存上限（MB），超出按最近使用 LRU 淘汰。 */
    val streamCacheMaxMb: Int = 512,
    /** 自动下载收藏：开启后收藏的在线歌自动进下载队列。 */
    val autoDownloadFavorites: Boolean = false,
)

data class EnqueueResult(
    val added: Int = 0,
    val alreadyDone: Int = 0,
    val alreadyQueued: Int = 0,
    val skippedLocal: Int = 0,
)

data class DownloadStorageInfo(
    val doneCount: Int,
    val doneBytes: Long,
    val partBytes: Long,
    val otherBytes: Long,
    val totalBytes: Long,
    val freeBytes: Long,
    /** 流媒体播放缓存占用（已含在 totalBytes 内）。 */
    val cacheBytes: Long = 0,
    val cacheCount: Int = 0,
    /**
     * 公共目录副本占用（已含在 totalBytes/doneBytes 内）：下载完成
     * 会同步一份到 Music/<folder>/，设备上实际是双份，旧版统计
     * 只算私有目录、占用显示少报近一倍。
     */
    val publicBytes: Long = 0,
)

fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.2f GB".format(bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024)
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

fun downloadQualityLabel(br: Int): String = when (br) {
    999 -> "无损优先"
    else -> "${br}kbps"
}

/**
 * 本地可播文件及其档位（[DownloadManager.localPlaybackFor] 纯查询结果）。
 * [br] 是该文件可确认的档位上限（128/192/320/999）：无损格式记 999，
 * 有损格式封顶 320（请求 999 却只拿到 MP3 时不许冒充无损档）；
 * 升级重下期间的旧文件/升级失败保留的旧文件确切档位已不可知，
 * 有损时只报上限 320——只有请求档确定高于它（如 999）才绕过本地
 * 在线解析，不因猜测档位白白走流量。null 表示档位完全未知。
 */
data class LocalPlayback(val uri: String, val br: Int?)

/**
 * 离线下载中枢（单例）：队列串行下载、断点续传、仅 WiFi、元数据 JSON 落盘。
 *
 * - 下载先落 App 私有目录（断点续传/离线播放），完成后同步一份到
 *   公共音乐目录 Music/<folder>/（MediaStore 写入，文件管理器可见，
 *   含封面与歌词）；旧下载启动时自动迁移发布，播放双读（公共优先）；
 * - 直链解析走现有 GdApi.streamUrl（本地Go/Meting/GD/跨源回落链），
 *   不另开音源通道；直链是限时签名的，每次下载/续传前现解析；
 * - 串行下载是故意的：GD 有全局并发闸门，并行批量下载会把播放解析
 *   和下载一起打到限流；
 * - 离线播放对接点：[localPlaybackFor]/[localUriFor] 给
 *   PlayerController.resolveUrl 做本地优先查询（纯查询、无副作用：
 *   不触发整曲缓存、不写 LRU、不建目录，初始化由调用方显式
 *   [ensureInit]）；[localLyrics] 给歌词加载做离线优先查询；
 * - 流媒体整曲缓存只由 [onPlaybackStarted]（真正开播）触发，
 *   预解析/查询下一首绝不后台整曲下载耗流量。
 */
object DownloadManager {
    /** 单曲下载硬上限（无损长曲也远低于此，防直链指向大文件写满存储）。 */
    private const val MAX_TRACK_BYTES = 768L * 1024 * 1024
    private const val MAX_COVER_BYTES = 16L * 1024 * 1024
    /** 播放缓存单曲上限（与总上限分开：一首歌不该吃掉整个缓存额度）。 */
    private const val MAX_STREAM_CACHE_TRACK_BYTES = 96L * 1024 * 1024
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var appContext: Context? = null
    @Volatile private var gd: GdApi? = null
    private var workerJob: Job? = null
    private var currentJob: Job? = null

    @Volatile private var currentKey: String? = null

    /** 当前下载被中断的原因：pause / cancel / wifi。 */
    @Volatile private var interruptReason: String? = null

    /**
     * 等 WiFi 唤醒信号：worker 在此挂起（不轮询、不占前台服务），
     * 网络回调确认 WiFi 后 complete 唤醒。等价 WorkManager 的
     * NetworkType.UNMETERED 约束，但不引入新依赖（工程无
     * WorkManager，新增依赖要改构建配置且离线缓存未必有包）。
     */
    @Volatile private var wifiWaiter: CompletableDeferred<Unit>? = null

    private fun wakeWifiWaiter() {
        wifiWaiter?.complete(Unit)
        wifiWaiter = null
    }

    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> = _items

    private val _settings = MutableStateFlow(DownloadSettings())
    val settings: StateFlow<DownloadSettings> = _settings

    // ---------- 目录 ----------
    private fun rootDir(): File = File(appContext!!.filesDir, "downloads")
    private fun audioDir(): File = File(rootDir(), "audio").apply { mkdirs() }
    private fun coverDir(): File = File(rootDir(), "covers").apply { mkdirs() }
    private fun lyricDir(): File = File(rootDir(), "lyrics").apply { mkdirs() }
    private fun metaFile(): File = File(rootDir().apply { mkdirs() }, "downloads.json")
    private fun partFile(key: String): File = File(audioDir(), "${hashOf(key)}.part")

    private fun hashOf(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24)

    /**
     * 落盘文件实际时长（MediaMetadataRetriever 读容器头）。
     * 解析层候选校验看的是声明码率估算，暂存采用的未验证链
     * 仍可能是试听片段；落盘前再验一次实际时长，试听片段
     * 绝不进播放缓存/正式下载——旧版只查文件大小，1 分钟
     * 片段落盘后被当整曲离线播、永远不再重解析。
     */
    private fun actualDurationMs(file: File): Long = try {
        val retriever = android.media.MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(
                android.media.MediaMetadataRetriever.METADATA_KEY_DURATION,
            )?.toLongOrNull() ?: 0L
        } finally {
            try { retriever.release() } catch (_: Exception) { }
        }
    } catch (_: Exception) { 0L }

    /** 文件是否为试听片段：实际时长远小于歌曲时长（与 StreamGuard 同阈值）。 */
    private fun isPreviewFile(track: Track, file: File): Boolean {
        if (track.durationMs <= 90_000 || !file.exists() || file.length() <= 0) {
            return false
        }
        val actual = actualDurationMs(file)
        if (actual > 0) return actual < track.durationMs * 62 / 100
        // 容器头读不出时长：隐含码率兜底（整曲不可能低于 40kbps）
        val impliedKbps = file.length() * 8 / (track.durationMs / 1000)
        return impliedKbps < 40
    }

    /**
     * 启动清理旧版本落盘的试听坏文件：播放缓存直接删索引+文件；
     * 正式下载删私有/公共副本并标失败待重下，不再当整曲播。
     * 在 IO scope 跑（retriever 读文件头不堵初始化）。
     */
    private fun prunePreviewFiles() {
        scope.launch {
            var cacheChanged = false
            val entries = synchronized(lock) { streamCache.values.toList() }
            for (e in entries) {
                val f = File(streamCacheDir(), e.fileName)
                if (f.exists() && isPreviewFile(e.track, f)) {
                    synchronized(lock) {
                        streamCache.remove(TrackIdentity.identityKey(e.track))
                    }
                    f.delete()
                    cacheChanged = true
                }
            }
            if (cacheChanged) {
                publishCachedKeys()
                saveStreamCacheIndex()
            }
            for (item in _items.value) {
                if (item.status != DownloadStatus.DONE ||
                    item.fileName.isBlank()
                ) continue
                val f = File(audioDir(), item.fileName)
                if (!f.exists() || !isPreviewFile(item.track, f)) continue
                f.delete()
                listOf(item.publicUri).filter { it.isNotBlank() }.forEach { uri ->
                    try {
                        appContext?.contentResolver?.delete(
                            Uri.parse(uri), null, null,
                        )
                    } catch (_: Exception) { }
                }
                updateItem(item.key) {
                    it.copy(
                        status = DownloadStatus.FAILED, progress = 0f,
                        fileName = "", sizeBytes = 0, publicUri = "",
                        backupFileName = "",
                        error = "此前下载到的是试听片段，已删除，点重试重新下载完整版",
                    )
                }
                saveMeta()
            }
        }
    }

    /**
     * 初始化（幂等）。UI 入口传 vm.gd 复用同一音源实例；
     * PlayerController 只查本地文件时不传，内部按需自建只读 GdApi。
     */
    fun ensureInit(context: Context, gdApi: GdApi? = null) {
        synchronized(lock) {
            if (gdApi != null) gd = gdApi
            if (appContext != null) return
            appContext = context.applicationContext
            dataSaver = Store(context).dataSaver
            loadMeta()
            loadStreamCache()
            registerNetworkCallback()
        }
        kickWorker()
        startServiceIfActive()
        migrateToPublic()
        prunePreviewFiles()
        // 播放缓存超上限（改小上限/旧数据）启动时 LRU 修剪
        scope.launch { trimStreamCache() }
    }

    /** 旧下载（只有私有文件）后台迁移发布到公共目录，已发布的跳过。 */
    private fun migrateToPublic() {
        val pending = _items.value.filter {
            it.status == DownloadStatus.DONE && it.publicUri.isBlank() &&
                it.fileName.isNotBlank() && File(audioDir(), it.fileName).exists()
        }
        if (pending.isEmpty()) return
        scope.launch {
            for (item in pending) {
              try {
                val published = publishToPublic(
                    item.track, File(audioDir(), item.fileName),
                    item.coverFileName.takeIf { it.isNotBlank() }
                        ?.let { File(coverDir(), it) },
                    item.lyricFileName.takeIf { it.isNotBlank() }
                        ?.let { File(lyricDir(), it) },
                )
                if (published.first.isNotBlank()) {
                    updateItem(item.key) {
                        it.copy(
                            publicUri = published.first,
                            publicCoverUri = published.second,
                            publicLyricUri = published.third,
                        )
                    }
                    saveMeta()
                }
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                // 公共目录迁移失败绝不崩溃：保留私有副本，下次启动再试
                Log.w("DownloadManager", "migrateToPublic failed: ${item.key}", e)
              }
            }
        }
    }

    private fun sanitizeName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifBlank { "未知歌曲" }

    /**
     * 把音频/封面/歌词发布到公共目录（MediaStore）。
     * 音频走 Audio 集合 Music/<folder>/；封面走 Images 集合
     * Pictures/<folder>/；歌词走 Downloads 集合 Download/<folder>/。
     * 注意：Files 集合只允许 Download/Documents 主目录，往 Music
     * 写 jpg/lrc 会抛 IllegalArgumentException（0.2.3 真机崩溃）。
     * 全程 try-catch，失败返回空串，私有副本仍在，绝不崩溃。
     * 返回 (音频Uri, 封面Uri, 歌词Uri)，失败项为空串。
     */
    private fun publishToPublic(
        track: Track,
        audio: File,
        cover: File?,
        lyricJson: File?,
    ): Triple<String, String, String> {
        val ctx = appContext ?: return Triple("", "", "")
        if (Build.VERSION.SDK_INT < 29) return Triple("", "", "")
        val folder = _settings.value.folder.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifBlank { "FlymeMusic" }
        val baseName = sanitizeName("${track.name} - ${track.artistText}")
        val ext = audio.extension.lowercase().ifBlank { "mp3" }
        val mime = when (ext) {
            "flac" -> "audio/flac"
            "m4a", "aac" -> "audio/mp4"
            "ogg" -> "audio/ogg"
            "wav" -> "audio/wav"
            else -> "audio/mpeg"
        }
        fun insert(
            collection: Uri,
            relativePath: String,
            displayName: String,
            mimeType: String,
            write: (java.io.OutputStream) -> Unit,
        ): String {
          var uri: Uri? = null
          return try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                if (collection == MediaStore.Audio.Media.EXTERNAL_CONTENT_URI) {
                    put(MediaStore.Audio.Media.TITLE, track.name)
                    put(MediaStore.Audio.Media.ARTIST, track.artistText)
                    put(MediaStore.Audio.Media.ALBUM, track.album)
                    if (track.durationMs > 0) {
                        put(MediaStore.Audio.Media.DURATION, track.durationMs)
                    }
                }
            }
            uri = ctx.contentResolver.insert(collection, values)
                ?: return ""
            ctx.contentResolver.openOutputStream(uri)?.use(write)
                ?: throw IllegalStateException("openOutputStream null")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            ctx.contentResolver.update(uri, values, null, null)
            uri.toString()
          } catch (e: Exception) {
            // insert 本身也可能抛（如主目录不允许），一并兜底
            Log.w("DownloadManager", "publishToPublic insert failed: $displayName", e)
            uri?.let { try { ctx.contentResolver.delete(it, null, null) } catch (_: Exception) {} }
            ""
          }
        }
        val audioUri = if (audio.exists()) insert(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            "${Environment.DIRECTORY_MUSIC}/$folder",
            "$baseName.$ext", mime,
        ) { out -> audio.inputStream().use { it.copyTo(out) } } else ""
        val coverUri = if (cover != null && cover.exists()) insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "${Environment.DIRECTORY_PICTURES}/$folder",
            "$baseName.jpg", "image/jpeg",
        ) { out -> cover.inputStream().use { it.copyTo(out) } } else ""
        val lyricUri = if (lyricJson != null && lyricJson.exists()) insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            "${Environment.DIRECTORY_DOWNLOADS}/$folder",
            "$baseName.lrc", "text/plain",
        ) { out ->
            // 私有歌词是 JSON 行，导出成标准 LRC 文本
            val arr = JSONArray(
                BoundedIo.readFileTextCapped(lyricJson, 4 * 1024 * 1024)
                    ?: throw IllegalStateException("歌词文件过大"),
            )
            val sb = StringBuilder()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val ms = o.optLong("t")
                sb.append("[%02d:%02d.%02d]".format(
                    ms / 60000, (ms % 60000) / 1000, (ms % 1000) / 10,
                )).append(o.optString("text")).append('\n')
            }
            out.write(sb.toString().toByteArray())
        } else ""
        return Triple(audioUri, coverUri, lyricUri)
    }

    private fun gd(): GdApi {
        gd?.let { return it }
        // 只读自建：Store 只被读设置（音源地址等），绝不经它写盘，
        // 避免与 AppViewModel 的 Store 实例互相覆盖。
        val created = GdApi(Store(appContext!!))
        gd = created
        return created
    }

    // ---------- 查询 ----------
    fun itemOf(key: String): DownloadItem? = _items.value.firstOrNull { it.key == key }

    /**
     * 按曲目身份取下载记录：key 命中还须同一首歌（sameSong）。
     * id="0" 多首共用 key 时只认 key 会把已下载的另一首的本地
     * 文件播给点中的歌（点上播下），宁可判未下载走在线解析。
     */
    fun itemOfTrack(track: Track): DownloadItem? =
        _items.value.firstOrNull {
            it.key == TrackIdentity.identityKey(track) && TrackIdentity.sameSong(it.track, track)
        }

    fun isDownloaded(track: Track): Boolean =
        localFile(track) != null ||
            itemOfTrack(track)?.publicUri?.isNotBlank() == true

    /**
     * 已下载音频文件（升级重下期间回退旧文件）；未下载返回 null。
     * 纯查询：未 [ensureInit] 返回 null、不建目录（旧版 audioDir()
     * 带 mkdirs 且 appContext!!，查询即写盘/可能崩）。
     */
    fun localFile(track: Track): File? {
        val ctx = appContext ?: return null
        val item = itemOfTrack(track) ?: return null
        val name = when {
            item.status == DownloadStatus.DONE && item.fileName.isNotBlank() -> item.fileName
            item.backupFileName.isNotBlank() -> item.backupFileName
            else -> return null
        }
        val f = File(File(File(ctx.filesDir, "downloads"), "audio"), name)
        if (!f.exists() || f.length() <= 0) return null
        // 完整长度校验：与落盘记录的 sizeBytes 不一致 = 截断/损坏，
        // 不交给播放器（否则播到一半/直接报错且无在线回落），
        // 返回 null 让 resolveUrl 回落在线源。升级备份文件不比对
        // （sizeBytes 是新档目标，备份是旧档）。
        val isBackup = name == item.backupFileName &&
            !(item.status == DownloadStatus.DONE && name == item.fileName)
        if (!isBackup && item.sizeBytes > 0 && f.length() != item.sizeBytes) {
            return null
        }
        return f
    }

    /**
     * 本地文件档位上限：无损格式 999；有损格式封顶 320（请求无损
     * 只拿到 MP3/AAC 时记录档 999 不可信）；格式未知（旧记录）信
     * 记录档。记录档不可信（升级中的旧文件、升级失败保留的旧文件，
     * item.br 已是新目标档）时有损只报上限 320，见 [LocalPlayback]。
     */
    private fun localTierCeiling(format: String, recordedBr: Int, trustworthy: Boolean): Int =
        when (format.uppercase()) {
            "FLAC", "ALAC", "WAV", "AIFF", "APE" -> 999
            "" -> if (trustworthy) recordedBr else 320
            else -> if (trustworthy) minOf(recordedBr, 320) else 320
        }

    /**
     * 播放本地优先对接点（纯查询、无副作用）：已下载/有播放缓存
     * 返回本地 Uri 与其档位上限，调用方据请求档决定用本地还是
     * 绕过本地在线解析升档。旧版在此顺手排队整曲缓存——预解析
     * 上一首/下一首/再下一首都会后台整曲下载耗流量，现整曲缓存
     * 只由真正开播的 [onPlaybackStarted] 触发；旧版还 ensureInit，
     * 查询即起 worker/迁移，初始化改由调用方显式做。未初始化
     * 返回 null（走在线），不崩、不写盘、不更新 LRU。
     */
    fun localPlaybackFor(context: Context, track: Track): LocalPlayback? {
        if (appContext == null) return null
        val item = itemOfTrack(track)
        // 记录档可信 = 已完成且不是「升级失败保留旧文件」
        // （后者 br 是没下成的新目标档，文件还是旧档）。
        val trustworthy = item != null &&
            item.status == DownloadStatus.DONE &&
            !item.error.startsWith("更高音质下载失败")
        // 双读：公共目录副本优先（用户在文件管理器能看到的那份），
        // 被用户删了则回落私有文件，都没有才看播放缓存/走在线
        if (item != null && item.publicUri.isNotBlank()) {
            val ok = try {
                context.contentResolver.openFileDescriptor(
                    Uri.parse(item.publicUri), "r",
                )?.use { pfd ->
                    // 公共副本长度与记录不一致视为损坏，回落私有/在线
                    val size = pfd.statSize
                    size > 0 && (item.sizeBytes <= 0 || size == item.sizeBytes)
                } ?: false
            } catch (e: Exception) { false }
            if (ok) {
                return LocalPlayback(
                    item.publicUri,
                    localTierCeiling(item.format, item.br, trustworthy),
                )
            }
        }
        val f = localFile(track)
        if (f != null && item != null) {
            return LocalPlayback(
                Uri.fromFile(f).toString(),
                localTierCeiling(item.format, item.br, trustworthy),
            )
        }
        // 流媒体播放缓存：播过落盘的直接走本地（断网可播）
        validStreamCacheEntry(track)?.let { entry ->
            val ctx = appContext ?: return null
            val file = File(
                File(File(ctx.filesDir, "downloads"), "stream-cache"),
                entry.fileName,
            )
            return LocalPlayback(
                Uri.fromFile(file).toString(),
                localTierCeiling(entry.format, entry.br, trustworthy = true),
            )
        }
        return null
    }

    /** [localPlaybackFor] 的 Uri-only 兼容口（同样纯查询）。 */
    fun localUriFor(context: Context, track: Track): String? =
        localPlaybackFor(context, track)?.uri

    /** 带本地文件路径的 Track 副本（下载页离线播放队列用，纯查询）。 */
    fun localTrack(item: DownloadItem): Track {
        val ctx = appContext ?: return item.track
        val audio = localFile(item.track)
        val cover = item.coverFileName.takeIf { it.isNotBlank() }
            ?.let {
                File(File(File(ctx.filesDir, "downloads"), "covers"), it)
            }?.takeIf { it.exists() }
        return item.track.copy(
            localUri = audio?.let { Uri.fromFile(it).toString() } ?: item.track.localUri,
            coverUrl = item.track.coverUrl.ifBlank {
                cover?.let { Uri.fromFile(it).toString() } ?: ""
            },
        )
    }

    fun coverFile(item: DownloadItem): File? {
        // 纯查询：未 ensureInit 时（如下载页首帧）返回 null，不崩不建目录
        val ctx = appContext ?: return null
        return item.coverFileName.takeIf { it.isNotBlank() }
            ?.let {
                File(File(File(ctx.filesDir, "downloads"), "covers"), it)
            }?.takeIf { it.exists() }
    }

    /**
     * 离线歌词对接点（纯查询）：下载时一并落盘的歌词行；
     * 没有/未初始化返回 null 走在线。context 仅为 API 兼容保留。
     */
    fun localLyrics(context: Context, track: Track): List<LyricLine>? {
        val ctx = appContext ?: return null
        val item = itemOfTrack(track) ?: return null
        if (item.lyricFileName.isBlank()) return null
        val f = File(
            File(File(ctx.filesDir, "downloads"), "lyrics"),
            item.lyricFileName,
        )
        if (!f.exists()) return null
        return try {
            val arr = JSONArray(
                BoundedIo.readFileTextCapped(f, 4 * 1024 * 1024)
                    ?: return emptyList(),
            )
            val lines = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                LyricLine(o.optLong("t"), o.optString("text"), o.optString("tr"))
            }
            lines.takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        }
    }

    fun activeCount(): Int = _items.value.count { it.isActive }

    /**
     * 存储占用统计：会遍历下载目录，调用方须在 IO 线程调用。
     * 未 ensureInit 时返回全零占位，不抛 NPE（下载页首帧安全）。
     */
    fun storageInfo(): DownloadStorageInfo {
        val ctx = appContext ?: return DownloadStorageInfo(0, 0, 0, 0, 0, 0)
        val done = _items.value.filter { it.status == DownloadStatus.DONE }
        // 私有目录实测：只算真实存在的已下载文件（记录 sizeBytes
        // 可能与文件不一致/文件已丢，按记录算会虚报）
        val privateDoneBytes = done.sumOf { item ->
            val f = item.fileName.takeIf { it.isNotBlank() }
                ?.let { File(audioDir(), it) }
            if (f != null && f.exists()) f.length() else 0L
        }
        // 公共目录副本：与私有同内容双份占用，按记录大小计
        // （MediaStore 逐个 stat 太贵，且大小与私有一致）
        val publicBytes = done
            .filter { it.publicUri.isNotBlank() }
            .sumOf { it.sizeBytes }
        val doneBytes = privateDoneBytes + publicBytes
        val partBytes = audioDir().listFiles()
            ?.filter { it.name.endsWith(".part") }?.sumOf { it.length() } ?: 0
        val privateTotal = rootDir().walkTopDown()
            .filter { it.isFile }.sumOf { it.length() }
        val total = privateTotal + publicBytes
        val free = try {
            android.os.StatFs(ctx.filesDir.path).availableBytes
        } catch (e: Exception) {
            0L
        }
        val (cacheCount, cacheBytes) = streamCacheInfo()
        return DownloadStorageInfo(
            doneCount = done.size,
            doneBytes = doneBytes,
            partBytes = partBytes,
            // other = 私有目录里非已下载/非未完成/非播放缓存的部分
            // （封面/歌词/元数据/残留）；组件和 = total，不双算不漏算
            otherBytes = (privateTotal - privateDoneBytes - partBytes -
                cacheBytes).coerceAtLeast(0),
            totalBytes = total,
            freeBytes = free,
            cacheBytes = cacheBytes,
            cacheCount = cacheCount,
            publicBytes = publicBytes,
        )
    }

    // ---------- 设置 ----------
    fun setQuality(br: Int) {
        _settings.value = _settings.value.copy(br = br)
        saveMeta()
    }

    fun setWifiOnly(on: Boolean) {
        _settings.value = _settings.value.copy(wifiOnly = on)
        saveMeta()
        if (!on) {
            updateItems { list ->
                list.map {
                    if (it.status == DownloadStatus.WAITING_WIFI)
                        it.copy(status = DownloadStatus.QUEUED) else it
                }
            }
            saveMeta()
            wakeWifiWaiter()
            kickWorker()
            startServiceIfActive()
        }
    }

    fun setFolder(name: String) {
        val clean = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "")
            .ifBlank { "FlymeMusic" }
        _settings.value = _settings.value.copy(folder = clean)
        saveMeta()
    }

    /** 给用户看的保存路径。 */
    fun publicPathText(): String = "Music/${_settings.value.folder}"

    /** 纯查询：用传入 context 判 WiFi，不顺手 ensureInit 起 worker。 */
    fun isWifiNow(context: Context): Boolean = hasWifi(context)

    /** 省流模式（设置页同步）：开启时下载强制仅 WiFi。 */
    @Volatile var dataSaver: Boolean = false

    private fun wifiOnlyEffective(): Boolean =
        _settings.value.wifiOnly || dataSaver

    private fun isWifi(): Boolean = appContext?.let { hasWifi(it) } ?: false

    private fun hasWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        // 查全部网络而非 activeNetwork：开 VPN 时 active 是 VPN
        // 网络（无 WIFI transport），旧版在 WiFi+VPN 下误判移动
        // 网络、下载永远等 WiFi。
        return try {
            cm.allNetworks.any { network ->
                val caps = cm.getNetworkCapabilities(network) ?: return@any false
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        } catch (e: Exception) {
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }
    }

    private fun registerNetworkCallback() {
        val ctx = appContext ?: return
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = onNetworkChanged()
                override fun onLost(network: Network) = onNetworkChanged()
                override fun onCapabilitiesChanged(
                    network: Network,
                    caps: NetworkCapabilities,
                ) = onNetworkChanged()
            })
        } catch (e: Exception) { /* 回调注册失败时靠 worker 轮询兜底 */ }
    }

    private fun onNetworkChanged() {
        if (!wifiOnlyEffective()) return
        if (isWifi()) {
            var changed = false
            updateItems { list ->
                list.map {
                    if (it.status == DownloadStatus.WAITING_WIFI) {
                        changed = true
                        it.copy(status = DownloadStatus.QUEUED)
                    } else it
                }
            }
            if (changed) {
                saveMeta()
                wakeWifiWaiter()
                kickWorker()
                startServiceIfActive()
            }
        } else if (currentKey != null && currentJob?.isActive == true) {
            // WiFi 断开切移动网络：立即中断当前下载（旧版靠下载
            // 循环 2 秒轮询才发现，期间已走移动流量）
            interruptReason = "wifi"
            currentJob?.cancel()
        }
    }

    fun setStreamCacheEnabled(on: Boolean) {
        _settings.value = _settings.value.copy(streamCacheEnabled = on)
        saveMeta()
    }

    fun setStreamCacheMaxMb(mb: Int) {
        _settings.value = _settings.value.copy(
            streamCacheMaxMb = mb.coerceIn(64, 8192))
        saveMeta()
        scope.launch { trimStreamCache() }
    }

    fun setAutoDownloadFavorites(on: Boolean) {
        _settings.value = _settings.value.copy(autoDownloadFavorites = on)
        saveMeta()
    }

    /**
     * 自动下载收藏入口：开关开着时把收藏里的在线歌补进下载队列
     * （已下载/已排队由 enqueue 内部跳过）。UI 在收藏变化时调用；
     * 开关关着返回 null。本地歌自动跳过。
     */
    fun autoDownloadFavorites(
        context: Context, favorites: List<Track>, gdApi: GdApi? = null,
    ): EnqueueResult? {
        ensureInit(context, gdApi)
        if (!_settings.value.autoDownloadFavorites) return null
        val online = favorites.filter { it.source != "local" }
        if (online.isEmpty()) return null
        return enqueue(context, online, gdApi)
    }

    // ---------- 流媒体播放缓存 ----------
    //
    // 直链是限时签名的，缓存键只能是歌曲身份（identityKey，id 无效时拼歌名歌手，
    // source:id），文件落 filesDir/downloads/stream-cache/，
    // 索引 stream-cache.json。命中时 localPlaybackFor 直接给
    // file://，播放零网络；整曲下载只由真正开播触发（见
    // onPlaybackStarted，码率取播放档与下载档较小者、封顶 320k
    // 省空间，无损党请用正式下载），预解析/查询不触发。与正式
    // 下载的区别：不发布公共目录、
    // 不下封面歌词、超上限 LRU 淘汰、清缓存不影响下载。

    private data class StreamCacheEntry(
        val track: Track,
        val fileName: String,
        val sizeBytes: Long,
        val format: String,
        val br: Int,
        val cachedAt: Long,
        val lastUsedAt: Long,
    )

    private fun streamCacheDir(): File =
        File(rootDir(), "stream-cache").apply { mkdirs() }
    private fun streamCacheIndexFile(): File =
        File(rootDir().apply { mkdirs() }, "stream-cache.json")

    private val streamCache = mutableMapOf<String, StreamCacheEntry>()
    private val _cachedKeys = MutableStateFlow<Set<String>>(emptySet())
    /** 已有播放缓存的歌曲 key 集合（离线筛选/徽标用）。 */
    val cachedKeys: StateFlow<Set<String>> = _cachedKeys
    private val cacheInFlight = mutableSetOf<String>()
    private val cacheCooldownUntil = mutableMapOf<String, Long>()
    private val cacheMutex = kotlinx.coroutines.sync.Mutex()

    private fun publishCachedKeys() {
        synchronized(lock) { _cachedKeys.value = streamCache.keys.toSet() }
    }

    private fun loadStreamCache() {
        try {
            val f = streamCacheIndexFile()
            if (!f.exists()) return
            val arr = AtomicJsonFile.readJsonObject(f)
                .optJSONArray("entries") ?: return
            synchronized(lock) {
                streamCache.clear()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val track = o.optJSONObject("track")?.let {
                        runCatching { Track.fromJson(it) }.getOrNull()
                    } ?: continue
                    val fileName = o.optString("fileName")
                    val file = File(streamCacheDir(), fileName)
                    // 索引与文件对不上（被清/截断）直接丢弃，不给播放器坏文件
                    if (fileName.isBlank() || !file.exists() ||
                        file.length() <= 0 ||
                        (o.optLong("sizeBytes") > 0 &&
                            file.length() != o.optLong("sizeBytes"))
                    ) continue
                    // 旧版本落盘的试听片段：删文件不进索引，
                    // 否则离线一直播 1 分钟且永不重解析
                    if (isPreviewFile(track, file)) {
                        file.delete()
                        continue
                    }
                    streamCache[TrackIdentity.identityKey(track)] = StreamCacheEntry(
                        track = track, fileName = fileName,
                        sizeBytes = file.length(),
                        format = o.optString("format"),
                        br = o.optInt("br", 320),
                        cachedAt = o.optLong("cachedAt"),
                        lastUsedAt = o.optLong("lastUsedAt"),
                    )
                }
            }
            publishCachedKeys()
        } catch (e: Exception) {
            Log.w("DownloadManager", "loadStreamCache failed", e)
        }
    }

    @Synchronized
    private fun saveStreamCacheIndex() {
        if (appContext == null) return
        try {
            val entries = synchronized(lock) { streamCache.values.toList() }
            val root = JSONObject().put("entries", JSONArray(entries.map { e ->
                JSONObject()
                    .put("track", e.track.toJson())
                    .put("fileName", e.fileName)
                    .put("sizeBytes", e.sizeBytes)
                    .put("format", e.format)
                    .put("br", e.br)
                    .put("cachedAt", e.cachedAt)
                    .put("lastUsedAt", e.lastUsedAt)
            }))
            AtomicJsonFile.writeText(streamCacheIndexFile(), root.toString())
        } catch (e: Exception) { /* 索引写失败下次变更再写 */ }
    }

    /** 纯查询：索引在且文件完整才算已缓存（坏索引不算、不在此清理）。 */
    fun isStreamCached(track: Track): Boolean =
        validStreamCacheEntry(track) != null

    /** 离线可用（纯查询）：本地文件 / 已下载 / 有播放缓存。 */
    fun isOfflineAvailable(track: Track): Boolean =
        track.source == "local" || track.localUri.isNotBlank() ||
            isDownloaded(track) || isStreamCached(track)

    /**
     * 播放缓存有效条目（纯查询）：文件缺失/截断返回 null 走在线，
     * 不清索引、不写 LRU——旧版查询即删索引+写盘，预解析问一遍
     * 下一首就改一遍状态。坏索引清理与 LRU 更新只在真正开播的
     * [onPlaybackStarted]/排队缓存的动作路径做。
     */
    private fun validStreamCacheEntry(track: Track): StreamCacheEntry? {
        val ctx = appContext ?: return null
        val entry = synchronized(lock) { streamCache[TrackIdentity.identityKey(track)] } ?: return null
        // 共用 key 的另一首的播放缓存绝不能播给点中的歌
        if (!TrackIdentity.sameSong(entry.track, track)) return null
        val f = File(
            File(File(ctx.filesDir, "downloads"), "stream-cache"),
            entry.fileName,
        )
        if (!f.exists() || f.length() <= 0 || f.length() != entry.sizeBytes) {
            return null
        }
        return entry
    }

    /** 播放缓存的歌曲（最近使用在前，纯查询），离线页/曲库离线筛选共用。 */
    fun streamCacheTracks(): List<Track> {
        val ctx = appContext ?: return emptyList()
        val entries = synchronized(lock) { streamCache.values.toList() }
        return entries.sortedByDescending { it.lastUsedAt }.mapNotNull { e ->
            val f = File(
                File(File(ctx.filesDir, "downloads"), "stream-cache"),
                e.fileName,
            )
            if (f.exists() && f.length() == e.sizeBytes) {
                e.track.copy(localUri = Uri.fromFile(f).toString())
            } else null
        }
    }

    /** (首数, 字节数)，走索引不遍历目录。 */
    fun streamCacheInfo(): Pair<Int, Long> = synchronized(lock) {
        streamCache.size to streamCache.values.sumOf { it.sizeBytes }
    }

    fun removeStreamCache(key: String) {
        val entry = synchronized(lock) { streamCache.remove(key) } ?: return
        File(streamCacheDir(), entry.fileName).delete()
        publishCachedKeys()
        saveStreamCacheIndex()
    }

    /** 清空播放缓存，返回释放字节。正式下载不受影响。 */
    fun clearStreamCache(): Long {
        if (appContext == null) return 0
        val entries = synchronized(lock) {
            val list = streamCache.values.toList()
            streamCache.clear()
            list
        }
        var freed = 0L
        entries.forEach { e ->
            val f = File(streamCacheDir(), e.fileName)
            freed += f.length()
            f.delete()
        }
        // 残留 .part 一并清
        streamCacheDir().listFiles()?.forEach { f ->
            if (f.name.endsWith(".part")) { freed += f.length(); f.delete() }
        }
        publishCachedKeys()
        saveStreamCacheIndex()
        return freed
    }

    /** 超上限按 lastUsedAt 从旧到新淘汰（刚缓存的不会被自己挤掉）。 */
    private fun trimStreamCache(keepKey: String? = null) {
        val maxBytes = _settings.value.streamCacheMaxMb * 1024L * 1024L
        var changed = false
        while (true) {
            val entries = synchronized(lock) { streamCache.values.toList() }
            val total = entries.sumOf { it.sizeBytes }
            if (total <= maxBytes || entries.size <= 1) break
            val victim = entries.filter { TrackIdentity.identityKey(it.track) != keepKey }
                .minByOrNull { it.lastUsedAt } ?: break
            synchronized(lock) { streamCache.remove(TrackIdentity.identityKey(victim.track)) }
            File(streamCacheDir(), victim.fileName).delete()
            changed = true
        }
        if (changed) {
            publishCachedKeys()
            saveStreamCacheIndex()
        }
    }

    /**
     * 真正开播通知（整曲播放缓存的唯一触发口）：PlayerController
     * 在当前曲真正出声/无缝过渡到新曲时调用，预解析上一首/下一首
     * 只解析直链、绝不经此后台整曲下载。播的是本地文件只更新
     * 播放缓存 LRU（查询路径已改纯函数，LRU 在此动作路径写）；
     * 播的是在线直链才排队整曲缓存，码率取播放档与下载档较小者
     * （再封顶 320k 省空间）：省流/低音质播放不为缓存多下高码率，
     * 下载档低时也不超用户给下载定的档。已有可用缓存不自动
     * 升级重下（省流量）；排队 30 秒后仍在播同一首才真下载。
     */
    fun onPlaybackStarted(
        context: Context, track: Track, playbackBr: Int, playedUri: String?,
    ) {
        ensureInit(context)
        // 任何切歌都更新「当前曲」标记，待执行的流缓存据此取消
        lastPlayedCacheKey = TrackIdentity.identityKey(track)
        if (track.source == "local") return
        if (playedUri != null &&
            (playedUri.startsWith("file:") || playedUri.startsWith("content:"))
        ) {
            touchStreamCache(track, playedUri)
            return
        }
        maybeScheduleStreamCache(track, playbackBr)
    }

    /** 真正播了播放缓存文件才更新 LRU（节流 1 分钟写一次盘）。 */
    private fun touchStreamCache(track: Track, playedUri: String) {
        val entry = validStreamCacheEntry(track) ?: return
        val ctx = appContext ?: return
        val file = File(
            File(File(ctx.filesDir, "downloads"), "stream-cache"),
            entry.fileName,
        )
        if (Uri.fromFile(file).toString() != playedUri) return
        val now = System.currentTimeMillis()
        if (now - entry.lastUsedAt <= 60_000) return
        synchronized(lock) {
            streamCache[TrackIdentity.identityKey(track)]?.let {
                streamCache[TrackIdentity.identityKey(track)] = it.copy(lastUsedAt = now)
            }
        }
        saveStreamCacheIndex()
    }

    /** 坏掉的播放缓存索引清理（只在动作路径调用，查询不清理）。 */
    private fun dropCorruptStreamCacheEntry(track: Track) {
        val hasEntry = synchronized(lock) { TrackIdentity.identityKey(track) in streamCache }
        if (hasEntry && validStreamCacheEntry(track) == null) {
            synchronized(lock) { streamCache.remove(TrackIdentity.identityKey(track)) }
            publishCachedKeys()
            saveStreamCacheIndex()
        }
    }

    /**
     * 真正开播的在线曲后台排队整曲缓存。克制原则：
     * 开关关/本地歌/已下载/已有不低于目标档的缓存/冷却中/
     * 队列已满/仅 WiFi 且不在 WiFi 一律不排；串行下载不与正式
     * 下载抢 GD 闸门之外的并发。注意：首播会多一份后台流量
     * （播放流 + 缓存流各一份），这是换取下次离线可播的代价，
     * 下载页开关可关。码率 = min(播放档, 下载档, 320)。
     */
    @Volatile private var lastPlayedCacheKey: String = ""

    private fun maybeScheduleStreamCache(track: Track, playbackBr: Int) {
        lastPlayedCacheKey = TrackIdentity.identityKey(track)
        if (!_settings.value.streamCacheEnabled) return
        if (track.source == "local") return
        if (isDownloaded(track)) return
        if (wifiOnlyEffective() && !isWifi()) return
        dropCorruptStreamCacheEntry(track)
        val br = minOf(playbackBr, _settings.value.br, 320)
        if (br <= 0) return
        // 已有可用缓存就不重下（低档也不自动升级：升级等于整首
        // 再下一份流量，用户正式下载时自然拿到目标档）
        val existing = validStreamCacheEntry(track)
        if (existing != null) return
        synchronized(lock) {
            if (TrackIdentity.identityKey(track) in cacheInFlight) return
            if (cacheInFlight.size >= 8) return
            val until = cacheCooldownUntil[TrackIdentity.identityKey(track)] ?: 0L
            if (System.currentTimeMillis() < until) return
            cacheInFlight += TrackIdentity.identityKey(track)
        }
        scope.launch {
            // 延后 30 秒且复查仍在播同一首：快速切歌/试听不整曲
            // 下载，避免首播双倍流量花在没听完的歌上；也让路
            // 当前歌曲的直链解析（GD 全局闸门只有 2 并发）
            delay(30_000)
            if (lastPlayedCacheKey != TrackIdentity.identityKey(track)) {
                synchronized(lock) {
                    cacheInFlight -= TrackIdentity.identityKey(track)
                }
                return@launch
            }
            cacheMutex.lock()
            try {
                cacheStreamOne(track, br)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                synchronized(lock) {
                    cacheCooldownUntil[TrackIdentity.identityKey(track)] =
                        System.currentTimeMillis() + 10 * 60_000L
                }
            } finally {
                cacheMutex.unlock()
                synchronized(lock) { cacheInFlight -= TrackIdentity.identityKey(track) }
            }
        }
    }

    private suspend fun cacheStreamOne(track: Track, br: Int) {
        // 排队期间可能已被正式下载/关开关/切到移动网络，复查；
        // 目标档在排队时已按 min(播放档, 下载档, 320) 定好，
        // 排队期间改设置不追改这一首（下一首真播再按新档）。
        if (!_settings.value.streamCacheEnabled) return
        if (isDownloaded(track)) return
        dropCorruptStreamCacheEntry(track)
        val existing = validStreamCacheEntry(track)
        if (existing != null) return
        if (wifiOnlyEffective() && !isWifi()) return
        val url = gd().streamUrl(track.copy(localUri = ""), br)
        if (url.startsWith("file:") || url.startsWith("content:")) return
        val part = File(streamCacheDir(), "${hashOf(TrackIdentity.identityKey(track))}.part")
        part.delete() // 缓存不做断点续传，半成品直接丢
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", Http.UA)
        conn.setRequestProperty("Referer", "https://www.bilibili.com/")
        conn.setRequestProperty("Accept", "*/*")
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("播放缓存下载失败 HTTP $code")
            }
            val contentType = conn.contentType ?: ""
            if (contentType.contains("text/html") ||
                contentType.contains("application/json")
            ) {
                throw IllegalStateException("播放缓存返回的不是音频")
            }
            val declared = conn.contentLengthLong
            // 单曲上限与总上限取小：一首歌不能吃掉整个缓存额度
            val maxBytes = minOf(
                _settings.value.streamCacheMaxMb * 1024L * 1024L,
                MAX_STREAM_CACHE_TRACK_BYTES,
            )
            if (declared > maxBytes) return // 单曲超上限不缓存
            var written = 0L
            val head = ByteArray(16)
            var headLen = 0
            conn.inputStream.use { input ->
                FileOutputStream(part).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (headLen < head.size) {
                            val take = minOf(n, head.size - headLen)
                            System.arraycopy(buf, 0, head, headLen, take)
                            headLen += take
                            if (headLen >= 1 &&
                                (head[0] == '<'.code.toByte() ||
                                    head[0] == '{'.code.toByte())
                            ) {
                                throw IllegalStateException("播放缓存返回错误页")
                            }
                        }
                        output.write(buf, 0, n)
                        written += n
                        if (written > maxBytes) {
                            throw IllegalStateException("播放缓存单曲超上限")
                        }
                    }
                }
            }
            if (declared >= 0 && written != declared) {
                throw IllegalStateException("播放缓存下载不完整")
            }
            if (written < 10 * 1024) {
                throw IllegalStateException("播放缓存文件异常（过小）")
            }
            if (isPreviewFile(track, part)) {
                throw IllegalStateException("播放缓存拿到的是试听片段，已丢弃")
            }
            val ext = detectExt(head, headLen, contentType, url)
            val fileName = "${hashOf(TrackIdentity.identityKey(track))}.$ext"
            val target = File(streamCacheDir(), fileName)
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            if (target.length() != written) {
                target.delete()
                throw IllegalStateException("播放缓存落盘不完整")
            }
            // 升级重缓存换了扩展名时删旧文件（下载失败走 catch，
            // 旧低档缓存仍在、仍可离线播，不先删后下）
            val oldEntry = synchronized(lock) { streamCache[TrackIdentity.identityKey(track)] }
            if (oldEntry != null && oldEntry.fileName != fileName) {
                File(streamCacheDir(), oldEntry.fileName).delete()
            }
            val now = System.currentTimeMillis()
            synchronized(lock) {
                streamCache[TrackIdentity.identityKey(track)] = StreamCacheEntry(
                    track = track.copy(localUri = ""),
                    fileName = fileName, sizeBytes = written,
                    format = ext.uppercase(), br = br,
                    cachedAt = now, lastUsedAt = now,
                )
                cacheCooldownUntil.remove(TrackIdentity.identityKey(track))
            }
            publishCachedKeys()
            saveStreamCacheIndex()
            trimStreamCache(keepKey = TrackIdentity.identityKey(track))
        } catch (e: Exception) {
            part.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    // ---------- 入队 / 队列操作 ----------
    /**
     * 单曲与歌单批量共用入队口。已下载且音质不低于请求档的跳过；
     * 已下载但请求更高音质的保留旧文件重下（失败不丢旧文件）。
     */
    fun enqueue(context: Context, tracks: List<Track>, gdApi: GdApi? = null): EnqueueResult {
        ensureInit(context, gdApi)
        val br = _settings.value.br
        var added = 0; var alreadyDone = 0; var alreadyQueued = 0; var skippedLocal = 0
        synchronized(lock) {
            val list = _items.value.toMutableList()
            for (track in TrackIdentity.distinctSameSong(tracks)) {
                if (track.source == "local" ||
                    (track.localUri.isNotBlank() && itemOfTrack(track) == null)
                ) {
                    skippedLocal++
                    continue
                }
                val idx = list.indexOfFirst {
                    TrackIdentity.sameSong(it.track, track)
                }
                if (idx < 0) {
                    list.add(DownloadItem(track, DownloadStatus.QUEUED, br))
                    added++
                    continue
                }
                val old = list[idx]
                when (old.status) {
                    DownloadStatus.DONE -> {
                        val upgradeFailed = old.error.startsWith("更高音质下载失败")
                        if (old.br >= br && !upgradeFailed) {
                            alreadyDone++
                        } else {
                            // 换档重下不能拿旧档的 .part 续传拼接
                            if (old.br != br) partFile(TrackIdentity.identityKey(track)).delete()
                            list[idx] = old.copy(
                                status = DownloadStatus.QUEUED, br = br,
                                progress = 0f, downloadedBytes = 0, totalBytes = 0,
                                error = "", backupFileName = old.fileName,
                                etag = "", lastModified = "",
                            )
                            added++
                        }
                    }
                    DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                        if (old.br != br) partFile(TrackIdentity.identityKey(track)).delete()
                        list[idx] = old.copy(
                            status = DownloadStatus.QUEUED, br = br, error = "",
                            etag = if (old.br != br) "" else old.etag,
                            lastModified = if (old.br != br) "" else old.lastModified,
                            totalBytes = if (old.br != br) 0 else old.totalBytes,
                        )
                        added++
                    }
                    else -> alreadyQueued++
                }
            }
            _items.value = list
        }
        saveMeta()
        if (added > 0) {
            kickWorker()
            startServiceIfActive()
        }
        return EnqueueResult(added, alreadyDone, alreadyQueued, skippedLocal)
    }

    fun pause(key: String) {
        if (currentKey == key) {
            interruptReason = "pause"
            currentJob?.cancel()
            updateItem(key) { it.copy(status = DownloadStatus.PAUSED) }
        } else {
            updateItem(key) {
                if (it.status == DownloadStatus.QUEUED ||
                    it.status == DownloadStatus.WAITING_WIFI
                ) it.copy(status = DownloadStatus.PAUSED) else it
            }
        }
        saveMeta()
    }

    fun resume(context: Context, key: String, gdApi: GdApi? = null) {
        ensureInit(context, gdApi)
        updateItem(key) {
            if (it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED)
                it.copy(status = DownloadStatus.QUEUED, error = "") else it
        }
        saveMeta()
        kickWorker()
        startServiceIfActive()
    }

    /** 通知栏「暂停」：暂停全部活跃下载（当前中断、排队/等 WiFi 转暂停）。 */
    fun pauseAllActive() {
        _items.value.filter { it.isActive }.map { it.key }
            .forEach { pause(it) }
        wakeWifiWaiter()
    }

    /** 通知栏「取消」：删除全部活跃下载条目及临时文件（已下载不动）。 */
    fun cancelAllActive() {
        _items.value.filter { it.isActive }.map { it.key }
            .forEach { remove(it) }
        wakeWifiWaiter()
    }

    /** 删除一条：取消进行中的下载并删音频/封面/歌词/临时文件。 */
    fun remove(key: String) {
        val item = itemOf(key) ?: return
        if (currentKey == key) {
            interruptReason = "cancel"
            currentJob?.cancel()
            // 临时文件由 worker 的中断处理删除，避免与写入竞态
        } else {
            partFile(key).delete()
        }
        listOf(item.fileName, item.backupFileName)
            .filter { it.isNotBlank() }.distinct()
            .forEach { File(audioDir(), it).delete() }
        // 公共目录副本一并删除（用户明确删下载）
        listOf(item.publicUri, item.publicCoverUri, item.publicLyricUri)
            .filter { it.isNotBlank() }
            .forEach { uri ->
                try {
                    appContext?.contentResolver?.delete(Uri.parse(uri), null, null)
                } catch (e: Exception) { /* 已被用户删掉则忽略 */ }
            }
        if (item.coverFileName.isNotBlank()) File(coverDir(), item.coverFileName).delete()
        if (item.lyricFileName.isNotBlank()) File(lyricDir(), item.lyricFileName).delete()
        // 用户明确删下载：播放缓存副本一并删，免得删了还能离线播
        removeStreamCache(key)
        synchronized(lock) { _items.value = _items.value.filter { it.key != key } }
        saveMeta()
    }

    /** 删除全部已下载（进行中的队列不动）。返回删除首数。 */
    fun clearDownloaded(): Int {
        val done = _items.value.filter { it.status == DownloadStatus.DONE }
        done.forEach { remove(it.key) }
        return done.size
    }

    /**
     * 清理残留：不被任何记录引用的音频/封面/歌词文件
     * （含已删除条目的 .part、旧版残留）。返回 (文件数, 释放字节)。
     */
    fun cleanupOrphans(): Pair<Int, Long> {
        val keepAudio = mutableSetOf<String>()
        val keepCover = mutableSetOf<String>()
        val keepLyric = mutableSetOf<String>()
        for (item in _items.value) {
            if (item.fileName.isNotBlank()) keepAudio += item.fileName
            if (item.backupFileName.isNotBlank()) keepAudio += item.backupFileName
            if (item.status != DownloadStatus.DONE) {
                keepAudio += "${hashOf(item.key)}.part"
            }
            if (item.coverFileName.isNotBlank()) keepCover += item.coverFileName
            if (item.lyricFileName.isNotBlank()) keepLyric += item.lyricFileName
        }
        var count = 0; var freed = 0L
        fun sweep(dir: File, keep: Set<String>) {
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name !in keep) {
                    freed += f.length()
                    if (f.delete()) count++
                }
            }
        }
        sweep(audioDir(), keepAudio)
        sweep(coverDir(), keepCover)
        sweep(lyricDir(), keepLyric)
        // 播放缓存目录：只保留索引引用的文件（.part 残留一并清）
        val keepCache = synchronized(lock) {
            streamCache.values.map { it.fileName }.toSet()
        }
        sweep(streamCacheDir(), keepCache)
        return count to freed
    }

    // ---------- worker ----------
    private fun startServiceIfActive() {
        val ctx = appContext ?: return
        if (activeCount() > 0) DownloadService.start(ctx)
    }

    private fun kickWorker() {
        synchronized(lock) {
            if (workerJob?.isActive == true) return
            if (_items.value.none { it.isActive }) return
            workerJob = scope.launch { workerLoop() }
        }
    }

    private suspend fun workerLoop() {
        try {
            while (coroutineContext.isActive) {
                val next = _items.value.firstOrNull {
                    it.status == DownloadStatus.QUEUED ||
                        it.status == DownloadStatus.WAITING_WIFI
                } ?: break
                if (wifiOnlyEffective() && !isWifi()) {
                    updateItems { list ->
                        list.map {
                            if (it.status == DownloadStatus.QUEUED)
                                it.copy(status = DownloadStatus.WAITING_WIFI) else it
                        }
                    }
                    saveMeta()
                    // 低耗等 WiFi：停前台服务（不保活、不占通知），
                    // worker 挂起等网络回调唤醒；60 秒超时兜底复查
                    // （回调丢失时不永久卡死）。旧版 4 秒轮询 +
                    // 前台服务常驻等 WiFi，整夜耗电。
                    appContext?.let { DownloadService.stop(it) }
                    val waiter = CompletableDeferred<Unit>()
                    wifiWaiter = waiter
                    kotlinx.coroutines.withTimeoutOrNull(60_000) {
                        waiter.await()
                    }
                    if (wifiWaiter === waiter) wifiWaiter = null
                    continue
                }
                if (next.status == DownloadStatus.WAITING_WIFI) {
                    updateItem(next.key) { it.copy(status = DownloadStatus.QUEUED) }
                }
                val job = scope.async { downloadOne(next.key) }
                synchronized(lock) { currentJob = job }
                try {
                    job.await()
                } catch (e: CancellationException) {
                    // 单曲中断（暂停/取消）已在 downloadOne 内落状态，继续下一首
                    if (!coroutineContext.isActive) throw e
                } finally {
                    synchronized(lock) { if (currentJob === job) currentJob = null }
                }
            }
        } finally {
            synchronized(lock) { workerJob = null }
            // 收尾瞬间新入队的歌不能被晾着：还有活跃项就重启 worker
            if (activeCount() > 0) {
                kickWorker()
                startServiceIfActive()
            } else {
                appContext?.let { DownloadService.stop(it) }
            }
        }
    }

    private class WifiInterrupt : Exception("wifi")
    private class InvalidContent(message: String) : Exception(message)

    private suspend fun downloadOne(key: String) {
        val item = itemOf(key) ?: return
        currentKey = key
        interruptReason = null
        val part = partFile(key)
        val existing = if (part.exists()) part.length() else 0L
        updateItem(key) {
            it.copy(
                status = DownloadStatus.DOWNLOADING, error = "",
                downloadedBytes = existing,
                progress = if (it.totalBytes > 0)
                    (existing.toFloat() / it.totalBytes).coerceIn(0f, 1f) else 0f,
            )
        }
        saveMeta()
        try {
            // 直链现解析（限时签名）；清掉 localUri 防止拿到本地路径
            val url = gd().streamUrl(item.track.copy(localUri = ""), item.br)
            if (url.startsWith("file:") || url.startsWith("content:")) {
                throw IllegalStateException("这首歌只有本地文件，无需下载")
            }
            val result = downloadFile(key, url, part)
            if (result.sizeBytes < 10 * 1024) {
                part.delete()
                throw InvalidContent("下载到的文件异常（过小），可能是试听片段或错误页")
            }
            if (isPreviewFile(item.track, part)) {
                part.delete()
                throw InvalidContent(
                    "下载到的只是试听片段，已删除，稍后重试或换音质再下",
                )
            }
            val fileName = "${hashOf(key)}.${result.ext}"
            val target = File(audioDir(), fileName)
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            if (target.length() != result.sizeBytes) {
                val actual = target.length()
                target.delete()
                throw IllegalStateException(
                    "下载文件落盘不完整（$actual/${result.sizeBytes} 字节），请重试"
                )
            }
            // 封面与歌词尽力而为，失败不影响音频离线播放
            val coverName = downloadCover(item)
            val lyricName = downloadLyric(item)
            val old = itemOf(key)
            if (old != null && old.backupFileName.isNotBlank() &&
                old.backupFileName != fileName
            ) {
                File(audioDir(), old.backupFileName).delete()
            }
            // 同步到公共音乐目录（文件管理器可见），失败不影响离线播放
            val published = publishToPublic(
                item.track, target,
                coverName.takeIf { it.isNotBlank() }?.let { File(coverDir(), it) },
                lyricName.takeIf { it.isNotBlank() }?.let { File(lyricDir(), it) },
            )
            updateItem(key) {
                it.copy(
                    status = DownloadStatus.DONE, progress = 1f,
                    publicUri = published.first.ifBlank { it.publicUri },
                    publicCoverUri = published.second.ifBlank { it.publicCoverUri },
                    publicLyricUri = published.third.ifBlank { it.publicLyricUri },
                    downloadedBytes = result.sizeBytes, totalBytes = result.sizeBytes,
                    fileName = fileName, sizeBytes = result.sizeBytes,
                    format = result.ext.uppercase(),
                    coverFileName = coverName.ifBlank { it.coverFileName },
                    lyricFileName = lyricName.ifBlank { it.lyricFileName },
                    error = "", completedAt = System.currentTimeMillis(),
                    backupFileName = "",
                )
            }
        } catch (e: WifiInterrupt) {
            updateItem(key) { it.copy(status = DownloadStatus.WAITING_WIFI) }
        } catch (e: CancellationException) {
            when (interruptReason) {
                "cancel" -> part.delete()
                "wifi" -> updateItem(key) { it.copy(status = DownloadStatus.WAITING_WIFI) }
                else -> updateItem(key) {
                    if (it.status == DownloadStatus.DOWNLOADING)
                        it.copy(status = DownloadStatus.PAUSED) else it
                }
            }
            throw e
        } catch (e: Exception) {
            if (e is InvalidContent) part.delete()
            updateItem(key) {
                // 升级失败且旧文件还在：恢复已下载状态，不丢离线文件
                if (it.backupFileName.isNotBlank() &&
                    File(audioDir(), it.backupFileName).exists()
                ) {
                    it.copy(
                        status = DownloadStatus.DONE, fileName = it.backupFileName,
                        backupFileName = "", progress = 1f,
                        error = "更高音质下载失败，已保留原文件",
                    )
                } else {
                    it.copy(
                        status = DownloadStatus.FAILED,
                        error = e.message ?: "下载失败",
                    )
                }
            }
        } finally {
            currentKey = null
            saveMeta()
        }
    }

    private data class FileResult(val sizeBytes: Long, val ext: String)

    /**
     * 流式下载到 .part，支持 Range 续传并做完整校验防拼坏：
     * - 续传带 If-Range（ETag/Last-Modified）：资源已变时服务器
     *   应回 200 全量，绝不把新文件尾巴拼到旧文件头上；
     * - 206 必须校验 Content-Range 起点 == 已有字节、总长与
     *   已知总长一致、段长与 Content-Length 一致，对不上就
     *   丢弃 .part 从头重下（旧版只看 206 就追加，换源/换档/
     *   直链指向不同文件时会拼出坏文件还标 DONE）；
     * - ETag 与存档不一致且回 206（服务器忽略 If-Range）同样重下；
     * - 回 200 从头写；416 且已有字节 == 已知总长视为已下完，
     *   否则删临时文件重来。重下最多一次，防死循环。
     */
    private suspend fun downloadFile(key: String, url: String, part: File): FileResult {
        var restarted = false
        while (true) {
            val existing = if (part.exists()) part.length() else 0L
            val known = itemOf(key)
            val knownTotal = known?.totalBytes ?: 0L
            val knownEtag = known?.etag ?: ""
            val knownModified = known?.lastModified ?: ""
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", Http.UA)
            conn.setRequestProperty("Referer", "https://www.bilibili.com/")
            conn.setRequestProperty("Accept", "*/*")
            if (existing > 0) {
                conn.setRequestProperty("Range", "bytes=$existing-")
                // If-Range：资源变了就回全量 200，不拼尾巴
                val validator = knownEtag.ifBlank { knownModified }
                if (validator.isNotBlank()) {
                    conn.setRequestProperty("If-Range", validator)
                }
            }
            try {
                val code = conn.responseCode
                if (code == 416 && existing > 0) {
                    // 已有字节正好等于已知总长 = 上次其实下完了
                    if (knownTotal > 0 && existing == knownTotal) {
                        val head = ByteArray(16)
                        val headLen = part.inputStream().use { it.read(head) }
                            .coerceAtLeast(0)
                        return FileResult(
                            existing,
                            detectExt(head, headLen, conn.contentType ?: "", url),
                        )
                    }
                    if (!restarted) {
                        restarted = true
                        part.delete()
                        clearValidator(key)
                        continue
                    }
                }
                if (code !in 200..299) {
                    throw IllegalStateException(
                        "下载失败（HTTP $code），直链可能已过期，点重试重新解析"
                    )
                }
                // 续传校验：206 的 Content-Range/ETag/总长必须对得上
                var append = false
                var total = 0L
                if (code == 206 && existing > 0) {
                    val range = parseContentRange(
                        conn.getHeaderField("Content-Range"),
                    )
                    val respEtag = conn.getHeaderField("ETag") ?: ""
                    val etagMismatch = knownEtag.isNotBlank() &&
                        respEtag.isNotBlank() && respEtag != knownEtag
                    val rangeMismatch = range == null ||
                        range.first != existing ||
                        (range.third > 0 && knownTotal > 0 &&
                            range.third != knownTotal) ||
                        (range.third > 0 && range.third <= existing) ||
                        (conn.contentLengthLong > 0 &&
                            range.second >= range.first &&
                            conn.contentLengthLong !=
                                range.second - range.first + 1)
                    if (etagMismatch || rangeMismatch) {
                        if (!restarted) {
                            restarted = true
                            part.delete()
                            clearValidator(key)
                            continue
                        }
                        throw InvalidContent(
                            "续传校验失败（资源已变化），已丢弃临时文件请重试",
                        )
                    }
                    append = true
                    total = when {
                        range != null && range.third > 0 -> range.third
                        knownTotal > 0 -> knownTotal
                        conn.contentLengthLong > 0 ->
                            existing + conn.contentLengthLong
                        else -> 0L
                    }
                } else {
                    // 200 全量（不支持 Range / If-Range 判定资源已变）：
                    // 从头写，旧 .part 被截断，不拼坏
                    total = if (conn.contentLengthLong > 0) {
                        conn.contentLengthLong
                    } else 0L
                }
                // 存校验器供下次续传（ETag 优先）
                val respEtag = conn.getHeaderField("ETag") ?: ""
                val respModified = conn.getHeaderField("Last-Modified") ?: ""
                if (respEtag.isNotBlank() || respModified.isNotBlank() ||
                    total > 0
                ) {
                    updateItem(key) {
                        it.copy(
                            etag = respEtag.ifBlank { it.etag },
                            lastModified = respModified.ifBlank { it.lastModified },
                            totalBytes = if (total > 0) total else it.totalBytes,
                        )
                    }
                }
                // 单曲硬上限：无损长曲也远低于此；超限多半是直链
                // 指向了非歌曲大文件，不把手机存储写满
                if (total > MAX_TRACK_BYTES || existing > MAX_TRACK_BYTES) {
                    part.delete()
                    throw InvalidContent("下载文件异常过大，已停止下载")
                }
                val startAt = if (append) existing else 0L
                val contentType = conn.contentType ?: ""
                if (contentType.contains("text/html") ||
                    contentType.contains("application/json")
                ) {
                    throw InvalidContent("音源返回的不是音频文件（$contentType）")
                }
                var written = startAt
                val head = ByteArray(16)
                var headLen = 0
                if (append && part.exists()) {
                    part.inputStream().use { headLen = it.read(head) }
                    if (headLen < 0) headLen = 0
                }
                var lastReport = 0L
                var lastWifiCheck = System.currentTimeMillis()
                conn.inputStream.use { input ->
                    FileOutputStream(part, append).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            if (headLen < head.size) {
                                val take = minOf(n, head.size - headLen)
                                System.arraycopy(buf, 0, head, headLen, take)
                                headLen += take
                                if (headLen >= 1 && (head[0] == '<'.code.toByte() ||
                                        head[0] == '{'.code.toByte())
                                ) {
                                    throw InvalidContent("音源返回的不是音频文件（错误页）")
                                }
                            }
                            output.write(buf, 0, n)
                            written += n
                            if (written > MAX_TRACK_BYTES) {
                                throw InvalidContent("下载文件异常过大，已停止下载")
                            }
                            val now = System.currentTimeMillis()
                            if (now - lastWifiCheck > 2_000) {
                                lastWifiCheck = now
                                if (wifiOnlyEffective() && !isWifi()) {
                                    throw WifiInterrupt()
                                }
                            }
                            if (now - lastReport > 250) {
                                lastReport = now
                                updateItem(key) {
                                    it.copy(
                                        downloadedBytes = written,
                                        totalBytes = if (total > 0) total else it.totalBytes,
                                        progress = if (total > 0)
                                            (written.toFloat() / total).coerceIn(0f, 1f)
                                        else it.progress,
                                    )
                                }
                            }
                        }
                    }
                }
                // 完整长度校验（旧版读到 EOF 就当成功，连接中途断开
                // 的截断文件会被标 DONE，离线播放才发现坏）：
                // - 本次响应声明的 Content-Length 必须读满；
                // - 总长（Content-Range total / Content-Length）必须
                //   与实际落盘字节一致，多了少了都不算完成。
                val declaredSegment = conn.contentLengthLong
                val segmentRead = written - startAt
                if (declaredSegment >= 0 && segmentRead != declaredSegment) {
                    throw IllegalStateException(
                        "下载不完整（应收 $declaredSegment 字节，实收 $segmentRead），" +
                            "已保留进度，点重试续传"
                    )
                }
                if (total > 0 && written != total) {
                    if (written > total) {
                        throw InvalidContent(
                            "下载文件长度异常（应 $total 字节，实 $written），已丢弃请重试"
                        )
                    }
                    throw IllegalStateException(
                        "下载不完整（$written/$total 字节），已保留进度，点重试续传"
                    )
                }
                if (part.length() != written) {
                    throw IllegalStateException(
                        "下载落盘不完整（${part.length()}/$written 字节），点重试续传"
                    )
                }
                val ext = detectExt(head, headLen, contentType, url)
                updateItem(key) {
                    it.copy(downloadedBytes = written, totalBytes = written, progress = 1f)
                }
                return FileResult(written, ext)
            } finally {
                conn.disconnect()
            }
        }
    }

    /** 解析 Content-Range: bytes <start>-<end>/<total|*>，失败返回 null。 */
    private fun parseContentRange(header: String?): Triple<Long, Long, Long>? {
        // bytes 1024-2047/4096（total 可为 * 表示未知，记 0）
        val h = header?.trim() ?: return null
        if (!h.startsWith("bytes ")) return null
        val rangePart = h.removePrefix("bytes ").substringBefore('/')
        val totalPart = h.substringAfterLast('/').trim()
        val start = rangePart.substringBefore('-').trim().toLongOrNull()
            ?: return null
        val end = rangePart.substringAfter('-').trim().toLongOrNull() ?: -1L
        val total = if (totalPart == "*") 0L
            else totalPart.toLongOrNull() ?: return null
        if (start < 0 || (end >= 0 && end < start)) return null
        if (total > 0 && end >= total) return null
        return Triple(start, end, total)
    }

    /** 续传校验失败重下前清掉旧校验器/总长，避免拿旧值再校验新文件。 */
    private fun clearValidator(key: String) {
        updateItem(key) {
            it.copy(etag = "", lastModified = "", totalBytes = 0)
        }
        saveMeta()
    }

    private fun detectExt(head: ByteArray, headLen: Int, contentType: String, url: String): String {
        fun ascii(from: Int, len: Int): String =
            if (headLen >= from + len)
                String(head, from, len, Charsets.US_ASCII) else ""
        when {
            ascii(0, 4) == "fLaC" -> return "flac"
            ascii(0, 3) == "ID3" -> return "mp3"
            headLen >= 2 && head[0] == 0xFF.toByte() &&
                (head[1].toInt() and 0xE0) == 0xE0 -> return "mp3"
            ascii(0, 4) == "OggS" -> return "ogg"
            ascii(4, 4) == "ftyp" -> return "m4a"
            ascii(0, 4) == "RIFF" -> return "wav"
        }
        val byType = when {
            contentType.contains("flac") -> "flac"
            contentType.contains("mpeg") || contentType.contains("mp3") -> "mp3"
            contentType.contains("mp4") || contentType.contains("m4a") -> "m4a"
            contentType.contains("ogg") -> "ogg"
            contentType.contains("wav") -> "wav"
            else -> ""
        }
        if (byType.isNotBlank()) return byType
        val path = url.substringBefore('?').lowercase()
        for (ext in listOf("flac", "mp3", "m4a", "ogg", "wav", "aac")) {
            if (path.endsWith(".$ext")) return ext
        }
        return "mp3"
    }

    private suspend fun downloadCover(item: DownloadItem): String {
        return try {
            val url = item.track.coverUrl.ifBlank {
                gd().picUrl(item.track, 500) ?: ""
            }
            if (url.isBlank() || !url.startsWith("http")) return ""
            val name = "${hashOf(item.key)}.jpg"
            val target = File(coverDir(), name)
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", Http.UA)
            try {
                if (conn.responseCode !in 200..299) return ""
                val declared = conn.contentLengthLong
                if (declared > MAX_COVER_BYTES) return ""
                var copied = 0L
                conn.inputStream.use { input ->
                    target.outputStream().use { out ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n); copied += n
                            if (copied > MAX_COVER_BYTES) {
                                throw IllegalStateException("封面文件过大")
                            }
                        }
                    }
                }
                if (declared >= 0 && copied != declared) {
                    target.delete(); return ""
                }
            } finally {
                conn.disconnect()
            }
            if (target.length() > 0) name else { target.delete(); "" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
    }

    private suspend fun downloadLyric(item: DownloadItem): String {
        return try {
            val lines = gd().lyric(item.track)
            if (lines.isEmpty()) return ""
            val name = "${hashOf(item.key)}.json"
            val arr = JSONArray(lines.map {
                JSONObject().put("t", it.timeMs).put("text", it.text).put("tr", it.translation)
            })
            AtomicJsonFile.writeText(File(lyricDir(), name), arr.toString())
            name
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
    }

    // ---------- 状态更新与持久化 ----------
    private fun updateItems(transform: (List<DownloadItem>) -> List<DownloadItem>) {
        synchronized(lock) { _items.value = transform(_items.value) }
    }

    private fun updateItem(key: String, transform: (DownloadItem) -> DownloadItem) {
        updateItems { list -> list.map { if (it.key == key) transform(it) else it } }
    }

    @Synchronized
    private fun saveMeta() {
        if (appContext == null) return
        try {
            val root = JSONObject()
            root.put("settings", JSONObject()
                .put("br", _settings.value.br)
                .put("wifiOnly", _settings.value.wifiOnly)
                .put("folder", _settings.value.folder)
                .put("streamCacheEnabled", _settings.value.streamCacheEnabled)
                .put("streamCacheMaxMb", _settings.value.streamCacheMaxMb)
                .put(
                    "autoDownloadFavorites",
                    _settings.value.autoDownloadFavorites,
                ))
            root.put("items", JSONArray(_items.value.map { item ->
                JSONObject()
                    .put("track", item.track.toJson())
                    .put("status", item.status.name)
                    .put("br", item.br)
                    .put("fileName", item.fileName)
                    .put("coverFileName", item.coverFileName)
                    .put("lyricFileName", item.lyricFileName)
                    .put("sizeBytes", item.sizeBytes)
                    .put("totalBytes", item.totalBytes)
                    .put("format", item.format)
                    .put("error", item.error)
                    .put("addedAt", item.addedAt)
                    .put("completedAt", item.completedAt)
                    .put("backupFileName", item.backupFileName)
                    .put("publicUri", item.publicUri)
                    .put("publicCoverUri", item.publicCoverUri)
                    .put("publicLyricUri", item.publicLyricUri)
                    .put("etag", item.etag)
                    .put("lastModified", item.lastModified)
            }))
            AtomicJsonFile.writeText(metaFile(), root.toString())
        } catch (e: Exception) { /* 元数据写失败不打断下载，下次变更再写 */ }
    }

    private fun loadMeta() {
        try {
            val f = metaFile()
            if (!f.exists()) return
            // 主文件损坏回退 .bak；都损坏时保留损坏文件改名，不整表清空后被覆盖
            val root = AtomicJsonFile.readJsonObject(f)
            root.optJSONObject("settings")?.let { s ->
                _settings.value = DownloadSettings(
                    br = s.optInt("br", 320),
                    wifiOnly = s.optBoolean("wifiOnly", true),
                    folder = s.optString("folder", "FlymeMusic")
                        .ifBlank { "FlymeMusic" },
                    streamCacheEnabled = s.optBoolean("streamCacheEnabled", true),
                    streamCacheMaxMb = s.optInt("streamCacheMaxMb", 512)
                        .coerceIn(64, 8192),
                    autoDownloadFavorites =
                        s.optBoolean("autoDownloadFavorites", false),
                )
            }
            val arr = root.optJSONArray("items") ?: return
            val list = mutableListOf<DownloadItem>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val trackObj = o.optJSONObject("track") ?: continue
                val track = runCatching { Track.fromJson(trackObj) }.getOrNull() ?: continue
                var status = try {
                    DownloadStatus.valueOf(o.optString("status", "FAILED"))
                } catch (e: Exception) {
                    DownloadStatus.FAILED
                }
                // 上次进程被杀时正在下的：回到队列，靠 .part 断点续传
                if (status == DownloadStatus.DOWNLOADING) status = DownloadStatus.QUEUED
                val fileName = o.optString("fileName")
                var error = o.optString("error")
                if (status == DownloadStatus.DONE &&
                    (fileName.isBlank() || !File(audioDir(), fileName).exists()) &&
                    o.optString("publicUri").isBlank()
                ) {
                    status = DownloadStatus.FAILED
                    error = "本地文件丢失，点重试重新下载"
                }
                val part = partFile(TrackIdentity.identityKey(track))
                val partSize = if (part.exists()) part.length() else 0L
                val total = o.optLong("totalBytes")
                list.add(
                    DownloadItem(
                        track = track,
                        status = status,
                        br = o.optInt("br", 320),
                        progress = when {
                            status == DownloadStatus.DONE -> 1f
                            total > 0 -> (partSize.toFloat() / total).coerceIn(0f, 1f)
                            else -> 0f
                        },
                        downloadedBytes = if (status == DownloadStatus.DONE)
                            o.optLong("sizeBytes") else partSize,
                        totalBytes = total,
                        fileName = fileName,
                        coverFileName = o.optString("coverFileName"),
                        lyricFileName = o.optString("lyricFileName"),
                        sizeBytes = o.optLong("sizeBytes"),
                        format = o.optString("format"),
                        error = error,
                        addedAt = o.optLong("addedAt"),
                        completedAt = o.optLong("completedAt"),
                        backupFileName = o.optString("backupFileName"),
                        publicUri = o.optString("publicUri"),
                        publicCoverUri = o.optString("publicCoverUri"),
                        publicLyricUri = o.optString("publicLyricUri"),
                        etag = o.optString("etag"),
                        lastModified = o.optString("lastModified"),
                    )
                )
            }
            _items.value = list
        } catch (e: Exception) {
            _items.value = emptyList()
        }
    }
}
