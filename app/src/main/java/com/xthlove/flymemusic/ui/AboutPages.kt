package com.xthlove.flymemusic.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 关于与合规体系：关于 / 隐私政策 / 用户协议 / 开源许可 /
 * 权限与数据清单 / 使用注意事项 / 致谢。
 * 内容与本 App 实际行为一致：账号可选（不登录不上云）、无广告追踪、数据默认存本机，
 * 音源为聚合解析、版权归各平台与权利人。
 * 设计语言与四页一致：空气底、近白 26 圆角分组卡、发丝线、墨色。
 */

private const val POLICY_VERSION = "v1.3"
private const val POLICY_DATE = "2026 年 12 月 19 日"
private const val CONTACT_EMAIL = "2678049088@qq.com"
private const val GITHUB_URL = "https://github.com/XTH-LOVE/FlymeMusic-Android"
private const val OFFICIAL_SITE_URL = "https://flyme-music-android.pages.dev"

/** 当前版本号：动态读安装包 versionName，读不到如实显示「未知」。 */
internal fun appVersion(context: android.content.Context): String = try {
    @Suppress("DEPRECATION")
    context.packageManager.getPackageInfo(context.packageName, 0)
        .versionName?.takeIf { it.isNotBlank() } ?: "未知"
} catch (e: Exception) { "未知" }

private fun openUrl(context: android.content.Context, url: String) {
    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    catch (e: Exception) { /* 无浏览器时静默 */ }
}

// ---------- 通用排版组件 ----------

@Composable
private fun DocScaffold(
    vm: AppViewModel, title: String,
    onBack: (() -> Unit)? = null,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item { SubPageHeader(vm, title, onBack = onBack) }
        content()
    }
}

/** 文档头卡：标题 + 版本/生效日期。 */
@Composable
private fun DocHeader(title: String, subtitle: String) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth(), radius = 28) {
        Column(Modifier.padding(24.dp)) {
            Text(title, style = FlymeType.stat,
                fontWeight = FontWeight.Bold, color = c.ink)
            Spacer(Modifier.height(8.dp))
            Text(subtitle, style = FlymeType.bodySmall, color = c.ink2)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetaChip("版本 $POLICY_VERSION")
                MetaChip("生效日期 $POLICY_DATE")
            }
        }
    }
}

@Composable
private fun MetaChip(text: String) {
    val c = LocalFlyme.current
    Box(
        Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip)).background(c.inset)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(text, style = FlymeType.micro,
            fontWeight = FontWeight.SemiBold, color = c.ink2)
    }
}

/** 章节卡：一章一张近白卡，段落与条目混排。 */
@Composable
private fun Chapter(title: String, body: List<String>) {
    val c = LocalFlyme.current
    FlymeCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column(Modifier.padding(20.dp)) {
            Text(title, style = FlymeType.cardTitle,
                fontWeight = FontWeight.SemiBold, color = c.ink)
            body.forEach { para ->
                Spacer(Modifier.height(10.dp))
                if (para.startsWith("· ")) {
                    Row {
                        Text("·", style = FlymeType.body, color = c.ink3)
                        Spacer(Modifier.width(8.dp))
                        Text(para.drop(2), style = FlymeType.body, color = c.ink2)
                    }
                } else {
                    Text(para, style = FlymeType.body, color = c.ink2)
                }
            }
        }
    }
}

@Composable
private fun Hairline(inset: Int = 16) {
    val c = LocalFlyme.current
    Box(
        Modifier.fillMaxWidth().padding(start = inset.dp)
            .height(0.5.dp).background(c.hairline),
    )
}

/** 键值行（清单类页面）。 */
@Composable
private fun InfoRow(label: String, value: String) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = FlymeType.body, color = c.ink2,
            modifier = Modifier.weight(1f))
        Text(value, style = FlymeType.body,
            fontWeight = FontWeight.SemiBold, color = c.ink)
    }
}

// ---------- 1. 关于 Flyme Music ----------

