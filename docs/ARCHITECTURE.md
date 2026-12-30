# ReMeet 技术架构文档

**版本**：1.0（与 `Development.md` 1.0 对应）
**范围**：`shared`（KMP：commonMain / androidMain / commonTest）、`androidApp`、`native`、`scripts`、`third_party`
**事实来源优先级**：代码 / 契约文件（`shared/src/commonMain/...`）> [docs/CONTRACTS.md](CONTRACTS.md) > [Development.md](../Development.md)。本文档描述已落地的契约与实现结构，若发现偏差以代码为准。

---

## 1. 设计目标与约束

### 1.1 目标

在**完全离线**的 Android 手机与平板设备上，完成「会议语音 → 转写文本 → 目标语言译文」的实时流水线，用户数据不出设备。

### 1.2 关键质量属性

| 属性 | 设计手段 |
|---|---|
| 隐私 / 离线 | 推理全部在进程内完成（JNI + 本地 GGUF），无云端推理接口；模型下载是唯一的网络行为 |
| 不 OOM | 手机端 `ModelLifecycleManager` 保证 ASR 与 7B MT **不同时常驻**（先释放后加载）；`onTrimMemory` 主动降级 |
| 不丢句 | 翻译窗口期间录音不停，PCM 持续写入缓冲，恢复 ASR 后补转写 |
| 确定性 | 切换流程串行、互斥、可失败恢复；不依赖 GC 或系统回收的时机做正确性假设 |
| 可测试 | Domain 层为纯 Kotlin（无 Android 依赖），`commonTest` 在 JVM 主机直接覆盖 |
| 可演进 | 引擎 / 采集 / 模型存储均为 `commonMain` 接口，Android 实现可替换（iOS 等平台预留）；UI 与推理之间只隔 `AppUiState` / `AppActions` |

### 1.3 硬约束

| 约束 | 数值 / 事实 | 影响 |
|---|---|---|
| 中端手机 RAM | 4–6 GB 档，应用可用约 1.5–2.5 GB | 7B 翻译权重约 4.79 GiB，无法与 ASR 常驻 |
| ASR 常驻 | Qwen3-ASR-1.7B 默认 Q4_K_M（1.23 GiB） | 实时性的前提：会话期间尽量保持在加载态 |
| 翻译模型 | Hy-MT3-7B Q4_K_M（4.79 GiB）；Hy-MT3-1.8B（1.26 GiB 起） | 总内存 < 7 GB 默认 1.8B；≥ 7 GB 用 7B 切换；≥ 12 GB 且余量足可双常驻 |
| 实时性（设计目标） | 30 s 块转写 ≤ 5–8 s；单句翻译 ≤ 3–6 s；切换 ≤ 3–5 s（4 线程 ARM 中端） | 翻译以句子 / 段落为单位批处理，不做逐词同传 |
| ASR 能力 | transcribe.cpp 的 Qwen3-ASR 路径 `streaming: false` | 以 VAD 分块批处理替代流式解码 |
| 交付平台 | Android 手机 / 平板，`arm64-v8a`，`minSdk 28`，`compileSdk 37.2` | 仅打包 arm64；7B 不在 32 位设备考虑 |

### 1.4 非目标

- 不提供云端 / 混合推理（接口层预留扩展位，但首版不实现）；
- 不强制 iOS 交付（`shared` 已按 KMP 组织，`iosMain` 留空）；
- 不做说话人分离、会议摘要、逐词流式字幕。

---

## 2. 分层架构

### 2.1 分层与依赖方向

```text
┌────────────────────────────────────────────────────────────────────────────┐
│ UI Layer · cn.helilab.remeet.shared.ui（commonMain）                              │
│ Compose Multiplatform 1.13.0 + MIUIX 0.9.5-rc06                                 │
│ ReMeetApp(state: AppUiState, actions: AppActions)                          │
│ theme/ · adaptive/ · screens/ · components/                                │
│ —— 只观察 StateFlow<AppUiState>，只调用 AppActions；唯一允许引用 MIUIX 的包│
└───────────────────────────────┬────────────────────────────────────────────┘
                                │ 单向：状态向下（StateFlow）/ 事件向上（AppActions）
┌───────────────────────────────▼────────────────────────────────────────────┐
│ App 层 · cn.helilab.remeet.shared.app                                             │
│ AppController（实现 AppActions，聚合设置 / 会话 / 模型状态 / 就绪判定）    │
│ AppViewModel（Android ViewModel 包装）                                     │
└───────────────────────────────┬────────────────────────────────────────────┘
┌───────────────────────────────▼────────────────────────────────────────────┐
│ Domain / Session Orchestration · commonMain（纯 Kotlin，无 Android 依赖）   │
│ MeetingOrchestrator（会话状态机 + 采集帧路由 + 翻译调度 + PCM 缓冲）        │
│ ModelLifecycleManager（加载 / 释放 / 翻译窗口协议）                        │
│ SpeechChunker（能量 VAD 分块）· TranslationTriggerPolicy（翻译触发）       │
│ MemoryPolicy（档位、线程、常驻判定）· Models / AppContract（领域模型）      │
└───────────────────────────────┬────────────────────────────────────────────┘
                                │ 仅通过接口调用（构造注入）
┌───────────────────────────────▼────────────────────────────────────────────┐
│ Inference / Platform Abstraction · commonMain 接口                         │
│ AsrEngine · TranslationEngine · AudioCapture · ModelStore · SessionStore   │
│ SettingsStore · DeviceProfileProvider · PlatformServices                   │
└───────────────────────────────┬────────────────────────────────────────────┘
┌───────────────────────────────▼────────────────────────────────────────────┐
│ Android Implementation · androidMain + androidApp                          │
│ AndroidAsrEngine      → TranscribeNative → libremeet_asr.so ← transcribe.cpp│
│ AndroidTranslationEngine → LlamaNative   → libremeet_mt.so  ← llama.cpp    │
│ AndroidAudioCapture（AudioRecord 16 kHz）· AndroidModelStore（文件/HTTP）  │
│ AndroidSessionStore / AndroidSettingsStore / AndroidDeviceProfileProvider   │
│ AppGraph（手工 DI，进程级单例）· ReMeetApplication · MainActivity          │
└────────────────────────────────────────────────────────────────────────────┘
```

依赖规则：

1. `commonMain` **不 import 任何 Android 类型**；平台能力全部由 `PlatformServices` 在进程启动时注入（`AppGraph`）。
2. 只有 `shared/src/commonMain/kotlin/cn/helilab/remeet/shared/ui/**` 可以引用 `top.yukonga.miuix.kmp.*`；其余包（含 `app`、`session`）只出现 Compose Runtime 与 Flow 类型。
3. `MeetingOrchestrator` 的构造签名固定为 `(asrEngine, translationEngine, lifecycle, scope, clock)`，便于在 `commonTest` 中以假引擎驱动。
4. 推导依赖（JNI `.so`）对上层完全隐藏：`.so` 缺失时 `NativeBindings` 对象安全降级，应用仍可启动并提示模型未就绪。

### 2.2 数据流

```text
【启动 / 就绪流】
Process onCreate
  └─ AppGraph.init → PlatformServices（ModelStore / AudioCapture / Stores / DeviceProfile）
       └─ AppController.initialize()（幂等）
            ├─ settingsStore.load()、sessionStore.loadAll()、modelStore.refresh()
            ├─ deviceProfileProvider.snapshot() → DeviceProfile
            └─ recomputeReadiness() → ModelReadiness（推荐 ASR/MT、Installed、canCoReside、engineMode）

【会议流：音频 → 原文】
AudioRecord("ReMeet-AudioCapture" 线程)
  └─ 20 ms 帧（320 samples, PCM16, 16 kHz）
       └─ MeetingOrchestrator.onAudioFrame(frame)         // 非挂起、不阻塞采集线程
            ├─ SpeechChunker.accept(frame) → List<AudioChunk>（静音切块 / 25 s 强制切块 / 重叠拼接）
            └─ 音频块入队 → 后台调度器串行：AsrEngine.transcribeChunk(pcm, 16000) → AsrResult
                 └─ TranscriptSegment（id / sequence / startMs / endMs / text / language）
                      └─ MeetingUiState.segments → AppUiState.meeting → ReMeetApp recompose

【会议流：原文 → 译文】
TranscriptSegment.text → 待翻译累积
  └─ TranslationTriggerPolicy.shouldTranslateAfterChunk(accumulated)   // 句末标点或 ≥ 100 字符
     或 AudioChunk.precedingSilenceMs ≥ longSilenceMs（3 s）触发窗口
     或 AppActions.requestTranslateNow()（手动）
       └─ ModelLifecycleManager.withTranslationWindow(mtSpec, asrSpec) { 批量翻译 }
            ├─ 释放 ASR → 加载 MT → 逐句 TranslationEngine.translate(text, targetLang)
            └─ 译文写回 TranscriptSegment.translation、translationState = DONE
                 └─ 双栏 / 卡片 UI 更新；窗口期间 PCM 写入缓冲，恢复后补转写

【持久化流】
stop() → 保存 MeetingSession（segments 含译文）→ AndroidSessionStore（JSON 文件）
设置变更 → AppController.updateXxx → AndroidSettingsStore.save(AppSettings)
```

### 2.3 线程模型

| 执行体 | 职责 | 约束 |
|---|---|---|
| 主线程（Compose / Ui） | 收集 `AppUiState`，渲染；分发 `AppActions` | 不执行任何推理、哈希或文件 IO |
| 采集线程 `ReMeet-AudioCapture` | `AudioRecord.read` 阻塞读 320 samples，回调 `onAudioFrame` | 回调必须 O(1) 且不挂起；仅入队 / 喂 `SpeechChunker` |
| 应用 Scope（`SupervisorJob() + Dispatchers.Default`） | `AppController` 协程、`MeetingOrchestrator` 后台调度、`ModelLifecycleManager` 协议 | 推理调用串行化：ASR 与 MT 各自引擎以 `Mutex` 串行 native 调用；切换协议全局互斥 |
| `Dispatchers.IO`（Android 实现） | `AndroidModelStore` 下载 / 哈希 / 导入；`AndroidAsrEngine` / `AndroidTranslationEngine` 的 native 调用调度 | 同一模型的操作由 per-model `Mutex` 串行；`refresh()` 用 `tryLock` 跳过忙碌模型 |
| Native（JNI 内部线程） | JNI 调用在其调用线程上同步执行；llama.cpp 可自建线程池 | 句柄生命周期由 Kotlin 侧管理，释放前必须等待在途调用返回 |

---

