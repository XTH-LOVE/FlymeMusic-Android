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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xthlove.flymemusic.data.Http
import com.xthlove.flymemusic.data.appLanguage
import com.xthlove.flymemusic.data.appLockActive
import com.xthlove.flymemusic.data.guestMode
import com.xthlove.flymemusic.data.lastBackupAt
import com.xthlove.flymemusic.player.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    var checked by remember(initial) { mutableStateOf(initial) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, style = FlymeType.cardTitle,
                color = if (enabled) c.ink else c.ink3,
            )
            Text(
                desc, style = FlymeType.caption,
                color = if (enabled) c.ink2 else c.ink3,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        // 与 FlymeSwitch 同一档配色（点缀色轨道随封面取色、关闭态 inset+发丝边）；
        // FlymeSwitch 无 enabled 参数，本行需禁用态故保留 Switch 本体
        Switch(
            checked = checked,
            modifier = Modifier.a11ySwitch(title, checked),
            enabled = enabled,
            onCheckedChange = { checked = it; onChange(it) },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = c.accentColor(LocalGlobalTint.current),
                checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = c.ink3,
                uncheckedTrackColor = c.inset,
                uncheckedBorderColor = c.hairline,
                disabledCheckedThumbColor = Color.White.copy(alpha = 0.6f),
                disabledCheckedTrackColor = c.inset,
                disabledUncheckedThumbColor = c.ink3.copy(alpha = 0.5f),
                disabledUncheckedTrackColor = c.inset.copy(alpha = 0.6f),
                disabledUncheckedBorderColor = c.hairline,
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
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = FlymeType.cardTitle, color = c.ink)
            if (desc.isNotBlank()) {
                Text(
                    desc, style = FlymeType.caption, color = c.ink2,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        FlymeSwitch(
            checked = state,
            onCheckedChange = { on -> if (onToggle(on)) state = on },
            desc = title,
        )
    }
}

/** 设置卡内分组线：与行文字左缘对齐（16dp），组间才出现，不逐行分隔。 */
@Composable
private fun SettingsGroupDivider() {
    val c = LocalFlyme.current
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            .height(0.5.dp).background(c.hairline),
    )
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
    // 动态配色展示修正（批次 2）：自定义色相要带当前色相、
    // 跟随壁纸要带壁纸 seed，否则色相描述写死/壁纸误报默认主题；
    // 用户主题包靠 FlymeTheme 已同步的注册表解析真名
    val themeStyle = remember(settingsVer) {
        themeStyleById(
            vm.store.themeStyle,
            customHue = vm.store.themeCustomHue,
            wallpaperSeed = if (vm.store.themeStyle == "dsh-wallpaper") {
                wallpaperSeedColor(context)
            } else {
                null
            },
        )
    }
    var oledBlack by remember(settingsVer) { mutableStateOf(vm.store.oledBlack) }
    var coverTint by remember(settingsVer) { mutableStateOf(vm.store.dynamicAccent) }
    var aiPersona by remember(settingsVer) { mutableStateOf(vm.store.aiPersona) }
    var quality by remember(settingsVer) { mutableIntStateOf(vm.store.qualityBr) }
    var showApiEdit by remember { mutableStateOf(false) }
    var showGoEdit by remember { mutableStateOf(false) }
    var showSupabaseEdit by remember { mutableStateOf(false) }
    // 设置页搜索（0.3.0 D 批）：分区 + 关键行级过滤
    var settingsQuery by remember { mutableStateOf("") }
    // 功能搜索点设置行进来：按种子词行级过滤，消费后清空防重进残留
    val settingsSeed by vm.settingsSeed.collectAsState()
    LaunchedEffect(settingsSeed) {
        settingsSeed?.let {
            settingsQuery = it
            vm.settingsSeed.value = null
        }
    }
    val indexResults = remember(settingsQuery) {
        searchSettingsIndex(settingsQuery).take(12)
    }
    var showFeatureSearch by remember { mutableStateOf(false) }
    // 访客模式隐藏账号区（入口隐藏 + navigate 守卫双层）
    val guestMode = remember(settingsVer) { vm.store.guestMode }
    fun hit(vararg words: String): Boolean {
        val q = settingsQuery.trim().lowercase()
        if (q.isBlank()) return true
        val haystack = words.joinToString(" ").lowercase()
        return q.split(' ').filter { it.isNotBlank() }
            .all { haystack.contains(it) }
    }
    val anyHit = indexResults.isNotEmpty() || hit(
        "外观 主题 深色 浅色 日升日落 oled 纯黑 封面取色 ai 助手 性格 " +
            "陪听 电台 播放 无缝 自动播放 淡入淡出 响度 耳机 歌词 动态 " +
            "节拍 触觉 音质 音源 平台 通道 服务器 接口 一起听 supabase " +
            "账号 登录 同步 云端 邮箱 验证码 昵称 头像 退出 " +
            "更新 系统功能 确认 数据 存储 缓存 下载 离线 本地 关于 " +
            "版本 网站 同意书 隐私 协议 许可 权限 致谢 检查更新 " +
            "语言 english 繁体 应用锁 pin 生物识别 访客 隐私歌单 " +
            "体验 派对 照片 均衡 氛围 串场 健康 升级 颜色 续播 外放 蓝牙 光晕 唱片 动画 频谱 鼓点 震动 " +
            "音质引擎 float 浮点 声场 宽度 耳机均衡",
    )

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(
                vm,
                androidx.compose.ui.res.stringResource(
                    com.xthlove.flymemusic.R.string.settings_title,
                ),
            ) {
                GlassCircleButton(Icons.Outlined.Apps, "搜索全部功能") {
                    showFeatureSearch = true
                }
            }
            Row(
                Modifier.fillMaxWidth().height(48.dp).glass(999)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.Search, null, tint = c.ink3,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (settingsQuery.isEmpty()) {
                        Text(
                            "搜索设置，如：音质、深色、音源",
                            style = FlymeType.body,
                            color = c.ink3,
                        )
                    }
                    BasicTextField(
                        value = settingsQuery,
                        onValueChange = { settingsQuery = it },
                        singleLine = true,
                        textStyle = FlymeType.body.copy(color = c.ink),
                        cursorBrush = SolidColor(c.ink),
                        modifier = Modifier.fillMaxWidth().semantics {
                            contentDescription = "搜索设置"
                        },
                    )
                }
                if (settingsQuery.isNotEmpty()) {
                    Box(
                        Modifier.size(48.dp)
                            .flymeClickable("清空搜索") { settingsQuery = "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Outlined.Close, null, tint = c.ink3,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        if (settingsQuery.isNotBlank() && indexResults.isNotEmpty()) {
            item {
                SectionTitle("搜索结果")
                FlymeCard(Modifier.fillMaxWidth()) {
                    indexResults.forEachIndexed { i, entry ->
                        if (i > 0) EntryDivider()
                        Row(
                            Modifier.fillMaxWidth()
                                .flymeClickable(
                                    "${entry.title}，设置 · ${entry.section}",
                                ) {
                                    val target = entry.screen
                                    if (target != null) vm.navigate(target)
                                    else settingsQuery = entry.filterQuery
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.title, style = FlymeType.cardTitle, color = c.ink,
                                )
                                Text(
                                    "设置 · ${entry.section}", style = FlymeType.caption, color = c.ink2,
                                )
                            }
                            FlymeChevron()
                        }
                    }
                }
            }
        }
        if (!anyHit) {
            item {
                EmptyState(
                    "没有这个设置",
                    "换个说法试试，如「音质」「深色」「音源」；" +
                        "找功能可以点右上角搜索全部功能。",
                    icon = Icons.Outlined.Search,
                    action = "搜索全部功能",
                ) { showFeatureSearch = true }
            }
        }

        if (!guestMode &&
            hit("账号 登录 同步 云端 邮箱 验证码 昵称 头像 退出")
        ) item { SectionTitle(androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.settings_account)) }
        if (!guestMode &&
            hit("账号 登录 同步 云端 邮箱 验证码 昵称 头像 退出")
        ) item {
            AccountEntryCard(vm)
        }

        if (hit("外观 主题 深色 浅色 日升日落 oled 纯黑 封面取色 颜色")) item { SectionTitle(androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.settings_appearance)) }
        if (hit("外观 主题 深色 浅色 日升日落 oled 纯黑 封面取色 颜色")) item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth()
                        .flymeClickable("主题风格，当前${themeStyle.name}") {
                            vm.navigate(Screen.ThemeStyles)
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("主题风格", style = FlymeType.cardTitle, color = c.ink)
                        Text(
                            "${themeStyle.name} · ${themeStyle.desc}",
                            style = FlymeType.caption, color = c.ink2,
                        )
                    }
                    // 当前主题三色点（强调/辅色/点缀）
                    listOf(c.emerald, c.accent2, c.accent3).forEach { dot ->
                        Box(
                            Modifier.padding(start = 6.dp).size(10.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .background(dot),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    FlymeChevron()
                }
                EntryDivider()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("明暗模式", style = FlymeType.cardTitle, color = c.ink)
                    if (themeStyle.forcedDark) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "当前主题为强制深色，明暗模式与日升日落暂不生效，" +
                                "切回其他主题后自动恢复；OLED 纯黑仍可叠加。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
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
                            style = FlymeType.caption, color = c.ink2,
                        )
                    }
                }
                SettingsGroupDivider()
                SettingSwitch(
                    "OLED 纯黑",
                    "深色模式下使用纯黑背景，OLED 屏幕更沉浸省电",
                    oledBlack,
                ) { oledBlack = it; vm.store.oledBlack = it }
                // 全局封面取色：只在默认空气大圆角浅色全站晕染；深色/其他主题
                // 置灰并说明，开关状态保留，切回后自动恢复。其他主题下
                // 封面色仍留在播放页与迷你播放器进度环，不覆盖主题底色。
                SettingSwitch(
                    "按专辑封面定全局颜色",
                    when {
                        themeStyle.id != com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID ->
                            "当前主题不启用全站晕染，封面色只留在播放页与迷你进度环；切回默认空气大圆角后自动生效"
                        c.dark -> "深色模式下不启用，切回浅色后自动生效"
                        else -> "整个软件随当前封面淡淡晕染：背景、选中态与按钮点缀，切歌平滑过渡"
                    },
                    coverTint,
                    enabled = themeStyle.id == com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID && !c.dark,
                ) {
                    coverTint = it
                    vm.store.dynamicAccent = it
                }
            }
        }

        if (hit("ai 助手 性格 陪听 电台 串场 频率 音量")) item { SectionTitle("AI 助手") }
        if (hit("ai 助手 性格 陪听 电台 串场 频率 音量")) item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("助手性格", style = FlymeType.cardTitle, color = c.ink)
                    Spacer(Modifier.height(12.dp))
                    SegmentedControl(
                        listOf("温柔陪伴", "毒舌乐评人", "中二电台"),
                        listOf("gentle", "sharp", "chuuni").indexOf(aiPersona).coerceAtLeast(0),
                    ) { i ->
                        aiPersona = listOf("gentle", "sharp", "chuuni")[i]
                        vm.store.aiPersona = aiPersona
                    }
                }
                EntryDivider()
                EntryRow(Icons.Outlined.AutoAwesome, "打开 AI 助手", "找歌 · 建歌单 · 懂歌词") {
                    vm.navigate(Screen.Ai)
                }
            }
        }
        // AI 陪听电台设置（开关/频率/串场音量/试听）
        if (hit("ai 助手 性格 陪听 电台 串场 频率 音量")) item {
            Spacer(Modifier.height(12.dp))
            AiRadioSettingsCard(vm)
        }

        if (hit("播放 无缝 自动播放 淡入淡出 响度 耳机 歌词渐隐 动态 节拍 触觉 音质 开屏音效")) item { SectionTitle(androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.settings_playback)) }
        if (hit("播放 无缝 自动播放 淡入淡出 响度 耳机 歌词渐隐 动态 节拍 触觉 音质 开屏音效")) item {
            FlymeCard(Modifier.fillMaxWidth()) {
                SettingSwitch(
                    "无缝播放",
                    "提前预加载下一首，无间隔衔接；与淡入淡出互斥，开一个会自动关另一个",
                    gapless,
                ) { gapless = it; vm.player.setGapless(it) }
                if (hit("自动播放 下一首 续播")) SettingSwitch("自动播放下一首", "播完当前歌曲后自动续播队列", vm.store.autoplayNext) {
                    vm.store.autoplayNext = it
                }
                SettingSwitch(
                    "淡入淡出",
                    "切歌时淡出当前、淡入下一首；开启后自动关闭无缝播放",
                    crossfade,
                ) { crossfade = it; vm.player.setCrossfade(it) }
                if (crossfade) {
                    Column(
                        Modifier.padding(horizontal = 16.dp)
                            .padding(bottom = 12.dp),
                    ) {
                        Text("淡入淡出时长", style = FlymeType.cardTitle, color = c.ink)
                        Spacer(Modifier.height(12.dp))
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
                SettingsGroupDivider()
                if (hit("响度 均衡 音量")) SettingSwitch(
                    "响度均衡",
                    "实测每首歌响度后自动增益拉平，减少忽大忽小；新歌约 6 秒后拉平，测过的下次即生效",
                    vm.store.loudnessNorm,
                ) { vm.player.setLoudnessNorm(it) }
                if (hit("耳机 拔出 暂停 外放 蓝牙")) SettingSwitch(
                    "耳机拔出自动暂停",
                    "拔出有线耳机或断开蓝牙音频时自动暂停，避免外放",
                    vm.store.pauseOnNoisy,
                ) { vm.player.setPauseOnNoisy(it) }
                SettingsGroupDivider()
                if (hit("歌词渐隐 歌词 渐隐")) SettingSwitch("歌词景深虚化", "默认关；开启后远离当前句的歌词模糊渐隐", vm.store.lyricBlur) {
                    vm.store.lyricBlur = it
                }
                if (hit("动态 效果 光晕 唱片 动画")) SettingSwitch(
                    "动态效果",
                    "播放页取色光晕流动、唱片旋转与进度渐变；关闭即减少动态效果（也尊重系统动画缩放设置）",
                    vm.store.ambientMotion,
                ) {
                    vm.store.ambientMotion = it
                    PlaybackService.spectrumEnabled = it && vm.store.beatPulse
                }
                if (hit("动效 强度 拉满 克制 关闭 动画幅度")) {
                    var intensity by remember { mutableIntStateOf(vm.store.motionIntensity) }
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text("动效强度", style = FlymeType.cardTitle, color = c.ink)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "拉满：全部动效完整呈现；克制：幅度减小、装饰循环停；" +
                                "关闭：界面直接落位。也尊重系统减少动态设置。",
                            style = FlymeType.caption, color = c.ink2,
                        )
                        Spacer(Modifier.height(12.dp))
                        SegmentedControl(
                            listOf("关闭", "克制", "拉满"),
                            intensity.coerceIn(0, 2),
                        ) { i -> intensity = i; vm.store.motionIntensity = i }
                    }
                }
                if (hit("开屏音效 开屏 音效 启动 声音")) SettingSwitch(
                    "开屏音效",
                    "打开应用时播放开屏音效，跟随铃声音量，静音或振动时不响",
                    vm.store.splashSound,
                ) {
                    vm.store.splashSound = it
                }
                if (hit("开屏震动 开屏 震动 启动 触觉")) SettingSwitch(
                    "开屏震动",
                    "开屏图标三次落地时轻震，越蹦越轻；跟随系统触觉反馈设置，动效强度关闭时不震",
                    vm.store.splashHaptic,
                ) {
                    vm.store.splashHaptic = it
                }
                if (hit("封面 节拍 律动 频谱 鼓点")) SettingSwitch(
                    "封面节拍律动",
                    "真实分析播放音频的频谱与鼓点，驱动唱片呼吸缩放与光晕；不需要录音权限，暂停自动缓停",
                    vm.store.beatPulse,
                ) {
                    vm.store.beatPulse = it
                    PlaybackService.spectrumEnabled = it && vm.store.ambientMotion
                }
                if (hit("触觉 震动 反馈")) SettingSwitch("触觉反馈", "切歌、收藏等操作时轻震一下", vm.store.hapticFeedback) {
                    vm.store.hapticFeedback = it
                }
                SettingsGroupDivider()
                Column(
                    Modifier.padding(horizontal = 16.dp)
                        .padding(top = 12.dp, bottom = 16.dp),
                ) {
                    Text("默认音质", style = FlymeType.cardTitle, color = c.ink)
                    Spacer(Modifier.height(12.dp))
                    val options = listOf(128, 192, 320, 999)
                    SegmentedControl(
                        listOf("128k", "192k", "320k", "无损优先"),
                        options.indexOf(quality).coerceAtLeast(2),
                    ) { i -> quality = options[i]; vm.player.setQuality(quality) }
                }
            }
        }

        if (hit("体验 音效 automix 串烧 节拍对齐 人声 环境音 悬浮窗 桌面歌词")) item { ExperienceSettingsSection(vm) }
        if (hit("离线语音 语音模型 识别 sensevoice zipformer vad 断句 朗读 语速 语音点歌")) item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.RecordVoiceOver, "离线语音模型",
                    "下载后断网也能语音点歌/搜索 · 模型管理与试说",
                ) { vm.navigate(VoiceModels) }
                EntryRow(
                    Icons.Outlined.SportsEsports, "试说与说歌名挑战",
                    "边说边出字演示 · 说对歌名直接播放",
                ) { vm.navigate(VoicePlay) }
            }
            Spacer(Modifier.height(14.dp))
        }
        if (hit("音质引擎 float 浮点 24bit 高精度 声场 宽度 耳机均衡 耳机 均衡 记忆 eq")) item { AudioEngineSettingsSection(vm) }
        if (hit("玩法 互动 照片配乐 弹幕 闪光灯 摇一摇 耳机多击 派对")) item { PartySettingsSection(vm) { vm.navigate(Screen.PhotoMusic) } }

        if (hit("音源 平台 通道 服务器 接口 gd meting 一起听 supabase 健康 通道地址 恢复默认 解析 自定义 lx 脚本 插件")) item { SectionTitle(androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.settings_sources)) }
        if (hit("音源 平台 通道 服务器 接口 gd meting 一起听 supabase 健康 通道地址 恢复默认 解析 自定义 lx 脚本 插件")) item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) {
                    Text("平台音源", style = FlymeType.cardTitle, color = c.ink)
                    Text(
                        "关掉的音源不参与搜索、推荐和跨源回落，搜索页筛选同步隐藏；已收藏的歌曲仍可播放。至少保留一个。" +
                            "酷狗、酷我、咪咕、汽水实测直链不稳定或只有试听片段，默认关闭，需要可自行开启。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                val sourceDescs = mapOf(
                    "netease" to "搜索、歌单、排行榜与推荐",
                    "qq" to "搜索与歌词，播放经匹配",
                    "joox" to "海外曲库，跨源兜底常用",
                    "kugou" to "默认关：无账号直链不稳定，开启后本地服务解析",
                    "kuwo" to "默认关：直链接口异常，开启后本地服务解析",
                    "migu" to "默认关：搜索与歌词不稳，开启后本地服务解析",
                    "soda" to "默认关：多为试听片段，开启后本地服务解析",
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
        if (hit("音源 平台 通道 服务器 接口 gd meting 一起听 supabase 健康 通道地址 恢复默认 解析 自定义 lx 脚本 插件")) item {
            Spacer(Modifier.height(12.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) {
                    Text("解析通道", style = FlymeType.cardTitle, color = c.ink)
                    Text(
                        "搜索、播放直链与歌词按通道优先级自动回落；关掉的通道不再参与。至少保留一个。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                val channelRows = listOf(
                    Triple("go", "本地解析服务", "内嵌多平台解析，酷狗/酷我/咪咕等靠它"),
                    Triple("meting", "聚合解析通道", "网易/QQ 直链与歌词，支持无损"),
                    Triple("gd", "聚合解析通道（备用）", "网易/Joox 聚合解析"),
                    Triple("altare", "自有后端通道", "搜索/歌词/封面备用，播放链接仍走原通道"),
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
                EntryDivider()
                EntryRow(
                    Icons.Outlined.Dns, "自有音乐服务器",
                    vm.store.goMusicBaseUrl.ifBlank { "本地内嵌服务 · 酷狗/酷我/咪咕/汽水/B站/5sing 已可用，填地址可改走远程服务器" },
                ) {
                    showGoEdit = true
                }
                EntryRow(
                    Icons.Outlined.Groups, "一起听实时同步",
                    "房间播放状态与聊天实时同步给成员",
                ) { showSupabaseEdit = true }
                EntryRow(Icons.Outlined.Link, "聚合解析通道地址", "备用通道的服务地址") {
                    showApiEdit = true
                }
                EntryRow(Icons.Outlined.RestartAlt, "恢复默认接口", "把备用通道地址恢复为默认") {
                    vm.store.gdApiBase = "https://music-api.gdstudio.xyz/api.php"
                    vm.toast("已恢复默认接口")
                }
                EntryDivider()
                EntryRow(
                    Icons.Outlined.GraphicEq, "音源健康自检",
                    "各解析通道状态与延迟",
                ) {
                    vm.navigate(ContentSourceHealth)
                }
                EntryRow(
                    Icons.Outlined.Extension, "音源管理（内置 + LX 脚本）",
                    "内置平台/解析通道开关与健康检测；导入 .js 音源脚本，启用后优先级最高",
                ) {
                    vm.navigate(LxSources)
                }
            }
        }

        if (hit("更新 版本 检查 升级 自动检查 更新源 省流 流量 备份")) item { UpdateSettingsSection(vm) }

        if (hit("系统功能 确认 权限 定位 悬浮窗 通知 录音 麦克风 重置")) item { SectionTitle("系统功能确认") }
        if (hit("系统功能 确认 权限 定位 悬浮窗 通知 录音 麦克风 重置")) item {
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

        if (hit("语言 english 繁体 应用锁 pin 生物识别 访客 隐私歌单 隐私")) {
            item {
                SectionTitle(
                    androidx.compose.ui.res.stringResource(
                        com.xthlove.flymemusic.R.string.settings_language_privacy,
                    ),
                )
            }
        }
        if (hit("语言 english 繁体 应用锁 pin 生物识别 访客 隐私歌单 隐私")) item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.Translate,
                    androidx.compose.ui.res.stringResource(
                        com.xthlove.flymemusic.R.string.language_title,
                    ),
                    "当前 ${vm.store.appLanguage.nativeLabel} · 简体中文 / English / 繁體中文",
                ) { vm.navigate(LanguageScreen) }
                EntryDivider()
                EntryRow(
                    Icons.Outlined.Lock,
                    androidx.compose.ui.res.stringResource(
                        com.xthlove.flymemusic.R.string.privacy_title,
                    ),
                    when {
                        vm.store.guestMode -> "访客模式已开启"
                        vm.store.appLockActive -> "应用锁已开启 · 隐私歌单与访客模式"
                        else -> "PIN/生物识别锁 · 隐私歌单 · 访客模式"
                    },
                ) { vm.navigate(PrivacyLockScreen) }
            }
        }

        if (hit("数据 存储 缓存 下载 离线 本地 备份")) item { SectionTitle(androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.settings_data)) }
        if (hit("数据 存储 缓存 下载 离线 本地 备份")) item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.Storage, "存储管理", "缓存与数据占用") {
                    vm.navigate(Screen.Storage)
                }
                EntryRow(
                    Icons.Outlined.Download, "下载与离线",
                    "下载队列、播放缓存、自动下载收藏",
                ) { vm.navigate(Screen.Downloads) }
                EntryRow(
                    Icons.Outlined.LibraryMusic, "本地音乐",
                    "扫描、导入文件与文件夹、内嵌歌词",
                ) { vm.navigate(Screen.LocalMusic) }
            }
        }

        if (hit("关于 版本 网站 同意书 隐私 协议 许可 权限 致谢 更新")) item { SectionTitle(androidx.compose.ui.res.stringResource(com.xthlove.flymemusic.R.string.settings_about)) }
        if (hit("关于 版本 网站 同意书 隐私 协议 许可 权限 致谢 更新")) item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.Info, "关于 Flyme Music", "版本 ${appVersion(context)} · 原生版") {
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
                EntryDivider()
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
                EntryDivider()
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

    if (showFeatureSearch) {
        FeatureSearchSheet(vm) { showFeatureSearch = false }
    }
    if (showApiEdit) {
        TextInputDialog("聚合解析通道地址", "服务地址", vm.store.gdApiBase,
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
        title = { Text("自有音乐服务器", style = FlymeType.sheetTitle) },
        text = {
            Column {
                Text(
                    "填你部署的音乐解析服务器地址。配好后搜索/播放/歌词优先走它，" +
                        "失败自动回落现有音源；地址留空保存即停用。",
                    style = FlymeType.caption, color = c.ink2,
                )
                Spacer(Modifier.height(12.dp))
                FlymeTextField(
                    value = baseUrl, onValueChange = { baseUrl = it },
                    label = "服务器地址",
                    placeholder = "http://192.168.1.2:8080",
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                // 密码字段 FlymeTextField 不支持掩码，保留 Outlined 但对齐其材质
                OutlinedTextField(
                    value = token, onValueChange = { token = it },
                    label = { Text("访问密钥（可选）", style = FlymeType.caption) },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    textStyle = FlymeType.body.copy(color = c.ink),
                    shape = RoundedCornerShape(FlymeTokens.radiusInner),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = c.ink,
                        unfocusedBorderColor = c.hairline,
                        focusedContainerColor = c.surface,
                        unfocusedContainerColor = c.inset.copy(alpha = 0.55f),
                        focusedLabelColor = c.ink2,
                        unfocusedLabelColor = c.ink2,
                        cursorColor = c.ink,
                    ),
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
                    ) { Text("测试连接", style = FlymeType.label) }
                    testText?.let {
                        Text(it, style = FlymeType.caption, color = c.ink2)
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
            }) { Text("保存", style = FlymeType.label) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", style = FlymeType.label) }
        },
    )
}

@Composable
fun StoragePage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var exported by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        cacheBytes = withContext(Dispatchers.IO) { dirSize(context.cacheDir) }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use {
                            it.write(
                                com.xthlove.flymemusic.data.PlaylistIO.buildBackup(
                                    vm.store,
                                    com.xthlove.flymemusic.data.ContentStore.get(context),
                                ).toByteArray(Charsets.UTF_8)
                            )
                        } ?: throw IllegalStateException("打不开导出文件")
                    }
                    vm.store.lastBackupAt = System.currentTimeMillis()
                    vm.toast("备份已导出")
                } catch (e: Exception) { vm.toast("导出失败：${e.message}") }
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    // 与导入导出页统一走 restoreBackup：先校验后替换，
                    // 敏感配置（更新源/AI 接口/密钥）跳过保留本机值
                    val result = withContext(Dispatchers.IO) {
                        val text = context.contentResolver.openInputStream(uri)
                            ?.use {
                                com.xthlove.flymemusic.data.BoundedIo
                                    .readTextCapped(
                                        it,
                                        com.xthlove.flymemusic.data
                                            .BoundedIo.MAX_BACKUP_CHARS,
                                    )
                            }
                            ?: throw IllegalStateException("读不到文件内容")
                        com.xthlove.flymemusic.data.PlaylistIO.restoreBackup(
                            vm.store,
                            com.xthlove.flymemusic.data.ContentStore.get(context),
                            text,
                        )
                    }
                    vm.toast(result)
                } catch (e: Exception) {
                    vm.toast("导入失败：${e.message ?: "备份文件格式不对"}")
                }
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item { SubPageHeader(vm, "存储管理") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("本机数据", style = FlymeType.cardTitle, color = c.ink)
                    Spacer(Modifier.height(8.dp))
                    Text("收藏、歌单、历史与设置：${formatBytes(vm.store.storageBytes())}",
                        style = FlymeType.caption, color = c.ink2)
                    Text(
                        "图片与播放缓存：${formatBytes(cacheBytes)}",
                        style = FlymeType.caption, color = c.ink2,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
        item { SectionTitle("清理") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.CleaningServices, "清理缓存", "封面与临时文件，不影响收藏") {
                    scope.launch {
                        cacheBytes = withContext(Dispatchers.IO) {
                            context.cacheDir.deleteRecursively()
                            dirSize(context.cacheDir)
                        }
                        vm.toast("缓存已清理")
                    }
                }
                EntryRow(Icons.Outlined.DeleteOutline, "清空播放历史", "统计数据保留") {
                    val snapshot = vm.store.recents.value
                    vm.store.clearRecents()
                    vm.toastWithAction("播放历史已清空", "撤销") {
                        snapshot.asReversed().forEach { vm.store.addRecent(it) }
                    }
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
                    scope.launch {
                      try {
                        val file = withContext(Dispatchers.IO) {
                            val dir = File(context.cacheDir, "share").apply { mkdirs() }
                            File(dir, "flyme-music-backup.json").also { f ->
                                f.writeText(
                                    com.xthlove.flymemusic.data.PlaylistIO.buildBackup(
                                        vm.store,
                                        com.xthlove.flymemusic.data.ContentStore.get(context),
                                    ),
                                    Charsets.UTF_8,
                                )
                            }
                        }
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
        title = { Text("一起听实时同步", style = FlymeType.sheetTitle) },
        text = {
            Column {
                Text(
                    "一起听的实时同步走云端同步服务。填你自己的项目地址和 " +
                        "公开密钥即可；留空保存恢复默认项目。" +
                        "私密密钥不要填。",
                    style = FlymeType.caption, color = c.ink2,
                )
                Spacer(Modifier.height(12.dp))
                FlymeTextField(
                    value = url, onValueChange = { url = it },
                    label = "同步服务项目地址",
                    placeholder = "https://你的项目地址",
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                FlymeTextField(
                    value = key, onValueChange = { key = it },
                    label = "公开密钥",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                com.xthlove.flymemusic.data.SupabaseTogetherConfig.save(vm.store, url, key)
                vm.toast("已保存，下次创建/加入一起听房间生效")
                onDismiss()
            }) { Text("保存", style = FlymeType.label) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", style = FlymeType.label) }
        },
    )
}
