package io.github.androiddesktop

import org.junit.Assert.assertEquals
import org.junit.Test

class WindowStackOrderTest {
    private fun entry(
        id: Int,
        focused: Boolean = false,
        dialog: Boolean = false,
        fullscreen: Boolean = false,
        pinned: Boolean = false,
    ) = WindowStackOrder.Entry(id, focused, dialog, fullscreen, pinned)

    @Test
    fun pinnedWindowDrawsAboveFocusedOrdinaryWindow() {
        val order = WindowStackOrder.order(
            listOf(
                entry(1, focused = true),
                entry(2),
                entry(3, pinned = true),
            ),
        )
        assertEquals(listOf(2, 1, 3), order)
    }

    @Test
    fun focusedPinnedIsTopmostAmongPinned() {
        val order = WindowStackOrder.order(
            listOf(
                entry(1, pinned = true),
                entry(2, focused = true, pinned = true),
                entry(3, focused = false),
            ),
        )
        assertEquals(listOf(3, 1, 2), order)
    }

    @Test
    fun focusedFullscreenCoversPinnedWindow() {
        val order = WindowStackOrder.order(
            listOf(
                entry(1, pinned = true),
                entry(2, focused = true, fullscreen = true),
                entry(3),
            ),
        )
        assertEquals(listOf(3, 1, 2), order)
    }

    @Test
    fun dialogsStayAbovePinnedWindowsAndFocusedDialogIsLast() {
        val order = WindowStackOrder.order(
            listOf(
                entry(1, pinned = true),
                entry(2, focused = true, dialog = true),
                entry(3, dialog = true),
                entry(4, focused = false),
            ),
        )
        assertEquals(listOf(4, 1, 3, 2), order)
    }

    @Test
    fun emptyInputProducesEmptyOrder() {
        assertEquals(emptyList<Int>(), WindowStackOrder.order(emptyList()))
    }
}