## 3. 关键契约与接口

所有接口位于 `shared/src/commonMain/kotlin/cn/helilab/remeet/shared/`，实现位于 `shared/src/androidMain/...`。以下为与源码一致的签名摘要。

### 3.1 推理引擎（`inference/Engines.kt`）

```kotlin
@Serializable
data class ModelSpec(
    val modelId: String,
    val path: String,
    val quantization: String = "Q4_K_M",
    val threads: Int = 4,
    val contextLength: Int = 2048,
    val useMmap: Boolean = true,
    val useFlashAttention: Boolean = false,
    val languageHint: String? = null,
)

data class AsrResult(val text: String, val detectedLanguage: String?, val isFinal: Boolean)

interface AsrEngine {
    val isLoaded: Boolean
    suspend fun load(model: ModelSpec)
    suspend fun transcribeChunk(pcm: ShortArray, sampleRate: Int): AsrResult
    suspend fun release()
}

interface TranslationEngine {
    val isLoaded: Boolean
    suspend fun load(model: ModelSpec)
    suspend fun translate(text: String, targetLang: String): String
    suspend fun release()
}
```

- `AndroidAsrEngine`：`load` → `TranscribeNative.loadModel(path, threads, nCtx, useMmap)`；`transcribeChunk` → `TranscribeNative.transcribe(handle, pcm, sampleRate)` 返回 JSON（`{"text":"…","language":"…"}` 或 `{"error":"…"}`）；解析失败抛 `InferenceException`。native 调用在 IO 调度器上串行执行。
- `AndroidTranslationEngine`：`load` → `LlamaNative.loadModel(path, threads, nCtx, useMmap, flashAttn)`；`translate` 构造 Hy-MT3 官方英文默认模板提示词：
  ```text
  Translate the following text into {English language name}. Note that you should only output the translated result without any additional explanation:

  {text}
  ```
  `targetLang` 为语言代码（如 `zh-Hans`）时经 `SupportedLanguages.promptName(code)` 转成英文语言名；`maxTokens = clamp(text.length * 2 + 32, 64, 1024)`。
- `ModelSpec` 的来源是 `MemoryPolicy.asrSpec(...)` / `MemoryPolicy.translationSpec(...)`：
  - ASR：`contextLength = 2048`，`useMmap = true`，`useFlashAttention = false`；
  - MT：`contextLength = 2048`（移动端保守值，压缩 KV cache），`useMmap = true`，`useFlashAttention = true`。

### 3.2 音频采集与 VAD（`audio/AudioContracts.kt`、`audio/SpeechChunker.kt`）

```kotlin
interface AudioCapture {
    val isCapturing: Boolean
    fun start(input: AudioInputPreference, onPcmFrame: (ShortArray) -> Unit): Boolean
    fun stop()
}

data class VadConfig(
    val sampleRate: Int = 16_000,
    val frameMs: Int = 20,             // 320 samples / 帧
    val energyThresholdDb: Float = -42f,
    val silenceCutMs: Long = 700,      // 连续静音 ≥ 700 ms 自然切块
    val minSpeechMs: Long = 300,       // 有效语音 < 300 ms 视为噪声丢弃
    val maxChunkMs: Long = 25_000,     // 连续语音 ≥ 25 s 强制切块
    val overlapMs: Long = 250,         // 块边界重叠
    val longSilenceMs: Long = 3_000,   // 长静音阈值（翻译窗口）
)

enum class ChunkReason { SILENCE, MAX_LENGTH, MANUAL, SESSION_END }

data class AudioChunk(
    val pcm: ShortArray,
    val startMs: Long,
    val endMs: Long,
    val reason: ChunkReason,
    val precedingSilenceMs: Long,
)

class SpeechChunker(config: VadConfig = VadConfig()) {
    fun accept(frame: ShortArray): List<AudioChunk>   // 喂入 20 ms 帧，返回本次完成的块（可能 0..n 个）
    fun flush(reason: ChunkReason): AudioChunk?       // 会话结束 / 手动切块
    fun reset()
}
```

- `AndroidAudioCapture`：`AudioRecord` 16 kHz / 单声道 / PCM 16-bit，固定 20 ms 帧；`VOICE_RECOGNITION` 与 `MIC` 直接映射音源，`SYSTEM_PLAYBACK` 需要 `MediaProjection`（通过 `setMediaProjection` 注入后可用，默认安全降级返回 `false`）；采集线程以代数（generation）标记防止 `stop → start` 竞态；`stop()` 幂等并回收线程。

### 3.3 模型存储（`model/ModelStoreContract.kt`）

```kotlin
enum class ModelFamily { ASR, MT }

data class ModelDescriptor(
    val id: String, val family: ModelFamily, val displayName: String, val fileName: String,
    val quantization: String, val sizeBytes: Long, val sha256: String,
    val downloadUrl: String, val mirrorUrl: String?, val minRamMb: Int,
    val estimatedRamMb: Int, val notes: String,
)

sealed interface ModelInstallState {
    data object NotInstalled : ModelInstallState
    data class Downloading(val bytesDownloaded: Long, val totalBytes: Long, val bytesPerSecond: Long = 0) : ModelInstallState
    data class Verifying(val progress: Float = 0f) : ModelInstallState
    data object Installed : ModelInstallState
    data class Failed(val message: String) : ModelInstallState
}

interface ModelStore {
    val modelsDir: String
    fun observeState(modelId: String): StateFlow<ModelInstallState>
    suspend fun refresh()
    fun installedPath(model: ModelDescriptor): String?   // 仅 Installed 且通过校验才返回绝对路径
    fun installedDescriptors(): List<ModelDescriptor>
    suspend fun download(model: ModelDescriptor): Result<Unit>
    suspend fun cancelDownload(model: ModelDescriptor)
    suspend fun verify(model: ModelDescriptor): Boolean
    suspend fun importFromPath(model: ModelDescriptor, sourcePath: String): Result<Unit>
    suspend fun delete(model: ModelDescriptor)
}
```

`ModelCatalog` 是全部模型元数据的唯一来源（7 个条目，见 §9.1）。

### 3.4 会话编排（`session/MeetingOrchestratorApi.kt`）

```kotlin
interface MeetingOrchestratorApi {
    val state: StateFlow<MeetingUiState>
    fun start(session: MeetingSession, asrSpec: ModelSpec, mtSpec: ModelSpec?, settings: AppSettings)
    fun onAudioFrame(frame: ShortArray)          // 采集线程回调：非挂起、不阻塞、线程安全
    fun pause()
    fun resume()
    suspend fun stop(): MeetingSession?          // 刷出剩余音频、保存最终 segments
    fun requestTranslateNow()                    // 手动进入翻译窗口
    fun setTranslationEnabled(enabled: Boolean)
    fun setTargetLanguage(languageCode: String)
    suspend fun onMemoryPressure(level: MemoryPressureLevel)
    suspend fun releaseAll()
}
```

实现 `MeetingOrchestrator(asrEngine, translationEngine, lifecycle, scope, clock)` 与 `ModelLifecycleManager(asrEngine, translationEngine, canCoReside)`（契约见 [CONTRACTS.md §3](CONTRACTS.md)）：

```kotlin
class ModelLifecycleManager(
    private val asrEngine: AsrEngine,
    private val translationEngine: TranslationEngine,
    private val canCoReside: () -> Boolean,
) {
    suspend fun ensureAsrLoaded(spec: ModelSpec)
    suspend fun ensureMtLoaded(spec: ModelSpec)
    suspend fun <T> withTranslationWindow(mtSpec: ModelSpec, asrSpec: ModelSpec, block: suspend () -> T): T
    suspend fun releaseMt()
    suspend fun releaseAsr()
    suspend fun releaseAll()
}
```

不变量（由实现与单测共同保证）：

1. **先释放后加载**：切换模式下加载 MT 之前必须已释放 ASR；加载 ASR 之前必须已释放 MT；
2. **串行互斥**：任一时刻只有一个切换 / 翻译窗口在执行，`ensure*`、`withTranslationWindow`、`release*` 不并发交错；
3. **常驻捷径**：`canCoReside()` 为真时 `withTranslationWindow` 不释放 ASR，直接加载（如尚未加载）并调用 `block` 后释放 MT；
4. **异常安全**：`block` 抛异常或协程取消时，仍保证 MT 被释放并尽力重载 ASR，不把引擎留在半加载态；
5. **失败不静默**：加载失败向上抛出，由编排器转为 `SessionPhase.ERROR`。

### 3.5 平台服务（`platform/PlatformServices.kt`）

```kotlin
interface PlatformServices {
    val modelStore: ModelStore
    val audioCapture: AudioCapture
    val sessionStore: SessionStore          // loadAll / save / delete
    val settingsStore: SettingsStore        // load / save
    val deviceProfileProvider: DeviceProfileProvider   // suspend fun snapshot(): DeviceProfile
    val audioRecordingStore: AudioRecordingStore        // 会议 PCM → WAV 落盘 + 导入 PCM 写 WAV
    val fileExportService: FileExportService            // 导出 SRT/VTT/TXT/WAV + 系统分享
    val documentExportService: DocumentExportService    // SAF 新建文档 / 保存替换已有文档
    val audioImportService: AudioImportService          // SAF ACTION_OPEN_DOCUMENT → 解码 PCM16
    val audioPlaybackService: AudioPlaybackService      // 历史录音 MediaPlayer 回放
    val clock: () -> Long
    fun nativeLibraryInfo(): NativeLibraryInfo         // asr/mt available + 版本号
    fun log(tag: String, message: String)
}
```

`AppGraph`（`androidApp`）在 `ReMeetApplication.onCreate` 中幂等创建进程级单例：`AndroidModelStore`、`AndroidAudioCapture`、`AndroidSessionStore`、`AndroidSettingsStore`、`AndroidDeviceProfileProvider`、`AndroidWavRecordingStore`、`AndroidFileExportService`、`AndroidDocumentExportService`、`AndroidAudioImportService`、`AndroidAudioPlaybackService`，组装为 `PlatformServices` 并构造 `AppController(scope, services, AndroidAsrEngine(), AndroidTranslationEngine(), AndroidCorrectionEngine())`，再由 `MainActivity` 包装为 `AppViewModel`。

#### 会议记录订正与导出（扩展）

