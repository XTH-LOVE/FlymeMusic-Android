package com.xthlove.flymemusic.voice

import android.content.Context
import com.xthlove.flymemusic.data.NetPolicy
import com.xthlove.flymemusic.data.Store
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 离线语音模型包定义。
 *
 * 下载线路（2026-12-19 核实，国内镜像优先、多线路竞速）：
 * - SenseVoice int8 整包：HF 镜像 onemira/TinyQ 两仓同名同文件
 *   （onemira 标注与上游逐字节一致，163,002,883 字节），经
 *   hf-mirror.com 国内加速；GitHub 官方 asr-models 兜底。
 * - 流式 Zipformer 中文 14M 整包：HF xumo/onnx_models 同名
 *   tar.bz2（约 74MB），经 hf-mirror 加速；GitHub 官方兜底。
 * - Silero VAD：csukuangfj SenseVoice 仓内 silero_vad.onnx，
 *   经 hf-mirror 加速；GitHub 官方兜底。
 * 下载前对全部线路并行探速（Range 0-0），选最快的一条下，
 * 中途失败/卡死自动换下一条并断点续传（各线路同一文件，
 * 总大小不一致的线路直接跳过，防拼坏）。
 * SHA-256：SenseVoice 整包已核实（见 builtinSha256）内置
 * 强制校验；其余包官方未提供可核实值，留空不编造，可在
 * 模型管理页填入核实过的值强制校验。
 * 大小：approxBytes 为公开资料的约数（SenseVoice int8 包约
 * 160MB、Zipformer 14M 约 70MB、Silero VAD 约 2MB），
 * 界面标注「约」，真实大小以服务器 Content-Length 与
 * 落盘实测为准。
 */
enum class VoiceModelPack(
    val id: String,
    val title: String,
    val desc: String,
    val defaultUrl: String,
    /** 国内加速镜像（与 defaultUrl 同一文件，探速后择优）。 */
    val mirrorUrls: List<String> = emptyList(),
    /** 已核实的整包字节数；0=未知（只作线路一致性参照）。 */
    val expectedBytes: Long = 0,
    /** 已核实的整包 SHA-256；空=未核实，不编造。 */
    val builtinSha256: String = "",
    val approxBytes: Long,
    /** 解包后必须存在的关键文件判定（basename 模式）。 */
    val requiredPatterns: List<Regex>,
    /** 单文件包（非 tar.bz2）落盘文件名；null 表示压缩包需解包。 */
    val singleFileName: String?,
) {
    SENSE_VOICE(
        id = "sensevoice",
        title = "SenseVoice 离线识别",
        desc = "中英日韩粤 + 方言，整句识别准；配合 Silero VAD 自动断句",
        defaultUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/" +
            "download/asr-models/" +
            "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2",
        mirrorUrls = listOf(
            "https://hf-mirror.com/onemira/" +
                "sense-voice-zh-en-ja-ko-yue-onnx/resolve/main/" +
                "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-" +
                "2024-07-17.tar.bz2",
            "https://hf-mirror.com/TinyQ/" +
                "sherpa-onnx-sense-voice-int8/resolve/main/" +
                "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-" +
                "2024-07-17.tar.bz2",
            "https://huggingface.co/onemira/" +
                "sense-voice-zh-en-ja-ko-yue-onnx/resolve/main/" +
                "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-" +
                "2024-07-17.tar.bz2",
        ),
        expectedBytes = 163_002_883L,
        builtinSha256 =
            "7d1efa2138a65b0b488df37f8b89e3d91a60676e416f515b952358d83dfd347e",
        approxBytes = 163L * 1024 * 1024,
        requiredPatterns = listOf(
            Regex("model(\\.int8)?\\.onnx"),
            Regex("tokens\\.txt"),
        ),
        singleFileName = null,
    ),
    ZIPFORMER_STREAM(
        id = "zipformer",
        title = "流式 Zipformer（边说边出字）",
        desc = "中文流式识别，说话同时逐字上屏，语音点歌/搜索最跟手",
        defaultUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/" +
            "download/asr-models/" +
            "sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23.tar.bz2",
        mirrorUrls = listOf(
            "https://hf-mirror.com/xumo/onnx_models/resolve/main/" +
                "sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23.tar.bz2",
            "https://huggingface.co/xumo/onnx_models/resolve/main/" +
                "sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23.tar.bz2",
        ),
        approxBytes = 74L * 1024 * 1024,
        requiredPatterns = listOf(
            Regex("encoder.*\\.onnx"),
            Regex("decoder.*\\.onnx"),
            Regex("joiner.*\\.onnx"),
            Regex("tokens\\.txt"),
        ),
        singleFileName = null,
    ),
    SILERO_VAD(
        id = "silero-vad",
        title = "Silero VAD 断句",
        desc = "判断你说完没有，SenseVoice 整句识别靠它自动收尾",
        defaultUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/" +
            "download/asr-models/silero_vad.onnx",
        mirrorUrls = listOf(
            "https://hf-mirror.com/csukuangfj/" +
                "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/" +
                "resolve/main/silero_vad.onnx",
            "https://huggingface.co/csukuangfj/" +
                "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/" +
                "resolve/main/silero_vad.onnx",
        ),
        approxBytes = 2L * 1024 * 1024,
        requiredPatterns = listOf(Regex("silero_vad\\.onnx")),
        singleFileName = "silero_vad.onnx",
    ),
}

