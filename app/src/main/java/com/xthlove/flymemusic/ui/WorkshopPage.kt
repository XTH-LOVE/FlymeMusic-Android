package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xthlove.flymemusic.data.CommunitySessionStore
import com.xthlove.flymemusic.data.WorkshopApi
import com.xthlove.flymemusic.data.WorkshopError
import com.xthlove.flymemusic.data.WorkshopItem
import com.xthlove.flymemusic.data.WorkshopKind
import com.xthlove.flymemusic.data.WorkshopSort
import com.xthlove.flymemusic.plugin.LxProtocol
import com.xthlove.flymemusic.plugin.LxScriptMeta
import com.xthlove.flymemusic.plugin.LxSourceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 创意工坊：主题 / LX 音源投稿浏览、精选、分享码直达、
 * 预览后安装、投稿自己的作品、还原上一主题。
 *
 * 后端 Supabase workshop_*（supabase/060_workshop.sql）。
 * 未建表时如实空状态说明，不展示假投稿。未登录可浏览/预览/
 * 安装到本机（安装不计数），投稿/删除自己的投稿需登录。
 * 音源投稿是投稿者自愿公开的 LX 脚本，App 不内置第三方脚本；
 * 安装前一律走风险确认（来源/域名/指纹/沙箱说明）。
 */
data object WorkshopHome : Screen

private const val KEY_PREV_THEME = "workshopPrevThemeId"

private fun workshopErrorText(e: Exception): String = when (e) {
    is WorkshopError -> e.message ?: "工坊暂时不可用，稍后再试。"
    is ThemePackException -> e.message ?: "主题包校验没通过。"
    else -> friendlyErrorMessage(e.message)
}

/** 投稿用主题载荷：剥离资产图引用（工坊只带 manifest，不带 zip 图片）。 */
private fun themePayloadOf(manifest: ThemePackManifest): JSONObject {
    val payload = JSONObject(manifest.raw.toString())
    payload.remove("preview")
    payload.optJSONObject("emptyState")?.remove("image")
    return payload
}

/** 安装用主题解析：同样剥离图片引用后走严格校验 + 真解析。 */
private fun resolveWorkshopTheme(item: WorkshopItem): ResolvedUserTheme {
    val payload = JSONObject(item.payload.toString())
    payload.remove("preview")
    payload.optJSONObject("emptyState")?.remove("image")
    val manifest = parseThemePackManifest(payload)
    val resolved = resolveThemePack(manifest)
    validateThemeStyle(resolved.style)?.let {
        throw ThemePackException("这套主题没通过安全校验（$it），已拒绝安装")
    }
    return resolved
}

