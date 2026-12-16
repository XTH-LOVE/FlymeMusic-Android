package com.xthlove.flymemusic.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.Http
import com.xthlove.flymemusic.data.lastBackupAt
import com.xthlove.flymemusic.player.PlaybackService
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

@Composable
fun SettingSwitch(
    title: String,
    desc: String,
    initial: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    val tint = LocalGlobalTint.current
    var checked by remember(initial) { mutableStateOf(initial) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                color = if (enabled) c.ink else c.ink3,
            )
            Text(desc, fontSize = 13.sp, lineHeight = 17.sp, color = if (enabled) c.ink2 else c.ink3)
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = { checked = it; onChange(it) },
            colors = SwitchDefaults.colors(
                // 全局取色开启时开关轨道也带封面色气（本行开关即实时预览）
                checkedTrackColor = c.accentColor(tint),
                checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
            ),
        )
    }
}

/**
 * 音源/通道开关行：onToggle 返回 false 时拒绝切换（最后一个开启项），
 * 开关状态回弹到原值并由调用方 toast 提示。
 */
@Composable
fun SourceToggleRow(
    title: String,
    desc: String,
    checked: Boolean,
    settingsVer: Int,
    onToggle: (Boolean) -> Boolean,
) {
    val c = LocalFlyme.current
    var state by remember(settingsVer, checked) { mutableStateOf(checked) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
            if (desc.isNotBlank()) {
                Text(desc, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
            }
        }
        Switch(
            checked = state,
            onCheckedChange = { on -> if (onToggle(on)) state = on },
            colors = SwitchDefaults.colors(
                checkedTrackColor = c.ink,
                checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
            ),
        )
    }
}

