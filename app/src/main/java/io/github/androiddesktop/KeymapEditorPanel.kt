package io.github.androiddesktop

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.UUID
import kotlin.math.roundToInt

object KeymapEditorPanel {
    private val kinds = linkedMapOf(
        "TAP" to "点击", "JOYSTICK" to "移动", "SWIPE_FIRE" to "开火",
        "REPEAT" to "按住连点", "MULTI" to "多次点击", "MACRO" to "一键宏",
        "DPAD" to "方向", "MOUSE_LOOK" to "视角",
    )

    private fun preset(type: String, x: Float, y: Float) = KeymapControl(
        UUID.randomUUID().toString(), type, kinds.getValue(type), x, y,
        if (type == "JOYSTICK" || type == "DPAD") 0.22f else 0.11f,
    )

    fun defaultControls() = listOf(preset("JOYSTICK", 0.18f, 0.76f), preset("SWIPE_FIRE", 0.84f, 0.74f))

    fun show(context: Context, apps: List<DesktopApp>, onSaved: () -> Unit = {}) {
        AppWindowDialog(context).setTitle("虚拟按键")
            .setItems(apps.map { it.label }.toTypedArray()) { _, i -> showFor(context, apps[i], 0 to 0, onSaved) }
            .setNegativeButton("取消", null).show()
    }

    fun showFor(context: Context, app: DesktopApp, size: Pair<Int, Int>, onSaved: () -> Unit,
                place: ((KeymapProfile) -> Unit)? = null) {
        val profile = KeymapStore.load(context, app.packageName) ?: KeymapProfile(app.packageName, defaultControls())
        Editor(context, app, size, onSaved, place, profile).show()
    }

