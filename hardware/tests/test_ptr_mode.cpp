// The pointer a USB+BLE board boots with (hid_bridge/src/hid/ptr_mode.h).
#include <assert.h>
#include <stdio.h>
#include "../hid_bridge/src/hid/ptr_mode.h"

int main() {
  // A new board (no hid namespace, or nothing saved): USB mode, absolute
  assert(ptr_mode_abs_at_boot(false, false, false, false));
  // Saved: what was chosen, in either mode, whatever came before
  assert(ptr_mode_abs_at_boot(true, true, true, false));
  assert(!ptr_mode_abs_at_boot(true, false, false, true));
  assert(!ptr_mode_abs_at_boot(true, false, true, true));
  // A board that ran BLE mode on older firmware: relative, as its phone paired
  assert(!ptr_mode_abs_at_boot(false, false, true, false));
  // ... but a `hidmode ble` on this firmware (gen saved) starts absolute
  assert(ptr_mode_abs_at_boot(false, false, true, true));
  // A USB board from before: absolute
  assert(ptr_mode_abs_at_boot(false, false, false, false));

  // Service Changed only when the phone read another map before
  assert(!ptr_mode_map_changed(-1, true) && !ptr_mode_map_changed(-1, false));
  assert(!ptr_mode_map_changed(1, true) && !ptr_mode_map_changed(0, false));
  assert(ptr_mode_map_changed(0, true) && ptr_mode_map_changed(1, false));
  puts("pointer mode at boot: new boards absolute, BLE boards from before relative, map changes announced");
  return 0;
}
