package io.github.androiddesktop

import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.TextView
import java.util.concurrent.Executors
import io.github.androiddesktop.Material3Tokens as M3

private val pluginFiles = Executors.newSingleThreadExecutor()

internal fun DesktopSettingsPanel.buildPlugins(parent: LinearLayout, snapshot: DesktopCustomization) {
    val density = context.resources.displayMetrics.density
    fun px(n: Int) = (density * n).toInt()
    fun note(message: String, icon: Int) = preferenceRow().apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = 0
        addView(ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(if (icon == R.drawable.ic_verified_user_24) M3.Primary else M3.OnSurfaceVariant)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(px(24), px(24)))
        addView(TextView(context).apply {
            text = ui(message)
            textSize = 12f
            setTextColor(M3.OnSurfaceVariant)
        }, LayoutParams(0, -2, 1f).apply { marginStart = px(8) })
    }

    parent.addView(sectionHeader(ui("内置插件")))
    parent.addView(note("内置插件提供桌面功能，可以关闭，不能卸载。重置仅影响所选插件。",
        R.drawable.ic_verified_user_24))
    val resets = mutableMapOf<DesktopPlugin, PreferenceRow>()
    var confirming: DesktopPlugin? = null
    fun showConfirmation(plugin: DesktopPlugin?) {
        confirming?.let { previous ->
            resets.getValue(previous).showAction(ui("恢复默认配置"), ui("系统内置插件，无法卸载"),
                R.drawable.ic_chevron_right_24)
        }
        confirming = plugin
        if (plugin != null) {
            resets.getValue(plugin).showAction(ui("确认恢复默认配置？"), ui("再次点击以清除该插件的自定义设置"),
                R.drawable.ic_check_24)
        }
    }

    for (plugin in DesktopPlugin.entries) {
        val label = ui(plugin.title)
        val enabled = plugin.enabled(snapshot)
        fun status(on: Boolean) = when {
            snapshot.displayMode != DesktopDisplayMode.Desktop && plugin != DesktopPlugin.Cards ->
                ui(if (on) "桌面模式下开启" else "桌面模式下关闭")
            plugin == DesktopPlugin.Tiling -> ui(if (on) "已开启" else "已关闭，使用自由窗口")
            else -> ui(if (on) "已开启" else "已关闭")
        }
        lateinit var row: PreferenceRow
        row = toggleRow(label, status(enabled), enabled) { checked ->
            showConfirmation(null)
            update { plugin.change(this, checked) }
            row.showStatus(status(checked))
        } as PreferenceRow
        parent.addView(row)
        val reset = preferenceRow()
        reset.action(ui("恢复默认配置"), ui("系统内置插件，无法卸载"), R.drawable.ic_restore_24) {
            if (confirming == plugin) {
                update { plugin.reset(this) }
                refreshFromStore()
            } else {
                showConfirmation(plugin)
            }
        }
        resets[plugin] = reset
        parent.addView(reset)
    }

    parent.addView(sectionHeader(ui("第三方插件")))
    val install = SettingsPluginInstall(this, parent)
    val manage = actionRow(ui("安装与管理插件"), ui("在 hegimi 中导入、更新、回退或卸载共享插件"),
        R.drawable.ic_add_24) { onManagePlugins?.invoke() }
    manage.isEnabled = onManagePlugins != null
    parent.addView(manage)
    val store = NekoAgentPluginStore(context)
    val main = Handler(Looper.getMainLooper())
    val rows = mutableListOf<View>()
    fun append(view: View) {
        rows.add(view)
        parent.addView(view)
    }
    fun loadPlugins() {
        pluginFiles.execute {
            val result = runCatching { store.committedList() }
            main.post {
                if (!manage.isAttachedToWindow) return@post
                rows.forEach(parent::removeView)
                rows.clear()
                val plugins = result.getOrElse {
                    android.util.Log.e("SettingsPlugins", "Cannot read shared plugins", it)
                    append(note("无法读取已安装的插件", R.drawable.ic_info_24))
                    return@post
                }
                install.empty = if (plugins.isEmpty()) note("尚未安装第三方插件", R.drawable.ic_apps_24)
                    .also(::append) else null
                var pending: PreferenceRow? = null
                fun arm(button: PreferenceRow?) {
                    pending?.showAction(ui("卸载插件"), ui("移除第三方插件和旧版本备份"), R.drawable.ic_chevron_right_24)
                    pending = button
                    button?.showAction(ui("确认永久卸载？"), ui("再次点击将删除插件及其备份，无法撤销"), R.drawable.ic_check_24)
                }
                for (item in plugins) {
                    val description = listOf(item.version, item.description).filter { it.isNotBlank() }.joinToString(" · ")
                    lateinit var pluginRow: PreferenceRow
                    val remove = preferenceRow()
                    fun change(action: () -> Unit) {
                        arm(null)
                        pluginRow.isEnabled = false
                        remove.isEnabled = false
                        pluginRow.showStatus(ui("正在更新插件状态"))
                        pluginFiles.execute {
                            val changed = runCatching { action() }
                            main.post {
                                changed.onFailure {
                                    android.util.Log.e("SettingsPlugins", "Cannot update plugin", it)
                                    if (manage.isAttachedToWindow) DesktopFeedback.show(manage, ui("插件状态更新失败"))
                                }
                                NekoSharedPlugins.notifyChanged()
                            }
                        }
                    }
                    pluginRow = toggleRow(item.name, description, item.enabled) { checked ->
                        change { NekoSharedPlugins.setEnabled(store, item.id, checked) }
                    } as PreferenceRow
                    append(pluginRow)
                    remove.action(ui("卸载插件"), ui("移除第三方插件和旧版本备份"), R.drawable.ic_delete_24) {
                        if (pending === remove) {
                            change { NekoSharedPlugins.mutate { store.remove(item.id, item) } }
                        } else arm(remove)
                    }
                    append(remove)
                }
            }
        }
    }
    val changed: () -> Unit = { main.post { if (manage.isAttachedToWindow) loadPlugins() } }
    manage.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            NekoSharedPlugins.addChangeListener(changed)
            loadPlugins()
        }
        override fun onViewDetachedFromWindow(v: View) {
            NekoSharedPlugins.removeChangeListener(changed)
        }
    })
}
