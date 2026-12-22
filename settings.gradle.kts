rootProject.name = "ReMeet"

pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

// ---------------------------------------------------------------------------
// ReMeet — 离线会议转写与翻译（Kotlin Multiplatform，Android 优先）
//
//   :shared    — KMP 共享模块：domain / inference / audio / model 抽象 + MIUIX UI
//   :androidApp — Android 应用入口：音频采集、模型存储、JNI 引擎实际实现
// ---------------------------------------------------------------------------
include(":shared")
include(":androidApp")
