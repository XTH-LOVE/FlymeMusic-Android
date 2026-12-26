package com.xthlove.flymemusic.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xthlove.flymemusic.ai.YearPersonaData
import com.xthlove.flymemusic.data.FootprintShare
import com.xthlove.flymemusic.data.TogetherDeepLink
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 统一分享面板 + 深链回放（歌曲 / 歌单 / 足迹 / 主题包 / 一起听）。
 *
 * 五类分享收敛到同一入口形态：[UnifiedShareSheet]（模板选择 +
 * 分享图预览 + 分享链接/文案、复制链接、分享图片、保存图片，
 * 主题包另有分享文件）与同一内容模型 [UnifiedShareContent]；
 * 各业务只负责把真实数据填进模型（见下方 songShareContent 等
 * builder），文案与链接口径仍由各自的编码器保证：
 * - 歌曲 SongShare、歌单 SongShare、一起听 TogetherDeepLink、
 *   足迹 FootprintShare、主题包 [ThemeShareLink]。
 * 分享图复用现有 [ShareTemplate] 四模板：通用卡
 * [renderUnifiedShareCard]，足迹大数字卡 [renderFootprintCard]，
 * 歌词海报仍是播放页的 LyricPosterSheet（选句专用，不并入）。
 * 足迹面板保留逐项隐私开关与口令生成（FootprintShareSheet），
 * 但分享动作与文案走同一模型/同一 helper，不再各写一套。
 *
 * 深链对照表（flymemusic:// 与官网 share 页口径对齐，
 * Manifest intent-filter + site/_worker.js 落地页同步）：
 * | 内容   | App 深链                              | 官网链接                              | 收到后 |
 * | 歌曲   | flymemusic://song?src=&id=&name=…     | SITE/song?…（同参数）                 | 直接播放 |
 * | 歌单   | flymemusic://playlist?d=<gzip>        | SITE/playlist?d=<gzip>                | 预览确认后导入 |
 * | 一起听 | flymemusic://together/<6位口令>       | SITE/together/<口令>                  | 直达房间加入 |
 * | 足迹   | flymemusic://footprint?d=<摘要>       | SITE/share.html#d=<摘要>              | App 内看足迹卡 |
 * | 足迹口令 | flymemusic://footprint?c=<口令>     | SITE/share/<口令>                     | 按口令取摘要看卡 |
 * | 主题包 | flymemusic://theme?d=<gzip manifest>  | SITE/theme?d=<gzip manifest>          | 预览确认后安装 |
 * 官网链接给没装 App 的人（落地页拉起 App/提示下载，足迹
 * 直接网页看卡）；App 深链给已装的人直达内容。接收解析统一
 * 走 [ShareDeepLink.parse]，AppRoot 按路由分发。
 */

enum class ShareKind(val label: String, val eyebrow: String) {
    SONG("分享歌曲", "FLYME MUSIC · 分享歌曲"),
    PLAYLIST("分享歌单", "FLYME MUSIC · 分享歌单"),
    FOOTPRINT("分享听歌足迹", "FLYME MUSIC · 听歌足迹"),
    THEME("分享主题包", "FLYME MUSIC · 主题包"),
    TOGETHER("分享一起听房间", "FLYME MUSIC · 一起听"),
}

/**
 * 统一分享内容模型。[link] 为可复制的官网链接（无链接时
 * null，复制按钮回落复制文案）；[note] 为面板内如实说明
 * （本地歌排除、链接不含素材等）；[fileLabel]/[onShareFile]
 * 为文件分享（主题包 zip，完整包走文件、链接只带 manifest）；
 * [cardRenderer] 自定义分享图（足迹大数字卡），空走通用卡。
 */
data class UnifiedShareContent(
    val kind: ShareKind,
    val title: String,
    val subtitle: String,
    val text: String,
    val link: String?,
    val cardLines: List<String> = emptyList(),
    val cardFooter: String = "flyme-music-android.pages.dev",
    val note: String? = null,
    val fileLabel: String? = null,
    val onShareFile: (suspend (Context) -> Boolean)? = null,
    val cardRenderer: ((ShareTemplate) -> Bitmap)? = null,
) {
    fun renderCard(template: ShareTemplate): Bitmap =
        cardRenderer?.invoke(template) ?: renderUnifiedShareCard(
            eyebrow = kind.eyebrow,
            title = title,
            subtitle = subtitle,
            lines = cardLines,
            footer = cardFooter,
            template = template,
        )
}