@Composable
fun AboutPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val version = remember { appVersion(context) }
    var updateText by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }

    DocScaffold(vm, "关于") {
        item {
            FlymeCard(Modifier.fillMaxWidth(), radius = 28) {
                Column(
                    Modifier.fillMaxWidth().padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    androidx.compose.foundation.Image(
                        painter = androidx.compose.ui.res.painterResource(
                            com.xthlove.flymemusic.R.drawable.splash_icon,
                        ),
                        contentDescription = "Flyme Music 图标",
                        modifier = Modifier.size(84.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text("Flyme Music", style = FlymeType.stat,
                        fontWeight = FontWeight.Bold, color = c.ink)
                    Spacer(Modifier.height(4.dp))
                    Text("原生版 $version", style = FlymeType.bodySmall, color = c.ink2)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "一款简洁、优雅的音乐播放器。聚合多平台音源，歌曲直达" +
                            "平台 CDN 播放；AI 助手帮你找歌、建歌单、读懂歌词。" +
                            "没有广告；账号可选，不登录时收藏与记录只保存在这台手机里，" +
                            "登录后可跨设备同步。",
                        style = FlymeType.bodySmall, color = c.ink2,
                    )
                }
            }
        }

        item { SectionTitle("功能一览") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                val features = listOf(
                    Icons.Outlined.LibraryMusic to ("多音源播放" to
                        "网易云、QQ、Joox 与酷狗、酷我、咪咕、汽水、B站、5sing 等平台聚合搜索，接口自动择优与回落"),
                    Icons.Outlined.AutoAwesome to ("AI 音乐助手" to
                        "自然语言找歌、生成歌单、分析歌词与音乐品味，支持自备模型服务"),
                    Icons.Outlined.Lyrics to ("逐行歌词" to
                        "同步高亮、翻译与罗马音、点击跳转、封面取色沉浸播放页"),
                    Icons.Outlined.BarChart to ("听歌统计" to
                        "本周聆听、年度累计、时光机与音乐日记，全部本机计算"),
                    Icons.Outlined.QueueMusic to ("歌单与迁移" to
                        "自建歌单、歌单广场、排行榜，跨平台歌单智能匹配迁移"),
                    Icons.Outlined.Tune to ("专业播放" to
                        "无缝播放、十段均衡器、A-B 循环、倍速、睡眠定时、后台与锁屏控制"),
                    Icons.Outlined.FolderOpen to ("本地音乐" to
                        "扫描与导入设备中的音频文件，与在线歌曲统一管理"),
                )
                features.forEachIndexed { i, (icon, pair) ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            Modifier.size(40.dp).clip(RoundedCornerShape(FlymeTokens.radiusCover)).background(c.inset),
                            contentAlignment = Alignment.Center,
                        ) { Icon(icon, null, tint = c.ink, modifier = Modifier.size(20.dp)) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(pair.first, style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink)
                            Text(pair.second, style = FlymeType.caption, color = c.ink2)
                        }
                    }
                    if (i < features.lastIndex) Hairline(68)
                }
            }
        }

        item { SectionTitle("应用信息") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                InfoRow("应用名称", "Flyme Music")
                Hairline()
                InfoRow("版本号", version)
                Hairline()
                InfoRow("开发者", "XTH-LOVE")
                Hairline()
                InfoRow("技术栈", "Kotlin · Compose · Media3")
                Hairline()
                EntryRow(Icons.Outlined.Link, "官方网站", "flyme-music-android.pages.dev") {
                    openUrl(context, OFFICIAL_SITE_URL)
                }
                Hairline(68)
                EntryRow(Icons.Outlined.Code, "GitHub 仓库", "github.com/XTH-LOVE/FlymeMusic-Android") {
                    openUrl(context, GITHUB_URL)
                }
                Hairline(68)
                EntryRow(
                    Icons.Outlined.SystemUpdate, "检查更新",
                    updateText ?: "当前版本 $version",
                ) {
                    if (!checking) {
                        checking = true; updateText = "正在检查…"
                        scope.launch {
                            UpdateBus.request(); updateText = "正在检查…"
                            checking = false
                        }
                    }
                }
            }
        }

        item { SectionTitle("协议与合规") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.FactCheck, "用户同意书", "首次进入时同意的条款") {
                    vm.navigate(Screen.Consent)
                }
                Hairline(68)
                EntryRow(Icons.Outlined.PrivacyTip, "隐私政策", "数据如何处理与保护") {
                    vm.navigate(Screen.Privacy)
                }
                Hairline(68)
                EntryRow(Icons.Outlined.Description, "用户协议", "服务条款与版权声明") {
                    vm.navigate(Screen.Terms)
                }
                Hairline(68)
                EntryRow(Icons.Outlined.Code, "开源许可", "第三方组件与许可证") {
                    vm.navigate(Screen.Licenses)
                }
                Hairline(68)
                EntryRow(Icons.Outlined.AdminPanelSettings, "权限与数据清单", "权限用途与本地数据管理") {
                    vm.navigate(Screen.PermissionsData)
                }
                Hairline(68)
                EntryRow(Icons.Outlined.HelpOutline, "使用注意事项", "常见问题与排查方法") {
                    vm.navigate(Screen.Faq)
                }
                Hairline(68)
                EntryRow(Icons.Outlined.FavoriteBorder, "致谢与鸣谢", "音源接口与开源项目") {
                    vm.navigate(Screen.Credits)
                }
            }
        }

        item {
            Spacer(Modifier.height(28.dp))
            Text(
                "Flyme Music 由独立开发者 XTH-LOVE 开发与维护。\n" +
                    "歌曲版权归各音乐平台及权利人所有。",
                style = FlymeType.micro, color = c.ink3,
                modifier = Modifier.fillMaxWidth(),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

// ---------- 2. 隐私政策 ----------

@Composable
fun PrivacyPage(vm: AppViewModel, onBack: (() -> Unit)? = null) {
    DocScaffold(vm, "隐私政策", onBack = onBack) {
        item {
            DocHeader(
                "Flyme Music 隐私政策",
                "我们重视你的隐私。Flyme Music 没有广告、" +
                    "没有第三方追踪 SDK。账号是可选的：不登录时你的收藏、" +
                    "歌单、播放记录与 AI 对话只保存在这台手机里；" +
                    "只有你主动登录（用户名+密码、邮箱登录链接或验证码）并开启同步后，" +
                    "收藏、歌单、统计、设置与主题才会同步到云端。" +
                    "本政策说明应用处理了哪些数据、为什么处理、以及你如何掌控它们。",
            )
        }
        item {
            Chapter("一、我们收集与保存的信息", listOf(
                "Flyme Music 采用「本地优先」的数据架构。以下信息仅保存在你的设备本地存储中，用于提供对应功能：",
                "· 收藏与歌单：你收藏的歌曲、自建歌单与收藏的在线歌单。",
                "· 播放记录与统计：最近播放、播放次数与时长，用于听歌统计与时光机；可在「权限与数据清单」中随时清空。",
                "· 搜索历史：最近的搜索关键词，用于快速再次搜索；可随时清空。",
                "· AI 对话记录：与 AI 助手的对话保存在本机，最多保留 50 个对话，可逐个删除或一键清空。",
                "· 应用设置：主题、音质、均衡器、助手性格等偏好设置。",
                "· 账号资料（仅登录后）：邮箱、昵称与头像（链接，或本地选图后上传的头像图片），以及同步用的收藏、歌单、播放统计、普通设置与主题；登录会话经 Android Keystore 加密保存在本机，不进入备份文件。本地选图头像先存本机，云端头像存储准备好时才上传同步；密钥、服务器地址、AI 对话与其余本机文件不会同步上云。",
                "· 模型 API Key：你自行填写的 AI 服务商密钥，经 Android Keystore 硬件级加密（AES-GCM）后保存在本机，不以明文存储，不进入备份文件，也不会发送给除你所配置服务商以外的任何一方。",
                "· 缓存文件：歌曲封面、歌词与接口响应的临时缓存，用于加快加载，可在存储管理中清理。",
                "· 天气城市与坐标：使用天气电台时，最近一次的城市名与粗略定位坐标保存在本机，用于下次打开直接刷新天气；可在系统设置中撤销定位权限，手动选择的城市同样只存本机。",
                "· 听歌足迹：仅保存城市名、地区名、记录次数与最近听的歌；定位坐标只在内存中反查城市名，查完即弃，不落盘、不上传。",
                "· 离线下载文件：你主动下载的歌曲保存在手机公共音乐目录 Music/FlymeMusic（文件夹名可在下载页修改），封面与歌词分别保存在 Pictures、Download 下的同名文件夹。公共目录文件在文件管理器中可见，其他应用也可能访问；应用私有目录里另有一份供离线播放的副本。",
                "· 听歌识曲录音：录音以 WAV 文件暂存在应用缓存目录（recognize.wav），可试听或另存到你选择的位置；清理缓存或卸载应用会删除该暂存文件。",
            ))
        }
        item {
            Chapter("二、我们不收集的信息", listOf(
                "· 账号完全可选：不要求手机号；只有你主动使用账号同步/社区时才需要登录（用户名+密码、邮箱登录链接或邮箱验证码），不登录不收集任何账号信息，本地功能全部可用。",
                "· 不收集设备标识：不读取 IMEI、Android ID、MAC 地址等设备唯一标识，不做设备指纹。",
                "· 不收集精确位置：只申请粗略定位（ACCESS_COARSE_LOCATION），不申请精确位置（ACCESS_FINE_LOCATION）；定位仅在你使用天气电台或听歌足迹时按需获取，不后台持续定位。天气坐标的去向见第三章，足迹坐标不落盘、不上传。",
                "· 不后台录音：麦克风仅在你点击语音输入、哼唱或听歌识曲后使用，录音去向见第三章。",
                "· 不收集通讯录与相册：仅在你主动使用本地音乐或为 AI 助手选择图片时，按你的选择读取相应文件。",
                "· 没有广告与追踪：未集成任何广告 SDK、统计分析 SDK 或跨应用追踪组件，不出售、不共享你的个人数据。",
            ))
        }
        item {
            Chapter("三、网络请求与数据去向", listOf(
                "为实现搜索与播放，应用会向以下服务发起网络请求。请求内容仅限于完成对应功能所必需的信息（如搜索关键词、歌曲 ID），不附带你的收藏、历史等本地数据：",
                "· 音乐平台接口：网易云音乐、QQ 音乐、Joox、酷狗、酷我、咪咕、汽水音乐、Bilibili、5sing 等平台的公开接口，用于搜索、歌单、榜单与歌词。音频流由你的设备直接从各平台 CDN 拉取。",
                "· 聚合解析接口：GD Studio 音乐聚合接口与 Meting 兼容接口，用于解析播放链接、歌词与封面。应用会按可用性在多个接口间自动切换。",
                "· 内嵌音乐服务：应用内嵌的开源音乐服务组件按需在本机 127.0.0.1 随机端口运行、闲置自动停机，仅与上述音乐平台通信，不对外提供服务；同机其他应用在它运行期间理论上可探测本机回环端口，这是该组件暂无鉴权接口的已知残留，已用按需启动缩小窗口。",
                "· AI 助手服务：使用内置云端通道时，你的对话内容会发送至 Flyme Music 云端接口以生成回复；使用自备模型时，对话直接发送至你所配置的服务商（如通义千问、DeepSeek、OpenAI 兼容服务或本地 Ollama），其数据处理遵循该服务商的隐私政策。对话中可能包含当前播放歌曲信息，以便助手理解上下文；音乐画像功能可在设置中关闭，关闭后不再引用你的听歌历史。",
                "· 天气服务（Open-Meteo）：使用天气电台时，粗略定位坐标（或你手动选择的城市坐标）会发送至 Open-Meteo（api.open-meteo.com）查询当前天气，手动搜城市时关键词会发送至其地理编码服务。Open-Meteo 免注册，请求不附带账号信息。",
                "· 听歌识曲（AudD）：仅当你填写了自己的 AudD api_token 并点击「开始识别」时，暂存的 WAV 录音与该 token 才会上传至 AudD（api.audd.io）进行识别；不填 token 或不点击识别，录音不会上传。AudD token 只保存在本机，不进入备份文件。",
                "· 一起听（Supabase）：使用一起听时，你的昵称、房间播放状态（当前歌曲与进度）、点歌队列与聊天内容会经 Supabase Realtime 同步给同房间成员；不使用一起听则不会发起此类连接。私密房只凭 6 位口令加入、不进大厅；你把房间设为公开时，房名、房主昵称、人数与正在播放的歌曲会发布到一起听大厅，其他用户可见并可点入，关闭公开或退出房间后大厅行随心跳过期消失。",
                "· 歌单社区（Supabase，仅登录后）：你主动发布到社区的歌单（名称、简介、曲目）、点赞、评论与关注关系保存在云端并对其他登录用户公开可见；未发布的本地歌单不会上传社区。删除账号会一并删除你的社区歌单、评论、点赞与关注。",
                "· 创意工坊（Supabase）：你主动投稿的主题配色或 LX 脚本正文、标题、简介与昵称保存在云端并公开可见，任何人可凭分享码安装；未投稿的本地主题/脚本不会上传。登录用户安装工坊投稿时会记录一条安装计数（同一人只算一次），未登录安装不记录。可在工坊「我的投稿」删除自己的投稿。",
                "· LX 第三方音源（你导入的脚本）：脚本在隔离沙箱中运行，只能通过宿主通道联网；宿主只允许 http/https 公网地址，拦截本机/内网/保留地址并校验域名解析结果。脚本会向其配置的服务发送搜索关键词、歌曲 ID 等请求，脚本本身是第三方代码，其数据处理不受本应用控制，只导入你信任的来源；App 不内置任何 LX 来源。",
                "· 明文 http 残留：个别平台 CDN 播放直链、你自配的局域网音乐服务、LX 脚本与部分播客源可能只有 http，相关公开内容请求可能明文传输（同网络他人理论上可见请求内容）；登录凭据、令牌与带凭据的请求只走 https 或局域网地址，公网明文会被拒绝。",
                "· 账号云同步（Supabase，仅登录后）：登录由 Supabase Auth 校验（用户名+密码、邮箱登录链接或邮箱验证码；登录链接与本机发起记录绑定，他人发来的链接无法把你登进别人的账号）；收藏、歌单、播放统计、普通设置、主题、昵称与头像链接保存在 Supabase 数据库中，本地选图头像在云端头像存储准备好时上传到 Supabase 存储；数据库访问规则限定为仅本人账号可读写，头像图片链接可公开打开。退出登录只清本机会话、不删除云端数据；不登录则不会发起账号同步连接。",
                "· 检查更新：向 Flyme Music 官方站点查询最新版本号，不附带个人数据。",
                "上述第三方服务可能记录其服务器日志（如 IP 地址、请求时间），该等处理由各服务方按其自身政策进行，不受本应用控制。",
            ))
        }
        item {
            Chapter("四、权限用途说明", listOf(
                "应用在 AndroidManifest 中共声明 19 项权限（不含精确位置），逐项用途与关闭影响见「权限与数据清单」，要点如下：",
                "· 网络与网络状态（INTERNET、ACCESS_NETWORK_STATE）：搜索、播放、歌词、AI 对话、天气与检查更新；网络状态用于判断是否 WiFi（仅 WiFi 下载）。",
                "· 通知与前台服务（POST_NOTIFICATIONS、FOREGROUND_SERVICE 及媒体播放/数据同步/特殊用途三类）：播放控制通知、后台播放、离线下载保活与桌面歌词悬浮窗保活，不推送营销内容。",
                "· 读取音频文件（READ_MEDIA_AUDIO）：扫描并播放设备中的本地音乐，仅在使用本地音乐功能时申请。",
                "· 麦克风（RECORD_AUDIO）：AI 语音输入、哼唱找歌与听歌识曲，仅点击后录音，不后台录音；识曲录音暂存为 WAV，上传条件见第三章。",
                "· 粗略定位（ACCESS_COARSE_LOCATION）：天气电台查天气、听歌足迹反查城市名；拒绝后可手动选城市。",
                "· 悬浮窗（SYSTEM_ALERT_WINDOW）：桌面歌词悬浮窗，须你在系统设置中手动授予，应用无法代开。",
                "· 运动识别（ACTIVITY_RECOGNITION）：跑步场景的步频检测，仅在该功能中使用。",
                "· 身体传感器（BODY_SENSORS）：跑步场景读取设备心率传感器（若有）按心率选歌，仅在该页打开时读取，不记录不上传；也可手动输入心率。",
                "· 设置壁纸（SET_WALLPAPER）：把歌词海报一键设为桌面/锁屏壁纸。",
                "· 震动（VIBRATE）：专注阶段结束等触觉提示。",
                "· 安装应用（REQUEST_INSTALL_PACKAGES）：自更新下载新版 APK 后拉起系统安装，须你在系统设置中允许，安装前系统会再次确认。",
                "· 生物识别（USE_BIOMETRIC）：应用锁的指纹/面容解锁，生物特征由系统校验，应用不读取也不保存生物特征数据。",
                "· 精确闹钟与开机广播（SCHEDULE_EXACT_ALARM、RECEIVE_BOOT_COMPLETED）：自动化任务（起床电台/睡眠暂停/下载清理/新歌检查）到点执行与开机后恢复排程；四项默认全关、逐项开启，精确闹钟须你在系统设置授予，未授时任务可能延迟。",
            ))
        }
        item {
            Chapter("五、数据存储与删除", listOf(
                "收藏、歌单、历史、设置与 AI 对话等数据保存在应用私有目录，其他应用无法访问；例外是离线下载的歌曲、封面与歌词保存在手机公共目录（Music/FlymeMusic 等），文件管理器可见、其他应用可能访问。你可以通过以下方式删除数据：",
                "· 在「权限与数据清单」中逐项清理收藏、历史、统计、搜索记录、AI 对话与缓存；",
                "· 在系统设置中清除应用数据，将删除私有目录全部数据与设置（公共目录下载文件保留）；",
                "· 卸载应用将删除其私有目录全部数据，包括加密保存的 API Key 与识曲暂存录音；公共目录 Music/FlymeMusic 等处的下载文件不会随卸载删除，如需删除请在文件管理器中手动处理，或先在下载页删除已下载歌曲。",
                "· 在下载页删除已下载歌曲会同时删除私有副本与公共目录副本。",
                "账号云端数据：退出登录不会删除云端收藏、歌单与统计，重新登录可继续同步；如需彻底删除，在账号页点「删除账号」即可删除云端账号本身及同步、社区与头像数据（本地收藏歌单保留）。若服务端删除接口尚未部署，应用会先删云端数据行并如实提示账号本身待管理员处理，绝不假报已注销。",
                "应用支持将收藏、歌单与普通设置导出为 JSON 备份文件（白名单导出：不含 API Key、服务器地址、同意记录、应用锁、访客与隐私标记等敏感配置）；恢复时只导入认识的普通设置，未知与敏感键跳过并保留本机现有值，任一步失败整份回滚。Android 系统自动备份已关闭（会话与设置不进系统云备份），换机请用 App 内备份。备份文件的保管由你自行负责。",
            ))
        }
        item {
            Chapter("六、第三方服务清单", listOf(
                "· 网易云音乐、QQ 音乐、Joox、酷狗音乐、酷我音乐、咪咕音乐、汽水音乐、Bilibili、5sing：音乐内容与接口服务。",
                "· GD Studio、Meting 兼容接口（api.qijieya.cn）：播放链接聚合解析。",
                "· go-music-api（开源组件，内嵌运行）：多平台音乐接口聚合，详见「开源许可」。",
                "· AI 模型服务商：由你自行配置，或使用 Flyme Music 内置云端通道。",
                "· Open-Meteo：天气与城市地理编码服务（天气电台）。",
                "· AudD：听歌识曲识别服务（仅在你填写 token 并点击识别时上传录音）。",
                "· Supabase：一起听实时同步与公开大厅（仅在使用一起听时连接）、可选账号的登录与云同步、歌单社区（仅在你登录并使用时连接）。",
                "· 你导入的 LX 音源脚本所请求的服务：由脚本配置决定，见第三章。",
                "我们不对第三方服务的可用性与数据处理承担责任，建议你查阅其各自的隐私政策。",
            ))
        }
        item {
            Chapter("七、未成年人保护", listOf(
                "本应用面向一般用户，不专门面向未成年人收集信息。未成年人应在监护人指导下使用；" +
                    "如监护人发现未成年人在未经同意的情况下使用了需要填写 API Key 等涉及付费服务的功能，" +
                    "可通过本政策末尾的联系方式与我们联系，或直接在设备上清除应用数据。",
            ))
        }
        item {
            Chapter("八、政策更新", listOf(
                "当应用功能或数据处理方式发生重要变化时，我们会更新本政策并调整版本号与生效日期。" +
                    "更新后的政策将在应用内「隐私政策」页面公布，继续使用应用即表示你接受更新后的政策。" +
                    "重大变更（如新增数据收集类型）会以更显著的方式提示。",
            ))
        }
        item {
            Chapter("九、联系我们", listOf(
                "如对本隐私政策或数据处理有任何疑问、意见或删除请求，请通过以下方式联系开发者：",
                "· 邮箱：$CONTACT_EMAIL",
                "· 官方网站：flyme-music-android.pages.dev",
                "· GitHub：github.com/XTH-LOVE/FlymeMusic-Android（可提交 Issue）",
                "我们会在合理期限内回复你的请求。",
            ))
        }
    }
}

// ---------- 3. 用户协议 ----------

@Composable
fun TermsPage(vm: AppViewModel, onBack: (() -> Unit)? = null) {
    DocScaffold(vm, "用户协议", onBack = onBack) {
        item {
            DocHeader(
                "Flyme Music 用户协议",
                "欢迎使用 Flyme Music。本协议是你与开发者 XTH-LOVE 之间关于" +
                    "使用本应用的约定。使用本应用即表示你已阅读并同意本协议与《隐私政策》。" +
                    "如不同意，请停止使用并卸载本应用。",
            )
        }
        item {
            Chapter("一、服务说明", listOf(
                "Flyme Music 是一款音乐播放工具，提供多平台音乐搜索与播放、歌单管理、歌词展示、" +
                    "听歌统计、本地音乐播放与 AI 音乐助手等功能。应用本身不生产音乐内容（离线下载是你主动把歌曲保存在自己设备上），" +
                    "歌曲的搜索结果、播放链接与歌词均来自各音乐平台及聚合解析接口，音频由你的设备" +
                    "直接从各平台 CDN 获取。",
                "应用为个人开发者的免费作品，不提供任何形式的付费会员或增值服务；" +
                    "AI 助手自备模型功能所产生的费用由你与所选服务商结算，与本应用无关。",
            ))
        }
        item {
            Chapter("二、音源与版权声明", listOf(
                "· 本应用展示与播放的歌曲、歌词、封面、歌手与专辑信息，其著作权及相关权利归各音乐平台、唱片公司、词曲作者等权利人所有。",
                "· 本应用仅提供聚合检索与解析工具；除你主动使用离线下载、把歌曲文件保存在自己设备上供个人聆听外，不对音乐内容进行复制、存储、转码或再分发，不主张任何音乐内容的权利。离线下载文件保存在手机公共目录 Music/FlymeMusic，请勿传播。",
                "· 你应通过合法途径使用音乐内容，遵守各音乐平台的服务条款；因使用本应用播放内容产生的版权问题，由使用者自行承担。",
                "· 如你是权利人，认为本应用的聚合方式侵害了你的合法权益，请通过 $CONTACT_EMAIL 联系我们并提供权属证明，我们将及时核查并处理，包括调整或移除相关聚合渠道。",
            ))
        }
        item {
            Chapter("三、用户行为规范", listOf(
                "使用本应用时，你同意不从事以下行为：",
                "· 利用本应用批量抓取、下载或传播受版权保护的音乐内容，或将其用于商业用途；",
                "· 对应用进行反向工程以绕过版权保护措施，或将内嵌组件用于对外提供音乐解析服务；",
                "· 利用 AI 助手生成违法、侵权或侵害他人权益的内容；",
                "· 干扰、破坏应用或第三方接口的正常运行，包括高频恶意请求；",
                "· 在歌单社区、一起听聊天等公开区域发布违法、侵权或侵害他人权益的内容；你发布到社区的歌单、评论与公开房间信息对其他用户可见，请勿包含个人敏感信息；",
                "· 导入来路不明的 LX 音源脚本并将其用于绕过版权保护或探测他人网络；脚本的合法性与安全性由导入者自行负责。",
                "因违反上述规范产生的后果由你自行承担；我们有权在必要时限制或停止相关功能。",
            ))
        }
        item {
            Chapter("四、AI 生成内容说明", listOf(
                "AI 助手的回复由大语言模型生成，可能存在不准确、不完整或过时的情况，不构成专业建议。" +
                    "助手推荐的歌曲均来自真实音源搜索结果；涉及歌词解读、音乐知识等内容仅供参考。" +
                    "请勿向 AI 助手输入敏感个人信息；你自行配置模型服务时，数据处理遵循该服务商的条款。",
            ))
        }
        item {
            Chapter("五、免责声明", listOf(
                "· 本应用按「现状」提供。第三方接口可能随时变更、限流或停止服务，导致部分音源暂时不可用，我们会尽力通过多接口回落保障可用性，但不保证服务不间断。",
                "· 因网络环境、设备兼容、第三方服务故障等原因造成的功能异常或数据丢失（本地数据请自行备份），开发者不承担责任。",
                "· 在法律允许的范围内，开发者不对使用本应用产生的间接损失承担责任。",
            ))
        }
        item {
            Chapter("六、协议变更", listOf(
                "我们可能根据功能变化与法律法规要求更新本协议，更新后将在应用内公布并调整版本号与生效日期。" +
                    "继续使用应用即表示接受更新后的协议；如不同意更新内容，请停止使用并卸载应用。",
            ))
        }
        item {
            Chapter("七、联系我们", listOf(
                "· 邮箱：$CONTACT_EMAIL",
                "· 官方网站：flyme-music-android.pages.dev",
                "· GitHub：github.com/XTH-LOVE/FlymeMusic-Android",
            ))
        }
    }
}

// ---------- 4. 开源许可 ----------

private data class LicenseItem(
    val name: String, val license: String, val desc: String, val summary: String,
)

private val LICENSES = listOf(
    LicenseItem(
        "go-music-api / music-lib", "AGPL-3.0",
        "内嵌多平台音乐服务组件（gomobile 编译）",
        "本应用内嵌了 go-music-api 及其底层库 music-lib（作者 guohuiyuan），" +
            "以 GNU Affero 通用公共许可证第 3 版（AGPL-3.0）授权。" +
            "依据 AGPL-3.0，你有权获取本应用中该组件的对应源代码（含移动端封装修改）。" +
            "获取方式与当前补齐状态见本应用仓库的 docs/AGPL_CORRESPONDING_SOURCE.md" +
            "（github.com/XTH-LOVE/FlymeMusic-Android）；" +
            "也可通过 $CONTACT_EMAIL 索取，注明 App 版本。" +
            "该组件按「现状」提供，不附带任何担保。",
    ),
    LicenseItem(
        "Jetpack Compose", "Apache-2.0",
        "声明式 UI 工具包（AndroidX）",
        "Copyright The Android Open Source Project. " +
            "Licensed under the Apache License, Version 2.0. " +
            "你可以自由使用、复制、修改与分发，须保留版权与许可声明；按「现状」提供，不附带担保。",
    ),
    LicenseItem(
        "AndroidX Media3", "Apache-2.0",
        "媒体播放框架（ExoPlayer / MediaSession）",
        "Copyright The Android Open Source Project. " +
            "Licensed under the Apache License, Version 2.0. " +
            "你可以自由使用、复制、修改与分发，须保留版权与许可声明；按「现状」提供，不附带担保。",
    ),
    LicenseItem(
        "AndroidX Core / Activity / Lifecycle", "Apache-2.0",
        "Android 基础支持库",
        "Copyright The Android Open Source Project. " +
            "Licensed under the Apache License, Version 2.0. " +
            "你可以自由使用、复制、修改与分发，须保留版权与许可声明；按「现状」提供，不附带担保。",
    ),
    LicenseItem(
        "Kotlin / Kotlinx Coroutines", "Apache-2.0",
        "编程语言标准库与协程库（JetBrains）",
        "Copyright JetBrains s.r.o. Licensed under the Apache License, Version 2.0. " +
            "你可以自由使用、复制、修改与分发，须保留版权与许可声明；按「现状」提供，不附带担保。",
    ),
    LicenseItem(
        "Coil", "Apache-2.0",
        "图片加载库（封面加载）",
        "Copyright Coil Contributors. Licensed under the Apache License, Version 2.0. " +
            "你可以自由使用、复制、修改与分发，须保留版权与许可声明；按「现状」提供，不附带担保。",
    ),
    LicenseItem(
        "AndroidX Palette", "Apache-2.0",
        "封面取色量化库（Google）",
        "Copyright The Android Open Source Project. " +
            "Licensed under the Apache License, Version 2.0. " +
            "你可以自由使用、复制、修改与分发，须保留版权与许可声明；按「现状」提供，不附带担保。",
    ),
    LicenseItem(
        "Material Icons", "Apache-2.0",
        "图标字体与矢量图标（Google）",
        "Copyright Google LLC. Licensed under the Apache License, Version 2.0. " +
            "你可以自由使用、复制、修改与分发，须保留版权与许可声明；按「现状」提供，不附带担保。",
    ),
    LicenseItem(
        "dsh-Go 主题配色", "MIT",
        "六套配色、五套主题包与 OKLCH 推导算法（主题系统）",
        "Copyright 2026 CikeSeven. " +
            "本应用主题系统的六套配色（雾蓝/黛青/暮紫/松石/琥珀/石墨）、" +
            "五套主题包（纸墨书卷/竹韵青瓷/极夜终端/落樱手账/琥珀咖啡馆）" +
            "的配色数值、中性色阶与 OKLCH 推导/对比度守卫算法移植自 " +
            "dsh-Go（ccch1mneyyy/dsh-Go），以 MIT 许可证授权：" +
            "你可以自由使用、复制、修改与分发，须保留版权与许可声明；" +
            "按「现状」提供，不附带担保。本应用未使用其品牌、吉祥物与 Logo。",
    ),
    LicenseItem(
        "Go 语言与标准库", "BSD-3-Clause",
        "内嵌音乐服务的运行时（gomobile）",
        "Copyright The Go Authors. Licensed under the BSD 3-Clause License. " +
            "允许再分发与使用，须保留版权声明与免责声明；不得以版权持有者名义背书。",
    ),
)

@Composable
fun LicensesPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    var selected by remember { mutableStateOf<LicenseItem?>(null) }
    DocScaffold(vm, "开源许可") {
        item {
            DocHeader(
                "开源许可",
                "Flyme Music 站在开源社区的肩膀上。以下为本应用使用的开源组件" +
                    "及其许可证，点击任意一项查看许可摘要。感谢每一位开源作者。",
            )
        }
        item { SectionTitle("重点说明") }
        item {
            val agpl = LICENSES.first()
            FlymeCard(Modifier.fillMaxWidth(), onClick = { selected = agpl }) {
                Column(Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(agpl.name, style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                            modifier = Modifier.weight(1f))
                        MetaChip(agpl.license)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "本应用内嵌的音乐服务组件以 AGPL-3.0 授权。依据该许可证，" +
                            "你有权获取其对应源代码（含移动端封装修改），获取方式见许可摘要。",
                        style = FlymeType.bodySmall, color = c.ink2,
                    )
                }
            }
        }
        item { SectionTitle("全部组件") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                LICENSES.forEachIndexed { i, item ->
                    Row(
                        Modifier.fillMaxWidth().flymeClickable("查看 ${item.name} 许可") { selected = item }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(item.name, style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink)
                            Text(item.desc, style = FlymeType.caption, color = c.ink2)
                        }
                        MetaChip(item.license)
                        Spacer(Modifier.width(6.dp))
                        Text("›", style = FlymeType.titleLarge, color = c.ink3)
                    }
                    if (i < LICENSES.lastIndex) Hairline()
                }
            }
        }
        item {
            Chapter("接口致谢", listOf(
                "· GD Studio 音乐聚合接口与 Meting 兼容接口（api.qijieya.cn）为播放链接解析提供支持，特此致谢。接口本身的可用性与条款由其提供方负责。",
                "· 各音乐平台（网易云音乐、QQ 音乐、Joox、酷狗、酷我、咪咕、汽水音乐、Bilibili、5sing）为内容来源，版权归其各自权利人。",
            ))
        }
    }
    selected?.let { item ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text("${item.name} · ${item.license}") },
            text = { Text(item.summary, style = FlymeType.bodySmall) },
            confirmButton = {
                TextButton(onClick = { selected = null }) { Text("知道了") }
            },
        )
    }
}

