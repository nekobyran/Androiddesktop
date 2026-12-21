package io.github.androiddesktop

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.view.View
import java.text.Collator

internal data class IconThemeOption(val packageName: String, val label: String)

internal object IconThemeCatalog {
    private val actions = listOf(
        "org.adw.launcher.THEMES",
        "com.novalauncher.THEME",
        "com.teslacoilsw.launcher.THEME",
        "com.anddoes.launcher.THEME",
        "com.gau.go.launcherex.theme",
    )

    // Query only packages advertising a launcher theme. Never start their activities.
    @Suppress("DEPRECATION")
    fun installed(context: Context): List<IconThemeOption> {
        val pm = context.packageManager
        val intents = actions.map { Intent(it) } +
            Intent(Intent.ACTION_MAIN).addCategory("com.fede.launcher.THEME_ICONPACK")
        val names = linkedMapOf<String, String>()
        for (intent in intents) {
            for (result in pm.queryIntentActivities(intent, 0)) {
                val info = result.activityInfo ?: continue
                val pkg = info.packageName
                if (pkg in names) continue
                try {
                    val resources = pm.getResourcesForApplication(info.applicationInfo)
                    if (resources.getIdentifier("appfilter", "xml", pkg) == 0 &&
                        resources.assets.list("")?.contains("appfilter.xml") != true) continue
                    names[pkg] = result.loadLabel(pm).toString().trim().ifBlank { pkg }
                } catch (error: PackageManager.NameNotFoundException) {
                    android.util.Log.i("DesktopIcons", "Theme removed during discovery: $pkg", error)
                } catch (error: java.io.IOException) {
                    android.util.Log.w("DesktopIcons", "Cannot read theme assets: $pkg", error)
                }
            }
        }
        val collator = Collator.getInstance(context.resources.configuration.locales[0])
        val counts = names.values.groupingBy { it }.eachCount()
        return names.map { (pkg, name) ->
            IconThemeOption(pkg, if (counts[name] == 1) name else "$name ($pkg)")
        }.sortedWith(compareBy(collator) { it.label })
    }

    fun options(context: Context, installed: List<IconThemeOption>, selected: String): List<IconThemeOption> =
        buildList {
            add(IconThemeOption("", context.desktopText("系统默认")))
            if (selected.isNotEmpty() && installed.none { it.packageName == selected }) {
                add(IconThemeOption(selected, context.desktopText("不可用 · %s").format(selected)))
            }
            addAll(installed)
        }
}

/** Keep the same preference row and scroll position while the package query is in flight. */
internal class IconThemeSelector(
    context: Context,
    appearance: () -> PanelAppearance,
    private var selected: String,
    private val resetButton: (String, Boolean, () -> Unit) -> View,
    private val onSelected: (String) -> Unit,
) : PreferenceRow(context, appearance, Material3Tokens.OnSurface) {
    private var request = 0
    private var installed = emptyList<IconThemeOption>()

    init {
        tag = TAG
        render()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refresh()
    }

    override fun onDetachedFromWindow() {
        request++
        super.onDetachedFromWindow()
    }

    fun refresh() {
        val generation = ++request
        CoreIoDispatcher.execute {
            val options = IconThemeCatalog.installed(context)
            post {
                if (generation != request || !isAttachedToWindow) return@post
                installed = options
                render()
            }
        }
    }

    private fun render() {
        val options = IconThemeCatalog.options(context, installed, selected)
        removeAllViews()
        choice(resetButton, context.desktopText("图标主题"), options,
            options.first { it.packageName == selected }, IconThemeOption::label,
            default = options.first()) { next ->
            if (selected != next.packageName) {
                selected = next.packageName
                onSelected(selected)
            }
        }
    }

    companion object {
        const val TAG = "desktop-icon-theme-selector"
    }
}
