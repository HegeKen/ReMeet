# Graph Report - ReMeet  (2026-12-25)

## Corpus Check
- 79 files · ~262,761 words
- Verdict: corpus is large enough that graph structure adds value.

## Summary
- 1161 nodes · 2501 edges · 79 communities (69 shown, 10 thin omitted)
- Extraction: 97% EXTRACTED · 3% INFERRED · 0% AMBIGUOUS · INFERRED: 80 edges (avg confidence: 0.85)
- Token cost: 0 input · 0 output

## Graph Freshness
- Built from commit: `8f61964f`
- Run `git rev-parse HEAD` and compare to check if the graph is stale.
- Run `graphify update .` after code changes (no API cost).

## Community Hubs (Navigation)
- AppController
- AndroidModelStore
- SpeechChunker
- SessionPhase
- AndroidCorrectionEngine
- ModelsScreen.kt
- llama_jni.cpp
- AppActions
- DeviceProfile
- AndroidAudioImportService
- LlamaNative
- transcribe_jni.cpp
- FakeAsr
- ReMeet
- MeetingScreen.kt
- TranscriptExport
- GlassShape
- AsrEngine
- AppSettings
- PlatformServices.kt
- ModelSpec
- MeetingSession
- MeetingOrchestrator
- AndroidAudioPlaybackService
- AndroidDocumentExportService
- ReMeetTheme.kt
- MeetingOrchestratorApi
- SettingsScreen.kt
- ModelDescriptor
- AndroidAudioCapture
- Mutex
- ReMeet 隐私政策
- AppGraph.kt
- pageContentPadding
- SettingsStore
- ActionButton
- ReMeet 技术架构文档
- 3. 关键契约与接口
- AGENTS.md
- generate_android_icons.py
- AndroidDeviceProfileProvider
- ReMeetApplication
- ModelLifecycleManager
- AudioRecordingStore
- 完成内容
- 2026-12-23 ReMeet 功能扩展日志
- ReMeet :会议自动化转写与翻译 Android 应用开发文档
- 关键契约
- CorrectionAlignTest
- CorrectionPromptTest
- ReMeet 发布与上架指南
- MeetingNaming
- Formatters.kt
- 9. 模型管理与校验
- AppController.kt
- MeetingNamingTest
- 补充：UI 框架选型 —— MIUIX（Compose Multiplatform）
- 说话人区分（Speaker Diarization）可行性探讨
- 10. 自适应 UI 与 MIUIX 约束
- 12. 构建与原生集成
- 1. 设计目标与约束
- 4. 会话编排状态机
- 5. 酷安上架素材
- 4. 推理引擎集成方案
- 7. UI 布局（Compose Multiplatform，手机 / 平板自适应）
- 3. 整体架构
- 5. 音频采集与转写管线
- 2. 分层架构
- 5. 手机端模型切换协议
- 6. 平板双模型常驻判定
- gradlew
- build_native.sh
- ModelFamily
- upload_release_secrets.sh

## God Nodes (most connected - your core abstractions)
1. `AppController` - 68 edges
2. `AppActions` - 59 edges
3. `MeetingSession` - 41 edges
4. `ModelDescriptor` - 38 edges
5. `Text` - 35 edges
6. `MeetingOrchestrator` - 34 edges
7. `ModelSpec` - 33 edges
8. `AndroidModelStore` - 32 edges
9. `AppSettings` - 25 edges
10. `SpeechChunker` - 24 edges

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

## Communities (79 total, 10 thin omitted)

### Community 0 - "AppController"
Cohesion: 0.07
Nodes (11): AppController, StateFlow, SessionLaunch, ThemeMode, DARK, LIGHT, SYSTEM, TranslationModelPreference (+3 more)

### Community 1 - "AndroidModelStore"
Cohesion: 0.08
Nodes (18): ByteArray, FileOutputStream, HttpURLConnection, MutableStateFlow, AndroidWavRecordingStore, ShortArray, AndroidModelStore, Context (+10 more)

### Community 2 - "SpeechChunker"
Cohesion: 0.12
Nodes (13): AudioChunk, ChunkReason, MANUAL, MAX_LENGTH, SESSION_END, SILENCE, VadConfig, AudioMath (+5 more)

### Community 3 - "SessionPhase"
Cohesion: 0.06
Nodes (27): CorrectionState, DONE, FAILED, NONE, RUNNING, LanguageOption, SessionPhase, ERROR (+19 more)

### Community 4 - "AndroidCorrectionEngine"
Cohesion: 0.08
Nodes (10): Exception, AndroidAsrEngine, ShortArray, AndroidCorrectionEngine, AndroidTranslationEngine, CorrectionAlign, Parsed, Validation (+2 more)