- `AndroidDocumentExportService`：SAF 导出 —— `Intent.ACTION_CREATE_DOCUMENT` 新建文档（`EXTRA_TITLE` + MIME）或 `Intent.ACTION_OPEN_DOCUMENT` 选中已有文档做「保存替换」（`overwriteExisting=true`）；ActivityResult 返回 `content://` URI 后由 `ContentResolver.openOutputStream(uri, "wt")` 截断写入文本 / 复制 WAV（wt 抛错/返回 null 时回退 w）。这样不会让 DocumentsUI 在覆盖场景下偷偷生成 “(1)” 副本。同一时刻只允许一个待处理请求。`MainActivity` 通过同一个 `attachLauncher` 注入 `ActivityResultLauncher`，与 `AndroidFileExportService` 的分享路径并存。
- `AndroidAudioImportService`：SAF 导入 —— `ACTION_OPEN_DOCUMENT` + `*/*`（`EXTRA_MIME_TYPES = ["audio/*","video/*"]`，支持视频文件，仅取音轨），`MediaExtractor` 选音轨、`MediaCodec` 同步解码；支持 16-bit / float / 8-bit 输出，多声道下混 + 线性重采样到 16 kHz 单声道；音轨时长超 3 小时拒绝解码（防 OOM），返回 `PickedAudio(displayName, pcm, durationMs)`。
- `AndroidAudioPlaybackService`：MediaPlayer 播放 `files/recordings/<sessionId>.wav`，`StateFlow<AudioPlaybackState>` 暴露 isPlaying / position / duration；150 ms 位置轮询，支持 pause / resume / seekTo / stop。
- `AppController.importMeeting()` → `beginImport()`：用 `buildSessionLaunch` 复用就绪校验与模型规格；导入 PCM `saveImported` 写成 `<sessionId>.wav`，`orchestrator.start` 后按 25 秒音频窗口喂帧，每窗口后 `orchestrator.syncFrames()`（新增的 `Event.Sync` 背压屏障）等待 ASR 追平；完成后按正常 `stopMeeting()` 落盘并触发订正。`AppUiState.importing/importName/importDurationMs` 驱动会议页「导入转写中」进度。
- `AppController.togglePlayback/seekPlayback/stopPlayback` 驱动历史页回放；`AppUiState.playback` 是 `AudioPlaybackService.state` 的镜像。点击时间码/拖动 Slider 会 seek，正在播放的 segment 高亮。
- **Glass UI**：`ui/theme/Glass.kt` 提供 `LocalGlassBackdrop` / `Modifier.glassSurface` / `GlassPageBackground`；`ReMeetApp` 用 `rememberLayerBackdrop` 记录背景层，`GlassTopAppBar`、`GlassNavigationBar`、`GlassNavigationRail` 从同一 backdrop 采样。`GlassDialog`（确认 / 输入 / 导出选择）、`GlassTextField`、`GlassScrollableTabRow`、`GlassSegmentedTabRow`、`GlassIconButton` 替换对应旧组件；`SectionCard` / `EmptyStateCard` / `SegmentCard` 用 `glassPanel` 玻璃卡片。背景层不包含页面内容，避免自采样循环。

#### 会议记录订正与导出（原有说明）

- **会议命名**：`domain/MeetingNaming.kt` 用 `startedAtMs + PlatformServices.utcOffsetMinutes(startedAtMs)` 生成本地时间标题 `yyyy-MM-dd HH:mm`（修复旧 `formatDateTime` 按 UTC 显示差 8 小时的问题）；`AppController` 在初始化 / `reloadSessions` 时把旧标题（"会议 01"、导入文件名）统一改为日期-时间；`TranscriptExport.fileName` 仅使用该标题（`:` 替换为 `_`，不再追加 session id）作为导出文件名。

- `inference/CorrectionEngine.kt`：`CorrectionEngine` 抽象；`AndroidCorrectionEngine` 复用 `LlamaNative`（`libremeet_mt.so`）加载 Qwen3.8-4B-Distill（qwen35 架构），会议结束后按需加载、独立句柄、串行执行（`AppController.correctionMutex`）。`export/CorrectionPrompt.kt` 采用两步式提示：先输出 `<问题>` 清单核查文字、标点与断句是否合理（含相邻行接续句的句末标点、过长句补断、误断句合并），再在 `<订正>` 中输出等量编号行；`LlamaNative.generate(disableThinking=true)` 在 Qwen3.8 模板的 assistant 起始标记后插入空 `<think></think>` 块（等价 `enable_thinking=false`），避免思考链耗尽 `maxTokens` 后清洗为空。输出清洗只从 `<订正>` 块取最终稿；`export/CorrectionAlign.validate` 校验每个原始编号和 `[时间]` 是否完整一致（`align` 仅保留作纯文本兜底），不完整时用 `<问题>` 初审意见做一次导向重试，仍不合格则按失败处理并保留原文。应用启动时会把上次进程中断遗留的 `CorrectionState.RUNNING` 恢复为可重试的 `FAILED`。
- **保存替换原文**：历史详情页在存在订正稿时提供 `AppActions.applyCorrectionToTranscript`。二次确认后把每段 `TranscriptSegment.correctedText` 写入 `text`（各段保持 `sequence` 顺序）并 `sessionStore.save` 到 `sessions.json`，之后重启仍为订正后的正文；原 ASR 原文不再保留。只是执行订正时，结果仍只写 `correctedText`，UI 以「订正：…」对照显示，两者是不同层级。
- `model/ModelCatalog.CORRECTION_QWEN38_4B_Q4_K_M`：订正模型目录项，下载/校验/侧载复用现有 `ModelStore`；`MemoryPolicy.canRunCorrection` 判断内存是否足够。
- `export/TranscriptExport.kt`：纯 Kotlin 的 SRT / WebVTT / TXT 生成，时间轴相对会议开始，默认使用订正文本，可选含译文。
- `AndroidWavRecordingStore`：采集帧回调同步落盘 16 kHz/mono/PCM16 WAV（`.part` → `finish()` 回填 44 字节头 → 正式文件），设置页可关闭。
- `AndroidFileExportService`：导出到 `getExternalFilesDir/exports`，经 FileProvider（`${applicationId}.fileprovider`，`res/xml/file_paths.xml`）发起 ACTION_SEND 分享。

### 3.6 UI 状态与动作（`domain/AppContract.kt`）

```kotlin
enum class AppScreen { MEETING, HISTORY, SETTINGS, MODELS }

data class AppUiState(
    val screen: AppScreen = AppScreen.MEETING,
    val meeting: MeetingUiState = MeetingUiState(),
    val sessions: List<MeetingSession> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val models: Map<String, ModelInstallState> = emptyMap(),
    val deviceProfile: DeviceProfile = DeviceProfile(totalRamMb = 0, availRamMb = 0),
    val readiness: ModelReadiness = ModelReadiness(),
    val selectedSessionId: String? = null,
    val nativeInfo: NativeLibraryInfo = NativeLibraryInfo(true, true, "", ""),
    val memoryPressure: MemoryPressureLevel = MemoryPressureLevel.NONE,
    val toast: String? = null,
    val initializing: Boolean = true,
)

interface AppActions {
    // 导航
    fun navigate(screen: AppScreen); fun openSession(sessionId: String); fun closeSessionDetail()
    // 会议
    fun startMeeting(title: String? = null); fun pauseMeeting(); fun resumeMeeting(); fun stopMeeting()
    fun toggleTranslation(enabled: Boolean); fun setTargetLanguage(code: String); fun requestTranslateNow()
    // 设置
    fun updateThreadMode(mode: ThreadMode); fun updateThemeMode(mode: ThemeMode)
    fun updateAsrQuantization(quantization: String); fun updateTranslationPreference(preference: TranslationModelPreference)
    fun updateAudioInput(input: AudioInputPreference); fun updateAutoTranslateOnSilence(enabled: Boolean)
    fun updateAutoTranslationWindow(enabled: Boolean)
    // 模型管理
    fun refreshModels(); fun downloadModel(modelId: String); fun cancelDownload(modelId: String)
    fun verifyModel(modelId: String); fun deleteModel(modelId: String); fun importModel(modelId: String, sourcePath: String)
    // 历史 / 消息
    fun deleteSession(sessionId: String); fun dismissMessage()
}

@Composable
fun ReMeetApp(state: AppUiState, actions: AppActions, modifier: Modifier = Modifier)
```

`MeetingUiState` 携带 `phase / statusMessage / segments / translationTarget / translationEnabled / isRecording / audioLevel / partialText / errorMessage / engineMode / memoryWarning`，是 UI 展示会话状态的唯一数据源。

### 3.7 就绪判定（`AppController.recomputeReadiness`）

```text
asr  = MemoryPolicy.recommendedAsrModel(profile, settings.asrQuantization)
mt   = MemoryPolicy.recommendedTranslationModel(profile, settings.translationPreference)
asrInstalled = modelStore.installedPath(asr) != null
mtInstalled  = modelStore.installedPath(mt)  != null
canCoReside  = MemoryPolicy.canCoReside(profile, mt)
engineMode   = !mtInstalled ? ASR_ONLY : (canCoReside ? CO_RESIDENT : SWITCHING)

readyForMeeting   = asrInstalled && nativeInfo.asrAvailable          // 硬门槛：否则停在 MODEL_NOT_READY
translationReady  = mtInstalled  && nativeInfo.mtAvailable
```

- ASR 未就绪：会议页不进入采集，显示「模型未就绪」引导与模型管理入口；
- MT 未就绪但 ASR 就绪：允许「仅转写」（`EngineMode.ASR_ONLY`），翻译开关无效；
- 任一引擎的 `.so` 缺失时 `NativeLibraryInfo` 报告不可用，对应 readiness 为假。

---

## 4. 会话编排状态机

### 4.1 阶段定义（`SessionPhase`）

| 阶段 | 含义 | 录音 | UI 表现 |
|---|---|---|---|
| `MODEL_NOT_READY` | 模型未安装 / `.so` 不可用 / 校验失败 | 否 | 显示模型下载 / 校验入口，不进入会议 |
| `IDLE` | 空闲，模型已就绪，可开始会议 | 否 | 「开始会议」按钮 |
| `LOADING_ASR` | 正在加载 ASR（首次加载 / 恢复后重载） | 可先起采集入缓冲 | 状态胶囊「加载模型…」 |
| `LISTENING` | ASR 常驻，采集 + 分块，等待音频块 | 是 | 红色录音状态胶囊 + 计时 |
| `TRANSCRIBING` | 有音频块正在 ASR 推理（仍在采集） | 是 | 同上，可显示「转写中」 |
| `TRANSLATION_WINDOW` | 手机端切换：ASR 已释放 → 加载 MT → 批量翻译（PCM 持续缓冲） | 是（缓冲） | 蓝色「翻译中」胶囊、当前 segment 高亮、提示「录音继续，不丢句」 |
| `RECOVERING_ASR` | MT 已释放，正在重新加载 ASR | 是（缓冲） | 「恢复转写…」 |
| `PAUSED` | 用户暂停：停止采集 / 停止派发块，保留会话与内存缓冲 | 否 | 「已暂停」+ 继续按钮 |
| `ERROR` | 引擎加载 / 推理 / 状态异常 | 否 | 错误消息 + 重试 / 结束 |

