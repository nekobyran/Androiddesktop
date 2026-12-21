package io.github.androiddesktop

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder

enum class DesktopLockStyle(val key: String, val label: String) {
    Default("default", "默认"),
    Caelestia("caelestia", "Caelestia");

    companion object {
        fun fromKey(key: String?) = entries.firstOrNull { it.key == key } ?: Default
    }
}

/** This separate activity can cover the keyguard only for an explicitly requested lock.
 * Android owns the lock, credentials, retries and dismissal. No password fields or key capture. */
class DesktopLockActivity : AppCompatActivity() {
    private val guard by lazy { getSystemService(KeyguardManager::class.java) }
    private lateinit var scene: DesktopLockScene
    private lateinit var style: DesktopLockStyle
    private var preview = true
    private var observedLock = false
    private var requesting = false
    private var closing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preview = intent.getBooleanExtra(PREVIEW, true)
        val state = DesktopCustomizationStore(this).load()
        style = DesktopLockStyle.fromKey(savedInstanceState?.getString(STYLE) ?: state.lockStyle.key)
        observedLock = savedInstanceState?.getBoolean(OBSERVED) == true
        if (!preview) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
            else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        Material3Tokens.bind(this)
        DesktopTypography.configure(state.fonts)
        scene = DesktopLockScene(this, state, style, preview, ::unlock, ::close)
        setContentView(scene)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!scene.backToClock()) close()
            }
        })
        if (!preview && savedInstanceState == null && intent.getBooleanExtra(REQUEST, false)) {
            scene.post {
                if (!isFinishing && !isDestroyed && !guard.isKeyguardLocked) {
                    val accepted = DesktopWindowAccessibilityService.lockFromUserAction()
                    if (!accepted) scene.message("系统未能锁定，请按电源键")
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STYLE, style.key)
        outState.putBoolean(OBSERVED, observedLock)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        syncKeyguard()
        scene.start()
    }

    override fun onPause() {
        scene.pause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::scene.isInitialized) syncKeyguard()
    }

    private fun syncKeyguard() {
        if (preview || closing) return
        if (guard.isKeyguardLocked) {
            observedLock = true
            scene.message(if (guard.isDeviceLocked) "设备已锁定" else "系统锁屏")
        } else if (observedLock && !requesting) close()
        else scene.message("尚未锁定，请按电源键")
    }

    private fun unlock() {
        if (requesting || closing) return
        if (preview || !guard.isKeyguardLocked || Build.VERSION.SDK_INT < 26) {
            close()
            return
        }
        requesting = true
        guard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() {
                requesting = false
                close()
            }

            override fun onDismissCancelled() {
                requesting = false
                scene.backToClock()
                syncKeyguard()
            }

            override fun onDismissError() {
                requesting = false
                scene.message("无法打开系统验证，请返回系统锁屏")
            }
        })
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!event.hasNoModifiers()) return super.dispatchKeyEvent(event)
        val press = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        when (event.keyCode) {
            KeyEvent.KEYCODE_ESCAPE -> if (press && !scene.backToClock()) close()
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if (press) scene.activate()
            else -> return super.dispatchKeyEvent(event)
        }
        return true
    }

    private fun close() {
        if (closing || isFinishing) return
        closing = true
        scene.exit {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        private const val PREVIEW = "preview"
        private const val REQUEST = "request-system-lock"
        private const val STYLE = "style"
        private const val OBSERVED = "observed-lock"

        fun preview(context: Context) {
            context.startActivity(Intent(context, DesktopLockActivity::class.java).putExtra(PREVIEW, true))
        }

        fun confirmLock(context: Context) {
            if (!context.getSystemService(KeyguardManager::class.java).isDeviceSecure) {
                MaterialAlertDialogBuilder(context)
                    .setTitle("尚未设置安全锁屏")
                    .setMessage("请先在 Android 设置中选择 PIN 码、图案或密码。也可以只预览桌面锁屏样式。")
                    .setPositiveButton("系统安全设置") { _, _ -> context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
                    .setNeutralButton("仅预览") { _, _ -> preview(context) }
                    .setNegativeButton("取消", null).show()
                return
            }
            val automatic = DesktopWindowAccessibilityService.lockAvailable()
            MaterialAlertDialogBuilder(context)
                .setTitle(if (automatic) "锁定设备" else "使用电源键锁定")
                .setMessage(if (automatic)
                    "通过已启用的 Androiddesktop 无障碍服务请求系统锁定。唤醒后显示所选样式，身份验证仍由 Android 处理。"
                    else "当前不能直接锁定。打开所选样式后，请按电源键锁定设备。仅打开页面不会锁定设备。")
                .setPositiveButton(if (automatic) "锁定" else "打开锁屏页面") { _, _ ->
                    context.startActivity(Intent(context, DesktopLockActivity::class.java)
                        .putExtra(PREVIEW, false).putExtra(REQUEST, automatic))
                }
                .setNegativeButton("取消", null).show()
        }
    }
}
