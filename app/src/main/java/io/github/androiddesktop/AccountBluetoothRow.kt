package io.github.androiddesktop

import android.bluetooth.BluetoothClass
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.TooltipCompat
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

internal fun pairedDeviceIcon(deviceClass: Int): Int = when (deviceClass and 0x1f00) {
    BluetoothClass.Device.Major.AUDIO_VIDEO -> R.drawable.ic_headphones_24
    BluetoothClass.Device.Major.PHONE -> R.drawable.ic_smartphone_24
    BluetoothClass.Device.Major.PERIPHERAL -> when (deviceClass and 0xc0) {
        0x40, 0xc0 -> R.drawable.ic_keyboard_24
        0x80 -> R.drawable.ic_mouse_24
        else -> R.drawable.ic_bluetooth_24
    }
    else -> R.drawable.ic_bluetooth_24
}

/** AccountPage device row and saved-device actions share one set of labels and hit targets. */
internal fun PreferenceRow.pairedDevice(
    name: String,
    status: String,
    deviceClass: Int,
    action: PairedAction,
    busy: Boolean,
    dialogs: DesktopMaterialDialogHost,
    submit: (PairedAction) -> Unit,
): PreferenceRow = apply {
    fun dp(value: Float) = (value * resources.displayMetrics.density).roundToInt()
    fun label(value: String, size: Float, tint: Int) = TextView(context).apply {
        text = value
        textSize = size
        includeFontPadding = false
        setTextColor(tint)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    val gap = dp(8f)
    val control = dp(34f)
    val icon = dp(24f)
    minimumHeight = 0
    gravity = Gravity.CENTER_VERTICAL
    orientation = LinearLayout.HORIZONTAL
    addView(ImageView(context).apply {
        setImageResource(pairedDeviceIcon(deviceClass))
        imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(icon, icon))
    addView(LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(label(name, 14f, Material3Tokens.OnSurface))
        addView(label(status, 11f, Material3Tokens.Outline))
    }, LinearLayout.LayoutParams(0, -2, 1f).apply {
        marginStart = gap
        marginEnd = gap
    })
    val title = context.desktopText(action.label)
    fun colors(enabled: Int) = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 97), enabled),
    )
    val button = BuiltinMaterialActions.text(context).apply {
        text = title
        setTextColor(colors(Material3Tokens.Primary))
        rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 26))
        contentDescription = "$title · $name"
        isAllCaps = false
        textSize = 14f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        minWidth = dp(64f)
        minimumWidth = minWidth
        insetTop = 0
        insetBottom = 0
        cornerRadius = control / 2
        setPadding(dp(13.6f), 0, dp(13.6f), 0)
        maxLines = 1
        isEnabled = !busy
        setOnClickListener { submit(action) }
    }
    addView(button, LinearLayout.LayoutParams(-2, control))
    val more = AppCompatImageButton(context).apply {
        contentDescription = context.desktopText("%s 的更多选项").format(name)
        TooltipCompat.setTooltipText(this, contentDescription)
        setImageResource(R.drawable.ic_more_horiz_24)
        imageTintList = colors(Material3Tokens.OnSurfaceVariant)
        background = DesktopCapsuleControls.capsuleRipple(context, android.graphics.Color.TRANSPARENT, control)
        scaleType = ImageView.ScaleType.FIT_CENTER
        val start = (control - icon) / 2
        val end = control - icon - start
        setPadding(start, start, end, end)
        isEnabled = !busy
        setOnClickListener { anchor ->
            val forget = KotlinDesignActionMenu.Item(1, context.desktopText("取消配对"),
                iconRes = R.drawable.ic_delete_24, destructive = true) {
                confirmForgetDevice(name, dialogs, submit)
            }
            KotlinDesignActionMenu.show(anchor, listOf(forget))
        }
    }
    addView(more, LinearLayout.LayoutParams(control, control).apply { marginStart = gap })
}

internal fun View.confirmForgetDevice(
    name: String,
    dialogs: DesktopMaterialDialogHost,
    submit: (PairedAction) -> Unit,
) {
    dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
        title = context.desktopText("取消与 %s 的配对？").format(name),
        message = context.desktopText("取消后需要重新配对才能连接。"),
        negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
        positiveAction = DesktopMaterialDialogAction("forget", context.desktopText("取消配对")) {
            submit(PairedAction.Forget)
        },
    ))
}
