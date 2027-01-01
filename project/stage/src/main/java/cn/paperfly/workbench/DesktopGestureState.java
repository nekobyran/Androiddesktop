package cn.paperfly.workbench;

import cn.paperfly.workbench.model.DesktopGestures;

/** Ordered activation state for shell-backed desktop and global gesture recovery. */
final class DesktopGestureState {
    private int generation;
    private boolean applying;
    private DesktopGestures active = DesktopGestures.OFF;

    synchronized int beginAttach() {
        generation++;
        applying = true;
        active = DesktopGestures.OFF;
        return generation;
    }

    synchronized int beginApply() {
        generation++;
        applying = true;
        return generation;
    }

    synchronized void disconnected() {
        generation++;
        applying = false;
        active = DesktopGestures.OFF;
    }

    synchronized boolean isCurrent(int expectedGeneration) {
        return generation == expectedGeneration;
    }

    synchronized void finishNoop(int expectedGeneration) {
        if (generation != expectedGeneration) return;
        applying = false;
        active = DesktopGestures.OFF;
    }

    synchronized boolean finishApply(int expectedGeneration, boolean sameHelper, boolean ok, DesktopGestures applied) {
        if (generation != expectedGeneration) return false;
        applying = false;
        active = sameHelper && ok && applied != null ? applied : DesktopGestures.OFF;
        return true;
    }

    synchronized String summary(DesktopGestures mode, boolean shellConnected) {
        if (mode == DesktopGestures.OFF) return "已关闭 · 可选三种手势";
        if (!shellConnected) return "偏好已保存 · 当前未启用";
        if (active == DesktopGestures.OFF) {
            return applying ? "偏好已保存 · 等待生效" : "偏好已保存 · 当前未启用";
        }
        if (active != mode) {
            if (mode.hasGlobal() && (active == mode.narrowerScope()
                    || active == DesktopGestures.of(mode.three, mode.corner, mode.pinch))) {
                return fallbackMessage(active);
            }
            return "偏好已保存 · 等待生效";
        }
        java.util.StringJoiner names = new java.util.StringJoiner("、");
        if (mode.pinch) names.add(mode.pinchScope == DesktopGestures.Scope.GLOBAL ? "全局四指捏合" : "四指捏合");
        if (mode.corner) names.add(mode.cornerScope == DesktopGestures.Scope.GLOBAL ? "全局内滑" : "右下角内滑");
        if (mode.three) names.add("三指上滑");
        return names.toString();
    }

    static String fallbackMessage(DesktopGestures applied) {
        return applied.hasGlobal() ? "捏合仅桌面生效 · 内滑全局生效" : "全局手势不可用 · 仅桌面生效";
    }
}
