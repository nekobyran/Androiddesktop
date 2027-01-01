package cn.paperfly.workbench;

import android.graphics.Canvas;
import android.graphics.Paint;

/**
 * Shared iPadOS / HyperOS-inspired pure bare three-dot renderer for top window handles across
 * Stage (horizontal rail), Parallel, Open Canvas, Hyper Ribbon, Spatial Canvas and PC modes.
 * Draws only three clean neutral-gray solid dots (no capsule box, no dark rings) with zero
 * per-frame allocations.
 */
final class WindowHandleRenderer {
    static final float DOT_RADIUS_FOCUSED_DP = 1.75f;
    static final float DOT_RADIUS_UNFOCUSED_DP = 1.60f;
    static final float DOT_RADIUS_PRESSED_DP = 1.95f;
    static final float DOT_SPACING_DP = 6.5f;
    static final float DOT_SPACING_PRESSED_DP = 6.9f;
    static final float PIN_HALF_SIZE_DP = 5.8f;
    static final float PRESSED_PIN_HALF_SIZE_DP = 6.4f;

    private static final int COLOR_FOCUSED = 0xdc959ba5;
    private static final int COLOR_UNFOCUSED = 0x75999fa9;
    private static final int COLOR_PRESSED = 0xf59ba1ac;
    private static final int COLOR_PIN = 0xff27b87a;

    private final Paint dotCore = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final WorkbenchIcon pinIcon = new WorkbenchIcon(WorkbenchIcon.Kind.PIN, COLOR_PIN);

    WindowHandleRenderer() {
        dotCore.setStyle(Paint.Style.FILL);
    }

    void draw(Canvas canvas, float cx, float cy, float density,
              boolean focused, boolean pressed, boolean pinned) {
        draw(canvas, cx, cy, density, focused, pressed, pinned, 0);
    }

    void draw(Canvas canvas, float cx, float cy, float density,
              boolean focused, boolean pressed, boolean pinned, int dotTint) {
        if (density <= 0f) return;
        if (pinned) {
            int half = Math.round((pressed ? PRESSED_PIN_HALF_SIZE_DP : PIN_HALF_SIZE_DP) * density);
            pinIcon.setBounds(Math.round(cx) - half, Math.round(cy) - half,
                    Math.round(cx) + half, Math.round(cy) + half);
            pinIcon.draw(canvas);
            return;
        }

        float dotR = (pressed ? DOT_RADIUS_PRESSED_DP
                : focused ? DOT_RADIUS_FOCUSED_DP : DOT_RADIUS_UNFOCUSED_DP) * density;
        float spacing = (pressed ? DOT_SPACING_PRESSED_DP : DOT_SPACING_DP) * density;
        dotCore.setColor(pressed ? COLOR_PRESSED : dotTint != 0 ? dotTint : focused ? COLOR_FOCUSED : COLOR_UNFOCUSED);
        for (int i = -1; i <= 1; i++) {
            canvas.drawCircle(cx + i * spacing, cy, dotR, dotCore);
        }
    }
}
