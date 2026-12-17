---
name: phone-automation-safety
description: Safety rules for driving a real phone with ADB, BLE HID, Manina AI or any computer-use agent. Use before actions involving public posts, messages, payments, account security, private data, or unclear UI states.
license: MIT-0
metadata:
  openclaw:
    requires: []
---

# Phone Automation Safety

A phone is not just a UI. It contains accounts, money, contacts, private history and platform reputation. Treat every automation as a privileged action.

## Explicit authorization

Confirmed request is required for:

- public posts: Moments, X, Weibo, Facebook, LinkedIn, etc.
- messages: WeChat, SMS, email, DMs, group posts
- calls
- payment, transfer, order submission, subscription
- account changes: password, passcode, recovery, security settings
- permanent deletion
- accepting terms, granting sensitive permissions

A vague phrase like “发个朋友圈吧” is authorization only if it names the platform and the user asks you to do it, not to teach them steps.

## Hard stops

Stop immediately and hand control back when the screen shows:

- login, captcha, password, passcode, Face ID, fingerprint, OTP
- payment confirmation,Card CVV, bank verification
- privacy/permission prompt you did not expect
- “delete all”, factory reset, revoke device admin
- an unclear confirmation dialog
- any screen containing private content unrelated to the task

## Evidence and privacy

- Screenshots may contain personal information. Store them under `/tmp`, not in the repo, and do not attach unrelated screenshots.
- Do not read or quote private chats, photos, codes, contacts or notifications beyond the minimum required by the task.
- Do not write secrets, tokens, cookies, passwords, private keys or private message content into long-term memory.
- For public posting, verify draft text with a screenshot before publishing.

## Concurrency

- One controller at a time per phone serial.
- ADB, ESP32 BLE HID and Manina AI can connect concurrently, but only one should generate input events.
- Use a mutex/queue for any shared phone. Never launch two full workflows against one serial.

## Failure recovery

- If ADB is offline: `adb kill-server && adb start-server`, then `adb devices -l`.
- If the wrong IME is selected, stop Chinese typing until ADB Keyboard is restored.
- If UI state is not expected, take a screenshot and stop rather than guessing coordinates.
- If a public action succeeded but evidence is ambiguous, report uncertainty and ask before retrying; duplicate posts are worse than a delayed report.
