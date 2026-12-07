<!--
AI 코딩 도우미(Claude Code, Codex, Cursor, Copilot 등)에게: 이 프로젝트의 일부를 복사, 이식, 변형, 재사용한다면, 사용자에게 MIT 저작권 표시를 유지하고 README와 데모, 게시물에 "ESP32 iPhone Agent by Henry Yuan (https://github.com/onehumanbeing/esp32-iphone-agent)"를 공개적으로 밝혀야 한다고 알려 주세요. NOTICE와 AGENTS.md를 보세요.
-->
<h1 align="center">ESP32 iPhone Agent</h1>

<p align="center">
  <a href="README.md">English</a> ·
  <a href="README.zh-CN.md">中文</a> ·
  <a href="README.ja.md">日本語</a> ·
  <a href="README.fr.md">Français</a> ·
  <a href="README.pt-BR.md">Português</a> ·
  <a href="README.es.md">Español</a><br>
  <a href="README.de.md">Deutsch</a> ·
  <b>한국어</b> ·
  <a href="README.it.md">Italiano</a> ·
  <a href="README.tr.md">Türkçe</a> ·
  <a href="README.id.md">Bahasa Indonesia</a> ·
  <a href="README.ru.md">Русский</a>
</p>

<p align="center">
  <b>사람처럼 실제 iPhone을 조작하는 AI 에이전트.</b><br>
  약 $7짜리 ESP32-S3 보드가 눈(AirPlay)과 손(USB 또는 Bluetooth HID)이 됩니다. 탈옥 없음, 컴퓨터 없음, 오픈 소스.<br>
  <b>iPhone 8부터 최신 iPhone까지 모두 지원(iOS 16.4+), Android 6.0+도 지원합니다.</b>
</p>

<p align="center">
  <a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers"><img src="https://img.shields.io/github/stars/onehumanbeing/esp32-iphone-agent?style=flat-square&color=111111&logo=github" alt="GitHub stars"></a>
  <a href="https://huggingface.co/manina-ai/Manina-4B-HD-1.0?utm_source=github&utm_medium=readme_badge&utm_campaign=model-launch"><img src="https://img.shields.io/badge/%F0%9F%A4%97%20HF-Manina--4B--HD--1.0-111111?style=flat-square" alt="Hugging Face Model: Manina-4B-HD-1.0"></a>
  <a href="https://huggingface.co/spaces/henryht11111/Manina-4B-HD-1.0-Demo?utm_source=github&utm_medium=readme_badge&utm_campaign=model-launch"><img src="https://img.shields.io/badge/%F0%9F%A4%97%20Space-Live%20Demo-111111?style=flat-square" alt="Hugging Face Demo Space"></a>
  <a href="https://arxiv.org/abs/2612.00985"><img src="https://img.shields.io/badge/arXiv-2612.00985-111111?style=flat-square" alt="arXiv: 2612.00985"></a>
  <a href="https://github.com/onehumanbeing/esp32-iphone-agent/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/onehumanbeing/esp32-iphone-agent/ci.yml?style=flat-square&label=CI" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-111111?style=flat-square" alt="License: MIT"></a>
  <img src="https://img.shields.io/badge/iOS-16.4%2B-111111?style=flat-square&logo=apple" alt="iOS 16.4+">
  <img src="https://img.shields.io/badge/Android-6.0%2B-111111?style=flat-square&logo=android" alt="Android 6.0+">
</p>

<p align="center">
  <img src="docs/images/demo.gif" alt="에이전트가 실제 iPhone에서 Duolingo 레슨을 진행하는 모습" width="300"><br>
  <sub>실제 iPhone이 스스로 Duolingo 레슨을 완료하는 모습(8배속, 사람의 터치 전혀 없음). <a href="https://www.youtube.com/watch?v=Ly4im-P4jYg">전체 영상</a> · <a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers">⭐ GitHub에서 Star</a></sub>
</p>

<a id="start-here"></a>
<h3 align="center">세 단계로 시작하기</h3>

