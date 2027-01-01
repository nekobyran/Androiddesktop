package cn.paperfly.workbench;

/** Static manifest and package capability signals for window viewport adaptation. */
record AppCapabilitySignals(
        String packageName,
        String component,
        boolean fixedPortrait,
        boolean fixedLandscape,
        boolean resizeableActivity,
        boolean hasLargeScreenDeclaration,
        boolean isGame,
        int targetSdk,
        float maxAspectRatio) {

    static AppCapabilitySignals unknown(String packageName, String component) {
        return new AppCapabilitySignals(
                packageName == null ? "" : packageName,
                component == null ? "" : component,
                false,
                false,
                true,
                false,
                false,
                34,
                0f);
    }

    boolean hasRestrictiveAspectRatio() {
        return maxAspectRatio > 0f && maxAspectRatio < 1.8f;
    }
}
