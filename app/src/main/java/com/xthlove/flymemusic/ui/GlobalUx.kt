package com.xthlove.flymemusic.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.request.ImageRequest
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全局 UX 单一边界（第二轮优化）：
 * - 所有 toast / 错误文案先过 [humanizeUserMessage] 再上屏，原文只进诊断日志；
 * - 全局在线状态（[LocalOnline]）+ 离线横幅；
 * - 权限被拒后跳系统设置的统一入口；
 * - 图片按尺寸请求 / 选图降采样，防大图 OOM。
 *
 * 人话翻译的防误伤口径（重要）：
 * - 《》「」“” 引号内的内容（歌名/歌单名）原样保留，歌名含 403/500 不翻译；
 * - 状态码只在带 HTTP/code/错误码等上下文、或紧跟 Forbidden 等英文状态词、
 *   或整条消息就是状态码时才翻译，裸数字不触发；
 * - 已是中文人话的消息只做术语替换（GD/Meting/Supabase/AudD 等内部名
 *   不直达用户面），不改写原意。
 */

// ---------------- 人话翻译 ----------------

private val QUOTED_SEGMENT = Regex("《[^》]*》|「[^」]*」|“[^”]*”")

/** 内部术语 → 用户面说法。顺序敏感：长词在前。 */
private val TERM_REPLACEMENTS: List<Pair<Regex, String>> = listOf(
    Regex("(?i)GD\\s*Studio") to "聚合解析服务",
    Regex("(?i)GD\\s*接口") to "聚合解析通道",
    Regex("(?i)\\bGD\\b") to "解析通道",
    Regex("(?i)Meting\\s*接口") to "聚合解析通道",
    Regex("(?i)\\bMeting\\b") to "聚合解析通道",
    Regex("(?i)Supabase\\s*Realtime") to "一起听同步服务",
    Regex("(?i)\\bSupabase\\b") to "一起听同步服务",
    Regex("(?i)AudD\\s*api_token") to "识曲密钥",
    Regex("(?i)AudD\\s*token") to "识曲密钥",
    Regex("(?i)\\bAudD\\b") to "识曲服务",
    Regex("(?i)Open-Meteo") to "天气服务",
    Regex("(?i)go-music-api") to "本地解析服务",
    Regex("(?i)publishable\\s*key") to "公开密钥",
    Regex("(?i)X-API-Token") to "访问密钥",
    Regex("(?i)api_token") to "密钥",
    Regex("(?i)API\\s*Key") to "模型密钥",
    Regex("(?i)\\btoken\\b") to "密钥",
)

/** 技术异常特征 → 人话。命中即整条替换（保留中文前缀，见下）。 */
private val TECH_PATTERNS: List<Pair<Regex, String>> = listOf(
    Regex("(?i)unknownhost|unable to resolve|no address associated|network is unreachable|failed to connect|connection refused|connection reset|connection abort|software caused|unexpected end of stream|broken pipe|eofexception") to
        "连不上网络，检查一下连接再重试。",
    Regex("(?i)sockettimeout|timeout|timed out|deadline exceeded") to
        "等太久了，网络可能不稳定，再试一次。",
    Regex("(?i)ssl|certificate|handshake|trust anchor") to
        "安全连接没建立起来，换个网络再试。",
    Regex("(?i)securityexception|permission denied|permission_denied|not allowed to|requires .* permission") to
        "系统没给这个权限，去系统设置里允许后再试。",
    Regex("(?i)outofmemory|out of memory|bitmap too large|allocation failed") to
        "图片或文件太大了，换小一点的再试。",
    Regex("(?i)filenotfound|no such file|enoent") to
        "文件找不到了，可能已被移动或删除。",
    Regex("(?i)json|parse error|unexpected char|expected .* but was|malformed|syntaxerror") to
        "拿到的数据不对劲，稍后再试。",
    Regex("(?i)illegalstate|illegalargument|nullpointer|classcast|indexoutofbounds|numberformat|unsupportedoperation|concurrentmodification") to
        "操作没成功，稍后再试。",
    Regex("(?i)exoplayer|mediacodec|decoder|renderer error|source error|playback exception") to
        "这首歌暂时放不了，换一首或稍后再试。",
    Regex("(?i)http[s]?://|www\\.|\\.php|/api/|stack ?trace|exception|error code|errno") to
        "操作没成功，稍后再试。",
)

