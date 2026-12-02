-keep class com.hiresmic.xposed.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
-dontwarn de.robv.android.xposed.**
