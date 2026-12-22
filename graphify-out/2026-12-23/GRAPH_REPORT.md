# Graph Report - ReMeet  (2026-12-23)

## Corpus Check
- 72 files · ~259,768 words
- Verdict: corpus is large enough that graph structure adds value.

## Summary
- 1100 nodes · 2426 edges · 79 communities (70 shown, 9 thin omitted)
- Extraction: 97% EXTRACTED · 3% INFERRED · 0% AMBIGUOUS · INFERRED: 80 edges (avg confidence: 0.85)
- Token cost: 0 input · 0 output

## Graph Freshness
- Built from commit: `339d14d2`
- Run `git rev-parse HEAD` and compare to check if the graph is stale.
- Run `graphify update .` after code changes (no API cost).

## Community Hubs (Navigation)
- AppController
- AndroidModelStore
- SpeechChunker
- SessionPhase
- Mutex
- ModelsScreen.kt
- llama_jni.cpp
- AppActions
- DeviceProfile
- AndroidAudioImportService
- LlamaNative
- transcribe_jni.cpp
- ModelSpec
- ReMeet
- MeetingScreen.kt
- TranscriptExport
- ReMeetApp.kt
- AsrEngine
- AppSettings
- AppGraph.kt
- ModelDescriptor
- MeetingSession
- MeetingOrchestrator
- AndroidAudioPlaybackService
- AndroidDocumentExportService
- ReMeetTheme.kt
- MeetingOrchestratorApi
- SettingsScreen.kt
- MainActivity
- AndroidAudioCapture
- Event
- TranslationTriggerPolicyTest
- .init
- glassSurface
- SettingsStore
- ActionButton
- ReMeet 技术架构文档
- 3. 关键契约与接口
- 关键契约
- generate_android_icons.py
- AndroidDeviceProfileProvider
- AudioInputPreference
- MeetingOrchestrator.kt
- AudioRecordingStore
- 完成内容
- 2026-12-23 ReMeet 功能扩展日志
- ReMeet :会议自动化转写与翻译 Android 应用开发文档
- AudioPlaybackService
- CorrectionAlignTest
- 补充：UI 框架选型 —— MIUIX（Compose Multiplatform）
- 说话人区分（Speaker Diarization）可行性探讨
- AppScreen
- MeetingNaming
- Formatters.kt
- 9. 模型管理与校验
- ThreadMode
- MeetingNamingTest
- 4. 推理引擎集成方案
- 7. UI 布局（Compose Multiplatform，手机 / 平板自适应）
- 10. 自适应 UI 与 MIUIX 约束
- 12. 构建与原生集成
- 1. 设计目标与约束
- 4. 会话编排状态机
- 1. 项目概述
- 3. 整体架构
- 5. 音频采集与转写管线
- 6. 翻译管线
- 2. 分层架构
- 5. 手机端模型切换协议
- 6. 平板双模型常驻判定
- gradlew
- build_native.sh
- CorrectionAlign
- ModelFamily

## God Nodes (most connected - your core abstractions)
1. `AppController` - 68 edges
2. `AppActions` - 58 edges
3. `MeetingSession` - 41 edges
4. `ModelDescriptor` - 38 edges
5. `Text` - 35 edges
6. `MeetingOrchestrator` - 34 edges
7. `ModelSpec` - 33 edges
8. `AndroidModelStore` - 32 edges
9. `SpeechChunker` - 24 edges
10. `AppSettings` - 24 edges

## Surprising Connections (you probably didn't know these)
- `AppGraph` --references--> `AndroidAudioCapture`  [EXTRACTED]
  androidApp/src/main/kotlin/cn/helilab/remeet/app/AppGraph.kt → shared/src/androidMain/kotlin/cn/helilab/remeet/shared/audio/AndroidAudioCapture.kt
- `AppGraph` --references--> `AndroidAudioImportService`  [EXTRACTED]
  androidApp/src/main/kotlin/cn/helilab/remeet/app/AppGraph.kt → shared/src/androidMain/kotlin/cn/helilab/remeet/shared/audio/AndroidAudioImportService.kt
