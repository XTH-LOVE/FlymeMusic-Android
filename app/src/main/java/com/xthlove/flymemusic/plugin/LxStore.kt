package com.xthlove.flymemusic.plugin

import android.content.Context
import com.xthlove.flymemusic.data.AtomicJsonFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 自定义音源脚本的本地存储：filesDir/lx-sources/
 * - index.json：记录列表（元数据/开关/顺序/健康度），原子写
 * - <id>.js：脚本正文（应用私有目录，其他应用不可读）
 * 脚本不进账号云同步、不进备份导出（来源由用户自己保管）。
 */
class LxStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "lx-sources")
        .apply { mkdirs() }
    private val indexFile = File(dir, "index.json")
    private val lock = Any()

    private val _scripts = MutableStateFlow(loadIndex())
    val scripts: StateFlow<List<LxScriptRecord>> = _scripts

    private fun loadIndex(): List<LxScriptRecord> {
        val root = AtomicJsonFile.readJsonObject(indexFile)
        val arr = root.optJSONArray("scripts") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .map { LxScriptRecord.fromJson(it) }
            .filter { it.id.isNotBlank() && scriptFile(it.id).exists() }
            .sortedBy { it.order }
    }

    private fun persistLocked() {
        val root = JSONObject().put(
            "scripts",
            JSONArray(_scripts.value.map { it.toJson() }),
        )
        AtomicJsonFile.writeText(indexFile, root.toString())
    }

    private fun scriptFile(id: String): File =
        File(dir, id.replace(Regex("""[^A-Za-z0-9\-]"""), "_") + ".js")

    fun scriptText(id: String): String? = try {
        scriptFile(id).takeIf { it.exists() }?.let {
            com.xthlove.flymemusic.data.BoundedIo
                .readFileTextCapped(it, LxProtocol.MAX_SCRIPT_BYTES)
        }
    } catch (_: Exception) { null }

    fun get(id: String): LxScriptRecord? = _scripts.value.firstOrNull { it.id == id }

    /**
     * 导入脚本。同内容（sha256 相同）视为更新同一条：保留顺序/
     * 健康度/子源开关，刷新元数据与正文，sources 清空待下次
     * 初始化重新声明。enabled 以导入确认框的选择为准并落盘：
     * 旧版更新时忽略该参数，用户禁用后重导入勾了「启用」仍是
     * 禁用（或反之），界面提示与实际状态对不上。
     * 返回 (记录, 是否更新已有)。
     */
    fun import(
        script: String,
        origin: String,
        fallbackName: String,
        enabled: Boolean,
    ): Pair<LxScriptRecord, Boolean> {
        val bytes = script.toByteArray(Charsets.UTF_8)
        require(bytes.isNotEmpty()) { "脚本为空" }
        require(bytes.size <= LxProtocol.MAX_SCRIPT_BYTES) { "脚本超过 2MB 上限" }
        val sha = LxProtocol.sha256Hex(script)
        val meta = LxScriptMeta.parse(script, fallbackName.ifBlank { "未命名音源" })
        synchronized(lock) {
            val existing = _scripts.value.firstOrNull { it.sha256 == sha }
            if (existing != null) {
                val updated = existing.copy(
                    meta = meta, origin = origin, sizeBytes = bytes.size,
                    sources = emptyList(), lastError = "",
                    enabled = enabled,
                    cooldownUntil = if (enabled) 0 else existing.cooldownUntil,
                    consecutiveFail = if (enabled) 0 else existing.consecutiveFail,
                )
                AtomicJsonFile.writeText(scriptFile(existing.id), script)
                _scripts.value = _scripts.value.map {
                    if (it.id == existing.id) updated else it
                }
                persistLocked()
                return updated to true
            }
            val id = "lx" + System.currentTimeMillis().toString(36) + sha.take(6)
            val record = LxScriptRecord(
                id = id, meta = meta, origin = origin, sha256 = sha,
                sizeBytes = bytes.size, enabled = enabled,
                order = (_scripts.value.maxOfOrNull { it.order } ?: -1) + 1,
                installedAt = System.currentTimeMillis(),
            )
            check(AtomicJsonFile.writeText(scriptFile(id), script)) { "脚本写入失败" }
            _scripts.value = _scripts.value + record
            persistLocked()
            return record to false
        }
    }

    fun setEnabled(id: String, enabled: Boolean) = update(id) {
        it.copy(enabled = enabled, cooldownUntil = 0, consecutiveFail = 0)
    }

    /** 子源平台逐个开关（音源管理页）；关掉后该平台不参与搜索与取链。 */
    fun setSubEnabled(id: String, key: String, enabled: Boolean) = update(id) { r ->
        val next = if (enabled) {
            r.disabledKeys.filterNot { LxProtocol.keyMatches(it, key) }.toSet()
        } else {
            r.disabledKeys + key
        }
        r.copy(disabledKeys = next, cooldownUntil = 0, consecutiveFail = 0)
    }

    /** 手动排序：与相邻一条交换 order（健康分之外的小权重）。 */
    fun move(id: String, delta: Int) {
        synchronized(lock) {
            val list = _scripts.value.sortedBy { it.order }.toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            val target = idx + delta
            if (idx < 0 || target !in list.indices) return
            val a = list[idx]; val b = list[target]
            list[idx] = a.copy(order = b.order)
            list[target] = b.copy(order = a.order)
            _scripts.value = list.sortedBy { it.order }
            persistLocked()
        }
    }

    fun delete(id: String) {
        synchronized(lock) {
            _scripts.value = _scripts.value.filter { it.id != id }
            try { scriptFile(id).delete() } catch (_: Exception) { }
            persistLocked()
        }
    }

    fun update(id: String, transform: (LxScriptRecord) -> LxScriptRecord) {
        synchronized(lock) {
            var changed = false
            _scripts.value = _scripts.value.map {
                if (it.id == id) {
                    changed = true
                    transform(it)
                } else it
            }
            if (changed) persistLocked()
        }
    }

    /**
     * 记录一次动作结果：EWMA 健康度 + 连续失败进冷却。
     * 聚合脚本单曲要试多个后端、个别平台（如酷狗 hash 缺失）失败
     * 不代表整脚本不可用，阈值放宽到 5 连败冷却 2 分钟，避免
     * 「播几首就被冷却、看起来像没启用」。
     */
    fun recordResult(id: String, success: Boolean, latencyMs: Long, error: String = "") {
        update(id) { r ->
            val alpha = if (r.samples < 5) 0.4 else 0.2
            val failStreak = if (success) 0 else r.consecutiveFail + 1
            r.copy(
                successEwma = r.successEwma +
                    alpha * ((if (success) 1.0 else 0.0) - r.successEwma),
                latencyEwmaMs = if (success) {
                    r.latencyEwmaMs +
                        alpha * (latencyMs.coerceIn(0, 30_000) - r.latencyEwmaMs)
                } else r.latencyEwmaMs,
                samples = r.samples + 1,
                consecutiveFail = failStreak,
                cooldownUntil = if (failStreak >= 5) {
                    System.currentTimeMillis() + 2 * 60_000
                } else 0,
                lastError = if (success) "" else error.take(300),
                lastOkAt = if (success) System.currentTimeMillis() else r.lastOkAt,
            )
        }
    }

    /** 记录脚本实际访问的域名（去重、最近 12 个，详情页展示）。 */
    fun recordHost(id: String, host: String) {
        val current = get(id) ?: return
        if (current.recentHosts.firstOrNull() == host) return
        update(id) { r ->
            r.copy(recentHosts = (listOf(host) + r.recentHosts.filter { it != host }).take(12))
        }
    }
}
