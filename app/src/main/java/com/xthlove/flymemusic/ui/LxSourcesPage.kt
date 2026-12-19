package com.xthlove.flymemusic.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.SourceHealth
import com.xthlove.flymemusic.data.Store
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.plugin.LxHttp
import com.xthlove.flymemusic.plugin.LxProtocol
import com.xthlove.flymemusic.plugin.LxScriptMeta
import com.xthlove.flymemusic.plugin.LxScriptRecord
import com.xthlove.flymemusic.plugin.LxSourceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 音源管理子页：内置平台/解析通道/健康检测 + 自定义音源（LX 脚本）。 */
data object LxSources : Screen

private data class PendingImport(
    val script: String,
    val origin: String,
    val fallbackName: String,
    val defaultEnabled: Boolean = true,
)

/**
 * 设置 → 音源 → 音源管理：上半页是 App 自带接口——内置平台音源与
 * 解析通道开关（与设置页同一 Store，改一处两边同步）+ 通道健康检测；
 * 下半页导入 LX Music 格式 .js 音源脚本（文件 / 粘贴 / URL 下载后
 * 确认），沙箱执行，开关/排序/健康/删除。
 * App 不内置任何第三方脚本；来源与合法性由用户自行确认。
 *
 * 真实优先级（GdApi + SourceRouter/ChannelHealth）：
 * 播放直链 LX（启用时）→ 本地 Go/自有服务器 → Meting → GD →
 * 跨源匹配兜底；搜索 本地 Go/自有 → 官方（提前）→ Meting → GD。
 * 通道间按成功率/延迟 EWMA 动态调序，基础顺序只作冷启动参考，
 * 被拦（403/429）冷却 60s 跳过。
 */