// ---------- 5. 权限与数据清单 ----------

private data class PermItem(
    val name: String, val purpose: String, val required: String, val impact: String,
)

private val PERMISSIONS = listOf(
    PermItem("网络访问（INTERNET）", "搜索、播放、歌词、AI 对话、天气与检查更新", "必须",
        "关闭后仅可播放本地音乐与已下载歌曲"),
    PermItem("网络状态（ACCESS_NETWORK_STATE）", "判断当前是否 WiFi（仅 WiFi 下载）", "必须",
        "系统级普通权限，不读取流量内容"),
    PermItem("通知（POST_NOTIFICATIONS）", "播放控制与下载进度通知", "可选",
        "关闭后通知栏无播放控制，不影响播放"),
    PermItem("前台服务（FOREGROUND_SERVICE）", "后台播放、下载与悬浮歌词保活的基础权限", "必须",
        "系统级权限，后台运行所必需"),
    PermItem("前台服务·媒体播放（FOREGROUND_SERVICE_MEDIA_PLAYBACK）",
        "后台播放与锁屏控制", "必须", "系统级权限，后台播放所必需"),
    PermItem("前台服务·数据同步（FOREGROUND_SERVICE_DATA_SYNC）",
        "离线下载保活与进度通知", "必须", "系统级权限，切后台下载不中断所必需"),
    PermItem("前台服务·特殊用途（FOREGROUND_SERVICE_SPECIAL_USE）",
        "桌面歌词悬浮窗保活", "可选", "不用桌面歌词时不会启动该服务"),
    PermItem("读取音频文件（READ_MEDIA_AUDIO）", "扫描并播放设备中的本地音乐", "可选",
        "关闭后本地音乐不可用，在线功能不受影响"),
    PermItem("麦克风（RECORD_AUDIO）",
        "AI 语音输入、哼唱找歌、听歌识曲；识曲录音暂存 WAV，填 AudD token 并点识别才上传",
        "可选", "关闭后不能语音/哼唱/识曲，可打字交流；不后台录音"),
    PermItem("粗略定位（ACCESS_COARSE_LOCATION）",
        "天气电台查天气（坐标发 Open-Meteo）、听歌足迹反查城市名；不申请精确位置",
        "可选", "关闭后手动选城市，足迹可手动记录，不影响听歌"),
    PermItem("悬浮窗（SYSTEM_ALERT_WINDOW）", "桌面歌词悬浮窗，须在系统设置手动授予", "可选",
        "关闭后无桌面歌词，锁屏与通知栏歌词不受影响"),
    PermItem("运动识别（ACTIVITY_RECOGNITION）", "跑步场景步频检测", "可选",
        "关闭后跑步场景无法测步频，其他功能不受影响"),
    PermItem("身体传感器（BODY_SENSORS）", "跑步场景心率传感器实测（设备有该传感器时）", "可选",
        "关闭后心率改为手动输入，其他功能不受影响"),
    PermItem("设置壁纸（SET_WALLPAPER）", "歌词海报一键设为桌面/锁屏壁纸", "可选",
        "系统级普通权限，仅在你点设置壁纸时使用"),
    PermItem("震动（VIBRATE）", "专注阶段结束等触觉提示", "可选",
        "系统级普通权限，可在功能设置中关闭提示"),
    PermItem("安装应用（REQUEST_INSTALL_PACKAGES）",
        "自更新下载新版 APK 后拉起系统安装，须在系统设置允许", "可选",
        "关闭后需手动下载安装新版，不影响使用"),
    PermItem("生物识别（USE_BIOMETRIC）",
        "应用锁指纹/面容解锁，生物特征由系统校验、应用不保存", "可选",
        "关闭后应用锁只用 PIN 解锁"),
    PermItem("精确闹钟（SCHEDULE_EXACT_ALARM）",
        "自动化任务准时执行（起床电台等），须在系统设置授予", "可选",
        "未授时自动化任务可能被系统延迟几分钟"),
    PermItem("开机广播（RECEIVE_BOOT_COMPLETED）",
        "开机后恢复自动化任务排程", "可选",
        "系统级普通权限，只做重排闹钟"),
)

