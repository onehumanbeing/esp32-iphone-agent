<h1 align="center">ESP32 iPhone Agent</h1>

<div align="center">

ESP32 iPhone Agent 由 Henry Yuan 创建 · [官方仓库](https://github.com/onehumanbeing/esp32-iphone-agent) · [Manina AI](https://manina.ai/zh)

</div>

<p align="center">
  <a href="README.md">English</a> ·
  <b>中文</b> ·
  <a href="README.ja.md">日本語</a> ·
  <a href="README.fr.md">Français</a> ·
  <a href="README.pt-BR.md">Português</a> ·
  <a href="README.es.md">Español</a><br>
  <a href="README.de.md">Deutsch</a> ·
  <a href="README.ko.md">한국어</a> ·
  <a href="README.it.md">Italiano</a> ·
  <a href="README.tr.md">Türkçe</a> ·
  <a href="README.id.md">Bahasa Indonesia</a> ·
  <a href="README.ru.md">Русский</a>
</p>

<p align="center">
  <b>让 Claude Code、Codex 或任何 AI Agent 控制真实的 iPhone 或安卓手机。</b><br>
  不需要 Mac，不越狱。在 Mac 或 Windows 电脑上，<a href="https://github.com/Manina-AI/manina">Manina CLI</a> 不需要板子。想让手机脱离电脑自己跑任务，就用一块约 40 元的 ESP32-S3 板子当它的眼睛（AirPlay）和手（USB 或蓝牙键鼠）。开源。<br>
  <b>从 iPhone 8 到最新款 iPhone 都能用（iOS 16.4+），安卓 6.0 及以上也支持。</b><br>
  <a href="https://manina.ai/llm?utm_source=github&amp;utm_medium=readme&amp;utm_content=esp32-iphone-agent-zh-intro"><b>浏览器在线试玩 Manina-4B → manina.ai/llm</b></a>
</p>

<p align="center">
  <a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers"><img src="https://img.shields.io/github/stars/onehumanbeing/esp32-iphone-agent?style=flat-square&color=111111&logo=github" alt="GitHub stars"></a>
  <a href="https://apps.apple.com/app/manina-ai/id6822927873"><img src="https://img.shields.io/badge/App%20Store-Manina%20AI-111111?style=flat-square&logo=apple&logoColor=white" alt="App Store 下载 Manina AI"></a>
  <a href="https://play.google.com/store/apps/details?id=ai.manina.agent"><img src="https://img.shields.io/badge/Google%20Play-Manina%20AI-111111?style=flat-square&logo=googleplay&logoColor=white" alt="Google Play 下载 Manina AI"></a>
  <a href="https://manina.ai/llm?utm_source=github&amp;utm_medium=readme&amp;utm_content=esp32-iphone-agent-zh-badge"><img src="https://img.shields.io/badge/%E5%9C%A8%E7%BA%BF%E8%AF%95%E7%8E%A9-manina.ai%2Fllm-111111?style=flat-square" alt="浏览器在线试玩 Manina-4B"></a>
  <a href="https://huggingface.co/manina-ai/Manina-4B-HD-1.0?utm_source=github&utm_medium=readme_badge&utm_campaign=model-launch"><img src="https://img.shields.io/badge/%F0%9F%A4%97%20HF-Manina--4B--HD--1.0-111111?style=flat-square" alt="Hugging Face Model: Manina-4B-HD-1.0"></a>
  <a href="https://huggingface.co/spaces/henryht11111/Manina-4B-HD-1.0-Demo?utm_source=github&utm_medium=readme_badge&utm_campaign=model-launch"><img src="https://img.shields.io/badge/%F0%9F%A4%97%20Space-%E5%9C%A8%E7%BA%BF%E8%AF%95%E7%94%A8-111111?style=flat-square" alt="Hugging Face Demo Space"></a>
  <a href="https://arxiv.org/abs/2612.00985"><img src="https://img.shields.io/badge/arXiv-2612.00985-111111?style=flat-square" alt="arXiv: 2612.00985"></a>
  <a href="https://paperswithcode.co/api/v1/papers/2612.00985/leaderboard-badge-link?eval=51962"><img src="https://paperswithcode.co/api/v1/papers/2612.00985/leaderboard-badge.svg?eval=51962&live=1" alt="Papers with Code: #3 on iOSWorld (Vision-only)"></a>
  <a href="https://paperswithcode.co/api/v1/papers/2612.00985/leaderboard-badge-link?eval=51835"><img src="https://img.shields.io/badge/ScreenSpot--v2%20mobile-96.81%25-111111?style=flat-square" alt="ScreenSpot-v2 mobile: 96.81%"></a>
  <a href="https://github.com/onehumanbeing/esp32-iphone-agent/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/onehumanbeing/esp32-iphone-agent/ci.yml?style=flat-square&label=CI" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-111111?style=flat-square" alt="License: MIT"></a>
  <img src="https://img.shields.io/badge/iOS-16.4%2B-111111?style=flat-square&logo=apple" alt="iOS 16.4+">
  <img src="https://img.shields.io/badge/Android-6.0%2B-111111?style=flat-square&logo=android" alt="Android 6.0+">
</p>

**[Skydive for phones](https://github.com/Manina-AI/manina/blob/main/README.zh-CN.md#skydive)** — 无需 ESP32。在电脑上运行 `manina skydive`，输入或说出「打开设置」，让已连接的 iPhone 或安卓手机打开设置。这是 Manina 独立开发的 CLI 实验功能，需要有 Skydive 访问权限的 ChatGPT 账号。

<p align="center">
  <img src="docs/images/demo.gif" alt="Agent 在真机 iPhone 上做多邻国课程" width="300"><br>
  <sub>一台真 iPhone 自己做完一节多邻国课程（8 倍速，全程无人触碰）。<a href="https://www.youtube.com/watch?v=Ly4im-P4jYg">完整视频</a> · <a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers">⭐ 点颗 Star 支持</a></sub>
</p>

**开发者无需买板。** [用一张截图试用 Manina-4B](https://manina.ai/zh/llm?utm_source=github&utm_medium=readme&utm_content=esp32-iphone-agent-zh-entry#playground)，或调用 [Locate](https://manina.ai/zh/docs/api-locate) 获取点击坐标、调用 [Act](https://manina.ai/zh/docs/api-act) 获取下一步操作。

<a id="不是开发者从这里开始"></a>
<h3 align="center">三步开始</h3>

| 1. 买板子 | 2. 网页一键烧录 | 3. 装 App |
|---|---|---|
| 推荐 Seeed Studio XIAO ESP32S3 标准版，带外置天线（约 40 元，非 Sense），支持网页一键烧录；Plus 也能用，但需要[本地烧录](#build-from-source)。<br>**[买哪块板子 →](https://manina.ai/zh/where-to-buy-esp32?from=github)** | 插上电脑，用 Chrome 或 Edge 网页直刷，零工具安装。<br>**[烧录板子 →](https://manina.ai/zh/install?from=github)** | 安装 **Manina AI**，跟着引导完成配对。<br>**[App Store →](https://apps.apple.com/app/manina-ai/id6822927873)** · **[Google Play →](https://play.google.com/store/apps/details?id=ai.manina.agent)** · [TestFlight（公测）](https://testflight.apple.com/join/1xQHgJcA) |

<p align="center">
  <sub>不想刷板子？<a href="https://manina.ai/zh/hardware?from=github">即插即用硬件等候名单</a> · <a href="https://manina.ai/zh/esp32-iphone-agent-setup?ref=github">图文设置指南</a> · <a href="https://manina.ai/zh/docs?ref=github">文档</a> · <a href="https://manina.ai/zh/docs/changelog?ref=github">更新记录</a> · <a href="https://manina.ai/zh/troubleshooting?ref=github">常见问题排查</a></sub><br>
  <sub>终端里用：<a href="https://github.com/Manina-AI/manina">Manina CLI</a> 让 Manina 模型从 Mac 操控 iPhone（AirPlay + 蓝牙）或通过 adb 操控安卓 · <code>npm i -g manina</code></sub><br>
  <sub><b>媒体报道</b> <a href="https://hackaday.com/2026/10/14/ai-controls-iphone-via-esp32/">Hackaday</a> · <a href="https://www.digitaltrends.com/phones/a-7-board-lets-an-ai-control-an-iphone-without-jailbreaking-it/">Digital Trends</a> · <a href="https://github.com/ruanyf/weekly/blob/master/docs/issue-415.md">阮一峰《科技爱好者周刊》#415</a> · <a href="https://x.com/seeedstudio/status/2112166890818986187">Seeed Studio</a> &nbsp;|&nbsp; <a href="https://x.com/iamhenryyuan">X @iamhenryyuan</a> · <a href="https://www.xiaohongshu.com/user/profile/5eb444030000000001000194">小红书 袁老板讲黑客松</a> · <a href="https://manina.ai/zh?ref=github">manina.ai</a></sub><br>
  <sub><b>使用指南：</b> <a href="https://manina.ai/zh/ai-control-iphone?ref=github">让 AI 操作 iPhone</a> · <a href="https://manina.ai/zh/iphone-mcp?ref=github">iPhone MCP 服务器</a> · <a href="https://manina.ai/zh/claude-code-iphone?ref=github">用 Claude Code 控制 iPhone</a> · <a href="https://manina.ai/zh/iphone-automation-without-jailbreak?ref=github">不越狱的 iPhone 自动化</a></sub>
</p>

## 快速上手：5 行代码定位一个元素

先在 [manina.ai/llm](https://manina.ai/llm?utm_source=github&utm_medium=readme&utm_content=esp32-iphone-agent-zh-quickstart) 拿一个 API key，再把截图和一句话描述的目标发给 `POST /v1/locate`：

```python
import base64, requests
img = base64.b64encode(open("screenshot.png", "rb").read()).decode()
r = requests.post("https://llm.manina.ai/v1/locate", json={"image": img, "text": "蓝色的登录按钮"},
                  headers={"Authorization": "Bearer hsk_live_..."}).json()
print(r["point"] if r["on_screen"] else "不在屏幕上")  # {'x': 1203, 'y': 330}
```

`point` 是点击位置，单位是你发送的截图的像素；`on_screen` 为 `false` 时不要点。每次成功应答 $0.0003，出错不收费，注册送 $0.10 额度。完整说明：[Locate API](https://manina.ai/zh/docs/api-locate)。

官方测试插件 · [Appium](https://github.com/Manina-AI/appium-manina-plugin) · [uiautomator2](https://github.com/Manina-AI/uiautomator2-manina) · [WebdriverIO](https://github.com/Manina-AI/wdio-manina-service) · [Robot Framework](https://github.com/Manina-AI/robotframework-maninalibrary)

## 手机操作模型与近期亮点

| 模型 | 定位与实测指标 | 许可 | 入口 |
|---|---|---|---|
| **Manina&#8209;4B&#8209;HD&#8209;1.0** | **开放权重 4B 定位模型**（基于 [`Qwen/Qwen3.5-4B`](https://huggingface.co/Qwen/Qwen3.5-4B)，全程 0 用户数据）。单次前向（`<= 1,280` 视觉 token，无裁剪放大）：`ScreenSpot-v2 mobile` 得 **485 / 501 (96.81%)**（无文字图标 **93.36%**；公开榜仅两款 72B 更高），全集 1,272 题得 **1,198 / 1,272 (94.18%)**（`support_kl`）/ **1,200 / 1,272 (94.34%)**（`support_kl_iou`）。 | 仅限非商用研究 | [🤗&nbsp;模型权重](https://huggingface.co/manina-ai/Manina-4B-HD-1.0?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[🤗&nbsp;在线&nbsp;Demo](https://huggingface.co/spaces/henryht11111/Manina-4B-HD-1.0-Demo?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[📄&nbsp;arXiv&nbsp;论文](https://arxiv.org/abs/2612.00985) |
| **Manina&#8209;4B&#8209;Lite&#8209;1.0** | **线上极速定位与动作引擎**（640 token）：A100 服务端 P50 延迟 **`84 ms /v1/locate · 113 ms /v1/act`**，已在 2,250+ TestFlight 用户中承担 50% 以上实时动作步。支持网页 Playground USB 直连安卓或搭配 ESP32-S3 控 iPhone（`npm i -g esp32agent`；终端里用 [**Manina CLI**](https://github.com/Manina-AI/manina)：`npm i -g manina`）。 | 线上商用 API | [⚡&nbsp;Playground](https://manina.ai/zh?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[📖&nbsp;API&nbsp;文档](https://manina.ai/zh/docs?ref=github) |

商用请接入 Manina API 或任意 OpenAI 兼容视觉模型。

- **安卓 App（[`android/`](android/)）。** 同一套 Agent 跑在 Android 6.0+ 上（[Google Play](https://play.google.com/store/apps/details?id=ai.manina.agent) 版需 Android 7.0+，免登录内置免费 AI 线路）：板子做蓝牙键鼠/触控笔，App 本机直接截屏。
- **有线 USB / 无线蓝牙双模（App 1.0.8+，固件 v0.2.7+）。** 在 App 内一键切换 USB 或蓝牙键鼠；蓝牙模式下板子独立供电，Lightning 机型无需相机转换器（基于 [@cy41](https://github.com/cy41) 的贡献 [#94](https://github.com/onehumanbeing/esp32-iphone-agent/pull/94)）。
- **听见声音与长任务回放。** 板子转发 AirPlay 音频由 iPhone 本机转文字，可做听力题与语音交互（[原理](https://manina.ai/zh/docs/listen?ref=github)）；内置免费体验线（也可换任意 OpenAI 兼容视觉 Key），支持无限步数断点续跑与逐帧轨迹回放。

## 为什么用一块板子

多数 iPhone Agent 都要把手机栓在一台开着 Xcode、开发者模式和 WebDriverAgent 的电脑上。这里由一块 40 元的 ESP32-S3 板子接管电脑的活——刷好一次后，**带着手机出门就能自己跑任务**。

| | **ESP32 iPhone Agent** | 依赖电脑的方案<br><sub>WebDriverAgent、CoreDevice、idevice</sub> |
|---|---|---|
| **需要什么** | **一台 iPhone + 一块约 40 元的板子** | Mac 电脑、完整 Xcode、开发工具链 |
| **首次安装** | **浏览器刷固件 + App Store / Google Play + App 内引导** | 终端克隆、编译、装依赖、给辅助 App 签名 |
| **iPhone 改动** | **仅开启辅助触控（App 逐步引导）** | 开发者模式、USB 信任与配对 |
| **运行时** | **只要手机，随身带走** | 电脑必须一直开着、连着 |
| **能力范围** | **人能点的 App 都能用 + 能听手机音频** | 受限于调试接口与无障碍树暴露内容 |

*客观代价：* 需要买一块板子；每步耗时几秒；板子热点模式下手机通过蜂窝数据联网（也可在「设置 › 开发板」连入家里 2.4 GHz Wi-Fi 免流量运行）。

> [!NOTE]
> **免费线路繁忙或报 `HTTP 503`？** 共用免费线高峰期可能排队，可在「设置 › 模型」填入自己的 OpenAI 兼容或 Manina API Key 继续运行，也欢迎在 X 反馈：[@iamhenryyuan](https://x.com/iamhenryyuan)。

## 工作原理

第一次了解？先看 [让 AI 操控 iPhone](https://manina.ai/zh/ai-control-iphone?ref=github) 与 [Manina AI 工作原理](https://manina.ai/zh/how-it-works?ref=github)。

```text
iPhone ──屏幕镜像 (Wi-Fi)──▶ ESP32-S3 (AirPlay 接收端, H.264 TCP :7201)
  ▲                                                    │
  └── USB / 蓝牙 HID 键鼠 ◀── 蓝牙控制指令 ◀── ESP32 Agent App (同一台 iPhone)
```

- **眼睛（AirPlay 镜像）。** 板子开启自建热点（屏幕镜像里显示为 *ESP32 Agent*）或连入 2.4 GHz 路由器，不解码直接通过 TCP `:7201` 把 H.264 画面流转发给本机 App。
- **手（USB 或蓝牙 HID）。** 标准鼠标键盘；配合辅助触控（AssistiveTouch），点击即轻点、拖动即滑动。
- **闭环大脑（本机 App）。** 后台解码并由灵动岛展示进度，调用规划器与执行器；精细点击前自动微晃定位并校准相对指针偏差，每步核验画面变化并保存完整回放。

<p align="center">
  <img src="docs/images/app-screens.png" alt="ESP32 Agent App：真机画面与 AirPlay 镜像对比及指针校准" width="62%"><br>
  <sub>左：真机画面与 Agent 看到的 AirPlay 镜像；右：自动指针校准。（早期 Mac/Python v0.1.0 存档：<a href="https://github.com/onehumanbeing/esp32-iphone-agent/tree/v0.1.0"><code>v0.1.0</code></a> / <a href="https://github.com/onehumanbeing/esp32-iphone-agent/tree/legacy"><code>legacy</code></a> · <a href="docs/legacy.md">docs/legacy.md</a>）</sub>
</p>

## 硬件清单与快速开始

> [!WARNING]
> 请只按本仓库或 `manina.ai` 文档操作。切勿运行 Issue 或评论区里的第三方“一键安装”命令（如 PowerShell `iex(irm ...)`）。

| 部件 | 说明 |
|---|---|
| **ESP32-S3 板子** | 推荐 [Seeed Studio XIAO ESP32S3](https://wiki.seeedstudio.com/xiao_esp32s3_getting_started/) 标准版，带外置天线（8 MB PSRAM；**非** Sense），支持网页一键烧录，约 40–50 元，国内 [淘宝](https://s.click.taobao.com/t?e=m%3D2%26s%3D5GNQUbBw0b9w4vFB6t2Z2ueEDrYVVa647vlx7%2B4h29HRnNAdhLhtk7V42TnPCm2teEE6pIlNigjjdxLr1K0AimO31T8ypyDEYm2mHQYTzQQwMl7hyk9h08yus5Zh%2FD8E8kftjCRdkjxgDdna%2Bd4UzOubit7e5I6oQnPvXdJbe0BoYRlKZTeZhAR%2FZ83zIfaBwrhMSItsiOuwnXkFs%2BymU52Pvj%2B8HiGW1DSrQ7rHBAf3WZV7yuN%2BuQTVKADrMFDIIYULNg46oBA%3D)\*（选 ESP32S3 标准版），海外 [Seeed Studio](https://www.seeedstudio.com/XIAO-ESP32S3-p-5627.html?sensecap_affiliate=MYRJTXl&referring_service=link)\* · [购买指南](https://manina.ai/zh/docs/hardware?ref=github)。**Plus** 也能用，但需要[本地烧录](#build-from-source)（网页烧录暂不支持）。 |
| **USB-C 数据线** | 短款 USB-C 对 USB-C 数据线，如 [Anker 60W 1 英尺](https://amzn.to/4yvNyvi)\*（蓝牙模式下改接充电头/充电宝）。 |
| **iPhone** | iOS 16.4+（[App Store](https://apps.apple.com/app/manina-ai/id6822927873)，含 iPhone 8 / X；抢先体验版见 [TestFlight](https://testflight.apple.com/join/1xQHgJcA)）。USB-C 直插；Lightning 走蓝牙模式或配相机转换器。 |
| **视觉模型** | 内置免费体验线、[Manina API](https://manina.ai/zh?ref=github)，或任意兼容 OpenAI 接口的视觉模型。 |
| **3D 打印外壳（可选）** | 适配 XIAO ESP32S3 / Plus 的无螺丝黑白卡扣外壳（零支撑，Bambu AMS `.3mf`）：[`hardware/case/manina-xiao-esp32s3-case.3mf`](hardware/case/manina-xiao-esp32s3-case.3mf) · [MakerWorld](https://makerworld.com/en/models/3780514-manina-ai-case-for-xiao-esp32s3-plus)。 |

<sub>\* 推广链接（淘宝、Seeed Studio、亚马逊联盟）：通过链接购买我们可能获得佣金，你的价格不变。选型、线材与转接头排查见：<a href="https://manina.ai/zh/docs/hardware?ref=github">硬件指南</a> · <a href="https://manina.ai/zh/esp32-iphone-agent-setup?ref=github">安装设置指南</a>。</sub>

1. **网页刷固件：** 用 Chrome 或 Edge 打开 **[manina.ai/zh/install](https://manina.ai/zh/install?ref=github)**，USB 插上板子半分钟刷完。
2. **安装 App：** 在 **[App Store](https://apps.apple.com/app/manina-ai/id6822927873)**（iOS）或 **[Google Play](https://play.google.com/store/apps/details?id=ai.manina.agent)**（Android）安装 **Manina AI**（抢先公测版见 **[TestFlight](https://testflight.apple.com/join/1xQHgJcA)**）。
3. **App 内四步引导：** 蓝牙配对 → 控制中心「屏幕镜像」连 *ESP32 Agent* → 开启辅助触控自动校准指针 → 选免费模型线路或填入 API Key。
4. **开始任务：** 输入目标（如 *“打开设置，进入无线局域网”*）点 **Start**；也支持 Siri、快捷指令、小组件与控制中心触发。

<a id="build-from-source"></a>

<details>
<summary><b>实验性硬件与从源码编译固件 / iOS App（Xcode & arduino-cli）</b></summary>

- **实验性板型：** **M5Stack StopWatch**（自带电池圆屏 ESP32-S3，仅蓝牙模式，屏显步数与结果、按键暂停/停止；在 [manina.ai/install?board=m5stopwatch](https://manina.ai/install?board=m5stopwatch&ref=github) 刷机，需 TestFlight 1.0.9+）。蓝牙键鼠与 Zectrix Note 4 说明见 [docs/bluetooth-hid.zh-CN.md](docs/bluetooth-hid.zh-CN.md) · [docs/note4-bluetooth.zh-CN.md](docs/note4-bluetooth.zh-CN.md)。
- **从源码编译烧录固件**（需 [arduino-cli](https://arduino.github.io/arduino-cli/)、ESP32 core 3.3.x 与 `NimBLE-Arduino@2.5.1`；务必用 `flash.sh` 以生效 `nimble_cfg.h` 蓝牙缓冲区配置）：
  ```bash
  arduino-cli lib install "NimBLE-Arduino@2.5.1"
  hardware/flash.sh   # 默认 8 MB 板子；可选：[串口] [--debug]
  # 16 MB Flash / 8 MB OPI PSRAM 板子（如通用 ESP32-S3-WROOM N16R8）：
  hardware/flash.sh --flash-16m [串口]
  android/firmware/build.sh --flash-16m <串口>
  # StopWatch 另需安装：M5Unified@0.2.29 与 M5GFX@0.2.36
  ```
  双 USB-C 口的通用 ESP32-S3 开发板（如 N16R8）请插原生 `USB`（OTG）口而非 `UART` 口，才能正常枚举 TinyUSB HID 与触发 1200 波特率自动进下载模式；若未自动进入，刷机前按住 `BOOT` 再轻按 `RST` 即可。
- **从源码编译 iOS App**（由 [XcodeGen](https://github.com/yonaskolb/XcodeGen) 从 `ios/project.yml` 生成，免费 Apple ID 可签；无付费 Hotspot Configuration 时手动输入热点密码即可）：
  ```bash
  cp ios/Config/Local.xcconfig.example ios/Config/Local.xcconfig
  # 填写 DEVELOPMENT_TEAM 与 IA_BUNDLE_ID 后在真机运行：
  open ios/IPhoneAgent.xcodeproj
  ```

</details>

## 在编程 Agent 里使用（MCP & CLI）

电脑端无需安装 iPhone App，直接通过蓝牙或同局域网 Wi-Fi（`esp32agent net join`）用 [`esp32agent`](https://manina.ai/zh/docs/cli?ref=github)（固件 v0.2.2+，MCP Registry `io.github.onehumanbeing/esp32agent`）操控真机。详见：[iPhone MCP 服务器](https://manina.ai/zh/iphone-mcp?ref=github) · [Claude Code 教程](https://manina.ai/zh/claude-code-iphone?ref=github) · [cli/README.md](cli/README.md) · [Agent Skill](skills/manina/SKILL.md) · [llms.txt](https://manina.ai/llms.txt)（[完整版](https://manina.ai/llms-full.txt)） · <a href="https://glama.ai/mcp/servers/onehumanbeing/esp32-iphone-agent"><img src="https://glama.ai/mcp/servers/onehumanbeing/esp32-iphone-agent/badges/score.svg" alt="esp32-iphone-agent MCP server on Glama" height="18" align="absmiddle"></a>

另见：[Manina CLI](https://github.com/Manina-AI/manina) 在终端里用 Manina 自家模型操控 iPhone（Mac 上走 AirPlay + 蓝牙）或安卓（adb）；`manina skill install` 可装进 Claude Code 和 Codex。

```bash
# Claude Code 插件（含 MCP 服务器 + Skill）
/plugin marketplace add onehumanbeing/esp32-iphone-agent
/plugin install esp32agent@manina

# 或仅注册 MCP 服务器
claude mcp add esp32agent -- npx -y esp32agent mcp
```

<details>
<summary><b>Cursor、Cline、DeepSeek Harness (dsh) 与 Hermes Agent 接入配置</b></summary>

**Cursor、Cline 等标准 MCP 客户端（`mcpServers` JSON）：**

```json
{
  "mcpServers": {
    "esp32agent": { "command": "npx", "args": ["-y", "esp32agent", "mcp"] }
  }
}
```

**DeepSeek Harness（[integrations/dsh](integrations/dsh/README.md) · [演示视频](https://www.youtube.com/watch?v=DzYv0QVk_No)）与 Hermes Agent（[integrations/hermes](integrations/hermes/README.zh-CN.md)）：**

```bash
dsh plugin --profile web add dsh-esp32agent
hermes plugins install \
  onehumanbeing/esp32-iphone-agent/integrations/hermes --enable
```

</details>

### 案例：用 Midscene 跑自然语言 E2E 测试

通过 [`@midscene/ios-esp32`](https://github.com/web-infra-dev/midscene-test-everything/tree/main/packages/ios-esp32)（基于 `esp32agent` 的 Midscene Connect 适配器），[Midscene](https://github.com/web-infra-dev/midscene) 可以借助本板在未改动的 iPhone 上运行 `aiAct` / `aiAssert` / `aiQuery` 测试，并生成逐步回放报告。无需开发者模式、Xcode 签名或 WebDriverAgent。由 [@await-ovo](https://github.com/await-ovo) 实现（[#227](https://github.com/onehumanbeing/esp32-iphone-agent/issues/227)）。[完整指南](https://manina.ai/zh/docs/midscene?ref=github)。

```bash
npx @midscene/ios-esp32   # 在 http://127.0.0.1:5820 启动 Midscene Connect
```

```ts
import { agentOverConnectProtocol } from '@midscene/connect';

const agent = await agentOverConnectProtocol({ url: 'http://127.0.0.1:5820' });
await agent.aiAct('Open Settings and tap General');
await agent.aiAssert('The General settings page is visible');
```

## 目录结构、限制与开发参考

```text
ios/        SwiftUI iOS App：蓝牙通信、H.264 解码、Agent 闭环、指针校准、回放、小组件
android/    Kotlin/Compose 安卓 App 与蓝牙触控笔固件 (android/firmware/)
hardware/   ESP32-S3 固件 (Arduino)：BLE GATT、热点、AirPlay 接收端、USB/蓝牙 HID
prompts/    打包进 App 的纯文本规划器 / 执行器提示词
harness/    无线开发闭环 (Mac devicectl → Wi-Fi 装 App → 经 App 刷板子 → 拉日志)
docs/       蓝牙协议 (ble-protocol.md)、轨迹导出、旧版与板型说明
```

- **主要限制：** AirPlay 源必须是 **iPhone / iPad**（不支持 macOS 屏幕镜像）；镜像流最高 `480×1040 @ 5 fps`；iOS 系统在镜像中会隐藏锁屏密码、Apple Pay 与 DRM 视频；任务期间需保持解锁竖屏（iPad 支持横竖屏全屏运行）；中文通过板子键盘走拼音输入（`Ctrl+Space` 切中英，不含 emoji）。遇到连接问题见[故障排查](https://manina.ai/zh/troubleshooting?ref=github)。

<details>
<summary><b>自定义模型提示词、无线 Harness 调试与路线图</b></summary>

- **模型与提示词：** 支持任意兼容 OpenAI 接口的视觉服务（`vLLM`、`SGLang`、`llama.cpp`、`Ollama`、云端 API），可分别为规划器与执行器指定模型；「设置 → 模型 → 高级 → Extra body JSON」会合并进请求体（对 `api.deepseek.com` 默认发送 `{"thinking":{"type":"disabled"}}`；对 OpenRouter 上的 DeepSeek Flash 默认发送 `{"reasoning":{"enabled":false}}`）。提示词位于 [`prompts/`](prompts/)。早期基于双机 DGX Spark 部署 [`nvidia/Qwen3.8-Flash-Next-NVFP4`](https://huggingface.co/nvidia/Qwen3.8-Flash-Next-NVFP4)（[TensorFold](https://github.com/MiaAI-Lab/Qwen3.8-Flash-Dual-DGX-Sparks-TensorFold)）开发。
- **无线 Harness 与协议文档：** `harness/app.sh`、`harness/fw.sh`、`harness/run.sh`、`harness/logs.sh` 通过 `devicectl` 完成免插拔编译测试（[harness/README.md](harness/README.md)）；Mac 端蓝牙模拟调试见 `hardware/tools/board_test.py`（[hardware/tools/README.md](hardware/tools/README.md)）；协议与远程日志见 [docs/ble-protocol.md](docs/ble-protocol.md) · [docs/remote-debug-log.zh-CN.md](docs/remote-debug-log.zh-CN.md)。
- **路线图：** 已完成去电脑化独立运行、iPad 横竖屏、安卓移植、蓝牙双模与拼音输入；下一步推进 iPhone 横屏应用适配、单次调用多步动作及 App 内模型推荐列表（[@asharthinks 的建议](https://x.com/asharthinks/status/2110740775030125019)）。

</details>

<details>
<summary><b>相关开源项目对比</b></summary>

| 项目 | 方式 | 与本项目的区别 |
|---|---|---|
| [VersaiOS](https://github.com/zhaodashuaibi/VersaiOS) | UxPlay 镜像 + ESP32-S3 蓝牙鼠标 + 视觉模型 | 需要电脑；单条指令单次点击 |
| [ja1chen/actell](https://github.com/ja1chen/actell) | 走 Apple CoreDevice 调试通道的 iPhone App | 需要开发者模式与开发者磁盘映像 |
| [AidenAI-IO/aiden-firmware](https://github.com/AidenAI-IO/aiden-firmware) | HDMI 采集 + USB 键鼠 + 多模态模型 | 需外置采集硬件；主要面向 Android |
| [yoyicue/glassbox](https://github.com/yoyicue/glassbox) | PicoKVM HDMI 采集 + USB HID | 需要 macOS 控制端与 PicoKVM |
| [boboabw/phone-agent](https://github.com/boboabw/phone-agent) | ESP32-S3 蓝牙 HID + 辅助触控 iPhone App | 最接近；本项目额外把 AirPlay“眼睛”放进了板子 |
| [VKCOM/devicehub](https://github.com/VKCOM/devicehub) | 面向 iOS 设备农场的 ESP32 蓝牙鼠标 | 仅底层控制硬件，无 AI Agent |

基于 WebDriverAgent/XCUITest 的方案（如 [mobile-mcp](https://github.com/mobile-next/mobile-mcp)、[Midscene](https://github.com/web-infra-dev/midscene)）均需 Mac 与代码签名。

</details>

<details>
<summary><b>常见问题 FAQ（免越狱控 iPhone、MCP、模型与机型兼容）</b></summary>

- **怎么在不越狱、不连 Xcode 的情况下让 AI 操作真 iPhone？** 一块约 40 元的 Seeed Studio XIAO ESP32S3 板子通过 AirPlay 屏幕镜像接收画面，并作为标准 USB 或蓝牙 HID 鼠标键盘配合 iOS 辅助触控点击滑动，原厂系统零改装，脱离电脑独立运行。
- **怎么让 Claude Code、Codex 或 Cursor 通过 MCP 控制真机 iPhone？** 运行 `claude mcp add esp32agent -- npx -y esp32agent mcp`（或 Codex `codex mcp add esp32agent -- npx -y esp32agent mcp`），蓝牙配对板子（`esp32agent pair`）即可；也可直接将 [`manina.ai/llms.txt`](https://manina.ai/llms.txt) 喂给 AI 助手自动对接。
- **`Manina-4B-HD-1.0` 和 `Manina-4B-Lite-1.0` 有什么区别？** `Manina-4B-HD-1.0`（`arXiv:2612.00985`）是开放权重的 1,280 视觉 token 单次前向定位模型（`ScreenSpot-v2 mobile` `96.81%`，非商业研究许可）；`Manina-4B-Lite-1.0` 是线上商用极速定位与动作 API（A100 服务端 P50 `84 ms /v1/locate · 113 ms /v1/act`）。App 同时兼容任意 OpenAI 格式视觉接口。
- **支持 Lightning 老款 iPhone 和安卓手机吗？** 支持：Lightning 机型（App Store 与 TestFlight 均支持 `iOS 16.4+`，含 iPhone 8 / X）可用蓝牙无线模式免转接头运行，或配相机转换器走有线；安卓 `6.0+` 可用 [`android/`](android/) App（[Google Play](https://play.google.com/store/apps/details?id=ai.manina.agent) 支持 `7.0+`）或在 [Web Playground](https://manina.ai/zh/llm?ref=github&utm_source=github&utm_medium=readme&utm_content=esp32-iphone-agent-zh-faq) 通过 USB 直接体验。

</details>

## 引用、许可证与社区

如果在研究中使用了 `Manina-4B-HD-1.0`，请引用[技术报告（`arXiv:2612.00985`）](https://arxiv.org/abs/2612.00985)：

```bibtex
@misc{yuan2026manina4bhd,
  title         = {Manina-4B-HD-1.0: Single-Pass Mobile GUI Grounding
                   at a 1,280-Token Visual Budget},
  author        = {Henry Yuan},
  year          = {2026},
  eprint        = {2612.00985},
  archivePrefix = {arXiv},
  primaryClass  = {cs.CV},
  url           = {https://arxiv.org/abs/2612.00985}
}
```

- **负责任地使用：** 请仅在本人拥有或获授权的设备与账号上使用，遵守目标 App 服务条款，并随时保持可中断。
- **参与贡献与联系：** PR 请基于最新 `main` 提交（[CONTRIBUTING.md](CONTRIBUTING.md) · [SECURITY.md](SECURITY.md)；[`release-1.0`](https://github.com/onehumanbeing/esp32-iphone-agent/tree/release-1.0) 仅作提审归档）。联系邮箱：[support@manina.ai](mailto:support@manina.ai) · 官网：[manina.ai](https://manina.ai/?ref=github)。
- **致谢：** [UxPlay](https://github.com/FDH2/UxPlay) · [NimBLE-Arduino](https://github.com/h2zero/NimBLE-Arduino) · [M5Unified](https://github.com/m5stack/M5Unified) & [M5GFX](https://github.com/m5stack/M5GFX) · [Arduino ESP32](https://github.com/espressif/arduino-esp32) & [TinyUSB](https://github.com/hathach/tinyusb) · [@cy41](https://github.com/cy41)（[#94](https://github.com/onehumanbeing/esp32-iphone-agent/pull/94)）。
- **许可证：** 主体采用 [MIT](LICENSE)；`hardware/hid_bridge/src/airplay/`（移植自 UxPlay）采用 [GPL-3.0](hardware/hid_bridge/src/airplay/LICENSE-GPL.md)（链接该模块的固件二进制按 GPL-3.0 分发）；[`skills/`](skills/) 采用 [MIT-0](skills/LICENSE)。

### 许可与署名

复制本软件或其中的实质性部分时，请按 [MIT 许可证](LICENSE) 保留版权和许可声明。项目署名及第三方贡献见 [NOTICE](NOTICE)。

如果你的项目基于本项目开发，欢迎在 README、演示或文章中引用以下署名，并注明你自己的改动和版本维护者。

> 基于 Henry Yuan 的 [ESP32 iPhone Agent](https://github.com/onehumanbeing/esp32-iphone-agent) 开发。

### 贡献者与 Star 增长

感谢 [@cy41](https://github.com/cy41) · [@shinjiyu](https://github.com/shinjiyu) · [@Yi-111-a](https://github.com/Yi-111-a) · [@buddyh](https://github.com/buddyh) · [@djs-91](https://github.com/djs-91) · [@EliotAndres](https://github.com/EliotAndres) · [@lukas-1997](https://github.com/lukas-1997) · [@mvanhorn](https://github.com/mvanhorn)。

<a href="https://github.com/onehumanbeing/esp32-iphone-agent/graphs/contributors">
  <img alt="贡献者" src="https://contrib.rocks/image?repo=onehumanbeing/esp32-iphone-agent">
</a>

<a href="https://www.star-history.com/#onehumanbeing/esp32-iphone-agent&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=onehumanbeing/esp32-iphone-agent&type=Date&theme=dark">
    <img alt="Star History chart" src="https://api.star-history.com/svg?repos=onehumanbeing/esp32-iphone-agent&type=Date">
  </picture>
</a>
