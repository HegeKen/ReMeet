# ReMeet

**离线会议转写与翻译 · Android / Kotlin Multiplatform**

在**完全离线**的条件下把会议语音转成文字，并把转写文本翻译成目标语言：ASR 使用本地 GGUF 模型 **Qwen3-ASR-1.7B**（经 `transcribe.cpp`），机器翻译使用本地 GGUF 模型 **Hy-MT3-7B / 1.8B**（经 `llama.cpp`）。音频、转写与译文全程留在设备上，适用于隐私敏感的会议场景。

`Kotlin 2.4.20` · `Compose Multiplatform 1.13.0` · `MIUIX 0.9.5-rc06（Glass）` · `Android 9+（minSdk 28 / targetSdk 36 / compileSdk 37.2）` · `arm64-v8a` · 包名 `cn.helilab.remeet`

> 技术设计详见 [Development.md](Development.md)；实现架构见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)；可视化设计图文档见 [docs/DESIGN.html](docs/DESIGN.html)（浏览器直接打开）。

---

## 核心特性

| 能力 | 说明 |
|---|---|
| 本地 ASR | Qwen3-ASR-1.7B（默认 Q4_K_M，约 1.23 GiB）经 `libremeet_asr.so`（transcribe.cpp JNI）运行；VAD 分块批处理，停顿处自然成句 |
| 本地翻译 | Hy-MT3-7B / 1.8B GGUF 经 `libremeet_mt.so`（llama.cpp JNI）运行，支持 14 种目标语言（英/简中/繁中/日/韩/法/德/西/俄/葡/意/阿/泰/越） |
| 确定性模型切换 | 手机端 7B 翻译模型无法与 ASR 同时常驻：`ModelLifecycleManager` 执行「释放 ASR → 加载 MT → 批量翻译 → 释放 MT → 重载 ASR」，翻译窗口期间 PCM 持续缓冲，恢复后补转写**不丢句** |
| 平板双模型常驻 | 总内存 ≥ 12 GB 且可用内存满足 `availMem ≥ MT 大小 × 1.6 + 500 MB` 时双模型同时常驻，ASR 不暂停，翻译延迟显著降低 |
| 低内存回退 | 总内存 < 7 GB（如 6 GB 机型）自动选用 Hy-MT3-1.8B；若按偏好 / 内存推荐的翻译模型未安装、但另有已安装且内存可承载的翻译模型，会自动回退使用（1.8B 优先），不再误报「未安装」；`onTrimMemory` 映射为内存压力级别，主动释放翻译引擎并暂停自动翻译 |
| 自适应 UI | Compact 手机：玻璃顶栏 + 底部 `GlassNavigationBar` + 单列卡片；Expanded 平板：可折叠 `GlassNavigationRail` + 40% 原文 / 60% 译文双栏；模型页为平板侧栏总览 + 双列模型网格 |
| Glass UI | MIUIX 0.9.5-rc06 Glass 组件：`GlassTopAppBar` / `GlassNavigationBar` / `GlassNavigationRail` / `GlassScrollableTabRow` / `GlassSegmentedTabRow` / `GlassDialog` / `GlassIconButton` / `GlassTextField`，卡片与按钮由 `glassPanel` 背景采样生成真实模糊；API < 33 自动退化为不透明填充 |
| 会议录音导入 | 会议页「开始会议」后的「导入」按钮：系统文档选择器（SAF）选 WAV / MP3 / M4A / OGG / FLAC → `MediaExtractor` + `MediaCodec` 解码 → 16 kHz 单声道 → 复用 VAD / ASR / 翻译链路生成会议记录 |
| 历史录音回放 | 历史详情内置播放器：播放 / 暂停、拖动进度、当前句高亮、点击时间码跳转；录音文件同时可导出 |
| 文档导出 | SRT / VTT / TXT / 录音都支持 **SAF「另存为文档」**（`ACTION_CREATE_DOCUMENT`）；原有系统分享（`ACTION_SEND` + FileProvider）路径保留，导出时二选一 |
| 模型自管理 | 模型不随 APK 打包：应用内下载（镜像优先、断点续传）、SHA-256 校验、侧载导入、多量化版本并存与删除 |
| 主题与隐私 | 跟随系统 / 浅色 / 深色，品牌色 `#3482FF`；无云端推理，数据不出设备 |

