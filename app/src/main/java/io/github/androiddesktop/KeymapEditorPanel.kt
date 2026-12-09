package io.github.androiddesktop

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import java.util.UUID

/**
 * 需求 17（新增）：按应用配置键位映射的编辑面板。
 *
 * 打开后可以：选择应用 → 添加/删除控件（开火键、摇杆、方向键、滑火、视角区）→
 * 调整大小与透明度 → 保存。保存后重新打开该应用的窗口即可看到覆盖层。
 * 位置可在运行时的覆盖层里长按拖动（编辑态），这里提供预设位置，避免首次配置无从下手。
 */
object KeymapEditorPanel {

    fun show(context: Context, apps: List<DesktopApp>, onSaved: () -> Unit = {}) {
        val candidates = apps.filter { it.packageName.isNotBlank() }
        if (candidates.isEmpty()) {
            val anchor = (context as? android.app.Activity)?.window?.decorView
            if (anchor != null) DesktopFeedback.show(anchor, "没有可配置的应用")
            return
        }
        val names = candidates.map { it.label }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("键位映射 · 选择应用")
            .setItems(names) { _, which -> showProfileEditor(context, candidates[which], onSaved) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showProfileEditor(context: Context, app: DesktopApp, onSaved: () -> Unit) {
        var profile = KeymapStore.load(context, app.packageName)
            ?: KeymapProfile(app.packageName, defaultControls())

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 8))
        }
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        fun render() {
            list.removeAllViews()
            profile.controls.forEach { control ->
                list.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(context, 4), 0, dp(context, 4))
                    addView(TextView(context).apply {
                        text = "${control.type} · ${control.label.ifBlank { "按键" }}"
                        setTextColor(Material3Tokens.OnSurface)
                        textSize = 13f
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(smallButton(context, "位置") { showPositionDialog(context, control) { updated ->
                        profile = profile.copy(controls = profile.controls.map { if (it.id == control.id) updated else it })
                        render()
                    } })
                    addView(smallButton(context, "删除") {
                        profile = profile.copy(controls = profile.controls.filterNot { it.id == control.id })
                        render()
                    })
                })
            }
        }
        render()

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(context, 8), 0, 0)
        }
        actions.addView(smallButton(context, "+ 开火键") {
            profile = profile.copy(controls = profile.controls + preset(KeymapControl.TYPE_TAP, "开火", 0.82f, 0.74f))
            render()
        })
        actions.addView(smallButton(context, "+ 摇杆") {
            profile = profile.copy(controls = profile.controls + preset(KeymapControl.TYPE_JOYSTICK, "移动", 0.2f, 0.74f))
            render()
        })
        actions.addView(smallButton(context, "+ 方向键") {
            profile = profile.copy(controls = profile.controls + preset(KeymapControl.TYPE_DPAD, "方向", 0.2f, 0.74f))
            render()
        })
        root.addView(actions)

        AlertDialog.Builder(context)
            .setTitle("键位映射 · ${app.label}")
            .setView(root)
            .setPositiveButton("保存") { _, _ ->
                if (profile.controls.isEmpty()) KeymapStore.delete(context, app.packageName)
                else KeymapStore.save(context, profile)
                onSaved()
            }
            .setNeutralButton("清空") { _, _ ->
                KeymapStore.delete(context, app.packageName)
                onSaved()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showPositionDialog(
        context: Context,
        control: KeymapControl,
        onDone: (KeymapControl) -> Unit,
    ) {
        val percent = { value: Float -> "${(value * 100).toInt()}%" }
        val label = TextView(context).apply {
            text = "位置 X ${percent(control.xRatio)} · Y ${percent(control.yRatio)}"
            setTextColor(Material3Tokens.OnSurface)
        }
        val xBar = android.widget.SeekBar(context).apply {
            max = 100
            progress = (control.xRatio * 100).toInt()
            setOnSeekBarChangeListener(simpleSeek {
                label.text = "位置 X ${percent(it / 100f)} · Y ${percent(control.yRatio)}"
            })
        }
        val yBar = android.widget.SeekBar(context).apply {
            max = 100
            progress = (control.yRatio * 100).toInt()
            setOnSeekBarChangeListener(simpleSeek {
                label.text = "位置 X ${percent(control.xRatio)} · Y ${percent(it / 100f)}"
            })
        }
        val sizeBar = android.widget.SeekBar(context).apply {
            max = 30
            progress = ((control.sizeRatio - 0.04f) * 100).toInt().coerceIn(0, 30)
            setOnSeekBarChangeListener(simpleSeek {})
        }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 8), dp(context, 16), dp(context, 8))
            addView(label)
            addView(xBar)
            addView(yBar)
            addView(TextView(context).apply {
                text = "大小"
                setTextColor(Material3Tokens.OnSurface)
            })
            addView(sizeBar)
        }
        AlertDialog.Builder(context)
            .setTitle("调整位置")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                onDone(
                    control.copy(
                        xRatio = (xBar.progress / 100f).coerceIn(0f, 1f),
                        yRatio = (yBar.progress / 100f).coerceIn(0f, 1f),
                        sizeRatio = (0.04f + sizeBar.progress / 100f).coerceIn(0.04f, 0.34f),
                    ),
                )
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun preset(type: String, label: String, x: Float, y: Float) = KeymapControl(
        id = UUID.randomUUID().toString(),
        type = type,
        label = label,
        xRatio = x,
        yRatio = y,
        sizeRatio = if (type == KeymapControl.TYPE_JOYSTICK || type == KeymapControl.TYPE_DPAD) 0.22f else 0.11f,
    )

    /** 首次配置的默认布局：左手移动、右手开火，符合大多数横屏游戏习惯。 */
    fun defaultControls(): List<KeymapControl> = listOf(
        preset(KeymapControl.TYPE_JOYSTICK, "移动", 0.18f, 0.76f),
        preset(KeymapControl.TYPE_TAP, "开火", 0.84f, 0.74f),
    )

    private fun smallButton(context: Context, text: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            this.text = text
            isAllCaps = false
            textSize = 11f
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(context, 34)
            cornerRadius = dp(context, 12)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(context, 10), 0, dp(context, 10), 0)
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(
                android.graphics.Color.argb(
                    235,
                    Color.red(Material3Tokens.Primary),
                    Color.green(Material3Tokens.Primary),
                    Color.blue(Material3Tokens.Primary),
                ),
            )
            setOnClickListener { onClick() }
        }

    private fun simpleSeek(onChange: (Int) -> Unit) = object : android.widget.SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) = onChange(progress)
        override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {}
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
