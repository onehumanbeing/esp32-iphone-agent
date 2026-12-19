// The pointer a USB+BLE board boots with (hid_bridge/src/hid/ptr_mode.h).
#include <assert.h>
#include <stdio.h>
#include "../hid_bridge/src/hid/ptr_mode.h"

int main() {
  // A new board (no hid namespace, or nothing saved): USB mode, relative
  assert(!ptr_mode_abs_at_boot(false, false, false));
  // USB: what was chosen
  assert(ptr_mode_abs_at_boot(true, true, false));
  assert(!ptr_mode_abs_at_boot(true, false, false));
  // BLE: relative, chosen or not (an iPhone takes no presses from the absolute BLE mouse)
  assert(!ptr_mode_abs_at_boot(true, true, true));
  assert(!ptr_mode_abs_at_boot(false, true, true));

  assert(ptr_mode_map_revision(false) == 2 && ptr_mode_map_revision(true) == 3);
  // No key can mean a first boot OR an old bond: refresh in either case, as for revisions 0/1.
  for (int last = -1; last <= 1; ++last) {
    assert(ptr_mode_map_changed(last, false));
    assert(ptr_mode_map_changed(last, true));
  }
  // Same revision survives reboot without an indication; switching abs announces the other map.
  for (int abs = 0; abs <= 1; ++abs) {
    int saved = ptr_mode_map_revision(abs);
    assert(!ptr_mode_map_changed(saved, abs));
    assert(ptr_mode_map_changed(saved, !abs));
    saved = ptr_mode_map_revision(!abs);
    assert(!ptr_mode_map_changed(saved, !abs));
    assert(ptr_mode_map_changed(saved, abs));
  }
  puts("pointer mode at boot: USB relative unless absolute is chosen, BLE always relative, map changes announced");
  return 0;
}
