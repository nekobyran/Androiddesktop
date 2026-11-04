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
    ToggleFloating(R.string.shortcut_action_toggle_floating),
    SwitchFloatingTilingFocus(R.string.shortcut_action_switch_layout_focus),
    FocusUp(R.string.shortcut_action_focus_up),
    FocusDown(R.string.shortcut_action_focus_down),
    MoveUp(R.string.shortcut_action_move_up),
    MoveDown(R.string.shortcut_action_move_down),
    ColumnThird(R.string.shortcut_action_column_third),
    ColumnHalf(R.string.shortcut_action_column_half),
    ColumnTwoThirds(R.string.shortcut_action_column_two_thirds),
    ColumnFull(R.string.shortcut_action_column_full),
    HeightThird(R.string.shortcut_action_height_third),
    HeightHalf(R.string.shortcut_action_height_half),
    HeightTwoThirds(R.string.shortcut_action_height_two_thirds),
    HeightFull(R.string.shortcut_action_height_full),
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

        fun isModifierOnly(): Boolean = DesktopCoreNative.shortcutIsModifierOnly(keyCode)

    fun packed(): Long = DesktopCoreNative.shortcutPack(keyCode, ctrl, alt, shift, meta)

    private companion object {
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
                prefs.getString(action.name, null)?.let { decodePacked(DesktopCoreNative.shortcutDecodeRecord(it)) } ?: defaultFor(action)
    }

    fun save(action: DesktopShortcutAction, shortcut: DesktopShortcut) {
        require(!shortcut.isModifierOnly()) { "Shortcut requires a non-modifier key" }
                check(prefs.edit().putString(action.name, DesktopCoreNative.shortcutEncodeRecord(shortcut.packed())).commit()) {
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
    ): DesktopShortcutAction? {
        val actions = current.keys.toList()
        val conflictIndex = DesktopCoreNative.shortcutConflictIndex(
            current = LongArray(actions.size) { index -> current.getValue(actions[index]).packed() },
            candidate = candidate.packed(),
            exceptIndex = actions.indexOf(except),
        )
        return actions.getOrNull(conflictIndex)
    }

    fun defaultFor(action: DesktopShortcutAction): DesktopShortcut =
        decodePacked(DesktopCoreNative.shortcutDefaultPacked(action.ordinal))


    

        private fun decodePacked(packed: Long): DesktopShortcut {
        val values = DesktopCoreNative.shortcutUnpack(packed)
        require(values.size == 5) { "Shortcut unpack shape mismatch" }
        return DesktopShortcut(
            keyCode = values[0],
            ctrl = values[1] != 0,
            alt = values[2] != 0,
            shift = values[3] != 0,
            meta = values[4] != 0,
        )
    }


    



    private companion object {
        const val PREFS_NAME = "androiddesktop.shortcuts.v1"
    }
}
