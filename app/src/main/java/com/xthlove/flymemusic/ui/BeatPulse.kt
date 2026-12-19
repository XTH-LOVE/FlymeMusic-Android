package com.xthlove.flymemusic.ui

import android.content.Context
import android.os.PowerManager
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.xthlove.flymemusic.player.SpectrumBus
import kotlin.math.exp
import kotlin.math.max

/**
 * 封面律动的视觉量（已平滑，UI 直接用）：
 * - [pulse] 鼓点包络 0..1：检出瞬间冲高、约 320ms 指数衰减
 * - [bass] 低频能量平滑值 0..1（快攻慢放）
 * - [energy] 全频能量平滑值 0..1
 * - [glow] 光晕强度 0..1 = 能量与鼓点的克制合成
 * 暂停/关闭时全部缓停到 0（约 0.6 秒），不硬切。
 */
data class BeatVisuals(
    val pulse: Float = 0f,
    val bass: Float = 0f,
    val energy: Float = 0f,
    val glow: Float = 0f,
)

/**
 * 订阅真实频谱（SpectrumBus，ExoPlayer PCM FFT）并做视觉平滑。
 *
 * - 仅 [enabled]（节拍律动开关 + 动态效果开 + 系统动画缩放 >0）
 *   且播放中时帧循环推进；暂停后包络缓停、归零即退出循环省电；
 * - 发布节流约 30fps，系统省电模式下约 15fps；
 * - 返回 State 只应在 graphicsLayer/Canvas 绘制层读取，
 *   不触发整页重组（与 Palette.rememberMotionPhase 同一约定）。
 */
@Composable
fun rememberBeatVisuals(isPlaying: Boolean, enabled: Boolean): State<BeatVisuals> {
    val ctx = LocalContext.current
    val powerSave = remember {
        try {
            (ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.isPowerSaveMode == true
        } catch (_: Exception) { false }
    }
    val visuals = remember { mutableStateOf(BeatVisuals()) }
    // 频谱消费者登记：可见且启用时才让音频链做 FFT，
    // 离开播放页/关律动即释放，后台零频谱开销
    DisposableEffect(enabled) {
        if (enabled) SpectrumBus.acquire()
        onDispose { if (enabled) SpectrumBus.release() }
    }
    LaunchedEffect(isPlaying, enabled, powerSave) {
        if (!enabled) {
            visuals.value = BeatVisuals()
            return@LaunchedEffect
        }
        val frameIntervalMs = if (powerSave) 66L else 33L
        var pulse = visuals.value.pulse
        var bass = visuals.value.bass
        var energy = visuals.value.energy
        var lastSeq = -1L
        var lastBeatAtMs = 0L
        var lastNewAt = 0L
        var lastFrame = withFrameMillis { it }
        var lastPublish = lastFrame
        while (true) {
            val frame = withFrameMillis { it }
            val dt = ((frame - lastFrame) / 1000f).coerceIn(0f, 0.1f)
            lastFrame = frame

            val spec = SpectrumBus.frame.value
            val hasNew = spec.seq != lastSeq
            if (hasNew) { lastSeq = spec.seq; lastNewAt = frame }

            // 目标值：播放且频谱帧新鲜（250ms 内有新帧）才跟随；
            // 暂停/缓冲/处理器未激活时目标归零缓停，不拿旧帧硬撑
            val live = isPlaying && frame - lastNewAt < 250L
            val targetBass = if (live) spec.bass else 0f
            val targetEnergy = if (live) spec.energy else 0f

            // 鼓点包络：新鼓点冲高（取较大者叠加），随后指数衰减
            if (live && spec.beat > 0f && spec.beatAtMs != lastBeatAtMs) {
                lastBeatAtMs = spec.beatAtMs
                pulse = max(pulse, spec.beat)
            }
            pulse *= exp(-dt / 0.16f) // 约 320ms 衰减到 ~13%
            if (pulse < 0.003f) pulse = 0f

            // 快攻慢放：能量上升跟得紧、下落拖一点尾巴，像呼吸不像抖动
            fun approach(cur: Float, target: Float): Float {
                val tau = if (target > cur) 0.045f else 0.22f
                return cur + (target - cur) * (1f - exp(-dt / tau))
            }
            bass = approach(bass, targetBass)
            energy = approach(energy, targetEnergy)
            if (!isPlaying && pulse == 0f && bass < 0.003f && energy < 0.003f) {
                visuals.value = BeatVisuals()
                break // 已缓停，退出帧循环；再播放时 effect 重启
            }

            if (frame - lastPublish >= frameIntervalMs) {
                lastPublish = frame
                val glow = (energy * 0.45f + bass * 0.30f + pulse * 0.55f)
                    .coerceIn(0f, 1f)
                val next = BeatVisuals(pulse, bass, energy, glow)
                val prev = visuals.value
                // 无明显变化不发布（处理器未激活/静音段不空转重绘）
                if (kotlin.math.abs(next.pulse - prev.pulse) > 0.002f ||
                    kotlin.math.abs(next.bass - prev.bass) > 0.002f ||
                    kotlin.math.abs(next.energy - prev.energy) > 0.002f
                ) visuals.value = next
            }
        }
    }
    return visuals
}

/**
 * 唱片背后的鼓点光晕：主色+辅色双层径向柔光，半径与透明度
 * 随 [beat] 律动。幅度克制（半径 +7%、透明度上限约 0.30），
 * 是「封面在呼吸」而不是夜店频谱柱。beat 在 Canvas 绘制层
 * 读取，只失效绘制不重组。
 */
@Composable
fun BeatGlow(
    palette: CoverPalette,
    beat: State<BeatVisuals>,
    dark: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val v = beat.value
        if (v.glow <= 0.01f) return@Canvas
        val center = Offset(size.width / 2f, size.height / 2f)
        val baseR = size.minDimension * 0.52f
        // 外层辅色大光晕（能量驱动，慢）
        val outerR = baseR * (1.10f + v.energy * 0.07f)
        val outerAlpha = (if (dark) 0.20f else 0.16f) * v.glow
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    palette.bgGlow.copy(alpha = outerAlpha),
                    palette.bgGlow.copy(alpha = 0f),
                ),
                center = center, radius = outerR,
            ),
            radius = outerR, center = center,
        )
        // 内层主色光晕（鼓点驱动，快）：鼓点来时轻轻胀一下
        val innerR = baseR * (0.98f + v.pulse * 0.075f + v.bass * 0.03f)
        val innerAlpha = ((if (dark) 0.30f else 0.24f) *
            (0.35f + v.pulse * 0.65f) * (0.4f + v.glow * 0.6f))
            .coerceIn(0f, 0.32f)
        val innerColor: Color = palette.button
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    innerColor.copy(alpha = innerAlpha),
                    innerColor.copy(alpha = 0f),
                ),
                center = center, radius = innerR,
            ),
            radius = innerR, center = center,
        )
    }
}
