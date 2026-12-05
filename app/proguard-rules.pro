# Keep Shizuku AIDL and UserService entry point
-keep class com.voltstage.game.system.PrivilegedBridgeService { *; }
-keep class com.voltstage.game.IPrivilegedBridge { *; }
-keep class com.voltstage.game.IPrivilegedBridge$Stub { *; }
-keep class rikka.shizuku.** { *; }
