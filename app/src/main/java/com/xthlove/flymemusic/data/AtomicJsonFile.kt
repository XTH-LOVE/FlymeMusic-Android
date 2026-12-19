package com.xthlove.flymemusic.data

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * 本地 JSON 文件的原子写与损坏恢复（各 Store 共用）。
 *
 * 写：先写同目录临时文件并 fsync，再 rename 覆盖目标文件；
 * 覆盖前把上一版复制为 `<name>.bak`。进程被杀/断电最多丢
 * 最近一次变更，不会把整库写成半截文件。
 *
 * 读：目标文件解析失败时回退 `.bak` 并把备份恢复为目标文件；
 * 两份都损坏时把损坏文件改名保留为 `<name>.corrupt-<时间戳>`
 * （不直接覆盖清空，给人工找回留机会），返回空对象让 App 能启动。
 */
object AtomicJsonFile {

    /** 原子写入文本；成功返回 true。失败时目标文件保持原样。 */
    @Synchronized
    fun writeText(file: File, text: String): Boolean {
        val dir = file.parentFile ?: return false
        return try {
            dir.mkdirs()
            val tmp = File(dir, file.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                try { out.fd.sync() } catch (_: Exception) { /* 个别文件系统不支持 */ }
            }
            // 覆盖前留上一版备份，目标损坏时可回退
            if (file.exists() && file.length() > 0) {
                try { file.copyTo(File(dir, file.name + ".bak"), overwrite = true) }
                catch (_: Exception) { /* 备份失败不阻断主写 */ }
            }
            if (tmp.renameTo(file)) return true
            // 个别文件系统 rename 不能覆盖已存在文件：删目标再 rename，
            // 失败则从 .bak 恢复，避免整库丢失
            val bak = File(dir, file.name + ".bak")
            if (file.exists()) file.delete()
            if (tmp.renameTo(file)) return true
            if (bak.exists()) {
                try { bak.copyTo(file, overwrite = true) } catch (_: Exception) { }
            }
            tmp.delete()
            false
        } catch (_: Exception) {
            try { File(dir, file.name + ".tmp").delete() } catch (_: Exception) { }
            false
        }
    }

    /**
     * 读取 JSON 对象：主文件 → .bak → 保留损坏文件后返回空对象。
     * 文件不存在（首次启动）直接返回空对象，不产生 .corrupt 文件。
     */
    @Synchronized
    fun readJsonObject(file: File): JSONObject {
        if (!file.exists()) return JSONObject()
        parse(file)?.let { return it }
        val bak = File(file.parentFile, file.name + ".bak")
        parse(bak)?.let { recovered ->
            // 备份可用：恢复为主文件，后续写入在恢复版上继续
            try { bak.copyTo(file, overwrite = true) } catch (_: Exception) { }
            return recovered
        }
        // 主文件与备份都损坏：改名保留损坏现场，不让下一次 save 把它整库覆盖掉
        try {
            if (file.length() > 0) {
                file.renameTo(
                    File(file.parentFile, file.name + ".corrupt-" + System.currentTimeMillis()),
                )
            } else {
                file.delete()
            }
        } catch (_: Exception) { }
        return JSONObject()
    }

    private fun parse(file: File): JSONObject? = try {
        if (!file.exists() || file.length() == 0L) null
        else BoundedIo.readFileTextCapped(file, BoundedIo.MAX_SYNC_BYTES)
            ?.let { JSONObject(it) }
    } catch (_: Exception) {
        null
    }
}
