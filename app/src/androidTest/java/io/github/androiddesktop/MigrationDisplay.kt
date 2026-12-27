package io.github.androiddesktop

import android.app.ActivityOptions
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry

/** Optional private display for 1024 × 640 dp windows on a phone. Does not mirror the device. */
internal fun withMigrationWindow(checkPanel: (ActivityScenario<MainActivity>) -> Unit) {
    if (Build.VERSION.SDK_INT < 26 || InstrumentationRegistry.getArguments().getString("privatePanel") != "true") {
        ActivityScenario.launch(MainActivity::class.java).use(checkPanel)
        return
    }
    val app = InstrumentationRegistry.getInstrumentation().targetContext
    val manager = requireNotNull(app.getSystemService(DisplayManager::class.java))
    ImageReader.newInstance(1536, 960, PixelFormat.RGBA_8888, 3).use { reader ->
        reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
        val output = requireNotNull(manager.createVirtualDisplay("Androiddesktop UI", 1536, 960, 240,
            reader.surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY))
        try {
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(output.display.displayId)
            ActivityScenario.launch(MainActivity::class.java, options.toBundle()).use { host ->
                host.onActivity { check(it.window.decorView.display?.displayId == output.display.displayId) }
                checkPanel(host)
            }
        } finally {
            output.release()
            reader.setOnImageAvailableListener(null, null)
        }
    }
}

internal val ViewGroup.descendants: Sequence<View>
    get() = sequence {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            yield(child)
            if (child is ViewGroup) yieldAll(child.descendants)
        }
    }
