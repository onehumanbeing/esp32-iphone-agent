---
name: android-adb-device-control
description: Control a connected Android phone through ADB with serial selection, screenshot verification, ADB Keyboard Chinese text injection, and safe recovery. Use when asked to drive an Android device, open apps, tap/swipe, type text, or capture screenshots via adb.
license: MIT-0
metadata:
  openclaw:
    requires:
      bins: [adb, base64, python3]
---

# Android ADB Device Control

Use this skill when a real Android phone is connected over USB and needs to be driven from the host.

## Core rules

1. Always choose an explicit device serial. Do not rely on a single implicit `adb` target.
2. Treat screenshots as the source of truth. Android UI automation dumps are unreliable in WeChat and other custom-drawn UIs.
3. Use stable coordinates only after checking a current screenshot. If screen size changes, re-derive coordinates.
4. Never run two complete automation flows against the same serial at the same time. Use `scripts/phone-control/device-lock.sh`.
5. Stop on login, captcha, password, payment, security settings, permanent deletion, or unclear confirmation dialogs.

## Device discovery

```bash
adb devices -l
```

If offline:

```bash
adb kill-server
adb start-server
adb devices -l
```

Known test device during development:

- serial: `fcf22c97`
- resolution: `1080x2376`
- model: `PDEM10`

Do not hardcode it for general use. Read it from `ANDROID_SERIAL` or `adb devices`.

## Common commands

```bash
adb -s "$SERIAL" shell monkey -p com.tencent.mm -c android.intent.category.LAUNCHER 1
adb -s "$SERIAL" shell input tap X Y
adb -s "$SERIAL" shell input swipe X1 Y1 X2 Y2 DURATION_MS
adb -s "$SERIAL" shell input keyevent KEYCODE_BACK
adb -s "$SERIAL" exec-out screencap -p > shot.png
```

Long press can be expressed as a swipe with identical start/end coordinates:

```bash
adb -s "$SERIAL" shell input swipe X Y X Y 1200
```

## ADB Keyboard setup

ADB Keyboard can be installed via APK. On OPPO/ColorOS, these system paths fail because of `WRITE_SECURE_SETTINGS`:

```bash
adb shell ime set ...
adb shell settings put secure ...
adb shell pm enable ...
```

Use the phone Settings UI instead:

```bash
adb -s "$SERIAL" shell am start -a android.settings.INPUT_METHOD_SETTINGS
```

Then enable ADB Keyboard and confirm any security prompt. Select it under keyboard/input-method settings.

Verify:

```bash
adb -s "$SERIAL" shell settings get secure default_input_method
```

Expected:

```text
com.android.adbkeyboard/.AdbIME
```

## Chinese text injection

Single `--es msg` is not enough on the verified setup. Send both extras:

```bash
TEXT='要输入的中文'
B64=$(printf '%s' "$TEXT" | base64 | tr -d '\n')
adb -s "$SERIAL" shell am broadcast \
  -a ADB_INPUT_B64 \
  --es IME_MESSAGE_B64 "$B64" \
  --es msg "$B64"
```

Verify the text in a screenshot before submitting. Never assume the broadcast succeeded just because the command exited 0.

## Verification loop

1. Take a screenshot before acting.
2. Identify the current page, button positions, draft text, and dialogs.
3. Send one command or one small action chain.
4. Take another screenshot.
5. Continue only if the screen matches expectation.

## Safety

- Ask before anything that sends money, buys, posts publicly, calls, deletes, changes account security, or accepts terms.
- Stop on authentication prompts, one-time codes, password/PIN/Face ID requests.
- Do not read or copy private content beyond what the current task needs.
- Do not write credentials, cookies, tokens, or private messages into logs or long-term memory.

## Failure recovery

```bash
adb kill-server && adb start-server
adb devices -l
```

If the device is unauthorized, unlock it and accept the USB debugging prompt. If the wrong IME is active, do not type Chinese; reselect ADB Keyboard through Settings UI.