private fun statusCodeMessage(code: Int): String = when (code) {
    401, 403 -> "音源暂时拒绝了请求，稍后再试或换个音源。"
    404 -> "没找到这个内容，可能已被下架或删除。"
    408 -> "等太久了，网络可能不稳定，再试一次。"
    409 -> "状态对不上，刷新后再试。"
    429 -> "请求太频繁，稍等一下再重试。"
    in 500..599 -> "服务暂时不可用，稍后再试。"
    else -> "操作没成功，稍后再试。"
}

private val STATUS_WITH_CONTEXT = Regex(
    "(?i)(?:http|status|code|错误码|状态码|返回码)\\D{0,4}(401|403|404|408|409|429|500|502|503|504)\\b",
)
private val STATUS_WITH_WORD = Regex(
    "(?i)\\b(401|403|404|408|409|429|500|502|503|504)\\s+" +
        "(unauthorized|forbidden|not found|request timeout|conflict|too many|internal|bad gateway|service unavailable|gateway timeout)",
)

/**
 * 把任意原始消息翻成可上屏的人话。
 * [fallback]：原文为空时的兜底（错误卡传网络兜底，toast 传通用兜底）。
 */
fun humanizeUserMessage(raw: String?, fallback: String = "操作没成功，稍后再试。"): String {
    val msg = raw?.trim().orEmpty()
    if (msg.isBlank()) return fallback

    // 保护引号内内容（歌名/歌单名），翻译完再还原
    val quoted = mutableListOf<String>()
    val masked = QUOTED_SEGMENT.replace(msg) { m ->
        quoted += m.value
        "\uE000${quoted.lastIndex}\uE001"
    }
    fun restore(text: String): String {
        var out = text
        quoted.forEachIndexed { i, seg -> out = out.replace("\uE000$i\uE001", seg) }
        return out
    }
    fun scrubTerms(text: String): String =
        TERM_REPLACEMENTS.fold(text) { acc, (re, rep) -> re.replace(acc, rep) }

    // 整条就是状态码
    msg.toIntOrNull()?.takeIf { it in 400..599 }?.let { return statusCodeMessage(it) }

    // 带上下文的状态码
    val code = STATUS_WITH_CONTEXT.find(masked)?.groupValues?.get(1)?.toIntOrNull()
        ?: STATUS_WITH_WORD.find(masked)?.groupValues?.get(1)?.toIntOrNull()
    if (code != null) {
        // 有中文前缀（如「播放失败：HTTP 403」）保留前缀语境
        val prefix = masked.substringBefore('：').substringBefore(':').trim()
        val human = statusCodeMessage(code)
        return restore(
            if (prefix.length in 2..18 && prefix.any { it.code > 0x2E7F } &&
                !masked.startsWith(prefix + "。")
            ) {
                scrubTerms(prefix) + "。" + human
            } else human,
        )
    }

    // 技术异常特征
    for ((pattern, human) in TECH_PATTERNS) {
        if (pattern.containsMatchIn(masked)) {
            val prefix = masked.substringBefore('：').substringBefore(':').trim()
            return restore(
                if (prefix.length in 2..18 && prefix.any { it.code > 0x2E7F } &&
                    prefix != masked
                ) {
                    scrubTerms(prefix) + "。" + human
                } else human,
            )
        }
    }

    // 长英文/无中文的原始报错：不直达用户面
    val hasChinese = masked.any { it.code > 0x2E7F }
    if (!hasChinese && masked.length > 24) return fallback

    val scrubbed = scrubTerms(masked)
    val capped = if (scrubbed.length > 120) scrubbed.take(120) + "…" else scrubbed
    return restore(capped)
}

/**
 * 诊断日志：翻译前的原文只落这里（私有目录，上限约 256KB 滚动截断），
 * 不上屏、不进备份。调用方在 IO 线程执行。
 */
object DiagnosticLog {
    private const val MAX_BYTES = 256 * 1024

    @Synchronized
    fun append(context: Context, original: String, shown: String) {
        if (original == shown) return
        runCatching {
            val file = File(context.filesDir, "diagnostic.log")
            if (file.exists() && file.length() > MAX_BYTES) {
                val tail = com.xthlove.flymemusic.data.BoundedIo
                    .readFileTextCapped(file, MAX_BYTES * 4)
                    ?.takeLast(MAX_BYTES / 2) ?: ""
                file.writeText(tail)
            }
            val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
            file.appendText("[$time] 原文: $original\n       上屏: $shown\n")
        }
    }
}

// ---------------- 在线状态 / 离线横幅 ----------------

/** 当前是否有可用网络（有 INTERNET 能力的活动网络；不要求 VALIDATED，避免连上 WiFi 后误报离线）。 */
fun isOnlineNow(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
        as? ConnectivityManager ?: return true
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}

/** 全局在线状态，由 AppRoot 注入；页面据此决定离线呈现，避免一墙错误卡。 */
val LocalOnline = compositionLocalOf { true }