### 4.2 状态图

```mermaid
stateDiagram-v2
    [*] --> MODEL_NOT_READY: 启动时 ASR 未安装 / .so 不可用
    [*] --> IDLE: 启动时 ASR 已就绪

    MODEL_NOT_READY --> IDLE: 模型安装 + 校验通过
    IDLE --> MODEL_NOT_READY: 模型被删除 / 重新判定未就绪

    IDLE --> LOADING_ASR: start(session)
    LOADING_ASR --> LISTENING: AsrEngine.load 成功 → 采集回调接通
    LOADING_ASR --> ERROR: 加载失败

    LISTENING --> TRANSCRIBING: SpeechChunker 产出音频块
    TRANSCRIBING --> LISTENING: 音频块转写完成，追加 Segment
    LISTENING --> TRANSCRIBING: 下一块就绪（队列）

    LISTENING --> TRANSLATION_WINDOW: 翻译触发（切换模式）
    TRANSCRIBING --> TRANSLATION_WINDOW: 在途块完成后，按触发策略进入
    TRANSLATION_WINDOW --> RECOVERING_ASR: 批量翻译完成，MT 已释放
    RECOVERING_ASR --> LISTENING: ASR 重载成功，补转写缓冲音频

    LISTENING --> PAUSED: pause()
    TRANSCRIBING --> PAUSED: 当前块完成（或取消）后暂停
    TRANSLATION_WINDOW --> PAUSED: 窗口完成后暂停
    PAUSED --> LISTENING: resume()
    PAUSED --> IDLE: stop()

    LISTENING --> IDLE: stop() 刷出并保存
    TRANSCRIBING --> IDLE: stop() 后完成 flush
    TRANSLATION_WINDOW --> IDLE: stop() 后释放并保存
    RECOVERING_ASR --> IDLE: stop()
    RECOVERING_ASR --> ERROR: ASR 重载失败

    LISTENING --> ERROR: 引擎异常
    TRANSCRIBING --> ERROR: 转写异常（不可恢复）
    TRANSLATION_WINDOW --> ERROR: MT 加载 / 翻译异常且恢复失败
    ERROR --> IDLE: 确认 / 释放资源
    ERROR --> MODEL_NOT_READY: 原因属于模型缺失 / 校验失败
```

> 判定说明：翻译进行中不设独立阶段，仍归入 `TRANSLATION_WINDOW`（常驻模式下则保持在 `LISTENING` / `TRANSCRIBING`）。`TRANSCRIBING` / `TRANSLATION_WINDOW` / `RECOVERING_ASR` 到 `PAUSED` 的迁移用于「暂停请求落在窗口内」的边界：实现先完成当前原子步骤（在途 native 调用返回、必要的释放）再落 `PAUSED`，因此上图中未单列这三条边。

### 4.3 迁移规则

| 从 | 到 | 触发 | 动作 / 副作用 |
|---|---|---|---|
| `IDLE` | `LOADING_ASR` | `AppActions.startMeeting(title)`；仅当 `readiness.readyForMeeting` | 创建 `MeetingSession`（`status = ACTIVE`）、计算 ASR / MT `ModelSpec`、清空待翻译队列、`ensureAsrLoaded` |
| `LOADING_ASR` | `LISTENING` | `AsrEngine.load` 返回 | `audioCapture.start(input, ::onAudioFrame)`；状态消息「聆听中」 |
| `LISTENING` | `TRANSCRIBING` | `SpeechChunker.accept/flush` 产出 `AudioChunk` | 入后台串行队列，`transcribeChunk(pcm, 16000)` |
| `TRANSCRIBING` | `LISTENING` | ASR 返回 `AsrResult(text != "")` | 追加 `TranscriptSegment`（`sequence` 递增、`language = detectedLanguage`、`translationState = NONE`）；文本进入待翻译累积；释放该块 PCM |
| `LISTENING` / `TRANSCRIBING` | `TRANSLATION_WINDOW` | 见 §7.2 任一触发条件，且 `EngineMode == SWITCHING` | 先等待在途块完成；停止派发新块 → 缓冲后续 PCM；`ensureMtLoaded` → 逐句 `translate` 并回填 |
| `TRANSLATION_WINDOW` | `RECOVERING_ASR` | 待翻译队列清空（或可重试失败）且 MT 已释放 | 释放 MT 权重与 KV cache |
| `RECOVERING_ASR` | `LISTENING` | ASR 重载完成 | 取出缓冲 PCM → 重新按 VAD 切块并排队补转写（不丢句）；再恢复实时帧派发 |
| `LISTENING` / `TRANSCRIBING` | `IDLE` | `stop()` | `audioCapture.stop()` → `SpeechChunker.flush(SESSION_END)` → 最后一两块转写完成 → `session.endedAtMs = clock()` → `sessionStore.save` → `releaseAsr()` |
| 任意活跃阶段 | `PAUSED` | `pause()` | 停止采集（`audioCapture.stop()`），保留 ASR 加载态与未翻译文本；`resume()` 重新 `start` 回到 `LISTENING` |
| 任意 | `ERROR` | 引擎抛 `InferenceException` / native 错误 / 模型文件丢失 | 停止采集，`statusMessage` / `errorMessage` 更新；尽量保存已得 segments |
| `ERROR` | `IDLE` | 用户确认 / `stop()` / 重新检查就绪 | `releaseAll()`，重新 `recomputeReadiness` |

补充约定：

- **常驻模式（`CO_RESIDENT`）**：不进入 `TRANSLATION_WINDOW`。`LISTENING` / `TRANSCRIBING` 期间翻译任务在独立调度上异步执行（ASR 不暂停），翻译结果仍回填到对应 segment；
- **仅转写（`ASR_ONLY`）**：`translationEnabled` 被忽略，不加载 MT；
- **内存压力**（§4.4）：`onMemoryPressure` 不改变用户可见的「录音」语义，但可能放弃当前翻译窗口或关闭自动翻译，并通过 `memoryWarning` 提示用户。

### 4.4 内存压力与 `onTrimMemory`

`MainActivity.onTrimMemory(level)` 映射为 `MemoryPressureLevel`（`MainActivity.kt`）：

| `ComponentCallbacks2` 常量 | `MemoryPressureLevel` |
|---|---|
| `TRIM_MEMORY_RUNNING_MODERATE` | `MODERATE` |
| `TRIM_MEMORY_RUNNING_LOW` / `RUNNING_CRITICAL` / `COMPLETE` | `CRITICAL` |
| `TRIM_MEMORY_UI_HIDDEN` / `BACKGROUND` | `BACKGROUND` |
| 其它 | `NONE`（不上报） |

`AppController.onMemoryPressure(level)` → `MeetingOrchestrator.onMemoryPressure(level)`：

| 级别 | 编排器策略 |
|---|---|
| `MODERATE` | 同步释放已加载但空闲的翻译引擎（常驻模式下 `releaseMt()`）；暂停**自动**翻译触发并设置 `memoryWarning` |
| `BACKGROUND` | 释放翻译引擎；只保留 ASR 常驻以维持转写；停止自动翻译 |
| `CRITICAL` | 放弃当前翻译窗口（优先保证 ASR 可重载与数据保存）；释放 MT；必要时在完成落盘后释放 ASR；提示用户 |

`memoryWarning` 随 `MeetingUiState` 下发到 UI，翻译自动触发关闭后用户仍可手动重试（再次进入窗口）；压力回到正常（`NONE` 或下一次 `recomputeReadiness`）后恢复自动策略。

---

## 5. 手机端模型切换协议

切换模式（`EngineMode.SWITCHING`）适用于 `!canCoReside` 的设备（绝大多数手机）。目标：**任何时刻驻留的模型权重不超过一个**，同时保证翻译窗口期间音频不丢、状态确定可恢复。

### 5.1 时序（对应 `ModelLifecycleManager.withTranslationWindow`）

```text
UI / AppController   MeetingOrchestrator            ASR 引擎              MT 引擎              PCM 缓冲
      │                     │                          │                     │                     │
      │  触发翻译(§7.2)     │                          │                     │                     │
      │────────────────────►│                          │                     │                     │
      │                     │ 0. 互斥进入切换临界区    │                     │                     │
      │                     │ 1. 停止派发新块；等待在途转写完成                 │                     │
      │                     │   ─────────────────────► │ transcribeChunk 返回 │                     │
      │                     │ 2. 采集线程继续：后续帧写入 PCM 缓冲 ───────────────────────────────────►│
      │                     │ 3. asrEngine.release()   │                     │                     │
      │                     │─────────────────────────►│ free 权重/KV/句柄    │                     │
      │                     │◄─────────────────────────│ isLoaded = false    │                     │
      │                     │ 4. translationEngine.load(mtSpec)（权重 4.79 GiB，mmap）               │
      │                     │────────────────────────────────────────────────►│ load GGUF        │
      │                     │◄────────────────────────────────────────────────│ isLoaded = true  │
      │                     │ 5. 批量翻译：translate(text, targetLang)，逐句写回 Segment.translation │
      │                     │────────────────────────────────────────────────►│ generate(prompt) │
      │                     │◄────────────────────────────────────────────────│ 译文              │
      │                     │    translationEngine.release() → isLoaded = false│                     │
      │                     │ 6. asrEngine.load(asrSpec)                        │                     │
      │                     │─────────────────────────►│ load GGUF            │                     │
      │                     │◄─────────────────────────│ isLoaded = true      │                     │
      │                     │ 7. 取回 PCM 缓冲 → 补交 SpeechChunker 切块 → 转写队列（在途优先）      │
      │◄────────────────────│ 状态回到 LISTENING；译文/原文已更新              │                     │
```

`Development.md §4.4` 的 5 步协议与本实现的对应关系：

