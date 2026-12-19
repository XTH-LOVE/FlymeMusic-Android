package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.SceneTogetherRole
import com.xthlove.flymemusic.data.SceneTogetherSession

/**
 * 一起听可见入口组件（协调者接入用，本文件不改 DiscoverPage/PlayerPage）：
 *
 * 首页（DiscoverPage 首个 item、每日推荐/私人 FM 卡片行之后）：
 *   Spacer(Modifier.height(12.dp))
 *   SceneTogetherHomeEntry(vm)
 *
 * 播放页（PlayerPage TopBar 右侧现有空占位 Box(Modifier.size(44.dp)) 处）：
 *   SceneTogetherPlayerButton(vm, onBeforeNavigate = onClose)
 *   （先收起播放页再跳一起听页，避免播放页盖住新页面）
 *
 * 两处都实时读 [SceneTogetherSession.state]：在房间里时显示
 * 角色/成员数/静默状态，静默共听等功能也以同一状态为准。
 */

@Composable
fun SceneTogetherHomeEntry(vm: AppViewModel) {
    val c = LocalFlyme.current
    val session by SceneTogetherSession.state.collectAsState()
    FlymeCard(
        Modifier.fillMaxWidth(),
        onClick = { vm.navigate(SceneTogether()) },
        clickLabel = "打开一起听",
    ) {
        Row(
            Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(FlymeTokens.radiusTile))
                    .background(if (session.isInRoom) c.emerald else c.inset),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Groups, null,
                    tint = if (session.isInRoom) c.onInk else c.ink,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        session.isHost -> "一起听 · 我是房主"
                        // 房主已离开就别再写「同步中」，免得以为还在跟播
                        session.isInRoom && session.hostLeft ->
                            "一起听 · 房主已离开"
                        session.isInRoom -> "一起听 · 同步中"
                        else -> "一起听"
                    },
                    style = FlymeType.cardTitle,
                    fontWeight = FontWeight.SemiBold, color = c.ink,
                )
                Text(
                    when {
                        session.isInRoom ->
                            "${session.room?.roomName?.ifBlank { "房间 ${session.roomId}" } ?: ""}" +
                                " · 口令 ${session.shortCode.ifBlank { session.roomId }}" +
                                " · 成员 ${session.members.size} 人" +
                                (if (session.isHost && session.requests.isNotEmpty())
                                    " · ${session.requests.size} 条申请待审批" else "") +
                                (if (session.unreadChat > 0)
                                    " · ${session.unreadChat} 条未读聊天" else "") +
                                (if (session.hostLeft) " · 房主已离开" else "") +
                                if (session.silent) " · 静默共听" else ""
                        else -> "创建房间发邀请链接，或用 6 位口令加入，实时同队列同进度"
                    },
                    style = FlymeType.micro, color = c.ink2,
                )
            }
            Text("›", style = FlymeType.titleLarge, color = c.ink3)
        }
    }
}

/** 播放页顶栏按钮：44dp 与 TopBar 现有占位等大，在房间里图标变绿。 */
@Composable
fun SceneTogetherPlayerButton(
    vm: AppViewModel,
    onBeforeNavigate: () -> Unit = {},
) {
    val c = LocalFlyme.current
    val session by SceneTogetherSession.state.collectAsState()
    Box(
        Modifier.size(48.dp)
            .flymeClickable(
                if (session.isInRoom) "一起听同步中，打开房间" else "打开一起听",
            ) {
                onBeforeNavigate()
                vm.navigate(SceneTogether())
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Outlined.Groups, null,
            tint = if (session.isInRoom) c.emerald else c.ink,
            modifier = Modifier.size(24.dp),
        )
        if (session.isInRoom) {
            // 未读聊天时角标变数字，否则只是一个同步中圆点
            if (session.unreadChat > 0) {
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                        .background(c.warn)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (session.unreadChat > 99) "99+"
                        else "${session.unreadChat}",
                        style = FlymeType.micro,
                        fontWeight = FontWeight.Bold, color = Color.White,
                    )
                }
            } else {
                Box(
                    Modifier.align(Alignment.TopEnd).size(8.dp)
                        .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                        .background(c.emerald),
                )
            }
        }
    }
}

/** 播放页也可用的文字胶囊版（放在标题区标签行时用）。 */
@Composable
fun SceneTogetherPlayerChip(
    vm: AppViewModel,
    onBeforeNavigate: () -> Unit = {},
) {
    val c = LocalFlyme.current
    val session by SceneTogetherSession.state.collectAsState()
    Row(
        Modifier.minTouchTarget().clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(if (session.isInRoom) c.emerald else c.inset)
            .flymeClickable("打开一起听") {
                onBeforeNavigate()
                vm.navigate(SceneTogether())
            }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.Groups, null,
            tint = if (session.isInRoom) c.onInk else c.ink,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            when {
                session.role == SceneTogetherRole.HOST -> "房主"
                session.isInRoom -> "一起听中"
                else -> "一起听"
            },
            style = FlymeType.micro,
            fontWeight = FontWeight.SemiBold,
            color = if (session.isInRoom) c.onInk else c.ink,
        )
    }
}
