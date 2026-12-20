package io.github.androiddesktop

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class WeatherCity(
    val label: String,
    val latitude: Double,
    val longitude: Double,
)

internal data class WeatherHour(
    val time: String,
    val celsius: Double,
    val code: Int,
    val rainChance: Int?,
)

internal data class WeatherDay(
    val date: String,
    val low: Double,
    val high: Double,
    val code: Int,
    val rainChance: Int?,
    val sunrise: String?,
    val sunset: String?,
)

internal data class WeatherReport(
    val city: WeatherCity,
    val time: String,
    val celsius: Double,
    val feels: Double,
    val code: Int,
    val humidity: Int,
    val windKmh: Double,
    val pressure: Double,
    val uv: Double?,
    val hours: List<WeatherHour>,
    val days: List<WeatherDay>,
    val visibilityMeters: Double? = null,
    val isDay: Boolean? = null,
    val cloudCover: Int? = null,
    val windDirection: Int? = null,
    val gustKmh: Double? = null,
    val precipitationMm: Double? = null,
)

internal data class WeatherAir(
    val time: String,
    val usAqi: Int?,
    val pm25: Double?,
    val pm10: Double?,
    val ozone: Double?,
    val no2: Double? = null,
)

/**
 * Open-Meteo 天气查询与本地缓存。所有方法都是阻塞调用，只能在后台线程执行。
 *
 * 只按传入的城市名和坐标查询 HTTPS 接口，不使用系统定位，也不需要 API Key。
 * 网络或 HTTP 失败抛出 IOException，响应格式错误抛出 IllegalArgumentException。
 */
internal object DesktopWeatherData {
    private const val GEOCODING_ENDPOINT = "https://geocoding-api.open-meteo.com/v1/search"
    private const val FORECAST_ENDPOINT = "https://api.open-meteo.com/v1/forecast"
    private const val AIR_QUALITY_ENDPOINT = "https://air-quality-api.open-meteo.com/v1/air-quality"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_RESPONSE_CHARS = 2_000_000
    private const val CACHE_PREFS = "androiddesktop.weather"
    private const val CACHE_VERSION = 1
    private const val AIR_CACHE_KEY = "air"
    private const val AIR_CACHE_VERSION = 1
    private const val CACHE_TTL_MS = 15L * 60L * 1000L

    internal fun search(name: String): List<WeatherCity> {
        val query = name.trim()
        if (query.isEmpty()) {
            throw IllegalArgumentException("城市名不能为空")
        }
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        val url = "$GEOCODING_ENDPOINT?name=$encoded&count=10&language=zh&format=json"
        val body = getJson(url)
        val root = try {
            JSONObject(body)
        } catch (e: JSONException) {
            throw IOException("城市搜索响应不是有效 JSON", e)
        }
        if (root.has("results") && !root.isNull("results") && root.optJSONArray("results") == null) {
            throw IOException("城市搜索响应格式无效")
        }
        val results = root.optJSONArray("results") ?: return emptyList()
        val cities = mutableListOf<WeatherCity>()
        for (index in 0 until results.length()) {
            val item = results.optJSONObject(index) ?: continue
            val latitude = optionalNumber(item, "latitude") ?: continue
            val longitude = optionalNumber(item, "longitude") ?: continue
            if (latitude < -90.0 || latitude > 90.0 || longitude < -180.0 || longitude > 180.0) {
                continue
            }
            val label = listOf("name", "admin1", "country")
                .mapNotNull { optionalString(item, it) }
                .distinct()
                .joinToString(", ")
            if (label.isEmpty()) continue
            cities += WeatherCity(label, latitude, longitude)
        }
        return cities.distinct()
    }

    /**
     * 获取当前、逐小时和逐日天气。非强制模式下，同一城市 15 分钟内的成功缓存直接返回；
     * 过期或强制刷新时重新请求，成功后才覆盖缓存，失败不会清掉上一次成功值。
     */
    internal fun forecast(context: Context, city: WeatherCity, force: Boolean): WeatherReport {
        if (!isValidCity(city)) {
            throw IllegalArgumentException("城市坐标无效")
        }
        val now = System.currentTimeMillis()
        if (!force) {
            val entry = readCache(context, city)
            if (entry != null && isFresh(entry.second, now)) {
                return entry.first
            }
        }
        val payload = getJson(forecastUrl(city))
        val report = parse(city, payload)
        writeCache(context, city, payload, System.currentTimeMillis())
        return report
    }

    /** 返回该城市最近一次成功缓存的天气，不判断是否过期；没有可用缓存时返回 null。 */
    internal fun cached(context: Context, city: WeatherCity): WeatherReport? {
        if (!isValidCity(city)) return null
        return readCache(context, city)?.first
    }

