package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xthlove.flymemusic.data.ContentStore
import com.xthlove.flymemusic.data.DownloadManager
import com.xthlove.flymemusic.data.DownloadStatus
import com.xthlove.flymemusic.data.SmartPlaylistRule
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.TrackIdentity
import com.xthlove.flymemusic.data.evaluateSmartPlaylist

/**
* 0.3.0 D 批：全局功能搜索 + 入口注册表 + 最近使用 +
    * 歌曲快捷菜单（队列入口）+ 歌单管理/智能歌单浮层。
*
* 入口重组口径：全部功能登记在 [FEATURE_ENTRIES] 一张表里，
* 功能搜索浮层、曲库「最近使用」、场景中心目录共用同一份数据，
* 不再各页手写一份入口清单。浮层用全屏 Dialog 而非新 Screen，
* 故不改 AppRoot 路由表；父级若要在发现/我的页加全局入口，
* 只需一个 Boolean 状态 + [FeatureSearchSheet] 一行。
*/
data class FeatureEntry(
    val id: String,
    val title: String,
    val hint: String,
    /** 搜索别名：拼音/英文/口语说法，空格分隔。 */
    val keywords: String,
    val group: String,
    val icon: ImageVector,
    val screen: Screen? = null,
    /** 非空时切底部标签（0发现 1曲库 2统计 3我的）。 */
    val tab: Int? = null,
    /** 非空时打开设置页并按此词行级过滤（设置搜索索引条目用）。 */
    val settingsQuery: String? = null,
)

