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
  // Deferred NVS persistence: an extra reboot before hid_mode_told() keeps Service Changed pending.
  {
    // Upgrade in BLE mode (old blemap=0) -> reboot twice before reconnect -> tell -> reboot again.
    int nvsBleMap = 0;
    bool nvsChanged = false;
    ptr_mode_boot_t boot1 = ptr_mode_boot_state(true, true, false, nvsChanged, nvsBleMap);
    assert(boot1.changed && !boot1.clear_changed && boot1.save_blemap && boot1.blemap == 2);
    // Board restarts before phone reconnects: NVS untouched, so second boot still announces.
    ptr_mode_boot_t boot2 = ptr_mode_boot_state(true, true, false, nvsChanged, nvsBleMap);
    assert(boot2.changed && boot2.save_blemap && boot2.blemap == 2);
    // Phone reconnects and hid_mode_told() commits NVS.
    if (boot2.clear_changed) nvsChanged = false;
    if (boot2.save_blemap) nvsBleMap = boot2.blemap;
    ptr_mode_boot_t boot3 = ptr_mode_boot_state(true, true, false, nvsChanged, nvsBleMap);
    assert(!boot3.changed && !boot3.clear_changed && !boot3.save_blemap);
  }
  {
    // Mode switch USB -> BLE sets changed=true in NVS; stays pending across extra reboots until told.
    int nvsBleMap = 2;
    bool nvsChanged = true;
    ptr_mode_boot_t boot1 = ptr_mode_boot_state(true, true, false, nvsChanged, nvsBleMap);
    assert(boot1.changed && boot1.clear_changed && !boot1.save_blemap);
    ptr_mode_boot_t boot2 = ptr_mode_boot_state(true, true, false, nvsChanged, nvsBleMap);
    assert(boot2.changed && boot2.clear_changed);
    nvsChanged = false;
    ptr_mode_boot_t boot3 = ptr_mode_boot_state(true, true, false, nvsChanged, nvsBleMap);
    assert(!boot3.changed);
  }
  {
    // USB mode with changed=true clears changed on reconnect without touching blemap.
    ptr_mode_boot_t usbBoot = ptr_mode_boot_state(false, true, true, true, -1);
    assert(!usbBoot.ble && usbBoot.abs && usbBoot.changed && usbBoot.clear_changed && !usbBoot.save_blemap);
  }
  puts("pointer mode at boot: USB relative unless absolute is chosen, BLE always relative, deferred NVS refresh verified");
  return 0;
}
