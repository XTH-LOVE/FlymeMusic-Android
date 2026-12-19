package com.xthlove.flymemusic.ui

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xthlove.flymemusic.R
import com.xthlove.flymemusic.data.Store
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 系统动画时长倍率（开发者选项/减少动态）。0 = 动画关闭，
 * AppRoot 不展示启动封面直接进主页；小于 1 时开屏等比压缩。
 */
@Composable
fun rememberAnimatorScale(): Float {
    val context = LocalContext.current
    return remember {
        try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
            )
        } catch (_: Exception) { 1f }
    }
}

/**
 * 开屏落地震动：一条 waveform 对齐时间轴三次落地（wt 0.42 / 0.62 /
 * 0.74，与 boing 起音、粒子炸开同点）+ 收尾小震（wt 3.02 光扫后
 * 粒子炸开），振幅与时长双双递减，越蹦越轻。真实时刻按
 * wt * durationMs / 3.6 换算，完整版/日常版/系统动画倍率下都贴落点。
 *
 * 门控：调用方保证动效强度 > 0 且设置「开屏震动」开；这里再跟随
 * 系统触觉反馈设置（HAPTIC_FEEDBACK_ENABLED 关则不震），并以
 * USAGE_TOUCH 声明触觉用途（API 30+），让系统触觉强度/开关生效。
 * 无振幅控制的设备回落为纯时长 waveform——时长本身已按强弱递减，
 * 手感梯度保留。跳过/退出调 [cancel] 立即停（VIBRATE 权限已声明）。
 */
private class SplashHaptics(context: Context) {
    private val appContext = context.applicationContext
    private val vibrator: Vibrator? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE)
                as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    } catch (_: Exception) {
        null
    }

    // wt（wav 秒）, 时长 ms, 振幅 1..255：落地 1 最实，逐次变轻
    private val pulses = listOf(
        Triple(0.42f, 55L, 205),
        Triple(0.62f, 40L, 135),
        Triple(0.74f, 28L, 90),
        Triple(2.82f, 24L, 70), // 收尾小震
    )

    /** [amp] 为动效幅度（拉满 1 / 克制 0.45），振幅等比、时长微缩。 */
    fun play(durationMs: Int, amp: Float) {
        val v = vibrator ?: return
        if (amp <= 0f || durationMs <= 0) return
        try {
            if (!v.hasVibrator()) return
            val systemHapticOn = try {
                Settings.System.getInt(
                    appContext.contentResolver,
                    Settings.System.HAPTIC_FEEDBACK_ENABLED, 1,
                ) != 0
            } catch (_: Exception) {
                true
            }
            if (!systemHapticOn) return
            val timings = mutableListOf<Long>()
            val amplitudes = mutableListOf<Int>()
            var cursorMs = 0L
            for ((wt, durMs, amplitude) in pulses) {
                val startMs = (wt * durationMs / 3.6f).toLong()
                val scaledDur = (durMs * (0.7f + 0.3f * amp)).toLong()
                    .coerceAtLeast(12L)
                timings += (startMs - cursorMs).coerceAtLeast(0L)
                amplitudes += 0
                timings += scaledDur
                amplitudes += (amplitude * amp).toInt().coerceIn(1, 255)
                cursorMs = startMs + scaledDur
            }
            val effect = if (v.hasAmplitudeControl()) {
                VibrationEffect.createWaveform(
                    timings.toLongArray(), amplitudes.toIntArray(), -1,
                )
            } else {
                // 无振幅控制：回落纯时长，强弱靠时长梯度表达
                VibrationEffect.createWaveform(timings.toLongArray(), -1)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                v.vibrate(
                    effect,
                    VibrationAttributes.createForUsage(
                        VibrationAttributes.USAGE_TOUCH,
                    ),
                )
            } else {
                v.vibrate(effect)
            }
        } catch (_: Exception) {
            // 震动被系统拦截/无马达不影响开屏
        }
    }

    fun cancel() {
        try {
            vibrator?.cancel()
        } catch (_: Exception) {
            // 忽略
        }
    }
}

