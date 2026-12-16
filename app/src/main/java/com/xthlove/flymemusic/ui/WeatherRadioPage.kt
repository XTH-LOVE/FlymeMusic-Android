package com.xthlove.flymemusic.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.data.GeoPlace
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.WeatherApi
import com.xthlove.flymemusic.data.WeatherNow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/**
 * 19 天气电台：真实天气（Open-Meteo 免 Key，2026-12-16 curl 实测）
 * -> 氛围关键词 -> 现有音源真实搜索 -> 队列开播。
 * 定位走系统 LocationManager（无 Play 服务依赖），权限拒绝或
 * 定位失败时手动搜城市（Open-Meteo 地理编码，同样免 Key）。
 * 上次城市记在 Store，下次进来自动刷新天气。
 */
@Composable
fun WeatherRadioPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var weather by remember { mutableStateOf<WeatherNow?>(null) }
    var loadingWeather by remember { mutableStateOf(false) }
    var cityQuery by remember { mutableStateOf("") }
    var places by remember { mutableStateOf<List<GeoPlace>>(emptyList()) }
    var searchingCity by remember { mutableStateOf(false) }
    var queue by remember { mutableStateOf<List<Track>>(emptyList()) }
    var generating by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun loadWeather(label: String, lat: Double, lon: Double) {
        loadingWeather = true; message = null
        scope.launch {
            try {
                weather = WeatherApi.current(label, lat, lon)
                queue = emptyList()
                vm.store.putString("weatherCityLabel", label)
                vm.store.putString("weatherLat", lat.toString())
                vm.store.putString("weatherLon", lon.toString())
                // 日出日落供日升日落配色优先使用（与天气同源）
                val w = weather
                if (w != null && w.sunrise.isNotBlank() && w.sunset.isNotBlank()) {
                    vm.store.putString("weatherSunrise", w.sunrise)
                    vm.store.putString("weatherSunset", w.sunset)
                    vm.store.putString("weatherSunDate", vm.store.todayKey())
                }
            } catch (e: Exception) {
                message = "天气获取失败：${e.message ?: "网络异常"}"
            } finally {
                loadingWeather = false
            }
        }
    }

    fun locate() {
        loadingWeather = true; message = null
        scope.launch {
            val location = currentLocation(context)
            if (location == null) {
                loadingWeather = false
                message = "定位失败（可能没开定位或信号弱），手动搜城市吧"
                return@launch
            }
            val label = reverseGeocodeLabel(context, location)
                ?: "当前位置（${"%.2f".format(location.latitude)}, " +
                "${"%.2f".format(location.longitude)}）"
            loadWeather(label, location.latitude, location.longitude)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants.values.any { it }) locate()
        else message = "没给定位权限，没关系——在下面手动搜城市一样用"
    }

    // 进页面先用上次城市刷新
    LaunchedEffect(Unit) {
        val label = vm.store.getString("weatherCityLabel", "")
        val lat = vm.store.getString("weatherLat", "").toDoubleOrNull()
        val lon = vm.store.getString("weatherLon", "").toDoubleOrNull()
        if (label.isNotBlank() && lat != null && lon != null) {
            loadWeather(label, lat, lon)
        }
    }

    fun generateAndPlay(autoPlay: Boolean) {
        val w = weather ?: return
        if (generating) return
        generating = true; message = null
        scope.launch {
            try {
                val keywords = WeatherApi.moodKeywords(w).map { it.second }
                queue = searchKeywordQueue(vm, keywords, perGroup = 8, total = 24)
                if (queue.isEmpty()) {
                    message = "没搜到合适的歌，稍后再试"
                } else if (autoPlay) {
                    vm.player.playQueue(queue, 0)
                    vm.toast("天气电台开播：${w.placeLabel} ${w.condition}")
                }
            } catch (e: Exception) {
                message = e.message ?: "生成队列失败"
            } finally {
                generating = false
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 190.dp),
    ) {
        item {
            SubPageHeader(vm, "天气电台")
            Text(
                "按你这里的真实天气配歌，生成队列直接开播。",
                fontSize = 14.sp, lineHeight = 19.sp, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))

            val w = weather
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    if (w == null) {
                        Text(
                            if (loadingWeather) "正在获取天气…" else "先告诉我你在哪",
                            fontSize = 18.sp, lineHeight = 23.sp,
                            fontWeight = FontWeight.SemiBold, color = c.ink,
                        )
                        Spacer(Modifier.height(6.dp))
                        CreativeNote("定位只用来查天气，不上传、不保存轨迹；也可以手动选城市。")
                    } else {
                        Text(
                            w.placeLabel, fontSize = 15.sp, lineHeight = 20.sp, color = c.ink2,
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                "${"%.0f".format(w.tempC)}°",
                                fontSize = 56.sp, lineHeight = 60.sp,
                                fontWeight = FontWeight.Bold, color = c.ink,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.padding(bottom = 8.dp)) {
                                Text(
                                    w.condition + if (w.isDay) " · 白天" else " · 夜晚",
                                    fontSize = 17.sp, lineHeight = 22.sp,
                                    fontWeight = FontWeight.SemiBold, color = c.ink,
                                )
                                Text(
                                    "体感 ${"%.0f".format(w.feelsLikeC)}° · 湿度 ${w.humidity}%"
                                        + " · 风 ${"%.0f".format(w.windKmh)} km/h"
                                        + if (w.precipitationMm > 0) {
                                            " · 降水 ${w.precipitationMm} mm"
                                        } else "",
                                    fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                                )
                            }
                        }
                        if (w.observedAt.isNotBlank()) {
                            Text(
                                "观测时间 ${w.observedAt.replace('T', ' ')} · Open-Meteo",
                                fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        val moods = WeatherApi.moodKeywords(w)
                        Text(
                            "配歌方向：" + moods.joinToString(" · ") { it.first },
                            fontSize = 13.sp, lineHeight = 17.sp, color = c.ink2,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                InkPillButton(if (loadingWeather) "定位中…" else "用我的位置") {
                    val granted = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.ACCESS_COARSE_LOCATION,
                    ) == PackageManager.PERMISSION_GRANTED ||
                        ContextCompat.checkSelfPermission(
                            context, Manifest.permission.ACCESS_FINE_LOCATION,
                        ) == PackageManager.PERMISSION_GRANTED
                    scope.launch {
                        // 系统功能首次确认：确认后才申请定位权限
                        if (vm.confirmSystemFirstUse(SystemGates.LOCATION, granted)) {
                            if (granted) locate() else permissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                ),
                            )
                        } else {
                            message = systemGateDeclinedText(SystemGates.LOCATION)
                        }
                    }
                }
                if (weather != null) {
                    Spacer(Modifier.width(12.dp))
                    InkPillButton(if (generating) "配歌中…" else "按天气开播") {
                        generateAndPlay(autoPlay = true)
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            CreativeSectionTitle("手动选城市")
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CreativeTextField(
                    value = cityQuery, placeholder = "输入城市名，如：贵德 / 西宁",
                    modifier = Modifier.weight(1f),
                ) { cityQuery = it }
                Spacer(Modifier.width(10.dp))
                InkPillButton(if (searchingCity) "搜索中" else "搜索") {
                    if (cityQuery.isBlank() || searchingCity) return@InkPillButton
                    searchingCity = true; message = null
                    scope.launch {
                        try {
                            places = WeatherApi.searchPlaces(cityQuery)
                            if (places.isEmpty()) message = "没找到这个城市，换个名字试试"
                        } catch (e: Exception) {
                            message = "城市搜索失败：${e.message ?: "网络异常"}"
                        } finally {
                            searchingCity = false
                        }
                    }
                }
            }
            if (places.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                FlymeCard(Modifier.fillMaxWidth()) {
                    places.forEachIndexed { i, place ->
                        if (i > 0) {
                            Box(
                                Modifier.fillMaxWidth().padding(start = 16.dp)
                                    .height(0.5.dp).background(c.hairline),
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth()
                                .flymeClickable("选择城市 ${place.label}") {
                                    places = emptyList()
                                    loadWeather(place.label, place.latitude, place.longitude)
                                }
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                place.label, fontSize = 15.sp, lineHeight = 20.sp, color = c.ink,
                                modifier = Modifier.weight(1f),
                            )
                            Text("›", fontSize = 22.sp, lineHeight = 28.sp, color = c.ink3)
                        }
                    }
                }
            }

            if (message != null) {
                Spacer(Modifier.height(12.dp))
                Text(message!!, fontSize = 13.sp, lineHeight = 17.sp, color = c.warn)
            }

            if (queue.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        CreativeSectionTitle("天气队列", "${queue.size} 首")
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(999.dp)).background(c.inset)
                            .flymeClickable("换一批") { generateAndPlay(autoPlay = false) }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text("换一批", fontSize = 13.sp, lineHeight = 17.sp, color = c.ink)
                    }
                }
                Spacer(Modifier.height(8.dp))
                TrackListCard(vm, queue)
            }

            Spacer(Modifier.height(14.dp))
            CreativeNote(
                "天气数据来自 Open-Meteo（免 Key 公开接口）；配歌是把天气"
                    + "映射成氛围关键词后在本 App 音源里真实搜索，不是平台"
                    + "的天气歌单。定位坐标只发给 Open-Meteo 查天气。",
            )
        }
    }
}

