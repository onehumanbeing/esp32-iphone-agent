# Phone control lock and queue

These scripts serialize access to one Android phone serial so ADB, ESP32 BLE HID, Manina and local scripts do not fight over the same screen. They use an atomic `mkdir` lock, so no `flock` dependency is needed on macOS.

## Lock one action

```bash
./scripts/phone-control/device-lock.sh --serial fcf22c97 -- bash -c 'adb -s fcf22c97 shell input keyevent HOME'
```

Check whether a serial is currently locked:

```bash
./scripts/phone-control/device-lock.sh --serial fcf22c97
```

## Queue multiple actions

Submit a command:

```bash
./scripts/phone-control/queue.sh submit --serial fcf22c97 -- bash -c 'echo first'
```

Drain the queue with one worker:

```bash
./scripts/phone-control/queue.sh worker --serial fcf22c97
```

Queue files live under `/tmp/phone-automation-queue` and locks under `/tmp/phone-automation-locks`. No credentials are stored.
