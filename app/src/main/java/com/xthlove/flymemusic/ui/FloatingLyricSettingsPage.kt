package com.xthlove.flymemusic.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.data.FLOATING_LYRIC_COLORS
import com.xthlove.flymemusic.data.FloatingLyricDoubleTap
import com.xthlove.flymemusic.data.FloatingLyricStyle
import com.xthlove.flymemusic.data.floatingLyricBgAlpha
import com.xthlove.flymemusic.data.floatingLyricColorId
import com.xthlove.flymemusic.data.floatingLyricDoubleTap
import com.xthlove.flymemusic.data.floatingLyricEnabled
import com.xthlove.flymemusic.data.floatingLyricFontSp
import com.xthlove.flymemusic.data.floatingLyricLocked
import com.xthlove.flymemusic.data.floatingLyricPosX
import com.xthlove.flymemusic.data.floatingLyricPosY
import com.xthlove.flymemusic.data.floatingLyricShowNext
import com.xthlove.flymemusic.data.floatingLyricShowTitle
import com.xthlove.flymemusic.data.floatingLyricSingleTapToggle
import com.xthlove.flymemusic.data.floatingLyricStyle
import com.xthlove.flymemusic.R
import com.xthlove.flymemusic.data.floatingLyricWidthPct
import com.xthlove.flymemusic.data.petOverlayDockSide
import com.xthlove.flymemusic.data.petOverlayEnabled
import com.xthlove.flymemusic.data.petOverlayPosX
import com.xthlove.flymemusic.data.petOverlayPosY
import com.xthlove.flymemusic.data.petOverlaySizeDp
import com.xthlove.flymemusic.widget.FloatingLyricService
import com.xthlove.flymemusic.widget.OverlayWindows
import com.xthlove.flymemusic.widget.PetOverlayService
import kotlinx.coroutines.launch

/**
 * 悬浮窗设置页（桌面歌词 + 宠物合并管理）：同一开关区两个
 * 独立开关，共存不互斥——可以只开一个，也可以两个同时开，
 * 关掉一个不影响另一个；共用同一项系统悬浮窗权限与同一套
 * 首次确认门禁（SystemGates.OVERLAY，确认过一次两个都不再弹），
 * 统一启停走 OverlayWindows.sync 对账。
 *
 * 桌面歌词：样式/字号/颜色/底色/宽度、显示歌名与下一句、
 * 双击/单击动作、锁定穿透、位置重置。宠物：原图主体状态
 * 动画（播放蹦跳/暂停睡觉/切歌扭动）、点开小面板、贴边收起、
 * 大小与位置重置。改动经 OverlayWindows.refreshAll 实时生效
 * （未开启时下次开启生效）。
 *
 * 权限门禁先说明：悬浮窗权限必须用户在系统设置手动授予，
 * App 无法代开；未授权时先讲清用途与关闭方式，确认后才跳转。
 */
