package com.xthlove.flymemusic.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.xthlove.flymemusic.data.Store
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 无障碍 + 触觉 + 窗口分级共享工具（供各页/其他域直接调用）。
 *
 * 用法：
 * - 可点控件：Modifier.flymeClickable("播放《歌名》") { ... }（读屏标签+角色+轻触觉）
 * - 纯标签：Modifier.a11yLabel("最近 7 天共听了 3.2 小时")
 * - 触觉：val haptics = rememberFlymeHaptics(); haptics.select() / success() / warning()
 * - 大屏：LocalFlymeWindowSize.current，或 rememberFlymeWindowSize()；
 *   内容限宽 Modifier.flymeContentWidth()；双栏 TwoPaneLayout(list = {...}, detail = {...})
 */

// ---------------- 触觉 ----------------

class FlymeHaptics internal constructor(private val perform: (HapticFeedbackType) -> Unit) {
    /** 普通点按（按钮、行）。 */
    fun tap() = perform(HapticFeedbackType.TextHandleMove)
    /** 选中/切换（分段、筛选、开关、标签页）。 */
    fun select() = perform(HapticFeedbackType.TextHandleMove)
    /** 操作完成（收藏、保存、发送）。 */
    fun success() = perform(HapticFeedbackType.LongPress)
    /** 失败/警告/删除确认前。 */
    fun warning() = perform(HapticFeedbackType.LongPress)
    /** 长按触发。 */
    fun longPress() = perform(HapticFeedbackType.LongPress)
}

@Composable
fun rememberFlymeHaptics(): FlymeHaptics {
    val haptic = LocalHapticFeedback.current
    // 触觉反馈设置全局门控：旧版只有播放页读 hapticFeedback，
    // 其余页面 flymeClickable 默认照震，设置关了也关不掉（假开关）。
    // Store 已单例化，这里直接读共享设置并订阅版本变化即时生效。
    val context = LocalContext.current
    val store = remember(context) { Store.get(context.applicationContext) }
    val settingsVer by store.settingsVersion.collectAsState()
    val enabled = remember(settingsVer) { store.hapticFeedback }
    return remember(haptic, enabled) {
        FlymeHaptics { type ->
            if (enabled) haptic.performHapticFeedback(type)
        }
    }
}

// ---------------- 读屏语义 ----------------

/** 给控件补读屏标签（合并子节点，避免图标/文字被逐个念）。 */
fun Modifier.a11yLabel(label: String, state: String? = null): Modifier =
    this.semantics(mergeDescendants = true) {
        contentDescription = label
        if (state != null) stateDescription = state
    }

/** 状态播报（加载中/已完成等），读屏会自动朗读变化。 */
fun Modifier.a11yLiveRegion(label: String): Modifier =
    this.semantics(mergeDescendants = true) {
        contentDescription = label
        liveRegion = LiveRegionMode.Polite
    }

/**
 * 带读屏标签、角色、轻触觉与按压缩放的点击。替代裸 clickable：
 * label 应说清「做什么 + 对象」，如「收藏《江南》」「返回上一页」。
 *
 * 按下缩到 0.96、松开 spring 回弹；缩放走 graphicsLayer，不参与布局，
 * 整行/卡片上也不会抖动周围内容。去掉 Material 默认 ripple，
 * 反馈只靠缩放 + 触觉，避免廉价水波纹感。
 * 注意：缩放只作用于本修饰符之后的内容/背景，调用方把 clip/background
 * 放在 flymeClickable 之后，整颗按钮才会一起缩（共享组件均已如此排布）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.flymeClickable(
    label: String,
    role: Role = Role.Button,
    enabled: Boolean = true,
    selected: Boolean? = null,
    haptic: Boolean = true,
    pressScale: Float = 0.96f,
    // 容器内还有独立按钮（迷你播放器/歌曲行/卡片）时传 false，
    // 否则内层按钮的读屏节点会被合并吞掉、无法单独聚焦
    mergeDescendants: Boolean = true,
    // 长按动作（歌曲行长按菜单等）；null 时不注册长按，与旧行为一致。
    // 触觉由调用方在 onLongClick 内触发（长按档位），这里不叠加点按触觉。
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    onClick: () -> Unit,
): Modifier {
    val haptics = rememberFlymeHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "flymePressScale",
    )
    return this
        .semantics(mergeDescendants = mergeDescendants) {
            contentDescription = label
            this.role = role
            if (selected != null) this.selected = selected
        }
        .then(
            if (onLongClick != null) {
                Modifier.combinedClickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    onClickLabel = label,
                    role = role,
                    onLongClickLabel = onLongClickLabel,
                    onLongClick = onLongClick,
                ) {
                    if (haptic) haptics.tap()
                    onClick()
                }
            } else {
                Modifier.clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    onClickLabel = label,
                    role = role,
                ) {
                    if (haptic) haptics.tap()
                    onClick()
                }
            }
        )
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
}

/** 标题语义：读屏可按标题跳转（区块标题/页标题批量使用）。 */
fun Modifier.a11yHeading(): Modifier = this.semantics { heading() }