@Composable
fun SettingsPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    var gapless by remember(settingsVer) { mutableStateOf(vm.store.gapless) }
    var crossfade by remember(settingsVer) { mutableStateOf(vm.store.crossfadeEnabled) }
    var crossfadeSec by remember(settingsVer) { mutableIntStateOf(vm.store.crossfadeSec) }
    var darkMode by remember(settingsVer) { mutableStateOf(vm.store.darkMode) }
    var oledBlack by remember(settingsVer) { mutableStateOf(vm.store.oledBlack) }
    var coverTint by remember(settingsVer) { mutableStateOf(vm.store.dynamicAccent) }
    var aiPersona by remember(settingsVer) { mutableStateOf(vm.store.aiPersona) }
    var quality by remember(settingsVer) { mutableIntStateOf(vm.store.qualityBr) }
    var showApiEdit by remember { mutableStateOf(false) }
    var showGoEdit by remember { mutableStateOf(false) }
    var showSupabaseEdit by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item { SubPageHeader(vm, "设置") }

        item { SectionTitle("外观") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("主题", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                    Spacer(Modifier.height(10.dp))
                    SegmentedControl(
                        listOf("跟随系统", "日升日落", "浅色", "深色"),
                        listOf("system", "solar", "light", "dark")
                            .indexOf(darkMode).coerceAtLeast(0),
                    ) { i ->
                        darkMode = listOf("system", "solar", "light", "dark")[i]
                        vm.store.darkMode = darkMode
                    }
                    if (darkMode == "solar") {
                        val solar = com.xthlove.flymemusic.data.SolarTheme
                            .stateNow(vm.store)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "现在是${solar.phase.label} · 日出 ${solar.sunriseText}" +
                                " · 日落 ${solar.sunsetText}" +
                                if (solar.precise) "（按天气城市）"
                                else "（未设城市，按本地时近似；在天气电台选城市后更准）" +
                                "。清晨暖、午间亮、黄昏橙、夜晚自动深色，" +
                                "与封面取色可同时开。",
                            fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("OLED 纯黑", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                        Text("深色模式下使用纯黑背景，OLED 屏幕更沉浸省电", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                    }
                    Switch(
                        checked = oledBlack,
                        onCheckedChange = { oledBlack = it; vm.store.oledBlack = it },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = c.ink,
                            checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                        ),
                    )
                }
                // 全局封面取色：仅浅色生效，深色下置灰并说明（开关状态保留，切回浅色自动恢复）
                SettingSwitch(
                    "按专辑封面定全局颜色",
                    if (c.dark) "深色模式下不启用，切回浅色后自动生效"
                    else "整个软件随当前封面淡淡晕染：背景、选中态与按钮点缀，切歌平滑过渡",
                    coverTint,
                    enabled = !c.dark,
                ) {
                    coverTint = it
                    vm.store.dynamicAccent = it
                }
            }
        }

        item { SectionTitle("AI 助手") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("助手性格", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                    Spacer(Modifier.height(10.dp))
                    SegmentedControl(
                        listOf("温柔陪伴", "毒舌乐评人", "中二电台"),
                        listOf("gentle", "sharp", "chuuni").indexOf(aiPersona).coerceAtLeast(0),
                    ) { i ->
                        aiPersona = listOf("gentle", "sharp", "chuuni")[i]
                        vm.store.aiPersona = aiPersona
                    }
                }
                EntryRow(Icons.Outlined.AutoAwesome, "打开 AI 助手", "找歌 · 建歌单 · 懂歌词") {
                    vm.navigate(Screen.Ai)
                }
            }
        }
        // AI 陪听电台设置（开关/频率/串场音量/试听）
        item {
            Spacer(Modifier.height(12.dp))
            AiRadioSettingsCard(vm)
        }

        item { SectionTitle("播放") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("无缝播放", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                        Text("提前预加载下一首，无间隔衔接；与淡入淡出互斥，开一个会自动关另一个", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                    }
                    Switch(
                        checked = gapless,
                        onCheckedChange = { gapless = it; vm.player.setGapless(it) },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = c.ink,
                            checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                        ),
                    )
                }
                SettingSwitch("自动播放下一首", "播完当前歌曲后自动续播队列", vm.store.autoplayNext) {
                    vm.store.autoplayNext = it
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("淡入淡出", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                        Text("切歌时淡出当前、淡入下一首；开启后自动关闭无缝播放", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                    }
                    Switch(
                        checked = crossfade,
                        onCheckedChange = { crossfade = it; vm.player.setCrossfade(it) },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = c.ink,
                            checkedThumbColor = if (c.dark) Color(0xFF111114) else Color.White,
                        ),
                    )
                }
                if (crossfade) {
                    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                        Text("淡入淡出时长", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                        Spacer(Modifier.height(10.dp))
                        val secOptions = listOf(2, 4, 6, 8, 12)
                        SegmentedControl(
                            secOptions.map { "${it}秒" },
                            secOptions.indexOf(crossfadeSec).coerceAtLeast(1),
                        ) { i ->
                            crossfadeSec = secOptions[i]
                            vm.player.setCrossfadeSec(crossfadeSec)
                        }
                    }
                }
                SettingSwitch(
                    "响度均衡",
                    "实测每首歌响度后自动增益拉平，减少忽大忽小；新歌约 6 秒后拉平，测过的下次即生效",
                    vm.store.loudnessNorm,
                ) { vm.player.setLoudnessNorm(it) }
                SettingSwitch(
                    "耳机拔出自动暂停",
                    "拔出有线耳机或断开蓝牙音频时自动暂停，避免外放",
                    vm.store.pauseOnNoisy,
                ) { vm.player.setPauseOnNoisy(it) }
                SettingSwitch("歌词渐隐", "远离当前句的歌词降低不透明度", vm.store.lyricBlur) {
                    vm.store.lyricBlur = it
                }
                SettingSwitch(
                    "动态效果",
                    "播放页取色光晕流动、唱片旋转与进度渐变；关闭即减少动态效果（也尊重系统动画缩放设置）",
                    vm.store.ambientMotion,
                ) {
                    vm.store.ambientMotion = it
                    PlaybackService.spectrumEnabled = it && vm.store.beatPulse
                }
                SettingSwitch(
                    "封面节拍律动",
                    "真实分析播放音频的频谱与鼓点，驱动唱片呼吸缩放与光晕；不需要录音权限，暂停自动缓停",
                    vm.store.beatPulse,
                ) {
                    vm.store.beatPulse = it
                    PlaybackService.spectrumEnabled = it && vm.store.ambientMotion
                }
                SettingSwitch("触觉反馈", "切歌、收藏等操作时轻震一下", vm.store.hapticFeedback) {
                    vm.store.hapticFeedback = it
                }
                Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    Text("默认音质", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                    Spacer(Modifier.height(10.dp))
                    val options = listOf(128, 192, 320, 999)
                    SegmentedControl(
                        listOf("128k", "192k", "320k", "无损优先"),
                        options.indexOf(quality).coerceAtLeast(2),
                    ) { i -> quality = options[i]; vm.player.setQuality(quality) }
                }
            }
        }

        item { ExperienceSettingsSection(vm) }
        item { PartySettingsSection(vm) { vm.navigate(Screen.PhotoMusic) } }

        item { SectionTitle("音源") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) {
                    Text("平台音源", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                    Text(
                        "关掉的音源不参与搜索、推荐和跨源回落，搜索页筛选同步隐藏；已收藏的歌曲仍可播放。至少保留一个。",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                }
                val sourceDescs = mapOf(
                    "netease" to "搜索、歌单、排行榜与推荐",
                    "qq" to "搜索与歌词，播放经匹配",
                    "joox" to "海外曲库，跨源兜底常用",
                    "kugou" to "本地服务解析，逐字歌词",
                    "kuwo" to "本地服务解析",
                    "migu" to "本地服务解析",
                    "soda" to "汽水音乐，本地服务解析",
                    "bilibili" to "B站音频，本地服务解析",
                    "fivesing" to "翻唱曲库，本地服务解析",
                    "local" to "手机本地音乐文件",
                )
                com.xthlove.flymemusic.data.Store.PLATFORM_SOURCES.forEach { src ->
                    SourceToggleRow(
                        title = com.xthlove.flymemusic.data.Track.SOURCE_LABELS[src] ?: src,
                        desc = sourceDescs[src] ?: "",
                        checked = vm.store.isSourceEnabled(src),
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
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) {
                    Text("解析通道", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                    Text(
                        "搜索、播放直链与歌词按通道优先级自动回落；关掉的通道不再参与。至少保留一个。",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                    )
                }
                val channelRows = listOf(
                    Triple("go", "本地 Go 服务", "内嵌多平台解析，酷狗/酷我/咪咕等靠它"),
                    Triple("meting", "Meting 接口", "网易/QQ 直链与歌词，支持无损"),
                    Triple("gd", "GD 接口", "网易/Joox 聚合解析"),
                )
                channelRows.forEach { (key, title, desc) ->
                    SourceToggleRow(
                        title = title, desc = desc,
                        checked = vm.store.isChannelEnabled(key),
                        settingsVer = settingsVer,
                    ) { on ->
                        if (!vm.store.setChannelEnabled(key, on)) {
                            vm.toast("至少保留一个解析通道开启")
                            false
                        } else true
                    }
                }
                EntryRow(
                    Icons.Outlined.Dns, "自有音乐服务器",
                    vm.store.goMusicBaseUrl.ifBlank { "本地内嵌服务 · 酷狗/酷我/咪咕/汽水/B站/5sing 已可用，填地址可改走远程服务器" },
                ) {
                    showGoEdit = true
                }
                EntryRow(
                    Icons.Outlined.Groups, "一起听实时同步（Supabase）",
                    com.xthlove.flymemusic.data.SupabaseTogetherConfig.url(vm.store),
                ) { showSupabaseEdit = true }
                EntryRow(Icons.Outlined.Link, "GD 接口地址", vm.store.gdApiBase) {
                    showApiEdit = true
                }
                EntryRow(Icons.Outlined.RestartAlt, "恢复默认接口", "music-api.gdstudio.xyz") {
                    vm.store.gdApiBase = "https://music-api.gdstudio.xyz/api.php"
                    vm.toast("已恢复默认接口")
                }
                EntryRow(
                    Icons.Outlined.GraphicEq, "音源健康自检",
                    "本地 Go / Meting / GD / 官方通道状态与延迟",
                ) {
                    vm.navigate(ContentSourceHealth)
                }
            }
        }

        item { UpdateSettingsSection(vm) }

        item { SectionTitle("系统功能确认") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.AdminPanelSettings, "重置首次使用确认",
                    "定位/悬浮窗/通知/录音等已确认 ${vm.store.systemGateConfirmedCount} 项；" +
                        "重置后各功能首次使用会重新弹说明（系统权限本身不受影响）",
                ) {
                    vm.store.resetSystemGates()
                    vm.toast("已重置，首次使用系统功能时会重新确认")
                }
            }
        }

        item { SectionTitle("数据") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.Storage, "存储管理", "缓存与数据占用") {
                    vm.navigate(Screen.Storage)
                }
            }
        }

        item { SectionTitle("关于") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.Info, "关于 Flyme Music", "版本 0.1.5 · 原生版") {
                    vm.navigate(Screen.About)
                }
                EntryRow(Icons.Outlined.Link, "官方网站", "flyme-music-android.pages.dev") {
                    try {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse(com.xthlove.flymemusic.data.OFFICIAL_SITE),
                            )
                        )
                    } catch (e: Exception) { /* 无浏览器时静默 */ }
                }
                EntryRow(Icons.Outlined.FactCheck, "用户同意书", "首次进入时同意的条款") {
                    vm.navigate(Screen.Consent)
                }
                EntryRow(Icons.Outlined.PrivacyTip, "隐私政策", "数据如何处理与保护") {
                    vm.navigate(Screen.Privacy)
                }
                EntryRow(Icons.Outlined.Description, "用户协议", "服务条款与版权声明") {
                    vm.navigate(Screen.Terms)
                }
                EntryRow(Icons.Outlined.Code, "开源许可", "第三方组件与许可证") {
                    vm.navigate(Screen.Licenses)
                }
                EntryRow(Icons.Outlined.AdminPanelSettings, "权限与数据清单", "权限用途与本地数据管理") {
                    vm.navigate(Screen.PermissionsData)
                }
                EntryRow(Icons.Outlined.HelpOutline, "使用注意事项", "常见问题与排查方法") {
                    vm.navigate(Screen.Faq)
                }
                EntryRow(Icons.Outlined.FavoriteBorder, "致谢与鸣谢", "音源接口与开源项目") {
                    vm.navigate(Screen.Credits)
                }
                EntryRow(
                    Icons.Outlined.SystemUpdate, "检查更新",
                    "当前版本 " + com.xthlove.flymemusic.data.AppUpdate
                        .currentVersion(context),
                ) { UpdateBus.request() }
            }
        }
    }

    if (showApiEdit) {
        TextInputDialog("GD 接口地址", "接口地址", vm.store.gdApiBase,
            onDismiss = { showApiEdit = false }) { v ->
            if (v.isNotBlank()) vm.store.gdApiBase = v.trim()
            showApiEdit = false
        }
    }

    if (showGoEdit) {
        GoMusicDialog(vm) { showGoEdit = false }
    }
    if (showSupabaseEdit) {
        SupabaseTogetherDialog(vm) { showSupabaseEdit = false }
    }
}