@Composable
fun WorkshopPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val settingsVer by vm.store.settingsVersion.collectAsState()

    var segment by remember { mutableIntStateOf(0) } // 0精选 1热门 2最新 3我的
    var kindFilter by remember { mutableStateOf<WorkshopKind?>(null) }
    var query by remember { mutableStateOf("") }
    var reloadKey by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var notSetup by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var workshopItems by remember { mutableStateOf<List<WorkshopItem>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }

    var shareCodeInput by remember { mutableStateOf("") }
    var previewItem by remember { mutableStateOf<WorkshopItem?>(null) }
    var deleteTarget by remember { mutableStateOf<WorkshopItem?>(null) }
    var showPublishTheme by remember { mutableStateOf(false) }
    var showPublishLx by remember { mutableStateOf(false) }

    val prevThemeId = remember(settingsVer) {
        vm.store.getString(KEY_PREV_THEME, "")
    }

    LaunchedEffect(vm.account) { CommunitySessionStore.bind(vm.account) }

    LaunchedEffect(segment, kindFilter, reloadKey) {
        loading = true; error = null; notSetup = false
        try {
            workshopItems = when (segment) {
                3 -> WorkshopApi.myItems(context, vm.store)
                    .filter { kindFilter == null || it.kind == kindFilter }
                0 -> WorkshopApi.list(
                    context, vm.store, WorkshopSort.FEATURED, kindFilter,
                )
                1 -> WorkshopApi.list(
                    context, vm.store, WorkshopSort.HOT, kindFilter,
                )
                else -> WorkshopApi.list(
                    context, vm.store, WorkshopSort.LATEST, kindFilter,
                )
            }
        } catch (e: Exception) {
            workshopItems = emptyList()
            if (e is WorkshopError.NotSetup) notSetup = true
            else error = workshopErrorText(e)
        } finally {
            loading = false
        }
    }

    fun installTheme(item: WorkshopItem, useNow: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val resolved = resolveWorkshopTheme(item)
                    val replaced = ThemePackIo.installManifest(
                        context, vm.store, resolved.manifest,
                    )
                    resolved to replaced
                }
            }
            busy = false
            result.onSuccess { (resolved, replaced) ->
                previewItem = null
                if (useNow) {
                    // 记下当前主题，「还原上一主题」能一键切回
                    vm.store.putString(KEY_PREV_THEME, vm.store.themeStyle)
                    vm.store.themeStyle = resolved.manifest.id
                    vm.toast("已安装并使用「${resolved.manifest.name}」，不喜欢可在工坊还原上一主题")
                } else {
                    vm.toast(
                        if (replaced) "已更新主题「${resolved.manifest.name}」"
                        else "已安装主题「${resolved.manifest.name}」，去主题风格页选用",
                    )
                }
                launch { WorkshopApi.recordInstall(context, vm.store, item.id) }
            }.onFailure {
                vm.toast(workshopErrorText(it as Exception))
            }
        }
    }

    fun installLx(item: WorkshopItem, enabled: Boolean) {
        if (busy) return
        val script = item.payload.optString("script")
        if (script.isBlank()) {
            vm.toast("这个音源投稿没有脚本正文，已停止安装")
            return
        }
        // 指纹核对：投稿时 source_local_id 就是脚本 sha256，
        // 对不上说明云端数据被改过，拒绝安装
        val sha = LxProtocol.sha256Hex(script)
        if (item.sourceLocalId.length == 64 && item.sourceLocalId != sha) {
            vm.toast("脚本指纹对不上，已拒绝安装（云端数据可能被改过）")
            return
        }
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val manager = LxSourceManager.get(context)
                    val (record, updated) = manager.import(
                        script,
                        origin = "创意工坊 · ${item.authorName} · 分享码 ${item.shareCode}",
                        fallbackName = item.title,
                        enabled = enabled,
                    )
                    if (enabled) manager.initQuiet(record.id)
                    record to updated
                }
            }
            busy = false
            result.onSuccess { (record, updated) ->
                previewItem = null
                vm.toast(
                    when {
                        updated && enabled -> "已更新音源「${record.meta.name}」并启用"
                        updated -> "已更新音源「${record.meta.name}」（未启用）"
                        enabled -> "已安装并启用音源「${record.meta.name}」，失败自动回落内置通道"
                        else -> "已安装音源「${record.meta.name}」，去音源管理里启用"
                    },
                )
                launch { WorkshopApi.recordInstall(context, vm.store, item.id) }
            }.onFailure {
                vm.toast(workshopErrorText(it as Exception))
            }
        }
    }

    val shown = workshopItems.filter { item ->
        val q = query.trim().lowercase()
        q.isBlank() || item.title.lowercase().contains(q) ||
            item.authorName.lowercase().contains(q) ||
            item.description.lowercase().contains(q) ||
            item.shareCode.lowercase().contains(q)
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "创意工坊")
            Text(
                "逛听友投稿的主题与 LX 音源：先预览、确认了再安装。" +
                    "精选由管理员上架；凭分享码可直达某一份投稿。" +
                    "未登录也能浏览安装，投稿需要登录。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            // 分享码直达
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "分享码导入", style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        "输入别人给的 8 位分享码，打开预览后再决定装不装。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FlymeTextField(
                            value = shareCodeInput,
                            onValueChange = { shareCodeInput = it.take(16) },
                            modifier = Modifier.weight(1f),
                            placeholder = "如 ABCD2345",
                        )
                        Spacer(Modifier.width(10.dp))
                        InkPillButton("打开") {
                            if (busy) return@InkPillButton
                            busy = true
                            scope.launch {
                                try {
                                    val item = WorkshopApi.byShareCode(
                                        context, vm.store, shareCodeInput,
                                    )
                                    if (item == null) {
                                        vm.toast("没找到这个分享码，可能已被作者删除或下架")
                                    } else {
                                        previewItem = item
                                    }
                                } catch (e: Exception) {
                                    vm.toast(workshopErrorText(e))
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            // 投稿入口 + 还原
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) {
                    InkPillButton("投稿我的主题") { showPublishTheme = true }
                }
                Box(Modifier.weight(1f)) {
                    InkPillButton("投稿我的音源") { showPublishLx = true }
                }
            }
            if (prevThemeId.isNotBlank() && prevThemeId != vm.store.themeStyle) {
                Spacer(Modifier.height(10.dp))
                FlymeCard(Modifier.fillMaxWidth(), onClick = {
                    val target = prevThemeId
                    vm.store.putString(KEY_PREV_THEME, vm.store.themeStyle)
                    vm.store.themeStyle = target
                    vm.toast("已还原上一主题")
                }) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "还原上一主题", style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                "切回安装工坊主题之前的样子",
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                        FlymeChevron()
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            SegmentedControl(
                options = listOf("精选", "热门", "最新", "我的投稿"),
                selected = segment,
                onSelect = { segment = it },
            )
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WorkshopChip("全部", kindFilter == null) { kindFilter = null }
                WorkshopChip("主题", kindFilter == WorkshopKind.THEME) {
                    kindFilter = WorkshopKind.THEME
                }
                WorkshopChip("音源", kindFilter == WorkshopKind.LX_SOURCE) {
                    kindFilter = WorkshopKind.LX_SOURCE
                }
                WorkshopChip("刷新", false) { reloadKey++ }
            }
            Spacer(Modifier.height(10.dp))
            FlymeTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "搜标题 / 作者 / 分享码",
            )
            Spacer(Modifier.height(14.dp))
        }

        when {
            loading -> item { LoadingCard("正在加载工坊投稿…") }
            notSetup -> item {
                EmptyState(
                    title = "创意工坊还没开通",
                    hint = "工坊数据表还没建好。管理员在 Supabase 的 SQL Editor 里执行全部建表 SQL 后，" +
                        "这里就会出现大家投稿的主题与音源。" +
                        "在那之前不会展示任何演示数据。",
                    icon = Icons.Outlined.CloudOff,
                    action = "我已建表，重新加载",
                    onAction = { reloadKey++ },
                )
            }
            error != null -> item {
                EmptyState(
                    title = "没加载出来",
                    hint = error ?: "",
                    icon = Icons.Outlined.Refresh,
                    action = "重试",
                    onAction = { reloadKey++ },
                )
            }
            shown.isEmpty() -> item {
                EmptyState(
                    title = when {
                        query.isNotBlank() -> "没搜到"
                        segment == 0 -> "还没有精选投稿"
                        segment == 3 -> "你还没有投稿"
                        else -> "这里还空着"
                    },
                    hint = when {
                        query.isNotBlank() -> "换个关键词，或清空搜索看看全部。"
                        segment == 0 -> "精选由管理员从投稿里上架；先去「热门」逛逛。"
                        segment == 3 -> "把你在主题工作室做的主题、或自己写的 LX 音源投稿出来，别人凭分享码就能装。"
                        else -> "还没有人投稿，来做第一个：上方「投稿我的主题 / 音源」。"
                    },
                )
            }
            else -> items(shown, key = { it.id }) { item ->
                WorkshopItemCard(
                    item = item,
                    mine = segment == 3,
                    onPreview = { previewItem = item },
                    onCopyCode = {
                        clipboard.setText(AnnotatedString(item.shareCode))
                        vm.toast("分享码 ${item.shareCode} 已复制")
                    },
                    onDelete = { deleteTarget = item },
                )
                Spacer(Modifier.height(10.dp))
            }
        }
    }

    // ---------------- 预览 / 安装确认 ----------------
    previewItem?.let { item ->
        when (item.kind) {
            WorkshopKind.THEME -> ThemePreviewDialog(
                item = item,
                busy = busy,
                onDismiss = { if (!busy) previewItem = null },
                onInstall = { useNow -> installTheme(item, useNow) },
            )
            WorkshopKind.LX_SOURCE -> LxPreviewDialog(
                item = item,
                busy = busy,
                onDismiss = { if (!busy) previewItem = null },
                onInstall = { enabled -> installLx(item, enabled) },
            )
        }
    }

    deleteTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除投稿") },
            text = {
                Text(
                    "删除「${item.title}」？分享码 ${item.shareCode} 将失效，" +
                        "已经安装到别人手机上的主题/音源不受影响。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        try {
                            WorkshopApi.deleteMine(context, vm.store, item.id)
                            vm.toast("已删除投稿「${item.title}」")
                            reloadKey++
                        } catch (e: Exception) {
                            vm.toast(workshopErrorText(e))
                        }
                    }
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }

    if (showPublishTheme) {
        PublishThemeDialog(
            vm = vm,
            onDismiss = { showPublishTheme = false },
            onPublished = { item ->
                showPublishTheme = false
                clipboard.setText(AnnotatedString(item.shareCode))
                vm.toast("已投稿「${item.title}」，分享码 ${item.shareCode} 已复制")
                segment = 3
                reloadKey++
            },
        )
    }
    if (showPublishLx) {
        PublishLxDialog(
            vm = vm,
            onDismiss = { showPublishLx = false },
            onPublished = { item ->
                showPublishLx = false
                clipboard.setText(AnnotatedString(item.shareCode))
                vm.toast("已投稿「${item.title}」，分享码 ${item.shareCode} 已复制")
                segment = 3
                reloadKey++
            },
        )
    }
}

