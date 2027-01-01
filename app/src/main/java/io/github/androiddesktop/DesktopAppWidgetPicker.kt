package io.github.androiddesktop

import android.app.Activity
import android.appwidget.AppWidgetProviderInfo
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputLayout
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class DesktopAppWidgetPickerEntry(
    val provider: AppWidgetProviderInfo,
    val userId: Int,
    val packageName: String,
    val appLabel: String,
    val appIcon: Drawable?,
    val widgetLabel: String,
    val minWidthDp: Int,
    val minHeightDp: Int,
    val existingCount: Int,
    val reconfigureId: Int?,
    val preview: Drawable? = null,
)

internal fun desktopAppWidgetSupportsReconfigure(info: AppWidgetProviderInfo): Boolean =
    Build.VERSION.SDK_INT >= 28 &&
        info.configure != null &&
        info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE != 0

internal fun createDesktopAppWidgetPickerEntry(
    activity: Activity,
    provider: AppWidgetProviderInfo,
    userId: Int,
    existingIds: List<Int>,
): DesktopAppWidgetPickerEntry {
    val density = activity.resources.displayMetrics.density
    val packageName = provider.provider.packageName
    val packageManager = activity.packageManager
    val appInfo = try {
        packageManager.getApplicationInfo(packageName, 0)
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        null
    }
    val appLabel = appInfo?.loadLabel(packageManager)?.toString()
        ?.takeIf { it.isNotBlank() } ?: packageName.substringAfterLast('.')
    val appIcon = appInfo?.loadIcon(packageManager)
        ?: provider.loadIcon(activity, activity.resources.displayMetrics.densityDpi)
    val widgetLabel = provider.loadLabel(packageManager)?.toString()
        ?.takeIf { it.isNotBlank() }
        ?: provider.provider.className.substringAfterLast('.')
    return DesktopAppWidgetPickerEntry(
        provider = provider,
        preview = if (provider.previewImage == 0) null else try {
            provider.loadPreviewImage(activity, activity.resources.displayMetrics.densityDpi)
        } catch (error: android.content.res.Resources.NotFoundException) {
            android.util.Log.w("WidgetPicker", provider.provider.flattenToString(), error)
            null
        },
        userId = userId,
        packageName = packageName,
        appLabel = appLabel,
        appIcon = appIcon,
        widgetLabel = widgetLabel,
        minWidthDp = ceil(provider.minWidth / density).toInt().coerceAtLeast(0),
        minHeightDp = ceil(provider.minHeight / density).toInt().coerceAtLeast(0),
        existingCount = existingIds.size,
        reconfigureId = existingIds.firstOrNull()?.takeIf { desktopAppWidgetSupportsReconfigure(provider) },
    )
}

/**
 * Searchable, app-grouped picker for installed Android AppWidget providers.
 *
 * The picker owns no AppWidget ids. It only reports the selected provider, or the id of an
 * already placed provider that the platform allows to reconfigure.
 */
