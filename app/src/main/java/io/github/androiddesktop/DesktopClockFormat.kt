package io.github.androiddesktop

import android.content.Context
import android.icu.text.SimpleDateFormat
import android.icu.util.TimeZone as IcuTimeZone
import android.icu.util.ULocale
import android.text.format.DateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 顶栏、底栏和桌面时钟共用的日期时间格式。
 *
 * 格式器只随实际 12/24 制、Locale 和时区变化重建；每秒刷新只读取 clockMode 对应的单项偏好，
 * 不调用 DesktopCustomizationStore.load()。
 */
internal object DesktopClockFormat {
    private data class TimeKey(
        val locale: Locale,
        val zoneId: String,
        val use24Hour: Boolean,
    )

    private data class DateKey(
        val locale: Locale,
        val zoneId: String,
    )

    private class TimeFormats(
        val key: TimeKey,
        val time: SimpleDateFormat,
        val timeWithSeconds: SimpleDateFormat,
        val dayPeriod: SimpleDateFormat,
    )

    private class DateFormats(
        val key: DateKey,
        val date: SimpleDateFormat,
        val monthYear: SimpleDateFormat,
    )

    @Volatile
    private var timeCache: TimeFormats? = null

    @Volatile
    private var dateCache: DateFormats? = null

    @Synchronized
    fun time(context: Context, millis: Long): String =
        timeFormats(context).time.format(Date(millis))

    @Synchronized
    fun timeWithSeconds(context: Context, millis: Long): String =
        timeFormats(context).timeWithSeconds.format(Date(millis))

    @Synchronized
    fun date(context: Context, millis: Long): String =
        dateFormats(context).date.format(Date(millis))

    @Synchronized
    fun monthYear(context: Context, millis: Long): String =
        dateFormats(context).monthYear.format(Date(millis))

    private fun dateFormats(context: Context): DateFormats {
        val locale = context.resources.configuration.locales[0]
        val zoneId = TimeZone.getDefault().id
        val key = DateKey(locale, zoneId)
        return dateCache?.takeIf { it.key == key } ?: run {
            val formats = DateFormats(
                key = key,
                date = newFormatter(DateFormat.getBestDateTimePattern(locale, "MMMEd"), locale, zoneId),
                monthYear = newFormatter(DateFormat.getBestDateTimePattern(locale, "yMMMM"), locale, zoneId),
            )
            dateCache = formats
            formats
        }
    }

    fun uses24Hour(context: Context): Boolean = resolve24Hour(context)

    @Synchronized
    fun dayPeriod(context: Context, millis: Long): String {
        val formats = timeFormats(context)
        return if (formats.key.use24Hour) "" else formats.dayPeriod.format(Date(millis))
    }

    private fun timeFormats(context: Context): TimeFormats {
        val locale = context.resources.configuration.locales[0]
        val zoneId = TimeZone.getDefault().id
        val use24Hour = resolve24Hour(context)
        val key = TimeKey(locale, zoneId, use24Hour)
        return timeCache?.takeIf { it.key == key } ?: run {
            val timePattern = DateFormat.getBestDateTimePattern(locale, if (use24Hour) "Hm" else "hm")
            val secondsPattern = DateFormat.getBestDateTimePattern(locale, if (use24Hour) "Hms" else "hms")
            val formats = TimeFormats(
                key = key,
                time = newFormatter(timePattern, locale, zoneId),
                timeWithSeconds = newFormatter(secondsPattern, locale, zoneId),
                dayPeriod = newFormatter("a", locale, zoneId),
            )
            timeCache = formats
            formats
        }
    }

    private fun resolve24Hour(context: Context): Boolean = when (DesktopCustomizationStore(context).clockMode()) {
        DesktopClockMode.System -> DateFormat.is24HourFormat(context)
        DesktopClockMode.Twelve -> false
        DesktopClockMode.TwentyFour -> true
    }

    private fun newFormatter(pattern: String, locale: Locale, zoneId: String): SimpleDateFormat =
        SimpleDateFormat(pattern, ULocale.forLocale(locale)).apply {
            timeZone = IcuTimeZone.getTimeZone(zoneId)
        }
}