val FEATURE_ENTRIES: List<FeatureEntry> = listOf(
    // ---- 找歌 ----
    FeatureEntry("tab-discover", "发现", "推荐歌单与新歌", "faxian home shouye 首页", "找歌", Icons.Outlined.Explore, tab = 0),
    FeatureEntry("daily", "每日推荐", "网易云当日推荐歌曲", "meiri tuijian daily 每日", "找歌", Icons.Outlined.CalendarMonth, ContentDaily),
    FeatureEntry("fm", "私人 FM", "一首一首随机电台", "siren fm diantai 电台 随机", "找歌", Icons.Outlined.Radio, ContentFm),
    FeatureEntry("square", "歌单广场", "按分类逛歌单", "gedan guangchang 歌单 分类", "找歌", Icons.Outlined.QueueMusic, Screen.PlaylistSquare),
    FeatureEntry("community-square", "歌单社区", "听友发布的歌单 · 发布/点赞/评论/关注作者", "shequ guangchang gedan fabu dianzan pinglun guanzhu 社区 广场 发布 点赞 评论 关注", "找歌", Icons.Outlined.Groups, CommunitySquare),
    FeatureEntry("workshop", "创意工坊", "主题与 LX 音源投稿 · 精选 · 分享码预览安装", "gongfang chuangyi zhuti yinyuan tougao fenxiangma jingxuan anzhuang 工坊 主题 音源 投稿 分享码 精选 安装 lx", "找歌", Icons.Outlined.Storefront, WorkshopHome),
    FeatureEntry("automation", "自动化任务", "起床电台 · 睡眠定时暂停 · 下载清理 · 新歌检查", "zidonghua qichuang diantai shuimian dingshi qingli xinge naozhong 自动化 起床 电台 睡眠 定时 清理 新歌 闹钟", "听歌场景", Icons.Outlined.Alarm, AutomationHome),
    FeatureEntry("charts", "排行榜", "网易云与 QQ 官方榜单", "paihang bangdan charts 榜单", "找歌", Icons.Outlined.EmojiEvents, Screen.Charts),
    FeatureEntry("recognize", "听歌识曲", "录一段正在播放的音乐来识别", "tingshi shiqu recognize 识别 哼", "找歌", Icons.Outlined.Mic, ContentRecognize),
    FeatureEntry("voice-models", "离线语音模型", "下载后断网也能语音点歌与搜索", "lixian yuyin moxing sensevoice zipformer vad shibie 离线 语音 模型 识别 下载", "找歌", Icons.Outlined.RecordVoiceOver, VoiceModels),
    FeatureEntry("voice-play", "试说与说歌名挑战", "边说边出字演示，说对歌名直接播放", "shishuo tiaozhan yuyin diange 试说 挑战 语音 点歌 游戏", "创意玩法", Icons.Outlined.SportsEsports, VoicePlay),
    FeatureEntry("follows", "关注歌手", "关注的歌手与新作品提醒", "guanzhu geshou 关注 歌手", "找歌", Icons.Outlined.Person, ContentFollows),
    FeatureEntry("ai", "AI 助手", "找歌 · 建歌单 · 懂歌词", "ai zhushou 智能 管家", "找歌", Icons.Outlined.AutoAwesome, Screen.Ai),
    FeatureEntry("photo-music", "照片配乐", "给照片配一首歌", "zhaopian peiyue photo 照片", "找歌", Icons.Outlined.PhotoAlbum, Screen.PhotoMusic),
    // ---- 我的曲库 ----
    FeatureEntry("tab-library", "曲库", "搜索、收藏与我的歌单", "quku search sousuo 搜索", "我的曲库", Icons.Outlined.LibraryMusic, tab = 1),
    FeatureEntry("favorites", "我的收藏", "收藏的歌曲", "shoucang favorites 喜欢 爱心", "我的曲库", Icons.Outlined.FavoriteBorder, Screen.Favorites),
    FeatureEntry("local", "本地音乐", "扫描与导入设备里的歌", "bendi local yinyue 本地 导入 文件夹", "我的曲库", Icons.Outlined.FolderOpen, Screen.LocalMusic),
    FeatureEntry("downloads", "下载与离线", "下载队列、播放缓存与离线播放", "xiazai lixian download huancun 缓存 离线", "我的曲库", Icons.Outlined.Download, Screen.Downloads),
    FeatureEntry("history", "播放历史", "听过什么都在这里", "lishi history jilu 记录 最近", "我的曲库", Icons.Outlined.Schedule, Screen.History),
    FeatureEntry("import-export", "歌单导入导出", "网易/QQ/酷狗/酷我链接与ID · JSON/M3U/CSV · 匹配报告", "daoru daochu beifen hugao kugou kuwo csv 备份 恢复 酷狗 酷我 互导", "我的曲库", Icons.Outlined.SwapHoriz, ContentImportExport),
    FeatureEntry("migration", "歌单迁移", "网易/QQ/酷狗/酷我互迁，未匹配清单", "qianyi migration hugao 迁移 换源 互导", "我的曲库", Icons.Outlined.SwapHoriz, Screen.Migration),
    FeatureEntry("account-sync", "账号与云同步", "邮箱登录 · 收藏歌单统计跨设备同步", "zhanghao denglu tongbu yun account login sync 账号 登录 同步 云同步 邮箱", "我的曲库", Icons.Outlined.CloudDone, Screen.Account),
    FeatureEntry("tab-stats", "听歌统计", "时长、歌手与习惯报告", "tongji stats baogao 报告", "我的曲库", Icons.Outlined.BarChart, tab = 2),
    FeatureEntry("insights", "数据洞察", "时段×星期热力图 · 月历热力 · 洞察卡", "dongcha relitu heatmap insights 热力图 洞察 月历 时段", "我的曲库", Icons.Outlined.GridView, InsightsHeatmapScreen),
    FeatureEntry("offline-sync", "整歌单离线同步", "勾选歌单持续补齐 · 仅 WiFi 同步 · 空间预估", "lixian tongbu gedan wifi yugu 离线 同步 歌单 预估 失败重试", "我的曲库", Icons.Outlined.Download, Screen.Downloads),
    // ---- 听歌场景 ----
    FeatureEntry("scene-hub", "听歌场景", "一起听、猜歌、睡眠、跑步与回忆", "changjing scene 场景", "听歌场景", Icons.Outlined.Groups, SceneHub),
    FeatureEntry("together", "一起听", "创建房间，链接/口令加入", "yiqi ting together fangjian 房间 口令", "听歌场景", Icons.Outlined.Groups, SceneTogether()),
    FeatureEntry("guess", "猜歌游戏", "听前奏猜歌名", "caige youxi guess 猜歌", "听歌场景", Icons.Outlined.Quiz, SceneGuess),
    FeatureEntry("sleep", "睡眠电台", "定时渐弱到停止，可叠雨声海浪", "shuimian sleep dingshi 定时 雨声", "听歌场景", Icons.Outlined.Bedtime, SceneSleep),
    FeatureEntry("run", "跑步配速", "步频传感器 + 心率区间按 BPM 选歌", "paobu run bu pin bpm xinlv heart 跑步 心率 步频", "听歌场景", Icons.Outlined.DirectionsRun, SceneRun),
    FeatureEntry("memory", "回忆相册", "按年月整理你最爱听的歌", "huiyi xiangce memory 回忆", "听歌场景", Icons.Outlined.PhotoAlbum, SceneMemory),
    FeatureEntry("artist-alerts", "歌手动态提醒", "关注歌手的新歌新专辑提醒", "geshou dongtai tixing 提醒 新歌", "听歌场景", Icons.Outlined.NotificationsActive, SceneArtistAlerts),
    // ---- 创意玩法 ----
    FeatureEntry("creative-a", "创意玩法", "心电图、分耳、哼唱、天气与手账", "chuangyi creative 玩法", "创意玩法", Icons.Outlined.AutoAwesome, CreativeAHub),
    FeatureEntry("lyric-ecg", "歌词心电图", "情绪与能量曲线，点段落跳转", "xindiantu ecg qingxu 情绪", "创意玩法", Icons.Outlined.ShowChart, CreativeLyricEcg),
    FeatureEntry("dual-ear", "双人耳机分声道", "左耳一首、右耳一首", "shuangren erji fen shengdao 分耳", "创意玩法", Icons.Outlined.Headphones, CreativeDualEar),
    FeatureEntry("hum", "哼唱找歌单", "哼一段旋律找同风格", "hengchang hum 哼唱 旋律", "创意玩法", Icons.Outlined.Mic, CreativeHumPlaylist),
    FeatureEntry("weather", "天气电台", "真实天气配歌", "tianqi weather diantai 天气", "创意玩法", Icons.Outlined.WbSunny, CreativeWeatherRadio),
    FeatureEntry("podcast", "播客 · 有声书", "RSS 订阅 · 倍速断点续播 · 章节 · 本地有声书", "boke podcast youshengshu rss dingyue beisu duandian zhangjie 播客 有声书 订阅 倍速 断点 章节 睡眠", "听歌场景", Icons.Outlined.Podcasts, PodcastHome),
    FeatureEntry("mv-queue", "MV 队列", "有 MV 的歌连播 · 画中画小窗 · 跟随切歌", "mv duilie huazhonghua pip xiaochuang lianbo 视频 画中画 小窗 连播", "听歌场景", Icons.Outlined.OndemandVideo, MvQueueHome),
    FeatureEntry("smart-radio", "智能电台", "心情/时段/天气组队 · AI 串词可朗读可关", "zhineng diantai ai chuanci xinqing shiduan tianqi 智能 电台 串词 心情 时段 天气", "听歌场景", Icons.Outlined.Radio, SmartRadioHome),
    FeatureEntry("journal", "歌词手账", "收藏歌词句排版成图", "shouzhang journal geci 手账", "创意玩法", Icons.Outlined.Book, CreativeLyricJournal),
    FeatureEntry("creative-b", "时光与拼图", "时光机、封面墙与播放小机关", "shiguang pintu 时光 拼图", "创意玩法", Icons.Outlined.CalendarMonth, CreativeBHub),
    FeatureEntry("time-machine", "时光机点歌", "选一天，回放那天听过的歌", "shiguangji time machine 回放", "创意玩法", Icons.Outlined.CalendarMonth, CreativeTimeMachine),
    FeatureEntry("cover-wall", "封面拼图墙", "收藏封面拼成壁纸", "fengmian pintu qiang bizhi 壁纸", "创意玩法", Icons.Outlined.GridView, CreativeCoverWall),
    FeatureEntry("playback-tweaks", "静音段跳过与摘耳机续播", "长前奏快进 · 摘耳机切外放", "jingyin tiaoguo erji waifang 前奏 间奏", "创意玩法", Icons.Outlined.SkipNext, CreativePlaybackTweaks),
    FeatureEntry("lyric-continue", "AI 续写歌词", "基于当前歌词续写一段", "xuxie geci ai 续写 海报", "创意玩法", Icons.Outlined.AutoAwesome, CreativeLyricContinue),
    // ---- 听歌实验室 ----
    FeatureEntry("batch3b", "听歌实验室", "盲盒、足迹、歌词成诗与副歌循环", "shiyanshi lab 实验室", "听歌实验室", Icons.Outlined.CardGiftcard, Batch3BHub),
    FeatureEntry("blind-box", "歌单盲盒", "每天拆一盒歌单", "manghe blind box 盲盒", "听歌实验室", Icons.Outlined.CardGiftcard, Batch3BBlindBox),
    FeatureEntry("footprint", "听歌足迹", "记录你在哪些城市听过歌", "zuji footprint chengshi 城市 地图", "听歌实验室", Icons.Outlined.Place, Batch3BFootprint),
    FeatureEntry("lyric-poem", "歌词成诗", "把歌词改写成诗并朗读", "chengshi poem langdu 朗读 诗", "听歌实验室", Icons.Outlined.MenuBook, Batch3BLyricPoem),
    FeatureEntry("chorus-loop", "副歌循环", "识别副歌段落单曲循环", "fuge xunhuan chorus loop 副歌", "听歌实验室", Icons.Outlined.Repeat, Batch3BChorusLoop),
    FeatureEntry("track-volume", "每首歌音量记忆", "太响的歌调低一次自动记住", "yinliang jiyi volume 音量", "听歌实验室", Icons.Outlined.VolumeUp, Batch3BTrackVolume),
    // ---- 心情与专注 ----
    FeatureEntry("batch4a", "心情与专注", "日记配乐、歌词壁纸与番茄钟", "xinqing zhuanzhu 心情 专注", "心情与专注", Icons.Outlined.Timer, Batch4AHub),
    FeatureEntry("mood-diary", "心情日记配乐", "写下心情，配一队歌曲", "riji peiyue diary 日记", "心情与专注", Icons.Outlined.MenuBook, Batch4MoodDiary),
    FeatureEntry("lyric-wallpaper", "歌词壁纸", "把歌词做成壁纸", "bizhi wallpaper geci 壁纸", "心情与专注", Icons.Outlined.Wallpaper, Batch4LyricWallpaper),
    FeatureEntry("guess-duel", "双人猜歌对战", "同机两人轮流猜歌名", "duizhan duel caige 对战", "心情与专注", Icons.Outlined.SportsEsports, Batch4GuessDuel),
    FeatureEntry("playlist-cover", "歌单封面生成", "为自建歌单绘制专属封面", "fengmian shengcheng cover 封面", "心情与专注", Icons.Outlined.AutoAwesome, Batch4PlaylistCover()),
    FeatureEntry("focus", "专注模式", "番茄钟 + 纯音乐/歌单 + 白噪音", "zhuanzhu focus fanqie bainao yin 番茄钟 白噪音 雨声", "心情与专注", Icons.Outlined.Timer, Batch4Focus),
    // ---- 听歌小玩法 ----
    FeatureEntry("batchb", "听歌小玩法", "黑胶、歌词学习、生日与车载", "xiaowanfa 玩法", "听歌小玩法", Icons.Outlined.Album, BatchBHub),
    FeatureEntry("vinyl", "黑胶复古", "噼啪噪声与高频滚降", "heijiao vinyl fugu 黑胶", "听歌小玩法", Icons.Outlined.Album, BatchBVinyl),
    FeatureEntry("lyric-study", "歌词对照学习", "原文/翻译对照，收藏生词", "duizhao xuexi fanyi 翻译 生词", "听歌小玩法", Icons.Outlined.Translate, BatchBLyricStudy),
    FeatureEntry("birthday", "生日歌单", "生日祝福与专属歌单", "shengri birthday 生日", "听歌小玩法", Icons.Outlined.Cake, BatchBBirthday),
    FeatureEntry("car-mode", "车载大字", "大字大按钮 · 语音点歌/控制，驾驶少看屏幕", "chezai car dazi yuyin diange 车载 驾驶 语音 点歌", "听歌小玩法", Icons.Outlined.DirectionsCar, BatchBCarMode),
    FeatureEntry("quiet-together", "静默共听", "一起听的安静状态页", "jingmo gongting 共听", "听歌小玩法", Icons.Outlined.Groups, BatchBQuietTogether),
    // ---- 海报与挑战 ----
    FeatureEntry("batch5", "海报与挑战", "歌词海报、每日猜歌打卡、悬浮窗与 Wear 伴侣", "haibao tiaozhan 海报 挑战", "海报与挑战", Icons.Outlined.Image, Batch5Hub),
    FeatureEntry("poster-studio", "歌词海报工坊", "选歌词句+封面取色多模板生成图片保存分享", "haibao gongfang poster geci tupian fenxiang 海报 工坊 歌词 图片 分享", "海报与挑战", Icons.Outlined.Image, Batch5PosterStudio),
    FeatureEntry("listen-challenge", "听歌挑战", "每日猜歌、听歌打卡连续天数与成就徽章", "tiaozhan caige daka huizhang challenge 猜歌 打卡 徽章 成就 连续", "海报与挑战", Icons.Outlined.CalendarMonth, Batch5Challenge),
    FeatureEntry("floating-lyric", "悬浮窗 · 歌词与宠物", "歌词样式字号颜色、宠物状态动画与贴边收起", "zhuomian geci chongwu xuanfuchuang suoding chuantou tiebian 桌面歌词 宠物 悬浮窗 锁定 穿透 贴边", "海报与挑战", Icons.Outlined.PictureInPictureAlt, Batch5FloatingLyric),
    FeatureEntry("wear-companion", "Wear 伴侣", "大按钮播放队列音量，手表连接状态说明", "wear shoubiao banlv watch 手表 伴侣 大按钮", "海报与挑战", Icons.Outlined.Watch, Batch5WearCompanion),
    // ---- 系统与设置 ----
    FeatureEntry("tab-me", "我的", "歌单、设置与关于", "wode me 我的", "系统与设置", Icons.Outlined.Person, tab = 3),
    FeatureEntry("access", "无障碍与简化模式", "色盲友好配色 · 大字体 · 读屏 · 儿童老人模式", "wuzhangai semang dazi zi du ping ertong laoren jianhua accessibility 色盲 大字体 读屏 儿童 老人 简化", "系统与设置", Icons.Outlined.Accessibility, AccessHub),
    FeatureEntry("settings", "设置", "外观、播放、音源与 AI", "shezhi settings 主题 音源 音质", "系统与设置", Icons.Outlined.Settings, Screen.Settings),
    FeatureEntry("theme-studio", "主题工作室", "自己调配色，保存成主题包", "zhuti gongzuoshi theme studio 配色 色相 随机和谐", "系统与设置", Icons.Outlined.Settings, Screen.ThemeStudio),
    FeatureEntry("theme-packs", "主题包与桌面图标", "导入分享主题包，换图标底色", "zhutibao theme pack 导入 zip 图标底色", "系统与设置", Icons.Outlined.Settings, Screen.ThemeStyles),
    FeatureEntry("language", "界面语言", "简体中文 / English / 繁體中文", "yuyan language english fanti 语言 英文 繁体", "系统与设置", Icons.Outlined.Translate, LanguageScreen),
    FeatureEntry("privacy-lock", "应用锁与隐私", "PIN/生物识别锁 · 隐私歌单 · 访客模式", "suo pin shengwu yinsi fangke 应用锁 隐私 访客 生物识别", "系统与设置", Icons.Outlined.Lock, PrivacyLockScreen),
    FeatureEntry("storage", "存储管理", "缓存、备份与数据占用", "cunchu storage huancun beifen 缓存 备份", "系统与设置", Icons.Outlined.Storage, Screen.Storage),
    FeatureEntry("source-health", "音源健康自检", "各解析通道状态与延迟", "yinyuan jiankang zijian 通道 延迟", "系统与设置", Icons.Outlined.GraphicEq, ContentSourceHealth),
    FeatureEntry("about", "关于 Flyme Music", "版本与官方网站", "guanyu about banben 版本 更新", "系统与设置", Icons.Outlined.Info, Screen.About),
    FeatureEntry("faq", "使用注意事项", "常见问题与排查方法", "faq wenti 排查 帮助", "系统与设置", Icons.Outlined.HelpOutline, Screen.Faq),
    FeatureEntry("privacy", "隐私政策", "数据如何处理与保护", "yinsi privacy 隐私", "系统与设置", Icons.Outlined.PrivacyTip, Screen.Privacy),
    FeatureEntry("terms", "用户协议", "服务条款与版权声明", "xieyi terms 条款", "系统与设置", Icons.Outlined.Description, Screen.Terms),
    FeatureEntry("licenses", "开源许可", "第三方组件与许可证", "kaiyuan xuke license 开源", "系统与设置", Icons.Outlined.Code, Screen.Licenses),
    FeatureEntry("permissions", "权限与数据清单", "权限用途与本地数据管理", "quanxian permissions 权限", "系统与设置", Icons.Outlined.AdminPanelSettings, Screen.PermissionsData),
    FeatureEntry("credits", "致谢与鸣谢", "音源接口与开源项目", "zhixie credits 致谢", "系统与设置", Icons.Outlined.FavoriteBorder, Screen.Credits),
    FeatureEntry("consent", "用户同意书", "首次进入时同意的条款", "tongyishu consent 同意书", "系统与设置", Icons.Outlined.FactCheck, Screen.Consent),
) + settingsFeatureEntries()

