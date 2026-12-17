---
name: wechat-moments-adb-publish
description: Publish a plain-text WeChat Moment on a connected Android phone through ADB and ADB Keyboard, with screenshot verification and safety stops. Use when the user asks to post/send a Moments status with a specific Chinese message.
license: MIT-0
metadata:
  openclaw:
    requires:
      bins: [adb, base64, python3]
---

# WeChat Moments publish via ADB

Use after the user explicitly asks to publish a Moment. This is a public post; do not run it on an ambiguous request.

## Preconditions

- Android phone connected with USB debugging authorized.
- ADB Keyboard enabled and selected as default IME:

```bash
adb -s "$SERIAL" shell settings get secure default_input_method
# com.android.adbkeyboard/.AdbIME
```

- Device lock held through `scripts/phone-control/device-lock.sh`.
- Screen resolution verified by screenshot. The coordinates below were verified on `1080x2376`.

## Verified plain-text flow

```bash
adb -s "$SERIAL" shell monkey -p com.tencent.mm -c android.intent.category.LAUNCHER 1
adb -s "$SERIAL" shell input tap 680 2235        # Discover tab
adb -s "$SERIAL" shell input tap 220 300         # Moments
adb -s "$SERIAL" shell input swipe 1005 160 1005 160 1200  # Long-press camera: text-only draft
```

If a tip dialog appears, dismiss it:

```bash
adb -s "$SERIAL" shell input tap 540 2088       # 我知道了
```

Then:

```bash
adb -s "$SERIAL" shell input tap 180 300        # Focus draft input
TEXT='生活不会立刻奖励每一份努力，但每一次认真往前走，都会把你带到更靠近光的地方。别急着证明自己，慢慢来，稳稳走，时间终会给出答案。'
B64=$(printf '%s' "$TEXT" | base64 | tr -d '\n')
adb -s "$SERIAL" shell am broadcast \
  -a ADB_INPUT_B64 \
  --es IME_MESSAGE_B64 "$B64" \
  --es msg "$B64"
```

Take a screenshot and verify the draft text is clean and complete. Then publish:

```bash
adb -s "$SERIAL" shell input tap 965 160        # 发表
```

Take another screenshot and verify the new entry appears or the feed returns successfully.

## Important findings

- A normal camera tap opens shooting/album options. Plain-text Moments requires a long press on the camera icon.
- WeChat uses custom-drawn UI; `uiautomator dump` is not useful for this flow. Use screenshots.
- ADB Keyboard Chinese input requires both extras: `--es IME_MESSAGE_B64` and `--es msg`.
- A previous dirty draft (`hellomsg`) was cleared with cancel and discard (不保留). If draft text is dirty, cancel and discard before retrying.

## Failure handling

- If text is wrong: cancel/discard the draft, do not try to patch it with backspaces.
- If the publish button is not visible or green: stop and screenshot.
- If a login, verification, payment, privacy, or unclear dialog appears: stop and hand control back to the user.

## Script

```bash
skills/wechat-moments-adb-publish/scripts/publish_text_moment.sh --serial fcf22c97 --dry-run
skills/wechat-moments-adb-publish/scripts/publish_text_moment.sh --serial fcf22c97 --text '文案' --publish
```

The script takes screenshots between stages. It refuses to publish unless `--publish` is passed.
