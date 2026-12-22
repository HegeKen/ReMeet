# 保留 JNI 入口类与本地方法
-keep class cn.helilab.remeet.shared.inference.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