- `AppGraph` --references--> `AndroidAudioPlaybackService`  [EXTRACTED]
  androidApp/src/main/kotlin/cn/helilab/remeet/app/AppGraph.kt → shared/src/androidMain/kotlin/cn/helilab/remeet/shared/audio/AndroidAudioPlaybackService.kt
- `AppGraph` --references--> `AndroidModelStore`  [EXTRACTED]
  androidApp/src/main/kotlin/cn/helilab/remeet/app/AppGraph.kt → shared/src/androidMain/kotlin/cn/helilab/remeet/shared/model/AndroidModelStore.kt
- `AppGraph` --references--> `AndroidDocumentExportService`  [EXTRACTED]
  androidApp/src/main/kotlin/cn/helilab/remeet/app/AppGraph.kt → shared/src/androidMain/kotlin/cn/helilab/remeet/shared/storage/AndroidDocumentExportService.kt

## Import Cycles
- None detected.

## Communities (79 total, 9 thin omitted)

### Community 0 - "AppController"
Cohesion: 0.07
Nodes (9): AppController, ShortArray, StateFlow, SessionLaunch, ModelReadiness, TranslationModelPreference, AUTO, MT_1_8B (+1 more)

### Community 1 - "AndroidModelStore"
Cohesion: 0.09
Nodes (11): ByteArray, FileOutputStream, HttpURLConnection, AndroidWavRecordingStore, ShortArray, AndroidModelStore, Context, Job (+3 more)

### Community 2 - "SpeechChunker"
Cohesion: 0.12
Nodes (13): AudioChunk, ChunkReason, MANUAL, MAX_LENGTH, SESSION_END, SILENCE, VadConfig, AudioMath (+5 more)

### Community 3 - "SessionPhase"
Cohesion: 0.06
Nodes (27): CorrectionState, DONE, FAILED, NONE, RUNNING, LanguageOption, SessionPhase, ERROR (+19 more)

### Community 4 - "Mutex"
Cohesion: 0.10
Nodes (9): Exception, Mutex, AndroidAsrEngine, ShortArray, AndroidCorrectionEngine, AndroidTranslationEngine, AndroidSessionStore, Context (+1 more)

### Community 5 - "ModelsScreen.kt"
Cohesion: 0.15
Nodes (33): GlassShape, Text, Downloading, Failed, Installed, ModelInstallState, NotInstalled, Verifying (+25 more)

### Community 6 - "llama_jni.cpp"
Cohesion: 0.15
Nodes (31): llama_context, llama_model, llama_vocab, clear_error(), jboolean, jint, jlong, JNIEnv (+23 more)

### Community 8 - "DeviceProfile"
Cohesion: 0.10
Nodes (8): DeviceProfile, MemoryPolicy, EngineMode, ASR_ONLY, CO_RESIDENT, SWITCHING, UNKNOWN, MemoryPolicyTest

### Community 9 - "AndroidAudioImportService"
Cohesion: 0.15
Nodes (12): ShortArray, ReMeetApplication, Application, ByteBuffer, CoroutineScope, AndroidAudioImportService, Context, Intent (+4 more)

### Community 10 - "LlamaNative"
Cohesion: 0.11
Nodes (3): ShortArray, LlamaNative, TranscribeNative

### Community 11 - "transcribe_jni.cpp"
Cohesion: 0.19
Nodes (23): jshortArray, AsrHandle, session, jboolean, jint, jlong, JNIEnv, JNIEXPORT (+15 more)

### Community 12 - "ModelSpec"
Cohesion: 0.16
Nodes (6): ModelSpec, ModelLifecycleManager, FakeAsr, FakeMt, ModelLifecycleManagerTest, T

### Community 13 - "ReMeet"
Cohesion: 0.09
Nodes (23): 1. 开始会议, 2. 导入会议录音（语音转文字生成会议记录）, 3. 翻译何时触发, 4. 翻译窗口（手机端 · 切换模式）, 5. 双栏阅读（平板 / 宽屏）, 6. 历史、模型管理与设置, 7. 会议记录订正与导出, ReMeet (+15 more)

