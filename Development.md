# ReMeet :会议自动化转写与翻译 Android 应用开发文档

**版本**：1.0  
**目标平台**：Android 手机 / 平板（Kotlin Multiplatform 架构，当前迭代以 Android 为首要交付目标）  
**核心能力**：本地 GGUF 模型驱动的会议语音实时转文字 + 多语言翻译，全程离线


## 1. 项目概述

### 1.1 目标

构建一款运行于 Android 手机与平板的会议助手应用，在**完全离线**条件下完成：

- 会议语音 → 文本（ASR，Qwen3-ASR-1.7B GGUF）
- 转写文本 → 目标语言译文（MT，Hy-MT3-7B GGUF）

用户数据不出设备，适用于隐私敏感会议场景。UI 在手机与平板之间采用自适应布局，平板端提供分栏/并排视图。

### 1.2 非目标

- 不要求云端推理或混合推理（但架构预留扩展点）。
- 首版不强制要求 iOS 交付；KMP 共享代码以 Android 为主战场，iOS 作为后续扩展。

### 1.3 关键约束

| 约束 | 说明 |
|---|---|
| 本地推理 | 所有模型以 GGUF 形式驻留或按需加载，不依赖网络 |
| 手机内存 | 中端手机可用 RAM 约 4–6 GB，7B 翻译模型不可与 ASR 模型同时常驻 |
| 实时性 | 转写句子级延迟目标 ≤ 3–5 s（取决于设备档位） |
| 平板 | 大屏可支持并排“原文/译文”布局，内存余量相对宽松 |
| 模型许可 | Qwen3-ASR Apache-2.0；Hy-MT3 系列 Apache-2.0 |


## 2. 模型选型与量化策略

### 2.1 ASR：Qwen3-ASR-1.7B GGUF

该模型为 audio-LLM 架构：双向音频编码器 + Qwen3 因果 LM，支持 30 种语言自动检测，输入要求 16 kHz 单声道 WAV。GGUF 量化版本及体积如下：

| 量化 | 文件大小 | WER（LibriSpeech test-clean，英文参考） |
|---|---|---|
| Q8_0 | 2.04 GB | 1.61% |
| Q6_K | 1.58 GB | 1.65% |
| Q5_K_M | 1.41 GB | 1.65% |
| Q4_K_M | 1.23 GB | 1.81% |

**选型建议**：手机端默认 **Q4_K_M（1.23 GB）** ，WER 相对 Q8_0 仅回退约 0.2 个百分点，内存占用可控；平板/高内存设备可选用 Q6_K 或 Q8_0。ASR 模型在推理时需常驻（或至少在会议会话期间常驻），这是实时性的前提。

**需要注意的限制**：transcribe.cpp 对 Qwen3-ASR 的**流式推理支持尚不完整**，部分 port 明确标注 `streaming: false`，流式路径主要在 vLLM 后端可用。因此首版本地 Android 端的“实时转写”应采用**分块批处理**：以 VAD 静音点或固定时长切分音频块，逐块调用离线转写，再拼接为连续文本。这不是严格因果流式，但可满足会议场景的句子级延迟要求。

### 2.2 MT：Hy-MT3-7B GGUF

Hy-MT3-7B 为 7B dense 翻译模型，GGUF 量化体积如下：

| 量化 | 大小 | chrF++ |
|---|---|---|
| Q4_K_M | 4.62 GB | 43.83 |
| Q5_K_M | 5.37 GB | 43.79 |
| Q6_K | 6.16 GB | 43.74 |
| Q8_0 | 7.98 GB | 43.69 |

7B 模型在移动端面临硬性内存约束：Q4_K_M 权重 4.62 GB，叠加 KV cache、应用基线和 Android 系统开销，**中端手机无法与 ASR 模型同时常驻**。必须采用**分时加载 / 按需卸载**策略：

- 手机端：ASR 常驻；翻译请求触发时，在 ASR 会话间隙卸载或暂停 ASR 模型，加载 Hy-MT3-7B-Q4_K_M，完成一段翻译后释放，再恢复 ASR。切换延迟约数秒，适合“整句翻译”而非逐词即时翻译。
- 平板/高内存设备：若 RAM ≥ 12 GB，可尝试双模型同时常驻，实现更低延迟的翻译。
- 降级备选：Hy-MT3 系列同时提供 **1.8B** 尺寸，官方定位为面向手机/端侧的 dense 模型，GGUF 可在 CPU 上运行。若 7B 在目标机型上实测不可接受，手机端可回退至 Hy-MT3-1.8B GGUF 作为默认翻译模型，平板端保留 7B。


