package io.github.androiddesktop

import android.content.Context
import android.os.Process
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku/Sui UserService entry point for the desktop privileged core.
 *
 * Shizuku launches this class as uid 2000 (ADB backend) or uid 0 (Sui/root backend).
 * The long-lived ShellCoreMain protocol is versioned, so display/session clients reject stale cores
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
    private var startJob: Thread? = null

    @Volatile
    private var coreProcess: java.lang.Process? = null

    @Volatile
    private var serviceSourceDir: String? = null

    @Volatile
    private var lastCoreError: String = ""

    @Volatile
    private var coreStage: String = "created"

    private val coreStartLease = CoreStartLease()

    override fun getUid(): Int = Process.myUid()

    override fun getCoreState(): String = currentCoreState()

    override fun createSurfaceDisplay(token: String, width: Int, height: Int, density: Int, fps: Int): String {
        if (coreThread?.isAlive != true) return "unavailable"
        require(width in 160..4096 && height in 160..4096 && density in 80..1000 && fps in 15..120)
        val identity = android.os.Binder.clearCallingIdentity()
        try {
            return ShellCoreMain.createSurfaceDisplay(token, width, height, density, fps)
        } finally {
            android.os.Binder.restoreCallingIdentity(identity)
        }
    }

    override fun bindDisplaySurface(token: String, displayId: Int, surface: android.view.Surface): Boolean {
        val identity = android.os.Binder.clearCallingIdentity()
        var transferred = false
        try {
            transferred = ShellCoreMain.bindDisplaySurface(token, displayId, surface)
            return transferred
        } finally {
            if (!transferred) surface.release()
            android.os.Binder.restoreCallingIdentity(identity)
        }
    }

    override fun touchSurface(
        token: String, displayId: Int, action: Int, x: Int, y: Int,
        downTime: Long, eventTime: Long, keepFocus: Boolean,
    ): String {
        val identity = android.os.Binder.clearCallingIdentity()
        try {
            return ShellCoreMain.touchSurface(token, displayId, action, x, y, downTime, eventTime, keepFocus)
        } finally {
            android.os.Binder.restoreCallingIdentity(identity)
        }
    }

    override fun openCoreSocket(name: String, readTimeoutMs: Int): ParcelFileDescriptor {
        require(name == CoreLocalTransport.CONTROL_SOCKET || name.matches(Regex("adesktop_stream_[0-9]+_[0-9]+"))) {
            "Only desktop core sockets may be transferred"
        }
        CoreLocalTransport.connectTrusted(name, readTimeoutMs).use { connection ->
            return ParcelFileDescriptor.dup(connection.fileDescriptor)
        }
    }

    override fun awaitCoreState(timeoutMs: Int): String {
        coreStartLease.awaitSettled(timeoutMs)
        return currentCoreState()
    }

    private fun currentCoreState(): String = buildString {
        append("stage=").append(coreStage)
        append(" start=").append(coreStartLease.phase())
        append(" uid=").append(Process.myUid())
        append(" startJobAlive=").append(startJob?.isAlive == true)
        append(" coreThreadAlive=").append(coreThread?.isAlive == true)
        append(" processAlive=").append(coreProcess?.let { CoreProcessLifecycle.isRunning(it) } == true)
        append(" error=").append(lastCoreError.ifBlank { "none" })
    }.take(1400)


    override fun requestCoreStart(token: String): String = synchronized(startLock) {
        val currentUid = Process.myUid()
        if (currentUid != Process.SHELL_UID && currentUid != 0) {
            coreStage = "invalid-uid"
            return@synchronized "ERR Shizuku UserService uid=$currentUid; expected shell(2000) or root(0)"
        }

        probeCore(token, 300)?.let {
            coreStartLease.markReady()
            coreStage = "ready-existing"
            return@synchronized "OK existing $it via=shizuku uid=$currentUid"
        }

        if (startJob?.isAlive == true ||
            coreThread?.isAlive == true ||
            coreProcess?.let { CoreProcessLifecycle.isRunning(it) } == true
        ) {
            coreStage = "start-pending"
            return@synchronized "PENDING existing start lifecycle uid=$currentUid $coreStage " +
                "start=${coreStartLease.phase()} error=${lastCoreError.ifBlank { "none" }}"
        }

        coreStartLease.beginRequest()
        lastCoreError = ""
        coreStage = "start-queued"
        val job = Thread(
            { runStartJob(token, currentUid) },
            "Androiddesktop-shizuku-start",
        ).apply {
            isDaemon = false
            priority = Thread.NORM_PRIORITY
        }
        startJob = job
        job.start()
        "PENDING accepted uid=$currentUid start=${coreStartLease.phase()}"
    }

    private fun runStartJob(token: String, currentUid: Int) {
        try {
            coreStage = "probe-existing-after-queue"
            probeCore(token, 250)?.let { ready ->
                coreStartLease.markReady()
                coreStage = "ready-existing"
                return
            }

            coreStage = "stop-stale-core"
            stopStaleCoreOwners()
            waitForCoreSocketRelease(900L)
            if (currentUid == 0) {
                val result = startRootCoreProcess(token)
                if (result.startsWith("OK ")) {
                    coreStartLease.markReady()
                    coreStage = "ready-root-process"
                } else {
                    coreStartLease.markTerminal()
                    coreStage = "root-start-terminal"
                    lastCoreError = result.take(1200)
                }
                return
            }

            coreStage = "shell-thread-starting"
            val server = Thread(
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
            coreThread = server
            server.start()

            coreStage = "shell-waiting-ready"
            while (server.isAlive) {
                probeCore(token, 180)?.let {
                    coreStartLease.markReady()
                    coreStage = "ready-started"
                    return
                }
                Thread.sleep(60L)
            }
            coreStartLease.markTerminal()
            coreStage = "thread-exited"
            lastCoreError = lastCoreError.ifBlank { "core server exited before authenticated ping" }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            coreStartLease.markTerminal()
            coreStage = "start-interrupted"
            lastCoreError = "interrupted while observing core startup"
        } catch (error: Throwable) {
            coreStartLease.markTerminal()
            coreStage = "start-error"
            lastCoreError = errorChain(error)
        }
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

        coreStage = "root-waiting-ready"
        while (true) {
            probeCore(token, 180)?.let { ready ->
                execShell("rm -f ${shellQuote(tokenPath)}", 500)
                coreStage = "ready-root-process"
                return "OK started $ready via=shizuku-root-child uid=0"
            }
            if (!CoreProcessLifecycle.isRunning(process)) {
                runCatching { reader.join(250L) }
                execShell("rm -f ${shellQuote(tokenPath)}", 500)
                val detail = output.toString(Charsets.UTF_8.name()).trim().take(1200)
                lastCoreError = detail.ifBlank { "root child exited without diagnostic" }
                coreStage = "root-process-exited"
                return "ERR root core exited ${lastCoreError}"
            }
            try {
                Thread.sleep(60L)
            } catch (interrupted: InterruptedException) {
                execShell("rm -f ${shellQuote(tokenPath)}", 500)
                coreStage = "root-start-interrupted"
                Thread.currentThread().interrupt()
                return "ERR root core observation interrupted"
            }
        }
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
    private fun stopStaleCoreOwners() {
        val selfPid = Process.myPid()
        val command = "for name in adesktop_core io.github.androiddesktop:desktop_core io.github.androiddesktop.dev:desktop_core; do " +
            "for pid in \$(pidof \"\$name\" 2>/dev/null); do " +
            "if [ \"\$pid\" != \"$selfPid\" ]; then kill \"\$pid\" 2>/dev/null || true; fi; " +
            "done; done; true"
        val result = execShell(command, 1_200)
        lastCoreError = if (result.startsWith("RC=0")) "" else "stale-core-stop: ${result.take(320)}"
    }

    private fun waitForCoreSocketRelease(timeoutMs: Long) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            val occupied = runCatching {
                CoreLocalTransport.connectTrusted(CoreLocalTransport.CONTROL_SOCKET, 80).use { socket ->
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
        coreStartLease.markTerminal()
        runCatching { coreProcess?.destroy() }
        exitProcess(0)
    }


    private fun probeCore(token: String, timeoutMs: Int): String? = runCatching {
        CoreLocalTransport.connectTrusted(CoreLocalTransport.CONTROL_SOCKET, timeoutMs).use { socket ->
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
