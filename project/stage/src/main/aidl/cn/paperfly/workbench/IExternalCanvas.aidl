package cn.paperfly.workbench;

// Optional USB/wireless helper. No command, arbitrary dimensions or physical mode setters.
interface IExternalCanvas {
    int[] inspect(int displayId, int modeId, IBinder session);
    boolean confirm(int displayId, int modeId, boolean reset, IBinder session);
}