---

## 截图

真机实拍（小米 25091RP04C · Android 17 · arm64-v8a）：

| 文件 | 界面 | 要点 |
|---|---|---|
| [meeting-expanded.png](docs/screenshots/meeting-expanded.png) | 会议页（平板） | Glass 侧栏 / 顶栏 + 开始会议 / 导入按钮 + 40% 原文 / 60% 译文双栏 |
| [meeting-import.png](docs/screenshots/meeting-import.png) | 会议页 · 导入转写 | 「导入转写中」状态与进度、逐段出现的转写 |
| [meeting-compact.png](docs/screenshots/meeting-compact.png) | 会议页（Compact 手机布局） | 底部 GlassNavigationBar + 单列卡片 |
| [history-playback.png](docs/screenshots/history-playback.png) | 历史 · 回放控制 | 录音回放控制条、导出与工具 |
| [history-playing.png](docs/screenshots/history-playing.png) | 历史 · 播放中 | 正在播放的句段高亮 |
| [models-expanded.png](docs/screenshots/models-expanded.png) | 模型管理（平板） | 左侧固定「模型总览」+ 右侧 2 列玻璃模型卡片 |
| [models-compact.png](docs/screenshots/models-compact.png) | 模型管理（Compact） | 顶部总览 + 单列卡片 |
| [settings-expanded.png](docs/screenshots/settings-expanded.png) | 设置（平板） | GlassSegmentedTabRow 分段切换 |

![会议页 · 平板](docs/screenshots/meeting-expanded.png)

![模型管理 · 平板](docs/screenshots/models-expanded.png)

![历史 · 录音回放](docs/screenshots/history-playback.png)

---

## 架构总览

```text
┌──────────────────────────────────────────────────────────────────────┐
│  UI Layer · Compose Multiplatform 1.13.0 + MIUIX 0.9.5-rc06（Glass）│
│  Compact: 单栏玻璃卡片 + GlassNavigationBar · Wide: Rail + 双栏     │
└──────────────────────────────────┬───────────────────────────────────┘
                AppActions ↓       │       ↑ StateFlow<AppUiState>
┌──────────────────────────────────┴───────────────────────────────────┐
│  Domain / Session Orchestration（commonMain · 纯 Kotlin，可主机单测）│
│  AppController · MeetingOrchestrator · ModelLifecycleManager          │
│  SpeechChunker（能量 VAD）· TranslationTriggerPolicy · MemoryPolicy   │
└──────────────────────────────────┬───────────────────────────────────┘
     AsrEngine · TranslationEngine · AudioCapture · ModelStore（接口）
┌──────────────────────────────────┴───────────────────────────────────┐
│  Android 实现（androidMain / androidApp）                             │
│  TranscribeNative → libremeet_asr.so ← transcribe.cpp（Qwen3-ASR）    │
│  LlamaNative      → libremeet_mt.so  ← llama.cpp（Hy-MT3-7B / 1.8B）  │
│  AndroidAudioCapture · WAV 写入 · 导入解码 · MediaPlayer 回放 · SAF 导出 │
└──────────────────────────────────────────────────────────────────────┘
```

一次会议的数据路径：

```text
AudioRecord 16 kHz PCM16 ─► 20 ms 帧 ─► SpeechChunker（VAD 分块）─► 16 kHz 音频块
      ─► ASR 批处理（TranscriptSegment + 语言检测）─► 翻译触发判定
      ─► 翻译窗口 / 常驻 MT ─► 译文回填 Segment ─► UI 卡片或双栏
```

---

## 目录结构

