package io.github.androiddesktop

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * App 自己的 uid 走真实 root 通道：申请授权 → 受信核心就绪 → 用 su 停掉刚起来的核心 →
 * bootstrapAuthorized 免首次授权恢复，并拿到一个不同的 pid。
 *
 * 运行前必须由外部（ADB）停掉本任务的认证核心：本用例第一件事就是断言控制端口不可用，
 * 防止把上一次残留的核心当成 Root 新启动的结果。
 *
 * 这是唯一保留授权的用例：不撤销偏好、不改系统后台或 Root 管理器的授权。
 */
@RunWith(AndroidJUnit4::class)
class RootAuthorizationTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun appUidRootGrantStartsTrustedCoreAndRestartsWithoutPrompt() {
        val client = PrivilegedCoreClient(context)
        val before = client.ping(800)
        assertFalse("受信核心必须在用例开始前由外部停止，否则无法证明本次 Root 启动", before.success)

        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<RootCoreBridge.Result>()
        RootCoreBridge.requestAuthorization(context) { result ->
            resultRef.set(result)
            latch.countDown()
        }
        assertTrue("RootCoreBridge 回调未在 90 秒内返回", latch.await(90, TimeUnit.SECONDS))
        val granted = requireNotNull(resultRef.get())
        assertTrue(
            "requestAuthorization 必须授权成功：authorized=${granted.authorized} coreStarted=${granted.coreStarted} message=${granted.message}",
            granted.authorized,
        )
        assertTrue(
            "requestAuthorization 必须启动受信核心：authorized=${granted.authorized} coreStarted=${granted.coreStarted} message=${granted.message}",
            granted.coreStarted,
        )
        assertTrue("授权偏好必须落在本 App", RootCoreBridge.isAuthorized(context))

        val suUid = su("id -u")
        assertEquals("App uid 内 su 必须可执行", 0, suUid.first)
        assertEquals("App uid 内 su 必须拿到 root", "0", suUid.second)

        val grantedPing = client.ping(1_500)
        assertTrue("授权后受信核心必须可 ping", grantedPing.success)
        assertTrue("受信核心必须允许 trusted display", grantedPing.response.contains("trustedDisplayAllowed=true"))
        assertTrue("受信核心协议必须为 ${PrivilegedCoreClient.CORE_PROTOCOL_VERSION}", PrivilegedCoreClient.isCurrentProtocolResponse(grantedPing.response))
        val firstPid = pingPid(grantedPing.response)

        // app_process --nice-name 只改 argv/cmdline，comm 仍是 main；身份检查用 ps 的 NAME。
        val name = su("ps -p $firstPid -o NAME | tail -n 1")
        assertEquals("只能停止自己刚启动的核心进程", 0, name.first)
        assertEquals("adesktop_core", name.second)
        assertEquals("停止自己刚启动的核心必须成功", 0, su("kill $firstPid").first)
        val stopped = awaitCoreGone(client)
        assertTrue("停止后受信核心必须真的消失", stopped)

        val restarted = RootCoreBridge.bootstrapAuthorized(context)
        assertTrue(
            "已授权时 bootstrapAuthorized 必须直接恢复：authorized=${restarted.authorized} coreStarted=${restarted.coreStarted} message=${restarted.message}",
            restarted.authorized,
        )
        assertTrue(
            "bootstrapAuthorized 必须重新拉起受信核心：authorized=${restarted.authorized} coreStarted=${restarted.coreStarted} message=${restarted.message}",
            restarted.coreStarted,
        )
        val restartedPing = client.ping(1_500)
        assertTrue("恢复后的受信核心必须可 ping", restartedPing.success)
        assertTrue("恢复后必须允许 trusted display", restartedPing.response.contains("trustedDisplayAllowed=true"))
        assertTrue("恢复后协议必须为 ${PrivilegedCoreClient.CORE_PROTOCOL_VERSION}", PrivilegedCoreClient.isCurrentProtocolResponse(restartedPing.response))
        val secondPid = pingPid(restartedPing.response)
        assertNotEquals("免首次授权的恢复必须是一个新进程", firstPid, secondPid)
        assertTrue("恢复后授权偏好必须保留", RootCoreBridge.isAuthorized(context))

        Log.i(
            "AndroiddesktopRootTest",
            "ROOT_AUTH_OK appUid=${android.os.Process.myUid()} suUid=${suUid.second} " +
                "firstPid=$firstPid secondPid=$secondPid authorized=true coreStarted=true " +
                "protocol${PrivilegedCoreClient.CORE_PROTOCOL_VERSION}=true trustedDisplayAllowed=true",
        )
    }

    private fun pingPid(response: String): Int {
        val pid = Regex("pid=(\\d+)").find(response)?.groupValues?.get(1)?.toInt()
        assertNotNull("ping 响应必须包含 pid", pid)
        return requireNotNull(pid)
    }

    private fun awaitCoreGone(client: PrivilegedCoreClient): Boolean {
        val deadline = SystemClock.uptimeMillis() + 6_000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (!client.ping(700).success) return true
            SystemClock.sleep(120)
        }
        return !client.ping(700).success
    }

    /** 在 App uid 内执行 su 命令；返回退出码与去掉首尾空白的标准输出。 */
    private fun su(command: String): Pair<Int, String> {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val exited = process.waitFor(30, TimeUnit.SECONDS)
        if (!exited) {
            process.destroy()
            error("su 命令超时")
        }
        val output = process.inputStream.bufferedReader().use { it.readText().trim() }
        return process.exitValue() to output
    }
}
