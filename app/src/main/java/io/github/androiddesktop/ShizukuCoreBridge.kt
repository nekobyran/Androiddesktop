package io.github.androiddesktop

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Rect

import android.os.Build
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock


/**
 * Preferred privileged-core bootstrap path.
 *
 * If Shizuku/Sui is already running and Androiddesktop has been authorized, no Wireless ADB
 * discovery/connect is performed here. A Shizuku UserService starts the same ShellCoreMain as
 * uid 2000/root and the existing authenticated loopback protocol takes over from there.
 */
class ShizukuCoreBridge private constructor(context: Context) {
    fun interface AvailabilityListener {
        fun onShizukuStateChanged(reason: String)
    }
    data class Status(
        val binderAlive: Boolean,
        val permissionGranted: Boolean,
        val permissionDeniedPermanently: Boolean,
        val uid: Int?,
        val backend: String,
        val message: String,
    ) {
        val privileged: Boolean
            get() = permissionGranted && (uid == 0 || uid == android.os.Process.SHELL_UID)
    }

        data class BootstrapResult(
        val available: Boolean,
        val permissionRequired: Boolean,
        val coreStarted: Boolean,
        val uid: Int?,
        val message: String,
    )

    data class ShellCommandResult(
        val success: Boolean,
        val uid: Int?,
        val output: String,
        val message: String,
    )


    private val appContext = context.applicationContext
    private val connectionLock = Any()

    @Volatile
    private var service: IShizukuCoreService? = null
    internal val surfaceService: IShizukuCoreService? get() = service

    @Volatile
    private var binding = false

    @Volatile
    private var bindLatch: CountDownLatch? = null

    @Volatile
    private var resetPending = false

    @Volatile
    private var resetLatch: CountDownLatch? = null

    @Volatile
    private var lastStage: String = "idle"

    @Volatile
    private var lastDetail: String = ""

    private val remoteCallSequence = AtomicInteger(1)
    private val availabilityListeners = CopyOnWriteArraySet<AvailabilityListener>()
    private val coreStartSession = CoreStartSession { reason -> notifyAvailabilityListeners(reason) }
    private val settlementLock = Any()

