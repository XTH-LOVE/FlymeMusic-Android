package com.xthlove.flymemusic.player

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import android.view.KeyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * 第三批 A 的硬件/传感器层（28 节拍闪光灯 / 29 摇一摇 / 30 耳机多击）。
 * UI 宿主见 ui/PartyHost.kt；本文件不依赖 Compose，可独立核逻辑。
 */

// ================= 28 节拍闪光灯派对 =================

/**
 * 节拍闪光灯控制器：订阅真实频谱鼓点（SpectrumBus，ExoPlayer PCM
 * onset 检测），鼓点来时脉冲闪光灯（CameraManager.setTorchMode，
 * 无需 CAMERA 权限）并发布屏幕闪层强度（UI 叠一层白闪）。
 *
 * 光敏安全（硬约束，不可调）：
 * - 任意两次闪烁间隔 ≥ [MIN_FLASH_INTERVAL_MS]（334ms），
 *   即闪烁频率 ≤ 3 次/秒（WCAG 2.3.1 光敏阈值）；
 * - 单次闪光灯点亮 ≤ [TORCH_PULSE_MS]（110ms）即熄；
 * - 连续运行 [MAX_SESSION_MS]（5 分钟）自动停并回调 UI 关开关，
 *   避免忘关一直闪、电量与发热失控；
 * - 屏幕闪层透明度上限 0.38，不做全屏纯白爆闪。
 *
 * 限制如实：闪光灯被相机/其他应用占用时 setTorchMode 会失败或被
 * 系统收回（TorchCallback.onTorchModeUnavailable），此时只闪屏幕，
 * [torchAvailable] 置 false 供 UI 提示；部分机型闪光灯有硬件限频，
 * 高频脉冲可能被系统合并，表现为闪得稀疏，不是 bug。
 */