@Composable
fun PermissionsDataPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()
    val events by vm.store.events.collectAsState()
    val userPlaylists by vm.store.userPlaylists.collectAsState()
    val saved by vm.store.savedPlaylists.collectAsState()
    val searchHistory by vm.store.searchHistory.collectAsState()
    val conversations by vm.ai.aiStore.conversations.collectAsState()
    var cacheBytes by remember { mutableLongStateOf(0L) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        cacheBytes = withContext(Dispatchers.IO) { dirSize(context.cacheDir) }
    }
    var confirmClear by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    DocScaffold(vm, "权限与数据清单") {
        item {
            DocHeader(
                "权限与数据清单",
                "应用在清单中声明的 19 项权限、保存在本机的每一类数据，都在这里" +
                    "逐项列明。你可以随时清理本地数据，清理后不可恢复。",
            )
        }
        item { SectionTitle("权限清单") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                PERMISSIONS.forEachIndexed { i, p ->
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(p.name, style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                modifier = Modifier.weight(1f))
                            MetaChip(p.required)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text("用途：${p.purpose}", style = FlymeType.caption, color = c.ink2)
                        Text("关闭影响：${p.impact}", style = FlymeType.caption, color = c.ink2)
                    }
                    if (i < PERMISSIONS.lastIndex) Hairline()
                }
            }
        }
        item { SectionTitle("本地数据清单") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                InfoRow("收藏歌曲", "${favorites.size} 首")
                Hairline()
                InfoRow("自建歌单", "${userPlaylists.size} 个")
                Hairline()
                InfoRow("收藏的在线歌单", "${saved.size} 个")
                Hairline()
                InfoRow("最近播放", "${recents.size} 首")
                Hairline()
                InfoRow("播放统计记录", "${events.size} 条")
                Hairline()
                InfoRow("搜索历史", "${searchHistory.size} 条")
                Hairline()
                InfoRow("AI 对话", "${conversations.size} 个")
                Hairline()
                InfoRow("模型 API Key", "加密保存在本机")
                Hairline()
                InfoRow("数据文件占用", formatBytes(vm.store.storageBytes()))
                Hairline()
                InfoRow("缓存占用", formatBytes(cacheBytes))
            }
        }
        item { SectionTitle("清理数据") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.CleaningServices, "清理缓存", "封面、歌词与接口缓存，不影响收藏") {
                    scope.launch {
                        cacheBytes = withContext(Dispatchers.IO) {
                            context.cacheDir.deleteRecursively()
                            dirSize(context.cacheDir)
                        }
                        vm.toast("缓存已清理")
                    }
                }
                Hairline(68)
                EntryRow(Icons.Outlined.Schedule, "清空播放历史", "最近播放列表，统计数据保留") {
                    confirmClear = "播放历史" to {
                        vm.store.clearRecents(); vm.toast("播放历史已清空")
                    }
                }
                Hairline(68)
                EntryRow(Icons.Outlined.Search, "清空搜索历史", "全部搜索关键词") {
                    confirmClear = "搜索历史" to {
                        vm.store.clearSearchHistory(); vm.toast("搜索历史已清空")
                    }
                }
                Hairline(68)
                EntryRow(Icons.Outlined.BarChart, "清空听歌统计", "播放次数、时长与时光机数据") {
                    confirmClear = "听歌统计" to {
                        vm.store.clearEvents(); vm.toast("听歌统计已清空")
                    }
                }
                Hairline(68)
                EntryRow(Icons.Outlined.AutoAwesome, "清空 AI 对话", "全部对话记录，模型配置保留") {
                    confirmClear = "AI 对话" to {
                        vm.ai.aiStore.clearConversations(); vm.toast("AI 对话已清空")
                    }
                }
                Hairline(68)
                EntryRow(Icons.Outlined.Key, "删除全部 API Key", "加密保存的模型密钥，配置保留") {
                    confirmClear = "全部 API Key" to {
                        vm.ai.aiStore.keys.clearAll(); vm.toast("API Key 已删除")
                    }
                }
                Hairline(68)
                EntryRow(Icons.Outlined.FavoriteBorder, "清空收藏与歌单", "收藏歌曲、自建与收藏的歌单") {
                    confirmClear = "收藏与歌单" to {
                        vm.store.clearFavorites()
                        vm.store.clearUserPlaylists()
                        vm.store.clearSavedPlaylists()
                        vm.toast("收藏与歌单已清空")
                    }
                }
            }
        }
        item {
            Chapter("说明", listOf(
                "以上数据保存在应用私有目录，其他应用无法访问；离线下载的歌曲在公共目录 Music/FlymeMusic，不在此清单内。" +
                    "在系统设置中清除应用数据或卸载应用，将删除私有目录全部数据，公共目录下载文件需手动删除。" +
                    "建议在清理收藏与歌单前，先在「存储管理」中导出备份。",
            ))
        }
    }

    confirmClear?.let { (label, action) ->
        AlertDialog(
            onDismissRequest = { confirmClear = null },
            title = { Text("清空$label？") },
            text = { Text("此操作不可恢复。", style = FlymeType.bodySmall) },
            confirmButton = {
                TextButton(onClick = { action(); confirmClear = null }) {
                    Text("清空", color = c.warn)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = null }) { Text("取消") }
            },
        )
    }
}

