package io.github.androiddesktop

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import java.util.concurrent.Executors
import io.github.androiddesktop.Material3Tokens as M3

private val installer = Executors.newSingleThreadExecutor()

internal class SettingsPluginInstall(
    private val panel: DesktopSettingsPanel,
    private val parent: LinearLayout,
) {
    private val context = panel.context
    private val main = Handler(Looper.getMainLooper())
    private val store = NekoAgentPluginStore(context)
    private val header = panel.preferenceRow()
    private val form = panel.preferenceRow()
    private val footer = panel.preferenceRow()
    private val field = SettingsSourceField(context)
    private val browse = BuiltinMaterialActions.icon(context, R.drawable.ic_folder_open_24, text("选择插件包"))
    private val install = com.google.android.material.button.MaterialButton(context)
    private val cancel = BuiltinMaterialActions.text(context)
    private val status = TextView(context)
    private var enabled = true
    private var local: Uri? = null
    private var busy = false
    private var pending: NekoAgentPluginStore.Candidate? = null
    private val toggle = panel.toggleRow(text("安装后启用"), null, true) {
        enabled = it
        invalidateCandidate()
    }
    private val controls = listOf(form, toggle, footer)
    var empty: View? = null
        set(value) {
            field = value
            value?.visibility = if (form.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

    private fun text(key: String) = context.desktopText(key)
    private fun dp(n: Int) = (n * context.resources.displayMetrics.density).toInt()

    init {
        header.action(text("安装插件"), text("从 GitHub 仓库、HTTPS 地址或本地插件包安装"),
            R.drawable.ic_add_24) { expand(form.visibility != View.VISIBLE) }
        parent.addView(header)
        form.orientation = LinearLayout.VERTICAL
        form.addView(TextView(context).apply {
            text = context.desktopText("仅安装可信来源的 Androiddesktop 插件。启用后可运行插件脚本。")
            setTextColor(M3.OnSurface)
            textSize = 14f
        }, LayoutParams(-1, -2))
        form.addView(object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = MeasureSpec.getSize(widthMeasureSpec)
                field.layoutParams.width = minOf(dp(250), available / 2)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = context.desktopText("插件来源")
                textSize = 14f
                setTextColor(M3.OnSurface)
            }, LayoutParams(0, -2, 1f))
            addView(field, LayoutParams(dp(250), dp(34)))
            addView(browse, LayoutParams(dp(40), dp(40)).apply { marginStart = dp(8) })
        }, LayoutParams(-1, -2).apply { topMargin = dp(8) })
        field.input.doAfterTextChanged {
            local = null
            invalidateCandidate()
        }
        browse.setOnClickListener {
            panel.onSelectPlugin?.invoke { uri, name ->
                if (header.isAttachedToWindow && !busy && form.visibility == View.VISIBLE) {
                    field.input.setText(name)
                    local = uri
                    refreshButtons()
                }
            }
        }
        status.textSize = 12f
        status.setTextColor(M3.OnSurfaceVariant)
        footer.orientation = LinearLayout.VERTICAL
        footer.addView(status, LayoutParams(-1, -2))
        cancel.text = text("取消")
        cancel.setOnClickListener {
            field.input.setText("")
            expand(false)
        }
        install.setIconResource(R.drawable.ic_download_24)
        install.setOnClickListener { begin() }
        footer.addView(LinearLayout(context).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            addView(cancel)
            addView(install, LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }, LayoutParams(-1, -2))
        controls.forEach { parent.addView(it) }
        expand(false)
        invalidateCandidate()
    }

    private fun expand(open: Boolean) {
        if (busy) return
        header.showAction(text("安装插件"),
            text(if (open) "粘贴仓库或插件包地址，也可选择 JSON 或 ZIP 文件" else "从 GitHub 仓库、HTTPS 地址或本地插件包安装"),
            R.drawable.ic_expand_more_24)
        header.getChildAt(header.childCount - 1).rotation = if (open) 180f else 0f
        controls.forEach { it.visibility = if (open) View.VISIBLE else View.GONE }
        empty?.visibility = if (open) View.GONE else View.VISIBLE
        if (!open) {
            pending = null
            field.input.clearFocus()
        }
        refreshButtons()
    }

    private fun invalidateCandidate() {
        pending = null
        status.visibility = View.GONE
        refreshButtons()
    }

    private fun refreshButtons() {
        install.text = text(when {
            busy -> "正在安装"
            pending != null -> "确认替换"
            else -> "安装"
        })
        install.isEnabled = !busy && (local != null || !field.input.text.isNullOrBlank())
        browse.isEnabled = !busy && panel.onSelectPlugin != null
        header.isEnabled = !busy
        toggle.isEnabled = !busy
        field.editable(!busy)
        cancel.isEnabled = !busy
    }

    private fun begin() {
        val source = local
        val address = field.input.text.toString()
        val enable = enabled
        val confirmed = pending
        busy = true
        field.markError(false)
        status.visibility = View.GONE
        refreshButtons()
        if (confirmed != null) {
            apply(confirmed)
            return
        }
        installer.execute {
            val result = runCatching { prepareSettingsPlugin(context, source, address, enable) }
            main.post {
                if (!header.isAttachedToWindow) return@post
                result.fold({ candidate ->
                    val old = candidate.original
                    if (old == null) apply(candidate) else {
                        pending = candidate
                        busy = false
                        status.text = text("将替换已安装的插件") + "  " + old.id + "  " +
                            old.version + " → " + candidate.plugin.version
                        status.visibility = View.VISIBLE
                        refreshButtons()
                    }
                }, ::failed)
            }
        }
    }

    private fun apply(candidate: NekoAgentPluginStore.Candidate) {
        val host = if (candidate.plugin.enabled) {
            val opened = panel.onPluginHost?.invoke()
            if (opened == null) {
                failed(IllegalStateException("Plugin host unavailable"))
                return
            }
            opened.getOrElse { failed(it); return }
        } else null
        installer.execute {
            val result = runCatching {
                if (host == null) NekoSharedPlugins.installDisabled(store, candidate)
                else host.activateSettingsPlugin(candidate)
            }
            main.post {
                if (!header.isAttachedToWindow) return@post
                result.fold({
                    busy = false
                    field.input.setText("")
                    expand(false)
                    DesktopFeedback.show(header, text("插件已安装") + " · " + candidate.plugin.name)
                }, ::failed)
            }
        }
    }

    private fun failed(error: Throwable) {
        field.markError(true)
        busy = false
        pending = null
        status.text = text(when (error) {
            is java.io.IOException -> "无法读取插件包，请检查地址、网络或文件权限"
            is java.net.URISyntaxException, is IllegalArgumentException -> "请检查 HTTPS 地址和插件包格式"
            else -> "插件安装失败，请检查插件版本和宿主状态"
        })
        status.visibility = View.VISIBLE
        refreshButtons()
    }
}
