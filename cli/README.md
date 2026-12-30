# esp32agent

English · [简体中文](README.zh-CN.md)

Command line and MCP server that let a computer (and the coding agent on it: Claude Code, Codex) see and drive an
iPhone through an ESP32 Agent board. The board is the iPhone's mouse and keyboard, plugged into it over USB or, in
Bluetooth mode, paired as its Bluetooth mouse and keyboard (any USB power will do), and receives its AirPlay screen
mirroring; the computer reaches it over Bluetooth, or over Wi-Fi when both are on the same network, next to the iOS app. Commands and JSON output
follow [mobilecli](https://github.com/mobile-next/mobilecli).

## Install

```sh
curl -fsSL https://raw.githubusercontent.com/onehumanbeing/esp32-iphone-agent/main/cli/install/install.sh | sh
```

Windows (PowerShell): `irm https://raw.githubusercontent.com/onehumanbeing/esp32-iphone-agent/main/cli/install/install.ps1 | iex`.
npm: `npm install -g esp32agent`. The scripts read the release list at `https://manina.ai/cli/versions.json`
(falling back to GitHub Releases) and check the archive's SHA-256. Screenshots need `ffmpeg` (the installers offer
brew / apt / dnf / winget). Later: `esp32agent upgrade`.

## Pair

1. Power the board (USB mode: plug it into the iPhone). Within 3 minutes of it powering up: `esp32agent pair`.
   In Bluetooth mode, pair the board on the iPhone in the same window (Settings > Accessibility > Touch >
   AssistiveTouch > Devices > Bluetooth Devices).
2. On the iPhone: Control Center > Screen Mirroring > ESP32 Agent.
3. `esp32agent screenshot` should now write a PNG of the phone's screen.

Pairing is done by the CLI itself (X25519 key exchange, then AES-GCM sessions; see `docs/cli-protocol.md`),
never by the OS, so stale Bluetooth bonds don't matter. Keys live in the user config dir
(`~/Library/Application Support/esp32agent`, `~/.config/esp32agent`, `%AppData%\esp32agent`), mode 0600.

## Commands

