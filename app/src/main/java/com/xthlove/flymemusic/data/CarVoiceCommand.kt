package com.xthlove.flymemusic.data

/**
* 车载语音指令解析（纯函数，可单测）。
*
* 输入是系统语音识别（或降级文本输入）的整句，先归一化
* （去标点/空格/语气词），再按「控制指令优先于点歌」匹配：
* 「播放下一首」是切歌不是点歌；「播放江南」是点歌；
* 「我想听周杰伦的晴天」抽出「周杰伦 晴天」做搜索词。
* 听不懂返回 [Unknown]，UI 如实提示并保留原文，不乱猜乱播。
*/
sealed interface CarVoiceCommand {
data object Next: CarVoiceCommand
data object Previous: CarVoiceCommand
data object Pause: CarVoiceCommand
data object Resume: CarVoiceCommand
data object Favorite: CarVoiceCommand
data object Unfavorite: CarVoiceCommand
data object VolumeUp: CarVoiceCommand
data object VolumeDown: CarVoiceCommand

/** 点歌：[query] 为搜索词（歌名/歌手/歌手+歌名）。 */
data class PlaySong(val query: String): CarVoiceCommand

data class Unknown(val raw: String): CarVoiceCommand
}

object CarVoiceParser {

fun parse(raw: String): CarVoiceCommand {
val text = normalize(raw)
if (text.isBlank()) return CarVoiceCommand.Unknown(raw)

// ---- 控制指令（整句或句首命中，避免点歌名误触发）----
if (text in NEXT_WORDS || text.startsWith("播放下一") ||
text.startsWith("切到下一") || text == "next" ||
text == "nextsong" || text == "playnextsong"
) {
return CarVoiceCommand.Next
}
if (text in PREV_WORDS || text.startsWith("播放上一") ||
text.startsWith("切到上一") || text == "previous" ||
text == "lastsong" || text == "playprevioussong"
) {
return CarVoiceCommand.Previous
}
if (text in PAUSE_WORDS || text == "pause" || text == "stop") {
return CarVoiceCommand.Pause
}
if (text in RESUME_WORDS || text == "resume" || text == "play") {
return CarVoiceCommand.Resume
}
if (text in UNFAV_WORDS) return CarVoiceCommand.Unfavorite
if (text in FAV_WORDS) return CarVoiceCommand.Favorite
if (text in VOL_UP_WORDS || text == "volumeup" || text == "louder") {
return CarVoiceCommand.VolumeUp
}
if (text in VOL_DOWN_WORDS || text == "volumedown" ||
text == "quieter"
) {
return CarVoiceCommand.VolumeDown
}

// ---- 点歌 ----
extractSongQuery(text)?.let { query ->
if (query.isNotBlank()) return CarVoiceCommand.PlaySong(query)
}
return CarVoiceCommand.Unknown(raw)
}

private val NEXT_WORDS = setOf(
"下一首", "下一曲", "切歌", "换一首", "换歌", "跳过", "跳过这首",
"下一首歌", "放下一首",
)
private val PREV_WORDS = setOf(
"上一首", "上一曲", "上一首歌", "放上一首", "回到上一首",
)
private val PAUSE_WORDS = setOf(
"暂停", "暂停播放", "停一下", "先停一下", "停止播放", "停",
)
private val RESUME_WORDS = setOf(
"播放", "继续播放", "继续", "开始播放", "接着放", "恢复播放",
)
private val FAV_WORDS = setOf(
"收藏", "收藏这首", "收藏这首歌", "喜欢这首", "喜欢这首歌",
"加入收藏", "加收藏",
)
private val UNFAV_WORDS = setOf(
"取消收藏", "取消收藏这首", "不喜欢这首", "移出收藏",
)
private val VOL_UP_WORDS = setOf(
"大声点", "大声一点", "音量大一点", "调大音量", "声音大一点",
)
private val VOL_DOWN_WORDS = setOf(
"小声点", "小声一点", "音量小一点", "调小音量", "声音小一点",
)

/** 点歌句式前缀（长前缀先匹配，避免「播放」先吃掉「播放一下」）。 */
private val SONG_PREFIXES = listOf(
"我想听一下", "我想听", "我要听", "想听一下", "想听",
"播放一下", "放一下", "来一首", "放一首", "播一首",
"点一首", "点歌", "播放", "放", "播", "听",
"playsong", "play",
)

private fun extractSongQuery(text: String): String? {
for (prefix in SONG_PREFIXES) {
if (text.startsWith(prefix) && text.length > prefix.length) {
var query = text.removePrefix(prefix)
// 「周杰伦的晴天」→「周杰伦 晴天」；「晴天这首歌」→「晴天」
query = query.removeSuffix("这首歌").removeSuffix("这首")
.removeSuffix("的歌")
query = query.replace("的", " ").trim()
// 尾巴语气词
query = query.removeSuffix("吧").removeSuffix("啊")
.removeSuffix("呀").trim()
if (query.isNotBlank() && query!in RESUME_WORDS) {
return query
}
}
}
return null
}

/**
* 归一化：小写、去中英文标点与空格、去句首语气词。
* 书名号里的歌名保留文字（《江南》→江南）。
*/
fun normalize(raw: String): String {
var text = raw.trim().lowercase()
text = text.replace(Regex("[\\s，。！？、；：,.!?;:'\"“”‘’《》〈〉()（）\\[\\]…—·~～]"), "")
for (filler in listOf("请帮我", "帮我", "麻烦", "请", "能不能", "可以")) {
if (text.startsWith(filler)) {
text = text.removePrefix(filler)
break
}
}
return text
}
}
