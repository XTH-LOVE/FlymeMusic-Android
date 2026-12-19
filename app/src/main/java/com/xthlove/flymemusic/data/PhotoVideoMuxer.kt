package com.xthlove.flymemusic.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

/**
 * 26 照片配乐短视频（尽力实现）：分享图做画面（缓慢推近）+
 * 歌曲中段约 12 秒音频，MediaCodec 编 AVC+AAC、MediaMuxer 合 MP4。
 *
 * 音频来源优先级：已下载文件 → 本地歌曲文件 → 解析直链后整首
 * 下载到缓存（上限 32MB）再截段。任一步失败返回 Failure(原因)，
 * UI 明说「视频没做成，可先分享图片」，不假装成功。
 *
 * 已知限制：
 * - 直链是加密/分片（如部分平台 m4s）或下载超上限时做不了；
 * - 画面是静态图推近，不是真视频素材；
 * - 编码在 CPU 上逐帧转 YUV，约需数秒到十几秒，有进度回调。
 */
object PhotoVideoMuxer {

    sealed interface Result {
        data class Success(val file: File, val durationSec: Int) : Result
        data class Failure(val reason: String) : Result
    }

    private const val VIDEO_W = 720
    private const val VIDEO_H = 900 // 4:5，与分享图一致
    private const val FPS = 12
    private const val DURATION_SEC = 12
    private const val MAX_DOWNLOAD_BYTES = 32L * 1024 * 1024

    private class EncodedSample(
        val data: ByteArray,
        val ptsUs: Long,
        val flags: Int,
    )

    /**
     * 合成视频。必须在协程里调用（内部切 IO）；[onProgress] 0..1
     * 在 IO 线程回调，UI 侧自行切主线程更新状态。
     */
    suspend fun makeVideo(
        context: Context,
        shareImage: Bitmap,
        track: Track,
        gd: GdApi,
        onProgress: (Float) -> Unit = {},
    ): Result = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        var tempAudio: File? = null
        try {
            onProgress(0.02f)
            val audioFile = resolveAudioFile(appContext, track, gd) { f ->
                tempAudio = f
            } ?: return@withContext Result.Failure(
                "拿不到这首歌的音频文件（直链下载失败或文件过大），视频没做成",
            )
            onProgress(0.18f)
            val outDir = File(appContext.cacheDir, "share").apply { mkdirs() }
            val outFile = File(
                outDir, "photo-music-${System.currentTimeMillis()}.mp4",
            )
            val ok = encode(
                shareImage, audioFile, outFile,
            ) { p -> onProgress(0.18f + p * 0.82f) }
            if (!ok || !outFile.exists() || outFile.length() < 10_000) {
                outFile.delete()
                Result.Failure("视频编码失败（这首歌的音频格式可能不受支持），可先分享图片")
            } else {
                onProgress(1f)
                Result.Success(outFile, DURATION_SEC)
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Result.Failure("视频合成失败：${e.message ?: "未知错误"}，可先分享图片")
        } finally {
            tempAudio?.delete()
        }
    }

    /** 解析可被 MediaExtractor 打开的本地音频文件。 */
    private suspend fun resolveAudioFile(
        context: Context,
        track: Track,
        gd: GdApi,
        onTemp: (File) -> Unit,
    ): File? {
        // 1) 已下载
        DownloadManager.localFile(track)?.let { if (it.exists()) return it }
        // 2) 本地歌曲
        if (track.localUri.isNotBlank()) {
            val uri = Uri.parse(track.localUri)
            if (uri.scheme == "file" || uri.scheme == null) {
                val f = File(uri.path ?: track.localUri)
                if (f.exists()) return f
            } else {
                copyUriToTemp(context, uri)?.let { onTemp(it); return it }
            }
        }
        // 3) 直链下载（整首，上限 32MB；超限放弃，不做分片猜测）
        val url = try {
            gd.streamUrl(track, 320)
        } catch (_: Exception) {
            return null
        }
        if (!url.startsWith("http")) return null
        val temp = File(context.cacheDir, "photo-music-audio.tmp")
        onTemp(temp)
        return if (downloadTo(url, temp)) temp else null
    }

