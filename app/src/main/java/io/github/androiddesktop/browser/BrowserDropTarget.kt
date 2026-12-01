package io.github.androiddesktop.browser

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import io.github.androiddesktop.EmbeddedAppSurfaceView
import io.github.androiddesktop.Material3Tokens
import kotlin.math.roundToInt

/**
 * 需求 08：浏览器标签拖到 NEKO 桌面上另一个浏览器窗口后，在「那个窗口」里打开网页。
 *
 * 落点解析刻意放在面板自己这一侧：面板能沿视图树拿到桌面窗口层（`tag = windowId`），
 * 因此不必让 MainActivity 把窗口表再传一遍。是否算「浏览器类」一律以 PackageManager 的
 * VIEW/http 解析结果（或已知浏览器白名单）判断，不写死一两个包名。
 */
data class BrowserDropTarget(
    val windowId: Int,
    val packageName: String,
    val label: String,
    /** 目标窗口就是 NEKO 自有浏览器，直接把网址开成它自己的新标签。 */
    val selfBrowser: Boolean,
    /** 第三方嵌入式窗口的 VirtualDisplay，用于把 Intent 定向投到该窗口。 */
    val displayId: Int? = null,
    val userId: Int = android.os.Process.myUid() / 100_000,
)

/** 命中结果：既带窗口 id，也带可聚焦/高亮的窗口根视图。 */
internal data class BrowserDropHit(
    val frame: View,
    val target: BrowserDropTarget,
    val selfPanel: AndroidDesktopBrowserPanel?,
    val embedded: EmbeddedAppSurfaceView? = null,
)

/**
 * 把 URL 定向交给目标窗口。宿主（MainActivity）实现本接口后，第三方浏览器窗口会走
 * 「聚焦窗口 → 在该窗口的 VirtualDisplay 上 startActivity」；不接线时退回全屏 ACTION_VIEW。
 */
interface BrowserTabDropHost {
    fun openUrlInDesktopWindow(target: BrowserDropTarget, url: String): Boolean
}

object BrowserDropRouting {
    private const val TAG = "AndroiddesktopBrowserDrop"
    private const val HTTP_PROBE = "http://example.com"
    private const val HTTPS_PROBE = "https://example.com"

    /**
     * 已知浏览器兜底白名单。只用于「PM 未能解析出 http handler、但包确实是一个浏览器」的场景，
     * 常规判断仍以 [resolveHandler] 的 queryIntentActivities 结果为准。
     */
    private val knownBrowserPackages = setOf(
        "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary",
        "com.android.chromium", "org.chromium.chrome", "org.chromium.webview_shell",
        "com.brave.browser", "com.microsoft.emmx", "org.mozilla.firefox",
        "org.mozilla.firefox_beta", "org.mozilla.fenix", "com.sec.android.app.sbrowser",
        "com.opera.browser", "com.opera.mini.native", "com.tencent.mtt", "com.UCMobile",
        "com.quark.browser", "com.baidu.browser", "com.sohu.sohuvideo.browser",
        "com.mises.browser", "com.via.browser", "mark.via", "com.android.browser",
    )

    fun normalize(url: String): String =
        if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"

