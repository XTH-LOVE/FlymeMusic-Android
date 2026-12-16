package com.xthlove.flymemusic.ai

import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.ui.AppViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject

/** 一句话点歌结果：真实队列 + 来源说明（模型/本地兜底必须明说）。 */
data class SceneRadioResult(
    val tracks: List<Track>,
    val queries: List<String>,
    val usedModel: Boolean,
    val note: String,
)

/**
 * 一句话点歌全场景：「下雨天开车听的歌」→ 队列开播。
 *
 * 路径：优先让模型把场景解析成 3-5 个真实搜索词（模型只出搜索词，
 * 不出歌名，编造的歌进不了队列）；歌曲一律来自 AiEngine.searchMulti
 * 多音源真实搜索，交错去重组队列后 playQueue 开播。
 * 模型不可用/解析失败时走本地场景词映射（关键词 → 搜索词组合），
 * 并在 note 里明说走了本地兜底；映射没命中就用场景原文清洗后搜索。
 */
object AiSceneRadio {

    /** 快捷场景（首页/AI 页 chips），点选即生成开播。 */
    val PRESETS = listOf(
        "下雨天开车听的歌", "深夜一个人emo", "晨跑燃脂", "睡前助眠",
        "专注学习不分心", "夏日海边兜风", "失恋后慢慢治愈", "周五下班放松",
    )

    suspend fun buildAndPlay(
        vm: AppViewModel,
        scene: String,
        count: Int = 20,
    ): SceneRadioResult {
        val trimmed = scene.trim()
        if (trimmed.isBlank()) {
            return SceneRadioResult(emptyList(), emptyList(), false, "先说一句想听的场景")
        }
        val (queries, usedModel, modelError) = resolveQueries(vm, trimmed)
        val tracks = searchQueue(vm, queries, count)
        if (tracks.isEmpty()) {
            return SceneRadioResult(
                emptyList(), queries, usedModel,
                "按「$trimmed」没搜到合适的歌，换个说法再试",
            )
        }
        vm.player.playQueue(tracks, 0)
        val note = if (usedModel) {
            "AI 已按「$trimmed」组好 ${tracks.size} 首，开始播放"
        } else {
            "模型不可用（$modelError），已用本地场景词匹配组了 ${tracks.size} 首，开始播放"
        }
        return SceneRadioResult(tracks, queries, usedModel, note)
    }

    /** 场景 → 搜索词：模型 JSON 解析优先，失败本地映射兜底。 */
    private suspend fun resolveQueries(
        vm: AppViewModel, scene: String,
    ): Triple<List<String>, Boolean, String> {
        val result = vm.ai.oneShotText(
            system = "你是音乐场景解析器。把用户的一句话场景解析成 3 到 5 个" +
                "适合在音乐平台搜索的中文搜索词（风格/氛围/场景/语种组合，" +
                "如「雨天 治愈 华语」「开车 公路 摇滚」）。只输出 JSON：" +
                "{\"queries\":[\"...\",\"...\"]}，不要输出歌名、歌手名或任何解释。",
            user = "场景：$scene",
            maxTokens = 300,
            timeoutMs = 20_000,
        )
        val parsed = result.text?.let { parseQueries(it) }.orEmpty()
        return if (parsed.isNotEmpty()) {
            Triple(parsed, true, "")
        } else {
            Triple(
                localQueries(scene), false,
                result.error.ifBlank { "模型没给出可用搜索词" },
            )
        }
    }

