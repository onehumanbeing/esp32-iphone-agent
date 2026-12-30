<h1 align="center">Manina AI 安卓版</h1>

<p align="center"><a href="README.md">English</a> · <b>中文</b></p>

<p align="center">
  <b>告诉 Manina 要做什么，一块小板子替你在这台安卓手机上点按和打字。</b><br>
  <a href="../README.zh-CN.md">ESP32 iPhone Agent</a> 的安卓版：被操作的手机自己运行这个 App。<br>
  这个文件夹里两部分都有：App（<code>app/</code>）和板子的安卓固件（<code>firmware/</code>）。
</p>

<p align="center"><img src="docs/cover.png" alt="Manina AI 安卓版" width="640"></p>

<p align="center">
  <a href="https://play.google.com/store/apps/details?id=ai.manina.agent"><img src="https://img.shields.io/badge/Google%20Play-Manina%20AI-111111?style=for-the-badge&logo=googleplay&logoColor=white" alt="Google Play 下载"></a>
  <a href="https://github.com/onehumanbeing/esp32-iphone-agent/releases/download/android-app-0.2.19/manina-ai-android-0.2.19-oss.apk"><img src="https://img.shields.io/badge/%E4%B8%8B%E8%BD%BD%20APK-0.2.19-111111?style=for-the-badge&logo=android&logoColor=white" alt="Download APK"></a><br>
  <sub>Google Play 版（Android 7.0+）：内置 Manina AI Free，免账号、不用 key。开源版 APK（Android 6.0+）：配你自己的模型服务商 key（设置 › 模型）。</sub>
</p>

<p align="center">
  安卓版对你有用的话，给仓库点一颗 <a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers">⭐ 就帮大忙了</a>：更多人能因此看到它。
  &nbsp;<a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers"><img src="https://img.shields.io/github/stars/onehumanbeing/esp32-iphone-agent?style=flat-square&color=111111&logo=github" alt="GitHub stars"></a>
</p>

