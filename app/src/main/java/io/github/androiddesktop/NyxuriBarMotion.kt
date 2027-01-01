package io.github.androiddesktop

import android.view.animation.PathInterpolator

/** Nyxuri M3Motion / SpatialAnim, expressive scheme. Effects have a separate, monotone curve. */
internal object NyxuriBarMotion {
    const val FAST_MS = 350L
    const val NORMAL_MS = 500L
    val fast = PathInterpolator(0.42f, 1.67f, 0.21f, 0.90f)
    val normal = PathInterpolator(0.38f, 1.21f, 0.22f, 1f)
    val standardFast = PathInterpolator(0.27f, 1.06f, 0.18f, 1f)
}