## 3. 整体架构

### 3.1 分层视图

```
┌─────────────────────────────────────────────────────────┐
│                  UI Layer (Compose Multiplatform)        │
│  手机: 单栏 Tab/Stack       平板: 双栏 List-Detail       │
└───────────────────────┬─────────────────────────────────┘
                        │ ViewModel / StateFlow
┌───────────────────────▼─────────────────────────────────┐
│                Domain / Session Orchestration            │
│  MeetingSession · TranscriptSegment · TranslationJob     │
│  ModelLifecycleManager（加载/卸载/切换策略）             │
└───────────────────────┬─────────────────────────────────┘
                        │
┌───────────────────────▼─────────────────────────────────┐
│                 Inference Abstraction (commonMain)        │
│  AsrEngine 接口        TranslationEngine 接口              │
│  AudioCapture 接口     ModelStore 接口                    │
└───────┬───────────────────────────────────┬─────────────┘
        │ Android actual                    │ Android actual
┌───────▼──────────────────┐    ┌──────────▼─────────────┐
│ Qwen3AsrEngine           │    │ HyMtEngine              │
│ (transcribe.cpp JNI)     │    │ (llama.cpp JNI)         │
└──────────────────────────┘    └─────────────────────────┘
```

### 3.2 KMP 模块划分

```
shared/
├── commonMain/
│   ├── domain/          # MeetingSession, Segment, TranslationJob
│   ├── inference/       # AsrEngine, TranslationEngine 接口
│   ├── audio/           # AudioCapture 接口
│   └── model/           # ModelStore 接口, 模型描述元数据
├── androidMain/
│   ├── inference/       # JNI wrapper: transcribe.cpp, llama.cpp
│   ├── audio/           # AudioRecord 实现, VAD
│   └── model/           # 文件系统/Asset 模型管理
└── iosMain/             # 预留
```

KMP 生态中已有 Llamatik 等项目证明 **llama.cpp 可通过统一 Kotlin API 在 Android/iOS/Desktop 上运行 GGUF 模型**，并支持流式生成、线程数、mmap、Flash Attention 等参数配置。本项目可复用其架构思路，但 ASR 侧需适配 transcribe.cpp（或 fork 增加 Qwen3-ASR 的稳定分块推理封装）。

### 3.3 关键接口定义（commonMain）

```kotlin
interface AsrEngine {
    suspend fun load(model: ModelSpec)
    suspend fun transcribeChunk(pcm: ShortArray, sampleRate: Int): AsrResult
    suspend fun release()
}

interface TranslationEngine {
    suspend fun load(model: ModelSpec)
    suspend fun translate(text: String, targetLang: String): String
    suspend fun release()
}

data class AsrResult(
    val text: String,
    val detectedLanguage: String?,
    val isFinal: Boolean
)
```

`ModelSpec` 包含模型路径、量化类型、建议线程数、上下文长度、`mmap` 开关等。推理参数在 `load` 时生效。


## 4. 推理引擎集成方案

### 4.1 原生构建

- **llama.cpp**：作为 git submodule 引入，CMake 编译为 Android 静态库链接进单个 `.so`。参考 llama.cpp-android 的做法：CPU-only 后端，保留 NEON / i8mm / dotprod / fp16 / KleidiAI 等 ARM 优化，关闭 CUDA/Metal/Vulkan 以控制 APK 体积。
- **transcribe.cpp**：同样以 CMake 子目录形式集成，暴露 C API，通过 JNI 封装。需确认 Qwen3-ASR 的 `transcribe_model_capabilities()` 在目标 commit 上的行为；若 `supports_streaming == false`，上层按分块批处理设计，不依赖流式 API。
- **ABI**：`arm64-v8a` 必需；`armeabi-v7a` 可选（7B 模型在 32 位设备上不现实，可仅保留 `arm64-v8a` 以减小体积）。

### 4.2 线程与 CPU 拓扑

llama.cpp-android 的经验：Android 设备多为 big.LITTLE，token 生成是内存带宽受限，**超过 4 个线程后缓存争用加剧而吞吐不再提升**，应限制生成线程到 2–4 个 P-core。JNI 层可在调用生成前对当前线程执行 `sched_setaffinity`，将推理固定在性能核上。

