package com.xthlove.flymemusic.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.SceneTogetherSession
import com.xthlove.flymemusic.data.birthdaySet
import com.xthlove.flymemusic.data.carModeLastOn
import com.xthlove.flymemusic.data.daysUntilBirthday
import com.xthlove.flymemusic.data.isBirthdayToday
import com.xthlove.flymemusic.data.vinylEnabled
import com.xthlove.flymemusic.data.vocabWords

/**
 * 第四批 B（41–45）路由。Screen 为 sealed interface，同包同模块内
 * 扩展，与 SceneHubPage / ContentPages 同一套路；本文件不改
 * AppState.kt / AppRoot.kt，协调者按交付报告的接入点统一接线：
 * AppRoot 的 when 里加 6 个分支，「我的」或场景中心加一行进
 * [BatchBHub]，发现页顶部插 [BirthdayHomeCard]。
 */
data object BatchBHub : Screen
/** 41 老歌黑胶复古音效。 */
data object BatchBVinyl : Screen
/** 42 歌词翻译对照学习。 */
data object BatchBLyricStudy : Screen
/** 43 生日歌单。 */
data object BatchBBirthday : Screen
/** 44 车载大字模式。 */
data object BatchBCarMode : Screen
/** 45 静默共听（一起听状态展示层）。 */
data object BatchBQuietTogether : Screen

/** 第四批 B 统一入口页：五项各一行，状态文案读真实设置/会话。 */
@Composable
fun BatchBHubPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val together by SceneTogetherSession.state.collectAsState()
    // settingsVer 变化时重读（子页改完回来立即刷新状态文案）
    val vinylOn = androidx.compose.runtime.remember(settingsVer) { vm.store.vinylEnabled }
    val vocabCount = androidx.compose.runtime.remember(settingsVer) {
        vm.store.vocabWords().size
    }
    val birthdayHint = androidx.compose.runtime.remember(settingsVer) {
        when {
            !vm.store.birthdaySet -> "设置生日，生日当天有祝福和专属歌单"
            vm.store.isBirthdayToday() -> "今天就是你的生日，祝福和歌单已备好"
            else -> "距生日还有 ${vm.store.daysUntilBirthday()} 天，可先预览歌单"
        }
    }
    val carHint = androidx.compose.runtime.remember(settingsVer) {
        if (vm.store.carModeLastOn) "大字大按钮，上次开过，点开继续"
        else "大字大按钮，驾驶时少看屏幕"
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "听歌小玩法")
            Text(
                "黑胶做旧、歌词对照学习、生日歌单、车载大字和静默共听，" +
                    "都用你的真实歌曲与歌词数据。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                EntryRow(
                    Icons.Outlined.Album, "黑胶复古",
                    if (vinylOn) "已开启 · 噼啪噪声与高频滚降叠加中"
                    else "给老歌加盘面噼啪声和高频滚降",
                ) { vm.navigate(BatchBVinyl) }
                EntryRow(
                    Icons.Outlined.Translate, "歌词对照学习",
                    if (vocabCount > 0) "逐行原文/翻译对照 · 生词本 $vocabCount 个"
                    else "逐行原文/翻译对照，点行跟读，收藏生词",
                ) { vm.navigate(BatchBLyricStudy) }
                EntryRow(
                    Icons.Outlined.Cake, "生日歌单", birthdayHint,
                ) { vm.navigate(BatchBBirthday) }
                EntryRow(
                    Icons.Outlined.DirectionsCar, "车载大字", carHint,
                ) { vm.navigate(BatchBCarMode) }
                EntryRow(
                    Icons.Outlined.Groups, "静默共听",
                    if (together.room != null) "一起听同步中 · 点开看房间状态"
                    else "一起听的安静状态页，不聊天不打扰",
                ) { vm.navigate(BatchBQuietTogether) }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "说明：静默共听没有服务器，展示的是链接房间的同步状态，" +
                    "不显示假在线人数；歌词没有翻译数据时会明说。" +
                    "各页内都有如实标注。",
                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
            )
        }
    }
}

/** 41–45 页内共用小注（与 SceneNote 同风格，独立命名防跨组耦合）。 */
@Composable
internal fun BatchBNote(text: String) {
    val c = LocalFlyme.current
    Text(text, fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3)
}

@Composable
internal fun BatchBCardTitle(text: String) {
    val c = LocalFlyme.current
    Text(
        text, fontSize = 16.sp, lineHeight = 20.sp,
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        color = c.ink,
    )
}

/** 开关行（标题 + 说明 + Switch），41/45 共用。 */
@Composable
internal fun BatchBSwitchRow(
    title: String,
    hint: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, fontSize = 16.sp, lineHeight = 20.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                color = c.ink,
            )
            if (hint.isNotBlank()) {
                Text(hint, fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
            }
        }
        androidx.compose.material3.Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = androidx.compose.material3.SwitchDefaults.colors(
                checkedTrackColor = c.ink,
                checkedThumbColor = if (c.dark) {
                    androidx.compose.ui.graphics.Color(0xFF111114)
                } else {
                    androidx.compose.ui.graphics.Color.White
                },
            ),
            modifier = Modifier.semantics {
                contentDescription = "$title 开关"
            },
        )
    }
}