/** 系统分享文案（统一入口，任意应用可收）；成功拉起返回 true。 */
fun shareUnifiedText(context: Context, content: UnifiedShareContent): Boolean {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, content.title)
        putExtra(Intent.EXTRA_TEXT, content.text)
    }
    return runCatching {
        context.startActivity(Intent.createChooser(send, content.kind.label))
        true
    }.getOrDefault(false)
}

private fun copyUnified(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
        as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

/**
 * 统一分享面板：模板 chips + 分享图预览 + 统一动作区。
 * [extra] 为业务附加区（歌单计数说明已进 note，一般不用；
 * 需要逐项开关的足迹面板不走这里，见文件头说明）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnifiedShareSheet(
    content: UnifiedShareContent,
    onToast: (String) -> Unit = {},
    onDismiss: () -> Unit,
    extra: @Composable () -> Unit = {},
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var templateIdx by remember { mutableIntStateOf(0) }
    val template = ShareTemplate.entries[templateIdx]
    var busy by remember { mutableStateOf(false) }
    val preview by produceState<Bitmap?>(null, content, template) {
        value = withContext(Dispatchers.Default) {
            runCatching { content.renderCard(template) }.getOrNull()
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(
            Modifier.padding(horizontal = 24.dp).padding(bottom = 36.dp)
                .heightIn(max = 760.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                content.kind.label, style = FlymeType.sheetTitle,
                fontWeight = FontWeight.Bold, color = c.ink,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                content.title, style = FlymeType.body,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
            if (content.subtitle.isNotBlank()) {
                Text(
                    content.subtitle, style = FlymeType.caption,
                    color = c.ink2,
                )
            }
            content.note?.let { note ->
                Spacer(Modifier.height(8.dp))
                Text(note, style = FlymeType.micro, color = c.ink3)
            }
            Spacer(Modifier.height(14.dp))
            SceneChips(
                ShareTemplate.entries.map { it.label }, templateIdx,
            ) { templateIdx = it }
            Spacer(Modifier.height(6.dp))
            Text(
                template.hint + "。模板用于分享图片；链接内容不随模板变化。",
                style = FlymeType.micro, color = c.ink3,
            )
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier.fillMaxWidth().heightIn(max = 420.dp),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = preview
                if (bmp != null) {
                    // 小样 Konva 式：海报预览可拖拽跟手、松手
                    // 弹簧回位，点按粒子绽放；不改变分享图本身
                    DragSpringBackBox(
                        intensity = rememberFlymeMotionIntensity(),
                        particleColor = c.accentColor(LocalGlobalTint.current),
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "${content.kind.label}预览：${content.title}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.heightIn(max = 420.dp)
                                .clip(RoundedCornerShape(FlymeTokens.radiusInner)),
                        )
                    }
                } else {
                    Text(
                        "分享图生成中…", style = FlymeType.caption,
                        color = c.ink3,
                    )
                }
            }
            extra()
            Spacer(Modifier.height(18.dp))
            UnifiedActionPill(
                label = if (content.link != null) "分享链接" else "分享文案",
                primary = true, enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (shareUnifiedText(context, content)) onDismiss()
                else onToast("分享面板没打开，请重试")
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                UnifiedActionPill(
                    label = if (content.link != null) "复制链接" else "复制文案",
                    primary = false, enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    copyUnified(
                        context, content.kind.label,
                        content.link ?: content.text,
                    )
                    onToast(
                        if (content.link != null) "链接已复制" else "文案已复制"
                    )
                }
                UnifiedActionPill(
                    label = "分享图片", primary = false, enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    busy = true
                    scope.launch {
                        val bmp = withContext(Dispatchers.Default) {
                            runCatching { content.renderCard(template) }
                                .getOrNull()
                        }
                        val ok = bmp != null && shareBitmap(
                            context, bmp,
                            "flyme-share-${System.currentTimeMillis()}.png",
                            content.kind.label,
                        )
                        busy = false
                        if (!ok) onToast("分享失败，请重试")
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                UnifiedActionPill(
                    label = "保存图片", primary = false, enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    busy = true
                    scope.launch {
                        val bmp = withContext(Dispatchers.Default) {
                            runCatching { content.renderCard(template) }
                                .getOrNull()
                        }
                        val ok = bmp != null && saveBitmapToGallery(
                            context, bmp,
                            "flyme-share-${System.currentTimeMillis()}.png",
                        )
                        busy = false
                        onToast(
                            if (ok) "分享图已保存到相册（Pictures/FlymeMusic）"
                            else "保存失败，可改用分享图片",
                        )
                    }
                }
                val fileLabel = content.fileLabel
                val onShareFile = content.onShareFile
                if (fileLabel != null && onShareFile != null) {
                    UnifiedActionPill(
                        label = fileLabel, primary = false, enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        busy = true
                        scope.launch {
                            val ok = runCatching { onShareFile(context) }
                                .getOrDefault(false)
                            busy = false
                            if (!ok) onToast("分享失败，请重试")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedActionPill(
    label: String,
    primary: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        modifier.height(52.dp)
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(if (primary) c.inkBrush() else c.insetBrush())
            .flymeClickable(label, enabled = enabled) { onClick() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            label, style = FlymeType.body,
            fontWeight = FontWeight.SemiBold,
            color = if (primary) c.onInk else c.ink,
        )
    }
}

// ---------------- 五类内容 builder（真实数据填模型） ----------------

private fun formatDuration(ms: Long): String {
    if (ms <= 0) return ""
    val totalSec = ms / 1000
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}

fun songShareContent(track: Track): UnifiedShareContent {
    val local = track.source == "local"
    return UnifiedShareContent(
        kind = ShareKind.SONG,
        title = "《${track.name}》",
        subtitle = track.artistText,
        text = SongShare.songShareText(track),
        link = if (local) null else SongShare.songWebLink(track),
        cardLines = buildList {
            if (track.artistText.isNotBlank()) add(track.artistText)
            if (track.album.isNotBlank()) add("专辑 · ${track.album}")
            val dur = formatDuration(track.durationMs)
            add(
                listOf(track.sourceLabel, dur)
                    .filter { it.isNotBlank() }.joinToString(" · ")
            )
        },
        cardFooter = if (local) {
            "本地歌曲，无分享链接 · Flyme Music"
        } else {
            "点链接直接播放 · flyme-music-android.pages.dev"
        },
        note = if (local) {
            "本地歌曲朋友手机上没有这个文件，没法通过链接分享，" +
                "只能分享文案或图片。"
        } else {
            "朋友点开链接直接播放；没装 App 会先到官网落地页下载。"
        },
    )
}

fun playlistShareContent(
    name: String,
    tracks: List<Track>,
): UnifiedShareContent {
    val preview = SongShare.playlistSharePreview(name, tracks)
    val shown = preview.shareable.ifEmpty { tracks }
    return UnifiedShareContent(
        kind = ShareKind.PLAYLIST,
        title = "歌单「$name」",
        subtitle = "共 ${preview.total} 首",
        text = SongShare.playlistShareText(name, tracks),
        link = preview.link,
        cardLines = buildList {
            shown.take(7).forEach { add("· ${it.name} - ${it.artistText}") }
            if (shown.size > 7) add("…等 ${shown.size} 首")
        },
        cardFooter = if (preview.link != null) {
            "点链接导入歌单 · flyme-music-android.pages.dev"
        } else {
            "曲目清单 · Flyme Music"
        },
        note = when {
            preview.total == 0 -> "这个歌单还是空的，没有歌曲可以分享。"
            preview.shareable.isEmpty() &&
                preview.excludedLocal == preview.total ->
                "共 ${preview.total} 首，都是本地歌曲。朋友的手机上" +
                    "没有这些文件，没法通过链接分享；可以只把曲目" +
                    "清单或分享图发过去。"
            preview.shareable.isEmpty() ->
                "共 ${preview.total} 首，没有能通过链接分享的歌曲" +
                    "（${preview.excludedLocal} 首本地歌曲、" +
                    "${preview.excludedOther} 首缺音源信息）。"
            preview.tooLarge ->
                "共 ${preview.total} 首，可分享 ${preview.shareable.size} 首，" +
                    "但歌单太长、分享链接会超长被截断，只能分享曲目清单。" +
                    if (preview.excluded > 0) {
                        "另有 ${preview.excluded} 首不会包含。"
                    } else {
                        ""
                    }
            else -> buildString {
                append(
                    "共 ${preview.total} 首，${preview.shareable.size} 首" +
                        "会通过链接分享"
                )
                if (preview.excludedLocal > 0) {
                    append(
                        "；${preview.excludedLocal} 首本地歌曲会被排除" +
                            "（朋友的手机上没有这些文件）"
                    )
                }
                if (preview.excludedOther > 0) {
                    append("；${preview.excludedOther} 首缺音源信息会被排除")
                }
                append("。朋友点开链接先预览，确认后导入。")
                if (preview.importCount < preview.shareable.size) {
                    append(
                        "歌单里有重复歌曲，朋友导入后为 " +
                            "${preview.importCount} 首。"
                    )
                }
            }
        },
    )
}

fun togetherShareContent(
    roomName: String,
    code: String,
): UnifiedShareContent = UnifiedShareContent(
    kind = ShareKind.TOGETHER,
    title = if (roomName.isNotBlank()) "「$roomName」" else "一起听",
    subtitle = "房间口令 $code",
    text = TogetherDeepLink.shareText(roomName, code),
    link = TogetherDeepLink.webLink(code),
    cardLines = listOf(
        "房间口令 · $code",
        "同队列、同进度、实时聊天点歌",
        "点链接直接进房间，没装 App 打开链接下载",
    ),
    cardFooter = "flyme-music-android.pages.dev/together",
    note = "朋友点开链接直达房间；链接被吞时也能手输口令加入。",
)

fun footprintShareContent(
    data: YearPersonaData,
    options: FootprintShare.Options,
    link: String,
    code: String = "",
    payload: String = "",
): UnifiedShareContent = UnifiedShareContent(
    kind = ShareKind.FOOTPRINT,
    title = "${data.periodLabel}听歌足迹",
    subtitle = "音乐人格 · ${data.mainTag.name}",
    text = FootprintShare.shareText(data, options, link, code, payload),
    link = link.ifBlank { null },
    cardFooter = "时长为真实聆听记录 · 由 Flyme Music 本地生成",
    cardRenderer = { template ->
        renderFootprintCard(
            periodLabel = data.periodLabel,
            personaName = data.mainTag.name,
            evidence = data.mainTag.evidence,
            hoursText = data.hoursText,
            plays = data.plays,
            activeDays = data.activeDays,
            distinctSongs = data.distinctSongs,
            distinctArtists = data.distinctArtists,
            peakMonth = data.peakMonth,
            favoriteLines = if (options.showFavorites) {
                buildList {
                    data.topArtists.firstOrNull()?.let {
                        add("最爱歌手 · ${it.first}（${it.second} 次）")
                    }
                    data.topSongs.firstOrNull()?.let {
                        add("最常回放 · 《${it.first}》${it.second}（${it.third} 次）")
                    }
                }
            } else {
                emptyList()
            },
            template = template,
        )
    },
)

fun themeShareContent(
    manifest: ThemePackManifest,
    onShareFile: suspend (Context) -> Boolean,
): UnifiedShareContent {
    val link = ThemeShareLink.webLink(manifest)
    val hasAssets = ThemeShareLink.hasAssets(manifest)
    return UnifiedShareContent(
        kind = ShareKind.THEME,
        title = "主题包「${manifest.name}」",
        subtitle = buildList {
            manifest.author?.let { add(it) }
            add("v${manifest.version}")
            manifest.extends?.let { add("基于 $it") }
        }.joinToString(" · "),
        text = ThemeShareLink.shareText(manifest),
        link = link,
        cardLines = buildList {
            if (manifest.desc.isNotBlank()) add(manifest.desc)
            manifest.author?.let { add("作者 · $it") }
            add("版本 · v${manifest.version}")
            manifest.extends?.let { add("基于内置主题 · $it") }
        },
        cardFooter = if (link != null) {
            "点链接预览安装 · flyme-music-android.pages.dev"
        } else {
            "分享主题包文件导入 · Flyme Music"
        },
        note = when {
            link == null ->
                "这套主题包的配置太长，链接会超长被截断，" +
                    "请用「分享主题包文件」发完整 zip。"
            hasAssets ->
                "链接只带主题配置，不含包里的图片素材；" +
                    "要完整效果请用「分享主题包文件」发 zip。" +
                    "朋友点开链接先预览，确认后安装。"
            else -> "朋友点开链接先预览，确认后安装；也可以分享文件。"
        },
        fileLabel = "分享主题包文件",
        onShareFile = onShareFile,
    )
}

// ---------------- 主题包深链（manifest 内嵌链接） ----------------

/**
 * 主题包分享链接：manifest JSON → GZIP → Base64Url 内嵌
 * （与歌单分享同一套路），官网 SITE/theme?d= 落地页拉起
 * App 预览安装，App 深链 flymemusic://theme?d= 同参数。
 * 链接只带 manifest，不带 assets/preview 图片素材（含素材
 * 的包在面板与接收预览里如实标注，完整包走 zip 文件分享）；
 * 编码过长时不生成链接，回落文件分享。接收解析走与 zip
 * 导入同一套严格校验（parseThemePackManifest +
 * resolveThemePack 内含 ThemeGuard），伪造链接过不了校验。
 */
object ThemeShareLink {
    private const val MAX_PAYLOAD = 6000

    fun hasAssets(manifest: ThemePackManifest): Boolean =
        manifest.preview != null || manifest.emptyState?.image != null

    private fun payload(manifest: ThemePackManifest): String? {
        val json = manifest.raw.toString()
        val bytes = java.io.ByteArrayOutputStream().also { bos ->
            java.util.zip.GZIPOutputStream(bos).use {
                it.write(json.toByteArray(Charsets.UTF_8))
            }
        }.toByteArray()
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(bytes)
        return encoded.takeIf { it.length <= MAX_PAYLOAD }
    }

    fun webLink(manifest: ThemePackManifest): String? =
        payload(manifest)?.let { "${TogetherDeepLink.SITE}/theme?d=$it" }

    fun appLink(manifest: ThemePackManifest): String? =
        payload(manifest)?.let { "flymemusic://theme?d=$it" }

    fun shareText(manifest: ThemePackManifest): String {
        val link = webLink(manifest)
        return buildString {
            append("分享 Flyme Music 主题包「${manifest.name}」")
            manifest.author?.let { append("（$it）") }
            append(" v${manifest.version}")
            if (link != null) {
                append("\n点链接预览安装：$link")
                if (hasAssets(manifest)) {
                    append("\n（链接不含图片素材，完整包请让我发 zip 文件）")
                }
            } else {
                append("\n配置太长没法用链接分享，我把主题包文件发你，")
                append("在 Flyme Music 主题页导入即可。")
            }
        }
    }

    /** 解析出的主题包（manifest + 已校验的主题定义 + 素材标记）。 */
    data class Parsed(
        val manifest: ThemePackManifest,
        val resolved: ResolvedUserTheme,
        val hasAssets: Boolean,
    )

    /** 解析主题包深链；失败/校验不过返回 null。 */
    fun parseLink(uriText: String): Parsed? {
        val text = uriText.trim()
        val lower = text.lowercase()
        val isApp = lower.startsWith("flymemusic://theme")
        val isWeb = lower.startsWith("${TogetherDeepLink.SITE}/theme")
        if (!isApp && !isWeb) return null
        val payload = Regex("""[?&]d=([A-Za-z0-9_-]+)""").find(text)
            ?.groupValues?.get(1) ?: return null
        if (payload.length > MAX_PAYLOAD * 2) return null
        return try {
            val bytes = java.util.Base64.getUrlDecoder().decode(payload)
            // 深链可伪造：解压输出设上限（manifest 上限同 zip 导入）
            val json = java.util.zip.GZIPInputStream(
                java.io.ByteArrayInputStream(bytes),
            ).use {
                com.xthlove.flymemusic.data.BoundedIo.readTextCapped(
                    it, ThemePackLimits.MAX_MANIFEST_BYTES,
                )
            }
            val manifest = parseThemePackManifest(JSONObject(json))
            Parsed(
                manifest = manifest,
                resolved = resolveThemePack(manifest),
                hasAssets = hasAssets(manifest),
            )
        } catch (e: Exception) {
            null
        }
    }
}

// ---------------- 深链回放路由 ----------------

/** 收到分享深链后的去向（AppRoot 按此分发，口径见文件头对照表）。 */
sealed interface ShareRoute {
    data class Together(val joinInput: String) : ShareRoute
    data class Song(val track: Track) : ShareRoute
    data class Playlist(val shared: SongShare.SharedPlaylist) : ShareRoute
    data class Theme(val parsed: ThemeShareLink.Parsed) : ShareRoute
    data class Footprint(val summary: FootprintShare.Summary) : ShareRoute
    data class FootprintCode(val code: String) : ShareRoute
}

object ShareDeepLink {
    /**
     * 统一解析分享深链（flymemusic:// 与官网链接同口径）；
     * 不是分享链接返回 null（登录回调等由调用方先行处理）。
     */
    fun parse(link: String): ShareRoute? {
        TogetherDeepLink.parseJoinInput(link)?.let {
            return ShareRoute.Together(it)
        }
        SongShare.parseSongLink(link)?.let { return ShareRoute.Song(it) }
        SongShare.parsePlaylistLink(link)?.let {
            return ShareRoute.Playlist(it)
        }
        ThemeShareLink.parseLink(link)?.let { return ShareRoute.Theme(it) }
        FootprintShare.parseLink(link)?.let { parsed ->
            parsed.summary?.let { return ShareRoute.Footprint(it) }
            if (parsed.code.isNotBlank()) {
                return ShareRoute.FootprintCode(parsed.code)
            }
        }
        return null
    }
}

// ---------------- 接收方弹窗：主题包预览安装 / 足迹卡查看 ----------------

/**
 * 收到主题包链接后的预览安装：真渲染预览卡（与主题页同一
 * ThemePreviewCard），确认才安装；已安装同 id 时为更新。
 * 链接不含图片素材时如实标注，安装后空状态图等素材缺失
 * 走现有回落，不假装完整。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeShareImportDialog(
    vm: AppViewModel,
    parsed: ThemeShareLink.Parsed,
    onDismiss: () -> Unit,
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manifest = parsed.manifest
    var busy by remember { mutableStateOf(false) }
    val alreadyInstalled = remember(manifest.id) {
        UserThemeRegistry.resolved(manifest.id) != null
    }

    fun install(useNow: Boolean) {
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ThemePackIo.installManifest(context, vm.store, manifest)
                }
            }
            busy = false
            result.onSuccess { replaced ->
                if (useNow) {
                    if (validateThemeStyle(parsed.resolved.style) == null) {
                        vm.store.themeStyle = manifest.id
                        vm.toast("已安装并切换到「${manifest.name}」")
                    } else {
                        vm.toast("已安装，但这套主题没通过校验，保持当前主题")
                    }
                } else {
                    vm.toast(
                        if (replaced) {
                            "已更新主题包「${manifest.name}」"
                        } else {
                            "已安装主题包「${manifest.name}」，在主题页点选使用"
                        }
                    )
                }
                onDismiss()
            }.onFailure { e ->
                vm.toast(
                    (e as? ThemePackException)?.message ?: "主题包安装失败"
                )
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(
            Modifier.padding(horizontal = 24.dp).padding(bottom = 36.dp)
                .heightIn(max = 760.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                "朋友分享的主题包", style = FlymeType.sheetTitle,
                fontWeight = FontWeight.Bold, color = c.ink,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                buildString {
                    append("「${manifest.name}」v${manifest.version}")
                    manifest.author?.let { append(" · $it") }
                    if (alreadyInstalled) append(" · 本机已安装，确认将更新")
                },
                style = FlymeType.caption, color = c.ink2,
            )
            if (manifest.desc.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    manifest.desc, style = FlymeType.caption, color = c.ink2,
                )
            }
            if (parsed.hasAssets) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "这条链接只带主题配置，不含包里的图片素材；" +
                        "安装后配色与版式完整，空状态图等素材缺失。" +
                        "想要完整包让朋友发主题包 zip 文件。",
                    style = FlymeType.micro, color = c.ink3,
                )
            }
            Spacer(Modifier.height(14.dp))
            ThemePreviewCard(
                style = parsed.resolved.style,
                selected = false,
                previewDark = c.dark,
                pressScale = 1f,
            ) { }
            Spacer(Modifier.height(18.dp))
            UnifiedActionPill(
                label = if (alreadyInstalled) "更新并使用" else "安装并使用",
                primary = true, enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { install(useNow = true) }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                UnifiedActionPill(
                    label = if (alreadyInstalled) "只更新" else "只安装",
                    primary = false, enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) { install(useNow = false) }
                UnifiedActionPill(
                    label = "取消", primary = false, enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) { onDismiss() }
            }
        }
    }
}

/**
 * 收到足迹深链后在 App 内看足迹卡（与官网 share.html 同一
 * 信息层级）；底部可去统计页生成自己的足迹。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FootprintShareViewDialog(
    vm: AppViewModel,
    summary: FootprintShare.Summary,
    onDismiss: () -> Unit,
) {
    val c = LocalFlyme.current
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(
            Modifier.padding(horizontal = 24.dp).padding(bottom = 36.dp)
                .heightIn(max = 760.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                "FLYME MUSIC · ${summary.period}听歌足迹",
                style = FlymeType.micro, fontWeight = FontWeight.Bold,
                color = c.emerald,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (summary.nick.isNotBlank()) {
                    "${summary.nick} 的音乐人格是"
                } else {
                    "一位 Flyme Music 听众的音乐人格是"
                },
                style = FlymeType.bodySmall, color = c.ink2,
            )
            Text(
                summary.tag, style = FlymeType.display,
                fontWeight = FontWeight.ExtraBold, color = c.ink,
            )
            if (summary.evidence.isNotBlank()) {
                Text(
                    summary.evidence, style = FlymeType.caption,
                    color = c.ink2,
                )
            }
            if (summary.tags.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    summary.tags.joinToString(" · "),
                    style = FlymeType.caption, color = c.ink2,
                )
            }
            Spacer(Modifier.height(16.dp))
            val stats = listOf(
                summary.hoursText to "累计聆听（小时）",
                "${summary.plays}" to "播放次数",
                "${summary.days}" to "活跃天数",
                "${summary.songs}" to "听过的歌",
                "${summary.artists}" to "听过的歌手",
                (if (summary.peakMonth >= 1) {
                    "${summary.peakMonth} 月"
                } else {
                    "—"
                }) to "最投入月份",
            )
            stats.chunked(3).forEach { rowStats ->
                Row(Modifier.fillMaxWidth()) {
                    rowStats.forEach { (value, label) ->
                        Column(Modifier.weight(1f)) {
                            Text(
                                value, style = FlymeType.sheetTitle,
                                fontWeight = FontWeight.Bold, color = c.ink,
                            )
                            Text(
                                label, style = FlymeType.micro,
                                color = c.ink3,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            summary.topArtist?.let { (name, count) ->
                Text(
                    "最爱歌手 · $name（$count 次）",
                    style = FlymeType.bodySmall, color = c.ink,
                )
            }
            summary.topSong?.let { (name, artist, count) ->
                Text(
                    "最常回放 · 《$name》$artist（$count 次）",
                    style = FlymeType.bodySmall, color = c.ink,
                )
            }
            summary.periods?.let { periods ->
                Spacer(Modifier.height(12.dp))
                val labels = listOf("清晨", "午后", "夜晚", "深夜")
                periods.forEachIndexed { i, pct ->
                    Text(
                        "${labels.getOrElse(i) { "" }} $pct%",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "时长为真实聆听记录，由 Flyme Music 在朋友手机本地生成；" +
                    "这张卡只含朋友确认分享的摘要，不含账号与播放明细。",
                style = FlymeType.micro, color = c.ink3,
            )
            Spacer(Modifier.height(18.dp))
            UnifiedActionPill(
                label = "生成我的听歌足迹", primary = true, enabled = true,
                modifier = Modifier.fillMaxWidth(),
            ) {
                onDismiss()
                vm.setTab(2)
            }
            Spacer(Modifier.height(10.dp))
            UnifiedActionPill(
                label = "关闭", primary = false, enabled = true,
                modifier = Modifier.fillMaxWidth(),
            ) { onDismiss() }
        }
    }
}
