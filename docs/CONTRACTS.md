# ReMeet 实现契约（多智能体并行开发用）

> 所有接口的唯一事实来源是 `shared/src/commonMain/kotlin/cn/helilab/remeet/shared/` 下的契约文件。
> 本文件只做索引与分工说明，若与代码冲突以代码为准。

## 模块与依赖

- 工具链：Kotlin 2.4.20 / AGP 9.2.1 / Compose Multiplatform 1.13.0 / MIUIX **0.9.5-rc06**（锁定）/ compileSdk 37.2 / minSdk 28 / JVM 21
- `:shared`（KMP：commonMain + androidMain + commonTest，`com.android.kotlin.multiplatform.library`）
  - `cn.helilab.remeet.shared.domain`：领域模型、AppUiState/AppActions、MemoryPolicy
  - `cn.helilab.remeet.shared.inference`：AsrEngine / TranslationEngine 接口（androidMain 有 NativeBindings + Android 引擎实现）
  - `cn.helilab.remeet.shared.audio`：AudioCapture、VadConfig、SpeechChunker
  - `cn.helilab.remeet.shared.model`：ModelCatalog、ModelStore 接口（androidMain 有 AndroidModelStore）
  - `cn.helilab.remeet.shared.platform`：PlatformServices 等平台注入接口
  - `cn.helilab.remeet.shared.session`：MeetingOrchestrator（会话编排）、ModelLifecycleManager
  - `cn.helilab.remeet.shared.app`：AppController / AppViewModel（主线程编写，勿改）
  - `cn.helilab.remeet.shared.ui`：MIUIX UI（仅此包可引用 MIUIX 类型）
- `:androidApp`（Android 应用入口，AGP 9 内置 Kotlin，无 kotlin-android 插件）
  - `cn.helilab.remeet.app.MainActivity` / `ReMeetApplication` / `AppGraph`
  - `androidApp/src/main/jniLibs/arm64-v8a/*.so`（native 产物）
- 构建命令（**同一时刻只允许一个 Gradle 构建，避免并发争抢**；子代理只写代码，由主线程统一编译集成）：
  ```bash
  export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
  ./gradlew :androidApp:assembleDebug
  ./gradlew :shared:testAndroidHostTest   # commonTest 主机测试
  ```

## 文件所有权（避免并行写冲突）

| 负责方 | 目录 / 文件 |
|---|---|
| 主线程 | `shared/src/commonMain/kotlin/cn/helilab/remeet/shared/{domain/*,inference/Engines.kt,audio/AudioContracts.kt,model/ModelStoreContract.kt,platform/*,session/MeetingOrchestratorApi.kt,app/*}`、根构建文件 |
| domain 代理 | `shared/src/commonMain/kotlin/cn/helilab/remeet/shared/audio/SpeechChunker.kt`、`domain/TranslationTriggerPolicy.kt`、`session/ModelLifecycleManager.kt`、`session/MeetingOrchestrator.kt`、`shared/src/commonTest/**` |
| ui 代理 | `shared/src/commonMain/kotlin/cn/helilab/remeet/shared/ui/**`（含重写 `ReMeetApp.kt`） |
| android 代理 | `shared/src/androidMain/kotlin/cn/helilab/remeet/shared/{audio,model,storage,device,inference}/**`（**除** `NativeBindings.kt`）、`androidApp/src/main/kotlin/cn/helilab/remeet/app/**`、`AndroidManifest.xml`、`res/**` |
| native 代理 | `native/**`、`shared/src/androidMain/kotlin/cn/helilab/remeet/shared/inference/NativeBindings.kt`、`androidApp/src/main/jniLibs/**`、`scripts/build_native.sh`、`third_party/**`（只读源） |
| docs 代理 | `README.md`、`docs/ARCHITECTURE.md`、`docs/DESIGN.html`（不触碰代码） |

## 关键契约

### 1. 引擎（`inference/Engines.kt`）
```kotlin
interface AsrEngine { val isLoaded: Boolean; suspend fun load(model: ModelSpec); suspend fun transcribeChunk(pcm: ShortArray, sampleRate: Int): AsrResult; suspend fun release() }
interface TranslationEngine { val isLoaded: Boolean; suspend fun load(model: ModelSpec); suspend fun translate(text: String, targetLang: String): String; suspend fun release() }
data class AsrResult(val text: String, val detectedLanguage: String?, val isFinal: Boolean)
```

### 2. Native 绑定（native 代理实现 `shared/src/androidMain/.../inference/NativeBindings.kt`）
```kotlin
object TranscribeNative {
    val isAvailable: Boolean
    fun init(): Int                                                     // 0 成功
    fun loadModel(path: String, threads: Int, nCtx: Int, useMmap: Boolean): Long  // >0 句柄，<0 失败
    fun transcribe(handle: Long, pcm: ShortArray, sampleRate: Int): String // JSON: {"text":"...","language":"..."} 或 {"error":"..."}
    fun release(handle: Long)
    fun version(): String
}
object LlamaNative {
    val isAvailable: Boolean
    fun init(): Int
    fun loadModel(path: String, threads: Int, nCtx: Int, useMmap: Boolean, flashAttn: Boolean): Long // >0 句柄，<0 失败
    fun generate(handle: Long, prompt: String, maxTokens: Int): String   // 译文文本；失败返回 ""
    fun release(handle: Long)
    fun lastError(): String
    fun version(): String
}
```
- `.so`：`libremeet_asr.so`（transcribe.cpp）、`libremeet_mt.so`（llama.cpp）。两者内部都带 ggml，必须隔离符号（`-fvisibility=hidden` + `-Wl,--exclude-libs,ALL`）。
- 任一 `.so` 缺失时对象仍可构造，`isAvailable=false`，公开方法不得抛 `UnsatisfiedLinkError`。

