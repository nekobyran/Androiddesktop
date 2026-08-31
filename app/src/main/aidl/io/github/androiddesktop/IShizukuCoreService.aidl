package io.github.androiddesktop;

interface IShizukuCoreService {
    String startCore(String token) = 1;
    int getUid() = 2;
    String getCoreState() = 3;
    String execShell(String command, int timeoutMs) = 4;
    void destroy() = 16777114;
}
