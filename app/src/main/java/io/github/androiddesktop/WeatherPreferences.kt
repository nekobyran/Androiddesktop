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

    var wind: WindUnit
        get() = WindUnit.valueOf(prefs.getString("wind", WindUnit.Kmh.name)!!)
        set(value) { prefs.edit().putString("wind", value.name).apply() }

    fun temperature(celsius: Double): String = if (fahrenheit) {
        "${(celsius * 1.8 + 32).roundToInt()}°F"
    } else "${celsius.roundToInt()}°C"

    fun reset() = prefs.edit().clear().apply()

    enum class WindUnit(val label: String, private val divisor: Double) {
        Kmh("km/h", 1.0), Ms("m/s", 3.6), Mph("mph", 1.609344);

        fun format(kmh: Double) = "%.1f %s".format(java.util.Locale.ROOT, kmh / divisor, label)
    }
}