@Composable
private fun WorkshopChip(text: String, active: Boolean, onClick: () -> Unit) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    Box(
        Modifier.height(48.dp)
            .flymeClickable(text, selected = if (active) true else null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.height(38.dp)
                .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                .background(if (active) c.selectedBrush(tint) else c.insetBrush())
                .border(
                    0.5.dp, c.highlightBorderBrush(),
                    RoundedCornerShape(FlymeTokens.radiusChip),
                )
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text, style = FlymeType.caption, fontWeight = FontWeight.SemiBold,
                color = if (active) c.onInk else c.ink2, maxLines = 1,
            )
        }
    }
}

@Composable
private fun WorkshopItemCard(
    item: WorkshopItem,
    mine: Boolean,
    onPreview: () -> Unit,
    onCopyCode: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth(), onClick = onPreview, clickLabel = "预览${item.title}") {
        Row(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(52.dp)
                    .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                    .background(c.insetBrush()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (item.kind == WorkshopKind.THEME) Icons.Outlined.Palette
                    else Icons.Outlined.Code,
                    null, tint = c.ink,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.title, style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.featured) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            Icons.Outlined.Star, "精选",
                            modifier = Modifier.size(16.dp), tint = c.emerald,
                        )
                    }
                    if (item.hidden) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "已下架", style = FlymeType.micro, color = c.warn,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Text(
                    "${item.kind.label} · ${item.authorName} · " +
                        "${item.installCount} 次安装 · 分享码 ${item.shareCode}",
                    style = FlymeType.caption, color = c.ink2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (item.description.isNotBlank()) {
                    Text(
                        item.description, style = FlymeType.caption, color = c.ink3,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            InsetIconButton(
                Icons.Outlined.ContentCopy, "复制分享码 ${item.shareCode}",
                onClick = onCopyCode,
            )
            if (mine) {
                TextButton(onClick = onDelete) { Text("删除") }
            }
        }
    }
}