/** 系统定位：优先 getCurrentLocation（API 30+），兜底 lastKnown。 */
@SuppressLint("MissingPermission")
internal suspend fun currentLocation(context: Context): Location? {
    val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        ?: return null
    val providers = listOf(
        LocationManager.GPS_PROVIDER,
        LocationManager.NETWORK_PROVIDER,
        LocationManager.PASSIVE_PROVIDER,
    ).filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
    if (providers.isEmpty()) return null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        for (provider in providers) {
            val loc = withTimeoutOrNull(8_000) {
                suspendCancellableCoroutine<Location?> { cont ->
                    val signal = CancellationSignal()
                    cont.invokeOnCancellation { signal.cancel() }
                    try {
                        manager.getCurrentLocation(provider, signal, context.mainExecutor) {
                            if (cont.isActive) cont.resume(it)
                        }
                    } catch (_: Exception) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
            if (loc != null) return loc
        }
    }
    return providers.mapNotNull {
        runCatching { manager.getLastKnownLocation(it) }.getOrNull()
    }.maxByOrNull { it.time }
}

/** 坐标 -> 城市名（系统 Geocoder，失败返回 null 显示坐标）。 */
internal suspend fun reverseGeocodeLabel(context: Context, location: Location): String? =
    withContext(Dispatchers.IO) {
        try {
            @Suppress("DEPRECATION")
            val addresses = Geocoder(context, Locale.CHINA)
                .getFromLocation(location.latitude, location.longitude, 1)
            val a = addresses?.firstOrNull() ?: return@withContext null
            listOfNotNull(a.locality ?: a.subAdminArea, a.adminArea)
                .filter { it.isNotBlank() }.distinct()
                .joinToString(" · ").ifBlank { null }
        } catch (_: Exception) {
            null
        }
    }