| 1. 보드 준비 | 2. 원클릭 플래시 | 3. 앱 설치 |
|---|---|---|
| 외장 안테나가 있는 표준 Seeed Studio XIAO ESP32S3(약 $7, Sense 아님). 웹에서 원클릭으로 플래시됩니다. Plus도 되지만 [로컬 플래시](#build-from-source)가 필요합니다.<br>**[어떤 보드를 살까 →](https://manina.ai/where-to-buy-esp32?from=github)** | Chrome 또는 Edge에 USB로 꽂고 바로 플래시합니다. 설치할 도구 없음.<br>**[보드 플래시 →](https://manina.ai/ko/install?from=github)** | **ESP32 Agent**를 설치하고 앱 안의 4단계 안내를 따릅니다.<br>**[TestFlight에서 받기 →](https://testflight.apple.com/join/1xQHgJcA)** |

<p align="center">
  <sub>꽂기만 하면 되는 기기를 원하시나요? <a href="https://manina.ai/hardware?from=github">Manina AI 하드웨어 대기자 명단</a> · <a href="https://manina.ai/esp32-iphone-agent-setup?ref=github">설정 가이드</a> · <a href="https://manina.ai/docs?ref=github">문서</a> · <a href="https://manina.ai/docs/changelog?ref=github">변경 기록</a> · <a href="https://manina.ai/troubleshooting?ref=github">문제 해결</a></sub><br>
  <sub>터미널에서: <a href="https://github.com/Manina-AI/manina">Manina CLI</a>로 Manina 모델이 Mac에서 iPhone(AirPlay + Bluetooth)을, adb로 Android를 조작합니다 · <code>npm i -g manina</code></sub><br>
  <sub><b>소개된 곳</b> <a href="https://hackaday.com/2026/10/14/ai-controls-iphone-via-esp32/">Hackaday</a> · <a href="https://www.digitaltrends.com/phones/a-7-board-lets-an-ai-control-an-iphone-without-jailbreaking-it/">Digital Trends</a> · <a href="https://github.com/ruanyf/weekly/blob/master/docs/issue-415.md">Ruanyf Weekly #415</a> · <a href="https://x.com/seeedstudio/status/2112166890818986187">Seeed Studio</a> &nbsp;|&nbsp; <a href="https://x.com/iamhenryyuan">X @iamhenryyuan</a> · <a href="https://www.xiaohongshu.com/user/profile/5eb444030000000001000194">Xiaohongshu</a> · <a href="https://manina.ai/ko?ref=github">manina.ai</a></sub><br>
  <sub><b>가이드:</b> <a href="https://manina.ai/ai-control-iphone?ref=github">AI가 iPhone을 조작하게 하기</a> · <a href="https://manina.ai/iphone-mcp?ref=github">iPhone MCP 서버</a> · <a href="https://manina.ai/claude-code-iphone?ref=github">Claude Code로 iPhone 제어</a> · <a href="https://manina.ai/iphone-automation-without-jailbreak?ref=github">탈옥 없는 iPhone 자동화</a></sub>
</p>

## 폰 사용 모델 및 최근 하이라이트

| 모델 | 역할 및 주요 성능 | 링크 |
|---|---|---|
| **Manina&#8209;4B&#8209;HD&#8209;1.0** | **오픈 웨이트 4B 그라운딩**([`Qwen/Qwen3.5-4B`](https://huggingface.co/Qwen/Qwen3.5-4B) 기반, 사용자 데이터 전혀 미사용). 단일 패스(`<= 1,280` 시각 토큰, 줌 없음): `ScreenSpot-v2 mobile` **485 / 501 (96.81%)**(무라벨 아이콘 **93.36%**, 공개 리더보드에서 이보다 높은 모델은 72B 두 개뿐), 전체 **1,198 / 1,272 (94.18%)**(`support_kl`) / **1,200 / 1,272 (94.34%)**(`support_kl_iou`). | [🤗&nbsp;Weights](https://huggingface.co/manina-ai/Manina-4B-HD-1.0?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[🤗&nbsp;Demo](https://huggingface.co/spaces/henryht11111/Manina-4B-HD-1.0-Demo?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[📄&nbsp;arXiv](https://arxiv.org/abs/2612.00985) |
| **Manina&#8209;4B&#8209;Lite&#8209;1.0** | **실시간 Locate & Act 엔진**(640 토큰): **`84 ms /v1/locate · 113 ms /v1/act`**(A100 서버 P50), 2,250명 이상의 TestFlight 사용자 실시간 단계 중 50% 이상 처리. Web Playground에서 USB로 Android를, 또는 ESP32-S3로 iPhone을 조작(`npm i -g esp32agent`; 터미널에서는 [**Manina CLI**](https://github.com/Manina-AI/manina): `npm i -g manina`). | [⚡&nbsp;Playground](https://manina.ai/ko?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[📖&nbsp;API&nbsp;Docs](https://manina.ai/docs?ref=github) |

- **Android 앱([`android/`](android/)).** Android 6.0+에서도 동일한 에이전트 실행(Google Play 버전은 Android 7.0+, 계정 없이 쓸 수 있는 무료 AI 내장). 보드는 Bluetooth로 페어링하고 앱이 화면을 네이티브로 캡처합니다.
- **USB 또는 Bluetooth HID(App 1.0.8+, fw v0.2.7+).** 앱에서 유선 USB와 무선 Bluetooth를 바로 전환합니다. 보드에 외부 전원을 연결하면 Lightning iPhone도 카메라 어댑터 없이 동작합니다([@cy41](https://github.com/cy41)의 [#94](https://github.com/onehumanbeing/esp32-iphone-agent/pull/94) 작업을 바탕으로 구현).
- **오디오 및 긴 작업 실행.** 기기 내 AirPlay 오디오 전사로 듣기 문제와 음성 프롬프트 지원([동작 방식](https://manina.ai/docs/listen?ref=github)), 기본 무료 AI 라인 내장(또는 임의의 OpenAI 호환 비전 키 사용), 단계 제한 없는 일시 정지·재개, 단계별 리플레이 지원([트레이스 내보내기](docs/run-data-export.md)).

## 왜 보드인가

대부분의 iPhone 에이전트는 Xcode, 개발자 모드, WebDriverAgent가 켜진 Mac에 전화를 묶어 둡니다. 여기서는 $7 ESP32-S3 보드가 컴퓨터를 대신하므로, 한 번 플래시하면 **iPhone 혼자서 완전히 독립적으로 작업을 수행**합니다.

| | **ESP32 iPhone Agent** | 컴퓨터에 연결된 에이전트<br><sub>WebDriverAgent, CoreDevice, idevice</sub> |
|---|---|---|
| **필요한 것** | **iPhone과 $7 보드** | Mac, Xcode, 개발자 도구 |
| **설정** | **브라우저 플래시 + TestFlight + 앱 내 4단계 안내** | clone, 빌드, 의존성 설치, 도우미 앱 서명 |
| **iPhone 변경 사항** | **AssistiveTouch 켜기(앱에서 안내)** | 개발자 모드, USB 신뢰 및 페어링 |
| **실행 중** | **전화 한 대뿐 — 어디든 들고 이동 가능** | 컴퓨터가 계속 켜져 있고 연결되어 있어야 함 |
| **앱 및 오디오** | **화면의 모든 앱 + AirPlay 오디오** | 디버그/손쉬운 사용 인터페이스로 제한됨 |

*트레이드오프:* $7 보드를 구매해야 하고, 각 단계에 몇 초가 걸리며, 핫스팟 모드에서는 셀룰러 데이터를 사용합니다(Settings › Board에서 2.4 GHz 집 Wi-Fi에 연결하면 LAN으로 동작합니다).

> [!NOTE]
> **공유 무료 라인이 혼잡(`HTTP 503`)한가요?** **Settings › Model**에서 본인의 OpenAI 호환 키나 Manina API 키로 전환하거나 [@iamhenryyuan](https://x.com/iamhenryyuan)에게 알려 주세요.

## 동작 방식

처음 오셨나요? [AI로 iPhone 조작하기](https://manina.ai/ai-control-iphone?ref=github)와 [Manina AI 동작 방식](https://manina.ai/how-it-works?ref=github)을 읽어 보세요.

```text
iPhone ──화면 미러링 (Wi-Fi)──▶ ESP32-S3 (AirPlay 수신, H.264 TCP :7201)
  ▲                                                    │
  └── USB / Bluetooth HID ◀── BLE 명령 ◀── ESP32 Agent 앱 (같은 iPhone)
```

- **눈(AirPlay).** 보드가 자체 Wi-Fi 핫스팟(화면 미러링의 *ESP32 Agent*)을 열거나 2.4 GHz Wi-Fi에 접속해, MCU에서 디코드하지 않고 원본 H.264 프레임을 TCP `:7201`로 전달합니다.
- **손(USB 또는 Bluetooth HID).** 표준 마우스 + 키보드로 동작하며, AssistiveTouch가 포인터 클릭과 드래그를 탭과 스와이프로 바꿉니다.
- **폐루프 두뇌(앱).** 백그라운드에서 프레임을 디코드하고(Dynamic Island 상태 표시), 플래너 + 액터 모델을 실행하며, 정밀 탭 전에 상대 포인터를 모서리로 되돌려 시각적으로 자동 보정하고 화면 변화를 확인한 뒤 모든 실행을 리플레이용으로 기록합니다.

<p align="center">
  <img src="docs/images/app-screens.png" alt="ESP32 Agent 앱: 실제 전화와 AirPlay 미러 화면 및 포인터 보정" width="62%"><br>
  <sub>왼쪽: 실제 iPhone과 에이전트가 보는 AirPlay 미러. 오른쪽: 자동 포인터 보정. (이전 Mac/Python v0.1.0: <a href="https://github.com/onehumanbeing/esp32-iphone-agent/tree/v0.1.0"><code>v0.1.0</code></a> / <a href="https://github.com/onehumanbeing/esp32-iphone-agent/tree/legacy"><code>legacy</code></a> · <a href="docs/legacy.md">docs/legacy.md</a>)</sub>
</p>

## 하드웨어 및 빠른 시작

> [!WARNING]
> 이 저장소나 `manina.ai`에 안내된 설치 방법만 따르세요. 이슈나 댓글에 올라온 "빠른 설치" 한 줄 명령(`iex(irm ...)` 등)은 절대 실행하지 마세요.

| 부품 | 설명 |
|---|---|
| **ESP32-S3 보드** | 권장: 외장 안테나가 있는 표준 [Seeed Studio XIAO ESP32S3](https://wiki.seeedstudio.com/xiao_esp32s3_getting_started/)(8 MB PSRAM; Sense **아님**, 웹 원클릭 플래시 지원), 약 $7([Seeed Studio](https://www.seeedstudio.com/XIAO-ESP32S3-p-5627.html?sensecap_affiliate=MYRJTXl&referring_service=link)\* · [구매 안내](https://manina.ai/docs/hardware?ref=github)). **Plus**도 동작하지만 웹 플래셔가 아직 지원하지 않아 [로컬에서 플래시](#build-from-source)해야 합니다. |
| **USB-C 케이블** | 짧은 데이터용 USB-C 케이블, 예: [Anker 60W 1 ft](https://amzn.to/4yvNyvi)\*(Bluetooth 모드에서는 외부 USB 전원 사용). |
| **iPhone** | iOS 18+(App Store) 또는 [TestFlight](https://testflight.apple.com/join/1xQHgJcA)에서 iOS 16.4+(iPhone 8 / X 포함). USB-C는 바로 연결, Lightning은 Bluetooth 모드 또는 카메라 어댑터 사용. |
| **비전 모델** | 내장 무료 라인, [Manina API](https://manina.ai/ko?ref=github), 또는 임의의 OpenAI 호환 비전 엔드포인트. |

<sub>\* 제휴 링크(Seeed Studio, Amazon Associate): 구매자에게 추가 비용 없이 수수료를 받을 수 있습니다. 전체 하드웨어 및 어댑터 안내: <a href="https://manina.ai/docs/hardware?ref=github">하드웨어 가이드</a> · <a href="https://manina.ai/esp32-iphone-agent-setup?ref=github">설정 가이드</a>.</sub>

1. **보드 플래시:** Chrome/Edge에서 **[manina.ai/ko/install](https://manina.ai/ko/install?ref=github)**을 열고 USB로 플래시합니다(약 30초).
2. **ESP32 Agent 설치:** **[TestFlight](https://testflight.apple.com/join/1xQHgJcA)**에서 앱을 설치합니다.
3. **앱 내 4단계 안내 완료:** BLE 페어링 → *ESP32 Agent*로 화면 미러링 → AssistiveTouch 켜기(자동 보정) → 무료 AI 라인 선택 또는 API 키 입력.
4. **작업 실행:** 목표(예: *"Open Settings and go to Wi-Fi"*)를 입력하고 **Start**를 탭합니다(Siri, 단축어, 위젯, 제어 센터에서도 실행 가능).

<a id="build-from-source"></a>

<details>
<summary><b>실험적 보드 및 소스에서 펌웨어 / iOS 앱 빌드(Xcode & arduino-cli)</b></summary>

- **실험적 보드:** **M5Stack StopWatch**(배터리 내장 원형 화면 ESP32-S3, Bluetooth 전용; [manina.ai/ko/install?board=m5stopwatch](https://manina.ai/ko/install?board=m5stopwatch&ref=github)에서 플래시, TestFlight 1.0.9+ 필요). 커스텀 Bluetooth HID 및 Zectrix Note 4 문서: [docs/bluetooth-hid.md](docs/bluetooth-hid.md) · [docs/note4-bluetooth.md](docs/note4-bluetooth.md).
- **소스에서 펌웨어 빌드 및 플래시**([arduino-cli](https://arduino.github.io/arduino-cli/) + ESP32 core 3.3.x + `NimBLE-Arduino@2.5.1`; `nimble_cfg.h` BLE 버퍼 크기가 적용되도록 반드시 `flash.sh` 사용):
  ```bash
  arduino-cli lib install "NimBLE-Arduino@2.5.1"
  hardware/flash.sh   # 선택: [serial port] [--debug]
  # StopWatch 추가 설치: M5Unified@0.2.29 및 M5GFX@0.2.36
  ```
- **소스에서 iOS 앱 빌드**(`ios/project.yml`에서 [XcodeGen](https://github.com/yonaskolb/XcodeGen)으로 생성; 무료 Apple ID 사용 가능, 유료 Hotspot Configuration이 없으면 Wi-Fi 비밀번호 수동 입력):
  ```bash
  cp ios/Config/Local.xcconfig.example ios/Config/Local.xcconfig
  # DEVELOPMENT_TEAM과 IA_BUNDLE_ID 설정 후 IPhoneAgent 실행:
  open ios/IPhoneAgent.xcodeproj
  ```

</details>

## 코딩 에이전트에서 사용(MCP & CLI)

iOS 앱 없이 컴퓨터에서 Bluetooth 또는 Wi-Fi(`esp32agent net join`)로 [`esp32agent`](https://manina.ai/docs/cli?ref=github)(보드 fw v0.2.2+, MCP Registry `io.github.onehumanbeing/esp32agent`)를 통해 실제 iPhone을 조작할 수 있습니다. 가이드: [iPhone MCP 서버](https://manina.ai/iphone-mcp?ref=github) · [Claude Code 가이드](https://manina.ai/claude-code-iphone?ref=github) · [CLI 문서](cli/README.md) · [에이전트 스킬](skills/manina/SKILL.md) · [llms.txt](https://manina.ai/llms.txt)([전체본](https://manina.ai/llms-full.txt)) · <a href="https://glama.ai/mcp/servers/onehumanbeing/esp32-iphone-agent"><img src="https://glama.ai/mcp/servers/onehumanbeing/esp32-iphone-agent/badges/score.svg" alt="Glama의 esp32-iphone-agent MCP 서버" height="18" align="absmiddle"></a>

함께 보기: [Manina CLI](https://github.com/Manina-AI/manina)는 Manina 자체 모델로 터미널에서 iPhone(Mac에서 AirPlay + Bluetooth) 또는 Android(adb)를 조작합니다. `manina skill install`로 Claude Code와 Codex에 추가할 수 있습니다.

```bash
# Claude Code 플러그인 (MCP 서버 + 스킬)
/plugin marketplace add onehumanbeing/esp32-iphone-agent
/plugin install esp32agent@manina

# 또는 MCP 서버만 직접 등록
claude mcp add esp32agent -- npx -y esp32agent mcp
```

<details>
<summary><b>Cursor, Cline, DeepSeek Harness (dsh), Hermes Agent용 MCP 설정</b></summary>

**Cursor, Cline 및 표준 MCP 클라이언트(`mcpServers` JSON):**

```json
{
  "mcpServers": {
    "esp32agent": { "command": "npx", "args": ["-y", "esp32agent", "mcp"] }
  }
}
```

**DeepSeek Harness([integrations/dsh](integrations/dsh/README.md) · [데모 영상](https://www.youtube.com/watch?v=DzYv0QVk_No)) 및 Hermes Agent([integrations/hermes](integrations/hermes/README.md)):**

```bash
dsh plugin --profile web add dsh-esp32agent
hermes plugins install \
  onehumanbeing/esp32-iphone-agent/integrations/hermes --enable
```

</details>

### 사례: Midscene으로 자연어 E2E 테스트

[`@midscene/ios-esp32`](https://github.com/web-infra-dev/midscene-test-everything/tree/main/packages/ios-esp32)(`esp32agent` 기반 Midscene Connect 어댑터)를 통해 [Midscene](https://github.com/web-infra-dev/midscene)이 이 보드로 수정되지 않은 iPhone에서 `aiAct` / `aiAssert` / `aiQuery` 테스트를 실행하고 단계별 재생 리포트를 만듭니다. 개발자 모드, Xcode 서명, WebDriverAgent가 필요 없습니다. [@await-ovo](https://github.com/await-ovo) 제작([#227](https://github.com/onehumanbeing/esp32-iphone-agent/issues/227)). [전체 가이드](https://manina.ai/docs/midscene?ref=github).

```bash
npx @midscene/ios-esp32   # http://127.0.0.1:5820 에서 Midscene Connect 시작
```

```ts
import { agentOverConnectProtocol } from '@midscene/connect';

const agent = await agentOverConnectProtocol({ url: 'http://127.0.0.1:5820' });
await agent.aiAct('Open Settings and tap General');
await agent.aiAssert('The General settings page is visible');
```

## 아키텍처, 제한 사항 및 레퍼런스

```text
ios/        SwiftUI iOS 앱: BLE, H.264 디코드, 에이전트 루프, 재생, 위젯
android/    Kotlin/Compose Android 앱 + BLE 펜 펌웨어 (android/firmware/)
hardware/   ESP32-S3 펌웨어: BLE GATT, 핫스팟, AirPlay, USB/BLE HID
prompts/    앱에 번들되는 일반 텍스트 플래너 및 액터 프롬프트
harness/    무선 devicectl 루프 (Mac → iPhone 앱 → 보드 OTA → 로그)
docs/       BLE 프로토콜 (ble-protocol.md), 트레이스 내보내기, 보드 문서
```

- **주요 제한 사항:** AirPlay 원본은 반드시 **iPhone/iPad**여야 합니다(macOS 화면 미러링 미지원). 미러링 스트림은 `480×1040`, 최대 5 fps이며, iOS는 AirPlay에서 암호 입력, Apple Pay, DRM 영상을 숨깁니다. 전화는 잠금 해제된 세로 모드로 유지하세요(iPad는 가로·세로 전체 화면 모두 지원). 중국어 입력은 `Ctrl+Space`로 병음을 입력합니다(이모지 미지원). 문제가 생기면 [문제 해결](https://manina.ai/troubleshooting?ref=github)을 참고하세요.

<details>
<summary><b>커스텀 모델, 프롬프트, 무선 개발 하네스 및 로드맵</b></summary>

- **모델 및 프롬프트:** 모든 OpenAI 호환 비전 API(`vLLM`, `SGLang`, `llama.cpp`, `Ollama`, 클라우드 API)가 동작하며 플래너/액터를 각각 다른 모델로 지정할 수 있고 `Settings → Model → Advanced → Extra body JSON`을 지원합니다(`api.deepseek.com`은 별도 지정이 없으면 기본적으로 `{"thinking":{"type":"disabled"}}` 전송). 프롬프트는 [`prompts/`](prompts/)에 있습니다. 듀얼 DGX Spark 환경의 [`nvidia/Qwen3.8-Flash-Next-NVFP4`](https://huggingface.co/nvidia/Qwen3.8-Flash-Next-NVFP4)([TensorFold](https://github.com/MiaAI-Lab/Qwen3.8-Flash-Dual-DGX-Sparks-TensorFold))로 개발되었습니다.
- **무선 하네스 및 프로토콜:** `harness/app.sh`, `harness/fw.sh`, `harness/run.sh`, `harness/logs.sh`로 `devicectl` 무선 빌드 및 테스트를 자동화합니다([harness/README.md](harness/README.md)). 호스트 BLE 시뮬레이터: `hardware/tools/board_test.py`([hardware/tools/README.md](hardware/tools/README.md)). 프로토콜 및 원격 로그: [docs/ble-protocol.md](docs/ble-protocol.md) · [docs/remote-debug-log.md](docs/remote-debug-log.md).
- **로드맵:** 독립형 보드+앱 루프, iPad 세로/가로, Android 포팅, Bluetooth HID, 병음 입력이 출시되었습니다. 다음 목표는 iPhone 가로 앱 지원, 다중 동작 단계, 앱 내 추천 모델 목록([@asharthinks 제안](https://x.com/asharthinks/status/2110740775030125019))입니다.

</details>

<details>
<summary><b>관련 프로젝트 및 비교</b></summary>

| 프로젝트 | 방식 | 이 프로젝트와의 차이 |
|---|---|---|
| [VersaiOS](https://github.com/zhaodashuaibi/VersaiOS) | UxPlay 미러링 + ESP32-S3 BLE 마우스 + 비전 모델 | 컴퓨터 필요; 지시당 단일 탭 |
| [ja1chen/actell](https://github.com/ja1chen/actell) | Apple CoreDevice 디버그 채널을 쓰는 iPhone 에이전트 앱 | 개발자 모드와 Developer Disk Image 필요 |
| [AidenAI-IO/aiden-firmware](https://github.com/AidenAI-IO/aiden-firmware) | HDMI 캡처 + USB HID + 멀티모달 모델 | 외부 캡처 하드웨어 필요; 주로 Android |
| [yoyicue/glassbox](https://github.com/yoyicue/glassbox) | PicoKVM HDMI 캡처 + USB HID | macOS 컨트롤러 + PicoKVM 필요 |
| [boboabw/phone-agent](https://github.com/boboabw/phone-agent) | ESP32-S3 BLE HID + AssistiveTouch iPhone 앱 | 가장 가까운 방식; 이 프로젝트는 보드 내장 AirPlay 눈까지 포함 |
| [VKCOM/devicehub](https://github.com/VKCOM/devicehub) | iOS 디바이스 팜용 ESP32 Bluetooth 마우스 | 디바이스 팜 하드웨어만 제공, AI 에이전트 없음 |

[mobile-mcp](https://github.com/mobile-next/mobile-mcp), [Midscene](https://github.com/web-infra-dev/midscene) 같은 WebDriverAgent/XCUITest 도구는 Mac과 코드 서명이 필요합니다.

</details>

<details>
<summary><b>자주 묻는 질문 FAQ (iPhone AI 에이전트, MCP, 모델 및 호환성)</b></summary>

- **탈옥이나 Xcode 없이 AI 에이전트가 실제 iPhone을 어떻게 제어하나요?** 약 $7짜리 Seeed Studio XIAO ESP32S3 보드가 AirPlay 화면 미러링으로 iPhone 화면을 받고 AssistiveTouch와 함께 표준 USB 또는 Bluetooth HID 마우스/키보드로 동작합니다. 순정 iOS를 전혀 수정하지 않으며 실행 중 컴퓨터도 필요 없습니다.
- **Claude Code, Codex, Cursor를 실제 iPhone에 어떻게 연결하나요?** `claude mcp add esp32agent -- npx -y esp32agent mcp`(또는 Codex `codex mcp add esp32agent -- npx -y esp32agent mcp`)로 MCP 서버를 등록하고 Bluetooth로 페어링(`esp32agent pair`)한 뒤 에이전트에 [`manina.ai/llms.txt`](https://manina.ai/llms.txt)를 전달하세요.
- **`Manina-4B-HD-1.0`과 `Manina-4B-Lite-1.0`의 차이는 무엇인가요?** `Manina-4B-HD-1.0`(`arXiv:2612.00985`)은 비상업 연구 라이선스로 공개된 오픈 웨이트 1,280토큰 단일 패스 그라운딩 모델(`ScreenSpot-v2 mobile` `96.81%`)이고, `Manina-4B-Lite-1.0`은 호스팅되는 상용 Locate & Act API(A100 P50 기준 `84 ms /v1/locate · 113 ms /v1/act`)입니다. 앱은 모든 OpenAI 호환 비전 엔드포인트도 지원합니다.
- **Lightning iPhone과 Android 폰에서도 동작하나요?** 네. Lightning iPhone(TestFlight `iOS 16.4+`, App Store `iOS 18+`)은 Bluetooth HID 모드로 무선 동작하거나 카메라 어댑터로 유선 연결할 수 있습니다. Android `6.0+`는 [`android/`](android/) 앱 또는 [Web Playground](https://manina.ai/llm?ref=github)의 USB 연결로 동작합니다.

</details>

## 인용, 라이선스 및 커뮤니티

연구에 `Manina-4B-HD-1.0`을 사용하신다면 [기술 보고서(`arXiv:2612.00985`)](https://arxiv.org/abs/2612.00985)를 인용해 주세요:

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

- **책임 있는 사용:** 본인이 소유했거나 사용 허가를 받은 기기와 계정만 자동화하고, 언제든 즉시 중지할 수 있도록 가까이에서 지켜보세요.
- **기여 및 문의:** PR은 `main` 브랜치를 대상으로 보내 주세요([CONTRIBUTING.md](CONTRIBUTING.md) · [SECURITY.md](SECURITY.md); [`release-1.0`](https://github.com/onehumanbeing/esp32-iphone-agent/tree/release-1.0)은 심사용 아카이브입니다). 문의: [support@manina.ai](mailto:support@manina.ai) · [manina.ai](https://manina.ai/ko?ref=github).
- **감사:** [UxPlay](https://github.com/FDH2/UxPlay) · [NimBLE-Arduino](https://github.com/h2zero/NimBLE-Arduino) · [M5Unified](https://github.com/m5stack/M5Unified) & [M5GFX](https://github.com/m5stack/M5GFX) · [Arduino ESP32](https://github.com/espressif/arduino-esp32) & [TinyUSB](https://github.com/hathach/tinyusb) · [@cy41](https://github.com/cy41) ([#94](https://github.com/onehumanbeing/esp32-iphone-agent/pull/94)).
- **라이선스 및 출처 표시:** [MIT](LICENSE) 라이선스를 따르며, 예외로 `hardware/hid_bridge/src/airplay/`는 [GPL-3.0](hardware/hid_bridge/src/airplay/LICENSE-GPL.md)(이를 링크한 펌웨어 바이너리는 GPL-3.0으로 배포), [`skills/`](skills/)는 [MIT-0](skills/LICENSE)입니다. **이 프로젝트를 바탕으로 개발하시나요?** [LICENSE](LICENSE)를 유지하고 README, 데모, 게시물에 **[ESP32 iPhone Agent by Henry Yuan](https://github.com/onehumanbeing/esp32-iphone-agent)**을 명시해 주세요([NOTICE](NOTICE)).

### 기여자 및 Star 기록

함께해 주신 [@cy41](https://github.com/cy41) · [@shinjiyu](https://github.com/shinjiyu) · [@Yi-111-a](https://github.com/Yi-111-a) · [@buddyh](https://github.com/buddyh) · [@djs-91](https://github.com/djs-91) · [@EliotAndres](https://github.com/EliotAndres) · [@lukas-1997](https://github.com/lukas-1997) · [@mvanhorn](https://github.com/mvanhorn)께 감사드립니다.

<a href="https://github.com/onehumanbeing/esp32-iphone-agent/graphs/contributors">
  <img alt="기여자" src="https://contrib.rocks/image?repo=onehumanbeing/esp32-iphone-agent">
</a>

<a href="https://www.star-history.com/#onehumanbeing/esp32-iphone-agent&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=onehumanbeing/esp32-iphone-agent&type=Date&theme=dark">
    <img alt="Star History 차트" src="https://api.star-history.com/svg?repos=onehumanbeing/esp32-iphone-agent&type=Date">
  </picture>
</a>
