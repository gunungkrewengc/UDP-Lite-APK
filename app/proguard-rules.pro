-keep class hev.sockstun.TProxyService { *; }
-keepclasseswithmembernames,includedescriptorclasses class hev.sockstun.TProxyService {
    native <methods>;
}
-keep class com.udplite.app.ShellUserService { *; }
-keep class com.udplite.app.IShellService { *; }
-keep class com.udplite.app.IShellService$** { *; }
-keep class com.udplite.app.PingAssistantService { *; }
-keep class com.udplite.app.PingAssistantSessionService { *; }
-keep class com.udplite.app.PingAssistantSession { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**