    private fun copyUriToTemp(context: Context, uri: Uri): File? { return try {
        val temp = File(context.cacheDir, "photo-music-audio.tmp")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(temp).use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    total += read
                    if (total > MAX_DOWNLOAD_BYTES) return null
                    out.write(buf, 0, read)
                }
            }
        } ?: return null
        temp
    } catch (_: Exception) {
        null
    } }

    private fun downloadTo(url: String, dest: File): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
                )
                setRequestProperty("Referer", "https://www.bilibili.com/")
            }
            if (conn.responseCode !in 200..299) return false
            if (conn.contentLengthLong > 64L * 1024 * 1024) return false
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        total += read
                        if (total > MAX_DOWNLOAD_BYTES) return false
                        out.write(buf, 0, read)
                    }
                }
            }
            dest.length() > 10_000
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * 编码主流程：音频解码→AAC 重编码与视频逐帧编码并行推进，
     * 编码样本先收集内存（12 秒量级很小），最后按 pts 交错写 muxer，
     * 避开 MediaMuxer 对跨轨时间戳顺序的挑剔。
     */
    private suspend fun encode(
        image: Bitmap,
        audioFile: File,
        outFile: File,
        onProgress: (Float) -> Unit,
    ): Boolean {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var audioEncoder: MediaCodec? = null
        var videoEncoder: MediaCodec? = null
        try {
            extractor.setDataSource(audioFile.absolutePath)
            var audioTrack = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioTrack = i; audioFormat = f; break
                }
            }
            if (audioTrack < 0 || audioFormat == null) return false
            extractor.selectTrack(audioTrack)
            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return false
            val sampleRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                .coerceIn(1, 2)
            val durationUs = if (audioFormat.containsKey(MediaFormat.KEY_DURATION)) {
                audioFormat.getLong(MediaFormat.KEY_DURATION)
            } else 0L
            // 取中段：长歌从约 30% 处开始（多半进副歌），短歌从头
            val startUs = if (durationUs > 60_000_000L) {
                min((durationUs * 0.30).toLong(), 50_000_000L)
            } else 0L
            if (startUs > 0) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            val targetUs = DURATION_SEC * 1_000_000L

            decoder = MediaCodec.createDecoderByType(mime).apply {
                configure(audioFormat, null, null, 0); start()
            }
            val aacFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels,
            ).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(
                    MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC,
                )
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            }
            audioEncoder = MediaCodec.createEncoderByType(
                MediaFormat.MIMETYPE_AUDIO_AAC,
            ).apply { configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); start() }

            // 视频编码器：优先 NV12（semiplanar），其次 I420（planar）
            val videoMime = MediaFormat.MIMETYPE_VIDEO_AVC
            videoEncoder = MediaCodec.createEncoderByType(videoMime)
            val colorFormat = pickColorFormat(videoEncoder, videoMime)
                ?: return false
            val videoFormat = MediaFormat.createVideoFormat(
                videoMime, VIDEO_W, VIDEO_H,
            ).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
                setInteger(MediaFormat.KEY_BIT_RATE, 2_400_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            videoEncoder.configure(
                videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            videoEncoder.start()

            val audioSamples = mutableListOf<EncodedSample>()
            val videoSamples = mutableListOf<EncodedSample>()
            var audioOutFormat: MediaFormat? = null
            var videoOutFormat: MediaFormat? = null

            var extractorDone = false
            var decoderDone = false
            var audioEncoderDone = false
            var videoEncoderDone = false
            var firstPtsUs = -1L
            var lastAudioPtsUs = 0L
            var framesFed = 0
            var audioEosQueued = false
            var videoEosQueued = false
            val totalFrames = DURATION_SEC * FPS
            val info = MediaCodec.BufferInfo()
            var idleRounds = 0

            while (!audioEncoderDone || !videoEncoderDone) {
                coroutineContext.ensureActive()
                var progressed = false

                // ---- 喂解码器（压缩音频） ----
                if (!extractorDone) {
                    val inIdx = decoder.dequeueInputBuffer(0)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0 || extractor.sampleTime - startUs > targetUs) {
                            decoder.queueInputBuffer(
                                inIdx, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            extractorDone = true
                        } else {
                            decoder.queueInputBuffer(
                                inIdx, 0, size, extractor.sampleTime, 0,
                            )
                            extractor.advance()
                        }
                        progressed = true
                    }
                }
                // ---- 解码输出 PCM → AAC 编码器 ----
                if (!decoderDone) {
                    val outIdx = decoder.dequeueOutputBuffer(info, 0)
                    if (outIdx >= 0) {
                        val pcm = decoder.getOutputBuffer(outIdx)!!
                        if (firstPtsUs < 0 && info.size > 0) firstPtsUs = info.presentationTimeUs
                        val relPts = max(0L, info.presentationTimeUs -
                            if (firstPtsUs < 0) info.presentationTimeUs else firstPtsUs)
                        val isEos = info.flags and
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (info.size > 0 && relPts <= targetUs) {
                            feedAudioEncoder(audioEncoder, pcm, info, relPts)
                            lastAudioPtsUs = relPts
                        }
                        if (isEos || relPts > targetUs) {
                            decoderDone = true
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        progressed = true
                    }
                }
                // ---- 收 AAC 样本 ----
                if (!audioEncoderDone) {
                    val outIdx = audioEncoder.dequeueOutputBuffer(info, 0)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                            audioOutFormat = audioEncoder.outputFormat
                        outIdx >= 0 -> {
                            collectSample(
                                audioEncoder, outIdx, info, audioSamples,
                            )
                            if (info.flags and
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            ) audioEncoderDone = true
                            progressed = true
                        }
                    }
                }
                // ---- 喂视频帧（按音频进度推，音频先行防时间戳倒挂） ----
                val framesDue = min(
                    totalFrames,
                    ((lastAudioPtsUs * FPS) / 1_000_000L).toInt() + 2,
                )
                if (framesFed < framesDue ||
                    (decoderDone && framesFed < totalFrames)
                ) {
                    val inIdx = videoEncoder.dequeueInputBuffer(0)
                    if (inIdx >= 0) {
                        val buf = videoEncoder.getInputBuffer(inIdx)!!
                        buf.clear()
                        val frame = renderFrame(image, framesFed, totalFrames)
                        writeYuv(frame, buf, colorFormat)
                        frame.recycle()
                        val ptsUs = framesFed * 1_000_000L / FPS
                        videoEncoder.queueInputBuffer(
                            inIdx, 0, buf.position(), ptsUs, 0,
                        )
                        framesFed++
                        onProgress(
                            (framesFed.toFloat() / totalFrames).coerceIn(0f, 1f),
                        )
                        progressed = true
                    }
                }
                // ---- 收视频样本 ----
                if (!videoEncoderDone) {
                    val outIdx = videoEncoder.dequeueOutputBuffer(info, 0)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                            videoOutFormat = videoEncoder.outputFormat
                        outIdx >= 0 -> {
                            collectSample(
                                videoEncoder, outIdx, info, videoSamples,
                            )
                            if (info.flags and
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            ) videoEncoderDone = true
                            progressed = true
                        }
                    }
                }

                // EOS 独立重试：输入缓冲一时拿不到不能卡死整轮
                if (decoderDone && !audioEosQueued) {
                    val eIdx = audioEncoder.dequeueInputBuffer(0)
                    if (eIdx >= 0) {
                        audioEncoder.queueInputBuffer(
                            eIdx, 0, 0, lastAudioPtsUs,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                        )
                        audioEosQueued = true
                        progressed = true
                    }
                }
                if (framesFed >= totalFrames && !videoEosQueued) {
                    val eIdx = videoEncoder.dequeueInputBuffer(0)
                    if (eIdx >= 0) {
                        videoEncoder.queueInputBuffer(
                            eIdx, 0, 0,
                            totalFrames * 1_000_000L / FPS,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                        )
                        videoEosQueued = true
                        progressed = true
                    }
                }

                if (progressed) {
                    idleRounds = 0
                } else {
                    // 无进展让出 CPU；长时间无进展判定卡死放弃
                    if (++idleRounds > 3000) return false
                    Thread.sleep(2)
                }
            }

            if (audioOutFormat == null || videoOutFormat == null) return false
            if (audioSamples.isEmpty() || videoSamples.isEmpty()) return false

            // ---- 写 MP4（双轨按 pts 交错） ----
            val muxer = MediaMuxer(
                outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
            )
            try {
                val vTrack = muxer.addTrack(videoOutFormat)
                val aTrack = muxer.addTrack(audioOutFormat)
                muxer.start()
                var vi = 0; var ai = 0
                val buf = ByteBuffer.allocate(512 * 1024)
                while (vi < videoSamples.size || ai < audioSamples.size) {
                    val takeVideo = when {
                        ai >= audioSamples.size -> true
                        vi >= videoSamples.size -> false
                        else -> videoSamples[vi].ptsUs <= audioSamples[ai].ptsUs
                    }
                    val sample = if (takeVideo) videoSamples[vi++] else audioSamples[ai++]
                    buf.clear()
                    if (sample.data.size > buf.capacity()) {
                        // 单样本超缓冲（极少见）：临时扩容
                        val big = ByteBuffer.wrap(sample.data)
                        muxer.writeSampleData(
                            if (takeVideo) vTrack else aTrack, big,
                            MediaCodec.BufferInfo().apply {
                                set(0, sample.data.size, sample.ptsUs, sample.flags)
                            },
                        )
                    } else {
                        buf.put(sample.data)
                        buf.flip()
                        muxer.writeSampleData(
                            if (takeVideo) vTrack else aTrack, buf,
                            MediaCodec.BufferInfo().apply {
                                set(0, sample.data.size, sample.ptsUs, sample.flags)
                            },
                        )
                    }
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
            return true
        } finally {
            try { decoder?.stop(); decoder?.release() } catch (_: Exception) { }
            try { audioEncoder?.stop(); audioEncoder?.release() } catch (_: Exception) { }
            try { videoEncoder?.stop(); videoEncoder?.release() } catch (_: Exception) { }
            try { extractor.release() } catch (_: Exception) { }
        }
    }

    /** PCM 分块喂 AAC 编码器（单块可能超编码器输入缓冲）。 */
    private fun feedAudioEncoder(
        encoder: MediaCodec,
        pcm: ByteBuffer,
        info: MediaCodec.BufferInfo,
        ptsUs: Long,
    ) {
        var offset = info.offset
        val end = info.offset + info.size
        while (offset < end) {
            val inIdx = encoder.dequeueInputBuffer(10_000)
            if (inIdx < 0) return // 编码器忙，丢这一小块（12 秒片段可接受）
            val inBuf = encoder.getInputBuffer(inIdx)!!
            inBuf.clear()
            val chunk = min(inBuf.capacity(), end - offset)
            val slice = pcm.duplicate()
            slice.position(offset)
            slice.limit(offset + chunk)
            inBuf.put(slice)
            encoder.queueInputBuffer(inIdx, 0, chunk, ptsUs, 0)
            offset += chunk
        }
    }

    private fun collectSample(
        codec: MediaCodec,
        index: Int,
        info: MediaCodec.BufferInfo,
        out: MutableList<EncodedSample>,
    ) {
        if (info.size > 0 &&
            info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
        ) {
            val buf = codec.getOutputBuffer(index)!!
            buf.position(info.offset)
            buf.limit(info.offset + info.size)
            val data = ByteArray(info.size)
            buf.get(data)
            out.add(EncodedSample(data, info.presentationTimeUs, info.flags))
        }
        codec.releaseOutputBuffer(index, false)
    }

    private fun pickColorFormat(codec: MediaCodec, mime: String): Int? {
        val caps = try {
            codec.codecInfo.getCapabilitiesForType(mime)
        } catch (_: Exception) {
            return null
        }
        val formats = caps.colorFormats.toSet()
        return when {
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar in formats ->
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar in formats ->
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
            else -> null
        }
    }

    /** 渲染一帧：分享图缓慢推近（1.00→1.07 倍），输出 720x900。 */
    private fun renderFrame(image: Bitmap, frame: Int, totalFrames: Int): Bitmap {
        val out = Bitmap.createBitmap(VIDEO_W, VIDEO_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val t = if (totalFrames <= 1) 0f else frame.toFloat() / (totalFrames - 1)
        val zoom = 1f + t * 0.07f
        val srcW = (image.width / zoom).toInt().coerceAtLeast(2)
        val srcH = (image.height / zoom).toInt().coerceAtLeast(2)
        val left = (image.width - srcW) / 2
        val top = (image.height - srcH) / 2
        canvas.drawBitmap(
            image,
            Rect(left, top, left + srcW, top + srcH),
            Rect(0, 0, VIDEO_W, VIDEO_H),
            null,
        )
        return out
    }

    /** ARGB → NV12（semiplanar）或 I420（planar），BT.601 limited range。 */
    private fun writeYuv(frame: Bitmap, out: ByteBuffer, colorFormat: Int) {
        val w = VIDEO_W; val h = VIDEO_H
        val pixels = IntArray(w * h)
        frame.getPixels(pixels, 0, w, 0, 0, w, h)
        val yPlane = ByteArray(w * h)
        val uPlane = ByteArray(w * h / 4)
        val vPlane = ByteArray(w * h / 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = pixels[y * w + x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val yv = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yPlane[y * w + x] = yv.coerceIn(0, 255).toByte()
                if (x % 2 == 0 && y % 2 == 0) {
                    val uvIndex = (y / 2) * (w / 2) + x / 2
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    uPlane[uvIndex] = u.coerceIn(0, 255).toByte()
                    vPlane[uvIndex] = v.coerceIn(0, 255).toByte()
                }
            }
        }
        out.put(yPlane)
        if (colorFormat ==
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
        ) {
            val uv = ByteArray(w * h / 2)
            for (i in uPlane.indices) {
                uv[i * 2] = uPlane[i]
                uv[i * 2 + 1] = vPlane[i]
            }
            out.put(uv)
        } else {
            out.put(uPlane)
            out.put(vPlane)
        }
    }

    /** 保存视频到相册 Movies/FlymeMusic（Android 10+ 免权限）。 */
    suspend fun saveVideoToGallery(context: Context, file: File): Boolean =
        withContext(Dispatchers.IO) {
            try {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    return@withContext false
                }
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(
                        MediaStore.Video.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_MOVIES + "/FlymeMusic",
                    )
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values,
                ) ?: return@withContext false
                val ok = context.contentResolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    true
                } ?: false
                if (ok) {
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    context.contentResolver.update(uri, values, null, null)
                } else {
                    context.contentResolver.delete(uri, null, null)
                }
                ok
            } catch (_: Exception) {
                false
            }
        }

    /** 拉起系统分享视频（文件须在 cache/share，FileProvider 已配置）。 */
    fun shareVideo(context: Context, file: File): Boolean = try {
        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", file,
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享配乐短视频"))
        true
    } catch (_: Exception) {
        false
    }
}
