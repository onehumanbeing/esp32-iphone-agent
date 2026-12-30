---
name: manina-android-agent-check
description: Check whether a Manina Android app or Android automation path exists for the esp32-iphone-agent project, and decide when ESP32 is required. Use when the user asks about Android app availability, pairing status, or whether ESP32 is needed.
license: MIT-0
metadata:
  openclaw:
    requires: []
---

# Manina Android agent check

Use when evaluating Android support for this project.

## Decision summary

- The classic Manina flow is iPhone-first: ESP32 board plus iOS app plus AirPlay screen mirroring.
- On Android, ADB gives a direct host-controlled path. ESP32 is useful as a BLE HID input device but not required for ADB-based execution.
- If the goal is unattended automation on Android, prefer ADB Keyboard plus ADB commands. Keep ESP32 as a HID fallback or for keyboard/mouse injection where ADB is unavailable.
- Do not claim an Android Manina app is installed unless verified on device or from a release artifact.

## Practical check

```bash
adb devices -l
adb -s "$SERIAL" shell pm list packages | grep -iE 'manina|esp32|agent' || true
```

If you need to install an APK from a project release, verify the APK source and signature before installation.

## Risk notes

- Public posts and external messaging can trigger platform risk controls. Automate slowly and avoid bursts.
- Do not store model keys, account tokens, cookies or credentials in skills, scripts or memory.
- If a Manina Android app requires paid account login, stop before payment or subscription confirmation and ask the user.