### Community 14 - "MeetingScreen.kt"
Cohesion: 0.17
Nodes (21): AppUiState, MeetingUiState, languageDisplayName(), ControlBar(), ImportingIndicator(), isSessionActive(), PaddingValues, LanguageBar() (+13 more)

### Community 15 - "TranscriptExport"
Cohesion: 0.20
Nodes (10): TranscriptSegment, Format, SRT, TXT, VTT, Options, TextSource, CORRECTED (+2 more)

### Community 16 - "ReMeetApp.kt"
Cohesion: 0.15
Nodes (20): GlassNavigationItem, Dp, PaddingValues, LayoutMode, COMPACT, EXPANDED, MEDIUM, pageContentPadding() (+12 more)

### Community 17 - "AsrEngine"
Cohesion: 0.12
Nodes (7): AsrEngine, AsrResult, CorrectionEngine, ShortArray, TranslationEngine, ShortArray, TestScope

### Community 18 - "AppSettings"
Cohesion: 0.26
Nodes (5): AppSettings, FakeAsr, FakeMt, ShortArray, MeetingOrchestratorTest

### Community 19 - "AppGraph.kt"
Cohesion: 0.15
Nodes (5): AudioImportService, DocumentExportService, FileExportService, PlatformServices, SessionStore

### Community 20 - "ModelDescriptor"
Cohesion: 0.19
Nodes (5): Result, StateFlow, ModelCatalog, ModelDescriptor, ModelStore

### Community 21 - "MeetingSession"
Cohesion: 0.27
Nodes (17): MeetingSession, ConfirmDialog(), formatDuration(), relativeOffsetMs(), correctionLabel(), ExportChoiceDialog(), ExportFormatButton(), ExportRequest (+9 more)

### Community 23 - "AndroidAudioPlaybackService"
Cohesion: 0.28
Nodes (6): MediaPlayer, MutableStateFlow, AndroidAudioPlaybackService, Job, StateFlow, AudioPlaybackState

### Community 24 - "AndroidDocumentExportService"
Cohesion: 0.25
Nodes (6): AndroidDocumentExportService, File, Intent, Uri, Payload, PendingRequest

### Community 25 - "ReMeetTheme.kt"
Cohesion: 0.20
Nodes (11): ColorSchemeMode, ThemeMode, DARK, LIGHT, SYSTEM, Color, neutralPillColor(), ReMeetColors (+3 more)

### Community 26 - "MeetingOrchestratorApi"
Cohesion: 0.15
Nodes (3): ShortArray, StateFlow, MeetingOrchestratorApi

### Community 27 - "SettingsScreen.kt"
Cohesion: 0.30
Nodes (12): SegmentedChoice(), formatMbAsGb(), InfoRow(), Color, Modifier, PaddingValues, SectionCard(), SectionHeader() (+4 more)

### Community 28 - "MainActivity"
Cohesion: 0.23
Nodes (5): MainActivity, Bundle, ComponentActivity, AppViewModel, ViewModel

### Community 29 - "AndroidAudioCapture"
Cohesion: 0.35
Nodes (3): AudioRecord, MediaProjection, AndroidAudioCapture

### Community 30 - "Event"
Cohesion: 0.18
Nodes (9): CompletableDeferred, Event, Frame, ShortArray, Pause, Resume, Stop, Sync (+1 more)

### Community 32 - ".init"
Cohesion: 0.25
Nodes (5): AppGraph, PlatformServices, Context, PlatformServices, NativeLibraryInfo

### Community 33 - "glassSurface"
Cohesion: 0.31
Nodes (9): GlassMaterial, GlassShadow, EmptyStateCard(), Modifier, VariableSymbol, GlassPageBackground(), glassSurface(), Modifier (+1 more)

### Community 34 - "SettingsStore"
Cohesion: 0.24
Nodes (5): Json, AndroidSettingsStore, Context, ReMeetStorageJson, SettingsStore

