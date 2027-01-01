package cn.paperfly.workbench;

import android.view.View;
import cn.paperfly.workbench.model.WorkspaceMode;

/** Shared lifecycle for mode-specific gestures and chrome. Stage owns window resources. */
interface StageModeController {
    WorkspaceMode mode();

    default void onEnter() {}

    default void onExit() {}

    void syncWindows();

    default void setChromeInteractive(boolean interactive) {}

    default View menuAnchor() { return null; }
}