class PartyFlashController(context: Context) {
    private val appContext = context.applicationContext
    private val cameraManager =
        appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** 带闪光灯的相机 id（优先后置），无闪光灯硬件为 null。 */
    val torchCameraId: String? = try {
        val ids = cameraManager?.cameraIdList?.toList().orEmpty()
        ids.firstOrNull { id ->
            val ch = cameraManager?.getCameraCharacteristics(id)
            ch?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                ch.get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        } ?: ids.firstOrNull { id ->
            cameraManager?.getCameraCharacteristics(id)
                ?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    } catch (_: Exception) { null }

    private val _torchAvailable = MutableStateFlow(torchCameraId != null)
    val torchAvailable: StateFlow<Boolean> = _torchAvailable

    /** 屏幕闪层强度 0..1（UI 再乘上限透明度），鼓点冲高后快速衰减。 */
    private val _screenFlash = MutableStateFlow(0f)
    val screenFlash: StateFlow<Float> = _screenFlash

    private var job: Job? = null
    private var spectrumAcquired = false
    private var torchOffJob: Job? = null
    @Volatile private var torchOn = false
    private var lastFlashAtMs = 0L
    private var lastBeatAtMs = 0L

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId == torchCameraId) {
                _torchAvailable.value = false
                torchOn = false
            }
        }
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchCameraId) {
                _torchAvailable.value = true
                torchOn = enabled
            }
        }
    }

    val isRunning: Boolean get() = job?.isActive == true

    /**
     * 启动。调用方（PartyHost）保证：开关开 + 已确认光敏提示 +
     * 正在播放。[intensity] 0.2..1 缩放触发门限与屏幕闪强度；
     * [onAutoStop] 满 5 分钟自动停时回调（UI 关开关+提示）。
     */
    fun start(
        useTorch: Boolean,
        useScreen: Boolean,
        intensity: Float,
        onAutoStop: () -> Unit,
    ) {
        stop()
        // 派对闪光灯是频谱消费者（后台也要鼓点，登记后 FFT 才跑）
        SpectrumBus.acquire(background = true)
        spectrumAcquired = true
        val startedAt = SystemClock.elapsedRealtime()
        try { cameraManager?.registerTorchCallback(torchCallback, null) }
        catch (_: Exception) { /* 注册失败不影响闪烁本身 */ }
        job = scope.launch {
            SpectrumBus.frame.collect { frame ->
                val now = SystemClock.elapsedRealtime()
                if (now - startedAt >= MAX_SESSION_MS) {
                    stop()
                    onAutoStop()
                    return@collect
                }
                // 只认新鼓点；强度门限随 intensity 反向缩放
                // （强度高 = 弱鼓点也闪，强度低 = 只闪重拍）
                val threshold = 0.62f - intensity.coerceIn(0.2f, 1f) * 0.42f
                if (frame.beat <= threshold || frame.beatAtMs == lastBeatAtMs) {
                    return@collect
                }
                lastBeatAtMs = frame.beatAtMs
                // 光敏限频：距上次闪烁不足 334ms 的鼓点直接丢弃
                if (now - lastFlashAtMs < MIN_FLASH_INTERVAL_MS) return@collect
                lastFlashAtMs = now
                if (useTorch) pulseTorch()
                if (useScreen) {
                    _screenFlash.value =
                        (frame.beat * intensity).coerceIn(0f, 1f)
                    scope.launch {
                        delay(90)
                        // 衰减尾巴：两步落回 0，避免硬切
                        _screenFlash.value *= 0.35f
                        delay(70)
                        if (SystemClock.elapsedRealtime() - lastFlashAtMs >= 150) {
                            _screenFlash.value = 0f
                        }
                    }
                }
            }
        }
    }

    private fun pulseTorch() {
        val id = torchCameraId ?: return
        try {
            cameraManager?.setTorchMode(id, true)
            torchOn = true
        } catch (_: Exception) {
            _torchAvailable.value = false
            return
        }
        torchOffJob?.cancel()
        torchOffJob = scope.launch {
            delay(TORCH_PULSE_MS)
            setTorchOff()
        }
    }

    private fun setTorchOff() {
        val id = torchCameraId ?: return
        try { cameraManager?.setTorchMode(id, false) } catch (_: Exception) { }
        torchOn = false
    }

    /** 停止并确保闪光灯熄灭、屏幕闪层归零（幂等）。 */
    fun stop() {
        if (spectrumAcquired) {
            spectrumAcquired = false
            SpectrumBus.release(background = true)
        }
        job?.cancel(); job = null
        torchOffJob?.cancel(); torchOffJob = null
        if (torchOn) setTorchOff()
        _screenFlash.value = 0f
        try { cameraManager?.unregisterTorchCallback(torchCallback) }
        catch (_: Exception) { }
    }

    companion object {
        /** 两次闪烁最小间隔：≤3 次/秒（光敏安全硬上限）。 */
        const val MIN_FLASH_INTERVAL_MS = 334L
        /** 单次闪光灯点亮时长。 */
        const val TORCH_PULSE_MS = 110L
        /** 连续运行自动停止（5 分钟）。 */
        const val MAX_SESSION_MS = 5 * 60_000L
        /** 屏幕闪层透明度上限（UI 侧乘此值）。 */
        const val SCREEN_FLASH_MAX_ALPHA = 0.38f
    }
}

// ================= 29 摇一摇切歌 =================

/**
 * 摇一摇检测：加速度计去重力（低通分离）后看线性加速度。
 * 防误触三件套：
 * - 幅度阈值：灵敏度 0..1 映射 24..11 m/s²（走路约 3-6，
 *   故意甩动通常 >15）；
 * - 方向反转计数：主导轴符号在 [WINDOW_MS] 内反转 ≥2 次
 *   （来回摇）才触发，单次甩/掉落/放桌上不触发；
 * - 冷却 [COOLDOWN_MS]：触发后 1.6 秒内不再触发，
 *   一次摇晃只切一首。
 * 传感器以 SENSOR_DELAY_GAME 注册（约 50Hz），仅开关开时注册，
 * 关/离开宿主立即注销，不常驻耗电。
 */