/** 开关读屏名称 + 状态（裸 Switch 批量补：名称说清控制什么）。 */
fun Modifier.a11ySwitch(name: String, checked: Boolean): Modifier =
    this.semantics {
        contentDescription = name
        stateDescription = if (checked) "已开启" else "已关闭"
    }

/** 滑杆读屏名称 + 当前值（裸 Slider 批量补）。 */
fun Modifier.a11ySlider(name: String, valueText: String): Modifier =
    this.semantics {
        contentDescription = name
        stateDescription = valueText
    }

/** 最小 48dp 触摸目标（视觉尺寸不变时用外层 Box 包裹）。 */
fun Modifier.minTouchTarget(): Modifier = this.sizeIn(minWidth = 48.dp, minHeight = 48.dp)

// ---------------- 窗口宽度分级（大屏/平板） ----------------

/** 与 Material3 WindowSizeClass 同阈值：Compact <600dp，Medium 600–839dp，Expanded ≥840dp。 */
enum class FlymeWindowSize { Compact, Medium, Expanded }

@Composable
fun rememberFlymeWindowSize(): FlymeWindowSize {
    val widthDp = LocalConfiguration.current.screenWidthDp
    return when {
        widthDp >= 840 -> FlymeWindowSize.Expanded
        widthDp >= 600 -> FlymeWindowSize.Medium
        else -> FlymeWindowSize.Compact
    }
}

val LocalFlymeWindowSize = staticCompositionLocalOf { FlymeWindowSize.Compact }

/** 当前窗口下内容最大宽度：手机不限，平板限宽居中避免行长过长。 */
@Composable
fun flymeContentMaxWidth(): Dp = when (LocalFlymeWindowSize.current) {
    FlymeWindowSize.Compact -> Dp.Infinity
    FlymeWindowSize.Medium -> 720.dp
    FlymeWindowSize.Expanded -> 960.dp
}

/** 限宽居中容器：大屏上把单栏内容收进可读宽度，手机上等同 fillMaxSize。 */
@Composable
fun AdaptiveContent(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val maxWidth = flymeContentMaxWidth()
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.fillMaxSize().widthIn(max = maxWidth)) { content() }
    }
}

/** 歌单/专辑网格列数：手机 2、平板 3、大屏 4。 */
@Composable
fun flymeGridColumns(): Int = when (LocalFlymeWindowSize.current) {
    FlymeWindowSize.Compact -> 2
    FlymeWindowSize.Medium -> 3
    FlymeWindowSize.Expanded -> 4
}

/**
 * 列表-详情双栏：Expanded 时左列表（320dp）+ 右详情；其余宽度只显示详情
 * （列表入口仍由页面自身的导航承担，不产生假按钮）。
 */
@Composable
fun TwoPaneLayout(
    modifier: Modifier = Modifier,
    list: @Composable () -> Unit,
    detail: @Composable () -> Unit,
) {
    if (LocalFlymeWindowSize.current == FlymeWindowSize.Expanded) {
        Row(modifier.fillMaxSize()) {
            Box(Modifier.width(320.dp).fillMaxSize()) { list() }
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f).fillMaxSize()) { detail() }
        }
    } else {
        Box(modifier.fillMaxSize()) { detail() }
    }
}

/** 是否双栏（供页面决定是否隐藏列表内的返回/入口等）。 */
@Composable
fun isTwoPane(): Boolean = LocalFlymeWindowSize.current == FlymeWindowSize.Expanded

/** 底部 dock（迷你播放器+标签栏）最大宽度：平板/横屏不横贯整屏，居中限宽。 */
@Composable
fun flymeDockMaxWidth(): Dp = when (LocalFlymeWindowSize.current) {
    FlymeWindowSize.Compact -> Dp.Infinity
    FlymeWindowSize.Medium -> 640.dp
    FlymeWindowSize.Expanded -> 720.dp
}

/**
 * 横屏/矮屏底部留白：按窗口高度适配，矮屏收紧 dock 下边距，
 * 给内容多留纵向空间；正常高度保持定稿 14dp。
 */
@Composable
fun flymeDockBottomPadding(): Dp {
    val heightDp = LocalConfiguration.current.screenHeightDp
    return when {
        heightDp < 420 -> 8.dp
        heightDp < 560 -> 10.dp
        else -> 14.dp
    }
}
