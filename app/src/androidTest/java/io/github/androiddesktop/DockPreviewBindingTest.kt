package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.widget.ImageView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DockPreviewBindingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun evictedAndClearedFramesRestoreEachWindowsIcon() = instrumentation.runOnMainSync {
        val context = instrumentation.targetContext
        val store = WindowFrameStore(400)
        val firstIcon = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val secondIcon = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val first = ImageView(context)
        val second = ImageView(context)
        val firstFrame = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        val secondFrame = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)

        store.bind("first", first, fallback = WindowFrameStore.IconFallback(firstIcon, 6))
        store.bind("second", second, fallback = WindowFrameStore.IconFallback(secondIcon, 6))
        store.put("first", firstFrame)
        assertSame(firstFrame, (first.drawable as BitmapDrawable).bitmap)
        assertEquals(ImageView.ScaleType.CENTER_CROP, first.scaleType)
        assertEquals(0, first.paddingLeft)

        store.put("second", secondFrame)
        assertSame(firstIcon, (first.drawable as BitmapDrawable).bitmap)
        assertEquals(ImageView.ScaleType.FIT_CENTER, first.scaleType)
        assertEquals(6, first.paddingLeft)
        assertSame(secondFrame, (second.drawable as BitmapDrawable).bitmap)

        store.clear()
        assertSame(firstIcon, (first.drawable as BitmapDrawable).bitmap)
        assertSame(secondIcon, (second.drawable as BitmapDrawable).bitmap)
        assertEquals(ImageView.ScaleType.FIT_CENTER, second.scaleType)
        assertEquals(6, second.paddingLeft)
    }

    @Test fun separateWindowsWithTheSameTagKeepTheirOwnFrames() = instrumentation.runOnMainSync {
        val context = instrumentation.targetContext
        fun window(color: Int) = View(context).apply {
            tag = 12
            setBackgroundColor(color)
            layout(0, 0, 100, 100)
        }
        val red = window(Color.RED)
        val green = window(Color.GREEN)
        val redTarget = ImageView(context)
        val greenTarget = ImageView(context)

        assertTrue(NiriWindowMotion.bindWindowPreview(red, redTarget))
        assertTrue(NiriWindowMotion.bindWindowPreview(green, greenTarget))
        assertEquals(Color.RED, (redTarget.drawable as BitmapDrawable).bitmap.getPixel(50, 50))
        assertEquals(Color.GREEN, (greenTarget.drawable as BitmapDrawable).bitmap.getPixel(50, 50))
        NiriWindowMotion.unbindPreview(redTarget)
        NiriWindowMotion.unbindPreview(greenTarget)
        NiriWindowMotion.discardSnapshot(red)
        NiriWindowMotion.discardSnapshot(green)
    }

    @Test fun unconfirmedEmbeddedWindowUsesItsIconAfterHoveringAnotherWindow() = instrumentation.runOnMainSync {
        val context = instrumentation.targetContext
        val packageName = "io.github.androiddesktop.dock.fixture"
        val identity = DesktopCoreNative.desktopAppIdentity(packageName, android.os.Process.myUid() / 100_000)
        val siblingFrame = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        WindowFrameCache.session(identity).put(siblingFrame)
        val first = View(context).apply {
            setBackgroundColor(Color.RED)
            layout(0, 0, 100, 100)
        }
        val second = EmbeddedAppSurfaceView(context, packageName, onState = {}).apply {
            val spec = View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY)
            measure(spec, spec)
            layout(0, 0, 100, 100)
        }
        val target = ImageView(context)
        val icon = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.YELLOW) }
        try {
            NiriWindowMotion.captureHoverPreview(first, target, icon, 6) { true }
            assertEquals(Color.RED, (target.drawable as BitmapDrawable).bitmap.getPixel(50, 50))
            NiriWindowMotion.captureHoverPreview(second, target, icon, 6) { true }
            assertSame(icon, (target.drawable as BitmapDrawable).bitmap)
            assertEquals(ImageView.ScaleType.FIT_CENTER, target.scaleType)
            assertEquals(6, target.paddingLeft)

            NiriWindowMotion.captureHoverPreview(first, target, icon, 6) { true }
            first.setBackgroundColor(Color.GREEN)
            NiriWindowMotion.captureHoverPreview(first, target, icon, 6) { true }
            assertEquals(Color.GREEN, (target.drawable as BitmapDrawable).bitmap.getPixel(50, 50))
        } finally {
            NiriWindowMotion.unbindPreview(target)
            NiriWindowMotion.discardSnapshot(first)
            NiriWindowMotion.discardSnapshot(second)
            second.releaseSession()
            WindowFrameCache.clear()
        }
    }
}
