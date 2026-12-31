# ReMeet 发布与上架指南

发布渠道：**GitHub Releases / 酷安**。本文档覆盖签名、GitHub Actions 自动发布、本地构建验证与酷安上架素材。

---

## 1. 签名

Release 包使用独立 keystore 签名（**不要提交到仓库**）：

| 文件 | 说明 |
|---|---|
| `keystore/remeet-release.jks` | 正式签名密钥，PKCS12，RSA 4096，别名 `remeet`，有效期 10000 天 |
| `keystore.properties` | 本地签名配置（`storeFile` / `storePassword` / `keyAlias` / `keyPassword`），已 gitignore |

> **务必备份** `keystore/remeet-release.jks` 与 `keystore.properties`。密钥丢失后将无法为已发布应用推送更新（只能更换包名重新上架）。

Gradle 读取顺序：`keystore.properties` → 环境变量 `KEYSTORE_FILE` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`。两者都缺失时 release 会回退 debug 签名并输出警告（仅限本地自测，禁止用于发布）。

当前证书 SHA-256 指纹：

```
17:B2:63:A7:92:EC:96:46:4C:C0:5B:0C:FE:6A:DE:9B:4E:5B:B1:49:57:03:23:3E:80:D7:B8:2B:0E:8B:66:64
```

---

## 2. 仓库与 GitHub Secrets

首次发布前，把仓库推到 GitHub 并写入 4 个 Secrets（`.github/workflows/release.yml` 读取）：

| Secret | 内容 |
|---|---|
| `KEYSTORE_BASE64` | `base64` 编码后的 `remeet-release.jks`（单行，无换行） |
| `KEYSTORE_PASSWORD` | keystore 口令 |
| `KEY_ALIAS` | `remeet` |
| `KEY_PASSWORD` | key 口令（PKCS12 与 keystore 口令相同） |

脚本一键上传（需 `gh auth login`，且已配置 `origin` 远端）：

```bash
git remote add origin git@github.com:HegeKen/ReMeet.git   # 如尚未配置
git push -u origin master
scripts/upload_release_secrets.sh                          # 或指定 owner/repo
```

脚本只通过 stdin 传递值，口令不会出现在命令行参数与 shell 历史中。

---

## 3. 发布流程

1. 确保工作区干净、单测与 release 构建通过（见第 4 节）。
2. 打 tag 并推送（版本号取自 tag，`versionCode` 自动使用 Actions run number 递增）：

```bash
git tag v1.2.0
git push origin v1.2.0
```

3. GitHub Actions `Release` 工作流自动执行：单测 → `assembleRelease` → `apksigner verify` → 生成 SHA-256 → 创建 GitHub Release（附带 `androidApp-release.apk` 与 `.sha256`），并上传 `mapping.txt` 作为 Artifact 保留 90 天（用于还原崩溃堆栈）。
4. 到 GitHub Releases 页面下载 APK，上传到酷安（酷安不支持从 GitHub 自动同步）。

### 版本号规则

- `versionName`：`-Premeet.versionName=1.2.0`，CI 从 tag `vX.Y.Z` 推导；本地默认 `1.2.0`。
- `versionCode`：`-Premeet.versionCode=N`，CI 使用 `github.run_number`；本地默认 `3`。**每次上架必须严格递增**，否则酷安/系统不允许覆盖安装。

### 本地构建 release APK

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
./gradlew :shared:testAndroidHostTest :androidApp:assembleRelease
# 产物：androidApp/build/outputs/apk/release/androidApp-release.apk
```

---

## 4. 发布前验证

```bash
APK=androidApp/build/outputs/apk/release/androidApp-release.apk
BT=~/Library/Android/sdk/build-tools/37.0.0

# 1) 签名与证书
$BT/apksigner verify --verbose --print-certs "$APK"

# 2) 包信息、权限、版本
$BT/aapt2 dump badging "$APK" | grep -E "package:|uses-permission|sdkVersion|targetSdkVersion|native-code"

# 3) 原生库与体积
unzip -l "$APK" | grep -E "\.so$|\.dex$"
ls -lh "$APK"
```

当前基线（v1.0.0 首次 release 构建）：APK 约 11 MB；仅 `arm64-v8a`；权限只有 `RECORD_AUDIO`、`INTERNET`、`ACCESS_NETWORK_STATE`；`usesCleartextTraffic=false`；release 无调试广播入口；64 项主机单测通过。

### 检查清单

- [ ] `keystore/` 与 `keystore.properties` 未被 git 跟踪（`git status` 确认）
- [ ] 已备份 keystore 与口令到安全位置
- [ ] GitHub Secrets 已配置且 tag 触发的 Actions 成功
- [ ] APK 签名证书为 `CN=ReMeet, OU=HeliLab, O=HeliLab`（非 Android Debug）
- [ ] `versionName` / `versionCode` 与本轮发布一致且 versionCode 递增
- [ ] 真机冒烟：首次启动、权限申请、模型下载/侧载、开始会议、导入、历史回放、导出、订正（无异常崩溃）
- [ ] 隐私政策链接可公开访问（见第 5 节）
- [ ] Release 说明（更新日志）已准备

