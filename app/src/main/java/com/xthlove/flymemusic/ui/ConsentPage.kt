package com.xthlove.flymemusic.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 首次进入同意书（用户明确要求，与此前删除的教程引导无关）：
 * 首次启动全屏展示，同意后持久化不再弹；条款重大变更时把
 * [CONSENT_VERSION] +1，老用户下次启动会重新看到并需再次同意。
 * 设置 / 关于里可随时回看（review 模式）。
 *
 * 内容为《隐私政策》《用户协议》要点摘要，全文可点开复用
 * AboutPages 的 PrivacyPage / TermsPage，不另抄一份避免口径漂移。
 */
const val CONSENT_VERSION = 1
private const val CONSENT_DATE = "2026 年 12 月 16 日"
private const val DEVELOPER_NAME = "缐廷华"
private const val DEVELOPER_ID = "XTH-LOVE"
private const val CONTACT_EMAIL_CONSENT = "2678049088@qq.com"

private data class ConsentChapter(val title: String, val body: List<String>)

private val CONSENT_CHAPTERS = listOf(
    ConsentChapter(
        "一、软件介绍",
        listOf(
            "Flyme Music 是由独立开发者 $DEVELOPER_NAME（$DEVELOPER_ID）开发与维护的" +
                "原生音乐播放器，聚合网易云、QQ、Joox、酷狗、酷我、咪咕、汽水、" +
                "Bilibili、5sing 等多平台音源，提供搜索播放、歌单、逐字歌词、" +
                "听歌统计、本地音乐与 AI 音乐助手等功能。",
            "本软件为个人免费作品，没有账号系统、没有广告、没有付费会员。" +
                "软件本身不生产、不存储音乐内容，歌曲与歌词来自各音乐平台及" +
                "聚合解析接口，音频由你的设备直接从各平台 CDN 获取。",
        ),
    ),
    ConsentChapter(
        "二、用户须知与遵守事项",
        listOf(
            "使用本软件，即表示你已阅读并同意《用户协议》与《隐私政策》，并承诺遵守以下事项：",
            "· 合法使用：通过合法途径欣赏音乐，遵守各音乐平台的服务条款与所在地法律法规；",
            "· 不批量抓取、下载或传播受版权保护的音乐内容，不将本软件用于商业用途；",
            "· 不对软件进行反向工程以绕过版权保护措施，不将内嵌组件用于对外提供音乐解析服务；",
            "· 不利用 AI 助手生成违法、侵权或侵害他人权益的内容，不向 AI 输入敏感个人信息；",
            "· 不干扰、破坏软件或第三方接口的正常运行，包括高频恶意请求；",
            "· 妥善保管自行填写的 AI 模型 API Key 与备份文件，相关费用与风险由你自行承担。",
            "违反上述事项产生的后果由使用者自行承担，开发者有权在必要时限制或停止相关功能。",
        ),
    ),
    ConsentChapter(
        "三、隐私与数据说明",
        listOf(
            "· 本地优先：收藏、歌单、播放记录、搜索历史、AI 对话与设置默认只保存在这台手机里，不上传开发者服务器；",
            "· 不收集身份信息：无注册登录，不收集手机号、邮箱、设备唯一标识与位置信息；",
            "· 无广告追踪：未集成广告 SDK、统计分析 SDK 或跨应用追踪组件，不出售、不共享你的个人数据；",
            "· 网络去向：搜索与播放会向音乐平台及聚合解析接口发起请求，内容仅限关键词、歌曲 ID 等必需信息；使用 AI 助手时对话会发送至内置云端通道或你自备的模型服务商；",
            "· API Key 经 Android Keystore 硬件级加密保存在本机，不明文存储、不进入备份文件；",
            "· 你可随时在「权限与数据清单」中清理本地数据，卸载软件将删除其全部本地数据。",
        ),
    ),
    ConsentChapter(
        "四、版权与音源声明",
        listOf(
            "· 歌曲、歌词、封面、歌手与专辑信息的著作权及相关权利，归各音乐平台、" +
                "唱片公司、词曲作者等权利人所有；",
            "· 本软件仅提供聚合检索与解析工具，不对音乐内容进行复制、存储、转码或再分发，" +
                "不主张任何音乐内容的权利；",
            "· 如你是权利人，认为本软件的聚合方式侵害了你的合法权益，请通过 " +
                "$CONTACT_EMAIL_CONSENT 联系开发者并提供权属证明，我们将及时核查处理，" +
                "包括调整或移除相关聚合渠道。",
        ),
    ),
    ConsentChapter(
        "五、免责声明",
        listOf(
            "· 本软件按「现状」提供。第三方接口可能随时变更、限流或停止服务，" +
                "导致部分音源暂时不可用，开发者会尽力通过多接口回落保障可用性，" +
                "但不保证服务不间断；",
            "· AI 助手的回复由大语言模型生成，可能不准确、不完整，不构成专业建议；",
            "· 因网络环境、设备兼容、第三方服务故障等原因造成的功能异常或数据丢失" +
                "（本地数据请自行备份），开发者不承担责任；" +
            "在法律允许的范围内，开发者不对使用本软件产生的间接损失承担责任。",
        ),
    ),
    ConsentChapter(
        "六、未成年人提示",
        listOf(
            "本软件面向一般用户，不专门面向未成年人收集信息。未成年人应在监护人" +
                "指导下使用；涉及填写 API Key 等可能产生费用的功能，须经监护人同意。" +
                "如监护人发现未成年人在未经同意的情况下使用了相关功能，可联系开发者，" +
                "或直接在设备上清除应用数据。",
        ),
    ),
    ConsentChapter(
        "七、条款更新与联系我们",
        listOf(
            "当功能或数据处理方式发生重要变化时，开发者会更新本同意书与相关协议，" +
                "并在下次启动时重新征求你的同意；不同意更新内容时，请停止使用并卸载本软件。",
            "· 开发者：$DEVELOPER_NAME（$DEVELOPER_ID）",
            "· 邮箱：$CONTACT_EMAIL_CONSENT",
            "· 官方网站：flyme-music-android.pages.dev",
            "· GitHub：github.com/XTH-LOVE/FlymeMusic-Android",
        ),
    ),
)

