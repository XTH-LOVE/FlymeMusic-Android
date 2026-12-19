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
import androidx.compose.runtime.*
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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
    val content = rememberContentStore()
    var showFeatureSearch by remember { mutableStateOf(false) }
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
            !vm.store.birthdaySet -> "设置生日，当天送祝福和专属歌单"
            vm.store.isBirthdayToday() -> "今天生日，祝福和专属歌单已备好"
            else -> "生日专属歌单 · 距生日 ${vm.store.daysUntilBirthday()} 天"
        }
    }
    val carHint = androidx.compose.runtime.remember(settingsVer) {
        if (vm.store.carModeLastOn) "大字大按钮少看屏幕 · 上次开过"
        else "大字大按钮，驾驶时少看屏幕"
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "听歌小玩法")
            Text(
                "给声音做旧、学歌词，或换到车载与共听场景。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(12.dp))
            FeatureSearchBar { showFeatureSearch = true }
            if (showFeatureSearch) {
                FeatureSearchSheet(vm) { showFeatureSearch = false }
            }
            Spacer(Modifier.height(16.dp))
            FlymeCard(Modifier.fillMaxWidth()) {
                HubGroupLabel("音效与学习", first = true)
                EntryRow(
                    Icons.Outlined.Album, "黑胶复古",
                    if (vinylOn) "给歌曲加黑胶噼啪声 · 已开启"
                    else "给老歌加黑胶噼啪声和高频滚降",
                ) { content.recordFeatureUse("vinyl"); vm.navigate(BatchBVinyl) }
                EntryRow(
                    Icons.Outlined.Translate, "歌词对照学习",
                    if (vocabCount > 0) "逐行对照跟读学生词 · 生词本 $vocabCount 个"
                    else "逐行原文翻译对照，点行跟读收藏生词",
                ) { content.recordFeatureUse("lyric-study"); vm.navigate(BatchBLyricStudy) }
                HubGroupLabel("日子与场景")
                EntryRow(
                    Icons.Outlined.Cake, "生日歌单", birthdayHint,
                ) { content.recordFeatureUse("birthday"); vm.navigate(BatchBBirthday) }
                EntryRow(
                    Icons.Outlined.DirectionsCar, "车载大字", carHint,
                ) { content.recordFeatureUse("car-mode"); vm.navigate(BatchBCarMode) }
                EntryRow(
                    Icons.Outlined.Groups, "静默共听",
                    if (together.room != null) "安静看一起听同步状态 · 同步中"
                    else "安静看一起听状态，不聊天不打扰",
                ) { content.recordFeatureUse("quiet-together"); vm.navigate(BatchBQuietTogether) }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "静默共听只展示一起听的同步状态；歌词无翻译数据时会明说。",
                style = FlymeType.micro, color = c.ink3,
            )
        }
    }
}

/** 41–45 页内共用小注（与 SceneNote 同风格，独立命名防跨组耦合）。 */
@Composable
internal fun BatchBNote(text: String) {
    val c = LocalFlyme.current
    Text(text, style = FlymeType.micro, color = c.ink3)
}

@Composable
internal fun BatchBCardTitle(text: String) {
    val c = LocalFlyme.current
    Text(
        text, style = FlymeType.cardTitle,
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
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, style = FlymeType.cardTitle,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                color = c.ink,
            )
            if (hint.isNotBlank()) {
                Text(hint, style = FlymeType.caption, color = c.ink2)
            }
        }
        androidx.compose.material3.Switch(
            checked = checked,
            modifier = Modifier.a11ySwitch(title, checked),
            onCheckedChange = onCheckedChange,
            colors = androidx.compose.material3.SwitchDefaults.colors(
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
