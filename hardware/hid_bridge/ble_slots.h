#pragma once
// Who may keep one of the board's peer slots, and which identity to advertise (ble_link.cpp). Pure, host-tested.
//
// A link keeps its slot by doing a job: a CLI session, the app (subscribed to its channels), or the phone's
// keyboard link (the BLE HID target). Anything else gets a grace period and is then dropped: a stranger's plain
// link, and macOS reconnecting to the board it bonded as a keyboard but never types on (#195: it took the second
// slot for good, so the board stopped advertising the CLI's identity).

#include <stdint.h>

enum AdvId { ADV_NONE, ADV_APP, ADV_CLI };

struct PeerLink {
  bool up;     // a central holds this slot
  bool cli;    // it came in on the CLI's random address
  bool job;    // CLI session, app subscription or HID target
  bool fresh;  // still within its grace (or plain while the pairing window is open: iOS shows its dialog)
};

inline bool ble_slot_idle(const PeerLink &p) { return p.up && !p.job && !p.fresh; }

// A bonded phone's link waits for its encryption before the board asks for faster parameters: the update running into
// Android's encryption start ended the link (ble_link.cpp tuneLink). Any other link is tuned as it connects, and a
// bonded one that has not encrypted after TUNE_LATE_MS, with no security procedure running, is tuned anyway.
const uint32_t TUNE_LATE_MS = 3000;
inline bool ble_tune_at_connect(bool bondedPeer) { return !bondedPeer; }
inline bool ble_tune_late(uint32_t waited, bool securityOn) { return !securityOn && waited >= TUNE_LATE_MS; }

// A link up on one identity advertises the other; with none, cliTurn says whose turn it is. Only links with a job
// decide the identity: an idle one on the app's address must not hide the CLI's while it waits to be dropped.
inline AdvId ble_wanted_adv(const PeerLink *p, int n, bool cliTurn) {
  int up = 0;
  bool app = false, cli = false;
  for (int i = 0; i < n; i++) {
    if (!p[i].up) continue;
    up++;
    if (p[i].cli) cli = true;
    else if (p[i].job) app = true;
  }
  if (up >= n || (app && cli)) return ADV_NONE;
  if (app) return ADV_CLI;  // the CLI still learns the app holds the board (owner app, busy)
  if (cli) return ADV_APP;  // the app can always come and take over
  return cliTurn ? ADV_CLI : ADV_APP;
}

// The app's video over BLE yields the air to a computer coming to take over: while the app is idle (it does not own
// the board) and a link is up on the CLI's identity, before or after its handshake. An app link that iOS keeps up for
// a killed app (state restoration, its video subscription too) got ~30 kB/s of video while the CLI's handshake
// starved on the same radio and its link dropped (2026-11-30, Manina04). The app's next real command takes it back.
inline bool ble_video_yields(bool appActive, const PeerLink *p, int n) {
  if (appActive) return false;
  for (int i = 0; i < n; i++)
    if (p[i].up && p[i].cli) return true;
  return false;
}