/** 主题预览：真渲染预览卡（与安装后生效同一套 token），确认才落盘。 */
@Composable
private fun ThemePreviewDialog(
    item: WorkshopItem,
    busy: Boolean,
    onDismiss: () -> Unit,
    onInstall: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    val resolved = remember(item.id) {
        runCatching { resolveWorkshopTheme(item) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("预览主题") },
        text = {
            Column(
                Modifier.heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "${item.title} · ${item.authorName} · 分享码 ${item.shareCode}",
                    style = FlymeType.caption, color = c.ink2,
                )
                if (item.description.isNotBlank()) {
                    Text(item.description, style = FlymeType.caption, color = c.ink2)
                }
                resolved.onSuccess { r ->
                    ThemePreviewCard(
                        style = r.style,
                        selected = false,
                        previewDark = c.dark,
                        pressScale = 1f,
                    ) { }
                    Text(
                        "预览还没安装，点安装才会写入本机。颜色已过对比度校验。" +
                            "工坊主题只带配色与版式，不带图片资产。",
                        style = FlymeType.caption, color = c.ink3,
                    )
                }.onFailure { e ->
                    Text(
                        "这套主题校验没通过，不能安装：${workshopErrorText(e as Exception)}",
                        style = FlymeType.caption, color = c.warn,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && resolved.isSuccess,
                onClick = { onInstall(true) },
            ) { Text("安装并使用") }
        },
        dismissButton = {
            Row {
                TextButton(
                    enabled = !busy && resolved.isSuccess,
                    onClick = { onInstall(false) },
                ) { Text("只安装") }
                TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

/**
 * LX 音源预览 + 风险确认：来源/域名/指纹/明文 http/非 LX 声明
 * 全部摆出来，用户勾选启用与否后确认才导入沙箱。
 * App 不内置第三方脚本，工坊脚本都是投稿者自愿公开的。
 */
@Composable
private fun LxPreviewDialog(
    item: WorkshopItem,
    busy: Boolean,
    onDismiss: () -> Unit,
    onInstall: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    val script = remember(item.id) { item.payload.optString("script") }
    val meta = remember(item.id) { LxScriptMeta.parse(script, item.title) }
    val hosts = remember(item.id) { LxProtocol.staticHosts(script) }
    val sha = remember(item.id) { LxProtocol.sha256Hex(script) }
    var enabled by remember(item.id) { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("安装音源前确认") },
        text = {
            Column(
                Modifier.heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    meta.name.ifBlank { item.title },
                    style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                val sub = listOf(
                    "投稿者 ${item.authorName}",
                    meta.version.takeIf { it.isNotBlank() }?.let { "版本 $it" },
                    meta.author.takeIf { it.isNotBlank() }?.let { "脚本作者 $it" },
                    "${script.toByteArray(Charsets.UTF_8).size / 1024}KB",
                    "指纹 ${sha.take(12)}",
                    "分享码 ${item.shareCode}",
                ).filterNotNull().joinToString(" · ")
                Text(sub, style = FlymeType.caption, color = c.ink2)
                if (item.description.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(item.description, style = FlymeType.caption, color = c.ink2)
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "风险提示：这是投稿者公开分享的第三方脚本，App 没有逐行审核，" +
                        "也不内置任何第三方脚本。脚本只在沙箱中运行：不能读文件/" +
                        "账号/密钥，联网只能经 lx.request 并受域名校验、超时与" +
                        "限流约束；但它访问的服务器能看到你的请求（IP、搜索词等）。" +
                        "不信任投稿者就不要安装。",
                    style = FlymeType.caption, color = c.ink,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (hosts.isEmpty()) {
                        "脚本中未静态出现域名（可能动态拼接，实际访问会记录在音源详情）"
                    } else {
                        "脚本中出现的域名：\n" + hosts.joinToString("\n") { "· $it" }
                    },
                    style = FlymeType.caption, color = c.ink2,
                )
                if (LxProtocol.hasHttpHost(script)) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "注意：脚本包含 http 明文地址，请求内容可能被网络中间方看到。",
                        style = FlymeType.caption, color = c.warn,
                    )
                }
                if (!LxProtocol.looksLikeLxScript(script)) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "注意：未检测到 LX 协议声明（inited），可能不是 LX 音源脚本，导入后大概率初始化失败。",
                        style = FlymeType.caption, color = c.warn,
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = enabled, onCheckedChange = { enabled = it })
                    Text(
                        "安装后立即启用（优先级最高，失败自动回落）",
                        style = FlymeType.body, color = c.ink,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && script.isNotBlank(),
                onClick = { onInstall(enabled) },
            ) { Text("我了解风险，安装") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 投稿我的主题：从已安装用户主题包里选，公开 manifest。 */
@Composable
private fun PublishThemeDialog(
    vm: AppViewModel,
    onDismiss: () -> Unit,
    onPublished: (WorkshopItem) -> Unit,
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val installed = remember(settingsVer) {
        UserThemeRegistry.sync(vm.store.userThemePacksJson)
    }
    var busy by remember { mutableStateOf(false) }
    var confirmTarget by remember { mutableStateOf<ResolvedUserTheme?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("投稿我的主题") },
        text = {
            Column(
                Modifier.heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "投稿后所有人都能浏览、预览并安装这套主题（只公开配色与版式，" +
                        "不带图片资产）。同一主题重复投稿是更新，分享码不变。",
                    style = FlymeType.caption, color = c.ink2,
                )
                if (installed.isEmpty()) {
                    Text(
                        "还没有可投稿的主题。先去主题工作室调一套保存，" +
                            "或导入一个主题包，再回来投稿。",
                        style = FlymeType.caption, color = c.ink3,
                    )
                }
                installed.forEach { resolved ->
                    FlymeCard(Modifier.fillMaxWidth(), onClick = {
                        if (!busy) confirmTarget = resolved
                    }) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                            Text(
                                resolved.manifest.name, style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                "v${resolved.manifest.version}" +
                                    (resolved.manifest.desc.takeIf { it.isNotBlank() }
                                        ?.let { " · $it" } ?: ""),
                                style = FlymeType.caption, color = c.ink2,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("关闭") }
        },
    )

    confirmTarget?.let { resolved ->
        AlertDialog(
            onDismissRequest = { if (!busy) confirmTarget = null },
            title = { Text("公开投稿「${resolved.manifest.name}」？") },
            text = {
                Text(
                    "投稿后任何人都能看到并安装这套主题，作者名显示你的昵称。" +
                        "之后可在「我的投稿」里删除，分享码随之失效。",
                )
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val item = WorkshopApi.publish(
                                context, vm.store,
                                kind = WorkshopKind.THEME,
                                sourceLocalId = resolved.manifest.id,
                                title = resolved.manifest.name,
                                description = resolved.manifest.desc,
                                payload = themePayloadOf(resolved.manifest),
                            )
                            confirmTarget = null
                            onPublished(item)
                        } catch (e: Exception) {
                            vm.toast(workshopErrorText(e))
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("公开投稿") }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy, onClick = { confirmTarget = null },
                ) { Text("取消") }
            },
        )
    }
}

/** 投稿我的音源：从已导入 LX 脚本里选，公开脚本正文（须有权分享）。 */
@Composable
private fun PublishLxDialog(
    vm: AppViewModel,
    onDismiss: () -> Unit,
    onPublished: (WorkshopItem) -> Unit,
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember { LxSourceManager.get(context) }
    val scripts by manager.scripts.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var confirmId by remember { mutableStateOf<String?>(null) }
    val confirmRecord = scripts.firstOrNull { it.id == confirmId }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("投稿我的音源") },
        text = {
            Column(
                Modifier.heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "投稿会把脚本正文公开到工坊，所有人都能凭分享码安装。" +
                        "只投稿你自己写的、或已获作者授权分享的脚本；" +
                        "同一脚本重复投稿是更新，分享码不变。",
                    style = FlymeType.caption, color = c.ink2,
                )
                if (scripts.isEmpty()) {
                    Text(
                        "还没有导入过 LX 音源。先去音源管理导入脚本，再回来投稿。",
                        style = FlymeType.caption, color = c.ink3,
                    )
                }
                scripts.forEach { record ->
                    FlymeCard(Modifier.fillMaxWidth(), onClick = {
                        if (!busy) confirmId = record.id
                    }) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                            Text(
                                record.meta.name, style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                listOf(
                                    record.meta.version.takeIf { it.isNotBlank() }
                                        ?.let { "版本 $it" },
                                    record.meta.author.takeIf { it.isNotBlank() }
                                        ?.let { "作者 $it" },
                                    "${record.sizeBytes / 1024}KB",
                                    if (record.enabled) "已启用" else "未启用",
                                ).filterNotNull().joinToString(" · "),
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("关闭") }
        },
    )

    confirmRecord?.let { record ->
        AlertDialog(
            onDismissRequest = { if (!busy) confirmId = null },
            title = { Text("公开投稿「${record.meta.name}」？") },
            text = {
                Text(
                    "脚本正文将公开，任何人都能安装。投稿者显示你的昵称。" +
                        "请确认这是你自己写的脚本，或已得到作者授权；" +
                        "之后可在「我的投稿」里删除，分享码随之失效。",
                )
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val script = withContext(Dispatchers.IO) {
                                manager.store.scriptText(record.id)
                            } ?: throw WorkshopError.Server(
                                0, "脚本正文读不到，已停止投稿",
                            )
                            val payload = JSONObject()
                                .put("script", script)
                                .put("version", record.meta.version)
                                .put("scriptAuthor", record.meta.author)
                            val item = WorkshopApi.publish(
                                context, vm.store,
                                kind = WorkshopKind.LX_SOURCE,
                                sourceLocalId = record.sha256,
                                title = record.meta.name,
                                description = record.meta.description,
                                payload = payload,
                            )
                            confirmId = null
                            onPublished(item)
                        } catch (e: Exception) {
                            vm.toast(workshopErrorText(e))
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("我有权分享，公开投稿") }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy, onClick = { confirmId = null },
                ) { Text("取消") }
            },
        )
    }
}
