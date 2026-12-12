package io.github.androiddesktop

import android.os.Build
import androidx.annotation.RequiresApi
import java.nio.charset.Charset
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * 仅提取应用名称中汉字的首字母。Android 10 及以上使用系统 ICU，
 * 旧版本使用 GB2312 一级汉字的拼音分区回退。
 */
internal object MobileDrawerPinyin {
    private val labelCache = ConcurrentHashMap<String, String>()
    private val characterCache = ConcurrentHashMap<Int, String>()
    private val gbk = Charset.forName("GBK")
    private val gb2312InitialRanges = listOf(
        'a' to 0xB0A1..0xB0C4,
        'b' to 0xB0C5..0xB2C0,
        'c' to 0xB2C1..0xB4ED,
        'd' to 0xB4EE..0xB6E9,
        'e' to 0xB6EA..0xB7A1,
        'f' to 0xB7A2..0xB8C0,
        'g' to 0xB8C1..0xB9FD,
        'h' to 0xB9FE..0xBBF6,
        'j' to 0xBBF7..0xBFA5,
        'k' to 0xBFA6..0xC0AB,
        'l' to 0xC0AC..0xC2E7,
        'm' to 0xC2E8..0xC4C2,
        'n' to 0xC4C3..0xC5B5,
        'o' to 0xC5B6..0xC5BD,
        'p' to 0xC5BE..0xC6D9,
        'q' to 0xC6DA..0xC8BA,
        'r' to 0xC8BB..0xC8F5,
        's' to 0xC8F6..0xCBF9,
        't' to 0xCBFA..0xCDD9,
        'w' to 0xCDDA..0xCEF3,
        'x' to 0xCEF4..0xD1B8,
        'y' to 0xD1B9..0xD4D0,
        'z' to 0xD4D1..0xD7F9,
    )

    fun initials(value: String): String {
        if (value.isEmpty()) return ""
        return labelCache[value] ?: buildInitials(value).also { labelCache[value] = it }
    }

    private fun buildInitials(value: String): String {
        val result = StringBuilder()
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN) {
                initialFor(codePoint)?.let { result.append(it) }
            }
            index += Character.charCount(codePoint)
        }
        return result.toString()
    }

    private fun initialFor(codePoint: Int): Char? {
        val cached = characterCache[codePoint]
        if (cached != null) return cached.firstOrNull()
        val initial = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            IcuHanInitial.initial(codePoint)
        } else {
            gb2312Initial(codePoint)
        }
        characterCache[codePoint] = initial?.toString().orEmpty()
        return initial
    }

    private fun gb2312Initial(codePoint: Int): Char? {
        val bytes = String(Character.toChars(codePoint)).toByteArray(gbk)
        if (bytes.size != 2) return null
        val code = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
        return gb2312InitialRanges.firstOrNull { code in it.second }?.first
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object IcuHanInitial {
        private val transliterator by lazy {
            android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII")
        }

        fun initial(codePoint: Int): Char? {
            val reading = transliterator.transliterate(String(Character.toChars(codePoint)))
            val normalized = Normalizer.normalize(reading, Normalizer.Form.NFD)
            return normalized.firstOrNull { it in 'a'..'z' || it in 'A'..'Z' }?.lowercaseChar()
        }
    }
}