/** 单个模型包的真实状态（界面如实展示，不假装就绪）。 */
sealed interface VoiceModelState {
    /** 未下载（partialBytes>0 表示有断点可续）。 */
    data class NotDownloaded(val partialBytes: Long = 0) : VoiceModelState

    data class Downloading(
        val downloadedBytes: Long,
        /** 服务器给的总大小；-1=服务器没给，界面只显示已下量。 */
        val totalBytes: Long,
        /** 当前线路名（国内镜像/GitHub 官方/自定义），界面如实展示。 */
        val source: String = "",
    ) : VoiceModelState

    /** 下载完正在校验 SHA / 解包。 */
    data class Verifying(val stage: String) : VoiceModelState

    /** 就绪：关键文件齐全，sizeOnDisk 为实测占用。 */
    data class Ready(val sizeOnDisk: Long) : VoiceModelState

    /** 失败（含校验不符）：message 人话，canRetry 时可断点/重下。 */
    data class Failed(
        val message: String,
        val partialBytes: Long = 0,
    ) : VoiceModelState
}

/**
 * 模型下载/校验/解包/删除仓库（单例，状态流供各页观察）。
 *
 * - 多线路竞速：国内镜像优先探速择优，失败换线；
 * - 断点续传：.part 文件 + Range 头，跨线路续传；服务器
 *   不支持 Range（回 200）则从头下并如实重置进度，不拼坏；
 * - 重定向手动跟随（GitHub 发布跳 CDN），最多 5 跳，
 *   每跳都过 NetPolicy（公网明文 http 拒绝，防模型被换）；
 * - SHA-256：配置了期望值则强制校验，不符删包判失败可重试；
 *   未配置则算实际值存下展示；
 * - 解包到临时目录、关键文件齐全才整体改名就绪，
 *   中途失败不留半成品冒充就绪；
 * - 暂停=取消协程保留 .part；删除=模型+断点全清。
 */
