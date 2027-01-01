package cn.paperfly.workbench;

enum BridgeSource {
    NONE, SHELL, ROOT;

    static BridgeSource standalone(int uid) {
        if (uid == 2000) return SHELL;
        if (uid == 0) return ROOT;
        return NONE;
    }

}
