package com.xthlove.flymemusic.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.ai.YearPersona
import com.xthlove.flymemusic.ai.YearPersonaData
import com.xthlove.flymemusic.data.FootprintShare
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 听歌足迹分享页入口（0.4.0 方案 D）：统计页与我的页共用同一张
 * 入口卡 + 预览面板。面板里先看清足迹卡长什么样、逐项确认
 * 哪些摘要进链接（昵称默认隐藏），再生成长链 / 口令短链分享；
 * 数据不足如实提示差多少，不生成假足迹。编码与隐私口径见
 * [FootprintShare]。
 */
@Composable
fun FootprintShareEntry(vm: AppViewModel) {
    val c = LocalFlyme.current
    val events by vm.store.events.collectAsState()
    val result = remember(events) { YearPersona.compute(events) }
    val persona = result.data
    var showSheet by remember { mutableStateOf(false) }

    FlymeCard(
        Modifier.fillMaxWidth(),
        clickLabel = "生成听歌足迹分享链接",
        onClick = { showSheet = true },
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(52.dp)
                    .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                    .background(c.inset),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.Link, null, tint = c.ink) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "足迹分享链接",
                    style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                Text(
                    if (persona == null) {
                        "数据还不够生成足迹卡，点开看还差多少"
                    } else {
                        "把${persona.periodLabel}听歌足迹做成链接，" +
                            "朋友点开就能看，不用先装 App"
                    },
                    style = FlymeType.caption, color = c.ink2,
                )
            }
            Text("›", style = FlymeType.titleLarge, color = c.ink3)
        }
    }
    if (showSheet) {
        FootprintShareSheet(vm) { showSheet = false }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FootprintShareSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val events by vm.store.events.collectAsState()
    val result = remember(events) { YearPersona.compute(events) }
    val data = result.data

    var showNickname by remember { mutableStateOf(false) }
    var nickname by remember { mutableStateOf("") }
    var showFavorites by remember { mutableStateOf(true) }
    var showPeriods by remember { mutableStateOf(true) }
    var publishing by remember { mutableStateOf(false) }
    // 分享图模板：预览与出图共用；链接编码内容不随模板变（如实标注）
    var templateIdx by remember { mutableIntStateOf(0) }
    val template = ShareTemplate.entries[templateIdx]
    var imageBusy by remember { mutableStateOf(false) }
    // 短链与生成它的那份摘要绑定：改了任何开关/昵称，旧口令
    // 对应的就不是当前预览，立即失效，不拿旧口令冒充新摘要
    var shortForPayload by remember { mutableStateOf("") }
    var shortCode by remember { mutableStateOf("") }

    val options = FootprintShare.Options(
        showNickname = showNickname,
        nickname = nickname,
        showFavorites = showFavorites,
        showPeriods = showPeriods,
    )
    val payload = remember(data, options) {
        data?.let { FootprintShare.encodePayload(it, options) } ?: ""
    }
    val longLink = if (payload.isNotEmpty()) FootprintShare.longLink(payload) else ""
    val activeCode = if (shortCode.isNotEmpty() && shortForPayload == payload) {
        shortCode
    } else {
        ""
    }

    fun shareLink(link: String, code: String) {
        if (data == null || link.isBlank()) return
        // 统一分享模型/动作（逐项隐私开关仍在本面板确认，
        // 文案含官网链接 + App 深链，见 UnifiedShare.kt 对照表）
        val content = footprintShareContent(
            data, options, link, code, payload,
        )
        if (!shareUnifiedText(context, content)) {
            vm.toast("分享面板没打开，请重试")
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(
            Modifier.padding(horizontal = 24.dp).padding(bottom = 36.dp)
                .heightIn(max = 760.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                "听歌足迹分享",
                style = FlymeType.sheetTitle,
                fontWeight = FontWeight.Bold, color = c.ink,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "先看清卡片、确认哪些内容进链接，再发给朋友。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))

            if (data == null) {
                Text(
                    result.insufficientReason,
                    style = FlymeType.body, color = c.ink2,
                )
                Spacer(Modifier.height(20.dp))
                FootprintPill("知道了", primary = true, modifier = Modifier.fillMaxWidth()) {
                    onDismiss()
                }
                return@Column
            }

            SceneChips(
                ShareTemplate.entries.map { it.label }, templateIdx,
            ) { templateIdx = it }
            Spacer(Modifier.height(6.dp))
            Text(
                template.hint + "。模板用于下方预览与分享图片；" +
                    "链接里编码的摘要不随模板变化。",
                style = FlymeType.micro, color = c.ink3,
            )
            Spacer(Modifier.height(14.dp))
            when (template) {
                ShareTemplate.RECEIPT -> ReceiptPrinterCard(
                    title = "听歌小票",
                    subtitle = "FLYME MUSIC · ${data.periodLabel}",
                    lines = buildList {
                        add(ReceiptLine("累计聆听", "${data.hoursText} 小时"))
                        add(ReceiptLine("播放次数", "${data.plays} 次"))
                        add(ReceiptLine("活跃天数", "${data.activeDays} 天"))
                        add(ReceiptLine("听过的歌", "${data.distinctSongs} 首"))
                        add(ReceiptLine("听过的歌手", "${data.distinctArtists} 位"))
                        add(ReceiptLine("最投入月份", "${data.peakMonth} 月"))
                        if (options.showFavorites) {
                            data.topArtists.firstOrNull()?.let {
                                add(ReceiptLine("最爱歌手", "${it.first} ×${it.second}"))
                            }
                            data.topSongs.firstOrNull()?.let {
                                add(ReceiptLine("最常回放", "《${it.first}》×${it.third}"))
                            }
                        }
                        add(ReceiptLine("音乐人格", data.mainTag.name))
                    },
                    footer = "时长为真实聆听记录 · 本地生成",
                )
                ShareTemplate.DOT -> FootprintDotPreview(data, options)
                else -> FootprintPreviewCard(data, options, template)
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FootprintPill(
                    if (imageBusy) "生成中…" else "分享图片",
                    primary = false, enabled = !imageBusy,
                    modifier = Modifier.weight(1f),
                ) {
                    imageBusy = true
                    scope.launch {
                        val bmp = renderFootprintCard(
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
                        val ok = shareBitmap(
                            context, bmp,
                            "flyme-footprint-${System.currentTimeMillis()}.png",
                            "分享听歌足迹图片",
                        )
                        imageBusy = false
                        if (!ok) vm.toast("分享失败，请重试")
                    }
                }
                FootprintPill(
                    "保存图片", primary = false, enabled = !imageBusy,
                    modifier = Modifier.weight(1f),
                ) {
                    imageBusy = true
                    scope.launch {
                        val bmp = renderFootprintCard(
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
                        val ok = saveBitmapToGallery(
                            context, bmp,
                            "flyme-footprint-${System.currentTimeMillis()}.png",
                        )
                        imageBusy = false
                        vm.toast(
                            if (ok) "足迹图片已保存到相册（Pictures/FlymeMusic）"
                            else "保存失败，可改用分享图片",
                        )
                    }
                }
            }
            Spacer(Modifier.height(18.dp))

            FootprintToggleRow(
                title = "显示昵称",
                subtitle = "默认隐藏；打开后填的昵称只进这条链接，不落盘",
                checked = showNickname,
                onCheckedChange = { showNickname = it },
            )
            if (showNickname) {
                Spacer(Modifier.height(10.dp))
                FlymeTextField(
                    value = nickname,
                    onValueChange = { nickname = it.take(16) },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = "昵称（最多 16 字，留空则不显示）",
                )
            }
            Spacer(Modifier.height(14.dp))
            FootprintToggleRow(
                title = "显示最爱歌手与歌曲",
                subtitle = "关掉后链接里完全不带歌手/歌名",
                checked = showFavorites,
                onCheckedChange = { showFavorites = it },
            )
            Spacer(Modifier.height(14.dp))
            FootprintToggleRow(
                title = "显示听歌时段",
                subtitle = "清晨 / 午后 / 夜晚 / 深夜占比",
                checked = showPeriods,
                onCheckedChange = { showPeriods = it },
            )
            Spacer(Modifier.height(16.dp))
            Text(
                "隐私：链接只编码上面确认过的摘要，不含账号、密钥和" +
                    "播放明细。长链把摘要放在链接片段里，不经过服务器；" +
                    "口令短链会把同一份摘要存到官网 30 天，过期自动消失。",
                style = FlymeType.micro, color = c.ink3,
            )
            Spacer(Modifier.height(18.dp))

            FootprintPill(
                "分享链接", primary = true, modifier = Modifier.fillMaxWidth(),
            ) { shareLink(longLink, "") }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FootprintPill(
                    "复制链接", primary = false, modifier = Modifier.weight(1f),
                ) {
                    clipboard.setText(AnnotatedString(longLink))
                    vm.toast("链接已复制")
                }
                FootprintPill(
                    if (publishing) "生成中…" else "生成短链口令",
                    primary = false,
                    enabled = !publishing,
                    modifier = Modifier.weight(1f),
                ) {
                    publishing = true
                    scope.launch {
                        val published = FootprintShare.publishShortLink(payload)
                        publishing = false
                        if (published.code != null) {
                            shortForPayload = payload
                            shortCode = published.code
                        } else {
                            vm.toast(published.error)
                        }
                    }
                }
            }

            if (activeCode.isNotEmpty()) {
                val link = FootprintShare.shortLink(activeCode)
                Spacer(Modifier.height(16.dp))
                Box(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                        .background(c.inset)
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "足迹口令 · 30 天内有效",
                            style = FlymeType.micro, color = c.ink2,
                        )
                        Text(
                            activeCode,
                            style = FlymeType.display,
                            fontWeight = FontWeight.ExtraBold, color = c.ink,
                        )
                        Text(
                            link,
                            style = FlymeType.micro, color = c.ink3,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FootprintPill(
                        "复制短链", primary = false, modifier = Modifier.weight(1f),
                    ) {
                        clipboard.setText(AnnotatedString(link))
                        vm.toast("短链已复制")
                    }
                    FootprintPill(
                        "分享短链", primary = true, modifier = Modifier.weight(1f),
                    ) { shareLink(link, activeCode) }
                }
            }
        }
    }
}

/** 足迹卡预览：与官网落地页同一信息层级，所见即链接所含。 */
@Composable
private fun FootprintPreviewCard(
    data: YearPersonaData,
    options: FootprintShare.Options,
    template: ShareTemplate = ShareTemplate.PALETTE,
) {
    val c = LocalFlyme.current
    // 大字留白预览走空气底墨字（与出图一致），其余跟当前主题
    val editorial = template == ShareTemplate.EDITORIAL
    val cardBg = if (editorial) Color(0xFFF3F4F6) else c.inset
    val mainInk = if (editorial) Color(0xFF111114) else c.ink
    val subInk = if (editorial) Color(0xFF63636A) else c.ink2
    val faintInk = if (editorial) Color(0xFF6E6E76) else c.ink3
    val accentInk = if (editorial) Color(0xFF0C7A52) else c.emerald
    val chipBg = if (editorial) Color.White else c.surface
    val who = if (options.showNickname) {
        options.nickname.trim().take(16).ifBlank { "一位 Flyme Music 听众" }
    } else {
        "一位 Flyme Music 听众"
    }
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(FlymeTokens.radiusCard))
            .background(cardBg)
            .border(0.5.dp, c.hairline, RoundedCornerShape(FlymeTokens.radiusCard))
            .padding(20.dp),
    ) {
        Column {
            Text(
                "FLYME MUSIC · ${data.periodLabel}听歌足迹",
                style = FlymeType.micro,
                fontWeight = FontWeight.Bold, color = accentInk,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                who,
                style = FlymeType.bodySmall, color = subInk,
            )
            Text(
                data.mainTag.name,
                style = FlymeType.display,
                fontWeight = FontWeight.ExtraBold, color = mainInk,
            )
            Text(
                data.mainTag.evidence,
                style = FlymeType.caption, color = subInk,
            )
            if (data.tags.size > 1) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    data.tags.drop(1).forEach { tag ->
                        Box(
                            Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(chipBg)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                tag.name,
                                style = FlymeType.caption,
                                fontWeight = FontWeight.SemiBold, color = mainInk,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(if (editorial) 22.dp else 16.dp))
            val stats = listOf(
                data.hoursText to "累计聆听（小时）",
                "${data.plays}" to "播放次数",
                "${data.activeDays}" to "活跃天数",
                "${data.distinctSongs}" to "听过的歌",
                "${data.distinctArtists}" to "听过的歌手",
                "${data.peakMonth} 月" to "最投入的月份",
            )
            stats.chunked(3).forEach { rowStats ->
                Row(Modifier.fillMaxWidth()) {
                    rowStats.forEach { (value, label) ->
                        Column(Modifier.weight(1f)) {
                            Text(
                                value,
                                style = FlymeType.sheetTitle,
                                fontWeight = FontWeight.Bold, color = mainInk,
                            )
                            Text(
                                label,
                                style = FlymeType.micro, color = faintInk,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            if (options.showFavorites) {
                data.topArtists.firstOrNull()?.let { (name, count) ->
                    Text(
                        "最爱歌手 · $name（$count 次）",
                        style = FlymeType.bodySmall, color = mainInk,
                    )
                }
                data.topSongs.firstOrNull()?.let { (name, artist, count) ->
                    Text(
                        "最常回放 · 《$name》$artist（$count 次）",
                        style = FlymeType.bodySmall, color = mainInk,
                    )
                }
                Spacer(Modifier.height(10.dp))
            }
            if (options.showPeriods) {
                data.periodShares.forEachIndexed { i, share ->
                    val pct = (share * 100).roundToInt()
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            YearPersona.PERIOD_LABELS[i],
                            style = FlymeType.micro, color = subInk,
                            modifier = Modifier.width(36.dp),
                        )
                        Box(
                            Modifier.weight(1f).height(8.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(chipBg),
                        ) {
                            Box(
                                Modifier.fillMaxWidth(share.coerceIn(0f, 1f))
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(
                                        if (i == 3) mainInk else accentInk,
                                    ),
                            )
                        }
                        Text(
                            "$pct%",
                            style = FlymeType.micro, color = subInk,
                            modifier = Modifier.width(44.dp).padding(start = 8.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "时长为真实聆听记录 · 由 Flyme Music 本地生成",
                style = FlymeType.micro, color = faintInk,
            )
        }
    }
}

/**
 * 黑白点阵足迹预览：纯黑底 + Compose Canvas 点阵纹理
 * （与出图同一衰减逻辑的界面版），红只出现一处。
 */
@Composable
private fun FootprintDotPreview(
    data: YearPersonaData,
    options: FootprintShare.Options,
) {
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(FlymeTokens.radiusCard))
            .background(Color.Black),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val spacing = 18.dp.toPx()
            val diag = kotlin.math.hypot(size.width, size.height)
                .coerceAtLeast(1f)
            var row = 0
            var y = spacing / 2f
            while (y < size.height) {
                var x = spacing / 2f +
                    if (row % 2 == 1) spacing / 2f else 0f
                while (x < size.width) {
                    val dTop = kotlin.math.hypot(size.width - x, y) / diag
                    val dBottom = kotlin.math.hypot(x, size.height - y) / diag
                    val fall = (1f - minOf(dTop, dBottom) * 1.55f)
                        .coerceIn(0f, 1f)
                    if (fall > 0.04f) {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.55f * fall * fall),
                            radius = 1.7.dp.toPx() * (0.45f + 0.55f * fall),
                            center = Offset(x, y),
                        )
                    }
                    x += spacing
                }
                y += spacing
                row++
            }
        }
        Column(Modifier.padding(20.dp)) {
            Text(
                "FLYME MUSIC · ${data.periodLabel}听歌足迹",
                style = FlymeType.micro, fontWeight = FontWeight.Bold,
                color = Color.White.copy(alpha = 0.75f),
            )
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier.size(width = 36.dp, height = 3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0xFFFF3B30)),
            )
            Spacer(Modifier.height(14.dp))
            Text(
                data.mainTag.name,
                style = FlymeType.display, fontWeight = FontWeight.ExtraBold,
                color = Color.White,
            )
            Text(
                data.mainTag.evidence,
                style = FlymeType.caption,
                color = Color.White.copy(alpha = 0.75f),
            )
            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    data.hoursText,
                    style = FlymeType.display.copy(fontSize = 52.sp),
                    fontWeight = FontWeight.ExtraBold, color = Color.White,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "小时 · ${data.plays} 次播放",
                    style = FlymeType.caption,
                    color = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            if (options.showFavorites) {
                data.topArtists.firstOrNull()?.let { (name, count) ->
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "最爱歌手 · $name（$count 次）",
                        style = FlymeType.bodySmall, color = Color.White,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "时长为真实聆听记录 · 由 Flyme Music 本地生成",
                style = FlymeType.micro,
                color = Color.White.copy(alpha = 0.55f),
            )
        }
    }
}

@Composable
private fun FootprintToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = FlymeType.body,
                fontWeight = FontWeight.SemiBold, color = c.ink,
            )
            Text(
                subtitle,
                style = FlymeType.micro, color = c.ink2,
            )
        }
        Spacer(Modifier.width(12.dp))
        FlymeSwitch(checked, onCheckedChange, desc = title)
    }
}

@Composable
private fun FootprintPill(
    label: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    val bg = when {
        !enabled -> c.inset
        primary -> c.selected
        else -> c.inset
    }
    val fg = when {
        !enabled -> c.ink3
        primary -> c.onSelected
        else -> c.ink
    }
    Box(
        modifier
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(bg)
            .flymeClickable(label, enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                when (label) {
                    "复制链接", "复制短链" -> Icons.Outlined.ContentCopy
                    "生成短链口令", "生成中…" -> Icons.Outlined.Key
                    else -> Icons.Outlined.Share
                },
                null, tint = fg, modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                label,
                style = FlymeType.body,
                fontWeight = FontWeight.SemiBold, color = fg,
            )
        }
    }
}
