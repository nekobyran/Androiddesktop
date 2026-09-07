package io.github.androiddesktop;

interface IShizukuCoreService {
    String startCore(String token) = 1;
    int getUid() = 2;
    String getCoreState() = 3;
    String launchFreeform(String packageName, int width, int height, boolean multiple) = 4;
    String resizeTask(int taskId, int left, int top, int right, int bottom) = 5;
    String focusTask(int taskId) = 6;
    String moveTaskToBack(int taskId) = 7;
    String removeTask(int taskId) = 8;
    String queryTask(int taskId) = 9;
    void destroy() = 16777114;
}
