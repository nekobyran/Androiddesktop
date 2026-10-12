package io.github.androiddesktop

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build

import java.io.File

/**
 * Durable launcher metadata/icon cache and Android PackageManager adapter.
 * Expensive methods are synchronous by design and must be called from the launcher's bounded executor.
 */
class LauncherAppRepository(private val context: Context) {
    data class Record(
        val packageName: String,
        val label: String,
        val sourceModifiedMs: Long,
    )

    data class Snapshot(
        val apps: List<DesktopApp>,
        val records: Map<String, Record>,
    )

    private val pm: PackageManager = context.packageManager
    private val snapshotFile = File(context.filesDir, "launcher/apps-v2.json")
    private val iconDir = File(context.filesDir, "launcher/icons-v2")
    private val overrides = context.getSharedPreferences("androiddesktop.launcher.overrides.v1", Context.MODE_PRIVATE)
    @Volatile private var cloneAppsCache: List<DesktopApp>? = null

    fun cloneApps(): List<DesktopApp> {
        cloneAppsCache?.let { return it }
        val state = overrides.getString("clone_catalog_v1", "[]").orEmpty()
        val packages = DesktopCoreNative.launcherClonePackages(state)
        val labels = DesktopCoreNative.launcherCloneLabels(state)
        val users = DesktopCoreNative.launcherCloneUserIds(state)
        return packages.indices.map { index ->
            DesktopApp(labels[index], packages[index], labels[index].take(1), context.getString(R.string.clone_app_description), users[index])
        }.also { cloneAppsCache = it }
    }

    @Synchronized
    fun saveClone(packageName: String, userId: Int, label: String): DesktopApp {
        val state = overrides.getString("clone_catalog_v1", "[]").orEmpty()
        val updated = DesktopCoreNative.launcherCloneAdd(state, packageName, userId, label)
        if (!overrides.edit().putString("clone_catalog_v1", updated).commit()) throw java.io.IOException("could not save clone catalog")
        cloneAppsCache = null
        return cloneApps().first { it.packageName == packageName && it.userId == userId }
    }

    @Synchronized
    fun reconcileCloneCatalog(state: String) {
        DesktopCoreNative.launcherCloneUserIds(state)
        if (!overrides.edit().putString("clone_catalog_v1", state).commit()) throw java.io.IOException("could not save clone catalog")
        cloneAppsCache = null
        cloneApps()
    }

        fun loadCached(): Snapshot {
        if (!snapshotFile.isFile) return Snapshot(emptyList(), emptyMap())
        val normalized = runCatching {
            DesktopCoreNative.launcherSnapshotNormalize(snapshotFile.readText(Charsets.UTF_8))
        }.getOrNull() ?: return Snapshot(emptyList(), emptyMap())
        val packages = DesktopCoreNative.launcherSnapshotPackages(normalized)
        val labels = DesktopCoreNative.launcherSnapshotLabels(normalized)
        val modified = DesktopCoreNative.launcherSnapshotModified(normalized)
        if (packages.size != labels.size || packages.size != modified.size) {
            return Snapshot(emptyList(), emptyMap())
        }
        val records = LinkedHashMap<String, Record>(packages.size)
        packages.indices.forEach { index ->
            val record = Record(packages[index], labels[index], modified[index])
            records[record.packageName] = record
        }
        return Snapshot(records.values.map { it.toDesktopApp() }.sortedBy { it.label.lowercase() }, records)
    }


    fun reconcileAll(previous: Map<String, Record>): Snapshot {
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val resolved = pm.queryIntentActivities(intent, 0)
        val records = LinkedHashMap<String, Record>(resolved.size)
        for (info in resolved) {
            val applicationInfo = info.activityInfo?.applicationInfo ?: continue
            val packageName = applicationInfo.packageName?.trim().orEmpty()
            if (packageName.isBlank() || packageName == context.packageName) continue
            if (records.containsKey(packageName)) continue
            val rawLabel = runCatching { info.loadLabel(pm).toString().trim() }
                .getOrNull().orEmpty().ifBlank { packageName.substringAfterLast('.') }
            val modified = applicationInfo.sourceDir?.let { File(it).lastModified() } ?: 0L
            val record = Record(packageName, rawLabel, modified)
            records[packageName] = record
                        val previousRecord = previous[packageName]
            if (DesktopCoreNative.launcherIconNeedsRefresh(
                    hadPrevious = previousRecord != null,
                    previousModifiedMs = previousRecord?.sourceModifiedMs ?: 0L,
                    currentModifiedMs = record.sourceModifiedMs,
                    cachedIconExists = iconFile(packageName).isFile,
                )) {
                persistSystemIcon(packageName)
            }
        }
        val removed = previous.keys - records.keys
        removed.forEach { packageName ->
            iconFile(packageName).delete()
            clearOverrides(packageName)
        }
        persistSnapshot(records.values)
        return Snapshot(records.values.map { it.toDesktopApp() }.sortedBy { it.label.lowercase() }, records)
    }

