package io.github.androiddesktop

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

    private val appContext = context.applicationContext
    private val connectionLock = Any()

    @Volatile
    private var service: IShizukuCoreService? = null

    @Volatile
    private var binding = false

    @Volatile
    private var bindLatch: CountDownLatch? = null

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
            .daemon(true)
            .processNameSuffix("desktop_core")
            .debuggable(debuggable)
            .version(version)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = binder?.let(IShizukuCoreService.Stub::asInterface)
            binding = false
            bindLatch?.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            binding = false
            bindLatch?.countDown()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        service = null
        binding = false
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

    fun bootstrapCore(token: String, timeoutMs: Long = 4_000L): BootstrapResult {
        val existing = PrivilegedCoreClient(appContext).ping(350)
        if (existing.success) {
            return BootstrapResult(true, false, true, status().uid, "检测到已运行 CORE · ${existing.response}")
        }

        val state = status()
        if (!state.binderAlive) {
            return BootstrapResult(false, false, false, null, state.message)
        }
        if (!state.permissionGranted) {
            return BootstrapResult(true, true, false, null, state.message)
        }
        if (!state.privileged) {
            return BootstrapResult(true, false, false, state.uid, state.message)
        }

        val remote = connectUserService(timeoutMs)
            ?: return BootstrapResult(true, false, false, state.uid, "Shizuku CORE UserService 连接超时")
        val remoteUid = runCatching { remote.uid }.getOrNull()
        if (remoteUid != 0 && remoteUid != android.os.Process.SHELL_UID) {
            return BootstrapResult(true, false, false, remoteUid, "Shizuku CORE UserService uid=${remoteUid ?: "?"} 无效")
        }
        val startReply = runCatching { remote.startCore(token) }
            .getOrElse { return BootstrapResult(true, false, false, remoteUid, "Shizuku CORE 启动调用失败：${it.javaClass.simpleName}: ${it.message}") }

        val coreClient = PrivilegedCoreClient(appContext)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceIn(1_000L, 8_000L))
        var ping = coreClient.ping(300)
        while (!ping.success && System.nanoTime() < deadline) {
            try {
                Thread.sleep(70L)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                return BootstrapResult(true, false, false, remoteUid, "等待 Shizuku CORE 时线程被中断")
            }
            ping = coreClient.ping(300)
        }
        return if (ping.success) {
            BootstrapResult(true, false, true, remoteUid, "Shizuku CORE_READY · uid=$remoteUid · $startReply · ${ping.response}")
        } else {
            BootstrapResult(true, false, false, remoteUid, "$startReply · CORE ping=${ping.response}")
        }
    }

    private fun connectUserService(timeoutMs: Long): IShizukuCoreService? {
        service?.takeIf { runCatching { it.asBinder().isBinderAlive }.getOrDefault(false) }?.let { return it }

        val latch: CountDownLatch
        synchronized(connectionLock) {
            service?.takeIf { runCatching { it.asBinder().isBinderAlive }.getOrDefault(false) }?.let { return it }
            if (!binding) {
                binding = true
                bindLatch = CountDownLatch(1)
                runCatching { Shizuku.bindUserService(userServiceArgs, serviceConnection) }
                    .onFailure {
                        binding = false
                        bindLatch?.countDown()
                    }
            }
            latch = bindLatch ?: CountDownLatch(0)
        }
        latch.await(timeoutMs.coerceIn(500L, 8_000L), TimeUnit.MILLISECONDS)
        return service?.takeIf { runCatching { it.asBinder().isBinderAlive }.getOrDefault(false) }
    }

    companion object {
        const val REQUEST_PERMISSION_CODE = 0x5348
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val OFFICIAL_SETUP_URL = "https://shizuku.rikka.app/zh-hans/guide/setup/"
        const val OFFICIAL_DOWNLOAD_URL = "https://shizuku.rikka.app/download/"

        @Volatile
        private var instance: ShizukuCoreBridge? = null

        fun get(context: Context): ShizukuCoreBridge = instance ?: synchronized(this) {
            instance ?: ShizukuCoreBridge(context).also { instance = it }
        }
    }
}
