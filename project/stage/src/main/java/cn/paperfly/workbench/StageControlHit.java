package cn.paperfly.workbench;

import android.view.View;

/** All controls use the host's hit test, including the external stage's viewport correction. */
@FunctionalInterface
interface StageControlHit {
    boolean contains(View control, float x, float y);

    default boolean any(View[] controls, float x, float y) {
        for (View control : controls) {
            if (contains(control, x, y)) return true;
        }
        return false;
    }
}
