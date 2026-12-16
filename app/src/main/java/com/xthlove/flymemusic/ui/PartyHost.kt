package com.xthlove.flymemusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.xthlove.flymemusic.data.headsetDoubleAction
import com.xthlove.flymemusic.data.headsetTapEnabled
import com.xthlove.flymemusic.data.headsetTripleAction
import com.xthlove.flymemusic.data.headsetTapWindowMs
import com.xthlove.flymemusic.data.partyFlashAck
import com.xthlove.flymemusic.data.partyFlashEnabled
import com.xthlove.flymemusic.data.partyFlashIntensity
import com.xthlove.flymemusic.data.partyFlashScreen
import com.xthlove.flymemusic.data.partyFlashTorch
import com.xthlove.flymemusic.data.shakeNextEnabled
import com.xthlove.flymemusic.data.shakeSensitivity
import com.xthlove.flymemusic.player.HeadsetTapBus
import com.xthlove.flymemusic.player.PartyFlashController
import com.xthlove.flymemusic.player.PlaybackService
import com.xthlove.flymemusic.player.ShakeDetector

/**
 * 第三批 A 全局宿主：摇一摇 / 节拍闪光灯 / 耳机多击的生命周期 +
 * 屏幕闪层。AppRoot 只需把现有内容包一层：
 *
 *   PartyHost(vm) { 原有内容 }
 *
 * 三项默认全关：关时不注册传感器、不碰闪光灯、媒体键全放行，
 * 零常驻开销。开关变化经 settingsVersion 即时生效。
 * 屏幕闪层不注册 pointerInput，触摸穿透，不挡任何操作。
 */
@Composable
fun PartyHost(vm: AppViewModel, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val settingsVer by vm.store.settingsVersion.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val haptics = rememberFlymeHaptics()

    // ---------- 30 耳机多击：处理器常驻注册，开关在总线里门控 ----------
    DisposableEffect(vm) {
        HeadsetTapBus.registerHandlers(
            toggle = { vm.player.togglePlay() },
            next = { vm.player.next() },
            previous = { vm.player.previous() },
            favorite = {
                vm.player.state.value.current?.let { track ->
                    val added = vm.store.toggleFavorite(track)
                    vm.toast(if (added) "已收藏《${track.name}》" else "已取消收藏")
                }
            },
            voice = { vm.navigate(Screen.Ai) },
        )
        onDispose { HeadsetTapBus.unregisterHandlers() }
    }
    LaunchedEffect(settingsVer) {
        HeadsetTapBus.enabled = vm.store.headsetTapEnabled
        HeadsetTapBus.windowMs = vm.store.headsetTapWindowMs.toLong()
        HeadsetTapBus.doubleAction = vm.store.headsetDoubleAction
        HeadsetTapBus.tripleAction = vm.store.headsetTripleAction
    }

    // ---------- 29 摇一摇切歌 ----------
    val shakeEnabled = remember(settingsVer) { vm.store.shakeNextEnabled }
    val shakeSensitivity = remember(settingsVer) { vm.store.shakeSensitivity }
    val shakeDetector = remember {
        ShakeDetector(context) {
            // 无队列时摇了也无歌可切，静默忽略不打扰
            if (vm.player.state.value.current != null) {
                if (vm.store.hapticFeedback) haptics.success()
                vm.player.next()
                vm.toast("摇一摇：下一首")
            }
        }
    }
    DisposableEffect(shakeEnabled) {
        if (shakeEnabled) {
            if (shakeDetector.hasSensor) shakeDetector.start()
            else vm.toast("这台设备没有加速度传感器，摇一摇用不了")
        }
        onDispose { shakeDetector.stop() }
    }
    LaunchedEffect(shakeSensitivity) {
        shakeDetector.sensitivity = shakeSensitivity
    }

    // ---------- 28 节拍闪光灯派对 ----------
    val flashEnabled = remember(settingsVer) { vm.store.partyFlashEnabled }
    val flashAck = remember(settingsVer) { vm.store.partyFlashAck }
    val flashTorch = remember(settingsVer) { vm.store.partyFlashTorch }
    val flashScreen = remember(settingsVer) { vm.store.partyFlashScreen }
    val flashIntensity = remember(settingsVer) { vm.store.partyFlashIntensity }
    val flashController = remember { PartyFlashController(context) }
    val flashActive = flashEnabled && flashAck && playerState.isPlaying &&
        (flashTorch || flashScreen)
    LaunchedEffect(
        flashActive, flashTorch, flashScreen, flashIntensity,
        playerState.current?.key,
    ) {
        if (flashActive) {
            // 频谱分析是鼓点来源：派对模式期间强制开启，
            // 停后恢复封面律动开关的原口径
            PlaybackService.spectrumEnabled = true
            flashController.start(
                useTorch = flashTorch,
                useScreen = flashScreen,
                intensity = flashIntensity,
            ) {
                vm.store.partyFlashEnabled = false
                vm.toast("节拍闪光灯已自动停止（连续运行 5 分钟）")
            }
        } else {
            flashController.stop()
            PlaybackService.spectrumEnabled =
                vm.store.beatPulse && vm.store.ambientMotion
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            flashController.stop()
            PlaybackService.spectrumEnabled =
                vm.store.beatPulse && vm.store.ambientMotion
        }
    }

    Box(Modifier.fillMaxSize()) {
        content()
        // 屏幕闪层：白色、透明度封顶、不吃触摸、不进读屏
        val flash by flashController.screenFlash.collectAsState()
        if (flash > 0.01f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics { }
                    .background(
                        Color.White.copy(
                            alpha = flash *
                                PartyFlashController.SCREEN_FLASH_MAX_ALPHA,
                        ),
                    ),
            )
        }
    }
}
