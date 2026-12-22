# 保留 JNI 入口类与本地方法
-keep class com.remeet.shared.inference.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