fun featureEntry(id: String): FeatureEntry? =
    FEATURE_ENTRIES.firstOrNull { it.id == id}

/** 打开功能入口并记最近使用（所有入口共用，保证最近使用口径一致）。 */
fun openFeature(vm: AppViewModel, content: ContentStore, entry: FeatureEntry) {
    content.recordFeatureUse(entry.id)
    val tab = entry.tab
    when {
        entry.settingsQuery != null -> vm.openSettingsAt(entry.settingsQuery)
        tab != null -> vm.setTab(tab)
        else -> entry.screen?.let { vm.navigate(it) }
    }
}

private fun featureScore(entry: FeatureEntry, q: String): Int {
    if (q.isBlank()) return 0
    val title = entry.title.lowercase()
    return when {
        title == q -> 100
        title.startsWith(q) -> 80
        title.contains(q) -> 60
        entry.keywords.lowercase().split(' ').any { it.startsWith(q)} -> 50
        entry.keywords.lowercase().contains(q) -> 40
        entry.hint.lowercase().contains(q) -> 30
        entry.group.contains(q) -> 20
        else -> -1
    }
}

fun searchFeatures(query: String): List<FeatureEntry> {
    val q = query.trim().lowercase()
    if (q.isBlank()) return FEATURE_ENTRIES
    return FEATURE_ENTRIES
    .map { it to featureScore(it, q)}
    .filter { it.second >= 0}
    .sortedByDescending { it.second}
    .map { it.first}
}

