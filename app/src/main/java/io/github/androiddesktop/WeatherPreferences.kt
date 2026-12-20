package io.github.androiddesktop

import android.content.Context
import kotlin.math.roundToInt

internal class WeatherPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("androiddesktop.weather", Context.MODE_PRIVATE)

    var city: WeatherCity?
        get() {
            val label = prefs.getString("city", null) ?: return null
            return WeatherCity(label, Double.fromBits(prefs.getLong("lat", 0)), Double.fromBits(prefs.getLong("lon", 0)))
        }
        set(value) {
            val edit = prefs.edit()
            if (city != value) edit.remove("forecast").remove("air")
            if (value == null) edit.remove("city").remove("lat").remove("lon")
            else edit.putString("city", value.label)
                .putLong("lat", value.latitude.toBits()).putLong("lon", value.longitude.toBits())
            edit.apply()
        }

    var fahrenheit: Boolean
        get() = prefs.getBoolean("fahrenheit", false)
        set(value) { prefs.edit().putBoolean("fahrenheit", value).apply() }

    var hardwareFahrenheit: Boolean
        get() = prefs.getBoolean("hardwareFahrenheit", false)
        set(value) { prefs.edit().putBoolean("hardwareFahrenheit", value).apply() }

    fun hardwareTemperature(celsius: Double): String {
        val imperial = hardwareFahrenheit
        val value = if (imperial) celsius * 1.8 + 32 else celsius
        return String.format(java.util.Locale.getDefault(), "%.1f%s", value, if (imperial) "°F" else "°C")
    }

    var wind: WindUnit
        get() = WindUnit.valueOf(prefs.getString("wind", WindUnit.Kmh.name)!!)
        set(value) { prefs.edit().putString("wind", value.name).apply() }

    fun temperature(celsius: Double): String = if (fahrenheit) {
        "${(celsius * 1.8 + 32).roundToInt()}°F"
    } else "${celsius.roundToInt()}°C"

    fun reset() = prefs.edit().clear().apply()

    companion object {
        // QML Number.toFixed rounds the binary value, not its shortest decimal string.
        private fun fixed(value: Double): String {
            val magnitude = java.math.BigDecimal(kotlin.math.abs(value))
                .setScale(6, java.math.RoundingMode.HALF_UP).toPlainString()
            return if (value < 0) "-$magnitude" else magnitude
        }

        fun coordinates(city: WeatherCity) = fixed(city.latitude) + ", " + fixed(city.longitude)

        fun parseCoordinates(text: String): WeatherCity {
            val parts = text.trim().split(Regex("[\\s,，]+"))
            require(parts.size == 2 && parts.none { it.isBlank() }) { "请输入纬度和经度，用逗号或空格分隔" }
            val lat = parts[0].toDoubleOrNull()
            require(lat != null && lat in -90.0..90.0) { "纬度应在 −90 到 90 之间" }
            val lon = parts[1].toDoubleOrNull()
            require(lon != null && lon in -180.0..180.0) { "经度应在 −180 到 180 之间" }
            val city = WeatherCity("", lat, lon)
            return city.copy(label = coordinates(city))
        }
    }

    enum class WindUnit(val label: String, private val divisor: Double) {
        Kmh("km/h", 1.0), Ms("m/s", 3.6), Mph("mph", 1.609344);

        fun format(kmh: Double) = "%.1f %s".format(java.util.Locale.ROOT, kmh / divisor, label)
    }
}