    /**
     * 获取当前空气质量。与主天气的请求和缓存互相独立：非强制模式下，同一城市 15 分钟内的成功缓存
     * 直接返回；过期或强制刷新时重新请求，成功后才覆盖 air 缓存，失败不会清掉上一次成功值。
     */
    internal fun air(context: Context, city: WeatherCity, force: Boolean): WeatherAir {
        if (!isValidCity(city)) {
            throw IllegalArgumentException("城市坐标无效")
        }
        val now = System.currentTimeMillis()
        if (!force) {
            val entry = readAirCache(context, city)
            if (entry != null && isFresh(entry.second, now)) {
                return entry.first
            }
        }
        val payload = getJson(airUrl(city))
        val result = parseAir(payload)
        writeAirCache(context, city, payload, System.currentTimeMillis())
        return result
    }

    /** 返回该城市最近一次成功缓存的空气质量，不判断是否过期；没有可用缓存时返回 null。 */
    internal fun cachedAir(context: Context, city: WeatherCity): WeatherAir? {
        if (!isValidCity(city)) return null
        return readAirCache(context, city)?.first
    }

    internal fun parse(city: WeatherCity, json: String): WeatherReport {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw IllegalArgumentException("天气数据不是有效 JSON", e)
        }
        val current = root.optJSONObject("current")
            ?: throw IllegalArgumentException("天气数据缺少 current")
        val time = optionalString(current, "time")
            ?: throw IllegalArgumentException("天气数据缺少 current.time")
        val celsius = optionalNumber(current, "temperature_2m")
            ?: throw IllegalArgumentException("天气数据缺少 current.temperature_2m")
        fun reading(key: String) = requireNotNull(optionalNumber(current, key)) { "天气服务未返回 $key" }
        val feels = reading("apparent_temperature")
        val code = reading("weather_code").roundToInt()
        val humidity = reading("relative_humidity_2m").roundToInt()
        val windKmh = reading("wind_speed_10m")
        val pressure = reading("surface_pressure")
        val uv = optionalNumber(current, "uv_index")
        val isDay = when (optionalNumber(current, "is_day")?.roundToInt()) {
            1 -> true
            0 -> false
            else -> null
        }
        val cloudCover = optionalNumber(current, "cloud_cover")?.roundToInt()?.coerceIn(0, 100)
        val windDirection = optionalNumber(current, "wind_direction_10m")
            ?.let { Math.floorMod(it.roundToInt(), 360) }
        val gustKmh = optionalNumber(current, "wind_gusts_10m")
        val precipitationMm = optionalNumber(current, "precipitation")

        val hours = mutableListOf<WeatherHour>()
        val hourly = root.optJSONObject("hourly")
        val hourTimes = hourly?.optJSONArray("time")
        if (hourly != null && hourTimes != null) {
            val temperatures = hourly.optJSONArray("temperature_2m")
            val codes = hourly.optJSONArray("weather_code")
            val rain = hourly.optJSONArray("precipitation_probability")
            for (index in 0 until hourTimes.length()) {
                val hourTime = arrayString(hourTimes, index) ?: continue
                if (hourTime.take(13) < time.take(13)) continue
                val temperature = arrayNumber(temperatures, index) ?: continue
                val hourCode = arrayNumber(codes, index)?.roundToInt() ?: continue
                hours += WeatherHour(
                    time = hourTime,
                    celsius = temperature,
                    code = hourCode,
                    rainChance = arrayProbability(rain, index),
                )
            }
        }

        // 当前值优先；Open-Meteo 的 current 暂不提供 visibility，缺失时取当地同一小时的逐小时值。
        val visibilityMeters = optionalNumber(current, "visibility") ?: hourlyVisibility(hourly, time)

        val days = mutableListOf<WeatherDay>()
        val daily = root.optJSONObject("daily")
        val dayTimes = daily?.optJSONArray("time")
        if (daily != null && dayTimes != null) {
            val lows = daily.optJSONArray("temperature_2m_min")
            val highs = daily.optJSONArray("temperature_2m_max")
            val codes = daily.optJSONArray("weather_code")
            val rain = daily.optJSONArray("precipitation_probability_max")
            val sunrises = daily.optJSONArray("sunrise")
            val sunsets = daily.optJSONArray("sunset")
            for (index in 0 until dayTimes.length()) {
                val date = arrayString(dayTimes, index) ?: continue
                val low = arrayNumber(lows, index) ?: continue
                val high = arrayNumber(highs, index) ?: continue
                val dayCode = arrayNumber(codes, index)?.roundToInt() ?: continue
                days += WeatherDay(
                    date = date,
                    low = low,
                    high = high,
                    code = dayCode,
                    rainChance = arrayProbability(rain, index),
                    sunrise = arrayString(sunrises, index),
                    sunset = arrayString(sunsets, index),
                )
            }
        }