建议暴露三档线程模式（供 UI 或自动策略选择）：

| 模式 | 生成线程 | 适用场景 |
|---|---|---|
| 省电 | 2 | 后台/低电量 |
| 平衡（默认） | 4 | 正常会议 |
| 性能 | P-core 数（≤6） | 平板/充电中 |

### 4.3 内存映射与上下文

- 两个引擎均启用 **mmap** 加载 GGUF，避免一次性将权重全部拷贝到匿名内存，减少低内存杀进程的风险。
- ASR 上下文长度按单块音频时长设置（如 30 s 音频对应合理 token 上限），不需要 7B 翻译模型那样大的 `n_ctx`。
- 翻译模型 `n_ctx` 建议 **2048–4096**（会议翻译以句子/短段落为单位，不需要 8192）。Hy-MT3 官方示例使用 `-c 8192`，但移动端应保守设置以压缩 KV cache。

### 4.4 模型切换与生命周期（核心难点）

手机端 7B 模型不可与 ASR 常驻，`ModelLifecycleManager` 必须实现确定性的切换协议：

1. **停止新请求**：ASR 当前块转写完成后，暂停采集或仅缓冲音频不推理。
2. **等待进行中回调结束**：确保 native 推理调用已返回，再释放句柄；异步回调可能仍访问 native 资源时，先等其结束再关闭。
3. **释放 ASR 引擎**（或将其置为 `released`，保留模型文件在磁盘）。
4. **加载 Hy-MT3-7B**，执行翻译批次，流式返回译文。
5. **释放翻译引擎**，重新加载 ASR，恢复转写。

“先加载新模型再释放旧模型”可以降低切换失败风险，但会导致双模型同时驻留，在手机上不可行。应选择 **先释放后加载**，并接受切换期间的短暂不可用；UI 上以“翻译中…”状态提示。

**平板策略**：启动时检测 `ActivityManager.MemoryInfo.availMem` 与设备总 RAM。若 `availMem ≥ 7B模型大小 × 1.6 + 应用基线`（经验值，需真机校准），允许双模型常驻，翻译走低延迟路径；否则回退到切换策略。


## 5. 音频采集与转写管线

### 5.1 采集

- `AudioRecord`，`MediaRecorder.AudioSource.VOICE_RECOGNITION`（或 `MIC`，视回声问题），16 kHz，单声道，PCM 16-bit。
- 独立采集线程写入环形缓冲，避免阻塞 UI。
- 支持系统内录（`PlaybackCapture`）作为可选输入源，用于线上会议场景。

### 5.2 VAD 与分块

会议场景的关键不是“持续流式”，而是**在自然停顿处切分语义完整的块**。

- 轻量能量 VAD 或 Silero VAD（ONNX，体积小）运行在采集线程，检测静音段。
- 分块规则：以 VAD 静音点切分；若连续语音超过 20–25 s 未出现静音，强制切分。每块转为 16 kHz 单声道 WAV（或直接传 PCM），送入 ASR。
- 块边界处保留 200–300 ms 重叠，减少截断丢词。

### 5.3 转写结果整合

每块 ASR 返回 `AsrResult`。上层维护 `TranscriptSegment` 列表：

- 若相邻块检测语言一致且时间戳连续，可合并展示；
- 若语言切换（会议中中英混讲常见），保留独立 segment，语言标签跟随各块检测结果。
- `isFinal` 在块推理完成时为 `true`；首版不做“部分结果覆盖”，因为分块批处理本身产生的是块级最终结果，UI 以块为单位增量追加，语义清晰，用户可预期。


## 6. 翻译管线

### 6.1 触发策略

翻译不必对每个 ASR 块立即触发。建议**句子级批处理**：

- 当 ASR 输出以句末标点（。！？.!?）结束，或累计文本达到阈值（如 80–120 字符），触发翻译。
- 翻译请求携带 `targetLang`，由用户在 UI 选择（默认跟随系统语言或英语）。
- 翻译文本以对话形式构造 prompt，遵循 Hy-MT3 的推荐格式：明确指令“Translate the following text into {targetLang}. Output only the translated result.”。`temperature = 0`，`max_tokens` 按输入长度的 1.5–2 倍设置上限。