/**
 * 同意书页面。
 * review=false：首次门禁模式，底部「不同意并退出 / 同意并进入」；
 * review=true：设置/关于回看模式，底部单按钮返回，并展示已同意记录。
 */
@Composable
fun ConsentPage(
    vm: AppViewModel,
    review: Boolean,
    onAgree: () -> Unit = {},
    onDisagree: () -> Unit = {},
    onClose: () -> Unit = {},
) {
    val c = LocalFlyme.current
    // 全文覆盖层：privacy / terms / null
    var fullDoc by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = fullDoc != null) { fullDoc = null }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp, top = 16.dp, bottom = 20.dp,
                ),
            ) {
                item {
                    FlymeCard(Modifier.fillMaxWidth(), radius = 28) {
                        Column(
                            Modifier.fillMaxWidth().padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier.size(84.dp).clip(RoundedCornerShape(24.dp))
                                    .background(c.ink),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "♪", fontSize = 40.sp, lineHeight = 51.sp,
                                    color = if (c.dark) Color(0xFF111114) else Color.White,
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            Text(
                                if (review) "用户同意书" else "欢迎使用 Flyme Music",
                                fontSize = 26.sp, lineHeight = 33.sp,
                                fontWeight = FontWeight.Bold, color = c.ink,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "本软件由 $DEVELOPER_NAME（$DEVELOPER_ID）开发\n" +
                                    if (review) "以下是你首次进入时同意的条款内容。"
                                    else "首次进入前，请阅读并同意以下条款。",
                                fontSize = 14.sp, lineHeight = 21.sp, color = c.ink2,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ConsentChip("同意书版本 v$CONSENT_VERSION")
                                ConsentChip("生效日期 $CONSENT_DATE")
                            }
                            if (review && vm.store.consentAcceptedAt.isNotBlank()) {
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    "你已于 ${formatConsentTime(vm.store.consentAcceptedAt)} 同意本条款",
                                    fontSize = 12.sp, lineHeight = 16.sp, color = c.emerald,
                                )
                            }
                        }
                    }
                }

                CONSENT_CHAPTERS.forEach { chapter ->
                    item {
                        FlymeCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                            Column(Modifier.padding(20.dp)) {
                                Text(
                                    chapter.title, fontSize = 17.sp, lineHeight = 22.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                                chapter.body.forEach { para ->
                                    Spacer(Modifier.height(10.dp))
                                    if (para.startsWith("· ")) {
                                        Row {
                                            Text(
                                                "·", fontSize = 15.sp, lineHeight = 23.sp,
                                                color = c.ink3,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                para.drop(2), fontSize = 15.sp,
                                                lineHeight = 23.sp, color = c.ink2,
                                            )
                                        }
                                    } else {
                                        Text(
                                            para, fontSize = 15.sp, lineHeight = 23.sp,
                                            color = c.ink2,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Spacer(Modifier.height(12.dp))
                    FlymeCard(Modifier.fillMaxWidth()) {
                        EntryRow(
                            Icons.Outlined.PrivacyTip, "《隐私政策》全文",
                            "数据如何处理与保护",
                        ) { fullDoc = "privacy" }
                        Box(
                            Modifier.fillMaxWidth().padding(start = 68.dp)
                                .height(0.5.dp).background(c.hairline),
                        )
                        EntryRow(
                            Icons.Outlined.Description, "《用户协议》全文",
                            "服务条款与版权声明",
                        ) { fullDoc = "terms" }
                    }
                }

                item {
                    Spacer(Modifier.height(20.dp))
                    Text(
                        "点击「同意并进入」即表示你已阅读并同意《用户协议》与《隐私政策》，" +
                            "并承诺遵守上述事项。不同意将退出软件。",
                        fontSize = 12.sp, lineHeight = 18.sp, color = c.ink3,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    )
                }
            }

            // 底部按钮栏：玻璃面 + 安全区，门禁模式双按钮
            Column(
                Modifier.fillMaxWidth()
                    .background(c.glass)
                    .border(0.5.dp, c.hairline)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                if (review) {
                    ConsentPrimaryButton("返回") { onClose() }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ConsentSecondaryButton(
                            "不同意并退出", Modifier.weight(1f),
                        ) { onDisagree() }
                        ConsentPrimaryButton(
                            "同意并进入", Modifier.weight(1.4f),
                        ) { onAgree() }
                    }
                }
            }
        }

        // 全文覆盖层：复用隐私政策 / 用户协议页，返回只关覆盖层
        if (fullDoc != null) {
            Box(Modifier.fillMaxSize().background(c.air)) {
                when (fullDoc) {
                    "privacy" -> PrivacyPage(vm, onBack = { fullDoc = null })
                    else -> TermsPage(vm, onBack = { fullDoc = null })
                }
            }
        }
    }
}

@Composable
private fun ConsentChip(text: String) {
    val c = LocalFlyme.current
    Box(
        Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text, fontSize = 12.sp, lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold, color = c.ink2,
        )
    }
}

@Composable
private fun ConsentPrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        modifier.height(52.dp).clip(RoundedCornerShape(999.dp))
            .background(c.inkBrush())
            .flymeClickable(text, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, fontSize = 16.sp, lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold, color = c.onInk,
        )
    }
}

@Composable
private fun ConsentSecondaryButton(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        modifier.height(52.dp).clip(RoundedCornerShape(999.dp))
            .background(c.inset)
            .flymeClickable(text, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, fontSize = 16.sp, lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold, color = c.ink2,
        )
    }
}

private fun formatConsentTime(raw: String): String {
    val ms = raw.toLongOrNull() ?: return raw
    return SimpleDateFormat("yyyy 年 M 月 d 日 HH:mm", Locale.CHINA).format(Date(ms))
}
