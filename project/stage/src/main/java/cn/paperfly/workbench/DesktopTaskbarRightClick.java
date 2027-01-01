package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.List;

import cn.paperfly.workbench.model.WindowPreferences.TaskbarHeight;

/** Pure-Java right-click state tracking and menu action specs for the PC taskbar. */
final class DesktopTaskbarRightClick {
    private DesktopTaskbarRightClick() {}

    enum Outcome {
        PASS, CONSUME, TRIGGER
    }

    enum BarTarget {
        NONE, TASKBAR_MENU, TRAY_CUSTOMIZE
    }

    static BarTarget barRightClickTarget(boolean downOnExtendedTray, boolean upOnExtendedTray) {
        if (downOnExtendedTray) return upOnExtendedTray ? BarTarget.TRAY_CUSTOMIZE : BarTarget.NONE;
        return BarTarget.TASKBAR_MENU;
    }

    /**
     * Unifies hardware mouse right-clicks (ACTION_DOWN + ACTION_BUTTON_PRESS + ACTION_UP),
     * synthetic touchpad secondary clicks (ACTION_DOWN + ACTION_UP without ACTION_BUTTON_PRESS),
     * and direct context clicks (keyboard / accessibility / stylus) without duplicate firing
     * or accidental primary clicks.
     */
    static final class SecondaryClick {
        private boolean tracking;

        boolean isTracking() {
            return tracking;
        }

        Outcome onDown(boolean secondaryPressed, boolean primaryPressed) {
            if (isSecondaryDown(secondaryPressed, primaryPressed)) {
                tracking = true;
                return Outcome.CONSUME;
            }
            tracking = false;
            return Outcome.PASS;
        }

        Outcome onMove() {
            return tracking ? Outcome.CONSUME : Outcome.PASS;
        }

        Outcome onUp(float x, float y, int width, int height, boolean canceled) {
            if (!tracking) return Outcome.PASS;
            tracking = false;
            return !canceled && inside(x, y, width, height) ? Outcome.TRIGGER : Outcome.CONSUME;
        }

        Outcome onCancel() {
            if (!tracking) return Outcome.PASS;
            tracking = false;
            return Outcome.CONSUME;
        }

        Outcome onContextClick() {
            return tracking ? Outcome.CONSUME : Outcome.TRIGGER;
        }

        void reset() {
            tracking = false;
        }
    }

    /**
     * Tracks keyboard context-menu keys (MENU / Shift+F10) so repeats, early Shift release,
     * and mid-press focus loss never leak to the focused app and valid releases trigger once.
     */
    static final class MenuKey {
        private int activeKeyCode;
        private boolean canceledByFocusLoss;

        boolean isActive() {
            return activeKeyCode != 0;
        }

        void onFocusLost() {
            if (activeKeyCode != 0) canceledByFocusLoss = true;
        }

        Outcome onKeyDown(int keyCode, boolean menuShortcut, int repeatCount, boolean focused) {
            if (activeKeyCode != 0 && activeKeyCode == keyCode) {
                if (!focused) canceledByFocusLoss = true;
                return Outcome.CONSUME;
            }
            if (!focused || !menuShortcut) return Outcome.PASS;
            if (repeatCount == 0) {
                activeKeyCode = keyCode;
                canceledByFocusLoss = false;
            }
            return Outcome.CONSUME;
        }

        Outcome onKeyUp(int keyCode, boolean canceled, boolean focused) {
            if (activeKeyCode == 0 || activeKeyCode != keyCode) return Outcome.PASS;
            boolean valid = !canceled && focused && !canceledByFocusLoss;
            activeKeyCode = 0;
            canceledByFocusLoss = false;
            return valid ? Outcome.TRIGGER : Outcome.CONSUME;
        }

        void reset() {
            activeKeyCode = 0;
            canceledByFocusLoss = false;
        }
    }

    static boolean isSecondaryDown(boolean secondaryPressed, boolean primaryPressed) {
        return secondaryPressed && !primaryPressed;
    }

    static boolean inside(float x, float y, int width, int height) {
        return width > 0 && height > 0 && x >= 0f && x < width && y >= 0f && y < height;
    }