// ---------- 6. 使用注意事项 / 常见问题 ----------

private data class FaqItem(val q: String, val a: String)

private val FAQS = listOf(
    FaqItem(
        "歌曲播放不了，或提示音源被拦截？",
        "多为网络出口被音乐平台或聚合接口风控。先关闭 VPN 或切换节点再试；" +
            "也可以切换 Wi-Fi / 移动数据。应用会在多个解析通道之间" +
            "官方接口之间自动择优与回落，多数情况下换个网络即可恢复。",
    ),
    FaqItem(
        "搜索不到歌曲，或结果很少？",
        "确认关键词无误后，可切换音源筛选（网易云 / QQ / Joox / 酷狗等）分别搜索；" +
            "部分歌曲因版权或地区限制在某些平台不可见，换一个平台通常能找到。" +
            "AI 助手也能帮你跨平台找歌。",
    ),
    FaqItem(
        "无损音质是怎么回事？",
        "在设置「默认音质」中选择「无损优先」后，应用会优先请求 FLAC 等无损档位，" +
            "接口不支持时自动回落到 320k 等档位。无损文件体积较大，" +
            "建议在 Wi-Fi 下使用；播放页会显示实际命中的通道与音质。",
    ),
    FaqItem(
        "AI 助手怎么配置自己的模型？",
        "打开 AI 助手，点顶部模型名称进入模型设置：选择服务商（通义千问、DeepSeek、" +
            "OpenAI 兼容、Ollama 等）后填入 API Key，模型列表会自动拉取，点选即可。" +
            "Key 经系统加密保存在本机。不配置也能直接使用内置云端助手。",
    ),
    FaqItem(
        "后台播放被系统杀掉？",
        "请在系统设置中将 Flyme Music 加入电池优化白名单，并允许自启动与后台运行" +
            "（不同品牌路径略有差异，一般在「设置 → 应用 → Flyme Music → 电池」中）。" +
            "同时确保通知权限开启，播放控制通知有助于系统保留播放进程。",
    ),
    FaqItem(
        "流量消耗大吗？",
        "音频直接从各平台 CDN 拉取：128k 约每小时 56MB，320k 约每小时 140MB，" +
            "无损约每小时 300MB 以上。移动数据下建议选择 192k 或 320k，" +
            "封面与歌词会缓存，重复播放同一首歌更省流量。",
    ),
    FaqItem(
        "歌词不对或没有歌词？",
        "歌词来自各平台接口，个别歌曲可能无词或版本不匹配。可在播放页切换歌词来源，" +
            "或使用歌词偏移微调同步。AI 助手分析歌词时使用的是真实歌词文本，无词时会如实告知。",
    ),
    FaqItem(
        "收藏和歌单会丢吗？",
        "数据保存在本机，卸载或清除应用数据会删除本机数据。登录账号并同步后，" +
            "换机登录同一邮箱即可恢复收藏、歌单与统计；也可以定期在「存储管理」中" +
            "导出 JSON 备份手动迁移（备份不含 API Key，需重新填写）。",
    ),
    FaqItem(
        "账号和云同步怎么用？",
        "在「我的」或设置里打开「账号与同步」，可用用户名+密码、邮箱登录链接或邮箱验证码登录，" +
            "收藏、歌单、统计、设置与主题会自动同步。账号完全可选：不登录本地功能" +
            "全部可用，数据不上云；也可以继续用备份导出/导入手动迁移。",
    ),
)

