package cn.paperfly.workbench;

enum BridgeSource {
    NONE, SHELL, ROOT, SHIZUKU;

    static BridgeSource standalone(int uid) {
        if (uid == 2000) return SHELL;
        if (uid == 0) return ROOT;
        return NONE;
    }

    boolean allowsStandaloneAttach(BridgeSource incoming, boolean shizukuPending) {
        return this == NONE && !shizukuPending && (incoming == SHELL || incoming == ROOT);
    }

    boolean allowsShizukuAttach(boolean requestMatches) {
        return this == NONE && requestMatches;
    }
}
