package com.xthlove.flymemusic.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.xthlove.flymemusic.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 主题包管理 UI（批次 2，挂在主题风格页）：
 * 导入 zip（文件选择 → 内存解析 → 真渲染预览卡 → 安装）、
 * 已安装包点选/分享/导出文件/删除；桌面图标多底色款切换。
 *
 * 预览不落盘：[parseThemePackZip] 纯内存校验解析，预览卡
 * 用解析出的 ThemeStyleDef 真渲染（与安装后全站生效同一套
 * token），用户点安装才写盘。切换一律走调用方的 selectTheme
 * （ThemeGuard 校验 + 波纹），这里不直接写 themeStyle，
 * 删除正在用的包除外（先切回默认空气大圆角再删，不留悬空选择）。
 */

@Composable
fun UserThemePackSection(
    vm: AppViewModel,
    currentId: String,
    previewDark: Boolean,
    pressScale: Float,
    onSelect: (ThemeStyleDef) -> Unit,
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val installed = remember(settingsVer) {
        UserThemeRegistry.sync(vm.store.userThemePacksJson)
    }
    var pendingPreview by remember { mutableStateOf<ParsedThemePack?>(null) }
    var pendingDelete by remember { mutableStateOf<ResolvedUserTheme?>(null) }
    var pendingExport by remember { mutableStateOf<ThemePackManifest?>(null) }
    var pendingShare by remember { mutableStateOf<ThemePackManifest?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun toastError(e: Exception, fallback: String) {
        vm.toast((e as? ThemePackException)?.message ?: fallback)
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = readUriCapped(
                        context, uri, ThemePackLimits.MAX_ZIP_BYTES,
                    ) ?: throw ThemePackException(
                        "主题包文件太大（上限 8MB）或读不到，已拒绝",
                    )
                    parseThemePackZip(bytes)
                }
            }
            busy = false
            result.onSuccess { pendingPreview = it }
                .onFailure { toastError(it as Exception, "主题包导入失败") }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        val manifest = pendingExport
        pendingExport = null
        if (uri == null || manifest == null) {
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = ThemePackIo.exportZip(context, manifest)
                    context.contentResolver.openOutputStream(uri)
                        ?.use { it.write(bytes) }
                        ?: throw IllegalStateException("openOutputStream null")
                }.isSuccess
            }
            vm.toast(if (ok) "已导出「${manifest.name}」主题包" else "导出失败")
        }
    }

    fun install(parsed: ParsedThemePack, useNow: Boolean) {
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ThemePackIo.install(context, vm.store, parsed)
                }
            }
            busy = false
            result.onSuccess { replaced ->
                pendingPreview = null
                vm.toast(
                    if (replaced) {
                        "已更新主题包「${parsed.manifest.name}」"
                    } else {
                        "已安装主题包「${parsed.manifest.name}」"
                    },
                )
                if (useNow) onSelect(parsed.resolved.style)
            }.onFailure {
                toastError(it as Exception, "主题包安装失败")
            }
        }
    }

    /**
     * 分享完整主题包 zip 文件（含图片素材；统一分享面板的
     * 「分享主题包文件」动作，链接只带 manifest 见 ThemeShareLink）。
     */
    suspend fun sharePackFile(
        ctx: Context,
        manifest: ThemePackManifest,
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = ThemePackIo.exportZip(ctx, manifest)
            val dir = File(ctx.cacheDir, "share")
            dir.mkdirs()
            val file = File(
                dir, "${manifest.id}-${manifest.version}.zip",
            )
            file.writeBytes(bytes)
            val uri = FileProvider.getUriForFile(
                ctx, "${ctx.packageName}.fileprovider", file,
            )
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(
                    Intent.EXTRA_SUBJECT,
                    "Flyme Music 主题包「${manifest.name}」",
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            withContext(Dispatchers.Main) {
                ctx.startActivity(
                    Intent.createChooser(send, "分享主题包"),
                )
            }
        }.isSuccess
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "导入别人分享的主题包 zip，或把自己的包分享出去。" +
                "导入先预览、确认了才安装；包里的颜色会过对比度" +
                "校验，文字看不清的包会被拒绝或自动钳制。",
            style = FlymeType.caption, color = c.ink2,
        )
        FlymeCard(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth()
                    .flymeClickable(
                        "导入主题包文件",
                        enabled = !busy,
                    ) {
                        importLauncher.launch(arrayOf("*/*"))
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (busy) "正在处理…" else "导入主题包",
                        style = FlymeType.cardTitle, color = c.ink,
                    )
                    Text(
                        "选择 .zip 主题包文件（上限 8MB）",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                FlymeChevron()
            }
        }
        if (installed.isEmpty()) {
            Text(
                "还没有安装过主题包。在主题工作室调一套保存，" +
                    "或导入一个 zip 试试。",
                style = FlymeType.caption, color = c.ink3,
            )
        }
        installed.forEach { resolved ->
            val manifest = resolved.manifest
            ThemePreviewCard(
                style = resolved.style,
                selected = manifest.id == currentId,
                previewDark = previewDark,
                pressScale = pressScale,
                footer = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            buildString {
                                append("已安装 · v")
                                append(manifest.version)
                                manifest.author?.let { append(" · $it") }
                                manifest.extends?.let { append(" · 基于 $it") }
                            },
                            style = FlymeType.caption, color = c.ink3,
                            modifier = Modifier.weight(1f),
                        )
                        PackActionText("分享", c) { pendingShare = manifest }
                        PackActionText("导出", c) {
                            pendingExport = manifest
                            exportLauncher.launch(
                                "${manifest.id}-${manifest.version}.zip",
                            )
                        }
                        PackActionText("删除", c) {
                            pendingDelete = resolved
                        }
                    }
                },
            ) {
                onSelect(resolved.style)
            }
        }
    }

    // 统一分享面板（链接/复制/分享图/分享文件同一入口）
    pendingShare?.let { manifest ->
        UnifiedShareSheet(
            content = themeShareContent(manifest) { ctx ->
                sharePackFile(ctx, manifest)
            },
            onToast = { vm.toast(it) },
            onDismiss = { pendingShare = null },
        )
    }

    // 导入预览：真渲染预览卡 + 预览图 + 元信息，确认才落盘
    pendingPreview?.let { parsed ->
        val manifest = parsed.manifest
        val overwrite = installed.any { it.manifest.id == manifest.id }
        AlertDialog(
            onDismissRequest = { if (!busy) pendingPreview = null },
            title = { Text("预览主题包") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    parsed.assets[manifest.preview]?.let { bytes ->
                        remember(bytes) { decodeSampledBitmap(bytes, 720) }
                            ?.let { bitmap ->
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = "主题包预览图",
                                    contentScale = ContentScale.FillWidth,
                                    modifier = Modifier.fillMaxWidth()
                                        .clip(
                                            RoundedCornerShape(
                                                FlymeTokens.radiusInner,
                                            ),
                                        ),
                                )
                            }
                    }
                    ThemePreviewCard(
                        style = parsed.resolved.style,
                        selected = false,
                        previewDark = previewDark,
                        pressScale = 1f,
                    ) { }
                    Text(
                        buildString {
                            append(manifest.name)
                            append(" · v").append(manifest.version)
                            manifest.author?.let { append(" · 作者 $it") }
                            append("\n")
                            manifest.extends?.let {
                                append("继承内置主题 $it 覆写\n")
                            }
                            manifest.emptyState?.let {
                                append("空状态样式：${it.style}")
                                if (it.image != null) append("（带图片）")
                                append("\n")
                            }
                            append("预览还没安装，点安装才会写入本机。")
                            if (overwrite) {
                                append("\n已装过同 id 的包，安装会覆盖更新。")
                            }
                        },
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { install(parsed, useNow = true) },
                ) { Text("安装并使用") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        enabled = !busy,
                        onClick = { install(parsed, useNow = false) },
                    ) { Text("只安装") }
                    TextButton(
                        enabled = !busy,
                        onClick = { pendingPreview = null },
                    ) { Text("取消") }
                }
            },
        )
    }

    pendingDelete?.let { resolved ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除主题包") },
            text = {
                Text(
                    "删除「${resolved.manifest.name}」？" +
                        if (resolved.manifest.id == currentId) {
                            "它正在使用，删除后先切回默认空气大圆角。"
                        } else {
                            ""
                        },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = resolved.manifest.id
                    pendingDelete = null
                    scope.launch {
                        if (vm.store.themeStyle == id) {
                            vm.store.themeStyle = com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID
                        }
                        withContext(Dispatchers.IO) {
                            ThemePackIo.delete(context, vm.store, id)
                        }
                        vm.toast("已删除「${resolved.manifest.name}」")
                    }
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun PackActionText(
    label: String,
    c: FlymeColors,
    onClick: () -> Unit,
) {
    Text(
        label,
        style = FlymeType.label,
        color = if (label == "删除") c.warn else c.emerald,
        modifier = Modifier
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .flymeClickable(label) { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

/** 封顶读 Uri 字节：超限返回 null，不把大文件整个吞进内存。 */
private fun readUriCapped(context: Context, uri: Uri, cap: Int): ByteArray? {
    val input = context.contentResolver.openInputStream(uri) ?: return null
    input.use {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var total = 0
        while (true) {
            val n = it.read(buf)
            if (n < 0) break
            total += n
            if (total > cap) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}

/** 采样解码预览图（长边 ≤ maxPx），坏图返回 null 不崩。 */
internal fun decodeSampledBitmap(
    bytes: ByteArray, maxPx: Int,
): android.graphics.Bitmap? =
    com.xthlove.flymemusic.data.PhotoImport.decodeBytes(bytes, maxPx)

// ---------------- 桌面图标多底色款 ----------------

/**
 * 桌面图标底色款：原图 cut 主体（白 C 环 + 音符小脸，
 * drawable-nodpi/ic_launcher_foreground.png）一像素不改，
 * 只换 adaptive icon 背景层底色，底色与六配色/主题包呼应。
 * 每款一个 activity-alias（AndroidManifest.xml），切换 =
 * 启用目标 alias + 禁用其余（DONT_KILL_APP，不杀进程）。
 * MainActivity 本身不带 LAUNCHER（默认款 alias 承担），
 * 深链/通知显式意图不受图标切换影响。
 */
data class LauncherIconVariant(
    val key: String,
    val label: String,
    /** alias 类名后缀（.IconMist 等，见 AndroidManifest）。 */
    val aliasSuffix: String,
    val bgTop: Color,
    val bgBottom: Color,
)

val LAUNCHER_ICON_VARIANTS: List<LauncherIconVariant> = listOf(
    LauncherIconVariant(
        "default", "原图红", "IconDefault",
        Color(0xFFF04546), Color(0xFFED3338),
    ),
    LauncherIconVariant(
        "mist", "雾蓝", "IconMist",
        Color(0xFF5B78C4), Color(0xFF4B67B4),
    ),
    LauncherIconVariant(
        "daiqing", "黛青", "IconDaiqing",
        Color(0xFF2E739C), Color(0xFF236185),
    ),
    LauncherIconVariant(
        "dusk", "暮紫", "IconDusk",
        Color(0xFF8371A3), Color(0xFF726291),
    ),
    LauncherIconVariant(
        "turquoise", "松石", "IconTurquoise",
        Color(0xFF418A81), Color(0xFF34766F),
    ),
    LauncherIconVariant(
        "amber", "琥珀", "IconAmber",
        Color(0xFF9E7843), Color(0xFF8D6636),
    ),
    LauncherIconVariant(
        "graphite", "石墨", "IconGraphite",
        Color(0xFF3A3D42), Color(0xFF2C2E32),
    ),
    LauncherIconVariant(
        "sakura", "落樱", "IconSakura",
        Color(0xFFC96E8D), Color(0xFFB85A7C),
    ),
    LauncherIconVariant(
        "paper", "纸墨", "IconPaper",
        Color(0xFFF7F4EC), Color(0xFFF3EEE2),
    ),
)

private fun aliasComponent(
    context: Context, variant: LauncherIconVariant,
): ComponentName = ComponentName(
    context.packageName,
    context.packageName + "." + variant.aliasSuffix,
)

/** 当前真正启用的图标款（以 PackageManager 为准，不信本地记录）。 */
fun currentLauncherIconVariant(context: Context): LauncherIconVariant {
    val pm = context.packageManager
    return LAUNCHER_ICON_VARIANTS.firstOrNull { variant ->
        val state = pm.getComponentEnabledSetting(
            aliasComponent(context, variant),
        )
        state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
            (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT &&
                variant.key == "default")
    } ?: LAUNCHER_ICON_VARIANTS.first()
}

/**
 * 切换桌面图标款：先启用目标再禁用其余，中间态桌面上
 * 始终至少有一个入口。DONT_KILL_APP 保进程与播放不断。
 */
fun applyLauncherIconVariant(
    context: Context, variant: LauncherIconVariant,
) {
    val pm = context.packageManager
    pm.setComponentEnabledSetting(
        aliasComponent(context, variant),
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
        PackageManager.DONT_KILL_APP,
    )
    LAUNCHER_ICON_VARIANTS.filter { it.key != variant.key }
        .forEach { other ->
            pm.setComponentEnabledSetting(
                aliasComponent(context, other),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
}

@Composable
fun LauncherIconSection(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    var currentKey by remember {
        mutableStateOf(currentLauncherIconVariant(context).key)
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "图标主体是原图，不改形、不改色；只换底色，" +
                "与上面的配色呼应。切换后桌面图标稍等片刻刷新；" +
                "个别桌面缓存不更新时，重启桌面或手机再看。",
            style = FlymeType.caption, color = c.ink2,
        )
        LAUNCHER_ICON_VARIANTS.chunked(3).forEach { row ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                row.forEach { variant ->
                    val selected = variant.key == currentKey
                    Column(
                        Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(22.dp))
                                .background(
                                    Brush.verticalGradient(
                                        listOf(variant.bgTop, variant.bgBottom),
                                    ),
                                )
                                .border(
                                    if (selected) 2.dp else 0.5.dp,
                                    if (selected) c.emerald else c.hairline,
                                    RoundedCornerShape(22.dp),
                                )
                                .flymeClickable(
                                    "桌面图标${variant.label}底色" +
                                        if (selected) "，已选中" else "",
                                    role = Role.RadioButton,
                                    selected = selected,
                                ) {
                                    if (!selected) {
                                        runCatching {
                                            applyLauncherIconVariant(
                                                context, variant,
                                            )
                                        }.onSuccess {
                                            currentKey = variant.key
                                            vm.store.launcherIconVariant =
                                                variant.key
                                            vm.toast(
                                                "桌面图标已换成${variant.label}底色",
                                            )
                                        }.onFailure {
                                            vm.toast("图标切换失败，保持原样")
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = painterResource(
                                    R.drawable.ic_launcher_foreground,
                                ),
                                contentDescription = null,
                                modifier = Modifier.fillMaxWidth(0.92f)
                                    .aspectRatio(1f),
                            )
                            if (selected) {
                                Box(
                                    Modifier.align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(c.emerald),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Filled.Check, null,
                                        tint = c.onAccent,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            variant.label,
                            style = FlymeType.caption,
                            fontWeight = if (selected) {
                                FontWeight.SemiBold
                            } else {
                                FontWeight.Normal
                            },
                            color = if (selected) c.ink else c.ink2,
                        )
                    }
                }
                // 末行不足 3 个时补空位保网格对齐
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