@Composable
fun FaqPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    var expanded by remember { mutableStateOf<Int?>(0) }
    DocScaffold(vm, "使用注意事项") {
        item {
            DocHeader(
                "使用注意事项",
                "常见问题与排查方法。多数播放问题与网络出口有关，" +
                    "先换网络或关 VPN 再试，往往就能解决。",
            )
        }
        item { SectionTitle("常见问题") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                FAQS.forEachIndexed { i, faq ->
                    Column(
                        Modifier.fillMaxWidth().flymeClickable(
                            faq.q, selected = expanded == i,
                        ) {
                            expanded = if (expanded == i) null else i
                        }.padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(faq.q, style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                                modifier = Modifier.weight(1f))
                            Icon(
                                if (expanded == i) Icons.Outlined.ExpandLess
                                else Icons.Outlined.ExpandMore,
                                null, tint = c.ink3, modifier = Modifier.size(22.dp),
                            )
                        }
                        if (expanded == i) {
                            Spacer(Modifier.height(8.dp))
                            Text(faq.a, style = FlymeType.bodySmall, color = c.ink2)
                        }
                    }
                    if (i < FAQS.lastIndex) Hairline()
                }
            }
        }
        item { SectionTitle("注意事项清单") }
        item {
            Chapter("使用前请知悉", listOf(
                "· 歌曲版权归各音乐平台及权利人所有，本应用仅提供聚合检索与播放工具。",
                "· 第三方接口可能限流或变更，个别音源暂时不可用属正常现象，应用会自动切换备用接口。",
                "· AI 回复由模型生成，可能不准确；推荐歌曲来自真实音源，请以实际播放为准。",
                "· 自备模型 API Key 产生的费用由你与服务商结算，请妥善保管密钥，不要分享给他人。",
                "· 本地数据请定期备份，卸载应用前先导出备份。",
                "· 长时间大音量听歌可能损伤听力，建议音量不超过最大音量的 60%。",
            ))
        }
    }
}

