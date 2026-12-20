package com.xthlove.flymemusic.data

/**
 * 音源通道健康度自适应排序（用户策略：哪个好用哪个先调用，不行再换）。
 *
 * 基础优先级：本地 Go 服务 / 自有服务器 > qijieya Meting（有无损 FLAC）
 * > GD > 官方链路。每次调用记录成功率（EWMA）与延迟（EWMA），
 * 排序分 = 失败惩罚 + 延迟惩罚 + 基础优先级小权重，成功率主导、
 * 基础顺序只作冷启动与平局参考。被拦（403/429/Cloudflare）进 60s
 * 冷却直接跳过；全部冷却时按原序全试（不饿死）。
 */
enum class Channel(val label: String, val baseRank: Int) {
    LOCAL_GO("本地Go", 0),
    REMOTE_GO("自有服务器", 0),
    METING("Meting", 1),
    // 自有后端（Altare 新加坡，2026-12-20 接入）：只做搜索/歌词/封面备用，
    // 海外出口 types=url 直链为空（地区限制实测），不进播放直链链。
    ALTARE("自有后端", 2),
    GD("GD", 2),
    OFFICIAL("官方", 3),
    CROSS("跨源匹配", 4),
}

object ChannelHealth {
    private class Stat {
        var successEwma = 0.7
        var latencyEwmaMs = 800.0
        var cooldownUntil = 0L
        var samples = 0
    }

    private val stats = Channel.values().toList().associateWith { Stat() }

    /** 最近一次实际命中的通道（播放页来源胶囊显示）。 */
    @Volatile var lastHitLabel: String = ""
        private set

    private fun score(c: Channel, offset: Int): Double {
        val s = stats.getValue(c)
        return (1.0 - s.successEwma) * 2000.0 +
            minOf(s.latencyEwmaMs, 5000.0) / 5.0 +
            (c.baseRank + offset) * 150.0
    }

    /**
     * 按健康度排序候选通道。offsets 用于场景微调（如搜索时官方自带
     * 封面，offset=-2 提前；直链/歌词用默认顺序）。
     */
    fun ordered(
        candidates: List<Channel>,
        offsets: Map<Channel, Int> = emptyMap(),
    ): List<Channel> {
        val now = System.currentTimeMillis()
        val available = candidates.filter { stats.getValue(it).cooldownUntil <= now }
        val pool = available.ifEmpty { candidates }
        return pool.sortedBy { score(it, offsets[it] ?: 0) }
    }

    fun record(c: Channel, success: Boolean, latencyMs: Long, blocked: Boolean = false) {
        val s = stats.getValue(c)
        synchronized(s) {
            val alpha = if (s.samples < 5) 0.4 else 0.2
            s.successEwma += alpha * ((if (success) 1.0 else 0.0) - s.successEwma)
            if (success) {
                s.latencyEwmaMs += alpha * (latencyMs.coerceIn(0, 30_000) - s.latencyEwmaMs)
            }
            s.samples++
            if (blocked) s.cooldownUntil = System.currentTimeMillis() + 60_000
        }
        if (success) lastHitLabel = c.label
    }

    /** 诊断用：各通道健康度一览。 */
    fun summary(): String = Channel.values().toList().joinToString("\n") { c ->
        val s = stats.getValue(c)
        val cool = (s.cooldownUntil - System.currentTimeMillis()).coerceAtLeast(0) / 1000
        "${c.label}: 成功率${(s.successEwma * 100).toInt()}% 延迟${s.latencyEwmaMs.toInt()}ms" +
            " 样本${s.samples}" + if (cool > 0) " 冷却${cool}s" else ""
    }
}
