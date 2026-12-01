package io.github.androiddesktop

import android.os.Handler
import android.os.Looper

/**
 * 进程内桥：让独立任务 [MobileWorkbenchActivity] 复用主桌面进程的窗口快照与切换能力。
 *
 * 仅在 MainActivity 存活期间注册；Activity 销毁时必须调用 clear()，避免持有已销毁的引用。
 */
object WorkbenchBridge {

    private var snapshotProvider: (() -> List<WorkbenchMobileModeView.MobileWindow>)? = null
    private var switchHandler: ((WorkbenchMobileModeView.SwitchRequest) -> Boolean)? = null
    private var embeddedObserver: (() -> Unit)? = null
    private val observers = mutableSetOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val publish = Runnable {
        embeddedObserver?.invoke()
        observers.toList().forEach { it() }
    }

    fun register(
        provider: (() -> List<WorkbenchMobileModeView.MobileWindow>)?,
        handler: (WorkbenchMobileModeView.SwitchRequest) -> Boolean,
        onChanged: () -> Unit,
    ) {
        snapshotProvider = provider
        switchHandler = handler
        embeddedObserver = onChanged
        windowsChanged()
    }

    fun clear() {
        snapshotProvider = null
        switchHandler = null
        embeddedObserver = null
        windowsChanged()
    }

    fun observe(listener: () -> Unit) {
        observers.add(listener)
    }

    fun stopObserving(listener: () -> Unit) {
        observers.remove(listener)
    }

    /** 批量发布同一轮窗口增删和截图完成事件，避免同步抓帧时重入。 */
    fun windowsChanged() {
        main.removeCallbacks(publish)
        main.post(publish)
    }

    fun snapshot(): List<WorkbenchMobileModeView.MobileWindow> =
        snapshotProvider?.invoke().orEmpty()

    fun switchTo(request: WorkbenchMobileModeView.SwitchRequest): Boolean =
        switchHandler?.invoke(request) == true
}