### Community 35 - "ActionButton"
Cohesion: 0.27
Nodes (10): ActionButton(), ActionButtonTone, Danger, Neutral, Primary, contentColor(), Color, Dp (+2 more)

### Community 36 - "ReMeet 技术架构文档"
Cohesion: 0.20
Nodes (10): 11.1 主机单元测试（`./gradlew :shared:testAndroidHostTest`）, 11.2 真机 / 手工验证清单（对应 `Development.md §10`）, 11. 测试策略, 13. 与 Development.md 的映射表, 7.1 分块（`SpeechChunker` + `VadConfig`）, 7.2 翻译触发（`TranslationTriggerPolicy`）, 7. VAD 分块与翻译触发策略, 8. 内存预算 (+2 more)

### Community 37 - "3. 关键契约与接口"
Cohesion: 0.20
Nodes (10): 3.1 推理引擎（`inference/Engines.kt`）, 3.2 音频采集与 VAD（`audio/AudioContracts.kt`、`audio/SpeechChunker.kt`）, 3.3 模型存储（`model/ModelStoreContract.kt`）, 3.4 会话编排（`session/MeetingOrchestratorApi.kt`）, 3.5 平台服务（`platform/PlatformServices.kt`）, 3.6 UI 状态与动作（`domain/AppContract.kt`）, 3.7 就绪判定（`AppController.recomputeReadiness`）, 3. 关键契约与接口 (+2 more)

### Community 38 - "关键契约"
Cohesion: 0.20
Nodes (9): 1. 引擎（`inference/Engines.kt`）, 2. Native 绑定（native 代理实现 `shared/src/androidMain/.../inference/NativeBindings.kt`）, 3. 领域逻辑（domain 代理实现）, 4. 平台服务（android 代理实现 `PlatformServices` 及各接口）, 5. UI（ui 代理实现）, ReMeet 实现契约（多智能体并行开发用）, 关键契约, 文件所有权（避免并行写冲突） (+1 more)

### Community 39 - "generate_android_icons.py"
Cohesion: 0.33
Nodes (9): background_at(), design(), fit_background(), main(), make_foreground_alpha(), Soft alpha matte of the white artwork against the fitted gradient. The red…, Polynomial basis for fitting the smooth blue background gradient., Fit a low-order polynomial to the blue pixels of the template. White artwork… (+1 more)

### Community 40 - "AndroidDeviceProfileProvider"
Cohesion: 0.33
Nodes (4): AndroidDeviceProfileProvider, Context, MemorySnapshot, DeviceProfileProvider

### Community 41 - "AudioInputPreference"
Cohesion: 0.22
Nodes (5): AudioCapture, AudioInputPreference, MIC, SYSTEM_PLAYBACK, VOICE_RECOGNITION

### Community 42 - "MeetingOrchestrator.kt"
Cohesion: 0.20
Nodes (7): MemoryPressureLevel, BACKGROUND, CRITICAL, MODERATE, NONE, Job, StateFlow

### Community 44 - "完成内容"
Cohesion: 0.22
Nodes (8): 2026-12-22 ReMeet 开发日志, UI（MIUIX 0.9.4）, 关键命令, 原生库关键 bug 修复（重要）, 完成内容, 测试, 真机验证（小米 25091RP04C / Android 17 / arm64-v8a）, 诊断入口

### Community 45 - "2026-12-23 ReMeet 功能扩展日志"
Cohesion: 0.22
Nodes (8): 2026-12-23 ReMeet 功能扩展日志, Glass UI / 包名 / 导入 / 回放 / SAF 导出（本轮）, 关键经验, 录音与导出, 新功能实现, 测试与真机验证, 订正模型（Qwen3.8-4B-Distill）, 需求

### Community 46 - "ReMeet :会议自动化转写与翻译 Android 应用开发文档"
Cohesion: 0.25
Nodes (8): 10. 测试与验证要点, 11. 分阶段实施建议, 2.1 ASR：Qwen3-ASR-1.7B GGUF, 2.2 MT：Hy-MT3-7B GGUF, 2. 模型选型与量化策略, 8. 模型分发与管理, 9. 性能与内存预算（手机端，以 6 GB RAM 设备为例）, ReMeet :会议自动化转写与翻译 Android 应用开发文档

