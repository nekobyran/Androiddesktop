package cn.paperfly.workbench.activation;

final class RootActivationPolicy {
    enum Result {
        RUNNING("正在使用 Root 激活… 如有授权提示，请在 Root 管理器中确认。"),
        SUCCESS("Root 激活成功，可以进入工作台。"),
        CANCELED("已取消 Root 激活。"),
        SU_UNAVAILABLE("无法启动 su。请在 Root 管理器中授权纸飞工作台2.0，或使用无线调试。"),
        AUTHORIZATION_FAILED("Root 未授权或启动失败。请检查 Root 管理器中纸飞工作台2.0的授权。"),
        NOT_ROOT("当前授权未提供 UID 0。请核对 Root 管理器中纸飞工作台2.0的授权配置。"),
        START_FAILED("无法启动 APK 内的工作台服务，可改用无线或 USB 激活。"),
        TIMED_OUT("Root 授权或启动超时，可在连接页重试。"),
        NO_SERVICE("Root 服务未连接或已退出，可在连接页重试或改用无线、USB 激活。"),
        ALREADY_CONNECTED("已有工作台服务连接，可以直接进入工作台。");

        final String message;
        Result(String message) { this.message = message; }
    }

    private boolean autoAttempted;

    static boolean supported(int sdk, boolean primaryUser) { return sdk >= 34 && primaryUser; }

    boolean canStartAutomatically(boolean enabled, boolean verifiedBefore, boolean connected) {
        return enabled && verifiedBefore && !connected && !autoAttempted;
    }

    void automaticStarted() { autoAttempted = true; }

    static Result launchFailure(int exitCode) {
        switch (exitCode) {
            case 0: return null;
            case 41: return Result.NOT_ROOT;
            case 42: return Result.START_FAILED;
            default: return Result.AUTHORIZATION_FAILED;
        }
    }
}