### 6.2 与 ASR 的时序协调（手机端）

在“先释放 ASR → 加载 MT → 翻译 → 释放 MT → 恢复 ASR”的切换策略下，翻译不是逐句即时完成的，而是**在 ASR 暂停窗口内批量翻译已积累的句子**。具体而言：

- 当 VAD 检测到较长静音（如 ≥ 3 s），或用户手动点击“翻译当前段落”时，进入翻译窗口。
- 窗口内 ASR 暂停，已缓冲的音频在翻译完成后重新送入 ASR 进行补转写（或丢失该短段，取决于缓冲策略；建议保留 PCM 缓冲以保证不丢内容）。
- 这一取舍的收益是手机端不触发 OOM，代价是翻译延迟以“窗口”为单位。若产品要求逐句低延迟，则必须接受 1.8B 备选或云端混合路径。

### 6.3 平板端

双模型可驻留时，翻译可在 ASR 输出句子后立即异步执行，ASR 不暂停，延迟显著降低。


## 7. UI 布局（Compose Multiplatform，手机 / 平板自适应）

采用 `WindowSizeClass` 驱动，定义三个断点：`Compact`（手机竖屏）、`Medium`（平板竖屏 / 手机横屏）、`Expanded`（平板横屏）。

### 7.1 导航结构

| 断点 | 导航形式 |
|---|---|
| Compact | `NavigationBar`（底部 Tab）：会议 / 历史 / 设置 |
| Medium | `NavigationRail`（左侧窄栏） |
| Expanded | `NavigationRail` 或 `PermanentDrawer`，内容区更宽 |

### 7.2 会议主界面

**Compact（手机）**：单栏堆叠。顶部状态栏显示录音状态、ASR 语言、翻译目标语言；中间为 `LazyColumn` 原文/译文卡片，每张卡片上方原文、下方译文（译文以次级颜色或缩进区分）；底部为悬浮控制栏（开始/暂停、翻译开关、目标语言选择）。

**Medium / Expanded（平板）**：双栏 `ListDetailPaneScaffold` 或等价的自适应分栏。

- 左栏（约 40%）：原文转写流，按 segment 展示，高亮当前正在翻译的句子。
- 右栏（约 60%）：译文流，与左栏按 segment ID 对齐滚动。
- 顶部共用状态栏；底部控制栏在平板横屏时收入顶部工具栏，释放垂直空间。

### 7.3 组件级自适应

- 卡片内边距、字体大小使用 `responsiveValue(mobile = 12.dp, tablet = 16.dp)` 等断点感知值。
- 手机端译文默认折叠在原文下方；平板端双栏并排，原文与译文始终同时可见。
- 设置页在 Compact 为全屏导航，在 Expanded 可作为右侧 detail pane 展开。

### 7.4 关键 UX 状态

- **模型未就绪**：显示模型下载/校验入口，不进入会议。
- **ASR 运行中 / 翻译窗口中**：明确区分状态，避免用户误以为翻译卡死。
- **内存压力**：监听 `onTrimMemory`，在 `TRIM_MEMORY_RUNNING_MODERATE` 及以上时主动清理 KV cache 或暂停翻译引擎，防止 LMK 杀进程。


## 8. 模型分发与管理

- 模型文件**不随 APK 打包**（7B 模型 APK 不可接受）。首次启动时从应用内引导下载，或通过侧载导入。
- 提供 `ModelStore`：校验 GGUF 文件完整性（SHA-256 或文件头/大小校验），管理 `filesDir/models/` 下的模型版本。
- 支持同时保留 ASR 与 MT 的多个量化版本（如 ASR Q4_K_M + Q6_K，MT Q4_K_M + 1.8B），由 `ModelLifecycleManager` 根据设备内存和用户偏好选择。
- 模型下载支持断点续传；未完成时不暴露给推理层。


## 9. 性能与内存预算（手机端，以 6 GB RAM 设备为例）

| 项目 | 估算 |
|---|---|
| ASR Q4_K_M 权重（mmap 常驻） | ~1.2 GB |
| ASR KV cache + 推理临时内存 | ~200–400 MB |
| 应用基线（Compose UI、音频缓冲等） | ~200–300 MB |
| 系统 / 其他 | ~1.5–2 GB |
| **ASR 运行期合计** | **~3.2–3.8 GB** |
| 切换至 MT：释放 ASR 后，MT Q4_K_M 权重 | ~4.6 GB（mmap，但 KV cache 仍需额外数百 MB） |
| **MT 运行期合计（ASR 已释放）** | **~5.0–5.5 GB** |

