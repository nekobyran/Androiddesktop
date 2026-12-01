package io.github.androiddesktop

/** JNI result mapping only; grouping, targets and visibility are owned by Rust. */
internal data class DesktopDockModel(val pinnedTargets: List<Int>, val running: List<Int>, val previews: List<Int>) {
    companion object {
        fun decode(packed: IntArray): DesktopDockModel {
            val pinnedEnd = 3 + packed[0]
            val runningEnd = pinnedEnd + packed[1]
            return DesktopDockModel(packed.slice(3 until pinnedEnd), packed.slice(pinnedEnd until runningEnd),
                packed.slice(runningEnd until runningEnd + packed[2]))
        }
    }
}