### Community 5 - "ModelsScreen.kt"
Cohesion: 0.24
Nodes (20): Text, ConfirmDialog(), InputDialog(), formatBytesGb(), Color, Modifier, StatusPill(), TagPill() (+12 more)

### Community 6 - "llama_jni.cpp"
Cohesion: 0.15
Nodes (31): llama_context, llama_model, llama_vocab, clear_error(), jboolean, jint, jlong, JNIEnv (+23 more)

### Community 7 - "AppActions"
Cohesion: 0.05
Nodes (7): AppActions, AppScreen, HISTORY, MEETING, MODELS, SETTINGS, ModelReadiness

### Community 9 - "AndroidAudioImportService"
Cohesion: 0.19
Nodes (9): ByteBuffer, AndroidAudioImportService, Context, Intent, ShortArray, Uri, ShortArrayBuilder, AudioImportService (+1 more)

### Community 10 - "LlamaNative"
Cohesion: 0.11
Nodes (3): ShortArray, LlamaNative, TranscribeNative

### Community 11 - "transcribe_jni.cpp"
Cohesion: 0.19
Nodes (23): jshortArray, AsrHandle, session, jboolean, jint, jlong, JNIEnv, JNIEXPORT (+15 more)

### Community 12 - "FakeAsr"
Cohesion: 0.36
Nodes (3): FakeAsr, FakeMt, ModelLifecycleManagerTest

### Community 13 - "ReMeet"
Cohesion: 0.09
Nodes (23): 1. 开始会议, 2. 导入会议录音（语音转文字生成会议记录）, 3. 翻译何时触发, 4. 翻译窗口（手机端 · 切换模式）, 5. 双栏阅读（平板 / 宽屏）, 6. 历史、模型管理与设置, 7. 会议记录订正与导出, ReMeet (+15 more)

### Community 14 - "MeetingScreen.kt"
Cohesion: 0.20
Nodes (21): AppUiState, MeetingUiState, TranscriptSegment, engineModeDisplayName(), languageDisplayName(), AudioLevelBar(), ControlBar(), ImportingIndicator() (+13 more)

### Community 15 - "TranscriptExport"
Cohesion: 0.20
Nodes (9): Format, SRT, TXT, VTT, Options, TextSource, CORRECTED, ORIGINAL (+1 more)

### Community 16 - "GlassShape"
Cohesion: 0.19
Nodes (19): GlassMaterial, GlassNavigationItem, GlassShadow, GlassShape, EmptyStateCard(), Modifier, VariableSymbol, InitializingOverlay() (+11 more)

### Community 17 - "AsrEngine"
Cohesion: 0.17
Nodes (5): AsrEngine, AsrResult, ShortArray, TranslationEngine, ShortArray

### Community 18 - "AppSettings"
Cohesion: 0.22
Nodes (6): AppSettings, FakeAsr, FakeMt, ShortArray, MeetingOrchestratorTest, TestScope

### Community 19 - "PlatformServices.kt"
Cohesion: 0.15
Nodes (4): AudioCapture, DocumentExportService, FileExportService, PlatformServices

### Community 21 - "MeetingSession"
Cohesion: 0.28
Nodes (17): MeetingSession, formatDuration(), relativeOffsetMs(), correctionLabel(), ExportChoiceDialog(), ExportFormatButton(), ExportRequest, ExportToolsCard() (+9 more)

### Community 22 - "MeetingOrchestrator"
Cohesion: 0.07
Nodes (15): Channel, CompletableDeferred, TranslationTriggerPolicy, Event, Frame, Job, ShortArray, StateFlow (+7 more)

### Community 23 - "AndroidAudioPlaybackService"
Cohesion: 0.16
Nodes (7): kotlinx, MediaPlayer, AndroidAudioPlaybackService, Job, StateFlow, AudioPlaybackService, AudioPlaybackState

### Community 24 - "AndroidDocumentExportService"
Cohesion: 0.24
Nodes (6): AndroidDocumentExportService, File, Intent, Uri, Payload, PendingRequest

### Community 25 - "ReMeetTheme.kt"
Cohesion: 0.23
Nodes (15): ColorSchemeMode, phasePill(), Pill, TranslationBadge(), Color, statusColor(), isDarkColorScheme(), Color (+7 more)

### Community 26 - "MeetingOrchestratorApi"
Cohesion: 0.08
Nodes (13): MainActivity, Bundle, ComponentActivity, AppViewModel, MemoryPressureLevel, BACKGROUND, CRITICAL, MODERATE (+5 more)

### Community 27 - "SettingsScreen.kt"
Cohesion: 0.30
Nodes (12): SegmentedChoice(), formatMbAsGb(), InfoRow(), Color, Modifier, PaddingValues, SectionCard(), SectionHeader() (+4 more)

