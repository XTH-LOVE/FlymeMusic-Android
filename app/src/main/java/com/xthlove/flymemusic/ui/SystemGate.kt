package com.xthlove.flymemusic.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 系统功能首次使用确认门禁（用户要求：所有需要系统功能的，
 * 首次使用时先确认）。
 *
 * 口径：
 * - 首次触发某类系统功能（定位/悬浮窗/通知/安装未知应用/录音/
 *   媒体与文件/闪光灯/传感器等）前，先弹说明框讲清用途与为什么
 *   需要，用户确认后才申请系统权限/跳系统设置/启用硬件；
 * - 确认过的不再弹；拒绝过的也不反复骚扰——再次触发直接返回
 *   false 并由调用方人话提示，想恢复去设置「系统功能确认」重置；
 * - 系统权限已经授予的（老用户）视为已确认，不补弹；
 * - 设置页可一键重置全部确认记录，之后各功能首次使用重新确认。
 *
 * 实现：AppViewModel 持有一个请求流，AppRoot 挂 SystemGateHost
 * 统一弹窗，调用方 suspend 等结果，不散落各页自写弹窗。
 */
data class SystemGateSpec(
    val key: String,
    val title: String,
    val purpose: String,
)

object SystemGates {
    val LOCATION = SystemGateSpec(
        "location", "使用你的位置",
        "天气电台和听歌足迹需要大致位置来查当地天气、记录城市级足迹。" +
            "只取粗略位置，坐标只发给天气服务查天气，不上传轨迹、不后台定位。" +
            "不给也可以手动选城市。",
    )
    val OVERLAY = SystemGateSpec(
        "overlay", "在其他应用上层显示",
        "桌面歌词和宠物悬浮窗需要在其他应用上方显示，需要到系统设置里" +
            "手动允许「显示在其他应用的上层」。两个窗共用这一项权限、" +
            "可同时开启，只显示歌词与播放面板，可拖动、随时关闭。",
    )
    val NOTIFICATIONS = SystemGateSpec(
        "notifications", "发送通知",
        "播放控制、锁屏歌词、歌手新歌提醒和下载完成提示都走系统通知。" +
            "不允许的话播放不受影响，只是通知栏没有控制入口。",
    )
    val INSTALL_UNKNOWN = SystemGateSpec(
        "installUnknown", "安装未知应用",
        "软件自更新下载好新版安装包后，需要系统允许 Flyme Music 拉起安装。" +
            "安装前会校验包名与签名与当前版本一致，假包会被拒绝。" +
            "需要在系统设置里允许一次。",
    )
    val RECORD_AUDIO = SystemGateSpec(
        "recordAudio", "使用麦克风",
        "语音点歌、听歌识曲和哼唱找歌单需要录音。录音只在你主动点开时进行，" +
            "用于识别或转文字，不后台录音、不保存原始录音。",
    )
    val MEDIA_AUDIO = SystemGateSpec(
        "mediaAudio", "读取本地音乐",
        "本地音乐页需要读取手机里的音频文件来建曲库。只读音乐文件，" +
            "不读照片和文档，不上传。",
    )
    val STORAGE_FILES = SystemGateSpec(
        "storageFiles", "选择文件与照片",
        "导入歌单/备份、导出文件、照片配乐和 AI 发图需要打开系统文件或照片" +
            "选择器。你选中的文件才会被读取，没选的不会碰。",
    )
    val FLASHLIGHT = SystemGateSpec(
        "flashlight", "使用闪光灯",
        "节拍闪光灯派对会按歌曲鼓点闪手机闪光灯。已限频（每秒最多 3 次）" +
            "并 5 分钟自动停止。光敏性癫痫患者或对闪光敏感请不要开启。",
    )
    val SENSORS = SystemGateSpec(
        "sensors", "使用运动传感器",
        "摇一摇切歌和跑步配速需要加速度/步数传感器来感知动作与步频。" +
            "只在功能开启时读取，不记录运动轨迹。",
    )
    val WALLPAPER = SystemGateSpec(
        "wallpaper", "设置系统壁纸",
        "歌词壁纸会把生成的图片设为桌面或锁屏壁纸，替换你现在的壁纸。" +
            "只在你点「设为壁纸」时执行，随时可在系统设置里换回。",
    )
    val HEART_RATE = SystemGateSpec(
        "heartRate", "读取心率传感器",
        "跑步配速可用设备心率传感器（若有）读当前心率，按心率区间建议" +
            "选歌 BPM。只在跑步页打开时读取，不记录、不上传；" +
            "没有传感器或不给权限也可以手动输入心率。",
    )
    val ACTIVITY = SystemGateSpec(
        "activityRecognition", "识别运动状态",
        "跑步配速需要系统运动识别权限来读步数、估算步频，从而按配速选歌。" +
            "不给也可以手动设 BPM。",
    )
}

class SystemGateRequest(
    val spec: SystemGateSpec,
    val result: CompletableDeferred<Boolean>,
)

/**
 * 首次使用确认：已确认/权限已授予直接放行；拒绝过直接返回 false
 * （不反复弹）；从未确认过弹说明框等用户决定并落盘。
 */
suspend fun AppViewModel.confirmSystemFirstUse(
    spec: SystemGateSpec,
    alreadyGranted: Boolean = false,
): Boolean {
    if (alreadyGranted) {
        if (store.systemGateState(spec.key) != "confirmed") {
            store.setSystemGateState(spec.key, "confirmed")
        }
        return true
    }
    when (store.systemGateState(spec.key)) {
        "confirmed" -> return true
        "declined" -> return false
    }
    val deferred = CompletableDeferred<Boolean>()
    systemGateRequest.value = SystemGateRequest(spec, deferred)
    val ok = try {
        deferred.await()
    } finally {
        if (systemGateRequest.value?.result === deferred) {
            systemGateRequest.value = null
        }
    }
    store.setSystemGateState(spec.key, if (ok) "confirmed" else "declined")
    return ok
}

/** 非挂起入口的便捷封装：确认后执行 action，拒绝 toast 指路重置。 */
fun AppViewModel.launchAfterSystemConfirm(
    scope: CoroutineScope,
    spec: SystemGateSpec,
    alreadyGranted: Boolean = false,
    action: () -> Unit,
) {
    scope.launch {
        if (confirmSystemFirstUse(spec, alreadyGranted)) action()
        else toast(systemGateDeclinedText(spec))
    }
}

/** 拒绝过时的统一提示文案（不骚扰，只指路设置重置）。 */
fun systemGateDeclinedText(spec: SystemGateSpec): String =
    "你之前拒绝了「${spec.title}」，已不再弹出。想恢复去设置「系统功能确认」重置。"

@Composable
fun SystemGateHost(vm: AppViewModel) {
    val c = LocalFlyme.current
    val request by vm.systemGateRequest.collectAsState()
    val req = request ?: return
    AlertDialog(
        onDismissRequest = { req.result.complete(false) },
        title = {
            Text(
                "首次使用确认 · ${req.spec.title}",
                style = FlymeType.title, fontWeight = FontWeight.SemiBold,
                color = c.ink,
            )
        },
        text = {
            Text(
                req.spec.purpose + "\n\n确认后才会向系统申请；拒绝后不再反复弹出，" +
                    "可在设置里重置。",
                style = FlymeType.caption, color = c.ink2,
            )
        },
        confirmButton = {
            TextButton(onClick = { req.result.complete(true) }) {
                Text("确认，继续", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = { req.result.complete(false) }) {
                Text("暂不")
            }
        },
    )
}
