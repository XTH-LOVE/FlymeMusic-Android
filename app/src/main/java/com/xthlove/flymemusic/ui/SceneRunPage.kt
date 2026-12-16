package com.xthlove.flymemusic.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DirectionsRun
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.launch

/**
 * 13. 跑步配速：手动设配速/BPM 选歌开播 + 步频传感器实测。
 *
 * 选歌口径（如实）：Track 模型和现有接口都没有 BPM 元数据，
 * 无法按真实 BPM 筛歌。本页做法是 ①从收藏/最近里取歌（时长适中优先）
 * ②按目标 BPM 区间用节奏关键词搜真实歌曲兜底，列表里逐首标注来源，
 * 不声称这些歌的 BPM 已验证。
 *
 * 步频：TYPE_STEP_DETECTOR 逐歩事件算最近 20 秒步频。
 * Android 10+ 需要 ACTIVITY_RECOGNITION 权限（Manifest 需协调者补声明，
 * 见报告）；无传感器/无权限时明说，手动 BPM 照常可用。
 */

/** 目标 BPM → 节奏搜索关键词（纯函数，可单测）。 */
internal fun sceneRunKeywords(bpm: Int): List<String> = when {
    bpm < 140 -> listOf("慢跑 轻快", "晨跑 音乐")
    bpm < 155 -> listOf("跑步 节奏", "运动 轻快")
    bpm < 170 -> listOf("跑步 燃", "运动 节奏")
    bpm < 185 -> listOf("跑步 高燃", "健身 节奏")
    else -> listOf("冲刺 燃", "高强度 运动")
}

/** 配速预设（分钟/公里 → 建议步频 BPM；步频因人而异，仅作起点）。 */
internal val SCENE_RUN_PACES: List<Pair<String, Int>> = listOf(
    "7'30\" 慢跑" to 155,
    "6'30\" 有氧" to 165,
    "5'30\" 节奏跑" to 175,
    "4'30\" 快速跑" to 185,
    "冲刺" to 195,
)

