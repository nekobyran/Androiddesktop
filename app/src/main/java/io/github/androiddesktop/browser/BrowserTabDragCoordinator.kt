package io.github.androiddesktop.browser

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlin.math.abs

/**
 * 浏览器标签拖动的阻尼、吸附数学与跨浏览器分支。
 *
 * 面板只负责手势与视图，这里集中放纯函数与 Intent 构造：
 *  - [dampedFollow]   越界跟随的阻尼（rubber-band）
 *  - [magneticPull]   接近目标槽位时的磁性吸附
 *  - [browserHandlers] 扫描可处理 VIEW http/https 的第三方浏览器
 *  - [openInBrowser]  通过 ACTION_VIEW 把网页交给指定或任意第三方浏览器
 *  - [openInPackage]  需求 08：把网页定向交给某个包（组件 → setPackage → 系统 → SEND）
 */
object BrowserTabDragCoordinator {

    /** 越界部分按 strength 缩放，形成有阻力但不粘滞的跟随手感。 */
    fun dampedFollow(raw: Float, limit: Float, strength: Float = 0.38f): Float {
        if (limit <= 0f) return raw
        return when {
            raw > limit -> limit + (raw - limit) * strength
            raw < -limit -> -limit + (raw + limit) * strength
            else -> raw
        }
    }

    /**
     * 拖拽项中心与最近槽位中心距离小于 snapRadius 时返回吸附后的世界左坐标；
     * 距离越近吸附越强（线性收束），超出半径返回 null 表示不吸附。
     */
    fun magneticPull(dragLeft: Float, slotLeft: Float, snapRadius: Float): Float? {
        if (snapRadius <= 0f) return null
        val targetLeft = slotLeft
        val distance = dragLeft - targetLeft
        if (abs(distance) > snapRadius) return null
        val pull = 1f - abs(distance) / snapRadius
        return dragLeft - distance * pull
    }

    /** 竖直越界拖动同样做阻尼，避免标签飞出工具栏后失去回弹的参照。 */
    fun dampedVertical(raw: Float, limit: Float, strength: Float = 0.5f): Float =
        dampedFollow(raw, limit, strength)

    data class BrowserHandler(
        val packageName: String,
        val activityName: String,
        val label: String,
    ) {
        val component: ComponentName get() = ComponentName(packageName, activityName)
    }

    /** 扫描能处理 VIEW http/https 的应用；按包名去重，排除本应用自身。 */
    fun browserHandlers(context: Context): List<BrowserHandler> {
        // 需求 08：浏览器的 intent-filter 写法不统一，有的只声明 scheme、有的要求 text/html；
        // 两种探针都查一遍再合并，才能尽量覆盖第三方浏览器。
        val probes = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
            Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("https://example.com"), "text/html"),
        )
        return runCatching {
            probes.asSequence()
                .flatMap { probe -> context.packageManager.queryIntentActivities(probe, 0).asSequence() }
                .filter { it.activityInfo.packageName != context.packageName }
                .map {
                    BrowserHandler(
                        packageName = it.activityInfo.packageName,
                        activityName = it.activityInfo.name,
                        label = runCatching { it.loadLabel(context.packageManager).toString() }
                            .getOrDefault(it.activityInfo.packageName),
                    )
                }
                .distinctBy { it.packageName }
                .sortedBy { it.label }
                .toList()
        }.getOrDefault(emptyList())
    }

    /**
     * 用 ACTION_VIEW 打开网页。指定 [handler] 时走显式组件，
     * 否则交给系统选择器；无可用应用返回 false，由面板提示。
     */
    fun openInBrowser(context: Context, url: String, handler: BrowserHandler? = null): Boolean {
        val normalized = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
        val uri = runCatching { Uri.parse(normalized) }.getOrNull() ?: return false
        // 不同浏览器注册 VIEW 时对 type 的要求不一致：有的只声明 scheme，有的只匹配 text/html。
        // 依次尝试「仅 data」「data+type」，再退到 ACTION_SEND 文本分享。
        val attempts = listOf(
            Intent(Intent.ACTION_VIEW, uri),
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "text/html"),
        )
        for (intent in attempts) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            if (handler != null) intent.component = handler.component
            if (runCatching { context.startActivity(intent); true }.getOrDefault(false)) return true
        }
        // 部分浏览器只注册了 ACTION_SEND 而非 VIEW，用纯文本方式兜底。
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, normalized)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (handler != null) component = handler.component
        }
        return runCatching { context.startActivity(send); true }.getOrDefault(false)
    }

    /** 需求 08：按目标包定向路由，成功时返回实际走通的路线（component/package/system/send）。 */
    fun openInPackage(
        context: Context,
        url: String,
        packageName: String,
        displayId: Int? = null,
    ): String? = BrowserDropRouting.openInPackage(context, url, packageName, displayId)

    /** 目标窗口 → 包名 → 是否浏览器：只认 PackageManager 的 VIEW/http 解析或已知白名单。 */
    fun isBrowserPackage(context: Context, packageName: String): Boolean =
        BrowserDropRouting.isBrowserPackage(context, packageName)

    fun handlerForPackage(context: Context, packageName: String): BrowserHandler? =
        BrowserDropRouting.resolveHandler(context, packageName)

    /**
     * 拖出到「其他浏览器」的判定：标签中心横向越出面板边界即视为拖出。
     * 参数均为屏幕坐标，避免滚动偏移混入判断。
     */
    fun isCrossBrowserDrop(
        chipCenterX: Float,
        panelLeft: Float,
        panelRight: Float,
    ): Boolean {
        if (panelRight <= panelLeft) return false
        val margin = (panelRight - panelLeft) * 0.02f
        val outsideLeft = chipCenterX < panelLeft - margin
        val outsideRight = chipCenterX > panelRight + margin
        return outsideLeft || outsideRight
    }
}
