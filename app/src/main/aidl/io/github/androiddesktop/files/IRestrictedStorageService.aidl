package io.github.androiddesktop.files;

import android.os.ParcelFileDescriptor;

interface IRestrictedStorageService {
    String listDirectory(String path) = 1;
    ParcelFileDescriptor openRead(String path) = 2;
    ParcelFileDescriptor openWrite(String path) = 3;
    String revision(String path) = 4;
    void createDirectory(String path) = 5;
    void move(String fromPath, String toPath) = 6;
    void delete(String path) = 7;
    boolean canAccess(String path) = 8;
    String searchDirectory(String path, String query, int maxResults) = 9;
    void destroy() = 16777114;
}
