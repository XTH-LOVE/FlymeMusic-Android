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
) {
    val key: String get() = track.key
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
 * 离线下载中枢（单例）：队列串行下载、断点续传、仅 WiFi、元数据 JSON 落盘。
 *
 * - 下载先落 App 私有目录（断点续传/离线播放），完成后同步一份到
 *   公共音乐目录 Music/<folder>/（MediaStore 写入，文件管理器可见，
 *   含封面与歌词）；旧下载启动时自动迁移发布，播放双读（公共优先）；
 * - 直链解析走现有 GdApi.streamUrl（本地Go/Meting/GD/跨源回落链），
 *   不另开音源通道；直链是限时签名的，每次下载/续传前现解析；
 * - 串行下载是故意的：GD 有全局并发闸门，并行批量下载会把播放解析
 *   和下载一起打到限流；
 * - 离线播放对接点：[localUriFor] 给 PlayerController.resolveUrl 做
 *   本地优先查询；[localLyrics] 给歌词加载做离线优先查询。
 */
object DownloadManager {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var appContext: Context? = null
    @Volatile private var gd: GdApi? = null
    private var workerJob: Job? = null
    private var currentJob: Job? = null

    @Volatile private var currentKey: String? = null

    /** 当前下载被中断的原因：pause / cancel / wifi。 */
    @Volatile private var interruptReason: String? = null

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
            registerNetworkCallback()
        }
        kickWorker()
        startServiceIfActive()
        migrateToPublic()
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
            val arr = JSONArray(lyricJson.readText())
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

    fun isDownloaded(track: Track): Boolean =
        localFile(track) != null ||
            itemOf(track.key)?.publicUri?.isNotBlank() == true

    /** 已下载音频文件（升级重下期间回退旧文件）；未下载返回 null。 */
    fun localFile(track: Track): File? {
        val item = itemOf(track.key) ?: return null
        val name = when {
            item.status == DownloadStatus.DONE && item.fileName.isNotBlank() -> item.fileName
            item.backupFileName.isNotBlank() -> item.backupFileName
            else -> return null
        }
        val f = File(audioDir(), name)
        return if (f.exists() && f.length() > 0) f else null
    }

    /**
     * 播放本地优先对接点：已下载返回 file:// Uri 字符串，
     * PlayerController.resolveUrl 拿到后直接播，不发任何网络请求。
     */
    fun localUriFor(context: Context, track: Track): String? {
        ensureInit(context)
        // 双读：公共目录副本优先（用户在文件管理器能看到的那份），
        // 被用户删了则回落私有文件，都没有才走在线
        val item = itemOf(track.key)
        if (item != null && item.publicUri.isNotBlank()) {
            val ok = try {
                context.contentResolver.openFileDescriptor(
                    Uri.parse(item.publicUri), "r",
                )?.use { true } ?: false
            } catch (e: Exception) { false }
            if (ok) return item.publicUri
        }
        val f = localFile(track) ?: return null
        return Uri.fromFile(f).toString()
    }

    /** 带本地文件路径的 Track 副本（下载页离线播放队列用）。 */
    fun localTrack(item: DownloadItem): Track {
        val audio = localFile(item.track)
        val cover = item.coverFileName.takeIf { it.isNotBlank() }
            ?.let { File(coverDir(), it) }?.takeIf { it.exists() }
        return item.track.copy(
            localUri = audio?.let { Uri.fromFile(it).toString() } ?: item.track.localUri,
            coverUrl = item.track.coverUrl.ifBlank {
                cover?.let { Uri.fromFile(it).toString() } ?: ""
            },
        )
    }

    fun coverFile(item: DownloadItem): File? =
        item.coverFileName.takeIf { it.isNotBlank() }
            ?.let { File(coverDir(), it) }?.takeIf { it.exists() }

    /** 离线歌词对接点：下载时一并落盘的歌词行；没有返回 null 走在线。 */
    fun localLyrics(context: Context, track: Track): List<LyricLine>? {
        ensureInit(context)
        val item = itemOf(track.key) ?: return null
        if (item.lyricFileName.isBlank()) return null
        val f = File(lyricDir(), item.lyricFileName)
        if (!f.exists()) return null
        return try {
            val arr = JSONArray(f.readText())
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

    fun storageInfo(): DownloadStorageInfo {
        val done = _items.value.filter { it.status == DownloadStatus.DONE }
        val doneBytes = done.sumOf { it.sizeBytes }
        val partBytes = audioDir().listFiles()
            ?.filter { it.name.endsWith(".part") }?.sumOf { it.length() } ?: 0
        val total = rootDir().walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val free = try {
            android.os.StatFs(appContext!!.filesDir.path).availableBytes
        } catch (e: Exception) {
            0L
        }
        return DownloadStorageInfo(
            doneCount = done.size,
            doneBytes = doneBytes,
            partBytes = partBytes,
            otherBytes = (total - doneBytes - partBytes).coerceAtLeast(0),
            totalBytes = total,
            freeBytes = free,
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

    fun isWifiNow(context: Context): Boolean {
        ensureInit(context)
        return isWifi()
    }

    /** 省流模式（设置页同步）：开启时下载强制仅 WiFi。 */
    @Volatile var dataSaver: Boolean = false

    private fun wifiOnlyEffective(): Boolean =
        _settings.value.wifiOnly || dataSaver

    private fun isWifi(): Boolean {
        val ctx = appContext ?: return false
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun registerNetworkCallback() {
        val ctx = appContext ?: return
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = onNetworkMaybeWifi()
                override fun onCapabilitiesChanged(
                    network: Network,
                    caps: NetworkCapabilities,
                ) = onNetworkMaybeWifi()
            })
        } catch (e: Exception) { /* 回调注册失败时靠 worker 轮询兜底 */ }
    }

    private fun onNetworkMaybeWifi() {
        if (!wifiOnlyEffective() || !isWifi()) return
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
            kickWorker()
            startServiceIfActive()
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
            for (track in tracks.distinctBy { it.key }) {
                if (track.source == "local" ||
                    (track.localUri.isNotBlank() && itemOf(track.key) == null)
                ) {
                    skippedLocal++
                    continue
                }
                val idx = list.indexOfFirst { it.key == track.key }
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
                            if (old.br != br) partFile(track.key).delete()
                            list[idx] = old.copy(
                                status = DownloadStatus.QUEUED, br = br,
                                progress = 0f, downloadedBytes = 0, totalBytes = 0,
                                error = "", backupFileName = old.fileName,
                            )
                            added++
                        }
                    }
                    DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                        if (old.br != br) partFile(track.key).delete()
                        list[idx] = old.copy(
                            status = DownloadStatus.QUEUED, br = br, error = "",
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
                    delay(4_000) // 网络回调会提前唤醒转 QUEUED，这里轮询兜底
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
            val fileName = "${hashOf(key)}.${result.ext}"
            val target = File(audioDir(), fileName)
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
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
     * 流式下载到 .part，支持 Range 续传：服务器回 206 追加，
     * 回 200（不支持 Range）则从头写；416（偏移越界）删临时文件重来一次。
     */
    private suspend fun downloadFile(key: String, url: String, part: File): FileResult {
        var attempt = 0
        while (true) {
            attempt++
            val existing = if (part.exists()) part.length() else 0L
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", Http.UA)
            conn.setRequestProperty("Referer", "https://www.bilibili.com/")
            conn.setRequestProperty("Accept", "*/*")
            if (existing > 0) conn.setRequestProperty("Range", "bytes=$existing-")
            try {
                val code = conn.responseCode
                if (code == 416 && existing > 0 && attempt == 1) {
                    part.delete()
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException(
                        "下载失败（HTTP $code），直链可能已过期，点重试重新解析"
                    )
                }
                val append = code == 206 && existing > 0
                val startAt = if (append) existing else 0L
                val total = when {
                    code == 206 -> parseContentRangeTotal(
                        conn.getHeaderField("Content-Range")
                    ) ?: (startAt + conn.contentLengthLong.coerceAtLeast(0))
                    conn.contentLengthLong > 0 -> conn.contentLengthLong
                    else -> 0L
                }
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

    private fun parseContentRangeTotal(header: String?): Long? {
        // bytes 1024-2047/4096
        val total = header?.substringAfterLast('/')?.trim() ?: return null
        return total.toLongOrNull()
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
                conn.inputStream.use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            } finally {
                conn.disconnect()
            }
            if (target.length() > 0) name else { target.delete(); "" }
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
            File(lyricDir(), name).writeText(arr.toString())
            name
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
                .put("folder", _settings.value.folder))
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
            }))
            val tmp = File(rootDir(), "downloads.json.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(metaFile())) {
                metaFile().writeText(root.toString())
                tmp.delete()
            }
        } catch (e: Exception) { /* 元数据写失败不打断下载，下次变更再写 */ }
    }

    private fun loadMeta() {
        try {
            val f = metaFile()
            if (!f.exists()) return
            val root = JSONObject(f.readText())
            root.optJSONObject("settings")?.let { s ->
                _settings.value = DownloadSettings(
                    br = s.optInt("br", 320),
                    wifiOnly = s.optBoolean("wifiOnly", true),
                    folder = s.optString("folder", "FlymeMusic")
                        .ifBlank { "FlymeMusic" },
                )
            }
            val arr = root.optJSONArray("items") ?: return
            val list = mutableListOf<DownloadItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val track = Track.fromJson(o.getJSONObject("track"))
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
                val part = partFile(track.key)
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
                    )
                )
            }
            _items.value = list
        } catch (e: Exception) {
            _items.value = emptyList()
        }
    }
}
