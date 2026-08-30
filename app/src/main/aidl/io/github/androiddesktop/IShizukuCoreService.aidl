package io.github.androiddesktop;

interface IShizukuCoreService {
    String startCore(String token) = 1;
    int getUid() = 2;
    void destroy() = 16777114;
}