    fun resolvePackage(packageName: String): Record? {
        if (packageName.isBlank() || packageName == context.packageName) return null
        val launchIntent = pm.getLaunchIntentForPackage(packageName) ?: return null
        val applicationInfo = runCatching { pm.getApplicationInfo(packageName, 0) }.getOrNull() ?: return null
        val label = runCatching { applicationInfo.loadLabel(pm).toString().trim() }
            .getOrNull().orEmpty().ifBlank { packageName.substringAfterLast('.') }
        val modified = applicationInfo.sourceDir?.let { File(it).lastModified() } ?: 0L
        if (launchIntent.component == null && launchIntent.resolveActivity(pm) == null) return null
        return Record(packageName, label, modified)
    }

    fun persistRecords(records: Collection<Record>) {
        persistSnapshot(records)
    }

    fun loadCachedIcon(packageName: String): Drawable? {
        val overrideUri = iconOverride(packageName)
        if (overrideUri.isNotBlank()) {
            decodeUriDrawable(Uri.parse(overrideUri))?.let { return it }
        }
        val liveIcon = runCatching { pm.getApplicationIcon(packageName) }.getOrNull()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && liveIcon is AdaptiveIconDrawable) {
            iconFile(packageName).delete()
            return liveIcon
        }
        val file = iconFile(packageName)
        val bitmap = if (file.isFile) BitmapFactory.decodeFile(file.absolutePath) else null
        return bitmap?.let { BitmapDrawable(context.resources, it) }
    }

    fun refreshSystemIcon(packageName: String): Drawable? {
        val overrideUri = iconOverride(packageName)
        if (overrideUri.isNotBlank()) return decodeUriDrawable(Uri.parse(overrideUri))
        val icon = runCatching { pm.getApplicationIcon(packageName) }.getOrNull() ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && icon is AdaptiveIconDrawable) {
            iconFile(packageName).delete()
        } else {
            persistDrawable(icon, iconFile(packageName))
        }
        return icon
    }

    fun setLabelOverride(packageName: String, label: String) {
        val key = labelKey(packageName)
        val clean = label.trim()
        if (clean.isBlank()) overrides.edit().remove(key).apply() else overrides.edit().putString(key, clean).apply()
    }

    fun labelOverride(packageName: String): String = overrides.getString(labelKey(packageName), "").orEmpty().trim()

    fun setIconOverride(packageName: String, uri: Uri?) {
        val key = iconKey(packageName)
        if (uri == null) overrides.edit().remove(key).apply() else overrides.edit().putString(key, uri.toString()).apply()
    }

    fun iconOverride(packageName: String): String = overrides.getString(iconKey(packageName), "").orEmpty().trim()

    fun clearOverrides(packageName: String) {
        overrides.edit().remove(labelKey(packageName)).remove(iconKey(packageName)).apply()
    }

    fun appWithOverrides(record: Record): DesktopApp = record.toDesktopApp()

    private fun Record.toDesktopApp(): DesktopApp {
        val effectiveLabel = labelOverride(packageName).ifBlank { label }
        return DesktopApp(
            label = effectiveLabel,
            packageName = packageName,
            glyph = effectiveLabel.firstOrNull()?.toString() ?: "●",
            description = packageName,
        )
    }

        private fun persistSnapshot(records: Collection<Record>) {
        snapshotFile.parentFile?.mkdirs()
        var state = "[]"
        records.forEach { record ->
            state = DesktopCoreNative.launcherSnapshotAdd(
                stateJson = state,
                packageName = record.packageName,
                label = record.label,
                sourceModifiedMs = record.sourceModifiedMs,
            )
        }
        val tmp = File(snapshotFile.parentFile, "${snapshotFile.name}.tmp")
        tmp.writeText(state, Charsets.UTF_8)
        if (snapshotFile.exists()) snapshotFile.delete()
        check(tmp.renameTo(snapshotFile)) { "Unable to atomically persist launcher snapshot" }
    }


    private fun persistSystemIcon(packageName: String) {
        val icon = runCatching { pm.getApplicationIcon(packageName) }.getOrNull() ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && icon is AdaptiveIconDrawable) {
            iconFile(packageName).delete()
        } else {
            persistDrawable(icon, iconFile(packageName))
        }
    }

    private fun persistDrawable(drawable: Drawable, destination: File) {
        iconDir.mkdirs()
        val size = 144
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val oldBounds = drawable.bounds
        val inset = 8
        drawable.setBounds(inset, inset, size - inset, size - inset)
        drawable.draw(canvas)
        drawable.bounds = oldBounds
        val tmp = File(destination.parentFile, "${destination.name}.tmp")
        tmp.outputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 92, output)) { "Unable to encode launcher icon" }
        }
        bitmap.recycle()
        if (destination.exists()) destination.delete()
        check(tmp.renameTo(destination)) { "Unable to atomically persist launcher icon" }
    }

    private fun decodeUriDrawable(uri: Uri): Drawable? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(context.contentResolver, uri))
        } else {
            context.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input)?.let { BitmapDrawable(context.resources, it) }
            }
        }
    }.getOrNull()

    private fun iconFile(packageName: String): File = File(iconDir, "$packageName.png")
    private fun labelKey(packageName: String) = "label:$packageName"
    private fun iconKey(packageName: String) = "icon:$packageName"
}