    @Volatile
    private var settlementObserver: Thread? = null

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {

        val version = runCatching {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                appContext.packageManager.getPackageInfo(appContext.packageName, 0).longVersionCode.toInt()
            } else {
                appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionCode
            }
        }.getOrDefault(1)
        val debuggable = appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
                Shizuku.UserServiceArgs(
            ComponentName(appContext.packageName, ShizukuCoreUserService::class.java.name),
        )
            .tag(USER_SERVICE_TAG)
            .daemon(true)
            .processNameSuffix("desktop_core")
            .debuggable(debuggable)
            // The AIDL transaction set changed with requestCoreStart/awaitCoreState. Keep a
            // protocol component in the daemon version so an unchanged APK versionCode still
            // replaces a previously bound UserService process.
            .version(version * 10 + USER_SERVICE_PROTOCOL_VERSION)

    }

        private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (resetPending) {
                bindLatch?.countDown()
                return
            }
            service = binder?.let(IShizukuCoreService.Stub::asInterface)
            CoreLocalTransport.setSocketBroker(if (binder == null) null else CoreLocalTransport.SocketBroker { socketName, timeoutMs ->
                val remote = service ?: throw IOException("Shizuku core service disconnected")
                try { remote.openCoreSocket(socketName, timeoutMs) }
                catch (error: android.os.RemoteException) { throw IOException("Shizuku core socket transfer failed", error) }
            })
            binding = false
            lastStage = if (binder != null) "user-service-connected" else "user-service-null-binder"
            lastDetail = name?.flattenToShortString().orEmpty()
            bindLatch?.countDown()
            if (binder != null) coreStartSession.onUserServiceConnected()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            CoreLocalTransport.setSocketBroker(null)
            binding = false
            if (!resetPending && coreStartSession.phase() == CoreStartSession.Phase.STARTING) {
                coreStartSession.markTerminal()
            }
            lastStage = "user-service-disconnected"
            lastDetail = name?.flattenToShortString().orEmpty()
            bindLatch?.countDown()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        service = null
        CoreLocalTransport.setSocketBroker(null)
        binding = false
        lastStage = "shizuku-binder-received"
        lastDetail = "Shizuku service binder is available"
        bindLatch?.countDown()
        notifyAvailabilityListeners("binder-received")
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        service = null
        CoreLocalTransport.setSocketBroker(null)
        binding = false
        coreStartSession.markTerminal()
        lastStage = "shizuku-binder-dead"
        lastDetail = "Shizuku service binder died"
        bindLatch?.countDown()
        notifyAvailabilityListeners("binder-dead")
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode != REQUEST_PERMISSION_CODE) return@OnRequestPermissionResultListener
        lastStage = if (grantResult == PackageManager.PERMISSION_GRANTED) "permission-granted" else "permission-denied"
        lastDetail = "requestCode=$requestCode grantResult=$grantResult"
        notifyAvailabilityListeners(if (grantResult == PackageManager.PERMISSION_GRANTED) "permission-granted" else "permission-denied")
    }

    init {
        runCatching { Shizuku.addBinderReceivedListenerSticky(binderReceivedListener) }
        runCatching { Shizuku.addBinderDeadListener(binderDeadListener) }
        runCatching { Shizuku.addRequestPermissionResultListener(permissionResultListener) }
    }

    fun addAvailabilityListener(listener: AvailabilityListener) {
        availabilityListeners += listener
        if (coreStartSession.phase() == CoreStartSession.Phase.READY) {
            listener.onShizukuStateChanged("core-ready")
            return
        }
        val state = status()
        if (state.binderAlive) listener.onShizukuStateChanged("listener-attached")
    }

    fun removeAvailabilityListener(listener: AvailabilityListener) {
        availabilityListeners -= listener
    }

    private fun notifyAvailabilityListeners(reason: String) {
        availabilityListeners.forEach { listener -> listener.onShizukuStateChanged(reason) }
    }

    fun status(): Status {
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) {
            return Status(false, false, false, null, "none", "Shizuku/Sui 未运行")
        }
        if (runCatching { Shizuku.isPreV11() }.getOrDefault(true)) {
            return Status(true, false, false, null, "shizuku", "Shizuku API 版本过旧")
        }
        val permission = runCatching { Shizuku.checkSelfPermission() }.getOrDefault(PackageManager.PERMISSION_DENIED)
        val deniedPermanently = permission != PackageManager.PERMISSION_GRANTED &&
            runCatching { Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)
        val uid = if (permission == PackageManager.PERMISSION_GRANTED) {
            runCatching { Shizuku.getUid() }.getOrNull()
        } else {
            null
        }
        val backend = when (uid) {
            0 -> "root"
            android.os.Process.SHELL_UID -> "shizuku"
            else -> "shizuku"
        }
        val message = when {
            permission != PackageManager.PERMISSION_GRANTED && deniedPermanently -> "Shizuku 权限已拒绝，请在 Shizuku 中重新授权 Androiddesktop"
            permission != PackageManager.PERMISSION_GRANTED -> "Shizuku 正在运行，等待 Androiddesktop 授权"
            uid == 0 -> "Shizuku/Sui root 后端已授权"
            uid == android.os.Process.SHELL_UID -> "Shizuku shell uid=2000 已授权"
            else -> "Shizuku 后端 uid=${uid ?: "?"} 不满足 CORE 权限要求"
        }
        return Status(
            binderAlive = true,
            permissionGranted = permission == PackageManager.PERMISSION_GRANTED,
            permissionDeniedPermanently = deniedPermanently,
            uid = uid,
            backend = backend,
            message = message,
        )
    }

    fun requestPermission(): Boolean {
        val state = status()
        if (!state.binderAlive || state.permissionGranted || state.permissionDeniedPermanently) return false
        return runCatching {
            Shizuku.requestPermission(REQUEST_PERMISSION_CODE)
            true
        }.getOrDefault(false)
    }

        fun diagnosticSummary(): String {
        val serviceAlive = service?.let { runCatching { it.asBinder().isBinderAlive }.getOrDefault(false) } == true
        return "stage=$lastStage binding=$binding resetPending=$resetPending " +
            "coreStart=${coreStartSession.phase()} serviceAlive=$serviceAlive " +
            "detail=${lastDetail.ifBlank { "none" }.take(600)}"
    }

    fun coreStartPending(): Boolean = coreStartSession.isActive()
    fun coreStartFailed(): Boolean = coreStartSession.phase() == CoreStartSession.Phase.TERMINAL

    fun bootstrapCore(token: String, timeoutMs: Long = 4_000L): BootstrapResult {
        return synchronized(PrivilegedCoreRecovery) {
            // A short UI observation budget may report progress, but cannot end an authorization
            // whose UserService bind or core process is still advancing.
            val settlementMs = timeoutMs.coerceIn(2_000L, 30_000L)
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(settlementMs)
            lastStage = "bootstrap-start"
            lastDetail = "settlementMs=$settlementMs"

            val existing = PrivilegedCoreClient(appContext).ping(350)
            if (existing.success) {
                coreStartSession.markReady()
                lastStage = "core-ready-existing"
                lastDetail = existing.response
                return BootstrapResult(true, false, true, status().uid, "检测到已运行 CORE · ${existing.response}")
            }
            if (existing.response.startsWith("stale core protocol")) {
                resetUserService("stale-core-protocol", force = true)
            }

            val state = status()

            if (!state.binderAlive) {
                coreStartSession.markTerminal()
                lastStage = "shizuku-unavailable"
                lastDetail = state.message
                return BootstrapResult(false, false, false, null, state.message)
            }
            if (!state.permissionGranted) {
                coreStartSession.markTerminal()
                lastStage = "permission-required"
                lastDetail = state.message
                return BootstrapResult(true, true, false, null, state.message)
            }
            if (!state.privileged) {
                coreStartSession.markTerminal()
                lastStage = "invalid-shizuku-uid"
                lastDetail = state.message
                return BootstrapResult(true, false, false, state.uid, state.message)
            }
            if (coreStartSession.isActive()) {
                ensureSettlementObserver(token)
                lastStage = "core-start-already-active"
                lastDetail = "the settlement observer owns this start"
                return BootstrapResult(
                    true,
                    false,
                    false,
                    state.uid,
                    "Shizuku CORE 启动仍在继续；认证就绪后会广播 core-ready · ${diagnosticSummary()}",
                )
            }

            if (remainingMs(deadline) < 250L) {
                lastStage = "budget-exhausted-before-bind"
                return BootstrapResult(true, false, false, state.uid, "Shizuku CORE 启动预算已耗尽（bind 前） · ${diagnosticSummary()}")
            }
            coreStartSession.beginAuthorization()
            val remote = connectUserService(remainingMs(deadline))
                ?: return pendingBootstrap(
                    token,
                    state.uid,
                    "Shizuku CORE UserService 绑定仍在进行；晚到连接会继续触发恢复 · ${diagnosticSummary()}",
                )

            val uidBudget = minOf(650L, remainingMs(deadline))
            if (uidBudget < 150L) {
                lastStage = "budget-exhausted-before-uid"
                return pendingBootstrap(token, state.uid, "Shizuku CORE 仍在启动（uid 观察窗口结束） · ${diagnosticSummary()}")
            }
            val uidCall = callRemoteBounded("user-service-uid", uidBudget) { remote.uid }
            val remoteUid = uidCall.value
            if (uidCall.failure != null) {
                if (uidCall.timedOut) {
                    return pendingBootstrap(
                        token,
                        remoteUid ?: state.uid,
                        "Shizuku UserService UID 查询仍在进行：${uidCall.failure} · ${diagnosticSummary()}",
                    )
                }
                coreStartSession.markTerminal()
                return BootstrapResult(
                    true,
                    false,
                    false,
                    remoteUid ?: state.uid,
                    "Shizuku UserService UID 查询失败：${uidCall.failure} · ${diagnosticSummary()}",
                )
            }
            if (remoteUid != 0 && remoteUid != android.os.Process.SHELL_UID) {
                lastStage = "invalid-user-service-uid"
                lastDetail = "uid=${remoteUid ?: "?"}"
                coreStartSession.markTerminal()
                return BootstrapResult(true, false, false, remoteUid, "Shizuku CORE UserService uid=${remoteUid ?: "?"} 无效")
            }

            val startBudget = minOf(900L, remainingMs(deadline))
            if (startBudget < 150L) {
                lastStage = "budget-exhausted-before-start"
                return pendingBootstrap(token, remoteUid, "Shizuku CORE 仍在启动（start 观察窗口结束） · ${diagnosticSummary()}")
            }
            var startReply = "start request already pending"
            if (coreStartSession.phase() == CoreStartSession.Phase.WAITING_BIND) {
                coreStartSession.markStartRequested()
            }
            if (coreStartSession.phase() == CoreStartSession.Phase.STARTING) {
                val startCall = callRemoteBounded("core-start-request", startBudget) {
                    remote.requestCoreStart(token)
                }
                if (startCall.failure != null) {
                    if (!startCall.timedOut) {
                        coreStartSession.markTerminal()
                        return BootstrapResult(
                            true,
                            false,
                            false,
                            remoteUid,
                            "Shizuku CORE 启动请求失败：${startCall.failure} · ${diagnosticSummary()}",
                        )
                    }
                    startReply = "启动请求未在 ${startBudget}ms 内确认，继续观察后台生命周期"
                } else {
                    startReply = startCall.value.orEmpty().ifBlank { "EMPTY core start reply" }
                    if (startReply.startsWith("ERR ")) {
                        coreStartSession.markTerminal()
                        return BootstrapResult(
                            true,
                            false,
                            false,
                            remoteUid,
                            "$startReply · ${diagnosticSummary()}",
                        )
                    }
                }
            }

            val awaitBudget = minOf(15_000L, remainingMs(deadline))
            if (awaitBudget < 250L) {
                lastStage = "budget-exhausted-before-observe"
                return pendingBootstrap(token, remoteUid, "Shizuku CORE 仍在启动（就绪观察窗口结束） · ${diagnosticSummary()}")
            }
            val stateCall = callRemoteBounded("core-await-state", awaitBudget + 500L) {
                remote.awaitCoreState(awaitBudget.toInt())
            }
            if (stateCall.failure != null) {
                if (stateCall.timedOut) {
                    lastStage = "core-state-wait-pending"
                    lastDetail = stateCall.failure.orEmpty()
                    return pendingBootstrap(
                        token,
                        remoteUid,
                        "$startReply · UserService 状态等待仍在进行：${stateCall.failure} · ${diagnosticSummary()}",
                    )
                }
                coreStartSession.markTerminal()
                resetUserService("core-state-wait-failed", force = true)
                lastStage = "core-state-wait-failed"
                lastDetail = stateCall.failure.orEmpty()
                return BootstrapResult(
                    true,
                    false,
                    false,
                    remoteUid,
                    "$startReply · UserService 状态等待失败：${stateCall.failure} · ${diagnosticSummary()}",
                )
            }
            val observed = stateCall.value.orEmpty()
            lastDetail = "start=$startReply remote=$observed"
            if (!isReadyCoreState(observed)) {
                if (!isTerminalCoreState(observed)) {
                    lastStage = "core-start-pending"
                    return pendingBootstrap(
                        token,
                        remoteUid,
                        "$startReply · CORE 仍在启动 · UserService=$observed",
                    )
                }
                coreStartSession.markTerminal()
                lastStage = "core-start-terminal"
                return BootstrapResult(
                    true,
                    false,
                    false,
                    remoteUid,
                    "$startReply · CORE 未就绪 · UserService=$observed",
                )
            }

            val ping = PrivilegedCoreClient(appContext).ping(500)
            if (!ping.success) {
                coreStartSession.markTerminal()
                resetUserService("core-ready-auth-failed", force = true)
                lastStage = "core-ready-auth-failed"
                lastDetail = ping.response
                return BootstrapResult(
                    true,
                    false,
                    false,
                    remoteUid,
                    "UserService 报告 ready，但本地认证 ping 失败：${ping.response} · UserService=$observed",
                )
            }
            coreStartSession.markReady()
            lastStage = "core-ready"
            lastDetail = "uid=$remoteUid $startReply ${ping.response}"
            return BootstrapResult(
                true,
                false,
                true,
                remoteUid,
                "Shizuku CORE_READY · uid=$remoteUid · $startReply · ${ping.response}",
            )
        }
    }

            fun runBinderFreeform(
        packageName: String,
        bounds: Rect,
        timeoutMs: Long = 6_000L,
    ): ShellCommandResult {
        val state = status()
        if (!state.binderAlive) return ShellCommandResult(false, null, "", state.message)
        if (!state.permissionGranted) return ShellCommandResult(false, null, "", state.message)
        if (!state.privileged) return ShellCommandResult(false, state.uid, "", state.message)
        if (!DesktopCoreNative.adbValidPackage(packageName) || bounds.width() <= 0 || bounds.height() <= 0) {
            return ShellCommandResult(false, state.uid, "", "Binder freeform 参数无效")
        }

        val remote = connectUserService(minOf(2_000L, timeoutMs.coerceAtLeast(250L)))
            ?: return ShellCommandResult(false, state.uid, "", "Shizuku UserService 连接失败 · ${diagnosticSummary()}")
        val uidCall = callRemoteBounded("window-binder-uid", 650L) { remote.uid }
        val remoteUid = uidCall.value ?: state.uid
        if (uidCall.failure != null || (remoteUid != 0 && remoteUid != android.os.Process.SHELL_UID)) {
            return ShellCommandResult(false, remoteUid, "", "Shizuku UserService uid=${remoteUid ?: "?"} 无效 · ${uidCall.failure.orEmpty()}")
        }

        val boundedTimeout = timeoutMs.coerceIn(500L, 15_000L)
        val call = callRemoteBounded("window-binder-freeform", boundedTimeout + 500L) {
            remote.controlFreeformTask(
                packageName,
                bounds.left.coerceAtLeast(0),
                bounds.top.coerceAtLeast(0),
                bounds.right.coerceAtLeast(1),
                bounds.bottom.coerceAtLeast(1),
            )
        }
        val reply = call.value.orEmpty()
        if (call.failure != null) {
            return ShellCommandResult(false, remoteUid, reply, "Shizuku Binder RPC 失败：${call.failure}")
        }
        return ShellCommandResult(
            success = reply.startsWith("OK "),
            uid = remoteUid,
            output = reply,
            message = reply.ifBlank { "Binder freeform 返回空响应" },
        )
    }

    fun runShellCommand(command: String, timeoutMs: Long = 4_000L): ShellCommandResult {
        val safeCommand = command.trim()
        if (safeCommand.isEmpty() || safeCommand.length > 4096) {
            return ShellCommandResult(false, null, "", "Shizuku shell 命令为空或过长")
        }
        val state = status()
        if (!state.binderAlive) return ShellCommandResult(false, null, "", state.message)
        if (!state.permissionGranted) return ShellCommandResult(false, null, "", state.message)
        if (!state.privileged) return ShellCommandResult(false, state.uid, "", state.message)

        val remote = connectUserService(minOf(2_000L, timeoutMs.coerceAtLeast(250L)))
            ?: return ShellCommandResult(false, state.uid, "", "Shizuku UserService 连接失败 · ${diagnosticSummary()}")
        val uidCall = callRemoteBounded("window-shell-uid", 650L) { remote.uid }
        val remoteUid = uidCall.value ?: state.uid
        if (uidCall.failure != null || (remoteUid != 0 && remoteUid != android.os.Process.SHELL_UID)) {
            return ShellCommandResult(false, remoteUid, "", "Shizuku UserService uid=${remoteUid ?: "?"} 无效 · ${uidCall.failure.orEmpty()}")
        }

        val boundedTimeout = timeoutMs.coerceIn(250L, 15_000L)
        val call = callRemoteBounded("window-shell", boundedTimeout + 500L) {
            remote.execShell(safeCommand, boundedTimeout.toInt())
        }
        val reply = call.value.orEmpty()
        if (call.failure != null) {
            return ShellCommandResult(false, remoteUid, reply, "Shizuku shell RPC 失败：${call.failure}")
        }
        if (reply.startsWith("TIMEOUT")) {
            return ShellCommandResult(false, remoteUid, reply.removePrefix("TIMEOUT").trim(), "Shizuku shell 超时")
        }
        val firstLine = reply.lineSequence().firstOrNull().orEmpty()
        val rc = firstLine.removePrefix("RC=").takeIf { firstLine.startsWith("RC=") }?.toIntOrNull()
        val body = reply.lineSequence().drop(1).joinToString("\n").trim()
        return ShellCommandResult(
            success = rc == 0,
            uid = remoteUid,
            output = body,
            message = if (rc == 0) body.ifBlank { "OK" } else "shell exit=${rc ?: "?"}${body.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()}",
        )
    }

    fun resetUserService(reason: String, force: Boolean = false): Boolean {
        if (!force && !coreStartSession.resetAllowed(force = false)) {
            lastStage = "user-service-reset-deferred"
            lastDetail = "$reason while coreStart=${coreStartSession.phase()}"
            return false
        }
        coreStartSession.markTerminal()
        lastStage = "user-service-reset"
        lastDetail = reason.take(600)
        val latch: CountDownLatch
        synchronized(connectionLock) {
            if (resetPending) {
                lastStage = "user-service-reset-pending"
                lastDetail = "$reason ignored; another unbind is still running"
                return false
            }
            service = null
            CoreLocalTransport.setSocketBroker(null)
            binding = false
            bindLatch?.countDown()
            bindLatch = null
            resetPending = true
            latch = CountDownLatch(1)
            resetLatch = latch
        }
        Thread(
            {
                try {
                    runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
                } finally {
                    synchronized(connectionLock) {
                        resetPending = false
                        if (resetLatch === latch) resetLatch = null
                    }
                    latch.countDown()
                }
            },
            "Androiddesktop-shizuku-reset",
        ).apply { isDaemon = true }.start()
        return true
    }

    // Reconnect to the authorized daemon without asking for permission or
    // restarting a core that may still own live displays.
    internal fun reconnectSurfaceService(): Boolean =
        status().permissionGranted && connectUserService(2_000L) != null

    private fun connectUserService(timeoutMs: Long): IShizukuCoreService? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(1L))
        service?.takeIf { runCatching { it.asBinder().isBinderAlive }.getOrDefault(false) }?.let {
            lastStage = "user-service-reused"
            return it
        }

        if (resetPending) {
            val resetWait = resetLatch
            if (resetWait == null) {
                lastStage = "user-service-reset-pending"
                lastDetail = "unbind transition is completing"
                return null
            }
            lastStage = "user-service-waiting-reset"
            val remaining = remainingMs(deadline)
            val completed = try {
                resetWait.await(remaining, TimeUnit.MILLISECONDS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                lastStage = "user-service-reset-interrupted"
                false
            }
            if (!completed) {
                lastStage = "user-service-reset-pending"
                lastDetail = "unbind still running; wait continues on next observation"
                return null
            }
            return connectUserService(remainingMs(deadline).coerceAtLeast(1L))
        }

        val latch: CountDownLatch
        synchronized(connectionLock) {
            service?.takeIf { runCatching { it.asBinder().isBinderAlive }.getOrDefault(false) }?.let {
                lastStage = "user-service-reused"
                return it
            }
            if (!binding) {
                binding = true
                lastStage = "user-service-binding"
                lastDetail = "timeoutMs=$timeoutMs"
                val requestLatch = CountDownLatch(1)
                bindLatch = requestLatch
                // The Shizuku bind transaction may wait on an existing UserService. Keep it
                // outside the caller's observation window, just like the core startup job.
                Thread({
                    runCatching { Shizuku.bindUserService(userServiceArgs, serviceConnection) }
                        .onFailure { error ->
                            synchronized(connectionLock) {
                                if (bindLatch !== requestLatch) return@synchronized
                                binding = false
                                lastStage = "user-service-bind-error"
                                lastDetail = "${error.javaClass.simpleName}: ${error.message}"
                                requestLatch.countDown()
                                coreStartSession.markTerminal()
                            }
                        }
                }, "Androiddesktop-shizuku-bind").apply { isDaemon = true }.start()
            }
            latch = bindLatch ?: CountDownLatch(0)
        }
        val signaled = try {
            latch.await(remainingMs(deadline).coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            lastStage = "user-service-bind-interrupted"
            false
        }
        val connected = service?.takeIf { runCatching { it.asBinder().isBinderAlive }.getOrDefault(false) }
        if (connected != null) return connected
        if (!signaled) {
            lastStage = "user-service-bind-pending"
            lastDetail = "binding remains attached; next observation waits on the same callback"
        }
        return null
    }

    private fun isTerminalCoreState(state: String): Boolean =
        state.contains("stage=thread-exited") ||
            state.contains("stage=start-error") ||
            state.contains("stage=root-process-exited") ||
            state.contains("stage=start-interrupted") ||
            state.contains("start=TERMINAL")

    private fun isReadyCoreState(state: String): Boolean =
        state.contains("start=READY") ||
            state.contains("stage=ready-existing") ||
            state.contains("stage=ready-started") ||
            state.contains("stage=ready-root-process")

    private fun pendingBootstrap(token: String, uid: Int?, message: String): BootstrapResult {
        when (coreStartSession.phase()) {
            CoreStartSession.Phase.READY -> {
                val ping = PrivilegedCoreClient(appContext).ping(350)
                return BootstrapResult(true, false, ping.success, uid, ping.response)
            }
            CoreStartSession.Phase.TERMINAL ->
                return BootstrapResult(true, false, false, uid, "Shizuku CORE 启动失败 · ${diagnosticSummary()}")
            else -> Unit
        }
        ensureSettlementObserver(token)
        return BootstrapResult(true, false, false, uid, message)
    }

    /**
     * Keeps observing after the caller's observation window ends. The readiness broadcast is
     * emitted only after a local authenticated ping succeeds, including for late UserService binds.
     */
    private fun ensureSettlementObserver(token: String) {
        if (!coreStartSession.isActive()) return
        synchronized(settlementLock) {
            if (settlementObserver?.isAlive == true) return
            settlementObserver = Thread(
                { observeSettlement(token) },
                "Androiddesktop-shizuku-settlement",
            ).apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY
            }.also { it.start() }
        }
    }

    private fun observeSettlement(token: String) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CORE_START_OBSERVATION_TIMEOUT_MS)
        while (coreStartSession.isActive() && System.nanoTime() < deadline) {
            if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
                lastStage = "settlement-shizuku-unavailable"
                lastDetail = "Shizuku binder is not alive"
                coreStartSession.markTerminal()
                return
            }
            val remote = connectUserService(2_000L)
            if (remote == null) {
                if (!pause(150L)) return
                continue
            }
            if (coreStartSession.phase() == CoreStartSession.Phase.WAITING_BIND) {
                coreStartSession.markStartRequested()
            }
            if (coreStartSession.phase() == CoreStartSession.Phase.STARTING) {
                val start = callRemoteBounded("settlement-start", 2_000L) {
                    remote.requestCoreStart(token)
                }
                if (start.failure == null && start.value.orEmpty().startsWith("ERR ")) {
                    lastStage = "settlement-start-error"
                    lastDetail = start.value.orEmpty()
                    coreStartSession.markTerminal()
                    return
                }
            }
            if (!coreStartSession.isActive()) return

            val remaining = TimeUnit.NANOSECONDS.toMillis((deadline - System.nanoTime()).coerceAtLeast(0L))
            val awaitBudget = minOf(15_000L, remaining)
            if (awaitBudget < 250L) break
            val stateCall = callRemoteBounded("settlement-await", awaitBudget + 500L) {
                remote.awaitCoreState(awaitBudget.toInt())
            }
            if (stateCall.failure != null) {
                if (!pause(150L)) return
                continue
            }
            val observed = stateCall.value.orEmpty()
            if (isReadyCoreState(observed)) {
                val ping = PrivilegedCoreClient(appContext).ping(500)
                if (ping.success) {
                    lastStage = "settlement-core-ready"
                    lastDetail = ping.response
                    coreStartSession.markReady()
                    return
                }
                if (!pause(150L)) return
                continue
            }
            if (isTerminalCoreState(observed)) {
                lastStage = "settlement-core-terminal"
                lastDetail = observed
                coreStartSession.markTerminal()
                return
            }
            if (!pause(100L)) return
        }
        if (coreStartSession.isActive()) {
            lastStage = "settlement-observation-timeout"
            lastDetail = "core startup exceeded ${CORE_START_OBSERVATION_TIMEOUT_MS}ms"
            coreStartSession.markTerminal()
            resetUserService("core-start-observation-timeout", force = true)
        }
    }

    private fun pause(ms: Long): Boolean = try {
        Thread.sleep(ms)
        true
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    private data class BoundedCall<T>(
        val value: T? = null,
        val failure: String? = null,
        val timedOut: Boolean = false,
    )

    private fun <T> callRemoteBounded(label: String, timeoutMs: Long, block: () -> T): BoundedCall<T> {
        lastStage = "$label-call"
        lastDetail = "timeoutMs=$timeoutMs"
        val task = FutureTask(Callable { block() })
        val worker = Thread(task, "Androiddesktop-shizuku-call-${remoteCallSequence.getAndIncrement()}").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
        worker.start()
        return try {
                        val value = task.get(timeoutMs.coerceIn(100L, 15_500L), TimeUnit.MILLISECONDS)
            lastStage = "$label-returned"
            lastDetail = "ok"
            BoundedCall(value = value)
        } catch (timeout: TimeoutException) {
            task.cancel(true)
            lastStage = "$label-timeout"
            lastDetail = "$label exceeded ${timeoutMs}ms"
            BoundedCall(failure = "$label 超过 ${timeoutMs}ms 未返回", timedOut = true)
        } catch (interrupted: InterruptedException) {
            task.cancel(true)
            Thread.currentThread().interrupt()
            lastStage = "$label-interrupted"
            lastDetail = "caller interrupted"
            BoundedCall(failure = "$label 等待被中断")
        } catch (error: Throwable) {
            val cause = if (error is java.util.concurrent.ExecutionException) error.cause ?: error else error
            lastStage = "$label-error"
            lastDetail = "${cause.javaClass.simpleName}: ${cause.message}"
            BoundedCall(failure = "${cause.javaClass.simpleName}: ${cause.message}")
        }
    }

    private fun remainingMs(deadlineNanos: Long): Long =
        TimeUnit.NANOSECONDS.toMillis((deadlineNanos - System.nanoTime()).coerceAtLeast(0L))


        companion object {
        const val REQUEST_PERMISSION_CODE = 0x5348
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val USER_SERVICE_TAG = "androiddesktop_privileged_core"
        private const val USER_SERVICE_PROTOCOL_VERSION = 9

        const val OFFICIAL_SETUP_URL = "https://shizuku.rikka.app/zh-hans/guide/setup/"
        const val OFFICIAL_DOWNLOAD_URL = "https://shizuku.rikka.app/download/"

        @Volatile
        private var instance: ShizukuCoreBridge? = null

        fun get(context: Context): ShizukuCoreBridge = instance ?: synchronized(this) {
            instance ?: ShizukuCoreBridge(context).also { instance = it }
        }
    }
}