| Command | |
|---|---|
| `devices` | boards nearby (`id`, `paired`, `connected`) |
| `pair`, `unpair` | pair this computer; forget the board here |
| `screenshot [--format png\|jpeg] [--quality N] [--scale F] [--max-size N] [--fast] [--output PATH\|DIR/\|-]` | the screen after the last action settled (`--fast` skips the post-action settle wait on Android); default a file in the current directory |
| `io tap X,Y [--aim] [--count N]` | coordinates are pixels of a full-size screenshot; `--count 2` double-taps |
| `io longpress X,Y [--duration MS]` | |
| `io swipe X1,Y1,X2,Y2` | |
| `io text 'TEXT'` | ASCII; Chinese is typed as pinyin |
| `io keys COMBO` | `enter`, `esc`, `tab`, `backspace`, `space`, arrows, `cmd+a`, `shift+tab` ... |
| `io button HOME` | the only button |
| `macro FILE\|-` | run a JSON array (or `{"steps":[...]}`) of daemon commands (`tap`, `swipe`, `keys`, `text`, `screenshot`, `wait`, ...) in one daemon round trip |
| `screencapture --format h264\|mjpeg` | live video to stdout, e.g. `\| ffplay -` |
| `device info` | board status: `ap` (mirroring), `fz` (video frozen), `busy` (the app holds the phone), `usb`, `ble` |
| `calibrate` | measure the pointer (runs by itself on the first tap, and again when the calibration no longer fits; kept per phone; needs the pointer visible) |
| `net` | the CLI's link (`via`: `ble` or `wifi`) and the board's Wi-Fi. With this computer on the board's network (same Wi-Fi, or its hotspot) commands and video go over Wi-Fi; BLE stays as the way back |
| `net join` | asks for your Wi-Fi's name and password (not echoed), sends them to the board over the Bluetooth session, and waits until the link moves to Wi-Fi. `net join SSID [PASSWORD]` does it without asking. On the iPhone, join the same Wi-Fi and select the board again in Control Center > Screen Mirroring |
| `net hotspot` | the board opens its own hotspot again |
| `net via auto\|ble` | `ble` keeps the session on BLE (also `ESP32AGENT_TRANSPORT=ble`) |
| `listen` | what the iPhone played in the last 30 s (a video, a call, an app's voice) as words, or why it can't be heard |
| `listen on\|off` | hear the phone's sound while it mirrors (off by default; kept in the config) |
| `listen mode phone\|local` | `phone` (default): the words the ESP32 Agent app transcribed on the iPhone (turn on Settings › Listen to phone audio and Share with the computer there). `local`: the raw audio over Wi-Fi, transcribed here by whisper.cpp |
| `listen lang CODE\|none` | `local`: the language besides English, e.g. `zh` (default: this computer's language) |
| `history list`, `history show RUN\|latest`, `history new` | what was done on the phone: runs (newest first, 30), one run's steps; start a new run |
| `intent list`, `intent show NAME\|ID` | saved intents |
| `intent save --name N --prompt P [--hint H ...] [--from-run RUN [--steps 1,3,4]]` | save an intent; steps are the run's replayable moves (all, or the numbers from `history show`) |
| `intent delete NAME\|ID` | |
| `intent export NAME\|ID... [--screenshots] [--output FILE]` | `.intent` file the iOS app imports; reference screens only with `--screenshots` |
| `intent import FILE` | an `.intent` file (from the app or `export`); ones already saved under the same name and prompt are skipped |
| `memory list`, `memory search TEXT [--limit N]` | what the agent remembers, the most related first |
| `memory add TEXT [--kind preference\|fact\|app] [--topic APP]` | remember one line; passwords, codes and card or ID numbers are refused |
| `memory rm ID` | |
| `memory export [--output FILE]`, `memory import FILE` | the app's `MEMORY.md`; on import an entry with the same id or words keeps the newer one |
| `report --intent NAME [--screenshots]` | prepare a mail with one intent for the developer (see below); interactive |
| `upgrade [--check] [--force]` | install the latest release (`--check`: `current`, `latest`, `update_available`) |
| `mcp` | MCP server on stdio |
| `serve [--listen ADDR] [--relay URL]`, `serve token` | the MCP tools for an agent on another computer (see [Remote agents](#remote-agents)) |
| `skill install` | writes the agent skill to `~/.claude/skills/esp32agent/` |
| `daemon [stop]`, `version` | |

With several boards around pass `--device <id>` (the 12-hex id or the 4 hex digits of its name) or set
`ESP32AGENT_DEVICE`. Output is `{"status":"ok","data":...}` or `{"status":"error","error":"..."}` (exit code 1).
mobilecli commands that need an on-device agent (`apps`, `dump ui`, `fs`, `webview`, ...) answer
`not supported on ESP32 Agent`.

The first command starts a background `esp32agent daemon` that holds the Bluetooth session and decodes the video;
commands reach it over a unix socket in the config dir (log: `daemon.log` there). It exits after 10 minutes idle.

## Agents

```sh
claude mcp add esp32agent -- esp32agent mcp      # Claude Code
codex mcp add esp32agent -- esp32agent mcp       # Codex
esp32agent skill install                         # Claude Code skill (the loop, typing rules)
```

MCP tools: `screenshot` (returns the image), `tap`, `longpress`, `swipe`, `type_text`, `press_key`, `press_button`,
`device_info`, and `history`, `intent_list`, `intent_show`, `intent_save`, `memory_recall`, `memory_add`. The loop is screenshot, decide, one action,
screenshot: see [SKILL.md](SKILL.md).

## Remote agents

The board talks Bluetooth to the computer next to the phone, so the CLI runs there. `esp32agent serve` lets an agent
somewhere else (another computer, a cloud agent) use the same MCP tools:

```sh
esp32agent serve                                  # MCP over HTTP on http://127.0.0.1:7300/mcp
esp32agent serve --listen 0.0.0.0:7300            # reachable on your network (or put it behind your VPN)
esp32agent serve --relay https://relay.example/p  # dial out to a relay: no open port, works behind NAT
esp32agent serve token                            # the token every request needs
claude mcp add --transport http esp32agent http://HOST:7300/mcp --header "Authorization: Bearer TOKEN"
```

- Every request needs `Authorization: Bearer <token>`. The token is `ESP32AGENT_SERVE_TOKEN`, or one made on first use
  and kept in the config dir (`serve-token`, readable only by you). A request with a browser `Origin` other than
  localhost is refused.
- HTTP is MCP's Streamable HTTP transport: POST one JSON-RPC message to `/mcp`, the reply comes back as JSON.
- Relay: the CLI long-polls `GET URL/next` (200 with `{"id": "...", "message": <JSON-RPC>}`, or 204 when nothing came
  in time), runs the message and posts the reply to `URL/reply/<id>`, both with the token. Any server that keeps this
  contract can be the relay. A relay that is down is retried after 1 s, doubling up to 30 s.
- One tool call runs at a time, so two agents never interleave their taps; actions go into `history` as usual.
- The agent sees the phone's screen: give it a phone and accounts you are fine with it seeing.

## History and intents

The daemon records every action and screenshot as the iOS app records its runs: `runs/<yyyyMMdd-HHmmss>/steps.jsonl`
in the config dir (actions in 0-1000 screen units, screens as 480-wide JPEGs). A new run starts after 10 minutes
idle or with `history new`; the newest 100 are kept. Nothing leaves the computer.

An intent is a saved task: name, prompt, up to 6 hints and recorded steps with their screens (`intents.json` and
`intent-frames/<id>/` in the config dir, the app's fields). `intent save --from-run RUN` takes the run's replayable
moves (tap, swipe, type, key, home). `intent export` and `intent import` use the app's `.intent` format, so
intents move between the CLI and the iPhone app (AirDrop or Files).

## Memory

The iOS app keeps what the user told it (preferences, facts, how an app works) in `MEMORY.md`, one entry per
line under a dated header. The CLI keeps the same file in `memory/MEMORY.md` in the config dir. To move it: in the
app, Settings › Memory › ⋯ › Export MEMORY.md (AirDrop or Files), then `esp32agent memory import FILE`; the other
way, `esp32agent memory export` and Settings › Memory › ⋯ › Import. Nothing is synced through a server.

## Share an intent with the developer (optional)

`esp32agent report --intent NAME [--screenshots]` helps improve intents for everyone. It only runs in a terminal
you type in (agents can't call it, and there is no MCP tool for it). It writes a redacted `.intent` to a temp
folder: typed text becomes `•••`, IP addresses are removed, and with `--screenshots` each screen gets the top 7%
(status bar, notifications) blacked out and is shrunk to 480 px wide; other text on the screens stays readable.
It prints exactly what the file holds (name, prompt, hints, step count, screenshots, path) and continues only when
you type `y`: then it opens a mail to `intents@manina.ai` in your mail app and shows the file. Attach it and send
it yourself; esp32agent never sends anything.

## Android phones

With a board flashed for Android (`hardware/flash.sh --android`, see `docs/bluetooth-hid.md`), the same commands
drive an Android phone running the Manina app. The phone doesn't AirPlay, so the app shares its screen itself:

1. Pair the board with the phone in the app, and `esp32agent pair` within 3 minutes of powering the board.
2. In the app: Settings › Board › Computer (CLI), turn on **Share screen with the computer**, tap **Start sharing**
   and accept Android's capture dialog (it asks every time). A notification with Stop shows while it shares.
3. Put the computer on the phone's Wi-Fi. `esp32agent screenshot` connects to the phone and writes its screen.

- **Trust.** For each sharing session the app makes a new key and leaves it, with the phone's LAN address, on the
  board over its bonded Bluetooth link. The CLI reads it back over its own paired, encrypted session, so only a
  computer paired with this board can connect; the frames are AES-GCM with keys from that handshake
  (`docs/cli-protocol.md`, "Android screen"). Nothing goes through a server.
- **Taps** still go through the board. On most phones the board's pen lands where it points: no calibration, no
  aiming (`calibrate` says so). On old kernels (Android 6, the app's mouse mode) the mouse is calibrated and aimed
  on the shared frames as on an iPhone. `io button HOME` sends Meta+Enter; Back is `io keys esc`.
- **The app wins.** Starting a task or a recording in the app ends the sharing, and the CLI gets
  `the app said: busy: the Manina app is running a task on the phone`; start sharing again afterwards.
- `screencapture` streams `--format mjpeg` only. `ESP32AGENT_SCREEN=airplay|android` overrides the screen source
  (the board's status says `abs` on an Android build).
- **Idle share disconnect.** To save phone Wi-Fi and CPU between tasks, the daemon closes a device's Android
  screen-share TCP link after 30 s with no commands or `screencapture` subscribers on that device. MediaProjection
  stays active on the phone, so the next screenshot reconnects automatically without a new consent dialog.

## Limits

- The iOS app has priority: while it drives the phone (and 20 s after), pointer and keyboard commands fail with
  `busy: the app is using the phone`. Wait and retry.
- Over Bluetooth, screenshots can lag up to about a second and animations are choppy; over Wi-Fi they are close to live.
- Taps are relative mouse moves, dead-reckoned from the top-left corner and re-homed every 10 gestures; accuracy
  depends on calibration (`calibrate`, `io tap --aim`).
- Typing is ASCII only (one key per character); no clipboard, no volume/power buttons, no app install or launch.
- Phone audio: words only, and they can be misheard. `listen mode local` needs Wi-Fi (not Bluetooth),
  `brew install whisper-cpp` (or a build of whisper.cpp's `whisper-cli` on PATH) and the model
  `ggml-base.bin` in the config dir's `whisper/` folder; `listen mode local` says what is missing.

## Development

```sh
cd cli && go vet ./... && go test ./...
make -C hardware/tests/sim      # simulated board (the firmware's cli_link.cpp): enables the integration test
ESP32AGENT_SIM=$PWD/hardware/tests/sim/cli_sim esp32agent screenshot   # the CLI against the simulator
```

Release: push a tag `cli-vX.Y.Z`; `.github/workflows/cli.yml` builds darwin (cgo, CoreBluetooth), linux and
windows (pure Go) for amd64/arm64, attests their build provenance (`gh attestation verify <archive> -R
onehumanbeing/esp32-iphone-agent`) and uploads the archives with `checksums.txt`. The npm package carries the
archives' SHA-256 in `cli/npm/package.json` `binarySha256` (the release log prints it; CI checks it against the
release) and its postinstall checks the download against that, not against the release. It also leaves a `versions.json`
artifact ([format](install/versions.example.json)); merging it into `https://manina.ai/cli/versions.json` is
manual. `ESP32AGENT_VERSIONS_URL` points `upgrade` and the installers at another list (tests). Installer testing:
`ESP32AGENT_ARCHIVE=/path/esp32agent_darwin_arm64.tar.gz sh cli/install/install.sh` (checksums.txt next to it).