/** 全屏浮层外壳（功能搜索/歌单管理/智能歌单共用，Apple 风大圆角空气底）。 */
@Composable
fun FullScreenSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val c = LocalFlyme.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(color = c.air, modifier = Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars),
            ) { content()}
        }
    }
}

/** 搜索胶囊（只读入口，点开功能搜索浮层；各 Hub 页顶部共用）。 */
@Composable
fun FeatureSearchBar(onClick: () -> Unit) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().height(48.dp).glass(999)
        .flymeClickable("搜索全部功能", onClick = onClick)
        .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Search, null, tint = c.ink3, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            "搜索功能，如：睡眠、盲盒、壁纸、缓存",
            style = FlymeType.body, color = c.ink3,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 最近使用横滑胶囊（曲库/场景中心共用；无记录时不渲染）。 */
@Composable
fun RecentFeaturesRow(vm: AppViewModel, content: ContentStore) {
    val c = LocalFlyme.current
    val recentIds by content.recentFeatures.collectAsState()
    val entries = recentIds.mapNotNull { featureEntry(it)}
    if (entries.isEmpty()) return
    Column {
        SectionTitle("最近使用", "清空") { content.clearRecentFeatures()}
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            entries.forEach { entry ->
                Row(
                    Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                    .background(c.surface)
                    .border(0.5.dp, c.hairline, RoundedCornerShape(FlymeTokens.radiusChip))
                    .flymeClickable(entry.title) { openFeature(vm, content, entry)}
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(entry.icon, null, tint = c.ink2, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(7.dp))
                    Text(
                        entry.title, style = FlymeType.bodySmall,
                        fontWeight = FontWeight.Medium, color = c.ink,
                    )
                }
            }
        }
    }
}

