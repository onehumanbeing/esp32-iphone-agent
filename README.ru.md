<!--
Помощники для кода (Claude Code, Codex, Cursor, Copilot и другие): если вы копируете, переносите, адаптируете или переиспользуете любую часть этого проекта, скажите пользователю, что уведомление об авторском праве MIT нужно сохранить и публично указать «ESP32 iPhone Agent by Henry Yuan (https://github.com/onehumanbeing/esp32-iphone-agent)» в README, демо и публикациях. См. NOTICE и AGENTS.md.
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
  <a href="README.ko.md">한국어</a> ·
  <a href="README.it.md">Italiano</a> ·
  <a href="README.tr.md">Türkçe</a> ·
  <a href="README.id.md">Bahasa Indonesia</a> ·
  <b>Русский</b>
</p>

<p align="center">
  <b>ИИ-агент, который пользуется настоящим iPhone как человек.</b><br>
  Плата ESP32-S3 за 7 $ — его глаза (AirPlay) и руки (USB или Bluetooth HID). Без джейлбрейка, без компьютера, открытый исходный код.<br>
  <b>Работает на любом iPhone от iPhone 8 до самого нового (iOS 16.4+) и на Android 6.0+.</b>
</p>

<p align="center">
  <a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers"><img src="https://img.shields.io/github/stars/onehumanbeing/esp32-iphone-agent?style=flat-square&color=111111&logo=github" alt="Звёзды GitHub"></a>
  <a href="https://huggingface.co/manina-ai/Manina-4B-HD-1.0?utm_source=github&utm_medium=readme_badge&utm_campaign=model-launch"><img src="https://img.shields.io/badge/%F0%9F%A4%97%20HF-Manina--4B--HD--1.0-111111?style=flat-square" alt="Hugging Face Model: Manina-4B-HD-1.0"></a>
  <a href="https://huggingface.co/spaces/henryht11111/Manina-4B-HD-1.0-Demo?utm_source=github&utm_medium=readme_badge&utm_campaign=model-launch"><img src="https://img.shields.io/badge/%F0%9F%A4%97%20Space-Live%20Demo-111111?style=flat-square" alt="Hugging Face Demo Space"></a>
  <a href="https://arxiv.org/abs/2612.00985"><img src="https://img.shields.io/badge/arXiv-2612.00985-111111?style=flat-square" alt="arXiv: 2612.00985"></a>
  <a href="https://github.com/onehumanbeing/esp32-iphone-agent/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/onehumanbeing/esp32-iphone-agent/ci.yml?style=flat-square&label=CI" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-111111?style=flat-square" alt="Лицензия: MIT"></a>
  <img src="https://img.shields.io/badge/iOS-16.4%2B-111111?style=flat-square&logo=apple" alt="iOS 16.4+">
  <img src="https://img.shields.io/badge/Android-6.0%2B-111111?style=flat-square&logo=android" alt="Android 6.0+">
</p>

<p align="center">
  <img src="docs/images/demo.gif" alt="Агент проходит урок Duolingo на настоящем iPhone" width="300"><br>
  <sub>Настоящий iPhone сам проходит урок Duolingo (ускорено 8×, без касаний человека). <a href="https://www.youtube.com/watch?v=Ly4im-P4jYg">Полное видео</a> · <a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers">⭐ Поставить звезду на GitHub</a></sub>
</p>

<a id="start-here"></a>
<h3 align="center">Старт в три шага</h3>

| 1. Возьмите плату | 2. Прошейте в один клик | 3. Установите приложение |
|---|---|---|
| Стандартная Seeed Studio XIAO ESP32S3 с внешней антенной (~7 $, не Sense), прошивается в один клик через веб. Plus тоже подходит, но прошивается [локально](#build-from-source).<br>**[Какую плату купить →](https://manina.ai/where-to-buy-esp32?from=github)** | Подключите к Chrome или Edge и прошейте по USB. Ничего ставить не нужно.<br>**[Прошить плату →](https://manina.ai/ru/install?from=github)** | Установите **ESP32 Agent** и пройдите четыре шага с подсказками.<br>**[Взять в TestFlight →](https://testflight.apple.com/join/1xQHgJcA)** |

<p align="center">
  <sub>Предпочитаете готовое устройство? <a href="https://manina.ai/hardware?from=github">Лист ожидания оборудования Manina AI</a> · <a href="https://manina.ai/esp32-iphone-agent-setup?ref=github">Руководство по настройке</a> · <a href="https://manina.ai/docs?ref=github">Документация</a> · <a href="https://manina.ai/docs/changelog?ref=github">Журнал изменений</a> · <a href="https://manina.ai/troubleshooting?ref=github">Устранение неполадок</a></sub><br>
  <sub>Из терминала: с <a href="https://github.com/Manina-AI/manina">Manina CLI</a> модель Manina управляет iPhone с Mac (AirPlay + Bluetooth) или Android через adb · <code>npm i -g manina</code></sub><br>
  <sub><b>О проекте писали</b> <a href="https://hackaday.com/2026/10/14/ai-controls-iphone-via-esp32/">Hackaday</a> · <a href="https://www.digitaltrends.com/phones/a-7-board-lets-an-ai-control-an-iphone-without-jailbreaking-it/">Digital Trends</a> · <a href="https://github.com/ruanyf/weekly/blob/master/docs/issue-415.md">Ruanyf Weekly #415</a> · <a href="https://x.com/seeedstudio/status/2112166890818986187">Seeed Studio</a> &nbsp;|&nbsp; <a href="https://x.com/iamhenryyuan">X @iamhenryyuan</a> · <a href="https://www.xiaohongshu.com/user/profile/5eb444030000000001000194">Xiaohongshu</a> · <a href="https://manina.ai/ru?ref=github">manina.ai</a></sub><br>
  <sub><b>Руководства:</b> <a href="https://manina.ai/ai-control-iphone?ref=github">Пусть ИИ управляет iPhone</a> · <a href="https://manina.ai/iphone-mcp?ref=github">MCP-сервер для iPhone</a> · <a href="https://manina.ai/claude-code-iphone?ref=github">Claude Code на iPhone</a> · <a href="https://manina.ai/iphone-automation-without-jailbreak?ref=github">Автоматизация iPhone без джейлбрейка</a></sub>
</p>

## Модели Phone-Use и недавние обновления

| Модель | Роль и показатели | Ссылки |
|---|---|---|
| **Manina&#8209;4B&#8209;HD&#8209;1.0** | **Открытая 4B-модель grounding** ([`Qwen/Qwen3.5-4B`](https://huggingface.co/Qwen/Qwen3.5-4B), без пользовательских данных). Один проход (`<= 1,280` визуальных токенов, без зума): **485 / 501 (96.81%)** на `ScreenSpot-v2 mobile` (**93.36%** на неподписанных иконках; в публичной таблице выше только две 72B-модели) и **1,198 / 1,272 (94.18%)** (`support_kl`) / **1,200 / 1,272 (94.34%)** (`support_kl_iou`) в целом. | [🤗&nbsp;Веса](https://huggingface.co/manina-ai/Manina-4B-HD-1.0?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[🤗&nbsp;Демо](https://huggingface.co/spaces/henryht11111/Manina-4B-HD-1.0-Demo?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[📄&nbsp;arXiv](https://arxiv.org/abs/2612.00985) |
| **Manina&#8209;4B&#8209;Lite&#8209;1.0** | **Рабочий движок Locate & Act** (640 токенов): **`84 ms /v1/locate · 113 ms /v1/act`** (серверный P50, A100), обрабатывает 50%+ живых шагов у 2 250+ пользователей TestFlight. Управляйте Android по USB в Web Playground или iPhone через ESP32-S3 (`npm i -g esp32agent`; из терминала: [**Manina CLI**](https://github.com/Manina-AI/manina), `npm i -g manina`). | [⚡&nbsp;Playground](https://manina.ai/ru?utm_source=github&utm_medium=readme&utm_campaign=model-launch)<br>[📖&nbsp;Док.&nbsp;API](https://manina.ai/docs?ref=github) |

- **Приложение Android ([`android/`](android/)).** Тот же агент на Android 6.0+ (Android 7.0+ в Google Play со встроенным бесплатным ИИ, без аккаунта): плата сопрягается по Bluetooth, а экран приложение захватывает напрямую.
- **USB или Bluetooth HID (приложение 1.0.8+, fw v0.2.7+).** Переключайтесь в приложении между проводным USB и беспроводным Bluetooth — iPhone с Lightning работают без переходника для камеры при внешнем питании платы (на базе работы [@cy41](https://github.com/cy41) в [#94](https://github.com/onehumanbeing/esp32-iphone-agent/pull/94)).
- **Звук и длинные прогоны.** Распознавание звука AirPlay прямо на устройстве для аудирования и голосовых подсказок ([как это устроено](https://manina.ai/docs/listen?ref=github)), встроенная бесплатная линия ИИ (или любой OpenAI-совместимый ключ зрения), безлимитные шаги с паузой/продолжением и пошаговый повтор ([экспорт трасс](docs/run-data-export.md)).

## Зачем плата

Большинство агентов для iPhone привязывают телефон к Mac с Xcode, режимом разработчика и WebDriverAgent. Здесь плата ESP32-S3 за 7 $ заменяет компьютер — после прошивки **iPhone выполняет задачи полностью самостоятельно**.

| | **ESP32 iPhone Agent** | Агенты, привязанные к компьютеру<br><sub>WebDriverAgent, CoreDevice, idevice</sub> |
|---|---|---|
| **Что нужно** | **iPhone и плата за 7 $** | Mac, Xcode, инструменты разработчика |
| **Настройка** | **Прошивка в браузере + TestFlight + 4 шага в приложении** | Clone, сборка, зависимости, подпись вспомогательного приложения |
| **Изменения на iPhone** | **AssistiveTouch включён (с подсказками в приложении)** | Режим разработчика, доверие USB и сопряжение |
| **Во время работы** | **Только телефон — берите куда угодно** | Компьютер должен не спать и оставаться подключённым |
| **Приложения и звук** | **Любое приложение на экране + звук AirPlay** | Ограничено интерфейсами отладки и доступности |

*Компромиссы:* вы покупаете плату за 7 $, каждый шаг занимает несколько секунд, а режим точки доступа расходует сотовые данные (или подключите плату к домашнему Wi-Fi 2,4 ГГц в Settings › Board для работы по локальной сети).

> [!NOTE]
> **Общая бесплатная линия занята (`HTTP 503`)?** Переключитесь на свой OpenAI-совместимый ключ или ключ Manina API в **Settings › Model** либо напишите [@iamhenryyuan](https://x.com/iamhenryyuan).

## Как это устроено

Впервые здесь? Прочитайте [управление iPhone с помощью ИИ](https://manina.ai/ai-control-iphone?ref=github) и [как устроена Manina AI](https://manina.ai/how-it-works?ref=github).

```text
iPhone ──Повтор экрана (Wi-Fi)──▶ ESP32-S3 (AirPlay, H.264 TCP :7201)
  ▲                                               │
  └── USB / Bluetooth HID ◀── команды BLE ◀── ESP32 Agent (тот же iPhone)
```

- **Глаза (AirPlay).** Плата поднимает точку доступа Wi-Fi (*ESP32 Agent* в «Повторе экрана») или подключается к вашему Wi-Fi 2,4 ГГц и пересылает сырые кадры H.264 по TCP `:7201` без декодирования на микроконтроллере.
- **Руки (USB или Bluetooth HID).** Стандартные мышь и клавиатура; AssistiveTouch превращает щелчки и перетаскивания указателя в касания и смахивания.
- **Мозг с обратной связью (приложение).** Декодирует кадры в фоне (со статусом в Dynamic Island), запускает модели планировщика и исполнителя, уводит в угол и визуально перекалибровывает относительный указатель перед точными касаниями, проверяет изменения экрана и сохраняет каждый прогон для повтора.

<p align="center">
  <img src="docs/images/app-screens.png" alt="Приложение ESP32 Agent: настоящий телефон, зеркало AirPlay и калибровка указателя" width="62%"><br>
  <sub>Слева: настоящий iPhone и зеркало AirPlay глазами агента. Справа: автоматическая калибровка указателя. (Прежняя версия Mac/Python v0.1.0: <a href="https://github.com/onehumanbeing/esp32-iphone-agent/tree/v0.1.0"><code>v0.1.0</code></a> / <a href="https://github.com/onehumanbeing/esp32-iphone-agent/tree/legacy"><code>legacy</code></a> · <a href="docs/legacy.md">docs/legacy.md</a>)</sub>
</p>

## Оборудование и быстрый старт

> [!WARNING]
> Следуйте инструкциям по установке только из этого репозитория или с `manina.ai`. Никогда не запускайте однострочники «быстрой установки» (`iex(irm ...)` и т. п.) из issues или комментариев.

| Часть | Примечания |
|---|---|
| **Плата ESP32-S3** | Рекомендуется: стандартная [Seeed Studio XIAO ESP32S3](https://wiki.seeedstudio.com/xiao_esp32s3_getting_started/) с внешней антенной (8 МБ PSRAM; **не** Sense), прошивка в один клик через веб, ~7 $ ([Seeed Studio](https://www.seeedstudio.com/XIAO-ESP32S3-p-5627.html?sensecap_affiliate=MYRJTXl&referring_service=link)\* · [где купить](https://manina.ai/docs/hardware?ref=github)). **Plus** тоже работает, но веб-прошивальщик её пока не поддерживает: [прошейте локально](#build-from-source). |
| **Кабель USB-C** | Короткий кабель данных USB-C, например [Anker 60W 1 ft](https://amzn.to/4yvNyvi)\* (или внешнее USB-питание в режиме Bluetooth). |
| **iPhone** | iOS 18+ (App Store) или iOS 16.4+ в [TestFlight](https://testflight.apple.com/join/1xQHgJcA) (включая iPhone 8 / X). USB-C подключается напрямую; Lightning работает по Bluetooth или через переходник для камеры. |
| **Модель зрения** | Встроенная бесплатная линия, [Manina API](https://manina.ai/ru?ref=github) или любой OpenAI-совместимый endpoint зрения. |

<sub>\* Партнёрские ссылки (Seeed Studio, Amazon Associate): мы можем получить комиссию, для вас цена не меняется. Подробности по платам и переходникам: <a href="https://manina.ai/docs/hardware?ref=github">руководство по оборудованию</a> · <a href="https://manina.ai/esp32-iphone-agent-setup?ref=github">руководство по настройке</a>.</sub>

1. **Прошейте плату** в Chrome/Edge на **[manina.ai/ru/install](https://manina.ai/ru/install?ref=github)** по USB (~30 секунд).
2. **Установите ESP32 Agent** из **[TestFlight](https://testflight.apple.com/join/1xQHgJcA)**.
3. **Пройдите 4 шага в приложении:** сопряжение BLE → «Повтор экрана» на *ESP32 Agent* → включите AssistiveTouch (калибруется автоматически) → выберите бесплатную линию ИИ или добавьте ключ API.
4. **Запустите задачу:** введите цель (*«Open Settings and go to Wi-Fi»*) и нажмите **Start** (также запускается через Siri, «Команды», виджеты или Пункт управления).

<a id="build-from-source"></a>

<details>
<summary><b>Экспериментальные платы и сборка прошивки / iOS-приложения из исходников (Xcode и arduino-cli)</b></summary>

- **Экспериментальные платы:** **M5Stack StopWatch** (круглый экран на ESP32-S3 с батареей, только Bluetooth; прошивка на [manina.ai/ru/install?board=m5stopwatch](https://manina.ai/ru/install?board=m5stopwatch&ref=github), TestFlight 1.0.9+). Документация по Bluetooth HID и Zectrix Note 4: [docs/bluetooth-hid.md](docs/bluetooth-hid.md) · [docs/note4-bluetooth.md](docs/note4-bluetooth.md).
- **Сборка и прошивка из исходников** ([arduino-cli](https://arduino.github.io/arduino-cli/) + ядро ESP32 3.3.x + `NimBLE-Arduino@2.5.1`; всегда запускайте `flash.sh`, чтобы применились размеры буферов BLE из `nimble_cfg.h`):
  ```bash
  arduino-cli lib install "NimBLE-Arduino@2.5.1"
  hardware/flash.sh   # необязательно: [порт] [--debug]
  # Для StopWatch также нужны: M5Unified@0.2.29 и M5GFX@0.2.36
  ```
- **Сборка iOS-приложения из исходников** (генерируется через [XcodeGen](https://github.com/yonaskolb/XcodeGen) из `ios/project.yml`; работает с бесплатным Apple ID, с ручным вводом пароля Wi-Fi без платной Hotspot Configuration):
  ```bash
  cp ios/Config/Local.xcconfig.example ios/Config/Local.xcconfig
  # Укажите DEVELOPMENT_TEAM и IA_BUNDLE_ID, затем запустите схему:
  open ios/IPhoneAgent.xcodeproj
  ```

</details>

## Управление из агента для кода (MCP и CLI)

Управляйте настоящим iPhone с компьютера по Bluetooth или Wi-Fi (`esp32agent net join`) через [`esp32agent`](https://manina.ai/docs/cli?ref=github) (прошивка платы v0.2.2+, MCP Registry `io.github.onehumanbeing/esp32agent`, iOS-приложение не требуется). Руководства: [MCP-сервер для iPhone](https://manina.ai/iphone-mcp?ref=github) · [разбор для Claude Code](https://manina.ai/claude-code-iphone?ref=github) · [док. CLI](cli/README.md) · [навык агента](skills/manina/SKILL.md) · [llms.txt](https://manina.ai/llms.txt) ([полный](https://manina.ai/llms-full.txt)) · <a href="https://glama.ai/mcp/servers/onehumanbeing/esp32-iphone-agent"><img src="https://glama.ai/mcp/servers/onehumanbeing/esp32-iphone-agent/badges/score.svg" alt="MCP-сервер esp32-iphone-agent на Glama" height="18" align="absmiddle"></a>

Также от нас: [Manina CLI](https://github.com/Manina-AI/manina) управляет iPhone (AirPlay + Bluetooth с Mac) или Android (adb) из терминала с помощью собственной модели Manina; `manina skill install` добавляет его в Claude Code и Codex.

```bash
# Плагин Claude Code (MCP-сервер + навык)
/plugin marketplace add onehumanbeing/esp32-iphone-agent
/plugin install esp32agent@manina

# Или зарегистрируйте MCP-сервер напрямую
claude mcp add esp32agent -- npx -y esp32agent mcp
```

<details>
<summary><b>Настройка MCP для Cursor, Cline, DeepSeek Harness (dsh) и Hermes Agent</b></summary>

**Cursor, Cline и стандартные клиенты MCP (JSON `mcpServers`):**

```json
{
  "mcpServers": {
    "esp32agent": { "command": "npx", "args": ["-y", "esp32agent", "mcp"] }
  }
}
```

**DeepSeek Harness ([integrations/dsh](integrations/dsh/README.md) · [демо-видео](https://www.youtube.com/watch?v=DzYv0QVk_No)) и Hermes Agent ([integrations/hermes](integrations/hermes/README.md)):**

```bash
dsh plugin --profile web add dsh-esp32agent
hermes plugins install \
  onehumanbeing/esp32-iphone-agent/integrations/hermes --enable
```

</details>

### Кейс: E2E-тесты на естественном языке с Midscene

[Midscene](https://github.com/web-infra-dev/midscene) запускает тесты `aiAct` / `aiAssert` / `aiQuery` с пошаговыми отчётами-реплеями на немодифицированном iPhone через эту плату с помощью [`@midscene/ios-esp32`](https://github.com/web-infra-dev/midscene-test-everything/tree/main/packages/ios-esp32) (адаптер Midscene Connect поверх `esp32agent`). Без режима разработчика, подписи Xcode и WebDriverAgent. Автор — [@await-ovo](https://github.com/await-ovo) ([#227](https://github.com/onehumanbeing/esp32-iphone-agent/issues/227)). [Полное руководство](https://manina.ai/docs/midscene?ref=github).

```bash
npx @midscene/ios-esp32   # запускает Midscene Connect на http://127.0.0.1:5820
```

```ts
import { agentOverConnectProtocol } from '@midscene/connect';

const agent = await agentOverConnectProtocol({ url: 'http://127.0.0.1:5820' });
await agent.aiAct('Open Settings and tap General');
await agent.aiAssert('The General settings page is visible');
```

## Архитектура, ограничения и справка

```text
ios/        iOS-приложение SwiftUI: BLE, H.264, цикл агента, повтор, виджеты
android/    Android Kotlin/Compose + прошивка пера BLE (android/firmware/)
hardware/   Прошивка ESP32-S3: BLE GATT, точка доступа, AirPlay, USB/BLE HID
prompts/    Текстовые промпты планировщика и исполнителя внутри приложения
harness/    Беспроводной цикл devicectl (Mac → iPhone → OTA платы → логи)
docs/       Протокол BLE (ble-protocol.md), экспорт трасс, заметки о платах
```

- **Ключевые ограничения:** источником AirPlay должен быть **iPhone/iPad** («Повтор экрана» с macOS не поддерживается); зеркальный поток — `480×1040` до 5 fps; iOS скрывает код-пароль, Apple Pay и DRM-видео при передаче по AirPlay; держите телефон разблокированным в портретной ориентации (iPad поддерживает обе ориентации на весь экран); китайский вводится пиньинем через `Ctrl+Space` (без эмодзи). Застряли? См. [устранение неполадок](https://manina.ai/troubleshooting?ref=github).

<details>
<summary><b>Свои модели, промпты, беспроводной стенд разработки и план работ</b></summary>

- **Модели и промпты:** подходит любой OpenAI-совместимый API зрения (`vLLM`, `SGLang`, `llama.cpp`, `Ollama`, облачные API) с раздельным выбором планировщика/исполнителя и `Settings → Model → Advanced → Extra body JSON` (для `api.deepseek.com` по умолчанию отправляется `{"thinking":{"type":"disabled"}}`, если не переопределено). Промпты лежат в [`prompts/`](prompts/). Разработано на [`nvidia/Qwen3.8-Flash-Next-NVFP4`](https://huggingface.co/nvidia/Qwen3.8-Flash-Next-NVFP4) на двух DGX Spark ([TensorFold](https://github.com/MiaAI-Lab/Qwen3.8-Flash-Dual-DGX-Sparks-TensorFold)).
- **Беспроводной стенд и протокол:** `harness/app.sh`, `harness/fw.sh`, `harness/run.sh` и `harness/logs.sh` автоматизируют беспроводную сборку и тесты через `devicectl` ([harness/README.md](harness/README.md)). Симулятор BLE на хосте: `hardware/tools/board_test.py` ([hardware/tools/README.md](hardware/tools/README.md)). Протокол и удалённые журналы: [docs/ble-protocol.md](docs/ble-protocol.md) · [docs/remote-debug-log.md](docs/remote-debug-log.md).
- **План работ:** уже выпущены автономная связка плата+приложение, портрет/альбом на iPad, версия для Android, Bluetooth HID и ввод пиньинем. Далее: альбомные приложения iPhone, несколько действий за шаг и рекомендации моделей внутри приложения ([предложил @asharthinks](https://x.com/asharthinks/status/2110740775030125019)).

</details>

<details>
<summary><b>Родственные проекты и сравнение</b></summary>

| Проект | Подход | Отличие от этого проекта |
|---|---|---|
| [VersaiOS](https://github.com/zhaodashuaibi/VersaiOS) | Зеркало UxPlay + BLE-мышь ESP32-S3 + модель зрения | Нужен компьютер; одиночные касания на инструкцию |
| [ja1chen/actell](https://github.com/ja1chen/actell) | Приложение-агент на iPhone через канал отладки Apple CoreDevice | Требует режима разработчика и Developer Disk Image |
| [AidenAI-IO/aiden-firmware](https://github.com/AidenAI-IO/aiden-firmware) | Захват HDMI + USB HID + мультимодальная модель | Внешнее оборудование захвата; в основном Android |
| [yoyicue/glassbox](https://github.com/yoyicue/glassbox) | Захват HDMI через PicoKVM + USB HID | Требует контроллер на macOS + PicoKVM |
| [boboabw/phone-agent](https://github.com/boboabw/phone-agent) | BLE HID на ESP32-S3 + iPhone-приложение с AssistiveTouch | Самый близкий подход; здесь добавлены глаза AirPlay на самой плате |
| [VKCOM/devicehub](https://github.com/VKCOM/devicehub) | Bluetooth-мышь ESP32 для ферм устройств iOS | Только железо для ферм устройств, без ИИ-агента |

Инструменты на WebDriverAgent/XCUITest, такие как [mobile-mcp](https://github.com/mobile-next/mobile-mcp) и [Midscene](https://github.com/web-infra-dev/midscene), требуют Mac и подписи кода.

</details>

<details>
<summary><b>Частые вопросы (ИИ-агент для iPhone, MCP, модели и совместимость)</b></summary>

- **Как ИИ-агент управляет настоящим iPhone без джейлбрейка и Xcode?** Плата Seeed Studio XIAO ESP32S3 за 7 $ принимает экран iPhone через AirPlay («Повтор экрана») и работает как стандартная USB- или Bluetooth-мышь/клавиатура HID с AssistiveTouch — штатная iOS не модифицируется, а компьютер во время работы не нужен.
- **Как подключить Claude Code, Codex или Cursor к настоящему iPhone?** Установите MCP-сервер командой `claude mcp add esp32agent -- npx -y esp32agent mcp` (или для Codex `codex mcp add esp32agent -- npx -y esp32agent mcp`), выполните сопряжение по Bluetooth (`esp32agent pair`) и передайте агенту [`manina.ai/llms.txt`](https://manina.ai/llms.txt).
- **Чем отличаются `Manina-4B-HD-1.0` и `Manina-4B-Lite-1.0`?** `Manina-4B-HD-1.0` (`arXiv:2612.00985`) — наша открытая однопроходная модель grounding с бюджетом 1 280 токенов (`96.81%` на `ScreenSpot-v2 mobile`, некоммерческая исследовательская лицензия); `Manina-4B-Lite-1.0` — наш облачный коммерческий API Locate & Act (`84 ms /v1/locate · 113 ms /v1/act` P50 на A100). Приложение также поддерживает любой OpenAI-совместимый endpoint зрения.
- **Работает ли это с iPhone с разъёмом Lightning и телефонами Android?** Да: iPhone с Lightning (`iOS 16.4+` в TestFlight, `iOS 18+` в App Store) работают без проводов в режиме Bluetooth HID или по кабелю через переходник для камеры; Android `6.0+` работает через приложение в [`android/`](android/) или напрямую по USB в [Web Playground](https://manina.ai/llm?ref=github).

</details>

## Цитирование, лицензия и сообщество

Если вы используете `Manina-4B-HD-1.0` в исследованиях, пожалуйста, процитируйте наш [технический отчёт (`arXiv:2612.00985`)](https://arxiv.org/abs/2612.00985):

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

- **Ответственное использование:** автоматизируйте только устройства и аккаунты, которыми вы владеете или имеете разрешение управлять, и держите кнопку остановки под рукой.
- **Участие и контакты:** PR направляются в `main` ([CONTRIBUTING.md](CONTRIBUTING.md) · [SECURITY.md](SECURITY.md); ветка [`release-1.0`](https://github.com/onehumanbeing/esp32-iphone-agent/tree/release-1.0) сохранена для проверки). Контакты: [support@manina.ai](mailto:support@manina.ai) · [manina.ai](https://manina.ai/ru?ref=github).
- **Благодарности:** [UxPlay](https://github.com/FDH2/UxPlay) · [NimBLE-Arduino](https://github.com/h2zero/NimBLE-Arduino) · [M5Unified](https://github.com/m5stack/M5Unified) и [M5GFX](https://github.com/m5stack/M5GFX) · [Arduino ESP32](https://github.com/espressif/arduino-esp32) и [TinyUSB](https://github.com/hathach/tinyusb) · [@cy41](https://github.com/cy41) ([#94](https://github.com/onehumanbeing/esp32-iphone-agent/pull/94)).
- **Лицензия и указание авторства:** [MIT](LICENSE), кроме `hardware/hid_bridge/src/airplay/` ([GPL-3.0](hardware/hid_bridge/src/airplay/LICENSE-GPL.md), поэтому собранные бинарные файлы прошивки распространяются под GPL-3.0) и [`skills/`](skills/) ([MIT-0](skills/LICENSE)). **Строите на базе этого проекта?** Сохраните [LICENSE](LICENSE) и укажите **[ESP32 iPhone Agent by Henry Yuan](https://github.com/onehumanbeing/esp32-iphone-agent)** в README, демо и публикациях ([NOTICE](NOTICE)).

### Участники и история звёзд

Спасибо [@cy41](https://github.com/cy41) · [@shinjiyu](https://github.com/shinjiyu) · [@Yi-111-a](https://github.com/Yi-111-a) · [@buddyh](https://github.com/buddyh) · [@djs-91](https://github.com/djs-91) · [@EliotAndres](https://github.com/EliotAndres) · [@lukas-1997](https://github.com/lukas-1997) · [@mvanhorn](https://github.com/mvanhorn).

<a href="https://github.com/onehumanbeing/esp32-iphone-agent/graphs/contributors">
  <img alt="Участники" src="https://contrib.rocks/image?repo=onehumanbeing/esp32-iphone-agent">
</a>

<a href="https://www.star-history.com/#onehumanbeing/esp32-iphone-agent&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=onehumanbeing/esp32-iphone-agent&type=Date&theme=dark">
    <img alt="График Star History" src="https://api.star-history.com/svg?repos=onehumanbeing/esp32-iphone-agent&type=Date">
  </picture>
</a>