class ShakeDetector(
    context: Context,
    private val onShake: () -> Unit,
) : SensorEventListener {
    private val sensorManager =
        context.applicationContext
            .getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer =
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    val hasSensor: Boolean get() = accelerometer != null

    @Volatile var sensitivity: Float = 0.5f

    private val gravity = FloatArray(3)
    private var gravityInit = false
    private var lastSign = 0
    private var reversals = 0
    private var windowStartMs = 0L
    private var lastTriggerMs = 0L
    private var running = false

    fun start() {
        if (running || accelerometer == null) return
        running = sensorManager?.registerListener(
            this, accelerometer, SensorManager.SENSOR_DELAY_GAME,
        ) == true
        gravityInit = false
        reversals = 0
        lastSign = 0
    }

    fun stop() {
        if (!running) return
        try { sensorManager?.unregisterListener(this) } catch (_: Exception) { }
        running = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTriggerMs < COOLDOWN_MS) return
        // 低通估重力（alpha 0.8），线性加速度 = 原始 - 重力
        if (!gravityInit) {
            event.values.copyInto(gravity)
            gravityInit = true
            return
        }
        val linear = FloatArray(3)
        for (i in 0..2) {
            gravity[i] = 0.8f * gravity[i] + 0.2f * event.values[i]
            linear[i] = event.values[i] - gravity[i]
        }
        val magnitude = sqrt(
            linear[0] * linear[0] + linear[1] * linear[1] + linear[2] * linear[2],
        )
        val threshold = 24f - sensitivity.coerceIn(0f, 1f) * 13f
        if (magnitude < threshold) return
        // 主导轴符号（取绝对值最大的轴）
        val dominant = linear.maxByOrNull { kotlin.math.abs(it) } ?: return
        val sign = if (dominant > 0) 1 else -1
        if (now - windowStartMs > WINDOW_MS) {
            windowStartMs = now
            reversals = 0
            lastSign = sign
            return
        }
        if (lastSign != 0 && sign != lastSign) {
            reversals++
            lastSign = sign
            if (reversals >= 2) {
                reversals = 0
                lastSign = 0
                lastTriggerMs = now
                onShake()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) { }

    companion object {
        const val WINDOW_MS = 800L
        const val COOLDOWN_MS = 1600L
    }
}

// ================= 30 耳机敲击/线控多击 =================

/**
 * 耳机多击识别总线：把「耳机键」事件（KEYCODE_HEADSETHOOK /
 * KEYCODE_MEDIA_PLAY_PAUSE）按判定窗计数结算：
 * 单击 = 播放/暂停，双击 = 下一首，三击及以上 = 上一首。
 *
 * 耳机差异（尽力而为，如实说明）：
 * - 有线单键线控、部分蓝牙耳机发 HEADSETHOOK：多击由本总线识别，
 *   这是本功能主要覆盖对象；
 * - 多数真无线耳机（AirPods/小米/华为等）双击在耳机固件里就
 *   译成 KEYCODE_MEDIA_NEXT 直接发来，系统/MediaSession 默认
 *   已处理切歌，本总线放行不拦截（[onMediaKey] 返回 false）；
 * - 只发 MEDIA_PLAY / MEDIA_PAUSE 明确指令的耳机同样放行，
 *   单击不延迟；
 * - 个别耳机的敲击（敲耳机壳）由耳机自己识别，App 拿不到原始
 *   敲击事件，只能收到它译出的媒体键，行为同上。
 *
 * 代价：开关开启时，HEADSETHOOK 单击要等判定窗（默认 380ms）
 * 才执行播放/暂停。开关默认关，关时全部放行、零延迟。
 *
 * 接入点：前台 MainActivity.dispatchKeyEvent 与后台
 * PlaybackService 的 MediaSession.Callback.onMediaButtonEvent
 * 都先问 [onMediaKey]，返回 true 表示已消费。
 * 动作处理器两层：ui/PartyHost 注册 UI 层（带 toast），
 * PlayerController/PlaybackService 注册常驻兜底层——后台、
 * Activity 销毁、进程被媒体键冷拉起时多击都有效；两层都缺席
 * 时放行走系统默认。长按不误判（见 onMediaKey）。
 */
object HeadsetTapBus {
    @Volatile var enabled: Boolean = false
    @Volatile var windowMs: Long = 380L
    /** 双击/三击动作（设置页可选）：next/previous/favorite/voice/none。 */
    @Volatile var doubleAction: String = "next"
    @Volatile var tripleAction: String = "previous"

    /** 一组动作处理器（UI 宿主版带 toast，兜底版走控制器/服务）。 */
    private class Handlers(
        val toggle: () -> Unit,
        val next: () -> Unit,
        val previous: () -> Unit,
        val favorite: () -> Unit,
        val voice: () -> Unit,
    )

    // 两层处理器：UI 宿主（PartyHost，前台带 toast）优先；
    // 兜底层（PlayerController/PlaybackService 注册）常驻——
    // Activity 销毁、切后台、进程被媒体键冷拉起时多击仍有效。
    // 旧版只有一层且 PartyHost onDispose 就注销，后台多击失效。
    @Volatile private var uiHandlers: Handlers? = null
    @Volatile private var fallbackHandlers: Handlers? = null
    private val handlers: Handlers? get() = uiHandlers ?: fallbackHandlers

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var settleJob: Job? = null
    private var downFallbackJob: Job? = null
    private var tapCount = 0
    private var downAtMs = 0L
    private var longPress = false
    private var downCounted = false

    fun registerHandlers(
        toggle: () -> Unit,
        next: () -> Unit,
        previous: () -> Unit,
        favorite: () -> Unit = {},
        voice: () -> Unit = {},
    ) {
        uiHandlers = Handlers(toggle, next, previous, favorite, voice)
    }

    /** 兜底注册（PlayerController/PlaybackService）：不被 UI 注销影响。 */
    fun registerFallbackHandlers(
        toggle: () -> Unit,
        next: () -> Unit,
        previous: () -> Unit,
        favorite: () -> Unit = {},
        voice: () -> Unit = {},
    ) {
        fallbackHandlers = Handlers(toggle, next, previous, favorite, voice)
    }

    private fun runAction(action: String) {
        val h = handlers ?: return
        when (action) {
            "next" -> h.next()
            "previous" -> h.previous()
            "favorite" -> h.favorite()
            "voice" -> h.voice()
            else -> { /* none：不动作 */ }
        }
    }

    /** 只注销 UI 层，兜底层保留（后台多击不失效）。 */
    fun unregisterHandlers() {
        uiHandlers = null
    }

    private fun countTap() {
        tapCount++
        settleJob?.cancel()
        settleJob = scope.launch {
            delay(windowMs)
            val count = tapCount
            tapCount = 0
            when {
                count >= 3 -> runAction(tripleAction)
                count == 2 -> runAction(doubleAction)
                count == 1 -> handlers?.toggle?.invoke()
            }
        }
    }

    /**
     * 处理一个媒体键事件。返回 true = 已消费，调用方不要再走
     * 默认处理。
     *
     * 长按误判修复（旧版每 ACTION_DOWN 计数）：长按耳机键会
     * 连发 repeat DOWN，旧版把一次长按数成双击/三击误切歌，
     * 且单击在判定窗到时就已触发、长按也先暂停一次。现在：
     * - 短按在 UP 时计数结算（按下时长 >650ms 或出现 repeat
     *   判定为长按：吞掉、不计数、不触发任何动作）；
     * - 个别设备只发 DOWN 不发 UP：900ms 无 UP 按一次短按兜底。
     */
    fun onMediaKey(keyCode: Int, action: Int, repeatCount: Int = 0): Boolean {
        if (!enabled) return false
        if (keyCode != KeyEvent.KEYCODE_HEADSETHOOK &&
            keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        ) return false
        if (handlers == null) return false
        when (action) {
            KeyEvent.ACTION_DOWN -> {
                if (repeatCount > 0) {
                    // 长按连发：标记长按，取消未结算的计数
                    longPress = true
                    downFallbackJob?.cancel()
                    return true
                }
                downAtMs = SystemClock.elapsedRealtime()
                longPress = false
                downCounted = false
                downFallbackJob?.cancel()
                downFallbackJob = scope.launch {
                    delay(900)
                    // 只发 DOWN 的设备兜底：按一次短按计数
                    if (!longPress && !downCounted) {
                        downCounted = true
                        countTap()
                    }
                }
                return true
            }
            KeyEvent.ACTION_UP -> {
                downFallbackJob?.cancel()
                val heldMs = SystemClock.elapsedRealtime() - downAtMs
                if (longPress || heldMs > 650) {
                    // 长按：不误判为单击/多击
                    longPress = false
                    tapCount = 0
                    settleJob?.cancel()
                    return true
                }
                if (!downCounted) {
                    downCounted = true
                    countTap()
                }
                return true
            }
            else -> return true // 其他 action 吞掉防系统默认再触发
        }
    }
}
