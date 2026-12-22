# 说话人区分（Speaker Diarization）可行性探讨

> 结论：**可以实现，且可以完全离线**；但它不是现有 ASR 的一个开关，而是需要新增一套
> 「声纹分割 / 嵌入 / 聚类」模型与流水线。建议按「先导入 / 历史后处理、后实时」分阶段做，
> 并标记为实验性功能。

## 1. 现状与边界

- 当前转写引擎是 **Qwen3-ASR-1.7B**（transcribe.cpp）。它是 audio-LLM 批处理路径，输出只有
  「文本 + 检测语言」，**不输出说话人**，也没有 speaker token 可解析。
- 现有 `TranscriptSegment` 只有 `text` / `language` / `translation` / `correctedText` 等字段，
  没有 speaker；`SpeechChunker` 把音频切成 0.7 s 静音或 25 s 上限的块，一个块里可能包含
  多个说话人（例如两人抢话、无长停顿的轮流发言）。
- 因此「区分说话人」是独立于 ASR 的 **speaker diarization**：需要回答「谁在什么时间段说话」，
  再把说话人标签按时间对齐到 ASR 的句子 / 段落。
- 现有「完全离线、数据不出设备」的隐私承诺不受影响——**只要使用本地声学模型**。调用云端
  diarization API 而不改隐私声明是不可接受的。

## 2. 可选方案对比

| 方案 | 做法 | 离线 | 效果 | 代价 |
|---|---|---|---|---|
| **A. 本地声学 diarization（推荐）** | 手写 VAD 后：说话人分割 → 声纹 embedding → 聚类 → 对齐 ASR 段 | ✅ | 1–4 人清晰会议可用；重叠语音 / 远场 / 抢话会出错 | 新增模型 ~几十 MB、JNI/推理库、聚类、UI；中等工作量 |
| B. 文本 / LLM 猜测 | 让语言模型根据「好的、我同意」等用语猜说话人轮次 | ✅ | 只是猜测，不能真正区分声音；不能作为会议纪要事实 | 工作量小，但**不建议** |
| C. 换 diarization-capable ASR | 使用带 speaker 输出的端到端模型 | 部分可行，但需要新的推理栈 / 更大模型 | 取决于模型 | 现有 arm64 离线栈要推翻，成本最高 |
| D. 云端 diarization | 上传音频给云 API | ❌ | 通常最好 | 违背离线 & 隐私承诺，排除 |

### 推荐：A（本地声学 diarization）

可评估的现成组件：**sherpa-onnx** 的离线 speaker diarization 示例栈
（pyannote 风格「speaker segmentation」模型 + WeSpeaker / 3D-Speaker 的 speaker embedding
模型 + 层次聚类 / 余弦阈值聚类）。它以 ONNX Runtime 在手机 CPU 上运行，Apache-2.0；具体
模型权重各有自己的许可，**正式分发前要逐个确认许可并记录 SHA-256**（与现有模型目录相同）。
也可用其他同类的声纹 embedding（如 CAM++、ECAPA-TDNN）替换。

流水线（导入 / 历史场景，整段音频已知）：

```text
16 kHz mono PCM
  → 现有 SpeechChunker 的 VAD 边界（粗切）
  → 说话人分割模型：在每个 10s 左右窗口里找 speaker-change 边界
  → 按边界切小段，逐段提取 speaker embedding（512 维左右）
  → 聚类（agglomerative / 阈值 + 最小簇时长过滤），估计说话人数 k
  → 将 speaker 标签映射到 TranscriptSegment（按时间重叠最长）
  → 对跨说话人的 ASR 块：在说话人边界处重新切分后重转（或至少标记“多人”）
  → Ui 显示「说话人 1 / 2 …」，导出 SRT / TXT 带说话人
```

实时会议也可以做，但需要改成在线聚类（维护 speaker centroid，新段绪与阈值匹配/新建），
分割 / embedding 必须和录音并行，复杂度和 CPU 占用都更高。建议先做导入 + 历史“重新分析”。

## 3. 在 ReMeet 里的改动点

1. **领域模型**：`TranscriptSegment` 加 `speakerId: String?`；`MeetingSession` 可加
   `speakerCount` / 可选的自定义 speaker 名（“说话人 1 → 张三”）；别忘了
   `ignoreUnknownKeys` 向后兼容旧 sessions.json。
2. **数据落盘**：sessions.json 持久化 speakerId；旧记录为 null（显示为「未区分」）。
3. **模型管理**：`ModelFamily` 新增 `SPEAKER`（分割 + embedding 两个文件），走现有
   下载 / 校验 / 删除 / 侧载；设置页加「区分说话人（实验性）」开关（探测不到模型则灰显）。
4. **推理层**：新增 `SpeakerDiarizationEngine` 接口（commonMain）与 Android 实现；
   选择 ONNX runtime/sherpa-onnx AAR 或自己包 JNI；只在 ASR 模型释放后运行（在
   `Correction` 之前/之后二选一），避免与 ASR 抢内存。
5. **编排 / 触发**：导入完成（或会议结束）后自动跑；历史详情提供「重新分析说话人」。
6. **UI**：`SegmentCard` / `HistorySegmentCard` 的 TagPill 加「说话人 1」（不同颜色）；
   历史详情增「说话人数」信息；可改名。
7. **导出**：TXT / SRT / VTT 增加 speaker（如 SRT `<v 说话人 1>` 或 `[说话人1]` 前缀，
   TXT 加 speaker 列）；导出文件名 / 会话标题规则不变。
8. **测试**：纯 Kotlin 的聚类/对齐可主机单测；“speaker 不改 ASR 文本”的回归；真机音质
   （远场、重叠、单人、4 人）的评估。

## 4. 预期效果与风险

- **清晰、1–4 人、每人每次发言 > 2–3 秒的会议**：预期可用，能显著提升「谁说了什么」。
- **重叠说话 / 抢话 / 远场麦克风 / 很短的语气词**：说话人数可能分错或同一个人被拆成
  「说话人 1 / 2」；这是声学 diarization 的固有局限，需要 UI 上允许改标签，不要当绝对事实。
- **说话人数 k** 需要估计，不能总知。建议 UI 显示「检测到 3 位说话人」并允许手动合并。
- **延迟 / CPU**：离线后处理一般能接近 / 快于实时（需实测）；实时并行会影响当前
  切换模式的时间预算（ASR 释放 → 加载 MT 已很紧）。
- **包体积**：sherpa-onnx / ONNX Runtime 的 AAR 会增加 APK；模型按现有「应用内下载」方式
  按需加载可以接受。
- **工作量的粗略估计**：POC（sherpa-onnx 跑通一段 WAV、给出 speaker turn）1–2 天；
  接入、模型管理、UI、导出、测试约 1–2 周。先做导入/历史离线模式风险最低。

## 5. 建议的落地顺序

1. **POC**：不改 UI，直接对导入的 WAV 跑 sherpa-onnx 示例，人工对比「按时间对齐的 speaker
   turn」和当前 6 段转写结果，测 DER / 主观感受与耗时。
2. **数据模型 + 导出先行**：加 speaker 字段，导入 / 历史能看到标签（可先跑离线模型）。
3. **设置开关 + 模型下载**：「区分说话人（实验性）」；无模型不影响现有功能。
4. **实时**：视 POC 效果与设备预算再决定（在线聚类比离线批次难得多）。

> 如果决定要加：只要「导入 / 历史后处理」还是也要实时？常见会议预期有几位说话人？
> 愿意接受多大的额外模型下载（~几十 MB）？有了这三点就可以按上面的路线开工。
