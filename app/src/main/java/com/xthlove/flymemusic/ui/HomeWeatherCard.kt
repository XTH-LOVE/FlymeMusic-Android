package com.xthlove.flymemusic.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.Thunderstorm
import androidx.compose.material.icons.outlined.Umbrella
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.data.WeatherApi
import com.xthlove.flymemusic.data.WeatherNow
import kotlinx.coroutines.launch

/**
 * 首页天气电台卡（首页最上面，头部下方首位）：真实天气（Open-Meteo）+
 * 城市温度 + 一句场景话，点按按天气/时段生成队列开播。
 * 有保存城市时进首页自动刷新（30 分钟内用缓存不重复请求）；
 * 没城市时点卡先走系统功能首次确认再申请定位，拒绝可手动选城市
 * （跳天气电台页）。一条玻璃卡，文字放大留足行高不堆叠。
 */
@Composable
fun HomeWeatherCard(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var weather by remember { mutableStateOf<WeatherNow?>(null) }
    var loading by remember { mutableStateOf(false) }
    var generating by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }
    // 首点先说明用途，不直接弹系统定位权限；说明里再选定位/手动选城市
    var showExplain by remember { mutableStateOf(false) }

    fun persist(w: WeatherNow) {
        vm.store.putString("weatherCityLabel", w.placeLabel)
        vm.store.putString("weatherLat", w.latitude.toString())
        vm.store.putString("weatherLon", w.longitude.toString())
        if (w.sunrise.isNotBlank() && w.sunset.isNotBlank()) {
            vm.store.putString("weatherSunrise", w.sunrise)
            vm.store.putString("weatherSunset", w.sunset)
            vm.store.putString("weatherSunDate", vm.store.todayKey())
        }
        vm.store.putString("weatherHomeCacheAt", System.currentTimeMillis().toString())
        vm.store.putString("weatherHomeTemp", w.tempC.toString())
        vm.store.putString("weatherHomeCode", w.weatherCode.toString())
        vm.store.putString("weatherHomeIsDay", if (w.isDay) "1" else "0")
    }

    fun load(label: String, lat: Double, lon: Double) {
        if (loading) return
        loading = true; hint = null
        scope.launch {
            try {
                val w = WeatherApi.current(label, lat, lon)
                weather = w
                persist(w)
            } catch (e: Exception) {
                hint = "天气没加载出来，点一下重试"
            } finally {
                loading = false
            }
        }
    }

    fun locate() {
        if (loading) return
        loading = true; hint = null
        scope.launch {
            val location = currentLocation(context)
            if (location == null) {
                loading = false
                hint = "定位失败，点这里手动选城市"
                return@launch
            }
            val label = reverseGeocodeLabel(context, location)
                ?: "当前位置"
            loading = false
            load(label, location.latitude, location.longitude)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants.values.any { it }) locate()
        else hint = "没给定位，点这里手动选城市"
    }

    fun requestLocate() {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        scope.launch {
            if (vm.confirmSystemFirstUse(SystemGates.LOCATION, granted)) {
                if (granted) locate() else permissionLauncher.launch(
                    arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION),
                )
            } else {
                hint = "已拒绝定位，点这里手动选城市"
            }
        }
    }

    fun playWeatherQueue(w: WeatherNow) {
        if (generating) return
        generating = true; hint = null
        scope.launch {
            try {
                val keywords = WeatherApi.moodKeywords(w).map { it.second }
                val queue = searchKeywordQueue(vm, keywords, perGroup = 8, total = 24)
                if (queue.isEmpty()) {
                    hint = "没搜到合适的歌，稍后再点"
                } else {
                    vm.player.playQueue(queue, 0)
                    vm.toast("天气电台开播：${w.placeLabel} ${w.condition}")
                }
            } catch (e: Exception) {
                hint = humanizeUserMessage(e.message, "生成队列失败，稍后再试")
            } finally {
                generating = false
            }
        }
    }

    // 进首页：有保存城市自动刷新；30 分钟内先用缓存温度占位再后台刷新
    LaunchedEffect(Unit) {
        val label = vm.store.getString("weatherCityLabel", "")
        val lat = vm.store.getString("weatherLat", "").toDoubleOrNull()
        val lon = vm.store.getString("weatherLon", "").toDoubleOrNull()
        if (label.isNotBlank() && lat != null && lon != null) {
            val cachedAt = vm.store.getString("weatherHomeCacheAt", "")
                .toLongOrNull() ?: 0L
            val cachedTemp = vm.store.getString("weatherHomeTemp", "")
                .toDoubleOrNull()
            if (cachedTemp != null &&
                System.currentTimeMillis() - cachedAt < 30 * 60_000L
            ) {
                weather = WeatherNow(
                    placeLabel = label, latitude = lat, longitude = lon,
                    tempC = cachedTemp, feelsLikeC = cachedTemp, humidity = 0,
                    isDay = vm.store.getString("weatherHomeIsDay", "1") == "1",
                    precipitationMm = 0.0,
                    weatherCode = vm.store.getString("weatherHomeCode", "0")
                        .toIntOrNull() ?: 0,
                    windKmh = 0.0, observedAt = "",
                )
            }
            load(label, lat, lon)
        }
    }

    val w = weather
    // 精致横条（首页减负）：温度+一句话+小图标，高度约 56dp 把首屏还给歌曲；
    // 点横条按天气开播，右侧小钮进天气电台详情页。
    FlymeCard(Modifier.fillMaxWidth(), radius = 22) {
        Row(
            Modifier.fillMaxWidth()
                .flymeClickable(
                    when {
                        generating -> "正在按天气配歌"
                        w != null -> "按${w.condition}天气开播"
                        hint != null && hint!!.contains("手动") -> "手动选城市"
                        else -> "获取天气并开播"
                    },
                    mergeDescendants = false,
                ) {
                    when {
                        generating || loading -> Unit
                        w != null -> playWeatherQueue(w)
                        hint != null && hint!!.contains("手动") ->
                            vm.navigate(CreativeWeatherRadio)
                        // 首点只展开说明，不直接弹权限窗
                        else -> showExplain = !showExplain
                    }
                }
                .padding(
                    horizontal = FlymeTokens.stripPaddingH,
                    vertical = FlymeTokens.stripPaddingV,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(FlymeTokens.radiusInner - 6.dp))
                    .background(c.inset),
                contentAlignment = Alignment.Center,
            ) {
                if (loading || generating) {
                    FlymeLoadingIndicator(
                        Modifier.size(16.dp), color = c.ink2, strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        weatherIcon(w), null, tint = c.ink,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        w != null -> "${w.placeLabel} ${"%.0f".format(w.tempC)}° · ${w.condition}"
                        loading -> "正在看你那边的天气…"
                        else -> "天气电台"
                    },
                    style = FlymeType.body, fontWeight = FontWeight.SemiBold,
                    color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    hint ?: when {
                        generating -> "正在按天气给你配歌…"
                        w != null -> weatherSceneLine(w)
                        else -> "点一下，按你那边的天气配歌开播"
                    },
                    style = FlymeType.caption,
                    color = if (hint != null) c.warn else c.ink2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            // 详情入口：进天气电台页选城市/看详情
            Box(
                Modifier.size(48.dp)
                    .flymeClickable("天气电台详情") {
                        vm.navigate(CreativeWeatherRadio)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.ChevronRight, null, tint = c.ink3, modifier = Modifier.size(20.dp))
            }
            // 播放三角小圆钮（整条可点，这里是视觉锚点）
            Box(
                Modifier.size(34.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(c.ink),
                contentAlignment = Alignment.Center,
            ) {
                FineIcon(
                    FineGlyph.Play,
                    if (c.dark) Color(0xFF111114) else Color.White,
                    Modifier.size(15.dp),
                )
            }
        }
        AnimatedVisibility(visible = showExplain && w == null) {
            Column(
                Modifier.fillMaxWidth().padding(
                    start = FlymeTokens.stripPaddingH,
                    end = FlymeTokens.stripPaddingH,
                    bottom = 12.dp,
                ),
            ) {
                Text(
                    "天气电台会用你的大致位置查当地天气，再按天气配歌。" +
                        "只取粗略位置、只查天气，不记录轨迹；" +
                        "不想给定位也可以手动选城市，效果一样。",
                    style = FlymeType.caption, color = c.ink2,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier.heightIn(min = 48.dp)
                            .flymeClickable("使用大致位置查天气") {
                                showExplain = false
                                requestLocate()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(c.inkBrush())
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                        ) {
                            Text(
                                "使用大致位置", style = FlymeType.label,
                                fontWeight = FontWeight.SemiBold, color = c.onInk,
                            )
                        }
                    }
                    Box(
                        Modifier.heightIn(min = 48.dp)
                            .flymeClickable("手动选城市") {
                                showExplain = false
                                vm.navigate(CreativeWeatherRadio)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.clip(RoundedCornerShape(FlymeTokens.radiusChip))
                                .background(c.insetBrush())
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                        ) {
                            Text(
                                "手动选城市", style = FlymeType.label,
                                fontWeight = FontWeight.SemiBold, color = c.ink,
                            )
                        }
                    }
                    if (hint?.contains("没给定位") == true) {
                        PermissionSettingsButton("去系统设置")
                    }
                }
            }
        }
    }
}

