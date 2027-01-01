package io.github.androiddesktop

import android.content.ClipData
import android.content.Context
import android.view.DragEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout

/** A stationary hold opens the tile menu on release. Moving after the hold starts a local drag. */
internal class StartTileButton(context: Context, private val identity: String) : FrameLayout(context) {
    private data class Drag(val key: String)
    private var down = false
    private var held = false
    private var startX = 0f
    private var startY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private lateinit var openMenu: () -> Boolean

    fun bindHold(menu: () -> Boolean, drop: (String) -> Unit) {
        openMenu = menu
        setOnLongClickListener {
            if (!down) return@setOnLongClickListener openMenu()
            held = true
            parent.requestDisallowInterceptTouchEvent(true)
            true
        }
        setOnDragListener { _, event ->
            val drag = event.localState as? Drag ?: return@setOnDragListener false
            if (drag.key == identity) return@setOnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_ENTERED -> isPressed = true
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> isPressed = false
                DragEvent.ACTION_DROP -> {
                    isPressed = false
                    post { if (isAttachedToWindow) drop(drag.key) }
                }
            }
            true
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                down = true
                startX = event.x
                startY = event.y
            }
            MotionEvent.ACTION_MOVE -> if (held) {
                val dx = event.x - startX
                val dy = event.y - startY
                if (dx * dx + dy * dy > slop * slop) {
                    held = false
                    val data = ClipData.newPlainText("Start tile", "")
                    if (!startDragAndDrop(data, View.DragShadowBuilder(this), Drag(identity), 0)) openMenu()
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                down = false
                val showMenu = held && event.actionMasked == MotionEvent.ACTION_UP
                held = false
                val consumed = super.onTouchEvent(event)
                if (showMenu) openMenu()
                return consumed
            }
        }
        return super.onTouchEvent(event)
    }
}