@Composable
fun LxSourcesPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember { LxSourceManager.get(context) }
    val scripts by manager.scripts.collectAsState()
    // 内置音源/通道开关与设置页共用同一 Store：settingsVersion 变化即重读
    val settingsVer by vm.store.settingsVersion.collectAsState()
    var probes by remember { mutableStateOf<List<SourceHealth.Probe>>(emptyList()) }
    var probing by remember { mutableStateOf(false) }
    var retryingProbe by remember { mutableStateOf<String?>(null) }

    fun runProbes() {
        if (probing) return
        probing = true
        scope.launch {
            try {
                probes = SourceHealth.probeAll(context, vm.store)
            } catch (e: Exception) {
                vm.toast(e.message ?: "检测失败")
            } finally {
                probing = false
            }
        }
    }

    // 已启用但还没声明子源的脚本（刚导入/旧版本遗留）：进页自动
    // 初始化一次，子源平台随即列在脚本卡下并进入搜索筛选。
    // 旧逻辑导入后不初始化，sources 恒空，用户看不到任何子源平台。
    val autoInitTried = remember { mutableSetOf<String>() }
    LaunchedEffect(scripts) {
        scripts.filter {
            it.enabled && it.sources.isEmpty() && it.id !in autoInitTried
        }.forEach { record ->
            autoInitTried.add(record.id)
            manager.initQuiet(record.id)
        }
    }

    var pending by remember { mutableStateOf<PendingImport?>(null) }
    var showPaste by remember { mutableStateOf(false) }
    var showUrl by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var testingId by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<LxScriptRecord?>(null) }

    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                val (name, text) = withContext(Dispatchers.IO) {
                    readScriptFile(context, uri)
                }
                pending = PendingImport(text, "文件 · $name", name.removeSuffix(".js"))
            } catch (e: Exception) {
                vm.toast(e.message ?: "读取脚本失败")
            } finally {
                busy = false
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "音源管理")
            val enabledPlatforms = Store.PLATFORM_SOURCES
                .count { vm.store.isSourceEnabled(it) }
            val enabledChannels = Store.PARSE_CHANNELS
                .count { vm.store.isChannelEnabled(it) }
            val enabledScripts = scripts.count { it.enabled }
            Text(
                "这里统一管理全部音源：上方是 App 自带的内置平台与解析通道" +
                    "（与设置页同一开关，改一处两边同步），下方是导入的 LX 自定义脚本。" +
                    "当前内置平台 $enabledPlatforms/${Store.PLATFORM_SOURCES.size} 已启用 · " +
                    "解析通道 $enabledChannels/${Store.PARSE_CHANNELS.size} 已启用 · " +
                    "LX 脚本 $enabledScripts/${scripts.size} 已启用。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "播放取链顺序：LX 自定义音源（启用时最高）→ 本地 Go/自有服务器 → " +
                    "Meting → GD → 跨源匹配兜底；通道会按成功率与延迟动态调序，" +
                    "被拦的自动冷却跳过，失败自动换下一个。",
                style = FlymeType.caption, color = c.ink2,
            )
        }
        item {
            SectionTitle("内置音源 · 平台")
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                ) {
                    Text(
                        "「全部」搜索按 网易云 → QQ → Joox → 酷狗 → 酷我 → 咪咕 → " +
                            "汽水 → B站 → 5sing 排序合并，同名同歌手去重保留靠前一条；" +
                            "本地文件不参与网络排序、直接播放。关掉的音源不参与搜索、" +
                            "推荐与跨源回落，搜索页筛选同步隐藏；已收藏歌曲仍可播放。" +
                            "酷狗、酷我、咪咕、汽水实测直链不稳定或只有试听片段，默认关闭。" +
                            "至少保留一个开启。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                val sourceDescs = mapOf(
                    "netease" to "搜索、歌单、排行榜与推荐；官方搜索，本地/Meting/GD 取链",
                    "qq" to "搜索与歌词走 QQ 官方，播放经本地/Meting 或跨源匹配",
                    "joox" to "海外曲库，GD/本地解析，跨源兜底常用",
                    "kugou" to "无账号直链不稳定，仅本地 Go/自有服务器解析",
                    "kuwo" to "直链接口异常，仅本地 Go/自有服务器解析",
                    "migu" to "搜索与歌词不稳，仅本地 Go/自有服务器解析",
                    "soda" to "多为试听片段，仅本地 Go/自有服务器解析",
                    "bilibili" to "B站音频，仅本地 Go/自有服务器解析",
                    "fivesing" to "翻唱曲库，仅本地 Go/自有服务器解析",
                    "local" to "手机本地音乐文件，直接播放、不走网络通道",
                )
                Store.PLATFORM_SOURCES.forEachIndexed { index, src ->
                    val enabled = vm.store.isSourceEnabled(src)
                    val status = when {
                        enabled && src in Store.DEFAULT_DISABLED_SOURCES ->
                            "已启用（默认关闭）"
                        enabled -> "已启用"
                        src in Store.DEFAULT_DISABLED_SOURCES -> "默认关闭"
                        else -> "已关闭"
                    }
                    val rank = if (src == "local") "本地直放"
                    else "全部搜索第 ${index + 1} 位"
                    SourceToggleRow(
                        title = Track.SOURCE_LABELS[src] ?: src,
                        desc = "$status · $rank · ${sourceDescs[src] ?: ""}",
                        checked = enabled,
                        settingsVer = settingsVer,
                    ) { on ->
                        if (!vm.store.setSourceEnabled(src, on)) {
                            vm.toast("至少保留一个音源开启")
                            false
                        } else true
                    }
                }
            }
        }
        item {
            SectionTitle("内置音源 · 解析通道")
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                ) {
                    Text(
                        "播放直链：LX → 本地 Go/自有服务器 → Meting → GD → 跨源兜底；" +
                            "搜索：本地 Go/自有服务器 → 官方（自带封面、提前）→ Meting → GD。" +
                            "实际顺序按各通道成功率与延迟动态调整，基础顺序只作冷启动参考，" +
                            "被拦（403/429）冷却 60 秒自动跳过。至少保留一个可开关通道。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                BuiltinInfoRow(
                    title = "LX 自定义音源",
                    desc = "最高优先级 · 播放直链/歌词/封面先问启用的脚本，失败回落内置通道；" +
                        "开关与排序在下方「自定义音源」区管理",
                    trailing = if (scripts.any { it.enabled }) {
                        "已启用 ${scripts.count { it.enabled }} 个"
                    } else "未启用",
                )
                val channelRows = listOf(
                    Triple(
                        "go", "本地 Go / 自有服务器",
                        "内置通道第 1 位 · 内嵌多平台解析，酷狗/酷我/咪咕/汽水/B站/5sing 靠它；" +
                            "在设置页填了自有服务器地址则改走远程",
                    ),
                    Triple(
                        "meting", "Meting 聚合解析",
                        "内置通道第 2 位 · 网易云/QQ 直链与歌词，支持无损 FLAC",
                    ),
                    Triple(
                        "gd", "GD 聚合解析",
                        "内置通道第 3 位 · 网易云/Joox 搜索、直链与歌词",
                    ),
                )
                channelRows.forEach { (key, title, desc) ->
                    val enabled = vm.store.isChannelEnabled(key)
                    SourceToggleRow(
                        title = title,
                        desc = "${if (enabled) "已启用" else "已关闭"} · $desc",
                        checked = enabled,
                        settingsVer = settingsVer,
                    ) { on ->
                        if (!vm.store.setChannelEnabled(key, on)) {
                            vm.toast("至少保留一个解析通道开启")
                            false
                        } else true
                    }
                }
                BuiltinInfoRow(
                    title = "网易云 / QQ 官方接口",
                    desc = "始终开启（无开关）· 搜索时提前与 Meting 同档竞争（自带封面），" +
                        "QQ 歌词参与排序；播放直链不走官方",
                    trailing = "已启用",
                )
                BuiltinInfoRow(
                    title = "跨源匹配兜底",
                    desc = "始终开启（无开关）· 本源全部通道失败后，按歌名+歌手去" +
                        "其它已启用音源找同一首歌",
                    trailing = "已启用",
                )
            }
        }
        item {
            SectionTitle(
                "通道健康检测",
                action = if (probing) "检测中…" else "开始检测",
            ) { runProbes() }
            FlymeCard(Modifier.fillMaxWidth()) {
                if (probes.isEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (probing) {
                            CircularProgressIndicator(Modifier.size(20.dp))
                            Spacer(Modifier.width(12.dp))
                        }
                        Text(
                            if (probing) "正在逐个检测音源通道…"
                            else "点「开始检测」逐个真实请求：本地 Go、自有服务器、" +
                                "Meting、GD、网易云官方、QQ 官方，显示状态、延迟与" +
                                "被拦原因。只做诊断，不改任何配置。",
                            style = FlymeType.caption, color = c.ink2,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    // 检测结果与开关的对应关系：关掉的通道也会被探到，仅作诊断
                    val probeChannelKeys = mapOf(
                        "本地 Go 服务" to "go", "自有音乐服务器" to "go",
                        "Meting 备用" to "meting", "GD 接口" to "gd",
                    )
                    probes.forEach { probe ->
                        val (dotColor, statusText) = when (probe.status) {
                            SourceHealth.Status.OK -> c.emerald to "正常"
                            SourceHealth.Status.WARN -> c.warn to "异常"
                            SourceHealth.Status.BLOCKED -> c.warn to "被拦"
                            SourceHealth.Status.ERROR -> c.warn to "连不上"
                            SourceHealth.Status.NOT_CONFIGURED -> c.ink3 to "未配置"
                        }
                        val switchKey = probeChannelKeys[probe.channel]
                        val switchOff = switchKey != null &&
                            !vm.store.isChannelEnabled(switchKey)
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(10.dp).clip(CircleShape)
                                    .background(dotColor),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        probe.channel, style = FlymeType.cardTitle,
                                        fontWeight = FontWeight.SemiBold, color = c.ink,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "$statusText · ${probe.latencyMs}ms" +
                                            if (switchOff) " · 开关已关闭" else "",
                                        style = FlymeType.caption, color = dotColor,
                                    )
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    probe.detail, style = FlymeType.caption, color = c.ink2,
                                )
                            }
                            TextButton(
                                enabled = retryingProbe == null && !probing,
                                onClick = {
                                    retryingProbe = probe.channel
                                    scope.launch {
                                        try {
                                            val fresh = SourceHealth.probeOne(
                                                context, vm.store, probe.channel,
                                            )
                                            probes = probes.map {
                                                if (it.channel == probe.channel) fresh else it
                                            }
                                        } catch (e: Exception) {
                                            vm.toast(e.message ?: "检测失败")
                                        } finally {
                                            retryingProbe = null
                                        }
                                    }
                                },
                            ) {
                                Text(
                                    if (retryingProbe == probe.channel) "检测中" else "重试",
                                )
                            }
                        }
                    }
                }
            }
        }
        item {
            SectionTitle("自定义音源（LX 脚本）")
            Text(
                "导入 LX Music 格式的 .js 音源脚本，兼容 lx.request / inited / " +
                    "musicUrl / lyric / pic 协议。导入并启用后会自动初始化，" +
                    "脚本声明的子源平台（网易云/QQ/酷狗/酷我/咪咕等）会列在脚本卡下" +
                    "逐个开关，并出现在搜索页筛选里（LX·平台名）：按该平台搜歌、" +
                    "播放走脚本取链。启用的脚本优先级最高、按健康度取链，" +
                    "失败自动回落上方内置通道。App 不内置任何第三方脚本，" +
                    "请只导入你信任来源的脚本。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
        }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.Description, "从文件导入", "选择 .js 音源脚本文件") {
                    if (!busy) fileLauncher.launch(arrayOf("*/*"))
                }
                EntryRow(Icons.Outlined.ContentPaste, "粘贴脚本导入", "把脚本全文粘贴进来") {
                    showPaste = true
                }
                EntryRow(Icons.Outlined.Link, "从 URL 下载导入", "下载后先确认内容再导入") {
                    showUrl = true
                }
                EntryRow(
                    Icons.Outlined.Code, "导入协议示例（模拟）",
                    "自写最小示例，仅验证协议，返回模拟数据、默认不启用",
                ) {
                    val sample = manager.sampleScript()
                    if (sample.isBlank()) {
                        vm.toast("示例脚本缺失")
                    } else {
                        pending = PendingImport(
                            sample, "内置示例（自写）", "LX 协议示例（模拟）",
                            defaultEnabled = false,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        if (scripts.isEmpty()) {
            item {
                EmptyCard(
                    "还没有自定义音源",
                    "导入 LX 脚本后，这里会显示它声明的平台、音质与健康状态。",
                )
                Spacer(Modifier.height(16.dp))
            }
        } else {
            item { SectionTitle("已导入（${scripts.size}）") }
            items(scripts, key = { it.id }) { record ->
                LxScriptCard(
                    record = record,
                    expanded = expandedId == record.id,
                    testing = testingId == record.id,
                    logs = if (expandedId == record.id) manager.logsOf(record.id)
                    else emptyList(),
                    onToggleExpand = {
                        expandedId = if (expandedId == record.id) null else record.id
                    },
                    onEnabledChange = { on ->
                        manager.setEnabled(record.id, on)
                        vm.toast(
                            if (on) "已启用「${record.meta.name}」"
                            else "已禁用「${record.meta.name}」",
                        )
                        if (on && record.sources.isEmpty()) {
                            scope.launch {
                                val sources = manager.initQuiet(record.id)
                                vm.toast(
                                    if (sources.isNullOrEmpty()) {
                                        "「${record.meta.name}」初始化失败，" +
                                            "详情里看最近错误"
                                    } else {
                                        "已声明子源：" +
                                            sources.joinToString("、") { it.name }
                                    },
                                )
                            }
                        }
                    },
                    onSubEnabledChange = { key, on ->
                        manager.setSubEnabled(record.id, key, on)
                    },
                    onTest = {
                        testingId = record.id
                        scope.launch {
                            try {
                                val sources = manager.testInit(record.id)
                                vm.toast(
                                    "初始化成功：声明 ${sources.size} 个音源（" +
                                        sources.joinToString("、") { it.name } + "）",
                                )
                            } catch (e: Exception) {
                                vm.toast(e.message ?: "初始化失败")
                            } finally {
                                testingId = null
                            }
                        }
                    },
                    onMove = { delta -> manager.move(record.id, delta) },
                    onDelete = { deleteTarget = record },
                )
                Spacer(Modifier.height(12.dp))
            }
        }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "权限与隔离说明",
                        style = FlymeType.cardTitle,
                        fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "· 脚本在独立沙箱中运行，不能读取文件、账号、密钥与本地数据；\n" +
                            "· 联网只能通过 lx.request，禁止访问本机与局域网地址，" +
                            "单请求超时与每分钟频率均有限制，实际访问域名记录在脚本详情；\n" +
                            "· 脚本只在你启用且播放/搜索需要时运行，禁用或删除立即销毁；\n" +
                            "· 脚本不参与账号云同步与备份导出，换机需重新导入；\n" +
                            "· 脚本返回的直链/歌词/封面内容由脚本来源负责，" +
                            "请确认其来源合法合规。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
            }
        }
    }

    if (busy) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("处理中") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Spacer(Modifier.width(12.dp))
                    Text("正在读取/下载脚本…")
                }
            },
            confirmButton = {},
        )
    }

    pending?.let { p ->
        ImportConfirmDialog(
            pending = p,
            onDismiss = { pending = null },
            onConfirm = { enabled ->
                pending = null
                try {
                    val (record, updated) = manager.import(
                        p.script, p.origin, p.fallbackName, enabled,
                    )
                    vm.toast(
                        if (updated) "已更新「${record.meta.name}」"
                        else "已导入「${record.meta.name}」" +
                            if (enabled) "并启用" else "（未启用）",
                    )
                    expandedId = record.id
                    // 导入即初始化：子源平台马上列出来并进入搜索筛选，
                    // 不用用户再点「测试初始化」或先播一首歌。
                    if (enabled) {
                        scope.launch {
                            val sources = manager.initQuiet(record.id)
                            vm.toast(
                                if (sources.isNullOrEmpty()) {
                                    "「${record.meta.name}」初始化失败，详情里看最近错误"
                                } else {
                                    "子源平台：" +
                                        sources.joinToString("、") { it.name } +
                                        "（搜索页选 LX·平台名即可搜）"
                                },
                            )
                        }
                    }
                } catch (e: Exception) {
                    vm.toast(e.message ?: "导入失败")
                }
            },
        )
    }

    if (showPaste) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPaste = false },
            title = { Text("粘贴脚本导入") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("把 .js 脚本全文粘贴到这里") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 320.dp),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = text.isNotBlank(),
                    onClick = {
                        showPaste = false
                        pending = PendingImport(text, "粘贴导入", "")
                    },
                ) { Text("下一步确认") }
            },
            dismissButton = {
                TextButton(onClick = { showPaste = false }) { Text("取消") }
            },
        )
    }

    if (showUrl) {
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showUrl = false },
            title = { Text("从 URL 下载导入") },
            text = {
                Column {
                    Text(
                        "下载完成后会先展示脚本信息与域名，确认后才导入，不会自动启用。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        placeholder = { Text("https://…/source.js") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = url.isNotBlank() && !busy,
                    onClick = {
                        val target = url.trim()
                        showUrl = false
                        busy = true
                        scope.launch {
                            try {
                                val text = LxHttp.downloadScript(target)
                                pending = PendingImport(
                                    text, "URL · $target",
                                    target.substringAfterLast('/')
                                        .substringBefore('?').removeSuffix(".js"),
                                )
                            } catch (e: Exception) {
                                vm.toast(e.message ?: "下载失败")
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text("下载并确认") }
            },
            dismissButton = {
                TextButton(onClick = { showUrl = false }) { Text("取消") }
            },
        )
    }

    deleteTarget?.let { record ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除「${record.meta.name}」？") },
            text = { Text("脚本文件与健康记录会一并删除，之后播放不再走这个音源。") },
            confirmButton = {
                TextButton(onClick = {
                    manager.delete(record.id)
                    deleteTarget = null
                    vm.toast("已删除「${record.meta.name}」")
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }
}

/** 无开关的内置通道行（LX/官方/跨源兜底）：名称+说明+状态文字。 */
@Composable
private fun BuiltinInfoRow(title: String, desc: String, trailing: String) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = FlymeType.cardTitle, color = c.ink)
            Text(
                desc, style = FlymeType.caption, color = c.ink2,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(trailing, style = FlymeType.caption, color = c.ink2)
    }
}

@Composable
private fun ImportConfirmDialog(
    pending: PendingImport,
    onDismiss: () -> Unit,
    onConfirm: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    val meta = remember(pending) {
        LxScriptMeta.parse(pending.script, pending.fallbackName.ifBlank { "未命名音源" })
    }
    val hosts = remember(pending) { LxProtocol.staticHosts(pending.script) }
    val sizeKb = pending.script.toByteArray(Charsets.UTF_8).size / 1024
    val sha = remember(pending) { LxProtocol.sha256Hex(pending.script).take(12) }
    var enabled by remember(pending) { mutableStateOf(pending.defaultEnabled) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("确认导入") },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            ) {
                Text(
                    meta.name, style = FlymeType.cardTitle, fontWeight = FontWeight.SemiBold,
                    color = c.ink,
                )
                val sub = listOf(
                    meta.version.takeIf { it.isNotBlank() }?.let { "版本 $it" },
                    meta.author.takeIf { it.isNotBlank() }?.let { "作者 $it" },
                    "${sizeKb}KB", "指纹 $sha",
                ).filterNotNull().joinToString(" · ")
                Text(sub, style = FlymeType.caption, color = c.ink2)
                if (meta.description.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(meta.description, style = FlymeType.caption, color = c.ink2)
                }
                Spacer(Modifier.height(10.dp))
                Text("来源：${pending.origin}", style = FlymeType.caption, color = c.ink2)
                Spacer(Modifier.height(6.dp))
                Text(
                    if (hosts.isEmpty()) {
                        "脚本中未静态出现域名（可能动态拼接，实际访问会记录在详情）"
                    } else {
                        "脚本中出现的域名：\n" + hosts.joinToString("\n") { "· $it" }
                    },
                    style = FlymeType.caption, color = c.ink2,
                )
                if (LxProtocol.hasHttpHost(pending.script)) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "注意：脚本包含 http 明文地址，请求内容可能被网络中间方看到。",
                        style = FlymeType.caption, color = c.ink,
                    )
                }
                if (!LxProtocol.looksLikeLxScript(pending.script)) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "注意：未检测到 LX 协议声明（inited），可能不是 LX 音源脚本，导入后大概率初始化失败。",
                        style = FlymeType.caption, color = c.ink,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "脚本将在沙箱中运行：不能读文件/账号/密钥，联网只能经 lx.request " +
                        "并受域名校验、超时与限流约束。",
                    style = FlymeType.caption, color = c.ink2,
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = enabled, onCheckedChange = { enabled = it })
                    Text("导入后立即启用（优先级最高，失败自动回落）", style = FlymeType.body, color = c.ink)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(enabled) }) { Text("导入") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun LxScriptCard(
    record: LxScriptRecord,
    expanded: Boolean,
    testing: Boolean,
    logs: List<String>,
    onToggleExpand: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onSubEnabledChange: (String, Boolean) -> Unit,
    onTest: () -> Unit,
    onMove: (Int) -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    record.meta.name, style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                Text(
                    lxRecordSubtitle(record),
                    style = FlymeType.caption, color = c.ink2,
                )
            }
            Switch(
                checked = record.enabled,
                modifier = Modifier.a11ySwitch(record.meta.name, record.enabled),
                onCheckedChange = onEnabledChange,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = c.ink,
                    checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                ),
            )
        }
        // 子源平台逐个开关：脚本 inited 声明的每个平台一行，
        // 关掉的平台不进搜索筛选、播放也不走该脚本取链。
        if (record.sources.isNotEmpty()) {
            Text(
                "子源平台（搜索页选 LX·平台名）",
                style = FlymeType.caption, fontWeight = FontWeight.SemiBold, color = c.ink2,
                modifier = Modifier.padding(start = 16.dp, top = 6.dp),
            )
            record.sources.forEach { def ->
                val subOn = record.isSubEnabled(def.key)
                Row(
                    Modifier.fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            def.name, style = FlymeType.body,
                            fontWeight = FontWeight.Medium, color = c.ink,
                        )
                        Text(
                            "${def.key} · 音质 ${def.qualitys.joinToString("/")}" +
                                " · 动作 ${def.actions.joinToString("/")}" +
                                if (!record.enabled) " · 脚本已禁用"
                                else if (!subOn) " · 已关闭"
                                else "",
                            style = FlymeType.micro, color = c.ink2,
                        )
                    }
                    Switch(
                        checked = subOn,
                        modifier = Modifier.a11ySwitch(
                            "${record.meta.name} ${def.name}", subOn,
                        ),
                        onCheckedChange = { on ->
                            onSubEnabledChange(def.key, on)
                        },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = c.ink,
                            checkedThumbColor =
                                if (c.dark) Color(0xFF111114) else Color.White,
                        ),
                    )
                }
            }
        } else if (record.enabled) {
            Text(
                "子源平台尚未初始化（导入/启用后会自动初始化，" +
                    "也可点下方「测试初始化」）",
                style = FlymeType.caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onToggleExpand) {
                Text(if (expanded) "收起详情" else "详情")
            }
            TextButton(onClick = onTest, enabled = !testing) {
                Icon(Icons.Outlined.PlayArrow, null)
                Text(if (testing) "测试中…" else "测试初始化")
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDelete) {
                Icon(Icons.Outlined.DeleteOutline, "删除")
            }
        }
        if (expanded) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                if (record.meta.description.isNotBlank()) {
                    DetailLine("说明", record.meta.description)
                }
                DetailLine("来源", record.origin)
                if (record.meta.homepage.isNotBlank()) {
                    DetailLine("主页", record.meta.homepage)
                }
                DetailLine(
                    "导入时间",
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                        .format(Date(record.installedAt)),
                )
                DetailLine("指纹", record.sha256.take(16) + "…")
                if (record.sources.isNotEmpty()) {
                    DetailLine(
                        "声明音源",
                        record.sources.joinToString("\n") { def ->
                            "${def.key} ${def.name}：动作 ${def.actions.joinToString("/")}，" +
                                "音质 ${def.qualitys.joinToString("/")}"
                        },
                    )
                } else {
                    DetailLine("声明音源", "尚未初始化，点「测试初始化」或播放一次后显示")
                }
                DetailLine(
                    "健康状态",
                    if (record.samples == 0) "暂无调用记录"
                    else "成功率 ${(record.successEwma * 100).toInt()}% · " +
                        "平均延迟 ${record.latencyEwmaMs.toInt()}ms · " +
                        "样本 ${record.samples}" +
                        if (record.inCooldown()) " · 冷却中（连续失败）" else "",
                )
                if (record.lastError.isNotBlank()) {
                    DetailLine("最近错误", record.lastError)
                }
                if (record.updateAlert.isNotBlank()) {
                    DetailLine("脚本更新提示", record.updateAlert)
                }
                DetailLine(
                    "实际访问域名",
                    if (record.recentHosts.isEmpty()) "暂无"
                    else record.recentHosts.joinToString("、"),
                )
                Row(Modifier.padding(top = 6.dp)) {
                    TextButton(onClick = { onMove(-1) }) {
                        Icon(Icons.Outlined.KeyboardArrowUp, null)
                        Text("提高优先级")
                    }
                    TextButton(onClick = { onMove(1) }) {
                        Icon(Icons.Outlined.KeyboardArrowDown, null)
                        Text("降低优先级")
                    }
                }
                if (logs.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "脚本日志（最近 ${logs.size} 条）",
                        style = FlymeType.caption, fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    Text(
                        logs.takeLast(10).joinToString("\n"),
                        style = FlymeType.micro, color = c.ink2,
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    val c = LocalFlyme.current
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            label, style = FlymeType.caption, color = c.ink3,
            modifier = Modifier.width(84.dp),
        )
        Text(value, style = FlymeType.caption, color = c.ink2)
    }
}

private fun lxRecordSubtitle(record: LxScriptRecord): String {
    val parts = mutableListOf<String>()
    if (record.meta.version.isNotBlank()) parts.add("v${record.meta.version}")
    if (record.meta.author.isNotBlank()) parts.add(record.meta.author)
    parts.add(if (record.enabled) "已启用" else "已禁用")
    if (record.samples > 0) {
        parts.add("成功率 ${(record.successEwma * 100).toInt()}%")
    }
    if (record.inCooldown()) parts.add("冷却中")
    return parts.joinToString(" · ")
}

private fun readScriptFile(
    context: android.content.Context,
    uri: Uri,
): Pair<String, String> {
    var name = uri.lastPathSegment?.substringAfterLast('/') ?: "script.js"
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && cursor.moveToFirst()) {
            cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { name = it }
        }
    }
    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > LxProtocol.MAX_SCRIPT_BYTES) {
                throw IllegalStateException("脚本超过 2MB 上限")
            }
        }
        out.toByteArray()
    } ?: throw IllegalStateException("无法读取所选文件")
    val text = String(bytes, Charsets.UTF_8)
    if (text.isBlank()) throw IllegalStateException("脚本文件为空")
    return name to text
}
