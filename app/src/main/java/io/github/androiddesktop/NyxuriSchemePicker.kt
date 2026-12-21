package io.github.androiddesktop

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

internal fun DesktopSettingsPanel.schemePicker(current: DesktopColorScheme): View {
    val group = SettingsSegmentGroup(
        context, ui("配色方案"), current, DesktopColorScheme.entries, DesktopColorScheme::label, Gravity.START,
    ) { choice -> update { copy(colorScheme = choice) } }
    return preferenceRow().apply { addView(group, LinearLayout.LayoutParams(-1, -2)) }
}
