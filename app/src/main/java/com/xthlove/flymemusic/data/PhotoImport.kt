package com.xthlove.flymemusic.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * 照片导入统一入口（头像 / 照片配乐 / AI 发图共用）。
 *
 * 真机问题「任何照片都识别不了」的根因组合：
 * 1) 旧代码对 Photo Picker / GetContent 返回的临时 Uri 反复
 *    openInputStream（读尺寸一次、解码一次、读 EXIF 再一次）。
 *    这类 Uri 只有临时授权，部分机型（HyperOS 相册/云相册）与
 *    云端提供方的流只能打开一次，第二次打开返回空或抛
 *    SecurityException，且旧代码把异常全吞成 null，用户只看到
 *    「读不出来」。修法：选完图第一时间只打开一次，把字节流式
 *    复制到 App 私有目录，之后所有处理都读本地文件，与临时
 *    授权彻底解耦。
 * 2) BitmapFactory 解不了 HEIC/HEIF/AVIF（小米/红米相机默认
 *    高效格式拍的照片全是 HEIF），旧代码 bounds 读到 -1 直接
 *    判死。修法：BitmapFactory 失败后走 ImageDecoder（API 28+，
 *    系统编解码器，支持 HEIF/AVIF 且自带 EXIF 转正）。
 * 3) 大图整张进内存 OOM 被吞。修法：先读尺寸算采样率降采样，
 *    解码后长边再精确压到上限；OOM 时自动降一档重试。
 *
 * 失败一律抛 [PhotoImportException] 带人话原因（格式/权限/空间/
 * 文件损坏分开说），调用方直接 toast，不再统一「换一张试试」。
 */
class PhotoImportException(message: String) : Exception(message)

object PhotoImport {

    /** 单张照片复制上限：RAW/DNG 也够用，超限人话报错不吞内存。 */
    private const val MAX_PHOTO_BYTES = 128L * 1024 * 1024