```text
ReMeet/
├── README.md                         # 本文件
├── Development.md                    # 产品 / 技术规格（唯一原始设计文档）
├── settings.gradle.kts / build.gradle.kts / gradle.properties
├── gradle/libs.versions.toml         # 版本目录：Kotlin 2.4.20、AGP 9.2.1、CMP 1.13.0、MIUIX 0.9.5-rc06（锁定）
├── docs/
│   ├── CONTRACTS.md                  # 实现契约索引
│   ├── ARCHITECTURE.md               # 技术架构文档
│   ├── DESIGN.html                   # 单文件可视化设计图文档
│   └── screenshots/                  # 真机截图（8 张）
├── shared/                           # KMP 共享模块（com.android.kotlin.multiplatform.library）
│   └── src/
│       ├── commonMain/kotlin/cn/helilab/remeet/shared/
│       │   ├── domain/               # Models.kt · AppContract.kt · DeviceProfile.kt · TranslationTriggerPolicy.kt
│       │   ├── audio/                # AudioContracts.kt · SpeechChunker.kt
│       │   ├── inference/            # Engines.kt（AsrEngine / TranslationEngine / ModelSpec）
│       │   ├── model/                # ModelStoreContract.kt（ModelCatalog / ModelStore）
│       │   ├── platform/             # PlatformServices.kt
│       │   ├── session/              # MeetingOrchestratorApi.kt · ModelLifecycleManager.kt · MeetingOrchestrator.kt
│       │   ├── app/                  # AppController.kt · AppViewModel.kt
│       │   └── ui/                   # ReMeetApp.kt · theme/ · adaptive/ · screens/ · components/（唯一可引用 MIUIX 的包）
│       ├── androidMain/kotlin/cn/helilab/remeet/shared/
│       │   ├── audio/AndroidAudioCapture.kt
│       │   ├── model/AndroidModelStore.kt
│       │   ├── storage/              # AndroidSessionStore.kt · AndroidSettingsStore.kt
│       │   ├── device/               # AndroidDeviceProfileProvider.kt
│       │   └── inference/            # NativeBindings.kt · AndroidAsrEngine.kt · AndroidTranslationEngine.kt
│       └── commonTest/               # 纯逻辑主机单元测试
├── androidApp/                       # Android 应用入口
│   └── src/main/
│       ├── kotlin/cn/helilab/remeet/app/    # MainActivity.kt · ReMeetApplication.kt · AppGraph.kt
│       ├── AndroidManifest.xml
│       └── jniLibs/arm64-v8a/        # libremeet_asr.so · libremeet_mt.so（原生构建产物）
├── native/                           # JNI 封装源码：mt/llama_jni.cpp · asr/transcribe_jni.cpp
├── scripts/build_native.sh           # 交叉编译两个 .so（Android NDK 27.1，arm64-v8a）
├── third_party/                      # transcribe.cpp 源码快照、llama.cpp 预编译静态库与许可说明（见 third_party/README.md）
└── models/                           # 本地调试用模型下载缓存（.part，不随仓库分发）
```

---

## 环境要求

