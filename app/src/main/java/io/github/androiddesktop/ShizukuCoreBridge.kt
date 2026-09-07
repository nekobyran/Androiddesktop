package io.github.androiddesktop

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger


/**
 * Preferred privileged-core bootstrap path.
 *
 * If Shizuku/Sui is already running and Androiddesktop has been authorized, no Wireless ADB
 * discovery/connect is performed here. A Shizuku UserService starts the same ShellCoreMain as
 * uid 2000/root and the existing authenticated loopback protocol takes over from there.
 */
class ShizukuCoreBridge private constructor(context: Context) {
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

    data class FreeformResult(
        val available: Boolean,
        val permissionRequired: Boolean,
        val success: Boolean,
        val uid: Int?,
        val taskId: Int?,
        val message: String,
    )

    private val appContext = context.applicationContext
    private val connectionLock = Any()

    @Volatile
    private var service: IShizukuCoreService? = null

    @Volatile
    private var binding = false

        @Volatile
    private var bindLatch: CountDownLatch? = null

    @Volatile
    private var lastStage: String = "idle"

    @Volatile
    private var lastDetail: String = ""

    private val remoteCallSequence = AtomicInteger(1)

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
            .version(version)

    }

        private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = binder?.let(IShizukuCoreService.Stub::asInterface)
            binding = false
            lastStage = if (binder != null) "user-service-connected" else "user-service-null-binder"
            lastDetail = name?.flattenToShortString().orEmpty()
            bindLatch?.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            binding = false
            lastStage = "user-service-disconnected"
            lastDetail = name?.flattenToShortString().orEmpty()
            bindLatch?.countDown()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        service = null
        binding = false
        lastStage = "shizuku-binder-dead"
        lastDetail = "Shizuku service binder died"
        bindLatch?.countDown()
    }


    init {
        runCatching { Shizuku.addBinderDeadListener(binderDeadListener) }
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

        fun launchFreeform(
        packageName: String,
        width: Int,
        height: Int,
        multiple: Boolean = true,
        timeoutMs: Long = 5_000L,
    ): FreeformResult {
        val state = status()
        lastStage = "freeform-start"
        lastDetail = "package=$packageName size=${width}x$height"
        if (!state.binderAlive) {
            lastStage = "freeform-shizuku-unavailable"
            lastDetail = state.message
            return FreeformResult(false, false, false, null, null, state.message)
        }
        if (!state.permissionGranted) {
            lastStage = "freeform-permission-required"
            lastDetail = state.message
            return FreeformResult(true, true, false, null, null, state.message)
        }
        if (!state.privileged) {
            lastStage = "freeform-invalid-uid"
            lastDetail = state.message
            return FreeformResult(true, false, false, state.uid, null, state.message)
        }
        val remote = connectUserService(minOf(2_000L, timeoutMs.coerceAtLeast(500L)))
            ?: return FreeformResult(true, false, false, state.uid, null, "Shizuku UserService 连接失败 · ${diagnosticSummary()}")
        val call = callRemoteBounded("freeform-launch", timeoutMs.coerceIn(500L, 5_000L)) {
            remote.launchFreeform(packageName, width, height, multiple)
        }
        if (call.failure != null) {
            lastStage = "freeform-call-failed"
            lastDetail = call.failure
            return FreeformResult(true, false, false, state.uid, null, "Shizuku freeform 调用失败：${call.failure}")
        }
        val reply = call.value.orEmpty().ifBlank { "ERR empty freeform reply" }
        val success = reply.startsWith("OK")
        val taskId = FREEFORM_TASK_PATTERN.find(reply)?.groupValues?.getOrNull(1)?.toIntOrNull()
        lastStage = if (success) "freeform-ready" else "freeform-rejected"
        lastDetail = reply.take(600)
        return FreeformResult(true, false, success, state.uid, taskId, reply)
    }

    fun resizeFreeformTask(
        taskId: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        timeoutMs: Long = 3_000L,
    ): FreeformResult {
        val state = status()
        if (!state.privileged) {
            return FreeformResult(state.binderAlive, !state.permissionGranted, false, state.uid, taskId, state.message)
        }
        val remote = connectUserService(minOf(1_500L, timeoutMs.coerceAtLeast(500L)))
            ?: return FreeformResult(true, false, false, state.uid, taskId, "Shizuku UserService 连接失败")
        val call = callRemoteBounded("freeform-resize", timeoutMs.coerceIn(500L, 4_000L)) {
            remote.resizeTask(taskId, left, top, right, bottom)
        }
        val reply = call.value.orEmpty().ifBlank { call.failure ?: "ERR empty resize reply" }
        val success = call.failure == null && reply.startsWith("OK")
        return FreeformResult(true, false, success, state.uid, taskId, reply)
    }

    fun focusFreeformTask(taskId: Int, timeoutMs: Long = 2_500L): FreeformResult =
        taskControl("freeform-focus", taskId, timeoutMs) { remote, id -> remote.focusTask(id) }

    fun minimizeFreeformTask(taskId: Int, timeoutMs: Long = 2_500L): FreeformResult =
        taskControl("freeform-minimize", taskId, timeoutMs) { remote, id -> remote.moveTaskToBack(id) }

        fun removeFreeformTask(taskId: Int, timeoutMs: Long = 2_500L): FreeformResult =
        taskControl("freeform-remove", taskId, timeoutMs) { remote, id -> remote.removeTask(id) }

    fun queryFreeformTask(taskId: Int, timeoutMs: Long = 2_500L): FreeformResult =
        taskControl("freeform-query", taskId, timeoutMs) { remote, id -> remote.queryTask(id) }

    private fun taskControl(
        label: String,
        taskId: Int,
        timeoutMs: Long,
        call: (IShizukuCoreService, Int) -> String,
    ): FreeformResult {
        if (taskId < 0) return FreeformResult(false, false, false, status().uid, taskId, "taskId 无效")
        val state = status()
        if (!state.privileged) {
            return FreeformResult(state.binderAlive, !state.permissionGranted, false, state.uid, taskId, state.message)
        }
        val remote = connectUserService(minOf(1_500L, timeoutMs.coerceAtLeast(500L)))
            ?: return FreeformResult(true, false, false, state.uid, taskId, "Shizuku UserService 连接失败")
        val result = callRemoteBounded(label, timeoutMs.coerceIn(500L, 3_000L)) { call(remote, taskId) }
        val reply = result.value.orEmpty().ifBlank { result.failure ?: "ERR empty task control reply" }
        val success = result.failure == null && reply.startsWith("OK")
        lastStage = if (success) "$label-ready" else "$label-failed"
        lastDetail = reply.take(600)
        return FreeformResult(true, false, success, state.uid, taskId, reply)
    }
    fun diagnosticSummary(): String {
        val serviceAlive = service?.let { runCatching { it.asBinder().isBinderAlive }.getOrDefault(false) } == true
        return "stage=$lastStage binding=$binding serviceAlive=$serviceAlive detail=${lastDetail.ifBlank { "none" }.take(600)}"
    }

    fun bootstrapCore(token: String, timeoutMs: Long = 4_000L): BootstrapResult {
        val budgetMs = timeoutMs.coerceIn(2_000L, 6_000L)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs)
        lastStage = "bootstrap-start"
        lastDetail = "budgetMs=$budgetMs"

        val existing = PrivilegedCoreClient(appContext).ping(350)
        if (existing.success) {
            lastStage = "core-ready-existing"
            lastDetail = existing.response
            return BootstrapResult(true, false, true, status().uid, "检测到已运行 CORE · ${existing.response}")
        }

        val state = status()
        if (!state.binderAlive) {
            lastStage = "shizuku-unavailable"
            lastDetail = state.message
            return BootstrapResult(false, false, false, null, state.message)
        }
        if (!state.permissionGranted) {
            lastStage = "permission-required"
            lastDetail = state.message
            return BootstrapResult(true, true, false, null, state.message)
        }
        if (!state.privileged) {
            lastStage = "invalid-shizuku-uid"
            lastDetail = state.message
            return BootstrapResult(true, false, false, state.uid, state.message)
        }

        val bindBudget = minOf(2_000L, remainingMs(deadline))
        if (bindBudget < 250L) {
            lastStage = "budget-exhausted-before-bind"
            return BootstrapResult(true, false, false, state.uid, "Shizuku CORE 启动预算已耗尽（bind 前） · ${diagnosticSummary()}")
        }
        val remote = connectUserService(bindBudget)
            ?: return BootstrapResult(true, false, false, state.uid, "Shizuku CORE UserService 连接失败/超时 · ${diagnosticSummary()}")

        val uidBudget = minOf(650L, remainingMs(deadline))
        if (uidBudget < 150L) {
            lastStage = "budget-exhausted-before-uid"
            return BootstrapResult(true, false, false, state.uid, "Shizuku CORE 启动预算已耗尽（uid 前） · ${diagnosticSummary()}")
        }
        val uidCall = callRemoteBounded("user-service-uid", uidBudget) { remote.uid }
        val remoteUid = uidCall.value
        if (uidCall.failure != null) {
            return BootstrapResult(true, false, false, remoteUid ?: state.uid, "Shizuku UserService UID 查询失败：${uidCall.failure} · ${diagnosticSummary()}")
        }
        if (remoteUid != 0 && remoteUid != android.os.Process.SHELL_UID) {
            lastStage = "invalid-user-service-uid"
            lastDetail = "uid=${remoteUid ?: "?"}"
            return BootstrapResult(true, false, false, remoteUid, "Shizuku CORE UserService uid=${remoteUid ?: "?"} 无效")
        }

        val startBudget = minOf(2_800L, remainingMs(deadline))
        if (startBudget < 250L) {
            lastStage = "budget-exhausted-before-start"
            return BootstrapResult(true, false, false, remoteUid, "Shizuku CORE 启动预算已耗尽（start 前） · ${diagnosticSummary()}")
        }
        val startCall = callRemoteBounded("core-start-binder", startBudget) { remote.startCore(token) }
        if (startCall.failure != null) {
            if (startCall.timedOut) resetUserService("core-start-binder-timeout")
            return BootstrapResult(
                true,
                false,
                false,
                remoteUid,
                "Shizuku CORE Binder 启动失败：${startCall.failure} · ${diagnosticSummary()}",
            )
        }
        val startReply = startCall.value.orEmpty().ifBlank { "EMPTY startCore reply" }

        val coreClient = PrivilegedCoreClient(appContext)
        var ping = coreClient.ping(250)
        while (!ping.success && remainingMs(deadline) > 120L) {
            try {
                Thread.sleep(60L)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                lastStage = "core-ping-interrupted"
                return BootstrapResult(true, false, false, remoteUid, "等待 Shizuku CORE 时线程被中断")
            }
                        ping = coreClient.ping(minOf(250L, remainingMs(deadline)).coerceAtLeast(80L).toInt())
        }
        return if (ping.success) {
            lastStage = "core-ready"
            lastDetail = "uid=$remoteUid $startReply ${ping.response}"
            BootstrapResult(true, false, true, remoteUid, "Shizuku CORE_READY · uid=$remoteUid · $startReply · ${ping.response}")
        } else {
            val stateBudget = minOf(450L, remainingMs(deadline).coerceAtLeast(150L))
            val remoteState = callRemoteBounded("core-state", stateBudget) { remote.coreState }
            lastStage = "core-ping-failed"
            lastDetail = "start=$startReply ping=${ping.response} remote=${remoteState.value ?: remoteState.failure ?: "unknown"}"
            BootstrapResult(true, false, false, remoteUid, "$startReply · CORE ping=${ping.response} · UserService=${remoteState.value ?: remoteState.failure ?: "unknown"}")
        }
    }

    fun resetUserService(reason: String) {
        lastStage = "user-service-reset"
        lastDetail = reason.take(600)
        synchronized(connectionLock) {
            service = null
            binding = false
            bindLatch?.countDown()
            bindLatch = null
        }
        Thread(
            {
                runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
            },
            "Androiddesktop-shizuku-reset",
        ).apply { isDaemon = true }.start()
    }

    private fun connectUserService(timeoutMs: Long): IShizukuCoreService? {
        service?.takeIf { runCatching { it.asBinder().isBinderAlive }.getOrDefault(false) }?.let {
            lastStage = "user-service-reused"
            return it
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
                bindLatch = CountDownLatch(1)
                runCatching { Shizuku.bindUserService(userServiceArgs, serviceConnection) }
                    .onFailure { error ->
                        binding = false
                        lastStage = "user-service-bind-error"
                        lastDetail = "${error.javaClass.simpleName}: ${error.message}"
                        bindLatch?.countDown()
                    }
            }
            latch = bindLatch ?: CountDownLatch(0)
        }
        val signaled = try {
            latch.await(timeoutMs.coerceIn(250L, 4_000L), TimeUnit.MILLISECONDS)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            lastStage = "user-service-bind-interrupted"
            false
        }
        val connected = service?.takeIf { runCatching { it.asBinder().isBinderAlive }.getOrDefault(false) }
        if (connected != null) return connected
        if (!signaled) {
            lastStage = "user-service-bind-timeout"
            lastDetail = "no ServiceConnection callback within ${timeoutMs}ms"
            resetUserService("bind-timeout")
        }
        return null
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
                        val value = task.get(timeoutMs.coerceIn(100L, 6_000L), TimeUnit.MILLISECONDS)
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
        private val FREEFORM_TASK_PATTERN = Regex("taskId=(\\d+)")

        const val OFFICIAL_SETUP_URL = "https://shizuku.rikka.app/zh-hans/guide/setup/"
        const val OFFICIAL_DOWNLOAD_URL = "https://shizuku.rikka.app/download/"

        @Volatile
        private var instance: ShizukuCoreBridge? = null

        fun get(context: Context): ShizukuCoreBridge = instance ?: synchronized(this) {
            instance ?: ShizukuCoreBridge(context).also { instance = it }
        }
    }
}