### Community 28 - "ModelDescriptor"
Cohesion: 0.19
Nodes (5): Result, StateFlow, ModelCatalog, ModelDescriptor, ModelStore

### Community 29 - "AndroidAudioCapture"
Cohesion: 0.20
Nodes (7): AudioRecord, MediaProjection, AndroidAudioCapture, AudioInputPreference, MIC, SYSTEM_PLAYBACK, VOICE_RECOGNITION

### Community 30 - "Mutex"
Cohesion: 0.26
Nodes (4): Mutex, AndroidSessionStore, Context, SessionStore

### Community 31 - "ReMeet 隐私政策"
Cohesion: 0.20
Nodes (10): ReMeet 隐私政策, 儿童隐私, 我们如何处理你的数据, 政策更新, 数据删除, 权限说明, 概述, 第三方组件 (+2 more)

### Community 32 - "AppGraph.kt"
Cohesion: 0.26
Nodes (6): AppGraph, PlatformServices, Context, CoroutineScope, PlatformServices, NativeLibraryInfo

### Community 33 - "pageContentPadding"
Cohesion: 0.27
Nodes (9): Dp, PaddingValues, LayoutMode, COMPACT, EXPANDED, MEDIUM, pageContentPadding(), ReMeetWindowSize (+1 more)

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

### Community 38 - "AGENTS.md"
Cohesion: 0.29
Nodes (5): graphify, 发布, 常用命令, 约定, 项目概览

### Community 39 - "generate_android_icons.py"
Cohesion: 0.33
Nodes (9): background_at(), design(), fit_background(), main(), make_foreground_alpha(), Soft alpha matte of the white artwork against the fitted gradient. The red…, Polynomial basis for fitting the smooth blue background gradient., Fit a low-order polynomial to the blue pixels of the template. White artwork… (+1 more)

### Community 40 - "AndroidDeviceProfileProvider"
Cohesion: 0.33
Nodes (4): AndroidDeviceProfileProvider, Context, MemorySnapshot, DeviceProfileProvider

### Community 44 - "完成内容"
Cohesion: 0.22
Nodes (8): 2026-12-22 ReMeet 开发日志, UI（MIUIX 0.9.4）, 关键命令, 原生库关键 bug 修复（重要）, 完成内容, 测试, 真机验证（小米 25091RP04C / Android 17 / arm64-v8a）, 诊断入口

### Community 45 - "2026-12-23 ReMeet 功能扩展日志"
Cohesion: 0.17
Nodes (11): 2026-12-23 ReMeet 功能扩展日志, Glass UI / 包名 / 导入 / 回放 / SAF 导出（本轮）, 关键经验, 录音与导出, 新功能实现, 测试与真机验证, 澄清：「应用内记录」订正后重启仍是原文（02:46–02:52）, 订正「模型未返回文本」真机调试（02:20–02:35） (+3 more)

### Community 46 - "ReMeet :会议自动化转写与翻译 Android 应用开发文档"
Cohesion: 0.12
Nodes (16): 10. 测试与验证要点, 11. 分阶段实施建议, 1.1 目标, 1.2 非目标, 1.3 关键约束, 1. 项目概述, 2.1 ASR：Qwen3-ASR-1.7B GGUF, 2.2 MT：Hy-MT3-7B GGUF (+8 more)

### Community 47 - "关键契约"
Cohesion: 0.22
Nodes (9): 1. 引擎（`inference/Engines.kt`）, 2. Native 绑定（native 代理实现 `shared/src/androidMain/.../inference/NativeBindings.kt`）, 3. 领域逻辑（domain 代理实现）, 4. 平台服务（android 代理实现 `PlatformServices` 及各接口）, 5. UI（ui 代理实现）, ReMeet 实现契约（多智能体并行开发用）, 关键契约, 文件所有权（避免并行写冲突） (+1 more)

### Community 50 - "ReMeet 发布与上架指南"
Cohesion: 0.22
Nodes (9): 1. 签名, 2. 仓库与 GitHub Secrets, 3. 发布流程, 4. 发布前验证, 6. 注意事项, ReMeet 发布与上架指南, 本地构建 release APK, 检查清单 (+1 more)

### Community 53 - "Formatters.kt"
Cohesion: 0.43
Nodes (6): civilFromDays(), floorDiv(), floorMod(), formatDateTime(), formatSpeedMbPerSec(), pad2()

### Community 54 - "9. 模型管理与校验"
Cohesion: 0.33
Nodes (6): 9.1 模型目录（`ModelCatalog`）, 9.2 状态机（`ModelInstallState`）, 9.3 下载：镜像优先 + Range 断点续传（`AndroidModelStore.downloadLocked`）, 9.4 侧载与导入, 9.5 并发与一致性, 9. 模型管理与校验