可见 7B 在 6 GB 设备上处于**边缘可行**，且切换窗口需要足够内存余量。若目标设备 RAM < 6 GB，必须默认使用 Hy-MT3-1.8B 作为翻译模型，或限制为“仅转写”模式。8 GB 及以上设备可稳定运行 7B 切换方案；12 GB 平板可尝试双模型常驻。

**延迟预期**（需真机校准，以下为设计目标而非承诺）：

- ASR 块转写：30 s 音频块在 4 线程 ARM 中端芯片上目标 ≤ 5–8 s。
- MT 7B 翻译：单句 50–100 token 输出目标 ≤ 3–6 s（Q4_K_M，4 线程）。
- 切换开销：ASR 释放 + MT 加载 + 反向恢复，目标 ≤ 3–5 s。


## 10. 测试与验证要点

1. **模型加载稳定性**：在目标机型上反复加载/卸载 ASR 与 MT 各 20 次，记录 native 内存回落情况；注意分配器缓存和文件页可能导致 RSS 延迟回落，需多次快照确认，不能仅凭一次 `availMem` 判断泄漏。
2. **切换期间音频不丢失**：验证 ASR 暂停窗口内 PCM 缓冲完整，恢复后补转写无丢句。
3. **内存压力回调**：使用 `adb shell am send-trim-memory` 模拟 `TRIM_MEMORY_RUNNING_MODERATE` / `BACKGROUND`，验证翻译引擎释放与 KV cache 清理逻辑。
4. **分块边界质量**：构造含中英混讲、长停顿、连续无停顿的会议音频，评估 VAD 切分对 WER 的影响。
5. **平板双栏滚动同步**：Expanded 布局下原文/译文按 segment 对齐，旋转屏幕后状态保持。
6. **低内存设备回退**：在 4 GB RAM 模拟器/真机上强制走 1.8B 翻译路径，确认不触发 OOM。


## 11. 分阶段实施建议

| 阶段 | 交付内容 |
|---|---|
| **Phase 1** | KMP 骨架 + Android JNI 封装 transcribe.cpp，单块 WAV 离线转写可运行；手机端单栏 UI 展示原文 |
| **Phase 2** | 实时采集 + VAD 分块 + ASR 增量转写管线；模型下载/校验 |
| **Phase 3** | 集成 llama.cpp + Hy-MT3-7B（平板优先验证），实现翻译引擎与手机端切换协议 |
| **Phase 4** | 自适应 UI（平板双栏），内存压力处理，Hy-MT3-1.8B 回退路径，真机性能校准与稳定性测试 |

---

**总结**：本方案在 KMP 架构下将 ASR 与 MT 封装为统一的 `AsrEngine` / `TranslationEngine` 抽象，Android 侧通过 JNI 分别对接 transcribe.cpp 与 llama.cpp。核心工程约束不在“能否跑起来”，而在**7B 翻译模型在手机端不可与 ASR 同时常驻**，因此必须在产品层面接受“翻译窗口”模式或提供 1.8B 降级选项；平板端则可利用内存余量提供低延迟双栏体验。Qwen3-ASR 的流式支持在当前 transcribe.cpp 路径上有限，首版以 VAD 分块批处理实现可用的会议转写，后续再评估上游流式能力的演进。

## 补充：UI 框架选型 —— MIUIX（Compose Multiplatform）

在原文档第 7 节“UI 布局”的基础上，将 Compose Multiplatform 的默认 Material 3 组件体系替换为 **MIUIX（compose-miuix-ui/miuix）**。MIUIX 是 Compose Multiplatform 生态中面向 HyperOS / MIUI 视觉语言的 UI 组件库，支持 Android、iOS、Desktop（JVM）、macOS、Web（Wasm/JS）多平台，与项目 KMP 架构天然对齐。

### 7.5 MIUIX 选型依据与约束

**选型理由**：

