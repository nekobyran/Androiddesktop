package io.github.androiddesktop

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.util.Xml
import org.xmlpull.v1.XmlPullParser

/**
 * 读取已安装图标包的 appfilter.xml 与静态图标资源。
 *
 * 映射和资源均在首次后台调用时加载；不创建图标包 Context，也不加载其代码。
 * 所有可能触发读取的成员都应从后台线程调用。
 */
internal class InstalledIconPack(context: Context, val packageName: String) {
    private data class ComponentEntry(
        val packageName: String,
        val activityName: String?,
    )

    private data class PackageMapping(
        val packageLevel: String?,
        val activities: Map<String, String>,
    )

    private val packageManager = context.applicationContext.packageManager
    private val mappings by lazy { readFilter().orEmpty() }

    val mappedPackages: Int by lazy {
        val resources = packageResources()
        if (resources == null) 0 else mappings.values.count { entry ->
            (entry.activities.values + listOfNotNull(entry.packageLevel)).any { hasDrawable(resources, it) }
        }
    }

    fun load(targetPackage: String): Drawable? {
        val mapping = mappings[targetPackage] ?: return null
        val drawableName = selectDrawableName(targetPackage, mapping) ?: return null
        return loadDrawable(packageResources() ?: return null, drawableName)
    }

    private fun packageResources(): Resources? = try {
        packageManager.getResourcesForApplication(packageName)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (error: SecurityException) {
        android.util.Log.w("DesktopIcons", "Icon pack resources unavailable: $packageName", error)
        null
    }

    @SuppressLint("DiscouragedApi")
    private fun readFilter(): Map<String, PackageMapping>? {
        if (packageName.isBlank()) return null
        val resources = packageResources() ?: return null
        val rawMappings = try {
            val xmlId = resources.getIdentifier("appfilter", "xml", packageName)
            if (xmlId != 0) {
                resources.getXml(xmlId).use { parseFilter(it) }
            } else {
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                resources.assets.open("appfilter.xml").use { input ->
                    parser.setInput(input, null)
                    parseFilter(parser)
                }
            }
        } catch (error: Exception) {
            android.util.Log.w("DesktopIcons", "Cannot read appfilter for $packageName", error)
            return null
        }
        if (rawMappings.isEmpty()) return null

        return rawMappings.mapValues { (_, entries) ->
            PackageMapping(entries[PACKAGE_LEVEL_KEY], entries - PACKAGE_LEVEL_KEY)
        }
    }

    private fun parseFilter(parser: XmlPullParser): Map<String, Map<String, String>> {
        val mappings = LinkedHashMap<String, LinkedHashMap<String, String>>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "item") {
                val rawComponent = parser.getAttributeValue(null, "component")
                val rawDrawable = parser.getAttributeValue(null, "drawable")
                val drawableName = rawDrawable?.trim().orEmpty()
                if (!rawComponent.isNullOrBlank() && drawableName.isNotEmpty() &&
                    drawableName.all { it.isLetterOrDigit() || it == '_' }
                ) {
                    val component = parseComponent(rawComponent)
                    if (component != null) {
                        mappings.getOrPut(component.packageName) { LinkedHashMap() }[
                            component.activityName ?: PACKAGE_LEVEL_KEY
                        ] = drawableName
                    }
                }
            }
            event = parser.next()
        }
        return mappings
    }

    private fun parseComponent(rawValue: String): ComponentEntry? {
        val raw = rawValue.trim()
        if (raw.isEmpty()) return null
        val body = if (raw.startsWith(COMPONENT_INFO_PREFIX)) {
            if (!raw.endsWith("}")) return null
            raw.substring(COMPONENT_INFO_PREFIX.length, raw.length - 1).trim()
        } else {
            if ('{' in raw || '}' in raw) return null
            raw
        }
        if (body.isEmpty()) return null

        val separator = body.indexOf('/')
        if (separator < 0) {
            if (!isComponentPart(body)) return null
            return ComponentEntry(body, null)
        }

        val packageName = body.substring(0, separator).trim()
        if (!isComponentPart(packageName)) return null
        val activityPart = body.substring(separator + 1).trim()
        if (activityPart.isEmpty() || activityPart == "*") {
            return ComponentEntry(packageName, null)
        }
        if (!isComponentPart(activityPart)) return null
        val activityName = when {
            activityPart.startsWith('.') -> packageName + activityPart
            '.' !in activityPart -> "$packageName.$activityPart"
            else -> activityPart
        }
        return ComponentEntry(packageName, activityName)
    }

    private fun isComponentPart(value: String): Boolean =
        value.isNotEmpty() && value.all { it.isLetterOrDigit() || it == '_' || it == '.' || it == '$' }

    private fun selectDrawableName(
        targetPackage: String,
        mapping: PackageMapping,
    ): String? {
        if (mapping.activities.isEmpty()) return mapping.packageLevel
        if (mapping.activities.size == 1 && mapping.packageLevel == null) {
            return mapping.activities.values.first()
        }
        val launchedActivity = launchActivity(targetPackage)
        if (launchedActivity != null) {
            mapping.activities[launchedActivity]?.let { return it }
        }
        mapping.packageLevel?.let { return it }
        if (mapping.activities.size == 1) return mapping.activities.values.first()
        val distinctDrawables = mapping.activities.values.distinct()
        return if (distinctDrawables.size == 1) distinctDrawables.first() else null
    }

    private fun launchActivity(targetPackage: String): String? = try {
        packageManager.getLaunchIntentForPackage(targetPackage)
            ?.component
            ?.takeIf { it.packageName == targetPackage }
            ?.className
            ?.takeIf { it.isNotBlank() }
    } catch (error: SecurityException) {
        android.util.Log.w("DesktopIcons", "Cannot resolve launcher component", error)
        null
    }

    private fun hasDrawable(resources: Resources, drawableName: String): Boolean =
        drawableResourceId(resources, drawableName) != 0

    private fun loadDrawable(resources: Resources, drawableName: String): Drawable? {
        val resourceId = drawableResourceId(resources, drawableName)
        if (resourceId == 0) return null
        return try {
            resources.getDrawable(resourceId, null)
        } catch (error: Resources.NotFoundException) {
            android.util.Log.w("DesktopIcons", "Invalid icon in $packageName: $drawableName", error)
            null
        }
    }

    @SuppressLint("DiscouragedApi")
    private fun drawableResourceId(resources: Resources, drawableName: String): Int =
        resources.getIdentifier(drawableName, "drawable", packageName)

    private companion object {
        const val COMPONENT_INFO_PREFIX = "ComponentInfo{"
        const val PACKAGE_LEVEL_KEY = ""
    }
}