| 项 | 要求 |
|---|---|
| JDK | 21（构建脚本默认 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`） |
| Android SDK | `compileSdk 37.2`（`compileSdk { release(37) { minorApiLevel = 2 } }`，MIUIX 0.9.5-rc06 要求 ≥ 37.1）、`targetSdk 36`、`minSdk 28`；平台工具（`adb`）与 build-tools |
| Android NDK | 27.1（仅在需要重新编译 `.so` 时使用；仓库/产物已含预编译 `jniLibs/arm64-v8a/*.so`） |
| 设备 | 真机 **arm64-v8a**、Android 9（API 28）及以上；模拟器通常无法满足 7B 推理所需内存与性能 |
| 内存 | 建议 ≥ 8 GB 运行 7B 切换方案；6 GB 机型自动默认 Hy-MT3-1.8B；≥ 12 GB 平板可双模型常驻 |

Gradle Wrapper 已随仓库提供，无需单独安装 Gradle。

---

## 构建步骤

```bash
# 1) 指定 JDK 21（macOS 路径示例，按本机调整）
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home

# 2) 编译 Debug APK（含 :shared 与 :androidApp）
./gradlew :androidApp:assembleDebug
#    产物位于 androidApp/build/outputs/apk/debug/

# 3) 安装到已连接的 arm64 真机
adb install -r androidApp/build/outputs/apk/debug/*.apk
```

原生推理库（仅在修改 JNI 或需要重建时）：

```bash
./scripts/build_native.sh          # 重新构建 libremeet_asr.so 与 libremeet_mt.so → androidApp/src/main/jniLibs/arm64-v8a/
./scripts/build_native.sh asr      # 仅构建 libremeet_asr.so（transcribe.cpp）
./scripts/build_native.sh mt       # 仅构建 libremeet_mt.so（llama.cpp）
```

> 原生链接受 `-fvisibility=hidden -Wl,--exclude-libs,ALL` 限制，两个 `.so` 各自内嵌 ggml 且不互相污染符号；任一 `.so` 缺失时 JNI 绑定对象安全降级（`isAvailable = false`），应用不会崩溃。

主机单元测试（JVM）：

```bash
./gradlew :shared:testAndroidHostTest
```

发布构建（正式签名，需要本地 `keystore.properties` 或 CI 环境变量）：

```bash
./gradlew :androidApp:assembleRelease
# 产物位于 androidApp/build/outputs/apk/release/androidApp-release.apk
```

推送 `v*` tag 会触发 [.github/workflows/release.yml](.github/workflows/release.yml) 自动运行单测、构建签名 APK 并发布 GitHub Release。签名配置、Secrets 上传、发布检查清单与酷安上架素材见 [docs/RELEASE.md](docs/RELEASE.md)。

---

## 模型准备

模型文件**不随 APK 打包**。首次使用前请在「模型管理」页完成下载或侧载，否则会议页停在「模型未就绪」引导，不进入会议。

### 模型清单（与 `ModelCatalog` 一致）

| 家族 | 模型 | 文件名 | 量化 | 体积 | 建议总内存 | 说明 |
|---|---|---|---|---|---|---|
| ASR | Qwen3-ASR-1.7B | `Qwen3-ASR-1.7B-Q4_K_M.gguf` | Q4_K_M | 1.23 GiB（1.32 GB） | 4 GB | **手机默认**，WER 1.81% |
| ASR | Qwen3-ASR-1.7B | `Qwen3-ASR-1.7B-Q5_K_M.gguf` | Q5_K_M | 1.41 GiB（1.52 GB） | 6 GB | WER 1.65% |
| ASR | Qwen3-ASR-1.7B | `Qwen3-ASR-1.7B-Q6_K.gguf` | Q6_K | 1.58 GiB（1.69 GB） | 8 GB | WER 1.65%，平板 / 高内存设备可选 |
| ASR | Qwen3-ASR-1.7B | `Qwen3-ASR-1.7B-Q8_0.gguf` | Q8_0 | 2.04 GiB（2.19 GB） | 10 GB | WER 1.61%，最高精度 |
| MT | Hy-MT3-7B | `Hy-MT3-7B-Q4_K_M.gguf` | Q4_K_M | 4.79 GiB（5.15 GB） | 8 GB | chrF++ 43.83；手机端需先释放 ASR 再加载 |
| MT | Hy-MT3-1.8B | `Hy-MT3-1.8B-Q4_K_M.gguf` | Q4_K_M | 1.26 GiB（1.35 GB） | 4 GB | **总内存 < 7 GB 默认**，低内存回退 |
| MT | Hy-MT3-1.8B | `Hy-MT3-1.8B-Q8_0.gguf` | Q8_0 | 1.78 GiB（1.91 GB） | 6 GB | 1.8B 高精度量化 |
| 订正 | Qwen3.8-4B-Distill | `Qwen3.8-4B-Q4_K_M.gguf` | Q4_K_M | 2.59 GiB（2.78 GB） | 8 GB | 会议结束后订正记录，按需加载，不参与会议内切换 |

每个条目在目录中固定携带 `sizeBytes` 与 `sha256` 指纹，下载与导入必须校验通过后才对推理层可见。

> **订正模型为可选能力**：不安装不影响会议转写与翻译。安装后，会议结束且转写全部落盘，应用会在后台加载订正模型，对整篇文稿做一次订正（改错别字 / 标点 / 断句，保留原意），并在历史页展示「原文 + 订正」对照。提示词采用「先列问题清单（标点、断句是否合理等）、再输出订正稿」的两步格式，并逐行保留编号与时间轴；订正引擎显式关闭 Qwen3.8 的 thinking，避免思考链耗尽生成额度而无正文。写回前会校验每个原始编号与 `[时间]` 是否齐全一致，错位/漏行时用初审意见做一次导向重试，仍不合格则按失败处理。订正模型与翻译模型共用 `libremeet_mt.so`（qwen35 架构），但独立持有句柄与生命周期。

### 自动下载

1. 打开「模型管理」，至少下载一项 ASR（推荐 `Qwen3-ASR-1.7B-Q4_K_M`）与一项 MT；
2. 下载优先走 **hf-mirror 镜像**，失败后回退 HuggingFace 主源；网络中断时自动保留 `.part` 临时文件，下次从已下载字节处通过 HTTP `Range` 续传；
3. 下载完成后流式校验 SHA-256，校验通过才把 `.part` 原子重命名为正式 `.gguf`，状态变为「已安装」。

### 侧载导入

- **外部私有目录（adb push 即可）**：
  ```bash
  adb push Hy-MT3-1.8B-Q4_K_M.gguf /sdcard/Android/data/cn.helilab.remeet/files/models/
  ```
  在「模型管理」点击**刷新**：应用会按文件名 + 字节数识别该目录中的模型并直接使用；建议随后点「校验」重算 SHA-256。也可点「导入」把文件复制到内部私有目录并强制校验后使用。
- **应用内导入**：「模型管理 → 导入」选择本地 GGUF 文件（`importFromPath`）：先复制为临时文件 → SHA-256 校验 → 原子改名到 `filesDir/models/`。
- 正式存储位置：`/data/data/cn.helilab.remeet/files/models/`（内部私有目录）。

> 部分系统 / 文件管理器限制访问 `Android/data`，此时优先使用应用内导入；文件必须与目录中的文件名、字节数、SHA-256 完全一致。

---

## 使用指南

### 1. 开始会议

1. 首次启动确认「模型已就绪」（ASR 必须已安装且 `libremeet_asr.so` 可用）；
2. 进入**会议**页，点击开始并授予麦克风权限；顶部出现红色录音状态与计时；
3. 正常讲话，停顿后原文片段会增量出现在卡片中（每条片段是一次 VAD 分块转写的最终结果，并附带检测到的语言）。

### 2. 导入会议录音（语音转文字生成会议记录）

**会议**页「开始会议」右侧新增 **导入** 按钮，通过系统文档选择器（`ACTION_OPEN_DOCUMENT`，SAF）选取录音：

1. 支持 WAV / MP3 / M4A / OGG / FLAC 等系统可解码的音频；
2. 应用用 `MediaExtractor` + `MediaCodec` 解码，自动下混为单声道并重采样为 16 kHz PCM16；
3. 解码后的音频写入 `files/recordings/<sessionId>.wav`（与实时会议同一目录，可在历史页回放 / 导出）；
4. 复用实时会议同一套 `SpeechChunker → ASR → 翻译 → 订正` 链路逐段转写；导入期间显示「导入转写中」与进度；
5. 完成后自动保存为一条会议记录；会议名统一取**会议开始的本地日期-时间**（格式 `yyyy-MM-dd HH:mm`，例：`2026-12-23 00:43`），时长取音频时长；按设置触发本地订正。

> 语音模型与（可选的）翻译 / 订正模型就绪条件与实时会议一致；转写时按 25 秒音频一个背压窗口送入编排器，避免长录音占满内存。

### 3. 翻译何时触发

满足任一条件即触发翻译 `TranslationTriggerPolicy`：

- 当前待翻译文本以**句末标点**结束（`。！？.!?`）；
- 待翻译文本累计达到约 **100 字符**；
- 检测到 **≥ 3 秒长静音**（可自动进入翻译窗口）；
- 手动点击**「翻译当前段落」**。

### 4. 翻译窗口（手机端 · 切换模式）

7B 翻译模型无法与 ASR 同时常驻手机内存。触发翻译后应用短暂进入**翻译中**状态：

```text
停止派发新块 → 等待在途块转写完成 → 释放 ASR → 加载 Hy-MT3 → 批量翻译并回填译文
→ 释放 MT → 重新加载 ASR → 补转写翻译窗口期间缓冲的 PCM
```

- 窗口期间**录音不中断**：PCM 持续写入缓冲，恢复后补转写，**不丢句**；
- 切换开销约 3–5 秒（设计目标，取决于设备）；这是以「窗口」为单位换取不 OOM 的确定性取舍；
- 平板满足常驻条件时**没有翻译窗口**：句子转写完成后立即异步翻译。

### 5. 双栏阅读（平板 / 宽屏）

宽屏（`widthDp ≥ 840`，`GlassNavigationRail` 展开）下会议页为双栏；宽屏的判定仍是 `widthDp ≥ 840 || (widthDp ≥ 600 && widthDp > height)`：

- 左栏 40%：原文转写流；右栏 60%：译文流；
- 两栏按 segment 对齐**同步滚动**，当前正在翻译的片段高亮。

### 6. 历史、模型管理与设置

- **历史**：List-Detail 查看已完成会议。会议记录名称统一为「会议开始的本地日期-时间」（`yyyy-MM-dd HH:mm`）；详情顶部是**录音回放**玻璃控制条：播放 / 暂停、拖动进度、显示「当前位置 / 总时长」；逐句对照，正在播放的句段会高亮，点击任一时间码跳转到该录音位置。可删除单条会话（不影响正在进行的会议）；
- **模型管理**：平板（Expanded）左侧固定「模型总览」侧栏（安装进度 / 就绪状态 / 部署形态 / 设备内存 / 重新扫描），右侧双列模型网格；手机与 Medium 为顶部总览 + 响应式双列 / 单列网格。下载 / 取消 / 校验 / 导入 / 删除，查看进度与失败原因；
- **设置**：翻译开关、目标语言、自动翻译与自动翻译窗口、ASR 量化、翻译模型偏好（自动 / 7B / 1.8B）、线程档位（省电 2 线程 / 平衡 ≤4 / 性能 ≤6）、音频输入（麦克风 / 语音识别优化 / 系统内录）、主题（跟随系统 / 浅色 / 深色）。

### 7. 会议记录订正与导出

会议结束、转写全部落盘后，若已安装订正模型且内存充足，应用会在后台自动订正整篇文稿（底部显示「正在订正会议记录」横幅）。也可在历史详情页点**「订正记录」**手动触发或重试。订正只改错别字 / 标点 / 断句，订正结果先保存在 `correctedText` 中并在原文下方显示「订正：…」；默认保留原文供对照，重启后订正对照也不会丢失。订正提示词要求先逐行核查标点与断句是否合理（过长句补断、误断处合并、跨行接续句的句末标点修正），再输出订正稿；同时保持行数、顺序、序号与时间轴不变。模型漏行/合并行或改动时间轴时不会写回：会用初审意见做一次导向重试，仍不通过则保留原文并提示失败。

历史详情页还会在存在订正稿时显示**「保存替换原文」**。二次确认后，应用把每段 `correctedText` 写回正式转写 `text` 并写入 `sessions.json`；此后重启应用仍显示订正后的正文（原 ASR 原文不再保留，不可撤销）。

历史详情页提供四个导出入口：**SRT / VTT / TXT / 导出录音**。每次点击都会弹出玻璃对话框，提供三种方式（另可取消）：

- **另存为新文档…**：走 Android Storage Access Framework（文档提供程序）——`Intent.ACTION_CREATE_DOCUMENT` 打开系统新建文档界面，由用户选择下载、云盘、SD 卡等位置；应用用 `ContentResolver.openOutputStream(uri)` 写入文本或复制 WAV。遇到同名文件时系统会生成 “name (1).ext” 副本，不会替换旧文件。
- **保存替换已有文档…**：用于覆盖旧文件。`Intent.ACTION_OPEN_DOCUMENT` 让用户选中已有文档，再以 `"wt"`（截断）模式覆盖写入（provider 不支持 `"wt"` 时回退 `"w"`）；不会另外生成 “(1)” 副本。录音导出同样支持保存替换已有录音。
- **分享（保留原路径）**：仍写入应用外部私有目录 `Android/data/cn.helilab.remeet/files/exports/`，再通过 FileProvider `content://` URI + `ACTION_SEND` 系统分享面板发出。

导出文件名直接使用「会议开始的本地日期-时间」作为基础名（如 `2026-12-23 00_43.srt`；冒号等文件名非法字符替换为下划线），不再追加 session id。格式说明：**SRT / VTT** 为带时轴字幕，时间轴以会议开始为 0 点，默认使用订正文本；**TXT** 为纯文稿（含时长、订正全文、逐句记录）；**导出录音**为 16 kHz 单声道 PCM16 WAV。录音原始文件在内部私有目录 `files/recordings/<sessionId>.wav`。设置页可关闭「自动订正会议记录」与「保存会议录音」。

---

## 测试

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
./gradlew :shared:testAndroidHostTest
```

`shared/src/commonTest` 以纯 JVM 主机测试覆盖不依赖 Android 的领域逻辑：

- `SpeechChunker`：静音 700 ms 切块、最长 25 s 强制切块、250 ms 重叠、300 ms 最短语音、长静音标记、会话结束 flush；
- `TranslationTriggerPolicy`：句末标点、累计字符阈值、句子结束判定；
- `MemoryPolicy`：档位推荐、线程档位、`canCoReside` 双常驻判定；
- `ModelLifecycleManager`：切换顺序（先释放后加载）、互斥串行、常驻模式不释放、失败恢复；
- `MeetingOrchestrator`：会话状态迁移、翻译窗口期间 PCM 缓冲与恢复补转写、内存压力响应。

真机回归要点见 [Development.md §10](Development.md)（模型反复加载/卸载、切换期间不丢句、`am send-trim-memory` 压力注入、分块边界质量、双栏滚动同步、低内存回退 1.8B）。

---

## 隐私声明

完整隐私政策见 [docs/PRIVACY.md](docs/PRIVACY.md)。

- **完全离线推理**：ASR 与 MT 均在本机 CPU 上运行，不调用任何云端推理接口；音频、转写文本、译文与会话历史仅保存在应用私有目录（`filesDir`）。
- **网络仅用于模型下载**：`INTERNET` / `ACCESS_NETWORK_STATE` 权限只服务于「模型管理」中显式发起的模型下载（hf-mirror / HuggingFace）；不进行遥测、统计或广告上报。
- **麦克风**：`RECORD_AUDIO` 仅用于会议采集；不在后台静默录音，不申请投屏 / 内录授权（系统内录默认安全降级不可用）。
- **数据可删除**：会话历史、设置与模型文件均可由用户在应用内删除；`android:allowBackup="false"`，不参与系统云备份。
- 卸载应用即清除全部本地数据。

---

## 已知限制

| 限制 | 说明 |
|---|---|
| ASR 非严格流式 | transcribe.cpp 中 Qwen3-ASR 为离线批处理路径（`streaming: false`）；ReMeet 用 VAD 分块实现句段级增量转写，连续无停顿讲话会在 25 s 处强制切块 |
| 手机端翻译为窗口式 | 7B 加载期间 ASR 暂停，翻译延迟以窗口为单位；6 GB 及以下机型自动回退 Hy-MT3-1.8B（译质低于 7B） |
| 7B 内存门槛 | 6 GB 设备运行 7B 属于边缘可行（依赖系统回收）；8 GB 起稳定；双模型常驻要求总内存 ≥ 12 GB 且可用内存满足公式（见架构文档 §6） |
| 系统内录 | 依赖 Android 10+ `AudioPlaybackCapture` 与 `MediaProjection` 授权；当前版本不主动申请投屏授权，该输入源默认不可用，建议使用麦克风 / 语音识别音源 |
| 仅 arm64-v8a | 32 位设备不纳入支持；不提供 armeabi-v7a |
| 模型体积 | 模型不随 APK 分发，首次使用需下载 1.2–5.2 GB（可用侧载） |
| 延迟为设计目标 | 30 s 块转写 ≤ 5–8 s、单句翻译 ≤ 3–6 s、切换 ≤ 3–5 s 均为 4 线程 ARM 中端机的设计预期，需真机校准 |
| MIUIX 实验性 | MIUIX 0.9.5-rc06（含 Glass）为 RC 版本，API 可能变更：版本已在 `gradle/libs.versions.toml` 锁定，且依赖严格隔离在 `shared/.../ui` 包 |
| Glass 兼容 | Glass 模糊依赖 RuntimeShader（Android 13 / API 33+）；API 28–32 上自动退化为不透明主题填充（已在 Manifest 对 `miuix-blur` 做 `tools:overrideLibrary`） |
| 导入支持格式 | 依赖系统 `MediaExtractor` / `MediaCodec` 支持的音频容器，常见 WAV / MP3 / M4A / OGG / FLAC 可用；DRM 音频、部分非常规编码可能无法解码 |
| 说话人区分 | 当前转写不区分说话人（Qwen3-ASR 不输出 speaker）；离线声学 diarization 可行但需新增声纹模型与流水线，方案 / 风险 / 工作量见 [docs/SPEAKER_DIARIZATION.md](docs/SPEAKER_DIARIZATION.md) |
| 目标平台 | 当前仅交付 Android；KMP 结构保留 iOS 等平台扩展位，但未实现 |

---

## 致谢与许可

ReMeet 建立在以下开源工作之上，感谢各上游作者与社区：

| 项目 | 用途 | 许可 |
|---|---|---|
| [Qwen3-ASR-1.7B](https://huggingface.co/handy-computer/Qwen3-ASR-1.7B-gguf) | 本地语音转写模型权重 | Apache-2.0 |
| [Hy-MT3（7B / 1.8B）](https://huggingface.co/tencent/Hy-MT3-7B-GGUF) | 本地机器翻译模型权重 | Apache-2.0 |
| [llama.cpp](https://github.com/ggml-org/llama.cpp) | LLM 推理内核（`libremeet_mt.so`） | MIT |
| [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp) | ASR 推理内核（`libremeet_asr.so`） | MIT（`third_party/transcribe.cpp/LICENSE`） |
| [MIUIX](https://github.com/compose-miuix-ui/miuix)（`top.yukonga.miuix.kmp`） | Compose Multiplatform UI 组件库 | Apache-2.0 |
| [Compose Multiplatform / Kotlin](https://www.jetbrains.com/compose-multiplatform/) | 跨平台 UI 与语言工具链 | Apache-2.0 |

- 第三方源码、预编译库与完整许可说明见 `third_party/README.md` 及各子目录 `LICENSE`；
- 模型权重不随本仓库分发，`ModelCatalog` 仅包含文件名、大小与 SHA-256 指纹；模型的使用须遵守其各自的模型许可；
- ReMeet 应用源码的开源许可由仓库根目录 `LICENSE` 声明（若未提供，请以仓库维护者说明为准）。

---

<p align="center"><sub>ReMeet · 离线会议转写与翻译 · 数据不出设备</sub></p>