| 文档步骤 | 本实现 |
|---|---|
| 1. 停止新请求 | 编排器停止向 ASR 派发新块；采集回调只做 `SpeechChunker` 之外的最轻量处理：窗口内帧直接追加到 PCM 缓冲 |
| 2. 等待进行中回调结束 | `ModelLifecycleManager` 的临界区与 ASR 队列串行：等待在途 `transcribeChunk` 返回后才 `release()` |
| 3. 释放 ASR | 先 `asrEngine.release()`，`isLoaded == false` 后才允许下一步 |
| 4. 加载 Hy-MT3 并批量翻译，流式返回译文 | `translationEngine.load(mtSpec)` → 逐句 `translate`，每完成一句立即回填 `Segment.translation` 并更新 UI |
| 5. 释放翻译引擎，重新加载 ASR | `translationEngine.release()` → `asrEngine.load(asrSpec)` → 补转写缓冲 PCM |

### 5.2 不丢句的保证

- 翻译窗口开始时刻记为 `windowStartMs`；窗口内 `onAudioFrame` 不进入 ASR，而是把 `ShortArray` 追加到有界 PCM 缓冲（切片数组引用，避免逐帧拷贝；上限按内存预算设定，超出时丢弃最旧帧并在 `memoryWarning` 提示）；
- `RECOVERING_ASR` 完成后，缓冲帧按时间顺序重新喂给 `SpeechChunker.accept`（或 `flush(MANUAL)` 后重切），产出的块进入同一 ASR 队列，转写结果的 `sequence` 继续递增、`startMs / endMs` 以窗口起点为基准；
- 窗口期间 UI 仅显示「翻译中 / 正在切换模型」，不会把 `TRANSLATION_WINDOW` 当作错误；`isRecording` 保持为真。

### 5.3 失败与恢复矩阵

| 失败点 | 处理 | 结果状态 |
|---|---|---|
| `asrEngine.release()` 异常 | 视为 ASR 已不可用；继续尝试加载 MT（不重复释放） | 后续按窗口流程走，重载阶段重新 `load` |
| `translationEngine.load(mtSpec)` 失败 | `finally` 中跳过 MT 释放（未加载）；不重新加载 ASR 之前必须保证 ASR 未占用 → 直接 `ensureAsrLoaded`；待翻译队列保留为 `PENDING`，状态消息提示；可重试 | `LISTENING`（ASR 恢复）或 `ERROR`（ASR 也无法恢复） |
| `translate()` 单句失败 / 超时 | 该句 `translationState = FAILED`，继续其余句子；窗口结束后不自动重试 | `LISTENING`，`memoryWarning` / toast 提示 |
| `translate()` 全部失败（模型不可用） | 释放 MT，放弃本次窗口 | 回到 `LISTENING`，`ERROR` 仅在 ASR 重载也失败时置位 |
| 协程取消（`stop()` / 作用域取消） | `withTranslationWindow` 的 `finally` 保证 `releaseMt()` 并尽力 `ensureAsrLoaded`；取消继续向上传播 | 由编排器 `stop()` 完成收尾并保存会话 |
| `asrEngine.load(asrSpec)` 重载失败 | 重试一次；仍失败则置 `ERROR` 并保留已缓冲 PCM 供用户重试 | `ERROR` |
| 窗口期间 `onMemoryPressure(CRITICAL)` | 中止当前翻译批次（已完成句保留），立即 `releaseMt()` 并重载 ASR；关闭自动翻译 | `RECOVERING_ASR` → `LISTENING`，`memoryWarning` 提示 |
| 用户窗口内 `pause()` | 立刻 `audioCapture.stop()`，中止未开始的翻译句；完成资源释放后落 `PAUSED` | resume 时若 ASR 未加载则走 `LOADING_ASR` |

关键次序：**失败路径上永远先释放 MT，再恢复 ASR**；任何路径都不得让 ASR 与 7B MT 同时保持 `isLoaded == true`（切换模式）。切换耗时预算 ≤ 3–5 s（设计目标），其中 MT 加载占主要部分。

---

## 6. 平板双模型常驻判定

### 6.1 判定公式（`MemoryPolicy.canCoReside`）

```kotlin
const val APP_BASELINE_MB = 500
const val DUAL_RESIDENT_TOTAL_RAM_MB = 12288

fun dualResidentRequiredAvailMb(mt: ModelDescriptor): Int =
    ((mt.sizeBytes / (1024 * 1024)) * 1.6f).toInt() + APP_BASELINE_MB

fun canCoReside(profile: DeviceProfile, mt: ModelDescriptor): Boolean =
    profile.totalRamMb >= DUAL_RESIDENT_TOTAL_RAM_MB &&
        profile.availRamMb >= dualResidentRequiredAvailMb(mt)
```

即：

```text
常驻条件： totalRam ≥ 12288 MB（12 GB）
      且   availRam ≥ floor(MT.sizeBytes / 1 MiB × 1.6) + 500 MB
```

`DeviceProfile` 由 `AndroidDeviceProfileProvider.snapshot()` 提供：`totalRamMb`（`ActivityManager.MemoryInfo.totalMem`）、`availRamMb`（`availMem`）、`isLowRamDevice`、`cpuCount`、`performanceCores`（`/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq` 或 `topology/core_id` 推导性能核，不可得时保守取一半）、`androidSdk`。`availRamMb` 为**快照值**：native 分配器缓存与文件页回收存在延迟，判定只代表「此刻有足够余量启动常驻」，不代表持续承诺；真正的问题由 `onTrimMemory` 兜底。

### 6.2 代入数值

| MT 模型 | `sizeBytes` | `sizeBytes / MiB` | × 1.6 | + 500 | 所需 `availRam` |
|---|---|---|---|---|---|
| Hy-MT3-7B Q4_K_M | 5,145,531,232 | 4,907 | 7,851 | +500 | **≈ 8,351 MB（8.2 GiB）** |
| Hy-MT3-1.8B Q4_K_M | 1,348,432,160 | 1,286 | 2,057 | +500 | ≈ 2,557 MB |
| Hy-MT3-1.8B Q8_0 | 1,908,528,448 | 1,820 | 2,912 | +500 | ≈ 3,412 MB |

7B 常驻只在 12 GB / 16 GB 平板上有意义：还需 `totalRam ≥ 12 GB`，且启动时可用内存至少约 8.2 GB。

### 6.3 两种模式的差异

| 维度 | 切换模式 `SWITCHING` | 常驻模式 `CO_RESIDENT` |
|---|---|---|
| 触发条件 | `!canCoReside`（手机默认） | `canCoReside == true`（12 GB+ 平板且余量足） |
| 启动加载 | 只加载 ASR；MT 在翻译窗口按需加载 | 首次翻译触发时加载 MT 并保持常驻（或启动后首窗口预加载），ASR 不释放 |
| 翻译触发 | 进入 `TRANSLATION_WINDOW`，ASR 暂停、PCM 缓冲 | ASR 不暂停，`TranslationTriggerPolicy` 触发后异步翻译 |
| 单句延迟 | 以窗口为单位（切换 ≤ 3–5 s + 批量推理） | 句子完成后立即可译（≤ 3–6 s 目标） |
| 内存峰值 | 单模型 + 应用基线（7B 窗口 ~5.0–5.5 GB，见 §8） | 双模型同时驻留（7B + ASR ≈ 6.9 GB 模型占用 + 系统） |
| 降级 | 内存压力释放 MT | `onMemoryPressure` ≥ `MODERATE` 时 `releaseMt()`，此后本次会话按切换 / 仅 ASR 处理；`availRam` 恢复且用户重新开启翻译时再加载 |

`MemoryPolicy.recommendedTranslationModel(profile, preference)` 决定用哪个 MT 文件：

| `translationPreference` | `totalRam < 7168 MB` | `totalRam ≥ 7168 MB` |
|---|---|---|
| `AUTO`（默认） | Hy-MT3-1.8B Q4_K_M | Hy-MT3-7B Q4_K_M |
| `MT_7B` | 自动回退 1.8B Q4_K_M（不冒险） | Hy-MT3-7B Q4_K_M |
| `MT_1_8B` | Hy-MT3-1.8B Q4_K_M | Hy-MT3-1.8B Q4_K_M |

ASR 量化推荐（`recommendedAsrModel`）：`totalRam ≥ 10 GB → Q6_K`；`≥ 7 GB → Q5_K_M`；否则 `Q4_K_M`；若用户显式选择的量化其 `minRamMb > totalRamMb`，则回退到推荐档。

---

## 7. VAD 分块与翻译触发策略

### 7.1 分块（`SpeechChunker` + `VadConfig`）

输入为 20 ms 帧（16 kHz 单声道 320 samples，PCM16）。每帧计算 RMS 能量并换算为 dBFS（`20*log10(rms/32768)`，静音帧视作极小值），与 `energyThresholdDb = -42f` 比较得到 speech / silence 标签，随后按下列参数维护状态机：

| 参数 | 默认值 | 作用 |
|---|---|---|
| `frameMs` | 20 ms（320 samples） | 帧粒度；`SampleRate = 16000` |
| `energyThresholdDb` | −42 dBFS | 语音 / 静音判定阈值 |
| `silenceCutMs` | 700 ms | 连续静音达到该时长 → 在自然停顿处切块，`ChunkReason.SILENCE` |
| `maxChunkMs` | 25 000 ms | 连续语音达到该时长仍未出现静音 → 强制切块，`ChunkReason.MAX_LENGTH` |
| `overlapMs` | 250 ms | 新块开头回带上一块末尾 250 ms 音频，缓解边界截断丢词 |
| `minSpeechMs` | 300 ms | 块内有效语音不足 300 ms 视为噪声丢弃 |
| `longSilenceMs` | 3 000 ms | 连续静音达到该阈值时记录静音时长，写入随后（或 `flush` 产出）的 `AudioChunk.precedingSilenceMs`，用于触发翻译窗口 |

处理流程：

```text
accept(frame):
  speech = db(energy(frame)) >= energyThresholdDb
  if speech:
      if !inSpeech: 开始新语音段（记录 startMs）
      speechMs += 20; 追加到当前块
      silenceMs = 0
  else:
      if inSpeech: 追加当前块（静音尾巴保留至 silenceCutMs 内）
      silenceMs += 20
      if inSpeech && silenceMs >= silenceCutMs: 结束当前语音段 → 产出 SILENCE 块
  if inSpeech && 当前段时长 >= maxChunkMs: 强制结束 → 产出 MAX_LENGTH 块
  长静音计时：静音总时长 >= longSilenceMs 时标记，作为后一块的 precedingSilenceMs

产出块时:
  - 若段内有效语音 < minSpeechMs → 丢弃（返回空列表），但保留长静音标记
  - 否则拼接 PCM（新块 = 上一块末尾 overlapMs + 本段语音 + 尾部静音），
    计算 startMs / endMs（以会话开始为 0 的单调毫秒），reason 与 precedingSilenceMs 一并写入 AudioChunk

flush(reason):   // MANUAL（手动切块 / 翻译当前段落前）或 SESSION_END（结束会议）
  若当前有在途语音段：立即结束并产出（reason = 参数），否则返回 null
reset(): 清空所有累计状态（新一轮会议）
```