/** 自有 go-music-api 服务器配置：地址 + 可选 X-API-Token + 测试连接。 */
@Composable
private fun GoMusicDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val scope = rememberCoroutineScope()
    var baseUrl by remember { mutableStateOf(vm.store.goMusicBaseUrl) }
    var token by remember { mutableStateOf(vm.store.goMusicToken) }
    var testText by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自有音乐服务器") },
        text = {
            Column {
                Text(
                    "填你部署的 go-music-api 地址。配好后搜索/播放/歌词优先走它，" +
                        "失败自动回落现有音源；地址留空保存即停用。",
                    fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = baseUrl, onValueChange = { baseUrl = it },
                    label = { Text("服务器地址") },
                    placeholder = { Text("http://192.168.1.2:8080") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = token, onValueChange = { token = it },
                    label = { Text("X-API-Token（可选）") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = !testing && baseUrl.isNotBlank(),
                        onClick = {
                            testing = true; testText = "正在测试…"
                            scope.launch {
                                testText = try {
                                    vm.goMusic.testConnection(baseUrl, token)
                                } catch (e: Exception) {
                                    "连接失败：${e.message ?: "网络异常"}"
                                }
                                testing = false
                            }
                        },
                    ) { Text("测试连接") }
                    testText?.let {
                        Text(it, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.store.goMusicBaseUrl = baseUrl.trim()
                vm.store.goMusicToken = token.trim()
                vm.toast(
                    if (baseUrl.isBlank()) "已停用自有音乐服务器"
                    else "已保存，搜索/播放将优先走自有服务器"
                )
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
fun StoragePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cacheBytes by remember { mutableLongStateOf(dirSize(context.cacheDir)) }
    var exported by remember { mutableStateOf<String?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use {
                    it.write(
                        com.xthlove.flymemusic.data.PlaylistIO.buildBackup(
                            vm.store,
                            com.xthlove.flymemusic.data.ContentStore.get(context),
                        ).toByteArray()
                    )
                }
                vm.store.lastBackupAt = System.currentTimeMillis()
                vm.toast("备份已导出")
            } catch (e: Exception) { vm.toast("导出失败：${e.message}") }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            try {
                val text = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.readText() ?: ""
                vm.toast(if (vm.store.importJson(text)) "备份已导入" else "备份文件格式不对")
            } catch (e: Exception) { vm.toast("导入失败：${e.message}") }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item { SubPageHeader(vm, "存储管理") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    Text("本机数据", fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                    Spacer(Modifier.height(8.dp))
                    Text("收藏、歌单、历史与设置：${formatBytes(vm.store.storageBytes())}",
                        fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
                    Text("图片与播放缓存：${formatBytes(cacheBytes)}",
                        fontSize = 14.sp, lineHeight = 18.sp, color = c.ink2)
                }
            }
        }
        item { SectionTitle("清理") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.CleaningServices, "清理缓存", "封面与临时文件，不影响收藏") {
                    context.cacheDir.deleteRecursively()
                    cacheBytes = dirSize(context.cacheDir)
                    vm.toast("缓存已清理")
                }
                EntryRow(Icons.Outlined.DeleteOutline, "清空播放历史", "统计数据保留") {
                    vm.store.clearRecents(); vm.toast("播放历史已清空")
                }
            }
        }
        item { SectionTitle("备份") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.Upload, "导出备份", "收藏、歌单、历史与设置 JSON") {
                    vm.launchAfterSystemConfirm(scope, SystemGates.STORAGE_FILES) {
                        exportLauncher.launch("flyme-music-backup.json")
                    }
                }
                EntryRow(
                    Icons.Outlined.Share, "分享备份",
                    "发到网盘、邮箱或微信，换机时导入恢复（不含任何密钥）",
                ) {
                    try {
                        val dir = File(context.cacheDir, "share").apply { mkdirs() }
                        val file = File(dir, "flyme-music-backup.json")
                        file.writeText(
                            com.xthlove.flymemusic.data.PlaylistIO.buildBackup(
                                vm.store,
                                com.xthlove.flymemusic.data.ContentStore.get(context),
                            )
                        )
                        vm.store.lastBackupAt = System.currentTimeMillis()
                        val uri = androidx.core.content.FileProvider.getUriForFile(
                            context, "${context.packageName}.fileprovider", file,
                        )
                        context.startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND).apply {
                                    type = "application/json"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    putExtra(Intent.EXTRA_SUBJECT, "Flyme Music 备份")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                },
                                "分享备份",
                            )
                        )
                    } catch (e: Exception) {
                        vm.toast("分享备份失败：${e.message}")
                    }
                }
                EntryRow(Icons.Outlined.Download, "导入备份", "从 JSON 文件恢复") {
                    vm.launchAfterSystemConfirm(scope, SystemGates.STORAGE_FILES) {
                        importLauncher.launch(arrayOf("application/json", "text/plain"))
                    }
                }
            }
        }
    }
}

