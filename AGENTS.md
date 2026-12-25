# AGENTS.md

## graphify

This project has a knowledge graph at graphify-out/ with god nodes, community structure, and cross-file relationships.

When the user types `/graphify`, use the installed graphify skill or instructions before doing anything else.

Rules:
- For codebase questions, first run `graphify query "<question>"` when graphify-out/graph.json exists. Use `graphify path "<A>" "<B>"` for relationships and `graphify explain "<concept>"` for focused concepts. These return a scoped subgraph, usually much smaller than GRAPH_REPORT.md or raw grep output.
- Dirty graphify-out/ files are expected after hooks or incremental updates; dirty graph files are not a reason to skip graphify. Only skip graphify if the task is about stale or incorrect graph output, or the user explicitly says not to use it.
- If graphify-out/wiki/index.md exists, use it for broad navigation instead of raw source browsing.
- Read graphify-out/GRAPH_REPORT.md only for broad architecture review or when query/path/explain do not surface enough context.
- After modifying code, run `graphify update .` to keep the graph current (AST-only, no API cost).

## 项目概览

ReMeet — 完全离线的 Android 会议转写与翻译应用（Kotlin Multiplatform + Compose Multiplatform + MIUIX Glass UI）。

- `shared/` — KMP 共享模块：`commonMain`（domain / inference 抽象 / audio / model / session / ui）、`androidMain`（JNI 引擎、模型存储、音频采集、导入、回放、导出）、`commonTest`（主机单测）。
- `androidApp/` — Android 应用入口（包名 `cn.helilab.remeet`，仅 `arm64-v8a`，minSdk 28 / targetSdk 36 / compileSdk 37.2）；预编译 `.so` 在 `src/main/jniLibs/arm64-v8a/`。
- `native/` — JNI C++ 源码（`mt/llama_jni.cpp`、`asr/transcribe_jni.cpp`）。
- `scripts/` — `build_native.sh`（重建 `.so`）、`generate_android_icons.py`、`upload_release_secrets.sh`（上传 CI 签名 Secrets）。
- `third_party/` — 上游源码与预编译静态库（不入库，见 `third_party/README.md`）。
- `models/` — 本地调试模型缓存（gitignore）。
- `docs/` — 架构、契约、设计图、截图、隐私政策（`PRIVACY.md`）、发布指南（`RELEASE.md`）。
- `graphify-out/` — 知识图谱生成物，不要手改。

## 常用命令

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home

./gradlew :androidApp:assembleDebug          # Debug APK
./gradlew :androidApp:assembleRelease        # Release APK（正式签名，见 docs/RELEASE.md）
./gradlew :shared:testAndroidHostTest        # 主机单测（JVM）

./scripts/build_native.sh [asr|mt]           # 重建原生库（NDK 27.1）
```

## 发布

- 签名：`keystore.properties` + `keystore/remeet-release.jks`（均已 gitignore，不入库）；CI 通过 GitHub Secrets 注入。
- 推送 `v*` tag 触发 `.github/workflows/release.yml`：单测 → 构建签名 APK → 校验签名 → 创建 GitHub Release。
- 完整流程、检查清单与酷安上架素材见 `docs/RELEASE.md`；隐私政策见 `docs/PRIVACY.md`。

## 约定

- 包名 `cn.helilab.remeet`；JNI 符号与 `NativeBindings.kt` 所在的 `cn.helilab.remeet.shared.inference` 包对应，改动需同步 `native/` 并重建 `.so`。
- 隐私承诺：无云端推理、无统计/广告 SDK，网络仅用于模型下载；任何网络行为变更需同步更新 `docs/PRIVACY.md` 与 README 隐私声明。
- 文档：项目总览 `README.md`、技术设计 `Development.md`、架构 `docs/ARCHITECTURE.md`、契约 `docs/CONTRACTS.md`。
