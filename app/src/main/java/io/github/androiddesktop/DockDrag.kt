package io.github.androiddesktop

import android.animation.ValueAnimator
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.core.view.drawToBitmap
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.doOnPreDraw
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Owns one captured pointer, including the part of its path outside the bar. */
internal class DockDrag(private val host: MainActivity.DesktopHost) {
    private val state get() = host.dockState
    private val vertical get() = host.customization.activeDockDirection.vertical
    private val density get() = host.hostActivity.resources.displayMetrics.density
    private val reduced get() = AppMotion.reducedMotion(host.hostActivity)
    private fun axis(x: Float, y: Float) = if (vertical) y else x
    private fun View.shift(value: Float) {
        if (vertical) translationY = value else translationX = value
    }

    private data class Press(
        val key: String, val box: View, val icon: View, val id: Int,
        val x: Float, val y: Float, val grabX: Float, val grabY: Float,
        val threshold: Float, val foreground: Int,
    )
    private var press: Press? = null
    private var ghost: ImageView? = null
    private var session: Session? = null
    private var ignoreUntilUp = false
    val active get() = press != null || session != null || desktopSource != null
    val dragging get() = session != null
    private val root get() = host.rootLayer
    private val point = IntArray(2)

    private fun hit(view: View, x: Float, y: Float): Boolean {
        if (!view.isShown || view.alpha == 0f) return false
        view.getLocationOnScreen(point)
        return x >= point[0] && x < point[0] + view.width * view.scaleX &&
            y >= point[1] && y < point[1] + view.height * view.scaleY
    }

    private fun keys(): List<Pair<String, View>> = buildList {
        for (row in listOf(host.pinnedDockAppsRow, state.dockAppsRow)) {
            for (i in 0 until row.childCount) {
                val box = row.getChildAt(i)
                val key = (box.tag as? DesktopApp)?.instanceKey ?: continue
                add(key to box)
            }
        }
    }

    fun itemAt(x: Float, y: Float): View? = host.dockMagnificationItems.asReversed()
        .firstOrNull { it.container.tag is DesktopApp && hit(it.icon, x, y) }?.container

    fun binAt(x: Float, y: Float): Boolean {
        val drag = session
        return if (drag != null) drag.receiverAt(x, y, ::isDockBin) != null
        else (itemAt(x, y)?.tag as? DesktopApp)?.let { isDockBin(it.instanceKey) } == true
    }