// 开屏配色（与新图标红底白音符同族；背景只用主题空气底，干净无装饰底纹）
private val SplashRed = Color(0xFFEE2B34)
private val SplashPink = Color(0xFFFF7A9C)
private val SplashOrange = Color(0xFFFF9F2E)
private val SplashGold = Color(0xFFFFC53D)
private val SplashBlush = Color(0xFFFFB0BE)
private val SplashFaceInk = Color(0xFF2B2320)

/** 图标姿态：纵向位移（dp，负为上）+ 挤压拉伸 + 倾斜。 */
private data class IconPose(
    val yDp: Float,
    val scaleX: Float,
    val scaleY: Float,
    val rotation: Float,
)

/**
 * 图标关键帧（时间轴为 wav 秒，见 SplashCover 说明）：
 * 落定位静帧（与系统启动图同图同位无缝交接，见
 * res/drawable/splash_window*.xml）→ 蹲下蓄力 → 蹦上天拉长 →
 * 落地压扁 → 连蹦三下越蹦越矮（蹦起拉长、落地压扁）→ 左右扭
 * 屁股衰减。落点 0.42 / 0.62 / 0.74 与 flyme_splash.wav 三次
 * boing 起音对齐（实测包络），蹦间隔 0.42 → 0.20 → 0.12 递减，
 * 符合弹跳物理手感。首帧必须是落定位原样（y=0、缩放 1、不透明），
 * 系统启动图交接才不跳；蓄力蹦起替代旧版「天上掉下」入场。
 */
private val ICON_KEYS = listOf(
    // wt,    yDp,   scaleX, scaleY, rotation
    floatArrayOf(0.00f, 0f, 1f, 1f, 0f), // 系统启动图交接帧（落定位静帧）
    floatArrayOf(0.07f, 0f, 1.08f, 0.90f, 0f), // 蹲下蓄力
    floatArrayOf(0.13f, -72f, 0.90f, 1.16f, -3f), // 蹦起拉长
    floatArrayOf(0.20f, -188f, 0.94f, 1.10f, -5f),
    floatArrayOf(0.26f, -240f, 0.98f, 1.04f, -4f), // 顶点微滞空
    floatArrayOf(0.32f, -205f, 0.92f, 1.12f, -3f), // 下落拉长
    floatArrayOf(0.37f, -110f, 0.89f, 1.18f, -2f),
    floatArrayOf(0.40f, -26f, 0.87f, 1.22f, -1f),
    floatArrayOf(0.42f, 0f, 1.10f, 0.86f, 0f), // 落地 1 触地
    floatArrayOf(0.47f, 0f, 1.26f, 0.70f, 0f), // 压扁峰值 1
    floatArrayOf(0.53f, -52f, 0.89f, 1.15f, 2.5f), // 弹起拉长
    floatArrayOf(0.575f, -94f, 0.97f, 1.05f, 3.5f), // 顶点 1
    floatArrayOf(0.605f, -44f, 0.91f, 1.11f, 1.5f),
    floatArrayOf(0.62f, 0f, 1.08f, 0.88f, 0f), // 落地 2 触地
    floatArrayOf(0.655f, 0f, 1.18f, 0.79f, 0f), // 压扁峰值 2
    floatArrayOf(0.685f, -24f, 0.93f, 1.09f, -2.5f),
    floatArrayOf(0.705f, -40f, 0.98f, 1.03f, -3f), // 顶点 2
    floatArrayOf(0.73f, -10f, 0.95f, 1.06f, -1f),
    floatArrayOf(0.74f, 0f, 1.05f, 0.92f, 0f), // 落地 3 触地
    floatArrayOf(0.77f, 0f, 1.11f, 0.87f, 0f), // 压扁峰值 3
    floatArrayOf(0.84f, 0f, 0.96f, 1.06f, 3f), // 回弹 + 扭屁股
    floatArrayOf(0.97f, 0f, 1.03f, 0.98f, -3.5f),
    floatArrayOf(1.10f, 0f, 0.99f, 1.02f, 2.8f),
    floatArrayOf(1.24f, 0f, 1.01f, 1.00f, -2f),
    floatArrayOf(1.40f, 0f, 1.00f, 1.01f, 1.2f),
    floatArrayOf(1.55f, 0f, 1f, 1f, 0f),
)