### 3. 领域逻辑（domain 代理实现）
```kotlin
class SpeechChunker(config: VadConfig = VadConfig()) {
    fun accept(frame: ShortArray): List<AudioChunk>   // 送入 20ms PCM 帧，返回已完成的块
    fun flush(reason: ChunkReason): AudioChunk?       // 会话结束 / 手动切分
    fun reset()
}
class TranslationTriggerPolicy(val maxAccumulatedChars: Int = 100) {
    fun shouldTranslateAfterChunk(text: String): Boolean   // 句末标点或累计字符阈值
    fun isSentenceEnd(text: String): Boolean
}
class ModelLifecycleManager(asrEngine: AsrEngine, translationEngine: TranslationEngine, canCoReside: () -> Boolean) {
    // 负责：ensureAsrLoaded(spec)、ensureMtLoaded(spec)、withTranslationWindow(mtSpec, asrSpec) { ... }、
    // releaseMt()、releaseAsr()、releaseAll()；严格保证切换模式下“先释放后加载”，切换调用互斥串行。
}
class MeetingOrchestrator(
    asrEngine: AsrEngine,
    translationEngine: TranslationEngine,
    lifecycle: ModelLifecycleManager,
    scope: CoroutineScope,
    clock: () -> Long,
) : MeetingOrchestratorApi
```
`MeetingOrchestratorApi.syncFrames()` 是导入录音用的背压屏障（`Event.Sync`）：挂起直到之前投递的帧全部完成 VAD 分块与 ASR。
`MeetingOrchestrator` 构造签名固定为以上形式（主线程在 `AppController` 中实例化）。

### 4. 平台服务（android 代理实现 `PlatformServices` 及各接口）
- `AndroidAudioCapture : AudioCapture`（AudioRecord 16k mono PCM16，20ms 帧回调）
- `AndroidModelStore : ModelStore`（`filesDir/models` + 外部 `getExternalFilesDir(null)/models` 侧载目录；.part 断点续传 + SHA-256 校验后才暴露）
- `AndroidSessionStore : SessionStore`、`AndroidSettingsStore : SettingsStore`（JSON 文件）
- `AndroidDeviceProfileProvider : DeviceProfileProvider`
- `AndroidWavRecordingStore : AudioRecordingStore`（PCM → WAV 落盘；`saveImported` 将导入 PCM 写成 `<sessionId>.wav`）
- `AndroidDocumentExportService : DocumentExportService`（SAF `ACTION_CREATE_DOCUMENT` 新建文档 / `ACTION_OPEN_DOCUMENT` 保存替换已有文档，文本 / WAV；覆盖用 `"wt"` 截断写入）
- `AndroidAudioImportService : AudioImportService`（SAF `ACTION_OPEN_DOCUMENT` → MediaExtractor / MediaCodec → 16 kHz 单声道 PCM16）
- `AndroidAudioPlaybackService : AudioPlaybackService`（MediaPlayer 回放历史 WAV）
- `AndroidAsrEngine : AsrEngine`（调用 `TranscribeNative`）、`AndroidTranslationEngine : TranslationEngine`（调用 `LlamaNative`）
  - 提示词：`Translate the following text into {targetLang}. Note that you should only output the translated result without any additional explanation:\n\n{text}`（Hy-MT3 官方英文默认模板，targetLang 用 `SupportedLanguages.promptName(code)`）
- `AppGraph` / `ReMeetApplication` / `MainActivity`：主线程提供 `AppController(scope, services, asrEngine, translationEngine)` 与 `AppViewModel(controller)`（位于 `cn.helilab.remeet.shared.app`）。

### 5. UI（ui 代理实现）
```kotlin
@Composable fun ReMeetApp(state: AppUiState, actions: AppActions, modifier: Modifier = Modifier)
```
- 只允许 MIUIX（`top.yukonga.miuix.kmp.*`）组件 + Compose Foundation/Layout；**禁止** Material3 组件。
- MIUIX 0.9.5-rc06 源码参考：`/tmp/miuixsrc/`（Glass 组件源码）。
- 断点（`shouldShowSplitPane` 语义）：`wide = widthDp >= 840 || (widthDp >= 600 && widthDp > heightDp)`；`medium = widthDp >= 600`。
- 窄屏 / medium 底部 `GlassNavigationBar`（会议 / 历史 / 模型 / 设置）；expanded（widthDp ≥ 840）左侧可折叠 `GlassNavigationRail`；顶栏 `GlassTopAppBar`；卡片 `glassSurface`（基于 `glassPanel` + `LocalGlassBackdrop` 背景层）；弹窗 `GlassDialog`；输入 `GlassTextField`；分段 Tab `GlassSegmentedTabRow` / `GlassScrollableTabRow`；图标按钮 `GlassIconButton`。
- 会议页：窄屏单列卡片（原文在上、译文在下）；宽屏左右 40%/60% 双栏，原文/译文按 segment 对齐同步滚动（`LazyListState` firstVisibleItemIndex/offset 联动，带互斥标志避免回环），当前翻译中 segment 高亮。
