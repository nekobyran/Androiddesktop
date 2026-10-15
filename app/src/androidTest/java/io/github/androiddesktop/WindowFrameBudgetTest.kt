package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.widget.ImageView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WindowFrameBudgetTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    @Test fun evictionClearsEveryPublishedViewWithoutRecyclingDisplayedBitmap() = instrumentation.runOnMainSync {
        val store = WindowFrameStore(400)
        val first = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        val left = ImageView(instrumentation.targetContext)
        val right = ImageView(instrumentation.targetContext)
        val empty = View(instrumentation.targetContext)
        store.put("a", first); store.bind("a", left, empty); store.bind("a", right)
        assertEquals(View.GONE, empty.visibility)
        assertSame(first, (left.drawable as BitmapDrawable).bitmap)
        assertSame(first, (right.drawable as BitmapDrawable).bitmap)
        store.put("b", Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888))
        assertNull(left.drawable); assertNull(right.drawable)
        assertEquals(View.VISIBLE, empty.visibility)
        assertEquals(View.GONE, left.visibility)
        assertFalse(first.isRecycled)
        assertEquals(400, store.byteCount())
        store.clear()
        assertEquals(0, store.byteCount())
    }
    @Test fun rebindingCannotBeOverwrittenByThePreviousIdentity() = instrumentation.runOnMainSync {
        val store = WindowFrameStore(800)
        val view = ImageView(instrumentation.targetContext)
        store.bind("old", view)
        store.bind("new", view)
        val current = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        store.put("new", current)
        store.put("old", Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888))
        assertSame(current, (view.drawable as BitmapDrawable).bitmap)
        store.dropBinding(view)
        assertNull(view.drawable)
        store.put("new", Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888))
        assertNull(view.drawable)
        store.clear()
    }
    @Test fun oversizedFrameCannotRemainPinnedByAView() = instrumentation.runOnMainSync {
        val store = WindowFrameStore(400)
        val view = ImageView(instrumentation.targetContext)
        store.bind("large", view)
        store.put("large", Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888))
        assertNull(view.drawable)
        assertEquals(0, store.byteCount())
        assertEquals(0, store.frameCount())
        store.clear()
    }
    @Test fun realPreviewIsScaledAndRoundedWithTransparentCorners() = instrumentation.runOnMainSync {
        val source = View(instrumentation.targetContext).apply {
            setBackgroundColor(Color.RED)
            layout(0, 0, 1920, 1080)
        }
        val target = ImageView(instrumentation.targetContext)
        assertTrue(NiriWindowMotion.bindWindowPreview(source, target))
        val frame = (target.drawable as BitmapDrawable).bitmap
        assertEquals(640, frame.width)
        assertEquals(360, frame.height)
        assertEquals(0, Color.alpha(frame.getPixel(0, 0)))
        assertEquals(Color.RED, frame.getPixel(320, 180))
        NiriWindowMotion.clearPreviews()
        assertNull(target.drawable)
        assertFalse(frame.isRecycled)
    }
}