### Community 55 - "AppController.kt"
Cohesion: 0.12
Nodes (10): EngineMode, ASR_ONLY, CO_RESIDENT, SWITCHING, UNKNOWN, ThreadMode, BALANCED, PERFORMANCE (+2 more)

### Community 57 - "补充：UI 框架选型 —— MIUIX（Compose Multiplatform）"
Cohesion: 0.29
Nodes (7): 7.10 对原实施阶段的影响, 7.5 MIUIX 选型依据与约束, 7.6 模块依赖配置, 7.7 自适应布局实现（基于 MIUIX 原生能力）, 7.8 组件映射与会议场景适配, 7.9 风险与备选方案, 补充：UI 框架选型 —— MIUIX（Compose Multiplatform）

### Community 58 - "说话人区分（Speaker Diarization）可行性探讨"
Cohesion: 0.29
Nodes (7): 1. 现状与边界, 2. 可选方案对比, 3. 在 ReMeet 里的改动点, 4. 预期效果与风险, 5. 建议的落地顺序, 推荐：A（本地声学 diarization）, 说话人区分（Speaker Diarization）可行性探讨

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

### Community 63 - "5. 酷安上架素材"
Cohesion: 0.33
Nodes (6): 5. 酷安上架素材, 基本信息, 应用介绍, 截图, 更新日志模板（v1.0.0）, 权限说明（审核用）

### Community 64 - "4. 推理引擎集成方案"
Cohesion: 0.40
Nodes (5): 4.1 原生构建, 4.2 线程与 CPU 拓扑, 4.3 内存映射与上下文, 4.4 模型切换与生命周期（核心难点）, 4. 推理引擎集成方案

### Community 65 - "7. UI 布局（Compose Multiplatform，手机 / 平板自适应）"
Cohesion: 0.40
Nodes (5): 7.1 导航结构, 7.2 会议主界面, 7.3 组件级自适应, 7.4 关键 UX 状态, 7. UI 布局（Compose Multiplatform，手机 / 平板自适应）

### Community 66 - "3. 整体架构"
Cohesion: 0.50
Nodes (4): 3.1 分层视图, 3.2 KMP 模块划分, 3.3 关键接口定义（commonMain）, 3. 整体架构

### Community 67 - "5. 音频采集与转写管线"
Cohesion: 0.50
Nodes (4): 5.1 采集, 5.2 VAD 与分块, 5.3 转写结果整合, 5. 音频采集与转写管线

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

### Community 73 - "ModelFamily"
Cohesion: 0.50
Nodes (4): ModelFamily, ASR, CORRECTION, MT

## Knowledge Gaps
- **230 isolated node(s):** `session`, `model`, `ctx`, `vocab`, `n_ctx` (+225 more)
  These have ≤1 connection - possible missing edges or undocumented components.
- **10 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `AppController` connect `AppController` to `AppGraph.kt`, `AndroidModelStore`, `AppActions`, `DeviceProfile`, `ModelLifecycleManager`, `MeetingScreen.kt`, `AppSettings`, `MeetingSession`, `MeetingOrchestrator`, `AppController.kt`, `ModelDescriptor`, `AndroidAudioCapture`, `Mutex`?**
  _High betweenness centrality (0.136) - this node is a cross-community bridge._
- **Why does `AppActions` connect `AppActions` to `AppController`, `ModelsScreen.kt`, `MeetingScreen.kt`, `GlassShape`, `MeetingSession`, `AppController.kt`, `MeetingOrchestratorApi`, `SettingsScreen.kt`, `AndroidAudioCapture`?**
  _High betweenness centrality (0.087) - this node is a cross-community bridge._
- **Why does `MeetingSession` connect `MeetingSession` to `AppController`, `SessionPhase`, `TranscriptExport`, `AppSettings`, `PlatformServices.kt`, `MeetingOrchestrator`, `AppController.kt`, `MeetingOrchestratorApi`, `Mutex`?**
  _High betweenness centrality (0.073) - this node is a cross-community bridge._
- **Are the 33 inferred relationships involving `Text` (e.g. with `SegmentedChoice()` and `ConfirmDialog()`) actually correct?**
  _`Text` has 33 INFERRED edges - model-reasoned connections that need verification._
- **What connects `session`, `model`, `ctx` to the rest of the system?**
  _230 weakly-connected nodes found - possible documentation gaps or missing edges._
- **Should `AppController` be split into smaller, more focused modules?**
  _Cohesion score 0.06554019457245264 - nodes in this community are weakly interconnected._
- **Should `AndroidModelStore` be split into smaller, more focused modules?**
  _Cohesion score 0.07826546800634585 - nodes in this community are weakly interconnected._