    fun touch(owner: View, e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            ignoreUntilUp = false
            if (desktopSource != null || e.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) return false
            val box = itemAt(e.rawX, e.rawY) ?: return false
            val item = host.dockMagnificationItems.first { it.container === box }
            val icon = item.icon
            icon.getLocationOnScreen(point)
            val threshold = max(5f * density, ViewConfiguration.get(owner.context).scaledTouchSlop.toFloat())
            press = Press((box.tag as DesktopApp).instanceKey, box, icon, e.getPointerId(0),
                e.rawX, e.rawY, (e.rawX - point[0]) / icon.scaleX, (e.rawY - point[1]) / icon.scaleY,
                threshold, host.niriManager.focusedId)
            host.hideDockWindowPreview()
            state.feedback.hide()
            box.isPressed = true
            box.drawableHotspotChanged(box.width * .5f, box.height * .5f)
            owner.parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        if (ignoreUntilUp) return true
        val down = press ?: return false
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN ||
            e.getPointerId(0) != down.id || !down.box.isAttachedToWindow) {
            cancel()
            return true
        }
        val x = e.rawX
        val y = e.rawY
        val moved = max(abs(x - down.x), abs(y - down.y)) > down.threshold
        when (action) {
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && moved) start(down)
                if (dragging) follow(down, x, y)
            }
            MotionEvent.ACTION_UP -> {
                down.box.isPressed = false
                owner.parent?.requestDisallowInterceptTouchEvent(false)
                press = null
                if (dragging) {
                    follow(down, x, y)
                    finish(down, true)
                } else if (!moved || hit(down.icon, x, y)) {
                    if (e.eventTime - e.downTime >= ViewConfiguration.getLongPressTimeout() &&
                        e.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE) down.box.performLongClick()
                    else host.activateDockItem(down.box.tag as DesktopApp, down.box, down.foreground)
                }
                flushRefresh()
            }
        }
        return true
    }

    private fun start(down: Press) {
        val icon = down.icon as ImageView
        val side = (icon.width * 1.12f).roundToInt()
        val copy = ImageView(root.context).apply {
            setImageDrawable(icon.drawable.constantState?.newDrawable(resources) ?: icon.drawable)
            scaleType = icon.scaleType
            elevation = host.dp(90).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        down.box.isPressed = false
        state.dockHoverActive = false
        host.resetDockMagnification(immediate = true)
        session = Session(down.key, false)
        down.box.alpha = 0f
        root.addView(copy, FrameLayout.LayoutParams(side, side, Gravity.TOP or Gravity.LEFT))
        ghost = copy
    }

    private fun follow(down: Press, x: Float, y: Float) {
        val copy = ghost ?: return
        root.getLocationOnScreen(point)
        val lift = when (host.customization.activeDockDirection) {
            DesktopBarDirection.Bottom, DesktopBarDirection.Right -> -12f * density
            DesktopBarDirection.Top, DesktopBarDirection.Left -> 12f * density
        }
        val left = x - down.grabX * 1.12f + if (vertical) lift else 0f
        val top = y - down.grabY * 1.12f + if (vertical) 0f else lift
        copy.x = left - point[0]
        copy.y = top - point[1]
        val center = axis(left, top) + copy.layoutParams.width / 2f
        session?.move(x, y, center)
    }

    fun cancel() {
        val down = press
        if (down != null) {
            ignoreUntilUp = true
            down.box.isPressed = false
            host.dockHolder.parent?.requestDisallowInterceptTouchEvent(false)
            press = null
            if (dragging) finish(down, false)
        } else endExternal()
        flushRefresh()
    }

    private fun flushRefresh() {
        if (state.refreshPending && !active) {
            state.refreshPending = false
            host.refreshDockApps()
        }
    }

    private fun finish(down: Press, commit: Boolean) {
        val drag = session ?: return
        session = null
        val copy = ghost ?: return
        ghost = null
        val bin = drag.bin
        val released = commit && drag.section == REMOVE && drag.folder == null
        drag.reset()
        down.box.alpha = 1f
        val animate = !reduced && root.isAttachedToWindow
        if (commit) {
            val collection = drag.folder
            if (collection != null) {
                if (host.collectDockItem(collection, down.box.tag as DesktopApp)) host.removeDockPin(down.key)
            } else if (released) {
                if (down.key in host.pinnedDockIdentities) host.removeDockPin(down.key)
                else host.dockWindows(down.key).forEach(host::removeColumn)
            } else drag.commit(down.key)
        }
        val landing = if (released) bin else keys().firstOrNull { it.first == down.key }?.second
        if (!animate) {
            root.removeView(copy)
        } else if (landing == null || released) {
            if (bin != null && released) {
                bin.getLocationOnScreen(point)
                val sx = point[0] + bin.width / 2
                val sy = point[1] + bin.height / 2
                root.getLocationOnScreen(point)
                copy.animate().x(sx - point[0] - copy.width / 2f).y(sy - point[1] - copy.height / 2f)
                bin.animate().scaleX(1.12f).scaleY(1.12f).setDuration(210).withEndAction {
                    bin.animate().scaleX(1f).scaleY(1f).setDuration(200).start()
                }.start()
            }
            copy.animate().alpha(0f).scaleX(0f).scaleY(0f).setDuration(210)
                .withEndAction { root.removeView(copy) }.start()
        } else {
            root.removeView(copy)
            landing.doOnPreDraw {
                landing.getLocationOnScreen(point)
                val x = point[0] + landing.width / 2f
                val y = point[1] + landing.height / 2f
                root.getLocationOnScreen(point)
                val dx = copy.x + copy.layoutParams.width / 2f + point[0] - x
                val dy = copy.y + copy.layoutParams.height / 2f + point[1] - y
                returnToSlot(landing, dx, dy)
            }
        }
        host.updateDockAutoVisibility()
    }

    private fun returnToSlot(box: View, dx: Float, dy: Float) {
        val x = SpringState(dx)
        val y = SpringState(dy.coerceIn(-600 * density, 600 * density))
        val zoom = SpringState(1.12f)
        box.translationX = dx
        box.translationY = y.position
        animateSpring { dt ->
            val horizontal = x.advance(0f, dt, 26f, .78f, .05f)
            val rise = y.advance(0f, dt, 26f, .78f, .05f)
            val sizing = zoom.advance(1f, dt, 24f, .68f, .0005f)
            box.translationX = x.position
            box.translationY = y.position
            box.scaleX = zoom.position
            box.scaleY = zoom.position
            if (press != null || state.dockHoverActive) {
                box.translationX = 0f
                box.translationY = 0f
                box.scaleX = 1f
                box.scaleY = 1f
                false
            } else horizontal || rise || sizing
        }
    }

    private fun animateSpring(step: (Float) -> Boolean): ValueAnimator {
        var previous = 0L
        return ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val dt = ((it.currentPlayTime - previous) * .001f).coerceIn(.0005f, .05f)
                previous = it.currentPlayTime
                if (!step(dt)) it.cancel()
            }
            start()
        }
    }

    private var desktopSource: View? = null

    fun desktop(view: View, record: DesktopItemRecord?, x: Float, y: Float, drop: Boolean): Boolean {
        if (record == null || !host.isDockGlassInitialized || !host.dockGlass.isShown) {
            endExternal()
            return false
        }
        val over = overBar(x, y)
        if (drop && over && record.id != RecycleBinStore.ICON_ID && binAt(x, y)) {
            endExternal()
            host.desktopItemHost.moveToRecycleBin(listOf(record))
            return true
        }
        // 在移动桌面上拖文件夹时保留原触点，进入 Dock 后才接管拖影。
        val mobileFolder = host.customization.displayMode == DesktopDisplayMode.Android &&
            record.kind == DesktopItemKind.Folder
        if (!over && (drop || mobileFolder)) {
            endExternal()
            return false
        }
        if (!drop && desktopSource == null) {
            val icon = (view as? ViewGroup)?.getChildAt(0) ?: view
            val image = ImageView(root.context).apply {
                setImageBitmap(icon.drawToBitmap())
                elevation = host.dp(90).toFloat()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            root.addView(image, FrameLayout.LayoutParams(icon.width, icon.height, Gravity.TOP or Gravity.LEFT))
            desktopSource = view
            view.alpha = 0f
            ghost = image
        }
        root.getLocationOnScreen(point)
        ghost?.let {
            it.x = x - point[0] - it.layoutParams.width * .5f
            it.y = y - point[1] - it.layoutParams.height * .5f
        }
        if (!over) {
            clearExternalSlot()
            return false
        }
        val entry = host.dockDesktopItem(record, drop)
        if (entry == null) {
            endExternal()
            return false
        }
        return external(entry.instanceKey, x, y, drop, entry)
    }

    fun overBar(x: Float, y: Float) = host.customization.activeDockEnabled &&
        host.isDockGlassInitialized && host.dockGlass.isShown &&
        (!host.customization.mobileDockActive || hit(state.dockViewport, x, y)) &&
        hit(host.dockGlass, x, y)

    fun external(
        key: String, x: Float, y: Float, drop: Boolean, app: DesktopApp?, drawer: MobileDrawerDrag? = null,
    ): Boolean {
        if (press != null || !overBar(x, y)) {
            endExternal()
            return false
        }
        if (session == null) {
            host.resetDockMagnification(immediate = true)
        }
        val drag = session ?: Session(key, true).also {
            session = it
            host.hideDockWindowPreview()
            state.feedback.hide()
        }
        drag.move(x, y, axis(x, y))
        if (drop) {
            val folder = drag.folder
            if (folder == null) {
                val side = drawer?.side ?: ghost?.width ?: (host.customization.dockIconSizeDp * density * host.customization.dockScale).roundToInt()
                host.prepareDockArrival()?.let { arrival ->
                    drag.transferMotion(arrival)
                    arrival.fromPointer(key, x + (drawer?.dx ?: 0f), y + (drawer?.dy ?: 0f), side.toFloat())
                }
            }
            endExternal()
            if (folder != null && app != null) return host.collectDockItem(folder, app)
            drag.commit(key)
        }
        return true
    }

    private fun clearExternalSlot() {
        val drag = session ?: return
        if (!drag.external) return
        drag.reset()
        session = null
    }

    fun endExternal() {
        desktopSource?.let {
            it.alpha = 1f
            desktopSource = null
            ghost?.let(root::removeView)
            ghost = null
        }
        clearExternalSlot()
        flushRefresh()
    }

    private inner class Session(key: String, val external: Boolean) {
        private val items = keys()
        private val index = items.indexOfFirst { it.first == key }
        private val pinned = items.count { it.first in host.pinnedDockIdentities }
        private val bar = Rect().also {
            host.dockGlass.getLocationOnScreen(point)
            it.set(point[0], point[1], point[0] + host.dockGlass.width, point[1] + host.dockGlass.height)
        }
        private val resting = IntArray(items.size) { i ->
            val box = items[i].second
            box.getLocationOnScreen(point)
            if (vertical) point[1] + box.height / 2 else point[0] + box.width / 2
        }
        private val centers = resting.copyOf()
        private val canCollect = !host.isDockCollection(key) && !isDockBin(key)
        private val pitch = host.dockPitch()
        private val divider = if (host.isDockSession(key.substringBeforeLast('@'))) {
            Float.NEGATIVE_INFINITY
        } else state.dockRunningDivider.let {
            it.getLocationOnScreen(point)
            if (vertical) point[1] + it.height / 2f else point[0] + it.width / 2f
        }
        private val launcher = state.dockContentBar.getChildAt(0)
        private val displacement = Array(items.size) { SpringState(0f) }
        private val extent = SpringState(0f)
        private val rule = SpringState(0f)
        private var halfGap = 0f
        private var ruleGoal = 0f

        private fun moveFrame(half: Float, line: Float) {
            launcher.shift(-half)
            state.dockRunningDivider.shift(line)
            state.dockMinimizedRow.shift(half)
            if (!host.customization.mobileDockActive) (host.dockGlass as DockMagnifyingSurface).previewSlot(half)
        }
        private var frame: ValueAnimator? = null
        private var goal = IntArray(items.size + 2)
        private var initialized = false
        private var restingOnTarget = false
        val section get() = goal[0]
        var folder: String? = null
        var bin: View? = null
        private var highlighted: View? = null

        // The receiving icon must not evade a drop when its neighbours move.
        // Test its slot in the original row, then let the row settle around it.
        fun receiverAt(x: Float, y: Float, accepts: (String) -> Boolean): Pair<String, View>? {
            if (!bar.contains(x.toInt(), y.toInt())) return null
            val position = axis(x, y)
            for (i in items.indices) {
                val (id, box) = items[i]
                if (i == index || !accepts(id)) continue
                val half = (if (vertical) box.height else box.width) * .5f
                if (abs(position - resting[i]) <= half) return items[i]
            }
            return null
        }

        fun move(x: Float, y: Float, center: Float) {
            val away = !external && maxOf(bar.left - x, x - bar.right, bar.top - y, y - bar.bottom) > 36 * density
            val trash = receiverAt(x, y, ::isDockBin)
            bin = if (index in 0 until pinned && !external) {
                trash?.second ?: host.desktopItemHost.recycleBinAnchor()?.takeIf { away && hit(it, x, y) }
            } else null
            val target = if (canCollect && (external || index in 0 until pinned)) {
                receiverAt(x, y, host::isDockCollection)
            } else null
            folder = target?.first
            val receiving = target?.second ?: bin?.takeIf { it === trash?.second }
            if (highlighted !== receiving) {
                highlighted?.scaleX = 1f
                highlighted?.scaleY = 1f
                highlighted = receiving
                receiving?.scaleX = 1.1f
                receiving?.scaleY = 1.1f
            }
            for (i in centers.indices) {
                centers[i] = resting[i] + if (external) 0 else goal[i + 2]
            }
            val discard = away || bin != null
            val updated = DesktopCoreNative.dockDragLayout(centers, index, pinned, axis(x, y), center,
                divider, pitch, discard || folder != null, external)
            if (receiving != null) updated.fill(0, 2)
            if (goal.contentEquals(updated) && initialized && restingOnTarget == (receiving != null)) return
            restingOnTarget = receiving != null
            initialized = true
            goal = updated
            halfGap = when {
                restingOnTarget -> 0f
                section == REMOVE && index >= 0 -> -pitch / 2
                section != REMOVE && index < 0 -> pitch / 2
                else -> 0f
            }
            ruleGoal = when {
                index >= pinned && section == PIN -> pitch
                section == REMOVE && index >= pinned -> -halfGap
                else -> halfGap
            }
            ghost?.alpha = if (discard) .65f else 1f
            if (reduced) {
                items.forEachIndexed { i, pair -> pair.second.shift(goal[i + 2].toFloat()) }
                moveFrame(halfGap, ruleGoal)
            } else if (frame?.isRunning != true) {
                frame = animateSpring { dt ->
                    var running = extent.advance(halfGap, dt, 26f, .78f, .05f)
                    if (rule.advance(ruleGoal, dt, 26f, .78f, .05f)) running = true
                    moveFrame(extent.position, rule.position)
                    displacement.forEachIndexed { i, spring ->
                        if (spring.advance(goal[i + 2].toFloat(), dt, 26f, .78f, .05f)) running = true
                        items[i].second.shift(spring.position)
                    }
                    running
                }
            }
        }

        fun transferMotion(arrival: DockArrival) {
            arrival.carry(launcher, -extent.velocity)
            arrival.carry(state.dockRunningDivider, rule.velocity)
            arrival.carry(state.dockMinimizedRow, extent.velocity)
            items.forEachIndexed { i, item -> arrival.carry(item.second, displacement[i].velocity) }
        }

        fun reset() {
            frame?.cancel()
            moveFrame(0f, 0f)
            items.forEach { it.second.shift(0f) }
            highlighted?.apply {
                scaleX = 1f
                scaleY = 1f
            }
        }

        fun commit(key: String) {
            val order = if (section == PIN) host.pinnedDockIdentities else state.runningOrder
            val visible = items.takeIf { section == PIN }?.take(pinned) ?: items.drop(pinned)
            val keys = visible.map { it.first }.filter { it != key }.toMutableList()
            keys.add(goal[1].coerceAtMost(keys.size), key)
            if (section == PIN) keys.addAll(order.filterNot { it in keys })
            order.clear()
            order.addAll(keys)
            if (section == PIN) host.persistPinnedDockIdentities()
            host.refreshDockApps()
        }
    }

    companion object {
        private const val PIN = 0
        private const val REMOVE = 2
    }
}