### Community 49 - "补充：UI 框架选型 —— MIUIX（Compose Multiplatform）"
Cohesion: 0.29
Nodes (7): 7.10 对原实施阶段的影响, 7.5 MIUIX 选型依据与约束, 7.6 模块依赖配置, 7.7 自适应布局实现（基于 MIUIX 原生能力）, 7.8 组件映射与会议场景适配, 7.9 风险与备选方案, 补充：UI 框架选型 —— MIUIX（Compose Multiplatform）

### Community 50 - "说话人区分（Speaker Diarization）可行性探讨"
Cohesion: 0.29
Nodes (7): 1. 现状与边界, 2. 可选方案对比, 3. 在 ReMeet 里的改动点, 4. 预期效果与风险, 5. 建议的落地顺序, 推荐：A（本地声学 diarization）, 说话人区分（Speaker Diarization）可行性探讨

### Community 51 - "AppScreen"
Cohesion: 0.29
Nodes (5): AppScreen, HISTORY, MEETING, MODELS, SETTINGS

### Community 53 - "Formatters.kt"
Cohesion: 0.52
Nodes (5): civilFromDays(), floorDiv(), floorMod(), formatDateTime(), pad2()

### Community 54 - "9. 模型管理与校验"
Cohesion: 0.33
Nodes (6): 9.1 模型目录（`ModelCatalog`）, 9.2 状态机（`ModelInstallState`）, 9.3 下载：镜像优先 + Range 断点续传（`AndroidModelStore.downloadLocked`）, 9.4 侧载与导入, 9.5 并发与一致性, 9. 模型管理与校验

### Community 55 - "ThreadMode"
Cohesion: 0.33
Nodes (4): ThreadMode, BALANCED, PERFORMANCE, POWER_SAVER

### Community 57 - "4. 推理引擎集成方案"
Cohesion: 0.40
Nodes (5): 4.1 原生构建, 4.2 线程与 CPU 拓扑, 4.3 内存映射与上下文, 4.4 模型切换与生命周期（核心难点）, 4. 推理引擎集成方案

### Community 58 - "7. UI 布局（Compose Multiplatform，手机 / 平板自适应）"
Cohesion: 0.40
Nodes (5): 7.1 导航结构, 7.2 会议主界面, 7.3 组件级自适应, 7.4 关键 UX 状态, 7. UI 布局（Compose Multiplatform，手机 / 平板自适应）

### Community 59 - "10. 自适应 UI 与 MIUIX 约束"
Cohesion: 0.40
Nodes (5): 10.1 版本与隔离, 10.2 断点与导航, 10.3 双栏同步滚动, 10.4 UX 状态映射, 10. 自适应 UI 与 MIUIX 约束

### Community 60 - "12. 构建与原生集成"
Cohesion: 0.40
Nodes (5): 12.1 模块与工具链, 12.2 原生库与 JNI 边界, 12.3 推理参数落点, 12.4 常规 Gradle 构建, 12. 构建与原生集成

### Community 61 - "1. 设计目标与约束"
Cohesion: 0.40
Nodes (5): 1.1 目标, 1.2 关键质量属性, 1.3 硬约束, 1.4 非目标, 1. 设计目标与约束

### Community 62 - "4. 会话编排状态机"
Cohesion: 0.40
Nodes (5): 4.1 阶段定义（`SessionPhase`）, 4.2 状态图, 4.3 迁移规则, 4.4 内存压力与 `onTrimMemory`, 4. 会话编排状态机

### Community 64 - "1. 项目概述"
Cohesion: 0.50
Nodes (4): 1.1 目标, 1.2 非目标, 1.3 关键约束, 1. 项目概述

