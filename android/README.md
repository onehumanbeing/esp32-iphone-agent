<h1 align="center">Manina AI for Android</h1>

<p align="center"><b>English</b> · <a href="README.zh-CN.md">中文</a></p>

<p align="center">
  <b>Tell Manina what to do. A small board taps and types on this Android phone for you.</b><br>
  The Android version of <a href="../README.md">ESP32 iPhone Agent</a>: the phone being operated runs the app.<br>
  This folder has both halves: the app (<code>app/</code>) and the board's Android firmware (<code>firmware/</code>).
</p>

<p align="center"><img src="docs/cover.png" alt="Manina AI for Android" width="640"></p>

<p align="center">
  <a href="https://play.google.com/store/apps/details?id=ai.manina.agent"><img src="https://img.shields.io/badge/Google%20Play-Manina%20AI-111111?style=for-the-badge&logo=googleplay&logoColor=white" alt="Get it on Google Play"></a>
  <a href="https://github.com/onehumanbeing/esp32-iphone-agent/releases/download/android-app-0.2.19/manina-ai-android-0.2.19-oss.apk"><img src="https://img.shields.io/badge/Download%20APK-0.2.19-111111?style=for-the-badge&logo=android&logoColor=white" alt="Download APK"></a><br>
  <sub>Google Play build (Android 7.0+): built-in Manina AI Free, no key needed. Open-source APK (Android 6.0+): bring your own model provider's key (Settings › Model).</sub>
</p>

<p align="center">
  If the Android version is useful to you, a <a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers">⭐ on the repository helps a lot</a>: it is how more people find it.
  &nbsp;<a href="https://github.com/onehumanbeing/esp32-iphone-agent/stargazers"><img src="https://img.shields.io/github/stars/onehumanbeing/esp32-iphone-agent?style=flat-square&color=111111&logo=github" alt="GitHub stars"></a>
</p>

