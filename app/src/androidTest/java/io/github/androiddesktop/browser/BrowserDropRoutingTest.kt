package io.github.androiddesktop.browser

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 需求 08：设备上「浏览器类」判定与按包定向路由的证据测试。 */
@RunWith(AndroidJUnit4::class)
class BrowserDropRoutingTest {

    @Test
    fun chromiumClaimsHttpViewAndRoutesByPackage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val claimants = BrowserDropRouting.httpClaimants(context)
        Log.i("BrowserDropRoutingTest", "VIEW/http claimants=" +
            claimants.joinToString { "${it.packageName}/${it.activityName}" })
        assertTrue(
            "至少应有一个第三方浏览器认领 VIEW/http：" + claimants.map { it.packageName },
            claimants.any { it.packageName == "com.android.chromium" },
        )

        val handler = BrowserDropRouting.resolveHandler(context, "com.android.chromium")
        Log.i("BrowserDropRoutingTest", "chromium handler=$handler")
        assertNotNull(handler)
        assertEquals("com.google.android.apps.chrome.IntentDispatcher", handler!!.activityName)
        assertTrue(BrowserDropRouting.isBrowserPackage(context, "com.android.chromium"))

        val intent = BrowserDropRouting.buildViewIntent(
            context, "https://example.com/neko-drop", "com.android.chromium",
        )
        assertNotNull(intent)
        assertEquals("com.android.chromium", intent!!.component?.packageName)
        assertEquals("com.google.android.apps.chrome.IntentDispatcher", intent.component?.className)
        assertEquals("https://example.com/neko-drop", intent.data?.toString())
    }

    /**
     * 设备侧定向投送证据：走的就是标签拖放落点后调用的同一个 [BrowserDropRouting.openInPackage]。
     * 该用例会把 Chrome 带到前台并加载页面，用于截图取证。
     */
    @Test
    fun openInPackageStartsChromiumWithUrl() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val url = "https://example.com/neko-drop-08"
        val route = BrowserDropRouting.openInPackage(context, url, "com.android.chromium")
        Log.i("BrowserDropRoutingTest", "openInPackage route=$route url=$url")
        assertNotNull("定向打开应至少有一条路线走通", route)
    }
}