1. **与 KMP 同构**：MIUIX 本身是 Compose Multiplatform 库，`commonMain` 依赖直接生效，不需要 Android-only 的适配层。这与项目“共享 UI 逻辑、Android 优先交付”的策略一致。
2. **自适应布局内建**：`miuix-navigation3-adaptive` 模块提供了 `shouldShowSplitPane()` / `shouldShowThreePanes()` 等窗口尺寸检测工具，平板双栏布局可直接复用，无需自建 `WindowSizeClass` 判断逻辑。
3. **视觉一致性**：MIUIX 不是 Material 3 的换肤，按压反馈、圆角、过度滚动、弹出层机制均为独立实现，在小米/HyperOS 设备上可获得原生观感；非小米设备上也能提供一套连贯的视觉语言。
4. **组件覆盖面满足会议场景**：`Card`（转写/译文卡片）、`Scaffold`、`NavigationBar`/`NavigationRail`、`OverlayBottomSheet`（控制面板）、`SuperDialog`、`TextField`、`Button`、`TabRow` 等核心组件均已提供，足以支撑会议主界面、设置页、模型管理页的构建。

**必须正视的约束**：

- **实验性 API**：MIUIX 官方明确标注 “This library is experimental. APIs may change without notice.” 这意味着升级版本时可能出现破坏性变更，需要在 `libs.versions.toml` 中**锁定 MIUIX 版本**，并把 UI 层的 MIUIX 依赖隔离在少量文件中，降低升级波及面。
- **工具链门槛**：有项目评估指出，MIUIX 按 CMP 1.12 编译，接入前需要先确认项目 Compose Multiplatform 版本是否匹配；若当前工具链低于要求，工具链升级本身应作为独立阶段处理，而非与 UI 改造混做。
- **非 Material 兼容**：MIUIX 的 `MiuixTheme` 与 Material 3 的 `MaterialTheme` 是两套独立的主题系统，不应在同一界面树中混用。若项目中已有 Material 3 依赖，应将其限定在**非 UI 共享模块**（如仅 Android 端某些系统级控件），UI 层统一走 MIUIX。


### 7.6 模块依赖配置

在 `shared` 模块的 `build.gradle.kts` 中，按需引入 MIUIX 模块（坐标 `top.yukonga.miuix.kmp`，Maven Central 发布）：

```kotlin
kotlin {
    sourceSets {
        commonMain.dependencies {
            // 核心组件库：Scaffold、Card、Button、TextField、TabRow 等
            implementation("top.yukonga.miuix.kmp:miuix-ui:<version>")
            // 导航 + 自适应布局（平板双栏）
            implementation("top.yukonga.miuix.kmp:miuix-navigation3-ui:<version>")
            implementation("top.yukonga.miuix.kmp:miuix-navigation3-adaptive:<version>")
            // Preference 组件（设置页、模型管理页）
            implementation("top.yukonga.miuix.kmp:miuix-preference:<version>")
            // 图标库（录音/翻译状态、底部栏图标）
            implementation("top.yukonga.miuix.kmp:miuix-icons:<version>")
            // 平滑圆角（可选，由 miuix-ui 传递包含，显式声明便于版本管理）
            implementation("top.yukonga.miuix.kmp:miuix-squircle:<version>")
        }
    }
}
```

**不引入的模块**：`miuix-blur` / `miuix-glass`（模糊与玻璃质感）会增加 GPU 负载，会议场景下 UI 应尽量轻量，避免与推理线程争抢资源；`miuix-window` 仅面向 Desktop，Android 交付不需要。

**版本策略**：MIUIX 的 `miuix-ui` 在 Maven Central 上已有 `0.9.4` 版本，`miuix-core` 推进到 `0.9.5-rc03`，`miuix-navigation3-adaptive` 的 0.8.5 版本已覆盖 Android/iOS/JVM/WasmJS/macOS 多平台。项目中应统一使用同一版本线，避免 `miuix-ui` 与 `miuix-navigation3-adaptive` 版本错配。若 0.9.x 的 experimental 状态在 Phase 1 造成阻塞，备选方案是**先以 Material 3 完成 UI 骨架，Phase 3 再迁移到 MIUIX**——因为 `AsrEngine` / `TranslationEngine` 的领域层与 UI 层解耦，UI 框架替换不触及推理管线。


### 7.7 自适应布局实现（基于 MIUIX 原生能力）

原文档 7.1–7.3 的断点与布局策略，在 MIUIX 下可以直接映射到 `miuix-navigation3-adaptive` 提供的原生判断，无需自行实现 `WindowSizeClass` 分支。

**断点映射**：