> 安卓版由 AI 编程助手基于 iOS 版几乎一次移植出来，再在真机上测试。遇到 bug 请开 issue 并附上那次运行的 trace（记录 › 某次运行 › ⋯ › 导出 trace），我们来分析。已正式上架 [Google Play](https://play.google.com/store/apps/details?id=ai.manina.agent)。

## 这是什么

你输入一个任务（「打开 WLAN」「打开微信给张三发你好」）。App 看屏幕，向 Manina 的模型要下一步，再由板子执行，直到任务完成或需要你来。

| 部分 | 怎么做 |
| --- | --- |
| 眼睛 | Android 屏幕录制（MediaProjection），每个任务都会询问，只在任务运行时截屏 |
| 大脑 | 规划器写步骤，模型根据屏幕选每一步。Play 版走 Manina AI Free（Manina 的规划模型和执行模型，与 iOS 同一条路线）；`oss` 版用你自己的模型服务商 |
| 手 | ESP32 板子，作为蓝牙触控笔、鼠标和键盘与手机配对；App 通过 BLE 给它发指令 |

不用无障碍服务，不用 adb，不用 root。输入来自真实的配件，就像蓝牙鼠标。

**没有板子？**「不用板子试试」运行同样的循环，但把每一步（「点按：设置」）显示在 App 和通知里；你自己做完再点「下一步」。不会替你点任何东西。

## 你需要

- 一台安卓手机，Android 6.0 或更新（Play 版需要 Android 7.0）。
- 一块刷了安卓固件的 ESP32-S3 板子（标准 8 MB，或加 `--flash-16m` 支持 16 MB Flash / OPI PSRAM 板子如 ESP32-S3-WROOM N16R8）：`firmware/build.sh <端口>`（见[固件](#固件)）。
- Google Play 版：不需要别的。Manina AI Free 不用账号就能用（手机经过 Play Integrity 校验）。
- `oss` 版（本仓库）：你自己的模型服务商 key（设置 › 模型），任何支持图片输入的 OpenAI 兼容接口都行。

## 已实测的手机

真手机加真板子，从配对到跑任务全流程：

| Android | 手机 | App | 测了什么 |
| --- | --- | --- | --- |
| 6.0.1 | 小米 Mi Note（MIUI 9） | 0.2.4 | 配对（在系统蓝牙设置里）、设置和计算器任务、固件升级、CLI |
| 11 | 红米 Note 11 5G（MIUI 12.5，无谷歌服务） | 0.2.5 | App 内配对、计算器 12+34（8 步）、设置里搜索并输入中文 |
| 12 | 红米 Note 11 5G（MIUI 13） | 0.2.6 | App 内配对，然后 15 个不同任务，通过 14 个：计算器、设置里看 Android 版本和存储空间、深色模式、计时器和闹钟（时钟）、日历、中文便签、浏览器搜索、天气、文件管理、相册、应用商店搜索。还不行：拖动亮度滑块 |
| 13 | 红米 Note 11 5G（澎湃 OS 1.0） | 0.2.7 | App 内从头配对（约 25 秒），然后 15 个不同任务，通过 14 个：计算器（5 道算式）、设置里看 Android 版本和存储空间、深色模式、计时器和闹钟、日历、中文便签、浏览器搜索、天气、文件管理、应用商店搜索、深色模式下跑任务、通知权限弹窗。相册里没有照片，「最近一张照片」没有答案 |

## 快速上手

1. 在 **[Google Play](https://play.google.com/store/apps/details?id=ai.manina.agent)** 安装 **Manina AI**（Android 7.0+，免 key），或[下载开源版 APK](https://github.com/onehumanbeing/esp32-iphone-agent/releases/download/android-app-0.2.19/manina-ai-android-0.2.19-oss.apk)（Android 6.0+，系统问时允许浏览器安装应用），或者自己构建（见[构建](#构建)）。
2. 打开它，阅读说明后点 **同意并继续**。
3. **设置 › 模型**：选一个服务商，填它的 key（Play 版不需要）。
4. **设置 › 板子 › 配对板子**：在手机旁打开板子，在 Android 的列表里选中并确认。App 会检查 Android 是否把它连接成指针和键盘。
   在把板子当作鼠标的手机上（Android 6 的内核），点一次 **校准指针**。详见[第一次打开](#第一次打开一步步来)。
5. 输入任务，点 **运行**，确认，并允许截屏。随时可以停止：App 里或通知里的 **停止**。

## 账号和模型

App 需要一个"大脑"（看屏幕、决定每一步的模型）。用哪个取决于你装的版本：

| 版本 | 大脑 | 账号 |
| --- | --- | --- |
| Google Play 版 | **Manina AI Free**：Manina 的规划模型加 Manina 自己的执行模型，每天有免费额度 | 不需要。手机用 Play Integrity 校验一次，不用注册，也不用 key |
| `oss` 版（本仓库，上面的 APK） | **你自己的模型服务商**，在 设置 › 模型 里填 | 不需要。填服务商的 key 就行 |

设置 › 模型 里的服务商：OpenAI、Google Gemini、通义千问（国内 / 国际）、DeepSeek、OpenRouter（免费视觉模型能用，
但慢：大约每分钟 20 次、每天 50 次，一次任务要 20–40 次）、NVIDIA、Nebius、H Company、智谱 GLM，或者 **其他**：任何
支持图片输入的 OpenAI 兼容 `/chat/completions` 接口。从服务商的列表里选模型（只列视觉模型）或手动填 id；Extra body
JSON 会随每次请求发送。

用 manina.ai 账号登录（以及粘贴 Manina key）的安卓版还在完善，在那之前 Play 版里先隐藏。key 和登录凭据用 Android
Keystore 加密，只存在这台手机上。

## 第一次打开，一步步来

1. **欢迎**：App 做什么、把什么发到哪里。点 **同意并继续**，或者 **暂不** 先随便看看。
2. **连接小板**：点 **配对板子**（Android 8 及以上用系统自带的设备选择器；更早的版本做一次短扫描）。接着两项会变绿：
   *已配对*、*已连接为指针和键盘*。如果手机把板子当成鼠标，还会让你 **校准** 一次（板子移动光标，App 看它落在哪）。
   - Android 6/7 上找不到？先在手机的蓝牙设置里配对 "ESP32 Agent XXXX"，回到 App，在 **选择已配对的板子** 里点它。
   - 还没有板子？点 **试试演示**，播放一个带截图的示例任务，不会点任何东西，也不发送任何数据。
   - 每一步都可以点 **稍后**，首页会显示还差什么。
3. **模型**（`oss` 版）：设置 › 模型，选服务商，填 key。Play 版不需要这一步。
4. **首页** 有四个标签：*开发板*、*录屏*、*指针*、*模型*。灰色的就是还没完成的，点它去补上。
5. **小米 / 红米 / POCO**：MIUI 默认不让应用在后台打开别的应用。点首页上的提示（或 设置 › 应用设置 › Manina AI › 其他权限），
   打开 **后台弹出界面**，Manina 就能直接打开应用，不用在桌面上找图标。
6. **键盘**（可选）：设置 › 键盘 › **在安卓设置中打开**，再打开 **Manina 键盘**。之后任务里的输入会经它原样填入
   （任何语言、emoji）：Manina 只在这一步切到它，读回输入框确认，再切回你的键盘。密码框里从不使用。不开的话由板子输入
   字母、数字和常用符号。MIUI 上同样需要上面的后台弹出界面权限。

## 日常使用

- **助手**（首页）：输入任务或点一个示例，点 **开始**。每次任务前 App 会说明要共享什么，然后 Android 请求录屏授权。
  卡片上实时显示计划和每一步。在这里或通知里 **暂停** / **停止**。拿不准时它会问你：**接管**（你来做这一步，做完交还）
  或 **跳过这步**。
- **不用板子**：同样的流程，但每一步（"点：设置"）显示在 App 和通知里，你来点，然后点下一步。
- **记录**：每次运行和结果。点进去逐步回看模型当时看到的画面，标记结果不对，对 AI 输出点 **举报**，
  或者 **⋯ › 导出 trace** 用来报 bug。
- **录制**（右上角）：你自己做一遍任务，它变成一个 **Intent**，以后点 ▶ 就能重跑。完成的运行也能存成 Intent；运行时修正了
  Intent 里的步骤，Intent 会自动更新。
- **文件**：Agent 记下的笔记、保存的结果和日志，只存在这台手机上。可以分享、导入或导出文件夹。

## 安全设置（设置 › 记录）

- **先问我**：遇到无法撤销的步骤（永久删除、批准、打电话、接受条款）和付款前，Agent 会停下来在通知里问你。可选范围：
  付款、发送、删除 / 付款和无法撤销的 / 只有无法撤销的。
- **无人值守**：你没回应时任务继续；提示等两分钟后跳过或停止。高风险步骤不会自动批准，也绝不会输入锁屏密码。
- **提前看**（默认开启）：屏幕基本静止时就开始下一次模型请求，手势发出前会对照最新画面再检查一次。另有 **回放画面模糊**
  和 **Intent 从运行中学习**。

## 构建

```bash
cd android
./gradlew assembleOssDebug          # Android 6+ 的调试 APK（app/build/outputs/apk/oss/debug/）
./gradlew testOssDebugUnitTest      # 单元测试
./gradlew bundlePlayRelease         # 签名的 Play 包（app/build/outputs/bundle/playRelease/）
```

- JDK 17 或 21（Android Studio 自带的 JBR 即可：`export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`）。
- 两个 flavor：`play`（minSdk 24，Play 的自动保护要求）和 `oss`（minSdk 23，GitHub 和侧载）。应用 ID 都是 `ai.manina.agent`；调试版加 `.debug`。
- 正式版签名读取 `~/.android-manina/keystore.properties`（`storeFile`、`storePassword`、`keyAlias`、`keyPassword`），或 `MANINA_ANDROID_KEYSTORE_PROPERTIES` 指定的文件。没有就不签名。

### 代码地图

| 路径 | 内容 |
| --- | --- |
| `board/HidCommands.kt` | 发给板子的所有指令字符串（点按、滑动、按键、输入、粘贴、复位） |
| `board/Pointer.kt` | 触控笔（绝对坐标）或鼠标（归位 + 移动，需校准），以及 App 如何选择 |
| `board/BoardLink.kt`、`BoardPicker.kt`、`Pairing.kt` | BLE GATT 连接、配套设备选择器/扫描、配对和 `hid` 检查 |
| `run/RunLoop.kt`、`act/` | 运行循环和 `/act` 解析，移植自 Manina CLI |
| `run/Phone.kt` | 板子模式和不用板子的引导模式 |
| `capture/` | 截屏、540 宽 JPEG、画面变化和黑屏检测 |
| `api/` | Manina API、登录交接（127.0.0.1 回调）、密钥、Keystore 加密、举报 |
| `service/TaskService.kt` | 任务的前台服务，带停止按钮 |
| `data/` | 运行记录（每步画面，只存在本机）和保存的意图 |
| `ui/` | 仿照 iOS App 的 Compose 界面：助手、记录、逐步回放、意图、设置向导、设置 |

## Harness（adb，开发用）

```bash
export ANDROID_SERIAL=<adb devices 里的序列号>
android/harness/build.sh                 # 调试 APK + 单元测试（FLAVOR=oss|play）
android/harness/install.sh               # 安装
android/harness/run.sh "打开设置"         # 从 Mac 启动任务（仅调试版）；--no-board 为引导模式
android/harness/shot.sh                  # 截图到当前任务的 trace 目录
android/harness/logs.sh [-f]             # App 日志（tag Manina）
android/harness/signin.sh                # 通过 adb 完成沙盒登录（调试版）
android/harness/pull.sh                  # App 自己保存的每步画面 + result.json
```

每个任务一个目录：`android/harness/traces/<UTC 时间>-<任务>/`，包含 `task.json`、`shot-NN.png`、`logcat.txt` 和 `app/`（每步发送的画面 `NN.jpg` 和 `result.json`）。首次说明、任务确认和 Android 的截屏对话框仍需在手机上点（手动或 `adb shell input tap X Y`）。trace 只留在本地（`.gitignore`）。

## 模拟板子的模拟器测试

不需要板子，也不需要 Android 10+ 真机：instrumentation 测试在模拟器上（Google Play 镜像，这里用 API 35）跑真实任务，用 App 自己的运行循环、截屏和模型，由**模拟板子**（`SimBoard`，同 CLI 的 `ESP32AGENT_SIM`）通过 UiAutomation 点按和输入。它只在测试 APK 里（`app/src/androidTest/.../sim/`）；App 本身只多了 `board/Board.kt` 接口，发布的 APK 依然没有任何向其他 App 注入输入的能力。

```bash
ANDROID_SERIAL=emulator-5580 android/tools/simtest.sh [play|oss] [SimRunTest#calculatorSum]
```

- 测试内容：首次设置和权限对话框、演示模式、“打开设置再进网络和互联网”、计算器算 12+34（Play 镜像没有计算器，测试 APK 自带 `SimCalculator`）。每个测试都从全新安装的数据开始；测试会自动同意 Android 的截屏对话框（14+ 选整个屏幕）。
- 真实任务用 harness 的沙盒会话登录（`MANINA_SIM_SESSION` 或 `~/.config/manina-harness/session.json`），只在运行期间推到设备上；没有会话时这些测试跳过。
- 每个界面的截图用于 UI 审查：`android/build/simtest/<serial>/shots/`，测试结果在旁边。

## 固件

`firmware/` 是安卓用的板子固件，从 iPhone 固件（[hardware/](../hardware)）单独复制出来的一份：蓝牙 HID，用一支按绝对位置点的笔（Linux 4.x 以上内核的安卓指哪点哪，不用光标也不用校准），加一个给老手机用的相对鼠标，键盘一样。之后 App 可以通过 Wi-Fi 给它升级。

```bash
cd android/firmware
./build.sh                                  # 只构建（默认 8 MB 板子），输出到 build/
./build.sh /dev/cu.usbmodemXXX              # 构建并刷写这个端口上的板子；一定要写明端口
./build.sh --flash-16m /dev/cu.usbmodemXXX  # 16 MB Flash / 8 MB OPI PSRAM 板子（如 ESP32-S3-WROOM N16R8）
```

双 USB-C 口的 N16R8 开发板请接原生 `USB`（OTG）口而非 `UART` 口；若未能自动进入下载模式，先按住 `BOOT` 再轻按 `RST`。

协议细节：[docs/bluetooth-hid.zh-CN.md](../docs/bluetooth-hid.zh-CN.md)。

## 隐私

- 只在你启动的任务运行期间、并在 Android 为该任务征得同意后截屏。
- 截图和任务发送到 Manina 的模型服务器来决定每一步。见[隐私政策](https://manina.ai/privacy?ref=github)。
- 受保护的画面（截屏为黑色）会让任务停止并交还给你，App 从不绕过。
- 不在后台、开机或定时运行。登录凭据和密钥用 Android Keystore 的密钥加密。删除账号：[manina.ai/delete-account](https://manina.ai/delete-account?ref=github)。

## Google Play 说明

- 没有无障碍服务、`QUERY_ALL_PACKAGES`、悬浮窗、安装、电池优化或开机权限，没有广告 ID。通过 `<queries>` 中可见的启动器 intent 打开应用。
- 前台服务类型 `mediaProjection` 和 `connectedDevice`，只在任务期间使用，通知里有停止按钮。
- 首次启动的说明需要明确点同意，每次请求截屏前还有一次确认。
- 每条 AI 输出都可以在 App 内举报。

## 喜欢的话

给仓库点个 [⭐](https://github.com/onehumanbeing/esp32-iphone-agent/stargazers) 是最简单的支持：项目能继续做下去，也能让更多安卓用户找到它。
bug 和想法：[开 issue](https://github.com/onehumanbeing/esp32-iphone-agent/issues)。

## 许可

MIT，Copyright (c) 2026 Henry Yuan。见 [LICENSE](../LICENSE) 和 [NOTICE](../NOTICE)。

基于 Henry Yuan 的 [ESP32 iPhone Agent](https://github.com/onehumanbeing/esp32-iphone-agent)。衍生作品的公开演示、视频和帖子也请注明本项目。