    private class Editor(
        val context: Context,
        val app: DesktopApp,
        val size: Pair<Int, Int>,
        val saved: () -> Unit,
        val place: ((KeymapProfile) -> Unit)?,
        var draft: KeymapProfile,
    ) {
        private val drafts = mutableMapOf<Boolean, KeymapProfile>()
        private fun column() = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (12 * resources.displayMetrics.density).roundToInt()
            setPadding(p, p, p, p)
        }
        private fun LinearLayout.label(value: String) = TextView(context).also {
            it.text = value
            it.setTextColor(Material3Tokens.OnSurface)
            it.textSize = 14f
            addView(it)
        }
        private fun LinearLayout.action(title: String, invoke: () -> Unit) {
            addView(BuiltinMaterialActions.tonal(context).apply {
                text = title
                setOnClickListener { invoke() }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        private fun LinearLayout.field(title: String, value: String, number: Boolean = true): EditText {
            label(title)
            return EditText(context).also {
                it.hint = title
                if (number) it.inputType = InputType.TYPE_CLASS_NUMBER
                it.setText(value)
                addView(it, LinearLayout.LayoutParams(-1, -2))
            }
        }
        private fun LinearLayout.toggle(title: String, value: Boolean, change: (Boolean) -> Unit) {
            addView(MaterialSwitch(context).apply {
                text = title
                isChecked = value
                setOnCheckedChangeListener { _, checked -> change(checked) }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        private fun dialog(title: String, body: View) = AppWindowDialog(context)
            .setTitle(title).setView(ScrollView(context).apply { addView(body) })
            .setNegativeButton("取消", null)

        private val body = column()
        private val window = dialog("虚拟按键 · " + app.label, body)
        fun show() {
            render()
            window.show()
        }

        private fun render() {
            body.removeAllViews()
            body.toggle("启用虚拟按键", draft.enabled) { draft = draft.copy(enabled = it) }
            body.toggle("共用方案", draft.shared) { shared ->
                drafts[draft.shared] = draft
                val other = drafts[shared] ?: KeymapStore.loadScope(context, app.packageName, shared)
                draft = (other ?: draft).copy(shared = shared, enabled = draft.enabled)
                render()
            }
            body.label(if (draft.shared) "修改会同步到选用共用方案的应用。" else "仅用于 " + app.label)
            if (draft.controls.any { it.type == "MACRO" }) {
                body.label("启用后锁定 ${draft.width} × ${draft.height}，关闭虚拟按键后恢复。")
            }
            draft.controls.forEachIndexed { index, key ->
                val loc = if (key.outside) "窗外" else "窗内"
                body.action("${key.label} · $loc · ${(100 * key.xRatio).roundToInt()}%, ${(100 * key.yRatio).roundToInt()}%") {
                    edit(key, index)
                }
            }
            body.action("添加按键") {
                AppWindowDialog(context).setTitle("选择按键类型").setItems(kinds.values.toTypedArray()) { _, index ->
                    val n = draft.controls.size
                    edit(preset(kinds.keys.elementAt(index), 0.2f + (n % 4) * 0.2f, 0.3f + (n / 4 % 3) * 0.2f), -1)
                }.setNegativeButton("取消", null).show()
            }
            if (place != null && draft.controls.isNotEmpty()) body.action("在画面上拖动定位") {
                window.dismiss()
                place.invoke(draft)
            }
            body.action("保存") {
                KeymapStore.save(context, draft)
                window.dismiss()
                saved()
            }
        }

        private fun edit(key: KeymapControl, index: Int) {
            val form = column()
            val editor = dialog(kinds[key.type] ?: key.label, form)
            val name = form.field("按键名称", key.label, false)
            var outside = key.outside
            form.toggle("显示在窗口外", outside) { outside = it }
            form.label("位置按应用画面的百分比计算。窗外按钮也在这个位置触发。")
            val x = form.field("横向位置 %", (key.xRatio * 100).roundToInt().toString())
            val y = form.field("纵向位置 %", (key.yRatio * 100).roundToInt().toString())
            val scale = form.field("大小 % · 4 至 40", (key.sizeRatio * 100).roundToInt().toString())
            val opacity = form.field("不透明度 % · 10 至 100", (key.opacity * 100).roundToInt().toString())
            var code = key.keyCode
            val binding = BuiltinMaterialActions.outlined(context)
            fun refreshBinding() {
                binding.text = if (code == 0) "绑定实体键" else KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
            }
            refreshBinding()
            binding.setOnClickListener {
                binding.isFocusableInTouchMode = true
                binding.requestFocus()
                binding.text = "请按下实体键"
                binding.setOnKeyListener { _, incoming, event ->
                    if (incoming == KeyEvent.KEYCODE_BACK) false else {
                        if (event.action == KeyEvent.ACTION_UP) {
                            code = incoming
                            refreshBinding()
                            binding.setOnKeyListener(null)
                        }
                        true
                    }
                }
            }
            form.addView(binding)
            form.action("解除实体键") {
                code = 0
                binding.setOnKeyListener(null)
                refreshBinding()
            }
            val interval = if (key.type in listOf("REPEAT", "MULTI"))
                form.field("间隔毫秒", key.intervalMs.toString()) else null
            val count = if (key.type == "MULTI") form.field("点击次数", key.count.toString()) else null
            val macro = key.type == "MACRO"
            val w = if (macro) form.field("绑定宽度 px", (draft.width.takeIf { it > 0 } ?: size.first).toString()) else null
            val h = if (macro) form.field("绑定高度 px", (draft.height.takeIf { it > 0 } ?: size.second).toString()) else null
            val script = if (macro) {
                form.label("同一方案共用分辨率。每行一条命令，坐标用像素，时间用毫秒。\ntap x y\nwait 毫秒\nswipe x1 y1 x2 y2 毫秒\ndown x y\nmove x y\nup")
                form.field("宏命令", key.commands, false).apply {
                    minLines = 4
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                }
            } else null
            val error = form.label("").apply { setTextColor(Material3Tokens.Error) }
            form.action("确定") {
                fun EditText.value() = text.toString().toIntOrNull() ?: -1
                val width = w?.value() ?: draft.width
                val height = h?.value() ?: draft.height
                val steps = script?.text?.toString().orEmpty()
                val issue = when {
                    x.value() !in 0..100 || y.value() !in 0..100 -> "位置须在 0 至 100 之间"
                    scale.value() !in 4..40 || opacity.value() !in 10..100 -> "请按标注范围设置大小和不透明度"
                    interval != null && interval.value() < 1 -> "间隔至少为 1 毫秒"
                    count != null && count.value() < 1 -> "请填写点击次数"
                    code != 0 && draft.controls.withIndex().any { it.index != index && it.value.keyCode == code } -> "这个实体键已绑定"
                    macro && (width !in 160..4096 || height !in 160..4096) -> "请绑定 160 至 4096 像素的宽和高"
                    macro -> KeymapMacroEngine.validate(steps, width, height) ?:
                        draft.controls.withIndex().filter { it.index != index && it.value.type == "MACRO" }
                            .firstNotNullOfOrNull { item -> KeymapMacroEngine.validate(item.value.commands, width, height)
                                ?.let { item.value.label + " · " + it } }
                    else -> null
                }
                if (issue != null) {
                    error.text = issue
                    return@action
                }
                val update = key.copy(label = name.text.toString().ifBlank { kinds.getValue(key.type) },
                    outside = outside, keyCode = code, xRatio = x.value() / 100f, yRatio = y.value() / 100f,
                    sizeRatio = scale.value() / 100f, opacity = opacity.value() / 100f,
                    commands = steps, intervalMs = interval?.value() ?: key.intervalMs, count = count?.value() ?: key.count)
                val items = draft.controls.toMutableList()
                if (index < 0) items.add(update) else items[index] = update
                draft = draft.copy(controls = items, width = width, height = height)
                editor.dismiss()
                render()
            }
            if (index >= 0) form.action("删除此键") {
                draft = draft.copy(controls = draft.controls.filterNot { it.id == key.id })
                editor.dismiss()
                render()
            }
            editor.show()
        }
    }
}
