package com.xthlove.flymemusic.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * 本地导入文件落盘（歌曲/有声书导入共用）。
 *
 * 真机问题「导入后用不了」的根因：旧代码只把 SAF 返回的
 * content:// Uri 存进曲库，靠 takePersistableUriPermission
 * 续命，且失败被静默吞掉。不少来源（文件管理器转发、微信/QQ
 * 下载目录、云盘）根本不给持久授权，或授权在重启/清理后失效，
 * 导入时看着成功，之后播放器打开 Uri 直接被系统拒绝。
 *
 * 修法：导入时把文件字节复制到 App 私有目录
 * （filesDir/<subDir>/，按内容 SHA-256 命名天然去重），曲库
 * 存 file:// 路径，播放不再依赖任何外部授权，原文件删掉也
 * 能播。文件夹整夹导入体积大，优先用持久授权引用原文件，
 * 只有授权确实没拿到时才逐首复制兜底（见 [tryPersistRead]）。
 */
object LocalImportFiles {

    /** 单文件复制上限（无损专辑单曲也够用），超限人话报错。 */
    private const val MAX_IMPORT_BYTES = 1024L * 1024 * 1024

    class ImportException(message: String) : Exception(message)

    /**
     * 尝试拿持久读授权并验证真的拿到了（旧代码只调用不验证，
     * 失败静默）。返回 true 表示重启后 Uri 仍可读。
     */
    fun tryPersistRead(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            context.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isReadPermission
            }
        } catch (_: Exception) {
            false
        }
    }

    /** 已有持久读授权（文件夹重扫时判断引用是否还有效）。 */
    fun hasPersistedRead(context: Context, uri: Uri): Boolean =
        runCatching {
            context.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isReadPermission
            }
        }.getOrDefault(false)

    /**
     * 把 [uri] 的字节复制到 filesDir/[subDir]/，按内容哈希命名；
     * 同内容重复导入直接复用已有文件。返回私有文件。
     * IO 线程调用；失败抛 [ImportException]（人话原因）。
     */
    fun copyToPrivate(
        context: Context,
        uri: Uri,
        subDir: String,
        displayName: String,
    ): File {
        val appContext = context.applicationContext
        val dir = File(appContext.filesDir, subDir).apply { mkdirs() }
        val ext = displayName.substringAfterLast('.', "")
            .lowercase()
            .filter { it.isLetterOrDigit() }
            .take(5)
            .ifBlank { "audio" }
        val tmp = File(
            dir,
            ".tmp-${System.currentTimeMillis()}-${(0..99999).random()}",
        )
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val input = try {
                appContext.contentResolver.openInputStream(uri)
            } catch (e: SecurityException) {
                throw ImportException(
                    "「$displayName」没给读取权限，重新选一次",
                )
            } catch (e: Exception) {
                throw ImportException(
                    "「$displayName」打不开（可能已被移动或删除）",
                )
            } ?: throw ImportException(
                "「$displayName」打不开（可能已被移动或删除）",
            )
            input.use { ins ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(128 * 1024)
                    var total = 0L
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMPORT_BYTES) {
                            throw ImportException(
                                "「$displayName」太大了（超过 1GB），没导入",
                            )
                        }
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                }
            }
        } catch (e: ImportException) {
            runCatching { tmp.delete() }
            throw e
        } catch (e: SecurityException) {
            runCatching { tmp.delete() }
            throw ImportException("「$displayName」读取时权限失效，重新选一次")
        } catch (e: IOException) {
            runCatching { tmp.delete() }
            throw ImportException(
                "「$displayName」没复制完（手机空间不足或文件损坏），" +
                    "清一下空间再导入",
            )
        }
        if (!tmp.isFile || tmp.length() == 0L) {
            runCatching { tmp.delete() }
            throw ImportException("「$displayName」是空文件，没导入")
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        val target = File(dir, "$hash.$ext")
        if (target.isFile && target.length() == tmp.length()) {
            // 同内容已导入过：复用已有副本，不占双份空间
            runCatching { tmp.delete() }
            return target
        }
        if (!tmp.renameTo(target)) {
            // 跨文件系统等极端情况：复制兜底
            try {
                tmp.inputStream().use { ins ->
                    FileOutputStream(target).use { out -> ins.copyTo(out) }
                }
                runCatching { tmp.delete() }
            } catch (e: IOException) {
                runCatching { tmp.delete() }
                runCatching { target.delete() }
                throw ImportException(
                    "「$displayName」保存失败（手机空间不足），清一下空间再导入",
                )
            }
        }
        return target
    }
}