    /** 只解析 NEKO 自身以外的 VIEW/http handler；供浏览器启动器与拖放共用。 */
    fun resolveHandler(context: Context, packageName: String): BrowserTabDragCoordinator.BrowserHandler? {
        if (packageName.isBlank()) return null
        val pm = context.packageManager
        val probes = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse(HTTP_PROBE)),
            Intent(Intent.ACTION_VIEW, Uri.parse(HTTPS_PROBE)),
            Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(HTTPS_PROBE), "text/html"),
        )
        return probes.asSequence()
            .flatMap { probe -> queryPackage(pm, probe, packageName).asSequence() }
            .map { info ->
                BrowserTabDragCoordinator.BrowserHandler(
                    packageName = info.activityInfo.packageName,
                    activityName = info.activityInfo.name,
                    label = runCatching { info.loadLabel(pm).toString() }
                        .getOrDefault(info.activityInfo.packageName),
                )
            }
            .firstOrNull()
    }

    /** 设备上认领 VIEW/http 的全部包，作为「浏览器类」判定与日志证据。 */
    fun httpClaimants(context: Context): List<BrowserTabDragCoordinator.BrowserHandler> =
        BrowserTabDragCoordinator.browserHandlers(context)

    fun isBrowserPackage(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        if (packageName == context.packageName) return false
        if (resolveHandler(context, packageName) != null) return true
        if (packageName in knownBrowserPackages) {
            return runCatching { context.packageManager.getLaunchIntentForPackage(packageName) }.getOrNull() != null
        }
        return false
    }

    fun labelFor(context: Context, packageName: String): String =
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        }.getOrDefault(packageName)

    /**
     * 按目标包构造 VIEW Intent：先用 queryIntentActivities 取该包真正认领的组件
     * （部分浏览器声明了 ACTION_VIEW 却只挂自定义 scheme，组件名并非 launcher），
     * 取不到再退回 `setPackage`，由系统按包解析。
     */
    fun buildViewIntent(context: Context, url: String, packageName: String): Intent? {
        val uri = runCatching { Uri.parse(normalize(url)) }.getOrNull() ?: return null
        val pm = context.packageManager
        val probes = listOf(
            Intent(Intent.ACTION_VIEW, uri),
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "text/html"),
        )
        for (probe in probes) {
            val resolver = probe.setPackage(packageName)
            val info = queryPackage(pm, resolver, packageName).firstOrNull()
            if (info != null) {
                return Intent(probe.action, probe.data).apply {
                    setDataAndType(probe.data, probe.type)
                    component = ComponentName(info.activityInfo.packageName, info.activityInfo.name)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }
        return Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * 定向打开：组件 Intent → data+type 组件 Intent → setPackage Intent →
     * 去掉 package 的 VIEW → ACTION_SEND 文本。返回实际走通的路线，供状态栏与验证日志使用。
     */
    fun openInPackage(
        context: Context,
        url: String,
        packageName: String,
        /** 目标 NEKO 窗口的显示器；能授权时直接把页面投到那个窗口所在的显示上。 */
        displayId: Int? = null,
    ): String? {
        val normalized = normalize(url)
        val uri = runCatching { Uri.parse(normalized) }.getOrNull() ?: return null
        val handler = resolveHandler(context, packageName)

        if (handler != null) {
            val exact = Intent(Intent.ACTION_VIEW, uri).apply {
                component = handler.component
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (startQuietly(context, exact, "component", packageName, displayId)) return "component"
            val typed = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "text/html")
                component = handler.component
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (startQuietly(context, typed, "component-type", packageName, displayId)) return "component-type"
        }

        val byPackage = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (startQuietly(context, byPackage, "package", packageName, displayId)) return "package"

        val system = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (startQuietly(context, system, "system", packageName, null)) return "system"

        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, normalized)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (startQuietly(context, send, "send", packageName, null)) return "send"
        return null
    }

    private fun startQuietly(
        context: Context,
        intent: Intent,
        route: String,
        packageName: String,
        displayId: Int?,
    ): Boolean {
        // 先尝试把页面投到目标窗口所在的 VirtualDisplay；普通应用没有该显示权限时退回主显示。
        if (displayId != null && displayId > 0 && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val options = runCatching {
                android.app.ActivityOptions.makeBasic().apply { setLaunchDisplayId(displayId) }
            }.getOrNull()
            val onDisplay = options != null && runCatching {
                context.startActivity(intent, options.toBundle())
                true
            }.getOrDefault(false)
            if (onDisplay) {
                Log.i(TAG, "openInPackage route=$route display=$displayId package=$packageName")
                return true
            }
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrElse { error ->
            if (error is ActivityNotFoundException || error is SecurityException) {
                Log.i(TAG, "openInPackage route=$route failed package=$packageName ${error.javaClass.simpleName}")
                false
            } else throw error
        }
    }

    private fun queryPackage(
        pm: PackageManager,
        probe: Intent,
        packageName: String,
    ): List<android.content.pm.ResolveInfo> =
        runCatching {
            pm.queryIntentActivities(probe.setPackage(packageName), 0)
                .filter { it.activityInfo.packageName == packageName }
        }.getOrDefault(emptyList())
}

/**
 * 落点命中：沿面板 → 窗口内容 → `BorderlessDesktopWindow`（`tag = windowId`）→ 窗口层。
 * 命中后在窗口层里按 z 取最上面的那个窗口，再读取它的包名/显示器。
 */
internal object BrowserDropHitTest {
    private const val TAG = "AndroiddesktopBrowserDrop"
    private const val PACKAGE_HINT_PREFIX = "androiddesktop-startup-icon-"

    fun hitTest(source: View, screenX: Float, screenY: Float, sourceWindowId: Int?): BrowserDropHit? {
        val sourceFrame = windowFrameOf(source) ?: return null
        val layer = sourceFrame.parent as? ViewGroup ?: return null
        val bounds = Rect()
        var best: View? = null
        var bestScore = Int.MIN_VALUE
        for (index in 0 until layer.childCount) {
            val child = layer.getChildAt(index)
            val id = child.tag as? Int ?: continue
            if (id == sourceWindowId || child === sourceFrame) continue
            if (!child.isShown || !child.getGlobalVisibleRect(bounds)) continue
            if (!bounds.contains(screenX.roundToInt(), screenY.roundToInt())) continue
            val score = (child.elevation + child.translationZ).roundToInt() * 10_000 + index
            if (score > bestScore) {
                bestScore = score
                best = child
            }
        }
        val frame = best ?: return null
        val windowId = frame.tag as? Int ?: return null
        val context = source.context

        val panel = findChild<AndroidDesktopBrowserPanel>(frame)
        if (panel != null) {
            return BrowserDropHit(
                frame = frame,
                target = BrowserDropTarget(
                    windowId = windowId,
                    packageName = SELF_BROWSER_PACKAGE,
                    label = "NEKO 浏览器",
                    selfBrowser = true,
                ),
                selfPanel = panel,
            )
        }

        val embedded = findEmbedded(frame) ?: return null
        val packageName = packageHint(embedded) ?: return null
        if (!BrowserDropRouting.isBrowserPackage(context, packageName)) {
            Log.i(TAG, "dropTarget window=$windowId package=$packageName notBrowser")
            return null
        }
        return BrowserDropHit(
            frame = frame,
            target = BrowserDropTarget(
                windowId = windowId,
                packageName = packageName,
                label = BrowserDropRouting.labelFor(context, packageName),
                selfBrowser = false,
                displayId = embedded.currentState.displayId,
            ),
            selfPanel = null,
            embedded = embedded,
        )
    }

    /** 目标窗口被拖到前台：派发 DOWN/CANCEL，借窗口自身的聚焦回调把 Niri 焦点切过去。 */
    fun focusWindow(frame: View) {
        runCatching {
            val now = android.os.SystemClock.uptimeMillis()
            // 避开顶部居中的窗口操作手柄，落在标题栏左侧空白处，只取「按下即聚焦」的副作用。
            val x = (frame.width * 0.25f).coerceAtLeast(1f)
            val y = (16f * frame.resources.displayMetrics.density).coerceAtMost(frame.height * 0.5f)
            val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
            frame.dispatchTouchEvent(down)
            val cancel = MotionEvent.obtain(now, now + 16, MotionEvent.ACTION_CANCEL, x, y, 0)
            frame.dispatchTouchEvent(cancel)
            down.recycle()
            cancel.recycle()
        }
    }

    private fun windowFrameOf(source: View): View? {
        var current: View? = source
        var frame: View? = null
        while (current != null) {
            if (current.tag is Int) frame = current
            current = current.parent as? View
        }
        return frame
    }

    /** 面板所在的 NEKO 窗口 id（`BorderlessDesktopWindow` 的 tag）。 */
    fun windowIdOf(source: View): Int? = windowFrameOf(source)?.tag as? Int

    private inline fun <reified T : View> findChild(root: View): T? =
        findChildByType(root, T::class.java)

    private fun <T : View> findChildByType(root: View, type: Class<T>): T? {
        if (type.isInstance(root)) return type.cast(root)
        if (root !is ViewGroup) return null
        for (index in 0 until root.childCount) {
            findChildByType(root.getChildAt(index), type)?.let { return it }
        }
        return null
    }

    private fun findEmbedded(root: View): EmbeddedAppSurfaceView? = findChild(root)

    private fun packageHint(embedded: EmbeddedAppSurfaceView): String? =
        findPackageHint(embedded)?.removePrefix(PACKAGE_HINT_PREFIX)?.takeIf { it.isNotBlank() }

    private fun findPackageHint(root: View): String? {
        root.contentDescription?.toString()?.let { if (it.startsWith(PACKAGE_HINT_PREFIX)) return it }
        if (root !is ViewGroup) return null
        for (index in 0 until root.childCount) {
            findPackageHint(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    const val SELF_BROWSER_PACKAGE = "io.github.androiddesktop.internal.browser"
}

/**
 * 目标窗口高亮：在命中的窗口根视图上叠一层 Material 描边。
 * 拖拽中持续显示，松手后闪一下再淡出，保证「松手点」可被看见。
 */
internal class BrowserDropHighlight(private val context: Context) {
    private var host: ViewGroup? = null
    private var overlay: View? = null
    private val density = context.resources.displayMetrics.density

    fun show(frame: View) {
        if (host === frame && overlay != null) return
        clear()
        val group = frame as? ViewGroup ?: return
        val radius = 18 * density
        val stroke = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(0x00000000)
            setStroke((2 * density).roundToInt().coerceAtLeast(2), Material3Tokens.Primary)
        }
        val view = View(context).apply {
            background = stroke
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            alpha = 0f
        }
        runCatching {
            group.addView(view, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            view.animate().alpha(1f).setDuration(120).start()
            host = group
            overlay = view
        }
    }

    fun pulse() {
        val view = overlay ?: return
        view.animate().cancel()
        view.animate().alpha(0.35f).setDuration(160).withEndAction {
            view.animate().alpha(1f).setDuration(160).start()
        }.start()
    }

    fun clear() {
        val view = overlay ?: return
        val group = host
        overlay = null
        host = null
        view.animate().cancel()
        view.animate().alpha(0f).setDuration(90).withEndAction {
            runCatching { group?.removeView(view) }
        }.start()
    }

    fun cancel() {
        val view = overlay ?: return
        val group = host
        overlay = null
        host = null
        view.animate().cancel()
        runCatching { group?.removeView(view) }
    }
}
