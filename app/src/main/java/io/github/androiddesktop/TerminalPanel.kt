package io.github.androiddesktop

import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton

/**
 * 独立命令行 / 终端应用（需求 18）。
 *
 * - 输出区是 [TerminalEmulatorView]（字符网格 + ANSI/VT100 解析 + 备用屏），
 *   配 [TerminalSession] 的 pty 后端，能真正承载 vim / top 这类命令行 UI。
 * - pty 下：行输入把整行送进 shell（cd/export 状态天然延续）；一旦有子进程接管终端
 *   （top/vi/less 等全屏程序在前台），自动切到原始按键模式——隐藏行输入、网格取焦点，
 *   硬件按键与软键盘输入逐字写进 pty，退出后自动回到行输入。
 * - 没有 pty 时退回管道模式，行输入 + 历史记录的行为与旧版一致。
 * - 内置命令（`help` / `app list` / `window list` / `sys info` / `linux …`）走
 *   [ShellCommandBus]，其余整行交给终端里的真实 shell（pty）。
 * - 外观（背景不透明度 / 字号 / 模拟透明背景）由 [TerminalAppearance] 控制。
 */
class TerminalPanel(
    context: Context,
    private val bus: ShellCommandBus,
    private val initialAppearance: TerminalAppearance = TerminalAppearance(),
    private val onStatus: (String) -> Unit = {},
) : LinearLayout(context), BuiltinDisplayTarget {

    private val emulator = TerminalEmulatorView(context)
    /** 终端会话：pty 优先，失败自动降级管道（提示写进首行）。 */
    private val session = TerminalSession(
        context = context,
        onOutput = { text -> emulator.feed(text) },
        onOutputBytes = { bytes -> emulator.feed(bytes) },
        linux = bus.linuxEnvironment(),
        onForegroundChanged = { busy -> post { setRawMode(busy) } },
    )
    private val input = EditText(context)
    private val extraKeys = TerminalExtraKeys(context, ::sendExtraKey) { active ->
        val target = if (active || rawMode) emulator else input
        target.requestFocus()
        if (active) showSoftKeyboard(target)
    }
    private val rootContainer = LinearLayout(context)
    private var inputRow: LinearLayout? = null
    private val history = ArrayList<String>()
    private var historyIndex = -1
    private var appearance = initialAppearance
    /** pty 里全屏子进程在前台时为 true：行输入隐藏，按键直通终端。 */
    private var rawMode = false
    /** 命令回显与提示符也走终端网格，保证滚动与颜色一致。 */
    private val echoEnabled = true

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.TRANSPARENT)

        rootContainer.orientation = VERTICAL
        rootContainer.setBackgroundColor(Color.TRANSPARENT)
        applyAppearance()
        addView(rootContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        emulator.setTextSize(appearance.normalizedFontSize)
        emulator.setTerminalBackground(terminalSurface())
        rootContainer.addView(emulator, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        rootContainer.addView(extraKeys, LayoutParams(-1, dp(75)))
        rootContainer.addView(buildInputRow())

        appendLine("NEKO 终端  ·  输入 help 查看内置命令\n")
        if (bus.linuxEnvironment().isInstalled()) appendLine("[linux] 已检测到 rootfs\n")

        // 需求 18：pty 输入 / 尺寸接线；start() 会在首行写明用的是 pty 还是管道。
        emulator.onInput = { bytes -> session.write(extraKeys.modified(bytes)) }
        emulator.onResized = { cols, rows -> session.resize(cols, rows) }
        emulator.setOnClickListener {
            emulator.requestFocus()
            if (rawMode) showSoftKeyboard(emulator)
        }
        session.start()
        if (!session.usingPty) extraKeys.visibility = GONE
        applyBuiltinMode(GlobalUiScale.mode(context))
    }

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        val phone = mode == DesktopDisplayMode.Android
        val position = if (phone) 2 else 1
        if (rootContainer.indexOfChild(extraKeys) != position) {
            rootContainer.removeView(extraKeys)
            rootContainer.addView(extraKeys, position, LayoutParams(-1, dp(if (phone) 96 else 75)))
        }
    }

    override fun handleMobileBack(): Boolean {
        if (!extraKeys.hasModifier) return false
        extraKeys.clearModifiers()
        return true
    }

    private fun sendExtraKey(key: String) {
        if (key.length == 1) {
            if (rawMode || extraKeys.hasModifier) emulator.onInput?.invoke(key.toByteArray())
            else input.text.replace(minOf(input.selectionStart, input.selectionEnd),
                maxOf(input.selectionStart, input.selectionEnd), key)
            return
        }
        val code = when (key) {
            "ESC" -> KeyEvent.KEYCODE_ESCAPE
            "TAB" -> KeyEvent.KEYCODE_TAB
            "HOME" -> KeyEvent.KEYCODE_MOVE_HOME
            "END" -> KeyEvent.KEYCODE_MOVE_END
            "PGUP" -> KeyEvent.KEYCODE_PAGE_UP
            "PGDN" -> KeyEvent.KEYCODE_PAGE_DOWN
            "LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
            "RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "UP" -> KeyEvent.KEYCODE_DPAD_UP
            "DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
            else -> error("Unknown terminal key $key")
        }
        val direct = rawMode || extraKeys.hasModifier || key in listOf("ESC", "TAB", "PGUP", "PGDN")
        val target = if (direct) emulator else input
        target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun buildInputRow(): View {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(8))
            setBackgroundColor(surfaceTint("#141814"))
        }
        inputRow = row
        val prompt = TextView(context).apply {
            text = "\$ "
            DesktopTypography.bind(this, DesktopFontRole.Mono)
            setTextColor(Color.parseColor("#7FE38C"))
            textSize = appearance.normalizedFontSize
        }
        row.addView(prompt)
        input.apply {
            DesktopTypography.bind(this, DesktopFontRole.Mono)
            setTextColor(Color.parseColor("#F0F5F0"))
            setHintTextColor(Color.parseColor("#6E7A6E"))
            hint = "输入命令…"
            textSize = appearance.normalizedFontSize
            background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = true
            setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_ENTER -> { submit(); true }
                    KeyEvent.KEYCODE_DPAD_UP -> { recallHistory(-1); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { recallHistory(1); true }
                    else -> false
                }
            }
        }
        row.addView(input, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(toolButton("运行") { submit() })
        return row
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!rawMode) input.requestFocus()
    }

    override fun onDetachedFromWindow() {
        session.close()
        super.onDetachedFromWindow()
    }

    /**
     * 需求 18：前台进程组不是 shell → 有全屏 TUI 在跑。
     * 隐藏行输入、把焦点交给终端网格，按键才能逐字进入 pty；TUI 退出后自动还原。
     */
    private fun setRawMode(enabled: Boolean) {
        if (rawMode == enabled) return
        rawMode = enabled
        extraKeys.clearModifiers()
        inputRow?.visibility = if (enabled) GONE else VISIBLE
        if (enabled) {
            emulator.requestFocus()
            showSoftKeyboard(emulator)
        } else {
            input.requestFocus()
        }
    }

    private fun showSoftKeyboard(target: View) {
        val manager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        manager?.showSoftInput(target, 0)
    }

    private fun submit() {
        val line = input.text.toString().trim()
        if (line.isEmpty()) return
        input.setText("")
        history.add(line)
        historyIndex = history.size
        runCommand(line)
    }

    private fun recallHistory(delta: Int) {
        if (history.isEmpty()) return
        historyIndex = (historyIndex + delta).coerceIn(0, history.size)
        input.setText(if (historyIndex in history.indices) history[historyIndex] else "")
        input.setSelection(input.text.length)
    }

    /** 在后台线程执行命令，输出回主线程刷新。 */
    fun runCommand(line: String) {
        // 需求 18：pty 模式下普通命令交给真 shell 执行（回显、作业控制、TUI 全归它管）。
        if (session.usingPty && !bus.isBuiltinCommand(line)) {
            if (!session.write((line + "\r").toByteArray(Charsets.UTF_8))) {
                appendLine("[neko] 写入 pty 失败")
            }
            onStatus("已发送：$line")
            return
        }
        appendLine("> $line")
        Thread({
            val result = runCatching { bus.execute(line) { chunk -> post { appendText(chunk) } } }
                .getOrElse { ShellCommandResult(false, "错误：${it.message}") }
            post {
                if (result.output.isNotBlank()) appendText(result.output.trimEnd() + "\n")
                if (!result.success) appendText("[exit=${result.exitCode}]\n")
                onStatus(if (result.success) "命令完成：$line" else "命令失败：$line")
            }
        }, "neko-terminal-cmd").apply { isDaemon = true; start() }
    }

    private fun appendLine(text: String) = appendText(text + "\n")

    private fun appendText(text: String) {
        if (!echoEnabled) return
        // 统一把 CRLF 归一成 LF：终端网格自己处理换行与滚动。
        emulator.feed(text.replace("\r\n", "\n").replace('\r', '\n'))
    }

    private fun applyAppearance() {
        // 需求 18：透明模式不再靠整层 alpha 叠加，而是每一层容器自身用半透明底色，
        // 这样壁纸能逐层透出，也不会出现整窗一起变淡、文字发灰的问题。
        rootContainer.setBackgroundColor(surfaceTint("#0E120E"))
        inputRow?.setBackgroundColor(surfaceTint("#141814"))
        extraKeys.setBackgroundColor(surfaceTint(extraKeys.surfaceColor))
        setBackgroundColor(Color.TRANSPARENT)
        emulator.setTerminalBackground(terminalSurface())
        emulator.setTextSize(appearance.normalizedFontSize)
        input.textSize = appearance.normalizedFontSize
    }

    /**
     * 需求 18：透明模式下根容器已经按不透明度铺了一层底色，
     * 网格再画同色半透明会把两层 alpha 叠成更不透明的效果；
     * 因此透明模式让网格自身完全透明，只保留根容器那一层。
     */
    private fun terminalSurface(): Int =
        if (appearance.transparentBackground) Color.TRANSPARENT else surfaceTint("#0E120E")

    /** 按当前外观取容器底色：非透明模式完全不透明，透明模式按不透明度给 alpha。 */
    private fun surfaceTint(hex: String): Int = surfaceTint(Color.parseColor(hex))

    private fun surfaceTint(base: Int): Int {
        val alpha = if (appearance.transparentBackground) {
            (255 * appearance.normalizedOpacity / 100).coerceIn(0, 255)
        } else {
            255
        }
        return Color.argb(alpha, Color.red(base), Color.green(base), Color.blue(base))
    }

    /** 需求 18：模拟透明背景是否生效（只读，供主代理判断窗口壳层外观）。 */
    fun windowSurfaceTransparent(): Boolean = appearance.transparentBackground

    /** 记录被改写过的容器，退出透明模式时还原各自原始背景。 */
    private val chromeOriginals = java.util.WeakHashMap<ViewGroup, android.graphics.drawable.Drawable?>()

    /**
     * 需求 18：把承载终端的窗口壳层同步为透明 / 普通外观。
     *
     * 透明模式：清空底板 background 并关闭 clipToOutline，让桌面壁纸真正透出（否则透出的只是
     * 窗口底板 Material Surface 的底色）；非透明模式：恢复 Material3 Surface 圆角底板。
     */
    fun applyWindowChrome(host: ViewGroup) {
        applyChromeTo(host)
        // 需求 18：真正挡住壁纸的是外层 BorderlessDesktopWindow 的圆角底板，
        // 只清内层 FrameLayout 时「模拟透明」仍然透出一块不透明窗口色。
        // 因此把 host 到窗口之间的各层容器一起同步（无背景的容器不受影响）。
        var ancestor = host.parent
        while (ancestor is ViewGroup) {
            applyChromeTo(ancestor)
            if (ancestor is BorderlessDesktopWindow) break
            ancestor = ancestor.parent
        }
    }

    private fun applyChromeTo(host: ViewGroup) {
        val transparent = appearance.transparentBackground
        if (transparent) {
            // 首次改写前记住原底板，透明关闭时才能精确还原（不同窗口底板色并不相同）。
            if (!chromeOriginals.containsKey(host)) chromeOriginals[host] = host.background
            host.background = null
            host.clipToOutline = false
        } else {
            // 没被透明模式改写过就保持窗口原有底板，避免首次打开时换掉 Material 色。
            val original = chromeOriginals.remove(host) ?: return
            host.background = original
            host.clipToOutline = true
        }
    }

    /** 主代理可在设置面板中微调随机外观时设置。 */
    fun updateAppearance(newValue: TerminalAppearance) {
        if (appearance == newValue) return
        appearance = newValue
        applyAppearance()
    }

    private fun toolButton(text: String, onClick: () -> Unit): MaterialButton =
        BuiltinMaterialActions.tonal(context).apply {
            this.text = text
            setOnClickListener { onClick() }
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
