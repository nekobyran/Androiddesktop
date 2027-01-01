package io.github.androiddesktop

import android.graphics.drawable.Drawable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 启动器图标并发预取（需求 04）。
 *
 * 职责：在后台固定线程池里并行把全部应用的图标预取并落盘（通过 [LauncherAppRepository]
 * 的磁盘缓存），启动时先用缓存秒开，后台刷新时才有新图标进来。所有结果写入共享
 * [cache]，UI 侧命中缓存后只需一次 notifyDataSetChanged。
 *
 * 设计取舍：并发数固定（默认 4），避免一次性拉起几十个线程抢 PackageManager 服务
 * （旧实现的卡顿来源之一）；已完成/在途的 key 用集合去重，防止同包重复解码。
 */
class LauncherIconPreloader(
    private val repository: LauncherAppRepository,
    private val cache: ConcurrentHashMap<String, Drawable>,
    /** 单图标进入缓存后的回调（应切主线程并做合并刷新）。 */
    private val onIconLoaded: () -> Unit,
    threadCount: Int = 4,
    private val loadProfileIcon: (DesktopApp) -> Drawable? = { null },
    initialTheme: String = "",
) {
    private val workers: ExecutorService = Executors.newFixedThreadPool(threadCount.coerceIn(1, 6)) { runnable ->
        Thread(runnable, "AndroiddesktopIconPreload").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val lock = Any()
    private val generations = mutableMapOf<String, Int>()
    private val inFlight = mutableSetOf<Pair<String, Long>>()
    private var theme = repository.iconPack(initialTheme)
    private var themeEpoch = 0L
    private val changed = mutableSetOf<String>()
    private val loadedCount = AtomicInteger(0)
    @Volatile private var disposed = false

    fun cacheKey(app: DesktopApp): String = app.instanceKey

    private fun generation(key: String) = (themeEpoch shl 32) or ((generations[key] ?: 0).toLong() and 0xffffffffL)

    internal fun selectTheme(packageName: String, reload: Boolean = false) = synchronized(lock) {
        if (!reload && theme?.packageName.orEmpty() == packageName) return@synchronized
        theme = repository.iconPack(packageName)
        themeEpoch++
        changed.addAll(cache.keys)
        cache.clear()
        generations.clear()
    }

    internal fun takeChanges(): Set<String> = synchronized(lock) {
        changed.toSet().also { changed.clear() }
    }

    internal fun publishShortcut(key: String, drawable: Drawable): Unit = synchronized(lock) {
        cache[key] = drawable
        changed += key
    }

    fun invalidatePackages(packages: Collection<String>, userId: Int = android.os.Process.myUid() / 100_000) =
        invalidate(packages.map { DesktopCoreNative.desktopAppIdentity(it, userId) })

    /** 使变更包的旧加载任务失效；新任务可立即并行读取更新后的磁盘图标。 */
    fun invalidate(keys: Collection<String>) = synchronized(lock) {
        keys.forEach { key ->
            generations[key] = (generations[key] ?: 0) + 1
            changed.add(key)
            cache.remove(key)
        }
    }

    /**
     * Fill the visible launch pad from committed disk icons only.
     * This runs on a worker before the first cached snapshot is published, so it must not
     * fall back to PackageManager for missing entries.
     */
    fun prepareCachedOnly(apps: List<DesktopApp>) {
        if (disposed) return
        val currentUserId = android.os.Process.myUid() / 100_000
        apps.forEach { app ->
            if (app.packageName.isBlank() || app.userId != currentUserId) return@forEach
            val key = cacheKey(app)
            val stamp = synchronized(lock) {
                if (disposed || theme != null) return
                if (cache.containsKey(key)) null else generation(key)
            } ?: return@forEach
            val resolved = runCatching {
                repository.loadCachedIcon(app.packageName, allowSystemFallback = false)
            }.getOrNull() ?: return@forEach
            val inserted = synchronized(lock) {
                if (disposed || generation(key) != stamp || cache.containsKey(key)) {
                    false
                } else {
                    cache[key] = resolved
                    changed.add(key)
                    true
                }
            }
            if (inserted) loadedCount.incrementAndGet()
        }
    }

    /** 同步载入一个图标（阻塞）；命中缓存直接返回。 */
    fun loadBlocking(app: DesktopApp): Drawable? {
        if (app.packageName.startsWith("io.github.androiddesktop.internal.")) return null
        val key = cacheKey(app)
        val (stamp, selected) = synchronized(lock) {
            if (disposed) return null
            cache[key]?.let { return it }
            val current = generation(key)
            if (!inFlight.add(key to current)) return null
            current to theme
        }
        try {
            // Cache misses fall back to a system read inside loadCachedIcon. A failed prefetch
            // must not enter the explicit refresh/reconcile epoch path.
            val resolved = runCatching {
                if (app.userId == android.os.Process.myUid() / 100_000) repository.loadLauncherIcon(app.packageName, true, selected)
                else loadProfileIcon(app) ?: repository.loadCachedIcon(app.packageName, allowSystemFallback = false)
            }.onFailure { android.util.Log.w("AndroiddesktopLauncher", "Icon load failed for $key", it) }
                .getOrNull() ?: return null
            synchronized(lock) {
                if (disposed || generation(key) != stamp) return null
                cache[key] = resolved
                changed.add(key)
            }
            loadedCount.incrementAndGet()
            onIconLoaded()
            return resolved
        } finally {
            synchronized(lock) { inFlight.remove(key to stamp) }
        }
    }

    /**
     * 并发预取整份应用列表的图标。启动时调用：先用磁盘缓存铺满首屏，
     * 剩余的包在后台并行补齐。
     */
    fun preloadAll(apps: List<DesktopApp>) {
        if (disposed) return
        apps.asSequence()
            .filter { it.packageName.isNotBlank() }
            .filter { !cache.containsKey(cacheKey(it)) }
            .forEach { app ->
                workers.execute {
                    if (!disposed) loadBlocking(app)
                }
            }
    }

    fun loadedTotal(): Int = loadedCount.get()

    fun dispose() {
        disposed = true
        workers.shutdownNow()
        synchronized(lock) { inFlight.clear() }
    }
}