internal class DesktopAppWidgetPicker(
    private val activity: Activity,
    private val entries: List<DesktopAppWidgetPickerEntry>,
    private val onSelect: (DesktopAppWidgetPickerEntry) -> Unit,
    private val onReconfigure: (Int) -> Unit,
) : LinearLayout(activity) {
    private var columns = 2
    private val list = LinearLayout(activity)
    private val search = createDesktopMaterialTextField(activity, "搜索应用或小组件")
    private val currentUserId = android.os.Process.myUid() / 100_000
    private var handle: DesktopMaterialDialogHandle? = null
    private var query = ""

    init {
        buildLayout()
        search.input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(text: Editable?) {
                query = text?.toString().orEmpty()
                rebuildList()
            }
        })
        rebuildList()
    }

    fun show(dialogHost: DesktopMaterialDialogHost) {
        handle = dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = activity.getString(R.string.app_widget_picker_title),
                content = this,
                preferredWidthDp = 620,
                preferredHeightDp = 680,
                contentFillsDialog = true,
                compactFullscreen = true,
            ),
        )
    }

    private fun buildLayout() {
        orientation = VERTICAL
        setPadding(dp(20), dp(20), dp(20), dp(14))
        background = Material3Tokens.surface(
            Material3Tokens.SurfaceContainerHigh,
            dp(24),
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 132),
            1,
        )
        elevation = 0f
        translationZ = 0f
        stateListAnimator = null
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = "Material 3 弹窗：${activity.getString(R.string.app_widget_picker_title)}"

        addView(
            TextView(activity).apply {
                text = activity.getString(R.string.app_widget_picker_title)
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                Material3Tokens.run {
                    titleStyle(if (resources.configuration.screenHeightDp < 600) 19f else 22f)
                }
            },
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        addView(
            TextView(activity).apply {
                text = activity.getString(R.string.app_widget_picker_message)
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                Material3Tokens.run {
                    bodyStyle(if (resources.configuration.screenHeightDp < 600) 11.5f else 13f)
                }
            },
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            },
        )

        search.layout.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
        search.layout.setStartIconDrawable(R.drawable.ic_search_24)
        search.layout.setStartIconTintList(ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant))
        search.layout.setEndIconMode(TextInputLayout.END_ICON_CLEAR_TEXT)
        search.input.contentDescription = "搜索应用或小组件"
        addView(
            search.layout,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            },
        )

        list.orientation = VERTICAL
        addView(
            ScrollView(activity).apply {
                isFillViewport = true
                clipToPadding = false
                addView(
                    list,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
            },
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(10)
            },
        )

        addView(
            LinearLayout(activity).apply {
                orientation = HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                addView(
                    MaterialButton(activity).apply {
                        text = activity.getString(R.string.app_widget_cancel)
                        isAllCaps = false
                        minHeight = dp(44)
                        setTextColor(Material3Tokens.Primary)
                        backgroundTintList = ColorStateList.valueOf(Material3Tokens.SurfaceContainer)
                        rippleColor = ColorStateList.valueOf(
                            ColorUtils.setAlphaComponent(Material3Tokens.Primary, 54),
                        )
                        setOnClickListener { handle?.dismiss() }
                    },
                    LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
            },
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            },
        )
    }



    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val count = (w / dp(164)).coerceIn(2, 5)
        if (columns != count) {
            columns = count
            post { rebuildList() }
        }
    }

    private fun grid(cards: List<View>) {
        cards.chunked(columns).forEach { group ->
            val row = LinearLayout(activity)
            repeat(columns) { index ->
                row.addView(group.getOrNull(index) ?: View(activity), LayoutParams(0, -1, 1f).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(5))
                })
            }
            list.addView(row, LayoutParams(-1, -2))
        }
    }

    private fun builtin(needle: String) {
        val owner = (activity as? MainActivity)?.widgetOwner ?: return
        if (!owner.isDesktopWidgetHostInitialized) return
        val app = activity.applicationInfo.loadLabel(activity.packageManager).toString()
        val cards = mutableListOf<View>()
        fun matches(name: String) = "$app $name".contains(needle, true)
        if (matches("图片 相册 轮播")) {
            cards.add(tile("图片与轮播", "可调整大小", activity.getDrawable(R.drawable.ic_desktop_file_image_24)) {
                handle?.dismiss()
                owner.photoWidgets.pick()
            })
        }
        DesktopWidgetType.entries.filter { matches(it.mobileLabel()) }.forEach { type ->
            val sample = owner.desktopWidgetHost.preview(type)
            cards.add(tile(type.mobileLabel(), "", android.graphics.drawable.BitmapDrawable(resources, sample)) {
                handle?.dismiss()
                owner.desktopWidgetHost.add(type)
            })
        }
        if (cards.isEmpty()) return
        list.addView(TextView(activity).apply {
            text = app
            setTextColor(Material3Tokens.OnSurface)
            setPadding(dp(8), dp(10), dp(8), dp(6))
            compoundDrawablePadding = dp(8)
            setCompoundDrawablesRelative(DesktopAppearance.icon(activity.applicationInfo.loadIcon(activity.packageManager)).apply {
                setBounds(0, 0, dp(28), dp(28))
            }, null, null, null)
        })
        grid(cards)
    }

    private fun rebuildList() {
        list.removeAllViews()
        val needle = query.trim().lowercase(Locale.ROOT)
        val filtered = if (needle.isEmpty()) {
            entries
        } else {
            entries.filter { entry ->
                listOf(entry.appLabel, entry.widgetLabel, entry.packageName)
                    .any { it.lowercase(Locale.ROOT).contains(needle) }
            }
        }
        builtin(needle)
        if (filtered.isEmpty() && list.childCount == 0) {
            list.addView(
                emptyState(query.isNotBlank()),
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            return
        }

        val groups = LinkedHashMap<Pair<Int, String>, MutableList<DesktopAppWidgetPickerEntry>>()
        filtered
            .sortedWith(
                compareBy(
                    { it.appLabel.lowercase(Locale.ROOT) },
                    { it.widgetLabel.lowercase(Locale.ROOT) },
                ),
            )
            .forEach { entry ->
                groups.getOrPut(entry.userId to entry.packageName) { mutableListOf() }.add(entry)
            }
        groups.values.forEach { group ->
            list.addView(
                groupHeader(group.first(), group.size),
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            grid(group.map { entryRow(it) })
        }
    }

    private fun emptyState(noResults: Boolean): View = LinearLayout(activity).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(24), dp(44), dp(24), dp(44))
        addView(
            ImageView(activity).apply {
                setImageResource(R.drawable.ic_search_24)
                imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                alpha = 0.7f
            },
            LayoutParams(dp(32), dp(32)),
        )
        addView(
            TextView(activity).apply {
                text = if (noResults) {
                    "未找到匹配的小组件"
                } else {
                    activity.getString(R.string.app_widget_no_providers)
                }
                setTextColor(Material3Tokens.OnSurface)
                textSize = 14f
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setPadding(0, dp(14), 0, 0)
            },
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        addView(
            TextView(activity).apply {
                text = if (noResults) "试试应用名称或组件名称" else "安装支持桌面小组件的应用后会显示在这里"
                setTextColor(Material3Tokens.OnSurfaceVariant)
                textSize = 11f
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setPadding(0, dp(6), 0, 0)
            },
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    private fun groupHeader(entry: DesktopAppWidgetPickerEntry, count: Int): View = LinearLayout(activity).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), if (list.childCount > 0) dp(14) else dp(2), dp(4), dp(6))
        addView(
            ImageView(activity).apply {
                val icon = entry.appIcon?.let(DesktopAppearance::icon)
                if (icon != null) {
                    setImageDrawable(icon)
                    imageTintList = null
                } else {
                    setImageResource(R.drawable.ic_apps_24)
                    imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LayoutParams(dp(24), dp(24)),
        )
        addView(
            TextView(activity).apply {
                text = displayAppLabel(entry)
                setTextColor(Material3Tokens.OnSurface)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            },
        )
        addView(
            TextView(activity).apply {
                text = "$count 个"
                setTextColor(Material3Tokens.OnSurfaceVariant)
                textSize = 10.5f
            },
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    private fun entryRow(entry: DesktopAppWidgetPickerEntry): View {
        val detail = when {
            entry.reconfigureId != null -> "已添加 · 重新配置"
            entry.preview == null -> "无预览 · " + sizeLabel(entry)
            else -> sizeLabel(entry)
        }
        return tile(entry.widgetLabel, detail, entry.preview ?: entry.appIcon) { choose(entry) }.apply {
            contentDescription = listOf(displayAppLabel(entry), entry.widgetLabel, detail).joinToString("，")
        }
    }

    private fun tile(title: String, detail: String, preview: Drawable?, action: () -> Unit): View =
        MaterialCardView(activity).apply {
            radius = dp(12).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(Material3Tokens.SurfaceContainer)
            isFocusable = true
            setOnClickListener { action() }
            addView(LinearLayout(activity).apply {
                orientation = VERTICAL
                setPadding(dp(8), dp(10), dp(8), dp(10))
                addView(ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageDrawable(preview)
                }, LinearLayout.LayoutParams(-1, dp(86)))
                addView(TextView(activity).apply {
                    text = title
                    gravity = Gravity.CENTER
                    maxLines = 2
                    setTextColor(Material3Tokens.OnSurface)
                }, LinearLayout.LayoutParams(-1, -2))
                if (detail.isNotEmpty()) addView(TextView(activity).apply {
                    text = detail
                    gravity = Gravity.CENTER
                    textSize = 11f
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                }, LinearLayout.LayoutParams(-1, -2))
            })
        }

    private fun choose(entry: DesktopAppWidgetPickerEntry) {
        val reconfigureId = entry.reconfigureId
        handle?.dismiss()
        if (reconfigureId != null) onReconfigure(reconfigureId) else onSelect(entry)
    }

    private fun displayAppLabel(entry: DesktopAppWidgetPickerEntry): String =
        if (entry.userId == currentUserId) {
            entry.appLabel
        } else {
            activity.getString(R.string.app_widget_profile_choice, entry.appLabel, entry.userId)
        }

    private fun sizeLabel(entry: DesktopAppWidgetPickerEntry): String =
        if (entry.minWidthDp > 0 && entry.minHeightDp > 0) {
            "最小 ${entry.minWidthDp} × ${entry.minHeightDp} dp"
        } else {
            "尺寸由提供者决定"
        }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).roundToInt()
}