@Composable
fun SceneRunPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val favorites by vm.store.favorites.collectAsState()
    val recents by vm.store.recents.collectAsState()

    var targetBpm by remember {
        mutableIntStateOf(vm.store.getInt("sceneRunBpm", 170))
    }
    var autoFollow by remember { mutableStateOf(false) }
    var cadence by remember { mutableIntStateOf(0) } // 实测步频，0=未测到
    var stepCount by remember { mutableIntStateOf(0) }
    var sensorState by remember { mutableStateOf("checking") } // ok/none/denied
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var origins by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var lastAutoAt by remember { mutableStateOf(0L) }
    val stepTimes = remember { mutableStateListOf<Long>() }

    val sensorManager = remember {
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    }
    val stepSensor = remember {
        sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    }
    var permissionGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 29 ||
                ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACTIVITY_RECOGNITION,
                ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionGranted = granted
        if (!granted) sensorState = "denied"
    }

    DisposableEffect(stepSensor, permissionGranted) {
        if (stepSensor == null) {
            sensorState = "none"
            return@DisposableEffect onDispose { }
        }
        if (!permissionGranted) {
            sensorState = "denied"
            return@DisposableEffect onDispose { }
        }
        sensorState = "ok"
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val now = System.currentTimeMillis()
                stepTimes.add(now)
                stepCount += 1
                while (stepTimes.isNotEmpty() && now - stepTimes.first() > 20_000) {
                    stepTimes.removeAt(0)
                }
                cadence = if (stepTimes.size >= 4) {
                    val spanSec = (stepTimes.last() - stepTimes.first()) / 1000.0
                    if (spanSec > 0) ((stepTimes.size - 1) / spanSec * 60).toInt() else 0
                } else 0
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(
            listener, stepSensor, SensorManager.SENSOR_DELAY_FASTEST)
        onDispose { sensorManager.unregisterListener(listener) }
    }

    fun buildQueue(play: Boolean) {
        if (loading) return
        loading = true
        error = null
        scope.launch {
            try {
                val origin = mutableMapOf<String, String>()
                val localPool = (favorites.map { it to "收藏" } +
                    recents.map { it to "最近播放" })
                    .filter { (t, _) ->
                        t.durationMs == 0L || t.durationMs in 90_000..420_000
                    }
                localPool.forEach { (t, o) -> origin.putIfAbsent(t.key, o) }
                val searched = mutableListOf<Track>()
                for (kw in sceneRunKeywords(targetBpm)) {
                    try {
                        val found = vm.netease.searchSongs(kw, 1, 30)
                            .filter { vm.store.isSourceEnabled(it.source) }
                        found.forEach { origin.putIfAbsent(it.key, "节奏搜索「$kw」") }
                        searched += found
                    } catch (e: Exception) { /* 单个关键词失败不挡整体 */ }
                }
                val merged = (searched + localPool.map { it.first })
                    .distinctBy { it.key }
                    .shuffled()
                    .take(30)
                if (merged.isEmpty()) {
                    error = "没找到可播的歌：收藏/最近是空的，节奏搜索也失败了，检查网络后再试"
                } else {
                    tracks = merged
                    origins = origin
                    if (play) {
                        vm.player.playQueue(merged, 0)
                        vm.toast("已按 $targetBpm BPM 目标开播 ${merged.size} 首")
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: "选歌失败，稍后再试"
            }
            loading = false
        }
    }

    // 跟随步频：实测与目标差 ≥8 且冷却 60 秒，才重排队列，避免频繁切歌
    LaunchedEffect(cadence, autoFollow) {
        if (!autoFollow || cadence !in 120..210) return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (kotlin.math.abs(cadence - targetBpm) >= 8 && now - lastAutoAt > 60_000) {
            lastAutoAt = now
            targetBpm = cadence
            vm.store.putInt("sceneRunBpm", cadence)
            vm.toast("步频 $cadence，已按新步频重排歌曲")
            buildQueue(play = true)
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "跑步配速")
            Text(
                "设定目标步频，按节奏选一队歌陪你跑；手机传感器会实测你的真实步频。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
        }

        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (cadence > 0) "$cadence" else "--",
                        fontSize = 52.sp, lineHeight = 58.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (cadence > 0) c.emerald else c.ink3,
                    )
                    Text("实测步频（步/分钟）· 已计 $stepCount 步",
                        fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                    Spacer(Modifier.height(8.dp))
                    when (sensorState) {
                        "none" -> SceneNote("这台设备没有步数检测传感器，无法实测步频；" +
                            "下面的手动 BPM 选歌照常可用。")
                        "denied" -> {
                            SceneNote("步频传感器需要「身体活动」权限，未授权时测不到步频；" +
                                "手动 BPM 选歌不受影响。")
                            Spacer(Modifier.height(10.dp))
                            InkPillButton("授权身体活动权限") {
                                if (Build.VERSION.SDK_INT >= 29) {
                                    scope.launch {
                                        if (vm.confirmSystemFirstUse(
                                                SystemGates.ACTIVITY)
                                        ) {
                                            permissionLauncher.launch(
                                                Manifest.permission
                                                    .ACTIVITY_RECOGNITION)
                                        } else vm.toast(
                                            systemGateDeclinedText(
                                                SystemGates.ACTIVITY))
                                    }
                                }
                            }
                        }
                        else -> SceneNote(
                            if (cadence > 0)
                                "与目标差 ${cadence - targetBpm} 步/分钟" +
                                    if (kotlin.math.abs(cadence - targetBpm) <= 5)
                                        "，节奏对上了" else "，可调整目标或步频"
                            else "把手机带在身上跑起来，几步之后这里会显示步频",
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SceneCardTitle("目标步频")
                        Text("$targetBpm BPM", fontSize = 18.sp, lineHeight = 23.sp,
                            fontWeight = FontWeight.Bold, color = c.ink)
                    }
                    Slider(
                        value = targetBpm.toFloat(),
                        onValueChange = { targetBpm = it.toInt() },
                        onValueChangeFinished = {
                            vm.store.putInt("sceneRunBpm", targetBpm)
                        },
                        valueRange = 120f..210f,
                        steps = 89,
                        colors = SliderDefaults.colors(
                            thumbColor = c.ink, activeTrackColor = c.ink,
                            inactiveTrackColor = c.inset),
                    )
                    SceneChips(
                        SCENE_RUN_PACES.map { it.first },
                        SCENE_RUN_PACES.indexOfFirst { it.second == targetBpm }
                            .coerceAtLeast(0),
                    ) {
                        targetBpm = SCENE_RUN_PACES[it].second
                        vm.store.putInt("sceneRunBpm", targetBpm)
                    }
                    Spacer(Modifier.height(8.dp))
                    SceneNote("配速与步频的对应因身高和步幅而异，上表只是常见起点；" +
                        "以实测步频为准。")
                    Spacer(Modifier.height(14.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("跟随实测步频自动换歌", fontSize = 15.sp,
                                lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                                color = c.ink)
                            Text("步频变化明显时按新步频重排（至少间隔 1 分钟）",
                                fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2)
                        }
                        Switch(
                            checked = autoFollow,
                            onCheckedChange = { autoFollow = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor =
                                    if (c.dark) Color(0xFF111114) else Color.White,
                                checkedTrackColor = c.ink,
                                uncheckedThumbColor = c.ink3,
                                uncheckedTrackColor = c.inset,
                            ),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        InkPillButton(if (loading) "选歌中…" else "按此 BPM 开跑") {
                            buildQueue(play = true)
                        }
                        SceneActionChip(Icons.Outlined.Refresh, "换一批") {
                            buildQueue(play = false)
                        }
                    }
                    error?.let {
                        Spacer(Modifier.height(10.dp))
                        Text(it, fontSize = 13.sp, lineHeight = 17.sp, color = c.warn)
                    }
                }
            }
        }

        if (tracks.isNotEmpty()) {
            item {
                SectionTitle("本队歌曲 ${tracks.size} 首")
                SceneNote("现有接口没有歌曲 BPM 数据，无法按真实 BPM 筛选；" +
                    "下表是收藏/最近 + 节奏关键词搜索的真实歌曲，逐首标注来源，" +
                    "不保证每首 BPM 都贴合目标。")
                Spacer(Modifier.height(10.dp))
            }
            // 列表不长（≤30），整卡渲染；点击从该首开始播本队
            item {
                FlymeCard(Modifier.fillMaxWidth()) {
                    tracks.forEachIndexed { i, t ->
                        Row(
                            Modifier.fillMaxWidth()
                                .flymeClickable("播放《${t.name}》") {
                                    vm.player.playQueue(tracks, i)
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CoverImage(vm.coverOf(t), t.name, 44, 10)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t.name, fontSize = 15.sp, lineHeight = 19.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                    maxLines = 1)
                                Text("${t.artistText} · ${origins[t.key] ?: ""}",
                                    fontSize = 12.sp, lineHeight = 16.sp, color = c.ink2,
                                    maxLines = 1)
                            }
                            Text(
                                if (t.durationMs > 0)
                                    com.xthlove.flymemusic.data.formatDuration(t.durationMs)
                                else "--:--",
                                fontSize = 12.sp, color = c.ink3,
                            )
                        }
                    }
                }
            }
        }
    }
}
