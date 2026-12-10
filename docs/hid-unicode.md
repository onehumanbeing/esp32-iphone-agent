# Direct Unicode HID input (firmware)

Related: [#277](https://github.com/onehumanbeing/esp32-iphone-agent/issues/277) and
[#279](https://github.com/onehumanbeing/esp32-iphone-agent/issues/279).

The firmware exposes the same `utype TEXT` command and `"uni":1` status capability in USB and BLE input modes.
This is a firmware capability, not confirmation that a focused field accepted text. Existing apps ignore it;
the app integration is a separate change, with a Settings switch off by default as requested in #279.
Existing `type` / `key` behavior is unchanged. Keep shortcuts and navigation on `key`.

## Wire contract

- `<id> utype TEXT` sends nonempty UTF-8 directly through Unicode Usage Page `0x10`, report ID **11** on
  both transports. The existing mouse, keyboard and consumer IDs and device order are unchanged; the new
  collection is appended. BLE mode on the dual image still exposes no USB HID devices.
- The entire payload is validated before any HID report: malformed/overlong UTF-8, encoded surrogates,
  U+0000, values above U+10FFFF, empty text and more than **100 UTF-16 code units** are refused.
  Leading/trailing whitespace in TEXT is preserved. Payloads are not normalized or transliterated.
- Reports contain one UTF-16LE code unit. Supplementary scalars use sequential high/low surrogates.
  A zero idle report starts and ends a command and separates identical consecutive units. Each report is
  paced by 10 ms. A 4-second command budget and watchdog feeds bound slow/failing transports.
- `ok` means the reports were submitted, including final idle; there is no field read-back.
- A preflight refusal starts with `err utype ...`, or `err Unicode HID not subscribed ...` if the selected
  BLE phone has not subscribed to report 11. No text was sent by that command.
- Once sending begins, an error is `err typed N of M: budget|HID send failed`. N/M count **UTF-16 units**,
  including a possible isolated high surrogate. N counts successful submissions, not receiver-confirmed
  text. The final idle can fail with N=M, and an ambiguous transport failure can occur with N=0.
  **Do not replay the text or fall back to another typing path after this error or a lost reply.** Inspect
  the field and recover explicitly. `result ID` retrieves a retained reply without typing again.
- Split longer text client-side at grapheme boundaries, keeping each command within both the 100-unit
  limit and the negotiated command MTU. Do not split surrogate pairs or UTF-8 sequences. The firmware does
  not reassemble fragments. The serial debug console is line-delimited (CRLF framing is removed), so use
  `key enter` for newlines there. BLE/framed CLI payloads can carry LF/CR/TAB as text.
- The CLI's existing USB input guard also applies to `utype`: a computer connected to a board in USB
  input mode must switch it to BLE before sending HID input through the framed CLI.

## Pairing and recovery

The dual image advances its saved BLE report-map revision and uses its existing Service Changed indication
on upgrade. If the host still caches the old descriptor, forget/re-pair the board; this is also required
for an existing pairing on a BLE-only image. Report 11 must be subscribed by the selected trusted phone,
not another central. Unicode participates in the existing BLE failure-release cleanup. A new `utype`
starts idle so an interrupted USB command does not suppress a repeated first unit.

## Evidence and validation limits

The descriptor, single-slot surrogate ordering and equal-unit separator behavior are based on Shaw Wang's
published [BLE experiments](https://github.com/chenshaorong0118/ios-ble-hid-unicode) / [technical report](https://doi.org/10.5281/zenodo.25009719).
worldnine independently confirmed USB input and proposed `utype`, `uni` and report ID 11 in #279. This PR
uses an independently written implementation under this repository's MIT license; it does not copy the
AGPL firmware from the experiment repository or unpublished code from #279.

Those reports describe successful device experiments, not acceptance of this integrated firmware.
The host tests exhaust legal non-NUL scalars and exercise invalid input, bounds, exact report ordering
and failures at every report position. They cannot verify iOS text commits, BLE descriptor cache refresh,
radio congestion, absolute-pointer coexistence, long fields or secure inputs. Test these on real hardware
before enabling the future app option. This change does not alter capture or the app's deployment target.