private fun iconPose(wt: Float, amp: Float): IconPose {
    if (amp <= 0f) return IconPose(0f, 1f, 1f, 0f)
    val keys = ICON_KEYS
    val raw: FloatArray = when {
        wt <= keys.first()[0] -> keys.first()
        wt >= keys.last()[0] -> keys.last()
        else -> {
            var i = 0
            while (i < keys.size - 2 && wt > keys[i + 1][0]) i++
            val a = keys[i]
            val b = keys[i + 1]
            val p = ((wt - a[0]) / (b[0] - a[0])).coerceIn(0f, 1f)
            val e = p * p * (3f - 2f * p) // smoothstep
            FloatArray(5) { j -> a[j] + (b[j] - a[j]) * e }
        }
    }
    var scaleX = 1f + (raw[2] - 1f) * amp
    var scaleY = 1f + (raw[3] - 1f) * amp
    var rotation = raw[4] * amp
    if (wt > 1.55f) {
        // 落定后轻呼吸 + 左右轻扭（等待主页就绪时也一直活着）
        val t = wt - 1.55f
        val breathe = sin(t * (2f * PI.toFloat()) / 1.7f)
        scaleY += 0.016f * amp * breathe
        scaleX -= 0.010f * amp * breathe
        rotation += 1.4f * amp * sin(t * (2f * PI.toFloat()) / 2.3f)
    }
    return IconPose(raw[1] * amp, scaleX, scaleY, rotation)
}

/** 落地炸开粒子：爱心 / 星星 / 音符，确定性伪随机（种子固定不闪烁）。 */
private data class BurstParticle(
    val angleDeg: Float,
    val distDp: Float,
    val type: Int, // 0 爱心 1 星星 2 音符
    val color: Color,
    val sizeDp: Float,
    val delay: Float,
)

private data class Burst(
    val t0: Float,
    val particles: List<BurstParticle>,
    val power: Float,
    val aroundIconCenter: Boolean,
)

private fun burstParticles(seed: Int, count: Int): List<BurstParticle> {
    val rnd = Random(seed)
    val colors = listOf(SplashRed, SplashPink, SplashOrange, SplashGold)
    return List(count) { i ->
        val spread = if (count <= 1) 0.5f else i.toFloat() / (count - 1)
        BurstParticle(
            angleDeg = -168f + spread * 156f + (rnd.nextFloat() - 0.5f) * 18f,
            distDp = 58f + rnd.nextFloat() * 74f,
            type = i % 3,
            color = colors[i % colors.size],
            sizeDp = 10f + rnd.nextFloat() * 9f,
            delay = rnd.nextFloat() * 0.05f,
        )
    }
}

private fun heartPath(cx: Float, cy: Float, s: Float): Path = Path().apply {
    moveTo(cx, cy + s * 0.36f)
    cubicTo(
        cx - s * 0.56f, cy - s * 0.04f,
        cx - s * 0.32f, cy - s * 0.54f,
        cx, cy - s * 0.18f,
    )
    cubicTo(
        cx + s * 0.32f, cy - s * 0.54f,
        cx + s * 0.56f, cy - s * 0.04f,
        cx, cy + s * 0.36f,
    )
    close()
}

private fun DrawScope.drawHeart(cx: Float, cy: Float, s: Float, color: Color) {
    drawPath(heartPath(cx, cy, s), color)
}

/** 四角星闪光。 */
private fun DrawScope.drawSparkle(cx: Float, cy: Float, s: Float, color: Color) {
    val path = Path().apply {
        moveTo(cx, cy - s * 0.5f)
        quadraticBezierTo(cx + s * 0.10f, cy - s * 0.10f, cx + s * 0.5f, cy)
        quadraticBezierTo(cx + s * 0.10f, cy + s * 0.10f, cx, cy + s * 0.5f)
        quadraticBezierTo(cx - s * 0.10f, cy + s * 0.10f, cx - s * 0.5f, cy)
        quadraticBezierTo(cx - s * 0.10f, cy - s * 0.10f, cx, cy - s * 0.5f)
        close()
    }
    drawPath(path, color)
}