| 原文档断点 | MIUIX 对应判断 | 导航形式 |
|---|---|---|
| Compact（手机竖屏） | `shouldShowSplitPane() == false` | `NavigationBar`（底部） |
| Medium（平板竖屏 / 手机横屏） | `shouldShowSplitPane() == true`（宽度 ≥ 600 dp 且宽高比 < 1.2） | `NavigationRail`（侧栏）+ 内容区单栏或双栏 |
| Expanded（平板横屏） | `shouldShowSplitPane() == true`（宽度 ≥ 840 dp） | `NavigationRail` + 双栏 `SplitPane` |

`shouldShowSplitPane()` 的判定逻辑为：宽度 ≥ 840 dp，**或** 宽度 ≥ 600 dp 且宽高比 < 1.2（即横向比纵向宽）。`shouldShowThreePanes()` 在宽度 ≥ 1200 dp 时返回 true，可用于未来“原文 / 译文 / 会议信息”三栏的扩展场景。

**会议主界面的 MIUIX 结构**：

```kotlin
@Composable
fun MeetingScreen() {
    val isWideScreen = shouldShowSplitPane()
    // MIUIX 推荐使用 LocalIsWideScreen 在组合树中传递布局状态
    CompositionLocalProvider(LocalIsWideScreen provides isWideScreen) {
        MiuixScaffold(
            topBar = { MeetingTopBar() },
            bottomBar = {
                if (!isWideScreen) {
                    NavigationBar { /* 会议 / 历史 / 设置 */ }
                }
            }
        ) { innerPadding ->
            if (isWideScreen) {
                Row(Modifier.fillMaxSize().padding(innerPadding)) {
                    TranscriptPane(Modifier.weight(0.4f))
                    TranslationPane(Modifier.weight(0.6f))
                }
            } else {
                // Compact：原文/译文在同一列中以 Card 交替呈现
                LazyColumn(Modifier.fillMaxSize().padding(innerPadding)) {
                    items(segments, key = { it.id }) { seg ->
                        SegmentCard(seg)
                    }
                }
            }
        }
    }
}
```

**关键点**：

- `LocalIsWideScreen` 是 MIUIX 示例应用中广泛使用的模式，由 `shouldShowSplitPane()` 的结果提供，下游组件据此调整自身的呈现方式（例如设置页在宽屏显示 `NavigationRail`，窄屏显示 `NavigationBar`）。
- 内容区 padding 使用 MIUIX 风格的 `pageContentPadding(innerPadding, padding, isWideScreen)` 处理：Compact 下底部 padding 为 `NavigationBar` 留空间，宽屏下 `NavigationRail` 在侧边，底部 padding 只需考虑系统 inset。
- 平板双栏的“原文/译文按 segment ID 对齐滚动”逻辑与原文档一致，MIUIX 的 `LazyColumn` 与 Compose 标准 API 相同，不受 UI 框架替换影响。


### 7.8 组件映射与会议场景适配

| 会议场景需求 | MIUIX 组件 | 说明 |
|---|---|---|
| 转写/译文卡片 | `Card`（`MiuixCard`） | 圆角容器，适合承载原文与译文；Compact 下每 segment 一张，译文以次级颜色置于原文下方 |
| 会议主脚手架 | `Scaffold`（MIUIX 版本） | `SuperDialog`、`SuperDropdown`、`ListPopup` 等弹出组件**必须**被 `Scaffold` 包裹才能正常工作，会议界面必须以 MIUIX `Scaffold` 为根容器 |
| 手机底部导航 | `NavigationBar` | Compact 断点下的主 Tab：会议 / 历史 / 设置 |
| 平板侧边导航 | `NavigationRail` | Wide 断点下替代 `NavigationBar`，释放垂直空间 |
| 录音控制面板 | `OverlayBottomSheet` | 开始/暂停、翻译开关、目标语言选择，从底部滑出；需在 `Scaffold` 中使用 |
| 目标语言选择 | `SuperDropdown` / `ListPopup` | 轻量选择器，避免占用主界面空间 |
| 模型未就绪提示 | `SuperDialog` | 引导下载/校验 GGUF 模型的阻塞式对话框 |
| 设置页（模型管理、线程模式、量化版本选择） | `miuix-preference` 的 `SwitchPreference` / `CheckboxPreference` 等 | Preference 组件原生匹配 MIUIX 视觉，设置页可直接复用 |
| 状态图标（录音中/翻译窗口中/内存压力） | `miuix-icons` | 统一图标风格；录音/翻译状态建议配合颜色语义（红色录音、蓝色翻译中） |

