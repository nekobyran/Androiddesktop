package io.github.androiddesktop

import android.content.Context
import android.os.Process
import androidx.annotation.Keep

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku/Sui UserService entry point for the desktop privileged core.
 *
 * Shizuku launches this class as uid 2000 (ADB backend) or uid 0 (Sui/root backend).
 * The long-lived ShellCoreMain protocol remains unchanged, so display/session clients do not care
 * whether the privileged process was started by Shizuku or by Androiddesktop's Wireless ADB bridge.
 */
@Keep
class ShizukuCoreUserService() : IShizukuCoreService.Stub() {
    @Keep
    constructor(context: Context) : this() {
        serviceSourceDir = context.applicationInfo.sourceDir
    }

    private val startLock = Any()

    @Volatile
    private var coreThread: Thread? = null

    @Volatile
    private var coreProcess: java.lang.Process? = null

    @Volatile
    private var serviceSourceDir: String? = null

    @Volatile
    private var lastCoreError: String = ""

    @Volatile
    private var coreStage: String = "created"

    override fun getUid(): Int = Process.myUid()

    override fun getCoreState(): String = buildString {
        append("stage=").append(coreStage)
        append(" uid=").append(Process.myUid())
        append(" threadAlive=").append(coreThread?.isAlive == true)
        append(" processAlive=").append(coreProcess?.isAlive == true)
        append(" error=").append(lastCoreError.ifBlank { "none" })
    }.take(1400)