    static boolean hitsChildInViewport(float localX, float localY, int viewportWidth, int viewportHeight,
                                       int scrollX, int scrollY,
                                       int childLeft, int childTop, int childRight, int childBottom) {
        if (!inside(localX, localY, viewportWidth, viewportHeight)) return false;
        float contentX = localX + scrollX;
        float contentY = localY + scrollY;
        return contentX >= childLeft && contentX < childRight
                && contentY >= childTop && contentY < childBottom;
    }

    static int anchorLeft(float clickX, int barWidth, int anchorWidth) {
        int clampedAnchor = Math.max(0, anchorWidth);
        int max = Math.max(0, barWidth - clampedAnchor);
        if (!Float.isFinite(clickX)) return max / 2;
        int left = Math.round(clickX) - clampedAnchor / 2;
        return Math.max(0, Math.min(left, max));
    }

    enum BarAction {
        TILE("平铺窗口"),
        CASCADE("层叠窗口"),
        RELOAD("重载画面"),
        SHOW_DESKTOP("显示桌面"),
        RESTORE_WINDOWS("还原窗口"),
        TASKBAR_HEIGHT("任务栏高度"),
        PIN_APPS("固定到任务栏"),
        DESKTOP_SETTINGS("桌面设置"),
        WORKSPACE_MENU("工作台菜单");

        final String label;

        BarAction(String label) {
            this.label = label;
        }
    }

    static List<BarAction> barActions(boolean hasWindows, boolean hasVisibleWindows) {
        List<BarAction> actions = new ArrayList<>(8);
        if (hasVisibleWindows) {
            actions.add(BarAction.TILE);
            actions.add(BarAction.CASCADE);
            actions.add(BarAction.RELOAD);
            actions.add(BarAction.SHOW_DESKTOP);
        } else if (hasWindows) {
            actions.add(BarAction.RESTORE_WINDOWS);
        }
        actions.add(BarAction.TASKBAR_HEIGHT);
        actions.add(BarAction.PIN_APPS);
        actions.add(BarAction.DESKTOP_SETTINGS);
        actions.add(BarAction.WORKSPACE_MENU);
        return actions;
    }

    static String heightLabel(TaskbarHeight height) {
        return switch (height) {
            case COMPACT -> "紧凑";
            case STANDARD -> "标准";
            case TALL -> "加高";
        };
    }

    static String heightEntryLabel(TaskbarHeight height) {
        return "任务栏高度 · " + heightLabel(height);
    }

    enum TaskAction {
        OPEN_APP("打开应用", false),
        RESTORE_WINDOW("还原窗口", false),
        BRING_TO_FRONT("切到前台", false),
        MINIMIZE("最小化", false),
        MAXIMIZE("最大化", false),
        RESTORE_SIZE("还原大小", false),
        PIN_TOP("始终置顶", false),
        UNPIN_TOP("取消置顶", false),
        NEW_WINDOW("新建此应用窗口", false),
        OPEN_ON_PHYSICAL("切回原屏", false),
        TOGGLE_TASKBAR_PIN("固定到任务栏", false),
        CLOSE("关闭此窗口", true);

        final String label;
        final boolean danger;

        TaskAction(String label, boolean danger) {
            this.label = label;
            this.danger = danger;
        }
    }

    static List<TaskAction> taskActions(boolean running, boolean shortcutAvailable, boolean minimized,
                                        boolean focused, boolean maximized, boolean pinnedOnTop,
                                        boolean canOpenOnPhysical, boolean canPinToTaskbar) {
        List<TaskAction> actions = new ArrayList<>(8);
        if (!running) {
            if (shortcutAvailable) actions.add(TaskAction.OPEN_APP);
            if (canPinToTaskbar) actions.add(TaskAction.TOGGLE_TASKBAR_PIN);
            return actions;
        }
        if (minimized) {
            actions.add(TaskAction.RESTORE_WINDOW);
        } else {
            if (!focused) actions.add(TaskAction.BRING_TO_FRONT);
            actions.add(TaskAction.MINIMIZE);
            actions.add(maximized ? TaskAction.RESTORE_SIZE : TaskAction.MAXIMIZE);
            actions.add(pinnedOnTop ? TaskAction.UNPIN_TOP : TaskAction.PIN_TOP);
        }
        actions.add(TaskAction.NEW_WINDOW);
        if (canOpenOnPhysical) actions.add(TaskAction.OPEN_ON_PHYSICAL);
        if (canPinToTaskbar) actions.add(TaskAction.TOGGLE_TASKBAR_PIN);
        actions.add(TaskAction.CLOSE);
        return actions;
    }
}