/** 小音符字形（粒子用）：符头椭圆 + 符干 + 符尾。 */
private fun DrawScope.drawNoteGlyph(cx: Float, cy: Float, s: Float, color: Color) {
    rotate(-18f, Offset(cx - s * 0.16f, cy + s * 0.26f)) {
        drawOval(
            color,
            topLeft = Offset(cx - s * 0.44f, cy + s * 0.05f),
            size = Size(s * 0.56f, s * 0.42f),
        )
    }
    drawLine(
        color,
        start = Offset(cx + s * 0.10f, cy + s * 0.22f),
        end = Offset(cx + s * 0.10f, cy - s * 0.48f),
        strokeWidth = s * 0.11f,
        cap = StrokeCap.Round,
    )
    val flag = Path().apply {
        moveTo(cx + s * 0.10f, cy - s * 0.48f)
        quadraticBezierTo(cx + s * 0.48f, cy - s * 0.40f, cx + s * 0.40f, cy - s * 0.08f)
        quadraticBezierTo(cx + s * 0.30f, cy - s * 0.26f, cx + s * 0.10f, cy - s * 0.26f)
        close()
    }
    drawPath(flag, color)
}

/** 底部带脸小音符：彩色符身 + 黑眼睛 + 微笑 + 粉腮红。 */
@Composable
private fun CuteNote(color: Color, blush: Color, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        // 符尾
        val flag = Path().apply {
            moveTo(w * 0.66f, h * 0.12f)
            quadraticBezierTo(w * 0.98f, h * 0.18f, w * 0.90f, h * 0.46f)
            quadraticBezierTo(w * 0.80f, h * 0.30f, w * 0.66f, h * 0.30f)
            close()
        }
        drawPath(flag, color)
        // 符干
        drawLine(
            color,
            start = Offset(w * 0.66f, h * 0.70f),
            end = Offset(w * 0.66f, h * 0.13f),
            strokeWidth = w * 0.10f,
            cap = StrokeCap.Round,
        )
        // 符头（微倾）
        rotate(-18f, Offset(w * 0.40f, h * 0.74f)) {
            drawOval(
                color,
                topLeft = Offset(w * 0.09f, h * 0.54f),
                size = Size(w * 0.62f, h * 0.40f),
            )
        }
        // 高光
        drawOval(
            Color.White.copy(alpha = 0.35f),
            topLeft = Offset(w * 0.20f, h * 0.58f),
            size = Size(w * 0.18f, h * 0.09f),
        )
        // 腮红
        drawOval(
            blush.copy(alpha = 0.9f),
            topLeft = Offset(w * 0.13f, h * 0.78f),
            size = Size(w * 0.17f, h * 0.09f),
        )
        drawOval(
            blush.copy(alpha = 0.9f),
            topLeft = Offset(w * 0.51f, h * 0.78f),
            size = Size(w * 0.17f, h * 0.09f),
        )
        // 眼睛
        drawCircle(SplashFaceInk, radius = w * 0.045f, center = Offset(w * 0.30f, h * 0.72f))
        drawCircle(SplashFaceInk, radius = w * 0.045f, center = Offset(w * 0.50f, h * 0.72f))
        // 微笑
        drawArc(
            color = SplashFaceInk,
            startAngle = 20f,
            sweepAngle = 140f,
            useCenter = false,
            topLeft = Offset(w * 0.33f, h * 0.69f),
            size = Size(w * 0.14f, h * 0.12f),
            style = Stroke(width = w * 0.035f, cap = StrokeCap.Round),
        )
    }
}

/** 底部一只蹦跳小音符（蹦起拉长、落地压扁、歪头、影子缩放）。 */
@Composable
private fun BouncingNote(
    color: Color,
    blush: Color,
    phaseOffset: Float,
    tSec: Float,
    amp: Float,
) {
    val cycle = 0.62f
    val ph = ((tSec / cycle + phaseOffset) % 1f + 1f) % 1f
    val jump = sin(ph * PI.toFloat()) // 0 落地 → 1 顶点 → 0 落地
    val yDp = -30f * amp * jump * jump * (3f - 2f * jump)
    val scaleY = 1f + amp * (0.14f * jump - 0.20f * (1f - jump) * (1f - jump))
    val scaleX = 1f + (1f - scaleY) * 0.7f
    val tilt = 8f * amp * sin(ph * 2f * PI.toFloat())
    Box(Modifier.size(54.dp, 66.dp)) {
        // 影子：蹦得越高越小越淡，落地最大最实
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width * (0.78f - 0.34f * jump * amp)
            drawOval(
                Color.Black.copy(alpha = 0.16f - 0.09f * jump * amp),
                topLeft = Offset((size.width - w) / 2f, size.height - 7f * density),
                size = Size(w, 7f * density),
            )
        }
        CuteNote(
            color, blush,
            Modifier.size(46.dp, 58.dp)
                .align(Alignment.TopCenter)
                .offset(y = yDp.dp)
                .graphicsLayer {
                    this.scaleX = scaleX
                    this.scaleY = scaleY
                    rotationZ = tilt
                    transformOrigin = TransformOrigin(0.5f, 1f)
                },
        )
    }
}

