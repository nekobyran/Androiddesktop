package cn.paperfly.workbench;

/** Pure decision and copy policy for adding the Quick Settings tile across Android API levels. */
final class QuickSettingsTilePolicy {
    static final int MIN_DIRECT_REQUEST_API = 33;
    static final int RESULT_TILE_NOT_ADDED = 0;
    static final int RESULT_TILE_ALREADY_ADDED = 1;
    static final int RESULT_TILE_ADDED = 2;

    enum Outcome { ADDED, ALREADY_ADDED, DENIED, FAILED }

    private QuickSettingsTilePolicy() {}

    static boolean supportsDirectRequest(int sdkInt) {
        return sdkInt >= MIN_DIRECT_REQUEST_API;
    }

    static Outcome classifyResult(int resultCode) {
        if (resultCode == RESULT_TILE_ADDED) return Outcome.ADDED;
        if (resultCode == RESULT_TILE_ALREADY_ADDED) return Outcome.ALREADY_ADDED;
        if (resultCode == RESULT_TILE_NOT_ADDED) return Outcome.DENIED;
        return Outcome.FAILED;
    }

    static String messageFor(Outcome outcome) {
        if (outcome == null) return "添加失败，请下拉控制中心 → 编辑 → 拖出「纸飞工作台2.0」磁贴";
        switch (outcome) {
            case ADDED:
                return "已添加到控制中心，下拉即可一键进入纸飞工作台2.0";
            case ALREADY_ADDED:
                return "控制中心中已有「纸飞工作台2.0」磁贴";
            case DENIED:
                return "已取消添加到控制中心";
            case FAILED:
            default:
                return "添加失败，请下拉控制中心 → 编辑 → 拖出「纸飞工作台2.0」磁贴";
        }
    }

    static String messageForResult(int resultCode) {
        return messageFor(classifyResult(resultCode));
    }

    static String subtitle(int sdkInt) {
        return supportsDirectRequest(sdkInt)
                ? "一键添加到下拉控制中心，随时唤起工作台"
                : "下拉控制中心 → 编辑 → 拖出纸飞工作台2.0磁贴";
    }

    static String manualGuide() {
        return "当前系统版本不支持应用内一键添加。\n\n请下拉控制中心 → 点击编辑 → 找到并拖出「纸飞工作台2.0」磁贴，即可在任意界面一键启动工作台。";
    }
}