设计要点：

- **不是流式 ASR**：Qwen3-ASR 在 transcribe.cpp 中不提供流式解码，句段延迟 = 停顿触发（700 ms）+ 块推理（≤ 5–8 s 目标）；连续讲话最坏 25 s 切块一次；
- **块级 final**：每块只产出一次 `AsrResult`（`isFinal = true`），UI 增量追加，不做「部分结果覆盖」，避免闪烁；
- **语言切换**：相邻块语言不同或时间不连续时不合并，各自保留独立 segment 与语言标签（中英混讲场景）。

### 7.2 翻译触发（`TranslationTriggerPolicy`）

```kotlin
class TranslationTriggerPolicy(val maxAccumulatedChars: Int = 100) {
    fun isSentenceEnd(text: String): Boolean                 // 末尾命中 。！？.!?（忽略尾部空白/引号括号）
    fun shouldTranslateAfterChunk(text: String): Boolean     // isSentenceEnd || 去空白长度 >= maxAccumulatedChars
}
```

编排器维护「待翻译累积文本」`pendingText`（由已产出、尚未翻译的 segment 文本拼接）。触发来源：

| 触发 | 判定 | 来源 |
|---|---|---|
| 句末标点 | `isSentenceEnd(text)` 为真（`。！？.!?`） | 每追加一个 segment 后调用 `shouldTranslateAfterChunk` |
| 字符阈值 | 累积长度（累计字符）≥ `maxAccumulatedChars = 100` | 同上 |
| 长静音窗口 | 音频块 `precedingSilenceMs ≥ longSilenceMs (3000 ms)`，且 `autoTranslateOnSilence`（设置项）开启 | 块元数据 |
| 手动 | 用户点击「翻译当前段落」→ `AppActions.requestTranslateNow()` → `MeetingOrchestratorApi.requestTranslateNow()` | UI 控制栏 |

触发后：

1. 若 `translationEnabled == false` 或 `EngineMode == ASR_ONLY` → 忽略；
2. `SWITCHING`：若当前不在 `TRANSLATION_WINDOW`，先排队等待在途转写完成后进入窗口（同一窗口内合并所有触发，不透支多次切换）；
3. `CO_RESIDENT`：直接 `ensureMtLoaded` 并异步逐句翻译；若 MT 尚未加载则先加载一次（不释放 ASR）；
4. 翻译文本构造：**逐句调用** `translate(segment.text, targetLang)`（提示词模板见 §3.1；`targetLang` 取 `SupportedLanguages.promptName`）；批量含义是「窗口内一次性处理所有待翻译句」，而非把多句拼成一个输入，便于逐句回填与失败隔离；
5. 状态迁移：`TranslationState.NONE → PENDING`（入队）→ `TRANSLATING`（调用中）→ `DONE`（写入 `translation` 与 `targetLanguage`）或 `FAILED`；
6. 窗口内新产生的转写（来自缓冲补转写）若再次满足触发条件，合并进本次待翻译队列或留待下一窗口；窗口结束条件为队列清空。

`AppSettings` 中 `autoTranslateOnSilence` 控制长静音触发，`autoTranslationWindow` 控制是否允许自动进入翻译窗口（关闭后只能手动触发）。

---

## 8. 内存预算

数据来自 `Development.md §9`（6 GB 手机，经验值 / 估算，单位 GB，十进制）。实机的 `availMem` 与 native 分配器行为需校准。

| 项目 | 估算 | 说明 |
|---|---|---|
| ASR Q4_K_M 权重（mmap 常驻） | ~1.2 GB | 1.23 GiB；mmap 映射文件页，可被内核回收后重新缺页 |
| ASR KV cache + 推理临时内存 | ~0.2–0.4 GB | `nCtx = 2048`，单块 25 s 音频足够 |
| 应用基线（Compose UI、音频缓冲等） | ~0.2–0.3 GB | `APP_BASELINE_MB = 500` 用于常驻判定时留出 2× 余量 |
| 系统 / 其他进程 | ~1.5–2 GB | 不归本应用控制 |
| **ASR 运行期合计** | **~3.2–3.8 GB** | 处于 6 GB 设备安全区，余量 ~2.2–2.8 GB |
| MT 权重（7B Q4_K_M，释放 ASR 后加载） | ~4.6–4.8 GB | 5.15 GB（4.79 GiB）；mmap 加载 |
| KV cache + 推理临时内存（MT） | ~0.2–0.5 GB | `nCtx = 2048`、`flashAttn = true` 压缩占用 |
| 应用基线（不含 ASR） | ~0.2–0.3 GB | |
| **MT-7B 运行期合计（ASR 已释放）** | **~5.0–5.5 GB** | 仅计应用 + 模型占用；6 GB 设备叠加系统 / 其他（~1.5–2 GB）后处于**边缘可行**，依赖内核页回收，8 GB 起稳定 |

按设备档位的行为汇总（`MemoryPolicy`）：

| 总内存 | 默认 MT（AUTO） | 部署形态 | 预期 |
|---|---|---|---|
| < 6 GB（如 4 GB） | Hy-MT3-1.8B Q4_K_M（1.26 GiB） | `SWITCHING`（1.8B 窗口仅 ~2 GB 级）或仅 ASR | 1.8B 运行期约 3.4–3.9 GB（含系统），宽松；4 GB 设备为边缘，`LOW_RAM_TOTAL_MB = 4096` |
| 6 GB（< 7 GB） | Hy-MT3-1.8B Q4_K_M | `SWITCHING` / 仅 ASR | 稳定；用户可手动切 7B 但处于边缘 |
| 8 GB | Hy-MT3-7B Q4_K_M | `SWITCHING` | 稳定（7B 窗口 5.0–5.5 GB + 系统 ~1.5–2 GB） |
| 12 GB 平板 | Hy-MT3-7B Q4_K_M | `CO_RESIDENT`（若启动 `availRam ≥ 8,351 MB`，否则 `SWITCHING`） | 双常驻，延迟最低 |

延迟目标（设计目标，4 线程，需真机校准）：ASR 30 s 块 ≤ 5–8 s；MT 单句（50–100 token 输出）≤ 3–6 s；切换开销 ≤ 3–5 s。

线程档位（`MemoryPolicy.threadCount`）：

| `ThreadMode` | 线程数 | 场景 |
|---|---|---|
| `POWER_SAVER` | `min(2, cpuCount)` | 低电量 / 后台 |
| `BALANCED`（默认） | `clamp(performanceCores, 2, 4) ∩ cpuCount`（即 `min(4, max(2, perf))`，不超过 CPU 总数） | 正常会议 |
| `PERFORMANCE` | `min(6, max(4, perf))`，不超过 CPU 总数 | 平板 / 充电中 |

---

## 9. 模型管理与校验

### 9.1 模型目录（`ModelCatalog`）

| id | 家族 | 文件名 | 量化 | `sizeBytes` | `sha256`（前 12 位） | `minRamMb` | `estimatedRamMb` |
|---|---|---|---|---|---|---|---|
| `asr-qwen3-1.7b-q4_k_m` | ASR | `Qwen3-ASR-1.7B-Q4_K_M.gguf` | Q4_K_M | 1,319,830,496 | `b7afe3674f65` | 4096 | 1500 |
| `asr-qwen3-1.7b-q5_k_m` | ASR | `Qwen3-ASR-1.7B-Q5_K_M.gguf` | Q5_K_M | 1,517,290,464 | `034c557fe92f` | 6144 | 1900 |
| `asr-qwen3-1.7b-q6_k` | ASR | `Qwen3-ASR-1.7B-Q6_K.gguf` | Q6_K | 1,692,554,208 | `c75a961b7134` | 8192 | 2200 |
| `asr-qwen3-1.7b-q8_0` | ASR | `Qwen3-ASR-1.7B-Q8_0.gguf` | Q8_0 | 2,185,030,624 | `9a0d81792dfe` | 10240 | 2900 |
| `mt-hy-mt3-7b-q4_k_m` | MT | `Hy-MT3-7B-Q4_K_M.gguf` | Q4_K_M | 5,145,531,232 | `e08a5098918c` | 8192 | 5600 |
| `mt-hy-mt3-1.8b-q4_k_m` | MT | `Hy-MT3-1.8B-Q4_K_M.gguf` | Q4_K_M | 1,348,432,160 | `bae6e5911036` | 4096 | 2000 |
| `mt-hy-mt3-1.8b-q8_0` | MT | `Hy-MT3-1.8B-Q8_0.gguf` | Q8_0 | 1,908,528,448 | `03e246991a57` | 6144 | 2500 |

每个条目含 `downloadUrl`（HuggingFace 主源）与 `mirrorUrl`（`hf-mirror.com` 镜像）。完整 SHA-256 见 `ModelStoreContract.kt`。

### 9.2 状态机（`ModelInstallState`）

```mermaid
stateDiagram-v2
    [*] --> NotInstalled: 文件不存在 / 大小不符
    NotInstalled --> Downloading: download(model)
    Downloading --> Verifying: 下载完成（.part 大小 == sizeBytes）
    Downloading --> NotInstalled: cancelDownload()（保留 .part 以便续传）
    Downloading --> Failed: 网络 / IO 错误（保留 .part，可续传）
    Verifying --> Installed: SHA-256 匹配 → .part 原子 rename 为 .gguf
    Verifying --> Failed: SHA-256 不匹配 → 删除 .part
    Failed --> Downloading: 重试 download()
    Installed --> Verifying: verify(model)
    Verifying --> Installed: 校验通过
    Verifying --> Failed: 校验失败（提示损坏）
    Installed --> NotInstalled: delete(model)
    NotInstalled --> Installed: refresh() 发现外部侧载文件（文件名 + 字节数匹配）
    NotInstalled --> Installed: importFromPath(model, sourcePath) 校验通过
```

### 9.3 下载：镜像优先 + Range 断点续传（`AndroidModelStore.downloadLocked`）