        override fun startCore(token: String): String = synchronized(startLock) {
        val currentUid = Process.myUid()
        coreStage = "start-request"
        if (currentUid != Process.SHELL_UID && currentUid != 0) {
            coreStage = "invalid-uid"
            return@synchronized "ERR Shizuku UserService uid=$currentUid; expected shell(2000) or root(0)"
        }

        probeCore(token, 250)?.let {
            coreStage = "ready-existing"
            return@synchronized "OK existing $it via=shizuku uid=$currentUid"
        }

                val running = coreThread
        if (running?.isAlive == true) {
            coreStage = "thread-alive-no-auth-ping"
            return@synchronized "ERR core thread alive but authenticated ping unavailable uid=$currentUid error=${lastCoreError.ifBlank { "none" }}"
        }

        coreStage = "stop-stale-core"
        stopStaleCoreOwners()
        waitForCorePortRelease(900L)

        lastCoreError = ""

        if (currentUid == 0) {
            return@synchronized startRootCoreProcess(token)
        }

        coreStage = "thread-starting"
        val thread = Thread(
            {
                try {
                    coreStage = "shell-core-main"
                    ShellCoreMain.main(arrayOf(token))
                    coreStage = "shell-core-returned"
                } catch (error: Throwable) {
                    lastCoreError = errorChain(error)
                    coreStage = "shell-core-error"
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
            probeCore(token, 180)?.let {
                coreStage = "ready-started"
                return@synchronized "OK started $it via=shizuku uid=$currentUid"
            }
            if (!thread.isAlive) {
                coreStage = "thread-exited"
                return@synchronized "ERR core exited uid=$currentUid ${lastCoreError.ifBlank { "without diagnostic" }}"
            }
            try {
                Thread.sleep(60L)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                coreStage = "start-interrupted"
                return@synchronized "ERR interrupted while waiting for core"
            }
        }
        coreStage = "start-timeout"
        "ERR core start timeout uid=$currentUid threadAlive=${thread.isAlive} error=${lastCoreError.ifBlank { "none" }}"
    }




    private fun startRootCoreProcess(token: String): String {
        coreStage = "root-core-spawn"
        val sourceDir = serviceSourceDir?.takeIf { it.isNotBlank() } ?: run {
            val resolved = execShell("pm path io.github.androiddesktop | head -n 1", 1_000)
            resolved.lineSequence()
                .map(String::trim)
                .firstOrNull { it.startsWith("package:") }
                ?.removePrefix("package:")
                ?.takeIf { it.isNotBlank() }
                ?: return "ERR root core sourceDir unavailable: ${resolved.take(320)}"
        }
        val tokenPath = "/data/local/tmp/.androiddesktop-core-${Process.myPid()}.token"
        val writeToken = execShell(
            "umask 077; printf '%s' ${shellQuote(token)} > ${shellQuote(tokenPath)}",
            1_000,
        )
        if (!writeToken.startsWith("RC=0")) {
            return "ERR root core token file: ${writeToken.take(320)}"
        }
        val command = "CLASSPATH=${shellQuote(sourceDir)} exec /system/bin/app_process /system/bin " +
            "--nice-name=io.github.androiddesktop:desktop_core io.github.androiddesktop.ShellCoreMain " +
            "--token-file ${shellQuote(tokenPath)}"
        val process = runCatching {
            ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(true)
                .start()
        }.getOrElse { error ->
            execShell("rm -f ${shellQuote(tokenPath)}", 500)
            return "ERR root core spawn ${error.javaClass.simpleName}: ${error.message.orEmpty()}"
        }
        coreProcess = process
        val output = ByteArrayOutputStream()
        val reader = Thread({
            runCatching {
                process.inputStream.use { input ->
                    val buffer = ByteArray(2048)
                    while (output.size() < 32 * 1024) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, minOf(read, 32 * 1024 - output.size()))
                    }
                }
            }
        }, "Androiddesktop-root-core-reader").apply { isDaemon = true }
        reader.start()

        val deadline = System.nanoTime() + 2_500_000_000L
        while (System.nanoTime() < deadline) {
            probeCore(token, 180)?.let { ready ->
                execShell("rm -f ${shellQuote(tokenPath)}", 500)
                coreStage = "ready-root-process"
                return "OK started $ready via=shizuku-root-child uid=0"
            }
            if (!process.isAlive) {
                runCatching { reader.join(250L) }
                execShell("rm -f ${shellQuote(tokenPath)}", 500)
                val detail = output.toString(Charsets.UTF_8.name()).trim().take(1200)
                lastCoreError = detail.ifBlank { "root child exited without diagnostic" }
                coreStage = "root-process-exited"
                return "ERR root core exited ${lastCoreError}"
            }
            Thread.sleep(60L)
        }
        execShell("rm -f ${shellQuote(tokenPath)}", 500)
        coreStage = "root-process-timeout"
        return "ERR root core start timeout processAlive=${process.isAlive} output=${output.toString(Charsets.UTF_8.name()).trim().take(800)}"
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
    private fun stopStaleCoreOwners() {
        val selfPid = Process.myPid()
        val command = "for name in adesktop_core io.github.androiddesktop:desktop_core; do " +
            "for pid in \$(pidof \"\$name\" 2>/dev/null); do " +
            "if [ \"\$pid\" != \"$selfPid\" ]; then kill \"\$pid\" 2>/dev/null || true; fi; " +
            "done; done; true"
        val result = execShell(command, 1_200)
        lastCoreError = if (result.startsWith("RC=0")) "" else "stale-core-stop: ${result.take(320)}"
    }

    private fun waitForCorePortRelease(timeoutMs: Long) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            val occupied = runCatching {
                Socket().use { socket ->
                    socket.connect(
                        InetSocketAddress(PrivilegedCoreClient.LOOPBACK_HOST, PrivilegedCoreClient.PORT),
                        80,
                    )
                    true
                }
            }.getOrDefault(false)
            if (!occupied) return
            Thread.sleep(45L)
        }
    }
    override fun controlFreeformTask(
        packageName: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): String {
        val currentUid = Process.myUid()
        if (currentUid != Process.SHELL_UID && currentUid != 0) return "ERR invalid uid=$currentUid"
        return ShellCoreMain.controlFreeformTask(packageName, left, top, right, bottom)
    }
    override fun execShell(command: String, timeoutMs: Int): String {
        val currentUid = Process.myUid()
        if (currentUid != Process.SHELL_UID && currentUid != 0) {
            return "ERR invalid uid=$currentUid"
        }
        val safeCommand = command.trim()
        if (safeCommand.isEmpty() || safeCommand.length > 4096) {
            return "ERR invalid command length=${safeCommand.length}"
        }
        val process = runCatching {
            ProcessBuilder("/system/bin/sh", "-c", safeCommand)
                .redirectErrorStream(true)
                .start()
        }.getOrElse { error ->
            return "ERR start ${error.javaClass.simpleName}: ${error.message.orEmpty()}"
        }
        val output = ByteArrayOutputStream()
        val reader = Thread({
            runCatching {
                process.inputStream.use { input ->
                    val buffer = ByteArray(4096)
                    while (output.size() < 64 * 1024) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        val remaining = 64 * 1024 - output.size()
                        output.write(buffer, 0, minOf(read, remaining))
                    }
                }
            }
        }, "Androiddesktop-shizuku-shell-reader").apply { isDaemon = true }
        reader.start()
                val timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceIn(250, 15_000).toLong())
        val deadline = System.nanoTime() + timeoutNanos
        var finished = false
        while (!finished && System.nanoTime() < deadline) {
            finished = runCatching {
                process.exitValue()
                true
            }.getOrElse { error ->
                if (error is IllegalThreadStateException) false else throw error
            }
            if (!finished) Thread.sleep(20L)
        }
        if (!finished) {
            process.destroy()
            runCatching { reader.join(250L) }
            return "TIMEOUT\n${output.toString(Charsets.UTF_8.name()).trim()}"
        }
        runCatching { reader.join(500L) }
        return "RC=${process.exitValue()}\n${output.toString(Charsets.UTF_8.name()).trim()}".trimEnd()
    }

    override fun destroy() {
        runCatching { coreProcess?.destroy() }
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
                                response.takeIf(PrivilegedCoreClient::isCurrentProtocolResponse)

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
