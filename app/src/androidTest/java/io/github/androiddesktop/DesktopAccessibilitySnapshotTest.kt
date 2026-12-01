package io.github.androiddesktop

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DesktopAccessibilitySnapshotTest {
    @Suppress("DEPRECATION")
    @Test fun passwordContentIsOmittedWhileOrdinaryContentAndBoundsRemainAvailable() {
        val secret = AccessibilityNodeInfo.obtain().apply {
            isPassword = true
            text = "private test value"
            contentDescription = "private test description"
        }
        val ordinary = AccessibilityNodeInfo.obtain().apply {
            text = "visible label"
            contentDescription = "visible description"
            setBoundsInScreen(Rect(10, 20, 110, 120))
        }
        try {
            val nodes = JSONArray()
            EmbeddedAccessibilitySnapshot.appendNode(secret, -1, 7, nodes)
            EmbeddedAccessibilitySnapshot.appendNode(ordinary, -1, 7, nodes)
            assertTrue(nodes.getJSONObject(0).getBoolean("password"))
            assertFalse(nodes.getJSONObject(0).has("text"))
            assertFalse(nodes.getJSONObject(0).has("description"))
            val visible = nodes.getJSONObject(1)
            assertEquals("visible label", visible.getString("text"))
            assertEquals("visible description", visible.getString("description"))
            assertEquals(10, visible.getJSONObject("bounds").getInt("left"))
            assertEquals(7, visible.getInt("window_id"))
        } finally {
            secret.recycle()
            ordinary.recycle()
        }
    }
}