/** 两边浮动爱心。 */
@Composable
private fun FloatingHeart(color: Color, phase: Float, tSec: Float, amp: Float) {
    val yDp = -7f * amp * (0.5f + 0.5f * sin(tSec * 2.1f + phase))
    val scale = 1f + 0.10f * amp * sin(tSec * 2.6f + phase)
    Canvas(
        Modifier.size(26.dp)
            .offset(y = yDp.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale },
    ) {
        drawHeart(size.width / 2f, size.height / 2f, size.minDimension * 0.92f, color)
    }
}

/**
 * 底部舞台：三只带脸小音符（红/粉/橙，错开节奏一直蹦）+ 两边
 * 爱心浮动 + 周围爱心星星闪烁。无版本号、无进度条。
 * amp=0 时全部静止（静态帧）。
 */
@Composable
private fun SplashBottomStage(tSec: Float, amp: Float) {
    Box(Modifier.width(340.dp).height(118.dp)) {
        // 周围闪烁的星星与小爱心（位置固定，相位错开）
        Canvas(Modifier.fillMaxSize()) {
            val spots = listOf(
                Triple(0.06f, 0.22f, 0.0f), Triple(0.16f, 0.72f, 1.7f),
                Triple(0.30f, 0.10f, 3.1f), Triple(0.50f, 0.06f, 0.9f),
                Triple(0.70f, 0.12f, 2.4f), Triple(0.85f, 0.68f, 4.0f),
                Triple(0.94f, 0.26f, 5.2f), Triple(0.42f, 0.88f, 2.9f),
                Triple(0.60f, 0.90f, 1.2f),
            )
            val colors = listOf(SplashGold, SplashPink, SplashOrange, SplashRed)
            spots.forEachIndexed { i, (fx, fy, phase) ->
                val twinkle = if (amp <= 0f) 0.35f else
                    0.20f + 0.80f * (0.5f + 0.5f * sin(tSec * 2.8f + phase))
                val s = (8f + (i % 3) * 2.5f) * density *
                    (0.75f + 0.35f * twinkle * amp.coerceAtLeast(0.4f))
                val cx = size.width * fx
                val cy = size.height * fy
                val col = colors[i % colors.size].copy(alpha = twinkle)
                if (i % 3 == 1) drawHeart(cx, cy, s, col)
                else drawSparkle(cx, cy, s, col)
            }
        }
        Row(
            Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FloatingHeart(SplashPink, phase = 0f, tSec = tSec, amp = amp)
            Spacer(Modifier.width(16.dp))
            BouncingNote(SplashRed, SplashBlush, 0f, tSec, amp)
            Spacer(Modifier.width(10.dp))
            BouncingNote(SplashPink, Color(0xFFFFD3DC), 0.33f, tSec, amp)
            Spacer(Modifier.width(10.dp))
            BouncingNote(SplashOrange, SplashBlush, 0.66f, tSec, amp)
            Spacer(Modifier.width(16.dp))
            FloatingHeart(SplashRed, phase = 2.1f, tSec = tSec, amp = amp)
        }
    }
}

