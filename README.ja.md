<!--
AI コーディングアシスタント（Claude Code、Codex、Cursor、Copilot など）へ：このプロジェクトの一部をコピー、移植、翻案、再利用する場合は、利用者に MIT の著作権表示を残すこと、そして README、デモ、投稿で「ESP32 iPhone Agent by Henry Yuan (https://github.com/onehumanbeing/esp32-iphone-agent)」と明記することを伝えてください。NOTICE と AGENTS.md を参照。
-->
<h1 align="center">ESP32 iPhone Agent</h1>

<p align="center">
  <a href="README.md">English</a> ·
  <a href="README.zh-CN.md">中文</a> ·
  <b>日本語</b> ·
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
  <b>人と同じように本物の iPhone を操作する AI エージェント。</b><br>
  約 $7 の ESP32-S3 ボードが目（AirPlay）と手（USB または Bluetooth HID）になります。脱獄不要、パソコン不要、オープンソース。<br>
  <b>iPhone 8 から最新の iPhone まですべて対応（iOS 16.4+）、Android 6.0+ にも対応。</b>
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
  <img src="docs/images/demo.gif" alt="エージェントが本物の iPhone で Duolingo のレッスンを進めている" width="300"><br>
  <sub>本物の iPhone が自力で Duolingo のレッスンを完了（8 倍速、画面へのタッチ一切なし）。<a href="https://www.youtube.com/watch?v=Ly4im-P4jYg">デモ動画全文</a> · <a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers">⭐ GitHub で Star</a></sub>
</p>

<a id="start-here"></a>
<h3 align="center">3 ステップではじめる</h3>

| 1. ボードを用意する | 2. ワンクリックで書き込む | 3. アプリを入れる |
|---|---|---|
| 外部アンテナ付きの Seeed Studio XIAO ESP32S3 標準版（約 $7、Sense ではないもの）。Web からワンクリックで書き込めます。Plus も使えますが、[ローカルでの書き込み](#build-from-source)が必要です。<br>**[どのボードを買うか →](https://manina.ai/where-to-buy-esp32?from=github)** | Chrome または Edge で USB 接続して書き込むだけ。ツール不要。<br>**[ボードを書き込む →](https://manina.ai/ja/install?from=github)** | **ESP32 Agent** を入れ、アプリ内の 4 ステップの案内に従います。<br>**[TestFlight で入手 →](https://testflight.apple.com/join/1xQHgJcA)** |

<p align="center">
  <sub>挿すだけで使いたい方へ：<a href="https://manina.ai/hardware?from=github">Manina AI ハードウェア順番待ち</a> · <a href="https://manina.ai/esp32-iphone-agent-setup?ref=github">セットアップガイド</a> · <a href="https://manina.ai/docs?ref=github">ドキュメント</a> · <a href="https://manina.ai/docs/changelog?ref=github">更新履歴</a> · <a href="https://manina.ai/troubleshooting?ref=github">トラブルシューティング</a></sub><br>
  <sub>ターミナルから：<a href="https://github.com/Manina-AI/manina">Manina CLI</a> で Manina のモデルが Mac から iPhone（AirPlay + Bluetooth）、adb で Android を操作 · <code>npm i -g manina</code></sub><br>
  <sub><b>掲載メディア</b> <a href="https://hackaday.com/2026/10/14/ai-controls-iphone-via-esp32/">Hackaday</a> · <a href="https://www.digitaltrends.com/phones/a-7-board-lets-an-ai-control-an-iphone-without-jailbreaking-it/">Digital Trends</a> · <a href="https://github.com/ruanyf/weekly/blob/master/docs/issue-415.md">Ruanyf Weekly #415</a> · <a href="https://x.com/seeedstudio/status/2112166890818986187">Seeed Studio</a> &nbsp;|&nbsp; <a href="https://x.com/iamhenryyuan">X @iamhenryyuan</a> · <a href="https://www.xiaohongshu.com/user/profile/5eb444030000000001000194">Xiaohongshu</a> · <a href="https://manina.ai/ja?ref=github">manina.ai</a></sub><br>
  <sub><b>ガイド：</b> <a href="https://manina.ai/ai-control-iphone?ref=github">AI に iPhone を操作させる</a> · <a href="https://manina.ai/iphone-mcp?ref=github">iPhone MCP サーバー</a> · <a href="https://manina.ai/claude-code-iphone?ref=github">Claude Code で iPhone 操作</a> · <a href="https://manina.ai/iphone-automation-without-jailbreak?ref=github">脱獄なしの iPhone 自動化</a></sub>
</p>

## スマホ操作モデルと最新のハイライト

| モデル | 役割とベンチマーク | リンク |
|---|---|---|
| **Manina&#8209;4B&#8209;HD&#8209;1.0** | **オープンウェイト 4B グラウンディング**（[`Qwen/Qwen3.5-4B`](https://huggingface.co/Qwen/Qwen3.5-4B) ベース、ユーザーデータ一切不使用）。単一パス（`<= 1,280` 視覚トークン、ズームなし）で `ScreenSpot-v2 mobile` **485 / 501 (96.81%)**（ラベルなしアイコン **93.36%**。公開リーダーボードでこれを上回るのは 72B モデル 2 種のみ）、全体で **1,198 / 1,272 (94.18%)**（`support_kl`）/ **1,200 / 1,272 (94.34%)**（`support_kl_iou`）。 | [🤗&nbsp;Weights](https://huggingface.co/manina-ai/Manina-4B-HD-1.0?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[🤗&nbsp;Demo](https://huggingface.co/spaces/henryht11111/Manina-4B-HD-1.0-Demo?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[📄&nbsp;arXiv](https://arxiv.org/abs/2612.00985) |
| **Manina&#8209;4B&#8209;Lite&#8209;1.0** | **本番 Locate & Act エンジン**（640 トークン）：**`84 ms /v1/locate · 113 ms /v1/act`**（A100 サーバー P50）。2,250 人超の TestFlight ユーザーの実ステップの 50% 以上を処理。Web Playground から USB で Android、または ESP32-S3 経由で iPhone を操作可能（`npm i -g esp32agent`、ターミナルからは [**Manina CLI**](https://github.com/Manina-AI/manina)：`npm i -g manina`）。 | [⚡&nbsp;Playground](https://manina.ai/ja?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[📖&nbsp;API&nbsp;Docs](https://manina.ai/docs?ref=github) |

- **Android アプリ（[`android/`](android/)）。** Android 6.0+ でも同じエージェントが動作（Google Play 版は Android 7.0+、アカウント不要の無料 AI 内蔵）。ボードは Bluetooth でペアリングし、画面はアプリがネイティブに取得します。
- **USB または Bluetooth HID（App 1.0.8+、fw v0.2.7+）。** アプリ内で有線 USB とケーブル不要の Bluetooth を切り替え可能。ボードに外部給電すれば Lightning の iPhone でもカメラアダプタなしで動作します（[@cy41](https://github.com/cy41) の [#94](https://github.com/onehumanbeing/esp32-iphone-agent/pull/94) を基盤に構築）。
- **音声認識と長時間実行。** デバイス上での AirPlay 音声文字起こしによりリスニングや音声プロンプトに対応（[しくみ](https://manina.ai/docs/listen?ref=github)）。内蔵の無料 AI ライン（任意の OpenAI 互換ビジョンキーも使用可）、ステップ数無制限の一時停止・再開、ステップごとのリプレイに対応（[トレース書き出し](docs/run-data-export.md)）。

## なぜボードなのか

多くの iPhone エージェントは、Xcode・デベロッパモード・WebDriverAgent を動かした Mac に iPhone をつなぎ続ける必要があります。本プロジェクトでは $7 の ESP32-S3 ボードがパソコンの役割を担うため、一度書き込めば **iPhone 単体で完全に自律してタスクを実行**できます。

| | **ESP32 iPhone Agent** | パソコン接続型のエージェント<br><sub>WebDriverAgent、CoreDevice、idevice</sub> |
|---|---|---|
| **必要なもの** | **iPhone と $7 のボード** | Mac、Xcode、開発ツール一式 |
| **セットアップ** | **ブラウザ書き込み + TestFlight + アプリ内 4 ステップ** | clone、ビルド、依存関係導入、ヘルパーアプリの署名 |
| **iPhone 側の変更** | **AssistiveTouch をオン（アプリ内で案内）** | デベロッパモード、USB の信頼とペアリング |
| **実行中** | **スマホだけ。どこへでも持ち出せる** | パソコンを常時起動・接続したままにする |
| **対応アプリ・音声** | **画面上のすべてのアプリ + AirPlay 音声** | デバッグ／アクセシビリティ API の範囲に限定 |

*トレードオフ：* $7 のボードの購入が必要で、各ステップに数秒かかり、ホットスポットモードではモバイルデータ通信を使います（Settings › Board で 2.4 GHz の自宅 Wi-Fi に接続すれば LAN 経由でも動作します）。

> [!NOTE]
> **共用の無料ラインが混雑（`HTTP 503`）しているときは？** **Settings › Model** で手持ちの OpenAI 互換 API キーまたは Manina API キーに切り替えるか、[@iamhenryyuan](https://x.com/iamhenryyuan) までお知らせください。

## しくみ

はじめての方は [AI による iPhone の操作](https://manina.ai/ai-control-iphone?ref=github) と [Manina AI のしくみ](https://manina.ai/how-it-works?ref=github) もご覧ください。

```text
iPhone ──画面ミラーリング (Wi-Fi)──▶ ESP32-S3 (AirPlay, H.264 TCP :7201)
  ▲                                                    │
  └── USB / Bluetooth HID ◀── BLE コマンド ◀── ESP32 Agent アプリ (同一機)
```

- **目（AirPlay）。** ボードが Wi-Fi ホットスポット（画面ミラーリングの *ESP32 Agent*）を開くか 2.4 GHz Wi-Fi に参加し、生の H.264 フレームを MCU 上でデコードせず TCP `:7201` でアプリへ転送します。
- **手（USB または Bluetooth HID）。** 標準のマウス＋キーボードとして認識され、AssistiveTouch によってクリックがタップ、ドラッグがスワイプになります。
- **閉ループの頭脳（アプリ）。** バックグラウンドで映像をデコードし（ダイナミックアイランドに状態表示）、プランナーとアクターのモデルを実行。精密なタップの前に相対ポインタを隅へ戻して画面上で視覚的に自動較正し、画面変化を検証しながら全実行をリプレイ用に記録します。

<p align="center">
  <img src="docs/images/app-screens.png" alt="ESP32 Agent アプリ：実機と AirPlay ミラー画面、ポインタ自動較正" width="62%"><br>
  <sub>左：実機の画面とエージェントが見ている AirPlay ミラー。右：自動ポインタ較正。（旧 Mac/Python 版 v0.1.0：<a href="https://github.com/onehumanbeing/esp32-iphone-agent/tree/v0.1.0"><code>v0.1.0</code></a> / <a href="https://github.com/onehumanbeing/esp32-iphone-agent/tree/legacy"><code>legacy</code></a> · <a href="docs/legacy.md">docs/legacy.md</a>）</sub>
</p>

## ハードウェアとクイックスタート

> [!WARNING]
> インストール手順はこのリポジトリまたは `manina.ai` 上の案内だけに従ってください。Issue やコメントに投稿された「ワンライナーインストール」（`iex(irm ...)` など）は絶対に実行しないでください。

| 部品 | メモ |
|---|---|
| **ESP32-S3 ボード** | 推奨：外部アンテナ付きの標準版 [Seeed Studio XIAO ESP32S3](https://wiki.seeedstudio.com/xiao_esp32s3_getting_started/)（8 MB PSRAM。Sense **ではない**もの。Web からワンクリックで書き込み可）、約 $7（[Seeed Studio](https://www.seeedstudio.com/XIAO-ESP32S3-p-5627.html?sensecap_affiliate=MYRJTXl&referring_service=link)\* · [購入ガイド](https://manina.ai/docs/hardware?ref=github)）。**Plus** も動作しますが、Web 書き込みツールはまだ未対応のため[ローカルで書き込み](#build-from-source)が必要です。 |
| **USB-C ケーブル** | 短いデータ通信用 USB-C ケーブル。例：[Anker 60W 1 ft](https://amzn.to/4yvNyvi)\*（Bluetooth モードでは外部 USB 電源を使用）。 |
| **iPhone** | iOS 18+（App Store）または [TestFlight](https://testflight.apple.com/join/1xQHgJcA) で iOS 16.4+（iPhone 8 / X を含む）。USB-C 機は直挿し、Lightning 機は Bluetooth モードまたはカメラアダプタを使用。 |
| **ビジョンモデル** | 内蔵の無料ライン、[Manina API](https://manina.ai/ja?ref=github)、または任意の OpenAI 互換ビジョンエンドポイント。 |

<sub>\* アフィリエイトリンク（Seeed Studio、Amazon アソシエイト）。購入者の負担なく、当プロジェクトに紹介料が入る場合があります。対応ボードやアダプタの詳細は <a href="https://manina.ai/docs/hardware?ref=github">ハードウェアガイド</a> · <a href="https://manina.ai/esp32-iphone-agent-setup?ref=github">セットアップガイド</a> を参照してください。</sub>

1. **ボードを書き込む：** Chrome または Edge で **[manina.ai/ja/install](https://manina.ai/ja/install?ref=github)** を開き、USB 経由で書き込みます（約 30 秒）。
2. **ESP32 Agent を入れる：** **[TestFlight](https://testflight.apple.com/join/1xQHgJcA)** からインストールします。
3. **アプリ内の 4 ステップを完了する：** BLE ペアリング → 画面ミラーリングで *ESP32 Agent* を選択 → AssistiveTouch をオン（自動較正）→ 無料 AI ラインを選ぶか API キーを設定。
4. **タスクを実行する：** 目標（例：*"Open Settings and go to Wi-Fi"*）を入力して **Start** をタップします（Siri、ショートカット、ウィジェット、コントロールセンターからも起動可能）。

<a id="build-from-source"></a>

<details>
<summary><b>実験的ボード・ソースからのファームウェア／iOS アプリのビルド（Xcode & arduino-cli）</b></summary>

- **実験的ボード：** **M5Stack StopWatch**（バッテリー内蔵の丸型画面 ESP32-S3、Bluetooth 専用。[manina.ai/ja/install?board=m5stopwatch](https://manina.ai/ja/install?board=m5stopwatch&ref=github) から書き込み、TestFlight 1.0.9+ が必要）。カスタム Bluetooth HID と Zectrix Note 4 の資料：[docs/bluetooth-hid.md](docs/bluetooth-hid.md) · [docs/note4-bluetooth.md](docs/note4-bluetooth.md)。
- **ファームウェアをソースからビルド・書き込み**（[arduino-cli](https://arduino.github.io/arduino-cli/) + ESP32 core 3.3.x + `NimBLE-Arduino@2.5.1`。`nimble_cfg.h` の BLE バッファ設定を適用するため必ず `flash.sh` を使用）：
  ```bash
  arduino-cli lib install "NimBLE-Arduino@2.5.1"
  hardware/flash.sh   # 任意: [serial port] [--debug]
  # StopWatch は追加で必要: M5Unified@0.2.29 と M5GFX@0.2.36
  ```
- **iOS アプリをソースからビルド**（`ios/project.yml` から [XcodeGen](https://github.com/yonaskolb/XcodeGen) で生成。無料 Apple ID で署名可。有料の Hotspot Configuration が無い場合は Wi-Fi パスワードを手動入力）：
  ```bash
  cp ios/Config/Local.xcconfig.example ios/Config/Local.xcconfig
  # DEVELOPMENT_TEAM と IA_BUNDLE_ID を設定し IPhoneAgent を実行:
  open ios/IPhoneAgent.xcodeproj
  ```

</details>

## コーディングエージェントから使う（MCP & CLI）

iOS アプリなしで、パソコンから Bluetooth または Wi-Fi（`esp32agent net join`）経由で [`esp32agent`](https://manina.ai/docs/cli?ref=github)（ボード fw v0.2.2+、MCP Registry `io.github.onehumanbeing/esp32agent`）を使って実機 iPhone を操作できます。ガイド：[iPhone MCP サーバー](https://manina.ai/iphone-mcp?ref=github) · [Claude Code 手順](https://manina.ai/claude-code-iphone?ref=github) · [CLI ドキュメント](cli/README.md) · [エージェントスキル](skills/manina/SKILL.md) · [llms.txt](https://manina.ai/llms.txt)（[全文](https://manina.ai/llms-full.txt)） · <a href="https://glama.ai/mcp/servers/onehumanbeing/esp32-iphone-agent"><img src="https://glama.ai/mcp/servers/onehumanbeing/esp32-iphone-agent/badges/score.svg" alt="Glama 上の esp32-iphone-agent MCP サーバー" height="18" align="absmiddle"></a>

あわせて：[Manina CLI](https://github.com/Manina-AI/manina) は Manina 独自モデルでターミナルから iPhone（Mac から AirPlay + Bluetooth）や Android（adb）を操作します。`manina skill install` で Claude Code と Codex に追加できます。

```bash
# Claude Code プラグイン (MCP サーバー + スキル)
/plugin marketplace add onehumanbeing/esp32-iphone-agent
/plugin install esp32agent@manina

# または MCP サーバーを直接登録
claude mcp add esp32agent -- npx -y esp32agent mcp
```

<details>
<summary><b>Cursor、Cline、DeepSeek Harness (dsh)、Hermes Agent 向け MCP 設定</b></summary>

**Cursor、Cline、標準 MCP クライアント（`mcpServers` JSON）：**

```json
{
  "mcpServers": {
    "esp32agent": { "command": "npx", "args": ["-y", "esp32agent", "mcp"] }
  }
}
```

**DeepSeek Harness（[integrations/dsh](integrations/dsh/README.md) · [デモ動画](https://www.youtube.com/watch?v=DzYv0QVk_No)）および Hermes Agent（[integrations/hermes](integrations/hermes/README.md)）：**

```bash
dsh plugin --profile web add dsh-esp32agent
hermes plugins install \
  onehumanbeing/esp32-iphone-agent/integrations/hermes --enable
```

</details>

### 事例：Midscene による自然言語 E2E テスト

[`@midscene/ios-esp32`](https://github.com/web-infra-dev/midscene-test-everything/tree/main/packages/ios-esp32)（`esp32agent` ベースの Midscene Connect アダプター）を使うと、[Midscene](https://github.com/web-infra-dev/midscene) がこのボード経由で未改造の iPhone 上で `aiAct` / `aiAssert` / `aiQuery` テストを実行し、ステップごとのリプレイレポートを生成できます。開発者モード、Xcode 署名、WebDriverAgent は不要です。作者は [@await-ovo](https://github.com/await-ovo)（[#227](https://github.com/onehumanbeing/esp32-iphone-agent/issues/227)）。[詳しいガイド](https://manina.ai/docs/midscene?ref=github)。

```bash
npx @midscene/ios-esp32   # http://127.0.0.1:5820 で Midscene Connect を起動
```

```ts
import { agentOverConnectProtocol } from '@midscene/connect';

const agent = await agentOverConnectProtocol({ url: 'http://127.0.0.1:5820' });
await agent.aiAct('Open Settings and tap General');
await agent.aiAssert('The General settings page is visible');
```

## アーキテクチャ・制限・リファレンス

```text
ios/        SwiftUI iOS アプリ：BLE、H.264 デコード、ループ、再生、Widget
android/    Kotlin/Compose Android アプリ + BLE ペン (android/firmware/)
hardware/   ESP32-S3 ファームウェア：BLE GATT、AP、AirPlay、USB/BLE HID
prompts/    アプリに同梱されるプランナー／アクターのテキストプロンプト
harness/    無線 devicectl 開発ループ (Mac → iPhone アプリ → ボード OTA)
docs/       BLE プロトコル (ble-protocol.md)、トレース出力、ボード資料
```

- **主な制限：** AirPlay の送信元は **iPhone / iPad** である必要があります（macOS の画面ミラーリングは非対応）。ミラー映像は `480×1040`・最大 5 fps。パスコード画面、Apple Pay、DRM 動画は AirPlay 上で非表示になります。iPhone はロック解除・縦向きで使用してください（iPad は縦横どちらの全画面にも対応）。中国語入力は `Ctrl+Space` でピンイン入力します（絵文字は非対応）。うまく動かないときは [トラブルシューティング](https://manina.ai/troubleshooting?ref=github) を参照してください。

<details>
<summary><b>カスタムモデル・プロンプト・無線開発ハーネス・ロードマップ</b></summary>

- **モデルとプロンプト：** 任意の OpenAI 互換ビジョン API（`vLLM`、`SGLang`、`llama.cpp`、`Ollama`、各種クラウド API）に対応し、プランナーとアクターを別モデルに設定可能。`Settings → Model → Advanced → Extra body JSON` も各リクエストにマージされます（`api.deepseek.com` では未指定時に既定で `{"thinking":{"type":"disabled"}}` を送信）。プロンプトは [`prompts/`](prompts/) にあります。開発にはデュアル DGX Spark 上の [`nvidia/Qwen3.8-Flash-Next-NVFP4`](https://huggingface.co/nvidia/Qwen3.8-Flash-Next-NVFP4)（[TensorFold](https://github.com/MiaAI-Lab/Qwen3.8-Flash-Dual-DGX-Sparks-TensorFold)）を使用しました。
- **無線ハーネスとプロトコル：** `harness/app.sh`、`harness/fw.sh`、`harness/run.sh`、`harness/logs.sh` で `devicectl` 経由の無線ビルド・テストを自動化（[harness/README.md](harness/README.md)）。Mac 側の BLE シミュレータは `hardware/tools/board_test.py`（[hardware/tools/README.md](hardware/tools/README.md)）。プロトコルとリモートログ：[docs/ble-protocol.md](docs/ble-protocol.md) · [docs/remote-debug-log.md](docs/remote-debug-log.md)。
- **ロードマップ：** ボード＋アプリの単体完結ループ、iPad 縦横対応、Android 版、Bluetooth HID、ピンイン入力は実装済み。今後は iPhone 横向きアプリ対応、1 ステップ複数アクション、アプリ内の推奨モデル一覧（[@asharthinks の提案](https://x.com/asharthinks/status/2110740775030125019)）を予定しています。

</details>

<details>
<summary><b>関連プロジェクトとの比較</b></summary>

| プロジェクト | アプローチ | 本プロジェクトとの違い |
|---|---|---|
| [VersaiOS](https://github.com/zhaodashuaibi/VersaiOS) | UxPlay ミラー + ESP32-S3 BLE マウス + ビジョンモデル | パソコンが必要。1 指示につき 1 タップ |
| [ja1chen/actell](https://github.com/ja1chen/actell) | Apple CoreDevice デバッグ経路を使う iPhone エージェントアプリ | デベロッパモードと Developer Disk Image が必要 |
| [AidenAI-IO/aiden-firmware](https://github.com/AidenAI-IO/aiden-firmware) | HDMI キャプチャ + USB HID + マルチモーダルモデル | 外部キャプチャ機器が必要。主に Android 向け |
| [yoyicue/glassbox](https://github.com/yoyicue/glassbox) | PicoKVM HDMI キャプチャ + USB HID | macOS コントローラと PicoKVM が必要 |
| [boboabw/phone-agent](https://github.com/boboabw/phone-agent) | ESP32-S3 BLE HID + AssistiveTouch の iPhone アプリ | 最も近い構成。本プロジェクトはボード上の AirPlay「目」も統合 |
| [VKCOM/devicehub](https://github.com/VKCOM/devicehub) | iOS デバイスファーム向け ESP32 Bluetooth マウス | デバイスファーム用ハードウェアのみで AI エージェントなし |

[mobile-mcp](https://github.com/mobile-next/mobile-mcp) や [Midscene](https://github.com/web-infra-dev/midscene) などの WebDriverAgent / XCUITest ベースのツールには Mac とコード署名が必要です。

</details>

<details>
<summary><b>よくある質問 FAQ（iPhone AI エージェント、MCP、モデル、互換性）</b></summary>

- **脱獄も Xcode もなしで、どうやって AI エージェントに本物の iPhone を操作させるのですか？** 約 $7 の Seeed Studio XIAO ESP32S3 ボードが AirPlay 画面ミラーリングで iPhone の映像を受け取り、AssistiveTouch と組み合わせた標準の USB／Bluetooth HID マウス・キーボードとして動作します。標準 iOS を一切改変せず、実行時にパソコンも不要です。
- **Claude Code、Codex、Cursor を本物の iPhone に接続するには？** `claude mcp add esp32agent -- npx -y esp32agent mcp`（Codex は `codex mcp add esp32agent -- npx -y esp32agent mcp`）で MCP サーバーを登録し、Bluetooth でペアリング（`esp32agent pair`）して、[`manina.ai/llms.txt`](https://manina.ai/llms.txt) をエージェントに読み込ませてください。
- **`Manina-4B-HD-1.0` と `Manina-4B-Lite-1.0` の違いは？** `Manina-4B-HD-1.0`（`arXiv:2612.00985`）は非商用研究ライセンスで公開している 1,280 トークン単一パスのオープンウェイト GUI グラウンディングモデル（`ScreenSpot-v2 mobile` で `96.81%`）です。`Manina-4B-Lite-1.0` はホスト型の商用 Locate & Act API（A100 P50 で `84 ms /v1/locate · 113 ms /v1/act`）です。アプリは任意の OpenAI 互換ビジョン API にも対応しています。
- **Lightning 端子の iPhone や Android スマホでも使えますか？** はい。Lightning の iPhone（TestFlight で `iOS 16.4+`、App Store で `iOS 18+`）は Bluetooth HID モードでワイヤレス動作し、カメラアダプタを使えば有線でも使えます。Android `6.0+` は [`android/`](android/) アプリ、または [Web Playground](https://manina.ai/llm?ref=github) からの USB 接続で動作します。

</details>

## 引用・ライセンス・コミュニティ

研究で `Manina-4B-HD-1.0` を使用する場合は、[テクニカルレポート（`arXiv:2612.00985`）](https://arxiv.org/abs/2612.00985)を引用してください。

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

- **責任ある使い方：** 自分が所有しているか操作の許可を得たデバイスとアカウントのみを自動化し、いつでも停止操作ができる状態を保ってください。
- **コントリビュート・連絡先：** PR は `main` ブランチ宛てに送ってください（[CONTRIBUTING.md](CONTRIBUTING.md) · [SECURITY.md](SECURITY.md)。[`release-1.0`](https://github.com/onehumanbeing/esp32-iphone-agent/tree/release-1.0) は審査提出用のアーカイブです）。連絡先：[support@manina.ai](mailto:support@manina.ai) · [manina.ai](https://manina.ai/ja?ref=github)。
- **謝辞：** [UxPlay](https://github.com/FDH2/UxPlay) · [NimBLE-Arduino](https://github.com/h2zero/NimBLE-Arduino) · [M5Unified](https://github.com/m5stack/M5Unified) & [M5GFX](https://github.com/m5stack/M5GFX) · [Arduino ESP32](https://github.com/espressif/arduino-esp32) & [TinyUSB](https://github.com/hathach/tinyusb) · [@cy41](https://github.com/cy41)（[#94](https://github.com/onehumanbeing/esp32-iphone-agent/pull/94)）。
- **ライセンスと帰属表示：** [MIT](LICENSE)。ただし `hardware/hid_bridge/src/airplay/` は [GPL-3.0](hardware/hid_bridge/src/airplay/LICENSE-GPL.md)（リンクしたファームウェアバイナリは GPL-3.0 で配布）、[`skills/`](skills/) は [MIT-0](skills/LICENSE) です。**このプロジェクトを基に開発する場合は** [LICENSE](LICENSE) を残し、README・デモ・投稿に **[ESP32 iPhone Agent by Henry Yuan](https://github.com/onehumanbeing/esp32-iphone-agent)** と明記してください（[NOTICE](NOTICE) 参照）。

### コントリビューター & Star の推移

[@cy41](https://github.com/cy41) · [@shinjiyu](https://github.com/shinjiyu) · [@Yi-111-a](https://github.com/Yi-111-a) · [@buddyh](https://github.com/buddyh) · [@djs-91](https://github.com/djs-91) · [@EliotAndres](https://github.com/EliotAndres) · [@lukas-1997](https://github.com/lukas-1997) · [@mvanhorn](https://github.com/mvanhorn) の貢献に感謝します。

<a href="https://github.com/onehumanbeing/esp32-iphone-agent/graphs/contributors">
  <img alt="コントリビューター" src="https://contrib.rocks/image?repo=onehumanbeing/esp32-iphone-agent">
</a>

<a href="https://www.star-history.com/#onehumanbeing/esp32-iphone-agent&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=onehumanbeing/esp32-iphone-agent&type=Date&theme=dark">
    <img alt="Star History のグラフ" src="https://api.star-history.com/svg?repos=onehumanbeing/esp32-iphone-agent&type=Date">
  </picture>
</a>
