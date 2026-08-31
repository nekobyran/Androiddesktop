package io.github.androiddesktop

import android.content.Context
import android.view.KeyEvent
import androidx.annotation.StringRes

enum class DesktopShortcutAction(@StringRes val titleRes: Int) {
    Search(R.string.shortcut_action_search),
    ToggleLauncher(R.string.shortcut_action_launcher),
    FocusPrevious(R.string.shortcut_action_focus_previous),
    FocusNext(R.string.shortcut_action_focus_next),
    MovePrevious(R.string.shortcut_action_move_previous),
    MoveNext(R.string.shortcut_action_move_next),
    ToggleFullscreen(R.string.shortcut_action_fullscreen),
    MinimizeWindow(R.string.shortcut_action_minimize),
    CloseWindow(R.string.shortcut_action_close),
}

data class DesktopShortcut(
    val keyCode: Int,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    val shift: Boolean = false,
    val meta: Boolean = false,
) {
    fun matches(event: KeyEvent): Boolean =
        event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode == keyCode &&
            event.isCtrlPressed == ctrl &&
            event.isAltPressed == alt &&
            event.isShiftPressed == shift &&
            event.isMetaPressed == meta

    fun displayLabel(): String = buildList {
        if (ctrl) add("Ctrl")
        if (alt) add("Alt")
        if (shift) add("Shift")
        if (meta) add("Meta")
        add(keyLabel(keyCode))
    }.joinToString("+")

    fun isModifierOnly(): Boolean = keyCode in MODIFIER_KEY_CODES

    private companion object {
        val MODIFIER_KEY_CODES = setOf(
            KeyEvent.KEYCODE_CTRL_LEFT,
            KeyEvent.KEYCODE_CTRL_RIGHT,
            KeyEvent.KEYCODE_ALT_LEFT,
            KeyEvent.KEYCODE_ALT_RIGHT,
            KeyEvent.KEYCODE_SHIFT_LEFT,
            KeyEvent.KEYCODE_SHIFT_RIGHT,
            KeyEvent.KEYCODE_META_LEFT,
            KeyEvent.KEYCODE_META_RIGHT,
        )

        fun keyLabel(keyCode: Int): String = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> "←"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "→"
            KeyEvent.KEYCODE_DPAD_UP -> "↑"
            KeyEvent.KEYCODE_DPAD_DOWN -> "↓"
            KeyEvent.KEYCODE_ENTER -> "Enter"
            KeyEvent.KEYCODE_ESCAPE -> "Esc"
            KeyEvent.KEYCODE_TAB -> "Tab"
            KeyEvent.KEYCODE_SPACE -> "Space"
            KeyEvent.KEYCODE_DEL -> "Backspace"
            KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"
            KeyEvent.KEYCODE_GRAVE -> "`"
            in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z ->
                ('A'.code + keyCode - KeyEvent.KEYCODE_A).toChar().toString()
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ->
                ('0'.code + keyCode - KeyEvent.KEYCODE_0).toChar().toString()
            else -> KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")
        }
    }
}

class DesktopShortcutStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): Map<DesktopShortcutAction, DesktopShortcut> = DesktopShortcutAction.entries.associateWith { action ->
        prefs.getString(action.name, null)?.let(::decode) ?: defaultFor(action)
    }

    fun save(action: DesktopShortcutAction, shortcut: DesktopShortcut) {
        require(!shortcut.isModifierOnly()) { "Shortcut requires a non-modifier key" }
        check(prefs.edit().putString(action.name, encode(shortcut)).commit()) {
            "Failed to persist shortcut"
        }
    }

    fun reset(action: DesktopShortcutAction) {
        check(prefs.edit().remove(action.name).commit()) {
            "Failed to reset shortcut"
        }
    }

    fun resetAll() {
        check(prefs.edit().clear().commit()) {
            "Failed to reset shortcuts"
        }
    }

    fun conflictFor(
        candidate: DesktopShortcut,
        except: DesktopShortcutAction,
        current: Map<DesktopShortcutAction, DesktopShortcut> = load(),
    ): DesktopShortcutAction? = current.entries.firstOrNull { (action, shortcut) ->
        action != except && shortcut == candidate
    }?.key

    fun defaultFor(action: DesktopShortcutAction): DesktopShortcut = when (action) {
        DesktopShortcutAction.Search -> DesktopShortcut(KeyEvent.KEYCODE_F, ctrl = true)
        DesktopShortcutAction.ToggleLauncher -> DesktopShortcut(KeyEvent.KEYCODE_GRAVE, ctrl = true)
        DesktopShortcutAction.FocusPrevious -> DesktopShortcut(KeyEvent.KEYCODE_DPAD_LEFT, alt = true)
        DesktopShortcutAction.FocusNext -> DesktopShortcut(KeyEvent.KEYCODE_DPAD_RIGHT, alt = true)
        DesktopShortcutAction.MovePrevious -> DesktopShortcut(KeyEvent.KEYCODE_DPAD_LEFT, alt = true, shift = true)
        DesktopShortcutAction.MoveNext -> DesktopShortcut(KeyEvent.KEYCODE_DPAD_RIGHT, alt = true, shift = true)
        DesktopShortcutAction.ToggleFullscreen -> DesktopShortcut(KeyEvent.KEYCODE_ENTER, alt = true)
        DesktopShortcutAction.MinimizeWindow -> DesktopShortcut(KeyEvent.KEYCODE_M, alt = true)
        DesktopShortcutAction.CloseWindow -> DesktopShortcut(KeyEvent.KEYCODE_W, alt = true)
    }

    private fun encode(shortcut: DesktopShortcut): String = listOf(
        shortcut.keyCode,
        shortcut.ctrl.toBit(),
        shortcut.alt.toBit(),
        shortcut.shift.toBit(),
        shortcut.meta.toBit(),
    ).joinToString(",")

    private fun decode(raw: String): DesktopShortcut {
        val parts = raw.split(',')
        require(parts.size == 5) { "Invalid shortcut record" }
        return DesktopShortcut(
            keyCode = parts[0].toInt(),
            ctrl = parts[1] == "1",
            alt = parts[2] == "1",
            shift = parts[3] == "1",
            meta = parts[4] == "1",
        )
    }

    private fun Boolean.toBit(): Int = if (this) 1 else 0

    private companion object {
        const val PREFS_NAME = "androiddesktop.shortcuts.v1"
    }
}