fun dirSize(dir: File): Long =
    if (!dir.exists()) 0 else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

fun formatBytes(n: Long): String = when {
    n >= 1_048_576 -> "%.1f MB".format(n / 1_048_576.0)
    n >= 1024 -> "%.1f KB".format(n / 1024.0)
    else -> "$n B"
}


/** 一起听 Supabase Realtime 配置：项目地址 + publishable 公开密钥。 */
@Composable
private fun SupabaseTogetherDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    var url by remember {
        mutableStateOf(com.xthlove.flymemusic.data.SupabaseTogetherConfig.url(vm.store))
    }
    var key by remember {
        mutableStateOf(com.xthlove.flymemusic.data.SupabaseTogetherConfig.key(vm.store))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("一起听实时同步") },
        text = {
            Column {
                Text(
                    "一起听的实时同步走 Supabase Realtime。填你自己的项目地址和 " +
                        "publishable 公开密钥即可；留空保存恢复默认项目。" +
                        "secret 密钥不要填。",
                    fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = url, onValueChange = { url = it },
                    label = { Text("Supabase 项目地址") },
                    placeholder = { Text("https://xxxx.supabase.co") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = key, onValueChange = { key = it },
                    label = { Text("Publishable key") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                com.xthlove.flymemusic.data.SupabaseTogetherConfig.save(vm.store, url, key)
                vm.toast("已保存，下次创建/加入一起听房间生效")
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
