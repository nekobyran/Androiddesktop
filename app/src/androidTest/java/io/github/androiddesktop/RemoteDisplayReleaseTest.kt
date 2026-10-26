package io.github.androiddesktop

import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RemoteDisplayReleaseTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun ownedDisplayExplicitMoveDoesNotBounceBack() {
        val client = PrivilegedCoreClient(instrumentation.targetContext)
        val packageName = "com.android.settings"
        val userId = Process.myUid() / 100_000
        assertTrue(client.ping().success)
        val created = client.createTrustedDisplay(800, 600, 160, 60)
        assertTrue(created.response, created.success)
        val display = requireNotNull(created.info)
        assertTrue(display.displayId > 0)
        assertEquals(800, display.width)
        assertEquals(600, display.height)
        try {
            val launch = client.launch(display.displayId, packageName, userId)
            assertTrue(launch.response, launch.success)
            val move = client.restoreTaskToMainDisplay(display.displayId, packageName, userId)
            assertTrue(move.response, move.success)
            Thread.sleep(250)
            val confirmed = client.restoreTaskToMainDisplay(display.displayId, packageName, userId)
            assertTrue(confirmed.response, confirmed.success)
            assertTrue(confirmed.response, confirmed.response.contains("already=true"))
            val released = client.releaseTrustedDisplay(display.displayId)
            assertTrue(released.response, released.success)
            val afterRelease = client.restoreTaskToMainDisplay(display.displayId, packageName, userId)
            assertTrue("Explicitly detached tasks must survive display release: ${afterRelease.response}", afterRelease.success)
            assertTrue(afterRelease.response, afterRelease.response.contains("already=true"))
        } finally {
            client.restoreTaskToMainDisplay(display.displayId, packageName, userId)
            client.releaseTrustedDisplay(display.displayId)
        }
    }

    @Test
    fun repeatedTaskMoveAndDisplayReleaseAreIdempotent() {
        val client = PrivilegedCoreClient(instrumentation.targetContext)
        val packageName = instrumentation.targetContext.packageName
        val userId = Process.myUid() / 100_000
        val ping = client.ping()
        assertTrue("shell core must be ready: ${ping.response}", ping.success)

        val created = client.createTrustedDisplay(width = 800, height = 600, densityDpi = 160, fps = 60)
        assertTrue(created.response, created.success)
        val display = requireNotNull(created.info) { "trusted display info missing: ${created.response}" }
        assertTrue("display must be trusted: ${created.response}", display.trusted)
        try {
            val launched = client.launch(display.displayId, packageName, userId)
            assertTrue(launched.response, launched.success)

            val firstMove = client.restoreTaskToMainDisplay(display.displayId, packageName, userId)
            assertTrue(firstMove.response, firstMove.success)
            val secondMove = client.restoreTaskToMainDisplay(display.displayId, packageName, userId)
            assertTrue(secondMove.response, secondMove.success)
            assertTrue("repeated move must report its postcondition: ${secondMove.response}", secondMove.response.contains("already=true"))

            val firstRelease = client.releaseTrustedDisplay(display.displayId)
            assertTrue(firstRelease.response, firstRelease.success)
            val secondRelease = client.releaseTrustedDisplay(display.displayId)
            assertTrue(secondRelease.response, secondRelease.success)
            assertTrue("repeated release must report its postcondition: ${secondRelease.response}", secondRelease.response.contains("already=true"))

            val mainRelease = client.releaseTrustedDisplay(0)
            assertFalse("the existing main display cannot be released", mainRelease.success)
            assertTrue(mainRelease.response, mainRelease.response.contains("ERR display session not found id=0"))
            Log.i(
                "AndroiddesktopDisplayTest",
                "REMOTE_RELEASE_OK move=${secondMove.response} release=${secondRelease.response} main=${mainRelease.response}",
            )
        } finally {
            val cleanupMove = client.restoreTaskToMainDisplay(display.displayId, packageName, userId)
            assertTrue(cleanupMove.response, cleanupMove.success)
            val cleanupRelease = client.releaseTrustedDisplay(display.displayId)
            assertTrue(cleanupRelease.response, cleanupRelease.success)
        }
    }
}
