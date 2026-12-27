package io.github.androiddesktop.media

import android.app.Activity
import android.text.InputType
import android.widget.LinearLayout
import com.t8rin.imagetoolbox.core.domain.model.DomainAspectRatio
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.R
import io.github.androiddesktop.createDesktopMaterialTextField

/**
 * ImageToolbox 87ba121303440236355cbe2657224bdbec8bfced, Apache-2.0.
 * core/domain/.../model/DomainAspectRatio.kt is unmodified. The host uses Views for the
 * scrolling selector from core/ui/.../widget/image/AspectRatioSelector.kt.
 */
internal class ImageAspectSelector(
    private val activity: Activity,
    private val dialogs: DesktopMaterialDialogHost,
    private val original: () -> Float?,
    private val applyRatio: (Float?) -> Unit,
) {
    private val choices = DomainAspectRatio.defaultList
    private var preferred: DomainAspectRatio = DomainAspectRatio.Free
    private var custom = DomainAspectRatio.Custom()
    private val row = mediaRow(activity).apply {
        contentDescription = activity.getString(R.string.image_editor_aspect)
        setPadding(mediaDp(16), mediaDp(4), mediaDp(16), mediaDp(4))
    }
    val view = row.scrollingRow()

    init {
        choices.forEach { option ->
            val button = mediaOption(activity, label(option)) {
                when (option) {
                    is DomainAspectRatio.Custom -> showCustomRatio()
                    else -> choose(option)
                }
            }
            button.minWidth = row.mediaDp(90)
            row.addView(button)
        }
        row.selectMediaItem(0)
    }

    fun setMobile(mobile: Boolean) {
        val target = row.mediaDp(if (mobile) 56 else 48)
        for (index in 0 until row.childCount) {
            (row.getChildAt(index) as android.widget.TextView).minHeight = target
        }
    }

    private fun number(value: Float) = value.toString().removeSuffix(".0")

    private fun label(option: DomainAspectRatio) = when (option) {
        DomainAspectRatio.Free -> activity.getString(R.string.image_editor_free)
        DomainAspectRatio.Original -> "原图"
        is DomainAspectRatio.Custom -> "自定义"
        is DomainAspectRatio.Numeric -> "${number(option.widthProportion)}:${number(option.heightProportion)}"
    }

    private fun ratioOf(option: DomainAspectRatio) = when (option) {
        DomainAspectRatio.Free -> null
        DomainAspectRatio.Original -> original()
        else -> option.value
    }

    private fun choose(option: DomainAspectRatio) {
        if (original() == null) return
        preferred = option
        applyRatio(ratioOf(option))
    }

    fun sync(value: Float?) {
        val selected = when {
            value == null -> DomainAspectRatio.Free
            ratioOf(preferred) == value -> preferred
            else -> choices.firstOrNull { it !is DomainAspectRatio.Custom && ratioOf(it) == value }
                ?: DomainAspectRatio.Custom(value, 1f)
        }
        val customIndex = choices.indexOfFirst { it is DomainAspectRatio.Custom }
        if (selected is DomainAspectRatio.Custom) {
            custom = selected
            val name = "自定义 ${number(custom.widthProportion)}:${number(custom.heightProportion)}"
            (row.getChildAt(customIndex) as android.widget.TextView).text = name
            row.selectMediaItem(customIndex)
        } else {
            row.selectMediaItem(choices.indexOf(selected))
        }
    }

    private fun showCustomRatio() {
        val type = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        val width = createDesktopMaterialTextField(activity, "宽", number(custom.widthProportion), type)
        val height = createDesktopMaterialTextField(activity, "高", number(custom.heightProportion), type)
        val content = mediaColumn(activity).apply {
            addView(width.layout)
            addView(height.layout, LinearLayout.LayoutParams(-1, -2).apply { topMargin = mediaDp(8) })
        }
        dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = "自定义裁剪比例",
            content = content,
            negativeAction = DesktopMaterialDialogAction("cancel", activity.getString(R.string.media_text_close_cancel)),
            positiveAction = DesktopMaterialDialogAction("apply", "应用", dismissAfterClick = false) { dialog ->
                fun positive(input: String) = input.replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() && it > 0f }
                val w = positive(width.input.text.toString())
                val h = positive(height.input.text.toString())
                width.layout.error = if (w == null) "宽度须大于零" else null
                height.layout.error = if (h == null) "高度须大于零" else null
                if (w != null && h != null) {
                    val choice = DomainAspectRatio.Custom(w, h)
                    if (choice.value.isFinite() && choice.value > 0f) {
                        dialog.dismiss()
                        choose(choice)
                    } else width.layout.error = "比例超出可用范围"
                }
            },
        ))
    }
}