@Composable
fun rememberOnlineState(): Boolean {
    val context = LocalContext.current
    var online by remember { mutableStateOf(isOnlineNow(context)) }
    DisposableEffect(context) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager
        if (cm == null) {
            onDispose { }
        } else {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { online = true }
                override fun onLost(network: Network) {
                    online = isOnlineNow(context)
                }
                override fun onCapabilitiesChanged(
                    network: Network,
                    caps: NetworkCapabilities,
                ) {
                    online = caps.hasCapability(
                        NetworkCapabilities.NET_CAPABILITY_INTERNET,
                    )
                }
            }
            runCatching { cm.registerDefaultNetworkCallback(callback) }
            online = isOnlineNow(context)
            onDispose { runCatching { cm.unregisterNetworkCallback(callback) } }
        }
    }
    return online
}

/**
 * 全局离线横幅：断网时置于内容区顶部（天气横条仍在发现页首位，
 * 横幅在它之上属全局层），直达离线下载 / 本地音乐，不挡内容滚动。
 */
@Composable
fun OfflineBanner(onDownloads: () -> Unit, onLocal: () -> Unit) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(FlymeTokens.radiusInner))
            .background(c.glassBrush())
            .border(
                FlymeTokens.borderGlass, c.highlightBorderBrush(),
                RoundedCornerShape(FlymeTokens.radiusInner),
            )
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
            .a11yLiveRegion("当前离线，在线内容暂时不可用，可以听已下载和本地歌曲"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.CloudOff, null, tint = c.warn, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "当前离线", style = FlymeType.body,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                "在线推荐暂停，已下载和本地歌曲照常听",
                style = FlymeType.caption, color = c.ink2,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        OfflineBannerAction("离线歌曲", onDownloads)
        Spacer(Modifier.width(6.dp))
        OfflineBannerAction("本地音乐", onLocal)
    }
}

@Composable
private fun OfflineBannerAction(label: String, onClick: () -> Unit) {
    val c = LocalFlyme.current
    Box(
        Modifier.heightIn(min = 48.dp)
            .flymeClickable(label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                .background(c.insetBrush())
                .padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            Text(
                label, style = FlymeType.caption,
                fontWeight = FontWeight.SemiBold, color = c.ink,
                maxLines = 1,
            )
        }
    }
}

// ---------------- 权限被拒 → 系统设置 ----------------

/** 打开本应用的系统设置页（权限被拒后唯一能改的地方）。 */
fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** 权限被拒时的统一按钮：48dp 触摸目标，文案说清去哪。 */
@Composable
fun PermissionSettingsButton(
    label: String = "去系统设置允许",
    modifier: Modifier = Modifier,
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    Box(
        modifier.heightIn(min = 48.dp)
            .flymeClickable(label) { openAppSettings(context) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                .background(c.insetBrush())
                .border(
                    FlymeTokens.borderHairline, c.highlightBorderBrush(),
                    RoundedCornerShape(FlymeTokens.radiusChip),
                )
                .padding(horizontal = 16.dp, vertical = 9.dp),
        ) {
            Text(
                label, style = FlymeType.label,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
        }
    }
}

// ---------------- 图片内存 ----------------

/**
 * 按显示尺寸分桶的图片请求：列表小图不解码原图。
 * [px] 为目标边长像素（按 dp×密度估算后取桶：160/360/720/1080）。
 */
@Composable
fun rememberSizedImageRequest(url: String, px: Int): ImageRequest? {
    val context = LocalContext.current
    val bucket = when {
        px <= 160 -> 160
        px <= 360 -> 360
        px <= 720 -> 720
        else -> 1080
    }
    return remember(url, bucket) {
        if (url.isBlank()) null else ImageRequest.Builder(context)
            .data(url)
            .size(bucket)
            .memoryCacheKey("$url@$bucket")
            .diskCacheKey(url)
            .crossfade(150)
            .build()
    }
}

/**
 * 选图降采样解码：走 [com.xthlove.flymemusic.data.PhotoImport]
 * （选完单次复制到私有目录再解码，HEIC/HEIF 有 ImageDecoder
 * 兜底，EXIF 转正）。IO 线程调用；失败返回 null，
 * 需要人话原因的调用方直接用 PhotoImport.decodeFromUri。
 */
fun decodeSampledBitmap(context: Context, uri: Uri, maxDim: Int = 1024): Bitmap? =
    runCatching {
        com.xthlove.flymemusic.data.PhotoImport.decodeFromUri(
            context, uri, maxDim,
        )
    }.getOrNull()
