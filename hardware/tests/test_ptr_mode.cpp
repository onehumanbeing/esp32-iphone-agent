// The pointer a USB+BLE board boots with (hid_bridge/src/hid/ptr_mode.h).
#include <assert.h>
#include <stdio.h>
#include "../hid_bridge/src/hid/ptr_mode.h"

int main() {
  // A new board (no hid namespace, or nothing saved): USB mode, absolute
  assert(ptr_mode_abs_at_boot(false, false));
  // Saved: what was chosen
  assert(ptr_mode_abs_at_boot(true, true));
  assert(!ptr_mode_abs_at_boot(true, false));
  // Any board from before (USB or BLE mode) that never chose: absolute
  assert(ptr_mode_abs_at_boot(false, true));

  // Service Changed only when the phone read another map before
  assert(!ptr_mode_map_changed(-1, true) && !ptr_mode_map_changed(-1, false));
  assert(!ptr_mode_map_changed(1, true) && !ptr_mode_map_changed(0, false));
  assert(ptr_mode_map_changed(0, true) && ptr_mode_map_changed(1, false));
  puts("pointer mode at boot: every board absolute unless it chose relative, map changes announced");
  return 0;
}