1. **已安装快速返回**：`findInstalledFile(model)` 命中内部或外部目录中 `length == sizeBytes` 的文件 → 直接 `Installed`；
2. **候选 URL 顺序**：先 `mirrorUrl`（hf-mirror.com），失败再 `downloadUrl`（HuggingFace 主源）；逐个尝试，全部失败才置 `Failed`；
3. **`.part` 就地续传**：目标临时文件为 `filesDir/models/<fileName>.part`；已存在则以其当前长度 `N` 作为起点，请求头 `Range: bytes=N-`；服务器返回 `206 Partial Content` 时追加写；若返回 `200`（忽略 Range）则截断 `.part` 从头写。禁用 gzip（避免 Range 偏移失真），手动跟随重定向；
4. **进度上报**：`ModelInstallState.Downloading(bytesDownloaded, totalBytes, bytesPerSecond)` 持续写入 `StateFlow`；
5. **校验**：下载完成后 `.part.length == sizeBytes` 才进入 `Verifying`；流式读取 `.part` 计算 SHA-256（每约 5% 更新 `Verifying(progress)`）；不匹配则删除 `.part` 并置 `Failed("SHA-256 校验失败，请重新下载")`；
6. **原子暴露**：校验通过后才 `renameTo(<fileName>.gguf)`（失败退化为复制后删除 `.part`），并确认最终文件大小一致，随后 `Installed`。**任何 `.part`、`Verifying` 或 `Failed` 状态的文件都不会被 `installedPath()` 返回给推理层**；
7. **取消**：`cancelDownload(model)` 取消协程任务，保留 `.part` 以便下次续传，状态回落为 `NotInstalled`（若已有正式文件则为 `Installed`）。

### 9.4 侧载与导入

| 路径 | 行为 |
|---|---|
| 外部侧载目录 `getExternalFilesDir(null)/models`（`adb push` 到 `/sdcard/Android/data/cn.helilab.remeet/files/models/`） | `refresh()` 按「文件名 + 字节数」识别为 `Installed`；`installedPath()` 在内部目录无匹配时返回该外部路径（`filesDir/models` 优先）。可随后 `verify` 重算指纹，或 `import` 复制进内部目录 |
| 应用内导入 `importFromPath(model, sourcePath)` | 源文件在内部/外部模型目录中 → 原地 SHA-256 校验；源文件在其它位置 → 复制为内部目录的 `.import.part` 临时文件 → 校验通过后改名为正式 `.gguf`；大小不符 / 校验失败 → 清理临时文件并 `Failed` |
| 删除 `delete(model)` | 删除内部与外部目录中同名正式文件及 `.part`，状态回 `NotInstalled` |

### 9.5 并发与一致性

- 每个模型一个 `Mutex`：`download / cancel / verify / import / delete` 对同一模型串行；不同模型可并行；
- `refresh()` 使用 `tryLock`，正在下载 / 校验 / 导入的模型直接跳过，避免覆盖其状态；
- 状态保存在 `ConcurrentHashMap<String, MutableStateFlow<ModelInstallState>>`，`AppController` 订阅全部 7 个 `observeState`，在 `Installed / NotInstalled / Failed` 变化时 `recomputeReadiness()`；
- `installedPath()` 仅在状态为 `Installed` 且能找到大小匹配的文件时返回路径——这是推理层获取模型文件的唯一入口，构成「未完成不暴露」的硬门禁。

---

## 10. 自适应 UI 与 MIUIX 约束

### 10.1 版本与隔离

- **版本锁定**：`gradle/libs.versions.toml` 中 `miuix = "0.9.5-rc06"`（精确版本，不自动追踪）；Compose Multiplatform `1.13.0`、Kotlin `2.4.20`、AGP `9.2.1`、`compose-adaptive 1.3.0`（仅作为 `WindowSizeClass` 数据源，不使用 Material 3 组件）。
- **包级隔离**：仅 `cn.helilab.remeet.shared.ui`（`ReMeetApp.kt`、`theme/`、`adaptive/`、`screens/`、`components/`）引用 `top.yukonga.miuix.kmp.*`；`domain / session / app / inference` 不出现 MIUIX 类型。MIUIX 升级或替换只影响 `ui` 包。
- **禁止混用**：同一界面树不混用 Material 3 与 `MiuixTheme`；不使用 `miuix-blur` / `miuix-glass`（GPU 负担），不引入 `miuix-window`（Desktop 专用）。
- **主题**：`MiuixTheme(controller = ThemeController(colorSchemeMode = …, keyColor = Color(0xFF3482FF)))`；`ThemeMode.SYSTEM / LIGHT / DARK` 映射为 `ColorSchemeMode.System / Light / Dark`，由 `AppSettings.themeMode` 驱动，设置页可切换。

### 10.2 断点与导航

| 断点 | 判定（`shouldShowSplitPane` 语义） | 导航 | 会议页 |
|---|---|---|---|
| Compact | `widthDp < 600` | 底部 `NavigationBar`（会议 / 历史 / 设置） | 单列 `LazyColumn`：每 segment 一张卡片，原文在上、译文在下（译文置于次级色块） |
| Medium | `widthDp ≥ 600` 且非 Wide（竖屏平板 / 手机横屏） | 左侧 `NavigationRail` | 单列卡片，内容区更宽；窗口足够时（`wide` 为真）直接切双栏 |
| Expanded（Wide） | `widthDp ≥ 840` 或（`widthDp ≥ 600` 且 `widthDp > heightDp`） | 左侧 `NavigationRail` | 双栏 40% 原文 / 60% 译文，顶部共用状态栏，底部控制收进工具栏或在栏内保留 |

- 页面：`MEETING` / `HISTORY`（List-Detail）/ `SETTINGS`（`miuix-preference`）/ `MODELS`（模型管理，可从「模型未就绪」入口与设置页进入）；
- 组件：`Scaffold`（MIUIX，`SuperDialog` / `SuperDropdown` / `ListPopup` 等弹出组件依赖其包裹）、`Card`（转写 / 译文卡片）、`NavigationBar` / `NavigationRail`、`OverlayBottomSheet`（控制面板）、`SwitchPreference` 等。

### 10.3 双栏同步滚动

- 左栏与右栏各持有一个 `LazyListState`，数据源为同一 `segments` 列表并按相同顺序渲染（译文缺失时以占位卡片保持行高/索引一致）；
- 一侧滚动时，读取 `firstVisibleItemIndex` 与 `firstVisibleItemScrollOffset`，在互斥标志（如 `isSyncing`）保护下写入另一侧的 `scrollToItem` / `scrollBy`，并跳过由同步触发的反向回调，避免回环；
- 仅跟随用户拖动的一侧（`isScrollInProgress` 且由用户输入引起）；翻译回填不重置滚动位置；
- 屏幕旋转 / 断点切换后，页面状态（当前会议、segment 列表、滚动锚点）由 ViewModel / 状态层保持，布局按新断点重排。

### 10.4 UX 状态映射

| 状态 | 视觉表达 |
|---|---|
| 录音中 | 红色状态胶囊 + 计时（`isRecording`）；`audioLevel` 可驱动电平指示 |
| 转写中 / 翻译中 | 蓝色胶囊；`TRANSLATION_WINDOW` 时明确文案「翻译中 · 录音继续（缓冲不丢句）」；当前正在翻译的 segment 高亮（`translationState == TRANSLATING`） |
| 模型未就绪 | 会议页显示「模型未就绪」引导卡片（含 `nativeInfo` 可用性提示），主操作按钮变为「前往模型管理」 |
| 模型下载 / 校验 | 模型页显示进度条与状态（`Downloading.bytesDownloaded / totalBytes`、`Verifying.progress`、`Failed.message`） |
| 内存压力 | `memoryWarning` 以 banner / toast 展示（「内存不足，已暂停自动翻译」等） |
| 仅转写 | 翻译开关禁用并附说明（未安装 MT 或 MT `.so` 不可用） |

---

## 11. 测试策略

### 11.1 主机单元测试（`./gradlew :shared:testAndroidHostTest`）

`shared/src/commonTest` 使用 `kotlin.test` + `kotlinx-coroutines-test`，对 pure-Kotlin 逻辑做确定性验证（无需模拟器、无需 `.so`）：

| 测试对象 | 覆盖点 |
|---|---|
| `SpeechChunker` | 20 ms 帧喂入；> 700 ms 静音触发 `SILENCE` 块；连续语音 25 s 触发 `MAX_LENGTH`；块边界 250 ms 重叠；< 300 ms 语音被丢弃；3 s 长静音记录到 `precedingSilenceMs`；`flush(MANUAL / SESSION_END)`；`reset()` 后状态干净 |
| `TranslationTriggerPolicy` | 句末标点识别（`。！？.!?` 及尾部空白/引号）；累计字符 ≥ 100 触发；两者都不满足时不触发；`maxAccumulatedChars` 可配置 |
| `MemoryPolicy` | 7B / 1.8B 推荐按总内存阈值切换；`canCoReside` 边界（12288 MB、`availRam == 8351` 恰好满足、差 1 MB 不满足）；`threadCount` 三档；`asrSpec` / `translationSpec` 的 `contextLength`、`useMmap`、`useFlashAttention`；用户量化超出内存时回退 |
| `ModelLifecycleManager` | 切换模式顺序严格为 `release(ASR) → load(MT) → block → release(MT) → load(ASR)`；`canCoReside = true` 时不释放 ASR；`block` 抛异常 / 取消后仍释放 MT 并恢复 ASR；并发调用互斥不交错；`load` 失败不把已加载的另一引擎错误释放 |
| `MeetingOrchestrator` | `start` → `LOADING_ASR` → `LISTENING`；块转写追加 segment（sequence、语言）；`requestTranslateNow` / 触发条件进入 `TRANSLATION_WINDOW`，窗口内帧进入 PCM 缓冲、恢复后补转写不丢句；`pause / resume / stop` 的会话保存；`onMemoryPressure` 释放 MT 并关闭自动翻译；仅转写模式不加载 MT；常驻模式不进入窗口 |

测试替身（假 `AsrEngine` / `TranslationEngine` / `AudioCapture` / `ModelStore` / `Clock`）记录调用序列并注入延迟 / 异常，用于断言协议顺序与失败恢复。

### 11.2 真机 / 手工验证清单（对应 `Development.md §10`）

1. 反复加载 / 卸载 ASR 与 MT 各 20 次，多次快照确认 native 内存回落（不凭单次 `availMem` 判断泄漏）；
2. 切换窗口内持续讲话，恢复后核对无丢句（缓冲补转写）；
3. `adb shell am send-trim-memory cn.helilab.remeet RUNNING_MODERATE` / `RUNNING_CRITICAL` 验证释放与提示；
4. 中英混讲、长停顿、连续无停顿音频的切块边界质量与 WER；
5. Expanded 双栏同步滚动、屏幕旋转后的状态保持；
6. 4 GB 模拟 / 真机强制 1.8B 路径，确认不 OOM；
7. 下载中断（飞行模式切换）后恢复续传；篡改 `.part` 验证校验失败提示。

