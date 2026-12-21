package io.github.androiddesktop

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.drawable.AdaptiveIconDrawable
import android.net.Uri
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LauncherAppRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun installedThemeSelectionAndFallback() {
        val pkg = InstrumentationRegistry.getInstrumentation().context.packageName
        val themes = IconThemeCatalog.installed(context)
        assertEquals(1, themes.count { it.packageName == pkg })
        val options = IconThemeCatalog.options(context, themes, "fixture.missing.pack")
        assertEquals("", options[0].packageName)
        assertEquals("fixture.missing.pack", options[1].packageName)
        val theme = InstalledIconPack(context, pkg)
        assertEquals(2, theme.mappedPackages)
        assertEquals(null, theme.load("not.in.the.pack"))
        assertEquals(null, InstalledIconPack(context, "fixture.missing.pack").load("com.android.settings"))
        val target = DesktopApp("Settings", "com.android.settings", "", "")
        val root = File(context.cacheDir, "icon-theme-${System.nanoTime()}").apply { check(mkdirs()) }
        val repository = repository(root)
        val cache = java.util.concurrent.ConcurrentHashMap<String, android.graphics.drawable.Drawable>()
        val loader = LauncherIconPreloader(repository, cache, {})
        fun center(drawable: android.graphics.drawable.Drawable?): Int {
            val bitmap = android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888)
            requireNotNull(drawable).apply {
                setBounds(0, 0, 48, 48)
                draw(android.graphics.Canvas(bitmap))
            }
            return bitmap.getPixel(24, 24)
        }
        try {
            assertNotNull(loader.loadBlocking(target))
            val original = center(repository.loadCachedIcon(target.packageName, allowSystemFallback = false))
            val system = iconFile(root, target.packageName)
            assertTrue(system.isFile)
            val modified = system.lastModified()
            loader.selectTheme(pkg)
            loader.prepareCachedOnly(listOf(target))
            assertTrue(cache.isEmpty())
            val themed = center(loader.loadBlocking(target))
            assertEquals(0xff087f74.toInt(), themed)
            assertTrue(themed != original)
            assertEquals(modified, system.lastModified())
            loader.selectTheme("fixture.missing.pack")
            assertEquals(original, center(loader.loadBlocking(target)))
            loader.selectTheme("")
            assertEquals(original, center(loader.loadBlocking(target)))
        } finally {
            loader.dispose()
        }
    }

    @Test
    fun iconThemeRejectsInFlightOldResult() {
        val app = DesktopApp("Profile", "fixture.other.profile", "", "", android.os.Process.myUid() / 100_000 + 1)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cache = java.util.concurrent.ConcurrentHashMap<String, android.graphics.drawable.Drawable>()
        val loader = LauncherIconPreloader(LauncherAppRepository(context), cache, {}, loadProfileIcon = {
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            android.graphics.drawable.ColorDrawable(android.graphics.Color.RED)
        })
        val worker = Executors.newSingleThreadExecutor()
        try {
            val pending = worker.submit<android.graphics.drawable.Drawable?> { loader.loadBlocking(app) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            loader.selectTheme(InstrumentationRegistry.getInstrumentation().context.packageName)
            release.countDown()
            assertEquals(null, pending.get(5, TimeUnit.SECONDS))
            assertFalse(cache.containsKey(app.instanceKey))
            assertNotNull(loader.loadBlocking(app))
        } finally {
            release.countDown()
            loader.dispose()
            worker.shutdownNow()
        }
    }

    @Test
    fun packageRefreshKeepsTheLauncherActivityLabelUsedByReconcile() {
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val fixturePackage = testContext.packageName
        val root = File(context.cacheDir, "launcher-activity-label-${System.nanoTime()}")
        check(!root.exists() && root.mkdirs())
        try {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(fixturePackage)
            @Suppress("DEPRECATION")
            val fixture = pm.queryIntentActivities(intent, 0).first()
            val expectedLabel = fixture.loadLabel(pm).toString()
            val applicationLabel = fixture.activityInfo.applicationInfo.loadLabel(pm).toString()
            assertEquals("File drop test fixture", expectedLabel)
            assertTrue("The fixture must distinguish Activity and application labels", expectedLabel != applicationLabel)

            val repository = repository(root)
            val reconciled = requireNotNull(repository.reconcileAll(emptyMap()).records[fixturePackage])
            val refreshed = requireNotNull(repository.resolvePackage(fixturePackage))
            assertEquals(expectedLabel, reconciled.label)
            assertEquals("A package update must keep the same launcher label", reconciled, refreshed)
        } finally {
            val verified = root.canonicalFile
            check(verified.name.startsWith("launcher-activity-label-") && verified.parentFile == context.cacheDir.canonicalFile)
            check(verified.isDirectory && verified.deleteRecursively())
        }
    }

    @Test
    fun reconcileKeepsCustomIconOverrideWithoutTouchingSystemCache() {
        val root = testRoot("custom-icon")
        val repository = repository(root)
        val launchable = launchablePackage()
        val previous = repository.iconOverride(launchable)
        val custom = Uri.parse("content://io.github.androiddesktop.test/launcher-custom-icon")
        try {
            repository.setIconOverride(launchable, custom)

            val snapshot = repository.reconcileAll(emptyMap())

            assertTrue("Reconcile must still record the launchable package", snapshot.records.containsKey(launchable))
            assertEquals(custom.toString(), repository.iconOverride(launchable))
            assertFalse("A custom icon must skip the generated system cache", iconFile(root, launchable).exists())
        } finally {
            val restored = previous.takeIf { it.isNotBlank() }?.let(Uri::parse)
            repository.setIconOverride(launchable, restored)
            root.deleteRecursively()
        }
    }

    @Test
    fun concurrentRepositoryInstancesPersistOneCompleteSnapshot() {
        val root = testRoot("snapshot-race")
        val repositories = List(WRITERS) { repository(root) }
        val snapshots = List(WRITERS) { writer ->
            (0 until RECORDS_PER_WRITER).associate { index ->
                val packageName = "fixture.writer$writer.record$index"
                packageName to LauncherAppRepository.Record(packageName, "Writer $writer record $index", writer * 1_000L + index)
            }
        }
        try {
            runConcurrently(WRITERS) { writer ->
                repeat(WRITE_ROUNDS) {
                    repositories[writer].persistRecords(snapshots[writer].values)
                }
            }

            val loaded = repositories.first().loadCached()
            assertEquals(RECORDS_PER_WRITER, loaded.records.size)
            assertTrue("The snapshot must contain one complete concurrent writer", snapshots.any { it == loaded.records })
            assertFalse(File(root, "apps-v2.json.new").exists())
            assertFalse(File(root, "apps-v2.json.tmp").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun concurrentRepositoryInstancesPersistDecodableIcon() {
        val root = testRoot("icon-race")
        val repositories = List(WRITERS) { repository(root) }
        val previous = repositories.first().iconOverride(context.packageName)
        try {
            repositories.first().setIconOverride(context.packageName, null)
            val source = context.packageManager.getApplicationIcon(context.packageName)
            assertFalse(
                "The test app must expose an ordinary icon for refreshSystemIcon",
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && source is AdaptiveIconDrawable,
            )

            runConcurrently(WRITERS) { writer ->
                repeat(WRITE_ROUNDS) {
                    repositories[writer].refreshSystemIcon(context.packageName)
                }
            }

            val icon = iconFile(root, context.packageName)
            assertTrue("The icon cache must exist", icon.isFile)
            val decoded = BitmapFactory.decodeFile(icon.absolutePath)
            assertNotNull("The concurrently written icon must decode", decoded)
            assertEquals(144, decoded!!.width)
            assertEquals(144, decoded.height)
            decoded.recycle()
            assertFalse(File(icon.parentFile, "${icon.name}.new").exists())
            assertFalse(File(icon.parentFile, "${icon.name}.tmp").exists())
        } finally {
            val restored = previous.takeIf { it.isNotBlank() }?.let(Uri::parse)
            repositories.first().setIconOverride(context.packageName, restored)
            root.deleteRecursively()
        }
    }

    private fun repository(root: File) = LauncherAppRepository(
        context,
        File(root, "apps-v2.json"),
        File(root, "icons-v2"),
    )

    private fun iconFile(root: File, packageName: String) = File(File(root, "icons-v2"), "$packageName.png")

    private fun launchablePackage(): String {
        @Suppress("DEPRECATION")
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return requireNotNull(
            context.packageManager.queryIntentActivities(intent, 0)
                .mapNotNull { it.activityInfo?.applicationInfo?.packageName }
                .firstOrNull { it != context.packageName },
        ) { "The test needs at least one launchable package" }
    }

    private fun testRoot(name: String): File =
        File(context.cacheDir, "launcher-repository-$name-${System.nanoTime()}").apply {
            deleteRecursively()
            check(mkdirs()) { "Unable to create test directory" }
        }

    private fun runConcurrently(writers: Int, write: (Int) -> Unit) {
        val executor = Executors.newFixedThreadPool(writers)
        val start = CountDownLatch(1)
        try {
            val futures = List(writers) { writer ->
                executor.submit {
                    start.await()
                    write(writer)
                }
            }
            start.countDown()
            futures.forEach { it.get(60, TimeUnit.SECONDS) }
        } finally {
            start.countDown()
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    private companion object {
        const val WRITERS = 6
        const val WRITE_ROUNDS = 40
        const val RECORDS_PER_WRITER = 24
    }
}