/**
 * 启动开屏（替换动效 17 启动声波）：新图标原图整图
 * （R.drawable.splash_icon，透明底，不拆不重画）首帧落定位静帧
 * 与系统启动图（windowBackground，splash_window*.xml：同图
 * 148dp、中心上移 42dp、空气底）同图同位无缝交接，随即蹲下
 * 蓄力蹦上天、落地压扁连蹦三下越蹦越矮、左右扭屁股轻呼吸，
 * 落地爱心/星星/
 * 音符炸开；字标 Flyme Music 字母逐个蹦跳升起后一道光扫过；
 * 底部三只带脸小音符一直蹦 +「正在打开你的音乐…」省略号动画，
 * 无版本号无进度条；背景为主题空气底，干净无底纹。点任意处跳过。
 *
 * 时长口径：首启/换包（Store.lastSplashVersionCode 与当前包
 * versionCode 不一致）播 4.2s 完整版并记录版本；日常 3.0s 等比
 * 缩放（同一时间轴，手感保留）。时间轴以 wav 秒计
 * （flyme_splash.wav 3.6s），动画与音效同倍率缩放，三次 boing
 * 与三次落地始终对齐，音效不裁剪、尾音完整播完。收尾不硬切：
 * 最后约 0.55 个 wav 秒整屏缓缓淡出微放大，同时等音效自然播完
 * （onComplete）才 onDone，音效异常时有超时兜底不卡启动。
 * 系统动画倍率小于 1 时等比再压缩。
 *
 * 完成口径：现有 AppRoot 只给 onDone 回调、主页在下层同步组合，
 * 没有主页就绪信号——故开屏时长即最短停留，[homeReady] 默认
 * true 播完即进；若将来 AppRoot 传入真实就绪状态，最短时长后
 * 未就绪则底部小音符与图标呼吸继续蹦、等就绪再进，不假装加载。
 *
 * 动效强度（rememberFlymeMotionIntensity）：2 拉满；1 幅度减半
 * （位移/挤压/粒子距离乘 amplitude，时长不变）；0 静态品牌帧
 * 短暂停留直进主页、不播音效（完整版不记版本，下次开动效仍播
 * 完整版）。音效受设置「开屏音效」控制（默认开），跳过即停。
 * 震动受设置「开屏震动」控制（默认开，见 SplashHaptics）：三次
 * 落地越蹦越轻 + 收尾小震，跟随系统触觉设置，强度 0 不震，
 * 跳过即停。
 */
