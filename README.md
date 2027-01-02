<h1 align="center">ESP32 iPhone Agent</h1>

<div align="center">

ESP32 iPhone Agent by Henry Yuan · [Official repository](https://github.com/onehumanbeing/esp32-iphone-agent) · [Manina AI](https://manina.ai/)

</div>

<p align="center">
  <b>English</b> ·
  <a href="README.zh-CN.md">中文</a> ·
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
  <b>Let Claude Code, Codex or any AI agent control a real iPhone or Android phone.</b><br>
  No Mac required, no jailbreak. On a Mac or Windows PC, <a href="https://github.com/Manina-AI/manina">Manina CLI</a> needs no board. For a phone that runs tasks on its own with no computer, a $7 ESP32-S3 board is its eyes (AirPlay) and hands (USB or Bluetooth HID). Open source.<br>
  <b>Works on every iPhone from iPhone 8 to the latest (iOS 16.4+) and on Android 6.0+.</b><br>
  <a href="https://manina.ai/llm?utm_source=github&amp;utm_medium=readme&amp;utm_content=esp32-iphone-agent-en-intro"><b>Try Manina-4B in browser → manina.ai/llm</b></a>
</p>

<p align="center">
  <a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers"><img src="https://img.shields.io/github/stars/onehumanbeing/esp32-iphone-agent?style=flat-square&color=111111&logo=github" alt="GitHub stars"></a>
  <a href="https://apps.apple.com/app/manina-ai/id6822927873"><img src="https://img.shields.io/badge/App%20Store-Manina%20AI-111111?style=flat-square&logo=apple&logoColor=white" alt="Download on the App Store"></a>
  <a href="https://play.google.com/store/apps/details?id=ai.manina.agent"><img src="https://img.shields.io/badge/Google%20Play-Manina%20AI-111111?style=flat-square&logo=googleplay&logoColor=white" alt="Get it on Google Play"></a>
  <a href="https://manina.ai/llm?utm_source=github&amp;utm_medium=readme&amp;utm_content=esp32-iphone-agent-en-badge"><img src="https://img.shields.io/badge/Try%20in%20Browser-manina.ai%2Fllm-111111?style=flat-square" alt="Try Manina-4B in Browser"></a>
  <a href="https://huggingface.co/manina-ai/Manina-4B-HD-1.0?utm_source=github&utm_medium=readme_badge&utm_campaign=model-launch"><img src="https://img.shields.io/badge/%F0%9F%A4%97%20HF-Manina--4B--HD--1.0-111111?style=flat-square" alt="Hugging Face Model: Manina-4B-HD-1.0"></a>
  <a href="https://huggingface.co/spaces/henryht11111/Manina-4B-HD-1.0-Demo?utm_source=github&utm_medium=readme_badge&utm_campaign=model-launch"><img src="https://img.shields.io/badge/%F0%9F%A4%97%20Space-Live%20Demo-111111?style=flat-square" alt="Hugging Face Demo Space"></a>
  <a href="https://arxiv.org/abs/2612.00985"><img src="https://img.shields.io/badge/arXiv-2612.00985-111111?style=flat-square" alt="arXiv: 2612.00985"></a>
  <a href="https://paperswithcode.co/api/v1/papers/2612.00985/leaderboard-badge-link?eval=51962"><img src="https://paperswithcode.co/api/v1/papers/2612.00985/leaderboard-badge.svg?eval=51962&live=1" alt="Papers with Code: #3 on iOSWorld (Vision-only)"></a>
  <a href="https://paperswithcode.co/api/v1/papers/2612.00985/leaderboard-badge-link?eval=51835"><img src="https://img.shields.io/badge/ScreenSpot--v2%20mobile-96.81%25-111111?style=flat-square" alt="ScreenSpot-v2 mobile: 96.81%"></a>
  <a href="https://github.com/onehumanbeing/esp32-iphone-agent/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/onehumanbeing/esp32-iphone-agent/ci.yml?style=flat-square&label=CI" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-111111?style=flat-square" alt="License: MIT"></a>
  <img src="https://img.shields.io/badge/iOS-16.4%2B-111111?style=flat-square&logo=apple" alt="iOS 16.4+">
  <img src="https://img.shields.io/badge/Android-6.0%2B-111111?style=flat-square&logo=android" alt="Android 6.0+">
</p>

**[Skydive for phones](https://github.com/Manina-AI/manina/blob/main/README.md#skydive)** — Run `manina skydive` on your computer without an ESP32. Type or say “Open Settings” and watch your connected iPhone or Android phone. This independent Manina CLI experiment requires a ChatGPT account with Skydive access.

<p align="center">
  <img src="docs/images/demo.gif" alt="The agent doing a Duolingo lesson on a real iPhone" width="300"><br>
  <sub>A real iPhone completing a Duolingo lesson on its own (8× speed, zero human touch). <a href="https://www.youtube.com/watch?v=Ly4im-P4jYg">Full video</a> · <a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers">⭐ Star on GitHub</a></sub>
</p>

**Developers can start without a board.** [Try Manina-4B with a screenshot](https://manina.ai/llm?utm_source=github&utm_medium=readme&utm_content=esp32-iphone-agent-en-entry#playground) or call [Locate](https://manina.ai/docs/api-locate) for tap coordinates and [Act](https://manina.ai/docs/api-act) for the next action.

<a id="not-a-developer-start-here"></a>
<h3 align="center">Start in three steps</h3>

| 1. Get the board | 2. Flash in one click | 3. Install the app |
|---|---|---|
| A standard Seeed Studio XIAO ESP32S3 with external antenna (~$7, not Sense); flashes in one click. Plus also works, flashed [locally](#build-from-source).<br>**[Which board to buy →](https://manina.ai/where-to-buy-esp32?from=github)** | Plug into Chrome or Edge and flash over USB. Nothing to install.<br>**[Flash the board →](https://manina.ai/install?from=github)** | Install **Manina AI** and follow its guided steps.<br>**[App Store →](https://apps.apple.com/app/manina-ai/id6822927873)** · **[Google Play →](https://play.google.com/store/apps/details?id=ai.manina.agent)** · [TestFlight (beta)](https://testflight.apple.com/join/1xQHgJcA) |

<p align="center">
  <sub>Prefer plug-and-play? <a href="https://manina.ai/hardware?from=github">Manina AI hardware waitlist</a> · <a href="https://manina.ai/esp32-iphone-agent-setup?ref=github">Setup guide</a> · <a href="https://manina.ai/docs?ref=github">Docs</a> · <a href="https://manina.ai/docs/changelog?ref=github">Changelog</a> · <a href="https://manina.ai/troubleshooting?ref=github">Troubleshooting</a></sub><br>
  <sub>From the terminal: <a href="https://github.com/Manina-AI/manina">Manina CLI</a> lets Manina's model drive an iPhone from a Mac (AirPlay + Bluetooth) or an Android over adb · <code>npm i -g manina</code></sub><br>
  <sub><b>Featured on</b> <a href="https://hackaday.com/2026/10/14/ai-controls-iphone-via-esp32/">Hackaday</a> · <a href="https://www.digitaltrends.com/phones/a-7-board-lets-an-ai-control-an-iphone-without-jailbreaking-it/">Digital Trends</a> · <a href="https://github.com/ruanyf/weekly/blob/master/docs/issue-415.md">Ruanyf Weekly #415</a> · <a href="https://x.com/seeedstudio/status/2112166890818986187">Seeed Studio</a> &nbsp;|&nbsp; <a href="https://x.com/iamhenryyuan">X @iamhenryyuan</a> · <a href="https://www.xiaohongshu.com/user/profile/5eb444030000000001000194">Xiaohongshu</a> · <a href="https://manina.ai/?ref=github">manina.ai</a></sub><br>
  <sub><b>Guides:</b> <a href="https://manina.ai/ai-control-iphone?ref=github">Let an AI control an iPhone</a> · <a href="https://manina.ai/iphone-mcp?ref=github">iPhone MCP server</a> · <a href="https://manina.ai/claude-code-iphone?ref=github">Claude Code on iPhone</a> · <a href="https://manina.ai/iphone-automation-without-jailbreak?ref=github">iPhone automation without jailbreak</a></sub>
</p>

## Quickstart: locate an element in 5 lines

Get an API key at [manina.ai/llm](https://manina.ai/llm?utm_source=github&utm_medium=readme&utm_content=esp32-iphone-agent-en-quickstart), then send a screenshot and a plain-language target to `POST /v1/locate`:

```python
import base64, requests
img = base64.b64encode(open("screenshot.png", "rb").read()).decode()
r = requests.post("https://llm.manina.ai/v1/locate", json={"image": img, "text": "blue Login button"},
                  headers={"Authorization": "Bearer hsk_live_..."}).json()
print(r["point"] if r["on_screen"] else "not on screen")  # {'x': 1203, 'y': 330}
```

`point` is the tap point in the pixels of the screenshot you sent; don't tap when `on_screen` is `false`. $0.0003 per answered call, errors free, $0.10 signup credit. Full reference: [Locate API](https://manina.ai/docs/api-locate).

Official testing plugins · [Appium](https://github.com/Manina-AI/appium-manina-plugin) · [uiautomator2](https://github.com/Manina-AI/uiautomator2-manina) · [WebdriverIO](https://github.com/Manina-AI/wdio-manina-service) · [Robot Framework](https://github.com/Manina-AI/robotframework-maninalibrary)

## Phone-Use Models & Recent Highlights

| Model | Role & Highlights | License | Links |
|---|---|---|---|
| **Manina&#8209;4B&#8209;HD&#8209;1.0** | **Open-weight 4B grounding** ([`Qwen/Qwen3.5-4B`](https://huggingface.co/Qwen/Qwen3.5-4B), zero user data). Single pass (`<= 1,280` visual tokens, no zoom): **485 / 501 (96.81%)** on `ScreenSpot-v2 mobile` (**93.36%** on unlabeled icons; only two 72B models on the public leaderboard score higher) and **1,198 / 1,272 (94.18%)** (`support_kl`) / **1,200 / 1,272 (94.34%)** (`support_kl_iou`) overall. | Non-commercial research | [🤗&nbsp;Weights](https://huggingface.co/manina-ai/Manina-4B-HD-1.0?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[🤗&nbsp;Demo](https://huggingface.co/spaces/henryht11111/Manina-4B-HD-1.0-Demo?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[📄&nbsp;arXiv](https://arxiv.org/abs/2612.00985) |
| **Manina&#8209;4B&#8209;Lite&#8209;1.0** | **Live Locate & Act engine** (640 tokens): **`84 ms /v1/locate · 113 ms /v1/act`** (server P50, A100), handling 50%+ of live steps across 2,250+ TestFlight users. Drive Android over USB in the Web Playground or iPhone via ESP32-S3 (`npm i -g esp32agent`; from the terminal: [**Manina CLI**](https://github.com/Manina-AI/manina), `npm i -g manina`). | Commercial hosted API | [⚡&nbsp;Playground](https://manina.ai/?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[📖&nbsp;API&nbsp;Docs](https://manina.ai/docs?ref=github) |

For commercial use, use the hosted Manina API or any OpenAI-compatible vision model.

- **Android app ([`android/`](android/)).** Same agent on Android 6.0+ (Android 7.0+ on [Google Play](https://play.google.com/store/apps/details?id=ai.manina.agent) with built-in free AI, no account needed): the board pairs over Bluetooth while the app captures the screen natively.
- **USB or Bluetooth HID (App 1.0.8+, fw v0.2.7+).** Switch between wired USB and cable-free Bluetooth in the app—Lightning iPhones work without a camera adapter when the board is powered externally (built on [@cy41](https://github.com/cy41)'s work in [#94](https://github.com/onehumanbeing/esp32-iphone-agent/pull/94)).
- **Audio & long runs.** On-device AirPlay audio transcription for listening/voice prompts ([how it works](https://manina.ai/docs/listen?ref=github)), built-in free AI line (or bring any OpenAI-compatible vision key), unlimited steps with pause/resume, and step-by-step replay ([export traces](docs/run-data-export.md)).

## Why a Board

Most iPhone agents tether your phone to a Mac running Xcode, Developer Mode, and WebDriverAgent. Here the $7 ESP32-S3 board replaces the computer—once flashed, **the iPhone runs tasks completely on its own**.

| | **ESP32 iPhone Agent** | Computer-tethered agents<br><sub>WebDriverAgent, CoreDevice, idevice</sub> |
|---|---|---|
| **What you need** | **An iPhone and a $7 board** | A Mac, Xcode, developer tools |
| **Setup** | **Browser flash + App Store / Google Play + guided setup** | Clone, build, install dependencies, sign helper app |
| **iPhone changes** | **AssistiveTouch on (guided in-app)** | Developer Mode, USB trust and pairing |
| **While it runs** | **Just the phone—take it anywhere** | Computer stays awake and connected |
| **Apps & audio** | **Every app on screen + AirPlay audio** | Limited to debug/accessibility interfaces |

*Tradeoffs:* you buy a $7 board, each step takes a few seconds, and hotspot mode uses cellular data (or join a 2.4 GHz home Wi-Fi in Settings › Board to use LAN instead).

> [!NOTE]
> **Shared free line busy (`HTTP 503`)?** Switch to your own OpenAI-compatible or Manina API key in **Settings › Model**, or ping [@iamhenryyuan](https://x.com/iamhenryyuan).

## How It Works

New here? Read [AI control for iPhone](https://manina.ai/ai-control-iphone?ref=github) and [how Manina AI works](https://manina.ai/how-it-works?ref=github).

```text
iPhone ──Screen Mirroring (Wi-Fi)──▶ ESP32-S3 (AirPlay, H.264 TCP :7201)
  ▲                                                  │
  └── USB / Bluetooth HID ◀── BLE commands ◀── ESP32 Agent app (same iPhone)
```

- **Eyes (AirPlay).** The board runs a Wi-Fi hotspot (*ESP32 Agent* in Screen Mirroring) or joins your 2.4 GHz Wi-Fi, forwarding raw H.264 frames over TCP `:7201` without decoding on the MCU.
- **Hands (USB or Bluetooth HID).** Standard mouse + keyboard; AssistiveTouch turns pointer clicks and drags into taps and swipes.
- **Closed-loop brain (the app).** Decodes frames in the background (with Dynamic Island status), runs planner + actor models, homes and visually recalibrates the relative pointer before fine taps, verifies screen changes, and records every run for replay.

<p align="center">
  <img src="docs/images/app-screens.png" alt="ESP32 Agent app: real phone vs. AirPlay mirror and pointer calibration" width="62%"><br>
  <sub>Left: real iPhone vs. AirPlay mirror seen by the agent. Right: automatic pointer calibration. (Legacy Mac/Python v0.1.0: <a href="https://github.com/onehumanbeing/esp32-iphone-agent/tree/v0.1.0"><code>v0.1.0</code></a> / <a href="https://github.com/onehumanbeing/esp32-iphone-agent/tree/legacy"><code>legacy</code></a> · <a href="docs/legacy.md">docs/legacy.md</a>)</sub>
</p>

## Hardware & Quick Start

> [!WARNING]
> Only follow install instructions in this repository or on `manina.ai`. Never run "quick install" one-liners (`iex(irm ...)`, etc.) posted in issues or comments.

| Part | Notes |
|---|---|
| **ESP32-S3 board** | Recommended: standard [Seeed Studio XIAO ESP32S3](https://wiki.seeedstudio.com/xiao_esp32s3_getting_started/) with external antenna (8 MB PSRAM; **not** Sense), one-click web flash, ~$7 ([Seeed Studio](https://www.seeedstudio.com/XIAO-ESP32S3-p-5627.html?sensecap_affiliate=MYRJTXl&referring_service=link)\*; in China: [Taobao](https://s.click.taobao.com/t?e=m%3D2%26s%3D5GNQUbBw0b9w4vFB6t2Z2ueEDrYVVa647vlx7%2B4h29HRnNAdhLhtk7V42TnPCm2teEE6pIlNigjjdxLr1K0AimO31T8ypyDEYm2mHQYTzQQwMl7hyk9h08yus5Zh%2FD8E8kftjCRdkjxgDdna%2Bd4UzOubit7e5I6oQnPvXdJbe0BoYRlKZTeZhAR%2FZ83zIfaBwrhMSItsiOuwnXkFs%2BymU52Pvj%2B8HiGW1DSrQ7rHBAf3WZV7yuN%2BuQTVKADrMFDIIYULNg46oBA%3D)\*, pick the ESP32S3 standard version · [where to buy](https://manina.ai/docs/hardware?ref=github)). **Plus** also works, but the web flasher doesn't support it yet: [flash it locally](#build-from-source). |
| **USB-C cable** | Short USB-C data cable, e.g. [Anker 60W 1 ft](https://amzn.to/4yvNyvi)\* (or external USB power in Bluetooth mode). |
| **iPhone** | iOS 16.4+ ([App Store](https://apps.apple.com/app/manina-ai/id6822927873), incl. iPhone 8 / X; [TestFlight](https://testflight.apple.com/join/1xQHgJcA) for early beta builds). USB-C plugs in directly; Lightning uses Bluetooth mode or a Camera Adapter. |
| **Vision model** | Built-in free line, [Manina API](https://manina.ai/?ref=github), or any OpenAI-compatible vision endpoint. |
| **3D-printed case (optional)** | Screwless snap-fit black & white case for XIAO ESP32S3 / Plus (0 supports, Bambu AMS `.3mf`): [`hardware/case/manina-xiao-esp32s3-case.3mf`](hardware/case/manina-xiao-esp32s3-case.3mf) · [MakerWorld](https://makerworld.com/en/models/3780514-manina-ai-case-for-xiao-esp32s3-plus). |

<sub>\* Affiliate links (Seeed Studio, Taobao, Amazon Associate): we may earn a commission at no extra cost to you. Full hardware & adapter notes: <a href="https://manina.ai/docs/hardware?ref=github">hardware guide</a> · <a href="https://manina.ai/esp32-iphone-agent-setup?ref=github">setup guide</a>.</sub>

1. **Flash the board** in Chrome/Edge at **[manina.ai/install](https://manina.ai/install?ref=github)** over USB (~30 seconds).
2. **Install Manina AI** from the **[App Store](https://apps.apple.com/app/manina-ai/id6822927873)** (iOS) or **[Google Play](https://play.google.com/store/apps/details?id=ai.manina.agent)** (Android) — or join **[TestFlight](https://testflight.apple.com/join/1xQHgJcA)** for beta builds.
3. **Complete the 4 guided steps in-app:** pair BLE → Screen Mirroring to *ESP32 Agent* → enable AssistiveTouch (auto-calibrated) → pick the free AI line or add an API key.
4. **Run a task:** type a goal (*"Open Settings and go to Wi-Fi"*) and tap **Start** (also triggerable via Siri, Shortcuts, widgets, or Control Center).

<a id="build-from-source"></a>

<details>
<summary><b>Experimental boards & building firmware / iOS app from source (Xcode & arduino-cli)</b></summary>

- **Experimental boards:** **M5Stack StopWatch** (round-screen ESP32-S3 with battery, Bluetooth-only; flash at [manina.ai/install?board=m5stopwatch](https://manina.ai/install?board=m5stopwatch&ref=github), TestFlight 1.0.9+). Custom Bluetooth HID & Zectrix Note 4 docs: [docs/bluetooth-hid.md](docs/bluetooth-hid.md) · [docs/note4-bluetooth.md](docs/note4-bluetooth.md).
- **Build & flash firmware from source** ([arduino-cli](https://arduino.github.io/arduino-cli/) + ESP32 core 3.3.x + `NimBLE-Arduino@2.5.1`; always use `flash.sh` so `nimble_cfg.h` BLE buffer sizes apply):
  ```bash
  arduino-cli lib install "NimBLE-Arduino@2.5.1"
  hardware/flash.sh   # default 8 MB board; optional: [serial port] [--debug]
  # 16 MB flash / 8 MB OPI PSRAM boards (e.g. generic ESP32-S3-WROOM N16R8):
  hardware/flash.sh --flash-16m [serial port]
  android/firmware/build.sh --flash-16m <serial port>
  # StopWatch also needs: M5Unified@0.2.29 and M5GFX@0.2.36
  ```
  For dual-USB-C ESP32-S3 dev boards (like generic N16R8 modules), plug into the native `USB` (OTG) port rather than `UART` so TinyUSB HID and the 1200-baud reset work; if automatic bootloader entry fails, hold `BOOT` and tap `RST` before flashing.
- **Build the iOS app from source** (generated via [XcodeGen](https://github.com/yonaskolb/XcodeGen) from `ios/project.yml`; works with a free Apple ID, manual Wi-Fi password fallback without paid Hotspot Configuration):
  ```bash
  cp ios/Config/Local.xcconfig.example ios/Config/Local.xcconfig
  # Set DEVELOPMENT_TEAM & IA_BUNDLE_ID, then run IPhoneAgent:
  open ios/IPhoneAgent.xcodeproj
  ```

</details>

## Use from a Coding Agent (MCP & CLI)

Drive a real iPhone from your computer over Bluetooth or Wi-Fi (`esp32agent net join`) via [`esp32agent`](https://manina.ai/docs/cli?ref=github) (board fw v0.2.2+, MCP Registry `io.github.onehumanbeing/esp32agent`, no iOS app required). Guides: [iPhone MCP server](https://manina.ai/iphone-mcp?ref=github) · [Claude Code walkthrough](https://manina.ai/claude-code-iphone?ref=github) · [CLI docs](cli/README.md) · [Agent skill](skills/manina/SKILL.md) · [llms.txt](https://manina.ai/llms.txt) ([full](https://manina.ai/llms-full.txt)) · <a href="https://glama.ai/mcp/servers/onehumanbeing/esp32-iphone-agent"><img src="https://glama.ai/mcp/servers/onehumanbeing/esp32-iphone-agent/badges/score.svg" alt="esp32-iphone-agent MCP server on Glama" height="18" align="absmiddle"></a>

Also from us: [Manina CLI](https://github.com/Manina-AI/manina) drives an iPhone (AirPlay + Bluetooth from a Mac) or an Android (adb) from your terminal with Manina's own model; `manina skill install` adds it to Claude Code and Codex.

```bash
# Claude Code plugin (MCP server + skill)
/plugin marketplace add onehumanbeing/esp32-iphone-agent
/plugin install esp32agent@manina

# Or register the MCP server directly
claude mcp add esp32agent -- npx -y esp32agent mcp
```

<details>
<summary><b>MCP setup for Cursor, Cline, DeepSeek Harness (dsh), and Hermes Agent</b></summary>

**Cursor, Cline & standard MCP clients (`mcpServers` JSON):**

```json
{
  "mcpServers": {
    "esp32agent": { "command": "npx", "args": ["-y", "esp32agent", "mcp"] }
  }
}
```

**DeepSeek Harness ([integrations/dsh](integrations/dsh/README.md) · [demo video](https://www.youtube.com/watch?v=DzYv0QVk_No)) & Hermes Agent ([integrations/hermes](integrations/hermes/README.md)):**

```bash
dsh plugin --profile web add dsh-esp32agent
hermes plugins install \
  onehumanbeing/esp32-iphone-agent/integrations/hermes --enable
```

</details>

### Showcase: natural-language E2E tests with Midscene

[Midscene](https://github.com/web-infra-dev/midscene) runs `aiAct` / `aiAssert` / `aiQuery` tests with step-by-step replay reports on a stock iPhone through this board, via [`@midscene/ios-esp32`](https://github.com/web-infra-dev/midscene-test-everything/tree/main/packages/ios-esp32) (a Midscene Connect adapter over `esp32agent`). No Developer Mode, Xcode signing, or WebDriverAgent. Built by [@await-ovo](https://github.com/await-ovo) ([#227](https://github.com/onehumanbeing/esp32-iphone-agent/issues/227)). [Full guide](https://manina.ai/docs/midscene?ref=github).

```bash
npx @midscene/ios-esp32   # start Midscene Connect at http://127.0.0.1:5820
```

```ts
import { agentOverConnectProtocol } from '@midscene/connect';

const agent = await agentOverConnectProtocol({ url: 'http://127.0.0.1:5820' });
await agent.aiAct('Open Settings and tap General');
await agent.aiAssert('The General settings page is visible');
```

## Architecture, Limitations & Reference

```text
ios/        SwiftUI iOS app: BLE, H.264 decode, agent loop, replay, widgets
android/    Kotlin/Compose Android app + BLE pen firmware (android/firmware/)
hardware/   ESP32-S3 firmware: BLE GATT, hotspot, AirPlay, USB/BLE HID
prompts/    Plain-text planner & actor prompts bundled into the app
harness/    Wireless devicectl loop (Mac → iPhone app → board OTA → logs)
docs/       BLE protocol (ble-protocol.md), trace export, board notes
```

- **Key limitations:** AirPlay source must be an **iPhone/iPad** (macOS Screen Mirroring is unsupported); mirrored stream is `480×1040` up to 5 fps; iOS hides passcode, Apple Pay, and DRM video over AirPlay; keep the phone unlocked in portrait (iPad supports both orientations full-screen); Chinese input types pinyin via `Ctrl+Space` (no emoji). Stuck? See [troubleshooting](https://manina.ai/troubleshooting?ref=github).

<details>
<summary><b>Custom models, prompts, wireless dev harness & roadmap</b></summary>

- **Models & prompts:** Any OpenAI-compatible vision API works (`vLLM`, `SGLang`, `llama.cpp`, `Ollama`, cloud APIs) with separate planner/actor selection and `Settings → Model → Advanced → Extra body JSON` (for `api.deepseek.com`, `{"thinking":{"type":"disabled"}}` is sent by default unless overridden; for DeepSeek Flash on OpenRouter, `{"reasoning":{"enabled":false}}`). Prompts live in [`prompts/`](prompts/). Developed with [`nvidia/Qwen3.8-Flash-Next-NVFP4`](https://huggingface.co/nvidia/Qwen3.8-Flash-Next-NVFP4) on dual DGX Sparks ([TensorFold](https://github.com/MiaAI-Lab/Qwen3.8-Flash-Dual-DGX-Sparks-TensorFold)).
- **Wireless harness & protocol:** `harness/app.sh`, `harness/fw.sh`, `harness/run.sh`, and `harness/logs.sh` automate wireless builds and tests over `devicectl` ([harness/README.md](harness/README.md)). Host BLE simulator: `hardware/tools/board_test.py` ([hardware/tools/README.md](hardware/tools/README.md)). Protocol & remote logs: [docs/ble-protocol.md](docs/ble-protocol.md) · [docs/remote-debug-log.md](docs/remote-debug-log.md).
- **Roadmap:** Shipped standalone board+app loop, iPad portrait/landscape, Android port, Bluetooth HID, and pinyin input. Next: iPhone landscape apps, multi-action steps, and in-app model recommendations ([suggested by @asharthinks](https://x.com/asharthinks/status/2110740775030125019)).

</details>

<details>
<summary><b>Related projects & comparison</b></summary>

| Project | Approach | Difference from this project |
|---|---|---|
| [VersaiOS](https://github.com/zhaodashuaibi/VersaiOS) | UxPlay mirroring + ESP32-S3 BLE mouse + vision model | Needs a computer; single-tap instructions |
| [ja1chen/actell](https://github.com/ja1chen/actell) | iPhone agent app via Apple CoreDevice debug channel | Needs Developer Mode and Developer Disk Image |
| [AidenAI-IO/aiden-firmware](https://github.com/AidenAI-IO/aiden-firmware) | HDMI capture + USB HID + multimodal model | External capture hardware; mainly Android |
| [yoyicue/glassbox](https://github.com/yoyicue/glassbox) | PicoKVM HDMI capture + USB HID | Requires macOS controller + PicoKVM |
| [boboabw/phone-agent](https://github.com/boboabw/phone-agent) | ESP32-S3 BLE HID + AssistiveTouch iPhone app | Closest approach; this project adds on-board AirPlay eyes |
| [VKCOM/devicehub](https://github.com/VKCOM/devicehub) | ESP32 Bluetooth mouse for iOS device farms | Device-farm hardware only, no AI agent |

WebDriverAgent/XCUITest tools such as [mobile-mcp](https://github.com/mobile-next/mobile-mcp) and [Midscene](https://github.com/web-infra-dev/midscene) require a Mac and code signing.

</details>

<details>
<summary><b>FAQ (iPhone AI agent, MCP, models & compatibility)</b></summary>

- **How can an AI agent control a real iPhone without jailbreak or Xcode?** A $7 Seeed Studio XIAO ESP32S3 board receives the iPhone screen over AirPlay Screen Mirroring and acts as a standard USB or Bluetooth HID mouse/keyboard with AssistiveTouch—stock iOS stays unmodified and no computer is needed at runtime.
- **How do I connect Claude Code, Codex, or Cursor to a real iPhone?** Install the MCP server with `claude mcp add esp32agent -- npx -y esp32agent mcp` (or Codex `codex mcp add esp32agent -- npx -y esp32agent mcp`), pair over Bluetooth (`esp32agent pair`), and feed [`manina.ai/llms.txt`](https://manina.ai/llms.txt) to your agent.
- **What is the difference between `Manina-4B-HD-1.0` and `Manina-4B-Lite-1.0`?** `Manina-4B-HD-1.0` (`arXiv:2612.00985`) is our open-weight 1,280-token single-pass grounding model (`96.81%` on `ScreenSpot-v2 mobile`, non-commercial research license); `Manina-4B-Lite-1.0` is our hosted commercial Locate & Act API (`84 ms /v1/locate · 113 ms /v1/act` P50 on A100). The app also supports any OpenAI-compatible vision endpoint.
- **Does it work with Lightning iPhones and Android phones?** Yes—Lightning iPhones (`iOS 16.4+` on TestFlight, `iOS 18+` on App Store) work wirelessly in Bluetooth HID mode or wired with a Camera Adapter; Android `6.0+` works via the [`android/`](android/) app or directly over USB in the [Web Playground](https://manina.ai/llm?ref=github&utm_source=github&utm_medium=readme&utm_content=esp32-iphone-agent-en-faq).

</details>

## Citation, License & Community

If you use `Manina-4B-HD-1.0` in your research, please cite our [technical report (`arXiv:2612.00985`)](https://arxiv.org/abs/2612.00985):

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

- **Responsible use:** Only automate devices and accounts you own or have permission to operate, and keep the stop control within reach.
- **Contributing & contact:** PRs target `main` ([CONTRIBUTING.md](CONTRIBUTING.md) · [SECURITY.md](SECURITY.md); [`release-1.0`](https://github.com/onehumanbeing/esp32-iphone-agent/tree/release-1.0) is archived for review). Contact: [support@manina.ai](mailto:support@manina.ai) · [manina.ai](https://manina.ai/?ref=github).
- **Acknowledgements:** [UxPlay](https://github.com/FDH2/UxPlay) · [NimBLE-Arduino](https://github.com/h2zero/NimBLE-Arduino) · [M5Unified](https://github.com/m5stack/M5Unified) & [M5GFX](https://github.com/m5stack/M5GFX) · [Arduino ESP32](https://github.com/espressif/arduino-esp32) & [TinyUSB](https://github.com/hathach/tinyusb) · [@cy41](https://github.com/cy41) ([#94](https://github.com/onehumanbeing/esp32-iphone-agent/pull/94)).
- **License:** [MIT](LICENSE), except `hardware/hid_bridge/src/airplay/` ([GPL-3.0](hardware/hid_bridge/src/airplay/LICENSE-GPL.md), so linked firmware binaries distribute under GPL-3.0) and [`skills/`](skills/) ([MIT-0](skills/LICENSE)).

### License and attribution

For copies or substantial portions of the software, retain the copyright and permission notices in [LICENSE](LICENSE). See [NOTICE](NOTICE) for attribution and third-party credits.

If you build on this project, please credit the original in your README, demo or article. You can copy this line.

> Based on [ESP32 iPhone Agent](https://github.com/onehumanbeing/esp32-iphone-agent) by Henry Yuan.

Please identify your own changes and make it clear who maintains your version.

### Contributors & Star History

Thanks to [@cy41](https://github.com/cy41) · [@shinjiyu](https://github.com/shinjiyu) · [@Yi-111-a](https://github.com/Yi-111-a) · [@buddyh](https://github.com/buddyh) · [@djs-91](https://github.com/djs-91) · [@EliotAndres](https://github.com/EliotAndres) · [@lukas-1997](https://github.com/lukas-1997) · [@mvanhorn](https://github.com/mvanhorn).

<a href="https://github.com/onehumanbeing/esp32-iphone-agent/graphs/contributors">
  <img alt="Contributors" src="https://contrib.rocks/image?repo=onehumanbeing/esp32-iphone-agent">
</a>

<a href="https://www.star-history.com/#onehumanbeing/esp32-iphone-agent&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=onehumanbeing/esp32-iphone-agent&type=Date&theme=dark">
    <img alt="Star History chart" src="https://api.star-history.com/svg?repos=onehumanbeing/esp32-iphone-agent&type=Date">
  </picture>
</a>
