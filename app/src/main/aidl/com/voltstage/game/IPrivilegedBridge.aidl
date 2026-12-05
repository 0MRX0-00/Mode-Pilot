package com.voltstage.game;

import android.os.Bundle;

interface IPrivilegedBridge {
    int getCurrentUserId();
    Bundle suspendPackage(int userId, String packageName);
    Bundle unsuspendPackage(int userId, String packageName);
    Bundle forceStopPackage(String packageName);
    Bundle putSetting(String namespace, String key, String value);
    Bundle deleteSetting(String namespace, String key);
    boolean isProcessRunning(String packageName);
    void destroy();
}
