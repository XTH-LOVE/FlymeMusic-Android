package com.xthlove.flymemusic.data

import org.json.JSONObject

/**
 * 天气电台（创意组 A-19）数据源：Open-Meteo，免 Key、免注册。
 * 2026-12-16 已 curl 实测可用：
 * - 地理编码 https://geocoding-api.open-meteo.com/v1/search?name=西宁&count=3&language=zh
 * - 预报     https://api.open-meteo.com/v1/forecast?latitude=..&longitude=..&current=...
 * 配歌不走任何「天气歌单接口」（不存在），而是把真实天气
 * 映射成搜索关键词，再用本 App 现有音源搜索出真实歌曲组队列。
 */
data class GeoPlace(
    val name: String,
    val admin: String,
    val country: String,
    val latitude: Double,
    val longitude: Double,
) {
    val label: String get() = listOf(name, admin, country)
        .filter { it.isNotBlank() }.distinct().joinToString(" · ")
}

data class WeatherNow(
    val placeLabel: String,
    val latitude: Double,
    val longitude: Double,
    val tempC: Double,
    val feelsLikeC: Double,
    val humidity: Int,
    val isDay: Boolean,
    val precipitationMm: Double,
    val weatherCode: Int,
    val windKmh: Double,
    val observedAt: String,
    /** 当地今日日出/日落 ISO 本地时间（daily），接口没给时为空。 */
    val sunrise: String = "",
    val sunset: String = "",
) {
    val condition: String get() = WeatherApi.conditionLabel(weatherCode)
}

object WeatherApi {

    suspend fun searchPlaces(query: String): List<GeoPlace> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val url = "https://geocoding-api.open-meteo.com/v1/search" +
            "?name=${Http.enc(q)}&count=6&language=zh&format=json"
        val root = JSONObject(Http.getChecked(url, timeoutMs = 12_000))
        val arr = root.optJSONArray("results") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            GeoPlace(
                name = o.optString("name"),
                admin = o.optString("admin1"),
                country = o.optString("country"),
                latitude = o.optDouble("latitude"),
                longitude = o.optDouble("longitude"),
            )
        }.filter { it.name.isNotBlank() }
    }

    suspend fun current(placeLabel: String, lat: Double, lon: Double): WeatherNow {
        val url = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,relative_humidity_2m,apparent_temperature," +
            "is_day,precipitation,weather_code,wind_speed_10m" +
            "&daily=sunrise,sunset&forecast_days=1&timezone=auto"
        val root = JSONObject(Http.getChecked(url, timeoutMs = 12_000))
        val cur = root.optJSONObject("current")
            ?: throw IllegalStateException("天气接口没有返回当前天气")
        return WeatherNow(
            placeLabel = placeLabel,
            latitude = lat, longitude = lon,
            tempC = cur.optDouble("temperature_2m"),
            feelsLikeC = cur.optDouble("apparent_temperature"),
            humidity = cur.optInt("relative_humidity_2m"),
            isDay = cur.optInt("is_day", 1) == 1,
            precipitationMm = cur.optDouble("precipitation"),
            weatherCode = cur.optInt("weather_code"),
            windKmh = cur.optDouble("wind_speed_10m"),
            observedAt = cur.optString("time"),
            sunrise = root.optJSONObject("daily")
                ?.optJSONArray("sunrise")?.optString(0) ?: "",
            sunset = root.optJSONObject("daily")
                ?.optJSONArray("sunset")?.optString(0) ?: "",
        )
    }

    /** WMO weather_code -> 中文天气现象（Open-Meteo 文档口径）。 */
    fun conditionLabel(code: Int): String = when (code) {
        0 -> "晴"
        1 -> "大部晴朗"
        2 -> "多云"
        3 -> "阴"
        45, 48 -> "雾"
        51, 53, 55 -> "毛毛雨"
        56, 57 -> "冻毛毛雨"
        61 -> "小雨"
        63 -> "中雨"
        65 -> "大雨"
        66, 67 -> "冻雨"
        71 -> "小雪"
        73 -> "中雪"
        75 -> "大雪"
        77 -> "雪粒"
        80, 81, 82 -> "阵雨"
        85, 86 -> "阵雪"
        95 -> "雷阵雨"
        96, 99 -> "雷阵雨伴冰雹"
        else -> "天气码 $code"
    }

    /**
     * 天气 -> 配歌关键词（真实搜索词，不是编造的歌单）。
     * 规则可解释：降水/雪/雾优先于温度，昼夜影响氛围词，
     * 极端温度与大风各加一组。返回 3 组，页面逐组搜索后合并去重。
     */
    fun moodKeywords(w: WeatherNow): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        when {
            w.weatherCode in listOf(95, 96, 99) ->
                out += "雷雨" to "雷雨天 摇滚"
            w.weatherCode in listOf(71, 73, 75, 77, 85, 86) ->
                out += "下雪" to "雪天 冬日 情歌"
            w.weatherCode in listOf(51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82) ||
                w.precipitationMm > 0.1 ->
                out += "下雨" to "雨天 治愈"
            w.weatherCode in listOf(45, 48) ->
                out += "雾" to "雾 氛围 独立"
            w.weatherCode == 3 ->
                out += "阴天" to "阴天 民谣"
            w.weatherCode in listOf(0, 1, 2) && w.isDay ->
                out += "晴天" to "晴天 轻快"
            else -> out += "夜晚" to "夜晚 安静"
        }
        when {
            w.feelsLikeC >= 30 -> out += "盛夏" to "夏天 海边 流行"
            w.feelsLikeC >= 22 -> out += "微风" to "微风 午后"
            w.feelsLikeC <= 0 -> out += "寒冬" to "冬天 温暖 治愈"
            w.feelsLikeC <= 10 -> out += "微凉" to "秋天 民谣"
            else -> out += "舒适" to "治愈 轻音乐"
        }
        out += if (w.isDay) "白天" to "元气 流行" else "深夜" to "深夜 独处"
        if (w.windKmh >= 30) out += "大风" to "风 自由 摇滚"
        return out.distinctBy { it.second }.take(4)
    }
}
