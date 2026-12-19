package com.xthlove.flymemusic.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * 设置搜索索引（数据化，单一来源）：
 * 设置页搜索与全局功能搜索共用这一张表，覆盖设置页全部行项
 * （含通知/悬浮窗/摇一摇等不在首屏的项）与相关子页设置。
 * 新增设置行时在这里登记一行，两个搜索入口自动可达。
 *
 * [filterQuery]：点结果后写入设置页搜索框的词，靠行级过滤把目标行
 * 单独留下（尽量到行）；[screen] 非空时直接跳子页。
 * keywords 含口语/拼音/内部名别名（内部名只作搜索别名，不上屏展示）。
 */
data class SettingsIndexEntry(
    val title: String,
    val section: String,
    val keywords: String,
    val filterQuery: String = title,
    val screen: Screen? = null,
)

val SETTINGS_INDEX: List<SettingsIndexEntry> = listOf(
    // ---- 账号与同步 ----
    SettingsIndexEntry(
        "账号与云同步", "账号与同步",
        "账号 登录 同步 云同步 邮箱 验证码 昵称 头像 退出登录 account login sync",
        screen = Screen.Account,
    ),
    // ---- 外观 ----
    SettingsIndexEntry("主题风格", "外观", "主题 风格 皮肤 换肤 空气大圆角 Apple 雾蓝 黛青 暮紫 松石 琥珀 石墨 纸墨 青瓷 终端 落樱 咖啡馆 theme skin", "主题", Screen.ThemeStyles),
    SettingsIndexEntry("主题工作室", "外观", "主题 工作室 自定义配色 色相 调色 随机配色 theme studio", "主题", Screen.ThemeStudio),
    SettingsIndexEntry("主题包导入", "外观", "主题包 导入 导出 分享 zip 安装 删除 theme pack", "主题", Screen.ThemeStyles),
    SettingsIndexEntry("桌面图标底色", "外观", "桌面图标 图标 底色 换图标 launcher icon", "主题", Screen.ThemeStyles),
    SettingsIndexEntry("明暗模式", "外观", "主题 深色 浅色 日升日落 跟随系统 dark light zhuti 夜间模式", "主题"),
    SettingsIndexEntry("OLED 纯黑", "外观", "oled 纯黑 省电 黑色背景", "OLED"),
    SettingsIndexEntry("按专辑封面定全局颜色", "外观", "封面取色 动态颜色 全局取色 晕染", "封面取色"),
    SettingsIndexEntry(
        "无障碍与简化模式", "外观",
        "无障碍 色盲 红绿 蓝黄 大字体 读屏 talkback 儿童模式 老人模式 简化模式 内容过滤",
        screen = AccessHub,
    ),
    // ---- AI 助手 ----
    SettingsIndexEntry("助手性格", "AI 助手", "ai 性格 温柔 毒舌 中二 人设", "性格"),
    SettingsIndexEntry("AI 陪听电台", "AI 助手", "陪听 串场 电台 语音介绍", "陪听"),
    SettingsIndexEntry("串场频率", "AI 助手", "陪听 频率 多久串场", "陪听"),
    SettingsIndexEntry("串场音量", "AI 助手", "陪听 音量 串场声音", "陪听"),
    // ---- 播放 ----
    SettingsIndexEntry("无缝播放", "播放", "无缝 gapless 不间断 衔接", "无缝"),
    SettingsIndexEntry("自动播放下一首", "播放", "自动播放 续播 下一首 autoplay", "自动播放"),
    SettingsIndexEntry("淡入淡出", "播放", "淡入淡出 crossfade 切歌过渡 时长", "淡入淡出"),
    SettingsIndexEntry("响度均衡", "播放", "响度 音量均衡 忽大忽小 拉平", "响度"),
    SettingsIndexEntry("耳机拔出自动暂停", "播放", "耳机拔出 外放 蓝牙断开 暂停", "耳机"),
    SettingsIndexEntry("歌词景深虚化", "播放", "歌词 景深 虚化 模糊 渐隐 远句", "歌词景深虚化"),
    SettingsIndexEntry("动态效果", "播放", "动态 光晕 唱片旋转 动画 减少动态", "动态"),
    SettingsIndexEntry("动效强度", "播放", "动效 强度 拉满 克制 关闭 动画幅度", "动效强度"),
    SettingsIndexEntry("开屏音效", "播放", "开屏 音效 启动 声音 铃声 splash", "开屏音效"),
    SettingsIndexEntry("开屏震动", "播放", "开屏 震动 启动 触觉 boing splash haptic", "开屏震动"),
    SettingsIndexEntry("封面节拍律动", "播放", "节拍 频谱 鼓点 律动 呼吸", "节拍"),
    SettingsIndexEntry("触觉反馈", "播放", "触觉 震动 反馈 haptic", "触觉"),
    SettingsIndexEntry("默认音质", "播放", "音质 码率 无损 128 192 320 sq hq", "音质"),
    // ---- 音效与体验 ----
    SettingsIndexEntry("AutoMix 无缝串烧", "音效与体验", "automix 串烧 dj 交叉混音", "AutoMix"),
    SettingsIndexEntry("节拍对齐", "音效与体验", "automix 节拍 对齐 bpm", "节拍对齐"),
    SettingsIndexEntry("人声处理", "音效与体验", "人声增强 伴奏削弱 跟唱 消人声", "人声"),
    SettingsIndexEntry("环境音效", "音效与体验", "环境音 雨声 海浪 咖啡馆 氛围音", "环境音"),
    SettingsIndexEntry("桌面歌词与宠物悬浮窗", "音效与体验", "悬浮窗 桌面歌词 宠物 浮窗 overlay 其他应用上层 pet", "悬浮窗"),
    SettingsIndexEntry(
        "悬浮窗样式与宠物", "音效与体验",
        "桌面歌词 宠物 悬浮窗 样式 字号 颜色 锁定 穿透 双击切歌 贴边收起 floating lyric pet",
        screen = Batch5FloatingLyric,
    ),
    SettingsIndexEntry(
        "Wear 伴侣", "音效与体验",
        "wear 手表 伴侣 大按钮 队列 音量 watch",
        screen = Batch5WearCompanion,
    ),
    // ---- 音质引擎 ----
    SettingsIndexEntry("Float 高精度输出", "音质引擎", "float 浮点 24bit 24位 高精度 pcm 输出 位深", "float"),
    SettingsIndexEntry("声场宽度", "音质引擎", "声场 宽度 立体声 加宽 收窄 单声道", "声场"),
    SettingsIndexEntry("耳机均衡记忆", "音质引擎", "耳机 均衡 记忆 eq 分设备 蓝牙耳机 自动切换", "耳机均衡"),
    // ---- 玩法与互动 ----
    SettingsIndexEntry("照片配乐", "玩法与互动", "照片配乐 图片配歌", "照片配乐"),
    SettingsIndexEntry("照片配乐用 AI 判断氛围", "玩法与互动", "照片 ai 氛围 判断", "照片"),
    SettingsIndexEntry("歌词弹幕", "玩法与互动", "弹幕 歌词飘 密度 速度 透明度 字号", "弹幕"),
    SettingsIndexEntry("节拍闪光灯派对", "玩法与互动", "闪光灯 派对 屏幕闪烁 光敏", "闪光灯"),
    SettingsIndexEntry("摇一摇切歌", "玩法与互动", "摇一摇 切歌 灵敏度 shake 晃手机", "摇一摇"),
    SettingsIndexEntry("耳机多击控制", "玩法与互动", "耳机多击 双击 三击 线控 连击", "耳机多击"),
    // ---- 音源 ----
    SettingsIndexEntry("平台音源开关", "音源", "网易云 qq joox 酷狗 酷我 咪咕 汽水 b站 5sing 本地 平台开关", "音源"),
    SettingsIndexEntry("解析通道开关", "音源", "解析通道 gd meting 本地服务 通道开关", "通道"),
    SettingsIndexEntry("自有音乐服务器", "音源", "自有服务器 远程服务器 go-music 地址", "服务器"),
    SettingsIndexEntry("一起听实时同步", "音源", "一起听 同步 supabase 房间同步", "一起听"),
    SettingsIndexEntry("聚合解析通道地址", "音源", "解析地址 gd 接口地址 通道地址", "通道地址"),
    SettingsIndexEntry("恢复默认接口", "音源", "恢复默认 接口 重置通道", "恢复默认"),
    SettingsIndexEntry("音源健康自检", "音源", "健康自检 通道状态 延迟 测速", "健康", ContentSourceHealth),
    SettingsIndexEntry(
        "音源管理（内置 + LX 脚本）", "音源",
        "音源管理 内置音源 自定义音源 lx 脚本 插件 导入 js lxmusic luoxue 自定义源 plugin",
        screen = LxSources,
    ),
    // ---- 更新与流量 ----
    SettingsIndexEntry("检查更新", "更新与流量", "更新 升级 新版本 检查", "更新"),
    SettingsIndexEntry("自动检查更新", "更新与流量", "自动更新 静默检查", "自动检查"),
    SettingsIndexEntry("更新源", "更新与流量", "更新源 github 仓库地址", "更新源"),
    SettingsIndexEntry("省流模式", "更新与流量", "省流 流量 节省 128k", "省流"),
    SettingsIndexEntry("流量统计", "更新与流量", "流量 本月用量 统计", "流量"),
    // ---- 系统功能确认 / 权限 ----
    SettingsIndexEntry("通知权限", "系统功能确认", "通知 通知权限 播放控制 锁屏 提醒 notifications", "通知"),
    SettingsIndexEntry("定位权限", "系统功能确认", "定位 位置 天气城市 足迹 gps", "定位"),
    SettingsIndexEntry("悬浮窗权限", "系统功能确认", "悬浮窗权限 桌面歌词授权 overlay", "悬浮窗"),
    SettingsIndexEntry("麦克风权限", "系统功能确认", "麦克风 录音 识曲 语音 哼唱", "录音"),
    SettingsIndexEntry("重置首次使用确认", "系统功能确认", "重置 确认 重新弹出 权限说明", "重置"),
    SettingsIndexEntry(
        "权限与数据清单", "关于", "权限清单 数据清单 隐私权限",
        screen = Screen.PermissionsData,
    ),
    // ---- 数据 ----
    SettingsIndexEntry("存储管理", "数据", "存储 缓存占用 清理缓存", screen = Screen.Storage),
    SettingsIndexEntry("清理缓存", "数据", "清理缓存 封面缓存 释放空间", screen = Screen.Storage),
    SettingsIndexEntry("清空播放历史", "数据", "清空历史 播放记录删除", screen = Screen.Storage),
    SettingsIndexEntry("导出备份", "数据", "导出备份 备份文件 json", screen = Screen.Storage),
    SettingsIndexEntry("导入备份", "数据", "导入备份 恢复备份 换机", screen = Screen.Storage),
    SettingsIndexEntry("下载与离线", "数据", "下载 离线 播放缓存 自动下载 仅wifi wifi下载", screen = Screen.Downloads),
    SettingsIndexEntry("本地音乐", "数据", "本地音乐 扫描 导入文件夹 设备歌曲", screen = Screen.LocalMusic),
    SettingsIndexEntry(
        "歌手新歌通知", "听歌场景", "歌手提醒 新歌通知 关注歌手提醒",
        screen = SceneArtistAlerts,
    ),
    SettingsIndexEntry(
        "创意工坊", "玩法与互动",
        "工坊 主题投稿 音源投稿 分享码 精选 安装 还原主题 lx workshop",
        screen = WorkshopHome,
    ),
    SettingsIndexEntry(
        "自动化任务", "听歌场景",
        "自动化 起床电台 睡眠定时 下载清理 新歌检查 闹钟 精确闹钟 automation",
        screen = AutomationHome,
    ),
    // ---- 语言与隐私 ----
    SettingsIndexEntry(
        "界面语言", "语言与隐私",
        "语言 english 繁体 简体 language 切换语言 英文",
        screen = LanguageScreen,
    ),
    SettingsIndexEntry(
        "应用锁", "语言与隐私",
        "应用锁 pin 密码 生物识别 指纹 人脸 锁定 app lock",
        screen = PrivacyLockScreen,
    ),
    SettingsIndexEntry(
        "隐私歌单", "语言与隐私",
        "隐私歌单 隐藏歌单 私密歌单",
        screen = PrivacyLockScreen,
    ),
    SettingsIndexEntry(
        "访客模式", "语言与隐私",
        "访客 guest 借手机 隐藏收藏 隐藏统计",
        screen = PrivacyLockScreen,
    ),
    // ---- 关于 ----
    SettingsIndexEntry("关于 Flyme Music", "关于", "关于 版本 开发者", screen = Screen.About),
    SettingsIndexEntry("用户同意书", "关于", "同意书 条款", screen = Screen.Consent),
    SettingsIndexEntry("隐私政策", "关于", "隐私 政策 数据处理", screen = Screen.Privacy),
    SettingsIndexEntry("用户协议", "关于", "协议 条款 服务条款", screen = Screen.Terms),
    SettingsIndexEntry("开源许可", "关于", "开源 许可 license 第三方", screen = Screen.Licenses),
    SettingsIndexEntry("使用注意事项", "关于", "faq 注意事项 排查 帮助 问题", screen = Screen.Faq),
    SettingsIndexEntry("致谢与鸣谢", "关于", "致谢 鸣谢 鸣谢名单", screen = Screen.Credits),
)