internal const val CORE_START_OBSERVATION_TIMEOUT_MS = 90_000L

internal class CoreStartSession(
    private val onAvailability: (String) -> Unit,
) {
    enum class Phase {
        IDLE,
        WAITING_BIND,
        STARTING,
        READY,
        TERMINAL,
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    @Volatile
    private var current = Phase.IDLE

    private var userServiceConnectedAnnounced = false

    fun beginAuthorization(): Boolean {
        lock.lock()
        try {
            if (current == Phase.WAITING_BIND || current == Phase.STARTING) return false
            current = Phase.WAITING_BIND
            userServiceConnectedAnnounced = false
            changed.signalAll()
            return true
        } finally {
            lock.unlock()
        }
    }

    fun onUserServiceConnected(): Boolean {
        var announce = false
        lock.lock()
        try {
            if (
                !userServiceConnectedAnnounced &&
                (current == Phase.WAITING_BIND || current == Phase.STARTING)
            ) {
                userServiceConnectedAnnounced = true
                current = Phase.STARTING
                changed.signalAll()
                announce = true
            }
        } finally {
            lock.unlock()
        }
        if (announce) onAvailability("user-service-connected")
        return announce
    }

    fun markStartRequested() {
        lock.lock()
        try {
            if (current == Phase.WAITING_BIND) current = Phase.STARTING
            changed.signalAll()
        } finally {
            lock.unlock()
        }
    }

    fun markReady(): Boolean {
        val transitioned: Boolean
        lock.lock()
        try {
            transitioned = current != Phase.READY
            current = Phase.READY
            changed.signalAll()
        } finally {
            lock.unlock()
        }
        if (transitioned) onAvailability("core-ready")
        return transitioned
    }

    fun markTerminal(): Boolean {
        val transitioned: Boolean
        val wasActive: Boolean
        lock.lock()
        try {
            if (current == Phase.READY) return false
            wasActive = current == Phase.WAITING_BIND || current == Phase.STARTING
            transitioned = current != Phase.TERMINAL
            current = Phase.TERMINAL
            changed.signalAll()
        } finally {
            lock.unlock()
        }
        if (transitioned && wasActive) onAvailability("core-start-failed")
        return transitioned
    }

    fun phase(): Phase = current

    fun isActive(): Boolean = current == Phase.WAITING_BIND || current == Phase.STARTING

    fun resetAllowed(force: Boolean): Boolean {
        if (force) return true
        lock.lock()
        return try {
            current != Phase.WAITING_BIND && current != Phase.STARTING
        } finally {
            lock.unlock()
        }
    }
}
