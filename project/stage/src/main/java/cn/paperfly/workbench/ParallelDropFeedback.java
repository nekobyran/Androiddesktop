package cn.paperfly.workbench;

/** Text and badge geometry for readable Dock drop feedback. */
final class ParallelDropFeedback {
    static final class Lines {
        final String title, detail;
        private Lines(String title, String detail) { this.title = title; this.detail = detail; }
    }

    private ParallelDropFeedback() {}

    static Lines lines(String action) {
        if (action == null) return new Lines("", "");
        if (action.startsWith("替换 ") || action.equals("交换位置")
                || action.equals("添加新格") || action.equals("边缘分屏")) return new Lines(action, "");
        return new Lines(action, "");
    }

    static StageLayout.Bounds badge(StageLayout.Bounds target, float density, boolean above) {
        float width = Math.min(200 * density, Math.max(0, target.width() - 32 * density));
        float height = 30 * density;
        float left = target.left + (target.width() - width) / 2;
        float top = above ? target.top - 8 * density - height : target.top + 12 * density;
        if (top < 0) top = target.top + 4 * density;
        if (!above && top + height > target.bottom) top = Math.max(0, target.bottom - height - 12 * density);
        return new StageLayout.Bounds(left, top, left + width, top + height);
    }
}
