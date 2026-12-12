package io.github.androiddesktop

import android.content.Context
import org.json.JSONArray

/**
 * 移动抽屉的本地偏好。只保存应用身份与排列顺序，不读写应用内容。
 */
internal class MobileDrawerPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PreferencesName,
        Context.MODE_PRIVATE,
    )

    fun favoriteKeys(): List<String> = readList(KeyFavorites)

    fun recentKeys(): List<String> = readList(KeyRecents)

    fun hiddenKeys(): Set<String> = readList(KeyHidden).toSet()

    fun isFavorite(instanceKey: String): Boolean = instanceKey in favoriteKeys()

    fun isHidden(instanceKey: String): Boolean = instanceKey in hiddenKeys()

    fun setFavorite(instanceKey: String, favorite: Boolean): Boolean {
        val current = favoriteKeys().toMutableList()
        if ((instanceKey in current) == favorite) return false
        current.remove(instanceKey)
        if (favorite) current.add(0, instanceKey)
        writeList(KeyFavorites, current)
        return true
    }

    fun recordLaunch(instanceKey: String): Boolean {
        val current = recentKeys().toMutableList()
        if (current.firstOrNull() == instanceKey) return false
        current.remove(instanceKey)
        current.add(0, instanceKey)
        val trimmed = current.take(RecentLimit)
        writeList(KeyRecents, trimmed)
        return true
    }

    fun clearRecents(): Boolean {
        if (recentKeys().isEmpty()) return false
        writeList(KeyRecents, emptyList())
        return true
    }

    fun hide(instanceKey: String): Boolean {
        val current = hiddenKeys()
        if (instanceKey in current) return false
        writeList(KeyHidden, (current + instanceKey).sorted())
        return true
    }

    fun restore(instanceKey: String): Boolean {
        val current = hiddenKeys()
        if (instanceKey !in current) return false
        writeList(KeyHidden, (current - instanceKey).sorted())
        return true
    }

    private fun readList(key: String): List<String> {
        val raw = preferences.getString(key, null) ?: return emptyList()
        val array = JSONArray(raw)
        return buildList {
            for (index in 0 until array.length()) {
                val value = array.optString(index).trim()
                if (value.isNotEmpty()) add(value)
            }
        }.distinct()
    }

    private fun writeList(key: String, values: List<String>) {
        val array = JSONArray()
        values.forEach { array.put(it) }
        preferences.edit().putString(key, array.toString()).apply()
    }

    private companion object {
        const val PreferencesName = "androiddesktop.mobile_drawer_library.v1"
        const val KeyFavorites = "favorites"
        const val KeyRecents = "recents"
        const val KeyHidden = "hidden"
        const val RecentLimit = 24
    }
}
