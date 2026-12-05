# CLI protocol (ESP32 ⇄ computer, over BLE and Wi-Fi)

The `esp32agent` CLI talks to the board over BLE next to the iOS app (both can be connected at once). It never uses
OS-level BLE pairing: a stale bond on either side (macOS `CBError 14`, "Peer removed pairing information") cannot
break it, and Windows/Linux need no pairing dialog. Instead the link is authenticated and encrypted here, in the
application layer.

## Discovery
The board advertises (legacy PDUs, connectable) under one of two identities at a time:
- the app's: the board's public address, service `...0000` (docs/ble-protocol.md).
- the CLI's: a random static address derived from the board's Bluetooth MAC (the same every boot, so a computer lists
  the board once), service `...0010`, same name `ESP32 Agent XXXX`. Nothing on `...0010` needs link encryption, so
  the OS never asks to pair; the link is secured in the application layer below. On this identity the
  board hides its keyboard (HID) service from every request (firmware 0.2.13), since macOS asks to pair with any HID
  device it finds.

With the app connected it advertises the CLI's (which then gets `owner app`, busy); with the CLI connected, the app's
(the app can always take over); with neither, they take turns, the app's 750 ms and the CLI's 250 ms of each second.
One set, not two at once: two need extended advertising, ~9 KB of the board's internal RAM.

Both addresses lead to the same GATT server. Full UUID = `6e400001-a9e8-4b1b-9c39-6d6f8a3c` + suffix.

Service `...0010`
| Characteristic | UUID suffix | Props | Purpose |
|---|---|---|---|
| `cli_in`  | `...0011` | write | frames from the computer |
| `cli_out` | `...0012` | notify | frames from the board |
| `cli_in_nr` | `...0013` | write without response | the same frames, when one fits a packet (newer firmware; the CLI uses it if present) |

A frame that fits `MTU − 3` goes to `cli_in_nr`: a write request waits for its ATT response, and behind the board's
video that took seconds. Longer frames (the OS splits them into a long write) use `cli_in`. One write at a time, so
frames reach the board in counter order.

A connection that is neither link-encrypted (the app) nor authenticated here within 15 s is dropped, so a stranger
cannot sit on one of the board's connection slots.

## Identity
- `board_id`: the board's 6-byte BT MAC. The CLI shows it as 12 hex digits (`device id`).
- `client_id`: 16 random bytes made by the CLI once per install.
- `K`: 32-byte key shared by one client and one board. The board keeps up to 4 (NVS, oldest replaced);
  `unpair` from the app forgets them all.

## Frames
`[type u8][body]`, one frame per write / notify (writes may be long writes; notifies are at most MTU-3 bytes).

| type | dir | body |
|---|---|---|
| `0x01` PAIR | → | `c_pub[32] client_id[16]` |
| `0x81` PAIRED | ← | `b_pub[32] board_id[6] mac[16]` |
| `0x02` HELLO | → | `client_id[16] c_nonce[16]` |
| `0x82` WELCOME | ← | `b_nonce[16] board_id[6] mac[16]` |
| `0x10` DATA (control) | ↔ | `ctr u32 LE, ciphertext, tag[12]` |
| `0x11` DATA (video) | ← | `ctr u32 LE, ciphertext, tag[12]` |
| `0x12` DATA (audio) | ← | `ctr u32 LE, ciphertext, tag[12]` (Wi-Fi only, after `listen raw on`) |
| `0xE0` ERROR | ← | UTF-8 reason, plain (only before a session exists) |

### Pairing (only within 3 min of board power-on, like the app's)
```
shared = X25519(b_priv, c_pub)                       # b_priv: fresh per pairing
K      = HKDF-SHA256(ikm=shared, salt="esp32agent-pair-v1", info=c_pub || b_pub, L=32)
mac    = HMAC-SHA256(K, "paired" || client_id)[0:16]
```
Outside the window the board answers `0xE0 "pairing window closed: unplug and replug the board, then pair within 3 minutes"`.
An unauthenticated exchange, like BLE Just Works: it guards against everyone who is not there during the window.

