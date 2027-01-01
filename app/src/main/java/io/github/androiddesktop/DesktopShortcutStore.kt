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
    FocusFirst(R.string.shortcut_action_focus_first),
    FocusLast(R.string.shortcut_action_focus_last),
    MoveFirst(R.string.shortcut_action_move_first),
    MoveLast(R.string.shortcut_action_move_last),
    CenterColumn(R.string.shortcut_action_center_column),
    CenterVisible(R.string.shortcut_action_center_visible),
    CycleWidth(R.string.shortcut_action_cycle_width),
    CycleWidthBack(R.string.shortcut_action_cycle_width_back),
    CycleHeight(R.string.shortcut_action_cycle_height),
    ResetHeight(R.string.shortcut_action_reset_height),
    MaximizeColumn(R.string.shortcut_action_maximize_column),
    GrowWidth(R.string.shortcut_action_grow_width),
    ShrinkWidth(R.string.shortcut_action_shrink_width),
    GrowHeight(R.string.shortcut_action_grow_height),
    ShrinkHeight(R.string.shortcut_action_shrink_height),
    ConsumeWindow(R.string.shortcut_action_consume_window),
    ExpelWindow(R.string.shortcut_action_expel_window),
    ConsumeLeft(R.string.shortcut_action_consume_left),
    ConsumeRight(R.string.shortcut_action_consume_right),
    WorkspaceUp(R.string.shortcut_action_workspace_up),
    WorkspaceDown(R.string.shortcut_action_workspace_down),
    MoveWorkspaceUp(R.string.shortcut_action_move_workspace_up),
    MoveWorkspaceDown(R.string.shortcut_action_move_workspace_down),
    WorkspacePrevious(R.string.shortcut_action_workspace_previous),
    Overview(R.string.shortcut_action_overview),
    ToggleTabs(R.string.shortcut_action_toggle_tabs),
    FocusSpace1(R.string.shortcut_action_focus_space_1),
    FocusSpace2(R.string.shortcut_action_focus_space_2),
    FocusSpace3(R.string.shortcut_action_focus_space_3),
    FocusSpace4(R.string.shortcut_action_focus_space_4),
    FocusSpace5(R.string.shortcut_action_focus_space_5),
    FocusSpace6(R.string.shortcut_action_focus_space_6),
    FocusSpace7(R.string.shortcut_action_focus_space_7),
    FocusSpace8(R.string.shortcut_action_focus_space_8),
    FocusSpace9(R.string.shortcut_action_focus_space_9),
    SendColumn1(R.string.shortcut_action_send_column_1),
    SendColumn2(R.string.shortcut_action_send_column_2),
    SendColumn3(R.string.shortcut_action_send_column_3),
    SendColumn4(R.string.shortcut_action_send_column_4),
    SendColumn5(R.string.shortcut_action_send_column_5),
    SendColumn6(R.string.shortcut_action_send_column_6),
    SendColumn7(R.string.shortcut_action_send_column_7),
    SendColumn8(R.string.shortcut_action_send_column_8),
    SendColumn9(R.string.shortcut_action_send_column_9),
    Scratchpad(R.string.shortcut_action_scratchpad),
    ExpandColumn(R.string.shortcut_action_expand_column),
    MaximizeEdges(R.string.shortcut_action_maximize_edges),
    ShortcutMap(R.string.shortcut_action_map),
    SwapWindowLeft(R.string.shortcut_action_swap_left),
    SwapWindowRight(R.string.shortcut_action_swap_right),
    SwapLeftStay(R.string.shortcut_action_swap_left_stay),
    SwapRightStay(R.string.shortcut_action_swap_right_stay),
    FocusWindowOrWorkspaceUp(R.string.shortcut_action_window_workspace_up),
    FocusWindowOrWorkspaceDown(R.string.shortcut_action_window_workspace_down),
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

    fun displayLabel(style: SuperKeyStyle = SuperKeyStyle.Text): String =
        displayedKeys(style).joinToString("+")

    internal fun displayedKeys(style: SuperKeyStyle) = keycaps().map {
        if (it == "Meta") style.caption else it
    }

    internal fun keycaps(): List<String> = buildList {
        if (ctrl) add("Ctrl")
        if (alt) add("Alt")
        if (shift) add("Shift")
        if (meta) add("Meta")
        add(keyLabel(keyCode))
    }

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
            KeyEvent.KEYCODE_PAGE_UP -> "PgUp"
            KeyEvent.KEYCODE_PAGE_DOWN -> "PgDn"
            KeyEvent.KEYCODE_MOVE_HOME -> "Home"
            KeyEvent.KEYCODE_MOVE_END -> "End"
            KeyEvent.KEYCODE_MINUS -> "−"
            KeyEvent.KEYCODE_EQUALS -> "="
            KeyEvent.KEYCODE_LEFT_BRACKET -> "["
            KeyEvent.KEYCODE_RIGHT_BRACKET -> "]"
            KeyEvent.KEYCODE_COMMA -> ","
            KeyEvent.KEYCODE_PERIOD -> "."
            KeyEvent.KEYCODE_SLASH -> "/"
            KeyEvent.KEYCODE_BACKSLASH -> "\\"
            KeyEvent.KEYCODE_PLUS -> "+"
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
    private val app = context.applicationContext
    private val settings = DesktopCustomizationStore(app)
    private val prefs get() = modePreferences(app, PREFS_NAME, settings.displayMode())

    var niriBindings: Boolean
        get() = prefs.getBoolean("niri_bindings", true)
        set(value) { prefs.edit().putBoolean("niri_bindings", value).apply() }

    fun load(): Map<DesktopShortcutAction, DesktopShortcut> {
        val source = prefs
        val offset = if (source.getBoolean("niri_bindings", true)) 1000 else 0
        return DesktopShortcutAction.entries.associateWith { action ->
            source.getString(action.name, null)?.let { decodePacked(DesktopCoreNative.shortcutDecodeRecord(it)) }
                ?: decodePacked(DesktopCoreNative.shortcutDefaultPacked(action.ordinal + offset))
        }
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
        check(prefs.edit().clear().putBoolean("mode_initialized", true).commit()) {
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
        decodePacked(DesktopCoreNative.shortcutDefaultPacked(action.ordinal + if (niriBindings) 1000 else 0))


    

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