---

## 5. 酷安上架素材

### 基本信息

| 字段 | 内容 |
|---|---|
| 应用名称 | ReMeet |
| 包名 | `cn.helilab.remeet` |
| 开发者 | HeliLab |
| 分类 | 效率 / 办公 |
| 一句话简介 | 完全离线的会议转写与翻译，音频不出设备 |
| 标签 | 离线、语音转文字、会议记录、实时翻译、本地 AI、隐私 |
| 系统要求 | Android 9+（API 28+），arm64-v8a，建议 8 GB 内存 |
| 安装包体积 | 约 11 MB（模型不随包分发） |
| 隐私政策 | <https://github.com/HegeKen/ReMeet/blob/master/docs/PRIVACY.md>（仓库改名后同步更新） |

### 应用介绍

> ReMeet 是一款完全离线的会议转写与翻译工具。语音识别、翻译与文稿订正全部在你自己的手机上完成，音频、转写文稿与译文不会上传到任何服务器，适合对隐私敏感的会议场景。
>
> **主要功能**
> - **离线语音转写**：本地 Qwen3-ASR 模型，麦克风或导入录音（WAV / MP3 / M4A / OGG / FLAC）均可转写，停顿处自然成句。
> - **离线翻译**：Hy-MT3 本地翻译模型，支持英、简中、繁中、日、韩、法、德、西、俄、葡、意、阿、泰、越 14 种目标语言；原文与译文双栏对照。
> - **文稿订正**：会议结束后可用本地 Qwen3.8 模型对整篇记录做错别字、标点与断句订正，保留原意并支持保存替换原文。
> - **历史回放与导出**：会议录音回放、逐句高亮跳转；支持 SRT / VTT / TXT 字幕与文稿导出、录音导出及系统分享。
> - **模型自管理**：模型不随安装包分发，应用内按需下载（镜像优先、断点续传、SHA-256 校验），也支持侧载导入与多量化版本并存，模型文件可随时删除。
> - **手机与平板自适应**：手机端底部导航 + 单列卡片，平板端侧栏 + 双栏布局，支持浅色/深色主题。
>
> **隐私说明**
> - 无账号、无广告、无统计埋点，不调用任何云端 AI 接口。
> - 网络仅用于下载模型文件，不传输你的录音与文本。
> - 所有会议记录与录音均保存在应用私有目录，卸载即彻底清除。

### 更新日志模板（v1.0.0）

```
首次发布。
- 完全离线会议语音转写（Qwen3-ASR）与本地翻译（Hy-MT3，14 种目标语言）
- 本地文稿订正（Qwen3.8-4B）
- 录音导入、历史回放、SRT / VTT / TXT / 录音导出
- 应用内模型下载（断点续传 + SHA-256 校验）与侧载导入
- 手机 / 平板自适应 Glass UI，浅色 / 深色主题
```

### 截图

现有真机截图位于 `docs/screenshots/`：

| 文件 | 尺寸 | 内容 |
|---|---|---|
| `meeting-compact.png` | 900×1500（竖版） | 会议页 · 手机布局（**首图推荐**） |
| `models-compact.png` | 900×1500（竖版） | 模型管理 · 手机布局 |
| `meeting-expanded.png` | 1600×1068（横版） | 会议页 · 平板双栏 |
| `models-expanded.png` | 1600×1068（横版） | 模型管理 · 平板 |
| `history-playback.png` / `history-playing.png` | 1600×1068（横版） | 历史回放 |
| `meeting-import.png` | 1600×1068（横版） | 导入转写中 |
| `settings-expanded.png` | 1600×1068（横版） | 设置 · 平板 |

> 若酷安页面对截图比例/数量有额外要求，可按其上传页提示裁剪或补拍竖版。

### 权限说明（审核用）

| 权限 | 说明 |
|---|---|
| `RECORD_AUDIO` | 会议录音与本地转写，仅点击「开始会议」后使用 |
| `INTERNET` | 应用内下载模型文件 |
| `ACCESS_NETWORK_STATE` | 判断网络状态以优化模型下载 |

不申请通知、存储、位置、通讯录等权限；不使用明文 HTTP（`usesCleartextTraffic=false`）。

---

## 6. 注意事项

- 模型不随 APK 分发，首次使用需在「模型管理」下载（ASR 约 1.2–2.2 GB、MT 约 1.3–5.2 GB、订正约 2.8 GB）或侧载导入，上架说明中需明确告知体积。
- 应用仅支持 `arm64-v8a`，且在 6 GB 内存机型上默认回退 1.8B 翻译模型。
- 依赖许可：llama.cpp（MIT）、transcribe.cpp（MIT），详见 `third_party/README.md`。
- 隐私政策、包名、仓库地址变更后，同步更新 `docs/PRIVACY.md` 与本文档中的链接。