@Composable
fun FloatingLyricSettingsPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val playerState by vm.player.state.collectAsState()

    var canOverlay by remember(settingsVer) {
        mutableStateOf(FloatingLyricService.canDraw(context))
    }
    var running by remember(settingsVer) {
        mutableStateOf(
            vm.store.floatingLyricEnabled && FloatingLyricService.isRunning
        )
    }
    var style by remember(settingsVer) { mutableStateOf(vm.store.floatingLyricStyle) }
    var fontSp by remember(settingsVer) {
        mutableIntStateOf(vm.store.floatingLyricFontSp)
    }
    var colorId by remember(settingsVer) {
        mutableStateOf(vm.store.floatingLyricColorId)
    }
    var bgAlpha by remember(settingsVer) {
        mutableFloatStateOf(vm.store.floatingLyricBgAlpha)
    }
    var widthPct by remember(settingsVer) {
        mutableFloatStateOf(vm.store.floatingLyricWidthPct)
    }
    var locked by remember(settingsVer) {
        mutableStateOf(vm.store.floatingLyricLocked)
    }
    var doubleTap by remember(settingsVer) {
        mutableStateOf(vm.store.floatingLyricDoubleTap)
    }
    var singleTap by remember(settingsVer) {
        mutableStateOf(vm.store.floatingLyricSingleTapToggle)
    }
    var showTitle by remember(settingsVer) {
        mutableStateOf(vm.store.floatingLyricShowTitle)
    }
    var showNext by remember(settingsVer) {
        mutableStateOf(vm.store.floatingLyricShowNext)
    }
    var petRunning by remember(settingsVer) {
        mutableStateOf(
            vm.store.petOverlayEnabled && PetOverlayService.isRunning
        )
    }
    var petSize by remember(settingsVer) {
        mutableIntStateOf(vm.store.petOverlaySizeDp)
    }

    fun applyChange() {
        OverlayWindows.refreshAll(context)
    }

    fun refreshRunningStates() {
        running = vm.store.floatingLyricEnabled &&
            FloatingLyricService.isRunning
        petRunning = vm.store.petOverlayEnabled &&
            PetOverlayService.isRunning
    }

    val overlayLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        canOverlay = OverlayWindows.canDraw(context)
        if (canOverlay) {
            // 授权回来按两个开关对账拉起（哪个开着拉哪个）
            val ok = OverlayWindows.sync(context)
            refreshRunningStates()
            vm.toast(
                when {
                    !ok -> "悬浮窗启动失败，请重试"
                    running || petRunning -> "悬浮窗已开启，可拖动"
                    else -> "已授权，打开上方开关即可显示"
                }
            )
        } else {
            // 未授权不清除开关意图，授权后回来再开即可
            refreshRunningStates()
            vm.toast("未授予悬浮窗权限，悬浮窗未开启")
        }
    }

    /**
     * 两个开关共用一条启停路径（合并管理）：只改自己那个开关，
     * 再 OverlayWindows.sync 对账——关歌词不影响宠物，反之亦然。
     * 首次开启先过 SystemGate 说明确认，确认后才跳系统设置授权。
     */
    fun setOverlay(on: Boolean, isPet: Boolean) {
        if (!on) {
            if (isPet) vm.store.petOverlayEnabled = false
            else vm.store.floatingLyricEnabled = false
            OverlayWindows.sync(context)
            refreshRunningStates()
            return
        }
        scope.launch {
            val can = OverlayWindows.canDraw(context)
            // 权限门禁：先说明（SystemGate 弹窗），确认后才跳系统设置
            if (vm.confirmSystemFirstUse(SystemGates.OVERLAY, can)) {
                if (isPet) vm.store.petOverlayEnabled = true
                else vm.store.floatingLyricEnabled = true
                canOverlay = can
                if (can) {
                    val ok = OverlayWindows.sync(context)
                    refreshRunningStates()
                    if (!ok) vm.toast("悬浮窗启动失败，请重试")
                } else {
                    refreshRunningStates()
                    overlayLauncher.launch(
                        OverlayWindows.overlayPermissionIntent(context)
                    )
                }
            } else {
                refreshRunningStates()
                vm.toast(systemGateDeclinedText(SystemGates.OVERLAY))
            }
        }
    }

    fun setRunning(on: Boolean) = setOverlay(on, isPet = false)
    fun setPetRunning(on: Boolean) = setOverlay(on, isPet = true)

    val currentLine = remember(playerState) {
        val idx = playerState.lyrics
            .indexOfLast { it.timeMs <= playerState.positionMs }
        playerState.lyrics.getOrNull(idx)?.text
            ?: playerState.current?.name
            ?: "暂无播放"
    }
    val nextLine = remember(playerState) {
        val idx = playerState.lyrics
            .indexOfLast { it.timeMs <= playerState.positionMs }
        playerState.lyrics.getOrNull(idx + 1)?.text ?: ""
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "悬浮窗")
            Text(
                "桌面歌词与宠物在其他应用上方显示，同一开关区管理、" +
                    "可以同时开。样式、手势与锁定都在这里调，改动实时生效。",
                style = FlymeType.caption, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
        }

        // ---- 权限门禁说明（先说明，再开关） ----
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    SceneCardTitle("先说清权限")
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "桌面歌词和宠物需要在其他应用上方显示悬浮窗，这项权限" +
                            "只能由你在系统设置里手动授予，App 无法替你打开。" +
                            "两个窗共用这一项权限，可以只开一个，也可以两个" +
                            "同时开（共存不互斥），关掉一个不影响另一个。" +
                            "授予后只显示当前歌词行与播放面板，不读取其他" +
                            "应用内容；随时可在此页关闭、点歌词窗的 ✕、" +
                            "宠物面板的「关闭宠物」，或在通知栏关闭。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (canOverlay) {
                            "当前状态：悬浮窗权限已授予。" +
                                "小米等机型若仍不显示，再到系统设置 → 应用 → " +
                                "Flyme Music → 权限里打开「显示悬浮窗/后台弹出界面」。"
                        } else {
                            "当前状态：尚未授予。点下方开关会先弹出说明，" +
                                "确认后跳转系统设置，找到 Flyme Music 并允许" +
                                "「显示在其他应用上层」，返回后自动开启。"
                        },
                        style = FlymeType.micro, color = c.ink3,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "桌面歌词悬浮窗",
                                style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                if (running) "运行中，可拖动" else "未开启",
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                        FlymeSwitch(
                            checked = running,
                            onCheckedChange = { setRunning(it) },
                            desc = "桌面歌词开关",
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            painter = painterResource(R.drawable.splash_icon),
                            contentDescription = null,
                            modifier = Modifier.size(44.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "宠物悬浮窗",
                                style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                if (petRunning) {
                                    "运行中，播放时蹦跳、暂停时睡觉，点它展开面板"
                                } else {
                                    "红音符小脸陪你听歌，点开是播放面板"
                                },
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                        FlymeSwitch(
                            checked = petRunning,
                            onCheckedChange = { setPetRunning(it) },
                            desc = "宠物悬浮窗开关",
                        )
                    }
                    if (!canOverlay) {
                        Spacer(Modifier.height(10.dp))
                        SceneActionChip(
                            Icons.Outlined.OpenInNew, "去系统设置授权悬浮窗",
                        ) {
                            scope.launch {
                                if (vm.confirmSystemFirstUse(SystemGates.OVERLAY)) {
                                    overlayLauncher.launch(
                                        OverlayWindows
                                            .overlayPermissionIntent(context)
                                    )
                                } else {
                                    vm.toast(
                                        systemGateDeclinedText(SystemGates.OVERLAY)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // ---- 宠物（状态动画 / 小面板 / 贴边收起） ----
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    SceneCardTitle("宠物")
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            painter = painterResource(R.drawable.splash_icon),
                            contentDescription = "宠物原图主体",
                            modifier = Modifier.size(petSize.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "播放时蹦跳，暂停时睡觉冒 Zzz，切歌时扭一扭。" +
                                    "点宠物展开小面板：歌名、当前歌词行、" +
                                    "上一首/播放暂停/下一首。",
                                style = FlymeType.caption, color = c.ink2,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "拖动移动并记住位置；拖到屏幕边缘松手贴边" +
                                    "收起（只露一半多），点一下展开，关面板" +
                                    "自动收回；长按在收起/展开间切换。" +
                                    "动画跟随全局动效强度，关到最低档宠物静止。",
                                style = FlymeType.micro, color = c.ink3,
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    FloatingSliderRow(
                        label = "宠物大小",
                        valueText = "$petSize dp",
                        value = petSize.toFloat(),
                        range = 48f..88f,
                        steps = 7,
                        onChange = { petSize = it.toInt() },
                        onFinished = {
                            vm.store.petOverlaySizeDp = petSize
                            applyChange()
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    SceneActionChip(Icons.Outlined.OpenInNew, "重置宠物位置") {
                        vm.store.petOverlayPosX = -1
                        vm.store.petOverlayPosY = -1
                        vm.store.petOverlayDockSide = -1
                        applyChange()
                        vm.toast("宠物位置已重置，下次开启回到右侧中部")
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // ---- 实时预览（按当前设置模拟，非真悬浮窗） ----
        item {
            SceneCardTitle("预览")
            Spacer(Modifier.height(10.dp))
            val textColor = Color(
                FLOATING_LYRIC_COLORS.firstOrNull { it.first == colorId }?.second
                    ?: 0xFFFFFFFF.toInt()
            )
            Box(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(FlymeTokens.radiusInner))
                    .background(
                        // 模拟桌面：取色深底，让浅色字/极简样式都看得清
                        Color(0xFF2A2D34)
                    )
                    .padding(horizontal = 14.dp, vertical = 22.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.fillMaxWidth(widthPct)
                        .clip(
                            RoundedCornerShape(
                                if (style == FloatingLyricStyle.CARD) 24.dp else 20.dp
                            )
                        )
                        .background(
                            if (style == FloatingLyricStyle.MINIMAL) {
                                Color.Transparent
                            } else {
                                Color(0xFF111114).copy(alpha = bgAlpha)
                            }
                        )
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Column {
                        if (showTitle || style == FloatingLyricStyle.CARD) {
                            Text(
                                playerState.current?.let {
                                    "${it.name} · ${it.artistText}"
                                } ?: "Flyme Music",
                                fontSize = (fontSp - 5).coerceAtLeast(10).sp,
                                lineHeight = (fontSp + 2).sp,
                                color = textColor.copy(alpha = 0.70f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            currentLine,
                            fontSize = fontSp.sp,
                            lineHeight = (fontSp * 1.3f).sp,
                            fontWeight = FontWeight.Bold,
                            color = textColor,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        if ((showNext || style == FloatingLyricStyle.CARD) &&
                            nextLine.isNotBlank()
                        ) {
                            Text(
                                nextLine,
                                fontSize = (fontSp - 3).coerceAtLeast(11).sp,
                                lineHeight = (fontSp + 2).sp,
                                color = textColor.copy(alpha = 0.55f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            SceneNote("预览按当前设置模拟；真实悬浮窗在桌面上显示，歌词随播放滚动。")
            Spacer(Modifier.height(16.dp))
        }

        // ---- 样式 ----
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    SceneCardTitle("样式")
                    Spacer(Modifier.height(12.dp))
                    SegmentedControl(
                        FloatingLyricStyle.entries.map { it.label },
                        style.ordinal,
                    ) { i ->
                        style = FloatingLyricStyle.entries[i]
                        vm.store.floatingLyricStyle = style
                        applyChange()
                    }
                    Spacer(Modifier.height(8.dp))
                    SceneNote(
                        when (style) {
                            FloatingLyricStyle.CAPSULE -> "深色胶囊底，歌词一行到两行。"
                            FloatingLyricStyle.MINIMAL ->
                                "无底色，只留文字与阴影；底色不透明度不生效，" +
                                    "浅色桌面上建议选深色字。"
                            FloatingLyricStyle.CARD ->
                                "卡片双行：恒显示歌名与下一句歌词。"
                        }
                    )
                    Spacer(Modifier.height(16.dp))
                    FloatingSliderRow(
                        label = "字号",
                        valueText = "$fontSp sp",
                        value = fontSp.toFloat(),
                        range = 13f..24f,
                        steps = 10,
                        onChange = { fontSp = it.toInt() },
                        onFinished = {
                            vm.store.floatingLyricFontSp = fontSp
                            applyChange()
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "文字颜色", style = FlymeType.body,
                        fontWeight = FontWeight.Medium, color = c.ink,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FLOATING_LYRIC_COLORS.forEach { (id, argb) ->
                            val active = id == colorId
                            Box(
                                Modifier.size(48.dp)
                                    .flymeClickable(
                                        "文字颜色 $id",
                                        selected = if (active) true else null,
                                    ) {
                                        colorId = id
                                        vm.store.floatingLyricColorId = id
                                        applyChange()
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier.size(36.dp).clip(CircleShape)
                                        .background(Color(argb))
                                        .border(
                                            if (active) 2.5.dp else 1.dp,
                                            if (active) c.ink else c.hairline,
                                            CircleShape,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (active) {
                                        Icon(
                                            Icons.Outlined.Check, null,
                                            tint = if (id == "ink") {
                                                Color.White
                                            } else {
                                                Color(0xFF111114)
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    FloatingSliderRow(
                        label = "底色不透明度",
                        valueText = "${(bgAlpha * 100).toInt()}%",
                        value = bgAlpha,
                        range = 0f..1f,
                        enabled = style != FloatingLyricStyle.MINIMAL,
                        onChange = { bgAlpha = it },
                        onFinished = {
                            vm.store.floatingLyricBgAlpha = bgAlpha
                            applyChange()
                        },
                    )
                    FloatingSliderRow(
                        label = "窗口宽度",
                        valueText = "${(widthPct * 100).toInt()}% 屏宽",
                        value = widthPct,
                        range = 0.5f..1f,
                        onChange = { widthPct = it },
                        onFinished = {
                            vm.store.floatingLyricWidthPct = widthPct
                            applyChange()
                        },
                    )
                    HorizontalDivider(
                        Modifier.padding(vertical = 12.dp),
                        color = c.hairline, thickness = 0.5.dp,
                    )
                    FloatingSwitchRow(
                        title = "显示歌名行",
                        hint = "歌词上方小字显示歌名与歌手（卡片样式恒显示）",
                        checked = showTitle,
                    ) {
                        showTitle = it
                        vm.store.floatingLyricShowTitle = it
                        applyChange()
                    }
                    FloatingSwitchRow(
                        title = "显示下一句",
                        hint = "当前行下方小字预告下一句（卡片样式恒显示）",
                        checked = showNext,
                    ) {
                        showNext = it
                        vm.store.floatingLyricShowNext = it
                        applyChange()
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // ---- 手势与锁定 ----
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    SceneCardTitle("手势")
                    Spacer(Modifier.height(8.dp))
                    SceneNote("拖动移动位置并自动记住；关闭点悬浮窗右侧 ✕。")
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "双击动作", style = FlymeType.body,
                        fontWeight = FontWeight.Medium, color = c.ink,
                    )
                    Spacer(Modifier.height(10.dp))
                    SceneChips(
                        FloatingLyricDoubleTap.entries.map { it.label },
                        doubleTap.ordinal,
                    ) { i ->
                        doubleTap = FloatingLyricDoubleTap.entries[i]
                        vm.store.floatingLyricDoubleTap = doubleTap
                        applyChange()
                    }
                    Spacer(Modifier.height(8.dp))
                    FloatingSwitchRow(
                        title = "单击播放/暂停",
                        hint = "默认关，避免拖动时误触；双击开启时单击会稍等一下判定",
                        checked = singleTap,
                    ) {
                        singleTap = it
                        vm.store.floatingLyricSingleTapToggle = it
                        applyChange()
                    }
                    Spacer(Modifier.height(8.dp))
                    SceneActionChip(Icons.Outlined.OpenInNew, "重置悬浮窗位置") {
                        vm.store.floatingLyricPosX = -1
                        vm.store.floatingLyricPosY = -1
                        applyChange()
                        vm.toast("位置已重置，下次开启回到顶部居中")
                    }
                    HorizontalDivider(
                        Modifier.padding(vertical = 14.dp),
                        color = c.hairline, thickness = 0.5.dp,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.Lock, null, tint = c.ink,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "锁定穿透",
                                style = FlymeType.cardTitle,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                            Text(
                                "锁定后点按直达下层应用，不挡操作；" +
                                    "同时不能拖动、双击和点 ✕，" +
                                    "只能回本页解锁/关闭，或在通知栏关闭。",
                                style = FlymeType.micro, color = c.ink2,
                            )
                        }
                        FlymeSwitch(
                            checked = locked,
                            onCheckedChange = {
                                locked = it
                                vm.store.floatingLyricLocked = it
                                applyChange()
                                vm.toast(
                                    if (it) {
                                        "已锁定穿透，解锁请回本页"
                                    } else {
                                        "已解锁，可拖动与双击"
                                    }
                                )
                            },
                            desc = "锁定穿透开关",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    enabled: Boolean = true,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
) {
    val c = LocalFlyme.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label, style = FlymeType.body,
            fontWeight = FontWeight.Medium,
            color = if (enabled) c.ink else c.ink3,
            modifier = Modifier.width(96.dp),
        )
        Slider(
            value = value,
            onValueChange = onChange,
            onValueChangeFinished = onFinished,
            valueRange = range,
            steps = steps,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = c.ink, activeTrackColor = c.ink,
                inactiveTrackColor = c.hairline,
            ),
            modifier = Modifier.weight(1f).a11ySlider(label, valueText),
        )
        Text(
            valueText, style = FlymeType.caption,
            color = c.ink2, modifier = Modifier.width(64.dp),
        )
    }
}

@Composable
private fun FloatingSwitchRow(
    title: String,
    hint: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val c = LocalFlyme.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, style = FlymeType.body,
                fontWeight = FontWeight.Medium, color = c.ink,
            )
            Text(hint, style = FlymeType.micro, color = c.ink2)
        }
        FlymeSwitch(checked = checked, onCheckedChange = onChange, desc = title)
    }
}
