package com.xthlove.flymemusic.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import com.xthlove.flymemusic.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/**
 * 32 听歌足迹：粗略定位 → 城市名（只到城市级）。
 *
 * 隐私口径（页面同步明说）：
 * - 只申请 ACCESS_COARSE_LOCATION（粗略定位），不要精确位置；
 * - 经纬度只在内存里用来反查城市名，查完即弃，**不落盘、不上传**；
 * - 落盘的只有城市名/地区名、次数、最近听的歌，存在本机
 *   flyme-batch3b.json，可随时逐条删/一键清空；
 * - 没权限或不想给权限，手动输入城市一样能记。
 *
 * 不引地图 SDK：足迹页用城市卡片墙 + 时间线呈现（页面明说）。
 */
object CityLocator {
    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

    /**
     * 当前城市（city to region），拿不到返回 null 并由调用方如实提示。
     * 先用各 provider 的最近位置（30 分钟内），太旧/没有再请求一次
     * 新定位（8 秒超时）。反查走系统 Geocoder（无第三方服务）。
     */
    suspend fun currentCity(context: Context): Pair<String, String>? {
        if (!hasPermission(context)) return null
        val location = lastKnown(context) ?: requestOnce(context) ?: return null
        return geocodeCity(context, location)
    }

    @SuppressLint("MissingPermission")
    private fun lastKnown(context: Context): Location? {
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        return listOf(
            LocationManager.NETWORK_PROVIDER,
            LocationManager.GPS_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
        ).mapNotNull { provider ->
            try {
                if (lm.isProviderEnabled(provider)) lm.getLastKnownLocation(provider) else null
            } catch (_: Exception) { null }
        }.filter { now - it.time < 30 * 60_000L }
            .maxByOrNull { it.time }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestOnce(context: Context): Location? {
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val provider = listOf(
            LocationManager.NETWORK_PROVIDER,
            LocationManager.GPS_PROVIDER,
        ).firstOrNull { p ->
            try { lm.isProviderEnabled(p) } catch (_: Exception) { false }
        } ?: return null
        return withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine { cont ->
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        try { lm.removeUpdates(this) } catch (_: Exception) { }
                        if (cont.isActive) cont.resume(location)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(p: String?, s: Int, e: android.os.Bundle?) { }
                    override fun onProviderEnabled(p: String) { }
                    override fun onProviderDisabled(p: String) {
                        try { lm.removeUpdates(this) } catch (_: Exception) { }
                        if (cont.isActive) cont.resume(null)
                    }
                }
                try {
                    lm.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                    return@suspendCancellableCoroutine
                }
                cont.invokeOnCancellation {
                    try { lm.removeUpdates(listener) } catch (_: Exception) { }
                }
            }
        }
    }

    private suspend fun geocodeCity(
        context: Context,
        location: Location,
    ): Pair<String, String>? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.CHINA)
        val address = if (Build.VERSION.SDK_INT >= 33) {
            suspendCancellableCoroutine { cont ->
                try {
                    geocoder.getFromLocation(
                        location.latitude, location.longitude, 1,
                        object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<android.location.Address>) {
                                if (cont.isActive) cont.resume(addresses.firstOrNull())
                            }
                            override fun onError(errorMessage: String?) {
                                if (cont.isActive) cont.resume(null)
                            }
                        },
                    )
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        } else {
            @Suppress("DEPRECATION")
            withContext(Dispatchers.IO) {
                try {
                    geocoder.getFromLocation(location.latitude, location.longitude, 1)
                        ?.firstOrNull()
                } catch (_: Exception) { null }
            }
        } ?: return null
        val city = address.locality?.takeIf { it.isNotBlank() }
            ?: address.subAdminArea?.takeIf { it.isNotBlank() }
            ?: address.adminArea?.takeIf { it.isNotBlank() }
            ?: return null
        val region = address.adminArea?.takeIf { it.isNotBlank() && it != city } ?: ""
        return city to region
    }
}

/**
 * 足迹自动记录引擎（单例）：开关打开且有粗略定位权限时，
 * 切歌时（15 分钟节流）把当前城市记一笔。默认关，必须用户
 * 在足迹页明确打开；关掉或撤权限立即停。
 */
object FootprintEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watchJob: Job? = null
    private var attachedPlayer: PlayerController? = null
    private var lastRecordAt = 0L

    fun attach(context: Context, player: PlayerController, store: Batch3BStore) {
        if (attachedPlayer === player && watchJob?.isActive == true) return
        attachedPlayer = player
        val appContext = context.applicationContext
        watchJob?.cancel()
        watchJob = scope.launch {
            player.state
                .map { it.current?.key ?: "" }
                .distinctUntilChanged()
                .collect { key ->
                    if (key.isBlank() || !store.footprintAutoRecord) return@collect
                    val now = System.currentTimeMillis()
                    if (now - lastRecordAt < 15 * 60_000L) return@collect
                    if (!CityLocator.hasPermission(appContext)) return@collect
                    val track = player.state.value.current ?: return@collect
                    val (city, region) = CityLocator.currentCity(appContext)
                        ?: return@collect
                    lastRecordAt = now
                    store.recordFootprint(city, region, source = "location", track = track)
                }
        }
    }

    /** 手动「记录当前城市」：成功返回城市名，失败返回 null（页面提示原因）。 */
    suspend fun recordCurrentCity(
        context: Context,
        store: Batch3BStore,
        track: Track?,
    ): String? {
        val (city, region) = CityLocator.currentCity(context) ?: return null
        store.recordFootprint(city, region, source = "location", track = track)
        lastRecordAt = System.currentTimeMillis()
        return city
    }
}
