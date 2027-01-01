# Direct Unicode HID input (firmware)

The firmware exposes the same `utype TEXT` command and `"uni":1` status capability in USB and BLE input modes.
`"uni":1` indicates that the firmware supports `utype`; HID provides no acknowledgement from the target input field.
Existing `type` / `key` behavior is unchanged. Keep shortcuts and navigation on `key`.

## Wire contract

- `<id> utype TEXT` sends nonempty UTF-8 directly through Unicode Usage Page `0x10`, report ID **11** on
  both transports. The existing mouse, keyboard and consumer IDs and device order are unchanged; the new
  collection is appended. BLE mode on the dual image still exposes no USB HID devices.
- The entire payload is validated before any HID report: malformed/overlong UTF-8, encoded surrogates,
  C0/C1 control characters (`U+0000`–`U+001F`, `U+007F`–`U+009F`), values above `U+10FFFF`, empty text
  and more than **100 UTF-16 code units** are refused. Leading/trailing spaces (and `U+00A0` NBSP) in
  TEXT are preserved; use `key enter` / `key tab` for newlines and tabs. Payloads are not normalized or
  transliterated.
- Reports contain one UTF-16LE code unit. Supplementary scalars use sequential high/low surrogates.
  A zero idle report starts and ends a command and separates identical consecutive units. Each report is
  paced by 10 ms. A 4-second command budget (checked only between scalars, never inside a surrogate pair)
  and watchdog feeds bound slow/failing transports.
- `ok` means the reports were submitted, including final idle; there is no field read-back.
- A preflight refusal starts with `err utype ...`, or `err Unicode HID not subscribed ...` if the selected
  BLE phone has not subscribed to report 11. No text was sent by that command.
- Once sending begins, an error is `err typed N of M: budget|HID send failed`. N/M count **UTF-16 units**.
  Budget expiry never splits a surrogate pair; an actual `HID send failed` can still stop between surrogate
  units or on the final idle report (`N=M`), and an ambiguous transport failure can occur with `N=0`.
  N counts successful submissions, not receiver-confirmed text.
  **Do not replay the text or fall back to another typing path after this error or a lost reply.** Inspect
  the field and recover explicitly. For queued BLE/framed CLI commands with cached replies, `result ID`
  retrieves a retained reply without typing again; raw serial debug lines do not cache replies.
- Split longer text client-side at grapheme boundaries, keeping each command within both the 100-unit
  limit and the negotiated command MTU. Do not split surrogate pairs or UTF-8 sequences. The firmware does
  not reassemble fragments. Use `key enter` / `key tab` for newlines and tabs on all transports (serial,
  BLE and framed CLI).
- The CLI's existing USB input guard also applies to `utype`: a computer connected to a board in USB
  input mode must switch it to BLE before sending HID input through the framed CLI.

## Pairing and recovery

The dual image advances its saved BLE report-map revision and uses its existing Service Changed indication
on upgrade. If the host still caches the old descriptor, forget/re-pair the board; this is also required
for an existing pairing on a BLE-only image. Report 11 must be subscribed by the selected trusted phone,
not another central. Unicode participates in the existing BLE failure-release cleanup. A new `utype`
starts idle so an interrupted USB command does not suppress a repeated first unit.