### Community 65 - "3. 整体架构"
Cohesion: 0.50
Nodes (4): 3.1 分层视图, 3.2 KMP 模块划分, 3.3 关键接口定义（commonMain）, 3. 整体架构

### Community 66 - "5. 音频采集与转写管线"
Cohesion: 0.50
Nodes (4): 5.1 采集, 5.2 VAD 与分块, 5.3 转写结果整合, 5. 音频采集与转写管线

### Community 67 - "6. 翻译管线"
Cohesion: 0.50
Nodes (4): 6.1 触发策略, 6.2 与 ASR 的时序协调（手机端）, 6.3 平板端, 6. 翻译管线

### Community 68 - "2. 分层架构"
Cohesion: 0.50
Nodes (4): 2.1 分层与依赖方向, 2.2 数据流, 2.3 线程模型, 2. 分层架构

### Community 69 - "5. 手机端模型切换协议"
Cohesion: 0.50
Nodes (4): 5.1 时序（对应 `ModelLifecycleManager.withTranslationWindow`）, 5.2 不丢句的保证, 5.3 失败与恢复矩阵, 5. 手机端模型切换协议

### Community 70 - "6. 平板双模型常驻判定"
Cohesion: 0.50
Nodes (4): 6.1 判定公式（`MemoryPolicy.canCoReside`）, 6.2 代入数值, 6.3 两种模式的差异, 6. 平板双模型常驻判定

### Community 71 - "gradlew"
Cohesion: 0.83
Nodes (3): gradlew script, die(), warn()

### Community 72 - "build_native.sh"
Cohesion: 0.83
Nodes (3): build_asr(), build_mt(), build_native.sh script

### Community 74 - "ModelFamily"
Cohesion: 0.50
Nodes (4): ModelFamily, ASR, CORRECTION, MT

## Knowledge Gaps
- **201 isolated node(s):** `session`, `model`, `ctx`, `vocab`, `n_ctx` (+196 more)
  These have ≤1 connection - possible missing edges or undocumented components.
- **9 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `AppController` connect `AppController` to `.init`, `Mutex`, `AppActions`, `DeviceProfile`, `AudioInputPreference`, `ModelSpec`, `MeetingScreen.kt`, `AppSettings`, `AppGraph.kt`, `ModelDescriptor`, `MeetingSession`, `AppScreen`, `AndroidAudioPlaybackService`, `MeetingOrchestrator`, `ReMeetTheme.kt`?**
  _High betweenness centrality (0.151) - this node is a cross-community bridge._
- **Why does `AppActions` connect `AppActions` to `AppController`, `ModelsScreen.kt`, `AudioInputPreference`, `MeetingScreen.kt`, `ReMeetApp.kt`, `AppScreen`, `ModelDescriptor`, `MeetingSession`, `ThreadMode`, `ReMeetTheme.kt`, `SettingsScreen.kt`, `MainActivity`?**
  _High betweenness centrality (0.108) - this node is a cross-community bridge._
- **Why does `MeetingSession` connect `MeetingSession` to `AppController`, `SessionPhase`, `Mutex`, `ModelsScreen.kt`, `MeetingOrchestrator.kt`, `TranscriptExport`, `AsrEngine`, `AppSettings`, `AppGraph.kt`, `ModelDescriptor`, `MeetingOrchestrator`, `MeetingOrchestratorApi`, `Event`?**
  _High betweenness centrality (0.075) - this node is a cross-community bridge._
- **Are the 33 inferred relationships involving `Text` (e.g. with `SegmentedChoice()` and `ConfirmDialog()`) actually correct?**
  _`Text` has 33 INFERRED edges - model-reasoned connections that need verification._
- **What connects `session`, `model`, `ctx` to the rest of the system?**
  _201 weakly-connected nodes found - possible documentation gaps or missing edges._
- **Should `AppController` be split into smaller, more focused modules?**
  _Cohesion score 0.07130333138515488 - nodes in this community are weakly interconnected._
- **Should `AndroidModelStore` be split into smaller, more focused modules?**
  _Cohesion score 0.09090909090909091 - nodes in this community are weakly interconnected._