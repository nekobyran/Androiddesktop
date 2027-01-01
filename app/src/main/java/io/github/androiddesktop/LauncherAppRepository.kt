package io.github.androiddesktop

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.util.AtomicFile

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Durable launcher metadata/icon cache and Android PackageManager adapter.
 * Expensive methods are synchronous by design and must be called from the launcher's bounded executor.
 */
class LauncherAppRepository internal constructor(
    private val context: Context,
    private val snapshotFile: File,
    private val iconDir: File,
) {
    constructor(context: Context) : this(
        context,
        File(context.filesDir, "launcher/apps-v2.json"),
        File(context.filesDir, "launcher/icons-v2"),
    )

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
    private val overrides = context.getSharedPreferences("androiddesktop.launcher.overrides.v1", Context.MODE_PRIVATE)
    @Volatile private var cloneAppsCache: List<DesktopApp>? = null
    private val iconEpochs = HashMap<String, Long>()

    @Synchronized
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
        val bytes = withStorageLock {
            runCatching { AtomicFile(snapshotFile).readFully() }.getOrNull()
        } ?: return Snapshot(emptyList(), emptyMap())
        val normalized = runCatching {
            DesktopCoreNative.launcherSnapshotNormalize(String(bytes, Charsets.UTF_8))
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
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val resolved = pm.queryIntentActivities(intent, 0)
        val records = LinkedHashMap<String, Record>(resolved.size)
        for (info in resolved) {
            val record = launcherRecord(info) ?: continue
            val packageName = record.packageName
            if (records.containsKey(packageName)) continue
            records[packageName] = record
                        val previousRecord = previous[packageName]
            if (DesktopCoreNative.launcherIconNeedsRefresh(
                    hadPrevious = previousRecord != null,
                    previousModifiedMs = previousRecord?.sourceModifiedMs ?: 0L,
                    currentModifiedMs = record.sourceModifiedMs,
                    cachedIconExists = iconExists(packageName),
                )) {
                refreshSystemIcon(packageName)
            }
        }
        val removed = previous.keys - records.keys
        removed.forEach { packageName ->
            // An installed app may temporarily lose or disable its launcher activity.
            // Drop it from the visible snapshot without treating that as an uninstall.
            @Suppress("DEPRECATION")
            val installed = try {
                pm.getApplicationInfo(packageName, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
            if (!installed) removePackage(packageName)
        }
        persistSnapshot(records.values)
        return Snapshot(records.values.map { it.toDesktopApp() }.sortedBy { it.label.lowercase() }, records)
    }

    fun resolvePackage(packageName: String): Record? {
        if (packageName.isBlank() || packageName == context.packageName) return null
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
        @Suppress("DEPRECATION")
        val info = pm.queryIntentActivities(intent, 0).firstOrNull {
            it.activityInfo?.applicationInfo?.packageName == packageName
        } ?: return null
        return launcherRecord(info)
    }

    private fun launcherRecord(info: ResolveInfo): Record? {
        val applicationInfo = info.activityInfo?.applicationInfo ?: return null
        val packageName = applicationInfo.packageName?.trim().orEmpty()
        if (packageName.isBlank() || packageName == context.packageName) return null
        val label = runCatching { info.loadLabel(pm).toString().trim() }
            .getOrNull().orEmpty().ifBlank { packageName.substringAfterLast('.') }
        val modified = applicationInfo.sourceDir?.let { File(it).lastModified() } ?: 0L
        return Record(packageName, label, modified)
    }

    fun persistRecords(records: Collection<Record>) {
        persistSnapshot(records)
    }

    internal fun iconPack(name: String) = name.takeIf { it.isNotBlank() }?.let {
        InstalledIconPack(context.applicationContext, it)
    }

    fun loadCachedIcon(packageName: String, allowSystemFallback: Boolean = true): Drawable? =
        loadLauncherIcon(packageName, allowSystemFallback, null)

    internal fun loadLauncherIcon(packageName: String, allowSystemFallback: Boolean, theme: InstalledIconPack?): Drawable? {
        val overrideUri = iconOverride(packageName)
        if (overrideUri.isNotBlank()) {
            decodeUriDrawable(Uri.parse(overrideUri))?.let { return it }
        }
        // The system cache must stay independent of a removable icon pack.
        theme?.load(packageName)?.let { return it }
        // 先读磁盘缓存：启动时绝大多数图标应直接命中缓存、零 PackageManager 调用，
        // 这是「每次启动都慢」的根因修复——旧实现每次都先 getApplicationIcon，自适应图标
        // 还永不落盘，于是每次启动都要为每个应用重新向系统取图标。
        val epoch = withStorageLock { iconEpochs[packageName] ?: 0L }
        val bytes = readAtomicIconBytes(iconFile(packageName))
        // Decode outside STORAGE_LOCK so cached launch icons do not run globally serial.
        val bitmap = bytes?.let { encoded ->
            runCatching { BitmapFactory.decodeByteArray(encoded, 0, encoded.size) }.getOrNull()
        }
        if (bitmap != null) return BitmapDrawable(context.resources, bitmap)
        if (!allowSystemFallback) return null
        // 缓存缺失时才问系统，并立刻落盘，供下次启动秒开。
        val liveIcon = runCatching { pm.getApplicationIcon(packageName) }.getOrNull() ?: return null
        runCatching { persistDrawable(packageName, liveIcon, epoch) }
        return liveIcon
    }

    fun refreshSystemIcon(packageName: String): Drawable? {
        val epoch = withStorageLock {
            val next = bumpIconEpochLocked(packageName)
            // An explicit refresh must never leave the previous committed icon visible as the
            // current version when PackageManager cannot produce a replacement.
            AtomicFile(iconFile(packageName)).delete()
            next
        }
        val icon = runCatching { pm.getApplicationIcon(packageName) }.getOrNull() ?: return null
        // 自适应图标同样可以画到 Bitmap：把它当普通图标一起落盘，避免它们永远没有磁盘缓存、
        // 每次启动都得重新问系统（这正是部分图标加载慢/偶发失败的原因之一）。
        runCatching { persistDrawable(packageName, icon, epoch) }
        val overrideUri = iconOverride(packageName)
        return if (overrideUri.isNotBlank()) decodeUriDrawable(Uri.parse(overrideUri)) ?: icon else icon
    }

    fun setLabelOverride(packageName: String, label: String) {
        val key = labelKey(packageName)
        val clean = label.trim()
        if (clean.isBlank()) overrides.edit().remove(key).apply() else overrides.edit().putString(key, clean).apply()
    }

    fun labelOverride(packageName: String): String = overrides.getString(labelKey(packageName), "").orEmpty().trim()

    fun setIconOverride(packageName: String, uri: Uri?) {
        val key = iconKey(packageName)
        if (uri == null) {
            overrides.edit().remove(key).apply()
            deleteIconOverride(packageName)
        } else if (uri.scheme == "file") {
            val drawable = decodeUriDrawable(uri) ?: throw java.io.IOException("无法解码应用图标")
            writeAtomically(overrideIconFile(packageName), encodeDrawable(drawable))
            val persisted = Uri.fromFile(overrideIconFile(packageName)).toString()
            if (!overrides.edit().putString(key, persisted).commit()) {
                throw java.io.IOException("无法保存应用图标配置")
            }
        } else {
            overrides.edit().putString(key, uri.toString()).apply()
        }
    }

    fun iconOverride(packageName: String): String = overrides.getString(iconKey(packageName), "").orEmpty().trim()

    fun clearOverrides(packageName: String) {
        overrides.edit().remove(labelKey(packageName)).remove(iconKey(packageName)).apply()
        deleteIconOverride(packageName)
    }

    @Synchronized
    fun removePackage(packageName: String) {
        // Clones have separate identities but share the installed APK and its icon.
        // Removing the current user's copy must not erase an icon still used by a clone.
        if (cloneApps().any { it.packageName == packageName }) {
            overrides.edit().remove(labelKey(packageName)).apply()
        } else {
            deleteIcon(packageName)
            clearOverrides(packageName)
        }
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
        var state = "[]"
        records.forEach { record ->
            state = DesktopCoreNative.launcherSnapshotAdd(
                stateJson = state,
                packageName = record.packageName,
                label = record.label,
                sourceModifiedMs = record.sourceModifiedMs,
            )
        }
        writeAtomically(snapshotFile, state.toByteArray(Charsets.UTF_8))
    }

    private fun encodeDrawable(drawable: Drawable): ByteArray {
        val size = 144
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val oldBounds = Rect(drawable.bounds)
        return try {
            val canvas = Canvas(bitmap)
            if (Build.VERSION.SDK_INT >= 26 && drawable is android.graphics.drawable.AdaptiveIconDrawable) {
                val bleed = size / 4
                drawable.setBounds(0, 0, size, size)
                listOfNotNull(drawable.background, drawable.foreground).forEach { layer ->
                    layer.setBounds(-bleed, -bleed, size + bleed, size + bleed)
                    layer.draw(canvas)
                }
            } else {
                drawable.setBounds(0, 0, size, size)
                drawable.draw(canvas)
            }
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 92, output)) { "Unable to encode launcher icon" }
                output.toByteArray()
            }
        } finally {
            drawable.bounds = oldBounds
            bitmap.recycle()
        }
    }

    private fun persistDrawable(packageName: String, drawable: Drawable, epoch: Long) {
        val bytes = encodeDrawable(drawable)
        withStorageLock {
            if ((iconEpochs[packageName] ?: 0L) != epoch) return@withStorageLock
            writeAtomicallyLocked(iconFile(packageName), bytes)
        }
    }

    private fun readAtomicIconBytes(file: File): ByteArray? = withStorageLock {
        // AtomicFile reads the committed base file and restores its backup when needed.
        // It never treats a half-written ".new" file as a valid icon.
        runCatching { AtomicFile(file).readFully() }.getOrNull()
    }

    private fun decodeUriDrawable(uri: Uri): Drawable? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeDrawable(source) { decoder, _, _ ->
                // The override is rasterized by a software Canvas before it is cached.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            context.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input)?.let { BitmapDrawable(context.resources, it) }
            }
        }
    }.getOrNull()

    private fun iconExists(packageName: String): Boolean {
        val file = iconFile(packageName)
        return withStorageLock { file.isFile }
    }

    private fun deleteIcon(packageName: String) {
        withStorageLock {
            bumpIconEpochLocked(packageName)
            AtomicFile(iconFile(packageName)).delete()
        }
    }

    private fun deleteIconOverride(packageName: String) {
        withStorageLock { AtomicFile(overrideIconFile(packageName)).delete() }
    }

    private fun writeAtomically(destination: File, bytes: ByteArray) {
        withStorageLock { writeAtomicallyLocked(destination, bytes) }
    }

    private fun writeAtomicallyLocked(destination: File, bytes: ByteArray) {
        destination.parentFile?.mkdirs()
        val atomicFile = AtomicFile(destination)
        val output = atomicFile.startWrite()
        try {
            output.write(bytes)
            output.flush()
            atomicFile.finishWrite(output)
        } catch (error: Throwable) {
            atomicFile.failWrite(output)
            throw error
        }
    }

    private fun bumpIconEpochLocked(packageName: String): Long {
        val next = (iconEpochs[packageName] ?: 0L) + 1L
        iconEpochs[packageName] = next
        return next
    }

    private fun <T> withStorageLock(block: () -> T): T = STORAGE_LOCK.withLock(block)

    private fun iconFile(packageName: String): File = File(iconDir, "$packageName.unmasked.png")
    private fun overrideIconFile(packageName: String): File =
        File(iconDir.parentFile, "icon-overrides/$packageName.png")
    private fun labelKey(packageName: String) = "label:$packageName"
    private fun iconKey(packageName: String) = "icon:$packageName"

    private companion object {
        val STORAGE_LOCK = ReentrantLock()
    }
}