private fun weatherIcon(w: WeatherNow?): ImageVector = when {
    w == null -> Icons.Outlined.Cloud
    w.weatherCode in listOf(95, 96, 99) -> Icons.Outlined.Thunderstorm
    w.weatherCode in listOf(71, 73, 75, 77, 85, 86) -> Icons.Outlined.AcUnit
    w.weatherCode in listOf(51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82) ||
        w.precipitationMm > 0.1 -> Icons.Outlined.Umbrella
    w.weatherCode in listOf(45, 48) -> Icons.Outlined.Cloud
    !w.isDay -> Icons.Outlined.NightsStay
    w.weatherCode in listOf(0, 1) -> Icons.Outlined.WbSunny
    else -> Icons.Outlined.Cloud
}

/** 一句场景话：天气 + 时段，点开播的理由。 */
private fun weatherSceneLine(w: WeatherNow): String {
    val mood = WeatherApi.moodKeywords(w).firstOrNull()?.first ?: w.condition
    return when {
        !w.isDay -> "夜里${w.condition}，来点${mood}的慢歌"
        w.weatherCode in listOf(61, 63, 65, 80, 81, 82) ->
            "下雨天适合听点慢的，点我开播"
        w.weatherCode in listOf(71, 73, 75, 85, 86) ->
            "下雪了，来点冬日的歌"
        w.tempC >= 30 -> "天热，来点清凉的"
        w.tempC <= 5 -> "天冷，听点暖的"
        else -> "${w.condition}天，来点${mood}的歌"
    }
}