### Session (every connection)
```
okm   = HKDF-SHA256(ikm=K, salt=c_nonce || b_nonce, info="esp32agent-session-v1", L=32)
k_c2b = okm[0:16]   k_b2c = okm[16:32]               # AES-128-GCM keys
mac   = HMAC-SHA256(K, "hello" || c_nonce || b_nonce)[0:16]   # the board proves it holds K
```
Unknown `client_id`: `0xE0 "not paired"`. The client proves it holds K with its first DATA frame: until one decrypts,
the board sends it nothing else.

### DATA
```
nonce = stream u8 || 7 zero bytes || ctr u32 LE      # stream: 'C' client→board, 'B' board control, 'V' board video, 'A' board audio
aad   = the 5 header bytes (type, ctr)
key   = k_c2b for 'C', k_b2c for 'B', 'V' and 'A'
```
Each stream's `ctr` starts at 1 and must grow by exactly 1; anything else is dropped (replay or loss). A gap in `V` is
handled like a video seq gap (wait for the next IDR/CONFIG), one in `A` loses that much sound; a gap in `C` or `B` ends the session (reconnect).

Plaintext:
- `C`: `'c'` + one command line `<id> <command>`, exactly the app's command set (docs/ble-protocol.md). `stream on|off`
  and `snap` act on the CLI's own video, independent of the app's. `stream on at <ms>` (the CLI only): see
  [Resuming the video](#resuming-the-video).
- `B`: `'r'` + reply line `<id> ok…|<id> err…` (only replies to the CLI's own commands), or `'s'` + status JSON
  (once a second; the compact form when the full one does not fit). Both statuses carry `owner`
  (`app`, `cli` or `none`: who drives the phone); the CLI's has `busy` too (1 while the app's link is up), and
  `vage` (ms since the board's last frame from AirPlay; newer firmware keeps it in the compact form too). `fz` only
  means the board's GOP buffer overflowed: a sender that stops sending leaves it 0, so the CLI calls the video stale when
  `vage` shows no frame since a pointer move 4 s ago. Without `vage` (older firmware) staleness is unknown.
- `V`: one video chunk exactly as on the app's `video` characteristic: `[seq u16 LE][flags u8][payload]`.
- `A`: one phone audio record as on the app's Wi-Fi link (docs/ble-protocol.md, "Wi-Fi audio"), its own seq.

## Phone audio
What the iPhone plays while it mirrors (AirPlay audio), two ways; the CLI's `listen` picks one.
- **Words from the app** (default). The app transcribes the audio on the phone and, when it listens and shares,
  sends the board `hear on|off` and one `heard <text>` per segment (`[en] …` / `[zh] …`, at most 400 bytes). These
  don't count as the app using the phone. The CLI's `heard` answers
  `ok {"app":0|1,"lines":[{"ago":ms,"t":"…"},…]}`: newest first, the last 60 s, as many as fit its link's reply.
  `app` 0: the app doesn't share (not running, listening off, or sharing off).
- **Raw audio** (`listen raw on|off`, CLI only, Wi-Fi link only: `err …` over BLE). The board also sends the CLI
  the audio records (stream `A`, frame `0x12`), and the CLI transcribes them. Off with every new session.
- Status `aud`: `hear` (1: the app shares), `raw` (1: records go to this CLI), with the packet and segment counts.

## Wi-Fi link
When this computer can reach the board's IP (both on the same Wi-Fi, or the computer joined the board's hotspot),
the session moves there and BLE stays connected as the way back.
- **TCP port 7202**, one computer at a time. Records `[u16 LE length][frame]` carry the frames above, unchanged.
  A zero-length record is a keepalive: the CLI sends one every 2 s, and the board drops a link quiet for 6 s.
  The board sends status every second, so the CLI drops a link quiet for 5 s.
- **HELLO/WELCOME as over BLE**, with the paired key. PAIR answers `err pair over Bluetooth`: pairing needs the
  board's pairing window, so whoever pairs is near the board.
- **Moving.** The CLI learns the IP from the status (`net` `ap`/`sta`, `ip`), opens a session on TCP, and sends
  `stream on` on it. A session's first DATA frame on a new link takes over from the same client's session on the
  other link: the old one stops (no replies, status or video), its link stays up. Video starts over from the GOP's
  IDR, or goes on from the CLI's last unit with `stream on at` (below). Another client's session can't take over. When the TCP link drops, the CLI opens a new session on its BLE
  link; after a failed try it waits 10 s, doubling up to a minute.
- **`net`** (CLI only): `ok {"mode","ssid","pass","ip"}`, the board's Wi-Fi. `net {"mode":"ap"}` or
  `net {"mode":"sta","ssid":…,"pass":…}` changes it, as the app's `net` write does (the iPhone has to mirror over
  the same network; going from a home network back to the hotspot restarts the board). The CLI's status has `link`: `{"via":"ble"|"wifi","mtu":…,"kbps":…}` for its own link.
