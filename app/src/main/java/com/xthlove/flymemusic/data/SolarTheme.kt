package com.xthlove.flymemusic.data

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/**
 * 日升日落自动配色：按当地经纬度用 NOAA 太阳位置近似算法算
 * 当天日出/日落（本地分钟数），不依赖网络、不需要定位权限——
 * 坐标来自天气电台已保存的城市（用户主动选/定位过的），
 * 没有坐标时用 06:30 / 18:30 本地时近似并在设置里明说。
 * 天气接口返回的日出日落（WeatherApi daily）存在时优先用它。
 */
enum class SolarPhase(val label: String, val dark: Boolean) {
    DAWN("清晨", false),
    DAY("午间", false),
    DUSK("黄昏", false),
    NIGHT("夜晚", true),
}

data class SolarState(
    val phase: SolarPhase,
    val sunriseMin: Int,
    val sunsetMin: Int,
    /** true = 用真实坐标算的；false = 无坐标的本地时近似。 */
    val precise: Boolean,
) {
    val sunriseText: String get() = "%02d:%02d".format(sunriseMin / 60, sunriseMin % 60)
    val sunsetText: String get() = "%02d:%02d".format(sunsetMin / 60, sunsetMin % 60)
}

object SolarTheme {

    /** 清晨/黄昏色温窗口（分钟）：日出前 45 分起暖、日落后即夜。 */
    private const val DAWN_BEFORE = 45
    private const val DAWN_AFTER = 90
    private const val DUSK_BEFORE = 90

    fun stateNow(store: Store, now: Calendar = Calendar.getInstance()): SolarState {
        val lat = store.getString("weatherLat", "").toDoubleOrNull()
        val lon = store.getString("weatherLon", "").toDoubleOrNull()
        // 天气接口存下的今日日出日落优先（与天气卡同源、口径一致）
        val apiSunrise = parseHm(store.getString("weatherSunrise", ""))
        val apiSunset = parseHm(store.getString("weatherSunset", ""))
        val apiDate = store.getString("weatherSunDate", "")
        val today = store.todayKey()
        val (sunrise, sunset, precise) = when {
            apiSunrise != null && apiSunset != null && apiDate == today ->
                Triple(apiSunrise, apiSunset, true)
            lat != null && lon != null -> {
                val s = sunriseSunset(lat, lon, now)
                if (s != null) Triple(s.first, s.second, true)
                else Triple(6 * 60 + 30, 18 * 60 + 30, false)
            }
            else -> Triple(6 * 60 + 30, 18 * 60 + 30, false)
        }
        val minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val phase = when {
            minute < sunrise - DAWN_BEFORE -> SolarPhase.NIGHT
            minute < sunrise + DAWN_AFTER -> SolarPhase.DAWN
            minute < sunset - DUSK_BEFORE -> SolarPhase.DAY
            minute < sunset -> SolarPhase.DUSK
            else -> SolarPhase.NIGHT
        }
        return SolarState(phase, sunrise, sunset, precise)
    }

    private fun parseHm(text: String): Int? {
        // Open-Meteo daily 返回 ISO 本地时间，如 2026-12-16T08:12
        val hm = text.substringAfter('T', text)
        val parts = hm.split(":")
        if (parts.size < 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].take(2).toIntOrNull() ?: return null
        return h * 60 + m
    }

    /**
     * NOAA 近似日出日落，返回本地分钟数；极昼极夜返回 null。
     * 公式口径：天顶角 90.833°（含大气折射与太阳视半径）。
     */
    fun sunriseSunset(lat: Double, lon: Double, cal: Calendar): Pair<Int, Int>? {
        val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
        val tzHours = cal.timeZone.getOffset(cal.timeInMillis) / 3_600_000.0
        fun calc(isSunrise: Boolean): Int? {
            val lngHour = lon / 15.0
            val t = dayOfYear + ((if (isSunrise) 6.0 else 18.0) - lngHour) / 24.0
            val m = (0.9856 * t) - 3.289
            var l = m + (1.916 * sin(Math.toRadians(m))) +
                (0.020 * sin(Math.toRadians(2 * m))) + 282.634
            l = norm360(l)
            var ra = Math.toDegrees(kotlin.math.atan(0.91764 * tan(Math.toRadians(l))))
            ra = norm360(ra)
            ra += (floor(l / 90.0) * 90.0) - (floor(ra / 90.0) * 90.0)
            ra /= 15.0
            val sinDec = 0.39782 * sin(Math.toRadians(l))
            val cosDec = cos(kotlin.math.asin(sinDec))
            val cosH = (cos(Math.toRadians(90.833)) -
                (sinDec * sin(Math.toRadians(lat)))) /
                (cosDec * cos(Math.toRadians(lat)))
            if (cosH > 1.0 || cosH < -1.0) return null // 极夜/极昼
            var h = if (isSunrise) 360.0 - Math.toDegrees(acos(cosH))
            else Math.toDegrees(acos(cosH))
            h /= 15.0
            val localMean = h + ra - (0.06571 * t) - 6.622
            var ut = localMean - lngHour
            ut = ((ut % 24.0) + 24.0) % 24.0
            var local = ut + tzHours
            local = ((local % 24.0) + 24.0) % 24.0
            return (local * 60).toInt()
        }
        val sunrise = calc(true) ?: return null
        val sunset = calc(false) ?: return null
        return sunrise to sunset
    }

    private fun norm360(v: Double): Double = ((v % 360.0) + 360.0) % 360.0
}
