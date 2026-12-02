# Xposed module entry, status, hooks & JNI callbacks
-keep class com.hiresmic.xposed.** { *; }
-dontwarn de.robv.android.xposed.**

# Native JNI bridges & protocol classes
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.hiresmic.core.dsp.NativeAudioDsp { *; }
-keep class com.hiresmic.core.ipc.VirtualMicProtocol { *; }
-keep class com.hiresmic.core.ipc.VirtualMicPacketHeader { *; }

# Keep Kyant0 AGSL Backdrop & MIUIX runtime helpers safe under R8
-dontwarn com.kyant.backdrop.**
-dontwarn top.yukonga.miuix.**
-dontwarn com.bytedance.shadowhook.**
