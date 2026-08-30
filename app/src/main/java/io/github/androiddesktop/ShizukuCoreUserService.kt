package io.github.androiddesktop

import android.os.Process
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.system.exitProcess

/**
 * Shizuku/Sui UserService entry point for the desktop privileged core.
 *
 * Shizuku launches this class as uid 2000 (ADB backend) or uid 0 (Sui/root backend).
 * The long-lived ShellCoreMain protocol remains unchanged, so display/session clients do not care
 * whether the privileged process was started by Shizuku or by Androiddesktop's Wireless ADB bridge.
 */
class ShizukuCoreUserService : IShizukuCoreService.Stub() {
    private val startLock = Any()

    @Volatile
    private var coreThread: Thread? = null

    @Volatile
    private var lastCoreError: String = ""

    override fun getUid(): Int = Process.myUid()

    override fun startCore(token: String): String = synchronized(startLock) {
        val currentUid = Process.myUid()
        if (currentUid != Process.SHELL_UID && currentUid != 0) {
            return@synchronized "ERR Shizuku UserService uid=$currentUid; expected shell(2000) or root(0)"
        }

        probeCore(token, 250)?.let { return@synchronized "OK existing $it via=shizuku uid=$currentUid" }

        val running = coreThread
        if (running?.isAlive == true) {
            return@synchronized "ERR core thread alive but authenticated ping unavailable uid=$currentUid error=${lastCoreError.ifBlank { "none" }}"
        }

        lastCoreError = ""
        val thread = Thread(
            {
                try {
                    ShellCoreMain.main(arrayOf(token))
                } catch (error: Throwable) {
                    lastCoreError = errorChain(error)
                }
            },
            "Androiddesktop-shizuku-core",
        ).apply {
            isDaemon = false
            priority = Thread.NORM_PRIORITY
        }
        coreThread = thread
        thread.start()

        val deadline = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < deadline) {
            probeCore(token, 180)?.let { return@synchronized "OK started $it via=shizuku uid=$currentUid" }
            if (!thread.isAlive) {
                return@synchronized "ERR core exited uid=$currentUid ${lastCoreError.ifBlank { "without diagnostic" }}"
            }
            try {
                Thread.sleep(60L)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                return@synchronized "ERR interrupted while waiting for core"
            }
        }
        "ERR core start timeout uid=$currentUid threadAlive=${thread.isAlive} error=${lastCoreError.ifBlank { "none" }}"
    }

    override fun destroy() {
        exitProcess(0)
    }

    private fun probeCore(token: String, timeoutMs: Int): String? = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(PrivilegedCoreClient.LOOPBACK_HOST, PrivilegedCoreClient.PORT), timeoutMs)
            socket.soTimeout = timeoutMs
            OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8).use { writer ->
                writer.write(token)
                writer.write("|ping\n")
                writer.flush()
                val response = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8)).readLine().orEmpty()
                response.takeIf { it.startsWith("OK") }
            }
        }
    }.getOrNull()

    private fun errorChain(error: Throwable): String {
        val parts = ArrayList<String>(4)
        var current: Throwable? = error
        repeat(4) {
            val item = current ?: return@repeat
            parts += buildString {
                append(item.javaClass.simpleName)
                item.message?.takeIf(String::isNotBlank)?.let { append(": ").append(it) }
            }
            current = item.cause
        }
        return parts.joinToString(" <- ").take(1200)
    }
}