class VoiceModelStore private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val store = Store(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<VoiceModelPack, Job>()

    private val _states = MutableStateFlow<Map<VoiceModelPack, VoiceModelState>>(
        VoiceModelPack.entries.associateWith { scanState(it) },
    )
    val states: StateFlow<Map<VoiceModelPack, VoiceModelState>> = _states

    fun stateOf(pack: VoiceModelPack): VoiceModelState =
        _states.value[pack] ?: VoiceModelState.NotDownloaded()

    fun isReady(pack: VoiceModelPack): Boolean =
        stateOf(pack) is VoiceModelState.Ready

    /** 任一识别模型就绪（流式或 SenseVoice）。 */
    fun anyAsrReady(): Boolean =
        isReady(VoiceModelPack.ZIPFORMER_STREAM) ||
            isReady(VoiceModelPack.SENSE_VOICE)

    fun modelDir(pack: VoiceModelPack): File =
        File(appContext.filesDir, "voice-models/${pack.id}")

    private fun partFile(pack: VoiceModelPack): File =
        File(appContext.filesDir, "voice-models/${pack.id}.part")

    private fun setState(pack: VoiceModelPack, state: VoiceModelState) {
        _states.value = _states.value + (pack to state)
    }

    /** 重新扫描落盘状态（进管理页/下载结束时调用）。 */
    fun refresh() {
        _states.value = VoiceModelPack.entries.associateWith { pack ->
            val current = _states.value[pack]
            if (current is VoiceModelState.Downloading ||
                current is VoiceModelState.Verifying
            ) {
                current
            } else {
                scanState(pack)
            }
        }
    }

    private fun scanState(pack: VoiceModelPack): VoiceModelState {
        val dir = modelDir(pack)
        if (dir.isDirectory && requiredFilesPresent(pack, dir)) {
            return VoiceModelState.Ready(dirSize(dir))
        }
        val partial = partFile(pack).takeIf { it.isFile }?.length() ?: 0L
        return VoiceModelState.NotDownloaded(partial)
    }

    private fun requiredFilesPresent(pack: VoiceModelPack, dir: File): Boolean {
        val names = dir.listFiles()?.filter { it.isFile && it.length() > 0 }
            ?.map { it.name } ?: return false
        return pack.requiredPatterns.all { pattern ->
            names.any { pattern.matches(it) }
        }
    }

    /** 就绪模型目录里按模式挑文件（int8 优先），供识别引擎加载。 */
    fun pickFile(pack: VoiceModelPack, pattern: Regex): File? {
        val files = modelDir(pack).listFiles()
            ?.filter { it.isFile && it.length() > 0 && pattern.matches(it.name) }
            ?: return null
        return files.sortedByDescending { it.name.contains("int8") }
            .firstOrNull()
    }

    fun downloadUrl(pack: VoiceModelPack): String =
        store.voiceModelUrlOverride(pack.id).ifBlank { pack.defaultUrl }

    /** 开始/继续下载（已在下则忽略）。 */
    fun startDownload(pack: VoiceModelPack) {
        if (jobs[pack]?.isActive == true) return
        if (isReady(pack)) return
        jobs[pack] = scope.launch {
            try {
                downloadAndInstall(pack)
            } catch (e: CancellationException) {
                // 暂停：保留 .part，状态回未下载（带断点量）
                setState(pack, scanState(pack))
                throw e
            } catch (e: Exception) {
                val partial = partFile(pack).takeIf { it.isFile }?.length() ?: 0L
                setState(
                    pack,
                    VoiceModelState.Failed(
                        message = e.message ?: "下载失败，检查网络后重试",
                        partialBytes = partial,
                    ),
                )
            }
        }
    }

    /** 暂停下载（断点保留，可继续）。 */
    fun pauseDownload(pack: VoiceModelPack) {
        jobs[pack]?.cancel()
    }

    /** 删除模型与断点（下载中先停）。 */
    fun delete(pack: VoiceModelPack) {
        jobs[pack]?.cancel()
        scope.launch {
            modelDir(pack).deleteRecursively()
            partFile(pack).delete()
            store.setVoiceModelActualSha256(pack.id, "")
            setState(pack, VoiceModelState.NotDownloaded())
        }
    }

    /**
     * 校验已下载包的实际 SHA-256 并与期望值比对。
     * 返回人话结果；期望值未配置时只报实际值。
     */
    suspend fun verifyInstalled(pack: VoiceModelPack): String =
        withContext(Dispatchers.IO) {
            val part = partFile(pack)
            val expected = store.voiceModelSha256(pack.id)
                .ifBlank { pack.builtinSha256 }
            if (!part.isFile || part.length() == 0L) {
                return@withContext if (isReady(pack)) {
                    "模型已解包就绪；原始包已清理，" +
                        "实际 SHA 记录：" +
                        store.voiceModelActualSha256(pack.id)
                            .ifBlank { "无（下载时未记录）" }
                } else {
                    "还没有下载包可校验"
                }
            }
            val actual = sha256Of(part)
            store.setVoiceModelActualSha256(pack.id, actual)
            when {
                expected.isBlank() -> "实际 SHA-256：$actual（未配置期望值）"
                expected.equals(actual, ignoreCase = true) ->
                    "校验通过，SHA-256 与期望值一致"
                else -> "校验不通过：实际 $actual，与期望值不一致，" +
                    "建议删除后重新下载"
            }
        }

    private suspend fun downloadAndInstall(pack: VoiceModelPack) {
        val part = partFile(pack)
        part.parentFile?.mkdirs()
        downloadWithMirrors(pack, part)

        setState(pack, VoiceModelState.Verifying("正在校验完整性…"))
        val actualSha = sha256Of(part)
        store.setVoiceModelActualSha256(pack.id, actualSha)
        // 用户填的期望值优先，其次内置已核实值（SenseVoice）
        val expectedSha = store.voiceModelSha256(pack.id)
            .ifBlank { pack.builtinSha256 }
        if (expectedSha.isNotBlank() &&
            !expectedSha.equals(actualSha, ignoreCase = true)
        ) {
            // 校验不符：坏包不能续传拼凑，删掉重下
            part.delete()
            throw IOException(
                "校验失败：文件 SHA-256 与期望值不一致，已删除坏包，点重试重新下载",
            )
        }

        setState(pack, VoiceModelState.Verifying("正在解包模型…"))
        val tmpDir = File(appContext.filesDir, "voice-models/${pack.id}.tmp")
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        try {
            if (pack.singleFileName != null) {
                part.copyTo(File(tmpDir, pack.singleFileName), overwrite = true)
            } else {
                BZip2Tar.extractTarBz2(part, tmpDir) { base ->
                    base.endsWith(".onnx") || base.endsWith(".txt") ||
                        base.endsWith(".model")
                }
            }
            if (!requiredFilesPresent(pack, tmpDir)) {
                throw IOException(
                    "模型包里缺关键文件，可能下错了包；" +
                        "检查下载地址后重试",
                )
            }
            val dest = modelDir(pack)
            dest.deleteRecursively()
            if (!tmpDir.renameTo(dest)) {
                tmpDir.copyRecursively(dest, overwrite = true)
                tmpDir.deleteRecursively()
            }
        } catch (e: Exception) {
            tmpDir.deleteRecursively()
            throw e
        }
        // 解包成功后原始包不再保留（省空间）；实际 SHA 已记录可核对。
        // 若用户想留包校验，管理页「校验」会如实说明已清理。
        part.delete()
        setState(pack, VoiceModelState.Ready(dirSize(modelDir(pack))))
    }

    /** 一条下载线路（label 给界面展示）。 */
    private data class Mirror(val label: String, val url: String)

    private fun mirrorsOf(pack: VoiceModelPack): List<Mirror> {
        val override = store.voiceModelUrlOverride(pack.id)
        if (override.isNotBlank()) {
            return listOf(Mirror("自定义地址", override))
        }
        fun labelOf(url: String) = when {
            url.contains("hf-mirror.com") -> "国内加速镜像"
            url.contains("huggingface.co") -> "HuggingFace"
            url.contains("modelscope.cn") -> "ModelScope 镜像"
            else -> "GitHub 官方"
        }
        return (pack.mirrorUrls + pack.defaultUrl).distinct()
            .map { Mirror(labelOf(it), it) }
    }

    /**
     * 多线路竞速下载：先并行探速（Range 0-0，只等响应头），
     * 按快慢依次尝试；一条失败/卡死就换下一条，.part 断点
     * 跨线路续传。各线路必须是同一文件：总大小与参照值
     * （已核实大小或首条成功线路的大小）不一致的直接跳过。
     */
    private suspend fun downloadWithMirrors(
        pack: VoiceModelPack,
        part: File,
    ) {
        val mirrors = mirrorsOf(pack)
        mirrors.forEach { requireSecureUrl(it.url) }
        if (mirrors.size == 1) {
            downloadResumable(
                pack, mirrors[0].url, part, mirrors[0].label,
                pack.expectedBytes,
            )
            return
        }
        setState(pack, VoiceModelState.Verifying("正在测速选最快线路…"))
        val probed = coroutineScope {
            mirrors.map { mirror ->
                async(Dispatchers.IO) { probeMirror(mirror) }
            }.awaitAll()
        }
        // 探通的按耗时升序，探不通的排后面仍给机会（网络抖动）
        val ordered = mirrors.indices.sortedWith(
            compareBy(
                { probed[it] == null },
                { probed[it]?.elapsedMs ?: Long.MAX_VALUE },
            ),
        )
        var referenceTotal = pack.expectedBytes
        if (referenceTotal <= 0) {
            referenceTotal = probed.firstNotNullOfOrNull {
                it?.totalBytes?.takeIf { t -> t > 0 }
            } ?: 0L
        }
        var lastError: IOException? = null
        for (index in ordered) {
            currentCoroutineContext().ensureActive()
            val mirror = mirrors[index]
            val probeTotal = probed[index]?.totalBytes ?: -1L
            if (referenceTotal > 0 && probeTotal > 0 &&
                probeTotal != referenceTotal
            ) {
                continue // 不是同一文件，跳过防拼坏
            }
            try {
                downloadResumable(
                    pack, mirror.url, part, mirror.label, referenceTotal,
                )
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                lastError = e // 换下一条，断点保留续传
            }
        }
        throw lastError ?: IOException("所有下载线路都失败，检查网络后重试")
    }

    private data class ProbeResult(val totalBytes: Long, val elapsedMs: Long)

    /** 探速：Range 0-0 只等响应头，拿到总大小即断开。 */
    private fun probeMirror(mirror: Mirror): ProbeResult? {
        val startedAt = System.currentTimeMillis()
        var url = mirror.url
        var redirects = 0
        while (true) {
            val conn = try {
                (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6_000
                    readTimeout = 8_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "FlymeMusic-Android")
                    setRequestProperty("Range", "bytes=0-0")
                }
            } catch (_: Exception) {
                return null
            }
            try {
                when (val code = conn.responseCode) {
                    in 300..399 -> {
                        val location = conn.getHeaderField("Location")
                            ?: return null
                        if (++redirects > 5) return null
                        url = URL(URL(url), location).toString()
                        if (NetPolicy.isCleartextPublic(url)) return null
                        continue
                    }
                    HttpURLConnection.HTTP_PARTIAL -> return ProbeResult(
                        parseContentRangeTotal(
                            conn.getHeaderField("Content-Range"),
                        ) ?: -1L,
                        System.currentTimeMillis() - startedAt,
                    )
                    HttpURLConnection.HTTP_OK -> return ProbeResult(
                        conn.contentLengthLong,
                        System.currentTimeMillis() - startedAt,
                    )
                    else -> return null
                }
            } catch (_: Exception) {
                return null
            } finally {
                conn.disconnect()
            }
        }
    }

    private suspend fun downloadResumable(
        pack: VoiceModelPack,
        startUrl: String,
        part: File,
        sourceLabel: String = "",
        expectedTotal: Long = 0,
    ) {
        var resumeFrom = if (part.isFile) part.length() else 0L
        var url = startUrl
        var redirects = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                // 20s 读不到数据判卡死，抛错换下一条线路续传
                readTimeout = 20_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "FlymeMusic-Android")
                if (resumeFrom > 0) {
                    setRequestProperty("Range", "bytes=$resumeFrom-")
                }
            }
            try {
                when (val code = conn.responseCode) {
                    in 300..399 -> {
                        val location = conn.getHeaderField("Location")
                            ?: throw IOException("下载地址跳转异常")
                        if (++redirects > 5) {
                            throw IOException("下载地址跳转次数过多")
                        }
                        url = URL(URL(url), location).toString()
                        requireSecureUrl(url)
                        continue
                    }
                    HttpURLConnection.HTTP_PARTIAL -> {
                        // 206：真续传
                        val total = parseContentRangeTotal(
                            conn.getHeaderField("Content-Range"),
                        ) ?: (resumeFrom + conn.contentLengthLong)
                            .takeIf { conn.contentLengthLong > 0 } ?: -1L
                        checkMirrorTotal(total, resumeFrom, expectedTotal)
                        appendBody(
                            pack, conn, part, resumeFrom, total, sourceLabel,
                        )
                        return
                    }
                    HttpURLConnection.HTTP_OK -> {
                        // 服务器不支持 Range：从头下，不拼坏文件
                        resumeFrom = 0
                        val total = conn.contentLengthLong
                        checkMirrorTotal(total, 0L, expectedTotal)
                        appendBody(pack, conn, part, 0L, total, sourceLabel)
                        return
                    }
                    416 -> {
                        // 断点已达文件末尾：当作下完，交给校验环节
                        return
                    }
                    else -> throw IOException(
                        "下载失败（服务器返回 $code），稍后重试",
                    )
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    private suspend fun appendBody(
        pack: VoiceModelPack,
        conn: HttpURLConnection,
        part: File,
        startAt: Long,
        total: Long,
        sourceLabel: String = "",
    ) {
        var downloaded = startAt
        setState(
            pack, VoiceModelState.Downloading(downloaded, total, sourceLabel),
        )
        conn.inputStream.buffered().use { input ->
            java.io.RandomAccessFile(part, "rw").use { raf ->
                raf.setLength(startAt)
                raf.seek(startAt)
                val buf = ByteArray(64 * 1024)
                var lastReportAt = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    raf.write(buf, 0, n)
                    downloaded += n
                    val now = System.currentTimeMillis()
                    if (now - lastReportAt > 300) {
                        lastReportAt = now
                        setState(
                            pack,
                            VoiceModelState.Downloading(
                                downloaded, total, sourceLabel,
                            ),
                        )
                    }
                }
            }
        }
        if (total > 0 && downloaded < total) {
            throw IOException(
                "下载中断（已下 $downloaded / $total 字节），点继续可断点续传",
            )
        }
        setState(
            pack, VoiceModelState.Downloading(downloaded, total, sourceLabel),
        )
    }

    /** 线路文件与参照大小不一致/断点越界：抛错换线路，不拼坏。 */
    private fun checkMirrorTotal(
        total: Long,
        resumeFrom: Long,
        expectedTotal: Long,
    ) {
        if (expectedTotal > 0 && total > 0 && total != expectedTotal) {
            throw IOException("该线路文件大小不一致，已自动换线路")
        }
        if (total > 0 && resumeFrom > total) {
            throw IOException("断点超出该线路文件大小，已自动换线路")
        }
    }

    private fun requireSecureUrl(url: String) {
        if (NetPolicy.isCleartextPublic(url)) {
            throw IOException(
                "下载地址是明文 http，模型可能被篡改，已拒绝；" +
                    "请改用 https 地址",
            )
        }
    }

    companion object {
        @Volatile
        private var instance: VoiceModelStore? = null

        fun get(context: Context): VoiceModelStore =
            instance ?: synchronized(this) {
                instance ?: VoiceModelStore(context).also { instance = it }
            }

        /** Content-Range: bytes start-end/total → total（纯逻辑）。 */
        fun parseContentRangeTotal(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val total = header.substringAfterLast('/').trim()
            return total.toLongOrNull()?.takeIf { it > 0 }
        }

        /** SHA-256 十六进制格式校验（纯逻辑）。 */
        fun isValidSha256(text: String): Boolean =
            text.trim().matches(Regex("[0-9a-fA-F]{64}"))

        fun sha256Of(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        private fun dirSize(dir: File): Long =
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