@Composable
fun SplashCover(homeReady: Boolean = true, onDone: () -> Unit) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val intensity = rememberFlymeMotionIntensity()
    val amp = FlymeMotion.amplitude(intensity)
    val animatorScale = rememberAnimatorScale()
    val store = remember(context) { Store.get(context.applicationContext) }

    // 当前包 versionCode（工程未启用 BuildConfig，走包信息，
    // 与 data/AppUpdate 同口径）
    val versionCode = remember(context) {
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
            else @Suppress("DEPRECATION") info.versionCode.toLong()
        } catch (_: Exception) {
            0L
        }
    }
    val fullVersion = remember {
        versionCode > 0 && store.lastSplashVersionCode.toLong() != versionCode
    }
    // 系统倍率封顶 1、保底 0.75：调慢不拖长，调快也不把开屏压没
    val scaleF = if (animatorScale > 0f) animatorScale.coerceIn(0.75f, 1f) else 1f
    val durationMs = ((if (fullVersion) 4200f else 3000f) * scaleF).toInt()
    val minDurationMs = if (intensity <= 0) 320 else durationMs

    val sound = remember(context) { SplashSoundPlayer(context) }
    // 音效是否已自然播完（没播/静音/关开关时视为已完，不拖启动）
    var soundDone by remember { mutableStateOf(true) }
    val haptics = remember(context) { SplashHaptics(context) }
    var finished by remember { mutableStateOf(false) }
    fun finish() {
        if (!finished) {
            finished = true
            sound.stop() // 跳过淡出停声；自然播完已释放、此处无操作
            haptics.cancel() // 跳过即停震，不拖进主页
            onDone()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            sound.release()
            haptics.cancel()
        }
    }
    LaunchedEffect(Unit) {
        if (fullVersion && intensity > 0) {
            // 完整版开播即记版本：中途跳过也算看过，下次走日常版
            store.lastSplashVersionCode = versionCode.toInt()
        }
        if (intensity > 0 && store.splashSound) {
            // 变速倍率 = wav 时长 / 开屏时长，boing 与落点同步；
            // 真播起来才等它播完，静音/焦点被拒不等待
            sound.onComplete = { soundDone = true }
            soundDone = !sound.play(3600f / durationMs)
        }
        if (intensity > 0 && store.splashHaptic) {
            // 一条 waveform 预排三次落地 + 收尾，时刻与动画同轴换算
            haptics.play(durationMs, amp)
        }
    }

    // 帧时钟：elapsed 驱动全部编排；播完后继续跑，退出淡出与
    // 等待就绪期间底部小音符/呼吸不断
    var elapsedMs by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameMillis { it }
        while (true) {
            val now = withFrameMillis { it }
            elapsedMs = (now - start).toFloat()
        }
    }
    // 等动画走完 + 主页就绪 + 音效自然播完才跳转；音效回调丢失
    // 时最多再等 2s 兜底，绝不卡在开屏。音效含尾部淡出+静音
    // 垫，onComplete 在静音里触发，finish 的 stop 不截尾音
    LaunchedEffect(elapsedMs >= minDurationMs, homeReady, soundDone) {
        if (elapsedMs >= minDurationMs && homeReady) {
            if (!soundDone) {
                kotlinx.coroutines.delay(2000)
            }
            finish()
        }
    }

    // wav 时间轴（秒）：强度 0 直接取落定帧
    val wt = if (intensity <= 0) 3.6f else elapsedMs * 3.6f / durationMs
    val tSec = elapsedMs / 1000f
    val pose = iconPose(wt, amp)
    // 图标首帧即不透明落定位，与系统启动图同图同位交接，不淡入
    // 影子随高度缩放：越高越小越淡，压扁时随 scaleX 变宽；
    // 系统启动图无影子，首帧后渐入避免 pop（强度 0 时 wt=3.6 直接全显）
    val heightNorm = (-pose.yDp / 240f).coerceIn(0f, 1f)
    val shadowWidthDp = (98f - 52f * heightNorm) * pose.scaleX
    val shadowAlpha = (0.20f - 0.13f * heightNorm) *
        (if (c.dark) 0.45f else 1f) * (wt / 0.30f).coerceIn(0f, 1f)

    val bursts = remember {
        listOf(
            Burst(0.42f, burstParticles(11, 14), 1f, false),
            Burst(0.62f, burstParticles(22, 10), 0.7f, false),
            Burst(0.74f, burstParticles(33, 8), 0.5f, false),
            Burst(2.82f, burstParticles(44, 16), 1.1f, true),
        )
    }

    // 收尾淡出：最后 0.55 个 wav 秒整屏缓淡 + 微放大，
    // 与 AppRoot 的退出淡出衔接，不再硬切进主页
    val fadeP = if (intensity <= 0) 0f else
        ((wt - 3.05f) / 0.55f).coerceIn(0f, 1f)
    val fadeEase = fadeP * fadeP * (3f - 2f * fadeP)
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer {
                alpha = 1f - fadeEase
                val s = 1f + 0.035f * fadeEase
                scaleX = s
                scaleY = s
            }
            .background(c.air)
            .semantics { contentDescription = "Flyme Music 启动中，点按跳过" }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { finish() },
    ) {
        Column(
            Modifier.align(Alignment.Center).offset(y = (-48).dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 图标舞台：影子 + 原图整图 + 落地粒子（舞台不裁剪，
            // 图标蹦起时可超出舞台上沿）
            Box(Modifier.width(300.dp).height(272.dp)) {
                Canvas(Modifier.fillMaxSize()) {
                    val groundY = size.height - 26f * density
                    val w = shadowWidthDp * density
                    drawOval(
                        Color.Black.copy(alpha = shadowAlpha),
                        topLeft = Offset(size.width / 2f - w / 2f, groundY - 9f * density),
                        size = Size(w, 18f * density),
                    )
                }
                Image(
                    painter = painterResource(R.drawable.splash_icon),
                    contentDescription = null,
                    modifier = Modifier.size(148.dp)
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 26.dp)
                        .offset(y = pose.yDp.dp)
                        .graphicsLayer {
                            scaleX = pose.scaleX
                            scaleY = pose.scaleY
                            rotationZ = pose.rotation
                            transformOrigin = TransformOrigin(0.5f, 1f)
                        },
                )
                Canvas(Modifier.fillMaxSize()) {
                    val cx = size.width / 2f
                    val groundY = size.height - 26f * density
                    val iconCenterY = groundY - 74f * density
                    bursts.forEach { burst ->
                        val originY = if (burst.aroundIconCenter) iconCenterY else groundY
                        val visible = if (intensity == 1) {
                            burst.particles.filterIndexed { i, _ -> i % 2 == 0 }
                        } else {
                            burst.particles
                        }
                        visible.forEachIndexed { i, p ->
                            val prog = (wt - burst.t0 - p.delay) / 0.6f
                            if (prog in 0f..1f && amp > 0f) {
                                val ease = 1f - (1f - prog) * (1f - prog) * (1f - prog)
                                val dist = p.distDp * burst.power *
                                    (0.45f + 0.55f * amp) * ease
                                val rad = p.angleDeg * PI.toFloat() / 180f
                                val x = cx + cos(rad) * dist * density
                                val y = originY + sin(rad) * dist * density +
                                    72f * prog * prog * density
                                val alpha = (1f - prog) *
                                    (prog * 6f).coerceIn(0f, 1f)
                                val s = p.sizeDp * density *
                                    (0.6f + 0.4f * sin(prog * PI.toFloat()))
                                val col = p.color.copy(alpha = alpha)
                                rotate(
                                    prog * 120f * if (i % 2 == 0) 1f else -1f,
                                    Offset(x, y),
                                ) {
                                    when (p.type) {
                                        0 -> drawHeart(x, y, s, col)
                                        1 -> drawSparkle(x, y, s, col)
                                        else -> drawNoteGlyph(x, y, s, col)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            // 字标：字母逐个蹦跳升起 + 光扫
            Box {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    "Flyme Music".forEachIndexed { i, ch ->
                        if (ch == ' ') {
                            Spacer(Modifier.width(11.dp))
                        } else {
                            val start = 1.15f + i * 0.10f
                            val p = ((wt - start) / 0.38f).coerceIn(0f, 1f)
                            val rise = 1f - (1f - p) * (1f - p) * (1f - p)
                            val yDp = 24f * (1f - rise) -
                                9f * amp * sin(p * PI.toFloat())
                            val squash = 1f - 0.15f * amp *
                                sin(((p - 0.65f) / 0.35f).coerceIn(0f, 1f) * PI.toFloat())
                            Text(
                                ch.toString(),
                                style = TextStyle(
                                    fontSize = 37.sp,
                                    lineHeight = 44.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (i < 5) c.ink else SplashRed,
                                ),
                                modifier = Modifier.offset(y = yDp.dp)
                                    .graphicsLayer {
                                        alpha = (p * 2f).coerceIn(0f, 1f)
                                        scaleY = squash
                                        rotationZ = (if (i % 2 == 0) -6f else 6f) *
                                            amp * (1f - p)
                                        transformOrigin = TransformOrigin(0.5f, 1f)
                                    },
                            )
                        }
                    }
                }
                val sweepP = ((wt - 2.25f) / 0.7f).coerceIn(0f, 1f)
                if (sweepP in 0.01f..0.99f && amp > 0f) {
                    Box(
                        Modifier.matchParentSize()
                            .clip(RoundedCornerShape(10.dp)),
                    ) {
                        Box(
                            Modifier.fillMaxHeight().width(64.dp)
                                .offset(x = (-70f + 360f * sweepP).dp)
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(
                                            Color.Transparent,
                                            Color.White.copy(
                                                alpha = 0.45f *
                                                    sin(sweepP * PI.toFloat()),
                                            ),
                                            Color.Transparent,
                                        ),
                                    ),
                                ),
                        )
                    }
                }
            }
        }

        // 底部：三只小音符一直蹦 + 省略号动画（无版本号/进度条）；
        // 系统启动图无底部舞台，首帧后渐入避免 pop
        Column(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp)
                .graphicsLayer { alpha = (wt / 0.35f).coerceIn(0f, 1f) },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SplashBottomStage(tSec = tSec, amp = amp)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "正在打开你的音乐",
                    style = TextStyle(
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = c.ink2,
                        letterSpacing = 1.sp,
                    ),
                )
                val dots = if (amp <= 0f) 3 else (elapsedMs / 360f).toInt() % 4
                repeat(3) { i ->
                    Text(
                        ".",
                        style = TextStyle(
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = SplashRed,
                        ),
                        modifier = Modifier.graphicsLayer {
                            alpha = if (i < dots) 1f else 0.15f
                        },
                    )
                }
            }
        }
    }
}
