// SPDX-License-Identifier: Apache-2.0
package io.github.androiddesktop

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** State transition of an underdamped spring in coordinates (offset, speed / frequency). */
internal class SpringState(var position: Float) {
    var velocity = 0f

    fun advance(goal: Float, seconds: Float, omega: Float, damping: Float, tolerance: Float): Boolean {
        val time = seconds.toDouble() * omega
        val rate = sqrt(1.0 - damping.toDouble() * damping)
        val envelope = exp(-time * damping)
        val diagonal = envelope * cos(rate * time)
        val coupling = envelope * sin(rate * time) / rate
        val x = (position - goal).toDouble()
        val v = velocity.toDouble() / omega
        position = (goal + (diagonal + damping * coupling) * x + coupling * v).toFloat()
        velocity = (((diagonal - damping * coupling) * v - coupling * x) * omega).toFloat()
        val settled = abs(position - goal) <= tolerance && abs(velocity) <= omega * tolerance
        if (settled) {
            position = goal
            velocity = 0f
        }
        return !settled
    }
}