- **LAN lock** (docs/ble-protocol.md, "LAN mode"): on a home network the board may belong to one phone (`own` 1 in
  status): only that phone mirrors to it. `own` shows it, `own IP` sets it (a CLI-only setup on a home network can
  lock the board to its iPhone this way), `own off` forgets it.
- `ESP32AGENT_TRANSPORT=ble` (or `esp32agent net via ble`) keeps the session on BLE.

## USB link
A computer the board is plugged into by USB (the web Playground over Web Serial) uses the board's USB serial port
(firmware 0.2.14). About 750 KB/s against Bluetooth's ~16 KB/s, so a late joiner gets the video it missed in seconds.
- **Records** `[0xA5 0x5A][u16 LE length][frame]` carry the frames above, unchanged: up to 1460 bytes from the board,
  600 to it. A record starts only at the beginning of a line; anything else is a text line, so the plain serial
  commands (`0 status` and the like) keep working when no session is up. While a session is up the board prints no
  log lines on the port.
- **Open at any baud rate except 1200** (a USB CDC port ignores it; 1200 restarts the board into its download mode).
- **PAIR needs no pairing window** on USB: whoever plugged the board in is near it. HELLO/WELCOME as over BLE.
- **Input mode.** In Bluetooth input mode the board's USB offers only the serial port (no mouse or keyboard to this
  computer). In USB input mode the USB link refuses mouse and keyboard commands with `err switch the board to
  Bluetooth input first (hidmode ble)`; `hidmode ble` is allowed and restarts the board into Bluetooth input. The
  USB product id stays 0x841F in both modes.
- **Session end.** Closing the port ends the session. When the board drops it (the app took the board) it sends an
  error frame `session dropped` first, since the port stays open; the status sent before says why (`owner` `app`).
  The CLI's status has `link` `via` `usb`.

## Sharing the phone with the app
One side drives the phone at a time, and the app wins (`hardware/hid_bridge/src/hid/arbiter.h`). The app runs
unchanged and never sees a new error.
- **While the app's link is up** (an encrypted connection) every CLI command except `crash` answers
  `err busy: the app is using the board`, and the board drops the CLI's link so it doesn't share the radio.
- **The app takes over.** When the app connects during a CLI session, the board stops the CLI's video, releases a
  button it held, sends it a status with `owner: app`, `busy: 1`, and drops its link about 300 ms later. The CLI
  waits 30 s before it tries again.
- **When the app's link goes down** the CLI may connect and drive; it re-homes its pointer on every new session.
- **Settings stay the app's.** `res fps txpower coex app log unpair` answer `err not available from the CLI`
  (`net` is allowed: the Wi-Fi link needs it).
- **Video.** The CLI's video runs on its own task and buffers; it only runs while the CLI owns the board.
  While the app is idle (owner `none`) and a computer is linked on the CLI's identity, the app's BLE video
  pauses (its link may be one iOS keeps up for a killed app); the app's next real command resumes it from the
  IDR. Until a computer's session is up, video keeps a small share of the radio so PAIR/HELLO get through.
- **Intents** stay in the app: what the CLI does is not recorded there.