**主题与暗色模式**：会议应用常在全天不同时段使用，暗色模式是刚需。MIUIX 的 `MiuixTheme` 通过 `ThemeController` 管理配色模式，支持 `System`、`Light`、`Dark`、`MonetSystem`、`MonetLight`、`MonetDark`。建议在 `AppTheme` 中采用 `ThemeController(ColorSchemeMode.System)` 跟随系统明暗，并在设置页提供手动切换入口。若希望应用主色与会议品牌色一致，可传入 `keyColor` 启用 Monet 动态取色。

**主题包裹示例**：

```kotlin
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val controller = remember {
        ThemeController(
            colorSchemeMode = ColorSchemeMode.System,
            keyColor = Color(0xFF3482FF) // MIUIX 亮色主色参考值
        )
    }
    MiuixTheme(controller = controller, content = content)
}
```


### 7.9 风险与备选方案

**风险 1：MIUIX 实验性导致升级阻塞**  
MIUIX 的 API 变更不另行通知。缓解措施：在 `libs.versions.toml` 中锁定精确版本（如 `miuix = "0.9.4"`），**不自动追踪最新版**；将 MIUIX 相关的 `@Composable` 封装在 `shared/src/commonMain/ui/miuix/` 下，领域层和 ViewModel 不直接引用 MIUIX 类型。若某次升级引入破坏性变更，只需修改封装层，不影响转写/翻译业务逻辑。

**风险 2：工具链不匹配**  
若当前项目 Compose Multiplatform 版本低于 MIUIX 要求的 CMP 1.12，需先完成工具链升级（AGP、compileSdk、Kotlin 版本联动），再引入 MIUIX。建议在 Phase 1 启动前用一次 spike 验证：创建一个最小 KMP 模块，仅引入 `miuix-ui` + `miuix-navigation3-adaptive`，确认能编译通过并在 Android 设备上渲染 `Scaffold` + `NavigationBar`。若 spike 失败，**Phase 1–2 使用 Material 3 完成会议主界面**，Phase 3 将 UI 层替换为 MIUIX，推理层不受影响。

**风险 3：双栏布局在 MIUIX 下的滚动同步**  
`shouldShowSplitPane()` 提供了布局切换的入口，但“原文栏与译文栏按 segment 对齐滚动”仍需在 `LazyColumn` 层面自行实现（可通过 `LazyListState` 的 `firstVisibleItemIndex` / `firstVisibleItemScrollOffset` 联动）。MIUIX 不提供开箱即用的同步双栏容器，这部分逻辑与原文档 7.2 的设计一致，需在 UI 层单独实现并测试旋转屏幕后的状态保持。


### 7.10 对原实施阶段的影响

在 Phase 1 的交付内容中，**UI 骨架的框架选型需提前确定**：

- 若 MIUIX spike 通过：Phase 1 直接以 MIUIX `Scaffold` + `NavigationBar` + `Card` 构建手机单栏会议界面。
- 若 spike 不通过或工具链升级成本过高：Phase 1 以 Material 3 交付，**Phase 3 增加“UI 层迁移至 MIUIX”子任务**，迁移范围限定在 `commonMain/ui/`，不触及 `AsrEngine` / `TranslationEngine` 接口与 JNI 层。

Phase 4 的自适应 UI 工作在 MIUIX 下工作量显著低于自建方案，因为 `shouldShowSplitPane()` 和 `LocalIsWideScreen` 已经覆盖了手机/平板的断点判断与导航切换，Phase 4 的核心精力可以集中在双栏滚动同步、内存压力 UI 反馈和真机性能校准上。


**总结**：MIUIX 为会议转写翻译应用提供了一条与 KMP 架构对齐的 UI 路径，自适应布局能力可直接支撑手机/平板双形态。但它的实验性状态要求**版本锁定、依赖隔离、以及 Phase 1 的工具链 spike 验证**。若 MIUIX 在早期阶段构成阻塞，备选方案是“Material 3 先行、Phase 3 迁移”，迁移成本可控，因为 UI 层与推理核心之间已有 `AsrEngine` / `TranslationEngine` 的清晰边界。