    /** 从模型回复里抠 JSON queries（容忍代码块/前后缀文字）。 */
    internal fun parseQueries(text: String): List<String> {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyList()
        return try {
            val arr = JSONObject(text.substring(start, end + 1))
                .optJSONArray("queries") ?: return emptyList()
            (0 until arr.length())
                .map { arr.optString(it).trim() }
                .filter { it.isNotBlank() && it.length <= 30 }
                .distinct()
                .take(5)
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 本地场景词映射：命中关键词组合出搜索词；多个场景词可叠加
     * （下雨+开车 → 雨天治愈 + 公路驾驶）。没命中用清洗后的原文。
     */
    internal fun localQueries(scene: String): List<String> {
        val hits = SCENE_MAP.filter { (keys, _) -> keys.any { scene.contains(it) } }
            .flatMap { it.second }
            .distinct()
        if (hits.isNotEmpty()) return hits.take(5)
        val cleaned = scene
            .replace(Regex("(听的歌|听的音乐|的歌|的音乐|音乐|歌曲|歌单|来一首|放一首|我想听|想听)"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return listOf(cleaned.ifBlank { scene }, "${cleaned.ifBlank { scene }} 治愈")
            .distinct()
    }

    /** 多搜索词真实搜索 → 交错合并去重 → 过滤不喜欢 → 队列。 */
    private suspend fun searchQueue(
        vm: AppViewModel, queries: List<String>, count: Int,
    ): List<Track> {
        val perQuery = (count / queries.size.coerceAtLeast(1)) + 6
        val pools = coroutineScope {
            queries.map { q ->
                async {
                    runCatching { vm.ai.searchMulti(q, perQuery) }
                        .getOrDefault(emptyList())
                }
            }.awaitAll()
        }
        val disliked = vm.ai.aiStore.dislikedKeys()
        val seen = mutableSetOf<String>()
        val out = mutableListOf<Track>()
        val maxLen = pools.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (pool in pools) {
                val t = pool.getOrNull(i) ?: continue
                if (t.key in disliked) continue
                val key = t.name.lowercase().trim() + "|" +
                    (t.artists.firstOrNull()?.lowercase()?.trim() ?: "")
                if (seen.add(key)) out.add(t)
                if (out.size >= count) return out
            }
        }
        return out
    }

    /** 场景关键词 → 真实搜索词组合（本地兜底用，词都来自常见歌单/风格词）。 */
    private val SCENE_MAP: List<Pair<List<String>, List<String>>> = listOf(
        listOf("下雨", "雨天", "雨夜") to listOf("雨天 治愈 华语", "下雨天 情歌", "雨夜 安静 钢琴"),
        listOf("开车", "驾驶", "公路", "自驾", "兜风") to listOf("开车 公路 摇滚", "驾驶 律动 华语", "公路旅行 民谣"),
        listOf("深夜", "凌晨", "夜里", "夜晚") to listOf("深夜 治愈 华语", "夜晚 安静 情歌", "深夜 emo"),
        listOf("emo", "伤感", "难过", "失恋", "分手", "想哭") to listOf("伤感 情歌 华语", "失恋 治愈", "emo 慢歌"),
        listOf("睡前", "助眠", "失眠", "睡觉", "晚安") to listOf("睡前 安静 钢琴", "助眠 纯音乐", "晚安 治愈 轻音乐"),
        listOf("学习", "专注", "工作", "写代码", "读书", "复习") to listOf("专注 学习 纯音乐", "工作 背景音乐 轻音乐", "学习 钢琴 安静"),
        listOf("运动", "跑步", "晨跑", "健身", "燃脂", "锻炼") to listOf("跑步 节奏 燃", "运动 电子 律动", "健身 动感 华语"),
        listOf("清晨", "早上", "起床", "晨间") to listOf("清晨 元气 华语", "早安 轻快", "晨间 通勤 流行"),
        listOf("通勤", "地铁", "上班路上") to listOf("通勤 流行 华语", "上班路上 轻快", "地铁 治愈"),
        listOf("下班", "放松", "周末", "休息", "慵懒") to listOf("放松 慵懒 华语", "周末 咖啡 轻音乐", "下班 治愈 慢歌"),
        listOf("咖啡", "咖啡馆", "下午茶") to listOf("咖啡馆 爵士 轻音乐", "午后 慵懒 华语", "咖啡 Bossa Nova"),
        listOf("夏天", "夏日", "海边", "海滩", "海岛") to listOf("夏日 清凉 华语", "海边 度假 流行", "夏天 元气 少女"),
        listOf("冬天", "冬日", "雪", "圣诞") to listOf("冬日 温暖 华语", "冬天 情歌", "雪天 安静 钢琴"),
        listOf("治愈", "疗愈", "温暖", "安慰") to listOf("治愈 华语 慢歌", "温暖 民谣", "治愈 轻音乐"),
        listOf("开心", "快乐", "高兴", "派对", "聚会", "嗨") to listOf("快乐 元气 华语", "派对 动感 流行", "开心 律动"),
        listOf("旅行", "旅游", "远方", "出发") to listOf("旅行 公路 民谣", "远方 华语 流行", "出发 元气"),
        listOf("怀旧", "老歌", "经典", "8090", "90后", "童年") to listOf("经典老歌 华语", "怀旧 90年代 情歌", "老歌 金曲"),
        listOf("国风", "古风", "中国风") to listOf("国风 华语", "古风 唯美", "中国风 流行"),
        listOf("摇滚", "乐队") to listOf("华语摇滚 乐队", "摇滚 热血", "独立乐队 华语"),
        listOf("民谣") to listOf("华语民谣", "民谣 治愈 吉他", "独立民谣"),
        listOf("说唱", "rap", "嘻哈") to listOf("华语说唱", "嘻哈 律动", "中文 Rap"),
        listOf("电子", "电音", "edm") to listOf("电子 律动", "电音 动感", "EDM 燃"),
        listOf("爵士", "jazz") to listOf("爵士 轻音乐", "Jazz 咖啡馆", "爵士 钢琴"),
        listOf("纯音乐", "钢琴", "轻音乐", "器乐") to listOf("钢琴 纯音乐 治愈", "轻音乐 安静", "纯音乐 放松"),
        listOf("情歌", "恋爱", "甜", "表白") to listOf("甜蜜 情歌 华语", "恋爱 小甜歌", "华语情歌 经典"),
        listOf("日语", "日系", "动漫", "二次元") to listOf("日系 治愈", "动漫 歌曲", "日语 流行"),
        listOf("韩语", "韩系", "kpop") to listOf("韩语 流行", "Kpop 动感", "韩系 治愈"),
        listOf("英文", "欧美", "英语") to listOf("欧美流行 英文歌", "英文 情歌", "欧美 律动"),
    )
}