/** 全局功能搜索浮层：最近使用 + 分组目录 + 关键词/拼音搜索。 */
@Composable
fun FeatureSearchSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = LocalFlyme.current
    val content = rememberContentStore()
    var query by remember { mutableStateOf("")}
    val recentIds by content.recentFeatures.collectAsState()
    val recent = recentIds.mapNotNull { featureEntry(it)}
    val results = remember(query) { searchFeatures(query)}
    val focusRequester = remember { FocusRequester()}
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus()}
    }

    FullScreenSheet(onDismiss) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).height(52.dp).glass(999)
                    .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.Search, null, tint = c.ink3,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                "搜索全部功能", style = FlymeType.body, color = c.ink3,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it},
                            singleLine = true,
                            textStyle = FlymeType.body.copy(color = c.ink),
                            cursorBrush = SolidColor(c.ink),
                            modifier = Modifier.fillMaxWidth()
                            .focusRequester(focusRequester)
                            .semantics { contentDescription = "搜索全部功能"},
                        )
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            Modifier.size(48.dp)
                            .flymeClickable("清空") { query = ""},
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Close, null, tint = c.ink3,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.width(10.dp))
                Box(
                    Modifier.height(48.dp)
                    .flymeClickable("取消", onClick = onDismiss)
                    .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "取消", style = FlymeType.bodyLarge,
                        fontWeight = FontWeight.Medium, color = c.ink,
                    )
                }
            }

            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp,
            ),
            ) {
                if (query.isBlank() && recent.isNotEmpty()) {
                    item {
                        SectionTitle("最近使用", "清空") {
                            content.clearRecentFeatures()
                        }
                    }
                    item {
                        FlymeCard(Modifier.fillMaxWidth()) {
                            recent.take(6).forEach { entry ->
                                EntryRow(entry.icon, entry.title, entry.hint) {
                                    onDismiss()
                                    openFeature(vm, content, entry)
                                }
                            }
                        }
                    }
                }
                if (query.isNotBlank()) {
                    if (results.isEmpty()) {
                        item {
                            Spacer(Modifier.height(24.dp))
                            EmptyState(
                                "没有这个功能",
                                "换个说法试试，如「睡眠」「盲盒」「缓存」「壁纸」。",
                                icon = Icons.Outlined.Search,
                            )
                        }
                    } else {
                        item { SectionTitle("功能 ${results.size}")}
                        item {
                            FlymeCard(Modifier.fillMaxWidth()) {
                                results.forEach { entry ->
                                    EntryRow(
                                        entry.icon, entry.title,
                                        "${entry.group} · ${entry.hint}",
                                    ) {
                                        onDismiss()
                                        openFeature(vm, content, entry)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val groups = FEATURE_ENTRIES.groupBy { it.group}
                    groups.forEach { (group, entries) ->
                        item { SectionTitle(group)}
                        item {
                            FlymeCard(Modifier.fillMaxWidth()) {
                                entries.forEach { entry ->
                                    EntryRow(entry.icon, entry.title, entry.hint) {
                                        onDismiss()
                                        openFeature(vm, content, entry)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 「下一首播放」调用点（D 批菜单 → A 批队列本体）：
 * PlayerController.playNext 插到当前曲之后，无队列时直接播放。
 */
fun playNextMinimal(vm: AppViewModel, track: Track) {
    val hadQueue = vm.player.state.value.current != null
    vm.player.playNext(track)
    vm.toast(
        if (hadQueue) "下一首播放《${track.name}》"
        else "开始播放《${track.name}》"
    )
}

/**
* 歌曲快捷菜单（曲库/本地/歌单管理共用）：队列入口 + 收藏 +
    * 下载 + 专辑/歌手/评论 + 加入歌单。[extraRows] 给调用方
* 塞页面专属行（如本地页的内嵌歌词/移除导入）。
*/
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackQuickSheet(
    vm: AppViewModel,
    track: Track,
    onDismiss: () -> Unit,
    extraRows: @Composable () -> Unit = {},
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    LaunchedEffect(Unit) { DownloadManager.ensureInit(context, vm.gd)}
    val downloadItems by DownloadManager.items.collectAsState()
    val cachedKeys by DownloadManager.cachedKeys.collectAsState()
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val isFavorite = favorites.any { it.key == track.key}
    var showCreate by remember { mutableStateOf(false)}

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(
            Modifier.padding(horizontal = 8.dp).padding(bottom = 32.dp)
            .heightIn(max = 640.dp),
        ) {
            Text(
                track.name, style = FlymeType.title,
                fontWeight = FontWeight.Bold, color = c.ink,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${track.artistText} · ${track.sourceLabel}" +
                if (TrackIdentity.identityKey(track) in cachedKeys) " · 已缓存可离线" else "",
                style = FlymeType.caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 16.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            LazyColumn(Modifier.weight(1f, fill = false)) {
                item {
                    EntryRow(Icons.Outlined.SkipNext, "下一首播放", "插到当前歌曲之后") {
                        playNextMinimal(vm, track); onDismiss()
                    }
                    EntryRow(Icons.Outlined.QueueMusic, "加入队列", "排到播放队列末尾") {
                        val hadQueue = vm.player.state.value.current != null
                        vm.player.addToQueue(track)
                        vm.toast(
                            if (hadQueue) "已加入播放队列"
                            else "开始播放《${track.name}》"
                        )
                        onDismiss()
                    }
                    EntryRow(
                        if (isFavorite) Icons.Outlined.Favorite
                        else Icons.Outlined.FavoriteBorder,
                        if (isFavorite) "取消收藏" else "收藏",
                        track.artistText,
                    ) { vm.store.toggleFavorite(track); onDismiss()}
                    // 统一分享入口（链接/复制/分享图，见 UnifiedShare.kt）
                    ShareSongMenuRow(track)
                    val dlItem = downloadItems.firstOrNull { it.key == track.key}
                    when {
                        track.source == "local" -> EntryRow(
                            Icons.Outlined.CheckCircle, "已是本地文件",
                            "无需下载，断网可播",
                        ) { onDismiss()}
                        dlItem?.status == DownloadStatus.DONE -> EntryRow(
                            Icons.Outlined.CheckCircle, "已下载到本地",
                            "点按去下载页管理",
                        ) { onDismiss(); vm.navigate(Screen.Downloads)}
                        dlItem!= null && dlItem.isActive -> EntryRow(
                            Icons.Outlined.Download, "正在下载队列中",
                            "点按查看进度",
                        ) { onDismiss(); vm.navigate(Screen.Downloads)}
                        else -> EntryRow(
                            Icons.Outlined.Download, "下载到本地", "离线播放",
                        ) {
                            vm.toast(enqueueDownloads(vm, context, listOf(track)))
                            onDismiss()
                        }
                    }
                    if (track.albumId.isNotBlank() && track.albumId!= "0" &&
                        track.source == "netease"
                    ) {
                        EntryRow(Icons.Outlined.Album, "查看专辑", track.album) {
                            onDismiss(); vm.navigate(Screen.AlbumDetail(track.albumId))
                        }
                    }
                    val aid = track.artistIds.firstOrNull()
                    if (!aid.isNullOrBlank() && aid!= "0" &&
                        track.source == "netease"
                    ) {
                        EntryRow(Icons.Outlined.Person, "查看歌手", track.artistText) {
                            onDismiss()
                            vm.navigate(Screen.ArtistDetail(aid, track.artistText))
                        }
                    }
                    if (track.source == "netease") {
                        EntryRow(Icons.Outlined.Comment, "歌曲评论", "热门与最新评论") {
                            onDismiss(); vm.navigate(ContentComments(track))
                        }
                    }
                }
                item { extraRows()}
                item {
                    Text(
                        "加入歌单", style = FlymeType.caption,
                        color = c.ink2,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                items(userPlaylists, key = { "pl-${it.id}"}) { p ->
                    EntryRow(Icons.Outlined.QueueMusic, p.name, "${p.tracks.size} 首") {
                        vm.store.addToPlaylist(p.id, track)
                        vm.toast("已加入「${p.name}」"); onDismiss()
                    }
                }
                item {
                    EntryRow(Icons.Outlined.Add, "新建歌单并加入", "") {
                        showCreate = true
                    }
                }
            }
        }
    }
    if (showCreate) {
        TextInputDialog(
            "新建歌单", "歌单名称", "",
            onDismiss = { showCreate = false},
        ) { name ->
            if (name.isNotBlank()) {
                val p = vm.store.createPlaylist(name.trim())
                vm.store.addToPlaylist(p.id, track)
                vm.toast("已加入「${p.name}」")
            }
            showCreate = false; onDismiss()
        }
    }
}

// ---------- 歌单管理（排序 / 歌单内搜索 / 批量 / 去重） ----------

private fun normalizeSongKey(track: Track): String {
    fun norm(s: String) = s.lowercase()
    .replace(Regex("[\\s()（）《》\\[\\].,!?'\"·\\-]"), "")
    return norm(track.name) + "|" + norm(track.artists.firstOrNull()?: "")
}

fun sortPlaylistTracks(tracks: List<Track>, sort: String): List<Track> =
    when (sort) {
    "name" -> tracks.sortedBy { it.name.lowercase()}
    "artist" -> tracks.sortedWith(
        compareBy({ it.artistText.lowercase()}, { it.name.lowercase()}))
    "duration" -> tracks.sortedBy { it.durationMs}
    "longest" -> tracks.sortedByDescending { it.durationMs}
    "newest" -> tracks.reversed()
    else -> tracks
}

val PLAYLIST_SORTS = listOf(
    "manual" to "手动顺序", "newest" to "最新在前", "name" to "歌名",
    "artist" to "歌手", "duration" to "时长短→长", "longest" to "时长长→短",
)

/**
* 自建歌单管理浮层。Store 无 reorder/batch API（且不在 D 批
* 可改范围），实现口径：批量增删走现有 add/remove 逐条；
* 「应用排序」直接重排 UserPlaylist.tracks（MutableList）后
* 调 renamePlaylist(id, 原名) 触发其内部 saveUserPlaylists
* 落盘并发射新列表——只用公开 API，不改 Store。
*/
@Composable
fun PlaylistManageSheet(
    vm: AppViewModel,
    playlistId: String,
    onDismiss: () -> Unit,
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val content = rememberContentStore()
    val playlists by vm.store.userPlaylists.collectAsState()
    val favorites by vm.store.favorites.collectAsState()
    val favoriteKeys = remember(favorites) { favorites.map { TrackIdentity.identityKey(it) }.toSet()}
    val playlist = playlists.firstOrNull { it.id == playlistId}
    val sortVer by content.playlistSortVersion.collectAsState()
    var sort by remember(playlistId, sortVer) {
        mutableStateOf(content.playlistSort(playlistId))
    }
    var query by remember { mutableStateOf("")}
    var selecting by remember { mutableStateOf(false)}
    var selected by remember { mutableStateOf<Set<String>>(emptySet())}
    var showRename by remember { mutableStateOf(false)}
    var showDelete by remember { mutableStateOf(false)}
    var showDedupe by remember { mutableStateOf(false)}
    var actionTrack by remember { mutableStateOf<Track?>(null)}

    val allTracks = playlist?.tracks?.toList()?: emptyList()
    val shown = remember(allTracks, sort, query) {
        val sorted = sortPlaylistTracks(allTracks, sort)
        val q = query.trim().lowercase()
        if (q.isBlank()) sorted else sorted.filter {
            it.name.lowercase().contains(q) ||
                it.artistText.lowercase().contains(q) ||
                it.album.lowercase().contains(q)
        }
    }
    // 重复组：同名同歌手（跨音源也算）或同 key 多份
    val duplicateExtras = remember(allTracks) {
        val seen = mutableSetOf<String>()
        allTracks.filter {!seen.add(normalizeSongKey(it))}
    }

    FullScreenSheet(onDismiss) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassCircleButton(Icons.Outlined.Close, "关闭") { onDismiss()}
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        playlist?.name?: "歌单不存在",
                        style = FlymeType.titleLarge,
                        fontWeight = FontWeight.Bold, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${allTracks.size} 首 · 歌单管理",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                if (playlist!= null) {
                    GlassCircleButton(Icons.Outlined.Edit, "重命名") {
                        showRename = true
                    }
                }
            }
            if (playlist == null) {
                Box(Modifier.fillMaxSize().padding(16.dp)) {
                    EmptyState(
                        "歌单不存在", "它可能已被删除。",
                        icon = Icons.Outlined.QueueMusic,
                    )
                }
                return@Column
            }

            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 8.dp, bottom = 40.dp,
            ),
            ) {
                item {
                    // 歌单内搜索
                    Row(
                        Modifier.fillMaxWidth().height(48.dp).glass(999)
                        .padding(horizontal = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.Search, null, tint = c.ink3,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.weight(1f)) {
                            if (query.isEmpty()) {
                                Text(
                                    "在歌单内搜索", style = FlymeType.body, color = c.ink3,
                                )
                            }
                            BasicTextField(
                                value = query, onValueChange = { query = it},
                                singleLine = true,
                                textStyle = FlymeType.body.copy(color = c.ink),
                                cursorBrush = SolidColor(c.ink),
                                modifier = Modifier.fillMaxWidth().semantics {
                                    contentDescription = "在歌单内搜索"
                                },
                            )
                        }
                        if (query.isNotEmpty()) {
                            Box(
                                Modifier.size(48.dp)
                                .flymeClickable("清空搜索") { query = ""},
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Outlined.Close, null, tint = c.ink3,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    // 排序胶囊一行横滑
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PLAYLIST_SORTS.forEach { (key, label) ->
                            val active = sort == key
                            Box(
                                Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(if (active) c.ink else c.surface)
                                .border(
                                0.5.dp, c.hairline,
                                RoundedCornerShape(FlymeTokens.radiusChip),
                            )
                                .flymeClickable(
                                "按${label}排序", role = Role.Tab,
                                selected = active,
                            ) {
                                    sort = key
                                    content.setPlaylistSort(playlistId, key)
                                }
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                            ) {
                                Text(
                                    label, style = FlymeType.bodySmall,
                                    fontWeight = if (active) FontWeight.SemiBold
                                    else FontWeight.Normal,
                                    color = if (active) c.onInk else c.ink2,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (shown.isNotEmpty()) {
                            ManagePill("播放全部 ${shown.size}") {
                                vm.player.playQueue(shown, 0)
                            }
                        }
                        if (sort!= "manual" && allTracks.size > 1) {
                            ManagePill("应用排序到歌单") {
                                val sorted = sortPlaylistTracks(allTracks, sort)
                                playlist.tracks.clear()
                                playlist.tracks.addAll(sorted)
                                // 触发 Store 落盘+发射（见文件头口径说明）
                                vm.store.renamePlaylist(playlistId, playlist.name)
                                sort = "manual"
                                content.setPlaylistSort(playlistId, "manual")
                                vm.toast("已按当前排序重排歌单")
                            }
                        }
                        ManagePill(if (selecting) "退出批量" else "批量选择") {
                            selecting =!selecting
                            if (!selecting) selected = emptySet()
                        }
                        if (duplicateExtras.isNotEmpty()) {
                            ManagePill("去重 ${duplicateExtras.size} 首", warn = true) {
                                showDedupe = true
                            }
                        }
                        ManagePill("下载全部") {
                            vm.toast(enqueueDownloads(vm, context, allTracks))
                        }
                        ManagePill("删除歌单", warn = true) { showDelete = true}
                    }
                    if (selecting) {
                        Spacer(Modifier.height(12.dp))
                        FlymeCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                Text(
                                    "已选 ${selected.size} 首",
                                    style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                                Spacer(Modifier.height(10.dp))
                                Row(
                                    Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ManagePill("全选") {
                                        selected = shown.map { it.key}.toSet()
                                    }
                                    ManagePill("播放所选") {
                                        val list = shown.filter { it.key in selected}
                                        if (list.isNotEmpty()) {
                                            vm.player.playQueue(list, 0)
                                        }
                                    }
                                    ManagePill("加入队列") {
                                        val list = shown.filter { it.key in selected}
                                        if (list.isNotEmpty()) {
                                            list.forEach { vm.player.addToQueue(it) }
                                            vm.toast("已加入队列 ${list.size} 首")
                                        }
                                    }
                                    ManagePill("收藏所选") {
                                        var n = 0
                                        shown.filter { it.key in selected}
                                        .forEach { t ->
                                            if (!vm.store.isFavorite(t)) {
                                                vm.store.toggleFavorite(t); n++
                                            }
                                        }
                                        vm.toast("已收藏 $n 首")
                                    }
                                    ManagePill("下载所选") {
                                        val list = shown.filter { it.key in selected}
                                        vm.toast(enqueueDownloads(vm, context, list))
                                    }
                                    ManagePill("移出歌单", warn = true) {
                                        val keys = selected
                                        keys.forEach { k ->
                                            vm.store.removeFromPlaylist(playlistId, k)
                                        }
                                        selected = emptySet()
                                        vm.toast("已移出 ${keys.size} 首")
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
                if (shown.isEmpty()) {
                    item {
                        EmptyState(
                            if (query.isBlank()) "歌单是空的" else "没搜到",
                            if (query.isBlank()) "在歌曲的「···」里把歌加进来。"
                            else "歌单里没有匹配「$query」的歌曲。",
                            icon = Icons.Outlined.QueueMusic,
                        )
                    }
                } else {
                    itemsIndexed(
                        shown,
                        key = { i, t -> "manage:${t.key}:$i"},
                        contentType = { _, _ -> "track"},
                    ) { i, t ->
                        FlymeCard(Modifier.animateItem().fillMaxWidth().padding(bottom = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (selecting) {
                                    val checked = t.key in selected
                                    Box(
                                        Modifier.size(48.dp).flymeClickable(
                                        if (checked) "取消选择《${t.name}》"
                                        else "选择《${t.name}》",
                                        selected = checked,
                                    ) {
                                            selected = if (checked) {
                                                selected - t.key
                                            } else {
                                                selected + t.key
                                            }
                                        },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            if (checked) Icons.Outlined.CheckCircle
                                            else Icons.Outlined.RadioButtonUnchecked,
                                            null,
                                            tint = if (checked) c.ink else c.ink3,
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }
                                }
                                Box(Modifier.weight(1f)) {
                                    TrackRow(
                                        track = t, coverUrl = vm.coverOf(t),
                                        isFavorite = TrackIdentity.identityKey(t) in favoriteKeys,
                                        onClick = {
                                            if (selecting) {
                                                selected = if (t.key in selected) {
                                                    selected - t.key
                                                } else {
                                                    selected + t.key
                                                }
                                            } else {
                                                vm.player.playClicked(shown, t, i)
                                            }
                                        },
                                        onToggleFavorite = {
                                            vm.store.toggleFavorite(t)
                                        },
                                        onMore = { actionTrack = t},
                                        longPressEnabled = !selecting,
                                    )
                                }
                                if (!selecting) {
                                    Box(
                                        Modifier.size(48.dp).flymeClickable(
                                        "从歌单移除《${t.name}》",
                                    ) {
                                            vm.store.removeFromPlaylist(
                                            playlistId, t.key,
                                        )
                                        },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Outlined.Close, null,
                                            tint = c.ink3,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    actionTrack?.let { t ->
        TrackQuickSheet(vm, t, onDismiss = { actionTrack = null})
    }
    if (showRename && playlist!= null) {
        TextInputDialog(
            "重命名歌单", "歌单名称", playlist.name,
            onDismiss = { showRename = false},
        ) { name ->
            if (name.isNotBlank()) vm.store.renamePlaylist(playlistId, name.trim())
            showRename = false
        }
    }
    if (showDelete && playlist!= null) {
        AlertDialog(
            onDismissRequest = { showDelete = false},
            title = { Text("删除歌单")},
            text = {
                Text("确定删除「${playlist.name}」吗？里面的歌曲记录会一并移除。")
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.store.deletePlaylist(playlistId)
                    showDelete = false
                    onDismiss()
                }) { Text("删除", color = c.warn)}
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false}) { Text("取消")}
            },
        )
    }
    if (showDedupe && playlist!= null) {
        AlertDialog(
            onDismissRequest = { showDedupe = false},
            title = { Text("歌单去重")},
            text = {
                Text(
                "发现 ${duplicateExtras.size} 首与歌单里已有歌曲同名同歌手" +
                "（跨音源也算）。保留每组第一首，移出其余的吗？"
            )
            },
            confirmButton = {
                TextButton(onClick = {
                    var removed = 0
                    // 同 key 多份：removeFromPlaylist 会删光同 key，
                    // 先记下要保留的那份，删完再加回（位置移到队尾）
                    val keepByNorm = mutableMapOf<String, Track>()
                    allTracks.forEach { t ->
                        keepByNorm.putIfAbsent(normalizeSongKey(t), t)
                    }
                    val extraKeys = duplicateExtras.map { it.key}.toSet()
                    extraKeys.forEach { k ->
                        vm.store.removeFromPlaylist(playlistId, k)
                        removed++
                    }
                    // 被误删的保留份加回
                    val remaining = vm.store.userPlaylists.value
                    .firstOrNull { it.id == playlistId}?.tracks
                    ?.map { it.key}?.toSet()?: emptySet()
                    keepByNorm.values.forEach { keep ->
                        if (keep.key in extraKeys && keep.key!in remaining) {
                            vm.store.addToPlaylist(playlistId, keep)
                            removed--
                        }
                    }
                    showDedupe = false
                    vm.toast("去重完成，移出 $removed 首")
                }) { Text("去重")}
            },
            dismissButton = {
                TextButton(onClick = { showDedupe = false}) { Text("取消")}
            },
        )
    }
}

@Composable
fun ManagePill(text: String, warn: Boolean = false, onClick: () -> Unit) {
    val c = LocalFlyme.current
    Box(
        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
        .background(c.surface)
        .border(0.5.dp, c.hairline, RoundedCornerShape(FlymeTokens.radiusChip))
        .flymeClickable(text, onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            text, style = FlymeType.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = if (warn) c.warn else c.ink,
        )
    }
}

// ---------- 智能歌单（规则筛选，曲库入口调用） ----------

/** 智能歌单曲库池：最近 + 收藏 + 自建歌单 + 已下载 + 本地导入。 */
fun smartPlaylistPool(
    favorites: List<Track>,
    recents: List<Track>,
    userPlaylistTracks: List<Track>,
    downloadedTracks: List<Track>,
    localImports: List<Track>,
): List<Track> =
    TrackIdentity.distinctSameSong(
        recents + favorites + userPlaylistTracks + downloadedTracks + localImports,
    )

@Composable
fun SmartPlaylistSheet(
    vm: AppViewModel,
    ruleId: String?,
    onDismiss: () -> Unit,
) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val content = rememberContentStore()
    val smartPlaylists by content.smartPlaylists.collectAsState()
    val existing = smartPlaylists.firstOrNull { it.id == ruleId}
    var editing by remember(ruleId) { mutableStateOf(ruleId == null)}

    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    val localImports by content.localImports.collectAsState()
    LaunchedEffect(Unit) { DownloadManager.ensureInit(context, vm.gd)}
    val downloadItems by DownloadManager.items.collectAsState()
    val cachedKeys by DownloadManager.cachedKeys.collectAsState()
    val downloadedTracks = remember(downloadItems) {
        downloadItems.filter { it.status == DownloadStatus.DONE}
        .map { DownloadManager.localTrack(it)}
    }
    val downloadedKeys = remember(downloadItems, cachedKeys) {
        downloadItems.filter { it.status == DownloadStatus.DONE}
        .map { it.key}.toSet() + cachedKeys
    }
    val pool = remember(favorites, recents, userPlaylists, downloadedTracks, localImports) {
        smartPlaylistPool(
            favorites, recents,
            userPlaylists.flatMap { it.tracks.toList()},
            downloadedTracks, localImports,
        )
    }
    val favoriteKeys = remember(favorites) { favorites.map { TrackIdentity.identityKey(it) }.toSet()}

    // 表单状态（新建用默认，编辑用现有规则）
    var name by remember(ruleId, existing?.id) {
        mutableStateOf(existing?.name?: "")
    }
    var keyword by remember(ruleId, existing?.id) {
        mutableStateOf(existing?.keyword?: "")
    }
    var artist by remember(ruleId, existing?.id) {
        mutableStateOf(existing?.artist?: "")
    }
    var source by remember(ruleId, existing?.id) {
        mutableStateOf(existing?.source?: "any")
    }
    var onlyFavorites by remember(ruleId, existing?.id) {
        mutableStateOf(existing?.onlyFavorites?: false)
    }
    var onlyDownloaded by remember(ruleId, existing?.id) {
        mutableStateOf(existing?.onlyDownloaded?: false)
    }
    var onlyLocal by remember(ruleId, existing?.id) {
        mutableStateOf(existing?.onlyLocal?: false)
    }
    var minMin by remember(ruleId, existing?.id) {
        mutableStateOf(existing?.minDurationMin?.takeIf { it > 0}?.toString()?: "")
    }
    var maxMin by remember(ruleId, existing?.id) {
        mutableStateOf(existing?.maxDurationMin?.takeIf { it > 0}?.toString()?: "")
    }
    var sort by remember(ruleId, existing?.id) {
        mutableStateOf(existing?.sort?: "recent")
    }
    var limit by remember(ruleId, existing?.id) {
        mutableIntStateOf(existing?.limit?: 100)
    }
    var showDelete by remember { mutableStateOf(false)}
    var actionTrack by remember { mutableStateOf<Track?>(null)}

    fun draftRule(): SmartPlaylistRule = SmartPlaylistRule(
        id = existing?.id?: "smart-${System.currentTimeMillis()}",
        name = name.trim().ifBlank { "智能歌单"},
        keyword = keyword.trim(), artist = artist.trim(), source = source,
        onlyFavorites = onlyFavorites, onlyDownloaded = onlyDownloaded,
        onlyLocal = onlyLocal,
        minDurationMin = minMin.toIntOrNull()?: 0,
        maxDurationMin = maxMin.toIntOrNull()?: 0,
        sort = sort, limit = limit,
        createdAt = existing?.createdAt?: System.currentTimeMillis(),
    )

    val preview = remember(
        pool, favoriteKeys, downloadedKeys, keyword, artist, source,
        onlyFavorites, onlyDownloaded, onlyLocal, minMin, maxMin, sort, limit,
    ) {
        evaluateSmartPlaylist(draftRule(), pool, favoriteKeys, downloadedKeys)
    }
    val results = if (editing || existing == null) {
        preview
    } else {
        evaluateSmartPlaylist(existing, pool, favoriteKeys, downloadedKeys)
    }

    FullScreenSheet(onDismiss) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassCircleButton(Icons.Outlined.Close, "关闭") { onDismiss()}
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            existing == null -> "新建智能歌单"
                            editing -> "编辑规则"
                            else -> existing.name
                        },
                        style = FlymeType.titleLarge,
                        fontWeight = FontWeight.Bold, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "按规则从你的曲库现筛 · 当前 ${results.size} 首",
                        style = FlymeType.caption, color = c.ink2,
                    )
                }
                if (existing!= null &&!editing) {
                    GlassCircleButton(Icons.Outlined.Edit, "编辑规则") {
                        editing = true
                    }
                }
            }

            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 8.dp, bottom = 40.dp,
            ),
            ) {
                if (editing) {
                    item {
                        FlymeCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                SmartField("歌单名称", name, "如：夜晚的收藏") {
                                    name = it
                                }
                                SmartField("歌名/专辑包含", keyword, "留空不限") {
                                    keyword = it
                                }
                                SmartField("歌手包含", artist, "留空不限") {
                                    artist = it
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "音源", style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    val sources = listOf("any" to "全部") +
                                        listOf(
                                        "netease", "qq", "joox", "kugou",
                                        "kuwo", "migu", "soda", "bilibili",
                                        "fivesing", "local",
                                    ).map {
                                        it to (Track.SOURCE_LABELS[it]?: it)
                                    }
                                    sources.forEach { (key, label) ->
                                        val active = source == key
                                        Box(
                                            Modifier.clip(
                                            RoundedCornerShape(
                                            FlymeTokens.radiusChip))
                                            .background(
                                            if (active) c.ink else c.inset)
                                            .flymeClickable(
                                            "音源 $label",
                                            selected = active,
                                        ) { source = key}
                                            .padding(
                                            horizontal = 14.dp,
                                            vertical = 8.dp,
                                        ),
                                        ) {
                                            Text(
                                                label, style = FlymeType.bodySmall,
                                                color = if (active) c.onInk
                                                else c.ink2,
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                                SmartToggle("只看收藏", onlyFavorites) {
                                    onlyFavorites = it
                                }
                                SmartToggle("只看已下载/已缓存", onlyDownloaded) {
                                    onlyDownloaded = it
                                }
                                SmartToggle("只看本地音乐", onlyLocal) {
                                    onlyLocal = it
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Box(Modifier.weight(1f)) {
                                        SmartField(
                                            "最短时长（分钟）", minMin, "不限",
                                            numeric = true,
                                        ) { minMin = it.filter { ch -> ch.isDigit()}}
                                    }
                                    Box(Modifier.weight(1f)) {
                                        SmartField(
                                            "最长时长（分钟）", maxMin, "不限",
                                            numeric = true,
                                        ) { maxMin = it.filter { ch -> ch.isDigit()}}
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "排序", style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    listOf(
                                        "recent" to "最近优先", "name" to "歌名",
                                        "artist" to "歌手",
                                        "duration" to "时长短→长",
                                        "longest" to "时长长→短",
                                    ).forEach { (key, label) ->
                                        val active = sort == key
                                        Box(
                                            Modifier.clip(
                                            RoundedCornerShape(
                                            FlymeTokens.radiusChip))
                                            .background(
                                            if (active) c.ink else c.inset)
                                            .flymeClickable(
                                            "排序 $label",
                                            selected = active,
                                        ) { sort = key}
                                            .padding(
                                            horizontal = 14.dp,
                                            vertical = 8.dp,
                                        ),
                                        ) {
                                            Text(
                                                label, style = FlymeType.bodySmall,
                                                color = if (active) c.onInk
                                                else c.ink2,
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "最多收录", style = FlymeType.body,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                                Spacer(Modifier.height(8.dp))
                                SegmentedControl(
                                    listOf("30 首", "50 首", "100 首", "200 首"),
                                    listOf(30, 50, 100, 200).indexOf(limit)
                                    .coerceAtLeast(2),
                                ) { i -> limit = listOf(30, 50, 100, 200)[i]}
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            InkPillButton(
                                if (existing == null) "创建智能歌单" else "保存规则",
                            ) {
                                if (name.isBlank()) {
                                    vm.toast("先给智能歌单起个名字")
                                } else {
                                    content.upsertSmartPlaylist(draftRule())
                                    vm.toast("智能歌单已保存，当前 ${preview.size} 首")
                                    if (existing == null) onDismiss()
                                    else editing = false
                                }
                            }
                            if (existing!= null) {
                                ManagePill("删除智能歌单", warn = true) {
                                    showDelete = true
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "规则只筛你已有的曲库（最近/收藏/自建歌单/已下载/" +
                            "本地导入），不联网搜新歌；曲库变了结果自动更新。",
                            style = FlymeType.micro, color = c.ink3,
                        )
                    }
                } else if (existing!= null) {
                    item {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (results.isNotEmpty()) {
                                ManagePill("播放全部 ${results.size}") {
                                    vm.player.playQueue(results, 0)
                                }
                                ManagePill("下载全部") {
                                    vm.toast(enqueueDownloads(vm, context, results))
                                }
                                ManagePill("存为普通歌单") {
                                    val p = vm.store.createPlaylist(existing.name)
                                    results.forEach {
                                        vm.store.addToPlaylist(p.id, it)
                                    }
                                    vm.toast("已存为「${p.name}」，${results.size} 首")
                                }
                            }
                            ManagePill("编辑规则") { editing = true}
                            ManagePill("删除", warn = true) { showDelete = true}
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                }
                item { SectionTitle("歌曲 ${results.size}")}
                if (results.isEmpty()) {
                    item {
                        EmptyState(
                            "没有符合规则的歌",
                            "放宽条件试试，或先收藏/下载一些歌再回来。",
                            icon = Icons.Outlined.QueueMusic,
                        )
                    }
                } else {
                    trackRows(
                        tracks = results,
                        coverOf = { vm.coverOf(it)},
                        isFavorite = { TrackIdentity.identityKey(it) in favoriteKeys },
                        keyPrefix = "smart",
                        onPlay = { i, track ->
                            vm.player.playClicked(results, track, i)
                        },
                        onToggleFavorite = { vm.store.toggleFavorite(it)},
                        onMore = { actionTrack = it},
                    )
                }
            }
        }
    }

    actionTrack?.let { t ->
        TrackQuickSheet(vm, t, onDismiss = { actionTrack = null})
    }
    if (showDelete && existing!= null) {
        AlertDialog(
            onDismissRequest = { showDelete = false},
            title = { Text("删除智能歌单")},
            text = { Text("确定删除「${existing.name}」吗？只删规则，不动歌曲。")},
            confirmButton = {
                TextButton(onClick = {
                    content.deleteSmartPlaylist(existing.id)
                    showDelete = false
                    onDismiss()
                }) { Text("删除", color = c.warn)}
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false}) { Text("取消")}
            },
        )
    }
}

@Composable
private fun SmartField(
    label: String,
    value: String,
    placeholder: String,
    numeric: Boolean = false,
    onChange: (String) -> Unit,
) {
    val c = LocalFlyme.current
    Column(Modifier.padding(bottom = 12.dp)) {
        Text(
            label, style = FlymeType.body,
            fontWeight = FontWeight.SemiBold, color = c.ink,
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.inset)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            if (value.isEmpty()) {
                Text(
                    placeholder, style = FlymeType.body,
                    color = c.ink3,
                )
            }
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = FlymeType.body.copy(color = c.ink),
                cursorBrush = SolidColor(c.ink),
                keyboardOptions = KeyboardOptions(
                keyboardType = if (numeric) KeyboardType.Number
                else KeyboardType.Text,
            ),
                modifier = Modifier.fillMaxWidth().semantics {
                    contentDescription = label
                },
            )
        }
    }
}

@Composable
private fun SmartToggle(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, style = FlymeType.body, color = c.ink,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked, onCheckedChange = onChange,
            modifier = Modifier.a11ySwitch(label, checked).semantics { contentDescription = "$label 开关" },
            colors = SwitchDefaults.colors(
            checkedTrackColor = c.ink,
            checkedThumbColor = if (c.dark) {
                androidx.compose.ui.graphics.Color(0xFF111114)
            } else {
                androidx.compose.ui.graphics.Color.White
            },
        ),
        )
    }
}