## Android screen
An Android phone doesn't mirror to the board, so the Manina Android app shares its screen with the CLI over the LAN
(Settings › Board › Share screen with the computer; `android/…/service/ShareService.kt`, `share/`). No firmware change:
the board only relays the offer, using the existing `heard` commands.
- **Offer.** Per sharing session the app makes a random 16-byte `S` and opens a TCP port, then sends the board
  `heard manina-screen/1 <ip:port>[,<ip:port>…] <S hex>` over its bonded link (again every 40 s while no CLI is
  connected: the board keeps `heard` lines 60 s). `heard` and `hear` don't count as the app using the phone. The
  CLI reads the newest offer with `heard` over its own session and leaves it out of `listen`. Only a client paired
  with the board (holding a `K`) can read `S`; the app itself never learns any `K`.
- **Records** `[u32 LE length][frame]` (at most 32 MiB; zero length: keepalive).
```
HELLO    0x21  c_nonce[16]                                  # CLI → phone
WELCOME  0xA1  a_nonce[16] mac[16]                          # phone proves S
mac   = HMAC-SHA256(S, "screen-welcome" || c_nonce || a_nonce)[0:16]
okm   = HKDF-SHA256(ikm=S, salt=c_nonce || a_nonce, info="manina-screen-session-v1", L=32)
k_c2a = okm[0:16]   k_a2c = okm[16:32]
DATA  0x10  ctr u32 LE, ciphertext, tag[12]                 # as above; stream 'C' CLI → phone, 'P' phone → CLI
```
  The CLI proves `S` with its first DATA frame (`'h'` + `{"cli":"esp32agent X"}`); until it decrypts the phone sends
  nothing. Counters start at 1 and grow by exactly 1 (TCP loses nothing): anything else ends the link.
- **Messages.** CLI: `'h'` hello, `'p'` ping every 2 s (the phone drops a link quiet for 6 s). Phone: `'s'` status
  `{"w","h","rot","pointer":"abs"|"mouse"}` first; `'v'` frame `captured u64 LE (phone ms), rotation u8, JPEG` whenever
  the screen changed; `'n'` tick `now u64 LE` 4 times a second while it didn't (the last frame is still the screen:
  the CLI's settle and fresh-frame waits work as with AirPlay); `'e'` reason, then close (`busy: …` when the app
  starts a task or a recording, which always stops the sharing first). One CLI at a time: a new one replaces the old.
- **Taps** go through the board as before. `pointer` `abs`: the CLI sends `abs X Y` (0-32767 in the display's natural
  orientation, turned back from `rotation`) then `click`; swipes glide `abs X Y 400` with the pen pressed. `mouse`
  (old kernels): the relative pointer, calibrated and aimed on these frames. Home is `key cmd+enter`.

Test vectors: `cli/testdata/screen_vectors.json` (checked by `go test ./cli/...` and the app's `ScreenProtoTest`).

Test vectors: `cli/testdata/vectors.json` (checked by `hardware/tests` and `go test ./cli/...`).

## Resuming the video
After the GOP fills (a still screen gets an IDR every few minutes or less), starting over from its IDR is no longer
possible: the screen stays frozen until Screen Mirroring restarts. So the CLI keeps its decoder across sessions and
turns its video on with `stream on at <ms>`, `<ms>` the board timestamp of the last unit its decoder got (`0`: none,
start from the IDR).
- The board goes on right after that unit, in the GOP or in the tail past a full GOP (as for the app's
  `hello <token> at <ms>`), and flags it RESUME. If that unit is gone, it starts over from the IDR.
- For a session that sent `stream on at`, a failed video send is retried from the same unit, flagged RESUME,
  instead of starting over from the IDR.
- The CLI takes a RESUME unit after a gap without waiting for an IDR, and drops units its decoder already has (by
  timestamp): what the board sends again after a reconnect or a retry. If units went missing and nothing went on
  for a second, it sends `stream on at` again.
- A firmware without it answers `err usage`: the CLI sends `stream on`, as before.