// ---------- 7. 致谢与鸣谢 ----------

@Composable
fun CreditsPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    DocScaffold(vm, "致谢与鸣谢") {
        item {
            DocHeader(
                "致谢与鸣谢",
                "Flyme Music 的诞生离不开开源社区与各位接口提供方的无私分享。" +
                    "在此向所有为这款应用提供支持的项目与朋友致以诚挚感谢。",
            )
        }
        item { SectionTitle("音源与接口") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                val rows = listOf(
                    "go-music-api / music-lib" to "多平台音乐接口聚合（AGPL-3.0），内嵌运行",
                    "GD Studio" to "音乐聚合解析接口",
                    "Meting 兼容接口" to "api.qijieya.cn，网易云与 QQ 解析支持",
                    "各音乐平台" to "网易云音乐、QQ 音乐、Joox、酷狗、酷我、咪咕、汽水音乐、Bilibili、5sing",
                )
                rows.forEachIndexed { i, (name, desc) ->
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 13.dp)) {
                        Text(name, style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink)
                        Text(desc, style = FlymeType.caption, color = c.ink2)
                    }
                    if (i < rows.lastIndex) Hairline()
                }
            }
        }
        item { SectionTitle("开源项目") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                val rows = listOf(
                    "Jetpack Compose / Media3" to "Android 官方 UI 与媒体框架",
                    "Kotlin 与协程" to "JetBrains 出品的语言与异步库",
                    "Coil" to "图片加载库",
                    "Go 与 gomobile" to "让音乐服务跑进手机的工具链",
                )
                rows.forEachIndexed { i, (name, desc) ->
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 13.dp)) {
                        Text(name, style = FlymeType.cardTitle,
                            fontWeight = FontWeight.SemiBold, color = c.ink)
                        Text(desc, style = FlymeType.caption, color = c.ink2)
                    }
                    if (i < rows.lastIndex) Hairline()
                }
            }
        }
        item {
            Chapter("设计灵感", listOf(
                "界面设计受现代移动操作系统设计语言启发：空气感浅底、近白大圆角卡片、" +
                    "浮动玻璃控件层与克制的排版层级，追求简洁、优雅与精致。" +
                    "本应用未使用任何第三方的商标、标志与素材。",
            ))
        }
        item {
            Chapter("特别感谢", listOf(
                "感谢每一位使用 Flyme Music 并反馈问题的朋友。你的每一次反馈，" +
                    "都让这款应用变得更好。欢迎通过 GitHub 或邮箱继续与我们交流。",
            ))
        }
        item {
            Spacer(Modifier.height(20.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(Icons.Outlined.Link, "官方网站", "flyme-music-android.pages.dev") {
                    openUrl(context, OFFICIAL_SITE_URL)
                }
                Hairline(68)
                EntryRow(Icons.Outlined.Code, "GitHub 仓库", "github.com/XTH-LOVE/FlymeMusic-Android") {
                    openUrl(context, GITHUB_URL)
                }
                Hairline(68)
                EntryRow(Icons.Outlined.MailOutline, "联系开发者", CONTACT_EMAIL) {
                    openUrl(context, "mailto:$CONTACT_EMAIL")
                }
            }
        }
    }
}