> Ported from the iOS app almost in one shot by an AI coding agent, then tested on real phones. Found a bug? Open an
> issue with the run's trace (Runs › a run › ⋯ › Export trace) and we'll look. Live on [Google Play](https://play.google.com/store/apps/details?id=ai.manina.agent).

## What it is

You type a task ("Turn on Wi-Fi", "打开微信给张三发你好"). The app looks at the screen, asks Manina's model for the
next step, and the board does it, until the task is done or needs you.

| Part | How |
| --- | --- |
| Eyes | Android screen capture (MediaProjection), asked for every task, only while the task runs |
| Brain | A planner writes the steps, a model picks each action from the screen. Play build: Manina AI Free (Manina's planner and act model, the same route as iOS); `oss` build: your own model provider |
| Hand | The ESP32 board, paired with the phone as a Bluetooth touch pen, mouse and keyboard; the app sends it commands over BLE |

No Accessibility service, no adb, no root. Input comes from a real accessory, like a Bluetooth mouse.

**No board?** "Try without a board" runs the same loop, but shows each step ("Tap: Settings") in the app and in a
notification; you do it and tap Next. Nothing is tapped for you.

## What you need

- An Android phone, Android 6.0 or newer (the Play build needs Android 7.0).
- An ESP32-S3 board (standard 8 MB, or a 16 MB / OPI PSRAM module such as ESP32-S3-WROOM N16R8 with `--flash-16m`) flashed with the Android firmware: `firmware/build.sh <port>` (see [Firmware](#firmware)).
- Google Play build: nothing else. Manina AI Free runs without an account (the phone is checked with Play Integrity).
- `oss` build (this repository): your own model provider's key (Settings › Model), any OpenAI-compatible endpoint with image input.

## Tested phones

Real phones with a real board, end to end (pair, then run tasks):

| Android | Phone | App | Checked |
| --- | --- | --- | --- |
| 6.0.1 | Xiaomi Mi Note (MIUI 9) | 0.2.4 | Pairing (in Bluetooth settings), Settings and Calculator tasks, firmware update, CLI |
| 11 | Redmi Note 11 5G (MIUI 12.5, no Google services) | 0.2.5 | Pairing in the app, Calculator 12+34 (8 steps), Settings search with Chinese typing |
| 12 | Redmi Note 11 5G (MIUI 13) | 0.2.6 | Pairing in the app, then 15 different tasks, 14 passed: Calculator, Android version and storage in Settings, dark mode, a timer and an alarm (Clock), Calendar, a note in Chinese, a browser search, Weather, Files, Gallery, an app store search. Not yet: dragging the brightness slider |
| 13 | Redmi Note 11 5G (HyperOS 1.0) | 0.2.7 | Pairing in the app from scratch (~25 s), then 15 different tasks, 14 passed: Calculator (five sums), Android version and storage in Settings, dark mode, a timer and an alarm, Calendar, a note in Chinese, a browser search, Weather, Files, an app store search, tasks in dark mode, the notification prompt. Gallery was empty, so "the latest photo" had no answer |

## Quick start

1. Install **Manina AI** from **[Google Play](https://play.google.com/store/apps/details?id=ai.manina.agent)** (Android 7.0+, no key needed), or [download the open-source APK](https://github.com/onehumanbeing/esp32-iphone-agent/releases/download/android-app-0.2.19/manina-ai-android-0.2.19-oss.apk) (Android 6.0+, allow installing from your browser when Android asks), or build it yourself (see [Build](#build)).
2. Open it and read the disclosure: tap **Agree and continue**.
3. **Settings › Model**: pick a provider and paste its key (the Play build needs none).
4. **Settings › Board › Pair a board**: turn the board on near the phone, pick it in Android's list and confirm.
   The app checks that Android connected it as a pointer and keyboard.
   On phones where Android takes the board as a mouse (Android 6 kernels), tap **Calibrate pointer** once.
   More detail in [First launch](#first-launch-step-by-step).
5. Type a task, tap **Run**, confirm, and allow screen capture. Stop any time: **Stop** in the app or the notification.

## Accounts and models

The app needs a "brain" (a model that reads the screen and picks each step). Which one depends on the build:

| Build | Brain | Account |
| --- | --- | --- |
| Google Play | **Manina AI Free**: Manina's planner and Manina's own act model, a free daily allowance | None. The phone is checked once with Play Integrity, so no sign-up and no key |
| `oss` (this repo, the APK above) | **Your own provider**, in Settings › Model | None. Paste your provider's key |

Providers in Settings › Model: OpenAI, Google Gemini, Qwen (China / International), DeepSeek, OpenRouter (its free
vision models work, slowly: about 20 requests a minute, 50 a day, a run takes 20–40), NVIDIA, Nebius, H Company,
Zhipu GLM, or **Others** for any OpenAI-compatible `/chat/completions` endpoint that takes images. Pick a model from
the provider's list (vision models only) or type its id; Extra body JSON is sent with every request.

Signing in with a manina.ai account (and pasting a Manina key) is being finished for Android: it is hidden in the
Play build until then. Keys and tokens are stored encrypted with an Android Keystore key, on this phone only.

## First launch, step by step

1. **Welcome**: what the app does and what it sends where. **Agree and continue**, or **Not now** to look around first.
2. **Connect the board**: **Pair a board** (Android 8+: Android's own device picker; older: a short scan). Then two
   checks turn green: *paired*, and *connected as pointer and keyboard*. On a phone that takes the board as a mouse
   it also asks you to **calibrate** once (the board moves the cursor and the app watches where it lands).
   - Nothing found on Android 6/7? Pair "ESP32 Agent XXXX" in the phone's Bluetooth settings, then come back and pick
     it under **Choose a paired board**.
   - No board yet? **Try the demo** plays a sample task with screenshots. Nothing is tapped or sent.
   - **Later** skips any step; Home shows what's still missing.
3. **Model** (`oss`): Settings › Model, pick a provider and paste the key. The Play build is ready without this.
4. **Home** shows four chips: *Board*, *Screen capture*, *Pointer*, *Model*. A grey one is a step left; tap it to fix it.
5. **Xiaomi / Redmi / POCO**: MIUI blocks apps from opening other apps in the background. Tap the line on Home (or
   Settings › Apps › Manina AI › Other permissions) and turn on **Display pop-up windows while running in the background**,
   so Manina can open apps directly instead of looking for their icons.
6. **Keyboard** (optional): Settings › Keyboard › **Turn on in Android settings**, then switch on **Manina keyboard**.
   A task then types the exact text (any language, emoji) through it: Manina switches to it for that step, reads the
   field back and switches to your keyboard again. It is never used in password fields. Without it the board types
   letters, digits and common symbols. On MIUI it also needs the pop-up permission above.

## Everyday use

- **Agent** (Home): type a task or pick an example, **Start**. Before each task the app says what will be shared,
  then Android asks for screen capture. The card shows the plan and each step live. **Pause** / **Stop** here or in
  the notification. When the agent isn't sure, it asks: **Take over** (you do the step, then hand back) or
  **Skip this step**.
- **Without a board**: the same loop, but each step is shown ("Tap: Settings") in the app and the notification;
  you do it and tap Next.
- **Runs**: every run with its result. Open one to review each step with the frame the model saw,
  mark the result wrong, **Report** an AI output, or **⋯ › Export trace** for a bug report.
- **Record** (top right): show a task once by doing it yourself; it becomes an **Intent** you can run again with ▶.
  A finished run can be saved as an Intent too, and an Intent's saved steps improve when a run fixes them.
- **Files**: notes, saved results and logs the agent keeps, on this phone only. Share, import or export a folder.

## Safety settings (Settings › Runs)

- **Ask me first**: the agent stops and asks in a notification before a step that can't be undone (deleting for good,
  approving, calling, accepting terms) and before paying. Choose how wide: payments, sending, deleting / payments
  and what can't be undone / only what can't be undone.
- **Unattended**: a run keeps going when you don't answer; prompts wait two minutes, then skip or stop. A risky step
  is never approved on its own and a passcode is never typed.
- **Look ahead** (on by default): the next model request starts once the screen is nearly still; the gesture is
  checked against a fresh frame before it is sent. Also **Blur screens in reviews** and **Intents learn from runs**.

## Build

```bash
cd android
./gradlew assembleOssDebug          # debug APK for Android 6+ (app/build/outputs/apk/oss/debug/)
./gradlew testOssDebugUnitTest      # unit tests
./gradlew bundlePlayRelease         # signed Play bundle (app/build/outputs/bundle/playRelease/)
```

- JDK 17 or 21 (Android Studio's bundled JBR works: `export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`).
- Flavors: `play` (minSdk 24, Play's automatic protection needs it) and `oss` (minSdk 23, GitHub and sideloading).
  Same app id, `ai.manina.agent`; debug builds add `.debug`.
- Release signing reads `~/.android-manina/keystore.properties` (`storeFile`, `storePassword`, `keyAlias`,
  `keyPassword`), or the file named by `MANINA_ANDROID_KEYSTORE_PROPERTIES`. Without it the release is unsigned.

### Code map

| Path | What |
| --- | --- |
| `board/HidCommands.kt` | Every command string sent to the board (tap, swipe, keys, type, paste, reset) |
| `board/Pointer.kt` | Pen (absolute) or mouse (home + move, calibrated) and how the app picks one |
| `board/BoardLink.kt`, `BoardPicker.kt`, `Pairing.kt` | BLE GATT link, the companion picker / scan, bonding and the `hid` check |
| `run/RunLoop.kt`, `act/` | The run loop and `/act` parsing, ported from the Manina CLI |
| `run/Phone.kt` | The board phone and the no-board guide |
| `capture/` | Screen capture, 540-wide JPEG, change and black-frame checks |
| `api/` | Manina API, sign-in handoff (127.0.0.1 callback), keys, secrets in the Keystore, reports |
| `service/TaskService.kt` | The task's foreground service with Stop |
| `data/` | Run history (each step's frame, on this phone only) and saved intents |
| `ui/` | Compose screens modelled on the iOS app: Agent, Runs, step review, intents, setup, Settings |

## Harness (adb, for development)

```bash
export ANDROID_SERIAL=<serial from adb devices>
android/harness/build.sh                 # debug APK + unit tests (FLAVOR=oss|play)
android/harness/install.sh               # install it
android/harness/run.sh "Open Settings"   # start a task from the Mac (debug builds); --no-board for the guide
android/harness/shot.sh                  # screenshot into the task's trace folder
android/harness/logs.sh [-f]             # the app's log (tag Manina)
android/harness/signin.sh                # finish a sandbox sign-in over adb (debug)
android/harness/pull.sh                  # the app's own per-step frames + result.json
```

One folder per task: `android/harness/traces/<UTC stamp>-<task>/` with `task.json`, `shot-NN.png`, `logcat.txt`
and `app/` (`NN.jpg`, the frame sent at each step, and `result.json`). The disclosure, the task consent and Android's
screen-capture dialog still need taps on the phone (by hand or `adb shell input tap X Y`). Traces stay local
(`.gitignore`).

## Emulator tests with a simulated board

No board and no Android 10+ phone needed: instrumentation tests run real tasks on an emulator (a Google Play image,
API 35 here) with the app's own run loop, screen capture and model, while a **simulated board** (`SimBoard`, like
the CLI's `ESP32AGENT_SIM`) taps and types through UiAutomation. It lives only in the test APK
(`app/src/androidTest/.../sim/`); the app gets just the `board/Board.kt` interface, so the shipped APK still has no
way to put input into other apps.

```bash
ANDROID_SERIAL=emulator-5580 android/tools/simtest.sh [play|oss] [SimRunTest#calculatorSum]
```

- Tests: first-run setup with the permission dialogs, demo mode, "Open Settings, then Network & internet", and
  12+34 on a calculator (the test APK brings `SimCalculator`: Play images ship none). Each starts from a fresh
  install's data; the tests accept Android's screen-capture dialog (entire screen on 14+).
- Real runs sign in with the harness's sandbox session (`MANINA_SIM_SESSION` or
  `~/.config/manina-harness/session.json`), pushed to the device only for the run; without it they are skipped.
- Screenshots of each screen for UI review: `android/build/simtest/<serial>/shots/`; results next to them.

## Firmware

`firmware/` is the board's firmware for Android, its own copy of the iPhone firmware ([hardware/](../hardware)): BLE
HID with a pen at absolute positions (Android taps where it points, no cursor or calibration on Linux 4.x+ kernels)
plus a relative mouse for older phones, and the same keyboard. The app updates it over Wi-Fi later.

```bash
cd android/firmware
./build.sh                                  # build only (default 8 MB board), into build/
./build.sh /dev/cu.usbmodemXXX              # build and flash the board on that port; always name the port
./build.sh --flash-16m /dev/cu.usbmodemXXX  # 16 MB flash / 8 MB OPI PSRAM boards (e.g. ESP32-S3-WROOM N16R8)
```

For dual-USB-C N16R8 boards, use the native `USB` (OTG) port rather than `UART`; if automatic reset does not enter the bootloader, hold `BOOT` and tap `RST` first.

Protocol details: [docs/bluetooth-hid.md](../docs/bluetooth-hid.md#android-target).

## Privacy

- The screen is captured only while a task you started runs, after Android's consent for that task.
- Screenshots and your task go to Manina's model servers to decide each step. See the
  [privacy policy](https://manina.ai/privacy?ref=github).
- Protected screens (black in capture) stop the task and hand back to you. The app never works around them.
- Nothing runs in the background, at boot or on a schedule. Sign-in tokens and keys are encrypted with an Android
  Keystore key. Delete your account at [manina.ai/delete-account](https://manina.ai/delete-account?ref=github).

## Google Play notes

- No AccessibilityService, no `QUERY_ALL_PACKAGES`, no overlays, no install, battery-optimization or boot
  permissions, no ads ID. Apps are opened through launcher intents visible via a `<queries>` block.
- Foreground service types `mediaProjection` and `connectedDevice`, only during a task, with Stop in the notification.
- First-launch disclosure with an explicit Agree, plus a consent before each capture request.
- Every AI output has an in-app Report.

## Like it?

A [⭐ on GitHub](https://github.com/onehumanbeing/esp32-iphone-agent/stargazers) is the easiest way to help: it keeps the project going and helps other Android users find it.
Bugs and ideas: [open an issue](https://github.com/onehumanbeing/esp32-iphone-agent/issues).

## License

MIT, Copyright (c) 2026 Henry Yuan. See [LICENSE](../LICENSE) and [NOTICE](../NOTICE).

Based on [ESP32 iPhone Agent](https://github.com/onehumanbeing/esp32-iphone-agent) by Henry Yuan. Public demos,
videos and posts of derived work should credit the project too.
