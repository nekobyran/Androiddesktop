package io.github.androiddesktop

import android.graphics.Bitmap
import android.os.SystemClock

/**
 * 伪窗口冻结控制器（需求 01）。
 *
 * 状态机：Active（获得焦点、正常绘制）→ Idle（失焦但仍在阈值内）→ Frozen（失焦超过阈值，
 * 内容层替换为最后一帧静态截图）。重新获得焦点立即回到 Active 并请求解冻。
 *
 * ## 关于「按单线程限制 CPU 配额」
 * Android 应用层没有给单个线程设 CPU 配额/性能预算的公开 API：`Process.setThreadPriority`
 * 只能调优先级（nice 值），`cgroup`/`sched` 控制在非 root 环境不可写，且系统调度器会统一
 * 回收。宿主默认只对失焦窗口限帧并降低对应编码线程优先级；只有明确启用冻结的宿主
 * 才应调用本控制器的心跳并将真实截图替换到内容层。
 *
 * 控制器本身不持有 View，只维护状态与截帧结果，宿主通过 [FreezeTarget] 完成实际截帧与替换。
 */
class WindowFreezeController(
    /** 失焦后多久冻结；默认 5 分钟（需求给定）。 */
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    /** 单调时钟，便于测试注入。 */
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    /** 实际截帧与视图替换的宿主回调。 */
    private val target: FreezeTarget,
) {
    enum class State { Active, Idle, Frozen }

    /** 宿主实现：把窗口当前画面截成 Bitmap，并负责把内容层替换/还原。 */
    interface FreezeTarget {
        fun canCheckEarly(windowId: Int): Boolean = false
        fun nextCaptureDelayMs(windowId: Int): Long = CAPTURE_RETRY_DELAY_MS
        /** 异步截取窗口最后一帧；回调在主线程。返回 null 表示当前无法截帧（例如仍在首帧）。 */
        fun captureFrozenFrame(windowId: Int, callback: (Bitmap?) -> Unit)
        /** 把内容层替换为静态帧（停止 Surface 刷新）。 */
        fun applyFrozenFrame(windowId: Int, frame: Bitmap)
        /**
         * 撤掉静态帧并恢复内容层（恢复 Surface 刷新）。
         *
         * [frame] 的所有权移交给宿主：宿主必须先把 ImageView/Drawable 与它解绑，再调用
         * [Bitmap.recycle]。内嵌 Surface 需要等待首帧确认后才能撤图，因此不能在控制器里立即回收。
         */
        fun clearFrozenFrame(windowId: Int, frame: Bitmap)
    }

    private class Entry(
        var state: State,
        var lastFocusAt: Long,
        var visible: Boolean = true,
        var checkAfterMs: Long = Long.MAX_VALUE,
        var frozenAt: Long = 0L,
        var frame: Bitmap? = null,
        var lastCaptureAttemptAt: Long? = null,
        var retryDelayMs: Long = CAPTURE_RETRY_DELAY_MS,
        var awaitingFrame: Boolean = false,
    )

    private val entries = LinkedHashMap<Int, Entry>()
    private val lock = Any()
    private var focusedId: Int = -1
    private val recent = LinkedHashSet<Int>()
    /** 正在截帧的窗口 id 集合；同一时刻最多一个元素，用集合表达便于将来扩展为并行。 */
    private val capturing = mutableSetOf<Int>()
    /** tick 序号与预算所属 tick：保证「每次心跳最多 3 个」的预算按 tick 生效，链式续跑不重置。 */
    private var tickSeq = 0
    private var budgetTick = -1
    /** 当前 tick 剩余可处理数量。 */
    private var remainingThisTick = 0
    /** 本轮已尝试的窗口；截图暂不可用时留到下一轮重试，不重置失焦计时。 */
    private val attemptedThisTick = mutableSetOf<Int>()

    /** 记录某窗口的焦点变化。focused=true 时把其它窗口全部转 Idle（不再视为活跃）。 */
    fun onFocusChanged(windowId: Int, focused: Boolean) = synchronized(lock) {
        val now = clock()
        if (focused) {
            if (focusedId != windowId) {
                recent.remove(windowId)
                recent.add(windowId)
                if (recent.size > RECENT_WINDOWS) recent.remove(recent.first())
            }
            focusedId = windowId
            entries.forEach { (id, entry) ->
                // 需求 01：其它窗口「刚失去焦点」时也要把计时起点重置为现在，
                // 否则一个长时间保持焦点的窗口在新窗口获得焦点后会沿用很久以前的
                // lastFocusAt，下一次心跳即被误冻结，而不是失焦 5 分钟后才冻结。
                if (id != windowId && entry.state == State.Active) {
                    entry.state = State.Idle
                    entry.lastFocusAt = now
                    entry.lastCaptureAttemptAt = null
                }
            }
            val entry = entries.getOrPut(windowId) { Entry(State.Active, now) }
            entry.lastFocusAt = now
            entry.lastCaptureAttemptAt = null
            if (entry.state == State.Frozen) thaw(windowId, entry)
            entry.state = State.Active
        } else {
            // 首次上报失焦也要建条目，否则从未聚焦过的窗口永远不会进入冻结计时。
            val entry = entries.getOrPut(windowId) { Entry(State.Idle, now) }
            if (focusedId == windowId) focusedId = -1
            // 只有「刚失去焦点」时才重置计时；重复上报失焦不应把 5 分钟倒计时一直清零。
            if (entry.state == State.Active) {
                entry.state = State.Idle
                entry.lastFocusAt = now
                entry.lastCaptureAttemptAt = null
            }
        }
    }

    /**
     * 记录窗口是否参与工作区布局。最小化/关闭动画中的窗口不可见，不能截帧，也不应该沿用
     * 失焦时间：重新显示时重新开始完整倒计时。冻结状态本身不被最小化覆盖，恢复后仍是静态帧，
     * 直到窗口重新获得焦点才解冻。
     */
    fun onVisibilityChanged(windowId: Int, visible: Boolean, checkAfterMs: Long = idleTimeoutMs) {
        synchronized(lock) {
            val entry = entries.getOrPut(windowId) { Entry(State.Idle, clock(), visible = visible) }
            entry.checkAfterMs = checkAfterMs
            if (entry.visible == visible) return@synchronized
            entry.visible = visible
            if (!visible) recent.remove(windowId)
            if (visible && entry.state == State.Idle) {
                entry.lastFocusAt = clock()
                entry.lastCaptureAttemptAt = null
            }
        }
    }

    // Only a crowded external grid supplies an early deadline. Preserve the
    // normal grace for the four windows the user is switching between.
    private fun delayFor(id: Int, entry: Entry): Long {
        val regular = minOf(idleTimeoutMs, entry.checkAfterMs)
        return if (regular < idleTimeoutMs && id !in recent) minOf(regular, DENSE_PARK_MS) else regular
    }

    /** 距最近可见失焦窗口需要检查的时间；当前没有候选时返回 null。 */
    fun nextIdleCheckDelayMs(): Long? = synchronized(lock) {
        val now = clock()
        entries.asSequence()
            .filter { (id, entry) -> entry.visible && id != focusedId && entry.state == State.Idle }
            .map { (id, entry) ->
                val idleRemaining = (delayFor(id, entry) - (now - entry.lastFocusAt)).coerceAtLeast(0L)
                when {
                    idleRemaining > 0L -> idleRemaining
                    capturing.isNotEmpty() -> CAPTURE_RETRY_DELAY_MS
                    else -> captureRetryDelay(entry, now)
                }
            }
            .minOrNull()
    }

    // A new frame replaces the generic retry. A resize also wakes parked
    // outputs, invalidating the long delay selected for an idle surface.
    fun onSurfaceReady(id: Int, resized: Boolean = false): Boolean = synchronized(lock) {
        val entry = entries[id] ?: return@synchronized false
        if (!entry.awaitingFrame && !(resized && entry.checkAfterMs < idleTimeoutMs)) return@synchronized false
        entry.awaitingFrame = false
        if (!entry.visible || entry.state != State.Idle || id in capturing) return@synchronized false
        entry.lastCaptureAttemptAt = null
        true
    }

    private fun captureRetryDelay(entry: Entry, now: Long): Long =
        entry.lastCaptureAttemptAt?.let { (entry.retryDelayMs - (now - it)).coerceAtLeast(0L) } ?: 0L

    /** 每个宿主心跳（建议 15~30s）调用一次；失焦超时的窗口在这里转入 Frozen。 */
    fun onTick(onSettled: () -> Unit = {}) {
        synchronized(lock) {
            if (capturing.isNotEmpty()) return
            tickSeq++
            attemptedThisTick.clear()
        }
        processNextCandidate(onSettled)
    }

    /**
     * 需求 01：一次心跳内串行处理多个已超时窗口，而不是每个 tick 只冻结一个，
     * 避免多个后台窗口要排队等上数分钟。截帧仍是串行的（同一时刻只有一个窗口在 [capturing] 中），
     * 且每次 tick 最多处理 [MAX_FREEZE_PER_TICK] 个，避免瞬间多次 PixelCopy 造成卡顿。
     */
    private fun processNextCandidate(onSettled: () -> Unit) {
        val candidate = synchronized(lock) {
            if (capturing.isNotEmpty()) return
            if (budgetTick != tickSeq) {
                budgetTick = tickSeq
                remainingThisTick = MAX_FREEZE_PER_TICK
            }
            if (remainingThisTick <= 0) return@synchronized null
            val now = clock()
            val found = entries.entries.asSequence().filter { (entryId, candidateEntry) ->
                candidateEntry.visible && entryId != focusedId && candidateEntry.state == State.Idle &&
                    entryId !in capturing && entryId !in attemptedThisTick &&
                    now - candidateEntry.lastFocusAt >= delayFor(entryId, candidateEntry) &&
                    captureRetryDelay(candidateEntry, now) == 0L
            }.minByOrNull { it.value.lastCaptureAttemptAt ?: Long.MIN_VALUE } ?: return@synchronized null
            val id = found.key
            capturing.add(id)
            attemptedThisTick.add(id)
            remainingThisTick--
            found.value.lastCaptureAttemptAt = now
            found.value.retryDelayMs = CAPTURE_RETRY_DELAY_MS
            found.value.awaitingFrame = false
            Triple(id, found.value, found.value.lastFocusAt)
        } ?: return onSettled()
        val id = candidate.first
        val entry = candidate.second
        if (clock() - candidate.third < idleTimeoutMs && !target.canCheckEarly(id)) {
            synchronized(lock) {
                capturing.remove(id)
                entry.awaitingFrame = true
            }
            processNextCandidate(onSettled)
            return
        }
        target.captureFrozenFrame(id) { frame ->
            synchronized(lock) {
                capturing.remove(id)
                if (entries[id] !== entry) {
                    // 截帧期间窗口已被关闭并 forget：丢弃截图，不再回写状态。
                    frame?.recycle()
                } else if (frame == null) {
                    // CPU samples can mature together. Only the actual frame copies
                    // occupy this serial queue. A refocus cancels the old deadline.
                    if (entry.visible && entry.state == State.Idle && entry.lastFocusAt == candidate.third) {
                        entry.lastCaptureAttemptAt = clock()
                        entry.retryDelayMs = target.nextCaptureDelayMs(id)
                    }
                } else if (!entry.visible || id == focusedId || entry.state != State.Idle ||
                    entry.lastFocusAt != candidate.third || clock() - entry.lastFocusAt < minOf(idleTimeoutMs, entry.checkAfterMs)
                ) {
                    // 截帧期间可能已重新聚焦或最小化，此时直接丢弃并回收截图。
                    frame.recycle()
                } else {
                    entry.frame?.recycle()
                    entry.frame = frame
                    entry.state = State.Frozen
                    entry.frozenAt = clock()
                    target.applyFrozenFrame(id, frame)
                }
            }
            // 继续处理下一个待冻结窗口（串行，不叠并发截帧）。
            processNextCandidate(onSettled)
        }
    }

    /** Wake a second tile in a split gesture without changing the keyboard focus. */
    fun wakeForInput(windowId: Int) = synchronized(lock) {
        val entry = entries[windowId] ?: return@synchronized
        if (entry.state != State.Frozen) return@synchronized
        thaw(windowId, entry)
        if (focusedId != windowId) entry.state = State.Idle
        entry.lastFocusAt = clock()
        entry.lastCaptureAttemptAt = null
    }

    fun isFrozen(windowId: Int): Boolean = synchronized(lock) { entries[windowId]?.state == State.Frozen }

    fun frozenBitmap(windowId: Int): Bitmap? = synchronized(lock) { entries[windowId]?.frame }

    fun stateOf(windowId: Int): State = synchronized(lock) { entries[windowId]?.state ?: State.Active }

    /** 窗口关闭时清理状态，归还位图。 */
    fun forget(windowId: Int) = synchronized(lock) {
        capturing.remove(windowId)
        recent.remove(windowId)
        entries.remove(windowId)?.frame?.recycle()
        if (focusedId == windowId) focusedId = -1
    }

    /** 全部还原并释放（Activity onDestroy 调用）。 */
    fun release() = synchronized(lock) {
        capturing.clear()
        recent.clear()
        attemptedThisTick.clear()
        budgetTick = -1
        remainingThisTick = 0
        entries.forEach { (id, entry) ->
            val frame = entry.frame
            if (entry.state == State.Frozen && frame != null) {
                runCatching { target.clearFrozenFrame(id, frame) }.onFailure { frame.recycle() }
            } else {
                frame?.recycle()
            }
            entry.frame = null
        }
        entries.clear()
        focusedId = -1
    }

    private fun thaw(windowId: Int, entry: Entry) {
        entry.state = State.Active
        // 位图所有权交给宿主：内嵌 Surface 会在首帧确认后才撤掉覆盖层并回收。
        val frame = entry.frame
        entry.frame = null
        if (frame != null) {
            runCatching { target.clearFrozenFrame(windowId, frame) }.onFailure { frame.recycle() }
        }
    }

    companion object {
        private const val RECENT_WINDOWS = 4
        private const val DENSE_PARK_MS = 3_500L

        /** 5 分钟：需求原文「失去焦点且持续 5 分钟未重新聚焦」。 */
        const val DEFAULT_IDLE_TIMEOUT_MS = 5L * 60L * 1000L

        /** 单次心跳最多冻结的窗口数，防止一次 tick 内连续多次截帧造成卡顿。 */
        const val MAX_FREEZE_PER_TICK = 3

        /** 截帧暂不可用或仍在途时，避免主线程无间隔轮询。 */
        const val CAPTURE_RETRY_DELAY_MS = 30_000L
    }
}