/** 设置索引搜索：标题 > 关键词 > 分区，空格分词全命中。 */
fun searchSettingsIndex(query: String): List<SettingsIndexEntry> {
    val q = query.trim().lowercase()
    if (q.isBlank()) return emptyList()
    val tokens = q.split(' ').filter { it.isNotBlank() }
    return SETTINGS_INDEX.mapNotNull { entry ->
        val title = entry.title.lowercase()
        val hay = "$title ${entry.section} ${entry.keywords.lowercase()}"
        if (!tokens.all { hay.contains(it) }) return@mapNotNull null
        val score = when {
            title == q -> 100
            title.startsWith(q) -> 80
            title.contains(q) -> 60
            entry.keywords.lowercase().contains(q) -> 40
            else -> 20
        }
        entry to score
    }.sortedByDescending { it.second }.map { it.first }
}

private fun settingsSectionIcon(section: String): ImageVector = when (section) {
    "外观" -> Icons.Outlined.Palette
    "AI 助手" -> Icons.Outlined.AutoAwesome
    "播放" -> Icons.Outlined.PlayCircleOutline
    "音效与体验", "音质引擎" -> Icons.Outlined.GraphicEq
    "玩法与互动" -> Icons.Outlined.Settings
    "音源" -> Icons.Outlined.LibraryMusic
    "更新与流量" -> Icons.Outlined.SystemUpdate
    "系统功能确认" -> Icons.Outlined.Notifications
    "数据" -> Icons.Outlined.Storage
    "听歌场景" -> Icons.Outlined.Notifications
    else -> Icons.Outlined.Info
}

/** 全局功能搜索里的设置行条目：点开直达设置页并按行过滤（子页项直接跳子页）。 */
fun settingsFeatureEntries(): List<FeatureEntry> = SETTINGS_INDEX.map { entry ->
    FeatureEntry(
        id = "setting-${entry.title}",
        title = entry.title,
        hint = "设置 · ${entry.section}",
        keywords = entry.keywords,
        group = "设置",
        icon = settingsSectionIcon(entry.section),
        screen = entry.screen ?: Screen.Settings,
        settingsQuery = if (entry.screen == null) entry.filterQuery else null,
    )
}

