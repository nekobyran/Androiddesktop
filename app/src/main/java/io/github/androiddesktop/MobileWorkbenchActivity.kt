package io.github.androiddesktop

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity

/**
 * 桌面菜单在独立任务栈中打开的工作台。
 * 窗口列表来自 [WorkbenchBridge.snapshot]，主显示区展示选中窗口的最后画面。
 * 点击缩略图会播放位置互换动效，随后切换桌面窗口并结束当前任务。
 */
class MobileWorkbenchActivity : FragmentActivity() {

    private lateinit var modeView: WorkbenchMobileModeView
    private lateinit var container: FrameLayout
    private var pendingSwitch: WorkbenchMobileModeView.SwitchRequest? = null
    private var finishingBySwitch = false
    private var renderedId: Int? = null
    private var renderedLabel: String? = null
    private var renderedThumbnail: Bitmap? = null
    private var renderedPending = false
    private var rendered = false
    private val snapshotChanged = ::refreshSnapshot

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        modeView = WorkbenchMobileModeView(this).apply {
            setCloseLabel(getString(R.string.mobile_workbench_return_desktop))
            restoreSelectedWindow(
                savedInstanceState?.takeIf { it.containsKey(SELECTED_WINDOW_ID) }?.getInt(SELECTED_WINDOW_ID),
            )
            setOnSwitchListener { request ->
                pendingSwitch = request.copy(destination = WorkbenchMobileModeView.SwitchDestination.RETURN_TO_DESKTOP)
            }
            setOnSwapEndListener {
                attachSelectedWindow()
                completeSwitch()
            }
            setOnCloseListener { openDesktop() }
        }
        container = FrameLayout(this).apply {
            setBackgroundColor(Material3Tokens.Surface)
            addView(
                modeView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        setContentView(container)
        modeView.open()
    }

    override fun onStart() {
        super.onStart()
        WorkbenchBridge.observe(snapshotChanged)
        refreshSnapshot()
    }

    override fun onStop() {
        WorkbenchBridge.stopObserving(snapshotChanged)
        super.onStop()
    }

    override fun onPause() {
        if (pendingSwitch != null) {
            pendingSwitch = null
            modeView.cancelSwitch()
            attachSelectedWindow()
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        modeView.selectedWindow()?.let { outState.putInt(SELECTED_WINDOW_ID, it.windowId) }
        super.onSaveInstanceState(outState)
    }

    private fun refreshSnapshot() {
        modeView.setWindows(WorkbenchBridge.snapshot())
        if (pendingSwitch == null) attachSelectedWindow()
    }

    /** 把选中窗口的最后一帧铺进主显示区，主区不再是纯色底。 */
    private fun attachSelectedWindow() {
        val selected = modeView.selectedWindow()
        val thumb = selected?.thumbnail
        val pending = selected?.thumbnailPending == true
        if (rendered && renderedId == selected?.windowId && renderedLabel == selected?.label &&
            renderedThumbnail === thumb && renderedPending == pending) return
        rendered = true
        renderedId = selected?.windowId
        renderedLabel = selected?.label
        renderedThumbnail = thumb
        renderedPending = pending
        if (thumb == null) {
            val placeholder = TextView(this).apply {
                text = getString(when {
                    selected == null -> R.string.mobile_workbench_empty
                    pending -> R.string.mobile_workbench_loading
                    else -> R.string.mobile_workbench_no_preview
                })
                setTextColor(Material3Tokens.OnSurfaceVariant)
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding((16 * resources.displayMetrics.density).toInt(), 0, (16 * resources.displayMetrics.density).toInt(), 0)
            }
            modeView.attachMainAreaContent(placeholder)
            return
        }
        val view = ImageView(this).apply {
            setImageBitmap(thumb)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = selected.label
        }
        modeView.attachMainAreaContent(view)
    }

    /** 明确返回桌面时才把主任务带到前台，避免启动器循环。 */
    private fun openDesktop() {
        startActivity(Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
        finishAndRemoveTask()
    }

    private fun completeSwitch() {
        if (finishingBySwitch || isFinishing || isDestroyed) return
        val request = pendingSwitch ?: return
        pendingSwitch = null
        if (modeView.selectedWindow()?.windowId != request.windowId || !WorkbenchBridge.switchTo(request)) {
            refreshSnapshot()
            Toast.makeText(this, R.string.mobile_workbench_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        finishingBySwitch = true
        openDesktop()
    }

    override fun onDestroy() {
        if (::modeView.isInitialized) modeView.release()
        super.onDestroy()
    }

    private companion object {
        const val SELECTED_WINDOW_ID = "selected_window_id"
    }
}
