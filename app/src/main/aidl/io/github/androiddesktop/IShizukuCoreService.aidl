package io.github.androiddesktop;

interface IShizukuCoreService {
    String startCore(String token) = 1;
    int getUid() = 2;
    String getCoreState() = 3;
    String execShell(String command, int timeoutMs) = 4;
    String controlFreeformTask(String packageName, int left, int top, int right, int bottom) = 5;
    void destroy() = 16777114;
}