---

## 12. 构建与原生集成

### 12.1 模块与工具链

| 模块 | 插件 / 形态 | 依赖要点 |
|---|---|---|
| `:shared` | `com.android.kotlin.multiplatform.library`（KMP：`commonMain` / `androidMain` / `commonTest`） | Compose Runtime / Foundation / UI、MIUIX（ui/pkg）、coroutines、serialization、lifecycle、`compose-adaptive`（仅窗口尺寸） |
| `:androidApp` | `com.android.application`（AGP 9 内置 Kotlin，无 `kotlin-android` 插件） | `project(":shared")`、`activity-compose`、`core-ktx`、coroutines-android；`applicationId = "cn.helilab.remeet"`，`versionName "1.1.0"` |

工具链：JDK 21 / Kotlin 2.4.20 / AGP 9.2.1 / Compose Multiplatform 1.13.0 / compileSdk 37.2 / targetSdk 36 / minSdk 28；`ndk.abiFilters = ["arm64-v8a"]`。

### 12.2 原生库与 JNI 边界

| `.so` | 上游 | JNI 封装源码 | Kotlin 绑定对象 | 导出前缀 |
|---|---|---|---|---|
| `libremeet_mt.so` | llama.cpp（`third_party/README.md`：预编译静态库 `llama.cpp-prebuilt/arm64-v8a/lib/libllama.a`、`libggml*.a`） | `native/mt/llama_jni.cpp` | `LlamaNative` | `Java_cn_helilab_remeet_shared_inference_LlamaNative_native*` |
| `libremeet_asr.so` | transcribe.cpp（源码快照 `third_party/transcribe.cpp/`，NDK 27.1 交叉编译） | `native/asr/transcribe_jni.cpp` | `TranscribeNative` | `Java_cn_helilab_remeet_shared_inference_TranscribeNative_native*` |

绑定约定（`NativeBindings.kt`）：

- 每个 native 方法为 Kotlin `object` 上的普通（非重载、非 `@JvmStatic`）方法，签名对应 `(JNIEnv*, jobject, ...)`；
- `System.loadLibrary("remeet_asr" / "remeet_mt")` 失败 → `isAvailable = false`，所有公开方法安全返回默认值（`loadModel` 返回 −1，`transcribe` 返回 `{"error":"native library unavailable"}`，`generate` 返回 `""`），**不抛 `UnsatisfiedLinkError`**；
- `loadModel(...)` 返回正句柄成功、负值失败；`release(handle)` 对非法句柄安全忽略；
- 两个 `.so` 均以 `-fvisibility=hidden -Wl,--exclude-libs,ALL -static-libstdc++` 链接并内嵌各自的 ggml，互不共享符号；`NEEDED` 仅系统库（`libc / libm / libdl / liblog`），不依赖 `libc++_shared.so`；
- `llama.cpp` 预编译库引用 `memfd_create()`（bionic API 30+ 才有），`llama_jni.cpp` 内置基于原始 syscall 的本地 shim 以兼容 `minSdk 28`。

构建脚本 `scripts/build_native.sh`（见 `third_party/README.md`）：

```bash
scripts/build_native.sh          # 构建两个 .so 到 androidApp/src/main/jniLibs/arm64-v8a/
scripts/build_native.sh mt       # 仅 libremeet_mt.so
scripts/build_native.sh asr      # 仅 libremeet_asr.so
```

### 12.3 推理参数落点

| 参数 | ASR | MT |
|---|---|---|
| `nCtx` | 2048 | 2048 |
| `threads` | 由 `ThreadMode` × `DeviceProfile` 计算（2 / ≤4 / ≤6） | 同左 |
| `useMmap` | `true` | `true` |
| `useFlashAttention` | `false` | `true` |
| 编码 | `ShortArray` PCM16 16 kHz | UTF-8 提示词 → 文本输出 |
| 输出上限 | 单块 ≤ 25 s 音频 | `maxTokens = clamp(len*2+32, 64, 1024)` |

### 12.4 常规 Gradle 构建

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
./gradlew :androidApp:assembleDebug       # 含 :shared
./gradlew :shared:testAndroidHostTest     # 主机单测
```

> 同一时刻仅运行一个 Gradle 构建，避免多个进程争抢 `.gradle` / `build` 目录。

---

## 13. 与 Development.md 的映射表

| `Development.md` 章节 | 主要实现文件（`shared/src/...` 省略前缀 `kotlin/cn/helilab/remeet/shared/`） | 补充说明 |
|---|---|---|
| §1 项目概述 / 目标 / 约束 | `domain/Models.kt`、`domain/AppContract.kt`、`README.md` | 领域模型与目标语言列表（`SupportedLanguages`，14 种目标） |
| §2 模型选型与量化 | `model/ModelStoreContract.kt`（`ModelCatalog`）、`domain/DeviceProfile.kt`（推荐逻辑） | 7 个条目：ASR ×4、MT ×3；体积 / SHA-256 / 内存建议 |
| §3.1 分层视图 | `ui/ReMeetApp.kt`、`app/AppController.kt`、`session/*`、`inference/Engines.kt`、`platform/PlatformServices.kt` | 四层依赖倒置，见本文 §2 |
| §3.2 KMP 模块划分 | `shared/build.gradle.kts`、`androidApp/build.gradle.kts`、目录结构 | `commonMain` / `androidMain` / `commonTest`；`iosMain` 预留 |
| §3.3 关键接口定义 | `inference/Engines.kt`、`audio/AudioContracts.kt`、`model/ModelStoreContract.kt` | `AsrResult` 含 `detectedLanguage` |
| §4.1 原生构建（ABI / 子模块） | `scripts/build_native.sh`、`native/mt/llama_jni.cpp`、`native/asr/transcribe_jni.cpp`、`third_party/` | 仅 `arm64-v8a`；两 `.so` 符号隔离 |
| §4.2 线程与 CPU 拓扑 | `domain/DeviceProfile.kt`（`MemoryPolicy.threadCount`、`asrSpec` / `translationSpec`） | 省电 2 / 平衡 ≤4 / 性能 ≤6 |
| §4.3 内存映射与上下文 | `domain/DeviceProfile.kt`（`ASR_CONTEXT_LENGTH = MT_CONTEXT_LENGTH = 2048`、`useMmap = true`、MT `useFlashAttention = true`）、`androidMain/.../inference/AndroidAsrEngine.kt`、`AndroidTranslationEngine.kt` | 参数在 `load` 时生效 |
| §4.4 模型切换与生命周期 | `session/ModelLifecycleManager.kt`、`session/MeetingOrchestrator.kt`、`domain/DeviceProfile.kt`（`canCoReside`） | 5 步协议与失败矩阵见本文 §5 / §6 |
| §5.1 采集 | `androidMain/.../audio/AndroidAudioCapture.kt`、`audio/AudioContracts.kt` | `VOICE_RECOGNITION` / `MIC` / `SYSTEM_PLAYBACK`（需 `MediaProjection`，默认不可用） |
| §5.2 VAD 与分块 | `audio/SpeechChunker.kt`、`audio/AudioContracts.kt`（`VadConfig`） | 700 ms / 25 s / 250 ms / 300 ms / 3 s 默认值见 §7.1 |
| §5.3 转写结果整合 | `domain/Models.kt`（`TranscriptSegment`、`TranslationState`）、`session/MeetingOrchestrator.kt` | 块级 final，不合并语言不同的块 |
| §6.1 翻译触发策略 | `domain/TranslationTriggerPolicy.kt`、`AndroidTranslationEngine.kt`（提示词） | `maxAccumulatedChars = 100`；句末标点 `。！？.!?` |
| §6.2 与 ASR 的时序协调 | `session/MeetingOrchestrator.kt`、`session/ModelLifecycleManager.kt`、`session/MeetingOrchestratorApi.kt` | PCM 缓冲 + 恢复后补转写 |
| §6.3 平板端 | `domain/DeviceProfile.kt`、`session/MeetingOrchestrator.kt` | 常驻模式不进入翻译窗口 |
| §7 UI 布局（7.1–7.3） | `ui/ReMeetApp.kt`、`ui/adaptive/`、`ui/screens/`、`ui/components/` | Compact / Medium / Expanded 断点，40/60 双栏，同步滚动 |
| §7.4 关键 UX 状态 | `domain/Models.kt`（`SessionPhase`、`MemoryPressureLevel`）、`domain/AppContract.kt`（`MeetingUiState`、`ModelReadiness`）、`androidApp/.../MainActivity.kt`（`onTrimMemory`） | 见本文 §4.4 / §10.4 |
| §7.5–7.10 MIUIX 选型与约束 | `ui/**`、`gradle/libs.versions.toml`（`miuix = "0.9.5-rc06"`）、`ui/theme/` | 版本锁定 + 包隔离 + 主题跟随系统 + Glass 组件 |
| §8 模型分发与管理 | `model/ModelStoreContract.kt`、`androidMain/.../model/AndroidModelStore.kt`、`ui/screens/`（模型管理页） | 镜像优先、Range 续传、SHA-256、侧载与导入 |
| §9 性能与内存预算 | `domain/DeviceProfile.kt`（`APP_BASELINE_MB`、`SEVEN_B_TOTAL_RAM_MB` 等常量） | 预算表见本文 §8 |
| §10 测试与验证要点 | `shared/src/commonTest/**`、本文 §11 | 主机单测 + 真机清单 |
| §11 分阶段实施建议 | 全部模块 | Phase 1–4 的能力已合并为当前 v1.0 实现；Phase 2 的 VAD / 模型下载、Phase 3 的 MT 与切换协议、Phase 4 的自适应 UI / 内存压力 / 1.8B 回退均已落位 |

---

### 附：术语表

| 术语 | 含义 |
|---|---|
| 翻译窗口（Translation Window） | 切换模式下的一段受控时间：释放 ASR → 加载 MT → 批量翻译 → 释放 MT → 重载 ASR；期间 PCM 持续缓冲 |
| 常驻（Co-resident） | ASR 与 MT 同时保持加载态（仅高内存设备启用） |
| Segment | 一个 VAD 音频块对应的最终转写结果（`TranscriptSegment`），可带译文与语言标签 |
| EngineMode | `UNKNOWN / CO_RESIDENT / SWITCHING / ASR_ONLY`；`ASR_ONLY` 表示未安装 MT（或 MT 不可用）时仅转写 |
| `.part` | 下载 / 导入中的临时文件；校验通过并原子改名后才对推理层可见 |