        return WeatherReport(
            city = city,
            time = time,
            celsius = celsius,
            feels = feels,
            code = code,
            humidity = humidity,
            windKmh = windKmh,
            pressure = pressure,
            uv = uv,
            hours = hours,
            days = days,
            visibilityMeters = visibilityMeters,
            isDay = isDay,
            cloudCover = cloudCover,
            windDirection = windDirection,
            gustKmh = gustKmh,
            precipitationMm = precipitationMm,
        )
    }

    internal fun parseAir(json: String): WeatherAir {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw IllegalArgumentException("空气质量数据不是有效 JSON", e)
        }
        val current = root.optJSONObject("current")
            ?: throw IllegalArgumentException("空气质量数据缺少 current")
        val time = optionalString(current, "time")
            ?: throw IllegalArgumentException("空气质量数据缺少 current.time")
        return WeatherAir(
            time = time,
            usAqi = optionalNumber(current, "us_aqi")?.roundToInt(),
            pm25 = optionalNumber(current, "pm2_5"),
            pm10 = optionalNumber(current, "pm10"),
            ozone = optionalNumber(current, "ozone"),
            no2 = optionalNumber(current, "nitrogen_dioxide"),
        )
    }

    internal fun describe(code: Int): String = when (code) {
        0 -> "晴"
        1 -> "大致晴朗"
        2 -> "局部多云"
        3 -> "阴"
        45, 48 -> "雾"
        51, 53, 55 -> "毛毛雨"
        56, 57 -> "冻毛毛雨"
        61, 63, 65 -> "雨"
        66, 67 -> "冻雨"
        71, 73, 75 -> "雪"
        77 -> "米雪"
        80, 81, 82 -> "阵雨"
        85, 86 -> "阵雪"
        95 -> "雷暴"
        96, 99 -> "雷暴伴冰雹"
        else -> "未知天气"
    }

    private fun forecastUrl(city: WeatherCity): String {
        val latitude = city.latitude.toString()
        val longitude = city.longitude.toString()
        return "$FORECAST_ENDPOINT?latitude=$latitude&longitude=$longitude" +
            "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code," +
            "surface_pressure,wind_speed_10m,uv_index,is_day,precipitation,cloud_cover," +
            "wind_direction_10m,wind_gusts_10m" +
            "&hourly=temperature_2m,weather_code,precipitation_probability,visibility" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min," +
            "precipitation_probability_max,sunrise,sunset" +
            "&timezone=auto&forecast_days=7&temperature_unit=celsius&wind_speed_unit=kmh"
    }

    private fun airUrl(city: WeatherCity): String {
        val latitude = city.latitude.toString()
        val longitude = city.longitude.toString()
        return "$AIR_QUALITY_ENDPOINT?latitude=$latitude&longitude=$longitude" +
            "&current=us_aqi,pm2_5,pm10,ozone,nitrogen_dioxide&timezone=auto"
    }

    private fun hourlyVisibility(hourly: JSONObject?, time: String): Double? {
        val times = hourly?.optJSONArray("time") ?: return null
        val values = hourly.optJSONArray("visibility") ?: return null
        val hour = time.take(13)
        for (index in 0 until times.length()) {
            if (arrayString(times, index)?.take(13) != hour) continue
            return arrayNumber(values, index)
        }
        return null
    }

    private fun getJson(urlText: String): String {
        val connection = URL(urlText).openConnection() as? HttpsURLConnection
            ?: throw IOException("天气服务地址必须使用 HTTPS")
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = true
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "Androiddesktop-Weather/1")
            connection.connect()
            val status = connection.responseCode
            if (status !in 200..299) {
                val reason = connection.responseMessage?.trim().orEmpty()
                val suffix = if (reason.isEmpty()) "" else " $reason"
                throw IOException("天气服务返回 HTTP $status$suffix")
            }
            val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val builder = StringBuilder()
                val buffer = CharArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = reader.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_RESPONSE_CHARS) {
                        throw IOException("天气服务响应过大")
                    }
                    builder.append(buffer, 0, read)
                }
                builder.toString()
            }
            return text
        } catch (e: SocketTimeoutException) {
            throw IOException(
                "天气服务请求超时（连接 ${CONNECT_TIMEOUT_MS} 毫秒，读取 ${READ_TIMEOUT_MS} 毫秒）",
                e,
            )
        } catch (e: IOException) {
            val message = e.message.orEmpty()
            if (message.startsWith("天气服务")) throw e
            throw IOException("无法连接天气服务", e)
        } finally {
            connection.disconnect()
        }
    }

    private fun isValidCity(city: WeatherCity): Boolean =
        city.latitude.isFinite() &&
            city.longitude.isFinite() &&
            city.latitude >= -90.0 &&
            city.latitude <= 90.0 &&
            city.longitude >= -180.0 &&
            city.longitude <= 180.0

    private fun optionalNumber(obj: JSONObject, name: String): Double? {
        if (!obj.has(name) || obj.isNull(name)) return null
        val value = obj.optDouble(name, Double.NaN)
        return if (value.isFinite()) value else null
    }

    private fun optionalString(obj: JSONObject, name: String): String? {
        if (!obj.has(name) || obj.isNull(name)) return null
        val value = obj.optString(name, "").trim()
        return value.ifEmpty { null }
    }

    private fun arrayNumber(array: JSONArray?, index: Int): Double? {
        if (array == null || index < 0 || index >= array.length() || array.isNull(index)) {
            return null
        }
        val value = array.optDouble(index, Double.NaN)
        return if (value.isFinite()) value else null
    }

    private fun arrayString(array: JSONArray?, index: Int): String? {
        if (array == null || index < 0 || index >= array.length() || array.isNull(index)) {
            return null
        }
        val value = array.optString(index, "").trim()
        return value.ifEmpty { null }
    }

    private fun arrayProbability(array: JSONArray?, index: Int): Int? =
        arrayNumber(array, index)?.roundToInt()?.coerceIn(0, 100)

    private fun prefs(context: Context) =
        (context.applicationContext ?: context).getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)

    private fun isFresh(savedAt: Long, now: Long): Boolean {
        val age = now - savedAt
        return age in 0L until CACHE_TTL_MS
    }

    private fun readCache(context: Context, city: WeatherCity): Pair<WeatherReport, Long>? {
        val raw = prefs(context).getString("forecast", null) ?: return null
        val envelope = try {
            JSONObject(raw)
        } catch (e: JSONException) {
            return null
        }
        if (envelope.optInt("version", 0) != CACHE_VERSION) return null
        val savedAt = envelope.optLong("savedAt", -1L)
        if (savedAt <= 0L) return null
        val latitude = optionalNumber(envelope, "latitude") ?: return null
        val longitude = optionalNumber(envelope, "longitude") ?: return null
        if (abs(latitude - city.latitude) > 1e-9 || abs(longitude - city.longitude) > 1e-9) {
            return null
        }
        if (!envelope.has("forecast") || envelope.isNull("forecast")) return null
        val payload = envelope.optString("forecast", "")
        if (payload.isBlank()) return null
        val report = try {
            parse(city, payload)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return report to savedAt
    }

    private fun writeCache(context: Context, city: WeatherCity, payload: String, savedAt: Long) {
        val envelope = JSONObject()
        envelope.put("version", CACHE_VERSION)
        envelope.put("savedAt", savedAt)
        envelope.put("latitude", city.latitude)
        envelope.put("longitude", city.longitude)
        envelope.put("forecast", payload)
        if (WeatherPreferences(context).city == city) {
            prefs(context).edit().putString("forecast", envelope.toString()).apply()
        }
    }

    private fun readAirCache(context: Context, city: WeatherCity): Pair<WeatherAir, Long>? {
        val raw = prefs(context).getString(AIR_CACHE_KEY, null) ?: return null
        val envelope = try {
            JSONObject(raw)
        } catch (e: JSONException) {
            return null
        }
        if (envelope.optInt("version", 0) != AIR_CACHE_VERSION) return null
        val savedAt = envelope.optLong("savedAt", -1L)
        if (savedAt <= 0L) return null
        val latitude = optionalNumber(envelope, "latitude") ?: return null
        val longitude = optionalNumber(envelope, "longitude") ?: return null
        if (abs(latitude - city.latitude) > 1e-9 || abs(longitude - city.longitude) > 1e-9) {
            return null
        }
        if (!envelope.has("air") || envelope.isNull("air")) return null
        val payload = envelope.optString("air", "")
        if (payload.isBlank()) return null
        val air = try {
            parseAir(payload)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return air to savedAt
    }

    private fun writeAirCache(context: Context, city: WeatherCity, payload: String, savedAt: Long) {
        val envelope = JSONObject()
        envelope.put("version", AIR_CACHE_VERSION)
        envelope.put("savedAt", savedAt)
        envelope.put("latitude", city.latitude)
        envelope.put("longitude", city.longitude)
        envelope.put("air", payload)
        if (WeatherPreferences(context).city == city) {
            prefs(context).edit().putString(AIR_CACHE_KEY, envelope.toString()).apply()
        }
    }
}