    /**
     * 选图后立即调用（IO 线程）：单次打开 [uri] 复制到私有缓存，
     * 降采样解码到长边 ≤ [maxSide] 并按 EXIF 转正，返回 Bitmap。
     * 临时副本用完即删。失败抛 [PhotoImportException]。
     */
    fun decodeFromUri(context: Context, uri: Uri, maxSide: Int): Bitmap {
        val appContext = context.applicationContext
        val dir = File(appContext.cacheDir, "photo-import").apply { mkdirs() }
        val tmp = File(
            dir,
            "import-${System.currentTimeMillis()}-${(0..99999).random()}.img",
        )
        try {
            copyUriOnce(appContext, uri, tmp)
            return decodeFile(tmp, maxSide)
                ?: throw PhotoImportException(describeFailure(tmp))
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /** 只打开一次 Uri，流式复制到 [dest]；失败抛人话异常。 */
    private fun copyUriOnce(context: Context, uri: Uri, dest: File) {
        val input = try {
            context.contentResolver.openInputStream(uri)
        } catch (e: SecurityException) {
            throw PhotoImportException(
                "系统没给这张照片的读取权限，重新选一次试试",
            )
        } catch (e: Exception) {
            throw PhotoImportException(
                "这张照片打不开（可能已被移动或删除），重新选一张",
            )
        } ?: throw PhotoImportException(
            "这张照片打不开（可能已被移动或删除），重新选一张",
        )
        try {
            input.use { ins ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(128 * 1024)
                    var total = 0L
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_PHOTO_BYTES) {
                            throw PhotoImportException(
                                "这张照片太大了（超过 128MB），" +
                                    "先在相册里压缩或转成 JPG 再选",
                            )
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
        } catch (e: PhotoImportException) {
            throw e
        } catch (e: SecurityException) {
            throw PhotoImportException(
                "读取这张照片时权限失效了，重新选一次试试",
            )
        } catch (e: IOException) {
            throw PhotoImportException(
                "照片没读完（存储空间不足或文件损坏），" +
                    "清一下空间或换一张试试",
            )
        }
        if (!dest.isFile || dest.length() == 0L) {
            throw PhotoImportException(
                "选到的照片是空文件，换一张试试",
            )
        }
    }

    /**
     * 从本地文件降采样解码（长边 ≤ [maxSide]，EXIF 转正）。
     * BitmapFactory 优先（JPEG/PNG/WebP/GIF），失败走
     * ImageDecoder（HEIF/AVIF 等）；OOM 自动降档重试。
     * 全部失败返回 null，原因用 [describeFailure] 生成。
     */
    fun decodeFile(file: File, maxSide: Int): Bitmap? {
        var target = maxSide.coerceAtLeast(64)
        while (true) {
            try {
                decodeFileOnce(file, target)?.let { return it }
                return null
            } catch (_: OutOfMemoryError) {
                if (target <= 512) return null
                target /= 2
            }
        }
    }

    private fun decodeFileOnce(file: File, maxSide: Int): Bitmap? {
        // 1) BitmapFactory：先只读尺寸，再按采样率解码
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, bounds) }
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, maxSide)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = runCatching {
                BitmapFactory.decodeFile(file.absolutePath, opts)
            }.getOrNull()
            if (decoded != null) {
                val rotated = applyExifOrientation(file, decoded)
                return scaleDown(rotated, maxSide)
            }
        }
        // 2) ImageDecoder 兜底：HEIC/HEIF/AVIF 等 BitmapFactory
        //    解不了的格式；它自带 EXIF 转正，不要再手动旋转。
        if (Build.VERSION.SDK_INT >= 28) {
            val decoded = runCatching {
                val source = ImageDecoder.createSource(file)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize(
                        sampleFor(info.size.width, info.size.height, maxSide),
                    )
                }
            }.getOrNull()
            if (decoded != null) return scaleDown(decoded, maxSide)
        }
        return null
    }

    /** 从内存字节降采样解码（主题包预览图等），失败返回 null。 */
    fun decodeBytes(bytes: ByteArray, maxSide: Int): Bitmap? {
        if (bytes.isEmpty()) return null
        var target = maxSide.coerceAtLeast(64)
        while (true) {
            try {
                return decodeBytesOnce(bytes, target)
            } catch (_: OutOfMemoryError) {
                if (target <= 512) return null
                target /= 2
            }
        }
    }

    private fun decodeBytesOnce(bytes: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, maxSide)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = runCatching {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            }.getOrNull()
            if (decoded != null) {
                val orientation = runCatching {
                    ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
                return scaleDown(rotateByOrientation(decoded, orientation), maxSide)
            }
        }
        if (Build.VERSION.SDK_INT >= 28) {
            val decoded = runCatching {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize(
                        sampleFor(info.size.width, info.size.height, maxSide),
                    )
                }
            }.getOrNull()
            if (decoded != null) return scaleDown(decoded, maxSide)
        }
        return null
    }

    /** 采样率：解码后长边不小于 maxSide（再精确缩放），不整张进内存。 */
    private fun sampleFor(width: Int, height: Int, maxSide: Int): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= maxSide) sample *= 2
        return sample
    }

    private fun scaleDown(bitmap: Bitmap, maxSide: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxSide) return bitmap
        val scale = maxSide.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    private fun applyExifOrientation(file: File, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            FileInputStream(file).use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
        return rotateByOrientation(bitmap, orientation)
    }

    private fun rotateByOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f); matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f); matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        val rotated = runCatching {
            Bitmap.createBitmap(
                bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true,
            )
        }.getOrNull() ?: return bitmap
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    /**
     * 解码失败时按文件头嗅探格式，给人话原因而不是统一「换一张」。
     */
    fun describeFailure(file: File): String {
        val head = ByteArray(32)
        val read = runCatching {
            FileInputStream(file).use { it.read(head) }
        }.getOrDefault(0)
        if (read <= 0) return "选到的照片是空文件，换一张试试"
        fun ascii(from: Int, len: Int): String =
            if (read >= from + len) {
                String(head, from, len, Charsets.US_ASCII)
            } else {
                ""
            }
        val brand = ascii(8, 4)
        return when {
            ascii(4, 4) == "ftyp" && brand in setOf(
                "heic", "heix", "hevc", "hevx", "heim", "heis",
                "mif1", "mif2", "msf1", "heif",
            ) -> "这张是 HEIC/HEIF 格式，这台手机系统解不开。" +
                "去相册把它转成 JPG（分享/编辑里另存）再选"
            ascii(4, 4) == "ftyp" && brand in setOf("avif", "avis") ->
                "这张是 AVIF 格式，这台手机系统解不开，" +
                    "转成 JPG 或 PNG 再选"
            head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() ->
                "这张 JPG 照片损坏了或没下载完整，换一张试试"
            ascii(0, 4) == "\u0089PNG" || ascii(1, 3) == "PNG" ->
                "这张 PNG 图片损坏了，换一张试试"
            ascii(0, 4) == "RIFF" && ascii(8, 4) == "WEBP" ->
                "这张 WebP 图片解不出来，换一张试试"
            ascii(0, 3) == "GIF" ->
                "这张 GIF 解不出来，换一张静态图试试"
            else ->
                "这个文件认不出是照片（可能不是图片，或格式太特殊），" +
                    "选 JPG、PNG 或相册里的照片试试"
        }
    }
}
